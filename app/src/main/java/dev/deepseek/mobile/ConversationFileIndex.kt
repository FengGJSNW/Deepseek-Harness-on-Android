package dev.deepseek.mobile

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.parser.Parser
import org.json.JSONArray
import org.json.JSONObject

internal data class ConversationFilesSession(
    val id: String,
    val title: String,
    val messages: List<ChatEntry>,
    val messageOffset: Int = 0,
)

internal data class ConversationFileReference(
    val id: String,
    val uploaded: Boolean,
    val messageIndex: Int = -1,
    val taskId: String = "",
    val messageType: String = "",
    val uploadedImage: Boolean = false,
)

internal data class ConversationFilesCandidates(
    val id: String,
    val title: String,
    val references: List<ConversationFileReference>,
)

internal data class ConversationFilesRoom(
    val id: String,
    val name: String,
    val lastSeq: Long,
    val lastStatus: String,
    val time: Long,
)

/** Ignore unread counts and streaming summaries: polling alone must not rescan file metadata. */
internal fun conversationFilesRooms(state: JSONObject): List<ConversationFilesRoom> =
    state
        .items("rooms")
        .sortedByDescending { it.optLong("time") }
        .take(100)
        .map {
            ConversationFilesRoom(
                it.optString("id"),
                it.optString("name"),
                it.optLong("last_seq"),
                it.optString("last_status"),
                it.optLong("time"),
            )
        }

private val visibleWorkMessageKinds = setOf("user", "assistant", "file")
private val deliveredFileLinkParser = Parser.builder().build()

internal fun hasConversationFile(entry: ChatEntry): Boolean =
    entry.type in visibleWorkMessageKinds &&
        (entry.images.isNotEmpty() ||
            entry.files.isNotEmpty() ||
            (entry.type == "assistant" && entry.text.contains("dsha://file/")))

internal data class ConversationFileItem(
    val key: String,
    val id: String,
    val name: String,
    val mime: String,
    val size: Long,
    val conversation: String,
    val updatedAt: Long,
    val uploaded: Boolean,
    val workSession: String = "",
    val legacyImage: Boolean = false,
    val chatService: String = "",
    val workMessageIndex: Int = -1,
    val workTaskId: String = "",
    val workMessageType: String = "",
    val chatRoom: String = "",
    val chatMessageId: String = "",
)

/** Only links actually rendered in assistant prose, never code examples or tool output. */
internal fun deliveredAttachmentIds(text: String): List<String> {
    if (!text.contains("dsha://file/")) return emptyList()
    val ids = linkedSetOf<String>()
    fun add(url: String) {
        if (url.startsWith("dsha://file/"))
            url.removePrefix("dsha://file/").takeIf(AttachmentStore::valid)?.let(ids::add)
    }
    deliveredFileLinkParser
        .parse(text)
        .accept(
            object : AbstractVisitor() {
                override fun visit(link: Link) {
                    add(link.destination)
                    visitChildren(link)
                }

                override fun visit(image: Image) {
                    add(image.destination)
                    visitChildren(image)
                }
            },
        )
    return ids.toList()
}

internal fun conversationFileIds(entry: ChatEntry): List<String> {
    if (entry.type !in visibleWorkMessageKinds) return emptyList()
    // "file" is the dedicated, visible AttachmentCard message emitted by publish_file.
    return (entry.images +
            entry.files +
            if (entry.type == "assistant") deliveredAttachmentIds(entry.text) else emptyList())
        .filter(AttachmentStore::valid)
        .distinct()
}

internal fun conversationFileReferences(
    messages: List<ChatEntry>,
    messageOffset: Int = 0,
    attachmentIds: (ChatEntry) -> List<String> = ::conversationFileIds,
): List<ConversationFileReference> {
    val refs = linkedMapOf<String, ConversationFileReference>()
    val uploadedImages = hashSetOf<String>()
    for (index in messages.indices.reversed()) {
        val entry = messages[index]
        if (entry.type == "user") uploadedImages += entry.images
        attachmentIds(entry).forEach { id ->
            refs.putIfAbsent(
                id,
                ConversationFileReference(
                    id,
                    entry.type == "user",
                    messageOffset + index,
                    entry.taskId,
                    entry.type,
                ),
            )
        }
    }
    return refs.values.map { it.copy(uploadedImage = it.uploaded && it.id in uploadedImages) }
}

/**
 * Read only referenced copies: unpublished uploads, drafts and project trees are not enumerated.
 * The file-library page retains its own cache; one-shot callers get an independent fresh read.
 */
internal suspend fun loadWorkConversationFiles(
    context: Context,
    sessions: List<ConversationFilesSession>,
): List<ConversationFileItem> {
    val cache = ConversationFileCache()
    return cache.loadWork(context, cache.prepareWork(sessions))
}

private val chatMediaId = Regex("(?:[a-f0-9]{64}|video-[a-f0-9]{32})")
private val chatMediaKinds = setOf("image", "sticker", "audio", "file", "video")

internal fun conversationChatFileParts(message: JSONObject): List<JSONObject> {
    if (message.optString("status") != "sent") return emptyList()
    val parts =
        when (val value = message.opt("parts")) {
            is JSONArray -> value.completionObjects()
            is String ->
                runCatching { JSONArray(value).completionObjects() }.getOrDefault(emptyList())
            else -> emptyList()
        }
    // Do not follow quoted/forwarded payloads, sticker libraries or role avatars.
    return parts.filter {
        it.optString("type") in chatMediaKinds && it.optString("id").matches(chatMediaId)
    }
}

internal suspend fun loadChatConversationFiles(
    context: Context,
    client: RoleChatClient,
    service: String,
    rooms: List<ConversationFilesRoom>,
): List<ConversationFileItem> {
    if (service == "local")
        return loadLocalConversationChatFiles(NativeChatService.get(context).store)
    return conversationChatFileItems(
        client.cachedFileMessages(
            service,
            rooms.map { chatJson("id" to it.id, "name" to it.name) },
        ),
        service,
        null,
    )
}

internal suspend fun loadLocalConversationChatFiles(
    store: ChatDatabase,
): List<ConversationFileItem> =
    conversationChatFileItems(
        store.rows(
            "SELECT m.*,COALESCE(p.name,r.name,'') AS room_name FROM messages m " +
                "JOIN rooms r ON r.id=m.room LEFT JOIN roles p ON p.id=r.peer " +
                "WHERE m.status='sent' ORDER BY m.seq DESC LIMIT 2000",
        ),
        "local",
        store,
    )

private suspend fun conversationChatFileItems(
    messages: List<JSONObject>,
    service: String,
    store: ChatDatabase?,
): List<ConversationFileItem> {
    val references =
        messages
            .sortedWith(
                compareByDescending<JSONObject> { it.optLong("stamp") }
                    .thenByDescending { it.optLong("seq") },
            )
            .flatMap { message ->
                conversationChatFileParts(message).map { part -> message to part }
            }
    val metadata =
        if (store == null) emptyMap()
        else {
            val ids = references.map { it.second.getString("id") }.distinct()
            ids.chunked(400)
                .flatMap { chunk ->
                    currentCoroutineContext().ensureActive()
                    store.rows(
                        "SELECT * FROM files WHERE id IN (${chunk.joinToString(",") { "?" }})",
                        *chunk.toTypedArray(),
                    )
                }
                .associateBy { it.getString("id") }
        }
    return references
        .mapNotNull { (message, part) ->
            currentCoroutineContext().ensureActive()
            val id = part.getString("id")
            val info = metadata[id] ?: part
            if (store != null && !id.startsWith("video-") && id !in metadata) return@mapNotNull null
            val mime =
                info.optString("mime").ifBlank {
                    when (part.optString("type")) {
                        "image",
                        "sticker" -> "image/*"
                        "audio" -> "audio/*"
                        "video" -> "video/mp4"
                        else -> "application/octet-stream"
                    }
                }
            ConversationFileItem(
                "chat:$service:$id",
                id,
                info.optString("name").ifBlank { "attachment" },
                mime,
                info.optLong("size"),
                message.optString("room_name"),
                message.optLong("stamp"),
                message.optString("author") == "user",
                chatService = service,
                chatRoom = message.optString("room"),
                chatMessageId = message.optString("id"),
            )
        }
        .distinctBy { it.key }
}

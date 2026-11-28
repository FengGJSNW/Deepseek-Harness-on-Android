package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConversationFileCacheTest {
    @get:Rule val directory = TemporaryFolder()

    private fun id() = UUID.randomUUID().toString()

    private val context
        get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun ordinaryStreamingKeepsThePreparedKeyAndUnchangedMessagesAreNotReparsed() = runBlocking {
        var parses = 0
        val cache =
            ConversationFileCache(
                attachmentIds = {
                    parses++
                    conversationFileIds(it)
                },
            )
        val owner = id()
        val input = id()
        val output = id()
        val upload = ChatEntry("user", "", files = listOf(input), taskId = "upload-task")
        fun session(text: String) =
            ConversationFilesSession(
                owner,
                "Work",
                listOf(upload, ChatEntry("assistant", text)),
                messageOffset = 400,
            )
        val before = cache.prepareWork(listOf(session("first token")))
        val after = cache.prepareWork(listOf(session("first token and another")))
        assertEquals(before, after)
        assertEquals(3, parses)
        assertEquals(400, after.single().references.single().messageIndex)
        val delivery = cache.prepareWork(listOf(session("[Report](dsha://file/$output)")))
        assertEquals(setOf(input, output), delivery.single().references.map { it.id }.toSet())
        assertEquals(401, delivery.single().references.first().messageIndex)
        assertEquals(4, parses)
    }

    @Test
    fun newestSourceUsesAbsoluteIndexAndKeepsTheExistingLegacyRule() = runBlocking {
        val file = id()
        val legacy = id()
        val messages =
            listOf(
                ChatEntry("user", "", images = listOf(legacy), files = listOf(file)),
                ChatEntry("terminal", "[Tool](dsha://file/${id()})", files = listOf(id())),
                ChatEntry("assistant", "[Report](dsha://file/$file)", taskId = "delivery-task"),
                ChatEntry("user", "", files = listOf(legacy), taskId = "later-task"),
            )
        val refs =
            ConversationFileCache()
                .prepareWork(
                    listOf(ConversationFilesSession(id(), "Work", messages, messageOffset = 900)),
                )
                .single()
                .references
        assertEquals(setOf(file, legacy), refs.map { it.id }.toSet())
        val delivered = refs.single { it.id == file }
        assertEquals(902, delivered.messageIndex)
        assertEquals("delivery-task", delivered.taskId)
        assertEquals("assistant", delivered.messageType)
        assertFalse(delivered.uploaded)
        val image = refs.single { it.id == legacy }
        assertEquals(903, image.messageIndex)
        assertEquals("later-task", image.taskId)
        assertTrue(image.uploadedImage)
    }

    @Test
    fun metadataReuseUpdatesSourcesAndRealFileChangesInvalidateIt() = runBlocking {
        val owner = id()
        val store = AttachmentStore(context)
        val file =
            store.save("data".byteInputStream(), owner, "original.bin", "application/octet-stream")
        var reads = 0
        val cache =
            ConversationFileCache(
                readMetadata = { source, attachment ->
                    reads++
                    source.get(attachment)
                },
            )
        suspend fun load(title: String = "Before", offset: Int = 0) =
            cache.loadWork(
                context,
                cache.prepareWork(
                    listOf(
                        ConversationFilesSession(
                            owner,
                            title,
                            listOf(ChatEntry("user", "", files = listOf(file.id), taskId = "task")),
                            offset,
                        ),
                    ),
                ),
            )
        assertEquals("Before", load().single().conversation)
        val moved = load("After", 20).single()
        assertEquals(1, reads)
        assertEquals("After", moved.conversation)
        assertEquals(20, moved.workMessageIndex)
        assertEquals("task", moved.workTaskId)
        assertEquals("user", moved.workMessageType)
        store.file(file.id).appendText("more")
        load()
        assertEquals(2, reads)
        val metadata = File(context.filesDir, "attachments/${file.id}/metadata.json")
        metadata.writeText(
            JSONObject(metadata.readText()).put("name", "renamed-longer.bin").toString(),
        )
        assertEquals("renamed-longer.bin", load().single().name)
        assertEquals(3, reads)
        assertTrue(store.file(file.id).delete())
        assertTrue(load().isEmpty())
        File(context.filesDir, "attachments/${file.id}/content").writeText("restored")
        assertEquals("renamed-longer.bin", load().single().name)
        assertEquals(5, reads)
    }

    @Test
    fun ownershipAndNewAttachmentDirectoriesInvalidateLegacyFallback() = runBlocking {
        val owner = id()
        val other = id()
        val store = AttachmentStore(context)
        val file =
            store.save("data".byteInputStream(), owner, "private.bin", "application/octet-stream")
        val cache = ConversationFileCache()
        suspend fun load(session: String, attachment: String) =
            cache.loadWork(
                context,
                cache.prepareWork(
                    listOf(
                        ConversationFilesSession(
                            session,
                            "Work",
                            listOf(ChatEntry("user", "", images = listOf(attachment))),
                        ),
                    ),
                ),
            )
        assertEquals(file.id, load(owner, file.id).single().id)
        assertTrue(load(other, file.id).isEmpty())
        val legacy = id()
        File(context.filesDir, "screens/$legacy.jpg").apply {
            parentFile!!.mkdirs()
            writeText("image")
        }
        assertTrue(load(owner, legacy).single().legacyImage)
        val attachmentDirectory = File(context.filesDir, "attachments/$legacy")
        assertTrue(attachmentDirectory.mkdir())
        assertTrue(load(owner, legacy).isEmpty())
        assertTrue(attachmentDirectory.delete())
        assertTrue(load(owner, legacy).single().legacyImage)
    }

    @Test
    fun metadataUsesAnLruBoundAndNewPageRereadsSameStampRestores() = runBlocking {
        val owner = id()
        val store = AttachmentStore(context)
        val files =
            (0..2).map {
                store.save(
                    "data".byteInputStream(),
                    owner,
                    "name$it.bin",
                    "application/octet-stream",
                )
            }
        var reads = 0
        fun cache() =
            ConversationFileCache(
                metadataLimit = 2,
                readMetadata = { source, attachment ->
                    reads++
                    source.get(attachment)
                },
            )
        suspend fun load(cache: ConversationFileCache, file: LocalAttachment) =
            cache.loadWork(
                context,
                cache.prepareWork(
                    listOf(
                        ConversationFilesSession(
                            owner,
                            "Work",
                            listOf(ChatEntry("file", "", files = listOf(file.id))),
                        ),
                    ),
                ),
            )
        val current = cache()
        load(current, files[0])
        load(current, files[1])
        load(current, files[0])
        load(current, files[2])
        load(current, files[1])
        assertEquals(4, reads)
        val metadata = File(context.filesDir, "attachments/${files[1].id}/metadata.json")
        val stamp = metadata.lastModified()
        metadata.writeText(metadata.readText().replace("name1.bin", "same1.bin"))
        assertTrue(metadata.setLastModified(stamp))
        assertEquals("name1.bin", load(current, files[1]).single().name)
        assertEquals("same1.bin", load(cache(), files[1]).single().name)
        assertEquals(5, reads)
    }

    @Test
    fun candidateRetentionIsBoundedWithoutTruncatingResults() = runBlocking {
        var parses = 0
        val cache =
            ConversationFileCache(
                attachmentIds = {
                    parses++
                    conversationFileIds(it)
                },
            )
        val messages = (0..200).map { ChatEntry("file", "", files = listOf(id())) }
        val session = ConversationFilesSession(id(), "Work", messages)
        assertEquals(201, cache.prepareWork(listOf(session)).single().references.size)
        assertEquals(201, parses)
        assertEquals(201, cache.prepareWork(listOf(session)).single().references.size)
        assertEquals(202, parses)
        val sessions =
            (0..100).map {
                ConversationFilesSession(
                    id(),
                    "Work",
                    listOf(ChatEntry("file", "", files = listOf(id()))),
                )
            }
        cache.prepareWork(sessions)
        val before = parses
        assertEquals(101, cache.prepareWork(sessions).size)
        assertEquals(before + 1, parses)
    }

    @Test
    fun cancellationPropagatesAndIsNeverCachedAsAMissingFile() = runBlocking {
        val owner = id()
        val store = AttachmentStore(context)
        val file =
            store.save("data".byteInputStream(), owner, "file.bin", "application/octet-stream")
        var reads = 0
        val cache =
            ConversationFileCache(
                readMetadata = { source, attachment ->
                    reads++
                    if (reads == 1) throw CancellationException("cancel read")
                    source.get(attachment)
                },
            )
        val candidates =
            cache.prepareWork(
                listOf(
                    ConversationFilesSession(
                        owner,
                        "Work",
                        listOf(ChatEntry("file", "", files = listOf(file.id))),
                    ),
                ),
            )
        try {
            cache.loadWork(context, candidates)
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            // A later request must retry instead of receiving a cached missing result.
        }
        assertEquals(file.id, cache.loadWork(context, candidates).single().id)
        assertEquals(2, reads)
    }

    @Test
    fun remoteSameTimestampAttachmentsKeepTheNewestMessageSequence() = runBlocking {
        val service = "file-source-${id()}"
        val room = id()
        val file = "a".repeat(64)
        val preferences = context.getSharedPreferences("role-chat-client", Context.MODE_PRIVATE)
        fun message(messageId: String, sequence: Long) =
            chatJson(
                "id" to messageId,
                "room" to room,
                "seq" to sequence,
                "stamp" to 100L,
                "status" to "sent",
                "author" to "user",
                "parts" to
                    JSONArray().put(chatJson("type" to "file", "id" to file, "name" to "file.bin")),
            )
        // Downloaded history is stored oldest first; millisecond timestamps can be identical.
        preferences
            .edit()
            .putString(
                "history.$service.$room",
                JSONArray()
                    .put(message("old-source", 10L))
                    .put(message("new-source", 11L))
                    .toString(),
            )
            .commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val client = RoleChatClient(context, scope)
            val item =
                loadChatConversationFiles(
                        context,
                        client,
                        service,
                        listOf(ConversationFilesRoom(room, "Remote", 11, "sent", 100)),
                    )
                    .single()
            assertEquals(file, item.id)
            assertEquals(service, item.chatService)
            assertEquals(room, item.chatRoom)
            assertEquals("new-source", item.chatMessageId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun localChatRecordsCarryRealRoomAndMessageIds() = runBlocking {
        val store = ChatDatabase(directory.newFolder())
        try {
            store.tx {
                store.edit("role", chatJson("id" to "role", "room" to "room", "name" to "Chat"))
            }
            val file =
                store
                    .upload("data".toByteArray(), "file.bin", "application/octet-stream")
                    .getString("id")
            store.tx {
                store.append(
                    "room",
                    "user",
                    JSONArray().put(chatJson("type" to "file", "id" to file)),
                    id = "source-message",
                )
            }
            val item = loadLocalConversationChatFiles(store).single()
            assertEquals("local", item.chatService)
            assertEquals("room", item.chatRoom)
            assertEquals("source-message", item.chatMessageId)
            assertEquals(-1, item.workMessageIndex)
        } finally {
            store.db.close()
        }
    }
}

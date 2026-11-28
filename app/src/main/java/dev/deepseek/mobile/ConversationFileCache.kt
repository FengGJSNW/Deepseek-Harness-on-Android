package dev.deepseek.mobile

import android.content.Context
import java.io.File
import java.util.IdentityHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Owned by one visible file-library page, never persisted or shared with background work. */
internal class ConversationFileCache(
    private val attachmentIds: (ChatEntry) -> List<String> = ::conversationFileIds,
    private val readMetadata: (AttachmentStore, String) -> LocalAttachment = { store, id ->
        store.get(id)
    },
    private val metadataLimit: Int = 2048,
) {
    init {
        require(metadataLimit > 0)
    }

    private val mutex = Mutex()
    private var candidates = emptyMap<String, IdentityHashMap<ChatEntry, List<String>>>()
    private val metadata = LinkedHashMap<MetadataKey, CachedFile>(16, .75f, true)

    /** Call after coalescing on Default; plain streamed text never enters the returned key. */
    suspend fun prepareWork(
        sessions: List<ConversationFilesSession>,
    ): List<ConversationFilesCandidates> = mutex.withLock {
        val job = currentCoroutineContext()
        val next = linkedMapOf<String, IdentityHashMap<ChatEntry, List<String>>>()
        var retainedIds = 0
        val result = sessions.mapIndexed { sessionIndex, session ->
            job.ensureActive()
            val previous = candidates[session.id]
            val retained = IdentityHashMap<ChatEntry, List<String>>()
            val references =
                conversationFileReferences(session.messages, session.messageOffset) { entry ->
                    job.ensureActive()
                    val ids = previous?.get(entry) ?: attachmentIds(entry)
                    // Oversized input is still returned in full; only cache retention is bounded.
                    if (
                        sessionIndex < 100 &&
                            retained.size < 200 &&
                            retainedIds + ids.size <= 20_000
                    ) {
                        retained[entry] = ids
                        retainedIds += ids.size
                    }
                    ids
                }
            if (sessionIndex < 100) next[session.id] = retained
            ConversationFilesCandidates(session.id, session.title, references)
        }
        job.ensureActive()
        candidates = next
        result
    }

    /** Call on IO only when prepared candidates change. File stamps avoid repeated JSON reads. */
    suspend fun loadWork(
        context: Context,
        sessions: List<ConversationFilesCandidates>,
    ): List<ConversationFileItem> = mutex.withLock {
        val job = currentCoroutineContext()
        val store = AttachmentStore(context)
        val root = File(context.filesDir, "attachments").canonicalFile
        val result = mutableListOf<ConversationFileItem>()
        for (session in sessions) {
            job.ensureActive()
            for (reference in session.references) {
                job.ensureActive()
                val key = MetadataKey(root.path, session.id, reference.id, reference.uploadedImage)
                val file =
                    try {
                        require(AttachmentStore.valid(reference.id))
                        val directory = File(root, reference.id)
                        require(directory.canonicalFile == directory.absoluteFile)
                        val content = File(directory, "content")
                        require(content.canonicalFile == content.absoluteFile)
                        val legacy = File(context.filesDir, "screens/${reference.id}.jpg")
                        val stamp =
                            FileStamp(
                                directory.exists(),
                                diskStamp(File(directory, "metadata.json")),
                                diskStamp(content),
                                if (reference.uploadedImage && !directory.exists())
                                    diskStamp(legacy)
                                else null,
                            )
                        val cached = metadata[key]
                        if (cached != null && cached.stamp == stamp) {
                            check(cached.attachment.sessionId == session.id)
                            if (cached.legacyImage)
                                require(legacy.canonicalFile == legacy.absoluteFile)
                            cached
                        } else {
                            metadata.remove(key)
                            val loaded =
                                if (reference.uploadedImage && !stamp.directoryExists) {
                                    check(
                                        legacy.isFile &&
                                            legacy.canonicalFile == legacy.absoluteFile,
                                    )
                                    CachedFile(
                                        stamp,
                                        LocalAttachment(
                                            reference.id,
                                            session.id,
                                            "image.jpg",
                                            "image/jpeg",
                                            legacy.length(),
                                        ),
                                        legacy.lastModified(),
                                        legacyImage = true,
                                    )
                                } else {
                                    val info = readMetadata(store, reference.id)
                                    check(info.sessionId == session.id)
                                    val stored = store.file(reference.id)
                                    CachedFile(
                                        stamp,
                                        info,
                                        stored.lastModified(),
                                        legacyImage = false,
                                    )
                                }
                            job.ensureActive()
                            metadata[key] = loaded
                            while (metadata.size > metadataLimit) metadata.remove(
                                metadata.keys.first(),
                            )
                            loaded
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        metadata.remove(key)
                        null
                    }
                job.ensureActive()
                if (file != null)
                    result +=
                        ConversationFileItem(
                            "work:${reference.id}",
                            reference.id,
                            file.attachment.name,
                            file.attachment.mime,
                            file.attachment.size,
                            session.title,
                            file.updatedAt,
                            reference.uploaded,
                            workSession = session.id,
                            legacyImage = file.legacyImage,
                            workMessageIndex = reference.messageIndex,
                            workTaskId = reference.taskId,
                            workMessageType = reference.messageType,
                        )
            }
        }
        result.distinctBy { it.key }
    }

    private data class MetadataKey(
        val root: String,
        val session: String,
        val id: String,
        val uploadedImage: Boolean,
    )

    private data class DiskStamp(
        val exists: Boolean,
        val isFile: Boolean,
        val length: Long,
        val modified: Long,
    )

    private data class FileStamp(
        val directoryExists: Boolean,
        val metadata: DiskStamp,
        val content: DiskStamp,
        val legacy: DiskStamp?,
    )

    private data class CachedFile(
        val stamp: FileStamp,
        val attachment: LocalAttachment,
        val updatedAt: Long,
        val legacyImage: Boolean,
    )

    private fun diskStamp(file: File) =
        DiskStamp(file.exists(), file.isFile, file.length(), file.lastModified())
}

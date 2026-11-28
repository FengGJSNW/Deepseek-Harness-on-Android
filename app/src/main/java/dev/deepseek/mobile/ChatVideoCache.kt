package dev.deepseek.mobile

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** App-private, disposable video storage. Ordinary permanent attachments are never touched. */
internal class ChatVideoCache(
    directory: File,
    private val policy: ChatVideoPolicy = ChatVideoPolicy(),
    private val uptimeNanos: () -> Long = System::nanoTime,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val root = directory.canonicalFile
    private val pinned = mutableMapOf<String, Int>()
    private val importing = Semaphore(1)
    private val activeImports = mutableSetOf<String>()
    private val playbackHandoffs = mutableMapOf<String, Long>()

    data class Entry(val id: String, val size: Long, val file: File)

    inner class Lease internal constructor(val entry: Entry) : Closeable {
        private var closed = false

        override fun close() =
            synchronized(this@ChatVideoCache) {
                if (!closed) {
                    closed = true
                    val count = pinned.getValue(entry.id) - 1
                    if (count == 0) pinned.remove(entry.id) else pinned[entry.id] = count
                    prune()
                }
            }
    }

    init {
        check(root.isDirectory || root.mkdirs()) { "无法创建视频缓存目录" }
        prune()
    }

    /** Takes ownership of input; caller should already have checked the transport/source policy. */
    fun importVideo(
        turn: ChatTurnRequest,
        input: InputStream,
        declaredBytes: Long? = null,
        forPlayback: Boolean = false,
    ): Entry = input.use { source ->
        turn.checkActive()
        if (declaredBytes != null) policy.checkInput(declaredBytes)
        val id = UUID.randomUUID().toString().replace("-", "")
        val partial = child(id, "part")
        val target = child(id, "video")
        if (!importing.tryAcquire()) {
            throw ChatVideoException("cache_busy", "正在接收另一个视频，请稍后重试。")
        }
        var created = false
        try {
            synchronized(this) {
                // Reserve before bytes arrive; other imports fail immediately rather than queue.
                makeRoom(policy.maxInputBytes, 1)
                check(!target.exists() && partial.createNewFile()) { "视频缓存名称冲突" }
                created = true
                activeImports.add(id)
            }
            var size = 0L
            // Never hold the metadata monitor while a slow network source is being copied.
            partial.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    turn.checkActive()
                    val count = source.read(buffer)
                    turn.checkActive()
                    if (count < 0) break
                    if (count == 0) continue
                    size += count
                    policy.checkInput(size)
                    output.write(buffer, 0, count)
                }
            }
            turn.checkActive()
            policy.checkInput(size)
            if (declaredBytes != null && declaredBytes != size) {
                throw ChatVideoException("invalid_media", "视频长度与声明不符，可能未传输完整。")
            }
            synchronized(this) {
                check(partial.setLastModified(now())) { "无法保存视频缓存时间" }
                check(partial.renameTo(target)) { "无法完成视频缓存写入" }
                if (forPlayback) protectPlayback(id)
            }
            turn.checkActive()
            Entry(id, size, target)
        } catch (error: Throwable) {
            synchronized(this) { playbackHandoffs.remove(id) }
            try {
                if (created) {
                    Files.deleteIfExists(partial.toPath())
                    Files.deleteIfExists(target.toPath())
                }
            } catch (cleanup: Exception) {
                error.addSuppressed(cleanup)
            }
            throw error
        } finally {
            synchronized(this) { activeImports.remove(id) }
            importing.release()
        }
    }

    @Synchronized
    fun metadata(id: String): Entry? {
        if (!ID.matches(id)) return null
        prune()
        val file = child(id, "video")
        if (!file.isFile) return null
        return Entry(id, file.length(), file)
    }

    @Synchronized
    fun acquire(id: String): Lease {
        val entry = metadata(id) ?: throw ChatVideoException("expired", "视频缓存已过期，请重新发送视频。")
        pinned[id] = (pinned[id] ?: 0) + 1
        return Lease(entry)
    }

    /** Bounded handoff to an external player; does not retain a descriptor or start a timer. */
    @Synchronized
    fun borrowForPlayback(id: String): File {
        val entry = metadata(id) ?: throw ChatVideoException("expired", "视频缓存已过期，请重新发送视频。")
        protectPlayback(id)
        return entry.file
    }

    private fun protectPlayback(id: String) {
        playbackHandoffs[id] = uptimeNanos() + PLAYBACK_HANDOFF_NANOS
    }

    /**
     * Only for a bounded OneBot wire request; no history payload should call this speculatively.
     */
    fun readBytes(turn: ChatTurnRequest, id: String): ByteArray =
        acquire(id).use { lease ->
            policy.checkInput(lease.entry.size)
            val bytes = ByteArray(lease.entry.size.toInt())
            lease.entry.file.inputStream().use { input ->
                var offset = 0
                while (offset < bytes.size) {
                    turn.checkActive()
                    val count = input.read(bytes, offset, minOf(32 * 1024, bytes.size - offset))
                    if (count < 0) {
                        throw ChatVideoException("invalid_media", "视频缓存已被截断，请重新发送。")
                    }
                    offset += count
                }
                turn.checkActive()
                if (input.read() != -1) {
                    throw ChatVideoException("invalid_media", "视频缓存大小已改变，请重新发送。")
                }
            }
            turn.checkActive()
            bytes
        }

    @Synchronized fun prune() = makeRoom(0, 0)

    private fun child(id: String, extension: String): File {
        require(ID.matches(id)) { "无效的视频缓存标识" }
        val file = File(root, "$id.$extension")
        check(file.canonicalFile.parentFile == root && !Files.isSymbolicLink(file.toPath())) {
            "视频缓存路径无效"
        }
        return file
    }

    private fun owned(): List<File> =
        root.listFiles().orEmpty().filter {
            OWNED.matches(it.name) && !Files.isSymbolicLink(it.toPath()) && it.isFile
        }

    private fun makeRoom(reserveBytes: Long, reserveEntries: Int) {
        val time = now()
        val uptime = uptimeNanos()
        playbackHandoffs.entries.removeAll { it.value - uptime <= 0 }
        var files = owned()
        for (file in files) {
            val id = file.name.substringBefore('.')
            if (id in pinned || id in activeImports || id in playbackHandoffs) continue
            val age = time - file.lastModified()
            // Active imports are protected; other .part files were abandoned before this process.
            if (file.extension == "part" || age >= policy.cacheTtlMillis || age < 0) {
                Files.deleteIfExists(file.toPath())
            }
        }
        files = owned().sortedBy { it.lastModified() }
        var bytes = files.sumOf { it.length() }
        var count = files.size
        for (file in files) {
            if (
                bytes + reserveBytes <= policy.maxCacheBytes &&
                    count + reserveEntries <= policy.maxCacheEntries
            )
                break
            val id = file.name.substringBefore('.')
            if (id in pinned || id in activeImports || id in playbackHandoffs) continue
            val size = file.length()
            Files.deleteIfExists(file.toPath())
            bytes -= size
            count--
        }
        if (
            bytes + reserveBytes > policy.maxCacheBytes ||
                count + reserveEntries > policy.maxCacheEntries
        ) {
            throw ChatVideoException("cache_busy", "视频缓存正在使用，请稍后重试。")
        }
    }

    companion object {
        private val ID = Regex("[a-f0-9]{32}")
        private val OWNED = Regex("[a-f0-9]{32}\\.(video|part)")
        private val PLAYBACK_HANDOFF_NANOS = TimeUnit.MINUTES.toNanos(2)
    }
}

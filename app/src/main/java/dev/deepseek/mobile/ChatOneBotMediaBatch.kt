package dev.deepseek.mobile

import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject

/** One action's bounded attachments. Staging never writes the permanent attachment store. */
internal class ChatOneBotMediaBatch {
    private data class Staged(
        val id: String,
        val hash: String,
        val bytes: ByteArray,
        val name: String,
        val mime: String,
    ) {
        fun metadata() =
            chatJson(
                "id" to id,
                "hash" to hash,
                "size" to bytes.size,
                "name" to name.take(180),
                "mime" to mime,
            )
    }

    private val staged = linkedMapOf<String, Staged>()
    private val newHashes = linkedSetOf<String>()
    private var consumed = 0L
    private var count = 0
    private var committedStore: ChatDatabase? = null
    private var commitStarted = false

    val remainingBytes: Long
        get() = MAX_BYTES - consumed

    /** Videos consume the same action budget, but live in the independent disposable cache. */
    fun consume(bytes: Long) {
        check(!commitStarted) { "媒体批次已提交" }
        require(bytes > 0 && bytes <= remainingBytes) { "单次动作媒体总量不能超过 8 MiB，且不能为空" }
        require(count < MAX_MEDIA) { "单次动作最多包含 4 个媒体附件" }
        consumed += bytes
        count++
    }

    fun stage(bytes: ByteArray, name: String, mime: String): JSONObject {
        consume(bytes.size.toLong())
        val snapshot = bytes.copyOf()
        val hash = digest(snapshot)
        // ChatDatabase.upload hashes the full original name, then truncates its stored label.
        val id = digest((hash + "\u0000" + name + "\u0000" + mime).toByteArray())
        val item = Staged(id, hash, snapshot, name, mime)
        staged[id] = item
        return item.metadata()
    }

    /** Detached metadata for validParts; callers cannot mutate the staged upload. */
    fun metadata(id: String): JSONObject? = staged[id]?.metadata()

    /** Must run once inside the caller's message transaction, after scope/cancellation checks. */
    fun commit(store: ChatDatabase) =
        synchronized(store) {
            check(!commitStarted) { "媒体批次不可重复提交" }
            check(store.db.inTransaction()) { "媒体必须随消息事务提交" }
            committedStore = store
            commitStarted = true
            try {
                for (item in staged.values) {
                    val file = ownedBlob(store, item.hash)
                    // Track before upload: a failing SQL write can still leave a newly created
                    // blob.
                    if (!file.exists()) newHashes.add(item.hash)
                    val saved = store.upload(item.bytes, item.name, item.mime)
                    check(saved.getString("id") == item.id) { "媒体标识不一致" }
                }
            } finally {
                staged.clear()
            }
        }

    /**
     * Call in finally after the outer transaction has ended. An existing blob or any committed hash
     * reference survives. The store monitor serializes this with its ordinary upload path.
     */
    fun rollbackFiles(store: ChatDatabase) =
        synchronized(store) {
            check(committedStore == null || committedStore === store) { "媒体批次归属不匹配" }
            check(!store.db.inTransaction()) { "清理必须在消息事务结束后执行" }
            staged.clear()
            val pending = newHashes.iterator()
            while (pending.hasNext()) {
                val hash = pending.next()
                val file = ownedBlob(store, hash)
                if (store.rows("SELECT 1 FROM files WHERE hash=? LIMIT 1", hash).isEmpty()) {
                    Files.deleteIfExists(file.toPath())
                }
                pending.remove()
            }
        }

    private fun ownedBlob(store: ChatDatabase, hash: String): File {
        check(hash.matches(Regex("[a-f0-9]{64}")))
        val root = store.blobs.canonicalFile
        val file = File(root, hash)
        check(file.canonicalFile.parentFile == root && !Files.isSymbolicLink(file.toPath())) {
            "媒体缓存路径无效"
        }
        return file
    }

    companion object {
        const val MAX_BYTES = 8L * 1024 * 1024
        const val MAX_MEDIA = 4
    }
}

/** Preflight the whole incoming action before any download, decoding or permanent write. */
internal object ChatOneBotMessageLimits {
    const val MAX_DEPTH = 8
    const val MAX_SEGMENTS = 256
    const val MAX_TEXT = 65536
    const val MAX_NODES = 64
    const val MAX_URL = 4096
    // Allow per-part padding overhead while bounding the aggregate encoded payload to about 11 MiB.
    const val MAX_BASE64_CHARS = (8 * 1024 * 1024 + 2) / 3 * 4 + ChatOneBotMediaBatch.MAX_MEDIA * 4

    fun check(value: Any, autoEscape: Boolean = false) {
        var segments = 0
        var textChars = 0
        var media = 0
        var nodes = 0
        var encodedChars = 0L
        var decodedBytes = 0L

        fun text(value: String) {
            require(value.length <= MAX_TEXT - textChars) { "单次动作文字总量不能超过 65536 字符" }
            textChars += value.length
        }

        fun source(data: JSONObject) {
            media++
            require(media <= ChatOneBotMediaBatch.MAX_MEDIA) { "单次动作最多包含 4 个媒体附件" }
            val file = data.opt("file")
            val url = data.opt("url")
            require(file == null || file === JSONObject.NULL || file is String) { "媒体来源无效" }
            require(url == null || url === JSONObject.NULL || url is String) { "媒体 URL 无效" }
            val ref = (file as? String).orEmpty().ifBlank { (url as? String).orEmpty() }
            require(ref.isNotBlank()) { "媒体来源不能为空" }
            require(!ref.startsWith("file:", ignoreCase = true)) { "不接受本地文件 URI" }
            if (ref.startsWith("base64://")) {
                val size = ref.length - 9
                require(size > 0 && size <= MAX_BASE64_CHARS - encodedChars) { "媒体编码总量过大" }
                encodedChars += size
                val padding =
                    when {
                        ref.endsWith("==") -> 2
                        ref.endsWith("=") -> 1
                        else -> 0
                    }
                decodedBytes += size.toLong() * 3 / 4 - padding
                require(decodedBytes in 1..ChatOneBotMediaBatch.MAX_BYTES) { "媒体总量超过 8 MiB" }
            } else require(ref.length <= MAX_URL) { "媒体 URL 过长" }
            if (url is String && url.isNotBlank() && url != ref) {
                require(url.length <= MAX_URL && !url.startsWith("file:", ignoreCase = true)) {
                    "媒体 URL 无效"
                }
            }
        }

        fun visit(value: Any, depth: Int) {
            require(depth <= MAX_DEPTH) { "消息嵌套过深" }
            when (value) {
                is String -> {
                    if (autoEscape) {
                        require(++segments <= MAX_SEGMENTS) { "消息段过多" }
                        text(value)
                    } else visit(ChatOneBotCodec.parse(value), depth)
                }
                is JSONArray -> {
                    require(value.length() <= MAX_SEGMENTS - segments) { "消息段过多" }
                    for (i in 0 until value.length()) visit(value.getJSONObject(i), depth)
                }
                is JSONObject -> {
                    require(++segments <= MAX_SEGMENTS) { "消息段过多" }
                    val data = value.getJSONObject("data")
                    when (value.getString("type")) {
                        "text" -> {
                            val content = data.get("text")
                            require(content is String) { "消息文字无效" }
                            text(content)
                        }
                        "node" -> {
                            require(++nodes <= MAX_NODES) { "转发节点过多" }
                            if (data.has("content")) visit(data.get("content"), depth + 1)
                            else require(data.has("id")) { "转发节点缺少内容" }
                        }
                        "image",
                        "record",
                        "video",
                        "file",
                        "sticker" -> source(data)
                    }
                }
                else -> error("消息格式无效")
            }
        }
        visit(value, 0)
    }
}

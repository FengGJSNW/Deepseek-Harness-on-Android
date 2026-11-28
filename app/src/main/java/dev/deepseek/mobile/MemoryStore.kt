package dev.deepseek.mobile

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

data class MemorySnapshot(
    val scope: String,
    val projectId: String,
    val text: String,
    val sha256: String,
) {
    val filename
        get() =
            when (scope) {
                "global" -> "memory.md"
                "persona" -> "persona_memory.md"
                else -> "workplace_memory.md"
            }

    val logicalPath
        get() =
            if (scope == "global") "/dev.deepseek.mobile/memory.md"
            else if (scope == "persona") "/dev.deepseek.mobile/persona_memory.md"
            else "/dev.deepseek.mobile/projects/$projectId/workplace_memory.md"

    /** Full-file SHA is retained even when text is only a bounded page. */
    fun readRange(
        startLine: Int = 1,
        endLine: Int? = null,
        maxChars: Int = 4000,
        offset: Int? = null,
        full: Boolean = false,
    ): JSONObject {
        require(startLine >= 1 && (endLine == null || endLine >= startLine)) {
            "记忆行范围无效"
        }
        require(maxChars > 0 && (offset == null || offset >= 0)) { "记忆读取上限或偏移无效" }
        val starts = memoryLineStarts(text)
        var begin =
            if (full) 0
            else offset?.coerceAtMost(text.length) ?: starts.getOrNull(startLine - 1) ?: text.length
        if (
            begin > 0 &&
                begin < text.length &&
                text[begin].isLowSurrogate() &&
                text[begin - 1].isHighSurrogate()
        )
            begin--
        val firstLine = starts.indexOfLast { it <= begin } + 1
        require(full || endLine == null || endLine >= firstLine) { "结束行早于读取偏移" }
        val lastLine =
            endLine ?: (firstLine.toLong() + 39).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val lineEnd = starts.getOrNull(lastLine) ?: text.length
        var end = if (full) text.length else minOf(lineEnd, begin + maxChars.coerceAtMost(8000))
        if (
            end > begin &&
                end < text.length &&
                text[end - 1].isHighSurrogate() &&
                text[end].isLowSurrogate()
        )
            end--
        // Reject a budget too small for one complete character instead of returning a stuck page.
        require(end > begin || begin == text.length) { "读取上限不足以容纳一个完整字符" }
        return json()
            .put("text", text.substring(begin, end))
            .put("startLine", firstLine)
            .put("endLine", starts.indexOfLast { it <= (end - 1).coerceAtLeast(begin) } + 1)
            .put("offset", begin)
            .put("nextOffset", if (end < text.length) end else JSONObject.NULL)
            .put("totalChars", text.length)
            .put("totalLines", starts.size)
            .put("totalBytes", text.toByteArray(Charsets.UTF_8).size)
            .put("truncated", begin > 0 || end < text.length)
            .put("fullRead", full)
    }

    fun json() =
        JSONObject()
            .put("scope", scope)
            .put("name", filename)
            .put("text", text)
            .put("sha256", sha256)
            .put("path", logicalPath)
}

internal fun memoryLineStarts(text: String): List<Int> =
    listOf(0) + Regex("\\r\\n|\\n|\\r").findAll(text).map { it.range.last + 1 }.toList()

internal fun memoryTextPrefix(text: String, limit: Int): String {
    var end = limit.coerceIn(0, text.length)
    if (
        end > 0 &&
            end < text.length &&
            text[end - 1].isHighSurrogate() &&
            text[end].isLowSurrogate()
    )
        end--
    return text.substring(0, end)
}

/**
 * Shared Markdown files, bounded and atomic. CAS prevents one conversation erasing another's edit.
 */
class MemoryStore(context: Context) {
    private val root = context.filesDir.canonicalFile

    companion object {
        const val MAX_BYTES = 32768
        private val lock = Any()

        fun hash(text: String) =
            MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }

    private fun file(scope: String, projectId: String): File {
        require(scope in setOf("global", "project", "persona")) { "记忆范围无效" }
        val target =
            if (scope == "global") File(root, "memory.md")
            else if (scope == "persona") File(root, "persona_memory.md")
            else {
                require(projectId.matches(Regex("[a-f0-9-]{36}"))) { "项目 ID 无效" }
                File(root, "projects/$projectId/workplace_memory.md")
            }
        require(target.canonicalFile == target.absoluteFile) { "记忆路径不可含符号链接" }
        target.parentFile!!.mkdirs()
        return target
    }

    fun read(scope: String, projectId: String = ""): MemorySnapshot =
        synchronized(lock) {
            val file = file(scope, projectId)
            if (!file.exists()) writeAtomic(file, "")
            require(file.length() <= MAX_BYTES) { "记忆文件超过 32KB，请在编辑器中缩减" }
            val text = String(AtomicFile(file).readFully(), Charsets.UTF_8)
            MemorySnapshot(
                scope,
                if (scope == "project") projectId else "",
                text,
                hash(text),
            )
        }

    fun write(
        scope: String,
        projectId: String,
        text: String,
        expectedSha256: String,
    ): MemorySnapshot =
        synchronized(lock) {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "记忆最多 32KB" }
            require(!text.contains('\u0000')) { "记忆不能含 NUL 字符" }
            val current = read(scope, projectId)
            check(current.sha256 == expectedSha256) { "记忆已被其他会话更新，请重新读取后合并，避免覆盖" }
            writeAtomic(file(scope, projectId), text)
            read(scope, projectId)
        }

    private fun writeAtomic(target: File, text: String) {
        val file = AtomicFile(target)
        val out = file.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (error: Exception) {
            file.failWrite(out)
            throw error
        }
    }
}

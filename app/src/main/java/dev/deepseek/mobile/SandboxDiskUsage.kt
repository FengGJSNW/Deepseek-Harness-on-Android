package dev.deepseek.mobile

import dev.deepseek.mobile.harness.boundedBytes
import dev.deepseek.mobile.runtime.SandboxDisks
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Logical file bytes in the last saved checkpoint, never a live VM or Android allocation count. */
internal suspend fun sandboxDiskSavedBytes(root: File, id: String): Long =
    withContext(Dispatchers.IO) {
        require(UUID.fromString(id).toString() == id)
        val base = root.canonicalFile
        val directory = File(base, id).canonicalFile
        require(directory.parentFile == base && directory.name == id)
        val manifest = File(directory, "files.json")
        val backup = File(directory, "files.json.bak")
        // Reading AtomicFile.openRead would mutate recovery state; this UI only observes the
        // checkpoint.
        val saved = if (backup.exists()) backup else manifest
        require(saved.canonicalFile.parentFile == directory)
        if (!saved.exists()) return@withContext 0L
        val entries =
            JSONArray(saved.inputStream().use { it.boundedBytes(8 * 1024 * 1024) }.decodeToString())
        require(entries.length() <= 20000)
        var used = 0L
        for (index in 0 until entries.length()) {
            currentCoroutineContext().ensureActive()
            val entry = entries.getJSONObject(index)
            SandboxDisks.validPath(entry.getString("path"))
            when (entry.getString("kind")) {
                "dir",
                "link" -> Unit
                "file" -> {
                    val hash = entry.getString("hash")
                    require(hash.matches(Regex("[a-f0-9]{64}")))
                    val blob = File(directory, hash)
                    require(blob.canonicalFile.parentFile == directory && blob.isFile)
                    val size = blob.length()
                    require(size <= 64L * 1024 * 1024)
                    // Identical blobs may be mounted at multiple paths and consume quota per file.
                    used = Math.addExact(used, size)
                }
                else -> error("未知磁盘条目")
            }
        }
        used
    }

internal fun sandboxDiskUsedLabel(bytes: Long): String =
    when {
        bytes == 0L -> "0 MB"
        bytes < 1048576L -> "< 1 MB"
        bytes < 1073741824L -> "%.1f MB".format(bytes / 1048576.0)
        else -> "%.2f GB".format(bytes / 1073741824.0)
    }

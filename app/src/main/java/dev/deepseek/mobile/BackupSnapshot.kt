package dev.deepseek.mobile

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.json.JSONObject

/** Preserve referenced archives, while avoiding exponential backup-within-backup growth. */
internal data class BackupSnapshot(
    val texts: Map<String, ByteArray>,
    val omittedBackups: Set<String>,
) {
    companion object {
        private const val MAX_JSON_BYTES = 32L * 1024 * 1024
        private const val MAX_SCAN_BYTES = 64L * 1024 * 1024
        private const val MAX_METADATA_BYTES = 8L * 1024 * 1024
        private const val MAX_REFERENCE_FILES = 4096
        private const val MAX_CANDIDATES = 2048
        private val backupName = Regex("DSHA-backup-\\d{4}-\\d{2}-\\d{2}(?:-\\d{6})?\\.zip")
        private val uuid = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        private val referenceExtensions = setOf("md", "txt", "json", "jsonl", "html")

        @Suppress("UNUSED_PARAMETER")
        fun capture(
            context: Context,
            root: File,
            checkCancelled: () -> Unit = {},
        ): BackupSnapshot {
            require(root.canonicalFile == root.absoluteFile && root.isDirectory)
            val frozen = linkedMapOf<String, ByteArray>()
            val conversation = File(root, "conversations-v3.json")
            if (conversation.exists()) {
                require(
                    conversation.isFile && conversation.canonicalFile == conversation.absoluteFile,
                )
                frozen[conversation.absolutePath] =
                    conversation.inputStream().use {
                        readBounded(it, MAX_JSON_BYTES, checkCancelled)
                    }
            }
            // Metadata is small and bounded; do not materialize every attachment or every Markdown.
            val candidates = linkedMapOf<String, File>()
            val attachments = File(root, "attachments")
            var metadataBytes = 0L
            if (attachments.exists()) {
                require(
                    attachments.isDirectory &&
                        attachments.canonicalFile == attachments.absoluteFile,
                )
                var entries = 0
                Files.newDirectoryStream(attachments.toPath()).use { directories ->
                    for (path in directories) {
                        checkCancelled()
                        if (++entries > 25_000) return BackupSnapshot(frozen, emptySet())
                        val directory = path.toFile()
                        if (
                            !uuid.matches(directory.name) ||
                                !directory.isDirectory ||
                                directory.canonicalFile != directory.absoluteFile
                        )
                            continue
                        val metadata = File(directory, "metadata.json")
                        if (
                            !metadata.isFile ||
                                metadata.canonicalFile != metadata.absoluteFile ||
                                metadata.length() > 64 * 1024
                        )
                            return BackupSnapshot(frozen, emptySet())
                        val bytes =
                            try {
                                metadata.inputStream().use {
                                    readBounded(it, 64L * 1024, checkCancelled)
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                return BackupSnapshot(frozen, emptySet())
                            }
                        metadataBytes += bytes.size
                        if (metadataBytes > MAX_METADATA_BYTES)
                            return BackupSnapshot(frozen, emptySet())
                        val row =
                            try {
                                JSONObject(String(bytes, Charsets.UTF_8))
                            } catch (_: Exception) {
                                return BackupSnapshot(frozen, emptySet())
                            }
                        if (
                            row.optString("id") != directory.name ||
                                row.optString("mime") != "application/zip" ||
                                !backupName.matches(row.optString("name")) ||
                                row.optString("sourceTask").isNotBlank() ||
                                row.optString("sourcePath").isNotBlank()
                        )
                            continue
                        val content = File(directory, "content")
                        if (!content.isFile || content.canonicalFile != content.absoluteFile)
                            continue
                        frozen[metadata.absolutePath] = bytes
                        candidates[directory.name] = content
                        if (candidates.size > MAX_CANDIDATES)
                            return BackupSnapshot(frozen, emptySet())
                    }
                }
            }
            if (candidates.isEmpty()) return BackupSnapshot(frozen, emptySet())
            val referenced = hashSetOf<String>()
            var remaining = MAX_SCAN_BYTES
            var files = 0
            val referenceRoots =
                listOf(
                    "conversations-v3.json",
                    "agents-v1.json",
                    "changes-v1.json",
                    "memory.md",
                    "persona_memory.md",
                    "projects",
                    "sessions",
                    "events",
                    "harness/instructions",
                    "harness/context",
                    "harness/workspaces",
                    "workplace",
                    "terminal/workplace",
                )
            var visited = 0
            fun scan(file: File, depth: Int): Boolean {
                checkCancelled()
                if (++visited > 50_000 || depth > 64 || file.canonicalFile != file.absoluteFile)
                    return false
                if (file.isDirectory) {
                    Files.newDirectoryStream(file.toPath()).use { entries ->
                        for (entry in entries) if (!scan(entry.toFile(), depth + 1)) return false
                    }
                    return true
                }
                if (
                    !file.isFile ||
                        file.extension !in referenceExtensions ||
                        isManagedSidecar(file.relativeTo(root).invariantSeparatorsPath)
                )
                    return true
                if (++files > MAX_REFERENCE_FILES) return false
                val bytes = frozen[file.absolutePath]
                val size = bytes?.size?.toLong() ?: file.length()
                if (size > remaining) return false
                val consumed =
                    (bytes?.inputStream() ?: file.inputStream()).use {
                        scanReferences(it, remaining, candidates.keys, referenced, checkCancelled)
                    }
                if (consumed < 0) return false
                remaining -= consumed
                return true
            }
            for (name in referenceRoots) {
                val referenceRoot = File(root, name)
                if (!referenceRoot.exists()) continue
                val complete =
                    try {
                        scan(referenceRoot, 0)
                    } catch (_: IOException) {
                        false
                    }
                if (!complete) return BackupSnapshot(frozen, emptySet())
            }
            val omitted =
                candidates
                    .filter { (id, file) ->
                        checkCancelled()
                        id !in referenced &&
                            try {
                                BackupArchive.identifiesBackup(file, checkCancelled)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                false
                            }
                    }
                    .keys
            return BackupSnapshot(frozen, omitted)
        }

        private fun readBounded(
            input: InputStream,
            limit: Long,
            checkCancelled: () -> Unit,
        ): ByteArray {
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) return result.toByteArray()
                require(count.toLong() <= limit - result.size()) { "备份结构化记录过大" }
                result.write(buffer, 0, count)
            }
        }

        private fun scanReferences(
            input: InputStream,
            limit: Long,
            candidates: Set<String>,
            referenced: MutableSet<String>,
            checkCancelled: () -> Unit,
        ): Long {
            val buffer = ByteArray(32 * 1024)
            var tail = ""
            var count = 0L
            while (true) {
                checkCancelled()
                val read = input.read(buffer)
                if (read < 0) return count
                if (read.toLong() > limit - count) return -1L
                count += read
                // UUIDs are ASCII. A 35-byte overlap preserves IDs crossing UTF-8/read boundaries.
                val text = tail + String(buffer, 0, read, Charsets.ISO_8859_1)
                uuid.findAll(text).forEach { if (it.value in candidates) referenced.add(it.value) }
                tail = text.takeLast(35)
            }
        }

        /**
         * Only application-managed AtomicFile sidecars; user project *.bak files are ordinary data.
         */
        fun isManagedSidecar(path: String): Boolean {
            if (!path.endsWith(".bak") && !path.endsWith(".new")) return false
            val base = path.substringBeforeLast('.')
            if (
                base in
                    setOf(
                        "conversations-v3.json",
                        "agents-v1.json",
                        "changes-v1.json",
                        "memory.md",
                        "persona_memory.md",
                    )
            )
                return true
            val parts = base.split('/')
            return when {
                parts.size == 3 && parts[0] == "attachments" -> parts[2] == "metadata.json"
                parts.size == 2 && parts[0] == "events" -> parts[1].endsWith(".json")
                parts.size == 3 && parts[0] == "projects" -> parts[2] == "workplace_memory.md"
                base.startsWith("harness/context/instructions/") -> base.endsWith(".md")
                base.startsWith("harness/context/summaries/") -> base.endsWith(".json")
                base.startsWith("harness/workspaces/") &&
                    !base.startsWith("harness/workspaces/objects/") ->
                    base.endsWith(".json") || base.endsWith(".merge-progress")
                else -> false
            }
        }
    }

    fun includes(file: File, root: File): Boolean {
        val path = file.relativeTo(root).invariantSeparatorsPath
        val parts = path.split('/')
        return !isManagedSidecar(path) &&
            !(parts.size >= 3 && parts[0] == "attachments" && parts[1] in omittedBackups)
    }
}

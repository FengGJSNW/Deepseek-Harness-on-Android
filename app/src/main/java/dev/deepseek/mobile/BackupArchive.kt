package dev.deepseek.mobile

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A bounded archive codec. Extraction is restricted to an empty private staging directory. */
internal object BackupArchive {
    val WORK_ROOTS =
        listOf(
            "conversations-v3.json",
            "agents-v1.json",
            "changes-v1.json",
            "memory.md",
            "persona_memory.md",
            "projects",
            "sessions",
            "events",
            "attachments",
            "screens",
            "terminal/workplace",
            "harness/instructions",
            "harness/context",
            "workplace",
            "harness/workspaces",
        )
    private val legacyWorkRoots = WORK_ROOTS.filterNot {
        it in setOf("harness/context", "workplace", "harness/workspaces")
    }
    val SETTINGS_ROOTS = listOf("experience.json", "portable-settings.json")
    // The database and its media are one replacement unit. WAL/SHM files are never imported.
    val CHAT_ROOTS = listOf("role-chat")
    private val rootCatalog =
        mapOf("work" to WORK_ROOTS, "settings" to SETTINGS_ROOTS, "chat" to CHAT_ROOTS)
    private val scalarRoots =
        setOf(
            "conversations-v3.json",
            "agents-v1.json",
            "changes-v1.json",
            "memory.md",
            "persona_memory.md",
            "experience.json",
            "portable-settings.json",
        )
    private val keyJson =
        setOf(
            "conversations-v3.json",
            "agents-v1.json",
            "changes-v1.json",
            "experience.json",
            "portable-settings.json",
        )

    fun write(
        output: OutputStream,
        sources: List<BackupArchiveSource>,
        metadata: BackupArchiveMetadata,
        limits: BackupArchiveLimits = BackupArchiveLimits(),
        checkCancelled: () -> Unit = {},
    ): BackupManifest {
        validateLimits(limits)
        validateScopes(metadata.scopes)
        require(
            metadata.createdAt >= 0 &&
                metadata.appVersionCode >= 0 &&
                metadata.appVersion.length <= 80,
        ) {
            "备份版本信息无效"
        }
        require(sources.size + 1 <= limits.maxEntries) { "备份文件数量超出限制" }
        validatePaths(sources.map { it.path })
        sources.forEach { source ->
            require((source.file == null) != (source.bytes == null)) { "备份源必须是冻结文件或字节快照" }
            require(allowedFile(source.path, metadata.scopes)) { "备份源超出声明范围" }
        }
        requireChatDatabase(sources.map { it.path }.toSet(), metadata.scopes)
        val entries = mutableListOf<BackupArchiveEntry>()
        var total = 0L
        val counted = LimitedOutput(output, limits.archiveBytes)
        ZipOutputStream(counted).use { zip ->
            for (source in sources.sortedBy { it.path }) {
                checkCancelled()
                val file = source.file
                if (file != null)
                    require(file.isFile && file.canonicalFile == file.absoluteFile) {
                        "备份源必须是普通冻结文件"
                    }
                val executable = file?.let { BackupWorkspaceMode.capture(source.path, it) }
                val expected = source.bytes?.size?.toLong() ?: requireNotNull(file).length()
                require(expected <= limitFor(source.path, limits)) { "备份单个文件超出限制" }
                total = checkedTotal(total, expected, limits.totalBytes)
                zip.putNextEntry(ZipEntry(source.path))
                val digest = MessageDigest.getInstance("SHA-256")
                val actual =
                    (source.bytes?.inputStream() ?: requireNotNull(file).inputStream()).use {
                        copyBounded(it, zip, expected, digest, null, checkCancelled)
                    }
                require(actual == expected) { "备份源已变化，请重试" }
                zip.closeEntry()
                check(
                    file == null || executable == BackupWorkspaceMode.capture(source.path, file),
                ) {
                    "工作区执行位在备份期间发生变化，请重试"
                }
                entries += BackupArchiveEntry(source.path, actual, digest.hex(), executable)
            }
            val manifest =
                BackupManifest(
                    BackupManifest.CURRENT_VERSION,
                    metadata.createdAt,
                    metadata.appVersion,
                    metadata.appVersionCode,
                    metadata.scopes,
                    entries,
                )
            val encoded = manifest.encoded()
            require(encoded.size.toLong() <= limits.manifestBytes) { "备份清单超出限制" }
            checkCancelled()
            zip.putNextEntry(ZipEntry(BackupManifest.FILE_NAME))
            zip.write(encoded)
            zip.closeEntry()
            zip.finish()
            return manifest
        }
    }

    /** Bounded identification only, for avoiding nested internal backups; never grants restore. */
    fun identifiesBackup(archive: File, checkCancelled: () -> Unit = {}): Boolean {
        val limits = BackupArchiveLimits()
        require(archive.isFile && archive.canonicalFile == archive.absoluteFile)
        require(archive.length() in 22..limits.archiveBytes)
        checkCentralDirectory(archive, limits.maxEntries, checkCancelled)
        return ZipFile(archive).use { zip ->
            val all = zip.entries().asSequence().toList()
            validatePaths(all.map { it.name }, directories = true)
            val payload = all.filter { !it.isDirectory && it.name != BackupManifest.FILE_NAME }
            val names = payload.map { it.name }.toSet()
            val manifestEntry = all.singleOrNull { it.name == BackupManifest.FILE_NAME }
            if (manifestEntry == null) {
                legacyScopes(names)
                true
            } else {
                require(!manifestEntry.isDirectory && manifestEntry.size in 0..limits.manifestBytes)
                val bytes = ByteArrayOutputStream()
                val crc = CRC32()
                val copied =
                    zip.getInputStream(manifestEntry).use {
                        copyBounded(it, bytes, limits.manifestBytes, null, crc, checkCancelled)
                    }
                require(copied == manifestEntry.size && crc.value == manifestEntry.crc)
                val manifest = BackupManifest.decode(bytes.toByteArray(), limits.maxEntries)
                validateScopes(manifest.scopes)
                requireChatDatabase(names, manifest.scopes)
                require(manifest.files.map { it.path }.toSet() == names)
                payload.all { allowedFile(it.name, manifest.scopes) }
            }
        }
    }

    /**
     * On any validation failure or cancellation, only the newly created staging content is removed.
     */
    fun inspectAndExtract(
        archive: File,
        emptyStage: File,
        limits: BackupArchiveLimits = BackupArchiveLimits(),
        checkCancelled: () -> Unit = {},
    ): BackupArchivePreview {
        validateLimits(limits)
        require(archive.isFile && archive.canonicalFile == archive.absoluteFile) { "备份文件不可用" }
        require(archive.length() in 22..limits.archiveBytes) { "备份大小超出限制或文件不完整" }
        require(emptyStage.isAbsolute && emptyStage.canonicalFile == emptyStage.absoluteFile) {
            "暂存路径无效"
        }
        require(
            !emptyStage.exists() ||
                (emptyStage.isDirectory && emptyStage.listFiles()?.isEmpty() == true),
        ) {
            "恢复暂存目录必须为空"
        }
        require(!archive.toPath().startsWith(emptyStage.toPath())) { "备份文件不能位于解压目录中" }
        checkCentralDirectory(archive, limits.maxEntries, checkCancelled)
        val archiveHash =
            archive.inputStream().use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                copyBounded(input, null, limits.archiveBytes, digest, null, checkCancelled)
                digest.hex()
            }
        try {
            return ZipFile(archive).use { zip ->
                val all = zip.entries().asSequence().toList()
                require(all.size <= limits.maxEntries) { "备份文件数量超出限制" }
                validatePaths(all.map { it.name }, directories = true)
                all.forEach { entry ->
                    require(entry.method == ZipEntry.STORED || entry.method == ZipEntry.DEFLATED) {
                        "不支持此 ZIP 压缩格式"
                    }
                    require(entry.size >= 0 && entry.compressedSize >= 0 && entry.crc >= 0) {
                        "ZIP 文件信息不完整"
                    }
                    if (entry.isDirectory) require(entry.size == 0L) { "ZIP 目录不能包含数据" }
                }
                val manifestEntry = all.singleOrNull { it.name == BackupManifest.FILE_NAME }
                val manifest = manifestEntry?.let { entry ->
                    require(!entry.isDirectory && entry.size <= limits.manifestBytes) { "备份清单超出限制" }
                    val bytes = ByteArrayOutputStream()
                    zip.getInputStream(entry).use { input ->
                        val crc = CRC32()
                        val copied =
                            copyBounded(
                                input,
                                bytes,
                                limits.manifestBytes,
                                null,
                                crc,
                                checkCancelled,
                            )
                        require(copied == entry.size && crc.value == entry.crc) { "备份清单已损坏" }
                    }
                    BackupManifest.decode(bytes.toByteArray(), limits.maxEntries)
                }
                val contents = all.filter { !it.isDirectory && it.name != BackupManifest.FILE_NAME }
                val scopes = manifest?.scopes ?: legacyScopes(contents.map { it.name }.toSet())
                validateScopes(scopes)
                var total = 0L
                contents.forEach { entry ->
                    require(allowedFile(entry.name, scopes)) { "ZIP 含有范围以外的文件" }
                    require(entry.size <= limitFor(entry.name, limits)) { "备份单个文件超出限制" }
                    total = checkedTotal(total, entry.size, limits.totalBytes)
                }
                all.filter { it.isDirectory }
                    .forEach { entry ->
                        val path = entry.name.removeSuffix("/")
                        require(allowedDirectory(path, scopes)) { "ZIP 含有范围以外的目录" }
                    }
                val declared = manifest?.files?.associateBy { it.path }
                if (manifest != null) {
                    validatePaths(manifest.files.map { it.path })
                    require(declared!!.keys == contents.map { it.name }.toSet()) {
                        "ZIP 内容与备份清单不一致"
                    }
                    contents.forEach { entry ->
                        require(declared.getValue(entry.name).size == entry.size) {
                            "ZIP 文件大小与清单不一致"
                        }
                    }
                }
                requireChatDatabase(contents.map { it.name }.toSet(), scopes)
                checkCancelled()
                require(emptyStage.isDirectory || emptyStage.mkdirs()) { "无法创建恢复暂存目录" }
                val available = emptyStage.usableSpace
                require(available == 0L || total <= available) { "空间不足，无法暂存此备份" }
                val extracted = mutableListOf<BackupArchiveEntry>()
                for (entry in contents) {
                    checkCancelled()
                    val target = File(emptyStage, entry.name)
                    require(target.canonicalFile.toPath().startsWith(emptyStage.toPath())) {
                        "ZIP 路径超出暂存目录"
                    }
                    require(target.parentFile.isDirectory || target.parentFile.mkdirs()) {
                        "无法创建恢复暂存目录"
                    }
                    require(target.createNewFile()) { "恢复暂存路径重复" }
                    val digest = MessageDigest.getInstance("SHA-256")
                    val crc = CRC32()
                    val copied =
                        target.outputStream().use { out ->
                            zip.getInputStream(entry).use { input ->
                                copyBounded(input, out, entry.size, digest, crc, checkCancelled)
                            }
                        }
                    require(copied == entry.size && crc.value == entry.crc) { "ZIP 文件已损坏" }
                    val sha = digest.hex()
                    require(declared == null || declared.getValue(entry.name).sha256 == sha) {
                        "备份内容摘要不匹配"
                    }
                    val executable = declared?.getValue(entry.name)?.ownerExecutable
                    BackupWorkspaceMode.apply(entry.name, target, executable)
                    extracted += BackupArchiveEntry(entry.name, copied, sha, executable)
                }
                checkCancelled()
                BackupArchivePreview(
                    manifest ?: BackupManifest(1, 0L, "", 0, scopes, extracted),
                    emptyStage,
                    manifest == null,
                    archiveHash,
                )
            }
        } catch (error: Throwable) {
            runCatching { cleanupStage(emptyStage) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }

    private fun legacyScopes(paths: Set<String>): List<BackupArchiveScope> {
        require("conversations-v3.json" in paths && "experience.json" in paths) { "无法识别旧版 DSHA 备份" }
        val work = legacyWorkRoots.filter { root -> paths.any { matchesRoot(it, root) } }
        val scopes =
            listOf(
                BackupArchiveScope("work", work),
                BackupArchiveScope("settings", listOf("experience.json")),
            )
        require(paths.all { allowedFile(it, scopes) }) { "旧版备份包含不支持的内容" }
        return scopes
    }

    private fun validateLimits(limits: BackupArchiveLimits) {
        require(
            limits.archiveBytes >= 22 &&
                limits.totalBytes > 0 &&
                limits.fileBytes > 0 &&
                limits.manifestBytes > 0 &&
                limits.keyJsonBytes > 0 &&
                limits.maxEntries in 2..65_534,
        )
    }

    private fun validateScopes(scopes: List<BackupArchiveScope>) {
        require(scopes.isNotEmpty() && scopes.map { it.id }.distinct().size == scopes.size) {
            "备份范围重复或为空"
        }
        scopes.forEach { scope ->
            val allowed = rootCatalog[scope.id] ?: error("备份范围不受支持")
            require(
                scope.roots.isNotEmpty() &&
                    scope.roots.distinct().size == scope.roots.size &&
                    scope.roots.all { it in allowed },
            ) {
                "备份范围根路径不受支持"
            }
        }
    }

    private fun allowedFile(path: String, scopes: List<BackupArchiveScope>): Boolean =
        scopes.any { scope ->
            scope.roots.any { root ->
                when {
                    root == "role-chat" ->
                        path == "role-chat/chat.sqlite3" ||
                            path.startsWith("role-chat/attachments/")
                    root == "harness/context" ->
                        path.startsWith("harness/context/instructions/") ||
                            path.startsWith("harness/context/summaries/")
                    else -> matchesRoot(path, root)
                }
            }
        }

    private fun allowedDirectory(path: String, scopes: List<BackupArchiveScope>): Boolean =
        scopes.any { scope ->
            scope.roots.any { root ->
                when {
                    root == "role-chat" ->
                        path in setOf("role-chat", "role-chat/attachments") ||
                            path.startsWith("role-chat/attachments/")
                    root == "harness/context" ->
                        path in
                            setOf(
                                "harness",
                                "harness/context",
                                "harness/context/instructions",
                                "harness/context/summaries",
                            ) ||
                            path.startsWith("harness/context/instructions/") ||
                            path.startsWith("harness/context/summaries/")
                    root in scalarRoots -> false
                    else -> path == root || path.startsWith("$root/") || root.startsWith("$path/")
                }
            }
        }

    private fun matchesRoot(path: String, root: String): Boolean =
        (root in scalarRoots && path == root) || (root !in scalarRoots && path.startsWith("$root/"))

    private fun requireChatDatabase(paths: Set<String>, scopes: List<BackupArchiveScope>) {
        require(scopes.none { it.id == "chat" } || "role-chat/chat.sqlite3" in paths) {
            "Chat 备份缺少一致性数据库快照"
        }
    }

    private fun limitFor(path: String, limits: BackupArchiveLimits): Long =
        if (path in keyJson) minOf(limits.fileBytes, limits.keyJsonBytes) else limits.fileBytes

    private fun validatePaths(paths: List<String>, directories: Boolean = false) {
        val normalized = paths.map { path ->
            require(
                path.isNotEmpty() &&
                    path.length <= 1024 &&
                    path.none { it < ' ' || it == '\u007f' } &&
                    '\\' !in path &&
                    ':' !in path &&
                    !path.startsWith('/'),
            ) {
                "ZIP 路径无效"
            }
            val cleaned = if (directories) path.removeSuffix("/") else path
            require(cleaned.split('/').all { it.isNotEmpty() && it != "." && it != ".." }) {
                "ZIP 路径无效"
            }
            require(directories || !path.endsWith('/')) { "备份文件路径不能是目录" }
            cleaned.lowercase(Locale.ROOT)
        }
        require(normalized.distinct().size == normalized.size) { "ZIP 存在重复或大小写冲突路径" }
        val files =
            paths
                .withIndex()
                .filter { !directories || !it.value.endsWith('/') }
                .map { normalized[it.index] }
                .toSet()
        normalized.forEach { path ->
            var slash = path.indexOf('/')
            while (slash >= 0) {
                require(path.substring(0, slash) !in files) { "ZIP 文件与目录路径冲突" }
                slash = path.indexOf('/', slash + 1)
            }
        }
    }

    private fun checkedTotal(total: Long, bytes: Long, limit: Long): Long {
        require(bytes >= 0 && bytes <= limit - total) { "备份解压总量超出限制" }
        return total + bytes
    }

    private fun copyBounded(
        input: InputStream,
        output: OutputStream?,
        limit: Long,
        digest: MessageDigest?,
        crc: CRC32?,
        checkCancelled: () -> Unit,
    ): Long {
        val buffer = ByteArray(32 * 1024)
        var count = 0L
        while (true) {
            checkCancelled()
            val size = input.read(buffer)
            if (size < 0) return count
            require(size.toLong() <= limit - count) { "备份文件内容超出声明大小" }
            count += size
            digest?.update(buffer, 0, size)
            crc?.update(buffer, 0, size)
            output?.write(buffer, 0, size)
        }
    }

    private fun MessageDigest.hex(): String = digest().joinToString("") { "%02x".format(it) }

    /**
     * Reject multi-volume/ZIP64 and oversized central directories before ZipFile allocates entries.
     */
    private fun checkCentralDirectory(archive: File, maxEntries: Int, checkCancelled: () -> Unit) {
        RandomAccessFile(archive, "r").use { file ->
            val length = file.length()
            val count = minOf(length, 65_557L).toInt()
            val tail = ByteArray(count)
            file.seek(length - count)
            file.readFully(tail)
            fun u16(at: Int) = (tail[at].toInt() and 255) or ((tail[at + 1].toInt() and 255) shl 8)
            fun u32(at: Int) = u16(at).toLong() or (u16(at + 2).toLong() shl 16)
            val at =
                (count - 22 downTo 0).firstOrNull {
                    u32(it) == 0x06054b50L && it + 22 + u16(it + 20) == count
                } ?: error("ZIP 中央目录缺失或已截断")
            require(u16(at + 4) == 0 && u16(at + 6) == 0 && u16(at + 8) == u16(at + 10)) {
                "不支持分卷 ZIP"
            }
            val entries = u16(at + 10)
            val size = u32(at + 12)
            val offset = u32(at + 16)
            require(
                entries <= maxEntries &&
                    entries < 65_535 &&
                    size != 0xffffffffL &&
                    offset != 0xffffffffL,
            ) {
                "ZIP 文件数量或格式超出限制"
            }
            require(size <= 16L * 1024 * 1024 && offset + size == length - count + at) {
                "ZIP 中央目录格式无效"
            }
            // Count the actual central records; a forged EOCD count must not bypass the budget.
            file.seek(0)
            val first = ByteArray(4)
            file.readFully(first)
            require(first.contentEquals(byteArrayOf(0x50, 0x4b, 0x03, 0x04))) { "不是普通 ZIP 备份文件" }
            file.seek(offset)
            var actual = 0
            val header = ByteArray(46)
            fun record16(index: Int) =
                (header[index].toInt() and 255) or ((header[index + 1].toInt() and 255) shl 8)
            fun record32(index: Int) =
                record16(index).toLong() or (record16(index + 2).toLong() shl 16)
            while (file.filePointer < offset + size) {
                checkCancelled()
                require(++actual <= maxEntries && offset + size - file.filePointer >= header.size) {
                    "ZIP 中央目录条目超出限制"
                }
                file.readFully(header)
                require(record32(0) == 0x02014b50L && record16(34) == 0) { "ZIP 中央目录条目无效" }
                require(record16(8) and 1 == 0) { "不支持加密 ZIP；请先在可信设备上解密" }
                require(
                    record32(20) != 0xffffffffL &&
                        record32(24) != 0xffffffffL &&
                        record32(42) < offset,
                ) {
                    "不支持此 ZIP 文件布局"
                }
                val unixType = ((record32(38) ushr 16).toInt() and 0xf000)
                require(unixType in setOf(0, 0x8000, 0x4000)) { "ZIP 不能包含符号链接或设备文件" }
                require(record16(28) in 1..4096) { "ZIP 路径长度超出限制" }
                val extra = record16(28).toLong() + record16(30) + record16(32)
                require(extra <= offset + size - file.filePointer) { "ZIP 中央目录已截断" }
                file.seek(file.filePointer + extra)
            }
            require(actual == entries && file.filePointer == offset + size) { "ZIP 中央目录数量不一致" }
        }
    }

    private fun cleanupStage(stage: File) {
        if (!stage.exists() || stage.canonicalFile != stage.absoluteFile) return
        stage.walkBottomUp().forEach { file ->
            if (file.canonicalFile == file.absoluteFile) file.delete()
        }
    }

    private class LimitedOutput(private val destination: OutputStream, private val limit: Long) :
        OutputStream() {
        private var count = 0L

        override fun write(value: Int) {
            require(count < limit) { "备份压缩大小超出限制" }
            destination.write(value)
            count++
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            require(length.toLong() <= limit - count) { "备份压缩大小超出限制" }
            destination.write(bytes, offset, length)
            count += length
        }

        override fun flush() = destination.flush()

        override fun close() = destination.close()
    }
}

package dev.deepseek.mobile

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * A one-shot cold-start restore, before any Work, Chat, terminal or preference cache is opened.
 * Preparing a restore never changes live data. There is no background worker or restart request.
 */
internal object BackupRecovery {
    val processToken: String = UUID.randomUUID().toString()
    @Volatile
    var lastOutcome: BackupRestoreState? = null
        private set

    private var startupChecked = false
    private const val PLAN = "restore-plan.json"
    private const val BEFORE = "portable-before.json"
    private const val BEFORE_OUTBOX = "before-outbox.json"
    private const val RESERVE_BYTES = 32L * 1024 * 1024
    private val limits = BackupArchiveLimits()
    private val catalog
        get() =
            mapOf(
                "work" to BackupArchive.WORK_ROOTS,
                "settings" to BackupArchive.SETTINGS_ROOTS,
                "chat" to BackupArchive.CHAT_ROOTS,
            )

    /**
     * Must run synchronously at Application's earliest entry, before opening persistent services.
     */
    @Synchronized
    fun recoverBeforeOpen(context: Context) {
        if (startupChecked) return
        val paths = Paths(context)
        val transaction = paths.transaction()
        if (!transaction.hasJournal()) {
            cleanup(paths, transaction)
            startupChecked = true
            return
        }
        if (transaction.isCommitted()) {
            transaction.confirmCommittedDurable()
            completed(paths, transaction)
            startupChecked = true
            return
        }
        if (transaction.isPrepared() && paths.metadata(PLAN).isFile) {
            try {
                val plan = readPlan(paths)
                if (plan.token == processToken) {
                    // A later Service initialization in this process must not apply a new request.
                    startupChecked = true
                    return
                }
                check(plan.versionCode == BuildConfig.VERSION_CODE) { "应用版本已变化，请重新选择备份" }
                check(transaction.roots() == plan.roots.toSet()) { "恢复计划与暂存范围不一致" }
                val incoming = paths.file("new")
                val actual = scan(incoming, plan.roots.toSet())
                check(matchesPreparedFiles(actual, plan.files)) { "暂存备份已变化或损坏" }
                BackupPortableSettings.validate(plan.portable)
                BackupSemanticValidation.validateAndSanitize(incoming, plan.roots.toSet())
                if ("role-chat" in plan.roots) {
                    BackupChatValidation.validateAndSanitize(File(incoming, "role-chat"))
                }
                // Offline validators may sanitize records. Sync those writes before the first
                // rename.
                scan(incoming, plan.roots.toSet(), syncFiles = true)
                writeMetadata(paths, BEFORE, BackupPortableSettings.capture(context))
                val restoresChat = "role-chat" in plan.roots
                if (restoresChat) {
                    writeMetadata(
                        paths,
                        BEFORE_OUTBOX,
                        BackupOutboxSnapshot.capture(outboxPreferences(context)),
                    )
                }
                transaction.swap()
                BackupPortableSettings.apply(context, plan.portable)
                if (restoresChat) ChatOutbox(outboxPreferences(context)).holdAfterRestore()
                transaction.commit()
                completed(paths, transaction)
            } catch (failure: Throwable) {
                if (transaction.isCommitted()) {
                    // A visible COMMITTED rename does not prove its directory fsync succeeded.
                    // Keep all rollback state and block new writers until a fresh process reads
                    // the durable phase. Otherwise a later rollback could erase new user writes.
                    throw IOException("恢复提交状态尚未确认，已保留回退副本；请完全关闭后重新打开应用", failure)
                } else {
                    rollback(context, paths, transaction, failure)
                    lastOutcome =
                        BackupRestoreState(
                            phase = BackupRestorePhase.FAILED,
                            message = "恢复未完成，原数据已保留：${failure.message.orEmpty().take(240)}",
                        )
                }
            }
        } else {
            // Missing plan means a preparation was interrupted; partial swaps always roll back.
            rollback(context, paths, transaction)
            lastOutcome =
                BackupRestoreState(
                    phase = BackupRestorePhase.FAILED,
                    message = "上次恢复未完成，已撤销准备或回退原数据，请重新选择备份。",
                )
        }
        startupChecked = true
    }

    /** Caller has already checked/sanitized all archive and offline Chat contents. Runs on IO. */
    @Synchronized
    fun prepare(
        context: Context,
        staging: File,
        manifest: BackupManifest,
        portable: JSONObject,
        checkCancelled: () -> Unit = {},
    ) {
        check(startupChecked) { "恢复启动检查尚未完成" }
        val paths = Paths(context)
        val transaction = paths.transaction()
        check(!transaction.hasJournal()) { "已有等待重启或未完成的恢复" }
        cleanup(paths, transaction)
        val roots =
            manifest.scopes.flatMap { scope ->
                val allowed = requireNotNull(catalog[scope.id]) { "备份范围无效" }
                require(scope.roots.isNotEmpty() && scope.roots.all { it in allowed }) { "备份根目录无效" }
                scope.roots
            }
        require(roots.isNotEmpty() && roots.size == roots.distinct().size) { "备份范围重复或为空" }
        BackupPortableSettings.validate(portable)
        require(
            roots.any { it in BackupArchive.SETTINGS_ROOTS } ||
                portable.getJSONObject("groups").length() == 0,
        ) {
            "备份未声明设置范围"
        }
        require(staging.isDirectory && staging.canonicalFile == staging.absoluteFile) { "暂存目录无效" }
        val entries = scan(staging, roots.toSet(), checkCancelled)
        val bytes = entries.sumOf { it.size }
        check(
            paths.data.usableSpace >=
                bytes + RESERVE_BYTES + limits.manifestBytes + limits.keyJsonBytes,
        ) {
            "可用空间不足，无法保留完整恢复与回退状态"
        }
        val replacements = roots.associateWith { root ->
            File(staging, root).takeIf { Files.exists(it.toPath(), NOFOLLOW_LINKS) }
        }
        try {
            transaction.prepare(replacements, checkCancelled)
            checkCancelled()
            val copied = scan(paths.file("new"), roots.toSet(), checkCancelled)
            check(copied == entries) { "暂存备份在准备期间发生变化" }
            val plan =
                Plan(processToken, BuildConfig.VERSION_CODE, roots.sorted(), copied, portable)
            writeMetadata(paths, PLAN, plan.encode())
            checkCancelled()
        } catch (failure: Throwable) {
            rollback(context, paths, transaction, failure)
            throw failure
        }
    }

    /** An explicit user cancellation only removes prepared state, never an in-progress swap. */
    @Synchronized
    fun cancelPrepared(context: Context) {
        val paths = Paths(context)
        val transaction = paths.transaction()
        check(!transaction.originalsCaptured()) { "恢复正在替换或回退，不能取消" }
        if (transaction.hasJournal()) transaction.rollback()
        cleanup(paths, transaction)
    }

    @Synchronized
    fun hasPrepared(context: Context): Boolean {
        val paths = Paths(context)
        return paths.transaction().isPrepared() && paths.metadata(PLAN).isFile
    }

    private fun rollback(
        context: Context,
        paths: Paths,
        transaction: BackupFileTransaction,
        original: Throwable? = null,
    ) {
        try {
            val before =
                if (transaction.originalsCaptured()) {
                    val value = readMetadata(paths, BEFORE)
                    BackupPortableSettings.validate(value)
                    value
                } else null
            val beforeOutbox =
                if (transaction.originalsCaptured() && "role-chat" in transaction.roots()) {
                    readMetadata(paths, BEFORE_OUTBOX).also { BackupOutboxSnapshot.validate(it) }
                } else null
            if (transaction.hasJournal()) transaction.rollback()
            if (before != null) BackupPortableSettings.apply(context, before)
            if (beforeOutbox != null)
                BackupOutboxSnapshot.restore(outboxPreferences(context), beforeOutbox)
            cleanup(paths, transaction)
        } catch (failure: Throwable) {
            original?.let { if (failure !== it) failure.addSuppressed(it) }
            // Throw before services can open partly recovered data. Journal and before-state stay.
            throw IOException("恢复回退未完成，已保留回退副本；请释放存储空间后重新启动应用", failure)
        }
    }

    private fun outboxPreferences(context: Context) =
        context.getSharedPreferences(BackupOutboxSnapshot.PREFERENCES, Context.MODE_PRIVATE)

    private fun completed(paths: Paths, transaction: BackupFileTransaction) {
        BackupRestoreEvents.restored()
        // This is reached only after a successful durable commit or a fresh-process COMMITTED read.
        val cleanupFailure = runCatching { cleanup(paths, transaction) }.exceptionOrNull()
        lastOutcome =
            BackupRestoreState(
                phase = BackupRestorePhase.COMPLETED,
                message =
                    if (cleanupFailure == null) "备份已在本次完整启动时恢复，历史待发消息不会自动发送。"
                    else "备份已恢复，临时回退文件将在下次完整启动时继续清理。",
            )
    }

    private fun cleanup(paths: Paths, transaction: BackupFileTransaction) {
        transaction.finishCleanup()
        // Remove caller-owned metadata only AFTER the journal is gone. A crash before this line
        // can still replay old preferences; a crash afterwards has no incomplete transaction.
        for (name in
            listOf(
                PLAN,
                "$PLAN.pending",
                BEFORE,
                "$BEFORE.pending",
                BEFORE_OUTBOX,
                "$BEFORE_OUTBOX.pending",
            )) {
            val file = paths.metadata(name)
            if (file.exists()) {
                check(file.isFile) { "恢复元数据不是普通文件" }
                Files.delete(file.toPath())
                sync(paths.root)
            }
        }
        if (paths.root.exists()) {
            val children = requireNotNull(paths.root.list()) { "无法读取恢复目录" }
            if (children.isEmpty()) {
                Files.delete(paths.root.toPath())
                sync(paths.data)
            }
        }
    }

    private fun readPlan(paths: Paths): Plan {
        val value = readMetadata(paths, PLAN)
        check(value.get("version") == 1) { "恢复计划版本无效" }
        val token = value.get("processToken") as? String ?: error("恢复进程记录无效")
        check(runCatching { UUID.fromString(token).toString() == token }.getOrDefault(false)) {
            "恢复进程记录无效"
        }
        val code = value.get("appVersionCode")
        check(code is Number && code.toString().matches(Regex("0|[1-9][0-9]*"))) { "恢复应用版本无效" }
        val rootsArray = value.getJSONArray("roots")
        check(rootsArray.length() in 1..64) { "恢复计划范围无效" }
        val roots =
            (0 until rootsArray.length()).map { rootsArray.get(it) as? String ?: error("恢复根目录无效") }
        val allowed = catalog.values.flatten().toSet()
        check(roots.distinct().size == roots.size && roots.all { it in allowed }) { "恢复根目录超出范围" }
        val array = value.getJSONArray("files")
        check(array.length() <= limits.maxEntries) { "恢复文件数超出限制" }
        var total = 0L
        val entries =
            (0 until array.length()).map { index ->
                val row = array.getJSONObject(index)
                val path = row.get("path") as? String ?: error("恢复文件路径无效")
                validateRelativePath(path)
                check(roots.any { path == it || path.startsWith("$it/") }) { "恢复文件超出范围" }
                val rawSize = row.get("size")
                check(rawSize is Number && rawSize.toString().matches(Regex("0|[1-9][0-9]*"))) {
                    "恢复文件大小无效"
                }
                val size = rawSize.toString().toLong()
                check(size <= fileLimit(path)) { "恢复文件过大" }
                total += size
                check(total <= limits.totalBytes) { "恢复内容超出大小限制" }
                val hash = row.get("sha256") as? String ?: error("恢复文件摘要无效")
                check(hash.matches(Regex("[a-f0-9]{64}"))) { "恢复文件摘要无效" }
                val ownerExecutable =
                    if (row.has("ownerExecutable")) {
                        check(BackupWorkspaceMode.accepts(path)) { "执行位元数据超出用户工作区范围" }
                        row.get("ownerExecutable") as? Boolean ?: error("执行位元数据必须为布尔值")
                    } else null
                BackupArchiveEntry(path, size, hash, ownerExecutable)
            }
        check(entries.map { it.path }.distinct().size == entries.size) { "恢复文件路径重复" }
        val portable = value.getJSONObject("portable")
        BackupPortableSettings.validate(portable)
        check(
            roots.any { it in BackupArchive.SETTINGS_ROOTS } ||
                portable.getJSONObject("groups").length() == 0,
        ) {
            "恢复计划未声明设置范围"
        }
        return Plan(
            token,
            code.toString().toInt(),
            roots.sorted(),
            entries.sortedBy { it.path },
            portable,
        )
    }

    private fun readMetadata(paths: Paths, name: String): JSONObject {
        val file = paths.metadata(name)
        check(file.isFile) { "恢复元数据缺失" }
        val size = file.length()
        check(size in 1..(limits.manifestBytes + limits.keyJsonBytes)) { "恢复元数据超出大小限制" }
        val bytes =
            Files.newInputStream(file.toPath(), READ, NOFOLLOW_LINKS).use { input ->
                val result = ByteArray(size.toInt())
                var cursor = 0
                while (cursor < result.size) {
                    val count = input.read(result, cursor, result.size - cursor)
                    check(count > 0) { "恢复元数据不完整" }
                    cursor += count
                }
                check(input.read() == -1) { "恢复元数据已变化" }
                result
            }
        return JSONObject(
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes))
                .toString(),
        )
    }

    private fun writeMetadata(paths: Paths, name: String, value: JSONObject) {
        val output = value.toString().toByteArray(Charsets.UTF_8)
        check(output.size.toLong() <= limits.manifestBytes + limits.keyJsonBytes) { "恢复元数据过大" }
        val destination = paths.metadata(name)
        val temporary = paths.metadata("$name.pending")
        FileOutputStream(temporary).use { stream ->
            stream.write(output)
            stream.fd.sync()
        }
        Files.move(temporary.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        sync(paths.root)
    }

    private fun scan(
        root: File,
        included: Set<String>,
        checkCancelled: () -> Unit = {},
        syncFiles: Boolean = false,
    ): List<BackupArchiveEntry> {
        check(root.isDirectory && root.canonicalFile == root.absoluteFile) { "恢复暂存目录无效" }
        var total = 0L
        var visited = 0
        val result = mutableListOf<BackupArchiveEntry>()
        fun visit(path: Path, depth: Int) {
            checkCancelled()
            check(depth <= 64 && ++visited <= limits.maxEntries * 3) { "恢复目录层级或条目数过多" }
            val item = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            check(!item.isSymbolicLink && (item.isDirectory || item.isRegularFile)) {
                "恢复内容包含符号链接或特殊文件"
            }
            val relative = root.toPath().relativize(path).toString().replace('\\', '/')
            if (relative.isNotEmpty()) {
                validateRelativePath(relative)
                check(
                    included.any {
                        relative == it ||
                            relative.startsWith("$it/") ||
                            (item.isDirectory && it.startsWith("$relative/"))
                    },
                ) {
                    "恢复暂存目录包含未声明内容"
                }
            }
            if (item.isDirectory) {
                Files.newDirectoryStream(path).use { children ->
                    for (child in children) visit(child, depth + 1)
                }
                if (syncFiles) sync(path.toFile())
            } else {
                check(result.size < limits.maxEntries && item.size() <= fileLimit(relative)) {
                    "恢复文件超出限制"
                }
                total += item.size()
                check(total <= limits.totalBytes) { "恢复内容过大" }
                val fingerprint =
                    if (syncFiles) {
                        // The complete plan was hashed before offline validation. This pass only
                        // checks path/size boundaries and durably flushes validator changes.
                        val descriptor =
                            Os.open(
                                path.toString(),
                                OsConstants.O_RDONLY or OsConstants.O_CLOEXEC,
                                0,
                            )
                        try {
                            Os.fsync(descriptor)
                        } finally {
                            Os.close(descriptor)
                        }
                        ""
                    } else {
                        val hash = MessageDigest.getInstance("SHA-256")
                        var bytes = 0L
                        Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                checkCancelled()
                                val count = input.read(buffer)
                                if (count < 0) break
                                bytes += count
                                check(bytes <= item.size()) { "恢复暂存文件在检查期间发生变化" }
                                hash.update(buffer, 0, count)
                            }
                        }
                        check(bytes == item.size()) { "恢复暂存文件在检查期间发生变化" }
                        val alphabet = "0123456789abcdef"
                        buildString(64) {
                            hash.digest().forEach { byte ->
                                val unsigned = byte.toInt() and 255
                                append(alphabet[unsigned ushr 4])
                                append(alphabet[unsigned and 15])
                            }
                        }
                    }
                result +=
                    BackupArchiveEntry(
                        relative,
                        item.size(),
                        fingerprint,
                        BackupWorkspaceMode.capture(relative, path.toFile()),
                    )
            }
        }
        visit(root.toPath(), 0)
        return result.sortedBy { it.path }
    }

    /** Older prepared plans omitted mode metadata; content and path checks remain mandatory. */
    private fun matchesPreparedFiles(
        actual: List<BackupArchiveEntry>,
        expected: List<BackupArchiveEntry>,
    ): Boolean =
        actual.size == expected.size &&
            actual.zip(expected).all { (current, planned) ->
                current.path == planned.path &&
                    current.size == planned.size &&
                    current.sha256 == planned.sha256 &&
                    (planned.ownerExecutable == null ||
                        current.ownerExecutable == planned.ownerExecutable)
            }

    private fun fileLimit(path: String): Long =
        if (
            path in
                setOf(
                    "conversations-v3.json",
                    "agents-v1.json",
                    "changes-v1.json",
                    "experience.json",
                    "portable-settings.json",
                )
        )
            limits.keyJsonBytes
        else limits.fileBytes

    private fun validateRelativePath(path: String) {
        check(
            path.isNotEmpty() &&
                path.length <= 1024 &&
                !path.startsWith('/') &&
                '\\' !in path &&
                ':' !in path &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
                path.none { it.code < 32 },
        ) {
            "恢复文件路径无效"
        }
    }

    private fun sync(directory: File) {
        val descriptor =
            Os.open(
                directory.path,
                OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC,
                0,
            )
        try {
            check(OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) { "恢复同步目标不是目录" }
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    private class Paths(context: Context) {
        val data = context.filesDir.canonicalFile
        val root = File(data, BackupFileTransaction.DIRECTORY)

        fun transaction() = BackupFileTransaction(data, root)

        fun file(name: String): File {
            check(!Files.isSymbolicLink(root.toPath())) { "恢复事务目录不能是符号链接" }
            val value = File(root, name)
            check(value.parentFile == root && !Files.isSymbolicLink(value.toPath())) { "恢复元数据路径无效" }
            return value
        }

        fun metadata(name: String): File {
            check(
                name in
                    setOf(
                        PLAN,
                        "$PLAN.pending",
                        BEFORE,
                        "$BEFORE.pending",
                        BEFORE_OUTBOX,
                        "$BEFORE_OUTBOX.pending",
                    ),
            ) {
                "恢复元数据文件无效"
            }
            return file(name)
        }
    }

    private data class Plan(
        val token: String,
        val versionCode: Int,
        val roots: List<String>,
        val files: List<BackupArchiveEntry>,
        val portable: JSONObject,
    ) {
        fun encode(): JSONObject =
            JSONObject()
                .put("version", 1)
                .put("processToken", token)
                .put("appVersionCode", versionCode)
                .put("roots", JSONArray(roots))
                .put(
                    "files",
                    JSONArray().apply {
                        files.forEach { file ->
                            put(
                                JSONObject()
                                    .put("path", file.path)
                                    .put("size", file.size)
                                    .put("sha256", file.sha256)
                                    .apply {
                                        file.ownerExecutable?.let { put("ownerExecutable", it) }
                                    },
                            )
                        }
                    },
                )
                .put("portable", portable)
    }
}

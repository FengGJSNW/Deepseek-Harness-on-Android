package dev.deepseek.mobile

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import org.json.JSONArray
import org.json.JSONObject

/**
 * Filesystem-only restore transaction. The caller holds the Work/Chat write gates during swap,
 * reload, commit and rollback, and restores portable preferences before finishCleanup. No SQLite
 * file is opened here: role-chat must be an already validated, closed database snapshot.
 */
internal class BackupFileTransaction(
    dataRoot: File,
    transactionRoot: File,
    private val syncDirectory: (File) -> Unit = ::syncBackupDirectory,
    private val afterStep: (String) -> Unit = {},
    private val applyOwnerMode: (String, File, Boolean?) -> Unit = BackupWorkspaceMode::apply,
) {
    private val data = dataRoot.canonicalFile.toPath()
    private val transaction = data.resolve(DIRECTORY)
    private val newRoot = transaction.resolve("new")
    private val oldRoot = transaction.resolve("old")
    private val journal = transaction.resolve("journal.json")
    private val pending = transaction.resolve("journal.pending")

    init {
        require(!Files.isSymbolicLink(dataRoot.toPath())) { "数据目录不能是符号链接" }
        require(Files.isDirectory(data, NOFOLLOW_LINKS)) { "数据目录不存在" }
        require(
            transactionRoot.toPath().toAbsolutePath().normalize() ==
                dataRoot.toPath().toAbsolutePath().normalize().resolve(DIRECTORY),
        ) {
            "恢复事务目录必须位于应用数据目录内"
        }
        validatePath(transaction)
    }

    /** Copies only frozen, validated staging roots. null explicitly restores an absent root. */
    fun prepare(replacements: Map<String, File?>, checkCancelled: () -> Unit = {}) {
        require(replacements.isNotEmpty()) { "备份没有可恢复内容" }
        validateRoots(replacements.keys)
        check(!hasJournal() && !exists(newRoot) && !exists(oldRoot) && !exists(pending)) {
            "上次恢复尚未完成清理"
        }
        createDirectories(transaction)
        try {
            createDirectories(newRoot)
            createDirectories(oldRoot)
            val entries =
                replacements.entries
                    .sortedBy { it.key }
                    .map { (root, source) ->
                        checkCancelled()
                        if (source != null) {
                            val from = source.toPath().toAbsolutePath().normalize()
                            require(!Files.isSymbolicLink(from)) { "备份源不能是符号链接" }
                            val canonical = source.canonicalFile.toPath()
                            require(!canonical.startsWith(transaction)) { "备份源不能位于恢复事务目录" }
                            require(allowedRoots.none { canonical.startsWith(data.resolve(it)) }) {
                                "恢复只能读取暂存快照，不能复制正在使用的数据"
                            }
                            validateSourcePath(from)
                            copyTree(from, newRoot.resolve(root), checkCancelled)
                        }
                        Entry(root, source != null, null)
                    }
                    .flatMap { entry ->
                        listOf(entry) + sidecars(entry.path).map { Entry(it, false, null) }
                    }
            checkCancelled()
            writeJournal(Journal(Phase.PREPARED, entries))
        } catch (failure: Throwable) {
            // Once a journal exists, recovery owns the resources, even if a durability call failed.
            if (!hasJournal()) {
                runCatching {
                        deleteTree(newRoot)
                        deleteTree(oldRoot)
                        deleteTree(pending)
                    }
                    .exceptionOrNull()
                    ?.let(failure::addSuppressed)
            }
            throw failure
        }
    }

    /** Called inside the caller's write gate. Exceptions retain the journal and rollback copies. */
    fun swap(checkCancelled: () -> Unit = {}) {
        val prepared = readJournal()
        check(prepared.phase == Phase.PREPARED) { "恢复事务尚未准备完成" }
        val createdParents = mutableSetOf<String>()
        val entries =
            prepared.entries.map { entry ->
                checkCancelled()
                val live = data.resolve(entry.path)
                validateTree(live)
                validateTree(newRoot.resolve(entry.path))
                check(!exists(oldRoot.resolve(entry.path))) { "回退目录不为空" }
                check(exists(newRoot.resolve(entry.path)) == entry.replacement) { "暂存备份不完整" }
                var parent = live.parent
                while (parent != data) {
                    if (!exists(parent))
                        createdParents += data.relativize(parent).toString().replace('\\', '/')
                    parent = parent.parent
                }
                entry.copy(original = exists(live))
            }
        var state = Journal(Phase.SWAPPING, entries, createdParents.sorted())
        writeJournal(state)
        for (entry in entries) {
            checkCancelled()
            val live = data.resolve(entry.path)
            if (entry.original == true) {
                move(live, oldRoot.resolve(entry.path))
                afterStep("old:${entry.path}")
            }
            checkCancelled()
            if (entry.replacement) {
                move(newRoot.resolve(entry.path), live)
                afterStep("new:${entry.path}")
            }
        }
        state = state.copy(phase = Phase.SWAPPED)
        writeJournal(state)
    }

    /** Marks completion only after all data and portable preferences have successfully reloaded. */
    fun commit() {
        val state = readJournal()
        check(state.phase == Phase.SWAPPED) { "恢复替换尚未完成" }
        writeJournal(state.copy(phase = Phase.COMMITTED))
    }

    /** Idempotent and deliberately non-cancellable; rollback must finish before writers restart. */
    fun rollback() {
        var state = readJournal()
        check(state.phase != Phase.COMMITTED) { "已提交的恢复不能自动回退" }
        if (state.phase == Phase.ROLLED_BACK) return
        if (state.phase == Phase.PREPARED) {
            writeJournal(state.copy(phase = Phase.ROLLED_BACK))
            return
        }
        state = state.copy(phase = Phase.ROLLING_BACK)
        writeJournal(state)
        for (entry in state.entries.asReversed()) {
            val live = data.resolve(entry.path)
            val old = oldRoot.resolve(entry.path)
            val staged = newRoot.resolve(entry.path)
            validatePath(live)
            validatePath(old)
            validatePath(staged)
            if (entry.original == true) {
                if (exists(old)) {
                    // Validate the complete rollback copy BEFORE removing any current data.
                    validateTree(old)
                    deleteTree(live)
                    afterStep("rollback-remove:${entry.path}")
                    move(old, live)
                    afterStep("rollback-old:${entry.path}")
                } else {
                    // It was never moved, or a previous recovery already moved it back.
                    // In particular, an absent old copy NEVER authorizes deleting the live root.
                    check(exists(live)) { "缺少原始数据及其回退副本，已保留恢复现场" }
                    validateTree(live)
                }
            } else {
                check(entry.original == false && !exists(old)) { "恢复日志与回退副本不一致" }
                if (exists(live)) {
                    check(entry.replacement && !exists(staged)) { "恢复期间出现冲突文件，已保留数据" }
                    deleteTree(live)
                    afterStep("rollback-remove:${entry.path}")
                }
            }
        }
        for (parent in state.createdParents.sortedByDescending { it.length }) {
            val directory = data.resolve(parent)
            validatePath(directory)
            if (exists(directory) && Files.isDirectory(directory, NOFOLLOW_LINKS)) {
                val empty = Files.newDirectoryStream(directory).use { !it.iterator().hasNext() }
                if (empty) {
                    Files.delete(directory)
                    syncDirectory(directory.parent.toFile())
                }
            }
        }
        writeJournal(state.copy(phase = Phase.ROLLED_BACK))
    }

    fun hasJournal(): Boolean {
        validatePath(journal)
        return exists(journal)
    }

    fun isPrepared(): Boolean = hasJournal() && readJournal().phase == Phase.PREPARED

    fun roots(): Set<String> =
        readJournal().entries.map { it.path }.filter { it in allowedRoots }.toSet()

    fun originalsCaptured(): Boolean =
        hasJournal() && readJournal().entries.any { it.original != null }

    fun isCommitted(): Boolean = hasJournal() && readJournal().phase == Phase.COMMITTED

    /** Required before cleanup when retrying a commit whose directory sync may have failed. */
    fun confirmCommittedDurable() {
        check(readJournal().phase == Phase.COMMITTED) { "恢复事务尚未提交" }
        val descriptor =
            Os.open(
                journal.toString(),
                OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC,
                0,
            )
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
        syncDirectory(transaction.toFile())
        syncDirectory(data.toFile())
    }

    /**
     * The caller must restore preferences first. portable-before.json is NOT owned or removed by
     * this method: delete it only after this succeeds, so repeated startup recovery stays safe.
     */
    fun finishCleanup() {
        if (hasJournal()) {
            check(readJournal().phase in setOf(Phase.COMMITTED, Phase.ROLLED_BACK)) {
                "恢复或回退尚未完成，不能删除回退副本"
            }
        }
        deleteTree(newRoot)
        deleteTree(oldRoot)
        deleteTree(pending)
        // Journal is last: interruption before this point still has an unambiguous recovery phase.
        deleteTree(journal)
        if (exists(transaction)) {
            val empty = Files.newDirectoryStream(transaction).use { !it.iterator().hasNext() }
            if (empty) {
                Files.delete(transaction)
                syncDirectory(data.toFile())
            }
        }
    }

    private fun writeJournal(state: Journal) {
        validatePath(journal)
        validatePath(pending)
        val encoded =
            JSONObject()
                .put("version", 1)
                .put("phase", state.phase.name)
                .put(
                    "entries",
                    JSONArray().apply {
                        state.entries.forEach { entry ->
                            put(
                                JSONObject()
                                    .put("path", entry.path)
                                    .put("replacement", entry.replacement)
                                    .put("original", entry.original ?: JSONObject.NULL),
                            )
                        }
                    },
                )
                .put("createdParents", JSONArray(state.createdParents))
                .toString()
                .toByteArray(Charsets.UTF_8)
        check(encoded.size <= MAX_JOURNAL_BYTES) { "恢复日志过大" }
        FileOutputStream(pending.toFile()).use { output ->
            output.write(encoded)
            output.fd.sync()
        }
        Files.move(pending, journal, ATOMIC_MOVE, REPLACE_EXISTING)
        syncDirectory(transaction.toFile())
        afterStep("journal:${state.phase}")
    }

    private fun readJournal(): Journal {
        validatePath(journal)
        check(Files.isRegularFile(journal, NOFOLLOW_LINKS)) { "恢复日志不存在" }
        val size = Files.size(journal)
        check(size in 1..MAX_JOURNAL_BYTES.toLong()) { "恢复日志大小无效" }
        val bytes =
            Files.newInputStream(journal, READ, NOFOLLOW_LINKS).use { input ->
                val result = ByteArray(size.toInt())
                var offset = 0
                while (offset < result.size) {
                    val count = input.read(result, offset, result.size - offset)
                    check(count > 0) { "恢复日志不完整" }
                    offset += count
                }
                check(input.read() == -1) { "恢复日志发生变化" }
                result
            }
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        check(json.getInt("version") == 1) { "不支持的恢复日志版本" }
        val phase = Phase.valueOf(json.getString("phase"))
        val array = json.getJSONArray("entries")
        check(array.length() in 1..transactionRoots.size) { "恢复日志内容无效" }
        val entries =
            (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val replacement = item.get("replacement")
                val original = item.get("original")
                check(
                    replacement is Boolean && (original is Boolean || original == JSONObject.NULL),
                ) {
                    "恢复日志状态无效"
                }
                Entry(item.getString("path"), replacement as Boolean, original as? Boolean)
            }
        validateRoots(entries.map { it.path }, allowSidecars = true)
        check(
            entries
                .filter { it.path !in allowedRoots }
                .all { extra ->
                    !extra.replacement &&
                        entries.any { entry -> extra.path in sidecars(entry.path) }
                },
        ) {
            "恢复旁文件日志无效"
        }
        check(
            entries
                .filter { it.path in allowedRoots }
                .all { entry ->
                    sidecars(entry.path).all { sidecar ->
                        entries.any { it.path == sidecar && !it.replacement }
                    }
                },
        ) {
            "恢复旁文件日志不完整"
        }
        check(
            phase in setOf(Phase.PREPARED, Phase.ROLLED_BACK) ||
                entries.all { it.original != null },
        ) {
            "恢复日志缺少原始状态"
        }
        val parents = json.getJSONArray("createdParents")
        check(parents.length() <= allowedParents.size) { "恢复父目录记录无效" }
        val created = (0 until parents.length()).map { parents.getString(it) }
        check(
            created.distinct().size == created.size &&
                created.all { parent ->
                    parent in allowedParents &&
                        entries.any { it.path.startsWith("$parent/") && it.original == false }
                },
        ) {
            "恢复父目录超出范围"
        }
        return Journal(phase, entries, created)
    }

    private fun validateRoots(roots: Collection<String>, allowSidecars: Boolean = false) {
        val allowed = if (allowSidecars) transactionRoots else allowedRoots
        require(roots.size == roots.distinct().size && roots.all { it in allowed }) {
            "恢复路径超出允许范围"
        }
        require(roots.none { root -> roots.any { it != root && root.startsWith("$it/") } }) {
            "恢复路径不能相互包含"
        }
    }

    private fun validatePath(path: Path) {
        check(path.normalize() == path && path.startsWith(data)) { "恢复路径越界" }
        var current = data
        for (part in data.relativize(path)) {
            current = current.resolve(part)
            if (exists(current)) {
                val attributes = attributes(current)
                check(!attributes.isSymbolicLink) { "恢复路径含符号链接" }
                check(attributes.isDirectory || attributes.isRegularFile) { "恢复路径不是普通文件" }
                if (current != path) check(attributes.isDirectory) { "恢复父路径不是目录" }
            }
        }
    }

    private fun validateSourcePath(path: Path) {
        var current: Path? = path
        while (current != null) {
            check(!Files.isSymbolicLink(current)) { "暂存备份路径含符号链接" }
            current = current.parent
        }
        check(exists(path)) { "暂存备份不存在" }
    }

    private fun validateTree(path: Path) {
        validatePath(path)
        if (!exists(path)) return
        walk(path) { _, _ -> }
    }

    private fun walk(path: Path, action: (Path, BasicFileAttributes) -> Unit) {
        var visited = 0
        fun visit(current: Path, depth: Int) {
            check(depth <= MAX_DEPTH && ++visited <= MAX_NODES) { "恢复目录层级或文件数超出限制" }
            val item = attributes(current)
            check(!item.isSymbolicLink && (item.isDirectory || item.isRegularFile)) {
                "恢复数据包含符号链接或特殊文件"
            }
            action(current, item)
            if (item.isDirectory)
                Files.newDirectoryStream(current).use { children ->
                    for (child in children) visit(child, depth + 1)
                }
        }
        visit(path, 0)
    }

    private fun copyTree(source: Path, destination: Path, checkCancelled: () -> Unit) {
        walk(source) { current, item ->
            checkCancelled()
            val target = destination.resolve(source.relativize(current))
            val relative = newRoot.relativize(target).toString().replace('\\', '/')
            if (item.isDirectory) createDirectories(target)
            else {
                createDirectories(target.parent)
                check(!exists(target)) { "暂存目标已存在" }
                val executable = BackupWorkspaceMode.capture(relative, current.toFile())
                Files.newInputStream(current, READ, NOFOLLOW_LINKS).use { input ->
                    FileOutputStream(target.toFile()).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            checkCancelled()
                            val count = input.read(buffer)
                            if (count < 0) break
                            check(copied + count <= item.size()) { "暂存备份在复制期间发生变化" }
                            output.write(buffer, 0, count)
                            copied += count
                        }
                        check(copied == item.size()) { "暂存备份在复制期间发生变化" }
                        check(
                            executable == BackupWorkspaceMode.capture(relative, current.toFile()),
                        ) {
                            "暂存工作区执行位在复制期间发生变化"
                        }
                        if (executable != null) {
                            applyOwnerMode(relative, target.toFile(), executable)
                            check(
                                BackupWorkspaceMode.capture(relative, target.toFile()) ==
                                    executable,
                            ) {
                                "恢复临时副本执行位不一致"
                            }
                        }
                        output.fd.sync()
                    }
                }
                syncDirectory(target.parent.toFile())
            }
        }
    }

    private fun createDirectories(path: Path) {
        validatePath(path)
        if (exists(path)) {
            check(Files.isDirectory(path, NOFOLLOW_LINKS)) { "恢复目录无效" }
            return
        }
        createDirectories(path.parent)
        Files.createDirectory(path)
        syncDirectory(path.parent.toFile())
    }

    private fun move(source: Path, destination: Path) {
        validatePath(source)
        validatePath(destination)
        check(exists(source) && !exists(destination)) { "恢复替换路径状态不一致" }
        createDirectories(destination.parent)
        // Both roots are inside filesDir; do not fall back to copy/delete across filesystems.
        Files.move(source, destination, ATOMIC_MOVE)
        syncDirectory(source.parent.toFile())
        if (destination.parent != source.parent) syncDirectory(destination.parent.toFile())
    }

    private fun deleteTree(path: Path) {
        validatePath(path)
        if (!exists(path)) return
        validateTree(path)
        fun remove(current: Path) {
            if (Files.isDirectory(current, NOFOLLOW_LINKS)) {
                Files.newDirectoryStream(current).use { children ->
                    for (child in children) remove(child)
                }
            }
            Files.delete(current)
        }
        remove(path)
        syncDirectory(path.parent.toFile())
    }

    private data class Entry(val path: String, val replacement: Boolean, val original: Boolean?)

    private data class Journal(
        val phase: Phase,
        val entries: List<Entry>,
        val createdParents: List<String> = emptyList(),
    )

    private enum class Phase {
        PREPARED,
        SWAPPING,
        SWAPPED,
        ROLLING_BACK,
        ROLLED_BACK,
        COMMITTED,
    }

    companion object {
        const val DIRECTORY = "backup-restore-transaction"
        private const val MAX_JOURNAL_BYTES = 64 * 1024
        private const val MAX_DEPTH = 64
        private const val MAX_NODES = 200_000
        private val allowedRoots =
            (BackupArchive.WORK_ROOTS + BackupArchive.SETTINGS_ROOTS + BackupArchive.CHAT_ROOTS)
                .toSet()
        private val transactionRoots = allowedRoots + allowedRoots.flatMap(::sidecars)
        private val allowedParents =
            allowedRoots
                .flatMap { root ->
                    val parts = root.split('/')
                    (1 until parts.size).map { parts.take(it).joinToString("/") }
                }
                .toSet()

        private fun sidecars(root: String): List<String> =
            if (
                root in allowedRoots &&
                    '/' !in root &&
                    (root.endsWith(".json") || root.endsWith(".md"))
            )
                listOf("$root.bak", "$root.new")
            else emptyList()

        /**
         * Returns true whenever old portable preferences must also be reapplied, including retries.
         */
        fun recover(
            dataRoot: File,
            transactionRoot: File,
            syncDirectory: (File) -> Unit = ::syncBackupDirectory,
        ): Boolean {
            val recovery = BackupFileTransaction(dataRoot, transactionRoot, syncDirectory)
            if (!recovery.hasJournal() || recovery.isCommitted()) return false
            recovery.rollback()
            return true
        }

        private fun exists(path: Path): Boolean = Files.exists(path, NOFOLLOW_LINKS)

        private fun attributes(path: Path): BasicFileAttributes =
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    }
}

private fun syncBackupDirectory(directory: File) {
    val descriptor =
        Os.open(
            directory.absolutePath,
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

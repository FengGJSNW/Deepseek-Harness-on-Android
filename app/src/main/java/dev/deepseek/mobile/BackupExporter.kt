package dev.deepseek.mobile

import android.content.Context
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Freeze first, then release Chat before compression or a document-provider write. */
internal object BackupExporter {
    /** Acquiring permission is the only admission check; refusal has no cleanup side effects. */
    internal suspend fun <T> captureChat(
        acquire: () -> ChatMaintenanceSession,
        snapshot: () -> T,
    ): T {
        currentCoroutineContext().ensureActive()
        val maintenance = acquire()
        var closed = false
        var closeStarted = false
        try {
            currentCoroutineContext().ensureActive()
            closeStarted = true
            maintenance.closeDatabase()
            closed = true
            return snapshot()
        } finally {
            // Reopen original data even after cancellation. Failed reopening keeps admission gated;
            // do not resume or silently swallow the failure and publish an incomplete snapshot.
            withContext(NonCancellable) {
                if (closed) {
                    maintenance.reload(restored = false)
                    maintenance.resume()
                } else if (!closeStarted) {
                    // Cancellation before close is safe to release. A failed close may be partial;
                    // keep admission closed until explicit recovery/restart, never guess it is
                    // open.
                    maintenance.resume()
                }
            }
        }
    }

    suspend fun write(
        context: Context,
        output: OutputStream,
        experience: ByteArray,
        portable: JSONObject,
        limit: Long,
    ) {
        val app = context.applicationContext
        val jobContext = currentCoroutineContext()
        val cancelled = { jobContext.ensureActive() }
        var directory: File? = null
        try {
            withContext(Dispatchers.IO) {
                val folder = BackupFiles.staging(app).also { directory = it }
                val data = app.filesDir.canonicalFile
                val staged = File(folder, "snapshot").apply { check(mkdir()) }
                val limits =
                    BackupArchiveLimits(totalBytes = minOf(limit, BackupArchiveLimits().totalBytes))
                val frozen = BackupSnapshot.capture(app, data, cancelled)
                fun sources(): List<File> =
                    BackupArchive.WORK_ROOTS.flatMap { root ->
                            BackupFiles.files(File(data, root), cancelled)
                        }
                        .filter { file ->
                            val path = file.relativeTo(data).invariantSeparatorsPath
                            frozen.includes(file, data) &&
                                (!path.startsWith("harness/context/") ||
                                    path.startsWith("harness/context/instructions/") ||
                                    path.startsWith("harness/context/summaries/"))
                        }
                        .sortedBy { it.path }
                val source = sources()
                require(source.size < limits.maxEntries) { "备份文件数量超出限制" }
                var total = 0L
                val executable = source.associate { file ->
                    val path = file.relativeTo(data).invariantSeparatorsPath
                    path to BackupWorkspaceMode.capture(path, file)
                }
                val fingerprints = source.associate { file ->
                    cancelled()
                    val relative = file.relativeTo(data).invariantSeparatorsPath
                    val target = File(staged, relative)
                    val copied =
                        BackupFiles.copy(
                            file,
                            target,
                            minOf(limits.fileBytes, limits.totalBytes - total),
                            cancelled,
                        )
                    BackupWorkspaceMode.apply(relative, target, executable.getValue(relative))
                    total += copied.first
                    relative to copied
                }
                // An independent UI/terminal writer may outlive a task. Detect changing sources
                // instead of publishing a mixture, even when the service reports itself idle.
                check(source.map { it.path } == sources().map { it.path }) {
                    "Work 文件正在变化，请停止编辑后重试"
                }
                for (file in source) {
                    cancelled()
                    val before =
                        fingerprints.getValue(file.relativeTo(data).invariantSeparatorsPath)
                    val now =
                        file.inputStream().use {
                            BackupFiles.copy(it, null, limits.fileBytes, cancelled)
                        }
                    val relative = file.relativeTo(data).invariantSeparatorsPath
                    check(
                        before == now &&
                            executable.getValue(relative) ==
                                BackupWorkspaceMode.capture(relative, file),
                    ) {
                        "Work 文件或执行位正在变化，请停止编辑后重试"
                    }
                }
                check(
                    BackupSnapshot.capture(app, data, cancelled)
                        .omittedBackups
                        .containsAll(frozen.omittedBackups),
                ) {
                    "备份引用在打包期间发生变化，请重试"
                }
                File(staged, "experience.json").writeBytes(experience)
                val transportSettings = JSONObject(portable.toString())
                val native = NativeChatService.get(app)
                // Admission is atomic with all Chat operations, including transcription outside
                // turns. Busy export must never cancel user work to obtain its snapshot.
                captureChat(acquire = { native.pauseForExport() }) {
                    val profile = BackupChatProfiles.capture(app)
                    fun profileValues(value: JSONObject): Map<String, Any> =
                        value.keys().asSequence().associateWith { value.get(it) }
                    val chat = File(data, "role-chat")
                    for (file in BackupFiles.files(chat, cancelled)) {
                        val name = file.relativeTo(chat).invariantSeparatorsPath
                        if (name != "chat.sqlite3" && !name.startsWith("attachments/")) continue
                        val target = File(staged, "role-chat/$name")
                        val copied =
                            BackupFiles.copy(
                                file,
                                target,
                                minOf(limits.fileBytes, limits.totalBytes - total),
                                cancelled,
                            )
                        total += copied.first
                    }
                    check(File(staged, "role-chat/chat.sqlite3").isFile) { "Chat 快照不完整" }
                    check(
                        profileValues(profile) == profileValues(BackupChatProfiles.capture(app)),
                    ) {
                        "角色配置正在变化，请停止编辑后重新备份"
                    }
                    transportSettings.getJSONObject("groups").put(BackupChatProfiles.group, profile)
                }
                File(staged, "portable-settings.json")
                    .writeText(
                        BackupPortableSettings.sanitizeForImport(transportSettings).toString(),
                    )
                // Strip connection secrets from the copy, never from the user's live Chat database.
                BackupChatValidation.validateAndSanitize(File(staged, "role-chat"), cancelled)
                val scopes =
                    listOf(
                        BackupArchiveScope("work", BackupArchive.WORK_ROOTS),
                        BackupArchiveScope("settings", BackupArchive.SETTINGS_ROOTS),
                        BackupArchiveScope("chat", BackupArchive.CHAT_ROOTS),
                    )
                val files =
                    BackupFiles.files(staged, cancelled).map {
                        BackupArchiveSource(
                            it.relativeTo(staged).invariantSeparatorsPath,
                            file = it,
                        )
                    }
                BackupArchive.write(
                    output,
                    files,
                    BackupArchiveMetadata(
                        System.currentTimeMillis(),
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE,
                        scopes,
                    ),
                    limits,
                    cancelled,
                )
            }
        } finally {
            directory?.let { folder ->
                withContext(NonCancellable + Dispatchers.IO) { BackupFiles.discard(app, folder) }
            }
        }
    }
}

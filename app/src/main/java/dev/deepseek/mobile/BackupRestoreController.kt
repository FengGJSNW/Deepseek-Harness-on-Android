package dev.deepseek.mobile

import android.content.Context
import android.net.Uri
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Explicit user flow; it never replaces live data or starts a background restore service. */
internal object BackupRestoreController {
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(BackupRecovery.lastOutcome ?: BackupRestoreState())
    val state = mutableState.asStateFlow()
    private var running: Job? = null
    private var selected: Selection? = null
    private var application: Context? = null

    private data class Selection(
        val directory: File,
        val archive: File,
        val inspected: BackupArchivePreview,
    )

    fun inspect(context: Context, uri: Uri) {
        if (running?.isCompleted == false || state.value.phase != BackupRestorePhase.IDLE) return
        val app = context.applicationContext
        application = app
        mutableState.value =
            BackupRestoreState(
                BackupRestorePhase.VALIDATING,
                message = "正在检查 ZIP、版本、内容与可恢复范围…",
                cancelAllowed = true,
            )
        start {
            var directory: File? = null
            try {
                val active = currentCoroutineContext()
                val result =
                    withContext(Dispatchers.IO) {
                        require(uri.scheme == "content") { "请选择系统文件选择器中的 ZIP 文件" }
                        val dir = BackupFiles.staging(app).also { directory = it }
                        val archive = File(dir, "selected.zip")
                        val available = dir.usableSpace
                        val limit =
                            minOf(
                                BackupArchiveLimits().archiveBytes,
                                if (available > 0) available else Long.MAX_VALUE,
                            )
                        requireNotNull(app.contentResolver.openInputStream(uri)) { "无法读取所选备份" }
                            .use { input ->
                                archive.outputStream().use { output ->
                                    BackupFiles.copy(input, output, limit) { active.ensureActive() }
                                }
                            }
                        val preview =
                            validate(archive, File(dir, "preview")) { active.ensureActive() }
                        Selection(dir, archive, preview)
                    }
                currentCoroutineContext().ensureActive()
                selected = result
                directory = null
                mutableState.value =
                    BackupRestoreState(
                        BackupRestorePhase.PREVIEW,
                        preview(result.inspected),
                        cancelAllowed = true,
                    )
            } catch (cancelled: CancellationException) {
                mutableState.value = BackupRestoreState()
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value =
                    BackupRestoreState(
                        BackupRestorePhase.FAILED,
                        message = failure.message ?: "备份校验失败",
                    )
            } finally {
                directory?.let { discard(app, it) }
            }
        }
    }

    fun confirmRestore() {
        val selection = selected ?: return
        val app = application ?: return
        if (running?.isCompleted == false || state.value.phase != BackupRestorePhase.PREVIEW) return
        mutableState.value =
            state.value.copy(
                phase = BackupRestorePhase.RESTORING,
                message = "正在准备恢复；当前数据尚未替换…",
                cancelAllowed = true,
            )
        start {
            try {
                val active = currentCoroutineContext()
                withContext(Dispatchers.IO) {
                    // Re-extract the immutable private archive; do not trust a stale preview tree.
                    BackupFiles.discard(app, selection.directory, "preview")
                    val second =
                        validate(selection.archive, File(selection.directory, "confirmed")) {
                            active.ensureActive()
                        }
                    require(second.archiveSha256 == selection.inspected.archiveSha256) {
                        "备份已变化，请重新选择"
                    }
                    val settings = portable(second.staging)
                    BackupRecovery.prepare(app, second.staging, second.manifest, settings) {
                        active.ensureActive()
                    }
                }
                // PREPARED is durable. A cancellation racing completion must cancel that prepared
                // transaction, never report an unconfirmed restore as queued.
                currentCoroutineContext().ensureActive()
                mutableState.value =
                    state.value.copy(
                        phase = BackupRestorePhase.WAITING_RESTART,
                        message = "恢复已准备，尚未替换当前数据。请完全关闭应用后重新打开；下次完整启动时应用，启动前仍可取消。",
                        cancelAllowed = true,
                    )
            } catch (cancelled: CancellationException) {
                val undo =
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { BackupRecovery.cancelPrepared(app) }
                    }
                mutableState.value =
                    if (undo.isSuccess) BackupRestoreState()
                    else
                        state.value.copy(
                            phase = BackupRestorePhase.WAITING_RESTART,
                            message =
                                "取消尚未完成，暂存记录仍可能在下次启动应用。请重试取消：${undo.exceptionOrNull()?.message}",
                            cancelAllowed = true,
                        )
                throw cancelled
            } catch (failure: Exception) {
                val pending =
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { BackupRecovery.hasPrepared(app) }.getOrDefault(true)
                    }
                mutableState.value =
                    state.value.copy(
                        phase =
                            if (pending) BackupRestorePhase.WAITING_RESTART
                            else BackupRestorePhase.FAILED,
                        message = failure.message ?: "无法准备恢复",
                        cancelAllowed = pending,
                    )
            } finally {
                selected = null
                discard(app, selection.directory)
            }
        }
    }

    fun cancel() {
        if (!state.value.cancelAllowed) return
        if (running?.isCompleted == false) {
            running?.cancel()
            return
        }
        val app = application ?: return
        val phase = state.value.phase
        mutableState.value = state.value.copy(cancelAllowed = false)
        start {
            try {
                withContext(Dispatchers.IO) {
                    if (
                        phase == BackupRestorePhase.WAITING_RESTART ||
                            phase == BackupRestorePhase.RESTORING
                    )
                        BackupRecovery.cancelPrepared(app)
                }
                selected?.let { discard(app, it.directory) }
                selected = null
                mutableState.value = BackupRestoreState()
            } catch (failure: Exception) {
                mutableState.value =
                    state.value.copy(
                        phase = phase,
                        message = "取消未完成：${failure.message}。暂存记录已保留，请重试。",
                        cancelAllowed = true,
                    )
            }
        }
    }

    fun dismiss() {
        when (state.value.phase) {
            BackupRestorePhase.WAITING_RESTART -> Unit
            BackupRestorePhase.PREVIEW,
            BackupRestorePhase.VALIDATING -> cancel()
            BackupRestorePhase.COMPLETED,
            BackupRestorePhase.FAILED -> {
                if (running?.isCompleted != false) mutableState.value = BackupRestoreState()
            }
            else -> Unit
        }
    }

    private fun start(block: suspend () -> Unit) {
        running = jobs.launch(start = CoroutineStart.LAZY) { block() }.also { it.start() }
    }

    private suspend fun discard(context: Context, directory: File) =
        withContext(NonCancellable + Dispatchers.IO) {
            // Cleanup only concerns our private staging. A cleanup failure must never change the
            // committed/pending outcome or trigger a second restore.
            runCatching { BackupFiles.discard(context, directory) }
        }

    private fun validate(
        archive: File,
        stage: File,
        checkCancelled: () -> Unit,
    ): BackupArchivePreview {
        val inspected =
            BackupArchive.inspectAndExtract(archive, stage, checkCancelled = checkCancelled)
        checkCancelled()
        BackupSemanticValidation.validateAndSanitize(
            stage,
            inspected.manifest.scopes.flatMap { it.roots }.toSet(),
        )
        if (inspected.manifest.scopes.any { it.id == "chat" })
            BackupChatValidation.validateAndSanitize(File(stage, "role-chat"), checkCancelled)
        portable(stage)
        checkCancelled()
        return inspected
    }

    private fun portable(stage: File): JSONObject {
        val current = File(stage, "portable-settings.json")
        if (current.isFile)
            return JSONObject(current.readText()).also(BackupPortableSettings::validate)
        val legacy = File(stage, "experience.json")
        return if (legacy.isFile) BackupPortableSettings.legacy(JSONObject(legacy.readText()))
        else JSONObject().put("version", 1).put("groups", JSONObject())
    }

    private fun preview(value: BackupArchivePreview): BackupRestorePreview {
        val manifest = value.manifest
        return BackupRestorePreview(
            version = manifest.version,
            legacy = value.legacy,
            createdAt =
                if (manifest.createdAt > 0)
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                        .format(Date(manifest.createdAt))
                else "旧备份未记录时间",
            appVersion = manifest.appVersion.ifBlank { "旧备份未记录版本" },
            scopes =
                manifest.scopes.map { scope ->
                    val files =
                        manifest.files.filter { item ->
                            scope.roots.any { item.path == it || item.path.startsWith("$it/") }
                        }
                    BackupScopePreview(
                        title =
                            when (scope.id) {
                                "work" -> "Work 会话、记忆与工作文件"
                                "chat" -> "本机 Chat 会话、角色与媒体"
                                else -> "可迁移设置"
                            },
                        files = files.size,
                        bytes = files.sumOf { it.size },
                        strategy =
                            if (scope.id == "settings") "只恢复白名单中的设置，未包含项保留。"
                            else "覆盖以下范围，未包含范围保留；已声明的空范围会清空现有内容：" + scope.roots.joinToString("、"),
                    )
                },
            warnings =
                buildList {
                    add("准备后需完全关闭并重新启动应用；当前进程只保存暂存数据。恢复按范围覆盖，不合并会话。")
                    if (value.legacy) add("旧备份未包含本机 Chat 和完整设置；只恢复实际包含的范围。")
                    add(BackupPortableSettings.excludedDescription)
                    add(BackupSemanticValidation.recoveryDescription)
                    add("不包含云端会话、沙箱磁盘/运行态、外部工作目录或视频临时缓存；角色配置包含，模型、知识库与机器人连接需要重新选择。")
                    add("恢复前会保留原数据与设置；失败回滚。没有恢复成功前，不删除回退副本。")
                },
        )
    }
}

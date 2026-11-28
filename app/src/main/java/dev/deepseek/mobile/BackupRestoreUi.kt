package dev.deepseek.mobile

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Rendering never starts a restore. Only the explicit confirmation invokes the controller. */
@Composable
internal fun BackupRestorePanel(
    state: BackupRestoreState,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state.phase == BackupRestorePhase.IDLE) return
    val completed =
        state.phase == BackupRestorePhase.COMPLETED || state.phase == BackupRestorePhase.FAILED
    val waitingRestart = state.phase == BackupRestorePhase.WAITING_RESTART
    val close = {
        if (completed || waitingRestart) onDismiss() else if (state.cancelAllowed) onCancel()
    }
    WhaleSheet(
        title =
            when (state.phase) {
                BackupRestorePhase.VALIDATING -> "检查备份"
                BackupRestorePhase.PREVIEW -> "确认恢复范围"
                BackupRestorePhase.WAITING_RESTART -> "等待重启恢复"
                BackupRestorePhase.RESTORING -> "正在准备恢复"
                BackupRestorePhase.ROLLING_BACK -> "正在回退"
                BackupRestorePhase.COMPLETED -> "恢复完成"
                BackupRestorePhase.FAILED -> "未完成恢复"
                BackupRestorePhase.IDLE -> ""
            },
        close = close,
    ) {
        Column(
            Modifier.fillMaxWidth().testTag("backup-restore-panel"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.phase == BackupRestorePhase.PREVIEW) {
                state.preview?.let { BackupRestorePreviewContent(it) }
            }
            if (
                state.phase in
                    setOf(
                        BackupRestorePhase.VALIDATING,
                        BackupRestorePhase.RESTORING,
                        BackupRestorePhase.ROLLING_BACK,
                    )
            ) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("backup-restore-progress"))
            }
            if (waitingRestart) {
                Text(
                    "备份已验证并暂存，尚未覆盖当前内容。请完全关闭应用后重新打开；下次完整启动时应用，启动前仍可取消。",
                    style = PrismTypography.callout,
                )
            }
            if (state.message.isNotBlank()) {
                Text(
                    state.message,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = PrismTypography.callout,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (
                state.phase == BackupRestorePhase.ROLLING_BACK ||
                    (state.phase == BackupRestorePhase.RESTORING && !state.cancelAllowed)
            ) {
                Text(
                    "正在完成恢复准备或回退，请保持应用打开；完成前不能关闭此面板。",
                    style = PrismTypography.footnote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DshaActionRow {
                if (completed) {
                    DshaTonalButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("backup-restore-close"),
                    ) {
                        DshaButtonLabel("关闭")
                    }
                } else {
                    DshaTonalButton(
                        onClick = { if (state.cancelAllowed) onCancel() },
                        enabled = state.cancelAllowed,
                        modifier = Modifier.testTag("backup-restore-cancel"),
                    ) {
                        DshaButtonLabel(
                            when (state.phase) {
                                BackupRestorePhase.PREVIEW -> "取消"
                                BackupRestorePhase.WAITING_RESTART -> "取消恢复"
                                else -> "取消操作"
                            },
                        )
                    }
                    if (state.phase == BackupRestorePhase.PREVIEW) {
                        DshaButton(
                            onClick = onConfirm,
                            enabled = state.preview?.scopes?.isNotEmpty() == true,
                            modifier = Modifier.testTag("backup-restore-confirm"),
                        ) {
                            DshaButtonLabel("准备恢复")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupRestorePreviewContent(preview: BackupRestorePreview) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (preview.legacy) "备份格式：旧版 ZIP（版本 ${preview.version}）"
            else "备份格式：版本 ${preview.version}",
            style = PrismTypography.body,
        )
        Text("创建时间：${preview.createdAt.ifBlank { "旧备份未记录" }}", style = PrismTypography.callout)
        Text("来源版本：${preview.appVersion.ifBlank { "未记录" }}", style = PrismTypography.callout)
    }
    Text("将恢复的内容", style = PrismTypography.headline)
    Text(
        "确认后先准备备份，下次完全关闭并重新启动应用时按下列范围恢复。未包含的范围保持现状；列为覆盖的内容会由备份替换。",
        style = PrismTypography.footnote,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    preview.scopes.forEach { scope ->
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(scope.title, style = PrismTypography.body)
            Text(
                "${scope.files} 个文件 · ${Formatter.formatFileSize(context, scope.bytes)}",
                style = PrismTypography.footnote,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (scope.strategy.isNotBlank()) {
                Text(scope.strategy, style = PrismTypography.callout)
            }
        }
    }
    if (preview.warnings.isNotEmpty()) {
        Text("恢复提示", style = PrismTypography.headline)
        preview.warnings.forEach { Text(it, style = PrismTypography.callout) }
    }
    Text(
        "设备密钥与系统授权不会恢复，需要时请重新授权。历史待发消息不会自动补发，未完成任务不会标记为成功。",
        style = PrismTypography.footnote,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

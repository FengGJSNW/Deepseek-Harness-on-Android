package dev.deepseek.mobile

import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SavedBackup(val uri: Uri, val name: String, val size: Long)

@Composable
internal fun SettingsBackups() {
    val ctx = LocalContext.current
    val resume = statusRevision()
    val restore by BackupRestoreController.state.collectAsState()
    val jobs = rememberCoroutineScope()
    var deleting by remember { mutableStateOf(false) }
    var restorePanelHidden by remember { mutableStateOf(false) }
    LaunchedEffect(restore.phase) { restorePanelHidden = false }
    var refresh by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<SavedBackup>?>(null) }
    var error by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf<SavedBackup?>(null) }
    LaunchedEffect(resume, refresh) {
        error = ""
        try {
            rows =
                withContext(Dispatchers.IO) {
                    val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    val cols = arrayOf("_id", "_display_name", "_size")
                    val cursor =
                        requireNotNull(
                            ctx.contentResolver.query(
                                collection,
                                cols,
                                "owner_package_name=? AND _display_name LIKE ? AND is_pending=0",
                                arrayOf(ctx.packageName, "DSHA-backup-%.zip"),
                                "date_added DESC",
                            ),
                        )
                    cursor.use {
                        buildList {
                            while (it.moveToNext()) add(
                                SavedBackup(
                                    ContentUris.withAppendedId(collection, it.getLong(0)),
                                    it.getString(1),
                                    it.getLong(2),
                                ),
                            )
                        }
                    }
                }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message.orEmpty()
        }
    }
    SettingsSection("恢复")
    SettingsGroup {
        SettingsLink(AppIcons.FolderOpen, "选择备份恢复", "选择 ZIP，确认范围后准备，下次完整启动时恢复") {
            if (restore.phase == BackupRestorePhase.IDLE) {
                val activity = MainActivity.current
                if (activity == null) error = "请回到应用主界面后重试" else activity.pickBackupForRestore()
            } else restorePanelHidden = false
        }
        if (restore.phase == BackupRestorePhase.WAITING_RESTART) {
            SettingsLink(AppIcons.Reset, "恢复已准备，等待重启", "尚未覆盖当前内容；启动前仍可取消") {
                restorePanelHidden = false
            }
        }
    }
    SettingsSection("下载目录中的备份")
    SettingsGroup {
        when {
            error.isNotBlank() -> SettingsLink(AppIcons.Reset, "重新读取", error) { refresh++ }
            rows == null -> Info("备份文件", "读取中…")
            rows!!.isEmpty() -> Info("暂无备份文件", "保存到下载后会出现在此处")
            else ->
                rows.orEmpty().forEach { file ->
                    SettingsChoice(
                        AppIcons.FolderOpen,
                        file.name,
                        android.text.format.Formatter.formatFileSize(ctx, file.size),
                    ) { dismiss ->
                        GlassMenuRow(AppIcons.Reset, "恢复此备份", "先检查版本与范围") {
                            dismiss()
                            if (restore.phase == BackupRestorePhase.IDLE)
                                BackupRestoreController.inspect(ctx, file.uri)
                        }
                        GlassMenuRow(AppIcons.FolderOpen, "打开 ZIP", "") {
                            dismiss()
                            runCatching {
                                ctx.startActivity(
                                    Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(file.uri, "application/zip")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                )
                            }
                                .onFailure { error = "没有可打开 ZIP 的应用" }
                        }
                        GlassMenuRow(AppIcons.Close, "删除备份文件", "") {
                            dismiss()
                            remove = file
                        }
                    }
                }
        }
    }
    remove?.let { file ->
        WhaleSheet(
            "删除备份文件？",
            file.name + " 将从下载目录删除，当前会话不受影响。",
            { if (!deleting) remove = null },
        ) {
            DshaActionRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshaTonalButton(onClick = { remove = null }, enabled = !deleting) {
                    DshaButtonLabel("取消")
                }
                DshaTonalButton(
                    onClick = {
                        deleting = true
                        jobs.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    check(ctx.contentResolver.delete(file.uri, null, null) == 1)
                                }
                                refresh++
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                error = "无法删除此备份"
                            } finally {
                                deleting = false
                                remove = null
                            }
                        }
                    },
                    enabled = !deleting,
                ) {
                    DshaButtonLabel(if (deleting) "删除中" else "删除")
                }
            }
        }
    }
    if (!restorePanelHidden) {
        BackupRestorePanel(
            restore,
            onConfirm = BackupRestoreController::confirmRestore,
            onCancel = BackupRestoreController::cancel,
            onDismiss = {
                if (restore.phase == BackupRestorePhase.WAITING_RESTART) restorePanelHidden = true
                BackupRestoreController.dismiss()
            },
        )
    }
}

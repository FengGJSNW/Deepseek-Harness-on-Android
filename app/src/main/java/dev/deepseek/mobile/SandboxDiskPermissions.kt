package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.deepseek.mobile.runtime.SandboxManager

@Composable
internal fun SandboxDiskPermissions(state: SandboxDiskUiState) {
    val context = LocalContext.current
    val manager = remember(context) { SandboxManager.get(context) }
    val disks by state.store.records.collectAsState()
    val records by manager.records.collectAsState()
    val disk = disks.firstOrNull { it.id == state.permissions }
    SettingsEditorPage("挂载权限", { if (!state.busy) state.permissions = "" }) {
        if (disk == null) {
            Text("这块磁盘已删除。", color = WhaleMuted)
        } else {
            DshaCard {
                Text(disk.name, style = PrismTypography.headline)
                Text("/disks/${disk.id}", color = WhaleMuted, style = PrismTypography.caption)
            }
            Text(
                "更改权限前会保存当前运行环境。会话仍需获得对应 Sandbox 的访问权限。",
                color = WhaleMuted,
                style = PrismTypography.footnote,
            )
            SettingsGroup {
                ToggleSetting(
                    "所有 Sandbox",
                    "包含以后新建的实例；下方单独关闭的实例仍不可访问。",
                    disk.allSandboxes,
                    enabled = !state.busy,
                ) { checked ->
                    state.change(disk.id) { it.copy(allSandboxes = checked) }
                }
            }
            SectionLabel("单独设置")
            val eligible = records.filterNot { it.deleting }
            if (eligible.isEmpty())
                Text(
                    "还没有可设置的 Sandbox，可在创建后授予权限。",
                    color = WhaleMuted,
                    style = PrismTypography.footnote,
                )
            SettingsGroup {
                eligible.forEach { record ->
                    ToggleSetting(
                        record.name,
                        record.preset.profile.title,
                        disk.allows(record.id),
                        enabled = !state.busy,
                    ) { checked ->
                        state.change(disk.id) { old ->
                            old.copy(
                                allowed =
                                    if (checked) old.allowed + record.id
                                    else old.allowed - record.id,
                                denied =
                                    if (checked) old.denied - record.id else old.denied + record.id,
                            )
                        }
                    }
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.error.isNotBlank())
                Text(
                    state.error,
                    color = MaterialTheme.colorScheme.error,
                    style = PrismTypography.footnote,
                )
            DshaButton({ state.permissions = "" }, Modifier.fillMaxWidth(), enabled = !state.busy) {
                DshaButtonLabel(if (state.busy) "正在保存…" else "完成")
            }
        }
    }
}

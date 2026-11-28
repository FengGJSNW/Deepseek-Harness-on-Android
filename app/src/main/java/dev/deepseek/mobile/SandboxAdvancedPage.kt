package dev.deepseek.mobile

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.runtime.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException

@Composable
internal fun SandboxAdvancedPage(
    record: SandboxRecord,
    info: RuntimeInfo?,
    storageCache: SandboxStorageCache,
    manager: SandboxManager,
    busy: Boolean,
    back: () -> Unit,
) {
    SettingsEditorPage("高级属性", back) {
        var issue by remember(record.id) { mutableStateOf("") }
        fun change(transform: (SandboxRecord) -> SandboxRecord) {
            try {
                manager.change(record.id, transform)
                issue = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                issue = e.message?.takeIf { it.isNotBlank() } ?: "设置保存失败，请重试"
            }
        }
        val storage by rememberSandboxInstanceUsage(storageCache, record, info, busy)
        val date = remember { DateFormat.getDateTimeInstance() }
        SettingsGroup {
            Info("Sandbox", record.name)
            Info("初始化方式", record.preset.profile.title)
            Info("归属", record.owner.title)
            Info("创建时间", date.format(Date(record.createdAt)))
            if ((info?.savedAt ?: 0) > 0)
                Info("最近检查点", date.format(Date(requireNotNull(info).savedAt)))
            Info(
                "实例存储",
                when {
                    record.deleting -> "删除中…"
                    busy -> "准备完成后读取"
                    else -> storage.label
                },
            )
        }
        Text("同时保留一台运行中的虚拟机；独立数据磁盘在「磁盘」中管理。", color = WhaleMuted, style = PrismTypography.footnote)
        if (!record.deleting) {
            SectionLabel("网络")
            SettingsGroup {
                ToggleSetting("互联网访问", "允许公网 IPv4。局域网、手机服务和设备不开放。", record.internet) { checked ->
                    change { it.copy(internet = checked) }
                }
                ToggleSetting(
                    "代理合成 DNS 的公网解析",
                    "需要开启互联网访问。系统仅返回代理合成地址时，会将域名发送给 Google Public DNS 查询公网 IPv4。跳过单标签和常见内网名称。默认关闭。",
                    record.publicDnsFallback,
                ) { checked ->
                    change { it.copy(publicDnsFallback = checked) }
                }
            }
        }
        if (issue.isNotBlank())
            Text(issue, color = MaterialTheme.colorScheme.error, style = PrismTypography.footnote)
        if (record.diagnostics.isNotBlank()) {
            SectionLabel("诊断和启动日志")
            DshaCard {
                SelectionContainer {
                    Text(record.diagnostics, fontFamily = DshaFonts.mono, fontSize = 11.sp)
                }
            }
        }
    }
}

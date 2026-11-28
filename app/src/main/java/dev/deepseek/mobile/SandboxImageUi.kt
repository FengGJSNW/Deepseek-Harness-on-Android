package dev.deepseek.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.deepseek.mobile.runtime.RuntimeImages
import dev.deepseek.mobile.runtime.SandboxProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The settings page owns the import job, so switching tabs does not cancel it. */
@Stable
internal class SandboxImageImportState(
    val images: RuntimeImages,
    private val scope: CoroutineScope,
) {
    var busy by mutableStateOf(false)
        private set

    var revision by mutableIntStateOf(0)
        private set

    var status by mutableStateOf("")
        private set

    var error by mutableStateOf(false)
        private set

    fun refreshUsage() {
        if (!busy) revision++
    }

    fun import(uri: android.net.Uri) {
        if (busy) return
        busy = true
        error = false
        status = "正在读取镜像…"
        scope.launch {
            try {
                val result = images.importZip(uri) { status = it }
                status =
                    (if (result.kind == "tools") "DSHA Tool" else SandboxProfile.LITE.title) +
                        " 已导入，可重复使用"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = true
                status = e.message ?: "导入失败，请重新选择镜像 ZIP"
            } finally {
                revision++
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberSandboxImageImportState(): SandboxImageImportState {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    return remember(context, scope) { SandboxImageImportState(RuntimeImages.get(context), scope) }
}

@Composable
internal fun SandboxImageImport(state: SandboxImageImportState, storage: SandboxStorageCache) {
    val available by state.images.availableImages.collectAsState()
    val hasBaseTools by state.images.availableBaseTools.collectAsState()
    val revision = statusRevision()
    var help by remember { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) state.import(uri)
        }
    SandboxSectionHeading("基础镜像", "已识别 ${available.size} 个")
    for ((kind, label) in listOf("alpine" to SandboxProfile.LITE.title, "tools" to "DSHA Tool")) {
        key(kind) {
            val usage by
                produceState<SandboxImageUsage?>(null, kind, state.busy, state.revision, revision) {
                    if (!state.busy)
                        value =
                            try {
                                storage.image(state.images, kind, "${state.revision}:$revision")
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                }
            val origin = usage?.origin
            DshaCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp),
                ) {
                    SandboxIcon(if (kind == "tools") AppIcons.FolderOpen else AppIcons.TerminalBox)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(label, style = PrismTypography.headline)
                        Text(
                            if (kind in available) "本机副本可用，可重复创建" else "尚未导入本机副本",
                            color = WhaleMuted,
                            style = PrismTypography.footnote,
                        )
                    }
                }
                Text(
                    when {
                        kind == "tools" -> "Default / Custom 的离线开发工具包"
                        kind in available && !hasBaseTools -> "已导入旧版。导入新版 Lite ZIP 即可离线补齐常用工具。"
                        else -> SandboxProfile.LITE.detail
                    },
                    color = WhaleMuted,
                    style = PrismTypography.caption,
                )
                Info("原 ZIP", usage?.zipBytes?.let(::sandboxDiskUsedLabel) ?: "大小不可用")
                Info("应用私有副本", usage?.privateBytes?.let(::sandboxDiskUsedLabel) ?: "暂不可用")
                origin?.let { (path, exists) ->
                    Text("原文件 · $path", color = WhaleMuted, style = PrismTypography.caption)
                    Text(
                        if (exists) "● 能找到原文件" else "● 原文件已移动或选择授权已失效",
                        color = if (exists) DshaSurface.success else WhaleMuted,
                        style = PrismTypography.caption,
                    )
                }
            }
        }
    }
    DshaActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DshaButton(
            enabled = !state.busy,
            onClick = {
                picker.launch(
                    arrayOf(
                        "application/zip",
                        "application/x-zip-compressed",
                        "application/octet-stream",
                    ),
                )
            },
            modifier = Modifier.testTag("sandbox-import-image"),
        ) {
            DshaButtonLabel(if (state.busy) "导入中…" else "导入镜像 ZIP")
        }
        DshaTonalButton({ help = true }) { DshaButtonLabel("导入说明") }
        DshaTonalButton(onClick = state::refreshUsage, enabled = !state.busy) {
            DshaButtonLabel("刷新占用")
        }
    }
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (state.status.isNotBlank())
        Text(
            state.status,
            color = if (state.error) MaterialTheme.colorScheme.error else WhaleMuted,
            style = PrismTypography.footnote,
        )
    Text(
        "原 ZIP 与应用私有副本分别占空间。私有副本供多个实例共用，原 ZIP 移动后仍可创建 Sandbox；不同工具包中的共用文件不应重复相加。",
        color = WhaleMuted,
        style = PrismTypography.caption,
    )
    if (help)
        WhaleSheet("导入镜像", close = { help = false }) {
            Text("选择 DSHA 提供的镜像 ZIP，导入时会校验内容并保存本机副本。")
            Text(
                "${SandboxProfile.LITE.title} 提供 Alpine 和所有预设共用的 Vim、nano、less、jq、rg、file。Default 和 Custom 的可选开发工具可从 DSHA Tool 离线安装。",
                color = WhaleMuted,
            )
            Text("创建时缺少所选环境需要的镜像或软件包，将按现有下载设置获取。首次启动需解压和准备工具，可在实例详情取消准备并重试。", color = WhaleMuted)
            Text(
                "ZIP 是导入来源，私有副本是已校验的共享镜像与工具；每个实例另有私有磁盘和检查点。实例占用与可挂载的独立数据磁盘分别统计，均为文件逻辑大小。",
                color = WhaleMuted,
            )
            DshaButton({ help = false }, Modifier.fillMaxWidth()) { DshaButtonLabel("知道了") }
        }
}

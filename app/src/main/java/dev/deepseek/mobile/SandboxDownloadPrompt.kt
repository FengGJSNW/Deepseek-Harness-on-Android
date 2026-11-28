package dev.deepseek.mobile

import androidx.compose.runtime.*
import dev.deepseek.mobile.runtime.RuntimeDownload

@Composable
internal fun SandboxDownloadPrompt() {
    val prompt by RuntimeDownload.prompt.collectAsState()
    val error by RuntimeDownload.error.collectAsState()
    prompt?.let { request ->
        WhaleSheet(
            "尝试代理加速？",
            "Sandbox 下载较慢，检测到 FlClash 已有配置。是否开启代理尝试加速？",
            { request.answer.complete(false) },
        ) {
            DshaActionRow {
                DshaButton(onClick = { request.answer.complete(true) }) {
                    DshaButtonLabel("开启代理并继续下载")
                }
                DshaTonalButton(onClick = { request.answer.complete(false) }) {
                    DshaButtonLabel("继续直连")
                }
            }
        }
    }
    if (error.isNotBlank())
        WhaleSheet("代理加速未完成", error, RuntimeDownload::dismissError) {
            DshaTonalButton(onClick = RuntimeDownload::dismissError) { DshaButtonLabel("知道了") }
        }
}

package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil.compose.AsyncImage

@Composable
internal fun AboutSettings(go: (String) -> Unit, references: () -> Unit) {
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    val iconSize = with(LocalDensity.current) { 88.dp.roundToPx() }
    val icon =
        remember(context, iconSize) {
            context.applicationInfo
                .loadIcon(context.packageManager)
                .toBitmap(iconSize, iconSize)
                .asImageBitmap()
        }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(icon, null, Modifier.size(88.dp))
        Text(
            stringResource(R.string.app_name),
            Modifier.widthIn(max = 300.dp).padding(top = 16.dp),
            style = PrismTypography.headline,
            textAlign = TextAlign.Center,
        )
        Text(
            BuildConfig.VERSION_NAME,
            Modifier.padding(top = 5.dp),
            style = PrismTypography.callout,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    SettingsSection("开发者")
    SettingsGroup {
        Row(
            Modifier.fillMaxWidth()
                .clickable { uri.openUri("https://github.com/FengGJSNW") }
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AsyncImage(
                "https://avatars.githubusercontent.com/u/198531217?v=4",
                "FengGJSNW 头像",
                Modifier.size(56.dp).clip(CircleShape).background(WhaleBlue.copy(alpha = .10f)),
                contentScale = ContentScale.Crop,
            )
            Column(Modifier.weight(1f)) {
                Text("FengGJSNW", style = PrismTypography.headline)
                Text(
                    "@FengGJSNW",
                    style = PrismTypography.callout,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(AppIcons.ChevronRight, null, Modifier.size(20.dp))
        }
    }
    SettingsSection("其他")
    SettingsGroup {
        SettingsLink(AppIcons.Globe, "项目地址", "DeepSeek Harness on Android") {
            uri.openUri(DshaRepository)
        }
        SettingsLink(AppIcons.Description, "引用", "开源组件与素材许可", references)
        SettingsLink(AppIcons.Bow, "支持") { go("aboutSupport") }
        SettingsLink(AppIcons.Chat, "帮助") { uri.openUri(DshaRepository + "/issues") }
        SettingsLink(AppIcons.Description, "用户协议") { go("aboutTerms") }
        SettingsLink(AppIcons.Shield, "隐私政策") { go("aboutPrivacy") }
    }
}

@Composable
internal fun AboutDocument(page: String) {
    val uri = LocalUriHandler.current
    val sections =
        when (page) {
            "aboutPrivacy" ->
                listOf(
                    "本机数据" to "会话、角色资料、图片、录音及设置保存在本机应用数据目录。清除应用数据或卸载前，请先导出需要保留的内容。",
                    "联网处理" to "使用模型、语音识别、远程聊天、搜索或其他网络服务时，相关消息及所选附件会发送至你配置的服务。其处理方式由相应服务提供者决定。",
                    "系统权限" to
                        "相册、相机和麦克风用于你主动选择的头像、附件和录音。无障碍、Shell 或 Root 仅用于已启用并授权的设备操作能力。可以在系统设置中撤销权限。",
                    "更新与外部链接" to
                        "检查更新会访问 GitHub Release 接口；开发者头像来自 GitHub。点击外部链接后由浏览器打开，对方可以接收到正常网络请求信息。",
                    "数据管理" to "可在设置中的数据备份、存储管理及隐私与数据控制页面管理本机内容；远程服务上的内容需要在对应服务中管理。",
                )
            "aboutTerms" ->
                listOf(
                    "使用说明" to "DSHA 是可自行配置模型及工具的 Android 应用。使用外部服务时，需要遵守相应服务条款并承担其实际费用。",
                    "操作确认" to "请按需授予系统权限并核对模型建议。文件修改、设备操作和远程连接可能影响你的数据，请保留必要备份。",
                    "开源许可" to
                        "项目与所包含组件按各自许可提供。复制、修改或分发时请保留对应许可及要求提供的源码；具体条款以项目 LICENSE、NOTICE 和组件许可原文为准。",
                )
            else -> listOf("支持项目" to "可以在 GitHub 为项目点 Star、提交问题和改进建议，或通过 Pull Request 贡献代码与文档。")
        }
    sections.forEach { (title, body) ->
        SettingsSection(title)
        DshaCard { Text(body, style = PrismTypography.body) }
    }
    if (page == "aboutSupport")
        DshaButton({ uri.openUri(DshaRepository) }) { DshaButtonLabel("前往 GitHub") }
}

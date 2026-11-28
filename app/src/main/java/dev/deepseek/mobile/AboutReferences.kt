package dev.deepseek.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private data class AboutReference(
    val name: String,
    val description: String,
    val descriptionEn: String,
    val url: String,
)

// Sources recorded in the packaged attribution files, dependency manifests and integration locks.
// The complete original notices remain bundled with the application.
private val artworkReferences =
    listOf(
        AboutReference(
            "DeepSeek Balance Whale Widget · MeteorNOX",
            "鲸鲸原图、应用图标的原始素材与音效",
            "Original whale artwork, app icon source and sounds",
            "https://github.com/MeteorNOX/DeepSeek-Balance-Whale-Widget",
        ),
        AboutReference(
            "dsh-pet · PC2005-cloud",
            "陪伴动画与鲸鲸表情素材",
            "Companion animations and whale stickers",
            "https://github.com/PC2005-cloud/dsh-pet",
        ),
        AboutReference(
            "codex-deepseek-pet · YunYueSama",
            "角色素材与设定参考",
            "Character artwork and design references",
            "https://github.com/YunYueSama/codex-deepseek-pet",
        ),
        AboutReference(
            "DeepSeek Harness",
            "Agent 运行状态的小鲸鱼素材",
            "Whale artwork for the Agent running state",
            "https://github.com/deepseek-ai/deepseek-harness/tree/master/packages/client/ui-chat/src/client/assets",
        ),
        AboutReference(
            "Lobe Icons",
            "模型与服务提供商图标",
            "Model and provider icons",
            "https://github.com/lobehub/lobe-icons",
        ),
    )

private val codeReferences =
    listOf(
        AboutReference(
            "DeepSeek Harness",
            "Agent 运行时",
            "Agent runtime",
            "https://github.com/deepseek-ai/deepseek-harness",
        ),
        AboutReference(
            "FlClash / prism_ui",
            "代理客户端与液态玻璃组件",
            "Proxy client and liquid glass components",
            "https://github.com/chen08209/FlClash",
        ),
        AboutReference(
            "mihomo",
            "网络代理内核",
            "Network proxy core",
            "https://github.com/MetaCubeX/mihomo",
        ),
        AboutReference(
            "HyperCeiler",
            "设置页流体背景",
            "Fluid settings background",
            "https://github.com/ReChronoRain/HyperCeiler",
        ),
        AboutReference(
            "LiquidGlass · Abdullajon1881",
            "玻璃曲面与光学分层参考",
            "Glass surface and optical layer references",
            "https://github.com/Abdullajon1881/LiquidGlass",
        ),
        AboutReference(
            "AndroidX / Jetpack Compose",
            "原生界面与 Android 组件",
            "Native UI and Android components",
            "https://github.com/androidx/androidx",
        ),
        AboutReference(
            "Kotlin / kotlinx.coroutines",
            "协程与异步任务",
            "Coroutines and asynchronous tasks",
            "https://github.com/Kotlin/kotlinx.coroutines",
        ),
        AboutReference("Coil", "图片加载", "Image loading", "https://github.com/coil-kt/coil"),
        AboutReference(
            "CommonMark Java",
            "Markdown 解析",
            "Markdown parsing",
            "https://github.com/commonmark/commonmark-java",
        ),
        AboutReference(
            "KaTeX",
            "数学公式排版",
            "Mathematical typesetting",
            "https://github.com/KaTeX/KaTeX",
        ),
        AboutReference(
            "xterm.js",
            "终端显示与适配组件",
            "Terminal rendering and addons",
            "https://github.com/xtermjs/xterm.js",
        ),
        AboutReference(
            "v86",
            "本地 Linux 虚拟机",
            "Local Linux virtual machine",
            "https://github.com/copy/v86",
        ),
        AboutReference(
            "Alpine Linux",
            "沙箱基础发行版",
            "Sandbox base distribution",
            "https://alpinelinux.org",
        ),
        AboutReference("musl", "Linux C 标准库", "Linux C standard library", "https://musl.libc.org"),
        AboutReference(
            "Shizuku API",
            "Shell 授权与进程连接",
            "Shell authorization and service connection",
            "https://github.com/RikkaApps/Shizuku-API",
        ),
        AboutReference(
            "libsu",
            "ROOT 服务连接",
            "ROOT service connection",
            "https://github.com/topjohnwu/libsu",
        ),
        AboutReference(
            "core-js",
            "JavaScript 兼容支持",
            "JavaScript compatibility",
            "https://github.com/zloirock/core-js",
        ),
        AboutReference("Zod", "数据结构校验", "Data validation", "https://github.com/colinhacks/zod"),
        AboutReference(
            "unicode-segmenter",
            "Unicode 字素分段",
            "Unicode grapheme segmentation",
            "https://github.com/cometkim/unicode-segmenter",
        ),
    )

@Composable
internal fun AboutReferencesPage(topInset: Dp) {
    LazyColumn(
        Modifier.fillMaxSize().testTag("about-references"),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                top = topInset + 12.dp,
                end = 16.dp,
                bottom = pageBottomInset + 28.dp,
            ),
    ) {
        item("artwork-heading") { ReferenceHeading(settingText("素材与视觉", "Artwork and visuals")) }
        items(artworkReferences, key = { "artwork-${it.url}" }) { ReferenceRow(it) }
        item("code-heading") { ReferenceHeading(settingText("代码与组件", "Code and libraries")) }
        items(codeReferences, key = { "code-${it.url}" }) { ReferenceRow(it) }
    }
}

@Composable
private fun ReferenceHeading(title: String) {
    Text(
        title,
        Modifier.padding(top = 16.dp, bottom = 6.dp).semantics { heading() },
        style = PrismTypography.headline,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ReferenceRow(source: AboutReference) {
    val uri = LocalUriHandler.current
    Column {
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button) {
                    runCatching { uri.openUri(source.url) }
                        .onFailure { AssistantState.error = it.localizedMessage.orEmpty() }
                }
                .padding(vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(source.name, style = PrismTypography.body)
                Text(
                    settingText(source.description, source.descriptionEn),
                    style = PrismTypography.footnote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    source.url.removePrefix("https://"),
                    style = PrismTypography.footnote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                AppIcons.ArrowOut,
                null,
                Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(color = WhaleLine)
    }
}

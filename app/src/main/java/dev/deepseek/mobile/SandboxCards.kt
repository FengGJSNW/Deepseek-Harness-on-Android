package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class SandboxPageTab(
    val title: String,
    val eyebrow: String,
    val description: String,
) {
    Images("配置", "基础环境 · Images", "管理用于创建 Sandbox 的基础镜像。导入一次，即可重复创建运行环境。"),
    Sandboxes("沙箱", "运行环境 · Sandbox", "管理已创建的运行环境。基础镜像在「配置」中管理，创建时选择初始化方式。"),
    Disks("磁盘", "持久化存储 · Data Disk", "管理独立数据磁盘。按权限供 Sandbox 使用，删除运行环境后仍可保留。"),
}

@Composable
internal fun SandboxSectionHeading(title: String, count: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = PrismTypography.headline)
        Text(
            count,
            Modifier.background(settingsCardColor, ContinuousShape(20.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            style = PrismTypography.caption,
            color = WhaleMuted,
        )
    }
}

@Composable
internal fun SandboxIcon(icon: ImageVector) {
    Box(
        Modifier.size(44.dp).background(settingsInsetColor, ContinuousShape(14.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(23.dp), tint = WhaleMuted)
    }
}

@Composable
internal fun SandboxCreateCard(title: String, detail: String, tag: String, action: () -> Unit) {
    DshaCard(padding = PaddingValues(0.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .testTag(tag)
                .clickable(role = Role.Button, onClick = action)
                .padding(17.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(AppIcons.Add, null, Modifier.size(32.dp), tint = WhaleMuted)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = PrismTypography.headline)
                Text(detail, style = PrismTypography.footnote, color = WhaleMuted)
            }
            Icon(AppIcons.ChevronRight, null, Modifier.size(18.dp), tint = WhaleMuted)
        }
    }
}

@Composable
internal fun sandboxStatusColor(phase: String?): Color =
    when (phase) {
        "broken",
        "interrupted" -> MaterialTheme.colorScheme.error
        "ready",
        "running" -> Color(0xFF269B68)
        "initializing",
        "saving" -> Color(0xFFC28A2C)
        else -> WhaleMuted
    }

@Composable
internal fun SandboxInstanceCard(
    name: String,
    profile: String,
    status: String,
    phase: String?,
    modifier: Modifier = Modifier,
    action: (() -> Unit)? = null,
) {
    val statusColor = sandboxStatusColor(phase)
    DshaCard(modifier, padding = PaddingValues(0.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .then(
                    if (action == null) Modifier
                    else Modifier.clickable(role = Role.Button, onClick = action),
                )
                .padding(17.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            SandboxIcon(AppIcons.TerminalBox)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    buildAnnotatedString {
                        append(profile)
                        append(" · ")
                        withStyle(SpanStyle(color = statusColor)) { append("● ") }
                        append(status)
                    },
                    style = PrismTypography.footnote,
                    color = WhaleMuted,
                )
            }
            if (action != null)
                Icon(AppIcons.ChevronRight, null, Modifier.size(18.dp), tint = WhaleMuted)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun androidx.compose.foundation.lazy.LazyListScope.sandboxManagementHeader(
    tab: SandboxPageTab,
    select: (SandboxPageTab) -> Unit,
) {
    item("intro") {
        Column(
            Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(tab.eyebrow, style = PrismTypography.footnote, color = WhaleMuted)
            Text(tab.description, style = PrismTypography.footnote, color = WhaleMuted)
        }
    }
    stickyHeader("tabs") {
        Box(Modifier.background(settingsPageColor).padding(top = 8.dp, bottom = 14.dp)) {
            PrismSlidingSegments(
                SandboxPageTab.entries.map { it to it.title },
                tab,
                select,
                Modifier.fillMaxWidth(),
                optionTag = { "sandbox-tab-${it.name}" },
            )
        }
    }
}

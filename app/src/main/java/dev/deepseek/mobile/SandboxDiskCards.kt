package dev.deepseek.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.deepseek.mobile.runtime.SandboxDisk

@Composable
internal fun SandboxDiskCard(
    disk: SandboxDisk,
    used: Long?,
    loading: Boolean,
    grantSummary: String,
    expanded: Boolean,
    busy: Boolean,
    toggle: () -> Unit,
    permissions: () -> Unit,
    delete: () -> Unit,
) {
    val angle by animateFloatAsState(if (expanded) 180f else 0f, label = "disk-disclosure")
    DshaCard(padding = PaddingValues(0.dp), spacing = 0.dp) {
        Column(
            Modifier.fillMaxWidth()
                .testTag("sandbox-disk-${disk.id}")
                .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
                .clickable(role = Role.Button, onClick = toggle)
                .padding(17.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SandboxIcon(AppIcons.FolderOpen)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(disk.name, style = PrismTypography.headline)
                    Text(
                        "ID · ${disk.id.take(8)}",
                        color = WhaleMuted,
                        style = PrismTypography.caption,
                    )
                }
                Text(
                    diskCapacityLabel((disk.capacity / 1048576).toInt()),
                    color = WhaleMuted,
                    style = PrismTypography.footnote,
                )
            }
            if (used != null)
                LinearProgressIndicator(
                    progress = {
                        (used.toDouble() / disk.capacity.coerceAtLeast(1))
                            .toFloat()
                            .coerceIn(0f, 1f)
                    },
                    modifier = Modifier.fillMaxWidth().height(5.dp),
                    color = WhaleBlue,
                    trackColor = settingsInsetColor,
                    drawStopIndicator = {},
                )
            else
                Box(
                    Modifier.fillMaxWidth()
                        .height(5.dp)
                        .background(settingsInsetColor, ContinuousShape(4.dp)),
                )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        when {
                            loading -> "读取占用…"
                            used == null -> "占用暂不可用"
                            else -> "已用 ${sandboxDiskUsedLabel(used)} · 最近保存"
                        },
                        color = WhaleMuted,
                        style = PrismTypography.caption,
                    )
                    Text(grantSummary, color = WhaleMuted, style = PrismTypography.caption)
                }
                Icon(
                    AppIcons.ExpandMore,
                    null,
                    Modifier.size(19.dp).rotate(angle),
                    tint = WhaleMuted,
                )
            }
        }
        AnimatedVisibility(
            expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                Modifier.padding(start = 17.dp, end = 17.dp, bottom = 17.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HorizontalDivider(color = settingsInsetColor)
                SelectionContainer {
                    Text(
                        "挂载路径 · /disks/${disk.id}",
                        color = WhaleMuted,
                        style = PrismTypography.caption,
                    )
                }
                Text(
                    "占用按最近一次保存统计。删除 Sandbox 不会删除这块磁盘。",
                    color = WhaleMuted,
                    style = PrismTypography.caption,
                )
                DshaActionRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DshaTonalButton(
                        permissions,
                        Modifier.testTag("sandbox-disk-permissions-${disk.id}"),
                        enabled = !busy,
                    ) {
                        DshaButtonLabel("挂载权限")
                    }
                    DshaButton(
                        delete,
                        enabled = !busy,
                        style = DshaButtonStyle.Danger,
                    ) {
                        DshaButtonLabel("删除磁盘")
                    }
                }
            }
        }
    }
}

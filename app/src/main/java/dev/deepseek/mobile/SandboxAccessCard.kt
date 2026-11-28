package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun SandboxAccessCard(
    name: String,
    profile: String,
    phase: String?,
    allowed: Boolean,
    allow: (Boolean) -> Unit,
    terminal: () -> Unit,
    disks: () -> Unit,
) {
    DshaCard(padding = PaddingValues(17.dp), spacing = 16.dp) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SandboxIcon(AppIcons.TerminalBox)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    name,
                    style = PrismTypography.headline,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    profile,
                    style = PrismTypography.footnote,
                    color = WhaleMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DshaSwitch(allowed, allow, Modifier.semantics { contentDescription = "$name 访问权限" })
        }
        Text(
            sandboxPhase(phase),
            style = PrismTypography.footnote,
            color = sandboxStatusColor(phase),
        )
        DshaActionRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DshaTonalButton(terminal, Modifier.testTag("sandbox-open-terminal")) {
                Icon(AppIcons.Terminal, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                DshaButtonLabel("终端")
            }
            DshaTonalButton(disks, Modifier.testTag("sandbox-open-disks")) {
                Icon(AppIcons.FolderOpen, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                DshaButtonLabel("磁盘")
            }
        }
    }
}

package dev.deepseek.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Work library destinations; opening one preserves drawer navigation. */
@Composable
internal fun DrawerLibraryLinks() {
    val navigate = LocalSettingsNavigation.current
    Column {
        listOf(
                Triple("toolbox", AppIcons.Toolbox, settingText("工具箱", "Toolbox")),
                Triple("files", AppIcons.FolderOpen, settingText("资料空间", "Library")),
            )
            .forEach { (route, icon, label) ->
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(ContinuousShape(10.dp))
                        .clickable(role = Role.Button) { navigate(route) }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("drawer-$route"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, null, Modifier.size(20.dp), tint = WhaleMuted)
                    Text(
                        label,
                        Modifier.padding(start = 8.dp),
                        style = PrismTypography.body,
                        color = WhaleInk,
                    )
                }
            }
    }
}

package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Work's footer metrics, shared by both drawers. Insets are owned by the caller. */
@Composable
internal fun DrawerBottomActions(
    label: String,
    primaryTag: String,
    onPrimary: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 24.dp,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = horizontalPadding, end = horizontalPadding, top = 8.dp, bottom = 20.dp)
            .testTag("drawer-bottom-actions"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DshaButton(onPrimary, Modifier.heightIn(min = 48.dp).testTag(primaryTag)) {
            Icon(AppIcons.Edit, null, Modifier.size(20.dp))
            DshaButtonLabel(label, Modifier.padding(start = 8.dp), style = PrismTypography.callout)
        }
        SettingsGear(onSettings, WhaleInk)
    }
}

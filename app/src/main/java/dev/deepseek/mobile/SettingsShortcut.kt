package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsGear(onSettings: () -> Unit, tint: Color) {
    var expanded by remember { mutableStateOf(false) }
    val navigate = LocalSettingsNavigation.current
    LiquidMenuAnchor(
        expanded,
        { expanded = false },
        bare = false,
        tag = "settings-quick-menu",
        anchor = {
            DshaIconButton(
                "设置",
                onSettings,
                size = 52.dp,
                glass = true,
                onHold = if (SettingsPreferences.quick) ({ expanded = true }) else null,
            ) {
                Icon(AppIcons.Settings, null, Modifier.size(22.dp), tint = tint)
            }
        },
    ) {
        val afterReturn = LocalAfterMenuReturn.current
        listOf("模型管理" to "models", "卡片效果" to "glass", "通知管理" to "notifications").forEach {
            (label, route) ->
            GlassMenuRow(AppIcons.Settings, label) { afterReturn { navigate(route) } }
        }
    }
}

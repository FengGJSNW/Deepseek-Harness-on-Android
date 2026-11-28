package dev.deepseek.mobile

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun ToolboxSettings(go: (String) -> Unit) {
    val navigate = LocalSettingsNavigation.current
    val context = LocalContext.current
    SettingsGroup {
        SettingsLink(AppIcons.Globe, "Clash") { navigate("flclash") }
        SettingsLink(AppIcons.TerminalBox, settingText("沙箱", "Sandbox")) { go("sandbox") }
        SettingsLink(AppIcons.PersonalData, settingText("用量信息", "Usage")) { go("personal") }
        DshaInteractiveRow(
            AppIcons.RemoteRelay,
            settingText("远程", "Remote"),
            settingText("开发中", "Coming soon"),
            tint = WhaleMuted,
            strikeTitle = true,
        ) {
            Toast.makeText(context, settingText("开发中，敬请期待", "Coming soon"), Toast.LENGTH_SHORT)
                .show()
        }
    }
}

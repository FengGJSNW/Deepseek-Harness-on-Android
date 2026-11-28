package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun ChatPokeSettings() {
    val context = LocalContext.current
    val store = remember(context) { ChatProfiles(context) }
    var revision by remember { mutableIntStateOf(0) }
    val profile = remember(revision) { store.active() }
    fun change(key: String, value: Any) {
        store.update(profile, "extensions.poke.$key", value)
        revision++
    }
    var probability by
        remember(profile.getString("id")) {
            mutableFloatStateOf(store.text(profile, "extensions.poke.probability").toFloat())
        }
    var cooldown by
        remember(profile.getString("id")) {
            mutableFloatStateOf(store.text(profile, "extensions.poke.cooldown").toFloat())
        }
    SettingsSection("戳一戳")
    SettingsGroup {
        SettingsChoice(AppIcons.Description, "配置文件", profile.getString("name")) { close ->
            store.all().forEach { row ->
                GlassMenuRow(
                    AppIcons.Description,
                    row.getString("name"),
                    selected = row.getString("id") == profile.getString("id"),
                ) {
                    store.select(row.getString("id"))
                    revision++
                    close()
                }
            }
        }
        ToggleSetting(
            "允许机器人反戳",
            "远程机器人的回复时机由服务器控制。",
            store.enabled(profile, "extensions.poke.enabled"),
        ) {
            change("enabled", it)
        }
    }
    DshaCard {
        Text(
            "本机反戳概率 · ${probability.toInt()}%",
            style = PrismTypography.body,
        )
        CleanSlider(
            probability,
            { probability = it },
            onValueChangeFinished = { change("probability", probability.toInt()) },
            valueRange = 0f..100f,
        )
        Text(
            "冷却 · ${cooldown.toInt()} 秒",
            style = PrismTypography.body,
        )
        CleanSlider(
            cooldown,
            { cooldown = it },
            onValueChangeFinished = { change("cooldown", cooldown.toInt()) },
            valueRange = 1f..300f,
        )
    }
}

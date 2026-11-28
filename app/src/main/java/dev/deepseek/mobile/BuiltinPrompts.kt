package dev.deepseek.mobile

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal object BuiltinPrompts {
    private fun prefs(c: Context) = c.getSharedPreferences("builtin-prompts", Context.MODE_PRIVATE)

    fun catalog(c: Context) =
        c.assets.open("prompt-catalog.json").bufferedReader().use { JSONObject(it.readText()) }

    fun overrides(c: Context) = JSONObject(prefs(c).all)

    fun text(c: Context, id: String): String =
        prefs(c).getString(id, null) ?: catalog(c).getJSONObject(id).getString("text")

    fun save(c: Context, id: String, value: String?) {
        prefs(c).edit().apply { if (value == null) remove(id) else putString(id, value) }.apply()
    }
}

@Composable
internal fun PromptSettings(tools: Boolean = false, openTools: () -> Unit = {}) {
    val context = LocalContext.current
    val catalog = remember(context) { BuiltinPrompts.catalog(context) }
    var editing by remember { mutableStateOf<String?>(null) }
    var overrides by remember { mutableStateOf(BuiltinPrompts.overrides(context)) }
    var reviewer by remember { mutableStateOf(false) }
    if (reviewer)
        TerminalSettingsSheet(AssistantState.current, initialTab = "toml") { reviewer = false }
    if (!tools)
        SettingsGroup {
            SettingsLink(AppIcons.TerminalBox, "工具说明", "", openTools)
            SettingsLink(AppIcons.Shield, "独立审查提示词", "终端档位 · 审查 TOML") { reviewer = true }
        }
    SettingsGroup {
        for (id in catalog.keys().asSequence().filter { it.startsWith("tool.") == tools }) {
            val label = catalog.getJSONObject(id).getString("label")
            SettingsLink(AppIcons.Edit, label, if (overrides.has(id)) "自定义" else "默认") {
                editing = id
            }
        }
    }
    editing?.let { id ->
        val entry = catalog.getJSONObject(id)
        val default = entry.getString("text")
        var draft by remember(id) { mutableStateOf(overrides.optString(id, default)) }
        WhaleSheet(entry.getString("label"), close = { editing = null }) {
            BasicTextField(
                draft,
                { draft = it },
                modifier =
                    Modifier.fillMaxWidth()
                        .heightIn(min = 100.dp, max = 320.dp)
                        .background(DshaSurface.inset, ContinuousShape(14.dp))
                        .padding(14.dp),
                textStyle = PrismTypography.callout.copy(color = WhaleInk),
            )
            DshaActionRow(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                DshaTonalButton(onClick = { draft = default }) { DshaButtonLabel("恢复默认") }
                DshaButton(
                    onClick = {
                        BuiltinPrompts.save(context, id, draft.takeUnless { it == default })
                        overrides = BuiltinPrompts.overrides(context)
                        editing = null
                    },
                ) {
                    DshaButtonLabel("保存")
                }
            }
        }
    }
}

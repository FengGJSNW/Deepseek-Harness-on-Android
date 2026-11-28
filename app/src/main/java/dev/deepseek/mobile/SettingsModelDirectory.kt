package dev.deepseek.mobile

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable

@Composable
internal fun SettingsModelDirectory(go: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val models = AssistantState.policy.models
    AgentModelSettings { go("connection") }
    SettingsSection("模型目录")
    ModelSearch(query) { query = it }
    SettingsGroup {
        val available = models.filter { it.matches(query) }
        if (available.isEmpty()) Text(if (models.isEmpty()) "添加 API 连接后会显示可用的模型" else "没有匹配的模型")
        available.forEach { m ->
            ModelListRow(AppIcons.Agents, m.model.title, m.tags(), modelTitle = true) {
                go("model/" + m.ref)
            }
        }
        SettingsLink(AppIcons.Key, "管理 API 连接") { go("connection") }
    }
    SettingsGroup { SettingsLink(AppIcons.Edit, "内置提示词", "身份、工作模式与上下文") { go("prompts") } }
}

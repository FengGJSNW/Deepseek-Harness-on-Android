package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import org.json.JSONObject

internal fun roleModelLabel(role: JSONObject): String =
    when {
        role.optInt("external") == 1 -> "由远端 AstrBot 管理"
        !role.has("model_override") ->
            role.optString("template_model").substringAfter("::").ifEmpty { "默认模型" } + " · 跟随人格"
        else -> role.optString("model_override").substringAfter("::").ifEmpty { "服务默认模型" }
    }

@Composable
internal fun RoleModelSettings(
    c: RoleChatClient,
    role: JSONObject,
    close: () -> Unit,
    open: () -> Unit,
) {
    val id = role.getString("id")
    RoleProfilePage("聊天模型", close) {
        if (role.optInt("external") == 1) {
            var number by remember(id) { mutableStateOf("") }
            Text("服务器管理这个账号的模型。AstrBot 的 /provider 指令按会话生效，需要该服务器的管理员权限。")
            val privateRoom = c.state.items("rooms").firstOrNull { it.optString("peer") == id }
            fun command(value: String) {
                privateRoom?.let {
                    c.open(it.getString("id"))
                    c.panel = ""
                    open()
                    c.send(listOf(textPart(value)))
                }
            }
            SettingsLink(AppIcons.Chat, "查看远端模型列表", "在此角色私聊中发送 /provider") { command("/provider") }
            ChatField("远端模型序号", number, { number = it.filter(Char::isDigit).take(8) })
            DshaButton(
                { command("/provider " + number.toInt()) },
                enabled = number.toIntOrNull()?.let { it > 0 } == true,
            ) {
                DshaButtonLabel("切换远端模型")
            }
        } else {
            var models by remember(id) { mutableStateOf(emptyList<JSONObject>()) }
            var issue by remember(id) { mutableStateOf("") }
            var loaded by remember(id) { mutableStateOf(false) }
            LaunchedEffect(c.service, id, c.online) {
                if (c.online)
                    runCatching { c.get("models").items("items") }
                        .onSuccess {
                            models = it
                            loaded = true
                            issue = ""
                        }
                        .onFailure { issue = it.localizedMessage.orEmpty() }
            }
            val current = if (role.has("model_override")) role.getString("model_override") else null
            fun choose(ref: String?) {
                val data = chatJson("id" to id)
                if (ref != null) data.put("ref", ref)
                c.act("role-model", data) { close() }
            }
            SettingsGroup {
                SettingsLink(
                    AppIcons.Agents,
                    "跟随人格",
                    if (current == null) "已选"
                    else role.optString("template_model").substringAfter("::").ifBlank { "默认模型" },
                ) {
                    choose(null)
                }
                SettingsLink(AppIcons.Chat, "使用服务默认模型", if (current == "") "已选" else "") {
                    choose("")
                }
            }
            SettingsSection("此服务的聊天模型")
            if (models.isNotEmpty())
                SettingsGroup {
                    models.forEach { model ->
                        val ref = model.getString("ref")
                        SettingsLink(
                            AppIcons.Chat,
                            model.getString("label"),
                            if (ref == current) "已选" else ref.substringAfter("::"),
                        ) {
                            choose(ref)
                        }
                    }
                }
            else
                Text(
                    if (!c.online) "服务离线"
                    else if (issue.isNotEmpty()) issue
                    else if (loaded) "请先在设置 → 连接 → 模型管理中配置聊天模型" else "正在读取模型…",
                )
            if (c.status.isNotBlank()) Text(c.status)
        }
    }
}

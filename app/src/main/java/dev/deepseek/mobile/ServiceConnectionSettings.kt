package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun SearchProviderSettings() {
    val ctx = LocalContext.current
    val store = remember { ServiceConnections(ctx) }
    var rev by remember { mutableIntStateOf(0) }
    var edit by remember { mutableStateOf<String?>(null) }
    val rows = remember(rev) { store.all().filter { it.getString("kind") == SEARCH_TAG } }
    val selected = remember(rev) { store.selectedId() }
    var refs by remember { mutableStateOf(store.prefs.getBoolean("references", true)) }
    SettingsSection("网络搜索提供商")
    SettingsGroup {
        SettingsChoice(
            AppIcons.Globe,
            "搜索连接",
            rows.find { it.getString("id") == selected }?.getString("name")
                ?: if (selected.isEmpty()) "DeepSeek 默认" else "请选择搜索连接",
        ) { close ->
            GlassMenuRow(AppIcons.Key, "DeepSeek · 模型与连接", "复用已有密钥", selected.isEmpty()) {
                store.select("")
                rev++
                close()
            }
            rows.forEach { row ->
                GlassMenuRow(
                    AppIcons.Globe,
                    row.getString("name"),
                    row.getString("provider"),
                    row.getString("id") == selected,
                ) {
                    store.select(row.getString("id"))
                    rev++
                    close()
                }
            }
        }
        rows.forEach { row ->
            SettingsLink(AppIcons.Edit, row.getString("name"), row.getString("provider")) {
                edit = row.getString("id")
            }
        }
        SettingsLink(AppIcons.Add, "添加连接") { edit = "" }
        ToggleSetting("显示来源引用", "在搜索工具记录中显示来源", refs) {
            refs = it
            store.prefs.edit().putBoolean("references", it).apply()
        }
    }
    if (edit != null)
        ServiceConnectionEditor(SEARCH_TAG, rows.find { it.optString("id") == edit }) {
            rev++
            edit = null
        }
}

@Composable
internal fun ServiceConnectionEditor(
    kind: String,
    original: JSONObject?,
    inline: Boolean = false,
    close: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { ServiceConnections(ctx) }
    val search = kind == SEARCH_TAG
    val knowledge = rememberKnowledgeModelDraft(original?.optString("id").orEmpty())
    var provider by remember {
        mutableStateOf(original?.optString("provider") ?: if (search) "deepseek" else "OpenAI 兼容")
    }
    var name by remember { mutableStateOf(original?.optString("name").orEmpty()) }
    var address by remember {
        mutableStateOf(original?.optString("address") ?: searchEndpoints[provider].orEmpty())
    }
    var secret by remember { mutableStateOf("") }
    var reuse by remember { mutableStateOf(original?.optString("reuse").orEmpty()) }
    var error by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    val fields: @Composable ColumnScope.() -> Unit = {
        if (deleting && original != null)
            ChatAction("确认删除连接") {
                store.delete(original.getString("id"))
                close()
            }
        else {
            if (search)
                SettingsChoice(AppIcons.Globe, "提供商", provider) { dismiss ->
                    searchEndpoints.forEach { (id, url) ->
                        GlassMenuRow(AppIcons.Globe, id, "", id == provider) {
                            provider = id
                            address = url
                            secret = ""
                            reuse = ""
                            dismiss()
                        }
                    }
                }
            DshaInputField("连接名称", name, { name = it })
            DshaInputField(
                "接口地址",
                address,
                {
                    address = it
                    reuse = ""
                },
            )
            if (search && provider == "deepseek" && address == searchEndpoints[provider]) {
                val keys =
                    AssistantState.credentials.filter {
                        it.provider == ApiProvider.DEEPSEEK &&
                            it.address.trimEnd('/') in listOf("", ApiProvider.DEEPSEEK.baseUrl)
                    }
                SettingsChoice(
                    AppIcons.Key,
                    "密钥来源",
                    keys.find { it.id == reuse }?.name ?: "独立 API Key",
                ) { dismiss ->
                    GlassMenuRow(AppIcons.Key, "独立 API Key", "", reuse.isBlank()) {
                        reuse = ""
                        dismiss()
                    }
                    keys.forEach { k ->
                        GlassMenuRow(AppIcons.Key, k.name, k.masked, reuse == k.id) {
                            reuse = k.id
                            secret = ""
                            dismiss()
                        }
                    }
                }
            }
            if (reuse.isBlank())
                DshaInputField(
                    if (original == null) "API Key" else "新 API Key（留空沿用）",
                    secret,
                    { secret = it },
                    secret = true,
                )
            if (kind == KNOWLEDGE_TAG) KnowledgeModelFields(knowledge)
            if (error.isNotEmpty()) Text(error)
            ChatAction("保存") {
                runCatching {
                    val id =
                        store.save(
                            original?.optString("id").orEmpty(),
                            kind,
                            provider,
                            name,
                            address.trim().trimEnd('/'),
                            secret,
                            reuse,
                        )
                    if (kind == KNOWLEDGE_TAG) knowledge.save(id)
                    close()
                }
                    .onFailure { error = it.message.orEmpty() }
            }
            if (original != null) ChatAction("删除连接") { deleting = true }
        }
    }
    if (inline) {
        DshaCard(spacing = 10.dp, content = fields)
    } else {
        WhaleSheet(if (deleting) "删除连接？" else kind, close = close, content = fields)
    }
}

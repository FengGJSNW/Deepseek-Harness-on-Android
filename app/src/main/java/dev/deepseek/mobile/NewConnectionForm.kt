package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun NewConnectionForm(
    busy: Boolean,
    saveLlm: (JSONObject) -> Unit,
    savedService: () -> Unit,
    feedback: String = "",
) {
    val context = LocalContext.current
    val store = remember { ServiceConnections(context) }
    val knowledge = rememberKnowledgeModelDraft()
    var kind by remember { mutableStateOf(LLM_TAG) }
    var provider by remember { mutableStateOf(ApiProvider.DEEPSEEK.id) }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(ApiProvider.DEEPSEEK.baseUrl) }
    var secret by remember { mutableStateOf("") }
    var reuse by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val options =
        when (kind) {
            LLM_TAG -> ApiProvider.entries.map { Triple(it.id, it.title, it.baseUrl) }
            SEARCH_TAG -> searchEndpoints.map { Triple(it.key, it.key, it.value) }
            else -> listOf(Triple("OpenAI 兼容", "OpenAI 兼容", "https://api.openai.com/v1"))
        }
    fun chooseProvider(id: String, url: String) {
        provider = id
        address = url
        secret = ""
        reuse = ""
        error = ""
    }
    SettingsGroup {
        SettingsChoice(
            AppIcons.Key,
            "连接类型",
            when (kind) {
                LLM_TAG -> "对话模型"
                SEARCH_TAG -> "网络搜索"
                else -> "知识库"
            },
        ) { _ ->
            val afterReturn = LocalAfterMenuReturn.current
            listOf(LLM_TAG, SEARCH_TAG, KNOWLEDGE_TAG).forEach { value ->
                GlassMenuRow(AppIcons.Key, value, selected = kind == value) {
                    afterReturn {
                        kind = value
                        when (value) {
                            LLM_TAG ->
                                chooseProvider(
                                    ApiProvider.DEEPSEEK.id,
                                    ApiProvider.DEEPSEEK.baseUrl,
                                )
                            SEARCH_TAG ->
                                chooseProvider("deepseek", searchEndpoints.getValue("deepseek"))
                            else -> chooseProvider("OpenAI 兼容", "https://api.openai.com/v1")
                        }
                    }
                }
            }
        }
        SettingsChoice(
            AppIcons.Globe,
            "提供商",
            options.find { it.first == provider }?.second ?: provider,
        ) { _ ->
            val afterReturn = LocalAfterMenuReturn.current
            options.forEach { (id, label, url) ->
                GlassMenuRow(AppIcons.Globe, label, selected = id == provider) {
                    afterReturn { if (id != provider) chooseProvider(id, url) }
                }
            }
        }
    }
    DshaCard(padding = PaddingValues(16.dp), spacing = 12.dp) {
        DshaInputField("连接名称", name, { name = it }, enabled = !busy)
        DshaInputField(
            "接口地址",
            address,
            {
                address = it
                reuse = ""
            },
            enabled = !busy,
        )
        if (kind == SEARCH_TAG && provider == "deepseek" && address == searchEndpoints[provider]) {
            val keys =
                AssistantState.credentials.filter {
                    it.provider == ApiProvider.DEEPSEEK &&
                        it.address.trimEnd('/') in listOf("", ApiProvider.DEEPSEEK.baseUrl)
                }
            SettingsChoice(
                AppIcons.Key,
                "密钥来源",
                keys.find { it.id == reuse }?.name ?: "独立 API Key",
            ) { close ->
                GlassMenuRow(AppIcons.Key, "独立 API Key", selected = reuse.isBlank()) {
                    reuse = ""
                    close()
                }
                keys.forEach { key ->
                    GlassMenuRow(AppIcons.Key, key.name, key.masked, key.id == reuse) {
                        reuse = key.id
                        secret = ""
                        close()
                    }
                }
            }
        }
        if (reuse.isBlank())
            DshaInputField("API Key", secret, { secret = it }, enabled = !busy, secret = true)
    }
    if (kind == KNOWLEDGE_TAG)
        DshaCard(padding = PaddingValues(16.dp), spacing = 12.dp) {
            KnowledgeModelFields(knowledge, enabled = !busy)
        }
    if (error.isNotBlank() || feedback.isNotBlank())
        Text(error.ifBlank { feedback }, style = PrismTypography.footnote)
    DshaButton(
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy && name.isNotBlank() && (secret.isNotBlank() || reuse.isNotBlank()),
        onClick = {
            if (kind == LLM_TAG)
                saveLlm(
                    chatJson(
                        "name" to name,
                        "key" to secret,
                        "provider" to provider,
                        "address" to address,
                    ),
                )
            else
                runCatching {
                    val id =
                        store.save(
                            "",
                            kind,
                            provider,
                            name,
                            address.trim().trimEnd('/'),
                            secret,
                            reuse,
                        )
                    if (kind == KNOWLEDGE_TAG) knowledge.save(id)
                }
                    .onSuccess { savedService() }
                    .onFailure { error = it.message.orEmpty() }
        },
    ) {
        DshaButtonLabel("保存")
    }
}

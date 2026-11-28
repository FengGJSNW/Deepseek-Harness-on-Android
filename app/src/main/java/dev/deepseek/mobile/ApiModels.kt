package dev.deepseek.mobile

import org.json.JSONArray
import org.json.JSONObject

enum class ApiCapability(val id: String, val title: String, val description: String) {
    CHAT("chat", "模型调用", "在模型选择中使用，也可被其他模型调用"),
    IMAGE("image", "图片生成", "允许当前模型调用此密钥生成图片"),
    SPEECH("speech", "声音生成", "允许当前模型调用此密钥将文字转为语音"),
}

internal enum class CompletionProtocol(val path: String) {
    CHAT("/chat/completions"),
    MESSAGES("/messages"),
    RESPONSES("/responses"),
}

enum class ApiProvider(
    val id: String,
    val title: String,
    val baseUrl: String,
    val capabilities: Set<ApiCapability> = setOf(ApiCapability.CHAT),
) {
    DEEPSEEK(
        "deepseek",
        "DeepSeek",
        "https://api.deepseek.com",
        setOf(ApiCapability.CHAT, ApiCapability.SPEECH),
    ),
    OPENAI(
        "openai",
        "ChatGPT · OpenAI",
        "https://api.openai.com/v1",
        ApiCapability.entries.toSet(),
    ),
    CLAUDE("claude", "Claude · Anthropic", "https://api.anthropic.com/v1"),
    KIMI("kimi", "Kimi · Moonshot AI", "https://api.moonshot.cn/v1"),
    GROK("grok", "Grok · xAI", "https://api.x.ai/v1", ApiCapability.entries.toSet()),
    QWEN("qwen", "千问 · 阿里云百炼", "https://dashscope-us.aliyuncs.com/compatible-mode/v1"),
    ARK("ark", "豆包 · 火山方舟", "https://ark.cn-beijing.volces.com/api/v3"),
    GEMINI("gemini", "Gemini · Google", "https://generativelanguage.googleapis.com/v1beta/openai"),
    GLM("glm", "GLM · 智谱", "https://open.bigmodel.cn/api/paas/v4"),
    MINIMAX("minimax", "MiniMax", "https://api.minimaxi.com/v1"),
    MISTRAL("mistral", "Mistral", "https://api.mistral.ai/v1"),
    OPENROUTER("openrouter", "OpenRouter", "https://openrouter.ai/api/v1"),
    SILICONFLOW("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1");

    fun baseUrl(international: Boolean) =
        if (this == KIMI && international) "https://api.moonshot.ai/v1" else baseUrl

    companion object {
        fun find(id: String) = entries.firstOrNull { it.id == id }
    }
}

internal enum class ApiSpeed(val id: String, val title: String) {
    STANDARD("default", "Standard"),
    FAST("fast", "Fast 1.5x"),
    ULTRAFAST("ultrafast", "Ultra Fast 6x");

    companion object {
        // Restore the preference before the connection inventory is available. The selected
        // model still validates it at display and request time through ApiModel.speed().
        fun saved(value: String): ApiSpeed = entries.firstOrNull { it.id == value } ?: STANDARD
    }
}

internal data class EffortStop(val value: String, val title: String, val detail: String)

private val reasoningStops =
    listOf(
            EffortStop("auto", "Auto", "由模型决定思考强度"),
            EffortStop("off", "Off", "关闭思考"),
            EffortStop("minimal", "Minimal", "最低思考强度"),
            EffortStop("low", "Low", "轻量思考"),
            EffortStop("medium", "Medium", "中等思考强度"),
            EffortStop("high", "High", "深入思考"),
            EffortStop("xhigh", "XHigh", "超高思考强度"),
            EffortStop("max", "Max", "最高思考强度"),
        )
        .associateBy { it.value }

internal const val MAX_VISIBLE_MODELS = 6

internal data class ApiModel(
    val id: String,
    val title: String,
    val provider: ApiProvider,
    val effort: List<String>,
    val context: Int = 1_000_000,
    val vision: Boolean = true,
    val protocol: CompletionProtocol = CompletionProtocol.CHAT,
    val speeds: List<ApiSpeed> = listOf(ApiSpeed.STANDARD),
    val shortTitle: String = title,
    val maxOutput: Int? = null,
    val inputOnlyWindow: Boolean = false,
    val chatMaxCompletionTokens: Boolean = false,
) {
    fun stops(child: Boolean): List<EffortStop> {
        val available = effort.map(reasoningStops::getValue)
        return if (child) available
        else
            available +
                EffortStop(
                    "ultra",
                    "Ultra",
                    "主智能体 ${available.last().title} · 可启动子智能体",
                )
    }

    fun normalizeEffort(value: String, child: Boolean = false): String =
        when {
            value == "ultra" -> if (child) effort.last() else "ultra"
            value in effort -> value
            provider == ApiProvider.DEEPSEEK && value == "medium" && "high" in effort -> "high"
            "low" in effort -> "low"
            else -> effort.first()
        }

    fun wireEffort(value: String, auxiliary: Boolean = false): String =
        if (auxiliary) effort.first() else normalizeEffort(value, child = true)

    fun speed(value: String) = speeds.firstOrNull { it.id == value } ?: ApiSpeed.STANDARD

    fun json() = JSONObject().put("vision", vision).apply {
        if (context > 0) put("context", context)
        maxOutput?.let { put("maxOutput", it) }
    }
}

internal object ApiModels {
    const val FLASH = "deepseek-flash"
    const val PRO = "deepseek-v4-pro"
    private val lowHighMax = listOf("low", "high", "max")
    private val gpt6 = listOf("low", "medium", "high", "xhigh", "max")
    private val gpt5 = listOf("off", "low", "medium", "high", "xhigh")
    private val claude = listOf("low", "medium", "high", "max")
    private val speeds = ApiSpeed.entries.toList()

    val all =
        listOf(
            ApiModel(
                FLASH,
                "DeepSeek Flash",
                ApiProvider.DEEPSEEK,
                lowHighMax,
                shortTitle = "Flash",
            ),
            ApiModel(
                PRO,
                "DeepSeek Pro",
                ApiProvider.DEEPSEEK,
                lowHighMax,
                vision = false,
                shortTitle = "Pro",
            ),
            ApiModel(
                "gpt-6.2-sol",
                "GPT-6.2 Sol",
                ApiProvider.OPENAI,
                gpt6,
                1_050_000,
                protocol = CompletionProtocol.RESPONSES,
                speeds = speeds,
            ),
            ApiModel(
                "gpt-6.2-astra",
                "GPT-6.2 Astra",
                ApiProvider.OPENAI,
                gpt6,
                1_050_000,
                protocol = CompletionProtocol.RESPONSES,
                speeds = speeds,
            ),
            ApiModel(
                "gpt-5.4-mini",
                "GPT-5.4 mini",
                ApiProvider.OPENAI,
                gpt5,
                400_000,
                protocol = CompletionProtocol.RESPONSES,
                speeds = listOf(ApiSpeed.STANDARD, ApiSpeed.FAST),
            ),
            ApiModel(
                "claude-sonnet-4-6",
                "Claude Sonnet 4.6",
                ApiProvider.CLAUDE,
                claude,
                protocol = CompletionProtocol.MESSAGES,
            ),
            ApiModel(
                "claude-opus-4-8",
                "Claude Opus 4.8",
                ApiProvider.CLAUDE,
                listOf("low", "medium", "high", "xhigh", "max"),
                protocol = CompletionProtocol.MESSAGES,
            ),
            ApiModel(
                "claude-haiku-4-5-20251001",
                "Claude Haiku 4.5",
                ApiProvider.CLAUDE,
                listOf("off", "low", "high"),
                200_000,
                protocol = CompletionProtocol.MESSAGES,
            ),
            ApiModel("kimi-k3", "Kimi K3", ApiProvider.KIMI, lowHighMax),
            ApiModel("kimi-k3.1-pro", "Kimi K3.1 Pro", ApiProvider.KIMI, lowHighMax),
            ApiModel(
                "grok-4.3",
                "Grok 4.3",
                ApiProvider.GROK,
                listOf("off", "low", "medium", "high"),
                protocol = CompletionProtocol.RESPONSES,
            ),
            ApiModel(
                "grok-4.7",
                "Grok 4.7",
                ApiProvider.GROK,
                listOf("low", "medium", "high", "xhigh"),
                500_000,
                protocol = CompletionProtocol.RESPONSES,
            ),
        )

    private val byId = all.associateBy { it.id }

    fun find(id: String): ApiModel? = byId[id]

    fun get(id: String): ApiModel = requireNotNull(find(id)) { "此模型不在可用列表中" }

    fun available(credentials: List<CredentialInfo>): List<ApiModel> {
        val enabled =
            credentials.filter { ApiCapability.CHAT in it.capabilities }.map { it.provider }.toSet()
        return all.filter { it.provider in enabled }
    }
}

internal fun credentialFor(
    credentials: List<CredentialInfo>,
    provider: ApiProvider,
    capability: ApiCapability,
): CredentialInfo? {
    val eligible = credentials.filter { it.provider == provider && capability in it.capabilities }
    return eligible.firstOrNull()
}

internal fun capabilitiesJson(capabilities: Set<ApiCapability>) =
    JSONArray(capabilities.map { it.id })

internal fun credentialCapabilities(value: JSONArray?, provider: ApiProvider): Set<ApiCapability> =
    if (value == null) setOf(ApiCapability.CHAT)
    else
        provider.capabilities.filterTo(mutableSetOf()) { capability ->
            (0 until value.length()).any { value.optString(it) == capability.id }
        }

package dev.deepseek.mobile

import android.content.Context
import java.net.URI

/**
 * No plaintext key is held in presentation state; credentials are resolved only for supported
 * calls.
 */
internal class QuotaConnection(
    val id: String,
    val name: String,
    val provider: String,
    val kind: String,
    val portal: RechargeProvider?,
    val spec: ProviderQuotaSpec?,
    val unavailable: String,
    val readSecret: () -> String,
)

internal fun quotaConnections(context: Context): List<QuotaConnection> {
    val keys = KeyStore(context)
    val services = ServiceConnections(context)
    fun row(
        id: String,
        name: String,
        provider: String,
        kind: String,
        address: String,
        international: Boolean = false,
        readSecret: () -> String,
    ): QuotaConnection {
        val spec = ProviderQuota.spec(provider, address, international)
        val portal =
            rechargeProviders
                .firstOrNull { it.id == provider }
                ?.let {
                    if (spec?.id == "kimi-global") it.copy(url = "https://platform.kimi.ai/")
                    else it
                }
        val unsupported =
            when (provider) {
                "deepseek",
                "kimi",
                "openrouter",
                "tavily",
                "firecrawl" -> "此连接不是已支持的官方接口地址，请在提供商官网查看"
                "siliconflow" -> "原余额查询接口已停用，请在官网查看"
                "exa",
                "brave",
                "baidu_ai_search",
                "qwen",
                "ark",
                "mistral" -> "额度管理接口需要额外账户权限，当前连接密钥不用于查询"
                else -> "暂未接入此提供商的普通 API Key 额度查询，请在官网查看"
            }
        return QuotaConnection(id, name, provider, kind, portal, spec, unsupported, readSecret)
    }
    val modelRows =
        keys.list().map { saved ->
            row(
                "model:${saved.id}",
                saved.name,
                saved.provider.id,
                "模型连接",
                saved.address.ifBlank { saved.provider.baseUrl(saved.international) },
                saved.international,
            ) {
                val latest = keys.forConnectionTest(saved.id)
                check(
                    latest.info.provider == saved.provider &&
                        latest.info.address == saved.address &&
                        latest.info.international == saved.international,
                ) {
                    "连接已变化，请刷新"
                }
                latest.secret
            }
        }
    val serviceRows =
        services.all().map { saved ->
            val address = saved.getString("address")
            val kind = saved.getString("kind")
            val provider =
                if (kind == KNOWLEDGE_TAG) quotaProviderForHost(address) ?: "custom"
                else saved.getString("provider")
            row(
                "service:${saved.getString("id")}",
                saved.getString("name"),
                provider,
                if (kind == KNOWLEDGE_TAG) "知识库连接" else "网络搜索连接",
                address,
            ) {
                val latest =
                    services.all().firstOrNull { it.optString("id") == saved.getString("id") }
                        ?: error("连接已移除")
                for (field in listOf("provider", "address", "reuse", "kind")) {
                    check(latest.optString(field) == saved.optString(field)) { "连接已变化，请刷新" }
                }
                services.secret(latest)
            }
        }
    return modelRows + serviceRows
}

/** Identify only an official host; the query adapter separately validates origin and API path. */
internal fun quotaProviderForHost(address: String): String? {
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    if (
        uri.scheme != "https" ||
            uri.userInfo != null ||
            uri.port !in listOf(-1, 443) ||
            uri.query != null ||
            uri.fragment != null
    )
        return null
    return when (uri.host?.lowercase(java.util.Locale.ROOT)) {
        "api.deepseek.com" -> "deepseek"
        "api.openai.com" -> "openai"
        "api.anthropic.com" -> "claude"
        "api.moonshot.cn",
        "api.moonshot.ai" -> "kimi"
        "api.x.ai" -> "grok"
        "dashscope.aliyuncs.com",
        "dashscope-intl.aliyuncs.com",
        "dashscope-us.aliyuncs.com" -> "qwen"
        "ark.cn-beijing.volces.com" -> "ark"
        "generativelanguage.googleapis.com" -> "gemini"
        "open.bigmodel.cn" -> "glm"
        "api.minimax.io",
        "api.minimax.chat",
        "api.minimaxi.com",
        "api.minimax.cn" -> "minimax"
        "api.mistral.ai" -> "mistral"
        "openrouter.ai" -> "openrouter"
        "api.siliconflow.cn",
        "api.siliconflow.com" -> "siliconflow"
        "qianfan.baidubce.com" -> "baidu_ai_search"
        "api.jina.ai" -> "jina"
        "api.cohere.com",
        "api.cohere.ai" -> "cohere"
        "api.voyageai.com" -> "voyage"
        else -> null
    }
}

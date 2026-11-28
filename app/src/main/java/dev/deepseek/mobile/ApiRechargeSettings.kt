package dev.deepseek.mobile

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext

internal data class RechargeProvider(
    val id: String,
    val title: String,
    val url: String,
    val uses: String,
)

// Public official portals only. Never pass stored credentials or user-configured API URLs.
internal val rechargeProviders =
    listOf(
        RechargeProvider(
            "deepseek",
            "DeepSeek",
            "https://platform.deepseek.com/",
            "对话 网络搜索 deepseek",
        ),
        RechargeProvider(
            "openai",
            "ChatGPT · OpenAI",
            "https://platform.openai.com/",
            "对话 图片 语音 知识库 向量 embedding",
        ),
        RechargeProvider("claude", "Claude · Anthropic", "https://platform.claude.com/", "对话"),
        RechargeProvider("kimi", "Kimi · Moonshot AI", "https://platform.moonshot.cn/", "对话"),
        RechargeProvider("grok", "Grok · xAI", "https://console.x.ai/", "对话 图片 语音"),
        RechargeProvider(
            "qwen",
            "千问 · 阿里云百炼",
            "https://bailian.console.aliyun.com/",
            "对话 图片 语音 知识库 向量 重排序 qwen embedding rerank",
        ),
        RechargeProvider(
            "ark",
            "豆包 · 火山方舟",
            "https://console.volcengine.com/ark/",
            "对话 图片 语音 知识库 向量 ark embedding",
        ),
        RechargeProvider(
            "gemini",
            "Gemini · Google",
            "https://aistudio.google.com/",
            "对话 图片 语音 知识库 向量 embedding",
        ),
        RechargeProvider("glm", "GLM · 智谱", "https://bigmodel.cn/", "对话 图片 知识库 向量 embedding"),
        RechargeProvider("minimax", "MiniMax", "https://platform.minimax.cn/", "对话 图片 语音"),
        RechargeProvider(
            "mistral",
            "Mistral",
            "https://console.mistral.ai/",
            "对话 知识库 向量 embedding",
        ),
        RechargeProvider(
            "openrouter",
            "OpenRouter",
            "https://openrouter.ai/settings/credits",
            "对话",
        ),
        RechargeProvider(
            "siliconflow",
            "硅基流动 · SiliconFlow",
            "https://cloud.siliconflow.cn/",
            "对话 图片 语音 知识库 向量 重排序 embedding rerank",
        ),
        RechargeProvider("tavily", "Tavily", "https://app.tavily.com/", "网络搜索"),
        RechargeProvider(
            "baidu_ai_search",
            "百度智能云 · 千帆",
            "https://console.bce.baidu.com/qianfan/",
            "网络搜索 对话 知识库 向量 baidu_ai_search embedding",
        ),
        RechargeProvider("bocha", "博查 · Bocha", "https://open.bochaai.com/", "网络搜索 重排序 rerank"),
        RechargeProvider(
            "brave",
            "Brave Search",
            "https://api-dashboard.search.brave.com/",
            "网络搜索",
        ),
        RechargeProvider("firecrawl", "Firecrawl", "https://www.firecrawl.dev/app", "网络搜索 网页抓取"),
        RechargeProvider("exa", "Exa", "https://dashboard.exa.ai/", "网络搜索"),
        RechargeProvider("jina", "Jina AI", "https://jina.ai/", "知识库 向量 重排序 embedding rerank"),
        RechargeProvider(
            "cohere",
            "Cohere",
            "https://dashboard.cohere.com/",
            "知识库 向量 重排序 embedding rerank",
        ),
        RechargeProvider(
            "voyage",
            "Voyage AI",
            "https://dashboard.voyageai.com/",
            "知识库 向量 重排序 embedding rerank",
        ),
    )

@Composable
internal fun ApiRechargeSettings() {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    val matches =
        remember(query) {
            val terms = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            rechargeProviders.filter { provider ->
                val searchable = "${provider.title} ${provider.uses} ${provider.url}"
                terms.all { searchable.contains(it, ignoreCase = true) }
            }
        }
    SettingsSection("API 充值入口")
    ModelSearch(query, "搜索提供商或用途，如网络搜索、知识库") { query = it }
    Text(
        "打开提供商官网，在官方账户中充值或管理计费。知识库模型需按连接支持的协议配置。",
        style = PrismTypography.footnote,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (matches.isEmpty()) {
        Text("没有匹配的提供商", style = PrismTypography.footnote)
    } else {
        SettingsGroup {
            matches.forEach { provider ->
                SettingsLink(
                    AppIcons.Globe,
                    provider.title,
                    Uri.parse(provider.url).host.orEmpty(),
                ) {
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(provider.url))
                                .addCategory(Intent.CATEGORY_BROWSABLE)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    } catch (_: android.content.ActivityNotFoundException) {
                        Toast.makeText(context, "未找到可打开网页的浏览器", Toast.LENGTH_SHORT).show()
                    } catch (_: SecurityException) {
                        Toast.makeText(context, "系统阻止了网页跳转，请检查浏览器设置", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
}

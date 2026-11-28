package dev.deepseek.mobile

import android.content.Context
import dev.deepseek.mobile.harness.ExtensionSecrets
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val SEARCH_TAG = "网络搜索模型提供商"
internal const val KNOWLEDGE_TAG = "知识库模型提供商"
internal const val LLM_TAG = "LLM提供商"
internal val searchEndpoints =
    linkedMapOf(
        "deepseek" to "https://api.deepseek.com/v1/tools/search",
        "tavily" to "https://api.tavily.com/search",
        "baidu_ai_search" to "https://qianfan.baidubce.com/v2/ai_search/web_search",
        "bocha" to "https://api.bochaai.com/v1/web-search",
        "brave" to "https://api.search.brave.com/res/v1/web/search",
        "firecrawl" to "https://api.firecrawl.dev/v2/search",
        "exa" to "https://api.exa.ai/search",
    )

internal class ServiceConnections(
    val ctx: Context,
    private val onKnowledgeNotice: (String) -> Unit = { chatKnowledgeNotice(ctx, it) },
) {
    val prefs = ctx.getSharedPreferences("service-connections", 0)
    private val secrets = ExtensionSecrets(ctx)

    fun all() = JSONArray(prefs.getString("rows", "[]")).completionObjects()

    fun selectedId(): String = prefs.getString("selected", "").orEmpty()

    fun requireSelected(): JSONObject? =
        selected().also {
            check(it != null || selectedId().isEmpty()) { "所选搜索连接已移除，请重新选择" }
        }

    fun selected() =
        all().find {
            it.getString("id") == prefs.getString("selected", "") &&
                it.getString("kind") == SEARCH_TAG
        }

    fun select(id: String) = prefs.edit().putString("selected", id).apply()

    fun save(
        id: String,
        kind: String,
        provider: String,
        name: String,
        address: String,
        key: String,
        reuse: String,
    ): String {
        require(kind in setOf(SEARCH_TAG, KNOWLEDGE_TAG) && name.isNotBlank()) { "请输入名称" }
        val uri = URI(address)
        require(
            uri.scheme == "https" &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                uri.fragment == null &&
                uri.query == null,
        ) {
            "请输入 HTTPS 接口地址"
        }
        if (kind == SEARCH_TAG) require(provider in searchEndpoints)
        val rows = all().toMutableList()
        val existing = rows.find { it.getString("id") == id }
        require(existing != null || id.isBlank()) { "该连接已被移除" }
        val sameAddress =
            existing != null &&
                existing.getString("address") == address &&
                existing.getString("provider") == provider
        val uid = if (sameAddress) id else UUID.randomUUID().toString()
        if (reuse.isNotEmpty())
            require(
                kind == SEARCH_TAG &&
                    provider == "deepseek" &&
                    address == searchEndpoints[provider] &&
                    KeyStore(ctx).list().any {
                        it.provider == ApiProvider.DEEPSEEK &&
                            it.id == reuse &&
                            it.address.trimEnd('/') in listOf("", ApiProvider.DEEPSEEK.baseUrl)
                    },
            ) {
                "复用密钥只用于 DeepSeek 官方接口"
            }
        if (reuse.isEmpty()) {
            require(
                key.isNotBlank() ||
                    existing != null &&
                        existing.optString("reuse").isEmpty() &&
                        existing.optString("address") == address &&
                        existing.optString("provider") == provider,
            ) {
                "请输入此接口的 API Key"
            }
            if (key.isNotBlank()) secrets.set(uid, key.trim())
        } else secrets.set(uid, "")
        rows.remove(existing)
        rows.add(
            chatJson(
                "id" to uid,
                "kind" to kind,
                "provider" to provider,
                "name" to name.trim().take(80),
                "address" to address,
                "reuse" to reuse,
            ),
        )
        val editor = prefs.edit().putString("rows", JSONArray(rows).toString())
        if (kind == SEARCH_TAG && !prefs.contains("selected")) editor.putString("selected", uid)
        editor.apply()
        if (existing != null && uid != id) secrets.set(id, "")
        return uid
    }

    fun delete(id: String) {
        val rows = all()
        val removed = rows.firstOrNull { it.getString("id") == id } ?: return
        val saved =
            prefs
                .edit()
                .putString(
                    "rows",
                    JSONArray(rows.filterNot { it.getString("id") == id }).toString(),
                )
                .commit()
        if (!saved) {
            onKnowledgeNotice("删除连接未能保存，请重试；知识库模型绑定未清除。")
            return
        }
        secrets.set(id, "")
        if (
            removed.optString("kind") == KNOWLEDGE_TAG &&
                ChatKnowledgeBindings(ctx.getSharedPreferences("knowledge-models", 0))
                    .clearConnection(id)
        )
            onKnowledgeNotice(ChatKnowledgeBindings.DELETED_NOTICE)
    }

    fun chatSearch(query: String, turn: ChatTurnRequest): JSONObject {
        turn.checkActive()
        check(ExperienceSettings.browserMode.official) { "网络搜索提供商已关闭" }
        val row = requireSelected()
        val legacy =
            if (row == null)
                requireNotNull(KeyStore(ctx).resolve(ApiProvider.DEEPSEEK, ApiCapability.CHAT)) {
                    "请先配置搜索连接"
                }
            else null
        val tool = OfficialWebTool.SEARCH
        val request = tool.request(chatJson("query" to query, "count" to 5))
        val endpoint =
            if (legacy != null)
                legacy.info.address.ifBlank { ApiProvider.DEEPSEEK.baseUrl } + "/v1/tools/search"
            else searchEndpoint(row, tool)
        val adapter =
            SearchRequest(
                row?.optString("provider") ?: "deepseek",
                endpoint,
                legacy?.secret ?: secret(requireNotNull(row)),
            )
        val conn = adapter.open(request)
        return turn.use(conn) {
            if (conn.doOutput) conn.send(adapter.payload(request))
            check(conn.responseCode in 200..299) { "搜索连接返回 HTTP " + conn.responseCode }
            val body =
                JSONObject(
                    conn.inputStream
                        .readApiBytes(2 * 1024 * 1024, turn::checkActive)
                        .toString(Charsets.UTF_8),
                )
            tool.result(adapter.normalized(body), request) { true }
        }
    }

    fun secret(row: JSONObject): String =
        if (row.optString("reuse").isEmpty()) secrets.get(row.getString("id"))
        else
            requireNotNull(
                    KeyStore(ctx)
                        .resolve(ApiProvider.DEEPSEEK, ApiCapability.CHAT, row.getString("reuse")),
                ) {
                    "原 DeepSeek 连接已移除"
                }
                .secret
}

internal class SearchRequest(val provider: String, val endpoint: String, private val key: String) {
    fun open(request: JSONObject): HttpURLConnection {
        val query = request.optString("query")
        val count = request.optInt("count", 10)
        val get = provider == "brave"
        val url =
            if (get)
                endpoint +
                    "?q=" +
                    URLEncoder.encode(query, "UTF-8") +
                    "&count=" +
                    count.coerceAtMost(20)
            else endpoint
        return (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = if (get) "GET" else "POST"
            connectTimeout = 20000
            readTimeout = 60000
            instanceFollowRedirects = false
            doOutput = !get
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            when (provider) {
                "brave" -> setRequestProperty("X-Subscription-Token", key)
                "exa" -> setRequestProperty("x-api-key", key)
                else -> setRequestProperty("Authorization", "Bearer " + key)
            }
            if (provider == "baidu_ai_search")
                setRequestProperty("X-Appbuilder-Authorization", "Bearer " + key)
        }
    }

    fun payload(r: JSONObject): JSONObject {
        val q = r.optString("query")
        val n = r.optInt("count", 10)
        return when (provider) {
            "tavily" -> chatJson("query" to q, "max_results" to n.coerceAtMost(20))
            "bocha" -> chatJson("query" to q, "count" to n, "summary" to true)
            "firecrawl" -> chatJson("query" to q, "limit" to n)
            "exa" ->
                chatJson(
                    "query" to q,
                    "numResults" to n,
                    "contents" to chatJson("highlights" to true),
                )
            "baidu_ai_search" ->
                chatJson(
                    "messages" to
                        JSONArray().put(chatJson("role" to "user", "content" to q.take(72))),
                    "search_source" to "baidu_search_v2",
                    "resource_type_filter" to
                        JSONArray().put(chatJson("type" to "web", "top_k" to n.coerceAtMost(50))),
                )
            else -> r
        }
    }

    fun normalized(body: JSONObject): JSONObject {
        if (provider == "deepseek") return body
        val rows =
            when (provider) {
                "brave" -> body.getJSONObject("web").getJSONArray("results")
                "bocha" ->
                    body.getJSONObject("data").getJSONObject("webPages").getJSONArray("value")
                "baidu_ai_search" -> body.getJSONArray("references")
                "firecrawl" -> body.getJSONObject("data").getJSONArray("web")
                else -> body.getJSONArray("results")
            }
        return chatJson(
            "results" to
                JSONArray(
                    rows.completionObjects().map {
                        chatJson(
                            "title" to it.optString("title", it.optString("name")),
                            "url" to it.optString("url"),
                            "snippet" to
                                it.optString(
                                    "snippet",
                                    it.optString(
                                        "description",
                                        it.optString(
                                            "content",
                                            it.optJSONArray("highlights")?.join(" ") ?: "",
                                        ),
                                    ),
                                ),
                            "summary" to it.optString("summary"),
                        )
                    },
                ),
        )
    }
}

internal fun searchEndpoint(row: JSONObject?, tool: OfficialWebTool): String {
    if (row == null) return tool.endpoint
    val address = row.getString("address")
    if (tool == OfficialWebTool.SEARCH) return address
    require(row.getString("provider") == "deepseek" && address.endsWith("/search")) {
        "此搜索连接不支持读取网页正文"
    }
    return address.removeSuffix("/search") + "/fetch"
}

package dev.deepseek.mobile

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

internal class ChatKnowledge(
    private val ctx: Context,
    private val s: ChatDatabase,
    private val onNotice: (String) -> Unit = { chatKnowledgeNotice(ctx, it) },
) {
    private val bindings = ChatKnowledgeBindings(ctx.getSharedPreferences("knowledge-models", 0))
    private var lastUnavailable = emptyMap<String, ChatKnowledgeModelRef>()

    private class Binding(val model: String, val index: String, val open: () -> HttpURLConnection)

    private fun binding(kind: String, unavailable: (ChatKnowledgeModelRef) -> Unit): Binding? {
        val path = if (kind == "embedding") "/embeddings" else "/rerank"
        return bindings.resolve(
            kind,
            service = { ref ->
                val store = ServiceConnections(ctx)
                val row =
                    store.all().find {
                        it.optString("id") == ref.connection &&
                            it.optString("kind") == KNOWLEDGE_TAG
                    }
                row?.let {
                    val endpoint = URL(it.getString("address") + path)
                    val secret = store.secret(it)
                    require(secret.isNotBlank()) { "知识库连接缺少密钥" }
                    Binding(
                        ref.model,
                        JSONArray(listOf(ref.connection, endpoint.toString(), ref.model))
                            .toString(),
                    ) {
                        (endpoint.openConnection() as HttpURLConnection).apply {
                            instanceFollowRedirects = false
                            connectTimeout = 20000
                            readTimeout = 30000
                            requestMethod = "POST"
                            doOutput = true
                            setRequestProperty("Authorization", "Bearer " + secret)
                            setRequestProperty("Content-Type", "application/json")
                        }
                    }
                }
            },
            legacy = { ref ->
                // Earlier versions persisted an explicit model connection here. Never select a
                // different/default credential when that connection has been removed.
                val keys = KeyStore(ctx)
                val info = keys.list().firstOrNull { it.id == ref.connection }
                val credential = info?.let { keys.resolve(it.provider, ApiCapability.CHAT, it.id) }
                credential?.let {
                    require(it.secret.isNotBlank()) { "知识库连接缺少密钥" }
                    val endpoint =
                        it.info.address.ifBlank {
                            it.info.provider.baseUrl(it.info.international)
                        } + path
                    Binding(
                        ref.model,
                        JSONArray(listOf(ref.connection, endpoint, ref.model)).toString(),
                    ) {
                        it.open(path, 30000, true)
                    }
                }
            },
            unavailable = unavailable,
        )
    }

    @Synchronized
    private fun notifyUnavailable(issues: Map<String, ChatKnowledgeModelRef>) {
        if (issues == lastUnavailable) return
        lastUnavailable = issues.toMap()
        if (issues.isNotEmpty()) onNotice(ChatKnowledgeBindings.UNAVAILABLE_NOTICE)
    }

    private fun call(turn: ChatTurnRequest, target: Binding, body: JSONObject): JSONObject {
        turn.checkActive()
        val conn = target.open()
        return turn.use(conn) {
            conn.send(body.put("model", target.model))
            check(conn.responseCode in 200..299) { "知识库模型返回 HTTP " + conn.responseCode }
            JSONObject(
                conn.inputStream
                    .readApiBytes(4 * 1024 * 1024, turn::checkActive)
                    .toString(Charsets.UTF_8),
            )
        }
    }

    fun select(
        query: String,
        items: List<JSONObject>,
        fusion: Int = 24,
        final: Int = 8,
        turn: ChatTurnRequest = ChatTurnRequest(),
    ): List<JSONObject> {
        turn.checkActive()
        if (items.isEmpty()) return emptyList()
        val issues = linkedMapOf<String, ChatKnowledgeModelRef>()
        val embedding = binding("embedding") { issues["embedding"] = it }
        val rerank = binding("rerank") { issues["rerank"] = it }
        turn.checkActive()
        notifyUnavailable(issues)
        // Optional models refine the existing text ranking; a missing binding skips only its step.
        val words = query.lowercase().filter(Char::isLetterOrDigit).toSet()
        var ranked = items.sortedByDescending { k ->
            k.optString("text").lowercase().count { it in words }
        }
        if (embedding != null) {
            val index = embedding.index
            fun vector(text: String, cache: Boolean): List<Double> {
                turn.checkActive()
                val old =
                    if (cache)
                        s.rows(
                                "SELECT vector FROM chat_vectors WHERE model=? AND text=?",
                                index,
                                text,
                            )
                            .firstOrNull()
                    else null
                val v =
                    if (old == null)
                        call(turn, embedding, chatJson("input" to text))
                            .getJSONArray("data")
                            .getJSONObject(0)
                            .getJSONArray("embedding")
                    else JSONArray(old.getString("vector"))
                require(v.length() in 1..32768)
                if (cache && old == null)
                    s.exec(
                        "INSERT OR REPLACE INTO chat_vectors VALUES(?,?,?)",
                        index,
                        text,
                        v.toString(),
                    )
                return (0 until v.length()).map(v::getDouble)
            }
            val q = vector(query, false)
            val norm = sqrt(q.sumOf { it * it })
            ranked =
                items
                    .map {
                        val v = vector(it.getString("text"), true)
                        require(v.size == q.size)
                        it to
                            (v.indices.sumOf { i -> v[i] * q[i] } /
                                (norm * sqrt(v.sumOf { it * it })).coerceAtLeast(1e-12))
                    }
                    .sortedByDescending { it.second }
                    .map { it.first }
        }
        if (rerank != null) {
            val pool = ranked.take(fusion.coerceIn(1, 256))
            val res =
                call(
                    turn,
                    rerank,
                    chatJson(
                        "query" to query,
                        "documents" to JSONArray(pool.map { it.getString("text") }),
                        "top_n" to minOf(pool.size, final.coerceIn(1, 128)),
                    ),
                )
            return res.items("results").map { pool[it.getInt("index")] }.distinct().take(final)
        }
        turn.checkActive()
        return ranked.take(minOf(final, fusion))
    }
}

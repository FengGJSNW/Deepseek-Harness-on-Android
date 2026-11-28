package dev.deepseek.mobile

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** Provider measurements only. Context is the latest request, never cumulative input tokens. */
internal data class ConversationUsage(
    val model: String = "",
    val prompt: Long? = null,
    val output: Long? = null,
    val cached: Long? = null,
    val contextBudget: Long? = null,
    val total: Long = 0,
    val requests: Long = 0,
    val history: List<UsageBucket> = emptyList(),
    val turn: String = "",
    val baseline: Long? = null,
    val turnTokens: Long = 0,
    val compacted: Boolean = false,
    val turnMeasured: Boolean = false,
    val longestMillis: Long = 0,
) {
    val cacheRatio: Float?
        get() =
            if (prompt != null && prompt > 0 && cached != null) cached.toFloat() / prompt else null

    val contextRatio: Float?
        get() =
            if (prompt != null && contextBudget != null && contextBudget > 0)
                prompt.toFloat() / contextBudget
            else null

    fun startTurn(id: String) =
        if (turn == id) this
        else
            copy(
                turn = id,
                baseline = prompt ?: if (requests == 0L) 0 else null,
                turnTokens = 0,
                compacted = false,
                turnMeasured = false,
            )

    fun activity(
        day: String,
        model: String,
        kind: String,
        tokens: Long = 0,
        calls: Long = 0,
        events: Long = 0,
    ): ConversationUsage {
        val index = history.indexOfLast { it.day == day && it.model == model && it.kind == kind }
        val bucket = history.getOrNull(index) ?: UsageBucket(day, model, kind)
        val next =
            bucket.copy(
                tokens = bucket.tokens + tokens,
                calls = bucket.calls + calls,
                events = bucket.events + events,
            )
        return copy(
            history =
                if (index < 0) history + next
                else history.toMutableList().apply { set(index, next) },
        )
    }

    fun record(
        value: JSONObject,
        measuredModel: String,
        kind: String = "会话",
        task: String = turn,
        day: String = LocalDate.now().toString(),
        countRequest: Boolean = true,
    ): ConversationUsage {
        val input = value.count("prompt_tokens")
        val out = value.count("completion_tokens")
        val hit =
            (value.count("prompt_cache_hit_tokens")
                    ?: value.optJSONObject("prompt_tokens_details")?.count("cached_tokens"))
                ?.takeIf { input != null && it <= input }
        val amount = value.count("total_tokens") ?: ((input ?: 0) + (out ?: 0))
        val n = if (countRequest) 1L else 0L
        val measured =
            activity(day, measuredModel, kind, amount, n)
                .copy(
                    total = total + amount,
                    requests = requests + n,
                    turnTokens = turnTokens + if (task == turn) amount else 0,
                )
        return if (kind == "会话" && task == turn)
            measured.copy(
                model = measuredModel,
                prompt = input,
                output = out,
                cached = hit,
                contextBudget = value.count("context_budget")?.takeIf { it > 0 },
                turnMeasured = true,
            )
        else measured
    }

    fun json() =
        JSONObject()
            .put("model", model)
            .put("prompt", prompt)
            .put("output", output)
            .put("cached", cached)
            .put("contextBudget", contextBudget)
            .put("total", total)
            .put("requests", requests)
            .put("history", JSONArray(history.map { it.json() }))
            .put("turn", turn)
            .put("baseline", baseline)
            .put("turnTokens", turnTokens)
            .put("compacted", compacted)
            .put("turnMeasured", turnMeasured)
            .put("longestMillis", longestMillis)

    companion object {
        fun from(value: JSONObject?): ConversationUsage =
            if (value == null) ConversationUsage()
            else
                ConversationUsage(
                    value.optString("model"),
                    value.count("prompt"),
                    value.count("output"),
                    value.count("cached"),
                    value.count("contextBudget"),
                    value.count("total") ?: 0,
                    value.count("requests") ?: 0,
                    UsageBucket.read(value.optJSONArray("history")),
                    value.optString("turn"),
                    value.count("baseline"),
                    value.optLong("turnTokens"),
                    value.optBoolean("compacted"),
                    value.optBoolean("turnMeasured"),
                    value.optLong("longestMillis"),
                )
    }
}

private fun JSONObject.count(key: String): Long? =
    (opt(key) as? Number)?.toLong()?.takeIf { it >= 0 }

internal data class UsageBucket(
    val day: String,
    val model: String,
    val kind: String,
    val tokens: Long = 0,
    val calls: Long = 0,
    val events: Long = 0,
) {
    fun json() = JSONArray(listOf(day, model, kind, tokens, calls, events))

    companion object {
        fun read(rows: JSONArray?) = buildList {
            for (i in 0 until (rows?.length() ?: 0)) {
                val row = rows?.optJSONArray(i) ?: continue
                if (runCatching { LocalDate.parse(row.optString(0)) }.isFailure) continue
                add(
                    UsageBucket(
                        row.getString(0),
                        row.optString(1),
                        row.optString(2),
                        row.optLong(3),
                        row.optLong(4),
                        row.optLong(5),
                    ),
                )
            }
        }
    }
}

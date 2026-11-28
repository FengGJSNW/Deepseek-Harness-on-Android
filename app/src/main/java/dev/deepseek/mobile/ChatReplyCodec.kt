package dev.deepseek.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Model output is a message chain, never a OneBot event to print or execute wholesale. */
internal object ChatReplyCodec {
    private val kinds =
        setOf(
            "text",
            "at",
            "reply",
            "poke",
            "image",
            "record",
            "file",
            "forward",
            "node",
            "generate_image",
            "generate_voice",
        )

    private fun document(content: String): Any? {
        var source = content.trim()
        if (source.startsWith("```") && source.endsWith("```")) {
            val line = source.indexOf('\n')
            if (line < 0 || source.substring(3, line).trim().lowercase() !in setOf("", "json"))
                return null
            source = source.substring(line + 1, source.length - 3).trim()
        }
        if (!source.startsWith('{') && !source.startsWith('[')) return null
        return runCatching {
            val reader = JSONTokener(source)
            reader.nextValue().takeIf { reader.nextClean() == '\u0000' }
        }
            .getOrNull()
    }

    private fun isEvent(value: JSONObject) =
        value.optString("post_type") == "message" &&
            value.optString("message_type") in setOf("private", "group") &&
            value.has("self_id") &&
            (value.has("message") || value.has("raw_message"))

    private fun chain(value: Any?): JSONArray =
        when (value) {
            is JSONArray -> value
            is String ->
                JSONArray().put(chatJson("type" to "text", "data" to chatJson("text" to value)))
            else -> throw IllegalArgumentException("聊天回复缺少消息内容")
        }

    /** Null means ordinary prose/JSON, which must remain verbatim. Recognized bad chains fail. */
    fun decode(content: String): JSONArray? {
        val value = document(content)
        val chains =
            when {
                value is JSONObject && value.has("messages") ->
                    value.getJSONArray("messages").let {
                        if (it.optJSONObject(0)?.has("type") == true) JSONArray().put(it) else it
                    }
                value is JSONObject && isEvent(value) ->
                    JSONArray()
                        .put(
                            chain(
                                if (value.has("message")) value.get("message")
                                else value.get("raw_message"),
                            ),
                        )
                value is JSONObject &&
                    value.optJSONArray("message")?.let {
                        it.length() == 0 || it.optJSONObject(0)?.has("type") == true
                    } == true -> JSONArray().put(value.getJSONArray("message"))
                value is JSONArray && value.optJSONObject(0)?.has("type") == true ->
                    JSONArray().put(value)
                value is JSONArray && value.optJSONArray(0) != null -> value
                else -> return null
            }
        validate(chains)
        return chains
    }

    fun validate(chains: JSONArray) {
        require(chains.length() in 1..16) { "聊天回复数量超出范围" }
        for (i in 0 until chains.length()) {
            val segments = chains.getJSONArray(i)
            require(segments.length() in 1..64) { "聊天消息段数量超出范围" }
            for (j in 0 until segments.length()) {
                val segment = segments.getJSONObject(j)
                require(segment.getString("type") in kinds) { "不支持的聊天消息段" }
                val data = segment.getJSONObject("data")
                if (segment.getString("type") == "text") require(data.get("text") is String)
            }
        }
    }

    /** Repair the display/context of old text-only chain echoes, without replaying any action. */
    fun historicalText(content: String): String {
        return runCatching {
                val chains = decode(content) ?: return content
                buildString {
                    for (chainIndex in 0 until chains.length()) {
                        if (chainIndex > 0) append("\n\n")
                        val segments = chains.getJSONArray(chainIndex)
                        for (i in 0 until segments.length()) {
                            val part = segments.getJSONObject(i)
                            if (part.getString("type") != "text") return content
                            append(part.getJSONObject("data").getString("text"))
                        }
                    }
                }
            }
            .getOrDefault(content)
    }
}

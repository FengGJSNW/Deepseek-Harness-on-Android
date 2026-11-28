package dev.deepseek.mobile

import java.util.TreeMap
import org.json.JSONArray
import org.json.JSONObject

internal fun ApiModel.decoder(): CompletionDecoder =
    when (protocol) {
        CompletionProtocol.CHAT -> CompletionStream()
        CompletionProtocol.MESSAGES -> ClaudeCompletion(id)
        CompletionProtocol.RESPONSES -> ResponsesCompletion(id)
    }

private fun toolCall(id: String, name: String, arguments: String): JSONObject {
    check(id.isNotBlank() && name.isNotBlank()) { "模型未返回完整工具调用" }
    return JSONObject()
        .put("id", id)
        .put("type", "function")
        .put("function", JSONObject().put("name", name).put("arguments", arguments))
}

private fun normalizedCompletion(
    model: String,
    text: String,
    reasoning: String,
    tools: List<JSONObject>,
    finish: String,
    usage: JSONObject?,
    replay: List<JSONObject>,
): JSONObject {
    val message =
        JSONObject()
            .put("role", "assistant")
            .put("content", text)
            .put("reasoning_content", reasoning)
            .put("_replay", JSONObject().put("model", model).put("items", JSONArray(replay)))
    if (tools.isNotEmpty()) message.put("tool_calls", JSONArray(tools))
    return JSONObject()
        .put(
            "choices",
            JSONArray().put(JSONObject().put("message", message).put("finish_reason", finish)),
        )
        .put("usage", usage ?: JSONObject.NULL)
}

private fun normalizedUsage(input: Long, output: Long, cached: Long) =
    JSONObject()
        .put("prompt_tokens", input)
        .put("completion_tokens", output)
        .put("total_tokens", input + output)
        .put("prompt_cache_hit_tokens", cached)

private class ClaudeCompletion(private val model: String) : CompletionDecoder {
    override val preview = CompletionStream()
    private val blocks = TreeMap<Int, JSONObject>()
    private val deltas = mutableMapOf<Int, StringBuilder>()
    private val open = mutableSetOf<Int>()
    private var usage = JSONObject()
    private var stopReason = ""
    override var ended = false
        private set

    override fun accept(value: JSONObject) {
        val index = value.optInt("index", -1)
        when (value.optString("type")) {
            "error" -> error("Claude 流式响应中断，请重试")
            "message_start" ->
                usage = value.getJSONObject("message").optJSONObject("usage") ?: JSONObject()
            "content_block_start" -> {
                check(index >= 0 && !blocks.containsKey(index)) { "Claude 流式内容顺序无效" }
                val block = value.getJSONObject("content_block")
                blocks[index] = block
                open.add(index)
                if (block.optString("type") == "text") preview.text.append(block.optString("text"))
                if (block.optString("type") == "thinking")
                    preview.reasoning.append(block.optString("thinking"))
            }
            "content_block_delta" -> {
                val block = blocks[index]?.takeIf { index in open } ?: error("Claude 流式内容不完整")
                val delta = value.getJSONObject("delta")
                when (delta.optString("type")) {
                    "text_delta" -> append(block, "text", delta.getString("text"), preview.text)
                    "thinking_delta" ->
                        append(block, "thinking", delta.getString("thinking"), preview.reasoning)
                    "signature_delta" ->
                        block.put(
                            "signature",
                            block.optString("signature") + delta.getString("signature"),
                        )
                    "input_json_delta" ->
                        deltas
                            .getOrPut(index, ::StringBuilder)
                            .append(delta.getString("partial_json"))
                }
            }
            "content_block_stop" -> {
                check(open.remove(index)) { "Claude 流式内容不完整" }
                deltas.remove(index)?.let {
                    blocks.getValue(index).put("input", JSONObject(it.toString()))
                }
            }
            "message_delta" -> {
                val delta = value.getJSONObject("delta")
                if (!delta.isNull("stop_reason")) stopReason = delta.getString("stop_reason")
                value.optJSONObject("usage")?.let { next ->
                    next.keys().forEach { usage.put(it, next.get(it)) }
                }
            }
            "message_stop" -> ended = true
        }
    }

    private fun append(block: JSONObject, key: String, delta: String, target: StringBuilder) {
        block.put(key, block.optString(key) + delta)
        target.append(delta)
    }

    override fun result(): JSONObject {
        check(ended && open.isEmpty()) { "Claude 连接提前结束，请重试" }
        return normalize(blocks.values.toList(), stopReason, usage)
    }

    override fun decode(value: JSONObject): JSONObject {
        check(value.optString("type") != "error") { "Claude 返回了错误" }
        return normalize(
            value.getJSONArray("content").completionObjects(),
            value.optString("stop_reason"),
            value.optJSONObject("usage"),
        )
    }

    private fun normalize(content: List<JSONObject>, stop: String, usage: JSONObject?): JSONObject {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val calls = mutableListOf<JSONObject>()
        for (block in content) {
            when (block.getString("type")) {
                "text" -> text.append(block.getString("text"))
                "thinking" -> reasoning.append(block.getString("thinking"))
                "tool_use" ->
                    calls.add(
                        toolCall(
                            block.getString("id"),
                            block.getString("name"),
                            block.getJSONObject("input").toString(),
                        ),
                    )
            }
        }
        val finish =
            when (stop) {
                "end_turn",
                "stop_sequence" -> "stop"
                "max_tokens",
                "model_context_window_exceeded" -> "length"
                "tool_use" -> "tool_calls"
                "refusal" -> "content_filter"
                else -> error("Claude 未确认本轮回复已完成")
            }
        check(finish != "tool_calls" || calls.isNotEmpty()) { "Claude 未返回工具调用" }
        val tokens = usage?.let {
            val cached = it.optLong("cache_read_input_tokens")
            val input =
                it.optLong("input_tokens") + it.optLong("cache_creation_input_tokens") + cached
            normalizedUsage(input, it.optLong("output_tokens"), cached)
        }
        val replay = content.filter {
            it.optString("type") in setOf("text", "thinking", "redacted_thinking", "tool_use")
        }
        return normalizedCompletion(
            model,
            text.toString(),
            reasoning.toString(),
            calls,
            finish,
            tokens,
            replay,
        )
    }
}

private class ResponsesCompletion(private val model: String) : CompletionDecoder {
    override val preview = CompletionStream()
    private var response: JSONObject? = null
    override val ended
        get() = response != null

    override fun accept(value: JSONObject) {
        when (value.optString("type")) {
            "response.output_text.delta" -> preview.text.append(value.optString("delta"))
            "response.reasoning_summary_text.delta" ->
                preview.reasoning.append(value.optString("delta"))
            "response.completed",
            "response.incomplete" -> response = value.getJSONObject("response")
            "response.failed",
            "error" -> error("供应商未完成模型请求，请重试")
        }
    }

    override fun result(): JSONObject {
        val reply = decode(checkNotNull(response) { "模型连接提前结束，请重试" })
        val message = reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        preview.text.setLength(0)
        preview.text.append(message.optString("content"))
        preview.reasoning.setLength(0)
        preview.reasoning.append(message.optString("reasoning_content"))
        return reply
    }

    override fun decode(value: JSONObject): JSONObject {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val calls = mutableListOf<JSONObject>()
        val replay = mutableListOf<JSONObject>()
        val complete = value.optString("status") == "completed"
        val limited =
            value.optString("status") == "incomplete" &&
                value.optJSONObject("incomplete_details")?.optString("reason") ==
                    "max_output_tokens"
        check(complete || limited) { "供应商未确认本轮回复已完成" }
        for (item in value.getJSONArray("output").completionObjects()) {
            when (item.optString("type")) {
                "message" -> {
                    for (part in item.getJSONArray("content").completionObjects()) {
                        when (part.optString("type")) {
                            "output_text" -> text.append(part.optString("text"))
                            "refusal" -> text.append(part.optString("refusal"))
                        }
                    }
                    if (complete) replay.add(item)
                }
                "reasoning" -> {
                    item.optJSONArray("summary").completionObjects().forEach {
                        reasoning.append(it.optString("text"))
                    }
                    if (complete && !item.isNull("encrypted_content")) replay.add(item)
                }
                "function_call" -> {
                    check(complete && item.optString("status", "completed") == "completed") {
                        "供应商未确认工具调用完整，已停止执行"
                    }
                    calls.add(
                        toolCall(
                            item.getString("call_id"),
                            item.getString("name"),
                            item.getString("arguments"),
                        ),
                    )
                    replay.add(item)
                }
            }
        }
        val finish = if (limited) "length" else if (calls.isEmpty()) "stop" else "tool_calls"
        val tokens =
            value.optJSONObject("usage")?.let {
                normalizedUsage(
                    it.optLong("input_tokens"),
                    it.optLong("output_tokens"),
                    it.optJSONObject("input_tokens_details")?.optLong("cached_tokens") ?: 0L,
                )
            }
        return normalizedCompletion(
            model,
            text.toString(),
            reasoning.toString(),
            calls,
            finish,
            tokens,
            replay,
        )
    }
}

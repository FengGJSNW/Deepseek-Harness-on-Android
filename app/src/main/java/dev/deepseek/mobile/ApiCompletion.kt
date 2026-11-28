package dev.deepseek.mobile

import org.json.JSONArray
import org.json.JSONObject

internal fun JSONArray?.completionObjects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).map(::getJSONObject)

internal fun completionRequest(
    model: ApiModel,
    body: JSONObject,
    effort: String,
    speed: ApiSpeed = ApiSpeed.STANDARD,
    auxiliary: Boolean = false,
): JSONObject {
    val level = model.wireEffort(effort, auxiliary)
    val messages = body.getJSONArray("messages").completionObjects()
    val tools = body.optJSONArray("tools").completionObjects()
    val stream = body.optBoolean("stream")
    val limit = body.optInt("max_tokens", 4096)
    val budget =
        when {
            model.provider == ApiProvider.DEEPSEEK -> limit
            model.provider == ApiProvider.CLAUDE && auxiliary -> limit
            auxiliary && level != "off" -> maxOf(limit, 4096)
            level == "max" || level == "xhigh" -> maxOf(limit, 32_768)
            else -> limit
        }
    val request = JSONObject().put("model", model.id).put("stream", stream)
    return when (model.protocol) {
        CompletionProtocol.CHAT ->
            request.apply {
                put(
                    "messages",
                    JSONArray(
                        messages.map { JSONObject(it.toString()).apply { remove("_replay") } },
                    ),
                )
                put("max_tokens", budget)
                if (tools.isNotEmpty()) put("tools", JSONArray(tools))
                if (stream) put("stream_options", JSONObject().put("include_usage", true))
                body.optJSONObject("response_format")?.let { put("response_format", it) }
                if (model.provider == ApiProvider.DEEPSEEK) {
                    put(
                        "thinking",
                        JSONObject().put("type", if (auxiliary) "disabled" else "enabled"),
                    )
                    if (!auxiliary) put("reasoning_effort", level)
                    if (tools.isNotEmpty())
                        put("parallel_tool_calls", body.optBoolean("parallel_tool_calls"))
                } else if (model.effort != listOf("off") && level != "auto") {
                    put("reasoning_effort", if (model.provider == ApiProvider.OPENAI && level == "off") "none" else level)
                }
            }
        CompletionProtocol.MESSAGES ->
            claudeRequest(request, model, messages, tools, level, budget, auxiliary)
        CompletionProtocol.RESPONSES ->
            responsesRequest(request, model, messages, tools, body, level, budget, speed)
    }
}

private fun claudeRequest(
    request: JSONObject,
    model: ApiModel,
    messages: List<JSONObject>,
    tools: List<JSONObject>,
    level: String,
    budget: Int,
    auxiliary: Boolean,
): JSONObject {
    val system = mutableListOf<JSONObject>()
    val turns = mutableListOf<JSONObject>()
    for (message in messages) {
        val role = message.getString("role")
        when (role) {
            "system",
            "developer" -> system.addAll(contentParts(message, claude = true))
            "tool" ->
                appendClaudeTurn(
                    turns,
                    "user",
                    listOf(
                        JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", message.getString("tool_call_id"))
                            .put("content", message.getString("content")),
                    ),
                )
            "assistant" -> {
                val content =
                    replay(message, model)
                        ?: buildList {
                            addAll(contentParts(message, claude = true))
                            message.optJSONArray("tool_calls").completionObjects().forEach { call ->
                                val function = call.getJSONObject("function")
                                add(
                                    JSONObject()
                                        .put("type", "tool_use")
                                        .put("id", call.getString("id"))
                                        .put("name", function.getString("name"))
                                        .put(
                                            "input",
                                            JSONObject(
                                                function.getString("arguments").ifBlank { "{}" },
                                            ),
                                        ),
                                )
                            }
                        }
                appendClaudeTurn(turns, role, content)
            }
            else -> appendClaudeTurn(turns, "user", contentParts(message, claude = true))
        }
    }
    request.put("messages", JSONArray(turns)).put("max_tokens", budget)
    if (system.isNotEmpty()) request.put("system", JSONArray(system))
    if (tools.isNotEmpty())
        request.put(
            "tools",
            JSONArray(
                tools.map { tool ->
                    val fn = tool.getJSONObject("function")
                    JSONObject()
                        .put("name", fn.getString("name"))
                        .put("description", fn.optString("description"))
                        .put("input_schema", fn.getJSONObject("parameters"))
                },
            ),
        )
    if (level == "off" || level == "auto") return request
    if (model.id.startsWith("claude-haiku-4-5")) {
        if (!auxiliary && level != "off") {
            val thinking = if (level == "high") 4096 else 1024
            request.put("max_tokens", maxOf(budget, thinking + 1024))
            request.put(
                "thinking",
                JSONObject().put("type", "enabled").put("budget_tokens", thinking),
            )
        }
    } else {
        request.put("output_config", JSONObject().put("effort", level))
        if (!auxiliary) request.put("thinking", JSONObject().put("type", "adaptive"))
    }
    return request
}

private fun appendClaudeTurn(
    turns: MutableList<JSONObject>,
    role: String,
    content: List<JSONObject>,
) {
    if (content.isEmpty()) return
    val last = turns.lastOrNull()
    if (last?.optString("role") == role) {
        val blocks = last.getJSONArray("content")
        content.forEach { blocks.put(it) }
    } else {
        turns.add(JSONObject().put("role", role).put("content", JSONArray(content)))
    }
}

private fun responsesRequest(
    request: JSONObject,
    model: ApiModel,
    messages: List<JSONObject>,
    tools: List<JSONObject>,
    body: JSONObject,
    level: String,
    budget: Int,
    speed: ApiSpeed,
): JSONObject {
    val input = JSONArray()
    for (message in messages) {
        val role = message.getString("role")
        when (role) {
            "tool" ->
                input.put(
                    JSONObject()
                        .put("type", "function_call_output")
                        .put("call_id", message.getString("tool_call_id"))
                        .put("output", message.getString("content")),
                )
            "assistant" -> {
                val items = replay(message, model)
                if (items != null) items.forEach { input.put(it) }
                else {
                    val content =
                        message.optString("content").takeUnless { message.isNull("content") }
                    if (!content.isNullOrBlank())
                        input.put(JSONObject().put("role", role).put("content", content))
                    message.optJSONArray("tool_calls").completionObjects().forEach { call ->
                        val fn = call.getJSONObject("function")
                        input.put(
                            JSONObject()
                                .put("type", "function_call")
                                .put("call_id", call.getString("id"))
                                .put("name", fn.getString("name"))
                                .put("arguments", fn.getString("arguments")),
                        )
                    }
                }
            }
            else -> {
                val parts = contentParts(message, claude = false)
                if (parts.isNotEmpty())
                    input.put(JSONObject().put("role", role).put("content", JSONArray(parts)))
            }
        }
    }
    request.put("input", input).put("store", false)
    request.put("max_output_tokens", maxOf(16, budget))
    if (model.effort != listOf("off") && level != "auto")
        request.put("reasoning", JSONObject().put("effort", if (level == "off") "none" else level))
    if (model.provider == ApiProvider.OPENAI) {
        request.put("service_tier", model.speed(speed.id).id)
        if (model.effort != listOf("off")) request.put("include", JSONArray().put("reasoning.encrypted_content"))
        body.optJSONObject("response_format")?.let { format ->
            request.put("text", JSONObject().put("format", format))
        }
    }
    if (tools.isNotEmpty()) {
        request.put("parallel_tool_calls", body.optBoolean("parallel_tool_calls"))
        request.put(
            "tools",
            JSONArray(
                tools.map {
                    val fn = it.getJSONObject("function")
                    JSONObject(fn.toString()).put("type", "function").put("strict", false)
                },
            ),
        )
    }
    return request
}

private fun replay(message: JSONObject, model: ApiModel): List<JSONObject>? {
    val replay = message.optJSONObject("_replay") ?: return null
    if (replay.optString("model") != model.id) return null
    return replay.optJSONArray("items")?.completionObjects()
}

private fun contentParts(message: JSONObject, claude: Boolean): List<JSONObject> {
    val textType = if (claude) "text" else "input_text"
    val content = message.optJSONArray("content")
    if (content == null) {
        val text = message.optString("content").takeUnless { message.isNull("content") }
        return if (text.isNullOrBlank()) emptyList()
        else listOf(JSONObject().put("type", textType).put("text", text))
    }
    return content.completionObjects().mapNotNull { block ->
        when (block.optString("type")) {
            "text" ->
                block
                    .getString("text")
                    .takeIf { it.isNotBlank() }
                    ?.let {
                        JSONObject().put("type", textType).put("text", it)
                    }
            "image_url" -> {
                val url = block.getJSONObject("image_url").getString("url")
                if (claude) {
                    val mime = url.substringAfter("data:").substringBefore(";base64,")
                    require(mime in setOf("image/jpeg", "image/png", "image/gif", "image/webp"))
                    val source =
                        JSONObject()
                            .put("type", "base64")
                            .put("media_type", mime)
                            .put("data", url.substringAfter(";base64,"))
                    JSONObject().put("type", "image").put("source", source)
                } else {
                    JSONObject()
                        .put("type", "input_image")
                        .put("image_url", url)
                        .put("detail", "auto")
                }
            }
            else -> null
        }
    }
}

/** The history compactor uses the same window. Price the final payload too, since it
 * includes request-local memory, tool definitions and attachments outside the journal. */
internal fun workCompletionRequest(
    model: ApiModel,
    body: JSONObject,
    effort: String,
    speed: ApiSpeed = ApiSpeed.STANDARD,
    auxiliary: Boolean = false,
): JSONObject {
    val request = completionRequest(model, body, effort, speed, auxiliary)
    val field = when (model.protocol) {
        CompletionProtocol.RESPONSES -> "max_output_tokens"
        CompletionProtocol.MESSAGES -> "max_tokens"
        CompletionProtocol.CHAT -> if (model.chatMaxCompletionTokens) {
            request.put("max_completion_tokens", request.remove("max_tokens"))
            "max_completion_tokens"
        } else "max_tokens"
    }
    val thinking = request.optJSONObject("thinking")?.takeIf { it.has("budget_tokens") }
    val minOutput = when {
        thinking != null -> 1025 // Anthropic requires at least 1024 thinking tokens and one answer token.
        model.protocol == CompletionProtocol.RESPONSES -> 16
        else -> 1
    }
    val window = model.context.takeIf { it > 0 && !model.inputOnlyWindow }
    var output = minOf(request.getInt(field), model.maxOutput ?: Int.MAX_VALUE, window ?: Int.MAX_VALUE)
    if (body.optString("_usageFeature") == "compaction") {
        output = minOf(output, body.optInt("max_tokens", output).coerceAtLeast(minOutput))
    }
    require(output >= minOutput) { "此模型的输出上限不足以支持当前回复或推理设置" }
    fun estimate(value: Any?): Long = when (value) {
        is JSONArray -> (0 until value.length()).sumOf { estimate(value.opt(it)) }
        is JSONObject -> {
            if (value.optString("type") in setOf("image_url", "input_image", "image")) 2048L
            else value.keys().asSequence().sumOf { 4L + estimate(value.opt(it)) }
        }
        is String -> (value.toByteArray(Charsets.UTF_8).size + 2L) / 3L
        else -> 1L
    }
    if (window != null) {
        val input = listOf("messages", "input", "instructions", "system", "tools").sumOf {
            if (request.has(it)) estimate(request.get(it)) else 0L
        }
        val remaining = window - input
        // Only the provider's tokenizer can reject an oversized input. Repetition and images can
        // cost far fewer tokens than this estimate, so keep a valid request when it does not fit.
        if (remaining >= minOutput) output = minOf(output.toLong(), remaining).toInt()
    }
    request.put(field, output)
    if (thinking != null) {
        val reasoning = minOf(thinking.getInt("budget_tokens"), maxOf(1024, output - 1024))
        thinking.put("budget_tokens", reasoning)
    }
    return request
}

package dev.deepseek.mobile

import org.json.JSONArray
import org.json.JSONObject

internal object ConversationTitles {
    private fun line(text: String) = text.replace(Regex("[\\s\\p{Z}]+"), " ").trim()

    private fun truncate(text: String, limit: Int): String {
        val points = text.codePointCount(0, text.length)
        return if (points <= limit) text
        else text.substring(0, text.offsetByCodePoints(0, limit)) + "…"
    }

    fun initial(text: String, images: Boolean): String =
        truncate(line(text), 24).ifEmpty { if (images) "图片会话" else "附件会话" }

    fun request(
        text: String,
        images: Int,
        files: Int,
        systemPrompt: String,
        model: String = ApiModels.FLASH,
    ): JSONObject =
        JSONObject()
            .put("model", model)
            .put("stream", false)
            .put("thinking", JSONObject().put("type", "disabled"))
            .put("max_tokens", 128)
            .put("response_format", JSONObject().put("type", "json_object"))
            .put(
                "messages",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("role", "system")
                            .put(
                                "content",
                                systemPrompt,
                            ),
                    )
                    .put(
                        JSONObject()
                            .put("role", "user")
                            .put(
                                "content",
                                JSONObject()
                                    .put("message", truncate(line(text), 1800))
                                    .put("images", images)
                                    .put("files", files)
                                    .toString(),
                            ),
                    ),
            )

    fun apply(conversation: Conversation, revision: Long, title: String?) {
        if (title != null && conversation.titleRevision == revision) conversation.title = title
    }

    fun result(response: JSONObject): String? = runCatching {
        val content =
            response
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        val title = JSONObject(content).getString("title")
        require(title.isNotBlank() && title.length <= 100 && !title.contains('\n'))
        truncate(line(title).trim('"', '“', '”'), 32).takeIf { it.isNotBlank() }
    }
        .getOrNull()
}

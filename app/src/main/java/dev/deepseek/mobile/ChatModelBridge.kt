package dev.deepseek.mobile

import android.content.Context
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Provider adapter for the local Kotlin message engine. */
internal class ChatModelBridge(private val context: Context) {
    private val keys = KeyStore(context)

    private fun policy() = ModelConnections(context).load(keys.list())

    fun chatOptions() = policy().options(Operation.CHAT)

    fun available(op: Operation, preferred: List<String>?): Boolean {
        val policy = policy()
        return if (preferred == null) policy.target(op) != null
        else policy.options(op).any { it.ref in preferred }
    }

    private fun credential(target: ConnectedModel, capability: ApiCapability) =
        requireNotNull(keys.resolve(target.connection.provider, capability, target.connection.id)) {
            "请在设置的模型与连接中配置可用模型"
        }

    fun notifyMessage(store: ChatDatabase, room: String, author: String, summary: String) {
        try {
            val info = store.room(room)
            val group = info.optString("kind") == "group"
            val profile = if (group) info else store.role(info.getString("peer"))
            fun photo(id: String) =
                id.takeIf { it.isNotBlank() }?.let { runCatching { store.blob(it) }.getOrNull() }
            val members =
                if (group)
                    (store.members(room) + "user").distinct().take(9).map {
                        if (it == "user") "\u0000user" to null
                        else store.name(it) to photo(store.role(it).optString("avatar"))
                    }
                else emptyList()
            val title = profile.optString("name").ifBlank { store.name(author) }
            val sender =
                if (author == "user") SettingsPreferences.name.ifBlank { "user" }
                else store.name(author)
            val avatar =
                chatNotificationAvatar(context, title, photo(profile.optString("avatar")), members)
            ChatNotifications.show(
                context,
                "local",
                room,
                title,
                chatNotificationText(sender, summary),
                avatar,
            )
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        } catch (e: Exception) {
            // The message is already committed. Notification failures must not fail send_msg.
            android.util.Log.w("ChatNotifications", "通知生成失败：${e.javaClass.simpleName}")
        }
    }

    fun capabilities(): String {
        val p = policy()
        return chatJson(
                "vision" to (p.target(Operation.VISION) != null),
                "transcribe" to (p.target(Operation.TRANSCRIBE) != null),
                "image" to
                    (p.targets(Operation.IMAGE).any { it.model.provider == ApiProvider.OPENAI }),
                "speech" to (p.target(Operation.SPEAK) != null),
            )
            .toString()
    }

    fun complete(
        turn: ChatTurnRequest,
        preference: String,
        history: String,
        allowSend: Boolean = false,
        preferred: List<String>? = null,
        maxAttempts: Int = 1,
        streaming: Boolean = true,
        allowSearch: Boolean = false,
        maxOutputTokens: Int? = null,
        update: (String) -> Unit,
    ): JSONObject {
        val p = policy()
        val messages = JSONArray(history)
        val vision = messages.completionObjects().any { it.optJSONArray("content") != null }
        val op = if (vision) Operation.VISION else Operation.CHAT
        val candidates =
            if (preferred != null)
                preferred.mapNotNull { ref -> p.options(op).find { it.ref == ref } }
            else
                listOfNotNull(
                    when {
                        messages.completionObjects().any { it.optJSONArray("content") != null } ->
                            p.target(Operation.VISION)
                        preference.isBlank() -> p.firstChat()
                        else ->
                            p.options(Operation.CHAT).firstOrNull {
                                it.ref == preference || it.model.id == preference
                            }
                    },
                )
        require(candidates.isNotEmpty()) { "当前配置没有可用的" + op.title + "模型" }
        var failure: Exception? = null
        for (candidate in candidates) {
            for (attempt in 1..maxAttempts.coerceIn(1, 20)) {
                turn.checkActive()
                var accepted = false
                try {
                    return completeOnce(
                        turn,
                        candidate,
                        messages,
                        allowSend,
                        streaming,
                        allowSearch,
                        maxOutputTokens,
                        { accepted = true },
                        update,
                    )
                } catch (e: Exception) {
                    turn.checkActive()
                    if (
                        accepted ||
                            !(e is java.io.IOException || e is ProviderFailure && e.canTryNextModel)
                    )
                        throw e
                    failure = e
                    if (e is ProviderFailure && e.status !in setOf(408, 429, 500, 502, 503, 504))
                        break
                }
            }
        }
        throw requireNotNull(failure)
    }

    private fun completeOnce(
        turn: ChatTurnRequest,
        target: ConnectedModel,
        messages: JSONArray,
        allowSend: Boolean,
        streaming: Boolean,
        allowSearch: Boolean,
        maxOutputTokens: Int?,
        accepted: () -> Unit,
        update: (String) -> Unit,
    ): JSONObject {
        val model = target.model
        val body = chatJson("messages" to messages, "stream" to streaming)
        if (maxOutputTokens != null) body.put("max_tokens", maxOutputTokens.coerceIn(128, 4096))
        if (allowSend && target.allows(Operation.TOOLS)) {
            val segment =
                chatJson(
                    "type" to "object",
                    "properties" to
                        chatJson(
                            "type" to chatJson("type" to "string"),
                            "data" to chatJson("type" to "object"),
                        ),
                    "required" to JSONArray(listOf("type", "data")),
                )
            val schema =
                chatJson(
                    "type" to "object",
                    "properties" to
                        chatJson("message" to chatJson("type" to "array", "items" to segment)),
                    "required" to JSONArray(listOf("message")),
                )
            body
                .put(
                    "tools",
                    JSONArray()
                        .put(
                            chatJson(
                                "type" to "function",
                                "function" to
                                    chatJson(
                                        "name" to "send_message",
                                        "description" to "发送一条 OneBot 消息，可依次调用多次",
                                        "parameters" to schema,
                                    ),
                            ),
                        ),
                )
                .put("parallel_tool_calls", true)
        }
        if (allowSearch && target.allows(Operation.TOOLS))
            body
                .getJSONArray("tools")
                .put(
                    chatJson(
                        "type" to "function",
                        "function" to
                            chatJson(
                                "name" to "web_search",
                                "description" to "搜索网页以回答需要外部信息的问题",
                                "parameters" to
                                    chatJson(
                                        "type" to "object",
                                        "properties" to
                                            chatJson("query" to chatJson("type" to "string")),
                                        "required" to JSONArray(listOf("query")),
                                    ),
                            ),
                    ),
                )
        val request = completionRequest(model, body, "off")
        val conn = credential(target, ApiCapability.CHAT).open(model.protocol.path, 120_000, true)
        return turn.use(conn) {
            turn.checkActive()
            conn.send(request)
            conn.requireSuccess(model.provider)
            accepted()
            runBlocking {
                readCompletion(
                    conn.inputStream.bufferedReader(),
                    { turn.checkActive() },
                    model.decoder(),
                ) { stream, _ ->
                    update(stream.text.toString())
                }
            }
                .apply { if (optString("model").isBlank()) put("model", model.id) }
        }
    }

    fun media(
        turn: ChatTurnRequest,
        kind: String,
        text: String,
        sources: String,
        voice: String,
        preferred: List<String>? = null,
    ): GeneratedMedia {
        turn.checkActive()
        if (preferred == null) return mediaOnce(turn, kind, text, sources, voice, null)
        val op = if (kind == "speech") Operation.SPEAK else Operation.TRANSCRIBE
        val options = policy().options(op)
        var failure: Exception? = null
        for (ref in preferred) {
            turn.checkActive()
            val target = options.find { it.ref == ref } ?: continue
            var accepted = false
            try {
                return mediaOnce(turn, kind, text, sources, voice, target) { accepted = true }
            } catch (e: Exception) {
                turn.checkActive()
                if (
                    accepted ||
                        !(e is java.io.IOException || e is ProviderFailure && e.canTryNextModel)
                )
                    throw e
                failure = e
            }
        }
        throw failure ?: IllegalStateException("当前配置没有可用的" + op.title + "模型")
    }

    private fun mediaOnce(
        turn: ChatTurnRequest,
        kind: String,
        text: String,
        sources: String,
        voice: String,
        selected: ConnectedModel?,
        accepted: () -> Unit = {},
    ): GeneratedMedia {
        val p = policy()
        val f = JSONArray(sources).optJSONObject(0)
        val root = File(context.filesDir, "role-chat/attachments").canonicalFile
        val file = f?.let {
            File(it.getString("path")).canonicalFile.also { path ->
                require(path.parentFile == root)
            }
        }
        val target =
            selected
                ?: when (kind) {
                    "image" ->
                        p.targets(Operation.IMAGE).first { it.model.provider == ApiProvider.OPENAI }
                    "transcribe" -> p.requireTarget(Operation.TRANSCRIBE)
                    "speech" -> p.requireTarget(Operation.SPEAK)
                    else -> error("未知媒体类型")
                }
        val model = target.model
        val cap =
            when (kind) {
                "image" -> ApiCapability.IMAGE
                "speech" -> ApiCapability.SPEECH
                else -> ApiCapability.CHAT
            }
        val media =
            when (kind) {
                "image" ->
                    if (f == null) mediaRequest(model.provider, cap, text, model.id)
                    else MediaRequest("/images/edits", JSONObject(), true)
                "transcribe" -> MediaRequest(transcriptionPath(model.provider), JSONObject(), false)
                else -> mediaRequest(model.provider, cap, text, model.id)
            }
        val conn = credential(target, cap).open(media.path, 160_000, true)
        return turn.use(conn) {
            when (kind) {
                "image" -> {
                    if (f == null) conn.send(media.body)
                    else {
                        val boundary = UUID.randomUUID().toString()
                        conn.setRequestProperty(
                            "Content-Type",
                            "multipart/form-data; boundary=" + boundary,
                        )
                        val mime = f!!.getString("mime")
                        require(mime in listOf("image/jpeg", "image/webp", "image/png"))
                        conn.outputStream.buffered().use { out ->
                            fun write(value: String) = out.write(value.toByteArray())
                            for ((k, v) in mapOf("model" to model.id, "prompt" to text)) {
                                write(
                                    "--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n",
                                )
                            }
                            write(
                                "--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"ref." +
                                    mime.substringAfter('/') +
                                    "\"\r\nContent-Type: $mime\r\n\r\n",
                            )
                            file!!.inputStream().use { it.copyTo(out) }
                            write("\r\n--$boundary--\r\n")
                        }
                    }
                }
                "transcribe" -> conn.sendTranscription(model.id, file!!, f!!.getString("mime"))
                else -> {
                    if (voice.isNotBlank() && media.body.has("voice"))
                        media.body.put("voice", voice)
                    conn.send(media.body)
                }
            }
            conn.requireSuccess(model.provider)
            accepted()
            val bytes = conn.inputStream.readApiBytes(48 * 1024 * 1024, turn::checkActive)
            if (kind == "transcribe") GeneratedMedia("transcript.json", "application/json", bytes)
            else mediaResult(cap, model.provider, media, bytes)
        }
    }
}

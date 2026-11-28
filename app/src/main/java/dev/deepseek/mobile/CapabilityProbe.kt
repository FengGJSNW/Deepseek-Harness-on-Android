package dev.deepseek.mobile

import java.io.File
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject

internal data class ProbeProgress(val completed: Int, val total: Int, val stopping: Boolean = false)

internal fun ConnectedModel.probeOperations() =
    Operation.entries.filter {
        support[it] != false && it !in disabled && supportsProbe(this, it)
    }

/**
 * A user-initiated probe uses only local fixtures. Sync and authentication never call this path.
 */
internal fun supportsProbe(row: ConnectedModel, op: Operation): Boolean {
    // These services advertise native media APIs with different routes or response formats.
    val host = row.connection.catalogHost()
    val nativeMedia = host in setOf("api.minimax.io", "api.minimaxi.com", "api.minimax.cn", "api.minimax.chat")
    if (nativeMedia && op in setOf(Operation.IMAGE, Operation.SPEAK, Operation.TRANSCRIBE)) return false
    if (host == "openrouter.ai" && op == Operation.IMAGE) return false
    return when (op) {
        Operation.IMAGE -> row.connection.provider in setOf(ApiProvider.OPENAI, ApiProvider.GROK)
        Operation.SPEAK ->
            row.connection.provider == ApiProvider.OPENAI ||
                row.model.id in setOf("deepseek-tts", "grok-tts")
        Operation.TRANSCRIBE ->
            row.connection.provider in setOf(ApiProvider.OPENAI, ApiProvider.GROK)
        else -> true
    }
}

internal suspend fun probeModel(
    cache: File,
    credential: ApiCredential,
    target: ConnectedModel,
    op: Operation,
    open: (ApiCredential, String, Int, Boolean) -> HttpURLConnection,
) {
    val model = target.model
    val provider = model.provider
    suspend fun request(
        path: String,
        body: (HttpURLConnection) -> Unit,
        check: suspend (HttpURLConnection) -> Unit,
    ) {
        val connection = open(credential, path, 120_000, true)
        try {
            body(connection)
            connection.requireSuccess(provider)
            check(connection)
        } finally {
            connection.disconnect()
        }
    }
    when (op) {
        Operation.IMAGE,
        Operation.SPEAK -> {
            val capability =
                if (op == Operation.IMAGE) ApiCapability.IMAGE else ApiCapability.SPEECH
            val req =
                mediaRequest(
                    provider,
                    capability,
                    if (op == Operation.IMAGE) "A plain blue circle" else "DSHA",
                    model.id,
                )
            request(req.path, { it.send(req.body) }) {
                mediaResult(
                    capability,
                    provider,
                    req,
                    it.inputStream.readApiBytes(20 * 1024 * 1024),
                )
            }
        }
        Operation.TRANSCRIBE -> {
            // 250 ms mono PCM silence. A successful empty transcript is valid for silence.
            val file = File.createTempFile("audio-probe-", ".wav", cache)
            try {
                val length = 8000
                val wav = ByteBuffer.allocate(44 + length).order(ByteOrder.LITTLE_ENDIAN)
                wav.put("RIFF".toByteArray())
                    .putInt(36 + length)
                    .put("WAVEfmt ".toByteArray())
                    .putInt(16)
                    .putShort(1)
                    .putShort(1)
                    .putInt(16000)
                    .putInt(32000)
                    .putShort(2)
                    .putShort(16)
                    .put("data".toByteArray())
                    .putInt(length)
                file.writeBytes(wav.array())
                request(
                    transcriptionPath(provider),
                    { it.sendTranscription(model.id, file, "audio/wav") },
                ) {
                    require(
                        JSONObject(String(it.inputStream.readApiBytes(65536))).opt("text")
                            is String,
                    )
                }
            } finally {
                file.delete()
            }
        }
        else -> {
            val prompt =
                when (op) {
                    Operation.VISION -> "Describe the color of this image."
                    Operation.TOOLS -> "Call the ping tool."
                    else -> "Reply OK."
                }
            val parts = JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
            if (op == Operation.VISION) {
                val data =
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aDWsAAAAASUVORK5CYII="
                parts.put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/png;base64," + data)),
                )
            }
            val body =
                JSONObject()
                    .put(
                        "messages",
                        JSONArray().put(JSONObject().put("role", "user").put("content", parts)),
                    )
                    .put("max_tokens", 256)
            if (op == Operation.TOOLS)
                body.put(
                    "tools",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("type", "function")
                                .put(
                                    "function",
                                    JSONObject()
                                        .put("name", "ping")
                                        .put("description", "Signal success")
                                        .put(
                                            "parameters",
                                            JSONObject()
                                                .put("type", "object")
                                                .put("properties", JSONObject()),
                                        ),
                                ),
                        ),
                )
            val req = completionRequest(model, body, "low", auxiliary = true)
            request(model.protocol.path, { it.send(req) }) { c ->
                val reply =
                    c.inputStream.bufferedReader().use { reader ->
                        readCompletion(reader, {}, model.decoder()) { _, _ -> }
                    }
                val message =
                    reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                if (op == Operation.TOOLS)
                    check(
                        message.optJSONArray("tool_calls").completionObjects().any {
                            it.optJSONObject("function")?.optString("name") == "ping"
                        },
                    ) {
                        "未验证到工具调用"
                    }
                else check(message.optString("content").isNotBlank()) { "模型未返回测试结果" }
            }
        }
    }
}

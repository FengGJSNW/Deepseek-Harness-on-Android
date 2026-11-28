package dev.deepseek.mobile

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

internal fun ApiCredential.open(path: String, timeout: Int, post: Boolean): HttpURLConnection {
    val provider = info.provider
    val base = info.address.ifBlank { provider.baseUrl(info.international) }
    val miniMaxMessages = path == "/messages" && info.catalogHost() in
        setOf("api.minimax.io", "api.minimaxi.com", "api.minimax.cn", "api.minimax.chat")
    val endpoint = if (miniMaxMessages) java.net.URI(base).resolve("/anthropic/v1/messages").toURL()
        else URL(base + path)
    return (endpoint
            .openConnection() as HttpURLConnection)
        .apply {
            requestMethod = if (post) "POST" else "GET"
            connectTimeout = minOf(20_000, timeout)
            readTimeout = timeout
            instanceFollowRedirects = false
            doOutput = post
            if (post) setRequestProperty("Content-Type", "application/json")
            if (provider == ApiProvider.CLAUDE || miniMaxMessages) {
                setRequestProperty("x-api-key", secret)
                setRequestProperty("anthropic-version", "2023-06-01")
            } else {
                setRequestProperty("Authorization", "Bearer $secret")
            }
            setRequestProperty("User-Agent", "DSHA/${BuildConfig.VERSION_NAME}")
        }
}

internal fun HttpURLConnection.send(body: JSONObject) {
    val request = body.toString().toByteArray(Charsets.UTF_8)
    setFixedLengthStreamingMode(request.size)
    outputStream.use { it.write(request) }
}

internal class ProviderFailure(val status: Int, message: String, val code: String = "") : IllegalStateException(message) {
    val canTryNextModel: Boolean get() =
        code !in setOf("content_policy_violation", "content_filter", "safety_violation") &&
        (status in setOf(401, 402, 403, 404, 405, 429, 500, 502, 503, 504) ||
            status in setOf(400, 422) && code in setOf("unsupported_model", "model_not_supported", "unsupported_operation", "unsupported_capability", "model_not_found"))
}

internal fun HttpURLConnection.requireSuccess(
    provider: ApiProvider,
    speed: ApiSpeed = ApiSpeed.STANDARD,
) {
    val code = responseCode
    if (code in 200..299) return
    val detail = runCatching {
        val bytes = errorStream?.readApiBytes(32 * 1024) ?: return@runCatching ""
        val error = JSONObject(String(bytes, Charsets.UTF_8)).optJSONObject("error")
        error?.optString("code").orEmpty().ifBlank { error?.optString("type").orEmpty() }
    }
        .getOrDefault("")
    val reason =
        when {
            detail in
                setOf(
                    "unsupported_model",
                    "model_not_supported",
                    "unsupported_operation",
                    "unsupported_capability",
                    "model_not_found",
                ) -> "模型不支持该操作或不可用"
            detail == "insufficient_quota" -> "账户额度不足"
            else ->
                when (code) {
                    400 -> if (speed == ApiSpeed.STANDARD) "请求参数或模型不可用" else "所选加速档位不可用，请检查账户与模型权限"
                    401 -> "API Key 无效"
                    402 -> "余额不足"
                    403 -> "当前 API Key 无权使用此能力"
                    404 -> "模型或接口不可用"
                    429 -> "暂时限流，请稍后重试"
                    in 500..599 -> "服务暂时不可用"
                    else -> "请求失败"
                }
        }
    throw ProviderFailure(code, "${provider.title} · $reason（HTTP $code）", detail)
}

internal fun InputStream.readApiBytes(limit: Int, checkActive: () -> Unit = {}): ByteArray =
    use { stream ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (true) {
            checkActive()
            val count = stream.read(buffer)
            if (count < 0) break
            check(count <= limit - out.size()) { "供应商返回的文件超过读取上限" }
            out.write(buffer, 0, count)
        }
        out.toByteArray()
    }

internal enum class ApiTool(val method: String, val title: String, val capability: ApiCapability) {
    VISION("understand_image", "图片理解", ApiCapability.CHAT),
    TRANSCRIBE("transcribe_audio", "语音转写", ApiCapability.CHAT),
    IMAGE("generate_image", "生成图片", ApiCapability.IMAGE),
    SPEECH("generate_audio", "生成声音", ApiCapability.SPEECH);

    companion object {
        fun find(method: String) = entries.firstOrNull { it.method == method }

        val methods = entries.map { it.method }.toSet()
    }
}

internal data class MediaRequest(val path: String, val body: JSONObject, val base64: Boolean)

internal fun mediaRequest(
    provider: ApiProvider,
    capability: ApiCapability,
    prompt: String,
    modelId: String = "",
): MediaRequest {
    require(capability != ApiCapability.CHAT && capability in provider.capabilities) {
        "当前供应商不支持此能力"
    }
    return when (capability) {
        ApiCapability.IMAGE -> {
            val body = JSONObject().put("prompt", prompt).put("n", 1)
            if (provider == ApiProvider.OPENAI) {
                body
                    .put("model", modelId.ifEmpty { "gpt-image-2.6-flare" })
                    .put("output_format", "png")
            } else {
                body
                    .put("model", modelId.ifEmpty { "grok-imagine-image-2.0" })
                    .put("response_format", "b64_json")
            }
            MediaRequest("/images/generations", body, base64 = true)
        }
        ApiCapability.SPEECH ->
            when (provider) {
                ApiProvider.DEEPSEEK ->
                    MediaRequest(
                        "/v1/tools/tts",
                        JSONObject().put("text", prompt).put("format", "wav"),
                        base64 = false,
                    )
                ApiProvider.GROK ->
                    MediaRequest(
                        "/tts",
                        JSONObject()
                            .put("text", prompt)
                            .put("voice_id", "eve")
                            .put("language", "auto"),
                        base64 = false,
                    )
                ApiProvider.OPENAI ->
                    if (modelId.isNotBlank() && modelId != "gpt-audio-1.5")
                        MediaRequest(
                            "/audio/speech",
                            JSONObject()
                                .put("model", modelId)
                                .put("voice", "alloy")
                                .put("input", prompt)
                                .put("response_format", "wav"),
                            false,
                        )
                    else
                        MediaRequest(
                            "/chat/completions",
                            JSONObject()
                                .put("model", "gpt-audio-1.5")
                                .put("store", false)
                                .put("modalities", JSONArray(listOf("text", "audio")))
                                .put(
                                    "audio",
                                    JSONObject().put("voice", "alloy").put("format", "wav"),
                                )
                                .put(
                                    "messages",
                                    JSONArray()
                                        .put(
                                            JSONObject()
                                                .put("role", "system")
                                                .put(
                                                    "content",
                                                    "Read the user's text aloud verbatim in its original language.",
                                                ),
                                        )
                                        .put(
                                            JSONObject().put("role", "user").put("content", prompt),
                                        ),
                                ),
                            base64 = true,
                        )
                else -> error("当前供应商不支持声音生成")
            }
        ApiCapability.CHAT -> error("无效的生成能力")
    }
}

internal data class GeneratedMedia(val name: String, val mime: String, val bytes: ByteArray)

internal fun mediaResult(
    capability: ApiCapability,
    provider: ApiProvider,
    request: MediaRequest,
    bytes: ByteArray,
): GeneratedMedia {
    val data =
        if (!request.base64) bytes
        else {
            val response = JSONObject(String(bytes, Charsets.UTF_8))
            val encoded =
                if (capability == ApiCapability.IMAGE) {
                    response.getJSONArray("data").getJSONObject(0).getString("b64_json")
                } else {
                    val choice = response.getJSONArray("choices").getJSONObject(0)
                    check(choice.optString("finish_reason") == "stop") { "供应商未完成声音生成" }
                    choice.getJSONObject("message").getJSONObject("audio").getString("data")
                }
            Base64.decode(encoded, Base64.DEFAULT)
        }
    check(data.isNotEmpty() && data.size <= AttachmentStore.MAX_BYTES) { "生成的文件无法读取" }
    return if (capability == ApiCapability.IMAGE) {
        when {
            data.size >= 8 &&
                data[0] == 0x89.toByte() &&
                String(data, 1, 3, Charsets.US_ASCII) == "PNG" ->
                GeneratedMedia("AI 生成图片.png", "image/png", data)
            data.size >= 3 && data[0] == 0xff.toByte() && data[1] == 0xd8.toByte() ->
                GeneratedMedia("AI 生成图片.jpg", "image/jpeg", data)
            else -> error("供应商返回的图片格式不可用")
        }
    } else if (provider == ApiProvider.GROK) {
        check(
            data.size >= 3 &&
                (String(data, 0, 3, Charsets.US_ASCII) == "ID3" ||
                    data[0] == 0xff.toByte() && data[1].toInt() and 0xe0 == 0xe0),
        ) {
            "供应商返回的音频格式不可用"
        }
        GeneratedMedia("AI 生成语音.mp3", "audio/mpeg", data)
    } else {
        check(data.size >= 12 && String(data, 8, 4, Charsets.US_ASCII) == "WAVE") {
            "供应商返回的音频格式不可用"
        }
        GeneratedMedia("AI 生成语音.wav", "audio/wav", data)
    }
}

internal fun transcriptionPath(provider: ApiProvider) =
    when (provider) {
        ApiProvider.OPENAI -> "/audio/transcriptions"
        ApiProvider.GROK -> "/stt"
        else -> error("该供应商未提供语音转写适配器")
    }

internal fun HttpURLConnection.sendTranscription(model: String, file: java.io.File, mime: String) {
    require(file.length() in 1..25L * 1024 * 1024) { "音频大小必须在 25 MB 以内" }
    val boundary = "DSHA-" + java.util.UUID.randomUUID()
    val ext =
        when (mime) {
            "audio/mpeg" -> "mp3"
            "audio/mp4",
            "video/mp4" -> "m4a"
            "audio/x-wav" -> "wav"
            else -> mime.substringAfter('/').filter(Char::isLetterOrDigit).take(10)
        }
    require(mime.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+")))
    val header =
        ("--$boundary\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n$model\r\n" +
                "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.$ext\"\r\nContent-Type: $mime\r\n\r\n")
            .toByteArray()
    val end = "\r\n--$boundary--\r\n".toByteArray()
    setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
    setFixedLengthStreamingMode(header.size + file.length() + end.size)
    outputStream.use { out ->
        out.write(header)
        file.inputStream().use { it.copyTo(out) }
        out.write(end)
    }
}

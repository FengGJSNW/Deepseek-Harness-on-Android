package dev.deepseek.mobile

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

internal fun CredentialInfo.catalogHost(): String =
    URI(address.ifBlank { provider.baseUrl(international) }).host.orEmpty().lowercase()

private object DocumentedCatalog {
    val glm by lazy {
        checkNotNull(javaClass.getResourceAsStream("/glm-model-catalog.json")).bufferedReader()
            .use { JSONObject(it.readText()) }
    }
    val models by lazy {
        val resource = checkNotNull(javaClass.getResourceAsStream("/openai-model-catalog.json"))
        resource.bufferedReader().use { JSONObject(it.readText()) }
    }
}

internal fun JSONArray?.values(): List<String>? =
    this?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }

internal fun documentedModel(host: String, id: String): JSONObject? {
    if (host == "api.openai.com") {
        // Speech compatibility aliases are documented in openai/openai-cli/docs/audio-workbench.md.
        val canonical =
            when (id) {
                "tts-1-1106" -> "tts-1"
                "tts-1-hd-1106" -> "tts-1-hd"
                else -> id
            }
        // The Web search guide describes this dedicated Chat Completions model.
        if (id in setOf("gpt-5-search-api", "gpt-5-search-api-2025-10-14"))
            return JSONObject()
                .put("capabilities", JSONObject().put("chat", true))
                .put("labels", JSONArray().put("联网搜索"))
        return DocumentedCatalog.models.optJSONObject(canonical)
    }
    val flags = JSONObject()
    val labels = JSONArray()
    val data = JSONObject().put("capabilities", flags).put("labels", labels)
    fun levels(vararg values: String) {
        data.put("effort", JSONObject().put("supported_levels", JSONArray(values.toList())))
        labels.put("推理")
    }
    when (host) {
        "api.anthropic.com" -> {
            // The Models API may return null capabilities. Exact models are from the effort guide.
            when (id) {
                "claude-fable-5-2", "claude-mythos-5-2", "claude-fable-5-1", "claude-mythos-5-1",
                "claude-fable-5", "claude-mythos-5", "claude-mythos-preview",
                "claude-opus-5-5", "claude-opus-5", "claude-opus-4-8", "claude-opus-4-7",
                "claude-sonnet-5-5", "claude-sonnet-5", "claude-haiku-5-5" ->
                    levels("low", "medium", "high", "xhigh", "max")
                "claude-opus-4-6", "claude-sonnet-4-6" -> levels("low", "medium", "high", "max")
                else -> return null
            }
            flags.put("chat", true).put("vision", true).put("tool_calling", true)
        }
        "api.x.ai" -> {
            when (id) {
                "grok-4.5" -> levels("low", "medium", "high")
                "grok-4.6" -> levels("low", "medium", "high", "xhigh")
                else -> return null
            }
            flags.put("chat", true).put("vision", true).put("tool_calling", true)
            data.put("responses", true)
        }
        "generativelanguage.googleapis.com" -> {
            when (id) {
                "gemini-4-neon", "gemini-4-hydrogen" -> levels("low", "medium", "high", "xhigh")
                "gemini-4-carbon", "gemini-3.8-flash", "gemini-3.7-flash", "gemini-3.1-pro-preview",
                "gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite" -> levels("low", "medium", "high")
                "gemini-3.6-flash", "gemini-3.5-flash", "gemini-3.5-flash-lite",
                "gemini-3.1-flash-lite", "gemini-3-flash-preview" -> levels("minimal", "low", "medium", "high")
                "gemini-3-pro-preview" -> levels("low", "high")
                else -> return null
            }
            flags.put("chat", true).put("vision", true).put("tool_calling", true)
        }
        "open.bigmodel.cn",
        "api.z.ai" -> {
            val profile = DocumentedCatalog.glm.optJSONObject(id.lowercase())
            when (id.lowercase()) {
                "glm-5.3-flash",
                "glm-5.3-flashx" -> {
                    flags.put("chat", true).put("vision", true).put("tool_calling", true)
                    labels.put("视频输入")
                }
                "glm-5.3",
                "glm-5.2",
                "glm-5.1",
                "glm-5-turbo",
                "glm-5",
                "glm-4.7",
                "glm-4.7-flashx",
                "glm-4.7-flash",
                "glm-4.5",
                "glm-4.5-air",
                "glm-4.5-airx",
                "glm-4-long",
                "glm-4.5-flash",
                "glm-4-flash-250414",
                "glm-4-flashx-250414" -> flags.put("chat", true)
                "glm-4.6" -> flags.put("chat", true).put("tool_calling", true)
                "glm-4.6v" -> flags.put("chat", true).put("vision", true).put("tool_calling", true)
                "glm-5v-turbo",
                "glm-4.6v-flash",
                "glm-4.1v-thinking-flash",
                "glm-4.1v-thinking-flashx" -> flags.put("chat", true).put("vision", true)
                "glm-image",
                "cogview-4",
                "cogview-3-flash" -> flags.put("image_generation", true)
                "embedding-2",
                "embedding-3" -> labels.put("向量嵌入")
                "glm-ocr" -> labels.put("文档识别")
                "glm-asr-2512" -> flags.put("transcription", true)
                "glm-realtime",
                "glm-4-voice" -> labels.put("实时交互")
                "cogvideox-flash" -> labels.put("视频生成")
                else -> if (profile == null) return null
            }
            profile?.let { entry ->
                entry.optJSONObject("capabilities")?.let { caps ->
                    caps.keys().forEach { field -> flags.put(field, caps.get(field)) }
                }
                entry.optJSONArray("labels").values().orEmpty().forEach { labels.put(it) }
                for (field in listOf("context_window", "effort"))
                    if (entry.has(field)) data.put(field, entry.get(field))
            }
        }
        "api.minimax.io",
        "api.minimaxi.com",
        "api.minimax.chat",
        "api.minimax.cn" ->
            when (id.lowercase()) {
                "minimax-m2.7", "minimax-m2.7-highspeed",
                "minimax-m2.5", "minimax-m2.5-highspeed" -> flags.put("chat", true)
                "minimax-m3", "minimax-m3.1-flash" -> {
                    flags.put("chat", true).put("vision", true).put("tool_calling", true)
                    data.put("context_window", 1_000_000).put("messages", true)
                    labels.put("视频输入")
                    if (id.equals("minimax-m3.1-flash", true)) levels("low", "medium", "high", "xhigh", "max")
                    else labels.put("推理")
                }
                "minimax-h3-image",
                "minimax-h3-image-highspeed",
                "image-01",
                "image-01-live" -> flags.put("image_generation", true)
                "speech-2.8-hd",
                "speech-2.8-turbo",
                "speech-2.6-hd",
                "speech-2.6-turbo",
                "speech-02-hd",
                "speech-02-turbo" -> flags.put("speech", true)
                "minimax-h3", "minimax-hailuo-2.3", "minimax-hailuo-2.3-fast", "minimax-hailuo-02" -> labels.put("视频生成")
                "music-3.0",
                "music-2.6" -> labels.put("音乐生成")
                else -> return null
            }
        else -> return null
    }
    return data
}

internal class ModelMetadata(val row: JSONObject) {
    val flags = row.optJSONObject("capabilities") ?: JSONObject()
    private val architecture = row.optJSONObject("architecture") ?: row.optJSONObject("modalities")
    private val inference = row.optJSONObject("inference_metadata")

    private fun modalities(field: String, fallback: String) =
        (row.optJSONArray(field)
                ?: flags.optJSONArray(field)
                ?: architecture?.optJSONArray(field)
                ?: inference?.optJSONArray(fallback))
            .values()
            ?.map(String::lowercase)

    val inputs = modalities("input_modalities", "request_modality")
    val outputs = modalities("output_modalities", "response_modality")
    private val features = row.optJSONObject("features")
    val functions =
        flags.flag("function_calling")
            ?: features?.optJSONObject("tools")?.flag("function_calling")
            ?: row.optJSONArray("supported_parameters").values()?.contains("tools")
            ?: row.optJSONArray("features").values()?.contains("function-calling")
    val efforts: List<String>?
        get() {
            val effort = flags.optJSONObject("effort")
            if (row.flag("supports_reasoning") == false || effort?.flag("supported") == false)
                return listOf("off")
            val order = listOf("off", "minimal", "low", "medium", "high", "xhigh", "max")
            val levels =
                (row.optJSONObject("effort")?.optJSONArray("supported_levels")
                        ?: flags.optJSONArray("reasoning_effort"))
                    .values()
                    ?.map { if (it == "none") "off" else it }
            return order
                .filter { level -> levels?.contains(level) ?: (effort?.flag(level) == true) }
                .takeIf { it.isNotEmpty() }
        }

    fun labels() = buildList {
        if (row.flag("supports_video_in") == true || inputs?.contains("video") == true) add("视频输入")
        if (
            row.optJSONArray("capabilities").values().orEmpty().any { it.equals("reasoning", true) } ||
                "reasoning" in row.optJSONArray("supported_parameters").values().orEmpty() ||
                row.flag("supports_reasoning") == true ||
                row.flag("thinking") == true ||
                flags.flag("thinking") == true ||
                efforts?.any { it != "off" } == true
        ) {
            add("推理")
        }
        if (flags.flag("pdf_input") == true) add("PDF 输入")
        if (flags.flag("structured_outputs") == true) add("结构化输出")
        if (outputs?.contains("video") == true) add("视频生成")
        if (inputs?.contains("audio") == true) add("音频输入")
        if (outputs?.contains("audio") == true) add("音频输出")
        if (flags.flag("classification") == true) add("分类")
        if ("generateContent" in row.optJSONArray("supportedGenerationMethods").values().orEmpty())
            add("内容生成")
        if (
            outputs?.contains("embeddings") == true ||
                outputs?.contains("embedding") == true ||
                "embedContent" in row.optJSONArray("supportedGenerationMethods").values().orEmpty()
        )
            add("向量嵌入")
    }
}

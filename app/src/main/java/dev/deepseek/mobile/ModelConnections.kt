package dev.deepseek.mobile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal enum class Operation(val field: String, val title: String, val method: String = "") {
    CHAT("chat", "文本对话"),
    TOOLS("tool_calling", "工具调用"),
    VISION("vision", "图片理解", "understand_image"),
    IMAGE("image_generation", "图片生成", "generate_image"),
    TRANSCRIBE("transcription", "语音转写", "transcribe_audio"),
    SPEAK("speech", "语音合成", "generate_audio");

    companion object {
        val tools = entries.filter { it.method.isNotEmpty() }
    }
}

internal data class ConnectedModel(
    val connection: CredentialInfo,
    val model: ApiModel,
    val support: Map<Operation, Boolean?>,
    val disabled: Set<Operation>,
    val visible: Boolean,
    val authorized: Boolean,
    val tier: Int,
    val contextKnown: Boolean,
    val moderation: Boolean = false,
    val labels: List<String> = emptyList(),
    val published: Long = 0,
) {
    val ref
        get() = connection.id + "::" + model.id

    val label
        get() = model.title + " · " + connection.name

    fun executor(op: Operation) =
        op.title +
            " · " +
            (if (connection.provider == ApiProvider.OPENAI) "OpenAI"
            else connection.provider.title.substringBefore(" · ")) +
            " · " +
            connection.name

    fun allows(op: Operation) = support[op] == true && op !in disabled

    val agent
        get() = allows(Operation.CHAT) && allows(Operation.TOOLS)
}

internal data class ConnectionPolicy(
    val models: List<ConnectedModel> = emptyList(),
    val routes: Map<Operation, List<String>> = emptyMap(),
    val orders: Map<Operation, List<String>> = emptyMap(),
) {
    private val defaultMainRefs by lazy { defaultChatOrder(models.filter { it.allows(Operation.CHAT) }).map { it.ref } }

    fun firstChat() = options(Operation.CHAT).firstOrNull { it.visible }

    fun main(id: String, connection: String): ConnectedModel? {
        val options = models.filter { it.model.id == id && it.allows(Operation.CHAT) }
        return if (connection.isNotEmpty()) options.find { it.connection.id == connection }
        else options.firstOrNull { it.visible } ?: options.firstOrNull()
    }

    fun options(op: Operation): List<ConnectedModel> {
        val eligible =
            models.filter { it.allows(op) && (op == Operation.CHAT || supportsProbe(it, op)) }.associateBy { it.ref }
        val defaults = if (op == Operation.CHAT) defaultMainRefs else eligible.keys
        return (orders[op].orEmpty() + routes[op].orEmpty() + defaults)
            .distinct()
            .mapNotNull(eligible::get)
    }

    fun targets(op: Operation) = options(op).filter { it.ref in routes[op].orEmpty() }

    fun targets(op: Operation, requested: String?): List<ConnectedModel> {
        val allowed = targets(op)
        if (requested == null) return allowed
        val matches = allowed.filter { it.ref == requested || it.model.id == requested }
        require(matches.size == 1) {
            if (matches.isEmpty()) "指定的模型未启用或不支持此操作"
            else "模型来自多个连接，请指定完整的连接和模型标识"
        }
        return matches
    }

    fun target(op: Operation) = targets(op).firstOrNull { it.connection.available() }

    fun requireTarget(op: Operation) =
        target(op) ?: error(op.title + "缺少可用的已启用模型，请前往设置 → Agent 行为 → 多模态模型默认调用")
}

// Only adapter profiles assign a strength tier. Unknown IDs never acquire Agent permissions
// implicitly.
private val tiers =
    mapOf(
        ApiModels.FLASH to 0,
        ApiModels.PRO to 2,
        "gpt-5.4-mini" to 0,
        "gpt-6.2-sol" to 1,
        "gpt-6.2-astra" to 2,
        "claude-haiku-4-5-20251001" to 0,
        "claude-sonnet-4-6" to 1,
        "claude-opus-4-8" to 2,
        "kimi-k3" to 1,
        "kimi-k3.1-pro" to 2,
        "grok-4.3" to 1,
        "grok-4.7" to 2,
    )

private fun serviceModels(provider: ApiProvider): Map<String, Operation> =
    when (provider) {
        ApiProvider.OPENAI ->
            mapOf(
                "gpt-image-2.6-flare" to Operation.IMAGE,
                "gpt-audio-1.5" to Operation.SPEAK,
                "gpt-transcribe" to Operation.TRANSCRIBE,
                "gpt-4o-transcribe" to Operation.TRANSCRIBE,
                "whisper-1" to Operation.TRANSCRIBE,
                "tts-1" to Operation.SPEAK,
                "tts-1-hd" to Operation.SPEAK,
                "gpt-4o-mini-tts" to Operation.SPEAK,
            )
        ApiProvider.GROK ->
            mapOf(
                "grok-imagine-image-2.0" to Operation.IMAGE,
                "grok-voice-transcribe-2.0" to Operation.TRANSCRIBE,
                "grok-tts" to Operation.SPEAK,
            )
        ApiProvider.DEEPSEEK -> mapOf("deepseek-tts" to Operation.SPEAK)
        else -> emptyMap()
    }

private fun JSONObject.child(key: String) = optJSONObject(key) ?: JSONObject().also { put(key, it) }

private fun JSONArray?.strings() = this?.let { (0 until length()).map(::optString) }

internal fun JSONObject.flag(field: String): Boolean? =
    when (val v = opt(field)) {
        is Boolean -> v
        is JSONObject -> v.opt("supported") as? Boolean
        else -> null
    }

internal fun connectedModels(
    key: CredentialInfo,
    doc: JSONObject,
    hidden: Set<String>,
): List<ConnectedModel> {
    val known = ApiModels.all.filter { it.provider == key.provider }.associateBy { it.id }
    val host = key.catalogHost()
    val service = serviceModels(key.provider)
    val inventory = doc.optJSONObject("inventory")?.optJSONArray(key.id)
    val records = inventory?.completionObjects()?.associateBy { it.optString("id") } ?: emptyMap()
    // Model-less speech endpoints are provider services and do not appear in /models.
    val ids =
        if (inventory == null) known.keys + service.keys
        else records.keys + service.keys.filter { it in setOf("deepseek-tts", "grok-tts") }
    return ids.filter { it.isNotBlank() && it.length <= 200 }
        .map { id ->
            val row = records[id] ?: JSONObject()
            val metadata = ModelMetadata(row)
            val flags = metadata.flags
            val documented = documentedModel(host, id)
            val official = documented?.optJSONObject("capabilities")
            val profile =
                known[id]
                    ?: if (
                        host == "api.deepseek.com" &&
                            id in setOf("deepseek-v4-flash", "deepseek-v4-flash-vision-exp")
                    )
                        known[ApiModels.FLASH]?.copy(id = id, title = id)
                    else null
            val dedicated = service[id]
            val displayName =
                sequenceOf("display_name", "displayName", "name")
                    .mapNotNull { row.opt(it) as? String }
                    .firstOrNull { it.isNotBlank() } ?: profile?.title ?: id
            val moderation =
                flags.flag("moderation")
                    ?: flags.flag("content_moderation")
                    ?: official?.flag("moderation")
                    ?: (key.provider == ApiProvider.OPENAI &&
                        id in
                            setOf(
                                "omni-moderation-latest",
                                "omni-moderation-2024-09-26",
                                "text-moderation-latest",
                                "text-moderation-stable",
                            ))
            val input = metadata.inputs
            val output = metadata.outputs
            val verified = doc.optJSONObject("verified")?.optJSONObject(key.id + "::" + id)
            val support =
                Operation.entries.associateWith { op ->
                    flags.flag(op.field)
                        ?: when (op) {
                            Operation.VISION ->
                                flags.flag("image_input")
                                    ?: row.flag("supports_image_in")
                                    ?: input?.let {
                                        "image" in it && (output == null || "text" in output)
                                    }
                            Operation.CHAT ->
                                flags.flag("text_generation")
                                    ?: flags.flag("completion_chat")
                                    ?: false.takeIf {
                                        row.optJSONArray("supportedGenerationMethods")
                                            .values()
                                            ?.contains("generateContent") == false
                                    }
                                    ?: true.takeIf {
                                        host == "api.anthropic.com" &&
                                            row.optString("type") == "model"
                                    }
                                    ?: true.takeIf {
                                        host in setOf("api.moonshot.cn", "api.moonshot.ai") &&
                                            row.has("supports_reasoning")
                                    }
                                    ?: output?.let {
                                        "text" in it &&
                                            dedicated == null &&
                                            (input == null || "text" in input)
                                    }
                            Operation.TOOLS -> metadata.functions
                            Operation.IMAGE -> output?.contains("image")
                            Operation.TRANSCRIBE ->
                                flags.flag("audio_transcription")
                                    ?: true.takeIf {
                                        host == "openrouter.ai" &&
                                            input == listOf("audio") &&
                                            output == listOf("text")
                                    }
                            Operation.SPEAK ->
                                flags.flag("text_to_speech")
                                    ?: true.takeIf {
                                        host == "openrouter.ai" &&
                                            input == listOf("text") &&
                                            output == listOf("audio")
                                    }
                        }
                        ?: verified?.flag(op.field)
                        ?: (if (
                            id == "gpt-audio-1.5" &&
                                dedicated == Operation.SPEAK &&
                                op == Operation.SPEAK
                        )
                            true
                        else official?.flag(op.field))
                        ?: if (profile != null)
                            when (op) {
                                Operation.CHAT,
                                Operation.TOOLS -> true
                                Operation.VISION -> profile.vision
                                else -> false
                            }
                        else if (moderation) false else dedicated?.let { it == op }
                }
            val p = doc.optJSONObject("choices")?.optJSONObject(key.id + "::" + id) ?: JSONObject()
            val disabled =
                Operation.entries.filterTo(mutableSetOf()) { op ->
                    val legacy =
                        when (op) {
                            Operation.IMAGE -> ApiCapability.IMAGE
                            Operation.SPEAK -> ApiCapability.SPEECH
                            else -> ApiCapability.CHAT
                        }
                    !p.optBoolean(op.field, legacy in key.capabilities)
                }
            val combined = listOf(
                row.optInt("context_window"), row.optInt("context_length"), row.optInt("max_context_length"),
                row.optJSONObject("model_info")?.optInt("context_window"),
                row.optJSONObject("top_provider")?.optInt("context_length"), row.optInt("max_model_len"),
            ).filterNotNull().firstOrNull { it > 0 }
            val inputLimit = listOf(row.optInt("max_input_tokens"), row.optInt("inputTokenLimit")).firstOrNull { it > 0 }
            val context = combined ?: inputLimit ?: documented?.optInt("context_window")?.takeIf { it > 0 } ?: profile?.context ?: 0
            val maxOutput = listOf(
                row.optInt("max_output_tokens"), row.optInt("outputTokenLimit"), row.optInt("max_completion_tokens"),
                row.optJSONObject("top_provider")?.optInt("max_completion_tokens"),
                row.optInt("max_tokens"), documented?.optInt("max_output_tokens"),
            ).filterNotNull().firstOrNull { it > 0 }
            val labels = (metadata.labels() + documented?.optJSONArray("labels").values().orEmpty() +
                row.optJSONArray("catalog_labels").values().orEmpty()).distinct()
            val efforts = metadata.efforts ?: documented?.let { ModelMetadata(it).efforts }
                ?: profile?.effort ?: listOf(if ("推理" in labels) "auto" else "off")
            val model =
                (profile
                        ?: ApiModel(
                            id,
                            displayName,
                            key.provider,
                            listOf("off"),
                            protocol =
                                if (documented?.optBoolean("responses") == true)
                                    CompletionProtocol.RESPONSES
                                else if (key.provider == ApiProvider.CLAUDE || documented?.optBoolean("messages") == true)
                                    CompletionProtocol.MESSAGES
                                else CompletionProtocol.CHAT,
                        ))
                    .copy(
                        title = displayName,
                        effort = efforts,
                        speeds = connectedModelSpeeds(key.provider, host, id, profile, documented),
                        context = context,
                        maxOutput = maxOutput,
                        inputOnlyWindow = combined == null && inputLimit != null,
                        chatMaxCompletionTokens = host == "api.openai.com" ||
                            "max_completion_tokens" in row.optJSONArray("supported_parameters").values().orEmpty(),
                        vision = support[Operation.VISION] == true && Operation.VISION !in disabled,
                    )
            ConnectedModel(
                key,
                model,
                support,
                disabled,
                p.optBoolean("visible", id !in hidden),
                p.optBoolean("worker"),
                tiers[id] ?: 1,
                context > 0,
                moderation,
                labels,
                row.optLong("created").takeIf { it > 0 }
                    ?: runCatching { java.time.Instant.parse(row.optString("created_at")).epochSecond }.getOrNull()
                    ?: runCatching { java.time.LocalDate.parse(row.optString("published_time").take(10)).toEpochDay() * 86400 }.getOrDefault(0L),
            )
        }
}

internal class ModelConnections(context: Context) {
    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)

    private fun doc() = JSONObject(prefs.getString("model-policy", "{}")!!)

    private fun save(d: JSONObject) {
        check(prefs.edit().putString("model-policy", d.toString()).commit())
    }

    private fun snapshot(keys: List<CredentialInfo>, d: JSONObject) =
        ConnectionPolicy(
            keys.flatMap {
                connectedModels(
                    it,
                    d,
                    if (d.has("version")) emptySet() else ExperienceSettings.hiddenModels,
                )
            },
            Operation.tools.associateWith { op ->
                d.optJSONObject("routes")?.optJSONArray(op.field).values()
                    ?: listOfNotNull(
                        d.optJSONObject("bindings")?.optString(op.field)?.takeUnless {
                            it.isBlank() || it == "off"
                        },
                    )
            },
            (Operation.tools + Operation.CHAT).associateWith {
                d.optJSONObject("order")?.optJSONArray(it.field).values().orEmpty()
            },
        )

    @Synchronized
    fun load(keys: List<CredentialInfo>): ConnectionPolicy {
        val d = doc()
        if (!d.has("version")) {
            val models = snapshot(keys, d).models
            models
                .filterNot { it.visible }
                .forEach { d.child("choices").child(it.ref).put("visible", false) }
            // The old UI always persisted Flash. Only a non-default selection is affirmative
            // evidence.
            AssistantState.sessions
                .map { it.childModel }
                .filter { it != ApiModels.FLASH }
                .distinct()
                .forEach { id ->
                    val candidates = models.filter { it.model.id == id && it.agent }
                    val selected =
                        candidates.find { it.connection.selected } ?: candidates.singleOrNull()
                    selected?.let { d.child("choices").child(it.ref).put("worker", true) }
                }
            for (op in listOf(Operation.IMAGE, Operation.SPEAK)) {
                val eligible = models.filter {
                    it.allows(op) &&
                        // These were the exact models used by the previous generation adapters.
                        it.model.id !in setOf("gpt-4o-mini-tts", "tts-1", "tts-1-hd")
                }
                eligible.singleOrNull()?.let { d.child("bindings").put(op.field, it.ref) }
            }
            d.put("version", 1)
            save(d)
        }
        if (d.optInt("version") < 2) {
            val old = snapshot(keys, d)
            old.routes.forEach { (op, refs) -> d.child("routes").put(op.field, JSONArray(refs)) }
            d.remove("bindings")
            d.remove("defaultMain")
            d.put("version", 2)
            save(d)
        }
        return snapshot(keys, d)
    }

    @Synchronized
    fun verified(ref: String, op: Operation) {
        val d = doc()
        d.child("verified").child(ref).put(op.field, true)
        save(d)
    }

    @Synchronized
    fun sync(connection: CredentialInfo, rows: JSONArray) {
        val d = doc()
        d.child("inventory").put(connection.id, rows)
        val field = Operation.CHAT.field
        val order = d.optJSONObject("order")?.optJSONArray(field).values().orEmpty()
        if (order.isNotEmpty()) {
            val saved = order.toSet()
            val added = connectedModels(connection, d, emptySet()).filter { it.allows(Operation.CHAT) && it.ref !in saved }
            if (added.isNotEmpty())
                d.child("order").put(field, JSONArray(defaultChatOrder(added).map { it.ref } + order))
        }
        save(d)
    }

    @Synchronized
    fun change(
        keys: List<CredentialInfo>,
        action: String,
        ref: String,
        field: String,
        enabled: Boolean,
        before: String = "",
    ) {
        val d = doc()
        val state = snapshot(keys, d)
        val row = state.models.find { it.ref == ref }
        when (action) {
            "binding" -> {
                val op = Operation.tools.single { it.field == field }
                require(
                    ref in setOf("", "off") || row?.allows(op) == true && supportsProbe(row, op),
                ) {
                    "该模型无法执行此操作"
                }
                d.child("routes")
                    .put(field, JSONArray(listOf(ref).filterNot { it in setOf("", "off") }))
            }
            "enableTarget",
            "moveTarget" -> {
                val op = (Operation.tools + Operation.CHAT).single { it.field == field }
                val options = state.options(op).map { it.ref }
                require(ref in options)
                if (action == "enableTarget") {
                    if (!d.child("order").has(field))
                        d.child("order").put(field, JSONArray(options))
                    val refs = state.routes[op].orEmpty() - ref
                    d.child("routes").put(field, JSONArray(if (enabled) refs + ref else refs))
                } else {
                    val order = (state.orders[op].orEmpty() + options).distinct().toMutableList()
                    require(before.isEmpty() || before in options)
                    if (before != ref) {
                        order.remove(ref)
                        order.add(if (before.isEmpty()) order.size else order.indexOf(before), ref)
                        d.child("order").put(field, JSONArray(order))
                    }
                }
            }
            "model" -> {
                requireNotNull(row)
                require(
                    !enabled ||
                        when (field) {
                            "worker" -> row.agent
                            "visible" -> row.support[Operation.CHAT] == true
                            else ->
                                row.support[Operation.entries.single { it.field == field }] == true
                        },
                ) {
                    "该模型尚未确认支持此能力"
                }
                d.child("choices").child(ref).put(field, enabled)
            }
            else -> error("未知的模型设置")
        }
        save(d)
    }
}

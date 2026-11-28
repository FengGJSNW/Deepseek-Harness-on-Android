package dev.deepseek.mobile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Explicit portable schema for chat-profiles-v1; never imports arbitrary preferences. */
internal object BackupChatProfiles {
    const val group = "chat-profiles-v1"
    private val id = Regex("[A-Za-z0-9_-]{1,256}")
    private val models = setOf("models.chat", "models.image", "models.stt", "models.tts")
    private val switches =
        setOf(
            "provider_settings.enable",
            "kb_enabled",
            "provider_settings.web_search",
            "provider_settings.display_reasoning_text",
            "provider_settings.streaming_response",
            "provider_settings.identifier",
            "provider_settings.group_name_display",
            "provider_settings.datetime_system_prompt",
            "provider_settings.sanitize_context_by_modalities",
            "provider_settings.image_compress_enabled",
            "platform_settings.segmented_reply.enable",
            "platform_settings.segmented_reply.only_llm_result",
            "provider_ltm_settings.group_icl_enable",
            "provider_ltm_settings.image_caption",
            "provider_ltm_settings.active_reply.enable",
            "extensions.poke.enabled",
        )
    private val texts =
        setOf(
            "provider_settings.image_caption_prompt",
            "provider_settings.default_personality",
            "personality.preview",
            "provider_settings.llm_compress_instruction",
            "provider_settings.llm_compress_provider_id",
            "provider_settings.wake_prefix",
            "platform_settings.segmented_reply.interval",
            "platform_settings.segmented_reply.regex",
            "platform_settings.segmented_reply.content_cleanup_rule",
        )
    private val numbers =
        mapOf(
            "provider_settings.request_max_retries" to 1.0..20.0,
            "kb_fusion_top_k" to 1.0..100.0,
            "kb_final_top_k" to 1.0..100.0,
            "provider_settings.max_context_length" to -1.0..100000.0,
            "provider_settings.dequeue_context_length" to 1.0..100000.0,
            "provider_settings.llm_compress_keep_recent_ratio" to 0.0..0.3,
            "provider_settings.fallback_max_context_tokens" to 1.0..10000000.0,
            "provider_settings.image_compress_options.max_size" to 1.0..16384.0,
            "provider_settings.image_compress_options.quality" to 1.0..100.0,
            "platform_settings.segmented_reply.words_count_threshold" to 1.0..100000.0,
            "provider_ltm_settings.group_message_max_cnt" to 1.0..100000.0,
            "extensions.poke.probability" to 0.0..100.0,
            "extensions.poke.cooldown" to 1.0..300.0,
        )
    private val selections =
        mapOf(
            "provider_settings.context_limit_reached_strategy" to setOf("llm_compress", "truncate"),
            "platform_settings.segmented_reply.interval_method" to setOf("random", "log"),
            "platform_settings.segmented_reply.split_mode" to setOf("regex"),
        )
    internal val valueKeys = switches + texts + numbers.keys + selections.keys + models + "kb_names"

    private fun keyAllowed(key: String) =
        key in setOf("profiles", "default", "active") ||
            key.startsWith("role.") && id.matches(key.removePrefix("role."))

    fun capture(context: Context): JSONObject {
        val source = context.getSharedPreferences(group, Context.MODE_PRIVATE).all
        val row = JSONObject()
        for (key in setOf("profiles", "default", "active") + source.keys.filter(::keyAllowed)) {
            row.put(key, source[key] ?: JSONObject.NULL)
        }
        return row.also(::validate)
    }

    fun validate(row: JSONObject) {
        require(
            row.keys().asSequence().all(::keyAllowed) &&
                row.has("profiles") &&
                row.has("default") &&
                row.has("active"),
        ) {
            "角色配置备份字段无效"
        }
        val rows = profiles(row)
        val ids = HashSet<String>()
        for (i in 0 until rows.length()) {
            val profile = rows.getJSONObject(i)
            require(
                profile.keys().asSequence().all {
                    it in setOf("id", "name", "description", "values", "modelGroups")
                },
            ) {
                "角色配置存在未知字段"
            }
            require(
                profile.get("id") is String &&
                    id.matches(profile.getString("id")) &&
                    ids.add(profile.getString("id")),
            ) {
                "角色配置标识无效或重复"
            }
            require(
                profile.get("name") is String && profile.getString("name").trim().length in 1..60,
            ) {
                "角色配置名称无效"
            }
            require(
                !profile.has("description") ||
                    profile.get("description") is String &&
                        profile.getString("description").length <= 300,
            ) {
                "角色配置说明无效"
            }
            val values = profile.getJSONObject("values")
            for (key in values.keys().asSequence()) validateValue(key, values.get(key))
            if (profile.has("modelGroups")) {
                val groups = profile.getJSONObject("modelGroups")
                require(
                    groups.keys().asSequence().all { it in models && groups.get(it) is Boolean },
                ) {
                    "角色模型分组无效"
                }
            }
        }
        if (ids.isEmpty()) ids.add("default")
        for (key in row.keys().asSequence()) {
            if (key == "profiles" || row.isNull(key)) continue
            require(row.get(key) is String && row.getString(key) in ids) { "角色配置引用不存在：$key" }
        }
    }

    /** Return a separate transport copy; rollback snapshots must retain their original bindings. */
    fun sanitize(row: JSONObject): JSONObject {
        validate(row)
        val result = JSONObject(row.toString())
        val profiles = profiles(result)
        if (profiles.length() == 0)
            profiles.put(
                JSONObject()
                    .put("id", "default")
                    .put("name", "默认配置")
                    .put("description", "")
                    .put("values", JSONObject()),
            )
        for (i in 0 until profiles.length()) {
            val profile = profiles.getJSONObject(i)
            val values = profile.getJSONObject("values")
            val groups = JSONObject()
            for (key in models) {
                values.put(key, JSONArray())
                groups.put(key, false)
            }
            profile.put("modelGroups", groups)
            values
                .put("provider_settings.llm_compress_provider_id", "")
                .put("kb_names", JSONArray())
                .put("kb_enabled", false)
                .put("provider_settings.enable", false)
                .put("provider_settings.web_search", false)
                .put("provider_ltm_settings.active_reply.enable", false)
        }
        result.put("profiles", profiles.toString())
        return result.also(::validate)
    }

    /** A group is a complete bounded snapshot; remove only its known keys, including role links. */
    fun apply(context: Context, row: JSONObject) {
        validate(row)
        val prefs = context.getSharedPreferences(group, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        prefs.all.keys.filter(::keyAllowed).forEach(edit::remove)
        for (key in row.keys().asSequence()) if (!row.isNull(key))
            edit.putString(key, row.getString(key))
        check(edit.commit()) { "角色配置写入失败" }
    }

    private fun profiles(row: JSONObject): JSONArray {
        if (row.isNull("profiles")) return JSONArray()
        val raw = row.get("profiles") as? String ?: error("角色配置必须是 JSON 文本")
        require(raw.toByteArray(Charsets.UTF_8).size <= 16 * 1024 * 1024) { "角色配置超过备份上限（16 MiB）" }
        val parser = JSONTokener(raw)
        val rows = parser.nextValue() as? JSONArray ?: error("角色配置列表格式无效")
        require(parser.nextClean() == 0.toChar() && rows.length() <= 100) { "角色配置数量或格式无效" }
        return rows
    }

    private fun validateValue(key: String, value: Any) {
        require(key in valueKeys) { "角色配置字段不在白名单：$key" }
        when (key) {
            in switches -> require(value is Boolean) { "角色配置开关类型无效：$key" }
            in texts -> require(value is String && value.length <= 8000) { "角色配置文本无效：$key" }
            in numbers -> {
                if (key == "provider_settings.fallback_max_context_tokens" && value == "") return
                require(value is Number || value is String) { "角色配置数字类型无效：$key" }
                val number = value.toString().toDoubleOrNull()
                require(
                    number != null &&
                        number.isFinite() &&
                        number in numbers.getValue(key) &&
                        (key == "provider_settings.llm_compress_keep_recent_ratio" ||
                            number % 1 == 0.0),
                ) {
                    "角色配置数字超出范围：$key"
                }
            }
            in selections ->
                require(value is String && value in selections.getValue(key)) { "角色配置选项无效：$key" }
            in models -> {
                require(value is JSONArray && value.length() <= 256) { "角色模型队列无效" }
                val ids = HashSet<String>()
                for (i in 0 until value.length()) {
                    val row = value.getJSONObject(i)
                    require(
                        row.keys().asSequence().toSet() == setOf("ref", "enabled") &&
                            row.get("ref") is String &&
                            row.getString("ref").length in 1..500 &&
                            ids.add(row.getString("ref")) &&
                            row.get("enabled") is Boolean,
                    ) {
                        "角色模型引用无效"
                    }
                }
            }
            "kb_names" ->
                require(
                    value is JSONArray &&
                        value.length() <= 128 &&
                        (0 until value.length()).all {
                            value.get(it) is String && value.getString(it).length <= 8000
                        },
                ) {
                    "角色知识库引用无效"
                }
        }
        when (key) {
            "platform_settings.segmented_reply.regex",
            "platform_settings.segmented_reply.content_cleanup_rule" -> {
                require((value as String).length <= 512) { "角色分段规则过长" }
                Regex(value)
            }
            "platform_settings.segmented_reply.interval" -> {
                val bounds = (value as String).split(',').map { it.trim().toDoubleOrNull() }
                require(
                    bounds.size == 2 &&
                        bounds.all { it != null && it.isFinite() && it in 0.0..30.0 } &&
                        bounds[0]!! <= bounds[1]!!,
                ) {
                    "角色分段间隔无效"
                }
            }
        }
    }
}

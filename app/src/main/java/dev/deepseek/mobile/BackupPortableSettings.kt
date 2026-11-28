package dev.deepseek.mobile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Portable preferences only. Device grants, credentials and outgoing queues never enter this
 * format.
 */
internal object BackupPortableSettings {
    const val includedDescription = "个人名称与简介、外观、字体、交互、鲸鲸短语、角色配置库和常用体验设置"
    const val excludedDescription = "不恢复密钥与密文、服务连接及模型绑定、语言覆盖、外部头像授权、ROOT/Shell 授权、保活授权或历史待发队列"

    private enum class Kind {
        TEXT,
        BOOLEAN,
        INTEGER,
        FLOAT,
        STRINGS,
    }

    private data class Field(
        val kind: Kind,
        val min: Double = 0.0,
        val max: Double = 16384.0,
        val values: Set<String>? = null,
    )

    private fun text(vararg values: String) =
        Field(Kind.TEXT, values = values.toSet().takeIf { it.isNotEmpty() })

    private fun number(min: Double, max: Double, integer: Boolean = false) =
        Field(if (integer) Kind.INTEGER else Kind.FLOAT, min, max)

    private val boolean = Field(Kind.BOOLEAN)
    private val groups =
        linkedMapOf(
            "settings-profile" to
                linkedMapOf(
                    "name" to text(),
                    "description" to text(),
                    "start" to text("", "work", "chat"),
                    "lastMode" to text("", "work", "chat"),
                    "accent" to text("蓝", "红", "橙", "黄", "绿", "青", "紫", "粉"),
                    "background" to text("纯色", "流体渐变"),
                    "predictions" to boolean,
                    "quick" to boolean,
                ),
            "experience-v1" to
                linkedMapOf(
                    "reasoning" to text(),
                    "hiddenModels" to Field(Kind.STRINGS),
                    "browserMode" to text("local", "official", "both", "blocked"),
                    "browser" to boolean,
                    "agents" to number(1.0, 8.0, true),
                    "memoryEnabled" to boolean,
                    "textScale" to number(.85, 1.3),
                    "lineSpacing" to number(1.2, 1.9),
                    "taskNavigation" to boolean,
                    "hapticsEnabled" to boolean,
                    "liquidGlassEnabled" to boolean,
                    "glassTransparency" to number(0.0, 1.0),
                    "glassHighlight" to number(0.0, 1.0),
                    "gaussianGlassBlur" to number(0.0, 24.0),
                    "liquidGlassBlur" to number(0.0, 24.0),
                    "keepTasksAwake" to boolean,
                    "petMovement" to number(8.0, 64.0),
                    "petDamping" to number(.25, 1.0),
                    "petInterval" to number(400.0, 1800.0, true),
                    "petRate" to number(.5, 2.0),
                    "petPressUnits" to number(0.0, 30.0, true),
                    "phrases" to text(),
                ),
            "font-settings-v080" to
                linkedMapOf(
                    "preset" to text("default", "system", "mono", "anthropic", "other"),
                    "other" to text(),
                    "scale" to number(.85, 1.35),
                    "weight" to number(300.0, 700.0, true),
                    "italic" to boolean,
                    "ligatures" to boolean,
                ),
        )

    /** Missing keys are explicit nulls so the same snapshot can undo a partly committed restore. */
    fun capture(context: Context): JSONObject {
        val values = JSONObject()
        for ((name, fields) in groups) {
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
            val row = JSONObject()
            for (key in fields.keys) {
                val value = prefs[key]
                row.put(
                    key,
                    if (value is Set<*>) JSONArray(value.toList()) else value ?: JSONObject.NULL,
                )
            }
            values.put(name, row)
        }
        values.put(BackupChatProfiles.group, BackupChatProfiles.capture(context))
        return JSONObject().put("version", 1).put("groups", values).also(::validate)
    }

    fun validate(value: JSONObject) {
        require(value.keys().asSequence().toSet() == setOf("version", "groups")) { "便携设置格式无效" }
        require(value.get("version") is Number && value.get("version").toString() == "1") {
            "不支持此设置格式版本"
        }
        val values = value.getJSONObject("groups")
        for (name in values.keys().asSequence().toList()) {
            if (name == BackupChatProfiles.group) {
                BackupChatProfiles.validate(values.getJSONObject(name))
                continue
            }
            val fields = requireNotNull(groups[name]) { "不允许恢复此设置范围：$name" }
            val row = values.getJSONObject(name)
            for (key in row.keys().asSequence().toList()) {
                val field = requireNotNull(fields[key]) { "不允许恢复此设置：$key" }
                val raw = row.get(key)
                if (raw === JSONObject.NULL) continue
                val valid =
                    when (field.kind) {
                        Kind.TEXT ->
                            raw is String &&
                                (if (key == "phrases")
                                    raw.toByteArray(Charsets.UTF_8).size <= 4 * 1024 * 1024
                                else raw.length <= 16384) &&
                                (field.values == null || raw in field.values)
                        Kind.BOOLEAN -> raw is Boolean
                        Kind.INTEGER,
                        Kind.FLOAT ->
                            raw is Number &&
                                raw.toDouble().isFinite() &&
                                raw.toDouble() >= field.min - .000001 &&
                                raw.toDouble() <= field.max + .000001 &&
                                (field.kind != Kind.INTEGER ||
                                    raw.toDouble() == raw.toInt().toDouble())
                        Kind.STRINGS ->
                            raw is JSONArray &&
                                raw.length() <= 1024 &&
                                (0 until raw.length()).all {
                                    raw.get(it) is String && raw.getString(it).length <= 256
                                }
                    }
                require(valid) {
                    if (key == "phrases") "鲸鲸短语格式无效或超过备份上限（4 MiB）" else "设置值无效：$name/$key"
                }
                if (key == "phrases") validatePhrases(JSONArray(raw as String))
            }
        }
    }

    /** Produce a transport copy without altering the exact local rollback snapshot. */
    fun sanitizeForImport(value: JSONObject): JSONObject {
        validate(value)
        val copy = JSONObject(value.toString())
        val groups = copy.getJSONObject("groups")
        if (groups.has(BackupChatProfiles.group)) {
            groups.put(
                BackupChatProfiles.group,
                BackupChatProfiles.sanitize(groups.getJSONObject(BackupChatProfiles.group)),
            )
        }
        return copy.also(::validate)
    }

    private fun validatePhrases(values: JSONArray) {
        require(values.length() <= 4096) { "鲸鲸短语超过备份上限（4096 条）" }
        val ids = HashSet<String>()
        for (i in 0 until values.length()) {
            val row = values.getJSONObject(i)
            require(
                row.get("id") is String &&
                    row.getString("id").isNotBlank() &&
                    ids.add(row.getString("id")) &&
                    row.get("text") is String,
            ) {
                "鲸鲸短语格式无效"
            }
            for ((key, limit) in
                mapOf("id" to 256, "text" to 2000, "condition" to 300, "sticker" to 256)) {
                require(
                    !row.has(key) || row.get(key) is String && row.getString(key).length <= limit,
                ) {
                    "鲸鲸短语字段无效或超过界面上限：$key"
                }
            }
        }
    }

    /** Legacy experience.json is partial: missing preferences retain their current device value. */
    fun legacy(value: JSONObject): JSONObject {
        val row = JSONObject()
        val names =
            mapOf(
                "phrases" to "phrases",
                "textScale" to "textScale",
                "lineSpacing" to "lineSpacing",
                "taskNavigation" to "taskNavigation",
                "reasoning" to "reasoning",
                "browser" to "browser",
                "memoryEnabled" to "memoryEnabled",
                "maxAgents" to "agents",
            )
        for ((old, key) in names) {
            if (!value.has(old)) continue
            val raw = value.get(old)
            if (old == "phrases") {
                require(raw is JSONArray) { "旧备份短语格式无效" }
                row.put(key, raw.toString())
            } else row.put(key, raw)
        }
        if (value.has("browser")) {
            require(value.get("browser") is Boolean) { "旧备份联网设置格式无效" }
            row.put("browserMode", if (value.getBoolean("browser")) "local" else "blocked")
        }
        return JSONObject()
            .put("version", 1)
            .put("groups", JSONObject().put("experience-v1", row))
            .also(::validate)
    }

    /**
     * Caller journals capture() first and rolls it back if any commit fails. Does not reload UI.
     */
    fun apply(context: Context, value: JSONObject) {
        validate(value)
        val values = value.getJSONObject("groups")
        for (name in values.keys().asSequence().toList()) {
            if (name == BackupChatProfiles.group) {
                BackupChatProfiles.apply(context, values.getJSONObject(name))
                continue
            }
            val edit = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            val row = values.getJSONObject(name)
            for (key in row.keys().asSequence().toList()) {
                val raw = row.get(key)
                if (raw === JSONObject.NULL) edit.remove(key)
                else
                    when (groups.getValue(name).getValue(key).kind) {
                        Kind.TEXT -> edit.putString(key, raw as String)
                        Kind.BOOLEAN -> edit.putBoolean(key, raw as Boolean)
                        Kind.INTEGER -> edit.putInt(key, (raw as Number).toInt())
                        Kind.FLOAT -> edit.putFloat(key, (raw as Number).toFloat())
                        Kind.STRINGS ->
                            edit.putStringSet(
                                key,
                                (0 until (raw as JSONArray).length())
                                    .map { raw.getString(it) }
                                    .toSet(),
                            )
                    }
            }
            check(edit.commit()) { "设置写入失败：$name" }
        }
    }

    /** Main-thread in-memory refresh; no locale changes, permission requests or network work. */
    fun reload(context: Context, value: JSONObject) {
        validate(value)
        val values = value.getJSONObject("groups")
        if (values.has("settings-profile")) SettingsPreferences.load(context)
        if (values.has("experience-v1")) ExperienceSettings.initialize(context)
        if (values.has("font-settings-v080")) {
            FontSettings.initialize(context)
            val p = context.getSharedPreferences("font-settings-v080", Context.MODE_PRIVATE)
            FontSettings.preset = FontPreset.of(p.getString("preset", null).orEmpty())
            FontSettings.otherFamily = p.getString("other", "serif").orEmpty()
            FontSettings.scale =
                p.getFloat("scale", ExperienceSettings.textScale).coerceIn(.85f, 1.35f)
            FontSettings.weight = p.getInt("weight", 400).coerceIn(300, 700)
            FontSettings.italic = p.getBoolean("italic", false)
            FontSettings.ligatures = p.getBoolean("ligatures", true)
            FontSettings.changed()
        }
    }
}

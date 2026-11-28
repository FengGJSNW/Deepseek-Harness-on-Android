package dev.deepseek.mobile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal val profileOperations =
    mapOf(
        "models.chat" to Operation.CHAT,
        "models.image" to Operation.VISION,
        "models.stt" to Operation.TRANSCRIBE,
        "models.tts" to Operation.SPEAK,
    )

internal class ChatProfiles(context: Context) {
    private val prefs = context.getSharedPreferences("chat-profiles-v1", 0)
    val groups =
        JSONArray(
                context.assets.open("chat-profile-fields.json").bufferedReader().use {
                    it.readText()
                },
            )
            .completionObjects()
    val fields = groups.flatMap { it.items("fields") }.associateBy { it.getString("key") }

    fun all(): List<JSONObject> =
        JSONArray(prefs.getString("profiles", null) ?: "[]").completionObjects().ifEmpty {
            listOf(newProfile("默认配置").put("id", "default"))
        }

    fun defaultId() = prefs.getString("default", "default").orEmpty()

    fun currentId() = prefs.getString("active", defaultId()).orEmpty()

    fun active(role: String = ""): JSONObject {
        val id = if (role.isEmpty()) currentId() else prefs.getString("role.$role", defaultId())
        val list = all()
        return list.firstOrNull { it.getString("id") == id } ?: list.first()
    }

    fun select(id: String) = prefs.edit().putString("active", id).apply()

    fun setDefault(id: String) = prefs.edit().putString("default", id).apply()

    fun assign(role: String, id: String?) = prefs.edit().putString("role.$role", id).apply()

    fun assignment(role: String) = prefs.getString("role.$role", null)

    fun newProfile(name: String) =
        chatJson("id" to chatId(), "name" to name, "description" to "", "values" to JSONObject())

    fun value(p: JSONObject, key: String): Any =
        p.getJSONObject("values").opt(key) ?: fields.getValue(key).get("value")

    fun text(p: JSONObject, key: String) = value(p, key).toString()

    fun enabled(p: JSONObject, key: String) = value(p, key) == true

    fun update(p: JSONObject, key: String, value: Any) {
        p.getJSONObject("values").put(key, checked(fields.getValue(key), value))
        save(p)
    }

    fun save(p: JSONObject) {
        require(p.getString("name").trim().length in 1..60) { "名称须为 1～60 个字符" }
        val list = all().toMutableList()
        val i = list.indexOfFirst { it.getString("id") == p.getString("id") }
        if (i < 0) {
            require(list.size < 100) { "配置文件已达上限" }
            list.add(p)
        } else list[i] = p
        prefs.edit().putString("profiles", JSONArray(list).toString()).apply()
    }

    fun remove(id: String) {
        val list = all().filter { it.getString("id") != id }
        require(list.isNotEmpty()) { "请至少保留一个配置文件" }
        val next = defaultId().takeIf { it != id } ?: list.first().getString("id")
        val editor =
            prefs
                .edit()
                .putString("profiles", JSONArray(list).toString())
                .putString("default", next)
        if (currentId() == id) editor.putString("active", next)
        prefs.all
            .filter { it.key.startsWith("role.") && it.value == id }
            .keys
            .forEach(editor::remove)
        editor.apply()
    }

    fun export(p: JSONObject) =
        chatJson("format" to "dsha-chat-profile", "version" to 1, "profile" to p).toString(2)

    fun import(text: String): JSONObject {
        val root = JSONObject(text)
        require(root.getString("format") == "dsha-chat-profile" && root.getInt("version") == 1) {
            "不支持的配置格式"
        }
        val raw = root.getJSONObject("profile")
        val p =
            newProfile(raw.getString("name").trim())
                .put("description", raw.optString("description").take(300))
        raw.optJSONObject("modelGroups")?.let { groups ->
            val clean = JSONObject()
            for (key in profileOperations.keys) if (groups.has(key)) {
                require(groups.get(key) is Boolean)
                clean.put(key, groups.getBoolean(key))
            }
            p.put("modelGroups", clean)
        }
        val values = raw.getJSONObject("values")
        for (key in values.keys()) fields[key]?.let {
            p.getJSONObject("values").put(key, checked(it, values.get(key)))
        }
        save(p)
        return p
    }

    private fun checked(f: JSONObject, v: Any): Any {
        when (f.getString("key")) {
            "platform_settings.segmented_reply.regex",
            "platform_settings.segmented_reply.content_cleanup_rule" -> {
                require(v is String && v.length <= 512)
                Regex(v)
            }
            "platform_settings.segmented_reply.interval" -> {
                val bounds = v.toString().split(",").map { it.trim().toDouble() }
                require(
                    bounds.size == 2 &&
                        bounds.first() in 0.0..30.0 &&
                        bounds.last() in bounds.first()..30.0,
                ) {
                    "间隔格式为最小秒数,最大秒数（0～30）"
                }
            }
        }
        when (f.getString("type")) {
            "switch" -> require(v is Boolean)
            "models" -> {
                require(v is JSONArray && v.length() <= 256)
                val seen = mutableSetOf<String>()
                for (i in 0 until v.length()) {
                    val row = v.getJSONObject(i)
                    require(
                        row.getString("ref").length in 1..500 &&
                            seen.add(row.getString("ref")) &&
                            row.get("enabled") is Boolean,
                    )
                }
            }
            "knowledge" ->
                require(
                    v is JSONArray &&
                        v.length() <= 128 &&
                        (0 until v.length()).all { v.get(it) is String },
                )
            "number" -> {
                if (v.toString().isBlank() && f.optString("value").isBlank()) return ""
                val n = v.toString().toDoubleOrNull()
                require(
                    n != null &&
                        n.isFinite() &&
                        n in f.optDouble("min", 0.0)..f.optDouble("max", 10000000.0),
                ) {
                    "数值超出范围"
                }
                if (f.optDouble("step", 1.0) >= 1.0) {
                    require(n % 1.0 == 0.0)
                    return n.toInt()
                }
                return n
            }
            "select" ->
                require(
                    f.getJSONArray("options").let { opts ->
                        (0 until opts.length()).any { opts.getJSONArray(it).getString(0) == v }
                    },
                )
            else -> require(v is String && v.length <= 8000)
        }
        return v
    }
}

internal fun profileQueue(p: JSONObject, key: String): List<String>? =
    if (p.optJSONObject("modelGroups")?.optBoolean(key, true) == false) emptyList()
    else
        p.getJSONObject("values")
            .optJSONArray(key)
            ?.completionObjects()
            ?.filter { it.getBoolean("enabled") }
            ?.map { it.getString("ref") }

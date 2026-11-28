package dev.deepseek.mobile

import android.content.SharedPreferences
import org.json.JSONObject

/** Private rollback data only. This format must never enter an export or the portable settings. */
internal object BackupOutboxSnapshot {
    const val PREFERENCES = "role-chat-client"

    fun capture(preferences: SharedPreferences): JSONObject {
        val entries = JSONObject()
        for ((key, value) in preferences.all) {
            if (!key.startsWith("out.")) continue
            check(value is String) { "待发队列存在非文本记录，无法安全准备恢复" }
            // Do not parse/reserialize the message: failed/unknown and unrecognized fields survive.
            entries.put(key, value)
        }
        return JSONObject().put("version", 1).put("entries", entries).also { validate(it) }
    }

    fun validate(snapshot: JSONObject): Map<String, String> {
        check(
            snapshot.keys().asSequence().toSet() == setOf("version", "entries") &&
                snapshot.get("version") == 1,
        ) {
            "待发队列回退记录格式无效"
        }
        val entries = snapshot.getJSONObject("entries")
        check(entries.length() <= BackupArchiveLimits().maxEntries) { "待发队列回退记录过多" }
        return entries.keys().asSequence().associateWith { key ->
            check(key.startsWith("out.") && key.length <= 4096) { "待发队列回退键无效" }
            entries.get(key) as? String ?: error("待发队列回退值无效")
        }
    }

    fun restore(preferences: SharedPreferences, snapshot: JSONObject) {
        val entries = validate(snapshot)
        val editor = preferences.edit()
        // Preserve drafts, caches, connection selections and all other local preference keys.
        preferences.all.keys.filter { it.startsWith("out.") }.forEach { editor.remove(it) }
        entries.forEach { (key, raw) -> editor.putString(key, raw) }
        // A false commit may already have changed memory. The caller retains the journal/snapshot
        // and keeps startup gated; the next attempt reapplies the same exact original key set.
        check(editor.commit()) { "待发队列回退写入失败，已保留原始回退记录" }
    }
}

package dev.deepseek.mobile

import org.json.JSONObject

/** Resolve against the service's configuration store, never against the UI's local persona list. */
internal fun createConfiguredRole(
    store: ChatDatabase,
    profiles: ChatProfiles,
    payload: JSONObject,
): JSONObject {
    val id = payload.getString("config")
    val profile =
        requireNotNull(profiles.all().firstOrNull { it.getString("id") == id }) {
            "所选配置已删除，请重新选择"
        }
    val persona = profiles.text(profile, "provider_settings.default_personality")
    val data = JSONObject(payload.toString()).put("template", persona).put("external", false)
    val result = store.tx { store.edit("role", data) }
    profiles.assign(result.getString("id"), id)
    return result
}

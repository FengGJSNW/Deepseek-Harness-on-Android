package dev.deepseek.mobile

import android.content.Context
import org.json.JSONObject

/**
 * Backend fixtures keep the UI test focused on selecting a configuration and registering identity.
 */
internal fun roleConfigurationFixture(
    context: Context,
    name: String,
    opening: String,
    model: String? = null,
): JSONObject {
    val store = NativeChatService.get(context).store
    val persona = store.tx {
        store.edit(
            "template",
            chatJson(
                "name" to name,
                "opening" to opening,
                "prompt" to "你是星海列车上的乘务员。",
                "model" to model.orEmpty(),
            ),
        )
    }
    val profiles = ChatProfiles(context)
    val profile = profiles.newProfile(name)
    profiles.update(profile, "provider_settings.default_personality", persona.getString("id"))
    return profile
}

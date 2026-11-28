package dev.deepseek.mobile

import org.json.JSONObject

// Exact IDs from the Fast pricing table and Ultrafast guide, checked 2026-11-28.
// https://developers.openai.com/api/docs/pricing?latest-pricing=fast
// https://developers.openai.com/api/docs/guides/ultrafast-mode
private val openAiUltrafastModels =
    setOf("gpt-6.2-astra", "gpt-6.2-sol", "gpt-6-astra", "gpt-6.1-sol")

private val openAiFastModels =
    setOf(
        "gpt-6.1-terra",
        "gpt-6-luna",
        "gpt-6-sol",
        "gpt-5.6-sol",
        "gpt-5.6-terra",
        "gpt-5.6-luna",
        "gpt-5.5",
        "gpt-5.4",
        "gpt-5.4-mini",
        "gpt-5.2",
        "gpt-5.1",
        "gpt-5",
        "gpt-5-mini",
        "gpt-4.1",
        "gpt-4.1-mini",
        "gpt-4o",
        "gpt-4o-mini",
        "o3",
    )

private val modelSnapshotSuffix = Regex("-[0-9]{4}-[0-9]{2}-[0-9]{2}$")

/** Keep existing profiles; fill missing tiers only for documented official Responses models. */
internal fun connectedModelSpeeds(
    provider: ApiProvider,
    host: String,
    id: String,
    profile: ApiModel?,
    documented: JSONObject?,
): List<ApiSpeed> {
    profile?.let {
        return it.speeds
    }
    if (
        provider != ApiProvider.OPENAI ||
            host != "api.openai.com" ||
            documented?.optBoolean("responses") != true
    )
        return listOf(ApiSpeed.STANDARD)
    val canonical = id.replace(modelSnapshotSuffix, "")
    return when (canonical) {
        in openAiUltrafastModels -> ApiSpeed.entries.toList()
        in openAiFastModels -> listOf(ApiSpeed.STANDARD, ApiSpeed.FAST)
        else -> listOf(ApiSpeed.STANDARD)
    }
}

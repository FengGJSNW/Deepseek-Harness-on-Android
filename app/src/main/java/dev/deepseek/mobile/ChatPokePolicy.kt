package dev.deepseek.mobile

import kotlin.random.Random
import org.json.JSONObject

internal class ChatPokePolicy {
    private val last = mutableMapOf<Pair<String, String>, Long>()

    @Synchronized
    fun respond(
        room: String,
        role: String,
        parts: List<JSONObject>,
        enabled: Boolean,
        probability: Int,
        cooldown: Int,
        now: Long = android.os.SystemClock.elapsedRealtime(),
        random: Int = Random.nextInt(100),
    ): Boolean {
        if (
            !enabled ||
                parts.isEmpty() ||
                parts.any { it.optString("type") != "poke" || it.optString("id") != role }
        )
            return false
        val key = room to role
        val previous = last[key]
        if (previous != null && now - previous < cooldown.coerceIn(1, 300) * 1000L) return false
        if (random !in 0 until probability.coerceIn(0, 100)) return false
        last[key] = now
        return true
    }
}

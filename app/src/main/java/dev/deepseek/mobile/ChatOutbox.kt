package dev.deepseek.mobile

import android.content.SharedPreferences
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class ChatOutboxResult(
    val message: String,
    val done: Boolean = false,
    val draftConflict: String? = null,
)

internal data class ChatOutboxAttempt(val key: String, val token: String, val request: JSONObject)

/** The existing preference outbox, with atomic claim/cancel and immutable wire IDs. */
internal class ChatOutbox(private val prefs: SharedPreferences) {
    private val gate
        get() = ChatMaintenanceGate.shared

    private fun <T> locked(block: () -> T): T = gate.operation { synchronized(lock, block) }

    private fun key(service: String, id: String) = "out.$service.$id"

    private fun read(key: String): JSONObject? = prefs.getString(key, null)?.let(::JSONObject)

    /**
     * commit(false) may still change SharedPreferences' in-memory map. Restore it before unlock.
     */
    private fun persist(keys: List<String>, update: (SharedPreferences.Editor) -> Unit) {
        val before = keys.associateWith { prefs.getString(it, null) }
        val editor = prefs.edit()
        update(editor)
        if (!editor.commit()) {
            val rollback = prefs.edit()
            before.forEach { (key, value) ->
                if (value == null) rollback.remove(key) else rollback.putString(key, value)
            }
            blocked.addAll(keys.filter { it.startsWith("out.") })
            rollback.commit()
            blocked.removeAll(keys.filter { prefs.getString(it, null) == null }.toSet())
            error("本机保存失败；已恢复内存内容并暂停相关自动发送，请核对后重试")
        }
    }

    private fun save(key: String, request: JSONObject) =
        persist(listOf(key)) { it.putString(key, request.toString()) }

    private fun phase(request: JSONObject): String =
        request.optString("_delivery").ifBlank {
            // Old clients didn't persist whether a transport had already started.
            if (request.has("error")) "held" else "unknown"
        }

    fun enqueue(service: String, request: JSONObject, clearDraft: Boolean) = locked {
        val room = request.getString("room")
        val outKey = key(service, request.getString("id"))
        val keys = mutableListOf(outKey)
        if (clearDraft) keys += listOf("draft.$service.$room", "parts.$service.$room")
        persist(keys) { editor ->
            editor.putString(
                outKey,
                JSONObject(request.toString()).put("_delivery", "queued").toString(),
            )
            if (clearDraft) editor.remove("draft.$service.$room").remove("parts.$service.$room")
        }
    }

    fun compose(service: String, room: String, text: String, parts: List<JSONObject>) = locked {
        // In-memory writes are synchronous under the same CAS lock; disk writes stay off typing.
        // Maintenance flushes SharedPreferences in checkpoint/close before copying any data.
        prefs
            .edit()
            .putString("draft.$service.$room", text)
            .putString("parts.$service.$room", JSONArray(parts).toString())
            .apply()
    }

    /**
     * Delete one room's local pending state under the same lock as receipt handling and drafting.
     * This does not retract an in-flight message from the remote service.
     */
    fun clearRoom(serviceId: String, roomId: String) = locked {
        val pending =
            prefs.all.entries
                .filter { (name, raw) ->
                    name.startsWith("out.$serviceId.") &&
                        runCatching {
                                val request = JSONObject(raw.toString())
                                request.optString("room") == roomId &&
                                    name == key(serviceId, request.getString("id"))
                            }
                            .getOrDefault(false)
                }
                .map { it.key }
        val keys = pending + listOf("draft.$serviceId.$roomId", "parts.$serviceId.$roomId")
        persist(keys) { editor -> keys.forEach(editor::remove) }
        // Only invalidate receipts after a durable delete. On failure persist restores the draft
        // and pending records, blocks automatic retries, and still allows genuine success receipts.
        pending.forEach { active.remove(it) }
        blocked.removeAll(pending.toSet())
        Unit
    }

    /** Read only this preference store; a damaged record must never make export appear idle. */
    fun hasPendingDelivery(): Boolean = locked {
        prefs.all.any { (key, raw) ->
            if (!key.startsWith("out.")) false
            else {
                val request = JSONObject(checkNotNull(raw as? String) { "待发记录格式异常，请先检查" })
                val delivery = phase(request)
                check(
                    request.opt("id") is String &&
                        request.getString("id").isNotBlank() &&
                        request.opt("room") is String &&
                        request.getString("room").isNotBlank() &&
                        delivery in setOf("queued", "unknown", "sending", "held", "failed"),
                ) {
                    "待发记录状态异常，请先检查"
                }
                val token = active[key]
                token != null && token == request.optString("_attempt") ||
                    key !in blocked &&
                        !request.optBoolean("_paused") &&
                        delivery in setOf("queued", "unknown", "sending")
            }
        }
    }

    fun queuedKeys(service: String): List<String> = locked {
        prefs.all
            .filterKeys { it.startsWith("out.$service.") }
            .entries
            .sortedBy {
                runCatching { JSONObject(it.value.toString()).optLong("stamp") }.getOrDefault(0)
            }
            .map { it.key }
    }

    fun claim(key: String, serverId: String): ChatOutboxAttempt? = locked {
        val request = read(key) ?: return@locked null
        if (
            key in active ||
                key in blocked ||
                request.optBoolean("_paused") ||
                phase(request) in setOf("failed", "held")
        )
            return@locked null
        if (request.optString("service").isNotBlank() && request.optString("service") != serverId) {
            request.put("_delivery", "held").put("_paused", true).put("error", "待发消息所属服务已改变，请核对原服务")
            save(key, request)
            return@locked null
        }
        val token = UUID.randomUUID().toString()
        request
            .put("_uncertain", phase(request) != "queued")
            .put("_delivery", "sending")
            .put("_attempt", token)
            .put("service", serverId)
        request.remove("error")
        save(key, request)
        active[key] = token
        val wire = JSONObject(request.toString())
        wire
            .keys()
            .asSequence()
            .toList()
            .filter { it.startsWith("_") || it == "error" }
            .forEach(wire::remove)
        ChatOutboxAttempt(key, token, wire)
    }

    /** Called in the same maintenance operation as transport, including its failure cleanup. */
    fun finish(
        attempt: ChatOutboxAttempt,
        accepted: Boolean,
        rejected: Boolean = false,
        error: String = "",
    ) = locked {
        if (active[attempt.key] != attempt.token) return@locked
        try {
            val current = read(attempt.key) ?: return@locked
            if (current.optString("_attempt") != attempt.token) return@locked
            if (accepted) {
                persist(listOf(attempt.key)) { it.remove(attempt.key) }
                blocked.remove(attempt.key)
            } else {
                val uncertain = !rejected || current.optBoolean("_uncertain")
                current
                    .put("_uncertain", uncertain)
                    .put(
                        "_delivery",
                        if (!uncertain) "failed"
                        else if (rejected || current.optBoolean("_paused")) "held" else "unknown",
                    )
                current.put("error", error.ifBlank { "未收到发送回执；远端可能已收到" })
                save(attempt.key, current)
            }
        } finally {
            active.remove(attempt.key)
        }
    }

    fun snapshot(service: String, room: String): List<JSONObject> = locked {
        queuedKeys(service).mapNotNull { k ->
            val request = read(k) ?: return@mapNotNull null
            if (request.optString("room") != room) return@mapNotNull null
            val current = phase(request)
            val status =
                when {
                    k in active -> "sending"
                    k in blocked || request.optBoolean("_paused") || current == "held" ->
                        "send_held"
                    current == "queued" -> "waiting"
                    current == "failed" -> "send_failed"
                    else -> "send_unknown"
                }
            request
                .put("author", "user")
                .put("seq", 0)
                .put("outbox", true)
                .put("status", status)
                .put(
                    "can_restore_draft",
                    k !in active &&
                        current in setOf("queued", "failed") &&
                        !request.optBoolean("_uncertain"),
                )
        }
    }

    private fun owned(service: String, room: String, id: String): Pair<String, JSONObject>? {
        val k = key(service, id)
        val request = read(k) ?: return null
        check(request.getString("room") == room) { "待发消息会话已改变" }
        return k to request
    }

    fun cancel(service: String, room: String, id: String): ChatOutboxResult = locked {
        val (k, request) =
            owned(service, room, id) ?: return@locked ChatOutboxResult("待发记录已结束，请查看会话消息")
        if (k in active) {
            request.put("_paused", true)
            save(k, request)
            return@locked ChatOutboxResult("已停止后续重试；当前请求已在途，仍等待回执，不代表远端撤回", true)
        }
        val neverAccepted =
            phase(request) in setOf("queued", "failed") && !request.optBoolean("_uncertain")
        persist(listOf(k)) { it.remove(k) }
        blocked.remove(k)
        ChatOutboxResult(
            if (neverAccepted) "已取消，消息没有发送成功" else "已停止重试并移除本地待发记录；远端可能已收到，这不是撤回",
            true,
        )
    }

    fun retry(service: String, room: String, id: String): ChatOutboxResult = locked {
        val (k, request) = owned(service, room, id) ?: return@locked ChatOutboxResult("待发记录已结束")
        if (k in active) return@locked ChatOutboxResult("请求仍在途中，请等待本次回执")
        val safe = phase(request) in setOf("queued", "failed") && !request.optBoolean("_uncertain")
        request.put("_paused", false).put("_delivery", if (safe) "queued" else "unknown")
        request.remove("error")
        save(k, request)
        blocked.remove(k)
        ChatOutboxResult("将使用原消息 ID 重试，请核对远端结果", true)
    }

    fun toDraft(
        service: String,
        room: String,
        id: String,
        expectedDraft: String? = null,
    ): ChatOutboxResult = locked {
        val (k, request) = owned(service, room, id) ?: return@locked ChatOutboxResult("待发记录已结束")
        if (k in active) return@locked ChatOutboxResult("请求已在途，暂时不能转回草稿")
        if (phase(request) !in setOf("queued", "failed") || request.optBoolean("_uncertain"))
            return@locked ChatOutboxResult("发送结果尚不确定；为避免重复发送，不能转回草稿")
        val textKey = "draft.$service.$room"
        val partsKey = "parts.$service.$room"
        val text = prefs.getString(textKey, "").orEmpty()
        val parts = prefs.getString(partsKey, "[]").orEmpty()
        val fingerprint = digest((text + "\u0000" + parts).toByteArray())
        if ((text.isNotEmpty() || JSONArray(parts).length() > 0) && fingerprint != expectedDraft)
            return@locked ChatOutboxResult("当前会话已有草稿。替换会覆盖现有正文、附件和提及。", draftConflict = fingerprint)
        if (expectedDraft != null && fingerprint != expectedDraft)
            return@locked ChatOutboxResult("草稿刚刚发生变化，请重新确认。", draftConflict = fingerprint)
        val original = request.items("parts")
        val restoredText =
            if (request.has("_draft_text")) request.getString("_draft_text")
            else
                original
                    .filter { it.optString("type") == "text" }
                    .joinToString("\n") { it.optString("text") }
        val restoredParts =
            request.optJSONArray("_draft_parts")
                ?: JSONArray(original.filter { it.optString("type") != "text" })
        persist(listOf(textKey, partsKey, k)) {
            it.putString(textKey, restoredText)
                .putString(partsKey, restoredParts.toString())
                .remove(k)
        }
        blocked.remove(k)
        ChatOutboxResult("已转回草稿，没有发送消息", true)
    }

    /** Restored outboxes never auto-send, even if the archive called an entry queued. */
    fun holdAfterRestore() = locked {
        val editor = prefs.edit()
        prefs.all
            .filterKeys { it.startsWith("out.") }
            .forEach { (key, raw) ->
                val request =
                    JSONObject(raw.toString())
                        .put("_delivery", "held")
                        .put("_paused", true)
                        .put("_uncertain", true)
                        .put("error", "从备份恢复的待发记录；请核对远端后手动重试")
                editor.putString(key, request.toString())
            }
        check(editor.commit()) { "无法暂停恢复的待发记录" }
    }

    companion object {
        private val lock = Any()
        private val active = mutableMapOf<String, String>()
        private val blocked = mutableSetOf<String>()
    }
}

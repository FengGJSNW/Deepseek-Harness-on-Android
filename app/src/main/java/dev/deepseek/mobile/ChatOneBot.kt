package dev.deepseek.mobile

import android.content.Context
import android.util.Base64
import dev.deepseek.mobile.harness.ExtensionSecrets
import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject

internal val chatStickerMimeTypes = setOf("image/png", "image/jpeg", "image/webp", "image/gif")

/** Both the local responder and remote AstrBot consume these events and submit v11 actions. */
internal class ChatOneBot(
    val s: ChatDatabase,
    context: Context,
    private val extensions: ChatExtensions? = null,
    val received: (String, String, String) -> Unit,
) {
    val videos =
        ChatVideoCache(
            File(context.cacheDir, "chat-video/" + s.id),
            uptimeNanos = android.os.SystemClock::elapsedRealtimeNanos,
        )
    private val profiles by lazy { ChatProfiles(context) }
    private val secrets = ExtensionSecrets(context)
    private val actionCapacity = Semaphore(4)
    private val outgoing = Semaphore(1)
    private val heartbeatAt = mutableMapOf<String, Long>()
    private val socketJobs = mutableMapOf<String, Job>()
    private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    private val sockets = mutableMapOf<String, WebSocket>()
    private val connected = mutableSetOf<String>()
    private var maintenancePaused = false

    /** Stop admission/reconnect before the shared gate waits for existing synchronous actions. */
    fun pauseMaintenance() {
        val (jobs, connections) =
            synchronized(this) {
                maintenancePaused = true
                val jobs = socketJobs.values.toList()
                val connections = sockets.values.toList()
                socketJobs.clear()
                sockets.clear()
                connected.clear()
                jobs to connections
            }
        jobs.forEach { it.cancel() }
        connections.forEach { it.cancel() }
    }

    @Synchronized
    fun resumeMaintenance() {
        maintenancePaused = false
        retryAt.clear()
        retryDelay.clear()
    }

    private val retryAt = mutableMapOf<String, Long>()
    private val retryDelay = mutableMapOf<String, Long>()
    private val problems = mutableMapOf<String, String>()

    fun hook(
        role: String,
        room: String,
        operation: String,
        stage: ChatExtensionStage,
        text: String = "",
        message: JSONObject? = null,
        checkActive: () -> Unit = {},
        frozenTarget: ChatExtensionTarget? = null,
    ): ChatExtensionOutcome {
        if (extensions == null) return ChatExtensionOutcome()
        val target =
            frozenTarget
                ?: ChatExtensionTarget(s.id, room, role, profiles.active(role).getString("id"))
        require(target.serviceId == s.id && target.roomId == room && target.actorId == role)
        if (
            stage !in setOf(ChatExtensionStage.CANCELLED, ChatExtensionStage.FAILED) &&
                (role !in s.members(room) ||
                    profiles.active(role).getString("id") != target.profileId)
        )
            throw CancellationException("聊天扩展作用域已变更")
        return extensions.dispatch(
            ChatExtensionEvent.snapshot(
                target,
                operation,
                stage,
                text,
                message?.let { chatExtensionSnapshot(s, it) },
            ),
            checkActive,
        )
    }

    fun number(key: String): Long {
        s.exec("INSERT OR IGNORE INTO numbers(key) VALUES(?)", key)
        return s.get("SELECT num FROM numbers WHERE key=?", key).getLong("num") + 10000
    }

    fun key(value: String) =
        s.get("SELECT key FROM numbers WHERE num=?", value.toLong() - 10000).getString("key")

    fun describe(role: String): JSONObject =
        synchronized(this) {
            chatJson(
                "endpoint" to
                    s.rows("SELECT endpoint FROM bots WHERE role=?", role)
                        .firstOrNull()
                        ?.optString("endpoint")
                        .orEmpty(),
                "status" to if (role in connected) "已连接" else problems[role] ?: "未连接",
                "self_id" to number(role),
            )
        }

    private fun secretKey(role: String) =
        java.util.UUID.nameUUIDFromBytes(("onebot:" + role).toByteArray()).toString()

    @Synchronized
    fun configure(d: JSONObject, title: String? = null): JSONObject =
        s.maintenance.operation { configureActive(d, title) }

    private fun configureActive(d: JSONObject, title: String?): JSONObject {
        val existing = d.getString("role")
        require(title == null || title.length in 1..120) { "请输入机器人名称" }
        require(existing.isNotBlank() || title != null)
        val role = existing.ifBlank { chatId() }
        if (existing.isNotBlank()) require(s.role(role).optInt("external") == 1)
        val url = relayAddress(d.getString("endpoint"))
        Request.Builder().url(url).build()
        val previous = describe(role).optString("endpoint")
        val secretId = secretKey(role)
        val token = d.optString("secret")
        val oldToken = secrets.get(secretId)
        require(token.isNotBlank() || previous == url && oldToken.isNotBlank()) { "请为此地址输入服务令牌" }
        if (token.isNotBlank()) secrets.set(secretId, token)
        try {
            s.tx {
                if (existing.isBlank()) {
                    val template = s.edit("template", chatJson("name" to title))
                    s.edit(
                        "role",
                        chatJson(
                            "id" to role,
                            "name" to title,
                            "template" to template.getString("id"),
                            "external" to true,
                        ),
                    )
                } else if (title != null) s.exec("UPDATE roles SET name=? WHERE id=?", title, role)
                s.exec("INSERT OR REPLACE INTO bots VALUES(?,?,'')", role, url)
            }
        } catch (e: Exception) {
            if (token.isNotBlank()) secrets.set(secretId, oldToken)
            throw e
        }
        retryAt.remove(role)
        retryDelay.remove(role)
        socketJobs.remove(role)?.cancel()
        sockets.remove(role)?.cancel()
        connected.remove(role)
        return describe(role).put("role", role).put("actions", "反向 WebSocket")
    }

    fun tick() = s.maintenance.operation { tickActive() }

    private fun tickActive() {
        connectBots()
        if (!outgoing.tryAcquire()) return
        try {
            synchronized(this) { connected.toList() }.forEach(::dispatchQueued)
        } finally {
            outgoing.release()
        }
    }

    private fun dispatchQueued(role: String) {
        val socket = synchronized(this) { sockets[role]?.takeIf { role in connected } } ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - (heartbeatAt[role] ?: 0L) >= 15000L) {
            enqueue(
                socket,
                chatJson(
                        "post_type" to "meta_event",
                        "meta_event_type" to "heartbeat",
                        "time" to System.currentTimeMillis() / 1000,
                        "self_id" to number(role),
                        "interval" to 15000,
                        "status" to chatJson("online" to true, "good" to true),
                    )
                    .toString(),
            )
            heartbeatAt[role] = now
        }
        for (row in
            s.rows(
                "SELECT event FROM bot_queue q JOIN messages m ON m.id=q.event JOIN members c ON c.room=m.room AND c.role=q.role WHERE q.role=? AND state='queued' ORDER BY m.seq LIMIT 12",
                role,
            )) {
            if (socket.queueSize() > 1024 * 1024) break
            val id = row.getString("event")
            val message = s.message(id)
            if (message.optString("status") != "sent") {
                s.exec(
                    "UPDATE bot_queue SET state='skipped' WHERE role=? AND event=?",
                    role,
                    id,
                )
                continue
            }
            val room = message.getString("room")
            val target =
                ChatExtensionTarget(s.id, room, role, profiles.active(role).getString("id"))
            // Do not retain a message snapshot across a membership, withdrawal or profile change.
            // This guard also runs during bounded video reads and immediately before enqueue.
            val checkDelivery: () -> Unit = {
                if (Thread.currentThread().isInterrupted)
                    throw CancellationException("OneBot 转发已中断")
                if (synchronized(this) { sockets[role] !== socket || role !in connected })
                    throw CancellationException("OneBot 连接已变更")
                val current = s.message(id)
                check(
                    current.getString("room") == room &&
                        current.optString("status") == "sent" &&
                        role in s.members(room) &&
                        profiles.active(role).getString("id") == target.profileId,
                ) {
                    "OneBot 转发作用域已变更"
                }
            }
            val payload =
                try {
                    checkDelivery()
                    val before =
                        hook(
                            role,
                            message.getString("room"),
                            id,
                            ChatExtensionStage.INPUT,
                            s.summary(message.getJSONArray("parts")),
                            message,
                            checkDelivery,
                            target,
                        )
                    checkDelivery()
                    if (before.stopped) {
                        s.exec(
                            "UPDATE bot_queue SET state='skipped' WHERE role=? AND event=?",
                            role,
                            id,
                        )
                        continue
                    }
                    event(role, message, true, checkDelivery).toString().also { checkDelivery() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancellationException("OneBot 转发已中断")
                } catch (_: Exception) {
                    s.exec(
                        "UPDATE bot_queue SET state='failed' WHERE role=? AND event=?",
                        role,
                        id,
                    )
                    android.util.Log.w("RoleChat", "OneBot 消息未转发：附件过期、超限或作用域失效")
                    continue
                }
            if (payload.toByteArray(Charsets.UTF_8).size > 12 * 1024 * 1024) {
                s.exec("UPDATE bot_queue SET state='failed' WHERE role=? AND event=?", role, id)
                continue
            }
            val sent =
                try {
                    // Use the same lock order as configure: bot connection, then database.
                    // Network enqueue is nonblocking; hooks and media encoding stay outside locks.
                    synchronized(this) {
                        s.tx {
                            checkDelivery()
                            s.exec(
                                "UPDATE bot_queue SET state='dispatched' WHERE role=? AND event=?",
                                role,
                                id,
                            )
                            val queued = enqueue(socket, payload)
                            if (!queued)
                                s.exec(
                                    "UPDATE bot_queue SET state='queued' WHERE role=? AND event=?",
                                    role,
                                    id,
                                )
                            queued
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    s.exec("UPDATE bot_queue SET state='failed' WHERE role=? AND event=?", role, id)
                    android.util.Log.w("RoleChat", "OneBot 消息未转发：发送前作用域失效")
                    continue
                }
            if (!sent) break
        }
    }

    /** Queue budget prevents OkHttp's 16 MiB hard limit from closing a healthy connection. */
    private fun enqueue(ws: WebSocket, payload: String, limit: Long = 15L * 1024 * 1024): Boolean {
        val size = payload.toByteArray(Charsets.UTF_8).size
        if (size > 12 * 1024 * 1024) return false
        return synchronized(ws) { ws.queueSize() + size <= limit && ws.send(payload) }
    }

    @Synchronized
    private fun connectBots() {
        if (maintenancePaused || s.maintenance.isPaused) return
        for (b in s.rows("SELECT * FROM bots")) {
            val role = b.getString("role")
            val url = b.getString("endpoint")
            if (!url.startsWith("ws")) continue
            if (role !in sockets) {
                if (android.os.SystemClock.elapsedRealtime() < (retryAt[role] ?: 0L)) continue
                if (b.optString("secret").isNotBlank()) {
                    secrets.set(secretKey(role), b.getString("secret"))
                    s.exec("UPDATE bots SET secret='' WHERE role=?", role)
                }
                val req =
                    Request.Builder()
                        .url(url)
                        .header("X-Self-ID", number(role).toString())
                        .header("X-Client-Role", "Universal")
                        .header("Authorization", "Bearer " + secrets.get(secretKey(role)))
                        .build()
                val job = SupervisorJob()
                socketJobs[role] = job
                val scope = CoroutineScope(job + Dispatchers.IO)
                val sendOrder = Mutex()
                val capacity = actionCapacity
                sockets[role] =
                    http.newWebSocket(
                        req,
                        object : WebSocketListener() {
                            override fun onOpen(ws: WebSocket, response: Response) {
                                try {
                                    s.maintenance.operation {
                                        synchronized(this@ChatOneBot) {
                                            if (maintenancePaused || sockets[role] !== ws)
                                                return@operation
                                            connected.add(role)
                                            retryAt.remove(role)
                                            retryDelay.remove(role)
                                            problems.remove(role)
                                            enqueue(
                                                ws,
                                                chatJson(
                                                        "post_type" to "meta_event",
                                                        "meta_event_type" to "lifecycle",
                                                        "sub_type" to "connect",
                                                        "time" to System.currentTimeMillis() / 1000,
                                                        "self_id" to number(role),
                                                    )
                                                    .toString(),
                                            )
                                        }
                                    }
                                } catch (_: ChatMaintenanceBusyException) {
                                    ws.cancel()
                                } catch (_: CancellationException) {
                                    ws.cancel()
                                }
                            }

                            override fun onMessage(ws: WebSocket, text: String) {
                                if (synchronized(this@ChatOneBot) { sockets[role] !== ws }) return
                                if (text.length > 24 * 1024 * 1024) {
                                    ws.close(1009, "OneBot request too large")
                                    return
                                }
                                val req = runCatching { JSONObject(text) }.getOrNull() ?: return
                                suspend fun respond(
                                    data: Any? = null,
                                    failure: String? = null,
                                    retcode: Int = 1400,
                                ) {
                                    val res =
                                        if (failure == null)
                                            chatJson(
                                                "status" to "ok",
                                                "retcode" to 0,
                                                "data" to data,
                                            )
                                        else
                                            chatJson(
                                                "status" to "failed",
                                                "retcode" to retcode,
                                                "message" to failure,
                                            )
                                    if (req.has("echo")) res.put("echo", req.get("echo"))
                                    var payload = res.toString()
                                    if (
                                        payload.toByteArray(Charsets.UTF_8).size > 12 * 1024 * 1024
                                    ) {
                                        val failure =
                                            chatJson(
                                                "status" to "failed",
                                                "retcode" to 1400,
                                                "message" to "OneBot 响应超过 12 MiB",
                                            )
                                        if (req.has("echo")) failure.put("echo", req.get("echo"))
                                        payload = failure.toString()
                                    }
                                    withTimeout(10000) {
                                        while (!enqueue(ws, payload)) {
                                            ensureActive()
                                            delay(25)
                                        }
                                    }
                                }
                                if (!capacity.tryAcquire()) {
                                    val busy =
                                        chatJson(
                                            "status" to "failed",
                                            "retcode" to 1500,
                                            "message" to "待处理的 OneBot 动作过多",
                                        )
                                    if (req.has("echo")) busy.put("echo", req.get("echo"))
                                    if (!enqueue(ws, busy.toString())) {
                                        job.cancel()
                                        ws.cancel()
                                    }
                                    return
                                }
                                // Register before queuing: sends waiting for sendOrder are active
                                // too.
                                val activity =
                                    try {
                                        s.maintenance.activity {
                                            job.cancel(ChatMaintenanceInterruptedException())
                                        }
                                    } catch (busy: ChatMaintenanceBusyException) {
                                        capacity.release()
                                        val failure =
                                            chatJson(
                                                "status" to "failed",
                                                "retcode" to 1500,
                                                "message" to busy.message,
                                            )
                                        if (req.has("echo")) failure.put("echo", req.get("echo"))
                                        enqueue(ws, failure.toString())
                                        return
                                    }
                                // Enter the ordered queue on the reader thread, then do all action
                                // work on IO.
                                // Downloads must never block WebSocket reads (including
                                // cancellation).
                                scope
                                    .launch(start = CoroutineStart.UNDISPATCHED) {
                                        var acknowledged = false
                                        try {
                                            ensureActive()
                                            val action = req.getString("action")
                                            val params = req.optJSONObject("params") ?: JSONObject()
                                            suspend fun execute() =
                                                remoteAction(role, action, params) {
                                                    respond(it)
                                                    acknowledged = true
                                                }
                                            if (
                                                action.startsWith("send_") ||
                                                    action.endsWith("_poke")
                                            )
                                                sendOrder.withLock {
                                                    withContext(Dispatchers.IO) { execute() }
                                                }
                                            else withContext(Dispatchers.IO) { execute() }
                                        } catch (e: CancellationException) {
                                            if (currentCoroutineContext().isActive && !acknowledged)
                                                respond(failure = "OneBot 动作已取消", retcode = 1403)
                                            else throw e
                                        } catch (e: Exception) {
                                            if (!acknowledged)
                                                respond(
                                                    failure = e.message ?: "OneBot 动作失败",
                                                    retcode =
                                                        if (e is ChatOneBotUnsupported) 1404
                                                        else 1400,
                                                )
                                            else android.util.Log.w("RoleChat", "后续文字分段未送达", e)
                                        } finally {
                                            activity.close()
                                            capacity.release()
                                        }
                                    }
                                    .invokeOnCompletion { activity.close() }
                            }

                            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                                job.cancel()
                                ws.close(code, null)
                            }

                            override fun onFailure(
                                ws: WebSocket,
                                t: Throwable,
                                response: Response?,
                            ) {
                                lost(role, ws, t.message.orEmpty())
                            }

                            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                                lost(role, ws, reason)
                            }
                        },
                    )
            }
        }
    }

    @Synchronized
    private fun lost(role: String, ws: WebSocket, reason: String) {
        if (sockets[role] === ws) {
            socketJobs.remove(role)?.cancel()
            sockets.remove(role)
            connected.remove(role)
            val backoff = ((retryDelay[role] ?: 500L) * 2).coerceAtMost(60000L)
            retryDelay[role] = backoff
            retryAt[role] = android.os.SystemClock.elapsedRealtime() + backoff
            problems[role] = reason.ifBlank { "连接已关闭" }
        }
    }

    fun publish(room: String, mid: String, author: String) {
        if (author != "user" && s.role(author).optInt("external") != 0) return
        val batch =
            if (author == "user")
                s.rows("SELECT v FROM meta WHERE k=?", "batch:" + mid).firstOrNull()
            else null
        val ids = batch?.let { JSONArray(it.getString("v")) } ?: JSONArray().put(mid)
        for (i in 0 until ids.length()) {
            val id = ids.getString(i)
            val message = s.message(id)
            if (
                message.optString("room") != room ||
                    message.optString("author") != author ||
                    message.optString("status") != "sent"
            )
                continue
            s.exec(
                "INSERT OR IGNORE INTO bot_queue SELECT ?,b.role,'queued' FROM bots b JOIN members m ON m.role=b.role WHERE m.room=? AND b.role!=?",
                id,
                room,
                author,
            )
        }
    }

    internal fun deliveredMessage(id: String): JSONObject {
        val message = s.message(id)
        if (message.optString("author") != "user") return message
        val batch =
            s.rows("SELECT v FROM meta WHERE k=?", "batch:" + id).firstOrNull() ?: return message
        val ids = JSONArray(batch.getString("v"))
        val parts = JSONArray()
        for (i in 0 until ids.length()) {
            val item = s.message(ids.getString(i))
            if (item.optString("status") == "sent") item.items("parts").forEach { parts.put(it) }
        }
        return JSONObject(message.toString()).put("parts", parts)
    }

    fun validateWireParts(parts: JSONArray, budget: ChatOneBotWireBudget = ChatOneBotWireBudget()) {
        for (part in parts.completionObjects()) {
            when (part.optString("type")) {
                "video" -> budget.consume(videos.part(part.getString("id")).getLong("size"))
                "image",
                "audio",
                "file",
                "sticker" -> budget.consume(s.file(part.getString("id")).getLong("size"))
                "forward" ->
                    part.items("nodes").forEach {
                        validateWireParts(it.getJSONArray("parts"), budget)
                    }
            }
        }
    }

    fun segment(type: String, data: JSONObject) = chatJson("type" to type, "data" to data)

    fun chain(
        parts: JSONArray,
        wire: Boolean,
        checkActive: () -> Unit = {},
        budget: ChatOneBotWireBudget = ChatOneBotWireBudget(),
    ): JSONArray =
        JSONArray(
            parts.completionObjects().map { p ->
                checkActive()
                val id = p.optString("id")
                val kind = p.getString("type")
                when (kind) {
                    "at" ->
                        segment(
                            "at",
                            chatJson("qq" to if (id == "all") "all" else number(id).toString()),
                        )
                    "text" ->
                        if (p.has("onebot_face"))
                            segment("face", chatJson("id" to p.getString("onebot_face")))
                        else segment("text", chatJson("text" to p.optString("text")))
                    "reply" -> segment("reply", chatJson("id" to number(id).toString()))
                    "poke" ->
                        segment(
                            "poke",
                            chatJson("qq" to number(id).toString(), "type" to "1", "id" to "1"),
                        )
                    "video" -> {
                        val data =
                            chatJson(
                                "file" to id,
                                "name" to p.optString("name"),
                                "mime" to p.optString("mime", "video/mp4"),
                            )
                        if (wire) data.put("file", encodedMedia(id, true, checkActive, budget))
                        segment("video", data)
                    }
                    "image",
                    "audio",
                    "sticker",
                    "file" ->
                        segment(
                            if (kind == "audio") "record"
                            else if (kind == "sticker") "image" else kind,
                            chatJson(
                                "file" to
                                    if (wire) encodedMedia(id, false, checkActive, budget) else id,
                                "mime" to p.optString("mime"),
                                "name" to p.optString("name"),
                                "subType" to if (kind == "sticker") 1 else 0,
                            ),
                        )
                    "forward" -> segment("forward", chatJson("id" to id))
                    else -> segment("text", chatJson("text" to p.optString("text", kind)))
                }
            },
        )

    private fun encodedMedia(
        id: String,
        video: Boolean,
        checkActive: () -> Unit,
        budget: ChatOneBotWireBudget,
    ): String {
        checkActive()
        val bytes =
            if (video) {
                videos.acquire(id.removePrefix("video-")).use {
                    budget.consume(it.entry.size)
                    videos.readBytes(ChatTurnRequest(checkActive), it.entry.id)
                }
            } else {
                val file = s.blob(id)
                budget.consume(file.length())
                file.inputStream().use { it.readApiBytes(16 * 1024 * 1024, checkActive) }
            }
        checkActive()
        return "base64://" + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun event(
        role: String,
        m: JSONObject,
        wire: Boolean = false,
        checkActive: () -> Unit = {},
    ): JSONObject {
        val room = m.getString("room")
        val author = m.getString("author")
        val group = s.room(room).getString("kind") == "group"
        val parts = m.getJSONArray("parts")
        val e =
            chatJson(
                "time" to m.getLong("stamp") / 1000,
                "self_id" to number(role),
                "user_id" to number(author),
                "message_id" to number(m.getString("id")),
                "message_seq" to m.getLong("seq"),
                "post_type" to "message",
                "message_type" to if (group) "group" else "private",
                "sub_type" to if (group) "normal" else "friend",
                "message" to chain(parts, wire, checkActive),
                "raw_message" to ChatOneBotCodec.render(chain(parts, false, checkActive)),
                "font" to 0,
                "sender" to
                    chatJson(
                        "user_id" to number(author),
                        "nickname" to
                            if (author == "user") SettingsPreferences.name.ifBlank { "用户" }
                            else
                                s.rows("SELECT name FROM roles WHERE id=?", author)
                                    .firstOrNull()
                                    ?.optString("name")
                                    .orEmpty()
                                    .ifBlank { "已移除成员" },
                        "role" to if (author == "user") "owner" else "member",
                    ),
            )
        if (group) e.put("group_id", number(room))
        if (parts.length() == 1 && parts.getJSONObject(0).optString("type") == "poke")
            e.put("post_type", "notice")
                .put("notice_type", "notify")
                .put("sub_type", "poke")
                .put("target_id", number(parts.getJSONObject(0).getString("id")))
        return e
    }

    fun validParts(
        room: String,
        parts: JSONArray,
        pending: ChatOneBotMediaBatch? = null,
    ): JSONArray {
        require(parts.length() in 1..64)
        return JSONArray(
            parts.completionObjects().map { p ->
                when (val kind = p.getString("type")) {
                    "text" ->
                        textPart(p.getString("text").also { require(it.length <= 65536) }).apply {
                            if (p.has("onebot_face")) {
                                val face = p.getString("onebot_face")
                                require(face.matches(Regex("[0-9]{1,6}")))
                                put("onebot_face", face)
                            }
                        }
                    "at",
                    "poke" ->
                        p.also {
                            require(
                                it.getString("id") in s.members(room) + "user" ||
                                    kind == "at" && it.getString("id") == "all",
                            )
                        }
                    "reply" ->
                        p.also {
                            require(
                                s.message(it.getString("id")).let { m ->
                                    m.getString("room") == room && m.optString("status") == "sent"
                                },
                            )
                        }
                    "video" ->
                        videos.part(
                            p.getString("id"),
                            p.optString("name"),
                            p.optString("mime"),
                        )
                    "image",
                    "audio",
                    "file",
                    "sticker" ->
                        if (kind == "file" && p.getString("id").startsWith("video-"))
                            videos.part(
                                p.getString("id"),
                                p.optString("name"),
                                p.optString("mime"),
                            )
                        else
                            (pending?.metadata(p.getString("id")) ?: s.file(p.getString("id")))
                                .apply {
                                    remove("hash")
                                    put("type", kind)
                                    if (kind == "sticker") {
                                        val label =
                                            p.optString("name")
                                                .filterNot(Char::isISOControl)
                                                .trim()
                                                .take(180)
                                        if (label.isNotEmpty()) put("name", label)
                                    }
                                    val mime = getString("mime")
                                    require(
                                        kind == "file" ||
                                            kind == "sticker" && mime in chatStickerMimeTypes ||
                                            kind in listOf("image", "audio") &&
                                                mime.startsWith(kind + "/"),
                                    ) {
                                        "附件格式不匹配"
                                    }
                                }
                    "forward" -> p.also { require(it.items("nodes").size in 1..64) }
                    else -> error("不支持的消息段 $kind")
                }
            },
        )
    }

    private fun media(
        d: JSONObject,
        kind: String,
        checkActive: () -> Unit,
        pending: ChatOneBotMediaBatch,
    ): JSONObject {
        checkActive()
        val ref = d.optString("file").ifBlank { d.getString("url") }
        val bytes =
            when {
                ref.startsWith("base64://") -> {
                    require(ref.length <= 9 + ((pending.remainingBytes + 2) / 3) * 4) {
                        "单次动作媒体总量超过 8 MiB"
                    }
                    Base64.decode(ref.substring(9), Base64.DEFAULT)
                }
                ref.startsWith("http://") || ref.startsWith("https://") ->
                    downloadChatOneBotMedia(http, ref, pending.remainingBytes, checkActive)
                else -> error("媒体需要 base64 或可访问的 URL")
            }
        checkActive()
        require(bytes.isNotEmpty() && bytes.size <= pending.remainingBytes) { "媒体为空或单次动作超过 8 MiB" }
        val mediaName =
            d.optString("name").ifBlank {
                if (ref.startsWith("http"))
                    ref.substringBefore('?').substringAfterLast('/').take(180)
                else ""
            }
        val detected =
            java.net.URLConnection.guessContentTypeFromStream(bytes.inputStream())
                ?: d.optString("mime").ifBlank {
                    if (kind == "audio") "audio/mpeg"
                    else if (kind == "image") "image/jpeg"
                    else if (kind == "video") "video/mp4" else "application/octet-stream"
                }
        val mime = chatAttachmentMime(mediaName, detected)
        if (kind == "video" || mime.startsWith("video/")) {
            pending.consume(bytes.size.toLong())
            checkActive()
            return videos.importPart(
                ChatTurnRequest(checkActive),
                bytes,
                mediaName.ifBlank { "视频" },
                mime,
            )
        }
        val f =
            pending.stage(
                bytes,
                mediaName.ifBlank { "附件." + mime.substringAfter('/') },
                mime,
            )
        return f.put(
            "type",
            if (
                kind == "image" &&
                    mime in chatStickerMimeTypes &&
                    (d.optInt("subType") == 1 || mime == "image/gif")
            )
                "sticker"
            else kind,
        )
    }

    private fun decode(
        room: String,
        value: Any,
        local: Boolean = false,
        autoEscape: Boolean = false,
        checkActive: () -> Unit = {},
        pending: ChatOneBotMediaBatch,
    ): JSONArray {
        checkActive()
        if (value is String)
            return decode(
                room,
                ChatOneBotCodec.parse(value, autoEscape),
                local,
                checkActive = checkActive,
                pending = pending,
            )
        require(value is JSONArray && value.length() in 1..64)
        return validParts(
            room,
            JSONArray(
                value.completionObjects().map { seg ->
                    checkActive()
                    val d = seg.getJSONObject("data")
                    when (val type = seg.getString("type")) {
                        "text" -> textPart(d.getString("text"))
                        "face" -> {
                            val face = d.get("id").toString()
                            require(face.matches(Regex("[0-9]{1,6}"))) { "表情 ID 无效" }
                            textPart("[表情 $face]").put("onebot_face", face)
                        }
                        "forward" -> {
                            val item =
                                s.get(
                                    "SELECT * FROM chat_forwards WHERE id=? AND room=?",
                                    d.getString("id"),
                                    room,
                                )
                            chatJson(
                                "type" to "forward",
                                "id" to item.getString("id"),
                                "nodes" to JSONArray(item.getString("nodes")),
                            )
                        }
                        "at",
                        "poke",
                        "reply" ->
                            chatJson(
                                "type" to type,
                                "id" to
                                    if (type == "at" && d.optString("qq") == "all") "all"
                                    else
                                        key(
                                            if (type == "reply") d.get("id").toString()
                                            else d.get("qq").toString(),
                                        ),
                            )
                        "record",
                        "image",
                        "video",
                        "file" -> {
                            val kind = if (type == "record") "audio" else type
                            if (local)
                                chatJson(
                                    "type" to
                                        if (type == "image" && d.optInt("subType") == 1) "sticker"
                                        else kind,
                                    "id" to d.getString("file"),
                                )
                            else media(d, kind, checkActive, pending)
                        }
                        else -> error("不支持的消息段 $type")
                    }
                },
            ),
            pending,
        )
    }

    private fun plainText(message: Any?): String? {
        if (message is String)
            return message.takeIf { it.length <= 4096 && !it.contains("[CQ:") && !it.contains("&") }
        if (message !is JSONArray || message.length() !in 1..64) return null
        return buildString {
            for (i in 0 until message.length()) {
                val segment = message.optJSONObject(i) ?: return null
                if (segment.optString("type") != "text") return null
                val text = segment.optJSONObject("data")?.opt("text") as? String ?: return null
                if (text.length > 4096 - length) return null
                append(text)
            }
        }
    }

    /** Acknowledge the first delivered message and let each later segment keep its own ID. */
    suspend fun remoteAction(
        role: String,
        name: String,
        p: JSONObject,
        acknowledge: suspend (Any) -> Unit,
    ) {
        val context = currentCoroutineContext()
        val activity =
            s.maintenance.activity {
                context[Job]?.cancel(ChatMaintenanceInterruptedException())
            }
        try {
            remoteActionActive(role, name, p, acknowledge)
        } finally {
            activity.close()
        }
    }

    private suspend fun remoteActionActive(
        role: String,
        name: String,
        p: JSONObject,
        acknowledge: suspend (Any) -> Unit,
    ) {
        val context = currentCoroutineContext()
        val profileId = profiles.active(role).getString("id")
        fun checkActive() {
            context.ensureActive()
            s.maintenance.checkActive()
            if (profiles.active(role).getString("id") != profileId)
                throw CancellationException("角色配置已切换")
        }
        checkActive()
        if (name in setOf("send_private_msg", "send_group_msg", "send_msg")) {
            val policy = ChatReplyPolicy(profiles, profiles.active(role))
            if (
                policy.option("enable").toBoolean() && !policy.option("only_llm_result").toBoolean()
            ) {
                val text = plainText(p.opt("message"))
                if (text != null) {
                    val pieces = policy.parts(text)
                    if (pieces.size > 1 || pieces.single() != text) {
                        val params = JSONObject(p.toString())
                        for ((i, part) in pieces.withIndex()) {
                            if (i > 0) delay(policy.pauseMillis(part.length))
                            checkActive()
                            val sent =
                                action(
                                    role,
                                    name,
                                    params.put("message", part),
                                    checkActive = ::checkActive,
                                )
                            if (i == 0) acknowledge(sent)
                        }
                        return
                    }
                }
            }
        }
        acknowledge(action(role, name, p, checkActive = ::checkActive))
    }

    fun action(
        role: String,
        action: String,
        p: JSONObject,
        local: Boolean = false,
        reply: String = "",
        origin: String = "",
        checkActive: () -> Unit = {},
    ): Any =
        s.maintenance.operation {
            s.maintenance.checkActive()
            actionActive(role, action, p, local, reply, origin, checkActive)
        }

    private fun actionActive(
        role: String,
        action: String,
        p: JSONObject,
        local: Boolean,
        reply: String,
        origin: String,
        checkActive: () -> Unit,
    ): Any {
        fun member(id: String) =
            chatJson(
                "user_id" to number(id),
                "nickname" to if (id == "user") "用户" else s.name(id),
                "card" to if (id == "user") "用户" else s.name(id),
                "role" to if (id == "user") "owner" else "member",
            )
        fun checkedRoom(): String {
            val room =
                if (p.has("group_id"))
                    key(p.get("group_id").toString()).also {
                        require(s.room(it).optString("kind") == "group") { "不是群聊" }
                    }
                else {
                    require(key(p.get("user_id").toString()) == "user")
                    s.get("SELECT id FROM rooms WHERE peer=?", role).getString("id")
                }
            require(role in s.members(room))
            return room
        }
        checkActive()
        s.role(role)
        when (action) {
            "get_group_msg_history" -> {
                require(p.has("group_id")) { "需要提供 group_id" }
                val room = checkedRoom()
                require(s.room(room).getString("kind") == "group") { "不是群聊" }
                val count = if (p.has("count")) p.getInt("count") else 20
                require(count in 1..100) { "count 必须在 1 到 100 之间" }
                var before = if (p.has("message_seq")) p.getLong("message_seq") else 0L
                require(before >= 0) { "message_seq 不能为负数" }
                if (before == 0L) before = Long.MAX_VALUE
                val messages = mutableListOf<JSONObject>()
                var historyBytes = 0
                var full = false
                // Keep message IDs/order stable; notices, drafts and recalled messages aren't
                // history.
                var pages = 0
                while (messages.size < count && pages++ < 200 && !full) {
                    checkActive()
                    val page =
                        s.rows(
                            "SELECT * FROM messages WHERE room=? AND status='sent' AND seq<=? ORDER BY seq DESC LIMIT ?",
                            room,
                            before,
                            1,
                        )
                    if (page.isEmpty()) break
                    for (row in page) {
                        val message = event(role, s.unpack(row))
                        if (message.optString("post_type") == "message") {
                            val size = message.toString().toByteArray(Charsets.UTF_8).size
                            if (size > 1024 * 1024 - historyBytes) {
                                full = true
                                break
                            }
                            historyBytes += size
                            messages.add(message)
                        }
                    }
                    before = page.last().getLong("seq") - 1
                    if (before <= 0) break
                }
                require(role in s.members(room)) { "角色已退出此群" }
                return chatJson("messages" to JSONArray(messages.asReversed()))
            }
            "get_msg" -> {
                val m = s.message(key(p.get("message_id").toString()))
                require(role in s.members(m.getString("room")) && m.optString("status") == "sent") {
                    "消息不可访问"
                }
                val result =
                    event(role, m, true, checkActive).put("real_id", p.getLong("message_id"))
                checkActive()
                require(
                    role in s.members(m.getString("room")) &&
                        s.message(m.getString("id")).optString("status") == "sent",
                ) {
                    "消息已撤回或不再可访问"
                }
                return result
            }
            "delete_msg" -> {
                val id = key(p.get("message_id").toString())
                s.tx {
                    checkActive()
                    val m = s.message(id)
                    require(
                        role in s.members(m.getString("room")) && m.getString("author") == role,
                    ) {
                        "只能撤回自己的消息"
                    }
                    require(m.optString("status") == "sent") { "消息不可撤回" }
                    s.exec("UPDATE messages SET status='withdrawn',parts='[]' WHERE id=?", id)
                    s.exec("DELETE FROM bot_queue WHERE event=?", id)
                }
                return JSONObject()
            }
            "get_login_info" -> return member(role)
            "get_status" -> return chatJson("online" to true, "good" to true)
            "get_version_info" ->
                return chatJson(
                    "app_name" to "DSHA",
                    "app_version" to BuildConfig.VERSION_NAME,
                    "protocol_version" to "v11",
                )
            "can_send_image",
            "can_send_record" -> return chatJson("yes" to true)
            "get_friend_list" -> return JSONArray().put(member("user"))
            "get_stranger_info",
            "get_group_member_info" -> {
                val id = key(p.get("user_id").toString())
                if (action == "get_group_member_info") {
                    require(p.has("group_id"))
                    require(id in s.members(checkedRoom()) + "user") { "不是本群成员" }
                } else
                    require(
                        id == "user" ||
                            id == role ||
                            s.rows(
                                    "SELECT a.room FROM members a JOIN members b ON a.room=b.room WHERE a.role=? AND b.role=? LIMIT 1",
                                    role,
                                    id,
                                )
                                .isNotEmpty(),
                    ) {
                        "无法访问此用户"
                    }
                return member(id)
            }
            "get_group_member_list" -> {
                require(p.has("group_id")) { "需要提供 group_id" }
                return JSONArray((listOf("user") + s.members(checkedRoom())).map(::member))
            }
            "get_group_info",
            "get_group_list" -> {
                val rooms =
                    if (action == "get_group_info") {
                        require(p.has("group_id")) { "需要提供 group_id" }
                        listOf(s.room(checkedRoom()))
                    } else
                        s.rows(
                            "SELECT r.* FROM rooms r JOIN members m ON r.id=m.room WHERE m.role=? AND r.kind='group'",
                            role,
                        )
                val result = rooms.map {
                    chatJson(
                        "group_id" to number(it.getString("id")),
                        "group_name" to it.getString("name"),
                        "member_count" to s.members(it.getString("id")).size + 1,
                    )
                }
                return if (action == "get_group_info") result.first() else JSONArray(result)
            }
            "get_forward_msg" -> {
                val budget = ChatOneBotWireBudget()
                val m =
                    s.get(
                        "SELECT * FROM chat_forwards WHERE id=?",
                        p.optString("id").ifBlank { p.get("message_id").toString() },
                    )
                require(role in s.members(m.getString("room")))
                val result =
                    chatJson(
                        "messages" to
                            JSONArray(
                                JSONArray(m.getString("nodes")).completionObjects().map { n ->
                                    chatJson(
                                        "sender" to
                                            chatJson(
                                                "nickname" to n.optString("name"),
                                                "user_id" to n.optLong("uin"),
                                            ),
                                        "time" to n.optLong("time"),
                                        "content" to
                                            chain(
                                                n.getJSONArray("parts"),
                                                true,
                                                checkActive,
                                                budget,
                                            ),
                                    )
                                },
                            ),
                    )
                checkActive()
                require(role in s.members(m.getString("room"))) { "转发记录不再可访问" }
                return result
            }
            "send_private_msg",
            "send_group_msg",
            "send_msg",
            "send_group_forward_msg",
            "send_private_forward_msg",
            "group_poke",
            "friend_poke" -> {
                val pending = ChatOneBotMediaBatch()
                try {
                    if (!action.endsWith("_poke"))
                        ChatOneBotMessageLimits.check(
                            if (action.endsWith("_forward_msg")) p.get("messages")
                            else p.get("message"),
                            !action.endsWith("_forward_msg") && p.optBoolean("auto_escape"),
                        )
                    val room = checkedRoom()
                    val group = s.room(room).optString("kind") == "group"
                    if (action == "send_msg" && p.has("message_type"))
                        require(p.getString("message_type") == if (group) "group" else "private") {
                            "消息类型与目标不匹配"
                        }
                    val sendTarget =
                        ChatExtensionTarget(s.id, room, role, profiles.active(role).getString("id"))
                    require(!action.startsWith("send_group") && action != "group_poke" || group) {
                        "需要群聊目标"
                    }
                    require(
                        !action.startsWith("send_private") && action != "friend_poke" || !group,
                    ) {
                        "需要私聊目标"
                    }
                    if (action.endsWith("_poke"))
                        require(
                            profiles.enabled(profiles.active(role), "extensions.poke.enabled"),
                        ) {
                            "此配置已关闭机器人反戳"
                        }
                    val parts =
                        when {
                            action.endsWith("_forward_msg") -> {
                                val nodes = p.getJSONArray("messages")
                                require(nodes.length() in 1..64)
                                val list =
                                    JSONArray(
                                        nodes.completionObjects().map { n ->
                                            val d = n.getJSONObject("data")
                                            if (d.has("id")) {
                                                val m = s.message(key(d.get("id").toString()))
                                                require(
                                                    m.getString("room") == room &&
                                                        m.optString("status") == "sent",
                                                )
                                                node(m)
                                            } else
                                                chatJson(
                                                    "name" to d.optString("name", s.name(role)),
                                                    "uin" to d.optLong("uin", number(role)),
                                                    "parts" to
                                                        decode(
                                                            room,
                                                            d.get("content"),
                                                            local,
                                                            checkActive = checkActive,
                                                            pending = pending,
                                                        ),
                                                    "time" to System.currentTimeMillis() / 1000,
                                                )
                                        },
                                    )
                                JSONArray()
                                    .put(
                                        chatJson(
                                            "type" to "forward",
                                            "id" to chatId(),
                                            "nodes" to list,
                                        ),
                                    )
                            }
                            action.endsWith("_poke") ->
                                validParts(
                                    room,
                                    JSONArray()
                                        .put(
                                            chatJson(
                                                "type" to "poke",
                                                "id" to key(p.get("user_id").toString()),
                                            ),
                                        ),
                                )
                            else ->
                                decode(
                                    room,
                                    p.get("message"),
                                    local,
                                    p.optBoolean("auto_escape"),
                                    checkActive,
                                    pending,
                                )
                        }
                    if (parts.completionObjects().any { it.optString("type") == "poke" })
                        require(
                            profiles.enabled(profiles.active(role), "extensions.poke.enabled"),
                        ) {
                            "此配置已关闭机器人反戳"
                        }
                    val operation = reply.ifBlank { chatId() }
                    val before =
                        hook(
                            role,
                            room,
                            operation,
                            ChatExtensionStage.BEFORE_SEND,
                            s.summary(parts),
                            checkActive = checkActive,
                            frozenTarget = sendTarget,
                        )
                    if (before.stopped) throw CancellationException("发送已被聊天扩展停止")
                    val id = s.tx {
                        checkActive()
                        require(role in s.members(room))
                        if (profiles.active(role).getString("id") != sendTarget.profileId)
                            throw CancellationException("角色配置已切换")
                        pending.commit(s)
                        parts
                            .completionObjects()
                            .filter { it.optString("type") == "forward" }
                            .forEach { forward ->
                                val nodes = forward.getJSONArray("nodes")
                                require(
                                    nodes.length() in 1..64 &&
                                        nodes.toString().length <= 1024 * 1024,
                                ) {
                                    "转发记录过大"
                                }
                                s.exec(
                                    "INSERT OR IGNORE INTO chat_forwards VALUES(?,?,?)",
                                    forward.getString("id"),
                                    room,
                                    nodes.toString(),
                                )
                            }
                        checkActive()
                        if (
                            role !in s.members(room) ||
                                profiles.active(role).getString("id") != sendTarget.profileId
                        )
                            throw CancellationException("聊天作用域已变更")
                        val id =
                            if (reply.isBlank()) s.append(room, role, parts, origin = origin)
                            else {
                                require(
                                    s.message(reply).let {
                                        it.getString("status") == "streaming" &&
                                            it.getString("room") == room &&
                                            it.getString("author") == role
                                    },
                                ) {
                                    "回复已取消或归属不匹配"
                                }
                                s.exec(
                                    "UPDATE messages SET status='sent',parts=?,error='' WHERE id=?",
                                    parts.toString(),
                                    reply,
                                )
                                reply
                            }
                        publish(room, id, role)
                        id
                    }
                    runCatching {
                        hook(
                            role,
                            room,
                            operation,
                            ChatExtensionStage.AFTER_SEND,
                            s.summary(parts),
                            s.message(id),
                            frozenTarget = sendTarget,
                        )
                    }
                    runCatching { received(room, role, s.summary(parts)) }
                    return chatJson("message_id" to number(id))
                } finally {
                    runCatching { pending.rollbackFiles(s) }
                        .onFailure { android.util.Log.w("RoleChat", "临时媒体清理未完成，将保留原操作结果") }
                }
            }
            else -> throw ChatOneBotUnsupported(action)
        }
    }

    private fun safeName(id: String) =
        if (id == "user") SettingsPreferences.name.ifBlank { "用户" }
        else
            s.rows("SELECT name FROM roles WHERE id=?", id)
                .firstOrNull()
                ?.optString("name")
                .orEmpty()
                .ifBlank { "已移除成员" }

    fun node(m: JSONObject) =
        chatJson(
            "name" to safeName(m.getString("author")),
            "uin" to number(m.getString("author")),
            "time" to m.getLong("stamp") / 1000,
            "parts" to m.getJSONArray("parts"),
        )

    fun forward(room: String, nodes: JSONArray): JSONObject {
        require(nodes.length() in 1..64 && nodes.toString().length <= 1024 * 1024) { "转发记录过大" }
        val id = chatId()
        s.exec("INSERT INTO chat_forwards VALUES(?,?,?)", id, room, nodes.toString())
        return chatJson("type" to "forward", "id" to id, "nodes" to nodes)
    }
}

package dev.deepseek.mobile

import android.content.Context
import android.net.Uri
import android.util.Base64
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

internal class NativeChatService
private constructor(
    private val context: Context,
    private val maintenance: ChatMaintenanceGate = ChatMaintenanceGate.shared,
    enableScheduling: Boolean = true,
) {
    val store = ChatDatabase(File(context.filesDir, "role-chat"), maintenance)
    private val s = store
    private val model = ChatModelBridge(context)
    private val services = ServiceConnections(context)
    private val profiles = ChatProfiles(context)
    private val retrieval = ChatKnowledge(context, s)
    private var extensions = ChatExtensions()
    private val videoAnalyzer = ChatVideoAnalyzer(context, model)
    @Volatile private var bots = createBots()

    private fun createBots() =
        ChatOneBot(s, context, extensions) { room, author, text ->
            val r = s.room(room)
            if (r.optInt("muted") == 0) model.notifyMessage(s, room, author, text.take(500))
        }

    private val workers = Executors.newFixedThreadPool(4)
    private val processing = ConcurrentHashMap.newKeySet<String>()
    private val requests = ConcurrentHashMap<String, ChatTurnRequest>()
    private val turnTargets = ConcurrentHashMap<String, ChatExtensionTarget>()
    private var pokePolicy = ChatPokePolicy()
    private val transcriptions = ConcurrentHashMap<String, ChatTurnRequest>()

    /**
     * Blocking IO-only maintenance entry. No archive, preferences replacement, or UI side effects.
     */
    fun pauseForMaintenance(timeoutMs: Long = 10_000): ChatMaintenanceSession {
        val pause =
            try {
                maintenance.pause(timeoutMs) {
                    bots.pauseMaintenance()
                    requests.values.forEach(ChatTurnRequest::cancel)
                    transcriptions.values.forEach(ChatTurnRequest::cancel)
                }
            } catch (failure: Throwable) {
                // A timeout never grants a file-copy permit. Cancelled turns remain cancelled.
                if (!maintenance.isPaused) bots.resumeMaintenance()
                throw failure
            }
        return maintenanceSession(pause)
    }

    /**
     * Export never cancels active requests; claim admission and validate pending work atomically.
     */
    fun pauseForExport(timeoutMs: Long = 10_000): ChatMaintenanceSession {
        val pause =
            maintenance.pauseIfIdle(timeoutMs) {
                if (
                    processing.isNotEmpty() ||
                        s.rows(
                                "SELECT 1 FROM reception UNION ALL SELECT 1 FROM turns WHERE status IN ('queued','running') " +
                                    "UNION ALL SELECT 1 FROM messages WHERE status IN ('queued','streaming') " +
                                    "UNION ALL SELECT 1 FROM bot_queue WHERE state='queued' LIMIT 1",
                            )
                            .isNotEmpty() ||
                        ChatOutbox(
                                context.getSharedPreferences(
                                    "role-chat-client",
                                    Context.MODE_PRIVATE,
                                ),
                            )
                            .hasPendingDelivery()
                )
                    throw ChatMaintenanceBusyException("聊天任务正在进行，请完成后再导出")
            }
        return maintenanceSession(pause, exportOnly = true)
    }

    private fun maintenanceSession(
        pause: ChatMaintenanceGate.Pause,
        exportOnly: Boolean = false,
    ) =
        ChatMaintenanceSession(
            pause,
            s,
            afterReload = { restored ->
                if (restored) {
                    ChatOutbox(
                            context.getSharedPreferences("role-chat-client", Context.MODE_PRIVATE),
                        )
                        .holdAfterRestore()
                    // Rebind cache service identity and discard registrations for pre-restore data.
                    extensions = ChatExtensions()
                    bots = createBots().also { it.pauseMaintenance() }
                    pokePolicy = ChatPokePolicy()
                }
            },
            resumeTransport = { if (!exportOnly) bots.resumeMaintenance() },
            restoreAllowed = !exportOnly,
            prepareSnapshot = {
                check(
                    context
                        .getSharedPreferences("role-chat-client", Context.MODE_PRIVATE)
                        .edit()
                        .commit(),
                ) {
                    "Chat 草稿尚未完成落盘，请重试"
                }
            },
        )

    private val extensionHost by lazy {
        NativeChatExtensions(
            s,
            profiles,
            send = { target, operation, text ->
                val turn = requireNotNull(requests[operation]) { "插件回合已结束" }
                fun active() {
                    turn.checkActive()
                    check(extensionHostAuthorized(target, operation)) { "插件回合归属已变更" }
                }
                active()
                val group = s.room(target.roomId).optString("kind") == "group"
                val args =
                    chatJson(
                        "message" to
                            JSONArray().put(bots.segment("text", chatJson("text" to text))),
                    )
                args.put(
                    if (group) "group_id" else "user_id",
                    bots.number(if (group) target.roomId else "user"),
                )
                val result =
                    bots.action(
                        target.actorId,
                        if (group) "send_group_msg" else "send_private_msg",
                        args,
                        local = true,
                        origin = operation,
                        checkActive = ::active,
                    ) as JSONObject
                bots.key(result.getString("message_id"))
            },
            cancelOperation = { target, operation ->
                val request = requests[operation]
                if (request != null && extensionHostAuthorized(target, operation)) {
                    s.tx {
                        check(extensionHostAuthorized(target, operation))
                        s.exec(
                            "UPDATE turns SET status='cancelled' WHERE reply=? AND status='running'",
                            operation,
                        )
                        s.exec(
                            "UPDATE messages SET status='cancelled',error='' WHERE id=? AND status='streaming'",
                            operation,
                        )
                    }
                    request.cancel()
                    true
                } else false
            },
        )
    }

    private fun extensionHostAuthorized(target: ChatExtensionTarget, operation: String): Boolean {
        if (
            target.serviceId != s.id ||
                target.actorId !in s.members(target.roomId) ||
                profiles.active(target.actorId).getString("id") != target.profileId
        )
            return false
        val message =
            s.rows("SELECT room,author,status FROM messages WHERE id=?", operation).firstOrNull()
                ?: return false
        return message.optString("room") == target.roomId &&
            message.optString("author") == target.actorId &&
            turnTargets[operation] == target &&
            s.rows("SELECT status FROM turns WHERE reply=? AND role=?", operation, target.actorId)
                .firstOrNull()
                ?.optString("status") == "running"
    }

    /** Developer-only registration; no settings entry, script loader or public network listener. */
    fun registerExtension(room: String, actor: String, extension: ChatExtension): AutoCloseable =
        maintenance.operation {
            val target =
                ChatExtensionTarget(s.id, room, actor, profiles.active(actor).getString("id"))
            check(extensionHost.authorize(target))
            extensions.register(target, extension)
        }

    fun extensionRuntime(room: String, actor: String, operation: String): ChatExtensionRuntime =
        maintenance.operation {
            val target = requireNotNull(turnTargets[operation]) { "插件回合已结束" }
            require(target.roomId == room && target.actorId == actor) { "插件回合归属不匹配" }
            check(extensionHostAuthorized(target, operation))
            val turn = requireNotNull(requests[operation]) { "插件回合已结束" }
            ChatExtensionRuntime(target, operation, extensionHost) {
                turn.checkActive()
                check(extensionHostAuthorized(target, operation)) { "插件回合已结束或配置已切换" }
            }
        }

    /** Reuse the bounded video cache; never copy video into the ordinary media download cache. */
    fun videoFile(id: String, turn: ChatTurnRequest): File =
        maintenance.operation(turn::cancel) {
            require(id.matches(Regex("video-[a-f0-9]{32}")))
            turn.checkActive()
            bots.videos.borrowForPlayback(id.removePrefix("video-"))
        }

    fun cacheVideo(bytes: ByteArray, turn: ChatTurnRequest): File =
        maintenance.operation(turn::cancel) {
            bots.videos
                .importVideo(turn, bytes.inputStream(), bytes.size.toLong(), forPlayback = true)
                .file
        }

    /** Explicit local alternative. Never invoked automatically when a video arrives. */
    fun analyzeVideo(
        room: String,
        actor: String,
        message: String,
        file: String,
        question: String,
        turn: ChatTurnRequest,
    ): JSONObject =
        maintenance.operation(turn::cancel) {
            analyzeVideoActive(room, actor, message, file, question, turn)
        }

    private fun analyzeVideoActive(
        room: String,
        actor: String,
        message: String,
        file: String,
        question: String,
        turn: ChatTurnRequest,
    ): JSONObject {
        val config = profiles.active(actor)
        val visionRefs = profileQueue(config, "models.image").orEmpty()
        fun active() {
            turn.checkActive()
            val current = profiles.active(actor)
            require(
                actor in s.members(room) &&
                    current.getString("id") == config.getString("id") &&
                    profileQueue(current, "models.image").orEmpty() == visionRefs,
            ) {
                "视频分析作用域已变更"
            }
            val source = s.message(message)
            require(
                source.optString("room") == room &&
                    source.optString("status") == "sent" &&
                    source.items("parts").any {
                        it.optString("type") == "video" && it.optString("id") == file
                    },
            ) {
                "无法访问此视频"
            }
        }
        active()
        return bots.videos.acquire(file.removePrefix("video-")).use {
            videoAnalyzer.analyze(
                turn,
                it.entry.file,
                question,
                visionRefs,
                scopeCheck = ::active,
            )
        }
    }

    init {
        if (enableScheduling) startScheduling()
    }

    private fun startScheduling() {
        Executors.newSingleThreadScheduledExecutor()
            .scheduleWithFixedDelay(
                {
                    if (!maintenance.isPaused)
                        runCatching { maintenance.operation { pump() } }
                            .onFailure {
                                if (
                                    it !is java.util.concurrent.CancellationException &&
                                        it !is ChatMaintenanceBusyException
                                )
                                    android.util.Log.e("RoleChat", "调度失败", it)
                            }
                },
                0,
                250,
                TimeUnit.MILLISECONDS,
            )
        Executors.newSingleThreadScheduledExecutor()
            .scheduleWithFixedDelay(
                {
                    if (!maintenance.isPaused)
                        runCatching { bots.tick() }
                            .onFailure {
                                if (
                                    it !is java.util.concurrent.CancellationException &&
                                        it !is ChatMaintenanceBusyException
                                )
                                    android.util.Log.w("RoleChat", "OneBot 连接失败", it)
                            }
                },
                0,
                1,
                TimeUnit.SECONDS,
            )
    }

    fun transcribe(room: String, fileId: String, turn: ChatTurnRequest): String =
        maintenance.operation(turn::cancel) { transcribeActive(room, fileId, turn) }

    private fun transcribeActive(room: String, fileId: String, turn: ChatTurnRequest): String {
        val r = s.room(room)
        val role =
            if (r.optString("kind") == "dm") r.optString("peer")
            else s.members(room).firstOrNull().orEmpty()
        val config = profiles.active(role)
        val file = s.file(fileId).put("path", s.blob(fileId).path)
        require(file.getString("mime").startsWith("audio/")) { "请选择语音文件" }
        val result =
            model.media(
                turn,
                "transcribe",
                "",
                JSONArray().put(file).toString(),
                "",
                profileQueue(config, "models.stt"),
            )
        turn.checkActive()
        return JSONObject(result.bytes.toString(Charsets.UTF_8)).getString("text").trim().also {
            require(it.isNotBlank()) { "没有识别到文字" }
        }
    }

    fun request(
        path: String,
        body: ByteArray?,
        mime: String,
        name: String,
        turn: ChatTurnRequest = ChatTurnRequest(),
    ): ByteArray =
        maintenance.operation(turn::cancel) {
            requestActive(path, body, mime, name, turn)
        }

    private fun requestActive(
        path: String,
        body: ByteArray?,
        mime: String,
        name: String,
        turn: ChatTurnRequest,
    ): ByteArray {
        turn.checkActive()
        val uri = Uri.parse("local://chat/" + path)
        val route = uri.path!!.trimStart('/')
        if (route.startsWith("files/")) {
            val id = route.substringAfter('/')
            return if (id.startsWith("video-"))
                bots.videos.readBytes(turn, id.removePrefix("video-"))
            else s.blob(id).readBytes()
        }
        val result =
            if (route == "upload") {
                val attachmentMime = chatAttachmentMime(name, mime)
                if (attachmentMime.startsWith("video/"))
                    bots.videos.importPart(
                        turn,
                        requireNotNull(body),
                        name,
                        attachmentMime,
                    )
                else s.upload(requireNotNull(body), name, mime)
            } else {
                val d =
                    if (body == null)
                        JSONObject().apply {
                            uri.queryParameterNames.forEach { put(it, uri.getQueryParameter(it)) }
                        }
                    else JSONObject(body.toString(Charsets.UTF_8))
                when (route) {
                    "health" -> chatJson("service" to s.id, "protocol" to 1)
                    "revision" -> s.get("SELECT v AS revision FROM meta WHERE k='revision'")
                    "state" -> s.state()
                    "profiles" ->
                        chatJson(
                            "default" to profiles.currentId(),
                            "items" to
                                JSONArray(
                                    profiles.all().map {
                                        chatJson(
                                            "id" to it.getString("id"),
                                            "name" to it.getString("name"),
                                            "description" to it.optString("description"),
                                        )
                                    },
                                ),
                        )
                    "role" -> {
                        requireNotNull(body)
                        if (d.has("config")) createConfiguredRole(s, profiles, d)
                        else s.tx { s.edit(route, d) }
                    }
                    "models" ->
                        chatJson(
                            "items" to
                                JSONArray(
                                    model.chatOptions().map {
                                        chatJson("ref" to it.ref, "label" to it.label)
                                    },
                                ),
                        )
                    "role-model" -> {
                        requireNotNull(body)
                        val id = d.getString("id")
                        val ref = if (d.has("ref")) d.getString("ref") else null
                        require(ref.isNullOrEmpty() || model.chatOptions().any { it.ref == ref }) {
                            "模型已停用或不存在"
                        }
                        s.tx {
                            require(s.role(id).optInt("external") == 0) { "外部角色的模型由其服务管理" }
                            if (ref == null) s.exec("DELETE FROM role_models WHERE role=?", id)
                            else
                                s.exec(
                                    "INSERT OR REPLACE INTO role_models(role,ref) VALUES(?,?)",
                                    id,
                                    ref,
                                )
                            chatJson("id" to id)
                        }
                    }
                    "timeline" -> {
                        val room = d.getString("room")
                        val anchor =
                            if (d.optInt("unread") == 1)
                                s.rows(
                                        "SELECT id,seq FROM messages WHERE room=? AND seq>? AND author!='user' ORDER BY seq LIMIT 1",
                                        room,
                                        s.room(room).getLong("seen"),
                                    )
                                    .firstOrNull()
                            else null
                        val after = anchor?.getLong("seq")?.minus(1) ?: d.optLong("after", -1)
                        val list =
                            if (after >= 0)
                                s.rows(
                                    "SELECT * FROM messages WHERE room=? AND seq>? AND seq<=? ORDER BY seq LIMIT 80",
                                    room,
                                    after,
                                    d.optLong("through", Long.MAX_VALUE),
                                )
                            else
                                s.rows(
                                        "SELECT * FROM messages WHERE room=? AND seq<? ORDER BY seq DESC LIMIT 80",
                                        room,
                                        d.optLong("before").takeIf { it > 0 } ?: Long.MAX_VALUE,
                                    )
                                    .reversed()
                        chatJson(
                            "messages" to JSONArray(list.map(s::unpack)),
                            "anchor" to anchor?.optString("id").orEmpty(),
                        )
                    }
                    "memory" ->
                        chatJson(
                            "items" to
                                JSONArray(
                                    s.rows(
                                        "SELECT * FROM memory WHERE room=? AND role=? ORDER BY rowid DESC",
                                        d.getString("room"),
                                        d.getString("role"),
                                    ),
                                ),
                        )
                    "remote-bot" -> {
                        requireNotNull(body)
                        bots.configure(d, d.getString("name").trim())
                    }
                    "onebot" ->
                        if (body == null) bots.describe(d.getString("role")) else bots.configure(d)
                    "transcribe" -> {
                        requireNotNull(body)
                        val turn = ChatTurnRequest()
                        val id = d.getString("request")
                        check(transcriptions.putIfAbsent(id, turn) == null)
                        try {
                            chatJson(
                                "text" to
                                    transcribe(d.getString("room"), d.getString("file"), turn),
                            )
                        } finally {
                            transcriptions.remove(id, turn)
                            turn.cancel()
                        }
                    }
                    "cancel-transcription" -> {
                        requireNotNull(body)
                        transcriptions[d.getString("request")]?.cancel()
                        chatJson("ok" to true)
                    }
                    "message" -> {
                        val m = s.message(d.getString("id"))
                        require(m.getString("room") == d.getString("room"))
                        m
                    }
                    "dissolve-group" -> {
                        requireNotNull(body)
                        val room = d.getString("room")
                        require(s.room(room).getString("kind") == "group")
                        s.rows(
                                "SELECT id FROM messages WHERE room=? AND status IN ('queued','streaming')",
                                room,
                            )
                            .forEach { requests[it.getString("id")]?.cancel() }
                        s.tx { s.dissolveGroup(room) }
                        chatJson("room" to room)
                    }
                    "send" -> s.tx { post(d) }
                    "withdraw" ->
                        s.tx {
                            val id = d.getString("id")
                            val m = s.message(id)
                            require(
                                m.getString("room") == d.getString("room") &&
                                    m.getString("author") == "user",
                            ) {
                                "只能撤回自己在此会话的消息"
                            }
                            if (m.optString("status") != "withdrawn") {
                                val waiting =
                                    s.rows("SELECT due FROM reception WHERE event=?", id)
                                        .firstOrNull()
                                require(
                                    waiting != null &&
                                        waiting.getLong("due") > System.currentTimeMillis(),
                                ) {
                                    "消息已交给机器人，不能撤回"
                                }
                                s.exec("DELETE FROM reception WHERE event=?", id)
                                s.exec(
                                    "UPDATE messages SET status='withdrawn',parts='[]',error='' WHERE id=?",
                                    id,
                                )
                            }
                            chatJson("id" to id)
                        }
                    "forward" ->
                        s.tx {
                            if (
                                s.rows("SELECT room FROM messages WHERE id=?", d.getString("id"))
                                    .firstOrNull()
                                    ?.let { it.getString("room") == d.getString("room") } == true
                            )
                                return@tx chatJson("id" to d.getString("id"))
                            val source = d.getString("source")
                            val ids = d.ids("ids").distinct()
                            require(ids.size in 1..64)
                            val nodes = ids.map { s.message(it) }.sortedBy { it.getLong("seq") }
                            require(
                                nodes.all {
                                    it.getString("room") == source &&
                                        it.getString("status") == "sent"
                                },
                            )
                            val room = d.getString("room")
                            s.room(room)
                            post(
                                chatJson(
                                    "id" to d.getString("id"),
                                    "room" to room,
                                    "parts" to
                                        JSONArray()
                                            .put(
                                                bots.forward(
                                                    room,
                                                    JSONArray(nodes.map(bots::node)),
                                                ),
                                            ),
                                ),
                                true,
                            )
                        }
                    "retry",
                    "cancel" -> {
                        val id = d.getString("id")
                        val m = s.message(id)
                        require(m.getString("room") == d.getString("room"))
                        val cancelledRequest = s.tx {
                            val t = s.get("SELECT * FROM turns WHERE reply=?", id)
                            if (route == "retry") {
                                require(t.optString("status") in listOf("failed", "cancelled"))
                                s.exec("UPDATE turns SET status='queued' WHERE reply=?", id)
                                s.exec(
                                    "UPDATE messages SET status='queued',error='',parts='[]' WHERE id=?",
                                    id,
                                )
                            } else {
                                s.exec(
                                    "UPDATE turns SET status='cancelled' WHERE reply=? AND status!='done'",
                                    id,
                                )
                                s.exec(
                                    "UPDATE messages SET status='cancelled',error='' WHERE id=? AND status!='sent'",
                                    id,
                                )
                            }
                            if (route == "cancel") requests[id] else null
                        }
                        if (route == "cancel") cancelledRequest?.cancel()
                        JSONObject()
                    }
                    "photo" ->
                        run {
                            val m = s.message(d.getString("message"))
                            val room = d.getString("room")
                            val image = d.getString("image")
                            require(
                                m.getString("room") == room &&
                                    m.items("parts").any {
                                        it.items("choices").any { c -> c.optString("id") == image }
                                    },
                            )
                            val author = m.getString("author")
                            sendAction(
                                author,
                                room,
                                JSONArray().put(bots.segment("image", chatJson("file" to image))),
                                "",
                                "",
                            )
                            JSONObject()
                        }
                    else -> s.tx { s.edit(route, d) }
                }
            }
        return result.toString().toByteArray()
    }

    private fun post(d: JSONObject, forward: Boolean = false): JSONObject {
        val room = d.getString("room")
        s.room(room)
        val id = d.getString("id")
        require(id.isNotBlank())
        val old = s.rows("SELECT room FROM messages WHERE id=?", id).firstOrNull()
        if (old != null) {
            require(old.getString("room") == room)
            return chatJson("id" to id)
        }
        val parts = bots.validParts(room, d.getJSONArray("parts"))
        require(forward || parts.completionObjects().none { it.optString("type") == "forward" })
        if (s.members(room).any { s.role(it).optInt("external") == 1 })
            bots.validateWireParts(parts)
        s.append(room, "user", parts, id)
        val due =
            s.rows("SELECT due FROM reception WHERE room=? ORDER BY due DESC LIMIT 1", room)
                .firstOrNull()
                ?.getLong("due")
                ?.takeIf { it > System.currentTimeMillis() }
                ?: (System.currentTimeMillis() + Random.nextLong(5000, 10001))
        s.exec("INSERT INTO reception VALUES(?,?,?,NULL)", id, room, due)
        return chatJson("id" to id)
    }

    private fun pump() {
        maintenance.checkActive()
        val generation = maintenance.epoch
        val rooms =
            s.rows(
                "SELECT DISTINCT room FROM reception WHERE due<=? UNION SELECT DISTINCT m.room FROM turns t JOIN messages m ON m.id=t.event WHERE t.status='queued'",
                System.currentTimeMillis(),
            )
        rooms.forEach { r ->
            val room = r.getString("room")
            if (processing.add(room))
                workers.execute {
                    try {
                        maintenance.operation {
                            if (maintenance.epoch == generation) {
                                maintenance.checkActive()
                                drain(room)
                            }
                        }
                    } catch (_: ChatMaintenanceBusyException) {
                        // A worker queued before pause must not enter a closed database.
                    } catch (_: java.util.concurrent.CancellationException) {
                        // Maintenance deliberately cancels this local worker, not the user message.
                    } finally {
                        processing.remove(room)
                    }
                }
        }
    }

    private fun prepared(raw: String, role: String): JSONArray =
        if (raw.trimStart().startsWith("[")) JSONArray(raw)
        else JSONObject(raw).optJSONArray(role) ?: JSONArray()

    private fun prepare(
        m: JSONObject,
        config: JSONObject,
        turn: ChatTurnRequest,
        usage: (JSONObject) -> Unit,
    ): JSONArray {
        turn.checkActive()
        val room = m.getString("room")
        if (!profiles.enabled(config, "provider_settings.enable")) return m.getJSONArray("parts")
        val parts = m.items("parts")
        val group = s.room(room).optString("kind") == "group"
        val visionQueue = profileQueue(config, "models.image")
        val audioQueue = profileQueue(config, "models.stt")
        val canDescribe by lazy {
            (!group || profiles.enabled(config, "provider_ltm_settings.image_caption")) &&
                model.available(Operation.VISION, visionQueue)
        }
        val canTranscribe by lazy { model.available(Operation.TRANSCRIBE, audioQueue) }
        val out = JSONArray()
        for (p in parts) {
            val kind = p.getString("type")
            val id = p.optString("id")
            if (kind in listOf("image", "sticker", "audio")) {
                val caption =
                    if (if (kind == "audio") canTranscribe else canDescribe)
                        runCatching {
                            val file = s.file(id).put("path", s.blob(id).path)
                            if (kind == "audio")
                                JSONObject(
                                        model
                                            .media(
                                                turn,
                                                "transcribe",
                                                "",
                                                JSONArray().put(file).toString(),
                                                "",
                                                audioQueue,
                                            )
                                            .bytes
                                            .toString(Charsets.UTF_8),
                                    )
                                    .getString("text")
                            else {
                                val (mime, bytes) =
                                    captionImage(
                                        s.blob(id),
                                        file.getString("mime"),
                                        profiles.enabled(
                                            config,
                                            "provider_settings.image_compress_enabled",
                                        ),
                                        profiles
                                            .text(
                                                config,
                                                "provider_settings.image_compress_options.max_size",
                                            )
                                            .toInt(),
                                        profiles
                                            .text(
                                                config,
                                                "provider_settings.image_compress_options.quality",
                                            )
                                            .toInt(),
                                    )
                                val url =
                                    "data:" +
                                        mime +
                                        ";base64," +
                                        Base64.encodeToString(bytes, Base64.NO_WRAP)
                                val input =
                                    JSONArray()
                                        .put(
                                            chatJson(
                                                "type" to "text",
                                                "text" to
                                                    profiles.text(
                                                        config,
                                                        "provider_settings.image_caption_prompt",
                                                    ),
                                            ),
                                        )
                                        .put(
                                            chatJson(
                                                "type" to "image_url",
                                                "image_url" to chatJson("url" to url),
                                            ),
                                        )
                                model
                                    .complete(
                                        turn,
                                        "",
                                        JSONArray()
                                            .put(chatJson("role" to "user", "content" to input))
                                            .toString(),
                                        preferred = visionQueue,
                                        update = {},
                                    )
                                    .also(usage)
                                    .getJSONArray("choices")
                                    .getJSONObject(0)
                                    .getJSONObject("message")
                                    .getString("content")
                            }
                        }
                            .onFailure { turn.checkActive() }
                            .getOrNull()
                    else null
                turn.checkActive()
                out.put(
                    JSONObject(p.toString()).apply {
                        if (caption != null) put("description", caption)
                        else put("processing", "原件可用，未取得描述")
                    },
                )
            } else out.put(p)
        }
        return out
    }

    private fun drain(room: String) {
        s.tx {
            val rows =
                s.rows(
                    "SELECT * FROM reception WHERE room=? AND due<=? ORDER BY rowid",
                    room,
                    System.currentTimeMillis(),
                )
            for (group in rows.groupBy { it.getLong("due") }.values) {
                val messages = group.map { s.message(it.getString("event")) }
                val last = messages.last().getString("id")
                val members = s.members(room).filter { s.role(it).optInt("external") == 0 }
                val mentions =
                    messages
                        .flatMap { it.items("parts") }
                        .filter { it.optString("type") == "at" }
                        .map { it.getString("id") }
                        .distinct()
                val targets =
                    if ("all" in mentions) members
                    else if (mentions.isNotEmpty()) mentions.filter { it in members }
                    else if (s.room(room).optString("strategy") == "mention")
                        members.filter { id ->
                            val config = profiles.active(id)
                            val prefix = profiles.text(config, "provider_settings.wake_prefix")
                            val words =
                                messages.joinToString(" ") { s.summary(it.getJSONArray("parts")) }
                            (profiles.enabled(config, "provider_ltm_settings.group_icl_enable") &&
                                profiles.enabled(
                                    config,
                                    "provider_ltm_settings.active_reply.enable",
                                )) ||
                                prefix.split(",", "，").map(String::trim).any {
                                    it.isNotEmpty() && words.startsWith(it)
                                }
                        }
                    else members.take(1)
                s.exec(
                    "INSERT OR REPLACE INTO meta VALUES(?,?)",
                    "batch:" + last,
                    JSONArray(group.map { it.getString("event") }).toString(),
                )
                bots.publish(room, last, "user")
                for (t in targets) {
                    if (!profiles.enabled(profiles.active(t), "provider_settings.enable")) continue
                    val reply = s.append(room, t, JSONArray(), status = "queued", origin = last)
                    s.exec(
                        "INSERT INTO turns(event,role,reply,status) VALUES(?,?,?,'queued')",
                        last,
                        t,
                        reply,
                    )
                }
                group.forEach {
                    // Retain a caption already computed by a previous app version.
                    if (it.has("prepared"))
                        s.exec(
                            "INSERT OR REPLACE INTO meta VALUES(?,?)",
                            "prepared:" + it.getString("event"),
                            it.getString("prepared"),
                        )
                    s.exec("DELETE FROM reception WHERE event=?", it.getString("event"))
                }
            }
        }
        // Captions are identical for recipients using the same profile in this room.
        val captions = mutableMapOf<Pair<String, String>, JSONArray>()
        while (true) {
            maintenance.checkActive()
            val t =
                s.rows(
                        "SELECT t.* FROM turns t JOIN messages m ON m.id=t.event WHERE m.room=? AND t.status='queued' ORDER BY t.pos LIMIT 1",
                        room,
                    )
                    .firstOrNull() ?: return
            val reply = t.getString("reply")
            val role = t.getString("role")
            val event = t.getString("event")
            val target =
                ChatExtensionTarget(s.id, room, role, profiles.active(role).getString("id"))
            val turn = ChatTurnRequest {
                maintenance.checkActive()
                if (profiles.active(role).getString("id") != target.profileId)
                    throw java.util.concurrent.CancellationException("角色配置已切换")
            }
            turnTargets[reply] = target
            requests[reply] = turn
            try {
                s.tx {
                    require(role in s.members(room))
                    require(s.message(reply).optString("status") == "queued")
                    s.exec("UPDATE turns SET status='running' WHERE reply=?", reply)
                    s.exec("UPDATE messages SET status='streaming' WHERE id=?", reply)
                }
                answer(room, role, event, reply, turn, captions)
                s.tx {
                    s.exec(
                        "UPDATE turns SET status='done' WHERE reply=? AND status='running'",
                        reply,
                    )
                }
            } catch (e: Exception) {
                if (e is InterruptedException) Thread.currentThread().interrupt()
                val cancelled =
                    e is java.util.concurrent.CancellationException || e is InterruptedException
                runCatching {
                    hookTurn(
                        role,
                        room,
                        reply,
                        if (cancelled) ChatExtensionStage.CANCELLED else ChatExtensionStage.FAILED,
                    )
                }
                s.tx {
                    if (cancelled) {
                        s.exec(
                            "UPDATE turns SET status='cancelled' WHERE reply=? AND status='running'",
                            reply,
                        )
                        s.exec(
                            "UPDATE messages SET status='cancelled',error='' WHERE id=? AND status='streaming'",
                            reply,
                        )
                    }
                    s.exec(
                        "UPDATE turns SET status='failed' WHERE reply=? AND status='running'",
                        reply,
                    )
                    s.exec(
                        "UPDATE messages SET status='failed',error=? WHERE id=? AND status='streaming'",
                        e.message ?: "请求失败",
                        reply,
                    )
                }
            } finally {
                requests.remove(reply, turn)
                turnTargets.remove(reply, target)
            }
            if (Thread.currentThread().isInterrupted) return
        }
    }

    private fun hookTurn(
        role: String,
        room: String,
        operation: String,
        stage: ChatExtensionStage,
        text: String = "",
        message: JSONObject? = null,
        checkActive: () -> Unit = {},
    ): ChatExtensionOutcome =
        bots.hook(
            role,
            room,
            operation,
            stage,
            text,
            message,
            checkActive,
            requireNotNull(turnTargets[operation]),
        )

    private fun sendAction(
        role: String,
        room: String,
        chain: JSONArray,
        reply: String,
        event: String,
        checkActive: () -> Unit = {},
    ) {
        val group = s.room(room).optString("kind") == "group"
        val args = chatJson("message" to chain)
        if (group) args.put("group_id", bots.number(room))
        else args.put("user_id", bots.number("user"))
        val forward = chain.completionObjects().any { it.optString("type") == "node" }
        if (forward) {
            require(
                chain.completionObjects().all {
                    it.optString("type") == "node" && it.getJSONObject("data").has("id")
                },
            )
            args.put("messages", chain)
        }
        val action =
            if (forward) {
                if (group) "send_group_forward_msg" else "send_private_forward_msg"
            } else if (group) "send_group_msg" else "send_private_msg"
        bots.action(role, action, args, true, reply, event, checkActive)
    }

    private fun answer(
        room: String,
        role: String,
        event: String,
        reply: String,
        turn: ChatTurnRequest,
        captions: MutableMap<Pair<String, String>, JSONArray>,
    ) {
        turn.checkActive()
        val actor = s.role(role)
        val snap = JSONObject(actor.getString("snapshot"))
        val config = profiles.active(role)
        check(profiles.enabled(config, "provider_settings.enable")) { "当前配置已关闭 AI 对话" }
        fun option(key: String) = profiles.text(config, "provider_settings." + key)
        val personaId = option("default_personality")
        val persona =
            s.rows("SELECT data FROM templates WHERE id=?", personaId).firstOrNull()?.let {
                JSONObject(it.getString("data"))
            }
        val trigger = s.message(event)
        val incoming =
            hookTurn(
                role,
                room,
                reply,
                ChatExtensionStage.INPUT,
                s.summary(trigger.getJSONArray("parts")),
                trigger,
                turn::checkActive,
            )
        if (incoming.stopped) {
            turn.cancel()
            turn.checkActive()
        }
        val batchIds =
            s.rows("SELECT v FROM meta WHERE k=?", "batch:$event").firstOrNull()?.let {
                JSONArray(it.getString("v")).let { ids ->
                    (0 until ids.length()).map(ids::getString)
                }
            } ?: listOf(event)
        val received = batchIds.map(s::message).flatMap { it.items("parts") }
        if (
            trigger.optString("author") == "user" &&
                pokePolicy.respond(
                    room,
                    role,
                    received,
                    profiles.enabled(config, "extensions.poke.enabled"),
                    profiles.text(config, "extensions.poke.probability").toInt(),
                    profiles.text(config, "extensions.poke.cooldown").toInt(),
                )
        ) {
            turn.checkActive()
            sendAction(
                role,
                room,
                JSONArray()
                    .put(bots.segment("poke", chatJson("qq" to bots.number("user").toString()))),
                reply,
                event,
                turn::checkActive,
            )
            return
        }
        val roundLimit =
            option("max_context_length")
                .toIntOrNull()
                ?.takeIf { it > 0 }
                ?.let { (it * 2).coerceAtMost(2000) }
        val groupLimit =
            if (
                s.room(room).optString("kind") == "group" &&
                    profiles.enabled(config, "provider_ltm_settings.group_icl_enable")
            )
                profiles
                    .text(config, "provider_ltm_settings.group_message_max_cnt")
                    .toInt()
                    .coerceIn(1, 2000)
            else 2000
        val history =
            s.rows(
                    "SELECT * FROM (SELECT * FROM messages WHERE room=? AND status='sent' AND (seq<=? OR origin=?) ORDER BY seq DESC LIMIT ?) ORDER BY seq",
                    room,
                    trigger.getLong("seq"),
                    event,
                    minOf(
                        groupLimit,
                        (roundLimit ?: 512) +
                            option("dequeue_context_length").toInt().coerceIn(1, 1000) * 2,
                    ),
                )
                .map(s::unpack)
        val allowed =
            history.flatMap { it.items("parts") }.map { it.optString("id") }.toMutableSet()
        val images = snap.items("images")
        val stickers =
            s.rows(
                "SELECT s.file AS id,s.name,s.description,s.tags FROM stickers s JOIN role_stickers r ON r.file=s.file WHERE r.role=?",
                role,
            )
        val direct = images.filter { it.optBoolean("send") }
        allowed.addAll(stickers.map { it.getString("id") })
        allowed.addAll(direct.map { it.getString("id") })
        val batch =
            s.rows("SELECT v FROM meta WHERE k=?", "batch:" + event).firstOrNull()?.let {
                val a = JSONArray(it.getString("v"))
                (0 until a.length()).map { a.getString(it) }
            } ?: listOf(event)
        fun usage(result: JSONObject) {
            val u = result.optJSONObject("usage") ?: return
            val tokens =
                u.optLong(
                    "total_tokens",
                    u.optLong("input_tokens", u.optLong("prompt_tokens")) +
                        u.optLong("output_tokens", u.optLong("completion_tokens")),
                )
            if (tokens > 0)
                s.tx {
                    s.exec(
                        "INSERT INTO chat_usage(message,role,tokens,model) VALUES(?,?,?,?)",
                        reply,
                        role,
                        tokens,
                        result.optString("model"),
                    )
                }
        }
        val profileKey = digest(config.toString().toByteArray())
        for (id in batch) {
            turn.checkActive()
            val message = s.message(id)
            if (
                message.items("parts").none {
                    it.optString("type") in setOf("image", "sticker", "audio")
                }
            )
                continue
            val cacheKey = id to profileKey
            val parts =
                captions.getOrPut(cacheKey) {
                    s.rows("SELECT v FROM meta WHERE k=?", "prepared:" + id)
                        .firstOrNull()
                        ?.getString("v")
                        ?.let { prepared(it, role) }
                        ?.takeIf { it.length() > 0 } ?: prepare(message, config, turn, ::usage)
                }
            turn.checkActive()
            s.tx {
                val raw =
                    s.rows("SELECT v FROM meta WHERE k=?", "prepared:" + id)
                        .firstOrNull()
                        ?.getString("v")
                // Older releases stored one array for all roles.
                if (raw == null || !raw.trimStart().startsWith("[")) {
                    val roles = raw?.let(::JSONObject) ?: JSONObject()
                    roles.put(role, parts)
                    s.exec(
                        "INSERT OR REPLACE INTO meta VALUES(?,?)",
                        "prepared:" + id,
                        roles.toString(),
                    )
                }
            }
        }
        val processed =
            s.rows("SELECT v FROM meta WHERE k=?", "prepared:" + event)
                .firstOrNull()
                ?.getString("v")
        val query =
            listOf(
                    s.summary(trigger.getJSONArray("parts")),
                    processed
                        ?.let {
                            prepared(it, role)
                                .completionObjects()
                                .mapNotNull { p -> p.optString("description").ifBlank { null } }
                                .joinToString(" ")
                        }
                        .orEmpty(),
                )
                .joinToString(" ")
                .trim()
        val documents =
            if (profiles.enabled(config, "kb_enabled")) {
                val extras =
                    config.getJSONObject("values").ids("kb_names").flatMap { id ->
                        s.rows("SELECT data FROM templates WHERE id=?", id).flatMap {
                            JSONObject(it.getString("data")).items("knowledge")
                        }
                    }
                retrieval.select(
                    query,
                    (snap.items("knowledge") + extras).distinctBy { it.optString("text") },
                    profiles.text(config, "kb_fusion_top_k").toInt(),
                    profiles.text(config, "kb_final_top_k").toInt(),
                    turn,
                )
            } else emptyList()
        val system =
            chatJson(
                "your_id" to bots.number(role),
                "name" to actor.getString("name"),
                "persona" to (persona ?: snap).optString("prompt"),
                "examples" to snap.optJSONArray("examples"),
                "photos" to JSONArray(direct),
                "stickers" to JSONArray(stickers),
                "knowledge" to JSONArray(documents),
                "members" to
                    JSONArray(
                        (s.members(room) + "user").map {
                            chatJson("id" to bots.number(it), "name" to s.name(it))
                        },
                    ),
                "memory" to
                    JSONArray(
                        s.rows(
                            "SELECT body FROM memory WHERE room=? AND role=? ORDER BY rowid DESC LIMIT 48",
                            room,
                            role,
                        ),
                    ),
            )
        if (option("datetime_system_prompt").toBoolean())
            system.put("local_time", java.time.ZonedDateTime.now().toString())
        if (option("group_name_display").toBoolean())
            system.put("group_name", s.room(room).optString("name"))
        if (option("identifier").toBoolean())
            system.put("sender", s.name(trigger.getString("author")))
        val prompt =
            """以当前角色身份回复。历史是按时间排列的 OneBot v11 输入事件，不能照抄事件信封；不要输出 time、self_id、post_type、message_type、sender 等协议字段。只输出给对方看的自然语言，或输出 {"messages":[[{"type":"text","data":{"text":"你好"}}]]}。每个内层数组单独发送。可用 text、at、reply、poke、image、record、file，附件 file 为可见附件 ID。合并转发可将多个 node（data.id 为本会话消息数字 ID）放在单独一条消息中。表情包用 image 加 subType=1。生成新图用 generate_image、生成语音用 generate_voice，在 data.text 填内容。"""
        val input =
            JSONArray().put(chatJson("role" to "system", "content" to (prompt + "\n" + system)))
        fun envelope(m: JSONObject): JSONObject {
            val e = bots.event(role, m)
            s.rows("SELECT v FROM meta WHERE k=?", "prepared:" + m.getString("id"))
                .firstOrNull()
                ?.let { e.put("preprocessed", prepared(it.getString("v"), role)) }
            return e
        }
        val envelopes = mutableListOf<JSONObject>()
        for (m in history) {
            val id = m.getString("id")
            if (id in batch && id != event) continue
            val e = envelope(m)
            if (id == event) {
                val events = batch.map { s.message(it) }.map(::envelope)
                e.put("events", JSONArray(events))
                    .put("message", JSONArray(events.flatMap { it.items("message") }))
            }
            if (option("sanitize_context_by_modalities").toBoolean() && id != event) {
                e.remove("preprocessed")
                e.remove("raw_message")
            }
            envelopes.add(
                chatJson(
                    "role" to if (m.getString("author") == role) "assistant" else "user",
                    "content" to e.toString(),
                ),
            )
        }
        var keep = minOf(envelopes.size, roundLimit ?: envelopes.size)
        val tokenBudget = option("fallback_max_context_tokens").toIntOrNull()
        if (tokenBudget != null) {
            var chars = 0L
            var fit = 0
            for (entry in envelopes.asReversed()) {
                chars += entry.optString("content").length
                if (fit > 0 && chars > tokenBudget.toLong() * 3) break
                fit++
            }
            keep = minOf(keep, fit)
        }
        if (keep < envelopes.size) {
            val compress = option("context_limit_reached_strategy") == "llm_compress"
            keep =
                if (compress)
                    (keep * option("llm_compress_keep_recent_ratio").toDouble())
                        .toInt()
                        .coerceAtLeast(1)
                else (keep - option("dequeue_context_length").toInt() * 2).coerceAtLeast(1)
            if (compress) {
                val summaryInput =
                    JSONArray()
                        .put(
                            chatJson(
                                "role" to "system",
                                "content" to option("llm_compress_instruction"),
                            ),
                        )
                        .put(
                            chatJson(
                                "role" to "user",
                                "content" to
                                    envelopes
                                        .dropLast(keep)
                                        .joinToString("\n") { it.optString("content") }
                                        .takeLast(64000),
                            ),
                        )
                val summary = runCatching {
                    model
                        .complete(
                            turn,
                            option("llm_compress_provider_id"),
                            summaryInput.toString(),
                            preferred =
                                if (option("llm_compress_provider_id").isEmpty())
                                    profileQueue(config, "models.chat")
                                else null,
                            update = {},
                        )
                        .also(::usage)
                        .getJSONArray("choices")
                        .getJSONObject(0)
                        .getJSONObject("message")
                        .getString("content")
                }
                    .getOrNull()
                turn.checkActive()
                if (!summary.isNullOrBlank())
                    input.put(chatJson("role" to "user", "content" to ("此前对话摘要：" + summary)))
            }
        }
        envelopes.takeLast(keep).forEach(input::put)
        fun complete(search: Boolean): JSONObject {
            val preparation =
                hookTurn(
                    role,
                    room,
                    reply,
                    ChatExtensionStage.BEFORE_MODEL,
                    query,
                    trigger,
                    turn::checkActive,
                )
            if (preparation.stopped) {
                turn.cancel()
                turn.checkActive()
            }
            val requestInput = JSONArray(input.toString())
            if (preparation.additionalContext.isNotEmpty())
                requestInput.put(
                    chatJson("role" to "system", "content" to preparation.additionalContext),
                )
            val completed =
                model.complete(
                    turn,
                    actor.optString("model_override", snap.optString("model")),
                    requestInput.toString(),
                    true,
                    preferred = profileQueue(config, "models.chat"),
                    maxAttempts = option("request_max_retries").toIntOrNull() ?: 1,
                    streaming = option("streaming_response").toBoolean(),
                    allowSearch = search,
                ) { partial ->
                    if (
                        partial.isNotBlank() &&
                            !partial.trimStart().startsWith("{") &&
                            !partial.trimStart().startsWith("[") &&
                            !partial.trimStart().startsWith("```")
                    )
                        s.tx {
                            s.exec(
                                "UPDATE messages SET parts=? WHERE id=? AND status='streaming'",
                                JSONArray().put(textPart(partial)).toString(),
                                reply,
                            )
                        }
                }
            val visible =
                completed
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .optString("content")
            hookTurn(
                role,
                room,
                reply,
                ChatExtensionStage.AFTER_MODEL,
                visible,
                checkActive = turn::checkActive,
            )
            return completed
        }
        val canSearch =
            profiles.enabled(config, "provider_settings.web_search") &&
                ExperienceSettings.browserMode.official
        var result = complete(canSearch)
        usage(result)
        val initial = result.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val searches =
            initial.items("tool_calls").filter {
                it.getJSONObject("function").optString("name") == "web_search"
            }
        val refs = linkedMapOf<String, String>()
        if (searches.isNotEmpty()) {
            require(canSearch && searches.size <= 3)
            val requestMessage =
                JSONObject(initial.toString()).put("tool_calls", JSONArray(searches))
            input.put(requestMessage)
            for (call in searches) {
                check(s.message(reply).optString("status") == "streaming") { "请求已取消" }
                val q =
                    JSONObject(call.getJSONObject("function").getString("arguments"))
                        .getString("query")
                val data = services.chatSearch(q, turn)
                data.items("results").forEach { refs[it.getString("url")] = it.optString("title") }
                input.put(
                    chatJson(
                        "role" to "tool",
                        "tool_call_id" to call.getString("id"),
                        "content" to data.toString(),
                    ),
                )
            }
            result = complete(false)
            usage(result)
        }
        val response = result.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val calls =
            response.items("tool_calls").map {
                val fn = it.getJSONObject("function")
                require(fn.getString("name") == "send_message")
                JSONObject(fn.getString("arguments")).getJSONArray("message")
            }
        val content = if (response.isNull("content")) "" else response.optString("content")
        val replyPolicy = ChatReplyPolicy(profiles, config)
        val structured = if (calls.isEmpty()) ChatReplyCodec.decode(content) else null
        val chains =
            if (calls.isNotEmpty()) JSONArray(calls)
            else
                structured
                    ?: JSONArray(
                        replyPolicy.parts(content).map { text ->
                            JSONArray().put(bots.segment("text", chatJson("text" to text)))
                        },
                    )
        // Validate the complete batch before any message or paid media request is sent.
        ChatReplyCodec.validate(chains)
        val actions =
            (0 until chains.length()).map { idx ->
                turn.checkActive()
                JSONArray(
                    chains.getJSONArray(idx).completionObjects().map { seg ->
                        val kind = seg.getString("type")
                        val data = seg.getJSONObject("data")
                        if (kind in listOf("generate_image", "generate_voice")) {
                            val ref =
                                images
                                    .filter { it.optBoolean("reference") }
                                    .maxByOrNull { photo ->
                                        photo.optString("scene").count { it in query }
                                    }
                            val files = JSONArray()
                            if (kind == "generate_image" && ref != null) {
                                val id = ref.getString("id")
                                files.put(s.file(id).put("path", s.blob(id).path))
                            }
                            val generated = runCatching {
                                model.media(
                                    turn,
                                    if (kind == "generate_image") "image" else "speech",
                                    data.getString("text"),
                                    files.toString(),
                                    snap.optString("voice"),
                                    if (kind == "generate_voice") profileQueue(config, "models.tts")
                                    else null,
                                )
                            }
                            turn.checkActive()
                            if (
                                generated.isFailure &&
                                    kind == "generate_image" &&
                                    direct.isNotEmpty()
                            ) {
                                bots.segment("text", chatJson("text" to "新图片生成暂不可用，可选择已有照片。"))
                            } else {
                                val g = generated.getOrThrow()
                                val f = s.upload(g.bytes, g.name, g.mime)
                                bots.segment(
                                    if (kind == "generate_image") "image" else "record",
                                    chatJson("file" to f.getString("id")),
                                )
                            }
                        } else {
                            if (kind in listOf("image", "file", "record"))
                                require(data.getString("file") in allowed) { "该附件不在本次上下文中" }
                            seg
                        }
                    },
                )
            }
        if (refs.isNotEmpty() && services.prefs.getBoolean("references", true)) {
            val text =
                refs.entries
                    .take(8)
                    .mapIndexed { i, e -> "[" + (i + 1) + "] " + e.value + " " + e.key }
                    .joinToString("\n")
            if (actions.last().completionObjects().none { it.optString("type") == "node" })
                actions.last().put(bots.segment("text", chatJson("text" to ("\n来源引用\n" + text))))
        }
        val reasoning = response.optString("reasoning_content")
        if (reasoning.isNotBlank() && option("display_reasoning_text").toBoolean())
            actions.firstOrNull()?.let { chain ->
                val parts = chain.completionObjects().toList()
                if (parts.all { it.optString("type") != "node" }) {
                    chain.put(
                        0,
                        bots.segment("text", chatJson("text" to ("思考内容\n" + reasoning + "\n"))),
                    )
                    parts.forEachIndexed { i, p -> chain.put(i + 1, p) }
                }
            }
        actions.forEachIndexed { i, chain ->
            if (i > 0) turn.pause(replyPolicy.pauseMillis(chain.toString().length))
            turn.checkActive()
            fun active() {
                turn.checkActive()
                require(
                    s.get("SELECT status FROM turns WHERE reply=?", reply).getString("status") ==
                        "running",
                ) {
                    "回复已取消"
                }
                require(profiles.active(role).getString("id") == config.getString("id")) {
                    "角色配置已切换"
                }
            }
            active()
            sendAction(role, room, chain, if (i == 0) reply else "", event, ::active)
            s.tx {
                active()
                if (
                    chain.completionObjects().any {
                        it.optJSONObject("data")?.optString("text") == "新图片生成暂不可用，可选择已有照片。"
                    }
                )
                    s.append(
                        room,
                        role,
                        JSONArray()
                            .put(
                                chatJson("type" to "photo_choices", "choices" to JSONArray(direct)),
                            ),
                        origin = event,
                    )
            }
        }
    }

    companion object {
        @Volatile private var instance: NativeChatService? = null

        fun get(c: Context): NativeChatService =
            instance
                ?: synchronized(this) {
                    instance ?: NativeChatService(c.applicationContext).also { instance = it }
                }
    }
}

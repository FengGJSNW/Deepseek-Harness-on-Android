package dev.deepseek.mobile

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import dev.deepseek.mobile.harness.ExtensionSecrets
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Semaphore
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal fun chatJson(vararg fields: Pair<String, Any?>) =
    JSONObject().apply { fields.forEach { (k, v) -> put(k, v) } }

internal fun JSONObject.items(key: String) = optJSONArray(key).completionObjects()

internal fun JSONObject.ids(key: String): List<String> =
    optJSONArray(key)?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()

private class ChatHttpError(val code: Int, message: String) : Exception(message)

private val chatVideoDownloads = Semaphore(1)

internal data class ChatEndpoint(val id: String, val address: String, val token: String)

private data class ChatVideoDownloadKey(
    val service: String,
    val endpoint: ChatEndpoint,
    val video: String,
)

// Access only while holding chatVideoDownloads; entries never keep a file or descriptor alive.
private val chatVideoFiles = LinkedHashMap<ChatVideoDownloadKey, String>()

internal val LocalRoleChat =
    staticCompositionLocalOf<RoleChatClient> { error("Chat host required") }

internal class RoleChatClient(val context: Context, hostScope: CoroutineScope) : AutoCloseable {
    private val clientJob = SupervisorJob(hostScope.coroutineContext[Job])
    private val scope =
        CoroutineScope(hostScope.coroutineContext + clientJob + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("role-chat-client", Context.MODE_PRIVATE)
    private val secrets = ExtensionSecrets(context)
    private val sync = Mutex()
    private val cacheCommit = Any()
    private val maintenance = ChatMaintenanceGate.shared
    private val refreshLifecycle = ChatRefreshLifecycle(maintenance, scope)
    val resumeRevision = refreshLifecycle.resumeRevision
    private val outbox = ChatOutbox(prefs)
    private var observedMaintenanceEpoch = maintenance.epoch
    private val cacheWrites = mutableMapOf<String, Job>()
    private var historyRequest: Job? = null
    private var locationSequence = 0L
    var messageLocation by mutableStateOf<ChatMessageLocation?>(null)
        private set

    val defaultService
        get() = prefs.getString("default", "").orEmpty()

    var service by mutableStateOf(defaultService.ifBlank { prefs.getString("active", "local")!! })
        private set

    var state by mutableStateOf(JSONObject())
        private set

    var room by mutableStateOf("")
        private set

    var messages by mutableStateOf(emptyList<JSONObject>())
        private set

    var pending by mutableStateOf(emptyList<JSONObject>())
        private set

    private val mergedTimeline = derivedStateOf {
        if (pending.isEmpty()) messages
        else {
            val received = messages.mapTo(HashSet()) { it.optString("id") }
            messages + pending.filter { it.optString("id") !in received }
        }
    }
    val timeline
        get() = mergedTimeline.value

    var online by mutableStateOf(false)
        private set

    var status by mutableStateOf("")
    var panel by mutableStateOf("")
    var peer by mutableStateOf("")
    var refreshTick by mutableIntStateOf(0)
    var sentRevision by mutableIntStateOf(0)
        private set

    var entered by mutableIntStateOf(0)
    var hasOlder by mutableStateOf(true)
    var draft by mutableStateOf("")
        private set

    var segments by mutableStateOf(emptyList<JSONObject>())
        private set

    val roomInfo
        get() = state.items("rooms").firstOrNull { it.optString("id") == room }

    val serviceName
        get() = if (service == "local") "本机" else prefs.getString("name.$service", "服务器")!!

    val endpoints
        get() = prefs.getStringSet("endpoints", emptySet())!!.toList()

    fun name(key: String) = if (key == "local") "本机" else prefs.getString("name.$key", key)!!

    fun address(key: String) = prefs.getString("url.$key", "")!!

    fun role(id: String) = state.items("roles").firstOrNull { it.getString("id") == id }

    fun identity(id: String) = if (id == "user") "你" else role(id)?.optString("name") ?: "角色"

    private var endpoint: ChatEndpoint? = null
    private var revision = -1L
    private val native by lazy { NativeChatService.get(context) }

    init {
        val listener =
            android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if ((key == null || key.startsWith("out.$service.")) && !maintenance.isPaused) {
                    scope.launch {
                        if (!maintenance.isPaused) runCatching { readOutbox() }
                    }
                }
            }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        scope.coroutineContext[Job]?.invokeOnCompletion {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
        restore()
    }

    override fun close() {
        refreshLifecycle.close()
        scope.cancel()
    }

    private suspend fun <T> transport(
        epoch: Long = observedMaintenanceEpoch,
        block: (ChatTurnRequest) -> T,
    ): T = withChatTransport { turn ->
        chatMaintenanceOperation(maintenance, turn::cancel) {
            check(epoch == maintenance.epoch) { "聊天数据已重载，请重新操作" }
            block(turn)
        }
    }

    private fun changeLocal(block: () -> Unit): Boolean =
        try {
            maintenance.operation {
                reloadAfterMaintenance()
                block()
            }
            true
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            status = error.message ?: "聊天数据暂不可修改"
            false
        }

    private fun reloadAfterMaintenance() {
        if (observedMaintenanceEpoch == maintenance.epoch) return
        observedMaintenanceEpoch = maintenance.epoch
        historyRequest?.cancel()
        cacheWrites.values.forEach { it.cancel() }
        cacheWrites.clear()
        service = prefs.getString("active", "local").orEmpty().ifBlank { "local" }
        restore()
        status = "聊天维护已结束，数据已重载；请检查待发消息状态"
    }

    private fun restore() {
        endpoint = null
        revision = -1
        state = JSONObject(prefs.getString("state.$service", "{}")!!)
        online = false
        status = ""
        open(prefs.getString("room.$service", "")!!)
    }

    fun select(key: String): Boolean {
        return changeLocal {
            require(key == "local" || key in endpoints) { "聊天服务已移除" }
            if (service != key) {
                prefs.edit().putString("active", key).commit().also { check(it) { "聊天设置未能保存" } }
                service = key
                panel = ""
                restore()
            }
            refreshTick++
        }
    }

    fun searchIndex(serviceId: String, snapshot: JSONObject): DrawerSearchIndex =
        buildChatSearchIndex(serviceId, snapshot) { roomId ->
            JSONArray(prefs.getString("history.$serviceId.$roomId", "[]")).completionObjects()
        }

    /** Read only downloaded histories. The file library must never crawl a remote service. */
    internal fun cachedFileMessages(serviceId: String, rooms: List<JSONObject>): List<JSONObject> =
        rooms.take(100).flatMap { room ->
            val id = room.optString("id")
            runCatching {
                    JSONArray(prefs.getString("history.$serviceId.$id", "[]"))
                        .completionObjects()
                        .takeLast(200)
                        .filter { it.optString("room") == id }
                        .map {
                            it.put("room_name", room.optString("name"))
                        }
                }
                .getOrDefault(emptyList())
        }

    /**
     * Shared by search and the file library; callers switch to Chat mode through their existing UI.
     */
    fun openMessage(serviceId: String, roomId: String, messageId: String): Boolean = changeLocal {
        require(serviceId == "local" || serviceId in endpoints) {
            "来源聊天服务已移除，文件仍可单独打开"
        }
        require(roomId.isNotBlank() && messageId.isNotBlank()) { "没有可定位的来源消息" }
        check(select(serviceId) && open(roomId)) { "未能打开来源会话，请稍后重试" }
        check(service == serviceId && room == roomId)
        messageLocation = ChatMessageLocation(serviceId, roomId, messageId, ++locationSequence)
    }

    fun finishMessageLocation(requestId: Long, found: Boolean) {
        val target = messageLocation ?: return
        if (target.requestId != requestId) return
        messageLocation = null
        if (!found && target.serviceId == service && target.roomId == room)
            status = "未在已下载消息中找到来源；消息可能已删除或尚未加载，可手动查看历史"
    }

    fun open(id: String): Boolean {
        return changeLocal {
            messageLocation = null
            historyRequest?.cancel()
            historyRequest = null
            room = id
            prefs.edit().putString("room.$service", id).commit().also { check(it) { "聊天设置未能保存" } }
            messages = JSONArray(prefs.getString("history.$service.$id", "[]")).completionObjects()
            draft = prefs.getString("draft.$service.$id", "")!!
            segments = JSONArray(prefs.getString("parts.$service.$id", "[]")).completionObjects()
            readOutbox()
            hasOlder = true
            revision = -1
            entered++
            refreshTick++
        }
    }

    fun compose(value: String, parts: List<JSONObject> = segments) {
        val expectedEpoch = observedMaintenanceEpoch
        val expectedService = service
        val expectedRoom = room
        changeLocal {
            check(
                expectedEpoch == maintenance.epoch &&
                    expectedService == service &&
                    expectedRoom == room,
            ) {
                "聊天数据已重载，请重新编辑草稿"
            }
            outbox.compose(service, room, value, parts)
            draft = value
            segments = parts
        }
    }

    fun mention(id: String, text: String = draft) {
        compose(text, segments.withMention(id))
    }

    fun removeMention(id: String) {
        compose(draft, segments.withoutMention(id))
    }

    private fun bytes(
        link: ChatEndpoint,
        path: String,
        body: ByteArray? = null,
        mime: String = "application/json",
        name: String = "",
        turn: ChatTurnRequest? = null,
        responseLimit: Int = 36 * 1024 * 1024,
        timeoutMs: Int? = null,
    ): ByteArray {
        turn?.checkActive()
        if (link.address == "native") {
            require(link.id == native.store.id)
            return try {
                native.request(path, body, mime, name, turn ?: ChatTurnRequest()).also {
                    turn?.checkActive()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                throw ChatHttpError(400, e.message ?: "本机消息处理失败")
            }
        }
        val c = URL(link.address + "/v1/" + path).openConnection() as HttpURLConnection
        val read = {
            c.connectTimeout = timeoutMs ?: 5000
            c.readTimeout = timeoutMs ?: 25000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer " + link.token)
            c.setRequestProperty("X-DSHA-Service", link.id)
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", mime)
                c.setRequestProperty("X-Name", Uri.encode(name))
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val detail = runCatching {
                    c.errorStream
                        ?.readApiBytes(32 * 1024) { turn?.checkActive() }
                        ?.toString(Charsets.UTF_8)
                        .orEmpty()
                }
                    .getOrDefault("")
                turn?.checkActive()
                throw ChatHttpError(
                    code,
                    runCatching { JSONObject(detail).getString("error").take(500) }
                        .getOrDefault("HTTP " + code),
                )
            }
            require(c.contentLengthLong <= responseLimit) { "附件超过读取上限" }
            c.inputStream.readApiBytes(responseLimit) { turn?.checkActive() }
        }
        try {
            return if (turn == null) read() else turn.use(c, read)
        } finally {
            c.disconnect()
        }
    }

    private fun api(
        link: ChatEndpoint,
        path: String,
        data: JSONObject? = null,
        turn: ChatTurnRequest? = null,
    ) =
        JSONObject(
            bytes(link, path, data?.toString()?.toByteArray(), turn = turn)
                .toString(Charsets.UTF_8),
        )

    private fun probe(address: String, token: String, turn: ChatTurnRequest? = null): ChatEndpoint {
        val u = java.net.URI(address.trim().trimEnd('/'))
        require(
            u.host != null &&
                u.userInfo == null &&
                u.query == null &&
                u.fragment == null &&
                (u.scheme == "https" || u.scheme == "http" && u.host == "127.0.0.1"),
        ) {
            "请使用 HTTPS 地址，本机回环可使用 HTTP"
        }
        val pre = ChatEndpoint("", u.toString(), token)
        val health = api(pre, "health", turn = turn)
        require(health.getInt("protocol") == 1) { "服务协议版本不匹配" }
        return pre.copy(id = health.getString("service"))
    }

    fun addServer(nickname: String, address: String, token: String) = scope.launch {
        runCatching { saveServer(nickname, address, token, "") }
            .onFailure {
                if (it is CancellationException) throw it
                status = it.message.orEmpty()
            }
    }

    fun setDefault(id: String) {
        changeLocal {
            require(id == "local" || id in endpoints)
            prefs.edit().putString("default", id).commit().also { check(it) { "聊天设置未能保存" } }
            refreshTick++
        }
    }

    fun forgetServer(id: String) {
        changeLocal {
            require(id in endpoints && id != "local")
            if (service == id) select("local")
            val edit =
                prefs
                    .edit()
                    .putStringSet("endpoints", endpoints.minus(id).toSet())
                    .remove("url.$id")
                    .remove("name.$id")
            if (defaultService == id) edit.remove("default")
            edit.commit().also { check(it) { "聊天设置未能保存" } }
            secrets.set(id, "")
            refreshTick++
        }
    }

    suspend fun saveServer(nickname: String, address: String, token: String, existing: String) {
        val epoch = maintenance.epoch
        require(nickname.isNotBlank()) { "请填写服务器名称" }
        val secret = if (existing.isNotEmpty() && token.isBlank()) secrets.get(existing) else token
        val link = transport { probe(address, secret, it) }
        val key = UUID.fromString(link.id).toString()
        require(existing.isBlank() || (existing == key && existing in endpoints)) { "服务身份与原连接不一致" }
        withContext(Dispatchers.IO) {
            maintenance.operation {
                check(epoch == maintenance.epoch) { "聊天数据已重载，请重新保存连接" }
                secrets.set(key, secret)
                check(
                    prefs
                        .edit()
                        .putStringSet("endpoints", (endpoints + key).toSet())
                        .putString("name.$key", nickname.trim())
                        .putString("url.$key", link.address)
                        .commit(),
                ) {
                    "聊天连接未能保存"
                }
            }
        }
        changeLocal {
            check(epoch == maintenance.epoch) { "聊天数据已重载，请重新查看连接" }
            if (select(key)) panel = ""
        }
    }

    private fun connect(key: String, turn: ChatTurnRequest): ChatEndpoint {
        if (key != "local") {
            val link = probe(address(key), secrets.get(key), turn)
            require(UUID.fromString(link.id).toString() == key) { "此地址的服务身份已变化" }
            return link
        }
        return ChatEndpoint(native.store.id, "native", "")
    }

    suspend fun refresh() = withContext(Dispatchers.Main.immediate) { refreshOnMain() }

    private suspend fun refreshOnMain() = sync.withLock {
        if (maintenance.isPaused || !changeLocal {}) return@withLock
        val refreshEpoch = maintenance.epoch
        val key = service
        val selected = room
        val refreshVersion = refreshTick
        val cachedLast = messages.lastOrNull()?.optLong("seq") ?: 0L
        try {
            val link = endpoint ?: transport { connect(key, it) }
            if (refreshEpoch != maintenance.epoch || service != key) return@withLock
            endpoint = link
            val result = transport { turn ->
                for (entry in outbox.queuedKeys(key)) {
                    turn.checkActive()
                    val attempt = outbox.claim(entry, link.id) ?: continue
                    try {
                        val receipt = api(link, "send", attempt.request, turn)
                        check(receipt.optString("id") == attempt.request.getString("id")) {
                            "服务未返回匹配的发送回执"
                        }
                        outbox.finish(attempt, accepted = true)
                    } catch (error: ChatHttpError) {
                        outbox.finish(
                            attempt,
                            accepted = false,
                            rejected = error.code == 400,
                            error = error.message.orEmpty(),
                        )
                        if (error.code != 400) throw error
                    } catch (error: Exception) {
                        try {
                            outbox.finish(
                                attempt,
                                accepted = false,
                                error = "未收到发送回执；远端可能已收到",
                            )
                        } catch (cleanup: Exception) {
                            error.addSuppressed(cleanup)
                        }
                        throw error
                    }
                }
                val rev = api(link, "revision", turn = turn).getLong("revision")
                if (rev == revision) null
                else {
                    val fresh = api(link, "state", turn = turn)
                    val page = mutableMapOf<String, JSONObject>()
                    if (selected.isNotBlank()) {
                        val path = "timeline?room=" + Uri.encode(selected)
                        val tail = api(link, path, turn = turn).items("messages")
                        val first = tail.firstOrNull()?.optLong("seq") ?: 0
                        var after = cachedLast
                        while (after in 1 until first - 1) {
                            val gap =
                                api(
                                        link,
                                        path + "&after=$after&through=" + (first - 1),
                                        turn = turn,
                                    )
                                    .items("messages")
                            val next = gap.lastOrNull()?.optLong("seq") ?: break
                            if (next <= after) break
                            for (m in gap) page[m.getString("id")] = m
                            after = next
                            if (gap.size < 80) break
                        }
                        for (m in tail) page[m.getString("id")] = m
                    }
                    Triple(rev, fresh, page.values.sortedBy { it.getLong("seq") })
                }
            }
            val outgoing = withContext(Dispatchers.IO) { pendingSnapshot(key, selected) }
            if (
                refreshEpoch != maintenance.epoch ||
                    service != key ||
                    selected != room ||
                    refreshVersion != refreshTick
            )
                return@withLock
            if (result != null) {
                if (key != "local" && state.has("revision")) {
                    val previous = state.items("rooms").associateBy { it.getString("id") }
                    result.second
                        .items("rooms")
                        .filter { r ->
                            val old = previous[r.optString("id")]
                            r.optInt("muted") == 0 &&
                                r.optInt("unread") > 0 &&
                                r.optString("last_author") != "user" &&
                                r.optString("last_status") == "sent" &&
                                (r.optLong("last_seq") > (old?.optLong("last_seq") ?: 0L) ||
                                    old?.optString("last_status") == "streaming")
                        }
                        .forEach { r ->
                            val roles =
                                result.second.items("roles").associateBy { it.getString("id") }
                            val author = r.optString("last_author")
                            val sender =
                                if (author == "user") SettingsPreferences.name.ifBlank { "user" }
                                else roles[author]?.optString("name").orEmpty().ifBlank { "角色" }
                            val raw =
                                r.optString("summary")
                                    .removePrefix("$sender：")
                                    .removePrefix("$sender: ")
                            val avatar =
                                withContext(Dispatchers.IO) {
                                    try {
                                        fun cached(id: String): File? {
                                            if (!id.matches(Regex("[a-f0-9]{64}"))) return null
                                            return File(context.cacheDir, "chat-media/$key/$id")
                                                .listFiles()
                                                ?.firstOrNull {
                                                    it.isFile && !it.name.endsWith(".part")
                                                }
                                        }
                                        val members =
                                            if (r.optString("kind") == "group")
                                                (r.ids("members") + "user")
                                                    .distinct()
                                                    .take(9)
                                                    .map { id ->
                                                        if (id == "user") "\u0000user" to null
                                                        else
                                                            (roles[id]
                                                                ?.optString("name")
                                                                .orEmpty() to
                                                                cached(
                                                                    roles[id]
                                                                        ?.optString("avatar")
                                                                        .orEmpty(),
                                                                ))
                                                    }
                                            else emptyList()
                                        chatNotificationAvatar(
                                            context,
                                            r.getString("name"),
                                            cached(r.optString("avatar")),
                                            members,
                                        )
                                    } catch (cancel: CancellationException) {
                                        throw cancel
                                    } catch (e: Exception) {
                                        android.util.Log.w(
                                            "ChatNotifications",
                                            "通知头像加载失败：${e.javaClass.simpleName}",
                                        )
                                        null
                                    }
                                }
                            if (
                                refreshEpoch != maintenance.epoch ||
                                    service != key ||
                                    refreshVersion != refreshTick
                            )
                                return@withLock
                            maintenance.operation {
                                if (
                                    refreshEpoch == maintenance.epoch &&
                                        service == key &&
                                        refreshVersion == refreshTick
                                ) {
                                    ChatNotifications.show(
                                        context,
                                        key,
                                        r.getString("id"),
                                        r.getString("name"),
                                        chatNotificationText(sender, raw),
                                        avatar,
                                    )
                                }
                            }
                        }
                }
            }
            maintenance.operation {
                if (
                    refreshEpoch != maintenance.epoch ||
                        service != key ||
                        room != selected ||
                        refreshVersion != refreshTick
                )
                    return@operation
                if (!online) status = ""
                online = true
                pending = outgoing
                if (result != null) {
                    revision = result.first
                    state = result.second
                    val snapshot = result.second
                    cacheString("state.$key") { snapshot.toString() }
                    val first = result.third.firstOrNull()?.optLong("seq") ?: Long.MIN_VALUE
                    messages =
                        messages.filter {
                            it.getLong("seq") < first && it.optString("status") == "sent"
                        } + result.third
                    cache()
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (
                refreshEpoch == maintenance.epoch &&
                    service == key &&
                    room == selected &&
                    refreshVersion == refreshTick
            ) {
                online = false
                endpoint = null
                status = "连接中断 · " + e.localizedMessage.orEmpty().lineSequence().first()
            }
        }
    }

    // Snapshot data on Main, serialize off Main, and never let an older write win.
    private fun cacheString(key: String, encode: () -> String) {
        val epoch = maintenance.epoch
        cacheWrites.remove(key)?.cancel()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val encoded = withContext(Dispatchers.Default) { encode() }
                    ensureActive()
                    withContext(Dispatchers.IO) {
                        maintenance.operation {
                            synchronized(cacheCommit) {
                                ensureActive()
                                if (epoch == maintenance.epoch)
                                    check(prefs.edit().putString(key, encoded).commit()) {
                                        "聊天缓存未能保存"
                                    }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ChatMaintenanceBusyException) {
                    // A cache is disposable. Maintenance must not cancel the host scope.
                } catch (error: Exception) {
                    if (epoch == maintenance.epoch) status = error.message ?: "聊天缓存未能保存"
                } finally {
                    if (cacheWrites[key] === coroutineContext[Job]) cacheWrites.remove(key)
                }
            }
        cacheWrites[key] = job
        job.start()
    }

    private fun cache() {
        val key = "history.$service.$room"
        val snapshot = messages.takeLast(500)
        cacheString(key) { JSONArray(snapshot).toString() }
    }

    private fun clearRoomCache(serviceId: String, roomId: String): Boolean = changeLocal {
        synchronized(cacheCommit) {
            cacheWrites.remove("history.$serviceId.$roomId")?.cancel()
            // Queue removal and active-attempt invalidation share the outbox's own lock.
            outbox.clearRoom(serviceId, roomId)
            val editor = prefs.edit().remove("history.$serviceId.$roomId")
            if (prefs.getString("room.$serviceId", "") == roomId)
                editor.putString("room.$serviceId", "")
            check(editor.commit()) { "聊天缓存清理失败" }
        }
    }

    fun act(path: String, data: JSONObject, done: (JSONObject) -> Unit = {}) {
        val epoch = observedMaintenanceEpoch
        val link =
            endpoint
                ?: run {
                    status = "服务离线，草稿已保留"
                    return
                }
        val key = service
        val origin = room
        val entry = entered
        scope.launch {
            try {
                val reply = transport(epoch) { api(link, path, data, it) }
                val callback =
                    maintenance.operation {
                        if (epoch != maintenance.epoch) return@operation null
                        val stillHere = service == key && room == origin && entered == entry
                        val dissolved = path == "dissolve-group"
                        val removedRoom = data.optString("room", origin)
                        val leftRemovedRoom = dissolved && stillHere && origin == removedRoom
                        // The server committed this deletion even if navigation changed during the
                        // request.
                        if (dissolved) {
                            if (!clearRoomCache(key, removedRoom)) return@operation null
                            if (leftRemovedRoom) {
                                open("")
                                panel = ""
                            }
                        }
                        if (service != key) return@operation null
                        revision = -1
                        Triple(stillHere, entered, if (leftRemovedRoom) "" else origin)
                    } ?: return@launch
                refresh()
                maintenance.operation {
                    if (
                        epoch == maintenance.epoch &&
                            callback.first &&
                            service == key &&
                            room == callback.third &&
                            entered == callback.second
                    )
                        done(reply)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (
                    epoch == maintenance.epoch &&
                        service == key &&
                        room == origin &&
                        entered == entry
                )
                    status = e.message.orEmpty()
            }
        }
    }

    fun send(extra: List<JSONObject>? = null): Boolean {
        if (!changeLocal {}) return false
        val epoch = maintenance.epoch
        if (room.isBlank()) return false
        val parts =
            extra
                ?: (segments +
                    listOfNotNull(
                        draft
                            .takeIf { it.isNotBlank() }
                            ?.let { chatJson("type" to "text", "text" to it) },
                    ))
        if (parts.isEmpty()) return false
        val id = UUID.randomUUID().toString()
        val request =
            chatJson(
                "id" to id,
                "room" to room,
                "parts" to JSONArray(parts),
                "service" to state.optString("service"),
                "stamp" to System.currentTimeMillis(),
            )
        if (extra == null) {
            request.put("_draft_text", draft).put("_draft_parts", JSONArray(segments))
        }
        if (
            !changeLocal {
                check(epoch == maintenance.epoch) { "聊天数据已重载，请检查草稿后重新发送" }
                outbox.enqueue(service, request, extra == null)
                if (extra == null) {
                    draft = ""
                    segments = emptyList()
                }
                readOutbox()
                sentRevision++
                if (!online) status = "消息已在本机排队，连接恢复后发送"
                refreshTick++
            }
        )
            return false
        return true
    }

    private fun readOutbox() {
        pending = pendingSnapshot(service, room)
    }

    private fun pendingSnapshot(serviceId: String, roomId: String): List<JSONObject> =
        outbox.snapshot(serviceId, roomId)

    fun retrySend(id: String) {
        pendingAction(service, room) { outbox.retry(service, room, id) }
    }

    fun cancelPending(serviceId: String, roomId: String, id: String): ChatOutboxResult =
        pendingAction(serviceId, roomId) { outbox.cancel(serviceId, roomId, id) }

    fun restorePending(
        serviceId: String,
        roomId: String,
        id: String,
        expectedDraft: String? = null,
    ): ChatOutboxResult =
        pendingAction(serviceId, roomId) { outbox.toDraft(serviceId, roomId, id, expectedDraft) }

    fun retryPending(serviceId: String, roomId: String, id: String): ChatOutboxResult =
        pendingAction(serviceId, roomId) { outbox.retry(serviceId, roomId, id) }

    private fun pendingAction(
        serviceId: String,
        roomId: String,
        block: () -> ChatOutboxResult,
    ): ChatOutboxResult {
        val expectedEpoch = observedMaintenanceEpoch
        return try {
            maintenance.operation {
                reloadAfterMaintenance()
                check(expectedEpoch == maintenance.epoch) {
                    "聊天数据已重载，请重新打开待发操作并核对消息"
                }
                val result = block()
                if (service == serviceId && room == roomId) {
                    status = result.message
                    if (result.done) {
                        draft = prefs.getString("draft.$service.$room", "").orEmpty()
                        segments =
                            JSONArray(prefs.getString("parts.$service.$room", "[]"))
                                .completionObjects()
                        readOutbox()
                        refreshTick++
                    }
                }
                result
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            ChatOutboxResult(error.message ?: "操作失败，待发记录已保留").also {
                if (service == serviceId && room == roomId) status = it.message
            }
        }
    }

    fun history(unread: Boolean = false, done: (String) -> Unit = {}) {
        val link = endpoint ?: return
        if (historyRequest?.isActive == true && !unread) return
        historyRequest?.cancel()
        val id = room
        val entry = entered
        val epoch = observedMaintenanceEpoch
        val first = messages.firstOrNull()?.optLong("seq") ?: 0
        val path = "timeline?room=" + Uri.encode(id) + if (unread) "&unread=1" else "&before=$first"
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val response = transport(epoch) { api(link, path, turn = it) }
                    val page = response.items("messages")
                    maintenance.operation {
                        if (
                            epoch == maintenance.epoch &&
                                endpoint == link &&
                                room == id &&
                                entered == entry
                        ) {
                            if (!unread) hasOlder = page.size == 80
                            messages =
                                (page + messages)
                                    .distinctBy { it.getString("id") }
                                    .sortedBy { it.getLong("seq") }
                            cache()
                            val anchor =
                                response.optString("anchor").ifBlank {
                                    page.firstOrNull()?.optString("id").orEmpty()
                                }
                            if (anchor.isNotBlank()) done(anchor)
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (
                        e !is ChatMaintenanceBusyException &&
                            epoch == maintenance.epoch &&
                            endpoint == link &&
                            room == id &&
                            entered == entry
                    )
                        status = e.message.orEmpty()
                } finally {
                    if (historyRequest === coroutineContext[Job]) historyRequest = null
                }
            }
        historyRequest = job
        job.start()
    }

    suspend fun upload(
        uri: Uri,
        mimeOverride: String? = null,
        displayName: String? = null,
    ): JSONObject {
        val link = requireNotNull(endpoint) { "服务离线，连接后可上传附件" }
        val epoch = observedMaintenanceEpoch
        val result =
            transport(epoch) { turn ->
                val resolver = context.contentResolver
                val name =
                    displayName
                        ?: resolver
                            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use {
                                if (it.moveToFirst()) it.getString(0) else null
                            }
                        ?: "附件"
                val mime = chatAttachmentMime(name, mimeOverride ?: resolver.getType(uri))
                val content =
                    requireNotNull(resolver.openInputStream(uri))
                        .readApiBytes(
                            (if (mime.startsWith("video/")) 16 else 32) * 1024 * 1024,
                            turn::checkActive,
                        )
                JSONObject(
                    bytes(link, "upload", content, mime, name, turn).toString(Charsets.UTF_8),
                )
            }
        maintenance.operation {
            check(epoch == maintenance.epoch && link == endpoint) { "服务或聊天数据已切换" }
        }
        return result
    }

    suspend fun transcribe(file: String): String {
        val link = requireNotNull(endpoint) { "服务离线" }
        val targetRoom = room
        val epoch = observedMaintenanceEpoch
        val requestId = UUID.randomUUID().toString()
        val result =
            transport(epoch) { turn ->
                try {
                    if (link.address == "native") native.transcribe(targetRoom, file, turn)
                    else {
                        val data =
                            chatJson("file" to file, "room" to targetRoom, "request" to requestId)
                        api(link, "transcribe", data, turn).getString("text")
                    }
                } catch (error: Exception) {
                    val cancelled =
                        if (error is CancellationException) error
                        else {
                            try {
                                turn.checkActive()
                                null
                            } catch (cancel: CancellationException) {
                                cancel.apply { addSuppressed(error) }
                            }
                        }
                    if (cancelled == null) throw error
                    if (link.address != "native") {
                        // Best effort, inside the draining operation; never leave an orphaned
                        // coroutine.
                        try {
                            bytes(
                                link,
                                "cancel-transcription",
                                chatJson("request" to requestId).toString().toByteArray(),
                                responseLimit = 32 * 1024,
                                timeoutMs = 2000,
                            )
                        } catch (cleanup: Exception) {
                            cancelled.addSuppressed(cleanup)
                        }
                    }
                    throw cancelled
                }
            }
        maintenance.operation {
            check(epoch == maintenance.epoch && link == endpoint && targetRoom == room) {
                "聊天已切换，请重新转写"
            }
        }
        return result
    }

    suspend fun post(path: String, data: JSONObject): JSONObject {
        val link = requireNotNull(endpoint) { "服务离线" }
        val epoch = observedMaintenanceEpoch
        val result = transport(epoch) { api(link, path, data, it) }
        maintenance.operation {
            check(epoch == maintenance.epoch && link == endpoint) { "服务或聊天数据已切换" }
        }
        return result
    }

    suspend fun get(path: String): JSONObject {
        val link = requireNotNull(endpoint) { "服务离线" }
        val epoch = observedMaintenanceEpoch
        val result = transport(epoch) { api(link, path, turn = it) }
        maintenance.operation {
            check(epoch == maintenance.epoch && link == endpoint) { "服务或聊天数据已切换" }
        }
        return result
    }

    suspend fun file(id: String, name: String = "media"): File {
        val video = id.matches(Regex("video-[a-f0-9]{32}"))
        require(video || id.matches(Regex("[a-f0-9]{64}")))
        val key = service
        val link = endpoint
        val epoch = observedMaintenanceEpoch
        val result =
            transport(epoch) { turn ->
                fun active() {
                    turn.checkActive()
                    check(key == service && link == endpoint) { "服务已切换" }
                }
                active()
                if (video) {
                    val selected = requireNotNull(link) { "离线，无法读取临时视频" }
                    val file =
                        if (selected.address == "native") {
                            require(selected.id == native.store.id) { "本机服务归属不匹配" }
                            native.videoFile(id, turn)
                        } else {
                            if (!chatVideoDownloads.tryAcquire()) {
                                throw ChatVideoException("cache_busy", "正在读取另一个视频，请稍后重试。")
                            }
                            try {
                                active()
                                val cacheKey = ChatVideoDownloadKey(key, selected, id)
                                val cachedId = chatVideoFiles[cacheKey]
                                val cached =
                                    if (cachedId == null) null
                                    else
                                        try {
                                            native.videoFile(cachedId, turn).also {
                                                active()
                                                chatVideoFiles.remove(cacheKey)
                                                chatVideoFiles[cacheKey] = cachedId
                                            }
                                        } catch (error: ChatVideoException) {
                                            if (error.status != "expired") throw error
                                            chatVideoFiles.remove(cacheKey)
                                            null
                                        }
                                cached
                                    ?: run {
                                        val content =
                                            bytes(
                                                selected,
                                                "files/" + id,
                                                turn = turn,
                                                responseLimit = 16 * 1024 * 1024,
                                            )
                                        active()
                                        native.cacheVideo(content, turn).also { downloaded ->
                                            active()
                                            val localId = downloaded.nameWithoutExtension
                                            check(localId.matches(Regex("[a-f0-9]{32}"))) {
                                                "视频缓存标识无效"
                                            }
                                            chatVideoFiles[cacheKey] = "video-" + localId
                                            if (chatVideoFiles.size > 24) {
                                                chatVideoFiles.remove(chatVideoFiles.keys.first())
                                            }
                                        }
                                    }
                            } finally {
                                chatVideoDownloads.release()
                            }
                        }
                    active()
                    return@transport file
                }
                val dir = File(context.cacheDir, "chat-media/$key/$id").apply { mkdirs() }
                val f =
                    File(
                        dir,
                        name
                            .replace(Regex("[^\\p{L}\\p{N}._-]"), "_")
                            .takeLast(100)
                            .trim('.')
                            .ifBlank {
                                "media"
                            },
                    )
                if (!f.isFile) {
                    val temp = File.createTempFile("download-", ".part", dir)
                    try {
                        temp.writeBytes(
                            bytes(requireNotNull(link) { "离线，附件尚未缓存" }, "files/" + id, turn = turn),
                        )
                        check(temp.renameTo(f) || f.isFile)
                    } finally {
                        temp.delete()
                    }
                }
                active()
                f
            }
        maintenance.operation {
            check(epoch == maintenance.epoch && key == service && link == endpoint) { "服务或聊天数据已切换" }
        }
        return result
    }
}

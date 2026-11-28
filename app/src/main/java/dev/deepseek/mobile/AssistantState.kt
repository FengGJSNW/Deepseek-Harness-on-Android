package dev.deepseek.mobile

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.*
import dev.deepseek.mobile.workflow.*
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

data class ChatEntry(
    val type: String,
    val text: String,
    val images: List<String> = emptyList(),
    val files: List<String> = emptyList(),
    val taskId: String = "",
)

internal fun failedWorkProgress(taskId: String, messages: List<ChatEntry>): String {
    val files =
        messages
            .filter { it.taskId == taskId && it.type == "file" }
            .flatMap { it.files }
            .distinct()
            .size
    return if (files == 0) "执行失败" else "任务中断，已发布的 $files 个文件可在本会话打开"
}

class Conversation(val id: String = UUID.randomUUID().toString(), title: String = "新对话") {
    var workMode by mutableStateOf(WorkMode.EXECUTE)
    internal var workPlan by mutableStateOf(WorkPlan())
    internal var usage by mutableStateOf(ConversationUsage())
    var projectId by mutableStateOf("")
    var updatedAt by mutableLongStateOf(System.currentTimeMillis())
    internal var drawerPosition by mutableIntStateOf(-1)
    private var titleValue by mutableStateOf(title)
    internal var titleRevision = 0L
        private set

    internal var titleGenerationAttempted = false
    var title: String
        get() = titleValue
        set(value) {
            titleValue = value
            titleRevision++
        }

    var draft by mutableStateOf("")
    var model by mutableStateOf("deepseek-flash")
    var modelConnection by mutableStateOf("")
    var effort by mutableStateOf("low")
    internal var speed by mutableStateOf(ApiSpeed.STANDARD.id)
    var childModel by mutableStateOf("deepseek-flash")
    var childEffort by mutableStateOf("low")
    internal var childSpeed by mutableStateOf(ApiSpeed.STANDARD.id)
    var access by mutableStateOf("ask")
    var phoneTools by mutableStateOf(true)
    var fileTools by mutableStateOf(true)
    var workspace by mutableStateOf("")
    var terminalEnabled by mutableStateOf(true)
    var terminalLevel by mutableStateOf("app")
    internal var sandboxEnabled by mutableStateOf(false)
    internal var sandboxId by mutableStateOf("")
    internal var browserProvider by mutableStateOf(BrowserProvider.LOCAL)
    internal var creatorMode by mutableStateOf(false)
    val files = mutableStateListOf<String>()
    val images = mutableStateListOf<String>()
    val messages = mutableStateListOf<ChatEntry>()
}

class PhoneTask(
    val id: String = UUID.randomUUID().toString(),
    val sessionId: String,
    val text: String,
    val images: List<String>,
    val model: String,
    val effort: String,
    val access: String,
    val phoneTools: Boolean,
    val fileTools: Boolean,
    val workspace: String,
    val terminalEnabled: Boolean = false,
    val terminalConfig: String = "",
    val projectId: String = "",
    val files: List<String> = emptyList(),
    val childModel: String = "deepseek-flash",
    val childEffort: String = "low",
    val browserProvider: String = "local",
    val creatorMode: Boolean = false,
    val sandboxId: String = "",
    val sandboxOnly: Boolean = false,
    val workMode: WorkMode = WorkMode.EXECUTE,
    val sandboxIds: Set<String>? = null,
    val browserFetch: Boolean = true,
) {
    // Only metadata is frozen at Send. The native store rechecks the key and capability at use.
    internal var modelConnection = ""
    internal val workers = mutableMapOf<String, ConnectedModel>()
    internal var apiKeys: List<CredentialInfo>? = null
    internal var speed = ApiSpeed.STANDARD
    internal var childSpeed = ApiSpeed.STANDARD

    fun acceptsSandbox(id: String): Boolean =
        id.isNotBlank() && (sandboxIds?.contains(id) ?: (!sandboxOnly || id == sandboxId))

    val hasSandboxAccess: Boolean
        get() = sandboxIds?.isNotEmpty() == true || sandboxId.isNotBlank()

    internal var workPlan by mutableStateOf(WorkPlan())
    internal val verifications = mutableStateListOf<VerificationRecord>()
    internal var startedAt by mutableLongStateOf(0L)
    internal var finishedAt by mutableLongStateOf(0L)
    private var statusValue by mutableStateOf("queued")
    var status: String
        get() = statusValue
        set(value) {
            if (value == statusValue) return
            val now = System.currentTimeMillis()
            if (value == "running" && startedAt == 0L) startedAt = now
            if (startedAt > 0 && value in setOf("done", "failed", "cancelled", "interrupted"))
                finishedAt = now.coerceAtLeast(startedAt)
            statusValue = value
        }

    var progress by mutableStateOf("等待执行")
    internal var avatarPhase by mutableStateOf(AvatarPhase.THINKING)
    var question by mutableStateOf("")
    var approval by mutableStateOf(false)
    var terminalApproval by mutableStateOf(false)
    var terminalSimilarAllowed by mutableStateOf(false)
    var tokens by mutableStateOf(0)
    val steps = mutableStateListOf<String>()

    fun json() =
        JSONObject()
            .put("id", id)
            .put("sessionId", sessionId)
            .put("text", text)
            .put("images", JSONArray(images))
            .put("model", model)
            .put("modelConnection", modelConnection)
            .put("effort", effort)
            .put("childModel", childModel)
            .put("childEffort", childEffort)
            .put("browserProvider", browserProvider)
            .put("browserFetch", browserFetch)
            .put("creatorMode", creatorMode)
            .put("sandboxId", sandboxId)
            .put("sandboxOnly", sandboxOnly)
            .put("sandboxIds", sandboxIds?.let { JSONArray(it.toList()) })
            .put("workMode", workMode.key)
            .put("workPlan", workPlan.json())
            .put("verifications", JSONArray(verifications.map { it.json() }))
            .put("access", access)
            .put("phoneTools", phoneTools)
            .put("fileTools", fileTools)
            .put("workspace", workspace)
            .put("terminalEnabled", terminalEnabled)
            .put("terminalConfig", terminalConfig)
            .put("projectId", projectId)
            .put("files", JSONArray(files))
            .put("status", status)
            .put("startedAt", startedAt)
            .put("finishedAt", finishedAt)
            .put("progress", progress)
            .put("tokens", tokens)
            .put("steps", JSONArray(steps))
}

object AssistantState {
    var ready by mutableStateOf(false)
    var engineFailure by mutableStateOf("")
    var configured by mutableStateOf(false)
    var accessibility by mutableStateOf(false)
    var showAccessibilityInfo by mutableStateOf(false)
    var notifications by mutableStateOf(false)
    var overlay by mutableStateOf(false)
    var queuePaused by mutableStateOf(false)
    var selectedId by mutableStateOf("")
    var activeTaskId by mutableStateOf("")
    var error by mutableStateOf("")
    var petEnabled by mutableStateOf(true)
    var petStyle by mutableStateOf("ohjing")
    var petSoundEnabled by mutableStateOf(true)
    var theme by mutableStateOf("official")
    var appMode by mutableStateOf("work")
    val credentials = mutableStateListOf<CredentialInfo>()
    internal var policy by mutableStateOf(ConnectionPolicy())
    internal val chatRows
        get() = policy.options(Operation.CHAT).filter { it.visible }

    internal val availableModels
        get() = policy.models.filter { it.allows(Operation.CHAT) }.map { it.model }

    internal val visibleModels
        get() = chatRows.map { it.model }

    var balance by mutableStateOf("未查询")
    var balanceUpdatedAt by mutableLongStateOf(0L)
    var balanceRefreshing by mutableStateOf(false)
    var totalTokens by mutableLongStateOf(0L)
    val sessions = mutableStateListOf<Conversation>()
    val tasks = mutableStateListOf<PhoneTask>()
    val projects = mutableStateListOf<WorkProject>()
    val current
        get() = sessions.firstOrNull { it.id == selectedId } ?: sessions.first()

    val running
        get() = tasks.firstOrNull { it.id == activeTaskId }

    val busy
        get() = running != null

    val messages
        get() = current.messages

    val steps
        get() =
            running?.steps
                ?: tasks.lastOrNull { it.sessionId == selectedId }?.steps
                ?: mutableStateListOf<String>()

    var question: String
        get() = running?.question.orEmpty()
        set(value) {
            running?.question = value
        }

    val progress
        get() = running?.progress.orEmpty()

    private var context: Context? = null
    private val diskWriter = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val diskLock = Any()
    private var pendingSnapshot: Pair<Context, String>? = null
    private var writing = false

    internal fun awaitPersistence() {
        diskWriter.submit {}.get()
    }

    fun initialize(ctx: Context) {
        awaitPersistence()
        context = ctx.applicationContext
        SettingsPreferences.load(ctx)
        ExperienceSettings.initialize(ctx)
        WorkToolbarHints.initialize(ctx)
        TeamState.load(ctx)
        credentials.clear()
        policy = ConnectionPolicy()
        balance = "未查询"
        balanceUpdatedAt = 0L
        balanceRefreshing = false
        ready = false
        activeTaskId = ""
        sessions.clear()
        tasks.clear()
        projects.clear()
        error = ""
        try {
            val file = AtomicFile(File(ctx.filesDir, "conversations-v3.json"))
            if (file.baseFile.exists()) {
                val root = JSONObject(String(file.readFully(), Charsets.UTF_8))
                selectedId = root.optString("selected")
                petEnabled = root.optBoolean("pet", true)
                petStyle = root.optString("petStyle", "ohjing")
                petSoundEnabled = root.optBoolean("petSound", true)
                theme = root.optString("theme", "official")
                appMode = root.optString("appMode", "work")
                totalTokens = root.optLong("tokens")
                val ps = root.optJSONArray("projects") ?: JSONArray()
                for (i in 0 until ps.length()) {
                    val p = ps.getJSONObject(i)
                    if (p.optString("id").matches(Regex("[a-f0-9-]{36}")))
                        projects.add(
                            WorkProject(p.getString("id"), p.optString("title", "项目")).apply {
                                collapsed = p.optBoolean("collapsed")
                                defaultSandboxId = p.optString("defaultSandboxId")
                            },
                        )
                }
                val values = root.optJSONArray("sessions") ?: JSONArray()
                for (i in 0 until values.length()) {
                    val v = values.getJSONObject(i)
                    val c = Conversation(v.getString("id"), v.optString("title", "新对话"))
                    c.projectId =
                        v.optString("projectId")
                            .takeIf { id -> projects.any { it.id == id } }
                            .orEmpty()
                    c.titleGenerationAttempted = v.optBoolean("titleGenerationAttempted", true)
                    c.updatedAt = v.optLong("updatedAt", System.currentTimeMillis())
                    c.drawerPosition = v.optInt("drawerPosition", -1)
                    c.workMode = WorkMode.from(v.optString("workMode"))
                    c.workPlan =
                        runCatching { WorkPlan.parse(v.optJSONObject("workPlan")) }
                            .getOrDefault(WorkPlan())
                    c.usage = ConversationUsage.from(v.optJSONObject("usage"))
                    c.draft = v.optString("draft")
                    c.modelConnection = v.optString("modelConnection")
                    c.model = v.optString("model", "deepseek-flash")
                    c.effort = v.optString("effort", "low")
                    c.speed = ApiSpeed.saved(v.optString("speed")).id
                    c.childModel = v.optString("childModel", "deepseek-flash")
                    c.childEffort =
                        normalizeEffort(
                            v.optString("childEffort", "low"),
                            child = true,
                            model = c.childModel,
                        )
                    c.childSpeed = ApiSpeed.saved(v.optString("childSpeed")).id
                    c.access = v.optString("access", "ask")
                    if (c.access == "read") c.access = "none"
                    c.phoneTools = v.optBoolean("phone", true)
                    c.fileTools = v.optBoolean("files")
                    c.workspace = v.optString("workspace")
                    val storedTerminal = v.optString("terminalLevel", "app")
                    c.terminalEnabled =
                        v.optBoolean("terminalEnabled") &&
                            storedTerminal !in setOf("sandbox", "isolated")
                    c.terminalLevel =
                        storedTerminal.takeIf {
                            it in setOf("app", "shell", "root", "root_guarded")
                        } ?: "app"
                    c.sandboxId = v.optString("sandboxId")
                    c.sandboxEnabled = v.optBoolean("sandboxEnabled", false)
                    c.browserProvider = BrowserProvider.parse(v.optString("browserProvider"))
                    c.creatorMode = v.optBoolean("creatorMode")
                    c.images.addAll(strings(v.optJSONArray("images")))
                    c.files.addAll(strings(v.optJSONArray("attachments")))
                    val ms = v.optJSONArray("messages") ?: JSONArray()
                    for (j in 0 until ms.length()) {
                        val m = ms.getJSONObject(j)
                        c.messages.add(
                            ChatEntry(
                                m.getString("type"),
                                m.getString("text"),
                                strings(m.optJSONArray("images")),
                                strings(m.optJSONArray("files")),
                                m.optString("taskId"),
                            ),
                        )
                    }
                    sessions.add(c)
                }
                val ts = root.optJSONArray("tasks") ?: JSONArray()
                for (i in 0 until ts.length()) {
                    val v = ts.getJSONObject(i)
                    val t =
                        PhoneTask(
                            v.getString("id"),
                            v.getString("sessionId"),
                            v.getString("text"),
                            strings(v.optJSONArray("images")),
                            v.getString("model"),
                            v.getString("effort"),
                            v.getString("access"),
                            v.optBoolean("phoneTools"),
                            v.optBoolean("fileTools"),
                            v.optString("workspace"),
                            v.optBoolean("terminalEnabled"),
                            v.optString("terminalConfig"),
                            v.optString("projectId"),
                            strings(v.optJSONArray("files")),
                            v.optString("childModel", "deepseek-flash"),
                            normalizeEffort(
                                v.optString("childEffort", "low"),
                                child = true,
                                model = v.optString("childModel", ApiModels.FLASH),
                            ),
                            BrowserProvider.parse(v.optString("browserProvider")).key,
                            v.optBoolean("creatorMode"),
                            v.optString("sandboxId"),
                            v.optBoolean("sandboxOnly"),
                            WorkMode.from(v.optString("workMode")),
                            if (v.has("sandboxIds")) strings(v.optJSONArray("sandboxIds")).toSet()
                            else null,
                        )
                    t.modelConnection = v.optString("modelConnection")
                    t.workPlan =
                        runCatching { WorkPlan.parse(v.optJSONObject("workPlan")) }
                            .getOrDefault(WorkPlan())
                    val checks = v.optJSONArray("verifications") ?: JSONArray()
                    for (j in 0 until minOf(40, checks.length())) t.verifications.add(
                        VerificationRecord.parse(checks.getJSONObject(j)).recovered(),
                    )
                    t.status = v.optString("status")
                    if (t.status in listOf("queued", "running", "waiting", "stopping")) {
                        t.status = "interrupted"
                        t.progress = "进程已结束，任务未自动重试"
                    } else t.progress = v.optString("progress")
                    // Loading must not invent a start/end time or count downtime as execution.
                    t.startedAt = v.optLong("startedAt").coerceAtLeast(0L)
                    t.finishedAt = v.optLong("finishedAt").coerceAtLeast(0L)
                    t.tokens = v.optInt("tokens")
                    t.steps.addAll(strings(v.optJSONArray("steps")))
                    tasks.add(t)
                }
            }
        } catch (_: Exception) {
            val damaged = File(ctx.filesDir, "conversations-v3.json")
            try {
                if (damaged.exists())
                    damaged.copyTo(
                        File(
                            ctx.filesDir,
                            "conversations-v3-corrupt-${System.currentTimeMillis()}.json",
                        ),
                    )
                error = "会话记录读取失败，已备份原文件"
            } catch (_: Exception) {
                error = "会话记录读取失败，无法备份"
                return
            }
            sessions.clear()
            tasks.clear()
        }
        if (SettingsPreferences.lastMode in setOf("work", "chat"))
            appMode = SettingsPreferences.lastMode
        if (SettingsPreferences.start in setOf("work", "chat")) appMode = SettingsPreferences.start
        if (sessions.isEmpty()) {
            val c = Conversation()
            val old = File(ctx.filesDir, "session.jsonl")
            if (old.isFile)
                old.readLines().takeLast(300).forEach {
                    try {
                        val v = JSONObject(it)
                        c.messages.add(ChatEntry(v.getString("type"), v.getString("text")))
                    } catch (_: Exception) {}
                }
            if (c.messages.isNotEmpty()) c.title = "导入的旧会话"
            sessions.add(c)
            selectedId = c.id
        }
        if (sessions.none { it.id == selectedId }) selectedId = sessions.first().id
        queuePaused = false
        persist()
    }

    fun strings(array: JSONArray?) =
        if (array == null) emptyList() else (0 until array.length()).map { array.getString(it) }

    fun switchMode(mode: String) {
        require(mode in setOf("work", "chat"))
        appMode = mode
        // Navigation must not serialize every conversation on the UI thread.
        SettingsPreferences.rememberMode(mode)
    }

    fun persist() {
        val ctx = context ?: return
        SettingsPreferences.rememberMode(appMode)
        val root =
            JSONObject()
                .put("selected", selectedId)
                .put("pet", petEnabled)
                .put("petStyle", petStyle)
                .put("petSound", petSoundEnabled)
                .put("theme", theme)
                .put("appMode", appMode)
                .put("tokens", totalTokens)
                .put("projects", JSONArray(projects.map { it.json() }))
                .put(
                    "tasks",
                    JSONArray(
                        tasks
                            .filter {
                                it.status in listOf("queued", "running", "waiting", "stopping") ||
                                    it in tasks.takeLast(150)
                            }
                            .map { it.json() },
                    ),
                )
        root.put(
            "sessions",
            JSONArray(
                sessions.map { c ->
                    JSONObject()
                        .put("id", c.id)
                        .put("title", c.title)
                        .put("titleGenerationAttempted", c.titleGenerationAttempted)
                        .put("projectId", c.projectId)
                        .put("updatedAt", c.updatedAt)
                        .put("drawerPosition", c.drawerPosition)
                        .put("draft", c.draft)
                        .put("model", c.model)
                        .put("modelConnection", c.modelConnection)
                        .put("workMode", c.workMode.key)
                        .put("workPlan", c.workPlan.json())
                        .put("usage", c.usage.json())
                        .put("effort", c.effort)
                        .put("speed", c.speed)
                        .put("childSpeed", c.childSpeed)
                        .put("childModel", c.childModel)
                        .put("childEffort", c.childEffort)
                        .put("access", c.access)
                        .put("phone", c.phoneTools)
                        .put("files", c.fileTools)
                        .put("workspace", c.workspace)
                        .put("terminalEnabled", c.terminalEnabled)
                        .put("terminalLevel", c.terminalLevel)
                        .put("sandboxEnabled", c.sandboxEnabled)
                        .put("sandboxId", c.sandboxId)
                        .put("browserProvider", c.browserProvider.key)
                        .put("creatorMode", c.creatorMode)
                        .put("images", JSONArray(c.images))
                        .put("attachments", JSONArray(c.files))
                        .put(
                            "messages",
                            JSONArray(
                                c.messages.map {
                                    JSONObject()
                                        .put("type", it.type)
                                        .put("text", it.text)
                                        .put("images", JSONArray(it.images))
                                        .put("files", JSONArray(it.files))
                                        .put("taskId", it.taskId)
                                },
                            ),
                        )
                },
            ),
        )
        synchronized(diskLock) {
            pendingSnapshot = ctx to root.toString()
            if (!writing) {
                writing = true
                diskWriter.execute {
                    while (true) {
                        val next =
                            synchronized(diskLock) {
                                pendingSnapshot.also {
                                    pendingSnapshot = null
                                    if (it == null) writing = false
                                }
                            } ?: break
                        val file = AtomicFile(File(next.first.filesDir, "conversations-v3.json"))
                        var stream: java.io.FileOutputStream? = null
                        try {
                            stream = file.startWrite()
                            stream.write(next.second.toByteArray())
                            file.finishWrite(stream)
                        } catch (_: Exception) {
                            stream?.let { file.failWrite(it) }
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                error = "会话保存失败"
                            }
                        }
                    }
                }
            }
        }
    }

    fun addSession(projectId: String = ""): Conversation {
        val c = Conversation()
        (sessions
                .find { it.id == selectedId }
                ?.let { policy.main(it.model, it.modelConnection) }
                ?.takeIf { it.visible } ?: policy.firstChat())
            ?.let {
                c.modelConnection = it.connection.id
                c.model = it.model.id
                c.effort = it.model.normalizeEffort("low")
            }
        c.projectId = projectId.takeIf { id -> projects.any { it.id == id } }.orEmpty()
        c.sandboxId = projects.firstOrNull { it.id == c.projectId }?.defaultSandboxId.orEmpty()
        c.sandboxEnabled = c.sandboxId.isNotBlank()
        sessions.add(0, c)
        selectedId = c.id
        persist()
        return c
    }

    fun addProject(title: String): WorkProject {
        require(title.isNotBlank()) { "请输入项目名称" }
        val project = WorkProject(title = title.trim().take(60))
        context?.let { MemoryStore(it).read("project", project.id) }
        projects.add(0, project)
        persist()
        return project
    }

    fun moveSession(id: String, projectId: String) {
        changeSessionProject(sessions.first { it.id == id }, projectId)
        persist()
    }

    private fun changeSessionProject(session: Conversation, projectId: String) {
        require(projectId.isEmpty() || projects.any { it.id == projectId }) { "项目不存在" }
        if (session.projectId == projectId) return
        check(
            tasks.none {
                it.sessionId == session.id &&
                    it.status in setOf("queued", "running", "waiting", "stopping")
            },
        ) {
            "请先结束此会话的任务"
        }
        session.projectId = projectId
        session.drawerPosition = -1
    }

    internal fun dropSession(id: String, target: DrawerLanding): Boolean {
        val session = sessions.firstOrNull { it.id == id } ?: return false
        val key = target.key
        val neighbor =
            when (key) {
                is DrawerItem.Chat -> sessions.firstOrNull { it.id == key.id } ?: return false
                is DrawerItem.Group -> null
            }
        if (neighbor === session) return false
        val projectId = neighbor?.projectId ?: key.id
        val currentOrder = sessions.filter { it.projectId == projectId }.inDrawerOrder()
        val newOrder = currentOrder.toMutableList()
        newOrder.remove(session)
        val index =
            if (neighbor == null) 0 else newOrder.indexOf(neighbor) + if (target.after) 1 else 0
        newOrder.add(index, session)
        if (currentOrder == newOrder) return false

        changeSessionProject(session, projectId)
        newOrder.forEachIndexed { position, row -> row.drawerPosition = position }
        projects.firstOrNull { it.id == projectId }?.collapsed = false
        persist()
        return true
    }

    fun removeProject(id: String) {
        check(
            tasks.none {
                it.projectId == id && it.status in setOf("queued", "running", "waiting", "stopping")
            },
        ) {
            "请先结束项目中运行的任务"
        }
        sessions
            .filter { it.projectId == id }
            .forEach {
                it.projectId = ""
                it.drawerPosition = -1
            }
        projects.removeAll { it.id == id }
        // Keep the Markdown file as an inactive local archive; never discard project knowledge
        // silently.
        persist()
    }

    fun select(id: String) {
        if (sessions.any { it.id == id }) {
            selectedId = id
            persist()
        }
    }

    fun receive(type: String, json: String) {
        val value = JSONTokener(json).nextValue()
        when (type) {
            "ready" -> ready = value == true
            "status" ->
                (value as JSONObject).let {
                    configured = it.optBoolean("configured")
                    accessibility = it.optBoolean("accessibility")
                    notifications = it.optBoolean("notifications")
                    overlay = it.optBoolean("overlay")
                }
            "error" -> error = value.toString()
        }
    }
}

package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.harness.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ExtensionSettings(
    conversation: Conversation,
    onCreatePlugin: () -> Unit,
    section: String? = null,
) {
    val context = LocalContext.current
    val harness = remember(context) { HarnessCoordinator.get(context) }
    val manager = harness.extensions
    val jobs = rememberCoroutineScope()
    var kind by remember(section) { mutableStateOf(section ?: "plugins") }
    var projectOnly by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var edit by
        remember(kind, projectOnly, conversation.projectId) { mutableStateOf<JSONObject?>(null) }
    var review by
        remember(kind, projectOnly, conversation.projectId) { mutableStateOf<JSONObject?>(null) }
    var audit by remember { mutableStateOf(false) }
    var removing by
        remember(kind, projectOnly, conversation.projectId) { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    val owner = if (projectOnly) conversation.projectId else ""
    var mutationError by remember(manager, kind, owner, conversation.id) { mutableStateOf("") }
    // Diagnostics belong to this scope and configuration, independently of mutation errors.
    val diagnosticIdentity = remember(manager, kind, owner, conversation.id, revision) { Any() }
    val diagnosticJobs = key(diagnosticIdentity) { rememberCoroutineScope() }
    var testStatus by remember(diagnosticIdentity) { mutableStateOf("") }
    var auditStatus by remember(diagnosticIdentity) { mutableStateOf("") }
    var testing by remember(diagnosticIdentity) { mutableStateOf(false) }
    var readingAudit by remember(diagnosticIdentity) { mutableStateOf(false) }
    val entryResult by
        rememberSettingsData(manager, revision, kind, owner) {
            val entries =
                if (kind in setOf("skills", "plugins")) emptyList()
                else manager.store.list(kind).filter { it.optString("projectId") == owner }
            entries to manager.store.failure
        }
    val entries = entryResult?.getOrNull()?.first.orEmpty()
    fun change(block: (String) -> Unit, saved: () -> Unit = {}) {
        if (busy) return
        val targetKind = kind
        busy = true
        mutationError = ""
        jobs.launch {
            try {
                withContext(Dispatchers.IO) { block(targetKind) }
                revision++
                saved()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutationError = error.message.orEmpty()
            } finally {
                busy = false
            }
        }
    }
    val tabs = listOf("plugins" to "插件", "mcp" to "MCP", "hooks" to "Hooks", "skills" to "Skills")
    if (section == null) PrismSlidingSegments(tabs, kind, { if (!busy) kind = it })
    if (kind == "plugins") {
        PluginSettings(conversation, onCreatePlugin)
        return
    }
    if (kind == "skills") {
        SkillSettings(conversation.projectId)
        return
    }
    if (conversation.projectId.isNotBlank())
        SettingsGroup {
            ToggleSetting("仅当前项目", "关闭时管理所有会话共享的扩展", projectOnly, enabled = !busy) {
                projectOnly = it
            }
        }
    Text(
        if (kind == "mcp") "连接外部工具" else "让工作流自动响应事件",
        fontSize = 18.sp,
        fontWeight = FontWeight.Medium,
    )
    Text(
        if (kind == "mcp") "支持 HTTPS Streamable HTTP。工具独立申请权限；服务端返回内容作为外部数据处理，不授予手机权限。"
        else "支持上下文注入、拦截、参数修改、日志与独立 Sandbox 命令。修改后的操作仍会重新审查。",
        fontSize = 12.sp,
        lineHeight = 20.sp,
        color = WhaleMuted,
    )
    SettingsGroup {
        SettingsLink(
            AppIcons.Add,
            if (kind == "mcp") "添加 MCP" else "添加 Hook",
            if (projectOnly) "作用域：当前项目" else "作用域：全局",
        ) {
            if (busy) return@SettingsLink
            edit =
                JSONObject()
                    .put("id", java.util.UUID.randomUUID().toString())
                    .put("name", "")
                    .put("projectId", if (projectOnly) conversation.projectId else "")
                    .put(
                        "capabilities",
                        JSONArray(
                            if (kind == "mcp") listOf("NETWORK", "MCP_TOOL")
                            else listOf("HOOK_EXEC"),
                        ),
                    )
                    .put("event", "BeforeToolCall")
                    .put("action", "log")
                    .put("match", "*")
                    .put("alwaysAsk", true)
        }
    }
    when {
        entryResult == null -> Text("正在读取扩展…", color = WhaleMuted, style = PrismTypography.footnote)
        entryResult?.isFailure == true ->
            SettingsLink(
                AppIcons.Reset,
                "重新读取扩展",
                entryResult?.exceptionOrNull()?.message.orEmpty(),
            ) {
                revision++
            }
        entries.isEmpty() ->
            DshaCard(padding = PaddingValues(16.dp)) {
                Text("还没有扩展", color = WhaleMuted, style = PrismTypography.footnote)
            }
    }
    entries.forEach { item ->
        DshaCard(padding = PaddingValues(14.dp), spacing = 6.dp) {
            Text(item.getString("name"), fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                if (kind == "mcp") item.optString("url")
                else "${item.optString("event")} · ${item.optString("action")}",
                fontSize = 11.sp,
                color = WhaleMuted,
                maxLines = 2,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DshaButton(
                    style = DshaButtonStyle.Tonal,
                    enabled = !busy,
                    onClick = {
                        if (item.optBoolean("enabled")) {
                            change(
                                { targetKind ->
                                    manager.store.saveFromUser(
                                        targetKind,
                                        JSONObject(item.toString()).put("enabled", false),
                                    )
                                },
                            )
                        } else {
                            mutationError = ""
                            review = JSONObject(item.toString()).put("enabled", true)
                        }
                    },
                ) {
                    DshaButtonLabel(if (item.optBoolean("enabled")) "停用" else "启用")
                }
                DshaButton(
                    style = DshaButtonStyle.Tonal,
                    onClick = { edit = JSONObject(item.toString()) },
                    enabled = !busy,
                ) {
                    DshaButtonLabel("编辑")
                }
                if (kind == "mcp" && item.optBoolean("enabled"))
                    DshaTonalButton(
                        enabled = !busy && !testing,
                        onClick = {
                            if (busy || testing) return@DshaTonalButton
                            val name = item.getString("name")
                            val extensionId = item.getString("id")
                            val task =
                                PhoneTask(
                                    sessionId = conversation.id,
                                    text = "用户测试 MCP",
                                    images = emptyList(),
                                    model = conversation.model,
                                    effort = conversation.effort,
                                    access = "full",
                                    phoneTools = false,
                                    fileTools = false,
                                    workspace = "",
                                    projectId = conversation.projectId,
                                )
                            testing = true
                            testStatus = "$name · 连接中…"
                            diagnosticJobs.launch {
                                try {
                                    val result =
                                        manager.mcp(
                                            task,
                                            extensionId,
                                            null,
                                            JSONObject(),
                                        ) { _, _ ->
                                            false
                                        }
                                    testStatus =
                                        "$name · 已连接 · ${result.getJSONArray("tools").length()} 个工具"
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Exception) {
                                    testStatus = "$name · ${error.message.orEmpty()}"
                                } finally {
                                    testing = false
                                }
                            }
                        },
                    ) {
                        DshaButtonLabel("测试")
                    }
                DshaTonalButton(
                    onClick = {
                        mutationError = ""
                        removing = item
                    },
                    enabled = !busy,
                ) {
                    DshaButtonLabel("删除", color = WhaleMuted)
                }
            }
        }
    }
    val storeFailure = entryResult?.getOrNull()?.second.orEmpty()
    if (storeFailure.isNotBlank()) Text(storeFailure, color = Color(0xFFB17A2C), fontSize = 12.sp)
    if (mutationError.isNotBlank())
        Text(mutationError, color = WhaleMuted, fontSize = 12.sp, lineHeight = 19.sp)
    if (testStatus.isNotBlank())
        Text(testStatus, color = WhaleMuted, fontSize = 12.sp, lineHeight = 19.sp)
    SettingsSection("权限与记录")
    SettingsGroup {
        SettingsLink(AppIcons.Shield, "统一权限规则", "DENY 优先 · 扩展可单独限制") { audit = true }
        SettingsLink(
            AppIcons.Description,
            "最近扩展记录",
            if (readingAudit) "正在读取扩展记录…" else "不记录密钥、工具参数和命令输出",
        ) {
            if (readingAudit) return@SettingsLink
            readingAudit = true
            auditStatus = "正在读取扩展记录…"
            diagnosticJobs.launch {
                try {
                    loadSettingsData {
                        manager.store
                            .audit()
                            .let { a ->
                                (maxOf(0, a.length() - 10) until a.length())
                                    .reversed()
                                    .joinToString(
                                        "\n",
                                    ) {
                                        a.getJSONObject(it).let { row ->
                                            "${row.optString("event")} · ${row.optString("status")}"
                                        }
                                    }
                            }
                            .ifBlank { "暂无记录" }
                    }
                        .onSuccess { auditStatus = it }
                        .onFailure { auditStatus = it.message.orEmpty() }
                } finally {
                    readingAudit = false
                }
            }
        }
    }
    if (auditStatus.isNotBlank())
        Text(auditStatus, color = WhaleMuted, fontSize = 12.sp, lineHeight = 19.sp)
    edit?.let { item ->
        val targetKind = kind
        ExtensionEditor(kind, item, close = { edit = null }) { saved, token ->
            withContext(Dispatchers.IO) {
                if (token != null) manager.secrets.set(saved.getString("id"), token)
                manager.store.saveFromUser(targetKind, saved.put("enabled", false))
            }
            edit = null
            mutationError = ""
            review = saved.put("enabled", true)
            revision++
        }
    }
    review?.let { item ->
        WhaleSheet(
            "启用 ${item.optString("name")}？",
            "仅授予下面列出的能力。主 Agent 的权限不会自动传给扩展。",
            { if (!busy) review = null },
        ) {
            ExtensionStore.capabilities(item).forEach {
                Text(
                    it.name,
                    fontFamily = DshaFonts.mono,
                    color = WhaleBlue,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 5.dp),
                )
            }
            if (kind == "hooks" && item.optString("action") == "command")
                Text(
                    "命令在干净的临时虚拟机内运行；只导入获准的当前工作副本，不读取主环境中的其他文件。",
                    fontSize = 12.sp,
                    lineHeight = 20.sp,
                    color = WhaleMuted,
                )
            if (mutationError.isNotBlank())
                Text(mutationError, color = Color(0xFFB17A2C), fontSize = 12.sp)
            DshaActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DshaTonalButton(onClick = { review = null }, enabled = !busy) {
                    DshaButtonLabel("取消")
                }
                DshaTonalButton(
                    enabled = !busy,
                    onClick = {
                        change(
                            { targetKind ->
                                manager.store.saveFromUser(targetKind, item, approved = true)
                            },
                            { review = null },
                        )
                    },
                ) {
                    DshaButtonLabel("允许并启用")
                }
            }
        }
    }
    removing?.let { item ->
        WhaleSheet(
            "删除 " + item.optString("name") + "？",
            "将移除此配置及其授权凭据。",
            { if (!busy) removing = null },
        ) {
            if (mutationError.isNotBlank())
                Text(mutationError, color = Color(0xFFB17A2C), fontSize = 12.sp)
            DshaActionRow {
                DshaTonalButton(onClick = { removing = null }, enabled = !busy) {
                    DshaButtonLabel("取消")
                }
                DshaTonalButton(
                    enabled = !busy,
                    onClick = {
                        change(
                            { targetKind ->
                                manager.store.deleteFromUser(targetKind, item.getString("id"))
                                manager.secrets.set(item.getString("id"), "")
                            },
                            { removing = null },
                        )
                    },
                ) {
                    DshaButtonLabel("删除")
                }
            }
        }
    }
    if (audit) PermissionRulesEditor(harness.permissions) { audit = false }
}

@Composable
private fun ExtensionEditor(
    kind: String,
    item: JSONObject,
    close: () -> Unit,
    save: suspend (JSONObject, String?) -> Unit,
) {
    var name by remember { mutableStateOf(item.optString("name")) }
    var url by remember { mutableStateOf(item.optString("url")) }
    var token by remember { mutableStateOf("") }
    var replaceToken by remember { mutableStateOf(false) }
    var config by remember {
        mutableStateOf(
            JSONObject(item.toString())
                .apply {
                    remove("id")
                    remove("name")
                    remove("projectId")
                    remove("enabled")
                    remove("approvedCapabilities")
                }
                .toString(2),
        )
    }
    var ask by remember { mutableStateOf(item.optBoolean("alwaysAsk", true)) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val jobs = rememberCoroutineScope()
    SettingsEditorPage(if (kind == "mcp") "MCP 连接" else "Hook 配置", close = { if (!busy) close() }) {
        DshaCard(spacing = 10.dp) {
            DshaInputField("名称", name, { name = it }, enabled = !busy)
            if (kind == "mcp") {
                DshaInputField("HTTPS MCP 地址", url, { url = it }, enabled = !busy)
                DshaInputField(
                    "Bearer Token · 留空保留原密钥",
                    token,
                    {
                        token = it
                        replaceToken = true
                    },
                    secret = true,
                    enabled = !busy,
                )
                ToggleSetting("每次工具调用先确认", "关闭表示信任此服务器的工具；统一权限 DENY 仍然生效", ask, enabled = !busy) {
                    ask = it
                }
            } else {
                Text(
                    "event：BeforeAgentStart / AfterAgentFinish / BeforeToolCall / AfterToolCall / BeforeFileWrite / AfterFileWrite / BeforeCommand / AfterCommand\naction：log / context / deny / modify / command\ncontext 与 deny 使用 text；modify 使用 arguments；命令使用 command，并声明 SANDBOX_EXEC。",
                    fontSize = 11.sp,
                    lineHeight = 18.sp,
                    color = WhaleMuted,
                )
                DshaInputField(
                    "JSON 配置",
                    config,
                    { config = it },
                    lines = 6,
                    code = true,
                    enabled = !busy,
                )
            }
            if (error.isNotBlank()) Text(error, color = Color(0xFFB17A2C), fontSize = 12.sp)
        }
        DshaActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DshaTonalButton(onClick = close, enabled = !busy) { DshaButtonLabel("取消") }
            DshaTonalButton(
                enabled = !busy,
                onClick = {
                    if (busy) return@DshaTonalButton
                    error = ""
                    runCatching {
                        val value =
                            if (kind == "mcp")
                                JSONObject()
                                    .put("url", url.trim())
                                    .put("alwaysAsk", ask)
                                    .put("capabilities", JSONArray(listOf("NETWORK", "MCP_TOOL")))
                            else JSONObject(config)
                        value
                            .put("id", item.getString("id"))
                            .put("name", name.trim())
                            .put("projectId", item.optString("projectId"))
                        require(name.isNotBlank()) { "请输入名称" }
                        if (kind == "mcp") McpClient.validateEndpoint(url.trim())
                        val secret = if (kind == "mcp" && replaceToken) token.trim() else null
                        busy = true
                        jobs.launch {
                            try {
                                save(value, secret)
                            } catch (failure: CancellationException) {
                                throw failure
                            } catch (failure: Exception) {
                                error = failure.message.orEmpty()
                            } finally {
                                busy = false
                            }
                        }
                    }
                        .onFailure { error = it.message.orEmpty() }
                },
            ) {
                DshaButtonLabel("保存并检查权限")
            }
        }
    }
}

@Composable
private fun PermissionRulesEditor(manager: PermissionManager, close: () -> Unit) {
    var text by remember { mutableStateOf(manager.export()) }
    var error by remember { mutableStateOf(manager.loadFailure) }
    var busy by remember { mutableStateOf(false) }
    val jobs = rememberCoroutineScope()
    WhaleSheet(
        "统一权限规则",
        "JSON 数组。可设置 scope、owner、capability、resource、effect，及可选 actor / extensionId。所有命中的 DENY 优先于 ALLOW。",
        { if (!busy) close() },
    ) {
        Text(
            "例如：{\"id\":\"no-root\",\"scope\":\"GLOBAL\",\"capability\":\"ROOT_EXEC\",\"effect\":\"DENY\",\"resource\":\"*\"}",
            fontSize = 10.sp,
            lineHeight = 16.sp,
            color = WhaleMuted,
        )
        DshaInputField(
            "权限规则",
            text,
            { text = it },
            Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 340.dp),
            lines = 6,
            code = true,
            enabled = !busy,
        )
        if (error.isNotBlank()) Text(error, fontSize = 12.sp, color = Color(0xFFB17A2C))
        DshaActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DshaTonalButton(onClick = close, enabled = !busy) { DshaButtonLabel("取消") }
            DshaTonalButton(
                enabled = !busy,
                onClick = {
                    if (busy) return@DshaTonalButton
                    val updated = text
                    busy = true
                    error = ""
                    jobs.launch {
                        try {
                            withContext(Dispatchers.IO) { manager.saveFromUser(updated) }
                            close()
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (failure: Exception) {
                            error = failure.message.orEmpty()
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                DshaButtonLabel("保存")
            }
        }
    }
}

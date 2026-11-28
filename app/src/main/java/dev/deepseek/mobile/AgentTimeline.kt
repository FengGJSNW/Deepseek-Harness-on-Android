package dev.deepseek.mobile

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

internal object ReasoningState {
    var selected by mutableStateOf<ChatEntry?>(null)
        private set

    var owner by mutableStateOf("")
        private set

    private var liveText: (() -> String)? = null

    fun open(entry: ChatEntry, agent: String = "", source: (() -> String)? = null) {
        liveText = source
        selected = entry
        owner = agent
    }

    fun close() {
        selected = null
        liveText = null
    }

    fun text(): String {
        liveText?.let {
            return it()
        }
        val messages =
            if (owner.isBlank()) AssistantState.current.messages
            else TeamState.agents.firstOrNull { it.id == owner }?.messages
        return if (selected?.type == "stream_reasoning")
            messages?.lastOrNull { it.type in setOf("stream_reasoning", "reasoning") }?.text
                ?: selected?.text.orEmpty()
        else selected?.text.orEmpty()
    }
}

/** Task IDs keep replies with their originating prompt even when later prompts are queued. */
internal fun conversationGroups(messages: List<ChatEntry>): List<List<ChatEntry>> {
    val buckets = linkedMapOf<String, MutableList<ChatEntry>>()
    var current = "legacy-0"
    var legacy = 0
    messages.forEach { entry ->
        if (entry.taskId.isNotBlank()) current = "task-${entry.taskId}"
        else if (entry.type == "user") current = "legacy-${++legacy}"
        buckets.getOrPut(current) { mutableListOf() }.add(entry)
    }
    return buckets.values.flatMap { entries ->
        if (entries.first().type == "user")
            listOf(listOf(entries.first()), entries.drop(1)).filter { it.isNotEmpty() }
        else listOf(entries.toList())
    }
}

internal fun conversationGroupKeys(groups: List<List<ChatEntry>>): List<String> {
    val counts = mutableMapOf<String, Int>()
    return groups.mapIndexed { index, entries ->
        val task = entries.firstOrNull { it.taskId.isNotBlank() }?.taskId
        if (task == null) "legacy:$index"
        else {
            val ordinal = counts.getOrDefault(task, 0)
            counts[task] = ordinal + 1
            "$task:$ordinal"
        }
    }
}

/** Merge provider chunks within one activity block; never merge across an interim reply. */
internal fun mergedTimelineReasoning(entries: List<ChatEntry>): ChatEntry? {
    val parts = entries.filter {
        it.type in setOf("reasoning", "stream_reasoning") && it.text.isNotBlank()
    }
    if (parts.isEmpty()) return null
    return parts.last().copy(text = parts.joinToString("\n\n") { it.text })
}

@Composable
internal fun AgentTimeline(
    entries: List<ChatEntry>,
    name: String = AgentIdentity.name,
    showHeader: Boolean = true,
    owner: String = "",
    completed: Boolean = false,
    taskStatus: String? = null,
    startedAt: Long = 0L,
    finishedAt: Long = 0L,
) {
    val timelineStatus = taskStatus ?: if (completed) "done" else ""
    val settled = completed || timelineStatus in setOf("done", "failed", "cancelled", "interrupted")
    val presented =
        remember(entries, settled) { if (settled) workArtifactEntries(entries) else entries }
    val presentation = remember(presented) { completedWorkTimeline(presented) }
    var showDetails by remember(settled) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.foundation.text.selection.DisableSelection {
            if (showHeader) AgentMessageHeader(name)
            if (settled) {
                Text(
                    workDurationLabel(startedAt, finishedAt),
                    color = WhaleMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 4.dp).testTag("work-duration"),
                )
                if (timelineStatus in setOf("failed", "cancelled", "interrupted"))
                    Text(activityStatusLabel(timelineStatus), color = WhaleMuted, fontSize = 12.sp)
                if (presentation.details.isNotEmpty())
                    DisclosureHeader(
                        "工作详情",
                        showDetails,
                        Modifier.testTag("work-details-toggle"),
                        compact = true,
                        onClick = { showDetails = !showDetails },
                    )
            }
        }
        if (settled) {
            DisclosureBody(showDetails, Modifier.testTag("work-details")) {
                WorkTimelineContent(presentation.details, owner, timelineStatus, "history")
            }
            WorkTimelineContent(presentation.report, owner, timelineStatus, "report")
        } else {
            WorkTimelineContent(presented, owner, timelineStatus, "live")
        }
    }
}

@Composable
internal fun ToolGroup(entries: List<ChatEntry>, framed: Boolean = true, taskStatus: String = "") {
    var expanded by remember { mutableStateOf(false) }
    var detail by remember { mutableIntStateOf(-1) }
    val readingAction = LocalConversationReadingAction.current
    val statuses = entries.map { entry ->
        val status =
            if (entry.type == "terminal")
                AgentService.current?.terminal?.runs?.get(entry.text)?.status.orEmpty()
            else runCatching { JSONObject(entry.text).optString("status") }.getOrDefault("")
        workActivityStatus(status, taskStatus)
    }
    val labels = entries.mapIndexed { index, entry ->
        if (entry.type == "terminal") {
            val run = AgentService.current?.terminal?.runs?.get(entry.text)
            workActivityLabel("terminal_exec", statuses[index]) { key ->
                if (key == "command") run?.command.orEmpty() else ""
            }
        } else {
            val data = runCatching { JSONObject(entry.text) }.getOrNull()
            val args = data?.optJSONObject("args")
            workActivityLabel(data?.optString("name").orEmpty(), statuses[index]) { key ->
                (args?.opt(key) as? String).orEmpty()
            }
        }
    }
    val focused = labels.getOrNull(workActivityFocus(statuses))
    val active = statuses.any {
        workStatusPhase(it) in setOf(WorkStatusPhase.ACTIVE, WorkStatusPhase.QUEUED)
    }

    LaunchedEffect(active) {
        if (!active) {
            expanded = false
            detail = -1
        }
    }
    val failures = statuses.count { workStatusPhase(it) == WorkStatusPhase.FAILED }
    val stopped = statuses.count { it in setOf("cancelled", "interrupted", "stopped") }
    val summary =
        "${entries.size} 项" +
            (if (failures > 0) " · $failures 失败" else "") +
            (if (stopped > 0) " · $stopped 已停止" else "")
    ActivityCard(Modifier.testTag("tool-group"), framed) {
        DisclosureHeader(
            if (active) focused?.text ?: "正在执行" else "执行了 ${entries.size} 项操作",
            expanded,
            Modifier.testTag("tool-group-toggle"),
            compact = !framed,
            detail = if (active) summary else summary.substringAfter(" 项", "").removePrefix(" · "),
            statusKind = if (active) focused?.kind ?: WorkStatusKind.TOOL else WorkStatusKind.TOOL,
            status =
                when {
                    active -> focused?.status.orEmpty()
                    failures > 0 -> "failed"
                    stopped > 0 -> "interrupted"
                    statuses.all { workStatusPhase(it) == WorkStatusPhase.COMPLETED } -> "done"
                    else -> ""
                },
            onClick = { expanded = !expanded },
        )
        DisclosureBody(expanded, Modifier.testTag("tool-group-body")) {
            ActivityDetailRail {
                Column(Modifier.padding(end = 3.dp, bottom = 4.dp)) {
                    entries.forEachIndexed { i, entry ->
                        val label = labels[i]
                        val status = label.status
                        val kind = label.kind
                        val interactions = remember {
                            androidx.compose.foundation.interaction.MutableInteractionSource()
                        }
                        Row(
                            Modifier.fillMaxWidth()
                                .dshaPressFeedback(interactions, shape = ContinuousShape(8.dp))
                                .clickable(interactionSource = interactions, indication = null) {
                                    readingAction()
                                    detail = if (detail == i) -1 else i
                                }
                                .heightIn(min = 36.dp)
                                .padding(vertical = 6.dp, horizontal = 4.dp)
                                .testTag("tool-row-$i"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WorkStatusIcon(kind, status, Modifier.size(15.dp))
                            WorkStatusText(
                                label.text,
                                status,
                                Modifier.weight(1f).padding(horizontal = 8.dp),
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Normal,
                                fontFamily =
                                    if (kind == WorkStatusKind.TERMINAL) DshaFonts.mono
                                    else DshaFonts.family(FontRole.UI),
                            )
                            Text(
                                activityStatusLabel(status),
                                Modifier.padding(end = 7.dp),
                                fontSize = 10.sp,
                                color =
                                    if (status in setOf("failed", "denied", "error"))
                                        androidx.compose.ui.graphics.Color(0xFFB14940)
                                    else WhaleMuted,
                            )
                            DisclosureChevron(detail == i)
                        }
                        DisclosureBody(detail == i, Modifier.testTag("tool-detail-$i")) {
                            Box(Modifier.padding(bottom = 8.dp)) {
                                if (entry.type == "terminal") TerminalCard(entry.text)
                                else ToolDetail(entry)
                            }
                        }
                        if (i < entries.lastIndex)
                            HorizontalDivider(color = ReadingStyle.workLine, thickness = .5.dp)
                    }
                }
            }
        }
    }
}

private fun executionLabel(record: JSONObject) =
    record.optJSONObject("result")?.optString("executor").orEmpty().ifBlank {
        toolLabel(record.optString("name"))
    }

internal fun toolLabel(name: String) =
    Operation.tools.find { it.method == name }?.title
        ?: mapOf(
            "terminal_status" to "检查终端连接",
            "observe" to "查看屏幕",
            "tap" to "点击",
            "swipe" to "滑动",
            "input_text" to "输入文字",
            "workspace_read" to "读取文件",
            "workspace_write" to "写入文件",
            "workspace_list" to "列出文件",
            "memory_read" to "读取记忆",
            "memory_write" to "更新记忆",
            "browser_open" to "打开网页",
            "browser_search" to "搜索网页",
            "browser_fetch" to "读取网页正文",
            "plugin_manager" to "管理 Agent 插件",
            "plugin_call" to "运行 Agent 插件",
            "browser_snapshot" to "查看网页",
            "browser_source" to "查看网页源码",
            "browser_act" to "操作网页",
            "spawn_agent" to "启动子智能体",
            "wait_agent" to "收集智能体结果",
            "send_agent" to "追加说明",
            "stop_agent" to "停止子智能体",
            "publish_file" to "发布文件",
            "attachment_read" to "读取附件",
            "wait" to "等待",
            "ask_user" to "等待回复",
        )[name]
        ?: name

@Composable
private fun ToolDetail(entry: ChatEntry) {
    val data = runCatching { JSONObject(entry.text) }.getOrDefault(JSONObject())
    var full by remember { mutableStateOf(false) }
    var outputFull by remember { mutableStateOf(false) }
    val args = data.optJSONObject("args")?.takeIf { it.length() > 0 }?.toString(2).orEmpty()
    val result = data.opt("result")?.toString() ?: data.optString("summary", "执行中…")
    var argsOverflow by remember(entry.text) { mutableStateOf(false) }
    var outputOverflow by remember(entry.text) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth()
            .background(ReadingStyle.workSurface, ContinuousShape(12.dp))
            .animateContentSize(UiSpring.disclosure())
            .padding(12.dp),
    ) {
        Text(executionLabel(data), fontSize = 12.sp)
        if (
            Operation.tools.any { it.method == data.optString("name") } &&
                data.optString("status") == "failed"
        ) {
            val navigate = LocalSettingsNavigation.current
            DshaTextButton(onClick = { navigate("agents") }) { DshaButtonLabel("打开多模态模型设置") }
        }
        if (args.isNotBlank())
            SelectionContainer {
                Text(
                    args,
                    onTextLayout = { if (!full) argsOverflow = it.hasVisualOverflow },
                    fontFamily = DshaFonts.mono,
                    lineHeight = 18.sp,
                    maxLines = if (full) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 11.sp,
                )
            }
        if (full || argsOverflow)
            DshaButton(style = DshaButtonStyle.Tonal, onClick = { full = !full }) {
                DshaButtonLabel(
                    if (full) "收起参数" else "查看完整参数",
                    fontSize = 11.sp,
                    color = WhaleMuted,
                )
            }
        SelectionContainer {
            Text(
                result,
                onTextLayout = { if (!outputFull) outputOverflow = it.hasVisualOverflow },
                fontFamily = DshaFonts.mono,
                lineHeight = 18.sp,
                maxLines = if (outputFull) Int.MAX_VALUE else 8,
                overflow = TextOverflow.Ellipsis,
                fontSize = 11.sp,
            )
        }
        DshaActionRow {
            if (outputFull || outputOverflow)
                DshaButton(style = DshaButtonStyle.Tonal, onClick = { outputFull = !outputFull }) {
                    DshaButtonLabel(
                        if (outputFull) "收起结果" else "展开结果",
                        fontSize = 11.sp,
                        color = WhaleMuted,
                    )
                }
            if (data.optString("name").startsWith("browser_"))
                DshaTonalButton(
                    onClick = {
                        if (OfficialWebTool.fromMethod(data.optString("name")) != null) {
                            WorkspaceState.open(WorkspaceTab.OfficialBrowser(data.optString("id")))
                            return@DshaTonalButton
                        }
                        val id =
                            data.optJSONObject("result")?.optString("tab").orEmpty().ifBlank {
                                data.optJSONObject("args")?.optString("tab").orEmpty()
                            }
                        val tab =
                            BrowserState.tabs.firstOrNull {
                                it.id == id && it.sessionId == AssistantState.selectedId
                            }
                        WorkspaceState.open(
                            tab?.let { WorkspaceTab.Web(it.id) } ?: WorkspaceTab.Browser,
                        )
                    },
                ) {
                    DshaButtonLabel("查看网页", fontSize = 11.sp, color = WhaleMuted)
                }
        }
        Text(
            activityStatusLabel(data.optString("status")),
            Modifier.align(Alignment.End).padding(top = 8.dp),
            fontSize = 10.sp,
            color = if (data.optString("status") == "failed") Color(0xFFB14940) else WhaleMuted,
        )
    }
}

@Composable
internal fun ReasoningIsland() {
    if (ReasoningState.selected == null || ExperienceSettings.reasoningMode != "island") return
    WhaleSheet("思考", close = ReasoningState::close) {
        SelectionContainer {
            Text(
                ReasoningState.text(),
                Modifier.fillMaxWidth(),
                fontFamily = DshaFonts.family(FontRole.UI),
                fontSize = 13.sp,
                lineHeight = 21.sp,
            )
        }
    }
}

/** Shares the chat island's horizontal margins; never extends above the upper third. */
@Composable
internal fun BoxScope.ReasoningBubble() {
    if (ReasoningState.selected == null || ExperienceSettings.reasoningMode != "bubble") return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Surface(
            Modifier.align(Alignment.BottomCenter)
                .padding(horizontal = 12.dp)
                .padding(bottom = 150.dp)
                .fillMaxWidth()
                .heightIn(max = (maxHeight * (2f / 3f) - 150.dp).coerceAtLeast(64.dp)),
            shape = ContinuousShape(26.dp),
            color = Color.White,
            border = BorderStroke(1.dp, WhaleLine),
            shadowElevation = 16.dp,
        ) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AgentAvatar(40.dp)
                    Text(
                        "${AgentIdentity.name}的思考",
                        Modifier.weight(1f).padding(start = 8.dp),
                        fontSize = 12.sp,
                        color = WhaleMuted,
                    )
                    SmallIcon(AppIcons.Close, "关闭思考气泡", action = ReasoningState::close)
                }
                SelectionContainer {
                    Text(
                        ReasoningState.text(),
                        Modifier.weight(1f, false).verticalScroll(rememberScrollState()),
                        fontSize = 13.sp,
                        lineHeight = 21.sp,
                    )
                }
            }
        }
    }
}

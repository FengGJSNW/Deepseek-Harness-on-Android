package dev.deepseek.mobile

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.terminal.*

@Composable
internal fun TerminalCard(id: String) {
    val manager = AgentService.current?.terminal
    val run = manager?.runs?.get(id)
    if (run == null) {
        Text("终端记录暂不可用", color = WhaleMuted, fontSize = 12.sp)
        return
    }
    var commandExpanded by remember(id) { mutableStateOf(false) }
    var commandOverflow by remember(id) { mutableStateOf(false) }
    var outputExpanded by remember(id) { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val outputHeight by
        animateDpAsState(
            if (outputExpanded) 420.dp else 125.dp,
            UiSpring.disclosure(),
            label = "terminal-output-height",
        )
    Column(
        Modifier.fillMaxWidth()
            .background(ReadingStyle.workSurface, ContinuousShape(16.dp))
            .border(.7.dp, ReadingStyle.workLine, ContinuousShape(16.dp))
            .padding(12.dp),
    ) {
        if (run.level == "sandbox")
            Text(
                "Linux Sandbox",
                fontSize = 10.sp,
                color = WhaleMuted,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        Row(verticalAlignment = Alignment.Top) {
            SelectionContainer(Modifier.weight(1f)) {
                Text(
                    "$ ${run.command}",
                    onTextLayout = { if (!commandExpanded) commandOverflow = it.hasVisualOverflow },
                    fontFamily = DshaFonts.mono,
                    color = WhaleInk,
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    maxLines = if (commandExpanded) Int.MAX_VALUE else 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            LiquidMenuAnchor(
                copying,
                { copying = false },
                toggleAnchor = true,
                anchor = {
                    DshaIconButton("复制命令或执行结果", { copying = !copying }, size = 30.dp) {
                        Icon(AppIcons.ContentCopy, null, Modifier.size(15.dp), tint = WhaleMuted)
                    }
                },
            ) {
                GlassMenuRow(AppIcons.Terminal, "复制命令") {
                    clipboard.setText(AnnotatedString(run.command))
                    copying = false
                }
                GlassMenuRow(AppIcons.Description, "复制执行结果") {
                    clipboard.setText(
                        AnnotatedString(
                            run.output + if (run.stderr.isBlank()) "" else "\n" + run.stderr,
                        ),
                    )
                    copying = false
                }
            }
        }
        if (commandExpanded || commandOverflow)
            DshaButton(
                style = DshaButtonStyle.Tonal,
                onClick = { commandExpanded = !commandExpanded },
            ) {
                DshaButtonLabel(if (commandExpanded) "收起命令" else "完整命令")
            }
        SelectionContainer {
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = outputHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    run.output.ifBlank { if (run.status == "running") "等待输出…" else "（无标准输出）" },
                    fontFamily = DshaFonts.mono,
                    color = WhaleInk,
                    fontSize = 11.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    softWrap = false,
                )
                if (run.stderr.isNotBlank())
                    Text(
                        run.stderr,
                        fontFamily = DshaFonts.mono,
                        color = Color(0xFFB05B50),
                        fontSize = 11.sp,
                    )
            }
        }
        if (run.stage == "runtime" && run.level == "sandbox") {
            val runtimeStates by manager.harness.runtimes.states.collectAsState()
            val session = AssistantState.sessions.firstOrNull { it.id == run.sessionId }
            val domainKey =
                if (session?.projectId?.isNotBlank() == true) "project:${session.projectId}"
                else "session:${run.sessionId}"
            Text(
                runtimeStates[domainKey]?.detail ?: "准备运行环境…",
                fontSize = 11.sp,
                color = WhaleMuted,
            )
        }
        if (run.reason.isNotBlank())
            Text(
                run.reason,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                fontSize = 10.sp,
                color = WhaleMuted,
            )
        if (run.executionStarted == false && run.status in setOf("failed", "denied"))
            Text("命令未启动 · ${run.errorCode}", fontSize = 10.sp, color = Color(0xFFB05B50))
        run.verifiedUid?.let { Text("执行通道 UID $it", fontSize = 10.sp, color = WhaleMuted) }
        DshaActionRow {
            if (outputExpanded || run.output.count { it == '\n' } > 6 || run.output.length > 1200)
                DshaButton(
                    style = DshaButtonStyle.Tonal,
                    onClick = { outputExpanded = !outputExpanded },
                ) {
                    DshaButtonLabel(if (outputExpanded) "收起输出" else "展开输出")
                }
            if (run.status in setOf("running", "reviewing", "waiting"))
                DshaButton(onClick = { manager.stop(id) }, style = DshaButtonStyle.Danger) {
                    DshaButtonLabel("停止")
                }
            Text(
                (if (run.exitCode != null) "exit ${run.exitCode} · " else "") +
                    when (run.status) {
                        "completed" -> "已完成"
                        "running" -> "运行中"
                        "reviewing" -> "审查中"
                        "waiting" -> "等待批准"
                        "denied" -> "已拒绝"
                        "cancelled" -> "已停止"
                        "failed" -> "执行失败"
                        "interrupted" -> "已中断"
                        else -> "执行结束"
                    },
                modifier = Modifier.align(Alignment.CenterVertically),
                fontSize = 10.sp,
                color = WhaleMuted,
            )
        }
    }
}

@Composable
internal fun TerminalSettingsSheet(
    c: Conversation,
    initialTab: String = "environment",
    close: () -> Unit,
) {
    val context = LocalContext.current
    val manager = AgentService.current?.terminal
    val store = remember(context) { TerminalConfigStore(context) }
    var tab by remember { mutableStateOf(initialTab) }
    val editors = remember { mutableMapOf<String, MutableState<String>>() }
    var text by
        remember(c.terminalLevel, tab) {
            editors.getOrPut("${c.terminalLevel}/$tab") {
                mutableStateOf(
                    when (tab) {
                        "json" -> store.load(c.terminalLevel).rules
                        "toml" -> store.load(c.terminalLevel).reviewer
                        else -> ""
                    },
                )
            }
        }
    var message by remember { mutableStateOf("") }
    var inspectCommand by remember { mutableStateOf("pwd; ls") }
    val clipboard = LocalClipboardManager.current
    WhaleSheet("对话终端", "运行权限和执行审批分开选择。设置用于之后提交的任务。", close) {
        DshaSegments(
            options = listOf("environment" to "运行环境", "json" to "命令 JSON", "toml" to "审查 TOML"),
            selected = tab,
            onSelect = {
                tab = it
                message = ""
            },
        )
        if (tab == "environment") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("终端环境", Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                SandboxSwitch(c)
            }
            TerminalGroupLabel("手机环境")
            SettingsGroup(showDividers = false) {
                phoneTerminalChoices(c).forEach { level ->
                    val title = terminalOptionTitle(level)
                    DshaInteractiveRow(
                        terminalIcon(level.key),
                        title.text,
                        listOf(title.status, terminalPolicyDetail(level))
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        selected = c.terminalLevel == level.key,
                        tint = terminalColor(level.key),
                        strikeTitle = title.unauthorized,
                        singleLineTitle = true,
                        compact = true,
                    ) {
                        selectTerminalLevel(context, c, level)
                    }
                }
            }
            if (c.sandboxEnabled) {
                HorizontalDivider(color = WhaleLine)
                TerminalGroupLabel("Sandbox 环境")
                SandboxSelection(c)
            }
            val level = TerminalLevel.of(c.terminalLevel)
            val home = manager?.workspace(level, c.id).orEmpty()
            SelectionContainer {
                Text(
                    home,
                    fontSize = 10.sp,
                    color = WhaleMuted,
                    fontFamily = DshaFonts.mono,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
            Text(
                when (level) {
                    TerminalLevel.SANDBOX ->
                        "项目或会话独立的 Linux 环境。工具与包修改保存在当前环境；命令使用独立工作树，完成后可查看并合并。首次准备会下载并校验发行版与工具。"
                    TerminalLevel.ISOLATED ->
                        "虚拟路径映射到应用私有文件。仅当前会话可写，其他会话文件只读；不暴露 API Key、审查配置或会话数据库。不运行外部程序。"
                    TerminalLevel.APP ->
                        "以本应用 UID 运行真实 sh；其他应用私有目录由 Android 隔离。系统允许的共享文件仍可能可访问。JSON 文件规则是命令预检，不是额外的内核沙箱。"
                    TerminalLevel.SHELL ->
                        "授权后自动绑定并验证 UID 2000；Shizuku 以 Root 启动时，先将独立执行进程降为 Shell 身份。"
                    TerminalLevel.ROOT_GUARDED ->
                        "只允许当前会话工作区可写；隔离 /proc、/dev，禁用网络和提权通道。需要内核、Root 管理器与 SELinux 支持；任一隔离步骤失败直接拒绝。"
                    TerminalLevel.ROOT -> "由 Magisk、SukiSU Ultra 等管理器授予 UID 0。与完全访问模式组合时，命令跳过双重审查。"
                },
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = WhaleMuted,
            )
            if (
                level in setOf(TerminalLevel.SHELL, TerminalLevel.ROOT, TerminalLevel.ROOT_GUARDED)
            ) {
                manager?.connections?.let { TerminalConnectionPanel(level, it) }
            }
            Spacer(Modifier.height(18.dp))
            DshaInputField(
                "命令预检（不执行、不联网）",
                inspectCommand,
                { inspectCommand = it },
                lines = 2,
                maxLines = 3,
                code = true,
            )
            DshaActionRow {
                DshaTonalButton(
                    onClick = {
                        try {
                            val result =
                                TerminalPolicy(store.load(c.terminalLevel).rules).let {
                                    if (c.terminalLevel == "sandbox")
                                        it.inspectSandbox(inspectCommand, home, home)
                                    else it.inspect(inspectCommand, home, home)
                                }
                            message =
                                "${result.decision}\n${result.reasons.joinToString("\n").ifBlank { "静态检查通过，执行时仍需独立审查" }}"
                        } catch (e: Exception) {
                            message = e.message.orEmpty()
                        }
                    },
                ) {
                    DshaButtonLabel("检查命令结构与规则")
                }
                DshaTonalButton(
                    onClick = {
                        manager?.revokeGrants()
                        message = "已清除所有类似命令授权"
                    },
                ) {
                    DshaButtonLabel("撤销类似命令授权")
                }
            }
        } else {
            Text(
                if (tab == "json") "${c.terminalLevel}.commands.json · deny 优先，sensitive 需要审批"
                else "${c.terminalLevel}.reviewer.toml · 独立临时审查会话，无工具、无主会话历史",
                fontSize = 11.sp,
                lineHeight = 18.sp,
                color = WhaleMuted,
                modifier = Modifier.padding(vertical = 10.dp),
            )
            DshaInputField(
                if (tab == "json") "命令规则 JSON" else "审查规则 TOML",
                text,
                { text = it },
                modifier = Modifier.height(320.dp),
                lines = 8,
                code = true,
            )
            DshaActionRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                DshaTonalButton(
                    onClick = {
                        MainActivity.current?.importTerminalConfig { imported ->
                            text = imported
                            message = "已载入编辑器，校验并保存后生效"
                        }
                    },
                ) {
                    DshaButtonLabel("导入文件")
                }
                DshaTonalButton(
                    onClick = {
                        MainActivity.current?.exportTerminalConfig(
                            "${c.terminalLevel}.${if (tab == "json") "commands.json" else "reviewer.toml"}",
                            text,
                        )
                    },
                ) {
                    DshaButtonLabel("导出文件")
                }
            }
            DshaActionRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                DshaTonalButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(text))
                        message = "已复制配置"
                    },
                ) {
                    DshaButtonLabel("复制")
                }
                DshaTonalButton(
                    onClick = {
                        text =
                            if (tab == "json") TerminalPolicy.defaults()
                            else ReviewerConfig.defaultText
                        message = "默认配置已载入编辑器，保存后生效"
                    },
                ) {
                    DshaButtonLabel("默认")
                }
                DshaButton(
                    onClick = {
                        try {
                            val old = store.load(c.terminalLevel)
                            store.save(
                                if (tab == "json") old.copy(rules = text)
                                else old.copy(reviewer = text),
                            )
                            manager?.revokeGrants()
                            message = "配置已校验并保存；用于新任务"
                        } catch (e: Exception) {
                            message = "未保存：${e.message}"
                        }
                    },
                ) {
                    DshaButtonLabel("校验并保存")
                }
            }
            Text(
                "路径规则支持 r/w/x、recursive 与 \${workspace}；命令和参数规则支持 allow/sensitive/deny。审查模式仅执行已建模的命令和参数，无法分析的写法直接拒绝。",
                fontSize = 11.sp,
                lineHeight = 18.sp,
                color = WhaleMuted,
            )
        }
        if (message.isNotBlank())
            SelectionContainer {
                Text(
                    message,
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    color = WhaleBlue,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
    }
}

internal fun terminalOptionTitle(level: TerminalLevel): TerminalOptionTitle =
    terminalOptionTitle(level, AgentService.current?.terminal?.connections?.state(level))

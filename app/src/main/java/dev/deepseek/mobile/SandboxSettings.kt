package dev.deepseek.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deepseek.mobile.harness.HarnessCoordinator
import dev.deepseek.mobile.runtime.*

@Composable
internal fun SandboxComposerBadge(conversation: Conversation) {
    val task = AssistantState.running?.takeIf { it.sessionId == conversation.id }
    val context = LocalContext.current
    val manager = remember(context) { SandboxManager.get(context) }
    val connections by manager.activeConnections.collectAsState()
    if (!conversation.sandboxEnabled && connections[task?.id].isNullOrEmpty()) return
    val records by manager.records.collectAsState()
    val states by HarnessCoordinator.get(context).runtimes.states.collectAsState()
    var choosing by remember(conversation.id) { mutableStateOf(false) }
    val id = if (task?.sandboxOnly == true) task.sandboxId else conversation.sandboxId
    val record = records.firstOrNull { it.id == id }
    val label =
        when {
            !conversation.sandboxEnabled ->
                records
                    .filter { it.id in connections[task?.id].orEmpty() }
                    .joinToString("、") { it.name }
            record != null -> record.name + " · " + sandboxPhase(states[record.scope.key]?.phase)
            else -> "未选择或不可用"
        }
    SandboxPicker(conversation, choosing, { choosing = false }, { choosing = true }) {
        Text(
            "Sandbox · $label",
            Modifier.clickable { choosing = !choosing }
                .padding(horizontal = 12.dp, vertical = 4.dp),
            fontSize = 11.sp,
            color = WhaleMuted,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SandboxSwitch(conversation: Conversation, compact: Boolean = false) {
    var picking by remember(conversation.id) { mutableStateOf(false) }
    SandboxPicker(conversation, picking, { picking = false }, { picking = true }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (compact) "Sandbox" else "Only Sandbox",
                fontSize = if (compact) 11.sp else 12.sp,
                color = WhaleMuted,
                maxLines = 1,
            )
            Spacer(Modifier.width(if (compact) 5.dp else 8.dp))
            DshaSwitch(
                checked = conversation.sandboxEnabled,
                onCheckedChange = { enabled ->
                    if (picking) picking = false
                    else if (enabled) picking = true
                    else {
                        conversation.sandboxEnabled = false
                        AssistantState.persist()
                    }
                },
                modifier =
                    Modifier.testTag("sandbox-switch").semantics {
                        contentDescription = "Only Sandbox"
                    },
            )
        }
    }
}

@Composable
internal fun SandboxSelection(conversation: Conversation, compact: Boolean = false) {
    if (!conversation.sandboxEnabled) return
    val context = LocalContext.current
    val manager = remember(context) { SandboxManager.get(context) }
    val records by manager.records.collectAsState()
    val states by HarnessCoordinator.get(context).runtimes.states.collectAsState()
    var picking by remember(conversation.id) { mutableStateOf(false) }
    val record = records.firstOrNull { it.id == conversation.sandboxId }
    val detail =
        if (record != null) record.name + " · " + sandboxPhase(states[record.scope.key]?.phase)
        else "请选择一个可访问的实例"
    SandboxPicker(
        conversation,
        picking,
        { picking = false },
        { picking = true },
        rowTitle = "首选 Sandbox",
    ) {
        if (compact)
            GlassMenuRow(AppIcons.TerminalBox, "首选 Sandbox", detail, compact = true) {
                picking = !picking
            }
        else SettingsLink(AppIcons.TerminalBox, "首选 Sandbox", detail) { picking = !picking }
    }
}

@Composable
internal fun SandboxPicker(
    conversation: Conversation,
    expanded: Boolean,
    close: () -> Unit,
    openPicker: () -> Unit,
    rowTitle: String? = null,
    anchor: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val manager = remember(context) { SandboxManager.get(context) }
    val records by manager.records.collectAsState()
    val states by HarnessCoordinator.get(context).runtimes.states.collectAsState()
    val connections by manager.activeConnections.collectAsState()
    val running = AssistantState.running?.takeIf { it.sessionId == conversation.id }
    fun select(record: SandboxRecord) {
        conversation.sandboxEnabled = true
        conversation.sandboxId = record.id
        AssistantState.persist()
        close()
    }
    LiquidMenuAnchor(
        expanded,
        close,
        width = 300.dp,
        tag = "sandbox-picker",
        placement = if (rowTitle != null) MenuPlacement.SelectedRow else MenuPlacement.Above,
        menuTitle = rowTitle,
        toggleAnchor = true,
        openSubmenu = openPicker,
        anchor = anchor,
    ) {
        if (conversation.sandboxEnabled)
            GlassMenuRow(AppIcons.TerminalUser, "使用手机终端", "", false) {
                conversation.sandboxEnabled = false
                AssistantState.persist()
                close()
            }
        records
            .filter { it.allows(conversation.id, conversation.projectId) }
            .forEach { record ->
                val linked =
                    record.id in connections[running?.id].orEmpty() ||
                        running?.sandboxId == record.id
                GlassMenuRow(
                    AppIcons.TerminalBox,
                    record.name,
                    record.preset.profile.title +
                        " · " +
                        sandboxPhase(states[record.scope.key]?.phase) +
                        if (linked) " · 本任务已连接" else "",
                    conversation.sandboxEnabled && conversation.sandboxId == record.id,
                ) {
                    select(record)
                }
            }
        val hideMenus = LocalDismissMenuStack.current
        GlassMenuRow(AppIcons.TerminalBox, "管理访问权限", "在右侧工作区选择多个 Sandbox") {
            hideMenus()
            WorkspaceState.open(WorkspaceTab.SandboxAccess)
        }
    }
}

@Composable
internal fun SandboxCreateSheet(
    conversation: Conversation,
    close: () -> Unit,
    created: (SandboxRecord) -> Unit,
) {
    val context = LocalContext.current
    val manager = remember(context) { SandboxManager.get(context) }
    val images = remember(context) { RuntimeImages.get(context) }
    val availableImages by images.availableImages.collectAsState()
    val availableBaseTools by images.availableBaseTools.collectAsState()
    var profile by remember { mutableStateOf(SandboxProfile.DEFAULT) }
    var owner by remember { mutableStateOf(SandboxOwner.SESSION) }
    var custom by remember { mutableStateOf(SandboxPreset(profile = SandboxProfile.CUSTOM)) }
    val base = if (profile == SandboxProfile.LITE) RuntimeKind.ALPINE else RuntimeKind.LIGHT
    val preset = if (profile == SandboxProfile.CUSTOM) custom else SandboxPreset.defaults(base)
    var advanced by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    WhaleSheet("创建 Sandbox", close = close) {
        DshaInputField(
            "Sandbox 名称",
            name,
            { name = it.take(60) },
            Modifier.fillMaxWidth().testTag("sandbox-name"),
            placeholder = profile.title,
        )
        SettingsGroup {
            Info("基础镜像", "${SandboxProfile.LITE.title} · Alpine ${preset.release.version}")
            SettingsChoice(AppIcons.TerminalBox, "初始化方式", profile.title) { dismiss ->
                SandboxProfile.entries.forEach { option ->
                    GlassMenuRow(
                        AppIcons.TerminalBox,
                        option.title,
                        option.detail,
                        profile == option,
                    ) {
                        profile = option
                        dismiss()
                    }
                }
            }
            SettingsChoice(AppIcons.FolderOpen, "归属", owner.title) { dismiss ->
                SandboxOwner.entries
                    .filter { it != SandboxOwner.PROJECT || conversation.projectId.isNotBlank() }
                    .forEach { item ->
                        GlassMenuRow(AppIcons.FolderOpen, item.title, "", owner == item) {
                            owner = item
                            dismiss()
                        }
                    }
            }
        }
        if (profile == SandboxProfile.CUSTOM)
            SettingsLink(AppIcons.Settings, "自定义选项", "发行版、工具来源与语言版本") {
                advanced = true
            }
        val localBase =
            preset.release == AlpineRelease.V324 &&
                "alpine" in availableImages &&
                availableBaseTools
        val localTools =
            preset.packages.isEmpty() ||
                preset.offlineTools && !preset.nodeCurrent && "tools" in availableImages
        Text(
            if (localBase && localTools) "本机镜像与工具包已就绪，可离线创建" else "创建时将下载缺少的基础镜像或软件包",
            color = WhaleMuted,
            style = PrismTypography.footnote,
        )
        Text("创建后可在会话工作区授予访问权限。", color = WhaleMuted, style = PrismTypography.caption)
        if (error.isNotBlank())
            Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        DshaButton(
            onClick = {
                runCatching {
                        manager.create(
                            name,
                            base,
                            owner,
                            conversation.id,
                            conversation.projectId,
                            preset,
                        )
                    }
                    .onSuccess(created)
                    .onFailure { error = it.message.orEmpty() }
            },
            enabled = name.isNotBlank(),
            modifier = Modifier.fillMaxWidth().testTag("sandbox-create"),
        ) {
            DshaButtonLabel("创建并初始化")
        }
    }
    if (advanced)
        WhaleSheet("自定义选项", close = { advanced = false }) {
            SandboxPresetEditor(custom) { custom = it }
        }
}

internal fun sandboxPhase(phase: String?): String =
    when (phase) {
        "initializing" -> "初始化中"
        "ready" -> "运行就绪"
        "running" -> "执行中"
        "saving" -> "保存中"
        "suspended" -> "已保存"
        "stopped" -> "已停止"
        "interrupted" -> "已中断"
        "broken" -> "异常"
        else -> "待初始化"
    }

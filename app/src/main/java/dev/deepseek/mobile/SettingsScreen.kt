package dev.deepseek.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun SettingsScreen(
    entry: String = "main",
    onCreatePlugin: () -> Unit,
    openSandboxTerminal: (String) -> Unit = WorkspaceState::openUserTerminal,
    back: () -> Unit,
) {
    val state = AssistantState
    val c = state.current
    val rootPage = if (entry == "chatServices") "main" else entry
    var routeStack by rememberSaveable(entry) { mutableStateOf(arrayListOf(rootPage)) }
    // A saved back stack from an earlier build may still contain the removed service page.
    val navigation = routeStack.filterNot { it == "chatServices" }.ifEmpty { listOf(rootPage) }
    val page = navigation.last()
    fun go(next: String) {
        if (next != page && next != "chatServices") routeStack = ArrayList(navigation + next)
    }
    fun up() {
        if (navigation.size == 1) back() else routeStack = ArrayList(navigation.dropLast(1))
    }
    var settingsMode by rememberSaveable(entry) { mutableStateOf("general") }
    val pageStates = rememberSaveableStateHolder()
    var dialog by remember { mutableStateOf("") }
    var memorySummary by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var legacyHistory by remember { mutableStateOf(false) }
    var terminal by remember { mutableStateOf(false) }
    var memoryScope by remember { mutableStateOf("") }
    var instructionScope by remember { mutableStateOf("") }
    var dataDialog by remember { mutableStateOf("") }
    val context = LocalContext.current
    val navigate = LocalSettingsNavigation.current
    val uri = LocalUriHandler.current
    when (dataDialog) {
        "approvals" -> ApprovalHistory { dataDialog = "" }
    }
    val titles =
        mapOf(
            "main" to settingText("设置", "Settings"),
            "toolbox" to settingText("工具箱", "Toolbox"),
            "files" to settingText("资料空间", "Library"),
            "aboutReferences" to settingText("引用", "References"),
            "knowledge" to settingText("知识库", "Knowledge"),
            "usage" to settingText("用量数据", "Usage"),
            "models" to settingText("模型管理", "Models"),
            "limits" to settingText("用量与限额", "Usage and limits"),
            "personas" to settingText("人格库", "Personas"),
            "storage" to settingText("存储管理", "Storage"),
            "privacy" to settingText("隐私与数据控制", "Privacy controls"),
            "special" to settingText("特殊权限", "Special permissions"),
            "instructions" to settingText("工作指令", "Work instructions"),
            "notifications" to settingText("通知管理", "Notifications"),
            "chatConfigs" to settingText("配置库", "Configuration library"),
            "chatPoke" to "戳一戳",
            "remoteBots" to "远程机器人",
            "stickers" to "表情包",
            "chatExtensions" to "拓展",
            "hooks" to "Hooks",
            "mcp" to "MCP",
            "skills" to "Skills",
            "whale" to "桌宠",
            "sandbox" to "沙箱",
            "remote" to "远程",
            "remoteDsh" to "远程 DSH",
            "remoteSsh" to "远程 SSH",
            "remoteComputer" to "远程电脑",
            "connection" to "模型与连接",
            "permissions" to "权限",
            "memory" to "记忆",
            "display" to "外观",
            "glass" to "卡片效果",
            "agents" to "Agent 行为",
            "prompts" to "内置提示词",
            "toolPrompts" to "工具说明",
            "personal" to "用量信息",
            "identity" to "头像与名称",
            "browser" to "浏览器",
            "data" to "数据备份",
            "about" to "关于",
            "aboutSupport" to "支持",
            "aboutTerms" to "用户协议",
            "aboutPrivacy" to "隐私政策",
            "execution" to "执行权限与工具",
            "keys" to "API Key",
            "typography" to "字体",
            "extensions" to "扩展",
            "mihomo" to "Mihomo 代理",
            "taskPower" to "后台保护",
        )
    androidx.activity.compose.BackHandler(navigation.size > 1) { up() }
    Box(Modifier.fillMaxSize().background(settingsPageColor)) {
        Column(Modifier.fillMaxSize().testTag("settings-screen")) {
            Crossfade(
                targetState = page,
                animationSpec =
                    tween(160, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                label = "settings-category",
                modifier = Modifier.weight(1f),
            ) { target ->
                pageStates.SaveableStateProvider(target) {
                    Column(Modifier.fillMaxSize().inactiveIf(target != page)) {
                        if (target in setOf("keys", "connection"))
                            CredentialSettings(
                                account = {
                                    if (OfficialChatNavigation.accessConfirmed) logout = true
                                    else legacyHistory = true
                                },
                                back = ::up,
                            )
                        else if (target == "sandbox")
                            SandboxManagementPage(c, openSandboxTerminal, ::up)
                        else {
                            val pageScroll = rememberScrollState()
                            val opensDrawer = target == "personal" && target == rootPage
                            SettingsPageLayout(
                                title =
                                    if (target.startsWith("model/")) "模型详情"
                                    else titles[target].orEmpty(),
                                icon = if (opensDrawer) AppIcons.Menu else AppIcons.ArrowBack,
                                label = if (opensDrawer) "会话列表" else "返回",
                                back = ::up,
                                scroll = { pageScroll.value },
                                fluid =
                                    target in setOf("main", "about") &&
                                        SettingsPreferences.background == "流体渐变",
                            ) { topInset ->
                                if (target == "files") {
                                    ConversationFilesPage(topInset)
                                    return@SettingsPageLayout
                                }
                                if (target == "aboutReferences") {
                                    AboutReferencesPage(topInset)
                                    return@SettingsPageLayout
                                }
                                if (target == "stickers") {
                                    Column(
                                        Modifier.fillMaxSize()
                                            .padding(
                                                start = 16.dp,
                                                end = 16.dp,
                                                top = topInset + 12.dp,
                                                bottom = pageBottomInset + 28.dp,
                                            ),
                                    ) {
                                        SettingsDestination(target, ::go)
                                    }
                                    return@SettingsPageLayout
                                }
                                if (target == "typography") {
                                    TypographyPage(topInset)
                                    return@SettingsPageLayout
                                }
                                Column(
                                    Modifier.fillMaxSize()
                                        .verticalScroll(pageScroll)
                                        .padding(
                                            start = 16.dp,
                                            end = 16.dp,
                                            top = topInset + 12.dp,
                                            bottom = pageBottomInset + 28.dp,
                                        ),
                                    verticalArrangement =
                                        Arrangement.spacedBy(
                                            if (target == "main") 4.dp else 10.dp,
                                        ),
                                ) {
                                    if (target.startsWith("model/")) {
                                        state.policy.models
                                            .firstOrNull {
                                                it.ref == target.removePrefix("model/")
                                            }
                                            ?.let { ModelDetails(it) } ?: Text("该模型已移除")
                                    } else
                                        when (target) {
                                            "toolbox" -> ToolboxSettings(::go)
                                            "glass" -> GlassAppearanceSettings()
                                            "main" ->
                                                SettingsHome(
                                                    settingsMode,
                                                    { settingsMode = it },
                                                ) { destination ->
                                                    if (destination == "flclash")
                                                        navigate(destination)
                                                    else go(destination)
                                                }
                                            "models" -> SettingsModelDirectory(::go)
                                            "hooks",
                                            "mcp",
                                            "skills" -> ExtensionSettings(c, onCreatePlugin, target)
                                            "usage",
                                            "limits",
                                            "personas",
                                            "knowledge",
                                            "notifications",
                                            "privacy",
                                            "storage",
                                            "special",
                                            "chatPoke",
                                            "remoteBots",
                                            "chatExtensions",
                                            "stickers",
                                            "chatConfigs" -> SettingsDestination(target, ::go)
                                            "instructions" ->
                                                SettingsGroup {
                                                    SettingsLink(AppIcons.Edit, "全局工作指令") {
                                                        instructionScope = "global"
                                                    }
                                                    if (c.projectId.isNotBlank())
                                                        SettingsLink(
                                                            AppIcons.FolderOpen,
                                                            "项目工作指令",
                                                        ) {
                                                            instructionScope = "project"
                                                        }
                                                    SettingsLink(
                                                        AppIcons.Chat,
                                                        "当前会话工作指令",
                                                        c.title,
                                                    ) {
                                                        instructionScope = "session"
                                                    }
                                                }
                                            "remote" -> RemoteOverview(::go)
                                            "remoteDsh" -> RemotePairingSettings(RemoteTarget.DSH)
                                            "remoteSsh" -> RemotePairingSettings(RemoteTarget.SSH)
                                            "remoteComputer" ->
                                                RemotePairingSettings(RemoteTarget.COMPUTER)
                                            "whale" -> {
                                                DshaCard { WhaleMotionPreview() }
                                                SettingsSection("基础设置")
                                                ToggleSetting(
                                                    "桌宠开关",
                                                    "在输入框旁显示桌宠",
                                                    state.petEnabled,
                                                ) {
                                                    state.petEnabled = it
                                                    state.persist()
                                                }
                                                if (state.petEnabled) {
                                                    SettingsChoice(
                                                        AppIcons.Bow,
                                                        "桌宠形象",
                                                        if (state.petStyle == "animated") "鲸鲸动图"
                                                        else "鲸鲸",
                                                    ) { dismiss ->
                                                        for ((id, name) in
                                                            listOf(
                                                                "ohjing" to "鲸鲸",
                                                                "animated" to "鲸鲸动图",
                                                            )) {
                                                            GlassMenuRow(
                                                                AppIcons.Bow,
                                                                name,
                                                                "",
                                                                state.petStyle == id,
                                                            ) {
                                                                state.petStyle = id
                                                                state.persist()
                                                                dismiss()
                                                            }
                                                        }
                                                    }
                                                    ToggleSetting(
                                                        "音效",
                                                        "点击与回弹时播放",
                                                        state.petSoundEnabled,
                                                    ) {
                                                        state.petSoundEnabled = it
                                                        state.persist()
                                                    }
                                                    SettingsSection("动画设置")
                                                    DshaCard { WhaleMotionSettings() }
                                                    SettingsSection("气泡设置")
                                                    BubbleSettings()
                                                }
                                            }
                                            "permissions" -> {
                                                RuntimePermissionsList()
                                                SettingsSection("手机权限")
                                                SettingsGroup {
                                                    SettingsLink(
                                                        AppIcons.TouchApp,
                                                        "无障碍服务",
                                                        if (state.accessibility) "已开启" else "去开启",
                                                    ) {
                                                        MainActivity.current?.requestAccessibility()
                                                    }
                                                    SettingsLink(
                                                        AppIcons.NotificationsNone,
                                                        "消息通知",
                                                        if (state.notifications) "已允许" else "去开启",
                                                    ) {
                                                        MainActivity.current?.requestNotifications()
                                                    }
                                                    SettingsLink(
                                                        AppIcons.BubbleChart,
                                                        "悬浮窗",
                                                        if (state.overlay) "已允许" else "去开启",
                                                    ) {
                                                        MainActivity.current?.requestOverlay()
                                                    }
                                                }
                                                DshaButton(
                                                    style = DshaButtonStyle.Plain,
                                                    onClick = {
                                                        AgentService.current?.setFloating(false)
                                                    },
                                                ) {
                                                    DshaButtonLabel("关闭悬浮球")
                                                }
                                            }
                                            "execution" -> {
                                                SettingsGroup {
                                                    SettingsLink(
                                                        AppIcons.Shield,
                                                        "授权记录",
                                                        "本会话的单次授权及中断状态",
                                                    ) {
                                                        dataDialog = "approvals"
                                                    }
                                                }
                                                SectionLabel("当前对话的操作权限")
                                                SettingsGroup {
                                                    listOf("none", "ask", "auto", "full").forEach {
                                                        access ->
                                                        OptionRow(
                                                            accessIcon(access),
                                                            accessTitle(access),
                                                            when (access) {
                                                                "none" -> "仅聊天，关闭执行工具"
                                                                "ask" -> "双重审查，敏感操作向你确认"
                                                                "auto" -> "双重审查，由审查 Agent 审批"
                                                                else -> "当前授权内直接执行；需独立授权的操作会返回原因"
                                                            },
                                                            c.access == access,
                                                            accessColor(access),
                                                        ) {
                                                            c.access = access
                                                            state.persist()
                                                        }
                                                    }
                                                }
                                                HorizontalDivider(
                                                    color =
                                                        MaterialTheme.colorScheme.outlineVariant,
                                                )
                                                Text(
                                                    "终端与审查配置",
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                                SettingsLink(
                                                    terminalIcon(c.terminalLevel),
                                                    "终端运行环境",
                                                    dev.deepseek.mobile.terminal.TerminalLevel.of(
                                                            c.terminalLevel,
                                                        )
                                                        .title,
                                                ) {
                                                    terminal = true
                                                }
                                                Text(
                                                    "命令规则 JSON、审查提示词 TOML 与授权连接均在此管理。",
                                                    fontSize = 12.sp,
                                                    lineHeight = 20.sp,
                                                    color =
                                                        MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                HorizontalDivider(
                                                    color =
                                                        MaterialTheme.colorScheme.outlineVariant,
                                                )
                                                SettingsGroup {
                                                    ToggleSetting(
                                                        "手机操控工具",
                                                        "无障碍点击、输入与观察界面",
                                                        c.phoneTools,
                                                    ) {
                                                        c.phoneTools = it
                                                        state.persist()
                                                    }
                                                    ToggleSetting(
                                                        "工作区文件工具",
                                                        if (c.sandboxEnabled) "访问已授权沙箱的 /workspace"
                                                        else "仅访问你选择的目录",
                                                        c.fileTools,
                                                    ) {
                                                        c.fileTools = it
                                                        state.persist()
                                                    }
                                                    SettingsLink(
                                                        AppIcons.FolderOpen,
                                                        "工作区",
                                                        if (c.sandboxEnabled) "/workspace · 沙箱访问授权"
                                                        else if (c.workspace.isBlank()) "选择目录"
                                                        else
                                                            android.net.Uri.decode(
                                                                c.workspace.substringAfterLast(
                                                                    '/',
                                                                ),
                                                            ),
                                                    ) {
                                                        if (c.sandboxEnabled)
                                                            WorkspaceState.open(
                                                                WorkspaceTab.SandboxAccess,
                                                            )
                                                        else MainActivity.current?.pickWorkspace()
                                                    }
                                                }
                                            }
                                            "memory" -> {
                                                SettingsSection("管理")
                                                SettingsGroup {
                                                    SettingsLink(
                                                        AppIcons.FolderOpen,
                                                        "打包备份",
                                                        "将全部本机会话保存到 Download",
                                                    ) {
                                                        dialog = "download-backup"
                                                    }
                                                    ToggleSetting(
                                                        "启用记忆",
                                                        "允许 Agent 检索、使用与保存长期记忆",
                                                        ExperienceSettings.memoryEnabled,
                                                    ) {
                                                        ExperienceSettings.memoryEnabled = it
                                                        ExperienceSettings.save()
                                                    }
                                                }
                                                SettingsSection("记忆详情")
                                                SettingsGroup {
                                                    SettingsLink(
                                                        AppIcons.Description,
                                                        "全局记忆",
                                                        "所有会话共享",
                                                    ) {
                                                        memoryScope = "global"
                                                    }
                                                    SettingsChoice(
                                                        AppIcons.Bow,
                                                        "人格设置",
                                                        "角色、语气与长期表达偏好",
                                                    ) { dismiss ->
                                                        GlassMenuRow(
                                                            AppIcons.Bow,
                                                            "人格指令",
                                                            "角色、语气与表达偏好",
                                                        ) {
                                                            dismiss()
                                                            instructionScope = "personality"
                                                        }
                                                        GlassMenuRow(
                                                            AppIcons.Description,
                                                            "人格记忆",
                                                            "长期角色偏好",
                                                        ) {
                                                            dismiss()
                                                            memoryScope = "persona"
                                                        }
                                                    }
                                                    SettingsLink(
                                                        AppIcons.Spark,
                                                        "摘要生成",
                                                        "汇总全局记忆、人格设置与项目记忆",
                                                    ) {
                                                        memorySummary = true
                                                    }
                                                }
                                            }
                                            "extensions" -> ExtensionSettings(c, onCreatePlugin)
                                            "taskPower" -> TaskPowerSettings(c)
                                            "mihomo" ->
                                                SettingsLink(
                                                    AppIcons.Globe,
                                                    "Clash",
                                                    "代理配置已统一由内置 FlClash 管理",
                                                ) {
                                                    navigate("flclash")
                                                }
                                            "display" -> {
                                                SettingsGroup {
                                                    SettingsLink(
                                                        AppIcons.Image,
                                                        "液态玻璃（实验性）",
                                                        "默认毛玻璃，可调整透明度",
                                                    ) {
                                                        go("glass")
                                                    }
                                                }
                                                SettingsGroup {
                                                    SettingsLink(
                                                        AppIcons.Bow,
                                                        "桌宠",
                                                        "形象、音效、动画与气泡",
                                                    ) {
                                                        go("whale")
                                                    }
                                                    SettingsLink(
                                                        AppIcons.Description,
                                                        "字体",
                                                        FontSettings.preset.title,
                                                    ) {
                                                        go("typography")
                                                    }
                                                    SettingsLink(
                                                        AppIcons.Image,
                                                        "头像与名称",
                                                        AgentIdentity.name,
                                                    ) {
                                                        go("identity")
                                                    }
                                                    SettingsChoice(
                                                        AppIcons.Spark,
                                                        "思考链显示方式",
                                                        if (
                                                            ExperienceSettings.reasoningMode ==
                                                                "island"
                                                        )
                                                            "中心卡片"
                                                        else "鲸鲸气泡",
                                                    ) { dismiss ->
                                                        listOf(
                                                                "island" to "中心卡片",
                                                                "bubble" to "鲸鲸气泡",
                                                            )
                                                            .forEach { (id, title) ->
                                                                GlassMenuRow(
                                                                    AppIcons.Spark,
                                                                    title,
                                                                    "流式更新，可随时关闭",
                                                                    ExperienceSettings
                                                                        .reasoningMode == id,
                                                                ) {
                                                                    ExperienceSettings
                                                                        .reasoningMode = id
                                                                    ExperienceSettings.save()
                                                                    dismiss()
                                                                }
                                                            }
                                                    }
                                                }
                                                SettingsSection("交互")
                                                SettingsGroup {
                                                    ToggleSetting(
                                                        "触感反馈",
                                                        "开关、换挡与发送时轻振动，遵循系统设置",
                                                        ExperienceSettings.hapticsEnabled,
                                                    ) {
                                                        ExperienceSettings.hapticsEnabled = it
                                                        ExperienceSettings.save()
                                                    }
                                                    ToggleSetting(
                                                        "左侧任务导航",
                                                        "点按预览，拖动松手定位任务段",
                                                        ExperienceSettings.taskNavigation,
                                                    ) {
                                                        ExperienceSettings.taskNavigation = it
                                                        ExperienceSettings.save()
                                                    }
                                                }
                                            }
                                            "identity" -> AgentIdentitySettings()
                                            "prompts" -> PromptSettings { go("toolPrompts") }
                                            "toolPrompts" -> PromptSettings(tools = true)
                                            "personal" -> PersonalDataPanel()
                                            "agents" -> {
                                                AgentModelSettings { go("connection") }
                                                SettingsGroup {
                                                    SettingsLink(
                                                        AppIcons.Edit,
                                                        "内置提示词",
                                                        "身份、工作模式与上下文",
                                                    ) {
                                                        go("prompts")
                                                    }
                                                }
                                            }
                                            "browser" -> {
                                                SettingsSection("Agent 浏览器策略")
                                                SettingsGroup {
                                                    BrowserProvider.entries.forEach { mode ->
                                                        OptionRow(
                                                            AppIcons.Browser,
                                                            mode.label,
                                                            when (mode) {
                                                                BrowserProvider.LOCAL ->
                                                                    "使用应用内浏览器打开网页"
                                                                BrowserProvider.OFFICIAL ->
                                                                    "使用选定的网络搜索连接"
                                                                BrowserProvider.BOTH ->
                                                                    "同时提供内置 Chrome 和网络搜索连接"
                                                                BrowserProvider.BLOCKED ->
                                                                    "关闭 Agent 的浏览和搜索工具"
                                                            },
                                                            ExperienceSettings.browserMode == mode,
                                                        ) {
                                                            ExperienceSettings.browserMode = mode
                                                            if (!mode.chrome)
                                                                WorkspaceState.closeChromePages()
                                                            ExperienceSettings.save()
                                                        }
                                                    }
                                                }
                                                SearchProviderSettings()
                                            }
                                            "data" -> {
                                                SettingsSection("备份")
                                                SettingsGroup {
                                                    SettingsLink(
                                                        AppIcons.FolderOpen,
                                                        "保存到下载",
                                                        "Work、本机 Chat、媒体与可迁移设置",
                                                    ) {
                                                        dialog = "download-backup"
                                                    }
                                                    SettingsLink(
                                                        AppIcons.FolderOpen,
                                                        "打包备份",
                                                        "小型备份可另存；超过 28MB 请保存到下载",
                                                    ) {
                                                        dialog = "backup"
                                                    }
                                                    SettingsLink(
                                                        AppIcons.Diff,
                                                        "会话文件改动",
                                                        "查看本会话任务产生的差异",
                                                    ) {
                                                        ChangeState.show = true
                                                    }
                                                }
                                            }
                                            "about" -> AboutSettings(::go) { go("aboutReferences") }
                                            "aboutSupport",
                                            "aboutTerms",
                                            "aboutPrivacy" -> AboutDocument(target)
                                        }
                                    if (target == "data") SettingsBackups()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (legacyHistory) LegacyChatHistory { legacyHistory = false }
    if (logout)
        WhaleSheet(
            "退出 DeepSeek Chat？",
            "退出此设备上的官方账户，随后返回 Work。Work 对话与 API Key 会保留。",
            { logout = false },
        ) {
            DshaActionRow(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.End) {
                DshaButton(style = DshaButtonStyle.Tonal, onClick = { logout = false }) {
                    DshaButtonLabel("取消")
                }
                DshaButton(
                    style = DshaButtonStyle.Tonal,
                    onClick = {
                        OfficialChatNavigation.signOut()
                        logout = false
                    },
                    enabled = !OfficialChatNavigation.authBusy,
                ) {
                    DshaButtonLabel("退出登录")
                }
            }
        }
    if (terminal) TerminalSettingsSheet(c) { terminal = false }
    if (instructionScope.isNotEmpty())
        InstructionEditor(
            instructionScope,
            if (instructionScope == "session") c.id else c.projectId,
        ) {
            instructionScope = ""
        }
    if (memoryScope.isNotEmpty())
        MemoryEditor(memoryScope, c.projectId) {
            memoryScope = ""
        }
    if (memorySummary) MemorySummarySheet { memorySummary = false }

    if (dialog.isNotEmpty())
        WhaleSheet(
            mapOf(
                    "download-backup" to "打包备份",
                    "personality" to "人格设置",
                    "reasoning" to "思考链显示方式",
                    "backup" to "打包备份",
                    "engine" to "浏览器内核",
                    "restart" to "重启消息引擎",
                )[dialog]
                .orEmpty(),
            close = { dialog = "" },
        ) {
            when (dialog) {
                "engine" ->
                    Text(
                        "使用 Android 提供的 Chromium WebView。Chrome 与 Edge 的独立内核不能作为 Android 应用内组件自由切换。当前实际内核：${android.webkit.WebView.getCurrentWebViewPackage()?.packageName}。",
                        fontSize = 13.sp,
                        lineHeight = 21.sp,
                    )

                "backup",
                "download-backup" -> {
                    Text(
                        "包含 Work 会话、记忆、工作文件和改动，本机 Chat 数据库与持久媒体，以及界面和体验设置。聊天数据库通过暂停、关闭后的快照备份。密钥、连接绑定、系统授权、云端数据、外部文件、沙箱磁盘与临时视频缓存不包含。恢复前先预览范围，下次完整启动时应用；旧备份缺失范围保留现状。未被引用的历史内部备份不重复嵌套，原文件保留。",
                        fontSize = 13.sp,
                        lineHeight = 21.sp,
                    )
                    DshaButton(
                        onClick = {
                            AgentService.current?.exportBackup(
                                downloads = dialog == "download-backup",
                            )
                            dialog = ""
                        },
                        modifier = Modifier.padding(top = 14.dp),
                    ) {
                        DshaButtonLabel(if (dialog == "download-backup") "保存到下载" else "选择备份位置")
                    }
                }
                "restart" -> {
                    Text("当前未完成的任务将中断，会话会保留。", fontSize = 13.sp)
                    DshaButton(
                        style = DshaButtonStyle.Plain,
                        onClick = {
                            AgentService.current?.restartEngine()
                            dialog = ""
                        },
                    ) {
                        DshaButtonLabel("重启")
                    }
                }
            }
        }
}

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text,
        fontSize = 11.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(bottom = 10.dp),
    )
}

@Composable
internal fun SettingsLink(
    icon: ImageVector,
    title: String,
    detail: String = "",
    click: () -> Unit,
) = SettingsLink(icon, title, detail, false, click)

@Composable
internal fun SettingsLink(
    icon: ImageVector,
    title: String,
    detail: String,
    trailingDetail: Boolean,
    click: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    DshaInteractiveRow(
        icon,
        title,
        detail,
        tint = if (colors.surface.luminance() < .5f) colors.onSurfaceVariant else Color(0xFF676767),
        trailingDetail = trailingDetail,
        onClick = click,
    )
}

@Composable
internal fun ToggleSetting(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    change: (Boolean) -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    Row(
        modifier
            .groupRow(16.dp)
            .fillMaxWidth()
            .then(
                if (LocalDshaCard.current) Modifier
                else Modifier.clip(ContinuousShape(24.dp)).background(settingsCardColor),
            )
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = PrismTypography.body)
            if (detail.isNotEmpty())
                Text(
                    detail,
                    style = PrismTypography.footnote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 5.dp),
                )
        }
        DshaSwitch(
            checked,
            onCheckedChange = {
                if (it != checked) {
                    change(it)
                }
            },
            enabled = enabled,
            interactionSource = interactions,
            modifier = Modifier.semantics { contentDescription = title },
        )
    }
}

@Composable
internal fun SettingsSection(title: String) {
    Text(
        title,
        Modifier.fillMaxWidth()
            .semantics { heading() }
            .padding(start = 12.dp, top = 16.dp, bottom = 8.dp),
        style = PrismTypography.headline,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

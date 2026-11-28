package dev.deepseek.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable
private fun ProfileHeader() {
    val p = SettingsPreferences
    val ctx = LocalContext.current
    val picker = rememberAvatarPicker { uri -> p.update("avatar", uri.toString()) }
    val pickerLabel = settingText("更换用户头像", "Change profile photo")
    Column(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            val choosePhoto = picker
            UserProfileAvatar(
                100.dp,
                Modifier.clickable(
                    role = Role.Button,
                    onClickLabel = pickerLabel,
                    onClick = choosePhoto,
                ),
            )
            DshaIconButton(
                pickerLabel,
                choosePhoto,
                size = 36.dp,
                glass = true,
            ) {
                Icon(AppIcons.Image, pickerLabel, Modifier.size(18.dp))
            }
        }
        InlineProfileField("name", p.name, settingText("用户名", "Username"), true)
        InlineProfileField(
            "description",
            p.description,
            settingText("添加个人描述", "Add a description"),
            false,
        )
    }
}

@Composable
private fun InlineProfileField(key: String, value: String, hint: String, title: Boolean) {
    var input by rememberSaveable(value) { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val latest by rememberUpdatedState(input)
    val stored by rememberUpdatedState(value)
    fun save() {
        val normalized = input.trim()
        if (normalized != value) SettingsPreferences.update(key, normalized)
        input = normalized
    }
    DisposableEffect(key) {
        onDispose { if (latest.trim() != stored) SettingsPreferences.update(key, latest.trim()) }
    }
    androidx.activity.compose.BackHandler(focused) {
        save()
        focus.clearFocus()
    }
    val style =
        (if (title) PrismTypography.headline else PrismTypography.footnote).copy(
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            color =
                if (title) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    androidx.compose.foundation.text.BasicTextField(
        value = input,
        onValueChange = { input = it.take(if (title) 80 else 2000) },
        modifier =
            Modifier.widthIn(max = 320.dp)
                .fillMaxWidth(.88f)
                .testTag("profile-$key")
                .semantics { contentDescription = hint }
                .onFocusChanged { state ->
                    if (focused && !state.isFocused) save()
                    focused = state.isFocused
                }
                .padding(horizontal = 12.dp, vertical = 6.dp),
        textStyle = style,
        singleLine = title,
        maxLines = if (title) 1 else 4,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(WhaleBlue),
        keyboardOptions =
            androidx.compose.foundation.text.KeyboardOptions(
                imeAction = androidx.compose.ui.text.input.ImeAction.Done,
            ),
        keyboardActions =
            androidx.compose.foundation.text.KeyboardActions(
                onDone = {
                    save()
                    focus.clearFocus()
                },
            ),
        decorationBox = { inner ->
            Box(contentAlignment = Alignment.Center) {
                if (input.isEmpty())
                    Text(
                        hint,
                        style =
                            style.copy(
                                color =
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .7f),
                            ),
                    )
                inner()
            }
        },
    )
}

@Composable
internal fun SettingsModeSelector(mode: String, select: (String) -> Unit) {
    PrismSlidingSegments(
        listOf("general" to settingText("通用", "General"), "work" to "Work", "chat" to "Chat"),
        mode,
        select,
        Modifier.padding(horizontal = 4.dp, vertical = 8.dp).testTag("settings-mode-selector"),
        optionTag = { "settings-mode-" + it },
        icon = {
            when (it) {
                "work" -> AppIcons.WorkspaceTabs
                "chat" -> AppIcons.Chat
                else -> AppIcons.Settings
            }
        },
    )
}

/** Compact inline choices share the popup's press treatment and never add nested cards. */
@Composable
internal fun AccentColorOptions(selected: String, choose: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup().testTag("accent-options")) {
        settingsPalette.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                pair.forEach { (label, argb) ->
                    val checked = selected == label
                    val interactions = remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    }
                    val pick = { choose(label) }
                    Row(
                        Modifier.weight(1f)
                            .menuPickTarget(
                                LocalCarriedMenu.current,
                                remember { Any() },
                                onPick = pick,
                            )
                            .dshaPressFeedback(interactions)
                            .selectable(
                                checked,
                                interactions,
                                null,
                                role = Role.RadioButton,
                                onClick = pick,
                            )
                            .heightIn(min = 44.dp)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier.size(24.dp)
                                .background(
                                    Color(argb),
                                    androidx.compose.foundation.shape.CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (checked)
                                Icon(AppIcons.Check, null, Modifier.size(16.dp), tint = Color.White)
                        }
                        Text(label, style = PrismTypography.callout)
                    }
                }
            }
        }
    }
}

@Composable
private fun Nav(icon: ImageVector, zh: String, en: String, route: String, go: (String) -> Unit) =
    SettingsLink(icon, settingText(zh, en)) { go(route) }

@Composable
internal fun SettingsHome(mode: String, select: (String) -> Unit, go: (String) -> Unit) {
    ProfileHeader()
    SettingsModeSelector(mode, select)
    androidx.compose.animation.AnimatedContent(
        targetState = mode,
        transitionSpec = {
            // Fade out completely before the next labels appear; never overlap two pages.
            (fadeIn(tween(160, delayMillis = 90)) togetherWith fadeOut(tween(90))).using(
                SizeTransform(clip = false) { _, _ -> tween(250) },
            )
        },
        contentAlignment = Alignment.TopStart,
        label = "settings-section",
    ) { selected ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (selected == "general") GeneralSettings(go) else ModeSettings(selected, go)
        }
    }
}

@Composable
private fun GeneralSettings(go: (String) -> Unit) {
    val p = SettingsPreferences
    SettingsSection(settingText("个人信息", "Personal information"))
    SettingsGroup {
        Nav(AppIcons.PersonalData, "用量数据", "Usage", "usage", go)
    }
    SettingsSection(settingText("常规", "General"))
    SettingsGroup {
        SettingsChoice(
            AppIcons.Globe,
            settingText("语言", "Language"),
            if (p.language == "en") "English" else "中文",
        ) { dismiss ->
            listOf("zh" to "中文", "en" to "English").forEach { (id, label) ->
                GlassMenuRow(AppIcons.Globe, label, "", p.language == id) {
                    p.update("language", id)
                    dismiss()
                }
            }
        }
        SettingsChoice(
            AppIcons.WorkspaceTabs,
            settingText("起始页面", "Start page"),
            when (p.start) {
                "work" -> "Work"
                "chat" -> "Chat"
                else -> settingText("上次使用", "Last used")
            },
        ) { dismiss ->
            listOf("work" to "Work", "chat" to "Chat", "" to settingText("上次使用", "Last used"))
                .forEach { (id, label) ->
                    GlassMenuRow(AppIcons.WorkspaceTabs, label, "", p.start == id) {
                        p.update("start", id)
                        dismiss()
                    }
                }
        }
        ToggleSetting(
            settingText("预测消息", "Message predictions"),
            settingText(
                "输入时，从此聊天或 Work 项目的近期发言中补全",
                "Complete drafts from your recent messages in this chat or Work project",
            ),
            p.predictions,
            change = p::enablePredictions,
        )
    }
    SettingsSection(settingText("外观", "Appearance"))
    SettingsGroup {
        SettingsChoice(
            AppIcons.Image,
            settingText("强调色", "Accent color"),
            p.accent,
            MenuPlacement.Above,
        ) { dismiss ->
            AccentColorOptions(p.accent) { label ->
                p.update("accent", label)
                dismiss()
            }
        }
        SettingsChoice(AppIcons.Image, "设置页背景", p.background) { dismiss ->
            listOf("流体渐变", "纯色").forEach { name ->
                GlassMenuRow(AppIcons.Image, name, "", p.background == name) {
                    p.update("background", name)
                    dismiss()
                }
            }
        }
        Nav(AppIcons.Image, "卡片效果", "Card effects", "glass", go)
        Nav(AppIcons.Bow, "桌宠", "Desktop pet", "whale", go)
        Nav(AppIcons.Description, "字体", "Fonts", "typography", go)
        Nav(AppIcons.Agents, "Agent 头像与名称", "Agent appearance", "identity", go)
    }
    SettingsSection(settingText("交互", "Interaction"))
    SettingsGroup {
        ToggleSetting(
            settingText("触感反馈", "Haptic feedback"),
            "",
            ExperienceSettings.hapticsEnabled,
        ) {
            ExperienceSettings.hapticsEnabled = it
            ExperienceSettings.save()
        }
        ToggleSetting(
            settingText("长按侧栏齿轮打开快捷设置", "Hold sidebar settings for shortcuts"),
            "",
            p.quick,
            change = p::enableQuick,
        )
    }
    SettingsSection(settingText("连接", "Connections"))
    SettingsGroup {
        Nav(AppIcons.Key, "API", "API", "connection", go)
        Nav(AppIcons.PersonalData, "用量与限额", "Usage and limits", "limits", go)
        Nav(AppIcons.Hub, "模型管理", "Models", "models", go)
        Nav(AppIcons.Globe, "Clash", "Clash", "flclash", go)
        Nav(AppIcons.Browser, "浏览器与搜索", "Browser and search", "browser", go)
        Nav(AppIcons.Description, "知识库", "Knowledge", "knowledge", go)
    }
    SettingsSection(settingText("记忆", "Memory"))
    SettingsGroup {
        Nav(AppIcons.Description, "记忆管理", "Manage memory", "memory", go)
    }
    SettingsSection(settingText("数据与隐私", "Data and privacy"))
    SettingsGroup {
        Nav(AppIcons.Download, "数据备份与归档", "Backups and archives", "data", go)
        Nav(AppIcons.FolderOpen, "存储管理", "Storage", "storage", go)
        Nav(AppIcons.Shield, "隐私与数据控制", "Privacy controls", "privacy", go)
    }
    SettingsSection(settingText("通知", "Notifications"))
    SettingsGroup {
        Nav(AppIcons.NotificationsNone, "通知管理", "Manage notifications", "notifications", go)
    }
    SettingsSection(settingText("权限", "Permissions"))
    SettingsGroup {
        Nav(AppIcons.Key, "特殊权限", "Special permissions", "special", go)
        Nav(AppIcons.Shield, "普通权限", "App permissions", "permissions", go)
    }
    SettingsSection(settingText("其他", "Other"))
    SettingsGroup {
        Nav(AppIcons.Bolt, "后台保护", "Background protection", "taskPower", go)
        Nav(AppIcons.Spark, "关于", "About", "about", go)
        ReleaseUpdateRow()
    }
}

@Composable
private fun ModeSettings(mode: String, go: (String) -> Unit) {
    if (mode == "work") {
        SettingsSection(settingText("工作交互", "Work interaction"))
        SettingsGroup {
            ToggleSetting(
                settingText("左侧任务导航", "Task navigation"),
                "",
                ExperienceSettings.taskNavigation,
            ) {
                ExperienceSettings.taskNavigation = it
                ExperienceSettings.save()
            }
            SettingsChoice(
                AppIcons.BubbleChart,
                settingText("思考链显示方式", "Reasoning display"),
                if (ExperienceSettings.reasoningMode == "island") settingText("中心卡片", "Center card")
                else settingText("鲸鲸气泡", "Whale bubble"),
            ) { dismiss ->
                listOf(
                        "island" to settingText("中心卡片", "Center card"),
                        "bubble" to settingText("鲸鲸气泡", "Whale bubble"),
                    )
                    .forEach { (id, label) ->
                        GlassMenuRow(
                            AppIcons.BubbleChart,
                            label,
                            "",
                            ExperienceSettings.reasoningMode == id,
                        ) {
                            ExperienceSettings.reasoningMode = id
                            ExperienceSettings.save()
                            dismiss()
                        }
                    }
            }
        }
        SettingsSection(settingText("工具与环境", "Tools and environment"))
        SettingsGroup {
            Nav(AppIcons.ShieldCheck, "执行策略", "Execution policy", "execution", go)
            Nav(AppIcons.Edit, "工作指令", "Work instructions", "instructions", go)
            Nav(AppIcons.TerminalBox, "沙箱", "Sandbox", "sandbox", go)
            Nav(AppIcons.Globe, "Clash", "Clash", "flclash", go)
            Nav(AppIcons.Browser, "浏览器", "Browser", "browser", go)
            Nav(AppIcons.RemoteRelay, "远程控制", "Remote control", "remote", go)
        }
        SettingsSection(settingText("编码", "Coding"))
        SettingsGroup {
            Nav(AppIcons.Code, "Hooks", "Hooks", "hooks", go)
            Nav(AppIcons.Hub, "MCP", "MCP", "mcp", go)
            Nav(AppIcons.Checklist, "Skills", "Skills", "skills", go)
            Nav(AppIcons.Description, "知识库", "Knowledge", "knowledge", go)
            Nav(AppIcons.Spark, "Work 扩展", "Work extensions", "extensions", go)
        }
    }
    // Shared services stay in General; these links retain their mode-specific entry points.
    if (mode == "chat") {
        SettingsSection(settingText("聊天配置", "Chat configuration"))
        SettingsGroup {
            Nav(AppIcons.Agents, "人格库", "Personas", "personas", go)
            Nav(AppIcons.WorkspaceTabs, "配置库", "Configuration library", "chatConfigs", go)
            Nav(AppIcons.RemoteRelay, "远程机器人", "Remote bots", "remoteBots", go)
            Nav(AppIcons.Image, "拓展", "Chat extensions", "chatExtensions", go)
            Nav(AppIcons.Description, "知识库", "Knowledge", "knowledge", go)
            Nav(AppIcons.Browser, "网页搜索", "Web search", "browser", go)
        }
    }
}

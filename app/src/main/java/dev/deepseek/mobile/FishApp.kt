package dev.deepseek.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The conversation is a raised card that moves aside to reveal its session list. */
@Composable fun FishApp() = FontEnvironment { GlassWindowContent { FishAppContent() } }

@Composable
private fun FishAppContent() {
    val hostView = androidx.compose.ui.platform.LocalView.current
    val chatLayer = rememberGraphicsLayer()
    val chatBackdrop = remember(chatLayer) { ChatBackdrop(chatLayer, hostView) }
    val chromeLayer = rememberGraphicsLayer()
    val chromeBackdrop = remember(chromeLayer) { ChatBackdrop(chromeLayer, hostView) }
    val state = AssistantState
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(context) { AgentIdentity.load(context) }
    if (state.sessions.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    DisposableEffect(Unit) { onDispose { OfficialChatNavigation.dispose() } }
    val modeTransition = rememberAppModeTransition(state.appMode)
    val chatMode = modeTransition.displayed == "chat"
    val chatScope = rememberCoroutineScope()
    val roleChat = remember { RoleChatClient(context.applicationContext, chatScope) }
    val systemDark = isSystemInDarkTheme()
    val chatResumeRevision by roleChat.resumeRevision.collectAsState()
    LaunchedEffect(chatMode, roleChat.service, roleChat.refreshTick, chatResumeRevision) {
        if (chatMode)
            runChatRefreshPolling(refresh = { roleChat.refresh() }, online = { roleChat.online })
    }
    val searchOverlay = remember { DrawerSearchController() }
    val searchProgress = rememberDrawerSearchProgress(searchOverlay)
    val sceneStates = rememberSaveableStateHolder()
    var settings by rememberSaveable { mutableStateOf(false) }
    var settingsEntry by rememberSaveable { mutableStateOf("main") }
    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(MainActivity.drawerRequested.value) {
        if (MainActivity.drawerRequested.value) {
            WorkspaceState.hide()
            drawerOpen = true
            MainActivity.drawerRequested.value = false
        }
    }
    LaunchedEffect(MainActivity.workRequested.value) {
        MainActivity.workRequested.value?.let { id ->
            if (state.sessions.any { it.id == id }) {
                state.appMode = "work"
                state.select(id)
                drawerOpen = false
                settings = false
                WorkspaceState.hide()
            }
            MainActivity.workRequested.value = null
        }
    }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(drawerOpen, state.appMode) { focusManager.clearFocus() }
    LaunchedEffect(MainActivity.chatRequested.value) {
        MainActivity.chatRequested.value?.let { (service, room) ->
            if (service == "local" || service in roleChat.endpoints) {
                state.switchMode("chat")
                roleChat.select(service)
                roleChat.open(room)
                settings = false
                drawerOpen = false
                WorkspaceState.hide()
            }
            MainActivity.chatRequested.value = null
        }
    }
    var retainedSettings by remember { mutableStateOf(false) }
    var settingsEntryFromWork by remember { mutableStateOf(false) }
    val motion = remember { Animatable(0f) }
    val workspaceOpen = WorkspaceState.visible
    val workspaceMotion =
        animateFloatAsState(
            if (workspaceOpen) 1f else 0f,
            UiSpring.drawer(.001f),
            label = "right-workspace",
        )
    SandboxDownloadPrompt()
    LaunchedEffect(workspaceOpen, WorkspaceState.navigationRevision) {
        if (workspaceOpen) {
            drawerOpen = false
            settings = false
            retainedSettings = false
        }
        focusManager.clearFocus()
    }
    val conversationShape = remember { RoundedCornerShape(34.dp) }
    val cardAside = remember {
        derivedStateOf {
            drawerOpen ||
                motion.value > .001f ||
                WorkspaceState.visible ||
                workspaceMotion.value > .001f
        }
    }
    val workspaceChrome by remember {
        derivedStateOf { WorkspaceState.visible || workspaceMotion.value > .001f }
    }
    val showingSettings = (settings || retainedSettings) && !settingsEntryFromWork
    val showingFlClash = showingSettings && settingsEntry == "flclash"
    val settingsFade =
        animateFloatAsState(
            if (showingSettings) 1f else 0f,
            tween(220),
            label = "settings-chrome-fade",
        )
    val settingsFading by remember(settingsFade) { derivedStateOf { settingsFade.value < 1f } }
    // The host needs only the settled/paused boundary, never each settings-fade frame.
    val ambientMotionAllowed by
        remember(cardAside, modeTransition, settingsFade, showingSettings) {
            derivedStateOf {
                !cardAside.value &&
                    !modeTransition.chatFraction.isRunning &&
                    settingsFade.value == (if (showingSettings) 1f else 0f)
            }
        }
    LaunchedEffect(drawerOpen, settings) {
        if (settings && settingsEntryFromWork) {
            motion.snapTo(1f)
            settingsEntryFromWork = false
        }
        motion.animateTo(if (drawerOpen) 1f else 0f, UiSpring.drawer(.001f))
        if (!settings) retainedSettings = false
    }
    val snack = remember { SnackbarHostState() }
    val density = LocalDensity.current
    LaunchedEffect(state.error) {
        if (state.error.isNotBlank()) {
            val error = state.error
            state.error = ""
            snack.showSnackbar(error)
        }
    }
    BackHandler(!workspaceOpen && (settings || drawerOpen)) {
        if (drawerOpen) drawerOpen = false
        else if (settings) {
            retainedSettings = true
            settings = false
            drawerOpen = true
        } else {
            retainedSettings = false
            drawerOpen = false
        }
    }
    val darkSurface = showingSettings && systemDark
    val darkSystemBars = darkSurface && !drawerOpen
    DisposableEffect(hostView, darkSystemBars, showingFlClash) {
        if (!showingFlClash)
            MainActivity.current?.window?.let { window ->
                androidx.core.view.WindowCompat.getInsetsController(window, hostView).apply {
                    isAppearanceLightStatusBars = !darkSystemBars
                    isAppearanceLightNavigationBars = !darkSystemBars
                }
            }
        onDispose {}
    }
    val accent = WhaleBlue
    val lightColors =
        remember(accent) {
            lightColorScheme(
                primary = accent,
                onPrimary = Color.White,
                background = Color.White,
                surface = Color.White,
                onSurface = WhaleInk,
                onSurfaceVariant = WhaleMuted,
                outline = WhaleLine,
                secondaryContainer = WhaleTint,
            )
        }
    val darkColors = remember(accent) { darkColorScheme(primary = lerp(accent, Color.White, .38f)) }
    // Keep MaterialTheme's static locals stable when only the drawer target changes.
    val pageShapes = remember {
        Shapes(
            extraSmall = ContinuousShape(8.dp),
            small = ContinuousShape(12.dp),
            medium = ContinuousShape(18.dp),
            large = ContinuousShape(24.dp),
            extraLarge = ContinuousShape(30.dp),
        )
    }
    MaterialTheme(
        colorScheme = if (darkSurface) darkColors else lightColors,
        shapes = pageShapes,
    ) {
        val cardSettingsColor =
            if (systemDark) MaterialTheme.colorScheme.surface else DshaSurface.page
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            LocalRoleChat provides roleChat,
            LocalAmbientMotionAllowed provides ambientMotionAllowed,
            LocalDrawerSearch provides searchOverlay,
            LocalSettingsNavigation provides
                { destination ->
                    settingsEntry = destination
                    retainedSettings = destination != "conversation"
                    settings = destination != "conversation"
                    drawerOpen = false
                    WorkspaceState.hide()
                },
        ) {
            Box(Modifier.fillMaxSize().background(WhaleDrawer)) {
                BoxWithConstraints(
                    Modifier.fillMaxSize()
                        .inactiveIf(roleChat.panel in setOf("profile", "details", "role-model"))
                        .searchBackgroundBlur(searchProgress)
                        .inactiveIf(
                            searchOverlay.visible || modeTransition.displayed != state.appMode,
                        )
                        .background(WhaleDrawer),
                ) {
                    val drawerWidth = this.maxWidth * .82f
                    val drawerPx = with(density) { drawerWidth.toPx() }
                    // Keep the measured drawer warm. Unplaced content cannot draw, receive input,
                    // or expose accessibility nodes, and reopening preserves its search/scroll
                    // state.
                    Box(
                        Modifier.width(drawerWidth)
                            .fillMaxHeight()
                            .layout { measurable, constraints ->
                                val placeable = measurable.measure(constraints)
                                layout(placeable.width, placeable.height) {
                                    if (cardAside.value) placeable.placeRelative(0, 0)
                                }
                            }
                            .inactiveIf(!drawerOpen),
                    ) {
                        // The drawer retains its light palette while a dark settings card moves.
                        MaterialTheme(colorScheme = lightColors) {
                            CompositionLocalProvider(LocalContentColor provides WhaleInk) {
                                RetainedModeContent(modeTransition, Modifier.fillMaxSize()) {
                                    mode,
                                    _ ->
                                    Box(
                                        Modifier.fillMaxSize()
                                            .then(
                                                if (mode == "chat")
                                                    Modifier.windowInsetsPadding(
                                                        WindowInsets.safeDrawing.only(
                                                            WindowInsetsSides.Horizontal,
                                                        ),
                                                    )
                                                else Modifier.systemBarsPadding(),
                                            ),
                                    ) {
                                        SessionDrawer(
                                            chatMode = mode == "chat",
                                            onSelect = {
                                                settings = false
                                                retainedSettings = false
                                                drawerOpen = false
                                            },
                                            onSettings = {
                                                settingsEntry = "main"
                                                retainedSettings = true
                                                settings = true
                                                drawerOpen = false
                                            },
                                            onFlClash = {
                                                settingsEntry = "flclash"
                                                retainedSettings = true
                                                settings = true
                                                drawerOpen = false
                                            },
                                            onSandbox = {
                                                settingsEntry = "sandbox"
                                                retainedSettings = true
                                                settings = true
                                                drawerOpen = false
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Box(
                        Modifier.fillMaxSize()
                            .graphicsLayer {
                                val progress = motion.value
                                val raised = progress > .001f
                                // Keep a retained RenderNode without allocating a full-screen
                                // offscreen texture
                                // on the first drawer frame. Decorative background work is paused.
                                compositingStrategy = CompositingStrategy.Auto
                                translationX = drawerPx * progress
                                // The retained page includes circular buttons and text.
                                // Use one scale on both axes throughout the drawer animation.
                                val pageScale = 1f - .055f * progress
                                scaleX = pageScale
                                scaleY = pageScale
                                transformOrigin = TransformOrigin(0f, .5f)
                                // Keep the outline and elevation stable while the layer moves.
                                shadowElevation = 10.dp.toPx() * progress.coerceIn(0f, 1f)
                                shape = conversationShape
                                clip = raised
                                ambientShadowColor = Color(0xFF4B5260)
                                spotShadowColor = Color(0xFF4B5260)
                            }
                            .drawBehind {
                                drawRect(
                                    lerp(WhaleConversation, cardSettingsColor, settingsFade.value),
                                )
                            }
                            .testTag("conversation-card"),
                    ) {
                        Box(
                            Modifier.fillMaxSize()
                                .onPlaced { chromeBackdrop.viewport = it }
                                .then(
                                    if (showingFlClash) Modifier
                                    else
                                        Modifier.chatBackdrop(chromeBackdrop, listOf(chatBackdrop)),
                                ),
                        ) {
                            Box(
                                Modifier.fillMaxSize().graphicsLayer {
                                    translationX =
                                        -size.width * workspaceMotion.value.coerceIn(0f, 1f)
                                },
                            ) {
                                Crossfade(
                                    showingSettings,
                                    Modifier.fillMaxSize(),
                                    tween(220),
                                    label = "settings-conversation-fade",
                                ) { isSettings ->
                                    Column(
                                        Modifier.fillMaxSize()
                                            .inactiveIf(
                                                drawerOpen ||
                                                    workspaceOpen ||
                                                    isSettings != showingSettings,
                                            )
                                            .then(
                                                if (isSettings && settingsEntry == "flclash")
                                                    Modifier
                                                else
                                                    Modifier.windowInsetsPadding(
                                                            if (isSettings)
                                                                WindowInsets.systemBars
                                                                    .union(
                                                                        WindowInsets.displayCutout,
                                                                    )
                                                                    .only(
                                                                        WindowInsetsSides
                                                                            .Horizontal,
                                                                    )
                                                            else
                                                                WindowInsets.displayCutout.only(
                                                                    WindowInsetsSides.Horizontal,
                                                                ),
                                                        )
                                                        .then(
                                                            if (!isSettings && chatMode) Modifier
                                                            else Modifier.imePadding(),
                                                        ),
                                            ),
                                    ) {
                                        if (isSettings && settingsEntry == "flclash")
                                            FlClashPane(drawerOpen, { motion.value <= .001f }) {
                                                drawerOpen = true
                                            }
                                        else if (isSettings)
                                            SettingsScreen(
                                                entry = settingsEntry,
                                                openSandboxTerminal = { id ->
                                                    retainedSettings = false
                                                    settings = false
                                                    drawerOpen = false
                                                    WorkspaceState.openUserTerminal(id)
                                                },
                                                onCreatePlugin = {
                                                    state
                                                        .addSession(state.current.projectId)
                                                        .apply {
                                                            creatorMode = true
                                                            phoneTools = false
                                                            fileTools = false
                                                            terminalEnabled = false
                                                        }
                                                    state.appMode = "work"
                                                    state.persist()
                                                    retainedSettings = false
                                                    settings = false
                                                    drawerOpen = false
                                                },
                                            ) {
                                                if (settingsEntry != "personal") {
                                                    retainedSettings = true
                                                    settings = false
                                                }
                                                drawerOpen = true
                                            }
                                        else
                                            RetainedModeContent(
                                                modeTransition,
                                                Modifier.fillMaxSize(),
                                            ) { mode, active ->
                                                sceneStates.SaveableStateProvider(
                                                    if (mode == "chat") "im-" + roleChat.service
                                                    else "work-${state.selectedId}",
                                                ) {
                                                    if (mode == "chat")
                                                        RoleChatScreen(
                                                            active &&
                                                                !drawerOpen &&
                                                                !showingSettings,
                                                        ) {
                                                            drawerOpen = true
                                                        }
                                                    else
                                                        ConversationScreen(
                                                            cardAside,
                                                            chatBackdrop,
                                                            active,
                                                        )
                                                }
                                            }
                                    }
                                }
                                if (!chatMode) ReasoningBubble()
                            }
                            if (!chatMode) ConversationWorkspace(workspaceMotion)
                        }
                        if (
                            "work" in modeTransition.visited &&
                                (!showingSettings || workspaceChrome || settingsFading)
                        ) {
                            val title by remember {
                                derivedStateOf {
                                    state.current.headerTitle
                                }
                            }
                            ConversationTitleBar(
                                title = title,
                                usage = state.current.usage,
                                navigationLabel =
                                    when {
                                        workspaceOpen -> "返回会话"
                                        else -> "会话列表"
                                    },
                                onNavigate = {
                                    if (workspaceOpen) WorkspaceState.hide() else drawerOpen = true
                                },
                                workspaceMotion = workspaceMotion,
                                workspaceOpen = workspaceOpen,
                                fontWeight = FontWeight.Medium,
                                modifier =
                                    Modifier.inactiveIf(chatMode || drawerOpen || showingSettings)
                                        .graphicsLayer {
                                            alpha =
                                                modeTransition.weight("work") *
                                                    (if (workspaceChrome) 1f
                                                    else 1f - settingsFade.value)
                                        }
                                        .layout { measurable, constraints ->
                                            val title = measurable.measure(constraints)
                                            layout(title.width, title.height) {
                                                if (modeTransition.weight("work") > 0f)
                                                    title.placeRelative(0, 0)
                                            }
                                        },
                                backdrop = chromeBackdrop,
                            )
                        }
                        if (drawerOpen)
                            Box(
                                Modifier.fillMaxSize()
                                    .clickable(
                                        interactionSource =
                                            remember {
                                                androidx.compose.foundation.interaction
                                                    .MutableInteractionSource()
                                            },
                                        indication = null,
                                    ) {
                                        retainedSettings = false
                                        drawerOpen = false
                                    }
                                    .pointerInput(Unit) {
                                        detectHorizontalDragGestures { change, drag ->
                                            if (drag < -8f) {
                                                change.consume()
                                                drawerOpen = false
                                            }
                                        }
                                    },
                            )
                        else if (
                            (!settings || settingsEntry in setOf("personal", "flclash")) &&
                                !workspaceOpen
                        )
                            Box(
                                Modifier.align(Alignment.CenterStart)
                                    .width(if (ExperienceSettings.taskNavigation) 8.dp else 18.dp)
                                    .fillMaxHeight()
                                    .pointerInput(Unit) {
                                        var dragged = 0f
                                        detectHorizontalDragGestures(
                                            onDragStart = { dragged = 0f },
                                            onHorizontalDrag = { change, amount ->
                                                dragged += amount
                                                if (dragged > 30.dp.toPx()) {
                                                    change.consume()
                                                    drawerOpen = true
                                                }
                                            },
                                        )
                                    },
                            )
                        SnackbarHost(
                            snack,
                            Modifier.align(Alignment.BottomCenter).padding(bottom = 150.dp),
                        )
                    }
                    val pending = state.running?.takeIf { it.question.isNotBlank() }
                    if (
                        !chatMode &&
                            pending != null &&
                            (workspaceOpen ||
                                showingSettings ||
                                drawerOpen ||
                                state.selectedId != pending.sessionId)
                    )
                        QuestionCard(
                            pending,
                            Modifier.align(Alignment.BottomCenter)
                                .widthIn(max = 580.dp)
                                .navigationBarsPadding()
                                .imePadding(),
                        )
                }
                DrawerSearchOverlay(searchOverlay, searchProgress, if (chatMode) roleChat else null)
                if (chatMode || roleChat.panel.isNotBlank())
                    RoleChatPanels {
                        drawerOpen = false
                        settings = false
                    }
            }
        }
        OfficialLoginIsland()
        if (!chatMode) {
            ChangesPanel()
            ReasoningIsland()
            FilePreview()
        }
        DevicePermissionPrompt()
        if (state.showAccessibilityInfo)
            WhaleSheet("允许助手查看和操作界面", close = { state.showAccessibilityInfo = false }) {
                Text(
                    "仅在你启动任务期间，助手会读取屏幕文字和截图，并通过 DeepSeek API 理解界面；可执行点击、滑动和文字输入。\n\n任务数据会发送至 DeepSeek，可能包含屏幕上的个人信息。你可以随时在应用或通知栏停止任务，并在系统设置中撤销权限。\n\n继续后，请在系统设置中手动启用“DSHA 手机助手”。",
                    fontSize = 13.sp,
                    color = WhaleMuted,
                )
                DshaActionRow(
                    Modifier.align(Alignment.End).padding(top = 16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    DshaTonalButton(onClick = { state.showAccessibilityInfo = false }) {
                        DshaButtonLabel("暂不开启")
                    }
                    DshaTonalButton(
                        onClick = {
                            state.showAccessibilityInfo = false
                            MainActivity.current?.startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS,
                                ),
                            )
                        },
                    ) {
                        DshaButtonLabel("了解并打开设置")
                    }
                }
            }
    }
}

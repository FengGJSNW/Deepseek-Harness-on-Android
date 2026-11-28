package dev.deepseek.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun RoleAvatar(
    id: String,
    name: String,
    image: String,
    large: Boolean = false,
    size: androidx.compose.ui.unit.Dp = if (large) 54.dp else 40.dp,
) {
    val client = LocalRoleChat.current
    var photo by remember(client.service, image) { mutableStateOf<File?>(null) }
    LaunchedEffect(client.service, image, client.online) {
        if (image.isNotBlank() && photo == null) {
            runCatching { client.file(image) }
                .onSuccess { photo = it }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }
    val colors =
        listOf(
            Color(0xFF426C83),
            Color(0xFF806579),
            Color(0xFF53796E),
            Color(0xFF74688C),
            Color(0xFF806645),
        )
    Box(
        Modifier.size(size)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(colors[Math.floorMod(id.hashCode(), colors.size)]),
        contentAlignment = Alignment.Center,
    ) {
        if (photo != null)
            AsyncImage(photo, name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else
            Text(
                name.take(1).ifBlank { "聊" },
                color = Color.White,
                fontSize = minOf(23f, size.value * .45f).sp,
            )
    }
}

@Composable
internal fun ChatMemberAvatar(client: RoleChatClient, id: String) {
    if (id == "user") UserProfileAvatar(40.dp)
    else RoleAvatar(id, client.identity(id), client.role(id)?.optString("avatar").orEmpty())
}

@Composable
internal fun ChatAction(text: String, click: () -> Unit) {
    DshaButton(onClick = click, style = DshaButtonStyle.Tonal) { DshaButtonLabel(text) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RoleChatScreen(active: Boolean, drawer: () -> Unit) {
    val c = LocalRoleChat.current
    val r = c.roomInfo
    val inputBoundary = remember(c.service, c.room) { ChatInputBoundary() }
    var voiceOverlay by remember { mutableStateOf<VoiceOverlayState?>(null) }
    LaunchedEffect(active, c.messageLocation?.requestId, r?.optString("id")) {
        val location = c.messageLocation
        if (
            active &&
                r == null &&
                location != null &&
                location.serviceId == c.service &&
                location.roomId == c.room
        )
            c.finishMessageLocation(location.requestId, false)
    }
    DisposableEffect(active, c.service, c.room) {
        if (active) ChatNotifications.reading = c.service + "/" + c.room
        onDispose { if (active) ChatNotifications.reading = "" }
    }
    val col = MaterialTheme.colorScheme
    val page = WhaleConversation
    val owner = LocalView.current
    val layer = rememberGraphicsLayer()
    val backdrop = remember(owner, layer) { ChatBackdrop(layer, owner) }
    val clipboard = LocalClipboardManager.current
    val density = LocalDensity.current
    BackHandler(active && c.panel == "", onBack = drawer)
    val headerInset =
        pageHeaderInsets.asPaddingValues().calculateTopPadding() + ConversationTitleBarHeight
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
        Box(
            Modifier.fillMaxSize()
                .onPlaced {
                    backdrop.viewport = it
                    inputBoundary.root = it
                }
                .dismissChatPanelOutside(inputBoundary)
                .background(page)
                .testTag("role-chat-screen"),
        ) {
            Column(Modifier.fillMaxSize()) {
                if (c.status.isNotBlank())
                    Text(
                        c.status,
                        Modifier.fillMaxWidth()
                            .padding(top = headerInset)
                            .clickable { c.status = "" }
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        color = col.primary,
                        fontSize = 13.sp,
                    )
                if (r == null) {
                    Box(
                        Modifier.fillMaxSize().chatBackdrop(backdrop).background(page),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                if (c.state.items("rooms").isEmpty()) "还没有聊天" else "选择一段聊天",
                                color = col.onSurface,
                            )
                            ChatAction(
                                if (c.state.items("rooms").isEmpty()) "创建第一个角色" else "打开聊天列表",
                            ) {
                                if (c.state.items("rooms").isEmpty()) c.panel = "create"
                                else drawer()
                            }
                        }
                    }
                } else
                    key(c.service, c.room, c.entered) {
                        val list = rememberLazyListState()
                        val dragging by list.interactionSource.collectIsDraggedAsState()
                        val sendAtEntry = remember { c.sentRevision }
                        var composerHeight by remember { mutableIntStateOf(0) }
                        val bottomInset = with(density) { composerHeight.toDp() }

                        val scope = rememberCoroutineScope {
                            kotlinx.coroutines.Dispatchers.Main.immediate
                        }
                        var following by remember { mutableStateOf(c.messageLocation == null) }
                        var menu by remember { mutableStateOf<JSONObject?>(null) }
                        var target by remember { mutableStateOf("") }
                        var forwarding by remember { mutableStateOf("") }
                        LaunchedEffect(active) {
                            if (!active) {
                                menu = null
                                target = ""
                                forwarding = ""
                            }
                        }
                        val timeline = c.timeline
                        val last = timeline.lastOrNull()
                        val initialUnread = remember { r.optInt("unread") }
                        var initial by remember { mutableStateOf(true) }
                        val highlighted =
                            rememberChatMessageHighlight(c, list, active) {
                                initial = false
                                following = false
                            }
                        val currentHighlighted by rememberUpdatedState(highlighted)
                        val currentDragging by rememberUpdatedState(dragging)
                        LaunchedEffect(list) {
                            snapshotFlow {
                                Triple(
                                    currentDragging,
                                    list.canScrollForward,
                                    c.messageLocation != null || currentHighlighted.isNotEmpty(),
                                )
                            }
                                .collect { (moving, more, locating) ->
                                    if (locating) return@collect
                                    if (moving) following = !more else if (!more) following = true
                                }
                        }
                        LaunchedEffect(c.sentRevision) {
                            if (c.sentRevision != sendAtEntry) {
                                initial = false
                                following = true
                                list.requestScrollToItem(c.timeline.size + 1)
                            }
                        }
                        // Images and the input dock can resize after the message was inserted.
                        LaunchedEffect(list, active) {
                            snapshotFlow {
                                if (
                                    active &&
                                        c.messageLocation == null &&
                                        currentHighlighted.isEmpty() &&
                                        following &&
                                        !initial &&
                                        !currentDragging &&
                                        list.canScrollForward
                                )
                                    list.layoutInfo
                                else null
                            }
                                .collect { info ->
                                    if (info != null && info.totalItemsCount > 0)
                                        list.requestScrollToItem(info.totalItemsCount - 1)
                                }
                        }
                        LaunchedEffect(last, active) {
                            if (
                                last != null &&
                                    active &&
                                    c.messageLocation == null &&
                                    currentHighlighted.isEmpty()
                            ) {
                                if (initial && initialUnread > 0 && c.online) {
                                    following = false
                                    c.history(true) { mid ->
                                        scope.launch {
                                            if (c.sentRevision != sendAtEntry) return@launch
                                            list.scrollToItem(
                                                1 +
                                                    c.messages
                                                        .indexOfFirst { it.optString("id") == mid }
                                                        .coerceAtLeast(0),
                                            )
                                            following = !list.canScrollForward
                                        }
                                    }
                                } else if (following && !dragging)
                                    list.requestScrollToItem(timeline.size + 1)
                                initial = false
                            }
                        }
                        LaunchedEffect(composerHeight) {
                            if (
                                active &&
                                    composerHeight > 0 &&
                                    following &&
                                    !dragging &&
                                    !initial &&
                                    timeline.isNotEmpty()
                            )
                                list.requestScrollToItem(timeline.size + 1)
                        }
                        LaunchedEffect(
                            last?.optLong("seq"),
                            following,
                            active,
                            list.canScrollForward,
                        ) {
                            val seq = last?.optLong("seq") ?: return@LaunchedEffect
                            if (
                                active &&
                                    following &&
                                    !list.canScrollForward &&
                                    seq > r.optLong("seen") &&
                                    c.online
                            )
                                c.act("settings", chatJson("room" to c.room, "seen" to seq))
                        }
                        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                            val bubbleWidth = (maxWidth * .75f).coerceAtMost(520.dp)
                            LazyColumn(
                                Modifier.fillMaxSize().chatBackdrop(backdrop).background(page),
                                state = list,
                                contentPadding =
                                    PaddingValues(
                                        start = 12.dp,
                                        end = 12.dp,
                                        bottom = bottomInset + 12.dp,
                                        top = 12.dp + if (c.status.isBlank()) headerInset else 0.dp,
                                    ),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                item(key = "older") {
                                    if (c.hasOlder && c.messages.size >= 80)
                                        ChatAction("加载更早的消息") { c.history() }
                                }
                                itemsIndexed(timeline, key = { _, m -> m.getString("id") }) {
                                    index,
                                    m ->
                                    val stamp = m.optLong("stamp")
                                    if (
                                        index == 0 ||
                                            stamp - timeline[index - 1].optLong("stamp") > 300000
                                    )
                                        Box(
                                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                chatTime(stamp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = col.onSurfaceVariant,
                                            )
                                        }

                                    val author = m.getString("author")
                                    val mine = author == "user"
                                    val who = c.identity(author)
                                    val parts = m.items("parts")
                                    if (m.optString("status") == "withdrawn") {
                                        Text(
                                            "你撤回了一条消息",
                                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                            style = PrismTypography.footnote,
                                            color = col.onSurfaceVariant,
                                            textAlign =
                                                androidx.compose.ui.text.style.TextAlign.Center,
                                        )
                                    } else if (
                                        parts.size == 1 && parts[0].optString("type") == "poke"
                                    ) {
                                        Box(
                                            Modifier.fillMaxWidth(),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                who +
                                                    " 戳一戳 " +
                                                    c.identity(parts[0].getString("id")),
                                                Modifier.padding(vertical = 6.dp)
                                                    .testTag("chat-poke-notice"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = col.onSurfaceVariant,
                                            )
                                        }
                                    } else
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .chatSearchHighlight(
                                                    highlighted == m.getString("id"),
                                                ),
                                            horizontalArrangement =
                                                if (mine) Arrangement.End else Arrangement.Start,
                                        ) {
                                            if (!mine)
                                                LiquidMenuAnchor(
                                                    target == m.getString("id"),
                                                    { target = "" },
                                                    placement = MenuPlacement.BelowControl,
                                                    tag = "chat-author-menu",
                                                    anchor = {
                                                        Box(
                                                            Modifier.clip(
                                                                    androidx.compose.foundation
                                                                        .shape
                                                                        .CircleShape,
                                                                )
                                                                .testTag("chat-avatar-$author")
                                                                .semantics {
                                                                    customActions =
                                                                        listOf(
                                                                            CustomAccessibilityAction(
                                                                                "戳一戳 $who",
                                                                            ) {
                                                                                c.send(
                                                                                    listOf(
                                                                                        chatJson(
                                                                                            "type" to
                                                                                                "poke",
                                                                                            "id" to
                                                                                                author,
                                                                                        ),
                                                                                    ),
                                                                                )
                                                                            },
                                                                        )
                                                                }
                                                                .combinedClickable(
                                                                    onClickLabel = "$who 的头像",
                                                                    onLongClickLabel = "与发送者互动",
                                                                    onClick = {},
                                                                    onDoubleClick = {
                                                                        c.send(
                                                                            listOf(
                                                                                chatJson(
                                                                                    "type" to
                                                                                        "poke",
                                                                                    "id" to author,
                                                                                ),
                                                                            ),
                                                                        )
                                                                    },
                                                                    onLongClick = {
                                                                        target = m.getString("id")
                                                                    },
                                                                ),
                                                        ) {
                                                            RoleAvatar(
                                                                author,
                                                                who,
                                                                c.role(author)
                                                                    ?.optString("avatar")
                                                                    .orEmpty(),
                                                            )
                                                        }
                                                    },
                                                ) {
                                                    ChatGlassAction(
                                                        AppIcons.Chat,
                                                        "@ 提及",
                                                        {
                                                            c.mention(author)
                                                            target = ""
                                                        },
                                                    )
                                                    ChatGlassAction(
                                                        AppIcons.Agents,
                                                        "查看角色资料",
                                                        {
                                                            c.peer = author
                                                            c.panel = "profile"
                                                            target = ""
                                                        },
                                                    )
                                                }
                                            Column(
                                                Modifier.padding(horizontal = 7.dp)
                                                    .widthIn(max = bubbleWidth),
                                                horizontalAlignment =
                                                    if (mine) Alignment.End else Alignment.Start,
                                            ) {
                                                if (!mine && r.optString("kind") == "group")
                                                    Text(
                                                        who,
                                                        fontSize = 11.sp,
                                                        color =
                                                            MaterialTheme.colorScheme
                                                                .onSurfaceVariant,
                                                    )
                                                val bodyParts = parts.filter {
                                                    it.optString("type") != "reply"
                                                }
                                                val bare =
                                                    bodyParts.size == 1 &&
                                                        bodyParts.first().optString("type") in
                                                            listOf("image", "sticker")
                                                val fill =
                                                    when {
                                                        bare -> Color.Transparent
                                                        parts.firstOrNull()?.optString("type") ==
                                                            "forward" -> col.surfaceVariant
                                                        mine -> outgoingBubbleColor(WhaleBlue)
                                                        else -> incomingChatBubbleColor(col)
                                                    }
                                                val text =
                                                    remember(parts) {
                                                        parts
                                                            .filter {
                                                                it.optString("type") == "text"
                                                            }
                                                            .joinToString("\n") {
                                                                it.optString("text")
                                                            }
                                                    }
                                                val actions = buildList {
                                                    if (text.isNotBlank())
                                                        add(
                                                            PrismEditAction("复制文字") {
                                                                clipboard.setText(
                                                                    AnnotatedString(text),
                                                                )
                                                                menu = null
                                                            },
                                                        )
                                                    if (
                                                        mine &&
                                                            m.optLong("pendingUntil") >
                                                                System.currentTimeMillis()
                                                    )
                                                        add(
                                                            PrismEditAction("撤回") {
                                                                c.act(
                                                                    "withdraw",
                                                                    chatJson(
                                                                        "room" to c.room,
                                                                        "id" to m.getString("id"),
                                                                    ),
                                                                )
                                                                menu = null
                                                            },
                                                        )
                                                    add(
                                                        PrismEditAction("引用回复") {
                                                            c.compose(
                                                                c.draft,
                                                                c.segments.filter {
                                                                    it.optString("type") != "reply"
                                                                } +
                                                                    chatJson(
                                                                        "type" to "reply",
                                                                        "id" to m.getString("id"),
                                                                    ),
                                                            )
                                                            menu = null
                                                        },
                                                    )
                                                    add(
                                                        PrismEditAction("合并转发") {
                                                            forwarding = m.getString("id")
                                                            menu = null
                                                        },
                                                    )
                                                    if (!mine)
                                                        add(
                                                            PrismEditAction("与发送者互动") {
                                                                target = m.getString("id")
                                                                menu = null
                                                            },
                                                        )
                                                    if (r.optString("kind") == "dm")
                                                        add(
                                                            PrismEditAction("保存为私聊记忆") {
                                                                c.act(
                                                                    "remember",
                                                                    chatJson(
                                                                        "role" to
                                                                            r.getString("peer"),
                                                                        "room" to c.room,
                                                                        "id" to m.getString("id"),
                                                                    ),
                                                                )
                                                                menu = null
                                                            },
                                                        )
                                                    if (
                                                        m.optString("status") in
                                                            listOf("streaming", "queued", "failed")
                                                    )
                                                        add(
                                                            PrismEditAction("取消回复") {
                                                                c.act(
                                                                    "cancel",
                                                                    chatJson(
                                                                        "room" to c.room,
                                                                        "id" to m.getString("id"),
                                                                    ),
                                                                )
                                                                menu = null
                                                            },
                                                        )
                                                }
                                                PrismContextMenuAnchor(
                                                    menu?.optString("id") == m.getString("id"),
                                                    { menu = null },
                                                    actions,
                                                    anchor = {
                                                        Column(
                                                            Modifier.testTag(
                                                                    "bubble-" + m.getString("id"),
                                                                )
                                                                .clip(ContinuousShape(16.dp))
                                                                .background(fill)
                                                                .combinedClickable(
                                                                    onClickLabel = "消息操作",
                                                                    onLongClickLabel = "消息操作",
                                                                    onClick = { menu = m },
                                                                    onLongClick = { menu = m },
                                                                )
                                                                .padding(
                                                                    horizontal =
                                                                        if (bare) 0.dp else 12.dp,
                                                                    vertical =
                                                                        if (bare) 0.dp else 8.dp,
                                                                ),
                                                        ) {
                                                            ChatBodyParts(
                                                                mine,
                                                                bodyParts,
                                                                m.getString("id"),
                                                                onUserTextExpand = {
                                                                    following = false
                                                                },
                                                            )
                                                            if (
                                                                m.optString("status") ==
                                                                    "streaming" && parts.isEmpty()
                                                            )
                                                                Text(
                                                                    "正在回复…",
                                                                    color =
                                                                        MaterialTheme.colorScheme
                                                                            .onSurfaceVariant,
                                                                )
                                                        }
                                                    },
                                                )
                                                parts
                                                    .firstOrNull { it.optString("type") == "reply" }
                                                    ?.let { quote ->
                                                        ChatQuote(
                                                            quote.getString("id"),
                                                            Modifier.padding(top = 6.dp),
                                                        )
                                                    }
                                                if (m.optBoolean("outbox")) ChatOutboxActions(c, m)
                                                else if (m.optString("status") == "sending")
                                                    Text(
                                                        "发送中",
                                                        fontSize = 11.sp,
                                                        color = col.onSurfaceVariant,
                                                    )
                                                if (m.optString("status") == "send_failed") {
                                                    val sendError = m.optString("error")
                                                    if (sendError.isNotBlank())
                                                        Text(
                                                            sendError,
                                                            fontSize = 12.sp,
                                                            color = col.error,
                                                            softWrap = true,
                                                        )
                                                    if (!m.optBoolean("outbox"))
                                                        ChatAction("重试发送") {
                                                            c.retrySend(m.getString("id"))
                                                        }
                                                }
                                                if (
                                                    m.optString("status") in
                                                        listOf("failed", "cancelled", "queued")
                                                ) {
                                                    Text(
                                                        m.optString("error").ifEmpty {
                                                            if (m.optString("status") == "queued")
                                                                "等待回复"
                                                            else "已取消"
                                                        },
                                                        fontSize = 12.sp,
                                                        color = col.error,
                                                    )
                                                    if (m.optString("status") != "queued")
                                                        ChatAction("重试回复") {
                                                            c.act(
                                                                "retry",
                                                                chatJson(
                                                                    "room" to c.room,
                                                                    "id" to m.getString("id"),
                                                                ),
                                                            )
                                                        }
                                                }
                                            }
                                            if (mine) UserProfileAvatar(40.dp)
                                        }
                                }
                                item(key = "latest") { Spacer(Modifier.height(1.dp)) }
                            }
                            if (!following && list.canScrollForward)
                                Box(
                                    Modifier.align(Alignment.BottomEnd)
                                        .padding(end = 10.dp, bottom = bottomInset + 6.dp),
                                ) {
                                    ChatGlassButton("回到最新 ↓") {
                                        following = true
                                        scope.launch { list.scrollToItem(timeline.size + 1) }
                                    }
                                }
                            Box(
                                Modifier.align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .onSizeChanged { composerHeight = it.height },
                            ) {
                                FooterFade(Modifier.matchParentSize(), page.copy(alpha = .56f))
                                RoleComposer(active, inputBoundary) { voiceOverlay = it }
                            }
                        }
                        if (forwarding.isNotEmpty())
                            ForwardSelection(c, forwarding) { forwarding = "" }
                    }
            }
            HeaderFade(
                Modifier.fillMaxWidth().height(headerInset + 24.dp),
                page,
            )
            PageTitleRow(
                title = r?.getString("name") ?: "聊天",
                modifier =
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(pageHeaderInsets)
                        .height(ConversationTitleBarHeight)
                        .testTag("chat-title-bar"),
                titleModifier = Modifier.testTag("chat-title"),
                leading = { ChatHeaderIcon("聊天列表", AppIcons.Menu, drawer) },
                trailing = {
                    if (r != null)
                        ChatHeaderIcon("聊天详情", AppIcons.MoreHoriz) { c.panel = "details" }
                },
            )
            voiceOverlay?.let { VoiceRecordingOverlay(it) }
        }
    }
}

internal fun chatTime(stamp: Long): String {
    val date = java.time.Instant.ofEpochMilli(stamp).atZone(java.time.ZoneId.systemDefault())
    val today = java.time.LocalDate.now(date.zone)
    val pattern =
        when (date.toLocalDate()) {
            today -> "HH:mm"
            today.minusDays(1) -> "'昨天' HH:mm"
            else -> "M月d日 HH:mm"
        }
    return date.format(
        java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.SIMPLIFIED_CHINESE),
    )
}

package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private enum class RoomFilter(val label: String, val kind: String) {
    All("全部", ""),
    Direct("私聊", "dm"),
    Group("群聊", "group"),
}

@Composable
internal fun RoleChatDrawer(onOpen: () -> Unit, onSettings: () -> Unit) {
    val client = LocalRoleChat.current
    val search = requireNotNull(LocalDrawerSearch.current)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val host = LocalView.current
    val density = LocalDensity.current
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer, host) { ChatBackdrop(layer, host) }
    val colors = MaterialTheme.colorScheme
    val drawerColor = WhaleDrawer
    var filter by rememberSaveable(client.service) { mutableStateOf(RoomFilter.All) }
    var options by remember(client.service, filter) { mutableStateOf("") }
    val rooms =
        remember(client.state, filter) {
            client.state.items("rooms").filter {
                filter == RoomFilter.All || it.optString("kind") == filter.kind
            }
        }
    val scroll = key(client.service, filter) { rememberLazyListState() }
    LaunchedEffect(scroll.isScrollInProgress) { if (scroll.isScrollInProgress) options = "" }
    var headerHeight by remember { mutableStateOf(150.dp) }
    var footerHeight by remember { mutableStateOf(62.dp) }
    fun openRoom(id: String) {
        focus.clearFocus()
        keyboard?.hide()
        if (client.open(id)) onOpen()
    }
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
        Box(
            Modifier.fillMaxSize().onPlaced { backdrop.viewport = it }.testTag("session-drawer"),
        ) {
            // Only the background and conversation list enter the glass capture.
            Column(
                Modifier.fillMaxSize()
                    .chatBackdrop(backdrop)
                    .background(
                        Brush.verticalGradient(listOf(drawerColor, drawerColor)),
                    ),
            ) {
                Spacer(Modifier.height(headerHeight))
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    LazyColumn(
                        Modifier.fillMaxSize().testTag("im-room-list"),
                        state = scroll,
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 5.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (rooms.isEmpty())
                            item {
                                Text(
                                    when (filter) {
                                        RoomFilter.Group -> "还没有群聊"
                                        RoomFilter.Direct -> "还没有私聊"
                                        RoomFilter.All -> "创建第一个角色，开始私聊"
                                    },
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 24.dp),
                                    color = colors.onSurfaceVariant,
                                    style = PrismTypography.callout,
                                )
                            }
                        items(rooms, key = { it.getString("id") }) { room ->
                            val id = room.getString("id")
                            RoomPreview(
                                client,
                                room,
                                client.room == id,
                                open = { openRoom(id) },
                                more = { options = id },
                                expanded = options == id,
                                dismiss = { options = "" },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(footerHeight))
            }
            if (scroll.canScrollBackward)
                Box(
                    Modifier.align(Alignment.TopCenter)
                        .padding(top = headerHeight)
                        .fillMaxWidth()
                        .height(13.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(drawerColor, Color.Transparent),
                            ),
                        ),
                )
            if (scroll.canScrollForward)
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .padding(bottom = footerHeight)
                        .fillMaxWidth()
                        .height(13.dp)
                        .background(
                            Brush.verticalGradient(listOf(Color.Transparent, drawerColor)),
                        ),
                )
            Column(
                Modifier.align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { headerHeight = with(density) { it.height.toDp() } }
                    .windowInsetsPadding(pageHeaderInsets)
                    .padding(start = 13.dp, end = 13.dp, bottom = 3.dp),
            ) {
                RoleDrawerHeader(
                    search,
                    onSearch = { bounds ->
                        options = ""
                        search.backdrop = backdrop
                        search.show(bounds) { item ->
                            search.close()
                            if (
                                item.chatServiceId.isNotEmpty() && item.chatMessageId.isNotEmpty()
                            ) {
                                focus.clearFocus()
                                keyboard?.hide()
                                if (
                                    client.openMessage(
                                        item.chatServiceId,
                                        item.chatRoomId,
                                        item.chatMessageId,
                                    )
                                )
                                    onOpen()
                            } else if (item.chatServiceId.isNotEmpty()) {
                                if (
                                    item.chatServiceId == "local" ||
                                        item.chatServiceId in client.endpoints
                                ) {
                                    if (client.select(item.chatServiceId)) openRoom(item.chatRoomId)
                                } else client.status = "聊天服务已移除，请重新选择服务"
                            } else openRoom(item.target)
                        }
                    },
                )
                RoomFilters(filter) { filter = it }
            }
            DrawerBottomActions(
                label = if (filter == RoomFilter.Group) "创建群聊" else "创建角色",
                primaryTag = "create-role",
                onPrimary = {
                    client.peer = ""
                    client.panel = if (filter == RoomFilter.Group) "group" else "create"
                },
                onSettings = onSettings,
                modifier =
                    Modifier.align(Alignment.BottomCenter)
                        .onSizeChanged { footerHeight = with(density) { it.height.toDp() } }
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                        ),
            )
        }
    }
}

@Composable
private fun RoleDrawerHeader(
    search: DrawerSearchController,
    onSearch: (Rect) -> Unit,
) {
    var modes by remember { mutableStateOf(false) }
    DrawerSearchHeader(
        work = false,
        searchVisible = search.visible,
        searchButtonAlpha = search.motion.button.value,
        onSearch = {
            modes = false
            onSearch(it)
        },
        modeExpanded = modes,
        onMode = { modes = !modes },
        modeMenu = {
            val afterReturn = LocalAfterMenuReturn.current
            GlassMenuRow(AppIcons.Chat, "Chat", "角色与群聊", selected = true) {
                afterReturn {}
            }
            GlassMenuRow(AppIcons.Terminal, "Work", "手机与终端工具") {
                afterReturn { OfficialChatNavigation.requestWork() }
            }
        },
    )
}

@Composable
private fun RoomFilters(filter: RoomFilter, choose: (RoomFilter) -> Unit) {
    PrismSlidingSegments(
        RoomFilter.entries.map { it to it.label },
        filter,
        choose,
        Modifier.padding(top = 3.dp, bottom = 3.dp).testTag("room-filters"),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomPreview(
    client: RoleChatClient,
    room: JSONObject,
    active: Boolean,
    open: () -> Unit,
    more: () -> Unit,
    expanded: Boolean,
    dismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val id = room.getString("id")
    val name = room.getString("name")
    val group = room.optString("kind") == "group"
    val unread = room.optInt("unread")
    val pinned = room.optInt("pinned") == 1
    val muted = room.optInt("muted") == 1
    val summary = room.optString("summary")
    val stamp = room.optLong("time")
    val state = buildList {
        add(if (group) "群聊" else "私聊")
        if (pinned) add("已置顶")
        if (muted) add("已静音")
        if (unread > 0) add("${unread} 条未读消息")
    }
        .joinToString("，")
    HeldContextMenuAnchor(
        expanded,
        dismiss,
        tag = "chat-room-menu",
        anchor = {
            Row(
                Modifier.fillMaxWidth()
                    .testTag("chat-row-" + id)
                    .clip(ContinuousShape(17.dp))
                    .background(
                        if (active) colors.primary.copy(alpha = .105f) else Color.Transparent,
                    )
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = "打开聊天",
                        onClick = open,
                        onLongClickLabel = "聊天选项",
                        onLongClick = more,
                    )
                    .semantics {
                        selected = active
                        stateDescription = state
                    }
                    .heightIn(min = 66.dp)
                    .padding(horizontal = 9.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.clearAndSetSemantics {}) {
                    if (group)
                        GroupChatAvatar(
                            client,
                            room.ids("members"),
                            room.optString("avatar"),
                            name,
                            44.dp,
                        )
                    else
                        RoleAvatar(
                            room.optString("peer", id),
                            name,
                            room.optString("avatar"),
                            size = 44.dp,
                        )
                }
                Column(
                    Modifier.weight(1f).padding(start = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            name,
                            Modifier.weight(1f),
                            style = PrismTypography.body,
                            fontWeight = if (unread > 0) FontWeight.Bold else FontWeight.Medium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (stamp > 0)
                            Text(
                                chatTime(stamp).substringBefore(' '),
                                Modifier.padding(start = 5.dp),
                                style = PrismTypography.footnote,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                            )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            summary,
                            Modifier.weight(1f),
                            style = PrismTypography.caption,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (pinned)
                            Icon(
                                AppIcons.ArrowUpward,
                                null,
                                Modifier.size(13.dp),
                                tint = colors.onSurfaceVariant,
                            )
                        if (muted)
                            Text(
                                "静音",
                                Modifier.clearAndSetSemantics {},
                                style = PrismTypography.footnote,
                                color = colors.onSurfaceVariant,
                            )
                        if (unread > 0)
                            Text(
                                if (unread > 99) "99+" else unread.toString(),
                                Modifier.clearAndSetSemantics {}
                                    .clip(ContinuousShape(12.dp))
                                    .background(
                                        if (muted) colors.surfaceVariant else colors.primary,
                                    )
                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                                style = PrismTypography.footnote,
                                color = if (muted) colors.onSurfaceVariant else colors.onPrimary,
                            )
                    }
                }
            }
        },
    ) {
        for ((key, enabled) in listOf("pinned" to pinned, "muted" to muted)) {
            val label = if (key == "pinned") "置顶" else "静音"
            ChatGlassAction(
                if (key == "pinned") AppIcons.ArrowUpward else AppIcons.NotificationsNone,
                if (enabled) "取消" + label else label,
                {
                    dismiss()
                    client.act("settings", chatJson("room" to id, key to if (enabled) 0 else 1))
                },
            )
        }
    }
}

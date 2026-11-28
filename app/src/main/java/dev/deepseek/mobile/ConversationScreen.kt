package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Edge-to-edge conversation with a shared display list for floating glass surfaces. */
@Composable
internal fun ColumnScope.ConversationScreen(
    cardAside: State<Boolean>,
    backdrop: ChatBackdrop,
    active: Boolean = true,
) {
    val state = AssistantState
    val c = state.current
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val navigateSettings = LocalSettingsNavigation.current
    var needsVision by remember(c.id, c.model) { mutableStateOf(false) }
    val messages = c.messages.toList()
    val hasMessages = messages.isNotEmpty()
    val groups = remember(messages) { conversationGroups(messages) }
    val groupKeys = remember(groups) { conversationGroupKeys(groups) }
    val anchors = workTaskAnchors(c, groups)
    val jobs = rememberCoroutineScope()
    val density = LocalDensity.current
    var followTail by rememberSaveable(c.id) { mutableStateOf(true) }
    var readingDetails by rememberSaveable(c.id) { mutableStateOf(false) }
    var composerHeight by remember { mutableIntStateOf(0) }
    val bottomPadding = maxOf(220.dp, with(density) { composerHeight.toDp() } + 16.dp)
    var showReturn by remember(c.id) { mutableStateOf(false) }
    var returnTravel by remember(c.id) { mutableFloatStateOf(0f) }
    val returnScroll =
        remember(c.id, density) {
            object : NestedScrollConnection {
                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (!followTail)
                        returnTravel =
                            (returnTravel + consumed.y / density.density).coerceAtLeast(0f)
                    return Offset.Zero
                }
            }
        }
    LaunchedEffect(followTail) { if (followTail) returnTravel = 0f }
    LaunchedEffect(list, c.id, density) {
        snapshotFlow {
            val layout = list.layoutInfo
            val tail = layout.visibleItemsInfo.lastOrNull { it.index == layout.totalItemsCount - 1 }
            val remaining =
                if (tail == null && layout.totalItemsCount > 0) Float.POSITIVE_INFINITY
                else
                    ((tail?.let { it.offset + it.size } ?: 0) + composerHeight -
                            layout.viewportEndOffset)
                        .toFloat()
            Pair(
                returnTravel,
                Triple(
                    followTail || !list.canScrollForward,
                    remaining / density.density,
                    (layout.viewportEndOffset - layout.viewportStartOffset) / density.density,
                ),
            )
        }
            .collect { (travel, position) ->
                val (atEnd, remaining, viewport) = position
                showReturn =
                    !atEnd && showConversationReturn(remaining, viewport, showReturn, travel)
            }
    }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) { if (dragging) followTail = false }
    LaunchedEffect(list.isScrollInProgress) {
        if (!readingDetails && !list.isScrollInProgress && !list.canScrollForward) followTail = true
    }
    val task =
        state.tasks.lastOrNull {
            it.sessionId == c.id && it.status in listOf("queued", "running", "waiting", "stopping")
        }
    val question = state.running?.takeIf { it.sessionId == c.id && it.question.isNotBlank() }
    LaunchedEffect(c.id, followTail, dragging, active) {
        if (active && followTail && !dragging)
            list.followConversationEnd {
                followTail && !readingDetails && !dragging && active
            }
    }
    ConversationLayout(
        companionInset = ShelfClearance,
        modifier = Modifier.weight(1f).fillMaxWidth(),
        backdrop = backdrop,
        composer = {
            Column(Modifier.onSizeChanged { composerHeight = it.height }) {
                if (question != null) QuestionCard(question)
                if (needsVision && c.images.isNotEmpty())
                    DshaTextButton(onClick = { navigateSettings("agents") }) {
                        DshaButtonLabel("配置图片理解工具")
                    }
                Composer(
                    c,
                    active = active,
                    onReturnToLatest =
                        if (showReturn)
                            ({
                                readingDetails = false
                                followTail = true
                            })
                        else null,
                ) {
                    when (AgentService.current?.send(c.draft.trim())) {
                        AgentService.SendResult.NEEDS_VISION -> needsVision = true
                        AgentService.SendResult.MISSING_KEY ->
                            android.widget.Toast.makeText(
                                    context,
                                    "无有效api key",
                                    android.widget.Toast.LENGTH_SHORT,
                                )
                                .show()
                        AgentService.SendResult.QUEUED -> {
                            keyboard?.hide()
                            readingDetails = false
                            followTail = true
                            list.requestScrollToItem(conversationGroups(c.messages).size)
                            jobs.launch { list.scrollToConversationEnd() }
                        }
                        null -> state.error = "连接引擎中，请稍后再试。"
                        else -> Unit
                    }
                }
            }
        },
        companion = {
            if (state.petEnabled && active)
                WhaleDock(
                    allowBubble = question == null,
                    wanderEnabled = !cardAside.value && question == null,
                    idleKey = c.id to c.draft,
                )
        },
        header = {
            Box(
                Modifier.fillMaxWidth()
                    .height(
                        82.dp +
                            with(LocalDensity.current) {
                                WindowInsets.statusBars.getTop(this).toDp()
                            },
                    )
                    .clipToBounds(),
            ) {
                HeaderBackdrop(Modifier.matchParentSize())
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().chatBackdrop(backdrop),
            ) {
                if (c.messages.isEmpty())
                    Text(
                        "你想在${state.projects.firstOrNull { it.id == c.projectId }?.title?.take(12) ?: "DSHA"}中构建什么？",
                        Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                        fontSize = 18.sp,
                        color = WhaleMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                else
                    key(c.id) {
                        ConversationSelectionHost(remember(groups) { groups.flatten() }) {
                            LazyColumn(
                                state = list,
                                modifier = Modifier.fillMaxSize().nestedScroll(returnScroll),
                                contentPadding =
                                    PaddingValues(
                                        start =
                                            if (
                                                anchors.size >= 2 &&
                                                    ExperienceSettings.taskNavigation
                                            )
                                                32.dp
                                            else 22.dp,
                                        end = 22.dp,
                                        top =
                                            82.dp +
                                                with(LocalDensity.current) {
                                                    WindowInsets.statusBars.getTop(this).toDp()
                                                },
                                        bottom = bottomPadding,
                                    ),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                itemsIndexed(groups, key = { index, _ -> groupKeys[index] }) {
                                    index,
                                    group ->
                                    if (group.first().type == "user" && group.size == 1)
                                        Box(
                                            Modifier.animateItem(
                                                placementSpec =
                                                    androidx.compose.animation.core.spring(
                                                        .88f,
                                                        420f,
                                                    ),
                                            ),
                                        ) {
                                            ChatMessage(
                                                group.first(),
                                                onUserTextExpand = {
                                                    readingDetails = true
                                                    followTail = false
                                                },
                                            )
                                        }
                                    else {
                                        val taskId =
                                            group.firstOrNull { it.taskId.isNotBlank() }?.taskId
                                        val task =
                                            AssistantState.tasks.firstOrNull { it.id == taskId }
                                        val completed =
                                            task?.status == "done" ||
                                                (task == null &&
                                                    group.none { it.type.startsWith("stream_") } &&
                                                    (index < groups.lastIndex || !state.busy))
                                        val timelineStatus =
                                            task?.status
                                                ?: when {
                                                    completed -> "done"
                                                    !state.busy || index < groups.lastIndex ->
                                                        "interrupted"
                                                    else -> null
                                                }
                                        CompositionLocalProvider(
                                            LocalConversationReadingAction provides
                                                {
                                                    readingDetails = true
                                                    followTail = false
                                                },
                                        ) {
                                            AgentTimeline(
                                                group,
                                                completed = completed,
                                                taskStatus = timelineStatus,
                                                startedAt = task?.startedAt ?: 0L,
                                                finishedAt = task?.finishedAt ?: 0L,
                                            )
                                        }
                                    }
                                }
                                if (
                                    task != null &&
                                        (task.status != "running" ||
                                            messages.none {
                                                it.taskId == task.id &&
                                                    it.type in
                                                        setOf("reasoning", "stream_reasoning") &&
                                                    it.text.isNotBlank()
                                            })
                                )
                                    item {
                                        androidx.compose.foundation.text.selection
                                            .DisableSelection {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    modifier = Modifier.padding(vertical = 8.dp),
                                                ) {
                                                    val phase =
                                                        when (task.status) {
                                                            "queued",
                                                            "waiting",
                                                            "stopping" -> AvatarPhase.WAITING
                                                            else -> task.avatarPhase
                                                        }
                                                    if (
                                                        AgentIdentity.mode in
                                                            setOf(
                                                                AvatarMode.WHALE,
                                                                AvatarMode.DOTS,
                                                            ) && !cardAside.value
                                                    )
                                                        AgentAvatar(40.dp, phase)
                                                    else
                                                        WorkStatusIcon(
                                                            workStatusKind(phase),
                                                            task.status,
                                                            Modifier.size(18.dp),
                                                        )
                                                    WorkStatusText(
                                                        when (task.status) {
                                                            "queued" -> "上一条回复结束后继续"
                                                            "stopping" -> "正在停止"
                                                            else -> task.progress
                                                        },
                                                        status = task.status,
                                                        fontSize = 12.sp,
                                                        modifier =
                                                            Modifier.padding(start = 9.dp)
                                                                .weight(1f),
                                                    )
                                                    if (task.status == "queued")
                                                        SmallIcon(AppIcons.Close, "取消这条消息") {
                                                            AgentService.current?.cancelTask(
                                                                task.id,
                                                            )
                                                        }
                                                }
                                            }
                                    }
                            }
                        }
                    }
            }
            if (hasMessages)
                ScrollEdgeGlass(
                    backdrop,
                    top = false,
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(170.dp),
                )
            TaskNavigator(
                anchors,
                { list.firstVisibleItemIndex },
                Modifier.padding(
                    top =
                        with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() } +
                            72.dp,
                    bottom = 190.dp,
                ),
            ) { anchor ->
                followTail = false
                returnTravel = Float.POSITIVE_INFINITY
                jobs.launch { list.scrollToItem(anchor.item, -with(density) { 90.dp.roundToPx() }) }
            }
        }
    }
}

@Composable
private fun Suggestion(text: String, click: () -> Unit) {
    Surface(onClick = click, shape = ContinuousShape(14.dp), color = Color(0xFFF5F6F9)) {
        Text(
            text,
            Modifier.padding(horizontal = 15.dp, vertical = 12.dp),
            fontSize = 12.sp,
            color = WhaleMuted,
        )
    }
}

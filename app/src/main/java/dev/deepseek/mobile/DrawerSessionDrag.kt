package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.io.Serializable
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

private const val DragPreviewWidth = .78f

internal sealed interface DrawerItem : Serializable {
    val id: String

    data class Chat(override val id: String) : DrawerItem

    data class Group(override val id: String) : DrawerItem
}

internal data class DrawerLanding(val key: DrawerItem, val after: Boolean = false)

/** New and legacy chats use recency. Explicit positions are local to their group. */
internal fun List<Conversation>.inDrawerOrder(): List<Conversation> {
    val (recent, arranged) = partition { it.drawerPosition < 0 }
    return recent.map { it to it.updatedAt }.sortedByDescending { it.second }.map { it.first } +
        arranged.sortedBy { it.drawerPosition }
}

internal class DrawerSessionDrag(val list: LazyListState) {
    var source by mutableStateOf<Conversation?>(null)
        private set

    var finger by mutableStateOf(Offset.Zero)
        private set

    private var grabY = 0f
    private var start = Offset.Zero
    private var moved by mutableStateOf(false)

    fun itemAt(point: Offset): LazyListItemInfo? {
        val layout = list.layoutInfo
        if (
            point.x < 0 ||
                point.x >= layout.viewportSize.width ||
                point.y < 0 ||
                point.y >= layout.viewportSize.height
        )
            return null
        val y = point.y + layout.viewportStartOffset
        return layout.visibleItemsInfo.firstOrNull {
            y >= it.offset && y < it.offset + it.size + layout.mainAxisItemSpacing
        }
    }

    val landing by derivedStateOf {
        val held = source ?: return@derivedStateOf null
        if (!moved) return@derivedStateOf null
        val item = itemAt(finger) ?: return@derivedStateOf null
        val key = item.key as? DrawerItem ?: return@derivedStateOf null
        if (key is DrawerItem.Chat && key.id == held.id) return@derivedStateOf null
        val belowCenter =
            finger.y + list.layoutInfo.viewportStartOffset >= item.offset + item.size / 2f
        DrawerLanding(key, after = key is DrawerItem.Chat && belowCenter)
    }

    fun begin(chat: Conversation, item: LazyListItemInfo, point: Offset) {
        start = point
        finger = point
        grabY = point.y + list.layoutInfo.viewportStartOffset - item.offset
        moved = false
        source = chat
    }

    fun move(point: Offset, slop: Float) {
        finger = point
        if (!moved && (point - start).getDistance() > slop) moved = true
    }

    fun previewOffset(inset: Float): IntOffset {
        val width = list.layoutInfo.viewportSize.width
        val gripX = minOf(start.x, width * DragPreviewWidth) - inset
        val left = (finger.x - gripX).coerceIn(0f, width * (1f - DragPreviewWidth))
        return IntOffset(left.roundToInt(), (finger.y - grabY).roundToInt())
    }

    fun finish() {
        source = null
        moved = false
    }

    private fun edgeSpeed(edge: Float): Float {
        if (!moved || source == null) return 0f
        val size = list.layoutInfo.viewportSize
        val p = finger
        if (p.x !in 0f..size.width.toFloat() || p.y !in 0f..size.height.toFloat()) return 0f
        val band = edge.coerceAtMost(size.height / 3f)
        return when {
            p.y < band && list.canScrollBackward -> (p.y - band) / band
            p.y > size.height - band && list.canScrollForward -> (p.y - size.height + band) / band
            else -> 0f
        }
    }

    suspend fun scrollAtEdges(edge: Float, maxSpeed: Float) {
        snapshotFlow { edgeSpeed(edge) }
            .collectLatest { speed ->
                if (speed == 0f) return@collectLatest
                var last = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    val seconds = ((now - last) / 1_000_000_000f).coerceIn(0f, .04f)
                    last = now
                    list.scrollBy(speed * maxSpeed * seconds)
                }
            }
    }
}

/** Keep the gesture on the viewport so its source may scroll completely off screen. */
@Composable
internal fun DrawerHistoryList(
    drag: DrawerSessionDrag,
    modifier: Modifier,
    onDrop: (Conversation, DrawerLanding) -> Unit,
    content: LazyListScope.() -> Unit,
) {
    val commit by rememberUpdatedState(onDrop)
    val haptics = rememberUiHaptics()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val held = drag.source
    LaunchedEffect(drag, held, density) {
        if (held != null) with(density) { drag.scrollAtEdges(52.dp.toPx(), 800.dp.toPx()) }
    }
    Box(
        modifier.clipToBounds().pointerInput(drag, haptics, direction) {
            awaitEachGesture {
                // Observe the down after row click handling. The long-press detector then waits
                // for the next event, rather than treating that same consumed down as a cancel.
                val down = awaitFirstDown(requireUnconsumed = false)
                val item = drag.itemAt(down.position) ?: return@awaitEachGesture
                val key = item.key as? DrawerItem.Chat ?: return@awaitEachGesture
                val fromEnd =
                    if (direction == LayoutDirection.Ltr) size.width - down.position.x
                    else down.position.x
                // The ellipsis has its own touch target, including the row's trailing inset.
                if (fromEnd <= 48.dp.toPx()) return@awaitEachGesture
                val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                val current =
                    drag.itemAt(press.position)?.takeIf { it.key == key } ?: return@awaitEachGesture
                val chat =
                    AssistantState.sessions.firstOrNull { it.id == key.id }
                        ?: return@awaitEachGesture
                drag.begin(chat, current, press.position)
                haptics.perform(UiHaptic.Selection)
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == press.id } ?: break
                        if (
                            change.isConsumed ||
                                event.changes.any { it.id != press.id && it.pressed }
                        )
                            break
                        drag.move(change.position, viewConfiguration.touchSlop)
                        change.consume()
                        if (!change.pressed) {
                            drag.landing?.let { commit(chat, it) }
                            break
                        }
                    }
                } finally {
                    drag.finish()
                }
            }
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("drawer-history"),
            state = drag.list,
            verticalArrangement = Arrangement.spacedBy(1.dp),
            content = content,
        )
        if (held != null) {
            val shape = ContinuousShape(12.dp)
            Box(
                Modifier.fillMaxWidth(DragPreviewWidth)
                    .absoluteOffset { drag.previewOffset(12.dp.toPx()) }
                    .height(48.dp)
                    .floatingIslandShadow(shape)
                    .background(Color.White, shape)
                    .clearAndSetSemantics {}
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    held.title,
                    color = WhaleInk,
                    style = PrismTypography.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun Modifier.drawerDropFeedback(drag: DrawerSessionDrag, key: DrawerItem): Modifier =
    drawWithContent {
        val target = drag.landing
        val hit = target?.key == key
        if (hit && key is DrawerItem.Group) {
            drawRoundRect(WhaleBlue.copy(alpha = .15f), cornerRadius = CornerRadius(10.dp.toPx()))
        }
        drawContent()
        if (hit && key is DrawerItem.Chat) {
            val stroke = 2.dp.toPx()
            val y = if (target.after) size.height - stroke / 2f else stroke / 2f
            val inset = 8.dp.toPx()
            drawLine(
                WhaleBlue,
                Offset(inset, y),
                Offset(size.width - inset, y),
                stroke,
                StrokeCap.Round,
            )
        }
    }

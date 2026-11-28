package dev.deepseek.mobile

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.collectLatest

/** Reach the bottom of a long final item, while streaming never snaps back to its first line. */
internal suspend fun LazyListState.scrollToConversationEnd(canFollow: () -> Boolean = { true }) {
    withFrameNanos {}
    if (!canFollow()) return
    // With a very small viewport the bottom padding can hide the final row entirely.
    // Re-jumping to that row after already reaching the end would oscillate forever.
    if (!canScrollForward) return
    val last = (layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
    if (layoutInfo.totalItemsCount == 0) return
    if (layoutInfo.visibleItemsInfo.none { it.index == last }) scrollToItem(last)
    withFrameNanos {}
    if (!canFollow()) return
    val layout = layoutInfo
    val tail =
        layout.visibleItemsInfo.lastOrNull { it.index == layout.totalItemsCount - 1 } ?: return
    val remaining =
        (tail.offset.toLong() + tail.size + layout.afterContentPadding - layout.viewportEndOffset)
            .coerceAtLeast(0)
    if (remaining > 0) scrollBy(remaining.toFloat())
}

/** Observe only geometry relevant to the tail; cancel this collector when the user scrolls away. */
internal suspend fun LazyListState.followConversationEnd(canFollow: () -> Boolean = { true }) {
    snapshotFlow {
        val layout = layoutInfo
        ConversationTailGeometry(
            layout.totalItemsCount,
            layout.viewportEndOffset,
            layout.afterContentPadding,
            layout.visibleItemsInfo.lastOrNull { it.index == layout.totalItemsCount - 1 }?.size,
        )
    }
        .collectLatest { if (canFollow()) scrollToConversationEnd(canFollow) }
}

private data class ConversationTailGeometry(
    val count: Int,
    val viewportEnd: Int,
    val bottomPadding: Int,
    val lastItemHeight: Int?,
)

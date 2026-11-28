package dev.deepseek.mobile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal fun chatLocationIndex(messages: List<JSONObject>, messageId: String): Int =
    if (messageId.isBlank()) -1
    else
        messages.indexOfFirst {
            it.optString("id") == messageId &&
                it.optString("status") !in setOf("withdrawn", "deleted")
        }

/** Locate only the current bounded timeline. A missing result never starts a history scan. */
@Composable
internal fun rememberChatMessageHighlight(
    client: RoleChatClient,
    list: LazyListState,
    active: Boolean,
    onLocate: () -> Unit,
): String {
    var highlighted by remember { mutableStateOf("") }
    val prepare by rememberUpdatedState(onLocate)
    val request = client.messageLocation
    val sentRevision = client.sentRevision
    var observedSentRevision by remember(client) { mutableIntStateOf(sentRevision) }
    LaunchedEffect(request?.requestId, active, sentRevision) {
        if (observedSentRevision != sentRevision) {
            observedSentRevision = sentRevision
            highlighted = ""
            // A new send takes over navigation. Release the previous search silently, without
            // reporting a missing message or allowing its suspended scroll to resume.
            request
                ?.takeIf { it.serviceId == client.service && it.roomId == client.room }
                ?.let { client.finishMessageLocation(it.requestId, true) }
            return@LaunchedEffect
        }
        val target = request ?: return@LaunchedEffect
        if (!active || target.serviceId != client.service || target.roomId != client.room)
            return@LaunchedEffect
        fun current() =
            client.messageLocation?.requestId == target.requestId &&
                target.serviceId == client.service &&
                target.roomId == client.room &&
                client.sentRevision == sentRevision
        prepare()
        highlighted = ""
        withFrameNanos {}
        if (!current()) return@LaunchedEffect
        val index = chatLocationIndex(client.timeline, target.messageId)
        if (index < 0) {
            client.finishMessageLocation(target.requestId, false)
            return@LaunchedEffect
        }
        val shown =
            try {
                list.scrollToItem(index + 1)
                withTimeoutOrNull(1000) {
                    snapshotFlow {
                        list.layoutInfo.visibleItemsInfo.any { it.key == target.messageId }
                    }
                        .first { it }
                } == true
            } catch (cancelled: CancellationException) {
                // A new user drag can interrupt only the scroll mutator. Lifecycle cancellation
                // still propagates; an interrupted locate must not leave a permanent pending
                // target.
                currentCoroutineContext().ensureActive()
                false
            } catch (_: IllegalArgumentException) {
                false
            }
        if (!current()) return@LaunchedEffect
        val found = shown && chatLocationIndex(client.timeline, target.messageId) >= 0
        if (found) highlighted = target.messageId
        client.finishMessageLocation(target.requestId, found)
    }
    LaunchedEffect(highlighted, active) {
        if (!active) highlighted = ""
        else if (highlighted.isNotEmpty()) {
            delay(1800)
            highlighted = ""
        }
    }
    // Stop blocking height-driven bottom following in the same composition as the new send.
    return if (observedSentRevision == sentRevision) highlighted else ""
}

@Composable
internal fun Modifier.chatSearchHighlight(highlighted: Boolean): Modifier {
    val alpha by
        animateFloatAsState(
            if (highlighted) .12f else 0f,
            tween(180),
            label = "chat-search-highlight",
        )
    return background(MaterialTheme.colorScheme.primary.copy(alpha = alpha), ContinuousShape(16.dp))
        .semantics { if (highlighted) stateDescription = "搜索定位的消息" }
}

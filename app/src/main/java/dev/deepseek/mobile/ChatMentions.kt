package dev.deepseek.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

internal fun List<org.json.JSONObject>.withoutMention(id: String) = filterNot {
    it.optString("type") == "at" && it.optString("id") == id
}

internal fun List<org.json.JSONObject>.withMention(id: String) =
    if (any { it.optString("type") == "at" && it.optString("id") == id }) this
    else this + chatJson("type" to "at", "id" to id)

internal data class MentionQuery(val start: Int, val end: Int, val query: String)

internal fun mentionQuery(value: TextFieldValue): MentionQuery? {
    if (!value.selection.collapsed || value.composition != null) return null
    val end = value.selection.end.coerceIn(0, value.text.length)
    val start = value.text.lastIndexOf('@', (end - 1).coerceAtLeast(0))
    if (start < 0 || start >= end) return null
    val previous = value.text.getOrNull(start - 1)
    if (
        previous != null && previous.code < 128 && (previous.isLetterOrDigit() || previous in "._-")
    )
        return null
    val query = value.text.substring(start + 1, end)
    if (query.length > 32 || query.any { it.isWhitespace() || it == '@' }) return null
    return MentionQuery(start, end, query)
}

/** Non-focusable menu: the IME and the draft's cursor stay owned by the composer. */
@Composable
internal fun ChatMentionMenu(
    anchor: Rect,
    members: List<Pair<String, String>>,
    dismiss: () -> Unit,
    choose: (String) -> Unit,
) {
    if (anchor.width <= 0f || members.isEmpty()) return
    BackHandler(onBack = dismiss)
    val density = LocalDensity.current
    val safeTop = WindowInsets.statusBars.getTop(density)
    var height by remember { mutableIntStateOf(0) }
    var cardBounds by remember { mutableStateOf(Rect.Zero) }
    val root = LocalView.current.rootView
    val provider = remember {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ) = IntOffset.Zero
        }
    }
    MenuPopup(provider, dismiss, PopupProperties(focusable = false, clippingEnabled = false)) {
        MenuDismissSurface(
            IntSize(root.width, root.height),
            expanded = true,
            card = { cardBounds },
            canClose = { true },
            close = dismiss,
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val available = with(density) { (anchor.top - safeTop).toDp() } - 8.dp
                val menuWidth =
                    with(density) { anchor.width.toDp() }
                        .coerceAtMost(280.dp)
                        .coerceAtMost(maxWidth)
                val maxLeft = with(density) { (maxWidth - menuWidth).roundToPx() }.coerceAtLeast(0)
                Box(
                    Modifier.offset {
                            IntOffset(
                                anchor.left.roundToInt().coerceIn(0, maxLeft),
                                (anchor.top.roundToInt() -
                                        height -
                                        with(density) { 8.dp.roundToPx() })
                                    .coerceAtLeast(safeTop),
                            )
                        }
                        .width(menuWidth)
                        .onSizeChanged { height = it.height }
                        .onGloballyPositioned { cardBounds = it.boundsInWindow() }
                        .testTag("chat-mention-menu"),
                ) {
                    val rowHeight = with(density) { 26.sp.toDp() + 16.dp }.coerceAtLeast(48.dp)
                    LiquidGlass(Modifier.matchParentSize(), corner = 20f, finish = GlassFinish.Menu)
                    LazyColumn(
                        Modifier.heightIn(
                                max =
                                    (rowHeight * 4 + 8.dp).coerceAtMost(
                                        available.coerceAtLeast(1.dp),
                                    ),
                            )
                            .clip(ContinuousShape(20.dp)),
                        contentPadding = PaddingValues(4.dp),
                    ) {
                        items(members, key = { it.first }) { (id, name) ->
                            DshaTextButton(
                                { choose(id) },
                                Modifier.fillMaxWidth()
                                    .height(rowHeight)
                                    .then(Modifier.testTag("mention-$id")),
                            ) {
                                Text(
                                    "@$name",
                                    Modifier.fillMaxWidth(),
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    style = PrismTypography.body,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@Composable
internal fun ToolRouteList(
    policy: ConnectionPolicy,
    op: Operation,
    update: (String, String, Boolean, String) -> Unit,
    connections: () -> Unit,
) {
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    var query by remember(op) { mutableStateOf("") }
    Column {
        ModelSearch(query) { query = it }
        val rows = policy.options(op).filter { it.matches(query) }
        val order = rows.map { it.ref }
        val state = rememberLazyListState()
        var moving by remember { mutableStateOf("") }
        var finger by remember { mutableFloatStateOf(0f) }
        val latestOrder by rememberUpdatedState(order)
        fun insertion(y: Float): String {
            val visible = state.layoutInfo.visibleItemsInfo
            val next = visible.firstOrNull { it.key != moving && y < it.offset + it.size / 2f }
            return next?.key as? String
                ?: latestOrder.getOrNull((visible.lastOrNull()?.index ?: -1) + 1).orEmpty()
        }
        val before = if (moving.isEmpty()) "" else insertion(finger)
        val send by rememberUpdatedState(update)
        LaunchedEffect(moving) {
            if (moving.isEmpty()) return@LaunchedEffect
            while (true) {
                withFrameMillis {}
                val height = state.layoutInfo.viewportEndOffset
                val edge = height * .12f
                if (edge > 0) {
                    val rate =
                        when {
                            finger < edge -> (finger - edge) / edge
                            finger > height - edge -> (finger - height + edge) / edge
                            else -> 0f
                        }
                    if (rate != 0f) state.scrollBy(rate.coerceIn(-1f, 1f) * edge * .24f)
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 400.dp).pointerInput(op, state, layoutDirection) {
                awaitEachGesture {
                    val down =
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val startX =
                        if (layoutDirection == LayoutDirection.Rtl) size.width - down.position.x
                        else down.position.x
                    if (startX !in 8.dp.toPx()..52.dp.toPx()) return@awaitEachGesture
                    val item =
                        state.layoutInfo.visibleItemsInfo
                            .firstOrNull {
                                down.position.y >= it.offset && down.position.y < it.offset + it.size
                            }
                            ?.key as? String ?: return@awaitEachGesture
                    if (item !in latestOrder) return@awaitEachGesture
                    down.consume()
                    try {
                        while (true) {
                            val change =
                                awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull {
                                    it.id == down.id
                                } ?: break
                            if (change.isConsumed) break
                            finger = change.position.y
                            if (
                                moving.isEmpty() &&
                                    kotlin.math.abs(finger - down.position.y) >
                                        viewConfiguration.touchSlop
                            )
                                moving = item
                            change.consume()
                            if (!change.pressed) {
                                if (moving == item && item in latestOrder)
                                    send("moveTarget", item, false, insertion(finger))
                                break
                            }
                        }
                    } finally {
                        moving = ""
                    }
                }
            },
            state = state,
        ) {
            items(rows, key = { it.ref }) { row ->
                Column {
                    Box(
                        Modifier.fillMaxWidth()
                            .height(2.dp)
                            .background(
                                if (moving.isNotEmpty() && before == row.ref) WhaleBlue
                                else Color.Transparent,
                            ),
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            AppIcons.Menu,
                            "拖动调整顺序",
                            Modifier.size(44.dp)
                                .semantics {
                                    customActions = buildList {
                                        val i = order.indexOf(row.ref)
                                        if (i > 0)
                                            add(
                                                CustomAccessibilityAction("上移") {
                                                    send("moveTarget", row.ref, false, order[i - 1])
                                                    true
                                                },
                                            )
                                        if (i in 0 until order.lastIndex)
                                            add(
                                                CustomAccessibilityAction("下移") {
                                                    send(
                                                        "moveTarget",
                                                        row.ref,
                                                        false,
                                                        order.getOrNull(i + 2).orEmpty(),
                                                    )
                                                    true
                                                },
                                            )
                                    }
                                }
                                .padding(12.dp),
                            tint = if (moving == row.ref) WhaleBlue else WhaleMuted,
                        )
                        Column(Modifier.weight(1f)) {
                            ModelName(row.model.title)
                            Text(
                                (listOf(row.connection.name) + row.tags().map { it.label }).joinToString(" · "),
                                style = PrismTypography.footnote,
                                color = WhaleMuted,
                            )
                        }
                        DshaSwitch(
                            if (op == Operation.CHAT) row.visible else row.ref in policy.routes[op].orEmpty(),
                            { send("enableTarget", row.ref, it, "") },
                            Modifier.testTag("enable-" + row.ref).semantics {
                                contentDescription = row.label
                            },
                        )
                    }
                }
            }
            if (rows.isEmpty() && query.isNotBlank())
                item { Text("没有匹配的模型或标签", Modifier.padding(16.dp)) }
            else if (rows.isEmpty())
                item { SettingsLink(AppIcons.Key, "前往模型与连接", "配置支持此操作的模型", connections) }
        }
    }
}

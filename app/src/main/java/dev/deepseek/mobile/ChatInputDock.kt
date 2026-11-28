package dev.deepseek.mobile

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal class ChatInputDock(
    val occupied: State<Float>,
    val tray: State<Float>,
    val trayHeight: Dp,
    val navigation: Dp,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberChatInputDock(stickers: Boolean, keyboardRequest: Int): ChatInputDock {
    val density = LocalDensity.current
    val height = appWindowSize().height
    val trayHeight =
        (height * .23f).coerceIn(if (height < 480.dp) 80.dp else 126.dp, 218.dp) + 52.dp
    val navigation = WindowInsets.navigationBars.getBottom(density).toFloat()
    val ime = WindowInsets.imeAnimationTarget.getBottom(density).toFloat()
    var lastKeyboard by remember { mutableFloatStateOf(with(density) { 260.dp.toPx() }) }
    var acknowledgedRequest by remember { mutableIntStateOf(0) }
    LaunchedEffect(ime, keyboardRequest) {
        if (ime > navigation) {
            lastKeyboard = ime - navigation
            acknowledgedRequest = keyboardRequest
        }
    }
    LaunchedEffect(keyboardRequest, stickers) {
        if (keyboardRequest > acknowledgedRequest && !stickers) {
            delay(1200)
            acknowledgedRequest = keyboardRequest
        }
    }
    val awaitingKeyboard = keyboardRequest > acknowledgedRequest && ime <= navigation
    val trayPixels = with(density) { trayHeight.toPx() }
    // Both trajectories start together: the composer never rides the closing IME to the bottom.
    val occupied =
        animateFloatAsState(
            if (stickers) trayPixels
            else if (awaitingKeyboard) lastKeyboard else (ime - navigation).coerceAtLeast(0f),
            tween(300, easing = CubicBezierEasing(.2f, .8f, .2f, 1f)),
            label = "chat-input-dock",
        )
    val tray =
        animateFloatAsState(
            if (stickers) trayPixels else 0f,
            tween(300, easing = CubicBezierEasing(.2f, .8f, .2f, 1f)),
            label = "chat-sticker-height",
        )
    return remember(occupied, tray, trayHeight, navigation, density) {
        ChatInputDock(occupied, tray, trayHeight, with(density) { navigation.toDp() })
    }
}

internal fun Modifier.chatKeyboardGap(dock: ChatInputDock) = layout { measurable, constraints ->
    val gap =
        (dock.occupied.value - dock.tray.value)
            .coerceAtLeast(0f)
            .roundToInt()
            .coerceAtMost(constraints.maxHeight)
    val placeable = measurable.measure(constraints.offset(vertical = -gap))
    layout(placeable.width, placeable.height + gap) { placeable.placeRelative(0, 0) }
}

@Composable
internal fun ChatTrayReveal(dock: ChatInputDock, content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
            val full = dock.trayHeight.roundToPx().coerceAtMost(constraints.maxHeight)
            val placeable = measurable.measure(constraints.copy(minHeight = full, maxHeight = full))
            val visible = dock.tray.value.roundToInt().coerceIn(0, full)
            layout(placeable.width, visible) { placeable.placeRelative(0, 0) }
        },
    ) {
        content()
    }
}

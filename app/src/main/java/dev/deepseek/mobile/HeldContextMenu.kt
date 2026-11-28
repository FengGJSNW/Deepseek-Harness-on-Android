package dev.deepseek.mobile

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*

/** A held list row stays in place; only the separate menu fades and settles beside the finger. */
@Composable
internal fun HeldContextMenuAnchor(
    expanded: Boolean,
    close: () -> Unit,
    tag: String,
    anchor: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var pressed by remember { mutableStateOf<Offset?>(null) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var retained by remember { mutableStateOf(false) }
    val opened = remember { Animatable(0f) }
    val view = LocalView.current
    val density = LocalDensity.current
    val source = LocalGlassBackdrop.current
    val overlays = LocalGlassBackdropOverlays.current
    val safeTop = WindowInsets.statusBars.getTop(density)
    val bottomInset =
        maxOf(WindowInsets.navigationBars.getBottom(density), WindowInsets.ime.getBottom(density))
    LaunchedEffect(expanded) {
        if (expanded) {
            origin =
                coordinates
                    ?.takeIf { it.isAttached }
                    ?.let { c ->
                        c.localToScreen(pressed ?: Offset(c.size.width / 2f, c.size.height / 2f))
                    } ?: Offset.Zero
            retained = true
        }
        opened.animateTo(
            if (expanded) 1f else 0f,
            if (expanded) spring(.8660254f, 400f) else tween(140, easing = FastOutLinearInEasing),
        )
        if (!expanded) retained = false
    }
    Box(
        Modifier.onGloballyPositioned { coordinates = it }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down =
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    pressed = down.position
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        pressed = null
                    }
                }
            },
    ) {
        anchor()
    }
    if (!retained) return
    val position =
        remember(origin, safeTop, bottomInset, density, view) {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset {
                    val root = IntArray(2)
                    view.rootView.getLocationOnScreen(root)
                    return heldMenuPosition(
                        origin - Offset(root[0].toFloat(), root[1].toFloat()),
                        popupContentSize,
                        windowSize.width,
                        safeTop,
                        menuViewportBottom(windowSize.height, view.rootView.height, bottomInset),
                        with(density) { 12.dp.roundToPx() },
                        with(density) { 8.dp.roundToPx() },
                    )
                }
            }
        }
    Popup(
        position,
        onDismissRequest = close,
        properties =
            PopupProperties(
                focusable = true,
                clippingEnabled = false,
                securePolicy = SecureFlagPolicy.Inherit,
            ),
    ) {
        GlassWindowContent {
            CompositionLocalProvider(
                LocalGlassBackdrop provides source,
                LocalGlassBackdropOverlays provides overlays,
                LocalGlassPress provides null,
            ) {
                Box(
                    Modifier.width(
                            minOf(232.dp, (appWindowSize().width - 24.dp).coerceAtLeast(48.dp)),
                        )
                        .graphicsLayer {
                            alpha = opened.value.coerceIn(0f, 1f)
                            scaleX = .96f + .04f * opened.value
                            scaleY = scaleX
                            translationY = 6.dp.toPx() * (1f - opened.value)
                            transformOrigin = TransformOrigin(.8f, 0f)
                        }
                        .inactiveIf(!expanded)
                        .testTag(tag),
                ) {
                    LiquidGlass(Modifier.matchParentSize(), corner = 24f, finish = GlassFinish.Menu)
                    Column(
                        Modifier.clip(ContinuousShape(24.dp))
                            .verticalScroll(rememberScrollState())
                            .padding(6.dp),
                        content = content,
                    )
                }
            }
        }
    }
}

package dev.deepseek.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import kotlin.math.*

internal class GlassInkCapture {
    var recorded by mutableStateOf(false)
    var image by mutableStateOf<ImageBitmap?>(null)
    var recording = false
    var homeDrawn by mutableStateOf(false)
}

internal val LocalGlassInkCapture = staticCompositionLocalOf<GlassInkCapture?> { null }
internal val LocalHideGlassPane = staticCompositionLocalOf { false }

/** The captured ink and its layout must describe the same value until the return lands. */
@Composable
internal fun <T> rememberMenuAnchorValue(value: T): T {
    val capture = LocalGlassInkCapture.current
    return if (capture == null) value else remember(capture) { value }
}

/** A display-list snapshot of the control's ink, excluding its glass, like withoutPanes(). */
internal fun Modifier.popupSourceInk(
    layer: GraphicsLayer,
    capture: GlassInkCapture,
    paneReady: Boolean,
    enabled: Boolean = true,
    returningHome: Boolean = false,
) = drawWithContent {
    if (!enabled) {
        drawContent()
        return@drawWithContent
    }
    if (!capture.recorded && size.width > 0 && size.height > 0) {
        layer.record {
            capture.recording = true
            try {
                this@drawWithContent.drawContent()
            } finally {
                capture.recording = false
            }
        }
        capture.recorded = true
    }
    if (!paneReady || !capture.recorded) {
        drawContent()
        if (returningHome) capture.homeDrawn = true
    }
}

internal class PopupPlacementState {
    var origin by mutableStateOf(IntOffset.Zero)
}

/**
 * One glass pane holds both moving shapes. Contents and the captured glyph have separate timing.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun PrismPopupSurface(
    clock: PrismPopupClock,
    anchor: Rect,
    window: IntSize,
    safeTop: Int,
    bottomInset: Int,
    width: Dp,
    placement: MenuPlacement,
    position: PopupPlacementState,
    sourceLayer: GraphicsLayer,
    sourceImage: ImageBitmap?,
    waitForSnapshot: Boolean,
    bare: Boolean,
    sharedGlass: Boolean,
    expanded: Boolean,
    alignedTop: Float? = null,
    restoreIcon: Boolean = false,
    receding: Float = 0f,
    recedeAnchorTop: Float = 0f,
    parentCard: Rect? = null,
    onCard: (Rect) -> Unit = {},
    canClose: () -> Boolean,
    close: () -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val glyphLayer = rememberGraphicsLayer()
    val homeInk = rememberGraphicsLayer()
    var card by remember { mutableStateOf(Rect.Zero) }
    var source by remember { mutableStateOf(Rect.Zero) }
    val sourcePane =
        when {
            clock.rowMorph -> source
            bare -> Rect(source.left - 12f, source.top - 6f, source.right + 12f, source.bottom + 6f)
            else -> source.deflate(4f)
        }
    val frame =
        when {
            sourcePane.isEmpty || card.isEmpty -> null
            clock.rowMorph -> PrismPopupMotion.row(clock.unfold, source, card)
            else -> clock.buttonFrame(sourcePane, card, bare)
        }
    val home =
        if (
            restoreIcon &&
                frame != null &&
                (clock.opening < PrismPopupMotion.OPEN_SECONDS || clock.returning != null)
        )
            PrismPopupMotion.homeLobe(frame, sourcePane)
        else null
    val tracking = LocalCarriedMenu.current
    var bodyCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val cardToken = remember { Any() }
    DisposableEffect(tracking, expanded) {
        if (expanded)
            tracking?.card(cardToken) {
                bodyCoordinates
                    ?.takeIf { it.isAttached }
                    ?.let {
                        Rect(
                            it.localToScreen(Offset.Zero),
                            it.localToScreen(
                                Offset(it.size.width.toFloat(), it.size.height.toFloat()),
                            ),
                        )
                    }
            }
        onDispose { tracking?.card(cardToken, null) }
    }
    val press =
        carriedCardPress(
            tracking,
            card.size * density.density,
            expanded &&
                receding == 0f &&
                !card.isEmpty &&
                (if (clock.rowMorph) clock.unfold >= .98f
                else clock.opening >= PrismPopupMotion.OPEN_SECONDS),
        )
    val trackingFinger = tracking?.dragging == true && expanded
    LaunchedEffect(trackingFinger, tracking, clock, press) {
        if (trackingFinger && tracking != null) {
            // The painted card can slide underneath a stationary finger without a new MotionEvent.
            snapshotFlow { Triple(clock.motion.value, press.lift.floatValue, press.pull.value) }
                .collect { withFrameNanos { tracking.refresh() } }
        }
    }
    val measured = frame != null && (!waitForSnapshot || sourceImage != null) && clock.retained
    SideEffect { if (measured) clock.ready = true }
    Layout(
        modifier =
            Modifier.offset { position.origin }
                .graphicsLayer {
                    alpha = if (clock.retained && clock.ready) 1f else 0f
                    val pull = press.transform()
                    translationX = pull.offset.x
                    translationY = pull.offset.y
                    scaleX = (1f - .05f * receding) * pull.scaleX
                    scaleY = (1f - .05f * receding) * pull.scaleY
                    transformOrigin =
                        if (receding > 0f && size.width > 0f && size.height > 0f) {
                            TransformOrigin(
                                (card.right * density.density / size.width).coerceIn(0f, 1f),
                                ((recedeAnchorTop - position.origin.y) / size.height).coerceIn(
                                    0f,
                                    1f,
                                ),
                            )
                        } else if (!card.isEmpty && size.width > 0 && size.height > 0)
                            TransformOrigin(
                                card.center.x * density.density / size.width,
                                card.center.y * density.density / size.height,
                            )
                        else TransformOrigin.Center
                }
                .pointerInput(source, card, expanded) {
                    if (!expanded) return@pointerInput
                    awaitEachGesture {
                        val down =
                            awaitFirstDown(
                                requireUnconsumed = true,
                                pass = PointerEventPass.Initial,
                            )
                        val point = down.position / density.density
                        if (canClose() && !card.contains(point)) {
                            down.consume()
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                if (!change.pressed) {
                                    close()
                                    break
                                }
                            }
                        }
                    }
                },
        content = {
            Box(
                Modifier.graphicsLayer {
                    val f = frame
                    if (f == null || card.isEmpty) {
                        alpha = 0f
                        return@graphicsLayer
                    }
                    val factor =
                        when {
                            clock.rowMorph -> 1f
                            clock.returning != null ->
                                min(f.platter.width / card.width, f.platter.height / card.height)
                            else -> f.platter.width / card.width
                        }
                    scaleX = factor
                    scaleY = factor
                    if (clock.rowMorph) {
                        transformOrigin = TransformOrigin(0f, 0f)
                        translationX = (f.platter.left - card.left) * density.density
                        translationY = (f.platter.top - card.top) * density.density
                    } else {
                        translationX = (f.platter.center.x - card.center.x) * density.density
                        translationY = (f.platter.center.y - card.center.y) * density.density
                    }
                    alpha = f.content
                    // Clip in platter coordinates. Scaling a final card's rounded rectangle
                    // leaves straight corners outside the moving oval when their aspects differ.
                    this.shape =
                        object : Shape {
                            override fun createOutline(
                                size: androidx.compose.ui.geometry.Size,
                                layoutDirection: LayoutDirection,
                                density: Density,
                            ): Outline {
                                val scale = factor.coerceAtLeast(.001f)
                                val w = f.platter.width * density.density / scale
                                val h = f.platter.height * density.density / scale
                                val left = if (clock.rowMorph) 0f else (size.width - w) / 2f
                                val top = if (clock.rowMorph) 0f else (size.height - h) / 2f
                                val path = Path()
                                path.addOutline(
                                    ContinuousShape((f.radius / scale).dp)
                                        .createOutline(
                                            androidx.compose.ui.geometry.Size(w, h),
                                            layoutDirection,
                                            density,
                                        ),
                                )
                                path.translate(Offset(left, top))
                                return Outline.Generic(path)
                            }
                        }
                    clip = true
                    renderEffect =
                        if (android.os.Build.VERSION.SDK_INT >= 31 && f.contentBlur > .1f)
                            BlurEffect(
                                f.contentBlur * density.density,
                                f.contentBlur * density.density,
                                TileMode.Decal,
                            )
                        else null
                },
            ) {
                Box(Modifier.onGloballyPositioned { bodyCoordinates = it }) {
                    content()
                    if (receding > 0f)
                        Canvas(Modifier.matchParentSize()) {
                            drawRect(Color.White.copy(alpha = .2f * receding))
                        }
                }
            }
            Box {
                if (frame != null) {
                    PrismGlassPane(
                        Modifier.matchParentSize(),
                        frame.platter,
                        frame.radius,
                        if (clock.rowMorph) null else frame.droplet,
                        frame.blend,
                        frame.glass,
                        (((if (bare || sharedGlass || clock.rowMorph) 0f else 2f) *
                                (1f - frame.shadow) + 8f * frame.shadow) * (1f - receding / 3f))
                            .dp,
                        material = frame.shadow,
                    )
                }
                if (home != null && home.second > 0f) {
                    PrismGlassPane(
                        Modifier.matchParentSize(),
                        home.first,
                        home.first.height / 2f,
                        null,
                        0f,
                        4f * home.second * (1f - home.second),
                        1.dp,
                    )
                }
            }
            Canvas(Modifier.fillMaxSize()) {
                if (home != null && home.second > 0f && sourceLayer.size.width > 0) {
                    val scale = home.first.height / sourcePane.height
                    val center = home.first.center * density.density
                    translate(
                        center.x - sourceLayer.size.width * scale / 2f,
                        center.y - sourceLayer.size.height * scale / 2f,
                    ) {
                        scale(scale, scale, Offset.Zero) {
                            homeInk.record(
                                size = sourceLayer.size,
                            ) {
                                if (sourceImage != null) drawImage(sourceImage)
                                else drawLayer(sourceLayer)
                            }
                            homeInk.alpha = home.second
                            homeInk.renderEffect = null
                            drawLayer(homeInk)
                        }
                    }
                }
                val f = frame ?: return@Canvas
                val drop = f.droplet ?: return@Canvas
                if (f.glyph <= 0f || sourceLayer.size.width == 0) return@Canvas
                val width =
                    if (clock.rowMorph) source.width
                    else drop.width * source.width / sourcePane.width
                val height =
                    if (clock.rowMorph) source.height
                    else drop.height * source.height / sourcePane.height
                glyphLayer.record(size = sourceLayer.size) {
                    if (sourceImage != null) drawImage(sourceImage) else drawLayer(sourceLayer)
                }
                glyphLayer.alpha = f.glyph
                glyphLayer.renderEffect =
                    if (android.os.Build.VERSION.SDK_INT >= 31 && f.glyphBlur > .1f)
                        BlurEffect(f.glyphBlur * density.density, f.glyphBlur * density.density)
                    else null
                translate(
                    (if (clock.rowMorph) drop.left else drop.center.x - width / 2f) *
                        density.density,
                    (drop.center.y - height / 2f) * density.density,
                ) {
                    scale(
                        width * density.density / sourceLayer.size.width,
                        height * density.density / sourceLayer.size.height,
                        Offset.Zero,
                    ) {
                        if (clock.rowMorph) {
                            clipRect(
                                right = sourceLayer.size.width * (drop.width / width),
                                bottom = sourceLayer.size.height * (drop.height / height),
                            ) {
                                drawLayer(glyphLayer)
                            }
                        } else drawLayer(glyphLayer)
                    }
                }
            }
        },
    ) { children, constraints ->
        val margin = 16.dp.toPx()
        val bottom = (window.height - bottomInset).coerceAtLeast(safeTop + 1)
        val parentWidth = parentCard?.width ?: anchor.width
        val followingRow = placement == MenuPlacement.SelectedRow
        val requestedWidth =
            if (followingRow) min(width.toPx(), parentWidth * .89f) else width.toPx()
        val belowControl = anchor.bottom + 4.dp.toPx()
        val aboveControl = anchor.top - 8.dp.toPx()
        val spaceBelow = bottom - margin - belowControl
        val spaceAbove = aboveControl - safeTop - margin
        // Value pills near the keyboard/navigation bar must still open a usable list.
        // Keep the liquid flight, but choose the side with room for at least two options.
        val openAbove =
            alignedTop == null &&
                placement == MenuPlacement.BelowControl &&
                spaceBelow < min(176.dp.toPx(), spaceAbove)
        // A scrolled settings row can reach the top edge. Keep an Above menu usable there,
        // while model cards with sufficient space retain their bottom edge above the control.
        val openBelow =
            alignedTop == null &&
                placement == MenuPlacement.Above &&
                spaceAbove < min(176.dp.toPx(), spaceBelow)
        val contentTop =
            if (alignedTop != null)
                alignedTop.coerceIn(safeTop.toFloat(), max(safeTop.toFloat(), bottom - margin - 1f))
            else
                when (placement) {
                    MenuPlacement.SelectedRow ->
                        (anchor.top - 22.dp.toPx()).coerceIn(
                            safeTop.toFloat(),
                            max(safeTop.toFloat(), bottom - margin - 104.dp.toPx()),
                        )
                    MenuPlacement.BelowControl ->
                        (if (openAbove) safeTop + margin else belowControl).coerceIn(
                            safeTop.toFloat(),
                            max(safeTop.toFloat(), bottom - margin - 1f),
                        )
                    MenuPlacement.Above ->
                        if (openBelow)
                            belowControl.coerceIn(
                                safeTop.toFloat(),
                                max(safeTop.toFloat(), bottom - margin - 1f),
                            )
                        else safeTop + margin
                    else -> safeTop + margin
                }
        val cardWidth =
            min(requestedWidth.toInt(), (window.width - 2 * margin).toInt()).coerceAtLeast(1)
        val contentWidth =
            if (clock.rowMorph) {
                val t = (clock.unfold / .3f).coerceIn(0f, 1f)
                (anchor.width + (cardWidth - anchor.width) * t)
                    .roundToInt()
                    .coerceIn(1, window.width.coerceAtLeast(1))
            } else cardWidth
        val body =
            children[0].measure(
                Constraints(
                    maxWidth = contentWidth,
                    minWidth = contentWidth,
                    maxHeight =
                        (when {
                                placement == MenuPlacement.BelowControl ->
                                    min(360.dp.toPx(), if (openAbove) spaceAbove else spaceBelow)
                                placement == MenuPlacement.Above && alignedTop == null ->
                                    min(
                                        if (openBelow) spaceBelow else spaceAbove,
                                        bottom - margin - contentTop,
                                    )
                                else -> bottom - margin - contentTop
                            })
                            .toInt()
                            .coerceAtLeast(1),
                ),
            )
        val cardX =
            (if (followingRow) anchor.left + min(32.dp.toPx(), anchor.width * .09f)
                else anchor.right - cardWidth)
                .coerceIn(
                    margin,
                    max(margin, window.width - margin - cardWidth),
                )
        val cardY =
            (if (alignedTop != null) contentTop
                else
                    when (placement) {
                        MenuPlacement.SelectedRow -> contentTop
                        MenuPlacement.BelowControl ->
                            if (openAbove) aboveControl - body.height else contentTop
                        MenuPlacement.Below -> anchor.top - 8.dp.toPx()
                        MenuPlacement.Above ->
                            if (openBelow) contentTop else aboveControl - body.height
                    })
                .coerceIn(safeTop.toFloat(), max(safeTop.toFloat(), bottom - margin - body.height))
        val pad = max(body.width, body.height) * .1f + 28.dp.toPx()
        val left = max(0f, min(cardX, anchor.left) - pad).toInt()
        val top = max(0f, min(cardY, anchor.top) - pad).toInt()
        val right = min(window.width.toFloat(), max(cardX + cardWidth, anchor.right) + pad).toInt()
        val end = min(bottom.toFloat(), max(cardY + body.height, anchor.bottom) + pad).toInt()
        position.origin = IntOffset(left, top)
        onCard(Rect(cardX, cardY, cardX + cardWidth, cardY + body.height))
        val cardRect =
            Rect(
                (cardX - left) / density.density,
                (cardY - top) / density.density,
                (cardX + cardWidth - left) / density.density,
                (cardY + body.height - top) / density.density,
            )
        if (card != cardRect) card = cardRect
        val control = anchor.translate(Offset(-left.toFloat(), -top.toFloat()))
        val sourceRect =
            Rect(
                control.left / density.density,
                control.top / density.density,
                control.right / density.density,
                control.bottom / density.density,
            )
        if (source != sourceRect) source = sourceRect
        val fixed = Constraints.fixed((right - left).coerceAtLeast(1), (end - top).coerceAtLeast(1))
        val glass = children[1].measure(fixed)
        val glyph = children[2].measure(fixed)
        layout(fixed.maxWidth, fixed.maxHeight) {
            glass.place(0, 0, zIndex = 0f)
            glyph.place(0, 0, zIndex = 1f)
            body.place((cardX - left).roundToInt(), (cardY - top).roundToInt(), zIndex = 2f)
        }
    }
}

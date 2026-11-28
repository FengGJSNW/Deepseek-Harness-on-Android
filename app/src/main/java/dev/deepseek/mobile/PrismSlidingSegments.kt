package dev.deepseek.mobile

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.*
import kotlinx.coroutines.flow.first

/**
 * Compact Android port of prism_ui/navigation_dock.dart's FloatingNavigationBar. One moving lens,
 * separate bar-only capture, and complementary inside/outside ink clips. Travel/lift/follow/jelly
 * springs, release thresholds and fling projection follow that source. Uses horizontal labels at a
 * 48 dp touch height in place of the dock's vertical destinations. Source/license:
 * integrations/flclash.lock.json, assets/licenses/FlClash-GPL-3.0.txt.
 */
@Composable
internal fun <T> PrismSlidingSegments(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    optionTag: ((T) -> String)? = null,
    icon: ((T) -> ImageVector)? = null,
    dragSelection: Boolean = true,
    iconOnly: Boolean = false,
) {
    if (options.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val host = LocalView.current
    val layer = rememberGraphicsLayer()
    val bar = remember(layer, host) { ChatBackdrop(layer, host) }
    val parent = LocalGlassBackdrop.current
    val haptics = rememberUiHaptics()
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val choose by rememberUpdatedState(onSelect)
    val currentIndex by rememberUpdatedState(selectedIndex)
    val entries by rememberUpdatedState(options)
    var held by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var finger by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    var sequence by remember { mutableIntStateOf(0) }
    val lens = remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    val velocity = remember { mutableFloatStateOf(0f) }
    val lift = remember { Animatable(0f) }
    val wobble = remember { mutableFloatStateOf(0f) }
    val wobbleVelocity = remember { mutableFloatStateOf(0f) }
    // One spring follows a moving target. Pointer samples never cancel/restart its velocity.
    LaunchedEffect(held, sequence, selectedIndex) {
        if (
            kotlinx.coroutines
                .currentCoroutineContext()[androidx.compose.ui.MotionDurationScale]
                ?.scaleFactor == 0f
        ) {
            snapshotFlow { if (held) finger else currentIndex.toFloat() }
                .collect { lens.floatValue = it }
            return@LaunchedEffect
        }
        var previous = 0f
        runPrismClock { elapsed ->
            val target = if (held) finger else currentIndex.toFloat()
            val stiffness = if (dragging) 1024f else 246.74011f
            val damping = if (dragging) .9f else .85f
            val spring =
                PrismSpring(stiffness, damping, lens.floatValue, target, velocity.floatValue)
            val dt = (elapsed - previous).coerceAtLeast(0f)
            previous = elapsed
            lens.floatValue = spring.value(dt)
            velocity.floatValue = spring.velocity(dt)
            val acceleration =
                stiffness * (target - lens.floatValue) -
                    2 * damping * sqrt(stiffness) * velocity.floatValue
            val braking = max(0f, -acceleration * sign(velocity.floatValue))
            val shapeTarget = .2f * tanh(abs(velocity.floatValue) / 3f) - .15f * tanh(braking / 25f)
            val jelly =
                PrismSpring(100f, .4f, wobble.floatValue, shapeTarget, wobbleVelocity.floatValue)
            wobble.floatValue = jelly.value(dt)
            wobbleVelocity.floatValue = jelly.velocity(dt)
            !held &&
                abs(target - lens.floatValue) < .001f &&
                abs(velocity.floatValue) < .001f &&
                abs(wobble.floatValue) < .001f &&
                abs(wobbleVelocity.floatValue) < .001f
        }
        lens.floatValue = currentIndex.toFloat()
        velocity.floatValue = 0f
        wobble.floatValue = 0f
        wobbleVelocity.floatValue = 0f
    }
    LaunchedEffect(held, sequence) {
        if (sequence == 0) return@LaunchedEffect
        // A short tap still completes its lift, then lands once the lens arrives.
        lift.animateTo(1f, spring(1f, 631.6547f, visibilityThreshold = .001f))
        if (!held) {
            snapshotFlow { abs(currentIndex - lens.floatValue) }.first { it <= .04f }
            lift.animateTo(0f, spring(1f, 631.6547f, visibilityThreshold = .001f))
        }
    }
    val swell =
        animateFloatAsState(if (held) 1f else 0f, spring(.593f, 311f), label = "segment-press")
    val height = 48.dp + 20.dp * (density.fontScale - 1f).coerceAtLeast(0f)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
            .selectableGroup()
            .onPlaced { bar.viewport = it }
            .graphicsLayer {
                val growth = min(.25f, 16.dp.toPx() / size.width.coerceAtLeast(1f))
                scaleX = 1f + swell.value * growth
                scaleY = scaleX
            }
            .pointerInput(rtl, dragSelection) {
                awaitEachGesture {
                    val down =
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val inset = 4.dp.toPx()
                    val pitch = (size.width - inset * 2) / entries.size
                    fun at(x: Float): Float {
                        val position = ((if (rtl) size.width - x else x) - inset) / pitch - .5f
                        val edge = position.coerceIn(0f, entries.lastIndex.toFloat())
                        val overshoot = position - edge
                        return edge +
                            sign(overshoot) * .35f * (1 - 1 / (abs(overshoot) * .55f / .35f + 1))
                    }
                    val tracker = VelocityTracker()
                    var pressed = at(down.position.x).roundToInt().coerceIn(entries.indices)
                    var commit = false
                    held = true
                    sequence++
                    finger = pressed.toFloat()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val point = event.changes.firstOrNull { it.id == down.id } ?: break
                            tracker.addPosition(point.uptimeMillis, point.position)
                            val delta = point.position - down.position
                            // Overflow tracks scroll horizontally; a drag must not select a tab.
                            if (!dragSelection && abs(delta.x) > viewConfiguration.touchSlop) break
                            if (
                                !dragging &&
                                    abs(delta.y) > viewConfiguration.touchSlop &&
                                    abs(delta.y) > abs(delta.x)
                            )
                                break
                            if (!point.pressed) {
                                if (dragging) {
                                    val lead =
                                        tracker.calculateVelocity().x / pitch *
                                            (if (rtl) -1 else 1) *
                                            .1f
                                    pressed =
                                        (finger + lead)
                                            .roundToInt()
                                            .coerceIn(pressed - 1, pressed + 1)
                                            .coerceIn(entries.indices)
                                }
                                commit = true
                                point.consume()
                                break
                            }
                            if (abs(delta.x) > viewConfiguration.touchSlop) dragging = true
                            if (dragging) {
                                point.consume()
                                finger = at(point.position.x)
                                val index = finger.roundToInt().coerceIn(entries.indices)
                                if (index != pressed) haptics.perform(UiHaptic.Selection)
                                pressed = index
                            }
                        }
                    } finally {
                        held = false
                        dragging = false
                        if (commit && pressed != currentIndex) choose(entries[pressed].first)
                    }
                }
            },
    ) {
        val inset = 4.dp
        val pitch = (maxWidth - inset * 2) / options.size
        val restHeight = height - inset * 2
        val trackWidth = maxWidth
        val lensShape = remember(restHeight) { ContinuousShape(restHeight / 2) }
        // Geometry is consumed by draw/layer nodes only, never by composition or measurement.
        val rect =
            remember(pitch, height, trackWidth, density, rtl) {
                derivedStateOf {
                    val growth = 16.dp * lift.value.coerceIn(0f, 1f)
                    val width = (pitch + growth) * (1 + wobble.floatValue)
                    val tall = (restHeight + growth) * (1 - wobble.floatValue * 1.4f)
                    val logicalLeft = inset + pitch * (lens.floatValue + .5f) - width / 2
                    val left = if (rtl) trackWidth - logicalLeft - width else logicalLeft
                    val top = (height - tall) / 2
                    with(density) {
                        Rect(left.toPx(), top.toPx(), (left + width).toPx(), (top + tall).toPx())
                    }
                }
            }
        val path =
            remember(rect, density) {
                derivedStateOf {
                    val bounds = rect.value
                    val outline =
                        with(density) {
                            ContinuousShape((bounds.height / 2).toDp())
                                .createOutline(bounds.size, LayoutDirection.Ltr, density)
                        }
                    Path().apply {
                        when (outline) {
                            is Outline.Generic -> addPath(outline.path)
                            is Outline.Rounded -> addRoundRect(outline.roundRect)
                            is Outline.Rectangle -> addRect(outline.rect)
                        }
                        translate(bounds.topLeft)
                    }
                }
            }
        // Capture only the bar. The selection and glyphs can never sample themselves.
        Box(Modifier.matchParentSize().chatBackdrop(bar)) {
            LiquidGlass(
                Modifier.matchParentSize(),
                source = parent,
                corner = height.value / 2,
                finish = GlassFinish.Pill,
            )
        }
        val pane =
            Modifier.width(pitch).height(restHeight).graphicsLayer {
                val bounds = rect.value
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = bounds.left
                translationY = bounds.top
                scaleX = bounds.width / size.width
                scaleY = bounds.height / size.height
            }
        Box(
            pane
                .testTag("segment-lens")
                .graphicsLayer { alpha = 1 - lift.value.coerceIn(0f, 1f) }
                .background(colors.onSurface.copy(alpha = .085f), lensShape),
        )
        // Retain the optical layer across lift/landing; its measured size and shader stay fixed.
        LiquidGlass(
            pane.graphicsLayer { alpha = lift.value.coerceIn(0f, 1f) },
            source = bar,
            corner = restHeight.value / 2,
            shape = lensShape,
            tint = colors.surface.copy(alpha = .12f),
            finish = GlassFinish.Tinted,
        )
        @Composable
        fun ink(inside: Boolean) {
            Row(
                Modifier.matchParentSize()
                    .clearAndSetSemantics {}
                    .drawWithContent {
                        clipPath(path.value, if (inside) ClipOp.Intersect else ClipOp.Difference) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    .padding(horizontal = inset),
            ) {
                options.forEachIndexed { index, (id, label) ->
                    Row(
                        Modifier.weight(1f).fillMaxHeight().drawWithContent {
                            val proximity = (1 - abs(lens.floatValue - index)).coerceIn(0f, 1f)
                            val zoom =
                                if (inside) 1 + .16f * lift.value.coerceIn(0f, 1f) * proximity
                                else 1f
                            scale(zoom, zoom) { this@drawWithContent.drawContent() }
                        },
                        horizontalArrangement =
                            Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val color = if (inside) colors.primary else colors.onSurfaceVariant
                        icon?.let {
                            Icon(
                                it(id),
                                null,
                                Modifier.size(if (iconOnly) 22.dp else 17.dp),
                                tint = color,
                            )
                        }
                        if (!iconOnly)
                            Text(
                                label,
                                color = color,
                                style = PrismTypography.callout,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                    }
                }
            }
        }
        ink(false)
        ink(true)
        // Exactly one accessibility/keyboard target per destination; no ripple plates.
        Row(Modifier.matchParentSize().padding(horizontal = inset)) {
            options.forEach { (id, label) ->
                Box(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .then(optionTag?.let { Modifier.testTag(it(id)) } ?: Modifier)
                        .selectable(
                            selected == id,
                            role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { if (selected != id) onSelect(id) },
                        )
                        .semantics { text = AnnotatedString(label) },
                )
            }
        }
    }
}

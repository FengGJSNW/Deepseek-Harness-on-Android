package dev.deepseek.mobile

import android.animation.ValueAnimator
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

internal data class WhaleBubbleMessage(
    val revision: Int,
    val text: AnnotatedString,
    val sticker: Int = 0,
    val customSticker: String = "",
)

/** A revision owns its burst. Clearing the source never clears a later bubble on animation end. */
@Composable
internal fun WhaleSpeechBubble(
    message: WhaleBubbleMessage,
    visible: Boolean,
    bubbleOnRight: Boolean,
    onPop: (Int) -> Boolean,
    modifier: Modifier = Modifier,
) =
    key(message.revision) {
        var popped by remember { mutableStateOf(false) }
        var finished by remember { mutableStateOf(false) }
        var frozen by remember { mutableStateOf<WhaleBubbleMessage?>(null) }
        var bounds by remember { mutableStateOf(IntSize.Zero) }
        var origin by remember { mutableStateOf(Offset(.5f, .4f)) }
        val progress = remember { Animatable(0f) }
        val ambient = LocalAmbientMotionAllowed.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var active by
            remember(lifecycle) {
                mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            }
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, _ ->
                active = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        LaunchedEffect(popped, visible, ambient, active) {
            if (!popped || finished) return@LaunchedEffect
            if (visible && ambient && active && ValueAnimator.areAnimatorsEnabled()) {
                progress.animateTo(1f, tween(WhaleBubbleBurstDurationMs, easing = LinearEasing))
            } else progress.snapTo(1f)
            finished = true
        }
        val haptics = rememberUiHaptics()
        val pop by
            rememberUpdatedState<(Offset) -> Unit> { point ->
                if (!popped && visible && message.text.isNotBlank() && onPop(message.revision)) {
                    frozen = message
                    origin =
                        Offset(
                            (point.x / bounds.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                            (point.y / bounds.height.coerceAtLeast(1)).coerceIn(0f, 1f),
                        )
                    popped = true
                    WhaleActivity.interact()
                    haptics.perform(UiHaptic.Selection)
                }
            }
        val shown = frozen ?: message
        val density = androidx.compose.ui.platform.LocalDensity.current
        val thoughtShape =
            remember(bubbleOnRight, density) {
                whaleThoughtShape(bubbleOnRight, with(density) { 2.dp.toPx() })
            }
        AnimatedVisibility(
            visible = visible && if (popped) !finished else message.text.isNotBlank(),
            enter = fadeIn(tween(160)) + scaleIn(initialScale = .88f),
            exit = if (popped) ExitTransition.None else fadeOut(tween(180)),
            modifier = modifier.whaleBubbleDrawingRoom(),
        ) {
            Box(Modifier.padding(WhaleBubbleDrawingOutset)) {
                Box(
                    Modifier.testTag("pet-bubble")
                        .onSizeChanged { bounds = it }
                        .semantics(mergeDescendants = true) {
                            stateDescription = if (popped) "气泡已戳破" else "点击戳破气泡"
                            if (!popped && visible && message.text.isNotBlank()) {
                                role = Role.Button
                                onClick(label = "戳破气泡") {
                                    pop(Offset(bounds.width * .5f, bounds.height * .4f))
                                    true
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { pop(it) })
                        },
                ) {
                    Column(
                        Modifier.graphicsLayer {
                            val frame = whaleBubbleBurstFrame(progress.value)
                            transformOrigin = TransformOrigin(origin.x, origin.y)
                            scaleX = frame.scaleX
                            scaleY = frame.scaleY
                            alpha = frame.bodyAlpha
                        },
                        horizontalAlignment = if (bubbleOnRight) Alignment.Start else Alignment.End,
                    ) {
                        Surface(
                            color = Color(0xFFFEFFFF),
                            shape = thoughtShape,
                            border = BorderStroke(1.7.dp, Color(0xFF293858)),
                            shadowElevation = 0.dp,
                            modifier = Modifier.width(174.dp),
                        ) {
                            Column(
                                Modifier.padding(horizontal = 25.dp, vertical = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (shown.sticker != 0)
                                    Image(
                                        painterResource(shown.sticker),
                                        null,
                                        Modifier.size(68.dp).clip(ContinuousShape(12.dp)),
                                    )
                                if (shown.customSticker.isNotBlank())
                                    CustomBubbleSticker(shown.customSticker)
                                Text(
                                    shown.text,
                                    color = WhaleBubbleBlue,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                    maxLines =
                                        if (shown.sticker != 0 || shown.customSticker.isNotBlank())
                                            4
                                        else 6,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Canvas(Modifier.padding(horizontal = 9.dp).size(32.dp, 20.dp)) {
                            fun x(value: Float) =
                                (if (bubbleOnRight) 32f - value else value).dp.toPx()
                            drawCircle(
                                Color(0xFF293858),
                                5.dp.toPx(),
                                center = androidx.compose.ui.geometry.Offset(x(8f), 5.dp.toPx()),
                            )
                            drawCircle(
                                Color.White,
                                3.dp.toPx(),
                                center = androidx.compose.ui.geometry.Offset(x(8f), 5.dp.toPx()),
                            )
                            drawCircle(
                                Color(0xFF293858),
                                2.5.dp.toPx(),
                                center = androidx.compose.ui.geometry.Offset(x(20f), 15.dp.toPx()),
                            )
                            drawCircle(
                                Color.White,
                                1.2.dp.toPx(),
                                center = androidx.compose.ui.geometry.Offset(x(20f), 15.dp.toPx()),
                            )
                        }
                    }
                    WhaleBubbleBurst(
                        progress = { progress.value },
                        origin = { origin },
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
    }

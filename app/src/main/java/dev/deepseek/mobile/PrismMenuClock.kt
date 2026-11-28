package dev.deepseek.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import kotlin.math.PI
import kotlin.math.min
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first

internal suspend fun runPrismClock(frame: (seconds: Float) -> Boolean) {
    val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
    if (scale <= 0f) return
    val start = withFrameNanos { it }
    if (frame(0f)) return
    while (true) {
        if (withFrameNanos { frame((it - start) / (1_000_000_000.0 * scale).toFloat()) }) return
    }
}

internal class PrismPopupClock(val rowMorph: Boolean = false) {
    var opening by mutableFloatStateOf(0f)
        private set

    var returning by mutableStateOf<Float?>(null)
        private set

    var unfold by mutableFloatStateOf(0f)
        private set

    private var rowVelocity = 0f
    // Only the short braking interval survives a reversal. Each new flight then uses the
    // original FlClash trajectory and can form its own droplet, even after rapid repeated taps.
    private val sampleStep = .004f
    private val handoffSamples = 20
    private var outgoing = emptyList<PrismPopupFrame>()
    private var closeFrom: PrismPopupFrame? = null
    private var openPhase = 0f
    private var anchorBounds = Rect.Zero
    private var cardBounds = Rect.Zero
    private var bareSource = false
    val motion = derivedStateOf { if (rowMorph) unfold else returning ?: opening }

    var retained by mutableStateOf(false)
        private set

    var ready by mutableStateOf(false)
    var sourceAtRest by mutableStateOf(false)
        private set

    fun hide() {
        retained = false
        ready = false
        sourceAtRest = false
        opening = 0f
        returning = null
        unfold = 0f
        rowVelocity = 0f
        outgoing = emptyList()
        closeFrom = null
        openPhase = 0f
    }

    suspend fun move(open: Boolean, onSourceReturn: suspend () -> Unit = {}) {
        sourceAtRest = false
        if (open) {
            retained = true
            snapshotFlow { ready }.first { it }
        } else if (!retained) return

        if (rowMorph && ready) {
            val target = if (open) 1f else 0f
            val response = if (open) .42 else .34
            val spring =
                PrismSpring(
                    (4 * PI * PI / (response * response)).toFloat(),
                    if (open) .85f else 1f,
                    unfold,
                    target,
                    rowVelocity,
                )
            if (unfold != target || rowVelocity != 0f)
                runPrismClock { t ->
                    unfold = spring.value(t)
                    rowVelocity = spring.velocity(t)
                    spring.settled(t)
                }
            unfold = target
            rowVelocity = 0f
        } else if (!rowMorph && ready) {
            val reversing = if (open) returning != null else opening < PrismPopupMotion.OPEN_SECONDS
            val startPhase = if (open && !reversing) opening else 0f
            // Sample before replacing the old leg, including any unfinished handoff.
            val coast =
                if (reversing && !cardBounds.isEmpty && !anchorBounds.isEmpty)
                    List(handoffSamples + 1) { index -> frameAhead(index * sampleStep) }
                else emptyList()
            outgoing = coast
            if (open) {
                closeFrom = null
                openPhase =
                    coast.firstOrNull()?.let {
                        PrismPopupMotion.openingTimeForWidth(
                            it.platter.width,
                            anchorBounds,
                            cardBounds,
                        )
                    } ?: startPhase
                returning = null
                opening = openPhase
                runPrismClock { t ->
                    opening = min(PrismPopupMotion.OPEN_SECONDS, openPhase + t)
                    opening >= PrismPopupMotion.OPEN_SECONDS
                }
                opening = PrismPopupMotion.OPEN_SECONDS
            } else {
                closeFrom = coast.firstOrNull()
                returning = 0f
                runPrismClock { t ->
                    returning = min(PrismPopupMotion.RETURN_SECONDS, t)
                    t >= PrismPopupMotion.RETURN_SECONDS
                }
                // Zero animation scale skips clock ticks; handoff still needs the landing pose.
                returning = PrismPopupMotion.RETURN_SECONDS
            }
            outgoing = emptyList()
            closeFrom = null
        }
        if (!open) {
            // The original control must paint before its separate Android Popup is removed.
            // FlClash reveals its source at dismissal inside a single Flutter scene.
            if (ready) {
                sourceAtRest = true
                onSourceReturn()
            }
            hide()
        }
    }

    fun buttonFrame(anchor: Rect, card: Rect, bare: Boolean): PrismPopupFrame {
        anchorBounds = anchor
        cardBounds = card
        bareSource = bare
        return frameAhead(0f)
    }

    private fun frameAhead(delta: Float): PrismPopupFrame {
        val closing = returning
        val elapsed = (closing ?: (opening - openPhase)) + delta
        val target =
            if (closing == null)
                PrismPopupMotion.opening(opening + delta, anchorBounds, cardBounds, bareSource)
            else {
                val start =
                    closeFrom
                        ?: PrismPopupMotion.opening(opening, anchorBounds, cardBounds, bareSource)
                PrismPopupMotion.closing(
                    min(PrismPopupMotion.RETURN_SECONDS, closing + delta),
                    anchorBounds,
                    start,
                    bareSource,
                )
            }
        val sample = elapsed / sampleStep
        if (outgoing.isEmpty() || sample >= handoffSamples) return target
        val index = sample.toInt().coerceIn(0, handoffSamples - 1)
        val coast =
            PrismPopupMotion.blendFrames(
                outgoing[index],
                outgoing[index + 1],
                anchorBounds,
                sample - index,
            )
        val t = (sample / handoffSamples).coerceIn(0f, 1f)
        return PrismPopupMotion.blendFrames(coast, target, anchorBounds, t * t * (3f - 2f * t))
    }
}

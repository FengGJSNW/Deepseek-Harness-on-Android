package dev.deepseek.mobile

import android.animation.ValueAnimator
import androidx.compose.runtime.*
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext

internal data class WhaleStepSurface(val left: Float, val right: Float, val rise: Float)

/** Ballistic height in dp. All composer obstacles share takeoff, flight and landing. */
internal class WhaleStepMotion {
    var height by mutableFloatStateOf(0f)
        private set

    var compression by mutableFloatStateOf(0f)
        private set

    var airborne by mutableStateOf(false)
        private set

    private var launchAt = 0.0
    private var launchHeight = 0f
    private var velocity = 0f
    private var preloadAt: Double? = null
    private var landedAt = Double.NEGATIVE_INFINITY
    private val gravity = 1700f

    val needsFrames: Boolean
        get() = airborne || preloadAt != null || abs(compression) > .002f

    fun settle(foot: Float, surfaces: List<WhaleStepSurface>) {
        reset()
        height = surfaces.filter { foot in it.left..it.right }.maxOfOrNull { it.rise } ?: 0f
    }

    fun reset() {
        airborne = false
        height = 0f
        compression = 0f
        preloadAt = null
        landedAt = Double.NEGATIVE_INFINITY
    }

    private fun launch(now: Double, speedY: Float) {
        airborne = true
        launchHeight = height
        velocity = speedY
        launchAt = now
        preloadAt = null
    }

    fun advance(now: Double, foot: Float, speed: Float, left: Float, right: Float, rise: Float) =
        advance(now, foot, speed, listOf(WhaleStepSurface(left, right, rise)))

    fun advance(now: Double, foot: Float, speed: Float, surfaces: List<WhaleStepSurface>) {
        val steps = surfaces.filter { it.right > it.left && it.rise > 0f }
        val underneath = steps.filter { foot in it.left..it.right }
        compression = (.8 * exp(-18.0 * (now - landedAt))).toFloat().coerceIn(0f, .8f)
        if (compression < .002f) compression = 0f
        if (airborne) {
            val previous = height
            val t = (now - launchAt).toFloat().coerceAtLeast(0f)
            val verticalSpeed = velocity - gravity * t
            height = (launchHeight + velocity * t - .5f * gravity * t * t).coerceAtLeast(0f)
            if (verticalSpeed <= 0f) {
                val landing =
                    underneath
                        .filter { previous >= it.rise && height <= it.rise }
                        .maxByOrNull { it.rise }
                if (landing != null || height <= 0f) {
                    height = landing?.rise ?: 0f
                    airborne = false
                    landedAt = now
                    compression = .8f
                }
            }
            if (airborne) compression = -.22f * (1f - abs(verticalSpeed / 650f).coerceIn(0f, 1f))
            return
        }
        // A removed platform drops under gravity instead of teleporting down to the composer.
        if (height > 0f && underneath.none { abs(it.rise - height) < 1f }) {
            if (underneath.none { it.rise > height }) {
                launch(now, 0f)
                return
            }
        }
        val target =
            steps
                .filter {
                    it.rise > height + 1f &&
                        (foot in it.left..it.right ||
                            foot < it.left && speed > 0f ||
                            foot > it.right && speed < 0f)
                }
                .minWithOrNull(
                    compareBy<WhaleStepSurface> { maxOf(it.left - foot, foot - it.right, 0f) }
                        .thenByDescending { it.rise },
                )
        if (target == null) {
            preloadAt = null
            return
        }
        val rise = target.rise - height
        val takeoff = sqrt(2f * gravity * (rise + 18f))
        val duration = (takeoff + sqrt(takeoff * takeoff - 2f * gravity * rise)) / gravity
        // Land just inside the edge; pass the edge while still above its top.
        val lead = abs(speed) * duration * .78f
        val gap = maxOf(target.left - foot, foot - target.right, 0f)
        val preloadDistance = abs(speed) * .085f
        if (gap > lead + preloadDistance) {
            preloadAt = null
            return
        }
        val started = preloadAt ?: now.also { preloadAt = it }
        val ready = ((now - started) / .085).toFloat().coerceIn(0f, 1f)
        compression = maxOf(compression, .86f * ready)
        if (ready >= 1f && gap <= lead) launch(now, takeoff)
    }
}

@Composable
internal fun rememberWhaleStep(
    surfaces: List<Rect>,
    track: Rect,
    homeX: Float,
    travelX: Float,
    bodySize: Float,
    motion: WhaleMotion,
): WhaleStepMotion {
    val density = LocalDensity.current.density
    val flight = remember(motion) { WhaleStepMotion() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ambient = LocalAmbientMotionAllowed.current
    val steps =
        remember(surfaces, track, density) {
            surfaces
                .filterNot { it.isEmpty }
                .map { step ->
                    WhaleStepSurface(
                        step.left / density,
                        step.right / density,
                        ((track.bottom - step.top) / density - UiTuning.PetLipOverlap.value)
                            .coerceAtLeast(0f),
                    )
                }
        }
    LaunchedEffect(flight, steps, track, homeX, travelX, bodySize, lifecycle, ambient) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Wake on geometry or horizontal movement, then only tick until the flight settles.
            // A stationary support must not keep the UI's frame clock alive indefinitely.
            snapshotFlow { Triple(motion.shownX, motion.x.isRunning, motion.dragging) }
                .collect {
                    do {
                        val animate =
                            ambient &&
                                ValueAnimator.areAnimatorsEnabled() &&
                                (currentCoroutineContext()[MotionDurationScale]?.scaleFactor
                                    ?: 1f) > 0f
                        fun foot() =
                            (track.left +
                                homeX +
                                motion.shownX.coerceIn(-travelX, 0f) +
                                bodySize / 2f) / density
                        if (motion.dragging || track.isEmpty) {
                            flight.reset()
                            break
                        }
                        if (!animate) {
                            flight.settle(foot(), steps)
                            break
                        }
                        withFrameNanos { now ->
                            flight.advance(
                                now / 1_000_000_000.0,
                                foot(),
                                motion.x.velocity / density,
                                steps,
                            )
                        }
                    } while (flight.needsFrames || motion.x.isRunning)
                }
        }
    }
    return flight
}

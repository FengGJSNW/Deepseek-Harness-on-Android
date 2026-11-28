package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class EffortParticleTransitionTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val speed = mutableStateOf(ApiSpeed.STANDARD)
    private val maximum = mutableStateOf(false)
    private val animate = mutableStateOf(true)
    private lateinit var state: EffortParticleTransition

    private fun setup(max: Boolean = false) {
        maximum.value = max
        ui.mainClock.autoAdvance = false
        ui.setContent {
            state = rememberEffortParticleTransition(speed.value, maximum.value, animate.value)
        }
        ui.mainClock.advanceTimeBy(600)
    }

    @Test
    fun selectedTicksShrinkAndDepartBeforeDisappearing() {
        setup()
        ui.runOnIdle { speed.value = ApiSpeed.FAST }
        ui.mainClock.advanceTimeBy(450)
        ui.runOnIdle {
            assertTrue(state.tickScale.value in .75f..1f)
            assertTrue(state.tickShift.value < 0f)
            assertEquals(1f, state.tickAlpha.value, .001f)
        }
        ui.mainClock.advanceTimeBy(900)
        ui.runOnIdle {
            assertEquals(0f, state.tickAlpha.value, .001f)
            assertEquals(-127.5f, state.tickShift.value, .001f)
            speed.value = ApiSpeed.STANDARD
        }
        ui.mainClock.advanceTimeBy(420)
        ui.runOnIdle {
            assertEquals(0f, state.tickShift.value, .001f)
            assertEquals(1f, state.tickAlpha.value, .001f)
        }
    }

    @Test
    fun maximumLayerHasDelayedDepartureAndRapidReversalSettles() {
        setup(max = true)
        ui.runOnIdle { speed.value = ApiSpeed.FAST }
        ui.mainClock.advanceTimeBy(500)
        ui.runOnIdle {
            assertEquals(1f, state.floatingAlpha.value, .001f)
            assertTrue(state.floatingShift.value < 0f)
            speed.value = ApiSpeed.ULTRAFAST
        }
        ui.mainClock.advanceTimeBy(1200)
        ui.runOnIdle {
            assertEquals(0f, state.floatingAlpha.value, .001f)
            speed.value = ApiSpeed.STANDARD
        }
        ui.mainClock.advanceTimeBy(120)
        ui.runOnIdle { speed.value = ApiSpeed.FAST }
        ui.mainClock.advanceTimeBy(90)
        ui.runOnIdle { speed.value = ApiSpeed.STANDARD }
        ui.mainClock.advanceTimeBy(1800)
        ui.runOnIdle {
            assertEquals(0f, state.streamAlpha.value, .001f)
            assertEquals(1f, state.floatingAlpha.value, .001f)
            assertEquals(0f, state.floatingShift.value, .001f)
        }
    }

    @Test
    fun reducedMotionSnapsLayersAndTicksToTheirStaticStates() {
        setup(max = true)
        ui.runOnIdle {
            animate.value = false
            speed.value = ApiSpeed.ULTRAFAST
        }
        ui.mainClock.advanceTimeBy(50)
        ui.runOnIdle {
            assertEquals(1f, state.streamAlpha.value, 0f)
            assertEquals(0f, state.floatingAlpha.value, 0f)
            assertEquals(0f, state.tickAlpha.value, 0f)
            speed.value = ApiSpeed.STANDARD
        }
        ui.mainClock.advanceTimeBy(50)
        ui.runOnIdle {
            assertEquals(0f, state.streamAlpha.value, 0f)
            assertEquals(1f, state.floatingAlpha.value, 0f)
            assertEquals(1f, state.tickAlpha.value, 0f)
        }
    }
}

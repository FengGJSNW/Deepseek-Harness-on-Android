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
class WorkStatusMotionTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun actualOutcomesAndApprovalWaitNeverUseAnActiveLoop() {
        for (state in
            listOf(
                "done",
                "failed",
                "denied",
                "cancelled",
                "interrupted",
                "waiting",
                "queued",
                "stopping",
                "paused",
                "unknown",
            )) {
            assertNotEquals(state, WorkStatusPhase.ACTIVE, workStatusPhase(state))
        }
        assertEquals("interrupted", workActivityStatus("running", "cancelled"))
        assertEquals("interrupted", workActivityStatus("waiting", "done"))
        assertEquals("failed", workActivityStatus("failed", "done"))
        assertEquals("done", workActivityStatus("done", "cancelled"))
    }

    @Test
    fun emojiAndCombiningMarksRevealAsWholeGraphemes() {
        val text = "Ae\u0301👩‍💻🇨🇳中"
        assertEquals(
            listOf("A", "e\u0301", "👩‍💻", "🇨🇳", "中"),
            workStatusGraphemes(text).map { text.substring(it) },
        )
    }

    @Test
    fun hiddenPagesAndCompletedTasksStopTheClockAndRestoreStaticDrawing() {
        val ambient = mutableStateOf(true)
        val active = mutableStateOf(true)
        lateinit var seconds: State<Float>
        ui.mainClock.autoAdvance = false
        ui.setContent {
            CompositionLocalProvider(LocalAmbientMotionAllowed provides ambient.value) {
                seconds = rememberWorkStatusClock("task", active.value)
            }
        }
        fun advanceClockAfterStateChange(milliseconds: Long) {
            // Commit the new effect and drain the paused Android main looper before timing it.
            // Advancing Compose's frame clock alone does not launch queued Android work.
            ui.mainClock.advanceTimeByFrame()
            ui.waitForIdle()
            ui.mainClock.advanceTimeBy(milliseconds)
        }
        advanceClockAfterStateChange(240)
        ui.runOnIdle {
            assertTrue(
                "The initial active clock must advance; elapsed=${seconds.value}",
                seconds.value >= .2f,
            )
            ambient.value = false
        }
        advanceClockAfterStateChange(48)
        ui.runOnIdle { assertTrue(seconds.value.isNaN()) }
        ui.mainClock.advanceTimeBy(1000)
        ui.runOnIdle {
            assertTrue(seconds.value.isNaN())
            ambient.value = true
        }
        advanceClockAfterStateChange(240)
        var resumedAt = 0f
        ui.runOnIdle {
            assertTrue(
                "The visible active clock must resume; elapsed=${seconds.value}",
                seconds.value >= .2f,
            )
            resumedAt = seconds.value
        }
        repeat(3) {
            ui.runOnIdle { ambient.value = false }
            ui.mainClock.advanceTimeByFrame()
            ui.runOnIdle {
                assertTrue(
                    "Even a brief hidden interval must stop the clock",
                    seconds.value.isNaN(),
                )
                ambient.value = true
            }
            ui.mainClock.advanceTimeByFrame()
            ui.waitForIdle()
        }
        ui.mainClock.advanceTimeBy(240)
        ui.runOnIdle {
            assertTrue(
                "Replaced loops must not blank or stall their successor; elapsed=${seconds.value}",
                seconds.value > resumedAt,
            )
            active.value = false
        }
        advanceClockAfterStateChange(48)
        ui.runOnIdle { assertTrue(seconds.value.isNaN()) }
    }

    @Test
    fun completionAnimationReachesItsEndAndDoesNotRepeat() {
        lateinit var seconds: State<Float>
        ui.mainClock.autoAdvance = false
        ui.setContent {
            seconds = rememberWorkStatusClock("actual-completion", true, .82f * WORK_STATUS_PACE)
        }
        ui.mainClock.advanceTimeBy(1000)
        var stoppedAt = 0f
        ui.runOnIdle {
            stoppedAt = seconds.value
            assertTrue(stoppedAt >= .82f * WORK_STATUS_PACE)
        }
        ui.mainClock.advanceTimeBy(1500)
        ui.runOnIdle { assertEquals(stoppedAt, seconds.value, 0f) }
    }
}

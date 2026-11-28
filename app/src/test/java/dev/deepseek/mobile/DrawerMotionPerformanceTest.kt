package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class DrawerMotionPerformanceTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun coveringThePagePausesTheReaderWithoutRecomposingOrMeasuringNonReaders() {
        val ambient = mutableStateOf(true)
        val body = BodyCounts()
        val reader = MotionReader()
        ui.mainClock.autoAdvance = false
        ui.setContent {
            CompositionLocalProvider(LocalAmbientMotionAllowed provides ambient.value) {
                Box(Modifier.fillMaxSize()) {
                    NonReadingBody(body)
                    BreathingReader(reader)
                }
            }
        }
        commitFrame()
        commitFrame()
        ui.mainClock.advanceTimeBy(600)
        val baseline = ui.runOnIdle {
            assertTrue(reader.allowed)
            assertTrue(reader.breath!!.value > 0f)
            assertTrue(body.compositions > 0 && body.measures > 0)
            body.snapshot()
        }
        repeat(2) {
            ui.runOnIdle { ambient.value = false }
            commitFrame()
            val paused = ui.runOnIdle {
                assertFalse(reader.allowed)
                assertEquals(baseline, body.snapshot())
                reader.breath!!.value
            }
            ui.mainClock.advanceTimeBy(400)
            ui.runOnIdle {
                assertEquals(paused, reader.breath!!.value, 0f)
                assertEquals(baseline, body.snapshot())
            }

            ui.runOnIdle { ambient.value = true }
            commitFrame()
            commitFrame()
            ui.mainClock.advanceTimeBy(400)
            ui.runOnIdle {
                assertTrue(reader.allowed)
                assertTrue(reader.breath!!.value > paused)
                assertEquals(baseline, body.snapshot())
                assertEquals(1, body.creations)
            }
        }
    }

    @Test
    fun retainedModesKeepHiddenMotionDisabledAndDoNotRebuildNonReadingBodies() {
        val ambient = mutableStateOf(true)
        val transition = AppModeTransition("work").apply { visited.add("chat") }
        val bodies = mapOf("work" to BodyCounts(), "chat" to BodyCounts())
        val allowed = mutableMapOf<String, Boolean>()
        ui.setContent {
            CompositionLocalProvider(LocalAmbientMotionAllowed provides ambient.value) {
                RetainedModeContent(transition, Modifier.fillMaxSize()) { mode, _ ->
                    Box(Modifier.fillMaxSize()) {
                        NonReadingBody(bodies.getValue(mode))
                        AmbientGate(mode, allowed)
                    }
                }
            }
        }
        val initial = ui.runOnIdle {
            assertEquals(mapOf("work" to true, "chat" to false), allowed)
            bodies.mapValues { (_, counts) ->
                assertTrue(counts.compositions > 0 && counts.measures > 0)
                counts.snapshot()
            }
        }
        for (value in listOf(false, true, false, true)) {
            ui.runOnIdle { ambient.value = value }
            ui.runOnIdle {
                assertEquals(mapOf("work" to value, "chat" to false), allowed)
                assertEquals(initial, bodies.mapValues { it.value.snapshot() })
            }
        }

        ui.runOnIdle { transition.displayed = "chat" }
        val afterSwitch = ui.runOnIdle {
            assertEquals(mapOf("work" to false, "chat" to true), allowed)
            bodies.mapValues { it.value.snapshot() }
        }
        for (value in listOf(false, true)) {
            ui.runOnIdle { ambient.value = value }
            ui.runOnIdle {
                assertEquals(mapOf("work" to false, "chat" to value), allowed)
                assertEquals(afterSwitch, bodies.mapValues { it.value.snapshot() })
                assertTrue(bodies.values.all { it.creations == 1 })
            }
        }
        ui.runOnIdle { ambient.value = false }
        ui.runOnIdle { transition.displayed = "work" }
        ui.runOnIdle {
            assertEquals(mapOf("work" to false, "chat" to false), allowed)
            assertTrue(bodies.values.all { it.creations == 1 })
        }
        ui.runOnIdle { ambient.value = true }
        ui.runOnIdle { assertEquals(mapOf("work" to true, "chat" to false), allowed) }
    }

    private fun commitFrame() {
        // Allow repeatOnLifecycle to install its frame wait on the paused Android looper.
        ui.mainClock.advanceTimeByFrame()
        ui.waitForIdle()
    }
}

private class BodyCounts {
    var creations = 0
    var compositions = 0
    var measures = 0

    fun snapshot() = compositions to measures
}

private class MotionReader {
    var allowed = false
    var breath: State<Float>? = null
}

@Composable
private fun BreathingReader(reader: MotionReader) {
    val allowed = LocalAmbientMotionAllowed.current
    val breath = rememberWhaleBreath("ohjing")
    SideEffect {
        reader.allowed = allowed
        reader.breath = breath
    }
    Box(Modifier.size(1.dp))
}

@Composable
private fun AmbientGate(mode: String, observed: MutableMap<String, Boolean>) {
    val allowed = LocalAmbientMotionAllowed.current
    SideEffect { observed[mode] = allowed }
    Box(Modifier.size(1.dp))
}

/** A real layout/text subtree that does not consume the decorative motion policy. */
@Composable
private fun NonReadingBody(counts: BodyCounts) {
    remember { counts.creations++ }
    SideEffect { counts.compositions++ }
    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            Column(Modifier.fillMaxSize()) {
                repeat(24) { index ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        BasicText("Conversation $index", Modifier.weight(1f))
                        BasicText("Cached reply")
                    }
                }
            }
        },
    ) { children, constraints ->
        counts.measures++
        val body = children.single().measure(constraints)
        layout(body.width, body.height) { body.placeRelative(0, 0) }
    }
}

package dev.deepseek.mobile

import android.app.Application
import android.graphics.drawable.AnimatedImageDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class AmbientMotionLifecycleTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun retainedPagesKeepParentMotionRestrictionsAndOnlyEnableTheActiveMode() {
        val inherited = mutableStateOf(true)
        val state = AppModeTransition("work").apply { visited.add("chat") }
        val allowed = mutableMapOf<String, Boolean>()
        val creations = mutableMapOf<String, Int>()
        ui.setContent {
            CompositionLocalProvider(LocalAmbientMotionAllowed provides inherited.value) {
                RetainedModeContent(state) { mode, _ ->
                    DisposableEffect(Unit) {
                        creations[mode] = (creations[mode] ?: 0) + 1
                        onDispose {}
                    }
                    val ambient = LocalAmbientMotionAllowed.current
                    SideEffect { allowed[mode] = ambient }
                    Box(Modifier.size(1.dp))
                }
            }
        }
        ui.runOnIdle { assertEquals(mapOf("work" to true, "chat" to false), allowed) }
        ui.runOnIdle { state.displayed = "chat" }
        ui.runOnIdle { assertEquals(mapOf("work" to false, "chat" to true), allowed) }
        ui.runOnIdle { inherited.value = false }
        ui.runOnIdle { assertTrue(allowed.values.none { it }) }
        ui.runOnIdle { state.displayed = "work" }
        ui.runOnIdle { assertTrue(allowed.values.none { it }) }
        ui.runOnIdle { inherited.value = true }
        ui.runOnIdle {
            assertEquals(mapOf("work" to true, "chat" to false), allowed)
            assertEquals(mapOf("work" to 1, "chat" to 1), creations)
        }
    }

    @Test
    fun onlyVisibleAnimatedAvatarsObserveTheLifecycle() {
        val previous = AgentIdentity.mode
        val ambient = mutableStateOf(true)
        val phase = mutableStateOf(AvatarPhase.WORKING)
        val owner = TestLifecycleOwner()
        var baseline = 0
        ui.runOnIdle {
            owner.registry.currentState = Lifecycle.State.RESUMED
            baseline = owner.registry.observerCount
            AgentIdentity.select(ui.activity, AvatarMode.DEFAULT)
        }
        try {
            ui.setContent {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides owner,
                    LocalAmbientMotionAllowed provides ambient.value,
                ) {
                    AgentAvatar(40.dp, phase.value)
                }
            }
            ui.runOnIdle { assertEquals(baseline, owner.registry.observerCount) }
            ui.runOnIdle {
                phase.value = AvatarPhase.IDLE
                AgentIdentity.select(ui.activity, AvatarMode.DOTS)
            }
            ui.runOnIdle { assertEquals(baseline, owner.registry.observerCount) }
            ui.runOnIdle { phase.value = AvatarPhase.WAITING }
            ui.runOnIdle { assertEquals(baseline, owner.registry.observerCount) }
            ui.runOnIdle { phase.value = AvatarPhase.WORKING }
            ui.runOnIdle { assertEquals(baseline + 1, owner.registry.observerCount) }
            ui.runOnIdle { ambient.value = false }
            ui.runOnIdle { assertEquals(baseline, owner.registry.observerCount) }
            ui.runOnIdle { ambient.value = true }
            ui.runOnIdle { assertEquals(baseline + 1, owner.registry.observerCount) }
            ui.runOnIdle { phase.value = AvatarPhase.IDLE }
            ui.runOnIdle { assertEquals(baseline, owner.registry.observerCount) }
            ui.runOnIdle { phase.value = AvatarPhase.THINKING }
            ui.runOnIdle { assertEquals(baseline + 1, owner.registry.observerCount) }
            ui.runOnIdle { AgentIdentity.select(ui.activity, AvatarMode.DEFAULT) }
            ui.runOnIdle { assertEquals(baseline, owner.registry.observerCount) }
        } finally {
            ui.runOnIdle { AgentIdentity.select(ui.activity, previous) }
        }
    }

    @Test
    fun workingAvatarStopsWhenCoveredOrPausedAndRestartsWithoutChangingItsPhase() {
        val previous = AgentIdentity.mode
        val ambient = mutableStateOf(true)
        val owner = TestLifecycleOwner()
        ui.runOnIdle {
            owner.registry.currentState = Lifecycle.State.RESUMED
            AgentIdentity.select(ui.activity, AvatarMode.WHALE)
        }
        try {
            ui.setContent {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides owner,
                    LocalAmbientMotionAllowed provides ambient.value,
                ) {
                    AgentAvatar(40.dp, AvatarPhase.WORKING)
                }
            }
            lateinit var animation: AnimatedImageDrawable
            ui.runOnIdle {
                animation = findAnimation(ui.activity.window.decorView)!!
                assertTrue(animation.isRunning)
            }
            ui.runOnIdle { ambient.value = false }
            ui.runOnIdle { assertFalse(animation.isRunning) }
            ui.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
            ui.runOnIdle { ambient.value = true }
            ui.runOnIdle { assertFalse(animation.isRunning) }
            ui.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
            ui.runOnIdle { assertTrue(animation.isRunning) }
            ui.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
            ui.runOnIdle { assertFalse(animation.isRunning) }
            ui.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
            ui.runOnIdle { assertTrue(animation.isRunning) }
            ui.onNodeWithContentDescription("${AgentIdentity.name} · ${AvatarPhase.WORKING.label}")
                .assertExists()
            ui.runOnIdle { owner.registry.currentState = Lifecycle.State.DESTROYED }
            ui.runOnIdle { assertFalse(animation.isRunning) }
        } finally {
            ui.runOnIdle { AgentIdentity.select(ui.activity, previous) }
        }
    }

    @Test
    fun changingWhaleStyleCancelsBreathingAndResetsItsValue() {
        val style = mutableStateOf("ohjing")
        lateinit var breath: State<Float>
        ui.mainClock.autoAdvance = false
        ui.setContent {
            val current = rememberWhaleBreath(style.value)
            SideEffect { breath = current }
        }
        fun advanceBreathing() {
            // Commit the new LaunchedEffect, then let repeatOnLifecycle reach its frame wait.
            // Advancing only the Compose clock does not drain the paused Android main looper.
            ui.mainClock.advanceTimeByFrame()
            ui.waitForIdle()
            ui.mainClock.advanceTimeBy(600)
        }
        advanceBreathing()
        ui.runOnIdle { assertTrue(breath.value > 0f) }
        ui.runOnIdle { style.value = "animated" }
        ui.mainClock.advanceTimeByFrame()
        ui.runOnIdle { assertEquals(0f, breath.value, 0f) }
        ui.mainClock.advanceTimeBy(3000)
        ui.runOnIdle { assertEquals(0f, breath.value, 0f) }
        ui.runOnIdle { style.value = "ohjing" }
        advanceBreathing()
        ui.runOnIdle { assertTrue(breath.value > 0f) }
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle
            get() = registry
    }

    private fun findAnimation(view: View): AnimatedImageDrawable? {
        (view as? ImageView)?.drawable?.let { if (it is AnimatedImageDrawable) return it }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findAnimation(view.getChildAt(index))?.let {
                    return it
                }
            }
        }
        return null
    }
}

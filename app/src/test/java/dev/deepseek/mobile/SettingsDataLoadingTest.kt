package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
class SettingsDataLoadingTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun changingOwnerClearsTheOldResultAndDiscardsLateReads() {
        val owner = mutableStateOf("global")
        val observed = CopyOnWriteArrayList<Pair<String, String?>>()
        val releaseProject = CountDownLatch(1)
        val projectStarted = AtomicBoolean(false)
        val projectFinished = AtomicBoolean(false)
        ui.setContent {
            val selected = owner.value
            val result by
                rememberSettingsData(selected) {
                    if (selected == "project") {
                        projectStarted.set(true)
                        try {
                            check(releaseProject.await(10, TimeUnit.SECONDS))
                        } finally {
                            projectFinished.set(true)
                        }
                    }
                    selected
                }
            SideEffect { observed += selected to result?.getOrNull() }
            BasicText(result?.getOrNull() ?: "Loading")
        }
        try {
            ui.waitUntil(5_000) { observed.lastOrNull() == ("global" to "global") }
            ui.runOnIdle { Snapshot.withMutableSnapshot { owner.value = "project" } }
            ui.waitUntil(5_000) { projectStarted.get() && observed.any { it.first == "project" } }
            assertNull(observed.first { it.first == "project" }.second)

            ui.runOnIdle { Snapshot.withMutableSnapshot { owner.value = "other" } }
            ui.waitUntil(5_000) { observed.lastOrNull() == ("other" to "other") }
            releaseProject.countDown()
            ui.waitUntil(5_000) { projectFinished.get() }
            ui.waitForIdle()
            assertEquals("other" to "other", observed.last())
            assertFalse(observed.any { it.first == "project" && it.second != null })
        } finally {
            releaseProject.countDown()
        }
    }
}

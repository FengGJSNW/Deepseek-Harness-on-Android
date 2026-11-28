package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiPolishControlsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun settingsSelectorIncludesGeneralAndKeepsIndependentSelection() {
        var selected by mutableStateOf("general")
        ui.setContent { MaterialTheme { SettingsModeSelector(selected) { selected = it } } }
        ui.onNodeWithTag("settings-mode-general").assertIsSelected()
        for (mode in listOf("work", "chat", "general")) {
            ui.onNodeWithTag("settings-mode-$mode").performClick().assertIsSelected()
            ui.runOnIdle { assertEquals(mode, selected) }
        }
    }

    @Test
    fun overflowingSegmentTrackScrollsWithoutSelectingTouchedTabs() {
        var selected by mutableStateOf("a")
        lateinit var scroll: androidx.compose.foundation.ScrollState
        ui.setContent {
            MaterialTheme {
                scroll = rememberScrollState()
                Box(Modifier.width(200.dp).horizontalScroll(scroll).testTag("overflow")) {
                    PrismSlidingSegments(
                        listOf("a" to "文档", "b" to "演示", "c" to "图像"),
                        selected,
                        { selected = it },
                        Modifier.width(480.dp),
                        dragSelection = false,
                    )
                }
            }
        }
        ui.onNodeWithTag("overflow").performTouchInput { swipeLeft() }
        ui.runOnIdle {
            assertTrue(scroll.value > 0)
            assertEquals("a", selected)
        }
    }
}

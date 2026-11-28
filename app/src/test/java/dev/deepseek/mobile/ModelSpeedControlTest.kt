package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ModelSpeedControlTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val speed = mutableStateOf(ApiSpeed.STANDARD)
    private var clicks = 0

    private fun setup(supported: List<ApiSpeed> = ApiSpeed.entries) {
        ui.mainClock.autoAdvance = false
        ui.setContent {
            MaterialTheme {
                Box(Modifier.padding(top = 80.dp)) {
                    ModelSpeedButton(speed.value, supported, Color.Blue, null) {
                        clicks++
                        nextApiSpeed(speed.value, supported).also { speed.value = it }
                    }
                }
            }
        }
        ui.mainClock.advanceTimeBy(32)
    }

    @Test
    fun directClicksCycleWithoutOpeningAnotherList() {
        setup()
        for (next in listOf(ApiSpeed.FAST, ApiSpeed.ULTRAFAST, ApiSpeed.STANDARD, ApiSpeed.FAST)) {
            ui.onNodeWithTag("model-speed").performClick()
            ui.mainClock.advanceTimeBy(32)
            ui.runOnIdle { assertEquals(next, speed.value) }
            ui.onNodeWithText(apiSpeedHint(next)).assertExists()
            ui.onNodeWithTag("model-list").assertDoesNotExist()
        }
        assertEquals(4, clicks)
    }

    @Test
    fun unsupportedModelExplainsStandardAndTwoTierModelsSkipUltraFast() {
        setup(listOf(ApiSpeed.STANDARD))
        ui.onNodeWithTag("model-speed").performClick()
        ui.mainClock.advanceTimeBy(32)
        ui.onNodeWithText("当前模型仅支持标准速度").assertExists()
        assertEquals(ApiSpeed.STANDARD, speed.value)
        val two = listOf(ApiSpeed.STANDARD, ApiSpeed.FAST)
        assertEquals(ApiSpeed.FAST, nextApiSpeed(ApiSpeed.STANDARD, two))
        assertEquals(ApiSpeed.STANDARD, nextApiSpeed(ApiSpeed.FAST, two))
    }

    @Test
    fun rapidChangesRefreshHintLifetimeAndThenDismissIt() {
        setup()
        ui.onNodeWithTag("model-speed").performClick()
        ui.mainClock.advanceTimeBy(900)
        ui.onNodeWithTag("model-speed").performClick()
        ui.mainClock.advanceTimeBy(800)
        ui.onNodeWithText(apiSpeedHint(ApiSpeed.ULTRAFAST)).assertExists()
        ui.mainClock.advanceTimeBy(900)
        ui.onNodeWithTag("model-speed-hint").assertDoesNotExist()
    }

    @Test
    fun hintStaysInWindowNearTopAndRightEdges() {
        val placement = ModelSpeedHintPosition(8, 16)
        val window = IntSize(360, 780)
        val popup = IntSize(180, 48)
        val anchor = IntRect(310, 0, 354, 44)
        val at = placement.calculatePosition(anchor, window, LayoutDirection.Ltr, popup)
        assertTrue(at.x >= 8 && at.x + popup.width <= window.width - 8)
        assertEquals(60, at.y)
        val lowerAnchor = IntRect(28, 500, 72, 544)
        val above = placement.calculatePosition(lowerAnchor, window, LayoutDirection.Ltr, popup)
        assertEquals(16, lowerAnchor.top - above.y - popup.height)
    }
}

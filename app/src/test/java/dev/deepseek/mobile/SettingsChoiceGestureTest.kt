package dev.deepseek.mobile

import android.app.Application
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Before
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
class SettingsChoiceGestureTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private lateinit var scroll: ScrollState

    @Before
    fun screen() {
        ui.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        ui.setContent {
            MaterialTheme {
                MenuOverlayHost {
                    scroll = rememberScrollState()
                    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                        Spacer(Modifier.height(280.dp))
                        SettingsChoice(AppIcons.Globe, "语言", "中文") { close ->
                            GlassMenuRow(AppIcons.Check, "English") { close() }
                        }
                        Spacer(Modifier.height(1500.dp))
                    }
                }
            }
        }
    }

    @Test
    fun menuWaitsForReleaseAndStillOpensOnTap() {
        val choice = ui.onNodeWithTag("choice-语言")
        choice.performTouchInput { down(center) }
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
        choice.performTouchInput { up() }
        ui.onNodeWithTag("toolbar-popover").assertIsDisplayed()
    }

    @Test
    fun swipeStartingOnTheValueScrollsThePageWithoutOpeningAMenu() {
        ui.onNodeWithTag("choice-语言").performTouchInput {
            swipe(center, center - Offset(0f, 180f), durationMillis = 350)
        }
        ui.runOnIdle { assertTrue(scroll.value > 50) }
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
    }

    @Test
    fun canceledPressDoesNotOpenAMenu() {
        ui.onNodeWithTag("choice-语言").performTouchInput {
            down(center)
            cancel()
        }
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
        ui.onNodeWithTag("choice-语言").performClick()
        ui.onNodeWithTag("toolbar-popover").assertIsDisplayed()
    }
}

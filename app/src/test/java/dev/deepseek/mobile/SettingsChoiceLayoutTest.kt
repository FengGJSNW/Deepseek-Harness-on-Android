package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h800dp-mdpi")
// Native font shaping is required for glyph widths, wrapping and ellipsis assertions.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsChoiceLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun longValuesStayOnOneLineBeforeAndAfterSwitchingWithLargeText() {
        var value by mutableStateOf("DeepSeek · 模型与连接")
        ui.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.6f)) {
                    MenuOverlayHost {
                        Column(Modifier.width(320.dp)) {
                            SettingsChoice(AppIcons.Globe, "搜索连接", value) {}
                        }
                    }
                }
            }
        }
        fun checkLabel() {
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(value, useUnmergedTree = true).performSemanticsAction(
                SemanticsActions.GetTextLayoutResult,
            ) {
                it(layouts)
            }
            assertEquals(1, layouts.single().lineCount)
            assertTrue(layouts.single().isLineEllipsized(0))
            ui.onNodeWithTag("choice-搜索连接").assertContentDescriptionEquals("搜索连接：$value")
        }
        checkLabel()
        ui.runOnIdle { value = "这是一个很长的自定义搜索连接名称" }
        checkLabel()
    }
}

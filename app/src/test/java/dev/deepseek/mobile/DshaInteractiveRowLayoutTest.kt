package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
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
class DshaInteractiveRowLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun inlineValueIsSingleLineButLargeTextKeepsTheFullDetailBelowTheTitle() {
        val detail = "这是一个需要完整保留给无障碍服务的较长选项值"
        var fontScale by mutableFloatStateOf(1.25f)
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    Column(Modifier.width(320.dp)) {
                        DshaInteractiveRow(
                            AppIcons.Globe,
                            "服务连接",
                            detail,
                            trailingDetail = true,
                        ) {}
                    }
                }
            }
        }
        fun valueLayout(): TextLayoutResult {
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(detail, useUnmergedTree = true).performSemanticsAction(
                SemanticsActions.GetTextLayoutResult,
            ) {
                it(layouts)
            }
            return layouts.single()
        }
        ui.onNodeWithText(detail).assertExists()
        val inline = valueLayout()
        assertEquals(1, inline.lineCount)
        assertTrue(inline.isLineEllipsized(0))
        val title =
            ui.onNodeWithText("服务连接", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val value =
            ui.onNodeWithText(detail, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(title.right <= value.left)

        ui.runOnIdle { fontScale = 1.6f }
        val stacked = valueLayout()
        assertTrue(stacked.lineCount > 1)
        assertFalse(stacked.isLineEllipsized(stacked.lineCount - 1))
        val largeTitle =
            ui.onNodeWithText("服务连接", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val largeValue =
            ui.onNodeWithText(detail, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(largeValue.top >= largeTitle.bottom)
    }
}

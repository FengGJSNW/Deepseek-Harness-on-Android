package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h900dp-mdpi")
// Native font shaping is required for glyph widths, wrapping and ellipsis assertions.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DshaActionLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun layout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(text, useUnmergedTree = true).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) {
            it(results)
        }
        return results.single()
    }

    @Test
    fun narrowLargeTextMovesWholeActionsWithoutChangingLabelsOrClicks() {
        var clicks = 0
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.8f)) {
                    Column(Modifier.width(240.dp)) {
                        DshaActionRow(Modifier.testTag("actions")) {
                            DshaButton({ clicks++ }, Modifier.testTag("save")) {
                                DshaButtonLabel("保存并检查权限")
                            }
                            DshaTonalButton({}, Modifier.testTag("cancel")) {
                                DshaButtonLabel("取消")
                            }
                        }
                    }
                }
            }
        }
        val save = ui.onNodeWithTag("save").fetchSemanticsNode().boundsInRoot
        val cancel = ui.onNodeWithTag("cancel").fetchSemanticsNode().boundsInRoot
        val row = ui.onNodeWithTag("actions").fetchSemanticsNode().boundsInRoot
        assertTrue(cancel.top >= save.bottom)
        assertTrue(save.left >= row.left && save.right <= row.right)
        for (text in listOf("保存并检查权限", "取消")) {
            val rendered = layout(text)
            assertEquals(1, rendered.lineCount)
            assertFalse(rendered.isLineEllipsized(0))
            assertEquals(13.sp, rendered.layoutInput.style.fontSize)
        }
        ui.onNodeWithTag("save").performTouchInput { click() }
        ui.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun availableWidthKeepsActionsInOneRtlRowAndPreservesDisabledState() {
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(Modifier.width(320.dp)) {
                        DshaActionRow {
                            DshaButton({}, Modifier.testTag("first")) { DshaButtonLabel("保存") }
                            DshaTonalButton({}, Modifier.testTag("second"), enabled = false) {
                                DshaButtonLabel("取消")
                            }
                        }
                    }
                }
            }
        }
        val first = ui.onNodeWithTag("first").fetchSemanticsNode().boundsInRoot
        val second = ui.onNodeWithTag("second").fetchSemanticsNode().boundsInRoot
        assertEquals(first.top, second.top, 1f)
        assertTrue(first.left >= second.right)
        ui.onNodeWithTag("first").assertIsEnabled().assertHasClickAction()
        ui.onNodeWithTag("second").assertIsNotEnabled()
    }

    @Test
    fun exceptionalLongLabelRemainsSingleLineWithItsFullAccessibleText() {
        val label = "保存并检查这个特别长的自定义连接名称对应的权限"
        ui.setContent {
            MaterialTheme {
                DshaButton({}, Modifier.width(140.dp)) { DshaButtonLabel(label) }
            }
        }
        ui.onNodeWithText(label).assertExists()
        val rendered = layout(label)
        assertEquals(1, rendered.lineCount)
        assertTrue(rendered.isLineEllipsized(0))
        assertEquals(13.sp, rendered.layoutInput.style.fontSize)
    }

    @Test
    fun narrowSegmentsScrollAsOneGroupAndKeepSelectionAndDisabledSemantics() {
        val labels = listOf("概览", "配置", "节点", "规则", "连接", "日志")
        var selected by mutableStateOf(labels.first())
        var enabled by mutableStateOf(true)
        var changes = 0
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.8f)) {
                    Column(Modifier.width(240.dp)) {
                        DshaSegments(
                            labels.map { it to it },
                            selected,
                            {
                                selected = it
                                changes++
                            },
                            enabled = enabled,
                            optionTag = { "segment-$it" },
                        )
                    }
                }
            }
        }
        for (label in labels) {
            val rendered = layout(label)
            assertEquals(1, rendered.lineCount)
            assertFalse(rendered.isLineEllipsized(0))
            assertEquals(12.sp, rendered.layoutInput.style.fontSize)
        }
        ui.onNodeWithTag("segment-日志").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithTag("segment-日志").assertIsSelected()
        ui.runOnIdle {
            assertEquals(1, changes)
            enabled = false
        }
        ui.onNodeWithTag("segment-配置").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithTag("segment-配置").performTouchInput { click() }
        ui.runOnIdle {
            assertEquals("日志", selected)
            assertEquals(1, changes)
        }
    }
}

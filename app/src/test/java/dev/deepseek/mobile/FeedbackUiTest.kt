package dev.deepseek.mobile

import android.app.Application
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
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
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class FeedbackUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun screen(content: @Composable () -> Unit) {
        ui.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        ui.setContent {
            MenuOverlayHost { MaterialTheme(typography = PrismTypography.material) { content() } }
        }
    }

    @Test
    fun mentionCloseHasAnIndependentTapTarget() {
        screen {
            var shown by remember { mutableStateOf(true) }
            if (shown) ComposerContextChip("@流萤") { shown = false }
        }
        ui.onNodeWithContentDescription("移除：@流萤").performTouchInput { click() }
        ui.onNodeWithText("@流萤").assertDoesNotExist()
    }

    @Test
    fun outsideTapClosesTrayWithoutConsumingTheMessageClick() {
        var clicked = 0
        val boundary = ChatInputBoundary()
        screen {
            Box(
                Modifier.fillMaxSize()
                    .onGloballyPositioned { boundary.root = it }
                    .dismissChatPanelOutside(boundary),
            ) {
                Text(
                    "消息",
                    Modifier.testTag("outside-message").clickable { clicked++ }.padding(24.dp),
                )
                Box(
                    Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                        .size(240.dp, 100.dp)
                        .onGloballyPositioned { boundary.composer = it.boundsInWindow() },
                )
            }
        }
        ui.runOnIdle { boundary.open = true }
        ui.onNodeWithTag("outside-message").performTouchInput { click() }
        ui.runOnIdle {
            assertEquals(1, clicked)
            assertEquals(1, boundary.dismissal)
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h850dp-xxhdpi")
    fun menuAndSourceStayInOneWindowAndOutsideTapOnlyDismisses() {
        var selections = 0
        screen {
            Column(Modifier.fillMaxSize().padding(top = 32.dp)) {
                SettingsChoice(AppIcons.Globe, "语言", "中文") { close ->
                    GlassMenuRow(AppIcons.Check, "English") {
                        selections++
                        close()
                    }
                }
            }
        }
        val windows = WindowInspector.getGlobalWindowViews().size
        val row = ui.onNodeWithText("语言").fetchSemanticsNode().boundsInRoot
        ui.onNodeWithText("语言").performTouchInput { click() }
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
        ui.onNodeWithTag("choice-语言").performClick()
        ui.onNodeWithTag("toolbar-popover").assertIsDisplayed()
        assertEquals(windows, WindowInspector.getGlobalWindowViews().size)
        ui.onNodeWithTag("menu-dismiss-layer").performTouchInput { click(row.center) }
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
        assertEquals(0, selections)
        ui.onNodeWithTag("choice-语言").performClick()
        ui.onNodeWithText("English").performTouchInput { click() }
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
        assertEquals(1, selections)
        assertEquals(windows, WindowInspector.getGlobalWindowViews().size)
    }

    @Test
    fun changingConnectionTypeKeepsProviderAndFieldsInTheSameForm() {
        screen {
            Column(Modifier.fillMaxSize().padding(16.dp)) { NewConnectionForm(false, {}, {}) }
        }
        val original = ui.onNodeWithText("连接名称").fetchSemanticsNode().boundsInRoot.top
        ui.onNodeWithTag("choice-连接类型").performClick()
        ui.onNodeWithText(SEARCH_TAG).performClick()
        ui.onNodeWithTag("choice-提供商").assertIsDisplayed()
        assertEquals(original, ui.onNodeWithText("连接名称").fetchSemanticsNode().boundsInRoot.top, 1f)
        ui.onAllNodesWithText("保存").assertCountEquals(1)
        ui.onNodeWithTag("choice-连接类型").performClick()
        ui.onNodeWithText(KNOWLEDGE_TAG).performClick()
        ui.onNodeWithTag("choice-提供商").assertIsDisplayed()
        assertEquals(original, ui.onNodeWithText("连接名称").fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test
    fun deniedRecordingStartCannotReachAnyReleaseAction() {
        var starts = 0
        val released = mutableListOf<VoiceRelease>()
        screen {
            Row {
                VoiceHoldButton(
                    Modifier.width(240.dp),
                    false,
                    {
                        starts++
                        false
                    },
                    {},
                    released::add,
                )
            }
        }
        ui.onNodeWithTag("im-record").performTouchInput {
            down(center)
            advanceEventTime(1000)
            up()
        }
        assertEquals(1, starts)
        assertTrue(released.isEmpty())
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun heldChatRowKeepsItsBoundsAndMenuAppearsBesideTheFinger() {
        var expanded by mutableStateOf(false)
        screen {
            Column(Modifier.fillMaxSize().padding(top = 240.dp, start = 12.dp)) {
                HeldContextMenuAnchor(
                    expanded,
                    { expanded = false },
                    "held-test-menu",
                    anchor = {
                        Row(
                            Modifier.width(280.dp)
                                .height(66.dp)
                                .testTag("held-test-row")
                                .combinedClickable(onClick = {}, onLongClick = { expanded = true }),
                        ) {
                            Text("保持原位的会话")
                        }
                    },
                ) {
                    GlassMenuRow(AppIcons.ArrowUpward, "置顶") { expanded = false }
                    GlassMenuRow(AppIcons.NotificationsNone, "静音") { expanded = false }
                }
            }
        }
        val row = ui.onNodeWithTag("held-test-row")
        val before = row.fetchSemanticsNode().boundsInRoot
        row.performTouchInput { longClick(Offset(220f, 48f)) }
        ui.onNodeWithTag("held-test-menu").assertIsDisplayed()
        row.assertIsDisplayed()
        assertEquals(before, row.fetchSemanticsNode().boundsInRoot)
        ui.onNodeWithText("置顶").performClick()
        ui.onNodeWithTag("held-test-menu").assertDoesNotExist()
        assertEquals(before, row.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun voiceHoldReleasesToTheSelectedActionAndGestureCancellationCannotSend() {
        val actions = mutableListOf<VoiceRelease>()
        screen {
            Row { VoiceHoldButton(Modifier.width(240.dp), false, { true }, {}, actions::add) }
        }
        ui.onNodeWithTag("im-record").performTouchInput {
            down(center)
            advanceEventTime(400)
            up()
        }
        ui.onNodeWithTag("im-record").performTouchInput {
            down(center)
            moveTo(Offset(20f, -100f))
            up()
        }
        ui.onNodeWithTag("im-record").performTouchInput {
            down(center)
            moveTo(Offset(220f, -100f))
            up()
        }
        ui.onNodeWithTag("im-record").performTouchInput {
            down(center)
            cancel()
        }
        assertEquals(
            listOf(
                VoiceRelease.Send,
                VoiceRelease.Cancel,
                VoiceRelease.Transcribe,
                VoiceRelease.Cancel,
            ),
            actions,
        )
    }
}

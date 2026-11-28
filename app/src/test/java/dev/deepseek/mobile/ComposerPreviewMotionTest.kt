package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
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
class ComposerPreviewMotionTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val shelf = ToolShelf(emptyList(), listOf("markdown")) { _, _ -> }
    private val preview = mutableStateOf(false)
    private val draft = mutableStateOf("**继续编辑**")

    private fun setup() {
        ui.mainClock.autoAdvance = false
        ui.setContent {
            MaterialTheme {
                val press = rememberGlassPress()
                val conversation = remember { Conversation() }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier.fillMaxWidth().onGloballyPositioned {
                            shelf.origin = it.positionInRoot()
                        },
                    ) {
                        Column(Modifier.padding(top = ShelfClearance)) {
                            ComposerFrame(
                                Modifier.onGloballyPositioned {
                                    shelf.islandTop = it.positionInRoot().y
                                },
                                bottomNavigation = 0.dp,
                            ) {
                                ComposerDraft(
                                    draft.value,
                                    { draft.value = it },
                                    "输入消息",
                                    "preview-motion-editor",
                                    preview = preview.value,
                                )
                                Row(Modifier.fillMaxWidth()) {
                                    ToolboxSlot(shelf, press) { shelf.open = !shelf.open }
                                }
                            }
                        }
                        ToolShelfOverlay(shelf, conversation, press) { id ->
                            if (id == "markdown")
                                MarkdownPreviewToggle(preview.value) { preview.value = it }
                            else Box(Modifier.size(44.dp))
                        }
                    }
                }
            }
        }
        ui.mainClock.advanceTimeBy(64)
        ui.onNodeWithTag("toolbox").performClick()
        ui.mainClock.advanceTimeBy(600)
        ui.runOnIdle { assertTrue(shelf.settled && shelf.homeInSlot) }
    }

    private fun bounds(tag: String): Rect =
        ui.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test
    fun previewExpandsUpwardWhileOpenToolboxHomeAndEditorRemainStable() {
        setup()
        val card = bounds("chat-island")
        val icon = bounds("toolbox-home-icon")
        val editorId = ui.onNodeWithTag("preview-motion-editor").fetchSemanticsNode().id
        ui.onNodeWithTag("composer-preview-toggle").performClick()
        var intermediateHeight = false
        for (frame in 0..28) {
            ui.mainClock.advanceTimeBy(16)
            val current = bounds("chat-island")
            val home = bounds("toolbox-home-icon")
            assertEquals(card.bottom, current.bottom, 1f)
            assertEquals(icon.center.y, home.center.y, 1f)
            assertEquals(bounds("toolbox").center.y, home.center.y, 1f)
            if (current.height > card.height + 1f && current.height < card.height + 26f)
                intermediateHeight = true
        }
        assertTrue("Preview label must grow across intermediate heights", intermediateHeight)
        assertTrue(bounds("chat-island").height > card.height + 20f)
        assertEquals(editorId, ui.onNodeWithTag("preview-motion-editor").fetchSemanticsNode().id)
        ui.onNodeWithTag("composer-preview-toggle").performClick()
        repeat(30) {
            ui.mainClock.advanceTimeBy(16)
            assertEquals(icon.center.y, bounds("toolbox-home-icon").center.y, 1f)
            assertEquals(card.bottom, bounds("chat-island").bottom, 1f)
        }
        assertEquals(card.height, bounds("chat-island").height, 1f)
        ui.onNodeWithTag("composer-preview-label").assertDoesNotExist()
    }

    @Test
    fun reversingPreviewDoesNotRemountEditorOrReplayTheShelfOpening() {
        setup()
        val icon = bounds("toolbox-home-icon")
        val editorId = ui.onNodeWithTag("preview-motion-editor").fetchSemanticsNode().id
        repeat(4) {
            ui.onNodeWithTag("composer-preview-toggle").performClick()
            ui.mainClock.advanceTimeBy(48)
            ui.runOnIdle { assertTrue(shelf.settled && shelf.homeInSlot) }
            assertEquals(icon.center.y, bounds("toolbox-home-icon").center.y, 1f)
            assertEquals(
                editorId,
                ui.onNodeWithTag("preview-motion-editor").fetchSemanticsNode().id,
            )
        }
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithTag("preview-motion-editor").performTextReplacement("继续输入")
        assertEquals("继续输入", draft.value)
        assertFalse(preview.value)
    }
}

package dev.deepseek.mobile

import android.app.Application
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "w400dp-h850dp-mdpi",
    shadows = [PrismTextSelectionTest.SurfaceFreeMagnifier::class],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PrismTextSelectionTest {
    // Robolectric has no SurfaceControl for Magnifier. Keep real selection and ActionMode,
    // suppress only the unrelated magnified preview's native surface creation/destruction.
    @Implements(android.widget.Magnifier::class)
    class SurfaceFreeMagnifier {
        @Implementation fun show(x: Float, y: Float) {}

        @Implementation fun show(x: Float, y: Float, windowX: Float, windowY: Float) {}

        @Implementation fun update() {}

        @Implementation fun dismiss() {}
    }

    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val messageMenu = mutableStateOf(false)
    private var bounds = Rect.Zero
    private var copies = 0
    private var replies = 0
    private var destroyed = 0

    @OptIn(ExperimentalFoundationApi::class)
    @Before
    fun screen() {
        val classifier =
            ui.activity.getSystemService(
                android.view.textclassifier.TextClassificationManager::class.java,
            )
        // Android 35's test-only setter is absent from the compile-SDK public stub.
        classifier.javaClass
            .getMethod("setTextClassifier", android.view.textclassifier.TextClassifier::class.java)
            .invoke(classifier, android.view.textclassifier.TextClassifier.NO_OP)
        ui.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        ui.setContent {
            MaterialTheme {
                GlassWindowContent {
                    Column(Modifier.fillMaxSize().testTag("selection-host").padding(top = 120.dp)) {
                        PrismContextMenuAnchor(
                            messageMenu.value,
                            { messageMenu.value = false },
                            listOf(
                                PrismEditAction("复制文字") { copies++ },
                                PrismEditAction("引用回复") { replies++ },
                                PrismEditAction("合并转发") {},
                            ),
                        ) {
                            Column(
                                Modifier.combinedClickable(
                                    onClick = { messageMenu.value = true },
                                    onLongClick = { messageMenu.value = true },
                                ),
                            ) {
                                SelectionContainer {
                                    Text(
                                        "可选择的聊天正文",
                                        Modifier.fillMaxWidth().height(80.dp).onGloballyPositioned {
                                            bounds = it.boundsInWindow()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun select(): ActionMode {
        lateinit var mode: ActionMode
        ui.runOnIdle {
            val callback =
                object : ActionMode.Callback2() {
                    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                        menu.add(0, android.R.id.copy, 0, "复制")
                        menu.add(0, android.R.id.selectAll, 1, "全选")
                        return true
                    }

                    override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = true

                    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                        if (item.itemId == android.R.id.copy) {
                            copies++
                            mode.finish()
                        }
                        return true
                    }

                    override fun onDestroyActionMode(mode: ActionMode) {
                        destroyed++
                    }

                    override fun onGetContentRect(
                        mode: ActionMode,
                        view: View,
                        out: android.graphics.Rect,
                    ) {
                        val origin = IntArray(2)
                        view.getLocationInWindow(origin)
                        out.set(
                            bounds.left.toInt() - origin[0],
                            bounds.top.toInt() - origin[1],
                            bounds.right.toInt() - origin[0],
                            bounds.bottom.toInt() - origin[1],
                        )
                    }
                }
            mode =
                checkNotNull(
                    ui.activity.window.callback.onWindowStartingActionMode(
                        callback,
                        ActionMode.TYPE_FLOATING,
                    ),
                )
        }
        return mode
    }

    @Test
    fun longPressOnSelectableTextHasOnlyTheSelectionToolbar() {
        ui.onNodeWithText("可选择的聊天正文").performTouchInput {
            longClick(androidx.compose.ui.geometry.Offset(30f, 10f))
        }
        // Selection performs Android text classification off the UI thread before ActionMode.
        ui.waitUntil(5000) { ui.onAllNodesWithText("复制").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithTag("text-selection-toolbar").assertCountEquals(1)
        ui.onNodeWithText("复制").assertIsDisplayed()
        ui.onNodeWithText("复制文字").assertDoesNotExist()
        ui.onNodeWithText("引用回复").assertIsDisplayed()
    }

    @Test
    fun selectionReplacesAnAlreadyOpenMessageMenuAndKeepsContextActions() {
        ui.runOnIdle { messageMenu.value = true }
        ui.onAllNodesWithTag("text-selection-toolbar").assertCountEquals(1)
        select()
        ui.onAllNodesWithTag("text-selection-toolbar").assertCountEquals(1)
        ui.onNodeWithText("复制文字").assertDoesNotExist()
        assertFalse(messageMenu.value)
        ui.onNodeWithText("引用回复").performClick()
        assertEquals(1, replies)
        assertEquals(1, destroyed)
    }

    @Test
    fun lateContextRequestCannotCancelSelectionOrDuplicateItsToolbar() {
        val mode = select()
        ui.runOnIdle { messageMenu.value = true }
        ui.onAllNodesWithTag("text-selection-toolbar").assertCountEquals(1)
        ui.onNodeWithText("复制文字").assertDoesNotExist()
        assertEquals(0, destroyed)
        ui.runOnIdle {
            mode.hide(2000)
            messageMenu.value = true
        }
        ui.runOnIdle { mode.invalidateContentRect() }
        ui.onAllNodesWithTag("text-selection-toolbar").assertCountEquals(1)
        ui.onNodeWithText("复制").performClick()
        assertEquals(1, copies)
        assertEquals(1, destroyed)
        ui.runOnIdle { messageMenu.value = true }
        ui.onAllNodesWithTag("text-selection-toolbar").assertCountEquals(1)
        ui.onNodeWithText("复制文字").assertIsDisplayed()
    }

    @Test
    fun blankTapFinishesSelectionWithoutWaitingForAnotherMessage() {
        select()
        ui.onNodeWithTag("selection-host").performTouchInput {
            click(Offset(width / 2f, height - 40f))
        }
        ui.runOnIdle {
            assertEquals(1, destroyed)
            assertFalse(TextSelectionSession.current?.active == true)
        }
    }

    @Test
    fun outsideDragAndCanceledTapKeepSelection() {
        select()
        ui.onNodeWithTag("selection-host").performTouchInput {
            swipe(Offset(width / 2f, height - 40f), Offset(width / 2f, height - 140f), 350)
        }
        ui.runOnIdle { assertEquals("An outside drag must keep selection", 0, destroyed) }
        ui.onNodeWithText("复制").assertIsDisplayed()
        ui.onNodeWithTag("selection-host").performTouchInput {
            down(Offset(width / 2f, height - 40f))
            cancel()
        }
        ui.runOnIdle { assertEquals("A canceled outside tap must keep selection", 0, destroyed) }
        ui.onNodeWithText("复制").assertIsDisplayed()
    }

    @Test
    fun blankTapAfterRealTextSelectionAllowsSelectingAgain() {
        val text = ui.onNodeWithText("可选择的聊天正文")
        text.performTouchInput { longClick(Offset(30f, 10f)) }
        ui.waitUntil(5000) { ui.onAllNodesWithText("复制").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("selection-host").performTouchInput {
            click(Offset(width / 2f, height - 40f))
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithTag("text-selection-toolbar").fetchSemanticsNodes().isEmpty()
        }
        text.performTouchInput { longClick(Offset(30f, 10f)) }
        ui.waitUntil(5000) { ui.onAllNodesWithText("复制").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithTag("text-selection-toolbar").assertCountEquals(1)
    }

    @Test
    fun finishingAnOldSelectionCannotRemoveTheNewMessageMenu() {
        val mode = select()
        ui.runOnIdle {
            mode.finish()
            messageMenu.value = true
        }
        ui.mainClock.advanceTimeBy(320)
        ui.onAllNodesWithTag("text-selection-toolbar").assertCountEquals(1)
        ui.onNodeWithText("复制文字").performClick()
        assertEquals(1, copies)
        assertEquals(1, destroyed)
        assertFalse(messageMenu.value)
    }
}

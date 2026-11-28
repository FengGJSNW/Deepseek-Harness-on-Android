package dev.deepseek.mobile

import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ToolHoldTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private var started = 0L

    private fun finger(action: Int, p: Offset) {
        if (action == MotionEvent.ACTION_DOWN) started = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action, p.x, p.y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue(
                InstrumentationRegistry.getInstrumentation()
                    .uiAutomation
                    .injectInputEvent(event, true),
            )
        } finally {
            event.recycle()
        }
    }

    private fun center(node: SemanticsNodeInteraction): Offset {
        val coords = node.fetchSemanticsNode().layoutInfo.coordinates
        return ui.runOnUiThread {
            coords.localToScreen(Offset(coords.size.width / 2f, coords.size.height / 2f))
        }
    }

    private fun clock(ms: Long) {
        ui.mainClock.advanceTimeBy(ms)
        ui.waitForIdle()
    }

    @Test
    fun modalCardIsStationaryWhileItsContentsScroll() {
        ui.waitUntil(30000) { AssistantState.ready }
        var clicked = false
        var dismissed = false
        lateinit var scroll: androidx.compose.foundation.ScrollState
        ui.runOnUiThread {
            ui.activity.setContent {
                CenterIsland({ dismissed = true }) {
                    Column {
                        androidx.compose.material3.Button(onClick = { clicked = true }) {
                            Text("确认")
                        }
                        scroll = rememberScrollState()
                        Column(
                            Modifier.fillMaxWidth()
                                .height(180.dp)
                                .testTag("island-list")
                                .verticalScroll(scroll),
                        ) {
                            repeat(24) { Text("项目 $it", Modifier.height(40.dp)) }
                        }
                    }
                }
            }
        }
        val card = ui.onNodeWithTag("center-island")
        ui.waitForIdle()
        fun corners(): List<Offset> {
            val coords = card.fetchSemanticsNode().layoutInfo.coordinates
            return ui.runOnUiThread {
                listOf(
                    coords.localToScreen(Offset.Zero),
                    coords.localToScreen(
                        Offset(coords.size.width.toFloat(), coords.size.height.toFloat()),
                    ),
                )
            }
        }
        val resting = corners()
        val list = ui.onNodeWithTag("island-list")
        val halfHeight = list.fetchSemanticsNode().boundsInRoot.height * .32f
        val start = center(list) + Offset(0f, halfHeight)
        val end = start - Offset(0f, halfHeight * 2)
        try {
            finger(MotionEvent.ACTION_DOWN, start)
            for (step in 1..8) {
                SystemClock.sleep(24)
                finger(MotionEvent.ACTION_MOVE, start + (end - start) * (step / 8f))
            }
            ui.waitForIdle()
            assertEquals(resting, corners())
        } finally {
            finger(MotionEvent.ACTION_UP, end)
        }
        list.performTouchInput { swipeUp() }
        ui.runOnIdle { assertTrue("Scrollable content must advance", scroll.value > 0) }
        assertEquals(resting, corners())
        ui.onNodeWithText("确认").performTouchInput { click() }
        ui.runOnIdle {
            assertTrue(clicked)
            assertFalse(dismissed)
        }
    }

    @Test
    fun toolboxOnlyMovesForItsOpeningFinger() {
        ui.waitUntil(30000) { AssistantState.ready }
        ui.runOnUiThread {
            ui.activity.setContent {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
                    Composer(Conversation()) {}
                }
            }
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        val button = center(ui.onNodeWithTag("toolbox", true))
        val card = ui.onNodeWithTag("toolbox-glass", true)
        try {
            finger(MotionEvent.ACTION_DOWN, button)
            clock(700)
            val resting = center(card)
            val size = card.fetchSemanticsNode().boundsInWindow.size
            finger(MotionEvent.ACTION_MOVE, resting)
            clock(350)
            val offset = center(card) - resting
            assertTrue(
                "opening translation $offset",
                kotlin.math.abs(offset.y) in .5f..(7f * ui.density.density),
            )
            finger(MotionEvent.ACTION_UP, resting)
            clock(800)
            assertEquals(resting, center(card))
            finger(MotionEvent.ACTION_DOWN, resting)
            finger(MotionEvent.ACTION_MOVE, resting + Offset(30f, 15f))
            clock(250)
            assertEquals(resting, center(card))
            assertEquals(size, card.fetchSemanticsNode().boundsInWindow.size)
            finger(MotionEvent.ACTION_UP, resting + Offset(30f, 15f))
        } finally {
            runCatching { finger(MotionEvent.ACTION_CANCEL, button) }
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun oneFingerSelectsAnOptionOrHandsOffToDrag() {
        ui.waitUntil(30000) { AssistantState.ready }
        val prefs = ui.activity.getSharedPreferences("composer-tools", Context.MODE_PRIVATE)
        val before = prefs.getString("pins", null)
        val c = Conversation().apply { access = "ask" }
        try {
            prefs.edit().putString("pins", "access").commit()
            ui.runOnUiThread {
                ui.activity.setContent {
                    MaterialTheme {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
                            Composer(c) {}
                        }
                    }
                }
            }
            ui.waitForIdle()
            ui.mainClock.autoAdvance = false
            val control = center(ui.onNodeWithTag("toolbar-Access", true))
            val hold = ViewConfiguration.getLongPressTimeout().toLong()
            // A new contact on an already open menu must leave both corners fixed.
            finger(MotionEvent.ACTION_DOWN, control)
            finger(MotionEvent.ACTION_UP, control)
            clock(650)
            val card = ui.onNodeWithTag("toolbar-popover")
            val rest = center(card)
            val sizeBefore = card.fetchSemanticsNode().boundsInWindow.size
            val header = center(ui.onNodeWithText("操作权限"))
            finger(MotionEvent.ACTION_DOWN, header)
            val moved = header + Offset(64f, 28f)
            finger(MotionEvent.ACTION_MOVE, moved)
            clock(560)
            assertEquals(rest, center(card))
            assertEquals(sizeBefore, card.fetchSemanticsNode().boundsInWindow.size)
            finger(MotionEvent.ACTION_UP, moved)
            clock(850)
            assertTrue((center(card) - rest).getDistance() < 3f)
            ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
            clock(600)
            finger(MotionEvent.ACTION_DOWN, control)
            clock(hold + 32)
            ui.onNodeWithText("替我审批").assertExists()
            clock(500)
            val anchorRest = center(card)
            val option = center(ui.onNodeWithText("替我审批"))
            finger(MotionEvent.ACTION_MOVE, option)
            clock(250)
            val shift = center(card) - anchorRest
            assertTrue(
                "opening finger should move the menu slightly: $shift",
                shift.getDistance() > .5f,
            )
            assertTrue(kotlin.math.abs(shift.y) <= 7f * ui.density.density)
            finger(MotionEvent.ACTION_MOVE, control)
            clock(800)
            ui.onNodeWithTag("floating-tool").assertDoesNotExist()
            ui.onNodeWithText("替我审批").assertIsDisplayed()
            finger(MotionEvent.ACTION_MOVE, center(ui.onNodeWithText("替我审批")))
            finger(MotionEvent.ACTION_UP, center(ui.onNodeWithText("替我审批")))
            clock(650)
            assertEquals("auto", c.access)

            finger(MotionEvent.ACTION_DOWN, control)
            clock(hold + ToolOrganizeDwellMillis + 750)
            ui.onNodeWithTag("floating-tool").assertIsDisplayed()
            ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
            val tray = center(ui.onNodeWithTag("toolbox-glass"))
            finger(MotionEvent.ACTION_MOVE, tray)
            clock(32)
            assertTrue((center(ui.onNodeWithTag("floating-tool")) - tray).getDistance() < 3f)
            finger(MotionEvent.ACTION_UP, tray)
            clock(900)
            assertEquals("", prefs.getString("pins", ""))
            assertEquals("auto", c.access)

            val inner = center(ui.onNodeWithTag("toolbar-Access", true))
            finger(MotionEvent.ACTION_DOWN, inner)
            clock(hold + 96)
            finger(MotionEvent.ACTION_MOVE, control)
            clock(64)
            ui.onNodeWithTag("floating-tool").assertIsDisplayed()
            finger(MotionEvent.ACTION_CANCEL, control)
            clock(1000)
            ui.onNodeWithTag("floating-tool").assertDoesNotExist()
            assertEquals("", prefs.getString("pins", ""))
        } finally {
            runCatching { finger(MotionEvent.ACTION_CANCEL, Offset.Zero) }
            ui.mainClock.autoAdvance = true
            prefs.edit().putString("pins", before).commit()
        }
    }
}

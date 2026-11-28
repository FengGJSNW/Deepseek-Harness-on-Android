package dev.deepseek.mobile

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ToolShelfFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun bounds(tag: String) = ui.onNodeWithTag(tag, true).fetchSemanticsNode().boundsInRoot

    private fun tap(tag: String) = ui.onNodeWithTag(tag, true).performTouchInput { click() }

    private fun capture(name: String) = TestSnapshots.capture(ui, "shelf-" + name)

    @Test
    fun accessSelectionPreservesLeadingIconAndMarksTheRightEdge() {
        val conversation = Conversation().apply { access = "ask" }
        ui.runOnUiThread {
            ui.activity.setContent {
                MaterialTheme { Column(Modifier.width(290.dp)) { ComposerOptions("access", conversation) } }
            }
        }
        val row = ui.onNodeWithText(accessTitle("full"))
        fun captureRow() = row.captureToImage().asAndroidBitmap()
        val before = captureRow()
        row.performClick()
        row.assertIsSelected()
        val after = captureRow()
        val leftWidth = before.width / 8
        val rightStart = before.width * 4 / 5
        var marked = 0
        for (y in 0 until before.height) {
            for (x in 0 until leftWidth) assertEquals(before.getPixel(x, y), after.getPixel(x, y))
            for (x in rightStart until before.width)
                if (before.getPixel(x, y) != after.getPixel(x, y)) marked++
        }
        assertTrue("check appears to the right of the label", marked > 10)
        before.recycle()
        after.recycle()
    }

    @Test
    fun optionCanBeChangedTwiceWithTheOriginalButtonBackInPlace() {
        ui.waitUntil(30000) { AssistantState.ready }
        val c = Conversation().apply { access = "ask" }
        val prefs = ui.activity.getSharedPreferences("composer-tools", Context.MODE_PRIVATE)
        val saved = prefs.getString("pins", null)
        try {
            prefs.edit().putString("pins", "access").commit()
            ui.runOnUiThread {
                ui.activity.setContent {
                    MaterialTheme {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) { Composer(c) {} }
                    }
                }
            }
            val slot = bounds("toolbar-Access")
            ui.mainClock.autoAdvance = false
            tap("toolbar-Access")
            for (ms in listOf(48L, 48L, 48L, 500L)) {
                ui.mainClock.advanceTimeBy(ms)
                capture("permission-fork-" + ui.mainClock.currentTime)
            }
            ui.mainClock.autoAdvance = true
            ui.onNodeWithText(accessTitle("full")).performClick().assertIsSelected()
            ui.onNodeWithText(accessTitle("none")).performClick().assertIsSelected()
            assertEquals(slot, bounds("toolbar-Access"))
            tap("toolbar-Access")
            ui.onNodeWithText(accessTitle("full")).assertDoesNotExist()
        } finally {
            ui.mainClock.autoAdvance = true
            prefs.edit().putString("pins", saved).commit()
        }
    }

    @Test
    fun workModelStrengthHasNoContextSelection() {
        ui.waitUntil(30000) { AssistantState.ready }
        val old = AssistantState.policy
        val key = CredentialInfo("context-fixture", "测试", "", true)
        val row = connectedModels(key, JSONObject(), emptySet()).first().let {
            it.copy(contextKnown = true, model = it.model.copy(context = 1_048_576))
        }
        val c = Conversation().apply { model = row.model.id; modelConnection = key.id }
        try {
            ui.runOnUiThread {
                AssistantState.policy = ConnectionPolicy(listOf(row))
                ui.activity.setContent {
                    MaterialTheme {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) { Composer(c) {} }
                    }
                }
            }
            tap("model-control")
            val title = bounds("effort-title")
            assertEquals(bounds("root-model-panel").center.x, title.center.x, 2f)
            ui.onNodeWithContentDescription("上下文限制").assertDoesNotExist()
            ui.onNodeWithTag("context-slider", true).assertDoesNotExist()
            ui.onNodeWithTag("reasoning-slider", true).assertExists()
        } finally {
            ui.runOnUiThread { AssistantState.policy = old }
        }
    }

    @Test
    fun longNameScrollsInPlaceAndShortNameIsStill() {
        ui.waitUntil(30000) { AssistantState.ready }
        val old = AssistantState.policy
        val key = CredentialInfo("marquee", "测试", "", true)
        val model = connectedModels(key, JSONObject(), emptySet()).first()
        val name = "OpenAI Long Model Name 0123456789 Extended Reasoning Preview"
        val c =
            Conversation().apply {
                this.model = model.model.id
                modelConnection = key.id
            }
        fun pixels(): IntArray {
            ui.waitForIdle()
            val area =
                ui.onNodeWithTag("composer-model-name", true).fetchSemanticsNode().boundsInWindow
            val image = TestSnapshots.copy(ui, ui.activity.window)
            val width = area.width.toInt()
            val height = area.height.toInt()
            return IntArray(width * height).also {
                image.getPixels(it, 0, width, area.left.toInt(), area.top.toInt(), width, height)
                image.recycle()
            }
        }
        try {
            ui.mainClock.autoAdvance = false
            ui.runOnUiThread {
                AssistantState.policy =
                    ConnectionPolicy(listOf(model.copy(model = model.model.copy(title = name))))
                ui.activity.setContent {
                    MaterialTheme {
                        Box(
                            Modifier.width(240.dp).fillMaxHeight(),
                            contentAlignment = Alignment.BottomStart,
                        ) {
                            Composer(c) {}
                        }
                    }
                }
            }
            ui.mainClock.advanceTimeBy(160)
            ui.onNodeWithTag("composer-model-name", true).assertTextEquals(name)
            val send = bounds("composer-send")
            val control = bounds("model-control")
            val toolbox = bounds("toolbox")
            val viewport = bounds("composer-model-name")
            assertEquals(viewport.center.x, bounds("composer-effort").center.x, 1f)
            assertTrue(bounds("composer-effort").bottom <= viewport.top + 1f)
            val a = pixels()
            ui.mainClock.advanceTimeBy(2800)
            val b = pixels()
            assertTrue("overflowing name moves", a.indices.count { a[it] != b[it] } > 30)
            assertEquals(viewport, bounds("composer-model-name"))
            assertEquals(send, bounds("composer-send"))
            ui.runOnUiThread {
                AssistantState.policy =
                    ConnectionPolicy(listOf(model.copy(model = model.model.copy(title = "A"))))
            }
            ui.mainClock.advanceTimeBy(180)
            assertEquals(bounds("composer-model-name").center.x, bounds("composer-effort").center.x, 1f)
            val short = pixels()
            ui.mainClock.advanceTimeBy(2800)
            assertArrayEquals(short, pixels())
            assertEquals(control, bounds("model-control"))
            ui.runOnUiThread {
                AssistantState.policy = ConnectionPolicy(listOf(model.copy(model = model.model.copy(title = name))))
            }
            ui.mainClock.advanceTimeBy(180)
            assertEquals(control, bounds("model-control"))
            assertEquals(toolbox, bounds("toolbox"))
            assertEquals(send, bounds("composer-send"))
            assertTrue(send.left > control.right)
        } finally {
            ui.mainClock.autoAdvance = true
            ui.runOnUiThread { AssistantState.policy = old }
        }
    }

    @Test
    fun reorderReturnOverflowAndRestorePins() {
        ui.waitUntil(30000) { AssistantState.ready }
        val prefs = ui.activity.getSharedPreferences("composer-tools", Context.MODE_PRIVATE)
        val old = prefs.getString("pins", null)
        val oldOrder = prefs.getString("shelf-order", null)
        val oldPolicy = AssistantState.policy
        val credential = CredentialInfo("pins-test", "测试", "", true)
        val row = connectedModels(credential, JSONObject(), emptySet()).first()
        val short = row.copy(model = row.model.copy(title = "A"))
        val conversation =
            Conversation().apply {
                model = short.model.id
                modelConnection = credential.id
            }
        var width by mutableStateOf(410.dp)
        var epoch by mutableIntStateOf(0)
        fun drag(a: Offset, b: Offset) {
            ui.onRoot().performTouchInput {
                down(a)
                advanceEventTime(viewConfiguration.longPressTimeoutMillis + 120)
                moveTo(a + Offset(0f, 2f))
                moveTo(b, delayMillis = 120)
                up()
            }
            ui.waitForIdle()
        }
        try {
            prefs.edit().remove("shelf-order").putString("pins", ToolIds.joinToString(",")).commit()
            ui.runOnUiThread {
                AssistantState.policy = ConnectionPolicy(listOf(short))
                ui.activity.setContent {
                    MaterialTheme {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
                            Box(Modifier.width(width)) { key(epoch) { Composer(conversation) {} } }
                        }
                    }
                }
            }
            tap("toolbox")
            val minimal = bounds("toolbox-glass")
            val slot = bounds("toolbox")
            assertTrue(minimal.width < slot.width * 1.25f)
            drag(bounds("toolbar-Terminal").center, bounds("toolbar-Paperclip").center)
            assertEquals("terminal,attach,access,markdown", prefs.getString("pins", null))
            drag(bounds("toolbar-Access").center, minimal.center)
            assertEquals("terminal,attach,markdown", prefs.getString("pins", null))
            assertTrue(bounds("toolbar-Access").center.y < slot.top)
            ui.runOnUiThread { width = 185.dp }
            assertTrue(bounds("toolbar-Paperclip").center.y < slot.top)
            assertEquals("terminal,attach,markdown", prefs.getString("pins", null))
            ui.runOnUiThread {
                width = 410.dp
                epoch++
            }
            val reloaded = bounds("toolbar-Terminal")
            assertTrue(reloaded.center.x < bounds("toolbar-Paperclip").center.x)
            assertEquals(slot.center.y, reloaded.center.y, 2f)
            tap("toolbox")
            assertEquals(1, ui.onAllNodesWithTag("toolbar-Access", true).fetchSemanticsNodes().size)
            val access = bounds("toolbar-Access")
            drag(reloaded.center, Offset(access.left + access.width * .15f, access.center.y))
            assertTrue(bounds("toolbar-Terminal").center.x < bounds("toolbar-Access").center.x)
            val between = (bounds("toolbar-Terminal").center + bounds("toolbar-Access").center) / 2f
            drag(bounds("toolbar-Paperclip").center, between)
            val xs = listOf("Terminal", "Paperclip", "Access").map { bounds("toolbar-$it").center.x }
            assertTrue(xs.zipWithNext().all { (left, right) -> left < right })
            assertEquals("markdown", prefs.getString("pins", null))
            ui.runOnUiThread { epoch++ }
            tap("toolbox")
            assertEquals(xs, listOf("Terminal", "Paperclip", "Access").map { bounds("toolbar-$it").center.x })
        } finally {
            prefs.edit().putString("pins", old).putString("shelf-order", oldOrder).commit()
            ui.runOnUiThread { AssistantState.policy = oldPolicy }
        }
    }

    @Test
    fun slowAndFastPatrolLandOnTheSameCard() {
        ui.waitUntil(30000) { AssistantState.ready }
        val old = ExperienceSettings.petMotion
        val times = mutableListOf<Long>()
        try {
            for (speed in listOf(8f, 64f)) {
                ui.mainClock.autoAdvance = false
                val c = Conversation()
                ui.runOnUiThread {
                    WhaleActivity.touching = false
                    WhaleActivity.patrolling = false
                    ExperienceSettings.petMotion = old.copy(movement = speed)
                    ui.activity.setContent {
                        key(c.id) {
                            MaterialTheme {
                                Box(
                                    Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.BottomStart,
                                ) {
                                    ConversationLayout(
                                        Modifier.width(350.dp).fillMaxHeight(),
                                        companionInset = ShelfClearance,
                                        composer = { Composer(c) {} },
                                        companion = { WhaleDock(allowBubble = false) },
                                        header = {},
                                    ) {}
                                }
                            }
                        }
                    }
                }
                ui.mainClock.advanceTimeBy(180)
                tap("toolbox")
                ui.mainClock.advanceTimeBy(650)
                val shelf = bounds("toolbox-glass")
                val home = bounds("pet-body")
                val d = ui.density.density
                // Advance most of the stationary interval, then approach the edge from outside.
                ui.mainClock.advanceTimeBy(26_000)
                var launch = -1L
                var landed = false
                repeat(1000) {
                    if (!landed) {
                        val foot = bounds("pet-body")
                        val now = ui.mainClock.currentTime
                        if (
                            launch < 0 &&
                                foot.bottom < home.bottom - 2 &&
                                foot.center.x > shelf.right
                        )
                            launch = now
                        if (
                            launch >= 0 &&
                                foot.center.x <= shelf.right &&
                                kotlin.math.abs(foot.bottom - shelf.top) < d * 4 &&
                                now - launch > 180
                        ) {
                            times.add(now - launch)
                            landed = true
                            capture("build41-land-" + speed.toInt())
                        } else
                            ui.mainClock.advanceTimeBy(
                                if (launch < 0 && foot.center.x - shelf.right > speed * d * .8f) 160
                                else 16,
                            )
                    }
                }
                assertTrue(
                    "speed=$speed home=$home launch=$launch pet=" +
                        bounds("pet-body") +
                        " shelf=" +
                        shelf,
                    landed,
                )
            }
            assertTrue(
                "Comparable airborne times: $times",
                kotlin.math.abs(times[0] - times[1]) <= 64,
            )
        } finally {
            ui.mainClock.autoAdvance = true
            ui.runOnUiThread { ExperienceSettings.petMotion = old }
        }
    }

    @Test
    fun morphDragSelectAndLand() {
        ui.waitUntil(30000) { AssistantState.ready }
        val prefs = ui.activity.getSharedPreferences("composer-tools", Context.MODE_PRIVATE)
        val oldPins = prefs.getString("pins", null)
        val policy = AssistantState.policy
        val oldPet = AssistantState.petEnabled
        val oldMotion = ExperienceSettings.petMotion
        val id = "shelf-fixture"
        val key = CredentialInfo(id, "工具栏验收", "••••0000", true)
        val title = "DeepSeek Extended Reasoning"
        val inventory =
            JSONObject()
                .put(
                    "inventory",
                    JSONObject()
                        .put(
                            id,
                            JSONArray()
                                .put(JSONObject().put("id", ApiModels.FLASH))
                                .put(
                                    JSONObject()
                                        .put("id", "long-model")
                                        .put("display_name", title)
                                        .put(
                                            "capabilities",
                                            JSONObject()
                                                .put("chat", true)
                                                .put("tool_calling", true),
                                        ),
                                ),
                        ),
                )
        val rows = connectedModels(key, inventory, emptySet())
        try {
            prefs.edit().remove("pins").commit()
            ui.runOnUiThread {
                resetTransientUiForTest()
                AssistantState.appMode = "work"
                AssistantState.policy = ConnectionPolicy(rows)
                val c = AssistantState.addSession("")
                c.model = ApiModels.FLASH
                c.modelConnection = id
                AssistantState.petEnabled = true
                ExperienceSettings.petMotion = oldMotion.copy(movement = 60f)
                WhaleActivity.interact()
            }
            ui.waitForIdle()
            ui.mainClock.autoAdvance = false
            val home = bounds("toolbox-glass")
            val send = bounds("composer-send")
            val slot = bounds("toolbox")
            capture("00")
            tap("toolbox")
            for (frame in 0..3) {
                ui.mainClock.advanceTimeBy(32)
                capture("first-$frame")
            }
            val middle = bounds("toolbox-glass")
            assertTrue(
                "single growing plate: home=$home mid=$middle",
                middle.width > home.width && middle.top < home.top,
            )
            capture("01")
            tap("toolbox")
            for (frame in 0..3) {
                ui.mainClock.advanceTimeBy(32)
                capture("reverse-$frame")
            }
            capture("02")
            tap("toolbox")
            for (frame in 0..15) {
                ui.mainClock.advanceTimeBy(32)
                capture("opening-" + frame.toString().padStart(2, '0'))
            }
            ui.mainClock.advanceTimeBy(500)
            val full = bounds("toolbox-glass")
            assertTrue(full.bottom < bounds("chat-island").top)
            assertEquals(send, bounds("composer-send"))
            capture("03")
            val cell = bounds("toolbar-Paperclip").center
            val dest = Offset(slot.center.x + slot.width, slot.center.y)
            ui.onRoot().performTouchInput {
                down(cell)
                advanceEventTime(viewConfiguration.longPressTimeoutMillis + 120)
                moveTo(cell + Offset(0f, 2f))
                moveTo(dest, delayMillis = 120)
                up()
            }
            ui.mainClock.advanceTimeBy(1000)
            assertEquals("attach", prefs.getString("pins", ""))
            val shorter = bounds("toolbox-glass")
            assertTrue(
                shorter.width < full.width && bounds("toolbar-Paperclip").center.y > shorter.bottom,
            )
            capture("04")
            tap("model-control")
            ui.mainClock.advanceTimeBy(800)
            ui.onNodeWithContentDescription("选择模型").performClick()
            ui.mainClock.advanceTimeBy(260)
            ui.onNodeWithText(title).performClick()
            ui.mainClock.advanceTimeBy(320)
            tap("model-control")
            ui.mainClock.advanceTimeBy(800)
            assertEquals("long-model", AssistantState.current.model)
            assertTrue(bounds("composer-send").left > bounds("model-control").right)
            capture("05")
            val floor = bounds("pet-body").bottom
            var landed = false
            var airborne = 0
            for (i in 0..650) {
                val foot = bounds("pet-body")
                if (foot.center.x > shorter.right && foot.bottom < floor - 3) {
                    capture("jump-" + airborne.toString().padStart(2, '0'))
                    airborne++
                }
                if (
                    foot.center.x in shorter.left..shorter.right &&
                        kotlin.math.abs(foot.bottom - shorter.top) < 12
                ) {
                    landed = true
                    break
                }
                ui.mainClock.advanceTimeBy(64)
            }
            assertTrue(
                "Whale lands on shortened glass: pet=" + bounds("pet-body") + " shelf=" + shorter,
                landed,
            )
            assertTrue("Takeoff starts before the edge", airborne > 0)
            capture("06")
            val body = bounds("pet-body")
            val direction =
                ui.onNodeWithTag("pet-body")
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.StateDescription]
            tap("toolbox")
            for (frame in 0..16) {
                ui.mainClock.advanceTimeBy(32)
                capture("return-" + frame.toString().padStart(2, '0'))
            }
            ui.mainClock.advanceTimeBy(32)
            assertEquals(floor, bounds("pet-body").bottom, 4f)
            assertTrue(
                kotlin.math.abs(body.center.x - bounds("pet-body").center.x) < slot.width * 1.5f,
            )
            assertEquals(
                direction,
                ui.onNodeWithTag("pet-body")
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.StateDescription],
            )
            assertEquals(home, bounds("toolbox-glass"))
            capture("08")
        } finally {
            ui.mainClock.autoAdvance = true
            prefs.edit().putString("pins", oldPins).commit()
            ui.runOnUiThread {
                AssistantState.petEnabled = oldPet
                AssistantState.policy = policy
                ExperienceSettings.petMotion = oldMotion
            }
        }
    }
}

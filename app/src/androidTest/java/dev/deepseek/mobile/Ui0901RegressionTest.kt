package dev.deepseek.mobile

import android.graphics.BitmapFactory
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class Ui0901RegressionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun screen(content: @Composable () -> Unit) {
        ui.waitUntil(40000) { AssistantState.ready }
        ui.runOnUiThread {
            ui.activity.setContent {
                MaterialTheme { FontEnvironment { GlassWindowContent(content) } }
            }
        }
        ui.waitForIdle()
    }

    @Test
    fun coldLongMarkdownKeepsItsHeightOnEveryReentry() {
        val text =
            "## 珍珠产地与鉴定要点\n\n" +
                (1..12).joinToString("\n\n") {
                    "**鉴别项目 $it**：" + "观察珠层、光泽与表面特征，结合证书核验来源。".repeat(20)
                }
        val shown = mutableStateOf(false)
        val heights = mutableListOf<Int>()
        screen {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                if (shown.value)
                    MarkdownText(text, Modifier.onSizeChanged { heights.add(it.height) })
            }
        }
        repeat(3) {
            ui.runOnIdle {
                MarkdownDocument.invalidate()
                heights.clear()
                shown.value = true
            }
            ui.waitForIdle()
            assertTrue("Cold content must be measured", heights.isNotEmpty())
            assertTrue(
                "An empty first measure collapses the scroll anchor: $heights",
                heights.all { it > 0 },
            )
            ui.runOnIdle { shown.value = false }
            ui.waitForIdle()
        }
    }

    @Test
    fun formulaHeightSurvivesLeavingTheLazyViewport() {
        val source =
            "折射率 " +
                '$' +
                "n=1.5" +
                '$' +
                "\n\n" +
                (1..18).joinToString("\n\n") { "第 $it 项：观察珍珠表面、光泽、形状与珠层。".repeat(4) }
        val heights = mutableListOf<Int>()
        screen {
            androidx.compose.foundation.lazy.LazyColumn(
                Modifier.fillMaxSize().testTag("formula-list"),
            ) {
                item(key = "formula") {
                    MathMessage(source, Modifier.onSizeChanged { heights.add(it.height) })
                }
                item(key = "gap") { Spacer(Modifier.height(1200.dp)) }
                item(key = "end") { Text("末尾") }
            }
        }
        ui.waitUntil(20000) { heights.lastOrNull()?.let { it > 800 } == true }
        val loadedHeight = heights.last()
        ui.onNodeWithTag("formula-list").performScrollToIndex(2)
        ui.onNodeWithTag("math-message").assertDoesNotExist()
        ui.runOnIdle { heights.clear() }
        ui.onNodeWithTag("formula-list").performScrollToIndex(0)
        ui.waitUntil(10000) { heights.isNotEmpty() }
        assertEquals(
            "Recreated WebView must keep the measured height",
            loadedHeight.toFloat(),
            heights.first().toFloat(),
            with(ui.density) { 2.dp.toPx() },
        )
    }

    @Test
    fun formulaUsesScreenSizedTilesAndForwardsVerticalDrags() {
        val fixture = File(checkNotNull(MainActivity.current).filesDir, "ui0901-repro.json")
        val original =
            if (fixture.exists()) org.json.JSONObject(fixture.readText()).getJSONArray("messages")
            else null
        val source =
            original
                ?.let { rows ->
                    (0 until rows.length())
                        .map { rows.getJSONObject(it).optString("text") }
                        .filter { it.contains("\\frac") || it.contains("\\begin") }
                        .joinToString("\n\n")
                }
                ?.takeIf { it.isNotBlank() }
                ?: "联合密度函数 " +
                    '$' +
                    "f(x,y)=2" +
                    '$' +
                    "\n\n" +
                    (1..60).joinToString("\n\n") { "### 第 $it 步\n\n计算边缘密度、期望与协方差。" }
        screen {
            val host = androidx.compose.ui.platform.LocalView.current
            val layer = androidx.compose.ui.graphics.rememberGraphicsLayer()
            val backdrop = remember(layer) { ChatBackdrop(layer, host) }
            Box(
                Modifier.fillMaxSize().background(Color.White).onPlaced { backdrop.viewport = it },
            ) {
                androidx.compose.foundation.lazy.LazyColumn(
                    Modifier.fillMaxSize().chatBackdrop(backdrop).testTag("formula-scroll"),
                ) {
                    item { MathMessage(source) }
                }
                LiquidGlass(
                    Modifier.fillMaxWidth()
                        .height(60.dp)
                        .align(androidx.compose.ui.Alignment.BottomCenter),
                    source = backdrop,
                )
            }
        }
        fun browsers(view: android.view.View): Sequence<MathDocumentView> = sequence {
            if (view is MathDocumentView) yield(view)
            if (view is android.view.ViewGroup)
                for (i in 0 until view.childCount) yieldAll(browsers(view.getChildAt(i)))
        }
        var browser: MathDocumentView? = null
        ui.waitUntil(20000) {
            ui.runOnUiThread { browser = browsers(ui.activity.window.decorView).firstOrNull() }
            browser?.parent?.let { (it as android.view.View).height > browser!!.height * 1.1f } ==
                true
        }
        val web = browser!!
        ui.runOnUiThread {
            assertTrue(
                "Chromium must never allocate a document-height viewport",
                web.height <= web.rootView.height,
            )
        }
        repeat(3) { ui.onNodeWithTag("formula-scroll").performTouchInput { swipeUp() } }
        ui.waitUntil(10000) { web.scrollY > 0 }
        repeat(8) {
            val bitmap = TestSnapshots.copy(ui, checkNotNull(MainActivity.current).window)
            var ink = 0
            for (y in bitmap.height / 4 until bitmap.height * 3 / 4 step 2) for (x in
                8 until bitmap.width - 8 step 2) {
                val pixel = bitmap.getPixel(x, y)
                if (
                    android.graphics.Color.red(pixel) < 140 &&
                        android.graphics.Color.green(pixel) < 140
                )
                    ink++
            }
            bitmap.recycle()
            assertTrue("Idle formula frame $it disappeared; ink=$ink", ink > 300)
            Thread.sleep(60)
        }
        TestSnapshots.capture(ui, "0901-long-formula")
    }

    @Test
    fun slidingSegmentsHaveOneMovingLensAndCommitDragOnRelease() {
        val chosen = mutableStateOf("all")
        screen {
            Box(Modifier.fillMaxSize().background(Color(0xFFF2F2F0)).padding(20.dp)) {
                PrismSlidingSegments(
                    listOf("all" to "全部", "direct" to "私聊", "group" to "群聊"),
                    chosen.value,
                    { chosen.value = it },
                    Modifier.testTag("segments"),
                )
            }
        }
        ui.mainClock.autoAdvance = false
        try {
            val start =
                ui.onNodeWithTag("segment-lens", useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .boundsInRoot
            ui.onNodeWithText("群聊").performClick()
            repeat(8) {
                ui.mainClock.advanceTimeByFrame()
                ui.waitForIdle()
            }
            val middle =
                ui.onNodeWithTag("segment-lens", useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .boundsInRoot
            assertTrue("The existing lens must slide across the track", middle.left > start.left)
            TestSnapshots.capture(ui, "0901-segments-sliding")
            ui.mainClock.advanceTimeBy(1200)
            ui.onNodeWithText("群聊").assertIsSelected()
            ui.onNodeWithText("私聊").assertIsNotSelected()
            ui.onNodeWithText("全部").performClick()
            ui.onNodeWithText("私聊").performClick()
            ui.mainClock.advanceTimeBy(1200)
            ui.onNodeWithText("私聊").assertIsSelected()
            ui.onNodeWithTag("segments").performTouchInput {
                down(center)
                moveTo(androidx.compose.ui.geometry.Offset(width * .15f, centerY), 200)
            }
            assertEquals("Selection changes only on release", "direct", chosen.value)
            ui.onNodeWithTag("segments").performTouchInput { up() }
            ui.mainClock.advanceTimeBy(1500)
            assertEquals("all", chosen.value)
            ui.onNodeWithText("全部").assertIsSelected()
            TestSnapshots.capture(ui, "0901-segments-rest")
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun twoSegmentLensFollowsContinuousDragAndCancelsVerticalScroll() {
        val chosen = mutableStateOf("work")
        var selections = 0
        screen {
            Box(Modifier.fillMaxSize().padding(20.dp)) {
                SettingsModeSelector(chosen.value) {
                    chosen.value = it
                    selections++
                }
            }
        }
        val control = ui.onNodeWithTag("settings-mode-selector")
        ui.mainClock.autoAdvance = false
        try {
            control.performTouchInput {
                down(androidx.compose.ui.geometry.Offset(width * .25f, centerY))
            }
            ui.mainClock.advanceTimeBy(100)
            var previous =
                ui.onNodeWithTag("segment-lens", true).fetchSemanticsNode().boundsInRoot.center.x
            repeat(8) { step ->
                control.performTouchInput {
                    moveTo(
                        androidx.compose.ui.geometry.Offset(width * (.3f + step * .06f), centerY),
                        48,
                    )
                }
                ui.mainClock.advanceTimeBy(48)
                ui.waitForIdle()
                val current =
                    ui.onNodeWithTag("segment-lens", true)
                        .fetchSemanticsNode()
                        .boundsInRoot
                        .center
                        .x
                assertTrue("The lens must follow each advancing pointer sample", current > previous)
                previous = current
                assertEquals(0, selections)
            }
            control.performTouchInput { up() }
            ui.mainClock.advanceTimeBy(1600)
            assertEquals("chat", chosen.value)
            assertEquals(1, selections)
            control.performTouchInput {
                down(androidx.compose.ui.geometry.Offset(width * .25f, centerY))
                moveBy(androidx.compose.ui.geometry.Offset(0f, height * 2f), 120)
                up()
            }
            ui.mainClock.advanceTimeBy(1600)
            assertEquals("chat", chosen.value)
            assertEquals("Vertical scrolling cannot select a segment", 1, selections)
            TestSnapshots.capture(ui, "53-segments-follow")
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun glassSamplingStaysInsideTheRoundedSegmentsWithOrWithoutRefraction() {
        val previous = ExperienceSettings.liquidGlassEnabled
        val background = Color(0xFF31586C)
        try {
            screen {
                val layer = androidx.compose.ui.graphics.rememberGraphicsLayer()
                val host = androidx.compose.ui.platform.LocalView.current
                val source = remember(layer, host) { ChatBackdrop(layer, host) }
                Box(Modifier.fillMaxSize().onPlaced { source.viewport = it }) {
                    Box(Modifier.matchParentSize().chatBackdrop(source).background(background))
                    Box(Modifier.padding(horizontal = 20.dp, vertical = 110.dp)) {
                        CompositionLocalProvider(LocalGlassBackdrop provides source) {
                            PrismSlidingSegments(
                                listOf("all" to "全部", "direct" to "私聊", "group" to "群聊"),
                                "all",
                                {},
                                Modifier.testTag("clipped-segments"),
                            )
                        }
                    }
                }
            }
            for (refracted in listOf(false, true)) {
                ui.runOnUiThread { ExperienceSettings.liquidGlassEnabled = refracted }
                ui.waitForIdle()
                val bounds = ui.onNodeWithTag("clipped-segments").fetchSemanticsNode().boundsInRoot
                val mode = if (refracted) "refracted" else "frosted"
                TestSnapshots.capture(ui, "0901-segments-$mode-clip")
                val bitmap = TestSnapshots.copy(ui, checkNotNull(MainActivity.current).window)
                try {
                    val points =
                        listOf(
                            bounds.left + 2 to bounds.top + 2,
                            bounds.right - 3 to bounds.top + 2,
                            bounds.left + 2 to bounds.bottom - 3,
                            bounds.right - 3 to bounds.bottom - 3,
                            bounds.center.x to bounds.top - 20,
                            bounds.center.x to bounds.bottom + 20,
                        )
                    for ((x, y) in points) {
                        val pixel = bitmap.getPixel(x.toInt(), y.toInt())
                        val difference =
                            maxOf(
                                kotlin.math.abs(android.graphics.Color.red(pixel) - 0x31),
                                kotlin.math.abs(android.graphics.Color.green(pixel) - 0x58),
                                kotlin.math.abs(android.graphics.Color.blue(pixel) - 0x6C),
                            )
                        assertTrue(
                            "$mode glass painted outside its capsule at $x,$y",
                            difference <= 3,
                        )
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            ui.runOnUiThread { ExperienceSettings.liquidGlassEnabled = previous }
        }
    }

    @Test
    fun settingsAndWorkRenderTheSameHeaderTransition() {
        screen {
            Row(Modifier.fillMaxSize().background(Color.Black)) {
                Box(Modifier.weight(1f).fillMaxHeight().testTag("work-fade")) {
                    HeaderBackdrop(Modifier.fillMaxWidth().height(82.dp))
                }
                Box(Modifier.weight(1f).fillMaxHeight().testTag("settings-fade")) {
                    FadingHeaderLayout(
                        height = 58.dp,
                        color = MaterialTheme.colorScheme.background,
                        footerHeight = 0.dp,
                        header = {},
                    ) {
                        Box(Modifier.fillMaxSize().background(Color.Black))
                    }
                }
            }
        }
        val a = ui.onNodeWithTag("work-fade").fetchSemanticsNode().boundsInWindow
        val b = ui.onNodeWithTag("settings-fade").fetchSemanticsNode().boundsInWindow
        val bitmap = TestSnapshots.copy(ui, ui.activity.window)
        val height = with(ui.density) { 82.dp.roundToPx() }
        for (y in 0 until height) {
            assertEquals(
                "Header pixel at y=$y",
                bitmap.getPixel(a.center.x.toInt(), a.top.toInt() + y),
                bitmap.getPixel(b.center.x.toInt(), b.top.toInt() + y),
            )
        }
        bitmap.recycle()
    }

    @Test
    fun connectionChoiceMorphsAndRetainsItsReturnAnimation() {
        screen {
            SettingsPageLayout("添加连接", {}) { top ->
                Column(
                    Modifier.fillMaxSize().padding(top = top + 16.dp, start = 16.dp, end = 16.dp),
                ) {
                    SettingsGroup {
                        SettingsChoice(AppIcons.Key, "连接类型", LLM_TAG) { dismiss ->
                            listOf(LLM_TAG, SEARCH_TAG, KNOWLEDGE_TAG).forEach { tag ->
                                GlassMenuRow(AppIcons.Key, tag, selected = tag == LLM_TAG) {
                                    dismiss()
                                }
                            }
                        }
                    }
                }
            }
        }
        ui.mainClock.autoAdvance = false
        try {
            ui.onNodeWithText("连接类型").performClick()
            repeat(8) {
                ui.mainClock.advanceTimeByFrame()
                ui.waitForIdle()
                Thread.sleep(20)
            }
            ui.onNodeWithTag("toolbar-popover").assertExists()
            TestSnapshots.capture(ui, "0901-api-menu-opening")
            ui.mainClock.advanceTimeBy(600)
            TestSnapshots.capture(ui, "0901-api-menu-open")
            val opening =
                BitmapFactory.decodeFile(
                    File(ui.activity.filesDir, "v060-0901-api-menu-opening.png").path,
                )
            val opened =
                BitmapFactory.decodeFile(
                    File(ui.activity.filesDir, "v060-0901-api-menu-open.png").path,
                )
            var changed = 0
            for (y in 0 until opened.height step 3) for (x in 0 until opened.width step 3) {
                if (opening.getPixel(x, y) != opened.getPixel(x, y)) changed++
            }
            opening.recycle()
            opened.recycle()
            assertTrue("Opening must contain animated frames, changed=$changed", changed > 100)
            ui.onNodeWithText(SEARCH_TAG).performClick()
            repeat(6) {
                ui.mainClock.advanceTimeByFrame()
                ui.waitForIdle()
                Thread.sleep(20)
            }
            // Returning panes deliberately remove hit targets, but retain their window
            // until the glass reaches its source.
            assertTrue(
                android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                    it.javaClass.name.contains("PopupLayout") && it.isAttachedToWindow
                },
            )
            TestSnapshots.capture(ui, "0901-api-menu-return")
            ui.mainClock.advanceTimeBy(600)
            ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun usageRanksKeepBothSourcesAndOpenTheChosenConversation() {
        var chosen = ""
        screen {
            SettingsPageLayout("用量数据", {}) { top ->
                Column(
                    Modifier.fillMaxSize().padding(top = top + 12.dp, start = 16.dp, end = 16.dp),
                ) {
                    UsageRanking(
                        listOf(
                            UsageRankEntry("同名会话", "Work", 32000) { chosen = "work" },
                            UsageRankEntry("同名会话", "Chat", 64000) { chosen = "chat" },
                        ),
                        "11/19 – 11/25",
                    )
                }
            }
        }
        ui.onNodeWithTag("usage-rank-0").assertTextContains("Chat · 64,000 tokens")
        ui.onNodeWithTag("usage-rank-1").assertTextContains("Work · 32,000 tokens")
        TestSnapshots.capture(ui, "0901-usage-ranking")
        ui.onNodeWithTag("usage-rank-0").performClick()
        assertEquals("chat", chosen)
        ui.onNodeWithTag("usage-rank-1").performClick()
        assertEquals("work", chosen)
    }
}

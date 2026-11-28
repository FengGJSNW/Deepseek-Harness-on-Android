package dev.deepseek.mobile

import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DrawerExperienceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun ready() {
        ui.waitUntil(30000) { AssistantState.ready && DshaFonts.ready }
        ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
        }
        ui.waitForIdle()
    }

    private fun closeDrawer() {
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
    }

    @Test
    fun embeddedDashboardOpensTheHostDrawerFromItsTitle() {
        ready()
        ui.waitUntil(30_000) { ui.runOnUiThread { com.follow.clash.EmbeddedEngine.isPrepared } }
        assertNull(ui.activity.flClashHost)
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithText("Clash").performClick()
        ui.onNodeWithTag("flclash-pane").assertIsDisplayed()
        assertTrue(MainActivity.inForeground)
        val pane = ui.onNodeWithTag("conversation-card")
        val startingLeft = pane.fetchSemanticsNode().boundsInRoot.left
        ui.waitUntil(30_000) { ui.activity.flClashHost != null }
        val engine = ui.activity.flClashHost!!.engine
        val automation =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        val info = automation.serviceInfo
        val previous = info.flags
        try {
            info.flags =
                info.flags or
                    android.accessibilityservice.AccessibilityServiceInfo
                        .FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = info
            var button: android.view.accessibility.AccessibilityNodeInfo? = null
            val observed = mutableSetOf<String>()
            try {
                ui.waitUntil(30_000) {
                    val nodes = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
                    automation.windows.mapNotNullTo(nodes) { it.root }
                    while (nodes.isNotEmpty() && button == null) {
                        val node = nodes.removeFirst()
                        listOfNotNull(node.text, node.contentDescription).forEach {
                            observed.add(it.toString().take(90))
                        }
                        if (node.isClickable && node.contentDescription?.contains("会话列表") == true)
                            button = node
                        else
                            for (index in 0 until node.childCount) node
                                .getChild(index)
                                ?.let(nodes::addLast)
                    }
                    button != null
                }
            } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
                TestSnapshots.capture(ui, "flclash-header-missing")
                throw AssertionError("Missing FlClash drawer button: $observed", failure)
            }
            val hitBounds = android.graphics.Rect().also { button!!.getBoundsInScreen(it) }
            ui.runOnUiThread {
                val view = ui.activity.flClashHost!!.view
                val origin = IntArray(2)
                view.getLocationInWindow(origin)
                val top =
                    view.rootWindowInsets
                        .getInsets(
                            android.view.WindowInsets.Type.statusBars() or
                                android.view.WindowInsets.Type.displayCutout(),
                        )
                        .top
                assertEquals("The Flutter surface must extend behind the status bar", 0, origin[1])
                assertTrue(
                    "The drawer button must stay below the safe inset ($hitBounds, $top)",
                    hitBounds.top >= top - 1,
                )
            }
            fun dashboardIsPainted(): Boolean {
                val frame = TestSnapshots.copy(ui, ui.activity.window)
                try {
                    var dark = 0
                    var light = 0
                    for (y in frame.height / 8 until frame.height * 7 / 8 step 5) {
                        for (x in 0 until frame.width step 5) {
                            val red = android.graphics.Color.red(frame.getPixel(x, y))
                            if (red < 120) dark++
                            if (red > 190) light++
                        }
                    }
                    return dark > 120 && light > 120
                } finally {
                    frame.recycle()
                }
            }
            ui.waitUntil(15_000) { dashboardIsPainted() }
            fun findLabel(names: Set<String>, bottom: Boolean): android.graphics.Rect? {
                val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
                automation.windows.mapNotNullTo(queue) { it.root }
                while (queue.isNotEmpty()) {
                    val node = queue.removeFirst()
                    val values =
                        listOfNotNull(node.text, node.contentDescription).flatMap {
                            it.toString().lines().map(String::trim)
                        }
                    if (values.any { it in names }) {
                        val rect = android.graphics.Rect().also(node::getBoundsInScreen)
                        if (
                            !rect.isEmpty &&
                                (rect.centerY() >
                                    ui.activity.resources.displayMetrics.heightPixels / 2) == bottom
                        )
                            return rect
                    }
                    for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
                }
                return null
            }
            fun tapScreen(x: Int, y: Int) {
                val now = android.os.SystemClock.uptimeMillis()
                for (action in
                    listOf(
                        android.view.MotionEvent.ACTION_DOWN,
                        android.view.MotionEvent.ACTION_UP,
                    )) {
                    val event =
                        android.view.MotionEvent.obtain(
                            now,
                            now + action * 30L,
                            action,
                            x.toFloat(),
                            y.toFloat(),
                            0,
                        )
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    automation.injectInputEvent(event, true)
                    event.recycle()
                }
            }
            for (labels in
                listOf(
                    setOf("代理", "Proxies"),
                    setOf("配置", "配置文件", "Profiles"),
                    setOf("工具", "Tools"),
                    setOf("仪表盘", "Dashboard"),
                )) {
                ui.waitUntil(10000) { findLabel(labels, true) != null }
                val tab = findLabel(labels, true)!!
                tapScreen(tab.centerX(), tab.centerY())
                ui.waitUntil(10000) {
                    val title = findLabel(labels, false)
                    val drawer = findLabel(setOf("会话列表"), false)
                    title != null &&
                        drawer != null &&
                        title.left > drawer.right &&
                        kotlin.math.abs(drawer.centerY() - hitBounds.centerY()) <= 2
                }
            }
            TestSnapshots.capture(ui, "flclash-host-pane")
            tapScreen(hitBounds.centerX(), hitBounds.centerY())
            ui.waitUntil(15_000) {
                ui.onAllNodesWithTag("session-drawer").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(MainActivity.inForeground)
            ui.onNodeWithText("用量信息").assertIsDisplayed()
            ui.waitUntil(5_000) {
                pane.fetchSemanticsNode().boundsInRoot.left > startingLeft + 100f
            }
            TestSnapshots.capture(ui, "flclash-host-drawer")
            closeDrawer()
            ui.waitUntil(5_000) {
                kotlin.math.abs(pane.fetchSemanticsNode().boundsInRoot.left - startingLeft) < 2f
            }
            ui.waitUntil(15_000) { dashboardIsPainted() }
            assertSame(engine, ui.activity.flClashHost!!.engine)
        } finally {
            info.flags = previous
            automation.serviceInfo = info
        }
    }

    @Test
    fun personalDataAndDashboardUseTheConversationDrawer() {
        ready()
        ui.onNodeWithTag("context-usage-toggle").performClick()
        ui.onNodeWithText("项目请求次数").assertExists()
        ui.onNodeWithContentDescription("展开仪表盘").assertDoesNotExist()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithText("内置浏览器").assertDoesNotExist()
        ui.onNodeWithText("用量信息").performClick()
        ui.onNodeWithText("累计 Token 数").assertIsDisplayed()
        ui.onNodeWithText("30 天").performScrollTo().performClick()
        ui.onNodeWithText("按模型").performClick()
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithTag("session-drawer").assertIsDisplayed()
        closeDrawer()
        ui.onNodeWithText("用量历史记录").assertExists()
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithContentDescription("设置").performClick()
        ui.onNodeWithText("模型与连接").performScrollTo().performClick()
        ui.onNodeWithText("添加连接").performClick()
        ui.onNodeWithText("模型供应商").performClick()
        ui.onNodeWithText("ChatGPT · OpenAI").performClick()
        ui.onNodeWithContentDescription("连接名称").performTextInput("QA")
        ui.onNodeWithContentDescription("API Key").performTextInput("sample")
        ui.onNodeWithText("接口地址").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("保存").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun searchSurvivesReopenAndHiddenDrawerHasNoActions() {
        ready()
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithText("搜索对话").performTextInput("ux-retained-query")
        closeDrawer()
        ui.onNodeWithTag("session-drawer").assertDoesNotExist()
        ui.onNodeWithContentDescription("设置").assertDoesNotExist()
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithText("ux-retained-query").assertIsDisplayed()
        ui.onNodeWithText("ux-retained-query").performTextClearance()
        ui.onNodeWithContentDescription("设置").performClick()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithTag("session-drawer").assertIsDisplayed()
        closeDrawer()
        ui.onNodeWithContentDescription("会话列表").assertIsDisplayed()
    }

    @Test
    fun changingSessionsWhileDrawerIsHiddenOrVisibleKeepsSortingSafe() {
        ready()
        val fixtures = List(40) { Conversation("sort-${System.nanoTime()}-$it", "Sort $it") }
        try {
            repeat(12) { round ->
                ui.runOnUiThread {
                    AssistantState.sessions.addAll(fixtures)
                    fixtures.forEachIndexed { index, c -> c.updatedAt = round * 1000L + index }
                }
                ui.onNodeWithContentDescription("会话列表").performClick()
                ui.onNodeWithTag("session-drawer").assertIsDisplayed()
                ui.runOnUiThread {
                    fixtures.forEachIndexed { index, c -> c.updatedAt = round * 1000L - index }
                    AssistantState.sessions.removeAll(fixtures.toSet())
                }
                ui.waitForIdle()
                closeDrawer()
            }
        } finally {
            ui.runOnUiThread { AssistantState.sessions.removeAll(fixtures.toSet()) }
        }
    }

    @Test
    fun repeatedDrawerTransitionsRecordFrameCost() {
        ready()
        val original = AssistantState.selectedId
        val pet = AssistantState.petEnabled
        val sessions = mutableListOf<Conversation>()
        val phase = AtomicReference("")
        val opening = Collections.synchronizedList(mutableListOf<LongArray>())
        val closing = Collections.synchronizedList(mutableListOf<LongArray>())
        val thread = HandlerThread("drawer-frame-metrics").apply { start() }
        val listener =
            android.view.Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
                val frames =
                    when (phase.get()) {
                        "open" -> opening
                        "close" -> closing
                        else -> return@OnFrameMetricsAvailableListener
                    }
                if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L)
                    frames.add(
                        longArrayOf(
                            metrics.getMetric(FrameMetrics.TOTAL_DURATION),
                            metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION),
                            metrics.getMetric(FrameMetrics.DRAW_DURATION),
                            metrics.getMetric(FrameMetrics.GPU_DURATION),
                        ),
                    )
            }
        try {
            ui.runOnUiThread {
                AssistantState.petEnabled = false
                repeat(80) { index ->
                    sessions.add(Conversation("ux-$index-${System.nanoTime()}", "体验测试 $index"))
                }
                AssistantState.sessions.addAll(sessions)
                AssistantState.selectedId = sessions.first().id
                repeat(60) { index ->
                    sessions
                        .first()
                        .messages
                        .add(
                            ChatEntry(
                                if (index % 2 == 0) "user" else "assistant",
                                "本地测试消息 $index：**侧栏切换**保持正文布局稳定。\n\n正文示例。",
                            ),
                        )
                }
            }
            ui.waitForIdle()
            ui.runOnUiThread {
                ui.activity.window.addOnFrameMetricsAvailableListener(
                    listener,
                    Handler(thread.looper),
                )
            }
            repeat(8) {
                phase.set("open")
                ui.onNodeWithContentDescription("会话列表").performClick()
                Thread.sleep(650)
                phase.set("")
                ui.onNodeWithTag("session-drawer").assertIsDisplayed()
                phase.set("close")
                closeDrawer()
                Thread.sleep(650)
                phase.set("")
            }
            fun summarize(frames: MutableList<LongArray>): JSONObject {
                val sample = synchronized(frames) { frames.toList() }
                val values = sample.map { it[0] / 1_000_000.0 }.sorted()
                assertTrue("FrameMetrics must produce samples", values.isNotEmpty())
                return JSONObject()
                    .put("frames", values.size)
                    .put("over16ms", values.count { it > 16.67 })
                    .put("over32ms", values.count { it > 33.33 })
                    .put("p50ms", values[values.size / 2])
                    .put("p95ms", values[(values.size * .95).toInt()])
                    .put("maxMs", values.last())
                    .put("layoutMeanMs", sample.map { it[1] / 1_000_000.0 }.average())
                    .put("drawMeanMs", sample.map { it[2] / 1_000_000.0 }.average())
                    .put(
                        "gpuMeanMs",
                        sample
                            .filter { it[3] >= 0 }
                            .map { it[3] / 1_000_000.0 }
                            .takeIf { it.isNotEmpty() }
                            ?.average(),
                    )
                    .put("samplesMs", JSONArray(values))
            }
            val result =
                JSONObject()
                    .put(
                        "version",
                        ui.activity.packageManager
                            .getPackageInfo(ui.activity.packageName, 0)
                            .versionName,
                    )
                    .put("opening", summarize(opening))
                    .put("closing", summarize(closing))
            java.io
                .File(ui.activity.filesDir, "drawer-performance.json")
                .writeText(result.toString(2))
        } finally {
            ui.runOnUiThread {
                ui.activity.window.removeOnFrameMetricsAvailableListener(listener)
                AssistantState.sessions.removeAll(sessions.toSet())
                AssistantState.selectedId = original
                AssistantState.petEnabled = pet
                AssistantState.persist()
            }
            thread.quitSafely()
        }
    }
}

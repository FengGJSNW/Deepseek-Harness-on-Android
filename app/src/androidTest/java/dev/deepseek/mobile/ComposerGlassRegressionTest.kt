package dev.deepseek.mobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Pending device regressions: uses a dedicated emulator, no user session or real request. */
class ComposerGlassRegressionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun emulatorOnly() {
        assumeTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        ui.waitUntil(30000) { AssistantState.ready }
    }

    private fun tap(point: Offset) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val time = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, point.x, point.y, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue(automation.injectInputEvent(down, true))
        } finally {
            down.recycle()
        }
        SystemClock.sleep(20)
        val up =
            MotionEvent.obtain(
                time,
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_UP,
                point.x,
                point.y,
                0,
            )
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue(automation.injectInputEvent(up, true))
        } finally {
            up.recycle()
        }
        ui.waitForIdle()
    }

    private fun mainWindowOffset(): Offset {
        val screen = IntArray(2)
        val window = IntArray(2)
        ui.runOnUiThread {
            ui.activity.window.decorView.getLocationOnScreen(screen)
            ui.activity.window.decorView.getLocationInWindow(window)
        }
        return Offset((screen[0] - window[0]).toFloat(), (screen[1] - window[1]).toFloat())
    }

    private var openSource: String? = null
    private lateinit var menuRegistry: MenuOverlayRegistry

    private fun displayedTag(tag: String): SemanticsNodeInteraction? {
        val nodes = ui.onAllNodesWithTag(tag, useUnmergedTree = true)
        return nodes
            .fetchSemanticsNodes()
            .indices
            .firstOrNull { nodes[it].isDisplayed() }
            ?.let { nodes[it] }
    }

    private fun awaitMenu(open: Boolean) {
        val started = SystemClock.uptimeMillis()
        ui.waitUntil(5000) {
            val nodes = ui.onAllNodesWithTag("toolbar-popover")
            val count = nodes.fetchSemanticsNodes().size
            if (open) {
                // Custom frame clocks animate the optical clip after semantics first appear.
                // Wait for both the old pane's return and the new pane's opening flight.
                count == 1 &&
                    nodes[0].isDisplayed() &&
                    SystemClock.uptimeMillis() - started >=
                        (PrismPopupMotion.RETURN_SECONDS * 1000).toLong() + 64L
            } else count == 0
        }
    }

    private fun tapTag(tag: String) {
        if (
            tag in
                setOf(
                    "toolbar-Paperclip",
                    "toolbar-Access",
                    "toolbar-Terminal",
                    "composer-preview-toggle",
                ) && displayedTag(tag) == null
        ) {
            ui.onNodeWithTag("toolbox").performClick()
        }
        // Retained pages may contain unplaced copies. Target the visible source only,
        // after the real Android layout/IME and the tool shelf have stopped moving.
        var before: androidx.compose.ui.geometry.Rect? = null
        var stableSince = SystemClock.uptimeMillis()
        ui.waitUntil(5000) {
            val rect = displayedTag(tag)?.fetchSemanticsNode()?.boundsInWindow
            val now = SystemClock.uptimeMillis()
            if (rect == null || rect != before) {
                before = rect
                stableSince = now
                false
            } else now - stableSince >= 140
        }
        val wasOpen = displayedTag("toolbar-popover") != null
        val shouldOpen = !wasOpen || openSource != tag
        tap(checkNotNull(before).center + mainWindowOffset())
        if (tag == "message-input") ui.awaitStableComposerTarget("message-input")
        else if (tag == "composer-preview-toggle") {
            awaitMenu(false)
            openSource = null
        } else if (
            tag == "whale-menu-trigger" || tag == "model-control" || tag.startsWith("toolbar-")
        ) {
            awaitMenu(shouldOpen)
            openSource = if (shouldOpen) tag else null
        }
    }

    private fun snapshot(name: String): Bitmap {
        TestSnapshots.capture(ui, name)
        return BitmapFactory.decodeFile(File(ui.activity.filesDir, "v060-$name.png").path)
    }

    @Test
    fun conversationMenusFitTheirLabelsAndKeepTheAttachmentLayout() {
        emulatorOnly()
        ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
        }
        ui.waitForIdle()
        fun checkWidth(tag: String, expected: Int) {
            val rect = ui.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
            val width = with(ui.density) { expected.dp.toPx() }
            assertTrue(
                "Visible menu width ${rect.width}, expected at most $width",
                rect.width in (width * .85f)..(width + 2f),
            )
        }
        fun checkLeadingIconSpace(title: String, detail: String? = null) {
            val inMenu =
                hasAnyAncestor(hasTestTag("toolbar-popover") or hasTestTag("workspace-quick-menu"))
            val option = hasText(title) and inMenu
            val row = ui.onNode(option).assertHasClickAction().getUnclippedBoundsInRoot()
            val label = ui.onNode(option, useUnmergedTree = true).getUnclippedBoundsInRoot()
            // Row inset, 20 dp icon and 8 dp gap. A trailing icon leaves only the row inset.
            assertEquals(title, 38f, (label.left - row.left).value, 1f)
            if (detail != null) {
                val subtitle =
                    ui.onNode(hasText(detail) and inMenu, useUnmergedTree = true)
                        .getUnclippedBoundsInRoot()
                assertEquals(detail, label.left.value, subtitle.left.value, 1f)
            }
        }
        tapTag("toolbar-Paperclip")
        checkWidth("toolbar-popover", 270)
        checkLeadingIconSpace("图片", "最多 4 张")
        checkLeadingIconSpace("文件与文档", "PDF、Office、文本等 · 最多 32MB")
        tapTag("toolbar-Paperclip")
        tapTag("toolbar-Access")
        checkWidth("toolbar-popover", 218)
        for (mode in listOf("none", "ask", "auto", "full")) checkLeadingIconSpace(accessTitle(mode))
        ui.onNodeWithText(accessTitle(AssistantState.current.access)).assertIsSelected()
        TestSnapshots.capture(ui, "compact-access-menu")
        tapTag("toolbar-Access")
        tapTag("toolbar-Terminal")
        checkWidth("toolbar-popover", 212)
        val headingLayouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        ui.onNodeWithText("终端环境", useUnmergedTree = true).performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult,
        ) {
            it(headingLayouts)
        }
        assertEquals(
            "The terminal header must fit beside the Sandbox switch",
            1,
            headingLayouts.single().lineCount,
        )
        // The IME can make this menu scroll. Compare its actual text layout before scrolling;
        // boundsInWindow clips off-screen labels to Rect.Zero and cannot describe their order.
        val phone = ui.onNodeWithText("手机环境", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val root = ui.onNodeWithText("ROOT", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val sandbox =
            ui.onNodeWithText("Sandbox 环境", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "Terminal groups must not overlap: phone=$phone, root=$root, sandbox=$sandbox",
            phone.bottom <= root.top && root.bottom <= sandbox.top,
        )
        for (label in listOf("手机环境", "ROOT", "Sandbox 环境", "Sandbox 终端")) {
            ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
        TestSnapshots.capture(ui, "compact-terminal-menu")
        tapTag("toolbar-Terminal")
        ui.onNodeWithContentDescription("会话列表").performTouchInput { longClick() }
        val quickTitles = listOf("Clash", "沙箱", "修改会话标题")
        val inQuickMenu = hasAnyAncestor(hasTestTag("workspace-quick-menu"))
        var quickBounds: List<androidx.compose.ui.geometry.Rect>? = null
        var quickStableSince = SystemClock.uptimeMillis()
        // This long-press opens a separate Prism clock, outside tapTag's toolbar wait.
        // Inspect the settled rows rather than the still-expanding platter's width.
        ui.waitUntil(5000) {
            val rows = quickTitles.map { ui.onNode(hasText(it) and inQuickMenu) }
            val bounds =
                if (rows.all { it.isDisplayed() })
                    rows.map { it.fetchSemanticsNode().boundsInWindow }
                else null
            val now = SystemClock.uptimeMillis()
            if (bounds == null || bounds != quickBounds) {
                quickBounds = bounds
                quickStableSince = now
                false
            } else now - quickStableSince >= 140
        }
        checkWidth("workspace-quick-menu", 180)
        for (title in quickTitles) checkLeadingIconSpace(title)
        TestSnapshots.capture(ui, "compact-navigation-menu")
    }

    @Test
    fun dashboardRingTracksAreEquallyThickWithASmallVisibleGap() {
        emulatorOnly()
        ui.runOnUiThread {
            ui.activity.setContent {
                MenuOverlayHost {
                    val registry = checkNotNull(LocalMenuOverlay.current)
                    SideEffect { menuRegistry = registry }

                    Box(
                        Modifier.fillMaxSize().background(Color.White),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.testTag("ring-sample")) { UsageRings(null, 100.dp) }
                    }
                }
            }
        }
        val rect = ui.onNodeWithTag("ring-sample").fetchSemanticsNode().boundsInWindow
        val frame = TestSnapshots.copy(ui, ui.activity.window)
        try {
            fun band(red: Int, green: Int): List<Int> =
                (rect.top.toInt() until rect.center.y.toInt()).filter { y ->
                    val pixel = frame.getPixel(rect.center.x.toInt(), y)
                    kotlin.math.abs(android.graphics.Color.red(pixel) - red) <= 1 &&
                        kotlin.math.abs(android.graphics.Color.green(pixel) - green) <= 1
                }
            val outer = band(217, 221)
            val inner = band(228, 232)
            for (track in listOf(outer, inner)) {
                assertEquals(.105f * rect.width, track.size.toFloat(), 2f)
            }
            assertEquals(.024f * rect.width, (inner.first() - outer.last() - 1).toFloat(), 2f)
        } finally {
            frame.recycle()
        }
    }

    @Test
    fun heldOpeningFingerEntersSubmenuAndSelectsAChild() {
        emulatorOnly()
        var parent by mutableStateOf(false)
        var child by mutableStateOf(false)
        var selected = 0
        var submenuPoint = { Offset.Zero }
        var choicePoint = { Offset.Zero }
        var choiceBounds = { androidx.compose.ui.geometry.Rect.Zero }
        ui.runOnUiThread {
            ui.activity.setContent {
                MenuOverlayHost {
                    val registry = checkNotNull(LocalMenuOverlay.current)
                    SideEffect { menuRegistry = registry }

                    Box(
                        Modifier.fillMaxSize().padding(top = 80.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        LiquidMenuAnchor(
                            parent,
                            { parent = false },
                            placement = MenuPlacement.BelowControl,
                            openOnPress = { parent = true },
                            anchor = { Text("打开", Modifier.size(48.dp).testTag("carry-anchor")) },
                        ) {
                            LiquidMenuAnchor(
                                child,
                                { child = false },
                                openSubmenu = { child = true },
                                anchor = {
                                    Box(
                                        Modifier.onGloballyPositioned { coords ->
                                            submenuPoint = {
                                                coords.localToScreen(
                                                    Offset(
                                                        coords.size.width * .75f,
                                                        coords.size.height / 2f,
                                                    ),
                                                )
                                            }
                                        },
                                    ) {
                                        GlassMenuRow(AppIcons.MoreHoriz, "更多") { child = true }
                                    }
                                },
                            ) {
                                Box(
                                    Modifier.onGloballyPositioned { coords ->
                                        choiceBounds = {
                                            androidx.compose.ui.geometry.Rect(
                                                coords.localToScreen(Offset.Zero),
                                                coords.localToScreen(
                                                    Offset(
                                                        coords.size.width.toFloat(),
                                                        coords.size.height.toFloat(),
                                                    ),
                                                ),
                                            )
                                        }
                                        choicePoint = {
                                            coords.localToScreen(
                                                Offset(
                                                    coords.size.width / 2f,
                                                    coords.size.height / 2f,
                                                ),
                                            )
                                        }
                                    },
                                ) {
                                    GlassMenuRow(AppIcons.Check, "选中") { selected++ }
                                }
                            }
                        }
                    }
                }
            }
        }
        val button =
            ui.onNodeWithTag("carry-anchor").fetchSemanticsNode().boundsInWindow.center +
                mainWindowOffset()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, point: Offset) {
            val event =
                MotionEvent.obtain(
                    downTime,
                    SystemClock.uptimeMillis(),
                    action,
                    point.x,
                    point.y,
                    0,
                )
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue(automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, button)
        var released = false
        try {
            ui.onNodeWithText("更多").assertIsDisplayed()
            ui.mainClock.advanceTimeBy(550)
            ui.waitForIdle()
            send(MotionEvent.ACTION_MOVE, ui.runOnIdle { submenuPoint() })
            ui.waitUntil(5000) { child }
            ui.mainClock.advanceTimeBy(500)
            ui.waitForIdle()
            val choice = ui.runOnIdle { choicePoint() }
            send(MotionEvent.ACTION_MOVE, choice)
            ui.waitForIdle()
            val hovered = snapshot("held-rounded-menu-choice")
            try {
                val rect = ui.runOnUiThread { choiceBounds() }.translate(-mainWindowOffset())
                val pad = with(ui.density) { 2.dp.toPx() }
                fun pixel(x: Float, y: Float) = hovered.getPixel(x.toInt(), y.toInt())
                val fill = android.graphics.Color.rgb(244, 247, 254)
                assertEquals("Row highlight", fill, pixel(rect.center.x, rect.top + pad))
                for (x in listOf(rect.left + pad, rect.right - pad)) {
                    for (y in listOf(rect.top + pad, rect.bottom - pad)) {
                        assertNotEquals("Rounded hover corner", fill, pixel(x, y))
                    }
                }
            } finally {
                hovered.recycle()
            }
            send(MotionEvent.ACTION_UP, choice)
            released = true
            ui.runOnIdle { assertEquals(1, selected) }
        } finally {
            if (!released) runCatching { send(MotionEvent.ACTION_CANCEL, button) }
        }
    }

    @Test
    fun tapOriginalButtonDuringReturnReopensTheSameWindow() {
        emulatorOnly()
        var expanded by mutableStateOf(false)
        var opens = 0
        // Bind this fixture to the rule's recomposer and clock explicitly. Reusing the
        // Activity's existing ComposeView does not install that parent composition context.
        ui.runOnUiThread {
            ui.activity.findViewById<android.view.ViewGroup>(android.R.id.content).removeAllViews()
        }
        ui.setContent {
            MenuOverlayHost {
                val registry = checkNotNull(LocalMenuOverlay.current)
                SideEffect { menuRegistry = registry }
                Box(
                    Modifier.fillMaxSize().safeDrawingPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    ToolbarMenuAnchor(
                        expanded,
                        { expanded = false },
                        220.dp,
                        openOnPress = {
                            opens++
                            expanded = true
                        },
                        anchor = { Text("菜单", Modifier.size(48.dp).testTag("retap-origin")) },
                    ) {
                        Spacer(Modifier.fillMaxWidth().height(120.dp))
                    }
                }
            }
        }
        ui.onNodeWithTag("retap-origin").assertIsDisplayed()
        val button = ui.onNodeWithTag("retap-origin").fetchSemanticsNode().boundsInRoot.center
        fun tapInScene(point: Offset) {
            ui.onRoot().performTouchInput { click(point) }
            // Start the LaunchedEffect for the new direction before advancing its flight.
            ui.mainClock.advanceTimeByFrame()
            ui.waitForIdle()
        }
        ui.mainClock.autoAdvance = false
        try {
            tapInScene(button)
            ui.mainClock.advanceTimeBy(144)
            ui.waitForIdle()
            val entry = ui.runOnUiThread { menuRegistry.entries.single() }
            repeat(6) { turn ->
                tapInScene(button + Offset(0f, with(ui.density) { 92.dp.toPx() }))
                ui.mainClock.advanceTimeBy(if (turn % 2 == 0) 80 else 160)
                ui.runOnIdle {
                    assertFalse(expanded)
                    assertSame(
                        "return $turn must still be in flight",
                        entry,
                        menuRegistry.entries.single(),
                    )
                }
                tapInScene(button)
                ui.mainClock.advanceTimeBy(144)
                ui.runOnIdle {
                    assertTrue(expanded)
                    assertSame(
                        "reopening $turn must reverse the same entry",
                        entry,
                        menuRegistry.entries.single(),
                    )
                }
            }
            ui.mainClock.advanceTimeBy(1000)
            ui.runOnIdle { assertEquals(7, opens) }
            ui.onNodeWithTag("toolbar-popover").assertIsDisplayed()
            assertSame(entry, ui.runOnUiThread { menuRegistry.entries.single() })
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun sandboxSubmenuCanCloseWithoutDismissingTerminalOrDraft() {
        emulatorOnly()
        val conversation = Conversation().apply { draft = "保留键盘中的输入" }
        ui.runOnUiThread {
            ui.activity.setContent {
                MenuOverlayHost {
                    val registry = checkNotNull(LocalMenuOverlay.current)
                    SideEffect { menuRegistry = registry }

                    MaterialTheme {
                        FontEnvironment {
                            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                                Column(Modifier.align(Alignment.BottomCenter)) {
                                    Composer(conversation) {}
                                }
                            }
                        }
                    }
                }
            }
        }
        tapTag("message-input")
        tapTag("toolbar-Terminal")
        // The opening platter can reveal part of its body before the header is on screen.
        // Wait for the actual label and switch to be visible at their settled hit coordinates.
        var before: androidx.compose.ui.geometry.Rect? = null
        var stableSince = SystemClock.uptimeMillis()
        ui.waitUntil(5000) {
            val label = ui.onNodeWithText("手机环境")
            val control = ui.onNodeWithTag("sandbox-switch")
            val visible = label.isDisplayed() && control.isDisplayed()
            val rect = if (visible) control.fetchSemanticsNode().boundsInWindow else null
            val now = SystemClock.uptimeMillis()
            if (rect == null || rect != before) {
                before = rect
                stableSince = now
                false
            } else now - stableSince >= 140
        }
        val menu = ui.onNodeWithTag("toolbar-popover").fetchSemanticsNode().boundsInWindow
        val shell = ui.onNodeWithText("Shell", useUnmergedTree = true)
        ui.onNodeWithText("手机环境").assertIsDisplayed()
        ui.onNodeWithText("Sandbox 环境").assertExists()
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        shell.performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult,
        ) {
            it(layouts)
        }
        assertEquals(1, layouts.single().lineCount)
        assertFalse(
            "Show the complete Shell label and permission state",
            layouts.single().isLineEllipsized(0),
        )
        with(ui.density) {
            assertTrue(
                "Terminal menu width was ${menu.width.toDp()}",
                menu.width <= 215.dp.toPx() * fontScale.coerceAtLeast(1f),
            )
        }
        val switch =
            ui.onNodeWithTag("sandbox-switch").fetchSemanticsNode().boundsInWindow.center +
                mainWindowOffset()
        tap(switch)
        ui.waitUntil(5000) { ui.onNodeWithTag("sandbox-picker").isDisplayed() }
        ui.onNodeWithTag("sandbox-picker").assertIsDisplayed()
        tap(switch)
        ui.waitUntil(5000) {
            ui.onAllNodesWithTag("sandbox-picker").fetchSemanticsNodes().isEmpty()
        }
        ui.onNodeWithTag("sandbox-picker").assertDoesNotExist()
        ui.onNodeWithTag("toolbar-popover").assertIsDisplayed()
        ui.onNodeWithTag("message-input").assertIsFocused()
        assertEquals("保留键盘中的输入", conversation.draft)
        tapTag("toolbar-Terminal")
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
    }

    @Test
    fun eachComposerControlTogglesItsMenuWithoutLosingTheDraftOrKeyboardFocus() {
        emulatorOnly()
        val conversation = Conversation().apply { draft = "**保持输入**" }
        var sends = 0
        ui.runOnUiThread {
            ui.activity.setContent {
                MenuOverlayHost {
                    val registry = checkNotNull(LocalMenuOverlay.current)
                    SideEffect { menuRegistry = registry }

                    MaterialTheme {
                        FontEnvironment {
                            Box(
                                Modifier.fillMaxSize()
                                    .safeDrawingPadding()
                                    .imePadding()
                                    .testTag("menu-test-root"),
                            ) {
                                Column(Modifier.align(Alignment.BottomCenter)) {
                                    Composer(conversation) { sends++ }
                                }
                            }
                        }
                    }
                }
            }
        }
        tapTag("message-input")
        val draft = conversation.draft
        for (tag in
            listOf(
                "toolbar-Paperclip",
                "toolbar-Access",
                "toolbar-Terminal",
                "model-control",
            )) {
            tapTag(tag)
            ui.onNodeWithTag("toolbar-popover").assertIsDisplayed()
            ui.onNodeWithTag("message-input").assertIsFocused()
            tapTag(tag)
            ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
            ui.onNodeWithTag("message-input").assertIsFocused()
        }
        // Switching control, Back, and outside taps still dismiss the appropriate pane.
        tapTag("toolbar-Paperclip")
        tapTag("composer-preview-toggle")
        ui.onNodeWithTag("composer-preview-toggle").assertIsOn()
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
        ui.onNodeWithTag("message-input").assertIsFocused()
        tapTag("composer-preview-toggle")
        ui.onNodeWithTag("composer-preview-toggle").assertIsOff()
        tapTag("toolbar-Paperclip")
        tapTag("toolbar-Access")
        ui.onAllNodesWithTag("toolbar-popover").assertCountEquals(1)
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        awaitMenu(false)
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
        tapTag("toolbar-Paperclip")
        val page = ui.onNodeWithTag("menu-test-root").fetchSemanticsNode().boundsInWindow
        tap(Offset(page.left + 2f, page.top + 20f) + mainWindowOffset())
        awaitMenu(false)
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
        assertEquals(draft, conversation.draft)
        assertEquals(0, sends)
    }

    @Test
    fun menuSamplesTheActualWhaleLayerAndRefreshesWhenItDisappears() {
        emulatorOnly()
        var visible by mutableStateOf(true)
        var expanded by mutableStateOf(false)
        ui.runOnUiThread {
            ui.activity.setContent {
                MenuOverlayHost {
                    val registry = checkNotNull(LocalMenuOverlay.current)
                    SideEffect { menuRegistry = registry }

                    MaterialTheme {
                        GlassWindowContent {
                            val owner = LocalView.current
                            val layer = rememberGraphicsLayer()
                            val source = remember(layer, owner) { ChatBackdrop(layer, owner) }
                            ConversationLayout(
                                Modifier.fillMaxSize().safeDrawingPadding().background(Color.White),
                                backdrop = source,
                                composer = {
                                    Box(Modifier.fillMaxWidth().height(140.dp)) {
                                        ToolbarMenuAnchor(
                                            expanded,
                                            { expanded = false },
                                            width = 300.dp,
                                            modifier =
                                                Modifier.align(Alignment.BottomEnd).padding(16.dp),
                                            anchor = {
                                                DshaIconButton(
                                                    "打开测试菜单",
                                                    { expanded = !expanded },
                                                    modifier =
                                                        Modifier.testTag("whale-menu-trigger"),
                                                ) {}
                                            },
                                        ) {
                                            Spacer(Modifier.fillMaxWidth().height(180.dp))
                                        }
                                    }
                                },
                                companion = {
                                    if (visible)
                                        WhaleDock(
                                            allowBubble = false,
                                            wanderEnabled = false,
                                            idleKey = "glass-regression",
                                        )
                                },
                                header = {},
                            ) {
                                Box(
                                    Modifier.fillMaxSize()
                                        .chatBackdrop(source)
                                        .background(Color.White),
                                )
                            }
                        }
                    }
                }
            }
        }
        tapTag("whale-menu-trigger")
        val pane = ui.onNodeWithTag("toolbar-popover").fetchSemanticsNode().boundsInWindow
        val withWhale = snapshot("085-menu-with-whale")
        ui.runOnUiThread { visible = false }
        val withoutWhale = snapshot("085-menu-without-whale")
        var changed = 0
        val inset = with(ui.density) { 16.dp.toPx() }.toInt()
        for (y in pane.top.toInt() + inset until pane.bottom.toInt() - inset) {
            for (x in pane.left.toInt() + inset until pane.right.toInt() - inset) {
                if (withWhale.getPixel(x, y) != withoutWhale.getPixel(x, y)) changed++
            }
        }
        withWhale.recycle()
        withoutWhale.recycle()
        assertTrue("Whale pixels must contribute inside the popup: $changed", changed > 100)
        tapTag("whale-menu-trigger")
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
    }
}

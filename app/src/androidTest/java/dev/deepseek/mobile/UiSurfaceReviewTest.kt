package dev.deepseek.mobile

import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Screenshots use synthetic content; no production credentials or conversations. */
class UiSurfaceReviewTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun screen(dark: Boolean = false, content: @Composable () -> Unit) {
        ui.waitUntil(40000) { AssistantState.ready && DshaFonts.ready }
        ui.runOnUiThread {
            checkNotNull(MainActivity.current).setContent {
                MaterialTheme(
                    colorScheme =
                        if (dark) darkColorScheme()
                        else androidx.compose.material3.lightColorScheme(),
                ) {
                    CompositionLocalProvider(
                        androidx.compose.material3.LocalContentColor provides
                            MaterialTheme.colorScheme.onSurface,
                    ) {
                        FontEnvironment { GlassWindowContent(content) }
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    @Test
    fun workControlsRetainThePageWhileTheirSourceMovesIntoAndOutOfTheMenu() {
        val c = Conversation(title = "界面验收")
        screen {
            Column(Modifier.fillMaxSize().background(Color.White).navigationBarsPadding()) {
                ConversationTitleBar(
                    "界面验收",
                    "会话列表",
                    {},
                    remember { mutableFloatStateOf(0f) },
                    false,
                    null,
                )
                Spacer(Modifier.weight(1f))
                Text("持续显示的正文", Modifier.padding(24.dp))
                Spacer(Modifier.weight(1f))
                Composer(c) {}
            }
        }
        try {
            ui.mainClock.autoAdvance = false
            for (tag in listOf("context-usage-toggle", "model-control")) {
                ui.onNodeWithTag(tag).performClick()
                var previous = 0L
                for (time in listOf(16L, 64L, 160L, 320L, 640L)) {
                    ui.mainClock.advanceTimeBy(time - previous)
                    previous = time
                    TestSnapshots.capture(ui, "0901-$tag-open-$time")
                    ui.onNodeWithText("持续显示的正文").assertIsDisplayed()
                }
                ui.onNodeWithTag("toolbar-popover").assertIsDisplayed()
                ui.runOnUiThread {
                    checkNotNull(MainActivity.current).onBackPressedDispatcher.onBackPressed()
                }
                previous = 0
                for (time in listOf(16L, 96L, 240L, 640L)) {
                    ui.mainClock.advanceTimeBy(time - previous)
                    previous = time
                    TestSnapshots.capture(ui, "0901-$tag-close-$time")
                }
                ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
                ui.onNodeWithTag(tag).assertIsDisplayed()
            }
            ui.onNodeWithTag("toolbox").performClick()
            ui.mainClock.advanceTimeBy(700)
            TestSnapshots.capture(ui, "0901-toolbox-open")
            ui.onNodeWithTag("toolbox").performClick()
            ui.mainClock.advanceTimeBy(700)
            TestSnapshots.capture(ui, "0901-toolbox-closed")
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun settingsFluidColorsChangeWithinTwoSeconds() {
        val prior = SettingsPreferences.background
        try {
            ui.runOnUiThread { SettingsPreferences.update("background", "流体渐变") }
            ui.mainClock.autoAdvance = false
            screen { SettingsScreen(entry = "main", onCreatePlugin = {}, back = {}) }
            ui.mainClock.advanceTimeBy(600)
            fun samples(): List<Int> {
                val image = TestSnapshots.copy(ui, checkNotNull(MainActivity.current).window)
                val x = (image.width * .025f).toInt()
                val result =
                    ((image.height * .05f).toInt()..(image.height * .30f).toInt() step 12).map {
                        image.getPixel(x, it)
                    }
                image.recycle()
                return result
            }
            TestSnapshots.capture(ui, "52-settings-fluid-0")
            val before = samples()
            ui.mainClock.advanceTimeBy(2000)
            TestSnapshots.capture(ui, "52-settings-fluid-2")
            val after = samples()
            val changes =
                before.indices.map { i ->
                    listOf(0, 8, 16).maxOf { shift ->
                        kotlin.math.abs(
                            ((before[i] shr shift) and 255) - ((after[i] shr shift) and 255),
                        )
                    }
                }
            assertTrue(
                "Fluid colors must visibly change: $changes",
                changes.count { it >= 8 } > changes.size / 2,
            )
            ui.onAllNodesWithText("描述").assertCountEquals(0)
        } finally {
            ui.mainClock.autoAdvance = true
            ui.runOnUiThread { SettingsPreferences.update("background", prior) }
        }
    }

    @Test
    fun materialPreviewMovesUsesIndependentModesAndTypographyPreviewScrollsAway() {
        val prior = ExperienceSettings.liquidGlassEnabled
        try {
            ui.mainClock.autoAdvance = false
            ui.runOnUiThread { ExperienceSettings.liquidGlassEnabled = true }
            screen { SettingsScreen(entry = "glass", onCreatePlugin = {}, back = {}) }
            ui.mainClock.advanceTimeBy(600)
            val area = ui.onNodeWithTag("glass-preview").fetchSemanticsNode().boundsInWindow
            fun pixels(): IntArray {
                val image = TestSnapshots.copy(ui, checkNotNull(MainActivity.current).window)
                val result = mutableListOf<Int>()
                for (y in area.top.toInt() + 12 until area.bottom.toInt() - 12 step 5) for (x in
                    area.left.toInt() + 12 until area.right.toInt() - 12 step 5) result.add(
                    image.getPixel(x, y),
                )
                image.recycle()
                return result.toIntArray()
            }
            TestSnapshots.capture(ui, "0901-glass-moving-0")
            val first = pixels()
            ui.mainClock.advanceTimeBy(2000)
            TestSnapshots.capture(ui, "0901-glass-moving-2")
            val moved = pixels()
            assertTrue(
                "Background must visibly move through the lens",
                first.indices.count { first[it] != moved[it] } > first.size / 3,
            )
            val beforeDrag =
                ui.onNodeWithTag("glass-preview-menu").fetchSemanticsNode().boundsInRoot.top
            ui.onNodeWithTag("glass-preview-menu").performTouchInput {
                swipe(
                    center,
                    center +
                        androidx.compose.ui.geometry.Offset(0f, with(ui.density) { 48.dp.toPx() }),
                )
            }
            ui.mainClock.advanceTimeBy(500)
            assertTrue(
                ui.onNodeWithTag("glass-preview-menu").fetchSemanticsNode().boundsInRoot.top >
                    beforeDrag,
            )
            ui.onNodeWithTag("material-gaussian").performClick()
            ui.mainClock.advanceTimeBy(700)
            ui.onNodeWithTag("glass-clarity").assertDoesNotExist()
            ui.onNodeWithTag("gaussian-blur").assertIsDisplayed()
            TestSnapshots.capture(ui, "0901-glass-gaussian")
            ui.onNodeWithTag("material-liquid").performClick()
            ui.mainClock.advanceTimeBy(700)
            ui.onNodeWithTag("gaussian-blur").assertDoesNotExist()
            ui.onNodeWithTag("glass-clarity").assertIsDisplayed()
            ui.mainClock.autoAdvance = true
            screen { SettingsScreen(entry = "typography", onCreatePlugin = {}, back = {}) }
            ui.onNodeWithTag("font-preview-card").assertIsDisplayed()
            TestSnapshots.capture(ui, "0901-font-top")
            val initialTop =
                ui.onNodeWithTag("font-preview-card").fetchSemanticsNode().positionInRoot.y
            ui.onNodeWithText("字体许可").performScrollTo()
            val scrolledTop =
                ui.onNodeWithTag("font-preview-card").fetchSemanticsNode().positionInRoot.y
            assertTrue(
                "Preview must scroll with the controls",
                scrolledTop < initialTop - with(ui.density) { 150.dp.toPx() },
            )
            ui.onNodeWithTag("font-preview-card").assertIsNotDisplayed()
            TestSnapshots.capture(ui, "0901-font-scrolled")
        } finally {
            ui.mainClock.autoAdvance = true
            ui.runOnUiThread { ExperienceSettings.liquidGlassEnabled = prior }
        }
    }

    @Test
    fun textFieldsUseTheSharedCopyAndPasteToolbar() {
        var text by mutableStateOf("可复制的文字")
        val context = checkNotNull(MainActivity.current)
        ui.runOnUiThread {
            (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText("验收", "来自剪贴板"))
        }
        screen {
            Column(
                Modifier.fillMaxSize().background(Color.White).statusBarsPadding().padding(24.dp),
            ) {
                DshaInputField(
                    "输入",
                    text,
                    { text = it },
                    Modifier.then(Modifier.testTag("review-field")),
                )
            }
        }
        ui.onNodeWithTag("review-field").performTouchInput {
            longClick(centerLeft + androidx.compose.ui.geometry.Offset(35f, 0f))
        }
        ui.waitUntil(5000) { ui.onAllNodesWithText("粘贴").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("复制").assertIsDisplayed()
        ui.onNodeWithText("粘贴").assertIsDisplayed()
        TestSnapshots.capture(ui, "0901-text-toolbar")
        ui.onNodeWithText("粘贴").performClick()
        ui.waitUntil(5000) { text.contains("来自剪贴板") }
    }

    @Test
    fun uploadsAreAboveTheEditorAndAgentImagesWaitForAnExplicitPreview() {
        val context = checkNotNull(MainActivity.current)
        val c = Conversation()
        val bytes =
            java.io
                .ByteArrayOutputStream()
                .also { output ->
                    val image =
                        android.graphics.Bitmap.createBitmap(
                            32,
                            32,
                            android.graphics.Bitmap.Config.ARGB_8888,
                        )
                    image.eraseColor(android.graphics.Color.BLUE)
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
                    image.recycle()
                }
                .toByteArray()
        val store = AttachmentStore(context)
        val info = store.save(bytes.inputStream(), c.id, "验收图片.png", "image/png")
        try {
            c.files.add(info.id)
            FilePreviewState.clear()
            screen {
                Column(Modifier.fillMaxSize().background(Color.White).statusBarsPadding()) {
                    ChatMessage(
                        ChatEntry(
                            "assistant",
                            "![示例图片](dsha://file/${info.id})",
                            files = listOf(info.id),
                        ),
                    )
                    Spacer(Modifier.weight(1f))
                    Composer(c) {}
                }
            }
            ui.waitUntil(5000) {
                ui.onAllNodesWithTag("file-card-${info.id}").fetchSemanticsNodes().isNotEmpty()
            }
            val attachments =
                ui.onNodeWithTag("composer-attachments").fetchSemanticsNode().boundsInRoot
            val editor = ui.onNodeWithTag("message-input").fetchSemanticsNode().boundsInRoot
            assertTrue(attachments.bottom <= editor.top)
            assertTrue(
                ui.onNodeWithTag("file-card-${info.id}").fetchSemanticsNode().boundsInRoot.height <=
                    with(ui.density) { 112.dp.toPx() },
            )
            assertEquals("", FilePreviewState.requested)
            ui.onNodeWithContentDescription("示例图片").assertDoesNotExist()
            TestSnapshots.capture(ui, "0901-attachments-and-generated-file")
            ui.onNodeWithTag("markdown-image-file").performClick()
            assertEquals(info.id, FilePreviewState.requested)
            ui.onNodeWithContentDescription("移除附件：验收图片.png").performClick()
            assertTrue(c.files.isEmpty())
        } finally {
            FilePreviewState.clear()
            store.discardUnpublished(info)
        }
    }

    @Test
    fun relatedSettingsRemainUsableWithLargeTextAndDarkColors() {
        val previousScale = FontSettings.scale
        val page = mutableStateOf("sandbox")
        try {
            ui.runOnUiThread { FontSettings.scale = 1.35f }
            screen(dark = true) {
                key(page.value) {
                    SettingsScreen(entry = page.value, onCreatePlugin = {}, back = {})
                }
            }
            for (target in
                listOf("sandbox", "hooks", "mcp", "skills", "extensions", "glass", "typography")) {
                ui.runOnUiThread { page.value = target }
                ui.waitForIdle()
                TestSnapshots.capture(ui, "0901-dark-large-$target")
                ui.onNodeWithContentDescription("返回").assertIsDisplayed()
            }
        } finally {
            ui.runOnUiThread { FontSettings.scale = previousScale }
        }
    }
}

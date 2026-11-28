package dev.deepseek.mobile

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class StickerLibraryUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun productionSettingsAndRoleSheetKeepLazyGridBoundedAndRefreshAfterEdits() {
        ui.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        SettingsPreferences.load(ui.activity)
        AssistantState.sessions.clear()
        AssistantState.sessions.add(Conversation("sticker-ui"))
        AssistantState.selectedId = "sticker-ui"
        val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val chat = RoleChatClient(ui.activity.applicationContext, hostScope)
        chat.select("local")
        val store = NativeChatService.get(ui.activity).store
        val (role, firstId) =
            runBlocking(Dispatchers.IO) {
                store.tx {
                    val template =
                        store.edit("template", chatJson("name" to "表情回归人格")).getString("id")
                    val role =
                        store
                            .edit("role", chatJson("name" to "表情回归角色", "template" to template))
                            .getString("id")
                    var firstId = ""
                    repeat(48) { index ->
                        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
                        val bytes =
                            try {
                                bitmap.eraseColor(0xff000000.toInt() or (index * 12345))
                                ByteArrayOutputStream()
                                    .also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                                    .toByteArray()
                            } finally {
                                bitmap.recycle()
                            }
                        val name = "回归表情-${index.toString().padStart(2, '0')}"
                        val file = store.upload(bytes, "$name.png", "image/png")
                        store.exec(
                            "INSERT INTO stickers VALUES(?,?,?,?,?,?)",
                            file.getString("id"),
                            file.getString("hash"),
                            name,
                            "",
                            "回归",
                            "",
                        )
                        if (index == 0) firstId = file.getString("id")
                    }
                    role to firstId
                }
            }
        var showRoleSheet by mutableStateOf(false)
        try {
            ui.setContent {
                MaterialTheme {
                    FontEnvironment {
                        Surface(color = DshaSurface.page) {
                            CompositionLocalProvider(LocalRoleChat provides chat) {
                                SettingsScreen(entry = "stickers", onCreatePlugin = {}, back = {})
                                if (showRoleSheet)
                                    WhaleSheet(
                                        "角色表情包",
                                        close = { showRoleSheet = false },
                                        scrollable = false,
                                    ) {
                                        StickerLibrary(role = role)
                                    }
                            }
                        }
                    }
                }
            }
            ui.waitUntil(20000) {
                ui.onAllNodesWithText("回归表情-47").fetchSemanticsNodes().isNotEmpty()
            }
            val settingsGrid = ui.onNodeWithTag("sticker-library-grid")
            val bounds = settingsGrid.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.height > 0 && bounds.height < 850f)
            // The far end isn't composed until the actual production grid scrolls to its key.
            ui.onNodeWithText("回归表情-00").assertDoesNotExist()
            settingsGrid.performScrollToKey(firstId)
            ui.onNodeWithText("回归表情-00").assertIsDisplayed()
            runBlocking(Dispatchers.IO) {
                store.tx {
                    store.exec("UPDATE stickers SET name=? WHERE file=?", "已更新的表情", firstId)
                }
            }
            lateinit var refresh: Job
            ui.runOnIdle { refresh = hostScope.launch { chat.refresh() } }
            ui.waitUntil(20000) {
                // The client's independent Main scope resumes through the paused Android Looper,
                // rather than Compose's frame clock. Both schedulers must progress in this test.
                shadowOf(Looper.getMainLooper()).idle()
                refresh.isCompleted
            }
            assertFalse("The refresh must complete without cancellation", refresh.isCancelled)
            ui.waitUntil(20000) {
                ui.onAllNodesWithText("已更新的表情").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("回归表情-00").assertDoesNotExist()
            ui.runOnIdle { showRoleSheet = true }
            ui.runOnIdle {
                WindowInspector.getGlobalWindowViews().forEach {
                    it.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                }
            }
            ui.waitUntil(20000) {
                ui.onAllNodesWithTag("sticker-library-grid").fetchSemanticsNodes().size == 2 &&
                    ui.onAllNodesWithText("回归表情-47").fetchSemanticsNodes().isNotEmpty()
            }
            val roleGrid = ui.onAllNodesWithTag("sticker-library-grid").onLast()
            val roleBounds = roleGrid.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(roleBounds.height > 0 && roleBounds.height < 850f)
            val close = ui.onNodeWithContentDescription("关闭面板")
            val closeBefore = close.fetchSemanticsNode().boundsInRoot
            roleGrid.performScrollToKey(firstId)
            ui.onAllNodesWithText("已更新的表情").onLast().performClick()
            ui.waitUntil(20000) {
                ui.onAllNodesWithText("✓ 已更新的表情").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(closeBefore, close.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        } finally {
            hostScope.cancel()
        }
    }
}

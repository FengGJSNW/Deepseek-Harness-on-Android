package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkActivityUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun activeHeaderTracksOperationAndFinishedHeaderKeepsOnlyCount() {
        val record =
            mutableStateOf(
                ChatEntry(
                    "tool",
                    """{"name":"terminal_exec","status":"running","args":{"command":"printf hello"}}""",
                ),
            )
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAmbientMotionAllowed provides false) {
                    ToolGroup(listOf(record.value), framed = false)
                }
            }
        }
        ui.onNodeWithText("正在执行命令 · printf hello").assertExists()
        ui.runOnIdle {
            record.value = ChatEntry("tool", """{"name":"generate_image","status":"running"}""")
        }
        ui.onNodeWithText("正在创作图片").assertExists()
        ui.onNodeWithText("正在执行命令 · printf hello").assertDoesNotExist()
        ui.runOnIdle {
            record.value = ChatEntry("tool", """{"name":"generate_image","status":"failed"}""")
        }
        ui.onNodeWithText("创作图片失败").assertDoesNotExist()
        ui.onNodeWithText("执行了 1 项操作").assertExists()
        ui.onNodeWithText("1 失败").assertExists()
        ui.onNodeWithTag("tool-group-toggle").performClick()
        ui.onNodeWithText("创作图片失败").assertExists()
        ui.onNodeWithText("已创作图片").assertDoesNotExist()
    }

    @Test
    fun finishingAnOpenOperationClosesItsRowsButAllowsManualReopening() {
        var status by mutableStateOf("running")
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAmbientMotionAllowed provides false) {
                    ToolGroup(
                        listOf(
                            ChatEntry("tool", """{"name":"workspace_read","status":"$status"}"""),
                        ),
                    )
                }
            }
        }
        ui.onNodeWithTag("tool-group-toggle").performClick()
        ui.onNodeWithTag("tool-row-0").assertExists()
        ui.runOnIdle { status = "done" }
        ui.onNodeWithTag("tool-row-0").assertDoesNotExist()
        ui.onNodeWithText("执行了 1 项操作").assertExists()
        ui.onNodeWithTag("tool-group-toggle").performClick()
        ui.onNodeWithTag("tool-row-0").assertExists()
    }

    @Test
    fun compactArtifactKeepsPreviewClickButHasNoFooterActions() {
        val store = AttachmentStore(ui.activity)
        val file =
            store.save(
                "fixture".byteInputStream(),
                UUID.randomUUID().toString(),
                "作品.txt",
                "text/plain",
            )
        ui.setContent { MaterialTheme { Box(Modifier.width(300.dp)) { AttachmentCard(file.id) } } }
        ui.waitUntil(5000) {
            ui.onAllNodesWithTag("file-card-${file.id}").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("作品.txt").assertExists()
        ui.onNodeWithTag("file-card-${file.id}").assertWidthIsEqualTo(300.dp)
        ui.onNodeWithText("预览文件").assertDoesNotExist()
        ui.onNodeWithContentDescription("下载 作品.txt").assertDoesNotExist()
        ui.onNodeWithTag("file-card-${file.id}").performClick()
        ui.runOnIdle {
            assertEquals(file.id, FilePreviewState.requested)
            FilePreviewState.clear()
        }
    }

    @Test
    fun everyKindHasValidPathsAndCreationTracksReachTheirKeyframes() {
        WorkStatusKind.entries.forEach { kind ->
            assertTrue(WorkStatusArtwork.motion(kind).nodes.isNotEmpty())
            WorkStatusPhase.entries.forEach { phase ->
                assertTrue(WorkStatusArtwork.still(kind, phase).nodes.isNotEmpty())
            }
        }
        val stroke = WorkStatusTracks.values.getValue("create-stroke").reveal!!
        assertEquals(0f, stroke.at(0f), 0f)
        assertEquals(1f, stroke.at(.6f), 0f)
        assertEquals(0f, stroke.at(1f), 0f)
        val spark = WorkStatusTracks.values.getValue("create-spark").alpha!!
        assertEquals(0f, spark.at(0f), 0f)
        assertEquals(1f, spark.at(.75f), 0f)
    }
}

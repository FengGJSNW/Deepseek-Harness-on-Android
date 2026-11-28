package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class BackupRestoreUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun legacyPreviewShowsScopeAndDoesNotRestoreUntilTheUserConfirms() {
        var confirmed = 0
        var cancelled = 0
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    BackupRestorePanel(
                        BackupRestoreState(
                            phase = BackupRestorePhase.PREVIEW,
                            preview =
                                BackupRestorePreview(
                                    version = 1,
                                    legacy = true,
                                    scopes =
                                        listOf(
                                            BackupScopePreview("Work 会话", 3, 1024, "覆盖 Work 会话"),
                                        ),
                                    warnings = listOf("旧备份不含本机 Chat，现有 Chat 数据保持不变。"),
                                ),
                            cancelAllowed = true,
                        ),
                        onConfirm = { confirmed++ },
                        onCancel = { cancelled++ },
                        onDismiss = {},
                    )
                }
            }
        }
        ui.onNodeWithText("备份格式：旧版 ZIP（版本 1）").assertExists()
        ui.onNodeWithText("旧备份不含本机 Chat，现有 Chat 数据保持不变。").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { assertEquals(0, confirmed) }
        ui.onNodeWithTag("backup-restore-confirm").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(1, confirmed)
            assertEquals(0, cancelled)
        }
        ui.onNodeWithTag("backup-restore-cancel").performClick()
        ui.runOnIdle { assertEquals(1, cancelled) }
    }

    @Test
    fun replacingAndRollingBackCannotDismissTheTransaction() {
        var phase by mutableStateOf(BackupRestorePhase.RESTORING)
        var cancelled = 0
        var dismissed = 0
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    BackupRestorePanel(
                        BackupRestoreState(phase = phase, cancelAllowed = false, message = "保护原数据"),
                        onConfirm = { fail("No confirmation during a running transaction") },
                        onCancel = { cancelled++ },
                        onDismiss = { dismissed++ },
                    )
                }
            }
        }
        ui.onNodeWithTag("backup-restore-confirm").assertDoesNotExist()
        ui.onNodeWithTag("backup-restore-cancel").assertIsNotEnabled()
        ui.onNodeWithContentDescription("关闭面板").performClick()
        ui.runOnIdle {
            assertEquals(0, cancelled)
            assertEquals(0, dismissed)
            phase = BackupRestorePhase.ROLLING_BACK
        }
        ui.onNodeWithTag("backup-restore-cancel").assertIsNotEnabled()
        ui.onNodeWithContentDescription("关闭面板").performClick()
        ui.runOnIdle {
            assertEquals(0, cancelled)
            assertEquals(0, dismissed)
            phase = BackupRestorePhase.FAILED
        }
        ui.onNodeWithTag("backup-restore-close").performClick()
        ui.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun waitingForRestartCanHideWithoutCancellingAndProvidesExplicitCancellation() {
        var cancelled = 0
        var dismissed = 0
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    BackupRestorePanel(
                        BackupRestoreState(
                            phase = BackupRestorePhase.WAITING_RESTART,
                            cancelAllowed = true,
                        ),
                        onConfirm = { fail("Restore is already staged") },
                        onCancel = { cancelled++ },
                        onDismiss = { dismissed++ },
                    )
                }
            }
        }
        ui.onNodeWithText("等待重启恢复").assertExists()
        ui.onNodeWithTag("backup-restore-confirm").assertDoesNotExist()
        ui.onNodeWithContentDescription("关闭面板").performClick()
        ui.runOnIdle {
            assertEquals(1, dismissed)
            assertEquals(0, cancelled)
        }
        ui.onNodeWithTag("backup-restore-cancel").performClick()
        ui.runOnIdle { assertEquals(1, cancelled) }
    }

    @Test
    fun emptyOrUnvalidatedPreviewCannotConfirm() {
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    BackupRestorePanel(
                        BackupRestoreState(
                            phase = BackupRestorePhase.PREVIEW,
                            cancelAllowed = true,
                        ),
                        onConfirm = { fail("Missing preview cannot restore") },
                        onCancel = {},
                        onDismiss = {},
                    )
                }
            }
        }
        ui.onNodeWithTag("backup-restore-confirm").assertIsNotEnabled()
    }
}

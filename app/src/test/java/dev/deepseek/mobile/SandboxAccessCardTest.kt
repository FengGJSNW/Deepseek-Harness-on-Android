package dev.deepseek.mobile

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h800dp-mdpi")
class SandboxAccessCardTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun openingToolsDoesNotChangeSessionAuthorization() {
        var allowed by mutableStateOf(false)
        var permissions = 0
        var terminals = 0
        var disks = 0
        ui.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp)) {
                    SandboxAccessCard(
                        "测试环境",
                        "DSHA Linux Default",
                        "stopped",
                        allowed,
                        {
                            allowed = it
                            permissions++
                        },
                        { terminals++ },
                        { disks++ },
                    )
                }
            }
        }
        ui.onNodeWithTag("sandbox-open-terminal").performClick()
        ui.onNodeWithTag("sandbox-open-disks").performClick()
        ui.runOnIdle {
            assertEquals(1, terminals)
            assertEquals(1, disks)
            assertEquals(0, permissions)
            assertFalse(allowed)
        }
        ui.onNodeWithContentDescription("测试环境 访问权限").performClick()
        ui.runOnIdle {
            assertTrue(allowed)
            assertEquals(1, permissions)
        }
    }
}

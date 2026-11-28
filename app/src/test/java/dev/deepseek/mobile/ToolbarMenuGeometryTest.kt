package dev.deepseek.mobile

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ToolbarMenuGeometryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun tallMenuAboveImeLeavesItsToolbarButtonExposedAndScrollsToTheLastItem() {
        var expanded by mutableStateOf(false)
        var chosen = -1
        var observedIme = 0
        val keyboardHeight = 450
        ui.runOnUiThread {
            WindowCompat.setDecorFitsSystemWindows(ui.activity.window, false)
            // Native Robolectric has no render thread for a hardware source-image readback.
            ui.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        }
        ui.setContent {
            MaterialTheme(typography = PrismTypography.material) {
                val ime = WindowInsets.ime.getBottom(LocalDensity.current)
                SideEffect { observedIme = ime }
                MenuOverlayHost {
                    GlassWindowContent {
                        Box(Modifier.fillMaxSize().imePadding().padding(16.dp)) {
                            ToolbarMenuAnchor(
                                expanded,
                                { expanded = false },
                                width = 212.dp,
                                modifier = Modifier.align(Alignment.BottomEnd),
                                anchor = {
                                    Box(
                                        Modifier.size(44.dp)
                                            .clickable { expanded = true }
                                            .testTag("toolbar-origin"),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("终端")
                                    }
                                },
                            ) {
                                repeat(24) { index ->
                                    GlassMenuRow(AppIcons.Terminal, "终端选项 $index") {
                                        chosen = index
                                        expanded = false
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        ui.runOnIdle {
            val root = ui.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            ViewCompat.dispatchApplyWindowInsets(
                root,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboardHeight))
                    .setVisible(WindowInsetsCompat.Type.statusBars(), true)
                    .setVisible(WindowInsetsCompat.Type.ime(), true)
                    .build(),
            )
        }
        ui.runOnIdle { assertEquals("Exercise the actual IME inset", keyboardHeight, observedIme) }
        val source = ui.onNodeWithTag("toolbar-origin").fetchSemanticsNode().boundsInWindow
        ui.onNodeWithTag("toolbar-origin").performClick()
        ui.onNodeWithTag("toolbar-popover").assertIsDisplayed()
        val menu = ui.onNodeWithTag("toolbar-popover").fetchSemanticsNode()
        with(ui.density) {
            assertTrue(
                "The menu must leave the restored source and its gap exposed: $source, ${menu.boundsInWindow}",
                menu.boundsInWindow.bottom <= source.top - 8.dp.toPx() + 1f,
            )
        }
        val scroll = menu.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Overflow stays in a scrollable menu", scroll.maxValue() > 0f)
        ui.onNodeWithText("终端选项 23").assertIsNotDisplayed()
        ui.onNodeWithText("终端选项 23").performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(23, chosen) }
        ui.onNodeWithTag("toolbar-popover").assertDoesNotExist()
    }
}

package dev.deepseek.mobile

import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MathHorizontalScrollTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun browsers(view: View): Sequence<MathDocumentView> = sequence {
        if (view is MathDocumentView) yield(view)
        if (view is ViewGroup)
            for (index in 0 until view.childCount) yieldAll(browsers(view.getChildAt(index)))
    }

    private fun evaluate(browser: MathDocumentView, script: String): String {
        val done = CountDownLatch(1)
        var value = "null"
        ui.runOnUiThread {
            browser.evaluateJavascript(script) {
                value = it
                done.countDown()
            }
        }
        assertTrue("Chromium callback", done.await(5, TimeUnit.SECONDS))
        return value
    }

    @Test
    fun formulaCodeAndTableKeepHorizontalDragUntilRelease() {
        ui.waitUntil(40000) { AssistantState.ready && DshaFonts.ready }
        val formula =
            "$$\\displaystyle " + (1..35).joinToString("+") { "\\frac{x_{$it}}{y_{$it}}" } + "$$"
        val table =
            "| " +
                (1..18).joinToString(" | ") { "Column $it" } +
                " |\n| " +
                (1..18).joinToString(" | ") { "---" } +
                " |\n| " +
                (1..18).joinToString(" | ") { "Value $it" } +
                " |"
        for ((selector, raw) in
            listOf(
                ".katex-display" to formula,
                "pre > code" to "```text\n${"horizontal content ".repeat(50)}\n```",
                ".table-scroll" to table,
            )) {
            val parentScroll = ScrollState(0)
            ui.runOnUiThread {
                ui.activity.setContent {
                    MaterialTheme {
                        FontEnvironment {
                            Column(
                                Modifier.fillMaxSize()
                                    .verticalScroll(parentScroll)
                                    .testTag("conversation"),
                            ) {
                                Spacer(Modifier.height(80.dp))
                                MathMessage(raw)
                                Spacer(Modifier.height(1600.dp))
                            }
                        }
                    }
                }
            }
            var browser: MathDocumentView? = null
            ui.waitUntil(20000) {
                ui.runOnUiThread { browser = browsers(ui.activity.window.decorView).firstOrNull() }
                browser?.renderedPayload != null
            }
            val web = checkNotNull(browser)
            val target = "document.querySelector(${JSONObject.quote(selector)})"
            var rect: JSONObject? = null
            ui.waitUntil(20000) {
                val result =
                    evaluate(
                        web,
                        """
                    (() => { const el = $target;
                      if (!el || el.scrollWidth <= el.clientWidth) return null;
                      el.scrollLeft = (el.scrollWidth - el.clientWidth) / 2;
                      const r = el.getBoundingClientRect();
                      return { x:r.x, y:r.y, w:r.width, h:r.height, left:el.scrollLeft };
                    })()
                """
                            .trimIndent(),
                    )
                rect = if (result == "null") null else JSONObject(result)
                rect != null
            }
            val r = checkNotNull(rect)
            val density = ui.activity.resources.displayMetrics.density
            val messageBounds = ui.onNodeWithTag("math-message").fetchSemanticsNode().boundsInRoot
            val start =
                Offset(
                    messageBounds.left +
                        ((r.getDouble("x") + r.getDouble("w") * .8) * density).toFloat(),
                    messageBounds.top +
                        ((r.getDouble("y") + r.getDouble("h") * .5) * density).toFloat(),
                )
            val travel = (r.getDouble("w") * .45 * density).toFloat()
            ui.onRoot().performTouchInput {
                down(start)
                // First movement already crosses both axes' slop; horizontal must win early.
                moveTo(start + Offset(-travel, 12 * density), 120)
                // Returning near the starting X used to reclassify the drag as vertical.
                moveTo(start + Offset(-2 * density, 20 * density), 120)
                moveTo(start + Offset(-travel, 24 * density), 120)
                advanceEventTime(150)
                up()
            }
            ui.waitUntil(5000) {
                evaluate(web, "$target.scrollLeft").toDouble() > r.getDouble("left") + 2
            }
            ui.runOnIdle { assertEquals("$selector vertical drift", 0, parentScroll.value) }
            ui.onNodeWithTag("conversation").performTouchInput { swipeUp() }
            ui.waitUntil(5000) { parentScroll.value > 0 }
        }
    }
}

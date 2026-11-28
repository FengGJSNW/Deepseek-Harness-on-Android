package dev.deepseek.mobile

import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.deepseek.mobile.harness.HarnessCoordinator
import dev.deepseek.mobile.runtime.RuntimeKind
import dev.deepseek.mobile.runtime.SandboxManager
import dev.deepseek.mobile.runtime.SandboxOwner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONTokener
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class V080InteractionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @After
    fun closeAnyRuntime() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking { HarnessCoordinator.get(target).runtimes.close() }
        ui.runOnUiThread { LocalTerminalState.sessionId = "" }
    }

    private fun document(suffix: String): WebView? {
        fun find(view: View): WebView? {
            if (view is WebView && view.url?.endsWith(suffix) == true) return view
            if (view is ViewGroup)
                for (i in 0 until view.childCount) find(view.getChildAt(i))?.let {
                    return it
                }
            return null
        }
        var found: WebView? = null
        ui.runOnUiThread {
            found = WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { find(it) }
        }
        return found
    }

    private fun console(): WebView? = document("/console.html#sandbox")

    private fun assertConsoleInk(name: String) {
        TestSnapshots.capture(ui, name)
        val bitmap =
            android.graphics.BitmapFactory.decodeFile(
                java.io.File(ui.activity.filesDir, "v060-$name.png").path,
            )
        val rect = ui.onNodeWithTag("terminal-emulator").fetchSemanticsNode().boundsInWindow
        val left = rect.left.toInt().coerceAtLeast(0)
        val top = rect.top.toInt().coerceAtLeast(0)
        val right = rect.right.toInt().coerceAtMost(bitmap.width)
        val bottom = minOf(rect.bottom.toInt(), bitmap.height, top + 140)
        var light = 0
        for (y in top until bottom) for (x in left until right) {
            if (android.graphics.Color.red(bitmap.getPixel(x, y)) > 160) light++
        }
        bitmap.recycle()
        val web = checkNotNull(console())
        val nativeBounds = ui.runOnUiThread {
            val xy = IntArray(2)
            web.getLocationInWindow(xy)
            val visible = android.graphics.Rect()
            val onScreen = web.getGlobalVisibleRect(visible)
            "${xy.contentToString()} ${web.width}×${web.height}, visible=$onScreen $visible"
        }
        assertTrue(
            "The terminal buffer has text but its window is blank ($light bright pixels, Compose $rect, WebView $nativeBounds)",
            light > 60,
        )
    }

    @Test
    fun consolePaintsItsBufferInsideTheWorkspace() {
        ui.waitUntil(30000) { AssistantState.ready }
        ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
            AssistantState.addSession()
            WorkspaceState.openUserTerminal(java.util.UUID.randomUUID().toString())
        }
        try {
            ui.waitUntil(10000) {
                console()?.let { js(it, "typeof window.consoleOutput") } == "function"
            }
            val web = checkNotNull(console())
            js(web, """consoleOutput(btoa("DSHA terminal paint check\r\n"))""")
            ui.waitUntil(5000) {
                js(web, "consoleText().includes('terminal paint check')") == "true"
            }
            assertConsoleInk("sandbox-terminal-paint")
        } finally {
            ui.runOnUiThread { WorkspaceState.close(WorkspaceTab.Terminal) }
        }
    }

    @Test
    fun sandboxShowsShellBeforeTypingAndReturnsCommandOutput() {
        org.junit.Assume.assumeTrue(android.os.Build.MODEL.contains("sdk_gphone"))
        ui.waitUntil(30000) { AssistantState.ready }
        val manager = SandboxManager.get(ui.activity)
        val sandbox = ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
            val session = AssistantState.addSession()
            manager.create(
                "Console-${System.nanoTime()}",
                RuntimeKind.ALPINE,
                SandboxOwner.SESSION,
                session.id,
                "",
            )
        }
        try {
            runBlocking {
                kotlinx.coroutines.withTimeout(600000) {
                    while (sandbox.id in manager.operations.value) kotlinx.coroutines.delay(150)
                }
            }
            assertNull(manager.errors.value[sandbox.id])
            ui.runOnUiThread { WorkspaceState.openUserTerminal(sandbox.id) }
            ui.onNodeWithTag("local-terminal").assertExists()
            ui.waitUntil(30000) { console() != null }
            val web = checkNotNull(console())
            ui.waitUntil(90000) {
                js(web, "window.consoleText?.().trimEnd().endsWith('#')") == "true"
            }
            js(web, """consoleKey("printf 'terminal-%s\\n' ready\r")""")
            ui.waitUntil(10000) { js(web, "consoleText().includes('terminal-ready')") == "true" }
            val keysFit =
                """
                (() => {
                    const buttons = [...document.querySelectorAll('#keys button')];
                    const boxes = buttons.map(button => button.getBoundingClientRect());
                    return buttons.length === 14 && new Set(boxes.map(r => r.top)).size === 2 &&
                        boxes.every(r => r.width > 0 && r.left >= 0 && r.right <= innerWidth + 1 &&
                            r.top >= 0 && r.bottom <= innerHeight + 1);
                })()
                """
                    .trimIndent()
            assertEquals("true", js(web, keysFit))
            assertConsoleInk("sandbox-terminal-shell")
            val tabHeight = js(web, "innerHeight").toInt()
            ui.onNodeWithContentDescription("全屏终端").performClick()
            ui.waitUntil(10000) {
                js(
                    web,
                    "!document.getElementById('restore').hidden && innerHeight > $tabHeight + 40",
                ) == "true"
            }

            assertSame(web, console())
            js(web, "document.getElementById('restore').click()")
            ui.waitUntil(30_000) {
                kotlin.math.abs(js(web, "innerHeight").toInt() - tabHeight) <= 2
            }
            val restingHeight = js(web, "innerHeight").toInt()
            val xy = IntArray(2)
            ui.runOnUiThread { web.getLocationOnScreen(xy) }
            val now = android.os.SystemClock.uptimeMillis()
            for (action in
                listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event =
                    android.view.MotionEvent.obtain(
                        now,
                        android.os.SystemClock.uptimeMillis(),
                        action,
                        xy[0] + web.width * .5f,
                        xy[1] + web.height * .4f,
                        0,
                    )
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                InstrumentationRegistry.getInstrumentation().sendPointerSync(event)
                event.recycle()
            }
            ui.waitUntil(40_000) { js(web, "innerHeight").toInt() < restingHeight - 40 }
            assertEquals("true", js(web, keysFit))
            js(web, """consoleKey("printf 'sleep-%s\\n' started; sleep 45\r")""")
            ui.waitUntil(20_000) { js(web, "consoleText().includes('sleep-started')") == "true" }
            js(web, """document.querySelector('[data-key="Control"]').click(); consoleKey("c")""")
            ui.waitUntil(20_000) { js(web, "consoleText().trimEnd().endsWith('#')") == "true" }
            js(web, """consoleKey("printf 'interrupt-%s\\n' ok\r")""")
            ui.waitUntil(10000) { js(web, "consoleText().includes('interrupt-ok')") == "true" }
            ui.runOnUiThread {
                ui.activity.window.insetsController?.hide(android.view.WindowInsets.Type.ime())
            }
            ui.waitUntil(40_000) {
                kotlin.math.abs(js(web, "innerHeight").toInt() - restingHeight) <= 2
            }
            assertEquals("true", js(web, keysFit))
            ui.runOnUiThread {
                WorkspaceState.open(WorkspaceTab.Home)
            }
            ui.runOnUiThread { WorkspaceState.open(WorkspaceTab.Terminal) }
            assertSame(web, console())
            assertEquals("true", js(web, "consoleText().includes('interrupt-ok')"))
        } catch (failure: Throwable) {
            val web = console()
            if (web != null) {
                runCatching {
                    android.util.Log.e(
                        "DSHA-Console-Test",
                        js(
                            web,
                            "JSON.stringify({height:innerHeight, transcript:consoleText().trimEnd().slice(-250)})",
                        ),
                    )
                    TestSnapshots.capture(ui, "sandbox-terminal-failure")
                }
            }
            throw failure
        } finally {
            if (ui.runOnUiThread { WorkspaceState.hasTerminal }) {
                ui.onNodeWithContentDescription("保存并关闭终端").performClick()
                runBlocking {
                    kotlinx.coroutines.withTimeout(240000) {
                        while (ui.runOnUiThread { WorkspaceState.hasTerminal }) kotlinx.coroutines
                            .delay(200)
                    }
                }
            }
            ui.runOnUiThread { manager.delete(sandbox.id) }
            runBlocking {
                kotlinx.coroutines.withTimeout(120000) {
                    while (sandbox.id in manager.operations.value) kotlinx.coroutines.delay(150)
                }
            }
            assertNull(manager.get(sandbox.id))
        }
    }

    private fun js(web: WebView, script: String): String {
        val done = CountDownLatch(1)
        var result = ""
        ui.runOnUiThread {
            web.evaluateJavascript(script) {
                result = runCatching { JSONTokener(it).nextValue().toString() }.getOrDefault(it)
                done.countDown()
            }
        }
        assertTrue("Console WebView did not answer: $script", done.await(25, TimeUnit.SECONDS))
        return result
    }

    @Test
    fun formulasRenderLocallyAndHtmlCannotBecomeExecutable() {
        ui.waitUntil(30000) { AssistantState.ready && DshaFonts.ready }
        val dollar = '$'
        val source =
            """### 读懂一个公式

行内公式 ${dollar}E = mc^2${dollar} 与 **中文说明**。

${dollar}${dollar}\int_0^1 x^2\,dx = \frac{1}{3}${dollar}${dollar}

\(\{x_i\}_{i=1}^{n}\) 保留 TeX 转义。

```python
price = "${dollar}10 and ${dollar}20"
```

<script>window.hacked = true</script>
"""
        val html = MathDocument.html(source)
        assertTrue(html.contains("\\frac{1}{3}"))
        assertTrue(html.contains("\\{x_i\\}"))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("price ="))
        val fileUrl = "dsha://file/01234567-89ab-cdef-0123-456789abcdef"
        val linkHtml = MathDocument.html("[附件]($fileUrl) [无效](javascript:alert)")
        assertTrue(linkHtml.contains("href=\"$fileUrl\""))
        assertFalse(linkHtml.contains("href=\"javascript:"))
        ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
            AssistantState.addSession().messages.add(ChatEntry("assistant", source))
        }
        ui.onNodeWithTag("math-message").assertExists()
        fun math(): WebView? = document("/math.html")
        ui.waitUntil(30000) {
            math()?.let {
                js(it, "document.querySelectorAll('.katex').length").toIntOrNull()?.let { count ->
                    count >= 3 && js(it, "document.fonts.status") == "loaded"
                }
            } == true
        }
        assertEquals("undefined", js(math()!!, "typeof window.hacked"))
        assertTrue(
            js(math()!!, "document.querySelector('pre').textContent")
                .contains("${dollar}10 and ${dollar}20"),
        )
        TestSnapshots.capture(ui, "v080-math")
    }
}

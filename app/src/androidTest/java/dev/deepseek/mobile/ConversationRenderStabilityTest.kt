package dev.deepseek.mobile

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.activity.compose.setContent
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Whole-page reproduction: keep the real conversation groups, chrome and animated companion. */
class ConversationRenderStabilityTest {
    @get:Rule val scenario = ActivityScenarioRule(MainActivity::class.java)
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun waitUntil(timeout: Long, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (true) {
            var complete = false
            onMain { complete = condition() }
            if (complete) return
            check(SystemClock.uptimeMillis() < deadline) { "Render condition timed out" }
            Thread.sleep(100)
        }
    }

    private fun copyWindow(window: Window): Bitmap {
        val done = CountDownLatch(1)
        var status = -1
        lateinit var bitmap: Bitmap
        onMain {
            bitmap =
                Bitmap.createBitmap(
                    window.decorView.width,
                    window.decorView.height,
                    Bitmap.Config.ARGB_8888,
                )
            PixelCopy.request(
                window,
                bitmap,
                {
                    status = it
                    done.countDown()
                },
                Handler(Looper.getMainLooper()),
            )
        }
        check(done.await(5, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS)
        return bitmap
    }

    private fun swipeUp(window: Window) {
        val width = window.decorView.width
        val height = window.decorView.height
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, progress: Float) {
            val motion =
                MotionEvent.obtain(
                    down,
                    SystemClock.uptimeMillis(),
                    action,
                    width * .45f,
                    height * (.7f - .4f * progress),
                    0,
                )
            try {
                instrumentation.uiAutomation.injectInputEvent(motion, true)
            } finally {
                motion.recycle()
            }
        }
        event(MotionEvent.ACTION_DOWN, 0f)
        repeat(15) {
            Thread.sleep(30)
            event(MotionEvent.ACTION_MOVE, (it + 1) / 15f)
        }
        Thread.sleep(160)
        event(MotionEvent.ACTION_UP, 1f)
        Thread.sleep(300)
    }

    private fun browsers(view: View): List<MathDocumentView> = buildList {
        if (view is MathDocumentView) add(view)
        if (view is ViewGroup)
            for (i in 0 until view.childCount) addAll(browsers(view.getChildAt(i)))
    }

    @Test
    fun originalConversationKeepsIdleGlyphsStableWithLiveChrome() {
        waitUntil(40000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        val activity = checkNotNull(MainActivity.current)
        val fixture = File(activity.filesDir, "ui0901-repro.json")
        val conversation = Conversation(title = "渲染复现")
        val privateFixture =
            InstrumentationRegistry.getArguments().getString("privateFixture") == "true"
        if (privateFixture) {
            check(fixture.isFile) { "The explicitly requested private fixture is missing" }
            val rows = JSONObject(fixture.readText()).getJSONArray("messages")
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                fun ids(field: String): List<String> =
                    row.optJSONArray(field)
                        ?.let {
                            (0 until it.length()).map(it::getString)
                        }
                        .orEmpty()
                conversation.messages.add(
                    ChatEntry(
                        row.getString("type"),
                        row.getString("text"),
                        ids("images"),
                        ids("files"),
                        row.optString("taskId"),
                    ),
                )
            }
        } else {
            repeat(3) { n ->
                conversation.messages.add(ChatEntry("user", "第 $n 轮计算"))
                conversation.messages.add(ChatEntry("reasoning", "检查边缘密度和积分范围。"))
                conversation.messages.add(
                    ChatEntry(
                        "assistant",
                        if (n < 2) "检查积分范围、计算结果和文字排版。"
                        else
                            (1..24).joinToString("\n\n") {
                                "### 第 $it 步\n\n概率公式 \\(f(x)=\\frac{x}{2}\\)，检查文字和公式是否稳定。"
                            },
                    ),
                )
            }
        }
        val previousId = AssistantState.selectedId
        val previousMode = AssistantState.appMode
        val previousPet = AssistantState.petEnabled
        val previousPrediction = SettingsPreferences.predictions
        val output = File(activity.filesDir, "render-stability").apply { mkdirs() }
        try {
            onMain {
                resetTransientUiForTest()
                SettingsPreferences.enablePredictions(false)
                AssistantState.appMode = "work"
                AssistantState.petEnabled = true
                AssistantState.sessions.add(conversation)
                AssistantState.selectedId = conversation.id
                activity.setContent { FishApp() }
            }
            // Use Android's real frame clock: an idle-test clock can freeze asynchronous
            // WebView layout updates and hide the very draw-loop regression being sampled.
            waitUntil(30000) {
                browsers(activity.window.decorView).any { (it.parent as View).height > 1200 }
            }
            repeat(3) { swipeUp(activity.window) }
            Thread.sleep(3000)
            val loaded = copyWindow(activity.window)
            File(output, "loaded.png").outputStream().use {
                loaded.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            loaded.recycle()
            var browser: MathDocumentView? = null
            onMain { browser = browsers(activity.window.decorView).firstOrNull() }
            assertTrue("Expected the original formula reply in the complete page", browser != null)
            val domDone = java.util.concurrent.CountDownLatch(1)
            var dom = ""
            onMain {
                browser!!.evaluateJavascript(
                    """
                    (() => ({
                        article: document.querySelector('article').getBoundingClientRect().height,
                        scroll: document.documentElement.scrollHeight,
                        fonts: document.fonts.status,
                        text: document.querySelector('article').textContent.length,
                        devicePixelRatio
                    }))()
                    """
                        .trimIndent(),
                ) {
                    dom = it
                    domDone.countDown()
                }
            }
            check(domDone.await(5, java.util.concurrent.TimeUnit.SECONDS))
            File(output, "dom.json").writeText(dom)
            onMain {
                val document = JSONObject(dom)
                val expected =
                    kotlin.math.ceil(document.getDouble("article")) *
                        document.getDouble("devicePixelRatio")
                assertTrue(
                    "Document layout did not reach the native list: $dom",
                    kotlin.math.abs((browser!!.parent as View).height - expected) <= 4,
                )
                assertTrue(
                    "Fonts must settle before sampling idle glyphs",
                    document.getString("fonts") == "loaded",
                )
                val visible = Rect()
                assertTrue(browser!!.getGlobalVisibleRect(visible))
                val screen = activity.window.decorView.height
                assertTrue(
                    "The sampled area must contain the actual formula WebView",
                    visible.top <= screen / 4 && visible.bottom >= screen * 3 / 5,
                )
            }
            val events = mutableListOf<JSONObject>()
            var previous: IntArray? = null
            var largestDifference = 0
            var smallestInk = Int.MAX_VALUE
            repeat(120) { index ->
                val frame = copyWindow(activity.window)
                val width = frame.width
                val top = frame.height / 4
                val bottom = frame.height * 3 / 5
                val left = width / 10
                val right = width * 9 / 10
                val pixels = IntArray(((right - left + 2) / 3) * ((bottom - top + 2) / 3))
                var count = 0
                var ink = 0
                var changed = 0
                for (y in top until bottom step 3) for (x in left until right step 3) {
                    val pixel = frame.getPixel(x, y)
                    pixels[count] = pixel
                    if (
                        android.graphics.Color.red(pixel) < 150 &&
                            android.graphics.Color.green(pixel) < 150
                    )
                        ink++
                    previous?.get(count)?.let { old ->
                        if (
                            kotlin.math.abs(
                                android.graphics.Color.red(old) - android.graphics.Color.red(pixel),
                            ) > 30
                        )
                            changed++
                    }
                    count++
                }
                if (index == 0 || changed > 1000 || index == 119)
                    File(output, "frame-$index.png").outputStream().use {
                        frame.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                frame.recycle()
                previous = pixels
                smallestInk = minOf(smallestInk, ink)
                largestDifference = maxOf(largestDifference, changed)
                var viewport = JSONObject()
                onMain {
                    browser?.let { web ->
                        viewport =
                            JSONObject()
                                .put("id", System.identityHashCode(web))
                                .put("height", web.height)
                                .put("parentHeight", (web.parent as View).height)
                                .put("scrollY", web.scrollY)
                                .put("translationY", web.translationY)
                                .put("payload", web.renderedPayload?.hashCode())
                    }
                }
                events.add(viewport.put("frame", index).put("ink", ink).put("changed", changed))
                Thread.sleep(200)
            }
            File(output, "frames.json").writeText(org.json.JSONArray(events).toString(2))
            onMain {
                assertTrue(
                    "The complete formula document was never laid out: $dom",
                    (browser!!.parent as View).height > 1200,
                )
            }
            assertTrue("The text area became blank: ink=$smallestInk", smallestInk > 100)
            assertTrue("Idle glyph pixels changed: $largestDifference", largestDifference < 100)
        } finally {
            onMain {
                AssistantState.selectedId = previousId
                AssistantState.sessions.remove(conversation)
                AssistantState.appMode = previousMode
                AssistantState.petEnabled = previousPet
                SettingsPreferences.enablePredictions(previousPrediction)
            }
        }
    }
}

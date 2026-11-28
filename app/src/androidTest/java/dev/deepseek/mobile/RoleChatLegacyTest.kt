package dev.deepseek.mobile

import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RoleChatLegacyTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun findWeb(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup)
            for (n in 0 until view.childCount) findWeb(view.getChildAt(n))?.let {
                return it
            }
        return null
    }

    @Test
    fun officialHistoryOpensWithOriginalProfileAndInlineAttachment() {
        ui.waitUntil(30000) { AssistantState.ready && AssistantState.sessions.isNotEmpty() }
        ui.runOnUiThread {
            resetTransientUiForTest()
            AssistantState.appMode = "work"
        }
        ui.onNodeWithContentDescription("会话列表").performClick()
        ui.onNodeWithTag("drawer-mode").performClick()
        ui.onAllNodesWithText("Chat").onLast().performClick()
        ui.onNodeWithContentDescription("设置").performClick()
        ui.onNodeWithText("API").performScrollTo().performClick()
        val source = "https://chat.deepseek.com/"
        val cookies = CookieManager.getInstance()
        val valid = AtomicReference<Boolean>()
        ui.runOnUiThread {
            cookies.setCookie(source, "dsha_legacy_qa=kept; Path=/; Secure") { valid.set(it) }
        }
        ui.waitUntil(5000) { valid.get() == true }
        try {
            ui.onNodeWithText("登录官方账户").performScrollTo().performClick()
            val target = AtomicReference<WebView>()
            ui.waitUntil(10000) {
                ui.runOnUiThread {
                    WindowInspector.getGlobalWindowViews()
                        .asReversed()
                        .mapNotNull(::findWeb)
                        .firstOrNull { it.url?.startsWith(source) == true }
                        ?.let(target::set)
                }
                target.get() != null
            }
            ui.runOnUiThread {
                target.get().stopLoading()
                target
                    .get()
                    .loadDataWithBaseURL(
                        source,
                        """<article>旧消息 42<img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw=="></article>""",
                        "text/html",
                        "utf-8",
                        null,
                    )
            }
            val result = AtomicReference<String>()
            ui.waitUntil(7000) {
                ui.runOnUiThread {
                    target
                        .get()
                        .evaluateJavascript(
                            "!!document.querySelector('article') && document.body.innerText.includes('旧消息 42') && document.images[0].naturalWidth === 1 && document.cookie.includes('dsha_legacy_qa=kept')",
                            result::set,
                        )
                }
                result.get() == "true"
            }
            ui.onNodeWithText("返回").performClick()
            assertEquals("chat", AssistantState.appMode)
        } finally {
            ui.runOnUiThread {
                cookies.setCookie(source, "dsha_legacy_qa=; Path=/; Max-Age=0; Secure")
            }
        }
    }
}

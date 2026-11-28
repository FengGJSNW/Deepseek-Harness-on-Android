package dev.deepseek.mobile

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ModelListFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun call(method: String, args: JSONObject = JSONObject()): JSONObject? {
        val latch = CountDownLatch(1)
        var result: JSONObject? = null
        ui.runOnUiThread {
            AgentService.current!!.perform(method, args) {
                result = it as? JSONObject
                latch.countDown()
            }
        }
        assertTrue(latch.await(20, TimeUnit.SECONDS))
        return result
    }

    @Test
    fun wholeChipsWrapAtLargeTypeInNightMode() {
        ui.runOnUiThread {
            ui.activity.setContent {
                val night = Configuration(LocalConfiguration.current)
                night.uiMode =
                    (night.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        Configuration.UI_MODE_NIGHT_YES
                CompositionLocalProvider(
                    LocalConfiguration provides night,
                    LocalDensity provides Density(LocalDensity.current.density, 1.45f),
                ) {
                    MaterialTheme {
                        Box(Modifier.width(248.dp)) {
                            ModelListRow(
                                AppIcons.Key,
                                "长名称连接",
                                listOf(
                                    ModelTag("ChatGPT · OpenAI"),
                                    ModelTag("已连接", TagColor.OK),
                                    ModelTag("供应商首选", TagColor.PREFERRED),
                                ),
                            ) {}
                        }
                    }
                }
            }
        }
        fun label(text: String) = ui.onNodeWithText(text, useUnmergedTree = true)
        val provider = label("ChatGPT · OpenAI").fetchSemanticsNode().boundsInRoot
        val preferred = label("供应商首选").fetchSemanticsNode().boundsInRoot
        // Text semantics exclude the chip padding. Compare the outer painted edge.
        val chipInset = with(ui.density) { 6.dp.roundToPx() }
        assertEquals(
            label("长名称连接").fetchSemanticsNode().boundsInRoot.left,
            provider.left - chipInset,
            1f,
        )
        assertTrue(provider.bottom <= preferred.top)
        for (tag in listOf("ChatGPT · OpenAI", "已连接", "供应商首选")) {
            val result = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            label(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
            assertEquals(1, result.single().lineCount)
            assertFalse(result.single().isLineEllipsized(0))
        }
        TestSnapshots.capture(ui, "tags-large-night")
    }

    @Test
    fun synchronizeBrowseSearchGrantAndConfirm() {
        ui.waitUntil(30000) { AssistantState.ready }
        val service = AgentService.current!!
        val store = KeyStore(ui.activity)
        val original = service.openModelConnection
        val data = JSONArray()
        repeat(350) {
            data.put(
                JSONObject()
                    .put("id", "moderate-" + it)
                    .put("capabilities", JSONObject().put("moderation", true)),
            )
        }
        data.put(JSONObject().put("id", "tts-1"))
        data.put(
            JSONObject()
                .put("id", "unique-worker")
                .put("display_name", "测试协作模型")
                .put("capabilities", JSONObject().put("chat", true).put("tool_calling", true)),
        )
        val requests = Collections.synchronizedList(mutableListOf<String>())
        service.openModelConnection = { _, path, _, post ->
            requests.add(if (post) "POST " + path else "GET " + path)
            object : HttpURLConnection(URL("https://fixture.invalid")) {
                override fun connect() {}

                override fun disconnect() {}

                override fun usingProxy() = false

                override fun getResponseCode() = if (post) 429 else 200

                override fun getInputStream() =
                    JSONObject().put("data", data).toString().byteInputStream()

                override fun getErrorStream() = "{}".byteInputStream()

                override fun getOutputStream() = ByteArrayOutputStream()
            }
        }
        var id = ""
        try {
            id =
                call(
                        "save_connection",
                        JSONObject()
                            .put("provider", "openai")
                            .put("name", "test · ChatGPT 连接")
                            .put("key", "mock-model-list-key"),
                    )!!
                    .getString("id")
            assertEquals(listOf("GET /models"), requests.toList())
            assertEquals(352, AssistantState.policy.models.count { it.connection.id == id })
            ui.runOnUiThread {
                ui.activity.setContent {
                    MaterialTheme { Box(Modifier.width(255.dp)) { CredentialSettings {} } }
                }
            }
            ui.onNodeWithText("test · ChatGPT 连接").performClick()
            ui.onNodeWithText("供应商内首选连接").assertDoesNotExist()
            val list = ui.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText("tts-1"))
            ui.onAllNodesWithText("tts-1").assertCountEquals(1)
            ui.onNodeWithText("语音合成").assertIsDisplayed()
            TestSnapshots.capture(ui, "tags-speech")
            ui.onNodeWithText("tts-1").performTouchInput { click() }
            ui.onNodeWithText("模型详情").assertIsDisplayed()
            ui.onNodeWithContentDescription("返回").performClick()
            list.performScrollToIndex(0)
            ui.onNodeWithTag("model-search-field")
                .performScrollTo()
                .performTextInput("unique-worker")
            list.performScrollToNode(hasText("测试协作模型"))
            ui.onNodeWithText("测试协作模型").performClick()
            ui.onNodeWithText("模型详情").assertIsDisplayed()
            ui.onNodeWithContentDescription("返回").performClick()
            list.performScrollToIndex(0)
            ui.onNodeWithText("测试所有模型能力").performScrollTo().performClick()
            ui.onNodeWithText("取消").performClick()
            assertEquals(1, requests.size)
            ui.onNodeWithText("测试所有模型能力").performClick()
            ui.onNodeWithText("确认测试").performClick()
            ui.waitUntil(8000) { requests.size > 1 }
            ui.onNodeWithText("能力测试通过", substring = true).performScrollTo().assertIsDisplayed()
            assertEquals(2, requests.size)
            assertTrue(
                AssistantState.policy.models
                    .single { it.ref == id + "::tts-1" }
                    .allows(Operation.SPEAK),
            )
            ui.onNodeWithContentDescription("返回").performClick()
            ui.onNodeWithText("首选连接").assertDoesNotExist()
            TestSnapshots.capture(ui, "tags-connection")
            ui.runOnUiThread {
                ui.activity.setContent {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            AgentModelSettings {}
                        }
                    }
                }
            }
            ui.onNodeWithText("默认主模型").assertDoesNotExist()
            ui.onNodeWithText("个模型作为子 Agent", substring = true).performScrollTo().performClick()
            ui.onNode(hasSetTextAction()).performTextInput("unique-worker")
            val worker = ui.onNodeWithText("测试协作模型")
            worker.assertIsOff().performClick()
            ui.waitUntil(5000) {
                AssistantState.policy.models.single { it.ref == id + "::unique-worker" }.authorized
            }
            worker.assertIsOn()
            TestSnapshots.capture(ui, "tags-workers")
        } finally {
            service.openModelConnection = original
            if (id.isNotEmpty()) store.delete(id)
            call("list_keys")
        }
    }
}

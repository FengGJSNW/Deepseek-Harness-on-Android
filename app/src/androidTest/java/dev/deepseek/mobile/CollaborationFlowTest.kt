package dev.deepseek.mobile

import android.util.Base64
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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

/** Exercises the packaged WebView, native scheduler, encrypted keys, media writer and Compose. */
class CollaborationFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun operation(method: String, args: JSONObject = JSONObject()): Any? {
        val done = CountDownLatch(1)
        var result: Any? = null
        ui.runOnUiThread {
            AgentService.current!!.perform(method, args) {
                result = it
                done.countDown()
            }
        }
        assertTrue("Native operation timed out: " + method, done.await(20, TimeUnit.SECONDS))
        return result
    }

    private fun edit(action: String, ref: String, field: String, enabled: Boolean = true) {
        assertNotNull(
            operation(
                "model_setting",
                JSONObject()
                    .put("action", action)
                    .put("ref", ref)
                    .put("field", field)
                    .put("enabled", enabled),
            ),
        )
    }

    @Test
    fun drawerRemoteShowsToastAndModelDetailKeepsIndependentSwitches() {
        ui.waitUntil(30000) { AssistantState.ready }
        val store = KeyStore(ui.activity)
        val id = store.save("mock-settings-only-key", "验收连接")
        try {
            operation("list_keys")
            ui.runOnUiThread {
                resetTransientUiForTest()
                AssistantState.appMode = "work"
            }
            ui.onNodeWithContentDescription("会话列表").performClick()
            val automation =
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            automation.executeAndWaitForEvent(
                { ui.onNodeWithText("Remote").performClick() },
                { event ->
                    event.eventType ==
                        android.view.accessibility.AccessibilityEvent
                            .TYPE_NOTIFICATION_STATE_CHANGED &&
                        event.text.any { it.contains("开发中，敬请期待") }
                },
                6000L,
            )
            ui.onNodeWithTag("session-drawer").assertIsDisplayed()
            ui.onNodeWithContentDescription("设置").performClick()
            ui.onNodeWithText("模型与连接").performClick()
            ui.onNodeWithText("验收连接").performScrollTo().performClick()
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("DeepSeek Flash"))
            ui.onNodeWithText("DeepSeek Flash").performClick()
            ui.onNodeWithText("允许作为子 Agent").assertDoesNotExist()
            ui.onNodeWithText("在聊天模型列表中显示").assertDoesNotExist()
            ui.onNodeWithText("语音合成").performScrollTo().assertIsNotEnabled()
            repeat(3) { ui.onNodeWithContentDescription("返回").performClick() }
            ui.onNodeWithText("Agent 行为").performScrollTo().performClick()
            ui.onNodeWithText("个模型作为子 Agent", substring = true).performScrollTo().performClick()
            ui.onNode(hasSetTextAction()).performTextInput("验收连接 Flash")
            ui.onNodeWithText("DeepSeek Flash").performClick()
            ui.onNodeWithContentDescription("关闭面板").performClick()
            ui.onNodeWithText("个模型作为主 Agent", substring = true).performScrollTo().performClick()
            ui.onNode(hasSetTextAction()).performTextInput("验收连接 #文本对话")
            ui.onNodeWithTag("enable-" + id + "::" + ApiModels.FLASH).performClick()
            val row = ModelConnections(ui.activity).load(store.list()).models.single {
                it.ref == id + "::" + ApiModels.FLASH
            }
            assertTrue(row.authorized)
            assertFalse(row.visible)
        } finally {
            store.delete(id)
            operation("list_keys")
        }
    }

    @Test
    fun ordinaryImageAndUltraUseTheExactConnections() {
        ui.waitUntil(30000) { AssistantState.ready }
        val store = KeyStore(ui.activity)
        val ds = store.save("mock-deepseek-personal", "测试主连接")
        val work = store.save("mock-deepseek-work-key", "测试工作连接")
        val image =
            store.save(
                "mock-openai-image-key",
                "测试画室",
                ApiProvider.OPENAI,
                setOf(ApiCapability.IMAGE),
            )
        val service = AgentService.current!!
        val limited = store.save("mock-rate-limited-key","测试限流",ApiProvider.OPENAI,setOf(ApiCapability.IMAGE))
        val original = service.openModelConnection
        val seen = Collections.synchronizedList(mutableListOf<String>())
        var explicitImage: String? = null
        var phase = "image"
        var simulatedCode = 200
        fun chat(message: JSONObject, reason: String = "stop") =
            JSONObject()
                .put(
                    "choices",
                    JSONArray()
                        .put(JSONObject().put("message", message).put("finish_reason", reason)),
                )
        fun text(value: String) = chat(JSONObject().put("role", "assistant").put("content", value))
        fun tool(id: String, name: String, args: JSONObject) =
            JSONObject()
                .put("id", id)
                .put("type", "function")
                .put("function", JSONObject().put("name", name).put("arguments", args.toString()))
        val maxBefore = ExperienceSettings.maxAgents
        val server: (ApiCredential, String, Int, Boolean) -> HttpURLConnection =
            { key, path, _, _ ->
                object : HttpURLConnection(URL("https://fixture.invalid/")) {
                    val body = ByteArrayOutputStream()

                    override fun connect() {}

                    override fun usingProxy() = false

                    override fun disconnect() {}

                    override fun getResponseCode(): Int {
                        if (key.info.id == limited && path == "/images/generations") {
                            seen.add("limited")
                            return 429
                        }
                        return simulatedCode
                    }

                    override fun getOutputStream() = body

                    override fun getInputStream(): java.io.InputStream {
                        val json =
                            if (body.size() == 0) JSONObject()
                            else JSONObject(body.toString("UTF-8"))
                        val reply =
                            when {
                                path == "/models" ->
                                    JSONObject()
                                        .put(
                                            "data",
                                            JSONArray()
                                                .put(JSONObject().put("id", "gpt-image-2.6-flare")),
                                        )
                                path == "/images/generations" -> {
                                    check(
                                        key.info.id == image &&
                                            key.secret == "mock-openai-image-key",
                                    )
                                    check(
                                        json.getString("model") == "gpt-image-2.6-flare" &&
                                            !json.has("messages"),
                                    )
                                    seen.add("image:" + key.info.id)
                                    val pic =
                                        android.graphics.Bitmap.createBitmap(
                                            16,
                                            16,
                                            android.graphics.Bitmap.Config.ARGB_8888,
                                        )
                                    val out = ByteArrayOutputStream()
                                    pic.compress(
                                        android.graphics.Bitmap.CompressFormat.PNG,
                                        100,
                                        out,
                                    )
                                    pic.recycle()
                                    JSONObject()
                                        .put(
                                            "data",
                                            JSONArray()
                                                .put(
                                                    JSONObject()
                                                        .put(
                                                            "b64_json",
                                                            Base64.encodeToString(
                                                                out.toByteArray(),
                                                                Base64.NO_WRAP,
                                                            ),
                                                        ),
                                                ),
                                        )
                                }
                                !json.optBoolean("stream") -> text("验收记录")
                                else -> {
                                    val model = json.getString("model")
                                    val methods =
                                        json.optJSONArray("tools").completionObjects().map {
                                            it.getJSONObject("function").getString("name")
                                        }
                                    check("call_model" !in methods)
                                    val messages = json.getJSONArray("messages").completionObjects()
                                    val replies = messages.filter { it.optString("role") == "tool" }
                                    val calls = JSONArray()
                                    if (phase == "image" && replies.isEmpty()) {
                                        check(
                                            model == ApiModels.FLASH &&
                                                key.info.id == ds &&
                                                "spawn_agent" !in methods,
                                        )
                                        calls.put(
                                            tool(
                                                "draw",
                                                "generate_image",
                                                JSONObject().put("prompt", "一只鲸鱼").apply { explicitImage?.let { put("model", it) } },
                                            ),
                                        )
                                    } else if (
                                        phase != "image" &&
                                            "spawn_agent" in methods &&
                                            replies.isEmpty()
                                    ) {
                                        listOf("提取字段" to "simple", "跨文件分析" to "complex")
                                            .forEachIndexed { i, (goal, diff) ->
                                                calls.put(
                                                    tool(
                                                        "job" + i,
                                                        "spawn_agent",
                                                        JSONObject()
                                                            .put("name", diff)
                                                            .put("task", goal)
                                                            .put("inputs", "fixture")
                                                            .put("tools", JSONArray())
                                                            .put("difficulty", diff),
                                                    ),
                                                )
                                            }
                                    } else if (phase != "image" && "spawn_agent" !in methods)
                                        seen.add("worker:" + key.info.id + ":" + model)
                                    if (calls.length() > 0)
                                        chat(
                                            JSONObject()
                                                .put("role", "assistant")
                                                .put("tool_calls", calls),
                                            "tool_calls",
                                        )
                                    else text("已完成")
                                }
                            }
                        return reply.toString().byteInputStream()
                    }
                }
            }
        fun send(effort: String): Conversation {
            lateinit var conversation: Conversation
            ui.runOnUiThread {
                resetTransientUiForTest()
                AssistantState.appMode = "work"
                conversation =
                    AssistantState.addSession().apply {
                        model = ApiModels.FLASH
                        modelConnection = ds
                        this.effort = effort
                        terminalEnabled = false
                        phoneTools = false
                        fileTools = false
                        access = if (effort == "ultra") "ask" else "none"
                    }
                assertEquals(AgentService.SendResult.QUEUED, service.send("执行验收 " + phase))
            }
            ui.waitUntil(60000) { !AssistantState.busy }
            return conversation
        }
        try {
            ui.runOnUiThread {
                service.openModelConnection = server
                ExperienceSettings.maxAgents = 2
            }
            assertNotNull(operation("list_keys"))
            edit("binding", limited + "::gpt-image-2.6-flare", Operation.IMAGE.field)
            edit("enableTarget", image + "::gpt-image-2.6-flare", Operation.IMAGE.field, true)
            val ordinary = send("low")
            assertTrue(seen.indexOf("limited") >= 0 && seen.indexOf("limited") < seen.indexOf("image:" + image))
            assertEquals(ApiModels.FLASH, ordinary.model)
            assertFalse(TeamState.agents.any { it.sessionId == ordinary.id })
            val file = ordinary.messages.flatMap { it.files }.singleOrNull()
            assertNotNull(
                ordinary.messages.joinToString { it.type + "=" + it.text.take(160) },
                file,
            )
            assertEquals("image/png", AttachmentStore(ui.activity).get(file!!).mime)
            ui.waitUntil(10000) {
                ui.onAllNodesWithTag("generated-image-" + file, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            assertTrue(
                ordinary.messages
                    .filter { it.type == "tool" }
                    .any {
                        JSONObject(it.text).optJSONObject("result")?.optString("executor") ==
                            "图片生成 · OpenAI · 测试画室"
                    },
            )
            fun routeTo(key: String): List<String> {
                explicitImage = key + "::gpt-image-2.6-flare"
                val before = seen.size
                send("low")
                return seen.drop(before)
            }
            assertEquals(listOf("image:" + image), routeTo(image))
            assertEquals(listOf("limited"), routeTo(limited))
            explicitImage = null
            edit("enableTarget", limited + "::gpt-image-2.6-flare", Operation.IMAGE.field, false)
            edit("model", work + "::" + ApiModels.FLASH, "worker")
            edit("model", ds + "::" + ApiModels.PRO, "worker")
            phase = "ultra"
            val ultra = send("ultra")
            val children = TeamState.agents.filter { it.sessionId == ultra.id }
            assertEquals(ultra.messages.joinToString { it.text.take(260) }, 2, children.size)
            assertTrue(children.all { it.status == "done" })
            assertTrue(
                seen.containsAll(
                    listOf(
                        "worker:" + work + ":" + ApiModels.FLASH,
                        "worker:" + ds + ":" + ApiModels.PRO,
                    ),
                ),
            )
            edit("model", ds + "::" + ApiModels.PRO, "worker", false)
            phase = "single"
            val beforeSingle = seen.size
            val single = send("ultra")
            assertEquals(
                2,
                TeamState.agents.count { it.sessionId == single.id && it.model == ApiModels.FLASH },
            )
            assertEquals(
                listOf(
                    "worker:" + work + ":" + ApiModels.FLASH,
                    "worker:" + work + ":" + ApiModels.FLASH,
                ),
                seen.drop(beforeSingle),
            )
            edit("model", work + "::" + ApiModels.FLASH, "worker", false)
            phase = "zero"
            val zero = send("ultra")
            assertTrue(TeamState.agents.none { it.sessionId == zero.id })
            assertTrue(zero.messages.any { it.type == "assistant" && it.text == "已完成" })
            assertTrue(zero.messages.any { it.type == "tool" && it.text.contains("没有满足当前许可") })
            for (code in listOf(401, 404, 429)) {
                simulatedCode = code
                assertNull(operation("sync_models", JSONObject().put("id", image)))
                assertTrue(AssistantState.error.contains(code.toString()))
                assertEquals(
                    image,
                    AssistantState.policy.targets(Operation.IMAGE).single().connection.id,
                )
            }
            simulatedCode = 200
            assertNotNull(operation("sync_models", JSONObject().put("id", image)))
            assertEquals(image, AssistantState.policy.requireTarget(Operation.IMAGE).connection.id)
        } finally {
            ui.runOnUiThread {
                if (AssistantState.busy) service.stopTask()
                service.openModelConnection = original
                ExperienceSettings.maxAgents = maxBefore
            }
            listOf(ds, work, image, limited).forEach(store::delete)
            operation("list_keys")
        }
    }
}

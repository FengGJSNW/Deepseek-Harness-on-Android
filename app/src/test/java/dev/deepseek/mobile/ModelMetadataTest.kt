package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ModelMetadataTest {
    @Test
    fun allPreviouslyListedOpenAiIdsHaveAtLeastOneSpecificTag() {
        val ids =
            checkNotNull(javaClass.getResourceAsStream("/openai-visible-model-ids.txt"))
                .bufferedReader()
                .use { it.readLines() }
        assertEquals(99, ids.distinct().size)
        ids.forEach { id ->
            assertTrue(id, model(id).tags().any { it.label != "能力待验证" })
        }
    }

    private fun model(
        id: String,
        extra: String = "{}",
        provider: ApiProvider = ApiProvider.OPENAI,
    ): ConnectedModel {
        val info = CredentialInfo("a", "a", "", false, provider)
        val list = JSONArray().put(JSONObject(extra).put("id", id))
        return connectedModels(
                info,
                JSONObject().put("inventory", JSONObject().put("a", list)),
                emptySet(),
            )
            .first { it.model.id == id }
    }

    @Test
    fun syncedIdsResolveDocumentedEffortsForSelectorAndRequest() {
        val sol = model("gpt-6.1-sol").model
        val levels = listOf("low", "medium", "high", "xhigh", "max")
        assertEquals(levels, sol.stops(true).map { it.value })
        assertEquals(levels + "ultra", sol.stops(false).map { it.value })
        val body = JSONObject().put("messages", JSONArray())
        for (selection in levels + "ultra") {
            val wire = completionRequest(sol, body, selection).getJSONObject("reasoning")
            assertEquals(if (selection == "ultra") "max" else selection, wire.getString("effort"))
        }
        assertEquals(listOf("minimal", "low", "medium", "high"), model("gpt-5-mini-2025-08-07").model.effort)
        assertEquals(listOf("high"), model("gpt-5-pro").model.effort)
        assertEquals(listOf("off", "medium"), model("gpt-6.1-sol",
            """{"effort":{"supported_levels":["none","medium"]}}""").model.effort)
        assertEquals(listOf("off"), model("gpt-6.1-sol", """{"supports_reasoning":false}""").model.effort)
        assertEquals(listOf("off"), model("tts-1").model.effort)
    }

    @Test
    fun offlineCatalogAndExplicitDenials() {
        assertTrue(model("gpt-5-mini-2025-08-07").agent)
        assertFalse(model("gpt-5-mini-2025-08-07").authorized)
        assertFalse(model("gpt-5-mini", """{"capabilities":{"vision":false}}""").model.vision)
        assertEquals(true, model("tts-1-hd-1106").support[Operation.SPEAK])
        assertEquals(false, model("gpt-realtime").support[Operation.SPEAK])
        assertTrue("向量嵌入" in model("text-embedding-3-small").labels)
        assertEquals(false, model("gpt-image-2").support[Operation.VISION])
        assertEquals(true, model("gpt-image-2").support[Operation.IMAGE])
        assertNull(model("unpublished-future-model").support[Operation.CHAT])
    }

    @Test
    fun documentedProviderProfilesReachBothThePickerAndWire() {
        val claude = model("claude-opus-5", """{"capabilities":null}""", ApiProvider.CLAUDE)
        assertEquals(listOf("low", "medium", "high", "xhigh", "max"), claude.model.effort)
        val glm = model("glm-5.3-flashx-legal", provider = ApiProvider.GLM)
        assertTrue(glm.agent && glm.model.vision)
        assertEquals(1_000_000, glm.model.context)
        assertEquals(listOf("low", "high", "max"), glm.model.effort)
        val gemini = model("gemini-4-neon", provider = ApiProvider.GEMINI)
        val body = JSONObject().put("messages", JSONArray())
        assertEquals("xhigh", completionRequest(gemini.model, body, "xhigh").getString("reasoning_effort"))
        val mini = model("MiniMax-M3.1-Flash", provider = ApiProvider.MINIMAX)
        assertEquals(CompletionProtocol.MESSAGES, mini.model.protocol)
        assertEquals("max", completionRequest(mini.model, body, "max").getJSONObject("output_config").getString("effort"))
        assertTrue(glm.matches("#图片理解 #文本对话"))
        assertFalse(glm.matches("#语音合成"))
    }

    @Test
    fun newlySyncedMainModelsUseGenerationAndFamilyUntilManuallyOrdered() {
        val expected = listOf("gpt-6.10-sol", "gpt-6.2-astra", "gpt-6.2-sol", "gpt-6.2-terra", "gpt-6.2-luna", "gpt-6.1-astra")
        val rows = expected.reversed().map { id -> model(id).copy(support = mapOf(Operation.CHAT to true)) }
        val policy = ConnectionPolicy(rows)
        assertEquals(expected, policy.options(Operation.CHAT).map { it.model.id })
        val custom = policy.copy(orders = mapOf(Operation.CHAT to listOf(rows.first().ref)))
        assertEquals(listOf(expected.last()) + expected.dropLast(1), custom.options(Operation.CHAT).map { it.model.id })
    }

    @Test
    fun explicitMultimodalTargetIsRestrictedToOneEnabledConnection() {
        val a = model("gpt-image-2").copy(disabled = emptySet())
        val b = a.copy(connection = a.connection.copy(id = "b"))
        val op = Operation.IMAGE
        val policy = ConnectionPolicy(listOf(a, b), routes = mapOf(op to listOf(b.ref, a.ref)))
        assertEquals(listOf(b, a), policy.targets(op, null))
        assertEquals(listOf(a), policy.targets(op, a.ref))
        assertThrows(IllegalArgumentException::class.java) { policy.targets(op, a.model.id) }
        val revoked = policy.copy(routes = mapOf(op to listOf(b.ref)))
        assertThrows(IllegalArgumentException::class.java) { revoked.targets(op, a.ref) }
        assertEquals(listOf(b), revoked.targets(op, b.model.id))
    }

    @Test
    fun restoringWorkDropsOldSessionAndQueuedTaskContextOverrides() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val model = "gpt-6.2-astra"
        val legacy = chatJson(
            "sessions" to JSONArray().put(chatJson("id" to "chat", "model" to model,
                "contextLimits" to chatJson("old-key::$model" to 25000))),
            "tasks" to JSONArray().put(chatJson("id" to "task", "sessionId" to "chat", "text" to "继续工作",
                "model" to model, "effort" to "low", "access" to "none", "status" to "queued",
                "contextLimit" to 25000)),
        )
        val file = File(context.filesDir, "conversations-v3.json")
        AssistantState.awaitPersistence()
        file.writeText(legacy.toString())
        AssistantState.initialize(context)
        AssistantState.awaitPersistence()
        assertEquals(model, AssistantState.sessions.single().model)
        assertEquals("interrupted", AssistantState.tasks.single().status)
        // Robolectric uses the host filesystem. On Windows, AtomicFile's rename
        // cannot replace the existing fixture. Serialize the restored state to a fresh target.
        assertTrue(file.delete())
        AssistantState.persist()
        AssistantState.awaitPersistence()
        val persisted = JSONObject(file.readText())
        val session = persisted.getJSONArray("sessions").getJSONObject(0)
        val task = persisted.getJSONArray("tasks").getJSONObject(0)
        assertEquals(model, session.getString("model"))
        assertEquals("继续工作", task.getString("text"))
        assertEquals("interrupted", task.getString("status"))
        assertFalse(session.has("contextLimits"))
        assertFalse(task.has("contextLimit"))
    }

    @Test
    fun workRequestsUseTheExactRoutesWindowForEveryProtocol() {
        val body = JSONObject().put("messages", JSONArray().put(chatJson("role" to "user", "content" to "测试")))
            .put("max_tokens", 32768)
        for ((provider, id, output) in listOf(
            Triple(ApiProvider.DEEPSEEK, ApiModels.FLASH, "max_tokens"),
            Triple(ApiProvider.OPENAI, "gpt-6.2-astra", "max_output_tokens"),
            Triple(ApiProvider.CLAUDE, "claude-sonnet-4-6", "max_tokens"),
        )) {
            val row = model(id, """{"context_length":8093,"max_input_tokens":5000}""", provider)
            assertEquals(8093, row.model.json().getInt("context"))
            val payload = workCompletionRequest(row.model, body, "low")
            assertTrue(payload.getInt(output) in 7900 until 8093)
            val auxiliary = workCompletionRequest(row.model, body, "low", auxiliary = true)
            assertTrue(auxiliary.getInt(output) in 7900 until 8093)
        }
        val big = model("gpt-6.2-astra", """{"context_window":1104321}""").model
        assertEquals(1_104_321, big.json().getInt("context"))
        val longBody = JSONObject().put("messages", JSONArray().put(chatJson("role" to "user",
            "content" to "x".repeat(90_000)))).put("max_tokens", 32768)
        assertEquals(32768, workCompletionRequest(big, longBody, "low").getInt("max_output_tokens"))
        val small = big.copy(context = 8192)
        // This repetitive text can cost far less than the byte estimate on a real tokenizer.
        val longRequest = workCompletionRequest(small, longBody, "low")
        assertEquals(8192, longRequest.getInt("max_output_tokens"))
        assertTrue(longRequest.getJSONArray("input").toString().contains("x".repeat(90_000)))
        val unknown = model("custom-without-advertised-capacity").model
        assertFalse(unknown.json().has("context"))
        assertEquals(32768, workCompletionRequest(unknown, longBody, "low").getInt("max_completion_tokens"))
    }

    @Test
    fun workKeepsProviderOutputAndReasoningWithinTheirSeparateLimits() {
        fun request(text: String = "test") = chatJson("messages" to JSONArray()
            .put(chatJson("role" to "user", "content" to text)), "max_tokens" to 32768)
        val gemini = model("gemini-custom", """{"inputTokenLimit":8192,"outputTokenLimit":6000}""", ApiProvider.GEMINI).model
        assertEquals(8192, gemini.context)
        assertEquals(6000, gemini.json().getInt("maxOutput"))
        assertEquals(6000, workCompletionRequest(gemini, request("x".repeat(18000)), "low").getInt("max_tokens"))

        val router = model("routed", """{"top_provider":{"context_length":32000,"max_completion_tokens":768}}""",
            ApiProvider.OPENROUTER).model
        assertEquals(768, workCompletionRequest(router, request(), "low").getInt("max_tokens"))
        val openai = model("legacy-chat", """{"context_window":65536,"max_output_tokens":6000}""").model
        val chat = workCompletionRequest(openai, request(), "low")
        assertEquals(6000, chat.getInt("max_completion_tokens"))
        assertFalse(chat.has("max_tokens"))
        val haiku = model("claude-haiku-4-5-20251001", """{"context_window":20000,"max_tokens":2900}""", ApiProvider.CLAUDE).model
        val thinking = workCompletionRequest(haiku, request(), "high")
        assertEquals(2900, thinking.getInt("max_tokens"))
        assertTrue(thinking.getJSONObject("thinking").getInt("budget_tokens") in 1024 until 2900)
        assertThrows(IllegalArgumentException::class.java) {
            workCompletionRequest(haiku.copy(maxOutput = 1024), request(), "high")
        }
        val compact = workCompletionRequest(openai, request().put("_usageFeature", "compaction").put("max_tokens", 256), "max")
        assertEquals(256, compact.getInt("max_completion_tokens"))
    }

    @Test
    fun listMetadataAndEffortAreIndependent() {
        val kimi =
            model(
                "kimi-new",
                """{"supports_image_in":false,"supports_video_in":true,"supports_reasoning":true,"context_length":125000}""",
                ApiProvider.KIMI,
            )
        assertEquals(listOf("auto"), kimi.model.effort)
        assertTrue("推理" in kimi.labels && "视频输入" in kimi.labels)
        assertEquals(false, kimi.support[Operation.VISION])
        assertEquals(125000, kimi.model.context)
        val claude =
            model(
                "new",
                """{"type":"model","capabilities":{"image_input":{"supported":true},"pdf_input":{"supported":true},"effort":{"low":{"supported":true},"high":{"supported":false},"max":{"supported":true}}}}""",
                ApiProvider.CLAUDE,
            )
        assertTrue("PDF 输入" in claude.labels)
        assertEquals(listOf("low", "max"), claude.model.effort)
        val ark =
            model(
                "new",
                """{"modalities":{"input_modalities":["text","image"],"output_modalities":["text"]},"features":{"tools":{"function_calling":false}},"effort":{"supported_levels":["low","high"]}}""",
            )
        assertEquals(listOf("low", "high"), ark.model.effort)
        assertTrue(ark.model.vision)
        assertFalse(ark.agent)
    }

    @Test
    fun paginatedNativeCatalogsUseTheConfiguredOrigin() {
        fun discover(address: String, pages: Map<String, String>): List<JSONObject> {
            val info =
                CredentialInfo("id", "test", "", false, ApiProvider.OPENAI, address = address)
            val paths = mutableListOf<String>()
            val list =
                discoverModels(ApiCredential(info, "fixture"), true) { key, path, _, post ->
                    assertEquals(info.catalogHost(), key.info.catalogHost())
                    assertFalse(post)
                    paths.add(path)
                    val body = pages.getValue(path)
                    object : HttpURLConnection(URL("https://fixture.invalid")) {
                        override fun connect() {}

                        override fun disconnect() {}

                        override fun usingProxy() = false

                        override fun getResponseCode() = 200

                        override fun getInputStream() = body.byteInputStream()
                    }
                }
            assertEquals(pages.keys.toList(), paths)
            return list.completionObjects()
        }
        val google =
            discover(
                "https://generativelanguage.googleapis.com/v1beta/openai",
                linkedMapOf(
                    "/models?pageSize=100" to
                        """{"models":[{"name":"models/ge","supportedGenerationMethods":["embedContent"]}],"nextPageToken":"x/y"}""",
                    "/models?pageSize=100&pageToken=x%2Fy" to
                        """{"models":[{"name":"models/flash","thinking":true}]}""",
                ),
            )
        assertEquals("ge", google.first().getString("id"))
        assertTrue("向量嵌入" in ModelMetadata(google.first()).labels())
        val qwen =
            discover(
                "https://work.cn-beijing.maas.aliyuncs.com/compatible-mode/v1",
                linkedMapOf(
                    "/models?page_size=100&page_no=1" to
                        """{"output":{"total":2,"models":[{"model":"q","features":["function-calling"],"inference_metadata":{"request_modality":["Image"]}}]}}""",
                    "/models?page_size=100&page_no=2" to
                        """{"output":{"total":2,"models":[{"model":"z"}]}}""",
                ),
            )
        assertEquals("q", qwen.first().getString("id"))
        assertEquals(listOf("image"), ModelMetadata(qwen.first()).inputs)
        assertEquals(true, ModelMetadata(qwen.first()).functions)
        val routers =
            discover(
                "https://openrouter.ai/api/v1",
                mapOf(
                    "/models?output_modalities=all" to
                        """{"data":[{"id":"art","architecture":{"output_modalities":["image"]},"supported_parameters":[]}]}""",
                ),
            )
        assertEquals(listOf("image"), ModelMetadata(routers.single()).outputs)
        assertEquals(false, ModelMetadata(routers.single()).functions)
        val mistral =
            discover(
                "https://api.mistral.ai/v1",
                mapOf(
                    "/models" to
                        """[{"id":"m","capabilities":{"vision":true,"function_calling":false}}]""",
                ),
            )
        assertEquals(false, ModelMetadata(mistral.single()).functions)
    }

    @Test
    fun discoveryOnlyReadsMetadataAndPreservesListMembership() {
        val key = ApiCredential(CredentialInfo("k", "k", "", false, ApiProvider.GROK), "fixture")
        val paths = mutableListOf<String>()
        val rows =
            discoverModels(key, true) { requested, path, _, post ->
                assertSame(key, requested)
                assertFalse(post)
                paths.add(path)
                val body =
                    when (path) {
                        "/models" -> """{"data":[{"id":"visible"}]}"""
                        "/language-models" ->
                            """{"models":[{"id":"visible","output_modalities":["text"]},{"id":"other"}]}"""
                        "/image-generation-models" -> """{"models":[]}"""
                        else -> error(path)
                    }
                object : HttpURLConnection(URL("https://example.invalid")) {
                    override fun connect() {}

                    override fun usingProxy() = false

                    override fun disconnect() {}

                    override fun getResponseCode() = 200

                    override fun getInputStream() = body.byteInputStream()
                }
            }
        assertEquals(3, paths.size)
        assertEquals(1, rows.length())
        assertEquals("text", rows.getJSONObject(0).getJSONArray("output_modalities").getString(0))
    }
}

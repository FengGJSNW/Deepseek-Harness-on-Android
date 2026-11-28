package dev.deepseek.mobile

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ApiProvidersTest {
    private fun credential(
        provider: ApiProvider,
        vararg capabilities: ApiCapability,
        selected: Boolean = false,
    ) =
        CredentialInfo(
            provider.id + capabilities.joinToString { it.id },
            provider.title,
            "••••••••",
            selected,
            provider,
            capabilities.toSet(),
        )

    @Test
    fun legacyDeepSeekCredentialsEnableChatAndEachCapabilityUsesItsOwnProvider() {
        val chat = credential(ApiProvider.OPENAI, ApiCapability.CHAT, selected = true)
        val image = credential(ApiProvider.OPENAI, ApiCapability.IMAGE)
        val kimi = credential(ApiProvider.KIMI, ApiCapability.CHAT)
        val credentials = listOf(chat, image, kimi)
        assertEquals(setOf(ApiCapability.CHAT), credentialCapabilities(null, ApiProvider.DEEPSEEK))
        assertTrue(credentialCapabilities(JSONArray(), ApiProvider.OPENAI).isEmpty())
        assertNull(credentialFor(credentials, ApiProvider.KIMI, ApiCapability.IMAGE))
        assertEquals(image, credentialFor(credentials, ApiProvider.OPENAI, ApiCapability.IMAGE))
        assertEquals(chat, credentialFor(credentials, ApiProvider.OPENAI, ApiCapability.CHAT))
        assertEquals(
            setOf(ApiProvider.OPENAI, ApiProvider.KIMI),
            ApiModels.available(credentials).map { it.provider }.toSet(),
        )
        assertTrue(ApiModels.available(listOf(image)).isEmpty())
    }

    @Test
    fun effortAndAcceleratedRequestsFollowTheSelectedModel() {
        val openai = ApiModels.get("gpt-6.2-sol")
        val request = completionRequest(openai, prompt(), "medium", ApiSpeed.ULTRAFAST)
        assertEquals("ultrafast", request.getString("service_tier"))
        assertEquals("medium", request.getJSONObject("reasoning").getString("effort"))
        assertFalse(request.getBoolean("store"))
        assertEquals(
            "fast",
            completionRequest(openai, prompt(), "high", ApiSpeed.FAST).getString("service_tier"),
        )
        assertEquals(
            "default",
            completionRequest(ApiModels.get("gpt-5.4-mini"), prompt(), "off", ApiSpeed.ULTRAFAST)
                .getString("service_tier"),
        )
        assertEquals("low", openai.normalizeEffort("off"))
        assertEquals("max", openai.wireEffort("ultra"))
        assertEquals("high", ApiModels.get(ApiModels.FLASH).normalizeEffort("medium"))
        val kimi =
            completionRequest(ApiModels.get("kimi-k3"), prompt(), "medium", ApiSpeed.ULTRAFAST)
        assertEquals("low", kimi.getString("reasoning_effort"))
        assertFalse(kimi.has("thinking"))
        assertFalse(kimi.has("service_tier"))
        val claude = completionRequest(ApiModels.get("claude-sonnet-4-6"), prompt(), "max")
        assertEquals("max", claude.getJSONObject("output_config").getString("effort"))
        assertEquals("adaptive", claude.getJSONObject("thinking").getString("type"))
    }

    @Test
    fun claudeThinkingSignaturesAndFragmentedToolArgumentsSurviveReplay() {
        val model = ApiModels.get("claude-sonnet-4-6")
        val frames =
            listOf(
                """{"type":"message_start","message":{"usage":{"input_tokens":5,"cache_read_input_tokens":20}}}""",
                """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"考虑一下"}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"opaque"}}""",
                """{"type":"content_block_stop","index":0}""",
                """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_1","name":"generate_image","input":{}}}""",
                """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"provider\":\"openai\","}}""",
                """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"\"prompt\":\"tree\"}"}}""",
                """{"type":"content_block_stop","index":1}""",
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":3}}""",
                """{"type":"message_stop"}""",
            )
        assertThrows(IllegalStateException::class.java) { decode(model, frames.dropLast(1)) }
        val reply = decode(model, frames)
        val assistant = reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val args =
            assistant
                .getJSONArray("tool_calls")
                .getJSONObject(0)
                .getJSONObject("function")
                .getString("arguments")
        assertEquals("openai", JSONObject(args).getString("provider"))
        assertEquals(25, reply.getJSONObject("usage").getInt("prompt_tokens"))
        val next = prompt()
        next
            .getJSONArray("messages")
            .put(assistant)
            .put(
                JSONObject()
                    .put("role", "tool")
                    .put("tool_call_id", "toolu_1")
                    .put("content", "done"),
            )
        val turns = completionRequest(model, next, "high").getJSONArray("messages")
        val content = turns.getJSONObject(1).getJSONArray("content")
        assertEquals("opaque", content.getJSONObject(0).getString("signature"))
        assertEquals("tool_use", content.getJSONObject(1).getString("type"))
        assertEquals(
            "tool_result",
            turns.getJSONObject(2).getJSONArray("content").getJSONObject(0).getString("type"),
        )
    }

    @Test
    fun responsesNeedTerminalEventAndPreserveFunctionCallIds() {
        val model = ApiModels.get("gpt-6.2-sol")
        val output =
            """{
          "type":"response.completed","response":{"status":"completed","output":[
            {"type":"reasoning","id":"rs_1","summary":[],"encrypted_content":"opaque"},
            {"type":"function_call","id":"fc_1","call_id":"call_1","name":"call_model",
             "arguments":"{}","status":"completed"}],
            "usage":{"input_tokens":10,"output_tokens":5,"input_tokens_details":{"cached_tokens":4}}
          }}"""
                .replace("\n", "")
        val delta = """{"type":"response.output_text.delta","delta":"draft"}"""
        assertThrows(IllegalStateException::class.java) { decode(model, listOf(delta)) }
        val reply = decode(model, listOf(delta, output))
        val assistant = reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        assertEquals(
            "call_1",
            assistant.getJSONArray("tool_calls").getJSONObject(0).getString("id"),
        )
        assertEquals(4, reply.getJSONObject("usage").getInt("prompt_cache_hit_tokens"))
        val next = prompt()
        next
            .getJSONArray("messages")
            .put(assistant)
            .put(
                JSONObject()
                    .put("role", "tool")
                    .put("tool_call_id", "call_1")
                    .put("content", "other model answer"),
            )
        val gpt = completionRequest(model, next, "low").getJSONArray("input")
        assertEquals("opaque", gpt.getJSONObject(1).getString("encrypted_content"))
        assertEquals("call_1", gpt.getJSONObject(3).getString("call_id"))
        val grok = completionRequest(ApiModels.get("grok-4.7"), next, "low").getJSONArray("input")
        assertFalse(grok.toString().contains("encrypted_content"))
        assertEquals("call_1", grok.getJSONObject(2).getString("call_id"))
    }

    @Test
    fun imageAndSpeechUseSeparateOfficialEndpoints() {
        val image = mediaRequest(ApiProvider.OPENAI, ApiCapability.IMAGE, "a tree")
        assertEquals("/images/generations", image.path)
        assertEquals("gpt-image-2.6-flare", image.body.getString("model"))
        assertEquals(1, image.body.getInt("n"))
        assertEquals(
            "/v1/tools/tts",
            mediaRequest(ApiProvider.DEEPSEEK, ApiCapability.SPEECH, "你好").path,
        )
        assertThrows(IllegalArgumentException::class.java) {
            mediaRequest(ApiProvider.CLAUDE, ApiCapability.IMAGE, "a tree")
        }
    }

    private fun prompt() =
        JSONObject()
            .put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", "test")),
            )

    private fun decode(model: ApiModel, frames: List<String>) = runBlocking {
        val reader = frames.joinToString("\n\n") { "data: $it" }.reader().buffered()
        readCompletion(reader, {}, model.decoder()) { _, _ -> }
    }
}

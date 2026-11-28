package dev.deepseek.mobile

import android.app.Application
import java.io.ByteArrayInputStream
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
class ModelSpeedCapabilityTest {
    private fun model(
        id: String,
        provider: ApiProvider = ApiProvider.OPENAI,
        address: String = "",
    ): ApiModel {
        val key = CredentialInfo("speed-fixture", "fixture", "", false, provider, address = address)
        val inventory = JSONArray().put(JSONObject().put("id", id))
        return connectedModels(
                key,
                JSONObject().put("inventory", JSONObject().put(key.id, inventory)),
                emptySet(),
            )
            .first { it.model.id == id }
            .model
    }

    private fun prompt() =
        JSONObject()
            .put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", "fixture")),
            )

    @Test
    fun syncedAstraAndSolRetainAllSupportedTiersInRealRequests() {
        for (id in listOf("gpt-6-astra", "gpt-6.1-sol", "gpt-6.2-astra", "gpt-6.2-sol")) {
            val model = model(id)
            assertEquals(ApiSpeed.entries.toList(), model.speeds)
            for (speed in ApiSpeed.entries) {
                val request = completionRequest(model, prompt(), "high", speed)
                assertEquals(id, request.getString("model"))
                assertEquals(speed.id, request.getString("service_tier"))
            }
        }
    }

    @Test
    fun fastOnlyModelsAndDocumentedSnapshotsDoNotAcquireUltrafast() {
        for (id in
            listOf(
                "gpt-6.1-terra",
                "gpt-6-luna",
                "gpt-6-sol",
                "gpt-5.6-sol",
                "gpt-5.4-mini",
                "gpt-5-mini-2025-08-07",
            )) {
            val model = model(id)
            assertEquals(listOf(ApiSpeed.STANDARD, ApiSpeed.FAST), model.speeds)
            assertEquals(
                "fast",
                completionRequest(model, prompt(), "high", ApiSpeed.FAST).getString("service_tier"),
            )
            assertEquals(
                "default",
                completionRequest(model, prompt(), "high", ApiSpeed.ULTRAFAST)
                    .getString("service_tier"),
            )
        }
    }

    @Test
    fun unknownLookalikesFineTunesAndDynamicProxyModelsStayStandardOnly() {
        for (id in
            listOf(
                "gpt-6.1-astra",
                "gpt-6.2-terra",
                "gpt-6-astra-fast",
                "ft:gpt-6-astra:fixture",
                "gpt-5.4-nano",
            )) {
            assertEquals(id, listOf(ApiSpeed.STANDARD), model(id).speeds)
        }
        assertEquals(
            listOf(ApiSpeed.STANDARD),
            model("gpt-6-astra", address = "https://proxy.example/v1").speeds,
        )
        assertEquals(
            listOf(ApiSpeed.STANDARD),
            connectedModelSpeeds(
                ApiProvider.OPENAI,
                "api.openai.com",
                "gpt-6-astra",
                null,
                JSONObject().put("responses", false),
            ),
        )
    }

    @Test
    fun otherProvidersCannotInheritTiersFromAnOpenAiName() {
        for (provider in ApiProvider.entries.filter { it != ApiProvider.OPENAI }) {
            val row = model("gpt-6-astra", provider)
            assertEquals(provider.title, listOf(ApiSpeed.STANDARD), row.speeds)
            assertFalse(completionRequest(row, prompt(), "off", ApiSpeed.FAST).has("service_tier"))
        }
        for (model in ApiModels.all.filter { it.provider != ApiProvider.OPENAI }) {
            assertEquals(listOf(ApiSpeed.STANDARD), model.speeds)
            assertFalse(
                completionRequest(model, prompt(), "high", ApiSpeed.ULTRAFAST).has("service_tier"),
            )
        }
    }

    @Test
    fun existingBuiltInCompatibleConnectionBehaviorIsRetained() {
        val row = model("gpt-6.2-astra", address = "https://proxy.example/v1")
        assertEquals(ApiModels.get("gpt-6.2-astra").speeds, row.speeds)
    }

    @Test
    fun coldLoadRetainsKnownPreferenceButEffectiveModelRechecksSupport() {
        val stored = JSONObject().put("speed", "ultrafast").toString()
        val restored = ApiSpeed.saved(JSONObject(stored).getString("speed"))
        assertEquals(ApiSpeed.ULTRAFAST, restored)
        assertEquals(ApiSpeed.ULTRAFAST, model("gpt-6-astra").speed(restored.id))
        assertEquals(ApiSpeed.STANDARD, model("gpt-6.1-terra").speed(restored.id))
        assertEquals(
            ApiSpeed.STANDARD,
            model("gpt-6-astra", address = "https://proxy.example/v1").speed(restored.id),
        )
        assertEquals(ApiSpeed.STANDARD, ApiSpeed.saved("future-unknown-tier"))
        assertEquals(ApiSpeed.STANDARD, ApiSpeed.saved(""))
    }

    @Test
    fun unavailableTierRemainsAnExplicitFailureWithoutModelFallback() {
        val connection =
            object : HttpURLConnection(URL("https://api.openai.com/v1/responses")) {
                override fun connect() = Unit

                override fun disconnect() = Unit

                override fun usingProxy() = false

                override fun getResponseCode() = 400

                override fun getErrorStream() =
                    ByteArrayInputStream(
                        """{"error":{"code":"unsupported_service_tier"}}""".toByteArray(),
                    )
            }
        val error =
            assertThrows(ProviderFailure::class.java) {
                connection.requireSuccess(ApiProvider.OPENAI, ApiSpeed.ULTRAFAST)
            }
        assertTrue(error.message.orEmpty().contains("所选加速档位不可用"))
        assertFalse(error.canTryNextModel)
    }
}

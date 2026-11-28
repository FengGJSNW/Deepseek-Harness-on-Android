package dev.deepseek.mobile

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConnectionRestartTest {
    @Test
    fun legacyChoicesSurviveColdStartAndSynchronization() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val prefs = app.getSharedPreferences("qa-collaboration-cold-start", Context.MODE_PRIVATE)
        val isolated =
            object : ContextWrapper(app) {
                override fun getSharedPreferences(name: String, mode: Int) = prefs
            }
        val phase = InstrumentationRegistry.getArguments().getString("phase")
        val keys = KeyStore(isolated)
        val config = ModelConnections(isolated)
        if (phase != "check") {
            prefs.edit().clear().commit()
            val main = keys.save("fixture-cold-start-0001", "个人连接")
            val art =
                keys.save(
                    "fixture-cold-start-0002",
                    "图片连接",
                    ApiProvider.OPENAI,
                    setOf(ApiCapability.IMAGE),
                )
            // The old format recorded a fixed child ID in the session and visibility separately.
            instrumentation.runOnMainSync {
                AssistantState.sessions.clear()
                AssistantState.sessions.add(Conversation().apply { childModel = ApiModels.PRO })
                ExperienceSettings.hiddenModels = setOf(ApiModels.PRO)
            }
            val state = config.load(keys.list())
            assertTrue(state.models.single { it.ref == main + "::" + ApiModels.PRO }.authorized)
            config.change(keys.list(), "model", main + "::" + ApiModels.PRO, "visible", false)
            prefs.edit().putString("main-fixture", main).putString("art-fixture", art).commit()
            if (phase == "seed") return
        }
        try {
            val id = prefs.getString("main-fixture", null)!!
            val art = prefs.getString("art-fixture", null)!!
            val list = keys.list()
            assertEquals("fixture-cold-start-0001", keys.forConnectionTest(id).secret)
            assertFalse(list.single { it.id == id }.selected)
            config.sync(
                list.single { it.id == id },
                JSONArray()
                    .put(JSONObject().put("id", ApiModels.PRO))
                    .put(JSONObject().put("id", ApiModels.FLASH)),
            )
            val policy = config.load(list)
            val pro = policy.main(ApiModels.PRO, id)!!
            assertTrue(pro.authorized)
            assertFalse(pro.visible)
            assertEquals(id + "::" + ApiModels.FLASH, policy.firstChat()?.ref)
            assertEquals(art, policy.requireTarget(Operation.IMAGE).connection.id)
            assertNull(policy.target(Operation.SPEAK))
            assertFalse(policy.requireTarget(Operation.IMAGE).agent)
        } finally {
            prefs.edit().clear().commit()
        }
    }
}

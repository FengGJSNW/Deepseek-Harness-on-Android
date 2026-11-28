package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ModelConnectionsTest {
    private val ctx
        get() = ApplicationProvider.getApplicationContext<Context>()

    private val keys =
        listOf(
            CredentialInfo("personal", "个人", "****", true),
            CredentialInfo("work", "工作", "****", false),
            CredentialInfo(
                "art",
                "画室",
                "****",
                true,
                ApiProvider.OPENAI,
                setOf(ApiCapability.IMAGE),
            ),
        )
    private lateinit var store: ModelConnections

    @Before
    fun setup() {
        ctx.getSharedPreferences("credentials", 0).edit().clear().commit()
        AssistantState.sessions.clear()
        ExperienceSettings.hiddenModels = emptySet()
        store = ModelConnections(ctx)
    }

    private fun state() = store.load(keys)

    private fun grant(ref: String, yes: Boolean = true) =
        store.change(keys, "model", ref, "worker", yes)

    private fun job(goal: String, tools: Set<String> = emptySet()) =
        Delegation(goal, "", tools, "standard", 4096)

    @Test
    fun upgradeDistinguishesAnExplicitChildFromAlwaysSavedDefaults() {
        AssistantState.sessions.add(Conversation().apply { childModel = ApiModels.PRO })
        ExperienceSettings.hiddenModels = setOf(ApiModels.PRO)
        val policy = state()
        assertEquals(
            listOf("personal::" + ApiModels.PRO),
            policy.models.filter { it.authorized }.map { it.ref },
        )
        assertEquals("art::gpt-image-2.6-flare", policy.target(Operation.IMAGE)?.ref)
        assertNull(policy.target(Operation.SPEAK))
        assertFalse(policy.models.first { it.ref == "personal::" + ApiModels.PRO }.visible)
        grant("personal::" + ApiModels.PRO, false)
        assertFalse(ModelConnections(ctx).load(keys).models.any { it.authorized })
    }

    @Test
    fun outerToolCanDropBeforeBetweenOrAfterInnerTools() {
        for ((x, index) in listOf(2f to 0, 48f to 1, 144f to 3)) {
            val shelf = ToolShelf(listOf("attach"), ToolIds) { _, _ -> }
            shelf.capacity = 1
            shelf.home = androidx.compose.ui.geometry.Rect(0f, 110f, 44f, 154f)
            shelf.measuredCard = androidx.compose.ui.geometry.Rect(0f, 0f, 184f, 48f)
            shelf.start("attach", shelf.home.center, shelf.home.center)
            shelf.finger = androidx.compose.ui.geometry.Offset(x, 24f)
            shelf.release()
            assertEquals(index, shelf.remaining.indexOf("attach"))
        }
    }

    @Test
    fun mainOrderAndPermissionPersistIndependentlyOfWorkers() {
        val row = state().options(Operation.CHAT).last()
        val first = state().firstChat()!!
        grant(row.ref)
        store.change(keys, "moveTarget", row.ref, "chat", false, first.ref)
        assertEquals(row.ref, ModelConnections(ctx).load(keys).firstChat()?.ref)
        store.change(keys, "model", row.ref, "visible", false)
        val updated = ModelConnections(ctx).load(keys)
        assertNotEquals(row.ref, updated.firstChat()?.ref)
        assertTrue(updated.models.single { it.ref == row.ref }.authorized)
    }

    @Test
    fun freshInventoryPrecedesHandOrderedModelsWithoutReorderingThemAgainOnRefresh() {
        val key = keys.first()
        val flash = key.id + "::" + ApiModels.FLASH
        val pro = key.id + "::" + ApiModels.PRO
        store.change(keys, "moveTarget", pro, "chat", false, flash)
        val rows = JSONArray()
        for (id in listOf(ApiModels.FLASH, ApiModels.PRO, "deepseek-v5.1-flash", "deepseek-v5.1-pro"))
            rows.put(JSONObject().put("id", id).put("capabilities", JSONObject().put("chat", true)))
        val expected = listOf("deepseek-v5.1-pro", "deepseek-v5.1-flash", ApiModels.PRO, ApiModels.FLASH)
        repeat(2) {
            store.sync(key, rows)
            assertEquals(expected, ModelConnections(ctx).load(keys).options(Operation.CHAT)
                .filter { it.connection.id == key.id }.map { it.model.id })
        }
    }

    @Test
    fun disabledLegacyUseAndAmbiguousToolsNeverGrantAccess() {
        AssistantState.sessions.add(Conversation().apply { childModel = "gpt-6.2-sol" })
        val policy = store.load(keys + keys.last().copy(id = "art2", selected = false))
        assertFalse(policy.models.any { it.authorized })
        assertNull(policy.target(Operation.IMAGE))
        assertNull(policy.main("gpt-6.2-sol", "art"))
    }

    @Test
    fun selectsByTaskAndRechecksTheExactAuthorizedConnection() {
        state()
        val flash = "work::" + ApiModels.FLASH
        val pro = "personal::" + ApiModels.PRO
        grant(flash)
        grant(pro)
        val queued = AgentScheduler.choose(state(), job("提取字段"), emptySet())
        assertEquals(flash, queued.ref)
        assertEquals(pro, AgentScheduler.choose(state(), job("跨文件分析"), emptySet()).ref)
        grant(flash, false)
        assertThrows(IllegalStateException::class.java) {
            AgentScheduler.choose(state(), job("提取字段"), emptySet(), queued.ref)
        }
        assertEquals(pro, AgentScheduler.choose(state(), job("提取字段"), emptySet()).ref)
        assertThrows(IllegalArgumentException::class.java) {
            AgentScheduler.choose(state(), job("操作文件", setOf("workspace")), emptySet())
        }
        grant(pro, false)
        assertThrows(IllegalStateException::class.java) {
            AgentScheduler.choose(state(), job("分析"), emptySet())
        }
        assertNotNull(state().main(ApiModels.PRO, "personal"))
    }

    @Test
    fun refreshAndRestartKeepChoicesAndBindingsIndependent() {
        state()
        val ref = "personal::" + ApiModels.FLASH
        grant(ref)
        store.change(keys, "model", ref, "visible", false)
        val rows =
            JSONArray()
                .put(
                    JSONObject()
                        .put("id", ApiModels.FLASH)
                        .put("capabilities", JSONObject().put("vision", false)),
                )
                .put(
                    JSONObject()
                        .put("id", "new-model")
                        .put("context_window", 16384)
                        .put(
                            "capabilities",
                            JSONObject().put("chat", true).put("tool_calling", true),
                        ),
                )
        store.sync(keys.first(), rows)
        val restarted = ModelConnections(ctx).load(keys)
        val row = restarted.models.single { it.ref == ref }
        assertFalse(row.visible)
        assertTrue(row.authorized)
        assertFalse(row.allows(Operation.VISION))
        assertNotEquals(ref, restarted.firstChat()?.ref)
        val newRow = restarted.models.single { it.model.id == "new-model" }
        assertFalse(newRow.authorized)
        assertNull(newRow.support[Operation.VISION])
        val art = restarted.requireTarget(Operation.IMAGE)
        assertFalse(art.agent)
        assertThrows(IllegalArgumentException::class.java) { grant(art.ref) }
        assertThrows(IllegalArgumentException::class.java) {
            store.change(keys, "model", ref, "vision", true)
        }
        store.change(keys, "model", art.ref, Operation.IMAGE.field, false)
        assertThrows(IllegalStateException::class.java) { state().requireTarget(Operation.IMAGE) }
        store.change(keys, "binding", "off", Operation.IMAGE.field, false)
        assertTrue(ModelConnections(ctx).load(keys).routes[Operation.IMAGE].orEmpty().isEmpty())
    }
    @Test fun versionOneBindingBecomesOrderedOptIns() {
        val additional = keys + keys.last().copy(id="backup")
        val a = "art::gpt-image-2.6-flare"
        val b = "backup::gpt-image-2.6-flare"
        ctx.getSharedPreferences("credentials",0).edit().putString("model-policy",
            JSONObject().put("version",1).put("bindings",JSONObject().put("image_generation",a).put("speech","off")).toString()).commit()
        val op = Operation.IMAGE
        assertEquals(listOf(a),store.load(additional).targets(op).map { it.ref })
        assertNull(store.load(additional).target(Operation.SPEAK))
        store.change(additional,"enableTarget",b,op.field,true)
        store.change(additional,"moveTarget",b,op.field,false,a)
        assertEquals(listOf(b,a),ModelConnections(ctx).load(additional).targets(op).map { it.ref })
        store.change(additional,"enableTarget",b,op.field,false)
        assertEquals(a,store.load(additional).requireTarget(op).ref)
        store.change(additional,"enableTarget",a,op.field,false)
        assertNull(store.load(additional).target(op))
    }
}

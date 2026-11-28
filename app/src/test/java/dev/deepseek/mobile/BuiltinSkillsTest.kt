package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.deepseek.mobile.harness.SkillStore
import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    shadows = [PosixAtomicFileShadow::class],
)
class BuiltinSkillsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root
        get() = File(context.filesDir, "harness/skills")

    private val name = "dsha-documents"
    private val id = "builtin:$name"

    @Before
    fun resetSkills() {
        check(!root.exists() || root.deleteRecursively())
    }

    @Test
    fun defaultsAreIndexOnlyAndDoNotCopyAssetsOnRepeatedDiscovery() {
        repeat(3) {
            val store = SkillStore(context)
            val skills = store.list()
            assertEquals(6, skills.size)
            assertTrue(skills.all { it.builtin && it.enabled && it.projectId.isEmpty() })
            val catalog = store.catalog("") { true }
            assertEquals(11, catalog.length())
            for (index in 0 until catalog.length()) {
                val row = catalog.getJSONObject(index)
                assertEquals(setOf("name", "description"), row.keys().asSequence().toSet())
            }
            skills.forEach { skill ->
                val body = store.read("", skill.name, "SKILL.md", 0)
                assertTrue(body.getBoolean("builtin"))
                assertTrue(body.getString("text").contains("name: ${skill.name}"))
                assertEquals(body.getString("text"), store.preview(skill.id))
            }
            assertTrue(root.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun disabledAndRemovedChoicesSurviveRecreationAndReadsRespectThem() {
        val store = SkillStore(context)
        store.enable(id, false)
        store.remove("builtin:dsha-pdf")
        val reopened = SkillStore(context)
        assertFalse(reopened.list().single { it.id == id }.enabled)
        assertFalse(reopened.list().any { it.name == "dsha-pdf" })
        assertFalse(reopened.catalog("") { true }.names().contains(name))
        assertThrows(IllegalArgumentException::class.java) {
            reopened.read("", name, "SKILL.md", 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            reopened.read("", "dsha-pdf", "SKILL.md", 0)
        }
        assertTrue(reopened.preview(id).contains("name: $name"))
        assertEquals(listOf(".builtin-state.json"), root.listFiles().orEmpty().map { it.name })
    }

    @Test
    fun customGlobalOverrideStaysDisabledAcrossRestartAndManualRestore() {
        val store = SkillStore(context)
        val custom = store.install(document("custom global").byteInputStream(), "")
        assertFalse(custom.enabled)
        repeat(2) {
            val reopened = SkillStore(context)
            val item = reopened.list().single { it.name == name }
            assertEquals(custom.id, item.id)
            assertFalse(item.builtin)
            assertFalse(reopened.catalog("") { true }.names().contains(name))
            assertThrows(IllegalArgumentException::class.java) {
                reopened.read("", name, "SKILL.md", 0)
            }
            reopened.restoreBuiltins()
        }
        store.enable(custom.id, true)
        assertTrue(store.read("", name, "SKILL.md", 0).getString("text").contains("custom global"))
        assertFalse(store.read("", name, "SKILL.md", 0).optBoolean("builtin"))
        assertThrows(IllegalStateException::class.java) {
            store.install(document("duplicate").byteInputStream(), "")
        }
    }

    @Test
    fun disabledProjectOverrideDoesNotFallBackToGlobalOrBuiltin() {
        val store = SkillStore(context)
        val custom = store.install(document("project copy").byteInputStream(), "project-a")
        assertFalse(store.catalog("project-a") { true }.names().contains(name))
        assertTrue(store.read("project-b", name, "SKILL.md", 0).getBoolean("builtin"))
        assertThrows(IllegalArgumentException::class.java) {
            store.read("project-a", name, "SKILL.md", 0)
        }
        store.install(document("global copy").byteInputStream(), "", enable = true)
        assertFalse(store.catalog("project-a") { true }.names().contains(name))
        assertTrue(
            store.read("project-b", name, "SKILL.md", 0).getString("text").contains("global copy"),
        )
        store.enable(custom.id, true)
        assertTrue(
            store.read("project-a", name, "SKILL.md", 0).getString("text").contains("project copy"),
        )
    }

    @Test
    fun overrideRemovalKeepsPreviousBuiltinTombstoneUntilExplicitRestore() {
        val store = SkillStore(context)
        store.remove(id)
        val custom = store.install(document("replacement").byteInputStream(), "", enable = true)
        store.remove(custom.id)
        assertFalse(SkillStore(context).catalog("") { true }.names().contains(name))
        store.restoreBuiltins()
        val restored = SkillStore(context).list().single { it.name == name }
        assertTrue(restored.builtin && restored.enabled)
        assertFalse(File(root, custom.id).exists())
    }

    @Test
    fun assetPathsAreRestrictedAndCatalogHonorsToolPolicy() {
        val store = SkillStore(context)
        assertEquals(setOf(name), store.catalog("") { it == name }.names())
        assertEquals(0, store.catalog("") { false }.length())
        listOf("../catalog.json", "/SKILL.md", "SKILL.md/../catalog.json").forEach { path ->
            assertThrows(IllegalArgumentException::class.java) { store.read("", name, path, 0) }
        }
        val end = store.read("", name, "SKILL.md", Int.MAX_VALUE)
        assertEquals("", end.getString("text"))
        assertTrue(end.isNull("nextOffset"))
        assertEquals(store.preview(id), store.read("", name, "SKILL.md", -1).getString("text"))
        assertThrows(IllegalArgumentException::class.java) {
            store.preview("builtin:../../private")
        }
    }

    @Test
    fun corruptedBuiltinChoicesDoNotEnableSkillsOrHideCustomPackages() {
        val store = SkillStore(context)
        val custom =
            store.install(document("surviving custom").byteInputStream(), "", enable = true)
        File(root, ".builtin-state.json").writeText("broken json")
        val reopened = SkillStore(context)
        assertEquals(listOf(custom.id), reopened.list().map { it.id })
        assertNotNull(reopened.builtinIssue())
        assertEquals(6, reopened.catalog("") { true }.length())
        assertTrue(
            reopened.read("", name, "SKILL.md", 0).getString("text").contains("surviving custom"),
        )
        reopened.enable(custom.id, false)
        assertFalse(reopened.list().single().enabled)
        reopened.restoreBuiltins()
        assertEquals(6, reopened.list().size)
        assertNull(reopened.builtinIssue())
        assertFalse(reopened.list().single { it.id == custom.id }.enabled)
    }

    @Test
    fun malformedChoiceCannotSilentlyEnableBuiltinSkills() {
        val store = SkillStore(context)
        File(root, ".builtin-state.json")
            .writeText("{\"$name\":{\"enabled\":\"broken\",\"removed\":false}}")
        assertTrue(store.list().isEmpty())
        assertNotNull(store.builtinIssue())
        assertFalse(store.catalog("") { true }.names().contains(name))
        store.restoreBuiltins()
        assertTrue(store.list().all { it.enabled })
        assertNull(store.builtinIssue())
    }

    @Test
    fun newBuiltinsNeverDisplacePreviouslyDiscoverableCustomSkills() {
        val store = SkillStore(context)
        val customNames = (1..25).map { "z-custom-$it" }.toSet()
        customNames.forEach { customName ->
            val source = "---\nname: $customName\ndescription: Custom skill\n---\nCustom workflow\n"
            store.install(source.byteInputStream(), "", enable = true)
        }
        val names = store.catalog("") { true }.names()
        assertEquals(30, names.size)
        assertTrue(names.containsAll(customNames))
        assertTrue(names.contains("dsha-start"))
    }

    private fun document(body: String) =
        "---\nname: $name\ndescription: User override\n---\n\n$body\n"

    private fun JSONArray.names(): Set<String> =
        (0 until length()).map { getJSONObject(it).getString("name") }.toSet()
}

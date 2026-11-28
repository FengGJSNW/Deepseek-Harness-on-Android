package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.deepseek.mobile.harness.BuiltinToolGuides
import dev.deepseek.mobile.harness.SkillStore
import org.junit.Assert.*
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
class BuiltinToolGuidesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun guidesAreDiscoverableWithoutInstallingOrEnablingUserSkills() {
        val store = SkillStore(context)
        assertEquals(6, store.list().size)
        val catalog = store.catalog("") { true }
        assertEquals(11, catalog.length())
        for (i in 0 until catalog.length()) {
            val name = catalog.getJSONObject(i).getString("name")
            val guide = store.read("", name, "SKILL.md", 0)
            assertTrue(guide.getString("text").contains("name: $name"))
            assertTrue(guide.getBoolean("builtin"))
        }
        assertEquals(0, store.catalog("") { false }.length())
    }

    @Test
    fun arbitraryNamesAndPathsCannotReadApplicationAssets() {
        val store = SkillStore(context)
        assertThrows(IllegalArgumentException::class.java) {
            store.read("", "../../secrets", "SKILL.md", 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.read("", "dsha-mcp", "../../harness.js", 0)
        }
        val empty = store.read("", "dsha-mcp", "SKILL.md", Int.MAX_VALUE)
        assertEquals("", empty.getString("text"))
        assertTrue(empty.isNull("nextOffset"))
    }

    @Test
    fun disabledGlobalGuideOverridesNeverFallBackAfterRecreation() {
        for (guide in BuiltinToolGuides.catalog) {
            val store = SkillStore(context)
            val custom =
                store.install(document(guide.name, "custom guide").byteInputStream(), "", true)
            try {
                store.enable(custom.id, false)
                val reopened = SkillStore(context)
                assertEquals(0, reopened.catalog("") { it == guide.name }.length())
                assertThrows(IllegalArgumentException::class.java) {
                    reopened.read("", guide.name, "SKILL.md", 0)
                }
                reopened.enable(custom.id, true)
                assertTrue(
                    reopened
                        .read("", guide.name, "SKILL.md", 0)
                        .getString("text")
                        .contains("custom guide"),
                )
            } finally {
                store.remove(custom.id)
            }
            assertTrue(store.read("", guide.name, "SKILL.md", 0).getBoolean("builtin"))
        }
    }

    @Test
    fun disabledProjectGuideOverridesHideGlobalAndBuiltinOnlyInThatProject() {
        for (guide in BuiltinToolGuides.catalog) {
            val store = SkillStore(context)
            val global =
                store.install(document(guide.name, "global guide").byteInputStream(), "", true)
            val project =
                store.install(document(guide.name, "project guide").byteInputStream(), "project-a")
            try {
                val reopened = SkillStore(context)
                assertEquals(0, reopened.catalog("project-a") { it == guide.name }.length())
                assertThrows(IllegalArgumentException::class.java) {
                    reopened.read("project-a", guide.name, "SKILL.md", 0)
                }
                assertTrue(
                    reopened
                        .read("project-b", guide.name, "SKILL.md", 0)
                        .getString("text")
                        .contains("global guide"),
                )
                reopened.enable(project.id, true)
                assertTrue(
                    reopened
                        .read("project-a", guide.name, "SKILL.md", 0)
                        .getString("text")
                        .contains("project guide"),
                )
            } finally {
                store.remove(project.id)
                store.remove(global.id)
            }
        }
    }

    private fun document(name: String, body: String) =
        "---\nname: $name\ndescription: Custom guide override\n---\n\n$body\n"
}

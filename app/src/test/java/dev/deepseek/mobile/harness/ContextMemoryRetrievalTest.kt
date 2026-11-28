package dev.deepseek.mobile.harness

import android.app.Application
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import dev.deepseek.mobile.MemoryStore
import dev.deepseek.mobile.PhoneTask
import dev.deepseek.mobile.PosixAtomicFileShadow
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    shadows = [PosixAtomicFileShadow::class],
)
class ContextMemoryRetrievalTest {
    @get:Rule val directory = TemporaryFolder()

    private fun task(project: String) =
        PhoneTask(
            sessionId = UUID.randomUUID().toString(),
            text = "violet deploy",
            images = emptyList(),
            model = "test",
            effort = "low",
            access = "read",
            phoneTools = false,
            fileTools = true,
            workspace = "",
            projectId = project,
        )

    private fun context() =
        object : ContextWrapper(ApplicationProvider.getApplicationContext<Application>()) {
            override fun getFilesDir(): File = directory.root
        }

    private fun set(store: MemoryStore, scope: String, text: String, project: String = "") =
        store.write(scope, project, text, store.read(scope, project).sha256)

    @Test
    fun startupUsesBoundedRelevantMatchesAndRefreshesTheSameSession() {
        val context = context()
        val store = MemoryStore(context)
        val manager = ContextManager(context, store, PermissionManager(context))
        val task = task(UUID.randomUUID().toString())
        for (scope in listOf("global", "persona", "project")) {
            val text =
                (1..80).joinToString("\n") { index ->
                    when (index) {
                        35 -> "$scope violet deploy settings " + "x".repeat(900)
                        60 -> "$scope violet deploy checks " + "y".repeat(900)
                        80 -> "UNRELATED_FULL_TEXT_SENTINEL_$scope"
                        else -> "General record $index " + "q".repeat(100)
                    }
                }
            set(store, scope, text, if (scope == "project") task.projectId else "")
        }
        val first = manager.startup(task, checkpoint = "same-checkpoint")
        var chars = 0
        for (scope in listOf("global", "persona", "project")) {
            val metadata = first.getJSONObject(scope)
            assertFalse(metadata.has("text"))
            assertTrue(metadata.getInt("totalLines") == 80)
            chars += metadata.getString("summary").length
        }
        val matches = first.getJSONArray("memoryMatches")
        assertTrue(matches.length() in 1..4)
        for (i in 0 until matches.length()) {
            val match = matches.getJSONObject(i)
            assertTrue(match.getString("text").contains("violet deploy"))
            assertTrue(match.getInt("line") > 8)
            assertTrue(match.getString("text").length <= 900)
            chars += match.getString("text").length
        }
        assertTrue(chars <= 4000)
        assertFalse(first.toString().contains("UNRELATED_FULL_TEXT_SENTINEL"))
        val changed = set(store, "global", "Updated preference: violet deploy")
        val next = manager.startup(task, checkpoint = "same-checkpoint")
        assertEquals(changed.sha256, next.getJSONObject("global").getString("sha256"))
        assertEquals(changed.text, next.getJSONObject("global").getString("summary"))
    }

    @Test
    fun deniedScopesAndDisabledMemoryStayAbsentWhileInstructionsRemainReadable() {
        val context = context()
        val store = MemoryStore(context)
        val permissions = PermissionManager(context)
        val manager = ContextManager(context, store, permissions)
        val task = task(UUID.randomUUID().toString())
        set(store, "project", "violet deploy PRIVATE", task.projectId)
        val other = UUID.randomUUID().toString()
        set(store, "project", "violet deploy OTHER_PROJECT", other)
        manager.saveUserInstruction(
            "global",
            "",
            "User-owned instruction",
            manager.instruction("global").getString("sha256"),
        )
        permissions.saveFromUser(
            JSONArray()
                .put(
                    PermissionRule(
                            scope = PermissionScope.GLOBAL,
                            capability = Capability.MEMORY_READ,
                            resource = "project:${task.projectId}",
                            effect = PermissionEffect.DENY,
                        )
                        .json(),
                )
                .toString(),
        )
        val allowed = manager.startup(task)
        assertFalse(allowed.has("project"))
        assertFalse(allowed.toString().contains("PRIVATE"))
        assertFalse(manager.searchMemory(task, "violet").toString().contains("OTHER_PROJECT"))
        val disabled = manager.startup(task, includeMemory = false)
        for (key in
            listOf(
                "global",
                "project",
                "persona",
                "memoryMatches",
                "sessionSummary",
                "relatedSessions",
            )) assertFalse(disabled.has(key))
        assertTrue(
            disabled.getJSONArray("instructions").toString().contains("User-owned instruction"),
        )
    }

    @Test
    fun longLineSearchReturnsTheMatchInsteadOfAnUnrelatedPrefix() {
        val context = context()
        val store = MemoryStore(context)
        val manager = ContextManager(context, store, PermissionManager(context))
        val task = task("")
        set(store, "global", "q".repeat(10000) + " violet deploy target")
        val matches = manager.startup(task).getJSONArray("memoryMatches")
        assertEquals(1, matches.length())
        assertTrue(matches.getJSONObject(0).getString("text").contains("violet deploy target"))
        assertTrue(matches.getJSONObject(0).getInt("offset") > 9000)
    }
}

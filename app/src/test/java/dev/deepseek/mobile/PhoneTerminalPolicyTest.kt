package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import dev.deepseek.mobile.terminal.TerminalLevel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneTerminalPolicyTest {
    private fun preferences(): SharedPreferences =
        ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("policy-test", 0)
            .also { check(it.edit().clear().commit()) }

    @Test
    fun legacyGuardSurvivesAppShellAndStoreRecreationWithoutChangingOtherConversations() {
        val prefs = preferences()
        val first = PhoneTerminalPolicy(prefs)
        assertEquals(TerminalLevel.APP, first.select("legacy", "root_guarded", TerminalLevel.APP))
        val reopened = PhoneTerminalPolicy(prefs)
        assertEquals(TerminalLevel.ROOT_GUARDED, reopened.choices("legacy", "app").last())
        assertEquals(TerminalLevel.SHELL, reopened.select("legacy", "app", TerminalLevel.SHELL))
        assertEquals(
            TerminalLevel.ROOT_GUARDED,
            reopened.select("legacy", "shell", TerminalLevel.ROOT),
        )
        assertEquals(TerminalLevel.ROOT, reopened.select("normal", "app", TerminalLevel.ROOT))
        assertEquals(TerminalLevel.ROOT_GUARDED, reopened.choices("legacy", "app").last())
    }

    @Test
    fun staleRootClickCannotDowngradeTheCurrentlySelectedGuard() {
        val policy = PhoneTerminalPolicy(preferences())
        assertEquals(
            TerminalLevel.ROOT_GUARDED,
            policy.select("legacy", "root_guarded", TerminalLevel.ROOT),
        )
        assertEquals(TerminalLevel.APP, policy.select("legacy", "root_guarded", TerminalLevel.APP))
        assertEquals(TerminalLevel.ROOT_GUARDED, policy.select("legacy", "app", TerminalLevel.ROOT))
    }

    @Test
    fun failedCommitUpdatesMemoryButTwoFailuresStillRefuseTheSwitch() {
        val prefs = MemoryFirstPreferences(preferences())
        prefs.outcomes.addAll(listOf(false, false))
        repeat(2) {
            assertSaveRefused {
                PhoneTerminalPolicy(prefs).select("legacy", "root_guarded", TerminalLevel.APP)
            }
            assertEquals(it + 1, prefs.commits)
            assertEquals("root_guarded", prefs.getString("legacy", null))
            assertNull(prefs.coldStart().getString("legacy", null))
        }
        // The unchanged conversation still carries its guarded policy after a cold start.
        assertEquals(
            TerminalLevel.ROOT_GUARDED,
            PhoneTerminalPolicy(prefs.coldStart()).choices("legacy", "root_guarded").last(),
        )
    }

    @Test
    fun retrySuccessPersistsBeforeAppShellRoundTripsAndColdStart() {
        val prefs = MemoryFirstPreferences(preferences())
        prefs.outcomes.addAll(listOf(false, true))
        assertSaveRefused {
            PhoneTerminalPolicy(prefs).select("legacy", "root_guarded", TerminalLevel.APP)
        }
        assertEquals("root_guarded", prefs.getString("legacy", null))
        assertNull(prefs.coldStart().getString("legacy", null))
        assertEquals(
            TerminalLevel.APP,
            PhoneTerminalPolicy(prefs).select("legacy", "root_guarded", TerminalLevel.APP),
        )
        assertEquals(2, prefs.commits)
        val reopened = PhoneTerminalPolicy(prefs.coldStart())
        assertEquals(
            listOf(TerminalLevel.APP, TerminalLevel.SHELL, TerminalLevel.ROOT_GUARDED),
            reopened.choices("legacy", "app"),
        )
        assertEquals(TerminalLevel.SHELL, reopened.select("legacy", "app", TerminalLevel.SHELL))
        assertEquals(
            TerminalLevel.ROOT_GUARDED,
            reopened.select("legacy", "shell", TerminalLevel.ROOT),
        )
        assertEquals(
            TerminalLevel.APP,
            reopened.select("legacy", "root_guarded", TerminalLevel.APP),
        )
        assertEquals(
            TerminalLevel.ROOT_GUARDED,
            PhoneTerminalPolicy(prefs.coldStart()).choices("legacy", "app").last(),
        )
        assertEquals(TerminalLevel.ROOT, reopened.choices("normal", "app").last())
    }

    @Test
    fun equalRememberedPolicyStillRequiresSuccessfulPersistenceForEverySelection() {
        val prefs = MemoryFirstPreferences(preferences())
        val policy = PhoneTerminalPolicy(prefs)
        policy.select("legacy", "root_guarded", TerminalLevel.APP)
        for (requested in listOf(TerminalLevel.SHELL, TerminalLevel.ROOT, TerminalLevel.APP)) {
            prefs.outcomes.add(false)
            assertSaveRefused { policy.select("legacy", "app", requested) }
        }
        assertEquals(4, prefs.commits)
        assertEquals("root_guarded", prefs.coldStart().getString("legacy", null))
        val before = prefs.commits
        assertEquals(TerminalLevel.SHELL, policy.select("normal", "app", TerminalLevel.SHELL))
        assertEquals(before, prefs.commits) // No ROOT policy in this unrelated conversation.
    }

    private fun assertSaveRefused(select: () -> TerminalLevel) {
        try {
            select()
            fail("selection must be refused if the policy cannot be persisted")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.contains("未切换"))
        }
    }

    /** Models commit(false) after the memory update, with a separate durable store for restart. */
    private class MemoryFirstPreferences(
        private val delegate: SharedPreferences,
        private val disk: MutableMap<String, String> = linkedMapOf(),
    ) : SharedPreferences by delegate {
        private val memory = disk.toMutableMap()
        val outcomes = ArrayDeque<Boolean>()
        var commits = 0
            private set

        fun coldStart() = MemoryFirstPreferences(delegate, disk)

        override fun getString(key: String, defValue: String?) = memory[key] ?: defValue

        override fun contains(key: String) = memory.containsKey(key)

        override fun getAll(): Map<String, *> = memory.toMap()

        override fun edit(): SharedPreferences.Editor =
            object : SharedPreferences.Editor by delegate.edit() {
                private val pending = linkedMapOf<String, String?>()

                override fun putString(key: String, value: String?): SharedPreferences.Editor {
                    pending[key] = value
                    return this
                }

                override fun commit(): Boolean {
                    commits++
                    pending.forEach { (key, value) ->
                        if (value == null) memory.remove(key) else memory[key] = value
                    }
                    val success = outcomes.removeFirstOrNull() ?: true
                    if (success) {
                        disk.clear()
                        disk.putAll(memory)
                    }
                    return success
                }

                override fun apply() {
                    error("policy changes must commit synchronously")
                }
            }
    }
}

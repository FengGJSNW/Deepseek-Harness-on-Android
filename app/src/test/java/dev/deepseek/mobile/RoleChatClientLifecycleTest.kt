package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class RoleChatClientLifecycleTest {
    private class TrackingPreferences(private val delegate: SharedPreferences) :
        SharedPreferences by delegate {
        val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) {
            listeners += listener
            delegate.registerOnSharedPreferenceChangeListener(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) {
            listeners -= listener
            delegate.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        private val namespace = "chat-lifecycle-fixture-" + UUID.randomUUID()
        val clientPreferences = TrackingPreferences(base.getSharedPreferences(namespace, 0))

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            if (name == "role-chat-client") clientPreferences
            else super.getSharedPreferences("$namespace-$name", mode)

        override fun openOrCreateDatabase(
            name: String,
            mode: Int,
            factory: SQLiteDatabase.CursorFactory?,
        ): SQLiteDatabase = throw AssertionError("Lifecycle tests must not open a database")

        override fun openOrCreateDatabase(
            name: String,
            mode: Int,
            factory: SQLiteDatabase.CursorFactory?,
            errorHandler: DatabaseErrorHandler?,
        ): SQLiteDatabase = throw AssertionError("Lifecycle tests must not open a database")
    }

    private val context = FixtureContext(ApplicationProvider.getApplicationContext())
    private val gate = ChatMaintenanceGate.shared
    private val hosts = mutableListOf<CompletableJob>()
    private val clients = mutableListOf<RoleChatClient>()

    private fun host() = Job().also(hosts::add)

    private fun client(host: Job) =
        RoleChatClient(context, CoroutineScope(host + Dispatchers.Unconfined)).also(clients::add)

    private fun reopenGate() {
        // Pure gate fixture: no NativeChatService, refresh, model, network or SQLite invocation.
        gate.pauseIfIdle().resume(false)
    }

    @After
    fun releaseFixtures() {
        clients.asReversed().forEach { it.close() }
        hosts.forEach { it.cancel() }
    }

    @Test
    fun explicitCloseDetachesOldClientAndAllowsRebuildingUnderTheSameLiveHost() {
        val host = host()
        val original = client(host)
        val originalRevision = original.resumeRevision.value
        assertEquals(1, context.clientPreferences.listeners.size)
        assertEquals(1, host.children.count())

        original.close()
        original.close()
        assertTrue(host.isActive)
        assertTrue(host.children.none())
        assertTrue(context.clientPreferences.listeners.isEmpty())
        reopenGate()
        assertEquals(originalRevision, original.resumeRevision.value)

        val replacement = client(host)
        assertEquals(gate.openedRevision, replacement.resumeRevision.value)
        assertEquals(1, context.clientPreferences.listeners.size)
        assertEquals(1, host.children.count())
        val beforeResume = replacement.resumeRevision.value
        reopenGate()
        assertTrue(replacement.resumeRevision.value > beforeResume)
        assertEquals(gate.openedRevision, replacement.resumeRevision.value)
        assertEquals(originalRevision, original.resumeRevision.value)
        replacement.close()
        assertTrue(host.isActive)
        assertTrue(host.children.none())
        assertTrue(context.clientPreferences.listeners.isEmpty())
    }

    @Test
    fun hostCancellationReleasesClientSubscriptionsAndAFreshHostCanObserveResume() {
        val firstHost = host()
        val original = client(firstHost)
        val originalRevision = original.resumeRevision.value
        assertEquals(1, context.clientPreferences.listeners.size)
        firstHost.cancel()
        assertTrue(firstHost.isCompleted)
        assertTrue(firstHost.children.none())
        assertTrue(context.clientPreferences.listeners.isEmpty())
        reopenGate()
        assertEquals(originalRevision, original.resumeRevision.value)

        val nextHost = host()
        val replacement = client(nextHost)
        assertEquals(1, context.clientPreferences.listeners.size)
        val beforeResume = replacement.resumeRevision.value
        reopenGate()
        assertTrue(replacement.resumeRevision.value > beforeResume)
        assertEquals(originalRevision, original.resumeRevision.value)
        nextHost.cancel()
        assertTrue(context.clientPreferences.listeners.isEmpty())
        val closedRevision = replacement.resumeRevision.value
        reopenGate()
        assertEquals(closedRevision, replacement.resumeRevision.value)
    }
}

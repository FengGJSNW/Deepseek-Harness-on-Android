package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupOutboxSnapshotTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences =
        context.getSharedPreferences(
            "backup-outbox-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE,
        )

    @Test
    fun holdingThenRollbackPreservesExactRawValuesAndUnrelatedPreferences() {
        val rawFailed = "{ \"id\": \"f\", \"_delivery\": \"failed\", \"custom\": \"unchanged\" }"
        val rawUnknown = "{\"id\":\"u\",\"_delivery\":\"unknown\",\"_uncertain\":true}"
        preferences
            .edit()
            .putString("out.local.f", rawFailed)
            .putString("out.local.u", rawUnknown)
            .putString("draft.local.room", "draft stays")
            .putString("server", "local")
            .commit()
        val snapshot = BackupOutboxSnapshot.capture(preferences)
        ChatOutbox(preferences).holdAfterRestore()
        assertNull(ChatOutbox(preferences).claim("out.local.f", "server"))
        assertNull(ChatOutbox(preferences).claim("out.local.u", "server"))
        preferences
            .edit()
            .putString("out.local.extra", "{}")
            .putString("draft.local.room", "new draft stays")
            .commit()
        BackupOutboxSnapshot.restore(preferences, snapshot)
        assertEquals(rawFailed, preferences.getString("out.local.f", null))
        assertEquals(rawUnknown, preferences.getString("out.local.u", null))
        assertFalse(preferences.contains("out.local.extra"))
        assertEquals("new draft stays", preferences.getString("draft.local.room", null))
        assertEquals("local", preferences.getString("server", null))
    }

    @Test
    fun explicitEmptySnapshotRestoresAnEmptyOutboxWithoutClearingOtherKeys() {
        preferences.edit().putString("draft.local.room", "keep draft").commit()
        val snapshot = BackupOutboxSnapshot.capture(preferences)
        assertEquals(0, snapshot.getJSONObject("entries").length())
        preferences.edit().putString("out.local.new", "{}").commit()
        BackupOutboxSnapshot.restore(preferences, snapshot)
        assertFalse(preferences.contains("out.local.new"))
        assertEquals("keep draft", preferences.getString("draft.local.room", null))
    }

    @Test
    fun failedCommitIsReportedAndTheSameSnapshotCanBeAppliedAgain() {
        val raw = "{\"id\":\"a\",\"_delivery\":\"unknown\",\"extra\":7}"
        preferences.edit().putString("out.local.a", raw).commit()
        val snapshot = BackupOutboxSnapshot.capture(preferences)
        ChatOutbox(preferences).holdAfterRestore()
        val failing =
            object : SharedPreferences by preferences {
                override fun edit(): SharedPreferences.Editor {
                    val editor = preferences.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun commit(): Boolean {
                            editor.commit()
                            return false
                        }
                    }
                }
            }
        try {
            BackupOutboxSnapshot.restore(failing, snapshot)
            fail("A failed preference commit must retain the caller's rollback journal")
        } catch (_: IllegalStateException) {}
        BackupOutboxSnapshot.restore(preferences, snapshot)
        assertEquals(raw, preferences.getString("out.local.a", null))
        assertEquals(raw, snapshot.getJSONObject("entries").getString("out.local.a"))
    }

    @Test
    fun malformedLocalEntryIsCapturedVerbatimRatherThanNormalized() {
        preferences.edit().putString("out.local.bad", "unparseable original").commit()
        val snapshot = BackupOutboxSnapshot.capture(preferences)
        BackupOutboxSnapshot.restore(preferences, snapshot)
        assertEquals("unparseable original", preferences.getString("out.local.bad", null))
    }

    @Test
    fun invalidSnapshotCannotWriteOutsideOutboxKeys() {
        preferences.edit().putString("draft.local.room", "keep").commit()
        val snapshot =
            JSONObject()
                .put("version", 1)
                .put("entries", JSONObject().put("draft.local.room", "replace"))
        try {
            BackupOutboxSnapshot.restore(preferences, snapshot)
            fail("Non-outbox keys must be rejected before creating an editor")
        } catch (_: IllegalStateException) {}
        assertEquals("keep", preferences.getString("draft.local.room", null))
    }
}

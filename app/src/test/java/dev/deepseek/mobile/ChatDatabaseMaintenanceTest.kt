package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatDatabaseMaintenanceTest {
    @get:Rule val directory = TemporaryFolder()

    private fun session(store: ChatDatabase, onReload: (Boolean) -> Unit = {}) =
        ChatMaintenanceSession(store.maintenance.pause(), store, onReload, {})

    @Test
    fun oneBotActionsAndTicksShareTheDatabaseMaintenanceBarrier() {
        val store = ChatDatabase(directory.newFolder())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bot = ChatOneBot(store, context) { _, _, _ -> }
        try {
            val role =
                store
                    .tx {
                        store.edit("role", chatJson("name" to "external", "external" to true))
                    }
                    .getString("id")
            bot.action(role, "get_status", chatJson())
            val pause = store.maintenance.pause(stop = bot::pauseMaintenance)
            assertThrows(ChatMaintenanceBusyException::class.java) { bot.tick() }
            assertThrows(ChatMaintenanceBusyException::class.java) {
                bot.action(role, "get_status", chatJson())
            }
            pause.controlled { store.checkpointForMaintenance() }
            pause.resume(false)
            bot.resumeMaintenance()
            bot.action(role, "get_status", chatJson())
        } finally {
            bot.pauseMaintenance()
            store.db.close()
        }
    }

    @Test
    fun checkpointPreservesPendingDeliveryWhenOriginalDataResumes() {
        val store = ChatDatabase(directory.newFolder())
        try {
            store.tx { store.exec("INSERT INTO reception VALUES('m','room',123,NULL)") }
            session(store).use {
                it.checkpoint()
                assertThrows(ChatMaintenanceBusyException::class.java) {
                    store.rows("SELECT * FROM meta")
                }
                assertThrows(ChatMaintenanceBusyException::class.java) {
                    store.upload(byteArrayOf(1), "blocked.bin", "application/octet-stream")
                }
            }
            assertEquals(1, store.rows("SELECT * FROM reception").size)
            assertEquals(0, store.blobs.listFiles().orEmpty().size)
        } finally {
            store.db.close()
        }
    }

    @Test
    fun restoredDatabaseNeverReplaysReceptionTurnsOrQueuedOneBotEvents() {
        val store = ChatDatabase(directory.newFolder())
        try {
            val template = store.tx { store.edit("template", chatJson("name" to "maintenance")) }
            val role = store.tx {
                store.edit(
                    "role",
                    chatJson("name" to "role", "template" to template.getString("id")),
                )
            }
            val actor = role.getString("id")
            val room = role.getString("room")
            val event = store.tx {
                store.append(room, "user", JSONArray().put(textPart("keep me")))
            }
            val reply = store.tx { store.append(room, actor, JSONArray(), status = "queued") }
            store.tx {
                store.exec("INSERT INTO reception VALUES(?,?,123,NULL)", event, room)
                store.exec(
                    "INSERT INTO turns(event,role,reply,status) VALUES(?,?,?,'queued')",
                    event,
                    actor,
                    reply,
                )
                store.exec("INSERT INTO bot_queue VALUES(?,?,'queued')", event, actor)
            }
            val identity = store.id
            val maintenance = session(store)
            maintenance.closeDatabase()
            assertThrows(IllegalStateException::class.java) { maintenance.resume() }
            maintenance.reload(restored = true)
            assertTrue(store.maintenance.isPaused)
            maintenance.resume()
            assertEquals(identity, store.id)
            assertTrue(store.rows("SELECT * FROM reception").isEmpty())
            assertEquals("cancelled", store.get("SELECT status FROM turns").getString("status"))
            assertEquals("skipped", store.get("SELECT state FROM bot_queue").getString("state"))
            assertEquals("sent", store.message(event).getString("status"))
            assertEquals("keep me", store.message(event).items("parts").single().getString("text"))
        } finally {
            store.db.close()
        }
    }

    @Test
    fun failedPreferenceFlushPreventsCheckpointAndCloseButCanResumeOriginalData() {
        val store = ChatDatabase(directory.newFolder())
        val maintenance =
            ChatMaintenanceSession(
                store.maintenance.pause(),
                store,
                {},
                {},
                prepareSnapshot = { error("preferences not flushed") },
            )
        assertThrows(IllegalStateException::class.java) { maintenance.checkpoint() }
        assertThrows(IllegalStateException::class.java) { maintenance.closeDatabase() }
        assertTrue(store.maintenance.isPaused)
        maintenance.resume()
        try {
            assertTrue(store.db.isOpen)
        } finally {
            store.db.close()
        }
    }

    @Test
    fun failedAfterReloadHookClosesTheConnectionAndAllowsExplicitRecovery() {
        val store = ChatDatabase(directory.newFolder())
        var first = true
        val maintenance =
            session(store) {
                if (first) {
                    first = false
                    error("outbox refresh failed")
                }
            }
        maintenance.closeDatabase()
        assertThrows(IllegalStateException::class.java) { maintenance.reload(true) }
        assertThrows(IllegalStateException::class.java) { maintenance.resume() }
        maintenance.reload(false)
        maintenance.resume()
        try {
            assertTrue(store.db.isOpen)
        } finally {
            store.db.close()
        }
    }

    @Test
    fun failedReloadStaysClosedUntilCallerRollsBackTheOriginalFile() {
        val store = ChatDatabase(directory.newFolder())
        val maintenance = session(store)
        val database = File(store.root, "chat.sqlite3")
        val saved = File(store.root, "original.sqlite3")
        maintenance.closeDatabase()
        check(database.renameTo(saved))
        assertThrows(IllegalStateException::class.java) { maintenance.reload(restored = true) }
        assertTrue(store.maintenance.isPaused)
        assertThrows(IllegalStateException::class.java) { maintenance.close() }
        check(saved.renameTo(database))
        maintenance.reload(restored = false)
        maintenance.resume()
        try {
            assertFalse(store.maintenance.isPaused)
            assertTrue(store.get("SELECT v FROM meta WHERE k='id'").getString("v").isNotEmpty())
        } finally {
            store.db.close()
        }
    }
}

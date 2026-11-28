package dev.deepseek.mobile

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupChatValidationTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun snapshot(edit: (ChatDatabase) -> Unit = {}): File {
        val root = File(temporary.newFolder(), "backup-staging/copy/role-chat")
        check(root.mkdirs())
        val store = ChatDatabase(root)
        try {
            edit(store)
            store.db.disableWriteAheadLogging()
        } finally {
            store.db.close()
        }
        return root.canonicalFile
    }

    private fun open(root: File) =
        SQLiteDatabase.openDatabase(
            File(root, "chat.sqlite3").path,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )

    private fun text(db: SQLiteDatabase, sql: String) =
        db.rawQuery(sql, null).use {
            check(it.moveToFirst())
            it.getString(0)
        }

    @Test
    fun validatesCurrentSchemaAndStopsQueuesWithoutLosingHistoryOrStickerMetadata() {
        var event = ""
        var room = ""
        val root = snapshot { store ->
            val image = store.upload(byteArrayOf(1, 2, 3), "sticker.png", "image/png")
            store.tx {
                val template =
                    store.edit(
                        "template",
                        chatJson("name" to "template", "model" to "local-secret-model"),
                    )
                val role =
                    store.edit(
                        "role",
                        chatJson("name" to "role", "template" to template.getString("id")),
                    )
                val id = role.getString("id")
                room = role.getString("room")
                event = store.append(room, "user", JSONArray().put(textPart("history")))
                val reply = store.append(room, id, JSONArray(), status = "queued")
                store.exec(
                    "INSERT INTO bots VALUES(?,?,?)",
                    id,
                    "wss://example.invalid",
                    "private-secret",
                )
                store.exec("INSERT INTO bot_queue VALUES(?,?,'dispatched')", event, id)
                store.exec(
                    "INSERT INTO turns(event,role,reply,status) VALUES(?,?,?,'running')",
                    event,
                    id,
                    reply,
                )
                store.exec("INSERT INTO reception VALUES(?,?,123,NULL)", event, room)
                store.exec("INSERT INTO role_models VALUES(?,?)", id, "local-secret-model")
                store.exec(
                    "INSERT INTO stickers VALUES(?,?,?,'','',?)",
                    image.getString("id"),
                    image.getString("hash"),
                    "sticker",
                    "鲸鲸,可爱",
                )
            }
        }
        BackupChatValidation.validateAndSanitize(root)
        open(root).use { db ->
            assertEquals(
                "history",
                JSONArray(text(db, "SELECT parts FROM messages WHERE id='$event'"))
                    .getJSONObject(0)
                    .getString("text"),
            )
            assertEquals("sent", text(db, "SELECT status FROM messages WHERE id='$event'"))
            assertEquals("cancelled", text(db, "SELECT status FROM turns"))
            assertEquals("skipped", text(db, "SELECT state FROM bot_queue"))
            assertEquals("0", text(db, "SELECT count(*) FROM reception"))
            assertEquals("0", text(db, "SELECT count(*) FROM role_models"))
            assertEquals("", text(db, "SELECT endpoint||secret FROM bots"))
            assertFalse(JSONObject(text(db, "SELECT snapshot FROM roles")).has("model"))
            assertEquals("鲸鲸,可爱", text(db, "SELECT tags FROM stickers"))
        }
        assertTrue(File(root, "attachments").listFiles().orEmpty().isNotEmpty())
        assertFalse(File(root, "chat.sqlite3-wal").exists())
        // Sanitization is idempotent and a later preview may validate the same copy again.
        BackupChatValidation.validateAndSanitize(root)
    }

    @Test
    fun acceptsOldUsageSchemaAndOpaqueLegacyIds() {
        val root = snapshot { store ->
            store.tx {
                store.exec("UPDATE meta SET v='legacy-id' WHERE k='id'")
                store.exec("DROP TABLE chat_usage")
                store.exec("CREATE TABLE chat_usage(message TEXT,role TEXT,tokens INTEGER)")
                store.exec("CREATE TABLE chat_usage_models(message TEXT PRIMARY KEY,model TEXT)")
                store.exec("INSERT INTO chat_usage VALUES('old-message','old-role',7)")
            }
        }
        BackupChatValidation.validateAndSanitize(root)
        open(root).use { assertEquals("legacy-id", text(it, "SELECT v FROM meta WHERE k='id'")) }
    }

    @Test
    fun rejectsSuppliedTransactionSidecarsAndUnknownDatabaseObjects() {
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val root = snapshot()
            File(root, "chat.sqlite3$suffix").writeText("untrusted")
            assertThrows(IllegalArgumentException::class.java) {
                BackupChatValidation.validateAndSanitize(root)
            }
        }
        for (sql in
            listOf(
                "CREATE TABLE surprise(data TEXT)",
                "CREATE VIEW surprise AS SELECT * FROM meta",
                "CREATE TRIGGER surprise AFTER UPDATE ON meta BEGIN DELETE FROM messages; END",
            )) {
            val root = snapshot()
            open(root).use { it.execSQL(sql) }
            assertThrows(RuntimeException::class.java) {
                BackupChatValidation.validateAndSanitize(root)
            }
        }
    }

    @Test
    fun rejectsMissingCorruptAndUnownedMediaBeforeChangingQueueState() {
        for (mutation in 0..2) {
            val root = snapshot {
                it.upload(byteArrayOf(1, 2, 3), "file.bin", "application/octet-stream")
            }
            val blob = File(root, "attachments").listFiles()!!.single()
            when (mutation) {
                0 -> assertTrue(blob.delete())
                1 -> blob.writeBytes(byteArrayOf(3, 2, 1))
                else -> File(blob.parentFile, "unowned").writeText("x")
            }
            assertThrows(IllegalArgumentException::class.java) {
                BackupChatValidation.validateAndSanitize(root)
            }
        }
    }

    @Test
    fun rejectsInvalidJsonAndDanglingMediaReferences() {
        for (parts in listOf("{}", "[] trailing", "[{\"type\":\"image\",\"id\":\"missing\"}]")) {
            val root = snapshot { store ->
                store.tx {
                    val role = store.edit("role", chatJson("name" to "role"))
                    val event = store.append(role.getString("room"), "user", JSONArray())
                    store.exec("UPDATE messages SET parts=? WHERE id=?", parts, event)
                }
            }
            assertThrows(RuntimeException::class.java) {
                BackupChatValidation.validateAndSanitize(root)
            }
        }
    }

    @Test
    fun cancellationAndNonStagingPathsNeverOpenTheDatabase() {
        val root = snapshot()
        val original = File(root, "chat.sqlite3").readBytes()
        assertThrows(CancellationException::class.java) {
            BackupChatValidation.validateAndSanitize(root) { throw CancellationException("cancel") }
        }
        assertArrayEquals(original, File(root, "chat.sqlite3").readBytes())
        val live = File(temporary.newFolder(), "role-chat").apply { mkdir() }
        File(root, "chat.sqlite3").copyTo(File(live, "chat.sqlite3"))
        assertThrows(IllegalArgumentException::class.java) {
            BackupChatValidation.validateAndSanitize(live.canonicalFile)
        }
    }
}

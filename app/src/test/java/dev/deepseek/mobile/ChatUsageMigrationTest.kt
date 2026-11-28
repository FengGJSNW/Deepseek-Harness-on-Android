package dev.deepseek.mobile

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatUsageMigrationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun migratesOldTotalsAndRetainsEachLaterRequestModel() {
        val root = temp.newFolder()
        SQLiteDatabase.openOrCreateDatabase(File(root, "chat.sqlite3"), null).use {
            it.execSQL("CREATE TABLE chat_usage(message TEXT,role TEXT,tokens INTEGER)")
            it.execSQL("CREATE TABLE chat_usage_models(message TEXT PRIMARY KEY,model TEXT)")
            it.execSQL("INSERT INTO chat_usage VALUES('reply','role',5),('older','role',1)")
            it.execSQL("INSERT INTO chat_usage_models VALUES('reply','first')")
        }
        val migrated = ChatDatabase(root)
        try {
            migrated.exec(
                "INSERT INTO chat_usage(message,role,tokens,model) VALUES('reply','role',7,'second')",
            )
        } finally {
            migrated.db.close()
        }
        val reopened = ChatDatabase(root)
        try {
            val rows =
                reopened.rows("SELECT model, sum(tokens) AS total FROM chat_usage GROUP BY model")
            assertEquals(
                mapOf("" to 1, "first" to 5, "second" to 7),
                rows.associate { it.optString("model") to it.getInt("total") },
            )
        } finally {
            reopened.db.close()
        }
    }
}

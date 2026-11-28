package dev.deepseek.mobile

import android.app.Application
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StickerLibraryDataTest {
    @get:Rule val directory = TemporaryFolder()

    private fun add(store: ChatDatabase, name: String, collection: String, tags: String): String =
        store.tx {
            val file = store.upload(name.toByteArray(), "$name.png", "image/png")
            store.exec(
                "INSERT INTO stickers VALUES(?,?,?,?,?,?)",
                file.getString("id"),
                file.getString("hash"),
                name,
                "说明 $name",
                collection,
                tags,
            )
            file.getString("id")
        }

    @Test
    fun detachedSnapshotUsesFileHashesAndIndexedReferencesAfterDatabaseCloses() {
        val store = ChatDatabase(directory.newFolder())
        val first = add(store, "Hello", "鲸鲸", "开心, 招呼，开心")
        val second = add(store, "晚安", "日常", "休息")
        val role = store.tx {
            val template = store.edit("template", chatJson("name" to "测试人格")).getString("id")
            store.edit("role", chatJson("name" to "角色", "template" to template)).getString("id")
        }
        store.tx { store.exec("INSERT INTO role_stickers VALUES(?,?)", role, first) }
        val expected = File(store.blobs, store.file(first).getString("hash"))
        val snapshot = loadStickerLibrary(store)
        store.db.close()
        assertEquals(listOf(second, first), snapshot.entries.map { it.id })
        assertEquals(expected, snapshot.byId.getValue(first).thumbnail)
        assertEquals(setOf(role), snapshot.references[first])
        assertEquals(listOf("日常", "鲸鲸"), snapshot.collections)
        assertEquals(listOf("休息", "开心", "招呼"), snapshot.tags)
        assertEquals(listOf(first), snapshot.filter("hello", "鲸鲸", "招呼").map { it.id })
        assertEquals(listOf(second), snapshot.filter("说明 晚安", "", "").map { it.id })
        assertTrue(snapshot.filter("", "鲸鲸", "休息").isEmpty())
    }

    @Test
    fun reloadSeesCommittedEditsWithoutMutatingPreviousSnapshot() {
        val store = ChatDatabase(directory.newFolder())
        try {
            val id = add(store, "之前", "日常", "旧标签")
            val old = loadStickerLibrary(store)
            store.tx {
                store.exec("UPDATE stickers SET name=?,tags=? WHERE file=?", "之后", "新标签", id)
            }
            val fresh = loadStickerLibrary(store)
            assertEquals("之前", old.byId.getValue(id).name)
            assertEquals("之后", fresh.byId.getValue(id).name)
            assertEquals(listOf("新标签"), fresh.tags)
            store.tx { store.exec("DELETE FROM stickers WHERE file=?", id) }
            assertTrue(loadStickerLibrary(store).entries.isEmpty())
            assertEquals(1, fresh.entries.size)
        } finally {
            store.db.close()
        }
    }

    @Test
    fun cancelledReadClosesCursorAndLeavesStoreAvailableForNextRead() {
        val store = ChatDatabase(directory.newFolder())
        try {
            add(store, "一", "", "")
            add(store, "二", "", "")
            var checks = 0
            assertThrows(CancellationException::class.java) {
                loadStickerLibrary(store) { if (++checks >= 3) throw CancellationException() }
            }
            val snapshot = loadStickerLibrary(store)
            assertEquals(2, snapshot.entries.size)
            assertThrows(CancellationException::class.java) {
                snapshot.filter("", "", "") { throw CancellationException() }
            }
        } finally {
            store.db.close()
        }
    }

    @Test
    fun cancelledImportRemovesOnlyItsNewUnreferencedBlobs() {
        val store = ChatDatabase(directory.newFolder())
        try {
            val sharedBytes = "shared".toByteArray()
            val freshBytes = "fresh".toByteArray()
            val shared =
                StickerCandidate("shared.png", sharedBytes, "image/png", digest(sharedBytes))
            val fresh = StickerCandidate("fresh.png", freshBytes, "image/png", digest(freshBytes))
            store.upload(shared.bytes, shared.name, shared.mime)
            val imports = StickerImportFiles(store)
            assertThrows(CancellationException::class.java) {
                try {
                    store.tx {
                        imports.upload(shared)
                        imports.upload(fresh)
                        throw CancellationException()
                    }
                } finally {
                    imports.finish()
                }
            }
            assertTrue(File(store.blobs, shared.hash).isFile)
            assertFalse(File(store.blobs, fresh.hash).exists())
            val committed = StickerImportFiles(store)
            try {
                store.tx { committed.upload(fresh) }
            } finally {
                committed.finish()
            }
            assertTrue(File(store.blobs, fresh.hash).isFile)
        } finally {
            store.db.close()
        }
    }
}

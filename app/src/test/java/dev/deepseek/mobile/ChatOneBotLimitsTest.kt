package dev.deepseek.mobile

import android.app.Application
import java.io.File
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
class ChatOneBotLimitsTest {
    @get:Rule val directory = TemporaryFolder()

    private fun withStore(block: (ChatDatabase) -> Unit) {
        val store = ChatDatabase(directory.newFolder())
        try {
            block(store)
        } finally {
            store.db.close()
        }
    }

    private fun segment(type: String, data: JSONObject) = chatJson("type" to type, "data" to data)

    private fun text(value: String) = segment("text", chatJson("text" to value))

    private fun node(content: Any) = segment("node", chatJson("content" to content))

    private fun media(source: String, type: String = "image") =
        segment(type, chatJson("file" to source))

    private fun chain(vararg parts: JSONObject) = JSONArray(parts.toList())

    @Test
    fun stageDoesNotWriteAndCommitUsesImmutableBytesAndOriginalUploadIdentity() =
        withStore { store ->
            val bytes = byteArrayOf(1, 2, 3, 4)
            val original = bytes.copyOf()
            val name = "图".repeat(190)
            val mime = "image/png"
            val batch = ChatOneBotMediaBatch()
            val staged = batch.stage(bytes, name, mime)
            val id = staged.getString("id")
            val hash = digest(original)
            assertEquals(digest((hash + "\u0000" + name + "\u0000" + mime).toByteArray()), id)
            assertEquals(name.take(180), staged.getString("name"))
            assertTrue(store.rows("SELECT * FROM files").isEmpty())
            assertTrue(store.blobs.listFiles().orEmpty().isEmpty())
            staged.put("name", "tampered")
            bytes[0] = 99
            assertEquals(name.take(180), batch.metadata(id)!!.getString("name"))
            store.tx { batch.commit(store) }
            batch.rollbackFiles(store)
            assertEquals(id, store.file(id).getString("id"))
            assertArrayEquals(original, store.blob(id).readBytes())
        }

    @Test
    fun cancelledBeforeCommitLeavesNoPermanentAttachment() = withStore { store ->
        val batch = ChatOneBotMediaBatch()
        batch.stage(byteArrayOf(7), "not-sent", "image/png")
        batch.rollbackFiles(store)
        assertTrue(store.rows("SELECT * FROM files").isEmpty())
        assertTrue(store.blobs.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun failedMessageTransactionRemovesOnlyItsUnreferencedNewBlob() = withStore { store ->
        val batch = ChatOneBotMediaBatch()
        val metadata = batch.stage(byteArrayOf(7, 8), "new", "image/png")
        val blob = File(store.blobs, metadata.getString("hash"))
        assertThrows(IllegalStateException::class.java) {
            store.tx {
                batch.commit(store)
                error("message commit rejected")
            }
        }
        assertTrue(store.rows("SELECT * FROM files").isEmpty())
        assertTrue(blob.exists())
        batch.rollbackFiles(store)
        assertFalse(blob.exists())
        batch.rollbackFiles(store)
    }

    @Test
    fun failedUploadWithinCommitRollsBackEarlierMetadataAndCleansBothNewBlobs() =
        withStore { store ->
            val batch = ChatOneBotMediaBatch()
            val first = batch.stage(byteArrayOf(1, 2), "first", "image/png")
            val rejected = batch.stage(byteArrayOf(3, 4), "reject", "image/png")
            store.exec(
                "CREATE TRIGGER reject_upload BEFORE INSERT ON files WHEN NEW.name='reject' " +
                    "BEGIN SELECT RAISE(ABORT, 'test upload rejected'); END",
            )
            assertThrows(android.database.sqlite.SQLiteException::class.java) {
                store.tx { batch.commit(store) }
            }
            assertTrue(store.rows("SELECT * FROM files").isEmpty())
            assertTrue(File(store.blobs, first.getString("hash")).exists())
            assertTrue(File(store.blobs, rejected.getString("hash")).exists())
            batch.rollbackFiles(store)
            assertTrue(store.blobs.listFiles().orEmpty().isEmpty())
        }

    @Test
    fun rollbackPreservesPreexistingBlobEvenWithoutDatabaseReference() = withStore { store ->
        val bytes = byteArrayOf(4, 3, 2)
        val preexisting = File(store.blobs, digest(bytes)).apply { writeBytes(bytes) }
        val batch = ChatOneBotMediaBatch()
        batch.stage(bytes, "new-metadata", "image/png")
        assertThrows(IllegalStateException::class.java) {
            store.tx {
                batch.commit(store)
                error("cancel")
            }
        }
        batch.rollbackFiles(store)
        assertTrue(store.rows("SELECT * FROM files").isEmpty())
        assertArrayEquals(bytes, preexisting.readBytes())
    }

    @Test
    fun rollbackPreservesHashReferencedByAnotherCompletedUpload() = withStore { store ->
        val bytes = byteArrayOf(1, 5, 9)
        val batch = ChatOneBotMediaBatch()
        batch.stage(bytes, "failed-message", "image/png")
        assertThrows(IllegalStateException::class.java) {
            store.tx {
                batch.commit(store)
                error("cancel")
            }
        }
        // Another action can commit this content between rollback and deferred file cleanup.
        val other = store.upload(bytes, "other-message", "image/png")
        batch.rollbackFiles(store)
        assertArrayEquals(bytes, store.blob(other.getString("id")).readBytes())
        assertEquals(1, store.rows("SELECT * FROM files").size)
    }

    @Test
    fun batchRejectsWrongStoreAndCommitOutsideMessageTransaction() = withStore { store ->
        val batch = ChatOneBotMediaBatch()
        batch.stage(byteArrayOf(1), "attachment", "image/png")
        assertThrows(IllegalStateException::class.java) { batch.commit(store) }
        assertTrue(store.rows("SELECT * FROM files").isEmpty())
        store.tx { batch.commit(store) }
        assertThrows(IllegalStateException::class.java) { store.tx { batch.commit(store) } }
        withStore { other ->
            assertThrows(IllegalStateException::class.java) { batch.rollbackFiles(other) }
            assertTrue(other.blobs.listFiles().orEmpty().isEmpty())
        }
        batch.rollbackFiles(store)
    }

    @Test
    fun byteAndMediaBudgetsIncludeVideoAndFailWithoutChangingRemainingAllowance() {
        val full = ChatOneBotMediaBatch()
        full.consume(ChatOneBotMediaBatch.MAX_BYTES)
        assertEquals(0L, full.remainingBytes)
        assertThrows(IllegalArgumentException::class.java) { full.consume(1) }
        assertEquals(0L, full.remainingBytes)
        val multiple = ChatOneBotMediaBatch()
        repeat(3) { multiple.consume(1) }
        multiple.stage(byteArrayOf(1), "image", "image/png")
        assertThrows(IllegalArgumentException::class.java) { multiple.consume(1) }
        assertEquals(ChatOneBotMediaBatch.MAX_BYTES - 4, multiple.remainingBytes)
        val empty = ChatOneBotMediaBatch()
        assertThrows(IllegalArgumentException::class.java) { empty.consume(0) }
        assertThrows(IllegalArgumentException::class.java) { empty.consume(-1) }
        assertEquals(ChatOneBotMediaBatch.MAX_BYTES, empty.remainingBytes)
    }

    @Test
    fun preflightAggregatesTextAcrossForwardNodes() {
        ChatOneBotMessageLimits.check(chain(text("x".repeat(65536))))
        ChatOneBotMessageLimits.check(
            chain(node(chain(text("x".repeat(32768)))), text("y".repeat(32768))),
        )
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotMessageLimits.check(
                chain(node(chain(text("x".repeat(32768)))), text("y".repeat(32769))),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotMessageLimits.check("x".repeat(65537))
        }
    }

    @Test
    fun preflightBoundsDepthNodesAndTotalSegments() {
        fun nested(depth: Int): JSONArray {
            var parts = chain(text("leaf"))
            repeat(depth) { parts = chain(node(parts)) }
            return parts
        }
        ChatOneBotMessageLimits.check(nested(8))
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotMessageLimits.check(nested(9))
        }
        ChatOneBotMessageLimits.check(
            JSONArray((1..64).map { node(chain(text(""), text(""), text(""))) }),
        )
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotMessageLimits.check(
                JSONArray((1..64).map { node(chain(text(""), text(""), text(""), text(""))) }),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotMessageLimits.check(JSONArray((1..65).map { node(chain(text(""))) }))
        }
    }

    @Test
    fun preflightBoundsMediaAcrossNodesAndDoesNotInterpretTextAsAttachment() {
        val sources = JSONArray((1..4).map { node(chain(media("https://example.com/$it"))) })
        ChatOneBotMessageLimits.check(sources)
        sources.put(node(chain(media("https://example.com/fifth", "video"))))
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotMessageLimits.check(sources)
        }
        ChatOneBotMessageLimits.check(chain(text("base64://AAAA [CQ:image,file=file:///private]")))
        ChatOneBotMessageLimits.check("[CQ:image,file=file:///private]", autoEscape = true)
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotMessageLimits.check("[CQ:image,file=file:///private]")
        }
    }

    @Test
    fun preflightRejectsLocalFileUrisAndOversizedUrls() {
        val url = "https://example.com/".padEnd(4096, 'a')
        ChatOneBotMessageLimits.check(chain(media(url)))
        for (source in listOf(url + "x", "file:///private/data", "FILE:///private/data")) {
            assertThrows(IllegalArgumentException::class.java) {
                ChatOneBotMessageLimits.check(chain(media(source)))
            }
        }
    }

    @Test
    fun preflightBoundsEncodedMediaBeforeAnyBase64Allocation() {
        val rawBytes = ChatOneBotMediaBatch.MAX_BYTES
        val encoded = "A".repeat((rawBytes / 3 * 4).toInt()) + "AAA="
        ChatOneBotMessageLimits.check(chain(media("base64://" + encoded, "video")))
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotMessageLimits.check(chain(media("base64://" + encoded + "AAAA", "video")))
        }
        val attachment = media("base64://" + encoded)
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotMessageLimits.check(chain(node(chain(attachment)), node(chain(attachment))))
        }
    }
}

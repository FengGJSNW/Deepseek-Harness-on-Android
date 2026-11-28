package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
class ConversationFileIndexTest {
    @get:Rule val directory = TemporaryFolder()

    private fun id() = UUID.randomUUID().toString()

    @Test
    fun workLibraryContainsOnlySentUploadsAndExplicitDeliveries() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val owner = id()
        val store = AttachmentStore(context)
        fun save(name: String) =
            store.save(name.byteInputStream(), owner, name, "application/octet-stream")
        val input = save("input.bin")
        val output = save("report.docx")
        val published = save("bundle.zip")
        val internal = save("private-project-source.kt")
        val draft = save("unsent.txt")
        val messages =
            listOf(
                ChatEntry("user", "", files = listOf(input.id)),
                ChatEntry("assistant", "[Download report](${output.link})"),
                ChatEntry("file", "", files = listOf(published.id)),
                ChatEntry("terminal", "[Internal](${internal.link})", files = listOf(internal.id)),
                ChatEntry("system", "", files = listOf(draft.id)),
            )
        val result =
            loadWorkConversationFiles(
                context,
                listOf(ConversationFilesSession(owner, "Project", messages)),
            )
        assertEquals(setOf(input.id, output.id, published.id), result.map { it.id }.toSet())
        assertTrue(result.single { it.id == input.id }.uploaded)
        assertFalse(result.single { it.id == output.id }.uploaded)
        assertEquals("bundle.zip", result.single { it.id == published.id }.name)
        assertTrue(result.all { it.workSession == owner })
    }

    @Test
    fun markdownCodeExamplesAndUnlinkedProjectPathsAreNotDeliveries() {
        val linked = id()
        val example = id()
        val text =
            """
            [Report](dsha://file/$linked)
            ![Preview](dsha://file/$linked)
            `dsha://file/$example`
            `[Example](dsha://file/$example)`
            ```markdown
            [Example](dsha://file/$example)
            ```
            Created project /workspace/src/Main.kt and https://example.com/docs
            [Invalid](dsha://file/../../outside)
        """
                .trimIndent()
        assertEquals(listOf(linked), deliveredAttachmentIds(text))
        assertTrue(deliveredAttachmentIds("No published file here").isEmpty())
    }

    @Test
    fun missingForeignAndDamagedAttachmentsDoNotFallBackToScreens() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val owner = id()
        val foreign =
            AttachmentStore(context)
                .save("foreign".byteInputStream(), id(), "private.jpg", "image/jpeg")
        val damaged = id()
        val legacy = id()
        val missing = id()
        listOf(foreign.id, damaged, legacy).forEach {
            File(context.filesDir, "screens/$it.jpg").apply {
                parentFile!!.mkdirs()
                writeBytes(byteArrayOf(1))
            }
        }
        File(context.filesDir, "attachments/$damaged/metadata.json").apply {
            parentFile!!.mkdirs()
            writeText("broken metadata")
        }
        val result =
            loadWorkConversationFiles(
                context,
                listOf(
                    ConversationFilesSession(
                        owner,
                        "Legacy",
                        listOf(
                            ChatEntry(
                                "user",
                                "",
                                images = listOf(foreign.id, damaged, legacy, missing, "../outside"),
                            ),
                        ),
                    ),
                ),
            )
        assertEquals(listOf(legacy), result.map { it.id })
        assertTrue(result.single().legacyImage)
        assertFalse(File(context.filesDir, "attachments/$legacy").exists())
    }

    @Test
    fun chatLibraryDoesNotListUnsentUploadsAvatarOrWithdrawnAttachments() = runBlocking {
        val store = ChatDatabase(directory.newFolder())
        try {
            val room = "room"
            val role = "role"
            store.tx { store.edit("role", chatJson("id" to role, "room" to room, "name" to "鲸鲸")) }
            fun save(name: String) =
                store.upload(name.toByteArray(), name, "application/octet-stream").getString("id")
            val input = save("input.bin")
            val result = save("deliver.zip")
            val draft = save("never-sent.bin")
            val withdrawn = save("withdrawn.bin")
            val avatar = save("avatar.png")
            fun part(id: String) = chatJson("type" to "file", "id" to id)
            store.tx {
                store.exec("UPDATE roles SET avatar=? WHERE id=?", avatar, role)
                store.append(room, "user", JSONArray().put(part(input)))
                store.append(room, role, JSONArray().put(part(result)))
                store.append(room, "user", JSONArray().put(part(withdrawn)), status = "withdrawn")
                store.append(room, "user", JSONArray().put(part(draft)), status = "queued")
            }
            val files = loadLocalConversationChatFiles(store)
            assertEquals(setOf(input, result), files.map { it.id }.toSet())
            assertEquals("鲸鲸", files.first().conversation)
            assertEquals("deliver.zip", files.single { it.id == result }.name)
            assertTrue(files.single { it.id == input }.uploaded)
            assertFalse(files.single { it.id == result }.uploaded)
            assertTrue(files.all { it.chatService == "local" })
        } finally {
            store.db.close()
        }
    }

    @Test
    fun mediaPartsAreDirectSentReferencesAndKeepVideoIds() {
        val media = "a".repeat(64)
        val video = "video-" + "b".repeat(32)
        val parts =
            JSONArray()
                .put(chatJson("type" to "image", "id" to media))
                .put(chatJson("type" to "video", "id" to video))
                .put(chatJson("type" to "file", "id" to "../../outside"))
                .put(chatJson("type" to "reply", "id" to "c".repeat(64)))
                .put(
                    chatJson(
                        "type" to "forward",
                        "parts" to
                            JSONArray().put(chatJson("type" to "file", "id" to "d".repeat(64))),
                    ),
                )
        val message = chatJson("status" to "sent", "parts" to parts.toString())
        assertEquals(
            listOf(media, video),
            conversationChatFileParts(message).map { it.getString("id") },
        )
        message.put("status", "send_failed")
        assertTrue(conversationChatFileParts(message).isEmpty())
    }

    @Test
    fun cachedHistoriesStayInsideTheirServiceAndDeclaredRoom() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefs = context.getSharedPreferences("role-chat-client", Context.MODE_PRIVATE)
        val room = "room"
        fun message(id: String, roomId: String = room) =
            chatJson("id" to id, "room" to roomId, "status" to "sent")
        prefs
            .edit()
            .putString(
                "history.service-a.$room",
                JSONArray().put(message("a")).put(message("wrong", "other-room")).toString(),
            )
            .putString("history.service-b.$room", JSONArray().put(message("b")).toString())
            .putString(
                "history.service-a.deleted-room",
                JSONArray().put(message("deleted", "deleted-room")).toString(),
            )
            .commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val client = RoleChatClient(context, scope)
            val rooms = listOf(chatJson("id" to room, "name" to "Room"))
            assertEquals(
                listOf("a"),
                client.cachedFileMessages("service-a", rooms).map { it.getString("id") },
            )
            assertEquals(
                listOf("b"),
                client.cachedFileMessages("service-b", rooms).map { it.getString("id") },
            )
            assertTrue(client.cachedFileMessages("service-c", rooms).isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pollingAndStreamingSummariesDoNotChangeTheFileRefreshKey() {
        val room =
            chatJson(
                "id" to "room",
                "name" to "Chat",
                "last_seq" to 15,
                "last_status" to "streaming",
                "time" to 100,
            )
        val state = chatJson("rooms" to JSONArray().put(room))
        val before = conversationFilesRooms(state)
        room.put("summary", "new streaming text").put("unread", 2)
        state.put("revision", 999)
        assertEquals(before, conversationFilesRooms(state))
        room.put("last_status", "sent")
        assertNotEquals(before, conversationFilesRooms(state))
        assertFalse(hasConversationFile(ChatEntry("assistant", "Streaming text only")))
        assertTrue(hasConversationFile(ChatEntry("file", "", files = listOf(id()))))
    }
}

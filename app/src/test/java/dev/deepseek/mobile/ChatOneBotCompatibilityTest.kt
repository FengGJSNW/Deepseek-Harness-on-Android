package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CancellationException
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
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
class ChatOneBotCompatibilityTest {
    @get:Rule val directory = TemporaryFolder()

    private class Chat(val store: ChatDatabase, val context: Context) {
        val hooks = ChatExtensions { 0L }
        val received = mutableListOf<String>()
        val bot = ChatOneBot(store, context, hooks) { _, _, text -> received.add(text) }
        private val template =
            store.tx { store.edit("template", chatJson("name" to "协议边界测试")) }.getString("id")

        private fun role(name: String) = store.tx {
            store.edit("role", chatJson("name" to name, "external" to true, "template" to template))
        }

        val first = role("角色甲")
        val second = role("角色乙")
        val outsider = role("群外角色")
        val anotherOutsider = role("另一群外角色")
        val a = first.getString("id")
        val b = second.getString("id")
        val c = outsider.getString("id")
        val room =
            store
                .tx {
                    store.edit(
                        "group",
                        chatJson("name" to "测试群", "members" to JSONArray(listOf(a, b))),
                    )
                }
                .getString("room")
        val otherRoom =
            store
                .tx {
                    store.edit(
                        "group",
                        chatJson(
                            "name" to "其他群",
                            "members" to JSONArray(listOf(c, anotherOutsider.getString("id"))),
                        ),
                    )
                }
                .getString("room")

        fun append(author: String, parts: JSONArray, inRoom: String = room): String = store.tx {
            store.append(inRoom, author, parts)
        }

        fun messageParams(id: String) = chatJson("message_id" to bot.number(id))

        fun send(message: Any, autoEscape: Boolean = false): JSONObject =
            bot.action(
                a,
                "send_group_msg",
                chatJson(
                    "group_id" to bot.number(room),
                    "message" to message,
                    "auto_escape" to autoEscape,
                ),
            ) as JSONObject

        fun register(
            stage: ChatExtensionStage,
            handler: (ChatExtensionEvent) -> ChatExtensionDecision,
        ): AutoCloseable {
            val target =
                ChatExtensionTarget(
                    store.id,
                    room,
                    a,
                    ChatProfiles(context).active(a).getString("id"),
                )
            return hooks.register(
                target,
                object : ChatExtension {
                    override val id = "test.protocol"

                    override fun onEvent(
                        event: ChatExtensionEvent,
                        context: ChatExtensionContext,
                    ): ChatExtensionDecision =
                        if (event.stage == stage) handler(event) else ChatExtensionDecision.Continue
                },
            )
        }
    }

    private fun withChat(block: (Chat) -> Unit) {
        val store = ChatDatabase(directory.newFolder())
        try {
            block(Chat(store, ApplicationProvider.getApplicationContext()))
        } finally {
            store.db.close()
        }
    }

    private class CapturingSocket : WebSocket {
        private val frames = mutableListOf<String>()

        override fun request(): Request = Request.Builder().url("ws://127.0.0.1:1").build()

        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            frames.add(text)
            return true
        }

        override fun send(bytes: ByteString): Boolean = false

        override fun close(code: Int, reason: String?): Boolean = true

        override fun cancel() {}

        fun events(): List<JSONObject> =
            frames.map { JSONObject(it) }.filter { it.optString("post_type") != "meta_event" }
    }

    /**
     * Populate only connection bookkeeping; tick must not create a real WebSocket in these tests.
     */
    @Suppress("UNCHECKED_CAST")
    private fun attachSocket(chat: Chat, socket: CapturingSocket) {
        fun field(name: String): Any =
            ChatOneBot::class
                .java
                .getDeclaredField(name)
                .apply { isAccessible = true }
                .get(chat.bot)
        synchronized(chat.bot) {
            (field("sockets") as MutableMap<String, WebSocket>)[chat.a] = socket
            (field("connected") as MutableSet<String>).add(chat.a)
        }
    }

    private fun queuedInput(chat: Chat): String {
        val id = chat.append("user", JSONArray().put(textPart("不得在作用域失效后发送")))
        chat.store.tx {
            chat.store.exec("INSERT INTO bots VALUES(?,?,'')", chat.a, "ws://127.0.0.1:1")
            chat.bot.publish(chat.room, id, "user")
        }
        return id
    }

    private fun queueState(chat: Chat, id: String): String =
        chat.store
            .get("SELECT state FROM bot_queue WHERE role=? AND event=?", chat.a, id)
            .getString("state")

    @Test
    fun cqFaceAndAtAllRoundTripThroughStoredMessages() = withChat { chat ->
        val sent = chat.send("前[CQ:face,id=14][CQ:at,qq=all]后")
        val id = chat.bot.key(sent.getString("message_id"))
        val parts = chat.store.message(id).items("parts")
        assertEquals(listOf("text", "text", "at", "text"), parts.map { it.getString("type") })
        assertEquals("14", parts[1].getString("onebot_face"))
        assertEquals("all", parts[2].getString("id"))
        val response = chat.bot.action(chat.b, "get_msg", chat.messageParams(id)) as JSONObject
        val wire = response.items("message")
        assertEquals(listOf("text", "face", "at", "text"), wire.map { it.getString("type") })
        assertEquals("14", wire[1].getJSONObject("data").getString("id"))
        assertEquals("all", wire[2].getJSONObject("data").getString("qq"))
        assertEquals(sent.getLong("message_id"), response.getLong("message_id"))
    }

    @Test
    fun autoEscapeCannotCreateMentionsOrDecodeUserLiteralEntities() = withChat { chat ->
        val raw = "&amp; &#91; [CQ:at,qq=all]"
        val sent = chat.send(raw, autoEscape = true)
        val id = chat.bot.key(sent.getString("message_id"))
        val parts = chat.store.message(id).items("parts")
        assertEquals(1, parts.size)
        assertEquals("text", parts.single().getString("type"))
        assertEquals(raw, parts.single().getString("text"))
    }

    @Test
    fun memberAndRoomQueriesRejectActorsOutsideTheirScope() = withChat { chat ->
        val group = chat.bot.number(chat.room)
        val foreignGroup = chat.bot.number(chat.otherRoom)
        val foreignUser = chat.bot.number(chat.c)
        for (action in listOf("get_group_info", "get_group_member_list", "get_group_msg_history")) {
            assertThrows(action, IllegalArgumentException::class.java) {
                chat.bot.action(chat.a, action, chatJson("group_id" to foreignGroup))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            chat.bot.action(
                chat.a,
                "get_group_info",
                chatJson("group_id" to chat.bot.number(chat.first.getString("room"))),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            chat.bot.action(
                chat.a,
                "get_group_member_info",
                chatJson("group_id" to group, "user_id" to foreignUser),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            chat.bot.action(chat.a, "get_stranger_info", chatJson("user_id" to foreignUser))
        }
        val member =
            chat.bot.action(
                chat.a,
                "get_group_member_info",
                chatJson("group_id" to group, "user_id" to chat.bot.number(chat.b)),
            ) as JSONObject
        assertEquals(chat.bot.number(chat.b), member.getLong("user_id"))
        val visible = chat.bot.action(chat.a, "get_group_list", JSONObject()) as JSONArray
        assertEquals(
            listOf(group),
            (0 until visible.length()).map { visible.getJSONObject(it).getLong("group_id") },
        )
        val privateMessage =
            chat.append("user", JSONArray().put(textPart("私聊内容")), chat.outsider.getString("room"))
        assertThrows(IllegalArgumentException::class.java) {
            chat.bot.action(chat.a, "get_msg", chat.messageParams(privateMessage))
        }
        chat.store.tx {
            chat.store.exec("DELETE FROM members WHERE room=? AND role=?", chat.room, chat.a)
        }
        assertThrows(IllegalArgumentException::class.java) {
            chat.bot.action(chat.a, "get_group_member_list", chatJson("group_id" to group))
        }
    }

    @Test
    fun deletionIsOwnerOnlyAndWithdrawnMessagesCannotBeReadOrDeletedAgain() = withChat { chat ->
        val user = chat.append("user", JSONArray().put(textPart("用户内容")))
        val other = chat.append(chat.b, JSONArray().put(textPart("另一角色内容")))
        val own = chat.append(chat.a, JSONArray().put(textPart("自己的内容")))
        for (id in listOf(user, other)) {
            assertThrows(IllegalArgumentException::class.java) {
                chat.bot.action(chat.a, "delete_msg", chat.messageParams(id))
            }
            assertEquals("sent", chat.store.message(id).getString("status"))
        }
        chat.bot.action(chat.a, "delete_msg", chat.messageParams(own))
        assertEquals("withdrawn", chat.store.message(own).getString("status"))
        assertEquals(0, chat.store.message(own).getJSONArray("parts").length())
        for (reader in listOf(chat.a, chat.b)) {
            assertThrows(IllegalArgumentException::class.java) {
                chat.bot.action(reader, "get_msg", chat.messageParams(own))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            chat.bot.action(chat.a, "delete_msg", chat.messageParams(own))
        }
    }

    @Test
    fun stoppingAForwardBeforeSendLeavesNeitherMessageNorForwardRows() = withChat { chat ->
        var calls = 0
        var inTransaction = true
        val registration =
            chat.register(ChatExtensionStage.BEFORE_SEND) {
                calls++
                inTransaction = chat.store.db.inTransaction()
                ChatExtensionDecision.Stop
            }
        try {
            val nodes =
                JSONArray()
                    .put(
                        chat.bot.segment(
                            "node",
                            chatJson(
                                "name" to "角色甲",
                                "uin" to chat.bot.number(chat.a),
                                "content" to
                                    JSONArray()
                                        .put(chat.bot.segment("text", chatJson("text" to "转发内容"))),
                            ),
                        ),
                    )
            assertThrows(CancellationException::class.java) {
                chat.bot.action(
                    chat.a,
                    "send_group_forward_msg",
                    chatJson("group_id" to chat.bot.number(chat.room), "messages" to nodes),
                )
            }
            assertEquals(1, calls)
            assertFalse(inTransaction)
            assertTrue(chat.store.rows("SELECT id FROM messages").isEmpty())
            assertTrue(chat.store.rows("SELECT id FROM chat_forwards").isEmpty())
            assertTrue(chat.received.isEmpty())
        } finally {
            registration.close()
        }
    }

    @Test
    fun cancellationFromAfterSendDoesNotEraseACommittedReceiptOrNotification() = withChat { chat ->
        var calls = 0
        var inTransaction = true
        var observedStatus = ""
        val registration =
            chat.register(ChatExtensionStage.AFTER_SEND) {
                calls++
                inTransaction = chat.store.db.inTransaction()
                observedStatus =
                    chat.store.message(requireNotNull(it.message).messageId).getString("status")
                throw CancellationException("observer cancelled after commit")
            }
        try {
            val result = chat.send("已提交")
            val id = chat.bot.key(result.getString("message_id"))
            assertEquals(1, calls)
            assertFalse(inTransaction)
            assertEquals("sent", observedStatus)
            assertEquals("sent", chat.store.message(id).getString("status"))
            assertEquals(listOf("已提交"), chat.received)
            assertEquals(1, chat.store.rows("SELECT id FROM messages").size)
        } finally {
            registration.close()
        }
    }

    @Test
    fun publishingABatchKeepsPokeSeparateAndSkipsWithdrawnOrForeignMessages() = withChat { chat ->
        val first = chat.append("user", JSONArray().put(textPart("第一条")))
        val poke = chat.append("user", JSONArray().put(chatJson("type" to "poke", "id" to chat.a)))
        val erased = chat.append("user", JSONArray().put(textPart("已撤回")))
        val foreign = chat.append("user", JSONArray().put(textPart("其他群")), chat.otherRoom)
        val last = chat.append("user", JSONArray().put(textPart("最后一条")))
        chat.store.tx {
            chat.store.exec("INSERT INTO bots VALUES(?,?,'')", chat.a, "ws://127.0.0.1:1")
            chat.store.exec("UPDATE messages SET status='withdrawn' WHERE id=?", erased)
            chat.store.exec(
                "INSERT OR REPLACE INTO meta VALUES(?,?)",
                "batch:$last",
                JSONArray(listOf(first, poke, erased, foreign, last)).toString(),
            )
            chat.bot.publish(chat.room, last, "user")
            chat.bot.publish(chat.room, last, "user")
        }
        val queued =
            chat.store
                .rows(
                    "SELECT q.event FROM bot_queue q JOIN messages m ON m.id=q.event WHERE q.role=? ORDER BY m.seq",
                    chat.a,
                )
                .map { it.getString("event") }
        assertEquals(listOf(first, poke, last), queued)
        val events = queued.map { chat.bot.event(chat.a, chat.store.message(it)) }
        assertEquals(
            listOf("message", "notice", "message"),
            events.map { it.getString("post_type") },
        )
        assertEquals("poke", events[1].getString("sub_type"))
        assertEquals(chat.bot.number(chat.a), events[1].getLong("target_id"))
        assertEquals(1, events[0].getJSONArray("message").length())
        assertEquals(1, events[2].getJSONArray("message").length())
    }

    @Test
    fun aQueuedInputWithAnUnchangedScopeIsForwardedExactlyOnce() = withChat { chat ->
        val id = queuedInput(chat)
        val socket = CapturingSocket()
        attachSocket(chat, socket)
        chat.bot.tick()
        chat.bot.tick()
        val sent = socket.events()
        assertEquals(1, sent.size)
        assertEquals("message", sent.single().getString("post_type"))
        assertEquals(chat.bot.number(id), sent.single().getLong("message_id"))
        assertEquals("dispatched", queueState(chat, id))
    }

    @Test
    fun anInputHookRemovingItsRoleCannotForwardTheCapturedMessage() = withChat { chat ->
        val id = queuedInput(chat)
        val socket = CapturingSocket()
        attachSocket(chat, socket)
        var calls = 0
        var outsideLocks = false
        val registration =
            chat.register(ChatExtensionStage.INPUT) {
                calls++
                outsideLocks = !chat.store.db.inTransaction() && !Thread.holdsLock(chat.bot)
                chat.store.tx {
                    chat.store.exec(
                        "DELETE FROM members WHERE room=? AND role=?",
                        chat.room,
                        chat.a,
                    )
                }
                ChatExtensionDecision.Continue
            }
        try {
            chat.bot.tick()
            assertEquals(1, calls)
            assertTrue(outsideLocks)
            assertTrue(socket.events().isEmpty())
            assertEquals("failed", queueState(chat, id))
        } finally {
            registration.close()
        }
        chat.store.tx { chat.store.exec("INSERT INTO members VALUES(?,?)", chat.room, chat.a) }
        chat.bot.tick()
        assertTrue(socket.events().isEmpty())
        assertEquals("failed", queueState(chat, id))
    }

    @Test
    fun anInputHookSwitchingProfilesCannotForwardUsingTheOldProfile() = withChat { chat ->
        val id = queuedInput(chat)
        val socket = CapturingSocket()
        attachSocket(chat, socket)
        val profiles = ChatProfiles(chat.context)
        val previous = profiles.assignment(chat.a)
        val replacement = profiles.newProfile("队列作用域回归")
        profiles.save(replacement)
        var calls = 0
        val registration =
            chat.register(ChatExtensionStage.INPUT) {
                calls++
                profiles.assign(chat.a, replacement.getString("id"))
                ChatExtensionDecision.Continue
            }
        try {
            chat.bot.tick()
            assertEquals(1, calls)
            assertTrue(socket.events().isEmpty())
            assertEquals("failed", queueState(chat, id))
            registration.close()
            profiles.assign(chat.a, previous)
            chat.bot.tick()
            assertTrue(socket.events().isEmpty())
            assertEquals("failed", queueState(chat, id))
        } finally {
            registration.close()
            profiles.assign(chat.a, previous)
            profiles.remove(replacement.getString("id"))
        }
    }

    @Test
    fun anInputHookWithdrawingTheMessageCannotForwardItsCapturedBody() = withChat { chat ->
        val id = queuedInput(chat)
        val socket = CapturingSocket()
        attachSocket(chat, socket)
        var calls = 0
        val registration =
            chat.register(ChatExtensionStage.INPUT) {
                calls++
                chat.store.tx {
                    chat.store.exec(
                        "UPDATE messages SET status='withdrawn',parts='[]' WHERE id=?",
                        id,
                    )
                }
                ChatExtensionDecision.Continue
            }
        try {
            chat.bot.tick()
            assertEquals(1, calls)
            assertTrue(socket.events().isEmpty())
            assertEquals("withdrawn", chat.store.message(id).getString("status"))
            assertEquals("failed", queueState(chat, id))
            chat.bot.tick()
            assertEquals(1, calls)
            assertTrue(socket.events().isEmpty())
        } finally {
            registration.close()
        }
    }

    @Test
    fun wireBudgetIncludesRepeatedMediaAndNestedForwardNodes() = withChat { chat ->
        val half =
            chat.store
                .upload(ByteArray(4 * 1024 * 1024), "half.bin", "application/octet-stream")
                .getString("id")
        val tiny =
            chat.store
                .upload(byteArrayOf(1), "tiny.bin", "application/octet-stream")
                .getString("id")
        fun file(id: String) = chatJson("type" to "file", "id" to id)
        fun forward(parts: JSONArray) =
            chatJson(
                "type" to "forward",
                "id" to "test-forward",
                "nodes" to JSONArray().put(chatJson("parts" to parts)),
            )
        val exact = JSONArray().put(file(half)).put(forward(JSONArray().put(file(half))))
        chat.bot.validateWireParts(exact)
        val overflow = JSONArray(exact.toString()).put(forward(JSONArray().put(file(tiny))))
        assertThrows(IllegalArgumentException::class.java) { chat.bot.validateWireParts(overflow) }
    }

    @Test
    fun readingForwardMessagesSharesOneWireBudgetAcrossAllNodes() = withChat { chat ->
        val file =
            chat.store
                .upload(ByteArray(4 * 1024 * 1024), "part.bin", "application/octet-stream")
                .getString("id")
        val nodes = JSONArray()
        repeat(3) {
            nodes.put(
                chatJson(
                    "name" to "角色甲",
                    "uin" to chat.bot.number(chat.a),
                    "time" to 1,
                    "parts" to JSONArray().put(chatJson("type" to "file", "id" to file)),
                ),
            )
        }
        val forward = chat.store.tx { chat.bot.forward(chat.room, nodes) }.getString("id")
        assertThrows(IllegalArgumentException::class.java) {
            chat.bot.action(chat.a, "get_forward_msg", chatJson("id" to forward))
        }
    }
}

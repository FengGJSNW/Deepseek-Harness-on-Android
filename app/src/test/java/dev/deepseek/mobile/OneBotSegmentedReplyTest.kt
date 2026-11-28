package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
class OneBotSegmentedReplyTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun outboundBatchUsesOnlyRetainedMessagesInTheirOriginalOrder() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ChatDatabase(directory.newFolder())
        try {
            val protocol = ChatOneBot(store, context) { _, _, _ -> }
            val template =
                store.tx { store.edit("template", chatJson("name" to "批次验收")) }.getString("id")
            val actor = store.tx {
                store.edit(
                    "role",
                    chatJson("name" to "外部角色", "external" to true, "template" to template),
                )
            }
            val room = actor.getString("room")
            val first = store.tx {
                store.append(
                    room,
                    "user",
                    JSONArray().put(chatJson("type" to "text", "text" to "第一条")),
                )
            }
            val erased = store.tx {
                store.append(
                    room,
                    "user",
                    JSONArray().put(chatJson("type" to "text", "text" to "已撤回")),
                )
            }
            val last = store.tx {
                store.append(
                    room,
                    "user",
                    JSONArray().put(chatJson("type" to "text", "text" to "最后一条")),
                )
            }
            store.tx {
                store.exec("UPDATE messages SET status='withdrawn',parts='[]' WHERE id=?", erased)
                store.exec(
                    "INSERT OR REPLACE INTO meta VALUES(?,?)",
                    "batch:" + last,
                    JSONArray(listOf(first, erased, last)).toString(),
                )
            }
            val parts = protocol.deliveredMessage(last).items("parts")
            assertEquals(listOf("第一条", "最后一条"), parts.map { it.getString("text") })
            assertEquals(last, protocol.deliveredMessage(last).getString("id"))
            assertEquals(1, store.message(last).getJSONArray("parts").length())
        } finally {
            store.db.close()
        }
    }

    @Test
    fun respectsRolePolicyAndOnlyAcknowledgesTheFirstSegment() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ChatDatabase(directory.newFolder())
        try {
            val received = mutableListOf<String>()
            val protocol = ChatOneBot(store, context) { _, _, text -> received += text }
            val template =
                store.tx { store.edit("template", chatJson("name" to "分段测试")) }.getString("id")
            val actor = store.tx {
                store.edit(
                    "role",
                    chatJson("name" to "外部角色", "external" to true, "template" to template),
                )
            }
            val role = actor.getString("id")
            val room = actor.getString("room")
            val user = protocol.number("user")
            fun params(message: Any) = chatJson("user_id" to user, "message" to message)
            val settings = ChatProfiles(context)
            val profile = settings.newProfile("分段设置")
            val section = "platform_settings.segmented_reply."
            settings.update(profile, section + "enable", true)
            settings.update(profile, section + "interval", "0,0")
            settings.assign(role, profile.getString("id"))
            val ids = mutableListOf<Long>()
            fun ack(data: Any) {
                ids.add((data as JSONObject).getLong("message_id"))
            }

            protocol.remoteAction(role, "send_private_msg", params("一。二。"), ::ack)
            assertEquals(listOf("一。二。"), received)

            settings.update(profile, section + "only_llm_result", false)
            val text =
                JSONArray()
                    .put(protocol.segment("text", chatJson("text" to "三。")))
                    .put(protocol.segment("text", chatJson("text" to "四。")))
            protocol.remoteAction(role, "send_msg", params(text)) {
                assertEquals("三。", received.last())
                ack(it)
            }
            assertEquals(listOf("一。二。", "三。", "四。"), received)
            val first = protocol.key(ids.last().toString())
            assertEquals("三。", store.summary(store.message(first).getJSONArray("parts")))
            assertEquals(2, ids.size)
            assertEquals(3, store.rows("SELECT id FROM messages WHERE room=?", room).size)

            val mixed =
                JSONArray()
                    .put(protocol.segment("text", chatJson("text" to "五。六。")))
                    .put(protocol.segment("at", chatJson("qq" to user)))
            protocol.remoteAction(role, "send_private_msg", params(mixed), ::ack)
            assertEquals(4, received.size)
            assertEquals(
                2,
                store.message(protocol.key(ids.last().toString())).getJSONArray("parts").length(),
            )

            settings.update(profile, section + "interval", "30,30")
            val pending =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    protocol.remoteAction(role, "send_private_msg", params("七。八。"), ::ack)
                }
            assertEquals("七。", received.last())
            pending.cancelAndJoin()
            assertEquals(5, received.size)
            assertEquals(4, ids.size)
        } finally {
            store.db.close()
        }
    }
}

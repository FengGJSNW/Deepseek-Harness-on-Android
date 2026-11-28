package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
class OneBotHistoryTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun pokePluginCanReadRealGroupHistoryAndPokeItsSender() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ChatDatabase(directory.newFolder())
        try {
            val bot = ChatOneBot(store, context) { _, _, _ -> }
            val template =
                store.tx { store.edit("template", chatJson("name" to "历史回归")) }.getString("id")
            fun role(name: String) = store.tx {
                store.edit(
                    "role",
                    chatJson("name" to name, "external" to true, "template" to template),
                )
            }
            val first = role("角色甲")
            val second = role("角色乙")
            val stranger = role("群外角色")
            val a = first.getString("id")
            val b = second.getString("id")
            val room =
                store
                    .tx {
                        store.edit(
                            "group",
                            chatJson("name" to "小群", "members" to JSONArray(listOf(a, b))),
                        )
                    }
                    .getString("room")
            val group = bot.number(room)
            val ids =
                (1..25).map { i ->
                    store.tx {
                        store.append(
                            room,
                            if (i % 2 == 0) a else "user",
                            JSONArray().put(textPart("消息$i")),
                        )
                    }
                }
            store.tx {
                store.append(room, b, JSONArray().put(textPart("未完成")), status = "streaming")
                store.append(room, "user", JSONArray().put(textPart("已撤回")), status = "withdrawn")
                store.append(room, a, JSONArray().put(chatJson("type" to "poke", "id" to "user")))
                store.append(first.getString("room"), "user", JSONArray().put(textPart("私聊不可见")))
            }
            fun history(params: JSONObject = chatJson("group_id" to group)) =
                (bot.action(a, "get_group_msg_history", params) as JSONObject).items("messages")
            val messages = history()
            assertEquals(20, messages.size)
            assertEquals(
                ids.takeLast(20).map(bot::number),
                messages.map { it.getLong("message_id") },
            )
            assertTrue(
                messages.all {
                    it.getLong("group_id") == group && it.optString("post_type") == "message"
                },
            )
            assertTrue(
                messages.all {
                    it.getJSONObject("sender").getLong("user_id") in
                        listOf(bot.number(a), bot.number("user"))
                },
            )
            val anchor = store.message(ids[9]).getLong("seq")
            assertEquals(
                ids.subList(7, 10).map(bot::number),
                history(chatJson("group_id" to group, "message_seq" to anchor, "count" to 3)).map {
                    it.getLong("message_id")
                },
            )
            assertEquals(
                anchor,
                (bot.action(a, "get_msg", chatJson("message_id" to bot.number(ids[9])))
                        as JSONObject)
                    .getLong("message_seq"),
            )
            assertThrows(IllegalArgumentException::class.java) {
                bot.action(
                    stranger.getString("id"),
                    "get_group_msg_history",
                    chatJson("group_id" to group),
                )
            }
            assertThrows(IllegalArgumentException::class.java) {
                history(chatJson("group_id" to bot.number(first.getString("room"))))
            }
            assertThrows(IllegalArgumentException::class.java) {
                history(chatJson("group_id" to group, "count" to 10000))
            }
            val settings = ChatProfiles(context)
            val profile = settings.newProfile("反戳测试")
            settings.update(profile, "extensions.poke.enabled", true)
            settings.assign(a, profile.getString("id"))
            val result =
                bot.action(
                    a,
                    "group_poke",
                    chatJson("group_id" to group, "user_id" to bot.number("user")),
                ) as JSONObject
            val sent =
                store.message(bot.key(result.getString("message_id"))).items("parts").single()
            assertEquals("poke", sent.getString("type"))
            assertEquals("user", sent.getString("id"))
            store.tx { store.exec("DELETE FROM members WHERE room=? AND role=?", room, a) }
            assertThrows(IllegalArgumentException::class.java) { history() }
        } finally {
            store.db.close()
        }
    }
}

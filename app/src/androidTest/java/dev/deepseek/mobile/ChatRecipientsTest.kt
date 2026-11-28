package dev.deepseek.mobile

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatRecipientsTest {
    @Test
    fun groupMediaIsPreparedOnlyForTheAddressedLocalRole() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = NativeChatService.get(context)
        val store = service.store
        val profiles = ChatProfiles(context)
        val profile = profiles.newProfile("群聊媒体测试")
        val id = profile.getString("id")
        // Bind every test operation explicitly so this case never uses a live provider.
        profiles.update(profile, "models.chat", JSONArray())
        profiles.update(profile, "models.stt", JSONArray())
        profiles.update(profile, "kb_enabled", false)
        profiles.update(profile, "provider_ltm_settings.group_icl_enable", false)
        profiles.update(profile, "provider_settings.wake_prefix", "")
        try {
            fun api(route: String, data: JSONObject) =
                JSONObject(
                    service
                        .request(route, data.toString().toByteArray(), "", "")
                        .toString(Charsets.UTF_8),
                )
            val template = api("template", chatJson("name" to "媒体测试人格")).getString("id")
            val roles =
                (1..2).map {
                    api("role", chatJson("template" to template, "name" to "测试成员" + it))
                        .getString("id")
                        .also { role -> profiles.assign(role, id) }
                }
            val room =
                api(
                        "group",
                        chatJson(
                            "members" to JSONArray(roles),
                            "name" to "媒体测试",
                            "strategy" to "mention",
                        ),
                    )
                    .getString("room")
            val file = store.upload(byteArrayOf(1, 2), "test.aac", "audio/aac")
            fun send(mention: Boolean): String {
                val parts =
                    JSONArray().put(chatJson("type" to "audio", "id" to file.getString("id")))
                if (mention) parts.put(chatJson("type" to "at", "id" to roles.first()))
                return api("send", chatJson("room" to room, "id" to chatId(), "parts" to parts))
                    .getString("id")
            }
            fun await(check: () -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 10000
                while (!check() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25)
                assertTrue(check())
            }
            val silent = send(false)
            await { store.rows("SELECT v FROM meta WHERE k=?", "batch:" + silent).isNotEmpty() }
            assertTrue(store.rows("SELECT v FROM meta WHERE k=?", "prepared:" + silent).isEmpty())
            assertTrue(store.rows("SELECT role FROM turns WHERE event=?", silent).isEmpty())

            val direct = send(true)
            await { store.rows("SELECT v FROM meta WHERE k=?", "prepared:" + direct).isNotEmpty() }
            val result =
                JSONObject(
                    store.get("SELECT v FROM meta WHERE k=?", "prepared:" + direct).getString("v"),
                )
            assertEquals(setOf(roles.first()), result.keys().asSequence().toSet())
            assertEquals(
                listOf(roles.first()),
                store.rows("SELECT role FROM turns WHERE event=?", direct).map {
                    it.getString("role")
                },
            )
        } finally {
            profiles.remove(id)
        }
    }
}

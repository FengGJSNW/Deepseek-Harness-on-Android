package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatProfileContractTest {
    @Test
    fun profileRoundTripAndRoleFallback() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = ChatProfiles(ctx)
        val p = store.newProfile("旅行")
        val ordered =
            JSONArray()
                .put(chatJson("ref" to "off", "enabled" to false))
                .put(chatJson("ref" to "first", "enabled" to true))
        store.update(p, "models.chat", ordered)
        store.assign("a", p.getString("id"))
        store.select(p.getString("id"))
        assertEquals(listOf("first"), profileQueue(ChatProfiles(ctx).active("a"), "models.chat"))
        assertEquals("default", store.active("b").getString("id"))
        val copy = store.import(store.export(p))
        assertNotEquals(copy.getString("id"), p.getString("id"))
        store.setDefault(copy.getString("id"))
        store.remove(p.getString("id"))
        assertEquals(copy.getString("id"), store.active("a").getString("id"))
        assertEquals(copy.getString("id"), store.currentId())
        assertThrows(IllegalArgumentException::class.java) {
            store.update(copy, "kb_final_top_k", 0)
        }
        assertThrows(Exception::class.java) { store.import("{}") }
        assertEquals(2, store.all().size)
    }

    @Test
    fun searchShapesAndNetworkBoundaries() {
        val r = chatJson("query" to "Android", "count" to 4)
        for ((provider, url) in searchEndpoints) {
            val adapter = SearchRequest(provider, url, "test-only")
            val obj =
                chatJson("url" to "https://example.org", "title" to "Found", "name" to "Found")
            val rows = JSONArray().put(obj)
            val body =
                when (provider) {
                    "brave" -> chatJson("web" to chatJson("results" to rows))
                    "bocha" -> chatJson("data" to chatJson("webPages" to chatJson("value" to rows)))
                    "firecrawl" -> chatJson("data" to chatJson("web" to rows))
                    "baidu_ai_search" -> chatJson("references" to rows)
                    else -> chatJson("results" to rows)
                }
            assertEquals(
                "Found",
                adapter.normalized(body).items("results").single().getString("title"),
            )
            val conn = adapter.open(r)
            assertFalse(conn.instanceFollowRedirects)
            assertEquals(if (provider == "brave") "GET" else "POST", conn.requestMethod)
            conn.disconnect()
        }
        assertThrows(IllegalArgumentException::class.java) {
            searchEndpoint(
                chatJson("provider" to "brave", "address" to searchEndpoints["brave"]),
                OfficialWebTool.FETCH,
            )
        }
        assertEquals("wss://bot.example.org:6200/ws", relayAddress("bot.example.org:6200"))
        assertEquals("ws://127.0.0.1:6200/ws", relayAddress("ws://127.0.0.1:6200"))
        assertThrows(IllegalArgumentException::class.java) {
            relayAddress("wss://name:pass@example.org/ws")
        }
    }

    @Test
    fun splitPreservesUnmatchedTailAndDisabledMode() {
        val s = ChatProfiles(ApplicationProvider.getApplicationContext())
        val p = s.active()
        val policy = ChatReplyPolicy(s, p)
        assertEquals(listOf("一。二"), policy.parts("一。二"))
        s.update(p, "platform_settings.segmented_reply.enable", true)
        assertEquals(listOf("一。", "二"), policy.parts("一。二"))
        assertThrows(Exception::class.java) {
            s.update(p, "platform_settings.segmented_reply.regex", "(")
        }
    }
}

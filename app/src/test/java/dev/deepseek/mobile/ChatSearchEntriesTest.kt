package dev.deepseek.mobile

import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatSearchEntriesTest {
    private fun room(id: String) = chatJson("id" to id, "name" to "群聊", "time" to 10)

    private fun message(id: String, text: String, room: String = "r", status: String = "sent") =
        chatJson(
            "id" to id,
            "room" to room,
            "status" to status,
            "stamp" to 10,
            "author" to "user",
            "parts" to JSONArray().put(chatJson("type" to "text", "text" to text)),
        )

    private fun snapshot(vararg rooms: JSONObject) = chatJson("rooms" to JSONArray(rooms.toList()))

    @Test
    fun messageHitsKeepOriginAndShowSnippetNearMatchWithoutChangingWorkTargets() {
        val body = "开头".repeat(100) + "定位关键字" + "后文".repeat(100)
        val index =
            buildChatSearchIndex("server-a", snapshot(room("r"))) {
                listOf(message("m1", body))
            }
        val result = searchDrawerItems(index.items, "定位关键字", DrawerSearchKind.CHATS).single()
        assertEquals("server-a", result.chatServiceId)
        assertEquals("r", result.chatRoomId)
        assertEquals("m1", result.chatMessageId)
        assertTrue(result.snippet.contains("定位关键字"))
        assertTrue(result.snippet.length <= 122)
        assertEquals(1, searchDrawerItems(index.items, "", DrawerSearchKind.ALL).size)
        assertEquals(1, searchDrawerItems(index.items, "群聊", DrawerSearchKind.ALL).size)
        val work =
            DrawerSearchItem(
                "work",
                DrawerSearchKind.CHATS,
                "工作",
                "项目",
                "work-room",
                terms = listOf("定位关键字"),
            )
        assertEquals(work, searchDrawerItems(listOf(work), "定位关键字", DrawerSearchKind.ALL).single())
    }

    @Test
    fun excludesDeletedAndCrossRoomRecordsAndPreservesDistinctServiceOrigins() {
        fun index(service: String) =
            buildChatSearchIndex(service, snapshot(room("r"))) {
                listOf(
                    message("gone", "针", status = "withdrawn"),
                    message("elsewhere", "针", room = "other"),
                    message("m", "针"),
                )
            }
        val results =
            searchDrawerItems(index("a").items + index("b").items, "针", DrawerSearchKind.ALL)
        assertEquals(2, results.size)
        assertEquals(setOf("a", "b"), results.map { it.chatServiceId }.toSet())
        assertEquals(2, results.map { it.id }.distinct().size)
    }

    @Test
    fun boundsCacheReadsAndMessagesAndSkipsOneBrokenRoomWithoutSwallowingCancellation() {
        var reads = 0
        val index =
            buildChatSearchIndex(
                "local",
                snapshot(*(0 until 120).map { room("r$it") }.toTypedArray()),
            ) {
                reads++
                (0 until 500).map { n -> message("$it-$n", "缓存", room = it) }
            }
        assertEquals(100, index.items.count { it.chatMessageId.isEmpty() })
        assertEquals(2000, index.items.count { it.chatMessageId.isNotEmpty() })
        assertEquals(10, reads)
        assertFalse(index.items.any { it.chatMessageId == "r0-0" })
        val broken =
            buildChatSearchIndex("local", snapshot(room("bad"), room("r"))) {
                if (it == "bad") error("broken cache") else listOf(message("ok", "缓存"))
            }
        assertEquals(
            "ok",
            searchDrawerItems(broken.items, "缓存", DrawerSearchKind.ALL).single().chatMessageId,
        )
        assertThrows(CancellationException::class.java) {
            buildChatSearchIndex("local", snapshot(room("r"))) { throw CancellationException() }
        }
    }

    @Test
    fun missingWithdrawnAndEmptyLocationNeverSelectAnotherMessage() {
        val messages = listOf(message("m1", "正文"), message("gone", "撤回", status = "withdrawn"))
        assertEquals(0, chatLocationIndex(messages, "m1"))
        assertEquals(-1, chatLocationIndex(messages, "gone"))
        assertEquals(-1, chatLocationIndex(messages, "missing"))
        assertEquals(-1, chatLocationIndex(messages, ""))
    }

    @Test
    fun snippetKeepsSurrogatePairsIntactAtWindowEdges() {
        val body = "😀".repeat(100) + "命中" + "😀".repeat(100)
        val text = chatSearchSnippet(body, "命中", 31)
        assertTrue(text.contains("命中"))
        assertTrue(text.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == text)
    }
}

package dev.deepseek.mobile

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatReplyCodecTest {
    private fun text(value: String) =
        chatJson("type" to "text", "data" to chatJson("text" to value))

    private fun event(message: Any) =
        chatJson(
            "time" to 1795649539,
            "self_id" to 10001,
            "user_id" to 10001,
            "post_type" to "message",
            "message_type" to "private",
            "message" to message,
            "raw_message" to "Do not duplicate this field",
            "sender" to chatJson("nickname" to "角色"),
        )

    @Test
    fun eventEnvelopeProducesOnlyItsMessage() {
        val content = event(JSONArray().put(text("第一句")).put(text("第二句"))).toString()
        val result = ChatReplyCodec.decode(content)!!
        assertEquals(1, result.length())
        assertEquals(2, result.getJSONArray(0).length())
        assertEquals("第一句第二句", ChatReplyCodec.historicalText(content))
        assertFalse(result.toString().contains("self_id"))
    }

    @Test
    fun messageOnlyEnvelopePreservesEverySegmentAndRepairsHistory() {
        val segments = JSONArray().put(text("第一段，包含“引号”。")).put(text("第二段。"))
        val source = chatJson("message" to segments).toString()
        assertEquals(
            segments.toString(),
            ChatReplyCodec.decode(source)!!.getJSONArray(0).toString(),
        )
        assertEquals("第一段，包含“引号”。第二段。", ChatReplyCodec.historicalText(source))
        val multiple =
            chatJson("messages" to JSONArray().put(segments).put(JSONArray().put(text("第三段"))))
        assertEquals("第一段，包含“引号”。第二段。\n\n第三段", ChatReplyCodec.historicalText(multiple.toString()))
        assertThrows(Exception::class.java) {
            ChatReplyCodec.decode("{\"message\":[{\"type\":\"text\",\"data\":{\"text\":12}}]}")
        }
    }

    @Test
    fun stringEventAndFencedJsonAreAccepted() {
        val source = "```JSON\n" + event("你好").toString() + "\n```"
        assertEquals(
            "你好",
            ChatReplyCodec.decode(source)!!.getJSONArray(0)
                .getJSONObject(0)
                .getJSONObject("data")
                .getString("text"),
        )
        assertEquals("你好", ChatReplyCodec.historicalText(source))
    }

    @Test
    fun chainsPreserveMediaAndSendBoundaries() {
        val image =
            chatJson(
                "type" to "image",
                "data" to chatJson("file" to "visible-file", "subType" to 1),
            )
        val chains = JSONArray().put(JSONArray().put(text("一"))).put(JSONArray().put(image))
        assertEquals(
            chains.toString(),
            ChatReplyCodec.decode(chatJson("messages" to chains).toString()).toString(),
        )
        assertEquals(1, ChatReplyCodec.decode(JSONArray().put(text("二")).toString())!!.length())
    }

    @Test
    fun ordinaryJsonCodeAndProseRemainVerbatim() {
        for (source in
            listOf(
                "你好",
                "{\"answer\":42}",
                "[1,2,3]",
                "```json\n{\"name\":\"data\"}\n```",
                "{\"message\":\"业务数据\"}",
            )) {
            assertNull(source, ChatReplyCodec.decode(source))
            assertEquals(source, ChatReplyCodec.historicalText(source))
        }
    }

    @Test
    fun historicalRepairNeverReplaysMediaOrUnrelatedJson() {
        val source =
            event(
                    JSONArray()
                        .put(
                            chatJson(
                                "type" to "image",
                                "data" to chatJson("file" to "https://invalid.test/x.png"),
                            ),
                        ),
                )
                .toString()
        assertEquals(source, ChatReplyCodec.historicalText(source))
        val invalid = "{\"messages\":[[]]}"
        assertEquals(invalid, ChatReplyCodec.historicalText(invalid))
    }

    @Test
    fun invalidStructuredChainsFailBeforeAnyAction() {
        for (source in
            listOf(
                "{\"messages\":[]}",
                "{\"messages\":[[]]}",
                "{\"messages\":[[{\"type\":\"unknown\",\"data\":{}}]]}",
                "{\"messages\":[[{\"type\":\"text\",\"data\":{\"text\":12}}]]}",
            )) {
            assertThrows(Exception::class.java) { ChatReplyCodec.decode(source) }
        }
        val tooMany = JSONArray()
        repeat(17) { tooMany.put(JSONArray().put(text("一"))) }
        assertThrows(Exception::class.java) {
            ChatReplyCodec.decode(JSONObject().put("messages", tooMany).toString())
        }
    }
}

package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class ChatOneBotCodecTest {
    @Test
    fun textAndParameterEscapesAreDecodedOnceInTheirOwnContexts() {
        val parsed =
            ChatOneBotCodec.parse(
                "&#91;literal&#93; &amp; &amp;#91; &#44;" +
                    "[CQ:json,data=a&#44;b&#91;c&#93;&amp;#44;]",
            )
        assertEquals(2, parsed.length())
        assertEquals(
            "[literal] & &#91; &#44;",
            parsed.getJSONObject(0).getJSONObject("data").getString("text"),
        )
        assertEquals(
            "a,b[c]&#44;",
            parsed.getJSONObject(1).getJSONObject("data").getString("data"),
        )
        val literal = ChatOneBotCodec.parse("&#91;CQ:at,qq=all&#93;")
        assertEquals("text", literal.getJSONObject(0).getString("type"))
        assertEquals(
            "[CQ:at,qq=all]",
            literal.getJSONObject(0).getJSONObject("data").getString("text"),
        )
    }

    @Test
    fun autoEscapeKeepsTheEntireOriginalStringLiteral() {
        val raw = "&amp; &#91; [CQ:at,qq=all] [CQ:face,id=14]"
        val parsed = ChatOneBotCodec.parse(raw, autoEscape = true)
        assertEquals(1, parsed.length())
        assertEquals("text", parsed.getJSONObject(0).getString("type"))
        assertEquals(raw, parsed.getJSONObject(0).getJSONObject("data").getString("text"))
    }

    @Test
    fun faceAndAtAllRemainSeparateOrderedSegments() {
        val parsed = ChatOneBotCodec.parse("hello[CQ:face,id=14][CQ:at,qq=all]bye")
        assertEquals(
            listOf("text", "face", "at", "text"),
            (0 until parsed.length()).map { parsed.getJSONObject(it).getString("type") },
        )
        assertEquals("14", parsed.getJSONObject(1).getJSONObject("data").getString("id"))
        assertEquals("all", parsed.getJSONObject(2).getJSONObject("data").getString("qq"))
        assertEquals("bye", parsed.getJSONObject(3).getJSONObject("data").getString("text"))
    }

    @Test
    fun lengthAndSegmentLimitsApplyBeforeMessagesReachTheDatabase() {
        for (autoEscape in listOf(false, true)) {
            assertEquals(
                65536,
                ChatOneBotCodec.parse("x".repeat(65536), autoEscape)
                    .getJSONObject(0)
                    .getJSONObject("data")
                    .getString("text")
                    .length,
            )
            assertThrows(IllegalArgumentException::class.java) {
                ChatOneBotCodec.parse("x".repeat(65537), autoEscape)
            }
        }
        assertEquals(64, ChatOneBotCodec.parse("[CQ:face,id=1]".repeat(64)).length())
        assertThrows(IllegalArgumentException::class.java) {
            ChatOneBotCodec.parse("[CQ:face,id=1]".repeat(65))
        }
        assertEquals(
            "",
            ChatOneBotCodec.parse("").getJSONObject(0).getJSONObject("data").getString("text"),
        )
    }

    @Test
    fun malformedOrAmbiguousCqParametersAreRejected() {
        for (raw in
            listOf(
                "[CQ:at,qq=1",
                "[CQ:at,qq=1,qq=2]",
                "[CQ:at,qq]",
                "[CQ:at,=1]",
                "[CQ:bad-type,value=1]",
            )) {
            assertThrows(raw, IllegalArgumentException::class.java) {
                ChatOneBotCodec.parse(raw)
            }
        }
    }

    @Test
    fun wireBudgetRejectsOverflowWithoutConsumingTheRemainingAllowance() {
        val budget = ChatOneBotWireBudget()
        budget.consume(8L * 1024 * 1024 - 1)
        assertThrows(IllegalArgumentException::class.java) { budget.consume(2) }
        assertThrows(IllegalArgumentException::class.java) { budget.consume(-1) }
        assertThrows(IllegalArgumentException::class.java) { budget.consume(Long.MAX_VALUE) }
        budget.consume(1)
        budget.consume(0)
        assertThrows(IllegalArgumentException::class.java) { budget.consume(1) }
    }
}

package dev.deepseek.mobile

import androidx.compose.ui.text.AnnotatedString
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ConversationSelectionTest {
    private fun text(id: String, role: String, body: String) =
        ConversationSelection.annotate(AnnotatedString(body), SelectionMessage(id, role))

    @Test
    fun partialSelectionCrossesUserAndAgentWithoutAddingUnselectedText() {
        val source =
            AnnotatedString.Builder()
                .apply {
                    append(text("1", "user", "问题一二"))
                    append("\n")
                    append(text("2", "assistant", "答案三四"))
                }
                .toAnnotatedString()
        val result =
            JSONArray(
                ConversationSelection.copy(
                    source.subSequence(2, source.length - 2),
                    SelectionCopyFormat.JSON,
                ),
            )
        assertEquals(2, result.length())
        assertEquals("user", result.getJSONObject(0).getString("role"))
        assertEquals("一二", result.getJSONObject(0).getString("content"))
        assertEquals("assistant", result.getJSONObject(1).getString("role"))
        assertEquals("答案", result.getJSONObject(1).getString("content"))
    }

    @Test
    fun paragraphsShareIdentityButSeparateMessagesDoNotMerge() {
        val source =
            AnnotatedString.Builder()
                .apply {
                    append(text("a", "assistant", "one"))
                    append("\n")
                    append(text("a", "assistant", "two"))
                    append("\n")
                    append(text("b", "assistant", "three"))
                    append("\n")
                    append(text("c", "user", "four"))
                }
                .toAnnotatedString()
        val result = JSONArray(ConversationSelection.copy(source, SelectionCopyFormat.JSON))
        assertEquals(3, result.length())
        assertEquals("one\n\ntwo", result.getJSONObject(0).getString("content"))
        assertEquals("three", result.getJSONObject(1).getString("content"))
    }

    @Test
    fun jsonRoundTripsQuotesNewlinesAndEmoji() {
        val body = "\"hello\"\n\\path\t😀"
        val json = ConversationSelection.copy(text("1", "user", body), SelectionCopyFormat.JSON)
        assertEquals(body, JSONArray(json).getJSONObject(0).getString("content"))
    }

    @Test
    fun renderedMarkdownAndPlainTextRemainDistinct() {
        val strong =
            AnnotatedString.Builder("bold")
                .apply {
                    addStringAnnotation(MarkdownSelection.inline, "**", 0, 4)
                }
                .toAnnotatedString()
        val annotated =
            ConversationSelection.annotate(
                MarkdownSelection.block(strong, "prefix:## "),
                SelectionMessage("a", "assistant"),
            )
        assertEquals("bold", ConversationSelection.copy(annotated, SelectionCopyFormat.TEXT))
        assertEquals(
            "## **bold**",
            ConversationSelection.copy(annotated, SelectionCopyFormat.MARKDOWN),
        )
    }

    @Test
    fun continuousSourceKeepsMathAndExcludesRoleHeadingsFromCopy() {
        val entries =
            listOf(ChatEntry("user", "why?"), ChatEntry("assistant", "**answer**: \\(x+1\\)"))
        val page = conversationCopyPage(entries, CopyCursor())
        assertEquals(
            entries.joinToString("\n\n") { it.text },
            ConversationSelection.copy(page.text, SelectionCopyFormat.MARKDOWN),
        )
        assertNull(page.next)
        val json = JSONArray(ConversationSelection.copy(page.text, SelectionCopyFormat.JSON))
        assertEquals("user", json.getJSONObject(0).getString("role"))
        assertEquals(entries[1].text, json.getJSONObject(1).getString("content"))
    }

    @Test
    fun boundedPagesNeverLoseTextOrSplitSurrogatePairs() {
        val raw = "a😀b".repeat(10)
        val entries = listOf(ChatEntry("user", raw))
        var cursor: CopyCursor? = CopyCursor()
        val output = StringBuilder()
        var pages = 0
        while (cursor != null) {
            val page = conversationCopyPage(entries, cursor, budget = 3)
            val body =
                JSONArray(ConversationSelection.copy(page.text, SelectionCopyFormat.JSON))
                    .getJSONObject(0)
                    .getString("content")
            assertFalse(body.last().isHighSurrogate())
            assertFalse(body.first().isLowSurrogate())
            output.append(body)
            assertNotEquals(cursor, page.next)
            cursor = page.next
            assertTrue(++pages < 80)
        }
        assertEquals(raw, output.toString())
    }
}

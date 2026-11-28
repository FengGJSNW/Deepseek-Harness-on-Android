package dev.deepseek.mobile

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.*
import org.junit.Test

class WorkReplyTextTest {
    @Test
    fun replyFragmentsShareSelectionWithoutSwallowingAttachmentsOrOtherTurns() {
        val entries =
            listOf(
                ChatEntry("assistant", "one"),
                ChatEntry("stream_assistant", "two"),
                ChatEntry("assistant", "caption", images = listOf("image")),
                ChatEntry("assistant", "three"),
                ChatEntry("user", "next prompt"),
                ChatEntry("assistant", "four"),
            )
        val groups = workReplyGroups(entries)
        assertEquals(listOf(2, 1, 1, 1, 1), groups.map { it.size })
        assertEquals(entries, groups.flatten())
        assertEquals(
            2,
            workReplyGroups(
                    listOf(
                        ChatEntry("assistant", "first turn", taskId = "a"),
                        ChatEntry("assistant", "second turn", taskId = "b"),
                    ),
                )
                .size,
        )
    }

    @Test
    fun formulaReplyUsesOneDocumentButIndependentMarkdownParsing() {
        val parts = listOf("```text\nunfinished fence", "**next** and \\(x + 1\\)")
        assertTrue(workReplyUsesMath(parts))
        val html = workReplyMathHtml(parts)
        assertTrue(html.indexOf("</pre>") < html.indexOf("<strong>next</strong>"))
        assertEquals(2, Regex("<section>").findAll(html).count())
        assertTrue(html.contains("class=\"tex-source\""))
    }

    @Test
    fun oversizedAndDetailsRepliesKeepTheirExistingRendererBoundary() {
        val huge = "x".repeat(65_536)
        val formula = "\\(x\\)"
        val entries = listOf(ChatEntry("assistant", huge), ChatEntry("assistant", formula))
        assertEquals(2, workReplyGroups(entries).size)
        assertFalse(workReplyUsesMath(listOf(huge, formula)))
        assertFalse(workReplyUsesMath(listOf("<details>notes</details>", formula)))
        assertTrue(workReplyUsesMath(listOf(formula)))
    }

    @Test
    fun twoSelectedTablesDoNotMergeOrOverwriteCellsAcrossFragments() {
        fun cell(value: String, path: String, row: Int, column: Int) =
            MarkdownSelection.block(AnnotatedString(value), "cell:$path:$row:$column")
        val text =
            cell("A", "reply-0/document-0/0", 0, 0) +
                cell("B", "reply-0/document-0/0", 0, 1) +
                cell("C", "reply-0/document-1/0", 0, 0) +
                cell("D", "reply-0/document-1/0", 0, 1)
        assertEquals("A\tB\nC\tD", MarkdownSelection.copy(text, false))
        assertEquals(
            "| A | B |\n| --- | --- |\n\n| C | D |\n| --- | --- |",
            MarkdownSelection.copy(text, true),
        )
    }
}

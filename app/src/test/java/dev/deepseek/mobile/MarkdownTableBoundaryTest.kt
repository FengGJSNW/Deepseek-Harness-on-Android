package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class MarkdownTableBoundaryTest {
    @Test
    fun tableAfterSectionTextGetsItsOwnBlock() {
        val input = "**隐私数据、通话类**\n| 权限 | 说明 |\n|---|---|\n| `READ_CONTACTS` | 读取通讯录 |"
        assertTrue(markdownTableBoundaries(input).contains("**\n\n| 权限"))
        val parser =
            org.commonmark.parser.Parser.builder()
                .extensions(listOf(org.commonmark.ext.gfm.tables.TablesExtension.create()))
                .build()
        val document = parser.parse(markdownTableBoundaries(input))
        assertTrue(document.firstChild.next is org.commonmark.ext.gfm.tables.TableBlock)
    }

    @Test
    fun codeAndOrdinaryPipesAreUnchanged() {
        for (input in
            listOf(
                "```md\ntext\n| a | b |\n|---|---|\n```",
                "```md\n```still-code\ntext\n| a | b |\n|---|---|\n```",
                "~~~md\n~~~still-code\ntext\n| a | b |\n|---|---|\n~~~",
                "text\na | b\nnot a table",
                "    a | b\n    ---|---",
            )) assertEquals(input, markdownTableBoundaries(input))
    }
}

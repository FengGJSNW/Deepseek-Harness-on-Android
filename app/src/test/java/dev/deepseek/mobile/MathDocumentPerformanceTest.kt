package dev.deepseek.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MathDocumentPerformanceTest {
    @Test
    fun denseFormulaDocumentPreservesOrderEscapingAndSurroundingText() {
        val source =
            (0 until 1200).joinToString("\n\n") { index ->
                "第 $index 项：\\(x_{$index} < y & z \"q\"\\)。"
            }
        val expected =
            (0 until 1200).joinToString("") { index ->
                "<p>第 $index 项：<span class=\"tex-source\">" +
                    "\\(x_{$index} &lt; y &amp; z &quot;q&quot;\\)</span>。</p>\n"
            }
        assertTrue(source.length in 40000..65536)
        assertEquals(expected, MathDocument.html(source))
    }

    @Test
    fun formulaTokensDoNotInterpretReplacementCharactersOrLiteralCode() {
        val literal = "DSHAMATH" + "0".repeat(32) + "9END"
        val source = "$literal\n\n\\(\\text{a\$1} & <b>\\)\n\n~~~\n\\(literal & <b>\\)\n~~~"
        val expected =
            "<p>$literal</p>\n" +
                "<p><span class=\"tex-source\">\\(\\text{a\$1} &amp; &lt;b&gt;\\)</span></p>\n" +
                "<pre><code>\\(literal &amp; &lt;b&gt;\\)\n</code></pre>\n"
        assertEquals(expected, MathDocument.html(source))
    }
}

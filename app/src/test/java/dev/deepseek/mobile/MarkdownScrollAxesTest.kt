package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class MarkdownScrollAxesTest {
    @Test
    fun firstDominantMovementChoosesAxisWithoutTreatingATapAsScroll() {
        assertEquals(MarkdownDragAxis.Pending, markdownDragAxis(4f, 3f, 8f))
        assertEquals(MarkdownDragAxis.Horizontal, markdownDragAxis(-32f, 9f, 8f))
        assertEquals(MarkdownDragAxis.Horizontal, markdownDragAxis(32f, -9f, 8f))
        assertEquals(MarkdownDragAxis.Vertical, markdownDragAxis(9f, -32f, 8f))
    }
}

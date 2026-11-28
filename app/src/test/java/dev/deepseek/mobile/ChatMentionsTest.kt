package dev.deepseek.mobile

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class ChatMentionsTest {
    @Test
    fun queryUsesCursorAndPreservesSurroundingDraft() {
        val value = TextFieldValue("请问@流 后面的文字", TextRange(4))
        assertEquals(MentionQuery(2, 4, "流"), mentionQuery(value))
        assertEquals(MentionQuery(0, 1, ""), mentionQuery(TextFieldValue("@", TextRange(1))))
    }

    @Test
    fun emailSelectionAndUncommittedImeTextDoNotOpenMenu() {
        assertNull(mentionQuery(TextFieldValue("user@example", TextRange(12))))
        assertNull(mentionQuery(TextFieldValue("@流萤", TextRange(1, 3))))
        assertNull(mentionQuery(TextFieldValue("@流萤", TextRange(3), TextRange(1, 3))))
        assertNull(mentionQuery(TextFieldValue("@流 萤", TextRange(4))))
        assertNull(mentionQuery(TextFieldValue("@", TextRange.Zero)))
    }
}

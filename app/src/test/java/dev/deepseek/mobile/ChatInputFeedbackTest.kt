package dev.deepseek.mobile

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatInputFeedbackTest {
    @Test
    fun removingAMentionClearsDuplicatesButKeepsOtherDraftSegments() {
        val a = chatJson("type" to "at", "id" to "a")
        val b = chatJson("type" to "at", "id" to "b")
        val image = chatJson("type" to "image", "id" to "photo")
        val parts = listOf(a, b, a, image)
        assertEquals(listOf(b, image), parts.withoutMention("a"))
        assertEquals(parts, parts.withMention("a"))
        assertEquals(
            listOf(b, image, a).map { it.toString() },
            parts.withoutMention("a").withMention("a").map { it.toString() },
        )
    }

    @Test
    fun emojiInsertionReplacesSelectionAndDeletionKeepsUnicodeGraphemesWhole() {
        val inserted = insertChatEmoji(TextFieldValue("前替换后", TextRange(1, 3)), "🐳")
        assertEquals("前🐳后", inserted.text)
        assertEquals(TextRange(3), inserted.selection)
        for (glyph in listOf("🐳", "👍🏽", "🇨🇳", "👨‍👩‍👧‍👦", "e\u0301")) {
            val value = TextFieldValue("前" + glyph + "后", TextRange(1 + glyph.length))
            assertEquals("前后", deleteChatGrapheme(value).text)
        }
        assertEquals("后", deleteChatGrapheme(TextFieldValue("🐳后", TextRange(0, 2))).text)
        assertEquals("", deleteChatGrapheme(TextFieldValue("")).text)
    }

    @Test
    fun notificationUsesSpeakerMosaicAndASeparateConversationGroup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val avatar = chatNotificationAvatar(context, "小群", null, listOf("甲" to null, "乙" to null))
        val text = chatNotificationText("流萤", "摸摸收到")
        assertEquals("流萤: 摸摸收到", text)
        val old = ChatNotifications.reading
        ChatNotifications.reading = ""
        try {
            ChatNotifications.show(context, "local", "group-feedback-test", "小群", text, avatar)
            val notification =
                context
                    .getSystemService(NotificationManager::class.java)
                    .activeNotifications
                    .first { it.tag == "local/group-feedback-test" }
                    .notification
            assertEquals("dsha.conversation.local.group-feedback-test", notification.group)
            assertEquals(text, notification.extras.getString(Notification.EXTRA_TEXT))
            assertNotNull(notification.getLargeIcon())
            assertEquals(0, notification.flags and Notification.FLAG_GROUP_SUMMARY)
        } finally {
            context
                .getSystemService(NotificationManager::class.java)
                .cancel("local/group-feedback-test", 1)
            ChatNotifications.reading = old
        }
    }
}

package dev.deepseek.mobile

import android.app.Application
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WhaleBubbleDismissTest {
    @After
    fun resetBubble() {
        WhaleCompanion.react("idle", "")
    }

    @Test
    fun popClearsTheWholeBubbleWithoutChangingMoodOrPettingAgain() {
        val pet = WhaleCompanion
        pet.react("happy", "云朵", picture = 1)
        pet.customSticker = "fixture"
        pet.showBalance = true
        val touches = pet.touches
        assertTrue(pet.dismissBubble(pet.revision))
        assertEquals("", pet.text)
        assertEquals("", pet.styledText.text)
        assertEquals(0, pet.sticker)
        assertEquals("", pet.customSticker)
        assertFalse(pet.showBalance)
        assertEquals("happy", pet.mood)
        assertEquals(touches, pet.touches)
        assertFalse(pet.dismissBubble(pet.revision))
    }

    @Test
    fun staleClickCannotDismissANewerReactionEvenWithIdenticalWords() {
        val pet = WhaleCompanion
        pet.react("happy", "摸摸收到")
        val previous = pet.revision
        pet.react("wave", "摸摸收到")
        assertFalse(pet.dismissBubble(previous))
        assertEquals("摸摸收到", pet.text)
        assertTrue(pet.dismissBubble(pet.revision))
    }
}

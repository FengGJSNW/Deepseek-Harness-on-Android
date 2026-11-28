package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class WhaleBubbleBurstTest {
    @Test
    fun cloudCompressesBeforeOpeningAndEndsCompletelyTransparent() {
        val idle = whaleBubbleBurstFrame(0f)
        val pressed = whaleBubbleBurstFrame(.14f)
        val opening = whaleBubbleBurstFrame(.26f)
        val done = whaleBubbleBurstFrame(1f)
        assertEquals(1f, idle.bodyAlpha, 0f)
        assertEquals(0f, idle.debrisAlpha, 0f)
        assertTrue(pressed.scaleX < idle.scaleX && pressed.scaleY < idle.scaleY)
        assertTrue(opening.scaleX > idle.scaleX && opening.scaleY > idle.scaleY)
        assertEquals(0f, done.bodyAlpha, 0f)
        assertEquals(0f, done.debrisAlpha, 0f)
    }

    @Test
    fun debrisAlwaysTravelsOutwardAndAllAlphasStayBounded() {
        var previous = 0f
        for (step in 0..360) {
            val frame = whaleBubbleBurstFrame(step / 360f)
            assertTrue(frame.spread >= previous)
            assertTrue(frame.bodyAlpha in 0f..1f)
            assertTrue(frame.debrisAlpha in 0f..1f)
            previous = frame.spread
        }
        assertEquals(whaleBubbleBurstFrame(0f), whaleBubbleBurstFrame(-1f))
        assertEquals(whaleBubbleBurstFrame(1f), whaleBubbleBurstFrame(2f))
    }
}

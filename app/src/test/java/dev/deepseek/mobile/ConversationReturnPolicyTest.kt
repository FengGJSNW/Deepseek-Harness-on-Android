package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class ConversationReturnPolicyTest {
    @Test
    fun smallNudgeDoesNotShowEvenWhenTailLeavesComposition() {
        assertFalse(showConversationReturn(Float.POSITIVE_INFINITY, 640f, false, 40f))
        assertFalse(showConversationReturn(900f, 640f, false, 0f))
    }

    @Test
    fun substantialScrollRevealsAndHysteresisPreventsFlicker() {
        assertTrue(showConversationReturn(500f, 640f, false, 220f))
        assertTrue(showConversationReturn(200f, 640f, true, 220f))
        assertFalse(showConversationReturn(100f, 640f, true, 220f))
    }

    @Test
    fun LargeViewportNeedsLargerTravelAndDistance() {
        assertFalse(showConversationReturn(400f, 1000f, false, 400f))
        assertFalse(showConversationReturn(900f, 1000f, false, 200f))
        assertTrue(showConversationReturn(900f, 1000f, false, 350f))
    }

    @Test
    fun NegativeAndZeroDistancesAlwaysHide() {
        assertFalse(showConversationReturn(-20f, 600f, true, 800f))
        assertFalse(showConversationReturn(0f, 600f, false, 800f))
    }
}

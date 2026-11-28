package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class EffortFlowMotionTest {
    @Test
    fun startingAndChangingSpeedAccelerateWithoutTeleporting() {
        val motion = EffortFlowMotion()
        val fast = effortFlowVelocity(ApiSpeed.FAST)
        motion.advance(1f / 60f, fast)
        assertTrue(motion.velocity > 0f && motion.velocity < fast * .1f)
        assertTrue(motion.visibility in 0f..0.1f)
        repeat(90) { motion.advance(1f / 60f, fast) }
        assertEquals(fast, motion.velocity, .001f)
        val before = motion.travel
        motion.advance(1f / 60f, effortFlowVelocity(ApiSpeed.ULTRAFAST))
        assertTrue(motion.velocity > fast && motion.velocity < fast * 1.1f)
        assertTrue(motion.travel > before && motion.travel - before < fast / 30f)
    }

    @Test
    fun standardCoastsAndFadesBeforeStoppingItsClock() {
        val motion = EffortFlowMotion()
        repeat(90) { motion.advance(1f / 60f, effortFlowVelocity(ApiSpeed.ULTRAFAST)) }
        val before = motion.travel
        repeat(6) { motion.advance(1f / 60f, 0f) }
        assertTrue(motion.moving && motion.travel > before)
        assertTrue(motion.velocity > effortFlowVelocity(ApiSpeed.FAST))
        var partiallyVisible = false
        repeat(90) {
            motion.advance(1f / 60f, 0f)
            partiallyVisible = partiallyVisible || motion.visibility in 0.01f..0.99f
        }
        assertTrue(partiallyVisible)
        assertFalse(motion.moving)
        assertEquals(0f, motion.visibility, 0f)
    }

    @Test
    fun rapidReversalRetainsMomentumAndBackgroundHaltsWithoutChangingTravel() {
        val motion = EffortFlowMotion()
        repeat(8) { motion.advance(1f / 60f, effortFlowVelocity(ApiSpeed.ULTRAFAST)) }
        val before = motion.velocity
        motion.advance(0f, 0f)
        assertEquals(before, motion.velocity, 0f)
        repeat(3) { motion.advance(1f / 60f, 0f) }
        val distance = motion.travel
        motion.halt()
        assertFalse(motion.moving)
        assertEquals(distance, motion.travel, 0f)
        motion.advance(1f / 60f, effortFlowVelocity(ApiSpeed.FAST))
        assertTrue(motion.velocity < effortFlowVelocity(ApiSpeed.FAST) * .1f)
    }
}

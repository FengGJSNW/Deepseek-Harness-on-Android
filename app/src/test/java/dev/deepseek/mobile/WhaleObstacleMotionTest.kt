package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class WhaleObstacleMotionTest {
    @Test
    fun appearingButtonGetsSquashArcAndLandingInsteadOfLift() {
        val motion = WhaleStepMotion()
        val obstacle = listOf(WhaleStepSurface(0f, 140f, 50f))
        var squashedBeforeTakeoff = false
        var peak = 0f
        var flew = false
        for (frame in 0..240) {
            motion.advance(frame / 240.0, 70f, 0f, obstacle)
            if (!flew && !motion.airborne && motion.height == 0f && motion.compression > .2f)
                squashedBeforeTakeoff = true
            flew = flew || motion.airborne
            peak = maxOf(peak, motion.height)
        }
        assertTrue(squashedBeforeTakeoff)
        assertTrue(flew)
        assertEquals(68f, peak, .15f)
        assertEquals(50f, motion.height, .01f)
        assertFalse(motion.airborne)
        assertFalse(motion.needsFrames)
    }

    @Test
    fun overlappingPlatformsLandOnHighestAndRemovalFallsToGround() {
        val motion = WhaleStepMotion()
        val obstacles = listOf(WhaleStepSurface(0f, 140f, 30f), WhaleStepSurface(0f, 140f, 70f))
        var peak = 0f
        for (frame in 0..240) {
            motion.advance(frame / 240.0, 70f, 0f, obstacles)
            peak = maxOf(peak, motion.height)
        }
        assertEquals(88f, peak, .15f)
        assertEquals(70f, motion.height, .01f)
        motion.advance(1.01, 70f, 0f, emptyList())
        assertTrue(motion.airborne)
        assertEquals(70f, motion.height, .01f)
        for (frame in 244..480) motion.advance(frame / 240.0, 70f, 0f, emptyList())
        assertEquals(0f, motion.height, .01f)
        assertFalse(motion.airborne)
        assertFalse(motion.needsFrames)
    }

    @Test
    fun approachFromEitherSideJumpsBeforeTheEdge() {
        for (direction in listOf(-1f, 1f)) {
            val motion = WhaleStepMotion()
            var jumpedBeforeEdge = false
            var landed = false
            for (frame in 0..480) {
                val time = frame / 240.0
                val foot =
                    if (direction > 0) -30f + 32f * time.toFloat() else 170f - 32f * time.toFloat()
                val before = motion.airborne
                motion.advance(time, foot, 32f * direction, 0f, 140f, 50f)
                if (!before && motion.airborne) jumpedBeforeEdge = foot !in 0f..140f
                if (before && !motion.airborne) {
                    landed = true
                    break
                }
            }
            assertTrue(jumpedBeforeEdge)
            assertTrue(landed)
        }
    }

    @Test
    fun dragResetClearsOldFlightAndCompression() {
        val motion = WhaleStepMotion()
        for (frame in 0..60) motion.advance(frame / 240.0, 70f, 0f, 0f, 140f, 50f)
        assertTrue(motion.airborne)
        motion.reset()
        assertFalse(motion.airborne)
        assertEquals(0f, motion.height, 0f)
        assertEquals(0f, motion.compression, 0f)
    }
}

package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class EffortSpeedFlowTest {
    @Test
    fun fastAndUltraHaveDistinctBackwardVelocityWithoutStandardMotion() {
        assertEquals(0f, effortFlowVelocity(ApiSpeed.STANDARD), 0f)
        assertEquals(
            1.6f,
            effortFlowVelocity(ApiSpeed.ULTRAFAST) / effortFlowVelocity(ApiSpeed.FAST),
            .001f,
        )
        assertEquals(1f / 1.9f, effortFlowVelocity(ApiSpeed.FAST), .00001f)
        for (index in 0..13) {
            val start = effortSpeedBubble(index, 0f)
            val moved = effortSpeedBubble(index, .01f)
            val variation = 1f + (effortParticleRandom(index, 21).toFloat() - .5f) * .4f
            if (moved.x < start.x) assertEquals(.01f * variation, start.x - moved.x, .0001f)
            else assertTrue(start.alpha < .15f)
            assertEquals(start.y, moved.y, 0f)
        }
    }

    @Test
    fun wrapIsInvisibleAndBubblesStayInsideTheTrackHeight() {
        for (index in 0..13) {
            for (step in 0..500) {
                val dot = effortSpeedBubble(index, step / 100f)
                assertTrue(dot.alpha in 0f..1f)
                assertTrue(dot.y in 0f..1f)
                assertTrue(dot.radius in .75f..1.425f)
                if (dot.x == 0f || dot.x == 1f) assertEquals(0f, dot.alpha, 0f)
            }
        }
    }
}

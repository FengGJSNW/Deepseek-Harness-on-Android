package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class WhaleStepMotionTest {
    private data class Jump(val seconds: Double, val distance: Float, val peak: Float)

    private fun walk(speed: Float): Jump {
        val body = WhaleStepMotion()
        var start = -1.0
        var distance = 0f
        var peak = 0f
        for (frame in 0..4000) {
            val time = frame / 240.0
            val foot = 170f - speed * time.toFloat()
            body.advance(time, foot, -speed, 0f, 140f, 50f)
            if (start < 0 && body.airborne) {
                start = time
                distance = foot - 140f
            }
            peak = maxOf(peak, body.height)
            if (start >= 0 && !body.airborne) {
                assertEquals(50f, body.height, .1f)
                assertTrue(foot <= 140f)
                return Jump(time - start, distance, peak)
            }
        }
        error("No landing at speed $speed")
    }

    @Test
    fun speedChangesTakeoffDistanceButNotFlightTimeOrApex() {
        val slow = walk(8f)
        val fast = walk(64f)
        assertEquals(slow.seconds, fast.seconds, .005)
        assertEquals(68f, fast.peak, .1f)
        assertEquals(slow.peak, fast.peak, .1f)
        assertEquals(slow.distance * 8, fast.distance, .4f)
    }
}

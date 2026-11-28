package dev.deepseek.mobile.runtime

import org.junit.Assert.*
import org.junit.Test

class SnapshotCapacityTest {
    @Test fun enforcesLimitAndReserve() {
        val gib = 1024L * 1024 * 1024
        val reserve = 16L * 1024 * 1024
        validateSnapshotCapacity(gib, gib + reserve)
        for ((size, free) in listOf(0L to Long.MAX_VALUE, (gib + 1) to Long.MAX_VALUE, gib to (gib + reserve - 1))) {
            assertTrue(runCatching { validateSnapshotCapacity(size, free) }.isFailure)
        }
    }
}

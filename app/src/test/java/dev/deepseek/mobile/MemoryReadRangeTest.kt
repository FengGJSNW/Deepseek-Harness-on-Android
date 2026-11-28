package dev.deepseek.mobile

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MemoryReadRangeTest {
    private fun snapshot(text: String) = MemorySnapshot("global", "", text, MemoryStore.hash(text))

    @Test
    fun boundedPagesReconstructOriginalAndKeepFullFileHash() {
        val original = (1..130).joinToString("\r\n") { "$it: " + "记忆🙂".repeat(35) }
        val memory = snapshot(original)
        val first = memory.readRange()
        assertTrue(first.getString("text").length <= 4000)
        assertTrue(first.getInt("endLine") <= 40)
        assertTrue(first.getBoolean("truncated"))
        val collected = StringBuilder()
        var offset = 0
        do {
            val page = memory.readRange(offset = offset, maxChars = 113)
            val text = page.getString("text")
            assertFalse(text.firstOrNull()?.isLowSurrogate() == true)
            assertFalse(text.lastOrNull()?.isHighSurrogate() == true)
            assertEquals(memory.sha256, page.getString("sha256"))
            collected.append(text)
            if (page.isNull("nextOffset")) break
            val next = page.getInt("nextOffset")
            assertTrue(next > offset)
            offset = next
        } while (true)
        assertEquals(original, collected.toString())
    }

    @Test
    fun lineRangeAndExplicitFullReadRetainLegacyFields() {
        val original = (1..90).joinToString("\n") { "Line $it" }
        val memory = snapshot(original)
        val range = memory.readRange(startLine = 65, endLine = 67)
        assertEquals("Line 65\nLine 66\nLine 67\n", range.getString("text"))
        assertEquals(65, range.getInt("startLine"))
        assertEquals(67, range.getInt("endLine"))
        assertEquals(memory.sha256, range.getString("sha256"))
        val full = memory.readRange(full = true, maxChars = 2)
        for (key in listOf("scope", "name", "text", "sha256", "path")) assertEquals(
            memory.json().get(key),
            full.get(key),
        )
        assertFalse(full.getBoolean("truncated"))
        assertTrue(full.getBoolean("fullRead"))
        assertEquals("", memory.readRange(startLine = 1000).getString("text"))
        assertTrue(runCatching { memory.readRange(startLine = 0) }.isFailure)
        assertTrue(runCatching { memory.readRange(startLine = 3, endLine = 2) }.isFailure)
        assertTrue(runCatching { memory.readRange(offset = -1) }.isFailure)
        assertTrue(runCatching { memory.readRange(maxChars = 0) }.isFailure)
    }

    @Test
    fun oversizedLimitsStillBoundDailyReads() {
        val memory = snapshot("a".repeat(12000))
        assertEquals(8000, memory.readRange(maxChars = Int.MAX_VALUE).getString("text").length)
        assertEquals(12000, memory.readRange(full = true).getString("text").length)
        assertEquals("", snapshot("").readRange().getString("text"))
    }
}

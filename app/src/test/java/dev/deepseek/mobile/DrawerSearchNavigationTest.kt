package dev.deepseek.mobile

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DrawerSearchNavigationTest {
    private fun result(kind: DrawerSearchKind = DrawerSearchKind.CHATS) =
        DrawerSearchItem("result", kind, "目标会话", "", "target")

    @Test
    fun conversationNavigationRemovesSearchBeforeOpeningTheDestination() = runBlocking {
        val frames = BroadcastFrameClock()
        val search = DrawerSearchController()
        var opened = 0
        search.show(Rect(100f, 40f, 148f, 88f)) {
            assertFalse(search.visible)
            assertFalse(search.motion.retained)
            assertEquals(0f, search.motion.backdrop.value, 0f)
            assertEquals(SearchMotionFrame(), search.motion.frame)
            opened++
            // Existing Chat/Work navigation callbacks still call close().
            search.close()
        }
        val opening =
            launch(frames, start = CoroutineStart.UNDISPATCHED) {
                search.motion.move(true)
            }
        frames.sendFrame(0L)
        yield()
        frames.sendFrame(2_000_000_000L)
        yield()
        opening.join()
        assertTrue(search.motion.retained)
        search.selectResult(result())
        search.selectResult(result())
        assertEquals(1, opened)
        assertEquals(1f, search.motion.button.value, 0f)
        search.motion.move(false)
        assertFalse(search.motion.retained)
    }

    @Test
    fun selectingDuringExpansionCannotBeUndoneByAnAlreadyScheduledFrame() = runBlocking {
        val frames = BroadcastFrameClock()
        val search = DrawerSearchController()
        search.show(Rect(100f, 40f, 148f, 88f)) { search.close() }
        val opening =
            launch(frames, start = CoroutineStart.UNDISPATCHED) {
                search.motion.move(true)
            }
        frames.sendFrame(0L)
        yield()
        frames.sendFrame(160_000_000L)
        yield()
        assertTrue(search.motion.retained)
        assertTrue(search.motion.frame.content > 0f)
        search.selectResult(result())
        assertFalse(search.motion.retained)
        // Simulate the clock callback already queued before Compose cancels LaunchedEffect.
        frames.sendFrame(176_000_000L)
        yield()
        assertTrue(opening.isCompleted)
        assertFalse(search.motion.retained)
        assertEquals(SearchMotionFrame(), search.motion.frame)
        assertEquals(0f, search.motion.backdrop.value, 0f)
    }

    @Test
    fun stayingInTheDrawerKeepsTheNormalReturnAnimation() = runBlocking {
        val frames = BroadcastFrameClock()
        val search = DrawerSearchController()
        search.show(Rect(100f, 40f, 148f, 88f)) { search.close() }
        val opening =
            launch(frames, start = CoroutineStart.UNDISPATCHED) {
                search.motion.move(true)
            }
        frames.sendFrame(0L)
        yield()
        frames.sendFrame(2_000_000_000L)
        yield()
        opening.join()
        search.selectResult(result(DrawerSearchKind.PROJECTS))
        assertFalse(search.visible)
        assertTrue(search.motion.retained)
        val closing =
            launch(frames, start = CoroutineStart.UNDISPATCHED) {
                search.motion.move(false)
            }
        frames.sendFrame(2_000_000_000L)
        yield()
        frames.sendFrame(2_200_000_000L)
        yield()
        assertTrue(search.motion.retained)
        frames.sendFrame(4_000_000_000L)
        yield()
        closing.join()
        assertFalse(search.motion.retained)
        assertEquals(1f, search.motion.button.value, 0f)
    }
}

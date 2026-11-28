package dev.deepseek.mobile

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class MenuAnchorGroupTest {
    @Test
    fun onlyRegisteredPeersCanActivateAndRemovedControlsStopReceivingTouches() {
        val group = MenuAnchorGroup()
        val first = Any()
        val second = Any()
        var firstOpens = 0
        var secondOpens = 0
        group.register(first, { Rect(0f, 0f, 40f, 40f) }) {
            firstOpens++
            true
        }
        group.register(second, { Rect(50f, 0f, 90f, 40f) }) {
            secondOpens++
            true
        }
        assertFalse(group.activateAt(Offset(20f, 20f), first))
        assertFalse(group.activateAt(Offset(100f, 100f), first))
        assertTrue(group.activateAt(Offset(70f, 20f), first))
        assertEquals(0, firstOpens)
        assertEquals(1, secondOpens)
        group.remove(second)
        assertFalse(group.activateAt(Offset(70f, 20f), first))
        assertEquals(1, secondOpens)
    }

    @Test
    fun composerGroupsAreIsolatedAndFollowTheirLiveBounds() {
        val own = MenuAnchorGroup()
        val other = MenuAnchorGroup()
        val control = Any()
        var bounds = Rect(0f, 0f, 40f, 40f)
        var opens = 0
        own.register(control, { bounds }) {
            opens++
            true
        }
        assertFalse(other.activateAt(Offset(20f, 20f), Any()))
        bounds = Rect(50f, 0f, 90f, 40f)
        assertFalse(own.activateAt(Offset(20f, 20f), Any()))
        assertTrue(own.activateAt(Offset(70f, 20f), Any()))
        assertEquals(1, opens)
    }
}

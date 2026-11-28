package dev.deepseek.mobile

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ToolShelfHintTest {
    private val context
        get() = ApplicationProvider.getApplicationContext<Application>()

    private val prefs
        get() = context.getSharedPreferences("composer-tools", 0)

    @Before
    fun reset() {
        prefs.edit().clear().commit()
        WorkToolbarHints.initialize(context)
        WhaleCompanion.settle()
    }

    @Test
    fun introductionWaitsForVisibleDockAndIsOnlyShownOnceAcrossRestarts() {
        WorkToolbarHints.requestIntroduction()
        assertTrue(WorkToolbarHints.pending)
        assertTrue(ToolShelfGuide(prefs).needsIntroduction)
        WorkToolbarHints.initialize(context)
        WorkToolbarHints.requestIntroduction()
        WorkToolbarHints.showIntroduction()
        assertEquals(WorkToolbarHints.message, WhaleCompanion.text)
        assertFalse(WorkToolbarHints.pending)
        WorkToolbarHints.initialize(context)
        WorkToolbarHints.requestIntroduction()
        assertFalse(WorkToolbarHints.pending)
        assertFalse(ToolShelfGuide(prefs).needsIntroduction)
    }

    @Test
    fun occasionalRemindersOnlyFollowIntroductionAndStopAfterLearning() {
        val guide = ToolShelfGuide(prefs)
        assertFalse(guide.shouldRemind(0))
        guide.markShown()
        assertTrue(guide.shouldRemind(0))
        for (roll in 1..4) assertFalse(guide.shouldRemind(roll))
        guide.completeDrag()
        val restored = ToolShelfGuide(prefs)
        assertFalse(restored.needsIntroduction)
        for (roll in 0..4) assertFalse(restored.shouldRemind(roll))
    }

    private fun shelf() =
        ToolShelf(
                listOf("attach"),
                ToolIds,
                onDragCompleted = WorkToolbarHints::completeDrag,
            ) { _, _ ->
            }
            .apply {
                capacity = 3
                home = Rect(0f, 100f, 44f, 144f)
                modelLeft = 200f
                target = Rect(0f, 40f, 176f, 90f)
            }

    @Test
    fun cancelledInvalidAndStationaryDropsDoNotDismissLearningHint() {
        WorkToolbarHints.requestIntroduction()
        WorkToolbarHints.showIntroduction()
        val shelf = shelf()
        val point = Offset(80f, 120f)
        shelf.start("attach", point, point, 8f)
        shelf.release()
        assertTrue(ToolShelfGuide(prefs).shouldRemind(0))
        shelf.start("attach", point, point, 8f)
        shelf.finger = Offset(400f, 400f)
        shelf.release()
        assertTrue(ToolShelfGuide(prefs).shouldRemind(0))
        shelf.start("attach", point, point, 8f)
        shelf.finger = Offset(120f, 120f)
        shelf.finishDrag()
        shelf.release()
        assertTrue(ToolShelfGuide(prefs).shouldRemind(0))
    }

    @Test
    fun validDragIntoShelfOrToolbarPermanentlyCompletesHint() {
        for (destination in listOf(Offset(70f, 60f), Offset(125f, 120f))) {
            reset()
            WorkToolbarHints.requestIntroduction()
            WorkToolbarHints.showIntroduction()
            val shelf = shelf()
            val point = Offset(80f, 120f)
            shelf.start("attach", point, point, 8f)
            shelf.finger = destination
            shelf.release()
            assertFalse(ToolShelfGuide(prefs).shouldRemind(0))
            assertEquals("", WhaleCompanion.text)
            WorkToolbarHints.initialize(context)
            WorkToolbarHints.requestIntroduction()
            assertFalse(WorkToolbarHints.pending)
        }
    }

    @Test
    fun completedDragBeforeIntroductionCancelsPendingBubble() {
        WorkToolbarHints.requestIntroduction()
        WorkToolbarHints.completeDrag()
        WorkToolbarHints.showIntroduction()
        assertFalse(WorkToolbarHints.pending)
        assertEquals("", WhaleCompanion.text)
        assertFalse(ToolShelfGuide(prefs).needsIntroduction)
    }
}

package dev.deepseek.mobile

import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class DrawerDragTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val state = AssistantState
    private val target = WorkProject(title = "拖入这里").apply { collapsed = true }
    private val first = Conversation(title = "独立会话甲").apply { updatedAt = 200 }
    private val second = Conversation(title = "独立会话乙").apply { updatedAt = 100 }
    private val history
        get() = ui.onNodeWithTag("drawer-history")

    private fun withDrawer(extraProjects: Int = 0, check: () -> Unit) {
        assumeTrue(Build.MODEL.contains("sdk_gphone"))
        ui.waitUntil(30_000) { state.ready }
        val sessions = state.sessions.toList()
        val projects = state.projects.toList()
        val selected = state.selectedId
        val mode = state.appMode
        try {
            ui.runOnUiThread {
                state.sessions.clear()
                state.sessions.addAll(listOf(first, second))
                state.selectedId = second.id
                state.projects.clear()
                state.projects.add(target)
                repeat(extraProjects) { state.projects.add(WorkProject(title = "中间项目 $it")) }
                state.appMode = "work"
                ui.activity.setContent {
                    MaterialTheme {
                        CompositionLocalProvider(
                            LocalDrawerSearch provides remember { DrawerSearchController() },
                        ) {
                            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                                SessionDrawer({}, {}, {}, {})
                            }
                        }
                    }
                }
            }
            check()
        } finally {
            ui.mainClock.autoAdvance = true
            ui.runOnUiThread {
                state.sessions.clear()
                state.sessions.addAll(sessions)
                state.selectedId = selected
                state.projects.clear()
                state.projects.addAll(projects)
                state.appMode = mode
                state.persist()
            }
        }
    }

    private fun point(title: String, heightFraction: Float = .5f): Offset {
        val row = ui.onNodeWithText(title).fetchSemanticsNode().boundsInRoot
        val point = Offset(row.center.x, row.top + row.height * heightFraction)
        return point - history.fetchSemanticsNode().boundsInRoot.topLeft
    }

    private fun dragTo(title: String, end: Offset, cancelDrop: Boolean = false) {
        val start = point(title)
        history.performTouchInput {
            down(start)
            moveTo(start, delayMillis = viewConfiguration.longPressTimeoutMillis + 80)
            moveTo(end, delayMillis = 40)
            if (cancelDrop) cancel() else up()
        }
        ui.waitForIdle()
    }

    @Test
    fun unselectedChatCanBeReorderedAndDroppedIntoACollapsedEmptyProject() = withDrawer {
        ui.onNodeWithContentDescription("更多：${first.title}").performTouchInput { click() }
        ui.onNodeWithTag("session-context-menu").assertIsDisplayed()
        assertEquals(second.id, state.selectedId)
        ui.onNode(hasText(first.title) and hasAnyAncestor(hasTestTag("session-context-menu")))
            .performClick()
        dragTo(first.title, point(second.title, .8f))
        assertEquals(listOf(second, first), state.sessions.toList().inDrawerOrder())
        dragTo(first.title, point(target.title), cancelDrop = true)
        assertTrue(target.collapsed)
        assertEquals("", first.projectId)
        dragTo(first.title, point(target.title))
        assertEquals(target.id, first.projectId)
        assertFalse(target.collapsed)
        ui.onNodeWithTag("session-context-menu").assertDoesNotExist()
        assertEquals(second.id, state.selectedId)
        assertTrue(point(target.title).y < point(first.title).y)
        assertTrue(point(first.title).y < point("最近").y)
        dragTo(second.title, point(first.title, .25f))
        ui.runOnUiThread {
            state.initialize(ui.activity)
            state.ready = true
            val restored = state.sessions.filter { it.projectId == target.id }.inDrawerOrder()
            assertEquals(listOf(second.id, first.id), restored.map { it.id })
            assertEquals(second.id, state.selectedId)
        }
        dragTo(first.title, point("最近"))
        assertEquals("", state.sessions.single { it.id == first.id }.projectId)
    }

    @Test
    fun holdingAtTheEdgeScrollsPastTheSourceAndReachesADistantProject() =
        withDrawer(24) {
        history.performScrollToNode(hasText(first.title))
            val start = point(first.title)
            val top = Offset(start.x, 3f)
            ui.mainClock.autoAdvance = false
            history.performTouchInput {
                down(start)
                moveTo(start, delayMillis = viewConfiguration.longPressTimeoutMillis + 80)
                moveTo(top, delayMillis = 40)
            }
            ui.mainClock.advanceTimeBy(5_000)
            ui.onNodeWithText(target.title).assertIsDisplayed()
            val destination = point(target.title)
            history.performTouchInput {
                moveTo(destination)
                up()
            }
            ui.mainClock.autoAdvance = true
            ui.waitForIdle()
            assertEquals(target.id, first.projectId)
            assertEquals(second.id, state.selectedId)
        }
}

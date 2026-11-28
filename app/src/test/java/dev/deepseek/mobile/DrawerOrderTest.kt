package dev.deepseek.mobile

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DrawerOrderTest {
    @Test
    fun manualOrderSurvivesNewActivityAndKeepsTheSelectedConversation() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val state = AssistantState
        state.initialize(app)
        val project = state.addProject("拖放")
        val newest = state.addSession(project.id).apply { updatedAt = 300 }
        val oldest = state.addSession(project.id).apply { updatedAt = 100 }
        val independent =
            state.addSession().apply {
                updatedAt = 200
                draft = "未发送"
                messages.add(ChatEntry("user", "会话内容"))
            }
        state.select(oldest.id)
        fun ids() =
            state.sessions.filter { it.projectId == project.id }.inDrawerOrder().map { it.id }
        assertEquals(listOf(newest.id, oldest.id), ids())
        project.collapsed = true
        assertTrue(state.dropSession(independent.id, DrawerLanding(DrawerItem.Group(project.id))))
        assertFalse(project.collapsed)
        assertTrue(
            state.dropSession(newest.id, DrawerLanding(DrawerItem.Chat(oldest.id), after = true)),
        )
        val expected = listOf(independent.id, oldest.id, newest.id)
        assertEquals(expected, ids())
        newest.updatedAt = 400
        assertEquals(expected, ids())
        assertFalse(state.dropSession(oldest.id, DrawerLanding(DrawerItem.Chat(newest.id))))
        assertEquals(oldest.id, state.selectedId)
        assertEquals(200L, independent.updatedAt)
        assertEquals("未发送", independent.draft)
        assertEquals("会话内容", independent.messages.single().text)
        val added = state.addSession(project.id)
        assertEquals(listOf(added.id) + expected, ids())
        assertTrue(state.dropSession(independent.id, DrawerLanding(DrawerItem.Group(""))))
        assertEquals("", independent.projectId)
    }

    @Test
    fun rejectedTransferDoesNotChangeMembershipOrOrder() {
        val state = AssistantState
        state.initialize(ApplicationProvider.getApplicationContext())
        val project = state.addProject("放置目标")
        val resident = state.addSession(project.id)
        val held = state.addSession()
        state.tasks.add(
            PhoneTask(
                sessionId = held.id,
                text = "",
                images = emptyList(),
                model = "",
                effort = "",
                access = "ask",
                phoneTools = false,
                fileTools = false,
                workspace = "",
            ),
        )
        assertThrows(IllegalStateException::class.java) {
            state.dropSession(held.id, DrawerLanding(DrawerItem.Chat(resident.id)))
        }
        assertEquals("", held.projectId)
        assertEquals(-1, resident.drawerPosition)
        assertEquals(-1, held.drawerPosition)
    }
}

package dev.deepseek.mobile

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WorkTaskTimingTest {
    private fun task() =
        PhoneTask(
            sessionId = "session",
            text = "test",
            images = emptyList(),
            model = "deepseek-flash",
            effort = "low",
            access = "ask",
            phoneTools = false,
            fileTools = false,
            workspace = "",
        )

    @Test
    fun queueDoesNotStartClockAndApprovalRoundTripDoesNotResetStart() {
        val task = task()
        assertEquals(0L, task.startedAt)
        task.status = "running"
        val start = task.startedAt
        assertTrue(start > 0)
        task.status = "waiting"
        task.status = "running"
        assertEquals(start, task.startedAt)
        assertEquals(0L, task.finishedAt)
        task.status = "done"
        assertTrue(task.finishedAt >= start)
        val json = task.json()
        assertEquals(start, json.getLong("startedAt"))
        assertEquals(task.finishedAt, json.getLong("finishedAt"))
    }

    @Test
    fun failuresAndCancellationsRetainTimingWithoutBecomingSuccessful() {
        for (status in listOf("failed", "cancelled", "interrupted")) {
            val task = task()
            task.status = "running"
            task.status = status
            assertEquals(status, task.status)
            assertTrue(task.finishedAt >= task.startedAt)
            val finish = task.finishedAt
            task.status = status
            assertEquals(finish, task.finishedAt)
        }
        val queued = task()
        queued.status = "cancelled"
        assertEquals(0L, queued.startedAt)
        assertEquals(0L, queued.finishedAt)
    }
}

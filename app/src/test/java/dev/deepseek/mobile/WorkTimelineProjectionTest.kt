package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class WorkTimelineProjectionTest {
    private fun entry(type: String, text: String) = ChatEntry(type, text, taskId = "one")

    private val steps =
        listOf(
            entry("reasoning", "r1"),
            entry("tool", "t1"),
            entry("assistant", "interim1"),
            entry("reasoning", "r2"),
            entry("tool", "t2"),
            entry("assistant", "interim2"),
            entry("reasoning", "r3"),
            entry("tool", "t3"),
            entry("assistant", "report1"),
            entry("assistant", "report2"),
        )

    @Test
    fun liveMessagesStayBetweenTheirOwnActivityBlocks() {
        val blocks = workTimelineBlocks(steps)
        assertEquals(listOf(true, false, true, false, true, false), blocks.map { it.activity })
        assertEquals(steps, blocks.flatMap { it.entries })
        assertEquals(listOf(0, 2, 3, 5, 6, 8), blocks.map { it.start })
    }

    @Test
    fun completedTaskHidesInterimMessagesAndKeepsEveryFinalParagraph() {
        val saved = steps.toList()
        val view = completedWorkTimeline(steps)
        assertEquals(steps.take(8), view.details)
        assertEquals(listOf("report1", "report2"), view.report.map { it.text })
        assertEquals(saved, steps)
    }

    @Test
    fun bookkeepingAfterReportStaysInDetailsAndDeliveriesFollowReport() {
        val entries =
            steps +
                entry("tool", "memory_write") +
                ChatEntry("work_delivery", "", files = listOf("file"))
        val view = completedWorkTimeline(entries)
        assertEquals(listOf("report1", "report2", ""), view.report.map { it.text })
        assertEquals("memory_write", view.details.last().text)
        assertEquals("work_delivery", view.report.last().type)
    }

    @Test
    fun noReplyStillRetainsEveryOperationAndDeliveredFile() {
        val entries =
            listOf(entry("tool", "failed"), ChatEntry("work_delivery", "", files = listOf("file")))
        val view = completedWorkTimeline(entries)
        assertEquals(entries.take(1), view.details)
        assertEquals(entries.drop(1), view.report)
        assertTrue(completedWorkTimeline(emptyList()).details.isEmpty())
    }

    @Test
    fun durationOmitsZeroUnitsAndNeverInventsLegacyTiming() {
        assertEquals("用时 1天1小时1分钟1秒", workDurationLabel(1000, 90062000))
        assertEquals("用时 1小时1秒", workDurationLabel(1000, 3602000))
        assertEquals("用时 2分钟", workDurationLabel(1000, 121000))
        assertEquals("用时不足1秒", workDurationLabel(1000, 1500))
        assertEquals("用时未记录", workDurationLabel(0, 90000))
        assertEquals("用时未记录", workDurationLabel(1000, 0))
    }
}

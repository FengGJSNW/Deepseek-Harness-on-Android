package dev.deepseek.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkResultTest {
    @Test
    fun reportsOnlyFilesPublishedByTheInterruptedTurn() {
        val messages = listOf(
            ChatEntry("file", "", files = listOf("report"), taskId = "current"),
            ChatEntry("user", "", files = listOf("input"), taskId = "current"),
            ChatEntry("file", "", files = listOf("previous"), taskId = "prior"),
        )
        assertEquals("任务中断，已发布的 1 个文件可在本会话打开", failedWorkProgress("current", messages))
        assertEquals("执行失败", failedWorkProgress("empty", messages))
    }
}

package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class WorkPredictionTest {
    @Test
    fun longCurrentConversationDoesNotDisplaceProjectMemoryOrRelatedContext() {
        val current =
            (1..16).map { ChatEntry(if (it % 2 == 0) "assistant" else "user", "正文$it".repeat(600)) }
        val context =
            workPredictionContext("项目偏好", current, listOf(listOf(ChatEntry("user", "同项目线索"))))
        assertTrue(context.contains("项目偏好"))
        assertTrue(context.contains("同项目线索"))
        assertTrue(context.contains("正文16"))
        assertTrue(context.length <= 16000)
    }

    @Test
    fun countsCompletedRoundsWithoutCountingToolEventsOrMultipleAssistantFragments() {
        val history =
            listOf(
                ChatEntry("user", "一"),
                ChatEntry("reasoning", "思考"),
                ChatEntry("assistant", "答一"),
                ChatEntry("assistant", "补充"),
                ChatEntry("user", "二"),
                ChatEntry("tool", "结果"),
                ChatEntry("assistant", "答二"),
                ChatEntry("user", "三"),
                ChatEntry("stream_assistant", "未完成"),
            )
        assertEquals(2, completedPredictionRounds(history))
        assertEquals(3, completedPredictionRounds(history + ChatEntry("assistant", "答三")))
    }

    @Test
    fun rejectsEmptyOrUnboundedProviderOutputAndRemovesQuotationWrapper() {
        assertEquals("请继续", cleanWorkPrediction("  “请继续”  "))
        assertEquals("", cleanWorkPrediction(" "))
        assertEquals("", cleanWorkPrediction("文本".repeat(200)))
        assertEquals("", cleanWorkPrediction("```json\n{}\n```"))
    }
}

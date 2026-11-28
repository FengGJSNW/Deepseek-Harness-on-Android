package dev.deepseek.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkTaskCompletionTest {
    @Test
    fun normalCompletionAndFailureKeepTheExistingSummaryStatuses() {
        val done = workTaskCompletion("running", failed = false)
        assertEquals("done", done.taskStatus)
        assertEquals("done", done.summaryStatus)

        val failed = workTaskCompletion("running", failed = true)
        assertEquals("failed", failed.taskStatus)
        assertEquals("error", failed.summaryStatus)
    }

    @Test
    fun userCancellationTakesPrecedenceOverAConcurrentRuntimeFailure() {
        for (failed in listOf(false, true)) {
            val result = workTaskCompletion("stopping", failed)
            assertEquals("cancelled", result.taskStatus)
            assertEquals("cancelled", result.summaryStatus)
        }
    }

    @Test
    fun terminalFailureAndCancellationCannotBecomeSuccessOnALaterCompletion() {
        assertEquals(WorkTaskCompletion.FAILED, workTaskCompletion("failed", failed = false))
        assertEquals(WorkTaskCompletion.CANCELLED, workTaskCompletion("cancelled", failed = false))
    }
}

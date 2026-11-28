package dev.deepseek.mobile

internal enum class WorkTaskCompletion(val taskStatus: String, val summaryStatus: String) {
    DONE("done", "done"),
    FAILED("failed", "error"),
    CANCELLED("cancelled", "cancelled"),
}

internal fun workTaskCompletion(currentStatus: String, failed: Boolean): WorkTaskCompletion =
    when {
        currentStatus == "stopping" || currentStatus == "cancelled" -> WorkTaskCompletion.CANCELLED
        failed || currentStatus == "failed" -> WorkTaskCompletion.FAILED
        else -> WorkTaskCompletion.DONE
    }

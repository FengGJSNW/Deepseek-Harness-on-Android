package dev.deepseek.mobile

import java.net.HttpURLConnection
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A single attempt, including its media, retrieval, search and reply delays. */
internal class ChatTurnRequest(private val parentActive: () -> Unit = {}) {
    private val stopped = CountDownLatch(1)
    private var current: HttpURLConnection? = null

    fun checkActive() {
        if (stopped.count == 0L || Thread.currentThread().isInterrupted)
            throw CancellationException("请求已取消")
        parentActive()
    }

    fun cancel() {
        val connection =
            synchronized(this) {
                stopped.countDown()
                current
            }
        connection?.disconnect()
    }

    fun pause(millis: Long) {
        checkActive()
        try {
            stopped.await(millis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("请求已中断")
        }
        checkActive()
    }

    fun <T> use(connection: HttpURLConnection, block: () -> T): T {
        try {
            synchronized(this) {
                checkActive()
                check(current == null)
                current = connection
            }
            return block().also { checkActive() }
        } finally {
            synchronized(this) { if (current === connection) current = null }
            connection.disconnect()
        }
    }
}

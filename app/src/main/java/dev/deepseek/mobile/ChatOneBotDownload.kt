package dev.deepseek.mobile

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Blocking action facade with a cancellable socket, including stalled headers/body reads. */
internal fun downloadChatOneBotMedia(
    client: OkHttpClient,
    source: String,
    maxBytes: Long,
    checkActive: () -> Unit,
): ByteArray {
    checkActive()
    require(maxBytes in 1..ChatOneBotMediaBatch.MAX_BYTES) { "单次动作媒体总量超过 8 MiB" }
    val call = client.newCall(Request.Builder().url(source).build())
    call.timeout().timeout(30, TimeUnit.SECONDS)
    val finished = CountDownLatch(1)
    val result = AtomicReference<Result<ByteArray>>()
    call.enqueue(
        object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                result.set(Result.failure(error))
                finished.countDown()
            }

            override fun onResponse(call: Call, response: Response) {
                result.set(
                    runCatching {
                        response.use {
                            checkActive()
                            require(response.isSuccessful) { "媒体下载失败" }
                            val body = requireNotNull(response.body)
                            require(body.contentLength() <= maxBytes) { "单次动作媒体总量超过 8 MiB" }
                            body.byteStream().use { input ->
                                val output = ByteArrayOutputStream()
                                val buffer = ByteArray(8192)
                                while (true) {
                                    checkActive()
                                    val count = input.read(buffer)
                                    checkActive()
                                    if (count < 0) break
                                    require(output.size().toLong() + count <= maxBytes) {
                                        "单次动作媒体总量超过 8 MiB"
                                    }
                                    output.write(buffer, 0, count)
                                }
                                output.toByteArray()
                            }
                        }
                    },
                )
                finished.countDown()
            }
        },
    )
    try {
        while (!finished.await(50, TimeUnit.MILLISECONDS)) checkActive()
        checkActive()
        return result.get().getOrThrow()
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw CancellationException("媒体下载已中断")
    } finally {
        // A coroutine/profile cancellation need not wait for OkHttp's read/call timeout.
        if (finished.count != 0L) call.cancel()
    }
}

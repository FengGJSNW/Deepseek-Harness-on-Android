package dev.deepseek.mobile.runtime

import android.app.Application
import android.os.Looper
import android.util.Base64
import android.webkit.ValueCallback
import android.webkit.WebView
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class LinuxVmGuestReadTest {
    private fun field(owner: Any, name: String) =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    private fun exercise(failure: Exception): Pair<ByteArray?, List<JSONObject>> {
        val context = RuntimeEnvironment.getApplication()
        val vm = LinuxVm(context, context.cacheDir.resolve("guest-read-test"))
        val data = ByteArray(900_000) { (it % 251).toByte() }
        val requests = mutableListOf<JSONObject>()
        val page =
            object : WebView(context) {
                override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                    val request =
                        JSONObject(script.removePrefix("window.vmSend(").removeSuffix(");"))
                    requests += request
                    val offset = request.getInt("offset")
                    val count = minOf(request.getInt("length"), data.size - offset)
                    val bytes = data.copyOfRange(offset, offset + count)
                    if (request.optBoolean("binary")) {
                        val frames = field(vm, "fileFrames").get(vm) as ConcurrentHashMap<*, *>
                        val frame = checkNotNull(frames[request.getInt("token")])
                        @Suppress("UNCHECKED_CAST")
                        val result =
                            field(frame, "result").get(frame)
                                as CompletableDeferred<Pair<Long, ByteArray>>
                        if (offset == 0) result.complete(data.size.toLong() to bytes)
                        else result.completeExceptionally(failure)
                    } else {
                        @Suppress("UNCHECKED_CAST")
                        val pending =
                            field(vm, "pending").get(vm)
                                as ConcurrentHashMap<String, CompletableDeferred<JSONObject>>
                        pending
                            .getValue(request.getString("id"))
                            .complete(
                                JSONObject()
                                    .put("size", data.size)
                                    .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)),
                            )
                    }
                }
            }
        field(vm, "view").set(vm, page)
        field(vm, "binaryFileReadsAvailable").setBoolean(vm, true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val task = scope.async { vm.guestRead("/alpine/workspace/test.bin") }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("guest read did not finish", task.isCompleted)
            val result = runBlocking { runCatching { task.await() } }
            if (
                failure.message?.startsWith("BINARY_BRIDGE_UNAVAILABLE: ") == true &&
                    failure !is CancellationException
            ) {
                assertArrayEquals(data, result.getOrThrow())
            } else {
                assertEquals(failure.javaClass, result.exceptionOrNull()?.javaClass)
                assertEquals(failure.message, result.exceptionOrNull()?.message)
            }
            return result.getOrNull() to requests
        } finally {
            try {
                val closed = scope.async { vm.close() }
                // Closing rolls back the snapshot on Dispatchers.IO, then resumes on Main.
                // One idle pass cannot drain an asynchronous IO -> Main continuation.
                val deadline = System.nanoTime() + 5_000_000_000L
                while (!closed.isCompleted && System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(1)
                }
                assertTrue("VM cleanup did not finish", closed.isCompleted)
                runBlocking { closed.await() }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun bridgeFailureResumesAtTheFirstUnreceivedByteThroughBoundedTextChunks() {
        val (_, requests) = exercise(IllegalStateException("BINARY_BRIDGE_UNAVAILABLE: missing"))
        assertEquals(listOf(0, 196608, 196608, 589824), requests.map { it.getInt("offset") })
        assertTrue(
            requests.drop(2).all { !it.optBoolean("binary") && it.getInt("length") <= 393216 },
        )
    }

    @Test
    fun guestFailureAndCancellationAreNeverRetriedThroughAnotherTransport() {
        for (error in
            listOf(
                IllegalStateException("Guest file changed"),
                CancellationException("cancelled"),
            )) {
            val (bytes, requests) = exercise(error)
            assertNull(bytes)
            assertEquals(2, requests.size)
            assertTrue(requests.all { it.optBoolean("binary") })
        }
    }
}

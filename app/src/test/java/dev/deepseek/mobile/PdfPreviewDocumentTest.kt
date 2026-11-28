package dev.deepseek.mobile

import android.app.Application
import android.graphics.Bitmap
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PdfPreviewDocumentTest {
    @get:Rule val directory = TemporaryFolder()

    private class Page(
        override val width: Int = 600,
        override val height: Int = 900,
        val renderAction: (Bitmap) -> Unit = {},
        val closeAction: () -> Unit = {},
    ) : PdfPreviewPage {
        val closes = AtomicInteger()
        var bitmap: Bitmap? = null
            private set

        override fun render(bitmap: Bitmap) {
            this.bitmap = bitmap
            renderAction(bitmap)
        }

        override fun close() {
            closes.incrementAndGet()
            closeAction()
        }
    }

    private class Backend(
        override val pageCount: Int = 600,
        val page: (Int) -> PdfPreviewPage = { Page() },
        val closeAction: () -> Unit = {},
    ) : PdfPreviewBackend {
        val opens = AtomicInteger()
        val closes = AtomicInteger()

        override fun openPage(index: Int): PdfPreviewPage {
            opens.incrementAndGet()
            return page(index)
        }

        override fun close() {
            closes.incrementAndGet()
            closeAction()
        }
    }

    private suspend fun failure(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (error: Throwable) {
            return error
        }
        throw AssertionError("Expected failure")
    }

    @Test
    fun oneDocumentOpenServesOnlyRequestedPagesAndClosesOnce() = runBlocking {
        val opened = AtomicInteger()
        val pages = mutableListOf<Page>()
        val backend = Backend(page = { Page().also { pages.add(it) } })
        val document =
            PdfPreviewDocument(File("sample.pdf")) {
                opened.incrementAndGet()
                backend
            }
        assertEquals(600, document.pageCount())
        assertEquals(0, backend.opens.get())
        listOf(0, 1, 499).forEach { document.render(it).recycle() }
        assertEquals(1, opened.get())
        assertEquals(3, backend.opens.get())
        assertTrue(pages.all { it.closes.get() == 1 })
        document.close()
        document.close()
        assertEquals(1, backend.closes.get())
        assertTrue(failure { document.render(2) } is CancellationException)
        assertEquals(3, backend.opens.get())
    }

    @Test
    fun failedEncryptedCorruptOrCancelledConstructionClosesUntransferredDescriptor() {
        val file = directory.newFile("unreadable.pdf").apply { writeText("not a PDF") }
        listOf(IOException("corrupt"), SecurityException("password"), CancellationException("gone"))
            .forEach { expected ->
                var descriptor: FileDescriptor? = null
                try {
                    openPdfPreviewBackend(file) {
                        descriptor = it.fileDescriptor
                        throw expected
                    }
                    fail("Expected constructor failure")
                } catch (actual: Throwable) {
                    assertSame(expected, actual)
                }
                assertNotNull(descriptor)
                assertFalse(descriptor!!.valid())
            }
    }

    @Test
    fun aBadPageRecyclesItsBitmapThenOtherPagesAndRetryRemainUsable() = runBlocking {
        val bad = Page(renderAction = { throw IOException("bad page") })
        val good = Page()
        var first = true
        val backend =
            Backend(
                page = { index ->
                    if (index == 0 && first) {
                        first = false
                        bad
                    } else good
                },
            )
        val document = PdfPreviewDocument(File("pages.pdf")) { backend }
        assertTrue(failure { document.render(0) } is IOException)
        assertTrue(bad.bitmap!!.isRecycled)
        assertEquals(1, bad.closes.get())
        document.render(1).recycle()
        document.render(0).recycle()
        assertEquals(3, backend.opens.get())
        assertEquals(0, backend.closes.get())
        document.close()
        assertEquals(1, backend.closes.get())
    }

    @Test
    fun aPageCloseFailureRecyclesAndRetiresOnlyTheBrokenRenderer() = runBlocking {
        val page = Page(closeAction = { throw IOException("close page") })
        val broken = Backend(page = { page })
        val replacement = Backend()
        var openCount = 0
        val document =
            PdfPreviewDocument(File("pages.pdf")) {
                if (openCount++ == 0) broken else replacement
            }
        assertTrue(failure { document.render(0) } is IOException)
        assertTrue(page.bitmap!!.isRecycled)
        assertEquals(1, page.closes.get())
        assertEquals(1, broken.closes.get())
        document.render(1).recycle()
        assertEquals(2, openCount)
        document.close()
        document.close()
        assertEquals(1, broken.closes.get())
        assertEquals(1, replacement.closes.get())
    }

    @Test
    fun concurrentRequestsNeverOpenTwoPagesAtOnce() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val backend =
            Backend(
                page = { index ->
                    maximum.accumulateAndGet(active.incrementAndGet()) { left, right ->
                        maxOf(left, right)
                    }
                    Page(
                        renderAction = {
                            if (index == 0) {
                                entered.countDown()
                                check(release.await(5, TimeUnit.SECONDS))
                            }
                        },
                        closeAction = { active.decrementAndGet() },
                    )
                },
            )
        val document = PdfPreviewDocument(File("serial.pdf")) { backend }
        val first = async(Dispatchers.Default) { document.render(0) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val secondStarted = CompletableDeferred<Unit>()
            val second =
                async(Dispatchers.Default) {
                    secondStarted.complete(Unit)
                    document.render(1)
                }
            withTimeout(5_000) { secondStarted.await() }
            assertEquals(1, backend.opens.get())
            release.countDown()
            withTimeout(5_000) {
                first.await().recycle()
                second.await().recycle()
            }
            assertEquals(1, maximum.get())
            assertEquals(0, active.get())
        } finally {
            release.countDown()
            document.close()
        }
    }

    @Test
    fun cancellingDuringNativeRenderDisposesUnpublishedBitmapAndStillClosesPage() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val page =
            Page(
                renderAction = {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                },
            )
        val backend = Backend(page = { page })
        val document = PdfPreviewDocument(File("cancel.pdf")) { backend }
        val pending = launch(Dispatchers.Default) { document.render(0) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            pending.cancel()
            release.countDown()
            withTimeout(5_000) { pending.join() }
            assertTrue(pending.isCancelled)
            assertTrue(page.bitmap!!.isRecycled)
            assertEquals(1, page.closes.get())
        } finally {
            release.countDown()
            pending.cancelAndJoin()
            document.close()
        }
        assertEquals(1, backend.closes.get())
    }

    @Test
    fun closingWaitsForNativePageAndRejectsLateWorkWithoutDoubleClose() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val page =
            Page(
                renderAction = {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                },
            )
        val backend = Backend(page = { page })
        val document = PdfPreviewDocument(File("close.pdf")) { backend }
        val pending = launch(Dispatchers.Default) { document.render(0) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            document.requestClose()
            val closing = async(Dispatchers.Default) { document.close() }
            assertEquals(0, backend.closes.get())
            release.countDown()
            withTimeout(5_000) {
                pending.join()
                closing.await()
            }
            assertTrue(pending.isCancelled)
            assertTrue(page.bitmap!!.isRecycled)
            assertEquals(1, page.closes.get())
            assertEquals(1, backend.closes.get())
            assertTrue(failure { document.pageCount() } is CancellationException)
        } finally {
            release.countDown()
            pending.cancelAndJoin()
            document.close()
        }
        assertEquals(1, backend.closes.get())
    }

    @Test
    fun closeFailureIsReportedOnceWithoutRestoringTheOwnedRenderer() = runBlocking {
        val expected = IOException("backend close")
        val backend = Backend(closeAction = { throw expected })
        val document = PdfPreviewDocument(File("close-error.pdf")) { backend }
        document.pageCount()
        val actual = failure { document.close() }
        assertEquals(IOException::class.java, actual.javaClass)
        assertEquals(expected.message, actual.message)
        // Coroutine stack recovery may copy the exception while retaining the original cause.
        assertTrue(actual === expected || actual.cause === expected)
        document.close()
        assertEquals(1, backend.closes.get())
        assertTrue(failure { document.pageCount() } is CancellationException)
    }

    @Test
    fun pageDimensionsBoundAllocationAndInvalidGeometryCannotAllocate() = runBlocking {
        listOf(1 to 1, Int.MAX_VALUE to 1, 1 to Int.MAX_VALUE, 4000 to 6000, 900 to 600).forEach {
            (width, height) ->
            val size = pdfPreviewSize(width, height)
            assertTrue(size.first in 1..1200)
            assertTrue(size.second in 1..1800)
            assertTrue(size.first.toLong() * size.second * 4 <= 8_640_000L)
        }
        assertEquals(1200 to 1800, pdfPreviewSize(4000, 6000))
        val invalid = Page(width = 0)
        val backend = Backend(page = { invalid })
        val document = PdfPreviewDocument(File("invalid-size.pdf")) { backend }
        assertTrue(failure { document.render(0) } is IllegalArgumentException)
        assertNull(invalid.bitmap)
        assertEquals(1, invalid.closes.get())
        document.close()
    }
}

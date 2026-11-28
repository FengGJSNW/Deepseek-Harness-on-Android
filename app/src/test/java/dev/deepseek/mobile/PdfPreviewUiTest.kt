package dev.deepseek.mobile

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Source-only regression cases; this dispatch does not compile or run Android tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h850dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class PdfPreviewUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun oneBadPageCanRetryWhileOtherPagesWorkAndFiveHundredPagesStayLazy() {
        val failFirst = AtomicBoolean(true)
        val backend =
            FakeBackend(500) { index, _ ->
                if (index == 0 && failFirst.get()) throw IOException("damaged page")
            }
        val opens = AtomicInteger()
        ui.setContent {
            MaterialTheme {
                PdfPreview(File("lazy.pdf"), 0.dp) { file ->
                    PdfPreviewDocument(file) {
                        opens.incrementAndGet()
                        backend
                    }
                }
            }
        }
        awaitText("第 1 页无法载入，其他页面仍可查看。")
        awaitImage(2)
        assertTrue("Only visible pages may open", backend.pagesOpened.size in 2..5)
        assertEquals(1, opens.get())
        failFirst.set(false)
        ui.onNodeWithText("重试此页").performClick()
        awaitImage(1)
        ui.onNodeWithText("第 1 页无法载入，其他页面仍可查看。").assertDoesNotExist()
        assertEquals(2, backend.pagesOpened[0]?.get() ?: 0)
        ui.onNodeWithTag("pdf-pages").performScrollToIndex(40)
        awaitImage(41)
        assertFalse("No eager full-document rendering", backend.pagesOpened.containsKey(499))
        assertTrue(backend.pagesOpened.size < 12)
        assertEquals("Retry and scrolling reuse the document", 1, opens.get())
    }

    @Test
    fun encryptedDamagedAndOutOfMemoryDocumentFailuresOfferRetry() {
        val attempts = AtomicInteger()
        val backend = FakeBackend(1)
        ui.setContent {
            MaterialTheme {
                PdfPreview(File("retry.pdf"), 0.dp) { file ->
                    PdfPreviewDocument(file) {
                        when (attempts.incrementAndGet()) {
                            1 -> throw SecurityException("password required")
                            2 -> throw IOException("damaged cross-reference")
                            3 -> throw OutOfMemoryError("document allocation failed")
                            else -> backend
                        }
                    }
                }
            }
        }
        awaitText(PDF_ERROR)
        ui.onNodeWithText("重试").performClick()
        ui.waitUntil(5000) { attempts.get() == 2 }
        awaitText(PDF_ERROR)
        ui.onNodeWithText("重试").performClick()
        awaitText("内存不足，暂时无法预览 PDF。可通过右上角打开原文件。")
        assertEquals(3, attempts.get())
        ui.onNodeWithText("重试").performClick()
        awaitImage(1)
        assertEquals(4, attempts.get())
        ui.onNodeWithText(PDF_ERROR).assertDoesNotExist()
        ui.onNodeWithText("内存不足，暂时无法预览 PDF。可通过右上角打开原文件。").assertDoesNotExist()
    }

    @Test
    fun pageOutOfMemoryRecyclesUnpublishedPixelsAndCanRetry() {
        val fail = AtomicBoolean(true)
        val allocated = AtomicReference<Bitmap>()
        val backend =
            FakeBackend(1) { _, bitmap ->
                allocated.set(bitmap)
                if (fail.get()) throw OutOfMemoryError("page allocation failed")
            }
        ui.setContent {
            MaterialTheme {
                PdfPreview(File("memory.pdf"), 0.dp) { file ->
                    PdfPreviewDocument(file) { backend }
                }
            }
        }
        awaitText("第 1 页预览内存不足，请重试或打开原文件。")
        val failedBitmap = requireNotNull(allocated.get())
        assertTrue("Unpublished failed pixels must be released", failedBitmap.isRecycled)
        ui.onNodeWithText("载入第 1 页…").assertDoesNotExist()
        ui.onNodeWithContentDescription("PDF 第 1 页").assertDoesNotExist()
        assertEquals(1, backend.pageCloses.get())
        fail.set(false)
        ui.onNodeWithText("重试此页").performClick()
        awaitImage(1)
        ui.onNodeWithText("第 1 页预览内存不足，请重试或打开原文件。").assertDoesNotExist()
        assertEquals(2, backend.pagesOpened[0]?.get() ?: 0)
        assertEquals(2, backend.pageCloses.get())
        assertNotSame(failedBitmap, allocated.get())
        assertFalse(
            "Published pixels are still owned by the drawing system",
            allocated.get().isRecycled,
        )
    }

    @Test
    fun switchingFilesDuringRenderCannotPublishTheOldBitmapIntoTheNewFailureState() {
        val selected = mutableStateOf(File("old.pdf"))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val allocated = AtomicReference<Bitmap>()
        val backend =
            FakeBackend(1) { _, bitmap ->
                allocated.set(bitmap)
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "test did not release rendering" }
            }
        try {
            ui.setContent {
                MaterialTheme {
                    PdfPreview(selected.value, 0.dp) { file ->
                        PdfPreviewDocument(file) {
                            if (file.name == "old.pdf") backend
                            else throw IOException("new document is unavailable")
                        }
                    }
                }
            }
            ui.waitUntil(5000) { entered.count == 0L }
            ui.runOnIdle { selected.value = File("new.pdf") }
            awaitText(PDF_ERROR)
            release.countDown()
            ui.waitUntil(5000) { backend.closes.get() == 1 }
            ui.waitUntil(5000) { allocated.get()?.isRecycled == true }
            ui.onNodeWithText(PDF_ERROR).assertExists()
            ui.onNodeWithContentDescription("PDF 第 1 页").assertDoesNotExist()
            assertEquals(1, backend.pageCloses.get())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun closingDuringRenderCancelsPublicationAndClosesEachOwnedResourceOnce() {
        val visible = mutableStateOf(true)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val allocated = AtomicReference<Bitmap>()
        val backend =
            FakeBackend(1) { _, bitmap ->
                allocated.set(bitmap)
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "test did not release rendering" }
            }
        try {
            ui.setContent {
                MaterialTheme {
                    if (visible.value) {
                        PdfPreview(File("closing.pdf"), 0.dp) { file ->
                            PdfPreviewDocument(file) { backend }
                        }
                    } else Text("Preview closed")
                }
            }
            ui.waitUntil(5000) { entered.count == 0L }
            ui.runOnIdle { visible.value = false }
            ui.onNodeWithText("Preview closed").assertExists()
            assertEquals("Do not close beneath a native render", 0, backend.closes.get())
            release.countDown()
            ui.waitUntil(5000) { backend.closes.get() == 1 }
            ui.waitUntil(5000) { allocated.get()?.isRecycled == true }
            assertEquals(1, backend.pageCloses.get())
            assertEquals(1, backend.closes.get())
            ui.onNodeWithContentDescription("PDF 第 1 页").assertDoesNotExist()
            ui.onNodeWithText(PDF_ERROR).assertDoesNotExist()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun longTextExplainsTruncationAndDoesNotRenderTheExcludedTail() {
        val store = AttachmentStore(ui.activity)
        val file =
            store.save(
                ("a".repeat(200000) + "NOT_IN_PREVIEW_TAIL").byteInputStream(),
                UUID.randomUUID().toString(),
                "long.txt",
                "text/plain",
            )
        ui.setContent {
            MaterialTheme { TextDocumentPreview(store, file, 0.dp) }
        }
        awaitText("仅显示前 200,000 个字符，完整内容请打开原文件。")
        ui.onNodeWithText("NOT_IN_PREVIEW_TAIL", substring = true).assertDoesNotExist()
        ui.onNodeWithText("…（内容已截断）", substring = true).assertExists()
        ui.onNodeWithText("（空白文档）").assertDoesNotExist()
    }

    @Test
    fun failedTextReadCanRetryWithoutShowingTheErrorAsDocumentContent() {
        val store = AttachmentStore(ui.activity)
        val file =
            store.save(
                byteArrayOf(0, 1, 2).inputStream(),
                UUID.randomUUID().toString(),
                "invalid.txt",
                "text/plain",
            )
        ui.setContent {
            MaterialTheme { TextDocumentPreview(store, file, 0.dp) }
        }
        awaitText("文档无法预览", substring = true)
        ui.onNodeWithText("（空白文档）").assertDoesNotExist()
        // This is a synthetic attachment owned by this test's Robolectric Application.
        store.file(file.id).writeText("Recovered document")
        ui.onNodeWithText("重试").performClick()
        awaitText("Recovered document")
        ui.onNodeWithText("文档无法预览", substring = true).assertDoesNotExist()
    }

    @Test
    fun switchingTextFromSuccessToDamagedOfficeAndEmptyFileNeverKeepsOldContent() {
        val store = AttachmentStore(ui.activity)
        val session = UUID.randomUUID().toString()
        val first =
            store.save("Previous document".byteInputStream(), session, "first.txt", "text/plain")
        val damaged =
            store.save(
                "not a zip".byteInputStream(),
                session,
                "bad.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            )
        val empty = store.save("".byteInputStream(), session, "empty.txt", "text/plain")
        val selected = mutableStateOf(first)
        ui.setContent {
            MaterialTheme { TextDocumentPreview(store, selected.value, 0.dp) }
        }
        awaitText("Previous document")
        ui.runOnIdle { selected.value = damaged }
        awaitText("文档无法预览", substring = true)
        ui.onNodeWithText("Previous document").assertDoesNotExist()
        ui.runOnIdle { selected.value = empty }
        awaitText("（空白文档）")
        ui.onNodeWithText("文档无法预览", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Previous document").assertDoesNotExist()
    }

    private fun awaitText(text: String, substring: Boolean = false) {
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(text, substring = substring, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun awaitImage(page: Int) {
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("PDF 第 $page 页").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private class FakeBackend(
        override val pageCount: Int,
        private val draw: (Int, Bitmap) -> Unit = { _, _ -> },
    ) : PdfPreviewBackend {
        val pagesOpened = ConcurrentHashMap<Int, AtomicInteger>()
        val pageCloses = AtomicInteger()
        val closes = AtomicInteger()

        override fun openPage(index: Int): PdfPreviewPage {
            check(closes.get() == 0) { "Renderer already closed" }
            pagesOpened.computeIfAbsent(index) { AtomicInteger() }.incrementAndGet()
            return object : PdfPreviewPage {
                override val width = 400
                override val height = 240

                override fun render(bitmap: Bitmap) = draw(index, bitmap)

                override fun close() {
                    pageCloses.incrementAndGet()
                }
            }
        }

        override fun close() {
            closes.incrementAndGet()
        }
    }

    private companion object {
        const val PDF_ERROR = "PDF 无法预览，可能已加密或损坏。可通过右上角打开原文件。"
    }
}

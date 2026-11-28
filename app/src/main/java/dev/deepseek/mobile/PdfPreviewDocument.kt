package dev.deepseek.mobile

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One preview generation owns one serial renderer. Call IO methods from Dispatchers.IO. */
internal class PdfPreviewDocument(
    private val file: File,
    private val openBackend: (File) -> PdfPreviewBackend = { openPdfPreviewBackend(it) },
) {
    private val mutex = Mutex()
    private val closing = AtomicBoolean(false)
    private var backend: PdfPreviewBackend? = null

    suspend fun pageCount(): Int = mutex.withLock {
        ensureOpen()
        val count = renderer().pageCount
        ensureOpen()
        count
    }

    /** Returns an owned, unpublished bitmap. The caller owns its publication or disposal. */
    suspend fun render(index: Int): Bitmap = mutex.withLock {
        ensureOpen()
        val pdf = renderer()
        ensureOpen()
        require(index in 0 until pdf.pageCount) { "PDF page index is outside the document" }
        var bitmap: Bitmap? = null
        var delivered = false
        try {
            val page = pdf.openPage(index)
            var failure: Throwable? = null
            try {
                ensureOpen()
                val (width, height) = pdfPreviewSize(page.width, page.height)
                val allocated = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap = allocated
                allocated.eraseColor(Color.WHITE)
                page.render(allocated)
                ensureOpen()
            } catch (error: Throwable) {
                failure = error
                throw error
            } finally {
                try {
                    page.close()
                } catch (closeError: Throwable) {
                    // A renderer with a possibly unclosed page must not serve later requests.
                    backend = null
                    try {
                        pdf.close()
                    } catch (rendererError: Throwable) {
                        if (rendererError !== closeError) closeError.addSuppressed(rendererError)
                    }
                    if (failure == null) throw closeError
                    if (failure !== closeError) failure.addSuppressed(closeError)
                }
            }
            ensureOpen()
            delivered = true
            checkNotNull(bitmap)
        } finally {
            if (!delivered) bitmap?.recycle()
        }
    }

    /** Does not wait on native rendering and is safe to call from composition disposal. */
    fun requestClose() {
        closing.set(true)
    }

    /** Serializes with an in-flight page and closes the owned backend at most once. */
    suspend fun close() {
        requestClose()
        withContext(NonCancellable) {
            mutex.withLock {
                val owned = backend
                backend = null
                owned?.close()
            }
        }
    }

    private suspend fun ensureOpen() {
        currentCoroutineContext().ensureActive()
        if (closing.get()) throw CancellationException("PDF preview is closed")
    }

    private fun renderer(): PdfPreviewBackend = backend ?: openBackend(file).also { backend = it }
}

/** Native resources stay behind these two small seams for failure-boundary tests. */
internal interface PdfPreviewBackend : AutoCloseable {
    val pageCount: Int

    fun openPage(index: Int): PdfPreviewPage
}

internal interface PdfPreviewPage : AutoCloseable {
    val width: Int
    val height: Int

    fun render(bitmap: Bitmap)
}

internal fun pdfPreviewSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0) { "PDF page has invalid dimensions" }
    val scale = minOf(1200.0 / width, 1800.0 / height)
    return (width * scale).toInt().coerceIn(1, 1200) to (height * scale).toInt().coerceIn(1, 1800)
}

internal fun openPdfPreviewBackend(
    file: File,
    createRenderer: (ParcelFileDescriptor) -> PdfRenderer = { PdfRenderer(it) },
): PdfPreviewBackend {
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val rawDescriptor = descriptor.fileDescriptor
    val renderer =
        try {
            createRenderer(descriptor)
        } catch (error: Throwable) {
            try {
                if (rawDescriptor.valid()) descriptor.close()
            } catch (closeError: Throwable) {
                if (closeError !== error) error.addSuppressed(closeError)
            }
            throw error
        }
    // Successful PdfRenderer construction takes ownership of the descriptor.
    return object : PdfPreviewBackend {
        private var closed = false
        override val pageCount: Int
            get() = renderer.pageCount

        override fun openPage(index: Int): PdfPreviewPage {
            val page = renderer.openPage(index)
            return object : PdfPreviewPage {
                override val width: Int
                    get() = page.width

                override val height: Int
                    get() = page.height

                override fun render(bitmap: Bitmap) {
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }

                override fun close() = page.close()
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            var failure: Throwable? = null
            try {
                renderer.close()
            } catch (error: Throwable) {
                failure = error
                throw error
            } finally {
                // Normally renderer.close() already closed it. Only a failed close needs this.
                if (rawDescriptor.valid()) {
                    try {
                        descriptor.close()
                    } catch (closeError: Throwable) {
                        if (failure == null) throw closeError
                        if (failure !== closeError) failure.addSuppressed(closeError)
                    }
                }
            }
        }
    }
}

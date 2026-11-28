package dev.deepseek.mobile

import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MathDocumentGestureTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val browser = MathDocumentView(context)
    private val viewport = MathDocumentViewport(context, browser)
    private val requests = mutableListOf<Boolean>()
    private val parent =
        object : FrameLayout(context) {
                override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
                    requests += disallow
                    super.requestDisallowInterceptTouchEvent(disallow)
                }
            }
            .apply { addView(viewport) }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private fun event(action: Int, x: Float = 0f, y: Float = 0f) =
        MotionEvent.obtain(0L, 100L, action, x, y, 0)

    private fun move(x: Float, y: Float): Boolean =
        event(MotionEvent.ACTION_MOVE, x, y).let {
            try {
                viewport.observeGesture(it)
                viewport.onInterceptTouchEvent(it)
            } finally {
                it.recycle()
            }
        }

    private fun down() =
        event(MotionEvent.ACTION_DOWN).let {
            try {
                viewport.observeGesture(it)
            } finally {
                it.recycle()
            }
        }

    @Test
    fun horizontalDragKeepsOwnershipAcrossDriftReversalAndBrowserRelease() {
        down()
        assertFalse(move(slop * 3, slop / 4))
        assertTrue(requests.last())
        // Returning past the down position must not reclassify the already horizontal gesture.
        assertFalse(move(1f, slop * 2))
        viewport.requestDisallowInterceptTouchEvent(false)
        assertTrue(requests.last())
        assertFalse(move(-slop * 4, slop * 2))
    }

    @Test
    fun verticalIntentAndSubSlopJitterDoNotLockTheConversation() {
        down()
        assertFalse(move(slop / 2, slop / 2))
        assertFalse(requests.any { it })
        assertTrue(move(slop / 2, slop * 3))
        assertTrue(move(slop * 5, slop * 3))
        assertFalse(requests.any { it })
    }

    @Test
    fun upAndCancellationReleaseOwnershipForTheNextVerticalGesture() {
        for (end in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            down()
            move(slop * 3, 0f)
            event(end).let {
                try {
                    viewport.dispatchTouchEvent(it)
                } finally {
                    it.recycle()
                }
            }
            viewport.requestDisallowInterceptTouchEvent(false)
            assertFalse(requests.last())
            down()
            assertTrue(move(0f, slop * 3))
        }
    }

    @Test
    fun boundedPreviewsStillOwnVerticalScrolling() {
        viewport.documentHeightPx = 800
        viewport.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
        )
        viewport.layout(0, 0, 300, 200)
        down()
        assertFalse(move(0f, slop * 3))
        viewport.requestDisallowInterceptTouchEvent(true)
        assertTrue(requests.last())
    }
}

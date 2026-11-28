package dev.deepseek.mobile

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.min

/**
 * Reserve the document's full scroll extent, but give Chromium only one screen of tiles. A
 * document-height WebView inside a captured Compose layer can exhaust Chromium's tile budget on
 * high-density phones and alternate between a complete reply and an empty frame.
 */
internal class MathDocumentViewport(context: Context, val browser: MathDocumentView) :
    FrameLayout(context) {
    var documentHeightPx = 0
    private val location = IntArray(2)
    private val rootLocation = IntArray(2)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    private enum class DragAxis {
        NONE,
        PENDING,
        HORIZONTAL,
        VERTICAL,
    }

    private var dragAxis = DragAxis.NONE
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private val boundedPreview: Boolean
        get() = documentHeightPx > height + 2

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        syncViewport()
        true
    }

    init {
        clipChildren = true
        clipToPadding = true
        isSaveEnabled = false
        addView(browser)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        finishGesture()
        viewTreeObserver.removeOnPreDrawListener(preDraw)
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val screen = rootView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        browser.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(min(height, screen).coerceAtLeast(1), MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        browser.layout(0, 0, browser.measuredWidth, browser.measuredHeight)
        syncViewport()
    }

    private fun syncViewport() {
        if (
            height == 0 ||
                browser.height == 0 ||
                boundedPreview ||
                dragAxis == DragAxis.HORIZONTAL ||
                browser.selecting
        )
            return
        getLocationOnScreen(location)
        rootView.getLocationOnScreen(rootLocation)
        val start =
            (rootLocation[1] - location[1]).coerceIn(0, (height - browser.height).coerceAtLeast(0))
        if (browser.translationY != start.toFloat()) browser.translationY = start.toFloat()
        if (!browser.selecting && browser.scrollY != start) browser.scrollTo(0, start)
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        super.requestDisallowInterceptTouchEvent(
            dragAxis == DragAxis.HORIZONTAL ||
                (disallowIntercept && (boundedPreview || browser.selecting)),
        )
    }

    // Observe in Compose's Initial pass, before its vertical scroller can cancel the WebView.
    // Waiting for onInterceptTouchEvent is too late: AndroidView moves normally arrive in Final.
    fun observeGesture(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                pointerId = event.getPointerId(0)
                dragAxis =
                    if (boundedPreview || browser.selecting) DragAxis.NONE else DragAxis.PENDING
            }
            MotionEvent.ACTION_MOVE -> {
                if (
                    dragAxis != DragAxis.PENDING ||
                        event.pointerCount != 1 ||
                        event.getPointerId(0) != pointerId
                )
                    return
                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (maxOf(dx, dy) <= slop) return
                dragAxis = if (dx > dy) DragAxis.HORIZONTAL else DragAxis.VERTICAL
                if (dragAxis == DragAxis.HORIZONTAL) super.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (dragAxis == DragAxis.PENDING) dragAxis = DragAxis.NONE
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        try {
            super.dispatchTouchEvent(event)
        } finally {
            if (
                event.actionMasked == MotionEvent.ACTION_UP ||
                    event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                finishGesture()
            }
        }

    private fun finishGesture() {
        dragAxis = DragAxis.NONE
        pointerId = MotionEvent.INVALID_POINTER_ID
        super.requestDisallowInterceptTouchEvent(false)
        // ViewGroup may have already cleared its own flag on UP/CANCEL; explicitly release
        // the interop parent as well, including a view detached halfway through a gesture.
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (boundedPreview || browser.selecting) return false
        return dragAxis == DragAxis.VERTICAL
    }

    // Vertical drags scroll the conversation. Links, selection and horizontal code/table
    // gestures stay in the browser; bounded previews retain their own vertical scrolling.
    override fun onTouchEvent(event: MotionEvent): Boolean = false
}

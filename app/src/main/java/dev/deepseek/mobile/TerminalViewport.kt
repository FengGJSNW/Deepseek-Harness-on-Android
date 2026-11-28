package dev.deepseek.mobile

import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import kotlin.math.roundToInt

/**
 * Chromium draws into the activity window, outside the display lists sampled by the glass. The
 * Compose slot still owns layout, tab visibility and the lifetime of this single WebView.
 */
@Composable
internal fun TerminalViewport(
    modifier: Modifier,
    active: Boolean,
    fullscreen: Boolean,
    factory: () -> WebView,
    release: (WebView) -> Unit,
) {
    val owner = LocalView.current.rootView.findViewById<FrameLayout>(android.R.id.content)
    val live by rememberUpdatedState(active)
    val expanded by rememberUpdatedState(fullscreen)
    val slot = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Box(modifier.onGloballyPositioned { slot[0] = it })
    DisposableEffect(owner) {
        val web = factory()
        web.visibility = View.INVISIBLE
        val params = FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.LEFT)
        owner.addView(web, params)
        val origin = IntArray(2)
        val clip = Rect()
        fun sync() {
            val where = slot[0]
            if (!live || where == null || !where.isAttached) {
                if (web.visibility == View.VISIBLE) {
                    web.clearFocus()
                    web.visibility = View.INVISIBLE
                }
                return
            }
            owner.getLocationInWindow(origin)
            val pos = where.positionInWindow()
            val insets =
                owner.rootWindowInsets?.getInsets(
                    WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or
                        WindowInsets.Type.ime(),
                )
            val left = if (expanded) (insets?.left ?: 0) else pos.x.roundToInt() - origin[0]
            val top = if (expanded) (insets?.top ?: 0) else pos.y.roundToInt() - origin[1]
            val width =
                if (expanded) owner.width - left - (insets?.right ?: 0) else where.size.width
            val height =
                if (expanded) owner.height - top - (insets?.bottom ?: 0) else where.size.height
            if (width <= 0 || height <= 0) return
            if (
                params.width != width ||
                    params.height != height ||
                    params.leftMargin != left ||
                    params.topMargin != top
            ) {
                params.width = width
                params.height = height
                params.leftMargin = left
                params.topMargin = top
                web.layoutParams = params
            }
            clip.set(
                maxOf(0, -left),
                maxOf(0, -top),
                minOf(width, owner.width - left),
                minOf(height, owner.height - top),
            )
            if (web.clipBounds != clip) web.clipBounds = clip
            if (web.visibility != View.VISIBLE) web.visibility = View.VISIBLE
        }
        val listener = ViewTreeObserver.OnPreDrawListener {
            sync()
            true
        }
        owner.viewTreeObserver.addOnPreDrawListener(listener)
        onDispose {
            owner.viewTreeObserver.removeOnPreDrawListener(listener)
            owner.removeView(web)
            release(web)
        }
    }
}

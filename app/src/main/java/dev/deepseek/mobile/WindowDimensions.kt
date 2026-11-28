package dev.deepseek.mobile

import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize

/** Keep dialogs on their host window dimensions; never recursively size a dialog from itself. */
internal val LocalDshaWindowSize = compositionLocalOf<IntSize?> { null }

@Composable
internal fun currentAppWindowPixels(): IntSize {
    LocalDshaWindowSize.current?.let {
        return it
    }
    val measured = LocalWindowInfo.current.containerSize
    if (measured.width > 0 && measured.height > 0) return measured
    // Initial composition can precede the first layout. Observe configuration for resize/rotation.
    LocalConfiguration.current
    val bounds =
        LocalContext.current.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
    return IntSize(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1))
}

@Composable
internal fun appWindowSize(): DpSize {
    val size = currentAppWindowPixels()
    return with(LocalDensity.current) { DpSize(size.width.toDp(), size.height.toDp()) }
}

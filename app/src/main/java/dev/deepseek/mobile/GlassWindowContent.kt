package dev.deepseek.mobile

import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalView

// A physical window boundary, not a composable parent/child relationship. A child popup
// inherits the activity and any parent menus, but can never include its own render node.
internal val LocalGlassWindows = staticCompositionLocalOf<List<ChatBackdrop>> { emptyList() }

@Composable
internal fun GlassWindowContent(content: @Composable () -> Unit) {
    val windowSize = currentAppWindowPixels()
    val parent = LocalGlassWindows.current
    val owner = LocalView.current
    val layer = rememberGraphicsLayer()
    val source = remember(owner, layer) { ChatBackdrop(layer, owner) }
    val stack = remember(parent, source) { parent + source }
    // Keep the window display-list node stable when a popup starts/stops reading it.
    // Inserting/removing a graphics layer at that moment invalidates the entire source tree.
    val capture = Modifier.onPlaced { source.viewport = it }.chatBackdrop(source)
    Box(capture.dismissPrismSelectionOnTap(), propagateMinConstraints = true) {
        CompositionLocalProvider(
            LocalGlassWindows provides stack,
            LocalDshaWindowSize provides windowSize,
        ) {
            content()
            PrismTextSelectionHost()
        }
    }
}

@Composable
internal fun rememberBackdropFrames(inputs: List<ChatBackdrop>, pane: View): IntState {
    val frame = remember { mutableIntStateOf(0) }
    DisposableEffect(inputs, pane) {
        val external = inputs.filter {
            it.hostView != null && it.hostView.rootView !== pane.rootView
        }
        // A child offset/graphicsLayer can move without re-recording the outer display list.
        // Observe actual draws of *lower* windows. Drawing this popup cannot wake its source.
        val hosts = external.mapNotNull { it.hostView?.viewTreeObserver }.distinct()
        val listener = ViewTreeObserver.OnDrawListener {
            Snapshot.withoutReadObservation { frame.intValue++ }
        }
        external.forEach { it.windowReaders++ }
        hosts.forEach { it.addOnDrawListener(listener) }
        onDispose {
            hosts.filter { it.isAlive }.forEach { it.removeOnDrawListener(listener) }
            external.forEach { it.windowReaders-- }
        }
    }
    return frame
}

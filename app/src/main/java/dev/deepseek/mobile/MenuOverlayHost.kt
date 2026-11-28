package dev.deepseek.mobile

import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

internal class MenuOverlayRegistry(val root: View) {
    val entries = mutableStateListOf<MenuOverlayEntry>()
}

internal class MenuOverlayEntry(val draw: @Composable () -> Unit)

internal val LocalMenuOverlay = staticCompositionLocalOf<MenuOverlayRegistry?> { null }

/** Menus and their returning controls share one Android render transaction. */
@Composable
internal fun MenuOverlayHost(content: @Composable () -> Unit) {
    val root = LocalView.current.rootView
    val registry = remember(root) { MenuOverlayRegistry(root) }
    CompositionLocalProvider(LocalMenuOverlay provides registry) {
        Box(Modifier.fillMaxSize()) {
            content()
            registry.entries.forEach { entry -> key(entry) { entry.draw() } }
        }
    }
}

@Composable
internal fun MenuPopup(
    popupPositionProvider: PopupPositionProvider,
    onDismissRequest: () -> Unit,
    properties: PopupProperties,
    content: @Composable () -> Unit,
) {
    val registry = LocalMenuOverlay.current?.takeIf { it.root === LocalView.current.rootView }
    if (registry == null) {
        Popup(popupPositionProvider, onDismissRequest, properties, content)
        return
    }
    val context = currentCompositionLocalContext
    val render by
        rememberUpdatedState<@Composable () -> Unit> {
            CompositionLocalProvider(context, content = content)
        }
    val entry = remember { MenuOverlayEntry { render() } }
    DisposableEffect(registry, entry) {
        registry.entries.add(entry)
        onDispose { registry.entries.remove(entry) }
    }
}

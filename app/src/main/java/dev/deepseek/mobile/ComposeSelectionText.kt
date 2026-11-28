@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.deepseek.mobile

import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.LocalSelectionRegistrar
import androidx.compose.foundation.text.selection.SelectionRegistrarImpl
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString

internal class MarkdownSelectedRange {
    var canRead: () -> Boolean = { false }
    var read: () -> AnnotatedString? = { null }
}

/**
 * Isolated adapter for the pinned Foundation 1.9.2 selection registrar. Its new clipboard path
 * drops StringAnnotations before LocalClipboard receives them, losing message roles and Markdown
 * structure. Read only the selected ranges before that conversion; leave gestures and handles to
 * Compose. ComposerMarkdownTest exercises this bridge on Android when Compose is upgraded.
 */
@Composable
internal fun BindMarkdownSelectedRange(
    range: MarkdownSelectedRange,
    coordinates: () -> LayoutCoordinates?,
) {
    val registrar = LocalSelectionRegistrar.current as? SelectionRegistrarImpl
    DisposableEffect(range, registrar) {
        range.canRead = { registrar != null && registrar.subselections.isNotEmpty() }
        range.read = {
            val layout = coordinates()?.takeIf { it.isAttached }
            if (registrar == null || layout == null || registrar.subselections.isEmpty()) null
            else
                buildAnnotatedString {
                    for (selectable in registrar.sort(layout)) {
                        val selected = registrar.subselections[selectable.selectableId] ?: continue
                        val text = selectable.getText()
                        val start =
                            minOf(selected.start.offset, selected.end.offset)
                                .coerceIn(0, text.length)
                        val end =
                            maxOf(selected.start.offset, selected.end.offset)
                                .coerceIn(start, text.length)
                        if (start == end) continue
                        if (length > 0) append('\n')
                        append(text, start, end)
                    }
                }
        }
        onDispose {
            range.canRead = { false }
            range.read = { null }
        }
    }
}

internal fun Modifier.markdownContextActions(
    range: MarkdownSelectedRange,
    copy: (AnnotatedString, SelectionCopyFormat) -> Unit,
    clearSelection: () -> Unit,
    continuous: (() -> Unit)?,
): Modifier = appendTextContextMenuComponents {
    if (range.canRead()) {
        for ((format, label) in
            listOf(
                SelectionCopyFormat.TEXT to "复制文本",
                SelectionCopyFormat.MARKDOWN to "复制 Markdown",
                SelectionCopyFormat.JSON to "复制 JSON",
            )) {
            item(format, label) {
                val text = range.read()
                if (text != null && text.isNotEmpty()) copy(text, format)
                close()
                clearSelection()
            }
        }
        if (continuous != null)
            item("dsha.continuous-selection", "连续选择") {
                close()
                clearSelection()
                continuous()
            }
    }
}
    .filterTextContextMenuComponents {
        it.key != TextContextMenuKeys.CopyKey || !range.canRead()
    }

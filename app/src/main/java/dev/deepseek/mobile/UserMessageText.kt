package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.ln

internal const val UserMessageCollapseThreshold = 15

internal fun userMessagePreviewLines(totalLines: Int): Int =
    if (totalLines <= UserMessageCollapseThreshold) totalLines.coerceAtLeast(1)
    else 10 + ln(totalLines.toDouble() + 1.0).toInt()

/** Presentation only: retain the original text for selection, storage and message actions. */
@Composable
internal fun UserMessageText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    actionColor: Color = WhaleBlue,
    style: TextStyle = LocalTextStyle.current,
    onExpand: () -> Unit = {},
) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    // The single-entry cache follows text, available width, font resolver and font scale.
    // Only composed messages are measured; expanding never triggers a disk/history scan.
    val measurer = rememberTextMeasurer(cacheSize = 1)
    BoxWithConstraints(modifier) {
        val totalLines =
            measurer
                .measure(
                    text = text,
                    style = style,
                    constraints = Constraints(maxWidth = constraints.maxWidth),
                )
                .lineCount
        val collapsible = totalLines > UserMessageCollapseThreshold
        val previewLines = userMessagePreviewLines(totalLines)
        Column {
            // Discard old selection handles when the visible range changes.
            key(expanded) {
                MarkdownSelectionContainer(Modifier) {
                    Text(
                        selectionAnnotatedText(
                            androidx.compose.ui.text.AnnotatedString(text),
                            "user",
                        ),
                        Modifier.testTag("user-message-text"),
                        color = color,
                        style = style,
                        maxLines = if (expanded || !collapsible) Int.MAX_VALUE else previewLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (collapsible) {
                DshaTextButton(
                    onClick = {
                        if (!expanded) onExpand()
                        expanded = !expanded
                    },
                    modifier =
                        Modifier.testTag("user-message-toggle").semantics {
                            stateDescription = if (expanded) "已展开" else "已折叠"
                        },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    DshaButtonLabel(if (expanded) "收起" else "展开全文", color = actionColor)
                    Icon(
                        AppIcons.ExpandMore,
                        null,
                        Modifier.padding(start = 4.dp).size(16.dp).graphicsLayer {
                            rotationZ = if (expanded) 180f else 0f
                        },
                        tint = actionColor,
                    )
                }
            }
        }
    }
}

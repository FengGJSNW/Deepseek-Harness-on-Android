package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** FlClash options expose an unframed value; only that value opens its liquid menu. */
@Composable
internal fun SettingsChoice(
    icon: ImageVector,
    title: String,
    detail: String,
    placement: MenuPlacement = MenuPlacement.BelowControl,
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    DshaInteractiveRow(
        icon,
        title,
        "",
        tint = colors.onSurfaceVariant,
        trailing = {
            LiquidMenuAnchor(
                expanded,
                { expanded = false },
                toggleAnchor = true,
                bare = true,
                placement = placement,
                menuTitle = title,
                // Let the row scroll until the button recognizes a completed tap.
                onOpen = { expanded = true },
                anchor = {
                    // The selected setting may update immediately, but the frozen menu glyph
                    // still belongs to the opening label. Swap text after the owner handoff.
                    val label = rememberMenuAnchorValue(detail)
                    Row {
                        DshaTextButton(
                            { expanded = true },
                            Modifier.testTag("choice-$title")
                                .semantics { contentDescription = title + "：" + label }
                                .widthIn(
                                    max = appWindowSize().width * .42f,
                                ),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        ) {
                            Text(
                                label.ifBlank { "选择" },
                                Modifier.weight(1f, fill = false),
                                style = PrismTypography.body,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                AppIcons.ExpandMore,
                                null,
                                Modifier.padding(start = 6.dp).size(17.dp),
                            )
                        }
                    }
                },
            ) {
                content { expanded = false }
            }
        },
        rowClickable = false,
        onClick = {},
    )
}

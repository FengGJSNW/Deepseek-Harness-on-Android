package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** Keep white outgoing text above 4.5:1 even with a light custom accent. */
internal fun outgoingBubbleColor(accent: Color): Color {
    var fill = accent
    while (fill.luminance() > .183f) fill = Color.Black.copy(alpha = .05f).compositeOver(fill)
    return fill
}

@Composable
internal fun ChatHeaderIcon(label: String, icon: ImageVector, action: () -> Unit) {
    DshaIconButton(label, action, size = 52.dp, glass = true) {
        Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun ChatGlassButton(text: String, action: () -> Unit) {
    DshaGlassGroup {
        DshaTextButton(action) {
            DshaButtonLabel(
                text,
                style = PrismTypography.callout,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
internal fun ChatGlassAction(icon: ImageVector, title: String, onClick: () -> Unit) {
    GlassMenuRow(
        icon,
        title,
        tint = MaterialTheme.colorScheme.onSurface,
        iconBeforeText = true,
        onClick = onClick,
    )
}

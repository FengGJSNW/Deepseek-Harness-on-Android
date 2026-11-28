package dev.deepseek.mobile

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

internal fun incomingChatBubbleColor(colors: ColorScheme): Color =
    if (colors.background.luminance() < .5f) Color(0xFF303136) else Color(0xFFEAEBEF)

package dev.deepseek.mobile

import androidx.compose.ui.graphics.Color

/** Independent material controls. A frosted pane never reads the liquid transparency preference. */
internal data class GlassMaterial(val tint: Color, val blur: Float)

internal fun glassMaterial(
    liquid: Boolean,
    transparency: Float,
    gaussianBlur: Float,
    tint: Color,
    finish: GlassFinish,
): GlassMaterial {
    if (!liquid)
        return GlassMaterial(tint, gaussianBlur.takeIf { it.isFinite() }?.coerceIn(0f, 24f) ?: 16f)
    val clarity = transparency.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: .45f
    val frost = 1f - clarity
    // Even at the frosted end the underlying colors remain visible. At the clear end,
    // a small veil preserves label contrast without erasing the refracted edge.
    val opacity = if (finish == GlassFinish.Tinted) tint.alpha else .08f + .56f * frost
    return GlassMaterial(tint.copy(alpha = opacity), .65f + 13.35f * frost * frost)
}

package dev.deepseek.mobile

import android.content.Context
import android.graphics.RuntimeShader
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ShaderBrush

/**
 * HyperCeiler background-only shader adapter; all palette/optical constants are upstream values.
 */
@RequiresApi(33)
internal class HyperCeilerRenderer(context: Context) {
    val shader =
        RuntimeShader(
            context.resources.openRawResource(R.raw.hyperceiler_bg).bufferedReader().use {
                it.readText()
            },
        )
    val brush = ShaderBrush(shader)

    private var palette: HyperCeilerPalette.BgEffectData? = null
    private var lastWidth = Float.NaN
    private var lastHeight = Float.NaN
    private var lastArea = Float.NaN

    fun update(width: Float, height: Float, area: Float, moved: Float, clock: HyperCeilerClock) {
        val data = clock.data
        // Geometry stays fixed between layout changes; scroll only affects translation.
        if (lastWidth != width || lastHeight != height || lastArea != area) {
            val fieldWidth = minOf(width, area)
            shader.setFloatUniform("uResolution", width, height)
            shader.setFloatUniform(
                "uBound",
                (width - fieldWidth) / (2 * width),
                1f - area / height,
                fieldWidth / width,
                area / height,
            )
            lastWidth = width
            lastHeight = height
            lastArea = area
        }
        shader.setFloatUniform("uTranslateY", data.uTranslateY + moved / height)
        shader.setFloatUniform("uAnimTime", clock.animationTime)
        shader.setFloatUniform("uColors", clock.colors)
        // Palette constants are initialized once; theme/device changes replace data.
        if (palette !== data) {
            shader.setFloatUniform("uPoints", data.uPoints)
            shader.setFloatUniform("uAlphaMulti", data.uAlphaMulti)
            shader.setFloatUniform("uNoiseScale", data.uNoiseScale)
            shader.setFloatUniform("uPointOffset", data.uPointOffset)
            shader.setFloatUniform("uPointRadiusMulti", data.uPointRadiusMulti)
            shader.setFloatUniform("uSaturateOffset", data.uSaturateOffset)
            shader.setFloatUniform("uLightOffset", data.uLightOffset)
            shader.setFloatUniform("uAlphaOffset", data.uAlphaOffset)
            shader.setFloatUniform("uShadowColorMulti", data.uShadowColorMulti)
            shader.setFloatUniform("uShadowColorOffset", data.uShadowColorOffset)
            shader.setFloatUniform("uShadowNoiseScale", data.uShadowNoiseScale)
            shader.setFloatUniform("uShadowOffset", data.uShadowOffset)
            palette = data
        }
    }
}

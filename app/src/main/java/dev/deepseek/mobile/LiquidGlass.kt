package dev.deepseek.mobile

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

internal data class GlassGoo(
    val platter: androidx.compose.ui.geometry.Rect,
    val radius: Float,
    val droplet: androidx.compose.ui.geometry.Rect?,
    val blend: Float,
    val density: Float,
    val bounds: androidx.compose.ui.geometry.Rect? = null,
    val material: Float = 1f,
)

internal enum class GlassFinish(val blur: Float, val haze: Float, val saturation: Float) {
    Regular(2.5f, .35f, 1.12f),
    Pill(15.6f, .72f, 1.16f),
    Menu(12f, 1f, 1.16f),
    Tinted(2.5f, .35f, 1.08f),
}

internal val LocalGlassBackdrop = staticCompositionLocalOf<ChatBackdrop?> { null }
internal val LocalGlassBackdropMotion = staticCompositionLocalOf<State<Float>?> { null }
// Popups sample the windows below their own surface, in paint order.
internal val LocalGlassBackdropOverlays =
    staticCompositionLocalOf<List<ChatBackdrop>> { emptyList() }

/** A small live display-list sample, refracted on the GPU; never captures a bitmap. */
@Composable
internal fun LiquidGlass(
    modifier: Modifier,
    source: ChatBackdrop? = LocalGlassBackdrop.current,
    corner: Float = 24f,
    tint: Color = MaterialTheme.colorScheme.surface.copy(alpha = .55f),
    finish: GlassFinish = GlassFinish.Regular,
    shape: Shape = ContinuousShape(corner.dp),
    cornerProvider: (() -> Float)? = null,
    backdropMotion: State<Float>? = LocalGlassBackdropMotion.current,
    goo: GlassGoo? = null,
) {
    val owner = LocalView.current
    val inkCapture = LocalGlassInkCapture.current
    val hidden = LocalHideGlassPane.current
    val refract = ExperienceSettings.liquidGlassEnabled
    val material =
        glassMaterial(
            refract,
            ExperienceSettings.glassTransparency,
            ExperienceSettings.gaussianGlassBlur,
            tint,
            finish,
        )
    val surfaceTint = material.tint
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val edge =
        glassEdgeStyle(GlassFinish.Regular, dark)
            .toward(
                glassEdgeStyle(finish, dark),
                goo?.material ?: 1f,
            )
    val overlays = LocalGlassBackdropOverlays.current
    val inputs = remember(source, overlays) { (listOfNotNull(source) + overlays).distinct() }
    val hostFrames = rememberBackdropFrames(inputs, owner)
    var position by remember { mutableStateOf(Offset.Zero) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var sameRoot by remember { mutableStateOf(false) }
    val layer = rememberGraphicsLayer()
    val motion = LocalGlassPress.current
    val lens = remember {
        if (Build.VERSION.SDK_INT >= 33) runCatching { GlassLens() }.getOrNull() else null
    }
    // Keep the pane nodes alive through popup handoff and restoration.
    val inkFilter = Modifier.drawWithContent {
        if (!hidden && inkCapture?.recording != true) drawContent()
    }
    Box(
        inkFilter
            .shadow(
                if (refract && goo == null) 1.25.dp else 0.dp,
                shape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = .045f),
                spotColor = Color.Black.copy(alpha = .07f),
            )
            .then(modifier)
            .then(
                if (source != null)
                    Modifier.onGloballyPositioned {
                        coordinates = it
                        sameRoot =
                            source.viewport
                                ?.takeIf { root -> root.isAttached }
                                ?.findRootCoordinates() === it.findRootCoordinates()
                        if (sameRoot) position = source.positionOf(it)
                    }
                else Modifier,
            )
            .drawWithCache {
                val currentCorner = cornerProvider?.invoke() ?: corner
                val currentShape =
                    if (cornerProvider == null) shape else ContinuousShape(currentCorner.dp)
                val outline = currentShape.createOutline(size, layoutDirection, this)
                val panePath =
                    Path().apply {
                        when (outline) {
                            is Outline.Generic -> addPath(outline.path)
                            is Outline.Rounded -> addRoundRect(outline.roundRect)
                            is Outline.Rectangle -> addRect(outline.rect)
                        }
                    }
                val gaussianRim =
                    Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = .10f),
                            Color.White.copy(alpha = .025f),
                            Color.Black.copy(alpha = .035f),
                        ),
                    )
                val menuRim = glassMenuRim(size, currentCorner.dp.toPx(), dark, goo?.material ?: 1f)
                // Gaussian blur needs a complete halo; a cropped kernel repeats edge glyphs.
                val blur = material.blur
                val halo = maxOf(20f, blur * 3f + 2f)
                val gutter = ceil(halo.dp.toPx())
                val frosted =
                    if (blur > .01f) BlurEffect(blur.dp.toPx(), blur.dp.toPx(), TileMode.Clamp)
                    else null
                val sampleSize =
                    IntSize(
                        ceil(size.width + gutter * 2).toInt().coerceAtLeast(1),
                        ceil(size.height + gutter * 2).toInt().coerceAtLeast(1),
                    )
                val radius = currentCorner.dp.toPx()
                onDrawBehind {
                    var opticalEdge = false
                    val sampleable = inputs.filter { it.canSampleFrom(coordinates) }
                    if (
                        source != null &&
                            source in sampleable &&
                            (sameRoot || source.hostView != null) &&
                            Build.VERSION.SDK_INT >= 31 &&
                            drawContext.canvas.nativeCanvas.isHardwareAccelerated
                    ) {
                        // A RenderEffect can cache its input even when a nested display
                        // list changes. Observe source recording to invalidate this pane.
                        hostFrames.intValue
                        sampleable.forEach { it.revision }
                        backdropMotion?.value
                        val hasLens = refract && Build.VERSION.SDK_INT >= 33 && lens != null
                        layer.renderEffect =
                            if (refract && Build.VERSION.SDK_INT >= 33 && lens != null) {
                                lens.resize(
                                    size.width,
                                    size.height,
                                    radius,
                                    density,
                                    gutter,
                                    surfaceTint,
                                    finish,
                                    blur = blur,
                                    goo = goo,
                                    dark = dark,
                                    continuous = currentShape is ContinuousShape,
                                )
                                opticalEdge = true
                                lens.effect
                            } else frosted
                        layer.clip = true
                        // The pane moves in paint coordinates. Undo that transform in the
                        // sampled display list so the background stays anchored to the page.
                        val press = motion?.transform()
                        val sx = press?.scaleX ?: 1f
                        val sy = press?.scaleY ?: 1f
                        val shift =
                            (press?.offset ?: Offset.Zero) +
                                Offset(size.width * .5f * (1f - sx), size.height * .5f * (1f - sy))
                        // Each window has its own origin. The current popup is never an input.
                        val offsets = sampleable.map { input ->
                            val moved =
                                coordinates
                                    ?.takeIf { it.isAttached }
                                    ?.let { input.positionInSource(it, owner) } ?: position
                            input.origin - moved - shift
                        }
                        layer.record(size = sampleSize) {
                            drawRect(Color.White)
                            sampleable.forEachIndexed { index, input ->
                                val offset = offsets[index]
                                translate(gutter + offset.x / sx, gutter + offset.y / sy) {
                                    scale(1f / sx, 1f / sy, Offset.Zero) { drawLayer(input.layer) }
                                }
                            }
                        }
                        // Sampling includes overscan; both optical modes must respect the pane.
                        // Popup callers supply their live merged contour as this same shape.
                        clipPath(panePath) { translate(-gutter, -gutter) { drawLayer(layer) } }
                        if (!hasLens) drawOutline(outline, surfaceTint)
                    } else {
                        drawOutline(outline, surfaceTint)
                    }
                    if (refract) {
                        if (!opticalEdge) drawGlassFallbackEdge(outline, panePath, edge)
                        if (finish == GlassFinish.Menu)
                            drawGlassOuterRim(outline, panePath, menuRim, .67.dp.toPx())
                    } else drawOutline(outline, gaussianRim, style = Stroke(.6.dp.toPx()))
                }
            },
    )
}

/** Menu-only outer line; regular button edges belong to the backdrop-dependent optical pass. */
internal fun DrawScope.drawGlassOuterRim(outline: Outline, pane: Path, color: Brush, width: Float) {
    clipPath(pane, ClipOp.Difference) { drawOutline(outline, color, style = Stroke(width * 2f)) }
}

@RequiresApi(33)
internal class GlassLens {
    private val shader = android.graphics.RuntimeShader(GlassLensSource)
    lateinit var androidEffect: android.graphics.RenderEffect
        private set

    lateinit var effect: RenderEffect
        private set

    private var lastWidth = -1f
    private var lastHeight = -1f
    private var lastCorner = -1f
    private var lastDensity = -1f
    private var lastGutter = -1f
    private var lastTint = Color.Unspecified
    private var lastFinish: GlassFinish? = null
    private var lastBlur = -1f
    private var lastGoo: GlassGoo? = null
    private var lastDark = false
    private var lastContinuous = false

    fun resize(
        width: Float,
        height: Float,
        corner: Float,
        density: Float = 1f,
        gutter: Float = 0f,
        tint: Color = Color(0x8AFDFDFD),
        finish: GlassFinish = GlassFinish.Regular,
        blur: Float = 0f,
        goo: GlassGoo? = null,
        dark: Boolean = false,
        continuous: Boolean = false,
    ) {
        if (
            lastWidth == width &&
                lastHeight == height &&
                lastCorner == corner &&
                lastDensity == density &&
                lastGutter == gutter &&
                lastTint == tint &&
                lastFinish == finish &&
                lastBlur == blur &&
                lastGoo == goo &&
                lastDark == dark &&
                lastContinuous == continuous
        )
            return
        val edge =
            glassEdgeStyle(GlassFinish.Regular, dark)
                .toward(
                    glassEdgeStyle(finish, dark),
                    goo?.material ?: 1f,
                )
        shader.setFloatUniform("rimLight", edge.light, edge.width, edge.tail, edge.focus)
        shader.setFloatUniform("rimAdded", edge.added)
        shader.setFloatUniform("hairline", edge.hairline, edge.side)
        shader.setColorUniform("tint", tint.toArgb())
        val sourceSaturation = GlassFinish.Regular.saturation
        shader.setFloatUniform(
            "saturation",
            sourceSaturation + (finish.saturation - sourceSaturation) * (goo?.material ?: 1f),
        )
        val a = goo?.platter
        val b = goo?.droplet
        val px = goo?.density ?: 1f
        val bounds = goo?.bounds
        val shoulder = glassCornerShoulder(Size(width, height), corner, continuous)
        with(shader) {
            setFloatUniform("corner", corner.coerceIn(0f, minOf(width, height) / 2))
            setFloatUniform("density", density)
            setFloatUniform("gutter", gutter)
            setFloatUniform("hasGoo", if (goo == null) 0f else 1f)
            setFloatUniform(
                "cornerShoulder",
                shoulder[0],
                shoulder[1],
                shoulder[2],
                shoulder[3],
            )
            setFloatUniform("cornerSpan", shoulder[4])
            setFloatUniform(
                "lensBounds",
                (bounds?.left ?: 0f) * px,
                (bounds?.top ?: 0f) * px,
                bounds?.let { it.right * px } ?: width,
                bounds?.let { it.bottom * px } ?: height,
            )
            setFloatUniform(
                "platter",
                (a?.left ?: 0f) * px,
                (a?.top ?: 0f) * px,
                (a?.right ?: width) * px,
                (a?.bottom ?: height) * px,
            )
            setFloatUniform(
                "drop",
                (b?.left ?: 0f) * px,
                (b?.top ?: 0f) * px,
                (b?.right ?: 0f) * px,
                (b?.bottom ?: 0f) * px,
            )
            setFloatUniform("gooRadius", (goo?.radius ?: corner) * px)
            setFloatUniform("gooBlend", if (b == null) 0f else goo.blend * px)
        }
        // RenderEffect snapshots the builder: uniforms MUST be set before construction.
        val optics = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "backdrop")
        // The caller derives liquid scattering from clarity; Gaussian mode bypasses this lens.
        val litGlass =
            if (blur <= .01f) optics
            else {
                val frost =
                    android.graphics.RenderEffect.createBlurEffect(
                        blur * density,
                        blur * density,
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                android.graphics.RenderEffect.createChainEffect(optics, frost)
            }
        // The hairline is shaded from the processed glass in the same optical pass.
        // An unfiltered backdrop overlay would expose a sharp strip around the contour.
        androidEffect = litGlass
        effect = androidEffect.asComposeRenderEffect()
        lastWidth = width
        lastHeight = height
        lastCorner = corner
        lastDensity = density
        lastGutter = gutter
        lastTint = tint
        lastFinish = finish
        lastBlur = blur
        lastGoo = goo
        lastDark = dark
        lastContinuous = continuous
    }
}

// DSHA optics with prism_ui's normal-based light band (GPL-3.0, commit 63450c0).
internal const val GlassLensSource =
    GlassGeometrySource +
        """
uniform shader backdrop;
uniform float saturation;
uniform float4 rimLight;
uniform float rimAdded;
uniform float2 hairline;
layout(color) uniform half4 tint;
half4 main(float2 p) {
    float2 halfSize = (lensBounds.zw - lensBounds.xy) * 0.5;
    float inset;
    float edge;
    float2 normal;
    float coverage;
    glassGeometry(p - gutter, inset, edge, normal, coverage);
    if (coverage <= 0.0) return half4(0.0);
    float bevel = min(8.0 * density, min(halfSize.x, halfSize.y) * 0.48);
    float rise = clamp(1.0 - inset / max(bevel, 0.001), 0.0, 1.0);
    float bend = 1.0 - sqrt(max(0.0, 1.0 - rise * rise));
    float depth = min(15.0 * density, min(halfSize.x, halfSize.y) * 0.8);
    float2 uv = p - normal * bend * depth;
    // Only the curved rim displaces the image; the flat center remains unscaled.
    half4 color = backdrop.eval(uv);
    float chroma = max(max(color.r, color.g), color.b) - min(min(color.r, color.g), color.b);
    float2 dispersion = normal * bend * density * 0.38 * smoothstep(0.08, 0.3, chroma);
    color.r = backdrop.eval(uv - dispersion).r;
    color.b = backdrop.eval(uv + dispersion).b;
    half luma = dot(color.rgb, half3(0.2126, 0.7152, 0.0722));
    color.rgb = clamp(mix(half3(luma), color.rgb, saturation), 0.0, 1.0);
    color.rgb = mix(color.rgb, tint.rgb, tint.a);
    float rise2 = normal.y * normal.y;
    float rise4 = rise2 * rise2;
    float rise16 = rise4 * rise4 * rise4 * rise4;
    float facing = mix(rise2, 0.5 * rise2 * abs(normal.y) * (1.0 + rise16), rimLight.w);
    float within = max(edge / density - 0.67, 0.0);
    float band = clamp(1.0 - within / max(rimLight.y, 0.001), 0.0, 1.0);
    float tail = clamp(1.0 - max(inset / density - 0.67, 0.0) / 4.5, 0.0, 1.0);
    float shine = min(rimLight.x * facing * mix(band, tail, rimLight.z), 1.0);
    color.rgb += (half3(1.0) - (1.0 - rimAdded) * color.rgb) * shine;
    // prism_ui's directional darkening, applied to processed glass. Its source capture
    // is already frosted; sampling our original backdrop here creates a see-through seam.
    // Shade RGB only and apply geometric coverage exactly once at the end.
    color.rgb = clamp(color.rgb, 0.0, 1.0);
    float line = clamp(0.67 * density - edge + 0.5, 0.0, 1.0);
    float across = abs(normal.x);
    float amount = mix(hairline.x, hairline.y, across * across * across);
    half3 dark = max(color.rgb - 0.298, 0.22 * color.rgb);
    color.rgb = mix(color.rgb, dark, amount * line);
    return half4(color.rgb * coverage, coverage);
}
"""

package dev.deepseek.mobile

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import kotlin.math.*

/** FlClash prism_ui 63450c0: regular/tinted/pill optical edges are not menu outlines. */
internal data class GlassEdgeStyle(
    val light: Float,
    val width: Float = 1.2f,
    val tail: Float = .17f,
    val focus: Float = 1f,
    val added: Float = .38f,
    val hairline: Float,
    val side: Float,
) {
    fun toward(other: GlassEdgeStyle, fraction: Float): GlassEdgeStyle {
        val t = fraction.coerceIn(0f, 1f)
        fun mix(a: Float, b: Float) = a + (b - a) * t
        return GlassEdgeStyle(
            mix(light, other.light),
            mix(width, other.width),
            mix(tail, other.tail),
            mix(focus, other.focus),
            mix(added, other.added),
            mix(hairline, other.hairline),
            mix(side, other.side),
        )
    }
}

internal fun glassEdgeStyle(finish: GlassFinish, dark: Boolean): GlassEdgeStyle =
    when (finish) {
        GlassFinish.Regular -> GlassEdgeStyle(.28f, hairline = if (dark) 0f else .25f, side = .75f)
        GlassFinish.Tinted ->
            GlassEdgeStyle(
                if (dark) .14f else .2f,
                hairline = if (dark) 0f else .34f,
                side = if (dark) .73f else .5f,
            )
        GlassFinish.Pill ->
            GlassEdgeStyle(
                if (dark) .35f else .6f,
                width = 1.3f,
                tail = 0f,
                focus = 0f,
                added = 0f,
                hairline = if (dark) 0f else .35f,
                side = if (dark) 0f else .35f,
            )
        GlassFinish.Menu -> GlassEdgeStyle(0f, hairline = 0f, side = 0f)
    }

/** The same shoulder control points as ContinuousShape, in physical pixels. */
internal fun glassCornerShoulder(size: Size, radius: Float, continuous: Boolean): FloatArray {
    val r = radius.coerceIn(0f, size.minDimension / 2f)
    val smoothing =
        if (!continuous || r == 0f) 0f
        else minOf(.6f, size.minDimension / (2f * r) - 1f).coerceAtLeast(0f)
    if (smoothing <= .001f) return floatArrayOf(0f, 0f, 0f, 0f, 0f)
    val p = (1 + smoothing) * r
    val arc = 90f * (1 - smoothing)
    val beta = Math.toRadians((45 * smoothing).toDouble())
    val distance = r * tan(Math.toRadians((90 - arc).toDouble() / 4)).toFloat()
    val c = distance * cos(beta).toFloat()
    val d = c * tan(beta).toFloat()
    val arcLength = sin(Math.toRadians(arc.toDouble() / 2)).toFloat() * r * sqrt(2f)
    val b = (p - arcLength - c - d) / 3
    return floatArrayOf(2 * b, 3 * b, 3 * b + c, d, p)
}

/** Upstream's non-shader frost approximation, clipped to the actual native outline. */
internal fun DrawScope.drawGlassFallbackEdge(outline: Outline, pane: Path, edge: GlassEdgeStyle) {
    clipPath(pane) {
        if (edge.light > 0f)
            drawOutline(
                outline,
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = edge.light),
                        Color.White.copy(alpha = edge.light * .15f),
                        Color.White.copy(alpha = edge.light * .5f),
                    ),
                ),
                style = Stroke(edge.width.dp.toPx() * 2),
            )
        val opacity = (edge.hairline + edge.side) * .15f
        if (opacity > 0f)
            drawOutline(
                outline,
                Color.Black.copy(alpha = opacity),
                style = Stroke(.67.dp.toPx() * 2),
            )
    }
}

/** Menu-only line: radius-aware horizontal alpha stops, never a fixed grey sweep. */
internal fun glassMenuRim(size: Size, radius: Float, dark: Boolean, reveal: Float): Brush {
    val across =
        (radius.coerceIn(0f, size.minDimension / 2f) / size.width.coerceAtLeast(1f)).coerceAtMost(
            .4f,
        )
    val alpha = if (dark) floatArrayOf(.27f, .1f, .02f) else floatArrayOf(.25f, .15f, .09f)
    fun ink(value: Float) = Color.Black.copy(alpha = value * reveal.coerceIn(0f, 1f))
    return Brush.horizontalGradient(
        0f to ink(alpha[0]),
        across / 4 to ink(alpha[1]),
        across to ink(alpha[2]),
        1 - across to ink(alpha[2]),
        1 - across / 4 to ink(alpha[1]),
        1f to ink(alpha[0]),
    )
}

// Optics retain circular normals, as in FlClash. Coverage and the narrow lighting band follow
// DSHA's own ContinuousShape shoulders; drawing the rounded-box rim instead leaves a seam.
internal const val GlassGeometrySource =
    """
uniform float4 lensBounds;
uniform float corner;
uniform float density;
uniform float gutter;
uniform float hasGoo;
uniform float4 platter;
uniform float4 drop;
uniform float gooRadius;
uniform float gooBlend;
uniform float4 cornerShoulder;
uniform float cornerSpan;
float roundDistance(float2 p, float4 rect, float r) {
    float2 halfSize = (rect.zw - rect.xy) * 0.5;
    r = min(r, min(halfSize.x, halfSize.y));
    float2 q = abs(p - (rect.xy + rect.zw) * 0.5) - halfSize + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}
float gooDistance(float2 p) {
    float a = roundDistance(p, platter, gooRadius);
    if (drop.z <= drop.x || drop.w <= drop.y) return a;
    float b = roundDistance(p, drop, min(drop.z - drop.x, drop.w - drop.y) * 0.5);
    if (gooBlend <= 0.001) return min(a, b);
    float h = clamp(0.5 + 0.5 * (b - a) / gooBlend, 0.0, 1.0);
    return mix(b, a, h) - gooBlend * h * (1.0 - h);
}
float continuousInset(float2 centered, float2 halfSize) {
    float2 v = abs(centered);
    float2 q = float2(v.x - halfSize.x + cornerSpan, halfSize.y - v.y);
    if (q.x <= 0.0 || q.y >= cornerSpan) return min(halfSize.x - v.x, halfSize.y - v.y);
    if (q.x + q.y > cornerSpan) q = float2(cornerSpan - q.y, cornerSpan - q.x);
    float2 end = cornerShoulder.zw;
    if (dot(q - end, end - float2(cornerShoulder.y, 0.0)) >= 0.0) {
        return corner - length(q - float2(cornerSpan - corner, corner));
    }
    float2 k0 = float2(3.0 * cornerShoulder.x, 0.0);
    float2 k1 = float2(3.0 * (cornerShoulder.y - 2.0 * cornerShoulder.x), 0.0);
    float2 k2 = end - float2(3.0 * (cornerShoulder.y - cornerShoulder.x), 0.0);
    float t = clamp(q.x / max(end.x, 0.001), 0.0, 1.0);
    for (int i = 0; i < 5; i++) {
        float2 point = ((k2 * t + k1) * t + k0) * t;
        float2 tangent = (3.0 * k2 * t + 2.0 * k1) * t + k0;
        float2 second = 6.0 * k2 * t + 2.0 * k1;
        t = clamp(t - dot(point - q, tangent) / max(dot(tangent, tangent) + dot(point - q, second), 0.001), 0.0, 1.0);
    }
    float2 point = ((k2 * t + k1) * t + k0) * t;
    float2 tangent = (3.0 * k2 * t + 2.0 * k1) * t + k0;
    return dot(q - point, float2(-tangent.y, tangent.x)) / max(length(tangent), 0.001);
}
void glassGeometry(float2 local, out float inset, out float edge, out float2 normal, out float coverage) {
    float2 halfSize = (lensBounds.zw - lensBounds.xy) * 0.5;
    float2 v = local - lensBounds.xy - halfSize;
    float2 q = abs(v) - (halfSize - corner);
    float distance = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - corner;
    float2 outside = max(q, 0.0);
    normal = length(outside) > 0.001 ? normalize(outside) :
        (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
    normal *= sign(v);
    if (hasGoo > 0.5) {
        distance = gooDistance(local);
        float e = max(0.5, density * 0.25);
        float2 gradient = float2(gooDistance(local + float2(e, 0.0)) - gooDistance(local - float2(e, 0.0)), gooDistance(local + float2(0.0, e)) - gooDistance(local - float2(0.0, e)));
        normal = gradient / max(length(gradient), 0.001);
    }
    inset = max(-distance, 0.0);
    float signedEdge = -distance;
    if (hasGoo < 0.5 && cornerSpan > 0.0 && inset < 5.5 * density + corner * 0.3) {
        signedEdge = continuousInset(v, halfSize);
    }
    edge = max(signedEdge, 0.0);
    // Preserve the signed contour: clamping it first makes every overscan pixel an edge.
    // Half a physical pixel provides AA without growing the pane at higher densities.
    coverage = clamp(signedEdge + 0.5, 0.0, 1.0);
}
"""

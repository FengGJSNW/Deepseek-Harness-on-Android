package dev.deepseek.mobile

import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.roundToInt

@Composable
internal fun GlassAppearanceSettings() {
    val settings = ExperienceSettings
    PrismSlidingSegments(
        listOf(true to "液态玻璃", false to "高斯模糊"),
        settings.liquidGlassEnabled,
        {
            settings.liquidGlassEnabled = it
            settings.save()
        },
        Modifier.testTag("glass-material-mode"),
        optionTag = { if (it) "material-liquid" else "material-gaussian" },
    )
    SettingsSection("材质预览")
    GlassPhotoPreview()
    val liquid = settings.liquidGlassEnabled
    val value = if (liquid) settings.glassTransparency else settings.gaussianGlassBlur
    DshaCard(padding = PaddingValues(16.dp), spacing = 6.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (liquid) "透度" else "模糊度", Modifier.weight(1f), style = PrismTypography.headline)
            Text(
                "${(if (liquid) value * 100 else value / 24 * 100).roundToInt()}%",
                style = PrismTypography.body,
                color = WhaleMuted,
            )
        }
        CleanSlider(
            value,
            { if (liquid) settings.glassTransparency = it else settings.gaussianGlassBlur = it },
            Modifier.fillMaxWidth().testTag(if (liquid) "glass-clarity" else "gaussian-blur"),
            valueRange = if (liquid) 0f..1f else 0f..24f,
            onValueChangeFinished = settings::save,
        )
    }
}

/** A decorative clock uses Compose's infinite-frame policy and retains phase while covered. */
@Composable
internal fun rememberGlassPreviewMovement(): State<Float> {
    val movement = remember { mutableFloatStateOf(0f) }
    var elapsed by remember { mutableLongStateOf(0L) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val ambient = LocalAmbientMotionAllowed.current
    LaunchedEffect(lifecycle, ambient) {
        if (!ambient) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                var last = withInfiniteAnimationFrameNanos { it }
                while (true) withInfiniteAnimationFrameNanos { now ->
                    // Restart the frame baseline on resume, excluding time spent off screen.
                    elapsed = (elapsed + (now - last).coerceAtLeast(0L)) % 14_000_000_000L
                    last = now
                    val fraction = (elapsed % 7_000_000_000L) / 7_000_000_000f
                    val eased = FastOutSlowInEasing.transform(fraction)
                    movement.floatValue = if (elapsed < 7_000_000_000L) eased else 1f - eased
                }
            }
        }
    }
    return movement
}

/** Both controls sample the actual photograph, using exactly the same renderer as app buttons. */
@Composable
private fun GlassPhotoPreview() {
    val owner = LocalView.current
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer, owner) { ChatBackdrop(layer, owner) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val movement = rememberGlassPreviewMovement()
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .aspectRatio(1.72f)
            .testTag("glass-preview")
            .clip(ContinuousShape(24.dp))
            .onPlaced { backdrop.viewport = it },
    ) {
        Image(
            painterResource(R.drawable.glass_preview_rainbow),
            "阳光下的彩虹拱门与草坪",
            Modifier.fillMaxSize().chatBackdrop(backdrop).drawWithContent {
                translate((movement.value - .5f) * size.width * .075f) {
                    scale(1.1f) { this@drawWithContent.drawContent() }
                }
            },
            contentScale = ContentScale.Crop,
        )
        Row(
            Modifier.fillMaxWidth()
                .offset { IntOffset(0, offset.y.roundToInt()) }
                .padding(16.dp)
                .pointerInput(maxHeight) {
                    detectDragGestures { event, delta ->
                        event.consume()
                        offset =
                            Offset(
                                0f,
                                (offset.y + delta.y).coerceIn(
                                    0f,
                                    (maxHeight - 88.dp).toPx().coerceAtLeast(0f),
                                ),
                            )
                    }
                },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreviewGlass(Modifier.size(48.dp).testTag("glass-preview-menu"), backdrop) {
                Icon(AppIcons.Menu, null, Modifier.size(24.dp), tint = Color(0xFF202020))
            }
            PreviewGlass(
                Modifier.weight(1f).height(48.dp).testTag("glass-preview-search"),
                backdrop,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(AppIcons.Search, null, Modifier.size(22.dp), tint = Color(0xFF202020))
                    Text("搜索", color = Color(0xFF303030), style = PrismTypography.body)
                }
            }
        }
    }
}

@Composable
private fun PreviewGlass(
    modifier: Modifier,
    source: ChatBackdrop,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        LiquidGlass(
            Modifier.matchParentSize(),
            source = source,
            corner = 24f,
            tint = Color(0x8AFDFDFD),
            finish = GlassFinish.Regular,
        )
        content()
    }
}

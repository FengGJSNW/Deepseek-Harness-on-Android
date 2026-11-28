package dev.deepseek.mobile

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*

/** Surface roles shared by settings, tools and the proxy dashboard. */
internal object DshaSurface {
    val page = Color(0xFFF2F2F6)
    val card = Color(0xFFFEFDFE)
    val inset = Color(0xFFF0EFF4)
    val muted = Color(0xFF787B89)
    val success = Color(0xFF23865B)
    val danger = Color(0xFFBD4C55)
    val corner = 24.dp
}

internal val LocalDshaCard = staticCompositionLocalOf { false }

@Composable
internal fun DshaCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(18.dp),
    color: Color =
        if (MaterialTheme.colorScheme.surface.luminance() < .5f)
            MaterialTheme.colorScheme.surfaceContainer
        else DshaSurface.card,
    spacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = remember { ContinuousShape(DshaSurface.corner) }
    Column(
        modifier.fillMaxWidth().clip(shape).background(color).padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        CompositionLocalProvider(LocalDshaCard provides true) { content() }
    }
}

internal enum class DshaButtonStyle {
    Filled,
    Tonal,
    Plain,
    Danger,
}

@Composable
internal fun DshaTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit,
) = DshaButton(onClick, modifier, enabled, DshaButtonStyle.Plain, contentPadding, content = content)

/** Visible secondary actions in forms; menu items keep DshaTextButton. */
@Composable
internal fun DshaTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit,
) = DshaButton(onClick, modifier, enabled, DshaButtonStyle.Tonal, contentPadding, content = content)

@Composable
internal fun DshaButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: DshaButtonStyle = DshaButtonStyle.Filled,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 11.dp),
    shape: Shape = ContinuousShape(50.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val haptics = rememberUiHaptics()
    val colors = MaterialTheme.colorScheme
    val inset =
        if (colors.surface.luminance() < .5f) colors.surfaceContainerHigh else DshaSurface.inset
    val fill =
        when (style) {
            DshaButtonStyle.Filled -> WhaleBlue
            DshaButtonStyle.Tonal -> inset
            DshaButtonStyle.Plain -> Color.Transparent
            DshaButtonStyle.Danger -> DshaSurface.danger.copy(alpha = .09f)
        }
    val ink =
        when (style) {
            DshaButtonStyle.Filled -> Color.White
            DshaButtonStyle.Danger -> DshaSurface.danger
            else -> colors.onSurface
        }
    Row(
        modifier
            .heightIn(min = 44.dp)
            .dshaPressFeedback(
                interactions,
                if (enabled) fill else inset,
                shape,
                pressScale = .965f,
            )
            .clickable(
                enabled = enabled,
                interactionSource = interactions,
                indication = null,
                role = Role.Button,
            ) {
                haptics.perform(UiHaptic.Selection)
                onClick()
            }
            .padding(contentPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides
                if (enabled) ink else colors.onSurfaceVariant.copy(alpha = .54f),
        ) {
            ProvideTextStyle(
                MaterialTheme.typography.labelLarge.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            ) {
                content()
            }
        }
    }
}

@Composable
internal fun DshaCardHeader(
    icon: ImageVector,
    title: String,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            title,
            Modifier.weight(1f),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        trailing()
    }
}

@Composable
internal fun <T> DshaSegments(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    optionTag: ((T) -> String)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val inset =
        if (colors.surface.luminance() < .5f) colors.surfaceContainerHigh else DshaSurface.inset
    val haptics = rememberUiHaptics()
    if (options.isEmpty()) return
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val labelStyle = LocalTextStyle.current.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    val minimumWidth =
        with(density) {
            options
                .maxOf { (_, label) ->
                    measurer.measure(label, labelStyle, maxLines = 1, softWrap = false).size.width
                }
                .toDp() + 16.dp
        }
    // Preserve the connected radio group and its enabled state. A narrow group scrolls as
    // one track instead of squeezing each option or changing selection to a drag gesture.
    BoxWithConstraints(modifier.fillMaxWidth().selectableGroup()) {
        val cellWidth =
            if (constraints.hasBoundedWidth) {
                maxOf(minimumWidth, (maxWidth - 3.dp * (options.size - 1)) / options.size)
            } else minimumWidth
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            options.forEachIndexed { i, (value, label) ->
                val chosen = selected == value
                val interactions = remember { MutableInteractionSource() }
                val shape =
                    ContinuousShape(
                        topStart = if (i == 0) 22.dp else 9.dp,
                        bottomStart = if (i == 0) 22.dp else 9.dp,
                        topEnd = if (i == options.lastIndex) 22.dp else 9.dp,
                        bottomEnd = if (i == options.lastIndex) 22.dp else 9.dp,
                    )
                val color by
                    androidx.compose.animation.animateColorAsState(
                        if (chosen) WhaleBlue else inset,
                        tween(180),
                        label = "segment-fill",
                    )
                Box(
                    Modifier.width(cellWidth)
                        .then(optionTag?.let { Modifier.testTag(it(value)) } ?: Modifier)
                        .heightIn(min = 44.dp)
                        .dshaPressFeedback(
                            interactions,
                            if (enabled) color else inset,
                            shape,
                            pressScale = .975f,
                        )
                        .selectable(
                            selected = chosen,
                            enabled = enabled,
                            role = Role.RadioButton,
                            interactionSource = interactions,
                            indication = null,
                        ) {
                            if (!chosen) {
                                haptics.perform(UiHaptic.Selection)
                                onSelect(value)
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    DshaButtonLabel(
                        label,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color =
                            if (!enabled) colors.onSurfaceVariant
                            else if (chosen) Color.White else colors.onSurface,
                    )
                }
            }
        }
    }
}

/** Compact glass capsule, using the same pane and elastic press as toolbar controls. */
@Composable
internal fun DshaGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val motion = rememberGlassPress()
    val interactions = remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalGlassPress provides motion) {
        Box(
            modifier
                .glassPress(motion)
                .clickable(
                    interactionSource = interactions,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ),
        ) {
            LiquidGlass(
                Modifier.matchParentSize(),
                corner = 50f,
                finish = GlassFinish.Pill,
            )
            Row(
                Modifier.heightIn(min = 36.dp).padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                content = content,
            )
        }
    }
}

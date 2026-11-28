package dev.deepseek.mobile

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared press treatment; clickable/selectable still own scroll cancellation and keyboard input.
 */
@Composable
internal fun Modifier.dshaPressFeedback(
    interactions: MutableInteractionSource,
    fill: Color = Color.Transparent,
    shape: Shape = ContinuousShape(14.dp),
    pressScale: Float = 1f,
): Modifier {
    val pressed by interactions.collectIsPressedAsState()
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val scale =
        animateFloatAsState(
            if (pressed) pressScale else 1f,
            spring(.74f, if (pressed) 1100f else 720f),
            label = "row-press",
        )
    val color by
        animateColorAsState(
            when {
                pressed -> WhaleBlue.copy(alpha = .09f).compositeOver(fill)
                focused || hovered -> WhaleBlue.copy(alpha = .055f).compositeOver(fill)
                else -> fill
            },
            tween(if (pressed) 65 else 110),
            label = "row-tint",
        )
    return graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
        .clip(shape)
        .background(color)
        .then(if (focused) Modifier.border(1.dp, WhaleBlue, shape) else Modifier)
}

/** One text column and fixed icon/trailing slots: selection never shifts the text. */
@Composable
internal fun DshaInteractiveRow(
    icon: ImageVector,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    tint: Color = WhaleBlue,
    fill: Color = Color.Transparent,
    trailingIcon: ImageVector = AppIcons.ChevronRight,
    strikeTitle: Boolean = false,
    singleLineTitle: Boolean = false,
    modelTitle: Boolean = false,
    compact: Boolean = false,
    trailingDetail: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    rowClickable: Boolean = true,
    onClick: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val haptics = rememberUiHaptics()
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    val inlineValue =
        trailingDetail &&
            detail.isNotEmpty() &&
            LocalDensity.current.fontScale <= 1.3f &&
            appWindowSize().width >= 310.dp
    val click = {
        if (selected != true) haptics.perform(UiHaptic.Selection)
        onClick()
    }
    val input =
        if (selected == null)
            Modifier.clickable(
                interactionSource = interactions,
                indication = null,
                role = Role.Button,
                onClick = click,
            )
        else
            Modifier.selectable(
                selected = selected,
                interactionSource = interactions,
                indication = null,
                role = Role.RadioButton,
                onClick = click,
            )
    Row(
        modifier
            .groupRow(52.dp)
            .fillMaxWidth()
            .dshaPressFeedback(interactions, fill)
            .then(if (rowClickable) input else Modifier)
            .heightIn(min = if (compact) 48.dp else 58.dp)
            .padding(
                horizontal = if (compact) 12.dp else 16.dp,
                vertical = if (compact) 6.dp else 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(21.dp), tint = tint)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 10.dp)) {
            if (modelTitle) ModelName(title)
            else
                Text(
                    title,
                    textDecoration =
                        if (strikeTitle) androidx.compose.ui.text.style.TextDecoration.LineThrough
                        else null,
                    maxLines = if (singleLineTitle) 1 else Int.MAX_VALUE,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style = PrismTypography.body,
                    color = if (dark) colors.onSurface else WhaleInk,
                )
            if (detail.isNotEmpty() && !inlineValue)
                Text(
                    detail,
                    Modifier.padding(top = 3.dp),
                    style = PrismTypography.footnote,
                    color = if (dark) colors.onSurfaceVariant else WhaleMuted,
                )
        }
        if (inlineValue)
            Text(
                detail,
                Modifier.widthIn(
                    max = (appWindowSize().width * .34f).coerceAtMost(152.dp),
                ),
                style = PrismTypography.footnote,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                maxLines = 1,
                softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = if (dark) colors.onSurfaceVariant else WhaleMuted,
            )
        if (trailing != null) trailing()
        else
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                if (selected == true) Icon(AppIcons.Check, null, Modifier.size(18.dp), tint = tint)
                else if (selected == null)
                    Icon(
                        trailingIcon,
                        null,
                        Modifier.size(15.dp),
                        tint = if (dark) colors.onSurfaceVariant else WhaleMuted,
                    )
            }
    }
}

@Composable
internal fun DshaGlassGroup(content: @Composable RowScope.() -> Unit) {
    val motion = rememberGlassPress()
    CompositionLocalProvider(LocalGlassPress provides motion) {
        Box(Modifier.glassPress(motion)) {
            RoundGlassFace(Modifier.matchParentSize().padding(4.dp), 44.dp)
            Row(verticalAlignment = Alignment.CenterVertically, content = content)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun DshaIconButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 48.dp,
    glass: Boolean = false,
    onHold: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val haptics = rememberUiHaptics()
    val groupMotion = LocalGlassPress.current
    val motion = if (glass && groupMotion == null) rememberGlassPress() else groupMotion
    val focused by interactions.collectIsFocusedAsState()
    val feedback =
        if (motion != null) {
            (if (glass && groupMotion == null) Modifier.glassPress(motion, enabled) else Modifier)
                .then(if (focused) Modifier.border(1.dp, WhaleBlue, CircleShape) else Modifier)
        } else Modifier.dshaPressFeedback(interactions, shape = CircleShape, pressScale = .96f)
    CompositionLocalProvider(LocalGlassPress provides motion) {
        Box(
            modifier
                .size(size)
                .then(feedback)
                .then(
                    if (onHold == null)
                        Modifier.clickable(
                            enabled = enabled,
                            interactionSource = interactions,
                            indication = null,
                            role = Role.Button,
                        ) {
                            haptics.perform(UiHaptic.Selection)
                            onClick()
                        }
                    else
                        Modifier.combinedClickable(
                            enabled = enabled,
                            interactionSource = interactions,
                            indication = null,
                            role = Role.Button,
                            onLongClick = onHold,
                            onLongClickLabel = "快捷设置",
                            onClick = onClick,
                        ),
                )
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            if (glass) RoundGlassFace(Modifier.size(size - 8.dp), size - 8.dp)
            content()
        }
    }
}

@Composable
internal fun RoundGlassFace(modifier: Modifier, diameter: Dp) {
    LiquidGlass(
        modifier,
        corner = diameter.value / 2f,
        shape = CircleShape,
    )
}

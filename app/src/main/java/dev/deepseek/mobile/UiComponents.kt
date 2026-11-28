package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.dp

/** 页面间复用的小按钮、入口行和任务状态文字。 */
@Composable
internal fun SmallIcon(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    DshaIconButton(label = label, onClick = action, enabled = enabled, glass = true) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (enabled) WhaleInk else WhaleMuted)
    }
}

@Composable
internal fun ActionRow(icon: ImageVector, title: String, detail: String, click: () -> Unit) {
    DshaInteractiveRow(
        icon,
        title,
        detail,
        Modifier.padding(vertical = 5.dp),
        fill = WhaleTint,
        trailingIcon = AppIcons.ArrowOut,
        onClick = click,
    )
}

internal fun statusName(s: String) =
    mapOf(
        "queued" to "排队中",
        "running" to "执行中",
        "waiting" to "等待你确认",
        "stopping" to "正在停止",
        "done" to "已结束",
        "failed" to "失败",
        "cancelled" to "已取消",
        "interrupted" to "已中断",
    )[s] ?: s

/** Consistent quick-selection rows, shared by centered islands. */
@Composable
internal fun OptionRow(
    icon: ImageVector,
    title: String,
    detail: String,
    selected: Boolean,
    tint: androidx.compose.ui.graphics.Color = WhaleBlue,
    modelTitle: Boolean = false,
    click: () -> Unit,
) {
    DshaInteractiveRow(
        icon,
        title,
        detail,
        Modifier.padding(vertical = 2.dp),
        selected = selected,
        modelTitle = modelTitle,
        tint = tint,
        onClick = click,
    )
}

/** Prism fields: a persistent label, 48 dp input, continuous inset and 167 ms focus transition. */
@Composable
internal fun DshaInputField(
    label: String,
    value: String,
    change: (String) -> Unit,
    modifier: Modifier = Modifier,
    lines: Int = 1,
    secret: Boolean = false,
    placeholder: String = "",
    enabled: Boolean = true,
    code: Boolean = false,
    maxLines: Int = if (lines == 1) 1 else Int.MAX_VALUE,
    isError: Boolean = false,
    outlined: Boolean = true,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions =
        androidx.compose.foundation.text.KeyboardOptions(
            keyboardType =
                if (secret) androidx.compose.ui.text.input.KeyboardType.Password
                else androidx.compose.ui.text.input.KeyboardType.Text,
        ),
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember {
        androidx.compose.foundation.interaction.MutableInteractionSource()
    }
    val focused by interaction.collectIsFocusedAsState()
    val border by
        androidx.compose.animation.animateColorAsState(
            if (isError) colors.error
            else if (focused) colors.primary else colors.outlineVariant.copy(alpha = .35f),
            androidx.compose.animation.core.tween(167),
            label = "input-focus",
        )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = PrismTypography.footnote, color = colors.onSurfaceVariant)
        androidx.compose.foundation.text.BasicTextField(
            value,
            change,
            modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                contentDescription = label
                if (isError) error("输入格式不正确")
            },
            enabled = enabled,
            singleLine = lines == 1,
            minLines = lines,
            maxLines = maxLines,
            interactionSource = interaction,
            textStyle =
                PrismTypography.callout.copy(
                    color = colors.onSurface,
                    fontFamily = if (code) DshaFonts.mono else PrismTypography.callout.fontFamily,
                ),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.primary),
            keyboardOptions = keyboardOptions,
            visualTransformation =
                if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
                else UprightSymbols.transformation,
            decorationBox = { input ->
                Box(
                    Modifier.background(settingsInsetColor, ContinuousShape(14.dp))
                        .then(
                            if (outlined || focused || isError)
                                Modifier.border(1.dp, border, ContinuousShape(14.dp))
                            else Modifier,
                        )
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    contentAlignment = androidx.compose.ui.Alignment.CenterStart,
                ) {
                    if (value.isEmpty() && placeholder.isNotEmpty())
                        Text(
                            placeholder,
                            style = PrismTypography.callout,
                            color = colors.onSurfaceVariant,
                        )
                    input()
                }
            },
        )
    }
}

@Composable
internal fun DshaSelectionMark(checked: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(24.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
        if (checked) SelectedMenuMark(22.dp)
        else
            Box(
                Modifier.size(22.dp)
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant,
                        ContinuousShape(7.dp),
                    ),
            )
    }
}

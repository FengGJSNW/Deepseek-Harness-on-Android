package dev.deepseek.mobile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Grow with the text; the parent reserves room for the toolbar inside the half-screen limit. */
@Composable
internal fun ComposerDraft(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    inputTag: String,
    modifier: Modifier = Modifier,
    preview: Boolean = false,
    onImeSend: (() -> Unit)? = null,
) {
    var editing by remember(inputTag) { mutableStateOf(TextFieldValue(value)) }
    val fieldValue = editing.copy(text = value)
    SideEffect {
        if (
            editing.selection != fieldValue.selection ||
                editing.composition != fieldValue.composition
        )
            editing = fieldValue
    }
    var lastText by remember(inputTag, value) { mutableStateOf(value) }
    ComposerDraft(
        fieldValue,
        { next ->
            editing = next
            if (next.text != lastText) {
                lastText = next.text
                onValueChange(next.text)
            }
        },
        placeholder,
        inputTag,
        modifier,
        preview = preview,
        onImeSend = onImeSend,
    )
}

@Composable
internal fun ComposerDraft(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    inputTag: String,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    preview: Boolean = false,
    onImeSend: (() -> Unit)? = null,
) {
    val draftStyle =
        MaterialTheme.typography.bodyMedium.copy(
            fontFamily = DshaFonts.family(FontRole.BODY),
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 16.sp,
            lineHeight = 23.sp,
        )
    val maxHeight = appWindowSize().height / 2
    val viewport = modifier.fillMaxWidth().heightIn(min = minOf(48.dp, maxHeight), max = maxHeight)
    Column(viewport) {
        AnimatedVisibility(
            visible = preview,
            enter =
                expandVertically(
                    animationSpec = spring(dampingRatio = .86f, stiffness = 650f),
                    expandFrom = Alignment.Bottom,
                ) + fadeIn(tween(130)),
            exit =
                shrinkVertically(
                    animationSpec = spring(dampingRatio = .86f, stiffness = 650f),
                    shrinkTowards = Alignment.Bottom,
                ) + fadeOut(tween(90)),
            modifier = Modifier.testTag("composer-preview-motion"),
        ) {
            Text(
                "Markdown 预览",
                Modifier.fillMaxWidth()
                    .padding(top = 6.dp, bottom = 4.dp)
                    .testTag("composer-preview-label"),
                color = WhaleMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
            )
        }
        // Keep the same editor composition and InputConnection while preview is inserted/removed.
        // This preserves the IME's composing range, cursor and selection during Chinese input.
        key(inputTag) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier =
                    Modifier.fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 48.dp)
                        .then(fieldModifier)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag(inputTag),
                keyboardOptions =
                    if (onImeSend == null) androidx.compose.foundation.text.KeyboardOptions.Default
                    else
                        androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Send,
                        ),
                keyboardActions =
                    androidx.compose.foundation.text.KeyboardActions(
                        onSend = { onImeSend?.invoke() },
                    ),
                textStyle = draftStyle,
                cursorBrush = SolidColor(WhaleBlue),
                decorationBox = { inner ->
                    Box {
                        if (value.text.isEmpty())
                            Text(
                                placeholder,
                                style = draftStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        inner()
                    }
                },
                visualTransformation =
                    if (preview) EditableMarkdown else UprightSymbols.transformation,
            )
        }
    }
}

/** A direct viewing toggle; empty drafts can opt in before the user starts typing. */
@Composable
internal fun MarkdownPreviewToggle(preview: Boolean, onChange: (Boolean) -> Unit) {
    DshaIconButton(
        label = "Markdown 预览",
        onClick = { onChange(!preview) },
        size = 44.dp,
        modifier =
            Modifier.testTag("composer-preview-toggle").semantics {
                stateDescription = if (preview) "实时预览已开启，可继续编辑" else "实时预览已关闭"
                toggleableState =
                    if (preview) androidx.compose.ui.state.ToggleableState.On
                    else androidx.compose.ui.state.ToggleableState.Off
            },
    ) {
        Icon(
            AppIcons.Markdown,
            null,
            Modifier.size(22.dp).testTag("toolbar-Markdown"),
            tint = if (preview) WhaleBlue else WhaleMuted,
        )
    }
}

/** Preview is a transient viewing mode; every foreground entry starts in editing mode. */
@Composable
internal fun rememberDraftPreview(key: Any = Unit): MutableState<Boolean> {
    val preview = remember(key) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, preview) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) preview.value = false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return preview
}

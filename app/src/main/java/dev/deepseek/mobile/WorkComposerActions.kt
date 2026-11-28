package dev.deepseek.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

private enum class WorkComposerAction(val tag: String) {
    PREDICTION("adopt-prediction"),
    LATEST("return-to-latest"),
}

/** Share one stack above the input so navigation and prediction never occupy the same space. */
@Composable
internal fun WorkComposerActions(
    predictionAvailable: Boolean,
    onAdoptPrediction: () -> Unit,
    onReturnToLatest: (() -> Unit)?,
) {
    val actions = buildList {
        if (predictionAvailable) add(WorkComposerAction.PREDICTION)
        if (onReturnToLatest != null) add(WorkComposerAction.LATEST)
    }
    // Keep the outgoing labels during the closing animation; clicks use the current callbacks.
    var retainedActions by remember { mutableStateOf(emptyList<WorkComposerAction>()) }
    SideEffect { if (actions.isNotEmpty()) retainedActions = actions }
    val shown = actions.ifEmpty { retainedActions }
    val measurer = rememberTextMeasurer()
    val style = PrismTypography.footnote
    val labels =
        mapOf(
            WorkComposerAction.PREDICTION to settingText("采纳预测", "Use prediction"),
            WorkComposerAction.LATEST to settingText("回到最新 ↓", "Back to latest ↓"),
        )
    val ordered = shown.sortedBy {
        measurer.measure(labels.getValue(it), style, maxLines = 1).size.width
    }
    val platforms = LocalWhaleActionSteps.current
    val bounds = remember(platforms) { mutableMapOf<WorkComposerAction, Rect>() }
    fun publish() {
        platforms?.value = bounds.values.toList()
    }
    AnimatedVisibility(
        actions.isNotEmpty(),
        enter = expandVertically(spring(.88f, 420f), expandFrom = Alignment.Bottom) + fadeIn(),
        exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            Column(
                Modifier.animateContentSize(spring(.88f, 420f)),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.End,
            ) {
                ordered.forEach { action ->
                    key(action) {
                        DisposableEffect(platforms, action) {
                            onDispose {
                                bounds.remove(action)
                                publish()
                            }
                        }
                        DshaGlassButton(
                            onClick = {
                                when (action) {
                                    WorkComposerAction.PREDICTION ->
                                        if (predictionAvailable) onAdoptPrediction()
                                    WorkComposerAction.LATEST -> onReturnToLatest?.invoke()
                                }
                            },
                            modifier =
                                Modifier.testTag(action.tag).onGloballyPositioned {
                                    bounds[action] = Rect(it.positionInRoot(), it.size.toSize())
                                    publish()
                                },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            DshaButtonLabel(labels.getValue(action), style = style)
                        }
                    }
                }
            }
        }
    }
}

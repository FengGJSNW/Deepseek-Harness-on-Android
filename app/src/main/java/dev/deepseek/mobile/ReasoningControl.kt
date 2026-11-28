package dev.deepseek.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

internal val effortStops = ApiModels.get(ApiModels.FLASH).stops(child = false)

internal fun normalizeEffort(
    value: String,
    child: Boolean = false,
    model: String = ApiModels.FLASH,
): String = (ApiModels.find(model) ?: ApiModels.get(ApiModels.FLASH)).normalizeEffort(value, child)

@Composable
internal fun ReasoningCard(c: Conversation, modifier: Modifier) {
    Box(
        modifier
            .animateContentSize(
                animationSpec = spring(dampingRatio = .82f, stiffness = 420f),
                alignment = Alignment.BottomCenter,
            )
            .testTag("reasoning-panel"),
    ) {
        Box(Modifier.testTag("root-model-panel")) { ModelEffortBody(c) }
    }
}

@Composable
private fun ModelEffortBody(c: Conversation) {
    val enabled = true
    val haptics = rememberUiHaptics()
    val models = AssistantState.chatRows
    val current = AssistantState.policy.main(c.model, c.modelConnection)
    val model = current?.model ?: ApiModels.find(c.model) ?: ApiModels.get(ApiModels.FLASH)
    val stops = model.stops(false)
    val effort = model.normalizeEffort(c.effort)
    val speed = model.speed(c.speed)
    var previewIndex by
        remember(c.id, c.modelConnection, model.id, stops) { mutableStateOf<Int?>(null) }
    val index = previewIndex ?: stops.indexOfFirst { it.value == effort }.coerceAtLeast(0)
    var modelExpanded by remember { mutableStateOf(false) }
    val tracking = if (enabled) LocalCarriedMenu.current else null
    val toggleModels = { modelExpanded = !modelExpanded }
    fun selectModel(row: ConnectedModel) {
        val value = row.model
        c.speed =
            if (c.model == value.id && c.modelConnection == row.connection.id)
                value.speed(c.speed).id
            else ApiSpeed.STANDARD.id
        c.model = value.id
        c.modelConnection = row.connection.id
        c.effort = value.normalizeEffort(c.effort)
        AssistantState.persist()
        modelExpanded = false
    }
    val accent = composerEffortColor(stops[index].value)
    Column(
        Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 46.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.width(54.dp),
            ) {
                if (model.provider == ApiProvider.OPENAI || model.speeds.size > 1) {
                    key(c.id, c.modelConnection, model.id) {
                        ModelSpeedButton(
                            speed = speed,
                            supported = model.speeds,
                            accent = accent,
                            tracking = tracking,
                            enabled = enabled,
                        ) {
                            val next = nextApiSpeed(model.speed(c.speed), model.speeds)
                            if (next.id != c.speed) {
                                c.speed = next.id
                                AssistantState.persist()
                            }
                            next
                        }
                    }
                }
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stops[index].title,
                    color = accent,
                    fontSize = 18.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("effort-title"),
                )
                Row(
                    Modifier.menuPickTarget(
                            tracking,
                            remember { Any() },
                            dwell = true,
                            onPick = toggleModels,
                        )
                        .clip(ContinuousShape(6.dp))
                        .clickable(enabled = enabled) {
                            haptics.perform(UiHaptic.Selection)
                            toggleModels()
                        }
                        .padding(horizontal = 2.dp)
                        .semantics { contentDescription = "选择模型" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModelName(
                        model.title,
                        Modifier.weight(1f, fill = false),
                        style = PrismTypography.caption.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = WhaleMuted,
                    )
                    Icon(
                        if (modelExpanded) AppIcons.ExpandMore else AppIcons.ChevronRight,
                        null,
                        Modifier.size(12.dp),
                        tint = WhaleMuted,
                    )
                }
            }
            Spacer(Modifier.width(54.dp))
        }
        if (modelExpanded) {
            if (models.isEmpty()) {
                Text(
                    "请在「Agent 行为 → 主 Agent」中允许模型",
                    Modifier.padding(10.dp),
                    color = WhaleMuted,
                    fontSize = 12.sp,
                )
            } else {
                val duplicatedIds =
                    remember(models) {
                        models.groupingBy { it.model.id }.eachCount().filterValues { it > 1 }.keys
                    }
                LazyColumn(
                    Modifier.fillMaxWidth()
                        .height((40 * models.size.coerceAtMost(MAX_VISIBLE_MODELS)).dp)
                        .testTag("model-list"),
                    userScrollEnabled = enabled,
                ) {
                    items(models, key = { it.ref }) { option ->
                        ModelOption(
                            if (option.model.id in duplicatedIds) option.label
                            else option.model.title,
                            current?.ref == option.ref,
                            accent,
                            enabled,
                            tracking,
                        ) {
                            selectModel(option)
                        }
                    }
                }
            }
        }
        key(model.id) {
            EffortRail(
                stops.indexOfFirst { it.value == effort }.coerceAtLeast(0),
                { previewIndex = it },
                {
                    previewIndex = null
                    c.effort = stops[it].value
                    AssistantState.persist()
                },
                { previewIndex = null },
                Modifier.fillMaxWidth().height(48.dp),
                stops,
                enabled = enabled,
                speed = speed,
            )
        }
    }
}

@Composable
private fun ModelOption(
    label: String,
    selected: Boolean,
    accent: Color,
    enabled: Boolean,
    tracking: PressMenuTracking?,
    choose: () -> Unit,
) {
    val haptics = rememberUiHaptics()
    Row(
        Modifier.fillMaxWidth()
            .height(40.dp)
            .menuPickTarget(tracking, remember(label) { Any() }, onPick = choose)
            .clip(ContinuousShape(10.dp))
            .background(if (selected) WhaleTint else Color.Transparent)
            .clickable(enabled = enabled) {
                if (!selected) haptics.perform(UiHaptic.Selection)
                choose()
            }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModelName(
            label,
            Modifier.weight(1f),
            style = PrismTypography.callout.copy(fontSize = 13.sp),
        )
        if (selected) SelectedMenuMark(19.dp)
    }
}

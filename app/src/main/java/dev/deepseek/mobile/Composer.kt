package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Floating composer. Configuration editors live in SettingsScreen. */
@Composable
internal fun Composer(
    c: Conversation,
    active: Boolean = true,
    onReturnToLatest: (() -> Unit)? = null,
    onSend: () -> Unit,
) {
    val haptics = rememberUiHaptics()
    val modelPress = remember { MutableInteractionSource() }
    var menu by remember(c.id) { mutableStateOf("") }
    var preview by rememberDraftPreview(c.id)
    val busy = AssistantState.running?.sessionId == c.id
    val prediction = rememberWorkPrediction(c, busy, active)
    val model =
        AssistantState.policy.main(c.model, c.modelConnection)?.model
            ?: ApiModels.find(c.model)
            ?: ApiModels.get(ApiModels.FLASH)
    val effort = model.normalizeEffort(c.effort)
    val effortTitle = model.stops(child = false).first { it.value == effort }.title
    val toolboxPress = rememberGlassPress()
    val shelf = rememberToolShelf(c.id)
    LaunchedEffect(active) {
        if (!active) {
            menu = ""
            shelf.open = false
            shelf.carrying = null
            shelf.floating = null
        }
    }
    val density = LocalDensity.current
    val measure = rememberTextMeasurer()
    val modelStyle =
        TextStyle(
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = DshaFonts.family(FontRole.UI, weight = 600),
        )
    val caption = modelStyle.copy(fontSize = 11.sp, lineHeight = 13.sp)
    // Reserve the same slot for every model and effort, including before the menu closes.
    val modelWidth =
        with(density) {
            measure.measure("012345678901234", caption, maxLines = 1).size.width.toDp()
        } + 16.dp
    val tools: @Composable (String) -> Unit = { tool ->
        ComposerTool(tool, c, shelf, menu, { menu = it }, preview, { preview = it })
    }
    CompositionLocalProvider(LocalMenuAnchorGroup provides remember(c.id) { MenuAnchorGroup() }) {
        Box(Modifier.fillMaxWidth().onGloballyPositioned { shelf.origin = it.positionInRoot() }) {
            Column(Modifier.padding(top = ShelfClearance)) {
                WorkComposerActions(
                    predictionAvailable = prediction.isNotEmpty(),
                    onAdoptPrediction = {
                        if (c.draft.isBlank()) {
                            c.draft = prediction
                            AssistantState.persist()
                        }
                    },
                    onReturnToLatest = onReturnToLatest,
                )
                ComposerFrame(
                    Modifier.onGloballyPositioned { shelf.islandTop = it.positionInRoot().y },
                ) {
                    if (!AssistantState.ready && AssistantState.engineFailure.isNotEmpty())
                        Text(
                            AssistantState.engineFailure,
                            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            fontSize = 12.sp,
                            color = WhaleMuted,
                        )
                    if (c.creatorMode)
                        Text(
                            "Creator · 插件创作",
                            Modifier.padding(start = 12.dp, top = 5.dp),
                            fontSize = 12.sp,
                            color = WhaleBlue,
                        )
                    WorkComposerAttachments(c)
                    SandboxComposerBadge(c)
                    key(c.id) {
                        ComposerDraft(
                            c.draft,
                            { c.draft = it },
                            prediction.ifEmpty { if (c.creatorMode) "描述你想制作的插件" else "给鲸鲸发送消息" },
                            "message-input",
                            modifier = Modifier.weight(1f, fill = false),
                            preview = preview,
                        )
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val modelSpace =
                            modelWidth.coerceIn(0.dp, (maxWidth - 96.dp).coerceAtLeast(0.dp))
                        val capacity =
                            ((maxWidth - 96.dp - modelSpace) / 44.dp)
                                .toInt()
                                .coerceIn(0, ToolIds.size)
                        SideEffect { shelf.capacity = capacity }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ToolboxSlot(shelf, toolboxPress) {
                                menu = ""
                                shelf.open = !shelf.open
                                if (shelf.open) WorkToolbarHints.requestIntroduction()
                            }
                            shelf.pins.take(capacity).forEach { tool -> key(tool) { tools(tool) } }
                            Spacer(Modifier.weight(1f))
                            ToolbarMenuAnchor(
                                menu == "model",
                                { if (menu == "model") menu = "" },
                                UiTuning.ReasoningPanelMaxWidth,
                                openOnPress = { menu = "model" },
                                framed = false,
                                modifier =
                                    Modifier.width(modelSpace)
                                        .height(44.dp)
                                        .onGloballyPositioned {
                                            shelf.modelLeft = it.positionInRoot().x
                                        }
                                        .testTag("model-control"),
                                anchor = {
                                    Row(
                                        Modifier.fillMaxSize()
                                            .dshaPressFeedback(
                                                modelPress,
                                                shape = ContinuousShape(12.dp),
                                            )
                                            .clickable(
                                                interactionSource = modelPress,
                                                indication = null,
                                            ) {
                                                haptics.perform(UiHaptic.Selection)
                                                menu = if (menu == "model") "" else "model"
                                            }
                                            .semantics { contentDescription = "模型与思考设置" },
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            Modifier.weight(1f),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                effortTitle,
                                                modifier = Modifier.testTag("composer-effort"),
                                                style = modelStyle.copy(lineHeight = 17.sp),
                                                maxLines = 1,
                                                color = composerEffortColor(effort),
                                            )
                                            ToolbarModelName(model.title, caption)
                                        }
                                        Icon(
                                            AppIcons.ExpandMore,
                                            null,
                                            Modifier.padding(start = 3.dp).size(12.dp),
                                            tint = WhaleMuted,
                                        )
                                    }
                                },
                            ) {
                                ReasoningCard(c, Modifier.fillMaxWidth())
                            }
                            Spacer(Modifier.width(8.dp))
                            val stop = busy && c.draft.isBlank() && c.images.isEmpty()
                            val enabled =
                                stop ||
                                    (AssistantState.ready &&
                                        (c.draft.isNotBlank() ||
                                            prediction.isNotEmpty() ||
                                            c.images.isNotEmpty() ||
                                            c.files.isNotEmpty()))
                            ComposerSendButton(enabled, stop = stop) {
                                if (stop) AgentService.current?.stopTask()
                                else {
                                    if (c.draft.isBlank() && prediction.isNotEmpty())
                                        c.draft = prediction
                                    onSend()
                                }
                            }
                        }
                    }
                }
            }
            ToolShelfOverlay(shelf, c, toolboxPress, tools)
        }
    }
}

@Composable
private fun ToolbarModelName(name: String, style: TextStyle) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val limit =
        name.codePoints().toArray().runningFold(0) { width, cp -> width + if (cp < 128) 1 else 2 }
    val count = limit.drop(1).takeWhile { it <= 15 }.size
    val long = count < limit.lastIndex
    val modifier = Modifier.testTag("composer-model-name")
    if (!long) {
        Text(name, modifier, color = WhaleMuted, style = style, maxLines = 1, softWrap = false)
        return
    }
    val prefix = name.substring(0, name.offsetByCodePoints(0, count))
    val width = with(density) { measurer.measure(prefix, style, maxLines = 1).size.width.toDp() }
    key(name) {
        Text(
            name,
            modifier
                .widthIn(max = width)
                .clipToBounds()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        Brush.horizontalGradient(
                            0f to Color.Black.copy(alpha = .32f),
                            .10f to Color.Black,
                            .90f to Color.Black,
                            1f to Color.Black.copy(alpha = .32f),
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
                .basicMarquee(iterations = Int.MAX_VALUE, velocity = 28.dp),
            color = WhaleMuted,
            style = style,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun ComposerFrame(
    islandModifier: Modifier = Modifier,
    expandedTray: Boolean = false,
    bottomNavigation: androidx.compose.ui.unit.Dp? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = remember { ContinuousShape(28.dp) }
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    // Gesture navigation fits below the controls. Reserve more space for 3-button navigation.
    val navigation =
        with(LocalDensity.current) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val bottomMargin =
        12.dp +
            (bottomNavigation
                ?: if (WindowInsets.ime.getBottom(LocalDensity.current) > 0) 0.dp else navigation)
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = bottomMargin)
            .testTag("composer-margin"),
    ) {
        val headerClearance =
            82.dp + with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
        val panelLimit =
            minOf(
                appWindowSize().height * if (expandedTray) .68f else .5f,
                (maxHeight - headerClearance).coerceAtLeast(54.dp),
            )
        Box(
            Modifier.fillMaxWidth()
                .then(islandModifier)
                .layout { measurable, constraints ->
                    val card = measurable.measure(constraints)
                    layout(card.width, card.height, mapOf(ComposerTop to 0)) {
                        card.placeRelative(0, 0)
                    }
                }
                .floatingIslandShadow(shape)
                .then(
                    if (ExperienceSettings.liquidGlassEnabled) Modifier
                    else
                        Modifier.border(
                            .7.dp,
                            (if (dark) colors.outlineVariant else Color(0xFFE9EBF1)).copy(
                                alpha = .7f,
                            ),
                            shape,
                        ),
                )
                .testTag("chat-island"),
        ) {
            LiquidGlass(
                Modifier.matchParentSize(),
                corner = 28f,
                shape = shape,
                tint =
                    (if (dark) colors.surfaceContainerHigh else Color(0xFFF9FAFC)).copy(
                        alpha = .84f,
                    ),
            )
            Column(
                Modifier.heightIn(max = panelLimit)
                    .clip(shape)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun ComposerSendButton(
    enabled: Boolean,
    stop: Boolean = false,
    waiting: Boolean = false,
    tag: String = "composer-send",
    label: String = if (stop) "停止回复" else "发送",
    onClick: () -> Unit,
) {
    val haptics = rememberUiHaptics()
    val interactions = remember { MutableInteractionSource() }
    val glassMotion = rememberGlassPress()
    CompositionLocalProvider(LocalGlassPress provides glassMotion) {
        Box(
            Modifier.size(44.dp)
                .testTag(tag)
                .glassPress(glassMotion, enabled)
                .clickable(enabled = enabled, interactionSource = interactions, indication = null) {
                    haptics.perform(if (stop) UiHaptic.Selection else UiHaptic.Submit)
                    onClick()
                }
                .semantics {
                    contentDescription = label
                    if (!enabled) disabled()
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                LiquidGlass(
                    Modifier.matchParentSize(),
                    corner = 18f,
                    tint = if (enabled) WhaleBlue.copy(alpha = .68f) else Color(0x80AEB7C6),
                    finish = GlassFinish.Tinted,
                    shape = CircleShape,
                )
                if (waiting)
                    CircularProgressIndicator(
                        Modifier.size(17.dp),
                        color = WhaleBlue,
                        strokeWidth = 2.dp,
                    )
                else
                    Icon(
                        if (stop) AppIcons.Stop else AppIcons.ArrowUpward,
                        null,
                        Modifier.size(if (stop) 15.dp else 20.dp)
                            .testTag(if (stop) "toolbar-Stop" else "toolbar-ArrowUpward"),
                        tint =
                            when {
                                !enabled -> Color(0xFFA6AEBC)
                                else -> Color.White
                            },
                    )
            }
        }
    }
}

@Composable
internal fun ToolbarButton(
    icon: ImageVector,
    label: String,
    tag: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    DshaIconButton(label = label, onClick = action, enabled = enabled, size = 44.dp) {
        Icon(
            icon,
            null,
            Modifier.size(22.dp).testTag(tag),
            tint = if (enabled) tint else WhaleMuted.copy(alpha = .5f),
        )
    }
}

internal fun accessTitle(value: String) =
    when (value) {
        "none",
        "read" -> "完全禁止"
        "auto" -> "替我审批"
        "full" -> "完全访问"
        else -> "受限访问"
    }

internal fun accessIcon(value: String) =
    when (value) {
        "none",
        "read" -> AppIcons.ShieldOff
        "auto" -> AppIcons.ShieldAuto
        "full" -> AppIcons.ShieldOpen
        else -> AppIcons.ShieldCheck
    }

internal fun accessColor(value: String) =
    when (value) {
        "none",
        "read" -> Color(0xFF8C94A3)
        "auto" -> Color(0xFF8B63C8)
        "full" -> Color(0xFFD98543)
        else -> Color(0xFF497CBE)
    }

internal fun terminalIcon(value: String) =
    when (value) {
        "app" -> AppIcons.TerminalUser
        "shell" -> AppIcons.TerminalShell
        "root_guarded" -> AppIcons.TerminalGuard
        "root" -> AppIcons.TerminalRoot
        else -> AppIcons.TerminalBox
    }

internal fun terminalColor(value: String) =
    when (value) {
        "app" -> Color(0xFF3F8C8B)
        "shell" -> Color(0xFF7970CC)
        "root_guarded" -> Color(0xFFAD8740)
        "root" -> Color(0xFFCC6E65)
        else -> WhaleBlue
    }

internal fun composerEffortColor(value: String): Color {
    if (value == "off") return WhaleMuted
    val position =
        when (value) {
            "medium" -> 1f / 6
            "high" -> 1f / 3
            "xhigh" -> .5f
            "max" -> 2f / 3
            "ultra" -> 1f
            else -> 0f
        }
    return androidx.compose.ui.graphics.lerp(
        Color(0xFF3269C5),
        Color(0xFF8650BC),
        position,
    )
}

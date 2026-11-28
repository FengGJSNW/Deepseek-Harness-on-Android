package dev.deepseek.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

internal val LocalConversationReadingAction = staticCompositionLocalOf<() -> Unit> { {} }

/** Height and opacity move together; interruptions reverse from the currently drawn height. */
@Composable
internal fun DisclosureBody(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        expanded,
        modifier,
        enter =
            expandVertically(
                UiSpring.disclosure(IntSize.VisibilityThreshold),
                expandFrom = Alignment.Top,
                clip = true,
            ) + fadeIn(tween(170, 35)),
        exit =
            shrinkVertically(
                UiSpring.disclosure(IntSize.VisibilityThreshold),
                shrinkTowards = Alignment.Top,
                clip = true,
            ) + fadeOut(tween(100)),
    ) {
        Box(Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
internal fun DisclosureChevron(expanded: Boolean) {
    val angle by
        animateFloatAsState(
            if (expanded) 90f else 0f,
            UiSpring.disclosure(.1f),
            label = "disclosure-chevron",
        )
    Icon(
        AppIcons.ChevronRight,
        null,
        Modifier.size(14.dp).graphicsLayer { rotationZ = angle },
        tint = WhaleMuted,
    )
}

@Composable
internal fun DisclosureHeader(
    title: String,
    expanded: Boolean,
    modifier: Modifier = Modifier,
    detail: String = "",
    icon: ImageVector = AppIcons.Checklist,
    compact: Boolean = false,
    statusKind: WorkStatusKind? = null,
    status: String = "",
    onClick: () -> Unit,
) {
    val readingAction = LocalConversationReadingAction.current
    val interactions = remember {
        androidx.compose.foundation.interaction.MutableInteractionSource()
    }
    Row(
        modifier
            .then(
                if (compact) Modifier.wrapContentWidth(Alignment.Start)
                else Modifier.fillMaxWidth(),
            )
            .heightIn(min = 36.dp)
            .dshaPressFeedback(interactions, shape = ContinuousShape(8.dp))
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(
                interactionSource = interactions,
                indication = null,
                role = Role.Button,
                onClick = {
                    readingAction()
                    onClick()
                },
            )
            .padding(horizontal = if (compact) 2.dp else 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (statusKind != null) WorkStatusIcon(statusKind, status, Modifier.size(16.dp))
        else Icon(icon, null, Modifier.size(16.dp), tint = WhaleMuted)
        val labelModifier =
            (if (compact) Modifier.weight(1f, fill = false) else Modifier.weight(1f)).padding(
                start = 8.dp,
                end = 8.dp,
            )
        if (statusKind != null) WorkStatusText(title, status, labelModifier)
        else
            Text(
                title,
                labelModifier,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = WhaleMuted,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        if (detail.isNotBlank())
            Text(
                detail,
                Modifier.padding(end = 8.dp),
                fontSize = 10.sp,
                color = WhaleMuted,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        DisclosureChevron(expanded)
    }
}

@Composable
internal fun ActivityCard(
    modifier: Modifier = Modifier,
    framed: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (framed) {
        Surface(
            modifier.fillMaxWidth(),
            color = Color(0xFFFAFAFA),
            border = BorderStroke(.7.dp, ReadingStyle.workLine),
            shape = ContinuousShape(12.dp),
        ) {
            Column(content = content)
        }
    } else {
        Column(modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun ActivityDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier.padding(horizontal = 11.dp),
        color = ReadingStyle.workLine,
        thickness = .5.dp,
    )
}

@Composable
internal fun ThinkingDisclosure(
    entry: ChatEntry,
    owner: String,
    framed: Boolean = true,
    liveText: (() -> String)? = null,
    taskStatus: String = "",
) {
    var expanded by
        androidx.compose.runtime.saveable.rememberSaveable(owner, entry.taskId) {
            mutableStateOf(false)
        }
    val parentPhase = workStatusPhase(taskStatus)
    val status =
        when {
            parentPhase in setOf(WorkStatusPhase.FAILED, WorkStatusPhase.CANCELLED) -> taskStatus
            parentPhase == WorkStatusPhase.COMPLETED -> "done"
            parentPhase == WorkStatusPhase.QUEUED -> taskStatus
            entry.type.startsWith("stream") -> "thinking"
            else -> "done"
        }
    val phase = workStatusPhase(status)
    LaunchedEffect(phase) {
        if (
            phase in
                setOf(WorkStatusPhase.COMPLETED, WorkStatusPhase.FAILED, WorkStatusPhase.CANCELLED)
        )
            expanded = false
    }
    ActivityCard(Modifier.testTag("thinking-disclosure"), framed) {
        DisclosureHeader(
            when (workStatusPhase(status)) {
                WorkStatusPhase.ACTIVE -> "思考中"
                WorkStatusPhase.CANCELLED,
                WorkStatusPhase.FAILED -> if (status == "stopping") "正在停止思考" else "思考已停止"
                WorkStatusPhase.QUEUED -> if (status == "waiting") "等待确认" else "等待继续"
                else -> "已思考"
            },
            expanded,
            Modifier.testTag("thinking-toggle"),
            icon = AppIcons.Spark,
            compact = !framed,
            statusKind = WorkStatusKind.THINK,
            status = status,
            onClick = { expanded = !expanded },
        )
        DisclosureBody(expanded, Modifier.testTag("thinking-body")) {
            ActivityDetailRail {
                Column(Modifier.padding(end = 10.dp, top = 4.dp, bottom = 6.dp)) {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(
                            entry.text,
                            Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                            fontFamily = DshaFonts.family(FontRole.UI),
                            fontSize = 13.sp,
                            lineHeight = 21.sp,
                            color = ReadingStyle.secondary,
                        )
                    }
                    DshaTextButton(
                        onClick = { ReasoningState.open(entry, owner, liveText) },
                        contentPadding = PaddingValues(top = 4.dp),
                    ) {
                        DshaButtonLabel("单独查看", fontSize = 10.sp, color = WhaleMuted)
                    }
                }
            }
        }
    }
}

internal fun activityStatusLabel(status: String): String =
    when (status) {
        "running" -> "执行中"
        "reviewing" -> "审查中"
        "waiting" -> "待确认"
        "stopping" -> "正在停止"
        "queued" -> "等待执行"
        "failed",
        "error" -> "失败"
        "denied" -> "已拒绝"
        "cancelled",
        "stopped",
        "interrupted" -> "已停止"
        "paused" -> "已暂停"
        "completed",
        "success",
        "done" -> "已完成"
        else -> "执行记录"
    }

/** A continuous, quiet connector below a compact summary; no nested card backplates. */
@Composable
internal fun ActivityDetailRail(content: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp)) {
        Box(
            Modifier.fillMaxWidth()
                .drawBehind {
                    drawLine(
                        ReadingStyle.workLine,
                        androidx.compose.ui.geometry.Offset.Zero,
                        androidx.compose.ui.geometry.Offset(0f, size.height),
                        .7.dp.toPx(),
                    )
                }
                .padding(start = 12.dp),
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

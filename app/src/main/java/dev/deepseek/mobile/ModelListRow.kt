package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class TagColor(val light: Long, val ink: Long, val dark: Long, val lightInk: Long) {
    MODEL(0xffe9eef9, 0xff34527b, 0xff333e56, 0xffbdcff0),
    OK(0xffe1f1e9, 0xff286245, 0xff2b493a, 0xffb5e2c6),
    PREFERRED(0xfff4eada, 0xff795122, 0xff4d4031, 0xffeed39f),
    AGENT(0xffeee8fa, 0xff614987, 0xff42364f, 0xffdcc7f5),
    STATUS(0xffeeedf0, 0xff525561, 0xff3c3d43, 0xffe0dfe5),
}

internal data class ModelTag(val label: String, val tone: TagColor = TagColor.MODEL)

internal fun ConnectedModel.tags() = buildList {
    Operation.entries
        .filter { support[it] == true && it != Operation.TOOLS }
        .forEach {
            add(ModelTag(if (it == Operation.IMAGE) "图像生成" else it.title))
        }
    if (isEmpty() && support[Operation.TOOLS] == true) add(ModelTag(Operation.TOOLS.title))
    labels.forEach { add(ModelTag(it)) }
    if (moderation) add(ModelTag("内容审核"))
    if (isEmpty() && support.values.any { it == null }) add(ModelTag("能力待验证", TagColor.STATUS))
    if (agent && authorized) add(ModelTag("允许子 Agent", TagColor.AGENT))
}

/** The viewport stays fixed; Compose only animates when the unwrapped text actually overflows. */
@Composable
internal fun ModelName(
    name: String,
    modifier: Modifier = Modifier,
    style: TextStyle = PrismTypography.body,
    color: Color = WhaleInk,
) {
    key(name) {
        Text(
            name,
            modifier.clipToBounds().basicMarquee(iterations = Int.MAX_VALUE, velocity = 28.dp),
            style = style,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

@Composable
internal fun ModelListRow(
    icon: ImageVector,
    title: String,
    tags: List<ModelTag>,
    checked: Boolean? = null,
    modelTitle: Boolean = false,
    click: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val interactions = remember { MutableInteractionSource() }
    Row(
        Modifier.groupRow(52.dp)
            .fillMaxWidth()
            .dshaPressFeedback(interactions)
            .then(
                if (checked == null)
                    Modifier.clickable(
                        interactionSource = interactions,
                        indication = null,
                        role = Role.Button,
                        onClick = click,
                    )
                else
                    Modifier.toggleable(
                        value = checked,
                        interactionSource = interactions,
                        indication = null,
                        role = Role.Switch,
                        onValueChange = { click() },
                    ),
            )
            .heightIn(min = 54.dp)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = WhaleBlue)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            if (modelTitle) ModelName(title)
            else
                Text(
                    title,
                    style = PrismTypography.body,
                    color = WhaleInk,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            if (tags.isNotEmpty())
                TagLines {
                    tags.forEach { (label, tone) ->
                        Text(
                            label,
                            Modifier.background(
                                    Color(if (dark) tone.dark else tone.light),
                                    ContinuousShape(5.dp),
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            color = Color(if (dark) tone.lightInk else tone.ink),
                            style = PrismTypography.footnote,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
        }
        if (checked == null)
            Icon(AppIcons.ChevronRight, null, Modifier.size(15.dp), tint = WhaleMuted)
        else DshaSwitch(checked, null)
    }
}

@Composable
private fun TagLines(content: @Composable () -> Unit) {
    Layout(content = content, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        children,
        limits ->
        val gap = 5.dp.roundToPx()
        val rows = children.map { it.measure(limits.copy(minWidth = 0, minHeight = 0)) }
        var x = 0
        var y = 0
        var lineHeight = 0
        val positions = rows.map { chip ->
            if (x > 0 && x + chip.width > limits.maxWidth) {
                x = 0
                y += lineHeight + 4.dp.roundToPx()
                lineHeight = 0
            }
            val start = IntOffset(x, y)
            x += chip.width + gap
            lineHeight = maxOf(lineHeight, chip.height)
            start
        }
        layout(limits.maxWidth, y + lineHeight) {
            rows.forEachIndexed { i, chip -> chip.placeRelative(positions[i]) }
        }
    }
}

@Composable
internal fun ModelSearch(value: String, hint: String = "搜索模型或标签", change: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    PrismSearchField(
        value,
        change,
        hint,
        hint,
        {
            focus.requestFocus()
            keyboard?.show()
        },
        Modifier.fillMaxWidth().height(52.dp),
        fieldModifier = Modifier.focusRequester(focus).testTag("model-search-field"),
        surface = true,
    )
}

internal fun matchesTags(query: String, fields: List<String>): Boolean =
    query.isBlank() || query.trim().split(Regex("\\s+")).all { word ->
        val term = word.removePrefix("#")
        fields.any { it.contains(term, ignoreCase = true) }
    }

internal fun ConnectedModel.matches(query: String) = matchesTags(
    query,
    listOf(model.title, model.id, connection.name, connection.provider.title) +
        tags().map { it.label } + support.filterValues { it == true }.keys.map { it.title } +
        listOfNotNull("允许主 Agent".takeIf { visible && allows(Operation.CHAT) }),
)

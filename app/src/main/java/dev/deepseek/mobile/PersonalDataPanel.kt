package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.*
import kotlinx.coroutines.launch

private val palette =
    listOf(
        Color(0xFF568DE1),
        Color(0xFFE09D58),
        Color(0xFF64AB88),
        Color(0xFFAB86CA),
        Color(0xFF68B8C2),
        Color(0xFFD88BA4),
    )
private val lightHeatColors =
    listOf(
        Color(0xffe9ecf1),
        Color(0xffd3e3fa),
        Color(0xffa7c5f1),
        Color(0xff6c9ce2),
        Color(0xff356bc2),
    )
private val darkHeatColors =
    listOf(
        Color(0xff343740),
        Color(0xff303f57),
        Color(0xff3f5e88),
        Color(0xff547eb9),
        Color(0xff83adf6),
    )
private val shortDate = DateTimeFormatter.ofPattern("M/d")

internal data class PersonalWorkUsage(
    val conversation: Conversation,
    val title: String,
    val usage: ConversationUsage,
)

/** Observe usage and titles inside each session, as well as additions and removals. */
internal fun personalWorkUsageState(sessions: List<Conversation>): State<List<PersonalWorkUsage>> =
    derivedStateOf {
        sessions.map { PersonalWorkUsage(it, it.title, it.usage) }
    }

@Composable
internal fun PersonalDataPanel() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val chat = LocalRoleChat.current
    var source by rememberSaveable { mutableStateOf("全部") }
    val activity by
        produceState<List<org.json.JSONObject>>(emptyList(), chat.refreshTick) {
            value =
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    NativeChatService.get(ctx)
                        .store
                        .rows(
                            """
                            SELECT date(m.stamp/1000,'unixepoch','localtime') AS day, m.room AS room,
                                COALESCE(NULLIF(u.model,''),'未记录模型') AS model, COALESCE(NULLIF(r.name,''),role.name,'聊天') AS name,
                                sum(u.tokens) AS tokens, count(*) AS calls
                            FROM chat_usage u JOIN messages m ON m.id=u.message JOIN rooms r ON r.id=m.room
                            LEFT JOIN roles role ON role.id=r.peer
                            GROUP BY day,m.room,COALESCE(NULLIF(u.model,''),'未记录模型') ORDER BY day
                            """
                                .trimIndent(),
                        )
                }
        }
    val workSessions by remember { personalWorkUsageState(AssistantState.sessions) }
    val sessions = if (source == "Chat") emptyList() else workSessions
    val work = remember(workSessions) { workSessions.flatMap { it.usage.history } }
    val chatRows =
        remember(activity) {
            activity.map {
                UsageBucket(
                    it.getString("day"),
                    it.getString("model"),
                    "Chat 对话",
                    it.getLong("tokens"),
                    it.getLong("calls"),
                    it.getLong("calls"),
                )
            }
        }
    val workDaily =
        remember(work) {
            work
                .groupBy { LocalDate.parse(it.day) }
                .mapValues { (_, day) -> day.sumOf { it.tokens } }
        }
    val chatDaily =
        remember(chatRows) {
            chatRows
                .groupBy { LocalDate.parse(it.day) }
                .mapValues { (_, day) -> day.sumOf { it.tokens } }
        }
    val rows =
        remember(source, work, chatRows) {
            (if (source != "Chat") work else emptyList()) +
                (if (source != "Work") chatRows else emptyList())
        }
    val today = LocalDate.now()
    val days = remember(rows) { rows.groupBy { LocalDate.parse(it.day) } }
    val combined =
        remember(workDaily, chatDaily) {
            (workDaily.keys + chatDaily.keys).associateWith {
                (workDaily[it] ?: 0L) + (chatDaily[it] ?: 0L)
            }
        }
    val daily =
        when (source) {
            "Work" -> workDaily
            "Chat" -> chatDaily
            else -> combined
        }
    val active = remember(combined) { combined.keys.sorted() }
    val streaks =
        remember(active, today) {
            var longest = 0
            var run = 0
            var last: LocalDate? = null
            for (day in active) {
                run = if (last?.plusDays(1) == day) run + 1 else 1
                longest = max(longest, run)
                last = day
            }
            longest to (if (last == today || last == today.minusDays(1)) run else 0)
        }
    DshaCard(spacing = 10.dp) {
        val workTokens = AssistantState.totalTokens
        val chatTokens = remember(chatDaily) { chatDaily.values.sum() }
        val allTokens = workTokens + chatTokens
        val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
        val workColor = if (dark) Color(0xff82aaf2) else Color(0xff5485d9)
        val chatColor = if (dark) Color(0xff80c1ae) else Color(0xff6da897)
        Text(
            "累计 Token 数",
            style = PrismTypography.footnote,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            usageCount(allTokens),
            style = PrismTypography.pageTitle.copy(fontSize = 34.sp, lineHeight = 40.sp),
        )
        Row(
            Modifier.fillMaxWidth()
                .height(6.dp)
                .clip(ContinuousShape(3.dp))
                .background(settingsInsetColor),
        ) {
            if (workTokens > 0)
                Spacer(Modifier.weight(workTokens.toFloat()).fillMaxHeight().background(workColor))
            if (chatTokens > 0)
                Spacer(Modifier.weight(chatTokens.toFloat()).fillMaxHeight().background(chatColor))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SourceTotal("Work", workTokens, allTokens, workColor)
            SourceTotal("Chat · 本机", chatTokens, allTokens, chatColor)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Metric("单日 Token 峰值", usageCount(combined.values.maxOrNull()))
        val duration =
            remember(workSessions) {
                workSessions.maxOfOrNull { it.usage.longestMillis } ?: 0
            }
        val minutes = duration / 60_000
        val time =
            when {
                duration == 0L -> "—"
                minutes == 0L -> "不足 1 分钟"
                minutes < 60 -> "$minutes 分钟"
                else -> (minutes / 60).toString() + " 小时 " + (minutes % 60) + " 分"
            }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileStat("单日 Work Token 峰值", usageCount(workDaily.values.maxOrNull()), inset = true)
            ProfileStat("单日 Chat Token 峰值", usageCount(chatDaily.values.maxOrNull()), inset = true)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            ProfileStat("最长任务用时", time)
            ProfileStat("最长连续天数", streaks.first.toString() + " 天")
            ProfileStat("当前连续天数", streaks.second.toString() + " 天")
        }
    }
    DataChoices(listOf("全部", "Work", "Chat"), source, title = "用量明细") { source = it }
    val navigate by rememberUpdatedState(LocalSettingsNavigation.current)
    val currentChat by rememberUpdatedState(chat)
    fun visit(c: Conversation) {
        AssistantState.appMode = "work"
        AssistantState.select(c.id)
        navigate("conversation")
    }
    var heat by rememberSaveable { mutableStateOf("每天") }
    DshaCard {
        DataChoices(listOf("每天", "每周", "累计总量"), heat, title = "Token 活动") { heat = it }
        ActivityHeatmap(today, daily, chatDaily, heat, source)
    }
    var span by rememberSaveable { mutableIntStateOf(7) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var group by rememberSaveable { mutableStateOf("按功能") }
    val end = today.minusDays(offset.toLong() * span)
    val first = end.minusDays(span.toLong() - 1)
    val dates = remember(first, end) { (0 until span).map { first.plusDays(it.toLong()) } }
    val period = remember(days, dates) { dates.flatMap { days[it].orEmpty() } }
    val buckets =
        remember(period, group) {
            period
                .filter { it.calls > 0 || it.tokens > 0 }
                .groupBy {
                    when (group) {
                        "按模型" -> it.model
                        "按来源" ->
                            when (it.kind) {
                                "Chat 对话" -> "Chat"
                                "会话" -> "Work · 主会话"
                                "子 Agent" -> "子任务"
                                else -> "后台请求"
                            }
                        else -> usageFunctionName(it.kind)
                    }
                }
        }
    DshaCard {
        Text("用量历史记录", style = PrismTypography.headline)
        DataChoices(listOf("7 天", "30 天"), span.toString() + " 天") {
            span = it.substringBefore(" ").toInt()
            offset = 0
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SmallIcon(AppIcons.ArrowBack, "上一周期") { offset++ }
            Text(
                first.format(shortDate) + " – " + end.format(shortDate),
                style = PrismTypography.footnote,
            )
            DshaIconButton("下一周期", { offset-- }, enabled = offset > 0, size = 36.dp) {
                Icon(AppIcons.ChevronRight, null, Modifier.size(16.dp))
            }
        }
        DataChoices(listOf("按功能", "按模型", "按来源"), group) { group = it }
        UsageChart(dates, buckets, false)
        if (group == "按功能") {
            val functions =
                (listOf("预测消息") + Operation.tools.map { usageFunctionName(it.title) }).distinct()
            functions.filter { it !in buckets }.forEach { Metric(it, "暂无记录") }
        }
    }
    val ranked =
        remember(sessions, activity, source, first, end) {
            val firstDay = first.toString()
            val lastDay = end.toString()
            sessions.map { session ->
                UsageRankEntry(
                    session.title,
                    "Work",
                    session.usage.history.sumOf {
                        if (it.day in firstDay..lastDay) it.tokens else 0L
                    },
                    { visit(session.conversation) },
                )
            } +
                if (source == "Work") emptyList()
                else
                    activity
                        .filter { it.getString("day") in firstDay..lastDay }
                        .groupBy { it.getString("room") }
                        .map { (room, records) ->
                            UsageRankEntry(
                                records.first().getString("name"),
                                "Chat",
                                records.sumOf { it.getLong("tokens") },
                                {
                                    currentChat.select("local")
                                    currentChat.open(room)
                                    AssistantState.appMode = "chat"
                                    AssistantState.persist()
                                    navigate("conversation")
                                },
                            )
                        }
        }
    UsageRanking(ranked, first.format(shortDate) + " – " + end.format(shortDate))
    val messageBuckets =
        remember(period) {
            period.filter { it.kind == "消息" || it.kind == "Chat 对话" }.groupBy { it.model }
        }
    val toolBuckets =
        remember(period) {
            period.filter { it.kind.contains("/") }.groupBy { it.kind.substringBefore("/") }
        }
    for ((label, subsets) in listOf("工具活动" to toolBuckets, "消息" to messageBuckets)) {
        DshaCard {
            Text(label, style = PrismTypography.headline)
            UsageChart(dates, subsets, true)
        }
    }
    DshaCard {
        Text("洞察", style = PrismTypography.headline)
        Metric("会话数", sessions.size.toString())
        Metric("项目数", AssistantState.projects.size.toString())
        val mostUsedPlugin =
            remember(rows) {
                rows
                    .filter { it.kind.startsWith("插件/") }
                    .groupBy { it.kind.substringAfter("/") }
                    .mapValues { it.value.sumOf { b -> b.events } }
                    .maxByOrNull { it.value }
                    ?.let { it.key + " · " + it.value } ?: "—"
            }
        val skillEvents =
            remember(rows) {
                rows.sumOf { if (it.kind.startsWith("技能/")) it.events else 0L }
            }
        Metric("最常用插件", mostUsedPlugin)
        Metric("技能读取次数", usageCount(skillEvents))
    }
}

@Composable
private fun RowScope.SourceTotal(label: String, count: Long, total: Long, color: Color) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Spacer(Modifier.size(7.dp).background(color, ContinuousShape(4.dp)))
            Text(
                label,
                style = PrismTypography.footnote,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(usageCount(count), style = PrismTypography.headline)
        if (total > 0)
            Text(
                usagePercent(count.toFloat() / total),
                style = PrismTypography.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
    }
}

@Composable
private fun RowScope.ProfileStat(label: String, value: String, inset: Boolean = false) {
    val background =
        if (inset)
            Modifier.clip(ContinuousShape(12.dp)).background(settingsInsetColor).padding(9.dp)
        else Modifier
    Column(Modifier.weight(1f).then(background), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (!inset) Text(value, style = PrismTypography.headline)
        Text(
            label,
            style = PrismTypography.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (inset) Text(value, style = PrismTypography.headline)
    }
}

@Composable
private fun EmptyData() =
    Text(
        "暂无记录",
        Modifier.padding(14.dp),
        style = PrismTypography.footnote,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

@Composable
private fun DataChoices(
    options: List<String>,
    selected: String,
    title: String? = null,
    pick: (String) -> Unit,
) {
    val group: @Composable () -> Unit = {
        Row(
            (if (title == null) Modifier.fillMaxWidth() else Modifier)
                .selectableGroup()
                .clip(ContinuousShape(12.dp))
                .background(settingsInsetColor)
                .padding(3.dp),
        ) {
            options.forEach { value ->
                Box(
                    (if (title == null) Modifier.weight(1f) else Modifier)
                        .clip(ContinuousShape(9.dp))
                        .background(if (value == selected) settingsCardColor else Color.Transparent)
                        .selectable(value == selected, role = Role.Tab) { pick(value) }
                        .heightIn(min = if (title == null) 38.dp else 32.dp)
                        .padding(horizontal = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        value,
                        style = PrismTypography.footnote,
                        color =
                            if (value == selected) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    if (title == null) group()
    else
        Layout(
            modifier = Modifier.fillMaxWidth(),
            content = {
                Text(title, Modifier.semantics { heading() }, style = PrismTypography.headline)
                group()
            },
        ) { children, constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val label = children[0].measure(loose)
            val tabs = children[1].measure(loose)
            val gap = 6.dp.roundToPx()
            val inline = label.width + gap + tabs.width <= constraints.maxWidth
            val height =
                if (inline) maxOf(label.height, tabs.height) else label.height + gap + tabs.height
            layout(constraints.maxWidth, height) {
                label.placeRelative(0, if (inline) (height - label.height) / 2 else 0)
                tabs.placeRelative(
                    if (inline) constraints.maxWidth - tabs.width else 0,
                    if (inline) (height - tabs.height) / 2 else label.height + gap,
                )
            }
        }
}

@Composable
private fun ActivityHeatmap(
    today: LocalDate,
    daily: Map<LocalDate, Long>,
    chatDaily: Map<LocalDate, Long>,
    mode: String,
    source: String,
) {
    val first = today.minusYears(1).plusDays(1)
    val weeks =
        remember(first, today) {
            val monday = first.minusDays((first.dayOfWeek.value - 1).toLong())
            generateSequence(monday) { it.plusWeeks(1) }.takeWhile { it <= today }.toList()
        }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = weeks.lastIndex)
    val scope = rememberCoroutineScope()
    var selectedDay by
        rememberSaveable(today.toEpochDay()) { mutableLongStateOf(today.toEpochDay()) }
    val selected = LocalDate.ofEpochDay(selectedDay)
    val dayMode = mode == "每天"
    val weekly =
        remember(weeks, daily, first, today, mode) {
            var running = daily.filterKeys { it < first }.values.sum()
            weeks.map { week ->
                val sum =
                    (0L..6L)
                        .map(week::plusDays)
                        .filter { it in first..today }
                        .sumOf { daily[it] ?: 0L }
                running += sum
                if (mode == "累计总量") running else sum
            }
        }
    val peak =
        if (dayMode) {
            remember(daily, first, today) {
                daily.filterKeys { it in first..today }.values.maxOrNull()
            }
        } else weekly.maxOrNull()
    val scale = (peak ?: 0L).coerceAtLeast(1L).toFloat()
    val weekStart = selected.minusDays((selected.dayOfWeek.value - 1).toLong())
    val from =
        when (mode) {
            "累计总量" -> LocalDate.MIN
            "每周" -> maxOf(first, weekStart)
            else -> selected
        }
    val until = if (dayMode) selected else minOf(today, weekStart.plusDays(6))
    fun sumInRange(values: Map<LocalDate, Long>) =
        values.entries.sumOf { (day, count) -> if (day in from..until) count else 0L }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "过去 12 个月",
            Modifier.weight(1f),
            style = PrismTypography.footnote,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            Modifier.clip(ContinuousShape(8.dp))
                .clickable(role = Role.Button) {
                    selectedDay = today.toEpochDay()
                    scope.launch { list.scrollToItem(weeks.lastIndex) }
                }
                .heightIn(min = 44.dp)
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                "回到最近日期",
                style = PrismTypography.footnote,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
    val cell = 16.dp
    val gap = 4.dp
    val pitch = cell + gap
    val axisStyle = PrismTypography.caption.copy(fontSize = 10.sp, lineHeight = 12.sp)
    val monthHeight =
        maxOf(18.dp, with(androidx.compose.ui.platform.LocalDensity.current) { 13.sp.toDp() })
    val colors =
        if (MaterialTheme.colorScheme.surface.luminance() < .5f) darkHeatColors else lightHeatColors
    Row(Modifier.fillMaxWidth().testTag("usage-heatmap")) {
        if (dayMode)
            Column(Modifier.padding(end = 6.dp)) {
                Spacer(Modifier.height(monthHeight))
                listOf("一", "", "三", "", "五", "", "日").forEach { label ->
                    Box(Modifier.height(pitch), contentAlignment = Alignment.CenterStart) {
                        Text(
                            label,
                            Modifier.clearAndSetSemantics {},
                            maxLines = 1,
                            style = axisStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        LazyRow(state = list, modifier = Modifier.weight(1f)) {
            items(weeks.size, key = { weeks[it].toEpochDay() }) { index ->
                val week = weeks[index]
                val end = minOf(today, week.plusDays(6))
                Column(
                    Modifier.width(if (dayMode) pitch else 30.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(monthHeight),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (index == 0 || end.monthValue != week.minusDays(1).monthValue)
                            Text(
                                end.monthValue.toString() + "月",
                                Modifier.wrapContentWidth(Alignment.Start, unbounded = true),
                                maxLines = 1,
                                softWrap = false,
                                style = axisStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                    }
                    if (dayMode)
                        for (offset in 0L..6L) {
                            val day = week.plusDays(offset)
                            if (day !in first..today) Spacer(Modifier.size(pitch))
                            else {
                                val n = daily[day] ?: 0L
                                val chosen = day == selected
                                val level =
                                    if (n == 0L) 0 else ceil(n / scale * 4).toInt().coerceIn(1, 4)
                                Box(
                                    Modifier.size(pitch)
                                        .selectable(chosen, role = Role.Button) {
                                            selectedDay = day.toEpochDay()
                                        }
                                        .semantics {
                                            contentDescription = "$day，" + usageCount(n) + " Token"
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val shape = ContinuousShape(4.dp)
                                    if (chosen)
                                        Spacer(
                                            Modifier.size(cell + 3.dp)
                                                .border(
                                                    1.dp,
                                                    MaterialTheme.colorScheme.primary,
                                                    shape,
                                                ),
                                        )
                                    Spacer(Modifier.size(cell).background(colors[level], shape))
                                }
                            }
                        }
                    else {
                        val n = weekly[index]
                        val chosen = selected in week..end
                        val label =
                            if (mode == "累计总量") "截至 " + end
                            else maxOf(first, week).toString() + " 至 " + end
                        Box(
                            Modifier.size(width = 30.dp, height = 126.dp)
                                .selectable(chosen, role = Role.Button) {
                                    selectedDay = end.toEpochDay()
                                }
                                .semantics {
                                    contentDescription = label + "，" + usageCount(n) + " Token"
                                },
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Box(
                                Modifier.width(19.dp)
                                    .height((n / scale * 116).dp.coerceAtLeast(2.dp))
                                    .background(
                                        if (chosen) MaterialTheme.colorScheme.onSurface
                                        else palette[0],
                                        ContinuousShape(4.dp),
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }
    if (dayMode)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "左右滑动查看历史",
                Modifier.weight(1f),
                style = PrismTypography.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("少", style = PrismTypography.caption)
            colors.forEach { color ->
                Spacer(
                    Modifier.padding(start = 3.dp)
                        .size(9.dp)
                        .background(color, ContinuousShape(2.dp)),
                )
            }
            Text("多", Modifier.padding(start = 3.dp), style = PrismTypography.caption)
        }
    val total = sumInRange(daily)
    val label =
        when (mode) {
            "累计总量" -> "截至 " + until
            "每周" -> from.format(shortDate) + " – " + until.format(shortDate)
            else -> selected.toString()
        }
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        Metric(label, usageCount(total) + " Token")
        if (source == "全部") {
            val chat = sumInRange(chatDaily)
            Text(
                "Work " + usageCount(total - chat) + " · Chat " + usageCount(chat),
                style = PrismTypography.footnote,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UsageChart(
    dates: List<LocalDate>,
    groups: Map<String, List<UsageBucket>>,
    line: Boolean,
) {
    val series =
        remember(dates, groups, line) {
            groups
                .mapValues { (_, rows) ->
                    val byDay = rows.groupBy { it.day }
                    dates.map { day ->
                        byDay[day.toString()].orEmpty().sumOf { if (line) it.events else it.tokens }
                    }
                }
                .entries
                .sortedByDescending { it.value.sum() }
        }
    if (series.isEmpty()) {
        EmptyData()
        return
    }
    val peak =
        dates.indices
            .maxOf { i -> if (line) series.maxOf { it.value[i] } else series.sumOf { it.value[i] } }
            .coerceAtLeast(1)
    var picked by remember(dates, groups) { mutableIntStateOf(-1) }
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(
        Modifier.fillMaxWidth()
            .height(104.dp)
            .pointerInput(dates) {
                detectTapGestures {
                    picked = (it.x * dates.size / size.width).toInt().coerceIn(dates.indices)
                }
            }
            .semantics { contentDescription = "峰值 " + usageCount(peak) },
    ) {
        val step = size.width / dates.size
        for (i in 0..2) drawLine(
            gridColor,
            Offset(0f, size.height * i / 2),
            Offset(size.width, size.height * i / 2),
            1f,
        )
        if (picked >= 0) drawRect(WhaleTint, Offset(picked * step, 0f), Size(step, size.height))
        val stack = FloatArray(dates.size) { size.height }
        series.forEachIndexed { j, entry ->
            val color = palette[j % palette.size]
            var last: Offset? = null
            entry.value.forEachIndexed { i, v ->
                val h = size.height * (v.toDouble() / peak).toFloat()
                val point = Offset((i + .5f) * step, size.height - h)
                if (line) {
                    last?.let { drawLine(color, it, point, 2.dp.toPx()) }
                    last = point
                } else if (h > 0) {
                    stack[i] -= h
                    drawRect(color, Offset((i + .16f) * step, stack[i]), Size(step * .68f, h))
                }
            }
        }
    }
    Metric(dates.first().format(shortDate), dates.last().format(shortDate))
    if (picked >= 0) Metric(dates[picked].toString(), usageCount(series.sumOf { it.value[picked] }))
    val sum = series.sumOf { it.value.sum() }
    series.forEachIndexed { i, entry ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spacer(Modifier.size(8.dp).background(palette[i % palette.size], ContinuousShape(4.dp)))
            val amount = entry.value.sum()
            Metric(
                entry.key,
                if (!line && amount == 0L && groups[entry.key].orEmpty().sumOf { it.calls } > 0)
                    "${groups[entry.key].orEmpty().sumOf { it.calls }} 次 · 未返回 Token"
                else
                    usageCount(amount) +
                        if (!line && sum > 0) " · " + usagePercent(amount.toFloat() / sum) else "",
            )
        }
    }
}

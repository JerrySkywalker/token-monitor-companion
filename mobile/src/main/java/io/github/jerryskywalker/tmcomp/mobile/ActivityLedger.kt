package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.*
import java.time.LocalDate
import java.time.Year
import java.time.format.DateTimeFormatter

internal enum class ActivityPanel(val label: String) {
    TREND("趋势"), CALENDAR("贡献日历"), SESSIONS("会话"), MODELS("模型"), PROJECTS("项目"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActivityPanels(selected: ActivityPanel, select: (ActivityPanel) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ActivityPanel.entries.forEach { panel ->
            FilterChip(panel == selected, { select(panel) }, { Text(panel.label, maxLines = 1) })
        }
    }
}

internal fun Snapshot.calendarRows(device: String? = null): Map<String, TrendDay> {
    if (device == null) return analytics?.calendar?.merged(history) ?: history.associateBy { it.date }
    val rows = analytics?.deviceDaily?.get(device).orEmpty().associateBy { it.date }
    val date = relay?.sources?.firstOrNull { it.key == device }?.day
    return rows.withDayTotal(date, collectors.firstOrNull { it.key == device }?.today)
}

private fun Map<String, TrendDay>.withDayTotal(date: String?, total: Period?): Map<String, TrendDay> {
    if (date == null || total == null || (total.tokens == null && total.costUsd == null)) return this
    val older = this[date]
    return this + (date to TrendDay(date, total.tokens ?: older?.tokens, total.costUsd ?: older?.costUsd,
        total.tools.ifEmpty { older?.tools.orEmpty() }, total.models.ifEmpty { older?.models.orEmpty() }, older?.activeTimeMs))
}

@Composable
internal fun ContributionPreview(snapshot: Snapshot, device: String?) {
    val today = LocalDate.now()
    val rows = snapshot.calendarRows(device)
    val start = today.minusDays(83)
    val counts = calendarCounts(rows.values.filter { it.date >= start.toString() }, today)
    ContributionGrid(start, today, rows, false, null, {})
    Text("近 12 周 · ${counts.active} 天有用量", style = MaterialTheme.typography.labelSmall)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContributionScreen(snapshot: Snapshot?, device: String?, selected: String?, selectedTotals: Period?,
    onSelect: (String?) -> Unit, onDay: (String) -> Unit) {
    if (snapshot == null) {
        Text("等待 Hub 历史数据")
        return
    }
    val rows = remember(snapshot, device, selected, selectedTotals) {
        snapshot.calendarRows(device).withDayTotal(selected, selectedTotals)
    }
    if (rows.values.none { it.tokens != null || it.costUsd != null }) Text("Hub 暂未上报历史")
    val today = LocalDate.now()
    val fullHistory = device == null && snapshot.analytics?.calendar?.lifetimeComplete == true
    val oldest = rows.keys.minOrNull()?.take(4)?.toIntOrNull() ?: today.year
    var cost by rememberSaveable { mutableStateOf(false) }
    var dailyBars by rememberSaveable { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf(StackBy.TOTAL) }
    var year by rememberSaveable { mutableStateOf<Int?>(null) }
    var short by rememberSaveable { mutableStateOf(false) }
    var showMonthly by rememberSaveable { mutableStateOf(false) }
    val currentSelection = selected.asUsageDay()?.takeIf { !it.isAfter(today) }
    val chosenYear = year.takeIf { fullHistory }
        ?: currentSelection?.takeIf { it.isBefore(today.minusDays(if (short) 90 else 364)) }?.year
    val end = chosenYear?.let { if (it == today.year) today else Year.of(it).atMonth(12).atEndOfMonth() } ?: today
    val rollingStart = end.minusDays(if (short) 90 else 364)
    val start = chosenYear?.let { Year.of(it).atDay(1) } ?: rollingStart
    val dates = remember(start, end, rows) {
        rows.values.filter { it.date in start.toString()..end.toString() }
    }
    val counts = remember(dates, end) { calendarCounts(dates, end) }
    val selectedDate = currentSelection?.takeIf { it in start..end } ?: end
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(!dailyBars, { dailyBars = false }, { Text("贡献热力图") })
        FilterChip(dailyBars, { dailyBars = true }, { Text("每日用量柱状图") })
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(!cost, { cost = false }, { Text("Tokens") })
        FilterChip(cost, { cost = true }, { Text("预估成本") })
        if (chosenYear == null) FilterChip(short, { short = !short }, { Text(if (short) "近 13 周" else "近 365 天") })
        if (fullHistory) {
            TextButton({ year = ((chosenYear ?: today.year) - 1).coerceAtLeast(oldest.coerceAtMost(today.year)) },
                enabled = (chosenYear ?: today.year) > oldest) { Text("上一年") }
            if (chosenYear != null) TextButton({ year = if (chosenYear < today.year) chosenYear + 1 else null }) {
                Text(if (chosenYear < today.year) "下一年" else "最近")
            }
        }
    }
    Text("${start.format(DateTimeFormatter.ISO_LOCAL_DATE)} 至 $end", style = MaterialTheme.typography.labelMedium)
    if (dailyBars) {
        TrendStackChoices(group) { group = it }
        val barsEnd = minOf(end, selectedDate.plusDays(15))
        val barsStart = maxOf(start, barsEnd.minusDays(30))
        val days = remember(barsStart, barsEnd, rows) {
            generateSequence(barsStart) { it.plusDays(1).takeIf { next -> next <= barsEnd } }
                .map { rows[it.toString()] ?: TrendDay(it.toString()) }.toList()
        }
        DailyUsageBars(days, group, snapshot.modelPresentation, cost, selectedDate.toString()) { onSelect(it) }
    } else ContributionGrid(start, end, rows, cost, selectedDate) { onSelect(it.toString()) }
    Text(if (dailyBars) "柱形显示最近 31 日内的记录，灰点为缺样，短线为零用量。"
        else "灰色为缺样，空心为零用量。", style = MaterialTheme.typography.labelSmall)
    SettingsGroup {
        LedgerLine("活跃天数", counts.active.toString(), Modifier.padding(horizontal = 14.dp))
        LedgerLine("截至范围结束的连续天数", counts.currentStreak.toString(), Modifier.padding(horizontal = 14.dp))
        LedgerLine("范围内最长连续天数", counts.longestStreak.toString(), Modifier.padding(horizontal = 14.dp))

    }
    UsageDatePicker(snapshot, selected) { day ->
        year = null
        onSelect(day)
    }
    val row = rows[selectedDate.toString()]
    val focused = selectedTotals.takeIf { selectedDate == currentSelection }
    SettingsHeading(selectedDate.toString())
    LedgerLine("Tokens", displayNumber(focused?.tokens ?: row?.tokens))
    LedgerLine("预估成本", money(focused?.costUsd ?: row?.costUsd))
    TextButton({ onDay(selectedDate.toString()) }) { Text("查看当天会话与项目") }
    snapshot.analytics?.historySummary?.takeIf { device == null && it.complete }?.activeDays?.let {
        LedgerLine("累计活跃天数", displayNumber(it))
    }
    row?.activeTimeMs?.let { LedgerLine("活跃时间", "${it / 60_000} 分钟") }
    if (focused?.tokens == null && focused?.costUsd == null && row?.tokens == null && row?.costUsd == null) Text("该日缺少上报")
    (focused?.tools ?: row?.tools.orEmpty()).take(12).forEach { LedgerLine(it.label, displayNumber(it.tokens)) }
    val models = focused?.models ?: row?.models.orEmpty()
    if (models.isNotEmpty()) {
        SettingsHeading("模型")
        models.take(12).forEach { LedgerLine(it.label, displayNumber(it.tokens)) }
    }
    val monthly = if (device == null) snapshot.analytics?.monthly.orEmpty() else emptyList()
    if (monthly.isNotEmpty()) {
        TextButton({ showMonthly = !showMonthly }) { Text(if (showMonthly) "收起月度汇总" else "月度汇总") }
        if (showMonthly) {
            SettingsHeading("按月汇总")
            snapshot.analytics?.historySummary?.let { summary ->
                LedgerLine("已记录 Tokens", displayNumber(summary.tokens))
                LedgerLine("已记录成本", money(summary.cost))
                summary.activeTimeMs?.let { LedgerLine("已记录活跃时长", "${it / 60_000} 分钟") }
            }
            var months by rememberSaveable { mutableIntStateOf(12) }
            monthly.sortedByDescending { it.date }.take(months).forEach { item ->
                LedgerLine(item.date, "${displayNumber(item.tokens)} Tokens · ${money(item.costUsd)}")
            }
            if (monthly.size > months) TextButton({ months += 12 }) { Text("显示更多月份") }
        }
    }
    if (snapshot.stale) Text("当前使用缓存", style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun ContributionGrid(start: LocalDate, end: LocalDate, rows: Map<String, TrendDay>, cost: Boolean,
    selected: LocalDate?, select: (LocalDate) -> Unit) {
    val offset = start.dayOfWeek.value - 1
    val count = (end.toEpochDay() - start.toEpochDay()).toInt() + 1
    val columns = (offset + count + 6) / 7
    val values = remember(start, count, rows, cost) {
        List(count) { offset ->
            val row = rows[start.plusDays(offset.toLong()).toString()]
            if (cost) row?.costUsd else row?.tokens?.toDouble()
        }
    }
    val maximum = values.filterNotNull().maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
    val colors = MaterialTheme.colorScheme
    val onSelect by rememberUpdatedState(select)
    val touch = if (selected == null) Modifier else Modifier.pointerInput(start, end, columns) {
        detectTapGestures { point ->
            val column = (point.x * columns / size.width).toInt()
            val day = (point.y * 7 / size.height).toInt()
            val index = column * 7 + day - offset
            if (index in 0 until count) onSelect(start.plusDays(index.toLong()))
        }
    }
    Canvas(Modifier.fillMaxWidth().height(if (columns > 24) 62.dp else 84.dp).then(touch)
        .semantics { contentDescription = "贡献日历 · $start 至 $end" }) {
        val w = size.width / columns
        val h = size.height / 7
        val gap = 1.dp.toPx().coerceAtMost(w / 4)
        values.forEachIndexed { index, value ->
            val cell = index + offset
            val x = cell / 7 * w
            val y = cell % 7 * h
            val isSelected = selected == start.plusDays(index.toLong())
            val color = when {
                value == null -> colors.outlineVariant
                value <= 0.0 -> colors.surface
                else -> lerp(colors.secondaryContainer, colors.primary, (value / maximum).toFloat().coerceIn(.15f, 1f))
            }
            drawRoundRect(color, Offset(x, y), Size(w - gap, h - gap), CornerRadius(1.5.dp.toPx()))
            if (isSelected || value == 0.0) drawRoundRect(if (isSelected) colors.onSurface else colors.outline,
                Offset(x, y), Size(w - gap, h - gap), CornerRadius(1.5.dp.toPx()),
                style = androidx.compose.ui.graphics.drawscope.Stroke(if (isSelected) 1.5.dp.toPx() else .6.dp.toPx()))
        }
    }
}

@Composable
internal fun SessionsScreen(snapshot: Snapshot?, device: String?, liveTitles: Map<String, String>, hub: Hub?,
    initialRange: Range, day: String? = null, showTitles: Boolean = true,
    selectedResult: RelayLoad<RelayPeriodData>? = null) {
    val chosen = day?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    var period by rememberSaveable(initialRange, day) { mutableStateOf(
        if (chosen != null) RelayPeriod.DAY else initialRange.relayPeriod().takeUnless { it == RelayPeriod.ALL_TIME } ?: RelayPeriod.MONTH)
    }
    var query by rememberSaveable { mutableStateOf("") }
    var tool by rememberSaveable(period, device) { mutableStateOf<String?>(null) }
    var order by rememberSaveable { mutableStateOf(SessionSort.RECENT) }
    var selected by rememberSaveable(device, period, day) { mutableStateOf<String?>(null) }
    var grouped by rememberSaveable { mutableStateOf(true) }
    val analytics = snapshot?.analytics
    val inline = if (device == null) analytics?.sessions?.get(period.name.lowercase())
        else analytics?.deviceSessions?.get(device)?.get(period.name.lowercase())
    val result = if (period == RelayPeriod.DAY && selectedResult != null) selectedResult else relayPeriodView(hub, snapshot, device, period, chosen)
    val window = result.data?.sessions?.takeIf { it.supported && (result.data.pagedSources > 0 || inline == null) } ?: inline
    val rows = window?.rows.orEmpty()
    val pagedTitles = if (showTitles && !result.loading && result.error == null)
        rows.mapNotNull { row -> row.title?.let { row.key to it } }.toMap() else emptyMap()
    val visibleNames = pagedTitles + liveTitles
    val now by produceState(java.time.Instant.now()) {
        while (true) {
            value = java.time.Instant.now()
            kotlinx.coroutines.delay(10_000)
        }
    }
    if (chosen == null) RelayPeriodTabs(period, RelayPeriod.entries.filterNot { it == RelayPeriod.ALL_TIME || it == RelayPeriod.DAY }) { period = it }
    if (period == RelayPeriod.DAY && chosen != null) SettingsHeading(chosen.toString())
    RelayCoverage(result)
    val availableTools = remember(rows) { rows.map { it.tool }.distinct().sortedBy(::toolLabel) }
    if (availableTools.isNotEmpty() && selected == null) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(tool == null, { tool = null }, { Text("全部工具") })
            availableTools.forEach { id -> FilterChip(tool == id, { tool = id }, { Text(toolLabel(id)) }) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SessionSort.entries.forEach { item -> FilterChip(order == item, { order = item }, { Text(item.label) }) }
        }
        val subset = rows.filter { it.tool == tool }
        if (tool != null && subset.isNotEmpty()) {
            LedgerLine("工具小计", "${displayNumber(subset.mapNotNull { it.tokens }.sum())} Tokens")
        }
    }
    if (window?.supported != true) {
        if (!result.loading) Text(if (snapshot == null) "等待 Hub 快照" else "此范围暂无 Hub 会话明细")
        return
    }
    if (window.omitted > 0) Text("有 ${window.omitted} 条会话明细未传到手机", style = MaterialTheme.typography.labelMedium)
    val groups = remember(rows, grouped, order) {
        val items = if (grouped) groupSessions(rows) else rows.map { SessionGroup(listOf(it)) }
        val recent = compareByDescending<SessionGroup> { it.members.maxOf { row -> row.lastUsedAt.orEmpty() } }
        val sorted = when (order) {
            SessionSort.RECENT -> recent
            SessionSort.TOKENS -> compareByDescending<SessionGroup> { it.tokens ?: -1 }.then(recent)
            SessionSort.COST -> compareByDescending<SessionGroup> { it.costUsd ?: -1.0 }.then(recent)
        }
        items.sortedWith(sorted.thenBy { it.first.key })
    }
    val current = groups.firstOrNull { it.first.key == selected }
    if (current != null) {
        androidx.activity.compose.BackHandler { selected = null }
        TextButton({ selected = null }) { Text("返回会话列表") }
        if (current.members.size > 1) {
            SettingsHeading("关联会话 · ${current.members.size} 条")
            LedgerLine("合计 Tokens", displayNumber(current.tokens))
            LedgerLine("合计预估成本", money(current.costUsd))
        }
        current.members.forEach { row ->
            key(row.key) {
                SessionDetail(row.copy(title = visibleNames[row.key]), snapshot?.collectors.orEmpty(), now)
                if (period == RelayPeriod.TODAY) SessionLiveRate(snapshot, row, now)
            }
        }
        return
    }
    if (rows.isEmpty()) {
        Text("此范围没有会话")
        return
    }
    FilterChip(grouped, { grouped = !grouped }, { Text("合并关联会话") })
    OutlinedTextField(query, { query = it }, label = { Text("搜索标题、工具、项目、模型或 ID") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    val filtered = remember(groups, query, tool, visibleNames) {
        val term = query.trim()
        groups.filter { group -> group.members.any { row ->
            (tool == null || tool == row.tool) &&
                (term.isEmpty() || (listOf(row.tool, toolLabel(row.tool), row.project, row.sessionId, visibleNames[row.key], row.latestModel) +
                    row.models.map { it.label }).any { value -> value?.contains(term, ignoreCase = true) == true })
        } }
    }
    var limit by rememberSaveable(period, query, tool, device, day) { mutableIntStateOf(24) }
    filtered.take(limit).forEach { group ->
        val row = group.first
        val status = if (period == RelayPeriod.TODAY && snapshot?.stale != true) row.sessionState(now).label else null
        val summary = listOfNotNull(sessionSupportingText(row, snapshot?.collectors.orEmpty()).takeIf { it.isNotBlank() },
            status, "${group.members.size} 条关联".takeIf { group.members.size > 1 }).joinToString(" · ")
        SettingsGroup {
            SettingRow(visibleNames[row.key] ?: row.project ?: "${toolLabel(row.tool)} · ${row.sessionId.takeLast(12)}",
                summary, value = displayCompactTokens(group.tokens), onClick = { selected = row.key })
        }
    }
    if (filtered.isEmpty()) Text("没有匹配的会话")
    else if (filtered.size > limit) TextButton({ limit += 24 }) { Text("显示更多") }
}

private enum class SessionSort(val label: String) { RECENT("最近活动"), TOKENS("用量"), COST("费用") }

internal fun Range.relayPeriod(): RelayPeriod = when (this) {
    Range.WEEK -> RelayPeriod.WEEK
    Range.LAST_7 -> RelayPeriod.LAST7
    Range.LAST_30 -> RelayPeriod.LAST30
    Range.MONTH -> RelayPeriod.MONTH
    Range.TOTAL, Range.YEAR, Range.LAST_365 -> RelayPeriod.ALL_TIME
    else -> RelayPeriod.TODAY
}

private fun sessionSupportingText(row: SessionUsage, collectors: List<Collector>): String =
    listOfNotNull(row.project, row.lastUsedAt?.let(::displayClock),
        collectors.filter { it.key in row.deviceKeys }.joinToString(" / ") { it.label }.takeIf { it.isNotEmpty() })
        .joinToString(" · ")

@Composable
internal fun SessionDetail(row: SessionUsage, collectors: List<Collector>, now: java.time.Instant) {
    SettingsHeading(row.title ?: "${toolLabel(row.tool)} · ${row.sessionId.takeLast(12)}")
    val contextTokens = row.context
    val contextLimit = row.contextLimit
    val summary = sessionSupportingText(row, collectors)
    if (summary.isNotBlank()) Text(summary, style = MaterialTheme.typography.bodySmall, maxLines = 2,
        overflow = TextOverflow.Ellipsis)
    SettingsGroup {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            LedgerLine("会话 ID", row.sessionId)
            LedgerLine("工具", toolLabel(row.tool))
            LedgerLine("Tokens", displayNumber(row.tokens))
            LedgerLine("预估成本", money(row.costUsd))
            LedgerLine("状态", row.sessionState(now).label)
            row.activityAt?.let { LedgerLine("状态观测", displayClock(it)) }
            row.startedAt?.let { LedgerLine("开始时间", displayClock(it)) }
            row.latestModel?.let { LedgerLine("最近模型", it) }
            row.reasoningEffort?.let { LedgerLine("推理强度", it) }
            row.kind?.let { LedgerLine("会话类型", it) }
            row.parentSessionId?.let { LedgerLine("父会话", it) }
            if (row.archived) LedgerLine("记录", "已归档")
            if (row.coverage == "observed-only") LedgerLine("覆盖", "仅限源端已观测用量")
            val output = row.timedOutput
            val duration = row.timedDurationMs
            if (output != null && duration != null && duration > 0) {
                LedgerLine("累积平均生成速度", "${displayNumber(output * 1000.0 / duration)} tok/s")
            }
            listOf("输入" to row.input, "缓存读取" to row.cacheRead, "缓存写入" to row.cacheWrite,
                "输出" to row.output, "推理" to row.reasoning, "未计价 Tokens" to row.unpricedTokens,
                "消息数" to row.messageCount).forEach { (label, value) ->
                if (value != null) LedgerLine(label, displayNumber(value))
            }
            val cached = row.cacheRead
            val input = row.input
            if (cached != null && input != null && cached + input > 0) {
                LedgerLine("输入缓存命中率", "${displayNumber(cached * 100.0 / (cached + input))}%")
            }
            row.promptCache?.takeUnless { row.archived }?.expiresAt(now)?.let {
                LedgerLine("提示缓存预计到期", displayClock(it.toString()))
            }
            if (contextTokens != null && contextLimit != null) {
                LedgerLine("上下文", "${displayNumber(contextTokens)} / ${displayNumber(contextLimit)}")
                LedgerLine("上下文剩余", displayNumber((contextLimit - contextTokens).coerceAtLeast(0)))
                ShareBar(contextTokens.toFloat() / contextLimit)
            }
        }
    }
    if (row.models.isNotEmpty()) SettingsHeading("模型")
    row.models.forEach { model ->
        LedgerLine(model.label, displayNumber(model.tokens))
        row.modelComponents[model.key]?.let { part ->
            SettingsGroup {
                Column(Modifier.fillMaxWidth().padding(10.dp)) {
                    LedgerLine("已观测组成", "${displayNumber(part.observed)} / ${displayNumber(model.tokens)}")
                    listOf("输入" to part.input, "缓存读取" to part.cacheRead, "缓存写入" to part.cacheWrite,
                        "输出" to part.output).forEach { (label, amount) ->
                        amount?.let { LedgerLine(label, displayNumber(it)) }
                    }
                }
            }
        }
    }
}

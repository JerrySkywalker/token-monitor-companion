package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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

internal fun Snapshot.calendarRows() = analytics?.calendar?.merged(history) ?: history.associateBy { it.date }

@Composable
internal fun ContributionPreview(snapshot: Snapshot) {
    val today = LocalDate.now()
    val rows = snapshot.calendarRows()
    val start = today.minusDays(83)
    val counts = calendarCounts(rows.values.filter { it.date >= start.toString() }, today)
    ContributionGrid(start, today, rows, false, null, {})
    Text("近 12 周 · ${counts.active} 天有用量", style = MaterialTheme.typography.labelSmall)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContributionScreen(snapshot: Snapshot?) {
    if (snapshot == null) {
        Text("等待 Hub 历史数据")
        return
    }
    val rows = remember(snapshot) { snapshot.calendarRows() }
    if (rows.values.none { it.tokens != null || it.costUsd != null }) {
        Text("Hub 暂未上报历史")
        return
    }
    val today = LocalDate.now()
    val fullHistory = snapshot.analytics?.calendar?.lifetimeComplete == true
    val oldest = rows.keys.minOrNull()?.take(4)?.toIntOrNull() ?: today.year
    var cost by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var year by rememberSaveable { mutableStateOf<Int?>(null) }
    var short by rememberSaveable { mutableStateOf(false) }
    var chooseDate by rememberSaveable { mutableStateOf(false) }
    val chosenYear = year.takeIf { fullHistory }
    val end = chosenYear?.let { if (it == today.year) today else Year.of(it).atMonth(12).atEndOfMonth() } ?: today
    val start = chosenYear?.let { Year.of(it).atDay(1) } ?: end.minusDays(if (short) 90 else 364)
    val dates = remember(start, end, rows) {
        rows.values.filter { it.date in start.toString()..end.toString() }
    }
    val counts = remember(dates, end) { calendarCounts(dates, end) }
    val selectedDate = selected?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?.takeIf { it in start..end } ?: end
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
    ContributionGrid(start, end, rows, cost, selectedDate) { selected = it.toString() }
    Text("缺数据用灰色标示，空心为零用量", style = MaterialTheme.typography.labelSmall)
    SettingsGroup {
        LedgerLine("活跃天数", counts.active.toString(), Modifier.padding(horizontal = 14.dp))
        LedgerLine("截至范围结束的连续天数", counts.currentStreak.toString(), Modifier.padding(horizontal = 14.dp))
        LedgerLine("范围内最长连续天数", counts.longestStreak.toString(), Modifier.padding(horizontal = 14.dp))
        SettingRow("选择日期", value = selectedDate.toString(), onClick = { chooseDate = true })
    }
    val row = rows[selectedDate.toString()]
    SettingsHeading(selectedDate.toString())
    LedgerLine("Tokens", displayNumber(row?.tokens))
    LedgerLine("预估成本", money(row?.costUsd))
    row?.activeTimeMs?.let { LedgerLine("活跃时间", "${it / 60_000} 分钟") }
    if (row?.tokens == null && row?.costUsd == null) Text("该日缺少上报")
    row?.tools.orEmpty().take(12).forEach { LedgerLine(it.label, displayNumber(it.tokens)) }
    if (row?.models.orEmpty().isNotEmpty()) {
        SettingsHeading("模型")
        row?.models.orEmpty().take(12).forEach { LedgerLine(it.label, displayNumber(it.tokens)) }
    }
    if (snapshot.stale) Text("当前使用缓存", style = MaterialTheme.typography.labelSmall)
    if (chooseDate) {
        val state = rememberDatePickerState(initialSelectedDateMillis = selectedDate.toEpochDay() * 86_400_000,
            yearRange = start.year..end.year)
        DatePickerDialog({ chooseDate = false }, confirmButton = {
            TextButton({
                state.selectedDateMillis?.let { selected = LocalDate.ofEpochDay(it / 86_400_000).coerceIn(start, end).toString() }
                chooseDate = false
            }) { Text("确定") }
        }, dismissButton = { TextButton({ chooseDate = false }) { Text("取消") } }) { DatePicker(state) }
    }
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
    val touch = if (selected == null) Modifier else Modifier.pointerInput(start, end, columns) {
        detectTapGestures { point ->
            val column = (point.x * columns / size.width).toInt()
            val day = (point.y * 7 / size.height).toInt()
            val index = column * 7 + day - offset
            if (index in 0 until count) select(start.plusDays(index.toLong()))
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
internal fun SessionsScreen(snapshot: Snapshot?, device: String?, liveTitles: Map<String, String>) {
    var today by rememberSaveable { mutableStateOf(true) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(device) { mutableStateOf<String?>(null) }
    val key = if (today) "today" else "month"
    val analytics = snapshot?.analytics
    val window = if (device == null) analytics?.sessions?.get(key) else analytics?.deviceSessions?.get(device)?.get(key)
    val rows = window?.rows.orEmpty()
    var grouped by rememberSaveable { mutableStateOf(true) }
    val now by produceState(java.time.Instant.now()) {
        while (true) {
            value = java.time.Instant.now()
            kotlinx.coroutines.delay(10_000)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(today, { today = true; selected = null }, { Text("今日") })
        FilterChip(!today, { today = false; selected = null }, { Text("本月") })
        FilterChip(grouped, { grouped = !grouped; selected = null }, { Text("合并关联会话") })
    }
    if (window?.supported != true) {
        Text(if (snapshot == null) "等待 Hub 快照" else "此范围暂无 Hub 会话数据")
        return
    }
    if (window.omitted > 0) Text("部分会话未同步或超出显示范围（${window.omitted} 条）",
        style = MaterialTheme.typography.labelMedium)
    val groups = remember(rows, grouped) { if (grouped) groupSessions(rows) else rows.map { SessionGroup(listOf(it)) } }
    val current = groups.firstOrNull { it.first.key == selected }
    if (current != null) {
        androidx.activity.compose.BackHandler { selected = null }
        TextButton({ selected = null }) { Text("返回会话列表") }
        if (current.members.size > 1) {
            SettingsHeading("关联会话 · ${current.members.size} 条")
            LedgerLine("合计 Tokens", displayNumber(current.tokens))
            LedgerLine("合计预估成本", money(current.costUsd))
        }
        current.members.forEach { row -> SessionDetail(row.copy(title = liveTitles[row.key]), snapshot?.collectors.orEmpty(), now) }
        return
    }
    if (rows.isEmpty()) {
        Text("此范围没有会话")
        return
    }
    OutlinedTextField(query, { query = it }, label = { Text("筛选工具、项目或会话 ID") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    val filtered = remember(groups, query, liveTitles) {
        val term = query.trim()
        groups.filter { group -> term.isEmpty() || group.members.any { row ->
            listOf(row.tool, toolLabel(row.tool), row.project, row.sessionId, liveTitles[row.key]).any { value ->
                value?.contains(term, ignoreCase = true) == true
            }
        } }
    }
    var limit by rememberSaveable(key, query, device) { mutableIntStateOf(24) }
    filtered.take(limit).forEach { group ->
        val row = group.first
        val status = if (today && snapshot?.stale != true) row.sessionState(now).label else null
        val summary = listOfNotNull(sessionSupportingText(row, snapshot?.collectors.orEmpty()).takeIf { it.isNotBlank() },
            status, "${group.members.size} 条关联".takeIf { group.members.size > 1 }).joinToString(" · ")
        SettingsGroup {
            SettingRow(liveTitles[row.key] ?: "${toolLabel(row.tool)} · ${row.sessionId.takeLast(12)}",
                summary, value = displayCompactTokens(group.tokens), onClick = { selected = row.key })
        }
    }
    if (filtered.isEmpty()) Text("没有匹配的会话")
    else if (filtered.size > limit) TextButton({ limit += 24 }) { Text("显示更多") }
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
            LedgerLine("Tokens", displayNumber(row.tokens))
            LedgerLine("预估成本", money(row.costUsd))
            LedgerLine("状态", row.sessionState(now).label)
            row.latestModel?.let { LedgerLine("最近模型", it) }
            row.reasoningEffort?.let { LedgerLine("推理强度", it) }
            val output = row.timedOutput
            val duration = row.timedDurationMs
            if (output != null && duration != null && duration > 0) {
                LedgerLine("估算生成速率", "${displayNumber(output * 1000.0 / duration)} tok/s")
            }
            listOf("输入" to row.input, "缓存读取" to row.cacheRead, "缓存写入" to row.cacheWrite,
                "输出" to row.output, "推理" to row.reasoning, "未计价 Tokens" to row.unpricedTokens).forEach { (label, value) ->
                if (value != null) LedgerLine(label, displayNumber(value))
            }
            if (contextTokens != null && contextLimit != null) {
                LedgerLine("上下文", "${displayNumber(contextTokens)} / ${displayNumber(contextLimit)}")
                ShareBar(contextTokens.toFloat() / contextLimit)
            }
        }
    }
    if (row.models.isNotEmpty()) SettingsHeading("模型")
    row.models.forEach { LedgerLine(it.label, displayNumber(it.tokens)) }
}

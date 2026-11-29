package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.*

@Composable
internal fun ModelsScreen(snapshot: Snapshot?, scope: DashboardScope) {
    val models = snapshot?.period(scope)?.models.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(scope.device, scope.range) { mutableStateOf<String?>(null) }
    val model = models.firstOrNull { it.key == selected }
    if (model != null) {
        androidx.activity.compose.BackHandler { selected = null }
        TextButton({ selected = null }) { Text("返回模型排行") }
        SettingsHeading(model.label)
        LedgerLine("Tokens", displayNumber(model.tokens))
        LedgerLine("预估成本", money(model.costUsd))
        snapshot?.period(scope)?.modelThroughput?.get(model.key)?.perSecond?.let {
            LedgerLine("已计时输出", "${displayNumber(it)} tok/s")
        }
        val tools = snapshot?.period(scope)?.toolModels.orEmpty().mapNotNull { (tool, rows) ->
            rows.firstOrNull { it.key == model.key }?.let { tool to it }
        }
        if (tools.isNotEmpty()) SettingsHeading("按工具")
        tools.forEach { (tool, row) -> LedgerLine(toolLabel(tool), displayNumber(row.tokens)) }
        return
    }
    Text(scope.range.label, style = MaterialTheme.typography.labelMedium)
    if (models.isEmpty()) {
        Text("此范围暂无模型用量")
        return
    }
    OutlinedTextField(query, { query = it }, label = { Text("筛选模型") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    var limit by rememberSaveable(query, scope.range, scope.device) { mutableIntStateOf(48) }
    val filtered = models.filter { it.label.contains(query.trim(), ignoreCase = true) }
    filtered.take(limit).forEach { row ->
        SettingsGroup {
            SettingRow(row.label, money(row.costUsd), value = displayCompactTokens(row.tokens), onClick = { selected = row.key })
        }
    }
    if (filtered.size > limit) TextButton({ limit += 48 }) { Text("显示更多模型") }
}

@Composable
internal fun ProjectsScreen(snapshot: Snapshot?, device: String?, hub: Hub?, initialRange: Range, day: String? = null) {
    val analytics = snapshot?.analytics
    val chosen = day?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
    var duration by rememberSaveable(initialRange, day) { mutableStateOf(if (chosen == null) initialRange.relayPeriod() else RelayPeriod.DAY) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(device, duration) { mutableStateOf<String?>(null) }
    val inline = (if (device == null) analytics?.projects else analytics?.deviceProjects?.get(device))
        ?.get(if (duration == RelayPeriod.ALL_TIME) "allTime" else duration.name.lowercase())
    val coverage = relayPeriodView(hub, snapshot, device, duration, chosen)
    val window = coverage.data?.projects?.takeIf { coverage.data.pagedSources > 0 || inline == null } ?: inline
    val rows = window?.rows.orEmpty()
    RelayPeriodTabs(duration, RelayPeriod.entries.filterNot { it == RelayPeriod.DAY && chosen == null }) { duration = it }
    if (duration == RelayPeriod.DAY && chosen != null) SettingsHeading(chosen.toString())
    RelayCoverage(coverage)
    if (window?.incomplete == true) Text("项目归属不完整", style = MaterialTheme.typography.labelMedium)
    val project = rows.firstOrNull { it.key == selected }
    if (project != null) {
        androidx.activity.compose.BackHandler { selected = null }
        TextButton({ selected = null }) { Text("返回项目排行") }
        SettingsHeading(project.label)
        LedgerLine("Tokens", displayNumber(project.tokens))
        LedgerLine("预估成本", money(project.costUsd))
        if (project.tools.isNotEmpty()) SettingsHeading("工具")
        project.tools.forEach { LedgerLine(it.label, displayNumber(it.tokens)) }
        if (project.models.isNotEmpty()) SettingsHeading("模型")
        project.models.forEach { LedgerLine(it.label, displayNumber(it.tokens)) }
        val attributed = project.models.sumOf { it.tokens }
        project.tokens?.takeIf { it > attributed }?.let { LedgerLine("模型未归类", displayNumber(it - attributed)) }
        return
    }
    if (rows.isEmpty()) {
        Text("此范围暂无项目数据")
        return
    }
    OutlinedTextField(query, { query = it }, label = { Text("筛选项目") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    var limit by rememberSaveable(query, device, duration) { mutableIntStateOf(48) }
    val filtered = rows.filter { it.label.contains(query.trim(), ignoreCase = true) }
    filtered.take(limit).forEach { row ->
        SettingsGroup {
            SettingRow(row.label, money(row.costUsd), value = displayCompactTokens(row.tokens),
                onClick = { selected = row.key })
        }
    }
    if (filtered.size > limit) TextButton({ limit += 48 }) { Text("显示更多项目") }
}

private enum class StackBy(val label: String) { TOTAL("总计"), TOOL("按工具"), MODEL("按模型") }

@Composable
internal fun TrendBreakdown(snapshot: Snapshot, scope: DashboardScope) {
    if (scope.range.intraday) return
    val days = snapshot.daysFor(scope.range, device = scope.device)
    var group by rememberSaveable { mutableStateOf(StackBy.TOTAL) }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StackBy.entries.forEach { item -> FilterChip(group == item, { group = item }, { Text(item.label) }) }
    }
    if (group == StackBy.TOTAL) return
    fun entries(day: TrendDay) = if (group == StackBy.TOOL) day.tools else day.models
    val palette = listOf(Color(0xff087451), Color(0xff888cdb), Color(0xff519bb0), Color(0xff77a961), Color(0xffbd7769))
    val keys = remember(days, group) {
        days.flatMap(::entries).groupBy { it.key }.values.sortedByDescending { rows -> rows.sumOf { it.tokens } }
            .take(palette.size).map { it.first() }
    }
    if (keys.isEmpty()) {
        Text("此范围暂无${group.label.removePrefix("按")}日历史", style = MaterialTheme.typography.bodySmall)
        return
    }
    val peak = (days.maxOfOrNull { it.tokens ?: entries(it).sumOf(UsageEntry::tokens) } ?: 1L).coerceAtLeast(1L)
    val other = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(108.dp).semantics { contentDescription = "${group.label}的每日 Tokens 堆叠图" }) {
        val width = size.width / days.size
        days.forEachIndexed { index, day ->
            val parts = entries(day).associateBy { it.key }
            var y = size.height
            val total = day.tokens ?: parts.values.sumOf { it.tokens }
            var left = total
            keys.forEachIndexed { i, key ->
                val count = (parts[key.key]?.tokens ?: 0).coerceAtMost(left)
                left -= count
                val height = size.height * count.toFloat() / peak
                if (height > 0f) {
                    y -= height
                    drawRect(palette[i], Offset(index * width, y), Size(width * .88f, height))
                }
            }
            val rest = size.height * left.toFloat() / peak
            if (rest > 0f) drawRect(other, Offset(index * width, y - rest), Size(width * .88f, rest))
        }
    }
    keys.forEachIndexed { index, key ->
        Text(key.label, color = palette[index], style = MaterialTheme.typography.labelMedium)
    }
    Text("灰色为其它或未归类", style = MaterialTheme.typography.labelSmall)
}

@Composable
internal fun CollectorDiagnostics(snapshot: Snapshot?) {
    for (collector in snapshot?.collectors.orEmpty()) {
        SettingsHeading(collector.label)
        SettingsGroup {
            collector.os?.let { SettingRow("系统", it) }
            if (collector.health.isEmpty()) SettingRow("此设备暂无工具诊断")
            collector.health.forEach { tool ->
                val details = listOfNotNull(tool.collection, tool.source,
                    tool.lastSuccessAt?.let { "上次成功 " + displayClock(it) }).plus(tool.diagnostics)
                    .joinToString(" · ")
                SettingRow(toolLabel(tool.id), details.takeIf { it.isNotBlank() }, value = tool.status)
            }
        }
    }
    if (snapshot?.collectors.isNullOrEmpty()) Text("暂无采集设备")
}

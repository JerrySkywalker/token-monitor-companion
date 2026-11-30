package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.*

@Composable
internal fun ModelsScreen(snapshot: Snapshot?, scope: DashboardScope) {
    val period = snapshot?.period(scope)
    val presentation = snapshot?.modelPresentation
    val originals = period?.models.orEmpty()
    val resolve = remember(originals, presentation) { presentation?.modelResolver(originals.map { it.key }) ?: { key: String -> key } }
    fun modelRows(rows: List<UsageEntry>) = mergeUsageEntries(rows.map { row ->
        val key = resolve(row.key)
        if (key == row.key) row else row.copy(key = key, label = key)
    })
    val models = modelRows(originals)
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(scope.device, scope.range, scope.day) { mutableStateOf<String?>(null) }
    val model = models.firstOrNull { it.key == selected }
    if (model != null) {
        androidx.activity.compose.BackHandler { selected = null }
        TextButton({ selected = null }) { Text("返回模型排行") }
        SettingsHeading(model.label)
        LedgerLine("Tokens", displayNumber(model.tokens))
        LedgerLine("预估成本", money(model.costUsd))
        UsageComponents(model)
        val members = originals.filter { resolve(it.key) == model.key }
        if (members.size > 1 || members.firstOrNull()?.key != model.key) {
            LedgerLine("原始模型", members.joinToString(" · ") { it.label })
        }
        val speeds = period?.modelThroughput.orEmpty().filterKeys { resolve(it) == model.key }.values
        Throughput(speeds.sumOf { it.output }, speeds.sumOf { it.durationMs }).perSecond?.let {
            LedgerLine("已计时输出", "${displayNumber(it)} tok/s")
        }
        val tools = period?.toolModels.orEmpty().mapNotNull { (tool, rows) ->
            modelRows(rows).firstOrNull { it.key == model.key }?.let { tool to it }
        }
        if (tools.isNotEmpty()) SettingsHeading("按工具")
        tools.forEach { (tool, row) ->
            LedgerLine(toolLabel(tool), displayNumber(row.tokens))
            row.unpriced?.let { LedgerLine("未计价 Tokens", displayNumber(it)) }
        }
        val rates = presentation?.prices.orEmpty().filterKeys { it == model.key || members.any { row -> row.key == it } }
        if (rates.isNotEmpty()) {
            SettingsHeading("Hub 自定义价格 · USD / 百万 Tokens")
            Text("以下为采集端共享费率。账单金额沿用 Relay 已上报的统计。", style = MaterialTheme.typography.bodySmall)
            val labels = mapOf("inputPerM" to "输入", "outputPerM" to "输出", "cacheReadPerM" to "缓存读取",
                "cacheWritePerM" to "缓存写入", "cacheWrite1hPerM" to "1 小时缓存写入")
            val decimal = java.text.NumberFormat.getNumberInstance().apply { maximumFractionDigits = 8 }
            rates.forEach { (id, entries) ->
                Text(id, style = MaterialTheme.typography.labelMedium)
                labels.forEach { (key, label) -> entries[key]?.let { LedgerLine(label, decimal.format(it)) } }
            }
        }
        return
    }
    Text(scope.timeLabel, style = MaterialTheme.typography.labelMedium)
    if (models.isEmpty()) {
        Text("此范围暂无模型用量")
        return
    }
    OutlinedTextField(query, { query = it }, label = { Text("筛选模型") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    var limit by rememberSaveable(query, scope.range, scope.device) { mutableIntStateOf(48) }
    val matchingOriginals = originals.filter { it.label.contains(query.trim(), ignoreCase = true) }
        .map { resolve(it.key) }.toSet()
    val filtered = models.filter { it.key in matchingOriginals || it.label.contains(query.trim(), ignoreCase = true) }
    filtered.take(limit).forEach { row ->
        SettingsGroup {
            SettingRow(row.label, money(row.costUsd), value = displayCompactTokens(row.tokens), onClick = { selected = row.key })
        }
    }
    if (filtered.size > limit) TextButton({ limit += 48 }) { Text("显示更多模型") }
}

@Composable
internal fun UsageComponents(row: UsageEntry) {
    listOf("缓存读取 Tokens" to row.cacheRead, "缓存写入 Tokens" to row.cacheWrite,
        "输出 Tokens" to row.output, "未分类 Tokens" to row.unclassified, "未计价 Tokens" to row.unpriced)
        .forEach { (label, count) -> count?.let { LedgerLine(label, displayNumber(it)) } }
}

@Composable
internal fun ProjectsScreen(snapshot: Snapshot?, device: String?, hub: Hub?, initialRange: Range, day: String? = null,
    selectedResult: RelayLoad<RelayPeriodData>? = null) {
    val analytics = snapshot?.analytics
    val chosen = day?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
    var duration by rememberSaveable(initialRange, day) { mutableStateOf(if (chosen == null) initialRange.relayPeriod() else RelayPeriod.DAY) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(device, duration, day) { mutableStateOf<String?>(null) }
    val inline = (if (device == null) analytics?.projects else analytics?.deviceProjects?.get(device))
        ?.get(if (duration == RelayPeriod.ALL_TIME) "allTime" else duration.name.lowercase())
    val coverage = if (duration == RelayPeriod.DAY && selectedResult != null) selectedResult else relayPeriodView(hub, snapshot, device, duration, chosen)
    val window = coverage.data?.projects?.takeIf { coverage.data.pagedSources > 0 || inline == null } ?: inline
    val rows = window?.rows.orEmpty()
    if (chosen == null) RelayPeriodTabs(duration, RelayPeriod.entries.filterNot { it == RelayPeriod.DAY }) { duration = it }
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

@Composable
internal fun TrendBreakdown(snapshot: Snapshot, scope: DashboardScope) {
    if (scope.range.intraday) return
    val days = snapshot.daysFor(scope.range, device = scope.device)
    var group by rememberSaveable { mutableStateOf(StackBy.TOTAL) }
    TrendStackChoices(group) { group = it }
    if (group != StackBy.TOTAL) DailyUsageBars(days, group, snapshot.modelPresentation)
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

package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.*
import java.time.Instant
import kotlinx.coroutines.delay

@Composable
internal fun ActivityDevicePicker(snapshot: Snapshot?, device: String?, onDevice: (String?) -> Unit) {
    val devices = snapshot?.collectors.orEmpty()
    val options: List<String?> = listOf(null) + devices.map { it.key }
    val label: (String?) -> String = { key -> devices.firstOrNull { it.key == key }?.label ?: "所有设备" }
    CompactChoice(label(device), options, label, onDevice)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActivityScreen(snapshot: Snapshot?, scope: DashboardScope, pinned: List<Range>,
    style: TrendStyle, interval: TrendInterval, colors: CandleColors, onScope: (DashboardScope) -> Unit,
    onStyle: (TrendStyle) -> Unit, onInterval: (TrendInterval) -> Unit, onTool: (String) -> Unit,
    hub: Hub?, onCalendar: () -> Unit) {
    var cost by rememberSaveable { mutableStateOf(false) }
    val now by produceState(Instant.now(), scope.range) {
        while (true) {
            value = Instant.now()
            delay(60_000)
        }
    }
    val common = pinned.filter { it in rangeChoices }
    val extra = (Range.entries.filter { it.rollingHours > 0 } + rangeChoices.filterNot { it in common })
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                common.forEach { range -> FilterChip(scope.day == null && scope.range == range, { onScope(scope.copy(range = range, day = null, dayTotals = null)) }, { Text(range.label) }) }
            }
            CompactChoice(if (scope.range in common || scope.day != null) "更多时间" else scope.range.label, extra, { it.label }) { onScope(scope.copy(range = it, day = null, dayTotals = null)) }
        }
        UsageDatePicker(snapshot, scope.day) { onScope(scope.copy(day = it, dayTotals = null)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            CompactChoice(style.label, TrendStyle.entries, { it.label }, onStyle)
            CompactChoice(if (cost) "预估成本" else "Tokens", listOf(false, true), { if (it) "预估成本" else "Tokens" }) { cost = it }
            CompactChoice("间隔 · ${interval.label}", TrendInterval.forRange(scope.range), { it.label }, onInterval)
        }
    }
    snapshot?.let { source ->
        val loadRange = scope.range.takeIf { scope.day == null && it in setOf(Range.WEEK, Range.LAST_7, Range.LAST_30, Range.MONTH) }
        val relay = loadRange?.let { relayPeriodView(hub, source, scope.device, it.relayPeriod()) }
        val detailed = relay?.data?.takeIf { it.completeSources == it.sourceCount && it.pagedSources > 0 }
        val data = remember(source, detailed, scope.device) {
            val daily = detailed?.daily.orEmpty()
            if (daily.isEmpty()) source else if (scope.device == null) source.copy(
                history = (source.history + daily).associateBy(TrendDay::date).values.sortedBy(TrendDay::date))
            else {
                val analytics = source.analytics ?: UsageAnalytics()
                val rows = (analytics.deviceDaily[scope.device].orEmpty() + daily).associateBy(TrendDay::date).values.sortedBy(TrendDay::date)
                source.copy(analytics = analytics.copy(deviceDaily = analytics.deviceDaily + (scope.device to rows)))
            }
        }
        val period = remember(data, scope, now, detailed) {
            if (scope.range.rollingHours > 0) data.hourlyUsage(scope.range, scope.device, now) else detailed?.total ?: data.period(scope)
        }
        val series = remember(data, scope, interval, now) { data.trend(scope, interval = interval, now = now) }
        TrendPlot(series, style, cost, candleColors = colors)
        if (scope.day != null && series.points.none { it.tokens != null || it.cost != null }) {
            Text("所选日期的日内采样不足，可查看日级汇总。", style = MaterialTheme.typography.bodySmall)
        }
        if (scope.day != null) {
            LedgerLine("当天 Tokens", displayNumber(period?.tokens))
            LedgerLine("当天预估成本", money(period?.costUsd))
        }
        TextButton(onCalendar) { Text("按日查看会话与项目") }
        TrendBreakdown(data, scope)
        Text("工具分布 · Tokens", style = MaterialTheme.typography.titleMedium)
        val rows = tools(data, period).filter { it.usage != null }.sortedByDescending { it.usage?.tokens }
        if (rows.isEmpty()) Text("所选范围暂无工具用量", style = MaterialTheme.typography.bodySmall)
        rows.forEach { tool ->
            val tokens = requireNotNull(tool.usage).tokens
            val fraction = period?.tokens?.takeIf { it > 0 }?.let { tokens.toFloat() / it }
            Column(Modifier.fillMaxWidth().clickable { onTool(tool.id) }.padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                LedgerLine(tool.label, displayNumber(tokens))
                fraction?.let { ShareBar(it) }
            }
        }
    }
}

@Composable
private fun <T> CompactChoice(title: String, choices: List<T>, label: (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }, contentPadding = PaddingValues(horizontal = 7.dp)) {
            Text("$title ▾", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 162.dp))
        }
        DropdownMenu(open, { open = false }) {
            choices.forEach { choice -> DropdownMenuItem({ Text(label(choice)) }, { open = false; select(choice) }) }
        }
    }
}

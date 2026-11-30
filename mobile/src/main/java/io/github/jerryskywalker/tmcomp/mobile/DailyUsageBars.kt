package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.*

internal enum class StackBy(val label: String) { TOTAL("总计"), TOOL("按工具"), MODEL("按模型") }

@Composable
internal fun TrendStackChoices(selected: StackBy, select: (StackBy) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StackBy.entries.forEach { item -> FilterChip(selected == item, { select(item) }, { Text(item.label) }) }
    }
}

private val seriesColors = listOf(Color(0xff087451), Color(0xff888cdb), Color(0xff519bb0),
    Color(0xff77a961), Color(0xffbd7769))

@Composable
internal fun DailyUsageBars(days: List<TrendDay>, group: StackBy, presentation: RelayModelPresentation?,
    cost: Boolean = false, selected: String? = null, select: ((String) -> Unit)? = null) {
    if (days.isEmpty()) return
    fun UsageEntry.metric() = if (cost) costUsd else tokens.toDouble()
    val rows = remember(days, group, presentation, cost) {
        val resolve = presentation?.modelResolver(days.flatMap { it.models }.map { it.key }) ?: { key: String -> key }
        days.map { day ->
            when (group) {
                StackBy.TOOL -> day.tools
                StackBy.MODEL -> mergeUsageEntries(day.models.map { entry ->
                    val name = resolve(entry.key)
                    if (name == entry.key) entry else entry.copy(key = name, label = name)
                })
                StackBy.TOTAL -> emptyList()
            }.filter { (it.metric() ?: 0.0) > 0.0 }
        }
    }
    val legend = remember(rows, cost) {
        rows.flatten().groupBy(UsageEntry::key).values
            .sortedByDescending { entries -> entries.sumOf { it.metric() ?: 0.0 } }
            .take(seriesColors.size).map { it.first() }
    }
    val totals = days.map { if (cost) it.costUsd else it.tokens?.toDouble() }
    val peak = totals.filterNotNull().maxOrNull()?.takeIf { it > 0.0 } ?: 1.0
    val colors = MaterialTheme.colorScheme
    val onSelect by rememberUpdatedState(select)
    val touch = if (select == null) Modifier else Modifier.pointerInput(days) {
        detectTapGestures { point ->
            days.getOrNull((point.x * days.size / size.width).toInt())?.let { onSelect?.invoke(it.date) }
        }
    }
    Canvas(Modifier.fillMaxWidth().height(112.dp).then(touch).semantics {
        contentDescription = "每日用量柱状图 · ${group.label} · ${days.first().date} 至 ${days.last().date}"
    }) {
        val slot = size.width / days.size
        val width = slot * .66f
        val baseline = size.height - 2.dp.toPx()
        totals.forEachIndexed { index, value ->
            val center = (index + .5f) * slot
            val left = center - width / 2
            val focused = days[index].date == selected
            val totalColor = if (focused) colors.primary else colors.secondary
            if (focused) drawRect(colors.primaryContainer, Offset(center - slot / 2, 0f), Size(slot, size.height))
            if (value == null) drawCircle(colors.outlineVariant, 1.6.dp.toPx(), Offset(center, baseline))
            else if (value <= 0.0) drawRect(totalColor, Offset(left, baseline - 1.dp.toPx()), Size(width, 1.dp.toPx()))
            else {
                val height = (value / peak * baseline).toFloat().coerceAtLeast(1.dp.toPx())
                val parts = rows[index].associateBy { it.key }
                // Inconsistent breakdowns cannot be assigned to categories safely.
                val hasBreakdown = group != StackBy.TOTAL &&
                    parts.values.sumOf { it.metric() ?: 0.0 } <= value + 1e-9
                drawRect(if (group == StackBy.TOTAL) totalColor else colors.outlineVariant,
                    Offset(left, baseline - height), Size(width, height))
                if (hasBreakdown) {
                    var y = baseline
                    legend.forEachIndexed { i, part ->
                        val amount = (parts[part.key]?.metric() ?: 0.0).coerceAtMost(value)
                        val segment = (amount / value * height).toFloat()
                        if (segment > 0f) {
                            y -= segment
                            drawRect(seriesColors[i], Offset(left, y), Size(width, segment))
                        }
                    }
                }
                if (focused) drawRect(colors.onSurface, Offset(left, baseline - height), Size(width, height),
                    style = Stroke(1.dp.toPx()))
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(days.first().date, style = MaterialTheme.typography.labelSmall)
        Text(days.last().date, style = MaterialTheme.typography.labelSmall)
    }
    if (group != StackBy.TOTAL) {
        legend.forEachIndexed { index, entry ->
            Text(entry.label, color = seriesColors[index], style = MaterialTheme.typography.labelMedium)
        }
        Text(if (legend.isEmpty()) "此范围暂无${group.label.removePrefix("按")}日历史" else "灰色柱段为其它或未归类",
            style = MaterialTheme.typography.labelSmall)
    }
}

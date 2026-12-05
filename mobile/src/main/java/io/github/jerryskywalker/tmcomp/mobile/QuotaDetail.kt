package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException

@Composable
internal fun QuotaDetail(account: QuotaAccount?, scope: String?, snapshot: Snapshot?) {
    if (account == null) {
        Text("当前快照没有该账户。")
        return
    }
    Text(account.provider, style = MaterialTheme.typography.headlineSmall)
    account.account?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    val source = account.source
    val credits = source?.resetCredits
    if (account.providerId == "codex" || credits != null) ResetCreditDetail(credits)
    if (source != null) QuotaSourceDetail(source, snapshot)
    var selected by rememberSaveable(account.sortId) { mutableStateOf(account.readings.firstOrNull()?.id) }
    if (account.readings.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        account.readings.forEach { row -> FilterChip(selected == row.id, { selected = row.id }, { Text(windowTitle(row)) }) }
    }
    val reading = account.readings.firstOrNull { it.id == selected } ?: account.readings.firstOrNull()
    if (reading == null) {
        Text("该账户暂未上报可用额度。")
        return
    }
    LedgerLine(windowTitle(reading), reading.value())
    reading.productId?.let { LedgerLine("产品", it) }
    reading.plan?.let { LedgerLine("套餐", it) }
    reading.region?.let { LedgerLine("区域", it) }
    reading.used?.let { LedgerLine("已用", listOfNotNull(displayNumber(it), reading.currency ?: reading.unit).joinToString(" ")) }
    reading.limit?.let { LedgerLine("额度上限", listOfNotNull(displayNumber(it), reading.currency ?: reading.unit).joinToString(" ")) }
    reading.source?.let { LedgerLine("来源", it) }
    reading.observedAt?.let { LedgerLine("观测时间", displayClock(it)) }
    reading.detail?.let { Text(it) }
    reading.balance?.let { balance ->
        fun money(amount: Double) = listOfNotNull(displayNumber(amount), reading.currency).joinToString(" ")
        balance.cash?.let { LedgerLine("现金余额", money(it)) }
        balance.gift?.let { LedgerLine("赠送余额", money(it)) }
        balance.requestCount?.let { LedgerLine("请求次数", displayNumber(it)) }
        balance.trackingSince?.let { LedgerLine("开始统计", displayClock(it)) }
        val spendLabels = mapOf("todaySpend" to "今日支出", "weekSpend" to "本周支出", "monthSpend" to "本月支出",
            "allTimeSpend" to "累计支出", "searchSpend" to "搜索支出", "fetchSpend" to "抓取支出")
        balance.spending.forEach { (key, value) -> spendLabels[key]?.let { LedgerLine(it, money(value)) } }
        balance.quotaGroup?.let { LedgerLine("额度组", it) }
        balance.planStatus?.let { LedgerLine("套餐状态", if (it == "active") "有效" else if (it == "expired") "已到期" else it) }
        balance.planUsed?.let { LedgerLine("套餐已用", displayNumber(it)) }
        balance.planLimit?.let { LedgerLine("套餐上限", displayNumber(it)) }
        balance.planPercent?.let { LedgerLine("套餐用量", "${displayNumber(it)}%") }
        if (balance.monthSinceTracking == true) Text("本月支出覆盖自观测开始以来的记录。")
        balance.todayUsageDate?.let { LedgerLine("今日用量归属日期", it) }
        balance.latestModelUsageDate?.let { LedgerLine("最近模型用量日期", it) }
        balance.todayUsageBasis?.let { LedgerLine("今日用量口径", it) }
        balance.snapshotDate?.let { LedgerLine("账单快照日期", it) }
        balance.todayTokenTotal?.let { LedgerLine("今日 Tokens", displayNumber(it)) }
        if (balance.tranches.isNotEmpty()) SettingsHeading("余额批次")
        balance.tranches.forEach { tranche ->
            val label = tranche.expiresAt?.let { "到期 " + displayClock(it) } ?: "无到期记录"
            LedgerLine(label, listOfNotNull(displayNumber(tranche.amount), tranche.currency ?: reading.currency).joinToString(" "))
        }
    }
    val timing = remember(reading.boundaryAt) {
        quotaDisplayTiming(listOf(reading.boundaryAt))
    }
    val now = quotaClock(timing).value
    reading.boundaryAt?.let { LedgerLine(reading.boundaryLabel() + "时间", displayClock(it)) }
    reading.boundaryCountdown(now)?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
    reading.resetDescription?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    key(reading.id, scope) {
        if (reading.anonymousAccount) Text("Relay 未提供可追踪的账号标识，当前仅显示快照。")
        else if (scope != null) QuotaDetailHistory(reading, scope, snapshot?.retrievedAt, snapshot?.freshnessMs ?: 1_800_000L)
        else Text("等待首次额度观测。")
    }
}

@Composable
private fun ResetCreditDetail(credits: ResetCredits?) {
    SettingsHeading(credits.countLabel())
    credits?.nextExpiry?.let { LedgerLine("最近到期", displayClock(it)) }
    if (credits != null && credits.expirations.size > 1) {
        credits.expirations.forEach { LedgerLine("重置额度到期", displayClock(it)) }
    }
    credits?.grants.orEmpty().forEach { grant ->
        val status = when {
            grant.paused == true -> "已暂停"
            grant.usableNow == true -> "当前可用"
            grant.useRequiresLimit == true -> "触及额度后可用"
            grant.usableNow == false -> "当前不可用"
            else -> null
        }
        val count = grant.resetsLeft?.let { "${it} 次" + (grant.resetsTotal?.let { total -> " / $total" } ?: "") }
        LedgerLine(grant.label ?: "重置券", listOfNotNull(count, status).joinToString(" · "))
        grant.startsAt?.let { LedgerLine("开始", displayClock(it)) }
        grant.endsAt?.let { LedgerLine("到期", displayClock(it)) }
        if (grant.clears.isNotEmpty()) LedgerLine("适用额度", grant.clears.joinToString(" · "))
    }
}

@Composable
private fun QuotaSourceDetail(source: ToolSource, snapshot: Snapshot?) {
    snapshot?.collectors?.firstOrNull { it.key == source.sourceDeviceKey }?.let { LedgerLine("上报设备", it.label) }
    source.sourceDetail?.let { LedgerLine("采集方式", it) }
    source.adapterId?.let { LedgerLine("余额适配器", it) }
    source.workspaceKind?.let { LedgerLine("工作区", if (it == "personal") "个人" else it) }
    quotaActionLabel(source.actionRequired)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    source.usageSummary?.takeIf { it.metrics.isNotEmpty() }?.let { summary ->
        val period = when (summary.period) {
            "today", "day" -> "今日"
            "week" -> "本周"
            "month" -> "本月"
            else -> summary.period
        }
        SettingsHeading(listOfNotNull("供应商用量明细", period).joinToString(" · "))
        val labels = mapOf("requests" to "请求次数", "todayTokens" to "今日 Tokens", "weekTokens" to "本周 Tokens",
            "inputTokens" to "输入 Tokens", "outputTokens" to "输出 Tokens", "cacheReadTokens" to "缓存读取",
            "cacheCreationTokens" to "缓存写入", "totalTokens" to "总 Tokens", "standardCost" to "标准成本",
            "actualCost" to "实际成本", "averageDurationMs" to "平均响应时间")
        labels.forEach { (field, label) ->
            summary.metrics[field]?.let { LedgerLine(label, displayNumber(it) + if (field == "averageDurationMs") " ms" else "") }
        }
    }
}

@Composable
private fun QuotaDetailHistory(reading: Reading, scope: String, fetchedAt: String?, freshnessMs: Long) {
    val context = LocalContext.current.applicationContext
    val today = LocalDate.now()
    val zone = ZoneId.systemDefault()
    var failed by remember { mutableStateOf(false) }
    var days by remember { mutableIntStateOf(14) }
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        listOf(14, 30, 90).forEach { count -> FilterChip(days == count, { days = count }, { Text("$count 天") }) }
    }
    val history by produceState<QuotaHistoryView?>(null, fetchedAt, today, days) {
        try {
            value = QuotaHistory(context).use { it.view(scope, reading.id, today, days) }
            failed = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    if (failed) {
        Text("本机额度历史暂时无法读取。")
        return
    }
    val data = history ?: return
    val points = data.points
    val unit = points.lastOrNull()?.unit.orEmpty()
    val deadline = reading.boundaryAt?.takeIf { reading.boundaryKind == "reset" }
        ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
    val duration = reading.windowMinutes?.takeIf { it in 1..63_360 } ?: when (reading.windowKind) {
        "daily" -> 1440L
        "weekly" -> 10_080L
        else -> null
    }
    val knownCycleStart = if (deadline != null && duration != null) deadline - duration * 60_000 else null
    var showCycle by rememberSaveable { mutableStateOf(true) }
    if (knownCycleStart != null) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        FilterChip(showCycle, { showCycle = true }, { Text("当前周期") })
        FilterChip(!showCycle, { showCycle = false }, { Text("历史观测") })
    }
    val cycleStart = knownCycleStart.takeIf { showCycle && deadline != null && deadline >= System.currentTimeMillis() }
    val now = Instant.now().toEpochMilli()
    val start = cycleStart ?: today.minusDays(days.toLong() - 1).atStartOfDay(zone).toInstant().toEpochMilli()
    val end = deadline.takeIf { cycleStart != null } ?: now
    val visible = points.filter { it.at in start..end && it.unit == unit && (cycleStart == null ||
        it.resetAt?.let { observed -> kotlin.math.abs(observed - requireNotNull(deadline)) <= 1000 } == true) }
    SettingsGroup {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (reading.kind == "spend") "累计支出走势" else "剩余走势", style = MaterialTheme.typography.titleMedium)
            Text(if (cycleStart != null) "当前额度周期" else "最近 $days 天", style = MaterialTheme.typography.labelMedium)
            if (visible.isEmpty()) Text("等待额度观测", style = MaterialTheme.typography.bodySmall)
            else QuotaTrend(visible, start, end, unit, cycleStart != null, freshnessMs)
        }
    }
    SettingsGroup {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("每日额度用量 · $days 天", style = MaterialTheme.typography.titleMedium)
            QuotaDaily(today, data.days, unit, days)
            if (unit.isNotEmpty() && reading.kind == "quota") {
                val resets = data.resets.values.sum()
                LedgerLine("本机观测到的重置", "$resets 次")
                Text("只计入跨过已知重置时间并收到新周期的观测。采样间隔内可能还有未记录的重置。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("按本机收到的同日有效观测计算。空白表示没有可比较的读数。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun QuotaTrend(points: List<QuotaObservation>, start: Long, end: Long, unit: String, cycle: Boolean, maxGapMs: Long) {
    val accent = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outlineVariant
    val maximum = if (unit == "%") 100.0 else points.maxOf { it.value }.coerceAtLeast(1.0)
    val marks = remember(points) { points.zipWithNext().mapNotNull { (before, after) ->
        before.resetAt?.takeIf { after.resetObservedSince(before) }
    } }
    val gaps = remember(points, maxGapMs) { points.zipWithNext().count { (before, after) -> after.at - before.at > maxGapMs } }
    val markerColor = MaterialTheme.colorScheme.tertiary
    var selected by remember(points) { mutableStateOf<QuotaObservation?>(null) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("${points.size} 个观测点", style = MaterialTheme.typography.labelSmall)
        Text("缺口 $gaps · 重置标记 ${marks.size}", style = MaterialTheme.typography.labelSmall)
    }
    Text(if (unit == "%") "100%" else displayNumber(maximum) + unit, style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(112.dp).semantics {
        contentDescription = "额度走势 · ${points.size} 个观测" + if (unit == "%" && cycle) " · 虚线为匀速消耗参考" else ""
    }.pointerInput(points, start, end) {
        detectTapGestures { touch ->
            val instant = start + (end - start) * (touch.x / size.width).coerceIn(0f, 1f).toDouble()
            selected = points.minByOrNull { kotlin.math.abs(it.at - instant) }
        }
    }) {
        fun position(point: QuotaObservation) = Offset(size.width * ((point.at - start).toDouble() / (end - start).coerceAtLeast(1)).toFloat(),
            size.height * (1 - point.value / maximum).toFloat())
        listOf(.5f, 1f).forEach { level ->
            val y = (size.height * level).coerceAtMost(size.height - 1f)
            drawLine(track, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        marks.forEach { at ->
            val x = size.width * ((at - start).toDouble() / (end - start).coerceAtLeast(1)).toFloat()
            drawLine(markerColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
        }
        if (cycle && unit == "%") drawLine(track, Offset.Zero, Offset(size.width, size.height), strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())))
        points.zipWithNext().forEach { (before, after) ->
            if (after.canPlotFrom(before, maxGapMs)) drawLine(accent, position(before), position(after), strokeWidth = 2.dp.toPx())
        }
        points.forEach { drawCircle(accent, if (it == selected) 4.dp.toPx() else 1.5.dp.toPx(), position(it)) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(displayClock(Instant.ofEpochMilli(start).toString()), style = MaterialTheme.typography.labelSmall)
        Text(displayClock(Instant.ofEpochMilli(end).toString()), style = MaterialTheme.typography.labelSmall)
    }
    if (marks.isNotEmpty()) Text("竖线表示有前后样本确认的额度重置。", style = MaterialTheme.typography.labelSmall)
    if (gaps > 0) Text("线段在长时间缺样处断开。", style = MaterialTheme.typography.labelSmall)
    val point = selected ?: points.last()
    LedgerLine("观测 · ${displayClock(Instant.ofEpochMilli(point.at).toString())}", "${displayNumber(point.value)}$unit")
}

@Composable
private fun QuotaDaily(today: LocalDate, observed: Map<String, Double>, unit: String, count: Int) {
    val days = (count - 1 downTo 0).map { today.minusDays(it.toLong()) }
    var selected by remember(today) { mutableIntStateOf(days.lastIndex) }
    val peak = observed.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
    val accent = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(64.dp).semantics {
        contentDescription = "最近 $count 天每日额度用量 · ${days.count { it.toString() in observed }} 天有观测"
    }.pointerInput(days) {
        detectTapGestures { selected = (it.x / (size.width / days.size)).toInt().coerceIn(days.indices) }
    }) {
        val slot = size.width / days.size
        drawLine(track, Offset(0f, size.height - 1f), Offset(size.width, size.height - 1f), 1.dp.toPx())
        days.forEachIndexed { index, day ->
            observed[day.toString()]?.let { amount ->
                val height = (size.height * amount / peak).toFloat().coerceAtLeast(1.dp.toPx())
                drawRect(accent.copy(alpha = if (index == selected) 1f else .52f), Offset(slot * (index + .18f), size.height - height),
                    Size(slot * .64f, height))
            }
        }
    }
    val day = days[selected]
    val value = observed[day.toString()]
    LedgerLine(if (day == today) "今日观测用量" else day.toString(), value?.let { "${displayNumber(it)}$unit" } ?: "观测不足")
}

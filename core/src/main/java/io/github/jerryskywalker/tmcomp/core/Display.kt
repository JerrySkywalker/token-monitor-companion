package io.github.jerryskywalker.tmcomp.core

import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun displayNumber(value: Number?) = value?.let { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(it) } ?: "—"

fun displayCompactTokens(value: Long?): String = when {
    value == null -> "—"
    value >= 1_000_000_000 -> displayNumber(value / 1_000_000_000.0) + "B"
    value >= 1_000_000 -> displayNumber(value / 1_000_000.0) + "M"
    value >= 1_000 -> displayNumber(value / 1_000.0) + "K"
    else -> displayNumber(value)
}

fun Reading.title() = listOfNotNull(provider, account, label).joinToString(" · ")

fun Reading.value() = when {
    unlimited -> "不限量"
    kind == "quota" -> remainingPercent?.let { "剩余 " + displayNumber(it) + "%" } ?: amount?.let { "剩余 " + displayNumber(it) + (limit?.let { cap -> " / " + displayNumber(cap) }.orEmpty()) } ?: "额度未知"
    amount == null -> if (kind == "spend") "花费未知" else "余额未知"
    else -> listOfNotNull(if (kind == "spend") "已花费" else "余额", displayNumber(amount), currency).joinToString(" ")
}

fun displayClock(timestamp: String?) = timestamp?.let {
    runCatching { DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.parse(it)) }.getOrNull()
} ?: "未知时间"

fun ResetCredits?.countLabel() = this?.availableCount?.let { "可用重置 $it 次" } ?: "可用重置：未上报"

fun Snapshot.resetCreditsFor(reading: Reading): ToolSource? =
    reading.accountId?.let { id -> toolSources.firstOrNull { it.accountId == id && it.id == reading.toolKey } }

fun Snapshot.quotaAnnotations(reading: Reading, showTime: Boolean, showCredits: Boolean, now: Instant): List<String> {
    val source = resetCreditsFor(reading)
    val countdown = if (showTime) reading.boundaryCountdown(now) ?: reading.boundaryLabel() + "时间未上报" else null
    val credit = source?.resetCredits
    val count = if (showCredits && (reading.toolKey == "codex" || credit != null)) credit.countLabel() else null
    val expiry = credit?.nextExpiry?.takeIf { count != null }?.let { "最近到期 " + displayClock(it) }
    val cached = source?.let { it.stale || locallyStale(it.observedAt, freshnessMs, now) } == true || stale
    return listOfNotNull(countdown, count?.let { it + if (cached) " · 缓存" else "" }, expiry)
}

fun Reading.boundaryLabel() = when (boundaryKind) {
    "expiry" -> "到期"
    "mixed" -> "重置／到期"
    else -> "重置"
}

fun Reading.boundaryCountdown(now: Instant): String? {
    val boundary = boundaryAt?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    if (!boundary.isAfter(now)) return "已过${boundaryLabel()}时间"
    val seconds = Duration.between(now, boundary).seconds
    val minutes = (seconds + 59) / 60
    val remaining = when {
        seconds < 60 -> "不足 1 分钟"
        minutes < 60 -> "$minutes 分"
        minutes < 1440 -> "${minutes / 60} 小时 ${minutes % 60} 分"
        else -> "${minutes / 1440} 天 ${minutes % 1440 / 60} 小时"
    }
    return "距${boundaryLabel()} $remaining"
}

fun locallyStale(timestamp: String?, freshnessMs: Long, now: Instant = Instant.now()): Boolean = runCatching {
    Duration.between(Instant.parse(timestamp), now).toMillis() > freshnessMs
}.getOrDefault(true)

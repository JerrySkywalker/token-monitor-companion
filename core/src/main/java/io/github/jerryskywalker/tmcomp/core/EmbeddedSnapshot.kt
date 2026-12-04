package io.github.jerryskywalker.tmcomp.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import kotlinx.serialization.Serializable

private const val MAX_WIRE_NUMBER = 9_007_199_254_740_991L
private val shortHours = Regex("""(\d{1,2})\s*(?:h|[- ]?hours?)""")

@Serializable
data class EmbeddedSnapshot(
    val version: Int = 1,
    val asOf: Long,
    val stale: Boolean,
    val today: Totals,
    val month: Totals,
    val tools: List<Usage>,
    val models: List<Usage>,
    val limits: List<Quota>,
    val limitsMore: List<Quota>,
    val trend: List<Day>,
    val devices: List<Device>,
) {
    @Serializable
    data class Totals(val tokens: Long?, val cost: Double?)

    @Serializable
    data class Usage(val label: String, val tokens: Long, val cost: Double?)

    @Serializable
    data class Quota(
        val label: String, val pct: Double?, val reset: Long?, val stale: Boolean,
        val period: String, val minutes: Long?,
    )

    @Serializable
    data class Day(val day: String, val tokens: Long?, val cost: Double?)

    @Serializable
    data class Device(val label: String, val tokens: Long?, val updated: Long?, val stale: Boolean, val named: Boolean = false)

    fun encode(): ByteArray = wireJson.encodeToString(serializer(), this).encodeToByteArray().also {
        require(it.size <= EmbeddedSnapshotTransfer.MAX_SNAPSHOT_BYTES) { "Embedded snapshot exceeds 8192 bytes" }
    }
}

fun Snapshot.toEmbeddedSnapshot(
    showDeviceNames: Boolean = false,
    collectorOrder: List<String> = emptyList(),
): EmbeddedSnapshot {
    val asOf = requireNotNull(retrievedAt.epochSeconds() ?: upstreamAt.epochSeconds()) {
        "Snapshot is missing a valid timestamp"
    }
    val candidates = embeddedQuotas(asOf)
    val (short, cycle) = candidates.partition { it.period == "session" || it.period == "day" }
    // Keep both populations visible when many accounts hit the two-page wire limit.
    val quotas = (0 until minOf(24, maxOf(short.size, cycle.size))).flatMap { index ->
        listOfNotNull(short.getOrNull(index), cycle.getOrNull(index))
    }.take(24)
    // Number anonymous devices before sorting so a reorder doesn't rename them.
    val deviceNumbers = collectors.withIndex().associate { it.value.key to it.index + 1 }
    return EmbeddedSnapshot(
        asOf = asOf, stale = stale, today = today.embeddedTotals(), month = month.embeddedTotals(),
        tools = today.tools.embeddedTop(), models = today.models.embeddedTop(),
        limits = quotas.take(12), limitsMore = quotas.drop(12),
        trend = history.embeddedTrend(asOf),
        devices = collectors.inDisplayOrder(collectorOrder).take(12).map { collector ->
            val updated = collector.updatedAt.epochSeconds()
            val name = if (showDeviceNames) collector.label.embeddedDeviceName() else null
            EmbeddedSnapshot.Device(name ?: "Device ${deviceNumbers.getValue(collector.key)}", collector.today.tokens.wireCount(), updated,
                stale || collector.stale || updated == null || asOf - updated > freshnessMs / 1000, named = name != null)
        },
    )
}

private fun String.embeddedDeviceName(): String? {
    val clean = buildString {
        this@embeddedDeviceName.codePoints().forEachOrdered { point ->
            if (Character.isISOControl(point) || Character.getType(point) == Character.FORMAT.toInt() ||
                Character.isWhitespace(point) || Character.isSpaceChar(point)) append(' ')
            else appendCodePoint(point)
        }
    }.trim().replace(Regex(" +"), " ")
    val length = minOf(22, clean.codePointCount(0, clean.length))
    return clean.substring(0, clean.offsetByCodePoints(0, length)).trimEnd().takeIf(String::isNotEmpty)
}

private fun Snapshot.embeddedQuotas(now: Long): List<EmbeddedSnapshot.Quota> =
    readings.filter { it.kind == "quota" && !it.unlimited }
        .groupBy { it.toolKey.lowercase() }.flatMap { (providerId, windows) ->
            val provider = providerId.wireLabel("Provider", 16)
            windows.groupBy { it.accountId ?: it.account }.values.flatMapIndexed { index, account ->
                account.sortedWith(compareBy<Reading> { it.stale }.thenByDescending { it.observedAt })
                    .distinctBy { it.id }
                    .mapNotNull { it.embeddedQuota(provider, index + 1, now, stale) }
            }
        }.sortedWith(compareBy({ it.stale }, { it.pct ?: 101.0 }))

private fun Reading.embeddedQuota(provider: String, account: Int, now: Long,
                                   snapshotStale: Boolean): EmbeddedSnapshot.Quota? {
    val pct = remainingPercent?.takeIf { it in 0.0..100.0 }
    val reset = boundaryAt.epochSeconds()
    if (pct == null && reset == null) return null
    val (period, minutes) = embeddedWindow()
    if (period == "unknown") return null
    val caption = if (period == "session" && minutes != null) {
        if (minutes % 60 == 0L) "${minutes / 60}h" else "${minutes}m"
    } else period.replaceFirstChar { it.uppercaseChar() }
    return EmbeddedSnapshot.Quota(
        "$provider #$account $caption".take(26), pct, reset,
        snapshotStale || stale || (reset != null && reset <= now), period, minutes,
    )
}

private fun Reading.embeddedWindow(): Pair<String, Long?> {
    val kind = windowKind.orEmpty().trim().lowercase()
    val title = label.trim().lowercase()
    val hours = shortHours.matchEntire(kind.ifBlank { title })?.groupValues?.get(1)?.toLongOrNull()
    val minutes = windowMinutes?.takeIf { it in 1..527_040 }
        ?: hours?.takeIf { it in 1..23 }?.times(60)
    val period = when {
        kind in setOf("month", "monthly") || (kind == "billing" &&
            ("month" in title || minutes != null && minutes in 40_320..44_640)) -> "month"
        kind in setOf("week", "weekly") -> "week"
        kind in setOf("day", "daily") -> "day"
        kind == "session" -> "session"
        kind == "billing" -> "billing"
        kind == "cycle" -> "cycle"
        "monthly" in title || minutes in setOf(40_320L, 43_200L, 44_640L) -> "month"
        "weekly" in title || minutes == 10_080L -> "week"
        "daily" in title || minutes == 1440L -> "day"
        minutes == null -> "unknown"
        minutes < 1440 -> "session"
        else -> "cycle"
    }
    return period to minutes
}

private fun List<TrendDay>.embeddedTrend(now: Long): List<EmbeddedSnapshot.Day> {
    val today = Instant.ofEpochSecond(now).atOffset(ZoneOffset.UTC).toLocalDate()
    val start = today.minusDays(29)
    val recent = mapNotNull { item ->
        val day = try { LocalDate.parse(item.date) } catch (_: DateTimeParseException) { null }
        day?.takeIf { it in start..today }?.let { it to item }
    }.toMap()
    if (recent.isEmpty()) return emptyList()
    return (0L..29L).map { offset ->
        val day = start.plusDays(offset)
        val item = recent[day]
        EmbeddedSnapshot.Day(day.toString().takeLast(5), item?.tokens.wireCount(), item?.costUsd.wireCost())
    }
}

private fun Period.embeddedTotals() = EmbeddedSnapshot.Totals(tokens.wireCount(), costUsd.wireCost())

private fun List<UsageEntry>.embeddedTop() = mapNotNull { item ->
    item.tokens.wireCount()?.let {
        EmbeddedSnapshot.Usage(item.key.wireLabel("Other", 22), it, item.costUsd.wireCost())
    }
}.sortedWith(compareByDescending<EmbeddedSnapshot.Usage> { it.tokens }.thenBy { it.label }).take(4)

private fun Long?.wireCount() = this?.takeIf { it in 0..MAX_WIRE_NUMBER }
private fun Double?.wireCost() = this?.takeIf { it in 0.0..MAX_WIRE_NUMBER.toDouble() }

private fun String?.epochSeconds(): Long? = try {
    this?.let { Instant.parse(it).epochSecond }?.takeIf { it in 1..253_402_300_799L }
} catch (_: DateTimeParseException) {
    null
}

private fun String.wireLabel(fallback: String, length: Int): String =
    map { if (it in ' '..'~' && it != '"' && it != '\\') it else ' ' }.joinToString("")
        .trim().replace(Regex(" +"), " ").take(length).ifBlank { fallback }

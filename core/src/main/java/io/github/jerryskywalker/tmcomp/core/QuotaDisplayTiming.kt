package io.github.jerryskywalker.tmcomp.core

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow

@ConsistentCopyVisibility
data class QuotaDisplayTiming internal constructor(
    private val countdowns: Set<Instant>,
    private val changes: Set<Instant>,
) {
    internal fun nextChange(now: Instant): Instant? =
        (countdowns.asSequence().mapNotNull { nextCountdownChange(now, it) } +
            changes.asSequence().filter { it.isAfter(now) }).minOrNull()

    fun updates() = flow {
        var now = Instant.now()
        emit(now)
        while (true) {
            val next = nextChange(now) ?: break
            delay(Duration.between(now, next).toMillis() + 1)
            now = Instant.now()
            SyncPerf.mark("quota-clock-timer")
            emit(now)
        }
    }
}

fun quotaDisplayTiming(
    countdowns: Iterable<String?>,
    observations: Iterable<String?> = emptyList(),
    freshnessMs: Long = 0,
    boundaries: Iterable<String?> = emptyList(),
): QuotaDisplayTiming {
    val changes = boundaries.mapNotNull { it.timestamp() } + observations.mapNotNull { value ->
        // locallyStale uses whole milliseconds and a strict greater-than comparison.
        runCatching { value.timestamp()?.plusMillis(freshnessMs)?.plusMillis(1) }.getOrNull()
    }
    return QuotaDisplayTiming(countdowns.mapNotNull { it.timestamp() }.toSet(), changes.toSet())
}

private fun String?.timestamp() = this?.let { runCatching { Instant.parse(it) }.getOrNull() }

private fun nextCountdownChange(now: Instant, boundary: Instant): Instant? {
    if (!boundary.isAfter(now)) return null
    val seconds = Duration.between(now, boundary).seconds
    val minutes = (seconds + 59) / 60
    return when {
        seconds < 60 -> boundary
        seconds == 60L -> boundary.minusSeconds(60).plusNanos(1)
        minutes < 1440 -> boundary.minusSeconds((minutes - 1) * 60)
        else -> boundary.minusSeconds((minutes / 60 * 60 - 1) * 60)
    }
}

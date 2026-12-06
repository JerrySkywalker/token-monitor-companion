package io.github.jerryskywalker.tmcomp.wear

import io.github.jerryskywalker.tmcomp.core.Mode
import io.github.jerryskywalker.tmcomp.core.WatchDisplay
import io.github.jerryskywalker.tmcomp.core.WatchStatus
import io.github.jerryskywalker.tmcomp.core.displayCompactTokens
import io.github.jerryskywalker.tmcomp.core.locallyStale
import io.github.jerryskywalker.tmcomp.core.quotaAnnotations
import io.github.jerryskywalker.tmcomp.core.resetCreditsFor
import io.github.jerryskywalker.tmcomp.core.value
import java.time.Duration
import java.time.Instant

internal const val TILE_RING_PROVIDER = "watch_ring_provider"

internal data class TileContent(
    val today: String,
    val month: String,
    val quota: String?,
    val annotations: List<String>,
    val status: String,
)

internal data class TilePlan(val content: TileContent, val refreshMillis: Long)

internal fun WatchView.tilePlan(choice: String?, now: Instant, freshnessAt: Instant = now): TilePlan {
    val data = snapshot
    val stale = config?.paused == true || error != null || report?.state == WatchStatus.OFFLINE ||
        data?.let { it.stale || locallyStale(it.upstreamAt, it.freshnessMs, freshnessAt) } == true
    val pin = data?.readings?.firstOrNull { it.id == config?.pinnedId }
    val display = config?.display ?: WatchDisplay()
    val detailed = display.tileResetTime || display.tileResetCredits
    val readings = data?.readings.orEmpty().filter { it.kind == "quota" }
    val provider = (choice ?: config?.ringProvider ?: pin?.toolKey)?.takeIf(String::isNotEmpty)
        ?: if (detailed) readings.minWithOrNull(
            compareBy({ it.stale }, { it.toolKey != "codex" }, { it.remainingPercent ?: 101.0 }),
        )?.toolKey else null
    val quota = readings.filter { it.toolKey == provider }
        .minWithOrNull(compareBy({ it.stale }, { !it.shortWindow }, { it.remainingPercent ?: 101.0 }))
    val quotaCached = quota?.let { it.stale || locallyStale(it.observedAt, data?.freshnessMs ?: 0, freshnessAt) } == true
    val annotations = if (detailed && data != null && quota != null) {
        data.quotaAnnotations(quota, display.tileResetTime, display.tileResetCredits, now).take(2)
    } else emptyList()
    val status = when {
        data == null -> "等待用量"
        stale -> "离线缓存"
        config?.mode == Mode.DIRECT -> "独立直连"
        else -> "手机推送"
    }
    val deadlines = buildList {
        if (!stale && data != null) {
            add(expiresAfter(data.upstreamAt, data.freshnessMs, now))
            if (!quotaCached && quota != null) add(expiresAfter(quota.observedAt, data.freshnessMs, now))
        }
        if (display.tileResetCredits && data != null && quota != null) {
            val source = data.resetCreditsFor(quota)
            if (!data.stale && source?.stale == false) add(expiresAfter(source.observedAt, data.freshnessMs, now))
        }
        if (display.tileResetTime) {
            val remaining = quota?.boundaryAt?.toInstant()?.let { Duration.between(now, it).seconds }
            if (remaining != null && remaining > 0) {
                add(if (remaining >= 86_400) ((remaining + 59) % 3600 + 1) * 1_000L else 60_000L)
            }
        }
    }
    val quotaLine = provider?.let {
        val value = quota?.value().takeUnless { stale || quotaCached } ?: "—"
        (quota?.provider ?: pin?.provider ?: it) + " · " + value
    }
    return TilePlan(TileContent(displayCompactTokens(data?.today?.tokens), displayCompactTokens(data?.month?.tokens),
        quotaLine, annotations, status), if (refreshMode == WatchRefreshMode.LOW) 0
        else deadlines.filterNotNull().minOrNull()?.coerceAtLeast(60_000L) ?: 0)
}

internal fun WatchView.tileComparisonTime(now: Instant) = snapshot?.retrievedAt?.toInstant() ?: now

private fun expiresAfter(at: String?, lifetime: Long, now: Instant): Long? =
    at?.toInstant()?.let { it.toEpochMilli() + lifetime + 1 - now.toEpochMilli() }?.takeIf { it > 0 }

private fun String.toInstant() = runCatching { Instant.parse(this) }.getOrNull()

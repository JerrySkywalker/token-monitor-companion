package io.github.jerryskywalker.tmcomp.mobile

import io.github.jerryskywalker.tmcomp.core.PhonePacket
import io.github.jerryskywalker.tmcomp.core.Snapshot
import io.github.jerryskywalker.tmcomp.core.TREND_SAMPLE_INTERVAL_MS
import io.github.jerryskywalker.tmcomp.core.WatchTrendPacket
import io.github.jerryskywalker.tmcomp.core.wireJson
import java.security.MessageDigest
import java.time.Instant
import kotlinx.serialization.Serializable

@Serializable
internal data class WatchDelivery(
    val content: String?,
    val revision: String?,
    val packet: String,
    val trendsReady: Boolean,
    val pending: Boolean = false,
    val freshness: WatchFreshness? = null,
) {
    val snapshotRevision get() = revision.takeIf { content != null }
}

@Serializable
internal data class WatchFreshness(val clocks: String, val refreshAt: Long)

internal data class WatchDeliveryPlan(
    val delivery: WatchDelivery,
    val packet: PhonePacket?,
    val trends: WatchTrendPacket?,
)

internal fun planWatchDelivery(
    packet: PhonePacket, trends: WatchTrendPacket?, previous: WatchDelivery?,
): WatchDeliveryPlan {
    val header = packet.copy(snapshot = null)
    val snapshot = packet.snapshot
    val fetchedAt = snapshot?.retrievedAt?.let(Instant::parse)
    val freshness = snapshot?.let { watchFreshness(it, requireNotNull(fetchedAt)) }
    val content = snapshot?.let {
        val trendContent = trends?.copy(retrievedAt = "", samples = trends.samples.map { sample ->
            sample.copy(at = sample.at / TREND_SAMPLE_INTERVAL_MS * TREND_SAMPLE_INTERVAL_MS)
        })
        fingerprint(packet.binding, packet.origin, packet.sourceProfile.orEmpty(),
            wireJson.encodeToString(it.withoutObservationTimes()), wireJson.encodeToString(trendContent))
    }
    val priorFreshness = previous?.freshness
    val refreshFreshness = freshness != null && priorFreshness != null && freshness.clocks != priorFreshness.clocks &&
        requireNotNull(fetchedAt).toEpochMilli() >= priorFreshness.refreshAt
    val unchanged = content != null && content == previous?.content && !refreshFreshness
    val revision = when {
        snapshot == null || unchanged -> previous?.revision
        else -> {
            val at = requireNotNull(fetchedAt)
            val last = previous?.revision?.let(Instant::parse)
            if (last == null || at.isAfter(last)) snapshot.retrievedAt else last.plusNanos(1).toString()
        }
    }
    val packetFingerprint = fingerprint(wireJson.encodeToString(header), content.orEmpty(),
        revision.orEmpty().takeIf { snapshot != null }.orEmpty())
    val trendsReady = unchanged && previous?.trendsReady == true
    val outgoing = if (packetFingerprint != previous?.packet || previous?.pending == true) {
        header.copy(snapshot = snapshot?.copy(retrievedAt = requireNotNull(revision)))
    } else null
    val delivery = WatchDelivery(content, revision, packetFingerprint, trendsReady,
        freshness = if (outgoing == null) priorFreshness else freshness)
    return WatchDeliveryPlan(delivery, outgoing,
        trends?.takeUnless { trendsReady }?.copy(retrievedAt = requireNotNull(revision)))
}

private fun Snapshot.withoutObservationTimes() = copy(retrievedAt = "", upstreamAt = null,
    readings = readings.map { it.copy(observedAt = null) },
    toolSources = toolSources.map { it.copy(observedAt = null) },
    collectors = collectors.map { it.copy(updatedAt = null) })

private fun watchFreshness(snapshot: Snapshot, fetchedAt: Instant): WatchFreshness {
    val clocks = buildList {
        add(snapshot.upstreamAt.takeUnless { snapshot.stale })
        snapshot.readings.forEach { add(it.observedAt.takeUnless { _ -> it.stale }) }
        snapshot.toolSources.forEach { add(it.observedAt.takeUnless { _ -> it.stale }) }
        snapshot.collectors.forEach { add(it.updatedAt.takeUnless { _ -> it.stale }) }
    }
    val now = fetchedAt.toEpochMilli()
    val usual = now + minOf(TREND_SAMPLE_INTERVAL_MS, snapshot.freshnessMs / 2)
    val oldest = clocks.filterNotNull().mapNotNull { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }.minOrNull()
    // Refresh advancing clocks before the oldest previously displayed reading would look stale.
    val beforeExpiry = oldest?.let { (it + snapshot.freshnessMs - 15_000L).coerceAtLeast(now + 10_000L) }
    return WatchFreshness(fingerprint(wireJson.encodeToString(clocks)), minOf(usual, beforeExpiry ?: usual))
}

private fun fingerprint(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in fields) {
        digest.update(field.encodeToByteArray())
        digest.update(0)
    }
    return digest.digest().toHexString()
}

package io.github.jerryskywalker.tmcomp.mobile

import io.github.jerryskywalker.tmcomp.core.Period
import io.github.jerryskywalker.tmcomp.core.PhonePacket
import io.github.jerryskywalker.tmcomp.core.Snapshot
import io.github.jerryskywalker.tmcomp.core.TrendCounter
import io.github.jerryskywalker.tmcomp.core.TrendSample
import io.github.jerryskywalker.tmcomp.core.WatchConfig
import io.github.jerryskywalker.tmcomp.core.WatchTrendPacket
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchDeliveryTest {
    private val at = "2026-01-01T12:00:00Z"
    private val later = "2026-01-01T12:00:15Z"
    private val snapshot = Snapshot(1, retrievedAt = at, stale = false, today = Period(42),
        month = Period(90), readings = emptyList())
    private val packet = PhonePacket("binding", "https://example.test", WatchConfig("watch", "Wear"), snapshot,
        sourceProfile = "profile")
    private val trends = WatchTrendPacket("binding", at, emptyList(),
        listOf(TrendSample(Instant.parse(at).toEpochMilli(), TrendCounter(42))))

    @Test fun changesToFetchTimeAndSamplingTimeInTheSameBucketDoNotRepublish() {
        val first = planWatchDelivery(packet, trends, null).delivery.copy(trendsReady = true)
        val repeated = planWatchDelivery(packet.copy(snapshot = snapshot.copy(retrievedAt = later)),
            trends.copy(retrievedAt = later, samples = listOf(trends.samples.single().copy(at = Instant.parse(later).toEpochMilli()))),
            first)
        assertEquals(first, repeated.delivery)
        assertNull(repeated.packet)
        assertNull(repeated.trends)
    }

    @Test fun changedTrendAndStaleStateGetNewMonotonicRevisions() {
        val first = planWatchDelivery(packet, trends, null).delivery.copy(trendsReady = true)
        val revisedTrends = trends.copy(samples = listOf(trends.samples.single().copy(total = TrendCounter(44))))
        val changed = planWatchDelivery(packet, revisedTrends, first)
        val revision = requireNotNull(changed.packet?.snapshot?.retrievedAt)
        assertTrue(Instant.parse(revision).isAfter(Instant.parse(at)))
        assertEquals(revision, changed.trends?.retrievedAt)
        val next = planWatchDelivery(packet.copy(snapshot = snapshot.copy(stale = true)), revisedTrends, changed.delivery)
        assertEquals(true, next.packet?.snapshot?.stale)
        assertTrue(Instant.parse(next.delivery.revision).isAfter(Instant.parse(revision)))
    }

    @Test fun configStillGoesThroughWithoutReplayingTrendsAndMissingTrendsAreRetried() {
        val pending = planWatchDelivery(packet, trends, null).delivery
        val retry = planWatchDelivery(packet, trends, pending)
        assertEquals(at, retry.trends?.retrievedAt)
        assertNull(retry.packet)
        val changed = planWatchDelivery(packet.copy(config = packet.config.copy(version = 1)), trends,
            pending.copy(trendsReady = true))
        assertEquals(1, changed.packet?.config?.version)
        assertEquals(at, changed.packet?.snapshot?.retrievedAt)
        assertNull(changed.trends)
    }

    @Test fun switchingSourceOrClearingSnapshotIsNeverSuppressed() {
        val first = planWatchDelivery(packet, trends, null).delivery.copy(trendsReady = true)
        val switched = planWatchDelivery(packet.copy(sourceProfile = "another"), trends, first)
        assertEquals("another", switched.packet?.sourceProfile)
        val cleared = planWatchDelivery(packet.copy(snapshot = null), null, switched.delivery)
        assertEquals(false, cleared.packet?.detached)
        assertNull(cleared.packet?.snapshot)
        assertNull(cleared.delivery.snapshotRevision)
    }

    @Test fun interruptedDeliveryIsRetriedAndAReversionIsNewerThanTheAttempt() {
        val first = planWatchDelivery(packet, trends, null).delivery.copy(trendsReady = true)
        val changed = packet.copy(snapshot = snapshot.copy(today = Period(44), retrievedAt = later))
        val pending = planWatchDelivery(changed, trends, first).delivery.copy(pending = true)
        val retry = planWatchDelivery(changed, trends, pending)
        assertEquals(later, retry.packet?.snapshot?.retrievedAt)
        assertEquals(later, retry.trends?.retrievedAt)
        val reverted = planWatchDelivery(packet, trends, pending)
        assertTrue(Instant.parse(reverted.delivery.snapshotRevision).isAfter(Instant.parse(later)))
    }

    @Test fun sourceClocksAreCoalescedButCanAdvanceBeforeTheOldSnapshotExpires() {
        val aging = snapshot.copy(freshnessMs = 600_000, upstreamAt = "2026-01-01T11:50:25Z")
        val first = planWatchDelivery(packet.copy(snapshot = aging), trends, null).delivery.copy(trendsReady = true)
        val advanced = aging.copy(upstreamAt = at)
        val early = planWatchDelivery(packet.copy(snapshot = advanced.copy(retrievedAt = "2026-01-01T12:00:05Z")), trends, first)
        assertNull(early.packet)
        assertNull(early.trends)
        assertEquals(first, early.delivery)
        val due = planWatchDelivery(packet.copy(snapshot = advanced.copy(retrievedAt = later)), trends, first)
        assertEquals(at, due.packet?.snapshot?.upstreamAt)
        assertEquals(later, due.delivery.snapshotRevision)
        assertEquals(later, due.trends?.retrievedAt)
    }
}

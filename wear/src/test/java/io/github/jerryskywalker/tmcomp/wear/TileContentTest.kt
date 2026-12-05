package io.github.jerryskywalker.tmcomp.wear

import io.github.jerryskywalker.tmcomp.core.Mode
import io.github.jerryskywalker.tmcomp.core.Period
import io.github.jerryskywalker.tmcomp.core.Report
import io.github.jerryskywalker.tmcomp.core.Snapshot
import io.github.jerryskywalker.tmcomp.core.WatchConfig
import io.github.jerryskywalker.tmcomp.core.WatchStatus
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TileContentTest {
    private val now = Instant.parse("2026-01-01T12:00:00Z")
    private val data = Snapshot(1, 600_000, now.toString(), now.toString(), false, Period(42), Period(90), emptyList())
    private val view = WatchView(config = WatchConfig("watch", "Watch"), snapshot = data)

    @Test fun tileContentIgnoresSourceClockAndNonVisualConfiguration() {
        val later = now.plusSeconds(30)
        val same = view.copy(snapshot = data.copy(retrievedAt = later.toString(), upstreamAt = later.toString()),
            config = view.config?.copy(refreshMinutes = 60))
        assertEquals(view.tilePlan(null, now).content, same.tilePlan(null, later).content)
        assertNotEquals(view.tilePlan(null, now).content, view.copy(snapshot = data.copy(today = Period(43))).tilePlan(null, now).content)
    }

    @Test fun tileSchedulesOnlyAnActualExpiryAndShowsCacheWhenPhoneDisconnects() {
        assertEquals(600_001L, view.tilePlan(null, now).refreshMillis)
        val expired = view.tilePlan(null, now.plusSeconds(601))
        assertEquals(0L, expired.refreshMillis)
        assertEquals("离线缓存", expired.content.status)
        val offline = view.copy(report = Report(0, 1, Mode.PHONE, WatchStatus.OFFLINE)).tilePlan(null, now)
        assertEquals(expired, offline)
        assertEquals(0L, WatchView().tilePlan(null, now).refreshMillis)
    }
}

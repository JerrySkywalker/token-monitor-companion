package io.github.jerryskywalker.tmcomp.wear

import io.github.jerryskywalker.tmcomp.core.Mode
import io.github.jerryskywalker.tmcomp.core.Period
import io.github.jerryskywalker.tmcomp.core.Report
import io.github.jerryskywalker.tmcomp.core.Snapshot
import io.github.jerryskywalker.tmcomp.core.WatchConfig
import io.github.jerryskywalker.tmcomp.core.WatchStatus
import io.github.jerryskywalker.tmcomp.core.wireJson
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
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
        val automatic = view.copy(refreshMode = WatchRefreshMode.HIGH)
        assertEquals(600_001L, automatic.tilePlan(null, now).refreshMillis)
        val expired = automatic.tilePlan(null, now.plusSeconds(601))
        assertEquals(0L, expired.refreshMillis)
        assertEquals("离线缓存", expired.content.status)
        val offline = automatic.copy(report = Report(0, 1, Mode.PHONE, WatchStatus.OFFLINE)).tilePlan(null, now)
        assertEquals(expired, offline)
        assertEquals(0L, WatchView().tilePlan(null, now).refreshMillis)
    }

    @Test fun lowPowerTileShowsSavedUsageWithoutAskingForAScheduledUpdate() {
        val low = view.tilePlan(null, now)
        assertEquals("42", low.content.today)
        assertEquals(0L, low.refreshMillis)
    }

    @Test fun oldViewDefaultsToLowPowerAndExplicitChoiceIsRestored() {
        val old = """{"localOnly":true,"directLive":true,"directBackground":true}"""
        val restored = wireJson.decodeFromString<WatchView>(old)
        assertEquals(WatchView(localOnly = true, refreshMode = WatchRefreshMode.LOW), restored)
        val optedIn = view.copy(refreshMode = WatchRefreshMode.HIGH)
        assertEquals(optedIn, wireJson.decodeFromString<WatchView>(wireJson.encodeToString(optedIn)))
    }
}

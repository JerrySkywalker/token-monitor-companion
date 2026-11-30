package io.github.jerryskywalker.tmcomp.mobile

import io.github.jerryskywalker.tmcomp.core.*
import org.junit.Assert.*
import org.junit.Test

class UsageDateTest {
    private val earlier = "2026-11-25"
    private val zero = "2026-11-26"
    private val missing = "2026-11-27"
    private val data = Snapshot(1, retrievedAt = "2026-11-30T12:00:00Z", stale = false,
        today = Period(tokens = 500), month = Period(tokens = 6000), readings = emptyList(),
        history = listOf(TrendDay(earlier, 42, 0.15, tools = listOf(UsageEntry("codex", "Codex", 42))),
            TrendDay(zero, 0, 0.0), TrendDay(missing)),
        collectors = listOf(Collector("test-device", "Fixture", Period(tokens = 100), Period())),
        analytics = UsageAnalytics(deviceDaily = mapOf("test-device" to listOf(TrendDay(earlier, 15, null))))
    )

    @Test fun historicalDateUsesItsOwnTotalAndBreakdown() {
        val selected = data.period(DashboardScope(Range.TODAY, day = earlier))!!
        assertEquals(42L, selected.tokens)
        assertEquals("codex", selected.tools.single().key)
        assertEquals(15L, data.period(DashboardScope(Range.TODAY, "test-device", earlier))?.tokens)
        assertEquals(500L, data.period(DashboardScope())?.tokens)
    }

    @Test fun knownZeroAndMissingDateRemainDistinct() {
        assertEquals(0L, data.period(DashboardScope(day = zero))?.tokens)
        assertNull(data.period(DashboardScope(day = missing)))
        assertNull(data.period(DashboardScope(day = earlier, device = "unknown")))
        assertNull(data.period(DashboardScope(day = "invalid")))
    }

    @Test fun officialFixedDayTotalPreservesAvailableComponents() {
        val available = Period(tokens = 40, output = 12, unpricedTokens = 2)
        val scope = DashboardScope(day = earlier, dayTotals = available)
        assertEquals(available, data.period(scope))
        assertNull(wireJson.decodeFromString<DashboardScope>(wireJson.encodeToString(scope)).dayTotals)
    }
}

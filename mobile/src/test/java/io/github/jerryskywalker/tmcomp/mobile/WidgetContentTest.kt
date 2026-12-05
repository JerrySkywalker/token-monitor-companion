package io.github.jerryskywalker.tmcomp.mobile

import io.github.jerryskywalker.tmcomp.core.CandleColors
import io.github.jerryskywalker.tmcomp.core.Period
import io.github.jerryskywalker.tmcomp.core.Snapshot
import io.github.jerryskywalker.tmcomp.core.TrendIntervals
import io.github.jerryskywalker.tmcomp.core.TrendStyle
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WidgetContentTest {
    private val now = Instant.parse("2026-01-01T12:00:00Z")
    private val snapshot = Snapshot(1, 600_000, now.toString(), now.toString(), false,
        Period(42), Period(90), emptyList())

    private fun widget(data: Snapshot = snapshot, error: String? = null) =
        WidgetView(WidgetSelection(), PhoneState(snapshot = data, usageError = error), TrendStyle.LINE, TrendIntervals(),
            null, AppTheme.SYSTEM, FavoriteQuotaDisplay(), CandleColors.GREEN_UP, UsageCurrency())

    @Test fun summaryFrameIgnoresRelayClockAndAChangeOutsideTheSelectedRange() {
        val later = now.plusSeconds(30)
        val same = snapshot.copy(retrievedAt = later.toString(), upstreamAt = later.toString(), month = Period(100))
        assertEquals(widget().rendered(now), widget(same).rendered(later))
        assertNotEquals(widget().rendered(now), widget(same.copy(today = Period(43))).rendered(later))
    }

    @Test fun cacheStateAndRecoveryAreVisibleEvenWithTheSameNumbers() {
        val cached = widget(error = "offline").rendered(now)
        assertNotEquals(widget().rendered(now), cached)
        assertEquals(widget().rendered(now.plusSeconds(601)), cached)
        assertNotEquals(cached, widget(snapshot.copy(upstreamAt = now.plusSeconds(601).toString()))
            .rendered(now.plusSeconds(601)))
    }
}

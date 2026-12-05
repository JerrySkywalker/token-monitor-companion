package io.github.jerryskywalker.tmcomp.core

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuotaDisplayTimingTest {
    private val reset = Instant.parse("2026-12-05T12:00:27Z")

    @Test fun minuteAndLastMinuteLabelsUseTheResetTimeAsTheirAnchor() {
        val timing = quotaDisplayTiming(listOf(reset.toString()))
        assertEquals(reset.minusSeconds(120), timing.nextChange(reset.minusSeconds(160)))
        assertEquals(reset.minusSeconds(60), timing.nextChange(reset.minusSeconds(120)))
        assertEquals(reset.minusSeconds(60).plusNanos(1), timing.nextChange(reset.minusSeconds(60)))
        assertEquals(reset, timing.nextChange(reset.minusSeconds(59)))
        assertNull(timing.nextChange(reset))
    }

    @Test fun dayLabelsOnlyWakeWhenTheDisplayedHourChanges() {
        val timing = quotaDisplayTiming(listOf(reset.toString()))
        assertEquals(reset.minusSeconds(47 * 3600L + 59 * 60), timing.nextChange(reset.minusSeconds(48 * 3600L)))
        assertEquals(reset.minusSeconds(1439 * 60L), timing.nextChange(reset.minusSeconds(1440 * 60L)))
    }

    @Test fun freshnessAndRingExpiryCanFallBetweenCountdownUpdates() {
        val observed = reset.minusSeconds(120)
        val ringExpiry = reset.minusSeconds(70)
        val staleTime = observed.plusMillis(40_001)
        val timing = quotaDisplayTiming(listOf(reset.toString()), listOf(observed.toString()), 40_000, listOf(ringExpiry.toString()))
        assertEquals(staleTime, timing.nextChange(reset.minusSeconds(119)))
        assertEquals(ringExpiry, timing.nextChange(staleTime))
        assertEquals(reset.minusSeconds(60), timing.nextChange(ringExpiry))
    }

    @Test fun missingAndExpiredTimesDoNotScheduleAWake() {
        val timing = quotaDisplayTiming(listOf(null, "invalid"), listOf(reset.minusSeconds(1).toString()))
        assertNull(timing.nextChange(reset))
    }
}

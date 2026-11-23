package io.github.jerryskywalker.tmcomp.core

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageAnalyticsTest {
    @Test
    fun calendarPreservesZeroAndGapsAndCountsConsecutiveDays() {
        val rows = listOf(TrendDay("2026-11-19", 7), TrendDay("2026-11-20", null),
            TrendDay("2026-11-21", 12), TrendDay("2026-11-22", 8), TrendDay("2026-11-23", 0))
        assertEquals(ActivityCounts(3, 2, 2, 4), calendarCounts(rows, LocalDate.parse("2026-11-23")))
    }

    @Test
    fun projectionRetainsSessionAvailabilityAndCoverageWithoutSharingItToWatch() {
        val stats = wireJson.decodeFromString<HubStats>("""
            {"periods":{"today":{"totalTokens":100,"sessions":{
               "codex:s1":{"client":"codex","sessionId":"s1","totalTokens":33,"title":"private display text",
               "lastUsedAt":"2026-11-23T03:00:00Z","contextTokens":10,"contextWindow":20,"turnEnded":false}}},
               "month":{"totalTokens":120}},
             "sessionDetailsOmitted":{"today":3},
             "devices":[{"deviceId":"test","periods":{"today":{"sessions":{"codex:s1":{
                "client":"codex","sessionId":"s1","totalTokens":33}}}}}]}
        """.trimIndent())
        val history = wireJson.decodeFromString<HubHistory>("""
            {"dailyTotals":[{"date":"2025-05-01","tokens":12}],
             "daily":[{"date":"2026-11-23","tokens":100,"perModel":{"fixture-model":{"tokens":50}}}],
             "summary":{"activeDaysComplete":true}}
        """.trimIndent())
        val snapshot = projectHub(stats, history, Instant.parse("2026-11-23T05:00:00Z"),
            historyDays = 366, includeAnalytics = true)
        val analytics = requireNotNull(snapshot.analytics)
        assertTrue(analytics.calendar.lifetimeComplete)
        val session = analytics.sessions.getValue("today")
        val row = session.rows.single()
        assertEquals(3, session.omitted)
        assertFalse(analytics.sessions.getValue("month").supported)
        assertEquals(33L, row.tokens)
        assertEquals(20L, row.contextLimit)
        assertEquals(false, row.turnEnded)
        assertEquals(1, row.deviceKeys.size)
        assertNull(row.title)
        assertEquals(50L, snapshot.history.last().models.single().tokens)
        assertNull(snapshot.forWatch(null, keepTrends = true).analytics)
        assertTrue(snapshot.forWatch(null, keepTrends = true).history.last().models.isEmpty())
    }
}

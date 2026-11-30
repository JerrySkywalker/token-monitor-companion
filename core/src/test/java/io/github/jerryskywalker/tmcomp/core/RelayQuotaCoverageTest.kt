package io.github.jerryskywalker.tmcomp.core

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayQuotaCoverageTest {
    private val now = Instant.parse("2026-11-30T10:00:00Z")

    @Test fun resetCreditsSurviveSharedSnapshotWithNoCredentialOrGrantDetailOnWatch() {
        val stats = wireJson.decodeFromString<HubStats>("""
            {"updatedAt":"2026-11-30T10:00:00Z","periods":{},"limits":{"providers":[
              {"provider":"codex","accountKey":"fixture-positive","status":"ok","updatedAt":"2026-11-30T10:00:00Z",
                "resetCredits":{"availableCount":2,"nextExpiresAt":"2026-12-02T10:00:00Z",
                  "expirations":["2026-12-03T10:00:00Z","2026-12-01T10:00:00Z"]},
                "windows":[{"kind":"session","label":"5-hour","resetsAt":"2026-11-30T10:05:00Z"}]},
              {"provider":"codex","accountKey":"fixture-zero","resetCredits":{"availableCount":0},"windows":[]},
              {"provider":"codex","accountKey":"fixture-missing","windows":[]},
              {"provider":"claude","accountKey":"fixture-claude","resetCredits":{"availableCount":1,
                "grants":[{"label":"Grant","resetsLeft":1,"usableNow":false,"clears":["weekly"]}]},"windows":[]}
            ]}}
        """.trimIndent())
        val phone = projectHub(stats, null, now, includeAnalytics = true)
        val wear = phone.forWatch(null)
        val direct = projectHub(stats, null, now)
        assertEquals(listOf(2L, 0L, null, 1L), phone.toolSources.map { it.resetCredits?.availableCount })
        assertEquals(phone.toolSources.map { it.resetCredits?.availableCount }, wear.toolSources.map { it.resetCredits?.availableCount })
        assertEquals(phone.toolSources.map { it.resetCredits?.availableCount }, direct.toolSources.map { it.resetCredits?.availableCount })
        assertEquals("可用重置 0 次", wear.toolSources[1].resetCredits.countLabel())
        assertEquals("可用重置：未上报", wear.toolSources[2].resetCredits.countLabel())
        assertEquals("2026-12-01T10:00:00Z", wear.toolSources.first().resetCredits?.nextExpiry)
        assertTrue(wear.toolSources.all { it.sourceDeviceKey == null })
        assertFalse(phone.toolSources.last().resetCredits!!.grants.single().usableNow!!)
        assertTrue(wear.toolSources.last().resetCredits!!.grants.isEmpty())
        assertEquals("距重置 5 分", wear.readings.single().boundaryCountdown(now))
        assertEquals("已过重置时间", wear.readings.single().boundaryCountdown(now.plusSeconds(300)))
        assertEquals("距到期 5 分", wear.readings.single().copy(boundaryKind = "expiry").boundaryCountdown(now))
        assertEquals("距重置／到期 5 分", wear.readings.single().copy(boundaryKind = "mixed").boundaryCountdown(now))
    }

    @Test fun publicQuotaKeepsAnonymousAccountsSeparateWithoutMixingTheirHistory() {
        val stats = wireJson.decodeFromString<HubStats>("""
            {"periods":{},"limits":{"updatedAt":"2026-11-30T10:00:00Z","providers":[
              {"provider":"codex","resetCredits":{"availableCount":0},"windows":[{"kind":"weekly","remainingPercent":50}]},
              {"provider":"codex","resetCredits":{"availableCount":2},"windows":[{"kind":"weekly","remainingPercent":30}]},
              {"provider":"codex","windows":[{"kind":"weekly","remainingPercent":20}]}
            ]}}
        """.trimIndent())
        val snap = projectHub(stats, null, now, includeAnalytics = true)
        val wear = wireJson.decodeFromString<Snapshot>(wireJson.encodeToString(snap.forWatch(null)))
        assertEquals(3, wear.readings.map { it.accountId }.distinct().size)
        assertEquals(listOf(0L, 2L, null), wear.toolSources.map { it.resetCredits?.availableCount })
        assertTrue(snap.readings.all { it.anonymousAccount && it.observeQuota(now) == null })
    }

    @Test fun perModelUsageAndSourceMetadataAreAvailableOnPhone() {
        val stats = wireJson.decodeFromString<HubStats>("""
            {"periods":{"today":{"totalTokens":100,"clients":{"codex":100},"clientCacheReads":{"codex":0},
                "models":{"openai/gpt-5":100},"modelOutputs":{"openai/gpt-5":21},"modelUnpricedTokens":{"openai/gpt-5":25}}},
              "limits":{"providers":[{"provider":"codex","accountKey":"fixture","sourceDeviceId":"source",
                "sourceDetail":"oauth","usageSummary":{"period":"month","requests":0},
                "windows":[{"kind":"daily","resetsAt":"2026-12-02T10:00:00Z","boundaryKind":"mixed"}]}]},
              "devices":[{"deviceId":"source","agentRuntime":"headless-agent","clientStatus":{"codex":"active"},
                "limits":{"providers":[{"provider":"codex","accountKey":"fixture","resetCredits":{"availableCount":0}}]}}]}
        """.trimIndent())
        val snap = projectHub(stats, null, now, includeAnalytics = true)
        assertEquals(0L, snap.today.tools.single().cacheRead)
        assertEquals(21L, snap.today.models.single().output)
        assertEquals(25L, snap.today.models.single().unpriced)
        assertEquals(snap.collectors.single().key, snap.toolSources.single().sourceDeviceKey)
        assertEquals(0.0, snap.toolSources.single().usageSummary?.metrics?.get("requests") ?: -1.0, 0.0)
        assertEquals(0L, snap.collectors.single().quotaSources.single().resetCredits?.availableCount)
        assertNull(snap.forWatch(null).toolSources.single().sourceDeviceKey)
        assertTrue(snap.forWatch(null).collectors.single().quotaSources.isEmpty())
    }

    @Test fun observedCycleChangesAndAliasGroupingKeepTheirOwnSemantics() {
        val before = QuotaObservation(9000, "2026-11-30", 20.0, "%", resetAt = 10000)
        val after = QuotaObservation(11000, "2026-11-30", 90.0, "%", resetAt = 15000)
        assertTrue(after.resetObservedSince(before))
        assertFalse(after.copy(at = 9999).resetObservedSince(before))
        assertFalse(after.copy(resetAt = null).resetObservedSince(before))
        assertNull(after.changeSince(before))
        val models = listOf("gpt-5", "openai/gpt-5", "some/model")
        val resolve = RelayModelPresentation(aliases = mapOf("gpt-5" to "canonical"), grouping = "duplicates").modelResolver(models)
        assertEquals(listOf("canonical", "canonical", "some/model"), models.map(resolve))
        val merged = mergeUsageEntries(listOf(UsageEntry("a", "A", 5, unpriced = 0),
            UsageEntry("a", "A", 8))).single()
        assertEquals(13L, merged.tokens)
        assertNull(merged.unpriced)
    }
}

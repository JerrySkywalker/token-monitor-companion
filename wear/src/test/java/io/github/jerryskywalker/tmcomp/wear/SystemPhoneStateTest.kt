package io.github.jerryskywalker.tmcomp.wear

import io.github.jerryskywalker.tmcomp.core.Period
import io.github.jerryskywalker.tmcomp.core.Collector
import io.github.jerryskywalker.tmcomp.core.HubConnection
import io.github.jerryskywalker.tmcomp.core.Mode
import io.github.jerryskywalker.tmcomp.core.Snapshot
import io.github.jerryskywalker.tmcomp.core.WatchConfig
import io.github.jerryskywalker.tmcomp.core.WatchStatus
import io.github.jerryskywalker.tmcomp.core.wireJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemPhoneStateTest {
    private val old = "2026-11-30T13:00:00Z"
    private val next = "2026-11-30T13:03:00Z"
    private val snapshot = Snapshot(1, retrievedAt = old, today = Period(), month = Period(),
        readings = emptyList(), stale = false)

    @Test fun disconnectedSnapshotRemainsCachedUntilAUsableSnapshotArrives() {
        assertEquals(WatchStatus.WAITING, systemPhoneStatus(false, null))
        assertEquals(WatchStatus.OFFLINE, systemPhoneStatus(false, snapshot))
        assertEquals(WatchStatus.READY, systemPhoneStatus(true, snapshot.copy(stale = true)))
        assertEquals(WatchStatus.READY, systemPhoneStatus(true, snapshot.copy(retrievedAt = next)))
    }

    @Test fun slowerPollingRequiresAnOnlinePhone() {
        assertEquals(4_000L, phoneStatusInterval(null))
        assertEquals(4_000L, phoneStatusInterval(false))
        assertEquals(12_000L, phoneStatusInterval(true))
    }

    @Test fun duplicateRevisionIsIdempotentAndAnOlderOneCannotReplaceIt() {
        assertTrue(canApplyPhoneSnapshot(next, null))
        assertTrue(canApplyPhoneSnapshot(next, next))
        assertTrue(canApplyPhoneSnapshot(next, old))
        assertFalse(canApplyPhoneSnapshot(old, next))
        assertFalse(canApplyPhoneSnapshot("invalid", null))
    }

    @Test fun directCollectorOrderKeepsMissingRowsAndLeavesPhoneOrderAuthoritative() {
        val hub = HubConnection("https://first.invalid", "fixture")
        val other = HubConnection("https://second.invalid", "fixture")
        val collectors = listOf("a", "b", "c").map { Collector(it, it, Period(), Period()) }
        val direct = WatchConfig("watch", "Fixture Wear", mode = Mode.DIRECT)
        val initial = WatchView(config = direct, snapshot = snapshot.copy(collectors = collectors))
        val saved = initial.withDirectCollectorMove(hub, "b", -1)
        val missing = saved.copy(snapshot = snapshot.copy(collectors = collectors.filterNot { it.key == "b" }))
        val reordered = missing.withDirectCollectorMove(hub, "c", -1).copy(snapshot = initial.snapshot)
        val restored = wireJson.decodeFromString(WatchView.serializer(), wireJson.encodeToString(WatchView.serializer(), reordered))
        assertEquals(listOf("b", "c", "a"), restored.collectorsForDisplay(hub).map { it.key })
        assertEquals(listOf("a", "b", "c"), restored.collectorsForDisplay(other).map { it.key })
        val phone = restored.copy(config = direct.copy(mode = Mode.PHONE))
        assertEquals(listOf("a", "b", "c"), phone.collectorsForDisplay(hub).map { it.key })
        assertEquals(phone, phone.withDirectCollectorMove(hub, "b", -1))
        assertEquals(initial.snapshot, restored.snapshot)
    }

    @Test fun authenticatedContactExpiresAndCannotCarryOverToAnotherBinding() {
        val contact = RecentPhoneContact()
        val phone = PhoneLink("device", "binding")
        assertFalse(contact.isRecent(phone, 1000))
        contact.record(phone, 1000)
        assertTrue(contact.isRecent(phone, 1000))
        assertTrue(contact.isRecent(phone, 10_999))
        assertFalse(contact.isRecent(phone, 11_000))
        assertFalse(contact.isRecent(phone.copy(binding = "new"), 1001))
    }
}

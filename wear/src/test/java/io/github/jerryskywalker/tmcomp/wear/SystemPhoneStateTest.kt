package io.github.jerryskywalker.tmcomp.wear

import io.github.jerryskywalker.tmcomp.core.Period
import io.github.jerryskywalker.tmcomp.core.Snapshot
import io.github.jerryskywalker.tmcomp.core.WatchStatus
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
        assertEquals(WatchStatus.OFFLINE, systemPhoneStatus(true, snapshot.copy(stale = true)))
        assertEquals(WatchStatus.READY, systemPhoneStatus(true, snapshot.copy(retrievedAt = next)))
    }

    @Test fun duplicateRevisionIsIdempotentAndAnOlderOneCannotReplaceIt() {
        assertTrue(canApplyPhoneSnapshot(next, null))
        assertTrue(canApplyPhoneSnapshot(next, next))
        assertTrue(canApplyPhoneSnapshot(next, old))
        assertFalse(canApplyPhoneSnapshot(old, next))
        assertFalse(canApplyPhoneSnapshot("invalid", null))
    }
}

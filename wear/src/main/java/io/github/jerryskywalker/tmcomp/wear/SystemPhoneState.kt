package io.github.jerryskywalker.tmcomp.wear

import io.github.jerryskywalker.tmcomp.core.Snapshot
import io.github.jerryskywalker.tmcomp.core.WatchStatus
import java.time.Instant

internal fun canApplyPhoneSnapshot(candidate: String, current: String?): Boolean = runCatching {
    val incoming = Instant.parse(candidate)
    current == null || !incoming.isBefore(Instant.parse(current))
}.getOrDefault(false)

internal fun systemPhoneStatus(connected: Boolean, snapshot: Snapshot?): WatchStatus = when {
    !connected -> if (snapshot == null) WatchStatus.WAITING else WatchStatus.OFFLINE
    snapshot == null -> WatchStatus.WAITING
    snapshot.stale -> WatchStatus.OFFLINE
    else -> WatchStatus.READY
}

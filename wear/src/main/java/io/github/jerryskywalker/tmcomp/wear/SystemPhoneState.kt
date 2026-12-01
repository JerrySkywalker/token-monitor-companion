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
    else -> WatchStatus.READY
}

internal fun phoneStatusInterval(online: Boolean?) = if (online == true) 12_000L else 4_000L

internal class RecentPhoneContact {
    private var last: Pair<PhoneLink, Long>? = null

    fun record(link: PhoneLink, atMillis: Long) {
        last = link to atMillis
    }

    fun isRecent(link: PhoneLink, nowMillis: Long): Boolean =
        last?.let { (source, atMillis) -> source == link && nowMillis - atMillis in 0 until 10_000 } == true
}

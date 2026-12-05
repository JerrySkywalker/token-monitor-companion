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

private const val ONLINE_PHONE_CHECK_MS = 20_000L

internal fun phoneStatusInterval(online: Boolean?, retries: Int) = when {
    online == true -> ONLINE_PHONE_CHECK_MS
    retries < 4 -> 4_000L
    retries == 4 -> 8_000L
    retries == 5 -> 16_000L
    else -> 30_000L
}

internal const val MAX_PHONE_STATUS_RETRIES = 6

internal class RecentPhoneContact {
    private var last: Pair<PhoneLink, Long>? = null

    fun record(link: PhoneLink, atMillis: Long) {
        last = link to atMillis
    }

    fun isRecent(link: PhoneLink, nowMillis: Long): Boolean =
        last?.let { (source, atMillis) -> source == link && nowMillis - atMillis in 0 until ONLINE_PHONE_CHECK_MS } == true

    fun lost(link: PhoneLink) {
        if (last?.first == link) last = null
    }
}

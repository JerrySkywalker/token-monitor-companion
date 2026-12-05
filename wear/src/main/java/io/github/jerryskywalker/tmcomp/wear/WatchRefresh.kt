package io.github.jerryskywalker.tmcomp.wear

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.time.Instant
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val DIRECT_POLL_MS = 300_000L
internal const val LAN_POLL_MS = 45_000L

internal fun WatchView.hasRecentSnapshot(lan: Boolean, interval: Long, now: Instant = Instant.now()): Boolean {
    if (error != null || snapshot?.stale != false || (lan && lanOnline != true)) return false
    val timestamp = if (lan) snapshotReceivedAt else snapshot.retrievedAt
    val age = runCatching { now.toEpochMilli() - Instant.parse(timestamp).toEpochMilli() }.getOrNull()
    return age != null && age in 0 until interval
}

internal suspend fun WatchSync.pollWhileVisible(context: Context, lan: Boolean): Unit = coroutineScope {
    val networkChanges = Channel<Unit>(Channel.CONFLATED)
    launch { watchNetworkChanges(context, lan).collect { networkChanges.trySend(Unit) } }
    val interval = if (lan) LAN_POLL_MS else DIRECT_POLL_MS
    var retry = 15_000L
    var allowCached = true
    while (isActive) {
        val success = refreshAutomatic(lan, allowCached)
        val wait = if (success) interval else retry
        retry = if (success) 15_000L else (retry * 2).coerceAtMost(300_000L)
        if (withTimeoutOrNull(wait) { networkChanges.receive() } != null) retry = 15_000L
        allowCached = false
    }
}

private fun watchNetworkChanges(context: Context, lan: Boolean) = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    @Suppress("DEPRECATION")
    val initial = if (lan) manager.allNetworks.filter {
        manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } else listOfNotNull(manager.activeNetwork)
    val initialCallbacks = initial.toMutableSet()
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!initialCallbacks.remove(network)) trySend(Unit)
        }

        override fun onLost(network: Network) {
            initialCallbacks.remove(network)
            trySend(Unit)
        }
    }
    if (lan) {
        val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        manager.registerNetworkCallback(wifi, callback)
    } else {
        manager.registerDefaultNetworkCallback(callback)
    }
    awaitClose { manager.unregisterNetworkCallback(callback) }
}

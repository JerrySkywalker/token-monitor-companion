package io.github.jerryskywalker.tmcomp.wear

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import io.github.jerryskywalker.tmcomp.core.lanIpv4Addresses
import java.net.Inet4Address
import java.time.Instant
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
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
    if (lan) {
        pollLanWhileVisible(context)
        return@coroutineScope
    }
    val networkChanges = Channel<Unit>(Channel.CONFLATED)
    launch { watchNetworkChanges(context).collect { networkChanges.trySend(Unit) } }
    var retry = 15_000L
    var allowCached = true
    while (isActive) {
        val success = refreshDirectAutomatically(allowCached)
        val wait = if (success) DIRECT_POLL_MS else retry
        retry = if (success) 15_000L else (retry * 2).coerceAtMost(300_000L)
        if (withTimeoutOrNull(wait) { networkChanges.receive() } != null) retry = 15_000L
        allowCached = false
    }
}

private suspend fun WatchSync.pollLanWhileVisible(context: Context) {
    var first = true
    lanNetworkChanges(context).collectLatest { network ->
        var allowCached = first
        first = false
        if (network == null) {
            lanLinkLost()
            return@collectLatest
        }
        var failures = 0
        while (currentCoroutineContext().isActive) {
            val success = refreshLan(allowCached)
            allowCached = false
            val wait = if (success) {
                failures = 0
                LAN_POLL_MS
            } else lanRetryDelay(failures++)
            delay(wait)
        }
    }
}

private val lanRetryDelays = longArrayOf(
    1_000, 2_000, 4_000, 6_000, 8_000, 8_000, 8_000, 8_000, 8_000, 8_000, 15_000, 30_000, 60_000,
)

internal fun lanRetryDelay(failures: Int) = lanRetryDelays[failures.coerceAtMost(lanRetryDelays.lastIndex)]

private fun lanNetworkChanges(context: Context) = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val ready = linkedMapOf<Network, List<Inet4Address>>()
    fun report() {
        trySend(ready.entries.firstOrNull()?.let { it.key to it.value })
    }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            synchronized(ready) {
                val addresses = linkProperties.lanIpv4Addresses()
                if (addresses.isEmpty()) ready.remove(network) else ready[network] = addresses
                report()
            }
        }

        override fun onLost(network: Network) {
            synchronized(ready) {
                ready.remove(network)
                report()
            }
        }
    }
    synchronized(ready) {
        val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        manager.registerNetworkCallback(wifi, callback)
        @Suppress("DEPRECATION")
        for (network in manager.allNetworks) {
            if (manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) continue
            val addresses = manager.getLinkProperties(network)?.lanIpv4Addresses().orEmpty()
            if (addresses.isNotEmpty()) ready[network] = addresses
        }
        report()
    }
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.buffer(Channel.CONFLATED).distinctUntilChanged()

private fun watchNetworkChanges(context: Context) = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val initial = listOfNotNull(manager.activeNetwork)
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
    manager.registerDefaultNetworkCallback(callback)
    awaitClose { manager.unregisterNetworkCallback(callback) }
}

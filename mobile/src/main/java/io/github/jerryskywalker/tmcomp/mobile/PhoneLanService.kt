package io.github.jerryskywalker.tmcomp.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import android.os.SystemClock
import io.github.jerryskywalker.tmcomp.core.*
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.Serializable

@Serializable
internal data class LanPeer(val watchId: String, val label: String, val offer: PhoneLanOffer)

@Serializable
private data class LanPeers(val peers: List<LanPeer> = emptyList())

internal class PhoneLanPairs(private val storage: DeviceStorage) {
    fun peers(): List<LanPeer> = storage.protectedValue(KEY, LanPeers.serializer())?.peers.orEmpty()

    fun remember(watchId: String, label: String, offer: PhoneLanOffer) = synchronized(lock) {
        val peers = peers().filterNot { it.watchId == watchId }
        require(peers.size < 12 && watchId.length == 36) { "无法保存手表绑定，请检查绑定数量" }
        storage.saveProtected(KEY, LanPeers(peers + LanPeer(watchId, label.trim().take(70), offer)), LanPeers.serializer())
    }

    fun forget(id: String) = synchronized(lock) {
        val next = peers().filterNot { it.offer.peerId == id }
        storage.saveProtected(KEY, LanPeers(next), LanPeers.serializer())
    }

    private companion object {
        const val KEY = "phone_lan_peers"
        val lock = Any()
    }
}

internal class PhoneLanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val storage = DeviceStorage(this)
        val pairs = PhoneLanPairs(storage)
        if (intent?.action == STOP || pairs.peers().isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(8302, notification())
        if (job?.isActive != true) {
            val sync = PhoneSync(this)
            active.value = true
            job = scope.launch { listen(storage.installationId, pairs, sync) }
        }
        return START_STICKY
    }

    private suspend fun listen(phoneId: String, pairs: PhoneLanPairs, sync: PhoneSync) {
        var refresh: Job? = null
        var lastRequestAt: Long? = null
        wifiBindings().collectLatest { binding ->
            SyncPerf.mark("phone-lan-network")
            if (binding == null) return@collectLatest
            var retry = 1_000L
            while (currentCoroutineContext().isActive) {
                try {
                    serveOn(binding.second, phoneId, pairs) {
                        SyncPerf.mark("phone-lan-request")
                        val now = SystemClock.elapsedRealtime()
                        if (refresh?.isActive != true && lastRequestAt?.let { now - it >= 45_000 } != false) {
                            lastRequestAt = now
                            refresh = scope.launch {
                                try {
                                    sync.refreshForPhoneSharing()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    // Future LAN reads can retry while the last snapshot stays available.
                                }
                            }
                        }
                        // Leave time for transmission within the legacy client's three-second socket timeout.
                        withTimeoutOrNull(1_250L) { refresh?.join() }
                        val pending = refresh?.isActive == true
                        val state = sync.state()
                        PhoneLanData(state.snapshot?.let { snapshot ->
                            snapshot.forWatch(null, keepTrends = true, collectorOrder = sync.collectorOrder())
                                .let { if (state.usageError == null) it else it.copy(stale = true) }
                        }, refreshPending = pending)
                    }
                } catch (_: IOException) {
                    // Retry transient bind failures while the same address is still available.
                    delay(retry)
                    SyncPerf.mark("phone-lan-timer")
                    retry = (retry * 2).coerceAtMost(60_000L)
                }
            }
        }
    }

    private fun wifiBindings() = callbackFlow {
        val manager = getSystemService(ConnectivityManager::class.java)
        val addresses = linkedMapOf<Network, Inet4Address>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                val address = properties.lanIpv4Addresses().firstOrNull { it.isSiteLocalAddress }
                if (address == null) addresses.remove(network) else addresses[network] = address
                trySend(addresses.entries.firstOrNull()?.toPair())
            }

            override fun onLost(network: Network) {
                addresses.remove(network)
                trySend(addresses.entries.firstOrNull()?.toPair())
            }
        }
        manager.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback,
        )
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.conflate().distinctUntilChanged()

    private suspend fun serveOn(address: Inet4Address, phoneId: String, pairs: PhoneLanPairs,
        snapshot: suspend () -> PhoneLanData,
    ) = coroutineScope {
        ServerSocket().use { server ->
            server.reuseAddress = true
            server.bind(InetSocketAddress(address, PHONE_LAN_PORT), 4)
            SyncPerf.mark("phone-lan-bind")
            val announcement = runCatching { announcePhone(this@PhoneLanService, phoneId, server.localPort) }.getOrNull()
            val client = AtomicReference<Socket?>()
            val accepting = launch {
                try {
                    while (isActive) {
                        server.accept().use { socket ->
                            client.set(socket)
                            try {
                                ensureActive()
                                servePhoneLan(socket, { id -> pairs.peers().firstOrNull { it.offer.peerId == id }?.offer }, snapshot)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // A malformed request affects only its own TCP connection.
                            } finally {
                                client.set(null)
                            }
                        }
                    }
                } catch (failure: IOException) {
                    ensureActive()
                    throw failure
                }
            }
            try {
                accepting.join()
            } finally {
                // Close the blocking IO before waiting for the cancelled accept loop to finish.
                runCatching { server.close() }
                runCatching { client.get()?.close() }
                announcement?.close()
            }
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("watch_sync", "手表局域网同步", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, PhoneLanService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "watch_sync")
            .setContentTitle("Token Monitor 手表同步")
            .setContentText("通过 Wi‑Fi 与已配对的手表同步手机用量")
            .setSmallIcon(R.drawable.settings_watch)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止同步", stop).build())
            .build()
    }

    override fun onDestroy() {
        active.value = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val STOP = "io.github.jerryskywalker.tmcomp.STOP_PHONE_LAN"
        private val active = MutableStateFlow(false)
        val running = active.asStateFlow()
        fun start(context: Context) {
            context.startForegroundService(Intent(context, PhoneLanService::class.java))
        }
        fun stop(context: Context) {
            context.stopService(Intent(context, PhoneLanService::class.java))
        }
    }
}

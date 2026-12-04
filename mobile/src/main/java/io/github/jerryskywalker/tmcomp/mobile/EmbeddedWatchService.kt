package io.github.jerryskywalker.tmcomp.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import io.github.jerryskywalker.tmcomp.core.DeviceStorage
import io.github.jerryskywalker.tmcomp.core.toEmbeddedSnapshot
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class EmbeddedWatchPeer(val address: String, val name: String, val showDeviceNames: Boolean = false)

internal fun embeddedWatchPeer(context: Context): EmbeddedWatchPeer? {
    val prefs = DeviceStorage(context).preferences
    val address = prefs.getString("embedded_watch_address", null) ?: return null
    if (!BluetoothAdapter.checkBluetoothAddress(address)) return null
    return EmbeddedWatchPeer(address, prefs.getString("embedded_watch_name", null) ?: "StopWatch",
        prefs.getBoolean("embedded_watch_show_device_names", false))
}

internal fun saveEmbeddedWatchPeer(context: Context, peer: EmbeddedWatchPeer?) {
    DeviceStorage(context).preferences.edit()
        .putString("embedded_watch_address", peer?.address).putString("embedded_watch_name", peer?.name)
        .putBoolean("embedded_watch_show_device_names", peer?.showDeviceNames == true).apply()
}

internal fun embeddedWatchConnectAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED

internal data class EmbeddedWatchState(val running: Boolean = false, val status: String = "", val syncedAt: String? = null)

@SuppressLint("MissingPermission")
internal class EmbeddedWatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inbox = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val peer = embeddedWatchPeer(this)
        if (intent?.action == STOP || peer == null || !embeddedWatchConnectAllowed(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(8303, notification(peer.name))
        inbox.trySend(Unit)
        if (job?.isActive != true) {
            state.value = EmbeddedWatchState(true, "正在连接腕表…")
            job = scope.launch { runWatch(peer) }
        }
        return START_STICKY
    }

    private suspend fun runWatch(peer: EmbeddedWatchPeer) {
        val phone = PhoneSync(this)
        var backoff = 3_000L
        while (scope.isActive && embeddedWatchPeer(this)?.address == peer.address) {
            if (!embeddedWatchConnectAllowed(this)) {
                stopSelf()
                return
            }
            try {
                val adapter = getSystemService(BluetoothManager::class.java)?.adapter
                check(adapter?.isEnabled == true) { "请开启手机蓝牙" }
                val device = adapter.getRemoteDevice(peer.address)
                setStatus("正在连接腕表…")
                EmbeddedWatchGatt(this, device).use { watch ->
                    watch.connect { setStatus("请在系统配对提示中输入腕表显示的数字") }
                    backoff = 3_000
                    syncSnapshots(watch, phone, peer.address)
                }
            } catch (_: TimeoutCancellationException) {
                setStatus("腕表没有响应，正在重试…")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setStatus(error.message ?: "连接失败，正在重试…")
            }
            withTimeoutOrNull(backoff) { inbox.receive() }
            backoff = (backoff * 2).coerceAtMost(30_000)
        }
    }

    private suspend fun syncSnapshots(watch: EmbeddedWatchGatt, phone: PhoneSync, address: String) {
        var sent: ByteArray? = null
        var refresh: Long? = null
        var dueAt = 0L
        var sendNow = false
        while (scope.isActive) {
            val status = watch.readStatus()
            if (status.phoneSource) {
                val requested = sendNow || (refresh != null && refresh != status.refresh)
                refresh = status.refresh
                if (requested) {
                    phone.refreshForPhoneSharing()
                    dueAt = SystemClock.elapsedRealtime() + 45_000
                }
                val view = phone.state()
                val snapshot = view.snapshot
                if (snapshot != null) {
                    val peer = embeddedWatchPeer(this)?.takeIf { it.address == address } ?: return
                    val timestamp = runCatching { Instant.parse(snapshot.retrievedAt) }.getOrNull()
                    val stale = snapshot.stale || view.usageError != null ||
                        timestamp == null || timestamp.plusMillis(snapshot.freshnessMs).isBefore(Instant.now())
                    val payload = snapshot.copy(stale = stale)
                        .toEmbeddedSnapshot(peer.showDeviceNames, collectorOrder = phone.collectorOrder()).encode()
                    if (requested || sent == null || !payload.contentEquals(sent)) {
                        watch.send(payload)
                        sent = payload
                        state.value = EmbeddedWatchState(true, if (stale) "已推送缓存快照" else "腕表已确认收到快照",
                            Instant.now().toString())
                    }
                } else {
                    setStatus("腕表已连接，等待 Hub 首份数据")
                }
                if (SystemClock.elapsedRealtime() >= dueAt) {
                    dueAt = SystemClock.elapsedRealtime() + 45_000
                    phone.refreshForPhoneSharing()
                }
            } else {
                sent = null
                refresh = null
                setStatus("腕表已连接，当前使用 Wi-Fi 直连")
            }
            sendNow = withTimeoutOrNull(5_000) { inbox.receive(); true } ?: false
        }
    }

    private fun setStatus(message: String) {
        state.value = state.value.copy(running = true, status = message)
    }

    private fun notification(name: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = "embedded_watch"
        manager.createNotificationChannel(NotificationChannel(channel, "StopWatch 蓝牙同步", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 8303, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 8304, Intent(this, EmbeddedWatchService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.settings_watch)
            .setContentTitle("同步 $name")
            .setContentText("通过蓝牙同步 Token Monitor 数据")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        state.value = EmbeddedWatchState()
        super.onDestroy()
    }

    companion object {
        private const val STOP = "embedded.stop"
        private val state = MutableStateFlow(EmbeddedWatchState())
        val updates = state.asStateFlow()
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, EmbeddedWatchService::class.java))
        }
        fun stop(context: Context) {
            context.stopService(Intent(context, EmbeddedWatchService::class.java))
        }
    }
}

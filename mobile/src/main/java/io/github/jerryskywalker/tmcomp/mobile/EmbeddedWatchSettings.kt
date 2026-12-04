package io.github.jerryskywalker.tmcomp.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import io.github.jerryskywalker.tmcomp.core.EmbeddedSnapshotTransfer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun EmbeddedWatchSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by EmbeddedWatchService.updates.collectAsState()
    var peer by remember { mutableStateOf(embeddedWatchPeer(context)) }
    var nearby by remember { mutableStateOf(emptyList<EmbeddedWatchPeer>()) }
    var scanning by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var grantedAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val action = grantedAction
        grantedAction = null
        if (result.values.all { it }) action?.invoke()
        else message = "请允许蓝牙权限后重试"
    }
    fun withPermission(scan: Boolean, action: () -> Unit) {
        val wanted = when {
            Build.VERSION.SDK_INT >= 31 && scan -> listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            Build.VERSION.SDK_INT >= 31 -> listOf(Manifest.permission.BLUETOOTH_CONNECT)
            scan -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            else -> emptyList()
        }
        val missing = wanted.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) action()
        else {
            grantedAction = action
            permission.launch(missing.toTypedArray())
        }
    }
    fun startSync(target: EmbeddedWatchPeer) = withPermission(scan = false) {
        runCatching {
            saveEmbeddedWatchPeer(context, target)
            peer = target
            nearby = emptyList()
            EmbeddedWatchService.start(context)
            message = ""
        }.onFailure { message = "无法启动蓝牙同步" }
    }
    fun scan() = withPermission(scan = true) {
        scanning = true
        nearby = emptyList()
        message = ""
        scope.launch {
            try {
                withTimeoutOrNull(8_000) {
                    scanEmbeddedWatches(context).collect { found ->
                        if (nearby.none { it.address == found.address }) nearby = nearby + found
                    }
                }
                if (nearby.isEmpty()) message = "未找到腕表，请确认腕表的配对页面仍然打开"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message = error.message ?: "蓝牙搜索失败"
            } finally {
                scanning = false
            }
        }
    }

    Text("在腕表的「看板设置 → 数据来源」选择「手机蓝牙」，再点「配对手机」。这里选中腕表后，按系统提示输入腕表上的数字。")
    SettingsGroup {
        val target = peer
        if (target == null) {
            SettingRow(if (scanning) "正在搜索…" else "搜索附近的 StopWatch", enabled = !scanning, onClick = ::scan)
            nearby.forEach { found ->
                SettingsDivider()
                SettingRow(found.name, found.address, enabled = !scanning, onClick = { startSync(found) })
            }
        } else {
            SettingRow(target.name, state.status.ifBlank { "蓝牙同步已停止" }, value = state.syncedAt?.let(::syncTime))
            SettingsDivider()
            SettingRow("显示设备名称", "将 Hub 的设备显示名称发送给这块已配对的腕表",
                value = if (target.showDeviceNames) "开启" else "关闭", onClick = {
                    val updated = target.copy(showDeviceNames = !target.showDeviceNames)
                    saveEmbeddedWatchPeer(context, updated)
                    peer = updated
                    if (state.running) EmbeddedWatchService.start(context)
                })
            SettingsDivider()
            SettingRow(if (state.running) "立即同步" else "启动同步", onClick = { startSync(target) })
            if (state.running) {
                SettingsDivider()
                SettingRow("停止同步", onClick = { EmbeddedWatchService.stop(context) })
            }
            SettingsDivider()
            SettingRow("移除此腕表", "可在系统蓝牙设置和腕表上解除配对", onClick = {
                EmbeddedWatchService.stop(context)
                saveEmbeddedWatchPeer(context, null)
                peer = null
                message = ""
            })
        }
    }
    if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
}

private fun syncTime(instant: String): String? = runCatching {
    DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.parse(instant))
}.getOrNull()

@SuppressLint("MissingPermission")
private fun scanEmbeddedWatches(context: Context) = callbackFlow {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    check(adapter?.isEnabled == true) { "请开启手机蓝牙" }
    val scanner = checkNotNull(adapter.bluetoothLeScanner) { "手机蓝牙搜索不可用" }
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val address = result.device.address
            trySend(EmbeddedWatchPeer(address, result.scanRecord?.deviceName ?: "StopWatch ${address.takeLast(5)}"))
        }
        override fun onScanFailed(errorCode: Int) {
            close(IllegalStateException("蓝牙搜索失败（$errorCode）"))
        }
    }
    val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(EmbeddedSnapshotTransfer.SERVICE)).build()
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
    scanner.startScan(listOf(filter), settings, callback)
    awaitClose { runCatching { scanner.stopScan(callback) } }
}

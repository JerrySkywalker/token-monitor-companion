package io.github.jerryskywalker.tmcomp.mobile

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import io.github.jerryskywalker.tmcomp.core.EmbeddedSnapshotTransfer
import java.io.Closeable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** One connection and one outstanding ATT operation. Disposing it invalidates all queued callbacks. */
@SuppressLint("MissingPermission")
internal class EmbeddedWatchGatt(private val context: Context, private val device: BluetoothDevice) : Closeable {
    private enum class Op { CONNECT, DISCONNECT, DISCOVER, MTU, READ, WRITE }
    private data class Event(val op: Op, val status: Int, val mtu: Int = 23, val bytes: ByteArray? = null)

    private val events = Channel<Event>(16)
    private var gatt: BluetoothGatt? = null
    private lateinit var input: BluetoothGattCharacteristic
    private lateinit var status: BluetoothGattCharacteristic
    private var mtu = 23
    private var sequence = 0

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED)
                events.trySend(Event(Op.DISCONNECT, status))
            else if (newState == BluetoothProfile.STATE_CONNECTED) events.trySend(Event(Op.CONNECT, status))
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            events.trySend(Event(Op.DISCOVER, status))
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            events.trySend(Event(Op.MTU, status, mtu))
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (characteristic.uuid == EmbeddedSnapshotTransfer.DATA_WRITE) events.trySend(Event(Op.WRITE, status))
        }

        @Deprecated("Android 12 and earlier callback")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            onCharacteristicRead(gatt, characteristic, characteristic.value ?: byteArrayOf(), status)
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                                          value: ByteArray, status: Int) {
            if (characteristic.uuid == EmbeddedSnapshotTransfer.STATUS_READ)
                events.trySend(Event(Op.READ, status, bytes = value.copyOf()))
        }
    }

    suspend fun connect(onPairing: () -> Unit) {
        val connection = requireNotNull(device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE))
        gatt = connection
        expect(Op.CONNECT, "连接腕表", 15_000)
        check(connection.discoverServices()) { "无法查找腕表服务" }
        expect(Op.DISCOVER, "查找腕表服务")
        val service = checkNotNull(connection.getService(EmbeddedSnapshotTransfer.SERVICE)) { "腕表固件没有快照服务" }
        input = checkNotNull(service.getCharacteristic(EmbeddedSnapshotTransfer.DATA_WRITE)) { "腕表快照版本不兼容" }
        status = checkNotNull(service.getCharacteristic(EmbeddedSnapshotTransfer.STATUS_READ)) { "腕表快照版本不兼容" }

        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            onPairing()
            check(device.bondState == BluetoothDevice.BOND_BONDING || device.createBond()) { "无法开始蓝牙配对" }
            withTimeout(60_000) {
                var bonding = false
                while (device.bondState != BluetoothDevice.BOND_BONDED) {
                    val state = device.bondState
                    check(!bonding || state != BluetoothDevice.BOND_NONE) { "蓝牙配对已取消" }
                    bonding = bonding || state == BluetoothDevice.BOND_BONDING
                    delay(200)
                }
            }
        }
        if (connection.requestMtu(247)) {
            // Some Android Bluetooth stacks accept the request without delivering an MTU callback.
            val response = withTimeoutOrNull(5_000) { nextEvent(Op.MTU) }
            if (response?.status == BluetoothGatt.GATT_SUCCESS) mtu = response.mtu.coerceIn(23, 517)
        }
    }

    suspend fun readStatus(): EmbeddedSnapshotTransfer.Status {
        check(checkNotNull(gatt).readCharacteristic(status)) { "无法读取腕表状态" }
        return EmbeddedSnapshotTransfer.status(checkNotNull(expect(Op.READ, "读取腕表状态").bytes))
    }

    suspend fun send(snapshot: ByteArray) {
        val connection = checkNotNull(gatt)
        sequence = (sequence + 1) and 0xffff
        for (frame in EmbeddedSnapshotTransfer.frames(snapshot, sequence, mtu)) {
            val queued = if (Build.VERSION.SDK_INT >= 33) {
                connection.writeCharacteristic(input, frame, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                connection.writeLegacy(frame)
            }
            check(queued) { "腕表连接正忙" }
            expect(Op.WRITE, "推送腕表快照")
        }
        repeat(16) {
            val result = readStatus()
            check(result.phoneSource) { "腕表已切换到 Wi-Fi 直连" }
            if (result.sequence == sequence) {
                when (result.receipt) {
                    EmbeddedSnapshotTransfer.Receipt.APPLIED -> return
                    EmbeddedSnapshotTransfer.Receipt.REJECTED -> error("腕表拒绝了快照")
                    else -> Unit
                }
            }
            delay(150)
        }
        error("腕表未确认收到快照")
    }

    @Suppress("DEPRECATION")
    private fun BluetoothGatt.writeLegacy(frame: ByteArray): Boolean {
        input.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        input.value = frame
        return writeCharacteristic(input)
    }

    private suspend fun expect(op: Op, label: String, timeout: Long = 5_000): Event =
        receive(op, timeout).also { check(it.status == BluetoothGatt.GATT_SUCCESS) { "$label 失败（GATT ${it.status}）" } }

    private suspend fun receive(op: Op, timeout: Long): Event = withTimeout(timeout) { nextEvent(op) }

    private suspend fun nextEvent(op: Op): Event {
        var event = events.receive()
        while (event.op != op && event.op != Op.DISCONNECT) event = events.receive()
        check(event.op != Op.DISCONNECT) { "腕表蓝牙已断开（GATT ${event.status}）" }
        return event
    }

    override fun close() {
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
        events.close()
    }
}

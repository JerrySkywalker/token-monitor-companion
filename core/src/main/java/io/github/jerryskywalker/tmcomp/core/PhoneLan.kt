package io.github.jerryskywalker.tmcomp.core

import android.content.Context
import android.net.LinkProperties
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

const val PHONE_LAN_PORT = 38149
private const val SERVICE_TYPE = "_tmcomp._tcp."
private const val MAX_SNAPSHOT = 512 * 1024
private const val REQUEST = "read"
private val random = SecureRandom()

@Serializable
class PhoneLanOffer(val phoneId: String, val peerId: String, val address: String, val secret: String) {
    internal fun key(): ByteArray {
        require(validId(phoneId) && validId(peerId))
        val bytes = Base64.getUrlDecoder().decode(secret)
        require(bytes.size == 32)
        return bytes
    }

    fun validate(): PhoneLanOffer {
        key()
        require(privateIpv4(address) != null) { "手机配对地址无效" }
        return this
    }

    companion object {
        fun create(context: Context, phoneId: String) = PhoneLanOffer(
            phoneId, UUID.randomUUID().toString(), phoneWifiAddress(context).hostAddress!!,
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes)),
        ).validate()
    }
}

@Serializable
data class PhoneLanData(val snapshot: Snapshot? = null, val refreshPending: Boolean = false)

private fun validId(value: String) = value.length == 36 &&
    runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

private fun privateIpv4(host: String): Inet4Address? {
    val bytes = host.split('.').map { it.toIntOrNull()?.takeIf { item -> item in 0..255 }?.toByte() }
    if (bytes.size != 4 || bytes.any { it == null }) return null
    return (InetAddress.getByAddress(bytes.filterNotNull().toByteArray()) as? Inet4Address)
        ?.takeIf { it.isSiteLocalAddress }
}

fun phoneWifiAddress(context: Context): Inet4Address {
    val (network, manager) = wifiNetwork(context, requireIpv4 = true)
    return manager.getLinkProperties(network)?.lanIpv4Addresses()?.firstOrNull { it.isSiteLocalAddress }
        ?: throw IOException("请连接可用的 IPv4 Wi‑Fi")
}

fun LinkProperties.lanIpv4Addresses(): List<Inet4Address> = linkAddresses.map { it.address }
    .filterIsInstance<Inet4Address>().filterNot { it.isLinkLocalAddress || it.isLoopbackAddress }

suspend fun servePhoneLan(socket: Socket, peer: (String) -> PhoneLanOffer?, data: suspend () -> PhoneLanData) {
    socket.soTimeout = 2_000
    val input = DataInputStream(socket.getInputStream())
    val output = DataOutputStream(socket.getOutputStream())
    val id = ByteArray(36).also(input::readFully).decodeToString()
    val offer = peer(id)?.takeIf { it.peerId == id } ?: throw IOException("手表未配对")
    val challenge = ByteArray(16).also(random::nextBytes)
    output.write(challenge)
    output.flush()
    val cipher = PairingCipher(offer.key(), challenge, "tmcomp/phone-sync/v1", MAX_SNAPSHOT)
    require(cipher.decrypt(input.frame(128), response = false).decodeToString() == REQUEST)
    output.frame(cipher.encrypt(wireJson.encodeToString(PhoneLanData.serializer(), data()).encodeToByteArray(), response = true))
}

internal fun requestPhoneLan(socket: Socket, offer: PhoneLanOffer): PhoneLanData {
    socket.soTimeout = 3_000
    val input = DataInputStream(socket.getInputStream())
    val output = DataOutputStream(socket.getOutputStream())
    output.write(offer.peerId.encodeToByteArray())
    output.flush()
    val challenge = ByteArray(16).also(input::readFully)
    val cipher = PairingCipher(offer.key(), challenge, "tmcomp/phone-sync/v1", MAX_SNAPSHOT)
    output.frame(cipher.encrypt(REQUEST.encodeToByteArray(), response = false))
    return wireJson.decodeFromString(PhoneLanData.serializer(),
        cipher.decrypt(input.frame(MAX_SNAPSHOT), response = true).decodeToString())
}

suspend fun readPhoneLan(context: Context, offer: PhoneLanOffer): PhoneLanData = withContext(Dispatchers.IO) {
    offer.validate()
    val (network) = wifiNetwork(context, requireIpv4 = true)
    fun read(address: InetSocketAddress): PhoneLanData = network.socketFactory.createSocket().use {
        it.connect(address, 1_500)
        requestPhoneLan(it, offer)
    }
    val initial = InetSocketAddress(privateIpv4(offer.address)!!, PHONE_LAN_PORT)
    try {
        read(initial)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        val address = discoverPhone(context, offer.phoneId) ?: throw IOException("手机同步暂不可用")
        if (address == initial) throw IOException("手机同步暂不可用")
        read(address)
    }
}

fun announcePhone(context: Context, phoneId: String, port: Int): AutoCloseable {
    val manager = context.getSystemService(NsdManager::class.java)
    val listener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) = Unit
        override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
    }
    val info = NsdServiceInfo().apply {
        serviceName = "tmc-$phoneId"
        serviceType = SERVICE_TYPE
        setPort(port)
    }
    manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    return AutoCloseable { runCatching { manager.unregisterService(listener) } }
}

@Suppress("DEPRECATION") // resolveService also supports Wear OS releases below API 34.
private suspend fun discoverPhone(context: Context, phoneId: String) = withTimeoutOrNull(2_500) {
    suspendCancellableCoroutine<InetSocketAddress?> { result ->
        val manager = context.getSystemService(NsdManager::class.java)
        var resolving = false
        lateinit var listener: NsdManager.DiscoveryListener
        fun complete(address: InetSocketAddress?) {
            runCatching { manager.stopServiceDiscovery(listener) }
            if (result.isActive) result.resume(address)
        }
        listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) = complete(null)
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceName != "tmc-$phoneId" || !result.isActive || resolving) return
                resolving = true
                manager.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, error: Int) = complete(null)
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host as? Inet4Address
                        complete(host?.takeIf { it.isSiteLocalAddress && info.port == PHONE_LAN_PORT }
                            ?.let { InetSocketAddress(it, info.port) })
                    }
                })
            }
        }
        result.invokeOnCancellation { runCatching { manager.stopServiceDiscovery(listener) } }
        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            complete(null)
        }
    }
}

private fun DataInputStream.frame(max: Int): ByteArray {
    val length = readInt()
    if (length !in 28..max) throw IOException("手机同步数据大小无效")
    return ByteArray(length).also(::readFully)
}

private fun DataOutputStream.frame(bytes: ByteArray) {
    if (bytes.size > MAX_SNAPSHOT) throw IOException("手机同步数据过大")
    writeInt(bytes.size)
    write(bytes)
    flush()
}

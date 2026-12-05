package io.github.jerryskywalker.tmcomp.core

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.retryWhen
import kotlinx.serialization.Serializable

const val FROM_PHONE = "/tmcomp/v2/phone/"
const val PHONE_TRENDS = FROM_PHONE + "trend/"
const val FROM_WATCH = "/tmcomp/v2/watch/"
const val SET_WATCH_HUB = "/tmcomp/v2/watch-hub"
const val REFRESH_PHONE = "/tmcomp/v2/refresh-phone"
const val PHONE_LINK_PROBE = "/tmcomp/v2/phone-link"
const val PHONE_SYNC_CAPABILITY = "tmcomp_phone_sync"
const val WATCH_SYNC_CAPABILITY = "tmcomp_watch_sync"
private const val PAYLOAD = "body"

@Serializable
enum class WearIssue(val label: String) {
    UNAVAILABLE("Wear OS 系统同步不可用"),
    TIMEOUT("系统连接检测超时"),
    FAILED("系统连接暂不可用"),
}

class WearTimeout : IOException(WearIssue.TIMEOUT.label)

fun wearIssue(error: Throwable): WearIssue = when {
    error is WearTimeout -> WearIssue.TIMEOUT
    error is ApiException && (error.statusCode == CommonStatusCodes.SERVICE_VERSION_UPDATE_REQUIRED ||
        error.statusCode == CommonStatusCodes.SERVICE_DISABLED ||
        error.statusMessage.orEmpty().contains("API_UNAVAILABLE") ||
        error.statusMessage.orEmpty().contains("Wearable.API is not available")) -> WearIssue.UNAVAILABLE
    error is ApiException && error.statusCode == CommonStatusCodes.TIMEOUT -> WearIssue.TIMEOUT
    else -> WearIssue.FAILED
}

data class Incoming(val node: String, val path: String, val body: String)

fun DataItem.incoming(): Incoming? = runCatching {
    Incoming(requireNotNull(uri.host), requireNotNull(uri.path), requireNotNull(DataMapItem.fromDataItem(this).dataMap.getString(PAYLOAD)))
}.getOrNull()

class Transport(context: Context) {
    private val context = context.applicationContext
    private val data = Wearable.getDataClient(this.context)

    suspend fun send(path: String, payload: String) {
        val bytes = payload.encodeToByteArray().size
        require(bytes < 90_000) { "手表快照过大" }
        val request = PutDataMapRequest.create(path)
        request.dataMap.putString(PAYLOAD, payload)
        withTimeoutOrNull(4_000) { data.putDataItem(request.asPutDataRequest().setUrgent()).await() }
            ?: throw IOException("手表连接暂不可用")
        if (Log.isLoggable("TmCompSyncPerf", Log.DEBUG)) {
            val kind = when {
                path.startsWith(PHONE_TRENDS) -> "trend"
                path.startsWith(FROM_PHONE) -> "snapshot"
                else -> "report"
            }
            Log.d("TmCompSyncPerf", "data-item $kind bytes=$bytes")
        }
    }

    suspend fun items(prefix: String): List<Incoming> = withTimeoutOrNull(4_000) {
        val buffer = data.dataItems.await()
        try {
            buffer.filter { it.uri.path?.startsWith(prefix) == true }.mapNotNull { it.incoming() }
        } finally {
            buffer.release()
        }
    } ?: throw WearTimeout()

    suspend fun removeOwned(path: String) {
        withTimeoutOrNull(4_000) {
            val node = Wearable.getNodeClient(context).localNode.await()
            val uri = Uri.Builder().scheme("wear").authority(node.id).path(path).build()
            data.deleteDataItems(uri).await()
        }
    }

    suspend fun configureHub(node: String, setup: WatchHubSetup): WatchHubResult {
        val reply = withTimeoutOrNull(40_000) {
            Wearable.getMessageClient(context).sendRequest(
                node, SET_WATCH_HUB, wireJson.encodeToString(WatchHubSetup.serializer(), setup).encodeToByteArray(),
            ).await()
        } ?: throw IOException("手表确认超时，请保持两端连接后重试")
        return wireJson.decodeFromString<WatchHubResult>(reply.decodeToString())
    }

    suspend fun refreshPhone(node: String, request: PhoneRefreshRequest): PhoneRefreshReply =
        callPhone(node, REFRESH_PHONE, request, 30_000)

    suspend fun probePhone(node: String, request: PhoneRefreshRequest): Boolean {
        SyncPerf.mark("watch-link-probe")
        val reachable = callPhone(node, PHONE_LINK_PROBE, request, 3_000).error == null
        if (reachable) SyncPerf.mark("watch-recovery-probe-ok")
        return reachable
    }

    private suspend fun callPhone(node: String, path: String, request: PhoneRefreshRequest, timeout: Long): PhoneRefreshReply {
        val reply = withTimeoutOrNull(timeout) {
            Wearable.getMessageClient(context).sendRequest(
                node, path, wireJson.encodeToString(PhoneRefreshRequest.serializer(), request).encodeToByteArray(),
            ).await()
        } ?: throw WearTimeout()
        return wireJson.decodeFromString<PhoneRefreshReply>(reply.decodeToString())
    }

    suspend fun connectedNodes(): Set<String> = withTimeoutOrNull(4_000) {
        Wearable.getNodeClient(context).connectedNodes.await().map { it.id }.toSet()
    } ?: throw WearTimeout()

    fun capabilityUpdates(name: String) = callbackFlow {
        val client = Wearable.getCapabilityClient(context)
        val listener = com.google.android.gms.wearable.CapabilityClient.OnCapabilityChangedListener { trySend(Unit) }
        val registration = client.addListener(listener, name)
        try {
            if (withTimeoutOrNull(4_000) { registration.await(); true } == null) throw WearTimeout()
            awaitClose { }
        } finally {
            registration.addOnSuccessListener { client.removeListener(listener, name) }
        }
    }.conflate()

    fun updates(prefix: String) = callbackFlow {
        val listener = DataClient.OnDataChangedListener { events ->
            if (events.any { it.dataItem.uri.path?.startsWith(prefix) == true }) {
                if (prefix == FROM_PHONE) SyncPerf.mark("watch-item-received")
                trySend(Unit)
            }
        }
        val uri = Uri.parse("wear://*$prefix")
        val registration = data.addListener(listener, uri, DataClient.FILTER_PREFIX)
        try {
            val registered = withTimeoutOrNull(4_000) {
                registration.await()
                true
            }
            if (registered == true) {
                trySend(Unit)
                awaitClose { }
            } else throw WearTimeout()
        } finally {
            registration.addOnSuccessListener { data.removeListener(listener) }
        }
    }.conflate().retryWhen { _, _ ->
        delay(4_000)
        true
    }
}

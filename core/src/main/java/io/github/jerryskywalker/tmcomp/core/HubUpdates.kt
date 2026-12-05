package io.github.jerryskywalker.tmcomp.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

internal suspend fun HubConnection.refreshWhileVisible(
    fallbackMillis: Long, onStats: suspend (String) -> Boolean, refresh: suspend () -> Unit,
): Unit = coroutineScope {
    if (publicStats) {
        while (isActive) {
            refresh()
            delay(fallbackMillis)
        }
        return@coroutineScope
    }

    val requests = Channel<String>(Channel.CONFLATED)
    val streamHealthy = MutableStateFlow(false)
    launch { updates(streamHealthy).collect { requests.trySend(it) } }
    var wait = 2_000L
    var applied = false
    while (isActive) {
        val stats = withTimeoutOrNull(wait) { requests.receive() }
        if (stats != null) {
            applied = onStats(stats)
            delay(400)
        } else if (!streamHealthy.value || !applied) {
            refresh()
        }
        wait = fallbackMillis
    }
}

private fun HubConnection.updates(healthy: MutableStateFlow<Boolean>) = channelFlow {
    var retry = 1_000L
    while (isActive) {
        try {
            readUpdates {
                healthy.value = true
                retry = 1_000L
                trySend(it)
            }
        } catch (http: HubException) {
            // Older Hubs or proxies may serve REST without an event stream.
            if (http.status in setOf(401, 403, 404, 405, 415, 501)) break
        } catch (_: IOException) {
            // The periodic REST fetch continues while the stream reconnects.
        } finally {
            healthy.value = false
        }
        delay(retry)
        retry = (retry * 2).coerceAtMost(60_000L)
    }
}.buffer(Channel.CONFLATED)

private suspend fun HubConnection.readUpdates(signal: (String) -> Unit) = withContext(Dispatchers.IO) {
    val http = URI("$origin/api/stats/stream").toURL().openConnection() as HttpURLConnection
    http.instanceFollowRedirects = false
    http.connectTimeout = 10_000
    http.readTimeout = 45_000
    http.setRequestProperty("Accept", "text/event-stream")
    http.setRequestProperty("x-token-monitor-stream", "4")
    http.setRequestProperty("Authorization", "Bearer $secret")
    suspendCancellableCoroutine<Unit> { stream ->
        stream.invokeOnCancellation {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { http.disconnect() }
        }
        try {
            val status = http.responseCode
            if (status !in 200..299) throw HubException(status)
            if (!http.contentType.orEmpty().substringBefore(';').trim().equals("text/event-stream", ignoreCase = true)) {
                throw HubException(415)
            }
            http.inputStream.use { input ->
                val baseline = RelayStream()
                readRelayFrames(input, { stream.isActive }) { kind, frame ->
                    baseline.event(kind, frame)?.let(signal)
                }
            }
            stream.resumeWith(Result.success(Unit))
        } catch (failure: Exception) {
            stream.resumeWith(Result.failure(failure))
        } finally {
            http.disconnect()
        }
    }
}

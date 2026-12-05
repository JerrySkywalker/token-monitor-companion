package io.github.jerryskywalker.tmcomp.mobile

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import io.github.jerryskywalker.tmcomp.core.*
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

internal const val PHONE_VIEW_KEY = "hub_phone_view"
private const val LINK_PREFIX = "hub_link_"
private const val DELIVERY_PREFIX = "hub_watch_delivery_"

@Serializable
data class HubProfile(val id: String, val connection: HubConnection)

@Serializable
private data class HubProfiles(val values: List<HubProfile>)

@Serializable
data class WatchLink(val binding: String, val node: String)

@Serializable
data class PhoneState(
    val snapshot: Snapshot? = null,
    val watches: List<WatchConfig> = emptyList(),
    val available: List<DiscoveredWatch> = emptyList(),
    val connected: List<String> = emptyList(),
    val usageError: String? = null,
    val wearIssue: WearIssue? = null,
    val systemPeerCount: Int? = null,
    val quotaScope: String? = null,
    val subscriptions: SubscriptionState? = null,
)

internal fun PhoneState.forConnection(connection: HubConnection?): PhoneState {
    val id = connection?.profileId
    return if (connection == null || (id != null && quotaScope != id)) copy(
        snapshot = null, quotaScope = id, subscriptions = null, usageError = null,
    ) else this
}

@Serializable
data class SubscriptionState(
    val data: HubSubscriptions? = null,
    val checkedAt: Long = 0,
    val revision: String? = null,
    val unavailable: Boolean = false,
    val stale: Boolean = false,
)

@Serializable
data class DiscoveredWatch(val id: String, val label: String, val node: String, val initial: WatchConfig? = null)

class PhoneSync(context: Context) {
    private val context = context.applicationContext
    val storage = DeviceStorage(context)
    private val transport = Transport(context)
    @Volatile private var lastView: Pair<String?, PhoneState>? = null

    fun state(): PhoneState {
        val encoded = storage.preferences.getString(PHONE_VIEW_KEY, null)
        val cached = lastView?.takeIf { it.first === encoded }?.second
        val state = cached ?: encoded?.let { runCatching { wireJson.decodeFromString<PhoneState>(it) }.getOrNull() } ?: PhoneState()
        lastView = encoded to state
        return state.forConnection(storage.credentials())
    }
    fun changes() = storage.changes(PHONE_VIEW_KEY).map { state() }
    internal fun collectorOrder() = storage.read<CollectorDisplay>(COLLECTOR_DISPLAY)?.order.orEmpty()
    val sessionTitles get() = titles.asStateFlow()

    private fun rememberSessionTitles(scope: String, snapshot: Snapshot) {
        val entries = snapshot.analytics?.sessions.orEmpty().values.flatMap { it.rows } +
            snapshot.analytics?.deviceSessions.orEmpty().values.flatMap { windows -> windows.values.flatMap { it.rows } }
        titles.value = scope to entries.mapNotNull { row -> row.title?.let { row.key to it } }.toMap()
    }
    fun watchUpdates() = transport.updates(FROM_WATCH).catch { }
    private fun link(id: String) = storage.read<WatchLink>(LINK_PREFIX + id)
    internal fun watchRevision(id: String) = storage.changes(DELIVERY_PREFIX + id).map {
        storage.read<WatchDelivery>(DELIVERY_PREFIX + id)?.snapshotRevision
    }

    private suspend fun save(value: PhoneState) {
        val scoped = state()
        val previous = lastView?.second ?: scoped
        if (previous == value) return
        storage.write(PHONE_VIEW_KEY, value)
        if (previous.snapshot != value.snapshot || previous.usageError != value.usageError) {
            attempt { DashboardWidget().updateChanged(context, previous, value) }
        }
    }

    fun profiles(): List<HubProfile> = storage.protectedValue("hub_profiles", HubProfiles.serializer())?.values.orEmpty()

    suspend fun removeProfile(id: String) = mutex.withLock {
        require(state().quotaScope != id) { "请先切换到另一个 Hub" }
        storage.saveProtected("hub_profiles", HubProfiles(profiles().filter { it.id != id }), HubProfiles.serializer())
        attempt { QuotaHistory(context).use { it.clear(id) } }
    }

    suspend fun connect(credentials: HubConnection) = mutex.withLock {
        val previous = state()
        val old = storage.credentials()
        val sameHub = old?.origin == credentials.origin && old.secret == credentials.secret &&
            old.publicStats == credentials.publicStats
        val saved = profiles()
        val profile = saved.firstOrNull {
            it.connection.origin == credentials.origin && it.connection.secret == credentials.secret &&
                it.connection.publicStats == credentials.publicStats
        }
        val prior = old?.takeIf { !sameHub && previous.quotaScope != null &&
            saved.none { profile -> profile.id == previous.quotaScope } }
            ?.let { HubProfile(requireNotNull(previous.quotaScope), it) }
        val hub = Hub(credentials)
        val snapshot = hub.snapshot(previous.snapshot.takeIf { sameHub }, extendedTrends = true, includeAnalytics = true)
        val quotaScope = previous.quotaScope.takeIf { sameHub } ?: profile?.id ?: UUID.randomUUID().toString()
        val subscriptions = if (credentials.publicStats) null
            else fetchSubscriptions(hub, snapshot, previous.subscriptions.takeIf { sameHub })
        recordQuotas(quotaScope, snapshot)
        val entries = listOf(HubProfile(quotaScope, credentials)) + listOfNotNull(prior) + saved.filterNot {
            it.id == quotaScope || (it.connection.origin == credentials.origin && it.connection.publicStats == credentials.publicStats)
        }
        storage.saveProtected("hub_profiles", HubProfiles(entries), HubProfiles.serializer())
        storage.saveCredentials(HubConnection(credentials.origin, credentials.secret, credentials.publicStats, quotaScope))
        rememberSessionTitles(quotaScope, snapshot)
        save(previous.copy(snapshot = snapshot, usageError = null, quotaScope = quotaScope, subscriptions = subscriptions))
        reconcileBackground()
        syncWatches()
    }

    suspend fun refresh(force: Boolean = true) {
        val requestedAt = SystemClock.elapsedRealtimeNanos()
        mutex.withLock {
            if (!force && storage.credentials() == null) return@withLock
            if (!canReuseRefresh(state(), requestedAt, force)) refreshLocked()
        }
    }

    private fun canReuseRefresh(state: PhoneState, requestedAt: Long, force: Boolean): Boolean {
        if (state.usageError != null || state.snapshot == null) return false
        val completed = lastCompletedRefresh
        if (completed != null && completed.first == state.quotaScope && completed.second >= requestedAt) return true
        if (force) return false
        val retrieved = runCatching { Instant.parse(state.snapshot.retrievedAt) }.getOrNull() ?: return false
        val age = Instant.now().toEpochMilli() - retrieved.toEpochMilli()
        return age in 0 until 45_000
    }

    suspend fun refreshStream(connection: HubConnection, stats: String) = mutex.withLock {
        val current = storage.credentials()
        if (current?.origin == connection.origin && current.secret == connection.secret &&
            current.publicStats == connection.publicStats) refreshLocked(stats)
    }

    suspend fun refreshForPhoneSharing() = refresh(force = false)

    private fun needsBackground() = storage.credentials() != null &&
        (hasDashboardWidgets(context) || state().watches.any { it.mode == Mode.PHONE && !it.paused })

    internal fun reconcileBackground() {
        val manager = WorkManager.getInstance(context)
        if (!needsBackground()) {
            manager.cancelUniqueWork(PERIODIC_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<PhoneWorker>(30, TimeUnit.MINUTES)
            .setInitialDelay(30, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true).build())
            .build()
        manager.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    internal suspend fun refreshInBackground() = mutex.withLock {
        if (!needsBackground()) {
            reconcileBackground()
            return@withLock
        }
        val current = state()
        if (current.usageError == null && current.snapshot.recentForBackground(15 * 60_000L)) return@withLock
        refreshLocked()
    }

    private suspend fun refreshLocked(stats: String? = null, skipWatchDelivery: String? = null) {
        val credentials = storage.credentials()
        val previous = state()
        val hub = credentials?.let(::Hub)
        val usage = hub?.let { attempt { it.snapshotFrom(stats, previous.snapshot, extendedTrends = true, includeAnalytics = true) } }
        if (usage != null) {
            val snapshot = usage.getOrNull()
            if (snapshot != null) {
                val quotaScope = previous.quotaScope ?: UUID.randomUUID().toString()
                recordQuotas(quotaScope, snapshot)
                val subscriptions = if (credentials.publicStats) null else fetchSubscriptions(hub, snapshot, previous.subscriptions)
                rememberSessionTitles(quotaScope, snapshot)
                save(previous.copy(snapshot = snapshot, usageError = null, quotaScope = quotaScope, subscriptions = subscriptions))
                lastCompletedRefresh = quotaScope to SystemClock.elapsedRealtimeNanos()
            } else {
                titles.value = null
                save(previous.copy(usageError = usage.exceptionOrNull()?.message ?: "Hub 连接暂不可用",
                    subscriptions = previous.subscriptions?.copy(stale = true)))
            }
        }
        syncWatches(skipWatchDelivery = skipWatchDelivery)
        usage?.getOrThrow()
    }

    suspend fun editSubscription(id: String?, fields: kotlinx.serialization.json.JsonObject?, base: String) = mutex.withLock {
        val configured = requireNotNull(storage.credentials()) { "请先配置 Hub" }
        val hub = Hub(configured)
        val previous = state()
        val updated = try {
            hub.editSubscription(id, fields, base)
        } catch (failure: HubException) {
            if (failure.status == 409) {
                val latest = attempt { hub.subscriptions() }.getOrNull()
                if (latest != null) save(previous.copy(subscriptions =
                    SubscriptionState(latest, Instant.now().epochSecond, latest.updatedAt)))
            }
            throw failure
        }
        save(previous.copy(subscriptions = SubscriptionState(updated, Instant.now().epochSecond, updated.updatedAt)))
    }

    private suspend fun recordQuotas(scope: String, snapshot: Snapshot) {
        attempt { QuotaHistory(context).use { it.record(scope, snapshot) } }
    }

    private suspend fun fetchSubscriptions(hub: Hub, snapshot: Snapshot, previous: SubscriptionState?): SubscriptionState {
        val now = Instant.now().epochSecond
        val revision = snapshot.subscriptionsUpdatedAt
        if (previous != null && previous.revision == revision && now - previous.checkedAt in 0 until 900 &&
            (!previous.stale || now - previous.checkedAt < 60)) return previous
        val result = attempt { hub.subscriptions() }
        val data = result.getOrNull()
        return if (data != null) SubscriptionState(data, now, revision)
        else if ((result.exceptionOrNull() as? HubException)?.status == 404) {
            SubscriptionState(checkedAt = now, revision = revision, unavailable = true)
        } else SubscriptionState(previous?.data, now, revision, stale = true)
    }

    suspend fun discover() = mutex.withLock { syncWatches() }

    suspend fun observeWatches() = mutex.withLock { syncWatches(deliver = false) }

    internal suspend fun publishCollectorOrder() = mutex.withLock {
        val current = state()
        val snapshot = current.snapshot ?: return@withLock
        val delivered = if (current.usageError == null) snapshot else snapshot.copy(stale = true)
        for (watch in current.watches.filter { it.mode == Mode.PHONE && !it.paused }) {
            val connection = link(watch.id) ?: continue
            attempt { send(watch, connection, delivered) }
        }
    }

    private suspend fun syncWatches(deliver: Boolean = true, skipWatchDelivery: String? = null) {
        val previous = state()
        val peers = attempt { transport.connectedNodes() }
        val inbox = attempt { transport.items(FROM_WATCH) }
        val nodes = peers.getOrDefault(emptySet())
        val packets = inbox.getOrDefault(emptyList()).mapNotNull { item ->
            val message = runCatching { wireJson.decodeFromString<WatchPacket>(item.body) }.getOrNull() ?: return@mapNotNull null
            if (item.path != FROM_WATCH + message.id || !idPattern.matches(message.id)) return@mapNotNull null
            item.node to message
        }
        if (BuildConfig.DEBUG && deliver) Log.d("TmCompDataLayer",
            "Connected nodes=${nodes.size}, watch items=${packets.size}, " +
                "node error=${peers.exceptionOrNull()?.let(::wearIssue)}, inbox error=${inbox.exceptionOrNull()?.let(::wearIssue)}")
        var receivedSnapshotAck = false
        val watches = previous.watches.map { watch ->
            val link = link(watch.id) ?: return@map watch
            val latest = packets.asSequence().filter { (node, packet) ->
                node == link.node && packet.id == watch.id && link.binding == packet.binding
            }.mapNotNull { it.second.report }.filter {
                it.sequence > (watch.report?.sequence ?: 0L) && it.appliedVersion <= watch.version
            }.maxByOrNull { it.sequence }
            if (latest?.state == WatchStatus.READY && latest.snapshotRevision != null &&
                latest.snapshotRevision != watch.report?.snapshotRevision) receivedSnapshotAck = true
            watch.copy(report = latest ?: watch.report,
                ringProvider = if (latest?.appliedVersion == watch.version) latest.ringProvider else watch.ringProvider)
        }
        val available = packets.filter { (node, packet) -> node in nodes && packet.binding == null && link(packet.id) == null }
            .map { (node, packet) -> DiscoveredWatch(packet.id, packet.label.take(70), node, packet.initial) }.distinctBy { it.id }
        val delivered = previous.snapshot?.let { if (previous.usageError == null) it else it.copy(stale = true) }
        val connected = watches.filter { link(it.id)?.node in nodes }.map { it.id }
        save(previous.copy(watches = watches, available = available,
            connected = connected, systemPeerCount = peers.getOrNull()?.size,
            wearIssue = (peers.exceptionOrNull() ?: inbox.exceptionOrNull())?.let(::wearIssue)))
        if (receivedSnapshotAck) SyncPerf.mark("phone-confirm-ack")
        for (watch in watches) {
            if (watch.id == skipWatchDelivery) continue
            if (!deliver) {
                if (watch.id !in connected) continue
                val delivery = storage.read<WatchDelivery>(DELIVERY_PREFIX + watch.id)
                if (watch.id in previous.connected && delivery?.pending == false) continue
            }
            val connection = link(watch.id) ?: continue
            attempt { send(watch, connection, delivered) }
        }
    }

    suspend fun bind(device: DiscoveredWatch) = mutex.withLock {
        require(device.node in transport.connectedNodes()) { "请让手表保持连接并打开应用" }
        val previous = state()
        if (previous.watches.any { it.id == device.id }) return@withLock
        val initial = device.initial
        val watch = WatchConfig(device.id, device.label, mode = initial?.mode ?: Mode.PHONE,
            pinnedId = initial?.pinnedId, paused = initial?.paused ?: false,
            refreshMinutes = initial?.refreshMinutes?.coerceIn(15, 1440) ?: 30,
            ringProvider = initial?.ringProvider, display = initial?.display ?: WatchDisplay())
        val connection = WatchLink(UUID.randomUUID().toString(), device.node)
        storage.write(LINK_PREFIX + device.id, connection)
        save(previous.copy(watches = previous.watches + watch,
            available = previous.available.filterNot { it.id == device.id }, connected = previous.connected + device.id))
        reconcileBackground()
        send(watch, connection, previous.snapshot?.let { if (previous.usageError == null) it else it.copy(stale = true) })
    }

    suspend fun edit(watch: WatchConfig, desired: WatchConfig) = mutex.withLock {
        val current = state()
        val active = current.watches.firstOrNull { it.id == watch.id } ?: error("手表已移除")
        require(active.version == watch.version) { "手表设置已更新，请重试" }
        val connection = requireNotNull(link(watch.id)) { "请先绑定手表" }
        val updated = desired.copy(version = active.version + 1, report = active.report)
        save(current.copy(watches = current.watches.map { if (it.id == watch.id) updated else it }))
        if (updated.mode != active.mode || updated.paused != active.paused) reconcileBackground()
        if (updated.mode == Mode.PHONE && !updated.paused && updated.refreshRequest != active.refreshRequest) {
            refreshLocked()
        } else {
            val snapshot = current.snapshot?.let { if (current.usageError == null) it else it.copy(stale = true) }
            send(updated, connection, snapshot)
        }
    }

    suspend fun configureWatchHub(watch: WatchConfig, credentials: HubConnection) = mutex.withLock {
        val connection = requireNotNull(link(watch.id)) { "请先绑定手表" }
        require(connection.node in transport.connectedNodes()) { "等待手表连接后再设置 Hub" }
        val reply = transport.configureHub(connection.node, WatchHubSetup(watch.id, connection.binding, credentials))
        require(reply.origin == credentials.origin) { reply.error ?: "手表未确认 Hub 配置" }
        syncWatches()
    }

    suspend fun configureWatchWithPhoneHub(watch: WatchConfig) {
        configureWatchHub(watch, requireNotNull(storage.credentials()) { "请先配置手机的 Hub" })
    }

    fun probeWatchLink(node: String, request: PhoneRefreshRequest): PhoneRefreshReply {
        val connection = link(request.watchId)
        return if (connection?.node == node && connection.binding == request.binding) PhoneRefreshReply()
        else PhoneRefreshReply(error = "手表绑定已失效")
    }

    suspend fun refreshFromWatch(node: String, request: PhoneRefreshRequest): PhoneRefreshReply {
        val requestedAt = SystemClock.elapsedRealtimeNanos()
        return mutex.withLock { refreshFromWatchLocked(node, request, requestedAt) }
    }

    private suspend fun refreshFromWatchLocked(node: String, request: PhoneRefreshRequest, requestedAt: Long): PhoneRefreshReply {
        val watch = state().watches.firstOrNull { it.id == request.watchId }
        val connection = link(request.watchId)
        if (watch == null || connection == null || connection.node != node || connection.binding != request.binding ||
            watch.mode != Mode.PHONE || watch.paused) return PhoneRefreshReply(error = "手机同步未启用")
        if (storage.credentials() == null) return PhoneRefreshReply(error = "请在手机配置 Hub")
        val now = SystemClock.elapsedRealtime()
        val last = lastWatchRefresh[connection.binding]
        if (!canReuseRefresh(state(), requestedAt, force = true) && (last == null || now - last >= 5_000)) {
            lastWatchRefresh[connection.binding] = now
            if (attempt { refreshLocked(skipWatchDelivery = watch.id) }.isFailure) {
                attempt { send(watch, connection, state().snapshot?.copy(stale = true)) }
                return PhoneRefreshReply(error = "手机无法刷新 Hub")
            }
        }
        val state = state()
        if (state.usageError != null) return PhoneRefreshReply(error = "手机无法刷新 Hub")
        val snapshot = state.snapshot ?: return PhoneRefreshReply(error = "手机暂无可用快照")
        return PhoneRefreshReply(revision = send(watch, connection, snapshot))
    }

    suspend fun remove(watch: WatchConfig) = mutex.withLock {
        link(watch.id)?.let {
            send(watch, it, null, detached = true)
            lastWatchRefresh.remove(it.binding)
        }
        storage.write<WatchLink>(LINK_PREFIX + watch.id, null)
        storage.write<WatchDelivery>(DELIVERY_PREFIX + watch.id, null)
        val local = state()
        save(local.copy(watches = local.watches.filterNot { it.id == watch.id },
            available = local.available.filterNot { it.id == watch.id }, connected = local.connected - watch.id))
        reconcileBackground()
    }

    suspend fun clear() = mutex.withLock {
        val id = state().quotaScope
        storage.saveProtected("hub_profiles", HubProfiles(profiles().filter { it.id != id }), HubProfiles.serializer())
        storage.saveCredentials(null)
        titles.value = null
        save(state().copy(snapshot = null, usageError = null, quotaScope = null, subscriptions = null))
        if (id != null) attempt { QuotaHistory(context).use { it.clear(id) } }
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_NAME)
        syncWatches()
    }

    private suspend fun send(
        watch: WatchConfig, link: WatchLink, snapshot: Snapshot?, detached: Boolean = false,
    ): String? {
        val usage = snapshot?.takeIf { !detached && watch.mode == Mode.PHONE && !watch.paused }
        val trends = usage?.let {
            WatchTrendPacket(link.binding, it.retrievedAt, it.history.takeLast(366).map { day ->
                day.copy(tools = emptyList(), models = emptyList())
            }, it.trendSamples.takeLast(325).map { sample ->
                sample.copy(total = sample.total.copy(tools = emptyList()), devices = emptyMap())
            })
        }
        val payload = PhonePacket(link.binding, storage.credentials()?.origin.orEmpty(), watch.copy(report = null),
            usage?.forWatch(watch.pinnedId, collectorOrder = collectorOrder()), detached,
            sourceProfile = state().quotaScope, supportsLinkProbe = true)
        val key = DELIVERY_PREFIX + watch.id
        val previous = storage.read<WatchDelivery>(key)
        val plan = withContext(Dispatchers.Default) { planWatchDelivery(payload, trends, previous) }
        if (plan.packet == null && plan.trends == null) return plan.delivery.snapshotRevision
        // A cancelled Data Layer call may still publish. Keep the intended revision for the next retry.
        storage.write(key, plan.delivery.copy(pending = true))
        val trendsReady = plan.trends?.let {
            attempt { transport.send(PHONE_TRENDS + watch.id, wireJson.encodeToString(it)) }.isSuccess
        } ?: plan.delivery.trendsReady
        plan.packet?.let {
            transport.send(FROM_PHONE + watch.id, wireJson.encodeToString(it))
            if (BuildConfig.DEBUG) Log.d("TmCompSyncPerf", "phone-packet")
        }
        val sent = plan.delivery.copy(trendsReady = trendsReady)
        storage.write(key, sent)
        if (detached) attempt { transport.removeOwned(PHONE_TRENDS + watch.id) }
        return sent.snapshotRevision
    }

    companion object {
        private const val PERIODIC_NAME = "phone-usage"
        private val mutex = Mutex()
        private var lastCompletedRefresh: Pair<String, Long>? = null
        private val lastWatchRefresh = mutableMapOf<String, Long>()
        private val titles = MutableStateFlow<Pair<String, Map<String, String>>?>(null)
        private val idPattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        fun enqueue(context: Context) {
            enqueueDataLayerSync<PhoneWearWorker>(context, "phone-wear-event")
        }
    }
}

private suspend inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    Result.failure(error)
}

class PhoneWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        SyncPerf.mark("phone-periodic-worker")
        // A failed periodic read already preserves and marks the cache. Let the next regular slot retry.
        attempt { PhoneSync(applicationContext).refreshInBackground() }
        return Result.success()
    }
}

class PhoneWearWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (BuildConfig.DEBUG) Log.d("TmCompSyncPerf", "phone-worker")
        PhoneSync(applicationContext).observeWatches()
        return Result.success()
    }
}

class PhoneListener : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        PhoneSync.enqueue(this)
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        if (capabilityInfo.name == WATCH_SYNC_CAPABILITY) PhoneSync.enqueue(this)
    }

    override fun onRequest(nodeId: String, path: String, request: ByteArray): Task<ByteArray>? {
        if (path !in setOf(REFRESH_PHONE, PHONE_LINK_PROBE) || request.size > 1024) return null
        val message = runCatching { wireJson.decodeFromString<PhoneRefreshRequest>(request.decodeToString()) }.getOrNull() ?: return null
        val task = TaskCompletionSource<ByteArray>()
        val context = applicationContext
        scope.launch {
            val reply = attempt {
                val sync = PhoneSync(context)
                if (path == PHONE_LINK_PROBE) sync.probeWatchLink(nodeId, message) else sync.refreshFromWatch(nodeId, message)
            }.getOrNull()
                ?: PhoneRefreshReply(error = "手机暂时无法返回快照")
            task.trySetResult(wireJson.encodeToString(reply).encodeToByteArray())
        }
        return task.task
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

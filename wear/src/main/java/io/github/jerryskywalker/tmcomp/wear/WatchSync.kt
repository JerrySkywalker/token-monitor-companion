package io.github.jerryskywalker.tmcomp.wear

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.wear.tiles.TileService
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import io.github.jerryskywalker.tmcomp.core.*
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

internal const val WATCH_VIEW = "hub_watch_view"

@Serializable
data class PhoneLink(val node: String, val binding: String)

@Serializable
data class WatchView(
    val config: WatchConfig? = null,
    val snapshot: Snapshot? = null,
    val report: Report? = null,
    val error: String? = null,
    val phoneOrigin: String? = null,
    val localOnly: Boolean = false,
    val phoneSourceProfile: String? = null,
    val wearIssue: WearIssue? = null,
    val supportsLinkProbe: Boolean = false,
    val snapshotReceivedAt: String? = null,
    val lanOnline: Boolean? = null,
    val directCollectorOrders: Map<String, List<String>> = emptyMap(),
    val refreshMode: WatchRefreshMode = WatchRefreshMode.LOW,
)

@Serializable
enum class WatchRefreshMode(val label: String) {
    LOW("低功耗"), HIGH("高功耗"),
}

private fun HubConnection.collectorScope() = "$origin|$publicStats"

internal fun WatchView.collectorsForDisplay(hub: HubConnection?): List<Collector> {
    val collectors = snapshot?.collectors.orEmpty()
    val order = hub?.takeIf { config?.mode == Mode.DIRECT }
        ?.let { directCollectorOrders[it.collectorScope()] }.orEmpty()
    return collectors.inDisplayOrder(order)
}

internal fun WatchView.withDirectCollectorMove(hub: HubConnection, key: String, step: Int): WatchView {
    if (config?.mode != Mode.DIRECT) return this
    val visible = collectorsForDisplay(hub).map { it.key }.toMutableList()
    val index = visible.indexOf(key)
    val target = index + step
    if (index < 0 || target !in visible.indices || target == index) return this
    visible.add(target, visible.removeAt(index))
    val scope = hub.collectorScope()
    val prior = directCollectorOrders[scope].orEmpty()
    val keys = visible.toSet()
    val ordered = visible.iterator()
    val merged = (prior + visible).distinct().map { if (it in keys) ordered.next() else it }
    return copy(directCollectorOrders = directCollectorOrders + (scope to merged))
}

class WatchSync(context: Context) {
    private val context = context.applicationContext
    private val storage = DeviceStorage(context)
    val hasGooglePlayServices by lazy {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this.context) == ConnectionResult.SUCCESS
    }
    private val transport by lazy { Transport(context) }
    private val label get() = Build.MODEL.take(70)
    private val id get() = storage.installationId

    fun view() = storage.read<WatchView>(WATCH_VIEW) ?: WatchView()
    fun changes() = storage.changes(WATCH_VIEW).map { view() }
    fun hubChanges() = storage.hubChanges()
    fun phoneUpdates() = flow { emitAll(transport.updates(FROM_PHONE)) }.catch { }
    fun phoneCapabilityChanges() = transport.capabilityUpdates(PHONE_SYNC_CAPABILITY).catch { }
    fun link() = storage.read<PhoneLink>(LINK)
    fun hubOrigin() = storage.credentials()?.origin.orEmpty()
    fun hasLanLink() = storage.preferences.contains(LAN_LINK)
    suspend fun phoneConnected(wasOnline: Boolean?): Boolean? {
        val check = mutex.withLock {
            val current = view()
            if (current.refreshMode != WatchRefreshMode.HIGH) return null
            if (current.localOnly) return current.lanOnline.takeIf { current.config?.mode == Mode.PHONE }
            if (BuildConfig.DEBUG) Log.d("TmCompSyncPerf", "watch-visible-check")
            val connection = link() ?: return null
            VisiblePhoneCheck(connection, current.needsLinkProbe(), phoneContact.generationFor(connection))
        }
        // A timed-out MessageClient request must not block an arriving Data Item.
        val reachable = check.link.node in checked { transport.connectedNodes() }.orEmpty()
        val online = reachable && (!check.probe || probePhone(check.link))
        return mutex.withLock {
            val current = view()
            if (current.refreshMode != WatchRefreshMode.HIGH || current.localOnly || link() != check.link ||
                current.needsLinkProbe() != check.probe) return@withLock null
            val arrivedWhileChecking = phoneContact.generationFor(check.link) > check.contactGeneration
            if (!arrivedWhileChecking && check.probe) {
                if (online) phoneContact.record(check.link, SystemClock.elapsedRealtime()) else phoneContact.lost(check.link)
            }
            val confirmed = online || arrivedWhileChecking
            if (current.config?.mode == Mode.PHONE && !current.config.paused) {
                if (online && wasOnline != true && !arrivedWhileChecking) acceptPhoneData()
                val latest = view()
                if (link() != check.link || latest.localOnly || latest.config?.mode != Mode.PHONE || latest.config.paused) {
                    return@withLock null
                }
                val status = systemPhoneStatus(confirmed, latest.snapshot)
                if (latest.report?.state != status || latest.report.snapshotRevision != latest.snapshot?.retrievedAt) {
                    publishStatus(status)
                }
            }
            confirmed
        }
    }

    private fun WatchView.needsLinkProbe() = supportsLinkProbe && config?.mode == Mode.PHONE && !config.paused

    private suspend fun probePhone(connection: PhoneLink) =
        checked { transport.probePhone(connection.node, PhoneRefreshRequest(id, connection.binding)) } == true

    private suspend fun bridgeOnline(view: WatchView, connection: PhoneLink, nodes: Set<String>): Boolean {
        if (connection.node !in nodes) {
            phoneContact.lost(connection)
            return false
        }
        if (!view.needsLinkProbe() || phoneContact.isRecent(connection, SystemClock.elapsedRealtime())) return true
        val answered = probePhone(connection)
        if (answered) phoneContact.record(connection, SystemClock.elapsedRealtime()) else phoneContact.lost(connection)
        return answered
    }

    suspend fun configurePhoneLan(offer: PhoneLanOffer): WatchHubResult = mutex.withLock {
        offer.validate()
        storage.saveProtected(LAN_LINK, offer, PhoneLanOffer.serializer())
        val current = view()
        val config = (current.config ?: WatchConfig(id, label)).copy(mode = Mode.PHONE)
        save(current.copy(config = config, localOnly = true, snapshot = null, error = null, report = null, snapshotReceivedAt = null, lanOnline = null))
        applyRefreshPolicyLocked()
        WatchHubResult(phoneLanLabel = label, phoneLanWatchId = id)
    }

    suspend fun chooseLocalMode(mode: Mode) {
        mutex.withLock {
            require(!hasGooglePlayServices || hasLanLink() || link() == null) { "此手表的同步模式由手机管理" }
            if (mode == Mode.PHONE) require(hasLanLink()) { "请先配对手机同步" }
            else require(storage.credentials() != null) { "请先导入手表 Hub 配置" }
            val current = view()
            val config = current.config ?: WatchConfig(id, label)
            val same = config.mode == mode && (mode == Mode.DIRECT || current.localOnly)
            save(current.copy(config = config.copy(mode = mode), localOnly = true,
                snapshot = current.snapshot.takeIf { same }, report = current.report.takeIf { same }, error = null,
                snapshotReceivedAt = current.snapshotReceivedAt.takeIf { same }, lanOnline = current.lanOnline.takeIf { same }))
            applyRefreshPolicyLocked()
        }
    }
    private fun save(view: WatchView) {
        val previous = view()
        if (view == previous) return
        storage.write(WATCH_VIEW, view)
        if (BuildConfig.DEBUG && view.snapshot != previous.snapshot) Log.d("TmCompSyncPerf", "watch-cache-write")
        val now = Instant.now()
        val choice = storage.read<String>(TILE_RING_PROVIDER)
        val relevant = view.snapshot != previous.snapshot || view.config != previous.config ||
            (view.error == null) != (previous.error == null) || view.report?.state != previous.report?.state
        if (relevant && view.tilePlan(choice, now).content != previous.tilePlan(choice, now,
                if (view.snapshot != previous.snapshot) previous.tileComparisonTime(now) else now).content) {
            SyncPerf.mark("tile-update-request")
            runCatching { TileService.getUpdater(context).requestUpdate(DashboardTile::class.java) }
        }
    }

    internal suspend fun applyRefreshPolicy() = mutex.withLock { applyRefreshPolicyLocked() }

    internal suspend fun setRefreshMode(mode: WatchRefreshMode) = mutex.withLock {
        save(view().copy(refreshMode = mode))
        applyRefreshPolicyLocked()
    }

    private fun applyRefreshPolicyLocked() {
        val current = view()
        val component = ComponentName(context, WatchListener::class.java)
        val packages = context.packageManager
        val target = if (current.refreshMode == WatchRefreshMode.HIGH && !current.localOnly && hasGooglePlayServices) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT // Disabled by default in the manifest.
        val previous = packages.getComponentEnabledSetting(component)
        if (previous != target) {
            packages.setComponentEnabledSetting(component, target, PackageManager.DONT_KILL_APP)
        }
        if (target != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            WorkManager.getInstance(context).cancelUniqueWork(PHONE_WORK)
        }
        updateDirectSchedule(current)
    }

    internal suspend fun refreshDirectAutomatically(allowCached: Boolean): Boolean = mutex.withLock {
        val current = view()
        if (current.refreshMode != WatchRefreshMode.HIGH || current.config?.mode != Mode.DIRECT ||
            current.config.paused) return@withLock true
        updateDirectSchedule(current)
        if (!allowCached || !current.hasRecentSnapshot(lan = false, DIRECT_POLL_MS)) tickLocked(force = false)
        view().error == null
    }

    private fun activeLanOffer(view: WatchView): PhoneLanOffer? =
        if (view.localOnly && view.config?.mode == Mode.PHONE && !view.config.paused) {
            storage.protectedValue(LAN_LINK, PhoneLanOffer.serializer())
        } else null

    internal suspend fun refreshLan(allowCached: Boolean, manual: Boolean = false): Boolean = lanReads.withLock read@{
        var peer: String? = null
        for (wait in lanFollowUpDelays) {
            delay(wait)
            val result = mutex.withLock {
                val current = view()
                if (!manual && current.refreshMode != WatchRefreshMode.HIGH) return@read true
                val offer = activeLanOffer(current) ?: return@read true
                if (peer == null) {
                    if (allowCached && current.hasRecentSnapshot(lan = true, LAN_POLL_MS)) return@read true
                    peer = offer.peerId
                } else if (peer != offer.peerId) {
                    return@read true
                }
                readLanLocked(current, offer)
            }
            when (result) {
                LanRead.READY -> return@read true
                LanRead.OFFLINE -> return@read false
                LanRead.PENDING -> Unit
            }
        }
        true
    }

    private suspend fun readLanLocked(current: WatchView, offer: PhoneLanOffer): LanRead {
        stopDirect()
        try {
            val data = readPhoneLan(context, offer)
            val snapshot = data.snapshot
            val receivedAt = when {
                snapshot == null -> null
                snapshot.retrievedAt != current.snapshot?.retrievedAt -> Instant.now().toString()
                else -> current.snapshotReceivedAt
            }
            save(current.copy(snapshot = snapshot, error = null, snapshotReceivedAt = receivedAt, lanOnline = true))
            publishStatus(if (snapshot == null) WatchStatus.WAITING else WatchStatus.READY)
            return if (data.refreshPending) LanRead.PENDING else LanRead.READY
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            saveLanOffline(current)
            return LanRead.OFFLINE
        }
    }

    internal suspend fun lanLinkLost() = mutex.withLock {
        val current = view()
        if (current.refreshMode == WatchRefreshMode.HIGH && activeLanOffer(current) != null) saveLanOffline(current)
    }

    private suspend fun saveLanOffline(current: WatchView) {
        save(current.copy(error = "手机同步暂不可用", lanOnline = false))
        publishStatus(WatchStatus.OFFLINE)
    }

    internal suspend fun refreshDirectStream(hub: HubConnection, stats: String): Boolean = mutex.withLock {
        val current = view()
        val configured = storage.credentials()
        if (current.refreshMode != WatchRefreshMode.HIGH || current.config?.mode != Mode.DIRECT || current.config.paused ||
            configured?.origin != hub.origin || configured.secret != hub.secret ||
            configured.publicStats != hub.publicStats) return@withLock false
        tickLocked(force = false, stats = stats)
        view().error == null
    }

    internal suspend fun tickBackground() = mutex.withLock {
        val current = view()
        updateDirectSchedule(current)
        if (current.refreshMode != WatchRefreshMode.HIGH || current.config?.mode != Mode.DIRECT ||
            current.config.paused || storage.credentials() == null) return@withLock
        SyncPerf.mark("watch-direct-worker")
        if (current.error != null || !current.snapshot.recentForBackground(10 * 60_000L)) tickLocked(force = false)
    }

    suspend fun receivePhoneUpdate(background: Boolean = false) = mutex.withLock {
        val current = view()
        if (!current.localOnly && current.refreshMode == WatchRefreshMode.HIGH) {
            if (background) SyncPerf.mark("watch-worker")
            tickLocked(force = false, fetchDirect = false)
        }
    }

    suspend fun refresh() {
        val current = mutex.withLock {
            // A sleeping low-power watch may have a new binding or configuration waiting in Data Layer.
            acceptPhoneData(allowUsage = false)
            view()
        }
        if (current.localOnly && current.config?.mode == Mode.PHONE && hasLanLink()) {
            refreshLan(allowCached = false, manual = true)
            return
        }
        val connection = link()
        if (!hasGooglePlayServices || current.localOnly || current.config?.mode != Mode.PHONE || current.config.paused || connection == null) {
            mutex.withLock { tickLocked(force = true, readPhone = false) }
            return
        }
        try {
            refreshFromPhone(connection)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            mutex.withLock {
                val latest = view()
                if (link() == connection && !latest.localOnly && latest.config?.mode == Mode.PHONE) {
                    save(latest.copy(error = failure.localizedMessage ?: "手机暂不可达"))
                    publishStatus(WatchStatus.OFFLINE)
                }
            }
            throw failure
        }
    }

    private suspend fun refreshFromPhone(connection: PhoneLink) {
        val response = transport.refreshPhone(connection.node, PhoneRefreshRequest(id, connection.binding))
        val revision = requireNotNull(response.revision) { response.error ?: "手机没有返回快照" }
        val received = withTimeoutOrNull(8_000) {
            // Register only for this refresh. The initial read after registration covers an item
            // delivered before the listener was installed.
            transport.updates(FROM_PHONE).first {
                mutex.withLock {
                    if (link() != connection || view().let { it.localOnly || it.config?.mode != Mode.PHONE || it.config.paused }) {
                        return@withLock true
                    }
                    acceptPhoneData(minimumRevision = revision)
                    val current = view()
                    if (link() != connection || current.config?.mode != Mode.PHONE || current.config.paused) return@withLock true
                    if (current.snapshot?.retrievedAt?.let { canApplyPhoneSnapshot(it, revision) } != true) return@withLock false
                    phoneContact.record(connection, SystemClock.elapsedRealtime())
                    publishStatus(WatchStatus.READY)
                    true
                }
            }
        }
        require(received != null) { "手机已刷新，等待用量快照送达" }
    }

    private suspend fun tickLocked(force: Boolean, fetchDirect: Boolean = true, stats: String? = null, readPhone: Boolean = true) {
        val previous = view().config
        if (readPhone) acceptPhoneData()
        val current = view()
        val config = current.config
        val credentials = storage.credentials()
        when {
            config == null -> {
                stopDirect()
                publishPacket()
            }
            config.paused -> {
                stopDirect()
                publishStatus(WatchStatus.PAUSED, force)
            }
            config.mode == Mode.PHONE -> {
                if (current.localOnly && hasLanLink()) return
                if (!hasGooglePlayServices) {
                    stopDirect()
                    save(current.copy(wearIssue = WearIssue.UNAVAILABLE))
                    publishStatus(WatchStatus.OFFLINE, force)
                } else {
                    stopDirect()
                    val nodes = try { transport.connectedNodes() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        save(current.copy(wearIssue = wearIssue(failure)))
                        publishStatus(WatchStatus.OFFLINE, force)
                        return
                    }
                    val connection = link()
                    save(current.copy(wearIssue = null))
                    val online = connection != null && bridgeOnline(current, connection, nodes)
                    publishStatus(systemPhoneStatus(online, current.snapshot), force)
                }
            }
            credentials == null -> {
                stopDirect()
                publishStatus(WatchStatus.NEEDS_PAIRING, force)
            }
            else -> {
                updateDirectSchedule(current)
                val requested = previous?.mode != Mode.DIRECT || previous.paused || previous.refreshRequest != config.refreshRequest
                if (!fetchDirect && (current.refreshMode == WatchRefreshMode.LOW || !requested && current.snapshot != null)) {
                    publishStatus(when {
                        current.error != null -> WatchStatus.OFFLINE
                        current.snapshot == null -> WatchStatus.WAITING
                        else -> WatchStatus.READY
                    })
                    return
                }
                try {
                    val snapshot = Hub(credentials).snapshotFrom(stats, current.snapshot, extendedTrends = true, includeAnalytics = false)
                        .forWatch(config.pinnedId, keepTrends = true)
                    save(current.copy(snapshot = snapshot, error = null))
                    publishStatus(WatchStatus.READY, force)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    save(current.copy(error = failure.localizedMessage ?: "Hub 连接失败"))
                    publishStatus(WatchStatus.OFFLINE, force)
                }
            }
        }
    }

    private suspend fun acceptPhoneData(allowUsage: Boolean = true, minimumRevision: String? = null) {
        if (!hasGooglePlayServices || view().localOnly) return
        val previous = link()
        val inbox = checked { transport.items(FROM_PHONE) }.orEmpty()
        val packet = inbox.asSequence()
            .filter { it.path == FROM_PHONE + id && (previous == null || it.node == previous.node) }
            .mapNotNull { item ->
                val value = runCatching { wireJson.decodeFromString<PhonePacket>(item.body) }.getOrNull()
                if (value?.config?.id == id) item.node to value else null
            }.filter { (_, value) ->
                if (previous != null) value.binding == previous.binding else !value.detached
            }.maxByOrNull { it.second.config.version } ?: return
        val (node, value) = packet
        if (value.detached) {
            resetLocked()
            publishPacket()
            return
        }
        val current = view()
        val config = if (previous != null && current.config?.version == value.config.version) {
            value.config.copy(report = null, ringProvider = current.config.ringProvider)
        } else value.config.copy(report = null)
        if (previous != null && current.config != null && config.version < current.config.version) return
        if (previous == null) storage.write(LINK, PhoneLink(node, value.binding))
        val modeMatches = current.config?.mode == config.mode
        val sameSource = config.mode == Mode.DIRECT ||
            (current.phoneOrigin == value.origin && current.phoneSourceProfile == value.sourceProfile)
        val retained = current.snapshot.takeIf { modeMatches && sameSource }
        val provided = value.snapshot?.takeIf {
            allowUsage && config.mode == Mode.PHONE && !config.paused &&
                (minimumRevision == null || canApplyPhoneSnapshot(it.retrievedAt, minimumRevision)) &&
                canApplyPhoneSnapshot(it.retrievedAt, current.snapshot?.retrievedAt.takeIf { modeMatches })
        }
        if (value.snapshot != null && provided == null && !sameSource && modeMatches && config.version == current.config?.version) return
        val newRevision = provided != null && (provided.retrievedAt != current.snapshot?.retrievedAt || !sameSource)
        if (newRevision) phoneContact.record(PhoneLink(node, value.binding), SystemClock.elapsedRealtime())
        val base = provided ?: retained
        val trends = if (allowUsage && base != null && config.mode == Mode.PHONE && !config.paused) inbox
            .firstOrNull { it.node == node && it.path == PHONE_TRENDS + id }
            ?.let { runCatching { wireJson.decodeFromString<WatchTrendPacket>(it.body) }.getOrNull() }
            ?.takeIf { it.binding == value.binding && it.retrievedAt == base.retrievedAt } else null
        val snapshot = when {
            base != null && trends != null -> base.copy(
                history = trends.history.takeLast(366), trendSamples = trends.samples.takeLast(325))
            provided != null && retained != null -> {
                // Data Layer can deliver the usage and trend items in separate callbacks.
                val history = (retained.history + provided.history).associateBy { it.date }
                provided.copy(history = history.values.sortedBy { it.date }.takeLast(366), trendSamples = retained.trendSamples)
            }
            else -> base
        }
        save(current.copy(config = config, snapshot = snapshot, phoneOrigin = value.origin, phoneSourceProfile = value.sourceProfile,
            supportsLinkProbe = value.supportsLinkProbe,
            snapshotReceivedAt = if (newRevision) Instant.now().toString() else current.snapshotReceivedAt.takeIf { retained != null },
            error = current.error.takeIf { config.mode == Mode.DIRECT && modeMatches }))
    }

    suspend fun configureHub(node: String, setup: WatchHubSetup): WatchHubResult = mutex.withLock {
        acceptPhoneData(allowUsage = false)
        val connection = link()
        if (connection == null || setup.id != id || setup.binding != connection.binding || connection.node != node) {
            return@withLock WatchHubResult(error = "手表未与这台手机绑定")
        }
        val hub = hubConnection(setup.hub.origin, setup.hub.secret, BuildConfig.DEBUG, setup.hub.publicStats)
        val current = view()
        val config = requireNotNull(current.config) { "请先在手机上完成手表绑定" }
        saveHub(hub, current, config)
    }

    suspend fun configureLocalHub(hub: HubConnection, fromPhoneQr: Boolean = false) = mutex.withLock {
        val current = view()
        val bound = hasGooglePlayServices && link() != null
        val wasPhoneMode = current.config?.mode == Mode.PHONE
        require(!bound || !wasPhoneMode || fromPhoneQr || current.localOnly) { "请先切换到独立直连" }
        val config = (current.config ?: WatchConfig(id, label)).copy(mode = Mode.DIRECT)
        // QR is also available if the existing Data Layer link is temporarily unavailable.
        val localOnly = current.localOnly || !bound || (fromPhoneQr && wasPhoneMode)
        saveHub(hub, current.copy(localOnly = localOnly), config)
    }

    suspend fun enablePhoneDiscovery() = mutex.withLock {
        val current = view()
        if (!hasGooglePlayServices) {
            save(current.copy(wearIssue = WearIssue.UNAVAILABLE))
            return@withLock
        }
        if (current.config == null) {
            val issue = try {
                transport.connectedNodes()
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                wearIssue(failure)
            }
            save(current.copy(wearIssue = issue))
        }
        if (current.localOnly) {
            val phone = current.config?.copy(mode = Mode.PHONE, paused = false)
                ?: WatchConfig(id, label)
            save(current.copy(localOnly = false, config = phone, snapshot = null, report = null, error = null,
                phoneOrigin = null, phoneSourceProfile = null, wearIssue = null, supportsLinkProbe = false,
                snapshotReceivedAt = null, lanOnline = null))
        }
        applyRefreshPolicyLocked()
        acceptPhoneData(allowUsage = false)
        tickLocked(force = true, fetchDirect = false, readPhone = false)
    }

    suspend fun configureLocalDisplay(display: WatchDisplay) = mutex.withLock {
        val current = view()
        val config = requireNotNull(current.config) { "请先配置 Hub" }
        require(link() == null || current.localOnly) { "请在手机已绑定手表的设置中保存" }
        val clean = display.copy(quotaOrders = display.quotaOrders.mapValues { (_, ids) ->
            ids.distinct().take(80).filter { it.length <= 100 }
        })
        save(current.copy(config = config.copy(display = clean)))
    }

    internal suspend fun moveDirectCollector(hub: HubConnection, key: String, step: Int) = mutex.withLock {
        val actual = storage.credentials() ?: return@withLock
        if (actual.collectorScope() == hub.collectorScope()) save(view().withDirectCollectorMove(actual, key, step))
    }

    internal suspend fun resetDirectCollectorOrder(hub: HubConnection) = mutex.withLock {
        val actual = storage.credentials() ?: return@withLock
        val current = view()
        if (current.config?.mode == Mode.DIRECT && actual.collectorScope() == hub.collectorScope()) {
            save(current.copy(directCollectorOrders = current.directCollectorOrders - actual.collectorScope()))
        }
    }

    private suspend fun saveHub(hub: HubConnection, current: WatchView, config: WatchConfig): WatchHubResult {
        val oldHub = storage.credentials()
        val previous = current.snapshot.takeIf {
            current.config?.mode == Mode.DIRECT && oldHub?.origin == hub.origin &&
                oldHub.secret == hub.secret && oldHub.publicStats == hub.publicStats
        }
        val verifyNow = current.refreshMode == WatchRefreshMode.HIGH
        val snapshot = if (verifyNow) Hub(hub).snapshot(previous, extendedTrends = true) else previous
        storage.saveCredentials(hub)
        val direct = config.mode == Mode.DIRECT
        save(current.copy(config = config, snapshot = if (direct) snapshot?.forWatch(config.pinnedId, keepTrends = true) else current.snapshot,
            error = null, snapshotReceivedAt = current.snapshotReceivedAt.takeUnless { direct },
            lanOnline = current.lanOnline.takeUnless { direct }))
        applyRefreshPolicyLocked()
        val status = when {
            config.paused -> WatchStatus.PAUSED
            view().snapshot == null -> WatchStatus.WAITING
            else -> WatchStatus.READY
        }
        publishStatus(status, true)
        return WatchHubResult(origin = hub.origin, hubPendingRefresh = !verifyNow)
    }

    suspend fun changeRing(provider: String?) = mutex.withLock {
        val current = view()
        val config = current.config ?: return@withLock
        save(current.copy(config = config.copy(ringProvider = provider)))
        publishStatus(current.report?.state ?: WatchStatus.WAITING, force = true)
    }

    suspend fun reset() = mutex.withLock {
        resetLocked()
        publishPacket()
    }

    private suspend fun resetLocked() {
        val unlinkedId = id
        storage.saveCredentials(null)
        storage.write<PhoneLink>(LINK, null)
        storage.saveProtected(LAN_LINK, null, PhoneLanOffer.serializer())
        storage.write<WatchView>(WATCH_VIEW, null)
        storage.preferences.edit().remove("installation").remove(REPORT_SEQUENCE).commit()
        applyRefreshPolicyLocked()
        if (hasGooglePlayServices) checked { transport.removeOwned(FROM_WATCH + unlinkedId) }
    }

    private suspend fun publishStatus(status: WatchStatus, force: Boolean = false) {
        val current = view()
        val config = current.config ?: return
        val at = current.snapshot?.upstreamAt
        val revision = current.snapshot?.retrievedAt
        val source = storage.credentials()?.origin
        val receivedAt = current.snapshotReceivedAt.takeIf { config.mode == Mode.PHONE }
        val prior = current.report
        if (force || prior == null || prior.appliedVersion != config.version || prior.mode != config.mode ||
            prior.state != status || prior.snapshotAt != at || prior.snapshotRevision != revision ||
            prior.hubOrigin != source || prior.ringProvider != config.ringProvider || prior.snapshotReceivedAt != receivedAt) {
            val sequence = maxOf(storage.preferences.getLong(REPORT_SEQUENCE, 0), prior?.sequence ?: 0) + 1
            storage.preferences.edit().putLong(REPORT_SEQUENCE, sequence).apply()
            val readings = if (config.mode == Mode.DIRECT) current.snapshot?.readings.orEmpty().take(76) else emptyList()
            save(current.copy(report = Report(config.version, sequence, config.mode, status, at, source, readings,
                config.ringProvider, revision, receivedAt)))
        }
        publishPacket()
    }

    private suspend fun publishPacket() {
        val view = view()
        if (!hasGooglePlayServices || view.localOnly) return
        val binding = link()?.binding
        val packet = WatchPacket(id, label, binding, view.report.takeIf { binding != null },
            view.config?.copy(report = null).takeIf { binding == null })
        if (packet == lastPublishedPacket) return
        try {
            transport.send(FROM_WATCH + id, wireJson.encodeToString(packet))
            lastPublishedPacket = packet
            if (BuildConfig.DEBUG) Log.d("TmCompSyncPerf", "watch-packet")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (BuildConfig.DEBUG) Log.w("TmCompDataLayer", "Could not publish watch state", failure)
        }
    }

    private fun updateDirectSchedule(view: WatchView) {
        val config = view.config
        if (view.refreshMode == WatchRefreshMode.HIGH && config?.mode == Mode.DIRECT && !config.paused && storage.credentials() != null) {
            schedule(config.refreshMinutes)
        } else {
            stopDirect()
        }
    }

    private fun schedule(minutes: Long) {
        val interval = minutes.coerceIn(15, 1440)
        val old = storage.preferences.getLong(SCHEDULE, 0L)
        if (old == interval) return
        val periodic = PeriodicWorkRequestBuilder<WatchWorker>(interval, TimeUnit.MINUTES)
            .setInitialDelay(interval, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true).build()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic)
        storage.preferences.edit().putLong(SCHEDULE, interval).apply()
    }

    private fun stopDirect() {
        if (storage.preferences.contains(SCHEDULE) || storage.preferences.contains("hub_schedule") ||
            storage.preferences.contains("schedule")) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            storage.preferences.edit().remove(SCHEDULE).remove("hub_schedule").remove("schedule").apply()
        }
    }

    companion object {
        private const val PERIODIC = "watch-direct"
        private const val PHONE_WORK = "wear-phone-data"
        private const val LINK = "hub_phone_link"
        private const val LAN_LINK = "hub_phone_lan"
        private const val SCHEDULE = "hub_schedule_battery_aware"
        private const val REPORT_SEQUENCE = "hub_report_sequence"
        private val mutex = Mutex()
        private val lanReads = Mutex()
        private val lanFollowUpDelays = longArrayOf(0, 750, 1_250, 2_000, 3_000, 4_000, 4_000)
        private val phoneContact = RecentPhoneContact()
        private var lastPublishedPacket: WatchPacket? = null

        fun enqueue(context: Context) {
            val view = WatchSync(context).view()
            if (!view.localOnly && view.refreshMode == WatchRefreshMode.HIGH) {
                enqueueDataLayerSync<WatchPhoneWorker>(context, PHONE_WORK)
            }
        }
    }
}

private enum class LanRead { READY, PENDING, OFFLINE }

private data class VisiblePhoneCheck(val link: PhoneLink, val probe: Boolean, val contactGeneration: Long)

private suspend inline fun <T> checked(block: () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

class WatchWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        WatchSync(applicationContext).tickBackground()
        return Result.success()
    }
}

class WatchPhoneWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        WatchSync(applicationContext).receivePhoneUpdate(background = true)
        return Result.success()
    }
}

class WatchListener : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        WatchSync.enqueue(this)
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        if (capabilityInfo.name == PHONE_SYNC_CAPABILITY) WatchSync.enqueue(this)
    }
}

class WatchSetupListener : WearableListenerService() {
    override fun onRequest(nodeId: String, path: String, request: ByteArray): Task<ByteArray>? {
        if (path != SET_WATCH_HUB || request.size > 8192) return null
        val task = TaskCompletionSource<ByteArray>()
        val context = applicationContext
        val message = runCatching { wireJson.decodeFromString<WatchHubSetup>(request.decodeToString()) }.getOrNull() ?: return null
        scope.launch {
            val reply = try {
                WatchSync(context).configureHub(nodeId, message)
            } catch (cancelled: CancellationException) {
                task.trySetException(cancelled)
                throw cancelled
            } catch (failure: Exception) {
                WatchHubResult(error = failure.localizedMessage ?: "无法设置手表 Hub")
            }
            task.trySetResult(wireJson.encodeToString(reply).encodeToByteArray())
        }
        return task.task
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

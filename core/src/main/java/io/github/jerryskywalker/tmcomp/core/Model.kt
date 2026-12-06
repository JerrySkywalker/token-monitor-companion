package io.github.jerryskywalker.tmcomp.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val wireJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
data class Period(
    val tokens: Long? = null,
    val costUsd: Double? = null,
    val unpricedTokens: Long? = null,
    val input: Long? = null,
    val cacheRead: Long? = null,
    val cacheWrite: Long? = null,
    val output: Long? = null,
    val unclassified: Long? = null,
    val tools: List<UsageEntry> = emptyList(),
    val models: List<UsageEntry> = emptyList(),
    val toolModels: Map<String, List<UsageEntry>> = emptyMap(),
    val modelThroughput: Map<String, Throughput> = emptyMap(),
    val throughput: Throughput? = null,
)

@Serializable
data class Throughput(val output: Long, val durationMs: Long) {
    val perSecond: Double? get() = if (durationMs > 0) output * 1000.0 / durationMs else null
}

@Serializable
data class UsageEntry(val key: String, val label: String, val tokens: Long, val costUsd: Double? = null,
    val cacheRead: Long? = null, val cacheWrite: Long? = null, val output: Long? = null,
    val unclassified: Long? = null, val unpriced: Long? = null)

fun mergeUsageEntries(rows: List<UsageEntry>): List<UsageEntry> = rows.groupBy { it.key }.values.map { members ->
    fun total(value: (UsageEntry) -> Long?) = members.mapNotNull(value).takeIf { it.size == members.size }?.sum()
    members.first().copy(tokens = members.sumOf { it.tokens },
        costUsd = members.mapNotNull { it.costUsd }.takeIf { it.size == members.size }?.sum(),
        cacheRead = total { it.cacheRead }, cacheWrite = total { it.cacheWrite }, output = total { it.output },
        unclassified = total { it.unclassified }, unpriced = total { it.unpriced })
}.sortedByDescending { it.tokens }

@Serializable
data class TrendDay(val date: String, val tokens: Long? = null, val costUsd: Double? = null,
    val tools: List<UsageEntry> = emptyList(),
    val models: List<UsageEntry> = emptyList(),
    val activeTimeMs: Long? = null,
)

@Serializable
data class TrendCounter(val tokens: Long? = null, val costUsd: Double? = null, val tools: List<UsageEntry> = emptyList())

@Serializable
data class TrendSample(val at: Long, val total: TrendCounter, val devices: Map<String, TrendCounter> = emptyMap())

@Serializable
data class Collector(
    val key: String,
    val label: String,
    val today: Period,
    val month: Period,
    val allTime: Period? = null,
    val updatedAt: String? = null,
    val stale: Boolean = false,
    val os: String? = null,
    val health: List<ToolHealth> = emptyList(),
    val quotaReadings: List<Reading> = emptyList(),
    val quotaSources: List<ToolSource> = emptyList(),
    val agentVersion: String? = null,
    val agentRuntime: String? = null,
    val platform: String? = null,
    val clientStatus: Map<String, String> = emptyMap(),
    val wslStatus: WslCollectorStatus? = null,
)

fun List<Collector>.inDisplayOrder(order: List<String>): List<Collector> {
    if (order.isEmpty()) return this
    val positions = order.withIndex().associate { it.value to it.index }
    return sortedBy { positions[it.key] ?: Int.MAX_VALUE }
}

@Serializable
data class WslCollectorStatus(val state: String, val detected: List<String>, val withData: List<String>)

@Serializable
data class Reading(
    val id: String,
    val provider: String,
    val account: String? = null,
    val label: String,
    val kind: String,
    val remainingPercent: Double? = null,
    val amount: Double? = null,
    val limit: Double? = null,
    val currency: String? = null,
    val boundaryAt: String? = null,
    val boundaryKind: String = "reset",
    val observedAt: String? = null,
    val stale: Boolean = false,
    val unlimited: Boolean = false,
    val providerId: String? = null,
    val accountId: String? = null,
    val source: String? = null,
    val windowKind: String? = null,
    val windowMinutes: Long? = null,
    val productId: String? = null,
    val used: Double? = null,
    val unit: String? = null,
    val detail: String? = null,
    val showMeter: Boolean = true,
    val additional: Boolean = false,
    val plan: String? = null,
    val region: String? = null,
    val balance: BalanceDetails? = null,
    val resetDescription: String? = null,
    val anonymousAccount: Boolean = false,
) {
    val toolKey: String get() = providerId ?: provider
    val shortWindow: Boolean get() = windowKind == "session" || (windowMinutes ?: Long.MAX_VALUE) < 1440
}

@Serializable
data class BalanceTranche(val amount: Double, val currency: String?, val expiresAt: String?)

@Serializable
data class BalanceDetails(
    val spending: Map<String, Double> = emptyMap(),
    val tranches: List<BalanceTranche> = emptyList(),
    val cash: Double? = null,
    val gift: Double? = null,
    val requestCount: Long? = null,
    val trackingSince: String? = null,
    val monthSinceTracking: Boolean? = null,
    val quotaGroup: String? = null,
    val planStatus: String? = null,
    val planUsed: Double? = null,
    val planLimit: Double? = null,
    val planPercent: Double? = null,
    val todayUsageDate: String? = null,
    val latestModelUsageDate: String? = null,
    val todayUsageBasis: String? = null,
    val snapshotDate: String? = null,
    val todayTokenTotal: Long? = null,
)

@Serializable
data class ToolSource(
    val id: String, val label: String, val accountId: String, val status: String,
    val source: String? = null, val observedAt: String? = null,
    val accountRank: Int? = null, val sharedAccountLabel: String? = null,
    val resetCredits: ResetCredits? = null,
    val sourceDeviceKey: String? = null,
    val sourceDetail: String? = null,
    val actionRequired: String? = null,
    val workspaceKind: String? = null,
    val adapterId: String? = null,
    val usageSummary: ProviderUsageSummary? = null,
    val stale: Boolean = false,
)

@Serializable
data class ProviderUsageSummary(val period: String?, val metrics: Map<String, Double>)

@Serializable
data class ResetCredits(
    val availableCount: Long? = null,
    val nextExpiresAt: String? = null,
    val expirations: List<String> = emptyList(),
    val grants: List<ResetGrant> = emptyList(),
) {
    val nextExpiry: String? get() = nextExpiresAt ?: expirations.firstOrNull()
}

@Serializable
data class ResetGrant(
    val label: String? = null,
    val resetsLeft: Long? = null,
    val resetsTotal: Long? = null,
    val startsAt: String? = null,
    val endsAt: String? = null,
    val clears: List<String> = emptyList(),
    val usableNow: Boolean? = null,
    val useRequiresLimit: Boolean? = null,
    val paused: Boolean? = null,
)

@Serializable
data class Snapshot(
    val schema: Int,
    val freshnessMs: Long = 1_800_000,
    val retrievedAt: String,
    val upstreamAt: String? = null,
    val stale: Boolean,
    val today: Period,
    val month: Period,
    val readings: List<Reading>,
    val allTime: Period? = null,
    val week: Period? = null,
    val history: List<TrendDay> = emptyList(),
    val collectors: List<Collector> = emptyList(),
    val toolSources: List<ToolSource> = emptyList(),
    val trendSamples: List<TrendSample> = emptyList(),
    val historyCheckedAt: String? = null,
    val subscriptionsUpdatedAt: String? = null,
    val analytics: UsageAnalytics? = null,
    val accountPresentation: AccountPresentation? = null,
    val relay: RelayCatalog? = null,
    val modelPresentation: RelayModelPresentation? = null,
) {
    fun forWatch(pin: String?, keepTrends: Boolean = false, collectorOrder: List<String> = emptyList()): Snapshot {
        val sorted = readings.sortedWith(compareBy({ it.stale }, { it.remainingPercent ?: 101.0 }))
        fun summary(period: Period) = period.copy(tools = period.tools.take(12), models = period.models.take(8), toolModels = emptyMap(), modelThroughput = emptyMap())
        return copy(
            today = summary(today), month = summary(month), week = null, allTime = null,
            history = (if (keepTrends) history else history.takeLast(30)).map { it.copy(tools = emptyList(), models = emptyList()) },
            analytics = null,
            relay = null,
            accountPresentation = null,
            modelPresentation = null,
            toolSources = toolSources.filter { it.id in setOf("codex", "claude") }.take(76).map { source ->
                ToolSource(source.id, source.label, source.accountId, source.status, observedAt = source.observedAt,
                    sharedAccountLabel = source.sharedAccountLabel, resetCredits = source.resetCredits?.copy(
                        expirations = emptyList(), grants = emptyList(), nextExpiresAt = source.resetCredits.nextExpiry),
                    stale = source.stale)
            },
            trendSamples = if (keepTrends) trendSamples.map { it.copy(total = it.total.copy(tools = emptyList()), devices = emptyMap()) } else emptyList(),
            historyCheckedAt = historyCheckedAt.takeIf { keepTrends },
            subscriptionsUpdatedAt = null,
            collectors = collectors.inDisplayOrder(collectorOrder).take(12).map { it.copy(today = Period(it.today.tokens), month = Period(it.month.tokens), allTime = null, health = emptyList(),
                quotaReadings = emptyList(), quotaSources = emptyList(), agentVersion = null, agentRuntime = null,
                platform = null, clientStatus = emptyMap(), wslStatus = null) },
            readings = (listOfNotNull(readings.find { it.id == pin }) +
                sorted.filter { it.kind == "quota" }.take(64) +
                sorted.filter { it.kind == "balance" }.take(12)).distinctBy { it.id }
                .map { it.copy(balance = null) },
        )
    }
}

@Serializable
enum class Mode { PHONE, DIRECT }

@Serializable
enum class WatchStatus { READY, PAUSED, NEEDS_PAIRING, WAITING, OFFLINE }

@Serializable
data class Report(
    val appliedVersion: Int,
    val sequence: Long,
    val mode: Mode,
    val state: WatchStatus,
    val snapshotAt: String? = null,
    val hubOrigin: String? = null,
    val readings: List<Reading> = emptyList(),
    val ringProvider: String? = null,
    val snapshotRevision: String? = null,
    val snapshotReceivedAt: String? = null,
)

@Serializable
data class WatchConfig(
    val id: String,
    val label: String,
    val version: Int = 0,
    val mode: Mode = Mode.PHONE,
    val pinnedId: String? = null,
    val paused: Boolean = false,
    val refreshMinutes: Long = 30,
    val refreshRequest: Int = 0,
    val report: Report? = null,
    val ringProvider: String? = null,
    val display: WatchDisplay = WatchDisplay(),
)

@Serializable
data class WatchDisplay(
    val quotaOrders: Map<WatchQuotaCategory, List<String>> = emptyMap(),
    val trend: WatchTrendSettings = WatchTrendSettings(),
    val oled: Boolean = false,
    val tileResetTime: Boolean = false,
    val tileResetCredits: Boolean = false,
)

@Serializable
data class WatchTrendPacket(
    val binding: String,
    val retrievedAt: String,
    val history: List<TrendDay>,
    val samples: List<TrendSample>,
)

@Serializable
data class PhonePacket(
    val binding: String,
    val origin: String,
    val config: WatchConfig,
    val snapshot: Snapshot? = null,
    val detached: Boolean = false,
    val sourceProfile: String? = null,
    val supportsLinkProbe: Boolean = false,
)

@Serializable
data class WatchPacket(
    val id: String,
    val label: String,
    val binding: String? = null,
    val report: Report? = null,
    val initial: WatchConfig? = null,
)

@Serializable
data class WatchHubSetup(val id: String, val binding: String, val hub: HubConnection)

@Serializable
data class PhoneRefreshRequest(val watchId: String, val binding: String)

@Serializable
data class PhoneRefreshReply(val revision: String? = null, val error: String? = null)

@Serializable
class WatchTransfer(
    val origin: String? = null,
    val secret: String? = null,
    val display: WatchDisplay? = null,
    val phoneLan: PhoneLanOffer? = null,
    val publicStats: Boolean = false,
)

@Serializable
data class WatchHubResult(
    val origin: String? = null, val error: String? = null, val displayApplied: Boolean = false,
    val phoneLanLabel: String? = null,
    val phoneLanWatchId: String? = null,
    val hubPendingRefresh: Boolean = false,
)

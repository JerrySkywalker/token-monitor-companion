package io.github.jerryskywalker.tmcomp.core

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
internal data class HubStats(
    val periods: HubPeriods,
    val updatedAt: JsonElement? = null,
    val staleAfterMs: JsonElement? = null,
    val limits: HubLimits? = null,
    val historyPreview: HubHistory? = null,
    val devices: List<HubDevice> = emptyList(),
    val subscriptionsUpdatedAt: String? = null,
    val sessionDetailsOmitted: JsonObject? = null,
    val periodProjectsOmitted: JsonObject? = null,
    val projectsIncomplete: Boolean? = null,
    val syncSettingsRevisions: JsonObject? = null,
    val fixedRangeRevisions: JsonObject? = null,
    val allTimeProjectRevisions: JsonObject? = null,
    val historyRevision: String? = null,
    val deviceHistoryRevision: String? = null,
)

@Serializable
internal data class HubPeriods(
    val today: HubPeriod? = null,
    val month: HubPeriod? = null,
    val week: HubPeriod? = null,
    val allTime: HubPeriod? = null,
)

@Serializable
internal data class HubPeriod(
    val totalTokens: JsonElement? = null,
    val costUsd: JsonElement? = null,
    val unpricedTokens: JsonElement? = null,
    val cacheReadTokens: JsonElement? = null,
    val cacheWriteTokens: JsonElement? = null,
    val outputTokens: JsonElement? = null,
    val unclassifiedTokens: JsonElement? = null,
    val capabilities: JsonObject? = null,
    val clients: JsonObject? = null,
    val clientCosts: JsonObject? = null,
    val models: JsonObject? = null,
    val modelCosts: JsonObject? = null,
    val clientModels: JsonObject? = null,
    val clientModelCosts: JsonObject? = null,
    val clientCacheReads: JsonObject? = null,
    val clientCacheWrites: JsonObject? = null,
    val clientOutputs: JsonObject? = null,
    val clientUnclassifiedTokens: JsonObject? = null,
    val clientUnpricedTokens: JsonObject? = null,
    val modelCacheReads: JsonObject? = null,
    val modelCacheWrites: JsonObject? = null,
    val modelOutputs: JsonObject? = null,
    val modelUnclassifiedTokens: JsonObject? = null,
    val modelUnpricedTokens: JsonObject? = null,
    val clientModelUnpricedTokens: JsonObject? = null,
    val sessions: JsonObject? = null,
    val projects: JsonObject? = null,
    val modelThroughput: JsonObject? = null,
    val timedOutputTokens: JsonElement? = null,
    val timedDurationMs: JsonElement? = null,
)

@Serializable
internal data class HubDevice(
    val deviceId: JsonElement? = null,
    val hostname: JsonElement? = null,
    val receivedAt: JsonElement? = null,
    val updatedAt: JsonElement? = null,
    val periods: HubPeriods? = null,
    val sessionDetailsOmitted: JsonObject? = null,
    val periodProjectsOmitted: JsonObject? = null,
    val allTimeProjectsIncomplete: Boolean? = null,
    val allTimeProjectsOmitted: Boolean? = null,
    val projectsEnabled: Boolean? = null,
    val historyAvailable: Boolean? = null,
    val history: HubHistory? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val displayName: String? = null,
    val clientHealth: JsonObject? = null,
    val periodWindows: JsonObject? = null,
    val syncUploadIntervalMs: JsonElement? = null,
    val trackedClients: List<String>? = null,
    val allTimeTokensUnavailable: Boolean = false,
    val limits: HubLimits? = null,
    val agentVersion: JsonElement? = null,
    val agentRuntime: JsonElement? = null,
    val platform: JsonElement? = null,
    val clientStatus: JsonObject? = null,
    val wslStatus: JsonElement? = null,
)

@Serializable
internal data class HubLimits(val updatedAt: JsonElement? = null, val providers: List<JsonObject?> = emptyList())

@Serializable
internal data class HubHistory(
    val daily: List<JsonObject?> = emptyList(),
    val dailyTotals: List<JsonObject?> = emptyList(),
    val monthly: List<JsonObject?> = emptyList(),
    val summary: JsonObject? = null,
)

@Serializable
internal data class HubDevices(val devices: List<HubDevice> = emptyList())

private val providerLabels = mapOf(
    "codex" to "Codex", "claude" to "Claude", "cursor" to "Cursor", "gemini" to "Gemini",
    "opencode" to "OpenCode", "antigravity" to "Antigravity", "copilot" to "GitHub Copilot",
    "github-copilot" to "GitHub Copilot", "openrouter" to "OpenRouter", "deepseek" to "DeepSeek",
)

fun toolLabel(id: String): String = providerLabels[id] ?: id

internal fun JsonElement?.number(): Double? = (this as? JsonPrimitive)?.takeUnless { it.isString }
    ?.doubleOrNull?.takeIf(Double::isFinite)
internal fun JsonElement?.count(): Long? = number()?.takeIf {
    it >= 0 && it <= 9_007_199_254_740_991.0 && it == it.toLong().toDouble()
}?.toLong()
internal fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonElement?.label(): String? = string()?.trim()?.take(70)?.takeIf(String::isNotEmpty)
private fun JsonElement?.flag() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true
private fun JsonElement?.instant(): Instant? = string()?.let { runCatching { Instant.parse(it) }.getOrNull() }
private fun JsonElement?.orElse(next: JsonElement?) = if (this == null || this == JsonNull) next else this
internal fun stableId(vararg values: JsonElement): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(MessageDigest.getInstance("SHA-256").digest(JsonArray(values.toList()).toString().encodeToByteArray())).take(22)
private fun isStale(at: Instant?, now: Instant, freshness: Long) = at == null || at.isBefore(now.minusMillis(freshness))

private fun breakdown(tokens: JsonObject?, costs: JsonObject?, max: Int, cacheRead: JsonObject? = null,
    cacheWrite: JsonObject? = null, output: JsonObject? = null, unclassified: JsonObject? = null,
    unpriced: JsonObject? = null) = tokens.orEmpty().entries
    .mapNotNull { (key, value) ->
        val count = value.count() ?: return@mapNotNull null
        if (key.isEmpty()) return@mapNotNull null
        UsageEntry(key.take(256), (providerLabels[key] ?: key).take(256), count, costs?.get(key).number(),
            cacheRead?.get(key).count(), cacheWrite?.get(key).count(), output?.get(key).count(),
            unclassified?.get(key).count(), unpriced?.get(key).count())
    }.sortedByDescending { it.tokens }.take(max)

private fun throughput(output: JsonElement?, duration: JsonElement?): Throughput? {
    val tokens = output.count() ?: return null
    val ms = duration.count()?.takeIf { it > 0 } ?: return null
    return Throughput(tokens, ms)
}

private fun parts(tokens: Long?, cacheRead: Long?, cacheWrite: Long?, output: Long?, unclassified: Long?): Long? {
    if (tokens == null || cacheRead == null || cacheWrite == null || output == null || unclassified == null) return null
    return (tokens - cacheRead - cacheWrite - output - unclassified).takeIf { it >= 0L }
}

internal fun HubPeriod?.toPeriod(detailed: Boolean = true): Period {
    if (this == null) return Period()
    val tokens = totalTokens.count()
    val read = cacheReadTokens.count()
    val write = cacheWriteTokens.count()
    val out = outputTokens.count()
    val unknown = unclassifiedTokens.count() ?: 0L.takeIf { capabilities?.get("tokenComponents").flag() }
    return Period(tokens = tokens, costUsd = costUsd.number(), unpricedTokens = unpricedTokens.count(),
        input = parts(tokens, read, write, out, unknown), cacheRead = read, cacheWrite = write, output = out, unclassified = unknown,
        tools = breakdown(clients, clientCosts, if (detailed) Int.MAX_VALUE else 30,
            clientCacheReads, clientCacheWrites, clientOutputs, clientUnclassifiedTokens, clientUnpricedTokens),
        models = if (detailed) breakdown(models, modelCosts, Int.MAX_VALUE,
            modelCacheReads, modelCacheWrites, modelOutputs, modelUnclassifiedTokens, modelUnpricedTokens) else emptyList(),
        toolModels = clientModels.orEmpty().entries.take(if (detailed) Int.MAX_VALUE else 12).associate { (key, models) ->
            key.take(100) to breakdown(models as? JsonObject, clientModelCosts?.get(key) as? JsonObject,
                if (detailed) Int.MAX_VALUE else 6, unpriced = clientModelUnpricedTokens?.get(key) as? JsonObject)
        },
        modelThroughput = if (detailed) modelThroughput.orEmpty().mapNotNull { (name, raw) ->
            val value = raw as? JsonObject
            throughput(value?.get("timedOutputTokens"), value?.get("timedDurationMs"))?.let { name to it }
        }.toMap() else emptyMap(),
        throughput = throughput(timedOutputTokens, timedDurationMs),
    )
}

private fun historyRows(history: List<JsonObject?>, previous: List<TrendDay>, today: LocalDate,
    days: Int): Pair<List<TrendDay>, Map<LocalDate, JsonObject>> {
    val observed = history.mapNotNull { row ->
        val date = row?.get("date").string()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (row != null && date != null && date in today.minusDays(days.toLong())..today.plusDays(1)) date to row else null
    }.toMap()
    val old = previous.filter { it.tokens != null || it.costUsd != null }.mapNotNull { row ->
        runCatching { LocalDate.parse(row.date) }.getOrNull()?.let { it to row }
    }.toMap()
    if (observed.isEmpty() && old.isEmpty()) return emptyList<TrendDay>() to observed
    val latest = maxOf(today, observed.keys.maxOrNull() ?: today)
    val rows = (days - 1 downTo 0).map { offset ->
        val date = latest.minusDays(offset.toLong())
        val row = observed[date]
        if (row != null) row.trendDay(date.toString()).let {
            it.copy(tools = it.tools.ifEmpty { old[date]?.tools.orEmpty() },
                models = it.models.ifEmpty { old[date]?.models.orEmpty() })
        } else old[date] ?: TrendDay(date.toString())
    }
    return rows to observed
}

private fun calendarWeek(rows: List<TrendDay>, originals: Map<LocalDate, JsonObject>): Period? {
    val latest = rows.lastOrNull()?.let { LocalDate.parse(it.date) } ?: return null
    val days = rows.takeLast(latest.dayOfWeek.value)
    if (days.size != latest.dayOfWeek.value || days.any { it.tokens == null }) return null
    val totals = days.map { originals[LocalDate.parse(it.date)] }
    fun summed(key: String) = totals.map { it?.get(key).count() }.let { values ->
        if (values.any { it == null }) null else values.filterNotNull().sum()
    }
    val tokens = days.sumOf { requireNotNull(it.tokens) }
    val costs = days.map { it.costUsd }
    val read = summed("cacheReadTokens")
    val write = summed("cacheWriteTokens")
    val out = summed("outputTokens")
    val classified = totals.map { row ->
        row?.get("unclassifiedTokens").count() ?: 0L.takeIf { row?.get("tokenComponentsAvailable").flag() }
    }.let { if (it.any { amount -> amount == null }) null else it.filterNotNull().sum() }
    val perClient = totals.map { it?.get("perClient") as? JsonObject }
    val tools = if (perClient.all { it != null }) perClient.filterNotNull().flatMap { it.entries }
        .groupBy({ it.key }, { it.value }).mapNotNull { (key, values) ->
            val entries = values.mapNotNull { value ->
                val row = value as? JsonObject
                val count = row?.get("tokens").orElse(row?.get("totalTokens")).orElse(value).count()
                count?.let { it to row?.get("cost").orElse(row?.get("costUsd")).number() }
            }
            if (entries.isEmpty()) null else UsageEntry(key.take(100), (providerLabels[key] ?: key).take(100),
                entries.sumOf { it.first }, entries.map { it.second }.let {
                    if (it.any { cost -> cost == null }) null else it.filterNotNull().sum()
                })
        }.sortedByDescending { it.tokens }.take(80) else emptyList()
    return Period(tokens, if (costs.any { it == null }) null else costs.filterNotNull().sum(),
        summed("unpricedTokens"), parts(tokens, read, write, out, classified), read, write, out, classified, tools)
}

internal fun projectHub(stats: HubStats, fallback: HubHistory?, now: Instant, previous: List<TrendDay> = emptyList(),
    historyDays: Int = 30, previousAnalytics: UsageAnalytics? = null, includeAnalytics: Boolean = false,
    accountPresentation: AccountPresentation? = null): Snapshot {
    val upstream = stats.updatedAt.instant()
    val freshness = (stats.staleAfterMs.number() ?: 1_800_000.0).coerceIn(60_000.0, 604_800_000.0).toLong()
    val (readings, sources) = projectLimits(stats.limits, now, freshness, accountPresentation, includeAnalytics)
    val inputs = fallback?.dailyTotals.orEmpty().takeLast(400) +
        fallback?.daily.orEmpty().takeLast(400) + stats.historyPreview?.daily.orEmpty().takeLast(400)
    val (history, originals) = historyRows(inputs, previous, now.atZone(ZoneOffset.UTC).toLocalDate(), historyDays)
    val todaySummary = stats.periods.today.toPeriod()
    val reportedDay = stats.devices.map { device ->
        (device.periodWindows?.get("today") as? JsonObject)?.get("key").string()
    }.distinct().singleOrNull()?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
    val current = reportedDay?.takeIf { todaySummary.tokens != null || todaySummary.costUsd != null }?.let { date ->
        val prior = history.firstOrNull { it.date == date }
        TrendDay(date, todaySummary.tokens ?: prior?.tokens, todaySummary.costUsd ?: prior?.costUsd,
            todaySummary.tools.ifEmpty { prior?.tools.orEmpty() }, prior?.models.orEmpty(), prior?.activeTimeMs)
    }
    val usageHistory = if (current == null) history else
        (history.filterNot { it.date == current.date } + current).sortedBy(TrendDay::date).takeLast(historyDays)
    val collectors = stats.devices.take(if (includeAnalytics) Int.MAX_VALUE else 20).mapIndexedNotNull { index, device ->
        val id = device.deviceId.string()?.takeIf(String::isNotEmpty) ?: return@mapIndexedNotNull null
        val at = device.receivedAt.instant() ?: device.updatedAt.instant()
        val (deviceReadings, deviceSources) = if (includeAnalytics) {
            projectLimits(device.limits, now, freshness, accountPresentation, detailed = true)
        } else emptyList<Reading>() to emptyList()
        Collector(deviceKey(id),
            device.displayName?.take(70)?.takeIf { it.isNotBlank() } ?: device.hostname.label() ?: "设备 ${index + 1}",
            device.periods?.today.toPeriod(includeAnalytics), device.periods?.month.toPeriod(includeAnalytics),
            device.periods?.allTime?.toPeriod(includeAnalytics), at?.toString(), isStale(at, now, freshness),
            os = listOfNotNull(device.osName, device.osVersion).joinToString(" ").takeIf { it.isNotEmpty() },
            health = if (includeAnalytics) device.health() else emptyList(),
            quotaReadings = deviceReadings, quotaSources = deviceSources,
            agentVersion = device.agentVersion.label().takeIf { includeAnalytics },
            agentRuntime = device.agentRuntime.label().takeIf { includeAnalytics },
            platform = device.platform.label().takeIf { includeAnalytics },
            clientStatus = if (includeAnalytics) device.clientStatus.orEmpty().mapNotNull { (client, value) ->
                value.label()?.let { client to it }
            }.toMap() else emptyMap(),
            wslStatus = (device.wslStatus as? JsonObject)?.takeIf { includeAnalytics }?.wslStatus())
    }
    return Snapshot(1, freshness, now.toString(), upstream?.toString(), isStale(upstream, now, freshness),
        todaySummary, stats.periods.month.toPeriod(), readings, stats.periods.allTime?.toPeriod(),
        stats.periods.week?.toPeriod() ?: calendarWeek(history, originals), usageHistory, collectors, sources,
        subscriptionsUpdatedAt = stats.subscriptionsUpdatedAt,
        analytics = if (includeAnalytics) analytics(stats, fallback, previousAnalytics, now) else null,
        relay = if (includeAnalytics) stats.relayCatalog() else null,
        accountPresentation = accountPresentation)
}

private fun projectLimits(limits: HubLimits?, now: Instant, freshness: Long,
    accountPresentation: AccountPresentation?, detailed: Boolean): Pair<List<Reading>, List<ToolSource>> {
    if (limits == null) return emptyList<Reading>() to emptyList()
    val readings = mutableListOf<Reading>()
    val sources = mutableListOf<ToolSource>()
    val duplicates = mutableMapOf<List<JsonElement>, Int>()
    val accounts = limits.providers.filterNotNull()
    val anonymousCounts = accounts.filter { it.reportedAccountKey() == null }.groupingBy { it["provider"].label() }.eachCount()
    val anonymousIndices = mutableMapOf<String?, Int>()
    for (account in accounts) {
        val provider = account["provider"].label() ?: "Unknown provider"
        val providerId = if (provider == "github-copilot") "copilot" else provider
        val label = account["providerLabel"].label() ?: providerLabels[provider] ?: provider
        val reportedAccount = account["accountName"].orElse(account["accountLabel"]).label()
        val wireKey = account.reportedAccountKey()
        val providerField = account["provider"].label()
        val anonymousIndex = if (wireKey == null && (anonymousCounts[providerField] ?: 0) > 1) {
            ((anonymousIndices[providerField] ?: 0) + 1).also { anonymousIndices[providerField] = it }
        } else null
        val key = wireKey ?: anonymousIndex?.let { JsonArray(listOf(JsonPrimitive("anonymous"), JsonPrimitive(it))) }
            ?: JsonPrimitive("")
        val shared = accountPresentation?.value?.let { it[provider] ?: it[providerId] }
        val keyText = key.string()
        val plan = keyText?.let { shared?.labels?.get(it) }?.trim()?.take(70)?.takeIf { it.isNotEmpty() }
            ?: reportedAccount ?: anonymousIndex?.let { "匿名账号 $it" }
        val rank = keyText?.let { shared?.order?.indexOf(it) }?.takeIf { it >= 0 }
        val identity = stableId(JsonPrimitive(provider), key)
        val observed = account["updatedAt"].instant() ?: limits.updatedAt.instant()
        val source = account["source"].label()
        val status = account["status"].label()
        val stale = account["stale"].flag() || (status != null && status != "ok") || isStale(observed, now, freshness)
        val credits = (account["resetCredits"] as? JsonObject)?.resetCredits(detailed)
        sources += ToolSource(providerId, label, identity, status ?: "unknown", source, observed?.toString(), rank, plan,
            resetCredits = credits,
            sourceDeviceKey = account["sourceDeviceId"].string()?.takeIf { detailed && it.isNotBlank() }?.let(::deviceKey),
            sourceDetail = account["sourceDetail"].label().takeIf { detailed },
            actionRequired = account["actionRequired"].label().takeIf { detailed },
            workspaceKind = account["workspaceKind"].label().takeIf { detailed },
            adapterId = account["adapterId"].label().takeIf { detailed },
            usageSummary = (account["usageSummary"] as? JsonObject)?.takeIf { detailed }?.usageSummary(),
            stale = stale)
        val windows = (account["windows"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().toMutableList()
        val balance = account["balance"] as? JsonObject
        val legacy = account["balanceUsd"].number()
        if ((balance != null || legacy != null) && windows.none { it["metric"].string() == "credits" }) {
            windows += buildJsonObject {
                put("kind", "balance")
                put("metric", "credits")
                put("label", "Balance")
                put("boundaryKind", "expiry")
                put("remaining", balance?.get("amount").orElse(legacy?.let(::JsonPrimitive)) ?: JsonNull)
                put("resetsAt", balance?.get("expiresAt") ?: JsonNull)
                put("currency", balance?.get("currency").orElse("USD".takeIf { legacy != null }?.let(::JsonPrimitive)) ?: JsonNull)
                put("unlimited", balance?.get("unlimited") ?: JsonNull)
            }
        }
        for (window in windows) {
            val windowKind = window["kind"].label()
            val name = window["label"].label() ?: windowKind ?: "Quota"
            val kind = when (window["metric"].string()) { "credits" -> "balance"; "spend" -> "spend"; else -> "quota" }
            val limitId = window["limitId"].takeUnless { it == JsonNull }
            val product = window["productId"].label()
            val shape = listOf(JsonPrimitive(provider), key, JsonPrimitive(kind),
                limitId ?: window["kind"].takeUnless { it == JsonNull } ?: JsonPrimitive(name),
                if (limitId == null) JsonPrimitive(name) else JsonNull) + listOfNotNull(product?.let(::JsonPrimitive))
            val index = duplicates.getOrDefault(shape, 0)
            duplicates[shape] = index + 1
            val remaining = window["remainingPercent"].number() ?: window["usedPercent"].number()?.let { 100.0 - it }
            val boundary = window["resetsAt"].orElse(window["expiresAt"]).instant()
            val boundaryKind = window["boundaryKind"].string()?.takeIf { it in setOf("expiry", "mixed") } ?: "reset"
            readings += Reading(id = stableId(*(shape + JsonPrimitive(index)).toTypedArray()), provider = label, account = plan,
                label = name, kind = kind, remainingPercent = remaining?.takeIf { kind == "quota" }?.coerceIn(0.0, 100.0),
                amount = window[if (kind == "spend") "used" else "remaining"].number(), limit = window["limit"].number(),
                currency = window["currency"].label(), boundaryAt = boundary?.toString(), boundaryKind = boundaryKind,
                observedAt = observed?.toString(), stale = stale || (boundary != null && !boundary.isAfter(now)),
                unlimited = window["unlimited"].flag(), providerId = providerId, accountId = identity,
                source = window["source"].label() ?: source, windowKind = windowKind, windowMinutes = window["windowMinutes"].count(),
                productId = product, used = window["used"].number(), unit = window["unit"].label(),
                detail = window["detail"].string()?.take(350), showMeter = window.optionalFlag("showMeter") != false,
                additional = window["additional"].flag(), plan = account["planLabel"].label(),
                region = account["region"].orElse(account["accountSelectionKey"]).label().takeIf { detailed },
                balance = balance?.takeIf { detailed && kind == "balance" }?.balanceDetails(),
                resetDescription = window["resetDescription"].label().takeIf { detailed },
                anonymousAccount = anonymousIndex != null)
        }
    }
    return readings to sources
}

private fun JsonObject.balanceDetails() = BalanceDetails(
    spending = listOf("todaySpend", "weekSpend", "monthSpend", "allTimeSpend", "searchSpend", "fetchSpend")
        .mapNotNull { key -> get(key).number()?.let { key to it } }.toMap(),
    tranches = (get("tranches") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { row ->
        row["amount"].number()?.let { BalanceTranche(it, row["currency"].label(), row["expiresAt"].instant()?.toString()) }
    },
    cash = get("cashBalance").number(), gift = get("giftBalance").number(),
    requestCount = get("requestCount").count(), trackingSince = get("trackingSince").instant()?.toString(),
    monthSinceTracking = optionalFlag("monthSinceTracking"), quotaGroup = get("quotaGroup").label(),
    planStatus = get("planStatus").label(), planUsed = get("planUsed").number(), planLimit = get("planLimit").number(),
    planPercent = get("planPercent").number(), todayUsageDate = get("todayUsageDate").label(),
    latestModelUsageDate = get("latestModelUsageDate").label(), todayUsageBasis = get("todayUsageBasis").label(),
    snapshotDate = get("snapshotDate").label(), todayTokenTotal = get("todayTokenTotal").count(),
)

private fun JsonObject.reportedAccountKey(): JsonElement? =
    listOf(get("accountKey"), get("accountId"), get("id")).firstOrNull {
        it != null && it != JsonNull && (it !is JsonPrimitive || !it.isString || it.content.isNotBlank())
    } ?: get("accountName").orElse(get("accountLabel")).label()?.let(::JsonPrimitive)

private fun JsonObject.wslStatus(): WslCollectorStatus? {
    val state = get("state").label() ?: return null
    fun tools(field: String) = (get(field) as? JsonArray).orEmpty().mapNotNull { it.label() }.take(64)
    return WslCollectorStatus(state, tools("detected"), tools("withData"))
}

private fun deviceKey(id: String) = stableId(JsonPrimitive("device"), JsonPrimitive(id))

private fun JsonObject.resetCredits(detailed: Boolean): ResetCredits {
    val expirations = (get("expirations") as? JsonArray).orEmpty().mapNotNull { it.instant() }.distinct().sorted()
    val next = listOfNotNull(get("nextExpiresAt").instant(), expirations.firstOrNull()).minOrNull()
    val grants = if (detailed) (get("grants") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        .take(24).map { grant ->
            ResetGrant(grant["label"].label(), grant["resetsLeft"].count(), grant["resetsTotal"].count(),
                grant["startsAt"].instant()?.toString(), grant["endsAt"].instant()?.toString(),
                (grant["clears"] as? JsonArray).orEmpty().mapNotNull { it.label() }.take(12),
                grant.optionalFlag("usableNow"), grant.optionalFlag("useRequiresLimit"), grant.optionalFlag("paused"))
        } else emptyList()
    return ResetCredits(get("availableCount").count(), next?.toString(),
        if (detailed) expirations.take(24).map(Instant::toString) else emptyList(), grants)
}

private fun JsonObject.usageSummary() = ProviderUsageSummary(get("period").label(),
    listOf("requests", "todayTokens", "weekTokens", "inputTokens", "outputTokens", "cacheReadTokens",
        "cacheCreationTokens", "totalTokens", "standardCost", "actualCost", "averageDurationMs")
        .mapNotNull { field -> get(field).number()?.let { field to it } }.toMap())


private fun JsonObject.dailyBreakdown(key: String) = (this[key] as? JsonObject)?.entries.orEmpty()
    .take(100).mapNotNull { (id, raw) ->
        val row = raw as? JsonObject
        row?.get("tokens").orElse(row?.get("totalTokens")).orElse(raw).count()?.let { count ->
            UsageEntry(id.take(256), (providerLabels[id] ?: id).take(256), count,
                row?.get("cost").orElse(row?.get("costUsd")).number(),
                row?.get("cacheReadTokens").count(), row?.get("cacheWriteTokens").count(),
                row?.get("outputTokens").count(), row?.get("unclassifiedTokens").count(), row?.get("unpricedTokens").count())
        }
    }

internal fun JsonObject.trendDay(date: String) = TrendDay(
    date, this["tokens"].orElse(this["totalTokens"]).count(), this["cost"].orElse(this["costUsd"]).number(),
    dailyBreakdown("perClient"), dailyBreakdown("perModel"), this["activeTimeMs"].count(),
)

private fun HubStats.relayCatalog() = RelayCatalog(
    sources = devices.mapNotNull { device ->
        val id = device.deviceId.string()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        RelaySource(
            key = stableId(JsonPrimitive("device"), JsonPrimitive(id)), id = id,
            label = device.displayName?.trim()?.take(70)?.takeIf { it.isNotEmpty() } ?: device.hostname.label() ?: "采集设备",
            day = (device.periodWindows?.get("today") as? JsonObject)?.get("key").string(),
            fixedRevision = fixedRangeRevisions?.get(id).string(),
            projectRevision = allTimeProjectRevisions?.get(id).string(),
            projectsEnabled = device.projectsEnabled, historyAvailable = device.historyAvailable,
            uploadIntervalMs = device.syncUploadIntervalMs.count(),
            hasUse = device.periods?.allTime?.totalTokens.count()?.takeUnless { device.allTimeTokensUnavailable }
                ?.let { it > 0 || (device.periods?.today?.totalTokens.count() ?: 0) > 0 ||
                    (device.periods?.month?.totalTokens.count() ?: 0) > 0 },
            timeZone = device.periodWindows?.get("timeZone").label(),
            trackedClients = device.trackedClients.orEmpty(),
        )
    },
    revisions = syncSettingsRevisions.orEmpty().mapNotNull { (name, value) ->
        value.count()?.takeIf { it <= Int.MAX_VALUE }?.let { name to it.toInt() }
    }.toMap(),
    historyRevision = historyRevision, deviceHistoryRevision = deviceHistoryRevision,
)

private fun HubPeriods?.namedPeriods() = listOfNotNull(
    this?.today?.let { "today" to it }, this?.month?.let { "month" to it }, this?.allTime?.let { "allTime" to it },
)

private fun JsonObject.optionalFlag(key: String) = (this[key] as? JsonPrimitive)
    ?.takeUnless { it.isString }?.booleanOrNull

internal fun JsonObject.session(key: String, deviceKeys: List<String>): SessionUsage? {
    val tool = this["client"].label() ?: key.substringBefore(':').take(64)
    val id = this["sessionId"].string() ?: key.substringAfter(':', "")
    if (tool.isBlank() || id.isBlank() || id.length > 512 || key.length > 640) return null
    val live = this["liveActivity"] as? JsonObject
    val cache = (this["promptCache"] as? JsonObject)?.takeIf { tool == "claude" || tool == "claude-code" }
    val components = (this["modelTokenComponents"] as? JsonObject).orEmpty().mapNotNull { (name, raw) ->
        val data = raw as? JsonObject ?: return@mapNotNull null
        val observed = data["totalTokens"].count() ?: return@mapNotNull null
        val input = data["inputTokens"].count()
        val read = data["cacheReadTokens"].count()
        val write = data["cacheWriteTokens"].count()
        val output = data["outputTokens"].count()
        if (listOfNotNull(input, read, write, output).sum() > observed) return@mapNotNull null
        name to ModelTokenComponents(observed, input, read, write, output)
    }.toMap()
    return SessionUsage(
        key, tool, id,
        title = this["title"].label(),
        project = this["projectLabel"].label(),
        tokens = this["totalTokens"].count(), costUsd = this["costUsd"].number(),
        unpricedTokens = this["unpricedTokens"].count(),
        input = this["inputTokens"].count(), cacheRead = this["cacheReadTokens"].count(),
        cacheWrite = this["cacheWriteTokens"].count(), output = this["outputTokens"].count(),
        reasoning = this["reasoningTokens"].count(),
        context = this["contextTokens"].count().takeIf { (this["contextWindow"].count() ?: 0L) > 0 },
        contextLimit = this["contextWindow"].count()?.takeIf { it > 0 },
        startedAt = this["startedAt"].instant()?.toString(), lastUsedAt = this["lastUsedAt"].instant()?.toString(),
        models = breakdown(this["models"] as? JsonObject, this["modelCosts"] as? JsonObject, Int.MAX_VALUE),
        latestModel = this["latestModel"].label(), reasoningEffort = this["reasoningEffort"].label(),
        timedOutput = this["timedOutputTokens"].count(), timedDurationMs = this["timedDurationMs"].count(),
        deviceKeys = deviceKeys,
        nativeSessionId = this["nativeSessionId"].label(),
        threadId = this["t3ThreadId"].label(),
        parentSessionId = this["parentSessionId"].string()?.take(512), parentClient = this["parentClient"].label(),
        kind = this["sessionKind"].label(), turnEnded = optionalFlag("turnEnded"), waitingForInput = optionalFlag("waitingForInput"),
        activity = live?.get("state").label(), activityAt = live?.get("observedAt").instant()?.toString(),
        archived = this["archived"].flag(),
        coverage = this["usageCoverage"].label(),
        messageCount = this["messageCount"].count(),
        modelComponents = components,
        promptCache = cache?.get("observedAt").instant()?.let { at ->
            cache?.get("ttlSeconds").count()?.takeIf { it in setOf(300L, 1_800L, 3_600L) }
                ?.let { PromptCacheReading(at.toString(), it) }
        },
    )
}

private fun HubPeriods?.sessionWindows(
    omitted: JsonObject?,
    deviceKeys: (String, String) -> List<String>,
    capacity: Int,
) = namedPeriods().filter { it.first != "allTime" }.associate { (name, period) ->
    val source = period.sessions
    val rows = source.orEmpty().mapNotNull { (key, value) ->
        (value as? JsonObject)?.session(key, deviceKeys(name, key))
    }.sortedByDescending { it.lastUsedAt?.let(Instant::parse) ?: Instant.MIN }
    val lost = (source?.size ?: 0) - minOf(rows.size, capacity)
    val missing = (omitted?.get(name).count() ?: 0L).coerceAtMost(Int.MAX_VALUE.toLong() - lost).toInt() + lost
    name to SessionWindow(rows.take(capacity), missing, source != null || missing > 0)
}

internal fun projectUsage(key: String, row: JsonObject) = ProjectUsage(
    key, row["label"].label() ?: key.take(70),
    row["totalTokens"].orElse(row["tokens"]).count(), row["costUsd"].number(),
    breakdown(row["clients"] as? JsonObject, row["clientCosts"] as? JsonObject, Int.MAX_VALUE),
    breakdown(row["models"] as? JsonObject, row["modelCosts"] as? JsonObject, Int.MAX_VALUE),
)

private fun HubPeriods?.projects(omitted: JsonObject?, incomplete: Boolean): Map<String, ProjectWindow> =
    namedPeriods().associate { (name, period) ->
        val input = period.projects.orEmpty()
        val rows = input.entries.mapNotNull { (key, value) ->
            val row = value as? JsonObject ?: return@mapNotNull null
            projectUsage(key, row)
        }.sortedByDescending { it.tokens ?: -1 }
        name to ProjectWindow(rows, input.size > rows.size ||
            (omitted?.get(name).count() ?: 0) > 0 || name == "allTime" && incomplete)
    }

private fun analytics(stats: HubStats, fallback: HubHistory?, previous: UsageAnalytics?, now: Instant): UsageAnalytics {
    val source = fallback ?: stats.historyPreview?.takeIf { it.dailyTotals.isNotEmpty() }
    val calendar = if (source != null) {
        val compact = source.dailyTotals.takeLast(24_000).mapNotNull { row ->
            val date = row?.get("date").string()
            if (row == null || date == null || runCatching { LocalDate.parse(date) }.isFailure) null else row.trendDay(date)
        }
        CalendarHistory(compact, source.summary?.get("activeDaysComplete").flag() &&
            compact.size == source.dailyTotals.size && compact.isNotEmpty(), now.toString())
    } else if (stats.historyPreview?.summary?.get("activeDaysComplete").flag() ||
        stats.historyPreview?.summary?.optionalFlag("activeDaysComplete") != false) {
        previous?.calendar ?: CalendarHistory()
    } else CalendarHistory()
    val keys = stats.devices.mapNotNull { device ->
        val id = device.deviceId.string()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        stableId(JsonPrimitive("device"), JsonPrimitive(id)) to device
    }
    val deviceBudget = Int.MAX_VALUE
    val sessions = keys.associate { (key, device) ->
        key to device.periods.sessionWindows(device.sessionDetailsOmitted, { _, _ -> listOf(key) }, deviceBudget)
    }
    val byRow = mutableMapOf<Pair<String, String>, MutableList<String>>()
    for ((key, device) in keys) {
        for ((period, data) in device.periods.namedPeriods()) {
            if (period != "allTime") data.sessions.orEmpty().keys.forEach { id ->
                byRow.getOrPut(period to id, ::mutableListOf).add(key)
            }
        }
    }
    return UsageAnalytics(
        calendar, stats.periods.sessionWindows(stats.sessionDetailsOmitted,
            { period, row -> byRow[period to row].orEmpty().distinct() }, Int.MAX_VALUE),
        sessions, stats.periods.projects(stats.periodProjectsOmitted, stats.projectsIncomplete == true),
        keys.associate { (key, device) ->
            key to device.periods.projects(device.periodProjectsOmitted,
                device.allTimeProjectsIncomplete == true || device.allTimeProjectsOmitted == true || device.projectsEnabled == false)
        },
        monthly = (fallback?.monthly?.takeIf { it.isNotEmpty() } ?: stats.historyPreview?.monthly).orEmpty()
            .mapNotNull { row -> row?.let { (it["month"].orElse(it["date"])).string()?.let(it::trendDay) } }
            .ifEmpty { previous?.monthly.orEmpty() },
        historySummary = (fallback?.summary ?: stats.historyPreview?.summary)?.let { summary ->
            val full = summary["activeDaysComplete"].flag()
            HistorySummary(summary["totalTokens"].count(), summary["totalCost"].number(),
                summary["activeDays"].count(), summary["activeTimeMs"].count(), full)
        } ?: previous?.historySummary,
    )
}

internal fun HubDevices.historyFor(key: String): List<TrendDay>? {
    val device = devices.firstOrNull {
        val id = it.deviceId.string()
        id != null && stableId(JsonPrimitive("device"), JsonPrimitive(id)) == key
    } ?: return null
    if (device.historyAvailable == false) return null
    return device.history?.daily?.takeLast(370)?.mapNotNull { row ->
        val date = row?.get("date").string()
        if (row == null || date == null || runCatching { LocalDate.parse(date) }.isFailure) null else row.trendDay(date)
    }
}

private fun HubDevice.health(): List<ToolHealth> {
    val clients = clientHealth?.get("clients") as? JsonObject ?: return emptyList()
    return clients.entries.take(100).mapNotNull { (id, raw) ->
        val row = raw as? JsonObject ?: return@mapNotNull null
        val collection = row["collection"] as? JsonObject
        val source = row["source"] as? JsonObject
        ToolHealth(id, row["overall"].label(), collection?.get("state").label(),
            source?.get("state").label(), collection?.get("lastSuccessAt").instant()?.toString(),
            (row["diagnostics"] as? JsonArray).orEmpty().take(8).mapNotNull { (it as? JsonObject)?.get("code").label() })
    }
}

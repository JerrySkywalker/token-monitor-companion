package io.github.jerryskywalker.tmcomp.core

import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

enum class RelayPeriod(val label: String, internal val wireName: String) {
    TODAY("今日", "today"), YESTERDAY("昨日", "yesterday"), WEEK("本周", "week"),
    LAST7("近 7 天", "last7"), LAST30("近 30 天", "last30"), MONTH("本月", "month"),
    ALL_TIME("累计", "allTime"), DAY("所选日期", "day");

    internal fun dates(today: LocalDate): Pair<LocalDate, LocalDate> = when (this) {
        TODAY -> today to today
        YESTERDAY -> today.minusDays(1) to today.minusDays(1)
        WEEK -> today.minusDays(today.dayOfWeek.value - 1L) to today
        LAST7 -> today.minusDays(6) to today
        LAST30 -> today.minusDays(29) to today
        MONTH -> today.withDayOfMonth(1) to today
        ALL_TIME, DAY -> error("Requires its own date or project scope")
    }
}

data class RelayPeriodData(
    val total: Period?,
    val sessions: SessionWindow,
    val projects: ProjectWindow,
    val completeSources: Int,
    val sourceCount: Int,
    val pagedSources: Int,
    val daily: List<TrendDay> = emptyList(),
)

@Serializable
internal data class FixedIndex(val revision: String, val ranges: Map<String, FixedSlice>, val totalPages: Int? = null)
@Serializable
internal data class FixedSlice(
    val start: String, val end: String, val totals: HubPeriod,
    val sessions: Int, val projects: Int, val firstPage: Int, val pageCount: Int,
)
@Serializable private data class ProjectIndex(val revision: String, val pageCount: Int)
@Serializable private data class DetailPage(val rows: List<JsonArray>)

private data class SourcePeriod(
    val totals: List<Period> = emptyList(),
    val sessions: SessionWindow = SessionWindow(),
    val projects: ProjectWindow = ProjectWindow(),
    val complete: Boolean = false,
    val daily: List<TrendDay> = emptyList(),
)

private fun malformed(): Nothing = throw IOException("Relay 明细页与索引不一致")
private fun day(value: String?): LocalDate? = value?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private suspend fun Hub.fixed(source: RelaySource, period: RelayPeriod, allowTitles: Boolean, selectedDay: LocalDate?): SourcePeriod? {
    val parameters = arrayOf("deviceId" to source.id, "daily" to "1")
    val root = "/api/fixed-ranges"
    val index = relayJson<FixedIndex>(relayPath(root, *parameters), maxBytes = 2 * 1024 * 1024)
    if (index.revision.isBlank() || index.revision.length > 160 ||
        source.fixedRevision?.let { it != index.revision } == true) malformed()
    val today = day(source.day) ?: index.ranges.keys.mapNotNull(::day).maxOrNull()
        ?: index.ranges["last7"]?.end?.let(::day) ?: return null
    val (start, end) = if (period == RelayPeriod.DAY) {
        val chosen = selectedDay?.takeIf { it in today.minusDays(30)..today } ?: return null
        chosen to chosen
    } else period.dates(today)
    val legacy = index.ranges[period.wireName]?.takeIf { it.start == start.toString() && it.end == end.toString() }
    val names = if (legacy != null) listOf(period.wireName)
        else generateSequence(start) { if (it < end) it.plusDays(1) else null }.map(LocalDate::toString).toList()
    val maxPages = if (legacy == null) 64 else 32
    if (index.ranges.values.any { it.firstPage !in 0..maxPages || it.pageCount !in 0..(maxPages - it.firstPage) }) malformed()
    val totalPages = index.totalPages ?: (index.ranges.values.maxOfOrNull { it.firstPage + it.pageCount } ?: 0)
    if (totalPages !in 0..maxPages || names.any { it !in index.ranges }) return null
    val seen = mutableSetOf<Int>()
    val results = names.map { name ->
        val slice = index.ranges.getValue(name)
        if (legacy == null && (slice.start != name || slice.end != name)) malformed()
        if (slice.firstPage !in 0..totalPages || slice.pageCount !in 0..(totalPages - slice.firstPage) ||
            slice.sessions < 0 || slice.projects < 0) malformed()
        val sessions = mutableMapOf<String, SessionUsage>()
        val projects = mutableMapOf<String, ProjectUsage>()
        for (page in slice.firstPage until slice.firstPage + slice.pageCount) {
            if (!seen.add(page)) malformed()
            val rows = relayJson<DetailPage>(relayPath(root, *parameters, "revision" to index.revision,
                "page" to page.toString()), maxBytes = 1024 * 1024).rows
            for (row in rows) {
                if (row.size != 4 || row[0].string() != name) malformed()
                val key = row[2].string()?.takeIf { it.isNotEmpty() } ?: malformed()
                val data = row[3] as? JsonObject ?: malformed()
                when (row[1].string()) {
                    "sessions" -> {
                        val item = data.session(key, listOf(source.key)) ?: malformed()
                        if (sessions.put(key, if (allowTitles) item else item.copy(title = null)) != null) malformed()
                    }
                    "projects" -> {
                        val item = projectUsage(key, data)
                        if (projects.put(key, item) != null) malformed()
                    }
                    else -> malformed()
                }
            }
        }
        if (sessions.size != slice.sessions || projects.size != slice.projects) malformed()
        val totals = slice.totals.toPeriod()
        SourcePeriod(listOf(totals), SessionWindow(sessions.values.toList(), supported = true),
            ProjectWindow(projects.values.toList(), incomplete = source.projectsEnabled == false), complete = true,
            daily = if (legacy == null) listOf(TrendDay(name, totals.tokens, totals.costUsd, totals.tools, totals.models)) else emptyList())
    }
    return SourcePeriod(
        results.flatMap { it.totals }, mergeSessionWindows(results.map { it.sessions }),
        mergeProjectWindows(results.map { it.projects }), complete = true, daily = results.flatMap { it.daily },
    )
}

private suspend fun Hub.projectPages(source: RelaySource): ProjectWindow? {
    val revision = source.projectRevision ?: return null
    val params = arrayOf("deviceId" to source.id)
    val root = "/api/all-time-projects"
    val index = relayJson<ProjectIndex>(relayPath(root, *params), maxBytes = 64 * 1024)
    if (index.revision != revision || !revision.matches(Regex("[0-9a-f]{64}")) || index.pageCount !in 1..32) malformed()
    val rows = (0 until index.pageCount).flatMap { page ->
        relayJson<DetailPage>(relayPath(root, *params, "revision" to revision, "page" to page.toString()),
            maxBytes = 1024 * 1024).rows
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(JsonArray(rows).toString().encodeToByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    if (digest != revision) malformed()
    val ids = mutableSetOf<String>()
    val projects = rows.map { row ->
        if (row.size != 2) malformed()
        val key = row[0].string()?.takeIf { ids.add(it) } ?: malformed()
        projectUsage(key, row[1] as? JsonObject ?: malformed())
    }
    return ProjectWindow(projects)
}

private suspend fun <T> optionalPeriod(read: suspend () -> T): T? = try {
    read()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: HubException) {
    if (error.status in setOf(404, 405, 501)) null else throw error
}

suspend fun Hub.relayPeriod(snapshot: Snapshot, device: String?, period: RelayPeriod, allowTitles: Boolean,
    selectedDay: LocalDate? = null): RelayPeriodData {
    val analytics = snapshot.analytics
    val sources = snapshot.relay?.sources.orEmpty().filter { device == null || it.key == device }
    val name = period.wireName
    fun currentSession(key: String?) = (if (key == null) analytics?.sessions?.get(name)
        else analytics?.deviceSessions?.get(key)?.get(name)) ?: SessionWindow()
    fun currentProject(key: String?) = (if (key == null) analytics?.projects?.get(name)
        else analytics?.deviceProjects?.get(key)?.get(name)) ?: ProjectWindow()
    var received = 0
    var deviceHistory: Map<String, List<TrendDay>>? = null
    val collected = sources.map { source ->
        val existingSessions = currentSession(source.key)
        val existingProjects = currentProject(source.key)
        if (period == RelayPeriod.ALL_TIME) {
            val full = optionalPeriod { projectPages(source) }
            if (full != null) received++
            SourcePeriod(projects = full ?: existingProjects,
                complete = full != null || (!existingProjects.incomplete && source.projectsEnabled != false))
        } else {
            val full = optionalPeriod { fixed(source, period, allowTitles, selectedDay) }
            if (full != null) {
                received++
                full
            } else {
                val collector = snapshot.collectors.firstOrNull { it.key == source.key }
                val daily = if (period == RelayPeriod.TODAY || period == RelayPeriod.MONTH) emptyList()
                    else {
                        val history = deviceHistory ?: optionalPeriod { deviceHistories(sources.map { it.key }) }
                            .orEmpty().also { deviceHistory = it }
                        val rows = history[source.key].orEmpty()
                        val today = day(source.day) ?: rows.lastOrNull()?.date?.let(::day)
                        when {
                            period == RelayPeriod.DAY -> rows.filter { it.date == selectedDay?.toString() }
                            today == null -> emptyList()
                            else -> {
                                val (start, end) = period.dates(today)
                                rows.filter { row -> day(row.date)?.let { it in start..end } == true }
                            }
                        }
                    }
                val totals = when (period) {
                    RelayPeriod.TODAY -> listOfNotNull(collector?.today)
                    RelayPeriod.MONTH -> listOfNotNull(collector?.month)
                    else -> daily.map { Period(tokens = it.tokens, costUsd = it.costUsd, tools = it.tools, models = it.models) }
                }
                SourcePeriod(totals, existingSessions, existingProjects,
                    complete = existingSessions.supported && existingSessions.omitted == 0 &&
                        !existingProjects.incomplete || source.hasUse == false, daily = daily)
            }
        }
    }
    val complete = collected.count { it.complete }
    val combined = collected.any { it.totals.isNotEmpty() || it.sessions.supported || it.projects.rows.isNotEmpty() }
    val authoritative = when (period) {
        RelayPeriod.TODAY -> if (device == null) snapshot.today else snapshot.collectors.firstOrNull { it.key == device }?.today
        RelayPeriod.MONTH -> if (device == null) snapshot.month else snapshot.collectors.firstOrNull { it.key == device }?.month
        RelayPeriod.ALL_TIME -> if (device == null) snapshot.allTime else snapshot.collectors.firstOrNull { it.key == device }?.allTime
        else -> null
    }
    val totals = authoritative ?: collected.flatMap { it.totals }.takeIf { it.isNotEmpty() }?.let(::mergeRelayTotals)
    val sessions = if (received == 0 && currentSession(device).supported) currentSession(device)
        else mergeSessionWindows(collected.map { it.sessions })
    val projects = if (received == 0 && currentProject(device).rows.isNotEmpty()) currentProject(device)
        else mergeProjectWindows(collected.map { it.projects })
    return RelayPeriodData(totals, sessions, projects.copy(
        incomplete = projects.incomplete || combined && complete < sources.size,
    ), complete, sources.size, received, collected.flatMap { it.daily }.groupBy(TrendDay::date).entries.sortedBy { it.key }.map { (date, rows) ->
        TrendDay(date, rows.map { it.tokens }.sumLong(), rows.map { it.costUsd }.sumCost(),
            mergeBreakdowns(rows.flatMap { it.tools }), mergeBreakdowns(rows.flatMap { it.models }),
            rows.map { it.activeTimeMs }.sumLong())
    })
}

private fun List<Long?>.sumLong(): Long? = if (any { it == null }) null else
    runCatching { filterNotNull().fold(0L, Math::addExact) }.getOrNull()
private fun List<Double?>.sumCost(): Double? = if (any { it == null }) null else filterNotNull().sum().takeIf(Double::isFinite)

internal fun mergeBreakdowns(entries: List<UsageEntry>): List<UsageEntry> =
    entries.groupBy(UsageEntry::key).values.mapNotNull { rows ->
        val tokens = rows.map { it.tokens }.sumLong() ?: return@mapNotNull null
        rows.first().copy(tokens = tokens, costUsd = rows.map { it.costUsd }.sumCost())
    }.sortedByDescending(UsageEntry::tokens)

private fun mergeRelayTotals(rows: List<Period>): Period = Period(
    tokens = rows.map { it.tokens }.sumLong(), costUsd = rows.map { it.costUsd }.sumCost(),
    unpricedTokens = rows.map { it.unpricedTokens }.sumLong(), input = rows.map { it.input }.sumLong(),
    cacheRead = rows.map { it.cacheRead }.sumLong(), cacheWrite = rows.map { it.cacheWrite }.sumLong(),
    output = rows.map { it.output }.sumLong(), unclassified = rows.map { it.unclassified }.sumLong(),
    tools = mergeBreakdowns(rows.flatMap { it.tools }), models = mergeBreakdowns(rows.flatMap { it.models }),
    toolModels = rows.flatMap { it.toolModels.entries }.groupBy({ it.key }, { it.value })
        .mapValues { (_, entries) -> mergeBreakdowns(entries.flatten()) },
)

private fun mergeSessionWindows(windows: List<SessionWindow>) = SessionWindow(
    rows = windows.flatMap { it.rows }.groupBy(SessionUsage::key).values.map(::mergeSessionRows),
    omitted = windows.sumOf { it.omitted.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
    supported = windows.any { it.supported },
)

private fun mergeSessionRows(rows: List<SessionUsage>): SessionUsage {
    val latest = rows.maxBy { it.lastUsedAt.orEmpty() }
    val latestLive = rows.maxBy { it.activityAt.orEmpty() }
    val context = rows.filter { it.contextLimit != null }.maxByOrNull { it.lastUsedAt.orEmpty() }
    return latest.copy(tokens = rows.map { it.tokens }.sumLong(), costUsd = rows.map { it.costUsd }.sumCost(),
        unpricedTokens = rows.map { it.unpricedTokens }.sumLong(), input = rows.map { it.input }.sumLong(),
        output = rows.map { it.output }.sumLong(), cacheRead = rows.map { it.cacheRead }.sumLong(),
        cacheWrite = rows.map { it.cacheWrite }.sumLong(), reasoning = rows.map { it.reasoning }.sumLong(),
        timedOutput = rows.map { it.timedOutput }.sumLong(), timedDurationMs = rows.map { it.timedDurationMs }.sumLong(),
        context = context?.context, contextLimit = context?.contextLimit,
        deviceKeys = rows.flatMap { it.deviceKeys }.distinct(),
        models = mergeBreakdowns(rows.flatMap { it.models }),
        startedAt = rows.mapNotNull { it.startedAt }.minOrNull(),
        archived = rows.all { it.archived }, activity = latestLive.activity, activityAt = latestLive.activityAt,
        messageCount = rows.map { it.messageCount }.sumLong(),
        modelComponents = rows.flatMap { it.modelComponents.entries }.groupBy({ it.key }, { it.value })
            .mapNotNull { (model, measurements) ->
                val observed = measurements.map { it.observed }.sumLong() ?: return@mapNotNull null
                model to ModelTokenComponents(observed, measurements.map { it.input }.sumLong(),
                    measurements.map { it.cacheRead }.sumLong(), measurements.map { it.cacheWrite }.sumLong(),
                    measurements.map { it.output }.sumLong())
            }.toMap(),
    )
}

private fun mergeProjectWindows(windows: List<ProjectWindow>) = ProjectWindow(
    windows.flatMap { it.rows }.groupBy(ProjectUsage::key).values.map { rows ->
        rows.first().copy(tokens = rows.map { it.tokens }.sumLong(), costUsd = rows.map { it.costUsd }.sumCost(),
            tools = mergeBreakdowns(rows.flatMap { it.tools }), models = mergeBreakdowns(rows.flatMap { it.models }))
    }.sortedByDescending { it.tokens ?: -1 }, incomplete = windows.any { it.incomplete },
)

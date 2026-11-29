package io.github.jerryskywalker.tmcomp.core

import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.Serializable

@Serializable
data class SessionUsage(
    val key: String,
    val tool: String,
    val sessionId: String,
    @kotlinx.serialization.Transient val title: String? = null,
    val project: String? = null,
    val tokens: Long? = null,
    val costUsd: Double? = null,
    val unpricedTokens: Long? = null,
    val input: Long? = null,
    val cacheRead: Long? = null,
    val cacheWrite: Long? = null,
    val output: Long? = null,
    val reasoning: Long? = null,
    val context: Long? = null,
    val contextLimit: Long? = null,
    val startedAt: String? = null,
    val lastUsedAt: String? = null,
    val models: List<UsageEntry> = emptyList(),
    val latestModel: String? = null,
    val reasoningEffort: String? = null,
    val timedOutput: Long? = null,
    val timedDurationMs: Long? = null,
    val deviceKeys: List<String> = emptyList(),
    val nativeSessionId: String? = null,
    val threadId: String? = null,
    val parentSessionId: String? = null,
    val parentClient: String? = null,
    val kind: String? = null,
    val turnEnded: Boolean? = null,
    val waitingForInput: Boolean? = null,
    val activity: String? = null,
    val activityAt: String? = null,
    val archived: Boolean = false,
    val coverage: String? = null,
    val messageCount: Long? = null,
    val modelComponents: Map<String, ModelTokenComponents> = emptyMap(),
    val promptCache: PromptCacheReading? = null,
)

@Serializable
data class ModelTokenComponents(
    val observed: Long, val input: Long?, val cacheRead: Long?, val cacheWrite: Long?, val output: Long?,
)

@Serializable
data class PromptCacheReading(val observedAt: String, val ttlSeconds: Long) {
    fun expiresAt(now: Instant): Instant? {
        val observed = runCatching { Instant.parse(observedAt) }.getOrNull() ?: return null
        return observed.plusSeconds(ttlSeconds).takeIf { observed <= now && it > now }
    }
}

@Serializable
data class SessionWindow(
    val rows: List<SessionUsage> = emptyList(),
    val omitted: Int = 0,
    val supported: Boolean = false,
)

@Serializable
data class ProjectUsage(
    val key: String,
    val label: String,
    val tokens: Long? = null,
    val costUsd: Double? = null,
    val tools: List<UsageEntry> = emptyList(),
    val models: List<UsageEntry> = emptyList(),
)

@Serializable
data class ProjectWindow(val rows: List<ProjectUsage> = emptyList(), val incomplete: Boolean = false)

@Serializable
data class CalendarHistory(
    val compact: List<TrendDay> = emptyList(),
    val lifetimeComplete: Boolean = false,
    val retrievedAt: String? = null,
) {
    fun merged(recent: List<TrendDay>): Map<String, TrendDay> =
        (compact + recent.filter { it.tokens != null || it.costUsd != null }).associateBy { it.date }
}

@Serializable
data class UsageAnalytics(
    val calendar: CalendarHistory = CalendarHistory(),
    val sessions: Map<String, SessionWindow> = emptyMap(),
    val deviceSessions: Map<String, Map<String, SessionWindow>> = emptyMap(),
    val projects: Map<String, ProjectWindow> = emptyMap(),
    val deviceProjects: Map<String, Map<String, ProjectWindow>> = emptyMap(),
    val deviceDaily: Map<String, List<TrendDay>> = emptyMap(),
    val monthly: List<TrendDay> = emptyList(),
    val historySummary: HistorySummary? = null,
)

@Serializable
data class HistorySummary(val tokens: Long?, val cost: Double?, val activeDays: Long?, val activeTimeMs: Long?,
    val complete: Boolean)

data class ActivityCounts(val active: Int, val currentStreak: Int, val longestStreak: Int, val known: Int)

fun calendarCounts(days: List<TrendDay>, through: LocalDate): ActivityCounts {
    val ordered = days.mapNotNull { row ->
        val date = runCatching { LocalDate.parse(row.date) }.getOrNull()
        date?.takeIf { it <= through }?.let { it to row.tokens }
    }.toMap().toSortedMap()
    val active = ordered.filterValues { it != null && it > 0 }.keys
    var longest = 0
    var run = 0
    var previous: LocalDate? = null
    for (date in active) {
        run = if (previous?.plusDays(1) == date) run + 1 else 1
        longest = maxOf(longest, run)
        previous = date
    }
    var cursor = if (through in active) through else through.minusDays(1)
    var current = 0
    while (cursor in active) {
        current++
        cursor = cursor.minusDays(1)
    }
    return ActivityCounts(active.size, current, longest, ordered.values.count { it != null })
}

enum class SessionState(val label: String) {
    RUNNING("运行中"), WAITING("等待输入"), IDLE("空闲"), COMPLETE("回合完成"),
    ESTIMATED("可能运行中"), UNKNOWN("状态未知"),
}

fun SessionUsage.sessionState(now: Instant): SessionState {
    if (archived) return SessionState.IDLE
    fun fresh(value: String?, seconds: Long): Boolean {
        val instant = value?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return false
        return instant <= now && !instant.isBefore(now.minusSeconds(seconds))
    }
    if (fresh(activityAt, 30)) {
        when (activity) {
            "running" -> return SessionState.RUNNING
            "waiting" -> return SessionState.WAITING
            "idle" -> return SessionState.IDLE
        }
    }
    if (turnEnded == true) return SessionState.COMPLETE
    if (!fresh(lastUsedAt, 600)) return SessionState.UNKNOWN
    return when {
        waitingForInput == true -> SessionState.WAITING
        turnEnded == false -> SessionState.RUNNING
        else -> SessionState.ESTIMATED
    }
}

data class SessionGroup(val members: List<SessionUsage>) {
    val first get() = members.first()
    val tokens: Long?
        get() = members.mapNotNull { it.tokens }.takeIf { it.isNotEmpty() && it.size == members.size }
            ?.fold(0L) { sum, value -> if (Long.MAX_VALUE - sum < value) Long.MAX_VALUE else sum + value }
    val costUsd: Double?
        get() = members.mapNotNull { it.costUsd }.takeIf { it.isNotEmpty() && it.size == members.size }
            ?.sum()?.takeIf { it.isFinite() }
}

fun groupSessions(rows: List<SessionUsage>): List<SessionGroup> {
    val unique = rows.distinctBy { it.key }
    val parents = IntArray(unique.size) { it }
    fun root(index: Int): Int {
        var here = index
        while (parents[here] != here) {
            parents[here] = parents[parents[here]]
            here = parents[here]
        }
        return here
    }

    val accounting = unique.withIndex().associate { it.value.key to it.index }
    val byNative = mutableMapOf<Pair<String, String>, Int>()
    val byThread = mutableMapOf<String, Int>()
    unique.forEachIndexed { index, row ->
        val continuation = row.nativeSessionId?.let { byNative.putIfAbsent(row.tool to it, index) }
        val thread = row.threadId?.let { byThread.putIfAbsent(it, index) }
        val parent = row.parentSessionId?.let { accounting[(row.parentClient ?: row.tool) + ":" + it] }
        listOfNotNull(continuation, thread, parent).forEach { target -> parents[root(index)] = root(target) }
    }
    return unique.withIndex().groupBy({ root(it.index) }, { it.value }).values.map { members ->
        SessionGroup(members.sortedWith(compareBy<SessionUsage> { it.parentSessionId != null }
            .thenByDescending { it.lastUsedAt.orEmpty() }))
    }.sortedByDescending { group -> group.members.maxOf { it.lastUsedAt.orEmpty() } }
}

@Serializable
data class ToolHealth(
    val id: String,
    val status: String? = null,
    val collection: String? = null,
    val source: String? = null,
    val lastSuccessAt: String? = null,
    val diagnostics: List<String> = emptyList(),
)

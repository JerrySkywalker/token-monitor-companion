package io.github.jerryskywalker.tmcomp.core

import java.net.URLEncoder
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class RelaySource(
    val key: String,
    val id: String,
    val label: String,
    val day: String? = null,
    val fixedRevision: String? = null,
    val projectRevision: String? = null,
    val projectsEnabled: Boolean? = null,
    val historyAvailable: Boolean? = null,
    val uploadIntervalMs: Long? = null,
    val hasUse: Boolean? = null,
    val timeZone: String? = null,
    val trackedClients: List<String> = emptyList(),
)

@Serializable
data class RelayCatalog(
    val sources: List<RelaySource> = emptyList(),
    val revisions: Map<String, Int> = emptyMap(),
    val historyRevision: String? = null,
    val deviceHistoryRevision: String? = null,
)

enum class RelaySetting(val label: String, internal val path: String) {
    MODEL_ALIASES("模型别名", "modelAliases"),
    CUSTOM_PRICING("自定义价格", "customPricing"),
    ACCOUNT_PRESENTATION("账号呈现", "limitAccountPresentation"),
}

enum class RelayExtension(val label: String, internal val path: String, internal val size: Int = 1024 * 1024) {
    REPORTS("分析报告", "/api/reports"),
    ACCOUNT_POOL("Antigravity 账号池", "/api/antigravity-manager"),
    APPROVALS("待审批", "/api/approval-alerts", 128 * 1024),
    REPORT_CONFIG("报告计划", "/api/reports/config"),
    REPORT_INTEGRATIONS("推送状态", "/api/reports/integrations"),
    DELIVERY_HISTORY("推送记录", "/api/integrations/openclaw/history"),
}

enum class RelayQuery(val label: String, internal val path: String) {
    USAGE("用量分布", "usage"),
    SESSIONS("会话清单", "sessions"),
    SESSION_DETAIL("逐轮信息", "session-detail"),
    HISTORY("保留的历史", "history"),
    DEVICES("采集诊断", "devices"),
    LIMITS("余额与额度", "limits"),
    SUBSCRIPTIONS("订阅与预测", "subscriptions"),
    LIVE_RATE("实时速率", "live-rate"),
    SERVICE_STATUS("服务状态", "service-status"),
}

@Serializable
data class RelayBuild(
    val coreRevision: Long? = null,
    val runtimeRevision: Long? = null,
    val coreBuildId: String? = null,
    val runtimeBuildId: String? = null,
)

@Serializable
data class RelayHealth(
    val runtime: String? = null,
    val deployment: String? = null,
    val version: Int? = null,
    val hubBuild: RelayBuild? = null,
    val deviceCount: Int? = null,
    val secretRequired: Boolean? = null,
    val now: String? = null,
)

@Serializable
data class RelayTitleCapability(val enabled: Boolean = false)

@Serializable
data class RelayContentCapability(
    val sessionTitles: RelayTitleCapability = RelayTitleCapability(),
    val sharedSettings: Boolean = false,
)

@Serializable
data class RelaySharedSetting(
    val revision: Int = 0,
    val updatedAt: String? = null,
    val value: JsonElement? = null,
)

@Serializable
data class RelayConversationMessage(
    val id: String,
    val role: String,
    val text: String,
    val timestamp: String? = null,
    val kind: String? = null,
    val continued: Boolean = false,
)

@Serializable
data class RelayConversationPage(
    val messages: List<RelayConversationMessage> = emptyList(),
    val revision: String? = null,
    val nextCursor: String? = null,
    val incomplete: Boolean = false,
    val error: String? = null,
)

internal suspend inline fun <reified T> Hub.relayJson(path: String, timeout: Int = 8_000, maxBytes: Int): T =
    readRelay(path, timeout, maxBytes) {
        try { wireJson.decodeFromString<T>(it) }
        catch (_: IllegalArgumentException) { throw java.io.IOException("无法读取 Relay 数据格式") }
    }

internal fun relayPath(path: String, vararg parameters: Pair<String, String?>): String {
    val query = parameters.mapNotNull { (key, value) ->
        value?.let { "$key=${URLEncoder.encode(it, Charsets.UTF_8.name())}" }
    }
    return if (query.isEmpty()) path else "$path?${query.joinToString("&")}"
}

/** Only fixed endpoint names are accepted. Responses never supply a URL to follow. */
suspend fun Hub.relayHealth(): RelayHealth = relayJson("/api/health", maxBytes = 64 * 1024)
suspend fun Hub.relayContent(): RelayContentCapability = relayJson("/api/sync/content", maxBytes = 64 * 1024)
suspend fun Hub.relaySetting(setting: RelaySetting): RelaySharedSetting =
    relayJson("/api/sync/settings/${setting.path}", maxBytes = 2 * 1024 * 1024)

suspend fun Hub.relayExtension(kind: RelayExtension): JsonObject = relayJson(kind.path, maxBytes = kind.size)
suspend fun Hub.relayReport(granularity: String, periodKey: String): JsonObject {
    require(granularity in setOf("daily", "weekly", "monthly"))
    require(periodKey.matches(Regex("[0-9A-Za-z-]{1,32}")))
    return relayJson("/api/reports/$granularity/$periodKey?format=both", maxBytes = 2 * 1024 * 1024)
}

suspend fun Hub.relayQuery(
    kind: RelayQuery, deviceId: String? = null, client: String? = null, sessionId: String? = null,
    cursor: String? = null,
): JsonObject {
    require(kind != RelayQuery.SESSION_DETAIL || (client != null && sessionId != null))
    val path = relayPath("/api/query/${kind.path}", "deviceId" to deviceId, "client" to client,
        "sessionId" to sessionId, "includeConversation" to "false".takeIf { kind == RelayQuery.SESSION_DETAIL },
        "includeHistory" to "true".takeIf { kind == RelayQuery.LIMITS },
        "includeDiagnostics" to "true".takeIf { kind == RelayQuery.DEVICES }, "cursor" to cursor)
    return relayJson(path, maxBytes = 2 * 1024 * 1024)
}

suspend fun Hub.relayConversationAvailable(): Boolean =
    relayJson<RelayConversationPage>("/api/session-conversations", maxBytes = 64 * 1024).error == "invalid_request"

suspend fun Hub.relayConversation(deviceId: String, sessionKey: String, cursor: String? = null): RelayConversationPage {
    require(sessionKey.substringBefore(':') in setOf("codex", "antigravity"))
    require(deviceId.length in 1..256 && sessionKey.length in 1..640 && (cursor?.length ?: 0) <= 1024)
    return relayJson<RelayConversationPage>(relayPath("/api/session-conversations", "deviceId" to deviceId,
        "key" to sessionKey, "cursor" to cursor), timeout = 17_000, maxBytes = 384 * 1024).also { page ->
        if (page.error == null && (page.revision.isNullOrBlank() || page.messages.size > 40 ||
                page.messages.any { it.text.length > 12_000 } || (page.nextCursor?.length ?: 0) > 1024)) {
            throw java.io.IOException("对话分页格式无效")
        }
    }
}

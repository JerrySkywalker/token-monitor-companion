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

enum class RelaySetting(val label: String, val path: String) {
    MODEL_ALIASES("模型别名", "modelAliases"),
    CUSTOM_PRICING("自定义价格", "customPricing"),
    ACCOUNT_PRESENTATION("账号呈现", "limitAccountPresentation"),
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

package io.github.jerryskywalker.tmcomp.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal data class RelayLoad<T>(val data: T? = null, val loading: Boolean = true, val error: String? = null, val unsupported: Boolean = false)

internal fun relayError(failure: Exception): String = when ((failure as? HubException)?.status) {
    401, 403 -> "Relay 未授权此项读取"
    404, 405, 501 -> "当前 Relay 未提供此功能"
    409 -> "明细修订已更新，请刷新"
    429 -> "Relay 正限制请求频率，请稍后再试"
    else -> "Relay 暂不可用，请检查连接"
}

@Composable
internal fun <T> relayLoad(vararg keys: Any?, load: suspend () -> T): RelayLoad<T> {
    val state by produceState(RelayLoad<T>(), *keys) {
        value = RelayLoad()
        try { value = RelayLoad(data = load(), loading = false) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            value = RelayLoad(loading = false, error = relayError(failure),
                unsupported = (failure as? HubException)?.status in setOf(404, 405, 501))
        }
    }
    return state
}

@Composable
internal fun RelayPeriodTabs(period: RelayPeriod, values: List<RelayPeriod>, select: (RelayPeriod) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { value -> FilterChip(period == value, { select(value) }, { Text(value.label) }) }
    }
}

@Composable
internal fun relayPeriodView(hub: Hub?, snapshot: Snapshot?, device: String?, period: RelayPeriod,
    selectedDay: java.time.LocalDate? = null): RelayLoad<RelayPeriodData> {
    val catalog = snapshot?.relay
    val selectedSources = catalog?.sources.orEmpty().filter { device == null || it.key == device }
    val revisions = selectedSources.map { listOf(it.key, it.fixedRevision, it.projectRevision, it.day) }
    val published = revisions.any { it[1] != null || it[2] != null }
    if (hub == null || snapshot == null || selectedSources.isEmpty()) return RelayLoad(loading = false)
    // Optionally supported legacy Hubs can have an index without an advertised revision.
    val key = if (published) revisions else listOf(revisions, catalog?.deviceHistoryRevision)
    var result by remember(hub, device, period, selectedDay) { mutableStateOf(RelayLoad<RelayPeriodData>()) }
    LaunchedEffect(hub, device, period, key, selectedDay) {
        val cached = result.data
        result = RelayLoad(data = cached)
        try {
            val permit = try { hub.relayContent().sessionTitles.enabled }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            result = RelayLoad(hub.relayPeriod(snapshot, device, period, allowTitles = permit, selectedDay = selectedDay), loading = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            result = RelayLoad(data = cached, loading = false, error = relayError(failure))
        }
    }
    // Inline usage remains owned by the current snapshot when no paged records were read.
    return result
}

@Composable
internal fun RelayCoverage(result: RelayLoad<RelayPeriodData>) {
    if (result.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    result.error?.let { Text(if (result.data == null) it else "$it · 正在显示缓存", style = MaterialTheme.typography.labelMedium) }
    result.data?.let { data ->
        if (data.sourceCount > 0) Text("明细来源 ${data.completeSources} / ${data.sourceCount}",
            style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun RelayServerDetails(hub: Hub, snapshot: Snapshot?, publicStats: Boolean, onProfiles: () -> Unit, onExtras: () -> Unit) {
    var reload by rememberSaveable { mutableIntStateOf(0) }
    val health = relayLoad(hub, reload) { hub.relayHealth() }
    val content = if (publicStats) null else relayLoad(hub, reload) { hub.relayContent() }
    SettingsHeading("Relay 能力")
    SettingsGroup {
        val info = health.data
        val runtime = when (info?.runtime) {
            "node-hub" -> when (info.deployment) { "app" -> "桌面主机"; "standalone" -> "独立 Node Hub"; else -> "Node Hub" }
            "cloudflare-worker" -> "Cloudflare Worker"
            else -> "未识别"
        }
        SettingRow("部署类型", runtime)
        SettingRow("访问方式", if (publicStats) "公开聚合" else "私有统计")
        info?.let {
            SettingRow("Hub 存储版本", it.version?.toString() ?: "—")
            SettingRow("设备数", it.deviceCount?.toString() ?: "—")
            it.now?.let { at -> SettingRow("服务时间", displayClock(at)) }
            it.hubBuild?.let { build ->
                SettingRow("聚合构建", listOfNotNull(build.coreRevision?.toString(), build.coreBuildId).joinToString(" · "))
                SettingRow("运行时构建", listOfNotNull(build.runtimeRevision?.toString(), build.runtimeBuildId).joinToString(" · "))
            }
        }
        if (health.loading) SettingRow("正在读取部署信息")
        health.error?.let { SettingRow("部署信息", it) }
        content?.data?.let {
            SettingRow("会话标题", if (it.sessionTitles.enabled) "允许已授权来源共享" else "未开启")
            SettingRow("共享设置", if (it.sharedSettings) "可用" else "不可用")
        }
        snapshot?.relay?.let { catalog ->
            SettingRow("日级明细", "${catalog.sources.count { it.fixedRevision != null }} 台设备已发布")
            SettingRow("全历史项目分页", "${catalog.sources.count { it.projectRevision != null }} 台设备已发布")
        }
        SettingRow("刷新能力", onClick = { reload++ })
        SettingRow("Hub 配置管理", onClick = onProfiles)
        if (!publicStats) SettingRow("共享设置与扩展", "按 Relay 功能读取", onClick = onExtras)
    }
}

internal enum class ExtraPage(val label: String) { SETTINGS("共享设置"), FORK("AoXIUy 扩展"), QUERIES("增强查询") }

@Composable
internal fun RelayExtras(hub: Hub, catalog: RelayCatalog?) {
    var page by rememberSaveable { mutableStateOf(ExtraPage.SETTINGS) }
    var setting by rememberSaveable { mutableStateOf<RelaySetting?>(null) }
    var extension by rememberSaveable { mutableStateOf<RelayExtension?>(null) }
    var query by rememberSaveable { mutableStateOf<RelayQuery?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ExtraPage.entries.forEach { tab -> FilterChip(page == tab, { page = tab }, { Text(tab.label) }) }
    }
    when (page) {
        ExtraPage.SETTINGS -> {
            SettingsGroup { RelaySetting.entries.forEach { item -> SettingRow(item.label, onClick = { setting = item }) } }
            setting?.let { item ->
                val revision = catalog?.revisions?.entries?.firstOrNull { (name, _) ->
                    when (item) {
                        RelaySetting.MODEL_ALIASES -> name == "modelAliases"
                        RelaySetting.CUSTOM_PRICING -> name == "customPricing"
                        RelaySetting.ACCOUNT_PRESENTATION -> name == "limitAccountPresentation"
                    }
                }?.value
                val model = relayLoad(hub, item, revision) { hub.relaySetting(item) }
                SettingsHeading(item.label)
                RelaySettingResult(model) { data ->
                    val value = data.value
                    if (data.revision == 0 || value == null || value == JsonNull) Text("Hub 尚未设置此项")
                    else {
                        LedgerLine("修订", data.revision.toString())
                        data.updatedAt?.let { LedgerLine("更新时间", displayClock(it)) }
                        RelayDocument(value)
                    }
                }
            }
        }
        ExtraPage.FORK -> {
            SettingsGroup { RelayExtension.entries.forEach { item -> SettingRow(item.label, onClick = { extension = item }) } }
            extension?.let { item -> key(hub, item) { RelayExtensionSection(hub, item) } }
        }
        ExtraPage.QUERIES -> {
            SettingsGroup {
                RelayQuery.entries.filterNot { it == RelayQuery.SESSION_DETAIL }.forEach { item ->
                    SettingRow(item.label, onClick = { query = item })
                }
            }
            query?.let { item ->
                SettingsHeading(item.label)
                RelayResult(relayLoad(hub, item) { hub.relayQuery(item) }) { RelayDocument(it) }
            }
        }
    }
}

@Composable
internal fun RelayResult(result: RelayLoad<JsonObject>, render: @Composable (JsonObject) -> Unit) {
    if (result.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    result.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    result.data?.let { data ->
        if ((data["ok"] as? JsonPrimitive)?.booleanOrNull == false) Text("该项数据当前不可用")
        else render(data)
    }
}

@Composable
private fun RelaySettingResult(result: RelayLoad<RelaySharedSetting>, render: @Composable (RelaySharedSetting) -> Unit) {
    if (result.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    result.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    result.data?.let { render(it) }
}

@Composable
private fun RelayExtensionSection(hub: Hub, kind: RelayExtension) {
    var reload by remember { mutableIntStateOf(0) }
    val result = relayLoad(hub, kind, reload) { hub.relayExtension(kind) }
    SettingsHeading(kind.label)
    TextButton({ reload++ }) { Text("刷新此项") }
    RelayResult(result) { data ->
        when (kind) {
            RelayExtension.REPORTS -> RelayReports(hub, data)
            RelayExtension.ACCOUNT_POOL -> RelayAccountPool(data)
            RelayExtension.APPROVALS -> RelayApprovals(data)
            else -> RelayDocument(data)
        }
    }
}

@Composable
private fun RelayApprovals(data: JsonObject) {
    val seconds by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            kotlinx.coroutines.delay(10_000)
        }
    }
    val alerts = data.objects("alerts").filter { ((it["expiresAt"] as? JsonPrimitive)?.longOrNull ?: 0) > seconds }
    if (alerts.isEmpty()) Text("没有待审批事项")
    alerts.forEach { item ->
        SettingsGroup {
            SettingRow(item.text("tool") ?: "待审批事项", item.text("deviceName"))
            item.text("description")?.takeIf { it.isNotBlank() }?.let { LedgerLine("描述", it) }
            item.text("command")?.takeIf { it.isNotBlank() }?.let { LedgerLine("待确认操作", it) }
            (item["expiresAt"] as? JsonPrimitive)?.longOrNull?.let { expiry ->
                LedgerLine("剩余有效时间", "${(expiry - seconds) / 1_000} 秒")
            }
        }
    }
}

private fun JsonObject.objects(field: String): List<JsonObject> =
    (this[field] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

@Composable
private fun RelayAccountPool(data: JsonObject) {
    val devices = data.objects("devices")
    if (devices.isEmpty()) Text("暂无账号池快照")
    for (device in devices) {
        SettingsHeading(device.text("hostname") ?: "来源设备")
        device.text("updatedAt")?.let { LedgerLine("更新时间", displayClock(it)) }
        for (account in device.objects("accounts")) {
            var open by remember(device.text("deviceId"), account.text("id")) { mutableStateOf(false) }
            val tier = account.text("subscriptionTier")
            val disabled = (account["disabled"] as? JsonPrimitive)?.booleanOrNull == true
            val title = account.text("name")?.takeIf { it.isNotBlank() } ?: "账号"
            SettingsGroup {
                SettingRow(title, tier, value = if (disabled) "已停用" else null, onClick = { open = !open })
                if (open) {
                    val quota = account["quota"] as? JsonObject
                    if (quota == null) LedgerLine("额度", "未上报")
                    for (group in quota?.objects("groups").orEmpty()) {
                        SettingsHeading(group.text("displayName") ?: "额度组")
                        val buckets = group.objects("buckets")
                        val shortExhausted = buckets.any { bucket ->
                            bucket.text("window").orEmpty().lowercase() in setOf("5h", "session", "5-hour") &&
                                fraction(bucket) == 0.0 && !bucket.paused()
                        }
                        for (bucket in buckets) {
                            val window = bucket.text("window").orEmpty()
                            val value = when {
                                bucket.paused() -> "已停用"
                                shortExhausted && window.lowercase() in setOf("weekly", "week", "7d") -> "受短时额度限制"
                                else -> fraction(bucket)?.let { "${displayNumber(it * 100)}%" } ?: "未知"
                            }
                            LedgerLine(listOfNotNull(bucket.text("displayName")?.takeIf { it.isNotBlank() }, window).joinToString(" · "), value)
                            bucket.text("resetTime")?.takeIf { it.isNotBlank() }?.let { LedgerLine("重置", displayClock(it)) }
                        }
                    }
                    if (quota?.objects("groups").isNullOrEmpty()) quota?.objects("models").orEmpty().forEach { model ->
                        LedgerLine(model.text("displayName") ?: model.text("name") ?: "模型",
                            (model["percentage"] as? JsonPrimitive)?.contentOrNull?.let { "$it%" } ?: "未知")
                    }
                }
            }
        }
    }
}

private fun fraction(bucket: JsonObject): Double? =
    (bucket["remainingFraction"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 0.0..1.0 }

private fun JsonObject.paused(): Boolean = (this["disabled"] as? JsonPrimitive)?.booleanOrNull == true

@Composable
private fun RelayReports(hub: Hub, data: JsonObject) {
    val reports = (data["reports"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    var filter by rememberSaveable { mutableStateOf("daily") }
    var selected by rememberSaveable(filter) { mutableStateOf<String?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("daily" to "日报", "weekly" to "周报", "monthly" to "月报").forEach { (key, label) ->
            FilterChip(filter == key, { filter = key }, { Text(label) })
        }
    }
    val current = selected
    if (current == null) {
        val filtered = reports.filter { it.text("granularity") == filter }
        if (filtered.isEmpty()) Text("当前周期没有已生成的报告")
        filtered.forEach { item ->
            item.text("periodKey")?.let { period ->
                SettingRow(item.text("label") ?: period,
                    item.text("generatedAt")?.let(::displayClock), onClick = { selected = period })
            }
        }
    } else {
        BackHandler { selected = null }
        TextButton({ selected = null }) { Text("返回报告列表") }
        val detail = relayLoad(hub, current, filter) { hub.relayReport(filter, current) }
        RelayResult(detail) { report ->
            val markdown = report.text("markdown")
            val clipboard = LocalClipboardManager.current
            if (markdown != null) OutlinedButton({ clipboard.setText(AnnotatedString(markdown)) }) { Text("复制 Markdown") }
            RelayDocument(report)
            markdown?.let { Text(it) }
        }
    }
}

@Composable
internal fun RelayDeviceDetail(snapshot: Snapshot?, key: String?, onActivity: (ActivityPanel) -> Unit) {
    val device = snapshot?.collectors?.firstOrNull { it.key == key }
    if (device == null) {
        Text("当前快照没有此设备")
        return
    }
    val source = snapshot?.relay?.sources?.firstOrNull { it.key == key }
    SettingsHeading(device.label)
    SettingsGroup {
        SettingRow("数据状态", if (device.stale) "待刷新" else "已接收")
        source?.let {
            SettingRow("设备 ID", it.id)
            it.uploadIntervalMs?.let { interval -> SettingRow("上传间隔", "${interval / 1_000} 秒") }
            it.day?.let { date -> SettingRow("采集端当前统计日", date) }
            it.timeZone?.let { zone -> SettingRow("采集端时区", zone) }
            if (it.trackedClients.isNotEmpty()) SettingRow("采集工具", it.trackedClients.joinToString(" · ", transform = ::toolLabel))
            SettingRow("日级明细", if (it.fixedRevision != null) "已发布" else "未发布")
            SettingRow("历史同步", when (it.historyAvailable) { true -> "可读取"; false -> "未提供"; null -> "未上报状态" })
        }
        device.os?.let { SettingRow("系统", it) }
        device.updatedAt?.let { SettingRow("最近上报", displayClock(it)) }
    }
    SettingsGroup {
        SettingRow("查看用量趋势", onClick = { onActivity(ActivityPanel.TREND) })
        SettingRow("查看会话", onClick = { onActivity(ActivityPanel.SESSIONS) })
        SettingRow("查看项目", onClick = { onActivity(ActivityPanel.PROJECTS) })
    }
    CollectorDiagnostics(snapshot?.copy(collectors = listOf(device)))
}

private fun JsonObject.text(field: String): String? = (this[field] as? JsonPrimitive)
    ?.takeIf { it.isString }?.contentOrNull

private val relayFieldLabels = mapOf(
    "enabled" to "已启用", "available" to "可用", "reason" to "数据原因", "state" to "状态", "status" to "状态",
    "updatedAt" to "更新时间", "checkedAt" to "检查时间", "createdAt" to "创建时间", "expiresAt" to "到期时间",
    "sampledAt" to "采样时间", "generatedAt" to "生成时间", "date" to "日期", "renewalDate" to "续费日期",
    "name" to "名称", "label" to "名称", "providerLabel" to "服务商", "deviceName" to "设备名",
    "hostname" to "设备名", "displayName" to "显示名", "projectLabel" to "项目", "periodKey" to "统计区间",
    "granularity" to "周期", "startDate" to "起始日期", "endDate" to "结束日期", "provider" to "服务商",
    "client" to "工具", "model" to "模型", "modelId" to "模型", "latestModel" to "最近模型", "tool" to "工具",
    "osName" to "系统", "osVersion" to "系统版本", "projectCount" to "项目数", "deviceCount" to "设备数",
    "accountCount" to "账号数", "sessions" to "会话", "sessionCount" to "会话数", "count" to "数量",
    "totalTokens" to "Tokens", "tokens" to "Tokens", "outputTokens" to "输出", "inputTokens" to "输入",
    "cacheHitRate" to "缓存命中率", "cacheReadTokens" to "缓存读取", "cacheWriteTokens" to "缓存写入",
    "costUsd" to "预估成本 USD", "knownCostUsd" to "已计价成本 USD", "unpricedTokens" to "未计价 Tokens",
    "activeDays" to "活跃天数", "currentStreak" to "当前连续活跃", "longestStreak" to "最长连续活跃",
    "daily" to "每日", "weekly" to "每周", "monthly" to "每月", "remaining" to "剩余", "amount" to "金额",
    "currency" to "单位", "used" to "已用", "limit" to "上限", "unlimited" to "不限量",
    "remainingPercent" to "剩余百分比", "resetsAt" to "重置时间", "resetsInMs" to "重置倒计时（毫秒）",
    "disabled" to "已停用", "blockedByShortWindow" to "受短时额度限制", "family" to "模型家族",
    "description" to "描述", "command" to "待确认操作", "title" to "标题", "summary" to "摘要",
    "durationMs" to "耗时（毫秒）", "outputTokensPerSec" to "输出 tok/s", "tokPerSec" to "tok/s",
    "fallbackAvgOutputTokensPerSec" to "累计平均 tok/s", "daysRemaining" to "剩余天数",
    "dailyBurn" to "日均消耗", "exhaustDate" to "预计耗尽", "inputPerM" to "输入价格 / M",
    "outputPerM" to "输出价格 / M", "cacheReadPerM" to "缓存读价格 / M",
    "cacheWritePerM" to "缓存写价格 / M", "cacheWrite1hPerM" to "1 小时缓存写价格 / M",
    "modelAliasGrouping" to "别名分组", "lastPush" to "最近发送", "hasAiAnalysis" to "已有 AI 分析",
    "apiKeyConfigured" to "AI API 已配置", "weixinBotConfigured" to "微信已配置", "hasText" to "有正文",
    "receivedAt" to "收到数据", "syncUploadIntervalMs" to "上传间隔（毫秒）", "source" to "来源", "version" to "版本",
    "lastUsedAt" to "最近活动", "contextTokens" to "上下文 Tokens", "contextWindow" to "上下文窗口",
)
private val relayGroups = mapOf(
    "accounts" to "账号", "alerts" to "待审批", "devices" to "设备", "windows" to "额度窗口", "balance" to "余额",
    "projects" to "项目", "models" to "模型", "clients" to "工具", "subscriptions" to "订阅",
    "rows" to "明细", "limitsHistory" to "历史额度", "series" to "时间序列", "history" to "历史",
    "integrations" to "集成", "openclaw" to "OpenClaw", "ai" to "AI 分析", "report" to "报告",
    "analysis" to "分析", "aiAnalysis" to "AI 分析", "serviceStatus" to "服务状态",
    "streaks" to "连续活跃", "totals" to "汇总", "speed" to "速度", "burn" to "消耗",
    "quotaBuckets" to "额度桶", "quotaGroups" to "额度分组", "quotas" to "额度", "activeAccounts" to "正在使用的账号",
    "config" to "配置", "providers" to "服务商", "limits" to "额度", "components" to "组成",
    "modelAliases" to "模型别名", "labels" to "账号显示名", "order" to "账号顺序",
    "turns" to "逐轮信息", "toolCalls" to "工具事件", "entries" to "明细",
)
private val dynamicRelayGroups = setOf("modelAliases", "labels", "order", "quotaBuckets", "activeAccounts", "serviceStatus")

private data class RelayLine(val label: String, val value: String? = null, val depth: Int = 0)

private fun relayLines(value: JsonElement, key: String? = null, depth: Int = 0): Sequence<RelayLine> = sequence {
    if (depth > 8) return@sequence
    val primitive = value as? JsonPrimitive
    if (primitive != null && primitive != JsonNull) {
        val label = key?.let { relayFieldLabels[it] ?: relayGroups[it] } ?: return@sequence
        val text = primitive.booleanOrNull?.let { if (it) "是" else "否" } ?: primitive.contentOrNull.orEmpty()
        if (text.isNotBlank()) yield(RelayLine(label, text.take(4_000), depth))
        return@sequence
    }
    val group = key?.let { relayGroups[it] ?: relayFieldLabels[it] }
    if (group != null) yield(RelayLine(group, depth = depth))
    val childDepth = depth + if (group == null) 0 else 1
    when (value) {
        is JsonObject -> value.forEach { (name, child) ->
            if (key in dynamicRelayGroups && child is JsonPrimitive && child != JsonNull) {
                yield(RelayLine(name.take(95), child.content.take(200), childDepth))
            } else if (name in relayFieldLabels || name in relayGroups) yieldAll(relayLines(child, name, childDepth))
            else if ((key in dynamicRelayGroups || key == null) && child is JsonObject) {
                val children = relayLines(child, depth = childDepth + 1).toList()
                if (children.isNotEmpty()) {
                    yield(RelayLine(name.take(95), depth = childDepth))
                    yieldAll(children)
                }
            }
        }
        is JsonArray -> value.forEach { row ->
            if (key in dynamicRelayGroups && row is JsonPrimitive && row != JsonNull) {
                yield(RelayLine(group.orEmpty(), row.content.take(200), childDepth))
            } else yieldAll(relayLines(row, depth = childDepth))
        }
        else -> Unit
    }
}

@Composable
internal fun RelayDocument(value: JsonElement) {
    val lines = remember(value) { relayLines(value).toList() }
    var limit by remember(value) { mutableIntStateOf(60) }
    if (lines.isEmpty()) Text("当前没有可显示的数据")
    lines.take(limit).forEach { line ->
        Row(Modifier.fillMaxWidth().padding(start = (line.depth.coerceAtMost(4) * 8).dp)) {
            if (line.value == null) Text(line.label, style = MaterialTheme.typography.titleSmall)
            else LedgerLine(line.label, line.value)
        }
    }
    if (lines.size > limit) TextButton({ limit += 60 }) { Text("显示更多明细") }
}

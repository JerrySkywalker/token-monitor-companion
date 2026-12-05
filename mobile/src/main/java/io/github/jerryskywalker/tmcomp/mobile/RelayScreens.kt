package io.github.jerryskywalker.tmcomp.mobile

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
        if (!publicStats) SettingRow("共享设置", "模型别名、自定义价格和账号呈现", onClick = onExtras)
    }
}

@Composable
internal fun RelaySharedSettings(hub: Hub, catalog: RelayCatalog?) {
    var setting by rememberSaveable { mutableStateOf<RelaySetting?>(null) }
    SettingsGroup {
        RelaySetting.entries.forEach { item -> SettingRow(item.label, onClick = { setting = item }) }
    }
    setting?.let { item ->
        val revision = catalog?.revisions?.get(item.path)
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

@Composable
private fun RelaySettingResult(result: RelayLoad<RelaySharedSetting>, render: @Composable (RelaySharedSetting) -> Unit) {
    if (result.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    result.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    result.data?.let { render(it) }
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
        device.platform?.let { SettingRow("采集平台", it) }
        device.agentVersion?.let { SettingRow("采集器版本", it) }
        device.agentRuntime?.let { SettingRow("采集器类型", it) }
        device.wslStatus?.let { wsl ->
            SettingRow("WSL", wsl.state)
            if (wsl.detected.isNotEmpty()) SettingRow("WSL 已检测", wsl.detected.joinToString(" · ", transform = ::toolLabel))
            if (wsl.withData.isNotEmpty()) SettingRow("WSL 已有数据", wsl.withData.joinToString(" · ", transform = ::toolLabel))
        }
        device.updatedAt?.let { SettingRow("最近上报", displayClock(it)) }
    }
    SettingsGroup {
        SettingRow("查看用量趋势", onClick = { onActivity(ActivityPanel.TREND) })
        SettingRow("查看会话", onClick = { onActivity(ActivityPanel.SESSIONS) })
        SettingRow("查看项目", onClick = { onActivity(ActivityPanel.PROJECTS) })
    }
    val diagnostics = device.health.map { it.id }.toSet()
    val legacy = device.clientStatus.filterKeys { it !in diagnostics }
    if (legacy.isNotEmpty()) {
        SettingsHeading("工具采集状态")
        SettingsGroup {
            legacy.forEach { (tool, state) -> SettingRow(toolLabel(tool), when (state) {
                "active" -> "正常"
                "waiting" -> "等待数据"
                "missing" -> "未检测到"
                else -> state
            }) }
        }
    }
    val quota = quotaAccounts(device.quotaReadings, device.quotaSources)
    if (quota.isNotEmpty()) {
        SettingsHeading("此设备上报的额度与余额")
        val now = quotaAccountTime(quota, snapshot.freshnessMs, device.stale)
        quota.forEach { QuotaAccountCard(it, snapshot.freshnessMs, device.stale, now = now) }
    }
    CollectorDiagnostics(snapshot?.copy(collectors = listOf(device)))
}

private val relayFieldLabels = mapOf(
    "modelId" to "模型", "inputPerM" to "输入价格 / M", "outputPerM" to "输出价格 / M",
    "cacheReadPerM" to "缓存读价格 / M", "cacheWritePerM" to "缓存写价格 / M",
    "cacheWrite1hPerM" to "1 小时缓存写价格 / M", "modelAliasGrouping" to "别名分组",
)
private val relayGroups = mapOf("modelAliases" to "模型别名", "labels" to "账号显示名", "order" to "账号顺序")
private val dynamicRelayGroups = relayGroups.keys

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

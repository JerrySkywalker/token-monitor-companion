package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.Mode
import io.github.jerryskywalker.tmcomp.core.Reading
import io.github.jerryskywalker.tmcomp.core.WatchConfig
import io.github.jerryskywalker.tmcomp.core.WatchStatus
import io.github.jerryskywalker.tmcomp.core.WearIssue
import io.github.jerryskywalker.tmcomp.core.displayClock
import io.github.jerryskywalker.tmcomp.core.title

internal enum class WearSetupPath { PHONE, LAN, DIRECT }

@Composable
internal fun WearConnectionGuide(path: WearSetupPath?, busy: Boolean, issue: WearIssue?, systemPeerCount: Int?,
    watches: List<WatchConfig>, available: List<DiscoveredWatch>,
    onPath: (WearSetupPath) -> Unit,
    onScan: () -> Unit, onImage: () -> Unit, onPhoneLan: () -> Unit, onPhoneLanImage: () -> Unit,
    onDiscover: () -> Unit, onBind: (DiscoveredWatch) -> Unit) {
    when (path) {
        null -> {
            Text("选择手表用量的来源", style = MaterialTheme.typography.titleLarge)
            SettingsGroup {
                SettingRow("从手机取数", "手机连接 Hub，手表接收手机的用量。", R.drawable.settings_watch,
                    onClick = { onPath(WearSetupPath.PHONE) })
                SettingsDivider()
                SettingRow("手表自己取数", "将当前 Hub 配置导入手表，再由手表连接 Hub。", R.drawable.settings_server,
                    onClick = { onPath(WearSetupPath.DIRECT) })
            }
        }
        WearSetupPath.PHONE -> {
            val paired = (systemPeerCount ?: 0) > 0 && issue == null
            val lastWatch = watches.lastOrNull()
            val received = lastWatch?.report?.let { it.appliedVersion == lastWatch.version && it.snapshotRevision != null } == true
            Text("系统手机同步", style = MaterialTheme.typography.titleLarge)
            SettingsGroup {
                ConnectionStep("系统配对", issue?.label ?: if (paired) "系统连接已就绪"
                    else "先用手机的系统手表伴侣完成配对，并在手表选择「从手机取数」。", paired)
                SettingsDivider()
                ConnectionStep("App 绑定", if (lastWatch != null) "已绑定手表"
                    else if (available.isNotEmpty()) "在下方选择手表并绑定。"
                    else "让手表停在系统手机同步页面，再点「查找手表」。", lastWatch != null)
                SettingsDivider()
                ConnectionStep("首份快照", if (received) "手表已确认收到用量" else "绑定后等待手表收到手机的第一份快照。", received)
            }
            WearDevices(emptyList(), available, emptyList(), busy, onOpen = {}, onDiscover = onDiscover, onBind = onBind)
            SettingsGroup {
                SettingRow("使用局域网同步", "系统连接不可用时，在同一 Wi‑Fi 下扫码。", R.drawable.settings_watch,
                    onClick = { onPath(WearSetupPath.LAN) })
            }
        }
        WearSetupPath.LAN -> {
            Text("局域网手机同步", style = MaterialTheme.typography.titleLarge)
            Text("让两端连到可以互访的同一 Wi‑Fi。在手表选择「配对局域网手机同步」生成二维码。")
            SettingsGroup {
                SettingRow("配对局域网手机同步", "扫描手表当前显示的二维码", R.drawable.settings_watch,
                    enabled = !busy, onClick = onPhoneLan)
                SettingsDivider()
                SettingRow("从图片配对手机同步", "选择仍有效的手机同步二维码", enabled = !busy, onClick = onPhoneLanImage)
            }
        }
        WearSetupPath.DIRECT -> {
            Text("手表自己取数", style = MaterialTheme.typography.titleLarge)
            Text("在手表选择「从手机导入 Hub」。两端连到可以互访的同一 Wi‑Fi，然后扫描手表二维码。")
            SettingsGroup {
                SettingRow("扫描手表配对码", "安全下发当前 Hub 配置", R.drawable.settings_server,
                    enabled = !busy, onClick = onScan)
                SettingsDivider()
                SettingRow("从图片识别配对码", "选择仍有效的手表二维码", enabled = !busy, onClick = onImage)
            }
        }
    }
}

@Composable
private fun ConnectionStep(title: String, summary: String, done: Boolean) {
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(summary) },
        trailingContent = { SettingsStatus(if (done) "完成" else "待完成", done) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface))
}

@Composable
internal fun WearDevices(
    watches: List<WatchConfig>,
    available: List<DiscoveredWatch>,
    connected: List<String>,
    busy: Boolean,
    onOpen: (WatchConfig) -> Unit,
    onDiscover: () -> Unit,
    onBind: (DiscoveredWatch) -> Unit,
) {
    if (watches.isNotEmpty()) {
        SettingsHeading("已绑定手表")
        SettingsGroup {
            watches.forEachIndexed { index, watch ->
                if (index > 0) SettingsDivider()
                SettingRow(watch.label, icon = R.drawable.settings_watch,
                    value = if (watch.id in connected) "已连接" else "未连接", onClick = { onOpen(watch) })
            }
        }
    }
    if (available.isNotEmpty()) {
        SettingsHeading("可绑定手表")
        SettingsGroup {
            available.forEachIndexed { index, device ->
                if (index > 0) SettingsDivider()
                SettingRow(device.label, icon = R.drawable.settings_watch, value = "绑定手表", enabled = !busy,
                    onClick = { onBind(device) })
            }
        }
    }
    if (watches.isEmpty() && available.isEmpty()) {
        SettingsGroup {
            Text("在已配对的 Wear OS 手表上打开 Token Monitor。", Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium)
        }
    }
    TextButton(onDiscover, enabled = !busy) { Text("查找手表") }
}

@Composable
internal fun WatchSettings(
    watch: WatchConfig,
    connected: Boolean,
    readings: List<Reading>,
    expectedRevision: String?,
    phoneRetrievedAt: String?,
    hubDataCached: Boolean,
    busy: Boolean,
    onChange: (WatchConfig) -> Unit,
    onHub: () -> Unit,
    onDisplay: () -> Unit,
    onRemove: () -> Unit,
) {
    var pinOpen by remember(watch.id) { mutableStateOf(false) }
    var rateOpen by remember(watch.id) { mutableStateOf(false) }
    var ringOpen by remember(watch.id) { mutableStateOf(false) }
    val report = watch.report?.takeIf { it.appliedVersion == watch.version && it.mode == watch.mode }
    val status = if (!connected) "手表未连接" else when (report?.state) {
        WatchStatus.READY -> if (watch.mode == Mode.PHONE && report.snapshotRevision != null &&
            report.snapshotRevision != expectedRevision) "等待手表确认" else "已同步"
        WatchStatus.PAUSED -> "已暂停"
        WatchStatus.NEEDS_PAIRING -> "等待 Hub 设置"
        WatchStatus.WAITING -> "等待数据"
        WatchStatus.OFFLINE -> if (report.snapshotAt != null) "手表使用缓存" else "更新失败"
        null -> "待手表确认"
    }
    val colors = MaterialTheme.colorScheme

    SettingsGroup {
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides colors.onPrimary) {
                    SettingsIcon(R.drawable.settings_watch)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(watch.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                val details = if (watch.mode == Mode.PHONE) listOfNotNull(
                    phoneRetrievedAt?.let { "手机取数 " + displayClock(it) },
                    report?.snapshotReceivedAt?.let { "手表收到 " + displayClock(it) }
                        ?: report?.snapshotRevision?.let { "手表确认的取数时间 " + displayClock(it) },
                    "Hub 数据使用缓存".takeIf { hubDataCached },
                ) else listOfNotNull(report?.snapshotRevision?.let { "手表取数 " + displayClock(it) })
                details.forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                val phoneLink = if (connected) "手机连接在线" else "手机连接离线"
                Text("配置 v" + watch.version + " · " + phoneLink,
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            SettingsStatus(status, status == "已同步")
        }
    }

    Spacer(Modifier.height(4.dp))
    SettingsHeading("同步方式")
    SettingsGroup {
        Column(Modifier.selectableGroup()) {
            WatchModeChoice("系统手机同步", "通过 Wear OS Data Layer 接收手机的用量",
                selected = watch.mode == Mode.PHONE, enabled = !busy) {
                if (watch.mode != Mode.PHONE) onChange(watch.copy(mode = Mode.PHONE))
            }
            SettingsDivider()
            WatchModeChoice("独立直连", "手表直接从配置的 Token Monitor Hub 取数",
                selected = watch.mode == Mode.DIRECT, enabled = !busy) {
                if (watch.mode != Mode.DIRECT) onChange(watch.copy(mode = Mode.DIRECT))
            }
        }
    }

    SettingsGroup {
        SettingRow("手表 Hub 直连设置", summary = watch.report?.hubOrigin ?: "地址和 Secret",
            enabled = !busy, onClick = onHub)
        SettingsDivider()
        SettingRow("显示与实时预览", "额度顺序、趋势与 OLED", enabled = !busy, onClick = onDisplay)
        SettingsDivider()
        ListItem(headlineContent = { Text("暂停用量同步", fontWeight = FontWeight.Medium) },
            trailingContent = {
                Switch(checked = watch.paused, onCheckedChange = { onChange(watch.copy(paused = it)) }, enabled = !busy,
                    modifier = Modifier.semantics { contentDescription = "暂停用量同步" })
            }, colors = ListItemDefaults.colors(containerColor = colors.surface))
        SettingsDivider()
        Box {
            val pin = readings.find { it.id == watch.pinnedId }?.title()
            SettingRow("置顶额度", summary = pin,
                value = when {
                    watch.pinnedId == null -> "自动"
                    pin == null -> "上游暂缺"
                    else -> null
                }, enabled = !busy, onClick = { pinOpen = true })
            DropdownMenu(pinOpen, onDismissRequest = { pinOpen = false }) {
                DropdownMenuItem(text = { Text("自动选择") }, onClick = {
                    pinOpen = false
                    onChange(watch.copy(pinnedId = null))
                })
                readings.forEach { row ->
                    DropdownMenuItem(text = { Text(row.title()) }, onClick = {
                        pinOpen = false
                        onChange(watch.copy(pinnedId = row.id))
                    })
                }
            }
        }
        SettingsDivider()
        Box {
            val providers = readings.filter { it.kind == "quota" }.distinctBy { it.toolKey }
            val selected = when (watch.ringProvider) {
                null -> "跟随置顶"
                "" -> "关闭"
                else -> providers.find { it.toolKey == watch.ringProvider }?.provider ?: watch.ringProvider
            }
            SettingRow("外圈来源", value = selected, enabled = !busy, onClick = { ringOpen = true })
            DropdownMenu(ringOpen, onDismissRequest = { ringOpen = false }) {
                val choices = listOf(null to "跟随置顶", "" to "关闭") + providers.map { it.toolKey to it.provider }
                choices.forEach { (key, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = {
                        ringOpen = false
                        onChange(watch.copy(ringProvider = key))
                    })
                }
            }
        }
    }

    SettingsGroup {
        Box {
            SettingRow("独立直连刷新间隔", value = watch.refreshMinutes.toString() + " 分钟", enabled = !busy,
                onClick = { rateOpen = true })
            DropdownMenu(rateOpen, onDismissRequest = { rateOpen = false }) {
                listOf(15L, 30L, 60L).forEach { minutes ->
                    DropdownMenuItem(text = { Text(minutes.toString() + " 分钟") }, onClick = {
                        rateOpen = false
                        onChange(watch.copy(refreshMinutes = minutes))
                    })
                }
            }
        }
    }
    OutlinedButton({ onChange(watch.copy(refreshRequest = watch.refreshRequest + 1)) }, Modifier.fillMaxWidth(),
        enabled = !busy && !watch.paused) {
        SettingsIcon(R.drawable.settings_refresh)
        Spacer(Modifier.width(8.dp))
        Text("请求刷新")
    }
    TextButton(onRemove, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
        Text("移除手表")
    }
}

@Composable
private fun WatchModeChoice(title: String, summary: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

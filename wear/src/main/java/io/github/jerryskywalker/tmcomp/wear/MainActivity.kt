package io.github.jerryskywalker.tmcomp.wear

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material.*
import io.github.jerryskywalker.tmcomp.core.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { WatchScreen() } }
    }
}

@Composable
private fun WatchScreen() {
    val context = LocalContext.current
    val sync = remember { WatchSync(context) }
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf(sync.view()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var connection by rememberSaveable { mutableStateOf(false) }
    var settingsPage by rememberSaveable {
        mutableStateOf(if (view.config != null && view.snapshot == null) WatchSettingsPage.CONNECTION else WatchSettingsPage.HOME)
    }
    var importing by remember { mutableStateOf<WatchImportPurpose?>(null) }
    var hub by remember { mutableStateOf<HubConnection?>(null) }
    var systemConnected by remember { mutableStateOf<Boolean?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.localizedMessage ?: "操作失败"
            } finally {
                busy = false
                view = sync.view()
            }
        }
    }

    fun editHubOnWatch() {
        promptHubInput(context, "Hub 地址", sync.hubOrigin(), InputType.TYPE_TEXT_VARIATION_URI) { address ->
            promptHubSecret(context) { secret ->
                action {
                    sync.configureLocalHub(hubConnection(address, secret, BuildConfig.DEBUG))
                    settingsPage = WatchSettingsPage.CONNECTION
                    connection = true
                }
            }
        }
    }

    val config = view.config
    val ring = config?.ringProvider
    val report = view.report
    val snapshot = view.snapshot
    val displayedCollectors = view.collectorsForDisplay(hub)
    val activePage = if (config == null && settingsPage == WatchSettingsPage.HOME) WatchSettingsPage.SETUP else settingsPage
    LaunchedEffect(sync) { sync.changes().collect { view = it } }
    LaunchedEffect(sync) { sync.hubChanges().collect { hub = it } }
    LaunchedEffect(sync) { sync.applyRefreshPolicy() }
    val autoRefresh = view.refreshMode == WatchRefreshMode.HIGH
    val usePhoneTransport = sync.hasGooglePlayServices && !view.localOnly
    LaunchedEffect(lifecycle, usePhoneTransport, autoRefresh) {
        if (!usePhoneTransport || !autoRefresh) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            sync.receivePhoneUpdate()
            sync.phoneUpdates().collect { sync.receivePhoneUpdate() }
        }
    }
    val direct = autoRefresh && config?.mode == Mode.DIRECT && !config.paused
    LaunchedEffect(lifecycle, direct, hub?.origin, hub?.secret, hub?.publicStats) {
        val credentials = hub ?: return@LaunchedEffect
        if (!direct) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!credentials.publicStats) {
                Hub(credentials).refreshWhileVisible(DIRECT_POLL_MS, onStats = { sync.refreshDirectStream(credentials, it) }) {
                    sync.refreshDirectAutomatically(allowCached = true)
                }
            } else {
                sync.pollWhileVisible(context, lan = false)
            }
        }
    }
    val savedLan = sync.hasLanLink()
    val lanLinked = view.localOnly && savedLan
    val phoneLan = autoRefresh && lanLinked && config?.mode == Mode.PHONE && !config.paused
    LaunchedEffect(lifecycle, phoneLan) {
        if (phoneLan) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            sync.pollWhileVisible(context, lan = true)
        }
    }
    val phoneConnected = if (lanLinked) view.lanOnline else {
        // A snapshot received between checks can already confirm the phone is reachable.
        when (report?.state.takeIf { config?.mode == Mode.PHONE }) {
            WatchStatus.READY -> true
            WatchStatus.OFFLINE -> false
            else -> systemConnected
        }
    }
    val showPhoneStatus = autoRefresh && usePhoneTransport && config?.paused != true && (config?.mode == Mode.PHONE || connection)
    LaunchedEffect(lifecycle, showPhoneStatus, usePhoneTransport, config?.mode) {
        if (!showPhoneStatus) {
            systemConnected = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val capability = Channel<Unit>(Channel.CONFLATED)
            launch { sync.phoneCapabilityChanges().collect { capability.trySend(Unit) } }
            var changed = false
            var retries = 0
            while (isActive) {
                systemConnected = sync.phoneConnected(systemConnected)
                if (systemConnected == true || changed) retries = 0
                val interval = phoneStatusInterval(systemConnected, retries)
                if (systemConnected != true) retries = (retries + 1).coerceAtMost(MAX_PHONE_STATUS_RETRIES)
                changed = withTimeoutOrNull(interval) { capability.receive() } != null
            }
        }
    }
    fun backFromSettings() {
        when (settingsPage) {
            WatchSettingsPage.RING -> settingsPage = WatchSettingsPage.DISPLAY
            WatchSettingsPage.COLLECTORS -> settingsPage = WatchSettingsPage.DISPLAY
            WatchSettingsPage.REFRESH_MODE -> settingsPage = WatchSettingsPage.CONNECTION
            WatchSettingsPage.CONFIRM_HIGH -> settingsPage = WatchSettingsPage.REFRESH_MODE
            WatchSettingsPage.SETUP_PHONE, WatchSettingsPage.SETUP_DIRECT -> settingsPage = WatchSettingsPage.SETUP
            WatchSettingsPage.SETUP -> settingsPage = WatchSettingsPage.HOME
            WatchSettingsPage.HOME -> if (snapshot != null) connection = false
            else -> settingsPage = WatchSettingsPage.HOME
        }
    }
    BackHandler(importing == null && (settingsPage != WatchSettingsPage.HOME || connection && snapshot != null)) {
        backFromSettings()
    }
    if (!connection && snapshot != null) {
        val status = when {
            busy -> "更新中"
            config?.paused == true -> "已暂停"
            config?.mode == Mode.PHONE && (phoneConnected == false || report?.state == WatchStatus.OFFLINE) ->
                "等待手机连接"
            report?.state == WatchStatus.OFFLINE || error != null -> "更新失败"
            config?.mode == Mode.DIRECT -> "独立直连"
            phoneConnected == false -> "等待手机连接"
            lanLinked -> "局域网手机同步"
            else -> "系统手机同步"
        }
        StopWatchDashboard(snapshot.copy(collectors = displayedCollectors), config, status, ring, {
            settingsPage = WatchSettingsPage.HOME
            connection = true
        }) { action { sync.refresh() } }
        return
    }
    val listState = key(activePage) { rememberScalingLazyListState() }
    val rotaryHaptics = remember(context) { supportsRotaryHaptics(context) }
    val backdrop = if (importing == null) Modifier else Modifier.blur(8.dp)
    Scaffold(modifier = backdrop, timeText = { TimeText() }, positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(), state = listState,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 32.dp),
            autoCentering = null,
            rotaryScrollableBehavior = RotaryScrollableDefaults.behavior(listState, hapticFeedbackEnabled = rotaryHaptics),
        ) {
            item { Text(activePage.label, style = MaterialTheme.typography.title3, textAlign = TextAlign.Center) }
            if (activePage != WatchSettingsPage.HOME && activePage != WatchSettingsPage.CONFIRM_HIGH &&
                !(activePage == WatchSettingsPage.SETUP && config == null)) {
                val label = when (activePage) {
                    WatchSettingsPage.SETUP_PHONE, WatchSettingsPage.SETUP_DIRECT -> "返回连接方式"
                    WatchSettingsPage.REFRESH_MODE -> "返回连接与同步"
                    else -> "返回设置"
                }
                item { CompactChip(onClick = ::backFromSettings, label = { Text(label) }) }
            }
            when (activePage) {
                WatchSettingsPage.SETUP -> {
                    item { SetupHint("选择手表从哪里获取用量。") }
                    item {
                        WatchMenuItem("从手机取数", !busy) {
                            settingsPage = WatchSettingsPage.SETUP_PHONE
                            if (sync.hasGooglePlayServices) action { sync.enablePhoneDiscovery() }
                        }
                    }
                    item { WatchMenuItem("手表自己取数", !busy) { settingsPage = WatchSettingsPage.SETUP_DIRECT } }
                }
                WatchSettingsPage.SETUP_PHONE -> {
                    if (sync.hasGooglePlayServices) {
                        item { SetupHint("先在手机完成系统配对，再从 Token Monitor → 设置 → Wear OS 绑定这块手表。") }
                        item { SetupHint(view.wearIssue?.label ?: if (sync.link() == null) "等待手机 App 绑定" else
                            if (snapshot == null) "等待首份用量快照" else "已收到手机用量") }
                        item { WatchMenuItem("重新查找手机", !busy) { action { sync.enablePhoneDiscovery() } } }
                        item {
                            WatchMenuItem("刷新", !busy) {
                                action {
                                    sync.refresh()
                                    if (sync.view().snapshot != null) {
                                        settingsPage = WatchSettingsPage.HOME
                                        connection = false
                                    }
                                }
                            }
                        }
                        error?.let { failure -> item { SetupHint(failure) } }
                    } else {
                        item { SetupHint(WearIssue.UNAVAILABLE.label) }
                    }
                    item { SetupHint("同一 Wi‑Fi 下也可以扫二维码。") }
                    item { WatchMenuItem("配对局域网手机同步", !busy) { importing = WatchImportPurpose.PHONE } }
                }
                WatchSettingsPage.SETUP_DIRECT -> {
                    item { SetupHint("手表直接访问 Token Monitor Hub。") }
                    item { WatchMenuItem("从手机导入 Hub", !busy) { importing = WatchImportPurpose.HUB } }
                    item { WatchMenuItem("本机配置 Hub", !busy, onClick = ::editHubOnWatch) }
                    if (hub != null && (savedLan || sync.link() == null)) {
                        item {
                            WatchMenuItem("使用已保存的 Hub", !busy) {
                                action {
                                    sync.chooseLocalMode(Mode.DIRECT)
                                    settingsPage = WatchSettingsPage.CONNECTION
                                    connection = true
                                }
                            }
                        }
                    }
                }
                WatchSettingsPage.HOME -> {
                    item { Text(watchConnectionLabel(config, phoneConnected, lanLinked), style = MaterialTheme.typography.caption1) }
                    item { WatchMenuItem("连接与同步") { settingsPage = WatchSettingsPage.CONNECTION } }
                    if (config != null) {
                        item { WatchMenuItem("显示设置") { settingsPage = WatchSettingsPage.DISPLAY } }
                        item { WatchMenuItem("管理") { settingsPage = WatchSettingsPage.MANAGE } }
                    }
                    if (snapshot != null) item { WatchMenuItem("返回看板", onClick = ::backFromSettings) }
                }
                WatchSettingsPage.CONNECTION -> {
                    item { Text(watchConnectionLabel(config, phoneConnected, lanLinked), color = MaterialTheme.colors.primary) }
                    val systemIssue = if (!sync.hasGooglePlayServices && !view.localOnly) WearIssue.UNAVAILABLE else view.wearIssue
                    val status = when {
                        busy -> "更新中"
                        config?.paused == true -> "已暂停"
                        report?.state == WatchStatus.NEEDS_PAIRING -> "等待 Hub 设置"
                        config?.mode == Mode.PHONE && systemIssue != null -> systemIssue.label
                        config?.mode == Mode.PHONE && phoneConnected == false -> "手机离线 · 使用缓存".takeIf { snapshot != null } ?: "等待手机连接"
                        config?.mode == Mode.PHONE && (error != null || report?.state == WatchStatus.OFFLINE) -> "手机暂不可达"
                        error != null || report?.state == WatchStatus.OFFLINE -> "Hub 暂不可达"
                        snapshot == null -> "等待用量快照"
                        snapshot.stale || locallyStale(snapshot.upstreamAt, snapshot.freshnessMs) -> "正在显示缓存"
                        else -> "数据更新于 " + displayClock(snapshot.upstreamAt)
                    }
                    item { Text(status, textAlign = TextAlign.Center, style = MaterialTheme.typography.caption1) }
                    (error ?: view.error)?.let { failure -> item { Text(failure, textAlign = TextAlign.Center, color = Color(0xffffb4ab)) } }
                    if (snapshot != null) item {
                        val source = if (config?.mode == Mode.DIRECT) "本机取数" else "手机取数"
                        Text("$source ${localFetchClock(snapshot.retrievedAt)}", style = MaterialTheme.typography.caption1)
                    }
                    view.snapshotReceivedAt?.takeIf { config?.mode == Mode.PHONE }?.let { received ->
                        item { Text("手表收到 " + localFetchClock(received), style = MaterialTheme.typography.caption1) }
                    }
                    if (config != null) {
                        item {
                            WatchMenuItem("刷新", !busy) {
                                action {
                                    sync.refresh()
                                    if (snapshot == null && sync.view().snapshot != null) {
                                        settingsPage = WatchSettingsPage.HOME
                                        connection = false
                                    }
                                }
                            }
                        }
                        item { WatchMenuItem("刷新模式 · ${view.refreshMode.label}", !busy) { settingsPage = WatchSettingsPage.REFRESH_MODE } }
                    }
                    if (savedLan && (config?.mode != Mode.PHONE || !lanLinked)) item {
                        WatchMenuItem("使用局域网手机同步", !busy) { action { sync.chooseLocalMode(Mode.PHONE) } }
                    }
                    if (savedLan || !sync.hasGooglePlayServices || sync.link() == null) {
                        if (config?.mode != Mode.DIRECT) item {
                            WatchMenuItem("使用独立直连", !busy) {
                                if (hub != null) action { sync.chooseLocalMode(Mode.DIRECT) }
                                else importing = WatchImportPurpose.HUB
                            }
                        }
                    } else item { Text("系统配对的同步模式在手机 Wear OS 中设置", style = MaterialTheme.typography.caption2) }
                    item { WatchMenuItem("连接引导", !busy) { settingsPage = WatchSettingsPage.SETUP } }
                    if (view.localOnly && sync.hasGooglePlayServices) item {
                        WatchMenuItem("启用系统手机同步", !busy) { action { sync.enablePhoneDiscovery() } }
                    }
                    report?.hubOrigin?.let { address ->
                        item { Text(address, textAlign = TextAlign.Center, style = MaterialTheme.typography.caption2) }
                    }
                }
                WatchSettingsPage.REFRESH_MODE -> {
                    for (mode in WatchRefreshMode.entries) {
                        val selected = view.refreshMode == mode
                        item {
                            Chip(
                                onClick = {
                                    if (mode == WatchRefreshMode.HIGH && !selected) {
                                        settingsPage = WatchSettingsPage.CONFIRM_HIGH
                                    } else action {
                                        sync.setRefreshMode(mode)
                                        settingsPage = WatchSettingsPage.CONNECTION
                                    }
                                },
                                label = { Text(mode.label + if (selected) " ✓" else "") },
                                secondaryLabel = { Text(if (mode == WatchRefreshMode.LOW) "仅在点刷新时取数" else "自动刷新与同步") },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                WatchSettingsPage.CONFIRM_HIGH -> {
                    item { SetupHint("前台自动刷新。独立直连在非计费网络也可后台刷新，会增加耗电。") }
                    item {
                        WatchMenuItem("开启高功耗", !busy) {
                            action {
                                sync.setRefreshMode(WatchRefreshMode.HIGH)
                                settingsPage = WatchSettingsPage.CONNECTION
                            }
                        }
                    }
                    item { WatchMenuItem("取消", !busy, onClick = ::backFromSettings) }
                }
                WatchSettingsPage.DISPLAY -> {
                    if (config?.mode == Mode.DIRECT && hub != null) item {
                        WatchMenuItem("设备顺序", !busy) { settingsPage = WatchSettingsPage.COLLECTORS }
                    }
                    if (config != null && (view.localOnly || sync.link() == null)) item {
                        WatchMenuItem("从手机导入显示设置", !busy) { importing = WatchImportPurpose.DISPLAY }
                    }
                    if (config != null && (view.localOnly || sync.link() == null)) {
                        item {
                            WatchMenuItem("Tile 倒计时 · " + if (config.display.tileResetTime) "开" else "关", !busy) {
                                action { sync.configureLocalDisplay(config.display.copy(tileResetTime = !config.display.tileResetTime)) }
                            }
                        }
                        item {
                            WatchMenuItem("Tile 重置次数 · " + if (config.display.tileResetCredits) "开" else "关", !busy) {
                                action { sync.configureLocalDisplay(config.display.copy(tileResetCredits = !config.display.tileResetCredits)) }
                            }
                        }
                    }
                    if (snapshot != null) item { WatchMenuItem("外圈来源") { settingsPage = WatchSettingsPage.RING } }
                    if (config != null && !view.localOnly && sync.link() != null) item {
                        Text("在手机的 Wear OS 设置中调整图表和配色。", textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.caption1)
                    }
                }
                WatchSettingsPage.RING -> {
                    item { WatchMenuItem("跟随置顶" + if (ring == null) " ✓" else "", !busy) { action { sync.changeRing(null) } } }
                    item { WatchMenuItem("关闭外圈" + if (ring == "") " ✓" else "", !busy) { action { sync.changeRing("") } } }
                    snapshot?.readings.orEmpty().filter { it.kind == "quota" }.distinctBy { it.toolKey }.forEach { row ->
                        item { WatchMenuItem(row.provider + if (ring == row.toolKey) " ✓" else "", !busy) { action { sync.changeRing(row.toolKey) } } }
                    }
                }
                WatchSettingsPage.COLLECTORS -> {
                    val connectionHub = hub
                    if (config?.mode == Mode.DIRECT && connectionHub != null) {
                        if (displayedCollectors.isEmpty()) item { SetupHint("等待设备上报") }
                        item {
                            WatchMenuItem("恢复 Hub 顺序", !busy) {
                                action { sync.resetDirectCollectorOrder(connectionHub) }
                            }
                        }
                        displayedCollectors.forEachIndexed { index, collector ->
                            item(key = collector.key) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(collector.label, textAlign = TextAlign.Center, maxLines = 2)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        CompactChip(onClick = { action { sync.moveDirectCollector(connectionHub, collector.key, -1) } },
                                            enabled = !busy && index > 0, label = { Text("上移") })
                                        CompactChip(onClick = { action { sync.moveDirectCollector(connectionHub, collector.key, 1) } },
                                            enabled = !busy && index < displayedCollectors.lastIndex, label = { Text("下移") })
                                    }
                                }
                            }
                        }
                    } else item { SetupHint("设备顺序跟随手机") }
                }
                WatchSettingsPage.MANAGE -> if (config != null) item {
                    WatchMenuItem("清除配置", !busy) {
                        AlertDialog.Builder(context).setTitle("清除手表配置？").setMessage("本机会清除 Hub 配置、快照和手机绑定。")
                            .setNegativeButton("取消", null).setPositiveButton("清除") { _, _ ->
                                action {
                                    sync.reset()
                                    settingsPage = WatchSettingsPage.HOME
                                }
                            }.show()
                    }
                }
            }
        }
    }
    importing?.let { purpose ->
        WatchImportHub(sync, purpose, onDismiss = { importing = null }) {
            importing = null
            view = sync.view()
            connection = view.snapshot == null && view.config != null
            settingsPage = if (connection) WatchSettingsPage.CONNECTION else WatchSettingsPage.HOME
            error = null
        }
    }
}

private fun supportsRotaryHaptics(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
    // Wear Compose selects Wear SDK haptics on API 34+ watches, including firmware with a partial Wear SDK.
    return try {
        Class.forName("com.google.wear.input.WearHapticFeedbackConstants", false, context.classLoader)
        true
    } catch (_: ClassNotFoundException) {
        false
    } catch (_: LinkageError) {
        false
    }
}

private enum class WatchSettingsPage(val label: String) {
    HOME("设置"), CONNECTION("连接与同步"), DISPLAY("显示设置"), RING("外圈来源"), COLLECTORS("设备顺序"), MANAGE("管理"),
    SETUP("连接手表"), SETUP_PHONE("系统手机同步"), SETUP_DIRECT("手表自己取数"),
    REFRESH_MODE("刷新模式"), CONFIRM_HIGH("开启高功耗？"),
}

private fun watchConnectionLabel(config: WatchConfig?, phoneConnected: Boolean?, lan: Boolean): String = when (config?.mode) {
    null -> "等待配置 Hub 或绑定手机"
    Mode.DIRECT -> "独立直连"
    Mode.PHONE -> when (phoneConnected) {
        true -> if (lan) "局域网手机同步 · 已连接" else "系统手机同步 · 已连接"
        false -> if (lan) "局域网手机同步 · 等待连接" else "系统手机同步 · 等待连接"
        null -> if (lan) "局域网手机同步" else "系统手机同步"
    }
}

@Composable
private fun SetupHint(text: String) {
    Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.caption1,
        color = MaterialTheme.colors.onSurfaceVariant)
}

@Composable
private fun WatchMenuItem(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Chip(onClick = onClick, label = { Text(label) }, enabled = enabled, modifier = Modifier.fillMaxWidth())
}

private fun localFetchClock(timestamp: String) = runCatching {
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.parse(timestamp))
}.getOrDefault("未知")

// 自托管 Hub 使用 API 密钥，手表在 Data Layer 不可用时仍需要一个独立的输入入口。
@SuppressLint("WearPasswordInput")
private fun promptHubSecret(context: Context, onSecret: (String) -> Unit) =
    promptHubInput(context, "Hub Secret", "", InputType.TYPE_TEXT_VARIATION_PASSWORD, secure = true, onValue = onSecret)

private fun promptHubInput(
    context: Context,
    title: String,
    current: String,
    variation: Int,
    secure: Boolean = false,
    onValue: (String) -> Unit,
) {
    val input = EditText(context).apply {
        inputType = InputType.TYPE_CLASS_TEXT or variation or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setSingleLine(true)
        if (secure) isSaveEnabled = false
        setText(current)
        setSelection(text.length)
    }
    val dialog = AlertDialog.Builder(context).setTitle(title).setView(input)
        .setNegativeButton("取消", null)
        .setPositiveButton(if (secure) "连接 Hub" else "继续") { _, _ -> onValue(input.text.toString()) }
        .create()
    if (secure) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    input.requestFocus()
    dialog.show()
}

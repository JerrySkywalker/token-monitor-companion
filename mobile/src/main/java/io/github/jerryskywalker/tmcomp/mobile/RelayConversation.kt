package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.jerryskywalker.tmcomp.core.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun RelaySessionExtras(hub: Hub, row: SessionUsage, catalog: RelayCatalog?) {
    val sources = catalog?.sources.orEmpty().filter { it.key in row.deviceKeys }
    if (sources.isEmpty()) return
    val conversation = if (row.tool in setOf("codex", "antigravity")) relayLoad(hub) { hub.relayConversationAvailable() } else null
    var selected by remember(row.key) { mutableStateOf(sources.first().key) }
    val source = sources.firstOrNull { it.key == selected } ?: sources.first()
    var turns by remember(hub, row.key, source.key) { mutableStateOf(false) }
    if (sources.size > 1) {
        SettingsHeading("详情来源设备")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            sources.forEach { item -> FilterChip(source.key == item.key, { selected = item.key }, { Text(item.label) }) }
        }
    }
    if (conversation?.data == true) key(hub, row.key, source.key) { RelayConversation(hub, source, row.key) }
    if (conversation?.data == false) Text("当前 Relay 未启用在线对话")
    if (conversation?.error != null && !conversation.unsupported) Text(conversation.error)
    TextButton({ turns = !turns }) { Text(if (turns) "关闭远程逐轮信息" else "远程逐轮信息") }
    if (turns) RelayResult(relayLoad(hub, row.key, source.key) {
        hub.relayQuery(RelayQuery.SESSION_DETAIL, source.id, row.tool, row.sessionId)
    }) { RelayDocument(it) }
}

private data class ConversationRequest(val cursor: String?, val sequence: Int)

@Composable
private fun RelayConversation(hub: Hub, source: RelaySource, sessionKey: String) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var messages by remember { mutableStateOf(emptyList<RelayConversationMessage>()) }
    var revision by remember { mutableStateOf<String?>(null) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var incomplete by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var opened by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<ConversationRequest?>(null) }
    var sequence by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var events by remember { mutableStateOf(false) }
    var visible by remember { mutableIntStateOf(32) }

    fun clear() {
        messages = emptyList()
        request = null
        revision = null
        nextCursor = null
        incomplete = false
        opened = false
        query = ""
        events = false
        error = null
        visible = 32
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) clear()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val pending = request
    LaunchedEffect(pending) {
        if (pending == null) return@LaunchedEffect
        try {
            val page = hub.relayConversation(source.id, sessionKey, pending.cursor)
            error = page.error?.let(::conversationError)
            if (page.error == "source_changed") {
                messages = emptyList()
                revision = null
                nextCursor = null
            } else if (page.error == null) {
                if (pending.cursor != null && (revision != page.revision || pending.cursor == page.nextCursor)) {
                    messages = emptyList()
                    revision = null
                    nextCursor = null
                    error = conversationError("source_changed")
                } else {
                    revision = page.revision
                    messages = joinConversation(if (pending.cursor == null) emptyList() else messages, page.messages)
                    nextCursor = page.nextCursor?.takeIf { it.isNotEmpty() }
                    incomplete = incomplete || page.incomplete
                    if (pending.cursor != null) visible += 40
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = relayError(failure)
        } finally {
            if (request == pending) request = null
        }
    }

    SettingsHeading("对话与上下文")
    if (!opened) {
        OutlinedButton({
            opened = true
            request = ConversationRequest(null, ++sequence)
        }) { Text("查看在线对话") }
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({
            messages = emptyList()
            nextCursor = null
            incomplete = false
            error = null
            request = ConversationRequest(null, ++sequence)
        }, enabled = pending == null) { Text("刷新对话") }
        TextButton({ clear() }) { Text("关闭对话") }
    }
    if (pending != null) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    if (incomplete) Text("来源日志包含未完成记录", style = MaterialTheme.typography.labelMedium)
    if (messages.isEmpty() && pending == null && error == null) Text("会话没有可读正文")
    if (messages.isNotEmpty()) {
        OutlinedTextField(query, { query = it; visible = 32 }, label = { Text("搜索对话") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        FilterChip(events, { events = !events }, { Text("显示工具与上下文事件") })
    }
    val filtered = remember(messages, query, events) {
        messages.filter { line ->
            (events || (line.role in setOf("user", "assistant") && line.kind in setOf(null, "message"))) &&
                (query.isBlank() || line.text.contains(query.trim(), ignoreCase = true))
        }
    }
    if (filtered.isEmpty() && messages.isNotEmpty()) Text("没有匹配的内容")
    filtered.take(visible).forEach { message ->
        val role = when (message.role) {
            "user" -> "用户"; "assistant" -> "助手"; "tool" -> "工具事件"; else -> "上下文"
        }
        SettingsGroup {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(listOfNotNull(role, message.timestamp?.let(::displayClock)).joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge)
                SelectionContainer { Text(message.text, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
    if (filtered.size > visible) TextButton({ visible += 32 }) { Text("展开已加载内容") }
    nextCursor?.let { cursor ->
        OutlinedButton({ request = ConversationRequest(cursor, ++sequence) }, enabled = pending == null) { Text("加载下一页对话") }
    }
}

internal fun joinConversation(previous: List<RelayConversationMessage>, next: List<RelayConversationMessage>): List<RelayConversationMessage> {
    val output = previous.toMutableList()
    val ids = previous.mapTo(mutableSetOf(), RelayConversationMessage::id)
    for (message in next) {
        if (!ids.add(message.id)) continue
        val last = output.lastOrNull()
        if (last != null && message.continued && last.id.substringBeforeLast('.') == message.id.substringBeforeLast('.') &&
            last.role == message.role && last.kind == message.kind) {
            output[output.lastIndex] = last.copy(text = last.text + message.text)
        } else output += message
    }
    return output
}

private fun conversationError(code: String): String = when (code) {
    "disabled" -> "Relay 未启用在线对话"
    "device_offline" -> "来源设备离线"
    "invalid_request" -> "会话查询参数无效"
    "source_changed" -> "来源日志已更新，请刷新对话"
    "not_found" -> "当前来源没有已登记的会话"
    "source_unavailable" -> "来源设备没有可读日志"
    "file_too_large" -> "来源日志超过 Relay 读取上限"
    "query_timeout" -> "来源设备响应超时"
    "reader_busy" -> "来源设备繁忙，请重试"
    else -> "来源无法读取此对话"
}

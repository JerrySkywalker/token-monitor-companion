package io.github.jerryskywalker.tmcomp.mobile

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.HubException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal enum class FirstRunPage { WELCOME, CONNECT, SAMPLE }

@Composable
internal fun PhoneWelcome(onConnect: () -> Unit, onSample: () -> Unit) {
    val context = LocalContext.current
    var helpUnavailable by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(Modifier.fillMaxWidth().background(colors.primaryContainer, RoundedCornerShape(24.dp)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(48.dp).background(colors.primary, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides colors.onPrimary) {
                    SettingsIcon(R.drawable.settings_server)
                }
            }
            Text("随身查看 AI 用量", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold,
                color = colors.onPrimaryContainer)
            Text("把你的 Token Monitor Hub 接到手机，随时查看用量、额度与成本。", color = colors.onPrimaryContainer)
        }
        Text("Hub 是汇总桌面采集数据的服务。已有 Hub 时，用地址和 Secret 即可连接。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onConnect, Modifier.fillMaxWidth()) { Text("连接现有 Hub") }
            OutlinedButton(onSample, Modifier.fillMaxWidth()) { Text("查看示例") }
            TextButton(onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Javis603/token-monitor")))
                } catch (_: ActivityNotFoundException) {
                    helpUnavailable = true
                }
            }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("如何部署 Hub") }
            if (helpUnavailable) Text("请在浏览器打开 Javis603/token-monitor 查看部署说明。")
        }
    }
}

@Composable
internal fun PhoneSample(onConnect: () -> Unit) {
    Text("用量总览示例", style = MaterialTheme.typography.titleLarge)
    Text("这里展示示例数据。连接自己的 Hub 后即可查看实际用量。", style = MaterialTheme.typography.bodyMedium)
    SettingsGroup {
        ListItem(headlineContent = { Text("今日 Tokens") }, trailingContent = { Text("128,400") })
        SettingsDivider()
        ListItem(headlineContent = { Text("预估成本") }, trailingContent = { Text("USD 0.82") })
        SettingsDivider()
        ListItem(headlineContent = { Text("Codex · 本周额度") }, trailingContent = { Text("剩余 67%") })
    }
    Button(onConnect, Modifier.fillMaxWidth()) { Text("连接现有 Hub") }
}

@Composable
internal fun WatchSetupOffer(onAdd: () -> Unit, onDismiss: () -> Unit) {
    SettingsGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("在手表上查看用量", style = MaterialTheme.typography.titleMedium)
            Text("有 Wear OS 手表？可以现在连接，也可以稍后从设置添加。", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onAdd) { Text("添加手表") }
                TextButton(onDismiss) { Text("稍后再说") }
            }
        }
    }
}

internal fun connectionHelp(failure: Exception): String = when (failure) {
    is HubException -> when (failure.status) {
        401, 403 -> "Hub 拒绝访问。请核对 Secret，或确认 Worker 已开放公开统计。"
        404 -> "此地址找不到 Hub API。请填写部署的 Hub 根地址。"
        else -> "Hub 暂时无法返回数据（HTTP " + failure.status + "），请稍后重试。"
    }
    is UnknownHostException -> "找不到 Hub。请核对地址并检查网络。"
    is SSLException -> "无法验证 Hub 的 HTTPS 证书。请检查地址、证书和系统时间。"
    is SocketTimeoutException -> "连接 Hub 超时。请检查网络，然后重试。"
    is IllegalArgumentException -> failure.message ?: "请核对 Hub 地址和连接方式。"
    is IOException -> "暂时无法连接 Hub。请确认服务已启动并可从手机访问。"
    else -> "无法读取 Hub 数据。请确认这是 Token Monitor Hub 并重试。"
}

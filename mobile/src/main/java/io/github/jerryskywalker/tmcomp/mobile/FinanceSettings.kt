package io.github.jerryskywalker.tmcomp.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.*
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

internal const val USAGE_CURRENCY_KEY = "usage_currency_v1"
internal val usageCurrencies = listOf("USD", "CNY", "HKD", "TWD", "JPY", "KRW", "EUR", "GBP", "CAD", "AUD", "BRL", "CHF", "INR", "SGD")

@Serializable
internal data class UsageCurrency(val code: String = "USD", val perUsd: Double = 1.0) {
    fun valid() = code in usageCurrencies && perUsd.isFinite() && perUsd > 0 && perUsd <= 1e8 &&
        (code != "USD" || perUsd == 1.0)
}

internal fun DeviceStorage.usageCurrency() = read<UsageCurrency>(USAGE_CURRENCY_KEY)?.takeIf { it.valid() } ?: UsageCurrency()
internal val LocalUsageCurrency = staticCompositionLocalOf { UsageCurrency() }
internal fun formatMoney(value: Double?, currency: UsageCurrency): String =
    value?.let { it * currency.perUsd }?.takeIf { it.isFinite() }?.let { "${currency.code} " + displayNumber(it) } ?: "—"

@Composable
internal fun money(value: Double?) = formatMoney(value, LocalUsageCurrency.current)

@Composable
internal fun CurrencySettings(current: UsageCurrency, onSave: (UsageCurrency) -> Unit) {
    var code by rememberSaveable { mutableStateOf(current.code) }
    var rate by rememberSaveable { mutableStateOf(current.perUsd.toString().takeIf { current.code != "USD" }.orEmpty()) }
    val chosen = UsageCurrency(code, if (code == "USD") 1.0 else rate.replace(',', '.').toDoubleOrNull() ?: 0.0)
    SettingsGroup {
        ChoiceSetting("成本显示币种", code, usageCurrencies, { it }) {
            if (it != code) rate = if (it == current.code && it != "USD") current.perUsd.toString() else ""
            code = it
        }
    }
    if (code != "USD") {
        OutlinedTextField(rate, { rate = it }, label = { Text("1 USD 可兑换的 $code") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Text("使用手动汇率换算预估成本和成本趋势。订阅、余额及额度保留原币种。",
            style = MaterialTheme.typography.bodySmall)
    }
    Button({ onSave(chosen) }, enabled = chosen.valid()) { Text("保存币种与汇率") }
}

@Serializable
private data class UsageExport(
    val schema: Int = 1,
    val today: Period,
    val month: Period,
    val allTime: Period?,
    val daily: List<TrendDay>,
)

@Composable
internal fun ExportUsageSettings(snapshot: Snapshot?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var feedback by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun export(uri: android.net.Uri?, json: Boolean) {
        val data = snapshot
        if (uri == null || data == null) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val rows = data.calendarRows().values.filter { it.tokens != null || it.costUsd != null }.sortedBy { it.date }
                    val content = if (json) wireJson.encodeToString(UsageExport.serializer(),
                        UsageExport(today = data.today, month = data.month, allTime = data.allTime, daily = rows))
                    else buildString {
                        appendLine("date,tokens,cost_usd,active_time_ms")
                        rows.forEach { row ->
                            appendLine("${row.date},${row.tokens ?: ""},${row.costUsd ?: ""},${row.activeTimeMs ?: ""}")
                        }
                    }
                    val output = context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw java.io.IOException("无法打开导出位置")
                    output.bufferedWriter(Charsets.UTF_8).use { it.write(content) }
                }
                feedback = "导出完成"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback = "无法写入所选文件"
            } finally {
                busy = false
            }
        }
    }

    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { export(it, false) }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { export(it, true) }
    SettingsGroup {
        SettingRow("导出每日用量 CSV", "日期、Tokens、USD 成本和活跃时间", enabled = !busy && snapshot != null,
            onClick = { csv.launch("token-monitor-${LocalDate.now()}.csv") })
        SettingsDivider()
        SettingRow("导出用量 JSON", "统计快照、日历史、工具和模型汇总", enabled = !busy && snapshot != null,
            onClick = { json.launch("token-monitor-${LocalDate.now()}.json") })
    }
    feedback?.let { Text(it) }
}

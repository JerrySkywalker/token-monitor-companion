package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.HubSubscription
import io.github.jerryskywalker.tmcomp.core.displayNumber
import io.github.jerryskywalker.tmcomp.core.toolLabel
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.json.*

@Composable
internal fun SubscriptionEditor(
    record: HubSubscription?,
    availableProviders: List<String>,
    enabled: Boolean,
    save: (JsonObject) -> Unit,
    remove: () -> Unit,
) {
    val known = listOf("codex", "claude", "cursor", "opencode", "antigravity", "copilot", "openrouter", "deepseek")
    val providers = (known + availableProviders + listOfNotNull(record?.provider)).distinct()
    val id = rememberSaveable { record?.id ?: "sub_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(10)}" }
    var provider by rememberSaveable { mutableStateOf(record?.provider ?: known.first()) }
    var kind by rememberSaveable { mutableStateOf(record?.kind ?: "subscription") }
    var plan by rememberSaveable { mutableStateOf(record?.planName.orEmpty()) }
    var amount by rememberSaveable { mutableStateOf(record?.amountMinor?.let { java.math.BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty()) }
    var currency by rememberSaveable { mutableStateOf(record?.currency ?: "USD") }
    var interval by rememberSaveable { mutableStateOf(record?.interval ?: "month") }
    var intervalCount by rememberSaveable { mutableStateOf((record?.intervalCount ?: 1).toString()) }
    var start by rememberSaveable { mutableStateOf(record?.startDate ?: LocalDate.now().toString()) }
    var end by rememberSaveable { mutableStateOf(record?.endDate.orEmpty()) }
    var auto by rememberSaveable { mutableStateOf(record?.autoRenew ?: true) }
    var topupDate by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val topup = kind == "topup"
    val parsed = runCatching { amount.trim().replace(',', '.').toBigDecimal().movePointRight(2).longValueExact() }
        .getOrNull()?.takeIf { it in 0..9_000_000_000_000_000L }
    val count = intervalCount.toIntOrNull()?.takeIf { it in 1..1200 }
    val startDate = runCatching { LocalDate.parse(start) }.getOrNull()
    val endDate = runCatching { LocalDate.parse(end) }.getOrNull()
    val topupDay = runCatching { LocalDate.parse(topupDate) }.getOrNull()
    val valid = if (topup) (record != null && amount.isBlank()) || (parsed != null && topupDay != null)
        else parsed != null && count != null && startDate != null && (end.isBlank() || endDate != null && endDate >= startDate)

    SettingsGroup {
        if (record == null) {
            ChoiceSetting("提供方", provider, providers, ::toolLabel) { provider = it }
            SettingsDivider()
            ChoiceSetting("记录类型", kind, listOf("subscription", "topup"), {
                if (it == "topup") "充值账户" else "定期订阅"
            }) { kind = it; amount = "" }
        } else SettingRow("提供方", toolLabel(provider))
        SettingsDivider()
        if (record?.topUps.orEmpty().isNotEmpty()) SettingRow("币种", value = currency)
        else ChoiceSetting("币种", currency, usageCurrencies, { it }) { currency = it }
    }
    Field(plan, { plan = it.take(100) }, "套餐名称")
    Field(amount, { amount = it.take(24) }, if (topup) "新增充值金额" else "订阅金额", KeyboardType.Decimal)
    if (topup) {
        Field(topupDate, { topupDate = it.take(10) }, "充值日期（YYYY-MM-DD）")
    } else {
        val units = mapOf("day" to "日", "week" to "周", "month" to "月", "year" to "年")
        ChoiceSetting("周期单位", interval, units.keys.toList(), { units[it].orEmpty() }) { interval = it }
        Field(intervalCount, { intervalCount = it.take(4) }, "每多少周期单位续费", KeyboardType.Number)
        Field(start, { start = it.take(10) }, "开始日期（YYYY-MM-DD）")
        Field(end, { end = it.take(10) }, "到期日期（可选）")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("自动续费")
            Switch(auto, { auto = it })
        }
    }
    Button({
        val patch = buildJsonObject {
            put("id", id)
            put("provider", provider)
            put("kind", kind)
            put("planName", plan.trim())
            put("currency", currency)
            if (topup && parsed != null && topupDay != null) {
                put("topUps", JsonArray(listOf(buildJsonObject {
                    put("date", topupDay.toString())
                    put("amountMinor", parsed)
                })))
            }
            if (!topup && parsed != null && count != null) {
                put("amountMinor", parsed)
                put("interval", interval)
                put("intervalCount", count)
                put("startDate", start)
                put("endDate", end.trim().ifBlank { null }?.let(::JsonPrimitive) ?: JsonNull)
                put("autoRenew", auto)
            }
        }
        save(patch)
    }, enabled = enabled && valid) { Text("保存订阅记录") }
    if (record != null) TextButton({ confirm = true }, enabled = enabled) { Text("删除订阅记录") }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("删除此订阅记录？") },
        text = { Text("确认后也会从 Hub 上的共享订阅列表移除。") },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
        confirmButton = { TextButton({ confirm = false; remove() }) { Text("删除") } })
}

@Composable
private fun Field(value: String, update: (String) -> Unit, label: String, type: KeyboardType = KeyboardType.Text) {
    OutlinedTextField(value, update, label = { Text(label) }, modifier = Modifier.fillMaxWidth(),
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = type))
}

@Composable
internal fun SubscriptionCostComparison(records: List<HubSubscription>, monthUsd: Double?) {
    val monthly = records.filter { it.kind == "subscription" }.mapNotNull { record ->
        val amount = record.amountMinor?.toDouble()?.div(100.0) ?: return@mapNotNull null
        val currency = record.currency ?: return@mapNotNull null
        val interval = when (record.interval) {
            "day" -> 365.2425 / 12
            "week" -> 365.2425 / (12 * 7)
            "month" -> 1.0
            "year" -> 1.0 / 12
            else -> return@mapNotNull null
        }
        currency to interval * amount / record.intervalCount.coerceAtLeast(1)
    }.groupBy({ it.first }, { it.second }).mapValues { (_, fees) -> fees.sum() }
    if (monthly.isEmpty() && monthUsd == null) return
    SettingsGroup {
        Column(Modifier.padding(12.dp)) {
            SettingsHeading("月度费用对照")
            LedgerLine("本月用量预估成本", money(monthUsd))
            monthly.forEach { (currency, amount) -> LedgerLine("月均订阅费", "$currency ${displayNumber(amount)}") }
        }
    }
}

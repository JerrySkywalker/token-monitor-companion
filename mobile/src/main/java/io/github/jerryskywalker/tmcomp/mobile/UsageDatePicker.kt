package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.Snapshot
import java.time.LocalDate

internal fun String?.asUsageDay(): LocalDate? =
    this?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UsageDatePicker(snapshot: Snapshot?, selected: String?, select: (String?) -> Unit) {
    val today = LocalDate.now()
    val yesterday = today.minusDays(1)
    val day = selected.asUsageDay()
    var open by rememberSaveable { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(day == yesterday, { select(yesterday.toString()) }, { Text("昨天") })
        FilterChip(day != null, { open = true }, { Text(day?.toString() ?: "选择日期") })
        if (day != null) TextButton({ select(null) }) { Text("回到时间范围") }
    }
    if (open) {
        val oldest = snapshot?.calendarRows()?.keys?.minOrNull().asUsageDay()
        val firstYear = listOfNotNull(oldest, day, today.minusYears(4)).min().year
        val dates = remember(today) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) =
                    LocalDate.ofEpochDay(Math.floorDiv(utcTimeMillis, 86_400_000L)) <= today

                override fun isSelectableYear(year: Int) = year <= today.year
            }
        }
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (day ?: yesterday).toEpochDay() * 86_400_000L,
            yearRange = firstYear..today.year,
            selectableDates = dates,
        )
        DatePickerDialog(onDismissRequest = { open = false }, confirmButton = {
            TextButton({
                state.selectedDateMillis?.let { select(LocalDate.ofEpochDay(Math.floorDiv(it, 86_400_000L)).toString()) }
                open = false
            }, enabled = state.selectedDateMillis != null) { Text("确定") }
        }, dismissButton = { TextButton({ open = false }) { Text("取消") } }) { DatePicker(state) }
    }
}

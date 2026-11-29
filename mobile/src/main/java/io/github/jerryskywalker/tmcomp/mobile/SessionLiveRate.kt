package io.github.jerryskywalker.tmcomp.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jerryskywalker.tmcomp.core.*
import java.time.Instant

internal data class SpeedObservation(val at: Long, val output: Long)
internal data class SpeedPoint(val at: Long, val rate: Double?)

internal fun outputSpeed(previous: SpeedObservation?, next: SpeedObservation): SpeedPoint {
    val seconds = (next.at - (previous?.at ?: next.at)) / 1000.0
    val difference = previous?.let { next.output - it.output }
    return SpeedPoint(next.at, difference?.takeIf { it >= 0 && seconds > 0.0 && seconds <= 90.0 }?.div(seconds))
}

@Composable
internal fun SessionLiveRate(snapshot: Snapshot?, session: SessionUsage, now: Instant) {
    if (snapshot == null || session.archived) return
    val devices = snapshot.collectors.filter { it.key in session.deviceKeys }
    if (devices.isEmpty()) return
    SettingsHeading("会话实时输出")
    devices.forEach { device ->
        key(session.key, device.key) {
            val row = snapshot.analytics?.deviceSessions?.get(device.key)?.get("today")?.rows
                ?.firstOrNull { it.key == session.key }
            val at = device.updatedAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
            val observation = at?.let { time -> row?.output?.let { SpeedObservation(time, it) } }
            var previous by remember { mutableStateOf<SpeedObservation?>(null) }
            var points by remember { mutableStateOf(emptyList<SpeedPoint>()) }
            LaunchedEffect(observation, snapshot.stale, device.stale) {
                if (snapshot.stale || device.stale || observation == null) {
                    previous = null
                    return@LaunchedEffect
                }
                if (observation.at <= (previous?.at ?: Long.MIN_VALUE)) return@LaunchedEffect
                val point = outputSpeed(previous, observation)
                previous = observation
                points = (points + point).takeLast(300).filter { it.at >= point.at - 300_000 }
            }
            val time = now.toEpochMilli()
            val active = !device.stale && !snapshot.stale && row?.sessionState(now) in
                setOf(SessionState.RUNNING, SessionState.WAITING, SessionState.ESTIMATED)
            val current = points.lastOrNull()?.rate?.takeIf { active && time - (at ?: 0) in 0..90_000 }
            LedgerLine(device.label, current?.let { "${displayNumber(it)} tok/s · ${displayNumber(it * 60)} tok/min" }
                ?: "等待连续来源观测")
            val visible = points.filter { time - it.at in 0..300_000 }
            if (visible.any { it.rate != null }) SpeedSparkline(visible, time)
        }
    }
}

@Composable
private fun SpeedSparkline(points: List<SpeedPoint>, now: Long) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(64.dp).semantics { contentDescription = "会话最近五分钟输出速率" }) {
        val max = (points.maxOfOrNull { it.rate ?: 0.0 } ?: 0.0).coerceAtLeast(1.0)
        fun point(at: Long, rate: Double) = Offset(
            ((at - (now - 300_000)) / 300_000f).coerceIn(0f, 1f) * size.width,
            size.height - (rate / max).toFloat() * (size.height - 3.dp.toPx()),
        )
        drawLine(grid, Offset(0f, size.height - 1), Offset(size.width, size.height - 1))
        points.zipWithNext().forEach { (left, right) ->
            val a = left.rate
            val b = right.rate
            if (a != null && b != null && right.at - left.at <= 90_000) drawLine(line, point(left.at, a), point(right.at, b), 2.dp.toPx())
        }
        points.forEach { item -> item.rate?.let { drawCircle(line, 2.dp.toPx(), point(item.at, it)) } }
    }
}

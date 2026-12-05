package io.github.jerryskywalker.tmcomp.core

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import java.time.Instant
import java.util.concurrent.TimeUnit

// Data Layer stores the latest items. Read them once after a burst rather than processing every callback.
inline fun <reified W : ListenableWorker> enqueueDataLayerSync(context: Context, name: String) {
    val request = OneTimeWorkRequest.Builder(W::class.java)
        .setInitialDelay(750, TimeUnit.MILLISECONDS)
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
}

fun Snapshot?.recentForBackground(minimumMillis: Long, now: Instant = Instant.now()): Boolean {
    if (this == null || stale) return false
    val age = runCatching { now.toEpochMilli() - Instant.parse(retrievedAt).toEpochMilli() }.getOrNull()
    return age != null && age in 0 until minimumMillis
}

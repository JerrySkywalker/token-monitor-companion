package io.github.jerryskywalker.tmcomp.core

import android.util.Log

object SyncPerf {
    fun mark(event: String) {
        if (runCatching { Log.isLoggable("TmCompSyncPerf", Log.DEBUG) }.getOrDefault(false)) {
            Log.d("TmCompSyncPerf", event)
        }
    }
}

package io.github.jerryskywalker.tmcomp.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanRetryTest {
    @Test
    fun retriesStartQuicklyAndBackOffAfterSustainedFailure() {
        assertEquals(1_000L, lanRetryDelay(0))
        assertTrue((0..9).all { lanRetryDelay(it) <= 8_000L })
        assertEquals(15_000L, lanRetryDelay(10))
        assertEquals(60_000L, lanRetryDelay(100))
    }
}

package io.github.jerryskywalker.tmcomp.core

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLanTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val id = UUID.randomUUID().toString()
    private val phone = UUID.randomUUID().toString()

    private fun offer(key: Byte) = PhoneLanOffer(phone, id, "192.168.1.1",
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { key }))

    @Test
    fun pairedWatchReceivesSnapshot() = runBlocking<Unit> {
        val snapshot = Snapshot(1, retrievedAt = "2026-11-23T00:00:00Z", stale = false,
            today = Period(tokens = 502), month = Period(tokens = 761), readings = emptyList(),
            collectors = listOf(Collector("a", "Alpha", Period(), Period()), Collector("b", "Beta", Period(), Period())))
        ServerSocket(0, 1, loopback).use { server ->
            for (keys in listOf(listOf("a", "b"), listOf("b", "a"))) {
                val job = async(Dispatchers.IO) {
                    server.accept().use {
                        servePhoneLan(it, { offer(7) }, {
                            PhoneLanData(snapshot.forWatch(null, collectorOrder = keys), refreshPending = keys.first() == "b")
                        })
                    }
                }
                val response = Socket(loopback, server.localPort).use { requestPhoneLan(it, offer(7)) }
                val received = response.snapshot
                assertEquals(keys.first() == "b", response.refreshPending)
                assertEquals(keys, received?.collectors?.map { it.key })
                assertEquals(snapshot.retrievedAt, received?.retrievedAt)
                assertEquals(snapshot.today, received?.today)
                job.await()
            }
        }
    }

    @Test
    fun legacyPhoneResponseDoesNotRequestAFollowUp() {
        assertFalse(wireJson.decodeFromString<PhoneLanData>("""{"snapshot":null}""").refreshPending)
    }

    @Test
    fun mismatchedPairingKeyCannotReadSnapshot() = runBlocking<Unit> {
        var readSnapshot = false
        ServerSocket(0, 1, loopback).use { server ->
            val job = async(Dispatchers.IO) {
                runCatching {
                    server.accept().use {
                        servePhoneLan(it, { offer(7) }) {
                            readSnapshot = true
                            PhoneLanData()
                        }
                    }
                }.isFailure
            }
            Socket(loopback, server.localPort).use { assertTrue(runCatching { requestPhoneLan(it, offer(9)) }.isFailure) }
            assertTrue(job.await())
            assertFalse(readSnapshot)
        }
    }
}

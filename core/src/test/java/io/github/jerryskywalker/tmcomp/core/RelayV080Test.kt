package io.github.jerryskywalker.tmcomp.core

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RelayV080Test {
    @Test fun streamRecoversFromRevisionMismatchWithoutApplyingPartialData() {
        val stream = RelayStream()
        stream.event("snapshot", """{"revision":4,"stats":{"periods":{"today":{"totalTokens":7,"models/one":8}},"devices":[{"deviceId":"test","receivedAt":"old"}]}}""")
        val delta = stream.event("delta", """{"baseRevision":4,"revision":5,"patch":[{"op":"replace","path":"/periods/today/totalTokens","value":0},{"op":"remove","path":"/periods/today/models~1one"},{"op":"add","path":"/devices/-","value":{"deviceId":"other"}}]}""")!!
        assertTrue(delta.contains(""""totalTokens":0"""))
        assertFalse(delta.contains("models/one"))
        assertThrows(IOException::class.java) {
            stream.event("delta", """{"baseRevision":5,"revision":6,"patch":[{"op":"replace","path":"/periods/today/totalTokens","value":99},{"op":"remove","path":"/bad"}]}""")
        }
        assertThrows(IOException::class.java) {
            stream.event("delta", """{"baseRevision":9,"revision":10,"patch":[]}""")
        }
        val fresh = stream.event("freshness", """{"baseRevision":5,"revision":6,"stats":{"updatedAt":"now","devices":[{"deviceId":"test","receivedAt":"new"}]}}""")!!
        assertTrue(fresh.contains(""""totalTokens":0"""))
        assertTrue(fresh.contains(""""receivedAt":"new""""))
        assertTrue(fresh.contains(""""deviceId":"other""""))
    }

    @Test fun fetchesOnlyACompleteDailySliceAndEncodesTheDeviceId() = runBlocking {
        val seen = mutableListOf<String>()
        withFixture({ target, _ ->
            seen += target
            when {
                "page=0" in target -> """{"rows":[["2026-11-30","sessions","codex:one",{"client":"codex","sessionId":"one","totalTokens":9,"title":"ephemeral"}]]}"""
                "page=1" in target -> """{"rows":[["2026-11-30","sessions","codex:two",{"client":"codex","sessionId":"two","totalTokens":13}]]}"""
                else -> """{"revision":"fixture-rev","observedAt":"2026-11-30T00:01:00Z","ranges":{"2026-11-30":{"start":"2026-11-30","end":"2026-11-30","totals":{"totalTokens":22},"sessions":2,"projects":0,"firstPage":0,"pageCount":2}}}"""
            }
        }) { port ->
            val hub = Hub(hubConnection("http://127.0.0.1:$port", "fixture", true))
            val snapshot = Snapshot(1, retrievedAt = Instant.EPOCH.toString(), stale = false,
                today = Period(22), month = Period(22), readings = emptyList(),
                relay = RelayCatalog(listOf(RelaySource("stable", "qa&source", "Fixture", "2026-11-30", "fixture-rev"))))
            val data = hub.relayPeriod(snapshot, "stable", RelayPeriod.TODAY, allowTitles = false)
            assertEquals(1, data.completeSources)
            assertEquals(1, data.pagedSources)
            assertEquals(listOf(9L, 13L), data.sessions.rows.map { it.tokens })
            assertTrue(data.sessions.rows.all { it.title == null })
            assertTrue(seen.all { "deviceId=qa%26source" in it && "daily=1" in it })
            assertEquals(3, seen.size)
        }
    }

    @Test fun keepsReadOnlyPublicWorkerCredentialsOutOfRequests() = runBlocking {
        val paths = mutableListOf<String>()
        val authorization = mutableListOf<String>()
        withFixture({ target, headers ->
            authorization += headers.filter { it.startsWith("Authorization:", ignoreCase = true) }
            paths += target
            """{"periods":{"today":{"totalTokens":0}}}"""
        }) { port ->
            val client = Hub(hubConnection("http://127.0.0.1:$port", "discarded", true, publicStats = true))
            assertEquals(0L, client.snapshot(includeAnalytics = true).today.tokens)
            val blocked = try { client.relayContent(); null } catch (failure: HubException) { failure }
            assertEquals(403, blocked?.status)
            assertTrue(authorization.isEmpty())
            assertEquals(listOf("/api/public/stats"), paths)
        }
    }

    private suspend fun withFixture(response: (String, List<String>) -> String, test: suspend (Int) -> Unit) {
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val fixture = thread(isDaemon = true, name = "relay-fixture") {
                while (!server.isClosed) {
                    val socket = try { server.accept() } catch (_: IOException) { break }
                    socket.use {
                        socket.soTimeout = 2_000
                        val input = socket.getInputStream().bufferedReader()
                        val target = input.readLine().split(' ')[1]
                        val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
                        val body = response(target, headers).encodeToByteArray()
                        val output = socket.getOutputStream()
                        output.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".encodeToByteArray())
                        output.write(body)
                        output.flush()
                    }
                }
            }
            try { test(server.localPort) }
            finally { server.close(); fixture.join(3_000) }
        }
    }
}

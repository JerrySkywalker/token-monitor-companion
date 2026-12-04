package io.github.jerryskywalker.tmcomp.core

import java.time.Instant
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedSnapshotTest {
    private val now = "2026-12-03T08:00:00Z"

    @Test fun snapshotMapsProviderWindowsAndOmitsPrivateFields() {
        val original = sample().copy(
            today = Period(0, null, tools = listOf(UsageEntry("opencode", "OpenCode", 250)),
                models = listOf(UsageEntry("model", "Model", 123, 0.25))),
            month = Period(400, 1.5),
            readings = listOf(
                quota("short", "opencode", "5h", "session", 300, 100.0),
                quota("month", "opencode", "Monthly", "billing", 43_200, 85.0),
                quota("other", "opencode", "Week", "weekly", 10_080, 30.0)
                    .copy(accountId = "private-second-account"),
                quota("gemini", "gemini", "Day", "daily", 1440, 0.0),
                quota("old", "cursor", "Daily", "day", 1440, 90.0).copy(boundaryAt = now),
                quota("balance", "cursor", "Credit", null, null, null).copy(kind = "balance"),
                quota("unknown", "codex", "Window", null, null, null).copy(boundaryAt = null),
                quota("unclassified", "codex", "Window", null, null, 90.0),
                quota("unlimited", "codex", "Daily", "day", 1440, 100.0).copy(unlimited = true),
            ),
            history = listOf(TrendDay("2026-12-03", 0, 0.0), TrendDay("2026-12-01", 92, null),
                TrendDay("2026-12-04", 99), TrendDay("bad input", 12)),
            collectors = listOf(Collector("private-collector", "private-machine", Period(250), Period(),
                updatedAt = now)),
        )
        val embedded = original.toEmbeddedSnapshot()
        assertEquals(Instant.parse(now).epochSecond, embedded.asOf)
        assertEquals(EmbeddedSnapshot.Totals(0, null), embedded.today)
        assertEquals(EmbeddedSnapshot.Totals(400, 1.5), embedded.month)
        assertEquals("opencode", embedded.tools.single().label)
        assertEquals(30, embedded.trend.size)
        assertEquals(listOf(92L, null, 0L), embedded.trend.takeLast(3).map { it.tokens })
        assertEquals("Device 1", embedded.devices.single().label)
        assertFalse(embedded.devices.single().stale)
        val quotas = embedded.limits.associateBy { it.label }
        assertEquals(setOf("opencode #1 5h", "opencode #1 Month", "opencode #2 Week", "gemini #1 Day",
            "cursor #1 Day"), quotas.keys)
        assertEquals(100.0, quotas.getValue("opencode #1 5h").pct)
        assertEquals(85.0, quotas.getValue("opencode #1 Month").pct)
        assertEquals(0.0, quotas.getValue("gemini #1 Day").pct)
        assertTrue(quotas.getValue("cursor #1 Day").stale)

        val bytes = embedded.encode()
        assertFalse(bytes.decodeToString().contains("private-"))
        assertEquals(embedded, wireJson.decodeFromString(EmbeddedSnapshot.serializer(), bytes.decodeToString()))
        assertArrayEquals(bytes, EmbeddedSnapshotTransfer.reassemble(EmbeddedSnapshotTransfer.frames(bytes, 1, 23)))
        // A synthetic interoperability fixture that can also be read by the C++ simulator.
        println("EMBEDDED_SNAPSHOT_V1=${bytes.decodeToString()}")
        val frames = EmbeddedSnapshotTransfer.frames(bytes, 0x1234, 247)
        println("EMBEDDED_FRAMES_V1=${frames.joinToString(",") { it.toHexString() }}")
    }

    @Test fun deviceNamesAreExplicitDisplayLabelsAndKeepUnicode() {
        val source = sample().copy(collectors = listOf(
            Collector("private-first-key", "  客厅\u0001  MacBook  ", Period(), Period()),
            Collector("private-second-key", "Device 42", Period(), Period()),
            Collector("private-third-key", "\u202E\n", Period(), Period()),
            Collector("private-fourth-key", "编".repeat(24) + "尾", Period(), Period()),
        ))
        val hidden = source.toEmbeddedSnapshot()
        assertEquals((1..4).map { "Device $it" }, hidden.devices.map { it.label })
        assertTrue(hidden.devices.none { it.named })

        val shown = source.toEmbeddedSnapshot(showDeviceNames = true)
        assertEquals(listOf("客厅 MacBook", "Device 42", "Device 3", "编".repeat(22)), shown.devices.map { it.label })
        assertEquals(listOf(true, true, false, true), shown.devices.map { it.named })
        val body = shown.encode().decodeToString()
        assertFalse(body.contains("private-"))
        assertEquals(shown, wireJson.decodeFromString(EmbeddedSnapshot.serializer(), body))
    }

    @Test fun collectorOrderAppliesBeforeBothWatchLimitsAndKeepsSnapshotTime() {
        val source = sample().copy(collectors = (1..13).map {
            Collector("key-$it", "Host $it", Period(it.toLong()), Period(), updatedAt = now)
        })
        val order = listOf("key-13", "missing", "key-2")
        val expected = listOf(13L, 2L, 1L) + (3L..11L)

        val wear = source.forWatch(null, collectorOrder = order)
        val system = PhonePacket("binding", "https://fixture.invalid", WatchConfig("watch", "Fixture Wear"), wear)
        val delivered = wireJson.decodeFromString<PhonePacket>(wireJson.encodeToString(PhonePacket.serializer(), system))
        assertEquals(expected, delivered.snapshot?.collectors?.map { it.today.tokens })
        assertEquals(source.retrievedAt, delivered.snapshot?.retrievedAt)
        assertEquals(source.today, delivered.snapshot?.today)

        val ble = source.toEmbeddedSnapshot(collectorOrder = order)
        assertEquals(expected, ble.devices.map { it.tokens })
        assertEquals(listOf("Device 13", "Device 2", "Device 1"), ble.devices.take(3).map { it.label })
        assertEquals(source.toEmbeddedSnapshot().copy(devices = ble.devices), ble)
        assertEquals("key-1", source.collectors.first().key)
        assertEquals("key-1", source.forWatch(null).collectors.first().key)
    }

    @Test fun snapshotBoundsAndInvalidNumbers() {
        val original = sample().copy(stale = true,
            today = Period(Long.MAX_VALUE, Double.NaN, tools = (0..14).map {
                UsageEntry("tool-$it", "Another name", it.toLong(), Double.POSITIVE_INFINITY)
            }),
            readings = (0..30).flatMap { i ->
                listOf(quota("short-$i", "provider$i", "Day", "day", 1440, 10.0),
                    quota("cycle-$i", "provider$i", "Week", "week", 10_080, 50.0))
            },
            collectors = (0..20).map { Collector("key-$it", "private-host", Period(), Period()) },
        )
        val embedded = original.toEmbeddedSnapshot()
        assertTrue(embedded.stale)
        assertNull(embedded.today.tokens)
        assertNull(embedded.today.cost)
        assertEquals(listOf(14L, 13L, 12L, 11L), embedded.tools.map { it.tokens })
        assertTrue(embedded.tools.all { it.cost == null })
        assertEquals(12, embedded.limits.size)
        assertEquals(12, embedded.limitsMore.size)
        assertEquals(mapOf("day" to 12, "week" to 12), (embedded.limits + embedded.limitsMore)
            .also { assertTrue(it.all { row -> row.stale }) }.groupingBy { it.period }.eachCount())
        assertEquals(12, embedded.devices.size)
        assertTrue(embedded.devices.all { it.stale })
        assertTrue(embedded.encode().size < EmbeddedSnapshotTransfer.MAX_SNAPSHOT_BYTES)
        assertThrows(IllegalArgumentException::class.java) { original.copy(retrievedAt = "invalid").toEmbeddedSnapshot() }
    }

    @Test fun transferMatchesLittleEndianGoldenBytes() {
        val frames = EmbeddedSnapshotTransfer.frames("123456789".encodeToByteArray(), 0x1234, 23)
        assertArrayEquals(byteArrayOf(1, 1, 0x34, 0x12, 9, 0, 0x26, 0x39, 0xf4.toByte(), 0xcb.toByte()), frames[0])
        assertArrayEquals(byteArrayOf(1, 2, 0x34, 0x12, 0, 0) + "123456789".encodeToByteArray(), frames[1])
        assertArrayEquals(byteArrayOf(1, 3, 0x34, 0x12), frames[2])
    }

    @Test fun statusReportsOnlyAcceptedSnapshotsAndUnsignedRefreshCounter() {
        val bytes = byteArrayOf(1, 1, 2, 0x34, 0x12, -2, -1, -1, -1)
        val status = EmbeddedSnapshotTransfer.status(bytes)
        assertTrue(status.phoneSource)
        assertEquals(EmbeddedSnapshotTransfer.Receipt.APPLIED, status.receipt)
        assertEquals(0x1234, status.sequence)
        assertEquals(0xfffffffeL, status.refresh)
        for (bad in listOf(bytes.copyOf(8), bytes.copyOf().also { it[0] = 2 },
            bytes.copyOf().also { it[1] = 2 }, bytes.copyOf().also { it[2] = 4 })) {
            assertThrows(IllegalArgumentException::class.java) { EmbeddedSnapshotTransfer.status(bad) }
        }
    }

    @Test fun transferRespectsMtuAndRejectsMalformedSequences() {
        val payload = ByteArray(8192) { it.toByte() }
        for (mtu in listOf(23, 64, 247, 517)) {
            val frames = EmbeddedSnapshotTransfer.frames(payload, 65_535, mtu)
            assertTrue(frames.all { it.size <= minOf(mtu - 3, 512) })
            assertArrayEquals(payload, EmbeddedSnapshotTransfer.reassemble(frames))
        }
        val frames = EmbeddedSnapshotTransfer.frames(payload, 3, 247)
        val corrupted = frames.toMutableList().apply { this[1] = this[1].copyOf().also { it[6] = 42 } }
        val mixed = frames.toMutableList().apply { this[1] = this[1].copyOf().also { it[2] = 4 } }
        val reordered = frames.toMutableList().apply { this[1] = frames[2]; this[2] = frames[1] }
        val incompatible = frames.toMutableList().apply { this[0] = this[0].copyOf().also { it[0] = 2 } }
        for (invalid in listOf(corrupted, mixed, reordered, incompatible, frames.take(6),
            frames.take(2) + frames.drop(1), frames.take(1) + frames.drop(2), frames.dropLast(2) + frames.last())) {
            assertThrows(IllegalArgumentException::class.java) { EmbeddedSnapshotTransfer.reassemble(invalid) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            EmbeddedSnapshotTransfer.frames(ByteArray(8193), 3, 247)
        }
    }

    private fun sample() = Snapshot(1, retrievedAt = now, stale = false, today = Period(), month = Period(),
        readings = emptyList())

    private fun quota(id: String, provider: String, title: String, window: String?, minutes: Long?, percent: Double?) =
        Reading(id, provider, account = "private-account", label = title, kind = "quota",
            remainingPercent = percent, boundaryAt = "2026-12-04T08:00:00Z", windowKind = window,
            windowMinutes = minutes, accountId = "private-account-id")
}

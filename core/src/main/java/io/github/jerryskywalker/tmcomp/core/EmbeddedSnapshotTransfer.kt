package io.github.jerryskywalker.tmcomp.core

import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.UUID
import java.util.zip.CRC32

/** Version 1 snapshot frames carried in acknowledged GATT writes. */
object EmbeddedSnapshotTransfer {
    const val MAX_SNAPSHOT_BYTES = 8192
    val SERVICE: UUID = UUID.fromString("8ab50001-b091-42fc-b54f-c04e09de9dac")
    val DATA_WRITE: UUID = UUID.fromString("8ab50002-b091-42fc-b54f-c04e09de9dac")
    val STATUS_READ: UUID = UUID.fromString("8ab50003-b091-42fc-b54f-c04e09de9dac")
    private const val VERSION = 1
    private const val START = 1
    private const val DATA = 2
    private const val COMMIT = 3
    private const val HEADER = 4
    private const val START_SIZE = HEADER + 2 + 4
    private const val DATA_HEADER = HEADER + 2
    private const val MAX_WRITE_SIZE = 512

    enum class Receipt { IDLE, PENDING, APPLIED, REJECTED }

    data class Status(val phoneSource: Boolean, val receipt: Receipt, val sequence: Int, val refresh: Long)

    fun status(bytes: ByteArray): Status {
        require(bytes.size == 9 && bytes[0].toInt() == VERSION) { "Incompatible StopWatch status version" }
        require(bytes[1].toInt() in 0..1 && bytes[2].toInt() in Receipt.entries.indices)
        val tail = ByteBuffer.wrap(bytes, 3, 6).order(LITTLE_ENDIAN)
        return Status(bytes[1].toInt() == 1, Receipt.entries[bytes[2].toInt()], tail.readU16(),
            tail.int.toLong() and 0xffffffffL)
    }

    fun frames(snapshot: ByteArray, sequence: Int, mtu: Int): List<ByteArray> {
        require(snapshot.size in 1..MAX_SNAPSHOT_BYTES)
        require(sequence in 0..65_535)
        require(mtu in 23..517)
        val chunkSize = minOf(mtu - 3, MAX_WRITE_SIZE) - DATA_HEADER
        return buildList {
            add(frame(START_SIZE, START, sequence).putShort(snapshot.size.toShort()).putInt(crc(snapshot)).array())
            for (offset in snapshot.indices step chunkSize) {
                val size = minOf(chunkSize, snapshot.size - offset)
                add(frame(DATA_HEADER + size, DATA, sequence)
                    .putShort(offset.toShort()).put(snapshot, offset, size).array())
            }
            add(frame(HEADER, COMMIT, sequence).array())
        }
    }

    /** Reference decoder. Malformed, partial or mixed transfers never return a snapshot. */
    fun reassemble(frames: List<ByteArray>): ByteArray {
        require(frames.size in 3..MAX_SNAPSHOT_BYTES + 2)
        val start = frames.first().reader(START, START_SIZE, START_SIZE)
        val sequence = start.readU16()
        val size = start.readU16()
        val expectedCrc = start.int
        require(size in 1..MAX_SNAPSHOT_BYTES)
        val snapshot = ByteArray(size)
        var offset = 0
        for (i in 1 until frames.lastIndex) {
            val chunk = frames[i].reader(DATA, DATA_HEADER + 1, MAX_WRITE_SIZE)
            require(chunk.readU16() == sequence && chunk.readU16() == offset)
            val bytes = chunk.remaining()
            require(bytes <= size - offset)
            chunk.get(snapshot, offset, bytes)
            offset += bytes
        }
        val commit = frames.last().reader(COMMIT, HEADER, HEADER)
        require(commit.readU16() == sequence && offset == size && crc(snapshot) == expectedCrc)
        return snapshot
    }

    private fun frame(size: Int, opcode: Int, sequence: Int): ByteBuffer =
        ByteBuffer.allocate(size).order(LITTLE_ENDIAN)
            .put(VERSION.toByte()).put(opcode.toByte()).putShort(sequence.toShort())

    private fun ByteArray.reader(opcode: Int, min: Int, max: Int): ByteBuffer {
        require(size in min..max && this[0].toInt() == VERSION && this[1].toInt() == opcode)
        return ByteBuffer.wrap(this).order(LITTLE_ENDIAN).apply { position(2) }
    }

    private fun ByteBuffer.readU16() = short.toInt() and 0xffff
    private fun crc(bytes: ByteArray) = CRC32().apply { update(bytes) }.value.toInt()
}

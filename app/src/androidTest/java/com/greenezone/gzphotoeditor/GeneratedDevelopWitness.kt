package com.greenezone.gzphotoeditor

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.math.abs

/** Single worker, bounded compressed pages and one independent, forward-only decoded row. */
internal class GeneratedDevelopWitness(
    private val report: (String, Int) -> Unit
) : OutputStream() {
    private companion object {
        const val PAGE = 65536
        const val LIMIT = 88 * 1024 * 1024
        const val INTERVAL = 4 * 1024 * 1024
        const val ROW = 1 + 4752 * 6
        const val IDAT = 0x49444154
        const val END = 0x49454e44
    }

    private val pages = ArrayList<ByteArray>()
    private val single = ByteArray(1)
    private var closed = false
    private var released = false
    private var payloadEnd = 0
    var size = 0
        private set

    override fun write(value: Int) {
        single[0] = value.toByte()
        write(single, 0, 1)
    }

    override fun write(data: ByteArray, off: Int, len: Int) {
        check(!closed && !released && off >= 0 && len >= 0 && off <= data.size - len)
        check(len <= LIMIT - size)
        val before = size
        while (size - before < len) {
            val at = size % PAGE
            if (at == 0) pages.add(ByteArray(PAGE))
            val count = minOf(PAGE - at, len - (size - before))
            data.copyInto(pages.last(), at, off + (size - before), off + (size - before) + count)
            size += count
        }
        // #519 writes signature, IHDR, sRGB and gAMA in 62 bytes, then the first IDAT.
        if (before < 62 && size >= 62) report("HEADER", size)
        if (before < 70 && size >= 70) {
            val first = word(62)
            check(first in 1..16384 && word(66) == IDAT)
            payloadEnd = 70 + first
        }
        if (payloadEnd > 0 && before < payloadEnd && size >= payloadEnd) report("IDAT", size)
        if (size / INTERVAL != before / INTERVAL) report("PROGRESS", size)
    }

    override fun close() {
        closed = true
    }

    fun release() {
        check(!released)
        close()
        pages.clear()
        size = 0
        released = true
        check(pages.isEmpty() && closed)
    }

    private fun octet(index: Int): Int {
        check(index in 0 until size)
        return pages[index / PAGE][index % PAGE].toInt() and 255
    }

    private fun word(index: Int): Int = (octet(index) shl 24) or (octet(index + 1) shl 16) or
        (octet(index + 2) shl 8) or octet(index + 3)

    fun verify(active: () -> Unit) {
        check(closed && !released && payloadEnd in 71 until size)
        val inflater = Inflater()
        var first: Throwable? = null
        try {
            verifyStream(inflater, active)
        } catch (failure: Throwable) {
            first = failure
            throw failure
        } finally {
            try {
                inflater.end()
            } catch (ending: Throwable) {
                val cause = first
                if (cause == null) throw ending
                cause.addSuppressed(ending)
            }
        }
    }

    private fun verifyStream(inflater: Inflater, active: () -> Unit) {
        val signature = intArrayOf(137, 80, 78, 71, 13, 10, 26, 10)
        signature.forEachIndexed { i, expected -> check(octet(i) == expected) }
        var cursor = 8
        var chunks = 0
        var compressed = 0
        var rows = 0
        var used = 0
        var seen = 0
        val crc = CRC32()
        val transfer = ByteArray(16384)
        val row = ByteArray(ROW)
        while (true) {
            active()
            check(cursor <= size - 12)
            val length = word(cursor)
            val type = word(cursor + 4)
            check(length in 0..transfer.size && length <= size - cursor - 12)
            crc.reset()
            for (i in 4..7) crc.update(octet(cursor + i))
            cursor += 8
            var copied = 0
            while (copied < length) {
                val at = cursor % PAGE
                val amount = minOf(length - copied, PAGE - at)
                pages[cursor / PAGE].copyInto(transfer, copied, at, at + amount)
                copied += amount
                cursor += amount
            }
            crc.update(transfer, 0, length)
            check(crc.value.toInt() == word(cursor))
            cursor += 4
            when (chunks++) {
                0 -> check(type == 0x49484452 && length == 13 &&
                    transfer.copyOf(13).contentEquals(byteArrayOf(0, 0, 18, -112, 0, 0, 12, 96, 16, 2, 0, 0, 0)))
                1 -> check(type == 0x73524742 && length == 1 && transfer[0] == 0.toByte())
                2 -> check(type == 0x67414d41 && length == 4 && word(cursor - 8) == 45455)
                else -> {
                    if (type == END) {
                        check(length == 0 && cursor == size && compressed > 0)
                        check(inflater.finished() && inflater.remaining == 0 && !inflater.needsDictionary())
                        check(rows == 3168 && used == 0 && rows * ROW == 90_329_184)
                        check(seen == points.size)
                        active()
                        return
                    }
                    check(type == IDAT && length > 0 && !inflater.finished() && inflater.needsInput())
                    compressed += length
                    inflater.setInput(transfer, 0, length)
                    while (true) {
                        active()
                        val count = inflater.inflate(row, used, ROW - used)
                        check(!inflater.needsDictionary())
                        if (count > 0) {
                            check(rows < 3168)
                            used += count
                            if (used == ROW) {
                                check(row[0] == 0.toByte())
                                seen += samples(rows, row)
                                rows++
                                used = 0
                            }
                        }
                        if (inflater.finished()) {
                            check(inflater.remaining == 0)
                            break
                        }
                        if (inflater.needsInput()) break
                        check(count > 0)
                    }
                }
            }
        }
    }

    // Independent pre-output predictions for the contract lattice. x, y, R, G, B.
    private val points = arrayOf(
        intArrayOf(2352, 1584, 39733, 47784, 48253),
        intArrayOf(1543, 1584, 45160, 44946, 45205),
        intArrayOf(1544, 1584, 45584, 44335, 45243),
        intArrayOf(1545, 1584, 45699, 44388, 44712),
        intArrayOf(3158, 1584, 47032, 45355, 43856),
        intArrayOf(3159, 1584, 45036, 46845, 44330),
        intArrayOf(3160, 1584, 45248, 46594, 45884),
        intArrayOf(410, 322, 47639, 45779, 44123),
        intArrayOf(4319, 2857, 43094, 47081, 47998),
        intArrayOf(4383, 427, 42827, 43346, 45207),
        intArrayOf(274, 2792, 47735, 47601, 45788),
        intArrayOf(0, 0, 0, 0, 0),
        intArrayOf(4751, 3167, 0, 0, 0)
    )

    private fun samples(y: Int, row: ByteArray): Int {
        var hits = 0
        for (point in points) {
            if (point[1] != y) continue
            for (c in 0..2) {
                val index = 1 + 6 * point[0] + 2 * c
                val actual = ((row[index].toInt() and 255) shl 8) or (row[index + 1].toInt() and 255)
                check(abs(actual - point[2 + c]) <= 2) { "Generated sample x=${point[0]} y=$y channel=$c" }
            }
            hits++
        }
        return hits
    }
}

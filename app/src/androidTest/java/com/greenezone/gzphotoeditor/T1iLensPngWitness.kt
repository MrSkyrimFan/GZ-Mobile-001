package com.greenezone.gzphotoeditor

import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * Independent witness for the calibrated, original-size T1i sRGB PNG16 route.
 * Run on the host's blocking I/O thread. Both cutoffs are absolute elapsedRealtime
 * deadlines. This witness borrows the files, never writes or retires them, and
 * keeps only the original's identity and sparse expectations between calls.
 */
internal class T1iLensPngWitness private constructor(
    private val original: File,
    private val identity: Pin,
    private val plan: T1iLensReference.Plan
) {
    companion object {
        private const val WIDTH = 4752
        private const val HEIGHT = 3168
        private const val SITES = 351
        private const val PAYLOAD = 16 * 1024
        // 90,329,184 uncompressed bytes plus Deflate and PNG framing overhead.
        private const val MAX_PNG = 96L * 1024 * 1024
        private val header = ByteBuffer.allocate(13).putInt(WIDTH).putInt(HEIGHT)
            .put(16).put(2).put(0).put(0).put(0).array()

        fun prepare(input: File, cutoffMs: Long): T1iLensPngWitness {
            val clock = Deadline(cutoffMs)
            val pin = clock.path(input)
            check(pin.size == T1iLensReference.LENGTH.toLong()) { "T1i original length" }
            val plan = clock.withFile(input, pin) { reader ->
                val bytes = ByteArray(T1iLensReference.LENGTH)
                reader.fill(bytes)
                reader.eof()
                T1iLensReference.prepare(bytes) { clock.tick("reference") }
            }
            clock.tick("prepare complete")
            return T1iLensPngWitness(input, pin, plan)
        }
    }

    fun verify(output: File, cutoffMs: Long) {
        val clock = Deadline(cutoffMs)
        check(clock.path(original) == identity) { "T1i original replaced" }
        val destination = clock.path(output)
        check(destination.dev != identity.dev || destination.ino != identity.ino) { "T1i output aliases source" }
        check(destination.size in 1L..MAX_PNG) { "T1i PNG length" }
        clock.withFile(output, destination) { reader ->
            Png(reader, clock, plan).verify()
            // The original must still be the exact registered file at delivery.
            clock.withFile(original, identity) { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                val block = ByteArray(PAYLOAD)
                var left = T1iLensReference.LENGTH
                while (left > 0) {
                    val count = minOf(left, block.size)
                    input.fill(block, count)
                    digest.update(block, 0, count)
                    left -= count
                }
                input.eof()
                val seen = digest.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
                check(seen == T1iLensReference.DIGEST) { "T1i original content changed" }
            }
        }
        check(clock.path(original) == identity) { "T1i final original identity" }
        clock.tick("verification complete")
    }

    private data class Pin(
        val dev: Long, val ino: Long, val size: Long,
        val modified: Long, val modifiedNs: Long, val changed: Long, val changedNs: Long
    )

    private class Deadline(private val cutoff: Long) {
        fun tick(phase: String) {
            check(!Thread.currentThread().isInterrupted) { "T1i interrupted during $phase" }
            val now = SystemClock.elapsedRealtime()
            check(now < cutoff) { "T1i deadline during $phase at $now, cutoff $cutoff" }
        }

        private fun pin(stat: StructStat): Pin {
            tick("stat result")
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L) { "T1i file type or links" }
            return Pin(stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec,
                stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec)
        }

        fun path(file: File): Pin {
            tick("path identity")
            return pin(Os.lstat(file.absolutePath))
        }

        fun <T> withFile(file: File, expected: Pin, block: (Reader) -> T): T {
            check(path(file) == expected) { "T1i changed before open" }
            tick("open")
            val fd = Os.open(file.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
                OsConstants.O_NONBLOCK, 0)
            val result = Reader(fd, expected.size, this).use { reader ->
                tick("opened")
                check(pin(Os.fstat(fd)) == expected && path(file) == expected) { "T1i opened file changed" }
                val item = block(reader)
                tick("final identity")
                check(pin(Os.fstat(fd)) == expected && path(file) == expected) { "T1i changed during read" }
                item
            }
            check(path(file) == expected) { "T1i changed at close" }
            return result
        }
    }

    private class Reader(
        private val fd: FileDescriptor, private var remaining: Long, private val clock: Deadline
    ) : Closeable {
        fun fill(bytes: ByteArray, count: Int = bytes.size) {
            check(count in 0..bytes.size && count <= remaining) { "T1i input truncated" }
            var offset = 0
            while (offset < count) {
                val ask = minOf(count - offset, PAYLOAD)
                clock.tick("read")
                val got = Os.read(fd, bytes, offset, ask)
                clock.tick("read result")
                check(got in 1..ask) { "T1i short file or stalled read" }
                remaining -= got.toLong()
                offset += got
            }
        }

        fun eof() {
            check(remaining == 0L) { "T1i unexpected suffix" }
            clock.tick("EOF")
            val extra = Os.read(fd, ByteArray(1), 0, 1)
            clock.tick("EOF result")
            check(extra == 0) { "T1i file grew during read" }
        }

        override fun close() = Os.close(fd)
    }

    private class Png(
        private val source: Reader, private val clock: Deadline, private val plan: T1iLensReference.Plan
    ) {
        private val word = ByteArray(4)
        private val payload = ByteArray(PAYLOAD)
        private val points = plan.points
        private val codes = IntArray(SITES * 3)
        private val row = ByteArray(1 + WIDTH * 6)
        private var used = 0
        private var rows = 0
        private var captured = 0

        private fun int(): Int {
            source.fill(word)
            return ByteBuffer.wrap(word).int
        }

        private fun chunk(type: String, exact: ByteArray? = null): Int {
            clock.tick(type)
            val length = int()
            if (exact == null) check(length in 1..PAYLOAD) { "T1i IDAT length" }
            else check(length == exact.size) { "T1i $type length" }
            source.fill(word)
            check(word.contentEquals(type.toByteArray(Charsets.US_ASCII))) { "T1i expected $type" }
            val crc = CRC32()
            crc.update(word)
            source.fill(payload, length)
            crc.update(payload, 0, length)
            check(int() == crc.value.toInt()) { "T1i $type CRC" }
            if (exact != null) check(exact.indices.all { payload[it] == exact[it] }) { "T1i $type value" }
            clock.tick(type)
            return length
        }

        private fun collect() {
            // The registered writer always emits filter None, even on later rows.
            check(row[0] == 0.toByte()) { "T1i unexpected filter at row $rows" }
            while (captured < points.size && points[captured].y == rows) {
                val p = points[captured]
                check(p.x in 0 until WIDTH && (captured == 0 || points[captured - 1].y < rows ||
                    points[captured - 1].x < p.x)) { "T1i sample order" }
                var i = 1 + p.x * 6
                repeat(3) { c ->
                    codes[3 * captured + c] = (row[i].toInt() and 255) * 256 + (row[i + 1].toInt() and 255)
                    i += 2
                }
                captured++
            }
            rows++
            used = 0
        }

        private fun pixels(z: Inflater) {
            do {
                val length = chunk("IDAT")
                z.setInput(payload, 0, length)
                while (true) {
                    clock.tick("inflate")
                    val count = z.inflate(row, used, row.size - used)
                    clock.tick("inflate result")
                    check(!z.needsDictionary()) { "T1i unexpected zlib dictionary" }
                    if (count > 0) {
                        check(rows < HEIGHT) { "T1i extra decompressed bytes" }
                        used += count
                        if (used == row.size) collect()
                    }
                    if (z.finished()) break
                    if (count == 0) {
                        check(z.needsInput()) { "T1i stalled zlib stream" }
                        break
                    }
                }
                check(z.remaining == 0) { "T1i compressed suffix" }
                check(z.finished() || length == PAYLOAD) { "T1i short interior IDAT" }
            } while (!z.finished())
            check(rows == HEIGHT && used == 0 && captured == SITES) { "T1i incomplete PNG rows or samples" }
        }

        fun verify() {
            check(points.size == SITES) { "T1i expectation count" }
            val signature = ByteArray(8)
            source.fill(signature)
            check(signature.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) { "T1i PNG signature" }
            chunk("IHDR", header)
            chunk("sRGB", byteArrayOf(0))
            chunk("gAMA", ByteBuffer.allocate(4).putInt(45455).array())
            // Original-size sRGB uses writeDevelopedPng with no rights packet.
            // A sized export's iTXt, a different profile or any extra chunk fails.
            val inflater = Inflater()
            Closeable { inflater.end() }.use { pixels(inflater) }
            chunk("IEND", ByteArray(0))
            source.eof()
            var index = 0
            plan.verify { x, y, c ->
                clock.tick("sample")
                val point = points[index / 3]
                check(point.x == x && point.y == y && c == index % 3) { "T1i expectation order" }
                codes[index++]
            }
            check(index == codes.size) { "T1i sample coverage" }
            clock.tick("sample verification")
        }
    }
}

package com.greenezone.gzphotoeditor

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.junit.Test
import org.junit.runner.RunWith

/** Full output geometry with synthetic rows. No input image, editor, picker or file. */
@RunWith(AndroidJUnit4::class)
class AndroidRegularLinearWriterTest {
    private companion object {
        const val W = 4752
        const val H = 3168
        const val ROW = 1 + 6 * W
        const val CAP = 4 * 1024 * 1024
        const val IDAT = 0x49444154
    }

    private class Capture : OutputStream() {
        private val data = ByteArray(CAP)
        var size = 0
            private set
        var closed = false
            private set

        override fun write(b: Int) {
            check(!closed && size < CAP) { "Single write closed=$closed bytes=$size" }
            data[size++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            check(!closed && len in 0..(CAP - size)) { "Block closed=$closed bytes=$size count=$len" }
            b.copyInto(data, size, off, off + len)
            size += len
        }

        override fun close() {
            closed = true
        }

        fun reader(): DataInputStream {
            check(closed && size > 0) { "Read closed=$closed bytes=$size" }
            return DataInputStream(ByteArrayInputStream(data, 0, size))
        }
    }

    private class Progress(val end: Long) {
        var phase = "setup"
        var sent = 0
        var rows = 0
        var chunks = 0
        fun status() = "$phase sent=$sent checked=$rows chunks=$chunks leftMs=" +
            (end - SystemClock.elapsedRealtime())

        fun guard() {
            check(!Thread.currentThread().isInterrupted && SystemClock.elapsedRealtime() < end) { status() }
        }

        fun mark(label: String) {
            phase = label
            guard()
            Log.i("GZ_R08_WRITER", status())
            guard()
        }
    }

    private fun inputs(): Array<FloatArray> {
        val levels = intArrayOf(
            0,145,146, 16,128,160, 64,256,1024, 4096,8192,16384,
            32768,46340,46341, 49152,65536,131072, 144,152,12000, 46339,11796,1
        )
        return Array(2) { parity ->
            FloatArray(3 * W) { i -> levels[3 * (((i / 3) and 7) xor parity) + i % 3] / 65536f }
        }
    }

    private fun put(row: ByteArray, offset: Int, code: Int) {
        row[offset] = (code ushr 8).toByte()
        row[offset + 1] = code.toByte()
    }

    // Independently frozen big-endian RGB16, pair-swapped on odd scanlines.
    private fun expected(): Array<ByteArray> {
        val codes = intArrayOf(
            0,2649,2667, 292,2339,2911, 1169,4321,10517, 21556,29981,41227,
            56238,65534,65535, 65535,65535,65535, 2631,2773,35772, 65534,35491,18
        )
        return Array(2) { parity ->
            val order = if (parity == 0) intArrayOf(0,1,2,3,4,5,6,7) else intArrayOf(1,0,3,2,5,4,7,6)
            val row = ByteArray(ROW)
            for (x in 1 until W) for (c in 0..2) {
                put(row, 1 + 6 * x + 2 * c, codes[3 * order[x % 8] + c])
            }
            put(row, 5, 65534)
            row
        }
    }

    private fun verify(input: DataInputStream, z: Inflater, p: Progress) {
        p.mark("header")
        val payload = ByteArray(16384)
        val crc = CRC32()
        fun chunk(length: Int, type: Int) {
            check(length in 0..payload.size) { "Chunk length $length" }
            input.readFully(payload, 0, length)
            crc.reset()
            for (shift in 24 downTo 0 step 8) crc.update(type ushr shift)
            crc.update(payload, 0, length)
            check(input.readInt() == crc.value.toInt()) { "Chunk CRC" }
        }
        fun exact(type: Int, bytes: ByteArray) {
            val length = input.readInt()
            check(input.readInt() == type && length == bytes.size) { "Expected chunk $type length=$length" }
            chunk(length, type)
            check(bytes.contentEquals(payload.copyOf(length))) { "Chunk data $type" }
        }
        check(input.readLong() == -8552249625308161526L) { "PNG signature" }
        exact(0x49484452, byteArrayOf(0,0,18,-112, 0,0,12,96, 16,2,0,0,0))
        exact(0x73524742, byteArrayOf(0))
        exact(0x67414d41, byteArrayOf(0,0,-79,-113))
        val rows = expected()
        val marker = IntArray(64) { (65535.0 * 12.92 * sqrt(2.0) * 2 * it / 65536.0).roundToInt() }
        val actual = ByteArray(ROW)
        var used = 0
        var compressed = 0L
        p.mark("inflate")
        while (true) {
            p.guard()
            val length = input.readInt()
            val type = input.readInt()
            if (type == 0x49454e44) {
                check(length == 0) { "IEND length=$length" }
                chunk(length, type)
                break
            }
            check(type == IDAT && length > 0) { "Expected positive IDAT length=$length" }
            check(compressed % payload.size == 0L && p.chunks < CAP / payload.size) { "IDAT layout" }
            check(!z.finished() && z.needsInput()) { "Unexpected extra input" }
            chunk(length, type)
            p.chunks++
            compressed += length
            z.setInput(payload, 0, length)
            while (!z.finished() && !z.needsInput()) {
                p.guard()
                val before = z.remaining
                val n = z.inflate(actual, used, ROW - used)
                check(!z.needsDictionary()) { "Zlib dictionary" }
                check(n > 0 || z.finished() || z.remaining < before) { "Stalled inflate" }
                check(p.rows < H || n == 0) { "Excess scan data" }
                used += n
                if (used == ROW) {
                    val y = p.rows
                    val want = rows[y % 2]
                    put(want, 1, marker[y % 64])
                    put(want, 3, marker[y / 64])
                    check(actual.contentEquals(want)) { "RGB16 row=$y byte=" +
                        actual.indices.first { actual[it] != want[it] } }
                    p.rows++
                    used = 0
                    if (p.rows % 1024 == 0) p.mark("inflate")
                }
            }
            check(z.remaining == 0) { "Trailing compressed bytes" }
        }
        check(p.chunks > 0 && z.finished()) { "Missing or incomplete zlib" }
        check(z.bytesRead == compressed) { "Unread compressed bytes" }
        check(p.rows == H && used == 0) { "Incomplete scan bytes=$used" }
        check(z.bytesWritten == 90_329_184L) { "Inflated bytes=" + z.bytesWritten }
        check(input.read() == -1) { "Data after IEND" }
        p.guard()
        p.mark("verified")
    }

    @Test fun fullSizeOpaqueSrgbMatchesStreamedLinearRows() {
        val p = Progress(SystemClock.elapsedRealtime() + 90_000L)
        var sink: Capture? = null
        var reader: DataInputStream? = null
        var decoder: Inflater? = null
        var first: Throwable? = null
        fun record(error: Throwable, step: String) {
            val prior = first
            if (prior == null) first = error else if (error !== prior) prior.addSuppressed(error)
            error.addSuppressed(AssertionError("Linear writer $step " + p.status()))
        }
        try {
            val capture = Capture()
            sink = capture
            val pair = inputs()
            p.mark("encode")
            val info = PrecisionPng16.writeLinearSrgb(
                W, H, capture, false, .50f, p::guard, RegularPrecisionFormat.CANON_500D_CR2
            ) { y, row ->
                p.guard()
                check(y == p.sent && y in 0 until H) { "Unexpected source row=$y" }
                check(row.size == 3 * W) { "Source row length=" + row.size }
                pair[y and 1].copyInto(row)
                row[0] = (2 * (y % 64)) / 65536f
                row[1] = (2 * (y / 64)) / 65536f
                row[2] = 46340 / 65536f
                p.sent++
                if (p.sent % 1024 == 0) p.mark("encode")
                p.guard()
            }
            p.guard()
            check(p.sent == H && !capture.closed) { "Rows or stream ownership" }
            capture.close()
            check(info == PrecisionPng16.Info(W, H, false, 0, PrecisionTiff16.ColorSpace.SRGB)) {
                "Unexpected writer info $info"
            }
            p.mark("encoded")
            val input = capture.reader()
            reader = input
            val z = Inflater()
            decoder = z
            verify(input, z, p)
            p.guard()
        } catch (error: Throwable) {
            record(error, "action")
        } finally {
            val stop = minOf(p.end, SystemClock.elapsedRealtime()) + 15_000L
            fun retire(step: String, release: () -> Unit) {
                try {
                    release()
                    val left = stop - SystemClock.elapsedRealtime()
                    check(left > 0L) { "Retirement $step leftMs=$left" }
                } catch (error: Throwable) {
                    record(error, step)
                }
            }
            retire("inflater") { decoder?.end() }
            retire("input") { reader?.close() }
            retire("capture") { if (sink?.closed == false) sink?.close() }
            retire("finish") {
                check(!Thread.currentThread().isInterrupted) { "Interrupted during retirement" }
                Log.i("GZ_R08_WRITER", "retiring priorFailure=" + (first != null) + " " + p.status())
            }
        }
        first?.let { throw it }
    }
}

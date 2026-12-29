package com.greenezone.gzphotoeditor

import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * Independent read-only witness for #520's original-size, opaque, uncredited
 * generated 30D sRGB delivery. This accepts the writer's exact PNG subset.
 * The caller verifies successful publication, closed writer, original destination
 * identity and exclusive custody. The three owner observations bracket delivery.
 * Keep the live guard in force during the read and through the caller's return.
 */
internal object V15DecodedReference {
    private const val WIDTH = 3504
    private const val HEIGHT = 2336
    private const val ROW = 1 + WIDTH * 6
    private const val BLOCK = 16 * 1024
    // 49,114,400 inflated bytes plus default zlib overhead and IDAT framing.
    private const val MAX_BYTES = 48L * 1024 * 1024
    private const val IHDR = 0x49484452
    private const val SRGB = 0x73524742
    private const val GAMA = 0x67414d41
    private const val IDAT = 0x49444154
    private const val IEND = 0x49454e44

    private fun sameFile(pin: StructStat, observed: StructStat) {
        require(OsConstants.S_ISREG(observed.st_mode) && observed.st_nlink == 1L &&
            observed.st_size in 87L..MAX_BYTES) { "Expected a bounded single-link PNG" }
        require(observed.st_dev == pin.st_dev && observed.st_ino == pin.st_ino &&
            observed.st_size == pin.st_size && observed.st_mtim.tv_sec == pin.st_mtim.tv_sec &&
            observed.st_mtim.tv_nsec == pin.st_mtim.tv_nsec &&
            observed.st_ctim.tv_sec == pin.st_ctim.tv_sec &&
            observed.st_ctim.tv_nsec == pin.st_ctim.tv_nsec) { "Delivered file changed during verification" }
    }

    private inline fun <T> guardedClose(release: () -> Unit, body: () -> T): T {
        var primary: Throwable? = null
        try {
            return body()
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                release()
            } catch (failure: Throwable) {
                val first = primary ?: throw failure
                if (first !== failure) first.addSuppressed(failure)
            }
        }
    }

    fun verify(
        file: File,
        reference: V15RecoveredReference,
        before: V15RecoveredOwner,
        origin: V15RecoveredOwner,
        after: V15RecoveredOwner,
        checkActive: () -> Unit
    ) {
        checkActive()
        val path = file.absolutePath
        val pin = Os.lstat(path)
        sameFile(pin, pin)
        checkActive()
        val fd = Os.open(path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        val samples = guardedClose({ Os.close(fd) }) {
            checkActive()
            sameFile(pin, Os.fstat(fd))
            checkActive()
            val result = Reader(fd, pin.st_size, checkActive).read(origin)
            checkActive()
            sameFile(pin, Os.fstat(fd))
            checkActive()
            sameFile(pin, Os.lstat(path))
            checkActive()
            result
        }
        checkActive()
        sameFile(pin, Os.lstat(path))
        checkActive()
        reference.verify(before, samples, after)
        checkActive()
    }

    private class Reader(
        private val fd: FileDescriptor,
        private var left: Long,
        private val active: () -> Unit
    ) {
        private val word = ByteArray(4)
        private val payload = ByteArray(BLOCK)
        private val crc = CRC32()

        private fun exact(bytes: ByteArray, size: Int) {
            require(size in 0..bytes.size && size.toLong() <= left) { "Truncated PNG" }
            var offset = 0
            while (offset < size) {
                active()
                val count = Os.read(fd, bytes, offset, size - offset)
                active()
                require(count > 0) { "Short PNG read" }
                offset += count
                left -= count.toLong()
            }
        }

        private fun int32(): Int {
            exact(word, 4)
            return ((word[0].toInt() and 255) shl 24) or ((word[1].toInt() and 255) shl 16) or
                ((word[2].toInt() and 255) shl 8) or (word[3].toInt() and 255)
        }

        // Only one block is buffered. CRC covers the exact four type bytes and payload.
        private fun chunk(length: Int, type: Int) {
            require(length in 0..BLOCK)
            crc.reset()
            crc.update(type ushr 24)
            crc.update((type ushr 16) and 255)
            crc.update((type ushr 8) and 255)
            crc.update(type and 255)
            exact(payload, length)
            crc.update(payload, 0, length)
            require(int32() == crc.value.toInt()) { "PNG chunk CRC mismatch" }
        }

        private fun fixed(type: Int, bytes: ByteArray) {
            require(int32() == bytes.size && int32() == type) { "Unexpected PNG header or order" }
            chunk(bytes.size, type)
            require(bytes.indices.all { payload[it] == bytes[it] }) { "Wrong PNG dimensions, format or color" }
        }

        fun read(origin: V15RecoveredOwner): List<V15RecoveredReference.Sample> {
            val magic = ByteArray(8)
            exact(magic, magic.size)
            require(magic.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
            fixed(IHDR, ByteBuffer.allocate(13).putInt(WIDTH).putInt(HEIGHT)
                .put(byteArrayOf(16, 2, 0, 0, 0)).array())
            fixed(SRGB, byteArrayOf(0))
            fixed(GAMA, ByteBuffer.allocate(4).putInt(45455).array())

            val rows = Rows(origin)
            val z = Inflater()
            guardedClose({ z.end() }) {
                var previous = BLOCK
                var chunks = 0
                while (true) {
                    active()
                    val length = int32()
                    val type = int32()
                    if (type == IEND) {
                        require(length == 0 && chunks > 0) { "Missing image data or invalid end" }
                        chunk(0, type)
                        break
                    }
                    require(type == IDAT && length in 1..BLOCK && previous == BLOCK) {
                        "Unexpected PNG metadata or IDAT partition"
                    }
                    require(!z.finished() && z.needsInput()) { "Unexpected compressed suffix" }
                    chunk(length, type)
                    previous = length
                    chunks++
                    z.setInput(payload, 0, length)
                    rows.consume(z, active)
                    require(z.remaining == 0) { "Unused compressed data" }
                }
                require(z.finished() && !z.needsDictionary() && z.remaining == 0) {
                    "Incomplete PNG zlib stream"
                }
            }
            active()
            require(left == 0L && Os.read(fd, word, 0, 1) == 0) { "Data after PNG end" }
            active()
            return rows.complete()
        }
    }

    private class Rows(private val origin: V15RecoveredOwner) {
        private val bytes = ByteArray(ROW)
        private var used = 0
        private var y = 0
        private val samples = ArrayList<V15RecoveredReference.Sample>(5)

        fun consume(z: Inflater, active: () -> Unit) {
            while (!z.finished()) {
                active()
                // Drain even when a full output row consumed the last input byte.
                val count = z.inflate(bytes, used, ROW - used)
                active()
                if (count == 0) {
                    require(!z.needsDictionary() && (z.finished() || z.needsInput())) {
                        "Invalid zlib dictionary or stalled stream"
                    }
                    break
                }
                require(y < HEIGHT) { "Inflated PNG exceeds native height" }
                used += count
                if (used == ROW) {
                    collect(bytes, y, origin, samples)
                    y++
                    used = 0
                }
            }
        }

        fun complete(): List<V15RecoveredReference.Sample> {
            require(y == HEIGHT && used == 0 && samples.size == 5) { "Incomplete native rows" }
            return samples
        }
    }

    private fun collect(
        row: ByteArray, y: Int, origin: V15RecoveredOwner,
        samples: MutableList<V15RecoveredReference.Sample>
    ) {
        require(row.size == ROW && row[0] == 0.toByte()) { "Unexpected native row filter" }
        fun code(at: Int): Int =
            ((row[at].toInt() and 255) shl 8) or (row[at + 1].toInt() and 255)
        fun record(x: Int) {
            val offset = 1 + 6 * x
            samples.add(V15RecoveredReference.Sample(origin, x, y,
                code(offset), code(offset + 2), code(offset + 4)))
        }
        when (y) {
            208 -> record(280)
            256 -> {
                record(1713)
                record(1714)
            }
            1168 -> record(1752)
            1760 -> record(3120)
        }
    }

    /**
     * Proposed row-reader controls only. No synthetic value enters verify().
     * The independent challenge includes exposure-only output on both sides
     * of the seam and both off-axis sites, with the fixed center unchanged.
     */
    fun challenge(reference: V15RecoveredReference, saved: V15RecoveredOwner, live: V15RecoveredOwner) {
        reference.challenge(saved, live)
        fun samples(
            shift: Int = 0, redOffset: Int = 0, copiedLeft: Boolean = false,
            seamOwner: V15RecoveredOwner = live
        ): List<V15RecoveredReference.Sample> {
            val readings = ArrayList<V15RecoveredReference.Sample>(5)
            val bytes = ByteArray(ROW)
            fun put(x: Int, r: Int, g: Int, b: Int) {
                ByteBuffer.wrap(bytes, 1 + (x + shift) * 6, 6)
                    .putShort(r.toShort()).putShort(g.toShort()).putShort(b.toShort())
            }
            for (y in intArrayOf(208, 256, 1168, 1760)) {
                bytes.fill(0)
                when (y) {
                    208 -> put(280, 42938, 44333, 46426)
                    256 -> {
                        put(1713, 44444 + redOffset, 45050, 48108)
                        if (copiedLeft) put(1714, 44444, 45050, 48108)
                        else put(1714, 47612, 44378, 47892)
                    }
                    1168 -> put(1752, 46182, 46304, 44629)
                    1760 -> put(3120, 45871, 45679, 44290)
                }
                collect(bytes, y, if (y == 256) seamOwner else live, readings)
            }
            return readings
        }

        fun reject(readings: List<V15RecoveredReference.Sample>) {
            try {
                reference.verify(live, readings, live)
            } catch (_: IllegalArgumentException) {
                return
            }
            error("Contrary row evidence accepted")
        }

        val correct = samples()
        reference.verify(live, correct, live)
        // Red alone differs by 3168. Even +/-2 on both observations leaves disjoint intervals.
        check(correct[2].value.red - correct[1].value.red == 3168)
        reject(samples(copiedLeft = true))
        reject(samples(seamOwner = saved))
        reject(correct.dropLast(1))
        for (sign in listOf(-1, 1)) {
            reject(samples(shift = sign))
            reference.verify(live, samples(redOffset = 2 * sign), live)
            reject(samples(redOffset = 3 * sign))
        }
    }
}

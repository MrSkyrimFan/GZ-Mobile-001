package com.greenezone.gzphotoeditor

import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs

/** Synthetic sensor lattice only. No sample file, URI, asset, preview, or prior document. */
internal object GeneratedSensorStream {
    private const val LENGTH = 9_725_371
    private const val DIGEST = "52487350682fc3983be3387f14ea9f500ac5c3af7f1a53aa130638e5e72fd94b"
    private const val STRIP = 2760
    private const val ROWS = 3204
    val identity = RegularPrecisionSource.Identity(DIGEST, LENGTH.toLong(), 4752, 3168)

    fun pinned(active: () -> Unit): ByteArrayInputStream {
        active()
        val even = scan(0, active)
        val odd = scan(1, active)
        check(even.size == 3032 && odd.size == 3033)
        val buffer = ByteBuffer.allocate(LENGTH).order(ByteOrder.LITTLE_ENDIAN)
        metadata(buffer)
        buffer.position(STRIP)
        // SOF3 14-bit, 1208 four-component MCUs per row, DC table zero, DRI 1208, predictor 1.
        val header = "ffd8ffc300140e0c8404b804011100021100031100041100" +
            "ffc40019000100000500000000000000000000000004000102030d" +
            "ffdd000404b8ffda000e040100020003000400010000"
        for (i in header.indices step 2) buffer.put(header.substring(i, i + 2).toInt(16).toByte())
        repeat(ROWS) { y ->
            active()
            buffer.put(if (y % 2 == 0) even else odd)
            buffer.put(0xff.toByte())
            buffer.put((if (y == ROWS - 1) 0xd9 else 0xd0 + (y and 7)).toByte())
        }
        check(buffer.position() == LENGTH)
        val digest = MessageDigest.getInstance("SHA-256")
        for (at in 0 until LENGTH step 65536) {
            active()
            digest.update(buffer.array(), at, minOf(65536, LENGTH - at))
        }
        val expected = ByteArray(32) { DIGEST.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        check(digest.digest().contentEquals(expected))
        active()
        return ByteArrayInputStream(buffer.array())
    }

    private fun metadata(out: ByteBuffer) {
        // All offsets are absolute. MakerNote [128,2696), raw IFD [2700,2754).
        fun field(tag: Int, kind: Int, count: Int, value: Int) {
            out.putShort(tag.toShort())
            out.putShort(kind.toShort())
            out.putInt(count)
            out.putInt(value)
        }
        fun words(at: Int, vararg values: Int) {
            for ((i, value) in values.withIndex()) out.putShort(at + 2 * i, value.toShort())
        }
        words(0, 0x4949, 42)
        out.putInt(4, 16)
        out.putInt(8, 0x25243)
        out.putInt(12, 2700)
        out.position(16)
        out.putShort(4)
        field(271, 2, 6, 70)
        field(272, 2, 15, 76)
        field(274, 3, 1, 1)
        field(34665, 4, 1, 96)
        out.position(70)
        out.put("Canon\u0000Canon EOS 500D\u0000".toByteArray(Charsets.US_ASCII))
        out.position(96)
        out.putShort(1)
        field(37500, 7, 2568, 128)
        out.position(128)
        out.putShort(2)
        field(0xe0, 3, 17, 160)
        field(0x4001, 3, 1251, 194)
        words(160, 34, 4832, 3204, 1, 1, 72, 31, 4823, 3198)
        words(194, 7)
        words(194 + 2 * 0x3f, 1024, 1024, 1024, 1024)
        words(194 + 2 * 0x2cb, 509, 512, 515, 518, 14000)
        out.position(2700)
        out.putShort(4)
        field(259, 3, 1, 6)
        field(273, 4, 1, STRIP)
        field(279, 4, 1, LENGTH - STRIP)
        field(0xc640, 3, 3, 2754)
        words(2754, 2, 1616, 1600)
    }

    // The scan is serialized slice-major. p is not the spatial sensor column.
    private fun scan(parity: Int, active: () -> Unit): ByteArray {
        fun code(p: Int) = 3000 + 3 * abs((p + 97 * parity) % 509 - 254) + 113 * parity + 31 * (p % 4)
        val row = ByteArrayOutputStream(3072)
        var pending = 0
        var count = 0
        fun bits(value: Int, width: Int) {
            check(value ushr width == 0)
            pending = (pending shl width) or value
            count += width
            while (count >= 8) {
                count -= 8
                val octet = (pending ushr count) and 255
                row.write(octet)
                if (octet == 255) row.write(0)
                pending = pending and ((1 shl count) - 1)
            }
        }
        repeat(4832) { p ->
            if (p % 128 == 0) active()
            val delta = code(p) - if (p < 4) 8192 else code(p - 4)
            val category = 32 - Integer.numberOfLeadingZeros(abs(delta))
            // Canonical DC codes 0, 1000, 1001, 1010, 1011, 1100.
            when (category) {
                4 -> bits(0, 1)
                in 0..3 -> bits(8 + category, 4)
                13 -> bits(12, 4)
                else -> error("Unexpected generated difference")
            }
            bits(if (delta < 0) delta + (1 shl category) - 1 else delta, category)
        }
        if (count != 0) bits((1 shl (8 - count)) - 1, 8 - count)
        check(count == 0)
        return row.toByteArray()
    }
}

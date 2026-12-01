package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.util.Base64

/** Exact row-scoped runs for native subject planes that do not fit the old dense Base64 record. */
internal object ProSubjectNativeWire {
    const val MAX_EDGE = ProSubjectNativeCoverage.MAX_EDGE
    val MAX_PIXELS = ProSubjectNativeCoverage.MAX_PIXELS.toLong()
    private const val MAX_PACKED_BYTES = 1_350_000
    private const val RUN_BYTES = 3

    fun supports(size: ProPixelSize): Boolean = size.edge <= MAX_EDGE && size.pixelCount <= MAX_PIXELS

    fun encode(size: ProPixelSize, coverage: ByteArray, checkActive: () -> Unit = {}): String {
        require(supports(size) && coverage.size.toLong() == size.pixelCount)
        val packed = ByteArrayOutputStream()
        for (row in 0 until size.height) {
            checkActive()
            var offset = row * size.width
            val end = offset + size.width
            while (offset < end) {
                val sample = coverage[offset]
                var next = offset + 1
                while (next < end && coverage[next] == sample) next++
                val length = next - offset
                require(packed.size() <= MAX_PACKED_BYTES - RUN_BYTES) {
                    "This subject mask is too detailed for the native recovery record."
                }
                packed.write(length ushr 8)
                packed.write(length and 255)
                packed.write(sample.toInt())
                offset = next
            }
        }
        return Base64.getEncoder().encodeToString(packed.toByteArray())
    }

    fun validate(size: ProPixelSize, encoded: String) {
        readRuns(size, decodeRuns(encoded), null)
    }

    /** Called after the document preflights every subject record and its aggregate sample limits. */
    fun decode(size: ProPixelSize, encoded: String): ByteArray {
        require(supports(size))
        return ByteArray(size.pixelCount.toInt()).also { readRuns(size, decodeRuns(encoded), it) }
    }

    private fun decodeRuns(encoded: String): ByteArray {
        // A run is three whole bytes, so canonical Base64 has no padding.
        require(encoded.isNotEmpty() && encoded.length % 4 == 0 &&
            encoded.length <= MAX_PACKED_BYTES / RUN_BYTES * 4 && '=' !in encoded)
        return Base64.getDecoder().decode(encoded)
    }

    private fun readRuns(size: ProPixelSize, packed: ByteArray, coverage: ByteArray?) {
        require(supports(size))
        var cursor = 0
        var offset = 0
        for (row in 0 until size.height) {
            var remaining = size.width
            var previous = -1
            while (remaining > 0) {
                require(packed.size - cursor >= RUN_BYTES)
                val high = packed[cursor++].toInt() and 255
                val low = packed[cursor++].toInt() and 255
                val length = (high shl 8) or low
                val sample = packed[cursor++].toInt() and 255
                require(length in 1..remaining && sample != previous)
                coverage?.fill(sample.toByte(), offset, offset + length)
                offset += length
                remaining -= length
                previous = sample
            }
        }
        require(cursor == packed.size)
    }
}

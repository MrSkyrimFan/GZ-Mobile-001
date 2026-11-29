package com.greenezone.gzphotoeditor.editor

import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** PSD v1 8-bit channel data, after the document and its aggregate plane budget are validated. */
internal object ProPsdZipChannels {
    private const val CHUNK_BYTES = 64 * 1024

    fun read(
        input: ProPsdInput, size: ProPixelSize, planeCount: Int, prediction: Boolean, layerId: Int?,
        checkActive: () -> Unit
    ): List<ByteArray> {
        fun invalid(reason: String): Nothing = throw ProPsdRejected("The PSD ZIP channel data $reason.", layerId)

        val inflater = Inflater()
        try {
            var supplied = 0
            fun inflate(output: ByteArray, offset: Int, length: Int): Int {
                checkActive()
                if (inflater.needsInput()) supplied += input.supplyInflater(inflater, supplied, CHUNK_BYTES)
                val count = inflater.inflate(output, offset, length)
                if (inflater.needsDictionary()) invalid("requires an unsupported preset dictionary")
                if (count == 0 && !inflater.finished()) {
                    if (inflater.needsInput() && supplied == input.remaining) invalid("is truncated")
                    if (!inflater.needsInput()) invalid("could not make progress")
                }
                return count
            }

            val planes = List(planeCount) {
                val plane = ByteArray(size.pixelCount.toInt())
                var offset = 0
                while (offset < plane.size) {
                    if (inflater.finished()) invalid("contains fewer samples than its declared dimensions")
                    offset += inflate(plane, offset, minOf(CHUNK_BYTES, plane.size - offset))
                }
                if (prediction) reversePrediction(plane, size, checkActive)
                plane
            }
            // Consume and verify the zlib trailer. One extra output byte is already invalid.
            if (!inflater.finished()) {
                val extra = ByteArray(1)
                while (!inflater.finished()) {
                    if (inflate(extra, 0, 1) != 0) invalid("exceeds its declared sample count")
                }
            }
            input.skip(supplied - inflater.remaining)
            return planes
        } catch (_: DataFormatException) {
            invalid("has an invalid compressed stream or checksum")
        } finally {
            inflater.end()
        }
    }

    private fun reversePrediction(plane: ByteArray, size: ProPixelSize, checkActive: () -> Unit) {
        // 8-bit horizontal deltas wrap modulo 256 and the predictor resets on each row.
        for (y in 0 until size.height) {
            checkActive()
            val start = y * size.width
            for (index in start + 1 until start + size.width) {
                plane[index] = (plane[index - 1].toInt() + plane[index].toInt()).toByte()
            }
        }
    }
}

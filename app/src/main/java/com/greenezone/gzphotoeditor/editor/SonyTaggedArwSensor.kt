package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Reads the registered Sony 14-bit words from a tagged, uncompressed full-frame ARW. */
internal class SonyTaggedArwSensor private constructor(
    private val variant: RegularRawCameraCapability,
    val sha256: String,
    val byteLength: Long,
    private val data: ByteBuffer,
    private val strip: Int,
    private val black: IntArray,
    private val redGain: Double,
    private val blueGain: Double
) {
    val asShotNeutral: List<Double> get() = listOf(1.0 / redGain, 1.0, 1.0 / blueGain)

    fun rawSample(x: Int, y: Int): Int {
        require(x in 0 until variant.sensorWidth && y in 0 until variant.sensorHeight)
        val offset = strip + (y * variant.sensorWidth + x) * 2
        val value = data.getShort(offset).toInt() and 0xffff
        checkArw(value <= variant.whiteLevel, "A Sony RAW sample exceeds the registered 14-bit range.")
        return value
    }

    fun writeCameraRow(y: Int, left: Int, count: Int, target: FloatArray, checkActive: () -> Unit) =
        variant.writeDemosaicedCameraRow(y, left, count, target, redGain, blueGain, { x, row ->
            val floor = black[(row and 1) * 2 + (x and 1)]
            (rawSample(x, row) - floor).toDouble() / (variant.whiteLevel - floor)
        }, { it }, checkActive)

    /** Develop only the native sites sampled by the preview, retaining their full sensor neighbors. */
    fun writePreviewCameraRow(y: Int, columns: IntArray, target: FloatArray, checkActive: () -> Unit) {
        require(columns.all { it in 0 until variant.width })
        variant.writeDemosaicedCameraRow(y, 0, columns.size, target, redGain, blueGain, { x, row ->
            val floor = black[(row and 1) * 2 + (x and 1)]
            (rawSample(x, row) - floor).toDouble() / (variant.whiteLevel - floor)
        }, { it }, checkActive, columns = columns)
    }

    companion object {
        const val MAX_BYTES = 40 * 1024 * 1024

        fun open(
            source: InputStream, variant: RegularRawCameraCapability, expected: RegularPrecisionSource.Identity?,
            checkActive: () -> Unit
        ): SonyTaggedArwSensor {
            val digest = MessageDigest.getInstance("SHA-256")
            val accumulator = ByteArrayOutputStream()
            val block = ByteArray(64 * 1024)
            while (true) {
                checkActive()
                val count = source.read(block)
                if (count < 0) break
                if (count == 0) throw IOException("The Sony RAW input stopped making progress.")
                checkArw(count <= MAX_BYTES - accumulator.size(), "This Sony RAW original exceeds the supported size.")
                accumulator.write(block, 0, count)
                digest.update(block, 0, count)
            }
            checkActive()
            val bytes = accumulator.toByteArray()
            val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val size = bytes.size.toLong()
            if (expected != null && expected != RegularPrecisionSource.Identity(sha, size, variant.width, variant.height)) {
                throw IOException("The ARW original no longer matches the opened photo.")
            }
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            checkArw(bytes.size >= 8 && u16(data, 0) == 0x4949 && u16(data, 2) == 42,
                "Choose a little-endian Sony ARW original.")
            val root = ArwDirectory(data, u32(data, 4))
            checkArw(root.text(271) == variant.makeTag && root.text(272) == variant.modelTag,
                "This Sony RAW model does not match the selected camera.")
            checkArw(root.numbers(274, 1, 3).single() == 1, "This Sony RAW orientation is outside the registered scope.")
            val raw = ArwDirectory(data, root.numbers(330, 1, 4).single())
            checkArw(raw.numbers(259, 1, 3).single() == 1 && raw.numbers(258, 1, 3).single() == 14 &&
                raw.numbers(262, 1, 3).single() == 32803 && raw.numbers(277, 1, 3).single() == 1 &&
                raw.numbers(284, 1, 3).single() == 1,
                "Choose the registered uncompressed 14-bit Bayer ARW.")
            checkArw(raw.numbers(256, 1, 3, 4).single() == variant.sensorWidth &&
                raw.numbers(257, 1, 3, 4).single() == variant.sensorHeight &&
                raw.numbers(278, 1, 3, 4).single() == variant.sensorHeight &&
                raw.numbers(33421, 2, 3).contentEquals(intArrayOf(2, 2)) &&
                variant.matchesCfa(raw.numbers(33422, 4, 1).map(Int::toLong).toLongArray()) &&
                raw.numbers(50719, 2, 4).contentEquals(intArrayOf(variant.cropLeft, variant.cropTop)) &&
                raw.numbers(50720, 2, 4).contentEquals(intArrayOf(variant.width, variant.height)),
                "This Sony Bayer mosaic or crop is outside the registered scope.")
            val strip = raw.numbers(273, 1, 4).single()
            val count = raw.numbers(279, 1, 4).single()
            checkArw(count == variant.sensorWidth * variant.sensorHeight * 2 && strip >= raw.end &&
                strip.toLong() + count <= size, "The Sony RAW sensor strip is incomplete.")
            val white = raw.numbers(50717, 1, 3, 4).single()
            val black = raw.numbers(0x7310, 4, 3)
            checkArw(white == variant.whiteLevel && black.all { it in 0 until white / 4 },
                "This Sony RAW black or white calibration is outside the supported range.")
            val gains = raw.numbers(0x7313, 4, 3, 8)
            checkArw(gains.all { it in 1..16383 }, "The Sony RAW as-shot white balance is invalid.")
            val green = (gains[1] + gains[2]) / 2.0
            val redGain = gains[0] / green
            val blueGain = gains[3] / green
            checkArw(redGain in .125..8.0 && blueGain in .125..8.0,
                "The Sony RAW as-shot white balance is outside the supported calibration.")
            // Sparse preview columns must not hide malformed words the full native reader would reject.
            // The validated buffer is private and immutable; keep each native accessor's range check too.
            for (index in 0 until count / 2) {
                if ((index and 4095) == 0) checkActive()
                checkArw((data.getShort(strip + index * 2).toInt() and 0xffff) <= white,
                    "A Sony RAW sample exceeds the registered 14-bit range.")
            }
            checkActive()
            return SonyTaggedArwSensor(variant, sha, size, data, strip, black, redGain, blueGain)
        }
    }
}

private class ArwDirectory(private val data: ByteBuffer, offset: Int) {
    private val entries = HashMap<Int, Int>()
    val end: Int

    init {
        checkRange(data, offset, 2)
        val count = u16(data, offset)
        checkArw(count in 1..128, "The Sony RAW directory has an unsupported entry count.")
        checkRange(data, offset, 2 + count * 12 + 4)
        end = offset + 2 + count * 12 + 4
        repeat(count) { i ->
            val position = offset + 2 + i * 12
            checkArw(entries.put(u16(data, position), position) == null, "The Sony RAW directory repeats a field.")
        }
    }

    fun numbers(tag: Int, count: Int, vararg types: Int): IntArray {
        val field = entries[tag] ?: throw IOException("The Sony RAW original is missing a required sensor field.")
        val type = u16(data, field + 2)
        checkArw(type in types && u32(data, field + 4) == count, "A Sony RAW sensor field has an unexpected type.")
        val width = when (type) {
            1 -> 1
            3, 8 -> 2
            else -> 4
        }
        val start = payload(field, count * width)
        return IntArray(count) { i ->
            val position = start + i * width
            when (type) {
                1 -> data.get(position).toInt() and 0xff
                3 -> u16(data, position)
                8 -> data.getShort(position).toInt()
                else -> u32(data, position)
            }
        }
    }

    fun text(tag: Int): String {
        val field = entries[tag] ?: throw IOException("The Sony RAW original is missing its camera identification.")
        val count = u32(data, field + 4)
        checkArw(u16(data, field + 2) == 2 && count in 2..64, "The Sony RAW camera identification is invalid.")
        val start = payload(field, count)
        val bytes = ByteArray(count) { data.get(start + it) }
        checkArw(bytes.last() == 0.toByte() && bytes.dropLast(1).all { it.toInt() in 32..126 },
            "The Sony RAW camera identification is invalid.")
        return String(bytes, 0, count - 1, Charsets.US_ASCII)
    }

    private fun payload(field: Int, length: Int): Int {
        val offset = if (length <= 4) field + 8 else u32(data, field + 8)
        checkRange(data, offset, length)
        return offset
    }
}

private fun checkRange(data: ByteBuffer, offset: Int, count: Int) =
    checkArw(offset >= 0 && count >= 0 && offset.toLong() + count <= data.limit(), "The Sony RAW field is truncated.")

private fun u16(data: ByteBuffer, offset: Int): Int = data.getShort(offset).toInt() and 0xffff

private fun u32(data: ByteBuffer, offset: Int): Int = data.getInt(offset).also {
    checkArw(it >= 0, "The Sony RAW directory contains an unsupported offset or count.")
}

private fun checkArw(valid: Boolean, message: String) {
    if (!valid) throw IOException(message)
}

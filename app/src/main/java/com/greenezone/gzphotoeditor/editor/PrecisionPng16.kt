package com.greenezone.gzphotoeditor.editor

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Bounded 16-bit sRGB PNG development. The source is fully validated before any destination
 * write. Streams remain caller-owned. Publish only a fully written destination from staging.
 */
internal object PrecisionPng16 {
    const val MAX_EDGE = 1_400
    const val MAX_PIXELS = 2_000_000
    const val MAX_SOURCE_BYTES = 20 * 1024 * 1024
    private const val MAX_CHUNKS = 4_096
    private const val BUFFER_BYTES = 16 * 1024
    private const val MAX_SAMPLE = 65_535
    private const val RGB = 2
    private const val RGBA = 6
    private const val IHDR = 0x49484452
    private const val SRGB = 0x73524742
    private const val GAMA = 0x67414D41
    private const val CHRM = 0x6348524D
    private const val IDAT = 0x49444154
    private const val IEND = 0x49454E44
    private const val SRGB_GAMMA = 45_455
    private val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    private val chromaticities = intArrayOf(31_270, 32_900, 64_000, 33_000, 30_000, 60_000, 15_000, 6_000)

    data class Info(val width: Int, val height: Int, val hasAlpha: Boolean, val renderingIntent: Int)

    private data class Raster(val info: Info, val samples: ShortArray)

    /**
     * Applies exposure to linear Float32 RGB, clips once when writing SDR samples, and copies
     * straight alpha exactly. Exposure uses the Regular UI's existing -2..+2 EV range.
     */
    fun develop(
        source: InputStream,
        destination: OutputStream,
        exposureEv: Float,
        cancelCheck: () -> Unit = {}
    ): Info {
        require(exposureEv.isFinite() && exposureEv in -2f..2f) { "Exposure must be from -2 to +2 EV." }
        val raster = try {
            decode(source, cancelCheck)
        } catch (truncated: EOFException) {
            throw IOException("Truncated 16-bit PNG.", truncated)
        }
        val exposure = exposureTable(exposureEv, cancelCheck)
        cancelCheck()
        encode(raster, destination, exposure, cancelCheck)
        return raster.info
    }

    private fun decode(source: InputStream, cancelCheck: () -> Unit): Raster {
        cancelCheck()
        val input = PngInput(DataInputStream(source))
        input.readSignature()
        val first = input.nextChunk()
        checked(first.type == IHDR, "16-bit PNG must begin with IHDR.")
        val header = ByteBuffer.wrap(input.readSmall(first, 13))
        val width = header.getInt()
        val height = header.getInt()
        val depth = header.get().toInt()
        val colorType = header.get().toInt()
        checked(width in 1..MAX_EDGE && height in 1..MAX_EDGE &&
            width.toLong() * height <= MAX_PIXELS, "16-bit PNG dimensions exceed the supported limit.")
        checked(depth == 16 && (colorType == RGB || colorType == RGBA),
            "Only 16-bit RGB or RGBA PNG is supported.")
        checked(header.get().toInt() == 0 && header.get().toInt() == 0 && header.get().toInt() == 0,
            "Only standard noninterlaced PNG compression and filtering are supported.")

        var intent: Int? = null
        var gammaSeen = false
        var chromaticitiesSeen = false
        var image: ImageData? = null
        val scratch = ByteArray(BUFFER_BYTES)
        try {
            while (true) {
                cancelCheck()
                val chunk = input.nextChunk()
                when (chunk.type) {
                    SRGB -> {
                        checked(intent == null && image == null, "Duplicate or misplaced sRGB chunk.")
                        intent = input.readSmall(chunk, 1)[0].toInt()
                        checked(intent in 0..3, "Invalid sRGB rendering intent.")
                    }
                    GAMA -> {
                        checked(!gammaSeen && image == null, "Duplicate or misplaced gAMA chunk.")
                        val gamma = ByteBuffer.wrap(input.readSmall(chunk, 4)).getInt()
                        checked(gamma == SRGB_GAMMA, "PNG gamma is incompatible with sRGB.")
                        gammaSeen = true
                    }
                    CHRM -> {
                        checked(!chromaticitiesSeen && image == null, "Duplicate or misplaced cHRM chunk.")
                        val values = ByteBuffer.wrap(input.readSmall(chunk, 32))
                        checked(chromaticities.all { it == values.getInt() },
                            "PNG chromaticities are incompatible with sRGB.")
                        chromaticitiesSeen = true
                    }
                    IDAT -> {
                        val renderingIntent = intent ?: throw IOException("An explicit sRGB chunk is required.")
                        val data = image ?: ImageData(
                            Info(width, height, colorType == RGBA, renderingIntent), cancelCheck
                        ).also { image = it }
                        input.readData(chunk, scratch, data::consume)
                    }
                    IEND -> {
                        input.readSmall(chunk, 0)
                        val data = image ?: throw IOException("PNG image data is missing.")
                        checked(input.atEnd(), "Data follows PNG IEND.")
                        return data.finish()
                    }
                    else -> throw IOException("Unsupported PNG chunk: " + chunkName(chunk.type) + ".")
                }
            }
        } finally {
            image?.close()
        }
    }

    private data class Chunk(val type: Int, val length: Int)

    private class PngInput(private val input: DataInputStream) {
        private var bytes = signature.size
        private var chunks = 0

        fun readSignature() {
            val actual = ByteArray(signature.size)
            input.readFully(actual)
            checked(actual.contentEquals(signature), "Invalid PNG signature.")
        }

        fun nextChunk(): Chunk {
            checked(++chunks <= MAX_CHUNKS, "PNG contains too many chunks.")
            val length = input.readInt()
            val type = input.readInt()
            checked(length >= 0 && length <= MAX_SOURCE_BYTES - bytes - 12,
                "PNG chunk exceeds the supported byte limit.")
            bytes += length + 12
            return Chunk(type, length)
        }

        fun readSmall(chunk: Chunk, count: Int): ByteArray {
            checked(chunk.length == count, "Invalid length for PNG " + chunkName(chunk.type) + ".")
            val payload = ByteArray(count)
            input.readFully(payload)
            val crc = chunkCrc(chunk.type)
            crc.update(payload)
            checkCrc(chunk, crc)
            return payload
        }

        fun readData(chunk: Chunk, buffer: ByteArray, consume: (ByteArray, Int) -> Unit) {
            var remaining = chunk.length
            val crc = chunkCrc(chunk.type)
            while (remaining > 0) {
                val count = minOf(remaining, buffer.size)
                input.readFully(buffer, 0, count)
                crc.update(buffer, 0, count)
                consume(buffer, count)
                remaining -= count
            }
            checkCrc(chunk, crc)
        }

        fun atEnd(): Boolean = input.read() == -1

        private fun checkCrc(chunk: Chunk, crc: CRC32) {
            checked(input.readInt() == crc.value.toInt(), "PNG " + chunkName(chunk.type) + " CRC mismatch.")
        }
    }

    private class ImageData(
        private val info: Info,
        private val cancelCheck: () -> Unit
    ) {
        private val channels = if (info.hasAlpha) 4 else 3
        private val samples = ShortArray(info.width * info.height * channels)
        private val pixelBytes = 2 * channels
        private var row = ByteArray(1 + info.width * pixelBytes)
        private var previous = ByteArray(row.size)
        private var rowUsed = 0
        private var rows = 0
        private var sampleIndex = 0
        private val inflater = Inflater()

        fun consume(buffer: ByteArray, count: Int) {
            checked(!inflater.finished(), "Compressed data follows the PNG zlib stream.")
            inflater.setInput(buffer, 0, count)
            while (true) {
                cancelCheck()
                val read = try {
                    inflater.inflate(row, rowUsed, row.size - rowUsed)
                } catch (invalid: DataFormatException) {
                    throw IOException("Invalid PNG zlib stream.", invalid)
                }
                rowUsed += read
                if (rowUsed == row.size) readRow()
                if (inflater.finished()) {
                    checked(inflater.remaining == 0, "Compressed data follows the PNG zlib stream.")
                    return
                }
                checked(!inflater.needsDictionary(), "PNG zlib dictionaries are unsupported.")
                if (read == 0) {
                    if (inflater.needsInput()) return
                    throw IOException("PNG zlib decoder made no progress.")
                }
            }
        }

        private fun readRow() {
            checked(rows < info.height, "PNG has more image data than its dimensions allow.")
            val filter = row[0].toInt()
            checked(filter in 0..4, "Unsupported PNG scanline filter.")
            if (filter != 0) {
                for (i in 1 until row.size) {
                    val left = if (i > pixelBytes) row[i - pixelBytes].toInt() and 255 else 0
                    val above = previous[i].toInt() and 255
                    val upperLeft = if (i > pixelBytes) previous[i - pixelBytes].toInt() and 255 else 0
                    val prediction = when (filter) {
                        1 -> left
                        2 -> above
                        3 -> (left + above) / 2
                        else -> paeth(left, above, upperLeft)
                    }
                    row[i] = (row[i].toInt() + prediction).toByte()
                }
            }
            for (i in 1 until row.size step 2) {
                val high = row[i].toInt() and 255
                val low = row[i + 1].toInt() and 255
                samples[sampleIndex++] = ((high shl 8) or low).toShort()
            }
            val old = previous
            previous = row
            row = old
            rowUsed = 0
            rows++
        }

        fun finish(): Raster {
            checked(inflater.finished() && rows == info.height && rowUsed == 0,
                "PNG image data does not match its declared dimensions.")
            return Raster(info, samples)
        }

        fun close() = inflater.end()
    }

    private fun encode(
        raster: Raster,
        destination: OutputStream,
        exposure: ShortArray?,
        cancelCheck: () -> Unit
    ) {
        val info = raster.info
        val output = DataOutputStream(destination)
        output.write(signature)
        val colorType = if (info.hasAlpha) RGBA else RGB
        val header = ByteBuffer.allocate(13).putInt(info.width).putInt(info.height)
            .put(16).put(colorType.toByte()).put(0).put(0).put(0).array()
        writeChunk(output, IHDR, header)
        writeChunk(output, SRGB, byteArrayOf(info.renderingIntent.toByte()))
        writeChunk(output, GAMA, ByteBuffer.allocate(4).putInt(SRGB_GAMMA).array())

        val channels = if (info.hasAlpha) 4 else 3
        val row = ByteArray(1 + info.width * channels * 2)
        val compressed = ByteArray(BUFFER_BYTES)
        val compressor = Deflater()
        var compressedUsed = 0
        fun drain(): Int {
            val count = compressor.deflate(compressed, compressedUsed, compressed.size - compressedUsed)
            compressedUsed += count
            if (compressedUsed == compressed.size) {
                writeChunk(output, IDAT, compressed)
                compressedUsed = 0
            }
            return count
        }

        try {
            var source = 0
            repeat(info.height) {
                cancelCheck()
                var offset = 1 // filter None
                repeat(info.width) {
                    repeat(channels) { channel ->
                        val original = raster.samples[source++].toInt() and MAX_SAMPLE
                        val sample = if (channel < 3 && exposure != null) {
                            exposure[original].toInt() and MAX_SAMPLE
                        } else original
                        row[offset++] = (sample ushr 8).toByte()
                        row[offset++] = sample.toByte()
                    }
                }
                compressor.setInput(row)
                while (!compressor.needsInput()) {
                    checked(drain() > 0 || compressor.needsInput(), "PNG zlib encoder made no progress.")
                }
            }
            compressor.finish()
            while (!compressor.finished()) {
                cancelCheck()
                checked(drain() > 0 || compressor.finished(), "PNG zlib encoder made no progress.")
            }
            if (compressedUsed > 0) writeChunk(output, IDAT, compressed, compressedUsed)
            writeChunk(output, IEND, ByteArray(0))
        } finally {
            compressor.end()
        }
    }

    private fun exposureTable(ev: Float, cancelCheck: () -> Unit): ShortArray? {
        if (ev == 0f) return null
        val factor = 2f.pow(ev)
        return ShortArray(MAX_SAMPLE + 1) { sample ->
            if (sample % 4_096 == 0) cancelCheck()
            val encoded = sample.toFloat() / MAX_SAMPLE
            val linear = if (encoded <= .04045f) encoded / 12.92f
                else ((encoded + .055f) / 1.055f).pow(2.4f)
            val adjusted = (linear * factor).coerceIn(0f, 1f)
            val result = if (adjusted <= .0031308f) adjusted * 12.92f
                else 1.055f * adjusted.pow(1f / 2.4f) - .055f
            (result * MAX_SAMPLE).roundToInt().coerceIn(0, MAX_SAMPLE).toShort()
        }
    }

    private fun paeth(left: Int, above: Int, upperLeft: Int): Int {
        val estimate = left + above - upperLeft
        val leftDistance = abs(estimate - left)
        val aboveDistance = abs(estimate - above)
        val diagonalDistance = abs(estimate - upperLeft)
        return when {
            leftDistance <= aboveDistance && leftDistance <= diagonalDistance -> left
            aboveDistance <= diagonalDistance -> above
            else -> upperLeft
        }
    }

    private fun writeChunk(output: DataOutputStream, type: Int, payload: ByteArray, count: Int = payload.size) {
        val crc = chunkCrc(type)
        crc.update(payload, 0, count)
        output.writeInt(count)
        output.writeInt(type)
        output.write(payload, 0, count)
        output.writeInt(crc.value.toInt())
    }

    private fun chunkCrc(type: Int): CRC32 = CRC32().apply {
        update(type ushr 24)
        update(type ushr 16)
        update(type ushr 8)
        update(type)
    }

    private fun chunkName(type: Int): String {
        val name = (3 downTo 0).map { ((type ushr (it * 8)) and 255).toChar() }
        return if (name.all { it in 'A'..'Z' || it in 'a'..'z' }) name.joinToString("")
        else "type 0x" + type.toUInt().toString(16)
    }

    private fun checked(condition: Boolean, message: String) {
        if (!condition) throw IOException(message)
    }
}

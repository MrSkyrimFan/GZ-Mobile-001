package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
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
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Bounded 16-bit PNG development. The source is fully validated before any destination
 * write. Streams remain caller-owned. Publish only a fully written destination from staging.
 */
internal object PrecisionPng16 {
    const val MAX_EDGE = 1_400
    const val MAX_PIXELS = 2_000_000
    const val MAX_SOURCE_BYTES = 20 * 1024 * 1024
    private const val MAX_CHUNKS = 4_096
    private const val BUFFER_BYTES = 16 * 1024
    private const val MAX_SAMPLE = 65_535
    private const val GRAYSCALE = 0
    private const val RGB = 2
    private const val GRAYSCALE_ALPHA = 4
    private const val RGBA = 6
    private const val IHDR = 0x49484452
    private const val ITXT = 0x69545874
    private const val EXIF = 0x65584966
    private const val MAX_EXIF_BYTES = 65_527 // Fits the standard JPEG APP1 Exif payload too.
    private val xmpHeader = "XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000".toByteArray(Charsets.US_ASCII)
    private const val PLTE = 0x504C5445
    private const val SRGB = 0x73524742
    private const val CICP = 0x63494350
    private const val MDCV = 0x6D444356
    private const val CLLI = 0x634C4C49
    private const val ICCP = 0x69434350
    private const val MAX_ICCP_BYTES = PrecisionTiff16.MAX_PROFILE_BYTES + 1024
    private const val GAMA = 0x67414D41
    private const val CHRM = 0x6348524D
    private const val IDAT = 0x49444154
    private const val IEND = 0x49454E44
    private const val SRGB_GAMMA = 45_455
    private val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    private val signatureValue = ByteBuffer.wrap(signature).getLong()
    private const val INVALID_COLOR_SIGNAL = "PNG color metadata is invalid."
    private const val HDR_OPEN_GUIDE = "Use Open HDR PQ PNG for a supported Rec.2020 PQ file, or open an SDR export."
    private val rec2020PqColorSignal = byteArrayOf(9, 16, 0, 1)
    private val srgbChromaticities = intArrayOf(31_270, 32_900, 64_000, 33_000, 30_000, 60_000, 15_000, 6_000)
    private val displayP3Chromaticities = intArrayOf(31_270, 32_900, 68_000, 32_000, 26_500, 69_000, 15_000, 6_000)

    class UnsupportedOpenColorSignal(message: String) : IOException(message)

    /**
     * Ordinary Android decoding targets an SDR preview. Inspect cICP before IDAT so a
     * platform that ignores the chunk cannot interpret HDR samples as sRGB.
     * Leave SDR color handling and the rest of the file validation to the platform.
     */
    internal fun requireOrdinarySdrColor(source: InputStream, checkActive: () -> Unit) {
        val input = DataInputStream(source.buffered())
        try {
            if (input.readLong() != signatureValue) return
            val scratch = ByteArray(BUFFER_BYTES)
            var colorSignalAllowed = true
            while (true) {
                checkActive()
                val length = input.readInt()
                val type = input.readInt()
                if (type == IDAT || type == IEND) return
                if (type == CICP) {
                    if (!colorSignalAllowed) throw UnsupportedOpenColorSignal(INVALID_COLOR_SIGNAL)
                    colorSignalAllowed = false
                    val signal = readOrdinaryColorSignal(input, length)
                    if (isHdrTransfer(signal[1].toInt())) {
                        throw UnsupportedOpenColorSignal(
                            "HDR PNG cannot be opened as a Regular photo. " + HDR_OPEN_GUIDE
                        )
                    }
                    continue
                }
                if (type == PLTE) colorSignalAllowed = false
                if (length < 0) return
                var remaining = length
                while (remaining > 0) {
                    checkActive()
                    val count = minOf(remaining, scratch.size)
                    input.readFully(scratch, 0, count)
                    remaining -= count
                }
                input.readInt() // CRC is validated by the platform for unrelated chunks.
            }
        } catch (_: EOFException) {
            // Short and unrecognized inputs still use the ordinary decoder's error path.
        }
    }

    private fun readOrdinaryColorSignal(input: DataInputStream, length: Int): ByteArray {
        if (length != 4) throw UnsupportedOpenColorSignal(INVALID_COLOR_SIGNAL)
        val signal = ByteArray(4)
        try {
            input.readFully(signal)
            val crc = chunkCrc(CICP).apply { update(signal) }
            if (input.readInt() != crc.value.toInt() || signal[2].toInt() != 0 || signal[3].toInt() !in 0..1) {
                throw UnsupportedOpenColorSignal(INVALID_COLOR_SIGNAL)
            }
        } catch (_: EOFException) {
            throw UnsupportedOpenColorSignal(INVALID_COLOR_SIGNAL)
        }
        return signal
    }

    private fun isHdrTransfer(transfer: Int): Boolean = transfer == 16 || transfer == 18

    internal fun supportsStandardDimensions(width: Int, height: Int): Boolean =
        width in 1..MAX_EDGE && height in 1..MAX_EDGE && width.toLong() * height <= MAX_PIXELS

    internal fun supportsOutputDimensions(width: Int, height: Int, sourceFormat: RegularPrecisionFormat): Boolean =
        supportsStandardDimensions(width, height) ||
            RegularRawCameraCapability.forFormat(sourceFormat)?.matchesDimensions(width, height) == true

    data class Info(
        val width: Int, val height: Int, val hasAlpha: Boolean, val renderingIntent: Int,
        val colorSpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB
    )

    private data class Raster(val info: Info, val samples: ShortArray)

    private data class DecodedImage(val width: Int, val height: Int, val raster: Raster?)

    internal sealed interface PickerImage {
        data class Opened(val frame: Frame) : PickerImage
        data class Untagged(val width: Int, val height: Int) : PickerImage
    }

    /** An 8-bit straight ARGB display proxy. Its array is owned by the caller. */
    data class DisplayProxy(val width: Int, val height: Int, val straightArgb: IntArray)

    /** Fully validated, immutable 16-bit source samples. Reuse for each preview or export. */
    class Frame private constructor(private val raster: Raster) {
        val info: Info get() = raster.info

        /** Supplies a full native row in linear sRGB, with straight alpha represented as coverage. */
        fun writeLinearSrgbRow(y: Int, destination: FloatArray, cancelCheck: () -> Unit = {}) =
            writeLinearRow(y, destination, PrecisionTiff16.ColorSpace.SRGB, cancelCheck)

        internal fun writeLinearRow(
            y: Int, destination: FloatArray, target: PrecisionTiff16.ColorSpace, cancelCheck: () -> Unit
        ) {
            val channels = if (info.hasAlpha) 4 else 3
            val size = info.width * channels
            require(y in 0 until info.height && destination.size >= size) { "Invalid precision PNG frame row." }
            cancelCheck()
            val row = FloatArray(size)
            var source = y * size
            for (x in 0 until info.width) {
                if (x % 64 == 0) cancelCheck()
                val offset = x * channels
                for (channel in 0..2) {
                    val encoded = sampleAt(raster.samples, source++, null) / MAX_SAMPLE.toDouble()
                    val linear = if (encoded <= .04045) encoded / 12.92
                        else ((encoded + .055) / 1.055).pow(2.4)
                    row[offset + channel] = linear.toFloat()
                }
                if (info.hasAlpha) row[offset + 3] = sampleAt(raster.samples, source++, null) / MAX_SAMPLE.toFloat()
            }
            cancelCheck()
            convertLinearWorkingRgbRow(row, channels, info.colorSpace, target, cancelCheck)
            row.copyInto(destination)
        }

        fun writePng(
            destination: OutputStream,
            exposureEv: Float,
            cancelCheck: () -> Unit = {}
        ): Info = writePng(destination, exposureEv, null, cancelCheck)

        internal fun writePng(
            destination: OutputStream, exposureEv: Float, xmpPacket: ByteArray?, cancelCheck: () -> Unit
        ): Info {
            if (info.colorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3) {
                return writeLinearRgb(info.width, info.height, destination, info.hasAlpha,
                    PrecisionTiff16.ColorSpace.SRGB, exposureEv, cancelCheck, RegularPrecisionFormat.PNG16, xmpPacket) { y, row ->
                    writeLinearSrgbRow(y, row, cancelCheck)
                }
            }
            requireExposure(exposureEv)
            val exposure = exposureTable(exposureEv, cancelCheck)
            cancelCheck()
            var source = 0
            val channels = if (info.hasAlpha) 4 else 3
            encode(info, destination, cancelCheck, xmpPacket = xmpPacket) { _, row ->
                var offset = 1
                repeat(info.width) {
                    repeat(channels) { channel ->
                        val sample = sampleAt(raster.samples, source++, if (channel < 3) exposure else null)
                        row[offset++] = (sample ushr 8).toByte()
                        row[offset++] = sample.toByte()
                    }
                }
            }
            return info
        }

        /** Fits within maxEdge using nearest pixel centers. Never use this proxy for export. */
        fun displayProxy(
            maxEdge: Int,
            exposureEv: Float,
            cancelCheck: () -> Unit = {}
        ): DisplayProxy {
            require(maxEdge in 1..MAX_EDGE) { "Display proxy edge exceeds the supported limit." }
            requireExposure(exposureEv)
            cancelCheck()
            val isP3 = info.colorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3
            val exposure = if (isP3) null else exposureTable(exposureEv, cancelCheck)
            val longer = maxOf(info.width, info.height)
            fun fit(side: Int) = if (longer <= maxEdge) side
                else ((side * maxEdge + longer / 2) / longer).coerceAtLeast(1)
            val width = fit(info.width)
            val height = fit(info.height)
            val pixels = IntArray(width * height)
            val channels = if (info.hasAlpha) 4 else 3
            val managedRow = if (isP3) FloatArray(info.width * channels) else null
            val factor = if (isP3) 2.0.pow(exposureEv.toDouble()) else 1.0
            for (y in 0 until height) {
                cancelCheck()
                val sourceY = (2 * y + 1) * info.height / (2 * height)
                if (managedRow != null) writeLinearSrgbRow(sourceY, managedRow, cancelCheck)
                for (x in 0 until width) {
                    val sourceX = (2 * x + 1) * info.width / (2 * width)
                    val start = (sourceY * info.width + sourceX) * channels
                    val offset = sourceX * channels
                    fun channel(index: Int): Int = if (managedRow == null)
                        displaySample(sampleAt(raster.samples, start + index, exposure))
                    else {
                        val linear = (managedRow[offset + index] * factor).coerceIn(0.0, 1.0)
                        val encoded = if (linear <= .0031308) 12.92 * linear else 1.055 * linear.pow(1.0 / 2.4) - .055
                        (encoded * 255).roundToInt()
                    }
                    val red = channel(0)
                    val green = channel(1)
                    val blue = channel(2)
                    val alpha = if (info.hasAlpha) displaySample(sampleAt(raster.samples, start + 3, null))
                        else 255
                    pixels[y * width + x] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
                }
            }
            cancelCheck()
            return DisplayProxy(width, height, pixels)
        }

        companion object {
            internal fun read(
                source: InputStream, cancelCheck: () -> Unit, allowWorkingIcc: Boolean,
                allowSrgbGrayscale: Boolean = false
            ): Frame = Frame(checkNotNull(decodeSdr(source, cancelCheck, allowWorkingIcc,
                allowSrgbGrayscale = allowSrgbGrayscale).raster))

            internal fun readForPicker(source: InputStream, cancelCheck: () -> Unit): PickerImage {
                val image = decodeSdr(source, cancelCheck, allowWorkingIcc = true, inspectUntagged = true,
                    allowSrgbGrayscale = true)
                val raster = image.raster
                return if (raster == null) PickerImage.Untagged(image.width, image.height)
                    else PickerImage.Opened(Frame(raster))
            }

            internal fun readAssigned(
                source: InputStream, colorSpace: PrecisionTiff16.ColorSpace, cancelCheck: () -> Unit
            ): Frame {
                val image = decodeSdr(source, cancelCheck, allowWorkingIcc = true, assignedSpace = colorSpace)
                return Frame(checkNotNull(image.raster))
            }
        }
    }

    /** Exact encoded Rec.2020 PQ samples, separate from the SDR PNG frame API. */
    internal class Rec2020PqFrame private constructor(private val raster: Raster) {
        val info: Info get() = raster.info

        fun readLinearSrgbRow(y: Int, destination: FloatArray, checkActive: () -> Unit) {
            val width = info.width
            val channels = if (info.hasAlpha) 4 else 3
            require(y in 0 until info.height && destination.size >= width * channels)
            var input = y * width * channels
            val transfer = pqLinearReference
            for (x in 0 until width) {
                if (x % 128 == 0) checkActive()
                val red = transfer[raster.samples[input++].toInt() and MAX_SAMPLE]
                val green = transfer[raster.samples[input++].toInt() and MAX_SAMPLE]
                val blue = transfer[raster.samples[input++].toInt() and MAX_SAMPLE]
                val offset = x * channels
                // D65 linear Rec.2020 → linear sRGB/BT.709. Retain signed out-of-gamut values.
                destination[offset] = (1.660491002108434 * red - 0.587641138788550 * green -
                    0.072849863319885 * blue).toFloat()
                destination[offset + 1] = (-0.124550474521591 * red + 1.132899897125960 * green -
                    0.008349422604369 * blue).toFloat()
                destination[offset + 2] = (-0.018150763354905 * red - 0.100578898008007 * green +
                    1.118729661362913 * blue).toFloat()
                if (info.hasAlpha) {
                    destination[offset + 3] = (raster.samples[input++].toInt() and MAX_SAMPLE) / MAX_SAMPLE.toFloat()
                }
            }
            checkActive()
        }

        internal companion object {
            private val pqLinearReference: FloatArray by lazy {
                FloatArray(MAX_SAMPLE + 1) { code ->
                    val signal = (code.toDouble() / MAX_SAMPLE).pow(32.0 / 2523)
                    val pq = (signal - 3424.0 / 4096).coerceAtLeast(0.0) /
                        (2413.0 / 128 - 2392.0 / 128 * signal)
                    // BT.2100 PQ EOTF gives absolute display light. Use the HDR authoring
                    // reference white as one unit, preserving the full 10,000-nit range.
                    (10_000.0 / HDR_PQ_REFERENCE_WHITE * pq.pow(16_384.0 / 2610)).toFloat()
                }
            }

            fun read(source: InputStream, checkActive: () -> Unit): Rec2020PqFrame = try {
                val image = decode(source, checkActive, allowWorkingIcc = false, requireRec2020Pq = true)
                checkActive()
                Rec2020PqFrame(checkNotNull(image.raster))
            } catch (truncated: EOFException) {
                throw IOException("Truncated HDR PQ PNG.", truncated)
            }
        }
    }

    /** Reads the complete source without taking ownership of the stream. */
    fun read(source: InputStream, cancelCheck: () -> Unit = {}): Frame =
        Frame.read(source, cancelCheck, allowWorkingIcc = false)

    /** Managed sRGB and Display P3 inputs for Regular reopen and Catalog verification. */
    internal fun readManaged(source: InputStream, cancelCheck: () -> Unit): Frame =
        Frame.read(source, cancelCheck, allowWorkingIcc = true, allowSrgbGrayscale = true)

    internal fun readCatalog(source: InputStream, cancelCheck: () -> Unit): Frame =
        readManaged(source, cancelCheck)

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
        requireExposure(exposureEv)
        return read(source, cancelCheck).writePng(destination, exposureEv, cancelCheck)
    }

    /**
     * Writes opaque managed linear sRGB to a staged PNG. The producer supplies one complete
     * row at a time. Scene values are retained until the SDR output encoding boundary.
     */
    fun writeLinearSrgb(
        width: Int, height: Int, destination: OutputStream, exposureEv: Float = 0f,
        cancelCheck: () -> Unit = {}, fillRow: (Int, FloatArray) -> Unit
    ): Info = writeLinearSrgb(width, height, destination, false, exposureEv, cancelCheck, fillRow)

    /** RGB is linear sRGB and receives exposure. Optional alpha is exact straight coverage. */
    fun writeLinearSrgb(
        width: Int, height: Int, destination: OutputStream, hasAlpha: Boolean, exposureEv: Float = 0f,
        cancelCheck: () -> Unit = {}, fillRow: (Int, FloatArray) -> Unit
    ): Info = writeLinearSrgb(
        width, height, destination, hasAlpha, exposureEv, cancelCheck, RegularPrecisionFormat.PNG16, fillRow
    )

    internal fun writeLinearSrgb(
        width: Int, height: Int, destination: OutputStream, hasAlpha: Boolean, exposureEv: Float,
        cancelCheck: () -> Unit, sourceFormat: RegularPrecisionFormat, fillRow: (Int, FloatArray) -> Unit
    ): Info = writeLinearRgb(
        width, height, destination, hasAlpha, PrecisionTiff16.ColorSpace.SRGB,
        exposureEv, cancelCheck, sourceFormat, fillRow
    )

    /** The producer supplies linear samples in the declared SDR output color space. */
    internal fun writeLinearRgb(
        width: Int, height: Int, destination: OutputStream, hasAlpha: Boolean,
        colorSpace: PrecisionTiff16.ColorSpace, exposureEv: Float, cancelCheck: () -> Unit,
        sourceFormat: RegularPrecisionFormat, fillRow: (Int, FloatArray) -> Unit
    ): Info = writeLinearRgb(width, height, destination, hasAlpha, colorSpace, exposureEv, cancelCheck,
        sourceFormat, null, fillRow)

    internal fun writeLinearRgb(
        width: Int, height: Int, destination: OutputStream, hasAlpha: Boolean,
        colorSpace: PrecisionTiff16.ColorSpace, exposureEv: Float, cancelCheck: () -> Unit,
        sourceFormat: RegularPrecisionFormat, xmpPacket: ByteArray?, fillRow: (Int, FloatArray) -> Unit
    ): Info {
        require(supportsOutputDimensions(width, height, sourceFormat))
        requireExposure(exposureEv)
        cancelCheck()
        val info = Info(width, height, hasAlpha, renderingIntent = 0, colorSpace = colorSpace)
        val channels = if (hasAlpha) 4 else 3
        val linear = FloatArray(width * channels)
        val factor = 2.0.pow(exposureEv.toDouble())
        encode(info, destination, cancelCheck, xmpPacket = xmpPacket) { index, row ->
            linear.fill(Float.NaN)
            fillRow(index, linear)
            var offset = 1
            for (x in 0 until width) {
                for (channel in 0 until channels) {
                    val value = linear[x * channels + channel]
                    val sample = if (channel == 3) {
                        require(value in 0f..1f) { "PNG alpha must be straight coverage from 0 to 1." }
                        (value.toDouble() * MAX_SAMPLE).roundToInt()
                    } else {
                        require(value.isFinite()) { "The linear source did not supply a complete finite RGB row." }
                        val clipped = (value * factor).coerceIn(0.0, 1.0)
                        (encodeSdr(clipped) * MAX_SAMPLE).roundToInt().coerceIn(0, MAX_SAMPLE)
                    }
                    row[offset++] = (sample ushr 8).toByte()
                    row[offset++] = sample.toByte()
                }
            }
        }
        return info
    }

    private val srgb8ToLinear = FloatArray(256) { code ->
        val encoded = code / 255.0
        (if (encoded <= .04045) encoded / 12.92 else ((encoded + .055) / 1.055).pow(2.4)).toFloat()
    }

    /** Streams an sRGB delivery at its final size with straight alpha coverage. */
    internal fun writeSharpenedSdr8(
        width: Int, height: Int, destination: OutputStream, hasAlpha: Boolean,
        cancelCheck: () -> Unit, readSrgbArgbRow: (Int, IntArray) -> Unit
    ) {
        val readSharpened = sharpenedSdr8ArgbRows(width, height, hasAlpha, cancelCheck, readSrgbArgbRow)
        val pixels = IntArray(width)
        val channels = if (hasAlpha) 4 else 3
        val info = Info(width, height, hasAlpha, renderingIntent = 0)
        encode(info, destination, cancelCheck, bitDepth = 8) { y, row ->
            readSharpened(y, pixels)
            for (x in 0 until width) {
                if (x and 511 == 0) cancelCheck()
                val pixel = pixels[x]
                val index = x * channels
                row[index + 1] = (pixel ushr 16).toByte()
                row[index + 2] = (pixel ushr 8).toByte()
                row[index + 3] = pixel.toByte()
                if (hasAlpha) row[index + 4] = (pixel ushr 24).toByte()
            }
        }
    }

    internal fun sharpenedSdr8ArgbRows(
        width: Int, height: Int, hasAlpha: Boolean, cancelCheck: () -> Unit,
        readSrgbArgbRow: (Int, IntArray) -> Unit
    ): (Int, IntArray) -> Unit {
        require(width in 1..ImagePipeline.EXPORT_MAX_EDGE)
        val source = IntArray(width)
        val channels = if (hasAlpha) 4 else 3
        val sharpen = RegularDeliverySharpening.forSdrDelivery(width, height, hasAlpha) { y, linear ->
            readSrgbArgbRow(y, source)
            for (x in 0 until width) {
                val pixel = source[x]
                val index = x * channels
                linear[index] = srgb8ToLinear[(pixel ushr 16) and 255]
                linear[index + 1] = srgb8ToLinear[(pixel ushr 8) and 255]
                linear[index + 2] = srgb8ToLinear[pixel and 255]
                if (hasAlpha) linear[index + 3] = (pixel ushr 24) / 255f
            }
        }
        val linear = FloatArray(width * channels)
        fun encoded(value: Float): Int =
            (encodeSdr(value.toDouble().coerceIn(0.0, 1.0)) * 255).roundToInt()
        return { y, pixels ->
            sharpen.writeRow(y, linear, cancelCheck)
            for (x in 0 until width) {
                if (x and 511 == 0) cancelCheck()
                val index = x * channels
                val alpha = if (hasAlpha) (linear[index + 3] * 255).roundToInt() else 255
                val red = encoded(linear[index])
                val green = encoded(linear[index + 1])
                val blue = encoded(linear[index + 2])
                pixels[x] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
    }

    /** Converts a finished 8-bit SDR sRGB raster to an ICC-tagged 8-bit Display P3 delivery. */
    internal fun writeSrgbSdr8(
        width: Int, height: Int, destination: OutputStream, hasAlpha: Boolean,
        xmpPacket: ByteArray, cancelCheck: () -> Unit, readSrgbArgbRow: (Int, IntArray) -> Unit
    ) {
        require(width in 1..ImagePipeline.EXPORT_MAX_EDGE && height in 1..ImagePipeline.EXPORT_MAX_EDGE &&
            width.toLong() * height <= ExportPixelSize.MAX_PIXELS)
        val source = IntArray(width)
        val info = Info(width, height, hasAlpha, renderingIntent = 0, colorSpace = PrecisionTiff16.ColorSpace.SRGB)
        encode(info, destination, cancelCheck, bitDepth = 8, xmpPacket = xmpPacket) { y, row ->
            readSrgbArgbRow(y, source)
            var offset = 1
            for (pixel in source) {
                row[offset++] = (pixel ushr 16).toByte()
                row[offset++] = (pixel ushr 8).toByte()
                row[offset++] = pixel.toByte()
                if (hasAlpha) row[offset++] = (pixel ushr 24).toByte()
            }
        }
    }

    internal fun writeDisplayP3Sdr8(
        width: Int, height: Int, destination: OutputStream, hasAlpha: Boolean,
        cancelCheck: () -> Unit, xmpPacket: ByteArray? = null, readSrgbArgbRow: (Int, IntArray) -> Unit
    ) {
        require(width in 1..ImagePipeline.EXPORT_MAX_EDGE && height in 1..ImagePipeline.EXPORT_MAX_EDGE &&
            width.toLong() * height <= ExportPixelSize.MAX_PIXELS)
        val source = IntArray(width)
        val linear = FloatArray(width * 3)
        val info = Info(width, height, hasAlpha, renderingIntent = 0, colorSpace = PrecisionTiff16.ColorSpace.DISPLAY_P3)
        encode(info, destination, cancelCheck, bitDepth = 8, xmpPacket = xmpPacket) { y, row ->
            readSrgbArgbRow(y, source)
            for (x in 0 until width) {
                val pixel = source[x]
                linear[x * 3] = srgb8ToLinear[(pixel ushr 16) and 255]
                linear[x * 3 + 1] = srgb8ToLinear[(pixel ushr 8) and 255]
                linear[x * 3 + 2] = srgb8ToLinear[pixel and 255]
            }
            convertLinearWorkingRgbRow(linear, 3, PrecisionTiff16.ColorSpace.SRGB, info.colorSpace, cancelCheck)
            var offset = 1
            for (x in 0 until width) {
                for (channel in 0..2) {
                    val value = linear[x * 3 + channel].toDouble().coerceIn(0.0, 1.0)
                    row[offset++] = (encodeSdr(value) * 255).roundToInt().toByte()
                }
                if (hasAlpha) row[offset++] = (source[x] ushr 24).toByte()
            }
        }
    }

    private fun encodeSdr(linear: Double): Double =
        if (linear <= .0031308) linear * 12.92 else 1.055 * linear.pow(1.0 / 2.4) - .055

    /** Match a stored SDR16 pass before replaying any subsequent native finish. */
    internal fun quantizedSdr16Linear(linear: Double): Double {
        val value = (encodeSdr(linear.coerceIn(0.0, 1.0)) * MAX_SAMPLE).roundToInt().toDouble() / MAX_SAMPLE
        return if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
    }

    internal fun writeRec2020Pq(
        width: Int, height: Int, destination: OutputStream, hasAlpha: Boolean,
        cancelCheck: () -> Unit, xmpPacket: ByteArray? = null, fillRow: (Int, ShortArray) -> Unit
    ) {
        require(supportsStandardDimensions(width, height))
        val channels = if (hasAlpha) 4 else 3
        val samples = ShortArray(width * channels)
        encode(Info(width, height, hasAlpha, renderingIntent = 0), destination, cancelCheck,
            rec2020Pq = true, xmpPacket = xmpPacket) { y, row ->
            fillRow(y, samples)
            for (index in samples.indices) {
                val sample = samples[index].toInt() and MAX_SAMPLE
                row[1 + index * 2] = (sample ushr 8).toByte()
                row[2 + index * 2] = sample.toByte()
            }
        }
    }

    private fun requireExposure(exposureEv: Float) {
        require(exposureEv.isFinite() && exposureEv in -2f..2f) { "Exposure must be from -2 to +2 EV." }
    }

    private fun sampleAt(samples: ShortArray, index: Int, exposure: ShortArray?): Int {
        val original = samples[index].toInt() and MAX_SAMPLE
        return if (exposure == null) original else exposure[original].toInt() and MAX_SAMPLE
    }

    private fun displaySample(sample: Int): Int = (sample * 255 + MAX_SAMPLE / 2) / MAX_SAMPLE

    private fun decodeSdr(
        source: InputStream,
        cancelCheck: () -> Unit,
        allowWorkingIcc: Boolean,
        inspectUntagged: Boolean = false,
        assignedSpace: PrecisionTiff16.ColorSpace? = null,
        allowSrgbGrayscale: Boolean = false
    ): DecodedImage = try {
        decode(source, cancelCheck, allowWorkingIcc, inspectUntagged = inspectUntagged,
            assignedSpace = assignedSpace, allowSrgbGrayscale = allowSrgbGrayscale).also { cancelCheck() }
    } catch (truncated: EOFException) {
        throw IOException("Truncated 16-bit PNG.", truncated)
    }

    private fun decode(
        source: InputStream,
        cancelCheck: () -> Unit,
        allowWorkingIcc: Boolean,
        requireRec2020Pq: Boolean = false,
        inspectUntagged: Boolean = false,
        assignedSpace: PrecisionTiff16.ColorSpace? = null,
        allowSrgbGrayscale: Boolean = false
    ): DecodedImage {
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
        val grayscale = colorType == GRAYSCALE || colorType == GRAYSCALE_ALPHA
        val hasAlpha = colorType == RGBA || colorType == GRAYSCALE_ALPHA
        checked(width in 1..MAX_EDGE && height in 1..MAX_EDGE &&
            width.toLong() * height <= MAX_PIXELS, "16-bit PNG dimensions exceed the supported limit.")
        checked(depth == 16 && (colorType == RGB || colorType == RGBA || (allowSrgbGrayscale && grayscale)),
            if (allowSrgbGrayscale) "Only 16-bit RGB, RGBA or explicit sRGB grayscale PNG is supported."
            else "Only 16-bit RGB or RGBA PNG is supported.")
        checked(header.get().toInt() == 0 && header.get().toInt() == 0 && header.get().toInt() == 0,
            "Only standard noninterlaced PNG compression and filtering are supported.")

        var intent: Int? = null
        var gamma: Int? = null
        var colorants: IntArray? = null
        var profile: EmbeddedProfile? = null
        var rec2020Pq = false
        var sawMasteringDisplay = false
        var sawContentLight = false
        var sawXmp = false
        var sawExif = false
        var imageDataEnded = false
        var image: ImageData? = null
        val scratch = ByteArray(BUFFER_BYTES)
        try {
            while (true) {
                cancelCheck()
                val chunk = input.nextChunk()
                when (chunk.type) {
                    SRGB -> {
                        checked(!requireRec2020Pq, "This HDR import requires explicit Rec.2020 PQ color metadata.")
                        checked(intent == null && image == null && profile == null, "Duplicate or misplaced sRGB chunk.")
                        intent = input.readSmall(chunk, 1)[0].toInt()
                        checked(intent in 0..3, "Invalid sRGB rendering intent.")
                    }
                    CICP -> {
                        val signal = input.readSmall(chunk, 4)
                        if (requireRec2020Pq) {
                            checked(!rec2020Pq && image == null && signal.contentEquals(rec2020PqColorSignal),
                                "Expected one full-range Rec.2020 PQ RGB color declaration before IDAT.")
                            rec2020Pq = true
                        } else {
                            if (isHdrTransfer(signal[1].toInt())) {
                                throw UnsupportedOpenColorSignal(
                                    "HDR PNG cannot be opened in 16-bit mode. " + HDR_OPEN_GUIDE
                                )
                            }
                            throw IOException("Unsupported PNG chunk: cICP.")
                        }
                    }
                    MDCV, CLLI -> {
                        val name = chunkName(chunk.type)
                        checked(requireRec2020Pq, "Unsupported PNG chunk: $name.")
                        val masteringDisplay = chunk.type == MDCV
                        val seen = if (masteringDisplay) sawMasteringDisplay else sawContentLight
                        checked(!seen && image == null, "Duplicate or misplaced $name chunk.")
                        val length = if (masteringDisplay) 24 else 8
                        val metadata = ByteBuffer.wrap(input.readSmall(chunk, length))
                        // PNG four-byte unsigned integers are limited to 2^31 - 1.
                        checked(metadata.getInt(length - 8) >= 0 && metadata.getInt(length - 4) >= 0,
                            "Invalid luminance value in PNG $name.")
                        // These fields describe mastering and content light. cICP still defines the samples.
                        if (masteringDisplay) sawMasteringDisplay = true else sawContentLight = true
                    }
                    ICCP -> {
                        checked(!grayscale, "16-bit grayscale PNG requires an explicit sRGB chunk.")
                        checked(allowWorkingIcc, "Unsupported PNG chunk: iCCP.")
                        checked(profile == null && image == null && intent == null,
                            "Duplicate, conflicting or misplaced PNG ICC profile.")
                        checked(chunk.length in 4..MAX_ICCP_BYTES, "PNG ICC profile exceeds the supported size.")
                        profile = readEmbeddedProfile(input.readSmall(chunk, chunk.length), cancelCheck)
                    }
                    GAMA -> {
                        checked(!requireRec2020Pq, "HDR PQ import does not support PNG gamma fallback metadata.")
                        checked(gamma == null && image == null, "Duplicate or misplaced gAMA chunk.")
                        gamma = ByteBuffer.wrap(input.readSmall(chunk, 4)).getInt()
                        if (!allowWorkingIcc) checked(gamma == SRGB_GAMMA, "PNG gamma is incompatible with sRGB.")
                    }
                    CHRM -> {
                        checked(!requireRec2020Pq, "HDR PQ import does not support PNG chromaticity fallback metadata.")
                        checked(colorants == null && image == null, "Duplicate or misplaced cHRM chunk.")
                        val values = ByteBuffer.wrap(input.readSmall(chunk, 32))
                        colorants = IntArray(8) { values.getInt() }
                        if (!allowWorkingIcc) checked(colorants.contentEquals(srgbChromaticities),
                            "PNG chromaticities are incompatible with sRGB.")
                    }
                    EXIF -> {
                        checked(!requireRec2020Pq && !sawExif && image == null, "Unsupported, repeated or misplaced PNG EXIF.")
                        input.readExifChunk(chunk)
                        sawExif = true
                    }
                    ITXT -> {
                        checked((!requireRec2020Pq || (rec2020Pq && image == null)) && !sawXmp, "Unsupported or repeated PNG XMP text.")
                        input.readXmpChunk(chunk)
                        sawXmp = true
                        imageDataEnded = image != null
                    }
                    IDAT -> {
                        checked(!imageDataEnded, "PNG IDAT chunks must be consecutive.")
                        val data = image ?: run {
                            checked(!grayscale || intent != null, "16-bit grayscale PNG requires an explicit sRGB chunk.")
                            val untagged = intent == null && profile == null && gamma == null && colorants == null
                            val renderingIntent = when {
                                requireRec2020Pq -> {
                                    checked(rec2020Pq, "An explicit full-range Rec.2020 PQ declaration is required.")
                                    0
                                }
                                assignedSpace != null -> {
                                    checked(untagged, "A source profile can only be assigned to an untagged PNG.")
                                    0
                                }
                                inspectUntagged && untagged -> null
                                else -> intent ?: profile?.intent ?: throw IOException(if (allowWorkingIcc)
                                    "An explicit sRGB or supported embedded ICC profile is required."
                                else "An explicit sRGB chunk is required.")
                            }
                            val info = renderingIntent?.let { value ->
                                val space = assignedSpace ?: profile?.space ?: PrecisionTiff16.ColorSpace.SRGB
                                val expectedColors = if (space == PrecisionTiff16.ColorSpace.SRGB) srgbChromaticities
                                    else displayP3Chromaticities
                                // A recognized ICC permits small rounded legacy fallback hints.
                                val gammaTolerance = if (profile == null) 0 else 5
                                val colorTolerance = if (profile == null) 0 else 2
                                checked(gamma == null || abs(checkNotNull(gamma).toLong() - SRGB_GAMMA) <= gammaTolerance,
                                    "PNG gamma conflicts with the declared RGB profile.")
                                val hints = colorants
                                checked(hints == null || hints.indices.all { i ->
                                    abs(hints[i].toLong() - expectedColors[i]) <= colorTolerance
                                }, "PNG chromaticities conflict with the declared RGB profile.")
                                Info(width, height, hasAlpha, value, space)
                            }
                            ImageData(width, height, hasAlpha, grayscale, info, cancelCheck).also { image = it }
                        }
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

    /** Read one uncompressed Adobe XMP packet from a verified PNG16 stage without decoding pixels. */
    internal fun readEmbeddedXmp(source: InputStream, checkActive: () -> Unit = {}): ByteArray? =
        readEmbeddedPacket(source, ITXT, "XMP text", checkActive) { input, chunk -> input.readXmpChunk(chunk) }

    /** Read bare TIFF EXIF from a verified PNG stage using the same CRC and stream limits. */
    internal fun readEmbeddedExif(source: InputStream, checkActive: () -> Unit = {}): ByteArray? =
        readEmbeddedPacket(source, EXIF, "EXIF", checkActive) { input, chunk -> input.readExifChunk(chunk) }

    private fun readEmbeddedPacket(
        source: InputStream, type: Int, label: String, checkActive: () -> Unit,
        read: (PngInput, Chunk) -> ByteArray
    ): ByteArray? {
        val input = PngInput(DataInputStream(source))
        input.readSignature()
        val header = input.nextChunk()
        checked(header.type == IHDR, "PNG must start with IHDR.")
        input.readSmall(header, 13)
        val scratch = ByteArray(BUFFER_BYTES)
        var packet: ByteArray? = null
        var sawImageData = false
        while (true) {
            checkActive()
            val chunk = input.nextChunk()
            when (chunk.type) {
                type -> {
                    checked(packet == null, "PNG $label is repeated.")
                    checked(type != EXIF || !sawImageData, "PNG EXIF must precede image data.")
                    packet = read(input, chunk)
                }
                IEND -> {
                    input.readSmall(chunk, 0)
                    checked(input.atEnd(), "Data follows PNG IEND.")
                    return packet
                }
                else -> {
                    if (chunk.type == IDAT) sawImageData = true
                    input.readData(chunk, scratch) { _, _ -> checkActive() }
                }
            }
        }
    }

    private fun PngInput.readExifChunk(chunk: Chunk): ByteArray {
        checked(chunk.length in 8..MAX_EXIF_BYTES, "PNG EXIF exceeds the supported packet size or is truncated.")
        val payload = readSmall(chunk, chunk.length)
        val header = ByteBuffer.wrap(payload).int
        checked(header == 0x49492A00 || header == 0x4D4D002A, "PNG EXIF must start with a TIFF header.")
        return payload
    }

    private fun PngInput.readXmpChunk(chunk: Chunk): ByteArray {
        val maximum = xmpHeader.size + RegularCatalogXmp.MAX_BYTES
        checked(chunk.length in (xmpHeader.size + 1)..maximum, "PNG XMP exceeds the supported packet size.")
        val payload = readSmall(chunk, chunk.length)
        checked(xmpHeader.indices.all { payload[it] == xmpHeader[it] }, "Unsupported PNG iTXt XMP header.")
        return payload.copyOfRange(xmpHeader.size, payload.size)
    }

    private data class EmbeddedProfile(val space: PrecisionTiff16.ColorSpace, val intent: Int)

    private fun readEmbeddedProfile(payload: ByteArray, cancelCheck: () -> Unit): EmbeddedProfile {
        val nameEnd = payload.indexOf(0)
        checked(nameEnd in 1..79 && nameEnd + 2 < payload.size && payload[nameEnd + 1] == 0.toByte(),
            "Invalid embedded PNG ICC profile header.")
        checked(payload[0] != 32.toByte() && payload[nameEnd - 1] != 32.toByte() &&
            (0 until nameEnd).all { index ->
                val char = payload[index].toInt() and 255
                (char in 32..126 || char in 161..255) &&
                    (char != 32 || index == 0 || payload[index - 1] != 32.toByte())
            }, "Invalid PNG ICC profile name.")

        val inflater = Inflater()
        val expanded = ByteArray(PrecisionTiff16.MAX_PROFILE_BYTES + 1)
        var bytes = 0
        try {
            inflater.setInput(payload, nameEnd + 2, payload.size - nameEnd - 2)
            while (!inflater.finished()) {
                cancelCheck()
                val count = inflater.inflate(expanded, bytes, expanded.size - bytes)
                bytes += count
                checked(bytes <= PrecisionTiff16.MAX_PROFILE_BYTES && (count > 0 || inflater.finished()),
                    "Truncated, invalid or oversized embedded PNG ICC profile.")
            }
            checked(inflater.remaining == 0 && bytes >= 132, "Invalid PNG ICC profile framing.")
        } catch (error: DataFormatException) {
            throw IOException("Invalid compressed PNG ICC profile.", error)
        } finally {
            inflater.end()
        }
        val profile = expanded.copyOf(bytes)
        val color = try {
            PrecisionTiff16.workingProfileColorSpace(profile)
        } catch (error: IllegalArgumentException) {
            throw IOException("Only supported sRGB or Display P3 matrix ICC profiles can be opened.", error)
        }
        return EmbeddedProfile(color, ByteBuffer.wrap(profile).getInt(64))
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
        private val width: Int,
        private val height: Int,
        private val hasAlpha: Boolean,
        private val grayscale: Boolean,
        private val info: Info?,
        private val cancelCheck: () -> Unit
    ) {
        private val rasterChannels = if (hasAlpha) 4 else 3
        // A picker can validate untagged scanlines without retaining a renderable raster.
        private val samples = info?.let { ShortArray(width * height * rasterChannels) }
        // Filters operate on the encoded samples, before expanding gray to the canonical RGB raster.
        private val pixelBytes = 2 * (if (grayscale) rasterChannels - 2 else rasterChannels)
        private var row = ByteArray(1 + width * pixelBytes)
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
            checked(rows < height, "PNG has more image data than its dimensions allow.")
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
            if (samples != null) {
                if (grayscale) {
                    for (i in 1 until row.size step pixelBytes) {
                        val gray = readSample(i)
                        repeat(3) { samples[sampleIndex++] = gray }
                        if (hasAlpha) samples[sampleIndex++] = readSample(i + 2)
                    }
                } else {
                    for (i in 1 until row.size step 2) samples[sampleIndex++] = readSample(i)
                }
            }
            val old = previous
            previous = row
            row = old
            rowUsed = 0
            rows++
        }

        private fun readSample(offset: Int): Short {
            val high = row[offset].toInt() and 255
            val low = row[offset + 1].toInt() and 255
            return ((high shl 8) or low).toShort()
        }

        fun finish(): DecodedImage {
            checked(inflater.finished() && rows == height && rowUsed == 0,
                "PNG image data does not match its declared dimensions.")
            return DecodedImage(width, height, samples?.let { Raster(checkNotNull(info), it) })
        }

        fun close() = inflater.end()
    }

    private fun encode(
        info: Info,
        destination: OutputStream,
        cancelCheck: () -> Unit,
        rec2020Pq: Boolean = false,
        bitDepth: Int = 16,
        xmpPacket: ByteArray? = null,
        fillRow: (Int, ByteArray) -> Unit
    ) {
        require(xmpPacket == null || xmpPacket.size in 1..RegularCatalogXmp.MAX_BYTES)
        val output = DataOutputStream(destination)
        output.write(signature)
        val colorType = if (info.hasAlpha) RGBA else RGB
        val header = ByteBuffer.allocate(13).putInt(info.width).putInt(info.height)
            .put(bitDepth.toByte()).put(colorType.toByte()).put(0).put(0).put(0).array()
        writeChunk(output, IHDR, header)
        if (rec2020Pq) {
            // PNG Third Edition cICP: BT.2020 primaries, PQ transfer, RGB, full range.
            writeChunk(output, CICP, byteArrayOf(9, 16, 0, 1))
        } else if (info.colorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3) {
            val payload = ByteArrayOutputStream()
            payload.write("Display P3".toByteArray(Charsets.ISO_8859_1))
            payload.write(0) // Profile name terminator.
            payload.write(0) // PNG iCCP zlib compression method.
            DeflaterOutputStream(payload).use { it.write(PrecisionWorkingProfiles.bytes(info.colorSpace)) }
            writeChunk(output, ICCP, payload.toByteArray())
        } else {
            writeChunk(output, SRGB, byteArrayOf(info.renderingIntent.toByte()))
            writeChunk(output, GAMA, ByteBuffer.allocate(4).putInt(SRGB_GAMMA).array())
        }
        if (xmpPacket != null) writeChunk(output, ITXT, xmpHeader + xmpPacket)

        val channels = if (info.hasAlpha) 4 else 3
        val row = ByteArray(1 + info.width * channels * (bitDepth / 8))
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
            repeat(info.height) { index ->
                cancelCheck()
                fillRow(index, row)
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

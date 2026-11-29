package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.math.pow
import kotlin.math.roundToInt

/** A calibrated DNG source bound to the exact captured bytes and active pixel dimensions. */
internal class RegularDngSource private constructor(
    override val identity: RegularPrecisionSource.Identity,
    val metadata: DngSensor.Metadata,
    private val frame: DngColorTransform.VerifiedFrame
) : RegularDevelopSource {
    override val format = RegularPrecisionFormat.DNG
    class SourceChanged : IOException("The DNG source no longer matches the opened photo.")

    /** Writes a native 16-bit opaque sRGB PNG. The caller owns and publishes the staged stream. */
    override fun writePng(
        destination: OutputStream,
        exposureEv: Float,
        cancelCheck: () -> Unit
    ): PrecisionPng16.Info = PrecisionPng16.writeLinearSrgb(
        frame.width, frame.height, destination, exposureEv, cancelCheck
    ) { y, row -> frame.writeLinearRgbRow(y, row, cancelCheck) }

    override fun linearRows(
        colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
    ): RegularLinearRows {
        val target = when (colorSpace) {
            PrecisionTiff16.ColorSpace.SRGB -> DngColorTransform.Space.LINEAR_SRGB
            PrecisionTiff16.ColorSpace.DISPLAY_P3 -> DngColorTransform.Space.LINEAR_DISPLAY_P3
        }
        val working = frame.inSpace(target)
        return RegularLinearRows(false) { y, row -> working.writeLinearRgbRow(y, row, checkActive) }
    }

    override fun writeTiff(
        destination: OutputStream,
        colorSpace: PrecisionTiff16.ColorSpace,
        exposureEv: Float,
        cancelCheck: () -> Unit
    ): PrecisionTiff16.Info {
        cancelCheck()
        val rows = linearRows(colorSpace, cancelCheck)
        return PrecisionTiff16.writeLinearRgb(
            frame.width, frame.height, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
            exposureEv = exposureEv, cancelCheck = cancelCheck, fillRow = rows.read
        )
    }

    /** Returns a nearest-center, opaque sRGB8 display proxy from the same calibrated linear rows. */
    override fun displayProxy(
        maxEdge: Int,
        exposureEv: Float,
        cancelCheck: () -> Unit
    ): PrecisionPng16.DisplayProxy {
        require(maxEdge in 1..PrecisionPng16.MAX_EDGE) { "Display proxy edge exceeds the supported limit." }
        require(exposureEv.isFinite() && exposureEv in -2f..2f) { "Exposure must be from -2 to +2 EV." }
        cancelCheck()
        val longer = maxOf(frame.width, frame.height)
        fun fit(side: Int) = if (longer <= maxEdge) side
            else ((side * maxEdge + longer / 2) / longer).coerceAtLeast(1)
        val width = fit(frame.width)
        val height = fit(frame.height)
        val row = FloatArray(frame.width * 3)
        val pixels = IntArray(width * height)
        val factor = 2.0.pow(exposureEv.toDouble())
        for (y in 0 until height) {
            cancelCheck()
            val sourceY = (2 * y + 1) * frame.height / (2 * height)
            frame.writeLinearRgbRow(sourceY, row, cancelCheck)
            for (x in 0 until width) {
                val sourceX = (2 * x + 1) * frame.width / (2 * width)
                val offset = sourceX * 3
                val red = displaySample(row[offset], factor)
                val green = displaySample(row[offset + 1], factor)
                val blue = displaySample(row[offset + 2], factor)
                pixels[y * width + x] = (255 shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
        cancelCheck()
        return PrecisionPng16.DisplayProxy(width, height, pixels)
    }

    companion object {
        private const val READ_BLOCK_BYTES = 16 * 1024
        private const val HEX = "0123456789abcdef"

        /**
         * Captures one bounded stream through EOF. Only the caller owns or closes the stream.
         * The same bytes that supplied the identity must supply the verified color profile.
         */
        fun open(
            source: InputStream,
            expected: RegularPrecisionSource.Identity? = null,
            cancelCheck: () -> Unit = {}
        ): RegularDngSource {
            val captured = capture(source, expected, cancelCheck)
            val sensor = DngSensor.decode(captured.bytes, cancelCheck)
            val crop = sensor.metadata.defaultCrop
            val actual = RegularPrecisionSource.Identity(
                captured.sha256, captured.bytes.size.toLong(), crop.width, crop.height
            )
            if (expected != null && actual != expected) throw SourceChanged()
            val frame = DngColorTransform.fromVerifiedFrame(sensor, DngColorTransform.Space.LINEAR_SRGB)
            cancelCheck()
            return RegularDngSource(actual, sensor.metadata, frame)
        }

        private data class Captured(val bytes: ByteArray, val sha256: String)

        private fun capture(
            source: InputStream,
            expected: RegularPrecisionSource.Identity?,
            cancelCheck: () -> Unit
        ): Captured {
            val limit = expected?.byteLength?.toInt() ?: DngSensor.MAX_SOURCE_BYTES
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = ByteArray(minOf(READ_BLOCK_BYTES, limit))
            var length = 0
            while (length < limit) {
                cancelCheck()
                if (length == bytes.size) bytes = bytes.copyOf(minOf(bytes.size * 2, limit))
                val requested = minOf(READ_BLOCK_BYTES, bytes.size - length)
                val count = source.read(bytes, length, requested)
                if (count == -1) break
                if (count !in 0..requested) throw IOException("Invalid read from the DNG source stream.")
                val received = if (count != 0) count else {
                    val value = source.read()
                    if (value == -1) break
                    bytes[length] = value.toByte()
                    1
                }
                digest.update(bytes, length, received)
                length += received
            }
            cancelCheck()
            // A non-stored byte distinguishes an exact EOF from a longer replacement.
            if (length == limit && source.read() != -1) {
                if (expected != null) throw SourceChanged()
                throw DngSensor.Unsupported("DNG exceeds the supported input byte limit.")
            }
            cancelCheck()
            val sha256 = buildString(64) {
                for (byte in digest.digest()) {
                    val value = byte.toInt() and 255
                    append(HEX[value ushr 4])
                    append(HEX[value and 15])
                }
            }
            if (expected != null && (length.toLong() != expected.byteLength || sha256 != expected.sha256)) {
                throw SourceChanged()
            }
            return Captured(if (bytes.size == length) bytes else bytes.copyOf(length), sha256)
        }

        private fun displaySample(linear: Float, factor: Double): Int {
            val clipped = (linear * factor).coerceIn(0.0, 1.0)
            val encoded = if (clipped <= .0031308) clipped * 12.92
                else 1.055 * clipped.pow(1.0 / 2.4) - .055
            return (encoded * 255).roundToInt().coerceIn(0, 255)
        }
    }
}

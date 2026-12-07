package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

/** A managed TIFF16 working source with its exact captured image and profile identity. */
internal class RegularTiffSource private constructor(
    private val frame: PrecisionTiff16Reader.Frame
) : RegularDevelopSource {
    override val identity: RegularPrecisionSource.Identity get() = frame.identity
    override val format = RegularPrecisionFormat.TIFF16
    val colorSpace: PrecisionTiff16.ColorSpace get() = frame.info.colorSpace
    private val channels = if (frame.info.hasAlpha) 4 else 3

    class SourceChanged : IOException("The TIFF16 source no longer matches the opened photo.")

    override fun linearRows(
        colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
    ): RegularLinearRows = RegularLinearRows(frame.info.hasAlpha) { y, row ->
        writeWorkingRow(y, row, colorSpace, checkActive)
    }

    override fun writeTiff(
        destination: OutputStream,
        colorSpace: PrecisionTiff16.ColorSpace,
        exposureEv: Float,
        cancelCheck: () -> Unit
    ): PrecisionTiff16.Info = PrecisionTiff16.writeLinearRgb(
        frame.info.width, frame.info.height, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
        hasAlpha = frame.info.hasAlpha, exposureEv = exposureEv, cancelCheck = cancelCheck
    ) { y, row -> writeWorkingRow(y, row, colorSpace, cancelCheck) }

    override fun writePng(
        destination: OutputStream,
        exposureEv: Float,
        cancelCheck: () -> Unit
    ): PrecisionPng16.Info = PrecisionPng16.writeLinearSrgb(
        frame.info.width, frame.info.height, destination,
        hasAlpha = frame.info.hasAlpha, exposureEv = exposureEv, cancelCheck = cancelCheck
    ) { y, row -> writeWorkingRow(y, row, PrecisionTiff16.ColorSpace.SRGB, cancelCheck) }

    /** Produces an sRGB8 nearest-center display proxy from the same managed linear samples. */
    override fun displayProxy(
        maxEdge: Int,
        exposureEv: Float,
        cancelCheck: () -> Unit
    ): PrecisionPng16.DisplayProxy {
        require(maxEdge in 1..PrecisionPng16.MAX_EDGE) { "Display proxy edge exceeds the supported limit." }
        require(exposureEv.isFinite() && exposureEv in -2f..2f) { "Exposure must be from -2 to +2 EV." }
        cancelCheck()
        val sourceWidth = frame.info.width
        val sourceHeight = frame.info.height
        val longer = maxOf(sourceWidth, sourceHeight)
        fun fit(side: Int) = if (longer <= maxEdge) side
            else ((side * maxEdge + longer / 2) / longer).coerceAtLeast(1)
        val width = fit(sourceWidth)
        val height = fit(sourceHeight)
        val row = FloatArray(sourceWidth * channels)
        val pixels = IntArray(width * height)
        val factor = 2.0.pow(exposureEv.toDouble())
        for (y in 0 until height) {
            cancelCheck()
            val sourceY = (2 * y + 1) * sourceHeight / (2 * height)
            writeWorkingRow(sourceY, row, PrecisionTiff16.ColorSpace.SRGB, cancelCheck)
            for (x in 0 until width) {
                val sourceX = (2 * x + 1) * sourceWidth / (2 * width)
                val offset = sourceX * channels
                val red = displaySample(row[offset], factor)
                val green = displaySample(row[offset + 1], factor)
                val blue = displaySample(row[offset + 2], factor)
                val alpha = if (channels == 4) (row[offset + 3].toDouble() * 255).roundToInt() else 255
                pixels[y * width + x] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
        cancelCheck()
        return PrecisionPng16.DisplayProxy(width, height, pixels)
    }

    internal fun writeWorkingRow(
        y: Int,
        row: FloatArray,
        space: PrecisionTiff16.ColorSpace,
        cancelCheck: () -> Unit
    ) {
        frame.writeLinearRgbRow(y, row, cancelCheck)
        convertLinearWorkingRgbRow(row, channels, colorSpace, space, cancelCheck)
    }

    companion object {
        fun open(
            source: InputStream,
            expected: RegularPrecisionSource.Identity? = null,
            cancelCheck: () -> Unit = {}
        ): RegularTiffSource {
            val frame = PrecisionTiff16Reader.Frame.read(source, cancelCheck, assignment = expected?.assignedSourceProfile)
            if (expected != null && frame.identity != expected) throw SourceChanged()
            return RegularTiffSource(frame)
        }

        fun openForPicker(source: InputStream, cancelCheck: () -> Unit): RegularPrecisionSource.OpenResult =
            try {
                val frame = PrecisionTiff16Reader.Frame.read(source, cancelCheck, inspectUntagged = true)
                RegularPrecisionSource.OpenResult.Opened(RegularTiffSource(frame))
            } catch (untagged: PrecisionTiff16Reader.AssignmentRequired) {
                RegularPrecisionSource.OpenResult.AssignmentRequired(untagged.identity)
            }

        private fun displaySample(linear: Float, factor: Double): Int {
            val clipped = (linear * factor).coerceIn(0.0, 1.0)
            val encoded = if (clipped <= .0031308) clipped * 12.92
                else 1.055 * clipped.pow(1.0 / 2.4) - .055
            return (encoded * 255).roundToInt().coerceIn(0, 255)
        }
    }
}

// W3C CSS Color 4: linear RGB to D65 XYZ, then D65 XYZ to the target linear RGB.
private val srgbToDisplayP3 = doubleArrayOf(
    .8224619687143624, .1775380312856379,
    .03319419885096157, .9668058011490381,
    .01708263072112004, .0723974406639635, .9105199286149166
)
private val displayP3ToSrgb = doubleArrayOf(
    1.2249401762805596, -.22494017628056007,
    -.0420569547096881, 1.0420569547096883,
    -.019637554590334436, -.07863604555063193, 1.0982736001409663
)

/** Converts a complete interleaved linear row and leaves any straight alpha samples intact. */
internal fun convertLinearWorkingRgbRow(
    row: FloatArray,
    channels: Int,
    source: PrecisionTiff16.ColorSpace,
    destination: PrecisionTiff16.ColorSpace,
    cancelCheck: () -> Unit
) {
    if (source == destination) return
    val matrix = if (source == PrecisionTiff16.ColorSpace.SRGB) srgbToDisplayP3 else displayP3ToSrgb
    for (x in 0 until row.size / channels) {
        if (x % 64 == 0) cancelCheck()
        val offset = x * channels
        val red = row[offset].toDouble()
        val green = row[offset + 1].toDouble()
        val blue = row[offset + 2].toDouble()
        row[offset] = (matrix[0] * red + matrix[1] * green).toFloat()
        row[offset + 1] = (matrix[2] * red + matrix[3] * green).toFloat()
        row[offset + 2] = (matrix[4] * red + matrix[5] * green + matrix[6] * blue).toFloat()
    }
    cancelCheck()
}

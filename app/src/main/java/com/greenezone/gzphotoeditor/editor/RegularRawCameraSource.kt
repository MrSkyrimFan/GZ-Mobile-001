package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

/** Develops registered camera RAW rows while keeping the exact original as the immutable owner. */
internal class RegularRawCameraSource private constructor(
    override val identity: RegularPrecisionSource.Identity,
    override val format: RegularPrecisionFormat,
    private val writeCameraRow: (Int, Int, Int, FloatArray, () -> Unit) -> Unit,
    private val srgb: DngColorTransform,
    private val displayP3: DngColorTransform
) : RegularDevelopSource {
    override fun linearRows(
        colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
    ): RegularLinearRows {
        val transform = when (colorSpace) {
            PrecisionTiff16.ColorSpace.SRGB -> srgb
            PrecisionTiff16.ColorSpace.DISPLAY_P3 -> displayP3
        }
        val pieces = (identity.width + DngSensor.MAX_EDGE - 1) / DngSensor.MAX_EDGE
        val span = identity.width / pieces
        check(span * pieces == identity.width)
        val camera = FloatArray(span * 3)
        val output = FloatArray(camera.size)
        return RegularLinearRows(false) { y, destination ->
            require(destination.size >= identity.width * 3)
            // Divide registered native sizes into equal rows within the matrix transform's bound.
            for (start in 0 until identity.width step span) {
                writeCameraRow(y, start, span, camera, checkActive)
                transform.writeLinearRgbRow(camera, output, checkActive)
                output.copyInto(destination, start * 3)
            }
        }
    }

    override fun writePng(destination: OutputStream, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.Info {
        val rows = linearRows(PrecisionTiff16.ColorSpace.SRGB, cancelCheck)
        return PrecisionPng16.writeLinearSrgb(
            identity.width, identity.height, destination, false, exposureEv, cancelCheck, format, rows.read
        )
    }

    override fun writeTiff(
        destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace, exposureEv: Float,
        cancelCheck: () -> Unit
    ): PrecisionTiff16.Info {
        val rows = linearRows(colorSpace, cancelCheck)
        return PrecisionTiff16.writeLinearRgb(
            identity.width, identity.height, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
            hasAlpha = false, exposureEv = exposureEv, cancelCheck = cancelCheck, sourceFormat = format,
            fillRow = rows.read
        )
    }

    override fun displayProxy(maxEdge: Int, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.DisplayProxy {
        require(maxEdge in 1..PrecisionPng16.MAX_EDGE && exposureEv in -2f..2f)
        val nativeWidth = identity.width
        val nativeHeight = identity.height
        val longer = maxOf(nativeWidth, nativeHeight)
        val width = precisionPreviewSide(nativeWidth, longer, maxEdge)
        val height = precisionPreviewSide(nativeHeight, longer, maxEdge)
        val row = FloatArray(nativeWidth * 3)
        val pixels = IntArray(width * height)
        val rows = linearRows(PrecisionTiff16.ColorSpace.SRGB, cancelCheck)
        val scale = 2.0.pow(exposureEv.toDouble())
        for (y in 0 until height) {
            cancelCheck()
            rows.read((2 * y + 1) * nativeHeight / (2 * height), row)
            for (x in 0 until width) {
                if (x and 127 == 0) cancelCheck()
                val i = (2 * x + 1) * nativeWidth / (2 * width) * 3
                val r = display(row[i], scale)
                val g = display(row[i + 1], scale)
                val b = display(row[i + 2], scale)
                pixels[y * width + x] = (255 shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        cancelCheck()
        return PrecisionPng16.DisplayProxy(width, height, pixels)
    }

    private fun display(sample: Float, scale: Double): Int {
        val linear = (sample * scale).coerceIn(0.0, 1.0)
        val value = if (linear <= .0031308) linear * 12.92 else 1.055 * linear.pow(1.0 / 2.4) - .055
        return (value * 255).roundToInt()
    }

    companion object {
        fun open(
            source: InputStream, variant: RegularRawCameraCapability,
            expected: RegularPrecisionSource.Identity?, checkActive: () -> Unit
        ): RegularRawCameraSource {
            val identity: RegularPrecisionSource.Identity
            val neutral: List<Double>
            val writeRow: (Int, Int, Int, FloatArray, () -> Unit) -> Unit
            if (variant == RegularRawCameraCapability.CANON_EOS_350D_LOSSLESS_12) {
                val sensor = Canon350DCr2Sensor.open(source, expected, checkActive)
                identity = RegularPrecisionSource.Identity(sensor.sha256, sensor.byteLength, variant.width, variant.height)
                neutral = sensor.asShotNeutral
                writeRow = sensor::writeCameraRow
            } else {
                val sensor = NikonPackedNefSensor.open(source, variant, checkActive)
                identity = RegularPrecisionSource.Identity(sensor.sha256, sensor.byteLength, variant.width, variant.height)
                if (expected != null && expected != identity)
                    throw IOException("The NEF source no longer matches the opened photo.")
                neutral = sensor.asShotNeutral
                writeRow = sensor::writeCameraRow
            }
            checkActive()
            val coefficients = variant.xyzToCameraReference()
            val srgb: DngColorTransform
            val displayP3: DngColorTransform
            try {
                srgb = DngColorTransform.fromSingleCalibration(coefficients, neutral, DngColorTransform.Space.LINEAR_SRGB)
                displayP3 = DngColorTransform.fromSingleCalibration(coefficients, neutral, DngColorTransform.Space.LINEAR_DISPLAY_P3)
            } catch (failure: IllegalArgumentException) {
                throw IOException("The ${variant.camera} white balance is outside the supported calibration.", failure)
            }
            return RegularRawCameraSource(identity, variant.format, writeRow, srgb, displayP3)
        }
    }
}

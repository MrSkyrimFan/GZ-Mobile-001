package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

internal sealed interface RegularHdrLinearSource : RegularDevelopSource

internal fun RegularPrecisionFormat.isHdrLinear(): Boolean =
    this == RegularPrecisionFormat.HDR_FLOAT || this == RegularPrecisionFormat.REC2020_PQ_PNG16

/** Display-referred PQ original with full-range, linear-light working samples. */
internal class RegularHdrPqSource private constructor(
    override val identity: RegularPrecisionSource.Identity,
    private val frame: PrecisionPng16.Rec2020PqFrame
) : RegularHdrLinearSource {
    override val format = RegularPrecisionFormat.REC2020_PQ_PNG16
    private val channels = if (frame.info.hasAlpha) 4 else 3

    override fun linearRows(
        colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
    ): RegularLinearRows = RegularLinearRows(frame.info.hasAlpha) { y, row ->
        frame.readLinearSrgbRow(y, row, checkActive)
        convertLinearWorkingRgbRow(row, channels, PrecisionTiff16.ColorSpace.SRGB, colorSpace, checkActive)
    }

    override fun displayProxy(maxEdge: Int, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.DisplayProxy {
        require(maxEdge in 1..PrecisionPng16.MAX_EDGE && exposureEv.isFinite() && exposureEv in -2f..2f)
        val nativeWidth = identity.width
        val nativeHeight = identity.height
        val scale = minOf(1.0, maxEdge.toDouble() / maxOf(nativeWidth, nativeHeight))
        val width = (nativeWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (nativeHeight * scale).roundToInt().coerceAtLeast(1)
        val pixels = IntArray(width * height)
        val row = FloatArray(nativeWidth * channels)
        val gain = 2.0.pow(exposureEv.toDouble())
        fun display(value: Float): Int {
            val linear = (value * gain).coerceIn(0.0, 1.0)
            val encoded = if (linear <= .0031308) 12.92 * linear else 1.055 * linear.pow(1.0 / 2.4) - .055
            return (255 * encoded).roundToInt()
        }
        for (y in 0 until height) {
            frame.readLinearSrgbRow((2 * y + 1) * nativeHeight / (2 * height), row, cancelCheck)
            for (x in 0 until width) {
                if (x % 128 == 0) cancelCheck()
                val offset = (2 * x + 1) * nativeWidth / (2 * width) * channels
                val alpha = if (frame.info.hasAlpha) (255 * row[offset + 3]).roundToInt() else 255
                pixels[y * width + x] = (alpha shl 24) or (display(row[offset]) shl 16) or
                    (display(row[offset + 1]) shl 8) or display(row[offset + 2])
            }
        }
        cancelCheck()
        return PrecisionPng16.DisplayProxy(width, height, pixels)
    }

    override fun writePng(destination: OutputStream, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.Info =
        throw IOException("This HDR source needs an explicit output conversion.")

    override fun writeTiff(
        destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace, exposureEv: Float, cancelCheck: () -> Unit
    ): PrecisionTiff16.Info = throw IOException("This HDR source needs an explicit output conversion.")

    companion object {
        fun open(
            source: InputStream, expected: RegularPrecisionSource.Identity?, checkActive: () -> Unit
        ): RegularHdrPqSource {
            val input = RegularPrecisionSource.HashedSource(source)
            val frame = PrecisionPng16.Rec2020PqFrame.read(input, checkActive)
            val identity = input.identity(frame.info)
            if (expected != null && expected != identity) throw RegularPrecisionSource.SourceChanged()
            checkActive()
            return RegularHdrPqSource(identity, frame)
        }
    }
}

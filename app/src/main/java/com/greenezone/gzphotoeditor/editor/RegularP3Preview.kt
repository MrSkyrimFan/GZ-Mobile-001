package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.util.Half
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/** Managed SDR Display P3 raster for an Android wide-color preview window. */
internal fun RegularDevelopSource.developedP3Bitmap(
    maxEdge: Int,
    document: EditDocument,
    proof: RegularOutputProof?,
    scratchDirectory: File,
    checkActive: () -> Unit
): Bitmap {
    require(maxEdge in 1..PrecisionPng16.MAX_EDGE)
    val p3 = PrecisionTiff16.ColorSpace.DISPLAY_P3
    val sampled = proof?.sampleSpace(document.precisionProfile, inputWorkingProfile(), p3) ?: p3
    return withDevelopedRows(sampled, document, checkActive, scratchDirectory, maxEdge) {
            source, sourceWidth, sourceHeight ->
        val longer = maxOf(sourceWidth, sourceHeight)
        val width = precisionPreviewSide(sourceWidth, longer, maxEdge)
        val height = precisionPreviewSide(sourceHeight, longer, maxEdge)
        val channels = if (source.hasAlpha) 4 else 3
        val gain = 2.0.pow(document.grade.exposure.toDouble())
        val proofRow = proof?.let { RegularProofRow(it, gain, sourceWidth, source.hasAlpha, p3, sampled) }
        val previewGain = if (proof == null || proof.workingRange) gain else 1.0
        val p3ColorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3) as ColorSpace.Rgb
        val transfer = p3ColorSpace.oetf
        fun encode(linear: Double) = transfer.applyAsDouble(linear.coerceIn(0.0, 1.0)).toFloat()
        val warning = if (proof?.showsWarnings == true)
            Color.valueOf(0xff000000.toInt() or RegularProofRow.WARNING_RGB).convert(p3ColorSpace) else null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGBA_F16, source.hasAlpha, p3ColorSpace)
        try {
            val destination = ByteBuffer.allocate(bitmap.byteCount).order(ByteOrder.nativeOrder())
            val row = FloatArray(sourceWidth * channels)
            for (y in 0 until height) {
                checkActive()
                source.read((2 * y + 1) * sourceHeight / (2 * height), row)
                proofRow?.prepare(row, checkActive)
                destination.position(y * bitmap.rowBytes)
                for (x in 0 until width) {
                    if (x % 64 == 0) checkActive()
                    val sourceX = (2 * x + 1) * sourceWidth / (2 * width)
                    val at = sourceX * channels
                    val alpha = if (source.hasAlpha) row[at + 3].coerceIn(0f, 1f) else 1f
                    val marker = warning?.takeIf { proofRow?.isMarked(sourceX) == true }
                    // Android's RGBA_F16 bitmap stores R, G, B and coverage as
                    // native-order halves, with RGB premultiplied in the declared encoding.
                    destination.putShort(Half.toHalf((marker?.red() ?: encode(row[at] * previewGain)) * alpha))
                    destination.putShort(Half.toHalf((marker?.green() ?: encode(row[at + 1] * previewGain)) * alpha))
                    destination.putShort(Half.toHalf((marker?.blue() ?: encode(row[at + 2] * previewGain)) * alpha))
                    destination.putShort(Half.toHalf(alpha))
                }
            }
            checkActive()
            destination.rewind()
            bitmap.copyPixelsFromBuffer(destination)
            checkActive()
            bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }
}

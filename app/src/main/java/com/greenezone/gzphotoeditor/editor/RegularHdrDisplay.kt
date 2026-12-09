package com.greenezone.gzphotoeditor.editor

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Gainmap
import java.io.File
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

internal fun supportsRegularHdrPreview(api: Int, hardwareAccelerated: Boolean, hasHdrDisplay: Boolean): Boolean =
    api >= 34 && hardwareAccelerated && hasHdrDisplay

@TargetApi(34)
internal fun RegularHdrLinearSource.developedHdrPreview(
    maxEdge: Int, document: EditDocument, scratchDirectory: File, checkActive: () -> Unit
): Bitmap = withDevelopedRows(PrecisionTiff16.ColorSpace.DISPLAY_P3, document, checkActive, scratchDirectory) { rows, width, height ->
    rows.hdrGainmapPreview(width, height, maxEdge, document.grade.exposure, checkActive)
}

@TargetApi(34)
internal fun RegularLinearRows.hdrGainmapPreview(
    width: Int, height: Int, maxEdge: Int, exposureEv: Float, checkActive: () -> Unit
): Bitmap {
    require(width > 0 && height > 0 && maxEdge in 1..ImagePipeline.PREVIEW_MAX_EDGE)
    require(exposureEv.isFinite() && exposureEv in -2f..2f)
    val scale = minOf(1.0, maxEdge.toDouble() / maxOf(width, height))
    val outWidth = (width * scale).roundToInt().coerceAtLeast(1)
    val outHeight = (height * scale).roundToInt().coerceAtLeast(1)
    val channels = if (hasAlpha) 4 else 3
    val row = FloatArray(width * channels)
    val basePixels = IntArray(outWidth * outHeight)
    val gains = IntArray(basePixels.size)
    val exposure = 2.0.pow(exposureEv.toDouble())
    val headroom = HDR_PQ_PEAK.toDouble() / HDR_PQ_REFERENCE_WHITE
    val logHeadroom = ln(headroom)
    fun baseCode(value: Double): Int {
        val bounded = value.coerceIn(0.0, 1.0)
        val encoded = if (bounded <= .0031308) 12.92 * bounded else 1.055 * bounded.pow(1.0 / 2.4) - .055
        return (255 * encoded).roundToInt()
    }
    fun gainCode(value: Double): Int =
        if (value <= 1.0) 0 else (255 * ln(minOf(value, headroom)) / logHeadroom).roundToInt()

    for (y in 0 until outHeight) {
        checkActive()
        read((2 * y + 1) * height / (2 * outHeight), row)
        for (x in 0 until outWidth) {
            if (x % 128 == 0) checkActive()
            val index = (2 * x + 1) * width / (2 * outWidth) * channels
            val red = row[index] * exposure
            val green = row[index + 1] * exposure
            val blue = row[index + 2] * exposure
            val alpha = if (hasAlpha) (row[index + 3].coerceIn(0f, 1f) * 255).roundToInt() else 255
            val pixel = y * outWidth + x
            basePixels[pixel] = Color.argb(alpha, baseCode(red), baseCode(green), baseCode(blue))
            gains[pixel] = Color.rgb(gainCode(red), gainCode(green), gainCode(blue))
        }
    }
    checkActive()
    val base = Bitmap.createBitmap(basePixels, outWidth, outHeight, Bitmap.Config.ARGB_8888)
    var enhancement: Bitmap? = null
    try {
        base.setColorSpace(ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
        val content = Bitmap.createBitmap(gains, outWidth, outHeight, Bitmap.Config.ARGB_8888)
        enhancement = content
        val ratio = headroom.toFloat()
        base.setGainmap(Gainmap(content).apply {
            setRatioMin(1f, 1f, 1f)
            setRatioMax(ratio, ratio, ratio)
            setGamma(1f, 1f, 1f)
            setEpsilonSdr(0f, 0f, 0f)
            setEpsilonHdr(0f, 0f, 0f)
            setMinDisplayRatioForHdrTransition(1f)
            setDisplayRatioForFullHdr(ratio)
        })
        checkActive()
        return base
    } catch (error: Throwable) {
        base.recycle()
        enhancement?.recycle()
        throw error
    }
}

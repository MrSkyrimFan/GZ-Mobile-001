package com.greenezone.gzphotoeditor.editor

import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class RegularLinearRows(val hasAlpha: Boolean, val read: (Int, FloatArray) -> Unit)

internal fun RegularDevelopSource.writeDevelopedPng(
    destination: OutputStream, document: EditDocument, checkActive: () -> Unit
): PrecisionPng16.Info {
    val exposure = document.grade.exposure
    if (document.precisionLens.isNeutral) return writePng(destination, exposure, checkActive)
    val source = linearRows(PrecisionTiff16.ColorSpace.SRGB, checkActive)
    val optical = optics(source, document)
    return PrecisionPng16.writeLinearSrgb(
        identity.width, identity.height, destination, hasAlpha = source.hasAlpha,
        exposureEv = exposure, cancelCheck = checkActive
    ) { y, row -> optical.writeRow(y, row, checkActive) }
}

internal fun RegularDevelopSource.writeDevelopedTiff(
    destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument, checkActive: () -> Unit
): PrecisionTiff16.Info {
    val exposure = document.grade.exposure
    if (document.precisionLens.isNeutral) return writeTiff(destination, colorSpace, exposure, checkActive)
    val source = linearRows(colorSpace, checkActive)
    val optical = optics(source, document)
    return PrecisionTiff16.writeLinearRgb(
        identity.width, identity.height, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
        hasAlpha = source.hasAlpha, exposureEv = exposure, cancelCheck = checkActive
    ) { y, row -> optical.writeRow(y, row, checkActive) }
}

internal fun RegularDevelopSource.developedProxy(
    maxEdge: Int, document: EditDocument, checkActive: () -> Unit
): PrecisionPng16.DisplayProxy {
    val exposure = document.grade.exposure
    if (document.precisionLens.isNeutral) return displayProxy(maxEdge, exposure, checkActive)
    require(maxEdge in 1..PrecisionPng16.MAX_EDGE)
    val source = linearRows(PrecisionTiff16.ColorSpace.SRGB, checkActive)
    val optical = optics(source, document)
    val sourceWidth = identity.width
    val sourceHeight = identity.height
    val longer = maxOf(sourceWidth, sourceHeight)
    fun fit(side: Int) = if (longer <= maxEdge) side
        else ((side.toLong() * maxEdge + longer / 2) / longer).toInt().coerceAtLeast(1)
    val channels = if (source.hasAlpha) 4 else 3
    val width = fit(sourceWidth)
    val height = fit(sourceHeight)
    val pixels = IntArray(width * height)
    val row = FloatArray(sourceWidth * channels)
    val factor = 2.0.pow(exposure.toDouble())

    fun color(linear: Float): Int {
        val adjusted = (linear * factor).coerceIn(0.0, 1.0)
        val mapped = if (adjusted <= .0031308) 12.92 * adjusted
            else 1.055 * adjusted.pow(1.0 / 2.4) - .055
        return (255 * mapped).roundToInt()
    }

    for (y in 0 until height) {
        checkActive()
        optical.writeRow((2 * y + 1) * sourceHeight / (2 * height), row, checkActive)
        for (x in 0 until width) {
            if (x % 64 == 0) checkActive()
            val offset = (2 * x + 1) * sourceWidth / (2 * width) * channels
            val alpha = if (source.hasAlpha) (row[offset + 3] * 255).roundToInt() else 255
            pixels[y * width + x] = (alpha shl 24) or (color(row[offset]) shl 16) or
                (color(row[offset + 1]) shl 8) or color(row[offset + 2])
        }
    }
    checkActive()
    return PrecisionPng16.DisplayProxy(width, height, pixels)
}

private fun RegularDevelopSource.optics(source: RegularLinearRows, document: EditDocument): RegularOptics {
    require(document.supportsPrecisionRecipe())
    return RegularOptics(identity.width, identity.height, source.hasAlpha, document.precisionLens.calibration(), source.read)
}

package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

internal fun RegularHdrLinearSource.writeToneMappedSdrPng(
    destination: OutputStream, document: EditDocument, white: RegularHdrWhitePoint,
    scratchDirectory: File, colorSpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB,
    checkActive: () -> Unit = {}
): PrecisionPng16.Info = withToneMappedSdrRows(document, white, colorSpace, scratchDirectory, checkActive) { rows, width, height ->
    PrecisionPng16.writeLinearRgb(width, height, destination, rows.hasAlpha, colorSpace,
        exposureEv = 0f, cancelCheck = checkActive, sourceFormat = RegularPrecisionFormat.PNG16) { y, row ->
        rows.read(y, row)
    }
}

internal fun RegularHdrLinearSource.writeToneMappedSdrTiff(
    destination: OutputStream, document: EditDocument, white: RegularHdrWhitePoint,
    scratchDirectory: File, colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit = {}
): PrecisionTiff16.Info = withToneMappedSdrRows(document, white, colorSpace, scratchDirectory, checkActive) { rows, width, height ->
    PrecisionTiff16.writeLinearRgb(width, height, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
        hasAlpha = rows.hasAlpha, exposureEv = 0f, cancelCheck = checkActive) { y, row ->
        rows.read(y, row)
    }
}

internal fun RegularHdrLinearSource.writeSizedToneMappedSdr(
    destination: OutputStream, settings: ExportSettings, document: EditDocument, white: RegularHdrWhitePoint,
    scratchDirectory: File, colorSpace: PrecisionTiff16.ColorSpace, xmpPacket: ByteArray?, checkActive: () -> Unit
): ProPixelSize = withToneMappedSdrRows(document, white, colorSpace, scratchDirectory, checkActive) { rows, width, height ->
    rows.writeSizedNativeDelivery(destination, settings, colorSpace, width, height, RegularPrecisionFormat.PNG16,
        exposureGain = 1.0, xmpPacket = xmpPacket, checkActive = checkActive)
}

internal fun RegularHdrLinearSource.writeToneMappedSdrJpeg(
    destination: OutputStream, settings: ExportSettings, document: EditDocument, white: RegularHdrWhitePoint,
    scratchDirectory: File, checkActive: () -> Unit
): ProPixelSize = withToneMappedSdrRows(document, white, PrecisionTiff16.ColorSpace.SRGB,
    scratchDirectory, checkActive) { source, width, height ->
    val rows = source.hdrSdrJpegDeliveryRows(width, height, settings, checkActive)
    val output = requireNotNull(settings.customSize)
    val bitmap = Bitmap.createBitmap(output.width, output.height, Bitmap.Config.ARGB_8888)
    try {
        bitmap.setHasAlpha(false)
        val samples = FloatArray(output.width * 3)
        val pixels = IntArray(output.width)
        for (y in 0 until output.height) {
            checkActive()
            rows.read(y, samples)
            for (x in pixels.indices) {
                val at = x * 3
                pixels[x] = Color.rgb(display(samples[at]), display(samples[at + 1]), display(samples[at + 2]))
            }
            bitmap.setPixels(pixels, 0, output.width, 0, y, output.width, 1)
        }
        checkActive()
        check(ImageExportWriter.write(bitmap, settings, destination)) { "Could not encode the tone-mapped JPEG." }
        ProPixelSize(output.width, output.height)
    } finally {
        bitmap.recycle()
    }
}

internal fun RegularHdrLinearSource.toneMappedSdrJpegProxy(
    maxEdge: Int, document: EditDocument, white: RegularHdrWhitePoint, scratchDirectory: File,
    settings: ExportSettings, checkActive: () -> Unit
): PrecisionPng16.DisplayProxy = withToneMappedSdrRows(document, white, PrecisionTiff16.ColorSpace.SRGB,
    scratchDirectory, checkActive) { source, width, height ->
    require(maxEdge in 1..PrecisionPng16.MAX_EDGE)
    val rows = source.hdrSdrJpegDeliveryRows(width, height, settings, checkActive)
    val output = requireNotNull(settings.customSize)
    renderToneMappedSdrProxy(rows, output.width, output.height, maxEdge, warning = null, checkActive = checkActive)
}

internal fun RegularHdrLinearSource.toneMappedSdrProxy(
    maxEdge: Int, document: EditDocument, white: RegularHdrWhitePoint,
    scratchDirectory: File, colorSpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB,
    markOutsideSrgb: Boolean = false, warningRange: RegularProofWarningRange = RegularProofWarningRange.BOTH,
    checkActive: () -> Unit = {}
): PrecisionPng16.DisplayProxy {
    require(maxEdge in 1..PrecisionPng16.MAX_EDGE)
    require(!markOutsideSrgb || colorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3)
    val srgb = PrecisionTiff16.ColorSpace.SRGB
    return withToneMappedSdrRows(document, white, colorSpace, scratchDirectory, checkActive) { rows, width, height ->
        val screenRows = rows.retarget(colorSpace, srgb, checkActive)
        val warning = if (markOutsideSrgb) {
            RegularProofRow(RegularOutputProof(srgb, markClipped = true, warningRange = warningRange),
                1.0, width, rows.hasAlpha)
        } else null
        renderToneMappedSdrProxy(screenRows, width, height, maxEdge, warning, checkActive)
    }
}

private fun renderToneMappedSdrProxy(
    rows: RegularLinearRows, width: Int, height: Int, maxEdge: Int, warning: RegularProofRow?,
    checkActive: () -> Unit
): PrecisionPng16.DisplayProxy {
    val longer = maxOf(width, height)
    fun fit(side: Int) = if (longer <= maxEdge) side else
        ((side * maxEdge + longer / 2) / longer).coerceAtLeast(1)
    val fittedWidth = fit(width)
    val fittedHeight = fit(height)
    val pixels = IntArray(fittedWidth * fittedHeight)
    val channels = if (rows.hasAlpha) 4 else 3
    val row = FloatArray(channels * width)
    for (y in 0 until fittedHeight) {
        checkActive()
        rows.read((2 * y + 1) * height / (2 * fittedHeight), row)
        warning?.prepare(row, checkActive)
        for (x in 0 until fittedWidth) {
            if (x % 64 == 0) checkActive()
            val sourceX = (2 * x + 1) * width / (2 * fittedWidth)
            val offset = sourceX * channels
            val alpha = if (rows.hasAlpha) (row[offset + 3] * 255).roundToInt() else 255
            val rgb = if (warning?.isMarked(sourceX) == true) RegularProofRow.WARNING_RGB else
                (display(row[offset]) shl 16) or (display(row[offset + 1]) shl 8) or display(row[offset + 2])
            pixels[y * fittedWidth + x] = (alpha shl 24) or rgb
        }
    }
    checkActive()
    return PrecisionPng16.DisplayProxy(fittedWidth, fittedHeight, pixels)
}

private fun <T> RegularHdrLinearSource.withToneMappedSdrRows(
    document: EditDocument, white: RegularHdrWhitePoint, colorSpace: PrecisionTiff16.ColorSpace,
    scratchDirectory: File, checkActive: () -> Unit, output: (RegularLinearRows, Int, Int) -> T
): T {
    val map = RegularHdrToneMap(white, document.grade.exposure, colorSpace)
    val workingSpace = PrecisionTiff16.ColorSpace.SRGB
    return withDevelopedRows(workingSpace, document, checkActive, scratchDirectory) { source, width, height ->
        val converted = source.retarget(workingSpace, colorSpace, checkActive)
        val toneMapped = RegularLinearRows(converted.hasAlpha) { y, row ->
            converted.read(y, row)
            map.mapRow(row, converted.hasAlpha, checkActive)
        }
        output(toneMapped, width, height)
    }
}

private fun display(linear: Float): Int {
    val value = linear.toDouble().coerceIn(0.0, 1.0)
    val encoded = if (value <= .0031308) 12.92 * value else 1.055 * value.pow(1.0 / 2.4) - .055
    return (255 * encoded).roundToInt()
}

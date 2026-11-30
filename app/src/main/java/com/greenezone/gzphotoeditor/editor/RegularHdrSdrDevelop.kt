package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

internal fun RegularHdrLinearSource.writeToneMappedSdrPng(
    destination: OutputStream, document: EditDocument, white: RegularHdrWhitePoint,
    scratchDirectory: File, checkActive: () -> Unit = {}
): PrecisionPng16.Info = withToneMappedSdrRows(document, white, scratchDirectory, checkActive) { rows, width, height ->
    PrecisionPng16.writeLinearSrgb(width, height, destination, hasAlpha = rows.hasAlpha,
        cancelCheck = checkActive) { y, row -> rows.read(y, row) }
}

internal fun RegularHdrLinearSource.toneMappedSdrProxy(
    maxEdge: Int, document: EditDocument, white: RegularHdrWhitePoint,
    scratchDirectory: File, checkActive: () -> Unit = {}
): PrecisionPng16.DisplayProxy {
    require(maxEdge in 1..PrecisionPng16.MAX_EDGE)
    return withToneMappedSdrRows(document, white, scratchDirectory, checkActive) { rows, width, height ->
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
            for (x in 0 until fittedWidth) {
                if (x % 64 == 0) checkActive()
                val offset = (2 * x + 1) * width / (2 * fittedWidth) * channels
                val alpha = if (rows.hasAlpha) (row[offset + 3] * 255).roundToInt() else 255
                pixels[y * fittedWidth + x] = (alpha shl 24) or (display(row[offset]) shl 16) or
                    (display(row[offset + 1]) shl 8) or display(row[offset + 2])
            }
        }
        checkActive()
        PrecisionPng16.DisplayProxy(fittedWidth, fittedHeight, pixels)
    }
}

private fun <T> RegularHdrLinearSource.withToneMappedSdrRows(
    document: EditDocument, white: RegularHdrWhitePoint, scratchDirectory: File,
    checkActive: () -> Unit,
    output: (RegularLinearRows, Int, Int) -> T
): T {
    val map = RegularHdrToneMap(white, document.grade.exposure)
    return withDevelopedRows(
        PrecisionTiff16.ColorSpace.SRGB, document, checkActive, scratchDirectory
    ) { source, width, height ->
        val toneMapped = RegularLinearRows(source.hasAlpha) { y, row ->
            source.read(y, row)
            map.mapRow(row, source.hasAlpha, checkActive)
        }
        output(toneMapped, width, height)
    }
}

private fun display(linear: Float): Int {
    val value = linear.toDouble()
    val encoded = if (value <= .0031308) 12.92 * value else 1.055 * value.pow(1.0 / 2.4) - .055
    return (255 * encoded).roundToInt()
}

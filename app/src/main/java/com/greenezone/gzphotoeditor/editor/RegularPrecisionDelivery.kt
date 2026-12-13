package com.greenezone.gzphotoeditor.editor

import android.graphics.Color
import android.graphics.RectF
import java.io.File
import java.io.OutputStream
import kotlin.math.floor
import kotlin.math.pow

internal const val HDR_SDR_JPEG_MAX_EDGE = 2_048
private const val HDR_SDR_JPEG_MAX_PIXELS = 2_000_000L
private const val HDR_SDR_JPEG_QUALITY = 95

internal fun hdrSdrJpegSettings(sourceWidth: Int, sourceHeight: Int): ExportSettings {
    val (width, height) = ImagePipeline.decodeSize(
        sourceWidth, sourceHeight, HDR_SDR_JPEG_MAX_EDGE, HDR_SDR_JPEG_MAX_PIXELS
    )
    val boundedHeight = minOf(height, (HDR_SDR_JPEG_MAX_PIXELS / width).toInt())
    return ExportSettings(
        format = ImageExportFormat.JPEG,
        preset = SocialPreset.ORIGINAL,
        placement = ExportPlacement.FIT,
        background = ExportBackground.WHITE,
        quality = HDR_SDR_JPEG_QUALITY,
        customSize = ExportPixelSize(width, boundedHeight)
    )
}

internal fun RegularLinearRows.hdrSdrJpegDeliveryRows(
    width: Int, height: Int, settings: ExportSettings, checkActive: () -> Unit
): RegularLinearRows {
    require(settings == hdrSdrJpegSettings(width, height)) { "The HDR JPEG output size or settings changed." }
    val output = requireNotNull(settings.customSize)
    val bounds = ExportSizing.destinationBounds(width, height, output.width, output.height, settings.placement)
    val rows = PrecisionDeliveryRows(this, width, height, output.width, bounds, PrecisionTiff16.ColorSpace.SRGB,
        settings.background, 1.0, checkActive)
    return RegularLinearRows(false, rows::read)
}

internal fun ExportSettings.nativeDeliverySize(): ProPixelSize? {
    val explicit = customSize
    if (explicit != null) {
        if (preset != SocialPreset.ORIGINAL ||
            !PrecisionPng16.supportsStandardDimensions(explicit.width, explicit.height)) return null
        return ProPixelSize(explicit.width, explicit.height)
    }
    return if (preset == SocialPreset.ORIGINAL) null else ProPixelSize(preset.width, preset.height)
}

/** Resizes a developed straight-alpha source in linear light before the 16-bit encoder. */
internal fun RegularDevelopSource.writeSizedNativeDelivery(
    destination: OutputStream,
    settings: ExportSettings,
    colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument,
    scratchDirectory: File,
    checkActive: () -> Unit
): ProPixelSize = writeSizedNativeDelivery(
    destination, settings, colorSpace, document, scratchDirectory, null, checkActive = checkActive
)

internal fun RegularDevelopSource.writeSizedNativeDelivery(
    destination: OutputStream,
    settings: ExportSettings,
    colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument,
    scratchDirectory: File,
    xmpPacket: ByteArray?,
    sharpenOutput: Boolean = false,
    checkActive: () -> Unit
): ProPixelSize {
    val exposure = document.grade.exposure
    require(exposure.isFinite() && exposure in -2f..2f)
    return withDevelopedRows(colorSpace, document, checkActive, scratchDirectory) { rows, width, height ->
        rows.writeSizedNativeDelivery(destination, settings, colorSpace, width, height, format,
            2.0.pow(exposure.toDouble()), xmpPacket, sharpenOutput, checkActive)
    }
}

internal fun RegularLinearRows.writeSizedNativeDelivery(
    destination: OutputStream,
    settings: ExportSettings,
    colorSpace: PrecisionTiff16.ColorSpace,
    sourceWidth: Int,
    sourceHeight: Int,
    sourceFormat: RegularPrecisionFormat,
    exposureGain: Double,
    xmpPacket: ByteArray?,
    sharpenOutput: Boolean = false,
    checkActive: () -> Unit
): ProPixelSize {
    require(settings.format == ImageExportFormat.PNG || settings.format == ImageExportFormat.TIFF)
    val output = requireNotNull(settings.nativeDeliverySize()) { "Choose a supported 16-bit output size." }
    val bounds = ExportSizing.destinationBounds(sourceWidth, sourceHeight, output.width, output.height, settings.placement)
    val rows = PrecisionDeliveryRows(this, sourceWidth, sourceHeight, output.width, bounds,
        colorSpace, settings.background, exposureGain, checkActive)
    val sharpened = if (sharpenOutput) {
        RegularDeliverySharpening(output.width, output.height, rows.hasAlpha, colorSpace, rows::read)
    } else null
    val read: (Int, FloatArray) -> Unit = if (sharpened == null) rows::read
        else { y, samples -> sharpened.writeRow(y, samples, checkActive) }
    if (settings.format == ImageExportFormat.TIFF) {
        PrecisionTiff16.writeLinearRgb(output.width, output.height, destination, colorSpace,
            PrecisionWorkingProfiles.bytes(colorSpace), rows.hasAlpha, 0f, checkActive, sourceFormat, xmpPacket, read)
    } else {
        PrecisionPng16.writeLinearRgb(output.width, output.height, destination, rows.hasAlpha,
            colorSpace, 0f, checkActive, sourceFormat, xmpPacket, read)
    }
    return output
}

/** Resamples scene-linear RGB and coverage before the existing Rec.2020 PQ conversion. */
internal fun RegularHdrLinearSource.writeSizedHdrPqPng(
    destination: OutputStream,
    settings: ExportSettings,
    document: EditDocument,
    scratchDirectory: File,
    xmpPacket: ByteArray?,
    checkActive: () -> Unit
): ProPixelSize {
    require(settings.format == ImageExportFormat.PNG)
    val output = requireNotNull(settings.nativeDeliverySize())
    require(PrecisionPng16.supportsStandardDimensions(output.width, output.height))
    val colorSpace = PrecisionTiff16.ColorSpace.SRGB
    val pq = RegularHdrPqOutput(document.grade.exposure)
    withDevelopedRows(colorSpace, document, checkActive, scratchDirectory) { source, width, height ->
        val bounds = ExportSizing.destinationBounds(width, height, output.width, output.height, settings.placement)
        val rows = PrecisionDeliveryRows(source, width, height, output.width, bounds,
            colorSpace, settings.background, 1.0, checkActive)
        val samples = FloatArray(output.width * (if (rows.hasAlpha) 4 else 3))
        PrecisionPng16.writeRec2020Pq(
            output.width, output.height, destination, rows.hasAlpha, checkActive, xmpPacket
        ) { y, encoded ->
            rows.read(y, samples)
            pq.encodeRow(samples, rows.hasAlpha, encoded, checkActive)
        }
    }
    return output
}

internal fun RegularDevelopSource.writeDevelopedNativeWithXmp(
    destination: OutputStream, outputFormat: ImageExportFormat, colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument, scratchDirectory: File, packet: ByteArray, checkActive: () -> Unit
): ProPixelSize {
    require(outputFormat == ImageExportFormat.PNG || outputFormat == ImageExportFormat.TIFF)
    val exposure = document.grade.exposure
    if (this is RegularPrecisionSource && outputFormat == ImageExportFormat.PNG &&
        colorSpace == PrecisionTiff16.ColorSpace.SRGB && document.hasExposureOnlyPrecisionDevelop()) {
        val info = frame.writePng(destination, exposure, packet, checkActive)
        return ProPixelSize(info.width, info.height)
    }
    return withDevelopedRows(colorSpace, document, checkActive, scratchDirectory) { rows, width, height ->
        if (outputFormat == ImageExportFormat.TIFF) {
            PrecisionTiff16.writeLinearRgb(width, height, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
                rows.hasAlpha, exposure, checkActive, format, packet, rows.read)
        } else {
            PrecisionPng16.writeLinearRgb(width, height, destination, rows.hasAlpha, colorSpace, exposure,
                checkActive, format, packet, rows.read)
        }
        ProPixelSize(width, height)
    }
}

private class PrecisionDeliveryRows(
    private val source: RegularLinearRows,
    private val sourceWidth: Int,
    private val sourceHeight: Int,
    private val outputWidth: Int,
    private val bounds: RectF,
    colorSpace: PrecisionTiff16.ColorSpace,
    background: ExportBackground,
    private val exposure: Double,
    private val checkActive: () -> Unit
) {
    val hasAlpha = background == ExportBackground.TRANSPARENT
    private val outputChannels = if (hasAlpha) 4 else 3
    private val sourceChannels = if (source.hasAlpha) 4 else 3
    private val matte = FloatArray(3).apply {
        if (!hasAlpha) {
            this[0] = linear(Color.red(background.color))
            this[1] = linear(Color.green(background.color))
            this[2] = linear(Color.blue(background.color))
            convertLinearWorkingRgbRow(this, 3, PrecisionTiff16.ColorSpace.SRGB, colorSpace, checkActive)
        }
    }
    private val rowCache = Array(2) { FloatArray(sourceWidth * sourceChannels) }
    private val cachedY = IntArray(2) { -1 }

    fun read(y: Int, output: FloatArray) {
        checkActive()
        val centerY = y + .5
        if (centerY < bounds.top || centerY >= bounds.bottom) {
            for (x in 0 until outputWidth) fillMatte(output, x * outputChannels)
            return
        }
        val sourceY = ((centerY - bounds.top) * sourceHeight / bounds.height() - .5)
            .coerceIn(0.0, sourceHeight - 1.0)
        val y0 = floor(sourceY).toInt()
        val y1 = minOf(y0 + 1, sourceHeight - 1)
        val firstSlot = cachedY.indexOf(y0).takeIf { it >= 0 }
            ?: if (cachedY[0] == y1 && y0 != y1) 1 else 0
        val upper = row(y0, firstSlot)
        val lower = if (y1 == y0) upper else row(y1, 1 - firstSlot)
        val wy = sourceY - y0

        for (x in 0 until outputWidth) {
            val centerX = x + .5
            val offset = x * outputChannels
            if (centerX < bounds.left || centerX >= bounds.right) {
                fillMatte(output, offset)
                continue
            }
            val sourceX = ((centerX - bounds.left) * sourceWidth / bounds.width() - .5)
                .coerceIn(0.0, sourceWidth - 1.0)
            val x0 = floor(sourceX).toInt()
            val x1 = minOf(x0 + 1, sourceWidth - 1)
            val left = x0 * sourceChannels
            val right = x1 * sourceChannels
            val wx = sourceX - x0
            val a00 = alpha(upper, left) * (1.0 - wx) * (1.0 - wy)
            val a10 = alpha(upper, right) * wx * (1.0 - wy)
            val a01 = alpha(lower, left) * (1.0 - wx) * wy
            val a11 = alpha(lower, right) * wx * wy
            val coverage = (a00 + a10 + a01 + a11).coerceIn(0.0, 1.0)
            for (channel in 0..2) {
                val premultiplied = (upper[left + channel] * a00 + upper[right + channel] * a10 +
                    lower[left + channel] * a01 + lower[right + channel] * a11) * exposure
                output[offset + channel] = when {
                    !hasAlpha -> (premultiplied + matte[channel] * (1.0 - coverage)).toFloat()
                    coverage > 0.0 -> (premultiplied / coverage).toFloat()
                    else -> 0f
                }
            }
            if (hasAlpha) output[offset + 3] = coverage.toFloat()
        }
    }

    private fun alpha(row: FloatArray, offset: Int): Double =
        if (source.hasAlpha) row[offset + 3].toDouble() else 1.0

    private fun row(y: Int, slot: Int): FloatArray {
        val samples = rowCache[slot]
        if (cachedY[slot] != y) {
            checkActive()
            samples.fill(Float.NaN)
            source.read(y, samples)
            require(samples.all { it.isFinite() }) { "Delivery sizing requires a complete finite source row." }
            if (source.hasAlpha) require((3 until samples.size step sourceChannels).all { samples[it] in 0f..1f })
            cachedY[slot] = y
        }
        return samples
    }

    private fun fillMatte(output: FloatArray, offset: Int) {
        for (channel in 0..2) output[offset + channel] = matte[channel]
        if (hasAlpha) output[offset + 3] = 0f
    }

    private fun linear(code: Int): Float {
        val value = code / 255.0
        return (if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)).toFloat()
    }
}

package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class RegularLinearRows(val hasAlpha: Boolean, val read: (Int, FloatArray) -> Unit)

internal fun RegularDevelopSource.writeDevelopedPng(
    destination: OutputStream, document: EditDocument, checkActive: () -> Unit
): PrecisionPng16.Info = writeDevelopedPng(destination, document, null, checkActive)

internal fun RegularDevelopSource.writeDevelopedPng(
    destination: OutputStream, document: EditDocument, scratchDirectory: File?, checkActive: () -> Unit
): PrecisionPng16.Info = writeDevelopedPng(destination, document, scratchDirectory, false, checkActive)

internal fun RegularDevelopSource.writeDevelopedPng(
    destination: OutputStream, document: EditDocument, scratchDirectory: File?,
    sharpenOutput: Boolean, checkActive: () -> Unit
): PrecisionPng16.Info {
    val exposure = document.grade.exposure
    if (!sharpenOutput && document.precisionLens.isNeutral && document.precisionDetail.isNeutral &&
        document.precisionProfile.isNeutral && document.precisionPerspective.isNeutral &&
        document.precisionWhiteBalance.isNeutral && document.precisionTone.isNeutral && document.precisionCurve.isNeutral &&
        document.precisionSaturation.isNeutral && document.precisionComponentCurves.isNeutral &&
        document.precisionColorMixer.isNeutral) {
        return writePng(destination, exposure, checkActive)
    }
    val colorSpace = PrecisionTiff16.ColorSpace.SRGB
    return withDevelopedRows(colorSpace, document, checkActive, scratchDirectory) { source, w, h ->
        val delivery = source.withDeliverySharpening(w, h, colorSpace, sharpenOutput, checkActive)
        PrecisionPng16.writeLinearSrgb(
            w, h, destination, hasAlpha = delivery.hasAlpha,
            exposureEv = exposure, cancelCheck = checkActive, sourceFormat = format, fillRow = delivery.read
        )
    }
}

internal fun RegularDevelopSource.writeDevelopedDisplayP3Png(
    destination: OutputStream, document: EditDocument, scratchDirectory: File?, checkActive: () -> Unit
): PrecisionPng16.Info {
    val colorSpace = PrecisionTiff16.ColorSpace.DISPLAY_P3
    return withDevelopedRows(colorSpace, document, checkActive, scratchDirectory) { rows, width, height ->
        PrecisionPng16.writeLinearRgb(
            width, height, destination, hasAlpha = rows.hasAlpha, colorSpace = colorSpace,
            exposureEv = document.grade.exposure, cancelCheck = checkActive, sourceFormat = format, fillRow = rows.read
        )
    }
}

internal fun RegularDevelopSource.writeDevelopedTiff(
    destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument, checkActive: () -> Unit
): PrecisionTiff16.Info = writeDevelopedTiff(destination, colorSpace, document, null, checkActive)

internal fun RegularDevelopSource.writeDevelopedTiff(
    destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument, scratchDirectory: File?, checkActive: () -> Unit
): PrecisionTiff16.Info = writeDevelopedTiff(destination, colorSpace, document, scratchDirectory, false, checkActive)

internal fun RegularDevelopSource.writeDevelopedTiff(
    destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument, scratchDirectory: File?, sharpenOutput: Boolean, checkActive: () -> Unit
): PrecisionTiff16.Info {
    val exposure = document.grade.exposure
    if (!sharpenOutput && document.precisionLens.isNeutral && document.precisionDetail.isNeutral &&
        document.precisionProfile.isNeutral && document.precisionPerspective.isNeutral &&
        document.precisionWhiteBalance.isNeutral && document.precisionTone.isNeutral && document.precisionCurve.isNeutral &&
        document.precisionSaturation.isNeutral && document.precisionComponentCurves.isNeutral &&
        document.precisionColorMixer.isNeutral) {
        return writeTiff(destination, colorSpace, exposure, checkActive)
    }
    return withDevelopedRows(colorSpace, document, checkActive, scratchDirectory) { source, w, h ->
        val delivery = source.withDeliverySharpening(w, h, colorSpace, sharpenOutput, checkActive)
        PrecisionTiff16.writeLinearRgb(
            w, h, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
            hasAlpha = delivery.hasAlpha, exposureEv = exposure, cancelCheck = checkActive,
            sourceFormat = format, fillRow = delivery.read
        )
    }
}

private fun RegularLinearRows.withDeliverySharpening(
    width: Int, height: Int, colorSpace: PrecisionTiff16.ColorSpace, enabled: Boolean, checkActive: () -> Unit
): RegularLinearRows {
    if (!enabled) return this
    val sharpening = RegularDeliverySharpening(width, height, hasAlpha, colorSpace, read)
    return copy(read = { y, row -> sharpening.writeRow(y, row, checkActive) })
}

internal fun RegularDevelopSource.developedProxy(
    maxEdge: Int, document: EditDocument, checkActive: () -> Unit, proof: RegularOutputProof? = null,
    scratchDirectory: File? = null
): PrecisionPng16.DisplayProxy {
    val exposure = document.grade.exposure
    if (proof == null && document.precisionLens.isNeutral && document.precisionDetail.isNeutral &&
        document.precisionProfile.isNeutral && document.precisionPerspective.isNeutral &&
        document.precisionWhiteBalance.isNeutral && document.precisionTone.isNeutral && document.precisionCurve.isNeutral &&
        document.precisionSaturation.isNeutral && document.precisionComponentCurves.isNeutral &&
        document.precisionColorMixer.isNeutral) {
        return displayProxy(maxEdge, exposure, checkActive)
    }
    require(maxEdge in 1..PrecisionPng16.MAX_EDGE)
    return withDevelopedRows(
        proof?.target ?: PrecisionTiff16.ColorSpace.SRGB, document, checkActive, scratchDirectory, maxEdge
    ) { source, sourceWidth, sourceHeight ->
        val longer = maxOf(sourceWidth, sourceHeight)
        val channels = if (source.hasAlpha) 4 else 3
        val width = precisionPreviewSide(sourceWidth, longer, maxEdge)
        val height = precisionPreviewSide(sourceHeight, longer, maxEdge)
        val pixels = IntArray(width * height)
        val row = FloatArray(sourceWidth * channels)
        val factor = 2.0.pow(exposure.toDouble())
        val proofRow = proof?.let { RegularProofRow(it, factor, sourceWidth, source.hasAlpha) }
        val displayGain = if (proofRow == null) factor else 1.0

        fun color(linear: Float): Int {
            val adjusted = (linear * displayGain).coerceIn(0.0, 1.0)
            val mapped = if (adjusted <= .0031308) 12.92 * adjusted
                else 1.055 * adjusted.pow(1.0 / 2.4) - .055
            return (255 * mapped).roundToInt()
        }

        for (y in 0 until height) {
            checkActive()
            source.read((2 * y + 1) * sourceHeight / (2 * height), row)
            proofRow?.prepare(row, checkActive)
            for (x in 0 until width) {
                if (x % 64 == 0) checkActive()
                val sourceX = (2 * x + 1) * sourceWidth / (2 * width)
                val offset = sourceX * channels
                val alpha = if (source.hasAlpha) (row[offset + 3] * 255).roundToInt() else 255
                val rgb = if (proofRow?.isMarked(sourceX) == true) RegularProofRow.WARNING_RGB
                    else (color(row[offset]) shl 16) or (color(row[offset + 1]) shl 8) or color(row[offset + 2])
                pixels[y * width + x] = (alpha shl 24) or rgb
            }
        }
        checkActive()
        PrecisionPng16.DisplayProxy(width, height, pixels)
    }
}

internal fun <T> RegularDevelopSource.withDevelopedRows(
    colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument,
    checkActive: () -> Unit,
    scratchDirectory: File?,
    previewEdge: Int? = null,
    output: (RegularLinearRows, Int, Int) -> T
): T {
    require(document.supportsPrecisionRecipe())
    document.precisionLens.calibrationProfile?.let {
        require(it.matchesSource(format, identity)) { "The lens calibration does not match this source." }
    }
    val profile = document.precisionProfile
    val working = if (profile.isNeutral) colorSpace else
        profile.working(requireNotNull(inputWorkingProfile()) { "This source cannot use a working-profile edit." }).space
    val unbalanced = if (profile.isNeutral) linearRows(colorSpace, checkActive) else profiledRows(profile, checkActive)
    val whiteBalance = document.precisionWhiteBalance
    val source = if (whiteBalance.isNeutral) unbalanced else {
        val rows = RegularPrecisionWhiteBalanceRows(identity.width, identity.height, whiteBalance, working, unbalanced)
        RegularLinearRows(unbalanced.hasAlpha) { y, row -> rows.writeRow(y, row, checkActive) }
    }
    val optical = if (document.precisionLens.isNeutral) source else {
        val lens = RegularOptics(identity.width, identity.height, source.hasAlpha,
            document.precisionLens.calibration(identity.width, identity.height), source.read)
        RegularLinearRows(source.hasAlpha) { y, row -> lens.writeRow(y, row, checkActive) }
    }
    val perspective = document.precisionPerspective
    fun finish(input: RegularLinearRows, width: Int, height: Int): T {
        val upright = if (perspective.vertical == 0f) input else {
            val vertical = RegularVerticalPerspective(width, height, input.hasAlpha, perspective, input.read)
            RegularLinearRows(hasAlpha = true) { y, row -> vertical.writeRow(y, row, checkActive) }
        }
        fun deliver(rows: RegularLinearRows): T {
            val developed = if (document.precisionDetail.isNeutral) rows else {
                val detail = RegularDetail(width, height, rows.hasAlpha,
                    document.precisionDetail, working, format, rows.read)
                RegularLinearRows(rows.hasAlpha) { y, row -> detail.writeRow(y, row, checkActive) }
            }
            val tone = document.precisionTone
            val adjusted = if (tone.isNeutral) developed else {
                val toning = RegularPrecisionToneRows(width, height, tone, working, developed)
                RegularLinearRows(developed.hasAlpha) { y, row -> toning.writeRow(y, row, checkActive) }
            }
            val curve = document.precisionCurve
            val curved = if (curve.isNeutral) adjusted else {
                val effect = RegularPrecisionCurveRows(width, height, curve, working, adjusted)
                RegularLinearRows(adjusted.hasAlpha) { y, row -> effect.writeRow(y, row, checkActive) }
            }
            val componentCurves = document.precisionComponentCurves
            val components = if (componentCurves.isNeutral) curved else {
                val effect = RegularPrecisionChannelCurveRows(width, height, componentCurves, curved)
                RegularLinearRows(curved.hasAlpha) { y, row -> effect.writeRow(y, row, checkActive) }
            }
            val saturation = document.precisionSaturation
            val saturated = if (saturation.isNeutral) components else {
                val effect = RegularPrecisionSaturationRows(width, height, saturation.amount, working, components)
                RegularLinearRows(components.hasAlpha) { y, row -> effect.writeRow(y, row, checkActive) }
            }
            val mixer = document.precisionColorMixer
            val mixed = if (mixer.isNeutral) saturated else {
                val effect = RegularPrecisionColorMixerRows(width, height, mixer, working, saturated)
                RegularLinearRows(saturated.hasAlpha) { y, row -> effect.writeRow(y, row, checkActive) }
            }
            return output(mixed.retarget(working, colorSpace, checkActive), width, height)
        }
        if (perspective.straighten == 0f) return deliver(upright)
        val directory = requireNotNull(scratchDirectory) { "Straighten needs private scratch storage." }
        return RegularHorizontalPerspective.openStraighten(directory, width, height, perspective.straighten,
            upright, checkActive).use { rotation ->
            val rows = RegularLinearRows(hasAlpha = true) { y, row -> rotation.writeRow(y, row, checkActive) }
            deliver(rows)
        }
    }

    val nativeWidth = identity.width
    val nativeHeight = identity.height
    if (perspective.horizontal == 0f && perspective.straighten == 0f) {
        return finish(optical, nativeWidth, nativeHeight)
    }
    val longer = maxOf(nativeWidth, nativeHeight)
    val limit = previewEdge ?: longer
    val width = precisionPreviewSide(nativeWidth, longer, limit)
    val height = precisionPreviewSide(nativeHeight, longer, limit)
    val spatialInput = if (width == nativeWidth && height == nativeHeight) optical else {
        val channels = if (optical.hasAlpha) 4 else 3
        val nativeRow = FloatArray(nativeWidth * channels)
        RegularLinearRows(optical.hasAlpha) { y, row ->
            optical.read((2 * y + 1) * nativeHeight / (2 * height), nativeRow)
            for (x in 0 until width) {
                if (x and 63 == 0) checkActive()
                val at = (2 * x + 1) * nativeWidth / (2 * width) * channels
                nativeRow.copyInto(row, x * channels, at, at + channels)
            }
        }
    }
    if (perspective.horizontal == 0f) return finish(spatialInput, width, height)
    val directory = requireNotNull(scratchDirectory) { "Horizontal perspective needs private scratch storage." }
    RegularHorizontalPerspective.open(directory, width, height, perspective.horizontal, spatialInput, checkActive)
        .use { horizontal ->
            val rows = RegularLinearRows(hasAlpha = true) { y, row -> horizontal.writeRow(y, row, checkActive) }
            return finish(rows, width, height)
        }
}

internal fun precisionPreviewSide(side: Int, longer: Int, limit: Int): Int = if (longer <= limit) side
    else ((side.toLong() * limit + longer / 2) / longer).toInt().coerceAtLeast(1)

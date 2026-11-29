package com.greenezone.gzphotoeditor.editor

import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class RegularLinearRows(val hasAlpha: Boolean, val read: (Int, FloatArray) -> Unit)

internal fun RegularDevelopSource.writeDevelopedPng(
    destination: OutputStream, document: EditDocument, checkActive: () -> Unit
): PrecisionPng16.Info {
    val exposure = document.grade.exposure
    if (document.precisionLens.isNeutral && document.precisionDetail.isNeutral &&
        document.precisionProfile.isNeutral && document.precisionPerspective.isNeutral) {
        return writePng(destination, exposure, checkActive)
    }
    val source = developedRows(PrecisionTiff16.ColorSpace.SRGB, document, checkActive)
    return PrecisionPng16.writeLinearSrgb(
        identity.width, identity.height, destination, hasAlpha = source.hasAlpha,
        exposureEv = exposure, cancelCheck = checkActive
    ) { y, row -> source.read(y, row) }
}

internal fun RegularDevelopSource.writeDevelopedTiff(
    destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument, checkActive: () -> Unit
): PrecisionTiff16.Info {
    val exposure = document.grade.exposure
    if (document.precisionLens.isNeutral && document.precisionDetail.isNeutral &&
        document.precisionProfile.isNeutral && document.precisionPerspective.isNeutral) {
        return writeTiff(destination, colorSpace, exposure, checkActive)
    }
    val source = developedRows(colorSpace, document, checkActive)
    return PrecisionTiff16.writeLinearRgb(
        identity.width, identity.height, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
        hasAlpha = source.hasAlpha, exposureEv = exposure, cancelCheck = checkActive
    ) { y, row -> source.read(y, row) }
}

internal fun RegularDevelopSource.developedProxy(
    maxEdge: Int, document: EditDocument, checkActive: () -> Unit, proof: RegularOutputProof? = null
): PrecisionPng16.DisplayProxy {
    val exposure = document.grade.exposure
    if (proof == null && document.precisionLens.isNeutral && document.precisionDetail.isNeutral &&
        document.precisionProfile.isNeutral && document.precisionPerspective.isNeutral) {
        return displayProxy(maxEdge, exposure, checkActive)
    }
    require(maxEdge in 1..PrecisionPng16.MAX_EDGE)
    val source = developedRows(proof?.target ?: PrecisionTiff16.ColorSpace.SRGB, document, checkActive)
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
    return PrecisionPng16.DisplayProxy(width, height, pixels)
}

private fun RegularDevelopSource.developedRows(
    colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument,
    checkActive: () -> Unit
): RegularLinearRows {
    require(document.supportsPrecisionRecipe())
    val profile = document.precisionProfile
    val working = if (profile.isNeutral) colorSpace else
        profile.working(requireNotNull(inputWorkingProfile()) { "This source cannot use a working-profile edit." }).space
    val source = if (profile.isNeutral) linearRows(colorSpace, checkActive) else profiledRows(profile, checkActive)
    val optical = if (document.precisionLens.isNeutral) source else {
        val lens = RegularOptics(identity.width, identity.height, source.hasAlpha,
            document.precisionLens.calibration(), source.read)
        RegularLinearRows(source.hasAlpha) { y, row -> lens.writeRow(y, row, checkActive) }
    }
    val upright = if (document.precisionPerspective.isNeutral) optical else {
        val perspective = RegularVerticalPerspective(identity.width, identity.height, optical.hasAlpha,
            document.precisionPerspective, optical.read)
        RegularLinearRows(hasAlpha = true) { y, row -> perspective.writeRow(y, row, checkActive) }
    }
    val developed = if (document.precisionDetail.isNeutral) upright else {
        val detail = RegularDetail(identity.width, identity.height, upright.hasAlpha,
            document.precisionDetail, working, upright.read)
        RegularLinearRows(upright.hasAlpha) { y, row -> detail.writeRow(y, row, checkActive) }
    }
    return developed.retarget(working, colorSpace, checkActive)
}

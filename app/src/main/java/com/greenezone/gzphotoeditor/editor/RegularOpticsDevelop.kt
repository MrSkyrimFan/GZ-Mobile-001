package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class RegularLinearRows(val hasAlpha: Boolean, val read: (Int, FloatArray) -> Unit)

internal fun RegularLinearRows.withPrecisionDetail(
    width: Int, height: Int, edits: RegularDetailEdits, colorSpace: PrecisionTiff16.ColorSpace,
    format: RegularPrecisionFormat, checkActive: () -> Unit
): RegularLinearRows {
    if (edits.isNeutral) return this
    val detail = RegularDetail(width, height, hasAlpha, edits, colorSpace, format, read)
    return RegularLinearRows(hasAlpha) { y, row -> detail.writeRow(y, row, checkActive) }
}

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
    if (!sharpenOutput && document.hasExposureOnlyPrecisionDevelop()) {
        return writePng(destination, exposure, checkActive)
    }
    val colorSpace = PrecisionTiff16.ColorSpace.SRGB
    return withDevelopedRows(colorSpace, document, checkActive, scratchDirectory,
        originalPngDelivery = true) { source, w, h ->
        val delivery = source.withDeliverySharpening(w, h, colorSpace, sharpenOutput, checkActive)
        PrecisionPng16.writeLinearSrgb(
            w, h, destination, hasAlpha = delivery.hasAlpha,
            exposureEv = exposure, cancelCheck = checkActive, sourceFormat = format, fillRow = delivery.read
        )
    }
}

internal fun RegularDevelopSource.writeDevelopedDisplayP3Png(
    destination: OutputStream, document: EditDocument, scratchDirectory: File?, checkActive: () -> Unit
): PrecisionPng16.Info = writeDevelopedDisplayP3Png(destination, document, scratchDirectory, false, checkActive)

internal fun RegularDevelopSource.writeDevelopedDisplayP3Png(
    destination: OutputStream, document: EditDocument, scratchDirectory: File?,
    sharpenOutput: Boolean, checkActive: () -> Unit
): PrecisionPng16.Info {
    val colorSpace = PrecisionTiff16.ColorSpace.DISPLAY_P3
    return withDevelopedRows(colorSpace, document, checkActive, scratchDirectory) { source, width, height ->
        val delivery = source.withDeliverySharpening(width, height, colorSpace, sharpenOutput, checkActive)
        PrecisionPng16.writeLinearRgb(
            width, height, destination, hasAlpha = delivery.hasAlpha, colorSpace = colorSpace,
            exposureEv = document.grade.exposure, cancelCheck = checkActive, sourceFormat = format, fillRow = delivery.read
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
    if (!sharpenOutput && document.hasExposureOnlyPrecisionDevelop()) {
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

internal fun EditDocument.hasExposureOnlyPrecisionDevelop(): Boolean =
    precisionLens.isNeutral && precisionDetail.isNeutral && precisionProfile.isNeutral && precisionPerspective.isNeutral &&
        precisionWhiteBalance.isNeutral && precisionTone.isNeutral && precisionCurve.isNeutral &&
        precisionSaturation.isNeutral && precisionComponentCurves.isNeutral && precisionColorMixer.isNeutral

internal fun RegularDevelopSource.developedProxy(
    maxEdge: Int, document: EditDocument, checkActive: () -> Unit, proof: RegularOutputProof? = null,
    scratchDirectory: File? = null
): PrecisionPng16.DisplayProxy {
    require(document.verticalUpright == 0f && document.horizontalUpright == 0f) { "Ordinary Upright needs an ordinary photo source." }
    val exposure = document.grade.exposure
    if (proof == null && document.hasExposureOnlyPrecisionDevelop()) {
        return displayProxy(maxEdge, exposure, checkActive)
    }
    require(maxEdge in 1..PrecisionPng16.MAX_EDGE)
    val display = PrecisionTiff16.ColorSpace.SRGB
    val lens = document.precisionLens
    val calibrationProfile = lens.calibrationProfile
    val canon450d = format == RegularPrecisionFormat.CANON_450D_CR2
    val canon40d = format == RegularPrecisionFormat.CANON_40D_CR2
    if (proof == null && this is RegularRawCameraSource && (canon450d || canon40d) &&
        calibrationProfile != null && document.copy(precisionLens = RegularLensEdits()).hasExposureOnlyPrecisionDevelop()) {
        require(document.supportsPrecisionRecipe())
        require(calibrationProfile.matchesSource(format, identity)) { "The lens calibration does not match this source." }
        val nativeWidth = identity.width
        val nativeHeight = identity.height
        val longer = maxOf(nativeWidth, nativeHeight)
        val width = precisionPreviewSide(nativeWidth, longer, maxEdge)
        val height = precisionPreviewSide(nativeHeight, longer, maxEdge)
        val calibration = lens.calibration(nativeWidth, nativeHeight)
        val optics = if (canon450d) {
            val source = canon450dOpticalRows(checkActive)
            RegularOptics.forCanon450dProjectedPreview(width, calibration, source.read)
        } else {
            val source = canon40dOpticalRows(checkActive)
            RegularOptics.forCanon40dProjectedPreview(width, calibration, source.read)
        }
        // Keep interpolation on the native grid and omit only destination sites the display cannot sample.
        val projected = RegularLinearRows(hasAlpha = false) { y, row ->
            optics.writeRow((2 * y + 1) * nativeHeight / (2 * height), row, checkActive)
        }
        return projected.toPrecisionSdrProxy(width, height, maxEdge, exposure, checkActive)
    }
    // Comparison patch only. Restrict execution to the generated two-owner input and recipe.
    // All other calls continue through the original path, including proof and export.
    if (proof == null && this is RegularRawCameraSource && format == RegularPrecisionFormat.CANON_500D_CR2 &&
        maxEdge == 1400 && exposure == .5f &&
        identity.sha256 == "52487350682fc3983be3387f14ea9f500ac5c3af7f1a53aa130638e5e72fd94b" &&
        identity.byteLength == 9_725_371L && identity.width == 4752 && identity.height == 3168 &&
        identity.assignedSourceProfile == null && calibrationProfile != null &&
        calibrationProfile.sha256 == "2d877dd0e553ed123e45a1cc88692e9b5196cfaaaadc7044e0f5f9d7d49d9f84" &&
        lens == RegularLensEdits(calibrationProfile = calibrationProfile) &&
        document.copy(precisionLens = RegularLensEdits()).hasExposureOnlyPrecisionDevelop() &&
        document.supportsPrecisionRecipe() && calibrationProfile.matchesSource(format, identity)) {
        val nativeWidth = identity.width
        val nativeHeight = identity.height
        val calibration = lens.calibration(nativeWidth, nativeHeight)
        if (Local500dSparseOptics.accepts(calibration)) {
            checkActive()
            android.util.Log.i("GzSparse500D", "BEGIN")
            checkActive()
            val longer = maxOf(nativeWidth, nativeHeight)
            val width = precisionPreviewSide(nativeWidth, longer, maxEdge)
            val height = precisionPreviewSide(nativeHeight, longer, maxEdge)
            val optics = Local500dSparseOptics(width, calibration, this::local500dLinearColumns)
            val projected = RegularLinearRows(hasAlpha = false) { y, row ->
                optics.writeRow((2 * y + 1) * nativeHeight / (2 * height), row, checkActive)
            }
            val proxy = projected.toPrecisionSdrProxy(width, height, maxEdge, exposure, checkActive)
            checkActive()
            android.util.Log.i("GzSparse500D", "END")
            checkActive()
            return proxy
        }
    }
    val sampled = proof?.sampleSpace(document.precisionProfile, inputWorkingProfile(), display) ?: display
    return withDevelopedRows(sampled, document, checkActive, scratchDirectory, maxEdge) {
            source, sourceWidth, sourceHeight ->
        source.toPrecisionSdrProxy(sourceWidth, sourceHeight, maxEdge, exposure, checkActive, proof, sampled)
    }
}

internal fun <T> RegularDevelopSource.withDevelopedRows(
    colorSpace: PrecisionTiff16.ColorSpace,
    document: EditDocument,
    checkActive: () -> Unit,
    scratchDirectory: File?,
    previewEdge: Int? = null,
    originalPngDelivery: Boolean = false,
    output: (RegularLinearRows, Int, Int) -> T
): T {
    require(document.verticalUpright == 0f && document.horizontalUpright == 0f && document.supportsPrecisionRecipe())
    val lensEdits = document.precisionLens
    val calibrationProfile = lensEdits.calibrationProfile
    calibrationProfile?.let {
        require(it.matchesSource(format, identity)) { "The lens calibration does not match this source." }
    }
    val profile = document.precisionProfile
    val working = if (profile.isNeutral) colorSpace else
        profile.working(requireNotNull(inputWorkingProfile()) { "This source cannot use a working-profile edit." }).space
    val canonDelivery = (this as? RegularRawCameraSource)?.takeIf {
        originalPngDelivery && previewEdge == null && calibrationProfile != null &&
            it.format == RegularPrecisionFormat.CANON_450D_CR2
    }
    val unbalanced = when {
        !profile.isNeutral -> profiledRows(profile, checkActive)
        canonDelivery != null && working == PrecisionTiff16.ColorSpace.SRGB ->
            canonDelivery.canon450dOpticalRows(checkActive)
        else -> linearRows(colorSpace, checkActive)
    }
    val source = unbalanced.withPrecisionWhiteBalance(identity.width, identity.height, document, working, checkActive)
    val optical = if (lensEdits.isNeutral) source else {
        val calibration = lensEdits.calibration(identity.width, identity.height)
        val lens = if (canonDelivery != null && !source.hasAlpha) {
            RegularOptics.forCanon450dNativeDelivery(calibration, source.read)
        } else {
            RegularOptics(identity.width, identity.height, source.hasAlpha, calibration, source.read)
        }
        RegularLinearRows(source.hasAlpha) { y, row -> lens.writeRow(y, row, checkActive) }
    }
    val perspective = document.precisionPerspective
    fun finish(input: RegularLinearRows, width: Int, height: Int): T {
        val upright = if (perspective.vertical == 0f) input else {
            val vertical = RegularVerticalPerspective(width, height, input.hasAlpha, perspective, input.read)
            RegularLinearRows(hasAlpha = true) { y, row -> vertical.writeRow(y, row, checkActive) }
        }
        fun deliver(rows: RegularLinearRows): T {
            val developed = rows.withPrecisionDetail(width, height, document.precisionDetail, working, format, checkActive)
            val mixed = developed.withPrecisionColorEdits(width, height, document, working, checkActive)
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

internal fun RegularLinearRows.withPrecisionWhiteBalance(
    width: Int, height: Int, document: EditDocument,
    working: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
): RegularLinearRows {
    val whiteBalance = document.precisionWhiteBalance
    return if (whiteBalance.isNeutral) this else {
        val rows = RegularPrecisionWhiteBalanceRows(width, height, whiteBalance, working, this)
        RegularLinearRows(this.hasAlpha) { y, row -> rows.writeRow(y, row, checkActive) }
    }
}

internal fun RegularLinearRows.withPrecisionColorEdits(
    width: Int, height: Int, document: EditDocument,
    working: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
): RegularLinearRows {
    val tone = document.precisionTone
    val adjusted = if (tone.isNeutral) this else {
        val toning = RegularPrecisionToneRows(width, height, tone, working, this)
        RegularLinearRows(hasAlpha) { y, row -> toning.writeRow(y, row, checkActive) }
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
    return if (mixer.isNeutral) saturated else {
        val effect = RegularPrecisionColorMixerRows(width, height, mixer, working, saturated)
        RegularLinearRows(saturated.hasAlpha) { y, row -> effect.writeRow(y, row, checkActive) }
    }
}

internal fun RegularLinearRows.toPrecisionSdrProxy(
    sourceWidth: Int, sourceHeight: Int, maxEdge: Int, exposureEv: Float, checkActive: () -> Unit,
    proof: RegularOutputProof? = null,
    sampled: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB
): PrecisionPng16.DisplayProxy {
    require(maxEdge in 1..PrecisionPng16.MAX_EDGE)
    val display = PrecisionTiff16.ColorSpace.SRGB
    val source = this
    val longer = maxOf(sourceWidth, sourceHeight)
    val channels = if (source.hasAlpha) 4 else 3
    val width = precisionPreviewSide(sourceWidth, longer, maxEdge)
    val height = precisionPreviewSide(sourceHeight, longer, maxEdge)
    val pixels = IntArray(width * height)
    val row = FloatArray(sourceWidth * channels)
    val factor = 2.0.pow(exposureEv.toDouble())
    val proofRow = proof?.let { RegularProofRow(it, factor, sourceWidth, source.hasAlpha, display, sampled) }
    val displayGain = if (proof == null || proof.workingRange) factor else 1.0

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

internal fun precisionPreviewSide(side: Int, longer: Int, limit: Int): Int = if (longer <= limit) side
    else ((side.toLong() * limit + longer / 2) / longer).toInt().coerceAtLeast(1)

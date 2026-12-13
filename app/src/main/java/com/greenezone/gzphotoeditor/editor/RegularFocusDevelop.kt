package com.greenezone.gzphotoeditor.editor

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** Tagged opaque RGB16 sources with a fixed reference exposure and bounded alignment. */
internal object RegularFocusDevelop {
    const val MAX_ROTATION_QUARTERS = 8

    data class Slice(
        val uri: String, val source: RegularDevelopSource, val exposure: VerifiedExposure? = null
    ) {
        val exposureQuarterStops: Int get() = exposure?.quarterStops ?: 0
    }

    data class VerifiedExposure(val expected: RegularPrecisionSource.Identity, val quarterStops: Int) {
        init {
            require(quarterStops in -MAX_FOCUS_EXPOSURE_QUARTERS..MAX_FOCUS_EXPOSURE_QUARTERS && quarterStops != 0)
        }
    }
    data class Prepared(val recipe: RegularFocusSource.Recipe, val plan: RegularFocusStack.Plan)

    data class ManualSelection(val sourceUri: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        init {
            require(left in 0..99 && top in 0..99 && right in (left + 1)..100 && bottom in (top + 1)..100) {
                "Use a focus region inside the image with nonzero width and height."
            }
        }

        internal fun pixels(crop: RegularHdrAlignment.Crop): RegularFocusStack.Region =
            RegularFocusStack.Region(left * crop.width / 100, top * crop.height / 100,
                (right * crop.width + 99) / 100, (bottom * crop.height + 99) / 100)
    }

    data class VerifiedManualSelection(val selection: ManualSelection, val expected: RegularPrecisionSource.Identity)

    data class ManualRotation(val sourceIndex: Int, val quarterDegrees: Int) {
        init {
            require(quarterDegrees in -MAX_ROTATION_QUARTERS..MAX_ROTATION_QUARTERS && quarterDegrees != 0) {
                "Use a focus rotation within two degrees of the reference."
            }
        }
    }

    private const val FORMAT_ERROR = "Use opaque 16-bit RGB PNG or TIFF focus photos with a verified sRGB or Display P3 profile."

    fun openSlice(source: InputStream, remainingBytes: Long, checkActive: () -> Unit = {}): RegularDevelopSource {
        require(remainingBytes in 24..RegularFocusSource.MAX_TOTAL_INPUT_BYTES) {
            "The focus stack exceeds the total source-byte budget."
        }
        val opened = openManagedMergePhoto(source, remainingBytes, "The focus photo", FORMAT_ERROR, checkActive,
            ::requireFocusDimensions)
        requireFocusDimensions(opened.identity.width, opened.identity.height)
        opened.opaqueFocusRows(checkActive)
        return opened
    }

    private fun requireFocusDimensions(width: Int, height: Int) {
        require(width in RegularHdrAlignment.MIN_EDGE..RegularFocusSource.MAX_EDGE &&
            height in RegularHdrAlignment.MIN_EDGE..RegularFocusSource.MAX_EDGE &&
            width.toLong() * height <= RegularFocusSource.MAX_PIXELS) {
            "These photos exceed the supported focus stack dimensions."
        }
    }

    private fun RegularDevelopSource.opaqueFocusRows(checkActive: () -> Unit): RegularLinearRows {
        require(focusSourceColorSpace() != null && identity.assignedSourceProfile == null) { FORMAT_ERROR }
        return linearRows(PrecisionTiff16.ColorSpace.SRGB, checkActive).also { require(!it.hasAlpha) { FORMAT_ERROR } }
    }

    fun prepare(slices: List<Slice>, referenceIndex: Int, checkActive: () -> Unit = {}): Prepared =
        prepare(slices, referenceIndex, manualSelection = null, checkActive = checkActive)

    fun prepare(
        slices: List<Slice>, referenceIndex: Int, manualSelection: VerifiedManualSelection?, checkActive: () -> Unit = {}
    ): Prepared = prepare(slices, referenceIndex, listOfNotNull(manualSelection), checkActive)

    fun prepare(
        slices: List<Slice>, referenceIndex: Int, manualSelections: List<VerifiedManualSelection>,
        checkActive: () -> Unit = {}
    ): Prepared = prepare(slices, referenceIndex, manualSelections, null, checkActive)

    fun prepare(
        slices: List<Slice>, referenceIndex: Int, manualSelections: List<VerifiedManualSelection>,
        manualOffsets: List<RegularHdrAlignment.Offset>?, checkActive: () -> Unit
    ): Prepared = prepare(slices, referenceIndex, manualSelections, manualOffsets, null, checkActive)

    fun prepare(
        slices: List<Slice>, referenceIndex: Int, manualSelections: List<VerifiedManualSelection>,
        manualOffsets: List<RegularHdrAlignment.Offset>?, manualRotation: ManualRotation?, checkActive: () -> Unit
    ): Prepared {
        require(slices.size in 2..RegularFocusSource.MAX_INPUTS && referenceIndex in slices.indices)
        val zeroOffset = RegularHdrAlignment.Offset(0, 0)
        require(manualOffsets == null ||
            (manualOffsets.size == slices.size && manualOffsets[referenceIndex] == zeroOffset)
        ) { "The focus reference must stay at zero offset." }
        require(manualRotation == null || (manualOffsets != null && manualRotation.sourceIndex in slices.indices &&
            manualRotation.sourceIndex != referenceIndex)
        ) { "Rotate only a non-reference focus photo in manual alignment." }
        require(manualSelections.size <= RegularFocusStack.MAX_MANUAL_REGIONS)
        require(slices[referenceIndex].exposure == null) { "The focus reference defines zero exposure correction." }
        for (slice in slices) {
            val verified = slice.exposure ?: continue
            require(verified.expected == slice.source.identity) {
                "A photo with exposure correction changed. Restore the original or set the correction again."
            }
        }
        val manualSlices = manualSelections.map { selected ->
            val found = slices.singleOrNull { it.uri == selected.selection.sourceUri }
                ?: throw IllegalArgumentException("The source selected for the focus region is unavailable.")
            require(found.source.identity == selected.expected) {
                "The focus region source changed. Restore the original or set the region again."
            }
            found
        }
        val reference = slices[referenceIndex].source
        val width = reference.identity.width
        val height = reference.identity.height
        requireFocusDimensions(width, height)
        require(slices.all {
            it.source.identity.width == width && it.source.identity.height == height
        }) { "Use focus photos with the same width and height." }
        require(slices.sumOf { it.source.identity.byteLength } <= RegularFocusSource.MAX_TOTAL_INPUT_BYTES) {
            "The focus stack exceeds the total source-byte budget."
        }
        require(slices.map { it.source.identity.sha256 }.distinct().size == slices.size) {
            "Select distinct focus photos."
        }
        val offsets = manualOffsets ?: run {
            val referencePlane = alignPlane(reference, exposure = 1f, checkActive = checkActive)
            slices.mapIndexed { index, slice ->
                checkActive()
                if (index == referenceIndex) zeroOffset
                else {
                    val plane = alignPlane(slice.source, focusExposureGain(slice.exposureQuarterStops), checkActive)
                    RegularHdrAlignment.align(referencePlane, plane, checkActive)
                }
            }
        }
        val offsetCrop = RegularHdrAlignment.commonCrop(width, height, offsets)
        val inputs = slices.zip(offsets).mapIndexed { index, (slice, offset) ->
            val angle = manualRotation?.takeIf { it.sourceIndex == index }?.quarterDegrees ?: 0
            RegularFocusSource.Input(slice.uri, slice.source.identity, offset, slice.exposureQuarterStops,
                slice.source.format, requireNotNull(slice.source.focusSourceColorSpace()), angle)
        }.sortedBy { it.identity.sha256 }
        val crop = if (manualRotation == null) offsetCrop else rotationCrop(offsetCrop, inputs)
        val regions = manualSelections.zip(manualSlices).mapIndexed { index, (selected, slice) ->
            RegularFocusStack.ManualRegion(slice.source.identity.sha256, selected.selection.pixels(crop), id = index + 1)
        }
        return plan(RegularFocusSource.Recipe(crop, reference.identity.sha256, inputs, regions), slices, checkActive)
    }

    fun canReviseRegion(recipe: RegularFocusSource.Recipe): Boolean =
        recipe.inputs.map { it.uri }.distinct().size == recipe.inputs.size &&
            recipe.manualRegions.all { manual ->
                manual.region.right <= recipe.crop.width && manual.region.bottom <= recipe.crop.height &&
                    recipe.inputs.any { it.identity.sha256 == manual.sourceSha256 }
            }

    fun reviseRegion(
        retained: RegularFocusSource.Recipe, slices: List<Slice>,
        replacement: List<RegularFocusStack.ManualRegion>, checkActive: () -> Unit
    ): Prepared {
        require(canReviseRegion(retained)) { "This focus stack's retained inputs cannot be revised." }
        require(replacement != retained.manualRegions) {
            "Change a region, choose another focus photo or use automatic selection."
        }
        return plan(RegularFocusSource.Recipe(retained.crop, retained.referenceSha256, retained.inputs, replacement),
            slices, checkActive)
    }

    fun reviseExposure(
        retained: RegularFocusSource.Recipe, slices: List<Slice>, sourceSha256: String, quarterStops: Int,
        checkActive: () -> Unit
    ): Prepared {
        val inputs = retained.inputs.map { input ->
            if (input.identity.sha256 == sourceSha256) input.copy(exposureQuarterStops = quarterStops) else input
        }
        val revised = RegularFocusSource.Recipe(retained.crop, retained.referenceSha256, inputs, retained.manualRegions)
        require(canAdoptRevision(retained, revised)) { "Choose a different exposure for a retained non-reference focus photo." }
        return plan(revised, slices, checkActive)
    }

    fun canReviseAlignment(
        retained: RegularFocusSource.Recipe, offsets: Map<String, RegularHdrAlignment.Offset>
    ): Boolean = alignmentRevision(retained, offsets) != null

    fun reviseAlignment(
        retained: RegularFocusSource.Recipe, slices: List<Slice>,
        offsets: Map<String, RegularHdrAlignment.Offset>, checkActive: () -> Unit
    ): Prepared {
        val revised = requireNotNull(alignmentRevision(retained, offsets)) {
            "Move retained non-reference focus photos within the saved crop."
        }
        return plan(revised, slices, checkActive)
    }

    private fun alignmentRevision(
        retained: RegularFocusSource.Recipe, offsets: Map<String, RegularHdrAlignment.Offset>
    ): RegularFocusSource.Recipe? {
        val donorHashes = retained.inputs.map { it.identity.sha256 } - retained.referenceSha256
        if (!donorHashes.containsAll(offsets.keys)) return null
        val inputs = retained.inputs.map { input ->
            offsets[input.identity.sha256]?.let { input.copy(offset = it) } ?: input
        }
        val revised = RegularFocusSource.Recipe(retained.crop, retained.referenceSha256, inputs, retained.manualRegions)
        return revised.takeIf { canAdoptRevision(retained, it) }
    }

    fun canReviseRotation(retained: RegularFocusSource.Recipe, sourceSha256: String, quarterDegrees: Int): Boolean =
        rotationRevision(retained, sourceSha256, quarterDegrees) != null

    fun reviseRotation(
        retained: RegularFocusSource.Recipe, slices: List<Slice>, sourceSha256: String, quarterDegrees: Int,
        checkActive: () -> Unit
    ): Prepared {
        val revised = requireNotNull(rotationRevision(retained, sourceSha256, quarterDegrees)) {
            "Rotate one retained non-reference focus photo within the saved crop."
        }
        return plan(revised, slices, checkActive)
    }

    private fun rotationRevision(
        retained: RegularFocusSource.Recipe, sourceSha256: String, quarterDegrees: Int
    ): RegularFocusSource.Recipe? {
        if (sourceSha256 == retained.referenceSha256 ||
            quarterDegrees !in -MAX_ROTATION_QUARTERS..MAX_ROTATION_QUARTERS) return null
        val inputs = retained.inputs.map { input ->
            if (input.identity.sha256 == sourceSha256) input.copy(angleQuarterDegrees = quarterDegrees) else input
        }
        val revised = RegularFocusSource.Recipe(retained.crop, retained.referenceSha256, inputs, retained.manualRegions)
        return revised.takeIf { canAdoptRevision(retained, it) }
    }

    fun excludingDonor(
        retained: RegularFocusSource.Recipe, sourceSha256: String, clearAssignedRegions: Boolean = false
    ): RegularFocusSource.Recipe? {
        if (!canReviseRegion(retained) || retained.inputs.size <= 2 || sourceSha256 == retained.referenceSha256) return null
        val remaining = retained.inputs.filterNot { it.identity.sha256 == sourceSha256 }
        if (remaining.size != retained.inputs.size - 1) return null
        val regions = retained.manualRegions.filterNot { it.sourceSha256 == sourceSha256 }
        if (!clearAssignedRegions && regions.size != retained.manualRegions.size) return null
        return RegularFocusSource.Recipe(retained.crop, retained.referenceSha256, remaining, regions)
    }

    fun reviseExclusion(
        retained: RegularFocusSource.Recipe, revised: RegularFocusSource.Recipe, slices: List<Slice>,
        checkActive: () -> Unit
    ): Prepared {
        require(revised.inputs.size == retained.inputs.size - 1 && canAdoptRevision(retained, revised)) {
            "Choose a retained non-reference focus photo to exclude."
        }
        return plan(revised, slices, checkActive)
    }

    fun canAdoptRevision(retained: RegularFocusSource.Recipe, revised: RegularFocusSource.Recipe): Boolean {
        if (!canReviseRegion(retained) || revised.crop != retained.crop ||
            revised.referenceSha256 != retained.referenceSha256) return false
        if (revised.inputs.size != retained.inputs.size) {
            val removed = retained.inputs.singleOrNull { it !in revised.inputs } ?: return false
            val expected = excludingDonor(retained, removed.identity.sha256, clearAssignedRegions = true) ?: return false
            return revised.inputs == expected.inputs && revised.manualRegions == expected.manualRegions
        }
        if (revised.manualRegions != retained.manualRegions) return revised.inputs == retained.inputs
        val changes = retained.inputs.zip(revised.inputs).filter { (before, after) -> before != after }
        if (changes.any { (before, _) -> before.identity.sha256 == retained.referenceSha256 }) return false
        if (changes.any { (before, after) -> before.angleQuarterDegrees != after.angleQuarterDegrees }) {
            val (before, after) = changes.singleOrNull() ?: return false
            return before.copy(angleQuarterDegrees = after.angleQuarterDegrees) == after &&
                coversSavedCrop(revised.crop, revised.inputs)
        }
        if (changes.any { (before, after) -> before.offset != after.offset }) {
            return changes.all { (before, after) -> before.copy(offset = after.offset) == after } &&
                coversSavedCrop(revised.crop, revised.inputs)
        }
        val (before, after) = changes.singleOrNull() ?: return false
        return after.exposureQuarterStops in -MAX_FOCUS_EXPOSURE_QUARTERS..MAX_FOCUS_EXPOSURE_QUARTERS &&
            before.copy(exposureQuarterStops = after.exposureQuarterStops) == after
    }

    private fun rotationCrop(
        offsetCrop: RegularHdrAlignment.Crop, inputs: List<RegularFocusSource.Input>
    ): RegularHdrAlignment.Crop {
        val maxInset = (minOf(offsetCrop.width, offsetCrop.height) - RegularHdrAlignment.MIN_EDGE / 2) / 2
        for (inset in 0..maxInset) {
            val candidate = RegularHdrAlignment.Crop(
                offsetCrop.left + inset, offsetCrop.top + inset,
                offsetCrop.width - 2 * inset, offsetCrop.height - 2 * inset
            )
            if (coversSavedCrop(candidate, inputs)) return candidate
        }
        throw IllegalArgumentException("The rotated focus photos have too little common coverage.")
    }

    internal fun coversSavedCrop(crop: RegularHdrAlignment.Crop, inputs: List<RegularFocusSource.Input>): Boolean {
        val first = inputs.first().identity
        val rotated = inputs.filter { it.angleQuarterDegrees != 0 }
        return rotated.size <= 1 && RegularHdrAlignment.coversCrop(first.width, first.height, crop,
            inputs.filter { it.angleQuarterDegrees == 0 }.map { it.offset }) &&
            rotated.all { SamplingGeometry(it, crop).covers(crop.width, crop.height) }
    }

    internal class SamplingGeometry(input: RegularFocusSource.Input, crop: RegularHdrAlignment.Crop) {
        private val width = input.identity.width
        private val height = input.identity.height
        private val xStart = crop.left + input.offset.dx
        private val yStart = crop.top + input.offset.dy
        private val centerX = (width - 1) * .5
        private val centerY = (height - 1) * .5
        private val radians = input.angleQuarterDegrees * (Math.PI / 720.0)
        private val cosine = cos(radians)
        private val sine = sin(radians)

        val sourceToGrid = if (input.angleQuarterDegrees == 0) {
            RegularFocusStack.Alignment(1.0, 0.0, (-xStart).toDouble(), 0.0, 1.0, (-yStart).toDouble())
        } else {
            RegularFocusStack.Alignment(
                cosine, -sine, centerX - xStart - cosine * centerX + sine * centerY,
                sine, cosine, centerY - yStart - sine * centerX - cosine * centerY
            )
        }

        fun sourceX(x: Int, y: Int) = centerX + cosine * (x + xStart - centerX) + sine * (y + yStart - centerY)

        fun sourceY(x: Int, y: Int) = centerY - sine * (x + xStart - centerX) + cosine * (y + yStart - centerY)

        fun covers(cropWidth: Int, cropHeight: Int): Boolean =
            listOf(0, cropWidth - 1).all { x ->
                listOf(0, cropHeight - 1).all { y ->
                    sourceX(x, y) in 0.0..(width - 1).toDouble() &&
                        sourceY(x, y) in 0.0..(height - 1).toDouble()
                }
            }

        fun rowBufferSize(cropWidth: Int): Int = ceil((cropWidth - 1) * abs(sine)).toInt() + 2
    }

    private fun rotatedRows(
        geometry: SamplingGeometry, cropWidth: Int, sourceWidth: Int,
        readRow: (Int, FloatArray, () -> Unit) -> Unit
    ): RegularFocusStack.Rows {
        val cache = Array(geometry.rowBufferSize(cropWidth)) { FloatArray(sourceWidth * 3) }
        val rowIndices = IntArray(cache.size) { -1 }
        fun row(y: Int, active: () -> Unit): FloatArray {
            val slot = y % cache.size
            if (rowIndices[slot] != y) {
                readRow(y, cache[slot], active)
                rowIndices[slot] = y
            }
            return cache[slot]
        }
        return RegularFocusStack.Rows { y, out, active ->
            for (x in 0 until cropWidth) {
                if (x % 256 == 0) active()
                // Coverage has been proved at the crop corners. Read only the taps with nonzero weights.
                val sx = geometry.sourceX(x, y)
                val sy = geometry.sourceY(x, y)
                val x0 = sx.toInt()
                val y0 = sy.toInt()
                val fx = sx - x0
                val fy = sy - y0
                val x1 = if (fx == 0.0) x0 else x0 + 1
                val low = row(y0, active)
                val high = if (fy == 0.0) low else row(y0 + 1, active)
                val to = x * 4
                for (channel in 0..2) {
                    val left = x0 * 3 + channel
                    val right = x1 * 3 + channel
                    val a = low[left] + (low[right].toDouble() - low[left]) * fx
                    val b = high[left] + (high[right].toDouble() - high[left]) * fx
                    out[to + channel] = (a + (b - a) * fy).toFloat()
                }
                out[to + 3] = 1f
            }
        }
    }

    private fun plan(
        recipe: RegularFocusSource.Recipe, slices: List<Slice>, checkActive: () -> Unit
    ): Prepared {
        val byHash = slices.associateBy { it.source.identity.sha256 }
        require(slices.size == recipe.inputs.size && byHash.size == slices.size)
        val crop = recipe.crop
        require(coversSavedCrop(crop, recipe.inputs)) { "The focus inputs do not cover the saved crop." }
        val grid = RegularFocusStack.Grid(crop.width, crop.height, RegularFocusStack.Space.LINEAR_SRGB)
        val images = recipe.inputs.map { input ->
            checkActive()
            val slice = byHash[input.identity.sha256]
            require(slice != null && slice.uri == input.uri && input.matches(slice.source)) {
                "A retained focus photo changed or is unavailable."
            }
            val xStart = crop.left + input.offset.dx
            val yStart = crop.top + input.offset.dy
            val geometry = SamplingGeometry(input, crop)
            val source = RegularFocusStack.Source(input.identity.focusIdentity(), geometry.sourceToGrid,
                input.exposureQuarterStops)
            val precision = slice.source
            precision.opaqueFocusRows(checkActive)
            val readRow: (Int, FloatArray, () -> Unit) -> Unit = when (precision) {
                is RegularPrecisionSource -> precision.frame::writeLinearSrgbRow
                is RegularTiffSource -> { y, row, active ->
                    precision.writeWorkingRow(y, row, PrecisionTiff16.ColorSpace.SRGB, active)
                }
                else -> throw IllegalArgumentException(FORMAT_ERROR)
            }
            if (input.angleQuarterDegrees != 0) {
                return@map RegularFocusStack.Image(source, grid, rotatedRows(geometry, crop.width, input.identity.width, readRow))
            }
            val row = FloatArray(input.identity.width * 3)
            RegularFocusStack.Image(source, grid) { y, out, active ->
                readRow(y + yStart, row, active)
                for (x in 0 until crop.width) {
                    if (x % 256 == 0) active()
                    val from = (xStart + x) * 3
                    val to = x * 4
                    row.copyInto(out, to, from, from + 3)
                    out[to + 3] = 1f
                }
            }
        }
        return Prepared(recipe, RegularFocusStack.plan(images, recipe.referenceSha256, recipe.manualRegions))
    }

    /**
     * Defocus changes local detail. Align on a small symmetric low-pass luma plane so the
     * final sharpness comparison alone gets the untouched linear samples. Rotation, scale,
     * focus breathing beyond the small integer-translation fit and moving scenes can fail.
     */
    private fun alignPlane(
        source: RegularDevelopSource, exposure: Float, checkActive: () -> Unit
    ): RegularHdrAlignment.Prepared {
        val width = source.identity.width
        val height = source.identity.height
        val luma = FloatArray(width * height)
        val rgb = FloatArray(width * 3)
        val weights = intArrayOf(1, 2, 3, 2, 1)
        val sourceRows = source.opaqueFocusRows(checkActive)
        fun signal(x: Int) = .2126f * rgb[x * 3] + .7152f * rgb[x * 3 + 1] + .0722f * rgb[x * 3 + 2]
        for (y in 0 until height) {
            checkActive()
            sourceRows.read(y, rgb)
            for (x in 0 until width) {
                var sum = 0f
                for (i in weights.indices) sum += weights[i] * signal((x + i - 2).coerceIn(0, width - 1))
                luma[y * width + x] = sum / 9f
            }
        }
        val blurred = FloatArray(luma.size)
        for (y in 0 until height) {
            checkActive()
            for (x in 0 until width) {
                var sum = 0f
                for (i in weights.indices) sum += weights[i] * luma[(y + i - 2).coerceIn(0, height - 1) * width + x]
                val signal = sum / 9f
                // An exposure correction cannot recover a source region captured below noise or clipped.
                blurred[y * width + x] = if (signal < .004f || signal > .975f) Float.NaN
                    else if (exposure == 1f) signal else signal * exposure
            }
        }
        return RegularHdrAlignment.Prepared(width, height, blurred)
    }
}

internal fun RegularDevelopSource.focusSourceColorSpace(): PrecisionTiff16.ColorSpace? = when (this) {
    is RegularPrecisionSource -> colorSpace
    is RegularTiffSource -> colorSpace
    else -> null
}

/** Decode the tagged source within the caller's byte and PNG allocation limits. */
internal fun openManagedMergePhoto(
    source: InputStream, remainingBytes: Long, label: String, invalidPhoto: String, checkActive: () -> Unit,
    requirePngDimensions: (Int, Int) -> Unit
): RegularDevelopSource {
    checkActive()
    val input = BufferedInputStream(source, Int.SIZE_BYTES)
    input.mark(Int.SIZE_BYTES)
    val signature = DataInputStream(input).readInt()
    input.reset()
    val bounded = RegularPanoramaSource.BoundedInput(input, remainingBytes, label)
    return when (signature) {
        0x89504e47.toInt() -> {
            val png = BufferedInputStream(bounded)
            val header = DataInputStream(png)
            png.mark(24)
            require(header.readLong() == 0x89504E470D0A1A0AuL.toLong() &&
                header.readInt() == 13 && header.readInt() == 0x49484452) { invalidPhoto }
            requirePngDimensions(header.readInt(), header.readInt())
            png.reset()
            RegularPrecisionSource.openManaged(png, expected = null, cancelCheck = checkActive)
        }
        0x49492a00, 0x4d4d002a -> RegularTiffSource.open(bounded, cancelCheck = checkActive)
        else -> throw IOException(invalidPhoto)
    }
}

internal fun RegularPrecisionSource.Identity.focusIdentity() =
    RegularFocusStack.SourceIdentity(sha256, byteLength, width, height)

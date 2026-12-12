package com.greenezone.gzphotoeditor.editor

import java.io.InputStream

/** Verified RGB16 bracket originals adapted into native scene-linear HDR rows. */
internal object RegularHdrDevelop {
    data class Bracket(val uri: String, val stops: Double, val source: RegularDevelopSource)

    data class Prepared(val recipe: RegularHdrSource.Recipe, val plan: RegularHdrMerge.Plan)

    fun openBracket(source: InputStream, remainingBytes: Long, checkActive: () -> Unit = {}): RegularDevelopSource {
        require(remainingBytes in 24..RegularHdrSource.MAX_TOTAL_INPUT_BYTES) {
            "The bracket exceeds the total source-byte budget."
        }
        val opened = openManagedMergePhoto(source, remainingBytes, "The HDR bracket", FORMAT_ERROR,
            checkActive, ::requireBracketDimensions)
        requireBracketDimensions(opened.identity.width, opened.identity.height)
        opened.captureRows(checkActive)
        return opened
    }

    private fun requireBracketDimensions(width: Int, height: Int) {
        require(width in RegularHdrAlignment.MIN_EDGE..RegularHdrSource.MAX_EDGE &&
            height in RegularHdrAlignment.MIN_EDGE..RegularHdrSource.MAX_EDGE &&
            width.toLong() * height <= RegularHdrSource.MAX_PIXELS) {
            "These photos exceed the supported HDR bracket dimensions."
        }
    }

    private fun RegularDevelopSource.captureRows(checkActive: () -> Unit): RegularLinearRows {
        val profile = requireNotNull(focusSourceColorSpace()) { FORMAT_ERROR }
        require(identity.assignedSourceProfile == null) { FORMAT_ERROR }
        return linearRows(profile, checkActive).also { require(!it.hasAlpha) { FORMAT_ERROR } }
    }

    fun prepare(brackets: List<Bracket>, reference: Int, checkActive: () -> Unit = {}): Prepared =
        prepare(brackets, reference, RegularHdrMerge.MotionProtection.BALANCED, checkActive)

    fun prepare(
        brackets: List<Bracket>, reference: Int, motionProtection: RegularHdrMerge.MotionProtection,
        checkActive: () -> Unit = {}
    ): Prepared = prepare(brackets, reference, motionProtection, null, checkActive)

    fun prepare(
        brackets: List<Bracket>, reference: Int, motionProtection: RegularHdrMerge.MotionProtection,
        manualOffsets: List<RegularHdrAlignment.Offset>?, checkActive: () -> Unit
    ): Prepared {
        require(brackets.size in 2..RegularHdrSource.MAX_INPUTS && reference in brackets.indices)
        val referenceOffset = RegularHdrAlignment.Offset(0, 0)
        require(manualOffsets == null ||
            (manualOffsets.size == brackets.size && manualOffsets[reference] == referenceOffset)
        ) { "The reference photo must stay at zero offset." }
        val first = brackets.first().source.identity
        requireBracketDimensions(first.width, first.height)
        require(brackets.all { it.source.identity.width == first.width && it.source.identity.height == first.height }) {
            "Use same-size RGB 16-bit bracket photos."
        }
        require(brackets.sumOf { it.source.identity.byteLength } <= RegularHdrSource.MAX_TOTAL_INPUT_BYTES) {
            "The bracket exceeds the total source-byte budget."
        }
        require(brackets.map { it.source.identity.sha256 }.distinct().size == brackets.size) {
            "Select distinct bracket images."
        }
        require(brackets.all { it.stops.isFinite() && it.stops in -12.0..12.0 }) { "Invalid bracket exposure." }
        require(hasExposureSpan(brackets.map { it.stops })) {
            "Enter a bracket with at least two exposures and a spread of at most 12 stops."
        }

        fun alignmentPlane(entry: Bracket): RegularHdrAlignment.Prepared {
            val rows = entry.source.captureRows(checkActive)
            return RegularHdrAlignment.prepare(first.width, first.height, entry.stops, checkActive,
                colorSpace = requireNotNull(entry.source.focusSourceColorSpace()), readRow = { y, row -> rows.read(y, row) })
        }
        val offsets = manualOffsets ?: run {
            val anchor = alignmentPlane(brackets[reference])
            brackets.mapIndexed { index, entry ->
                checkActive()
                if (index == reference) referenceOffset
                else RegularHdrAlignment.align(anchor, alignmentPlane(entry), checkActive)
            }
        }
        val crop = RegularHdrAlignment.commonCrop(first.width, first.height, offsets)
        val inputs = brackets.zip(offsets).map { (bracket, offset) ->
            RegularHdrSource.Input(bracket.uri, bracket.source.identity, bracket.stops, offset, bracket.source.format,
                requireNotNull(bracket.source.focusSourceColorSpace()))
        }.sortedWith(compareBy<RegularHdrSource.Input> { it.stops }.thenBy { it.identity.sha256 })
        val recipe = RegularHdrSource.Recipe(crop, brackets[reference].source.identity.sha256, inputs, motionProtection)
        val sources = brackets.associate { it.source.identity.sha256 to it.source }
        return render(recipe, inputs.map { sources.getValue(it.identity.sha256) }, checkActive)
    }

    fun hasExposureSpan(stops: List<Double>): Boolean =
        stops.size >= 2 && stops.max() - stops.min() in 0.000001..RegularHdrMerge.MAX_STOP_SPAN

    fun coversRetainedCrop(retained: RegularHdrSource.Recipe, offsets: List<RegularHdrAlignment.Offset>): Boolean {
        val grid = retained.inputs.firstOrNull()?.identity ?: return false
        return offsets.size == retained.inputs.size &&
            RegularHdrAlignment.coversCrop(grid.width, grid.height, retained.crop, offsets)
    }

    /** Render verified originals into the same saved crop with corrected bracket settings. */
    fun revise(
        retained: RegularHdrSource.Recipe, brackets: List<Bracket>,
        motionProtection: RegularHdrMerge.MotionProtection,
        offsets: List<RegularHdrAlignment.Offset> = retained.inputs.map { it.offset },
        motionRegion: RegularHdrMerge.MotionRegion? = retained.motionRegion,
        checkActive: () -> Unit = {}
    ): Prepared = revise(retained, brackets, motionProtection, offsets, motionRegion,
        retained.secondaryMotionRegion?.takeIf { motionRegion != null }, checkActive)

    fun revise(
        retained: RegularHdrSource.Recipe, brackets: List<Bracket>,
        motionProtection: RegularHdrMerge.MotionProtection, offsets: List<RegularHdrAlignment.Offset>,
        motionRegion: RegularHdrMerge.MotionRegion?, secondaryMotionRegion: RegularHdrMerge.MotionRegion?,
        checkActive: () -> Unit
    ): Prepared = revise(retained, brackets, motionProtection, offsets, motionRegion, secondaryMotionRegion,
        retained.motionReferenceSha256, checkActive)

    fun revise(
        retained: RegularHdrSource.Recipe, brackets: List<Bracket>,
        motionProtection: RegularHdrMerge.MotionProtection, offsets: List<RegularHdrAlignment.Offset>,
        motionRegion: RegularHdrMerge.MotionRegion?, secondaryMotionRegion: RegularHdrMerge.MotionRegion?,
        motionReferenceSha256: String, checkActive: () -> Unit
    ): Prepared {
        require(brackets.size == retained.inputs.size && brackets.zip(retained.inputs).all { (bracket, input) ->
            bracket.uri == input.uri && input.matches(bracket.source)
        }) { "A retained HDR bracket changed." }
        require(coversRetainedCrop(retained, offsets)) { "The HDR brackets do not cover the saved crop." }
        val inputs = retained.inputs.mapIndexed { index, input ->
            input.copy(stops = brackets[index].stops, offset = offsets[index])
        }.sortedWith(compareBy<RegularHdrSource.Input> { it.stops }.thenBy { it.identity.sha256 })
        val revised = RegularHdrSource.Recipe(retained.crop, retained.referenceSha256, inputs,
            motionProtection, motionRegion, secondaryMotionRegion, motionReferenceSha256)
        require(canAdoptRevision(retained, revised)) { "Choose a valid HDR bracket revision." }
        val sources = brackets.associate { it.source.identity.sha256 to it.source }
        return render(revised, inputs.map { sources.getValue(it.identity.sha256) }, checkActive)
    }

    fun canAdoptRevision(retained: RegularHdrSource.Recipe, revised: RegularHdrSource.Recipe): Boolean {
        if (revised.crop != retained.crop || revised.referenceSha256 != retained.referenceSha256 ||
            revised.inputs.size != retained.inputs.size ||
            !RegularHdrMerge.motionRegionsFit(revised.motionRegion, revised.secondaryMotionRegion,
                retained.crop.width, retained.crop.height) ||
            (revised.inputs == retained.inputs && revised.motionProtection == retained.motionProtection &&
                revised.motionRegion == retained.motionRegion &&
                revised.secondaryMotionRegion == retained.secondaryMotionRegion &&
                revised.motionReferenceSha256 == retained.motionReferenceSha256)) return false
        val stops = revised.inputs.map { it.stops }
        if (stops.any { !it.isFinite() || it !in -12.0..12.0 } || !hasExposureSpan(stops)) return false

        val originals = retained.inputs.associateBy { it.identity.sha256 }
        val replacements = revised.inputs.associateBy { it.identity.sha256 }
        if (originals.keys != replacements.keys || revised.motionReferenceSha256 !in originals ||
            !coversRetainedCrop(retained, revised.inputs.map { it.offset })) {
            return false
        }
        return replacements.all { (hash, updated) ->
            val original = originals.getValue(hash)
            updated.copy(stops = original.stops, offset = original.offset) == original &&
                (hash != retained.referenceSha256 || updated == original)
        }
    }

    private fun render(
        recipe: RegularHdrSource.Recipe, sources: List<RegularDevelopSource>, checkActive: () -> Unit
    ): Prepared {
        val crop = recipe.crop
        val grid = RegularHdrMerge.Grid(crop.width, crop.height, RegularHdrMerge.Space.LINEAR_SRGB)
        val planned = recipe.inputs.zip(sources).map { (input, source) ->
            checkActive()
            val xStart = crop.left + input.offset.dx
            val yStart = crop.top + input.offset.dy
            val transform = RegularHdrMerge.Alignment(1.0, 0.0, (-xStart).toDouble(), 0.0, 1.0, (-yStart).toDouble())
            val sourceRow = FloatArray(input.identity.width * 3)
            val rows = source.captureRows(checkActive)
            RegularHdrMerge.Bracket(RegularHdrMerge.Source(input.identity, input.stops, transform), grid) {
                    y, rgb, shadow, peak, active ->
                rows.read(y + yStart, sourceRow)
                for (x in 0 until crop.width) {
                    if (x % 256 == 0) active()
                    val from = (xStart + x) * 3
                    val r = sourceRow[from]
                    val g = sourceRow[from + 1]
                    val b = sourceRow[from + 2]
                    rgb[x * 3] = r
                    rgb[x * 3 + 1] = g
                    rgb[x * 3 + 2] = b
                    peak[x] = maxOf(r, g, b)
                    shadow[x] = minOf(peak[x], hdrCaptureLuminance(r, g, b, input.colorSpace))
                }
                // Exposure weights refer to the original profile's capture signal.
                // The merged scene color keeps signed working-space values.
                convertLinearWorkingRgbRow(rgb, 3, input.colorSpace, PrecisionTiff16.ColorSpace.SRGB, active)
            }
        }
        return Prepared(recipe, RegularHdrMerge.plan(planned, recipe.motionReferenceSha256, recipe.motionProtection,
            recipe.motionRegion, recipe.secondaryMotionRegion))
    }

    private const val FORMAT_ERROR = "Select opaque tagged RGB 16-bit PNG or TIFF bracket photos in sRGB or Display P3."
}

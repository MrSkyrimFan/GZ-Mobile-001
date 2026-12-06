package com.greenezone.gzphotoeditor.editor

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/** A protected bracket adapter from the existing exact PNG16 decoder into native HDR rows. */
internal object RegularHdrDevelop {
    data class Bracket(val uri: String, val stops: Double, val source: RegularPrecisionSource)

    data class Prepared(val recipe: RegularHdrSource.Recipe, val plan: RegularHdrMerge.Plan)

    /**
     * Inspect the same encoded stream before the general precision decoder allocates.
     * The full decoder still verifies PNG structure and hashes exact bytes through EOF.
     */
    fun openBracket(source: InputStream, remainingBytes: Long, checkActive: () -> Unit = {}): RegularPrecisionSource {
        require(remainingBytes in 24..RegularHdrSource.MAX_TOTAL_INPUT_BYTES)
        val bounded = object : FilterInputStream(source) {
            private var remaining = remainingBytes
            override fun read(): Int {
                val next = super.read()
                if (next != -1 && remaining-- <= 0) throw IOException("The bracket is too large.")
                return next
            }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (remaining == 0L) return read()
                val count = super.read(bytes, offset, minOf(length.toLong(), remaining).toInt())
                if (count > 0) remaining -= count
                return count
            }
        }
        val buffered = BufferedInputStream(bounded)
        val header = DataInputStream(buffered)
        buffered.mark(24)
        checkActive()
        require(header.readLong() == 0x89504E470D0A1A0AuL.toLong() &&
            header.readInt() == 13 && header.readInt() == 0x49484452) {
            "Select an opaque RGB 16-bit sRGB PNG bracket."
        }
        val width = header.readInt()
        val height = header.readInt()
        require(width in RegularHdrAlignment.MIN_EDGE..RegularHdrSource.MAX_EDGE &&
            height in RegularHdrAlignment.MIN_EDGE..RegularHdrSource.MAX_EDGE &&
            width.toLong() * height <= RegularHdrSource.MAX_PIXELS) {
            "These photos exceed the supported HDR bracket dimensions."
        }
        buffered.reset()
        val opened = RegularPrecisionSource.open(buffered, cancelCheck = checkActive)
        require(!opened.frame.info.hasAlpha) { "Select an opaque RGB bracket, without an alpha channel." }
        return opened
    }

    fun prepare(brackets: List<Bracket>, reference: Int, checkActive: () -> Unit = {}): Prepared =
        prepare(brackets, reference, RegularHdrMerge.MotionProtection.BALANCED, checkActive)

    fun prepare(
        brackets: List<Bracket>, reference: Int, motionProtection: RegularHdrMerge.MotionProtection,
        checkActive: () -> Unit = {}
    ): Prepared {
        require(brackets.size in 2..RegularHdrSource.MAX_INPUTS && reference in brackets.indices)
        val first = brackets.first().source.identity
        require(first.width in RegularHdrAlignment.MIN_EDGE..RegularHdrSource.MAX_EDGE &&
            first.height in RegularHdrAlignment.MIN_EDGE..RegularHdrSource.MAX_EDGE &&
            first.width.toLong() * first.height <= RegularHdrSource.MAX_PIXELS) {
            "These photos exceed the supported HDR bracket dimensions."
        }
        require(brackets.all {
            val source = it.source
            source.identity.width == first.width && source.identity.height == first.height && !source.frame.info.hasAlpha
        }) { "Use same-size, opaque RGB 16-bit sRGB PNG source photos." }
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

        fun alignmentPlane(entry: Bracket) = RegularHdrAlignment.prepare(first.width, first.height, entry.stops,
            checkActive) { y, row -> entry.source.frame.writeLinearSrgbRow(y, row, checkActive) }
        val anchor = alignmentPlane(brackets[reference])
        val offsets = brackets.mapIndexed { index, entry ->
            checkActive()
            if (index == reference) RegularHdrAlignment.Offset(0, 0)
            else RegularHdrAlignment.align(anchor, alignmentPlane(entry), checkActive)
        }
        val crop = RegularHdrAlignment.commonCrop(first.width, first.height, offsets)
        val inputs = brackets.zip(offsets).map { (bracket, offset) ->
            RegularHdrSource.Input(bracket.uri, bracket.source.identity, bracket.stops, offset)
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
    ): Prepared {
        require(brackets.size == retained.inputs.size && brackets.zip(retained.inputs).all { (bracket, input) ->
            bracket.uri == input.uri && bracket.source.identity == input.identity && !bracket.source.frame.info.hasAlpha
        }) { "A retained HDR bracket changed." }
        require(coversRetainedCrop(retained, offsets)) { "The HDR brackets do not cover the saved crop." }
        val inputs = retained.inputs.mapIndexed { index, input ->
            input.copy(stops = brackets[index].stops, offset = offsets[index])
        }.sortedWith(compareBy<RegularHdrSource.Input> { it.stops }.thenBy { it.identity.sha256 })
        val revised = RegularHdrSource.Recipe(retained.crop, retained.referenceSha256, inputs,
            motionProtection, motionRegion, secondaryMotionRegion)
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
                revised.secondaryMotionRegion == retained.secondaryMotionRegion)) return false
        val stops = revised.inputs.map { it.stops }
        if (stops.any { !it.isFinite() || it !in -12.0..12.0 } || !hasExposureSpan(stops)) return false

        val originals = retained.inputs.associateBy { it.identity.sha256 }
        val replacements = revised.inputs.associateBy { it.identity.sha256 }
        if (originals.keys != replacements.keys || !coversRetainedCrop(retained, revised.inputs.map { it.offset })) {
            return false
        }
        return replacements.all { (hash, updated) ->
            val original = originals.getValue(hash)
            updated.copy(stops = original.stops, offset = original.offset) == original &&
                (hash != retained.referenceSha256 || updated == original)
        }
    }

    private fun render(
        recipe: RegularHdrSource.Recipe, sources: List<RegularPrecisionSource>, checkActive: () -> Unit
    ): Prepared {
        val crop = recipe.crop
        val grid = RegularHdrMerge.Grid(crop.width, crop.height, RegularHdrMerge.Space.LINEAR_SRGB)
        val planned = recipe.inputs.zip(sources).map { (input, source) ->
            checkActive()
            val xStart = crop.left + input.offset.dx
            val yStart = crop.top + input.offset.dy
            val transform = RegularHdrMerge.Alignment(1.0, 0.0, (-xStart).toDouble(), 0.0, 1.0, (-yStart).toDouble())
            val sourceRow = FloatArray(input.identity.width * 3)
            RegularHdrMerge.Bracket(RegularHdrMerge.Source(input.identity, input.stops, transform), grid) {
                    y, rgb, shadow, peak, active ->
                source.frame.writeLinearSrgbRow(y + yStart, sourceRow, active)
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
                    shadow[x] = minOf(peak[x], .2126f * r + .7152f * g + .0722f * b)
                }
            }
        }
        return Prepared(recipe, RegularHdrMerge.plan(planned, recipe.referenceSha256, recipe.motionProtection,
            recipe.motionRegion, recipe.secondaryMotionRegion))
    }
}

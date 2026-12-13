package com.greenezone.gzphotoeditor.editor

import java.io.InputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/** Guided planar stitching of ordered, same-exposure opaque tagged RGB16 photos. */
internal object RegularPanoramaDevelop {
    data class Shot(val uri: String, val source: RegularDevelopSource)
    data class Prepared(val recipe: RegularPanoramaSource.Recipe, val plan: RegularPanoramaMerge.Plan)
    data class Placement(val shotIndex: Int, val position: RegularPanoramaSource.Position)
    fun retainedShotIndices(count: Int, excluded: Int?): List<Int> {
        require(excluded == null || count > 2) { "Keep at least two panorama shots." }
        require(excluded == null || excluded in 0 until count) { "Choose a shot from this panorama." }
        return (0 until count).filter { it != excluded }
    }

    /** Map original neighboring pairs to their new indices. A newly adjacent pair has no old seam. */
    fun retainedSeamPairs(shots: List<Int>): Map<Int, Int> =
        shots.zipWithNext().mapIndexedNotNull { pair, (left, right) ->
            (left to pair).takeIf { right == left + 1 }
        }.toMap()

    private data class Raster(val width: Int, val height: Int, val rgb: FloatArray, val luma: FloatArray)

    const val MIN_EDGE = 48
    const val MIN_OVERLAP = 20
    const val MAX_OVERLAP = 65
    const val DEFAULT_FEATHER_PIXELS = 16
    const val MAX_FEATHER_PIXELS = 48
    private const val CROSS_SEARCH = 10
    private const val SHOT_FORMAT_ERROR = "Use opaque 16-bit RGB PNG or TIFF shots with a verified sRGB or Display P3 profile."

    fun openShot(source: InputStream, remainingBytes: Long, checkActive: () -> Unit = {}): RegularDevelopSource {
        require(remainingBytes in 24..RegularPanoramaSource.MAX_INPUT_BYTES) {
            "These shots exceed the panorama source-byte budget."
        }
        val opened = openManagedMergePhoto(source, remainingBytes, "The panorama shot", SHOT_FORMAT_ERROR, checkActive,
            ::requireShotDimensions)
        opened.opaqueRows(checkActive)
        requireShotDimensions(opened.identity.width, opened.identity.height)
        return opened
    }

    private fun requireShotDimensions(width: Int, height: Int) {
        require(width in MIN_EDGE..RegularPanoramaSource.MAX_INPUT_EDGE &&
            height in MIN_EDGE..RegularPanoramaSource.MAX_INPUT_EDGE &&
            width.toLong() * height <= RegularPanoramaSource.MAX_INPUT_PIXELS) {
            "These sources exceed the panorama input dimensions."
        }
    }

    private fun RegularDevelopSource.opaqueRows(checkActive: () -> Unit): RegularLinearRows {
        require(inputWorkingProfile() != null && identity.assignedSourceProfile == null) { SHOT_FORMAT_ERROR }
        return linearRows(PrecisionTiff16.ColorSpace.SRGB, checkActive).also {
            require(!it.hasAlpha) { SHOT_FORMAT_ERROR }
        }
    }

    fun prepare(
        shots: List<Shot>, direction: RegularPanoramaSource.Direction, overlapPercent: Int,
        checkActive: () -> Unit = {}
    ): Prepared = prepare(shots, direction, overlapPercent, DEFAULT_FEATHER_PIXELS, checkActive)

    fun prepare(
        shots: List<Shot>, direction: RegularPanoramaSource.Direction, overlapPercent: Int,
        featherPixels: Int, checkActive: () -> Unit = {}
    ): Prepared = prepare(shots, direction, overlapPercent, featherPixels, emptyList(), checkActive)

    fun prepare(
        shots: List<Shot>, direction: RegularPanoramaSource.Direction, overlapPercent: Int,
        featherPixels: Int, manualPositions: List<RegularPanoramaSource.Position>, checkActive: () -> Unit = {}
    ): Prepared {
        require(featherPixels in 0..MAX_FEATHER_PIXELS) { "Use a seam feather of 0 to 48 pixels." }
        require(shots.size in 2..RegularPanoramaSource.MAX_INPUTS && overlapPercent in MIN_OVERLAP..MAX_OVERLAP)
        val first = shots.first().source.identity
        require(first.width in MIN_EDGE..RegularPanoramaSource.MAX_INPUT_EDGE &&
            first.height in MIN_EDGE..RegularPanoramaSource.MAX_INPUT_EDGE &&
            first.width.toLong() * first.height <= RegularPanoramaSource.MAX_INPUT_PIXELS &&
            first.width.toLong() * first.height * shots.size <= RegularPanoramaSource.MAX_TOTAL_INPUT_PIXELS) {
            "These sources exceed the panorama input dimensions."
        }
        require(shots.all {
            it.source.identity.width == first.width && it.source.identity.height == first.height
        }) { "Use panorama shots with the same width and height." }
        require(shots.map { it.source.identity.sha256 }.distinct().size == shots.size) {
            "Select distinct panorama photos."
        }
        require(shots.sumOf { it.source.identity.byteLength } <= RegularPanoramaSource.MAX_INPUT_BYTES) {
            "These shots exceed the panorama source-byte budget."
        }
        val origin = RegularPanoramaSource.Position(0, 0)
        val manuallyPlaced = manualPositions.isNotEmpty()
        if (manuallyPlaced) {
            require(manualPositions.size == shots.lastIndex) { "Set a position for every shot after the first." }
            val edge = RegularPanoramaSource.MAX_EDGE
            var previous = origin
            for ((index, position) in manualPositions.withIndex()) {
                require(position.x in -edge..edge && position.y in -edge..edge) {
                    "A shot position exceeds the panorama edge limit."
                }
                val shift = RegularPanoramaSource.Position(position.x - previous.x, position.y - previous.y)
                require(isGuidedStep(shift, first.width, first.height, direction, overlapPercent)) {
                    if (shots.size == 2) "Keep the second shot within the guided overlap and translation bounds."
                    else "Keep shot ${index + 2} within the guided overlap and translation bounds of the previous shot."
                }
                previous = position
            }
        }
        val rasters = shots.map { shot -> unpack(shot.source, checkActive, estimateAlignment = !manuallyPlaced) }
        val positions = if (manuallyPlaced) {
            listOf(origin) + manualPositions
        } else buildList(shots.size) {
            add(origin)
            for (index in 1 until rasters.size) {
                checkActive()
                val shift = align(rasters[index - 1], rasters[index], direction, overlapPercent, checkActive)
                val previous = last()
                add(RegularPanoramaSource.Position(previous.x + shift.x, previous.y + shift.y))
            }
        }
        val inputs = shots.zip(positions).map { (shot, position) ->
            RegularPanoramaSource.Input(shot.uri, shot.source.identity, position, shot.source.format,
                requireNotNull(shot.source.inputWorkingProfile()).space)
        }
        val bounds = RegularPanoramaSource.measure(inputs)
        val recipe = RegularPanoramaSource.Recipe(direction, overlapPercent, bounds, featherPixels, inputs)
        return render(recipe, rasters)
    }

    fun reblend(
        retained: RegularPanoramaSource, shots: List<Shot>, featherPixels: Int, checkActive: () -> Unit = {}
    ): Prepared = reblend(retained, shots, featherPixels, emptyList(), checkActive)

    /** Applies manual translations together against the same verified adopted inputs. */
    fun reblend(
        retained: RegularPanoramaSource, shots: List<Shot>, featherPixels: Int, placements: List<Placement>,
        checkActive: () -> Unit = {}
    ): Prepared = reblend(retained, shots, featherPixels, placements, retained.recipe.seamPositions(), checkActive)

    fun reblend(
        retained: RegularPanoramaSource, shots: List<Shot>, featherPixels: Int, placements: List<Placement>,
        seamPercent: Int?, checkActive: () -> Unit
    ): Prepared = reblend(retained, shots, featherPixels, placements, seamPercent,
        retained.recipe.seamPair?.takeIf { seamPercent != null }, checkActive)

    fun reblend(
        retained: RegularPanoramaSource, shots: List<Shot>, featherPixels: Int, placements: List<Placement>,
        seamPercent: Int?, seamPair: Int?, checkActive: () -> Unit
    ): Prepared {
        val recipe = revisedRecipe(retained.recipe, featherPixels, placements, seamPercent, seamPair)
        return renderRetained(retained, shots, recipe, checkActive)
    }

    fun reblend(
        retained: RegularPanoramaSource, shots: List<Shot>, featherPixels: Int, placements: List<Placement>,
        seamPositions: Map<Int, Int>, checkActive: () -> Unit
    ): Prepared = reblend(retained, shots, featherPixels, placements, seamPositions, null, checkActive)

    fun reblend(
        retained: RegularPanoramaSource, shots: List<Shot>, featherPixels: Int, placements: List<Placement>,
        seamPositions: Map<Int, Int>, excluded: Int?, checkActive: () -> Unit
    ): Prepared = reblend(retained, shots, featherPixels, placements, seamPositions, excluded, null, checkActive)

    fun reblend(
        retained: RegularPanoramaSource, shots: List<Shot>, featherPixels: Int, placements: List<Placement>,
        seamPositions: Map<Int, Int>, excluded: Int?, turnDegrees: Int?, checkActive: () -> Unit
    ): Prepared = renderRetained(retained, shots,
        revisedRecipe(retained.recipe, featherPixels, placements, seamPositions, excluded, turnDegrees), checkActive)

    private fun renderRetained(
        retained: RegularPanoramaSource, shots: List<Shot>, recipe: RegularPanoramaSource.Recipe, checkActive: () -> Unit
    ): Prepared {
        val previous = retained.recipe
        require(recipe.feather != previous.feather || recipe.inputs != previous.inputs ||
            recipe.seamPositions() != previous.seamPositions()) {
            "Change a shot position, turn or seam setting before previewing."
        }
        require(shots.size == recipe.inputs.size && shots.zip(recipe.inputs).all { (shot, recorded) ->
            shot.uri == recorded.uri && recorded.matches(shot.source)
        }) { "A retained panorama shot no longer matches its recorded source." }
        val rasters = shots.map { unpack(it.source, checkActive, estimateAlignment = false) }
        checkActive()
        return render(recipe, rasters)
    }

    fun revisedRecipe(
        previous: RegularPanoramaSource.Recipe, featherPixels: Int, placements: List<Placement>,
        seamPercent: Int?, seamPair: Int? = previous.seamPair?.takeIf { seamPercent != null }
    ): RegularPanoramaSource.Recipe {
        val selected = RegularPanoramaSource.Recipe(previous.direction, previous.overlapGuide, previous.bounds,
            featherPixels, previous.inputs, seamPercent, seamPair)
        return revisedRecipe(previous, featherPixels, placements, selected.seamPositions())
    }

    fun revisedRecipe(
        previous: RegularPanoramaSource.Recipe, featherPixels: Int, placements: List<Placement>,
        seamPositions: Map<Int, Int> = previous.seamPositions(), excluded: Int? = null, turnDegrees: Int? = null
    ): RegularPanoramaSource.Recipe {
        require(featherPixels in 0..MAX_FEATHER_PIXELS) { "Use a seam feather of 0 to 48 pixels." }
        if (turnDegrees != null) {
            require(previous.canTurnShot() && seamPositions.isEmpty() && placements.isEmpty() &&
                excluded == null && featherPixels == previous.feather) {
                "Turn shot is available for an automatic two-shot panorama with its recorded placement and feather."
            }
            require(turnDegrees in -RegularPanoramaSource.MAX_TURN_DEGREES..RegularPanoramaSource.MAX_TURN_DEGREES) {
                "Turn shot 2 by up to 5 degrees."
            }
            val inputs = listOf(previous.inputs.first(), previous.inputs[1].copy(turnDegrees = turnDegrees))
            return RegularPanoramaSource.Recipe(previous.direction, previous.overlapGuide,
                RegularPanoramaSource.measure(inputs), previous.feather, inputs)
        }
        val retained = retainedShotIndices(previous.inputs.size, excluded)
        if (placements.isEmpty() && excluded == null) return RegularPanoramaSource.Recipe(
            previous.direction, previous.overlapGuide, previous.bounds, featherPixels, previous.inputs, seamPositions
        ).also { it.seamPositions() }
        require(placements.size < previous.inputs.size && placements.map { it.shotIndex }.distinct().size == placements.size) {
            "Use one position per panorama shot."
        }
        val edge = RegularPanoramaSource.MAX_EDGE
        val positioned = previous.inputs.toMutableList()
        for (placement in placements) {
            require(placement.shotIndex in 1 until previous.inputs.size) { "The reference shot stays fixed." }
            require(placement.position.x in -edge..edge && placement.position.y in -edge..edge) {
                "That shot position exceeds the panorama edge limit."
            }
            positioned[placement.shotIndex] = positioned[placement.shotIndex].copy(position = placement.position)
        }
        val reference = positioned[retained.first()].position
        val inputs = positioned.slice(retained).map { shot ->
            shot.copy(position = RegularPanoramaSource.Position(
                shot.position.x - reference.x, shot.position.y - reference.y
            ))
        }
        require(seamPositions.keys.all { it in 0 until previous.inputs.lastIndex }) {
            "Set a seam between two neighboring panorama shots."
        }
        val retainedSeams = retainedSeamPairs(retained).mapNotNull { (original, current) ->
            seamPositions[original]?.let { current to it }
        }.toMap()
        val first = inputs.first().identity
        val steps = inputs.zipWithNext { a, b ->
            RegularPanoramaSource.Position(b.position.x - a.position.x, b.position.y - a.position.y)
        }
        fun fits(guide: Int): Boolean = steps.all {
            isGuidedStep(it, first.width, first.height, previous.direction, guide)
        }
        val removesInterior = excluded != null && excluded in 1 until previous.inputs.lastIndex
        val guide = previous.overlapGuide.takeIf(::fits) ?: if (removesInterior) {
            (MIN_OVERLAP..MAX_OVERLAP).filter(::fits).minByOrNull { abs(it - previous.overlapGuide) }
        } else null
        requireNotNull(guide) { "Keep enough overlap between neighboring panorama shots." }
        return RegularPanoramaSource.Recipe(
            previous.direction, guide, RegularPanoramaSource.measure(inputs), featherPixels, inputs,
            retainedSeams
        ).also { it.seamPositions() }
    }

    private fun render(recipe: RegularPanoramaSource.Recipe, rasters: List<Raster>): Prepared {
        val images = recipe.inputs.zip(rasters).map { (input, raster) ->
            RegularPanoramaMerge.Image(input.contribution(), RegularPanoramaMerge.Space.LINEAR_SRGB) { x, y, pixel, _ ->
                val index = (y * raster.width + x) * 3
                raster.rgb.copyInto(pixel, 0, index, index + 3)
                pixel[3] = 1f
            }
        }
        val feather = recipe.feather.toDouble()
        val plan = RegularPanoramaMerge.planWithSeams(images, feather, recipe.seams())
        return Prepared(recipe, plan)
    }

    private fun unpack(
        source: RegularDevelopSource, checkActive: () -> Unit, estimateAlignment: Boolean = true
    ): Raster {
        val rows = source.opaqueRows(checkActive)
        val width = source.identity.width
        val height = source.identity.height
        val rgb = FloatArray(width * height * 3)
        val luma = FloatArray(if (estimateAlignment) width * height else 0)
        val row = FloatArray(width * 3)
        for (y in 0 until height) {
            checkActive()
            rows.read(y, row)
            row.copyInto(rgb, y * row.size)
            if (estimateAlignment) {
                for (x in 0 until width) {
                    luma[y * width + x] = .2126f * row[x * 3] + .7152f * row[x * 3 + 1] + .0722f * row[x * 3 + 2]
                }
            }
        }
        return Raster(width, height, rgb, luma)
    }

    fun acceptedStepRange(major: Int, overlapPercent: Int): IntRange {
        val center = (major * (1.0 - overlapPercent / 100.0)).roundToInt()
        val search = (major / 12).coerceIn(6, 36)
        val first = maxOf((major * .25).roundToInt(), center - search)
        val last = minOf(major - maxOf(12, major / 7), center + search)
        require(first <= last) { "Increase the overlap guide for these small shots." }
        return first..last
    }

    fun isGuidedStep(
        shift: RegularPanoramaSource.Position, width: Int, height: Int,
        direction: RegularPanoramaSource.Direction, overlapPercent: Int
    ): Boolean {
        val horizontal = direction == RegularPanoramaSource.Direction.HORIZONTAL
        val major = if (horizontal) shift.x else shift.y
        val cross = if (horizontal) shift.y else shift.x
        return major in acceptedStepRange(if (horizontal) width else height, overlapPercent) &&
            cross in -CROSS_SEARCH..CROSS_SEARCH
    }

    /**
     * Score the same textured anchor coordinates for every candidate. The search tests a
     * bounded translation neighborhood of the ordered overlap guide, never an uncalibrated
     * rotation, cylindrical model, or camera focal length.
     */
    private fun align(
        previous: Raster, next: Raster, direction: RegularPanoramaSource.Direction,
        overlapPercent: Int, checkActive: () -> Unit
    ): RegularPanoramaSource.Position {
        val horizontal = direction == RegularPanoramaSource.Direction.HORIZONTAL
        val width = previous.width
        val height = previous.height
        val steps = acceptedStepRange(if (horizontal) width else height, overlapPercent)
        val startX = if (horizontal) steps.last + 1 else CROSS_SEARCH + 1
        val startY = if (horizontal) CROSS_SEARCH + 1 else steps.last + 1
        val endX = if (horizontal) width - 2 else width - CROSS_SEARCH - 2
        val endY = if (horizontal) height - CROSS_SEARCH - 2 else height - 2
        val strideX = maxOf(1, (endX - startX + 39) / 40)
        val strideY = maxOf(1, (endY - startY + 55) / 56)
        val anchors = ArrayList<Int>()
        for (y in startY..endY step strideY) {
            checkActive()
            for (x in startX..endX step strideX) {
                val index = y * width + x
                val luma = previous.luma
                val value = luma[index]
                val texture = abs(value - luma[index - 1]) + abs(value - luma[index + 1]) +
                    abs(value - luma[index - width]) + abs(value - luma[index + width])
                if (value in .008f..0.98f && texture > .045f + .06f * value) anchors += index
            }
        }
        require(anchors.size >= 40) { "The guided overlap has too little usable detail." }
        var best = Double.POSITIVE_INFINITY
        var runnerUp = Double.POSITIVE_INFINITY
        var placement: RegularPanoramaSource.Position? = null
        for (along in steps) {
            checkActive()
            for (cross in -CROSS_SEARCH..CROSS_SEARCH) {
                val dx = if (horizontal) along else cross
                val dy = if (horizontal) cross else along
                val offset = dy * width + dx
                var error = 0.0
                for (anchor in anchors) {
                    val a = previous.luma[anchor]
                    val b = next.luma[anchor - offset]
                    error += abs(a - b) / (.04 + maxOf(a, b))
                }
                val score = error / anchors.size
                if (score < best) {
                    runnerUp = best
                    best = score
                    placement = RegularPanoramaSource.Position(dx, dy)
                } else if (score < runnerUp) runnerUp = score
            }
        }
        checkActive()
        require(placement != null && best <= .08 && runnerUp - best >= .012) {
            "The overlap could not be aligned confidently. Check shot order and adjust the overlap guide."
        }
        return placement
    }
}

internal fun RegularPrecisionSource.Identity.panoramaIdentity() =
    RegularPanoramaMerge.SourceIdentity(sha256, byteLength, width, height)

package com.greenezone.gzphotoeditor.editor

import java.util.Arrays
import java.util.Collections
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

enum class ProSelectionCombine {
    REPLACE, ADD, SUBTRACT, INTERSECT, INVERT, INVERT_REFINED;

    internal val isInversion: Boolean get() = this == INVERT || this == INVERT_REFINED
    internal val isSavedCombination: Boolean get() = this == ADD || this == SUBTRACT || this == INTERSECT
}

/** A normalized position in the selection's reference artboard. */
data class ProSelectionPoint(val x: Double, val y: Double) {
    init {
        require(x in 0.0..1.0 && y in 0.0..1.0)
    }
}

sealed interface ProSelectionShape {
    data class Rectangle(val left: Double, val top: Double, val right: Double, val bottom: Double) : ProSelectionShape {
        init { requireSelectionBounds(left, top, right, bottom) }
    }

    data class Ellipse(val left: Double, val top: Double, val right: Double, val bottom: Double) : ProSelectionShape {
        init { requireSelectionBounds(left, top, right, bottom) }
    }

    /** An immutable saved geometric recipe, evaluated as one Boolean operand. */
    data class Group(val selection: ProCompoundSelection) : ProSelectionShape {
        init { require(selection.canBeSavedOperand) }
    }

    /** The last vertex closes to the first. Self-crossings use the nonzero winding rule. */
    class Lasso(points: List<ProSelectionPoint>) : ProSelectionShape {
        init { require(points.size in 3..ProCompoundSelection.MAX_LASSO_POINTS) }

        val points: List<ProSelectionPoint> = Collections.unmodifiableList(ArrayList(points))

        override fun equals(other: Any?): Boolean = other is Lasso && points == other.points
        override fun hashCode(): Int = points.hashCode()
    }
}

private fun requireSelectionBounds(left: Double, top: Double, right: Double, bottom: Double) {
    require(left in 0.0..1.0 && top in 0.0..1.0 && right in 0.0..1.0 && bottom in 0.0..1.0 &&
        left < right && top < bottom)
}

data class ProSelectionOperation(val mode: ProSelectionCombine, val shape: ProSelectionShape) {
    init {
        require(!mode.isInversion || shape == ARTBOARD)
        require(shape !is ProSelectionShape.Group || mode.isSavedCombination)
    }

    companion object {
        private val ARTBOARD = ProSelectionShape.Rectangle(0.0, 0.0, 1.0, 1.0)

        internal fun invertArtboard(afterRefinement: Boolean = false): ProSelectionOperation =
            ProSelectionOperation(
                if (afterRefinement) ProSelectionCombine.INVERT_REFINED else ProSelectionCombine.INVERT, ARTBOARD)
    }
}

/** An ordered combination of two sampled grayscale coverages. */
data class ProSelectionCoverageCombination(val mode: ProSelectionCombine, val operand: ProCompoundSelection) {
    init {
        require(mode.isSavedCombination && operand.operations.isNotEmpty() && !operand.hasCoverageCombinations)
    }
}

/** Immutable ordered authoring recipe. An empty recipe selects none of the artboard. */
class ProCompoundSelection(
    operations: List<ProSelectionOperation> = emptyList(),
    val refinement: ProAuthoredSelectionRefinement? = null,
    coverageCombinations: List<ProSelectionCoverageCombination> = emptyList()
) {
    init {
        require(operations.size <= MAX_OPERATIONS)
        require(refinement == null || operations.isNotEmpty())
        require(coverageCombinations.size <= MAX_COVERAGE_COMBINATIONS)
        if (coverageCombinations.isNotEmpty()) {
            require(operations.isNotEmpty() && (refinement != null || coverageCombinations.first().operand.refinement != null))
        }
    }

    val operations: List<ProSelectionOperation> = Collections.unmodifiableList(ArrayList(operations))
    val coverageCombinations: List<ProSelectionCoverageCombination> =
        Collections.unmodifiableList(ArrayList(coverageCombinations))
    internal val hasCoverageCombinations: Boolean get() = this.coverageCombinations.isNotEmpty()
    internal val participatingOperations: Int = this.operations.sumOf {
        1 + ((it.shape as? ProSelectionShape.Group)?.selection?.participatingOperations ?: 0)
    } + this.coverageCombinations.sumOf { 1 + it.operand.participatingOperations }
    internal val participatingLassoPoints: Int = this.operations.sumOf {
        when (val shape = it.shape) {
            is ProSelectionShape.Group -> shape.selection.participatingLassoPoints
            is ProSelectionShape.Lasso -> shape.points.size
            else -> 0
        }
    } + this.coverageCombinations.sumOf { it.operand.participatingLassoPoints }
    internal val hasGroups: Boolean = this.operations.any { it.shape is ProSelectionShape.Group }
    internal val canBeSavedOperand: Boolean
        get() = refinement == null && operations.isNotEmpty() && !hasGroups && !hasCoverageCombinations
    private val refinedInversionStart = this.operations.indexOfFirst { it.mode == ProSelectionCombine.INVERT_REFINED }
    internal val hasRefinedInversion: Boolean get() = refinedInversionStart >= 0
    internal val refinedInversionCount: Int
        get() = if (refinedInversionStart < 0) 0 else operations.size - refinedInversionStart
    internal val geometricOperations: List<ProSelectionOperation>
        get() = if (refinedInversionStart < 0) operations else operations.subList(0, refinedInversionStart)

    init {
        require(participatingOperations <= MAX_OPERATIONS && participatingLassoPoints <= MAX_TOTAL_LASSO_POINTS)
        require(refinedInversionStart < 0 || (refinement != null && refinedInversionStart > 0 &&
            this.operations.subList(refinedInversionStart, this.operations.size)
                .all { it.mode == ProSelectionCombine.INVERT_REFINED }))
    }

    internal val hasInversion: Boolean get() = operations.any { it.mode == ProSelectionCombine.INVERT }

    private fun usesCoverageWith(operand: ProCompoundSelection): Boolean =
        refinement != null || operand.refinement != null || hasCoverageCombinations

    internal fun acceptsSavedOperand(operand: ProCompoundSelection): Boolean =
        operations.isNotEmpty() && if (usesCoverageWith(operand)) {
            operand.operations.isNotEmpty() && !operand.hasCoverageCombinations
        } else operand.canBeSavedOperand

    internal fun combineSaved(operand: ProCompoundSelection, mode: ProSelectionCombine): ProCompoundSelection? {
        if (!mode.isSavedCombination || !acceptsSavedOperand(operand)) return null
        return try {
            if (usesCoverageWith(operand)) {
                ProCompoundSelection(operations, refinement,
                    coverageCombinations + ProSelectionCoverageCombination(mode, operand))
            } else {
                val step = operand.operations.singleOrNull()
                val shape = if (step != null &&
                    (step.mode == ProSelectionCombine.REPLACE || step.mode == ProSelectionCombine.ADD)) {
                    step.shape
                } else ProSelectionShape.Group(operand)
                ProCompoundSelection(operations + ProSelectionOperation(mode, shape))
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    internal fun undoStep(): ProCompoundSelection = when {
        hasCoverageCombinations -> ProCompoundSelection(operations, refinement, coverageCombinations.dropLast(1))
        hasRefinedInversion -> ProCompoundSelection(operations.dropLast(1), refinement)
        refinement != null -> ProCompoundSelection(operations)
        else -> ProCompoundSelection(operations.dropLast(1))
    }

    internal fun sampler(projection: ProSelectionProjection): ProCompoundSelectionSampler =
        ProCompoundSelectionSampler(this, projection)

    private fun baseCoverageSampler(projection: ProSelectionProjection): (ProSelectionTile, ByteArray, () -> Unit) -> Unit {
        val authored = refinement ?: return sampler(projection)::fill
        return ProProjectedSelectionRefinement(this, authored, projection)::fill
    }

    internal fun coverageSampler(projection: ProSelectionProjection): (ProSelectionTile, ByteArray, () -> Unit) -> Unit {
        val base = baseCoverageSampler(projection)
        if (!hasCoverageCombinations) return base
        val stages = coverageCombinations.map { it.mode to it.operand.baseCoverageSampler(projection) }
        var combined = ByteArray(0)
        var incoming = ByteArray(0)
        return { tile, output, checkActive ->
            require(output.size >= tile.size)
            checkActive()
            if (combined.size < tile.size) {
                combined = ByteArray(tile.size)
                incoming = ByteArray(tile.size)
            }
            base(tile, combined, checkActive)
            for ((mode, sample) in stages) {
                sample(tile, incoming, checkActive)
                for (index in 0 until tile.size) {
                    val left = combined[index].toInt() and 255
                    val right = incoming[index].toInt() and 255
                    // These operations combine grayscale coverage, after the operand's authored
                    // refinement and projection. Unrefined geometry still combines at subpixel resolution.
                    combined[index] = when (mode) {
                        ProSelectionCombine.ADD -> maxOf(left, right)
                        ProSelectionCombine.SUBTRACT -> (left - right).coerceAtLeast(0)
                        ProSelectionCombine.INTERSECT -> minOf(left, right)
                        else -> error("Invalid coverage combination")
                    }.toByte()
                }
            }
            checkActive()
            combined.copyInto(output, endIndex = tile.size)
        }
    }

    override fun equals(other: Any?): Boolean = other is ProCompoundSelection &&
        operations == other.operations && refinement == other.refinement && coverageCombinations == other.coverageCombinations

    override fun hashCode(): Int {
        val baseHash = 31 * operations.hashCode() + (refinement?.hashCode() ?: 0)
        return if (hasCoverageCombinations) 31 * baseHash + coverageCombinations.hashCode() else baseHash
    }

    companion object {
        const val MAX_OPERATIONS = 32
        const val MAX_COVERAGE_COMBINATIONS = 4
        const val MAX_LASSO_POINTS = 450
        const val MAX_TOTAL_LASSO_POINTS = 2_048
    }
}

/**
 * Forward affine map from normalized selection coordinates to global output pixel coordinates.
 * The origin locates normalized (0,0) at a pixel corner, and each axis is the displacement for
 * one normalized unit. Pass one shared projection for the entire output, including signed tiles.
 */
internal data class ProSelectionProjection(
    val originX: Double,
    val originY: Double,
    val xAxisX: Double,
    val xAxisY: Double,
    val yAxisX: Double,
    val yAxisY: Double
) {
    init {
        require(listOf(originX, originY, xAxisX, xAxisY, yAxisX, yAxisY).all { abs(it) <= MAX_AFFINE_MAGNITUDE })
        require(xAxisX * yAxisY - xAxisY * yAxisX != 0.0)
    }

    fun projectX(x: Double, y: Double): Double = originX + x * xAxisX + y * yAxisX
    fun projectY(x: Double, y: Double): Double = originY + x * xAxisY + y * yAxisY

    companion object {
        const val MAX_AFFINE_MAGNITUDE = 1_000_000_000.0

        fun canvas(width: Int, height: Int): ProSelectionProjection {
            require(width > 0 && height > 0)
            return ProSelectionProjection(0.0, 0.0, width.toDouble(), 0.0, 0.0, height.toDouble())
        }
    }
}

internal data class ProSelectionTile(
    val width: Int,
    val height: Int,
    val columnOffset: Int = 0,
    val rowOffset: Int = 0
) {
    init {
        require(width in 1..MAX_WIDTH && height in 1..MAX_HEIGHT && width * height <= MAX_PIXELS)
        require(columnOffset <= Int.MAX_VALUE - (width - 1) && rowOffset <= Int.MAX_VALUE - (height - 1))
    }

    val size: Int get() = width * height

    companion object {
        const val MAX_WIDTH = 4_096
        const val MAX_HEIGHT = 128
        const val MAX_PIXELS = 16_384
    }
}

/**
 * Evaluates the Boolean recipe before averaging 8 x 8 fixed subpixel centers per output pixel.
 * Its unsigned 0..255 result is a selection coverage, with 0 outside the transformed artboard.
 * Intervals are half-open at sample ties. A worker reuses at most 35,872 bytes of retained primitive
 * scratch, plus projected geometry. Grouped operands share one extra subpixel row. A call checks
 * at most 2,228,224 candidate contour edges
 * over 1,024 subrows, before sorting crossing positions, and never allocates a full output.
 */
internal class ProCompoundSelectionSampler internal constructor(
    recipe: ProCompoundSelection,
    projection: ProSelectionProjection
) {
    private sealed interface Operand {
        data class Shape(val value: ProjectedSelectionShape) : Operand
        data class Group(val steps: List<Step>) : Operand
    }

    private data class Step(val mode: ProSelectionCombine, val operand: Operand)

    private fun project(
        operations: List<ProSelectionOperation>, projection: ProSelectionProjection
    ): List<Step> {
        val replace = operations.indexOfLast { it.mode == ProSelectionCombine.REPLACE }
        val from = if (replace >= 0) replace else operations.indexOfFirst {
            it.mode == ProSelectionCombine.ADD || it.mode == ProSelectionCombine.INVERT
        }
        if (from < 0) return emptyList()
        return operations.drop(from).map {
            val operand = when (val shape = it.shape) {
                is ProSelectionShape.Group -> Operand.Group(project(shape.selection.geometricOperations, projection))
                else -> Operand.Shape(shape.project(projection))
            }
            Step(it.mode, operand)
        }
    }

    private val steps = project(recipe.geometricOperations, projection)
    private val hasGroups = steps.any { it.operand is Operand.Group }
    private val crossings = CrossingScratch()
    private var selectedSamples = LongArray(0)
    private var shapeSamples = LongArray(0)
    private var groupedShapeSamples = LongArray(0)
    private var coverage = ByteArray(0)

    /** Only the first tile.size bytes are published, once the entire tile completes. */
    fun fill(tile: ProSelectionTile, output: ByteArray, checkActive: () -> Unit = {}) {
        require(output.size >= tile.size)
        checkActive()
        if (steps.isEmpty()) {
            output.fill(0, toIndex = tile.size)
            return
        }
        val columns = tile.width * SAMPLES
        val words = (columns + 63) / 64
        if (selectedSamples.size < words) {
            selectedSamples = LongArray(words)
            shapeSamples = LongArray(words)
        }
        if (hasGroups && groupedShapeSamples.size < words) groupedShapeSamples = LongArray(words)
        if (coverage.size < tile.size) coverage = ByteArray(tile.size)
        else coverage.fill(0, toIndex = tile.size)
        val tileLeft = tile.columnOffset.toDouble()
        val tileRight = tileLeft + tile.width
        val firstSample = tileLeft * SAMPLES

        fun spanFor(samples: LongArray): (Double, Double) -> Unit = { left, right ->
            val first = (ceil(left * SAMPLES - .5) - firstSample).coerceIn(0.0, columns.toDouble()).toInt()
            val pastLast = (ceil(right * SAMPLES - .5) - firstSample).coerceIn(0.0, columns.toDouble()).toInt()
            markSamples(samples, first, pastLast)
        }

        val span = spanFor(shapeSamples)
        val groupSpan = groupedShapeSamples.takeIf { hasGroups }?.let(::spanFor)
        fun evaluate(
            program: List<Step>, y: Double, selected: LongArray, fresh: LongArray, emit: (Double, Double) -> Unit
        ) {
            selected.fill(0, toIndex = words)
            for ((mode, operand) in program) {
                when (operand) {
                    is Operand.Shape -> {
                        val shape = operand.value
                        if (shape.right <= tileLeft || shape.left >= tileRight || y < shape.top || y >= shape.bottom) {
                            if (mode == ProSelectionCombine.REPLACE || mode == ProSelectionCombine.INTERSECT ||
                                mode == ProSelectionCombine.INVERT) selected.fill(0, toIndex = words)
                            continue
                        }
                        fresh.fill(0, toIndex = words)
                        shape.spans(y, crossings, emit)
                    }
                    is Operand.Group ->
                        evaluate(operand.steps, y, fresh, groupedShapeSamples, requireNotNull(groupSpan))
                }
                for (word in 0 until words) {
                    val old = selected[word]
                    val added = fresh[word]
                    selected[word] = when (mode) {
                        ProSelectionCombine.REPLACE -> added
                        ProSelectionCombine.ADD -> old or added
                        ProSelectionCombine.SUBTRACT -> old and added.inv()
                        ProSelectionCombine.INTERSECT -> old and added
                        ProSelectionCombine.INVERT -> added and old.inv()
                        ProSelectionCombine.INVERT_REFINED -> error("Refined inversion must follow coverage refinement")
                    }
                }
            }
        }

        for (row in 0 until tile.height) {
            val offset = row * tile.width
            val globalRow = tile.rowOffset.toDouble() + row
            for (sampleRow in 0 until SAMPLES) {
                checkActive()
                val y = globalRow + (sampleRow + .5) / SAMPLES
                evaluate(steps, y, selectedSamples, shapeSamples, span)
                for (column in 0 until tile.width) {
                    val bits = selectedSamples[column / 8] ushr (column % 8 * SAMPLES)
                    val index = offset + column
                    coverage[index] = (coverage[index] + java.lang.Long.bitCount(bits and 0xffL)).toByte()
                }
            }
            for (index in offset until offset + tile.width)
                coverage[index] = ((coverage[index] * 255 + AREA_SAMPLES / 2) / AREA_SAMPLES).toByte()
        }

        checkActive()
        coverage.copyInto(output, endIndex = tile.size)
    }

    private companion object {
        const val SAMPLES = 8
        const val AREA_SAMPLES = SAMPLES * SAMPLES
    }
}

private fun markSamples(words: LongArray, first: Int, pastLast: Int) {
    if (first >= pastLast) return
    val last = pastLast - 1
    val firstWord = first / 64
    val lastWord = last / 64
    val leading = -1L shl (first % 64)
    val trailing = -1L ushr (63 - last % 64)
    if (firstWord == lastWord) {
        words[firstWord] = words[firstWord] or (leading and trailing)
    } else {
        words[firstWord] = words[firstWord] or leading
        words.fill(-1L, fromIndex = firstWord + 1, toIndex = lastWord)
        words[lastWord] = words[lastWord] or trailing
    }
}

private data class PixelPoint(val x: Double, val y: Double)

private interface ProjectedSelectionShape {
    val left: Double
    val top: Double
    val right: Double
    val bottom: Double

    fun spans(row: Double, scratch: CrossingScratch, emit: (Double, Double) -> Unit)
}

private class CrossingScratch {
    val positive = DoubleArray(ProCompoundSelection.MAX_LASSO_POINTS)
    val negative = DoubleArray(ProCompoundSelection.MAX_LASSO_POINTS)
}

private class ProjectedContour(points: List<PixelPoint>) : ProjectedSelectionShape {
    private data class Edge(val low: PixelPoint, val high: PixelPoint, val positive: Boolean)

    private val edges = run {
        val start = points.first()
        val other = points.firstOrNull { it.x != start.x || it.y != start.y }
        val hasArea = other != null && points.any {
            (other.x - start.x) * (it.y - start.y) != (other.y - start.y) * (it.x - start.x)
        }
        if (!hasArea) emptyList() else points.indices.mapNotNull { index ->
            val first = points[index]
            val second = points[(index + 1) % points.size]
            when {
                first.y < second.y -> Edge(first, second, true)
                first.y > second.y -> Edge(second, first, false)
                else -> null
            }
        }
    }

    override val left = points.minOf { it.x }
    override val top = points.minOf { it.y }
    override val right = points.maxOf { it.x }
    override val bottom = points.maxOf { it.y }

    override fun spans(row: Double, scratch: CrossingScratch, emit: (Double, Double) -> Unit) {
        val positive = scratch.positive
        val negative = scratch.negative
        var positives = 0
        var negatives = 0
        for (edge in edges) {
            if (row >= edge.low.y && row < edge.high.y) {
                val t = (row - edge.low.y) / (edge.high.y - edge.low.y)
                val x = edge.low.x + t * (edge.high.x - edge.low.x)
                if (edge.positive) positive[positives++] = x else negative[negatives++] = x
            }
        }
        Arrays.sort(positive, 0, positives)
        Arrays.sort(negative, 0, negatives)
        var positiveIndex = 0
        var negativeIndex = 0
        var winding = 0
        var previous = 0.0
        while (positiveIndex < positives || negativeIndex < negatives) {
            val nextPositive = if (positiveIndex < positives) positive[positiveIndex] else Double.POSITIVE_INFINITY
            val nextNegative = if (negativeIndex < negatives) negative[negativeIndex] else Double.POSITIVE_INFINITY
            val x = minOf(nextPositive, nextNegative)
            if (winding != 0 && previous < x) emit(previous, x)
            while (positiveIndex < positives && positive[positiveIndex] == x) {
                positiveIndex++
                winding++
            }
            while (negativeIndex < negatives && negative[negativeIndex] == x) {
                negativeIndex++
                winding--
            }
            previous = x
        }
    }
}

private class ProjectedEllipse(
    private val center: PixelPoint,
    xRadius: PixelPoint,
    yRadius: PixelPoint
) : ProjectedSelectionShape {
    private val horizontalRadius = hypot(xRadius.x, yRadius.x)
    private val verticalRadius = hypot(xRadius.y, yRadius.y)
    private val rowShift = if (verticalRadius == 0.0) 0.0
        else (xRadius.x * xRadius.y + yRadius.x * yRadius.y) / verticalRadius
    private val halfSpan = if (verticalRadius == 0.0) 0.0
        else abs(xRadius.x * yRadius.y - yRadius.x * xRadius.y) / verticalRadius

    override val left = center.x - horizontalRadius
    override val top = center.y - verticalRadius
    override val right = center.x + horizontalRadius
    override val bottom = center.y + verticalRadius

    override fun spans(row: Double, scratch: CrossingScratch, emit: (Double, Double) -> Unit) {
        if (verticalRadius == 0.0 || halfSpan == 0.0) return
        val t = (row - center.y) / verticalRadius
        if (t <= -1.0 || t >= 1.0) return
        val middle = center.x + rowShift * t
        val half = halfSpan * sqrt((1.0 - t) * (1.0 + t))
        emit(middle - half, middle + half)
    }
}

private fun ProSelectionShape.project(projection: ProSelectionProjection): ProjectedSelectionShape {
    fun point(x: Double, y: Double) = PixelPoint(projection.projectX(x, y), projection.projectY(x, y))

    return when (this) {
        is ProSelectionShape.Rectangle -> ProjectedContour(listOf(point(left, top), point(right, top),
            point(right, bottom), point(left, bottom)))
        is ProSelectionShape.Lasso -> ProjectedContour(points.map { point(it.x, it.y) })
        is ProSelectionShape.Group -> error("Groups are projected as a selection recipe")
        is ProSelectionShape.Ellipse -> {
            val rx = (right - left) / 2.0
            val ry = (bottom - top) / 2.0
            ProjectedEllipse(point(left + rx, top + ry),
                PixelPoint(projection.xAxisX * rx, projection.xAxisY * rx),
                PixelPoint(projection.yAxisX * ry, projection.yAxisY * ry))
        }
    }
}

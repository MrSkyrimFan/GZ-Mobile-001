package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A point in the original image after its decoder orientation, before recipe edits. */
data class ProMaskPoint(val x: Float, val y: Float) {
    init {
        require(x in 0f..1f && y in 0f..1f)
    }
}

/** Radius is a fraction of the source's shorter edge, including for nonsquare images. */
class ProMaskStroke(
    points: List<ProMaskPoint>,
    val radius: Float,
    val target: Int,
    val hardness: Float = 1f,
    val opacityPercent: Int = 100,
    pressureSamples: List<Int>? = null,
    val flowPercent: Int? = null
) {
    init {
        require(points.size in 1..ProMaskCoverage.MAX_POINTS_PER_STROKE)
        require(radius > 0f && radius <= 1f)
        require(target in 0..255 && hardness in 0f..1f && opacityPercent in 1..100)
        require(flowPercent == null || flowPercent in 1..100)
        require(pressureSamples == null || (pressureSamples.size == points.size &&
            pressureSamples.all { it in 0..255 } && pressureSamples.any { it != 255 } && pressureSamples.any { it != 0 }))
    }

    val points: List<ProMaskPoint> = Collections.unmodifiableList(ArrayList(points))
    val pressureSamples: List<Int>? = pressureSamples?.let { Collections.unmodifiableList(ArrayList(it)) }

    internal fun reservedDabs(source: ProPixelSize): Int =
        if (pressureSamples == null && flowPercent == null) 0 else ProMaskPressureReplay.reserve(points, radius, source)

    override fun equals(other: Any?): Boolean =
        other is ProMaskStroke && points == other.points && target == other.target &&
            radius.toBits() == other.radius.toBits() && hardness.toBits() == other.hardness.toBits() &&
            opacityPercent == other.opacityPercent && pressureSamples == other.pressureSamples &&
            flowPercent == other.flowPercent

    override fun hashCode(): Int {
        var result = points.hashCode()
        result = 31 * result + radius.hashCode()
        result = 31 * result + target
        result = 31 * result + hardness.hashCode()
        if (opacityPercent != 100) result = 31 * result + opacityPercent
        if (pressureSamples != null) result = 31 * result + pressureSamples.hashCode()
        return flowPercent?.let { 31 * result + it } ?: result
    }
}

/** A replay recipe. An empty recipe preserves neutral, fully revealing coverage. */
class ProMaskCoverage(strokes: List<ProMaskStroke> = emptyList()) {
    init {
        require(strokes.size <= MAX_STROKES && strokes.sumOf { it.points.size } <= MAX_POINTS)
    }

    val strokes: List<ProMaskStroke> = Collections.unmodifiableList(ArrayList(strokes))

    internal fun sampler(
        sourceWidth: Int,
        sourceHeight: Int,
        checkActive: () -> Unit = {}
    ): ProMaskCoverageSampler = ProMaskCoverageSampler(strokes, sourceWidth, sourceHeight, checkActive)

    override fun equals(other: Any?): Boolean = other is ProMaskCoverage && strokes == other.strokes
    override fun hashCode(): Int = strokes.hashCode()

    companion object {
        const val MAX_STROKES = 64
        const val MAX_POINTS_PER_STROKE = 512
        const val MAX_POINTS = 4096
    }
}

/**
 * A bounded block of output pixel centers mapped into normalized original source coordinates.
 * firstX and firstY locate canvas pixel (0, 0) when tiles share an origin. A standalone block
 * can use its own first center and omit the offsets.
 */
internal data class ProMaskRegion(
    val width: Int,
    val height: Int,
    val firstX: Double,
    val firstY: Double,
    val columnX: Double,
    val columnY: Double,
    val rowX: Double,
    val rowY: Double,
    val columnOffset: Int = 0,
    val rowOffset: Int = 0,
    val projective: ProProjectiveMap? = null
) {
    init {
        require(width > 0 && height > 0 && width.toLong() * height <= MAX_PIXELS)
        require(columnOffset <= Int.MAX_VALUE - (width - 1) &&
            rowOffset <= Int.MAX_VALUE - (height - 1))
        require(firstX.isFinite() && firstY.isFinite() && columnX.isFinite() &&
            columnY.isFinite() && rowX.isFinite() && rowY.isFinite())
        val determinant = columnX * rowY - columnY * rowX
        require(projective != null || determinant.isFinite() && determinant != 0.0)
    }

    val size: Int get() = width * height

    companion object {
        const val MAX_PIXELS = 16_384
    }
}

/** One sampler per source and render worker. Its bounded scratch is reused across regions. */
internal class ProMaskCoverageSampler(
    strokes: List<ProMaskStroke>,
    sourceWidth: Int,
    sourceHeight: Int,
    checkActive: () -> Unit
) {
    init {
        require(sourceWidth > 0 && sourceHeight > 0)
    }

    private val shortEdge = minOf(sourceWidth, sourceHeight).toDouble()
    private val scaleX = sourceWidth / shortEdge
    private val scaleY = sourceHeight / shortEdge
    private val strokes = strokes.map {
        checkActive()
        val replay = if (it.pressureSamples != null || it.flowPercent != null) {
            ProMaskPressureReplay.prepare(it, it.pressureSamples?.toIntArray(),
                ProPixelSize(sourceWidth, sourceHeight), checkActive)
        } else null
        PreparedStroke(it, scaleX, scaleY, replay)
    }
    private var nearest = DoubleArray(0)
    private var projectedX = DoubleArray(0)
    private var projectedY = DoubleArray(0)

    /** Writes straight grayscale coverage with a neutral 255 base. Extra buffer space is untouched. */
    fun write(region: ProMaskRegion, output: IntArray, checkActive: () -> Unit = {}) {
        require(output.size >= region.size)
        checkActive()
        output.fill(255, toIndex = region.size)
        rasterize(region, output, checkActive)
    }

    /** Blends onto a caller-supplied straight grayscale base, without changing the recipe. */
    fun apply(region: ProMaskRegion, output: IntArray, checkActive: () -> Unit = {}) {
        require(output.size >= region.size)
        checkActive()
        require((0 until region.size).all { output[it] in 0..255 })
        rasterize(region, output, checkActive)
    }

    private fun rasterize(region: ProMaskRegion, output: IntArray, checkActive: () -> Unit) {
        if (strokes.isEmpty()) return
        val projected = region.projective?.let {
            if (projectedX.size < region.size) {
                projectedX = DoubleArray(region.size)
                projectedY = DoubleArray(region.size)
            }
            ProjectedMaskRegion(region, it, scaleX, scaleY, projectedX, projectedY, checkActive)
        }
        val geometry = PhysicalRegion(region, scaleX, scaleY, projected)
        if (nearest.size < region.size) nearest = DoubleArray(region.size)
        for (stroke in strokes) {
            checkActive()
            val area = geometry.clip(stroke.bounds) ?: continue
            // Continuous strokes pick one influence per pixel. Build up adds overlapping dab deposits
            // before mixing the result into the existing mask once at the stroke's opacity.
            val pressure = stroke.pressureReplay
            nearest.fill(if (pressure == null) Double.POSITIVE_INFINITY else 0.0, toIndex = region.size)
            for (segment in stroke.segments) {
                checkActive()
                val support = geometry.clip(segment.bounds) ?: continue
                for (row in support.top..support.bottom) {
                    checkActive()
                    val rowStart = row * region.width
                    for (column in support.left..support.right) {
                        val index = rowStart + column
                        if (output[index] == stroke.target || nearest[index] <= stroke.innerSquared) continue
                        val distance = segment.distanceSquared(geometry.x(column, row), geometry.y(column, row))
                        if (distance <= stroke.radiusSquared && distance < nearest[index]) nearest[index] = distance
                    }
                }
            }
            if (pressure != null) {
                for (dab in pressure.dabs) {
                    checkActive()
                    val peak = pressure.influence(dab, 0.0)
                    if (peak == 0.0) continue
                    val saturation = if (stroke.accumulating) 1.0 else peak
                    val radius = pressure.radius
                    val support = geometry.clip(MaskBounds(dab.x - radius, dab.y - radius,
                        dab.x + radius, dab.y + radius)) ?: continue
                    for (row in support.top..support.bottom) {
                        checkActive()
                        val rowStart = row * region.width
                        for (column in support.left..support.right) {
                            val index = rowStart + column
                            if (output[index] == stroke.target || nearest[index] >= saturation) continue
                            val dx = geometry.x(column, row) - dab.x
                            val dy = geometry.y(column, row) - dab.y
                            val influence = pressure.influence(dab, dx * dx + dy * dy)
                            if (stroke.accumulating) nearest[index] += (1.0 - nearest[index]) * influence
                            else if (influence > nearest[index]) nearest[index] = influence
                        }
                    }
                }
            }
            for (row in area.top..area.bottom) {
                checkActive()
                val rowStart = row * region.width
                for (column in area.left..area.right) {
                    val index = rowStart + column
                    val influence = if (pressure == null) stroke.influence(nearest[index])
                        else nearest[index] * stroke.dabOpacity
                    if (influence > 0.0) {
                        val prior = output[index]
                        output[index] = (prior + (stroke.target - prior) * influence).roundToInt()
                    }
                }
            }
        }
    }
}

private data class MaskBounds(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    fun intersects(other: MaskBounds): Boolean =
        left <= other.right && right >= other.left && top <= other.bottom && bottom >= other.top
}

private data class RegionBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

private class PhysicalRegion(
    private val region: ProMaskRegion, scaleX: Double, scaleY: Double, private val projected: ProjectedMaskRegion?
) {
    private val originX = region.firstX * scaleX
    private val originY = region.firstY * scaleY
    private val columnX = region.columnX * scaleX
    private val columnY = region.columnY * scaleY
    private val rowX = region.rowX * scaleX
    private val rowY = region.rowY * scaleY
    private val determinant = columnX * rowY - columnY * rowX
    private val lastColumn = region.width - 1
    private val lastRow = region.height - 1

    // Use the same integer canvas coordinates and operation order for a pixel in every tile.
    fun x(column: Int, row: Int): Double = projected?.x(column, row)
        ?: originX + ((region.columnOffset + column) * columnX + (region.rowOffset + row) * rowX)

    fun y(column: Int, row: Int): Double = projected?.y(column, row)
        ?: originY + ((region.columnOffset + column) * columnY + (region.rowOffset + row) * rowY)

    private val bounds = if (projected != null) null else MaskBounds(
        minOf(x(0, 0), x(0, lastRow), x(lastColumn, 0), x(lastColumn, lastRow)),
        minOf(y(0, 0), y(0, lastRow), y(lastColumn, 0), y(lastColumn, lastRow)),
        maxOf(x(0, 0), x(0, lastRow), x(lastColumn, 0), x(lastColumn, lastRow)),
        maxOf(y(0, 0), y(0, lastRow), y(lastColumn, 0), y(lastColumn, lastRow))
    ).also {
        require(determinant.isFinite() && determinant != 0.0 && (1.0 / determinant).isFinite())
        require(it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite())
    }

    private fun column(x: Double, y: Double): Double =
        ((x - originX) * rowY - (y - originY) * rowX) / determinant - region.columnOffset

    private fun row(x: Double, y: Double): Double =
        (columnX * (y - originY) - columnY * (x - originX)) / determinant - region.rowOffset

    fun clip(support: MaskBounds): RegionBounds? {
        if (projected != null) return projected.clip(support)
        if (!support.intersects(checkNotNull(bounds))) return null
        // Conservatively round outward. The actual capsule test filters all
        // excess pixels, including those added by projecting a rotated extent.
        val left = floor(minOf(
            column(support.left, support.top), column(support.left, support.bottom),
            column(support.right, support.top), column(support.right, support.bottom)
        )).toInt().coerceIn(0, lastColumn)
        val right = ceil(maxOf(
            column(support.left, support.top), column(support.left, support.bottom),
            column(support.right, support.top), column(support.right, support.bottom)
        )).toInt().coerceIn(0, lastColumn)
        val top = floor(minOf(
            row(support.left, support.top), row(support.left, support.bottom),
            row(support.right, support.top), row(support.right, support.bottom)
        )).toInt().coerceIn(0, lastRow)
        val bottom = ceil(maxOf(
            row(support.left, support.top), row(support.left, support.bottom),
            row(support.right, support.top), row(support.right, support.bottom)
        )).toInt().coerceIn(0, lastRow)
        return RegionBounds(left, top, right, bottom)
    }
}

/** Inverse-sampled source coordinates and conservative support bounds for one output tile. */
private class ProjectedMaskRegion(
    private val region: ProMaskRegion, inverse: ProProjectiveMap, scaleX: Double, scaleY: Double,
    private val samplesX: DoubleArray, private val samplesY: DoubleArray, checkActive: () -> Unit
) {
    private val physicalToSource = checkNotNull(
        ProProjectiveMap.affine(1.0 / scaleX, 0.0, 0.0, 0.0, 1.0 / scaleY, 0.0)
    )
    private val forward = checkNotNull(checkNotNull(inverse.inverse()).after(physicalToSource))
    private val coefficients = forward.matrixValues()
    private val tile = RegionBounds(0, 0, region.width - 1, region.height - 1)
    private val sourceBounds: MaskBounds?

    init {
        var left = Double.POSITIVE_INFINITY
        var top = Double.POSITIVE_INFINITY
        var right = Double.NEGATIVE_INFINITY
        var bottom = Double.NEGATIVE_INFINITY
        for (row in 0 until region.height) {
            checkActive()
            for (column in 0 until region.width) {
                val index = row * region.width + column
                val source = inverse.map(ProGeometryPoint((region.columnOffset + column).toDouble(),
                    (region.rowOffset + row).toDouble()))
                if (source == null || source.x !in 0.0..1.0 || source.y !in 0.0..1.0) {
                    samplesX[index] = Double.NaN
                    samplesY[index] = Double.NaN
                    continue
                }
                val x = source.x * scaleX
                val y = source.y * scaleY
                samplesX[index] = x
                samplesY[index] = y
                left = minOf(left, x)
                top = minOf(top, y)
                right = maxOf(right, x)
                bottom = maxOf(bottom, y)
            }
        }
        sourceBounds = if (left.isFinite()) MaskBounds(left, top, right, bottom) else null
    }

    fun x(column: Int, row: Int): Double = samplesX[row * region.width + column]
    fun y(column: Int, row: Int): Double = samplesY[row * region.width + column]

    fun clip(support: MaskBounds): RegionBounds? {
        val sampled = sourceBounds ?: return null
        if (!support.intersects(sampled)) return null
        val l = maxOf(support.left, sampled.left)
        val t = maxOf(support.top, sampled.top)
        val r = minOf(support.right, sampled.right)
        val b = minOf(support.bottom, sampled.bottom)
        val corners = arrayOf(ProGeometryPoint(l, t), ProGeometryPoint(l, b),
            ProGeometryPoint(r, t), ProGeometryPoint(r, b))
        var positive: Boolean? = null
        var left = Double.POSITIVE_INFINITY
        var top = Double.POSITIVE_INFINITY
        var right = Double.NEGATIVE_INFINITY
        var bottom = Double.NEGATIVE_INFINITY
        for (corner in corners) {
            val w = coefficients[6] * corner.x + coefficients[7] * corner.y + coefficients[8]
            if (positive != null && positive != (w > 0.0)) return tile
            positive = w > 0.0
            val projected = forward.map(corner) ?: return tile
            left = minOf(left, projected.x)
            top = minOf(top, projected.y)
            right = maxOf(right, projected.x)
            bottom = maxOf(bottom, projected.y)
        }
        return RegionBounds(
            floor(left - region.columnOffset).toInt().coerceIn(0, tile.right),
            floor(top - region.rowOffset).toInt().coerceIn(0, tile.bottom),
            ceil(right - region.columnOffset).toInt().coerceIn(0, tile.right),
            ceil(bottom - region.rowOffset).toInt().coerceIn(0, tile.bottom)
        )
    }
}

private class PreparedStroke(
    stroke: ProMaskStroke, scaleX: Double, scaleY: Double, val pressureReplay: ProMaskPressureReplay?
) {
    private val radius = stroke.radius.toDouble()
    private val inner = radius * stroke.hardness
    val innerSquared = inner * inner
    val radiusSquared = radius * radius
    val target = stroke.target
    private val opacity = stroke.opacityPercent / 100.0
    val accumulating = stroke.flowPercent != null
    val dabOpacity = if (accumulating) opacity else 1.0

    val bounds = MaskBounds(
        stroke.points.minOf { it.x } * scaleX - radius,
        stroke.points.minOf { it.y } * scaleY - radius,
        stroke.points.maxOf { it.x } * scaleX + radius,
        stroke.points.maxOf { it.y } * scaleY + radius
    )

    val segments = if (pressureReplay != null) emptyList() else List(maxOf(1, stroke.points.lastIndex)) { index ->
        val start = stroke.points[index]
        val end = stroke.points[minOf(stroke.points.lastIndex, index + 1)]
        MaskSegment(start.x * scaleX, start.y * scaleY, end.x * scaleX, end.y * scaleY, radius)
    }

    fun influence(distanceSquared: Double): Double = when {
        distanceSquared <= innerSquared -> opacity
        distanceSquared >= radiusSquared -> 0.0
        else -> opacity * (radius - sqrt(distanceSquared)) / (radius - inner)
    }
}

private class MaskSegment(
    private val startX: Double,
    private val startY: Double,
    endX: Double,
    endY: Double,
    radius: Double
) {
    private val dx = endX - startX
    private val dy = endY - startY
    private val lengthSquared = dx * dx + dy * dy
    val bounds = MaskBounds(
        minOf(startX, endX) - radius, minOf(startY, endY) - radius,
        maxOf(startX, endX) + radius, maxOf(startY, endY) + radius
    )

    fun distanceSquared(x: Double, y: Double): Double {
        val relativeX = x - startX
        val relativeY = y - startY
        val along = if (lengthSquared == 0.0) 0.0
            else ((relativeX * dx + relativeY * dy) / lengthSquared).coerceIn(0.0, 1.0)
        val deltaX = relativeX - along * dx
        val deltaY = relativeY - along * dy
        return deltaX * deltaX + deltaY * deltaY
    }
}

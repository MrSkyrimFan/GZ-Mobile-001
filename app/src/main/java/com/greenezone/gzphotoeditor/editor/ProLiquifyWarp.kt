package com.greenezone.gzphotoeditor.editor

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * An inverse displacement mesh for the exact source proportions. Fixed physical spacing
 * schedules both deforming and protection stamps in the same source coordinate frame.
 */
internal class ProLiquifyWarp private constructor(
    private val columns: Int, private val rows: Int, private val xOffsets: FloatArray,
    private val yOffsets: FloatArray, private val frozen: FloatArray?
) {
    var lastStrokeChanged: Boolean = false
        private set

    fun frozenCoverage(x: Double, y: Double): Double {
        require(x in 0.0..1.0 && y in 0.0..1.0)
        return frozen?.let { offset(it, x, y) } ?: 0.0
    }

    fun frozenMesh(): ProLiquifyFrozenMesh? {
        val values = frozen?.takeIf { field -> field.any { it > 0f } } ?: return null
        return ProLiquifyFrozenMesh(columns, rows, ByteArray(values.size) { if (values[it] > 0f) -1 else 0 })
    }
    /** Writes source-normalized coordinates into the two-element scratch owned by the renderer. */
    fun map(x: Double, y: Double, output: DoubleArray) {
        require(x in 0.0..1.0 && y in 0.0..1.0 && output.size >= 2)
        output[0] = (x + offset(xOffsets, x, y)).coerceIn(0.0, 1.0)
        output[1] = (y + offset(yOffsets, x, y)).coerceIn(0.0, 1.0)
    }

    private fun offset(grid: FloatArray, x: Double, y: Double): Double {
        val gx = x * (columns - 1)
        val gy = y * (rows - 1)
        val left = gx.toInt().coerceAtMost(columns - 2)
        val top = gy.toInt().coerceAtMost(rows - 2)
        val dx = gx - left
        val dy = gy - top
        val start = top * columns + left
        val above = grid[start] * (1.0 - dx) + grid[start + 1] * dx
        val below = grid[start + columns] * (1.0 - dx) + grid[start + columns + 1] * dx
        return above * (1.0 - dy) + below * dy
    }

    private fun deform(
        size: ProPixelSize, centerX: Double, centerY: Double, deltaX: Double, deltaY: Double,
        radius: Double, radial: Double, region: ProLiquifyRegion?, scratchX: FloatArray, scratchY: FloatArray,
        checkActive: () -> Unit
    ): Boolean {
        val w = size.width.toDouble()
        val h = size.height.toDouble()
        val spacingX = w / (columns - 1)
        val spacingY = h / (rows - 1)
        val minX = floor((centerX - radius) / spacingX).toInt().coerceAtLeast(0)
        val minY = floor((centerY - radius) / spacingY).toInt().coerceAtLeast(0)
        val maxX = ceil((centerX + radius) / spacingX).toInt().coerceAtMost(columns - 1)
        val maxY = ceil((centerY + radius) / spacingY).toInt().coerceAtMost(rows - 1)
        val limitSquared = radius * radius
        var scratch = 0
        var changed = false
        for (row in minY..maxY) {
            checkActive()
            val py = row * spacingY
            for (column in minX..maxX) {
                val px = column * spacingX
                val dx = px - centerX
                val dy = py - centerY
                val squareDistance = dx * dx + dy * dy
                val original = row * columns + column
                val protected = frozen?.get(original) ?: 0f
                val localRegion = region?.meshWeight(px, py, spacingX, spacingY) ?: 1.0
                if (squareDistance >= limitSquared || protected >= 1f || localRegion == 0.0 ||
                    row == 0 || row == rows - 1 ||
                    column == 0 || column == columns - 1) {
                    scratchX[scratch] = xOffsets[original]
                    scratchY[scratch] = yOffsets[original]
                } else {
                    val edge = minOf(px, py, w - px, h - py).coerceIn(0.0, radius) / radius
                    val local = 1.0 - squareDistance / limitSquared
                    val weight = local * local * edge * localRegion
                    val sampleX = (if (radial == 0.0) px - deltaX * weight else px + dx * weight * radial).coerceIn(0.0, w)
                    val sampleY = (if (radial == 0.0) py - deltaY * weight else py + dy * weight * radial).coerceIn(0.0, h)
                    val x = sampleX / w
                    val y = sampleY / h
                    scratchX[scratch] = ((sampleX - px) / w + offset(xOffsets, x, y)).toFloat()
                    scratchY[scratch] = ((sampleY - py) / h + offset(yOffsets, x, y)).toFloat()
                    if (scratchX[scratch] != xOffsets[original] || scratchY[scratch] != yOffsets[original]) changed = true
                }
                scratch++
            }
        }
        scratch = 0
        val width = maxX - minX + 1
        for (row in minY..maxY) {
            val start = row * columns + minX
            scratchX.copyInto(xOffsets, start, scratch, scratch + width)
            scratchY.copyInto(yOffsets, start, scratch, scratch + width)
            scratch += width
        }
        return changed
    }

    private fun paintProtection(
        size: ProPixelSize, centerX: Double, centerY: Double, radius: Double, value: Float,
        checkActive: () -> Unit
    ): Boolean {
        val field = requireNotNull(frozen)
        val spacingX = size.width.toDouble() / (columns - 1)
        val spacingY = size.height.toDouble() / (rows - 1)
        val minX = floor((centerX - radius) / spacingX).toInt().coerceAtLeast(0)
        val minY = floor((centerY - radius) / spacingY).toInt().coerceAtLeast(0)
        val maxX = ceil((centerX + radius) / spacingX).toInt().coerceAtMost(columns - 1)
        val maxY = ceil((centerY + radius) / spacingY).toInt().coerceAtMost(rows - 1)
        val limitSquared = radius * radius
        var changed = false
        for (row in minY..maxY) {
            checkActive()
            val dy = row * spacingY - centerY
            for (column in minX..maxX) {
                val dx = column * spacingX - centerX
                val index = row * columns + column
                if (dx * dx + dy * dy < limitSquared && field[index] != value) {
                    field[index] = value
                    changed = true
                }
            }
        }
        return changed
    }

    companion object {
        private const val CELLS_PER_SHORT_EDGE = 96
        private const val RADIAL_GAIN = .32

        fun create(record: ProLiquifyRecord, checkActive: () -> Unit = {}): ProLiquifyWarp {
            checkActive()
            val size = record.source.size
            val short = minOf(size.width, size.height).toDouble()
            val columns = ceil(CELLS_PER_SHORT_EDGE * size.width / short).toInt() + 1
            val rows = ceil(CELLS_PER_SHORT_EDGE * size.height / short).toInt() + 1
            val cells = columns * rows
            val grid = ProLiquifyWarp(columns, rows, FloatArray(cells), FloatArray(cells),
                if (record.hasProtection) FloatArray(cells) else null)
            val scratchX = FloatArray(columns * rows)
            val scratchY = FloatArray(columns * rows)
            var emitted = 0
            for (stroke in record.strokes) {
                val radius = stroke.radius * short
                val step = radius * ProLiquifyStroke.STEP_FRACTION
                var previousX = stroke.points.first().x.toDouble() * size.width
                var previousY = stroke.points.first().y.toDouble() * size.height
                var lastX = previousX
                var lastY = previousY
                var left = step
                val strength = stroke.strength / 100.0
                grid.lastStrokeChanged = false

                fun emit(x: Double, y: Double, initial: Boolean = false) {
                    checkActive()
                    check(++emitted <= ProLiquifyRecord.MAX_STEPS)
                    val changed = when (stroke.mode) {
                        ProLiquifyMode.PUSH, ProLiquifyMode.PULL -> {
                            val directedStrength = if (stroke.mode == ProLiquifyMode.PULL) -strength else strength
                            grid.deform(size, x, y, (x - lastX) * directedStrength, (y - lastY) * directedStrength,
                                radius, 0.0, stroke.region, scratchX, scratchY, checkActive)
                        }
                        ProLiquifyMode.EXPAND, ProLiquifyMode.SHRINK -> {
                            val direction = if (stroke.mode == ProLiquifyMode.EXPAND) -1.0 else 1.0
                            val fraction = if (initial) 1.0 else (hypot(x - lastX, y - lastY) / step).coerceIn(0.0, 1.0)
                            grid.deform(size, x, y, 0.0, 0.0, radius, direction * RADIAL_GAIN * strength * fraction,
                                stroke.region, scratchX, scratchY, checkActive)
                        }
                        ProLiquifyMode.FREEZE, ProLiquifyMode.THAW -> grid.paintProtection(size, x, y, radius,
                            if (stroke.mode == ProLiquifyMode.FREEZE) 1f else 0f, checkActive)
                    }
                    grid.lastStrokeChanged = grid.lastStrokeChanged || changed
                    lastX = x
                    lastY = y
                }

                if (stroke.mode.usesSinglePoint) emit(previousX, previousY, initial = true)
                for (point in stroke.points.drop(1)) {
                    val endX = point.x.toDouble() * size.width
                    val endY = point.y.toDouble() * size.height
                    var distance = hypot(endX - previousX, endY - previousY)
                    while (distance >= left && left > 0.0) {
                        val portion = left / distance
                        previousX += (endX - previousX) * portion
                        previousY += (endY - previousY) * portion
                        emit(previousX, previousY)
                        left = step
                        distance = hypot(endX - previousX, endY - previousY)
                    }
                    left -= distance
                    previousX = endX
                    previousY = endY
                }
                if (hypot(previousX - lastX, previousY - lastY) > 1e-7) emit(previousX, previousY)
            }
            checkActive()
            return grid
        }
    }
}

internal class ProLiquifyFrozenMesh(
    val columns: Int, val rows: Int, private val samples: ByteArray
) {
    fun copyCoverage(): ByteArray = samples.copyOf()
}

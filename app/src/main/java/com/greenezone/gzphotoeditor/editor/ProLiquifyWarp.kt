package com.greenezone.gzphotoeditor.editor

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * An inverse displacement mesh for the exact source proportions. A fixed physical step along
 * each gesture keeps a straight Push consistent across different pointer sample counts.
 */
internal class ProLiquifyWarp private constructor(
    private val columns: Int, private val rows: Int, private val xOffsets: FloatArray, private val yOffsets: FloatArray
) {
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

    private fun push(
        size: ProPixelSize, centerX: Double, centerY: Double, deltaX: Double, deltaY: Double,
        radius: Double, scratchX: FloatArray, scratchY: FloatArray, checkActive: () -> Unit
    ) {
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
        for (row in minY..maxY) {
            checkActive()
            val py = row * spacingY
            for (column in minX..maxX) {
                val px = column * spacingX
                val dx = px - centerX
                val dy = py - centerY
                val squareDistance = dx * dx + dy * dy
                val original = row * columns + column
                if (squareDistance >= limitSquared || row == 0 || row == rows - 1 ||
                    column == 0 || column == columns - 1) {
                    scratchX[scratch] = xOffsets[original]
                    scratchY[scratch] = yOffsets[original]
                } else {
                    val edge = minOf(px, py, w - px, h - py).coerceIn(0.0, radius) / radius
                    val local = 1.0 - squareDistance / limitSquared
                    val weight = local * local * edge
                    val sampleX = (px - deltaX * weight).coerceIn(0.0, w)
                    val sampleY = (py - deltaY * weight).coerceIn(0.0, h)
                    val x = sampleX / w
                    val y = sampleY / h
                    scratchX[scratch] = ((sampleX - px) / w + offset(xOffsets, x, y)).toFloat()
                    scratchY[scratch] = ((sampleY - py) / h + offset(yOffsets, x, y)).toFloat()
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
    }

    companion object {
        private const val CELLS_PER_SHORT_EDGE = 96

        fun create(record: ProLiquifyRecord, checkActive: () -> Unit = {}): ProLiquifyWarp {
            checkActive()
            val size = record.source.size
            val short = minOf(size.width, size.height).toDouble()
            val columns = ceil(CELLS_PER_SHORT_EDGE * size.width / short).toInt() + 1
            val rows = ceil(CELLS_PER_SHORT_EDGE * size.height / short).toInt() + 1
            val grid = ProLiquifyWarp(columns, rows, FloatArray(columns * rows), FloatArray(columns * rows))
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

                fun emit(x: Double, y: Double) {
                    checkActive()
                    check(++emitted <= ProLiquifyRecord.MAX_STEPS)
                    grid.push(size, x, y, (x - lastX) * strength, (y - lastY) * strength,
                        radius, scratchX, scratchY, checkActive)
                    lastX = x
                    lastY = y
                }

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

package com.greenezone.gzphotoeditor.editor

import kotlin.math.floor

/**
 * Pulls output pixel centers through a vertical homography into the source. Its denominator
 * depends only on Y, so each output row needs at most two source rows. The returned rows
 * carry straight alpha and transparent coverage outside the source.
 */
internal class RegularVerticalPerspective(
    private val width: Int,
    private val height: Int,
    private val sourceHasAlpha: Boolean,
    edits: RegularPerspectiveEdits,
    private val readSourceRow: (Int, FloatArray) -> Unit
) {
    init {
        require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
        require(edits.vertical != 0f)
    }

    private val strength = edits.vertical.toDouble() * .25
    private val centerX = (width - 1) * .5
    private val centerY = (height - 1) * .5
    private val channels = if (sourceHasAlpha) 4 else 3
    private val cache = Array(2) { FloatArray(width * channels) }
    private val cachedY = IntArray(2) { -1 }
    private val output = FloatArray(width * 4)

    fun writeRow(y: Int, destination: FloatArray, checkActive: () -> Unit = {}) {
        require(y in 0 until height && destination.size >= output.size)
        checkActive()
        val relativeY = y - centerY
        // The denominator stays between 0.75 and 1.25, excluding a projective pole.
        val inverse = 1.0 / (1.0 + strength * relativeY * 2.0 / height)
        val sourceY = centerY + relativeY * inverse
        val topY = floor(sourceY).toInt()
        val lowerWeight = sourceY - topY
        val top = sourceRow(topY, checkActive)
        val bottom = if (lowerWeight == 0.0) null else sourceRow(topY + 1, checkActive)
        for (x in 0 until width) {
            if (x and 63 == 0) checkActive()
            val sourceX = centerX + (x - centerX) * inverse
            val leftX = floor(sourceX).toInt()
            val rightWeight = sourceX - leftX
            var coverage = 0.0
            var red = 0.0
            var green = 0.0
            var blue = 0.0
            for (dy in 0..1) {
                val row = (if (dy == 0) top else bottom) ?: continue
                val yWeight = if (dy == 0) 1.0 - lowerWeight else lowerWeight
                for (dx in 0..1) {
                    val sourceColumn = leftX + dx
                    if (sourceColumn !in 0 until width) continue
                    val xWeight = if (dx == 0) 1.0 - rightWeight else rightWeight
                    val i = sourceColumn * channels
                    val alpha = if (sourceHasAlpha) row[i + 3] else 1f
                    val weight = xWeight * yWeight * alpha
                    coverage += weight
                    red += row[i] * weight
                    green += row[i + 1] * weight
                    blue += row[i + 2] * weight
                }
            }
            val i = x * 4
            output[i] = if (coverage > 0.0) (red / coverage).toFloat() else 0f
            output[i + 1] = if (coverage > 0.0) (green / coverage).toFloat() else 0f
            output[i + 2] = if (coverage > 0.0) (blue / coverage).toFloat() else 0f
            output[i + 3] = coverage.coerceIn(0.0, 1.0).toFloat()
        }
        require(output.all { it.isFinite() }) { "Perspective produced a nonfinite sample." }
        checkActive()
        output.copyInto(destination)
    }

    private fun sourceRow(y: Int, checkActive: () -> Unit): FloatArray? {
        if (y !in 0 until height) return null
        val slot = y and 1
        val row = cache[slot]
        if (cachedY[slot] == y) return row
        cachedY[slot] = -1
        row.fill(Float.NaN)
        checkActive()
        readSourceRow(y, row)
        require(row.all { it.isFinite() }) { "Perspective requires a complete finite source row." }
        if (sourceHasAlpha) require((3 until row.size step channels).all { row[it] in 0f..1f })
        checkActive()
        cachedY[slot] = y
        return row
    }
}

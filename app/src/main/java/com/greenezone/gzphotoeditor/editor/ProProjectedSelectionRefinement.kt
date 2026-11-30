package com.greenezone.gzphotoeditor.editor

import kotlin.math.floor
import kotlin.math.roundToInt

/** An authored radius stays in native artboard pixels through zoom or a moved linked mask. */
data class ProAuthoredSelectionRefinement(
    val artboard: ProPixelSize,
    val step: ProAuthoredSelectionStep,
    val radiusPx: Int
) {
    init {
        require(artboard.edge <= ProMath.MAX_EXPORT_EDGE)
        require(radiusPx in 1..ProSelectionRefinement.MAX_RADIUS)
    }
}

enum class ProAuthoredSelectionStep { GROW, SHRINK, FEATHER }

/** A shared inverse maps every preview or export tile into the same authored coverage grid. */
internal class ProProjectedSelectionRefinement(
    source: ProCompoundSelection,
    private val refinement: ProAuthoredSelectionRefinement,
    private val projection: ProSelectionProjection
) {
    private val width = refinement.artboard.width
    private val height = refinement.artboard.height
    private val bounds = ProSelectionBounds(width, height)
    private val raw = source.sampler(ProSelectionProjection.canvas(width, height))
    private val invertRefined = source.refinedInversionCount % 2 == 1
    private val inverse = run {
        val det = projection.xAxisX * projection.yAxisY - projection.xAxisY * projection.yAxisX
        require(det.isFinite() && det != 0.0)
        doubleArrayOf(projection.yAxisY / det, -projection.yAxisX / det,
            -projection.xAxisY / det, projection.xAxisX / det).also { values ->
            require(values.all { it.isFinite() })
        }
    }
    private val columns = (width + TILE_WIDTH - 1) / TILE_WIDTH
    private val refined = object : LinkedHashMap<Int, ByteArray>(MAX_TILES, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?): Boolean =
            size > MAX_TILES
    }
    private var recentTile = -1
    private var recentCoverage: ByteArray? = null
    private var output = ByteArray(0)

    /** Preserves output on cancellation. The immutable recipe can be replayed at any supported size. */
    fun fill(tile: ProSelectionTile, destination: ByteArray, checkActive: () -> Unit = {}) {
        require(destination.size >= tile.size)
        checkActive()
        if (output.size < tile.size) output = ByteArray(tile.size)
        for (row in 0 until tile.height) {
            checkActive()
            val dy = tile.rowOffset + row + .5 - projection.originY
            for (column in 0 until tile.width) {
                if (column and 31 == 0) checkActive()
                val dx = tile.columnOffset + column + .5 - projection.originX
                val u = inverse[0] * dx + inverse[1] * dy
                val v = inverse[2] * dx + inverse[3] * dy
                val index = row * tile.width + column
                output[index] = if (u in 0.0..1.0 && v in 0.0..1.0) {
                    linear(u * width - .5, v * height - .5, checkActive).toByte()
                } else 0
            }
        }
        checkActive()
        output.copyInto(destination, endIndex = tile.size)
    }

    private fun linear(x: Double, y: Double, checkActive: () -> Unit): Int {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val dx = x - x0
        val dy = y - y0
        val a = sample(x0, y0, checkActive)
        val b = if (dx == 0.0) a else sample(x0 + 1, y0, checkActive)
        val first = a + (b - a) * dx
        if (dy == 0.0) return first.roundToInt()
        val c = sample(x0, y0 + 1, checkActive)
        val d = if (dx == 0.0) c else sample(x0 + 1, y0 + 1, checkActive)
        val second = c + (d - c) * dx
        return (first + (second - first) * dy).roundToInt()
    }

    private fun sample(x: Int, y: Int, checkActive: () -> Unit): Int {
        if (x !in 0 until width || y !in 0 until height) return 0
        val column = x / TILE_WIDTH
        val row = y / TILE_HEIGHT
        val key = row * columns + column
        val left = column * TILE_WIDTH
        val top = row * TILE_HEIGHT
        val tileWidth = minOf(TILE_WIDTH, width - left)
        val bytes = if (key == recentTile) requireNotNull(recentCoverage) else refined.getOrPut(key) {
            val native = ProSelectionTile(tileWidth, minOf(TILE_HEIGHT, height - top), left, top)
            val working = ByteArray(native.size)
            val kind = when (refinement.step) {
                ProAuthoredSelectionStep.GROW -> ProSelectionRefinementKind.GROW
                ProAuthoredSelectionStep.SHRINK -> ProSelectionRefinementKind.SHRINK
                ProAuthoredSelectionStep.FEATHER -> ProSelectionRefinementKind.FEATHER
            }
            ProSelectionRefinement.fill(kind, refinement.radiusPx, native, bounds, working, checkActive) { tile, data ->
                raw.fill(tile, data, checkActive)
            }
            working
        }.also {
            recentTile = key
            recentCoverage = it
        }
        val coverage = bytes[(y - top) * tileWidth + x - left].toInt() and 255
        // Complement the native grid only. The projection's exterior taps remain zero.
        return if (invertRefined) 255 - coverage else coverage
    }

    private companion object {
        const val TILE_WIDTH = 128
        const val TILE_HEIGHT = 32
        const val MAX_TILES = 24
    }
}

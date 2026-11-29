package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs
import kotlin.math.sqrt

internal enum class ProSelectionRefinementKind { GROW, SHRINK, FEATHER }

/** Finite input coverage domain in global pixel coordinates. Samples beyond it are zero. */
internal data class ProSelectionBounds(
    val width: Int,
    val height: Int,
    val columnOffset: Int = 0,
    val rowOffset: Int = 0
) {
    val right: Long get() = columnOffset.toLong() + width
    val bottom: Long get() = rowOffset.toLong() + height

    init {
        require(width >= 0 && height >= 0)
        require(right <= Int.MAX_VALUE.toLong() + 1 && bottom <= Int.MAX_VALUE.toLong() + 1)
    }
}

/**
 * Refine unsigned 0..255 coverage on one caller-chosen pixel grid. Reads include the full
 * required halo so partitions agree, even at signed offsets. The input domain limits reads.
 * Grow and Feather may extend past that domain if the caller requests output there.
 *
 * A call accepts a 0..16 pixel radius and up to 16,384 output pixels. It uses at most
 * 148,608 halo pixels. Grow/Shrink scan at most 638,464 positions in their disk rows.
 * The largest primitive allocation total is bounded by 263,296 bytes, excluding caller buffers.
 */
internal object ProSelectionRefinement {
    const val MAX_RADIUS = 16

    /**
     * [read] fills the prefix for each supplied in-bounds tile. Only the first [ProSelectionTile.size]
     * output bytes are published, after all reads and refinement complete. Cancellation propagates
     * to the caller with [output] unchanged.
     */
    fun fill(
        kind: ProSelectionRefinementKind,
        radius: Int,
        tile: ProSelectionTile,
        bounds: ProSelectionBounds,
        output: ByteArray,
        checkActive: () -> Unit = {},
        read: (ProSelectionTile, ByteArray) -> Unit
    ) {
        require(radius in 0..MAX_RADIUS)
        require(output.size >= tile.size)
        checkActive()
        val haloWidth = tile.width + 2 * radius
        val haloHeight = tile.height + 2 * radius
        val halo = readHalo(haloWidth, haloHeight,
            tile.columnOffset.toLong() - radius, tile.rowOffset.toLong() - radius, bounds, checkActive, read)
        val refined = if (radius == 0) halo else when (kind) {
            ProSelectionRefinementKind.GROW -> disk(tile, radius, halo, haloWidth, grow = true, checkActive = checkActive)
            ProSelectionRefinementKind.SHRINK -> disk(tile, radius, halo, haloWidth, grow = false, checkActive = checkActive)
            ProSelectionRefinementKind.FEATHER -> feather(tile, radius, halo, haloWidth, checkActive)
        }
        checkActive()
        refined.copyInto(output, endIndex = tile.size)
    }

    private fun readHalo(
        width: Int,
        height: Int,
        left: Long,
        top: Long,
        bounds: ProSelectionBounds,
        checkActive: () -> Unit,
        read: (ProSelectionTile, ByteArray) -> Unit
    ): ByteArray {
        val halo = ByteArray(width * height)
        val minX = maxOf(left, bounds.columnOffset.toLong())
        val minY = maxOf(top, bounds.rowOffset.toLong())
        val maxX = minOf(left + width, bounds.right)
        val maxY = minOf(top + height, bounds.bottom)
        if (minX >= maxX || minY >= maxY) return halo

        var scratch = ByteArray(0)
        var column = minX
        while (column < maxX) {
            val tileWidth = minOf(maxX - column, ProSelectionTile.MAX_WIDTH.toLong()).toInt()
            val maxRows = minOf(ProSelectionTile.MAX_HEIGHT, ProSelectionTile.MAX_PIXELS / tileWidth)
            var row = minY
            while (row < maxY) {
                checkActive()
                val tileHeight = minOf(maxY - row, maxRows.toLong()).toInt()
                val tile = ProSelectionTile(tileWidth, tileHeight, column.toInt(), row.toInt())
                if (scratch.size < tile.size) scratch = ByteArray(tile.size)
                else scratch.fill(0, toIndex = tile.size)
                read(tile, scratch)
                checkActive()
                val destination = (row - top).toInt() * width + (column - left).toInt()
                for (index in 0 until tileHeight) {
                    scratch.copyInto(halo, destination + index * width,
                        index * tileWidth, (index + 1) * tileWidth)
                }
                row += tileHeight
            }
            column += tileWidth
        }
        return halo
    }

    /** Combine each row's sliding extremum over the exact integer circular footprint. */
    private fun disk(
        tile: ProSelectionTile,
        radius: Int,
        halo: ByteArray,
        haloWidth: Int,
        grow: Boolean,
        checkActive: () -> Unit
    ): ByteArray {
        val refined = ByteArray(tile.size) { if (grow) 0.toByte() else (-1).toByte() }
        val queue = IntArray(haloWidth)
        for (dy in -radius..radius) {
            val reach = sqrt((radius * radius - dy * dy).toDouble()).toInt()
            val window = reach * 2 + 1
            for (row in 0 until tile.height) {
                checkActive()
                val source = (row + radius + dy) * haloWidth + radius - reach
                val destination = row * tile.width
                var head = 0
                var tail = 0
                for (column in 0 until tile.width + window - 1) {
                    if (head < tail && queue[head] <= column - window) head++
                    val sample = halo[source + column].toUnsigned()
                    while (head < tail) {
                        val previous = halo[source + queue[tail - 1]].toUnsigned()
                        if ((grow && previous > sample) || (!grow && previous < sample)) break
                        tail--
                    }
                    queue[tail++] = column
                    if (column >= window - 1) {
                        val index = destination + column - (window - 1)
                        val extreme = halo[source + queue[head]].toUnsigned()
                        val old = refined[index].toUnsigned()
                        refined[index] = (if (grow) maxOf(old, extreme) else minOf(old, extreme)).toByte()
                    }
                }
            }
        }
        return refined
    }

    /** Two triangular passes. Intermediate sums stay exact until the single normalized rounding. */
    private fun feather(
        tile: ProSelectionTile,
        radius: Int,
        halo: ByteArray,
        haloWidth: Int,
        checkActive: () -> Unit
    ): ByteArray {
        val vertical = IntArray(haloWidth * tile.height)
        for (column in 0 until haloWidth) {
            checkActive()
            tentLine(tile.height, radius,
                sample = { row -> halo[row * haloWidth + column].toUnsigned() },
                write = { row, weighted -> vertical[row * haloWidth + column] = weighted })
        }

        val side = (radius + 1) * (radius + 1)
        val scale = side * side
        val refined = ByteArray(tile.size)
        for (row in 0 until tile.height) {
            checkActive()
            tentLine(tile.width, radius,
                sample = { column -> vertical[row * haloWidth + column] },
                write = { column, weighted ->
                    refined[row * tile.width + column] = ((weighted + scale / 2) / scale).toByte()
                })
        }
        return refined
    }

    private inline fun tentLine(
        length: Int,
        radius: Int,
        sample: (Int) -> Int,
        write: (Int, Int) -> Unit
    ) {
        var sum = 0
        for (index in 0..2 * radius) sum += sample(index) * (radius + 1 - abs(index - radius))
        if (length == 1) {
            write(0, sum)
            return
        }

        var left = 0
        var right = 0
        for (index in 0..radius) {
            left += sample(index)
            right += sample(index + radius + 1)
        }
        for (position in 0 until length) {
            write(position, sum)
            if (position == length - 1) break
            // Shifting the center one cell subtracts the left box and adds the right box.
            sum += right - left
            if (position + 2 < length) {
                val crossing = sample(position + radius + 1)
                left += crossing - sample(position)
                right += sample(position + 2 * radius + 2) - crossing
            }
        }
    }

    private fun Byte.toUnsigned(): Int = toInt() and 255
}

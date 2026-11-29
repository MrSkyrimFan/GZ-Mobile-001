package com.greenezone.gzphotoeditor.editor

/** Bounded nearby donor search for one manually painted, small removal region. */
internal object ProPatchSearch {
    const val MAX_REGION_EDGE = 128
    const val MAX_SEARCH = 96
    const val CONTEXT = 3
    const val MAX_WINDOW_EDGE = MAX_REGION_EDGE + (MAX_SEARCH + CONTEXT) * 2

    data class Offset(val x: Int, val y: Int)
    private data class Sample(val x: Int, val y: Int, val argb: Int)
    private data class Match(val offset: Offset, val error: Int, val distanceSquared: Int)

    fun find(
        source: IntArray, width: Int, height: Int, target: ProCloneRegion,
        search: Int = MAX_SEARCH, checkActive: () -> Unit = {}
    ): Offset? {
        require(width in 1..MAX_WINDOW_EDGE && height in 1..MAX_WINDOW_EDGE && source.size == width * height)
        require(search in 1..MAX_SEARCH && target.fits(ProPixelSize(width, height)))
        if (target.width > MAX_REGION_EDGE || target.height > MAX_REGION_EDGE) return null
        val left = target.left
        val top = target.top
        val right = left + target.width
        val bottom = top + target.height
        val scanLeft = (left - CONTEXT).coerceAtLeast(0)
        val scanRight = (right + CONTEXT).coerceAtMost(width)
        val scanTop = (top - CONTEXT).coerceAtLeast(0)
        val scanBottom = (bottom + CONTEXT).coerceAtMost(height)
        val stride = ((target.width + target.height) / 36).coerceAtLeast(1)
        val samples = buildList {
            for (x in scanLeft until scanRight step stride) {
                for (y in scanTop until top) add(Sample(x, y, source[y * width + x]))
                for (y in bottom until scanBottom) add(Sample(x, y, source[y * width + x]))
            }
            for (y in top until bottom step stride) {
                for (x in scanLeft until left) add(Sample(x, y, source[y * width + x]))
                for (x in right until scanRight) add(Sample(x, y, source[y * width + x]))
            }
        }
        if (samples.size < 12 || samples.count { it.argb ushr 24 >= 128 } < samples.size / 2) return null
        val minimumX = maxOf(-search, -scanLeft)
        val maximumX = minOf(search, width - scanRight)
        val minimumY = maxOf(-search, -scanTop)
        val maximumY = minOf(search, height - scanBottom)
        var best: Match? = null
        for (dy in minimumY..maximumY) {
            checkActive()
            for (dx in minimumX..maximumX) {
                // Source and its scored boundary must both avoid the marked photograph pixels.
                if (scanLeft + dx < right && scanRight + dx > left &&
                    scanTop + dy < bottom && scanBottom + dy > top) continue
                val distance = dx * dx + dy * dy
                if (distance > search * search) continue
                val previous = best
                var error = 0
                for (sample in samples) {
                    error += difference(sample.argb, source[(sample.y + dy) * width + sample.x + dx])
                    if (previous != null && error > previous.error) break
                }
                if (previous == null || error < previous.error ||
                    (error == previous.error && distance < previous.distanceSquared)) {
                    best = Match(Offset(dx, dy), error, distance)
                }
            }
        }
        return best?.takeIf { it.error <= samples.size * 3 * 45 * 45 }?.offset
    }

    private fun difference(left: Int, right: Int): Int {
        val alphaA = left ushr 24
        val alphaB = right ushr 24
        val alphaDelta = alphaA - alphaB
        val red = ((left ushr 16) and 255) - ((right ushr 16) and 255)
        val green = ((left ushr 8) and 255) - ((right ushr 8) and 255)
        val blue = (left and 255) - (right and 255)
        return (red * red + green * green + blue * blue) * minOf(alphaA, alphaB) / 255 + 3 * alphaDelta * alphaDelta
    }
}

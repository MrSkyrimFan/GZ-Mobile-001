package com.greenezone.gzphotoeditor.editor

/** Radius is measured in oriented original-photo pixels. Strength scales RGB cleanup only. */
data class ProSubjectDefringe(val radiusPx: Int = 3, val strength: Int = 100) {
    init {
        require(radiusPx in 1..MAX_RADIUS_PX && strength in 1..MAX_STRENGTH)
    }

    companion object {
        const val MAX_RADIUS_PX = 6
        const val MAX_STRENGTH = 100
    }
}

internal object ProSubjectDefringeKernel {
    private const val INTERIOR = 248
    private const val DONOR_ALPHA = 128
    private const val NO_DONOR = Byte.MAX_VALUE
    private const val NATIVE_BAND_ROWS = 64

    /**
     * Borrow straight sRGB from the nearest sufficiently opaque interior pixel. Leave source
     * alpha and selection coverage intact. Return null if there is no visible RGB change.
     */
    fun clean(
        width: Int,
        height: Int,
        source: IntArray,
        matte: ByteArray,
        settings: ProSubjectDefringe,
        checkActive: () -> Unit = {}
    ): IntArray? {
        require(width in 1..ProSubjectExtraction.MAX_EDGE && height in 1..ProSubjectExtraction.MAX_EDGE)
        val count = width * height
        require(count <= ProSubjectExtraction.MAX_PIXELS && source.size == count && matte.size == count)
        return cleanRows(width, height, 0, height, source, matte, ByteArray(count), null, settings, checkActive)
    }

    /**
     * Each read includes the original rows needed by both sides of the output band.
     * The writer gets only central rows and may skip unchanged pixels.
     */
    fun cleanBanded(
        size: ProPixelSize,
        settings: ProSubjectDefringe,
        readBand: (top: Int, rows: Int, source: IntArray, matte: ByteArray) -> Unit,
        writeBand: (top: Int, rows: Int, offset: Int, source: IntArray, cleaned: IntArray) -> Unit,
        checkActive: () -> Unit = {}
    ) {
        require(size.edge <= ProSubjectNativeCoverage.MAX_EDGE && size.pixelCount <= ProSubjectNativeCoverage.MAX_PIXELS)
        checkActive()
        val radius = settings.radiusPx
        val width = size.width
        val capacity = width * minOf(size.height, NATIVE_BAND_ROWS + 2 * radius)
        require(capacity <= ProSubjectExtraction.MAX_PIXELS)
        val source = IntArray(capacity)
        val matte = ByteArray(capacity)
        val nearestInRow = ByteArray(capacity)
        var reusable: IntArray? = null
        for (top in 0 until size.height step NATIVE_BAND_ROWS) {
            checkActive()
            val rows = minOf(NATIVE_BAND_ROWS, size.height - top)
            val readTop = maxOf(0, top - radius)
            val readBottom = minOf(size.height, top + rows + radius)
            val readRows = readBottom - readTop
            val firstRow = top - readTop
            readBand(readTop, readRows, source, matte)
            val cleaned = cleanRows(width, readRows, firstRow, firstRow + rows, source, matte,
                nearestInRow, reusable, settings, checkActive)
            if (cleaned != null) {
                reusable = cleaned
                writeBand(top, rows, firstRow * width, source, cleaned)
            }
        }
        checkActive()
    }

    private fun cleanRows(
        width: Int, height: Int, firstRow: Int, endRow: Int,
        source: IntArray, matte: ByteArray, nearestInRow: ByteArray, reusable: IntArray?,
        settings: ProSubjectDefringe, checkActive: () -> Unit
    ): IntArray? {
        val count = width * height
        val radius = settings.radiusPx
        checkActive()
        nearestInRow.fill(NO_DONOR, toIndex = count)
        for (row in 0 until height) {
            checkActive()
            val start = row * width
            var previous = -radius - 1
            for (x in 0 until width) {
                val i = start + x
                if (donor(source[i], matte[i])) previous = x
                if (x - previous <= radius) nearestInRow[i] = (previous - x).toByte()
            }
            var next = width + radius
            for (x in width - 1 downTo 0) {
                val i = start + x
                if (nearestInRow[i] == 0.toByte()) next = x
                val left = nearestInRow[i]
                if (next - x <= radius && (left == NO_DONOR || next - x < -left)) {
                    nearestInRow[i] = (next - x).toByte()
                }
            }
        }
        var cleaned: IntArray? = null
        for (row in firstRow until endRow) {
            checkActive()
            val start = row * width
            for (x in 0 until width) {
                val i = start + x
                val coverage = matte[i].toInt() and 255
                val original = source[i]
                if (coverage !in 1 until INTERIOR || original ushr 24 == 0) continue
                var bestDistance = radius * radius + 1
                var best = -1
                for (neighbor in maxOf(0, row - radius)..minOf(height - 1, row + radius)) {
                    val dx = nearestInRow[neighbor * width + x].toInt()
                    if (dx == NO_DONOR.toInt()) continue
                    val dy = neighbor - row
                    val distance = dx * dx + dy * dy
                    if (distance < bestDistance) {
                        best = neighbor * width + x + dx
                        bestDistance = distance
                    }
                }
                if (best < 0) continue
                val weight = minOf(255, 2 * (255 - coverage)) * settings.strength
                val color = mix(original, source[best], weight)
                if (color != original) {
                    val output = cleaned ?: (reusable ?: IntArray(source.size)).also {
                        source.copyInto(it, endIndex = count)
                        cleaned = it
                    }
                    output[i] = color
                }
            }
        }
        checkActive()
        return cleaned
    }

    private fun donor(color: Int, matte: Byte): Boolean =
        (matte.toInt() and 255) >= INTERIOR && color ushr 24 >= DONOR_ALPHA

    private fun mix(original: Int, donor: Int, weight: Int): Int {
        val maximum = 255 * ProSubjectDefringe.MAX_STRENGTH
        fun channel(shift: Int): Int {
            val before = original ushr shift and 255
            val after = donor ushr shift and 255
            return ((before * (maximum - weight) + after * weight + maximum / 2) / maximum) shl shift
        }
        return (original and -0x1000000) or channel(16) or channel(8) or channel(0)
    }
}

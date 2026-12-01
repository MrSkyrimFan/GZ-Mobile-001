package com.greenezone.gzphotoeditor.editor

enum class ProSubjectMatteOperation(val label: String) {
    GROW("Grow"),
    CHOKE("Choke"),
    FEATHER("Feather")
}

/** One editable morphology setting in original-oriented source pixels. */
data class ProSubjectMatteRefinement(val operation: ProSubjectMatteOperation, val radiusPx: Int) {
    init { require(radiusPx in 1..MAX_RADIUS) }

    internal fun apply(master: ProSubjectMask, checkActive: () -> Unit): ProSubjectMask {
        val size = master.sampleSize
        require(size == master.basis.source.size)
        checkActive()
        val extended = !validSubjectSampleSize(master.basis, size)
        val coverage = refineSubjectCoverage(size, master.copySamples(), this, extended, checkActive)
        return if (extended) ProSubjectMask.restoreExtended(master.basis, size, coverage)
        else ProSubjectMask.restore(master.basis, size, coverage)
    }

    companion object {
        const val MAX_RADIUS = 8
    }
}

/** Resolve once per draw, before opacity grading, projection and later manual brush coverage. */
internal fun refineSubjectCoverage(
    size: ProPixelSize,
    original: ByteArray,
    refinement: ProSubjectMatteRefinement,
    allowExtended: Boolean = false,
    checkActive: () -> Unit = {}
): ByteArray {
    require(if (allowExtended) ProSubjectNativeWire.supports(size)
        else size.edge <= ProSubjectExtraction.MAX_EDGE && size.pixelCount <= ProSubjectExtraction.MAX_PIXELS)
    require(original.size.toLong() == size.pixelCount)
    checkActive()
    val refined = ByteArray(original.size)
    ProSubjectRefinementTiles(size, refinement).fillBand(0, size.height, refined, checkActive) { part, scratch ->
        for (row in 0 until part.height) {
            checkActive()
            val source = (part.rowOffset + row) * size.width + part.columnOffset
            original.copyInto(scratch, row * part.width, source, source + part.width)
        }
    }
    return refined
}

/** Writes original-grid refinement in bounded tiles, including kernel reads beyond the requested band. */
internal class ProSubjectRefinementTiles(
    private val size: ProPixelSize,
    private val refinement: ProSubjectMatteRefinement
) {
    private val kind = when (refinement.operation) {
        ProSubjectMatteOperation.GROW -> ProSelectionRefinementKind.GROW
        ProSubjectMatteOperation.CHOKE -> ProSelectionRefinementKind.SHRINK
        ProSubjectMatteOperation.FEATHER -> ProSelectionRefinementKind.FEATHER
    }
    private val bounds = ProSelectionBounds(size.width, size.height)
    private val tileBytes = ByteArray(TILE_EDGE * TILE_EDGE)

    fun fillBand(
        top: Int,
        rows: Int,
        output: ByteArray,
        checkActive: () -> Unit,
        read: (ProSelectionTile, ByteArray) -> Unit
    ) {
        require(top >= 0 && rows in 1..(size.height - top) && output.size >= size.width.toLong() * rows)
        for (localTop in 0 until rows step TILE_EDGE) {
            val height = minOf(TILE_EDGE, rows - localTop)
            for (left in 0 until size.width step TILE_EDGE) {
                val width = minOf(TILE_EDGE, size.width - left)
                val tile = ProSelectionTile(width, height, columnOffset = left, rowOffset = top + localTop)
                ProSelectionRefinement.fill(kind, refinement.radiusPx, tile, bounds, tileBytes, checkActive, read)
                for (row in 0 until height) {
                    checkActive()
                    val offset = row * width
                    tileBytes.copyInto(output, (localTop + row) * size.width + left, offset, offset + width)
                }
            }
        }
        checkActive()
    }

    private companion object {
        const val TILE_EDGE = 128
    }
}

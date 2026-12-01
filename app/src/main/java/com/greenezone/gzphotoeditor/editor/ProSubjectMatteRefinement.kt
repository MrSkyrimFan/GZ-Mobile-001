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
    val kind = when (refinement.operation) {
        ProSubjectMatteOperation.GROW -> ProSelectionRefinementKind.GROW
        ProSubjectMatteOperation.CHOKE -> ProSelectionRefinementKind.SHRINK
        ProSubjectMatteOperation.FEATHER -> ProSelectionRefinementKind.FEATHER
    }
    val tileEdge = 128
    val bounds = ProSelectionBounds(size.width, size.height)
    val refined = ByteArray(original.size)
    val tileBytes = ByteArray(tileEdge * tileEdge)
    for (top in 0 until size.height step tileEdge) {
        val height = minOf(tileEdge, size.height - top)
        for (left in 0 until size.width step tileEdge) {
            val width = minOf(tileEdge, size.width - left)
            val tile = ProSelectionTile(width, height, columnOffset = left, rowOffset = top)
            ProSelectionRefinement.fill(kind, refinement.radiusPx, tile, bounds, tileBytes, checkActive) { part, scratch ->
                for (row in 0 until part.height) {
                    checkActive()
                    val source = (part.rowOffset + row) * size.width + part.columnOffset
                    original.copyInto(scratch, row * part.width, source, source + part.width)
                }
            }
            for (row in 0 until height) {
                checkActive()
                val offset = row * width
                tileBytes.copyInto(refined, (top + row) * size.width + left, offset, offset + width)
            }
        }
    }
    checkActive()
    return refined
}

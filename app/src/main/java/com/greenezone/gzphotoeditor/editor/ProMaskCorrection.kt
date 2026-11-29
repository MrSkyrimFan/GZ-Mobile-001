package com.greenezone.gzphotoeditor.editor

/** Removes one occurrence from the captured mask while keeping the authored base and other corrections. */
internal fun ProPaintedMask.removeCorrection(index: Int, stroke: ProMaskStroke): ProPaintedMask? {
    if (coverage.strokes.getOrNull(index) !== stroke) return null
    val remaining = coverage.strokes.toMutableList().apply { removeAt(index) }
    return copy(coverage = ProMaskCoverage(remaining))
}

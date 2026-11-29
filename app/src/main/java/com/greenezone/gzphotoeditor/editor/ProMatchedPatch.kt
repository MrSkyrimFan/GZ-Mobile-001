package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap

/** Chooses a donor from the verified original and freezes it through the ordinary clone recipe. */
internal object ProMatchedPatch {
    class NoMatch : IllegalArgumentException()

    fun plan(
        original: Bitmap, target: ProCloneTarget, selection: ProMaskStroke, strength: Int, checkActive: () -> Unit
    ): ProCloneStroke {
        require(original.width == target.size.width && original.height == target.size.height)
        val anchor = selection.points.first()
        val affected = ProCloneStroke(anchor, selection, strength).donorRegionFor(target) ?: throw NoMatch()
        if (affected.width > ProPatchSearch.MAX_REGION_EDGE || affected.height > ProPatchSearch.MAX_REGION_EDGE) {
            throw NoMatch()
        }
        val margin = ProPatchSearch.MAX_SEARCH + ProPatchSearch.CONTEXT
        val left = (affected.left - margin).coerceAtLeast(0)
        val top = (affected.top - margin).coerceAtLeast(0)
        val right = (affected.left + affected.width + margin).coerceAtMost(original.width)
        val bottom = (affected.top + affected.height + margin).coerceAtMost(original.height)
        val width = right - left
        val height = bottom - top
        val pixels = IntArray(width * height)
        checkActive()
        original.getPixels(pixels, 0, width, left, top, width, height)
        val local = affected.copy(left = affected.left - left, top = affected.top - top)
        val offset = ProPatchSearch.find(pixels, width, height, local, checkActive = checkActive) ?: throw NoMatch()
        val donor = ProMaskPoint(
            (anchor.x.toDouble() + offset.x.toDouble() / target.size.width).toFloat(),
            (anchor.y.toDouble() + offset.y.toDouble() / target.size.height).toFloat()
        )
        val result = ProCloneStroke(donor, selection, strength)
        val capture = result.donorRegionFor(target) ?: throw NoMatch()
        if (capture.left < affected.left + affected.width && capture.left + capture.width > affected.left &&
            capture.top < affected.top + affected.height && capture.top + capture.height > affected.top) {
            throw NoMatch()
        }
        return result
    }
}

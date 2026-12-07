package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/** Applies straight grayscale once to an already isolated bitmap-layer contribution. */
internal object ProPaintedMaskRaster {
    private const val TILE_EDGE = 128

    fun scratchBytes(bounds: Rect): Long =
        minOf(TILE_EDGE, bounds.width()).toLong() * minOf(TILE_EDGE, bounds.height()) * 16

    fun resolveColorRange(mask: ProPaintedMask, cancel: (() -> Unit)?): ProColorRangeRefinedCoverage? =
        mask.colorRangeRefinement?.let {
            ProColorRangeRefinedCoverage.build(requireNotNull(mask.colorRange), it, cancel ?: {})
        }

    fun apply(
        canvas: Canvas, bounds: Rect, projection: ProPaintedMaskProjection,
        mask: ProPaintedMask, cancel: (() -> Unit)?,
        refinedColorRange: ProColorRangeRefinedCoverage? = resolveColorRange(mask, cancel)
    ) = draw(canvas, bounds, projection, mask, null, cancel, refinedColorRange)

    fun inspect(
        canvas: Canvas, projection: ProPaintedMaskProjection, mask: ProPaintedMask,
        overlay: Boolean, cancel: (() -> Unit)?, inspectionBounds: Rect? = null,
        refinedColorRange: ProColorRangeRefinedCoverage? = resolveColorRange(mask, cancel)
    ) {
        if (inspectionBounds != null) {
            draw(canvas, inspectionBounds, projection, mask, overlay, cancel, refinedColorRange)
            return
        }
        inspectAperture(canvas, projection) { bounds ->
            draw(canvas, bounds, projection, mask, overlay, cancel, refinedColorRange)
        }
    }

    /** Produce a view-only plane in the effect's own content coordinates. */
    fun effectInspection(
        layer: ProLayer, effect: ProEffectInstance, width: Int, height: Int,
        overlay: Boolean, checkActive: () -> Unit
    ): Bitmap {
        val mask = requireNotNull(effect.paintedMask)
        require(mask.belongsTo(layer, effect) && layer.effectStack?.effects?.any { it === effect } == true)
        val projection = ProRaster.maskPreviewProjection(layer, width, height)
        val fixedGrid = mask.refinedRange?.fixedAttachment?.let {
            val artboard = ProPixelSize(width, height)
            ProEffectMaskBaseGrid(artboard, artboard, ProRect(0f, 0f, width.toFloat(), height.toFloat()), layer)
        }
        val sampler = ProEffectMaskCoverageSampler(mask, checkActive, fixedGrid)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            if (!overlay) output.eraseColor(0xff000000.toInt())
            val canvas = Canvas(output)
            inspectAperture(canvas, projection) { bounds ->
                drawCoverage(canvas, bounds, projection, overlay, checkActive) { region, values ->
                    sampler.write(region, values, checkActive)
                }
            }
            checkActive()
            return output
        } catch (failure: Throwable) {
            output.recycle()
            throw failure
        }
    }

    private fun inspectAperture(canvas: Canvas, projection: ProPaintedMaskProjection, draw: (Rect) -> Unit) {
        val save = canvas.save()
        try {
            projection.clipToImage(canvas)
            draw(projection.canvasBounds())
        } finally { canvas.restoreToCount(save) }
    }

    private fun draw(
        canvas: Canvas, bounds: Rect, projection: ProPaintedMaskProjection,
        mask: ProPaintedMask, inspection: Boolean?, cancel: (() -> Unit)?,
        refinedColorRange: ProColorRangeRefinedCoverage?
    ) {
        if (bounds.isEmpty) return
        val checkActive = cancel ?: {}
        if (mask.density == 0) {
            if (inspection == false) drawCoverage(canvas, bounds, projection, false, checkActive) { region, values ->
                values.fill(255, toIndex = region.size)
            }
            return
        }
        val scratchSize = minOf(TILE_EDGE, bounds.width()) * minOf(TILE_EDGE, bounds.height())
        val write = coverageWriter(projection, mask, scratchSize, checkActive, refinedColorRange)
        drawCoverage(canvas, bounds, projection, inspection, checkActive, write)
    }

    fun coverageWriter(
        projection: ProPaintedMaskProjection, mask: ProPaintedMask, scratchSize: Int,
        checkActive: () -> Unit, refinedColorRange: ProColorRangeRefinedCoverage?
    ): (ProMaskRegion, IntArray) -> Unit {
        require(mask.density > 0 && scratchSize in 1..TILE_EDGE * TILE_EDGE)
        val sampler = mask.coverage.sampler(mask.source.size.width, mask.source.size.height, checkActive)
        val matte = mask.subject
        val subject = matte?.let { it.refinement?.apply(it.mask, checkActive) ?: it.mask }
        val subjectOpacity = matte?.opacity?.lookup()
        val sampled = mask.colorRange
        val imported = mask.importedPixelMask
        val linked = mask.linkedSelection?.let(projection::linkedSelectionSampler)
        val linkedSamples = linked?.let { ByteArray(scratchSize) }
        val subjectScratch = subject?.let { IntArray(scratchSize) }
        // Frozen paint replays the source-following samples at the projected aperture edge.
        // Affine attachments retain their legacy exterior, except for linked analytic selections.
        val outsideAlpha = mask.attachment?.takeIf { it.fixedPerspective == null && linked == null }
            ?.let { mask.detachedOutsideAlpha() }
        return { region, values ->
            when {
                linked != null -> {
                    val samples = requireNotNull(linkedSamples)
                    linked(ProSelectionTile(region.width, region.height, region.columnOffset, region.rowOffset),
                        samples, checkActive)
                    for (i in 0 until region.size) values[i] = samples[i].toInt() and 255
                    sampler.apply(region, values, checkActive)
                }
                imported != null -> {
                    imported.write(region, values, checkActive)
                    sampler.apply(region, values, checkActive)
                }
                sampled != null -> {
                    if (refinedColorRange != null) refinedColorRange.write(region, values, checkActive)
                    else sampled.write(region, values, checkActive)
                    sampler.apply(region, values, checkActive)
                }
                subject != null -> {
                    subject.write(region, values, checkActive, requireNotNull(subjectScratch), subjectOpacity)
                    sampler.apply(region, values, checkActive)
                }
                else -> sampler.write(region, values, checkActive)
            }
            if (outsideAlpha != null) fillOutside(region, values, outsideAlpha, checkActive)
            if (mask.density != 255) {
                for (i in 0 until region.size) values[i] = mask.coverageAtDensity(values[i])
            }
        }
    }

    private fun drawCoverage(
        canvas: Canvas, bounds: Rect, projection: ProPaintedMaskProjection,
        inspection: Boolean?, checkActive: () -> Unit, writeCoverage: (ProMaskRegion, IntArray) -> Unit
    ) {
        if (bounds.isEmpty) return
        val tileWidth = minOf(TILE_EDGE, bounds.width())
        val tileHeight = minOf(TILE_EDGE, bounds.height())
        val values = IntArray(tileWidth * tileHeight)
        val tile = Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888)
        val clip = Rect()
        val tileCrop = Rect()
        val paint = Paint().apply { blendMode = if (inspection == null) BlendMode.DST_IN else BlendMode.SRC_OVER }
        try {
            for (top in bounds.top until bounds.bottom step tileHeight) {
                val height = minOf(tileHeight, bounds.bottom - top)
                for (left in bounds.left until bounds.right step tileWidth) {
                    val width = minOf(tileWidth, bounds.right - left)
                    val region = projection.region(left, top, width, height)
                    writeCoverage(region, values)
                    var neutral = true
                    for (i in 0 until region.size) {
                        val alpha = values[i]
                        if (alpha != 255) neutral = false
                        values[i] = when (inspection) {
                            true -> (((255 - alpha) * 140 / 255) shl 24) or 0x00fc393e
                            false -> -0x1000000 or (alpha shl 16) or (alpha shl 8) or alpha
                            null -> (alpha shl 24) or 0x00ffffff
                        }
                    }
                    if (neutral && inspection != false) continue
                    tile.setPixels(values, 0, width, 0, 0, width, height)
                    clip.set(left, top, left + width, top + height)
                    tileCrop.set(0, 0, width, height)
                    val save = canvas.save()
                    try {
                        canvas.clipRect(clip)
                        canvas.drawBitmap(tile, tileCrop, clip, paint)
                    } finally { canvas.restoreToCount(save) }
                }
            }
        } finally { tile.recycle() }
    }

    private fun fillOutside(region: ProMaskRegion, values: IntArray, outside: Int, checkActive: () -> Unit) {
        for (row in 0 until region.height) {
            checkActive()
            val r = region.rowOffset + row
            for (column in 0 until region.width) {
                val c = region.columnOffset + column
                val u = region.firstX + (c * region.columnX + r * region.rowX)
                val v = region.firstY + (c * region.columnY + r * region.rowY)
                if (u !in 0.0..1.0 || v !in 0.0..1.0) values[row * region.width + column] = outside
            }
        }
    }
}

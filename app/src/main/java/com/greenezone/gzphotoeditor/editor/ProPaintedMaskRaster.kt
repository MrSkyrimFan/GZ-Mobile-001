package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/** Applies straight grayscale once to an already isolated bitmap-layer contribution. */
internal object ProPaintedMaskRaster {
    private const val TILE_EDGE = 128

    fun apply(
        canvas: Canvas, bounds: Rect, projection: ProPaintedMaskProjection,
        mask: ProPaintedMask, cancel: (() -> Unit)?
    ) = draw(canvas, bounds, projection, mask, inspection = null, cancel = cancel)

    fun inspect(
        canvas: Canvas, projection: ProPaintedMaskProjection, mask: ProPaintedMask,
        overlay: Boolean, cancel: (() -> Unit)?, inspectionBounds: Rect? = null
    ) {
        if (inspectionBounds != null) {
            draw(canvas, inspectionBounds, projection, mask, inspection = overlay, cancel = cancel)
            return
        }
        val save = canvas.save()
        try {
            projection.clipToImage(canvas)
            draw(canvas, projection.canvasBounds(), projection, mask, inspection = overlay, cancel = cancel)
        } finally { canvas.restoreToCount(save) }
    }

    private fun draw(
        canvas: Canvas, bounds: Rect, projection: ProPaintedMaskProjection,
        mask: ProPaintedMask, inspection: Boolean?, cancel: (() -> Unit)?
    ) {
        if (bounds.isEmpty) return
        val checkActive = cancel ?: {}
        val sampler = mask.coverage.sampler(mask.source.size.width, mask.source.size.height, checkActive)
        val tileWidth = minOf(TILE_EDGE, bounds.width())
        val tileHeight = minOf(TILE_EDGE, bounds.height())
        val values = IntArray(tileWidth * tileHeight)
        val matte = mask.subject
        val subject = matte?.let { it.refinement?.apply(it.mask, checkActive) ?: it.mask }
        val subjectOpacity = matte?.opacity?.lookup()
        val sampled = mask.colorRange
        val imported = mask.importedPixelMask
        val subjectScratch = subject?.let { IntArray(values.size) }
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
                    when {
                        imported != null -> {
                            imported.write(region, values, checkActive)
                            sampler.apply(region, values, checkActive)
                        }
                        sampled != null -> {
                            sampled.write(region, values, checkActive)
                            sampler.apply(region, values, checkActive)
                        }
                        subject != null -> {
                            subject.write(region, values, checkActive, requireNotNull(subjectScratch), subjectOpacity)
                            sampler.apply(region, values, checkActive)
                        }
                        else -> sampler.write(region, values, checkActive)
                    }
                    if (mask.attachment != null) fillOutside(region, values, mask.detachedOutsideAlpha(), checkActive)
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

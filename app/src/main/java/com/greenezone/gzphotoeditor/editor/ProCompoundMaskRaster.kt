package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/** Straight coverage is applied once inside the selected layer's isolated contribution. */
internal object ProCompoundMaskRaster {
    fun apply(
        canvas: Canvas, width: Int, height: Int, projection: ProSelectionProjection,
        selection: ProCompoundSelection, cancel: (() -> Unit)?
    ) {
        val bounds = canvas.clipBounds
        if (!bounds.intersect(0, 0, width, height)) return
        val sampler = selection.coverageSampler(projection)
        draw(canvas, bounds, forMask = true, cancel = cancel, fill = sampler)
    }

    fun applyGroup(canvas: Canvas, width: Int, height: Int, mask: ProGroupMask, cancel: (() -> Unit)?) {
        if (!mask.enabled || mask.density == 0 ||
            (!mask.inverted && mask.selection == null && mask.coverage.strokes.isEmpty())) return
        val bounds = canvas.clipBounds
        if (!bounds.intersect(0, 0, width, height)) return
        val sampler = requireNotNull(mask.samplerFor(mask.groupId, ProPixelSize(width, height), cancel ?: {}))
        draw(canvas, bounds, forMask = true, cancel = cancel, fill = sampler::fill)
    }

    fun selectionPreview(
        selection: ProCompoundSelection, width: Int, height: Int, checkActive: () -> Unit
    ): Bitmap {
        val overlay = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val sampler = selection.coverageSampler(ProSelectionProjection.canvas(width, height))
            draw(Canvas(overlay), Rect(0, 0, width, height), forMask = false, cancel = checkActive, fill = sampler)
            return overlay
        } catch (failure: Throwable) {
            overlay.recycle()
            throw failure
        }
    }

    private fun draw(
        canvas: Canvas, bounds: Rect, forMask: Boolean, cancel: (() -> Unit)?,
        fill: (ProSelectionTile, ByteArray, () -> Unit) -> Unit
    ) {
        val checkActive = cancel ?: {}
        val tileWidth = minOf(512, bounds.width())
        val tileHeight = minOf(32, bounds.height())
        val coverage = ByteArray(tileWidth * tileHeight)
        val argb = IntArray(coverage.size)
        val bitmap = Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888)
        val source = Rect()
        val destination = Rect()
        val paint = Paint().apply {
            blendMode = if (forMask) BlendMode.DST_IN else BlendMode.SRC_OVER
        }
        try {
            for (y in bounds.top until bounds.bottom step tileHeight) {
                val height = minOf(tileHeight, bounds.bottom - y)
                for (x in bounds.left until bounds.right step tileWidth) {
                    checkActive()
                    val width = minOf(tileWidth, bounds.right - x)
                    val tile = ProSelectionTile(width, height, x, y)
                    fill(tile, coverage, checkActive)
                    var visible = false
                    for (index in 0 until tile.size) {
                        val alpha = coverage[index].toInt() and 255
                        argb[index] = if (forMask) {
                            visible = visible || alpha != 255
                            (alpha shl 24) or 0x00ffffff
                        } else {
                            visible = visible || alpha != 0
                            ((alpha * 78 / 255) shl 24) or 0x0096e5c2
                        }
                    }
                    if (visible) {
                        bitmap.setPixels(argb, 0, width, 0, 0, width, height)
                        source.set(0, 0, width, height)
                        destination.set(x, y, x + width, y + height)
                        val saved = canvas.save()
                        try {
                            canvas.clipRect(destination)
                            canvas.drawBitmap(bitmap, source, destination, paint)
                        } finally { canvas.restoreToCount(saved) }
                    }
                }
            }
        } finally { bitmap.recycle() }
    }
}

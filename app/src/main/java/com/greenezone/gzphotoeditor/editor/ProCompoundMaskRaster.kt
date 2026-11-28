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
        draw(canvas, bounds, projection, selection, forMask = true, cancel = cancel)
    }

    fun selectionPreview(
        selection: ProCompoundSelection, width: Int, height: Int, checkActive: () -> Unit
    ): Bitmap {
        val overlay = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(overlay), Rect(0, 0, width, height),
                ProSelectionProjection.canvas(width, height), selection, forMask = false, cancel = checkActive)
            return overlay
        } catch (failure: Throwable) {
            overlay.recycle()
            throw failure
        }
    }

    private fun draw(
        canvas: Canvas, bounds: Rect, projection: ProSelectionProjection,
        selection: ProCompoundSelection, forMask: Boolean, cancel: (() -> Unit)?
    ) {
        val checkActive = cancel ?: {}
        val sampler = selection.sampler(projection)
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
                    sampler.fill(tile, coverage, checkActive)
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

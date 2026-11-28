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
    ) {
        val checkActive = cancel ?: {}
        val sampler = mask.coverage.sampler(mask.source.size.width, mask.source.size.height, checkActive)
        val tileWidth = minOf(TILE_EDGE, bounds.width())
        val tileHeight = minOf(TILE_EDGE, bounds.height())
        val values = IntArray(tileWidth * tileHeight)
        val tile = Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888)
        val clip = Rect()
        val tileCrop = Rect()
        val paint = Paint().apply { blendMode = BlendMode.DST_IN }
        try {
            for (top in bounds.top until bounds.bottom step tileHeight) {
                val height = minOf(tileHeight, bounds.bottom - top)
                for (left in bounds.left until bounds.right step tileWidth) {
                    val width = minOf(tileWidth, bounds.right - left)
                    val region = projection.region(left, top, width, height)
                    sampler.write(region, values, checkActive)
                    var neutral = true
                    for (i in 0 until region.size) {
                        val alpha = values[i]
                        if (alpha != 255) neutral = false
                        values[i] = (alpha shl 24) or 0x00ffffff
                    }
                    if (neutral) continue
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
}

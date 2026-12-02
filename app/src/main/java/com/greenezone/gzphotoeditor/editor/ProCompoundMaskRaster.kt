package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/** Straight coverage is applied once inside the selected layer's isolated contribution. */
internal object ProCompoundMaskRaster {
    private enum class Presentation { APPLY, SELECTION, MASK_ONLY, MASK_OVERLAY }
    fun apply(
        canvas: Canvas, width: Int, height: Int, projection: ProSelectionProjection,
        selection: ProCompoundSelection, cancel: (() -> Unit)?
    ) {
        val bounds = canvas.clipBounds
        if (!bounds.intersect(0, 0, width, height)) return
        val sampler = selection.coverageSampler(projection)
        draw(canvas, bounds, Presentation.APPLY, cancel, sampler)
    }

    fun applyGroup(canvas: Canvas, width: Int, height: Int, mask: ProGroupMask, cancel: (() -> Unit)?) {
        if (!mask.enabled || mask.density == 0 ||
            (!mask.inverted && mask.selection == null && mask.pixelBase == null && mask.coverage.strokes.isEmpty())) return
        val bounds = canvas.clipBounds
        if (!bounds.intersect(0, 0, width, height)) return
        val sampler = requireNotNull(mask.samplerFor(mask.groupId, ProPixelSize(width, height), cancel ?: {}))
        draw(canvas, bounds, Presentation.APPLY, cancel, sampler::fill)
    }

    fun selectionPreview(
        selection: ProCompoundSelection, width: Int, height: Int, checkActive: () -> Unit
    ): Bitmap {
        val overlay = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val sampler = selection.coverageSampler(ProSelectionProjection.canvas(width, height))
            draw(Canvas(overlay), Rect(0, 0, width, height), Presentation.SELECTION, checkActive, sampler)
            return overlay
        } catch (failure: Throwable) {
            overlay.recycle()
            throw failure
        }
    }

    /** The artboard-space mask plane is drawn independently of composition opacity or layer pixels. */
    fun groupMaskPreview(
        mask: ProGroupMask, width: Int, height: Int, overlay: Boolean, checkActive: () -> Unit
    ): Bitmap {
        val sampler = requireNotNull(mask.samplerFor(mask.groupId, ProPixelSize(width, height), checkActive))
        return maskPreview(width, height, overlay, checkActive, sampler::fill)
    }

    fun linkedMaskPreview(
        layer: ProLayer, width: Int, height: Int, overlay: Boolean, checkActive: () -> Unit
    ): Bitmap {
        val mask = requireNotNull(layer.compoundMask)
        val projection = requireNotNull(mask.projectionFor(layer, width, height))
        return maskPreview(width, height, overlay, checkActive, mask.selection.coverageSampler(projection))
    }

    private fun maskPreview(
        width: Int, height: Int, overlay: Boolean, checkActive: () -> Unit,
        fill: (ProSelectionTile, ByteArray, () -> Unit) -> Unit
    ): Bitmap {
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val view = if (overlay) Presentation.MASK_OVERLAY else Presentation.MASK_ONLY
            draw(Canvas(result), Rect(0, 0, width, height), view, checkActive, fill)
            return result
        } catch (failure: Throwable) {
            result.recycle()
            throw failure
        }
    }

    private fun draw(
        canvas: Canvas, bounds: Rect, view: Presentation, cancel: (() -> Unit)?,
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
            blendMode = if (view == Presentation.APPLY) BlendMode.DST_IN else BlendMode.SRC_OVER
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
                        argb[index] = when (view) {
                            Presentation.APPLY -> {
                                visible = visible || alpha != 255
                                (alpha shl 24) or 0x00ffffff
                            }
                            Presentation.SELECTION -> {
                                visible = visible || alpha != 0
                                ((alpha * 78 / 255) shl 24) or 0x0096e5c2
                            }
                            Presentation.MASK_ONLY -> {
                                visible = true
                                0xff000000.toInt() or (alpha shl 16) or (alpha shl 8) or alpha
                            }
                            Presentation.MASK_OVERLAY -> {
                                visible = visible || alpha != 255
                                (((255 - alpha) * 140 / 255) shl 24) or 0x00fc393e
                            }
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

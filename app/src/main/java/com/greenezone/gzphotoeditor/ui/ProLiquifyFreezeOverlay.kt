package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLiquifyFrozenMesh
import com.greenezone.gzphotoeditor.editor.ProPaintedMaskProjection

/** Displays the same region weights that hold mesh nodes during subsequent deformation. */
internal object ProLiquifyFreezeOverlay {
    private const val FREEZE_TINT = 0x9935BFFD.toInt()

    fun bitmap(mesh: ProLiquifyFrozenMesh): Bitmap {
        val samples = mesh.copyCoverage()
        val colors = IntArray(samples.size) { if (samples[it] == 0.toByte()) 0 else FREEZE_TINT }
        return Bitmap.createBitmap(colors, mesh.columns, mesh.rows, Bitmap.Config.ARGB_8888)
    }

    fun draw(
        canvas: Canvas, layer: ProLayer, width: Int, height: Int, overlay: Bitmap, paint: Paint
    ) {
        val size = layer.sourceSize ?: return
        val sourceWidth = size.width.toFloat()
        val sourceHeight = size.height.toFloat()
        // Align the centers of the overlay bitmap's samples to the native mesh nodes.
        val halfCellX = sourceWidth / (2 * (overlay.width - 1))
        val halfCellY = sourceHeight / (2 * (overlay.height - 1))
        val projection = ProPaintedMaskProjection(layer, width, height)
        val saved = projection.enterSourceSpace(canvas)
        try {
            canvas.clipRect(0f, 0f, sourceWidth, sourceHeight)
            canvas.drawBitmap(overlay, null, RectF(-halfCellX, -halfCellY,
                sourceWidth + halfCellX, sourceHeight + halfCellY), paint)
        } finally { canvas.restoreToCount(saved) }
    }
}

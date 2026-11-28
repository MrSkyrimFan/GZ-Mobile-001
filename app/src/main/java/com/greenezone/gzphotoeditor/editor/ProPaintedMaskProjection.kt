package com.greenezone.gzphotoeditor.editor

import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor

/** Links the source-space mask recipe to the same cropped image and layer pose that are drawn. */
internal class ProPaintedMaskProjection(
    layer: ProLayer, canvasWidth: Int, canvasHeight: Int
) {
    private val source = requireNotNull(layer.sourceSize)
    private val edited = PhotoGeometryPlan(source.width, source.height, PhotoGeometry.from(layer.edits))
    private val sourceX: DoubleArray
    private val sourceY: DoubleArray
    private val toEdited = Matrix()
    private val extent: Rect

    init {
        require(layer.kind == ProLayerKind.IMAGE)
        val frame = ProMath.bounds(layer, canvasWidth, canvasHeight)
        val editedToCanvas = Matrix().apply {
            setScale((frame.right - frame.left) / edited.width, (frame.bottom - frame.top) / edited.height)
            postTranslate(frame.left, frame.top)
            postRotate(layer.rotationDegrees, layer.x * canvasWidth, layer.y * canvasHeight)
        }
        check(editedToCanvas.invert(toEdited))
        val neutral = PhotoGeometryPlan(source.width, source.height, PhotoGeometry.from(EditDocument()))
        val sourceToCanvas = Matrix(edited.projectFrom(neutral).fromAuthoring).apply {
            postConcat(editedToCanvas)
        }
        val inverse = Matrix()
        check(sourceToCanvas.invert(inverse))
        val values = FloatArray(9).also(inverse::getValues)
        sourceX = doubleArrayOf(
            values[Matrix.MSCALE_X].toDouble() / source.width,
            values[Matrix.MSKEW_X].toDouble() / source.width,
            values[Matrix.MTRANS_X].toDouble() / source.width
        )
        sourceY = doubleArrayOf(
            values[Matrix.MSKEW_Y].toDouble() / source.height,
            values[Matrix.MSCALE_Y].toDouble() / source.height,
            values[Matrix.MTRANS_Y].toDouble() / source.height
        )
        val projected = RectF(0f, 0f, edited.width.toFloat(), edited.height.toFloat())
        editedToCanvas.mapRect(projected)
        extent = Rect(
            floor(projected.left).toInt(), floor(projected.top).toInt(),
            ceil(projected.right).toInt(), ceil(projected.bottom).toInt()
        ).apply { if (!intersect(0, 0, canvasWidth, canvasHeight)) setEmpty() }
    }

    fun canvasBounds(): Rect = Rect(extent)

    fun pointAt(canvasX: Float, canvasY: Float): ProMaskPoint? {
        if (!canvasX.isFinite() || !canvasY.isFinite()) return null
        val image = floatArrayOf(canvasX, canvasY).also { toEdited.mapPoints(it) }
        if (image[0] !in 0f..edited.width.toFloat() || image[1] !in 0f..edited.height.toFloat()) return null
        val x = map(sourceX, canvasX.toDouble(), canvasY.toDouble())
        val y = map(sourceY, canvasX.toDouble(), canvasY.toDouble())
        return if (x in 0.0..1.0 && y in 0.0..1.0) ProMaskPoint(x.toFloat(), y.toFloat()) else null
    }

    fun region(left: Int, top: Int, width: Int, height: Int): ProMaskRegion {
        val firstX = left + .5
        val firstY = top + .5
        return ProMaskRegion(
            width = width,
            height = height,
            firstX = map(sourceX, firstX, firstY),
            firstY = map(sourceY, firstX, firstY),
            columnX = sourceX[0],
            columnY = sourceY[0],
            rowX = sourceX[1],
            rowY = sourceY[1]
        )
    }

    private fun map(axis: DoubleArray, x: Double, y: Double): Double =
        axis[0] * x + axis[1] * y + axis[2]
}

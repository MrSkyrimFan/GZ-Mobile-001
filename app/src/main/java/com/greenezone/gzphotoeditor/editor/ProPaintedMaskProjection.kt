package com.greenezone.gzphotoeditor.editor

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor

/** Links the source-space mask recipe to the same cropped image and layer pose that are drawn. */
internal class ProPaintedMaskProjection(
    private val layer: ProLayer,
    private val canvasWidth: Int,
    private val canvasHeight: Int,
    decodedSize: ProPixelSize = requireNotNull(layer.sourceSize),
    private val attachedPose: ProMaskArtboardPose? = null
) {
    private val edited = PhotoGeometryPlan(decodedSize.width, decodedSize.height, PhotoGeometry.from(layer.edits))
    private val sourceX: DoubleArray
    private val sourceY: DoubleArray
    private val toEdited = Matrix()
    private val sourceToCanvas: Matrix
    private val extent: Rect
    private val clip: Path

    init {
        require(layer.kind == ProLayerKind.IMAGE)
        val frame = attachedPose?.bounds(layer.aspect, canvasWidth, canvasHeight)
            ?: ProMath.bounds(layer, canvasWidth, canvasHeight)
        val precision = layer.advancedPrecision?.takeIf { attachedPose == null }?.let {
            requireNotNull(ProLayerPrecision.projection(layer, canvasWidth, canvasHeight))
        }
        val editedToCanvas = if (precision != null) ProLayerPrecision.androidMatrix(
            precision.localToArtboard, edited.width.toDouble(), edited.height.toDouble()
        ) else Matrix().apply {
            setScale((frame.right - frame.left) / edited.width, (frame.bottom - frame.top) / edited.height)
            postTranslate(frame.left, frame.top)
            postRotate(attachedPose?.rotationDegrees ?: layer.rotationDegrees,
                (attachedPose?.x ?: layer.x) * canvasWidth, (attachedPose?.y ?: layer.y) * canvasHeight)
        }
        check(editedToCanvas.invert(toEdited))
        val neutral = PhotoGeometryPlan(decodedSize.width, decodedSize.height, PhotoGeometry.from(EditDocument()))
        sourceToCanvas = Matrix(edited.projectFrom(neutral).fromAuthoring).apply {
            postConcat(editedToCanvas)
        }
        val inverse = Matrix()
        check(sourceToCanvas.invert(inverse))
        val values = FloatArray(9).also(inverse::getValues)
        sourceX = doubleArrayOf(
            values[Matrix.MSCALE_X].toDouble() / decodedSize.width,
            values[Matrix.MSKEW_X].toDouble() / decodedSize.width,
            values[Matrix.MTRANS_X].toDouble() / decodedSize.width
        )
        sourceY = doubleArrayOf(
            values[Matrix.MSKEW_Y].toDouble() / decodedSize.height,
            values[Matrix.MSCALE_Y].toDouble() / decodedSize.height,
            values[Matrix.MTRANS_Y].toDouble() / decodedSize.height
        )
        val projected = RectF(0f, 0f, edited.width.toFloat(), edited.height.toFloat())
        clip = Path().apply {
            addRect(projected, Path.Direction.CW)
            transform(editedToCanvas)
        }
        editedToCanvas.mapRect(projected)
        extent = Rect(
            floor(projected.left).toInt(), floor(projected.top).toInt(),
            ceil(projected.right).toInt(), ceil(projected.bottom).toInt()
        ).apply { if (!intersect(0, 0, canvasWidth, canvasHeight)) setEmpty() }
    }

    fun linkedSelectionSampler(mask: ProCompoundMask): (ProSelectionTile, ByteArray, () -> Unit) -> Unit {
        val basis = requireNotNull(mask.projectionFor(layer, canvasWidth, canvasHeight, attachedPose)) {
            "The painted selection no longer matches its layer."
        }
        return mask.selection.coverageSampler(basis)
    }

    fun canvasBounds(): Rect = Rect(extent)

    fun clipToImage(canvas: Canvas) { canvas.clipPath(clip) }

    fun enterSourceSpace(canvas: Canvas): Int {
        val saved = canvas.save()
        clipToImage(canvas)
        canvas.concat(sourceToCanvas)
        return saved
    }

    fun pointAt(canvasX: Float, canvasY: Float): ProMaskPoint? {
        if (!canvasX.isFinite() || !canvasY.isFinite()) return null
        val image = floatArrayOf(canvasX, canvasY).also { toEdited.mapPoints(it) }
        if (image[0] !in 0f..edited.width.toFloat() || image[1] !in 0f..edited.height.toFloat()) return null
        val x = map(sourceX, canvasX.toDouble(), canvasY.toDouble())
        val y = map(sourceY, canvasX.toDouble(), canvasY.toDouble())
        return if (x in 0.0..1.0 && y in 0.0..1.0) ProMaskPoint(x.toFloat(), y.toFloat()) else null
    }

    fun region(left: Int, top: Int, width: Int, height: Int): ProMaskRegion {
        return ProMaskRegion(
            width = width,
            height = height,
            firstX = map(sourceX, .5, .5),
            firstY = map(sourceY, .5, .5),
            columnX = sourceX[0],
            columnY = sourceY[0],
            rowX = sourceX[1],
            rowY = sourceY[1],
            columnOffset = left,
            rowOffset = top
        )
    }

    private fun map(axis: DoubleArray, x: Double, y: Double): Double =
        axis[0] * x + axis[1] * y + axis[2]
}

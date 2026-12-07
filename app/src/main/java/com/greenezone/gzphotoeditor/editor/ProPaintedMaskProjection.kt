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
    private val attachedPose: ProMaskArtboardPose? = null,
    fixedPerspective: ProPrecisionTransform? = null
) {
    private val edited = PhotoGeometryPlan(decodedSize.width, decodedSize.height, PhotoGeometry.from(layer.edits))
    private val sourceX: DoubleArray
    private val sourceY: DoubleArray
    private val toEdited = Matrix()
    private val toSource: ProProjectiveMap?
    private val sourceToCanvas: Matrix
    private val extent: Rect
    private val clip: Path

    init {
        require(layer.kind == ProLayerKind.IMAGE)
        val precision = when {
            fixedPerspective != null -> {
                val pose = requireNotNull(attachedPose)
                requireNotNull(pose.projection(layer.aspect, canvasWidth, canvasHeight, fixedPerspective))
            }
            attachedPose == null && layer.advancedPrecision != null ->
                requireNotNull(ProLayerPrecision.projection(layer, canvasWidth, canvasHeight))
            else -> null
        }
        val editedToCanvas = if (precision != null) ProLayerPrecision.androidMatrix(
            precision.localToArtboard, edited.width.toDouble(), edited.height.toDouble()
        ) else Matrix().apply {
            val frame = attachedPose?.bounds(layer.aspect, canvasWidth, canvasHeight)
                ?: ProMath.bounds(layer, canvasWidth, canvasHeight)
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
        toSource = if (precision != null && (fixedPerspective != null || layer.hasPhotoPerspective)) {
            checkNotNull(ProProjectiveMap.projective(doubleArrayOf(
                sourceX[0], sourceX[1], sourceX[2], sourceY[0], sourceY[1], sourceY[2],
                values[Matrix.MPERSP_0].toDouble(), values[Matrix.MPERSP_1].toDouble(),
                values[Matrix.MPERSP_2].toDouble()
            )))
        } else null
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
        val source = toSource?.let {
            it.map(ProGeometryPoint(canvasX.toDouble(), canvasY.toDouble())) ?: return null
        }
        val x = source?.x ?: map(sourceX, canvasX.toDouble(), canvasY.toDouble())
        val y = source?.y ?: map(sourceY, canvasX.toDouble(), canvasY.toDouble())
        return if (x in 0.0..1.0 && y in 0.0..1.0) ProMaskPoint(x.toFloat(), y.toFloat()) else null
    }

    fun region(left: Int, top: Int, width: Int, height: Int): ProMaskRegion =
        sampledRegion(left, top, width, height, 1.0, 1.0)

    fun regionOnGrid(left: Int, top: Int, width: Int, height: Int, grid: ProPixelSize): ProMaskRegion =
        sampledRegion(left, top, width, height, canvasWidth.toDouble() / grid.width, canvasHeight.toDouble() / grid.height)

    private fun sampledRegion(
        left: Int, top: Int, width: Int, height: Int, stepX: Double, stepY: Double
    ): ProMaskRegion {
        return ProMaskRegion(
            width = width,
            height = height,
            firstX = map(sourceX, stepX / 2, stepY / 2),
            firstY = map(sourceY, stepX / 2, stepY / 2),
            columnX = sourceX[0] * stepX,
            columnY = sourceY[0] * stepX,
            rowX = sourceX[1] * stepY,
            rowY = sourceY[1] * stepY,
            columnOffset = left,
            rowOffset = top,
            projective = toSource?.let {
                checkNotNull(it.after(checkNotNull(ProProjectiveMap.affine(stepX, 0.0, stepX / 2,
                    0.0, stepY, stepY / 2))))
            }
        )
    }

    /** Clips destination pixel centers to this projection's cropped aperture. */
    fun clipCoverageToImage(
        region: ProMaskRegion, sampleSize: ProPixelSize, coverage: IntArray, checkActive: () -> Unit
    ) {
        require(coverage.size >= region.size)
        val stepX = canvasWidth.toDouble() / sampleSize.width
        val stepY = canvasHeight.toDouble() / sampleSize.height
        val points = FloatArray(region.width * 2)
        for (row in 0 until region.height) {
            checkActive()
            val y = ((region.rowOffset + row + .5) * stepY).toFloat()
            for (column in 0 until region.width) {
                points[column * 2] = ((region.columnOffset + column + .5) * stepX).toFloat()
                points[column * 2 + 1] = y
            }
            toEdited.mapPoints(points)
            for (column in 0 until region.width) {
                val u = points[column * 2]
                val v = points[column * 2 + 1]
                if (!(u >= 0f && u < edited.width && v >= 0f && v < edited.height)) {
                    coverage[row * region.width + column] = 0
                }
            }
        }
    }

    private fun map(axis: DoubleArray, x: Double, y: Double): Double =
        axis[0] * x + axis[1] * y + axis[2]
}

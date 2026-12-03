package com.greenezone.gzphotoeditor.editor

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import kotlin.math.abs

/** Builds Android cubic outlines in reference pixels, then draws through one layer projection. */
internal object ProCubicPathRaster {
    private const val MIN_RELATIVE_DIVISOR = .001
    private const val MAX_ARTBOARD_COORDINATE = 1_000_000.0
    private const val MAX_FLOAT_DRIFT_PX = .125

    /**
     * The projection maps normalized local coordinates into caller artboard pixels.
     * Returns false for unsupported geometry before writing the canvas. Cancellation
     * during preparation also leaves the canvas untouched. The caller owns isolation
     * for layer opacity, masks and blend modes.
     */
    fun draw(
        canvas: Canvas,
        vector: ProCubicPath,
        localToArtboard: ProProjectiveMap,
        checkActive: () -> Unit = {}
    ): Boolean {
        checkActive()
        val closed = vector.contours.any { it.closed }
        val fillColor = vector.style.fillArgb?.takeIf { (it ushr 24) != 0 && closed }
        val gradient = vector.style.gradientFill?.takeIf {
            closed && ((it.startArgb or it.endArgb) ushr 24) != 0
        }
        val stroke = vector.style.stroke?.takeIf { (it.argb ushr 24) != 0 }
        if (fillColor == null && gradient == null && stroke == null) return true

        val matrix = platformMatrix(vector, localToArtboard, stroke) ?: return false
        val booleanOutline = vector.booleanOperation?.let {
            buildBooleanOutline(vector, it, checkActive) ?: return false
        }
        // An empty successful operation keeps both editable contours but paints no fill or stroke.
        if (booleanOutline?.isEmpty == true) return true
        val fillPath = if (fillColor == null && gradient == null) null else booleanOutline ?: Path().apply {
            fillType = vector.style.fillRule.platformFillType
        }
        val strokePath = if (stroke == null) null else booleanOutline ?: Path()
        if (booleanOutline == null) {
            for (contour in vector.contours) {
                if (strokePath == null && !contour.closed) continue
                checkActive()
                val outline = buildOutline(contour, vector.referenceSize, checkActive)
                if (contour.closed) fillPath?.addPath(outline)
                strokePath?.addPath(outline)
            }
        }

        val fillPaint = fillColor?.let { color ->
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
            }
        }
        val strokePaint = stroke?.let(::strokePaint)
        checkActive()
        val saved = canvas.save()
        try {
            canvas.concat(matrix)
            if (fillPath != null && gradient != null) {
                val bounds = RectF()
                fillPath.computeBounds(bounds, true)
                if (!bounds.isEmpty) ProBackdropGradientRaster.withLocalRamp(gradient,
                    bounds.centerX(), bounds.centerY(), bounds.width() / 2f, bounds.height() / 2f) {
                    canvas.drawPath(fillPath, it)
                }
            } else if (fillPath != null && fillPaint != null) {
                canvas.drawPath(fillPath, fillPaint)
            }
            if (strokePath != null && strokePaint != null) canvas.drawPath(strokePath, strokePaint)
        } finally {
            canvas.restoreToCount(saved)
        }
        return true
    }

    fun canBuildOutline(vector: ProCubicPath, checkActive: () -> Unit = {}): Boolean = vector.booleanOperation?.let {
        buildBooleanOutline(vector, it, checkActive) != null
    } ?: true

    private val ProVectorFillRule.platformFillType: Path.FillType
        get() = when (this) {
            ProVectorFillRule.NONZERO -> Path.FillType.WINDING
            ProVectorFillRule.EVEN_ODD -> Path.FillType.EVEN_ODD
        }

    private fun buildBooleanOutline(
        vector: ProCubicPath,
        operation: ProCubicBoolean,
        checkActive: () -> Unit
    ): Path? {
        fun outline(id: String) = buildOutline(vector.contours.first { it.id == id }, vector.referenceSize, checkActive)
            .apply { fillType = vector.style.fillRule.platformFillType }
        val first = outline(operation.firstContourId)
        val second = outline(operation.secondContourId)
        checkActive()
        val operator = when (operation.kind) {
            ProCubicBooleanKind.DIFFERENCE -> Path.Op.DIFFERENCE
            ProCubicBooleanKind.UNION -> Path.Op.UNION
            ProCubicBooleanKind.INTERSECT -> Path.Op.INTERSECT
            ProCubicBooleanKind.XOR -> Path.Op.XOR
        }
        val result = Path()
        if (!result.op(first, second, operator)) return null
        for (contour in vector.contours) {
            if (contour.id == operation.firstContourId || contour.id == operation.secondContourId) continue
            checkActive()
            if (!result.op(outline(contour.id), operator)) return null
        }
        val dash = vector.style.stroke?.dash
        if (dash != null && !result.isEmpty) {
            // An operation can produce more contours than its operands. Each restarts the dash pattern.
            val measure = PathMeasure(result, false)
            var contourCount = 0
            do {
                checkActive()
                contourCount++
                if (!dash.fitsPieceBudget(vector.controlLengthPx, contourCount)) return null
            } while (measure.nextContour())
        }
        return result
    }

    private fun buildOutline(
        contour: ProCubicContour,
        size: ProPixelSize,
        checkActive: () -> Unit
    ): Path {
        val first = contour.nodes.first().anchor
        val path = Path().apply { moveTo((first.x * size.width).toFloat(), (first.y * size.height).toFloat()) }
        for (segment in contour.segments) {
            checkActive()
            val x = (segment.end.x * size.width).toFloat()
            val y = (segment.end.y * size.height).toFloat()
            if (segment.firstControl == segment.start && segment.secondControl == segment.end) {
                path.lineTo(x, y)
            } else {
                path.cubicTo(
                    (segment.firstControl.x * size.width).toFloat(), (segment.firstControl.y * size.height).toFloat(),
                    (segment.secondControl.x * size.width).toFloat(), (segment.secondControl.y * size.height).toFloat(),
                    x, y
                )
            }
        }
        if (contour.closed) path.close()
        return path
    }

    private fun strokePaint(stroke: ProVectorStroke): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = stroke.argb
        style = Paint.Style.STROKE
        strokeWidth = stroke.widthPx.toFloat()
        strokeCap = when (stroke.cap) {
            ProVectorCap.BUTT -> Paint.Cap.BUTT
            ProVectorCap.ROUND -> Paint.Cap.ROUND
            ProVectorCap.SQUARE -> Paint.Cap.SQUARE
        }
        strokeJoin = when (stroke.join) {
            ProVectorJoin.MITER -> Paint.Join.MITER
            ProVectorJoin.ROUND -> Paint.Join.ROUND
            ProVectorJoin.BEVEL -> Paint.Join.BEVEL
        }
        strokeMiter = stroke.miterLimit.toFloat()
        pathEffect = stroke.dash?.let { dash ->
            DashPathEffect(FloatArray(dash.intervalsPx.size) { dash.intervalsPx[it].toFloat() },
                dash.phasePx.toFloat())
        }
    }

    private fun platformMatrix(
        vector: ProCubicPath,
        localToArtboard: ProProjectiveMap,
        stroke: ProVectorStroke?
    ): Matrix? {
        val box = if (stroke != null) vector.controlBounds else {
            val points = vector.contours.asSequence().filter { it.closed }.flatMap { it.segments.asSequence() }
                .flatMap { sequenceOf(it.start, it.firstControl, it.secondControl, it.end) }.toList()
            ProGeometryBounds(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
        }
        val width = vector.referenceSize.width.toDouble()
        val height = vector.referenceSize.height.toDouble()
        // The cubic lies inside its control hull. Expand for the maximum extent of a
        // cap, join or miter before testing the projective divisor on the resulting box.
        val pad = stroke?.projectionPaddingPx ?: 0.0
        val left = box.left - pad / width
        val right = box.right + pad / width
        val top = box.top - pad / height
        val bottom = box.bottom + pad / height
        val corners = listOf(
            ProGeometryPoint(left, top), ProGeometryPoint(right, top),
            ProGeometryPoint(right, bottom), ProGeometryPoint(left, bottom)
        )
        val matrix = localToArtboard.matrixValues()
        val divisors = corners.map { matrix[6] * it.x + matrix[7] * it.y + matrix[8] }
        if (divisors.any { it <= 0.0 } && divisors.any { it >= 0.0 }) return null
        if (divisors.minOf { abs(it) } < divisors.maxOf { abs(it) } * MIN_RELATIVE_DIVISOR) return null
        val outputs = corners.map { normalized ->
            val projected = localToArtboard.map(normalized) ?: return null
            if (abs(projected.x) > MAX_ARTBOARD_COORDINATE || abs(projected.y) > MAX_ARTBOARD_COORDINATE) return null
            projected
        }

        // A reference-pixel input needs to be normalized before the supplied projection.
        if (divisors.first() < 0.0) {
            for (index in matrix.indices) matrix[index] = -matrix[index]
        }
        for (row in 0..2) {
            matrix[row * 3] /= width
            matrix[row * 3 + 1] /= height
        }
        val android = Matrix().apply { setValues(FloatArray(matrix.size) { matrix[it].toFloat() }) }
        if (!android.invert(Matrix())) return null
        val nativeCorners = FloatArray(corners.size * 2)
        for ((index, corner) in corners.withIndex()) {
            nativeCorners[index * 2] = (corner.x * width).toFloat()
            nativeCorners[index * 2 + 1] = (corner.y * height).toFloat()
        }
        android.mapPoints(nativeCorners)
        for ((index, projected) in outputs.withIndex()) {
            val x = nativeCorners[index * 2]
            val y = nativeCorners[index * 2 + 1]
            if (!x.isFinite() || !y.isFinite() ||
                abs(x - projected.x) > MAX_FLOAT_DRIFT_PX || abs(y - projected.y) > MAX_FLOAT_DRIFT_PX) return null
        }
        return android
    }
}

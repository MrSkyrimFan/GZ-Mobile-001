package com.greenezone.gzphotoeditor.editor

import android.graphics.Matrix
import kotlin.math.min

internal val ProPrecisionTransform.hasPerspective: Boolean
    get() = perspectiveX != 0.0 || perspectiveY != 0.0

internal val ProVectorStroke.projectionPaddingPx: Double
    get() = widthPx * if (join == ProVectorJoin.MITER) miterLimit else 1.0

/** Shared precision pose for the rendered layer, its editable guides and its local masks. */
internal object ProLayerPrecision {
    val neutral = ProPrecisionTransform()
    const val MAX_SKEW = .75
    const val MAX_VECTOR_PERSPECTIVE = .25
    private const val MIN_VECTOR_DIVISOR = .25

    fun valid(pose: ProPrecisionTransform, allowPerspective: Boolean = false): Boolean =
        pose.scaleX in ProPrecisionProjection.MIN_AXIS_FACTOR..ProPrecisionProjection.MAX_AXIS_FACTOR &&
            pose.scaleY in ProPrecisionProjection.MIN_AXIS_FACTOR..ProPrecisionProjection.MAX_AXIS_FACTOR &&
            pose.skewX in -MAX_SKEW..MAX_SKEW && pose.skewY in -MAX_SKEW..MAX_SKEW &&
            pose.pivotX in 0.0..1.0 && pose.pivotY in 0.0..1.0 &&
            if (allowPerspective) pose.perspectiveX in -MAX_VECTOR_PERSPECTIVE..MAX_VECTOR_PERSPECTIVE &&
                pose.perspectiveY in -MAX_VECTOR_PERSPECTIVE..MAX_VECTOR_PERSPECTIVE
            else !pose.hasPerspective

    fun supports(layer: ProLayer): Boolean =
        layer.layerId?.let(ProMath::validId) == true && when (layer.kind) {
            ProLayerKind.IMAGE -> layer.sourceSize != null && layer.sourcePlacement?.valid() == true
            ProLayerKind.SHAPE -> layer.cubicPath != null
            else -> false
        }

    fun supportsVectorPerspective(layer: ProLayer): Boolean =
        layer.kind == ProLayerKind.SHAPE && layer.cubicPath != null && layer.mask == null &&
            layer.compoundMask == null && layer.paintedMask == null && supports(layer)

    fun accepts(layer: ProLayer, pose: ProPrecisionTransform): Boolean {
        if (!valid(pose, allowPerspective = supportsVectorPerspective(layer))) return false
        if (!pose.hasPerspective) return true
        val path = layer.cubicPath ?: return false
        val bounds = path.controlBounds
        val padding = path.style.stroke?.projectionPaddingPx ?: 0.0
        val dx = padding / path.referenceSize.width
        val dy = padding / path.referenceSize.height
        val x = if (pose.perspectiveX >= 0.0) bounds.left - dx else bounds.right + dx
        val y = if (pose.perspectiveY >= 0.0) bounds.top - dy else bounds.bottom + dy
        // The denominator is affine in local coordinates, so its minimum is at this envelope corner.
        val divisor = 1.0 + pose.perspectiveX * (x - pose.pivotX) + pose.perspectiveY * (y - pose.pivotY)
        return divisor >= MIN_VECTOR_DIVISOR
    }

    fun canonical(pose: ProPrecisionTransform, allowPerspective: Boolean = false): ProPrecisionTransform? {
        require(valid(pose, allowPerspective))
        val normalized = pose.copy(skewX = pose.skewX + 0.0, skewY = pose.skewY + 0.0,
            pivotX = pose.pivotX + 0.0, pivotY = pose.pivotY + 0.0,
            perspectiveX = pose.perspectiveX + 0.0, perspectiveY = pose.perspectiveY + 0.0)
        return normalized.takeIf { it != neutral }
    }

    fun validLayer(layer: ProLayer): Boolean =
        layer.advancedPrecision?.let { supports(layer) && accepts(layer, it) && canonical(it, it.hasPerspective) == it } != false

    fun projection(layer: ProLayer, width: Int, height: Int): ProPrecisionProjection? {
        val pose = layer.advancedPrecision ?: return null
        val frame = when (layer.kind) {
            ProLayerKind.IMAGE -> imageFrame(layer, width, height)
            ProLayerKind.SHAPE -> layer.cubicFrame(width, height)
            else -> null
        } ?: return null
        return ProPrecisionProjection.create(frame, pose)
    }

    fun imageFrame(layer: ProLayer, width: Int, height: Int): ProPrecisionFrame? {
        if (layer.kind != ProLayerKind.IMAGE || width <= 0 || height <= 0) return null
        val bounds = ProMath.bounds(layer, width, height)
        return ProPrecisionFrame(ProGeometryPoint((layer.x * width).toDouble(), (layer.y * height).toDouble()),
            (bounds.right - bounds.left).toDouble(), (bounds.bottom - bounds.top).toDouble(),
            layer.rotationDegrees.toDouble())
    }

    /** Points in the input bitmap are normalized before applying the common affine projection. */
    fun androidMatrix(map: ProProjectiveMap, inputWidth: Double = 1.0, inputHeight: Double = 1.0): Matrix {
        val values = map.matrixValues()
        return Matrix().apply {
            setValues(floatArrayOf(
                (values[0] / inputWidth).toFloat(), (values[1] / inputHeight).toFloat(), values[2].toFloat(),
                (values[3] / inputWidth).toFloat(), (values[4] / inputHeight).toFloat(), values[5].toFloat(),
                (values[6] / inputWidth).toFloat(), (values[7] / inputHeight).toFloat(), values[8].toFloat()
            ))
        }
    }

    /** The mask was authored in its original artboard frame. Move through source-local coordinates. */
    fun analyticMaskMatrix(anchor: ProMaskAnchor, layer: ProLayer, width: Int, height: Int): Matrix {
        val refWidth = height * anchor.canvasAspect
        val imageWidth = min(refWidth, height * anchor.imageAspect) * anchor.scale
        val reference = ProPrecisionFrame(
            ProGeometryPoint((anchor.x * refWidth).toDouble(), (anchor.y * height).toDouble()),
            imageWidth.toDouble(), (imageWidth / anchor.imageAspect).toDouble(), anchor.rotation.toDouble()
        )
        val authored = requireNotNull(ProPrecisionProjection.create(reference, anchor.precision ?: neutral))
        val current = requireNotNull(ProPrecisionProjection.create(
            requireNotNull(imageFrame(layer, width, height)), layer.advancedPrecision ?: neutral
        ))
        val input = requireNotNull(ProProjectiveMap.affine(refWidth.toDouble() / width, 0.0, 0.0, 0.0, 1.0, 0.0))
        val chain = requireNotNull(current.localToArtboard.after(authored.artboardToLocal))
        return androidMatrix(requireNotNull(chain.after(input)))
    }
}

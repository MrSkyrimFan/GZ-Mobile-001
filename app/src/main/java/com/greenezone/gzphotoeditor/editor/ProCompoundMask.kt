package com.greenezone.gzphotoeditor.editor

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The origin and two ordered axes of a forward affine map. Values are stored as doubles so
 * authored bounds can be replayed at native output resolution without baking the preview raster.
 */
class ProCompoundMaskAffine(
    originX: Double,
    originY: Double,
    xAxisX: Double,
    xAxisY: Double,
    yAxisX: Double,
    yAxisY: Double
) {
    // JSON numeric readers may normalize -0. Keep one exact representation of a zero coefficient.
    val originX = canonicalZero(originX)
    val originY = canonicalZero(originY)
    val xAxisX = canonicalZero(xAxisX)
    val xAxisY = canonicalZero(xAxisY)
    val yAxisX = canonicalZero(yAxisX)
    val yAxisY = canonicalZero(yAxisY)

    private val determinant = xAxisX * yAxisY - xAxisY * yAxisX

    init {
        require(listOf(originX, originY, xAxisX, xAxisY, yAxisX, yAxisY)
            .all { abs(it) <= ProSelectionProjection.MAX_AFFINE_MAGNITUDE })
        require(determinant != 0.0)
    }

    internal fun inverse(): ProCompoundMaskAffine {
        val inverseXx = yAxisY / determinant
        val inverseXy = -xAxisY / determinant
        val inverseYx = -yAxisX / determinant
        val inverseYy = xAxisX / determinant
        return ProCompoundMaskAffine(
            -inverseXx * originX - inverseYx * originY, -inverseXy * originX - inverseYy * originY,
            inverseXx, inverseXy, inverseYx, inverseYy
        )
    }

    /** Apply the supplied inner map first, then this map. */
    internal fun after(inner: ProCompoundMaskAffine): ProCompoundMaskAffine = ProCompoundMaskAffine(
        originX + xAxisX * inner.originX + yAxisX * inner.originY,
        originY + xAxisY * inner.originX + yAxisY * inner.originY,
        xAxisX * inner.xAxisX + yAxisX * inner.xAxisY,
        xAxisY * inner.xAxisX + yAxisY * inner.xAxisY,
        xAxisX * inner.yAxisX + yAxisX * inner.yAxisY,
        xAxisY * inner.yAxisX + yAxisY * inner.yAxisY
    )

    internal fun projection() = ProSelectionProjection(originX, originY, xAxisX, xAxisY, yAxisX, yAxisY)

    override fun equals(other: Any?): Boolean = other is ProCompoundMaskAffine &&
        originX == other.originX && originY == other.originY &&
        xAxisX == other.xAxisX && xAxisY == other.xAxisY &&
        yAxisX == other.yAxisX && yAxisY == other.yAxisY

    override fun hashCode(): Int {
        var result = originX.hashCode()
        result = 31 * result + originY.hashCode()
        result = 31 * result + xAxisX.hashCode()
        result = 31 * result + xAxisY.hashCode()
        result = 31 * result + yAxisX.hashCode()
        return 31 * result + yAxisY.hashCode()
    }
}

private fun canonicalZero(value: Double): Double = if (value == 0.0) 0.0 else value

/**
 * Version 1 links the authored normalized artboard to the layer's normalized unrotated frame.
 * That frame uses the fitted oriented source for images and the rendered shape dimensions for
 * shapes. Authored selections may extend outside the frame. Source placement belongs to a photo
 * import, while the stable layer ID survives named saves and workspace reopen.
 */
data class ProCompoundMaskAttachment(
    val layerId: String,
    val layerKind: ProLayerKind,
    val placementId: String?,
    val orientedSourceSize: ProPixelSize?,
    val authoredToLocal: ProCompoundMaskAffine,
    val version: Int = VERSION
) {
    init {
        require(version == VERSION && validLayerId(layerId))
        require(when (layerKind) {
            ProLayerKind.IMAGE -> placementId != null && placementId.length in 1..80 &&
                orientedSourceSize != null && ProMath.validSourceAspect(orientedSourceSize.aspect)
            ProLayerKind.SHAPE -> placementId == null && orientedSourceSize == null
            else -> false
        })
    }

    companion object {
        const val VERSION = 1
    }
}

/** An editable vector selection and the stable placement it follows. */
data class ProCompoundMask(
    val selection: ProCompoundSelection,
    val attachment: ProCompoundMaskAttachment
) {
    /**
     * Produce one global map shared by all output tiles. With passing layer ownership, viewport
     * zoom/pan remains the caller's artboard display transform after rendering.
     */
    internal fun projectionFor(
        layer: ProLayer, canvasWidth: Int, canvasHeight: Int, maskPose: ProMaskArtboardPose? = null
    ): ProSelectionProjection? {
        if (attachment.layerId != layer.layerId || attachment.layerKind != layer.kind ||
            attachment.placementId != layer.nativePlacementId || attachment.orientedSourceSize != layer.sourceSize)
            return null
        return try {
            val localToCanvas = layerFrame(layer, canvasWidth, canvasHeight, maskPose) ?: return null
            localToCanvas.after(attachment.authoredToLocal).projection()
        } catch (_: IllegalArgumentException) { null }
    }

    companion object {
        /**
         * Captures after pointer input has been normalized to the authored artboard. Image V1
         * uses the uncropped oriented frame. The caller retains the completed selection if the
         * selected placement cannot accept this attachment.
         */
        internal fun attach(
            selection: ProCompoundSelection, layer: ProLayer, canvasWidth: Int, canvasHeight: Int
        ): ProCompoundMask? {
            val layerId = layer.layerId?.takeIf(::validLayerId) ?: return null
            return try {
                val localToCanvas = layerFrame(layer, canvasWidth, canvasHeight) ?: return null
                val artboardToCanvas = ProCompoundMaskAffine(
                    0.0, 0.0, canvasWidth.toDouble(), 0.0, 0.0, canvasHeight.toDouble()
                )
                val basis = localToCanvas.inverse().after(artboardToCanvas)
                ProCompoundMask(selection, ProCompoundMaskAttachment(
                    layerId, layer.kind, layer.nativePlacementId, layer.sourceSize, basis
                ))
            } catch (_: IllegalArgumentException) { null }
        }
    }
}

private val stableLayerId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private fun validLayerId(id: String): Boolean =
    id != "00000000-0000-0000-0000-000000000000" && stableLayerId.matches(id)

private fun layerFrame(
    layer: ProLayer, canvasWidth: Int, canvasHeight: Int, maskPose: ProMaskArtboardPose? = null
): ProCompoundMaskAffine? {
    if (canvasWidth <= 0 || canvasHeight <= 0 ||
        layer.x !in 0f..1f || layer.y !in 0f..1f || layer.scale !in .1f..2f ||
        layer.rotationDegrees !in -180f..180f || !ProMath.validSourceAspect(layer.aspect)) return null
    if (maskPose != null && (layer.kind != ProLayerKind.IMAGE || layer.advancedPrecision != null)) return null
    if (layer.advancedPrecision != null) {
        if (layer.advancedPrecision.hasPerspective) return null
        if (layer.kind == ProLayerKind.IMAGE && !hasNeutralImageFrame(layer)) return null
        val projection = ProLayerPrecision.projection(layer, canvasWidth, canvasHeight) ?: return null
        val affine = projection.localToArtboard.matrixValues()
        return ProCompoundMaskAffine(affine[2], affine[5], affine[0], affine[3], affine[1], affine[4])
    }
    val centerX = ((maskPose?.x ?: layer.x) * canvasWidth).toDouble()
    val centerY = ((maskPose?.y ?: layer.y) * canvasHeight).toDouble()
    val angle = maskPose?.rotationDegrees ?: layer.rotationDegrees
    val (left, top, width, height) = when (layer.kind) {
        ProLayerKind.IMAGE -> {
            if (!hasNeutralImageFrame(layer)) return null
            val bounds = maskPose?.bounds(layer.aspect, canvasWidth, canvasHeight)
                ?: ProMath.bounds(layer, canvasWidth, canvasHeight)
            RelativeFrame(bounds.left.toDouble() - centerX, bounds.top.toDouble() - centerY,
                bounds.right.toDouble() - bounds.left, bounds.bottom.toDouble() - bounds.top)
        }
        ProLayerKind.SHAPE -> {
            if (layer.uri.isNotEmpty() || layer.sourceSize != null || layer.sourcePlacement != null) return null
            val cubic = layer.cubicFrame(canvasWidth, canvasHeight)
            if (cubic != null) {
                RelativeFrame(-cubic.widthPx / 2.0, -cubic.heightPx / 2.0, cubic.widthPx, cubic.heightPx)
            } else {
                val shape = layer.edits.creative.shapes.singleOrNull() ?: return null
                if (shape.width !in .018f..1f || shape.height !in .018f..1f) return null
                // Match ProRaster's outer layer scale and CreativeRaster's final unrotated extents.
                val halfWidth = ((shape.width * layer.scale).coerceIn(.018f, 1f) * canvasWidth / 2f).toDouble()
                val halfHeight = ((shape.height * layer.scale).coerceIn(.018f, 1f) * canvasHeight / 2f).toDouble()
                RelativeFrame(-halfWidth, -halfHeight, halfWidth * 2.0, halfHeight * 2.0)
            }
        }
        else -> return null
    }
    if (width <= 0.0 || height <= 0.0) return null
    val (c, s) = when (angle) {
        0f -> 1.0 to 0.0
        90f -> 0.0 to 1.0
        -90f -> 0.0 to -1.0
        180f, -180f -> -1.0 to 0.0
        else -> {
            val radians = angle * PI / 180.0
            cos(radians) to sin(radians)
        }
    }
    return ProCompoundMaskAffine(
        centerX + c * left - s * top, centerY + s * left + c * top,
        c * width, s * width, -s * height, c * height
    )
}

private data class RelativeFrame(val left: Double, val top: Double, val width: Double, val height: Double)

private fun hasNeutralImageFrame(layer: ProLayer): Boolean {
    val source = layer.sourceSize ?: return false
    if (!layer.uri.startsWith("content://") || layer.uri.length > 4096 ||
        layer.sourcePlacement?.valid() != true || source.aspect != layer.aspect) return false
    // In ProImageGeometry.bind this neutral recipe's editedSize is exactly the oriented source.
    // Matching the actual PhotoGeometry fields avoids a bitmap/Android Matrix in this adapter.
    val geometry = PhotoGeometry.from(layer.edits)
    return geometry.quarterTurns == 0 && !geometry.mirrored && !geometry.flipVertical &&
        geometry.straightenDegrees == 0f && geometry.crop == CropRatio.ORIGINAL &&
        geometry.cropFrame == null && geometry.cropCenterX in 0f..1f && geometry.cropCenterY in 0f..1f
}

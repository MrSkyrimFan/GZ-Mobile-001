package com.greenezone.gzphotoeditor.editor

import kotlin.math.cos
import kotlin.math.sin

/** Stable artboard-relative mask pose. Ordinary layer poses are a narrower subset. */
data class ProMaskArtboardPose(val x: Float, val y: Float, val scale: Float, val rotationDegrees: Float) {
    internal fun isSerializable(): Boolean =
        x in -8f..9f && y in -8f..9f && scale in .005f..40f && rotationDegrees in -180f..180f

    internal fun isPhotoPose(): Boolean =
        isSerializable() && x in 0f..1f && y in 0f..1f && scale in .1f..2f

    internal fun bounds(sourceAspect: Float, width: Int, height: Int): ProRect {
        val fittedWidth = minOf(width.toFloat(), height * sourceAspect)
        val halfWidth = fittedWidth * scale / 2f
        val halfHeight = fittedWidth / sourceAspect * scale / 2f
        val centerX = x * width
        val centerY = y * height
        return ProRect(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)
    }

    internal fun projection(
        sourceAspect: Float, width: Int, height: Int, precision: ProPrecisionTransform
    ): ProPrecisionProjection? {
        val frame = bounds(sourceAspect, width, height)
        return ProPrecisionProjection.create(
            ProPrecisionFrame(
                ProGeometryPoint((x * width).toDouble(), (y * height).toDouble()),
                (frame.right - frame.left).toDouble(), (frame.bottom - frame.top).toDouble(), rotationDegrees.toDouble()
            ),
            precision
        )
    }

    internal companion object {
        fun photo(layer: ProLayer) = ProMaskArtboardPose(layer.x, layer.y, layer.scale, layer.rotationDegrees)
    }
}

/** A fixed mask or a link that keeps the offset present at the time of relinking. */
data class ProPaintedMaskAttachment(
    val artboardAspect: Float,
    val mask: ProMaskArtboardPose,
    val linkedPhoto: ProMaskArtboardPose? = null,
    val fixedPerspective: ProPrecisionTransform? = null
) {
    init {
        require(supportsArtboardAspect(artboardAspect) && mask.isSerializable())
        require(linkedPhoto == null || linkedPhoto.isPhotoPose() && linkedPhoto != mask)
        require(fixedPerspective == null || linkedPhoto == null && mask.isPhotoPose() &&
            ProLayerPrecision.supportsFixedPaintPerspective(fixedPerspective))
    }

    val linked: Boolean get() = linkedPhoto != null

    internal fun belongsIn(layer: ProLayer, aspect: Float, allowHorizontalFlip: Boolean = false): Boolean =
        artboardAspect == aspect && supports(layer, aspect, allowHorizontalFlip, allowFixedPerspective = !linked)

    internal fun resolve(layer: ProLayer): ProMaskArtboardPose {
        val base = linkedPhoto ?: return mask
        val current = ProMaskArtboardPose.photo(layer)
        val mirrored = layer.edits.mirrored
        if (current == base && !mirrored) return mask
        val aspect = artboardAspect.toDouble()
        val scale = current.scale.toDouble() / base.scale
        val relativeX = (mask.x.toDouble() - base.x) * aspect * (if (mirrored) -1 else 1)
        val relativeY = mask.y.toDouble() - base.y
        // Reflect in the photo's axes at link time, then apply its current placement.
        val turn = current.rotationDegrees.toDouble() + (if (mirrored) base.rotationDegrees else -base.rotationDegrees)
        val radians = Math.toRadians(turn)
        val cosine = cos(radians)
        val sine = sin(radians)
        val x = current.x + scale * (relativeX * cosine - relativeY * sine) / aspect
        val y = current.y + scale * (relativeX * sine + relativeY * cosine)
        val maskAngle = if (mirrored) -mask.rotationDegrees else mask.rotationDegrees
        val angle = ((maskAngle + turn + 540) % 360 - 180).toFloat()
        return ProMaskArtboardPose(x.toFloat(), y.toFloat(), (mask.scale * scale).toFloat(), angle)
    }

    internal companion object {
        private const val MIN_ASPECT = 1f / 16f
        private const val MAX_ASPECT = 16f

        fun supportsArtboardAspect(aspect: Float): Boolean = aspect in MIN_ASPECT..MAX_ASPECT

        fun supports(
            layer: ProLayer, aspect: Float, allowHorizontalFlip: Boolean = false, allowFixedPerspective: Boolean = false
        ): Boolean {
            val size = layer.sourceSize ?: return false
            if (layer.kind != ProLayerKind.IMAGE ||
                (layer.advancedPrecision != null && !(allowFixedPerspective && layer.hasPhotoPerspective)) ||
                layer.sourcePlacement?.valid() != true || size.aspect != layer.aspect ||
                !supportsArtboardAspect(aspect)) return false
            val geometry = PhotoGeometry.from(layer.edits)
            return geometry.quarterTurns == 0 && (!geometry.mirrored || allowHorizontalFlip) && !geometry.flipVertical &&
                geometry.straightenDegrees == 0f && geometry.crop == CropRatio.ORIGINAL && geometry.cropFrame == null
        }
    }
}

internal val ProPaintedMask.isLinkedToPhoto: Boolean get() = attachment?.linked != false

internal val ProLayer.hasFrozenPaintedPerspective: Boolean get() = paintedMask?.attachment?.fixedPerspective != null

internal fun ProPaintedMask.canFreezePhotoPerspective(document: ProDocument, layer: ProLayer): Boolean =
    attachment == null && layer.paintedMask === this &&
        layer.advancedPrecision?.let(ProLayerPrecision::supportsFixedPaintPerspective) == true &&
        ProMaskArtboardPose.photo(layer).isPhotoPose() &&
        ProPaintedMaskAttachment.supports(layer, document.canvasAspectRatio, allowFixedPerspective = true) &&
        ProLayerPrecision.supportsPerspectivePaintedMask(document, layer)

internal fun ProPaintedMask.canRelinkFrozenPerspective(layer: ProLayer): Boolean =
    attachment?.let { fixed ->
        fixed.fixedPerspective != null && fixed.fixedPerspective == layer.advancedPrecision &&
            fixed.mask == ProMaskArtboardPose.photo(layer)
    } == true

internal fun ProPaintedMask.detachedOutsideAlpha(): Int = when {
    importedPixelMask != null -> importedPixelMask.outside
    subject != null || colorRange != null -> 0
    else -> 255
}


internal fun ProPaintedMask.withPhotoLink(layer: ProLayer, aspect: Float, linked: Boolean): ProPaintedMask? {
    if (linked == isLinkedToPhoto || attachment?.fixedPerspective != null ||
        !ProPaintedMaskAttachment.supports(layer, aspect)) return null
    val current = ProMaskArtboardPose.photo(layer)
    val anchor = attachment?.resolve(layer) ?: current
    if (!anchor.isSerializable()) return null
    val next = if (linked && current == anchor) null
    else ProPaintedMaskAttachment(aspect, anchor, linkedPhoto = current.takeIf { linked })
    return copy(attachment = next)
}

internal fun ProPaintedMask.withPhotoLink(document: ProDocument, layer: ProLayer, linked: Boolean): ProPaintedMask? {
    val aspect = document.canvasAspectRatio
    val fixed = attachment?.takeIf { it.fixedPerspective != null }
    if (fixed != null) {
        return if (linked && canRelinkFrozenPerspective(layer) && fixed.belongsIn(layer, aspect)) {
            copy(attachment = null)
        } else null
    }
    if (!layer.hasPhotoPerspective) return withPhotoLink(layer, aspect, linked)
    if (linked || !canFreezePhotoPerspective(document, layer)) return null
    return copy(attachment = ProPaintedMaskAttachment(
        aspect, ProMaskArtboardPose.photo(layer), fixedPerspective = requireNotNull(layer.advancedPrecision)
    ))
}

internal fun ProPaintedMask.withFixedPosition(layer: ProLayer, aspect: Float, x: Float, y: Float): ProPaintedMask? {
    val fixed = attachment ?: return null
    if (fixed.linked || fixed.fixedPerspective != null || !fixed.belongsIn(layer, aspect)) return null
    val position = fixed.mask.copy(x = x, y = y)
    if (!position.isSerializable()) return null
    return copy(attachment = fixed.copy(mask = position))
}

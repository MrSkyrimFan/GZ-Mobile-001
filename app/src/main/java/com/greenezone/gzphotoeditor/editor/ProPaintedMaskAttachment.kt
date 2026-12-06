package com.greenezone.gzphotoeditor.editor

import kotlin.math.cos
import kotlin.math.sin

/** Stable artboard-relative mask pose. Ordinary layer poses are a narrower subset. */
data class ProMaskArtboardPose(val x: Float, val y: Float, val scale: Float, val rotationDegrees: Float) {
    internal fun isSerializable(): Boolean =
        x in -8f..9f && y in -8f..9f && scale in .005f..40f && rotationDegrees in -180f..180f

    internal fun bounds(sourceAspect: Float, width: Int, height: Int): ProRect {
        val fittedWidth = minOf(width.toFloat(), height * sourceAspect)
        val halfWidth = fittedWidth * scale / 2f
        val halfHeight = fittedWidth / sourceAspect * scale / 2f
        val centerX = x * width
        val centerY = y * height
        return ProRect(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)
    }

    internal companion object {
        fun photo(layer: ProLayer) = ProMaskArtboardPose(layer.x, layer.y, layer.scale, layer.rotationDegrees)
    }
}

/** A fixed mask or a link that keeps the offset present at the time of relinking. */
data class ProPaintedMaskAttachment(
    val artboardAspect: Float,
    val mask: ProMaskArtboardPose,
    val linkedPhoto: ProMaskArtboardPose? = null
) {
    init {
        require(artboardAspect in MIN_ASPECT..MAX_ASPECT && mask.isSerializable())
        require(linkedPhoto == null ||
            linkedPhoto.isSerializable() && linkedPhoto.x in 0f..1f && linkedPhoto.y in 0f..1f &&
                linkedPhoto.scale in .1f..2f && linkedPhoto != mask)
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

        fun supports(
            layer: ProLayer, aspect: Float, allowHorizontalFlip: Boolean = false, allowFixedPerspective: Boolean = false
        ): Boolean {
            val size = layer.sourceSize ?: return false
            if (layer.kind != ProLayerKind.IMAGE ||
                (layer.advancedPrecision != null && !(allowFixedPerspective && layer.hasPhotoPerspective)) ||
                layer.sourcePlacement?.valid() != true || size.aspect != layer.aspect ||
                aspect !in MIN_ASPECT..MAX_ASPECT) return false
            val geometry = PhotoGeometry.from(layer.edits)
            return geometry.quarterTurns == 0 && (!geometry.mirrored || allowHorizontalFlip) && !geometry.flipVertical &&
                geometry.straightenDegrees == 0f && geometry.crop == CropRatio.ORIGINAL && geometry.cropFrame == null
        }
    }
}

internal val ProPaintedMask.isLinkedToPhoto: Boolean get() = attachment?.linked != false

internal fun ProPaintedMask.detachedOutsideAlpha(): Int = when {
    importedPixelMask != null -> importedPixelMask.outside
    subject != null || colorRange != null -> 0
    else -> 255
}


internal fun ProPaintedMask.withPhotoLink(layer: ProLayer, aspect: Float, linked: Boolean): ProPaintedMask? {
    if (linked == isLinkedToPhoto || !ProPaintedMaskAttachment.supports(layer, aspect)) return null
    val current = ProMaskArtboardPose.photo(layer)
    val anchor = attachment?.resolve(layer) ?: current
    if (!anchor.isSerializable()) return null
    val next = if (linked && current == anchor) null
    else ProPaintedMaskAttachment(aspect, anchor, linkedPhoto = current.takeIf { linked })
    return copy(attachment = next)
}

internal fun ProPaintedMask.withFixedPosition(layer: ProLayer, aspect: Float, x: Float, y: Float): ProPaintedMask? {
    val fixed = attachment ?: return null
    if (fixed.linked || !fixed.belongsIn(layer, aspect)) return null
    val position = fixed.mask.copy(x = x, y = y)
    if (!position.isSerializable()) return null
    return copy(attachment = fixed.copy(mask = position))
}

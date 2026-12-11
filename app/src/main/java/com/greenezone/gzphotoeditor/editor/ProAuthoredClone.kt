package com.greenezone.gzphotoeditor.editor

import java.util.UUID

/** Frozen donor strokes in the oriented, verified original photo coordinate frame. */
data class ProAuthoredClone(val source: ProMaskSourceRef, val recipe: ProCloneRecipe) {
    init {
        require(source.size.pixelCount <= MAX_SOURCE_PIXELS)
        val target = requireNotNull(recipe.target)
        require(target.size == source.size && target.sourceRevision == SOURCE_FRAME)
        require(recipe.operations.all {
            (it.stroke.alignedDestination == null ||
                it.kind == ProCloneOperationKind.DONOR && it.stroke.alignedDonorPathFits()) &&
                it.stroke.destination.radius in MIN_RADIUS..MAX_RADIUS &&
                it.donor.ref.region.pixelCount <= MAX_PATCH_PIXELS
        })
        require(donorPixels <= MAX_DOCUMENT_PATCH_PIXELS)
    }

    val target: ProCloneTarget get() = requireNotNull(recipe.target)
    internal val hasAlignedClone: Boolean get() = recipe.operations.any { it.stroke.alignedDestination != null }
    internal val hasStackSampling: Boolean get() = recipe.operations.any { it.sampling != ProCloneSampling.ORIGINAL }
    internal val donorPixels: Int get() = recipe.operations.sumOf { it.donor.ref.region.pixelCount }

    internal fun belongsTo(layer: ProLayer): Boolean =
        basisFor(layer) == target && layer.boundPhotoSource() == source

    internal fun rebound(layer: ProLayer): ProAuthoredClone {
        val owner = requireNotNull(basisFor(layer))
        require(owner.size == source.size)
        val copied = recipe.operations.map { op ->
            val patch = requireNotNull(ProCloneDonorPatch.restore(
                op.donor.ref.copy(target = owner), op.donor.copyPixels()
            ))
            ProCloneOperation(UUID.randomUUID().toString(), op.stroke, patch, op.kind, op.sampling)
        }
        return copy(recipe = ProCloneRecipe(copied))
    }

    companion object {
        internal const val MAX_SOURCE_PIXELS = 3_000_000L
        internal const val MAX_PATCH_PIXELS = 65_536
        internal const val MAX_DOCUMENT_PATCH_PIXELS = 196_608
        internal const val MIN_RADIUS = .005f
        internal const val MAX_RADIUS = .10f
        private const val SOURCE_FRAME = 0L

        internal fun basisFor(layer: ProLayer): ProCloneTarget? {
            val size = layer.sourceSize ?: return null
            val identity = layer.layerId ?: return null
            val placement = layer.sourcePlacement ?: return null
            if (layer.kind != ProLayerKind.IMAGE || !layer.uri.startsWith("content://") ||
                !ProMath.validId(identity) || !placement.valid() || size.pixelCount > MAX_SOURCE_PIXELS ||
                size.aspect != layer.aspect || layer.liquify != null) return null
            val geometry = PhotoGeometry.from(layer.edits)
            if (geometry.quarterTurns != 0 || geometry.mirrored || geometry.flipVertical ||
                geometry.straightenDegrees != 0f || geometry.crop != CropRatio.ORIGINAL ||
                geometry.cropFrame != null || geometry.verticalUpright != 0f ||
                geometry.horizontalUpright != 0f) return null
            return ProCloneTarget(identity, placement.id, SOURCE_FRAME, size)
        }

        internal fun documentDonorPixels(document: ProDocument): Int =
            document.layers.sumOf { (it.authoredClone?.donorPixels ?: 0) + (it.authoredHeal?.donorPixels ?: 0) }

        internal fun valid(document: ProDocument): Boolean {
            if (documentDonorPixels(document) > MAX_DOCUMENT_PATCH_PIXELS) return false
            val ids = mutableSetOf<String>()
            return document.layers.all { layer ->
                layer.authoredHeal?.let { heal ->
                    !heal.hasAlignedClone && heal.recipe.operations.all { it.kind == ProCloneOperationKind.DONOR }
                } != false &&
                    listOfNotNull(layer.authoredClone, layer.authoredHeal).all { record ->
                        record.belongsTo(layer) && record.recipe.operations.all { ids.add(it.id) }
                    }
            }
        }
    }
}

/** The native-pixel offset is represented exactly by the two original normalized anchors. */
internal fun ProCloneStroke.alignedDonorPathFits(): Boolean = alignedDestination != null &&
    destination.points.all { point ->
        point.x.toDouble() + offsetX in 0.0..1.0 && point.y.toDouble() + offsetY in 0.0..1.0
    }

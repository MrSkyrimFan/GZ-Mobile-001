package com.greenezone.gzphotoeditor.editor

internal val ProCloneOperation.canResampleDonor: Boolean
    get() = kind == ProCloneOperationKind.DONOR

/** One replacement is prepared against the immutable owner recipe before any source pixels are read. */
internal class ProCloneDonorResample private constructor(
    private val original: ProAuthoredClone,
    private val index: Int,
    private val operation: ProCloneOperation,
    private val stroke: ProCloneStroke
) {
    fun capture(
        revision: Long, checkActive: () -> Unit,
        read: (ProCloneRegion, IntArray) -> Unit
    ): ProAuthoredClone {
        val patch = requireNotNull(ProCloneDonorPatch.capture(original.target, revision, stroke, checkActive, read))
        val previous = operation.donor.ref
        // A newer read revision alone does not revise an unchanged saved donor.
        if (stroke == operation.stroke && patch.ref.region == previous.region &&
            patch.ref.sha256 == previous.sha256) return original
        val operations = original.recipe.operations.toMutableList().apply {
            this[index] = operation.copy(stroke = stroke, donor = patch)
        }
        return original.copy(recipe = ProCloneRecipe(operations))
    }

    companion object {
        /** Refresh keeps the complete mapping, including an earlier Aligned stroke's anchor. */
        fun prepareRefresh(
            original: ProAuthoredClone, operation: ProCloneOperation, documentDonorPixels: Int
        ): ProCloneDonorResample? {
            if (!operation.canResampleDonor) return null
            val index = original.recipe.operations.indexOfFirst { it === operation }
            if (index < 0 || documentDonorPixels !in original.donorPixels..ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS) return null
            val stroke = operation.stroke
            if (!stroke.hasCompleteDonorFootprint(original.source.size)) return null
            val region = stroke.donorRegionFor(original.target) ?: return null
            val remaining = documentDonorPixels - operation.donor.ref.region.pixelCount
            if (region.pixelCount > ProAuthoredClone.MAX_PATCH_PIXELS ||
                remaining + region.pixelCount > ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS) return null
            return ProCloneDonorResample(original, index, operation, stroke)
        }

        fun prepare(
            original: ProAuthoredClone, operation: ProCloneOperation, donor: ProMaskPoint, documentDonorPixels: Int
        ): ProCloneDonorResample? {
            if (!operation.canResampleDonor) return null
            val index = original.recipe.operations.indexOfFirst { it === operation }
            if (index < 0 || documentDonorPixels !in original.donorPixels..ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS) return null
            val before = operation.stroke
            val start = before.destination.points.first()
            val aligned = before.alignedDestination != null
            // A later Aligned stroke may still use an earlier stroke's anchor.
            val sameDonor = if (aligned) {
                donor.x == (start.x + before.offsetX).toFloat() &&
                    donor.y == (start.y + before.offsetY).toFloat()
            } else before.donor == donor
            if (sameDonor) return null
            val stroke = before.copy(donor = donor, alignedDestination = start.takeIf { aligned })
            if (stroke.offsetX == before.offsetX && stroke.offsetY == before.offsetY) return null
            if (!stroke.hasCompleteDonorFootprint(original.source.size)) return null
            val region = stroke.donorRegionFor(original.target) ?: return null
            val remaining = documentDonorPixels - operation.donor.ref.region.pixelCount
            if (region.pixelCount > ProAuthoredClone.MAX_PATCH_PIXELS ||
                remaining + region.pixelCount > ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS) return null
            return ProCloneDonorResample(original, index, operation, stroke)
        }
    }
}

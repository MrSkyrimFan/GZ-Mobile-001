package com.greenezone.gzphotoeditor.editor

internal val ProCloneOperation.canResampleFixedDonor: Boolean
    get() = kind == ProCloneOperationKind.DONOR && stroke.alignedDestination == null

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
        val operations = original.recipe.operations.toMutableList().apply {
            this[index] = operation.copy(stroke = stroke, donor = patch)
        }
        return original.copy(recipe = ProCloneRecipe(operations))
    }

    companion object {
        fun prepare(
            original: ProAuthoredClone, operation: ProCloneOperation, donor: ProMaskPoint, documentDonorPixels: Int
        ): ProCloneDonorResample? {
            if (!operation.canResampleFixedDonor || operation.stroke.donor == donor) return null
            val index = original.recipe.operations.indexOfFirst { it === operation }
            if (index < 0 || documentDonorPixels !in original.donorPixels..ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS) return null
            val stroke = operation.stroke.copy(donor = donor)
            if (!stroke.hasCompleteDonorFootprint(original.source.size)) return null
            val region = stroke.donorRegionFor(original.target) ?: return null
            val remaining = documentDonorPixels - operation.donor.ref.region.pixelCount
            if (region.pixelCount > ProAuthoredClone.MAX_PATCH_PIXELS ||
                remaining + region.pixelCount > ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS) return null
            return ProCloneDonorResample(original, index, operation, stroke)
        }
    }
}

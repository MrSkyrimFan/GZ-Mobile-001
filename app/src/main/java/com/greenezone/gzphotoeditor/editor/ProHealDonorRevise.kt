package com.greenezone.gzphotoeditor.editor

/**
 * A deliberate revision of one frozen Heal donor. The workspace binds this plan to the
 * actual authoredHeal owner and verifies both readers before staging or publishing it.
 */
internal class ProHealDonorRevise private constructor(
    private val original: ProAuthoredClone,
    private val index: Int,
    private val operation: ProCloneOperation,
    private val stroke: ProCloneStroke
) {
    /** Null means a same-coordinate refresh produced exactly the same healed content. */
    fun capture(
        revision: Long, checkActive: () -> Unit,
        readTarget: (ProCloneRegion, IntArray) -> Unit,
        readDonor: (ProCloneRegion, IntArray) -> Unit
    ): ProAuthoredClone? {
        val patch = requireNotNull(ProSampledHealing.capture(
            original.target, revision, stroke, checkActive, readTarget, readDonor
        ))
        val previous = operation.donor.ref
        // The digest covers the complete immutable healed patch. A newer read revision
        // alone is not an edit; a deliberate coordinate change still revises its mapping.
        if (stroke.donor == operation.stroke.donor && patch.ref.region == previous.region &&
            patch.ref.sha256 == previous.sha256) return null
        val operations = original.recipe.operations.toMutableList().apply {
            this[index] = operation.copy(stroke = stroke, donor = patch)
        }
        return original.copy(recipe = ProCloneRecipe(operations))
    }

    companion object {
        fun prepare(
            original: ProAuthoredClone, operation: ProCloneOperation, donor: ProMaskPoint,
            documentDonorPixels: Int
        ): ProHealDonorRevise? {
            // Heal never stores Aligned Clone, Fill or Match patch operations.
            if (original.recipe.operations.any {
                    it.kind != ProCloneOperationKind.DONOR || it.stroke.alignedDestination != null
                }) return null
            val index = original.recipe.operations.indexOfFirst { it === operation }
            if (index < 0 ||
                documentDonorPixels !in original.donorPixels..ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS) return null
            val stroke = operation.stroke.copy(donor = donor)
            if (!stroke.hasCompleteDonorFootprint(original.source.size)) return null
            val region = stroke.donorRegionFor(original.target) ?: return null
            val remaining = documentDonorPixels - operation.donor.ref.region.pixelCount
            if (region.pixelCount > ProAuthoredClone.MAX_PATCH_PIXELS ||
                remaining + region.pixelCount > ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS) return null
            return ProHealDonorRevise(original, index, operation, stroke)
        }
    }
}

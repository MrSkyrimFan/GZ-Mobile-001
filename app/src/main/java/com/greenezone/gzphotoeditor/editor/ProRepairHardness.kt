package com.greenezone.gzphotoeditor.editor

/** Revises one retained donor repair's destination falloff without resampling its frozen patch. */
internal object ProRepairHardness {
    fun preview(
        original: ProAuthoredClone,
        operation: ProCloneOperation,
        hardness: Float
    ): ProAuthoredClone? {
        val destination = operation.stroke.destination
        if (!hardness.isFinite() || hardness !in 0f..1f || hardness == destination.hardness ||
            operation.kind != ProCloneOperationKind.DONOR) return null
        val index = original.recipe.operations.indexOfFirst { it === operation }
        if (index < 0) return null
        val revisedDestination = ProMaskStroke(
            points = destination.points,
            radius = destination.radius,
            target = destination.target,
            hardness = hardness,
            opacityPercent = destination.opacityPercent,
            pressureSamples = destination.pressureSamples,
            flowPercent = destination.flowPercent
        )
        val revised = operation.copy(stroke = operation.stroke.copy(destination = revisedDestination))
        val operations = original.recipe.operations.toMutableList().apply { set(index, revised) }
        return original.copy(recipe = ProCloneRecipe(operations))
    }
}

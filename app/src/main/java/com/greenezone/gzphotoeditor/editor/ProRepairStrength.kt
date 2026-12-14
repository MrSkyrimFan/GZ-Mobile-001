package com.greenezone.gzphotoeditor.editor

/** Revises one retained repair's blend strength without resampling its frozen patch. */
internal object ProRepairStrength {
    fun preview(
        original: ProAuthoredClone,
        operation: ProCloneOperation,
        strength: Int
    ): ProAuthoredClone? {
        if (strength !in 1..255 || strength == operation.stroke.strength ||
            (operation.kind != ProCloneOperationKind.DONOR &&
                operation.kind != ProCloneOperationKind.HARMONIC_FILL)) return null
        val index = original.recipe.operations.indexOfFirst { it === operation }
        if (index < 0) return null
        val revised = operation.copy(stroke = operation.stroke.copy(strength = strength))
        val operations = original.recipe.operations.toMutableList().apply { set(index, revised) }
        return original.copy(recipe = ProCloneRecipe(operations))
    }
}

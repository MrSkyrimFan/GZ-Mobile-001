package com.greenezone.gzphotoeditor.editor

import java.text.Normalizer
import java.util.Collections
import java.util.Locale
import java.util.UUID

/** Only source-independent values can move from one native effect owner to another. */
internal data class ProPortableEffect(
    val kind: ProPixelEffect, val amount: Float, val strength: Int, val enabled: Boolean,
    val brightnessRange: ProEffectBrightnessRange? = null
) {
    init {
        require(kind != ProPixelEffect.NONE && amount in 0f..1f && amount.toRawBits() >= 0 && strength in 0..255)
    }

    fun instantiate(id: String): ProEffectInstance =
        ProEffectInstance(id, kind, amount, strength, enabled, brightnessRange = brightnessRange)

    companion object {
        fun from(instance: ProEffectInstance): ProPortableEffect = ProPortableEffect(
            instance.kind, if (instance.amount == 0f) 0f else instance.amount,
            instance.strength, instance.enabled, instance.brightnessRange
        )
    }
}

internal class ProEffectActionPattern(val scope: ProEffectScope, effects: List<ProPortableEffect>) {
    val effects: List<ProPortableEffect> = Collections.unmodifiableList(ArrayList(effects))
    val hasBrightnessRanges: Boolean get() = effects.any { it.brightnessRange != null }

    init {
        require(scope == ProEffectScope.LAYER_CONTENT || scope == ProEffectScope.ADJUSTMENT_LAYER)
        require(this.effects.size in 1..ProEffectStack.MAX_EFFECTS)
    }

    override fun equals(other: Any?): Boolean =
        other is ProEffectActionPattern && scope == other.scope && effects == other.effects

    override fun hashCode(): Int = 31 * scope.hashCode() + effects.hashCode()
}

internal data class ProEffectAction(val id: String, val name: String, val pattern: ProEffectActionPattern) {
    init {
        require(ProMath.validId(id) && actionName(name) == name)
    }

    companion object {
        fun actionName(raw: String): String? {
            val title = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
            if (title.length !in 1..42 || title.any { Character.isISOControl(it) } ||
                !Charsets.UTF_8.newEncoder().canEncode(title)) return null
            return title
        }

        fun nameKey(name: String): String = name.lowercase(Locale.ROOT)
    }
}

internal sealed interface ProActionCapture {
    data class Ready(val pattern: ProEffectActionPattern) : ProActionCapture
    data class Declined(val message: String) : ProActionCapture
}

internal enum class ProEffectActionMode { REPLACE, APPEND }

internal data class ProActionTarget(
    val id: String,
    val name: String,
    val existingCount: Int,
    val resultingCount: Int,
    val changes: Boolean
)

internal class ProEffectActionPlan internal constructor(
    internal val sourceDocument: ProDocument,
    val action: ProEffectAction,
    val mode: ProEffectActionMode,
    targets: List<ProActionTarget>
) {
    val targets: List<ProActionTarget> = Collections.unmodifiableList(ArrayList(targets))
    val changedCount: Int get() = targets.count { it.changes }
}

internal sealed interface ProActionPreflight {
    data class Ready(val plan: ProEffectActionPlan) : ProActionPreflight
    data class Declined(val message: String) : ProActionPreflight
}

internal sealed interface ProActionApplication {
    data class Applied(val document: ProDocument) : ProActionApplication
    data object Unchanged : ProActionApplication
    data class Declined(val message: String) : ProActionApplication
}

internal object ProEffectActions {
    fun capture(document: ProDocument, id: String): ProActionCapture {
        val layer = document.layers.singleOrNull { it.layerId == id }
            ?: return ProActionCapture.Declined("Select an identified layer with an ordered effect stack.")
        if (document.layerTree?.canEdit(id) == false) return ProActionCapture.Declined("${layer.name} is locked.")
        val owner = layer.effectOwner()
            ?: return ProActionCapture.Declined("${layer.name} does not support ordered effects.")
        sourceProblem(layer)?.let { return ProActionCapture.Declined(it) }
        val stack = layer.effectStack?.takeIf { it.owner == owner && it.effects.isNotEmpty() }
            ?: return ProActionCapture.Declined("Add an effect to ${layer.name}'s ordered stack before saving an action.")
        if (stack.effects.any { it.insetBevel != null }) {
            return ProActionCapture.Declined("${layer.name} has an inset bevel tied to this source. Save a point-effect stack as an action.")
        }
        if (stack.effects.any { it.displacement != null }) {
            return ProActionCapture.Declined("${layer.name} has displacement tied to this source. Save a point-effect stack as an action.")
        }
        if (stack.effects.any(::hasOwnedMask)) {
            return ProActionCapture.Declined("${layer.name} has an effect mask tied to this source. This action cannot capture it.")
        }
        return ProActionCapture.Ready(ProEffectActionPattern(owner.scope, stack.effects.map(ProPortableEffect::from)))
    }

    fun preflight(
        document: ProDocument,
        selectedIds: Set<String>,
        action: ProEffectAction,
        mode: ProEffectActionMode = ProEffectActionMode.REPLACE
    ): ProActionPreflight {
        if (selectedIds.isEmpty() || selectedIds.size > ProMath.MAX_LAYERS || selectedIds.any { !ProMath.validId(it) } ||
            !ProMath.valid(document)) {
            return ProActionPreflight.Declined("Select compatible native layers before reviewing this action.")
        }
        val targeted = document.layers.filter { layer -> layer.layerId?.let(selectedIds::contains) == true }
        if (targeted.size != selectedIds.size) {
            return ProActionPreflight.Declined("This action needs an exact set of photo or adjustment layers. Groups are unsupported.")
        }
        val targets = targeted.map { layer ->
            val id = requireNotNull(layer.layerId)
            if (document.layerTree?.canEdit(id) == false) return ProActionPreflight.Declined("${layer.name} is locked.")
            val owner = layer.effectOwner()
            if (owner == null || owner.scope != action.pattern.scope) {
                return ProActionPreflight.Declined("${layer.name} is a different layer type from this action.")
            }
            sourceProblem(layer)?.let { return ProActionPreflight.Declined(it) }
            val stack = layer.effectStack
            if (stack != null && stack.owner != owner) {
                return ProActionPreflight.Declined("${layer.name}'s ordered effects belong to another layer.")
            }
            val effects = stack?.effects.orEmpty()
            val append = mode == ProEffectActionMode.APPEND
            if (!append && effects.any { it.insetBevel != null }) {
                return ProActionPreflight.Declined("${layer.name} has an inset bevel tied to this source. Its stack was kept.")
            }
            if (!append && effects.any { it.displacement != null }) {
                return ProActionPreflight.Declined("${layer.name} has displacement tied to this source. Its stack was kept.")
            }
            if (!append && effects.any(::hasOwnedMask)) {
                return ProActionPreflight.Declined("${layer.name} has an owned effect mask. Its stack was kept.")
            }
            if (!append && !action.pattern.hasBrightnessRanges && effects.any { it.brightnessRange != null }) {
                return ProActionPreflight.Declined("${layer.name} uses an effect brightness range. Its stack was kept.")
            }
            val resultingCount = action.pattern.effects.size + if (append) effects.size else 0
            if (resultingCount > ProEffectStack.MAX_EFFECTS) {
                return ProActionPreflight.Declined("${layer.name} would exceed the ${ProEffectStack.MAX_EFFECTS} effects allowed on one layer.")
            }
            ProActionTarget(id, layer.name, effects.size, resultingCount,
                append || effects.map(ProPortableEffect::from) != action.pattern.effects)
        }
        val existingTotal = document.layers.sumOf { it.effectStack?.effects?.size ?: 0 }
        val proposedTotal = existingTotal + targets.filter { it.changes }.sumOf { it.resultingCount - it.existingCount }
        if (proposedTotal > ProMath.MAX_EFFECT_INSTANCES) {
            return ProActionPreflight.Declined("These layers would exceed the project's ordered effects limit.")
        }
        return ProActionPreflight.Ready(ProEffectActionPlan(document, action, mode, targets))
    }

    fun apply(
        plan: ProEffectActionPlan, current: ProDocument, newEffectId: () -> String = { UUID.randomUUID().toString() }
    ): ProActionApplication {
        if (current !== plan.sourceDocument) {
            return ProActionApplication.Declined("The Pro document changed. Review the action against its current layers.")
        }
        val changing = plan.targets.filter { it.changes }.mapTo(mutableSetOf()) { it.id }
        if (changing.isEmpty()) return ProActionApplication.Unchanged
        val occupied = current.layers.flatMap { layer ->
            layer.effectStack?.effects.orEmpty().flatMap { listOfNotNull(it.id, it.maskId) }
        }.toMutableSet()
        val changed = current.layers.map { layer ->
            if (layer.layerId?.let(changing::contains) != true) layer else {
                val owner = requireNotNull(layer.effectOwner())
                val newEffects = plan.action.pattern.effects.map { step ->
                    val id = newEffectId()
                    if (!ProMath.validId(id) || !occupied.add(id)) {
                        return ProActionApplication.Declined("Could not assign unique effect instances for this action.")
                    }
                    step.instantiate(id)
                }
                val effects = if (plan.mode == ProEffectActionMode.APPEND) {
                    layer.effectStack?.effects.orEmpty() + newEffects
                } else newEffects
                layer.copy(effectStack = ProEffectStack(owner, effects))
            }
        }
        val next = current.copy(layers = changed)
        if (!ProMath.valid(next)) return ProActionApplication.Declined("The resulting effect stacks do not fit this Pro project.")
        return ProActionApplication.Applied(next)
    }

    private fun hasOwnedMask(instance: ProEffectInstance): Boolean =
        instance.maskId != null || instance.paintedMask != null

    private fun sourceProblem(layer: ProLayer): String? {
        if (layer.kind != ProLayerKind.IMAGE) return null
        val source = layer.uri
        return if (source.length !in 1..4096 || !source.startsWith("content://") || layer.sourceSize == null ||
            layer.nativePlacementId == null) "${layer.name} needs an identified native photo source."
        else null
    }
}

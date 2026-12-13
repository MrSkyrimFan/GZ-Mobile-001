package com.greenezone.gzphotoeditor.editor

import java.text.Normalizer
import java.util.Collections
import java.util.Locale
import java.util.UUID

/** Only source-independent values can move from one native effect owner to another. */
internal data class ProPortableEffect(
    val kind: ProPixelEffect, val amount: Float, val strength: Int, val enabled: Boolean,
    val brightnessRange: ProEffectBrightnessRange? = null,
    val shadowSoftness: Int? = null,
    val shadowColor: ProGroupStrokeColor = ProGroupStrokeColor.BLACK,
    val bevelLight: ProGroupBevelLight? = null,
    val strokeColor: ProGroupStrokeColor? = null
) {
    init {
        require(amount in 0f..1f && amount.toRawBits() >= 0 && strength in 0..255)
        val groupStyles = listOfNotNull(shadowSoftness, bevelLight, strokeColor)
        require(groupStyles.size <= 1)
        require((kind == ProPixelEffect.NONE) == groupStyles.isNotEmpty())
        require(shadowSoftness != null || shadowColor == ProGroupStrokeColor.BLACK)
        if (shadowSoftness != null) {
            require(shadowSoftness in ProGroupShadow.softnesses)
            require(amount == ProGroupShadow.amount(ProGroupShadow.distance(amount)))
        }
        if (strokeColor != null) require(amount == ProGroupStroke.amount(ProGroupStroke.width(amount)))
    }

    val label: String get() = when {
        bevelLight != null -> "Inset bevel"
        shadowSoftness != null -> "Offset shadow"
        strokeColor != null -> "Outer stroke"
        else -> kind.label
    }
    val shadowDistance: Int? get() = shadowSoftness?.let { ProGroupShadow.distance(amount) }
    val strokeWidth: Int? get() = strokeColor?.let { ProGroupStroke.width(amount) }

    fun instantiate(id: String): ProEffectInstance =
        ProEffectInstance(id, kind, amount, strength, enabled, brightnessRange = brightnessRange,
            groupShadow = shadowSoftness != null, groupShadowSoftness = shadowSoftness ?: 0,
            groupShadowColor = shadowColor, groupInsetBevel = bevelLight != null,
            groupBevelLight = bevelLight ?: ProGroupBevelLight.UPPER_LEFT, groupOuterStroke = strokeColor)

    companion object {
        fun from(instance: ProEffectInstance): ProPortableEffect = ProPortableEffect(
            instance.kind, if (instance.amount == 0f) 0f else instance.amount,
            instance.strength, instance.enabled, instance.brightnessRange,
            instance.groupShadowSoftness.takeIf { instance.groupShadow }, instance.groupShadowColor,
            instance.groupBevelLight.takeIf { instance.groupInsetBevel }, instance.groupOuterStroke
        )
    }
}

internal sealed interface ProActionPattern {
    val scope: ProEffectScope
}

internal class ProEffectActionPattern(
    override val scope: ProEffectScope, effects: List<ProPortableEffect>
) : ProActionPattern {
    val effects: List<ProPortableEffect> = Collections.unmodifiableList(ArrayList(effects))
    val hasBrightnessRanges: Boolean get() = effects.any { it.brightnessRange != null }
    val hasGroupShadow: Boolean get() = effects.any { it.shadowSoftness != null }
    val hasRangedShadow: Boolean get() = effects.any { it.shadowSoftness != null && it.brightnessRange != null }
    val hasTintedShadow: Boolean get() = effects.any { it.shadowColor != ProGroupStrokeColor.BLACK }
    val hasGroupBevel: Boolean get() = effects.any { it.bevelLight != null }
    val hasGroupStroke: Boolean get() = effects.any { it.strokeColor != null }

    init {
        require(this.effects.size in 1..ProEffectStack.MAX_EFFECTS)
        require(!(hasGroupShadow || hasGroupBevel || hasGroupStroke) || scope == ProEffectScope.GROUP_OUTPUT)
        require(this.effects.count { it.shadowSoftness != null } <= 1)
        require(this.effects.count { it.strokeColor != null } <= 1)
        require(scope != ProEffectScope.GROUP_OUTPUT || this.effects.all {
            it.shadowSoftness != null || it.bevelLight != null || it.strokeColor != null ||
                it.kind.supportsIsolatedGroupOutput()
        })
    }

    override fun equals(other: Any?): Boolean =
        other is ProEffectActionPattern && scope == other.scope && effects == other.effects

    override fun hashCode(): Int = 31 * scope.hashCode() + effects.hashCode()
}

internal data class ProPhotoBlendActionPattern(val blend: ProBlend) : ProActionPattern {
    override val scope: ProEffectScope get() = ProEffectScope.LAYER_CONTENT
}

/** Two source-independent photo settings; each destination keeps its own effects. */
internal data class ProPhotoBlendOpacityActionPattern(
    val blend: ProBlend,
    val opacity: Float
) : ProActionPattern {
    override val scope: ProEffectScope get() = ProEffectScope.LAYER_CONTENT

    init {
        require(opacity in 0f..1f && opacity.toRawBits() >= 0)
    }
}

internal data class ProPhotoVisibilityActionPattern(val visible: Boolean) : ProActionPattern {
    override val scope: ProEffectScope get() = ProEffectScope.LAYER_CONTENT
}

internal data class ProGroupVisibilityActionPattern(val visible: Boolean) : ProActionPattern {
    override val scope: ProEffectScope get() = ProEffectScope.GROUP_OUTPUT
}

internal sealed interface ProOpacityActionPattern : ProActionPattern {
    val opacity: Float
}

internal data class ProPhotoOpacityActionPattern(override val opacity: Float) : ProOpacityActionPattern {
    override val scope: ProEffectScope get() = ProEffectScope.LAYER_CONTENT

    init {
        require(opacity in 0f..1f && opacity.toRawBits() >= 0)
    }
}

internal data class ProGroupOpacityActionPattern(
    override val opacity: Float,
    val compositing: ProGroupCompositing = ProGroupCompositing.ISOLATED
) : ProOpacityActionPattern {
    override val scope: ProEffectScope get() = ProEffectScope.GROUP_OUTPUT
    val compositingLabel: String get() =
        if (compositing == ProGroupCompositing.ISOLATED) "Isolated" else "Pass through"

    init {
        require(opacity in 0f..1f && opacity.toRawBits() >= 0)
    }
}

internal data class ProPhotoAppearanceActionPattern(
    val blend: ProBlend,
    val opacity: Float,
    val effects: ProEffectActionPattern
) : ProActionPattern {
    override val scope: ProEffectScope get() = ProEffectScope.LAYER_CONTENT

    init {
        require(opacity in 0f..1f && opacity.toRawBits() >= 0 && effects.scope == scope)
    }
}

internal data class ProGroupAppearanceActionPattern(
    val opacity: Float,
    val effects: ProEffectActionPattern
) : ProActionPattern {
    override val scope: ProEffectScope get() = ProEffectScope.GROUP_OUTPUT

    init {
        require(opacity in 0f..1f && opacity.toRawBits() >= 0 && effects.scope == scope)
    }
}

internal data class ProEffectAction(val id: String, val name: String, val pattern: ProActionPattern) {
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

internal data class ProActionStep(val targetName: String, val number: Int, val effectName: String)

internal data class ProActionIssue(val message: String, val step: ProActionStep? = null)

internal sealed interface ProActionCapture {
    data class Ready(val pattern: ProEffectActionPattern) : ProActionCapture
    data class Declined(val message: String, val issues: List<ProActionIssue> = emptyList()) : ProActionCapture
}

internal enum class ProEffectActionMode { REPLACE, APPEND }

internal sealed interface ProActionTarget {
    val id: String
    val name: String
    val changes: Boolean
}

internal data class ProEffectActionTarget(
    override val id: String,
    override val name: String,
    val existingCount: Int,
    val resultingCount: Int,
    override val changes: Boolean
) : ProActionTarget

internal data class ProOpacityActionTarget(
    override val id: String,
    override val name: String,
    val existingOpacity: Float,
    val resultingOpacity: Float
) : ProActionTarget {
    override val changes: Boolean get() = existingOpacity != resultingOpacity
}

internal data class ProBlendActionTarget(
    override val id: String,
    override val name: String,
    val existingBlend: ProBlend,
    val resultingBlend: ProBlend
) : ProActionTarget {
    override val changes: Boolean get() = existingBlend != resultingBlend
}

internal data class ProPhotoVisibilityActionTarget(
    override val id: String,
    override val name: String,
    val existingVisibility: Boolean,
    val resultingVisibility: Boolean
) : ProActionTarget {
    override val changes: Boolean get() = existingVisibility != resultingVisibility
}

internal data class ProGroupVisibilityActionTarget(
    override val id: String,
    override val name: String,
    val existingVisibility: Boolean,
    val resultingVisibility: Boolean
) : ProActionTarget {
    override val changes: Boolean get() = existingVisibility != resultingVisibility
}

internal data class ProPhotoBlendOpacityTarget(
    val blend: ProBlendActionTarget,
    val opacity: ProOpacityActionTarget
) : ProActionTarget {
    override val id: String get() = blend.id
    override val name: String get() = blend.name
    override val changes: Boolean get() = blend.changes || opacity.changes
}

internal data class ProPhotoAppearanceTarget(
    val effectTarget: ProEffectActionTarget,
    val blend: ProBlendActionTarget,
    val opacity: ProOpacityActionTarget
) : ProActionTarget {
    override val id: String get() = effectTarget.id
    override val name: String get() = effectTarget.name
    override val changes: Boolean get() = effectTarget.changes || blend.changes || opacity.changes
}

internal data class ProGroupAppearanceTarget(
    val effectTarget: ProEffectActionTarget,
    val opacity: ProOpacityActionTarget
) : ProActionTarget {
    override val id: String get() = effectTarget.id
    override val name: String get() = effectTarget.name
    override val changes: Boolean get() = effectTarget.changes || opacity.changes
}

internal class ProEffectActionPlan internal constructor(
    internal val sourceDocument: ProDocument,
    val action: ProEffectAction,
    val mode: ProEffectActionMode,
    targets: List<ProActionTarget>,
    internal val exportSize: ProPixelSize? = null
) {
    val targets: List<ProActionTarget> = Collections.unmodifiableList(ArrayList(targets))
    val changedCount: Int get() = targets.count { it.changes }
}

internal sealed interface ProActionPreflight {
    data class Ready(val plan: ProEffectActionPlan) : ProActionPreflight
    data class Declined(val message: String, val issues: List<ProActionIssue> = emptyList()) : ProActionPreflight
}

internal sealed interface ProActionApplication {
    data class Applied(val document: ProDocument) : ProActionApplication
    data object Unchanged : ProActionApplication
    data class Declined(val message: String) : ProActionApplication
}

internal object ProEffectActions {
    fun capture(document: ProDocument, id: String): ProActionCapture {
        val tree = document.layerTree
        val group = tree?.node(id) as? ProLayerNode.Group
        if (group != null) {
            groupProblem(tree, group)?.let { return ProActionCapture.Declined(it) }
            val stack = group.effectStack?.takeIf { it.effects.isNotEmpty() }
                ?: return ProActionCapture.Declined("Add an effect to ${group.name} before saving its action.")
            val issues = stepIssues(group.name, stack.effects) { effect ->
                groupEffectActionProblem(group, effect)
            }
            if (issues.isNotEmpty()) return ProActionCapture.Declined(issues.first().message, issues)
            return ProActionCapture.Ready(ProEffectActionPattern(stack.owner.scope, stack.effects.map(ProPortableEffect::from)))
        }
        val layer = document.layers.singleOrNull { it.layerId == id }
            ?: return ProActionCapture.Declined("Select an identified layer with an ordered effect stack.")
        if (document.layerTree?.canEdit(id) == false) return ProActionCapture.Declined("${layer.name} is locked.")
        val owner = layer.effectOwner()
            ?: return ProActionCapture.Declined("${layer.name} does not support ordered effects.")
        sourceProblem(layer)?.let { return ProActionCapture.Declined(it) }
        val stack = layer.effectStack?.takeIf { it.owner == owner && it.effects.isNotEmpty() }
            ?: return ProActionCapture.Declined("Add an effect to ${layer.name}'s ordered stack before saving an action.")
        val issues = stepIssues(layer.name, stack.effects) { effect ->
            when {
                effect.insetBevel != null ->
                    "${layer.name} has an inset bevel tied to this source. Save a point-effect stack as an action."
                effect.displacement != null ->
                    "${layer.name} has displacement tied to this source. Save a point-effect stack as an action."
                hasOwnedMask(effect) ->
                    "${layer.name} has an effect mask tied to this source. This action cannot capture it."
                else -> null
            }
        }
        if (issues.isNotEmpty()) return ProActionCapture.Declined(issues.first().message, issues)
        return ProActionCapture.Ready(ProEffectActionPattern(owner.scope, stack.effects.map(ProPortableEffect::from)))
    }

    fun capturePhotoBlend(document: ProDocument, id: String): ProPhotoBlendActionPattern? {
        val layer = document.layers.firstOrNull { it.layerId == id } ?: return null
        if (layer.kind != ProLayerKind.IMAGE || document.layerTree?.canEdit(id) == false ||
            sourceProblem(layer) != null) return null
        return ProPhotoBlendActionPattern(layer.blend)
    }

    fun capturePhotoBlendOpacity(document: ProDocument, id: String): ProPhotoBlendOpacityActionPattern? {
        val blend = capturePhotoBlend(document, id) ?: return null
        val opacity = capturePhotoOpacity(document, id) ?: return null
        return ProPhotoBlendOpacityActionPattern(blend.blend, opacity.opacity)
    }

    fun capturePhotoVisibility(document: ProDocument, id: String): ProPhotoVisibilityActionPattern? {
        val layer = document.layers.firstOrNull { it.layerId == id } ?: return null
        if (layer.kind != ProLayerKind.IMAGE || document.layerTree?.canEdit(id) == false ||
            sourceProblem(layer) != null) return null
        return ProPhotoVisibilityActionPattern(layer.visible)
    }

    fun capturePhotoOpacity(document: ProDocument, id: String): ProPhotoOpacityActionPattern? {
        val layer = document.layers.firstOrNull { it.layerId == id } ?: return null
        if (layer.kind != ProLayerKind.IMAGE || document.layerTree?.canEdit(id) == false ||
            sourceProblem(layer) != null || layer.opacity.toRawBits() < 0) return null
        return ProPhotoOpacityActionPattern(layer.opacity)
    }

    fun captureGroupVisibility(document: ProDocument, id: String): ProGroupVisibilityActionPattern? {
        val tree = document.layerTree ?: return null
        val group = tree.node(id) as? ProLayerNode.Group ?: return null
        if (!tree.canEdit(group.id)) return null
        return ProGroupVisibilityActionPattern(group.visible)
    }

    fun captureGroupOpacity(document: ProDocument, id: String): ProGroupOpacityActionPattern? {
        val tree = document.layerTree ?: return null
        val group = tree.node(id) as? ProLayerNode.Group ?: return null
        if (!tree.canEdit(group.id)) return null
        return ProGroupOpacityActionPattern(if (group.opacity == 0f) 0f else group.opacity, group.compositing)
    }

    fun capturePhotoAppearance(
        document: ProDocument, id: String, capture: ProActionCapture?
    ): ProPhotoAppearanceActionPattern? {
        val effects = (capture as? ProActionCapture.Ready)?.pattern ?: return null
        val blend = capturePhotoBlend(document, id) ?: return null
        val opacity = capturePhotoOpacity(document, id) ?: return null
        return ProPhotoAppearanceActionPattern(blend.blend, opacity.opacity, effects)
    }

    fun captureGroupAppearance(
        document: ProDocument, id: String, capture: ProActionCapture?
    ): ProGroupAppearanceActionPattern? {
        val effects = (capture as? ProActionCapture.Ready)?.pattern ?: return null
        if (effects.scope != ProEffectScope.GROUP_OUTPUT ||
            (ProEffectActions.capture(document, id) as? ProActionCapture.Ready)?.pattern != effects) return null
        val opacity = captureGroupOpacity(document, id) ?: return null
        if (opacity.compositing != ProGroupCompositing.ISOLATED) return null
        return ProGroupAppearanceActionPattern(opacity.opacity, effects)
    }

    fun preflight(
        document: ProDocument,
        selectedIds: Set<String>,
        action: ProEffectAction,
        mode: ProEffectActionMode = ProEffectActionMode.REPLACE,
        exportSize: ProPixelSize? = null
    ): ProActionPreflight {
        if (selectedIds.isEmpty() || selectedIds.size > ProMath.MAX_LAYERS || selectedIds.any { !ProMath.validId(it) } ||
            !ProMath.valid(document)) {
            return ProActionPreflight.Declined("Select compatible native layers before reviewing this action.")
        }
        val pattern = when (val value = action.pattern) {
            is ProGroupVisibilityActionPattern ->
                return preflightGroupVisibility(document, selectedIds, action, value, mode, exportSize)
            is ProPhotoVisibilityActionPattern ->
                return preflightPhotoVisibility(document, selectedIds, action, value, mode, exportSize)
            is ProGroupOpacityActionPattern ->
                return preflightGroupOpacity(document, selectedIds, action, value, mode, exportSize)
            is ProPhotoOpacityActionPattern ->
                return preflightPhotoOpacity(document, selectedIds, action, value, mode, exportSize)
            is ProPhotoBlendActionPattern ->
                return preflightPhotoBlend(document, selectedIds, action, value, mode, exportSize)
            is ProPhotoBlendOpacityActionPattern ->
                return preflightPhotoBlendOpacity(document, selectedIds, action, value, mode, exportSize)
            is ProGroupAppearanceActionPattern ->
                return preflightGroupAppearance(document, selectedIds, action, value, mode, exportSize)
            is ProPhotoAppearanceActionPattern ->
                return preflightPhotoAppearance(document, selectedIds, action, value, mode, exportSize)
            is ProEffectActionPattern -> value
        }
        if (pattern.scope == ProEffectScope.GROUP_OUTPUT) {
            return preflightGroup(document, selectedIds, action, pattern, mode, exportSize)
        }
        val targeted = document.layers.filter { layer -> layer.layerId?.let(selectedIds::contains) == true }
        if (targeted.size != selectedIds.size) {
            return ProActionPreflight.Declined("This layer action needs an exact set of photo or adjustment layers.")
        }
        val append = mode == ProEffectActionMode.APPEND
        val issues = mutableListOf<ProActionIssue>()
        val targets = mutableListOf<ProEffectActionTarget>()
        for (layer in targeted) {
            val id = requireNotNull(layer.layerId)
            val owner = layer.effectOwner()
            val stack = layer.effectStack
            val problem = when {
                document.layerTree?.canEdit(id) == false -> "${layer.name} is locked."
                owner == null || owner.scope != pattern.scope ->
                    "${layer.name} is a different layer type from this action."
                stack != null && stack.owner != owner -> "${layer.name}'s ordered effects belong to another layer."
                else -> sourceProblem(layer)
            }
            if (problem != null) {
                issues += ProActionIssue(problem)
                continue
            }
            val effects = stack?.effects.orEmpty()
            if (!append) {
                issues += stepIssues(layer.name, effects) { effect ->
                    when {
                        effect.insetBevel != null ->
                            "${layer.name} has an inset bevel tied to this source. Its stack was kept."
                        effect.displacement != null ->
                            "${layer.name} has displacement tied to this source. Its stack was kept."
                        hasOwnedMask(effect) -> "${layer.name} has an owned effect mask. Its stack was kept."
                        !pattern.hasBrightnessRanges && effect.brightnessRange != null ->
                            "${layer.name} uses an effect brightness range. Its stack was kept."
                        else -> null
                    }
                }
            }
            val resultingCount = pattern.effects.size + if (append) effects.size else 0
            if (resultingCount > ProEffectStack.MAX_EFFECTS) {
                issues += ProActionIssue(
                    "${layer.name} would exceed the ${ProEffectStack.MAX_EFFECTS} effects allowed on one layer.")
            } else if (issues.isEmpty()) {
                targets += ProEffectActionTarget(id, layer.name, effects.size, resultingCount,
                    append || effects.map(ProPortableEffect::from) != pattern.effects)
            }
        }
        if (issues.isNotEmpty()) return ProActionPreflight.Declined(issues.first().message, issues)
        val existingTotal = document.effectInstanceCount()
        val proposedTotal = existingTotal + targets.filter { it.changes }.sumOf { it.resultingCount - it.existingCount }
        if (proposedTotal > ProMath.MAX_EFFECT_INSTANCES) {
            return ProActionPreflight.Declined("These layers would exceed the project's ordered effects limit.")
        }
        return ProActionPreflight.Ready(ProEffectActionPlan(document, action, mode, targets))
    }

    private fun preflightPhotoBlendOpacity(
        document: ProDocument, selectedIds: Set<String>, action: ProEffectAction,
        pattern: ProPhotoBlendOpacityActionPattern, mode: ProEffectActionMode, exportSize: ProPixelSize?
    ): ProActionPreflight {
        if (mode != ProEffectActionMode.REPLACE) {
            return ProActionPreflight.Declined("This action sets photo blend and opacity together.")
        }
        val photos = document.layers.filter { it.layerId?.let(selectedIds::contains) == true }
        if (photos.size != selectedIds.size || photos.any { it.kind != ProLayerKind.IMAGE }) {
            return ProActionPreflight.Declined("This blend and opacity action needs only native photo layers.")
        }
        val targets = photos.map { layer ->
            val id = requireNotNull(layer.layerId)
            if (document.layerTree?.canEdit(id) == false) return ProActionPreflight.Declined("${layer.name} is locked.")
            sourceProblem(layer)?.let { return ProActionPreflight.Declined(it) }
            ProPhotoBlendOpacityTarget(
                ProBlendActionTarget(id, layer.name, layer.blend, pattern.blend),
                ProOpacityActionTarget(id, layer.name, layer.opacity, pattern.opacity))
        }
        val plan = ProEffectActionPlan(document, action, mode, targets, exportSize)
        // Validate the complete result, never a separately committed blend or opacity edit.
        val result = apply(plan, document)
        if (result is ProActionApplication.Declined) return ProActionPreflight.Declined(result.message)
        return ProActionPreflight.Ready(plan)
    }

    private fun preflightPhotoAppearance(
        document: ProDocument, selectedIds: Set<String>, action: ProEffectAction,
        pattern: ProPhotoAppearanceActionPattern, mode: ProEffectActionMode, exportSize: ProPixelSize?
    ): ProActionPreflight {
        if (mode != ProEffectActionMode.REPLACE) {
            return ProActionPreflight.Declined("This action replaces photo appearance in one edit.")
        }
        val photos = document.layers.filter { it.layerId?.let(selectedIds::contains) == true }
        if (photos.size != selectedIds.size || photos.any { it.kind != ProLayerKind.IMAGE }) {
            return ProActionPreflight.Declined("This appearance action needs only native photo layers.")
        }
        val effects = preflight(document, selectedIds, action.copy(pattern = pattern.effects), mode)
        if (effects is ProActionPreflight.Declined) return effects
        val byId = photos.associateBy { it.layerId }
        val targets = (effects as ProActionPreflight.Ready).plan.targets.filterIsInstance<ProEffectActionTarget>()
            .map { target ->
                val photo = byId.getValue(target.id)
                ProPhotoAppearanceTarget(target,
                    ProBlendActionTarget(target.id, photo.name, photo.blend, pattern.blend),
                    ProOpacityActionTarget(target.id, photo.name, photo.opacity, pattern.opacity))
            }
        val plan = ProEffectActionPlan(document, action, mode, targets, exportSize)
        val result = apply(plan, document)
        if (result is ProActionApplication.Declined) return ProActionPreflight.Declined(result.message)
        return ProActionPreflight.Ready(plan)
    }

    private fun preflightGroupAppearance(
        document: ProDocument, selectedIds: Set<String>, action: ProEffectAction,
        pattern: ProGroupAppearanceActionPattern, mode: ProEffectActionMode, exportSize: ProPixelSize?
    ): ProActionPreflight {
        if (mode != ProEffectActionMode.REPLACE) {
            return ProActionPreflight.Declined("This action replaces isolated group appearance in one edit.")
        }
        val effects = preflightGroup(document, selectedIds, action.copy(pattern = pattern.effects),
            pattern.effects, mode, exportSize, checkRendering = false)
        if (effects is ProActionPreflight.Declined) return effects
        val tree = requireNotNull(document.layerTree)
        val targets = (effects as ProActionPreflight.Ready).plan.targets.filterIsInstance<ProEffectActionTarget>()
            .map { target ->
                val group = tree.node(target.id) as ProLayerNode.Group
                ProGroupAppearanceTarget(target,
                    ProOpacityActionTarget(target.id, group.name, group.opacity, pattern.opacity))
            }
        val plan = ProEffectActionPlan(document, action, mode, targets, exportSize)
        // Both components form one final graph; an intermediate opacity or stack is never committed.
        val result = apply(plan, document)
        if (result is ProActionApplication.Declined) return ProActionPreflight.Declined(result.message)
        return ProActionPreflight.Ready(plan)
    }

    private fun preflightPhotoBlend(
        document: ProDocument, selectedIds: Set<String>, action: ProEffectAction,
        pattern: ProPhotoBlendActionPattern, mode: ProEffectActionMode, exportSize: ProPixelSize?
    ): ProActionPreflight {
        if (mode != ProEffectActionMode.REPLACE) {
            return ProActionPreflight.Declined("This action sets one photo blend mode.")
        }
        val photos = document.layers.filter { it.layerId?.let(selectedIds::contains) == true }
        if (photos.size != selectedIds.size || photos.any { it.kind != ProLayerKind.IMAGE }) {
            return ProActionPreflight.Declined("This blend mode action needs only native photo layers.")
        }
        val targets = photos.map { layer ->
            val id = requireNotNull(layer.layerId)
            if (document.layerTree?.canEdit(id) == false) return ProActionPreflight.Declined("${layer.name} is locked.")
            sourceProblem(layer)?.let { return ProActionPreflight.Declined(it) }
            ProBlendActionTarget(id, layer.name, layer.blend, pattern.blend)
        }
        val plan = ProEffectActionPlan(document, action, mode, targets, exportSize)
        val result = apply(plan, document)
        if (result is ProActionApplication.Declined) return ProActionPreflight.Declined(result.message)
        return ProActionPreflight.Ready(plan)
    }

    private fun preflightPhotoVisibility(
        document: ProDocument, selectedIds: Set<String>, action: ProEffectAction,
        pattern: ProPhotoVisibilityActionPattern, mode: ProEffectActionMode, exportSize: ProPixelSize?
    ): ProActionPreflight {
        if (mode != ProEffectActionMode.REPLACE) {
            return ProActionPreflight.Declined("This action sets photo visibility to a single value.")
        }
        val photos = document.layers.filter { it.layerId?.let(selectedIds::contains) == true }
        if (photos.size != selectedIds.size || photos.any { it.kind != ProLayerKind.IMAGE }) {
            return ProActionPreflight.Declined("This visibility action needs only native photo layers.")
        }
        val tree = document.layerTree
        if (tree != null && tree.owningSiblings(selectedIds) == null) {
            return ProActionPreflight.Declined("This visibility action needs sibling photos. Select photos at the same level.")
        }
        val targets = photos.map { layer ->
            val id = requireNotNull(layer.layerId)
            if (tree?.canEdit(id) == false) return ProActionPreflight.Declined("${layer.name} is locked.")
            sourceProblem(layer)?.let { return ProActionPreflight.Declined(it) }
            ProPhotoVisibilityActionTarget(id, layer.name, layer.visible, pattern.visible)
        }
        val plan = ProEffectActionPlan(document, action, mode, targets, exportSize)
        if (plan.changedCount > 0) {
            val result = apply(plan, document)
            if (result is ProActionApplication.Declined) return ProActionPreflight.Declined(result.message)
        }
        return ProActionPreflight.Ready(plan)
    }

    private fun preflightPhotoOpacity(
        document: ProDocument, selectedIds: Set<String>, action: ProEffectAction,
        pattern: ProPhotoOpacityActionPattern, mode: ProEffectActionMode, exportSize: ProPixelSize?
    ): ProActionPreflight {
        if (mode != ProEffectActionMode.REPLACE) {
            return ProActionPreflight.Declined("This action sets photo opacity to a single value.")
        }
        val photos = document.layers.filter { it.layerId?.let(selectedIds::contains) == true }
        if (photos.size != selectedIds.size || photos.any { it.kind != ProLayerKind.IMAGE }) {
            return ProActionPreflight.Declined("This opacity action needs only native photo layers.")
        }
        val targets = photos.map { layer ->
            val id = requireNotNull(layer.layerId)
            if (document.layerTree?.canEdit(id) == false) return ProActionPreflight.Declined("${layer.name} is locked.")
            sourceProblem(layer)?.let { return ProActionPreflight.Declined(it) }
            ProOpacityActionTarget(id, layer.name, layer.opacity, pattern.opacity)
        }
        val changing = targets.filter { it.changes }.mapTo(mutableSetOf()) { it.id }
        if (changing.isNotEmpty()) {
            val next = withPhotoOpacity(document, changing, pattern.opacity)
            photoOpacityProblem(next, exportSize)?.let { return ProActionPreflight.Declined(it) }
        }
        return ProActionPreflight.Ready(ProEffectActionPlan(document, action, mode, targets, exportSize))
    }

    private fun preflightGroupVisibility(
        document: ProDocument, selectedIds: Set<String>, action: ProEffectAction,
        pattern: ProGroupVisibilityActionPattern, mode: ProEffectActionMode, exportSize: ProPixelSize?
    ): ProActionPreflight {
        if (mode != ProEffectActionMode.REPLACE) {
            return ProActionPreflight.Declined("This action sets group visibility to a single value.")
        }
        val incompatible = "This visibility action needs sibling groups. Select only groups at the same level."
        val tree = document.layerTree ?: return ProActionPreflight.Declined(incompatible)
        val siblings = tree.owningSiblings(selectedIds) ?: return ProActionPreflight.Declined(incompatible)
        val targets = siblings.filter { it.id in selectedIds }.map { node ->
            val group = node as? ProLayerNode.Group ?: return ProActionPreflight.Declined(incompatible)
            if (!tree.canEdit(group.id)) return ProActionPreflight.Declined("${group.name} is locked.")
            ProGroupVisibilityActionTarget(group.id, group.name, group.visible, pattern.visible)
        }
        val plan = ProEffectActionPlan(document, action, mode, targets, exportSize)
        if (plan.changedCount > 0) {
            val result = apply(plan, document)
            if (result is ProActionApplication.Declined) return ProActionPreflight.Declined(result.message)
        }
        return ProActionPreflight.Ready(plan)
    }

    private fun preflightGroupOpacity(
        document: ProDocument, selectedIds: Set<String>, action: ProEffectAction,
        pattern: ProGroupOpacityActionPattern, mode: ProEffectActionMode, exportSize: ProPixelSize?
    ): ProActionPreflight {
        if (mode != ProEffectActionMode.REPLACE) {
            return ProActionPreflight.Declined("This action sets group opacity to a single value.")
        }
        val tree = document.layerTree
        val incompatible = if (pattern.compositing == ProGroupCompositing.ISOLATED) {
            "This opacity action needs isolated sibling groups. Select only groups at the same level."
        } else "This opacity action needs Pass through sibling groups. Select only groups at the same level."
        val siblings = tree?.owningSiblings(selectedIds) ?: return ProActionPreflight.Declined(incompatible)
        val targets = siblings.filter { it.id in selectedIds }.map { node ->
            val group = node as? ProLayerNode.Group ?: return ProActionPreflight.Declined(incompatible)
            groupOpacityProblem(tree, group, pattern)?.let { return ProActionPreflight.Declined(it) }
            ProOpacityActionTarget(group.id, group.name, group.opacity, pattern.opacity)
        }
        val plan = ProEffectActionPlan(document, action, mode, targets, exportSize)
        // A zero-opacity group uses no rendering scratch until replay makes it visible.
        if (plan.changedCount > 0) {
            val result = apply(plan, document)
            if (result is ProActionApplication.Declined) return ProActionPreflight.Declined(result.message)
        }
        return ProActionPreflight.Ready(plan)
    }

    private fun preflightGroup(
        document: ProDocument, selectedIds: Set<String>, action: ProEffectAction,
        pattern: ProEffectActionPattern, mode: ProEffectActionMode, exportSize: ProPixelSize?,
        checkRendering: Boolean = true
    ): ProActionPreflight {
        val tree = document.layerTree
        val incompatible = "This saved action needs isolated sibling groups. Select only groups at the same level."
        val siblings = tree?.owningSiblings(selectedIds) ?: return ProActionPreflight.Declined(incompatible)
        val append = mode == ProEffectActionMode.APPEND
        val issues = mutableListOf<ProActionIssue>()
        val targets = mutableListOf<ProEffectActionTarget>()
        for (node in siblings.filter { it.id in selectedIds }) {
            val group = node as? ProLayerNode.Group
            if (group == null) {
                issues += ProActionIssue(incompatible)
                continue
            }
            val problem = groupProblem(tree, group)
            if (problem != null) {
                issues += ProActionIssue(problem)
                continue
            }
            val effects = group.effectStack?.effects.orEmpty()
            issues += stepIssues(group.name, effects) { effect ->
                val effectProblem = if (append) null else groupEffectActionProblem(group, effect)
                when {
                    effectProblem != null -> effectProblem
                    !append && ((effect.groupShadow && !pattern.hasGroupShadow) ||
                        (effect.groupInsetBevel && !pattern.hasGroupBevel) ||
                        (effect.groupOuterStroke != null && !pattern.hasGroupStroke)) -> unsupportedGroupStack(group)
                    !append && effect.brightnessRange != null && (!pattern.hasBrightnessRanges ||
                        (effect.groupShadow && !pattern.hasRangedShadow)) ->
                        "${group.name} uses an effect range. Its stack was kept."
                    append && pattern.hasGroupShadow && effect.groupShadow ->
                        "${group.name} already has an offset shadow. Replace its stack to apply this shadow."
                    append && pattern.hasGroupStroke && effect.groupOuterStroke != null ->
                        "${group.name} already has an outer stroke. Replace its stack to apply this stroke."
                    else -> null
                }
            }
            val count = pattern.effects.size + if (append) effects.size else 0
            if (count > ProEffectStack.MAX_EFFECTS) {
                issues += ProActionIssue(
                    "${group.name} would exceed the ${ProEffectStack.MAX_EFFECTS} effects allowed on one group.")
            } else if (issues.isEmpty()) {
                targets += ProEffectActionTarget(group.id, group.name, effects.size, count,
                    append || effects.map(ProPortableEffect::from) != pattern.effects)
            }
        }
        if (issues.isNotEmpty()) return ProActionPreflight.Declined(issues.first().message, issues)
        val proposedTotal = document.effectInstanceCount() + targets.sumOf { it.resultingCount - it.existingCount }
        if (proposedTotal > ProMath.MAX_EFFECT_INSTANCES) {
            return ProActionPreflight.Declined("These groups would exceed the project's ordered effects limit.")
        }
        val plan = ProEffectActionPlan(document, action, mode, targets, exportSize)
        if (checkRendering && (pattern.hasGroupShadow || pattern.hasGroupBevel || pattern.hasGroupStroke)) {
            // Evaluate the same resulting graph before offering an action that cannot render.
            val draft = apply(plan, document)
            if (draft is ProActionApplication.Declined) return ProActionPreflight.Declined(draft.message)
        }
        return ProActionPreflight.Ready(plan)
    }

    fun apply(
        plan: ProEffectActionPlan, current: ProDocument, newEffectId: () -> String = { UUID.randomUUID().toString() }
    ): ProActionApplication {
        if (current !== plan.sourceDocument) {
            return ProActionApplication.Declined("The Pro document changed. Review the action against its current layers.")
        }
        val changing = plan.targets.filter { it.changes }.mapTo(mutableSetOf()) { it.id }
        if (changing.isEmpty()) return ProActionApplication.Unchanged
        val pattern = when (val value = plan.action.pattern) {
            is ProGroupVisibilityActionPattern -> return applyGroupVisibility(plan, current, value)
            is ProPhotoVisibilityActionPattern -> return applyPhotoVisibility(plan, current, value)
            is ProGroupOpacityActionPattern -> return applyGroupOpacity(current, changing, value, plan.exportSize)
            is ProPhotoOpacityActionPattern -> return applyPhotoOpacity(current, changing, value, plan.exportSize)
            is ProGroupAppearanceActionPattern -> return applyGroupAppearance(plan, current, changing, value, newEffectId)
            is ProPhotoAppearanceActionPattern -> return applyPhotoAppearance(plan, current, changing, value, newEffectId)
            is ProPhotoBlendOpacityActionPattern -> return applyPhotoBlendOpacity(plan, current, changing, value)
            is ProPhotoBlendActionPattern -> {
                val next = current.copy(layers = current.layers.map { layer ->
                    if (layer.layerId?.let(changing::contains) == true) layer.copy(blend = value.blend) else layer
                })
                return if (ProMath.valid(next) && supportsActionComposition(next, plan.exportSize)) {
                    ProActionApplication.Applied(next)
                } else ProActionApplication.Declined("The resulting photo blend does not fit this Pro project.")
            }
            is ProEffectActionPattern -> value
        }
        val tree = current.layerTree
        val occupied = (current.layers.mapNotNull { it.effectStack } + tree?.groupEffectStacks.orEmpty())
            .flatMap { stack -> stack.effects.flatMap { listOfNotNull(it.id, it.maskId) } }.toMutableSet()
        fun newStack(owner: ProEffectOwner, existing: ProEffectStack?): ProEffectStack? {
            val added = pattern.effects.map { step ->
                val id = newEffectId()
                if (!ProMath.validId(id) || !occupied.add(id)) return null
                step.instantiate(id)
            }
            val effects = if (plan.mode == ProEffectActionMode.APPEND) existing?.effects.orEmpty() + added else added
            return ProEffectStack(owner, effects)
        }
        val next = if (pattern.scope == ProEffectScope.GROUP_OUTPUT) {
            val changedGroups = "The selected groups changed. Review the action again."
            val updatedStacks = changing.associateWith { id ->
                val group = tree?.node(id) as? ProLayerNode.Group
                    ?: return ProActionApplication.Declined(changedGroups)
                newStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id), group.effectStack)
                    ?: return ProActionApplication.Declined("Could not assign unique effect instances for this action.")
            }
            val updated = tree?.replaceGroupEffectStacks(updatedStacks)
                ?: return ProActionApplication.Declined(changedGroups)
            current.copy(layerTree = updated)
        } else {
            current.copy(layers = current.layers.map { layer ->
                if (layer.layerId?.let(changing::contains) != true) layer else {
                    val stack = newStack(requireNotNull(layer.effectOwner()), layer.effectStack)
                        ?: return ProActionApplication.Declined("Could not assign unique effect instances for this action.")
                    layer.copy(effectStack = stack)
                }
            })
        }
        val softness = pattern.effects.firstNotNullOfOrNull { it.shadowSoftness }
        if (softness != null) {
            val canvas = ProMath.intendedCanvasSize(next)
            if (!ProRaster.supportsGroupShadow(canvas, softness) ||
                !supportsActionComposition(next, plan.exportSize)) {
                return ProActionApplication.Declined("The resulting shadows exceed the group rendering budget.")
            }
        }
        if (pattern.hasGroupBevel && !supportsActionComposition(next, plan.exportSize)) {
            return ProActionApplication.Declined("The resulting bevels exceed the group rendering budget.")
        }
        if (pattern.hasGroupStroke) {
            val canvas = ProMath.intendedCanvasSize(next)
            val output = plan.exportSize ?: canvas
            if (!ProRaster.supportsGroupStroke(canvas) || !ProRaster.supportsGroupStroke(output) ||
                !supportsActionComposition(next, plan.exportSize)) {
                return ProActionApplication.Declined("The resulting strokes exceed the group rendering budget.")
            }
        }
        if (!ProMath.valid(next)) return ProActionApplication.Declined("The resulting effect stacks do not fit this Pro project.")
        return ProActionApplication.Applied(next)
    }

    private fun applyPhotoBlendOpacity(
        plan: ProEffectActionPlan, current: ProDocument, changing: Set<String>, pattern: ProPhotoBlendOpacityActionPattern
    ): ProActionApplication {
        val selected = plan.targets.mapTo(mutableSetOf()) { it.id }
        val photos = current.layers.filter { it.layerId?.let(selected::contains) == true }
        val incompatible = "The selected photos changed. Review the blend and opacity action again."
        if (plan.mode != ProEffectActionMode.REPLACE ||
            plan.targets.any { it !is ProPhotoBlendOpacityTarget } ||
            photos.size != selected.size ||
            photos.any { it.kind != ProLayerKind.IMAGE || sourceProblem(it) != null } ||
            selected.any { current.layerTree?.canEdit(it) == false }) {
            return ProActionApplication.Declined(incompatible)
        }
        val next = current.copy(layers = current.layers.map { layer ->
            if (layer.layerId?.let(changing::contains) == true) layer.copy(blend = pattern.blend, opacity = pattern.opacity)
            else layer
        })
        if (!ProMath.valid(next)) {
            return ProActionApplication.Declined("The resulting photo blend and opacity do not fit this Pro project.")
        }
        if (!supportsActionComposition(next, plan.exportSize)) {
            return ProActionApplication.Declined("The resulting photo blend and opacity exceed the group rendering budget.")
        }
        return ProActionApplication.Applied(next)
    }

    private fun applyPhotoAppearance(
        plan: ProEffectActionPlan, current: ProDocument, changing: Set<String>, pattern: ProPhotoAppearanceActionPattern,
        newEffectId: () -> String
    ): ProActionApplication {
        val targets = plan.targets.filterIsInstance<ProPhotoAppearanceTarget>().map { it.effectTarget }
        val effectsPlan = ProEffectActionPlan(current, plan.action.copy(pattern = pattern.effects), plan.mode, targets)
        val renderedEffects = when (val result = apply(effectsPlan, current, newEffectId)) {
            is ProActionApplication.Applied -> result.document
            is ProActionApplication.Declined -> return result
            ProActionApplication.Unchanged -> current
        }
        val next = renderedEffects.copy(layers = renderedEffects.layers.map { layer ->
            if (layer.layerId?.let(changing::contains) == true) layer.copy(blend = pattern.blend, opacity = pattern.opacity)
            else layer
        })
        if (!ProMath.valid(next) || !supportsActionComposition(next, plan.exportSize)) {
            return ProActionApplication.Declined("The resulting photo appearance does not fit this Pro project.")
        }
        return ProActionApplication.Applied(next)
    }

    private fun applyGroupAppearance(
        plan: ProEffectActionPlan, current: ProDocument, changing: Set<String>, pattern: ProGroupAppearanceActionPattern,
        newEffectId: () -> String
    ): ProActionApplication {
        val incompatible = "The selected groups changed. Review the appearance action again."
        if (plan.mode != ProEffectActionMode.REPLACE) return ProActionApplication.Declined(incompatible)
        val tree = current.layerTree ?: return ProActionApplication.Declined(incompatible)
        val selected = plan.targets.mapTo(mutableSetOf()) { it.id }
        val siblings = tree.owningSiblings(selected) ?: return ProActionApplication.Declined(incompatible)
        if (siblings.filter { it.id in selected }.any {
                it !is ProLayerNode.Group || groupProblem(tree, it) != null
            }) return ProActionApplication.Declined(incompatible)
        val updated = changing.fold(tree) { working, id ->
            working.groupOpacity(id, pattern.opacity) ?: return ProActionApplication.Declined(incompatible)
        }
        val withOpacity = current.copy(layerTree = updated)
        val targets = plan.targets.filterIsInstance<ProGroupAppearanceTarget>().map { it.effectTarget }
        val effectsPlan = ProEffectActionPlan(withOpacity, plan.action.copy(pattern = pattern.effects),
            ProEffectActionMode.REPLACE, targets, plan.exportSize)
        val next = when (val result = apply(effectsPlan, withOpacity, newEffectId)) {
            is ProActionApplication.Applied -> result.document
            is ProActionApplication.Declined -> return result
            ProActionApplication.Unchanged -> withOpacity
        }
        if (!ProMath.valid(next)) {
            return ProActionApplication.Declined("The resulting group appearance does not fit this Pro project.")
        }
        // A zero-opacity Group may start allocating scratch even when its point effects are unchanged.
        if (!supportsActionComposition(next, plan.exportSize)) {
            return ProActionApplication.Declined("The resulting group appearance exceeds the group rendering budget.")
        }
        return ProActionApplication.Applied(next)
    }

    private fun applyGroupVisibility(
        plan: ProEffectActionPlan, current: ProDocument, pattern: ProGroupVisibilityActionPattern
    ): ProActionApplication {
        // Keep unchanged members in the reviewed sibling set for the native multi-selection edit.
        val selected = plan.targets.mapTo(mutableSetOf()) { it.id }
        val incompatible = "The selected groups changed. Review the visibility action again."
        val tree = current.layerTree ?: return ProActionApplication.Declined(incompatible)
        val siblings = tree.owningSiblings(selected) ?: return ProActionApplication.Declined(incompatible)
        if (siblings.filter { it.id in selected }.any { it !is ProLayerNode.Group || !tree.canEdit(it.id) }) {
            return ProActionApplication.Declined(incompatible)
        }
        val next = if (selected.size >= 2) {
            current.withSelectedVisibility(selected, pattern.visible)
                ?: return ProActionApplication.Declined(incompatible)
        } else {
            val updated = tree.groupVisibility(selected.single(), pattern.visible)
                ?: return ProActionApplication.Declined(incompatible)
            current.copy(layerTree = updated)
        }
        if (!ProMath.valid(next)) {
            return ProActionApplication.Declined("The resulting group visibility does not fit this Pro project.")
        }
        if (!supportsActionComposition(next, plan.exportSize)) {
            return ProActionApplication.Declined("The resulting group visibility exceeds the group rendering budget.")
        }
        return ProActionApplication.Applied(next)
    }

    private fun applyPhotoVisibility(
        plan: ProEffectActionPlan, current: ProDocument, pattern: ProPhotoVisibilityActionPattern
    ): ProActionApplication {
        // Retain unchanged members: the native multi-selection command needs the full reviewed set.
        val selected = plan.targets.mapTo(mutableSetOf()) { it.id }
        val photos = current.layers.filter { it.layerId?.let(selected::contains) == true }
        val tree = current.layerTree
        val incompatible = "The selected photos changed. Review the visibility action again."
        if (photos.size != selected.size || photos.any { it.kind != ProLayerKind.IMAGE || sourceProblem(it) != null } ||
            tree != null && (tree.owningSiblings(selected) == null || selected.any { !tree.canEdit(it) })) {
            return ProActionApplication.Declined(incompatible)
        }
        val next = if (tree != null && selected.size >= 2) {
            current.withSelectedVisibility(selected, pattern.visible)
                ?: return ProActionApplication.Declined(incompatible)
        } else {
            // Flat photos are implicit root siblings. A single target uses the same leaf edit,
            // preserving the original tree and every unselected identity.
            current.copy(layers = current.layers.map { layer ->
                if (layer.layerId?.let(selected::contains) == true && layer.visible != pattern.visible) {
                    layer.copy(visible = pattern.visible)
                } else layer
            })
        }
        if (!ProMath.valid(next)) {
            return ProActionApplication.Declined("The resulting photo visibility does not fit this Pro project.")
        }
        if (!supportsActionComposition(next, plan.exportSize)) {
            return ProActionApplication.Declined("The resulting photo visibility exceeds the group rendering budget.")
        }
        return ProActionApplication.Applied(next)
    }

    private fun applyPhotoOpacity(
        current: ProDocument, changing: Set<String>, pattern: ProPhotoOpacityActionPattern, exportSize: ProPixelSize?
    ): ProActionApplication {
        val next = withPhotoOpacity(current, changing, pattern.opacity)
        photoOpacityProblem(next, exportSize)?.let { return ProActionApplication.Declined(it) }
        return ProActionApplication.Applied(next)
    }

    private fun withPhotoOpacity(document: ProDocument, changing: Set<String>, opacity: Float): ProDocument =
        document.copy(layers = document.layers.map { layer ->
            if (layer.layerId?.let(changing::contains) == true) layer.copy(opacity = opacity) else layer
        })

    private fun supportsActionComposition(document: ProDocument, exportSize: ProPixelSize?): Boolean {
        val nativeSize = ProMath.intendedCanvasSize(document)
        if (!ProRaster.supportsGroupComposition(document, nativeSize)) return false
        // Fractional bounds at the export size can require a full scratch bitmap.
        return exportSize == null || exportSize == nativeSize || ProRaster.supportsGroupComposition(document, exportSize)
    }

    private fun photoOpacityProblem(document: ProDocument, exportSize: ProPixelSize?): String? = when {
        !ProMath.valid(document) -> "The resulting photo opacity does not fit this Pro project."
        !supportsActionComposition(document, exportSize) ->
            "The resulting photo opacity exceeds the group rendering budget."
        else -> null
    }

    private fun applyGroupOpacity(
        current: ProDocument, changing: Set<String>, pattern: ProGroupOpacityActionPattern, exportSize: ProPixelSize?
    ): ProActionApplication {
        val incompatible = "The selected groups changed. Review the opacity action again."
        val tree = current.layerTree ?: return ProActionApplication.Declined(incompatible)
        val updated = changing.fold(tree) { working, id ->
            val group = working.node(id) as? ProLayerNode.Group
                ?: return ProActionApplication.Declined(incompatible)
            groupOpacityProblem(working, group, pattern)?.let { return ProActionApplication.Declined(it) }
            working.groupOpacity(id, pattern.opacity) ?: return ProActionApplication.Declined(incompatible)
        }
        val next = current.copy(layerTree = updated)
        if (!ProMath.valid(next)) return ProActionApplication.Declined("The resulting group opacity does not fit this Pro project.")
        if (!supportsActionComposition(next, exportSize)) {
            return ProActionApplication.Declined("The resulting group opacity exceeds the group rendering budget.")
        }
        return ProActionApplication.Applied(next)
    }

    private fun groupOpacityProblem(
        tree: ProLayerTree?, group: ProLayerNode.Group, pattern: ProGroupOpacityActionPattern
    ): String? = when {
        tree?.canEdit(group.id) != true -> "${group.name} is locked."
        group.compositing != pattern.compositing -> if (pattern.compositing == ProGroupCompositing.ISOLATED) {
            "${group.name} must use Isolated compositing for saved actions."
        } else "${group.name} must use Pass through compositing for this saved opacity action."
        else -> null
    }

    private fun groupProblem(tree: ProLayerTree?, group: ProLayerNode.Group): String? = when {
        tree?.canEdit(group.id) != true -> "${group.name} is locked."
        group.compositing != ProGroupCompositing.ISOLATED -> "${group.name} must use Isolated compositing for saved actions."
        else -> null
    }

    private fun stepIssues(
        name: String, effects: List<ProEffectInstance>, problem: (ProEffectInstance) -> String?
    ): List<ProActionIssue> = effects.mapIndexedNotNull { index, effect ->
        problem(effect)?.let { ProActionIssue(it, ProActionStep(name, index + 1, effect.label)) }
    }

    private fun groupEffectActionProblem(group: ProLayerNode.Group, instance: ProEffectInstance): String? = when {
        hasOwnedMask(instance) -> unsupportedGroupStack(group)
        instance.groupShadow || instance.groupInsetBevel || instance.groupOuterStroke != null ||
            (instance.kind.supportsIsolatedGroupOutput() && !instance.isSpatial) -> null
        else -> unsupportedGroupStack(group)
    }

    private fun unsupportedGroupStack(group: ProLayerNode.Group): String =
        "${group.name} has a spatial or masked effect that cannot be replaced by a saved action."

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

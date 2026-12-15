package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.IOException

enum class ProCloneSampling(val label: String) {
    ORIGINAL("Original photo"), CURRENT_AND_BELOW("Current and below"), VISIBLE("Visible")
}

/** A donor stack is sampled on the original target's integral artboard pixel grid. */
internal class ProCloneStackSample private constructor(
    private val document: ProDocument,
    private val sourceTree: ProLayerTree?,
    val target: ProCloneTarget,
    private val left: Int,
    private val top: Int,
    val sampling: ProCloneSampling,
    private val healing: Boolean
) {
    class Declined(message: String) : IOException(message)

    class Verified internal constructor(
        private val plan: ProCloneStackSample,
        val document: ProDocument,
        val targetSource: ProMaskSourceRef
    ) {
        val sampling: ProCloneSampling get() = plan.sampling

        fun ownsGraph(current: ProDocument, layer: ProLayer): Boolean {
            if (plan.sourceTree != current.layerTree) return false
            val now = prepare(current, layer, sampling, healing = plan.healing) ?: return false
            if (plan.healing && !ownsHealPrefix(layer.authoredHeal)) return false
            return plan.target == now.target && plan.left == now.left && plan.top == now.top &&
                plan.document.canvasSize == now.document.canvasSize && plan.document.background == now.document.background &&
                // Completed strokes on the selected target leave the armed donor revision intact.
                plan.document.layers.map { plan.withoutTargetRepairs(it) } ==
                    now.document.layers.map { now.withoutTargetRepairs(it) }
        }

        private fun ownsHealPrefix(current: ProAuthoredClone?): Boolean {
            val armed = plan.document.layers.single { it.layerId == plan.target.layerId }.authoredHeal
            if (current == null) return armed == null
            if (current.source != targetSource) return false
            val prefix = armed?.recipe?.operations.orEmpty()
            val operations = current.recipe.operations
            return operations.take(prefix.size) == prefix &&
                operations.drop(prefix.size).all { it.sampling == sampling }
        }

        fun verify(context: Context, checkActive: () -> Unit) {
            for (layer in document.layers) {
                checkActive()
                ProMaskSource.snapshot(context, Uri.parse(layer.uri), requireNotNull(layer.originalIdentity), checkActive).close()
            }
        }

        fun render(context: Context, checkActive: () -> Unit): Bitmap {
            val size = requireNotNull(document.canvasSize)
            return ProRaster.renderBoundSources(context, document, size.width, size.height,
                preview = false, cancel = checkActive)
        }

        fun read(bitmap: Bitmap, region: ProCloneRegion, output: IntArray) {
            require(region.fits(plan.target.size))
            bitmap.getPixels(output, 0, region.width, plan.left + region.left, plan.top + region.top,
                region.width, region.height)
            if (output.any { it ushr 24 != 255 }) {
                throw Declined("Choose a fully opaque donor area in the sampled stack.")
            }
        }
    }

    private fun withoutTargetRepairs(layer: ProLayer): ProLayer = when {
        layer.layerId != target.layerId -> layer
        healing -> layer.copy(authoredHeal = null)
        else -> layer.copy(authoredClone = null)
    }

    fun verify(context: Context, checkActive: () -> Unit): Verified {
        val layers = document.layers.map { layer ->
            checkActive()
            val opened = ProMaskSource.open(context, Uri.parse(layer.uri), 1, 1, layer.boundPhotoSource(), checkActive)
            try {
                require(opened.source.size == layer.sourceSize)
                layer.copy(originalIdentity = opened.source)
            } finally {
                opened.bitmap.recycle()
            }
        }
        val targetSource = requireNotNull(layers.single { it.layerId == target.layerId }.originalIdentity)
        return Verified(document = document.copy(layers = layers), plan = this, targetSource = targetSource)
    }

    companion object {
        private const val MAX_PARTICIPANT_PIXELS = 12_000_000L

        fun prepare(
            document: ProDocument, layer: ProLayer, sampling: ProCloneSampling, healing: Boolean = false
        ): ProCloneStackSample? {
            val size = document.canvasSize ?: return null
            val target = ProAuthoredClone.basisFor(layer) ?: return null
            if (sampling == ProCloneSampling.ORIGINAL || document.linkedFinishes.isNotEmpty() ||
                size.pixelCount > ProAuthoredClone.MAX_SOURCE_PIXELS || size.edge > ProMath.MAX_EXPORT_EDGE ||
                !layer.visible || layer.opacity != 1f || layer.blend != ProBlend.NORMAL ||
                layer.mask != null || layer.paintedMask != null || layer.compoundMask != null ||
                layer.effect != ProPixelEffect.NONE || layer.effectStack != null || layer.localTone != null) return null
            // Heal replays before the layer's grade and other repairs, using the original target tone.
            if (healing && (layer.edits != EditDocument() || layer.retouches.isNotEmpty() ||
                    layer.authoredClone != null)) return null
            val index = document.layers.indexOfFirst { it === layer }
            if (index < 0) return null
            val sourceTree = document.layerTree
            val scopedTree = sourceTree?.let { tree ->
                if (tree.roots.all { it is ProLayerNode.Layer && it.clippingBase == null }) {
                    // Edit locks leave a flat sibling stack with the same pixel composition.
                    if (!tree.canEdit(target.layerId) || tree.paintOrder != document.layers.map { it.layerId }) return null
                    null
                } else sampledGroupTree(document, tree, target.layerId, sampling, healing) ?: return null
            }
            val participants = if (scopedTree != null) {
                scopedTree.paintOrder.map { id ->
                    document.layers.getOrNull(document.indexOfLayerId(id)) ?: return null
                }
            } else {
                (if (sampling == ProCloneSampling.CURRENT_AND_BELOW) document.layers.take(index + 1)
                else document.layers).filter { it.visible && it.opacity > 0f }
            }
            val targetIndex = participants.indexOfFirst { it === layer }
            if (targetIndex < 0 || participants.sumOf { it.sourceSize?.pixelCount ?: 0L } > MAX_PARTICIPANT_PIXELS) {
                return null
            }
            if (layer.rotationDegrees != 0f) return null
            val (left, top) = integralPlacementOrigin(layer, size, target.size) ?: return null
            for (participant in participants) {
                val source = ProAuthoredClone.basisFor(participant)?.size ?: return null
                if (participant.advancedPrecision != null &&
                    (participant === layer || scopedTree != null || !ProLayerPrecision.supports(participant))) return null
                if (participant.blend != ProBlend.NORMAL || participant.edits.creative != CreativeDocument() ||
                    participant.paintedMask?.attachment != null || participant.paintedMask?.subject != null) return null
                if (scopedTree != null) {
                    val mask = participant.mask
                    if (mask != null && mask.feather != 0f) {
                        // Soft Rectangle, Ellipse and Freehand donors share the unrotated mask renderer.
                        // The sampled scope must still contain an isolated Group, including
                        // when the masked donor and unmasked repair target are both roots.
                        if ((mask.kind != ProSelectionKind.RECTANGLE && mask.kind != ProSelectionKind.ELLIPSE &&
                                mask.kind != ProSelectionKind.LASSO) ||
                            participant.rotationDegrees != 0f || (mask.anchor?.rotation ?: 0f) != 0f ||
                            mask.anchor?.precision != null) return null
                    }
                    if (participant.paintedMask != null || participant.compoundMask != null ||
                        participant.effect != ProPixelEffect.NONE || participant.effectStack != null ||
                        participant.localTone != null) return null
                    // Visible root donors use the full-artboard placement renderer.
                    // Current-and-below root rotation retains its existing admission boundary.
                    if (sampling != ProCloneSampling.VISIBLE && participant.rotationDegrees != 0f &&
                        scopedTree.roots.any { it.id == participant.layerId }) return null
                    if (integralPlacementOrigin(participant, size, source) == null) return null
                }
                val (edge, pixels) = ProRaster.imageDecodeBudget(participant, size.width, size.height, preview = false)
                if (source.edge > edge || source.pixelCount > pixels) return null
            }
            val scoped = ProDocument(participants, background = document.background, canvasSize = size,
                layerTree = scopedTree)
            if (scopedTree != null && !ProRaster.supportsGroupComposition(scoped, size)) return null
            // Group masks share the document's paint/vector/sample budgets, not just the scratch cap.
            if ((scopedTree != null || participants.any { it.advancedPrecision != null }) && !ProMath.valid(scoped)) {
                return null
            }
            return ProCloneStackSample(scoped, sourceTree, target, left, top, sampling, healing)
        }

        // The target uses this native grid. An admitted rotated donor is rendered from this placement.
        private fun integralPlacementOrigin(
            layer: ProLayer, artboard: ProPixelSize, source: ProPixelSize
        ): Pair<Int, Int>? {
            val rect = ProMath.bounds(layer, artboard.width, artboard.height, source.width, source.height)
            val left = rect.left.toInt()
            val top = rect.top.toInt()
            if (left < 0 || top < 0 || rect.left != left.toFloat() || rect.top != top.toFloat() ||
                rect.right != (left + source.width).toFloat() || rect.bottom != (top + source.height).toFloat() ||
                left + source.width > artboard.width || top + source.height > artboard.height) return null
            return left to top
        }

        private fun visibleClippedPhotoId(
            document: ProDocument, tree: ProLayerTree, targetId: String, sampling: ProCloneSampling
        ): String? {
            if (sampling != ProCloneSampling.VISIBLE || tree.roots.size != 2) return null
            val target = tree.roots[0] as? ProLayerNode.Layer ?: return null
            if (target.id != targetId || target.clippingBase != null) return null
            val group = tree.roots[1] as? ProLayerNode.Group ?: return null
            if (group.compositing != ProGroupCompositing.ISOLATED || !group.visible ||
                group.opacity <= 0f || group.mask != null || group.effectStack != null ||
                group.children.size != 2) return null

            val base = group.children[0] as? ProLayerNode.Layer ?: return null
            val clipped = group.children[1] as? ProLayerNode.Layer ?: return null
            if (base.clippingBase != null || clipped.clippingBase != base.id) return null

            // The scope filter must retain the base. Otherwise the clipped photo would lose its coverage.
            val baseLayer = document.layers.getOrNull(document.indexOfLayerId(base.id)) ?: return null
            val clippedLayer = document.layers.getOrNull(document.indexOfLayerId(clipped.id)) ?: return null
            if (!listOf(baseLayer, clippedLayer).all {
                    it.kind == ProLayerKind.IMAGE && it.visible && it.opacity > 0f &&
                        it.blend == ProBlend.NORMAL && it.rotationDegrees == 0f && it.mask == null
                }) return null
            return clipped.id
        }

        /** Each isolated ancestor masks its retained children before applying its own opacity. */
        private fun sampledGroupTree(
            document: ProDocument, tree: ProLayerTree, targetId: String, sampling: ProCloneSampling, healing: Boolean
        ): ProLayerTree? {
            if (!tree.canEdit(targetId)) return null
            val ancestors = mutableSetOf<String>()
            fun prefixThroughTarget(siblings: List<ProLayerNode>): List<ProLayerNode>? {
                for ((index, node) in siblings.withIndex()) {
                    when (node) {
                        is ProLayerNode.Layer -> if (node.id == targetId) return siblings.take(index + 1)
                        is ProLayerNode.Group -> {
                            val prefix = prefixThroughTarget(node.children) ?: continue
                            ancestors += node.id
                            return siblings.take(index) + node.copy(children = prefix)
                        }
                    }
                }
                return null
            }

            val throughTarget = prefixThroughTarget(tree.roots) ?: return null
            val scope = when (sampling) {
                ProCloneSampling.VISIBLE -> tree.roots
                ProCloneSampling.CURRENT_AND_BELOW -> throughTarget
                ProCloneSampling.ORIGINAL -> return null
            }
            val clippedPhotoId = if (healing) null else visibleClippedPhotoId(document, tree, targetId, sampling)
            fun visibleNodes(nodes: List<ProLayerNode>, insideGroup: Boolean): List<ProLayerNode>? {
                val participating = mutableListOf<ProLayerNode>()
                for (node in nodes) {
                    when (node) {
                        is ProLayerNode.Layer -> {
                            if (node.clippingBase != null && node.id != clippedPhotoId) return null
                            val layer = document.layers.getOrNull(document.indexOfLayerId(node.id)) ?: return null
                            if (insideGroup && layer.kind != ProLayerKind.IMAGE) return null
                            if (layer.visible && layer.opacity > 0f) participating += node
                        }
                        is ProLayerNode.Group -> {
                            if ((insideGroup && node.id !in ancestors) ||
                                node.compositing != ProGroupCompositing.ISOLATED) return null
                            val effects = node.effectStack
                            // Every stored instance must be pointwise, including disabled and zero-strength effects.
                            if (effects != null && effects.effects.any {
                                    it.isSpatial || !it.kind.supportsIsolatedGroupOutput()
                                }) return null
                            // Ancestor point effects and composition masks are rendered into immutable
                            // sampled pixels. Child repair replay still passes through live effects;
                            // the original tree owns capture until an explicit resample or rearm.
                            val children = visibleNodes(node.children, insideGroup = true) ?: return null
                            if (node.visible && node.opacity > 0f && children.isNotEmpty()) {
                                participating += node.copy(children = children)
                            }
                        }
                    }
                }
                return participating
            }
            val roots = visibleNodes(scope, insideGroup = false) ?: return null
            if (roots.none { it is ProLayerNode.Group }) return null
            return ProLayerTree(roots)
        }
    }
}

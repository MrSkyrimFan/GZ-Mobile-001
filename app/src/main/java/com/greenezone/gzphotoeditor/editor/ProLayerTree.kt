package com.greenezone.gzphotoeditor.editor

import java.util.Collections

enum class ProGroupCompositing { ISOLATED, PASS_THROUGH }

/** Bottom-to-top contributors and their owning groups, independent of raster buffers. */
sealed interface ProLayerNode {
    val id: String
    val locked: Boolean

    data class Layer(
        override val id: String,
        override val locked: Boolean = false,
        val clippingBase: String? = null
    ) : ProLayerNode

    data class Group(
        override val id: String,
        val name: String,
        val children: List<ProLayerNode>,
        override val locked: Boolean = false,
        val opacity: Float = 1f,
        val mask: ProGroupMask? = null,
        val compositing: ProGroupCompositing = ProGroupCompositing.ISOLATED,
        val visible: Boolean = true,
        val effectStack: ProEffectStack? = null
    ) : ProLayerNode
}

internal fun ProPixelEffect.supportsIsolatedGroupOutput(): Boolean = when (this) {
    ProPixelEffect.GRAYSCALE, ProPixelEffect.INVERT, ProPixelEffect.THRESHOLD, ProPixelEffect.POSTERIZE -> true
    ProPixelEffect.NONE -> false
}

internal enum class ProLayerParentDirection {
    INTO_BELOW, INTO_ABOVE, OUT_BELOW, OUT_ABOVE
}

internal data class ProLayerParentMove(
    val layerId: String,
    val groupId: String,
    val direction: ProLayerParentDirection
)

class ProLayerTree(nodes: List<ProLayerNode>) {
    val roots: List<ProLayerNode>
    val paintOrder: List<String>
    internal val groupMasks: List<ProGroupMask>
    internal val groupEffectStacks: List<ProEffectStack>
    internal val groupEffectMasks: List<ProGroupMask>
    internal val hasPassThroughGroups: Boolean
    internal val hasHiddenGroups: Boolean
    private val editable: Set<String>
    private val parentsUnlocked: Set<String>

    init {
        val seen = mutableSetOf<String>()
        val unlocked = mutableSetOf<String>()
        val unblockedParents = mutableSetOf<String>()
        val leaves = mutableListOf<String>()
        val masks = mutableListOf<ProGroupMask>()
        val stacks = mutableListOf<ProEffectStack>()
        val filterMasks = mutableListOf<ProGroupMask>()
        var groups = 0
        var passThrough = false
        var hiddenGroup = false

        fun copyAndValidate(siblings: List<ProLayerNode>, depth: Int, ancestorLocked: Boolean): List<ProLayerNode> {
            require(depth <= MAX_GROUP_DEPTH + 1 && siblings.size <= MAX_LAYERS + MAX_GROUPS)
            var base: String? = null
            return Collections.unmodifiableList(siblings.map { node ->
                require(node.id != NIL_ID && ID.matches(node.id) && seen.add(node.id))
                val locked = ancestorLocked || node.locked
                if (!locked) unlocked += node.id
                if (!ancestorLocked) unblockedParents += node.id
                when (node) {
                    is ProLayerNode.Layer -> {
                        require(leaves.size < MAX_LAYERS)
                        if (node.clippingBase == null) base = node.id else require(node.clippingBase == base)
                        leaves += node.id
                        node
                    }
                    is ProLayerNode.Group -> {
                        groups += 1
                        hiddenGroup = hiddenGroup || !node.visible
                        require(groups <= MAX_GROUPS && depth <= MAX_GROUP_DEPTH)
                        require(node.name.isNotBlank() && node.name.length <= 42 && node.opacity in 0f..1f)
                        node.mask?.let { mask ->
                            require(mask.groupId == node.id && mask.effectId == null)
                            masks += mask
                        }
                        node.effectStack?.let { stack ->
                            require(node.compositing == ProGroupCompositing.ISOLATED)
                            require(stack.owner == ProEffectOwner(ProEffectScope.GROUP_OUTPUT, node.id))
                            require(stack.effects.isNotEmpty() && stack.effects.all { effect ->
                                (effect.groupInsetBevel || effect.expandsGroupAlpha || effect.kind.supportsIsolatedGroupOutput()) &&
                                    effect.spatialSource == null && effect.paintedMask == null &&
                                    (effect.maskId == null || effect.groupMask?.let { mask ->
                                        mask.id == effect.maskId && mask.groupId == node.id
                                    } == true)
                            })
                            stacks += stack
                            filterMasks += stack.effects.mapNotNull { it.groupMask }
                        }
                        if (node.compositing == ProGroupCompositing.PASS_THROUGH) {
                            passThrough = true
                            base = null
                        } else base = node.id
                        node.copy(children = copyAndValidate(node.children, depth + 1, locked))
                    }
                }
            })
        }

        roots = copyAndValidate(nodes, 1, ancestorLocked = false)
        paintOrder = Collections.unmodifiableList(leaves)
        require(masks.map { it.id }.toSet().size == masks.size && masks.none { it.id in seen })
        val effectIds = stacks.flatMap { stack -> stack.effects.map { it.id } }
        require(effectIds.size <= ProMath.MAX_EFFECT_INSTANCES &&
            effectIds.size == effectIds.toSet().size && effectIds.none { it in seen })
        val allMasks = masks + filterMasks
        require(allMasks.map { it.id }.toSet().size == allMasks.size &&
            allMasks.none { it.id in seen || it.id in effectIds })
        groupMasks = Collections.unmodifiableList(masks)
        groupEffectStacks = Collections.unmodifiableList(stacks)
        groupEffectMasks = Collections.unmodifiableList(filterMasks)
        hasPassThroughGroups = passThrough
        hasHiddenGroups = hiddenGroup
        editable = unlocked
        parentsUnlocked = unblockedParents
    }

    override fun equals(other: Any?): Boolean = other is ProLayerTree && roots == other.roots
    override fun hashCode(): Int = roots.hashCode()

    fun canEdit(id: String): Boolean = id in editable

    fun canChangeLock(id: String): Boolean = id in parentsUnlocked

    fun node(id: String): ProLayerNode? = findInSiblings(id)?.let { (siblings, index) -> siblings[index] }

    private fun findInSiblings(
        id: String,
        siblings: List<ProLayerNode> = roots
    ): Pair<List<ProLayerNode>, Int>? {
        val index = siblings.indexOfFirst { it.id == id }
        if (index >= 0) return siblings to index
        for (node in siblings) {
            if (node is ProLayerNode.Group) findInSiblings(id, node.children)?.let { return it }
        }
        return null
    }

    internal fun hasTransformableGroupAncestors(id: String): Boolean {
        var ancestor = parentGroup(id)
        while (ancestor != null) {
            if (!ancestor.visible || ancestor.opacity <= 0f || ancestor.compositing != ProGroupCompositing.ISOLATED) {
                return false
            }
            val (siblings, index) = requireNotNull(findInSiblings(ancestor.id))
            // Moving a child changes the ancestor's silhouette used by any outside clip.
            if (clipsTo(siblings.getOrNull(index + 1), ancestor.id)) return false
            ancestor = parentGroup(ancestor.id)
        }
        return true
    }

    internal fun owningSiblings(ids: Set<String>): List<ProLayerNode>? {
        val first = ids.firstOrNull() ?: return null
        val siblings = findInSiblings(first)?.first ?: return null
        return siblings.takeIf { nodes -> nodes.count { it.id in ids } == ids.size }
    }

    fun renameGroup(id: String, name: String): ProLayerTree? =
        editGroup(id) { it.copy(name = name.trim()) }

    fun groupVisibility(id: String, visible: Boolean): ProLayerTree? =
        editGroup(id) { it.copy(visible = visible) }

    fun groupOpacity(id: String, opacity: Float): ProLayerTree? =
        editGroup(id) { it.copy(opacity = opacity) }

    fun groupMask(id: String, mask: ProGroupMask?): ProLayerTree? =
        editGroup(id) { it.copy(mask = mask) }

    internal fun groupEffectStack(id: String, stack: ProEffectStack?): ProLayerTree? =
        editGroup(id) { it.copy(effectStack = stack) }

    internal fun replaceGroupEffectStacks(stacks: Map<String, ProEffectStack>): ProLayerTree? {
        if (stacks.isEmpty() || !stacks.keys.all(::canEdit)) return null
        return change(stacks.keys) { siblings ->
            siblings.map { node ->
                val stack = stacks[node.id] ?: return@map node
                val group = node as? ProLayerNode.Group ?: return@change null
                group.copy(effectStack = stack)
            }
        }
    }

    fun canPassThrough(id: String): Boolean {
        val (siblings, index) = findInSiblings(id) ?: return false
        val group = siblings[index] as? ProLayerNode.Group ?: return false
        return group.effectStack == null &&
            (siblings.getOrNull(index + 1) as? ProLayerNode.Layer)?.clippingBase != id
    }

    fun groupCompositing(id: String, compositing: ProGroupCompositing): ProLayerTree? {
        if (compositing == ProGroupCompositing.PASS_THROUGH && !canPassThrough(id)) return null
        return editGroup(id) { it.copy(compositing = compositing) }
    }

    private fun editGroup(id: String, transform: (ProLayerNode.Group) -> ProLayerNode.Group): ProLayerTree? {
        if (!canEdit(id)) return null
        return change(setOf(id)) { siblings ->
            val index = siblings.indexOfFirst { it.id == id }
            val group = siblings[index] as? ProLayerNode.Group ?: return@change null
            siblings.toMutableList().apply { set(index, transform(group)) }
        }
    }

    fun lock(id: String, locked: Boolean): ProLayerTree? {
        if (id !in parentsUnlocked) return null
        return change(setOf(id)) { siblings ->
            val index = siblings.indexOfFirst { it.id == id }
            siblings.toMutableList().apply {
                set(index, when (val node = siblings[index]) {
                    is ProLayerNode.Group -> node.copy(locked = locked)
                    is ProLayerNode.Layer -> node.copy(locked = locked)
                })
            }
        }
    }

    fun append(id: String): ProLayerTree? = validated(roots + ProLayerNode.Layer(id))

    fun duplicateAfter(id: String, newId: String): ProLayerTree? {
        if (!canEdit(id)) return null
        return change(setOf(id)) { siblings ->
            val index = siblings.indexOfFirst { it.id == id }
            val layer = siblings[index] as? ProLayerNode.Layer ?: return@change null
            var after = index + 1
            while ((siblings.getOrNull(after) as? ProLayerNode.Layer)?.clippingBase == layer.id) after++
            siblings.toMutableList().apply { add(after, layer.copy(id = newId)) }
        }
    }

    fun removeLayer(id: String): ProLayerTree? {
        if (!canEdit(id)) return null
        return change(setOf(id)) { siblings ->
            val index = siblings.indexOfFirst { it.id == id }
            if (siblings[index] !is ProLayerNode.Layer) null
            else siblings.toMutableList().apply { removeAt(index) }
        }
    }

    /** Preserve actual paint order. Nonadjacent selections need a separate explicit reorder. */
    fun group(ids: Set<String>, id: String, name: String): ProLayerTree? {
        if (ids.size < 2 || !ids.all(::canEdit)) return null
        return change(ids) { siblings ->
            val first = siblings.indexOfFirst { it.id in ids }
            val last = siblings.indexOfLast { it.id in ids }
            if (last - first + 1 != ids.size) null
            else siblings.take(first) + ProLayerNode.Group(id, name, siblings.subList(first, last + 1)) +
                siblings.drop(last + 1)
        }
    }

    fun ungroup(id: String): ProLayerTree? {
        if (!canEdit(id)) return null
        return change(setOf(id)) { siblings ->
            val index = siblings.indexOfFirst { it.id == id }
            val group = siblings[index] as? ProLayerNode.Group ?: return@change null
            if (!group.visible || group.mask != null || group.effectStack != null ||
                (group.compositing == ProGroupCompositing.PASS_THROUGH && group.opacity != 1f)) {
                return@change null
            }
            siblings.take(index) + group.children + siblings.drop(index + 1)
        }
    }

    fun move(id: String, offset: Int): ProLayerTree? {
        if (!canEdit(id) || (offset != -1 && offset != 1)) return null
        return change(setOf(id)) { siblings ->
            val index = siblings.indexOfFirst { it.id == id }
            val destination = index + offset
            if (destination !in siblings.indices || !canEdit(siblings[destination].id)) return@change null
            siblings.toMutableList().apply { add(destination, removeAt(index)) }
        }
    }

    /** Moves a group and its clipped siblings across one complete adjacent sibling contribution. */
    fun moveGroupStack(id: String, offset: Int): ProLayerTree? {
        if (!canEdit(id) || (offset != -1 && offset != 1)) return null
        return change(setOf(id)) { siblings ->
            val index = siblings.indexOfFirst { it.id == id }
            if (siblings[index] !is ProLayerNode.Group) return@change null
            fun endOfUnit(base: Int): Int {
                var end = base + 1
                while ((siblings.getOrNull(end) as? ProLayerNode.Layer)?.clippingBase == siblings[base].id) end++
                return end
            }
            val groupEnd = endOfUnit(index)
            val first: Int
            val middle: Int
            val end: Int
            if (offset < 0) {
                val preceding = siblings.getOrNull(index - 1) ?: return@change null
                val base = (preceding as? ProLayerNode.Layer)?.clippingBase ?: preceding.id
                first = siblings.indexOfFirst { it.id == base }
                if (first < 0) return@change null
                middle = index
                end = groupEnd
            } else {
                if (groupEnd == siblings.size) return@change null
                first = index
                middle = groupEnd
                end = endOfUnit(middle)
            }
            fun editable(nodes: List<ProLayerNode>): Boolean = nodes.all { node ->
                canEdit(node.id) && (node !is ProLayerNode.Group || editable(node.children))
            }
            val displaced = siblings.subList(first, middle)
            val arriving = siblings.subList(middle, end)
            if (!editable(displaced) || !editable(arriving)) return@change null
            // Move immutable sibling units, so no clip gains or loses its original base.
            siblings.take(first) + arriving + displaced + siblings.drop(end)
        }
    }

    internal fun parentMoves(id: String): List<ProLayerParentMove> {
        val (siblings, index) = findInSiblings(id) ?: return emptyList()
        return buildList {
            (siblings.getOrNull(index - 1) as? ProLayerNode.Group)?.let {
                add(ProLayerParentMove(id, it.id, ProLayerParentDirection.INTO_BELOW))
            }
            (siblings.getOrNull(index + 1) as? ProLayerNode.Group)?.let {
                add(ProLayerParentMove(id, it.id, ProLayerParentDirection.INTO_ABOVE))
            }
            parentGroup(id)?.let {
                if (index == 0) add(ProLayerParentMove(id, it.id, ProLayerParentDirection.OUT_BELOW))
                if (index == siblings.lastIndex) add(ProLayerParentMove(id, it.id, ProLayerParentDirection.OUT_ABOVE))
            }
        }.filter { reparentLayer(it) != null }
    }

    /** Move one leaf across a group boundary without changing the flattened paint order. */
    internal fun reparentLayer(move: ProLayerParentMove): ProLayerTree? {
        val (siblings, index) = findInSiblings(move.layerId) ?: return null
        val layer = siblings[index] as? ProLayerNode.Layer ?: return null
        if (!canEdit(layer.id) || layer.clippingBase != null || clipsTo(siblings.getOrNull(index + 1), layer.id)) {
            return null
        }
        var ancestor = parentGroup(layer.id)
        while (ancestor != null) {
            if (!ancestor.visible) return null
            ancestor = parentGroup(ancestor.id)
        }
        val (groupSiblings, groupIndex) = findInSiblings(move.groupId) ?: return null
        val group = groupSiblings[groupIndex] as? ProLayerNode.Group ?: return null
        if (!group.visible || group.compositing != ProGroupCompositing.ISOLATED ||
            !canEditSubtree(group) || clipsTo(groupSiblings.getOrNull(groupIndex + 1), group.id)) return null

        val amended = when (move.direction) {
            ProLayerParentDirection.INTO_BELOW, ProLayerParentDirection.INTO_ABOVE -> {
                val below = move.direction == ProLayerParentDirection.INTO_BELOW
                if (siblings !== groupSiblings || groupIndex != index + (if (below) -1 else 1)) return null
                val children = if (below) group.children + layer else listOf(layer) + group.children
                change(setOf(layer.id, group.id)) { current ->
                    current.toMutableList().apply {
                        set(groupIndex, group.copy(children = children))
                        removeAt(index)
                    }
                }
            }
            ProLayerParentDirection.OUT_BELOW, ProLayerParentDirection.OUT_ABOVE -> {
                val below = move.direction == ProLayerParentDirection.OUT_BELOW
                if (siblings !== group.children || siblings.size <= 1 ||
                    index != (if (below) 0 else siblings.lastIndex)) return null
                val children = siblings.toMutableList().apply { removeAt(index) }
                change(setOf(group.id)) { current ->
                    current.toMutableList().apply {
                        set(groupIndex, group.copy(children = children))
                        add(groupIndex + (if (below) 0 else 1), layer)
                    }
                }
            }
        }
        return amended?.takeIf { it.paintOrder == paintOrder }
    }

    private fun parentGroup(id: String, siblings: List<ProLayerNode> = roots): ProLayerNode.Group? {
        for (node in siblings) {
            if (node !is ProLayerNode.Group) continue
            if (node.children.any { it.id == id }) return node
            parentGroup(id, node.children)?.let { return it }
        }
        return null
    }

    private fun canEditSubtree(node: ProLayerNode): Boolean =
        canEdit(node.id) && (node !is ProLayerNode.Group || node.children.all(::canEditSubtree))

    private fun clipsTo(node: ProLayerNode?, base: String): Boolean =
        (node as? ProLayerNode.Layer)?.clippingBase == base

    fun clipTo(id: String, base: String?): ProLayerTree? {
        if (!canEdit(id)) return null
        return change(setOf(id)) { siblings ->
            val index = siblings.indexOfFirst { it.id == id }
            val layer = siblings[index] as? ProLayerNode.Layer ?: return@change null
            siblings.toMutableList().apply { set(index, layer.copy(clippingBase = base)) }
        }
    }

    /** An editable leaf can use the stable coverage base directly below it in its own group. */
    fun adjacentClipBase(id: String): String? {
        if (!canEdit(id)) return null
        val (siblings, index) = findInSiblings(id) ?: return null
        if (siblings[index] !is ProLayerNode.Layer) return null
        val preceding = siblings.getOrNull(index - 1) ?: return null
        if (preceding is ProLayerNode.Group && preceding.compositing == ProGroupCompositing.PASS_THROUGH) return null
        return (preceding as? ProLayerNode.Layer)?.clippingBase ?: preceding.id
    }

    /**
     * Break this clipping run at the selected leaf. Following leaves with the same base lose
     * their links together, so they cannot silently switch to a different base. Earlier links
     * remain intact and every leaf being changed must be editable.
     */
    fun releaseClippingFrom(id: String): ProLayerTree? {
        if (!canEdit(id)) return null
        return change(setOf(id)) { siblings ->
            val index = siblings.indexOfFirst { it.id == id }
            val base = (siblings[index] as? ProLayerNode.Layer)?.clippingBase ?: return@change null
            var end = index + 1
            while ((siblings.getOrNull(end) as? ProLayerNode.Layer)?.clippingBase == base) end++
            val affected = siblings.subList(index, end)
            if (affected.any { !canEdit(it.id) }) return@change null
            siblings.toMutableList().apply {
                for (position in index until end) {
                    val layer = siblings[position] as ProLayerNode.Layer
                    set(position, layer.copy(clippingBase = null))
                }
            }
        }
    }

    private fun change(
        targets: Set<String>,
        edit: (List<ProLayerNode>) -> List<ProLayerNode>?
    ): ProLayerTree? {
        fun visit(siblings: List<ProLayerNode>): List<ProLayerNode>? {
            val count = siblings.count { it.id in targets }
            if (count != 0) return if (count == targets.size) edit(siblings) else null
            for ((index, node) in siblings.withIndex()) {
                if (node !is ProLayerNode.Group || node.locked) continue
                val next = visit(node.children) ?: continue
                return siblings.toMutableList().apply { set(index, node.copy(children = next)) }
            }
            return null
        }
        val amended = visit(roots) ?: return null
        return validated(amended)
    }

    private fun validated(nodes: List<ProLayerNode>): ProLayerTree? =
        try { ProLayerTree(nodes) } catch (_: IllegalArgumentException) { null }

    companion object {
        const val MAX_LAYERS = 12
        const val MAX_GROUPS = 12
        const val MAX_GROUP_DEPTH = 4
        private const val NIL_ID = "00000000-0000-0000-0000-000000000000"
        private val ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}

/** An adjustment's backdrop must stay within its previously authored group. */
internal fun ProDocument.withSelectedVisibility(ids: Set<String>, visible: Boolean): ProDocument? {
    val current = layerTree ?: return null
    if (ids.size < 2 || ids.any { !current.canEdit(it) }) return null
    val siblings = current.owningSiblings(ids) ?: return null
    var updatedTree = current
    for (node in siblings) {
        if (node is ProLayerNode.Group && node.id in ids && node.visible != visible) {
            updatedTree = updatedTree.groupVisibility(node.id, visible) ?: return null
        }
    }
    val updatedLayers = layers.map { layer ->
        if (layer.visible != visible && layer.layerId?.let(ids::contains) == true) layer.copy(visible = visible)
        else layer
    }
    return copy(layers = updatedLayers, layerTree = updatedTree)
}

internal fun ProDocument.layerParentMoves(layerId: String): List<ProLayerParentMove> {
    val tree = layerTree ?: return emptyList()
    val adjustments = layers.filter { it.kind == ProLayerKind.ADJUSTMENT }.mapTo(mutableSetOf()) { it.layerId }
    if (layerId in adjustments) return emptyList()
    fun containsAdjustment(node: ProLayerNode): Boolean = when (node) {
        is ProLayerNode.Layer -> node.id in adjustments
        is ProLayerNode.Group -> node.children.any(::containsAdjustment)
    }
    return tree.parentMoves(layerId).filter { move -> tree.node(move.groupId)?.let(::containsAdjustment) == false }
}

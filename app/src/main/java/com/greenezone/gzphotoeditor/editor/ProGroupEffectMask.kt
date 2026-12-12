package com.greenezone.gzphotoeditor.editor

/** Group filter coverage with an independently owned editable vector base and paint. */
internal fun ProGroupMask.isEditableEffectMask(): Boolean =
    pixelBase == null && placement.canvasExtent == null

/** Native v137 admits placement while retaining its paint-only contract. */
internal fun ProGroupMask.isPlacedEffectMask(): Boolean =
    selection == null && isEditableEffectMask()

/** Native v136 retains its fixed-artboard contract. */
internal fun ProGroupMask.isFixedEffectMask(): Boolean =
    isPlacedEffectMask() && placement.isDefault

/** Changes only the exact effect attachment. The independent Group mask is never a target. */
internal fun ProDocument.withGroupEffectMask(
    groupId: String, effectId: String, expected: ProGroupMask?, replacement: ProGroupMask?
): ProDocument? {
    val tree = layerTree ?: return null
    val group = tree.node(groupId) as? ProLayerNode.Group ?: return null
    val stack = group.effectStack ?: return null
    if (!tree.canEdit(groupId) || group.compositing != ProGroupCompositing.ISOLATED) return null
    val effect = stack.effects.singleOrNull { it.id == effectId } ?: return null
    if (effect.groupMask !== expected || !effect.acceptsGroupMask) return null
    if (replacement != null && (replacement.groupId != groupId ||
        replacement.effectId?.let { it != effectId } == true || !replacement.isEditableEffectMask() ||
        replacement.artboard != ProMath.intendedCanvasSize(this))) return null
    val changed = stack.replace(effect.copy(maskId = replacement?.id, groupMask = replacement)) ?: return null
    val next = tree.groupEffectStack(groupId, changed) ?: return null
    return withLayerTree(next).takeIf(ProMath::valid)
}

/** Local scratch tiles are projected into the full output artboard before mask replay. */
internal class ProGroupEffectMaskTiles(
    private val stack: ProEffectStack,
    private val output: ProPixelSize,
    private val originX: Int = 0,
    private val originY: Int = 0,
    private val checkActive: () -> Unit = {}
) : ProEffectMaskReader {
    private val effects = stack.effects.associateBy { it.id }
    private val samplers = mutableMapOf<String, ProGroupMaskSampler>()
    private var values = ByteArray(0)

    init {
        require(stack.owner.scope == ProEffectScope.GROUP_OUTPUT)
        require(originX in 0 until output.width && originY in 0 until output.height)
    }

    override fun read(
        owner: ProEffectOwner, effectId: String, maskId: String, tile: ProEffectTile, coverage: IntArray
    ): Boolean {
        checkActive()
        if (owner != stack.owner || coverage.size < tile.pixelCount) return false
        val effect = effects[effectId] ?: return false
        val mask = effect.groupMask ?: return false
        if (effect.maskId != maskId || mask.id != maskId || mask.groupId != owner.id ||
            mask.effectId?.let { it != effectId } == true ||
            !mask.isEditableEffectMask()) return false
        if (tile.left.toLong() + originX + tile.width > output.width ||
            tile.top.toLong() + originY + tile.height > output.height) return false
        val sampler = samplers[maskId] ?: (mask.samplerFor(owner.id, output, checkActive) ?: return false)
            .also { samplers[maskId] = it }
        if (values.size < tile.pixelCount) values = ByteArray(tile.pixelCount)
        sampler.fill(ProSelectionTile(tile.width, tile.height, tile.left + originX, tile.top + originY),
            values, checkActive)
        checkActive()
        for (index in 0 until tile.pixelCount) coverage[index] = values[index].toInt() and 255
        return true
    }
}

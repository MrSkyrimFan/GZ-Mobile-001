package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProGroupFilterTest {
    private val size = ProPixelSize(64, 64)
    private val groupId = id(10)
    private val composition = ProGroupMask(id(20), groupId, size,
        coverage = ProMaskCoverage(listOf(stroke(.25f))))
    private val effect = ProEffectInstance(id(30), ProPixelEffect.INVERT)
    private val other = ProEffectInstance(id(31), ProPixelEffect.THRESHOLD, amount = .75f)

    @Test fun exactEffectEditKeepsGroupCoverageAndRejectsStaleTargets() {
        val before = document(listOf(effect, other))
        val mask = ProGroupMask(id(21), groupId, size,
            coverage = ProMaskCoverage(listOf(stroke(.75f))))
        val after = requireNotNull(before.withGroupEffectMask(groupId, effect.id, null, mask))
        val group = requireNotNull(after.layerTree).node(groupId) as ProLayerNode.Group
        assertSame(composition, group.mask)
        assertSame(other, requireNotNull(group.effectStack).effects[1])
        assertEquals(before.layers, after.layers)
        assertEquals(before.layerTree?.node(id(2)), after.layerTree?.node(id(2)))
        assertEquals(2, ProMath.paintedPointCount(after))
        assertEquals(1, before.layerTree?.groupMasks?.size)
        assertEquals(1, after.layerTree?.groupEffectMasks?.size)
        assertNull(before.layerTree?.groupEffectMasks?.firstOrNull())

        assertNull(after.withGroupEffectMask(groupId, effect.id, null, mask))
        assertNull(after.withGroupEffectMask(groupId, effect.id, mask.copy(), null))
        assertNull(after.withGroupEffectMask(id(99), effect.id, mask, null))
        assertNull(after.withGroupEffectMask(groupId, other.id, mask, null))
        val locked = after.copy(layerTree = requireNotNull(after.layerTree?.lock(groupId, true)))
        assertNull(locked.withGroupEffectMask(groupId, effect.id, mask, null))

        val history = ProHistory().checkpoint(before, after)
        val (undone, redoHistory) = requireNotNull(history.undo(after))
        assertEquals(before, undone)
        assertEquals(after, redoHistory.redo(undone)?.first)
        assertEquals(before, after.withGroupEffectMask(groupId, effect.id, mask, null))
    }

    @Test fun groupFilterRefusesForeignSpatialLinkedAndCollidingAttachments() {
        val mask = ProGroupMask(id(21), groupId, size)
        val masked = effect.copy(maskId = mask.id, groupMask = mask)
        assertThrows(IllegalArgumentException::class.java) {
            ProEffectStack(ProEffectOwner(ProEffectScope.LAYER_CONTENT, groupId), listOf(masked))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(99)), listOf(masked))
        }
        assertThrows(IllegalArgumentException::class.java) {
            masked.copy(kind = ProPixelEffect.NONE, groupInsetBevel = true)
        }
        // The inherited method identity stays; v137 now admits linked paint through the model.
        val linked = mask.copy(placement = ProGroupMaskPlacement(linked = true))
        assertTrue(linked.isPlacedEffectMask())
        assertFalse(linked.isFixedEffectMask())
        assertEquals(linked, masked.copy(groupMask = linked).groupMask)
        assertThrows(IllegalArgumentException::class.java) {
            masked.copy(groupMask = mask.copy(placement = ProGroupMaskPlacement(
                canvasExtent = ProGroupMaskCanvasExtent(size, ProPixelSize(128, 128)))))
        }
        // v138 admits a separate editable selection; v136/v137 wire refusal is retained in Android codec tests.
        val selected = mask.copy(selection = ProCompoundSelection())
        assertTrue(selected.isEditableEffectMask())
        assertFalse(selected.isPlacedEffectMask())
        assertFalse(selected.isFixedEffectMask())
        assertEquals(selected, masked.copy(groupMask = selected).groupMask)
        assertThrows(IllegalArgumentException::class.java) {
            document(listOf(effect.copy(maskId = composition.id, groupMask = composition)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            document(listOf(masked, other.copy(maskId = mask.id, groupMask = mask)))
        }
        assertNull(document(listOf(effect)).withGroupEffectMask(groupId, effect.id, null,
            mask.copy(artboard = ProPixelSize(32, 32))))
    }

    @Test fun sharedPointBudgetCountsCompositionAndEffectMasksSeparately() {
        val points = List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { ProMaskPoint(.5f, .5f) }
        val full = ProMaskCoverage(List(ProMaskCoverage.MAX_POINTS / points.size) {
            ProMaskStroke(points, .05f, 0)
        })
        val mask = ProGroupMask(id(21), groupId, size, coverage = full)
        val atLimit = document(listOf(effect.copy(maskId = mask.id, groupMask = mask)),
            composition.copy(coverage = full))
        assertEquals(ProMath.MAX_PAINTED_POINTS, ProMath.paintedPointCount(atLimit))
        assertTrue(ProMath.valid(atLimit))
        val excess = ProGroupMask(id(22), groupId, size, coverage = ProMaskCoverage(listOf(stroke(.5f))))
        val aboveLimit = document(listOf(effect.copy(maskId = mask.id, groupMask = mask),
            other.copy(maskId = excess.id, groupMask = excess)), composition.copy(coverage = full))
        assertEquals(ProMath.MAX_PAINTED_POINTS + 1, ProMath.paintedPointCount(aboveLimit))
        assertFalse(ProMath.valid(aboveLimit))
    }

    private fun document(effects: List<ProEffectInstance>, groupMask: ProGroupMask = composition): ProDocument {
        val layers = listOf(
            ProLayer("content://fixture/filter/first", layerId = id(1), sourceSize = size),
            ProLayer("content://fixture/filter/sibling", layerId = id(2), sourceSize = size)
        )
        val group = ProLayerNode.Group(groupId, "Filters", listOf(ProLayerNode.Layer(id(1))),
            mask = groupMask, effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), effects))
        return ProDocument(layers, canvasSize = size,
            layerTree = ProLayerTree(listOf(group, ProLayerNode.Layer(id(2)))))
    }

    private fun stroke(x: Float) = ProMaskStroke(listOf(ProMaskPoint(x, .5f)), .05f, 0)
    private fun id(value: Int) = "13600000-0000-4000-8000-" + value.toString().padStart(12, '0')
}

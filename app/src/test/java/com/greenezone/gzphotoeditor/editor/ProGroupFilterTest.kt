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
        // Native v139 admits only alpha-preserving Group bevel coverage; it remains spatial.
        val bevel = masked.copy(kind = ProPixelEffect.NONE, groupInsetBevel = true)
        assertTrue(bevel.isSpatial)
        assertTrue(bevel.acceptsGroupMask)
        assertSame(mask, bevel.groupMask)
        assertThrows(IllegalArgumentException::class.java) { bevel.copy(groupMask = null) }
        // Native v143 admits an independent destination mask for both expanding styles.
        for (style in listOf(
            bevel.copy(groupInsetBevel = false, groupShadow = true,
                amount = ProGroupShadow.amount(ProGroupShadow.DEFAULT_DISTANCE)),
            bevel.copy(groupInsetBevel = false, groupOuterStroke = ProGroupStrokeColor.BLACK,
                amount = ProGroupStroke.amount(ProGroupStroke.DEFAULT_WIDTH))
        )) {
            assertTrue(style.isSpatial)
            assertTrue(style.expandsGroupAlpha)
            assertTrue(style.acceptsGroupMask)
            assertEquals(bevel.id, style.id)
            assertEquals(mask.id, style.maskId)
            assertSame(mask, style.groupMask)
            assertSame(style, ProEffectStack(
                ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(style)).effects.single())
            assertThrows(IllegalArgumentException::class.java) { style.copy(groupMask = null) }
            assertThrows(IllegalArgumentException::class.java) {
                ProEffectStack(ProEffectOwner(ProEffectScope.LAYER_CONTENT, groupId), listOf(style))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProEffectStack(ProEffectOwner(ProEffectScope.LAYER_CONTENT, groupId), listOf(bevel))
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

    @Test fun bevelMaskKeepsSpatialIdentityAndExactAttachmentOwnership() {
        val bevel = effect.copy(kind = ProPixelEffect.NONE, groupInsetBevel = true)
        val before = document(listOf(bevel, other))
        val mask = ProGroupMask(id(21), groupId, size,
            selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, 0.0, .5, 1.0)))),
            placement = ProGroupMaskPlacement(x = .125, linked = true))
        val after = requireNotNull(before.withGroupEffectMask(groupId, bevel.id, null, mask))
        val group = after.layerTree!!.node(groupId) as ProLayerNode.Group
        val changed = group.effectStack!!.effects[0]
        assertEquals(bevel.id, changed.id)
        assertTrue(changed.isSpatial)
        assertEquals(mask.id, changed.maskId)
        assertSame(mask, changed.groupMask)
        assertSame(other, group.effectStack!!.effects[1])
        assertSame(composition, group.mask)
        assertEquals(before.layers, after.layers)
        assertEquals(before.layerTree!!.node(id(2)), after.layerTree!!.node(id(2)))
        assertNull(after.withGroupEffectMask(groupId, bevel.id, null, mask))
        assertNull(after.withGroupEffectMask(groupId, bevel.id, mask.copy(), null))
        assertNull(after.withGroupEffectMask(groupId, other.id, mask, null))
        val locked = after.copy(layerTree = requireNotNull(after.layerTree!!.lock(groupId, true)))
        assertNull(locked.withGroupEffectMask(groupId, bevel.id, mask, null))
        val history = ProHistory().checkpoint(before, after)
        assertEquals(1, history.undo.size)
        val (undone, redoHistory) = requireNotNull(history.undo(after))
        assertEquals(before, undone)
        assertEquals(after, redoHistory.redo(undone)?.first)
        assertEquals(before, after.withGroupEffectMask(groupId, bevel.id, mask, null))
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

    @Test fun effectOwnedOpacityKeepsTargetAndRejectsCompositionReuse() {
        val before = document(listOf(effect, other))
        val reduced = ProMaskStroke(listOf(ProMaskPoint(.75f, .5f)), .05f, 0, opacityPercent = 50)
        val mask = ProGroupMask(id(21), groupId, size,
            coverage = ProMaskCoverage(listOf(reduced)), effectId = effect.id)
        val after = requireNotNull(before.withGroupEffectMask(groupId, effect.id, null, mask))
        val group = after.layerTree!!.node(groupId) as ProLayerNode.Group
        assertSame(composition, group.mask)
        assertSame(other, group.effectStack!!.effects[1])
        assertSame(mask, group.effectStack!!.effects[0].groupMask)
        assertEquals(before.layers, after.layers)
        assertEquals(before.layerTree!!.node(id(2)), after.layerTree!!.node(id(2)))
        assertNull(before.withGroupEffectMask(groupId, other.id, null, mask))
        assertNull(after.withGroupEffectMask(groupId, effect.id, mask.copy(), null))
        assertNull(after.layerTree!!.groupMask(groupId, mask))
        assertThrows(IllegalArgumentException::class.java) { document(listOf(effect, other), mask) }
        assertThrows(IllegalArgumentException::class.java) {
            other.copy(maskId = mask.id, groupMask = mask)
        }
        val history = ProHistory().checkpoint(before, after)
        assertEquals(1, history.undo.size)
        val (undone, redo) = requireNotNull(history.undo(after))
        assertEquals(before, undone)
        assertEquals(after, redo.redo(undone)?.first)

        val points = List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { ProMaskPoint(.5f, .5f) }
        val full = ProMaskCoverage(List(ProMaskCoverage.MAX_POINTS / points.size) {
            ProMaskStroke(points, .05f, 0, opacityPercent = 50)
        })
        val bounded = mask.copy(coverage = full)
        assertNull(bounded.append(reduced))
        val compositionFull = composition.copy(coverage = ProMaskCoverage(full.strokes.map {
            ProMaskStroke(it.points, it.radius, it.target)
        }))
        val atLimit = document(listOf(effect.copy(maskId = bounded.id, groupMask = bounded)), compositionFull)
        assertEquals(ProMath.MAX_PAINTED_POINTS, ProMath.paintedPointCount(atLimit))
        assertTrue(ProMath.valid(atLimit))
        val extra = ProGroupMask(id(22), groupId, size,
            coverage = ProMaskCoverage(listOf(reduced)), effectId = other.id)
        val overflow = document(listOf(effect.copy(maskId = bounded.id, groupMask = bounded),
            other.copy(maskId = extra.id, groupMask = extra)), compositionFull)
        assertFalse(ProMath.valid(overflow))
        val path = listOf(ProMaskPoint(0f, .5f), ProMaskPoint(1f, .5f))
        val excessive = ProMaskStroke(path, 1f / 8192, 0, opacityPercent = 50, flowPercent = 50)
        assertNull("Reduced opacity cannot evade a single-stroke dab limit",
            mask.copy(coverage = ProMaskCoverage()).append(excessive))
        val flow = ProMaskStroke(path, 1f / 1024, 0, opacityPercent = 50, flowPercent = 50)
        assertEquals(2050, flow.reservedDabs(size))
        fun flowDocument(count: Int): ProDocument {
            val painted = mask.copy(coverage = ProMaskCoverage(List(count) { flow }))
            return document(listOf(effect.copy(maskId = painted.id, groupMask = painted)))
        }
        assertTrue(ProMath.valid(flowDocument(15)))
        assertEquals(32800, ProMath.maskDabCount(flowDocument(16)))
        assertFalse("Reduced opacity cannot evade the whole-document dab limit", ProMath.valid(flowDocument(16)))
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

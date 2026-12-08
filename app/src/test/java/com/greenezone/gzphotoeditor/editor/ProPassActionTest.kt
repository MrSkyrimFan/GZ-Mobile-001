package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProPassActionTest {
    private val size = ProPixelSize(32, 32)
    private val pass = ProGroupCompositing.PASS_THROUGH

    @Test
    fun passThroughOpacityKeepsItsModeMasksAndIndependentTargets() {
        val firstLayer = adjustment(1, "First child")
        val secondLayer = adjustment(2, "Nested child")
        val untouchedLayer = adjustment(3, "Unchanged child")
        val mask = ProGroupMask(id(201), id(101), size, ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, .25, .5, .75)))))
        val first = ProLayerNode.Group(id(101), "First pass", listOf(ProLayerNode.Layer(id(1))),
            opacity = 1f, mask = mask, compositing = pass)
        val nested = ProLayerNode.Group(id(103), "Nested pass", listOf(ProLayerNode.Layer(id(2))),
            compositing = pass)
        val second = ProLayerNode.Group(id(102), "Second pass", listOf(nested), opacity = 0f, compositing = pass)
        val parent = ProLayerNode.Group(id(100), "Parent", listOf(first, second), compositing = pass)
        val isolated = ProLayerNode.Group(id(104), "Isolated witness", listOf(ProLayerNode.Layer(id(3))), visible = false)
        val before = ProDocument(listOf(firstLayer, secondLayer, untouchedLayer), canvasSize = size,
            background = ProBackground.TRANSPARENT, layerTree = ProLayerTree(listOf(parent, isolated)))
        assertTrue(ProMath.valid(before))
        assertEquals(ProGroupOpacityActionPattern(1f, pass), ProEffectActions.captureGroupOpacity(before, first.id))
        assertEquals(ProGroupOpacityActionPattern(1f), ProEffectActions.captureGroupOpacity(before, isolated.id))
        // This extension changes opacity capture only; pass-through effect stacks remain unsupported.
        assertTrue(ProEffectActions.capture(before, first.id) is ProActionCapture.Declined)

        val action = ProEffectAction(id(301), "Pass opacity", ProGroupOpacityActionPattern(.5f, pass))
        val plan = (ProEffectActions.preflight(before, setOf(second.id, first.id), action) as ProActionPreflight.Ready).plan
        assertEquals(listOf(first.id, second.id), plan.targets.map { it.id })
        assertEquals(2, plan.changedCount)
        val applied = (ProEffectActions.apply(plan, before) as ProActionApplication.Applied).document
        val expected = before.copy(layerTree = ProLayerTree(listOf(
            parent.copy(children = listOf(first.copy(opacity = .5f), second.copy(opacity = .5f))), isolated)))
        assertEquals(expected, applied)
        assertEquals(before.layers, applied.layers)
        assertSame(mask, (applied.layerTree?.node(first.id) as ProLayerNode.Group).mask)
        assertEquals(nested, applied.layerTree?.node(nested.id))
        assertEquals(isolated, applied.layerTree?.node(isolated.id))
        assertTrue(ProEffectActions.apply(plan, before.copy()) is ProActionApplication.Declined)
        val repeated = (ProEffectActions.preflight(applied, setOf(first.id, second.id), action) as ProActionPreflight.Ready).plan
        assertEquals(0, repeated.changedCount)
        assertSame(ProActionApplication.Unchanged, ProEffectActions.apply(repeated, applied))

        val oldIsolated = ProEffectAction(id(302), "Old isolated", ProGroupOpacityActionPattern(.5f))
        declined(before, setOf(first.id), oldIsolated, "First pass must use Isolated compositing")
        declined(before, setOf(isolated.id), action, "Isolated witness must use Pass through compositing")
        declined(before, setOf(first.id, isolated.id), action, "sibling groups")
        assertEquals(ProGroupOpacityActionPattern(.5f).scope, action.pattern.scope)
    }

    @Test
    fun passThroughOpacityRefusesLockedWrongLevelAndAppendTargetsAtomically() {
        val a = adjustment(1, "First")
        val b = adjustment(2, "Second")
        val first = ProLayerNode.Group(id(101), "First pass", listOf(ProLayerNode.Layer(id(1))), compositing = pass)
        val second = ProLayerNode.Group(id(102), "Locked pass", listOf(ProLayerNode.Layer(id(2))),
            locked = true, compositing = pass)
        val before = ProDocument(listOf(a, b), canvasSize = size, background = ProBackground.TRANSPARENT,
            layerTree = ProLayerTree(listOf(first, second)))
        val action = ProEffectAction(id(301), "Pass opacity", ProGroupOpacityActionPattern(.5f, pass))
        assertNull(ProEffectActions.captureGroupOpacity(before, second.id))
        declined(before, setOf(first.id, second.id), action, "Locked pass is locked")
        declined(before, setOf(first.id, id(1)), action, "sibling groups")
        declined(before, setOf(id(1)), action, "Pass through sibling groups")
        val append = ProEffectActions.preflight(before, setOf(first.id), action, ProEffectActionMode.APPEND)
        assertEquals(ProActionPreflight.Declined("This action sets group opacity to a single value."), append)
        assertEquals(first, before.layerTree?.node(first.id))
        assertEquals(second, before.layerTree?.node(second.id))

        val ancestor = ProLayerNode.Group(id(103), "Locked parent", listOf(first), locked = true, compositing = pass)
        val locked = before.copy(layerTree = ProLayerTree(listOf(ancestor, second)))
        assertNull(ProEffectActions.captureGroupOpacity(locked, first.id))
        declined(locked, setOf(first.id), action, "First pass is locked")
    }

    @Test
    fun passThroughOpacityChecksNativeAndConfiguredExportScratch() {
        val layer = adjustment(1, "Backdrop adjustment")
        val child = ProLayerNode.Group(id(101), "Target pass", listOf(ProLayerNode.Layer(id(1))), compositing = pass)
        val parent = ProLayerNode.Group(id(102), "Half parent", listOf(child), opacity = .5f, compositing = pass)
        val before = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT,
            canvasSize = ProPixelSize(2048, 2048), layerTree = ProLayerTree(listOf(parent)))
        val action = ProEffectAction(id(301), "Half pass", ProGroupOpacityActionPattern(.5f, pass))
        val targets = setOf(child.id)
        val ready = (ProEffectActions.preflight(before, targets, action) as ProActionPreflight.Ready).plan
        val applied = (ProEffectActions.apply(ready, before) as ProActionApplication.Applied).document
        assertTrue(ProRaster.supportsGroupComposition(applied, ProPixelSize(2048, 2048)))
        assertFalse(ProRaster.supportsGroupComposition(applied, ProPixelSize(2049, 2049)))
        val reason = "The resulting group opacity exceeds the group rendering budget."
        assertEquals(ProActionPreflight.Declined(reason),
            ProEffectActions.preflight(before, targets, action, exportSize = ProPixelSize(2049, 2049)))
        val tooLarge = before.copy(canvasSize = ProPixelSize(2049, 2049))
        assertEquals(ProActionPreflight.Declined(reason), ProEffectActions.preflight(tooLarge, targets, action))
        val forged = ProEffectActionPlan(before, action, ProEffectActionMode.REPLACE, ready.targets,
            ProPixelSize(2049, 2049))
        assertEquals(ProActionApplication.Declined(reason), ProEffectActions.apply(forged, before))
        assertEquals(1f, (before.layerTree?.node(child.id) as ProLayerNode.Group).opacity)
    }

    private fun declined(document: ProDocument, ids: Set<String>, action: ProEffectAction, reason: String) {
        val result = ProEffectActions.preflight(document, ids, action)
        assertTrue(result is ProActionPreflight.Declined)
        assertTrue((result as ProActionPreflight.Declined).message, result.message.contains(reason))
    }

    private fun adjustment(number: Int, name: String) =
        ProLayer("", name = name, kind = ProLayerKind.ADJUSTMENT, effect = ProPixelEffect.INVERT, layerId = id(number))

    private fun id(number: Int) = "91000000-0000-4000-8000-" + number.toString().padStart(12, '0')
}

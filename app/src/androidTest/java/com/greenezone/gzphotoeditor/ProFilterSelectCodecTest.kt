package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.hypot

@RunWith(AndroidJUnit4::class)
class ProFilterSelectCodecTest {
    private val size = ProPixelSize(128, 96)
    private val groupId = id(10)
    private val effectId = id(30)

    @Test fun native138KeepsIndependentSelectionsRefinementPaintAndOlderForms() {
        val fixed = mask()
        val fixedBytes = ProStore.encode(document(fixed))
        val placed = fixed.copy(placement = ProGroupMaskPlacement(x = .125, linked = true))
        val placedBytes = ProStore.encode(document(placed))
        assertEquals(136, JSONObject(fixedBytes).getInt("version"))
        assertEquals(137, JSONObject(placedBytes).getInt("version"))
        val rectangle = rectangle()
        val refined = rectangle.copyWithRefinement(ProAuthoredSelectionStep.FEATHER, 4)
        val ellipse = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Ellipse(.125, .125, .5, .75))))
        val combined = requireNotNull(refined.combineSaved(ellipse, ProSelectionCombine.SUBTRACT))
        val combinedRefined = requireNotNull(combined.refineCoverage(
            ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.GROW, 2)))
        val cases = listOf(ProCompoundSelection(), rectangle, refined,
            rectangle.copyWithRefinement(ProAuthoredSelectionStep.GROW, 3),
            rectangle.copyWithRefinement(ProAuthoredSelectionStep.SHRINK, 2),
            requireNotNull(refined.invertStep()), combined, combinedRefined,
            requireNotNull(combined.invertStep()))
        for (selection in cases) {
            val selected = placed.copy(selection = selection, density = 173, inverted = true, enabled = false)
            val base = document(selected)
            val channel = ProSavedSelectionChannel(id(50), "Independent range", selection)
            val original = base.copy(savedSelections = ProSavedSelections(listOf(channel)))
            val bytes = ProStore.encode(original)
            assertEquals(138, JSONObject(bytes).getInt("version"))
            assertEquals(original, ProStore.decode(bytes))
            assertEquals(bytes, ProStore.encode(requireNotNull(ProStore.decode(bytes))))
            val project = requireNotNull(ProStore.decodeProject(
                ProStore.encodeProject(original, document(placed)).toString(Charsets.UTF_8)))
            assertEquals(original, project.document)
            assertEquals(placedBytes, ProStore.encode(project.resetDocument))
            val revised = selected.withEdgeRefinement(ProAuthoredSelectionStep.FEATHER, 6)
            val changed = requireNotNull(original.withGroupEffectMask(groupId, effectId, selected, revised))
            assertSame(original.savedSelections, changed.savedSelections)
            assertEquals(selection, channel.selection)
            assertSame(group(original).mask, group(changed).mask)
            assertEquals(selected.coverage, revised.coverage)
            assertEquals(selected.placement, revised.placement)
            val cleared = requireNotNull(base.withGroupEffectMask(groupId, effectId, selected,
                selected.copy(selection = null, density = 255, inverted = false, enabled = true)))
            assertEquals(placedBytes, ProStore.encode(cleared))
        }
        assertEquals(fixedBytes, ProStore.encode(requireNotNull(ProStore.decode(fixedBytes))))
        assertEquals(placedBytes, ProStore.encode(requireNotNull(ProStore.decode(placedBytes))))
    }

    @Test fun selectionWireKeepsDowngradeRefusalsAndTheSharedVectorBudget() {
        val selected = mask().copy(selection = rectangle().copyWithRefinement(ProAuthoredSelectionStep.FEATHER, 4),
            placement = ProGroupMaskPlacement(linked = true))
        val wire = ProStore.encode(document(selected))
        fun rejects(label: String, mutate: (JSONObject) -> Unit) {
            val root = JSONObject(wire)
            mutate(root)
            assertNull(label, ProStore.decode(root.toString()))
        }
        rejects("v136 stays paint only") { it.put("version", 136) }
        rejects("v137 stays paint only") { it.put("version", 137) }
        rejects("A future version is not admitted") { it.put("version", 139) }
        rejects("v138 requires a selection attachment") {
            effect(it).put("groupFilterMask", ProGroupMaskCodec.encode(selected.copy(selection = null)))
        }
        rejects("Refinement needs a base") { filter(it).remove("operations") }
        rejects("Imported alpha is still separate") { filter(it).put("pixelBase", JSONObject()) }
        rejects("Canvas references are still separate") {
            filter(it).getJSONObject("placement").put("canvasExtent", JSONObject()
                .put("referenceWidth", 64).put("referenceHeight", 48).put("canvasWidth", 128).put("canvasHeight", 96))
        }
        rejects("Foreign owner") { filter(it).put("group", id(99)) }
        rejects("No mask identity borrowing") { filter(it).put("id", id(20)) }
        rejects("No unbounded vector field") { filter(it).put("operations", JSONArray().put(JSONObject())) }
        rejects("Noninteger refinement radius") {
            val value = filter(it).getJSONObject(ProAuthoredRefinementCodec.FIELD)
            value.put("radius", 4.5)
        }

        val operation = ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(.25, .25, .75, .75))
        val full = ProCompoundSelection(List(ProCompoundSelection.MAX_OPERATIONS) { operation })
        val first = mask().copy(selection = full)
        val second = first.copy(id = id(22))
        val composition = first.copy(id = id(20))
        val base = document(first, composition, second)
        assertEquals(ProMath.MAX_COMPOUND_OPERATIONS, 3 * full.participatingOperations)
        assertTrue(ProMath.valid(base))
        val root = JSONObject(ProStore.encode(base))
        assertEquals(base, ProStore.decode(root.toString()))
        val overflow = JSONObject(effect(root).toString()).put("id", id(32)).put("groupFilterMask",
            ProGroupMaskCodec.encode(mask().copy(id = id(23), selection = rectangle())))
        group(root).getJSONObject("groupEffectStack").getJSONArray("instances").put(overflow)
        assertNull("97 shared vector operations must be refused before typed decode", ProStore.decode(root.toString()))

        // Each mask is individually within its lasso bound; their combined document is not.
        val lasso = ProSelectionShape.Lasso(List(400) { index ->
            val angle = 2.0 * Math.PI * index / 400
            ProSelectionPoint(.5 + .25 * kotlin.math.cos(angle), .5 + .25 * kotlin.math.sin(angle))
        })
        val manyPoints = ProCompoundSelection(List(5) {
            ProSelectionOperation(ProSelectionCombine.REPLACE, lasso)
        })
        val withPoints = document(mask().copy(selection = manyPoints),
            mask().copy(id = id(20), selection = manyPoints))
        assertTrue(ProMath.valid(withPoints))
        val pointsRoot = JSONObject(ProStore.encode(withPoints))
        val extra = JSONObject(effect(pointsRoot).toString()).put("id", id(31)).put("groupFilterMask",
            ProGroupMaskCodec.encode(mask().copy(id = id(22), selection =
                ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE, lasso))))))
        group(pointsRoot).getJSONObject("groupEffectStack").getJSONArray("instances").put(extra)
        assertNull("4400 shared lasso points cannot bypass the 4096 limit", ProStore.decode(pointsRoot.toString()))
    }

    @Test fun selectedCoverageUsesAuthoredRefinementAndPlacedPaintAtNativeAndProxySizes() {
        val base = mask().copy(selection = rectangle().copyWithRefinement(ProAuthoredSelectionStep.FEATHER, 4),
            placement = ProGroupMaskPlacement(x = .125, linked = true))
        val stack = requireNotNull(group(document(base)).effectStack)
        val reader = ProGroupEffectMaskTiles(stack, size, originX = 8, originY = 6)
        val output = IntArray(120 * 90)
        assertTrue(reader.read(stack.owner, effectId, base.id, ProEffectTile(0, 0, 120, 90), output))
        var count = 0
        for (y in 6 until 96) for (x in 8 until 128) {
            val distance = hypot(x + .5 - 80.0, y + .5 - 48.0)
            if (abs(distance - 4.8) < 1.5) continue
            var weighted = 0
            for (dy in -4..4) for (dx in -4..4) {
                if (x + dx in 48 until 112 && y + dy in 24 until 72) {
                    weighted += 255 * (5 - abs(dx)) * (5 - abs(dy))
                }
            }
            val expected = if (distance < 4.8) 0 else (weighted + 625 / 2) / 625
            assertEquals("Independent triangular coverage $x,$y", expected, output[(y - 6) * 120 + x - 8])
            count++
        }
        assertTrue(count > 10_000)
        val proxy = ProGroupEffectMaskTiles(stack, ProPixelSize(64, 48))
        fun sample(x: Int, y: Int): Int {
            val result = intArrayOf(-1)
            assertTrue(proxy.read(stack.owner, effectId, base.id, ProEffectTile(x, y, 1, 1), result))
            return result.single()
        }
        assertEquals("Proxy selected interior", 255, sample(32, 20))
        assertEquals("Proxy outside selection", 0, sample(16, 20))
        assertEquals("Proxy placed painted hole", 0, sample(40, 24))
        assertEquals("Proxy fully outside authored height", 0, sample(32, 4))
    }

    private fun ProCompoundSelection.copyWithRefinement(step: ProAuthoredSelectionStep, radius: Int) =
        ProCompoundSelection(operations, ProAuthoredSelectionRefinement(size, step, radius))

    private fun rectangle() = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
        ProSelectionShape.Rectangle(.25, .25, .75, .75))))

    private fun mask() = ProGroupMask(id(21), groupId, size, coverage = ProMaskCoverage(listOf(
        ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .05f, 0))))

    private fun document(mask: ProGroupMask, composition: ProGroupMask = ProGroupMask(id(20), groupId, size),
        second: ProGroupMask? = null): ProDocument {
        val photo = ProLayer("content://fixture/selection/photo", layerId = id(1), sourceSize = size)
        fun effect(identity: String, owned: ProGroupMask) =
            ProEffectInstance(identity, ProPixelEffect.INVERT, maskId = owned.id, groupMask = owned)
        val effects = listOfNotNull(effect(effectId, mask), second?.let { effect(id(31), it) })
        val group = ProLayerNode.Group(groupId, "Selected effect", listOf(ProLayerNode.Layer(id(1))),
            mask = composition, effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), effects))
        return ProDocument(listOf(photo), canvasSize = size, background = ProBackground.TRANSPARENT,
            layerTree = ProLayerTree(listOf(group)))
    }
    private fun group(document: ProDocument) = document.layerTree!!.node(groupId) as ProLayerNode.Group
    private fun group(root: JSONObject) = root.getJSONArray("layerTree").getJSONObject(0)
    private fun effect(root: JSONObject) = group(root).getJSONObject("groupEffectStack").getJSONArray("instances").getJSONObject(0)
    private fun filter(root: JSONObject) = effect(root).getJSONObject("groupFilterMask")
    private fun id(n: Int) = "13800000-0000-4000-8000-" + n.toString().padStart(12, '0')
}

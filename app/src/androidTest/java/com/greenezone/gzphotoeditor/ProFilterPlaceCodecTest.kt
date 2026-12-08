package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProFilterPlaceCodecTest {
    private val size = ProPixelSize(128, 96)
    private val groupId = id(11)
    private val effectId = id(30)
    private val maskId = id(24)

    @Test fun native137KeepsPlacementResetAndTheFixed136Representation() {
        val fixed = paint(maskId, groupId)
        val baseline = simple(fixed)
        val legacy = ProStore.encode(baseline)
        assertEquals(136, JSONObject(legacy).getInt("version"))
        val placements = listOf(
            ProGroupMaskPlacement(linked = true),
            ProGroupMaskPlacement(x = .125, y = -.125),
            ProGroupMaskPlacement(x = .125, y = .125, linked = true,
                scalePercent = 50, rotationHundredths = 9_000)
        )
        for (placement in placements) {
            val mask = fixed.copy(placement = placement, enabled = false, density = 173, inverted = true)
            val document = simple(mask)
            val encoded = ProStore.encode(document)
            val json = JSONObject(encoded)
            assertEquals(137, json.getInt("version"))
            assertEquals(if (placement.isRotated) 8 else 6, filter(json).getInt("version"))
            assertEquals(document, ProStore.decode(encoded))
            assertEquals(encoded, ProStore.encode(requireNotNull(ProStore.decode(encoded))))
            val reopened = requireNotNull(ProStore.decodeProject(
                ProStore.encodeProject(document, baseline).toString(Charsets.UTF_8)))
            assertEquals(document, reopened.document)
            assertEquals(legacy, ProStore.encode(reopened.resetDocument))
            val restored = requireNotNull(document.withGroupEffectMask(groupId, effectId, mask, fixed))
            assertEquals(legacy, ProStore.encode(restored))
            assertSame(group(document).mask, group(restored).mask)
        }
        assertEquals(legacy, ProStore.encode(requireNotNull(ProStore.decode(legacy))))
    }

    @Test fun native137RejectsDowngradesUnsupportedCoverageAndBudgetOverflow() {
        val mask = paint(maskId, groupId).copy(placement = ProGroupMaskPlacement(
            x = .125, linked = true, scalePercent = 50, rotationHundredths = 9_000))
        val wire = ProStore.encode(simple(mask))
        fun rejects(label: String, change: (JSONObject) -> Unit) {
            val json = JSONObject(wire)
            change(json)
            assertNull(label, ProStore.decode(json.toString()))
        }
        rejects("A placed mask cannot be downgraded to fixed v136") { it.put("version", 136) }
        rejects("No unreserved future wire") { it.put("version", 138) }
        rejects("v137 requires a placed effect attachment") {
            effect(it).put("groupFilterMask", ProGroupMaskCodec.encode(mask.copy(placement = ProGroupMaskPlacement())))
        }
        rejects("Placement cannot be moved to the composition owner") {
            group(it).put("mask", ProGroupMaskCodec.encode(mask.copy(id = id(21))))
            effect(it).put("groupFilterMask", ProGroupMaskCodec.encode(mask.copy(placement = ProGroupMaskPlacement())))
        }
        rejects("Independent composition identity cannot be reused") { filter(it).put("id", id(21)) }
        rejects("Selection is a separate feature") { filter(it).put("operations", JSONArray()) }
        rejects("Imported alpha is a separate feature") { filter(it).put("pixelBase", JSONObject()) }
        rejects("Canvas extent is a separate feature") {
            placement(it).put("canvasExtent", JSONObject().put("referenceWidth", 64).put("referenceHeight", 48)
                .put("canvasWidth", 128).put("canvasHeight", 96))
        }
        rejects("No extra placement fields") { placement(it).put("shear", 1) }
        rejects("Position is bounded") { placement(it).put("x", 1.001) }
        rejects("Scale is bounded") { placement(it).put("scalePercent", 401) }
        rejects("Scale uses exact integer steps") { placement(it).put("scalePercent", 50.5) }
        rejects("Rotation is bounded") { placement(it).put("rotationHundredths", 18_001) }
        rejects("Link is a boolean") { placement(it).put("linked", "true") }
        rejects("Placement wire must match the stored geometry") { filter(it).put("version", 6) }

        val fullPoints = List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { ProMaskPoint(.5f, .5f) }
        val full = ProMaskCoverage(List(ProMaskCoverage.MAX_POINTS / fullPoints.size) {
            ProMaskStroke(fullPoints, .05f, 0)
        })
        val budget = JSONObject(wire)
        group(budget).getJSONObject("mask").put("strokes", ProMaskStrokeCodec.encode(full))
        filter(budget).put("strokes", ProMaskStrokeCodec.encode(full))
        val atLimit = requireNotNull(ProStore.decode(budget.toString()))
        assertEquals(ProMath.MAX_PAINTED_POINTS, ProMath.paintedPointCount(atLimit))
        val extra = paint(id(25), groupId)
        val another = JSONObject(effect(budget).toString()).put("id", id(31)).put("kind", "THRESHOLD")
            .put("groupFilterMask", ProGroupMaskCodec.encode(extra))
        group(budget).getJSONObject("groupEffectStack").getJSONArray("instances").put(another)
        assertNull("Placed masks cannot bypass the shared paint budget", ProStore.decode(budget.toString()))

        val malformedReset = JSONObject(wire).put("resetDocument", JSONObject()
            .put("empty", true).put("version", 137))
        assertNull("Portable recovery cannot silently discard a malformed v137 baseline",
            ProStore.decodeProject(malformedReset.toString()))
    }

    @Test fun nestedTransformMovesLinkedAttachmentsOnceAndKeepsTheirOwners() {
        val before = nested()
        val original = ProStore.encode(before)
        val tree = requireNotNull(before.layerTree)
        val selected = group(before)
        val child = group(before, id(12))
        val parent = group(before, id(10))
        val sibling = group(before, id(13))
        assertTrue(ProLayerArrangement.canOffsetGroup(before, groupId))

        val translated = applied(ProLayerArrangement.offsetGroup(before, groupId, 8, -6))
        assertPlacement(filterMask(translated), .1875, .0625, 100, -9_000)
        assertPlacement(requireNotNull(group(translated, id(12)).mask), .0625, -.0625, 100, 0)
        assertPlacement(filterMask(translated, id(12), id(32)), -.0625, -.0625, 150, 18_000)
        assertSame(selected.mask, group(translated).mask)
        assertSame(filterMask(before, id(12), id(31)), filterMask(translated, id(12), id(31)))

        val transformed = applied(ProLayerArrangement.transformGroup(before, groupId, 8, -4, 50, 90))
        // Independent native-pixel calculation: rotate the old (16,12) offset after halving,
        // then add (8,-4): (2,4). The non-square artboard must not rotate normalized axes.
        assertPlacement(filterMask(transformed), 2.0 / 128, 4.0 / 96, 50, 0)
        assertPlacement(requireNotNull(group(transformed, id(12)).mask), 8.0 / 128, -4.0 / 96, 50, 9_000)
        assertPlacement(filterMask(transformed, id(12), id(32)), 8.0 / 128, -12.0 / 96, 75, -9_000)
        assertSame(selected.mask, group(transformed).mask)
        assertSame(filterMask(before, id(12), id(31)), filterMask(transformed, id(12), id(31)))
        assertFalse(requireNotNull(group(transformed, id(12)).effectStack).effects.last().enabled)
        assertFalse(filterMask(transformed, id(12), id(32)).enabled)
        assertEquals(filterMask(before).copy(placement = filterMask(transformed).placement), filterMask(transformed))
        assertEquals(requireNotNull(child.mask).copy(placement = requireNotNull(group(transformed, id(12)).mask).placement),
            group(transformed, id(12)).mask)
        assertSame(parent.mask, group(transformed, id(10)).mask)
        assertSame(parent.effectStack, group(transformed, id(10)).effectStack)
        assertEquals(sibling, group(transformed, id(13)))
        assertEquals(before.layers[2], transformed.layers[2])
        assertEquals(before.layers[3], transformed.layers[3])
        assertEquals(.65625f, transformed.layers[0].x, .000001f)
        assertEquals(.5f - 20f / 96, transformed.layers[0].y, .000001f)
        assertEquals(.125f, transformed.layers[0].scale, 0f)
        assertEquals(90f, transformed.layers[0].rotationDegrees, 0f)
        assertTrue(ProMath.valid(transformed))
        assertEquals(transformed, ProStore.decode(ProStore.encode(transformed)))
        val history = ProHistory().checkpoint(before, transformed)
        val (undone, redo) = requireNotNull(history.undo(transformed))
        assertEquals(before, undone)
        assertEquals(transformed, redo.redo(undone)?.first)
        assertEquals(original, ProStore.encode(before))

        fun refused(document: ProDocument, scale: Int, x: Int = 0) {
            val unchanged = ProStore.encode(document)
            assertTrue(ProLayerArrangement.transformGroup(document, groupId, x, 0, scale, 0) is
                ProArrangementResult.Declined)
            assertEquals(unchanged, ProStore.encode(document))
        }
        val edgeMask = filterMask(before).copy(placement = ProGroupMaskPlacement(x = 1.0, linked = true))
        refused(requireNotNull(before.withGroupEffectMask(groupId, effectId, filterMask(before), edgeMask)), 100, 8)
        val fractional = filterMask(before).copy(placement = ProGroupMaskPlacement(linked = true, scalePercent = 75))
        refused(requireNotNull(before.withGroupEffectMask(groupId, effectId, filterMask(before), fractional)), 50)
        refused(before.copy(layerTree = requireNotNull(tree.lock(id(10), true))), 50)
        val overlay = layer(5, .5f, .5f)
        val clipped = before.copy(layers = before.layers.take(3) + overlay + before.layers.last(),
            layerTree = ProLayerTree(listOf(parent, ProLayerNode.Layer(id(5), locked = true, clippingBase = parent.id), sibling)))
        refused(clipped, 50)
        assertFalse(ProLayerArrangement.canOffsetGroup(clipped, groupId))
    }

    @Test fun placedMaskReplaysAtIndependentNativeAndProxyCoordinates() {
        val mask = paint(maskId, groupId).copy(placement = ProGroupMaskPlacement(
            x = .125, y = .125, linked = true, scalePercent = 50, rotationHundredths = 9_000))
        val stack = requireNotNull(group(simple(mask)).effectStack)
        // Authored center (32,48), rotated/scaled around (64,48), translated (16,12) -> (80,44).
        val local = requireNotNull(mask.pointAt(80.0 / 128, 44.0 / 96))
        assertEquals(.25f, local.x, .000001f)
        assertEquals(.5f, local.y, .000001f)
        for (divisor in listOf(1, 2)) {
            val output = ProPixelSize(128 / divisor, 96 / divisor)
            val reader = ProGroupEffectMaskTiles(stack, output, originX = 7, originY = 5)
            fun coverage(x: Int, y: Int): Int {
                val values = intArrayOf(-1)
                assertTrue(reader.read(stack.owner, effectId, maskId,
                    ProEffectTile(x - 7, y - 5, 1, 1), values))
                return values.single()
            }
            assertEquals("Placed dab at scale $divisor", 0, coverage(80 / divisor, 44 / divisor))
            assertEquals("Unchanged coverage at scale $divisor", 255, coverage(16 / divisor, 12 / divisor))
            val untouched = intArrayOf(73)
            assertFalse(reader.read(stack.owner, id(99), maskId, ProEffectTile(0, 0, 1, 1), untouched))
            assertEquals(73, untouched.single())
        }
    }

    private fun simple(mask: ProGroupMask): ProDocument {
        val layer = layer(1, .5f, .5f)
        val composition = paint(id(21), groupId).copy(coverage = ProMaskCoverage())
        val group = ProLayerNode.Group(groupId, "Filter owner", listOf(ProLayerNode.Layer(id(1))),
            mask = composition, effectStack = stack(groupId, effectId to mask))
        return ProDocument(listOf(layer), canvasSize = size, background = ProBackground.TRANSPARENT,
            layerTree = ProLayerTree(listOf(group)))
    }

    private fun nested(): ProDocument {
        val selectedMask = paint(maskId, groupId).copy(placement = ProGroupMaskPlacement(
            x = .125, y = .125, linked = true, rotationHundredths = -9_000))
        val childComposition = paint(id(22), id(12)).copy(placement = ProGroupMaskPlacement(linked = true))
        val disabled = paint(id(26), id(12)).copy(enabled = false, placement = ProGroupMaskPlacement(
            x = -.125, linked = true, scalePercent = 150, rotationHundredths = 18_000))
        val childStack = stack(id(12), id(31) to paint(id(25), id(12)), id(32) to disabled)
        val child = ProLayerNode.Group(id(12), "Nested owner", listOf(ProLayerNode.Layer(id(2))),
            mask = childComposition, effectStack = requireNotNull(childStack.replace(childStack.effects.last().copy(enabled = false))))
        val selected = ProLayerNode.Group(groupId, "Selected owner", listOf(ProLayerNode.Layer(id(1)), child),
            mask = paint(id(21), groupId), effectStack = stack(groupId, effectId to selectedMask))
        fun stationaryMask(number: Int, owner: String) =
            paint(id(number), owner).copy(placement = ProGroupMaskPlacement(linked = true))
        val parent = ProLayerNode.Group(id(10), "Parent owner", listOf(selected, ProLayerNode.Layer(id(3))),
            mask = stationaryMask(20, id(10)), effectStack = stack(id(10), id(33) to stationaryMask(27, id(10))))
        val sibling = ProLayerNode.Group(id(13), "Sibling owner", listOf(ProLayerNode.Layer(id(4))),
            mask = stationaryMask(23, id(13)), effectStack = stack(id(13), id(34) to stationaryMask(28, id(13))))
        return ProDocument(listOf(layer(1, .25f, .25f), layer(2, .5f, .625f),
            layer(3, .75f, .75f), layer(4, .5f, .5f)), canvasSize = size, background = ProBackground.TRANSPARENT,
            layerTree = ProLayerTree(listOf(parent, sibling)))
    }

    private fun stack(owner: String, vararg masks: Pair<String, ProGroupMask>) =
        ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, owner), masks.map { (effect, mask) ->
            ProEffectInstance(effect, ProPixelEffect.INVERT, maskId = mask.id, groupMask = mask)
        })
    private fun paint(mask: String, owner: String) = ProGroupMask(mask, owner, size,
        coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.25f, .5f)), .08f, 0))))
    private fun layer(number: Int, x: Float, y: Float) = ProLayer("content://fixture/placement/$number",
        layerId = id(number), sourceSize = size, x = x, y = y, scale = .25f)
    private fun applied(result: ProArrangementResult) =
        (result as? ProArrangementResult.Applied)?.document ?: error("Expected applied Group transform, got $result")
    private fun group(document: ProDocument, owner: String = groupId) =
        requireNotNull(document.layerTree).node(owner) as ProLayerNode.Group
    private fun filterMask(document: ProDocument, owner: String = groupId, effect: String = effectId) =
        requireNotNull(requireNotNull(group(document, owner).effectStack).effects.single { it.id == effect }.groupMask)
    private fun assertPlacement(mask: ProGroupMask, x: Double, y: Double, scale: Int, angle: Int) {
        assertTrue(mask.placement.linked)
        assertEquals(x, mask.placement.x, .000000001)
        assertEquals(y, mask.placement.y, .000000001)
        assertEquals(scale, mask.placement.scalePercent)
        assertEquals(angle, mask.placement.rotationHundredths)
    }
    private fun group(root: JSONObject) = root.getJSONArray("layerTree").getJSONObject(0)
    private fun effect(root: JSONObject) =
        group(root).getJSONObject("groupEffectStack").getJSONArray("instances").getJSONObject(0)
    private fun filter(root: JSONObject) = effect(root).getJSONObject("groupFilterMask")
    private fun placement(root: JSONObject) = filter(root).getJSONObject("placement")
    private fun id(number: Int) = "13700000-0000-4000-8000-" + number.toString().padStart(12, '0')
}

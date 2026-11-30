package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionRefinement
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionStep
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPaintedEffectMask
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProSourcePlacement
import com.greenezone.gzphotoeditor.editor.ProEffectBrightnessRange
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProGroupMaskCodec
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProMaskStrokeCodec
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProSelectionTile
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProGroupMaskCodecTest {
    @Test fun sharedStrokeWireKeepsLiteralV9BytesAndLegacyExtraFields() {
        val expected = ProMaskCoverage(listOf(
            ProMaskStroke(listOf(ProMaskPoint(.25f, .5f), ProMaskPoint(.75f, .25f)), .125f, 96, .75f),
            ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .25f, 0, 1f)
        ))
        val literal = JSONArray(LEGACY_STROKES)
        assertEquals(3, ProMaskStrokeCodec.validateBudget(literal))
        assertEquals(expected, ProMaskStrokeCodec.decode(literal))
        assertEquals(LEGACY_STROKES, ProMaskStrokeCodec.encode(expected).toString())
        literal.getJSONObject(0).put("future", true)
        assertEquals(expected, ProMaskStrokeCodec.decode(literal))
        assertThrows(IllegalArgumentException::class.java) { ProMaskStrokeCodec.decode(literal, strictFields = true) }
    }

    @Test fun independentlyAuthoredGroupRecordRoundTripsFlagsArtboardAndOrderedStrokes() {
        val raw = """{"version":1,"id":"$MASK_ID","group":"$GROUP_ID","artboard":{"width":100,"height":50},"enabled":false,"density":128,"inverted":true,"strokes":$LEGACY_STROKES}"""
        val decoded = ProGroupMaskCodec.decode(JSONObject(raw), expectedGroupId = GROUP_ID)
        assertEquals(ProGroupMask.VERSION, decoded.version)
        assertEquals(MASK_ID, decoded.id)
        assertEquals(GROUP_ID, decoded.groupId)
        assertEquals(ProPixelSize(100, 50), decoded.artboard)
        assertFalse(decoded.enabled)
        assertTrue(decoded.inverted)
        assertEquals(128, decoded.density)
        assertNull(decoded.selection)
        assertEquals(listOf(96, 0), decoded.coverage.strokes.map { it.target })
        assertEquals(raw, ProGroupMaskCodec.encode(decoded).toString())
        assertNull(decoded.samplerFor(OTHER_GROUP, ProPixelSize(100, 50)))
        assertThrows(IllegalArgumentException::class.java) {
            ProGroupMaskCodec.decode(JSONObject(raw), expectedGroupId = OTHER_GROUP)
        }
    }

    @Test fun vectorAndPaintRecipeKeepsExactCoverageAndDistinguishesAbsentFromEmptyBase() {
        val wire = """
            {"version":1,"id":"$MASK_ID","group":"$GROUP_ID","artboard":{"width":1,"height":1},
             "enabled":true,"density":128,"inverted":true,
             "strokes":[{"radius":0.5,"target":0,"hardness":0.5,"points":[[0.125,0.5]]},{"radius":0.5,"target":200,"hardness":0.5,"points":[[0.125,0.5]]}],
             "operations":[{"mode":"REPLACE","shape":{"kind":"RECTANGLE","bounds":["0000000000000000","0000000000000000","3fe0000000000000","3ff0000000000000"]}}]}
        """.trimIndent()
        val raw = JSONObject(wire)
        val decoded = ProGroupMaskCodec.decode(raw, GROUP_ID)
        assertEquals(raw.toString(), ProGroupMaskCodec.encode(decoded).toString())
        assertEquals(listOf(0, 200), decoded.coverage.strokes.map { it.target })
        assertEquals(ProSelectionShape.Rectangle(0.0, 0.0, .5, 1.0),
            requireNotNull(decoded.selection).operations.single().shape)
        // Half-covered vector pixel 128, then half-strength 0 and 200 yield 64 and 132.
        // Inversion yields 123 and density 128 blends it toward 255 to produce 189.
        assertEquals(189, coverage(decoded))

        val neutral = JSONObject("""{"version":1,"id":"$MASK_ID","group":"$GROUP_ID","artboard":{"width":1,"height":1},"enabled":true,"density":255,"inverted":false,"strokes":[]}""")
        assertEquals(255, coverage(ProGroupMaskCodec.decode(neutral)))
        val empty = neutral.put("operations", JSONArray())
        val blank = ProGroupMaskCodec.decode(empty)
        assertEquals(ProCompoundSelection(), blank.selection)
        assertEquals(0, coverage(blank))
        assertTrue(ProGroupMaskCodec.encode(blank).has("operations"))
        val absent = blank.copy(selection = null)
        assertFalse(ProGroupMaskCodec.encode(absent).has("operations"))
    }

    @Test fun corruptOwnershipDimensionsAndFlagsAreRejected() {
        rejects("future version") { it.put("version", ProGroupMask.VERSION + 1) }
        rejects("coercible version") { it.put("version", "1") }
        rejects("missing mask identity") { it.remove("id") }
        rejects("nil group identity") { it.put("group", "00000000-0000-0000-0000-000000000000") }
        rejects("group and mask share an identity") { it.put("id", GROUP_ID) }
        rejects("noncanonical identity") { it.put("id", "AB000000-0000-0000-0000-000000000001") }
        rejects("fractional artboard size") { it.getJSONObject("artboard").put("width", 100.5) }
        rejects("artboard size beyond Int") { it.getJSONObject("artboard").put("height", Int.MAX_VALUE.toLong() + 1) }
        rejects("coercible artboard height") { it.getJSONObject("artboard").put("height", "50") }
        rejects("unsupported artboard aspect") { it.put("artboard", JSONObject().put("width", 1).put("height", 12_001)) }
        rejects("undeclared artboard field") { it.getJSONObject("artboard").put("origin", 0) }
        rejects("coercible enabled flag") { it.put("enabled", "true") }
        rejects("nonboolean inverted flag") { it.put("inverted", 0) }
        rejects("fractional density") { it.put("density", 128.25) }
        rejects("density out of range") { it.put("density", 256) }
        rejects("undeclared media identity") { it.put("source", JSONObject()) }
    }

    @Test fun strictGroupStrokeAndVectorShapesRejectMalformedNumbersAndExtraFields() {
        rejects("missing strokes") { it.remove("strokes") }
        rejects("stroke has undeclared field") { stroke(it).put("local", true) }
        rejects("zero stroke radius") { stroke(it).put("radius", 0) }
        rejects("radius outside range before Float narrowing") { stroke(it).put("radius", 1.00000001) }
        rejects("hardness outside range before Float narrowing") { stroke(it).put("hardness", 1.00000001) }
        rejects("coercible hardness") { stroke(it).put("hardness", "0.75") }
        rejects("fractional target") { stroke(it).put("target", 96.5) }
        rejects("target below range") { stroke(it).put("target", -1) }
        rejects("point has too many coordinates") { point(it).put(.25) }
        rejects("coercible point coordinate") { point(it).put(0, "0.25") }
        rejects("point outside range before Float narrowing") { point(it).put(1, -1e-65) }
        rejects("present null vector is not an absent base") { it.put("operations", JSONObject.NULL) }
        rejects("bad vector opcode") {
            it.put("operations", JSONArray("""[{"mode":"XOR","shape":{"kind":"LASSO","points":[]}}]"""))
        }
    }

    @Test fun exactStrokeAndVectorBudgetsAreIndependentAndTheirOverrunsFailPreflight() {
        val longStroke = ProMaskStroke(List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { index ->
            ProMaskPoint(index.toFloat() / ProMaskCoverage.MAX_POINTS_PER_STROKE, .25f)
        }, .125f, 0)
        val coverage = ProMaskCoverage(List(ProMaskCoverage.MAX_POINTS / ProMaskCoverage.MAX_POINTS_PER_STROKE) { longStroke })
        val maxOperations = ProCompoundSelection(List(ProCompoundSelection.MAX_OPERATIONS) {
            ProSelectionOperation(ProSelectionCombine.ADD, ProSelectionShape.Rectangle(.125, .125, .875, .875))
        })
        val full = ProGroupMask(MASK_ID, GROUP_ID, ProPixelSize(100, 50), maxOperations, coverage)
        val exact = ProGroupMaskCodec.encode(full)
        assertEquals(full, ProGroupMaskCodec.decode(exact))
        assertEquals(ProMaskCoverage.MAX_POINTS,
            ProMaskStrokeCodec.validateBudget(exact.getJSONArray("strokes"), strictFields = true))

        val perStroke = JSONObject(exact.toString())
        val points = stroke(perStroke).getJSONArray("points")
        points.put(points.getJSONArray(0))
        assertThrows(IllegalArgumentException::class.java) { ProGroupMaskCodec.decode(perStroke) }

        val total = JSONObject(exact.toString())
        total.getJSONArray("strokes").put(JSONArray(LEGACY_STROKES).getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { ProGroupMaskCodec.decode(total) }

        val manyStrokes = fixture()
        val strokes = manyStrokes.getJSONArray("strokes")
        while (strokes.length() <= ProMaskCoverage.MAX_STROKES) strokes.put(strokes.getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { ProGroupMaskCodec.decode(manyStrokes) }

        val manyOperations = JSONObject(exact.toString())
        val operations = manyOperations.getJSONArray("operations")
        operations.put(operations.getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { ProGroupMaskCodec.decode(manyOperations) }
    }

    @Test fun nativeProjectSharesThePaintBudgetAcrossSeparateGroups() {
        fun id(value: Int) = "13000000-0000-0000-0000-" + value.toString(16).padStart(12, '0')
        val layers = (1..3).map { ProLayer("content://fixture/paint/$it", layerId = id(it)) }
        val groups = layers.mapIndexed { index, layer ->
            val groupId = id(index + 10)
            ProLayerNode.Group(groupId, "Group $index", listOf(ProLayerNode.Layer(requireNotNull(layer.layerId))),
                mask = ProGroupMask(id(index + 20), groupId, ProPixelSize(40, 40)))
        }
        val document = ProDocument(layers = layers, layerTree = ProLayerTree(groups))
        val json = JSONObject(ProStore.encode(document))
        val roots = json.getJSONArray("layerTree")
        val points = List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { ProMaskPoint(.5f, .5f) }
        val full = ProMaskCoverage(List(ProMaskCoverage.MAX_POINTS / points.size) {
            ProMaskStroke(points, .05f, 0)
        })
        for (index in 0..1) {
            roots.getJSONObject(index).getJSONObject("mask").put("strokes", ProMaskStrokeCodec.encode(full))
        }
        val atBudget = requireNotNull(ProStore.decode(json.toString()))
        assertEquals(2 * ProMaskCoverage.MAX_POINTS, requireNotNull(atBudget.layerTree).groupMasks
            .sumOf { mask -> mask.coverage.strokes.sumOf { it.points.size } })
        roots.getJSONObject(2).getJSONObject("mask").put("strokes", JSONArray(LEGACY_STROKES))
        assertNull(ProStore.decode(json.toString()))
    }

    @Test fun nativeGroupInvertIsOwnerBoundAndRequiresItsOwnWireEvenWhenDisabled() {
        val size = ProPixelSize(64, 64)
        val leaf = ProLayer("content://test/group-original", name = "Photo",
            layerId = "30000000-0000-0000-0000-000000000001")
        val reset = documentWithMask(leaf, ProGroupMask(MASK_ID, GROUP_ID, size))
        val invert = ProEffectInstance("40000000-0000-0000-0000-000000000001", ProPixelEffect.INVERT, enabled = false)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, GROUP_ID), listOf(invert))
        val tree = requireNotNull(reset.layerTree?.groupEffectStack(GROUP_ID, stack))
        val working = reset.copy(layerTree = tree)
        val previous = ProStore.encode(reset)
        val wire = ProStore.encode(working)
        fun group(root: JSONObject) = root.getJSONArray("layerTree").getJSONObject(0)
        fun effect(root: JSONObject) = group(root).getJSONObject("groupEffect")
        assertEquals(63, JSONObject(wire).getInt("version"))
        assertEquals(GROUP_ID, effect(JSONObject(wire)).getString("owner"))
        assertFalse(effect(JSONObject(wire)).getBoolean("enabled"))
        assertEquals(working, ProStore.decode(wire))
        assertEquals(previous, ProStore.encode(requireNotNull(ProStore.decode(previous))))
        assertEquals(previous, ProStore.encode(working.copy(layerTree = requireNotNull(tree.groupEffectStack(GROUP_ID, null)))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 62).toString()))
        assertNull(ProStore.decode(JSONObject(previous).put("version", 63).toString()))
        val wrongOwner = JSONObject(wire).also { effect(it).put("owner", OTHER_GROUP) }
        assertNull(ProStore.decode(wrongOwner.toString()))
        val unexpectedField = JSONObject(wire).also { effect(it).put("kind", "INVERT") }
        assertNull(ProStore.decode(unexpectedField.toString()))
        val badEnabledType = JSONObject(wire).also { effect(it).put("enabled", "false") }
        assertNull(ProStore.decode(badEnabledType.toString()))
        val passThrough = JSONObject(wire).also { group(it).put("compositing", "PASS_THROUGH") }
        assertNull(ProStore.decode(passThrough.toString()))
        val project = requireNotNull(ProStore.decodeProject(ProStore.encodeProject(working, reset).toString(Charsets.UTF_8)))
        assertEquals(working, project.document)
        assertEquals(reset, project.resetDocument)
    }

    @Test fun orderedGroupWireKeepsLegacyGroupsAndRejectsForeignOrMalformedInstances() {
        val size = ProPixelSize(64, 64)
        val firstPhoto = ProLayer("content://test/first", name = "First",
            layerId = "30000000-0000-0000-0000-000000000001")
        val secondPhoto = ProLayer("content://test/second", name = "Second",
            layerId = "30000000-0000-0000-0000-000000000002")
        val invert = ProEffectInstance("40000000-0000-0000-0000-000000000001", ProPixelEffect.INVERT, enabled = false)
        val legacyStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, GROUP_ID), listOf(invert))
        val first = ProLayerNode.Group(GROUP_ID, "Legacy",
            listOf(ProLayerNode.Layer(requireNotNull(firstPhoto.layerId))), effectStack = legacyStack)
        val second = ProLayerNode.Group(OTHER_GROUP, "Ordered",
            listOf(ProLayerNode.Layer(requireNotNull(secondPhoto.layerId))))
        val legacy = ProDocument(listOf(firstPhoto, secondPhoto), canvasSize = size,
            layerTree = ProLayerTree(listOf(first, second)))
        val threshold = ProEffectInstance("40000000-0000-0000-0000-000000000002", ProPixelEffect.THRESHOLD,
            amount = .75f, strength = 193)
        val posterize = ProEffectInstance("40000000-0000-0000-0000-000000000003", ProPixelEffect.POSTERIZE,
            amount = .25f, enabled = false)
        val ordered = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, OTHER_GROUP), listOf(threshold, posterize))
        val modified = legacy.copy(layerTree = ProLayerTree(listOf(first, second.copy(effectStack = ordered))))
        val oldWire = ProStore.encode(legacy)
        val newWire = ProStore.encode(modified)
        fun group(root: JSONObject, index: Int) = root.getJSONArray("layerTree").getJSONObject(index)
        fun record(root: JSONObject) = group(root, 1).getJSONObject("groupEffectStack")
        fun instance(root: JSONObject, index: Int) = record(root).getJSONArray("instances").getJSONObject(index)

        assertEquals(63, JSONObject(oldWire).getInt("version"))
        assertEquals(64, JSONObject(newWire).getInt("version"))
        assertEquals(group(JSONObject(oldWire), 0).toString(), group(JSONObject(newWire), 0).toString())
        assertEquals(OTHER_GROUP, record(JSONObject(newWire)).getString("owner"))
        assertEquals(threshold.id, instance(JSONObject(newWire), 0).getString("id"))
        assertEquals(posterize.id, instance(JSONObject(newWire), 1).getString("id"))
        assertEquals(modified, ProStore.decode(newWire))
        assertEquals(newWire, ProStore.encode(requireNotNull(ProStore.decode(newWire))))
        val project = requireNotNull(ProStore.decodeProject(ProStore.encodeProject(modified, legacy).toString(Charsets.UTF_8)))
        assertEquals(modified, project.document)
        assertEquals(oldWire, ProStore.encode(project.resetDocument))

        assertNull(ProStore.decode(JSONObject(newWire).put("version", 63).toString()))
        assertNull(ProStore.decode(JSONObject(oldWire).put("version", 64).toString()))
        val foreign = JSONObject(newWire).also { record(it).put("owner", GROUP_ID) }
        assertNull(ProStore.decode(foreign.toString()))
        val duplicate = JSONObject(newWire).also { instance(it, 1).put("id", threshold.id) }
        assertNull(ProStore.decode(duplicate.toString()))
        val documentDuplicate = JSONObject(newWire).also { instance(it, 1).put("id", invert.id) }
        assertNull(ProStore.decode(documentDuplicate.toString()))
        val nonfinite = JSONObject(newWire).also { instance(it, 1).put("amountBits", Float.NaN.toRawBits()) }
        assertNull(ProStore.decode(nonfinite.toString()))
        val inappropriateMask = JSONObject(newWire).also { instance(it, 1).put("mask", MASK_ID) }
        assertNull(ProStore.decode(inappropriateMask.toString()))
        val empty = JSONObject(newWire).also { record(it).put("instances", JSONArray()) }
        assertNull(ProStore.decode(empty.toString()))
        val passThrough = JSONObject(newWire).also { group(it, 1).put("compositing", "PASS_THROUGH") }
        assertNull(ProStore.decode(passThrough.toString()))
        val mixedFields = JSONObject(newWire).also {
            group(it, 1).put("groupEffect", group(it, 0).getJSONObject("groupEffect"))
        }
        assertNull(ProStore.decode(mixedFields.toString()))
        val redundantExtended = JSONObject(newWire).also {
            val oldInvert = JSONObject()
                .put("id", posterize.id).put("kind", "INVERT").put("amountBits", .5f.toBits())
                .put("strength", 255).put("enabled", false)
            record(it).put("instances", JSONArray().put(oldInvert))
        }
        assertNull(ProStore.decode(redundantExtended.toString()))
    }

    @Test fun groupLuminanceRestrictionRequiresItsOwnVersionAndKeepsTheOldResetWire() {
        val size = ProPixelSize(64, 64)
        val photo = ProLayer("content://test/restricted-original", name = "Original",
            layerId = "30000000-0000-0000-0000-000000000001")
        val invert = ProEffectInstance("40000000-0000-0000-0000-000000000001", ProPixelEffect.INVERT)
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, GROUP_ID)
        val group = ProLayerNode.Group(GROUP_ID, "Conditional group",
            listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))),
            effectStack = ProEffectStack(owner, listOf(invert)))
        val original = ProDocument(listOf(photo), canvasSize = size, layerTree = ProLayerTree(listOf(group)))
        val range = ProEffectBrightnessRange(64, 191, softness = 8)
        val restricted = original.copy(layerTree = ProLayerTree(listOf(
            group.copy(effectStack = ProEffectStack(owner, listOf(invert.copy(brightnessRange = range))))
        )))
        val old = ProStore.encode(original)
        val wire = ProStore.encode(restricted)
        fun point(document: JSONObject) = document.getJSONArray("layerTree").getJSONObject(0)
            .getJSONObject("groupEffectStack").getJSONArray("instances").getJSONObject(0)
        assertEquals(63, JSONObject(old).getInt("version"))
        assertEquals(65, JSONObject(wire).getInt("version"))
        assertEquals(restricted, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 64).toString()))
        assertNull(ProStore.decode(JSONObject(old).put("version", 65).toString()))
        val noRange = JSONObject(wire).also { point(it).remove("brightnessRange") }
        assertNull(ProStore.decode(noRange.toString()))
        val channel = JSONObject(wire).also { point(it).getJSONObject("brightnessRange").put("channel", "RED") }
        assertNull(ProStore.decode(channel.toString()))
        val reversed = JSONObject(wire).also { point(it).getJSONObject("brightnessRange").put("minimum", 192) }
        assertNull(ProStore.decode(reversed.toString()))
        val project = requireNotNull(ProStore.decodeProject(ProStore.encodeProject(restricted, original).toString(Charsets.UTF_8)))
        assertEquals(restricted, project.document)
        assertEquals(old, ProStore.encode(project.resetDocument))
    }

    @Test fun nativeGroupPressureRequiresItsOwnWireAndPreservesLegacyPhotoAndReset() {
        val artboard = ProPixelSize(64, 64)
        val brush = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .125f, 0, pressureSamples = listOf(128))
        val refinement = ProAuthoredSelectionRefinement(artboard, ProAuthoredSelectionStep.FEATHER, 2)
        val selection = ProCompoundSelection(
            listOf(ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(.1, .1, .9, .9))),
            refinement
        )
        val ordinary = ProGroupMask(MASK_ID, GROUP_ID, artboard, selection = selection)
        val authored = requireNotNull(ordinary.append(brush))
        val legacyWire = ProGroupMaskCodec.encode(ordinary).toString()
        assertEquals(2, JSONObject(legacyWire).getInt("version"))
        assertEquals(ordinary, ProGroupMaskCodec.decode(JSONObject(legacyWire), GROUP_ID, allowRefinement = true))
        assertEquals(legacyWire, ProGroupMaskCodec.encode(ordinary).toString())

        val groupWire = ProGroupMaskCodec.encode(authored).toString()
        assertEquals(3, JSONObject(groupWire).getInt("version"))
        assertEquals("gA==", stroke(JSONObject(groupWire)).getString("pressure"))
        assertEquals(authored, ProGroupMaskCodec.decode(
            JSONObject(groupWire), GROUP_ID, allowRefinement = true, allowPressure = true))
        assertThrows(IllegalArgumentException::class.java) {
            ProGroupMaskCodec.decode(JSONObject(groupWire), GROUP_ID, allowRefinement = true)
        }
        for (badPressure in listOf("AA==", "/w==", "gB==", "gA", "gAA=")) {
            val malformed = JSONObject(groupWire)
            stroke(malformed).put("pressure", badPressure)
            assertThrows(badPressure, IllegalArgumentException::class.java) {
                ProGroupMaskCodec.decode(malformed, GROUP_ID, allowRefinement = true, allowPressure = true)
            }
        }
        val unneeded3 = JSONObject(legacyWire).put("version", 3)
        assertThrows(IllegalArgumentException::class.java) {
            ProGroupMaskCodec.decode(unneeded3, GROUP_ID, allowRefinement = true, allowPressure = true)
        }
        val wrongGroup = JSONObject(groupWire).put("group", OTHER_GROUP)
        assertThrows(IllegalArgumentException::class.java) {
            ProGroupMaskCodec.decode(wrongGroup, GROUP_ID, allowRefinement = true, allowPressure = true)
        }

        val photo = photoWithPressure(artboard, listOf(brush))
        val reset = documentWithMask(photo, ordinary)
        val working = documentWithMask(photo, authored)
        val resetWire = ProStore.encode(reset)
        assertEquals(57, JSONObject(resetWire).getInt("version"))
        assertEquals(resetWire, ProStore.encode(requireNotNull(ProStore.decode(resetWire))))
        val workingWire = ProStore.encode(working)
        assertEquals(58, JSONObject(workingWire).getInt("version"))
        assertNull(ProStore.decode(JSONObject(workingWire).put("version", 57).toString()))
        assertNull(ProStore.decode(JSONObject(resetWire).put("version", 58).toString()))
        val projectWire = ProStore.encodeProject(working, reset).toString(Charsets.UTF_8)
        val project = requireNotNull(ProStore.decodeProject(projectWire))
        assertEquals(working, project.document)
        assertEquals(reset, project.resetDocument)
        assertEquals(resetWire, ProStore.encode(project.resetDocument))
        assertEquals(workingWire, ProStore.encode(project.document))
        assertNull(ProStore.decodeProject(JSONObject(projectWire)
            .put("resetDocument", JSONObject(workingWire).put("version", 57)).toString()))
        assertNull(ProStore.decodeProject(JSONObject(projectWire)
            .put("resetDocument", JSONObject().put("empty", true).put("version", 58)).toString()))
        val groupRecord = workingWire.indexOf("\"group\":\"$GROUP_ID\"")
        assertTrue(groupRecord >= 0)
        val groupPressure = workingWire.indexOf("\"pressure\":\"gA==\"", startIndex = groupRecord)
        assertTrue(groupPressure > groupRecord)
        val repeated = workingWire.substring(0, groupPressure) + "\"pressure\":\"gA==\"," +
            workingWire.substring(groupPressure)
        assertNull(ProStore.decode(repeated))
    }

    @Test fun groupAndFilterFlowRequireV72WithIndependentOwnersAndKeepPhotoV71Bytes() {
        val size = ProPixelSize(64, 64)
        val stroke = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .125f, 0, flowPercent = 50)
        val photo = photoWithPressure(size, listOf(stroke))
        val photoMask = requireNotNull(photo.paintedMask)
        val effectId = "60000000-0000-0000-0000-000000000001"
        val filterId = "70000000-0000-0000-0000-000000000001"
        val filter = ProPaintedEffectMask(filterId, effectId, photoMask.layerId, photoMask.placementId, photoMask.source)
        val group = ProGroupMask(MASK_ID, GROUP_ID, size)
        val flowedGroup = requireNotNull(group.append(stroke))
        fun document(mask: ProGroupMask, effectMask: ProPaintedEffectMask): ProDocument {
            val effect = ProEffectInstance(effectId, ProPixelEffect.INVERT, maskId = filterId, paintedMask = effectMask)
            val stack = ProEffectStack(ProEffectOwner(ProEffectScope.LAYER_CONTENT, photoMask.layerId), listOf(effect))
            return documentWithMask(photo.copy(effectStack = stack), mask)
        }

        val legacy = document(group, filter)
        val legacyWire = ProStore.encode(legacy)
        assertEquals(71, JSONObject(legacyWire).getInt("version"))
        assertEquals(legacyWire, ProStore.encode(requireNotNull(ProStore.decode(legacyWire))))
        assertNull(ProStore.decode(JSONObject(legacyWire).put("version", 72).toString()))

        val flowedFilter = filter.copy(coverage = ProMaskCoverage(listOf(stroke)))
        for (project in listOf(document(flowedGroup, filter), document(group, flowedFilter),
                document(flowedGroup, flowedFilter))) {
            val wire = ProStore.encode(project)
            assertEquals(72, JSONObject(wire).getInt("version"))
            val decoded = requireNotNull(ProStore.decode(wire))
            assertEquals(project, decoded)
            assertEquals(wire, ProStore.encode(decoded))
            // The photo record still supplies a valid v71 marker. Only the foreign owner prevents a downgrade.
            assertNull(ProStore.decode(JSONObject(wire).put("version", 71).toString()))
        }

        val groupWire = ProGroupMaskCodec.encode(flowedGroup)
        assertEquals(4, groupWire.getInt("version"))
        assertEquals(flowedGroup, ProGroupMaskCodec.decode(groupWire, GROUP_ID, allowFlow = true))
        assertThrows(IllegalArgumentException::class.java) { ProGroupMaskCodec.decode(groupWire, GROUP_ID) }
        val foreign = JSONObject(groupWire.toString()).put("version", 3)
        assertThrows(IllegalArgumentException::class.java) {
            ProGroupMaskCodec.decode(foreign, GROUP_ID, allowFlow = true)
        }
        val unneeded = ProGroupMaskCodec.encode(group).put("version", 4)
        assertThrows(IllegalArgumentException::class.java) {
            ProGroupMaskCodec.decode(unneeded, GROUP_ID, allowFlow = true)
        }
    }

    @Test fun groupAndPhotoPressureShareOneBoundedReplayBudget() {
        val size = ProPixelSize(64, 64)
        val stroke = ProMaskStroke(listOf(ProMaskPoint(0f, .5f), ProMaskPoint(1f, .5f)), .00025f, 0,
            pressureSamples = listOf(64, 192))
        val photo = photoWithPressure(size, listOf(stroke, stroke))
        val group = ProGroupMask(MASK_ID, GROUP_ID, size,
            coverage = ProMaskCoverage(listOf(stroke, stroke)))
        val document = documentWithMask(photo, group)
        val wire = ProStore.encode(document)
        assertEquals(document, ProStore.decode(wire))

        val oversized = ProMaskStroke(stroke.points, .00020f, 0, pressureSamples = stroke.pressureSamples)
        assertNull(group.append(oversized))
        val hostile = JSONObject(wire)
        val strokes = hostile.getJSONArray("layerTree").getJSONObject(0).getJSONObject("mask").getJSONArray("strokes")
        strokes.put(JSONObject(strokes.getJSONObject(0).toString()))
        assertNull(ProStore.decode(hostile.toString()))
    }

    private fun photoWithPressure(size: ProPixelSize, strokes: List<ProMaskStroke>): ProLayer {
        val layerId = "30000000-0000-0000-0000-000000000001"
        val placement = ProSourcePlacement("40000000-0000-0000-0000-000000000001", .5f, .5f, 1f)
        val source = ProMaskSourceRef("ab".repeat(32), 72, size)
        return ProLayer("content://fixture/group-pressure", layerId = layerId, sourceSize = size,
            sourcePlacement = placement,
            paintedMask = ProPaintedMask("50000000-0000-0000-0000-000000000001", layerId, placement.id,
                source, ProMaskCoverage(strokes)))
    }

    private fun documentWithMask(layer: ProLayer, mask: ProGroupMask): ProDocument =
        ProDocument(layers = listOf(layer), canvasSize = mask.artboard,
            layerTree = ProLayerTree(listOf(ProLayerNode.Group(mask.groupId, "Pressure group",
                listOf(ProLayerNode.Layer(requireNotNull(layer.layerId))), mask = mask))))

    private fun coverage(mask: ProGroupMask): Int {
        val buffer = ByteArray(1)
        requireNotNull(mask.samplerFor(GROUP_ID, ProPixelSize(1, 1))).fill(ProSelectionTile(1, 1), buffer)
        return buffer.single().toInt() and 255
    }

    private fun rejects(label: String, corrupt: (JSONObject) -> Unit) {
        val json = fixture()
        corrupt(json)
        assertThrows(label, IllegalArgumentException::class.java) { ProGroupMaskCodec.decode(JSONObject(json.toString())) }
    }

    private fun fixture() = JSONObject("""{"version":1,"id":"$MASK_ID","group":"$GROUP_ID","artboard":{"width":100,"height":50},"enabled":true,"density":255,"inverted":false,"strokes":$LEGACY_STROKES}""")
    private fun stroke(root: JSONObject) = root.getJSONArray("strokes").getJSONObject(0)
    private fun point(root: JSONObject) = stroke(root).getJSONArray("points").getJSONArray(0)

    private companion object {
        const val MASK_ID = "10000000-0000-0000-0000-000000000001"
        const val GROUP_ID = "20000000-0000-0000-0000-000000000001"
        const val OTHER_GROUP = "20000000-0000-0000-0000-000000000002"
        const val LEGACY_STROKES = """[{"radius":0.125,"target":96,"hardness":0.75,"points":[[0.25,0.5],[0.75,0.25]]},{"radius":0.25,"target":0,"hardness":1,"points":[[0.5,0.5]]}]"""
    }
}

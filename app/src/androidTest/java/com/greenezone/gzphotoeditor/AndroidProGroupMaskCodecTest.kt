package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProGroupMask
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

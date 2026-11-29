package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProCompoundMask
import com.greenezone.gzphotoeditor.editor.ProCompoundMaskAffine
import com.greenezone.gzphotoeditor.editor.ProCompoundMaskAttachment
import com.greenezone.gzphotoeditor.editor.ProCompoundMaskCodec
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProSavedSelectionChannel
import com.greenezone.gzphotoeditor.editor.ProSavedSelections
import com.greenezone.gzphotoeditor.editor.ProSavedSelectionsCodec
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionPoint
import com.greenezone.gzphotoeditor.editor.ProSelectionProjection
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProSelectionTile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProSavedSelectionsCodecTest {
    private val outer = ProSelectionShape.Rectangle(.125, .125, .875, .875)
    private val hole = ProSelectionShape.Ellipse(.375, .375, .625, .625)
    private val contour = ProSelectionShape.Lasso(listOf(
        ProSelectionPoint(.25, .25), ProSelectionPoint(.75, .25), ProSelectionPoint(.25, .75)
    ))
    private val first = ProCompoundSelection(listOf(
        ProSelectionOperation(ProSelectionCombine.REPLACE, outer),
        ProSelectionOperation(ProSelectionCombine.SUBTRACT, hole)
    ))
    private val second = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.ADD, contour)))

    @Test fun independentGoldenWirePreservesOrderIdentityAndEditableRecallPixels() {
        val wire = golden()
        val decoded = ProSavedSelectionsCodec.decode(wire)
        assertEquals(listOf(id(1), id(2)), decoded.channels.map { it.id })
        assertEquals(listOf("Café", "Lazo 📷"), decoded.channels.map { it.name })
        assertEquals(first, decoded.recall(id(1)))
        assertEquals(second, decoded.recall(id(2)))
        assertEquals(wire.toString(), ProSavedSelectionsCodec.encode(decoded).toString())

        val recalled = requireNotNull(decoded.recall(id(1)))
        val tile = ProSelectionTile(16, 16)
        val coverage = ByteArray(tile.size)
        recalled.sampler(ProSelectionProjection.canvas(16, 16)).fill(tile, coverage)
        assertEquals(0, coverage[0].toInt() and 255)
        assertEquals(255, coverage[4 * 16 + 4].toInt() and 255)
        assertEquals(0, coverage[8 * 16 + 8].toInt() and 255)
        val edited = ProCompoundSelection(recalled.operations + ProSelectionOperation(
            ProSelectionCombine.ADD, ProSelectionShape.Rectangle(.45, .45, .55, .55)))
        assertEquals(3, edited.operations.size)
        assertEquals(first, decoded.recall(id(1)))
        assertEquals(second, decoded.recall(id(2)))
    }

    @Test fun rejectsDuplicateOrNoncanonicalStoredChannelNamesAndIds() {
        rejects("same ID in two channels") { channel(it, 1).put("id", id(1)) }
        rejects("nil UUID") { channel(it, 0).put("id", "00000000-0000-0000-0000-000000000000") }
        rejects("uppercase UUID") { channel(it, 0).put("id", id(31).uppercase()) }
        rejects("malformed ID") { channel(it, 0).put("id", "subject") }
        rejects("absent ID") { channel(it, 0).remove("id") }
        rejects("coerced numeric ID") { channel(it, 0).put("id", 100) }
        rejects("case-equivalent visible channel names") { channel(it, 1).put("name", "CAFÉ") }
        rejects("repeated exact name") { channel(it, 1).put("name", "Café") }
        rejects("stored name with leading spaces") { channel(it, 0).put("name", " Café") }
        rejects("un-normalized stored name") { channel(it, 0).put("name", "Cafe\u0301") }
        rejects("empty display name") { channel(it, 0).put("name", "") }
        rejects("display name exceeds the model limit") {
            channel(it, 0).put("name", "x".repeat(ProSavedSelections.MAX_NAME_CODE_POINTS + 1))
        }
        rejects("drop a stored name") { channel(it, 0).remove("name") }
        assertEquals(listOf("Café", "Lazo 📷"), ProSavedSelectionsCodec.decode(golden()).channels.map { it.name })
    }

    @Test fun rejectsWrongVersionsIncompleteSchemaAndMalformedRecipes() {
        rejects("absent version") { it.remove("version") }
        rejects("string version") { it.put("version", "1") }
        rejects("fractional version") { it.put("version", 1.25) }
        rejects("future version") { it.put("version", ProSavedSelectionsCodec.VERSION + 1) }
        rejects("undeclared collection field") { it.put("selected", id(2)) }
        rejects("absent channels") { it.remove("channels") }
        rejects("wrong channels container") { it.put("channels", JSONObject()) }
        rejects("non-object entry") { channels(it).put(0, 7) }
        rejects("undeclared channel field") { channel(it, 0).put("width", 64) }
        rejects("absent operation array") { channel(it, 0).remove("operations") }
        rejects("wrong operation array type") { channel(it, 0).put("operations", JSONObject()) }
        rejects("unknown operation mode") { operations(it, 0).getJSONObject(0).put("mode", "XOR") }
        rejects("mixed shape operands") {
            operations(it, 0).getJSONObject(0).getJSONObject("shape").put("points", JSONArray())
        }
        rejects("coercible decimal point") {
            operations(it, 1).getJSONObject(0).getJSONObject("shape")
                .getJSONArray("points").getJSONArray(0).put(0, "0.25")
        }
        assertEquals(ProSavedSelections(), ProSavedSelectionsCodec.decode(JSONObject("""{"version":1,"channels":[]}""")))
    }

    @Test fun sharedExactOperationWireLeavesPreviouslyEncodedCompoundMaskBytesUnchanged() {
        val operations = operations(golden(), 0)
        val old = """{"version":1,"layer":"${id(4)}","kind":"SHAPE","affine":["0000000000000000","0000000000000000","3ff0000000000000","0000000000000000","0000000000000000","3ff0000000000000"],"operations":$operations}"""
        val mask = ProCompoundMask(first, ProCompoundMaskAttachment(
            id(4), ProLayerKind.SHAPE, null, null, ProCompoundMaskAffine(0.0, 0.0, 1.0, 0.0, 0.0, 1.0)
        ))
        assertEquals(old, ProCompoundMaskCodec.encode(mask).toString())
        assertEquals(mask, ProCompoundMaskCodec.decode(JSONObject(old)))
        assertEquals(first, ProCompoundMaskCodec.decodeOperations(operations))
        assertEquals(operations.toString(), ProCompoundMaskCodec.encodeOperations(first).toString())

        val precise = ProCompoundSelection(listOf(ProSelectionOperation(
            ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(-0.0, .12345678912345678, .75, .875))))
        val record = ProSavedSelections(listOf(ProSavedSelectionChannel(id(5), "Fractional boundary", precise)))
        val restored = ProSavedSelectionsCodec.decode(ProSavedSelectionsCodec.encode(record))
        assertEquals(record, restored)
        val bounds = requireNotNull(restored.recall(id(5))).operations.single().shape as ProSelectionShape.Rectangle
        assertEquals(Long.MIN_VALUE, bounds.left.toBits())
        assertEquals(.12345678912345678.toBits(), bounds.top.toBits())
    }

    @Test fun preflightsExactChannelAndWholeDocumentOperationLimits() {
        val empty = ProCompoundSelection()
        val cohort = List(ProSavedSelections.MAX_CHANNELS) { index ->
            ProSavedSelectionChannel(id(index + 1), "Channel ${index + 1}", empty)
        }
        val full = ProSavedSelections(cohort)
        val tooMany = ProSavedSelectionsCodec.encode(full)
        assertEquals(full, ProSavedSelectionsCodec.decode(tooMany))
        channels(tooMany).put(rawChannel(cohort.size + 1, empty))
        assertThrows(IllegalArgumentException::class.java) { ProSavedSelectionsCodec.decode(tooMany) }

        val steps = ProCompoundSelection(List(ProCompoundSelection.MAX_OPERATIONS) {
            ProSelectionOperation(ProSelectionCombine.ADD, outer)
        })
        val required = ProSavedSelections.MAX_TOTAL_OPERATIONS / ProCompoundSelection.MAX_OPERATIONS
        val atLimit = ProSavedSelections(List(required) { index ->
            ProSavedSelectionChannel(id(index + 1), "Operations ${index + 1}", steps)
        })
        val total = ProSavedSelectionsCodec.encode(atLimit)
        assertEquals(atLimit, ProSavedSelectionsCodec.decode(total))
        channels(total).put(rawChannel(required + 1, second))
        assertThrows(IllegalArgumentException::class.java) { ProSavedSelectionsCodec.decode(total) }

        val individuallyTooMany = ProSavedSelectionsCodec.encode(
            ProSavedSelections(listOf(ProSavedSelectionChannel(id(1), "One channel", steps))))
        val rawSteps = operations(individuallyTooMany, 0)
        rawSteps.put(rawSteps.getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { ProSavedSelectionsCodec.decode(individuallyTooMany) }
    }

    @Test fun preflightsExactWholeDocumentLassoPointsAndRejectsTheNextPoint() {
        val perSelection = ProCompoundSelection.MAX_TOTAL_LASSO_POINTS
        val count = ProSavedSelections.MAX_TOTAL_LASSO_POINTS / perSelection
        val list = List(count) { index ->
            ProSavedSelectionChannel(id(index + 1), "Contour ${index + 1}",
                lassoRecipe(if (index == count - 1) perSelection - 3 else perSelection))
        } + ProSavedSelectionChannel(id(count + 1), "Small contour", lassoRecipe(3))
        val atLimit = ProSavedSelections(list)
        val json = ProSavedSelectionsCodec.encode(atLimit)
        assertEquals(atLimit, ProSavedSelectionsCodec.decode(json))
        val points = operations(json, count).getJSONObject(0).getJSONObject("shape").getJSONArray("points")
        points.put(points.getJSONArray(0))
        assertThrows(IllegalArgumentException::class.java) { ProSavedSelectionsCodec.decode(json) }
    }

    private fun golden(): JSONObject = JSONObject("""
        {
          "version":1,
          "channels":[
            {"id":"${id(1)}","name":"Café","operations":[
              {"mode":"REPLACE","shape":{"kind":"RECTANGLE","bounds":["3fc0000000000000","3fc0000000000000","3fec000000000000","3fec000000000000"]}},
              {"mode":"SUBTRACT","shape":{"kind":"ELLIPSE","bounds":["3fd8000000000000","3fd8000000000000","3fe4000000000000","3fe4000000000000"]}}
            ]},
            {"id":"${id(2)}","name":"Lazo 📷","operations":[
              {"mode":"ADD","shape":{"kind":"LASSO","points":[["3fd0000000000000","3fd0000000000000"],["3fe8000000000000","3fd0000000000000"],["3fd0000000000000","3fe8000000000000"]]}}
            ]}
          ]
        }
    """.trimIndent())

    private fun rejects(label: String, corrupt: (JSONObject) -> Unit) {
        val json = golden()
        corrupt(json)
        assertThrows(label, IllegalArgumentException::class.java) {
            ProSavedSelectionsCodec.decode(JSONObject(json.toString()))
        }
    }

    private fun rawChannel(index: Int, selection: ProCompoundSelection): JSONObject =
        JSONObject().put("id", id(index)).put("name", "Extra $index")
            .put("operations", ProCompoundMaskCodec.encodeOperations(selection))

    private fun channels(json: JSONObject) = json.getJSONArray("channels")

    private fun channel(json: JSONObject, index: Int) = channels(json).getJSONObject(index)

    private fun operations(json: JSONObject, index: Int) = channel(json, index).getJSONArray("operations")

    private fun lassoRecipe(count: Int): ProCompoundSelection {
        val max = ProCompoundSelection.MAX_LASSO_POINTS
        val sizes = List(count / max) { max } + listOf(count % max).filter { it != 0 }
        return ProCompoundSelection(sizes.map { size ->
            val vertices = List(size) { index ->
                ProSelectionPoint(index.toDouble() / size, if (index % 2 == 0) .25 else .75)
            }
            ProSelectionOperation(ProSelectionCombine.ADD, ProSelectionShape.Lasso(vertices))
        })
    }

    private fun id(value: Int) = "10000000-0000-0000-0000-" + value.toString(16).padStart(12, '0')
}

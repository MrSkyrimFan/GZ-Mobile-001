package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProCompoundMask
import com.greenezone.gzphotoeditor.editor.ProCompoundMaskAttachment
import com.greenezone.gzphotoeditor.editor.ProCompoundMaskCodec
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionPoint
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProSelectionTile
import com.greenezone.gzphotoeditor.editor.ProSourcePlacement
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionRefinement
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionStep
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProSavedSelectionChannel
import com.greenezone.gzphotoeditor.editor.ProSavedSelections
import com.greenezone.gzphotoeditor.editor.ProStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProCompoundMaskCodecTest {
    private val photo = ProLayer(
        "content://fixture/uncropped",
        x = .5f, y = .5f, scale = .5f, aspect = 2f, rotationDegrees = 90f,
        sourceSize = ProPixelSize(400, 200),
        sourcePlacement = ProSourcePlacement("oriented-image-placement", .5f, .5f, 1f),
        layerId = IMAGE_ID
    )
    private val rect = ProSelectionShape.Rectangle(.12345678912345678, .25, .625, .875)
    private val ellipse = ProSelectionShape.Ellipse(.25, .375, .75, .875)
    private val lasso = ProSelectionShape.Lasso(listOf(
        ProSelectionPoint(.25, .25), ProSelectionPoint(.5, .125), ProSelectionPoint(.75, .5)
    ))

    @Test fun imageWireRoundTripsExactBitsAndRetainsStableAttachmentOwnership() {
        val mask = imageMask()
        val encoded = ProCompoundMaskCodec.encode(mask)
        assertEquals(1, encoded.getInt("version"))
        assertEquals(IMAGE_ID, encoded.getString("layer"))
        assertEquals("IMAGE", encoded.getString("kind"))
        assertEquals("oriented-image-placement", encoded.getString("placement"))
        assertEquals(400, encoded.getJSONObject("source").getInt("width"))
        assertEquals(200, encoded.getJSONObject("source").getInt("height"))
        assertEquals(
            """["0000000000000000","4004000000000000","0000000000000000","c010000000000000","3ff0000000000000","0000000000000000"]""",
            encoded.getJSONArray("affine").toString()
        )
        val read = ProCompoundMaskCodec.decode(JSONObject(encoded.toString()))
        assertEquals(mask, read)
        assertEquals(mask.hashCode(), read.hashCode())
        assertEquals(encoded.toString(), ProCompoundMaskCodec.encode(read).toString())
        assertEquals(rect.left.toBits(),
            (read.selection.operations[0].shape as ProSelectionShape.Rectangle).left.toBits())

        val moved = photo.copy(x = .625f, y = .375f, scale = 1.25f, rotationDegrees = -90f)
        val first = requireNotNull(mask.projectionFor(moved, 400, 300))
        val reopened = requireNotNull(read.projectionFor(moved, 400, 300))
        assertEquals(first, reopened)
        val tile = ProSelectionTile(24, 16, 197, 98)
        val before = ByteArray(tile.size).also { mask.selection.sampler(first).fill(tile, it) }
        val after = ByteArray(tile.size).also { read.selection.sampler(reopened).fill(tile, it) }
        assertTrue(before.any { it.toInt() != 0 })
        assertArrayEquals(before, after)
        assertNull(read.projectionFor(moved.copy(layerId = SHAPE_ID), 400, 300))
        assertNull(read.projectionFor(moved.copy(sourceSize = ProPixelSize(800, 400)), 400, 300))
        val anotherPlacement = requireNotNull(moved.sourcePlacement).copy(id = "replacement")
        assertNull(read.projectionFor(moved.copy(sourcePlacement = anotherPlacement), 400, 300))
    }

    @Test fun independentShapeWireHasNoSourceAndPreservesOrderedRepeatedContours() {
        val raw = """
            {
              "version":1,"layer":"$SHAPE_ID","kind":"SHAPE",
              "affine":["0000000000000000","0000000000000000","3ff0000000000000","0000000000000000","0000000000000000","3ff0000000000000"],
              "operations":[
                {"mode":"REPLACE","shape":{"kind":"RECTANGLE","bounds":["8000000000000000","0000000000000000","3ff0000000000000","3ff0000000000000"]}},
                {"mode":"SUBTRACT","shape":{"kind":"LASSO","points":[["3fd0000000000000","3fd0000000000000"],["3fe0000000000000","3fc0000000000000"],["3fe8000000000000","3fe0000000000000"],["3fd0000000000000","3fd0000000000000"]]}},
                {"mode":"SUBTRACT","shape":{"kind":"LASSO","points":[["3fd0000000000000","3fd0000000000000"],["3fe0000000000000","3fc0000000000000"],["3fe8000000000000","3fe0000000000000"],["3fd0000000000000","3fd0000000000000"]]}}
              ]
            }
        """.trimIndent()
        val read = ProCompoundMaskCodec.decode(JSONObject(raw))
        assertEquals(ProLayerKind.SHAPE, read.attachment.layerKind)
        assertNull(read.attachment.placementId)
        assertNull(read.attachment.orientedSourceSize)
        assertEquals(listOf(ProSelectionCombine.REPLACE, ProSelectionCombine.SUBTRACT, ProSelectionCombine.SUBTRACT),
            read.selection.operations.map { it.mode })
        val first = read.selection.operations[0].shape as ProSelectionShape.Rectangle
        assertEquals(Long.MIN_VALUE, first.left.toBits())
        val contour = (read.selection.operations[1].shape as ProSelectionShape.Lasso).points
        assertEquals(4, contour.size)
        assertEquals(contour.first(), contour.last())
        assertEquals(read.selection.operations[1], read.selection.operations[2])
        val encoded = ProCompoundMaskCodec.encode(read)
        assertFalse(encoded.has("source"))
        assertFalse(encoded.has("placement"))
        assertEquals(JSONObject(raw).toString(), encoded.toString())
    }

    @Test fun rejectsMissingUnknownAndMalformedVersionOrOwnershipFields() {
        rejects("absent layer UUID") { it.remove("layer") }
        rejects("coercible or malformed layer UUID") { it.put("layer", "fixture") }
        rejects("nil layer UUID") { it.put("layer", "00000000-0000-0000-0000-000000000000") }
        rejects("owner field outside the declared schema") { it.put("owner", IMAGE_ID) }
        rejects("unknown attachment kind") { it.put("kind", "FILTER") }
        rejects("unsupported attachment kind") { it.put("kind", "ADJUSTMENT") }
        rejects("shape carries image placement and source") { it.put("kind", "SHAPE") }
        rejects("image attachment with missing placement") { it.remove("placement") }
        rejects("image attachment with null placement") { it.put("placement", JSONObject.NULL) }
        rejects("blank placement ID") { it.put("placement", "") }
        rejects("image attachment with absent source") { it.remove("source") }
        rejects("source includes an undeclared dimension") { it.getJSONObject("source").put("depth", 2) }
        rejects("nonpositive source width") { it.getJSONObject("source").put("width", -1) }
        rejects("source width overflows an Int") { it.getJSONObject("source").put("width", Int.MAX_VALUE.toLong() + 1) }
        rejects("fractional source height") { it.getJSONObject("source").put("height", 200.25) }
        rejects("source size is a numeric string") { it.getJSONObject("source").put("height", "200") }
        rejects("missing codec version") { it.remove("version") }
        rejects("quoted codec version") { it.put("version", "1") }
        rejects("fractional codec version") { it.put("version", 1.25) }
        rejects("future codec version") { it.put("version", ProCompoundMaskAttachment.VERSION + 1) }
    }

    @Test fun rejectsMalformedOrNoncanonicalAffineBitsAndSingularProjection() {
        rejects("required affine") { it.remove("affine") }
        rejects("affine with extra duplicate coefficient") { it.getJSONArray("affine").put(ZERO) }
        rejects("affine with missing coefficient") { it.getJSONArray("affine").remove(5) }
        rejects("affine stored as decimal number") { it.getJSONArray("affine").put(0, 0.0) }
        rejects("noncanonical uppercase hexadecimal") { it.getJSONArray("affine").put(4, "3FF0000000000000") }
        rejects("short hex coefficient") { it.getJSONArray("affine").put(0, "000000000000000") }
        rejects("affine negative zero is noncanonical") { it.getJSONArray("affine").put(0, "8000000000000000") }
        rejects("NaN coefficient") { it.getJSONArray("affine").put(0, "7ff8000000000000") }
        rejects("infinite coefficient") { it.getJSONArray("affine").put(0, "7ff0000000000000") }
        rejects("oversized coefficient") { it.getJSONArray("affine").put(0, bits(1_000_000_001.0)) }
        rejects("singular affine axes") { it.getJSONArray("affine").put(3, ZERO) }
    }

    @Test fun rejectsMissingConflictingAndMalformedShapeTuplesAndModes() {
        rejects("absent operation array") { it.remove("operations") }
        rejects("an operation must be an object") { operations(it).put(0, JSONArray()) }
        rejects("compound step has an unexpected repeat flag") { operations(it).getJSONObject(0).put("repeat", true) }
        rejects("unknown operation mode") { operations(it).getJSONObject(0).put("mode", "UNION") }
        rejects("unsupported shape") { shape(it, 0).put("kind", "PATH") }
        rejects("rectangle missing its bounds") { shape(it, 0).remove("bounds") }
        rejects("rectangle supplies competing bounds and points") {
            shape(it, 0).put("points", shape(it, 2).getJSONArray("points"))
        }
        rejects("ellipse supplies too many bounds") { shape(it, 1).getJSONArray("bounds").put(ZERO) }
        rejects("ellipse has inverted bounds") { shape(it, 1).getJSONArray("bounds").put(0, bits(1.0)) }
        rejects("rectangle goes outside normalized artboard") { shape(it, 0).getJSONArray("bounds").put(1, bits(-.1)) }
        rejects("lasso point has three coordinates") { shape(it, 2).getJSONArray("points").getJSONArray(0).put(ZERO) }
        rejects("lasso point is a raw number") { shape(it, 2).getJSONArray("points").put(0, 1) }
        rejects("lasso point coordinate is a coercible decimal string") {
            shape(it, 2).getJSONArray("points").getJSONArray(0).put(0, "0.25")
        }
        rejects("lasso point coordinate is nonfinite") {
            shape(it, 2).getJSONArray("points").getJSONArray(0).put(1, "7ff8000000000000")
        }
    }

    @Test fun acceptsExactOperationAndPointCapsAndRejectsTheNextEntryBeforeTypedLists() {
        val mask = imageMask()
        val empty = ProCompoundMaskCodec.encode(mask.copy(selection = ProCompoundSelection()))
        assertTrue(ProCompoundMaskCodec.decode(empty).selection.operations.isEmpty())

        val maxSteps = ProCompoundSelection(List(ProCompoundSelection.MAX_OPERATIONS) {
            ProSelectionOperation(ProSelectionCombine.ADD, rect)
        })
        val stepWire = ProCompoundMaskCodec.encode(mask.copy(selection = maxSteps))
        assertEquals(maxSteps, ProCompoundMaskCodec.decode(stepWire).selection)
        operations(stepWire).put(operations(stepWire).getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { ProCompoundMaskCodec.decode(stepWire) }

        val maxLasso = ProCompoundSelection.MAX_LASSO_POINTS
        val remaining = ProCompoundSelection.MAX_TOTAL_LASSO_POINTS - 4 * maxLasso
        val steps = List(4) { countedContour(maxLasso) } + countedContour(remaining)
        val total = ProCompoundSelection(steps)
        val totalWire = ProCompoundMaskCodec.encode(mask.copy(selection = total))
        assertEquals(total, ProCompoundMaskCodec.decode(totalWire).selection)
        val last = shape(totalWire, steps.lastIndex).getJSONArray("points")
        last.put(last.getJSONArray(0))
        assertThrows(IllegalArgumentException::class.java) { ProCompoundMaskCodec.decode(totalWire) }

        val perLasso = ProCompoundMaskCodec.encode(mask.copy(selection = ProCompoundSelection(listOf(countedContour(maxLasso)))))
        val points = shape(perLasso, 0).getJSONArray("points")
        points.put(points.getJSONArray(0))
        assertThrows(IllegalArgumentException::class.java) { ProCompoundMaskCodec.decode(perLasso) }
        rejects("a lasso with two points") { shape(it, 2).getJSONArray("points").remove(2) }
    }

    private fun imageMask() = requireNotNull(ProCompoundMask.attach(ProCompoundSelection(listOf(
        ProSelectionOperation(ProSelectionCombine.REPLACE, rect),
        ProSelectionOperation(ProSelectionCombine.ADD, ellipse),
        ProSelectionOperation(ProSelectionCombine.SUBTRACT, lasso),
        ProSelectionOperation(ProSelectionCombine.INTERSECT,
            ProSelectionShape.Rectangle(0.0, 0.0, 1.0, 1.0))
    )), photo, 320, 160))

    @Test fun nativeRefinementKeepsOneAuthoredGridAcrossLayerGroupAndSavedChannel() {
        val old = imageMask()
        val size = ProPixelSize(320, 160)
        val spec = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 7)
        val refined = ProCompoundSelection(old.selection.operations, spec)
        val layer = photo.copy(compoundMask = old.copy(selection = refined))
        val groupId = "20000000-0000-0000-0000-000000000001"
        val maskId = "20000000-0000-0000-0000-000000000002"
        val channelId = "20000000-0000-0000-0000-000000000003"
        val group = ProLayerNode.Group(groupId, "Refined group", listOf(ProLayerNode.Layer(IMAGE_ID)),
            mask = ProGroupMask(maskId, groupId, size, selection = refined))
        val document = ProDocument(layers = listOf(layer), layerTree = ProLayerTree(listOf(group)),
            savedSelections = ProSavedSelections(listOf(ProSavedSelectionChannel(channelId, "Soft edge", refined))))
        val wire = ProStore.encode(document)
        val json = JSONObject(wire)
        assertEquals(17, json.getInt("version"))
        assertEquals(2, json.getJSONObject("savedSelections").getInt("version"))
        assertEquals(2, json.getJSONArray("layerTree").getJSONObject(0).getJSONObject("mask").getInt("version"))
        val reopened = requireNotNull(ProStore.decode(wire))
        assertEquals(document, reopened)
        assertEquals(wire, ProStore.encode(reopened))
        assertEquals(spec, reopened.savedSelections.recall(channelId)?.refinement)

        val downgraded = JSONObject(wire).put("version", 15)
        assertNull(ProStore.decode(downgraded.toString()))
        val malformed = JSONObject(wire)
        malformed.getJSONArray("layers").getJSONObject(0).getJSONObject("compoundMask")
            .getJSONObject("refinement").put("radius", 17)
        assertNull(ProStore.decode(malformed.toString()))
    }

    private fun rejects(label: String, corrupt: (JSONObject) -> Unit) {
        val json = ProCompoundMaskCodec.encode(imageMask())
        corrupt(json)
        assertThrows(label, IllegalArgumentException::class.java) {
            ProCompoundMaskCodec.decode(JSONObject(json.toString()))
        }
    }

    private fun countedContour(count: Int) = ProSelectionOperation(ProSelectionCombine.ADD, ProSelectionShape.Lasso(
        List(count) { index -> ProSelectionPoint(index.toDouble() / count, if (index % 2 == 0) .25 else .75) }
    ))

    private fun bits(value: Double) = java.lang.Long.toHexString(value.toBits()).padStart(16, '0')

    private fun operations(json: JSONObject) = json.getJSONArray("operations")

    private fun shape(json: JSONObject, index: Int) = operations(json).getJSONObject(index).getJSONObject("shape")

    private companion object {
        const val IMAGE_ID = "10000000-0000-0000-0000-000000000001"
        const val SHAPE_ID = "10000000-0000-0000-0000-000000000002"
        const val ZERO = "0000000000000000"
    }
}

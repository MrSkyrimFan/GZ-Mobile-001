package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProMaskStrokeCodec
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSelectionKind
import com.greenezone.gzphotoeditor.editor.ProSourcePlacement
import com.greenezone.gzphotoeditor.editor.ProStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProPaintedMaskCodecTest {
    private val sourceSize = ProPixelSize(320, 240)
    private val exampleStroke = ProMaskStroke(
        listOf(ProMaskPoint(.25f, .5f), ProMaskPoint(.75f, .25f)), .125f, 128, .75f
    )

    @Test fun prePaintedAnalyticV8WireBytesRemainExact() {
        val expected = analyticV8()
        val decoded = requireNotNull(ProStore.decode(expected))
        assertEquals(8, JSONObject(expected).getInt("version"))
        val layer = decoded.layers.single()
        assertEquals(layerId(1), layer.layerId)
        assertEquals(ProSelectionKind.RECTANGLE, requireNotNull(layer.mask).kind)
        assertNotNull(layer.mask?.anchor)
        assertNull(layer.paintedMask)
        assertArrayEquals(expected.toByteArray(Charsets.UTF_8), ProStore.encode(decoded).toByteArray(Charsets.UTF_8))
    }

    @Test fun v9RoundTripsExactBindingsOrderedStrokesAndIndependentAnalyticReset() {
        val analytic = requireNotNull(ProStore.decode(analyticV8()))
        val painted = layer(2, ProMaskCoverage(listOf(exampleStroke,
            ProMaskStroke(listOf(ProMaskPoint(.375f, .625f)), .0625f, 255, 1f))))
        val document = analytic.copy(layers = analytic.layers + painted)
        val encoded = ProStore.encode(document)
        val root = JSONObject(encoded)
        assertEquals(9, root.getInt("version"))
        assertFalse(root.getJSONArray("layers").getJSONObject(0).has("paintedMask"))
        assertFalse(root.getJSONArray("layers").getJSONObject(1).has("mask"))
        assertFalse(requireNotNull(painted.paintedMask).enabled)
        val reopened = requireNotNull(ProStore.decode(encoded))
        assertEquals(document, reopened)
        assertEquals(encoded, ProStore.encode(reopened))

        val envelope = ProStore.encodeProject(document, analytic).toString(Charsets.UTF_8)
        val result = requireNotNull(ProStore.decodeProject(envelope))
        assertEquals(document, result.document)
        assertEquals(analytic, result.resetDocument)
        assertEquals(analyticV8(), ProStore.encode(result.resetDocument))

        val full = requireNotNull(painted.paintedMask)
        assertEquals(255, full.density)
        assertFalse(mask(root, 1).has("density"))
        val reduced = document.copy(layers = analytic.layers + painted.copy(paintedMask = full.copy(density = 128)))
        val wire = ProStore.encode(reduced)
        assertEquals(101, JSONObject(wire).getInt("version"))
        assertEquals(128, mask(JSONObject(wire), 1).getInt("density"))
        assertEquals(reduced, ProStore.decode(wire))
        assertEquals(encoded, ProStore.encode(reduced.copy(layers = analytic.layers +
            painted.copy(paintedMask = full.copy(density = 255)))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 100).toString()))
        assertNull(ProStore.decode(JSONObject(encoded).put("version", 101).toString()))
        for (invalid in listOf(-1, 255, 256, 128.5, "128", JSONObject.NULL)) {
            val malformed = JSONObject(wire)
            mask(malformed, 1).put("density", invalid)
            assertNull(ProStore.decode(malformed.toString()))
            assertNull(ProStore.decodeProject(JSONObject(encoded).put("resetDocument", malformed).toString()))
        }
        val duplicate = wire.replace("\"density\":128", "\"density\":120,\"density\":128")
        assertNotEquals(wire, duplicate)
        assertNull(ProStore.decode(duplicate))
        assertNull(ProStore.decode(wire + "{}"))
    }

    @Test fun v9RejectsWrongBindingsAndDuplicateMaskIdentity() {
        rejects("wrong layer") { mask(it).put("layer", layerId(2)) }
        rejects("wrong placement") { mask(it).put("placement", "painted-placement-2") }
        rejects("wrong oriented source size") { source(it).put("width", 321) }
        rejects("duplicate mask id") { mask(it, 1).put("id", mask(it).getString("id")) }
        rejects("analytic and painted on the same layer") {
            it.getJSONArray("layers").getJSONObject(0).put("mask", JSONObject("""{"kind":"RECTANGLE"}"""))
        }
        rejects("painted field on legacy version") { it.put("version", 8) }
    }

    @Test fun v9RejectsFractionalDimensionsAndOutOfRangeRawFractionsBeforeNarrowing() {
        rejects("fractional source width") { source(it).put("width", 320.25) }
        rejects("string source height") { source(it).put("height", "240") }
        rejects("nonpositive source height") { source(it).put("height", 0) }
        rejects("source width beyond an Int") { source(it).put("width", Int.MAX_VALUE.toLong() + 1) }
        rejects("fractional layer source height") {
            it.getJSONArray("layers").getJSONObject(0).getJSONObject("sourceSize").put("height", 240.25)
        }
        rejects("nonintegral source byte count") { source(it).put("bytes", 312.5) }
        rejects("fractional target amplitude") { stroke(it).put("target", 128.5) }
        rejects("radius that rounds down to 1 as a Float") { stroke(it).put("radius", 1.00000001) }
        rejects("hardness that rounds down to 1 as a Float") { stroke(it).put("hardness", 1.00000001) }
        rejects("point just beyond the source boundary") {
            stroke(it).getJSONArray("points").getJSONArray(0).put(0, 1.00000001)
        }
        rejects("negative coordinate that rounds to signed zero") {
            stroke(it).getJSONArray("points").getJSONArray(0).put(1, -1e-65)
        }
        rejects("string coordinate") { stroke(it).getJSONArray("points").getJSONArray(0).put(0, "0.25") }
    }

    @Test fun v9RejectsCountOverrunsBelowTheExistingByteLimit() {
        rejects("per-stroke limit") { root ->
            val points = stroke(root).getJSONArray("points")
            while (points.length() <= ProMaskCoverage.MAX_POINTS_PER_STROKE) {
                points.put(JSONArray().put(.375).put(.625))
            }
        }
        rejects("per-mask stroke limit") { root ->
            val strokes = mask(root).getJSONArray("strokes")
            val example = strokes.getJSONObject(0)
            while (strokes.length() <= ProMaskCoverage.MAX_STROKES) strokes.put(example)
        }

        val longStroke = ProMaskStroke(List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { index ->
            ProMaskPoint(index.toFloat() / ProMaskCoverage.MAX_POINTS_PER_STROKE, .5f)
        }, .125f, 128)
        val full = ProMaskCoverage(List(ProMaskCoverage.MAX_POINTS / longStroke.points.size) { longStroke })
        val atLimit = ProDocument(layers = List(ProMath.MAX_PAINTED_POINTS / ProMaskCoverage.MAX_POINTS) {
            layer(it + 1, full)
        })
        assertEquals(ProMath.MAX_PAINTED_POINTS, full.strokes.sumOf { it.points.size } * atLimit.layers.size)
        val bounded = ProStore.encode(atLimit)
        assertTrue(bounded.toByteArray(Charsets.UTF_8).size < 3_000_000)
        assertEquals(atLimit, ProStore.decode(bounded))

        val overMask = JSONObject(ProStore.encode(ProDocument(listOf(layer(1, full)))))
        mask(overMask).getJSONArray("strokes").put(stroke(fixture()))
        assertNull("one mask exceeds its own point limit", ProStore.decode(overMask.toString()))

        val overDocument = JSONObject(bounded)
        val extra = JSONObject(ProStore.encode(ProDocument(listOf(layer(atLimit.layers.size + 1)))))
        overDocument.getJSONArray("layers").put(extra.getJSONArray("layers").getJSONObject(0))
        val oversized = overDocument.toString()
        assertTrue(oversized.toByteArray(Charsets.UTF_8).size < 3_000_000)
        assertNull("individually valid masks exceed the document point budget", ProStore.decode(oversized))
    }

    @Test fun v48PhotoStrokeOpacityIsStrictAndUnaffectedV9BytesStillRoundTrip() {
        val legacyText = fixture().toString()
        val legacy = requireNotNull(ProStore.decode(legacyText))
        assertEquals(legacyText, ProStore.encode(legacy))
        assertEquals(9, JSONObject(legacyText).getInt("version"))
        assertFalse(stroke(JSONObject(legacyText)).has("strokeOpacity"))

        val weighted = ProMaskStroke(exampleStroke.points, exampleStroke.radius, exampleStroke.target,
            exampleStroke.hardness, opacityPercent = 50)
        val document = legacy.copy(layers = listOf(
            layer(1, ProMaskCoverage(listOf(exampleStroke, weighted))), legacy.layers[1]
        ))
        val text = ProStore.encode(document)
        val root = JSONObject(text)
        assertEquals(48, root.getInt("version"))
        assertFalse(stroke(root).has("strokeOpacity"))
        assertEquals(50, mask(root).getJSONArray("strokes").getJSONObject(1).getInt("strokeOpacity"))
        assertEquals(document, ProStore.decode(text))
        assertEquals(text, ProStore.encode(requireNotNull(ProStore.decode(text))))
        val retired = requireNotNull(ProStore.decodeProject(
            ProStore.encodeProject(legacy, document).toString(Charsets.UTF_8)
        ))
        assertEquals(document, retired.resetDocument)
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskStrokeCodec.decode(mask(root).getJSONArray("strokes"), strictFields = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskStrokeCodec.encode(ProMaskCoverage(listOf(weighted)))
        }

        fun rejected(alter: (JSONObject, JSONObject) -> Unit) {
            val json = JSONObject(text)
            alter(json, mask(json).getJSONArray("strokes").getJSONObject(1))
            assertNull(ProStore.decode(json.toString()))
        }
        rejected { json, _ -> json.put("version", 47) }
        rejected { _, stroke -> stroke.remove("strokeOpacity") }
        rejected { _, stroke -> stroke.put("strokeOpacity", 100) }
        rejected { _, stroke -> stroke.put("strokeOpacity", 0) }
        rejected { _, stroke -> stroke.put("strokeOpacity", 50.25) }
        rejected { _, stroke -> stroke.put("strokeOpacity", "50") }
        rejected { _, stroke -> stroke.put("undocumented", 1) }
        val duplicate = text.replace("\"strokeOpacity\":50", "\"strokeOpacity\":34,\"strokeOpacity\":50")
        assertNotEquals(text, duplicate)
        assertNull(ProStore.decode(duplicate))
        assertNull(ProStore.decode(text + "{}"))
    }

    @Test fun v71PhotoFlowIsExplicitAndKeepsTheLegacyRecordAndForeignOwnersClosed() {
        val old = fixture().toString()
        val legacy = requireNotNull(ProStore.decode(old))
        val flowStroke = ProMaskStroke(exampleStroke.points, exampleStroke.radius, exampleStroke.target,
            exampleStroke.hardness, opacityPercent = 50, flowPercent = 100)
        val document = legacy.copy(layers = listOf(
            layer(1, ProMaskCoverage(listOf(exampleStroke, flowStroke))), legacy.layers[1]))
        val wire = ProStore.encode(document)
        val encoded = JSONObject(wire)
        val strokes = mask(encoded).getJSONArray("strokes")
        assertEquals(71, encoded.getInt("version"))
        assertEquals(stroke(JSONObject(old)).toString(), strokes.getJSONObject(0).toString())
        assertEquals(100, strokes.getJSONObject(1).getInt("strokeFlow"))
        assertEquals(document, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertEquals(old, ProStore.encode(legacy))
        assertEquals(document, requireNotNull(ProStore.decodeProject(
            ProStore.encodeProject(legacy, document).toString(Charsets.UTF_8))).resetDocument)
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskStrokeCodec.decode(strokes, strictFields = true, allowOpacity = true, allowPressure = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskStrokeCodec.encode(ProMaskCoverage(listOf(flowStroke)), allowOpacity = true)
        }
        assertNull(ProStore.decode(JSONObject(wire).put("version", 70).toString()))
        assertNull(ProStore.decode(JSONObject(old).put("version", 71).toString()))
        val duplicate = wire.replace("\"strokeFlow\":100", "\"strokeFlow\":30,\"strokeFlow\":100")
        assertNotEquals(wire, duplicate)
        assertNull(ProStore.decode(duplicate))
        assertNull(ProStore.decode(wire + "{}"))
        for (invalid in listOf(0, 101, 50.5, "50", JSONObject.NULL)) {
            val malformed = JSONObject(wire)
            mask(malformed).getJSONArray("strokes").getJSONObject(1).put("strokeFlow", invalid)
            assertNull(ProStore.decode(malformed.toString()))
        }
    }

    private fun rejects(description: String, edit: (JSONObject) -> Unit) {
        val root = fixture()
        edit(root)
        assertNull(description, ProStore.decode(root.toString()))
    }

    private fun fixture() = JSONObject(ProStore.encode(ProDocument(listOf(layer(1), layer(2)))))
    private fun mask(root: JSONObject, index: Int = 0) =
        root.getJSONArray("layers").getJSONObject(index).getJSONObject("paintedMask")
    private fun source(root: JSONObject) = mask(root).getJSONObject("source")
    private fun stroke(root: JSONObject) = mask(root).getJSONArray("strokes").getJSONObject(0)

    private fun layer(index: Int, coverage: ProMaskCoverage = ProMaskCoverage(listOf(exampleStroke))): ProLayer {
        val placement = ProSourcePlacement("painted-placement-$index", .5f, .5f, 1f)
        return ProLayer(
            uri = "content://fixture/painted/$index", name = "Painted $index",
            aspect = sourceSize.aspect, sourceSize = sourceSize, sourcePlacement = placement,
            layerId = layerId(index), paintedMask = ProPaintedMask(
                id = "20000000-0000-0000-0000-${index.toString().padStart(12, '0')}",
                layerId = layerId(index), placementId = placement.id,
                source = ProMaskSourceRef("a".repeat(64), 312L, sourceSize),
                coverage = coverage, enabled = index % 2 != 0
            )
        )
    }

    private fun layerId(index: Int) = "10000000-0000-0000-0000-${index.toString().padStart(12, '0')}"

    private fun analyticV8(): String {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val v7 = assets.open("pro02-legacy/prostore-v7.json").use { it.readBytes().toString(Charsets.UTF_8) }
        // The PR70 writer inserts analytic mask before retouches and appends layer identity after edits.
        val analytic = """{"kind":"RECTANGLE","x":0.5,"y":0.5,"width":0.5,"height":0.25,"invert":false,"feather":0,"imageAnchor":{"x":0.5,"y":0.5,"scale":1,"rotation":0,"canvasAspect":1.3333333730697632,"imageAspect":1.3333333730697632},"points":[]}"""
        val retouches = "\"retouches\":[]"
        check(v7.contains(retouches) && v7.endsWith("}]}"))
        val beforeId = v7.replaceFirst("\"version\":7", "\"version\":8")
            .replaceFirst(retouches, "\"mask\":$analytic,$retouches")
        return beforeId.dropLast(3) + ",\"layerId\":\"${layerId(1)}\"}]}"
    }
}

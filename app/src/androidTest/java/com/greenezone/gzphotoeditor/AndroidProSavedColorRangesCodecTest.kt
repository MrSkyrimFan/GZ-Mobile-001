package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProSavedColorRangesCodecTest {
    private val size = ProPixelSize(37, 19)
    private val source = ProMaskSourceRef("9".repeat(64), 123_456L, size)

    private fun id(index: Int) = "9f7f4a0e-7345-44c9-ade2-" + index.toString().padStart(12, '0')

    private fun record(index: Int = 1, name: String = "Rose edges", source: ProMaskSourceRef = this.source) =
        ProSavedColorRange(id(index), name, id(13), id(14), source,
            ProColorRangeSettings(7, ProSampledSelectionMetric.LUMINANCE,
                ProSampledSelectionMode.CONTIGUOUS, inverted = true),
            listOf(ProColorRangePick(1, 2, ProColorRangeOperation.ADD),
                ProColorRangePick(36, 18, ProColorRangeOperation.INTERSECT),
                ProColorRangePick(0, 0, ProColorRangeOperation.SUBTRACT)))

    private fun wire() = ProSavedColorRangesCodec.encode(ProSavedColorRanges(listOf(record())))

    private fun JSONObject.entry() = getJSONArray("ranges").getJSONObject(0)

    @Test fun namedRecipeHasOrderedCoordinatesAndSourceProofButNoRasterOrProviderUri() {
        val list = ProSavedColorRanges(listOf(record(), record(2, "Second range")))
        val encoded = ProSavedColorRangesCodec.encode(list)
        val first = encoded.entry()
        val expectedFields = setOf("id", "name", "layerId", "placementId", "sha256", "bytes", "width",
            "height", "metric", "mode", "tolerance", "inverted", "picks")
        assertEquals(expectedFields, first.keys().asSequence().toSet())
        assertEquals(id(13), first.getString("layerId"))
        assertEquals(id(14), first.getString("placementId"))
        assertEquals(source.sha256, first.getString("sha256"))
        assertEquals(123456L, first.getLong("bytes"))
        assertEquals("LUMINANCE", first.getString("metric"))
        assertEquals("CONTIGUOUS", first.getString("mode"))
        assertEquals(7, first.getInt("tolerance"))
        assertTrue(first.getBoolean("inverted"))
        assertEquals("""[[1,2,"ADD"],[36,18,"INTERSECT"],[0,0,"SUBTRACT"]]""",
            first.getJSONArray("picks").toString())
        val reopened = ProSavedColorRangesCodec.decode(JSONObject(encoded.toString()))
        assertEquals(list, reopened)
        assertEquals(encoded.toString(), ProSavedColorRangesCodec.encode(reopened).toString())
    }

    @Test fun rejectsUnknownFieldsVersionsOversizeAndDuplicateChannelIdentities() {
        fun rejected(raw: JSONObject) {
            assertThrows(IllegalArgumentException::class.java) { ProSavedColorRangesCodec.decode(raw) }
        }
        rejected(wire().put("version", 2))
        rejected(wire().put("ranges", JSONArray()))
        rejected(wire().apply { entry().put("bits", "") })
        rejected(wire().apply { entry().put("uri", "content://other/photo") })
        rejected(wire().apply { entry().put("width", ProSelectionTile.MAX_WIDTH + 1) })
        rejected(wire().apply { entry().put("bytes", ProMaskSource.MAX_BYTES + 1) })
        rejected(wire().apply { getJSONArray("ranges").put(JSONObject(entry().toString())) })
        rejected(wire().apply { getJSONArray("ranges").put(JSONObject(entry().toString()).put("id", id(2))) })
        rejected(wire().apply {
            val first = entry()
            put("ranges", JSONArray().apply { repeat(13) { put(JSONObject(first.toString())) } })
        })
    }

    @Test fun v55RequiresRealSampledRecipeAndPreservesHiddenGroupCurrentAndResetWire() {
        val image = ProLayer("content://fixture/original", name = "Original", layerId = id(13),
            aspect = size.aspect, sourceSize = size, sourcePlacement = ProSourcePlacement(id(14), .5f, .5f, 1f))
        val group = ProLayerNode.Group(id(20), "Hidden", listOf(ProLayerNode.Layer(id(13))), visible = false)
        val ordinary = ProDocument(listOf(image), canvasSize = size, layerTree = ProLayerTree(listOf(group)))
        val old = ProStore.encode(ordinary)
        assertEquals(54, JSONObject(old).getInt("version"))
        assertEquals(ordinary, ProStore.decode(old))
        val saved = ordinary.copy(savedColorRanges = ProSavedColorRanges(listOf(record())))
        val wire = ProStore.encode(saved)
        assertEquals(55, JSONObject(wire).getInt("version"))
        assertEquals(saved, ProStore.decode(wire))
        assertEquals(old, ProStore.encode(requireNotNull(ProStore.decode(wire)).copy(savedColorRanges = ProSavedColorRanges())))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 54).toString()))
        assertNull(ProStore.decode(JSONObject(wire).apply { remove(ProSavedColorRangesCodec.FIELD) }.toString()))
        assertNull(ProStore.decode(wire.replace("\"inverted\":true", "\"inverted\":false,\"inverted\":true")))
        assertNull(ProStore.decode(wire + "{}"))
        val project = ProStore.encodeProject(ordinary, saved).toString(Charsets.UTF_8)
        val reopened = requireNotNull(ProStore.decodeProject(project))
        assertEquals(ordinary, reopened.document)
        assertEquals(saved, reopened.resetDocument)
        assertNull(ProStore.decodeProject(JSONObject(project).apply {
            getJSONObject("resetDocument").put("version", 54)
        }.toString()))
    }

    @Test fun rejectsFractionalRawCoordinatesTypeCoercionAndInvalidFirstSample() {
        val values = listOf(
            wire().apply { entry().put("bytes", "123456") },
            wire().apply { entry().put("width", 37.1) },
            wire().apply { entry().put("placementId", "   ") },
            wire().apply { entry().put("mode", "OTHER") },
            wire().apply { entry().put("inverted", "true") },
            wire().apply { entry().getJSONArray("picks").getJSONArray(0).put(0, 1.5) },
            wire().apply { entry().getJSONArray("picks").getJSONArray(0).put(0, size.width) },
            wire().apply { entry().getJSONArray("picks").getJSONArray(0).put(2, "SUBTRACT") }
        )
        for (invalid in values) {
            assertTrue("Invalid raw record accepted: $invalid",
                runCatching { ProSavedColorRangesCodec.decode(invalid) }.isFailure)
        }
    }
}

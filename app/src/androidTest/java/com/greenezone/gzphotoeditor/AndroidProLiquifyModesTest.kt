package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProLiquifyModesTest {
    private val size = ProPixelSize(96, 96)
    private val source = ProMaskSourceRef("b".repeat(64), 504L, size)
    private val center = ProMaskPoint(.5f, .5f)

    @Test
    fun craftedV25AndV26BytesStayCanonicalAndV27OwnsVersionTwoModes() {
        val photo = ProImageGeometry.recordImport(
            ProLayer("content://fixture/legacy-liquify", name = "Legacy Push", layerId = id(1)), size, placementId = id(2)
        )
        val push = ProLiquifyStroke(id(3), .14f, 73, listOf(ProMaskPoint(.4f, .5f), ProMaskPoint(.6f, .5f)))
        val legacy = record(push)
        val baseline = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
        val ink = InkStroke(listOf(BrushPoint(.2f, .5f), BrushPoint(.7f, .5f)), Color.BLUE, .12f, .8f)
        val drawing = ProLayer("", kind = ProLayerKind.DRAWING, name = "Pressure drawing", layerId = id(5))
            .withBrushStroke(ink, ProBrushDynamics(ProBrushSettings(pressure = true), listOf(160, 230)))
        val brushBaseline = baseline.copy(layers = listOf(photo, drawing))
        val archivedPush = JSONObject(
            """{"version":1,"layer":"${id(1)}","placement":"${id(2)}","source":{"width":96,"height":96,"sha256":"${source.sha256}","bytes":504},"strokes":[{"id":"${id(3)}","radiusBits":1041194025,"strength":73,"points":[[1053609165,1056964608],[1058642330,1056964608]]}]}"""
        )
        assertEquals(archivedPush.toString(), ProLiquifyCodec.encode(legacy).toString())
        for ((root, version) in listOf(baseline to 25, brushBaseline to 26)) {
            val expected = insertLegacyRecord(ProStore.encode(root), archivedPush, version)
            val expectedDoc = root.copy(layers = listOf(photo.copy(liquify = legacy)) + root.layers.drop(1))
            assertEquals(expected, ProStore.encode(expectedDoc))
            val reopened = requireNotNull(ProStore.decode(expected))
            assertEquals(expectedDoc, reopened)
            assertEquals(expected, ProStore.encode(reopened))
            assertEquals(ProLiquifyMode.PUSH, reopened.layers.first().liquify?.strokes?.single()?.mode)
        }

        val modes = record(push, stamp(6, ProLiquifyMode.EXPAND, .20f),
            stamp(7, ProLiquifyMode.SHRINK, .20f), stamp(8, ProLiquifyMode.FREEZE, .22f),
            stamp(9, ProLiquifyMode.THAW, .13f))
        val shaped = brushBaseline.copy(layers = listOf(photo.copy(liquify = modes), drawing))
        val native = ProStore.encode(shaped)
        val doc = JSONObject(native)
        assertEquals(27, doc.getInt("version"))
        val layer = doc.getJSONArray("layers").getJSONObject(0)
        val nested = layer.getJSONObject("liquify")
        val raw = nested.getJSONArray("strokes")
        assertEquals(2, nested.getInt("version"))
        assertEquals(listOf("PUSH", "EXPAND", "SHRINK", "FREEZE", "THAW"),
            (0 until raw.length()).map { raw.getJSONObject(it).getString("mode") })
        assertEquals(shaped, ProStore.decode(native))
        assertEquals(modes, ProLiquifyCodec.decode(nested, ProLiquifyRecord.MAX_DOCUMENT_POINTS))
        assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))

        assertNull(ProStore.decode(JSONObject(native).put("version", 26).toString()))
        layer.put("liquify", archivedPush)
        assertNull(ProStore.decode(doc.toString()))
        val wrong = JSONObject(native)
        val strength = wrong.getJSONArray("layers").getJSONObject(0).getJSONObject("liquify")
            .getJSONArray("strokes").getJSONObject(3)
        strength.put("strength", 99L)
        assertNull(ProStore.decode(wrong.toString()))
        strength.put("strength", 100L).put("mode", "ARBITRARY")
        assertNull(ProStore.decode(wrong.toString()))
    }

    @Test
    fun actualRadialRasterMovesPremultipliedAlphaAndPhysicalFreezeAndThawReplay() {
        val red = Color.argb(128, 255, 0, 0)
        val sourcePixels = IntArray(size.width * size.height) { liquifyModeSourcePixel(it % size.width, it / size.width) }
        val input = Bitmap.createBitmap(sourcePixels, size.width, size.height, Bitmap.Config.ARGB_8888)
        val expand = stamp(6, ProLiquifyMode.EXPAND, .20f)
        val shrink = stamp(7, ProLiquifyMode.SHRINK, .20f)
        val freeze = stamp(8, ProLiquifyMode.FREEZE, .22f)
        val thaw = stamp(9, ProLiquifyMode.THAW, .22f)
        fun rendered(vararg steps: ProLiquifyStroke): IntArray {
            val result = ProLiquifyRaster.render(input, record(*steps))
            try {
                return IntArray(size.width * size.height).also {
                    result.getPixels(it, 0, size.width, 0, 0, size.width, size.height)
                }
            } finally { result.recycle() }
        }
        try {
            val sourceEdge = 47 * size.width + 55
            val inward = 47 * size.width + 53
            val expanded = rendered(expand)
            val shrunk = rendered(shrink)
            assertEquals(0, sourcePixels[sourceEdge])
            assertEquals(red, sourcePixels[inward])
            assertTrue(Color.alpha(expanded[sourceEdge]) >= 64)
            assertEquals(255, Color.red(expanded[sourceEdge]))
            assertEquals(0, Color.green(expanded[sourceEdge]))
            assertEquals(0, Color.blue(expanded[sourceEdge]))
            assertEquals(Color.TRANSPARENT, shrunk[inward])
            assertEquals(sourcePixels[47 * size.width + 80], expanded[47 * size.width + 80])
            assertEquals(red, shrunk[48 * size.width + 48])
            assertArrayEquals(sourcePixels, rendered(freeze))
            assertArrayEquals(sourcePixels, rendered(freeze, expand))
            assertArrayEquals(expanded, rendered(freeze, thaw, expand))
        } finally { input.recycle() }
    }

    private fun insertLegacyRecord(baseline: String, legacy: JSONObject, version: Int): String {
        val root = JSONObject(baseline)
        val oldLayers = root.getJSONArray("layers")
        val original = oldLayers.getJSONObject(0)
        val layer = JSONObject()
        for (key in original.keys()) {
            layer.put(key, original.get(key))
            if (key == "effectAmount") layer.put("liquify", JSONObject(legacy.toString()))
        }
        val layers = JSONArray().put(layer)
        for (index in 1 until oldLayers.length()) layers.put(oldLayers.getJSONObject(index))
        return root.put("version", version).put("layers", layers).toString()
    }

    private fun stamp(n: Int, mode: ProLiquifyMode, radius: Float) =
        ProLiquifyStroke(id(n), radius, 100, listOf(center), mode)

    private fun record(vararg strokes: ProLiquifyStroke) = ProLiquifyRecord(id(1), id(2), source, strokes.toList())

    private fun id(n: Int) = "91000000-0000-4000-8000-" + n.toString().padStart(12, '0')
}

internal fun liquifyModeSourcePixel(x: Int, y: Int): Int {
    val dx = x + .5 - 48
    val dy = y + .5 - 48
    return if (dx * dx + dy * dy <= 6.2 * 6.2) Color.argb(128, 255, 0, 0) else Color.TRANSPARENT
}

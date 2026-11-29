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

    @Test
    fun pullUsesNativeV42WithMaterialBristlesAndGradientWithoutChangingEarlierRecords() {
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/pull", layerId = id(1)), size, placementId = id(2)
        )
        val pull = ProLiquifyStroke(id(21), .20f, 70,
            listOf(ProMaskPoint(.484375f, .5f), center), ProLiquifyMode.PULL)
        val material = ProMaterialRetexture(period = 12, relief = 80).addStroke(listOf(center), .22f, paints = true)
        val record = ProLiquifyRecord(id(1), id(2), source, listOf(stamp(22, ProLiquifyMode.FREEZE, .22f), pull), material)
        val drawing = ProLayer("", name = "Bristles", kind = ProLayerKind.DRAWING, layerId = id(23))
            .withBrushStroke(InkStroke(listOf(BrushPoint(.5f, .5f)), Color.BLUE, .08f),
                ProBrushDynamics(ProBrushSettings(tip = ProBrushTip.BRISTLES), listOf(255)))
        val contour = ProCubicContour(id(24), true, listOf(
            ProCubicNode(id(25), ProGeometryPoint(.25, .25)), ProCubicNode(id(26), ProGeometryPoint(.75, .25)),
            ProCubicNode(id(27), ProGeometryPoint(.5, .75))
        ))
        val vector = ProCubicPath(id(28), id(29), size, listOf(contour),
            ProVectorStyle(gradientFill = ProBackdropGradient(Color.RED, Color.BLUE, 30)))
        val shape = ProLayer("", kind = ProLayerKind.SHAPE, name = "Gradient", layerId = id(29), cubicPath = vector)
        val doc = ProDocument(listOf(layer.copy(liquify = record), drawing, shape),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        val native = ProStore.encode(doc)
        assertEquals(42, JSONObject(native).getInt("version"))
        assertEquals(doc, ProStore.decode(native))
        assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
        val nested = ProLiquifyCodec.encode(record)
        assertEquals(4, nested.getInt("version"))
        assertEquals("PULL", nested.getJSONArray("strokes").getJSONObject(1).getString("mode"))
        assertEquals(record, ProLiquifyCodec.decode(nested, 20, allowMaterial = true,
            remainingMaterialPoints = 20, allowPull = true))
        fun reject(change: (JSONObject, JSONObject, JSONObject) -> Unit) {
            val root = JSONObject(native)
            val warp = root.getJSONArray("layers").getJSONObject(0).getJSONObject("liquify")
            val gesture = warp.getJSONArray("strokes").getJSONObject(1)
            change(root, warp, gesture)
            assertNull(ProStore.decode(root.toString()))
        }
        reject { root, _, _ -> root.put("version", 41) }
        reject { root, _, _ -> root.put("version", 42.5) }
        reject { _, warp, _ -> warp.put("version", 3) }
        reject { _, _, gesture -> gesture.put("mode", "PUSH") }
        reject { _, _, gesture -> gesture.getJSONArray("points").remove(1) }
        reject { _, _, gesture -> gesture.put("mode", "Unknown") }

        val older = ProLiquifyRecord(id(1), id(2), source, record.strokes.take(1), material)
        val materialOnly = doc.copy(layers = listOf(layer.copy(liquify = older)))
        assertEquals(3, ProLiquifyCodec.encode(older).getInt("version"))
        val materialWire = ProStore.encode(materialOnly)
        assertEquals(34, JSONObject(materialWire).getInt("version"))
        assertEquals(materialWire, ProStore.encode(requireNotNull(ProStore.decode(materialWire))))
        val mixedOlder = ProStore.encode(doc.copy(layers = listOf(layer.copy(liquify = older), drawing, shape)))
        assertEquals(41, JSONObject(mixedOlder).getInt("version"))
        assertEquals(mixedOlder, ProStore.encode(requireNotNull(ProStore.decode(mixedOlder))))
        assertNull(ProStore.decode(JSONObject(mixedOlder).put("version", 42).toString()))
    }

    @Test
    fun matchedDirectionalStrokesMoveOppositePremultipliedSamplesAndRespectFreeze() {
        val red = Color.argb(64, 255, 0, 0)
        val blue = Color.argb(160, 0, 0, 255)
        val original = IntArray(96 * 96) { if (it % 96 < 48) red else blue }
        val input = Bitmap.createBitmap(original, 96, 96, Bitmap.Config.ARGB_8888)
        val path = listOf(ProMaskPoint(.484375f, .5f), center)
        val push = ProLiquifyStroke(id(30), .20f, 100, path, ProLiquifyMode.PUSH)
        val pull = ProLiquifyStroke(id(31), .20f, 100, path, ProLiquifyMode.PULL)
        val freeze = stamp(32, ProLiquifyMode.FREEZE, .22f)
        val thaw = stamp(33, ProLiquifyMode.THAW, .22f)
        fun rendered(vararg strokes: ProLiquifyStroke): IntArray {
            val result = ProLiquifyRaster.render(input, record(*strokes))
            return try {
                IntArray(original.size).also { result.getPixels(it, 0, 96, 0, 0, 96, 96) }
            } finally { result.recycle() }
        }
        try {
            val pushed = rendered(push)
            val pulled = rendered(pull)
            val leftOfBoundary = 48 * 96 + 47
            val rightOfBoundary = 48 * 96 + 48
            assertEquals(red, pushed[rightOfBoundary])
            assertEquals(blue, pulled[leftOfBoundary])
            assertEquals(red, pushed[leftOfBoundary])
            assertEquals(blue, pulled[rightOfBoundary])
            assertEquals(red, pulled[48 * 96 + 12])
            assertEquals(blue, pulled[5 * 96 + 60])
            assertArrayEquals(original, rendered(freeze, pull))
            assertArrayEquals(pulled, rendered(freeze, thaw, pull))
        } finally { input.recycle() }
    }

    @Test
    fun v50OwnsOnlyExactSourcePixelAreasAndPreservesUnrestrictedPullBytes() {
        val photo = ProImageGeometry.recordImport(
            ProLayer("content://fixture/restricted-pull", layerId = id(1)), size, placementId = id(2)
        )
        val path = listOf(ProMaskPoint(.38f, .52f), ProMaskPoint(.68f, .52f))
        val prior = ProLiquifyStroke(id(51), .20f, 73, path, ProLiquifyMode.PULL)
        val freeze = stamp(52, ProLiquifyMode.FREEZE, .14f)
        val area = ProLiquifyRegion(13, 20, 77, 70)
        val inside = ProLiquifyStroke(id(53), .20f, 72, path, ProLiquifyMode.PUSH, area)
        val linkedPhoto = photo.copy(originalIdentity = source)
        val legacy = ProDocument(listOf(photo.copy(liquify = record(prior, freeze))), canvasSize = size)
        val v49 = legacy.copy(layers = listOf(linkedPhoto.copy(liquify = record(prior, freeze))))
        val restricted = v49.copy(layers = listOf(linkedPhoto.copy(liquify = record(prior, freeze, inside))))
        val oldWire = ProStore.encode(legacy)
        val linkedWire = ProStore.encode(v49)
        val currentWire = ProStore.encode(restricted)
        assertEquals(42, JSONObject(oldWire).getInt("version"))
        assertEquals(49, JSONObject(linkedWire).getInt("version"))
        assertEquals(50, JSONObject(currentWire).getInt("version"))
        assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
        assertEquals(linkedWire, ProStore.encode(requireNotNull(ProStore.decode(linkedWire))))
        assertEquals(restricted, ProStore.decode(currentWire))
        assertEquals(currentWire, ProStore.encode(requireNotNull(ProStore.decode(currentWire))))

        fun reject(change: (JSONObject, JSONObject, JSONArray) -> Unit) {
            val root = JSONObject(currentWire)
            val warp = root.getJSONArray("layers").getJSONObject(0).getJSONObject("liquify")
            change(root, warp, warp.getJSONArray("strokes"))
            assertNull(ProStore.decode(root.toString()))
        }
        reject { root, _, _ -> root.put("version", 49) }
        reject { _, warp, _ -> warp.put("version", 4) }
        reject { _, _, steps -> steps.getJSONObject(2).remove("region") }
        reject { _, _, steps -> steps.getJSONObject(2).getJSONArray("region").put(0, 13.5) }
        reject { _, _, steps -> steps.getJSONObject(2).getJSONArray("region").put(2, 97) }
        reject { _, _, steps -> steps.getJSONObject(1).put("region", JSONArray().put(13).put(20).put(77).put(70)) }
        assertNull(ProStore.decode(JSONObject(linkedWire).put("version", 50).toString()))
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

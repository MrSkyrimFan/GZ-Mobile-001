package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ProGroupFilterCodecTest {
    private val size = ProPixelSize(64, 64)
    private val groupId = id(10)
    private val effectId = id(30)
    private val maskId = id(21)

    @Test fun native136RetainsSoleInvertMaskResetAndHistoricalBytes() {
        val reset = document(null, secondEffect = false)
        val legacy = ProStore.encode(reset)
        assertEquals(63, JSONObject(legacy).getInt("version"))
        assertTrue(group(JSONObject(legacy)).has("groupEffect"))
        val authored = ProGroupMask(maskId, groupId, size,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(
                listOf(ProMaskPoint(.25f, .5f), ProMaskPoint(.75f, .5f)), .125f, 0,
                pressureSamples = listOf(255, 96), flowPercent = 40))),
            enabled = false, density = 173, inverted = true)
        val working = document(authored, secondEffect = false)
        val wire = ProStore.encode(working)
        val root = JSONObject(wire)
        assertEquals(136, root.getInt("version"))
        assertFalse(group(root).has("groupEffect"))
        assertEquals(maskId, filter(root).getString("id"))
        assertEquals(4, filter(root).getInt("version"))
        assertEquals(working, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        val saved = requireNotNull(ProStore.decodeProject(
            ProStore.encodeProject(working, reset).toString(Charsets.UTF_8)))
        assertEquals(working, saved.document)
        assertEquals(legacy, ProStore.encode(saved.resetDocument))
        val removal = requireNotNull(working.withGroupEffectMask(groupId, effectId, authored, null))
        assertEquals(legacy, ProStore.encode(removal))
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        for (version in 5..7) {
            val historical = assets.open("pro02-legacy/prostore-v$version.json").bufferedReader().use { it.readText() }
            assertEquals("Legacy v$version", historical, ProStore.encode(requireNotNull(ProStore.decode(historical))))
        }
    }

    @Test fun strictWireRejectsWrongOwnersVersionsUnsupportedFormsAndCollisions() {
        val wire = ProStore.encode(document(ProGroupMask(maskId, groupId, size,
            coverage = ProMaskCoverage(listOf(dab(40, 40, 0))))))
        fun rejects(label: String, change: (JSONObject) -> Unit) {
            val root = JSONObject(wire)
            change(root)
            assertNull(label, ProStore.decode(root.toString()))
        }
        rejects("Downgraded recipe") { it.put("version", 135) }
        rejects("Version requires an attachment") { effect(it).remove("groupFilterMask") }
        rejects("Foreign Group") { filter(it).put("group", id(99)) }
        rejects("Composition mask collision") { filter(it).put("id", id(20)) }
        rejects("Effect identity collision") { filter(it).put("id", effectId) }
        rejects("Layer identity collision") { filter(it).put("id", id(1)) }
        rejects("Wrong authoring artboard") { filter(it).getJSONObject("artboard").put("width", 32) }
        rejects("Spatial effect") { effect(it).put("kind", "GROUP_INSET_BEVEL") }
        rejects("Unknown effect field") { effect(it).put("source", "content://unrelated") }
        rejects("Unknown mask field") { filter(it).put("source", "content://unrelated") }
        rejects("Vector coverage is outside this wire") { filter(it).put("operations", JSONArray()) }
        rejects("Linked placement is outside this wire") {
            filter(it).put("placement", JSONObject().put("x", 0).put("y", 0).put("linked", true))
        }
        rejects("Per-stroke opacity is outside Group paint") {
            filter(it).getJSONArray("strokes").getJSONObject(0).put("strokeOpacity", 50)
        }
        rejects("Malformed stroke coordinate") {
            filter(it).getJSONArray("strokes").getJSONObject(0)
                .getJSONArray("points").getJSONArray(0).put(0, "0.5")
        }
        rejects("Second effect cannot borrow the same mask") {
            effect(it, 1).put("groupFilterMask", JSONObject(filter(it).toString()))
        }
        rejects("Pass-through cannot own this stack") { group(it).put("compositing", "PASS_THROUGH") }
        assertNull("Duplicate field is not accepted", ProStore.decode(
            wire.replace("\"groupFilterMask\":", "\"groupFilterMask\":{},\"groupFilterMask\":")))
    }

    @Test fun nativeBudgetCombinesCompositionAndEffectPaintBeforeTypedDecode() {
        val root = JSONObject(ProStore.encode(document(ProGroupMask(maskId, groupId, size))))
        val points = List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { ProMaskPoint(.5f, .5f) }
        val full = ProMaskCoverage(List(ProMaskCoverage.MAX_POINTS / points.size) {
            ProMaskStroke(points, .05f, 0)
        })
        group(root).getJSONObject("mask").put("strokes", ProMaskStrokeCodec.encode(full))
        filter(root).put("strokes", ProMaskStrokeCodec.encode(full))
        val exact = requireNotNull(ProStore.decode(root.toString()))
        assertEquals(ProMath.MAX_PAINTED_POINTS, ProMath.paintedPointCount(exact))
        val extra = ProGroupMask(id(22), groupId, size, coverage = ProMaskCoverage(listOf(dab(40, 40, 0))))
        effect(root, 1).put("groupFilterMask", ProGroupMaskCodec.encode(extra))
        assertNull("8193 shared points", ProStore.decode(root.toString()))
        effect(root, 1).remove("groupFilterMask")
        val overflow = filter(root).getJSONArray("strokes").getJSONObject(0).getJSONArray("points")
        overflow.put(JSONArray().put(.5).put(.5))
        assertNull("One stroke exceeds its own bound", ProStore.decode(root.toString()))
    }

    @Test fun croppedMaskUsesArtboardOriginAndKeepsGroupAlphaReopenAndPng() {
        val mask = ProGroupMask(maskId, groupId, size,
            coverage = ProMaskCoverage(listOf(dab(40, 40, 0))))
        val composition = ProGroupMask(id(20), groupId, size,
            coverage = ProMaskCoverage(listOf(dab(50, 50, 0))))
        val cropped = document(mask, secondEffect = false, composition = composition, opacity = .5f)
        val full = cropped.copy(layers = cropped.layers.map { it.copy(sourcePlacement = null) })
        // With native integer photo bounds the Group crop starts at (23,23), not (0,0).
        assertEquals(24f, ProMath.bounds(cropped.layers[0], 64, 64).left, 0f)
        val output = render(cropped)
        val reference = render(full)
        val preview = render(cropped, preview = true)
        val reopened = render(requireNotNull(ProStore.decode(ProStore.encode(cropped))))
        try {
            assertArrayEquals(pixels(reference), pixels(output))
            assertArrayEquals(pixels(output), pixels(preview))
            assertArrayEquals(pixels(output), pixels(reopened))
            assertRgba(Color.argb(128, 32, 64, 96), output.getPixel(40, 40))
            assertRgba(Color.argb(128, 223, 191, 159), output.getPixel(28, 28))
            assertEquals(Color.TRANSPARENT, output.getPixel(50, 50))
            assertEquals(Color.GREEN, output.getPixel(8, 8))
            val bytes = ByteArrayOutputStream().also { assertTrue(output.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
            val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try { assertArrayEquals(pixels(output), pixels(png)) } finally { png.recycle() }
        } finally {
            output.recycle()
            reference.recycle()
            preview.recycle()
            reopened.recycle()
        }
    }

    @Test fun maskedPointEffectRunsOnEitherSideOfAnExpandingEffect() {
        val mask = ProGroupMask(maskId, groupId, size,
            coverage = ProMaskCoverage(listOf(dab(40, 40, 0))))
        val base = document(mask, secondEffect = false)
        val tree = requireNotNull(base.layerTree)
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val invert = requireNotNull((tree.node(groupId) as ProLayerNode.Group).effectStack).effects.single()
        val shadow = ProEffectInstance(id(32), ProPixelEffect.NONE,
            amount = ProGroupShadow.amount(8), groupShadow = true)
        val before = base.copy(layerTree = requireNotNull(tree.groupEffectStack(groupId,
            ProEffectStack(owner, listOf(invert, shadow)))))
        val after = base.copy(layerTree = requireNotNull(tree.groupEffectStack(groupId,
            ProEffectStack(owner, listOf(shadow, invert)))))
        val a = render(before)
        val b = render(after)
        try {
            assertEquals(Color.rgb(32, 64, 96), a.getPixel(40, 40))
            assertEquals(a.getPixel(40, 40), b.getPixel(40, 40))
            assertEquals(Color.rgb(223, 191, 159), a.getPixel(28, 28))
            assertEquals(a.getPixel(28, 28), b.getPixel(28, 28))
            assertEquals("Shadow created after Invert stays black", Color.BLACK, a.getPixel(60, 44))
            assertEquals("Later Invert filters the shadow", Color.WHITE, b.getPixel(60, 44))
            val beforePixels = pixels(a)
            val afterPixels = pixels(b)
            for (index in beforePixels.indices) {
                assertEquals(beforePixels[index] ushr 24, afterPixels[index] ushr 24)
            }
        } finally { a.recycle(); b.recycle() }
    }

    @Test fun native141ScopesOpacityAndRejectsForeignOrLegacyOwners() {
        val reduced = ProMaskStroke(listOf(ProMaskPoint(.625f, .625f)), .05f, 128,
            opacityPercent = 50, flowPercent = 40)
        val mask = ProGroupMask(maskId, groupId, size,
            coverage = ProMaskCoverage(listOf(reduced)), effectId = effectId)
        val working = document(mask)
        val wire = ProStore.encode(working)
        val root = JSONObject(wire)
        assertEquals(141, root.getInt("version"))
        assertEquals(10, filter(root).getInt("version"))
        assertEquals(effectId, filter(root).getString("effect"))
        val stroke = filter(root).getJSONArray("strokes").getJSONObject(0)
        assertEquals(50, stroke.getInt("strokeOpacity"))
        assertEquals(40, stroke.getInt("strokeFlow"))
        assertEquals(128, stroke.getInt("target"))
        assertEquals(working, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        val reset = document(null, secondEffect = false)
        val resetWire = ProStore.encode(reset)
        val saved = requireNotNull(ProStore.decodeProject(
            ProStore.encodeProject(working, reset).toString(Charsets.UTF_8)))
        assertEquals(working, saved.document)
        assertEquals(resetWire, ProStore.encode(saved.resetDocument))
        assertEquals(63, JSONObject(resetWire).getInt("version"))

        fun rejects(label: String, change: (JSONObject) -> Unit) {
            val damaged = JSONObject(wire)
            change(damaged)
            assertNull(label, ProStore.decode(damaged.toString()))
        }
        rejects("Older document cannot claim effect opacity") { it.put("version", 140) }
        rejects("Older inner mask cannot claim effect opacity") { filter(it).put("version", 4) }
        rejects("Effect scope cannot disappear") { filter(it).remove("effect") }
        rejects("Foreign effect owner") { filter(it).put("effect", id(31)) }
        rejects("Foreign Group owner") { filter(it).put("group", id(99)) }
        rejects("Null owner") { filter(it).put("effect", JSONObject.NULL) }
        rejects("Group id is not an effect owner") { filter(it).put("effect", groupId) }
        rejects("Wrong artboard") { filter(it).getJSONObject("artboard").put("width", 32) }
        rejects("Whole-Group coverage cannot acquire effect scope") {
            group(it).put("mask", JSONObject(filter(it).toString()).put("id", id(20)))
        }
        rejects("Removing marker does not enable reduced whole-Group paint") {
            group(it).getJSONObject("mask").put("strokes",
                JSONArray(filter(it).getJSONArray("strokes").toString()))
        }
        rejects("Nonintegral opacity") {
            filter(it).getJSONArray("strokes").getJSONObject(0).put("strokeOpacity", 49.5)
        }
        rejects("Explicit full opacity is noncanonical") {
            filter(it).getJSONArray("strokes").getJSONObject(0).put("strokeOpacity", 100)
        }
        rejects("Zero opacity is outside the brush contract") {
            filter(it).getJSONArray("strokes").getJSONObject(0).put("strokeOpacity", 0)
        }
        rejects("Version requires an effect-scoped record") {
            filter(it).remove("effect")
            filter(it).put("version", 4)
            filter(it).getJSONArray("strokes").getJSONObject(0).remove("strokeOpacity")
        }
        rejects("Effect ownership cannot be borrowed by another instance") {
            effect(it, 1).put("groupFilterMask", JSONObject(filter(it).toString()).put("id", id(22)))
        }
        val flowPath = listOf(ProMaskPoint(0f, .5f), ProMaskPoint(1f, .5f))
        val excessive = ProMaskStroke(flowPath, 1f / 8192, 0, opacityPercent = 50, flowPercent = 50)
        rejects("Single-stroke dab bound remains") {
            filter(it).put("strokes", ProMaskStrokeCodec.encode(ProMaskCoverage(listOf(excessive)),
                allowOpacity = true, allowFlow = true))
        }
        val flow = ProMaskStroke(flowPath, 1f / 1024, 0, opacityPercent = 50, flowPercent = 50)
        val bounded = JSONObject(wire)
        filter(bounded).put("strokes", ProMaskStrokeCodec.encode(ProMaskCoverage(List(15) { flow }),
            allowOpacity = true, allowFlow = true))
        assertNotNull("30750 document dabs remain within budget", ProStore.decode(bounded.toString()))
        rejects("32800 document dabs exceed the retained budget") {
            filter(it).put("strokes", ProMaskStrokeCodec.encode(ProMaskCoverage(List(16) { flow }),
                allowOpacity = true, allowFlow = true))
        }
        val encoded = ProGroupMaskCodec.encode(mask, expectedEffectId = effectId)
        assertEquals(mask, ProGroupMaskCodec.decode(encoded, expectedGroupId = groupId,
            allowFlow = true, allowEffectOpacity = true, expectedEffectId = effectId))
        assertThrows(IllegalArgumentException::class.java) { ProGroupMaskCodec.encode(mask) }
        assertThrows(IllegalArgumentException::class.java) {
            ProGroupMaskCodec.encode(mask, expectedEffectId = id(31))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProGroupMaskCodec.decode(encoded, expectedGroupId = groupId, allowFlow = true)
        }

        // Existing full-opacity effect masks keep their historical v136 / inner-v1 bytes.
        val legacy = document(ProGroupMask(maskId, groupId, size,
            coverage = ProMaskCoverage(listOf(dab(40, 40, 0)))))
        val legacyWire = ProStore.encode(legacy)
        assertEquals(136, JSONObject(legacyWire).getInt("version"))
        assertEquals(1, filter(JSONObject(legacyWire)).getInt("version"))
        assertEquals(legacyWire, ProStore.encode(requireNotNull(ProStore.decode(legacyWire))))
    }

    @Test fun intermediateEffectOpacityKeepsPreviewReopenAndDecodedPixels() {
        val authored = ProGroupMask(maskId, groupId, size,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(
                listOf(ProMaskPoint(40.5f / 64, 40.5f / 64)), 3f / 64, 0, opacityPercent = 50))),
            effectId = effectId)
        val composition = ProGroupMask(id(20), groupId, size,
            coverage = ProMaskCoverage(listOf(dab(50, 50, 0))))
        val document = document(authored, composition = composition, opacity = .5f)
        val output = render(document)
        val preview = render(document, preview = true)
        val restored = requireNotNull(ProStore.decode(ProStore.encode(document)))
        val reopened = render(restored)
        try {
            assertEquals(document, restored)
            assertArrayEquals(pixels(output), pixels(preview))
            assertArrayEquals(pixels(output), pixels(reopened))
            // Invert at coverage128 mixes (32,64,96) with (223,191,159) into (128,128,128).
            // The independent Group opacity then gives alpha128; its composition hole stays transparent.
            assertRgba(Color.argb(128, 128, 128, 128), output.getPixel(40, 40))
            assertRgba(Color.argb(128, 223, 191, 159), output.getPixel(28, 28))
            assertEquals(Color.TRANSPARENT, output.getPixel(50, 50))
            assertEquals(Color.GREEN, output.getPixel(8, 8))
            val encoded = ByteArrayOutputStream().also {
                assertTrue(output.compress(Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray()
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(encoded, 0, encoded.size))
            try { assertArrayEquals(pixels(output), pixels(decoded)) } finally { decoded.recycle() }
        } finally { output.recycle(); preview.recycle(); reopened.recycle() }
    }

    private fun document(
        mask: ProGroupMask?, secondEffect: Boolean = true,
        composition: ProGroupMask = ProGroupMask(id(20), groupId, size), opacity: Float = 1f
    ): ProDocument {
        val photoSize = ProPixelSize(16, 16)
        val photo = ProLayer("content://fixture/filter/photo", layerId = id(1), sourceSize = photoSize,
            x = .625f, y = .625f, scale = .5f,
            sourcePlacement = ProSourcePlacement("group-filter-photo", .625f, .625f, .5f))
        val sibling = ProLayer("content://fixture/filter/sibling", layerId = id(2), sourceSize = photoSize,
            x = .125f, y = .125f, scale = .125f,
            sourcePlacement = ProSourcePlacement("group-filter-sibling", .125f, .125f, .125f))
        val invert = ProEffectInstance(effectId, ProPixelEffect.INVERT, maskId = mask?.id, groupMask = mask)
        val effects = if (secondEffect) listOf(invert,
            ProEffectInstance(id(31), ProPixelEffect.THRESHOLD, amount = .75f, enabled = false)) else listOf(invert)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), effects)
        val node = ProLayerNode.Group(groupId, "Filter group", listOf(ProLayerNode.Layer(id(1))),
            mask = composition, opacity = opacity, effectStack = stack)
        return ProDocument(listOf(photo, sibling), background = ProBackground.TRANSPARENT, canvasSize = size,
            layerTree = ProLayerTree(listOf(node, ProLayerNode.Layer(id(2)))))
    }

    private fun render(document: ProDocument, preview: Boolean = false) =
        ProRaster.renderWithLoader(document, 64, 64, preview) { layer, _, _ ->
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
                eraseColor(if (layer.layerId == id(1)) Color.rgb(32, 64, 96) else Color.GREEN)
            }
        }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun assertRgba(expected: Int, actual: Int) {
        for (shift in listOf(24, 16, 8, 0)) {
            assertTrue("Channel $shift expected ${expected ushr shift and 255}, got ${actual ushr shift and 255}",
                abs((expected ushr shift and 255) - (actual ushr shift and 255)) <= if (shift == 24) 1 else 3)
        }
    }

    private fun group(root: JSONObject) = root.getJSONArray("layerTree").getJSONObject(0)
    private fun effect(root: JSONObject, index: Int = 0) =
        group(root).getJSONObject("groupEffectStack").getJSONArray("instances").getJSONObject(index)
    private fun filter(root: JSONObject) = effect(root).getJSONObject("groupFilterMask")
    private fun dab(x: Int, y: Int, value: Int) =
        ProMaskStroke(listOf(ProMaskPoint((x + .5f) / 64, (y + .5f) / 64)), 3f / 64, value)
    private fun id(value: Int) = "13600000-0000-4000-8000-" + value.toString().padStart(12, '0')
}

package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class ProBevelMaskCodecTest {
    private val size = ProPixelSize(64, 64)
    private val groupId = id(10)
    private val effectId = id(30)

    @Test fun native139PreservesBevelMasksAndRejectsOlderWires() {
        val fixed = ProGroupMask(id(21), groupId, size, coverage = ProMaskCoverage(listOf(
            ProMaskStroke(listOf(ProMaskPoint(.25f, .5f), ProMaskPoint(.75f, .5f)), .05f, 128,
                pressureSamples = listOf(255, 96), flowPercent = 40))))
        val placed = fixed.copy(placement = ProGroupMaskPlacement(x = .125, y = -.125, linked = true,
            scalePercent = 75, rotationHundredths = 900))
        val selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(.25, .25, .75, .75))),
            ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 3))
        val selected = placed.copy(selection = selection)
        val reset = document(null)
        val resetBytes = ProStore.encode(reset)
        for ((oldVersion, mask) in listOf(136 to fixed, 137 to placed, 138 to selected)) {
            // Each downgrade has an independently valid old wire and the matching mask subform.
            val oldBytes = ProStore.encode(document(mask, bevel = false))
            assertEquals(oldVersion, JSONObject(oldBytes).getInt("version"))
            assertEquals(oldBytes, ProStore.encode(requireNotNull(ProStore.decode(oldBytes))))
            val forged = JSONObject(oldBytes)
            effect(forged).put("kind", "GROUP_INSET_BEVEL")
            assertNull("v$oldVersion cannot acquire Group bevel coverage", ProStore.decode(forged.toString()))

            val authored = mask.copy(enabled = false, density = 173, inverted = true)
            val channel = ProSavedSelectionChannel(id(50), "Independent saved base", selection)
            val working = document(authored).copy(savedSelections = ProSavedSelections(listOf(channel)))
            val wire = ProStore.encode(working)
            val root = JSONObject(wire)
            assertEquals(139, root.getInt("version"))
            assertEquals("GROUP_INSET_BEVEL", effect(root).getString("kind"))
            assertEquals(authored.id, filter(root).getString("id"))
            assertEquals(working, ProStore.decode(wire))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            val project = requireNotNull(ProStore.decodeProject(
                ProStore.encodeProject(working, reset).toString(Charsets.UTF_8)))
            assertEquals(working, project.document)
            assertEquals(resetBytes, ProStore.encode(project.resetDocument))
            assertEquals(working.savedSelections, project.document.savedSelections)
            val removed = requireNotNull(working.withGroupEffectMask(groupId, effectId, authored, null))
            assertEquals(resetBytes, ProStore.encode(removed.copy(savedSelections = ProSavedSelections())))
            assertEquals(oldBytes, ProStore.encode(requireNotNull(ProStore.decode(oldBytes))))
        }

        val base = document(fixed)
        val stack = group(base).effectStack!!
        for (changed in listOf(stack.effects[0].copy(enabled = false),
            stack.effects[0].copy(strength = 0),
            stack.effects[0].copy(groupMask = fixed.copy(enabled = false)))) {
            val next = base.withLayerTree(requireNotNull(base.layerTree!!.groupEffectStack(
                groupId, requireNotNull(stack.replace(changed)))))
            val wire = ProStore.encode(next)
            assertEquals("Disabled/zero contribution still retains its authored mask", 139,
                JSONObject(wire).getInt("version"))
            assertEquals(next, ProStore.decode(wire))
        }
        val capture = ProEffectActions.capture(base, groupId)
        assertTrue("An owned mask cannot become a portable saved action", capture is ProActionCapture.Declined)
        assertEquals("Bevel mask has a spatial or masked effect that cannot be replaced by a saved action.",
            (capture as ProActionCapture.Declined).message)

        val wire = ProStore.encode(base)
        fun rejects(label: String, change: (JSONObject) -> Unit) {
            val root = JSONObject(wire)
            change(root)
            assertNull(label, ProStore.decode(root.toString()))
        }
        rejects("Unknown future native format") { it.put("version", 140) }
        rejects("139 requires a masked bevel") { effect(it).remove("groupFilterMask") }
        rejects("A pointwise mask cannot claim 139") { effect(it).put("kind", "INVERT") }
        rejects("Shadow still expands alpha and cannot own this mask") {
            effect(it).put("kind", "GROUP_SHADOW")
                .put("amountBits", ProGroupShadow.amount(ProGroupShadow.DEFAULT_DISTANCE).toBits())
        }
        rejects("Outer stroke still expands alpha and cannot own this mask") {
            effect(it).put("kind", "GROUP_OUTER_STROKE").put("strokeColor", "BLACK")
                .put("amountBits", ProGroupStroke.amount(ProGroupStroke.DEFAULT_WIDTH).toBits())
        }
        rejects("Photo source attachment is not a Group mask") {
            effect(it).put("kind", "INSET_BEVEL").put("source", "content://unrelated")
        }
        rejects("Foreign Group") { filter(it).put("group", id(99)) }
        rejects("Wrong native artboard") { filter(it).getJSONObject("artboard").put("width", 32) }
        rejects("Composition mask identity collision") { filter(it).put("id", id(20)) }
        rejects("Effect identity collision") { filter(it).put("id", effectId) }
        rejects("Layer identity collision") { filter(it).put("id", id(1)) }
        rejects("Second effect cannot borrow a bevel mask") {
            effect(it, 1).put("groupFilterMask", JSONObject(filter(it).toString()))
        }
        rejects("Imported alpha remains outside editable effect masks") {
            filter(it).put("pixelBase", JSONObject())
        }
        rejects("Canvas-extent attachment remains outside editable effect masks") {
            filter(it).put("placement", JSONObject().put("x", 0).put("y", 0).put("linked", false)
                .put("canvasExtent", JSONObject().put("referenceWidth", 32).put("referenceHeight", 32)
                    .put("canvasWidth", 64).put("canvasHeight", 64)))
        }
        rejects("Pass through cannot own Group effects") { group(it).put("compositing", "PASS_THROUGH") }
        assertNull("Duplicate mask field is not accepted", ProStore.decode(
            wire.replace("\"groupFilterMask\":", "\"groupFilterMask\":{},\"groupFilterMask\":")))

        val points = List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { ProMaskPoint(.5f, .5f) }
        val full = ProMaskCoverage(List(ProMaskCoverage.MAX_POINTS / points.size) {
            ProMaskStroke(points, .05f, 0)
        })
        val budget = JSONObject(wire)
        group(budget).getJSONObject("mask").put("strokes", ProMaskStrokeCodec.encode(full))
        effect(budget, 0).put("groupFilterMask", ProGroupMaskCodec.encode(fixed.copy(coverage = full)))
        val atLimit = requireNotNull(ProStore.decode(budget.toString()))
        assertEquals(ProMath.MAX_PAINTED_POINTS, ProMath.paintedPointCount(atLimit))
        effect(budget, 1).put("groupFilterMask", ProGroupMaskCodec.encode(
            fixed.copy(id = id(22), coverage = ProMaskCoverage(listOf(
                ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .05f, 0))))))
        assertNull("Bevel coverage shares the 8192-point document bound", ProStore.decode(budget.toString()))

        val emptyReset = JSONObject(wire).put("resetDocument", JSONObject()
            .put("empty", true).put("version", 139))
        assertNull("Malformed native139 reset cannot become an empty fallback",
            ProStore.decodeProject(emptyReset.toString()))
        val unsupportedReset = JSONObject(ProStore.encode(document(fixed, bevel = false))).put("version", 139)
        assertNull("An invalid native139 reset cannot silently fall back to the current document",
            ProStore.decodeProject(JSONObject(wire).put("resetDocument", unsupportedReset).toString()))
    }

    @Test fun partialBevelMaskPreservesAlphaOrderAndHaloTiles() {
        val artboard = ProPixelSize(530, 66)
        val source = IntArray(artboard.width * artboard.height)
        source[31 * artboard.width + 511] = Color.argb(170, 66, 66, 66)
        source[32 * artboard.width + 512] = Color.rgb(66, 66, 66)
        source[33 * artboard.width + 513] = Color.rgb(66, 66, 66)
        val photo = ProImageGeometry.recordImport(ProLayer("content://fixture/bevel-mask/halo",
            layerId = id(1)), artboard, placementId = "bevel-mask-halo")
        val mask = ProGroupMask(id(21), groupId, artboard, inverted = true, density = 127)
        val invert = ProEffectInstance(id(31), ProPixelEffect.INVERT)
        val bevel = ProEffectInstance(effectId, ProPixelEffect.NONE, amount = 1f, strength = 128,
            groupInsetBevel = true, brightnessRange = ProEffectBrightnessRange(221, 240, 64),
            maskId = mask.id, groupMask = mask)
        fun document(effects: List<ProEffectInstance>): ProDocument {
            val group = ProLayerNode.Group(groupId, "Halo", listOf(ProLayerNode.Layer(id(1))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), effects))
            return ProDocument(listOf(photo), canvasSize = artboard, background = ProBackground.TRANSPARENT,
                layerTree = ProLayerTree(listOf(group)))
        }
        val expected = IntArray(source.size)
        // Independent integer oracle: coverage128 * strength128 * incoming range128 -> weight8224/65025.
        // Radius1 probes across x512/y32 give full bevel grays212,197,123; blending yields192,190,181.
        expected[31 * artboard.width + 511] = Color.argb(170, 192, 192, 192)
        expected[32 * artboard.width + 512] = Color.rgb(190, 190, 190)
        expected[33 * artboard.width + 513] = Color.rgb(181, 181, 181)
        val reordered = IntArray(source.size)
        // Before Invert, gray66 lies outside the selected incoming range; no bevel contribution remains.
        reordered[31 * artboard.width + 511] = Color.argb(170, 189, 189, 189)
        reordered[32 * artboard.width + 512] = Color.rgb(189, 189, 189)
        reordered[33 * artboard.width + 513] = Color.rgb(189, 189, 189)
        val working = document(listOf(invert, bevel))
        for ((candidate, oracle) in listOf(working to expected, document(listOf(bevel, invert)) to reordered)) {
            val decoded = requireNotNull(ProStore.decode(ProStore.encode(candidate)))
            assertEquals(candidate, decoded)
            for (preview in listOf(false, true)) {
                val rendered = ProRaster.renderWithLoader(decoded, artboard.width, artboard.height, preview) { _, _, _ ->
                    Bitmap.createBitmap(artboard.width, artboard.height, Bitmap.Config.ARGB_8888).apply {
                        setPixels(source, 0, artboard.width, 0, 0, artboard.width, artboard.height)
                    }
                }
                try {
                    assertEquals(artboard.width, rendered.width)
                    assertEquals(artboard.height, rendered.height)
                    val actual = pixels(rendered)
                    assertArrayEquals("Independent order/range/mask oracle, preview=$preview", oracle, actual)
                    for (index in source.indices) assertEquals("Unexpanded alpha at $index",
                        source[index] ushr 24, actual[index] ushr 24)
                    val png = ByteArrayOutputStream()
                    assertTrue(rendered.compress(Bitmap.CompressFormat.PNG, 100, png))
                    val encoded = png.toByteArray()
                    val reopened = requireNotNull(BitmapFactory.decodeByteArray(encoded, 0, encoded.size))
                    try { assertArrayEquals("Decoded PNG keeps exact premultiplication-safe values", oracle, pixels(reopened)) }
                    finally { reopened.recycle() }
                } finally { rendered.recycle() }
            }
        }
    }

    private fun document(mask: ProGroupMask?, bevel: Boolean = true): ProDocument {
        val photo = ProImageGeometry.recordImport(ProLayer("content://fixture/bevel-mask/photo",
            layerId = id(1)), size, placementId = "bevel-mask-photo")
        val first = ProEffectInstance(effectId, if (bevel) ProPixelEffect.NONE else ProPixelEffect.INVERT,
            groupInsetBevel = bevel, maskId = mask?.id, groupMask = mask)
        val second = ProEffectInstance(id(31), ProPixelEffect.INVERT, enabled = false)
        val composition = ProGroupMask(id(20), groupId, size, selection =
            ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, 0.0, 1.0, .75)))))
        val group = ProLayerNode.Group(groupId, "Bevel mask", listOf(ProLayerNode.Layer(id(1))),
            mask = composition, effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId),
                listOf(first, second)))
        return ProDocument(listOf(photo), canvasSize = size, background = ProBackground.TRANSPARENT,
            layerTree = ProLayerTree(listOf(group)))
    }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }
    private fun group(document: ProDocument) = document.layerTree!!.node(groupId) as ProLayerNode.Group
    private fun group(root: JSONObject) = root.getJSONArray("layerTree").getJSONObject(0)
    private fun effect(root: JSONObject, index: Int = 0) =
        group(root).getJSONObject("groupEffectStack").getJSONArray("instances").getJSONObject(index)
    private fun filter(root: JSONObject) = effect(root).getJSONObject("groupFilterMask")
    private fun id(n: Int) = "13900000-0000-4000-8000-" + n.toString().padStart(12, '0')
}

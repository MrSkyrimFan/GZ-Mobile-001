package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProEffectStackIntegrationTest {
    private val source = 0x808c8c8c.toInt()

    @Test
    fun imageEffectsUseTheirOrderAcrossTileSeamsAndPreserveSourceAlpha() {
        val size = ProPixelSize(513, 35)
        val image = image(size)
        val invert = ProEffectInstance(id(11), ProPixelEffect.INVERT)
        val threshold = ProEffectInstance(id(12), ProPixelEffect.THRESHOLD, .75f)
        val stack = ProEffectStack(checkNotNull(image.effectOwner()), listOf(invert, threshold))
        val document = ProDocument(listOf(image.copy(effectStack = stack)), background = ProBackground.TRANSPARENT,
            canvasSize = size)
        val exact = checkNotNull(ProStore.decode(ProStore.encode(document)))
        val black = render(exact, size)
        val reorder = checkNotNull(stack.moveBefore(threshold.id, invert.id))
        val white = render(exact.copy(layers = listOf(image.copy(effectStack = reorder))), size)

        // Both seams of the 512-column by 32-row image processing tiles.
        for ((x, y) in listOf(5 to 3, 511 to 31, 512 to 31, 511 to 32, 512 to 32, 512 to 34)) {
            assertEquals("black at ($x, $y)", 0x80000000.toInt(), black[y * size.width + x])
            assertEquals("white at ($x, $y)", 0x80ffffff.toInt(), white[y * size.width + x])
        }
        assertTrue(black.all { it == 0x80000000.toInt() })
        assertTrue(white.all { it == 0x80ffffff.toInt() })
    }

    @Test
    fun adjustmentStackUsesBackdropAndExistingMaskWhileKeepingAlphaAndLegacyOutput() {
        val size = ProPixelSize(16, 16)
        val image = image(size)
        val adjustment = ProLayer("", name = "Adjustment", kind = ProLayerKind.ADJUSTMENT, layerId = id(2),
            mask = ProSelection(ProSelectionKind.RECTANGLE, width = .5f, height = .5f))
        val invert = ProEffectInstance(id(11), ProPixelEffect.INVERT)
        val threshold = ProEffectInstance(id(12), ProPixelEffect.THRESHOLD, .75f)
        val stack = ProEffectStack(checkNotNull(adjustment.effectOwner()), listOf(invert, threshold))
        val baseline = ProDocument(listOf(image, adjustment), background = ProBackground.TRANSPARENT)
        val black = render(baseline.copy(layers = listOf(image, adjustment.copy(effectStack = stack))), size)
        val whiteStack = checkNotNull(stack.moveBefore(threshold.id, invert.id))
        val white = render(baseline.copy(layers = listOf(image, adjustment.copy(effectStack = whiteStack))), size)
        val original = render(baseline, size)
        val center = 8 * size.width + 8
        assertEquals(0x80000000.toInt(), black[center])
        assertEquals(0x80ffffff.toInt(), white[center])
        for (index in listOf(0, size.width - 1, original.size - 1)) {
            assertEquals(original[index], black[index])
            assertEquals(original[index], white[index])
        }
        assertTrue(black.all { Color.alpha(it) == 128 })
        assertTrue(white.all { Color.alpha(it) == 128 })

        val old = adjustment.copy(effect = ProPixelEffect.THRESHOLD, effectAmount = .5f)
        val legacy = baseline.copy(layers = listOf(image, old))
        val wire = ProStore.encode(legacy)
        assertEquals(8, JSONObject(wire).getInt("version"))
        assertFalse(wire.contains("\"effectStack\":"))
        val reopenedLegacy = checkNotNull(ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(reopenedLegacy))
        val disabled = ProEffectStack(stack.owner, listOf(invert.copy(enabled = false), threshold.copy(strength = 0)))
        val same = legacy.copy(layers = listOf(image, old.copy(effectStack = disabled)))
        assertArrayEquals(render(reopenedLegacy, size), render(same, size))

        val legacyThenInvert = legacy.copy(layers = listOf(image,
            old.copy(effectStack = ProEffectStack(stack.owner, listOf(invert)))))
        assertEquals(0x80000000.toInt(), render(legacyThenInvert, size)[center])
    }

    @Test
    fun actualNamedReopenKeepsEffectOrderIdsAndExactSubjectV14Baseline() {
        val size = ProPixelSize(8, 8)
        val original = image(size)
        val sourceRef = ProMaskSourceRef("a".repeat(64), 412, size)
        val basis = ProSubjectBasis(checkNotNull(original.layerId), checkNotNull(original.nativePlacementId), sourceRef)
        val matte = ProSubjectMatte(
            ProSubjectMask.restore(basis, size, ByteArray(64) { index ->
                if (index % 8 < 4) 0 else 255.toByte()
            }),
            ProSubjectGuidance(basis, listOf(
                ProSubjectHint(id(21), ProSubjectHintKind.KEEP, listOf(ProMaskPoint(.8f, .5f)), .03f),
                ProSubjectHint(id(22), ProSubjectHintKind.REMOVE, listOf(ProMaskPoint(.2f, .5f)), .03f)
            ), ProSubjectSettings(244, 5))
        )
        val image = original.copy(paintedMask = ProPaintedMask(id(23), basis.layerId, basis.placementId,
            sourceRef, subject = matte))
        val adjustment = ProLayer("", name = "Adjustment", kind = ProLayerKind.ADJUSTMENT, layerId = id(2))
        val baseline = ProDocument(listOf(image, adjustment), background = ProBackground.TRANSPARENT, canvasSize = size)
        assertEquals(14, JSONObject(ProStore.encode(baseline)).getInt("version"))
        val imageStack = ProEffectStack(checkNotNull(image.effectOwner()), listOf(
            ProEffectInstance(id(31), ProPixelEffect.THRESHOLD, .75f),
            ProEffectInstance(id(32), ProPixelEffect.INVERT, -0f)
        ))
        val adjustmentStack = ProEffectStack(checkNotNull(adjustment.effectOwner()), listOf(
            ProEffectInstance(id(33), ProPixelEffect.INVERT),
            ProEffectInstance(id(34), ProPixelEffect.THRESHOLD, .75f)
        ))
        val document = baseline.copy(layers = listOf(image.copy(effectStack = imageStack),
            adjustment.copy(effectStack = adjustmentStack)))
        val wire = ProStore.encode(document)
        assertEquals(15, JSONObject(wire).getInt("version"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "Effect tuple " + UUID.randomUUID().toString().take(10)
        try {
            assertTrue(ProStore.save(context, name, document, baseline))
            val reopened = checkNotNull(ProStore.loadProject(context, name))
            assertEquals(document, reopened.document)
            assertEquals(baseline, reopened.resetDocument)
            assertEquals(wire, ProStore.encode(reopened.document))
            val effects = checkNotNull(reopened.document.layers.first().effectStack).effects
            assertEquals(listOf(id(31), id(32)), effects.map { it.id })
            assertEquals((-0f).toBits(), effects[1].amount.toBits())
            val pixels = render(reopened.document, size)
            assertEquals(0, pixels[0])
            assertEquals(0x80000000.toInt(), pixels[7])
            assertEquals(0, pixels[7 * 8])
            assertEquals(0x80000000.toInt(), pixels[63])
            assertNotEquals(render(reopened.resetDocument, size)[7], pixels[7])
        } finally { ProStore.delete(context, name) }
    }

    @Test
    fun invalidOwnerMaskDuplicateSettingsAndOrphanVersionsAreRefused() {
        val image = image(ProPixelSize(8, 8))
        val owner = checkNotNull(image.effectOwner())
        val instance = ProEffectInstance(id(11), ProPixelEffect.INVERT)
        val stack = ProEffectStack(owner, listOf(instance))
        val valid = ProDocument(listOf(image.copy(effectStack = stack)))
        fun malformed(change: (JSONObject, JSONObject, JSONObject) -> Unit) {
            val raw = JSONObject(ProStore.encode(valid))
            val layer = raw.getJSONArray("layers").getJSONObject(0)
            val effect = layer.getJSONObject("effectStack")
            change(raw, layer, effect)
            assertNull(ProStore.decode(raw.toString()))
        }
        malformed { _, _, effect -> effect.put("owner", id(4)) }
        malformed { _, _, effect -> effect.put("scope", "ADJUSTMENT_LAYER") }
        malformed { _, _, effect -> effect.put("version", 2) }
        malformed { _, layer, _ -> layer.put("kind", "SHAPE") }
        malformed { _, _, effect -> instances(effect).getJSONObject(0).put("maskId", id(5)) }
        malformed { _, _, effect -> instances(effect).getJSONObject(0).put("kind", "NONE") }
        malformed { _, _, effect -> instances(effect).getJSONObject(0).put("strength", 32.5) }
        malformed { _, _, effect -> instances(effect).getJSONObject(0).put("amountBits", Float.NaN.toBits()) }
        malformed { _, _, effect -> instances(effect).getJSONObject(0).put("enabled", "true") }
        malformed { _, _, effect -> instances(effect).put(instances(effect).getJSONObject(0)) }
        malformed { _, layer, _ -> layer.remove("effectStack") }
        malformed { raw, _, _ -> raw.put("version", 14) }
        val unbound = image.copy(effectStack = ProEffectStack(owner, listOf(instance.copy(maskId = id(5)))))
        assertFalse(ProMath.valid(valid.copy(layers = listOf(unbound))))

        val identified = valid.layers.single().withNewLayerId()
        val copied = ProImageGeometry.recordImport(identified, checkNotNull(image.sourceSize),
            placement = image.sourcePlacement)
        val copiedStack = checkNotNull(copied.effectStack)
        assertNotEquals(owner, copiedStack.owner)
        assertNotEquals(instance.id, copiedStack.effects.single().id)
        assertEquals(instance, copiedStack.effects.single().copy(id = instance.id))
        assertTrue(ProMath.valid(ProDocument(valid.layers + copied)))
        val impostor = copied.copy(effectStack = ProEffectStack(copiedStack.owner, listOf(instance)))
        assertFalse(ProMath.valid(ProDocument(valid.layers + impostor)))
    }

    @Test
    fun wholeDocumentReservesSixtyFourEffectSlotsAndRejectsRawOverflowBeforeReopen() {
        val size = ProPixelSize(8, 8)
        val layers = (1..5).map { index ->
            val layer = image(size, index)
            layer.copy(effectStack = ProEffectStack(checkNotNull(layer.effectOwner()),
                List(16) { effect ->
                    ProEffectInstance(id(100 + index * 16 + effect), ProPixelEffect.INVERT, enabled = false)
                }))
        }
        val max = ProDocument(layers.take(4))
        val raw = JSONObject(ProStore.encode(max))
        assertEquals(max, ProStore.decode(raw.toString()))
        val extra = JSONObject(ProStore.encode(ProDocument(listOf(layers.last()))))
        raw.getJSONArray("layers").put(extra.getJSONArray("layers").getJSONObject(0))
        assertFalse(ProMath.valid(ProDocument(layers)))
        assertNull(ProStore.decode(raw.toString()))
    }

    private fun image(size: ProPixelSize, number: Int = 1): ProLayer =
        ProLayer("content://effect-wire/$number", name = "Photo $number", aspect = size.aspect,
            sourceSize = size, layerId = id(number),
            sourcePlacement = ProSourcePlacement("placement-$number", .5f, .5f, 1f))

    private fun render(document: ProDocument, size: ProPixelSize): IntArray {
        val bitmap = ProRaster.renderWithLoader(document, size.width, size.height, false) { _, _, _ ->
            Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply { eraseColor(source) }
        }
        return try {
            IntArray(size.pixelCount.toInt()).also {
                bitmap.getPixels(it, 0, size.width, 0, 0, size.width, size.height)
            }
        } finally { bitmap.recycle() }
    }

    private fun instances(effect: JSONObject) = effect.getJSONArray("instances")

    private fun id(value: Int): String = "50000000-0000-4000-8000-" + value.toString().padStart(12, '0')
}

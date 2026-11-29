package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProSubjectMatteTest {
    private val size = ProPixelSize(8, 8)

    @Test
    fun subjectBaseWithZeroStrokesRendersAndInspectsBeforeEditableRevealAndConceal() {
        val samples = ByteArray(64) { index ->
            when (index % 8) {
                in 0..2 -> 0
                in 3..4 -> 128.toByte()
                else -> 255.toByte()
            }
        }
        val photo = photo(1, size, samples)
        val initial = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
        val reopened = checkNotNull(ProStore.decode(ProStore.encode(initial)))
        val restored = checkNotNull(reopened.layers.single().paintedMask)
        assertTrue(restored.coverage.strokes.isEmpty())
        assertArrayEquals(samples, checkNotNull(restored.subject).mask.copySamples())

        val original = render(reopened)
        try {
            assertEquals(0, Color.alpha(original.getPixel(1, 4)))
            assertEquals(64, Color.alpha(original.getPixel(3, 4)))
            assertEquals(128, Color.alpha(original.getPixel(7, 4)))
        } finally { original.recycle() }

        val projection = ProPaintedMaskProjection(reopened.layers.single(), 8, 8)
        val inspection = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(inspection)
            canvas.drawColor(Color.BLACK)
            ProPaintedMaskRaster.inspect(canvas, projection, restored, overlay = false, cancel = null)
            assertEquals(Color.BLACK, inspection.getPixel(1, 4))
            assertEquals(0xff808080.toInt(), inspection.getPixel(3, 4))
            assertEquals(Color.WHITE, inspection.getPixel(7, 4))
        } finally { inspection.recycle() }

        val strokes = ProMaskCoverage(listOf(
            ProMaskStroke(listOf(point(1, 4)), .08f, 255),
            ProMaskStroke(listOf(point(6, 4)), .08f, 0)
        ))
        val revised = reopened.copy(layers = listOf(photo.copy(paintedMask = restored.copy(coverage = strokes))))
        val afterReopen = checkNotNull(ProStore.decode(ProStore.encode(revised)))
        val result = render(afterReopen)
        try {
            assertEquals(128, Color.alpha(result.getPixel(1, 4)))
            assertEquals(0, Color.alpha(result.getPixel(1, 3)))
            assertEquals(64, Color.alpha(result.getPixel(3, 4)))
            assertEquals(0, Color.alpha(result.getPixel(6, 4)))
            assertEquals(128, Color.alpha(result.getPixel(7, 4)))
        } finally { result.recycle() }

        val disabled = render(initial.copy(layers = listOf(photo.copy(paintedMask = restored.copy(enabled = false)))))
        try { assertEquals(128, Color.alpha(disabled.getPixel(1, 4))) }
        finally { disabled.recycle() }
    }

    @Test
    fun versionFourteenPreservesExactGuidesSamplesAndAdvancedTreeAndChannelRecords() {
        val photo = photo(1, size, ByteArray(64) { (it * 53).toByte() })
        val oldMask = checkNotNull(photo.paintedMask).copy(subject = null)
        val unmasked = photo.copy(paintedMask = null)
        val selection = ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(.2, .25, .8, .75))
        ))
        val second = photo.copy(uri = "content://subject-wire/second", layerId = id(2),
            sourcePlacement = ProSourcePlacement("placement-2", .5f, .5f, 1f), paintedMask = null)
        val flat = ProDocument(listOf(photo.copy(paintedMask = oldMask), second))
        val tree = ProLayerTree(listOf(ProLayerNode.Group(id(20), "Photo group",
            listOf(ProLayerNode.Layer(id(1)), ProLayerNode.Layer(id(2))), opacity = .75f)))
        val grouped = flat.copy(layerTree = tree)
        val linked = checkNotNull(ProCompoundMask.attach(selection, unmasked, 8, 8))
        val withCompound = grouped.copy(layers = listOf(unmasked.copy(compoundMask = linked), second))
        val channels = ProSavedSelections(listOf(ProSavedSelectionChannel(id(22), "Landmark", selection)))
        val withChannels = grouped.copy(savedSelections = channels)
        val mask = ProGroupMask(id(23), id(20), size, selection = selection,
            density = 205, coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(point(4, 4)), .1f, 0))))
        val group = tree.roots.single() as ProLayerNode.Group
        val withGroupMask = withChannels.copy(layerTree = ProLayerTree(listOf(group.copy(mask = mask))))
        val legacy = listOf(flat, grouped, withCompound, withChannels, withGroupMask)
        for ((i, expected) in legacy.withIndex()) {
            val wire = ProStore.encode(expected)
            assertEquals(9 + i, JSONObject(wire).getInt("version"))
            assertFalse(wire.contains("\"subject\":"))
            val decoded = checkNotNull(ProStore.decode(wire))
            assertEquals(expected, decoded)
            assertEquals(wire, ProStore.encode(decoded))
        }

        val document = withGroupMask.copy(layers = listOf(photo, second))
        val wire = ProStore.encode(document)
        assertEquals(14, JSONObject(wire).getInt("version"))
        val reopened = checkNotNull(ProStore.decode(wire))
        assertEquals(document, reopened)
        assertEquals(wire, ProStore.encode(reopened))
        val decoded = checkNotNull(reopened.layers[0].paintedMask?.subject)
        assertEquals(listOf(id(101), id(102)), decoded.guidance.hints.map { it.id })
        assertEquals((-0f).toBits(), decoded.guidance.hints[0].points[0].x.toBits())
        assertEquals(ProSubjectSettings(233, 4), decoded.guidance.settings)
        assertArrayEquals(ByteArray(64) { (it * 53).toByte() }, decoded.mask.copySamples())
    }

    @Test
    fun rejectsNoncanonicalAlphaMismatchedOwnershipBadGuidesAndSilentResetDowngrade() {
        val sample = ProPixelSize(2, 2)
        val source = photo(1, sample, byteArrayOf(0, 33, 99, 90))
        val document = ProDocument(listOf(source))
        val wire = ProStore.encode(document)
        fun bad(change: (JSONObject, JSONObject) -> Unit): JSONObject {
            val root = JSONObject(wire)
            val alpha = record(root)
            change(root, alpha)
            assertNull(ProStore.decode(root.toString()))
            return root
        }
        val canonical = record(JSONObject(wire)).getString("alpha")
        // The low four pad bits do not affect the fourth decoded byte, but are not canonical.
        val digits = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val at = canonical.length - 3
        val noncanonical = canonical.replaceRange(at, at + 1, digits[digits.indexOf(canonical[at]) xor 1].toString())
        assertArrayEquals(Base64.getDecoder().decode(canonical), Base64.getDecoder().decode(noncanonical))
        val malformed = bad { _, alpha -> alpha.put("alpha", noncanonical) }
        bad { _, alpha -> alpha.put("alpha", canonical.dropLast(1)) }
        bad { _, alpha -> alpha.put("width", 2.000000001) }
        bad { _, alpha -> alpha.put("width", "2") }
        bad { _, alpha -> alpha.put("height", 3) }
        bad { _, alpha -> alpha.put("layer", id(88)) }
        bad { _, alpha -> alpha.put("placement", "other") }
        bad { _, alpha -> alpha.put("sourceSha256", "b".repeat(64)) }
        bad { _, alpha -> alpha.put("sourceBytes", 413) }
        bad { _, alpha -> alpha.put("edgeSensitivity", 257) }
        bad { _, alpha -> alpha.put("softSteps", 1.5) }
        bad { _, alpha -> alpha.put("unknown", true) }
        bad { _, alpha ->
            val guides = alpha.getJSONArray("guides")
            guides.getJSONObject(1).put("id", guides.getJSONObject(0).getString("id"))
        }
        bad { _, alpha -> alpha.getJSONArray("guides").getJSONObject(0).put("radiusBits", Float.NaN.toBits()) }
        bad { _, alpha -> alpha.getJSONArray("guides").getJSONObject(0).put("kind", "REMOVE") }
        bad { root, _ -> root.put("version", 13) }
        bad { root, _ -> painted(root).remove("subject") }
        assertNull(ProStore.decode(wire.replace("\"alpha\":", "\"alpha\":\"AAAA\",\"alpha\":")))
        val baseline = JSONObject(ProStore.encode(document.copy(layers = listOf(source.copy(paintedMask = null)))))
        assertNull(ProStore.decodeProject(baseline.put("resetDocument", malformed).toString()))
    }

    @Test
    fun aggregateAlphaCapAcceptsFourFullProxiesAndRejectsTheFifthBeforeDecode() {
        val max = ProPixelSize(512, 512)
        val samples = ByteArray(262_144) { (it * 17).toByte() }
        val layers = (1..5).map { photo(it, max, samples) }
        val document = ProDocument(layers.take(4))
        assertTrue(ProMath.valid(document))
        val wire = ProStore.encode(document)
        assertEquals(document, ProStore.decode(wire))
        val raw = JSONObject(wire)
        val extra = JSONObject(ProStore.encode(ProDocument(listOf(layers.last()))))
            .getJSONArray("layers").getJSONObject(0)
        raw.getJSONArray("layers").put(extra)
        val oversized = raw.toString()
        assertTrue(oversized.length < 3_000_000)
        assertFalse(ProMath.valid(document.copy(layers = layers)))
        assertNull(ProStore.decode(oversized))
    }

    @Test
    fun reducedSubjectPreviewCannotBecomeANativeMaskMaster() {
        val original = photo(1, size, ByteArray(size.pixelCount.toInt()) { 100.toByte() })
        val full = requireNotNull(original.paintedMask)
        val matte = requireNotNull(full.subject)
        val small = ProPixelSize(4, 4)
        val image = ProDocument(layers = listOf(original))
        val reduced = ProSubjectMatte(ProSubjectMask.restore(matte.mask.basis, small, ByteArray(16)), matte.guidance)
        assertFalse(reduced.atNativeResolution)
        assertThrows(IllegalArgumentException::class.java) {
            ProStore.encode(image.copy(layers = listOf(original.copy(paintedMask = full.copy(subject = reduced)))))
        }

        val json = JSONObject(ProStore.encode(image))
        record(json).put("width", 4).put("height", 4)
            .put("alpha", java.util.Base64.getEncoder().encodeToString(ByteArray(16)))
        assertNull(ProStore.decode(json.toString()))
        assertEquals(matte, ProStore.decode(ProStore.encode(image))?.layers?.single()?.paintedMask?.subject)
    }

    @Test
    fun copiedSubjectMaskRebindsCoverageAndGuidesToNewStableOwners() {
        val source = photo(2, size, ByteArray(size.pixelCount.toInt()) { ((it * 37) % 256).toByte() })
        val original = requireNotNull(source.paintedMask)
        val matte = requireNotNull(original.subject)
        val next = original.rebound(id(44), id(45), id(46))
        val copied = requireNotNull(next.subject)
        assertEquals(id(44), next.id)
        assertEquals(id(45), next.layerId)
        assertEquals(id(46), next.placementId)
        assertEquals(original.source, next.source)
        assertEquals(copied.mask.basis, copied.guidance.basis)
        assertEquals(next.layerId, copied.mask.basis.layerId)
        assertEquals(next.placementId, copied.mask.basis.placementId)
        assertEquals(matte.guidance.hints, copied.guidance.hints)
        assertArrayEquals(matte.mask.copySamples(), copied.mask.copySamples())
        assertEquals(original.layerId, matte.mask.basis.layerId)
        assertEquals(original.placementId, matte.mask.basis.placementId)
    }

    private fun render(document: ProDocument): Bitmap =
        ProRaster.renderWithLoader(document, 8, 8, false) { _, _, _ ->
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(0x80604020.toInt()) }
        }

    private fun photo(number: Int, size: ProPixelSize, samples: ByteArray): ProLayer {
        val layer = id(number)
        val place = "placement-$number"
        val source = ProMaskSourceRef("a".repeat(64), 412L, size)
        val basis = ProSubjectBasis(layer, place, source)
        val guidance = ProSubjectGuidance(basis, listOf(
            ProSubjectHint(id(100 + 2 * number - 1), ProSubjectHintKind.KEEP,
                listOf(ProMaskPoint(-0f, Float.fromBits(0x3eaaaaab)), ProMaskPoint(.25f, .5f)), .01f),
            ProSubjectHint(id(100 + 2 * number), ProSubjectHintKind.REMOVE,
                listOf(ProMaskPoint(.91f, .4f)), .012f)
        ), ProSubjectSettings(233, 4))
        val matte = ProSubjectMatte(ProSubjectMask.restore(basis, size, samples), guidance)
        return ProLayer("content://subject-wire/$number", name = "Image $number", aspect = size.aspect,
            layerId = layer, sourceSize = size, sourcePlacement = ProSourcePlacement(place, .5f, .5f, 1f),
            paintedMask = ProPaintedMask(id(50 + number), layer, place, source, subject = matte))
    }

    private fun point(x: Int, y: Int): ProMaskPoint = ProMaskPoint((x + .5f) / 8, (y + .5f) / 8)

    private fun id(value: Int): String = "97000000-0000-4000-8000-" + value.toString().padStart(12, '0')

    private fun painted(root: JSONObject): JSONObject =
        root.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask")

    private fun record(root: JSONObject): JSONObject = painted(root).getJSONObject("subject")
}

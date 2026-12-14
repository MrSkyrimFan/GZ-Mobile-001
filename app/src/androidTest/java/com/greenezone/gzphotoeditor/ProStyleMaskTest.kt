package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CancellationException
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ProStyleMaskTest {
    private val size = ProPixelSize(320, 240)
    private val layerId = id(1)
    private val groupId = id(10)
    private val maskId = id(21)
    private val effectId = id(30)
    private val peerId = id(31)
    private enum class Style { STROKE, HARD_SHADOW, SOFT_SHADOW }

    @Test fun stylesMaskAddedAlphaAfterRangeAndGeometryAtNativeAndProxySizes() {
        for (style in Style.entries) {
            val old = requireNotNull(ProStore.decode(earlierWire(style)))
            val masked = attach(old, sampleMask())
            val gated = replaceStyle(masked, styleEffect(masked).copy(
                brightnessRange = ProEffectBrightnessRange(128, 255, 0, ProEffectRangeChannel.BLUE)))
            for (scale in listOf(1, 2)) {
                val bitmap = render(gated, scale, preview = scale == 2)
                try {
                    assertEquals(320 * scale, bitmap.width)
                    assertEquals(240 * scale, bitmap.height)
                    fun at(x: Int, y: Int) = bitmap.getPixel(x * scale + scale / 2, y * scale + scale / 2)
                    // Independent added-alpha equation: A128 blue + S128 white.
                    assertEquals(Color.argb(128, 0, 0, 255), at(48, 80))
                    rgba(Color.argb(160, 51, 51, 255), at(128, 80))
                    rgba(Color.argb(192, 85, 85, 255), at(208, 80))
                    // The transparent destination fails the BLUE range itself; its blue
                    // donors pass before dilation/offset/blur and then destination M128 applies.
                    rgba(Color.argb(64, 255, 255, 255), at(240, 128))
                    assertEquals(Color.BLUE, at(280, 80))
                    // The shadow donor mask is zero, but the destination mask is full.
                    rgba(Color.argb(192, 85, 85, 255), at(96, 160))
                    // The 2x samples straddle the bounded 512-pixel mask-reader seam.
                    assertEquals(Color.argb(128, 0, 0, 255), at(255, 80))
                    assertEquals(Color.argb(128, 0, 0, 255), at(256, 80))
                } finally { bitmap.recycle() }
            }
        }
        val bypasses = listOf(
            Style.STROKE to sampleMask().copy(enabled = false),
            Style.HARD_SHADOW to sampleMask().copy(density = 0))
        for ((style, mask) in bypasses) {
            val document = attach(requireNotNull(ProStore.decode(earlierWire(style))), mask)
            val bitmap = render(document)
            try { rgba(Color.argb(192, 85, 85, 255), bitmap.getPixel(48, 80)) }
            finally { bitmap.recycle() }
            val wire = ProStore.encode(document)
            assertEquals(143, JSONObject(wire).getInt("version"))
            assertEquals(mask, styleEffect(requireNotNull(ProStore.decode(wire))).groupMask)
        }
        val soft = attach(requireNotNull(ProStore.decode(earlierWire(Style.SOFT_SHADOW))), sampleMask())
        val zero = replaceStyle(soft, styleEffect(soft).copy(strength = 0))
        val bitmap = render(zero)
        try {
            rgba(Color.argb(128, 0, 0, 255), bitmap.getPixel(128, 80))
            assertEquals(0, bitmap.getPixel(240, 128))
        } finally { bitmap.recycle() }
        assertEquals(sampleMask(), styleEffect(requireNotNull(ProStore.decode(ProStore.encode(zero)))).groupMask)
    }

    @Test fun projectionReaderActionsAndScratchKeepTheirExistingBoundaries() {
        val old = requireNotNull(ProStore.decode(earlierWire(Style.HARD_SHADOW)))
        for (linked in listOf(false, true)) {
            val mask = sampleMask().copy(placement = ProGroupMaskPlacement(
                x = .125, y = .125, linked = linked, scalePercent = 50))
            val document = attach(old, mask)
            val stack = requireNotNull(group(document).effectStack)
            val reader = ProGroupEffectMaskTiles(stack, ProPixelSize(640, 480), 256, 240)
            // At 2x output and 50% mask scale, native centers move by (240,180).
            for ((x, expected) in listOf(32 to 0, 112 to 128, 192 to 255)) {
                val coverage = IntArray(1)
                assertTrue(reader.read(stack.owner, effectId, maskId, ProEffectTile(x, 20, 1, 1), coverage))
                assertEquals(expected, coverage[0])
            }
            assertFalse(reader.read(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(99)),
                effectId, maskId, ProEffectTile(32, 20, 1, 1), IntArray(1)))
        }

        val expectedOwner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        var mode = 0
        val calls = mutableListOf<ProEffectTile>()
        val reader = object : ProEffectMaskReader {
            override fun read(owner: ProEffectOwner, effectId: String, maskId: String,
                tile: ProEffectTile, coverage: IntArray): Boolean {
                assertEquals(expectedOwner, owner)
                assertEquals(this@ProStyleMaskTest.effectId, effectId)
                assertEquals(this@ProStyleMaskTest.maskId, maskId)
                calls += tile
                if (mode == 1) return false
                for (i in 0 until tile.pixelCount) coverage[i] = if (mode == 2) 256 else listOf(0, 128, 255)[i % 3]
                return true
            }
        }
        val bound = ProGroupStyleMask(reader, expectedOwner, effectId, maskId) {}
        assertArrayEquals(intArrayOf(0, 128, 255), bound.read(509, 7, 3).copyOf(3))
        assertEquals(ProEffectTile(509, 7, 3, 1), calls.last())
        assertEquals(128, bound.read(0, 0, 512)[511])
        mode = 1
        assertThrows(IllegalStateException::class.java) { bound.read(0, 0, 3) }
        mode = 2
        assertThrows(IllegalStateException::class.java) { bound.read(0, 0, 3) }
        assertThrows(IllegalArgumentException::class.java) { bound.read(0, 0, 513) }
        val canceled = ProGroupStyleMask(reader, expectedOwner, effectId, maskId) { throw CancellationException("stop") }
        assertThrows(CancellationException::class.java) { canceled.read(0, 0, 3) }
        mode = 0
        assertArrayEquals(intArrayOf(0, 128, 255), bound.read(512, 8, 3).copyOf(3))

        val action = ProEffectAction(id(50), "Append invert", ProEffectActionPattern(
            ProEffectScope.GROUP_OUTPUT, listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 255, true))))
        for (style in Style.entries) {
            val document = attach(requireNotNull(ProStore.decode(earlierWire(style))), sampleMask())
            assertTrue(ProEffectActions.capture(document, groupId) is ProActionCapture.Declined)
            assertTrue(ProEffectActions.preflight(document, setOf(groupId), action,
                ProEffectActionMode.REPLACE) is ProActionPreflight.Declined)
            val plan = ProEffectActions.preflight(document, setOf(groupId), action,
                ProEffectActionMode.APPEND) as ProActionPreflight.Ready
            val applied = ProEffectActions.apply(plan.plan, document) { id(60) } as ProActionApplication.Applied
            val before = requireNotNull(group(document).effectStack)
            val after = requireNotNull(group(applied.document).effectStack)
            assertEquals(before.effects, after.effects.dropLast(1))
            assertEquals(id(60), after.effects.last().id)
            assertEquals(sampleMask(), after.effects.first().groupMask)
        }

        val close = ProPixelSize(2048, 4095)
        val inside = ProPixelSize(2048, 4094)
        fun large(output: ProPixelSize, masked: Boolean): ProDocument {
            val document = old.copy(canvasSize = output)
            return if (masked) attach(document, sampleMask().copy(artboard = output)) else document
        }
        // Existing hard-shadow storage is 4352 bytes, new coverage storage is 5376.
        // 4*2048*4095 leaves only 8192 bytes below 32 MiB; one row less leaves 16384.
        assertEquals(32L * 1024 * 1024 - 8192, close.pixelCount * 4)
        assertTrue(ProRaster.supportsGroupComposition(large(close, false), close))
        assertFalse(ProRaster.supportsGroupComposition(large(close, true), close))
        assertFalse(ProRaster.supportsGroupExpandingEffectComposition(large(close, true)))
        assertTrue(ProRaster.supportsGroupComposition(large(inside, true), inside))
        val inactive = large(close, true)
        assertTrue(ProRaster.supportsGroupComposition(
            replaceStyle(inactive, styleEffect(inactive).copy(strength = 0)), close))
    }

    @Test fun native143KeepsEarlierStyleBytesAndRejectsForeignOrDowngradedMasks() {
        for (style in Style.entries) {
            val oldWire = earlierWire(style)
            val old = requireNotNull(ProStore.decode(oldWire))
            assertEquals(oldWire, ProStore.encode(old))
            val rich = sampleMask().copy(enabled = false, density = 173, inverted = true,
                placement = ProGroupMaskPlacement(x = .125, y = -.125, linked = true, scalePercent = 75),
                selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(.1, .2, .8, .9)))))
            val document = attach(old, rich)
            for (effect in listOf(styleEffect(document), styleEffect(document).copy(enabled = false),
                styleEffect(document).copy(strength = 0))) {
                val authored = replaceStyle(document, effect)
                val wire = ProStore.encode(authored)
                assertEquals(143, JSONObject(wire).getInt("version"))
                assertEquals(authored, ProStore.decode(wire))
                assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
                val removed = requireNotNull(authored.withGroupEffectMask(groupId, effectId, effect.groupMask, null))
                assertEquals(effect.copy(maskId = null, groupMask = null), styleEffect(removed))
                assertEquals(oldWire, ProStore.encode(replaceStyle(removed, styleEffect(old))))
            }
            val currentOldReset = requireNotNull(ProStore.decodeProject(
                ProStore.encodeProject(document, old).toString(Charsets.UTF_8)))
            assertEquals(document, currentOldReset.document)
            assertEquals(oldWire, ProStore.encode(currentOldReset.resetDocument))
            val oldCurrentReset = requireNotNull(ProStore.decodeProject(
                ProStore.encodeProject(old, document).toString(Charsets.UTF_8)))
            assertEquals(oldWire, ProStore.encode(oldCurrentReset.document))
            assertEquals(document, oldCurrentReset.resetDocument)
        }

        val old = requireNotNull(ProStore.decode(earlierWire(Style.STROKE)))
        val document = attach(old, sampleMask())
        val wire = ProStore.encode(document)
        fun rejects(label: String, change: (JSONObject) -> Unit) {
            val bad = JSONObject(wire)
            change(bad)
            assertNull(label, ProStore.decode(bad.toString()))
            assertEquals(document, ProStore.decode(wire))
        }
        rejects("Unknown future") { it.put("version", 144) }
        rejects("Fractional native version") { it.put("version", 143.5) }
        rejects("Older native format") { it.put("version", 142) }
        rejects("143 requires the new structural attachment") { effect(it).remove("groupFilterMask") }
        rejects("Foreign Group") { filter(it).put("group", id(99)) }
        rejects("Foreign effect") { filter(it).put("effect", peerId) }
        rejects("Effect and mask identities collide") { filter(it).put("id", effectId) }
        rejects("Incorrect authoring artboard") { filter(it).getJSONObject("artboard").put("width", 319) }
        rejects("Pass through cannot own styles") { node(it).put("compositing", "PASS_THROUGH") }
        val wrongInstance = JSONObject(wire)
        val transferred = effect(wrongInstance).getJSONObject("groupFilterMask").put("effect", peerId)
        effect(wrongInstance).remove("groupFilterMask")
        effect(wrongInstance, 1).put("groupFilterMask", transferred)
        assertNull("A separate point mask cannot justify 143 for an unmasked style",
            ProStore.decode(wrongInstance.toString()))
        wrongInstance.put("version", 141)
        assertNotNull("The same independent point mask is an admitted earlier feature",
            ProStore.decode(wrongInstance.toString()))

        val source = ProMaskSourceRef("a".repeat(64), 42L, size)
        val photo = old.layers.single()
        val bevel = ProEffectInstance(id(70), ProPixelEffect.NONE,
            insetBevel = ProInsetBevel(requireNotNull(photo.nativePlacementId), source),
            brightnessRange = ProEffectBrightnessRange(20, 90, 0, ProEffectRangeChannel.RED))
        val prior142 = old.copy(layers = listOf(photo.copy(effectStack =
            ProEffectStack(ProEffectOwner(ProEffectScope.LAYER_CONTENT, layerId), listOf(bevel)))))
        assertEquals(142, JSONObject(ProStore.encode(prior142)).getInt("version"))
        assertEquals(prior142, ProStore.decode(ProStore.encode(prior142)))
        val mixed = attach(prior142, sampleMask())
        val mixedWire = ProStore.encode(mixed)
        assertEquals(143, JSONObject(mixedWire).getInt("version"))
        assertEquals(mixed, ProStore.decode(mixedWire))
        assertNull("A real 142 photo range cannot license a downgraded style mask",
            ProStore.decode(JSONObject(mixedWire).put("version", 142).toString()))
        for ((current, reset) in listOf(mixed to prior142, prior142 to mixed)) {
            val payload = ProStore.encodeProject(current, reset).toString(Charsets.UTF_8)
            val root = JSONObject(payload)
            assertEquals(if (current == mixed) 143 else 142, root.getInt("version"))
            assertEquals(if (reset == mixed) 143 else 142, root.getJSONObject("resetDocument").getInt("version"))
            val saved = requireNotNull(ProStore.decodeProject(payload))
            assertEquals(current, saved.document)
            assertEquals(reset, saved.resetDocument)
        }

        val points = List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { ProMaskPoint(.5f, .5f) }
        val full = ProMaskCoverage(List(8) { ProMaskStroke(points, .05f, 0) })
        val budget = JSONObject(wire)
        filter(budget).put("strokes", ProMaskStrokeCodec.encode(full))
        node(budget).put("mask", ProGroupMaskCodec.encode(ProGroupMask(id(22), groupId, size, coverage = full)))
        val atLimit = requireNotNull(ProStore.decode(budget.toString()))
        assertEquals(8192, ProMath.paintedPointCount(atLimit))
        effect(budget, 1).put("groupFilterMask", ProGroupMaskCodec.encode(
            ProGroupMask(id(23), groupId, size, coverage = ProMaskCoverage(listOf(dab(160, 120, 0))),
                effectId = peerId), expectedEffectId = peerId))
        assertNull("8193 shared mask points remain refused", ProStore.decode(budget.toString()))
    }

    @Test fun malformedModernNamedRecordsKeepHealthyBytesAndAllowLegitimateRecovery() {
        val oldWire = earlierWire(Style.STROKE)
        val old = requireNotNull(ProStore.decode(oldWire))
        val current = attach(old, sampleMask())
        val wire = ProStore.encode(current)
        val featureless = JSONObject(retainedPhoto()).put("version", 143)
        val badResets = listOf(
            JSONObject().put("empty", true).put("version", 143),
            featureless,
            JSONObject(oldWire).put("version", 143))
        val malformed = badResets.map { reset ->
            JSONObject(wire).put("resetDocument", reset).toString().toByteArray(Charsets.UTF_8).also {
                assertNull(ProStore.decodeProject(it.toString(Charsets.UTF_8)))
            }
        }
        val legacyOptional = JSONObject().put("version", 5).put("layers", JSONArray())
        val legacy = requireNotNull(ProStore.decodeProject(
            JSONObject(oldWire).put("resetDocument", legacyOptional).toString()))
        assertEquals(old, legacy.document)
        assertEquals(old, legacy.resetDocument)
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val isolated = Files.createTempDirectory(target.cacheDir.toPath(), "style-codec-").toFile()
        val context = object : ContextWrapper(target) { override fun getFilesDir(): File = isolated }
        fun file(name: String): File {
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            return File(isolated, "gz_pro_projects/$key.gzpro")
        }
        fun version(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        try {
            val name = "Style earlier healthy"
            val healthyFile = file(name)
            assertTrue(requireNotNull(healthyFile.parentFile).mkdirs())
            val original = oldWire.toByteArray(Charsets.UTF_8)
            healthyFile.writeBytes(original)
            val healthy = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(ProjectKind.PRO, healthy.project.kind)
            assertEquals(name, healthy.project.name)
            assertEquals(version(original), healthy.project.version)
            assertEquals(old, healthy.content.document)
            assertEquals(old, healthy.content.resetDocument)
            assertArrayEquals(original, healthyFile.readBytes())
            val before = render(healthy.content.document)
            try { rgba(Color.argb(192, 85, 85, 255), before.getPixel(128, 80)) }
            finally { before.recycle() }
            malformed.forEachIndexed { index, bytes ->
                val badName = "Style malformed$index"
                val badFile = file(badName)
                badFile.writeBytes(bytes)
                assertNull(ProStore.loadNamed(context, badName))
                assertArrayEquals(bytes, badFile.readBytes())
                assertArrayEquals(original, healthyFile.readBytes())
                assertEquals(healthy, ProStore.loadNamed(context, name))
                assertArrayEquals(original, healthyFile.readBytes())
            }
            val editable = requireNotNull(ProStore.loadNamed(context, name))
            val edited = attach(editable.content.document, sampleMask())
            val expected = ProStore.encodeProject(edited, editable.content.resetDocument)
            val result = ProStore.saveNamed(context, ProjectSaveIntent.Update(editable.project),
                edited, editable.content.resetDocument)
            assertTrue(result is ProjectSaveResult.Saved)
            val saved = (result as ProjectSaveResult.Saved).project
            assertEquals(healthy.project.copy(version = version(expected)), saved)
            assertArrayEquals(expected, healthyFile.readBytes())
            val reopened = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(saved, reopened.project)
            assertEquals(edited, reopened.content.document)
            assertEquals(oldWire, ProStore.encode(reopened.content.resetDocument))
            assertEquals(listOf(effectId, peerId), requireNotNull(group(reopened.content.document).effectStack)
                .effects.map { it.id })
            val bitmap = render(reopened.content.document)
            try {
                rgba(Color.argb(128, 0, 0, 255), bitmap.getPixel(48, 80))
                rgba(Color.argb(160, 51, 51, 255), bitmap.getPixel(128, 80))
                rgba(Color.argb(64, 255, 255, 255), bitmap.getPixel(240, 128))
            } finally { bitmap.recycle() }
            assertArrayEquals(expected, healthyFile.readBytes())
            malformed.forEachIndexed { index, bytes -> assertArrayEquals(bytes, file("Style malformed$index").readBytes()) }
        } finally { isolated.deleteRecursively() }
    }

    private fun sampleMask() = ProGroupMask(maskId, groupId, size, effectId = effectId,
        coverage = ProMaskCoverage(listOf(dab(48, 80, 0), dab(128, 80, 128), dab(240, 128, 128),
            dab(88, 152, 0), dab(256, 80, 0), dab(280, 80, 128))))

    private fun dab(x: Int, y: Int, value: Int) = ProMaskStroke(
        listOf(ProMaskPoint((x + .5f) / 320, (y + .5f) / 240)), 4f / 240, value)

    private fun render(document: ProDocument, scale: Int = 1, preview: Boolean = false): Bitmap =
        ProRaster.renderWithLoader(document, 320 * scale, 240 * scale, preview) { layer, _, _ ->
            assertEquals(layerId, layer.layerId)
            Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.argb(128, 0, 0, 255))
                for (y in 126..130) for (x in 238..242) setPixel(x, y, Color.TRANSPARENT)
                for (y in 78..82) for (x in 278..282) setPixel(x, y, Color.BLUE)
            }
        }

    private fun rgba(expected: Int, actual: Int) {
        for (shift in listOf(24, 16, 8, 0)) {
            val tolerance = if (shift == 24) 0 else 1
            assertTrue("Channel$shift expected${expected ushr shift and 255}, actual${actual ushr shift and 255}",
                abs((expected ushr shift and 255) - (actual ushr shift and 255)) <= tolerance)
        }
    }

    private fun attach(document: ProDocument, mask: ProGroupMask): ProDocument =
        requireNotNull(document.withGroupEffectMask(groupId, effectId, styleEffect(document).groupMask, mask))
    private fun replaceStyle(document: ProDocument, effect: ProEffectInstance): ProDocument {
        val stack = requireNotNull(group(document).effectStack)
        return document.withLayerTree(requireNotNull(requireNotNull(document.layerTree).groupEffectStack(
            groupId, requireNotNull(stack.replace(effect)))))
    }
    private fun group(document: ProDocument) = requireNotNull(document.layerTree).node(groupId) as ProLayerNode.Group
    private fun styleEffect(document: ProDocument) = requireNotNull(group(document).effectStack).effects.first()
    private fun node(root: JSONObject) = root.getJSONArray("layerTree").getJSONObject(0)
    private fun effect(root: JSONObject, index: Int = 0) =
        node(root).getJSONObject("groupEffectStack").getJSONArray("instances").getJSONObject(index)
    private fun filter(root: JSONObject) = effect(root).getJSONObject("groupFilterMask")
    private fun retainedPhoto(): String = InstrumentationRegistry.getInstrumentation().context.assets
        .open("pro02-legacy/prostore-v7.json").bufferedReader().use { it.readText() }

    /** Independent old structural records; only the neutral photo recipe comes from retained v7. */
    private fun earlierWire(style: Style): String {
        val root = JSONObject(retainedPhoto()).put("version", if (style == Style.STROKE) 95 else 120)
            .put("background", "TRANSPARENT")
        root.getJSONArray("layers").getJSONObject(0).put("layerId", layerId)
        val header = if (style == Style.STROKE)
            """{"id":"$effectId","kind":"GROUP_OUTER_STROKE","amountBits":1045220557,"strength":255,"enabled":true,"strokeColor":"WHITE"}"""
        else """{"id":"$effectId","kind":"GROUP_OFFSET_SHADOW","amountBits":1050399610,"strength":255,"enabled":true}"""
        val styleRecord = JSONObject(header)
        if (style == Style.SOFT_SHADOW) styleRecord.put("shadowSoftness", 2)
        if (style != Style.STROKE) styleRecord.put("shadowColor", "WHITE")
        val peer = JSONObject("""{"id":"$peerId","kind":"THRESHOLD","amountBits":1056964608,"strength":255,"enabled":false}""")
        val group = JSONObject("""{"kind":"group","id":"$groupId","locked":false,"name":"Masked styles","opacity":1}""")
            .put("children", JSONArray().put(JSONObject("""{"kind":"layer","id":"$layerId","locked":false}""")))
            .put("groupEffectStack", JSONObject().put("owner", groupId)
                .put("instances", JSONArray().put(styleRecord).put(peer)))
        return root.put("layerTree", JSONArray().put(group)).toString()
    }

    private fun id(n: Int) = "14300000-0000-4000-8000-" + n.toString().padStart(12, '0')
}

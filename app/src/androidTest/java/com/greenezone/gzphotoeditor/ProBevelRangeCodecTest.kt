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

@RunWith(AndroidJUnit4::class)
class ProBevelRangeCodecTest {
    private val layerId = id(1)
    private val invertId = id(2)
    private val bevelId = id(3)
    private val peerId = id(4)
    private val maskId = id(5)
    private val placement = "golden-v7-placement"

    @Test fun native142KeepsBevelRangesMasksAndEarlierWire() {
        val oldWire = earlierBevelWire()
        val old = requireNotNull(ProStore.decode(oldWire))
        assertEquals("Independently authored v36 stays byte-exact", oldWire, ProStore.encode(old))
        assertEquals(36, JSONObject(oldWire).getInt("version"))
        val oldStack = requireNotNull(old.layers.single().effectStack)
        val oldBevel = oldStack.effects[1]
        assertEquals(listOf(invertId, bevelId, peerId), oldStack.effects.map { it.id })
        assertEquals(ProMaskSourceRef("a".repeat(64), 42L, ProPixelSize(320, 240)),
            requireNotNull(oldBevel.insetBevel).source)
        assertEquals(placement, oldBevel.insetBevel?.placementId)
        assertNull(oldBevel.brightnessRange)
        assertFalse(oldStack.effects[2].enabled)

        for (channel in ProEffectRangeChannel.entries) {
            val range = ProEffectBrightnessRange(80, 191, 16, channel)
            val changed = replaceBevel(old, oldBevel.copy(brightnessRange = range))
            val wire = ProStore.encode(changed)
            val encoded = JSONObject(wire)
            assertEquals(142, encoded.getInt("version"))
            assertEquals(if (channel == ProEffectRangeChannel.BRIGHTNESS) 3 else 4,
                stack(encoded).getInt("version"))
            val rangeRecord = effect(encoded).getJSONObject("brightnessRange")
            assertEquals(80, rangeRecord.getInt("minimum"))
            assertEquals(191, rangeRecord.getInt("maximum"))
            assertEquals(16, rangeRecord.getInt("softness"))
            if (channel == ProEffectRangeChannel.BRIGHTNESS) {
                assertFalse(rangeRecord.has("channel"))
            } else assertEquals(channel.name, rangeRecord.getString("channel"))
            val decoded = requireNotNull(ProStore.decode(wire))
            assertEquals(changed, decoded)
            assertEquals(wire, ProStore.encode(decoded))
            assertEquals(oldWire, ProStore.encode(replaceBevel(decoded, oldBevel)))

            val project = requireNotNull(ProStore.decodeProject(
                ProStore.encodeProject(changed, old).toString(Charsets.UTF_8)))
            assertEquals(changed, project.document)
            assertEquals(oldWire, ProStore.encode(project.resetDocument))
        }

        // An independently authored earlier pointwise range can coexist with the old bevel.
        val earlierPoint = JSONObject(oldWire).put("version", 47)
        stack(earlierPoint).put("version", 3)
        effect(earlierPoint, 0).put("brightnessRange",
            JSONObject("""{"minimum":64,"maximum":191,"softness":0}"""))
        val earlierPointWire = earlierPoint.toString()
        val earlierPointDocument = requireNotNull(ProStore.decode(earlierPointWire))
        assertEquals(earlierPointWire, ProStore.encode(earlierPointDocument))
        val extendedPointDocument = replaceBevel(earlierPointDocument, oldBevel.copy(
            brightnessRange = ProEffectBrightnessRange(80, 191, 16, ProEffectRangeChannel.RED)))
        val extendedPointWire = ProStore.encode(extendedPointDocument)
        assertEquals(142, JSONObject(extendedPointWire).getInt("version"))
        assertEquals(extendedPointDocument, ProStore.decode(extendedPointWire))
        assertEquals(earlierPointWire, ProStore.encode(
            replaceBevel(requireNotNull(ProStore.decode(extendedPointWire)), oldBevel)))

        val range = ProEffectBrightnessRange(80, 191, 16, ProEffectRangeChannel.RED)
        val source = requireNotNull(oldBevel.insetBevel).source
        val mask = ProPaintedEffectMask(maskId, bevelId, layerId, placement, source,
            ProMaskCoverage(listOf(ProMaskStroke(
                listOf(ProMaskPoint(.25f, .5f), ProMaskPoint(.75f, .5f)), .05f, 128))))
        val maskedBevel = oldBevel.copy(brightnessRange = range, maskId = mask.id, paintedMask = mask)
        for (instance in listOf(maskedBevel, maskedBevel.copy(enabled = false),
            maskedBevel.copy(strength = 0))) {
            val document = replaceBevel(old, instance)
            val wire = ProStore.encode(document)
            assertEquals("Disabled/zero bevels retain their authored range", 142,
                JSONObject(wire).getInt("version"))
            val decoded = requireNotNull(ProStore.decode(wire))
            assertEquals(document, decoded)
            val stack = requireNotNull(decoded.layers.single().effectStack)
            assertEquals(oldStack.owner, stack.owner)
            assertEquals(listOf(invertId, bevelId, peerId), stack.effects.map { it.id })
            assertEquals(oldStack.effects[0], stack.effects[0])
            assertEquals(oldStack.effects[2], stack.effects[2])
            assertEquals(mask, stack.effects[1].paintedMask)
            assertEquals(range, stack.effects[1].brightnessRange)
            assertEquals(old.layers.single().copy(effectStack = stack), decoded.layers.single())
        }
        assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
    }

    @Test fun native142RejectsDowngradesAndRecoversValidWork() {
        val oldWire = earlierBevelWire()
        val old = requireNotNull(ProStore.decode(oldWire))
        val oldBevel = requireNotNull(old.layers.single().effectStack).effects[1]
        val source = requireNotNull(oldBevel.insetBevel).source
        val mask = ProPaintedEffectMask(maskId, bevelId, layerId, placement, source)
        val ranged = oldBevel.copy(brightnessRange =
            ProEffectBrightnessRange(80, 191, 16, ProEffectRangeChannel.RED),
            maskId = mask.id, paintedMask = mask)
        val valid = replaceBevel(old, ranged)
        val wire = ProStore.encode(valid)
        assertEquals(valid, ProStore.decode(wire))

        fun reject(label: String, change: (JSONObject) -> Unit) {
            val raw = JSONObject(wire)
            change(raw)
            assertNull(label, ProStore.decode(raw.toString()))
            assertEquals("The valid native work remains recoverable after $label", valid, ProStore.decode(wire))
        }
        reject("Unknown future format") { it.put("version", 143) }
        reject("Fractional native version") { it.put("version", 142.5) }
        reject("Ranged photo bevel cannot claim v141") { it.put("version", 141) }
        reject("Ranged photo bevel cannot claim v36") { it.put("version", 36) }
        assertNull("v142 requires its photo bevel range", ProStore.decode(
            JSONObject(oldWire).put("version", 142).toString()))
        reject("Foreign effect owner") { stack(it).put("owner", id(90)) }
        reject("Foreign photo placement") {
            effect(it).getJSONObject("bevelSource").put("placement", "foreign-placement")
        }
        reject("Bevel and mask must retain the same source identity") {
            effect(it).getJSONObject("bevelSource").getJSONObject("source").put("sha256", "b".repeat(64))
        }
        reject("Foreign mask effect") { effect(it).getJSONObject("filterMask").put("effect", peerId) }
        reject("Mask identity cannot collide with its effect") {
            effect(it).getJSONObject("filterMask").put("id", bevelId)
        }
        reject("Range endpoints must stay ordered") {
            effect(it).getJSONObject("brightnessRange").put("minimum", 191)
        }

        // A real existing v141 feature prevents a false downgrade pass caused only by
        // v141's own required-feature check. The old combination is admitted first.
        val predecessor = withCurrentGroupMask(replaceBevel(valid, ranged.copy(brightnessRange = null)))
        val predecessorWire = ProStore.encode(predecessor)
        assertEquals(141, JSONObject(predecessorWire).getInt("version"))
        assertEquals(predecessor, ProStore.decode(predecessorWire))
        val combined = withCurrentGroupMask(valid)
        val combinedWire = ProStore.encode(combined)
        assertEquals(142, JSONObject(combinedWire).getInt("version"))
        assertEquals(combined, ProStore.decode(combinedWire))
        assertNull("Even a valid independent v141 feature cannot admit a downgraded bevel range",
            ProStore.decode(JSONObject(combinedWire).put("version", 141).toString()))
        assertNull("A v141 feature alone cannot justify v142", ProStore.decode(
            JSONObject(predecessorWire).put("version", 142).toString()))
        assertEquals(predecessorWire, ProStore.encode(requireNotNull(ProStore.decode(predecessorWire))))

        val layer = valid.layers.single()
        val displacement = ProEffectInstance(id(40), ProPixelEffect.NONE,
            displacement = ProDisplacement(placement, source))
        val mixedStack = requireNotNull(requireNotNull(layer.effectStack).append(displacement))
        val mixed = valid.copy(layers = listOf(layer.copy(effectStack = mixedStack)))
        val mixedWire = ProStore.encode(mixed)
        assertEquals(142, JSONObject(mixedWire).getInt("version"))
        assertEquals("A separate displacement retains the existing inner stack form", 5,
            stack(JSONObject(mixedWire)).getInt("version"))
        assertEquals(mixed, ProStore.decode(mixedWire))
        val forbidden = JSONObject(mixedWire)
        effect(forbidden, 3).put("brightnessRange",
            JSONObject(effect(forbidden).getJSONObject("brightnessRange").toString()))
        assertNull("v142 still rejects an incoming range on displacement", ProStore.decode(forbidden.toString()))
        assertEquals(mixed, ProStore.decode(mixedWire))

        val malformedResets = mutableListOf<Pair<String, ByteArray>>()
        fun rejectReset(label: String, reset: JSONObject) {
            val bytes = JSONObject(wire).put("resetDocument", reset).toString().toByteArray(Charsets.UTF_8)
            assertNull(label, ProStore.decodeProject(bytes.toString(Charsets.UTF_8)))
            malformedResets += label to bytes
        }
        rejectReset("An invalid v142 reset must not silently fall back to the current work",
            JSONObject(oldWire).put("version", 142))
        for (version in listOf(140, 141, 142)) {
            val missingStackReset = JSONObject(oldWire).put("version", version)
            missingStackReset.getJSONArray("layers").getJSONObject(0).remove("effectStack")
            rejectReset("A v$version reset without its feature cannot take legacy fallback", missingStackReset)
            rejectReset("A v$version reset cannot bypass validation through empty",
                JSONObject().put("empty", true).put("version", version))
        }

        val groupResetWire = ProStore.encodeProject(valid, predecessor).toString(Charsets.UTF_8)
        assertEquals(142, JSONObject(groupResetWire).getInt("version"))
        assertEquals(141, JSONObject(groupResetWire).getJSONObject("resetDocument").getInt("version"))
        val groupReset = requireNotNull(ProStore.decodeProject(groupResetWire))
        assertEquals(valid, groupReset.document)
        assertEquals(predecessorWire, ProStore.encode(groupReset.resetDocument))

        val reverseWire = ProStore.encodeProject(old, valid).toString(Charsets.UTF_8)
        assertEquals(36, JSONObject(reverseWire).getInt("version"))
        assertEquals(142, JSONObject(reverseWire).getJSONObject("resetDocument").getInt("version"))
        val reverse = requireNotNull(ProStore.decodeProject(reverseWire))
        assertEquals(oldWire, ProStore.encode(reverse.document))
        assertEquals(valid, reverse.resetDocument)
        val legacyOptional = JSONObject().put("version", 5).put("layers", JSONArray())
        val legacyFallback = requireNotNull(ProStore.decodeProject(
            JSONObject(oldWire).put("resetDocument", legacyOptional).toString()))
        assertEquals("The earlier unstructured optional-baseline fallback is retained", old,
            legacyFallback.document)
        assertEquals(old, legacyFallback.resetDocument)

        val recovered = requireNotNull(ProStore.decodeProject(
            ProStore.encodeProject(valid, old).toString(Charsets.UTF_8)))
        assertEquals(valid, recovered.document)
        assertEquals(oldWire, ProStore.encode(recovered.resetDocument))
        assertEquals(oldWire, ProStore.encode(old))

        // Native named-file custody uses the store's URL-base64 .gzpro layout in an
        // isolated filesDir. The healthy payload was authored above, not saved by this encoder.
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val isolated = Files.createTempDirectory(target.cacheDir.toPath(), "bevel-codec-").toFile()
        val context = object : ContextWrapper(target) { override fun getFilesDir(): File = isolated }
        fun namedFile(name: String): File {
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            return File(isolated, "gz_pro_projects/$key.gzpro")
        }
        fun byteVersion(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        fun renderSamples(document: ProDocument): IntArray {
            val bitmap = ProRaster.renderWithLoader(document, 320, 240, preview = false) { sourceLayer, _, _ ->
                assertEquals(layerId, sourceLayer.layerId)
                Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.rgb(66, 66, 66))
                }
            }
            return try {
                assertEquals(320, bitmap.width)
                assertEquals(240, bitmap.height)
                intArrayOf(bitmap.getPixel(0, 0), bitmap.getPixel(160, 120), bitmap.getPixel(319, 239))
            } finally { bitmap.recycle() }
        }
        try {
            val healthyName = "Bevel earlier healthy"
            val healthyFile = namedFile(healthyName)
            assertTrue(requireNotNull(healthyFile.parentFile).mkdirs())
            val healthyBytes = oldWire.toByteArray(Charsets.UTF_8)
            healthyFile.writeBytes(healthyBytes)
            val healthy = requireNotNull(ProStore.loadNamed(context, healthyName))
            assertEquals(ProjectKind.PRO, healthy.project.kind)
            assertEquals(healthyName, healthy.project.name)
            assertEquals(byteVersion(healthyBytes), healthy.project.version)
            assertEquals(old, healthy.content.document)
            assertEquals(old, healthy.content.resetDocument)
            assertArrayEquals(healthyBytes, healthyFile.readBytes())

            // Literal RGB/alpha expectations: Invert turns 66 into 189. The old full
            // bevel shades the two exposed corners to 212 and 123; the center stays 189.
            assertArrayEquals(intArrayOf(Color.rgb(212, 212, 212), Color.rgb(189, 189, 189),
                Color.rgb(123, 123, 123)), renderSamples(healthy.content.document))

            malformedResets.forEachIndexed { index, (label, bytes) ->
                val badName = "Bevel bad reset $index"
                val badFile = namedFile(badName)
                badFile.writeBytes(bytes)
                assertNull(label, ProStore.loadNamed(context, badName))
                assertArrayEquals("$label changed its malformed record", bytes, badFile.readBytes())
                assertArrayEquals("$label changed the healthy payload", healthyBytes, healthyFile.readBytes())
                assertEquals("$label changed healthy named identity or editable work", healthy,
                    ProStore.loadNamed(context, healthyName))
                assertArrayEquals("$label changed healthy bytes during reopen", healthyBytes, healthyFile.readBytes())
            }

            // Continue from the actually reopened earlier record, then perform a normal
            // named Update. This range admits original 66 but excludes the incoming 189.
            val editable = requireNotNull(ProStore.loadNamed(context, healthyName))
            assertEquals(healthy, editable)
            val editableStack = requireNotNull(editable.content.document.layers.single().effectStack)
            val editableBevel = editableStack.effects.single { it.id == bevelId }
            val edited = replaceBevel(editable.content.document, editableBevel.copy(
                brightnessRange = ProEffectBrightnessRange(20, 90, 0, ProEffectRangeChannel.RED)))
            val expectedSavedBytes = ProStore.encodeProject(edited, editable.content.resetDocument)
            assertEquals(142, JSONObject(expectedSavedBytes.toString(Charsets.UTF_8)).getInt("version"))
            val saved = ProStore.saveNamed(context, ProjectSaveIntent.Update(editable.project),
                edited, editable.content.resetDocument)
            assertTrue("Legitimate edit must save after malformed named reads", saved is ProjectSaveResult.Saved)
            val savedRef = (saved as ProjectSaveResult.Saved).project
            assertEquals(healthy.project.copy(version = byteVersion(expectedSavedBytes)), savedRef)
            assertFalse(healthyBytes.contentEquals(expectedSavedBytes))
            assertArrayEquals(expectedSavedBytes, healthyFile.readBytes())
            val reopened = requireNotNull(ProStore.loadNamed(context, healthyName))
            assertEquals(savedRef, reopened.project)
            assertEquals(edited, reopened.content.document)
            assertEquals(oldWire, ProStore.encode(reopened.content.resetDocument))
            val reopenedStack = requireNotNull(reopened.content.document.layers.single().effectStack)
            assertEquals(editableStack.owner, reopenedStack.owner)
            assertEquals(listOf(invertId, bevelId, peerId), reopenedStack.effects.map { it.id })
            assertEquals(editableStack.effects[0], reopenedStack.effects[0])
            assertEquals(editableStack.effects[2], reopenedStack.effects[2])
            assertEquals(oldWire, ProStore.encode(replaceBevel(reopened.content.document, editableBevel)))
            assertArrayEquals(intArrayOf(Color.rgb(189, 189, 189), Color.rgb(189, 189, 189),
                Color.rgb(189, 189, 189)), renderSamples(reopened.content.document))
            assertArrayEquals(expectedSavedBytes, healthyFile.readBytes())
            malformedResets.forEachIndexed { index, (_, bytes) ->
                assertArrayEquals("A valid save must not replace malformed named work", bytes,
                    namedFile("Bevel bad reset $index").readBytes())
            }
        } finally { isolated.deleteRecursively() }
    }

    private fun replaceBevel(document: ProDocument, effect: ProEffectInstance): ProDocument {
        val layer = document.layers.single()
        val stack = requireNotNull(requireNotNull(layer.effectStack).replace(effect))
        return document.copy(layers = listOf(layer.copy(effectStack = stack)))
    }

    private fun withCurrentGroupMask(document: ProDocument): ProDocument {
        val groupId = id(20)
        val effectId = id(21)
        val mask = ProGroupMask(id(22), groupId, requireNotNull(document.canvasSize),
            coverage = ProMaskCoverage(listOf(ProMaskStroke(
                listOf(ProMaskPoint(.5f, .5f)), .05f, 0, opacityPercent = 40))),
            effectId = effectId)
        val effect = ProEffectInstance(effectId, ProPixelEffect.INVERT, maskId = mask.id, groupMask = mask)
        val group = ProLayerNode.Group(groupId, "Independent range parent",
            listOf(ProLayerNode.Layer(layerId)),
            effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(effect)))
        return document.copy(layerTree = ProLayerTree(listOf(group)))
    }

    /** Hand-authored v36 structure; the neutral recipe comes from the retained v7 fixture,
     * not from the current Pro encoder. Field order also pins the earlier output bytes. */
    private fun earlierBevelWire(): String {
        val retained = InstrumentationRegistry.getInstrumentation().context.assets
            .open("pro02-legacy/prostore-v7.json").bufferedReader().use { it.readText() }
        val recipe = JSONObject(retained).getJSONArray("layers").getJSONObject(0).getString("edits")
        val layer = JSONObject("""
            {"uri":"content://fixture/legacy/pixel","name":"Golden pixels","x":0.5,"y":0.5,
             "scale":1,"opacity":1,"visible":true,"blend":"NORMAL","kind":"IMAGE",
             "aspect":1.3333333730697632,"sourceSize":{"width":320,"height":240},
             "sourcePlacement":{"id":"$placement","x":0.5,"y":0.5,"scale":1},
             "rotate":0,"effect":"NONE","effectAmount":0.5,
             "effectStack":{"version":2,"owner":"$layerId","scope":"LAYER_CONTENT","instances":[
               {"id":"$invertId","kind":"INVERT","amountBits":1056964608,"strength":255,"enabled":true},
               {"id":"$bevelId","kind":"INSET_BEVEL","amountBits":1056964608,"strength":255,"enabled":true,
                "bevelSource":{"placement":"$placement","source":{"width":320,"height":240,
                "sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","bytes":42}}},
               {"id":"$peerId","kind":"THRESHOLD","amountBits":1056964608,"strength":255,"enabled":false}]},
             "retouches":[]}
        """.trimIndent()).put("edits", recipe).put("layerId", layerId)
        return JSONObject("""
            {"version":36,"aspect":"SQUARE","sourceAspectRatio":1.3333333730697632,
             "canvasSize":{"width":320,"height":240},"background":"WHITE"}
        """.trimIndent()).put("layers", JSONArray().put(layer)).toString()
    }

    private fun stack(root: JSONObject) =
        root.getJSONArray("layers").getJSONObject(0).getJSONObject("effectStack")
    private fun effect(root: JSONObject, index: Int = 1) = stack(root).getJSONArray("instances").getJSONObject(index)
    private fun id(n: Int) = "14200000-0000-4000-8000-" + n.toString().padStart(12, '0')
}

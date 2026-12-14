package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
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
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class ProDisplaceCodecTest {
    private val size = ProPixelSize(320, 240)
    private val layerId = id(1)
    private val invertId = id(2)
    private val displacementId = id(3)
    private val peerId = id(4)
    private val maskId = id(5)
    private val placement = "displace-canonical-place"
    private val sourceLocator = "content://fixture/displace-codec/original"
    private val red = ProEffectBrightnessRange(160, 255, 0, ProEffectRangeChannel.RED)

    @Test fun native145KeepsSameInstanceFeaturesAndEarlierCanonicalBytes() {
        val predecessors = linkedMapOf(
            62 to earlierWire(ProDisplacementAxis.HORIZONTAL),
            119 to earlierWire(ProDisplacementAxis.VERTICAL))
        val horizontal = requireNotNull(ProStore.decode(predecessors.getValue(62)))
        val bevel = withBevelRange(horizontal)
        val styled = withStyleMask(bevel)
        // Current-codec predecessor controls supplement retained historical qualification;
        // they are not independently captured142/143/144 golden files.
        predecessors[142] = ProStore.encode(bevel)
        predecessors[143] = ProStore.encode(styled)
        predecessors[144] = withCarrier(predecessors.getValue(143), opaque())

        for ((version, oldWire) in predecessors) {
            assertEquals(version, JSONObject(oldWire).getInt("version"))
            val old = requireNotNull(ProStore.decode(oldWire))
            assertEquals("Earlier canonical bytes at $version", oldWire, ProStore.encode(old))
            assertEquals(5, stack(JSONObject(oldWire)).getInt("version"))
            val original = displacement(old)
            val copied = copiedMask(old, original)
            val changed = replace(old, original.copy(brightnessRange = red,
                maskId = copied.id, paintedMask = copied))
            val wire = ProStore.encode(changed)
            val root = JSONObject(wire)
            assertEquals(145, root.getInt("version"))
            assertEquals(5, stack(root).getInt("version"))
            assertEquals("RED", effect(root).getJSONObject("brightnessRange").getString("channel"))
            val decoded = requireNotNull(ProStore.decode(wire))
            assertEquals(changed, decoded)
            assertEquals(wire, ProStore.encode(decoded))
            assertEquals("Removing only the new instance fields restores $version bytes",
                oldWire, ProStore.encode(replace(decoded, original)))
            assertEquals(old.oraExternalText, decoded.oraExternalText)
            assertEquals(old.layerTree, decoded.layerTree)
            assertNull("The real earlier $version witness cannot license the new combination",
                ProStore.decode(JSONObject(wire).put("version", version).toString()))
            assertNull("An unrelated earlier $version witness cannot manufacture145",
                ProStore.decode(JSONObject(oldWire).put("version", 145).toString()))
        }

        for (axis in ProDisplacementAxis.entries) {
            val oldWire = earlierWire(axis)
            val old = requireNotNull(ProStore.decode(oldWire))
            val original = displacement(old)
            for (channel in ProEffectRangeChannel.entries) {
                val ranged = original.copy(brightnessRange = red.copy(channel = channel))
                val wire = assert145(replace(old, ranged))
                val encoded = effect(JSONObject(wire)).getJSONObject("brightnessRange")
                if (channel == ProEffectRangeChannel.BRIGHTNESS) assertFalse(encoded.has("channel"))
                else assertEquals(channel.name, encoded.getString("channel"))
                assertEquals(oldWire, ProStore.encode(replace(requireNotNull(ProStore.decode(wire)), original)))
            }
            val mask = copiedMask(old, original)
            val masked = original.copy(maskId = mask.id, paintedMask = mask)
            val both = masked.copy(brightnessRange = red)
            for (authored in listOf(masked, both, both.copy(enabled = false), both.copy(strength = 0),
                masked.copy(paintedMask = mask.copy(enabled = false)),
                original.copy(enabled = false, brightnessRange = red))) {
                val document = replace(old, authored)
                val wire = assert145(document)
                assertEquals(authored, displacement(requireNotNull(ProStore.decode(wire))))
                assertEquals(oldWire, ProStore.encode(replace(requireNotNull(ProStore.decode(wire)), original)))
            }
            assertEquals(145, JSONObject(ProStore.encode(replace(old,
                both.copy(brightnessRange = null)))).getInt("version"))
            assertEquals(145, JSONObject(ProStore.encode(replace(old,
                both.copy(paintedMask = mask.copy(refinedRange = null))))).getInt("version"))
        }

        val base = requireNotNull(ProStore.decode(predecessors.getValue(62)))
        val original = displacement(base)
        val rangeOnly = replace(base, original.copy(brightnessRange = red))
        val falseRange = JSONObject(ProStore.encode(rangeOnly))
        effect(falseRange, 0).put("brightnessRange", effect(falseRange).remove("brightnessRange"))
        assertNull("The range must be on the Displacement, not its Invert peer",
            ProStore.decode(falseRange.toString()))
        falseRange.put("version", 62)
        assertNotNull("The same separate point range is a valid earlier input", ProStore.decode(falseRange.toString()))

        val copied = copiedMask(base, original)
        val maskOnly = replace(base, original.copy(maskId = copied.id, paintedMask = copied))
        val falseMask = JSONObject(ProStore.encode(maskOnly))
        val moved = effect(falseMask).remove("filterMask") as JSONObject
        moved.put("effect", invertId)
        effect(falseMask, 0).put("filterMask", moved)
        assertNull("The copied refinement must be on the Displacement", ProStore.decode(falseMask.toString()))
        falseMask.put("version", 91)
        assertNotNull("The same separate point-mask copy is admitted at91", ProStore.decode(falseMask.toString()))

        val current = replace(base, original.copy(brightnessRange = red, maskId = copied.id, paintedMask = copied))
        for (bytes in listOf(byteArrayOf(), opaque(), ByteArray(262_144) { (it % 251).toByte() })) {
            val joined = current.copy(oraExternalText = ProOraExternalText.fromBytes(bytes))
            val wire = assert145(joined)
            val carrier = JSONObject(wire).getJSONObject("oraExternalText")
            assertEquals(setOf("path", "bytes"), carrier.keys().asSequence().toSet())
            assertEquals("metadata/external.txt", carrier.getString("path"))
            assertEquals(Base64.getEncoder().encodeToString(bytes), carrier.getString("bytes"))
            val decoded = requireNotNull(ProStore.decode(wire))
            assertArrayEquals(bytes, requireNotNull(decoded.oraExternalText).copyBytes())
            assertEquals(ProStore.encode(current), ProStore.encode(decoded.copy(oraExternalText = null)))
        }
        val native144 = requireNotNull(ProStore.decode(withCarrier(earlierWire(ProDisplacementAxis.HORIZONTAL), opaque())))
        for ((currentDocument, resetDocument) in listOf(current to native144, native144 to current)) {
            val wire = ProStore.encodeProject(currentDocument, resetDocument).toString(Charsets.UTF_8)
            val root = JSONObject(wire)
            assertEquals(if (currentDocument == current) 145 else 144, root.getInt("version"))
            assertEquals(if (resetDocument == current) 145 else 144,
                root.getJSONObject("resetDocument").getInt("version"))
            val reopened = requireNotNull(ProStore.decodeProject(wire))
            assertEquals(currentDocument, reopened.document)
            assertEquals(resetDocument, reopened.resetDocument)
        }
        val absent = requireNotNull(ProStore.decodeProject(ProStore.encode(current)))
        assertEquals(current, absent.document)
        assertEquals(current, absent.resetDocument)
        val canonicalEmpty = ProStore.encodeProject(current, ProDocument()).toString(Charsets.UTF_8)
        assertEquals("""{"empty":true,"aspect":"SQUARE","background":"WHITE"}""",
            JSONObject(canonicalEmpty).getJSONObject("resetDocument").toString())
        assertEquals(ProDocument(), requireNotNull(ProStore.decodeProject(canonicalEmpty)).resetDocument)
        val legacy = requireNotNull(ProStore.decode(retainedPhoto()))
        val legacyReset = requireNotNull(ProStore.decodeProject(
            ProStore.encodeProject(current, legacy).toString(Charsets.UTF_8)))
        assertEquals(legacy, legacyReset.resetDocument)
        val oldFallback = JSONObject(earlierWire(ProDisplacementAxis.HORIZONTAL))
            .put("resetDocument", JSONObject().put("version", 5).put("layers", JSONArray()))
        val earlierFallback = requireNotNull(ProStore.decodeProject(oldFallback.toString()))
        assertEquals(base, earlierFallback.document)
        assertEquals(base, earlierFallback.resetDocument)
    }

    @Test fun native145NamedRefusalKeepsHealthyWorkAndAllowsRecovery() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val isolated = Files.createTempDirectory(target.cacheDir.toPath(), "disp-codec-").toFile()
        val context = object : ContextWrapper(target) { override fun getFilesDir(): File = isolated }
        var failure: Throwable? = null
        try {
            val sourceFile = File(isolated, "original.png")
            val sourceBitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            try {
                sourceBitmap.setPixels(sourcePixels(), 0, 320, 0, 0, 320, 240)
                sourceFile.outputStream().use { assertTrue(sourceBitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { sourceBitmap.recycle() }
            val originalBytes = sourceFile.readBytes()
            val handAuthored = JSONObject(earlierWire(ProDisplacementAxis.HORIZONTAL))
            layer(handAuthored).put("uri", sourceLocator)
            effect(handAuthored).getJSONObject("displacementSource").getJSONObject("source")
                .put("sha256", digest(originalBytes)).put("bytes", originalBytes.size.toLong())
            val oldWire = withCarrier(handAuthored.toString(), opaque())
            val old = requireNotNull(ProStore.decode(oldWire))
            assertEquals(144, JSONObject(oldWire).getInt("version"))
            assertEquals(oldWire, ProStore.encode(old))
            val originalEffect = displacement(old)
            val mask = copiedMask(old, originalEffect)
            val current = replace(old, originalEffect.copy(brightnessRange = red,
                maskId = mask.id, paintedMask = mask))
            val wire = assert145(current)

            val malformed = refusalPayloads(current, old)
            val ordinary = current.copy(oraExternalText = null)
            val earlier = old.copy(oraExternalText = null)
            ordinaryResetRefusals(ordinary, earlier)
            byteCeilings(ordinary, earlier)
            copiedRangeBudget()
            assertEquals(current, ProStore.decode(wire))
            assertArrayEquals(originalBytes, sourceFile.readBytes())

            fun namedFile(name: String): File {
                val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
                return File(isolated, "gz_pro_projects/$key.gzpro")
            }
            val healthyName = "Displace healthy"
            val healthyFile = namedFile(healthyName)
            assertTrue(requireNotNull(healthyFile.parentFile).mkdirs())
            val healthyBytes = oldWire.toByteArray(Charsets.UTF_8)
            healthyFile.writeBytes(healthyBytes)
            val healthy = requireNotNull(ProStore.loadNamed(context, healthyName))
            assertEquals(ProjectKind.PRO, healthy.project.kind)
            assertEquals(healthyName, healthy.project.name)
            assertEquals(digest(healthyBytes), healthy.project.version)
            assertEquals(old, healthy.content.document)
            assertEquals(old, healthy.content.resetDocument)
            assertArrayEquals(healthyBytes, healthyFile.readBytes())
            assertPng(healthy.content.document, sourceFile, File(isolated, "before.png"),
                intArrayOf(Color.rgb(191, 127, 63), Color.rgb(64, 192, 128), Color.rgb(64, 192, 128)))

            // These small payloads cover different refusals; megabyte limits above are not retained here.
            assertTrue(malformed.size <= 10)
            malformed.forEachIndexed { index, (label, bytes) ->
                val badFile = namedFile("Displace bad $index")
                badFile.writeBytes(bytes)
                assertNull(label, ProStore.loadNamed(context, "Displace bad $index"))
                assertArrayEquals(label, bytes, badFile.readBytes())
                assertEquals("$label changed the healthy reference or content", healthy,
                    ProStore.loadNamed(context, healthyName))
                assertArrayEquals("$label changed healthy bytes", healthyBytes, healthyFile.readBytes())
                assertArrayEquals("$label changed the original PNG", originalBytes, sourceFile.readBytes())
            }

            val editable = requireNotNull(ProStore.loadNamed(context, healthyName))
            assertEquals(healthy, editable)
            val edited = replace(editable.content.document, displacement(current))
            val expectedBytes = ProStore.encodeProject(edited, editable.content.resetDocument)
            assertEquals(145, JSONObject(expectedBytes.toString(Charsets.UTF_8)).getInt("version"))
            val saved = ProStore.saveNamed(context, ProjectSaveIntent.Update(editable.project),
                edited, editable.content.resetDocument)
            assertTrue("Legitimate named Update must work after refused reads", saved is ProjectSaveResult.Saved)
            val savedRef = (saved as ProjectSaveResult.Saved).project
            assertEquals(healthy.project.copy(version = digest(expectedBytes)), savedRef)
            assertFalse(healthyBytes.contentEquals(expectedBytes))
            assertArrayEquals(expectedBytes, healthyFile.readBytes())
            val reopened = requireNotNull(ProStore.loadNamed(context, healthyName))
            assertEquals(savedRef, reopened.project)
            assertEquals(healthyName, reopened.project.name)
            assertEquals(edited, reopened.content.document)
            assertEquals(oldWire, ProStore.encode(reopened.content.resetDocument))
            val reopenedStack = requireNotNull(reopened.content.document.layers.single().effectStack)
            val oldStack = requireNotNull(old.layers.single().effectStack)
            assertEquals(oldStack.owner, reopenedStack.owner)
            assertEquals(listOf(invertId, displacementId, peerId), reopenedStack.effects.map { it.id })
            assertEquals(oldStack.effects[0], reopenedStack.effects[0])
            assertEquals(oldStack.effects[2], reopenedStack.effects[2])
            assertEquals(mask, reopenedStack.effects[1].paintedMask)
            assertEquals(red, reopenedStack.effects[1].brightnessRange)
            assertArrayEquals(opaque(), requireNotNull(reopened.content.document.oraExternalText).copyBytes())
            assertEquals(oldWire, ProStore.encode(replace(reopened.content.document, originalEffect)))
            // Original Red64 refuses160..255, but preceding Invert Red191 admits it.
            // Donor Red64 would also refuse: x156 must still sample the other strip.
            // Feather1 at x159 gives coverage191, mixing (191,127,63) toward (64,192,128).
            assertPng(reopened.content.document, sourceFile, File(isolated, "after.png"),
                intArrayOf(Color.rgb(191, 127, 63), Color.rgb(64, 192, 128), Color.rgb(96, 176, 112)))
            assertArrayEquals(originalBytes, sourceFile.readBytes())
            assertArrayEquals(expectedBytes, healthyFile.readBytes())
            malformed.forEachIndexed { index, (_, bytes) ->
                assertArrayEquals(bytes, namedFile("Displace bad $index").readBytes())
            }
        } catch (problem: Throwable) {
            failure = problem
            throw problem
        } finally {
            val cleanup = runCatching { check(isolated.deleteRecursively()) }.exceptionOrNull()
            if (cleanup != null) {
                val primary = failure
                if (primary == null) throw cleanup
                primary.addSuppressed(cleanup)
            }
        }
    }

    private fun refusalPayloads(current: ProDocument, native144: ProDocument): List<Pair<String, ByteArray>> {
        val wire = ProStore.encode(current)
        val oldWire = ProStore.encode(native144)
        val named = mutableListOf<Pair<String, ByteArray>>()
        fun reject(label: String, keepNamed: Boolean = false, change: (JSONObject) -> Unit) {
            val raw = JSONObject(wire)
            change(raw)
            val payload = raw.toString()
            assertNull(label, ProStore.decodeProject(payload))
            assertEquals("Valid work remains decodable after $label", current, ProStore.decode(wire))
            if (keepNamed) named += label to payload.toByteArray(Charsets.UTF_8)
        }
        reject("New combination cannot be downgraded despite a real ORA144 carrier", true) { it.put("version", 144) }
        reject("Unknown future native version") { it.put("version", 146) }
        reject("Fractional native version") { it.put("version", 145.5) }
        reject("Foreign effect owner") { stack(it).put("owner", id(90)) }
        reject("Spatial and mask source identities must agree", true) {
            effect(it).getJSONObject("filterMask").getJSONObject("source").put("sha256", "b".repeat(64))
        }
        reject("Copied mask effect identity remains bound") {
            effect(it).getJSONObject("filterMask").put("effect", invertId)
        }
        reject("Mask and effect IDs cannot collide") { effect(it).getJSONObject("filterMask").put("id", displacementId) }
        reject("Range endpoints stay strictly ordered") { effect(it).getJSONObject("brightnessRange").put("minimum", 255) }
        reject("Brightness uses its canonical absent channel field") {
            effect(it).getJSONObject("brightnessRange").put("channel", "BRIGHTNESS")
        }
        reject("Copied bits require their retained refinement") {
            effect(it).getJSONObject("filterMask").remove("colorRangeRefinement")
        }
        val fixed = ProPaintedMaskAttachment(current.canvasAspectRatio,
            ProMaskArtboardPose.photo(current.layers.single()))
        reject("Spatial copied bases remain source linked", true) {
            effect(it).getJSONObject("filterMask").put("fixedRangeAttachment",
                ProPaintedMaskAttachmentCodec.encode(fixed))
        }
        val pointFixed = JSONObject(wire)
        val moved = effect(pointFixed).remove("filterMask") as JSONObject
        moved.put("effect", invertId).put("fixedRangeAttachment", ProPaintedMaskAttachmentCodec.encode(fixed))
        effect(pointFixed, 0).put("filterMask", moved)
        assertNotNull("The same fixed base is legal on the point peer while Displacement retains its range",
            ProStore.decode(pointFixed.toString()))
        reject("Only one Displacement instance is admitted") {
            val duplicate = JSONObject(effect(it).toString()).put("id", id(80))
            duplicate.getJSONObject("filterMask").put("id", id(81)).put("effect", id(80))
            stack(it).getJSONArray("instances").put(duplicate)
        }

        val featureless = JSONObject(oldWire).put("version", 145)
        layer(featureless).remove("effectStack")
        assertNull("Featureless current145 cannot borrow ORA144", ProStore.decode(featureless.toString()))
        val badReset145 = JSONObject(oldWire).put("version", 145)
        for (value in listOf<Any>(JSONObject(), false, "ignored", JSONObject.NULL, JSONArray())) {
            reject("Unreadable current145 Reset: " + value.javaClass.simpleName,
                value is JSONObject && value.length() == 0) { it.put("resetDocument", value) }
        }
        reject("A stamped empty145 Reset cannot take legacy fallback", true) {
            it.put("resetDocument", JSONObject().put("empty", true).put("version", 145))
        }
        reject("A featureless145 Reset must not fall back", true) { it.put("resetDocument", featureless) }
        reject("Separate old features do not justify145 Reset", true) { it.put("resetDocument", badReset145) }
        reject("Featureless current145 cannot fall back to valid144 Reset", true) {
            layer(it).remove("effectStack")
            it.put("resetDocument", JSONObject(oldWire))
        }
        val inverse = JSONObject(oldWire).put("resetDocument", badReset145)
        assertNull("Malformed145 Reset is refused below a valid144 current", ProStore.decodeProject(inverse.toString()))
        named += "Malformed145 Reset under144" to inverse.toString().toByteArray(Charsets.UTF_8)

        for (payload in listOf(wire.dropLast(1) + ",\"version\":145}", wire + "{}")) {
            assertNull("Duplicate or trailing modern input", ProStore.decodeProject(payload))
            assertNull(ProStore.decode(payload))
        }
        reject("Noncanonical ORA Base64 remains refused at145") {
            it.getJSONObject("oraExternalText").put("bytes", "YQ")
        }
        reject("ORA's fixed path remains enforced at145") {
            it.getJSONObject("oraExternalText").put("path", "metadata/other.txt")
        }
        reject("ORA byte budget remains enforced at145") {
            it.getJSONObject("oraExternalText").put("bytes", Base64.getEncoder().encodeToString(ByteArray(262_145)))
        }
        assertEquals(144, JSONObject(oldWire).getInt("version"))
        assertEquals(native144, ProStore.decode(oldWire))
        return named
    }

    private fun ordinaryResetRefusals(current: ProDocument, earlier: ProDocument) {
        val wire = ProStore.encode(current)
        val oldWire = ProStore.encode(earlier)
        assertEquals(145, JSONObject(wire).getInt("version"))
        assertEquals(62, JSONObject(oldWire).getInt("version"))
        assertFalse(JSONObject(wire).has("oraExternalText"))
        assertFalse(JSONObject(oldWire).has("oraExternalText"))
        // No ORA witness can accidentally enable the older strict-envelope predicate here.
        for (value in listOf<Any>(JSONObject(), false, "ignored", JSONObject.NULL, JSONArray())) {
            val raw = JSONObject(wire).put("resetDocument", value)
            assertNull("Ordinary145 refuses unreadable Reset: " + value.javaClass.simpleName,
                ProStore.decodeProject(raw.toString()))
        }
        val valid = JSONObject(oldWire).put("resetDocument", JSONObject(wire))
        val decoded = requireNotNull(ProStore.decodeProject(valid.toString()))
        assertEquals(earlier, decoded.document)
        assertEquals(current, decoded.resetDocument)
        val featureless = JSONObject(wire)
        layer(featureless).remove("effectStack")
        assertNull("Ordinary145 Reset cannot fall back beneath an earlier non-ORA current",
            ProStore.decodeProject(JSONObject(oldWire).put("resetDocument", featureless).toString()))
        assertEquals(current, ProStore.decode(wire))
        assertEquals(earlier, ProStore.decode(oldWire))
    }

    private fun byteCeilings(current: ProDocument, earlier: ProDocument) {
        val wire = ProStore.encode(current)
        val oldWire = ProStore.encode(earlier)
        assertEquals(145, JSONObject(wire).getInt("version"))
        assertEquals(62, JSONObject(oldWire).getInt("version"))
        assertFalse(JSONObject(wire).has("oraExternalText"))
        assertFalse(JSONObject(oldWire).has("oraExternalText"))
        // Sequential scopes keep large envelopes out of the named-record corpus.
        run {
            val atLimit = padded(wire, 3_000_000)
            assertTrue(atLimit.length < 3_000_000)
            assertEquals(current, ProStore.decode(atLimit))
            val validCurrent = requireNotNull(ProStore.decodeProject(
                JSONObject(atLimit).put("resetDocument", JSONObject(oldWire)).toString()))
            assertEquals(current, validCurrent.document)
            assertEquals(earlier, validCurrent.resetDocument)
            val validReset = requireNotNull(ProStore.decodeProject(
                JSONObject(oldWire).put("resetDocument", JSONObject(atLimit)).toString()))
            assertEquals(earlier, validReset.document)
            assertEquals(current, validReset.resetDocument)
            val over = padded(wire, 3_000_001)
            assertTrue(over.length < 3_000_000)
            assertNull("Ordinary145 document ceiling counts UTF-8 bytes", ProStore.decode(over))
            assertNull("Ordinary145 current ceiling inside an envelope counts UTF-8",
                ProStore.decodeProject(JSONObject(over).put("resetDocument", JSONObject(oldWire)).toString()))
            assertNull("Ordinary145 Reset ceiling beneath an earlier non-ORA current counts UTF-8",
                ProStore.decodeProject(JSONObject(oldWire).put("resetDocument", JSONObject(over)).toString()))
        }
        // Isolate each side of current145 OR Reset145; the other document is non-ORA62.
        for (currentIs145 in listOf(true, false)) {
            val currentWire = padded(if (currentIs145) wire else oldWire, 3_000_000)
            val resetWire = padded(if (currentIs145) oldWire else wire, 3_000_000)
            val root = JSONObject(currentWire).put("resetDocument", JSONObject(resetWire)).toString()
            val padding = 6_000_512 - root.toByteArray(Charsets.UTF_8).size
            assertTrue(padding >= 0)
            val exactProject = root + " ".repeat(padding)
            assertEquals(6_000_512, exactProject.toByteArray(Charsets.UTF_8).size)
            assertTrue(exactProject.length < 6_000_512)
            val decoded = requireNotNull(ProStore.decodeProject(exactProject))
            assertEquals(if (currentIs145) current else earlier, decoded.document)
            assertEquals(if (currentIs145) earlier else current, decoded.resetDocument)
            assertNull("The strict145 envelope ceiling applies in either position: current145=" + currentIs145,
                ProStore.decodeProject(exactProject + " "))
        }
    }

    private fun padded(wire: String, bytes: Int): String {
        val root = JSONObject(wire).put("padding", "")
        val remaining = bytes - root.toString().toByteArray(Charsets.UTF_8).size
        require(remaining > 0)
        root.put("padding", "é".repeat(remaining / 2) + if (remaining % 2 == 0) "" else "x")
        return root.toString().also { assertEquals(bytes, it.toByteArray(Charsets.UTF_8).size) }
    }

    private fun copiedRangeBudget() {
        val atLimit = budgetDocument(1500, photo = true, copy = true)
        assertTrue(ProMath.valid(atLimit))
        val atWire = assert145(atLimit)
        assertEquals(atLimit, ProStore.decode(atWire))
        val oneCopy = budgetDocument(1501, photo = false, copy = true)
        val photoOnly = budgetDocument(1501, photo = true, copy = false)
        val photoWire = ProStore.encode(photoOnly)
        val over = JSONObject(ProStore.encode(oneCopy))
        layer(over).put("paintedMask", layer(JSONObject(photoWire)).getJSONObject("paintedMask"))
        assertNull("The photo and its independent copied filter base total3,002,000 samples",
            ProStore.decode(over.toString()))
        val filter = effect(over, 0).getJSONObject("filterMask")
        filter.remove("colorRange")
        filter.remove("colorRangeRefinement")
        val recovered = requireNotNull(ProStore.decode(over.toString()))
        assertEquals(photoOnly, recovered)
        assertEquals(photoWire, ProStore.encode(recovered))
    }

    private fun budgetDocument(width: Int, photo: Boolean, copy: Boolean): ProDocument {
        val dimensions = ProPixelSize(width, 1000)
        val image = ProImageGeometry.recordImport(
            ProLayer("content://fixture/displace-budget", layerId = layerId), dimensions, placementId = placement)
        val source = ProMaskSourceRef("a".repeat(64), 42L, dimensions)
        val selection = ProColorRangeMask(dimensions, ProColorRangeSettings(tolerance = 0),
            listOf(ProColorRangePick(0, 0, ProColorRangeOperation.ADD)),
            ByteArray(ProColorRangeMask.byteCount(dimensions)).apply { this[0] = 1 })
        val refinement = ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)
        val mask = ProPaintedEffectMask(maskId, displacementId, layerId, placement, source,
            refinedRange = if (copy) ProEffectMaskRange(selection, refinement) else null)
        val effect = ProEffectInstance(displacementId, ProPixelEffect.NONE,
            maskId = mask.id, paintedMask = mask, displacement = ProDisplacement(placement, source),
            brightnessRange = red)
        val layer = image.copy(
            paintedMask = if (photo) ProPaintedMask(id(6), layerId, placement, source, enabled = false,
                colorRange = selection, colorRangeRefinement = refinement) else null,
            effectStack = ProEffectStack(requireNotNull(image.effectOwner()), listOf(effect)))
        return ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = dimensions)
    }

    // A controlled file loader supplies pixels for the synthetic content identity; no provider is exercised.
    private fun assertPng(document: ProDocument, source: File, output: File, expected: IntArray) {
        val raster = ProRaster.renderWithLoader(document, 320, 240, preview = false) { image, _, _ ->
            assertEquals(sourceLocator, image.uri)
            requireNotNull(BitmapFactory.decodeFile(source.path))
        }
        try {
            assertEquals(320, raster.width)
            assertEquals(240, raster.height)
            output.outputStream().use { assertTrue(raster.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { raster.recycle() }
        val decoded = requireNotNull(BitmapFactory.decodeFile(output.path))
        try {
            assertEquals(320, decoded.width)
            assertEquals(240, decoded.height)
            assertArrayEquals(expected, intArrayOf(
                decoded.getPixel(8, 120), decoded.getPixel(156, 120), decoded.getPixel(159, 120)))
            val pixels = IntArray(320 * 240)
            decoded.getPixels(pixels, 0, 320, 0, 0, 320, 240)
            assertTrue("Decoded PNG retains the original opaque alpha", pixels.all { it ushr 24 == 255 })
        } finally { decoded.recycle() }
    }

    private fun copiedMask(document: ProDocument, instance: ProEffectInstance): ProPaintedEffectMask {
        val source = requireNotNull(instance.displacement).source
        val selection = ProColorRangeMask.build(size, sourcePixels(), ProColorRangeSettings(tolerance = 0),
            listOf(ProColorRangePick(8, 120, ProColorRangeOperation.ADD))) {}
        assertEquals(160 * 240, selection.selectedPixels)
        return ProPaintedEffectMask(maskId, instance.id, layerId, placement, source,
            refinedRange = ProEffectMaskRange(selection,
                ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)))
            .also { assertEquals(document.layers.single().nativePlacementId, it.placementId) }
    }

    private fun withBevelRange(document: ProDocument): ProDocument {
        val source = requireNotNull(displacement(document).displacement).source
        val bevel = ProEffectInstance(id(7), ProPixelEffect.NONE,
            insetBevel = ProInsetBevel(placement, source),
            brightnessRange = ProEffectBrightnessRange(20, 90, 0, ProEffectRangeChannel.RED))
        val image = document.layers.single()
        val stack = requireNotNull(requireNotNull(image.effectStack).append(bevel))
        return document.copy(layers = listOf(image.copy(effectStack = stack)))
    }

    private fun withStyleMask(document: ProDocument): ProDocument {
        val groupId = id(10)
        val styleId = id(11)
        val mask = ProGroupMask(id(12), groupId, size, effectId = styleId,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .05f, 128))))
        val style = ProEffectInstance(styleId, ProPixelEffect.NONE, amount = ProGroupStroke.amount(2),
            maskId = mask.id, groupMask = mask, groupOuterStroke = ProGroupStrokeColor.WHITE)
        val group = ProLayerNode.Group(groupId, "Displacement parent", listOf(ProLayerNode.Layer(layerId)),
            effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(style)))
        return document.copy(layerTree = ProLayerTree(listOf(group)))
    }

    private fun assert145(document: ProDocument): String = ProStore.encode(document).also { wire ->
        assertEquals(145, JSONObject(wire).getInt("version"))
        assertEquals(5, stack(JSONObject(wire)).getInt("version"))
        assertEquals(document, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
    }

    private fun replace(document: ProDocument, instance: ProEffectInstance): ProDocument {
        val image = document.layers.single()
        return document.copy(layers = listOf(image.copy(effectStack =
            requireNotNull(requireNotNull(image.effectStack).replace(instance)))))
    }

    private fun displacement(document: ProDocument): ProEffectInstance =
        requireNotNull(document.layers.single().effectStack).effects.single { it.id == displacementId }

    /** Independent62/119 structure. Only the neutral recipe is read from the retained v7 asset. */
    private fun earlierWire(axis: ProDisplacementAxis): String {
        val recipe = JSONObject(retainedPhoto()).getJSONArray("layers").getJSONObject(0).getString("edits")
        val record = JSONObject("""
            {"id":"$displacementId","kind":"DISPLACEMENT","amountBits":1065353216,
             "strength":255,"enabled":true,"displacementSource":{"placement":"$placement",
             "source":{"width":320,"height":240,"sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","bytes":42}}}
        """.trimIndent())
        if (axis == ProDisplacementAxis.VERTICAL) record.getJSONObject("displacementSource").put("axis", "VERTICAL")
        val effects = JSONArray()
            .put(JSONObject("""{"id":"$invertId","kind":"INVERT","amountBits":1056964608,"strength":255,"enabled":true}"""))
            .put(record)
            .put(JSONObject("""{"id":"$peerId","kind":"THRESHOLD","amountBits":1056964608,"strength":255,"enabled":false}"""))
        val image = JSONObject("""
            {"uri":"content://fixture/legacy/pixel","name":"Golden pixels","x":0.5,"y":0.5,
             "scale":1,"opacity":1,"visible":true,"blend":"NORMAL","kind":"IMAGE",
             "aspect":1.3333333730697632,"sourceSize":{"width":320,"height":240},
             "sourcePlacement":{"id":"$placement","x":0.5,"y":0.5,"scale":1},
             "rotate":0,"effect":"NONE","effectAmount":0.5}
        """.trimIndent()).put("effectStack", JSONObject().put("version", 5).put("owner", layerId)
            .put("scope", "LAYER_CONTENT").put("instances", effects))
            .put("retouches", JSONArray()).put("edits", recipe).put("layerId", layerId)
        return JSONObject().put("version", if (axis == ProDisplacementAxis.HORIZONTAL) 62 else 119)
            .put("aspect", "SQUARE").put("sourceAspectRatio", 1.3333333730697632)
            .put("canvasSize", JSONObject().put("width", 320).put("height", 240))
            .put("background", "WHITE").put("layers", JSONArray().put(image)).toString()
    }

    /** Insert the144 member in canonical position; the supplied base may be a current-codec control. */
    private fun withCarrier(wire: String, bytes: ByteArray): String {
        val original = JSONObject(wire)
        val result = JSONObject()
        for (key in original.keys().asSequence()) {
            if (key == "background") result.put("oraExternalText",
                JSONObject().put("path", "metadata/external.txt")
                    .put("bytes", Base64.getEncoder().encodeToString(bytes)))
            result.put(key, if (key == "version") 144 else original.get(key))
        }
        return result.toString()
    }

    private fun sourcePixels(): IntArray = IntArray(320 * 240) { index ->
        if (index % 320 < 160) Color.rgb(64, 128, 192) else Color.rgb(191, 63, 127)
    }

    private fun opaque(): ByteArray = "Displacement custody\n\u0000 café\n".toByteArray(Charsets.UTF_8)
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun retainedPhoto(): String = InstrumentationRegistry.getInstrumentation().context.assets
        .open("pro02-legacy/prostore-v7.json").bufferedReader().use { it.readText() }
    private fun layer(root: JSONObject): JSONObject = root.getJSONArray("layers").getJSONObject(0)
    private fun stack(root: JSONObject): JSONObject = layer(root).getJSONObject("effectStack")
    private fun effect(root: JSONObject, index: Int = 1): JSONObject =
        stack(root).getJSONArray("instances").getJSONObject(index)
    private fun id(number: Int): String = "14500000-0000-4000-8000-" + number.toString().padStart(12, '0')
}

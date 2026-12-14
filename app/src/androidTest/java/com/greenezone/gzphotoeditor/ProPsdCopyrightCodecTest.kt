package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Independent native envelopes and literal PSD resources; mounted recovery lives in the UI fixture. */
@RunWith(AndroidJUnit4::class)
class ProPsdCopyrightCodecTest {
    private val size = ProPixelSize(320, 240)
    private val layerId = id(1)
    private val displacementId = id(3)
    private val placement = "copyright-canonical-place"
    private val sourceLocator = "content://fixture/copyright-codec/original"
    private val rawName = byteArrayOf(0, -1, 65)

    @Test
    fun native146KeepsDistinctCopyrightAndEarlierCanonicalBytes() {
        // These envelopes are independently assembled, not snapshots made by the writer under test.
        val predecessors = linkedMapOf(
            8 to plainNativeWire(),
            62 to earlierWire(),
            119 to earlierWire(vertical = true),
            143 to styleWire(),
            144 to oraWire(styleWire()),
            145 to rangedWire(oraWire(styleWire()))
        )
        val values = listOf(
            ProPsdCopyright.fromBytes(byteArrayOf(), false),
            ProPsdCopyright.fromBytes(rawName, true),
            ProPsdCopyright.fromBytes(ByteArray(255) { it.toByte() }, false)
        )
        assertEquals(1034, ProPsdCopyright.RESOURCE_ID)
        assertEquals(255, ProPsdCopyright.MAX_NAME_BYTES)
        for ((version, oldWire) in predecessors) {
            assertEquals(version, JSONObject(oldWire).getInt("version"))
            val old = requireNotNull(ProStore.decode(oldWire))
            assertNull(old.psdCopyright)
            assertEquals("Earlier canonical bytes at $version", oldWire, ProStore.encode(old))
            for (value in values) {
                val changed = old.copy(psdCopyright = value)
                assertTrue(ProMath.valid(changed))
                val encoded = ProStore.encode(changed)
                val root = JSONObject(encoded)
                assertEquals(146, root.getInt("version"))
                val member = root.getJSONObject("psdCopyright")
                assertEquals(setOf("name", "copyrighted"), member.keys().asSequence().toSet())
                assertTrue(member.get("copyrighted") is Boolean)
                assertEquals(value.copyrighted, member.getBoolean("copyrighted"))
                assertEquals(Base64.getEncoder().encodeToString(value.copyNameBytes()), member.getString("name"))
                assertEquals(value.nameByteCount, Base64.getDecoder().decode(member.getString("name")).size)
                val reopened = requireNotNull(ProStore.decode(encoded))
                assertEquals(changed, reopened)
                assertEquals(encoded, ProStore.encode(reopened))
                assertArrayEquals(value.copyNameBytes(), requireNotNull(reopened.psdCopyright).copyNameBytes())
                assertEquals("Removing only copyright restores native$version bytes",
                    oldWire, ProStore.encode(reopened.copy(psdCopyright = null)))
                assertEquals(old.oraExternalText, reopened.oraExternalText)
                assertEquals(old.layerTree, reopened.layerTree)
                assertEquals(old.layers.single().effectStack, reopened.layers.single().effectStack)
            }
        }
        val earlier = requireNotNull(ProStore.decode(earlierWire()))
        val current = requireNotNull(ProStore.decode(copyrightWire(predecessors.getValue(145), rawName, false)))
        val reset = requireNotNull(ProStore.decode(copyrightWire(predecessors.getValue(144), byteArrayOf(82), true)))
        for ((left, right) in listOf(current to reset, reset to current, current to earlier, earlier to reset)) {
            val encoded = ProStore.encodeProject(left, right).toString(Charsets.UTF_8)
            val root = JSONObject(encoded)
            assertEquals(if (left.psdCopyright == null) 62 else 146, root.getInt("version"))
            assertEquals(if (right.psdCopyright == null) 62 else 146,
                root.getJSONObject("resetDocument").getInt("version"))
            val reopened = requireNotNull(ProStore.decodeProject(encoded))
            assertEquals(left, reopened.document)
            assertEquals(right, reopened.resetDocument)
            assertEquals(left.psdCopyright, reopened.document.psdCopyright)
            assertEquals(right.psdCopyright, reopened.resetDocument.psdCopyright)
        }
        val absentReset = requireNotNull(ProStore.decodeProject(copyrightWire(earlierWire(), rawName, false)))
        assertEquals(absentReset.document, absentReset.resetDocument)
        assertFalse(requireNotNull(absentReset.document.psdCopyright).copyrighted)
        val emptyWire = ProStore.encodeProject(current, ProDocument()).toString(Charsets.UTF_8)
        assertEquals("""{"empty":true,"aspect":"SQUARE","background":"WHITE"}""",
            JSONObject(emptyWire).getJSONObject("resetDocument").toString())
        assertEquals(ProDocument(), requireNotNull(ProStore.decodeProject(emptyWire)).resetDocument)
        val legacy = requireNotNull(ProStore.decode(retainedPhoto()))
        val withLegacy = requireNotNull(ProStore.decodeProject(
            ProStore.encodeProject(current, legacy).toString(Charsets.UTF_8)))
        assertEquals(legacy, withLegacy.resetDocument)
        assertNull(withLegacy.resetDocument.psdCopyright)
    }

    @Test
    fun native146RejectsMalformedOwnershipAndKeepsHealthyNamedRecovery() {
        val ordinary = earlierWire()
        val wire = copyrightWire(ordinary, rawName, false)
        val current = requireNotNull(ProStore.decode(wire))
        val earlier = requireNotNull(ProStore.decode(ordinary))
        val named = refusalPayloads(wire, ordinary)
        byteCeilings(wire, ordinary, current, earlier)
        isolated { context, directory ->
            emptyOwnership(context, current)
            val source = File(directory, "original.png")
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(47, 101, 193))
                source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            val originalBytes = source.readBytes()
            val plain = JSONObject(plainNativeWire())
            layer(plain).put("uri", sourceLocator)
            val healthyCurrent = copyrightWire(plain.toString(), rawName, false)
            val healthyReset = copyrightWire(plain.toString(), byteArrayOf(82), true)
            val healthyBytes = JSONObject(healthyCurrent).put("resetDocument", JSONObject(healthyReset))
                .toString().toByteArray(Charsets.UTF_8)
            val name = "Copyright healthy"
            val healthyFile = namedFile(directory, name)
            assertTrue(requireNotNull(healthyFile.parentFile).mkdirs())
            healthyFile.writeBytes(healthyBytes)
            val healthy = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(ProjectKind.PRO, healthy.project.kind)
            assertEquals(name, healthy.project.name)
            assertEquals(digest(healthyBytes), healthy.project.version)
            assertFalse(requireNotNull(healthy.content.document.psdCopyright).copyrighted)
            assertTrue(requireNotNull(healthy.content.resetDocument.psdCopyright).copyrighted)
            assertArrayEquals(rawName, requireNotNull(healthy.content.document.psdCopyright).copyNameBytes())
            assertArrayEquals(byteArrayOf(82), requireNotNull(healthy.content.resetDocument.psdCopyright).copyNameBytes())
            assertPng(healthy.content.document, source, 255)
            assertTrue(named.size <= 10)
            named.forEachIndexed { index, (label, bytes) ->
                val badName = "Copyright bad $index"
                val bad = namedFile(directory, badName)
                bad.writeBytes(bytes)
                assertNull(label, ProStore.loadNamed(context, badName))
                assertArrayEquals(label, bytes, bad.readBytes())
                assertEquals("$label changed the healthy reference or content", healthy, ProStore.loadNamed(context, name))
                assertArrayEquals("$label changed healthy bytes", healthyBytes, healthyFile.readBytes())
                assertArrayEquals("$label changed original pixels", originalBytes, source.readBytes())
            }
            val recovered = requireNotNull(ProStore.loadNamed(context, name))
            val edited = recovered.content.document.copy(
                layers = recovered.content.document.layers.map { it.copy(opacity = .5f) },
                psdCopyright = ProPsdCopyright.fromBytes(byteArrayOf(67), true),
                background = ProBackground.TRANSPARENT)
            val expectedBytes = ProStore.encodeProject(edited, recovered.content.resetDocument)
            val saved = ProStore.saveNamed(context, ProjectSaveIntent.Update(recovered.project),
                edited, recovered.content.resetDocument)
            assertTrue("Named Update must remain available after refused reads", saved is ProjectSaveResult.Saved)
            val reference = (saved as ProjectSaveResult.Saved).project
            assertEquals(healthy.project.copy(version = digest(expectedBytes)), reference)
            assertArrayEquals(expectedBytes, healthyFile.readBytes())
            val reopened = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(reference, reopened.project)
            assertEquals(edited, reopened.content.document)
            assertEquals(healthy.content.resetDocument, reopened.content.resetDocument)
            assertArrayEquals(byteArrayOf(67), requireNotNull(reopened.content.document.psdCopyright).copyNameBytes())
            assertArrayEquals(byteArrayOf(82), requireNotNull(reopened.content.resetDocument.psdCopyright).copyNameBytes())
            assertPng(reopened.content.document, source, 128)
            assertArrayEquals(originalBytes, source.readBytes())
        }
    }

    @Test
    fun psdCopyrightAdaptersPreserveOnlyValidCurrentCarrier() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val valid = listOf(
            RawResource(1034, byteArrayOf(), byteArrayOf(0)) to false,
            RawResource(1034, rawName, byteArrayOf(1)) to false,
            RawResource(1034, ByteArray(255) { it.toByte() }, byteArrayOf(0)) to true
        )
        for ((entry, masked) in valid) {
            val original = external(listOf(entry), masked)
            val unchanged = original.copyOf()
            val decoded = ProPsdCodec.read(ByteArrayInputStream(original))
            val plan = ProPsdNativeBridge.prepareImport(decoded, "Copyright input")
            assertNote(plan.review, IMPORT_KEPT)
            assertFalse(plan.review.any { it.recordName == RECORD && it.detail == SOURCE_ONLY })
            val batch = ProOraSourceStore(context).stage(plan.assets) {}
            var failure: Throwable? = null
            try {
                val imported = plan.materialize(context, batch.uris)
                assertEquals(1, imported.layers.size)
                assertEquals(id(20), imported.layers.single().layerId)
                assertEquals(masked, imported.layers.single().paintedMask?.importedPixelMask != null)
                if (masked) assertArrayEquals(maskSamples(),
                    requireNotNull(imported.layers.single().paintedMask?.importedPixelMask).copySamples())
                val carrier = requireNotNull(imported.psdCopyright)
                assertEquals(entry.payload.single() == 1.toByte(), carrier.copyrighted)
                assertArrayEquals(entry.name, carrier.copyNameBytes())
                assertEquals(146, JSONObject(ProStore.encode(imported)).getInt("version"))
                assertNull(imported.oraExternalText)
                assertNull(imported.layers.single().effectStack)
                assertNull(imported.layers.single().precisionPng16)
                val reset = imported.copy(psdCopyright = ProPsdCopyright.fromBytes(byteArrayOf(82),
                    !carrier.copyrighted))
                val saved = requireNotNull(ProStore.decodeProject(
                    ProStore.encodeProject(imported, reset).toString(Charsets.UTF_8)))
                assertEquals(imported, saved.document)
                assertEquals(reset, saved.resetDocument)
                val before = ProStore.encodeProject(saved.document, saved.resetDocument)
                val psd = ProPsdNativeBridge.prepareExport(context, saved.document, "Copyright output", id(20))
                assertNote(psd.review, PSD_KEPT)
                assertFalse("The PSD shared snapshot must not inherit the ORA-only omission",
                    psd.review.any { it.recordName == RECORD && it.detail == ORA_OMITTED })
                val bytes = ByteArrayOutputStream().also { ProPsdCodec.write(psd.document, it) }.toByteArray()
                val resources = inspectResources(bytes)
                assertEquals(setOf(1034, 1039, 1069), resources.map { it.id }.toSet())
                val emitted = resources.single { it.id == 1034 }
                assertArrayEquals(entry.name, emitted.name)
                assertArrayEquals(entry.payload, emitted.payload)
                assertFalse("Reset's different original resource name must not leak into Current export",
                    emitted.name.contentEquals(byteArrayOf(82)))
                val outputLayer = psd.document.layers.single()
                assertEquals(masked, outputLayer.userMask != null)
                assertArrayEquals(ByteArray(256) { 47 }, outputLayer.pixels.copyPlane(0))
                assertArrayEquals(ByteArray(256) { 101 }, outputLayer.pixels.copyPlane(1))
                assertArrayEquals(ByteArray(256) { 193.toByte() }, outputLayer.pixels.copyPlane(2))
                assertArrayEquals(ByteArray(256) { -1 }, outputLayer.pixels.copyPlane(-1))
                val ora = ProOraInterop.prepareExport(context, saved.document, "Copyright ORA", id(20))
                assertNote(ora.notes, ORA_OMITTED)
                val archive = ByteArrayOutputStream().also { ProOraArchive.write(ora, it) }.toByteArray()
                val entries = zipEntries(archive)
                assertEquals(setOf("metadata/gz-loss-report.txt"),
                    entries.keys.filter { it.startsWith("metadata/") }.toSet())
                assertTrue(entries.getValue("metadata/gz-loss-report.txt").toString(Charsets.UTF_8).contains(ORA_OMITTED))
                assertArrayEquals(before, ProStore.encodeProject(saved.document, saved.resetDocument))
                assertArrayEquals(unchanged, original)
            } catch (caught: Throwable) { failure = caught; throw caught }
            finally {
                try { batch.discardUnadopted() }
                catch (cleanup: Throwable) { if (failure != null) failure.addSuppressed(cleanup) else throw cleanup }
            }
        }

        val malformed = listOf(byteArrayOf(), byteArrayOf(2), byteArrayOf(-1), byteArrayOf(0, 1))
        for ((index, payload) in malformed.withIndex()) {
            val bytes = external(listOf(RawResource(1034, rawName, payload)), masked = index % 2 == 1)
            val unchanged = bytes.copyOf()
            val source = ProPsdCodec.read(ByteArrayInputStream(bytes))
            assertArrayEquals(payload, source.resources.single().dataBytes())
            val plan = ProPsdNativeBridge.prepareImport(source, "Unsupported copyright")
            assertNote(plan.review, COPYRIGHT_SOURCE_ONLY)
            assertFalse(plan.review.any { it.recordName == RECORD && it.detail == IMPORT_KEPT })
            val batch = ProOraSourceStore(context).stage(plan.assets) {}
            var failure: Throwable? = null
            try {
                val document = plan.materialize(context, batch.uris)
                assertNull(document.psdCopyright)
                val wire = ProStore.encode(document)
                assertFalse(JSONObject(wire).has("psdCopyright"))
                assertTrue(JSONObject(wire).getInt("version") < 146)
                val exported = ProPsdNativeBridge.prepareExport(context, document, "Unsupported output", id(20))
                val output = ByteArrayOutputStream().also { ProPsdCodec.write(exported.document, it) }.toByteArray()
                assertFalse(inspectResources(output).any { it.id == 1034 })
                assertFalse(exported.review.any { it.recordName == RECORD })
                assertArrayEquals(unchanged, bytes)
            } catch (caught: Throwable) { failure = caught; throw caught }
            finally {
                try { batch.discardUnadopted() }
                catch (cleanup: Throwable) { if (failure != null) failure.addSuppressed(cleanup) else throw cleanup }
            }
        }
        val absent = ProPsdNativeBridge.prepareImport(
            ProPsdCodec.read(ByteArrayInputStream(external(emptyList()))), "Absent copyright")
        assertFalse(absent.review.any { it.recordName == RECORD })
        val other = ProPsdNativeBridge.prepareImport(ProPsdCodec.read(ByteArrayInputStream(
            external(listOf(RawResource(2000, byteArrayOf(66), byteArrayOf(1)))))), "Other resource")
        assertTrue(other.review.any { it.recordName == "PSD resource 0x07D0" && it.detail == SOURCE_ONLY })
        assertFalse(other.review.any { it.recordName == RECORD })
        for (plan in listOf(absent, other)) {
            val batch = ProOraSourceStore(context).stage(plan.assets) {}
            var failure: Throwable? = null
            try {
                val document = plan.materialize(context, batch.uris)
                assertNull(document.psdCopyright)
                assertFalse(JSONObject(ProStore.encode(document)).has("psdCopyright"))
                val exported = ProPsdNativeBridge.prepareExport(context, document, "Control output", id(20))
                val bytes = ByteArrayOutputStream().also { ProPsdCodec.write(exported.document, it) }.toByteArray()
                assertFalse(inspectResources(bytes).any { it.id == 1034 || it.id == 2000 })
                assertFalse(exported.review.any { it.recordName == RECORD })
            } catch (caught: Throwable) { failure = caught; throw caught }
            finally {
                try { batch.discardUnadopted() }
                catch (cleanup: Throwable) { if (failure != null) failure.addSuppressed(cleanup) else throw cleanup }
            }
        }
        val badProfile = ProPsdCodec.read(ByteArrayInputStream(external(
            listOf(RawResource(1034, rawName, byteArrayOf(1)),
                RawResource(1039, byteArrayOf(), byteArrayOf(1, 2, 3))))))
        assertThrows("Copyright custody must not admit an unknown essential profile", ProPsdRejected::class.java) {
            ProPsdNativeBridge.prepareImport(badProfile, "Unknown profile")
        }
        assertThrows("Duplicate resource identity remains refused", ProPsdRejected::class.java) {
            ProPsdCodec.read(ByteArrayInputStream(external(listOf(valid[0].first, valid[0].first))))
        }
    }

    private fun refusalPayloads(wire: String, ordinary: String): List<Pair<String, ByteArray>> {
        val named = mutableListOf<Pair<String, ByteArray>>()
        fun reject(label: String, keep: Boolean = false, mutate: (JSONObject) -> Unit) {
            val root = JSONObject(wire)
            mutate(root)
            val bytes = root.toString()
            if (!root.has("resetDocument")) assertNull(label, ProStore.decode(bytes))
            assertNull(label, ProStore.decodeProject(bytes))
            if (keep) named += label to bytes.toByteArray(Charsets.UTF_8)
        }
        reject("146 requires its copyright witness", true) { it.remove("psdCopyright") }
        reject("Null cannot own copyright", true) { it.put("psdCopyright", JSONObject.NULL) }
        for (value in listOf<Any>(false, 1, "false", JSONArray())) {
            reject("Wrong carrier container " + value.javaClass.simpleName) { it.put("psdCopyright", value) }
        }
        reject("Name is mandatory") { it.getJSONObject("psdCopyright").remove("name") }
        reject("Flag is mandatory") { it.getJSONObject("psdCopyright").remove("copyrighted") }
        reject("Unknown carrier key", true) { it.getJSONObject("psdCopyright").put("future", true) }
        for (value in listOf<Any>(JSONObject.NULL, "false", "true", 0, 1, JSONObject(), JSONArray())) {
            reject("Boolean is strict: " + value.javaClass.simpleName) {
                it.getJSONObject("psdCopyright").put("copyrighted", value)
            }
        }
        for (value in listOf<Any>(JSONObject.NULL, false, 1, JSONObject(), JSONArray())) {
            reject("Name is strictly an encoded string: " + value.javaClass.simpleName) {
                it.getJSONObject("psdCopyright").put("name", value)
            }
        }
        for (encoded in listOf("YQ", "_w==", "YQ==\n", "YQ== ", "Zh==", "YQ===", "Y===",
            Base64.getEncoder().encodeToString(ByteArray(256)), "A".repeat(341))) {
            reject("Noncanonical or oversized encoded name: " + encoded.take(20), encoded == "Zh==") {
                it.getJSONObject("psdCopyright").put("name", encoded)
            }
        }
        reject("A future native label is not licensed") { it.put("version", 147) }
        reject("The version is not a fractional label") { it.put("version", 146.5) }
        reject("The version is not a string label") { it.put("version", "146") }

        val oldInputs = listOf(retainedPhoto(), plainNativeWire(), ordinary, earlierWire(vertical = true),
            styleWire(), oraWire(styleWire()), rangedWire(oraWire(styleWire())))
        for (oldWire in oldInputs) {
            assertNotNull("Control old document is readable", ProStore.decode(oldWire))
            val version = JSONObject(oldWire).getInt("version")
            for (field in listOf<Any>(JSONObject.NULL, JSONObject("""{"name":"","copyrighted":false}"""))) {
                val old = JSONObject(oldWire).put("psdCopyright", field).toString()
                assertNull("Any carrier presence is forbidden at native$version", ProStore.decode(old))
                assertNull("Any carrier presence is forbidden in an old envelope at native$version",
                    ProStore.decodeProject(old))
                if (version == 145 && field === JSONObject.NULL) named += "Null carrier below146" to old.toByteArray(Charsets.UTF_8)
            }
        }
        val ordinaryCurrent = JSONObject(ordinary).put("resetDocument", JSONObject(wire))
        val validInverse = requireNotNull(ProStore.decodeProject(ordinaryCurrent.toString()))
        assertNull(validInverse.document.psdCopyright)
        assertNotNull(validInverse.resetDocument.psdCopyright)
        for (value in listOf<Any>(JSONObject(), false, "ignored", JSONObject.NULL, JSONArray())) {
            reject("Undecodable Reset is not an implicit fallback: " + value.javaClass.simpleName) {
                it.put("resetDocument", value)
            }
        }
        val invalidReset = JSONObject(wire).apply { remove("psdCopyright") }
        val inverse = JSONObject(ordinary).put("resetDocument", invalidReset).toString()
        assertNull("An invalid146 Reset below a valid ordinary62 current must not fall back",
            ProStore.decodeProject(inverse))
        named += "Invalid146 Reset below62" to inverse.toByteArray(Charsets.UTF_8)
        reject("Current cannot borrow Reset's copyright witness") {
            it.remove("psdCopyright")
            it.put("resetDocument", JSONObject(wire))
        }
        reject("Empty Reset cannot carry copyright", true) {
            it.put("resetDocument", JSONObject("""{"empty":true,"aspect":"SQUARE","background":"WHITE","psdCopyright":null}"""))
        }
        reject("Empty Reset cannot carry a146 stamp") {
            it.put("resetDocument", JSONObject("""{"empty":true,"aspect":"SQUARE","background":"WHITE","version":146}"""))
        }

        // Plain8 has no hierarchy, effect, mask or ORA field that could enable an older strict parser.
        val plain = plainNativeWire()
        assertEquals(plain, ProStore.encode(requireNotNull(ProStore.decode(plain))))
        val plain146 = copyrightWire(plain, rawName, false)
        assertEquals(currentCopyright(false), requireNotNull(ProStore.decode(plain146)).psdCopyright)
        val member = JSONObject(plain146).getJSONObject("psdCopyright").toString()
        val duplicateMember = plain146.dropLast(1) + ",\"psdCopyright\":" + member + "}"
        val duplicateName = plain146.replace(member, """{"name":"AP9B","name":"","copyrighted":false}""")
        val duplicateFlag = plain146.replace(member, """{"name":"AP9B","copyrighted":false,"copyrighted":true}""")
        // No metadata witness is present: a later8 must not erase a literal146 occurrence.
        val duplicate146 = plain.replaceFirst("\"version\":8", "\"version\":146")
            .dropLast(1) + ",\"version\":8}"
        val middle146 = plain.dropLast(1) + ",\"version\":146,\"version\":8}"
        for ((label, bytes) in listOf("Duplicate carrier" to duplicateMember,
            "Duplicate name" to duplicateName, "Duplicate flag" to duplicateFlag,
            "Overwritten first146" to duplicate146, "Overwritten middle146" to middle146,
            "Trailing modern JSON" to (plain146 + "{}"))) {
            assertNull(label, ProStore.decode(bytes))
            assertNull(label, ProStore.decodeProject(bytes))
        }
        named += "Overwritten146 duplicate" to middle146.toByteArray(Charsets.UTF_8)

        val plainDocument = requireNotNull(ProStore.decode(plain))
        fun withReset(reset: String): String = plain.dropLast(1) + ",\"resetDocument\":" + reset + "}"
        fun overwrittenReset(first: String): String = plain.dropLast(1) +
            ",\"resetDocument\":" + first + ",\"resetDocument\":" + plain + "}"
        val stampOnly = plain.replaceFirst("\"version\":8", "\"version\":146")
        val fieldOnly = JSONObject(plain).put("psdCopyright", JSONObject.NULL).toString()
        val directResetFirst = withReset(duplicate146)
        val directResetMiddle = withReset(middle146)
        val overwrittenStamp = overwrittenReset(stampOnly)
        val overwrittenField = overwrittenReset(fieldOnly)
        val overwrittenValidCarrier = overwrittenReset(plain146)
        // Every surviving Current/Reset is ordinary8. The discarded direct document is the only new witness.
        for ((label, bytes) in listOf(
            "Direct Reset146 overwritten by8" to directResetFirst,
            "Direct Reset8 then146 overwritten by8" to directResetMiddle,
            "Whole Reset discards a146 stamp" to overwrittenStamp,
            "Whole Reset discards PSD field presence including null" to overwrittenField,
            "Whole Reset discards a valid146 carrier" to overwrittenValidCarrier
        )) {
            // Repeated-name refusal is a parser boundary shared by both decoding entry points.
            assertNull(label, ProStore.decode(bytes))
            assertNull(label, ProStore.decodeProject(bytes))
        }
        named += "Direct Reset146 duplicate" to directResetFirst.toByteArray(Charsets.UTF_8)
        named += "Whole Reset PSD overwrite" to overwrittenField.toByteArray(Charsets.UTF_8)

        // A nonduplicated unreadable Reset is an envelope failure, not a failure of Current-only decoding.
        val unreadableReset = withReset(stampOnly)
        assertEquals(plainDocument, ProStore.decode(unreadableReset))
        assertNull(ProStore.decodeProject(unreadableReset))
        val validReset = requireNotNull(ProStore.decodeProject(withReset(plain146)))
        assertEquals(plainDocument, validReset.document)
        assertEquals(currentCopyright(false), validReset.resetDocument.psdCopyright)

        // New meanings are limited to root/direct Reset: unrelated objects and array elements stay legacy.
        val ignored = """{"version":146,"psdCopyright":null}"""
        val oldDuplicate = plain.dropLast(1) + ",\"version\":8}"
        val nestedObject = plain.dropLast(1) + ",\"ignored\":" + ignored + ",\"version\":8}"
        val nestedArray = plain.dropLast(1) + ",\"ignored\":[" + ignored + "],\"version\":8}"
        val resetArray = overwrittenReset("[" + ignored + "]")
        for ((label, bytes) in listOf("Unchanged ordinary8 duplicate" to oldDuplicate,
            "Unrelated nested object" to nestedObject, "Unrelated nested array" to nestedArray,
            "Array-valued discarded Reset" to resetArray)) {
            assertEquals(label, plainDocument, ProStore.decode(bytes))
            val decoded = requireNotNull(ProStore.decodeProject(bytes)) { label }
            assertEquals(label, plainDocument, decoded.document)
            assertEquals(label, plainDocument, decoded.resetDocument)
        }
        assertEquals("Ordinary8 canonical bytes remain unchanged", plain, ProStore.encode(plainDocument))
        assertEquals(currentCopyright(false), requireNotNull(ProStore.decode(wire)).psdCopyright)
        assertNotNull(ProStore.decode(ordinary))
        return named
    }

    private fun emptyOwnership(context: Context, current: ProDocument) {
        val carrier = currentCopyright(false)
        assertFalse(ProMath.valid(ProDocument(psdCopyright = carrier)))
        assertThrows(IllegalArgumentException::class.java) { ProStore.encode(ProDocument(psdCopyright = carrier)) }
        assertThrows(IllegalArgumentException::class.java) {
            ProStore.encodeProject(current, ProDocument(psdCopyright = carrier))
        }
        val canonicalReset = """{"empty":true,"aspect":"SQUARE","background":"WHITE"}"""
        for (member in listOf<Any>(JSONObject.NULL, JSONObject("""{"name":"","copyrighted":false}"""))) {
            val invalid = JSONObject(ProStore.encode(current)).put("resetDocument",
                JSONObject(canonicalReset).put("psdCopyright", member))
            assertNull(ProStore.decodeProject(invalid.toString()))
        }
        val files = NativeWorkFiles(context)
        val codec = NativeWorkCodec(files)
        val empty = ProDocument()
        val ref = codec.pro(empty)
        val canonical = """{"empty":true,"canvas":{"aspect":"SQUARE","background":"WHITE"}}"""
        assertEquals(canonical, files.record(ref.sha).readText(Charsets.UTF_8))
        assertEquals(empty, NativeWorkCodec(files).pro(ref))
        assertThrows(IllegalArgumentException::class.java) { codec.pro(empty.copy(psdCopyright = carrier)) }
        for (member in listOf<Any>(JSONObject.NULL, JSONObject("""{"name":"","copyrighted":false}"""))) {
            val bytes = JSONObject(canonical).put("psdCopyright", member).toString().toByteArray(Charsets.UTF_8)
            val sha = NativeWorkFiles.digest(bytes)
            files.put(files.record(sha), bytes, NativeWorkFiles.MAX_PRO_BYTES)
            val invalid = NativeRevisionRef(NativeWorkMode.PRO, sha, bytes.size.toLong())
            assertThrows(IllegalArgumentException::class.java) { NativeWorkCodec(files).pro(invalid) }
        }
        assertEquals(canonical, files.record(ref.sha).readText(Charsets.UTF_8))
        assertEquals(empty, NativeWorkCodec(files).pro(ref))
    }

    private fun byteCeilings(wire: String, oldWire: String, current: ProDocument, earlier: ProDocument) {
        assertFalse(JSONObject(wire).has("oraExternalText"))
        assertFalse(JSONObject(oldWire).has("oraExternalText"))
        run {
            val atLimit = padded(wire, 3_000_000)
            assertTrue(atLimit.length < 3_000_000)
            assertEquals(current, ProStore.decode(atLimit))
            val currentEnvelope = requireNotNull(ProStore.decodeProject(
                JSONObject(atLimit).put("resetDocument", JSONObject(oldWire)).toString()))
            assertEquals(current, currentEnvelope.document)
            assertEquals(earlier, currentEnvelope.resetDocument)
            val resetEnvelope = requireNotNull(ProStore.decodeProject(
                JSONObject(oldWire).put("resetDocument", JSONObject(atLimit)).toString()))
            assertEquals(earlier, resetEnvelope.document)
            assertEquals(current, resetEnvelope.resetDocument)
            val over = padded(wire, 3_000_001)
            assertTrue(over.length < 3_000_000)
            assertNull("146 counts UTF-8 bytes at the document ceiling", ProStore.decode(over))
            assertNull("146 Current counts bytes inside an envelope",
                ProStore.decodeProject(JSONObject(over).put("resetDocument", JSONObject(oldWire)).toString()))
            assertNull("146 Reset below non-ORA62 counts bytes",
                ProStore.decodeProject(JSONObject(oldWire).put("resetDocument", JSONObject(over)).toString()))
        }
        for (currentIs146 in listOf(true, false)) {
            val left = padded(if (currentIs146) wire else oldWire, 3_000_000)
            val right = padded(if (currentIs146) oldWire else wire, 3_000_000)
            val root = JSONObject(left).put("resetDocument", JSONObject(right)).toString()
            val remaining = 6_000_512 - root.toByteArray(Charsets.UTF_8).size
            assertTrue(remaining >= 0)
            val exact = root + " ".repeat(remaining)
            assertEquals(6_000_512, exact.toByteArray(Charsets.UTF_8).size)
            assertTrue(exact.length < 6_000_512)
            val reopened = requireNotNull(ProStore.decodeProject(exact))
            assertEquals(if (currentIs146) current else earlier, reopened.document)
            assertEquals(if (currentIs146) earlier else current, reopened.resetDocument)
            assertNull("146 envelope ceiling in either position; Current146=$currentIs146",
                ProStore.decodeProject(exact + " "))
        }
    }

    private fun padded(wire: String, bytes: Int): String {
        val root = JSONObject(wire).put("padding", "")
        val remaining = bytes - root.toString().toByteArray(Charsets.UTF_8).size
        require(remaining > 0)
        root.put("padding", "é".repeat(remaining / 2) + if (remaining % 2 == 0) "" else "x")
        return root.toString().also { assertEquals(bytes, it.toByteArray(Charsets.UTF_8).size) }
    }

    /** The neutral recipe comes from a retained v7 asset; effect, owner and root records are literals. */
    private fun earlierWire(vertical: Boolean = false): String {
        val recipe = JSONObject(retainedPhoto()).getJSONArray("layers").getJSONObject(0).getString("edits")
        val invertId = id(2)
        val peerId = id(4)
        val effect = JSONObject("""
            {"id":"$displacementId","kind":"DISPLACEMENT","amountBits":1065353216,
             "strength":255,"enabled":true,"displacementSource":{"placement":"$placement",
             "source":{"width":320,"height":240,"sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","bytes":42}}}
        """.trimIndent())
        if (vertical) effect.getJSONObject("displacementSource").put("axis", "VERTICAL")
        val effects = JSONArray()
            .put(JSONObject("""{"id":"$invertId","kind":"INVERT","amountBits":1056964608,"strength":255,"enabled":true}"""))
            .put(effect)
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
        return JSONObject().put("version", if (vertical) 119 else 62)
            .put("aspect", "SQUARE").put("sourceAspectRatio", 1.3333333730697632)
            .put("canvasSize", JSONObject().put("width", 320).put("height", 240))
            .put("background", "WHITE").put("layers", JSONArray().put(image)).toString()
    }

    private fun plainNativeWire(): String = JSONObject(earlierWire()).apply {
        put("version", 8)
        layer(this).remove("effectStack")
    }.toString()

    /** A native143 group style mask with independently specified member order and numeric values. */
    private fun styleWire(): String {
        val group = id(10)
        val effect = id(11)
        val mask = id(12)
        val hierarchy = JSONArray("""[
            {"kind":"group","id":"$group","locked":false,"name":"Copyright group","opacity":1,
             "children":[{"kind":"layer","id":"$layerId","locked":false}],
             "groupEffectStack":{"owner":"$group","instances":[
              {"id":"$effect","kind":"GROUP_OUTER_STROKE","amountBits":0,"strength":255,"enabled":true,
               "groupFilterMask":{"version":10,"id":"$mask","group":"$group",
                "artboard":{"width":320,"height":240},"enabled":true,"density":255,"inverted":false,
                "strokes":[{"radius":0.05000000074505806,"target":128,"hardness":1,"points":[[0.5,0.5]]}],
                "effect":"$effect"},"strokeColor":"WHITE"}]}}
        ]""".trimIndent())
        return JSONObject(earlierWire()).put("version", 143).put("layerTree", hierarchy).toString()
    }

    private fun oraWire(wire: String): String {
        val original = JSONObject(wire)
        val result = JSONObject()
        for (key in original.keys().asSequence()) {
            if (key == "background") result.put("oraExternalText",
                JSONObject("""{"path":"metadata/external.txt","bytes":"AE9SQQ=="}"""))
            result.put(key, if (key == "version") 144 else original.get(key))
        }
        return result.toString()
    }

    /** The145 witness stays on the same Displacement instance and is inserted before its source. */
    private fun rangedWire(wire: String): String {
        val root = JSONObject(wire).put("version", 145)
        val instances = layer(root).getJSONObject("effectStack").getJSONArray("instances")
        val old = instances.getJSONObject(1)
        val replacement = JSONObject()
        for (key in old.keys().asSequence()) {
            if (key == "displacementSource") replacement.put("brightnessRange",
                JSONObject("""{"minimum":160,"maximum":255,"softness":0,"channel":"RED"}"""))
            replacement.put(key, old.get(key))
        }
        instances.put(1, replacement)
        return root.toString()
    }

    /** Input construction is independent of ProStore; its new member order is not an output oracle. */
    private fun copyrightWire(wire: String, name: ByteArray, flag: Boolean): String =
        JSONObject(wire).put("version", 146).put("psdCopyright",
            JSONObject().put("name", Base64.getEncoder().encodeToString(name)).put("copyrighted", flag)).toString()

    private fun currentCopyright(flag: Boolean) = ProPsdCopyright.fromBytes(rawName, flag)
    private fun retainedPhoto(): String = InstrumentationRegistry.getInstrumentation().context.assets
        .open("pro02-legacy/prostore-v7.json").bufferedReader().use { it.readText() }
    private fun layer(root: JSONObject): JSONObject = root.getJSONArray("layers").getJSONObject(0)
    private fun id(number: Int): String = "14600000-0000-4000-8000-" + number.toString().padStart(12, '0')
    private fun namedFile(directory: File, name: String): File {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        return File(directory, "gz_pro_projects/$key.gzpro")
    }
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun isolated(action: (Context, File) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(target.cacheDir.toPath(), "copyright-codec-").toFile()
        val context = object : ContextWrapper(target) { override fun getFilesDir(): File = directory }
        var failure: Throwable? = null
        try { action(context, directory) }
        catch (caught: Throwable) { failure = caught; throw caught }
        finally {
            try { check(directory.deleteRecursively()) }
            catch (cleanup: Throwable) { if (failure != null) failure.addSuppressed(cleanup) else throw cleanup }
        }
    }

    private fun assertPng(document: ProDocument, source: File, alpha: Int) {
        val bitmap = ProRaster.renderWithLoader(document, 320, 240, preview = false) { layer, _, _ ->
            assertEquals(sourceLocator, layer.uri)
            requireNotNull(BitmapFactory.decodeFile(source.absolutePath))
        }
        val png = try {
            assertEquals(320, bitmap.width)
            assertEquals(240, bitmap.height)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        val read = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        try {
            assertEquals(320, read.width)
            assertEquals(240, read.height)
            for ((x, y) in listOf(80 to 60, 160 to 120, 240 to 180)) {
                val pixel = read.getPixel(x, y)
                assertEquals(alpha, Color.alpha(pixel))
                assertTrue(kotlin.math.abs(47 - Color.red(pixel)) <= 1)
                assertTrue(kotlin.math.abs(101 - Color.green(pixel)) <= 1)
                assertTrue(kotlin.math.abs(193 - Color.blue(pixel)) <= 1)
            }
        } finally { read.recycle() }
    }

    private data class RawResource(val id: Int, val name: ByteArray, val payload: ByteArray)

    /** Literal PSD framing, straight channels and optional separate mask; no production writer is used. */
    private fun external(entries: List<RawResource>, masked: Boolean = false): ByteArray {
        val channels = listOf(0, 1, 2, -1) + if (masked) listOf(-2) else emptyList()
        val name = "Copyright source".toByteArray(Charsets.US_ASCII)
        val extra = data {
            if (masked) {
                writeInt(20)
                writeInt(8); writeInt(8); writeInt(24); writeInt(24)
                writeByte(255); writeByte(0); writeShort(0)
            } else writeInt(0)
            writeInt(0)
            writeByte(name.size); write(name)
            repeat((4 - (name.size + 1) % 4) % 4) { writeByte(0) }
            tag("lyid", data { writeInt(97) })
            tag("GZid", id(20).toByteArray(Charsets.US_ASCII))
        }
        val records = data {
            writeShort(-1)
            writeInt(8); writeInt(8); writeInt(24); writeInt(24)
            writeShort(channels.size)
            for (channel in channels) { writeShort(channel); writeInt(258) }
            writeBytes("8BIMnorm")
            writeByte(255); writeByte(0); writeByte(8); writeByte(0)
            writeInt(extra.size); write(extra)
            for (channel in channels) {
                writeShort(0)
                write(if (channel == -2) maskSamples() else ByteArray(256) {
                    when (channel) { 0 -> 47; 1 -> 101; 2 -> 193; else -> 255 }.toByte()
                })
            }
        }.let { if (it.size % 2 == 0) it else it + byteArrayOf(0) }
        val resources = data {
            val selection = RawResource(1069, byteArrayOf(), data { writeShort(1); writeInt(97) })
            for (entry in entries + selection) {
                writeBytes("8BIM"); writeShort(entry.id)
                writeByte(entry.name.size); write(entry.name)
                if ((entry.name.size + 1) % 2 != 0) writeByte(0)
                writeInt(entry.payload.size); write(entry.payload)
                if (entry.payload.size % 2 != 0) writeByte(0)
            }
        }
        val mask = maskSamples()
        return data {
            writeBytes("8BPS"); writeShort(1); write(ByteArray(6)); writeShort(4)
            writeInt(32); writeInt(32); writeShort(8); writeShort(3)
            writeInt(0); writeInt(resources.size); write(resources)
            writeInt(records.size + 8); writeInt(records.size); write(records); writeInt(0)
            writeShort(0)
            for (channel in listOf(0, 1, 2, -1)) repeat(1024) { index ->
                val x = index % 32
                val y = index / 32
                val inside = x in 8..23 && y in 8..23
                val value = when {
                    !inside -> 0
                    channel == -1 -> if (masked) mask[(y - 8) * 16 + x - 8].toInt() and 255 else 255
                    channel == 0 -> 47
                    channel == 1 -> 101
                    else -> 193
                }
                writeByte(value)
            }
        }
    }

    private fun maskSamples(): ByteArray = ByteArray(256) { index ->
        when (index % 16) { in 0..3 -> 0; in 4..11 -> 128; else -> 255 }.toByte()
    }

    /** Inspect actual PSD resource bytes independently of the product's reader and bridge. */
    private fun inspectResources(bytes: ByteArray): List<RawResource> {
        val input = ByteBuffer.wrap(bytes)
        fun take(count: Int): ByteArray {
            check(count in 0..input.remaining())
            return ByteArray(count).also { input.get(it) }
        }
        fun code(): String = take(4).toString(Charsets.US_ASCII)
        fun u8(): Int = input.get().toInt() and 255
        check(code() == "8BPS" && input.short.toInt() == 1)
        check(take(6).all { it == 0.toByte() })
        check(input.short.toInt() in 3..4)
        check(input.int == 32 && input.int == 32)
        check(input.short.toInt() == 8 && input.short.toInt() == 3)
        take(input.int)
        val end = input.int.let { input.position() + it }
        check(end in input.position()..input.limit())
        val result = mutableListOf<RawResource>()
        while (input.position() < end) {
            check(code() == "8BIM")
            val id = input.short.toInt() and 65535
            val count = u8()
            val name = take(count)
            if ((count + 1) % 2 != 0) check(u8() == 0)
            val payload = take(input.int)
            if (payload.size % 2 != 0) check(u8() == 0)
            result += RawResource(id, name, payload)
        }
        check(input.position() == end)
        return result
    }

    private fun zipEntries(bytes: ByteArray): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertFalse("Duplicate output ZIP path " + entry.name, entries.containsKey(entry.name))
                entries[entry.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        return entries
    }

    private fun assertNote(notes: List<ProOraRecordNote>, detail: String) {
        val records = notes.filter { it.recordName == RECORD }
        assertEquals(1, records.size)
        assertNull(records.single().recordId)
        assertEquals(detail, records.single().detail)
    }

    private fun DataOutputStream.tag(name: String, payload: ByteArray) {
        writeBytes("8BIM"); writeBytes(name); writeInt(payload.size); write(payload)
        if (payload.size % 2 != 0) writeByte(0)
    }

    private fun data(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use(write) }.toByteArray()

    private companion object {
        const val RECORD = "PSD resource 0x040A"
        const val IMPORT_KEPT = "The copyright flag and its original resource name are retained with the native project and included in new PSD exports."
        const val COPYRIGHT_SOURCE_ONLY = "This copyright flag uses an unsupported encoding. The original bytes remain only in the source PSD. Saving this project or exporting a new PSD does not include this resource."
        const val SOURCE_ONLY = "The original bytes remain only in the source PSD. Saving this project or exporting a new PSD does not include this resource."
        const val PSD_KEPT = "PSD includes the retained copyright flag and its original resource name."
        const val ORA_OMITTED = "The PSD copyright flag and its resource name remain in the native project and are not included in OpenRaster."
    }
}

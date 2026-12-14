package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.util.Xml
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class ProOraCustodyTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val canvas = ProPixelSize(32, 32)
    private val sourceSize = ProPixelSize(16, 16)
    private var lastAction = "fixture setup"
    private var stateDescription: () -> String = { "no mounted work" }

    @Test
    fun nativeOpaqueCustodyKeepsExactBytesAndRejectsInvalidOwnership() {
        val expected = payload()
        val supplied = expected.copyOf()
        val carrier = ProOraExternalText.fromBytes(supplied)
        supplied.fill(99)
        val returned = carrier.copyBytes()
        returned.fill(17)
        assertArrayEquals(expected, carrier.copyBytes())
        assertEquals(expected.size, carrier.byteCount)
        assertEquals(carrier, ProOraExternalText.fromBytes(expected))
        assertEquals(carrier.hashCode(), ProOraExternalText.fromBytes(expected).hashCode())
        assertNotEquals(carrier, ProOraExternalText.fromBytes(byteArrayOf(1)))
        assertEquals("metadata/external.txt", ProOraExternalText.PATH)
        assertEquals(262_144, ProOraExternalText.MAX_BYTES)
        assertEquals(262_144, ProOraExternalText.fromBytes(ByteArray(262_144)).byteCount)
        assertThrows(IllegalArgumentException::class.java) {
            ProOraExternalText.fromBytes(ByteArray(262_145))
        }

        val image = photo(1, "Native source", Uri.parse("content://fixture/native.png"), .25f)
        val base = ProDocument(listOf(image), background = ProBackground.TRANSPARENT, canvasSize = canvas)
        val legacy = ProStore.encode(base)
        assertFalse(JSONObject(legacy).has("oraExternalText"))
        assertTrue(JSONObject(legacy).getInt("version") < 144)
        assertEquals(base, ProStore.decode(legacy))
        for (value in listOf(carrier, ProOraExternalText.fromBytes(byteArrayOf()),
            ProOraExternalText.fromBytes(ByteArray(262_144) { (it % 251).toByte() }))) {
            val document = base.copy(oraExternalText = value)
            assertTrue(ProMath.valid(document))
            val encoded = ProStore.encode(document)
            val json = JSONObject(encoded)
            assertEquals(144, json.getInt("version"))
            val member = json.getJSONObject("oraExternalText")
            assertEquals(setOf("path", "bytes"), member.keys().asSequence().toSet())
            assertEquals("metadata/external.txt", member.getString("path"))
            assertEquals(Base64.getEncoder().encodeToString(value.copyBytes()), member.getString("bytes"))
            val decoded = requireNotNull(ProStore.decode(encoded))
            assertEquals(document, decoded)
            assertArrayEquals(value.copyBytes(), requireNotNull(decoded.oraExternalText).copyBytes())
            assertEquals(legacy, ProStore.encode(decoded.copy(oraExternalText = null)))
            val project = requireNotNull(ProStore.decodeProject(
                String(ProStore.encodeProject(document, document), Charsets.UTF_8)))
            assertEquals(document, project.document)
            assertEquals(document, project.resetDocument)
        }

        val current = base.copy(oraExternalText = carrier)
        val encoded = ProStore.encode(current)
        fun rejected(label: String, mutate: (JSONObject) -> Unit) {
            val json = JSONObject(encoded)
            mutate(json)
            assertNull(label, ProStore.decode(json.toString()))
        }
        rejected("feature is forbidden below native144") { it.put("version", 143) }
        rejected("native144 requires its feature witness") { it.remove("oraExternalText") }
        rejected("null is not an encoded resource") { it.put("oraExternalText", JSONObject.NULL) }
        rejected("resource must be an object") { it.put("oraExternalText", "discard me") }
        rejected("fixed admitted path") { it.getJSONObject("oraExternalText").put("path", "metadata/other.txt") }
        rejected("missing bytes") { it.getJSONObject("oraExternalText").remove("bytes") }
        rejected("bytes must be a string") { it.getJSONObject("oraExternalText").put("bytes", 17) }
        rejected("canonical Base64 padding") { it.getJSONObject("oraExternalText").put("bytes", "YQ") }
        rejected("canonical Base64 alphabet") { it.getJSONObject("oraExternalText").put("bytes", "_w==") }
        rejected("Base64 whitespace") { it.getJSONObject("oraExternalText").put("bytes", "YQ==\n") }
        rejected("unknown resource field") { it.getJSONObject("oraExternalText").put("future", true) }
        rejected("decoded resource budget") {
            it.getJSONObject("oraExternalText").put("bytes",
                Base64.getEncoder().encodeToString(ByteArray(262_145)))
        }
        val wire = JSONObject(encoded).getJSONObject("oraExternalText").toString()
        assertNull("duplicate resource field", ProStore.decode(
            encoded.dropLast(1) + ",\"oraExternalText\":" + wire + "}"))
        assertNull("trailing native JSON", ProStore.decode(encoded + "{}"))

        val other = base.copy(oraExternalText = ProOraExternalText.fromBytes(byteArrayOf(42)))
        val edited = current.copy(layers = listOf(image.copy(opacity = .5f)))
        val reset = requireNotNull(ProImageGeometry.reset(edited, other))
        assertEquals(carrier, reset.oraExternalText)
        assertEquals(1f, reset.layers.single().opacity, 0f)
        assertNull(requireNotNull(ProImageGeometry.reset(base, other)).oraExternalText)
        assertFalse(ProMath.valid(ProDocument(oraExternalText = carrier)))
        assertThrows(IllegalArgumentException::class.java) {
            ProStore.encodeProject(current, ProDocument(oraExternalText = carrier))
        }
        val emptyResetWire = String(ProStore.encodeProject(current, ProDocument()), Charsets.UTF_8)
        assertEquals("{\"empty\":true,\"aspect\":\"SQUARE\",\"background\":\"WHITE\"}",
            JSONObject(emptyResetWire).getJSONObject("resetDocument").toString())
        val withEmptyReset = requireNotNull(ProStore.decodeProject(emptyResetWire))
        assertEquals(current, withEmptyReset.document)
        assertEquals(ProDocument(), withEmptyReset.resetDocument)
        for (member in listOf("oraExternalText", "version")) {
            val invalidReset = JSONObject(emptyResetWire)
            invalidReset.getJSONObject("resetDocument").put(member,
                if (member == "version") 144 else JSONObject.NULL)
            assertNull("unexpected witness in empty Reset: " + member, ProStore.decodeProject(invalidReset.toString()))
        }

        // Isolated files exercise the special empty-record codec without a source-provider dependency.
        val directory = File(context.cacheDir, "ora-empty-" + UUID.randomUUID()).apply { check(mkdir()) }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = directory
        }
        try {
            val files = NativeWorkFiles(isolated)
            val codec = NativeWorkCodec(files)
            val empty = ProDocument()
            val ref = codec.pro(empty)
            val canonical = "{\"empty\":true,\"canvas\":{\"aspect\":\"SQUARE\",\"background\":\"WHITE\"}}"
            assertEquals(canonical, files.record(ref.sha).readText(Charsets.UTF_8))
            assertEquals(empty, NativeWorkCodec(files).pro(ref))
            assertThrows(IllegalArgumentException::class.java) { codec.pro(empty.copy(oraExternalText = carrier)) }
            for (bad in listOf(
                JSONObject(canonical).put("oraExternalText", JSONObject.NULL),
                JSONObject(canonical).put("oraExternalText", JSONObject().put("path", ProOraExternalText.PATH).put("bytes", "")),
                JSONObject(canonical).put("version", 144)
            )) {
                val bytes = bad.toString().toByteArray(Charsets.UTF_8)
                val sha = NativeWorkFiles.digest(bytes)
                files.put(files.record(sha), bytes, NativeWorkFiles.MAX_PRO_BYTES)
                val invalid = NativeRevisionRef(NativeWorkMode.PRO, sha, bytes.size.toLong())
                assertThrows(IllegalArgumentException::class.java) { NativeWorkCodec(files).pro(invalid) }
            }
            assertEquals(canonical, files.record(ref.sha).readText(Charsets.UTF_8))
        } finally {
            check(directory.deleteRecursively())
        }
        namedEmptyResetRefusal(carrier)
        adapterCustodyControls()
    }

    @Test
    fun populatedOraImportKeepsOpaqueCustodyThroughNamedReopenEditAndExport() {
        val suffix = System.nanoTime().toString().takeLast(8)
        val priorName = "ORA prior " + suffix
        val savedName = "ORA custody " + suffix
        assertTrue(priorName.length <= 28 && savedName.length <= 28)
        val owned = mutableListOf<Uri>()
        val adoptedFolders = mutableSetOf<String>()
        val ownedExports = mutableSetOf<String>()
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val live = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val journal = PendingExportJournal(context.filesDir)
        var composed = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val red = media(owned, "prior-red.png", "image/png", solidPng(Color.RED))
            val blue = media(owned, "prior-blue.png", "image/png", solidPng(Color.BLUE))
            val originals = listOf(red, blue).associateWith(::read)
            val base = ProDocument(listOf(photo(1, "Prior red", red, .25f),
                photo(2, "Prior blue", blue, .75f)),
                background = ProBackground.TRANSPARENT, canvasSize = canvas)
            assertTrue(ProStore.save(context, priorName, base))
            val prior = requireNotNull(ProStore.loadNamed(context, priorName))
            assertEquals(priorName, prior.project.name)
            val target = ProSaveTarget(workId = 7, name = priorName, savedRef = prior.project)
            val dirty = base.copy(layers = listOf(base.layers[0].copy(opacity = .75f), base.layers[1]))
            val later = base.copy(layers = listOf(base.layers[0].copy(opacity = .5f), base.layers[1]))
            val seeded = ProHistory(
                undo = listOf(ProHistoryEntry(base, resetDocument = base, selectedLayer = 1, saveTarget = target)),
                redo = listOf(ProHistoryEntry(later, resetDocument = base, selectedLayer = 1, saveTarget = target)))
            live.value = dirty
            session.value = ProWorkspaceSession(documentEstablished = true, selectedLayer = 1,
                history = seeded, resetDocument = base, entryDocument = base, saveTarget = target,
                nextWorkId = 8, contentRevision = 4, sourceRevision = 2)
            val expected = payload()
            val inputBytes = external(expected)
            val badBytes = external(expected, unsupported = true)
            val overBytes = external(ByteArray(262_145) { (it % 251).toByte() })
            val input = media(owned, "custody.ora", ProOraLimits.MIME, inputBytes)
            val bad = media(owned, "essential.ora", ProOraLimits.MIME, badBytes)
            val over = media(owned, "over-budget.ora", ProOraLimits.MIME, overBytes)
            val output = media(owned, "custody-out.ora", ProOraLimits.MIME, byteArrayOf(23, 29, 31))
            val picker = FixturePicker(null, output) {
                journal.read(ExportWorkspace.PRO)?.id?.let(ownedExports::add)
            }
            stateDescription = {
                "layers=" + live.value.layers.map { it.name } +
                    ", selected=" + session.value.selectedLayer +
                    ", undo=" + session.value.history.undo.size +
                    ", redo=" + session.value.history.redo.size +
                    ", target=" + session.value.saveTarget.name +
                    ", revisions=" + session.value.contentRevision + "/" + session.value.sourceRevision +
                    ", opaque=" + live.value.oraExternalText?.byteCount +
                    ", imports=" + picker.imports
            }
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            composed = true
            awaitWorkspace()
            val protected = rule.runOnIdle { session.value }
            assertEquals(seeded, protected.history)
            assertEquals(1, protected.selectedLayer)
            fun assertPriorCustody() {
                assertEquals(prior, ProStore.loadNamed(context, priorName))
                originals.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
                assertArrayEquals(badBytes, read(bad))
                assertArrayEquals(overBytes, read(over))
            }
            for ((index, route) in listOf<Uri?>(null, bad, over).withIndex()) {
                rule.runOnIdle { picker.input = route }
                option("Import OpenRaster…")
                waitText("Unsaved Pro changes")
                tapText("Discard")
                val failure = when (index) {
                    0 -> "OpenRaster import canceled. Current work kept."
                    1 -> "essential"
                    else -> "opaque preservation budget"
                }
                waitText(failure, substring = index != 0)
                awaitWorkspace()
                rule.runOnIdle {
                    assertEquals(index + 1, picker.imports)
                    assertEquals(dirty, live.value)
                    assertEquals(protected, session.value)
                }
                assertPriorCustody()
                assertArrayEquals(inputBytes, read(input))
            }

            rule.runOnIdle { picker.input = input }
            option("Import OpenRaster…")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            waitText("OpenRaster import details")
            val imported = rule.runOnIdle { live.value }
            for (layer in imported.layers) {
                val uri = Uri.parse(layer.uri)
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedFolders += uri.pathSegments[1]
            }
            assertEquals(1, adoptedFolders.size)
            rule.onNodeWithText("metadata/external.txt — The metadata/external.txt resource is retained with the native project.",
                substring = false).performScrollTo().assertIsDisplayed()
            tapText("Done")
            awaitWorkspace()
            assertEquals(4, picker.imports)
            assertEquals(listOf(RED_ID, BLUE_ID), imported.layers.map { it.layerId })
            assertEquals(listOf(RED, BLUE), imported.layers.map { it.name })
            assertEquals(canvas, imported.canvasSize)
            assertEquals(ProBackground.TRANSPARENT, imported.background)
            assertEquals(1, rule.runOnIdle { session.value.selectedLayer })
            assertNull(rule.runOnIdle { session.value.saveTarget.savedRef })
            assertArrayEquals(expected, requireNotNull(imported.oraExternalText).copyBytes())
            assertEquals(listOf(.25f, .75f), imported.layers.map { it.x })
            assertTrue(imported.layers.all { it.y == .5f && it.scale == .5f && it.sourceSize == sourceSize })
            val frozenSources = imported.layers.associate { Uri.parse(it.uri) to read(Uri.parse(it.uri)) }
            assertArrayEquals(solidPng(Color.RED), frozenSources.getValue(Uri.parse(imported.layers[0].uri)))
            assertArrayEquals(solidPng(Color.BLUE), frozenSources.getValue(Uri.parse(imported.layers[1].uri)))
            assertArrayEquals(inputBytes, read(input))
            assertPriorCustody()

            option("Save project")
            val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            field.assertIsDisplayed().assertIsEnabled().performTextReplacement(savedName)
            field.assertTextContains(savedName, substring = false)
            lastAction = "save native ORA project " + savedName
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            await("saved target acknowledges exact entered name") { session.value.saveTarget.savedRef?.name == savedName }
            val saved = requireNotNull(ProStore.loadNamed(context, savedName))
            assertEquals(savedName, saved.project.name)
            assertEquals(imported, saved.content.document)
            assertEquals(imported, saved.content.resetDocument)
            assertEquals(saved.project, rule.runOnIdle { session.value.saveTarget.savedRef })

            // Remove the app's archive input; expected bytes remain only an independent test oracle.
            lastAction = "remove original ORA input before fresh named Open"
            assertEquals(1, resolver.delete(input, null, null))
            assertTrue(owned.remove(input))
            assertTrue(runCatching { resolver.openInputStream(input)?.use { it.read() } }.getOrNull() == null)
            rule.runOnIdle { picker.input = null }
            val oldOwner = rule.runOnIdle { session.value.ownerId }
            lastAction = "clear live state and remount a fresh composition"
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            awaitWorkspace()
            option("Open project…")
            waitText(savedName)
            tapText(savedName, scroll = true)
            await("named Open restores native document and exact target without the archive") {
                live.value == imported && session.value.saveTarget.savedRef == saved.project
            }
            awaitWorkspace()
            assertNotEquals(oldOwner, rule.runOnIdle { session.value.ownerId })
            assertArrayEquals(expected, requireNotNull(live.value.oraExternalText).copyBytes())
            frozenSources.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }

            rule.selectProLayer(BLUE)
            rule.openProTool("Blend")
            lastAction = "edit reopened blue layer opacity to 50 percent"
            rule.onNodeWithTag("pro-layer-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(.5f)) }
            await("blue opacity edit committed") { live.value.layers[1].opacity == .5f }
            val edited = rule.runOnIdle { live.value }
            assertEquals(imported.copy(layers = listOf(imported.layers[0], imported.layers[1].copy(opacity = .5f))), edited)
            assertArrayEquals(expected, requireNotNull(edited.oraExternalText).copyBytes())
            history("Undo")
            await("Undo returns imported layer values") { live.value == imported }
            history("Redo")
            await("Redo restores edited values and custody") { live.value == edited }

            option("Reset all edits")
            waitText("Pro edits reset. Undo restores the previous work.")
            await("populated Reset keeps only current resource") {
                live.value.layers.size == 2 && live.value.layers.all { it.opacity == 1f } &&
                    live.value.oraExternalText == edited.oraExternalText
            }
            history("Undo")
            await("Undo of Reset restores edited document") { live.value == edited }
            rule.selectProLayer(BLUE)
            val beforeOutput = rule.runOnIdle { session.value }
            option("Export OpenRaster…")
            waitText("Export OpenRaster")
            rule.onNodeWithText("metadata/external.txt — The retained metadata/external.txt resource is included without interpreting its contents.",
                substring = false).performScrollTo().assertIsDisplayed()
            tapText("Choose destination…")
            waitText("OpenRaster archive exported.", substring = true)
            await("ORA publication completed") { journal.read(ExportWorkspace.PRO) == null }
            inspectOutput(read(output), expected)
            assertEquals(1, picker.destinations)
            rule.runOnIdle {
                assertEquals(edited, live.value)
                assertEquals(beforeOutput.history, session.value.history)
                assertEquals(beforeOutput.selectedLayer, session.value.selectedLayer)
                assertEquals(beforeOutput.contentRevision, session.value.contentRevision)
                assertEquals(beforeOutput.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeOutput.saveTarget, session.value.saveTarget)
            }
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            assertPriorCustody()
            frozenSources.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }

            rule.selectProLayer(BLUE)
            tapText("Remove layer", scroll = true)
            await("first layer removal retains populated resource") {
                live.value.layers.size == 1 && live.value.oraExternalText == edited.oraExternalText
            }
            val remaining = rule.runOnIdle { live.value }
            rule.selectProLayer(RED)
            tapText("Remove layer", scroll = true)
            await("last layer removal clears resource") { live.value.layers.isEmpty() && live.value.oraExternalText == null }
            history("Undo")
            await("Undo restores last populated document and resource") { live.value == remaining }
            history("Undo")
            await("Undo restores both layers and resource") { live.value == edited }
            option("New Canvas")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            await("unrelated new canvas has no old resource") {
                live.value.layers.isEmpty() && live.value.oraExternalText == null &&
                    session.value.saveTarget.savedRef == null
            }
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            assertPriorCustody()
            frozenSources.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
        } finally {
            // Retire references before deleting this fixture's adopted UUID batch.
            live.value.layers.filter { it.layerId in setOf(RED_ID, BLUE_ID) }.forEach { layer ->
                val uri = Uri.parse(layer.uri)
                if (runCatching { ProOraSourceStore.requireSource(context, uri) }.getOrDefault(false)) {
                    adoptedFolders += uri.pathSegments[1]
                }
            }
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, savedName)
            ProStore.delete(context, priorName)
            journal.read(ExportWorkspace.PRO)?.takeIf { it.id in ownedExports }?.let {
                ProOraPreparedExport.decode(it)?.stage?.let(ProOraExportTransfer(context)::discard)
                journal.discard(it)
            }
            adoptedFolders.forEach(::removeOwnedFolder)
            owned.forEach { resolver.delete(it, null, null) }
            stateDescription = { "fixture retired" }
        }
    }

    private fun namedEmptyResetRefusal(carrier: ProOraExternalText) {
        val name = "ORA guard " + System.nanoTime().toString().takeLast(8)
        assertTrue(name.length <= 28)
        val owned = mutableListOf<Uri>()
        try {
            val bytes = solidPng(Color.RED)
            val source = media(owned, "native.png", "image/png", bytes)
            val document = ProDocument(listOf(photo(3, "Guard source", source, .25f)),
                background = ProBackground.TRANSPARENT, canvasSize = canvas, oraExternalText = carrier)
            assertTrue(ProStore.save(context, name, document))
            val before = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(name, before.project.name)
            assertEquals(document, before.content.document)
            val edited = document.copy(layers = listOf(document.layers.single().copy(opacity = .75f)))
            assertFalse(ProStore.save(context, name, edited, ProDocument(oraExternalText = carrier)))
            assertEquals("refused empty Reset must preserve the named reference and content", before,
                ProStore.loadNamed(context, name))
            assertArrayEquals(bytes, read(source))
            assertTrue(ProStore.save(context, name, edited, ProDocument()))
            val recovered = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(name, recovered.project.name)
            assertEquals(before.project.id, recovered.project.id)
            assertNotEquals(before.project.version, recovered.project.version)
            assertEquals(edited, recovered.content.document)
            assertEquals(ProDocument(), recovered.content.resetDocument)
            assertArrayEquals(bytes, read(source))
        } finally {
            ProStore.delete(context, name)
            owned.forEach { resolver.delete(it, null, null) }
        }
    }

    private fun adapterCustodyControls() {
        val cases: List<Pair<ByteArray?, Boolean>> = listOf(null to false, byteArrayOf() to false, payload() to true)
        for ((bytes, other) in cases) {
            val archive = ProOraArchive.read(ByteArrayInputStream(external(bytes, other = other)))
            val plan = ProOraInterop.prepareImport(archive)
            assertEquals(bytes != null, plan.notes.any {
                it.recordName == ProOraExternalText.PATH &&
                    it.detail == "The metadata/external.txt resource is retained with the native project."
            })
            assertEquals(other, plan.notes.any {
                it.detail == "Other opaque OpenRaster records remain with the original archive."
            })
            assertFalse(plan.notes.any { it.detail == "Opaque OpenRaster records remain with the original archive." })
            val staged = ProOraSourceStore(context).stage(plan.assets) {}
            try {
                val document = plan.materialize(context, staged.uris)
                if (bytes == null) assertNull(document.oraExternalText)
                else assertArrayEquals(bytes, requireNotNull(document.oraExternalText).copyBytes())
                val saved = requireNotNull(ProStore.decodeProject(
                    String(ProStore.encodeProject(document, document), Charsets.UTF_8)))
                assertEquals(document, saved.document)
                val exported = ProOraInterop.prepareExport(context, saved.document, "Custody controls", BLUE_ID)
                val encoded = ByteArrayOutputStream().also { ProOraArchive.write(exported, it) }.toByteArray()
                val entries = zipEntries(encoded)
                if (bytes == null) assertFalse(entries.containsKey(ProOraExternalText.PATH))
                else assertArrayEquals(bytes, entries.getValue(ProOraExternalText.PATH))
                assertFalse(entries.containsKey("metadata/other.txt"))
                assertTrue(entries.containsKey("metadata/gz-loss-report.txt"))
                if (other) assertArrayEquals(OTHER_BYTES, archive.opaqueFiles.getValue("metadata/other.txt").copyBytes())

                val snapshot = ProOraInterop.prepareExport(context, document, "PSD custody controls", BLUE_ID,
                    emptyMap(), emptyMap(), emptySet(), ProLayeredFormat.PSD) {}
                assertFalse(snapshot.opaqueFiles.containsKey(ProOraExternalText.PATH))
                assertEquals(bytes != null, snapshot.notes.any { it.detail == PSD_OMISSION })
                val psd = ProPsdNativeBridge.prepareExport(context, document, "PSD custody controls", BLUE_ID)
                assertEquals(bytes != null, psd.review.any { it.detail == PSD_OMISSION })
                val psdBytes = ByteArrayOutputStream().also { ProPsdCodec.write(psd.document, it) }.toByteArray()
                val reopened = ProPsdNativeBridge.prepareImport(
                    ProPsdCodec.read(ByteArrayInputStream(psdBytes)), "PSD custody controls")
                val psdSources = ProOraSourceStore(context).stage(reopened.assets) {}
                try {
                    assertNull(reopened.materialize(context, psdSources.uris).oraExternalText)
                } finally { psdSources.discardUnadopted() }
                if (bytes == null) assertNull(document.oraExternalText)
                else assertArrayEquals(bytes, requireNotNull(document.oraExternalText).copyBytes())
            } finally {
                // Neither adapter-only batch is adopted by a host or named project.
                staged.discardUnadopted()
            }
        }
    }

    private fun external(bytes: ByteArray?, unsupported: Boolean = false, other: Boolean = false): ByteArray {
        val extra = if (unsupported) "<filter src=\"data/unknown.xml\"/>" else ""
        val xml = """<image xmlns:gz="urn:greenezone:openraster:1" version="0.0.6" name="External custody" w="32" h="32">
            <stack>
              <layer gz:id="68000000-0000-4000-8000-000000000002" name="Blue source" src="data/blue.png"
                x="16" y="8" opacity="1" visibility="visible" composite-op="svg:src-over" selected="true"/>
              <layer gz:id="68000000-0000-4000-8000-000000000001" name="Red source" src="data/red.png"
                x="0" y="8" opacity="1" visibility="visible" composite-op="svg:src-over"/>
            """ + extra + "</stack></image>"
        val merged = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val preview = try {
            for (y in 8..23) for (x in 0..31) merged.setPixel(x, y, if (x < 16) Color.RED else Color.BLUE)
            png(merged)
        } finally { merged.recycle() }
        val assets = mutableListOf("data/red.png" to solidPng(Color.RED), "data/blue.png" to solidPng(Color.BLUE))
        bytes?.let { assets += ProOraExternalText.PATH to it }
        if (other) assets += "metadata/other.txt" to OTHER_BYTES
        return independentOraArchive(xml, assets, preview, preview)
    }

    private fun zipEntries(bytes: ByteArray): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var ordinal = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                assertFalse("duplicate ZIP path " + entry.name, entries.containsKey(entry.name))
                if (ordinal++ == 0) {
                    assertEquals("mimetype", entry.name)
                    assertEquals(ZipEntry.STORED, entry.method)
                }
                entries[entry.name] = zip.readBytes()
            }
        }
        assertEquals("image/openraster", entries.getValue("mimetype").toString(Charsets.US_ASCII))
        return entries
    }

    private fun inspectOutput(bytes: ByteArray, expected: ByteArray) {
        val entries = zipEntries(bytes)
        assertArrayEquals(expected, entries.getValue("metadata/external.txt"))
        assertTrue(entries.containsKey("metadata/gz-loss-report.txt"))
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(StringReader(entries.getValue("stack.xml").toString(Charsets.UTF_8)))
        val order = mutableListOf<String>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "image" -> {
                    assertEquals("32", parser.getAttributeValue(null, "w"))
                    assertEquals("32", parser.getAttributeValue(null, "h"))
                }
                "layer" -> {
                    val name = requireNotNull(parser.getAttributeValue(null, "name"))
                    order += name
                    val blue = name == BLUE
                    assertTrue(name == RED || blue)
                    assertEquals(if (blue) BLUE_ID else RED_ID,
                        parser.getAttributeValue("urn:greenezone:openraster:1", "id"))
                    assertEquals(if (blue) "16" else "0", parser.getAttributeValue(null, "x"))
                    assertEquals("8", parser.getAttributeValue(null, "y"))
                    assertEquals(if (blue) .5f else 1f, requireNotNull(parser.getAttributeValue(null, "opacity")).toFloat(), 0f)
                    assertEquals("visible", parser.getAttributeValue(null, "visibility"))
                    assertEquals("svg:src-over", parser.getAttributeValue(null, "composite-op"))
                    if (blue) assertEquals("true", parser.getAttributeValue(null, "selected"))
                    else assertNotEquals("true", parser.getAttributeValue(null, "selected"))
                    val pixels = entries.getValue(requireNotNull(parser.getAttributeValue(null, "src")))
                    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(pixels, 0, pixels.size))
                    try {
                        assertEquals(16, bitmap.width)
                        assertEquals(16, bitmap.height)
                        for (y in 0..15) for (x in 0..15)
                            assertEquals(if (blue) Color.BLUE else Color.RED, bitmap.getPixel(x, y))
                    } finally { bitmap.recycle() }
                }
            }
        }
        assertEquals(listOf(BLUE, RED), order)
        val pixels = entries.getValue("mergedimage.png")
        val merged = requireNotNull(BitmapFactory.decodeByteArray(pixels, 0, pixels.size))
        try {
            assertEquals(32, merged.width)
            assertEquals(32, merged.height)
            for (y in 0..31) for (x in 0..31) {
                val color = when {
                    y !in 8..23 -> Color.TRANSPARENT
                    x < 16 -> Color.RED
                    else -> Color.argb(128, 0, 0, 255)
                }
                assertEquals("merged pixel " + x + "," + y, color, merged.getPixel(x, y))
            }
        } finally { merged.recycle() }
    }

    private fun payload() = "Opaque ORA custody\nunchanged bytes:\u0000\u0001 café\n".toByteArray(Charsets.UTF_8)

    private fun photo(number: Int, name: String, uri: Uri, x: Float): ProLayer =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x, scale = .5f,
            layerId = "69000000-0000-4000-8000-" + number.toString().padStart(12, '0')),
            sourceSize, placementId = "69000000-0000-4000-8001-" + number.toString().padStart(12, '0'))

    private fun png(bitmap: Bitmap): ByteArray =
        ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()

    private fun solidPng(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        return try { bitmap.eraseColor(color); png(bitmap) } finally { bitmap.recycle() }
    }

    private fun await(label: String, condition: () -> Boolean) {
        try { rule.waitUntil(15_000) { condition() } }
        catch (failure: Throwable) {
            throw AssertionError(label + "; last action=" + lastAction + "; " + stateDescription(), failure)
        }
    }

    private fun awaitWorkspace() {
        await("mounted Pro editor and enabled Options") {
            val canvasReady = rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
            val emptyReady = rule.onAllNodesWithText("Open a photo or create a canvas from Options.", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
            (canvasReady || emptyReady) &&
                rule.onAllNodes(hasText("Options", substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Options", substring = false).assertIsDisplayed().assertIsEnabled()
    }

    private fun waitText(label: String, substring: Boolean = false) =
        await("visible text: " + label) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }

    private fun option(label: String) {
        awaitWorkspace()
        tapText("Options")
        await("enabled option: " + label) {
            rule.onAllNodes(hasText(label, substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        tapText(label, scroll = true)
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        lastAction = "tap " + label
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun history(label: String) {
        lastAction = label
        rule.onNodeWithContentDescription(label, substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun media(owned: MutableList<Uri>, name: String, mime: String, bytes: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "oc" + System.nanoTime().toString().takeLast(8) + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
        return uri
    }

    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun removeOwnedFolder(id: String) {
        check(UUID.fromString(id).toString() == id)
        val vault = File(context.filesDir, "ora-sources-v1").canonicalFile
        val folder = File(vault, id).canonicalFile
        check(folder.parentFile == vault && folder.name == id)
        folder.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && file.name.endsWith(".png") &&
                NativeWorkFiles.validSha(file.name.removeSuffix(".png"))) check(file.delete())
        }
        check(!folder.exists() || folder.delete())
    }

    private inner class FixturePicker(var input: Uri?, private val output: Uri, private val onCreate: () -> Unit) :
        ActivityResultRegistryOwner {
        var imports = 0
        var destinations = 0
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                val intent = contract.createIntent(context, input)
                val chosen = when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                        assertTrue(ProOraLimits.MIME in requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)))
                        imports++
                        this@FixturePicker.input
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals(ProOraLimits.MIME, intent.type)
                        onCreate()
                        destinations++
                        output
                    }
                    else -> error("Unexpected provider route " + contract)
                }
                dispatchResult(requestCode, if (chosen == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                    chosen?.let { Intent().setData(it) })
            }
        }
    }

    companion object {
        private val OTHER_BYTES = "Another inert resource".toByteArray(Charsets.UTF_8)
        private const val PSD_OMISSION = "The metadata/external.txt resource remains in the native project and is not included in PSD."
        private const val RED = "Red source"
        private const val BLUE = "Blue source"
        private const val RED_ID = "68000000-0000-4000-8000-000000000001"
        private const val BLUE_ID = "68000000-0000-4000-8000-000000000002"
    }
}

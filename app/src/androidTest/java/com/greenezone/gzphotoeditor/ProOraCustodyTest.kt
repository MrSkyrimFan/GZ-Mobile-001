package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect as AndroidRect
import android.net.Uri
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.provider.MediaStore
import android.util.Xml
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.nativeOwnerKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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
        val host = OraCustodyHost(context)
        var psd: ReciprocalPsdCustody? = null
        val firstFailure = AtomicReference<Throwable>()
        fun recordFailure(problem: Throwable) {
            if (!firstFailure.compareAndSet(null, problem)) {
                val original = requireNotNull(firstFailure.get())
                if (original !== problem) original.addSuppressed(problem)
            }
        }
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
                    ", imports=" + picker.imports + ", hostRendered=" + host.rendered.get()
            }
            val initialOwner = session.value.ownerId
            host.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            awaitPsd(PsdCustodyCutoff(), "initial populated Pro workspace and enabled Options") {
                rule.runOnUiThread {
                    host.initialWorkspaceRefusal {
                        val owner = session.value.ownerId
                        val document = live.value
                        when {
                            owner != initialOwner -> "initial Pro document owner changed"
                            document != dirty -> "initial Pro seed document differs; observed layers=" +
                                document.layers.size + " expected=" + dirty.layers.size
                            else -> null
                        }
                    }
                }
            }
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
            val oraOutputBytes = read(output)
            inspectOutput(oraOutputBytes, expected)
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

            val sentinel = byteArrayOf(23, 29, 31)
            val psdOutput = media(owned, "custody-out.psd", ProPsdCodec.MIME, sentinel)
            val namedBytes = rawNamedPsdBytes(saved.project)
            val beforePsd = rule.runOnIdle { session.value }
            val psdGeneration = rule.runOnIdle { generation.intValue }
            assertEquals(imported, beforePsd.resetDocument)
            assertEquals(saved.project, beforePsd.saveTarget.savedRef)
            assertEquals(BLUE_ID, edited.layers[beforePsd.selectedLayer].layerId)
            val protectedDocuments = listOf(edited, imported) +
                (beforePsd.history.undo + beforePsd.history.redo).flatMap {
                    listOfNotNull(it.document, it.resetDocument)
                }
            val protectedUris = protectedDocuments.flatMap { document -> document.layers.map { it.uri } }
                .filter { it.startsWith("content://") }.toSet()
            val independentlyKnown = (originals + frozenSources).keys.map { it.toString() }.toSet()
            check(protectedUris.containsAll(frozenSources.keys.map { it.toString() }) &&
                independentlyKnown.containsAll(protectedUris)) { "PSD protected layer sources are outside known custody" }
            val reciprocal = ReciprocalPsdCustody(beforePsd.nativeOwnerKey(), edited, imported, protectedUris,
                expected, psdOutput)
            psd = reciprocal
            fun livePsdRefusal(): String? {
                val observed = session.value
                return when {
                    generation.intValue != psdGeneration || observed.ownerId != beforePsd.ownerId ||
                        observed.nativeOwnerKey() != beforePsd.nativeOwnerKey() -> "named Pro mount or owner changed"
                    observed.contentRevision != beforePsd.contentRevision ||
                        observed.sourceRevision != beforePsd.sourceRevision -> "named Pro revision changed"
                    observed.saveTarget != beforePsd.saveTarget -> "named Pro target changed"
                    observed.selectedLayer != beforePsd.selectedLayer -> "named Pro selection changed"
                    live.value != edited -> "live Current changed"
                    observed.resetDocument != imported -> "live Reset changed"
                    observed.history != beforePsd.history -> "ordered live history changed"
                    else -> null
                }
            }
            exportReciprocalPsd(picker, host, journal, reciprocal, psdOutput, sentinel, expected,
                ::livePsdRefusal, ::recordFailure, firstFailure::get)
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            assertArrayEquals(oraOutputBytes, read(output))
            namedBytes.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
            assertPriorCustody()
            frozenSources.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertTrue(runCatching { resolver.openInputStream(input)?.use { it.read() } }.getOrNull() == null)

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
        } catch (problem: Throwable) {
            recordFailure(problem)
        } finally {
            fun cleanup(action: () -> Unit) {
                try { action() } catch (problem: Throwable) { recordFailure(problem) }
            }
            cleanup {
                val cutoff = PsdCustodyCutoff()
                host.drain(cutoff)
                check(proPublicationAbsent()) { "Retained unresolved Pro journal publication" }
                val pending = journal.read(ExportWorkspace.PRO)
                if (pending != null && pending.id in ownedExports && pending.mime == ProOraLimits.MIME) {
                    val transfer = ProOraExportTransfer(context)
                    val request = requireNotNull(ProOraPreparedExport.decode(pending)) {
                        "Retained an unreadable previous OpenRaster request"
                    }
                    check(request.format == ProLayeredFormat.OPEN_RASTER)
                    transfer.verify(request.stage)
                    check(journal.read(ExportWorkspace.PRO) == pending) { "Previous OpenRaster request changed" }
                    cutoff.requireTime("retire the drained OpenRaster request")
                    check(journal.discard(pending))
                    check(proJournalAbsent())
                    cutoff.requireTime("retire the exact drained OpenRaster stage")
                    transfer.discard(request.stage)
                }
                psd?.retire(journal, host.drained, cutoff)
                check(proJournalAbsent()) { "Kept invocation files because Pro journal custody is unresolved" }
                live.value.layers.filter { it.layerId in setOf(RED_ID, BLUE_ID) }.forEach { layer ->
                    val uri = Uri.parse(layer.uri)
                    if (runCatching { ProOraSourceStore.requireSource(context, uri) }.getOrDefault(false)) {
                        adoptedFolders += uri.pathSegments[1]
                    }
                }
                cleanup { ProStore.delete(context, savedName) }
                cleanup { ProStore.delete(context, priorName) }
                adoptedFolders.forEach { folder -> cleanup { removeOwnedFolder(folder) } }
                owned.forEach { uri -> cleanup { resolver.delete(uri, null, null) } }
                stateDescription = { "fixture retired" }
            }
        }
        firstFailure.get()?.let { throw it }
    }

    private inner class OraCustodyHost(private val activity: ComponentActivity) {
        private val ownerJob = Job()
        private val allowContent = mutableStateOf(true)
        private var view: ComposeView? = null
        private var recomposer: Recomposer? = null
        private var token: android.os.IBinder? = null
        val rendered = AtomicBoolean(false)
        var drained = false
            private set
        val acceptsDelivery get() = allowContent.value && view?.isAttachedToWindow == true

        fun setContent(content: @Composable () -> Unit) {
            rule.activityRule.scenario.onActivity { attached ->
                check(attached === activity) { "ORA custody mount Activity changed" }
                check(view == null) { "ORA custody host was already mounted" }
                check(allowContent.value) { "ORA custody host was already retired" }
                val composeView = ComposeView(attached)
                view = composeView
                val owned = composeView.createLifecycleAwareWindowRecomposer(
                    coroutineContext = ownerJob, lifecycle = attached.lifecycle
                )
                recomposer = owned
                composeView.setParentCompositionContext(owned)
                composeView.setContent {
                    if (allowContent.value) {
                        LaunchedEffect(composeView) {
                            val effect = currentCoroutineContext()[Job]
                            val ownedEffect = ownerJob.children.any { parent ->
                                parent.children.any { it === effect }
                            }
                            withFrameNanos {
                                rendered.set(ownedEffect && composeView.isAttachedToWindow &&
                                    Looper.myLooper() == Looper.getMainLooper())
                            }
                        }
                        content()
                    }
                }
                attached.addContentView(composeView, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
                token = composeView.windowToken
                requireAttached()
            }
        }

        fun requireAttached() {
            check(Looper.myLooper() === Looper.getMainLooper())
            val composeView = checkNotNull(view)
            check(acceptsDelivery && token != null && composeView.windowToken == token &&
                activity.window.decorView.windowToken == token) { "ORA custody host window or mount changed" }
            check(composeView.findViewTreeLifecycleOwner() === activity &&
                composeView.findViewTreeViewModelStoreOwner() === activity &&
                composeView.findViewTreeSavedStateRegistryOwner() === activity) {
                "ORA custody host Activity ViewTree owners changed"
            }
        }

        fun initialWorkspaceRefusal(seedRefusal: () -> String?): String? {
            check(Looper.myLooper() === Looper.getMainLooper())
            if (!rendered.get()) return "initial owned frame rendered=false"
            if (!allowContent.value) return "initial host admits content=false"
            val host = view ?: return "initial Compose host absent"
            if (!host.isAttachedToWindow) return "initial Compose host attached=false"
            val expectedToken = token ?: return "initial Compose host token absent"
            if (host.windowToken != expectedToken || activity.window.decorView.windowToken != expectedToken) {
                return "initial Compose host or Activity window changed"
            }
            if (host.findViewTreeLifecycleOwner() !== activity ||
                host.findViewTreeViewModelStoreOwner() !== activity ||
                host.findViewTreeSavedStateRegistryOwner() !== activity) {
                return "initial Compose host Activity owners changed"
            }
            val childCount = host.childCount
            if (childCount != 1) return "initial Compose root count=$childCount expected=1"
            val child = host.getChildAt(0)
            val root = child as? ViewRootForTest ?: return "initial child has no Android Compose root"
            if (root.view !== child || child.parent !== host || child.windowToken != expectedToken) {
                return "initial Android Compose root or window differs"
            }
            if (!child.isShown) return "initial Android Compose root shown=false"
            if (root.hasPendingMeasureOrLayout) return "initial Android Compose root layout pending=true"
            seedRefusal()?.let { return it }

            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
            val canvases = nodes.filter(hasContentDescription("Pro editable composition", substring = false)::matches)
            val canvas = canvases.singleOrNull()
                ?: return "initial populated canvas count=" + canvases.size + " expected=1"
            val choices = nodes.filter(hasText("Options", substring = false)::matches)
            val options = choices.singleOrNull() ?: return "initial Options count=" + choices.size + " expected=1"
            if (!hasTestTag("workspace-options").matches(options)) return "initial Options anchor changed"
            if (!isEnabled().matches(options)) return "initial Options enabled=false"

            if (generateSequence<View>(child) { it.parent as? View }.any { !it.matrix.isIdentity }) {
                return "initial Android Compose root hierarchy transformed=true"
            }
            val visible = AndroidRect()
            if (!child.getLocalVisibleRect(visible)) return "initial Android Compose root visible=false"
            // The visible rectangle and both semantics bounds use the same Compose root coordinates.
            val bounds = Rect(visible.left.toFloat(), visible.top.toFloat(),
                visible.right.toFloat(), visible.bottom.toFloat())
            fun isDisplayed(node: SemanticsNode): Boolean =
                node.root === root && generateSequence(node.layoutInfo) { it.parentInfo }.all { it.isPlaced } &&
                    !node.boundsInRoot.intersect(bounds).isEmpty
            if (!isDisplayed(canvas)) return "initial populated canvas displayed=false"
            if (!isDisplayed(options)) return "initial Options displayed=false"
            return null
        }

        fun dialogOwnerRefusal(root: ViewRootForTest): String? {
            val view = root.view
            val window = (view.parent as? DialogWindowProvider)?.window ?: return "PSD dialog Window provider absent"
            return when {
                view.findViewTreeLifecycleOwner() !== activity ||
                    view.findViewTreeViewModelStoreOwner() !== activity ||
                    view.findViewTreeSavedStateRegistryOwner() !== activity -> "PSD dialog belongs to a foreign Activity"
                window.decorView !== view.rootView || window.decorView === activity.window.decorView ->
                    "PSD dialog has a foreign or Activity decor"
                window.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0 ->
                    "PSD dialog touchable=false"
                else -> null
            }
        }

        fun drain(cutoff: PsdCustodyCutoff) {
            if (drained) return
            check(Looper.myLooper() != Looper.getMainLooper())
            rule.runOnUiThread {
                allowContent.value = false
                try {
                    view?.let { composeView ->
                        (composeView.parent as? ViewGroup)?.removeView(composeView)
                        composeView.disposeComposition()
                        check(!composeView.isAttachedToWindow) { "ORA custody host remained attached" }
                    }
                } finally {
                    try { recomposer?.cancel() } finally { ownerJob.cancel() }
                }
            }
            val remaining = cutoff.remaining()
            check(remaining > 0) { "No time remains to verify ORA custody host retirement" }
            var lastSafe = "owned view detached and cancellation requested"
            val finished = runBlocking {
                withTimeoutOrNull(remaining) {
                    recomposer?.currentState?.first { it == Recomposer.State.ShutDown }
                    lastSafe = "owned recomposer shut down"
                    ownerJob.join()
                    true
                }
            }
            check(finished == true) { "ORA custody producer drain expired after $lastSafe" }
            cutoff.requireTime("ORA custody host retirement")
            drained = true
        }
    }

    private fun exportReciprocalPsd(
        picker: FixturePicker, host: OraCustodyHost, journal: PendingExportJournal,
        custody: ReciprocalPsdCustody, output: Uri, sentinel: ByteArray, note: ByteArray,
        liveRefusal: () -> String?, recordFailure: (Throwable) -> Unit, firstFailure: () -> Throwable?
    ) {
        val cutoff = PsdCustodyCutoff()
        val dialog = hasTestTag("pro-psd-review") and hasAnyAncestor(isDialog())
        val title = hasText("Export PSD", substring = false) and hasAnyAncestor(dialog)
        val inside = hasAnyAncestor(dialog)
        val expected = "metadata/external.txt — " + PSD_OMISSION
        val loss = hasText(expected, substring = false) and inside
        val allNotes = hasText("metadata/external.txt", substring = true)
        val chooseText = hasText("Choose destination…", substring = false) and inside
        val options = hasText("Options", substring = false)
        val command = hasText("Export PSD…", substring = false)
        val choose = chooseText and hasClickAction()
        var reviewed: SemanticsNode? = null
        var action: SemanticsNode? = null

        fun custodyRefusal(): String? {
            host.requireAttached()
            return liveRefusal()
        }

        fun readReview(root: ViewRootForTest, requireVisible: Boolean): String? {
            custodyRefusal()?.let { return it }
            if (!root.view.isAttachedToWindow || !root.view.hasWindowFocus() || root.view.windowToken == null) {
                return "the PSD review window is detached or unfocused"
            }
            host.dialogOwnerRefusal(root)?.let { return it }
            if (root.hasPendingMeasureOrLayout) return "the PSD review awaits measurement"
            val raw = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
            val tagged = raw.filter(dialog::matches)
            if (tagged.size != 1) return "focused PSD review count=" + tagged.size
            val review = tagged.single()
            if (review.root !== root || !review.layoutInfo.isAttached || !review.layoutInfo.isPlaced) {
                return "the tagged PSD review is no longer placed in the focused root"
            }
            val titles = raw.filter(title::matches)
            if (titles.size != 1) return "PSD review title count=" + titles.size
            val notes = raw.filter(allNotes::matches)
            if (notes.size != 1) return "native note omission row count=" + notes.size
            val row = notes.single()
            if (row.root !== root || !inside.matches(row)) return "native note loss is outside the tagged review"
            val labels = row.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            if (labels != listOf(expected)) return "the row does not state the exact native-only PSD omission"
            val displayedLabels = raw.filter(chooseText::matches)
            if (displayedLabels.size != 1) return "PSD Choose label count=" + displayedLabels.size
            val merged = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
            val targets = merged.filter(choose::matches)
            if (targets.size != 1) return "PSD Choose action count=" + targets.size
            val control = targets.single()
            if (titles.single().root !== root || control.root !== root) return "PSD review or action has foreign ownership"
            if (!isEnabled().matches(control)) return "PSD Choose action disabled"
            psdPlacementRefusal(control)?.let { return "PSD Choose action: $it" }
            if (requireVisible) psdPlacementRefusal(row)?.let { return "exact PSD note: $it" }
            reviewed = review
            action = control
            return null
        }

        fun reviewRefusal(requireVisible: Boolean): String? {
            val dialogs = rule.onAllNodes(dialog, useUnmergedTree = true).fetchSemanticsNodes()
            if (dialogs.size != 1) return "PSD review root count=" + dialogs.size
            val root = dialogs.single().root as? ViewRootForTest ?: return "PSD review has no Android root"
            return rule.runOnUiThread { readReview(root, requireVisible) }
        }

        rule.runOnUiThread {
            check(custodyRefusal() == null)
            picker.psdDestination = { intent, deliver ->
                try {
                    cutoff.requireTime("observe the PSD destination callback")
                    check(custodyRefusal() == null) { "PSD callback changed mounted Pro custody" }
                    val pending = requireNotNull(journal.read(ExportWorkspace.PRO)) { "PSD PICKING record absent" }
                    custody.acceptPicker(intent, pending, cutoff)
                    assertArrayEquals(sentinel, read(output))
                    deliver(output) {
                        check(custodyRefusal() == null) { "PSD destination no longer has the named owner" }
                        custody.authorizeDelivery(output, journal, cutoff)
                    }
                } catch (problem: Throwable) {
                    recordFailure(problem)
                    // ActivityResult launch expects Exception, but the fixture still retains the original Throwable.
                    if (problem is Exception) throw problem
                    throw IllegalStateException("The PSD destination was refused", problem)
                }
            }
        }
        check(proJournalAbsent()) { "The Pro journal is occupied before the reciprocal PSD review" }
        val optionButton = options and isEnabled()
        lastAction = "open Options for reciprocal PSD"
        rule.onNode(optionButton).assertIsDisplayed().performTouchInput {
            cutoff.requireTime(lastAction)
            click(center)
        }
        awaitPsd(cutoff, "reciprocal PSD command") {
            val matches = rule.onAllNodes(command).fetchSemanticsNodes()
            rule.runOnUiThread(::custodyRefusal) ?: when {
                matches.size != 1 -> "PSD command count=" + matches.size
                !isEnabled().matches(matches.single()) -> "PSD command disabled"
                else -> null
            }
        }
        lastAction = "touch Export PSD"
        rule.onNode(command and hasClickAction()).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput {
                cutoff.requireTime(lastAction)
                click(center)
            }
        awaitPsd(cutoff, "note-specific PSD review") { reviewRefusal(requireVisible = false) }
        val originalReview = requireNotNull(reviewed)
        val originalRoot = originalReview.root as ViewRootForTest
        val window = rule.runOnUiThread { requireNotNull(originalRoot.view.windowToken) }
        val exactReview = SemanticsMatcher("the admitted PSD review") {
            it.id == originalReview.id && it.root === originalRoot && it.layoutInfo === originalReview.layoutInfo
        }
        val exactLoss = loss and hasAnyAncestor(exactReview)
        rule.onNode(exactLoss, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertArrayEquals(sentinel, read(output))
        check(proJournalAbsent() && rule.runOnUiThread { picker.psdDestinations == 0 }) {
            "Destination custody appeared before the PSD review"
        }
        val refusal = reviewRefusal(requireVisible = true)
        check(refusal == null && requireNotNull(reviewed).layoutInfo === originalReview.layoutInfo) {
            refusal ?: "the original PSD review was replaced"
        }
        val admitted = requireNotNull(action)
        val exactAction = SemanticsMatcher("the admitted PSD Choose action") {
            it.id == admitted.id && it.layoutInfo === admitted.layoutInfo && it.root === originalRoot
        }
        lastAction = "touch the reviewed PSD Choose destination"
        rule.onNode(choose and exactAction and hasAnyAncestor(exactReview))
            .assertIsDisplayed().assertIsEnabled().tryPerformAccessibilityChecks()
        dispatchOwnedPsdChoose(originalRoot, window, cutoff) {
            val currentRefusal = readReview(originalRoot, requireVisible = true)
            check(currentRefusal == null && requireNotNull(reviewed).layoutInfo === originalReview.layoutInfo &&
                requireNotNull(action).id == admitted.id && requireNotNull(action).layoutInfo === admitted.layoutInfo) {
                currentRefusal ?: "PSD review or Choose owner changed before delivery"
            }
            requireNotNull(action).boundsInRoot
        }

        awaitPsd(cutoff, "reciprocal PSD retirement") {
            firstFailure()?.let { throw it }
            val roots = rule.onAllNodes(dialog, useUnmergedTree = true).fetchSemanticsNodes()
            val editor = rule.onAllNodes(optionButton).fetchSemanticsNodes()
            rule.runOnUiThread {
                custodyRefusal() ?: when {
                    picker.psdDestinations != 1 -> "exact PSD result absent or repeated"
                    custody.stagedBytes == null -> "no exact stage bytes captured"
                    else -> null
                }
            } ?: when {
                !proJournalAbsent() || journal.read(ExportWorkspace.PRO) != null -> "PSD journal has not retired"
                !custody.stageRetired() -> "PSD stage has not retired"
                roots.isNotEmpty() -> "PSD review has not retired"
                editor.size != 1 -> "named Pro Options count=" + editor.size
                else -> null
            }
        }
        val bytes = boundedPsd(requireNotNull(resolver.openInputStream(output)), cutoff)
        assertArrayEquals(requireNotNull(custody.stagedBytes), bytes)
        assertReciprocalPsd(bytes, note)
        cutoff.requireTime("prove independent reciprocal PSD output")
        rule.runOnUiThread { picker.psdDestination = null }
    }

    private data class PsdHit(val bounds: Rect, val originX: Int, val originY: Int)

    /** Use the pinned Compose Android click sequence on the verified Dialog root. */
    private fun dispatchOwnedPsdChoose(
        root: ViewRootForTest, token: android.os.IBinder, cutoff: PsdCustodyCutoff, readBounds: () -> Rect
    ) {
        rule.runOnUiThread {
            val view = root.view
            val window = requireNotNull((view.parent as? DialogWindowProvider)?.window)
            val decor = window.decorView
            val observer = view.viewTreeObserver
            check(observer.isAlive) { "PSD Choose focus observer is not active" }
            var detached = false
            var lostFocus = false
            val attached = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) { detached = true }
            }
            val focused = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (!focused) lostFocus = true
            }
            fun ownsAttachment(): Boolean =
                !detached && root.view === view && view.isAttachedToWindow && view.windowToken === token &&
                    view.rootView === decor && window.decorView === decor &&
                    (view.parent as? DialogWindowProvider)?.window === window

            fun admit(step: String): PsdHit {
                cutoff.requireTime("before PSD Choose $step observation")
                check(ownsAttachment() && !lostFocus && view.hasWindowFocus()) {
                    "PSD Choose lost the admitted attachment or focus before $step"
                }
                check(view.matrix.isIdentity) { "PSD Choose View transform changed before $step" }
                val bounds = readBounds()
                val center = bounds.clickCenter()
                check(bounds.contains(center) &&
                    Rect(0f, 0f, view.width.toFloat(), view.height.toFloat()).contains(center)) {
                    "PSD Choose center is outside the owned action or View before $step"
                }
                val origin = IntArray(2).also(view::getLocationOnScreen)
                cutoff.requireTime("after PSD Choose $step observation")
                return PsdHit(bounds, origin[0], origin[1])
            }

            val downTime = rule.mainClock.currentTime
            var down: PsdHit? = null
            var downMayHaveReached = false
            var first: Throwable? = null
            fun send(hit: PsdHit, code: Int, step: String, time: Long): Boolean =
                sendPsdTouch(view, hit, code, downTime, time, onUpHandled = { downMayHaveReached = false }) {
                    if (code != MotionEvent.ACTION_CANCEL) {
                        check(ownsAttachment() && !lostFocus && view.hasWindowFocus()) {
                            "PSD Choose owner changed at $step dispatch"
                        }
                        cutoff.requireTime("immediately before PSD Choose $step dispatch")
                    }
                    if (code == MotionEvent.ACTION_DOWN) downMayHaveReached = true
                }

            try {
                view.addOnAttachStateChangeListener(attached)
                observer.addOnWindowFocusChangeListener(focused)
                val initial = admit("DOWN")
                down = initial
                check(send(initial, MotionEvent.ACTION_DOWN, "DOWN", downTime)) { "PSD Choose DOWN was declined" }
                rule.mainClock.advanceTimeBy(16L, ignoreFrameDuration = true)
                val upTime = downTime + 16L
                check(admit("MOVE") == initial) { "PSD Choose geometry changed before MOVE" }
                // Compose Android ignores a stationary MOVE; the original click still sends it.
                send(initial, MotionEvent.ACTION_MOVE, "MOVE", upTime)
                check(admit("UP") == initial) { "PSD Choose geometry changed before UP" }
                check(send(initial, MotionEvent.ACTION_UP, "UP", upTime)) { "PSD Choose UP was declined" }
                rule.mainClock.scheduler.runCurrent()
            } catch (problem: Throwable) {
                first = problem
                if (downMayHaveReached && ownsAttachment()) preservePsdFailure(problem) {
                    val origin = IntArray(2).also(view::getLocationOnScreen)
                    val cancel = requireNotNull(down).copy(originX = origin[0], originY = origin[1])
                    send(cancel, MotionEvent.ACTION_CANCEL, "CANCEL", rule.mainClock.currentTime)
                }
                throw problem
            } finally {
                preservePsdFailure(first) {
                    try {
                        if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focused)
                    } finally {
                        view.removeOnAttachStateChangeListener(attached)
                    }
                }
            }
        }
    }

    private fun Rect.clickCenter() =
        Offset(left + width.roundToInt() / 2f, top + height.roundToInt() / 2f)

    private fun sendPsdTouch(
        view: View, hit: PsdHit, code: Int, downTime: Long, time: Long,
        onUpHandled: () -> Unit, before: () -> Unit
    ): Boolean {
        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val center = hit.bounds.clickCenter()
        val position = MotionEvent.PointerCoords().apply { x = hit.originX + center.x; y = hit.originY + center.y }
        val event = MotionEvent.obtain(downTime, time, code, 1, arrayOf(pointer), arrayOf(position),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        var first: Throwable? = null
        try {
            event.offsetLocation(-hit.originX.toFloat(), -hit.originY.toFloat())
            before()
            val handled = view.dispatchTouchEvent(event)
            if (handled && code == MotionEvent.ACTION_UP) onUpHandled()
            return handled
        } catch (problem: Throwable) {
            first = problem
            throw problem
        } finally {
            preservePsdFailure(first) { event.recycle() }
        }
    }

    private fun preservePsdFailure(first: Throwable?, cleanup: () -> Unit) {
        try {
            cleanup()
        } catch (problem: Throwable) {
            if (first == null) throw problem
            if (first !== problem) first.addSuppressed(problem)
        }
    }

    private fun psdPlacementRefusal(node: SemanticsNode): String? {
        if (!node.layoutInfo.isAttached) return "attached=false"
        if (!node.layoutInfo.isPlaced) return "placed=false"
        val bounds = node.boundsInRoot
        if (bounds.isEmpty) return "visible bounds empty=true"
        val origin = node.positionInRoot
        val right = origin.x + node.size.width
        val bottom = origin.y + node.size.height
        return when {
            bounds.left > origin.x -> "left visible=" + bounds.left + " expected=" + origin.x
            bounds.top > origin.y -> "top visible=" + bounds.top + " expected=" + origin.y
            bounds.right < right -> "right visible=" + bounds.right + " expected=" + right
            bounds.bottom < bottom -> "bottom visible=" + bounds.bottom + " expected=" + bottom
            else -> null
        }
    }

    private class PsdCustodyCutoff {
        private val end = android.os.SystemClock.elapsedRealtime() + 15_000L
        fun remaining() = end - android.os.SystemClock.elapsedRealtime()
        fun requireTime(phase: String) { check(remaining() > 0) { "PSD cutoff expired at $phase" } }
    }

    private fun awaitPsd(cutoff: PsdCustodyCutoff, phase: String, sample: () -> String?) {
        var firstRefusal: String? = null
        var latestRefusal: String? = null
        var current = "no sample"
        fun timedOut(cause: Throwable? = null): Nothing {
            throw AssertionError(phase + "; first refusal=" + (firstRefusal ?: "none") +
                "; latest refusal=" + (latestRefusal ?: "none") + "; current=" + current, cause)
        }
        val remaining = cutoff.remaining()
        if (remaining <= 0) timedOut()
        try {
            rule.waitUntil(remaining) {
                if (cutoff.remaining() <= 0) timedOut()
                val refusal = sample()
                current = refusal ?: "matched"
                if (refusal != null) {
                    if (firstRefusal == null) firstRefusal = refusal
                    latestRefusal = refusal
                }
                if (cutoff.remaining() <= 0) {
                    if (refusal == null) current = "matching sample returned after cutoff"
                    timedOut()
                }
                refusal == null
            }
        } catch (failure: ComposeTimeoutException) {
            timedOut(failure)
        }
    }

    private fun proJournalFile() = File(context.filesDir, "pending-exports/PRO.json")

    private fun proPublicationAbsent(base: File = proJournalFile()): Boolean {
        val directory = requireNotNull(base.parentFile).toPath()
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return true
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return false
        return listOf(".save-pending", ".save-pending.bak", ".save-pending.new").all { suffix ->
            Files.notExists(File(base.path + suffix).toPath(), LinkOption.NOFOLLOW_LINKS)
        } && !NamedProjectIdentity.hasPendingPublication(base)
    }

    private fun proJournalAbsent(): Boolean {
        val base = proJournalFile()
        return proPublicationAbsent(base) && listOf("", ".bak", ".new").all { suffix ->
            Files.notExists(File(base.path + suffix).toPath(), LinkOption.NOFOLLOW_LINKS)
        }
    }

    private fun rawNamedPsdBytes(ref: NamedProjectRef): Map<File, ByteArray> {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ref.name.toByteArray(Charsets.UTF_8))
        val main = File(context.filesDir, "gz_pro_projects/$key.gzpro")
        val identity = File(context.filesDir, "named-project-identities/pro/$key.id")
        check(NativeWorkFiles.regular(main) && NativeWorkFiles.regular(identity))
        val bytes = main.readBytes()
        val id = identity.readBytes()
        assertEquals(ref.version, NativeWorkFiles.digest(bytes))
        assertEquals(ref.id, id.toString(Charsets.UTF_8))
        return mapOf(main to bytes, identity to id)
    }

    private fun boundedPsd(input: java.io.InputStream, cutoff: PsdCustodyCutoff): ByteArray = input.use { stream ->
        val bytes = ByteArray(65_537)
        var size = 0
        while (size < bytes.size) {
            cutoff.requireTime("read bounded PSD bytes")
            val count = stream.read(bytes, size, bytes.size - size)
            if (count < 0) break
            check(count > 0) { "PSD stream stalled" }
            size += count
        }
        check(size in 1..65_536) { "PSD stream exceeds the fixture bound" }
        cutoff.requireTime("finish bounded PSD read")
        bytes.copyOf(size)
    }

    private inner class ReciprocalPsdCustody(
        private val owner: String, private val current: ProDocument, private val reset: ProDocument,
        private val sources: Set<String>, private val noteBytes: ByteArray, private val destination: Uri
    ) {
        private val directory = File(context.filesDir, "ora-exports-v1")
        private val transfer = ProOraExportTransfer(context)
        private val baseline = stageNames()
        var picked: PendingExport? = null
            private set
        var stagedBytes: ByteArray? = null
            private set
        var stage: ProOraExportStage? = null
            private set
        var deliveryAttempted = false
            private set

        private fun stageNames(): Set<String> {
            if (Files.notExists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptySet()
            check(Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS))
            return requireNotNull(directory.list()).toSet()
        }

        private fun stagePath(stage: ProOraExportStage) = File(directory, stage.id + ".psd")

        private fun exact(pending: PendingExport): ProOraPreparedExport {
            check(pending.workspace == ExportWorkspace.PRO && pending.nativeOwnerId == owner) {
                "PSD pending owner or workspace differs"
            }
            check(pending.mime == ProPsdCodec.MIME && pending.filename == PSD_FILENAME) {
                "PSD pending format or title differs"
            }
            val request = requireNotNull(ProOraPreparedExport.decode(pending)) { "Unreadable PSD pending recipe" }
            check(request.encode() == pending.recipe && request.format == ProLayeredFormat.PSD)
            check(request.primary == current && request.reset == reset && current != reset) {
                "PSD pending Current or Reset differs"
            }
            check(request.protectedSourceUris == sources) { "PSD pending protected sources differ" }
            check(stagePath(request.stage).name !in baseline && request.stage.bytes in 1L..65_536L) {
                "PSD stage was present before this invocation or exceeds its fixture bound"
            }
            check(stage == null || stage == request.stage) { "PSD stage changed" }
            val admitted = picked
            if (admitted != null) {
                val projected = pending.copy(phase = admitted.phase, destination = admitted.destination)
                check(admitted == projected) { "PSD pending record changed" }
            }
            return request
        }

        fun acceptPicker(intent: Intent, pending: PendingExport, cutoff: PsdCustodyCutoff) {
            check(picked == null && !deliveryAttempted) { "PSD destination callback repeated" }
            check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.hasCategory(Intent.CATEGORY_OPENABLE) &&
                intent.type == ProPsdCodec.MIME && intent.getStringExtra(Intent.EXTRA_TITLE) == PSD_FILENAME) {
                "PSD destination contract differs"
            }
            check(pending.phase == PendingExportPhase.PICKING && pending.destination == null &&
                pending.uncertainDestinations.isEmpty()) { "PSD request has already acquired destination custody" }
            val request = exact(pending)
            stage = request.stage
            picked = pending
            cutoff.requireTime("verify exact PSD stage before destination")
            val file = transfer.verify(request.stage)
            val bytes = boundedPsd(file.inputStream(), cutoff)
            check(bytes.size.toLong() == request.stage.bytes && NativeWorkFiles.digest(bytes) == request.stage.sha256)
            assertReciprocalPsd(bytes, noteBytes)
            stagedBytes = bytes
        }

        fun authorizeDelivery(uri: Uri, journal: PendingExportJournal, cutoff: PsdCustodyCutoff) {
            check(!deliveryAttempted && uri == destination && uri.toString() !in sources) {
                "The supplied PSD destination is not the fixture's fresh owned URI"
            }
            check(journal.read(ExportWorkspace.PRO) == requireNotNull(picked)) {
                "PSD request changed before destination admission"
            }
            cutoff.requireTime("deliver the exact typed PSD destination")
            deliveryAttempted = true
        }

        fun stageRetired(): Boolean = stage?.let {
            Files.notExists(stagePath(it).toPath(), LinkOption.NOFOLLOW_LINKS)
        } == true

        fun retire(journal: PendingExportJournal, drained: Boolean, cutoff: PsdCustodyCutoff) {
            check(drained) { "Retained PSD inputs because the mounted producer did not retire" }
            check(proPublicationAbsent()) { "Retained the unresolved PSD journal publication" }
            val pending = journal.read(ExportWorkspace.PRO)
            if (pending != null) {
                val request = exact(pending)
                val permitted = if (pending.phase == PendingExportPhase.PICKING || pending.phase == PendingExportPhase.RETRY) {
                    pending.destination == null
                } else deliveryAttempted && pending.destination == destination.toString() && picked != null
                check(permitted && pending.uncertainDestinations.isEmpty()) { "Retained PSD destination custody is unknown" }
                transfer.verify(request.stage)
                check(journal.read(ExportWorkspace.PRO) == pending) { "PSD pending record changed before retirement" }
                cutoff.requireTime("retire the exact PSD pending identity")
                check(journal.discard(pending)) { "PSD pending record changed during retirement" }
                stage = request.stage
            }
            check(proJournalAbsent()) { "PSD raw pending state is unreadable or still occupied" }
            val owned = stage
            if (owned != null && !stageRetired()) {
                transfer.verify(owned)
                check(proJournalAbsent())
                cutoff.requireTime("retire the exact drained PSD stage")
                transfer.discard(owned)
                check(stageRetired()) { "PSD stage did not retire" }
            }
            // A review-only PSD lacks the native project name. File shape or a matching image
            // cannot identify an unclaimed archive, including when a foreign producer left it.
            check(stageNames().all { it in baseline }) { "Retained an unattributed layered review file" }
        }
    }

    /** The reciprocal check admits only this two-layer, raw 8-bit RGB PSD. */
    private fun assertReciprocalPsd(bytes: ByteArray, note: ByteArray) {
        check(bytes.size in 1..65_536)
        val leaked = (0..bytes.size - note.size).any { start ->
            note.indices.all { index -> bytes[start + index] == note[index] }
        }
        check(!leaked) { "Native ORA resource leaked into PSD" }
        val file = PsdWire(ByteBuffer.wrap(bytes))
        check(file.code() == "8BPS" && file.i16() == 1)
        file.padding(6)
        check(file.i16() == 4 && file.i32() == 32 && file.i32() == 32)
        check(file.i16() == 8 && file.i16() == 3 && file.i32() == 0)

        val resources = file.block()
        check(resources.code() == "8BIM" && resources.i16() == 1039)
        check(resources.pascal(2).isEmpty())
        check(resources.block(pad = true).allBytes().contentEquals(
            PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB))) { "PSD sRGB profile changed" }
        check(resources.code() == "8BIM" && resources.i16() == 1069)
        check(resources.pascal(2).isEmpty())
        val selection = resources.block(pad = true)
        check(selection.i16() == 1)
        val selected = selection.i32()
        check(selection.empty && resources.empty) { "Unexpected PSD document resource" }

        val outer = file.block()
        val info = outer.block()
        check(info.i16() == -2)
        val recordIds = List(2) { index ->
            val blue = index == 1
            val name = if (blue) BLUE else RED
            check(List(4) { info.i32() } == listOf(8, index * 16, 24, (index + 1) * 16)) {
                "PSD layer bounds differ at index=$index"
            }
            check(info.i16() == 4)
            check(List(4) { info.i16().also { check(info.i32() == 258) } } == listOf(0, 1, 2, -1))
            check(info.code() == "8BIM" && info.code() == "norm")
            check(info.u8() == if (blue) 128 else 255)
            check(info.u8() == 0 && info.u8() == 8 && info.u8() == 0)
            val extra = info.block()
            check(extra.i32() == 0 && extra.i32() == 0)
            check(extra.pascal(4).toString(Charsets.US_ASCII) == name)
            val unicode = extra.tag("luni")
            check(unicode.i32() == name.length)
            check(unicode.take(name.length * 2).toString(Charsets.UTF_16BE) == name)
            check(unicode.i16() == 0 && unicode.empty)
            val layerId = extra.tag("lyid")
            val id = layerId.i32()
            check(id > 0 && layerId.empty)
            val nativeId = extra.tag("GZid").allBytes().toString(Charsets.US_ASCII)
            check(nativeId == if (blue) BLUE_ID else RED_ID)
            check(extra.empty) { "Unexpected PSD layer record" }
            id
        }
        check(recordIds.distinct().size == 2 && selected == recordIds[1]) { "PSD selection is not the Blue layer" }
        repeat(2) { index ->
            for (channel in listOf(0, 1, 2, -1)) {
                check(info.i16() == 0)
                val value = if (channel == -1 || channel == index * 2) 255 else 0
                check(info.take(256).all { (it.toInt() and 255) == value }) {
                    "Independent layer pixels differ at layer=$index channel=$channel"
                }
            }
        }
        info.padding(info.remaining.coerceAtMost(1))
        check(info.empty && outer.i32() == 0 && outer.empty)
        check(file.i16() == 0)
        for (channel in listOf(0, 1, 2, -1)) {
            for ((index, byte) in file.take(1024).withIndex()) {
                val x = index % 32
                val y = index / 32
                val expected = when {
                    channel == -1 -> if (y !in 8..23) 0 else if (x < 16) 255 else 128
                    y !in 8..23 -> 255
                    x < 16 -> if (channel == 0) 255 else 0
                    channel == 2 -> 255
                    else -> 127
                }
                check((byte.toInt() and 255) == expected) {
                    "PSD composite differs at x=$x y=$y channel=$channel, expected=$expected observed=" +
                        (byte.toInt() and 255)
                }
            }
        }
        check(file.empty)
    }

    private class PsdWire(private val bytes: ByteBuffer) {
        val remaining get() = bytes.remaining()
        val empty get() = remaining == 0
        fun u8() = bytes.get().toInt() and 255
        fun i16() = bytes.short.toInt()
        fun i32() = bytes.int
        fun take(count: Int): ByteArray {
            check(count in 0..remaining)
            return ByteArray(count).also { bytes.get(it) }
        }
        fun padding(count: Int) { check(take(count).all { it == 0.toByte() }) }
        fun code() = take(4).toString(Charsets.US_ASCII)
        fun allBytes() = take(remaining)
        fun block(pad: Boolean = false): PsdWire {
            val count = i32()
            val section = PsdWire(ByteBuffer.wrap(take(count)))
            if (pad && count % 2 != 0) padding(1)
            return section
        }
        fun pascal(align: Int): ByteArray {
            val count = u8()
            val name = take(count)
            padding((align - (count + 1) % align) % align)
            return name
        }
        fun tag(key: String): PsdWire {
            check(code() == "8BIM" && code() == key) { "Expected PSD layer tag $key" }
            return block(pad = true)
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
        var psdDestinations = 0
            private set
        var psdDestination: ((Intent, (Uri, () -> Unit) -> Unit) -> Unit)? = null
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
                        val psd = psdDestination
                        if (psd != null) {
                            psd(intent) { selected, admit ->
                                val result = Intent().setData(selected)
                                admit()
                                check(dispatchResult(requestCode, Activity.RESULT_OK, result)) {
                                    "PSD registry did not accept the owned typed result"
                                }
                                psdDestinations++
                            }
                            return
                        }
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
        private const val PSD_FILENAME = "GZEditorPro_Pro.psd"
        private const val PSD_OMISSION = "The metadata/external.txt resource remains in the native project and is not included in PSD."
        private const val RED = "Red source"
        private const val BLUE = "Blue source"
        private const val RED_ID = "68000000-0000-4000-8000-000000000001"
        private const val BLUE_ID = "68000000-0000-4000-8000-000000000002"
    }
}

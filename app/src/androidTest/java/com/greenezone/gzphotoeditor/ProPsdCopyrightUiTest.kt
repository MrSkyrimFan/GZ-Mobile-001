package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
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
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProPsdCopyrightUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val canvas = ProPixelSize(32, 32)
    private val planeSize = ProPixelSize(16, 16)
    private var lastAction = "fixture setup"
    private var stateDescription: () -> String = { "no mounted work" }

    @Test
    fun populatedCopyrightImportKeepsNativeCustodyWithoutArchiveAndClearsWithLastLayer() {
        val suffix = System.nanoTime().toString().takeLast(8)
        val priorName = "Copyright prior " + suffix
        val savedName = "Copyright kept " + suffix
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
        var sourceUnavailable = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val red = media(owned, "prior-red.png", "image/png", solidPng(Color.RED))
            val blue = media(owned, "prior-blue.png", "image/png", solidPng(Color.BLUE))
            val originals = listOf(red, blue).associateWith(::read)
            val priorResourceName = byteArrayOf(0, -128, -1, 17)
            val base = ProDocument(listOf(
                priorPhoto(1, "Prior red", red, .25f), priorPhoto(2, "Prior blue", blue, .75f)
            ), background = ProBackground.TRANSPARENT, canvasSize = canvas,
                psdCopyright = ProPsdCopyright.fromBytes(priorResourceName, false))
            assertCopyright(base, priorResourceName, false)
            assertTrue(ProStore.save(context, priorName, base))
            val prior = requireNotNull(ProStore.loadNamed(context, priorName))
            assertEquals(priorName, prior.project.name)
            assertEquals(base, prior.content.document)
            val target = ProSaveTarget(workId = 7, name = priorName, savedRef = prior.project)
            val dirty = base.copy(layers = listOf(base.layers[0].copy(opacity = .75f), base.layers[1]))
            val later = base.copy(layers = listOf(base.layers[0].copy(opacity = .5f), base.layers[1]))
            val seededHistory = ProHistory(
                undo = listOf(ProHistoryEntry(base, resetDocument = base, selectedLayer = 1, saveTarget = target)),
                redo = listOf(ProHistoryEntry(later, resetDocument = base, selectedLayer = 1, saveTarget = target))
            )
            live.value = dirty
            session.value = ProWorkspaceSession(documentEstablished = true, selectedLayer = 1,
                history = seededHistory, resetDocument = base, entryDocument = base, saveTarget = target,
                nextWorkId = 8, contentRevision = 4, sourceRevision = 2)
            val resourceName = ByteArray(255) { it.toByte() }.apply { this[lastIndex] = -1 }
            val entry = RawResource(1034, resourceName, byteArrayOf(1))
            val goodBytes = external(listOf(entry))
            val badBytes = external(listOf(entry, entry))
            val absentBytes = external(emptyList())
            assertResources(listOf(entry, selection(97)), inspect(goodBytes).resources)
            assertRaster(inspect(goodBytes), 255, matte = false)
            val source = media(owned, "copyright.psd", ProPsdCodec.MIME, goodBytes)
            val invalid = media(owned, "duplicate.psd", ProPsdCodec.MIME, badBytes)
            val absentSource = media(owned, "absent.psd", ProPsdCodec.MIME, absentBytes)
            val initialOutput = byteArrayOf(23, 29, 31)
            val output = media(owned, "copyright-out.psd", ProPsdCodec.MIME, initialOutput)
            val absentOutput = media(owned, "absent-out.psd", ProPsdCodec.MIME, initialOutput)
            val picker = FixturePicker(null, output) {
                journal.read(ExportWorkspace.PRO)?.id?.let(ownedExports::add)
            }
            stateDescription = {
                "layers=" + live.value.layers.map { it.name } +
                    ", copyright=" + live.value.psdCopyright?.copyrighted +
                    ", selected=" + session.value.selectedLayer +
                    ", undo=" + session.value.history.undo.size +
                    ", redo=" + session.value.history.redo.size +
                    ", target=" + session.value.saveTarget.name +
                    ", imports=" + picker.imports + ", destinations=" + picker.destinations +
                    ", sourceUnavailable=" + sourceUnavailable
            }
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(
                                document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {},
                                session = session.value, onSession = { session.value = it }
                            )
                        }
                    }
                }
            }
            composed = true
            awaitWorkspace()
            val protected = rule.runOnIdle { session.value }
            assertEquals(seededHistory, protected.history)
            assertEquals(1, protected.selectedLayer)
            fun assertOriginals() {
                assertEquals(prior, ProStore.loadNamed(context, priorName))
                originals.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
                if (sourceUnavailable) assertUnavailable(source) else assertArrayEquals(goodBytes, read(source))
                assertArrayEquals(badBytes, read(invalid))
                assertArrayEquals(absentBytes, read(absentSource))
            }
            // Import details follows adoption. Exercise cancellation at the actual picker.
            for ((index, input) in listOf<Uri?>(null, invalid).withIndex()) {
                rule.runOnIdle { picker.input = input }
                option("Import PSD…")
                waitText("Unsaved Pro changes")
                tapText("Discard")
                waitText(if (index == 0) "PSD import canceled. Current work kept."
                    else "The PSD contains duplicate or excessive document resources. Current work kept.")
                awaitWorkspace()
                rule.runOnIdle {
                    assertEquals(dirty, live.value)
                    assertEquals(protected, session.value)
                    assertEquals(index + 1, picker.imports)
                    assertEquals(0, picker.destinations)
                }
                assertNull(journal.read(ExportWorkspace.PRO))
                assertArrayEquals(initialOutput, read(output))
                assertArrayEquals(initialOutput, read(absentOutput))
                assertOriginals()
            }

            rule.runOnIdle { picker.input = source }
            option("Import PSD…")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            waitText("PSD import details")
            val imported = rule.runOnIdle { live.value }
            assertEquals(listOf(RED_ID, BLUE_ID), imported.layers.map { it.layerId })
            assertEquals(listOf(RED, BLUE), imported.layers.map { it.name })
            assertEquals(canvas, imported.canvasSize)
            assertNull(imported.layerTree)
            assertTrue(imported.layers.all { it.paintedMask == null })
            assertCopyright(imported, resourceName, true)
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            assertEquals(3, picker.imports)
            val sources = imported.layers.map { Uri.parse(it.uri) }
            for (uri in sources) {
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedFolders += uri.pathSegments[1]
            }
            assertEquals(1, adoptedFolders.size)
            rule.onNodeWithText(COPYRIGHT_RECORD + " — " + IMPORT_RETAIN, substring = false)
                .performScrollTo().assertIsDisplayed()
            rule.onNodeWithText(COPYRIGHT_RECORD + " — " + SOURCE_ONLY, substring = false).assertDoesNotExist()
            tapText("Done")
            awaitWorkspace()
            val frozen = sources.associateWith(::read)
            for ((index, uri) in sources.withIndex()) {
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(frozen.getValue(uri), 0, frozen.getValue(uri).size))
                try {
                    assertEquals(16, bitmap.width)
                    assertEquals(16, bitmap.height)
                    for (y in 0 until 16) for (x in 0 until 16) {
                        assertEquals(if (index == 0) Color.RED else Color.BLUE, bitmap.getPixel(x, y))
                    }
                } finally { bitmap.recycle() }
            }
            assertOriginals()
            rule.selectProLayer(RED)
            rule.openProTool("Blend")
            val beforeEdit = rule.runOnIdle { session.value }
            lastAction = "edit imported red layer opacity to 50 percent"
            rule.onNodeWithTag("pro-layer-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(.5f)) }
            val edited = imported.copy(layers = listOf(imported.layers[0].copy(opacity = .5f), imported.layers[1]))
            await("opacity edit commits once") {
                live.value == edited && session.value.history.undo.size == beforeEdit.history.undo.size + 1
            }
            rule.runOnIdle {
                assertEquals(imported, session.value.history.undo.last().document)
                assertTrue(session.value.history.redo.isEmpty())
                assertEquals(beforeEdit.contentRevision + 1, session.value.contentRevision)
                assertEquals(beforeEdit.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeEdit.saveTarget, session.value.saveTarget)
                assertEquals(0, session.value.selectedLayer)
            }
            history("Undo")
            await("Undo restores imported layer opacity and copyright") {
                live.value == imported && session.value.history.redo.isNotEmpty()
            }
            history("Redo")
            await("Redo restores edited layer opacity and copyright") {
                live.value == edited && session.value.history.redo.isEmpty()
            }
            assertEquals(imported.layers[1], rule.runOnIdle { live.value.layers[1] })
            assertCopyright(rule.runOnIdle { live.value }, resourceName, true)

            option("Save project as…")
            val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            field.assertIsDisplayed().assertIsEnabled().performTextReplacement(savedName)
            field.assertTextContains(savedName, substring = false)
            lastAction = "save named copyright project " + savedName
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            await("saved target acknowledges exact entered name") { session.value.saveTarget.savedRef?.name == savedName }
            val saved = requireNotNull(ProStore.loadNamed(context, savedName))
            assertEquals(savedName, saved.project.name)
            assertEquals(saved.project, rule.runOnIdle { session.value.saveTarget.savedRef })
            assertEquals(edited, saved.content.document)
            assertCopyright(saved.content.document, resourceName, true)
            assertOriginals()

            // The subsequent named reopen/export cannot recover the record from the source PSD.
            lastAction = "remove the original PSD after native save"
            assertEquals(1, resolver.delete(source, null, null))
            owned.remove(source)
            sourceUnavailable = true
            assertUnavailable(source)
            val previousOwner = rule.runOnIdle { session.value.ownerId }
            lastAction = "retire live import state and create fresh keyed composition"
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
            await("named Open restores edited document and exact target without source PSD") {
                live.value == edited && session.value.saveTarget.savedRef == saved.project
            }
            awaitWorkspace()
            assertNotEquals(previousOwner, rule.runOnIdle { session.value.ownerId })
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            assertCopyright(rule.runOnIdle { live.value }, resourceName, true)
            assertUnavailable(source)
            val beforeOutput = rule.runOnIdle { session.value }

            option("Export PSD…")
            waitText("Export PSD")
            rule.onNodeWithText(COPYRIGHT_RECORD + " — " + EXPORT_RETAIN, substring = false)
                .performScrollTo().assertIsDisplayed()
            tapText("Cancel")
            awaitWorkspace()
            rule.runOnIdle {
                assertEquals(edited, live.value)
                assertEquals(beforeOutput, session.value)
                assertEquals(0, picker.destinations)
            }
            assertNull(journal.read(ExportWorkspace.PRO))
            assertArrayEquals(initialOutput, read(output))
            assertArrayEquals(initialOutput, read(absentOutput))
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()

            option("Export PSD…")
            waitText("Export PSD")
            rule.onNodeWithText(COPYRIGHT_RECORD + " — " + EXPORT_RETAIN, substring = false)
                .performScrollTo().assertIsDisplayed()
            tapText("Choose destination…")
            waitText("PSD document exported.", substring = true)
            await("PSD publication is complete") { journal.read(ExportWorkspace.PRO) == null }
            val exportedBytes = read(output)
            val raw = inspect(exportedBytes)
            val selected = raw.layers.single { it.nativeId == RED_ID }.id
            assertResources(listOf(entry,
                RawResource(1039, byteArrayOf(), PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)),
                selection(selected)
            ), raw.resources.sortedBy { it.id })
            assertRaster(raw, 128, matte = true)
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
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()

            // Actual layer actions retain the document carrier until its last owning leaf is gone.
            rule.selectProLayer(BLUE)
            val beforeFirstRemoval = rule.runOnIdle { session.value }
            tapText("Remove layer", scroll = true)
            val oneLayer = edited.copy(layers = listOf(edited.layers[0]))
            await("removing one leaf keeps the copyright and records one edit") {
                live.value == oneLayer &&
                    session.value.history.undo.size == beforeFirstRemoval.history.undo.size + 1
            }
            assertCopyright(rule.runOnIdle { live.value }, resourceName, true)
            rule.selectProLayer(RED)
            val beforeLastRemoval = rule.runOnIdle { session.value }
            tapText("Remove layer", scroll = true)
            val empty = oneLayer.copy(layers = emptyList(), psdCopyright = null)
            await("removing the final leaf clears document copyright in one edit") {
                live.value == empty &&
                    session.value.history.undo.size == beforeLastRemoval.history.undo.size + 1
            }
            assertTrue(ProMath.valid(rule.runOnIdle { live.value }))
            rule.runOnIdle {
                assertNull(live.value.psdCopyright)
                assertEquals(oneLayer, session.value.history.undo.last().document)
                assertTrue(session.value.history.redo.isEmpty())
                assertEquals(beforeLastRemoval.contentRevision + 1, session.value.contentRevision)
                assertEquals(beforeLastRemoval.saveTarget, session.value.saveTarget)
                assertEquals(beforeLastRemoval.resetDocument, session.value.resetDocument)
            }
            history("Undo")
            await("Undo restores the last leaf and its copyright") {
                live.value == oneLayer && session.value.history.redo.isNotEmpty()
            }
            assertCopyright(rule.runOnIdle { live.value }, resourceName, true)
            history("Redo")
            await("Redo clears the last leaf and copyright again") {
                live.value == empty && session.value.history.redo.isEmpty()
            }
            history("Undo")
            await("Undo leaves populated editable work ready for a later import") {
                live.value == oneLayer && session.value.history.redo.isNotEmpty()
            }

            // A later document with no resource must not inherit the retired document's carrier.
            rule.runOnIdle { picker.input = absentSource; picker.output = absentOutput }
            option("Import PSD…")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            waitText("PSD import details")
            val absent = rule.runOnIdle { live.value }
            assertEquals(listOf(RED_ID, BLUE_ID), absent.layers.map { it.layerId })
            assertEquals(listOf(RED, BLUE), absent.layers.map { it.name })
            assertTrue(absent.layers.all { it.opacity == 1f })
            assertNull(absent.psdCopyright)
            assertEquals(4, picker.imports)
            rule.onNodeWithText(COPYRIGHT_RECORD, substring = true).assertDoesNotExist()
            val absentSources = absent.layers.map { Uri.parse(it.uri) }
            for (uri in absentSources) {
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedFolders += uri.pathSegments[1]
            }
            tapText("Done")
            awaitWorkspace()
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            val absentFrozen = absentSources.associateWith(::read)
            val beforeAbsentOutput = rule.runOnIdle { session.value }
            option("Export PSD…")
            waitText("Export PSD")
            rule.onNodeWithText(COPYRIGHT_RECORD, substring = true).assertDoesNotExist()
            tapText("Choose destination…")
            waitText("PSD document exported.", substring = true)
            await("absent-resource PSD publication is complete") { journal.read(ExportWorkspace.PRO) == null }
            val absentRaw = inspect(read(absentOutput))
            val absentSelected = absentRaw.layers.single { it.nativeId == RED_ID }.id
            assertResources(listOf(
                RawResource(1039, byteArrayOf(), PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)),
                selection(absentSelected)
            ), absentRaw.resources)
            assertRaster(absentRaw, 255, matte = true)
            assertEquals(2, picker.destinations)
            rule.runOnIdle {
                assertEquals(absent, live.value)
                assertEquals(beforeAbsentOutput.history, session.value.history)
                assertEquals(beforeAbsentOutput.selectedLayer, session.value.selectedLayer)
                assertEquals(beforeAbsentOutput.contentRevision, session.value.contentRevision)
                assertEquals(beforeAbsentOutput.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeAbsentOutput.saveTarget, session.value.saveTarget)
            }
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            assertArrayEquals(exportedBytes, read(output))
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            absentFrozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()
        } finally {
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

    private fun assertCopyright(document: ProDocument, name: ByteArray, copyrighted: Boolean) {
        val carrier = requireNotNull(document.psdCopyright)
        assertEquals(name.size, carrier.nameByteCount)
        assertEquals(copyrighted, carrier.copyrighted)
        assertArrayEquals(name, carrier.copyNameBytes())
    }

    private fun assertUnavailable(uri: Uri) {
        try {
            resolver.openInputStream(uri)?.use { fail("The removed source PSD is still readable.") }
        } catch (_: FileNotFoundException) {
            // The real provider confirms the original archive is no longer available.
        }
    }

    private data class RawResource(val id: Int, val name: ByteArray, val payload: ByteArray)
    private data class RawLayer(
        val id: Int, val nativeId: String?, val name: String, val bounds: List<Int>, val opacity: Int,
        val lengths: Map<Int, Int>, val planes: Map<Int, ByteArray>
    )
    private data class RawPsd(
        val resources: List<RawResource>, val layers: List<RawLayer>, val composite: Map<Int, ByteArray>
    )

    private fun selection(id: Int) = RawResource(1069, byteArrayOf(), data { writeShort(1); writeInt(id) })

    private fun assertResources(expected: List<RawResource>, actual: List<RawResource>) {
        assertEquals(expected.map { it.id }, actual.map { it.id })
        for ((left, right) in expected.zip(actual)) {
            assertArrayEquals("Resource name " + left.id, left.name, right.name)
            assertArrayEquals("Resource payload " + left.id, left.payload, right.payload)
        }
    }

    /** Independently encode literal PSD sections, including odd/even Pascal names and payload padding. */
    private fun external(entries: List<RawResource>): ByteArray {
        val records = data {
            writeShort(-2)
            for (index in 0..1) {
                writeInt(8); writeInt(index * 16); writeInt(24); writeInt(index * 16 + 16)
                writeShort(4)
                for (id in listOf(0, 1, 2, -1)) { writeShort(id); writeInt(258) }
                writeBytes("8BIMnorm")
                writeByte(255); writeByte(0); writeByte(8); writeByte(0)
                val extra = data {
                    writeInt(0); writeInt(0)
                    val name = (if (index == 0) RED else BLUE).toByteArray(Charsets.US_ASCII)
                    writeByte(name.size); write(name)
                    repeat((4 - (name.size + 1) % 4) % 4) { writeByte(0) }
                    tag("lyid", data { writeInt(97 + index) })
                    tag("GZid", (if (index == 0) RED_ID else BLUE_ID).toByteArray(Charsets.US_ASCII))
                }
                writeInt(extra.size); write(extra)
            }
            for (index in 0..1) for (channel in listOf(0, 1, 2, -1)) {
                writeShort(0)
                write(ByteArray(256) { (if (channel == -1 || channel == (if (index == 0) 0 else 2)) 255 else 0).toByte() })
            }
        }.let { if (it.size % 2 == 0) it else it + byteArrayOf(0) }
        val resourceBytes = data {
            for (resource in entries + selection(97)) {
                writeBytes("8BIM"); writeShort(resource.id)
                writeByte(resource.name.size); write(resource.name)
                if ((resource.name.size + 1) % 2 != 0) writeByte(0)
                writeInt(resource.payload.size); write(resource.payload)
                if (resource.payload.size % 2 != 0) writeByte(0)
            }
        }
        return data {
            writeBytes("8BPS"); writeShort(1); write(ByteArray(6)); writeShort(4)
            writeInt(32); writeInt(32); writeShort(8); writeShort(3)
            writeInt(0); writeInt(resourceBytes.size); write(resourceBytes)
            writeInt(records.size + 8); writeInt(records.size); write(records); writeInt(0)
            writeShort(0)
            for (channel in listOf(0, 1, 2, -1)) repeat(1024) { index ->
                val x = index % 32
                val y = index / 32
                val inside = y in 8..23
                val value = when {
                    !inside -> 0
                    channel == -1 -> 255
                    channel == 0 && x < 16 -> 255
                    channel == 2 && x >= 16 -> 255
                    else -> 0
                }
                writeByte(value)
            }
        }
    }

    private fun DataOutputStream.tag(name: String, payload: ByteArray) {
        writeBytes("8BIM"); writeBytes(name); writeInt(payload.size); write(payload)
        if (payload.size % 2 != 0) writeByte(0)
    }

    private fun data(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use(write) }.toByteArray()

    /** Read resource framing and actual writer channels without the product's PSD reader. */
    private fun inspect(bytes: ByteArray): RawPsd {
        val input = ByteBuffer.wrap(bytes)
        fun take(count: Int): ByteArray {
            check(count in 0..input.remaining())
            return ByteArray(count).also { input.get(it) }
        }
        fun skip(count: Int) { take(count) }
        fun code(): String = take(4).toString(Charsets.US_ASCII)
        fun u8(): Int = input.get().toInt() and 255
        check(code() == "8BPS" && input.short.toInt() == 1)
        check(take(6).all { it == 0.toByte() })
        val compositeChannels = input.short.toInt()
        check(compositeChannels in 3..4)
        check(input.int == 32 && input.int == 32)
        check(input.short.toInt() == 8 && input.short.toInt() == 3)
        skip(input.int)
        val resourceEnd = input.int.let { input.position() + it }
        val resources = mutableListOf<RawResource>()
        while (input.position() < resourceEnd) {
            check(code() == "8BIM")
            val id = input.short.toInt() and 65535
            val nameSize = u8()
            val name = take(nameSize)
            if ((nameSize + 1) % 2 != 0) check(u8() == 0)
            val payload = take(input.int)
            if (payload.size % 2 != 0) check(u8() == 0)
            resources += RawResource(id, name, payload)
        }
        check(input.position() == resourceEnd)
        val outerEnd = input.int.let { input.position() + it }
        val infoEnd = input.int.let { input.position() + it }
        check(kotlin.math.abs(input.short.toInt()) == 2)
        val headers = List(2) {
            val bounds = List(4) { input.int }
            check(input.short.toInt() == 4)
            val lengths = linkedMapOf<Int, Int>()
            repeat(4) { check(lengths.put(input.short.toInt(), input.int) == null) }
            check(code() == "8BIM" && code() == "norm")
            val opacity = u8()
            check(u8() == 0 && u8() == 8 && u8() == 0)
            val extraEnd = input.int.let { input.position() + it }
            check(input.int == 0)
            skip(input.int)
            val nameSize = u8()
            val name = take(nameSize).toString(Charsets.US_ASCII)
            skip((4 - (nameSize + 1) % 4) % 4)
            var id = 0
            var nativeId: String? = null
            while (input.position() < extraEnd) {
                check(code() == "8BIM")
                val key = code()
                val payload = take(input.int)
                when (key) {
                    "lyid" -> { check(payload.size == 4); id = ByteBuffer.wrap(payload).int }
                    "GZid" -> nativeId = payload.toString(Charsets.US_ASCII)
                }
                if (payload.size % 2 != 0) skip(1)
            }
            check(input.position() == extraEnd && id > 0)
            RawLayer(id, nativeId, name, bounds, opacity, lengths, emptyMap())
        }
        val layers = headers.map { header ->
            val planes = linkedMapOf<Int, ByteArray>()
            for ((channel, length) in header.lengths) {
                check(length == 258 && input.short.toInt() == 0)
                planes[channel] = take(256)
            }
            header.copy(planes = planes)
        }
        check(input.position() <= infoEnd)
        check(take(infoEnd - input.position()).all { it == 0.toByte() })
        check(input.int == 0)
        check(input.position() == outerEnd && input.short.toInt() == 0)
        val composite = (if (compositeChannels == 4) listOf(0, 1, 2, -1) else listOf(0, 1, 2))
            .associateWith { take(1024) }
        check(!input.hasRemaining())
        return RawPsd(resources, layers, composite)
    }

    private fun assertRaster(raw: RawPsd, redOpacity: Int, matte: Boolean) {
        assertEquals(listOf(RED, BLUE), raw.layers.map { it.name })
        for ((index, layer) in raw.layers.withIndex()) {
            assertEquals(listOf(8, index * 16, 24, index * 16 + 16), layer.bounds)
            assertEquals(if (index == 0) RED_ID else BLUE_ID, layer.nativeId)
            assertEquals(if (index == 0) redOpacity else 255, layer.opacity)
            assertEquals(setOf(0, 1, 2, -1), layer.planes.keys)
            for (channel in listOf(0, 1, 2, -1)) {
                val expected = if (channel == -1 || channel == (if (index == 0) 0 else 2)) 255 else 0
                assertTrue("Independent layer channel " + channel,
                    layer.planes.getValue(channel).all { (it.toInt() and 255) == expected })
            }
        }
        assertEquals(setOf(0, 1, 2, -1), raw.composite.keys)
        for ((channel, plane) in raw.composite) for (index in 0 until 1024) {
            val x = index % 32
            val y = index / 32
            val expected = when {
                channel == -1 -> if (y !in 8..23) 0 else if (x < 16) redOpacity else 255
                y !in 8..23 -> if (matte) 255 else 0
                x >= 16 -> if (channel == 2) 255 else 0
                channel == 0 -> 255
                matte -> 255 - redOpacity
                else -> 0
            }
            assertEquals("Merged channel " + channel + " pixel " + index, expected, plane[index].toInt() and 255)
        }
    }

    private fun solidPng(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun priorPhoto(number: Int, name: String, uri: Uri, x: Float): ProLayer =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x, scale = .375f,
            layerId = "7b000000-0000-4000-8000-" + number.toString().padStart(12, '0')),
            planeSize, placementId = "7b000000-0000-4000-8001-" + number.toString().padStart(12, '0'))

    private fun await(label: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(15_000) { condition() }
        } catch (failure: Throwable) {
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
            put(MediaStore.MediaColumns.DISPLAY_NAME, "pd" + System.nanoTime().toString().takeLast(8) + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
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

    private inner class FixturePicker(
        var input: Uri?, var output: Uri, private val onCreate: () -> Unit
    ) : ActivityResultRegistryOwner {
        var imports = 0
        var destinations = 0
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val intent = contract.createIntent(context, input)
                val chosen = when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                        assertTrue(ProPsdCodec.MIME in requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)))
                        imports++
                        this@FixturePicker.input
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals(ProPsdCodec.MIME, intent.type)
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
        private const val RED = "Red copyright tile"
        private const val BLUE = "Blue copyright tile"
        private const val RED_ID = "7a000000-0000-4000-8000-000000000001"
        private const val BLUE_ID = "7a000000-0000-4000-8000-000000000002"
        private const val COPYRIGHT_RECORD = "PSD resource 0x040A"
        private const val IMPORT_RETAIN = "The copyright flag and its original resource name are retained with the native project and included in new PSD exports."
        private const val EXPORT_RETAIN = "PSD includes the retained copyright flag and its original resource name."
        private const val SOURCE_ONLY = "The original bytes remain only in the source PSD. Saving this project or exporting a new PSD does not include this resource."
    }
}

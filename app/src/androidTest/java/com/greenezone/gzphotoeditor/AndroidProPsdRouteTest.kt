package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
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
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidProPsdRouteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val size = ProPixelSize(32, 32)
    private val lowerId = "40000000-0000-4000-8000-000000000001"
    private val upperId = "40000000-0000-4000-8000-000000000002"

    private class Work(initial: ProDocument, clean: ProDocument) {
        val document = mutableStateOf(initial)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true,
            entryDocument = clean, resetDocument = clean))
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        var importUri: Uri? = null
        var destinationUri: Uri? = null
        var opens = 0
        var destinations = 0
    }

    @Test
    fun psdPickerKeepsDirtyWorkAndNamedLayersAndRetriesTheSameVerifiedProviderExport() =
        verifyPsdPickerExport(exclusion = false)

    @Test
    fun exclusionBlendSurvivesNamedReopenAndLayeredPsdReexport() =
        verifyPsdPickerExport(exclusion = true)

    private fun verifyPsdPickerExport(exclusion: Boolean) {
        val originalLayer = ProLayer("", name = "Original native layer", kind = ProLayerKind.SHAPE, layerId = lowerId,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(ShapeOverlay(filled = true)))))
        val clean = ProDocument(listOf(originalLayer), background = ProBackground.TRANSPARENT, canvasSize = size)
        val dirty = clean.copy(layers = listOf(originalLayer.copy(x = .625f)))
        val work = Work(dirty, clean)
        val named = "PSD route " + System.nanoTime().toString().takeLast(10)
        val owned = mutableListOf<Uri>()
        val adoptedFolders = mutableSetOf<String>()
        val journal = PendingExportJournal(context.filesDir)
        val stages = ProOraExportTransfer(context)
        var requestedStage: ProOraExportStage? = null
        var pendingId: String? = null
        var mounted = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val source = sourcePsd(exclusion)
            val invalid = download(owned, "invalid.psd", "image/vnd.adobe.photoshop", byteArrayOf(8, 3, 2))
            val archive = download(owned, "imported.psd", "image/vnd.adobe.photoshop", source)
            val target = download(owned, "output.psd", "application/octet-stream", byteArrayOf(13, 8, 5))
            work.importUri = invalid
            mount(work)
            mounted = true

            option("Import PSD…")
            waitText("Unsaved Pro changes")
            touch("Cancel")
            assertEquals(0, rule.runOnIdle { work.opens })
            assertEquals(dirty, rule.runOnIdle { work.document.value })

            option("Import PSD…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Current work kept.", substring = true)
            rule.runOnIdle {
                assertEquals(1, work.opens)
                assertEquals(dirty, work.document.value)
                assertTrue(work.session.value.history.undo.isEmpty())
                work.importUri = archive
            }

            option("Import PSD…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("PSD import details")
            waitText("The native project treats unprofiled RGB samples as sRGB.", substring = true)
            touch("Done")
            val imported = rule.runOnIdle {
                assertEquals(2, work.opens)
                assertEquals(1, work.session.value.selectedLayer)
                assertEquals(clean, work.session.value.history.undo.single().document)
                assertNull(work.session.value.saveTarget.savedRef)
                work.document.value
            }
            assertEquals(listOf(lowerId, upperId), imported.layers.map { it.layerId })
            assertEquals(listOf("Lower", "Upper 🖌"), imported.layers.map { it.name })
            assertEquals(listOf(.25f, if (exclusion) .5f else .75f), imported.layers.map { it.x })
            if (exclusion) assertNull(imported.layerTree)
            else assertFalse(requireNotNull(imported.layerTree).canEdit(upperId))
            assertEquals(if (exclusion) ProBlend.EXCLUSION else ProBlend.NORMAL, imported.layers.last().blend)
            assertPixels(imported, exclusion)
            if (exclusion) {
                val refused = runCatching { ProOraInterop.prepareExport(context, imported, "Exclusion") }.exceptionOrNull()
                assertTrue(refused is ProOraRejected && refused.recordId == upperId)
            }
            val imageUris = imported.layers.map { Uri.parse(it.uri) }
            imageUris.forEach { uri ->
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedFolders += uri.pathSegments[1]
            }
            val imageBytes = imageUris.map(::bytes)
            assertArrayEquals(source, bytes(archive))

            option("Save project")
            rule.onNode(hasSetTextAction()).performTextReplacement(named)
            touch("Save")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(context, named))
            assertEquals(imported, saved.content.document)
            if (exclusion) {
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                touch(named, scroll = true)
                rule.waitUntil(18_000) {
                    work.document.value == imported && work.session.value.saveTarget.savedRef == saved.project
                }
                assertPixels(work.document.value, exclusion = true)
                rule.openProTool("Layers")
                touch("Upper 🖌", scroll = true)
                rule.waitUntil(18_000) {
                    work.session.value.selectedLayer == imported.indexOfLayerId(upperId)
                }
                assertEquals(imported, work.document.value)
            }

            rule.runOnIdle { work.destinationUri = imageUris.last() }
            option("Export PSD…")
            waitText("Export PSD")
            rule.onNodeWithTag("pro-psd-review").assertExists()
            waitText("Rendered artboard pixels replace the original source", substring = true)
            touch("Choose destination…")
            waitText("Resume export")
            waitText("Export cannot overwrite an original image.", substring = true)
            val failure = requireNotNull(journal.read(ExportWorkspace.PRO))
            pendingId = failure.id
            assertEquals(PendingExportPhase.RETRY, failure.phase)
            assertEquals("GZEditorPro_Pro.psd", failure.filename)
            val request = requireNotNull(ProOraPreparedExport.decode(failure))
            requestedStage = request.stage
            assertEquals(ProLayeredFormat.PSD, request.format)
            assertEquals(2, JSONObject(failure.recipe).getInt("version"))
            assertNull(ProOraPreparedExport.decode(failure.copy(mime = ProOraPreparedExport.MIME)))
            assertEquals(imported, PendingProExportRecipe.recoverProject(failure)?.document)
            val stageFile = stages.verify(request.stage)
            assertEquals("psd", stageFile.extension)
            val expected = stageFile.readBytes()
            assertEquals(request.stage.sha256, NativeWorkFiles.digest(expected))
            assertArrayEquals(byteArrayOf(13, 8, 5), bytes(target))
            assertArrayEquals(imageBytes.last(), bytes(imageUris.last()))

            rule.runOnIdle { work.destinationUri = target }
            touch("Retry export")
            waitText("PSD document exported.", substring = true)
            assertNull(journal.read(ExportWorkspace.PRO))
            assertArrayEquals(expected, bytes(target))
            assertArrayEquals(source, bytes(archive))
            imageUris.forEachIndexed { index, uri -> assertArrayEquals(imageBytes[index], bytes(uri)) }
            val exported = ProPsdCodec.read(ByteArrayInputStream(bytes(target)))
            assertEquals(listOf(lowerId, upperId), exported.layers.map { it.nativeId })
            assertEquals(listOf("Lower", "Upper 🖌"), exported.layers.map { it.name })
            assertEquals(if (exclusion) 0 else 7, exported.layers.last().protection)
            assertEquals(upperId, exported.layers.single { it.id in exported.selectedIds }.nativeId)
            if (exclusion) {
                assertEquals(ProBlend.EXCLUSION, exported.layers.last().blend)
                assertEquals(exclusionLower, psdPixel(exported.layers.first().pixels, 4, 4))
                assertEquals(exclusionUpper, psdPixel(exported.layers.last().pixels, 4, 4))
                assertPsdColor(exclusionOverlap, psdPixel(exported.composite, 12, 12))
                assertEquals(exclusionUpper, psdPixel(exported.composite, 20, 20))
            }
            assertFalse(stageFile.exists())
            assertEquals(2, rule.runOnIdle { work.destinations })
        } finally {
            if (mounted) {
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            val outstanding = journal.read(ExportWorkspace.PRO)
            if (outstanding != null && (outstanding.id == pendingId ||
                    ProOraPreparedExport.decode(outstanding)?.stage == requestedStage && requestedStage != null)) {
                journal.discard(outstanding)
            }
            requestedStage?.let(stages::discard)
            ProStore.delete(context, named)
            adoptedFolders.forEach(::deleteOwnedSources)
            owned.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test
    fun independentPsdSectionsKeepNestedFoldersAndRejectUnsupportedGroupSemantics() {
        val fixture = AndroidProPsdGroupFixture.entries()
        val input = AndroidProPsdGroupFixture.bytes(fixture)
        val parsed = ProPsdCodec.read(ByteArrayInputStream(input))
        assertEquals(listOf(11, 12, 13), parsed.layers.map { it.id })
        val folder = parsed.roots[1] as ProPsdFolder
        assertEquals(21, folder.id)
        assertTrue(folder.expanded)
        val inner = folder.children[1] as ProPsdFolder
        assertEquals(22, inner.id)
        assertFalse(inner.expanded)
        assertEquals(13, inner.children.single().id)
        assertEquals(Color.argb(128, 0, 0, 255), psdPixel(parsed.layers.last().pixels, 5, 7))
        val bytes = ByteArrayOutputStream().also { ProPsdCodec.write(parsed, it) }.toByteArray()
        assertEquals(listOf(0, 3, 0, 3, 0, 2, 1), AndroidProPsdGroupFixture.rawSectionTypes(bytes))
        val reopened = ProPsdCodec.read(ByteArrayInputStream(bytes))
        assertEquals(parsed.roots, reopened.roots)
        assertEquals(parsed.layers, reopened.layers)
        assertEquals(parsed.composite, reopened.composite)
        val legacy = ProPsdCodec.read(ByteArrayInputStream(AndroidProPsdGroupFixture.bytes(
            listOf(fixture.first().copy(neutralDualTags = true))
        )))
        assertEquals(listOf(11), legacy.layers.map { it.id })
        assertEquals(legacy.layers, legacy.roots)

        fun reject(entries: List<AndroidProPsdGroupFixture.Entry>, word: String, layerId: Int? = null) {
            val error = assertThrows(ProPsdRejected::class.java) {
                ProPsdCodec.read(ByteArrayInputStream(AndroidProPsdGroupFixture.bytes(entries)))
            }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains(word))
            layerId?.let { assertEquals(it, error.layerId) }
        }
        reject(fixture.dropLast(1), "boundary")
        reject(fixture.filterNot { it.id == 13 }, "children")
        val pass = fixture.last().copy(sectionBlend = "pass")
        val closed = ProPsdCodec.read(ByteArrayInputStream(AndroidProPsdGroupFixture.bytes(
            fixture.dropLast(1) + pass.copy(type = 2)
        ))).roots.last() as ProPsdFolder
        assertFalse(closed.expanded)
        assertEquals(ProGroupCompositing.PASS_THROUGH, closed.compositing)
        val partialPass = ProPsdCodec.read(ByteArrayInputStream(AndroidProPsdGroupFixture.bytes(
            fixture.dropLast(1) + pass.copy(opacity = 120)
        ))).roots.last() as ProPsdFolder
        assertEquals(120, partialPass.opacity)
        assertEquals(ProGroupCompositing.PASS_THROUGH, partialPass.compositing)
        assertEquals(closed.children, partialPass.children)
        assertNull(partialPass.userMask)
        reject(fixture.dropLast(1) + pass.copy(flags = pass.flags or 1), "protection", pass.id)
        reject(fixture.dropLast(1) + pass.copy(folderMask =
            AndroidProPsdGroupFixture.FolderMask(0, 0, 1, 1)), "no mask", pass.id)
        reject(fixture.dropLast(1) + pass.copy(recordBlend = "mul "), "unsupported blend", pass.id)
        reject(fixture.map { if (it.type == 3) it.copy(sectionBlend = "pass") else it }, "boundary")
        val asymmetric = AndroidProPsdGroupFixture.bytes(AndroidProPsdGroupFixture.entriesWithOpacity(120, 0))
        val partial = ProPsdCodec.read(ByteArrayInputStream(asymmetric))
        val partialOuter = partial.roots[1] as ProPsdFolder
        assertEquals(120, partialOuter.opacity)
        assertEquals(0, (partialOuter.children[1] as ProPsdFolder).opacity)
        assertEquals(listOf(255, 255, 255), partial.layers.map { it.opacity })
        assertEquals(parsed.layers, partial.layers)
        val partialSaved = ByteArrayOutputStream().also { ProPsdCodec.write(partial, it) }.toByteArray()
        assertEquals(AndroidProPsdGroupFixture.rawLayerHeaders(asymmetric).map { it.sectionType to it.opacity },
            AndroidProPsdGroupFixture.rawLayerHeaders(partialSaved).map { it.sectionType to it.opacity })
        assertEquals(partial.roots, ProPsdCodec.read(ByteArrayInputStream(partialSaved)).roots)
        reject(fixture.map { if (it.type == 3) it.copy(opacity = 120) else it }, "boundary")
        val hiddenHeaders = AndroidProPsdGroupFixture.entriesWithOpacity(120, 192).map { entry ->
            when (entry.type) {
                1, 2 -> entry.copy(flags = 0x1a)
                0 -> if (entry.id == 12) entry.copy(flags = 0x0a) else entry
                else -> entry
            }
        }
        val hidden = ProPsdCodec.read(ByteArrayInputStream(AndroidProPsdGroupFixture.bytes(hiddenHeaders)))
        val hiddenOuter = hidden.roots[1] as ProPsdFolder
        val hiddenInner = hiddenOuter.children[1] as ProPsdFolder
        assertFalse(hiddenOuter.visible)
        assertFalse(hiddenInner.visible)
        assertTrue(parsed.layers[1].visible)
        assertEquals(listOf(true, false, true), hidden.layers.map { it.visible })
        assertEquals(listOf(120, 192), listOf(hiddenOuter.opacity, hiddenInner.opacity))
        val hiddenOutput = ByteArrayOutputStream().also { ProPsdCodec.write(hidden, it) }.toByteArray()
        assertEquals(listOf(0x08, 0x1a, 0x0a, 0x1a, 0x08, 0x1a, 0x1a),
            AndroidProPsdGroupFixture.rawLayerHeaders(hiddenOutput).map { it.flags })
        assertEquals(hidden.roots, ProPsdCodec.read(ByteArrayInputStream(hiddenOutput)).roots)
        reject(fixture.dropLast(1) + fixture.last().copy(id = 11), "identities")
    }

    @Test
    fun actualPsdPassThroughReadsBackdropAndSurvivesNamedReopen() =
        withOwnedPsdDocuments("pass-through-") { seed ->
            val canvas = ProPixelSize(64, 64)
            val entries = listOf(
                AndroidProPsdGroupFixture.Entry(11, "Red backdrop", 0, color = Color.RED, width = 64, height = 64),
                AndroidProPsdGroupFixture.Entry(21, "</Layer group>", 3),
                AndroidProPsdGroupFixture.Entry(12, "Multiply green", 0, left = 16, color = Color.GREEN,
                    width = 32, height = 64, recordBlend = "mul "),
                AndroidProPsdGroupFixture.Entry(21, "Pass Through folder", 1, sectionBlend = "pass")
            )
            val original = AndroidProPsdGroupFixture.bytes(entries, canvasWidth = canvas.width, canvasHeight = canvas.height)
            fun checkGroupKeys(bytes: ByteArray) {
                val headers = AndroidProPsdGroupFixture.rawLayerHeaders(bytes)
                val divider = headers.single { it.sectionType == 3 }
                val folder = headers.single { it.sectionType == 1 }
                assertEquals("norm", divider.recordBlend)
                assertEquals("norm", divider.sectionBlend)
                assertEquals("norm", folder.recordBlend)
                assertEquals("pass", folder.sectionBlend)
                assertEquals(255, folder.opacity)
                assertNull(folder.maskHeader)
                assertEquals(0, folder.flags and 1)
                assertEquals(1, headers.count { it.sectionType == 0 && it.recordBlend == "mul " })
            }
            checkGroupKeys(original)
            assertTrue(AndroidProPsdGroupFixture.rawLayerHeaders(original).none { it.hasNativeId })
            val foreign = ProPsdCodec.read(ByteArrayInputStream(original))
            val foreignFolder = foreign.roots.filterIsInstance<ProPsdFolder>().single()
            assertEquals(ProGroupCompositing.PASS_THROUGH, foreignFolder.compositing)
            val foreignChild = foreignFolder.children.single() as ProPsdLayer
            assertEquals(ProBlend.MULTIPLY, foreignChild.blend)
            assertEquals(Color.GREEN, psdPixel(foreignChild.pixels, 16, 32))

            val source = seed("source.psd", original)
            val sentinel = byteArrayOf(17, 41, 93)
            val destination = seed("pass-through", sentinel)
            val work = Work(ProDocument(), ProDocument()).apply {
                importUri = source
                destinationUri = destination
            }
            val named = "PSD pass through " + System.nanoTime().toString().takeLast(10)
            val sourceFolders = mutableSetOf<String>()
            val journal = PendingExportJournal(context.filesDir)
            var mounted = false
            var exportOwner: ProDocument? = null
            fun group(document: ProDocument = work.document.value) =
                requireNotNull(document.layerTree).roots.filterIsInstance<ProLayerNode.Group>().single()
            fun verifyBackdrop(document: ProDocument, overlap: Int) {
                val bitmap = ProRaster.renderOutput(context, document, canvas, preview = false)
                try {
                    assertEquals(Color.RED, bitmap.getPixel(8, 32))
                    assertEquals(overlap, bitmap.getPixel(32, 32))
                    assertEquals(Color.RED, bitmap.getPixel(54, 32))
                } finally {
                    bitmap.recycle()
                }
            }
            fun selectGroup(id: String) {
                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-group-${id}").performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
            }

            try {
                assertNull(journal.read(ExportWorkspace.PRO))
                mount(work)
                mounted = true
                option("Import PSD…")
                waitText("PSD import details")
                touch("Done")
                rule.waitUntil(18_000) { work.document.value.layers.size == 2 && work.document.value.layerTree != null }
                val imported = rule.runOnIdle { work.document.value }
                val owner = group(imported)
                assertEquals(ProGroupCompositing.PASS_THROUGH, owner.compositing)
                assertEquals(1f, owner.opacity, 0f)
                assertFalse(owner.locked)
                assertNull(owner.mask)
                assertEquals(listOf(ProBlend.NORMAL, ProBlend.MULTIPLY), imported.layers.map { it.blend })
                val sources = imported.layers.map { Uri.parse(it.uri) }
                val retained = sources.map {
                    assertTrue(ProOraSourceStore.requireSource(context, it))
                    sourceFolders += it.pathSegments[1]
                    bytes(it)
                }
                // Multiply uses the opaque red backdrop through the folder. An isolated
                // folder starts transparent, so compositing that same green child yields green.
                verifyBackdrop(imported, overlap = Color.BLACK)
                val partial = requireNotNull(requireNotNull(imported.layerTree).groupOpacity(owner.id, .5f))
                val partialExport = ProPsdNativeBridge.prepareExport(context,
                    imported.copy(layerTree = partial), "Partial pass through").document
                val partialFolder = partialExport.roots.filterIsInstance<ProPsdFolder>().single()
                assertEquals(128, partialFolder.opacity)
                assertEquals(ProGroupCompositing.PASS_THROUGH, partialFolder.compositing)
                assertEquals(owner.id, partialFolder.nativeId)
                assertNull(partialFolder.userMask)
                val partialChild = partialFolder.children.single() as ProPsdLayer
                assertEquals(ProBlend.MULTIPLY, partialChild.blend)
                assertEquals(Color.GREEN, psdPixel(partialChild.pixels, 16, 32))
                assertEquals(Color.rgb(127, 0, 0), psdPixel(partialExport.composite, 32, 32))
                assertEquals(imported, work.document.value)
                selectGroup(owner.id)
                val mode = rule.onNodeWithTag("pro-group-compositing").performScrollTo().assertIsDisplayed()
                    .assertIsEnabled()
                mode.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Pass through"))
                mode.performTouchInput { click(center) }
                rule.waitUntil(18_000) { group().compositing == ProGroupCompositing.ISOLATED }
                val isolated = rule.runOnIdle { work.document.value }
                assertEquals(imported.layers, isolated.layers)
                assertEquals(owner.children, group(isolated).children)
                assertEquals(imported, work.session.value.history.undo.last().document)
                verifyBackdrop(isolated, overlap = Color.GREEN)
                rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.document.value == imported }

                option("Save project")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef?.name == named }
                val saved = requireNotNull(ProStore.loadNamed(context, named))
                assertEquals(imported, saved.content.document)
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                touch(named, scroll = true)
                rule.waitUntil(18_000) {
                    work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
                }
                assertEquals(owner, group())
                verifyBackdrop(work.document.value, overlap = Color.BLACK)
                selectGroup(owner.id)
                rule.onNodeWithTag("pro-group-compositing").performScrollTo().assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Pass through"))

                exportOwner = work.document.value
                option("Export PSD…")
                waitText("Export PSD")
                assertArrayEquals(sentinel, bytes(destination))
                touch("Choose destination…")
                waitText("PSD document exported.", substring = true)
                val transferred = bytes(destination)
                checkGroupKeys(transferred)
                assertEquals(Color.BLACK, AndroidProPsdGroupFixture.rawCompositePixel(transferred, 32, 32))
                assertEquals(Color.RED, AndroidProPsdGroupFixture.rawCompositePixel(transferred, 8, 32))
                val exported = ProPsdCodec.read(ByteArrayInputStream(transferred))
                val exportedFolder = exported.roots.filterIsInstance<ProPsdFolder>().single()
                assertEquals(owner.id, exportedFolder.nativeId)
                assertEquals(ProGroupCompositing.PASS_THROUGH, exportedFolder.compositing)
                val child = exportedFolder.children.single() as ProPsdLayer
                assertEquals(imported.layers.last().layerId, child.nativeId)
                assertEquals(ProBlend.MULTIPLY, child.blend)
                assertEquals(Color.GREEN, psdPixel(child.pixels, 16, 32))
                assertEquals(1, work.opens)
                assertEquals(1, work.destinations)
                assertArrayEquals(original, bytes(source))
                sources.forEachIndexed { index, uri -> assertArrayEquals(retained[index], bytes(uri)) }
                assertNull(journal.read(ExportWorkspace.PRO))
            } finally {
                if (mounted) {
                    rule.runOnIdle { work.mounted.value = false }
                    rule.waitForIdle()
                }
                val outstanding = journal.read(ExportWorkspace.PRO)
                if (outstanding != null && exportOwner != null &&
                    PendingProExportRecipe.recoverProject(outstanding)?.document == exportOwner) {
                    journal.discard(outstanding)
                    ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
                }
                ProStore.delete(context, named)
                sourceFolders.forEach(::deleteOwnedSources)
            }
        }

    @Test
    fun actualFractionalPsdPassThroughOpacityKeepsBackdropAndNamedWork() =
        withOwnedPsdDocuments("psd-pa-") { seed ->
            val canvas = ProPixelSize(96, 64)
            val entries = listOf(
                AndroidProPsdGroupFixture.Entry(11, "Opaque red backdrop", 0,
                    color = Color.RED, width = 32, height = 48),
                AndroidProPsdGroupFixture.Entry(14, "Half red backdrop", 0, left = 32,
                    color = Color.argb(128, 255, 0, 0), width = 32, height = 48),
                AndroidProPsdGroupFixture.Entry(21, "</Layer group>", 3),
                AndroidProPsdGroupFixture.Entry(12, "Multiply green", 0, left = 8,
                    color = Color.GREEN, width = 80, height = 32, recordBlend = "mul "),
                AndroidProPsdGroupFixture.Entry(13, "Normal blue", 0, left = 16,
                    color = Color.BLUE, width = 64, height = 32),
                AndroidProPsdGroupFixture.Entry(21, "Fractional Pass Through", 1,
                    opacity = 128, sectionBlend = "pass")
            )
            val original = AndroidProPsdGroupFixture.bytes(entries,
                canvasWidth = canvas.width, canvasHeight = canvas.height)
            fun checkHeaders(encoded: ByteArray, opacity: Int) {
                val headers = AndroidProPsdGroupFixture.rawLayerHeaders(encoded)
                assertEquals(listOf(0, 0, 3, 0, 0, 1), headers.map { it.sectionType })
                val boundary = headers.single { it.sectionType == 3 }
                assertEquals("norm", boundary.recordBlend)
                assertEquals("norm", boundary.sectionBlend)
                assertEquals(255, boundary.opacity)
                val folder = headers.single { it.sectionType == 1 }
                assertEquals("norm", folder.recordBlend)
                assertEquals("pass", folder.sectionBlend)
                assertEquals(opacity, folder.opacity)
                val leaves = headers.filter { it.sectionType == 0 }
                assertEquals(listOf("norm", "norm", "mul ", "norm"), leaves.map { it.recordBlend })
                assertEquals(listOf(255, 255, 255, 255), leaves.map { it.opacity })
                headers.forEach {
                    assertNull(it.maskHeader)
                    assertNull(it.maskChannelSize)
                    assertEquals(0, it.clipping)
                    assertEquals(0, it.flags and 1)
                }
            }
            checkHeaders(original, 128)
            assertTrue(AndroidProPsdGroupFixture.rawLayerHeaders(original).none { it.hasNativeId })
            // The independent writer leaves a transparent merged preview. Import must
            // reconstruct the layers, including their live backdrop, rather than use it.
            assertEquals(Color.TRANSPARENT, AndroidProPsdGroupFixture.rawCompositePixel(original, 24, 24))
            val foreign = ProPsdCodec.read(ByteArrayInputStream(original))
            val wireFolder = foreign.roots.filterIsInstance<ProPsdFolder>().single()
            assertEquals(128, wireFolder.opacity)
            assertEquals(ProGroupCompositing.PASS_THROUGH, wireFolder.compositing)
            assertEquals(listOf(12, 13), wireFolder.children.map { it.id })
            val colors = listOf(Color.RED, Color.argb(128, 255, 0, 0), Color.GREEN, Color.BLUE)
            val sizes = listOf(ProPixelSize(32, 48), ProPixelSize(32, 48),
                ProPixelSize(80, 32), ProPixelSize(64, 32))
            fun checkPlanes(layers: List<ProPsdLayer>) {
                assertEquals(listOf(0, 32, 8, 16), layers.map { it.x })
                assertEquals(listOf(8, 8, 8, 8), layers.map { it.y })
                assertEquals(sizes, layers.map { it.pixels.size })
                assertEquals(listOf(ProBlend.NORMAL, ProBlend.NORMAL, ProBlend.MULTIPLY, ProBlend.NORMAL),
                    layers.map { it.blend })
                assertEquals(listOf(255, 255, 255, 255), layers.map { it.opacity })
                layers.forEachIndexed { index, layer ->
                    val values = listOf(Color.red(colors[index]), Color.green(colors[index]),
                        Color.blue(colors[index]), Color.alpha(colors[index]))
                    ProPsdPixels.rgbaIds.forEachIndexed { plane, channel ->
                        assertArrayEquals(ByteArray(sizes[index].pixelCount.toInt()) { values[plane].toByte() },
                            requireNotNull(layer.pixels.copyPlane(channel)))
                    }
                }
            }
            checkPlanes(foreign.layers)

            val source = seed("source.psd", original)
            val sentinel = byteArrayOf(21, 47, 95)
            val destination = seed("pass-alpha.psd", sentinel)
            val initial = ProDocument()
            val work = Work(initial, initial).apply {
                importUri = source
                destinationUri = destination
            }
            val named = "PSD pass alpha " + System.nanoTime().toString().takeLast(10)
            val sourceFolders = mutableSetOf<String>()
            val journal = PendingExportJournal(context.filesDir)
            var mounted = false
            var exportOwner: ProDocument? = null
            fun group(document: ProDocument = work.document.value) =
                requireNotNull(document.layerTree).roots.filterIsInstance<ProLayerNode.Group>().single()
            fun checkPixels(document: ProDocument, opacity: Int) {
                // Independent integer endpoint interpolation, once for the whole Group.
                // Green Multiply first makes opaque red black; opaque blue then replaces
                // that endpoint. Per-child attenuation would leave red about 63 at byte 128
                // and give alpha about 192 over transparent, not these 127/128 endpoints.
                val expected = when (opacity) {
                    128 -> listOf(
                        Triple(12, 24, Color.rgb(127, 0, 0)),
                        Triple(24, 24, Color.rgb(127, 0, 128)),
                        Triple(48, 24, Color.argb(192, 85, 0, 170)),
                        Triple(72, 24, Color.argb(128, 0, 0, 255)),
                        Triple(84, 24, Color.argb(128, 0, 255, 0))
                    )
                    64 -> listOf(
                        Triple(12, 24, Color.rgb(191, 0, 0)),
                        Triple(24, 24, Color.rgb(191, 0, 64)),
                        Triple(48, 24, Color.argb(160, 153, 0, 102)),
                        Triple(72, 24, Color.argb(64, 0, 0, 255)),
                        Triple(84, 24, Color.argb(64, 0, 255, 0))
                    )
                    else -> error("Unexpected fixture opacity")
                } + listOf(
                    Triple(4, 24, Color.RED),
                    Triple(24, 48, Color.RED),
                    Triple(48, 48, Color.argb(128, 255, 0, 0)),
                    Triple(72, 48, Color.TRANSPARENT),
                    Triple(4, 4, Color.TRANSPARENT)
                )
                val bitmap = ProRaster.renderOutput(context, document, canvas, preview = false)
                try {
                    assertEquals(canvas.width, bitmap.width)
                    assertEquals(canvas.height, bitmap.height)
                    expected.forEach { (x, y, color) ->
                        assertEquals("Group opacity $opacity at ($x,$y)", color, bitmap.getPixel(x, y))
                    }
                } finally { bitmap.recycle() }
            }

            try {
                assertNull(journal.read(ExportWorkspace.PRO))
                mount(work)
                mounted = true
                option("Import PSD…")
                waitText("PSD import details")
                touch("Done")
                // Retained session publication follows the document callback in SideEffect.
                rule.waitUntil(18_000) {
                    work.document.value.layers.size == 4 && work.document.value.layerTree != null &&
                        work.session.value.history.undo.lastOrNull()?.document == initial &&
                        work.session.value.contentRevision == 1L && work.session.value.sourceRevision == 1L
                }
                val imported = rule.runOnIdle { work.document.value to work.session.value }
                val sources = imported.first.layers.map { Uri.parse(it.uri) }
                val sourceCopies = sources.map {
                    assertTrue(ProOraSourceStore.requireSource(context, it))
                    sourceFolders += it.pathSegments[1]
                    bytes(it)
                }
                sourceCopies.forEachIndexed { index, copy ->
                    val png = ProOraPngCodec.inspect(copy, {})
                    assertEquals(foreign.layers[index].pixels, ProPsdPng.decode(png, checkActive = {}))
                }
                val owner = group(imported.first)
                assertEquals(128 / 255f, owner.opacity, 0f)
                assertEquals(ProGroupCompositing.PASS_THROUGH, owner.compositing)
                assertFalse(owner.locked)
                assertNull(owner.mask)
                assertEquals(imported.first.layers.drop(2).map { it.layerId }, owner.children.map { it.id })
                assertEquals(imported.first.layers.map { it.layerId }, requireNotNull(imported.first.layerTree).paintOrder)
                assertEquals(sizes, imported.first.layers.map { it.sourceSize })
                assertTrue(imported.first.layers.all { it.opacity == 1f && it.nativePlacementId != null })
                assertEquals(1, imported.second.history.undo.size)
                assertTrue(imported.second.history.redo.isEmpty())
                checkPixels(imported.first, 128)

                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-group-${owner.id}").performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                rule.onNodeWithTag("pro-group-compositing").performScrollTo().assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Pass through"))
                val beforeEdit = rule.runOnIdle { work.document.value to work.session.value }
                assertEquals(imported.first, beforeEdit.first)
                assertEquals(imported.second.history, beforeEdit.second.history)
                rule.onNodeWithTag("pro-group-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.25f)) }
                rule.waitUntil(18_000) {
                    group().opacity == .25f &&
                        work.session.value.history.undo.size == beforeEdit.second.history.undo.size + 1 &&
                        work.session.value.contentRevision == beforeEdit.second.contentRevision + 1
                }
                val edited = rule.runOnIdle { work.document.value to work.session.value }
                assertEquals(owner.copy(opacity = .25f), group(edited.first))
                assertEquals(imported.first, edited.first.copy(layerTree = imported.first.layerTree))
                assertEquals(imported.first.layers, edited.first.layers)
                assertEquals(requireNotNull(imported.first.layerTree).paintOrder,
                    requireNotNull(edited.first.layerTree).paintOrder)
                assertEquals(beforeEdit.second.history.undo, edited.second.history.undo.dropLast(1))
                assertEquals(beforeEdit.first, edited.second.history.undo.last().document)
                assertTrue(edited.second.history.redo.isEmpty())
                assertEquals(beforeEdit.second.sourceRevision, edited.second.sourceRevision)
                assertEquals(beforeEdit.second.selectedLayer, edited.second.selectedLayer)
                checkPixels(edited.first, 64)

                rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(18_000) {
                    work.document.value == imported.first &&
                        work.session.value.history.undo == beforeEdit.second.history.undo &&
                        work.session.value.history.redo.singleOrNull()?.document == edited.first &&
                        work.session.value.contentRevision == edited.second.contentRevision + 1
                }
                assertEquals(beforeEdit.second.sourceRevision, work.session.value.sourceRevision)
                checkPixels(work.document.value, 128)
                rule.onNodeWithContentDescription("Redo", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(18_000) {
                    work.document.value == edited.first &&
                        work.session.value.history.undo == edited.second.history.undo &&
                        work.session.value.history.redo.isEmpty() &&
                        work.session.value.contentRevision == edited.second.contentRevision + 2
                }
                assertEquals(beforeEdit.second.sourceRevision, work.session.value.sourceRevision)
                checkPixels(work.document.value, 64)

                option("Save project")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef?.name == named }
                val saved = requireNotNull(ProStore.loadNamed(context, named))
                assertEquals(named, saved.project.name)
                assertEquals(edited.first, saved.content.document)
                assertEquals(.25f, group(saved.content.document).opacity, 0f)
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                touch(named, scroll = true)
                rule.waitUntil(18_000) {
                    work.document.value == edited.first && work.session.value.saveTarget.savedRef == saved.project
                }
                checkPixels(work.document.value, 64)

                exportOwner = work.document.value
                val beforeReview = rule.runOnIdle { work.document.value to work.session.value }
                option("Export PSD…")
                waitText("Export PSD")
                rule.onNodeWithText("PSD stores this group opacity as one eight-bit value.", substring = true)
                    .performScrollTo().assertIsDisplayed()
                assertArrayEquals(sentinel, bytes(destination))
                touch("Cancel")
                rule.waitUntil(18_000) { rule.onAllNodesWithTag("pro-psd-review").fetchSemanticsNodes().isEmpty() }
                val cancelled = rule.runOnIdle { work.document.value to work.session.value }
                assertEquals(beforeReview.first, cancelled.first)
                assertEquals(beforeReview.second.history, cancelled.second.history)
                assertEquals(beforeReview.second.contentRevision, cancelled.second.contentRevision)
                assertEquals(beforeReview.second.sourceRevision, cancelled.second.sourceRevision)
                assertEquals(beforeReview.second.saveTarget, cancelled.second.saveTarget)
                assertEquals(0, work.destinations)
                assertArrayEquals(sentinel, bytes(destination))
                assertArrayEquals(original, bytes(source))
                sources.forEachIndexed { index, uri -> assertArrayEquals(sourceCopies[index], bytes(uri)) }
                assertNull(journal.read(ExportWorkspace.PRO))

                option("Export PSD…")
                waitText("Export PSD")
                rule.onNodeWithText("PSD stores this group opacity as one eight-bit value.", substring = true)
                    .performScrollTo().assertIsDisplayed()
                assertArrayEquals(sentinel, bytes(destination))
                touch("Choose destination…")
                waitText("PSD document exported.", substring = true)
                val transferred = bytes(destination)
                checkHeaders(transferred, 64)
                val exported = ProPsdCodec.read(ByteArrayInputStream(transferred))
                val folder = exported.roots.filterIsInstance<ProPsdFolder>().single()
                assertEquals(owner.id, folder.nativeId)
                assertEquals(64, folder.opacity)
                assertEquals(ProGroupCompositing.PASS_THROUGH, folder.compositing)
                assertNull(folder.userMask)
                assertEquals(owner.children.map { it.id }, folder.children.map { it.nativeId })
                assertEquals(imported.first.layers.map { it.layerId }, exported.layers.map { it.nativeId })
                // Saturated RGB and alpha 128 remain exact through the existing independent
                // leaf materialization; Group opacity must never enter those four planes.
                checkPlanes(exported.layers)
                assertEquals(foreign.layers.map { it.pixels }, exported.layers.map { it.pixels })
                // PSD's standard merged RGB is matted over white, with separate alpha.
                // These are independent constants, not the exporter's matte helper.
                val preview = listOf(
                    Triple(4, 24, Color.RED),
                    Triple(12, 24, Color.rgb(191, 0, 0)),
                    Triple(24, 24, Color.rgb(191, 0, 64)),
                    Triple(48, 24, Color.argb(160, 191, 95, 159)),
                    Triple(72, 24, Color.argb(64, 191, 191, 255)),
                    Triple(84, 24, Color.argb(64, 191, 255, 191)),
                    Triple(48, 48, Color.argb(128, 255, 127, 127)),
                    Triple(72, 48, Color.argb(0, 255, 255, 255))
                )
                preview.forEach { (x, y, color) ->
                    assertEquals("Raw PSD preview at ($x,$y)", color,
                        AndroidProPsdGroupFixture.rawCompositePixel(transferred, x, y))
                    assertEquals(color, psdPixel(exported.composite, x, y))
                }
                val afterExport = rule.runOnIdle { work.document.value to work.session.value }
                assertEquals(beforeReview.first, afterExport.first)
                assertEquals(beforeReview.second.history, afterExport.second.history)
                assertEquals(beforeReview.second.contentRevision, afterExport.second.contentRevision)
                assertEquals(beforeReview.second.sourceRevision, afterExport.second.sourceRevision)
                assertEquals(saved, ProStore.loadNamed(context, named))
                assertEquals(1, work.opens)
                assertEquals(1, work.destinations)
                assertArrayEquals(original, bytes(source))
                sources.forEachIndexed { index, uri -> assertArrayEquals(sourceCopies[index], bytes(uri)) }
                assertNull(journal.read(ExportWorkspace.PRO))
            } finally {
                if (mounted) {
                    rule.runOnIdle { work.mounted.value = false }
                    rule.waitForIdle()
                }
                val outstanding = journal.read(ExportWorkspace.PRO)
                if (outstanding != null && exportOwner != null &&
                    PendingProExportRecipe.recoverProject(outstanding)?.document == exportOwner) {
                    journal.discard(outstanding)
                    ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
                }
                ProStore.delete(context, named)
                sourceFolders.forEach(::deleteOwnedSources)
            }
        }

    @Test
    fun actualPsdPickerKeepsIndependentRgbaInsideEditableNamedFolders() {
        val work = Work(ProDocument(), ProDocument())
        val owned = mutableListOf<Uri>()
        val adoptedFolders = mutableSetOf<String>()
        val journal = PendingExportJournal(context.filesDir)
        var adopted: ProDocument? = null
        var mounted = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val original = AndroidProPsdGroupFixture.bytes()
            val importedFile = download(owned, "isolated-folders.psd", ProPsdCodec.MIME, original)
            val destination = download(owned, "exported-folders.psd", "application/octet-stream", byteArrayOf(17, 19, 23))
            work.importUri = importedFile
            work.destinationUri = destination
            mount(work)
            mounted = true
            option("Import PSD…")
            waitText("PSD import details")
            waitText("Folder expansion state remains in the original PSD.", substring = true)
            touch("Done")
            val document = rule.runOnIdle { work.document.value }
            adopted = document
            assertEquals(listOf("Red base", "Half green", "Half blue"), document.layers.map { it.name })
            val tree = requireNotNull(document.layerTree)
            val ids = document.layers.map { requireNotNull(it.layerId) }
            val folder = tree.roots[1] as ProLayerNode.Group
            val inner = folder.children[1] as ProLayerNode.Group
            assertEquals("Outer folder", folder.name)
            assertEquals("Inner folder", inner.name)
            assertEquals(ProGroupCompositing.ISOLATED, folder.compositing)
            assertEquals(ProGroupCompositing.ISOLATED, inner.compositing)
            assertEquals(ProLayerNode.Layer(ids[0]), tree.roots[0])
            assertEquals(ProLayerNode.Layer(ids[1]), folder.children[0])
            assertEquals(ProLayerNode.Layer(ids[2]), inner.children.single())
            assertEquals(ids, tree.paintOrder)

            val sources = document.layers.map { Uri.parse(it.uri) }
            sources.forEach { uri ->
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedFolders += uri.pathSegments[1]
            }
            val originalLayers = sources.map(::bytes)
            val rendered = ProRaster.renderOutput(context, document, size, preview = false)
            try {
                assertEquals(Color.RED, rendered.getPixel(4, 16))
                val onRed = rendered.getPixel(12, 16)
                assertEquals(255, Color.alpha(onRed))
                assertTrue(Color.red(onRed) in 126..128)
                assertTrue(Color.green(onRed) in 127..129)
                assertEquals(0, Color.blue(onRed))
                val onTransparent = rendered.getPixel(20, 16)
                assertTrue(Color.alpha(onTransparent) in 191..193)
                assertEquals(0, Color.red(onTransparent))
                assertTrue(Color.green(onTransparent) in 83..87)
                assertTrue(Color.blue(onTransparent) in 168..172)
                assertEquals(Color.argb(128, 0, 0, 255), rendered.getPixel(28, 16))
                assertEquals(0, rendered.getPixel(28, 2))
            } finally { rendered.recycle() }

            option("Export PSD…")
            waitText("Export PSD")
            touch("Choose destination…")
            waitText("PSD document exported.", substring = true)
            assertNull(journal.read(ExportWorkspace.PRO))
            val transferredBytes = bytes(destination)
            assertEquals(listOf(0, 3, 0, 3, 0, 1, 1), AndroidProPsdGroupFixture.rawSectionTypes(transferredBytes))
            val exported = ProPsdCodec.read(ByteArrayInputStream(transferredBytes))
            val outer = exported.roots[1] as ProPsdFolder
            val nested = outer.children[1] as ProPsdFolder
            assertEquals(folder.id, outer.nativeId)
            assertEquals(inner.id, nested.nativeId)
            assertEquals(ids, exported.layers.map { it.nativeId })
            assertEquals(listOf(Color.RED, Color.argb(128, 0, 255, 0), Color.argb(128, 0, 0, 255)),
                exported.layers.map { psdPixel(it.pixels, 5, 7) })
            assertTrue(Color.alpha(psdPixel(exported.composite, 20, 16)) in 191..193)
            assertArrayEquals(original, bytes(importedFile))
            sources.forEachIndexed { index, uri -> assertArrayEquals(originalLayers[index], bytes(uri)) }
            assertEquals(1, rule.runOnIdle { work.opens })
            assertEquals(1, rule.runOnIdle { work.destinations })
        } finally {
            if (mounted) {
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            val outstanding = journal.read(ExportWorkspace.PRO)
            if (outstanding != null && adopted != null && PendingProExportRecipe.recoverProject(outstanding)?.document == adopted) {
                journal.discard(outstanding)
                ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
            }
            adoptedFolders.forEach(::deleteOwnedSources)
            owned.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test
    fun isolatedPsdFolderOpacityRemainsEditableAndKeepsIndependentChildPixels() {
        val work = Work(ProDocument(), ProDocument())
        val named = "PSD opacity " + System.nanoTime().toString().takeLast(10)
        val owned = mutableListOf<Uri>()
        val ownedSourceFolders = mutableSetOf<String>()
        val journal = PendingExportJournal(context.filesDir)
        var editedDocument: ProDocument? = null
        var mounted = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val fixture = AndroidProPsdGroupFixture.bytes(AndroidProPsdGroupFixture.entriesWithOpacity(96, 192))
            val source = download(owned, "folder-opacity.psd", ProPsdCodec.MIME, fixture)
            val sentinel = byteArrayOf(13, 46, 72)
            val destination = download(owned, "folder-opacity-export.psd", ProPsdCodec.MIME, sentinel)
            work.importUri = source
            work.destinationUri = destination
            mount(work)
            mounted = true
            option("Import PSD…")
            waitText("PSD import details")
            touch("Done")
            rule.waitUntil(18_000) { work.document.value.layerTree != null && work.document.value.layers.size == 3 }

            fun outer(document: ProDocument) = requireNotNull(document.layerTree).roots[1] as ProLayerNode.Group
            fun inner(document: ProDocument) = outer(document).children[1] as ProLayerNode.Group
            fun layerOrder(document: ProDocument) = document.layers.map { requireNotNull(it.layerId) }
            val imported = rule.runOnIdle { work.document.value to work.session.value }
            val importOuter = outer(imported.first)
            val importInner = inner(imported.first)
            assertEquals(96 / 255f, importOuter.opacity, 0f)
            assertEquals(192 / 255f, importInner.opacity, 0f)
            assertEquals("Outer folder", importOuter.name)
            assertEquals("Inner folder", importInner.name)
            assertEquals(layerOrder(imported.first), requireNotNull(imported.first.layerTree).paintOrder)
            assertTrue(imported.first.layers.all { it.opacity == 1f })
            val rawSources = imported.first.layers.map { Uri.parse(it.uri) }
            rawSources.forEach {
                assertTrue(ProOraSourceStore.requireSource(context, it))
                ownedSourceFolders += it.pathSegments[1]
            }
            val sourceCopies = rawSources.map(::bytes)

            fun checkComposition(document: ProDocument, opacity: Int) {
                val rendered = ProRaster.renderOutput(context, document, size, preview = false)
                try {
                    val greenOnRed = scalePsdByte(128, opacity)
                    val alpha = scalePsdByte(176, opacity)
                    assertEquals(Color.RED, rendered.getPixel(4, 16))
                    assertPsdColor(Color.rgb(255 - greenOnRed, greenOnRed, 0), rendered.getPixel(12, 16))
                    val overlap = rendered.getPixel(20, 16)
                    val overlapAlpha = Color.alpha(overlap)
                    assertTrue(kotlin.math.abs(overlapAlpha - alpha) <= 1)
                    assertEquals(0, Color.red(overlap))
                    assertTrue(kotlin.math.abs(scalePsdByte(Color.green(overlap), overlapAlpha) -
                        scalePsdByte(80, opacity)) <= 1)
                    assertTrue(kotlin.math.abs(scalePsdByte(Color.blue(overlap), overlapAlpha) -
                        scalePsdByte(96, opacity)) <= 1)
                    assertPsdColor(Color.argb(scalePsdByte(96, opacity), 0, 0, 255), rendered.getPixel(28, 16))
                    assertEquals(0, rendered.getPixel(28, 2))
                } finally { rendered.recycle() }
            }
            checkComposition(imported.first, 96)

            rule.openProTool("Layers")
            rule.onNodeWithTag("pro-group-${importOuter.id}").performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performTouchInput { click(center) }
            rule.onNodeWithTag("pro-group-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.5f)) }
            rule.waitUntil(18_000) {
                outer(work.document.value).opacity == .5f &&
                    work.session.value.history.undo.size == imported.second.history.undo.size + 1
            }
            val edited = rule.runOnIdle { work.document.value to work.session.value }
            editedDocument = edited.first
            assertEquals(imported.first, edited.second.history.undo.last().document)
            assertEquals(imported.first.layers, edited.first.layers)
            assertEquals(importOuter.id, outer(edited.first).id)
            assertEquals(importInner, inner(edited.first))
            assertEquals(layerOrder(imported.first), requireNotNull(edited.first.layerTree).paintOrder)
            checkComposition(edited.first, 128)

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef?.name == named }
            val saved = requireNotNull(ProStore.loadNamed(context, named))
            assertEquals(edited.first, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(named, scroll = true)
            rule.waitUntil(18_000) {
                work.document.value == edited.first && work.session.value.saveTarget.savedRef == saved.project
            }
            checkComposition(work.document.value, 128)

            option("Export PSD…")
            waitText("Export PSD")
            assertArrayEquals(sentinel, bytes(destination))
            rule.onNodeWithText("PSD stores this group opacity as one eight-bit value.", substring = true)
                .performScrollTo().assertIsDisplayed()
            touch("Choose destination…")
            waitText("PSD document exported.", substring = true)
            assertNull(journal.read(ExportWorkspace.PRO))
            val transferred = bytes(destination)
            assertEquals(listOf(0 to 255, 3 to 255, 0 to 255, 3 to 255, 0 to 255, 1 to 192, 1 to 128),
                AndroidProPsdGroupFixture.rawLayerHeaders(transferred).map { it.sectionType to it.opacity })
            val exported = ProPsdCodec.read(ByteArrayInputStream(transferred))
            val folder = exported.roots[1] as ProPsdFolder
            val nested = folder.children[1] as ProPsdFolder
            assertEquals(importOuter.id, folder.nativeId)
            assertEquals(importInner.id, nested.nativeId)
            assertEquals(128, folder.opacity)
            assertEquals(192, nested.opacity)
            assertEquals(layerOrder(imported.first), exported.layers.map { it.nativeId })
            assertEquals(listOf(0, 8, 16), exported.layers.map { it.x })
            assertEquals(listOf(255, 255, 255), exported.layers.map { it.opacity })
            assertEquals(listOf(Color.RED, Color.argb(128, 0, 255, 0), Color.argb(128, 0, 0, 255)),
                exported.layers.map { psdPixel(it.pixels, 5, 7) })
            assertPsdColor(Color.rgb(191, 64, 0), psdPixel(exported.composite, 12, 16))
            assertPsdColor(Color.argb(88, 167, 207, 215), psdPixel(exported.composite, 20, 16))
            assertPsdColor(Color.argb(48, 207, 207, 255), psdPixel(exported.composite, 28, 16))
            assertEquals(edited.first, work.document.value)
            assertEquals(saved, ProStore.loadNamed(context, named))
            assertArrayEquals(fixture, bytes(source))
            rawSources.forEachIndexed { index, uri -> assertArrayEquals(sourceCopies[index], bytes(uri)) }
            assertEquals(1, rule.runOnIdle { work.opens })
            assertEquals(1, rule.runOnIdle { work.destinations })
        } finally {
            if (mounted) {
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            val outstanding = journal.read(ExportWorkspace.PRO)
            if (outstanding != null && editedDocument != null &&
                PendingProExportRecipe.recoverProject(outstanding)?.document == editedDocument) {
                journal.discard(outstanding)
                ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
            }
            ProStore.delete(context, named)
            ownedSourceFolders.forEach(::deleteOwnedSources)
            owned.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test
    fun isolatedHiddenPsdFolderKeepsOwnAndChildVisibilityAcrossNamedOpenAndExport() {
        val work = Work(ProDocument(), ProDocument())
        val named = "PSD hidden " + System.nanoTime().toString().takeLast(10)
        val owned = mutableListOf<Uri>()
        val sourceFolders = mutableSetOf<String>()
        val journal = PendingExportJournal(context.filesDir)
        var importedDocument: ProDocument? = null
        var mounted = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val records = AndroidProPsdGroupFixture.entriesWithOpacity(96, 192).map { entry ->
                when {
                    entry.type == 1 -> entry.copy(flags = 0x1a)
                    entry.type == 0 && entry.id == 12 -> entry.copy(flags = 0x0a)
                    else -> entry
                }
            }
            val originalBytes = AndroidProPsdGroupFixture.bytes(records)
            val source = download(owned, "hidden-folders.psd", ProPsdCodec.MIME, originalBytes)
            val sentinel = byteArrayOf(19, 46, 81)
            val destination = download(owned, "hidden-folders-export.psd", ProPsdCodec.MIME, sentinel)
            work.importUri = source
            work.destinationUri = destination
            mount(work)
            mounted = true
            option("Import PSD…")
            waitText("PSD import details")
            touch("Done")
            rule.waitUntil(18_000) { work.document.value.layers.size == 3 && work.document.value.layerTree != null }

            fun outer(document: ProDocument) =
                requireNotNull(document.layerTree).roots[1] as ProLayerNode.Group
            fun inner(document: ProDocument) = outer(document).children[1] as ProLayerNode.Group
            val imported = rule.runOnIdle { work.document.value }
            importedDocument = imported
            val folder = outer(imported)
            val nested = inner(imported)
            val ids = imported.layers.map { requireNotNull(it.layerId) }
            assertEquals(listOf("Red base", "Half green", "Half blue"), imported.layers.map { it.name })
            assertFalse(folder.visible)
            assertTrue(nested.visible)
            assertEquals(listOf(true, false, true), imported.layers.map { it.visible })
            assertEquals(96 / 255f, folder.opacity, 0f)
            assertEquals(192 / 255f, nested.opacity, 0f)
            assertEquals(ids, requireNotNull(imported.layerTree).paintOrder)
            assertEquals(ProLayerNode.Layer(ids[1]), folder.children[0])
            assertEquals(ProLayerNode.Layer(ids[2]), nested.children.single())
            val sources = imported.layers.map { Uri.parse(it.uri) }
            sources.forEach {
                assertTrue(ProOraSourceStore.requireSource(context, it))
                sourceFolders += it.pathSegments[1]
            }
            val sourceCopies = sources.map(::bytes)

            fun checkPixels(document: ProDocument, shown: Boolean) {
                val image = ProRaster.renderOutput(context, document, size, preview = false)
                try {
                    assertEquals(Color.RED, image.getPixel(4, 16))
                    assertEquals(Color.RED, image.getPixel(12, 16))
                    if (shown) {
                        val blue = Color.argb(36, 0, 0, 255)
                        assertPsdColor(blue, image.getPixel(20, 16))
                        assertPsdColor(blue, image.getPixel(28, 16))
                    } else {
                        assertEquals(0, image.getPixel(20, 16))
                        assertEquals(0, image.getPixel(28, 16))
                    }
                    assertEquals(0, image.getPixel(28, 2))
                } finally { image.recycle() }
            }
            checkPixels(imported, shown = false)

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef?.name == named }
            val saved = requireNotNull(ProStore.loadNamed(context, named))
            assertEquals(imported, saved.content.document)
            val nativeWire = JSONObject(ProStore.encode(saved.content.document))
            assertEquals(54, nativeWire.getInt("version"))
            val hidden = nativeWire.getJSONArray("layerTree").getJSONObject(1)
            assertEquals(false, hidden.getBoolean("visible"))
            assertFalse(hidden.getJSONArray("children").getJSONObject(1).has("visible"))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(named, scroll = true)
            rule.waitUntil(18_000) {
                work.document.value == imported && work.session.value.saveTarget.savedRef == saved.project
            }
            checkPixels(work.document.value, shown = false)

            option("Export PSD…")
            waitText("Export PSD")
            assertArrayEquals(sentinel, bytes(destination))
            touch("Choose destination…")
            waitText("PSD document exported.", substring = true)
            assertNull(journal.read(ExportWorkspace.PRO))
            val published = bytes(destination)
            val headers = AndroidProPsdGroupFixture.rawLayerHeaders(published)
            assertEquals(listOf(0, 3, 0, 3, 0, 1, 1), headers.map { it.sectionType })
            assertEquals(listOf(0x08, 0x1a, 0x0a, 0x1a, 0x08, 0x18, 0x1a), headers.map { it.flags })
            assertEquals(listOf(255, 255, 255, 255, 255, 192, 96), headers.map { it.opacity })
            val reopened = ProPsdCodec.read(ByteArrayInputStream(published))
            val exportedFolder = reopened.roots[1] as ProPsdFolder
            val exportedNested = exportedFolder.children[1] as ProPsdFolder
            assertEquals(folder.id, exportedFolder.nativeId)
            assertEquals(nested.id, exportedNested.nativeId)
            assertFalse(exportedFolder.visible)
            assertTrue(exportedNested.visible)
            assertEquals(ids, reopened.layers.map { it.nativeId })
            assertEquals(listOf(true, false, true), reopened.layers.map { it.visible })
            assertEquals(listOf(Color.RED, Color.argb(128, 0, 255, 0), Color.argb(128, 0, 0, 255)),
                reopened.layers.map { psdPixel(it.pixels, 5, 7) })
            assertEquals(Color.RED, psdPixel(reopened.composite, 12, 16))
            assertEquals(0x00ffffff, psdPixel(reopened.composite, 20, 16))
            assertEquals(0x00ffffff, psdPixel(reopened.composite, 28, 16))

            val beforeShow = rule.runOnIdle { work.session.value.history }
            rule.openProTool("Layers")
            rule.onNodeWithTag("pro-group-${folder.id}").performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performTouchInput { click(center) }
            rule.onNodeWithTag("pro-group-visibility").performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(18_000) {
                outer(work.document.value).visible &&
                    work.session.value.history.undo.size == beforeShow.undo.size + 1
            }
            val shown = rule.runOnIdle { work.document.value }
            assertEquals(folder.copy(visible = true), outer(shown))
            assertEquals(imported.layers, shown.layers)
            assertEquals(imported, work.session.value.history.undo.last().document)
            checkPixels(shown, shown = true)
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(18_000) { work.document.value == imported }
            checkPixels(work.document.value, shown = false)
            assertEquals(saved, ProStore.loadNamed(context, named))
            assertArrayEquals(originalBytes, bytes(source))
            assertArrayEquals(published, bytes(destination))
            sources.forEachIndexed { index, uri -> assertArrayEquals(sourceCopies[index], bytes(uri)) }
            assertEquals(1, rule.runOnIdle { work.opens })
            assertEquals(1, rule.runOnIdle { work.destinations })
        } finally {
            if (mounted) {
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            val outstanding = journal.read(ExportWorkspace.PRO)
            if (outstanding != null && importedDocument != null &&
                PendingProExportRecipe.recoverProject(outstanding)?.document == importedDocument) {
                journal.discard(outstanding)
                ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
            }
            ProStore.delete(context, named)
            sourceFolders.forEach(::deleteOwnedSources)
            owned.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test
    fun independentPsdClippingBytesRejectUnsupportedLayerAndStackSemantics() {
        val records = clippedFolderEntries()
        val fixture = AndroidProPsdGroupFixture.bytes(records)
        val accepted = ProPsdCodec.read(ByteArrayInputStream(fixture))
        assertEquals(listOf(null, 12), accepted.layers.map { it.clippingBase })
        val rewritten = ByteArrayOutputStream().also { ProPsdCodec.write(accepted, it) }.toByteArray()
        assertEquals(listOf(0, 0, 1, 0), AndroidProPsdGroupFixture.rawLayerHeaders(rewritten).map { it.clipping })
        assertEquals(accepted.roots, ProPsdCodec.read(ByteArrayInputStream(rewritten)).roots)

        fun reject(entries: List<AndroidProPsdGroupFixture.Entry>, layer: String, reason: String) {
            val error = assertThrows(ProPsdRejected::class.java) {
                ProPsdCodec.read(ByteArrayInputStream(AndroidProPsdGroupFixture.bytes(entries)))
            }
            val message = error.message.orEmpty()
            assertTrue(message, layer in message && reason in message)
        }
        fun replacing(index: Int, entry: AndroidProPsdGroupFixture.Entry) =
            records.mapIndexed { at, original -> if (at == index) entry else original }

        reject(replacing(2, records[2].copy(clipping = 2)), "Blue clip", "clipping flag")
        reject(replacing(3, records[3].copy(clipping = 1)), "Clipped folder", "clipped folder")
        reject(records.filterNot { it.id == 12 }, "Blue clip", "adjacent raster")
        reject(replacing(1, records[1].copy(opacity = 128)), "Red base", "full opacity")
        reject(replacing(2, records[2].copy(recordBlend = "mul ")), "Blue clip", "visible Normal")
        reject(replacing(2, records[2].copy(flags = 10)), "Blue clip", "visible Normal")
        reject(replacing(1, records[1].copy(blendClipsAsGroup = 0)), "Blue clip", "independent clipping")
        reject(replacing(2, records[2].copy(left = -1)), "Blue clip", "inside the canvas")

        val muted = replacing(2, records[2].copy(opacity = 0))
        val mutedMember = ProPsdCodec.read(ByteArrayInputStream(AndroidProPsdGroupFixture.bytes(muted))).layers.last()
        assertEquals(0, mutedMember.opacity)
        assertEquals(12, mutedMember.clippingBase)
        assertEquals(accepted.layers.last().pixels, mutedMember.pixels)
    }

    @Test
    fun psdClippingAdmitsTwoCanvasPlanesAndRejectsTheThirdInsideAnIsolatedFolder() {
        val canvasEdge = 2048
        val leafWidth = 256
        val leafHeight = 32
        val canvasPlane = canvasEdge.toLong() * canvasEdge * 4
        assertEquals(32L * 1024 * 1024, 2 * canvasPlane)
        assertEquals(48L * 1024 * 1024, 3 * canvasPlane)
        assertTrue(canvasPlane + 2L * leafWidth * leafHeight * 4 < 32L * 1024 * 1024)

        val folder = clippedFolderEntries().map { entry ->
            if (entry.type == 0) entry.copy(width = leafWidth, height = leafHeight) else entry
        }
        val direct = folder.filter { it.type == 0 }
        val directWire = AndroidProPsdGroupFixture.bytes(direct, canvasEdge, canvasEdge, zipComposite = true)
        val folderWire = AndroidProPsdGroupFixture.bytes(folder, canvasEdge, canvasEdge, zipComposite = true)
        assertTrue(directWire.size < 128 * 1024 && folderWire.size < 128 * 1024)
        val accepted = ProPsdCodec.read(ByteArrayInputStream(directWire))
        assertEquals(ProPixelSize(canvasEdge, canvasEdge), accepted.size)
        assertEquals(listOf(null, 12), accepted.layers.map { it.clippingBase })
        assertEquals(2, ProPsdNativeBridge.prepareImport(accepted, "Direct clipping at budget").assets.size)

        val baseMask = AndroidProPsdGroupFixture.FolderMask(6, 8, 6 + leafWidth, 8 + leafHeight, sample = 128)
        val maskedDirect = direct.map { if (it.id == 12) it.copy(folderMask = baseMask) else it }
        val masked = ProPsdCodec.read(ByteArrayInputStream(AndroidProPsdGroupFixture.bytes(
            maskedDirect, canvasEdge, canvasEdge, zipComposite = true)))
        assertNotNull(masked.layers.first().userMask)
        assertEquals(2, ProPsdNativeBridge.prepareImport(masked, "Masked clip at budget").assets.size)
        // A member mask coexists with both base and member surfaces and still
        // requires the refused third plane, even when the base is also masked.
        val maskedMember = maskedDirect.map {
            if (it.id == 13) it.copy(folderMask = baseMask.copy(left = 4, right = 4 + leafWidth)) else it
        }
        val maskedFailure = assertThrows(ProPsdRejected::class.java) {
            ProPsdCodec.read(ByteArrayInputStream(AndroidProPsdGroupFixture.bytes(
                maskedMember, canvasEdge, canvasEdge, zipComposite = true)))
        }
        assertEquals(13, maskedFailure.layerId)
        assertTrue(maskedFailure.message.orEmpty().contains("native clipping scratch budget"))

        val rejected = assertThrows(ProPsdRejected::class.java) {
            ProPsdCodec.read(ByteArrayInputStream(folderWire))
        }
        assertEquals(13, rejected.layerId)
        assertTrue(rejected.message.orEmpty().contains("Blue clip exceeds the native clipping scratch budget"))
    }

    @Test
    fun actualPsdClippingRetainsEditableBaseAndIndependentPixelsThroughNamedReopen() {
        verifyMountedClipping(clippedAlpha = 255)
    }

    @Test
    fun actualPsdClippingPreservesTranslucentOverlayAndBinaryClipBoundary() {
        verifyMountedClipping(clippedAlpha = 128)
    }

    @Test
    fun actualPsdClippingRetainsMemberOpacityAsAnIndependentByte() {
        verifyMountedClipping(clippedAlpha = 128, clippedOpacity = 128)
    }

    @Test
    fun actualPsdClippingPreservesPartialBaseCoverageInNativeWorkAndLayeredOutput() {
        verifyMountedClipping(clippedAlpha = 128, baseAlpha = 192)
    }

    @Test
    fun actualPsdBaseMaskKeepsIndependentCoverageAndEditableNamedClipping() {
        verifyMountedClipping(clippedAlpha = 128, baseAlpha = 192, baseMask = true)
    }

    private fun verifyMountedClipping(
        clippedAlpha: Int, clippedOpacity: Int = 255, baseAlpha: Int = 255, baseMask: Boolean = false
    ) = withOwnedPsdDocuments(if (baseMask) "pcb-" else "clipping-") { seed ->
        val clipCoverage = scalePsdByte(clippedAlpha, clippedOpacity)
        val work = Work(ProDocument(), ProDocument())
        val named = "PSD clipping " + System.nanoTime().toString().takeLast(10)
        val sourceFolders = mutableSetOf<String>()
        val journal = PendingExportJournal(context.filesDir)
        var editedDocument: ProDocument? = null
        var mounted = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val maskSamples = List(16 * 16) { index ->
                when (index % 16) { 3, 14 -> 0; 4 -> 128; else -> 255 }
            }
            val entries = clippedFolderEntries(clippedAlpha, clippedOpacity, baseAlpha).map { entry ->
                if (baseMask && entry.id == 12) entry.copy(folderMask =
                    AndroidProPsdGroupFixture.FolderMask(6, 8, 22, 24, samples = maskSamples))
                else entry
            }
            val fixture = AndroidProPsdGroupFixture.bytes(entries)
            val inputHeaders = AndroidProPsdGroupFixture.rawLayerHeaders(fixture, includeRasterSamples = true)
            assertEquals(listOf(255, 255, clippedOpacity, 96), inputHeaders.map { it.opacity })
            val wireLayers = ProPsdCodec.read(ByteArrayInputStream(fixture)).layers
            assertEquals(Color.argb(baseAlpha, 255, 0, 0), psdPixel(wireLayers[0].pixels, 6, 6))
            assertEquals(Color.argb(clippedAlpha, 0, 0, 255), psdPixel(wireLayers[1].pixels, 6, 6))
            val source = seed("source.psd", fixture)
            val sentinel = byteArrayOf(19, 46, 73)
            val destination = seed("export", sentinel)
            work.importUri = source
            work.destinationUri = destination
            mount(work)
            mounted = true
            option("Import PSD…")
            waitText("PSD import details")
            touch("Done")
            rule.waitUntil(18_000) { work.document.value.layerTree != null && work.document.value.layers.size == 2 }

            fun folder(document: ProDocument) = requireNotNull(document.layerTree).roots.single() as ProLayerNode.Group
            fun assertClipping(document: ProDocument, folderOpacity: Int) {
                val alpha = scalePsdByte(baseAlpha, folderOpacity)
                val group = folder(document)
                val base = group.children[0] as ProLayerNode.Layer
                val overlay = group.children[1] as ProLayerNode.Layer
                assertEquals(document.layers.map { it.layerId }, listOf(base.id, overlay.id))
                assertNull(base.clippingBase)
                assertEquals(base.id, overlay.clippingBase)
                assertEquals(listOf(1f, clippedOpacity / 255f), document.layers.map { it.opacity })
                val rendered = ProRaster.renderOutput(context, document, size, preview = false)
                try {
                    if (baseMask) {
                        val mask = requireNotNull(document.layers.first().paintedMask)
                        assertEquals(maskSamples, requireNotNull(mask.importedPixelMask).copySamples()
                            .map { it.toInt() and 255 })
                        assertEquals(base.id, mask.layerId)
                        assertNull(document.layers.last().paintedMask)
                        for (y in 0 until 32) for (x in 0 until 32) {
                            val inBase = y in 8 until 24 && x in 9 until 22
                            val coverage = if (!inBase) 0 else if (!mask.enabled) 255
                                else maskSamples[(y - 8) * 16 + x - 6]
                            val coveredAlpha = scalePsdByte(baseAlpha, coverage)
                            val finalAlpha = scalePsdByte(coveredAlpha, folderOpacity)
                            val blue = if (x in 5 until 20) clipCoverage else 0
                            val actual = rendered.getPixel(x, y)
                            assertEquals("base mask alpha at ($x,$y)", finalAlpha, Color.alpha(actual))
                            // Compare premultiplied channels so low-alpha unpremultiply
                            // rounding cannot conceal a coverage or color-contribution error.
                            assertTrue(kotlin.math.abs(scalePsdByte(Color.red(actual), finalAlpha) -
                                scalePsdByte(255 - blue, finalAlpha)) <= 1)
                            assertEquals(0, Color.green(actual))
                            assertTrue(kotlin.math.abs(scalePsdByte(Color.blue(actual), finalAlpha) -
                                scalePsdByte(blue, finalAlpha)) <= 1)
                        }
                        return
                    }
                    // The clip cannot paint outside the base rectangle or its
                    // alpha hole. The surviving run gets folder opacity once.
                    assertEquals(Color.TRANSPARENT, rendered.getPixel(5, 16))
                    assertEquals(Color.TRANSPARENT, rendered.getPixel(7, 16))
                    val expectedOverlap = Color.argb(alpha, 255 - clipCoverage, 0, clipCoverage)
                    val overlap = rendered.getPixel(10, 16)
                    assertEquals(alpha, Color.alpha(overlap))
                    if (clipCoverage == 255) assertEquals(expectedOverlap, overlap)
                    else assertPsdColor(expectedOverlap, overlap)
                    assertEquals(Color.argb(alpha, 255, 0, 0), rendered.getPixel(20, 16))
                } finally { rendered.recycle() }
            }

            val imported = rule.runOnIdle { work.document.value to work.session.value }
            val group = folder(imported.first)
            val sourceUris = imported.first.layers.map { Uri.parse(it.uri) }
            val sourceCopies = sourceUris.map { uri ->
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                sourceFolders += uri.pathSegments[1]
                bytes(uri)
            }
            imported.first.layers.forEachIndexed { index, layer ->
                if (baseMask && index == 0) {
                    val owned = requireNotNull(layer.paintedMask)
                    assertEquals(NativeWorkFiles.digest(sourceCopies[index]), owned.source.sha256)
                } else assertNotNull(layer.originalIdentity)
            }
            assertClipping(imported.first, 96)
            if (baseMask) {
                rule.openProTool("Layers")
                touch("Red base", scroll = true)
                rule.waitUntil(18_000) { work.session.value.selectedLayer == 0 }
                rule.openProTool("Mask")
                waitText("Imported PSD pixel mask")
                val beforeMask = rule.runOnIdle { work.document.value to work.session.value }
                assertEquals(imported.first, beforeMask.first)
                assertEquals(imported.second.history, beforeMask.second.history)
                rule.onNodeWithTag("pro-mask-toggle").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(18_000) {
                    work.document.value.layers.first().paintedMask?.enabled == false &&
                        work.session.value.history.undo.size == beforeMask.second.history.undo.size + 1
                }
                val disabledState = rule.runOnIdle { work.document.value to work.session.value }
                assertEquals(beforeMask.first, disabledState.second.history.undo.last().document)
                assertClipping(disabledState.first, 96)
                val disabled = ProPsdNativeBridge.prepareExport(context, work.document.value, "Disabled base mask").document
                val disabledMask = requireNotNull(disabled.layers.first().userMask)
                assertFalse(disabledMask.enabled)
                assertEquals(maskSamples, disabledMask.plane.copySamples().map { it.toInt() and 255 })
                assertEquals(wireLayers.map { it.pixels }, disabled.layers.map { it.pixels })
                val disabledWire = ByteArrayOutputStream().also { ProPsdCodec.write(disabled, it) }.toByteArray()
                val disabledRaw = AndroidProPsdGroupFixture.rawLayerHeaders(disabledWire, includeRasterSamples = true)[1]
                assertEquals(2, requireNotNull(disabledRaw.maskHeader).last())
                assertEquals(maskSamples, disabledRaw.maskSamples)
                val disabledReopen = ProPsdCodec.read(ByteArrayInputStream(disabledWire))
                assertFalse(requireNotNull(disabledReopen.layers.first().userMask).enabled)
                rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                // The document callback runs in restoreHistory; the externally
                // retained session is published by the following Compose SideEffect.
                // Observe both before asserting the exact undo/redo checkpoint.
                rule.waitUntil(18_000) {
                    work.document.value == imported.first &&
                        work.session.value.history.undo == beforeMask.second.history.undo &&
                        work.session.value.history.redo.lastOrNull()?.document == disabledState.first
                }
                val restored = rule.runOnIdle { work.document.value to work.session.value }
                assertEquals(imported.second.history.undo.size, restored.second.history.undo.size)
                assertEquals(beforeMask.second.history.undo, restored.second.history.undo)
                assertEquals(1, restored.second.history.redo.size)
                assertEquals(disabledState.first, restored.second.history.redo.single().document)
                assertEquals(beforeMask.second.selectedLayer, restored.second.selectedLayer)
                assertClipping(restored.first, 96)
            }
            val oraError = assertThrows(ProOraRejected::class.java) {
                ProOraInterop.prepareExport(context, imported.first, "Unsupported ORA clipping")
            }
            assertTrue(oraError.message.orEmpty().contains("clipping"))
            if (clippedOpacity != 255) {
                val layers = imported.first.layers
                val partialBase = imported.first.copy(layers = listOf(layers.first().copy(opacity = .5f), layers.last()))
                val baseError = assertThrows(ProPsdRejected::class.java) {
                    ProPsdNativeBridge.prepareExport(context, partialBase, "Unsupported base opacity")
                }
                assertTrue(baseError.message.orEmpty().contains("Red base needs full opacity as a raster clipping base"))
            }

            rule.openProTool("Layers")
            rule.onNodeWithTag("pro-group-${group.id}").performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performTouchInput { click(center) }
            rule.onNodeWithTag("pro-group-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.5f)) }
            rule.waitUntil(18_000) {
                folder(work.document.value).opacity == .5f &&
                    work.session.value.history.undo.size == imported.second.history.undo.size + 1
            }
            val edited = rule.runOnIdle { work.document.value to work.session.value }
            editedDocument = edited.first
            assertEquals(imported.first, edited.second.history.undo.last().document)
            assertEquals(group.children, folder(edited.first).children)
            assertEquals(imported.first.layers, edited.first.layers)
            assertClipping(edited.first, 128)

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef?.name == named }
            val saved = requireNotNull(ProStore.loadNamed(context, named))
            assertEquals(edited.first, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(named, scroll = true)
            rule.waitUntil(18_000) {
                work.document.value == edited.first && work.session.value.saveTarget.savedRef == saved.project
            }
            assertClipping(work.document.value, 128)

            option("Export PSD…")
            waitText("Export PSD")
            assertArrayEquals(sentinel, bytes(destination))
            touch("Choose destination…")
            waitText("PSD document exported.", substring = true)
            val transferred = bytes(destination)
            val outputHeaders = AndroidProPsdGroupFixture.rawLayerHeaders(transferred, includeRasterSamples = true)
            assertEquals(listOf(0, 0, 1, 0), outputHeaders.map { it.clipping })
            if (baseMask) {
                assertEquals(inputHeaders[1].maskHeader, outputHeaders[1].maskHeader)
                assertEquals(inputHeaders[1].maskChannelSize, outputHeaders[1].maskChannelSize)
                assertEquals(maskSamples, outputHeaders[1].maskSamples)
                assertNull(outputHeaders[2].maskHeader)
                assertEquals(0x00ffffff, AndroidProPsdGroupFixture.rawCompositePixel(transferred, 9, 16))
                assertEquals(0x00ffffff, AndroidProPsdGroupFixture.rawCompositePixel(transferred, 20, 16))
            }
            assertEquals(listOf(255, 255, clippedOpacity, 128), outputHeaders.map { it.opacity })
            val exported = ProPsdCodec.read(ByteArrayInputStream(transferred))
            val exportedFolder = exported.roots.single() as ProPsdFolder
            assertEquals(group.id, exportedFolder.nativeId)
            assertEquals(128, exportedFolder.opacity)
            assertEquals(edited.first.layers.map { it.layerId }, exported.layers.map { it.nativeId })
            assertEquals(listOf(null, exported.layers.first().id), exported.layers.map { it.clippingBase })
            assertEquals(wireLayers.map { it.pixels }, exported.layers.map { it.pixels })
            assertEquals(Color.argb(clippedAlpha, 0, 0, 255), psdPixel(exported.layers.last().pixels, 6, 6))
            assertEquals(listOf(6, 4), exported.layers.map { it.x })
            val baseHole = AndroidProPsdGroupFixture.rawCompositePixel(transferred, 7, 16)
            assertEquals(Color.argb(0, 255, 255, 255), baseHole)
            assertEquals(baseHole, psdPixel(exported.composite, 7, 16))
            val overlap = AndroidProPsdGroupFixture.rawCompositePixel(transferred, 10, 16)
            val baseCoverage = if (baseMask) scalePsdByte(baseAlpha, 128) else baseAlpha
            val compositeAlpha = scalePsdByte(baseCoverage, 128)
            val matte = 255 - compositeAlpha
            val expectedMatte = Color.argb(compositeAlpha, matte + scalePsdByte(255 - clipCoverage, compositeAlpha), matte,
                matte + scalePsdByte(clipCoverage, compositeAlpha))
            assertEquals(overlap, psdPixel(exported.composite, 10, 16))
            assertEquals(compositeAlpha, Color.alpha(overlap))
            if (clipCoverage == 255) assertEquals(expectedMatte, overlap)
            else assertPsdColor(expectedMatte, overlap)
            assertEquals(if (baseMask) 0x00ffffff else Color.argb(compositeAlpha, 255, matte, matte),
                psdPixel(exported.composite, 20, 16))
            assertEquals(saved, ProStore.loadNamed(context, named))
            assertArrayEquals(fixture, bytes(source))
            sourceUris.forEachIndexed { index, uri -> assertArrayEquals(sourceCopies[index], bytes(uri)) }
            assertNull(journal.read(ExportWorkspace.PRO))
        } finally {
            if (mounted) {
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            val outstanding = journal.read(ExportWorkspace.PRO)
            if (outstanding != null && editedDocument != null &&
                PendingProExportRecipe.recoverProject(outstanding)?.document == editedDocument) {
                journal.discard(outstanding)
                ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
            }
            ProStore.delete(context, named)
            sourceFolders.forEach(::deleteOwnedSources)
        }
    }

    @Test
    fun actualPsdFolderMaskKeepsEditablePartialCoverageAndSeparateChildSources() =
        withOwnedPsdDocuments("folder-mask-") { seed ->
            val canvas = ProPixelSize(64, 64)
            val mask = AndroidProPsdGroupFixture.FolderMask(13, 17, 39, 46)
            val entries = listOf(
                AndroidProPsdGroupFixture.Entry(21, "</Layer group>", 3),
                AndroidProPsdGroupFixture.Entry(12, "Red child", 0, color = Color.RED, width = 64, height = 56),
                AndroidProPsdGroupFixture.Entry(13, "Blue child", 0, left = 40, color = Color.BLUE, width = 16, height = 56),
                AndroidProPsdGroupFixture.Entry(21, "Masked folder", 1, folderMask = mask)
            )
            fun fixture(folderMask: AndroidProPsdGroupFixture.FolderMask) =
                AndroidProPsdGroupFixture.bytes(entries.dropLast(1) + entries.last().copy(folderMask = folderMask),
                    canvasWidth = canvas.width, canvasHeight = canvas.height)
            val original = fixture(mask)
            val folderHeader = AndroidProPsdGroupFixture.rawLayerHeaders(original).last()
            assertEquals(1, folderHeader.sectionType)
            assertEquals(listOf(17, 13, 46, 39, 255, 0), folderHeader.maskHeader)
            assertEquals(26 * 29 + 2, folderHeader.maskChannelSize)
            assertTrue(AndroidProPsdGroupFixture.rawLayerHeaders(original).none { it.hasNativeId })
            val foreign = ProPsdCodec.read(ByteArrayInputStream(original))
            val expectedWire = ProPsdFolderMask(13, 17, 39, 46, 255, 128, true)
            assertEquals(expectedWire, (foreign.roots.single() as ProPsdFolder).userMask)
            val disabledWire = ProPsdCodec.read(ByteArrayInputStream(fixture(mask.copy(flags = 2))))
            assertEquals(expectedWire.copy(enabled = false), (disabledWire.roots.single() as ProPsdFolder).userMask)
            val lightWindow = ProPsdCodec.read(ByteArrayInputStream(fixture(mask.copy(outside = 0, sample = 255))))
            assertEquals(expectedWire.copy(outside = 0, sample = 255), (lightWindow.roots.single() as ProPsdFolder).userMask)
            fun assertRefused(candidate: AndroidProPsdGroupFixture.FolderMask, reason: String) {
                val failure = assertThrows(ProPsdRejected::class.java) {
                    ProPsdCodec.read(ByteArrayInputStream(fixture(candidate)))
                }
                assertEquals(21, failure.layerId)
                assertTrue(failure.message.orEmpty(), failure.message.orEmpty().contains(reason))
            }
            val mixed = ProPsdCodec.read(ByteArrayInputStream(fixture(mask.copy(mixed = true))))
            val mixedPlane = requireNotNull((mixed.roots.single() as ProPsdFolder).userMask?.raster)
            assertEquals(mask.sample xor 1, mixedPlane.copySamples().last().toInt() and 255)
            assertRefused(mask.copy(right = 65), "bounds")
            assertRefused(mask.copy(flags = 1), "positioning")

            val source = seed("source.psd", original)
            val sentinel = byteArrayOf(25, 41, 59)
            val destination = seed("export", sentinel)
            val work = Work(ProDocument(), ProDocument()).apply {
                importUri = source
                destinationUri = destination
            }
            val named = "PSD folder mask " + System.nanoTime().toString().takeLast(10)
            val sourceFolders = mutableSetOf<String>()
            val journal = PendingExportJournal(context.filesDir)
            var mounted = false
            var exportOwner: ProDocument? = null
            fun folder(document: ProDocument) = requireNotNull(document.layerTree).roots.single() as ProLayerNode.Group
            fun checkPixels(document: ProDocument, enabled: Boolean) {
                val rendered = ProRaster.renderOutput(context, document, canvas, preview = false)
                try {
                    val red = Color.argb(if (enabled) 128 else 255, 255, 0, 0)
                    assertEquals(red, rendered.getPixel(13, 17))
                    assertEquals(red, rendered.getPixel(38, 45))
                    assertEquals(Color.RED, rendered.getPixel(12, 17))
                    assertEquals(Color.RED, rendered.getPixel(39, 17))
                    assertEquals(Color.RED, rendered.getPixel(13, 46))
                    assertEquals(Color.BLUE, rendered.getPixel(50, 32))
                } finally {
                    rendered.recycle()
                }
            }

            try {
                assertNull(journal.read(ExportWorkspace.PRO))
                mount(work)
                mounted = true
                option("Import PSD…")
                waitText("PSD import details")
                touch("Done")
                rule.waitUntil(18_000) { work.document.value.layers.size == 2 && work.document.value.layerTree != null }
                val imported = rule.runOnIdle { work.document.value to work.session.value.history }
                val group = folder(imported.first)
                val native = requireNotNull(group.mask)
                assertEquals(group.id, native.groupId)
                assertEquals(canvas, native.artboard)
                assertEquals(127, native.density)
                assertTrue(native.enabled && native.inverted)
                assertEquals(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(13.0 / 64, 17.0 / 64, 39.0 / 64, 46.0 / 64)),
                    native.selection?.operations?.single())
                val sourceUris = imported.first.layers.map { Uri.parse(it.uri) }
                val sourceCopies = sourceUris.map {
                    assertTrue(ProOraSourceStore.requireSource(context, it))
                    sourceFolders += it.pathSegments[1]
                    bytes(it)
                }
                checkPixels(imported.first, enabled = true)
                val oraError = assertThrows(ProOraRejected::class.java) {
                    ProOraInterop.prepareExport(context, imported.first, "Unsupported ORA mask")
                }
                assertTrue(oraError.message.orEmpty().contains("group mask"))
                val painted = requireNotNull(native.append(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)),
                    .1f, 0, .6f)))
                val paintedTree = requireNotNull(requireNotNull(imported.first.layerTree).groupMask(group.id, painted))
                val unsupported = assertThrows(ProPsdRejected::class.java) {
                    ProPsdNativeBridge.prepareExport(context, imported.first.copy(layerTree = paintedTree), "Painted group")
                }
                assertTrue(unsupported.message.orEmpty().contains("Masked folder"))
                assertTrue(unsupported.message.orEmpty().contains("unpainted rectangle"))

                rule.openProTool("Layers")
                rule.onNodeWithTag("pro-group-${group.id}").performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                rule.openProTool("Mask")
                touch("Disable group mask", scroll = true)
                rule.waitUntil(18_000) { folder(work.document.value).mask?.enabled == false }
                val disabled = rule.runOnIdle { work.document.value to work.session.value.history }
                assertEquals(imported.second.undo.size + 1, disabled.second.undo.size)
                assertEquals(group.children, folder(disabled.first).children)
                assertEquals(imported.first.layers, disabled.first.layers)
                checkPixels(disabled.first, enabled = false)
                rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.document.value == imported.first }
                exportOwner = imported.first

                option("Save project")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef?.name == named }
                val saved = requireNotNull(ProStore.loadNamed(context, named))
                assertEquals(imported.first, saved.content.document)
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                touch(named, scroll = true)
                rule.waitUntil(18_000) {
                    work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
                }
                checkPixels(saved.content.document, enabled = true)

                option("Export PSD…")
                waitText("Export PSD")
                assertArrayEquals(sentinel, bytes(destination))
                touch("Choose destination…")
                waitText("PSD document exported.", substring = true)
                val transferred = bytes(destination)
                val encodedFolder = AndroidProPsdGroupFixture.rawLayerHeaders(transferred).last()
                assertEquals(folderHeader.maskHeader, encodedFolder.maskHeader)
                assertEquals(folderHeader.maskChannelSize, encodedFolder.maskChannelSize)
                val exported = ProPsdCodec.read(ByteArrayInputStream(transferred))
                val exportedFolder = exported.roots.single() as ProPsdFolder
                assertEquals(expectedWire, exportedFolder.userMask)
                assertEquals(group.id, exportedFolder.nativeId)
                assertEquals(foreign.layers.map { it.pixels }, exported.layers.map { it.pixels })
                assertEquals(Color.argb(128, 255, 127, 127), psdPixel(exported.composite, 13, 17))
                assertEquals(Color.RED, psdPixel(exported.composite, 39, 17))
                assertEquals(Color.BLUE, psdPixel(exported.composite, 50, 32))
                assertArrayEquals(original, bytes(source))
                sourceUris.forEachIndexed { index, uri -> assertArrayEquals(sourceCopies[index], bytes(uri)) }
                assertNull(journal.read(ExportWorkspace.PRO))
            } finally {
                if (mounted) {
                    rule.runOnIdle { work.mounted.value = false }
                    rule.waitForIdle()
                }
                val outstanding = journal.read(ExportWorkspace.PRO)
                if (outstanding != null && exportOwner != null &&
                    PendingProExportRecipe.recoverProject(outstanding)?.document == exportOwner) {
                    journal.discard(outstanding)
                    ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
                }
                ProStore.delete(context, named)
                sourceFolders.forEach(::deleteOwnedSources)
            }
        }

    @Test
    fun mountedPsdFolderMaskKeepsSeparateDensityAcrossNamedReopenAndExport() =
        withOwnedPsdDocuments("folder-mask-density-") { seed ->
            val canvas = ProPixelSize(64, 64)
            val uniformName = "Uniform density"
            val mixedName = "Mixed density"
            val uniformSamples = List(16 * 16) { 64 }
            val mixedSamples = List(16 * 16) { if (it % 16 < 8) 32 else 224 }
            val uniform = AndroidProPsdGroupFixture.FolderMask(
                8, 16, 24, 32, outside = 255, flags = 18, sample = 64, density = 128
            )
            val mixed = AndroidProPsdGroupFixture.FolderMask(
                40, 16, 56, 32, outside = 0, flags = 16, samples = mixedSamples, density = 128
            )
            fun wire(uniformMask: AndroidProPsdGroupFixture.FolderMask) = AndroidProPsdGroupFixture.bytes(listOf(
                AndroidProPsdGroupFixture.Entry(21, "</Layer group>", 3),
                AndroidProPsdGroupFixture.Entry(12, "Red child", 0, color = Color.RED, width = 32, height = 48),
                AndroidProPsdGroupFixture.Entry(21, uniformName, 1, folderMask = uniformMask),
                AndroidProPsdGroupFixture.Entry(22, "</Layer group>", 3),
                AndroidProPsdGroupFixture.Entry(13, "Blue child", 0, left = 32, color = Color.BLUE,
                    width = 32, height = 48),
                AndroidProPsdGroupFixture.Entry(22, mixedName, 1, folderMask = mixed)
            ), canvasWidth = canvas.width, canvasHeight = canvas.height)

            fun assertDensityRecords(psd: ByteArray, uniformFlags: Int) {
                val headers = AndroidProPsdGroupFixture.rawLayerHeaders(psd, includeFolderSamples = true)
                    .filter { it.maskHeader != null }
                assertEquals(2, headers.size)
                val uniformRecord = headers.single { it.maskHeader?.get(1) == 8 }
                val mixedRecord = headers.single { it.maskHeader?.get(1) == 40 }
                assertEquals(listOf(16, 8, 32, 24, 255, uniformFlags), uniformRecord.maskHeader)
                assertEquals(listOf(16, 40, 32, 56, 0, 16), mixedRecord.maskHeader)
                assertEquals(listOf(1, 128), uniformRecord.maskTailBytes)
                assertEquals(listOf(1, 128), mixedRecord.maskTailBytes)
                assertEquals(uniformSamples, uniformRecord.maskSamples)
                assertEquals(mixedSamples, mixedRecord.maskSamples)
            }

            val original = wire(uniform)
            assertDensityRecords(original, uniformFlags = 18)
            fun canonical(input: ByteArray) = ByteArrayOutputStream().also {
                ProPsdCodec.write(ProPsdCodec.read(ByteArrayInputStream(input)), it)
            }.toByteArray()
            val legacy = canonical(wire(uniform.copy(flags = 2, density = null)))
            assertArrayEquals(legacy, canonical(wire(uniform.copy(density = 255))))
            val legacyMask = AndroidProPsdGroupFixture.rawLayerHeaders(legacy)
                .single { it.maskHeader?.get(1) == 8 }
            assertEquals(listOf(16, 8, 32, 24, 255, 2), legacyMask.maskHeader)
            assertEquals(listOf(0, 0), legacyMask.maskTailBytes)
            val relative = assertThrows(ProPsdRejected::class.java) {
                ProPsdCodec.read(ByteArrayInputStream(wire(uniform.copy(flags = 19))))
            }
            assertEquals(21, relative.layerId)
            assertTrue(relative.message.orEmpty().contains("positioning"))
            val feather = assertThrows(ProPsdRejected::class.java) {
                ProPsdCodec.read(ByteArrayInputStream(wire(uniform.copy(parameterFlags = 3))))
            }
            assertEquals(21, feather.layerId)
            assertTrue(feather.message.orEmpty().contains("group mask parameters"))

            val source = seed("density.psd", original)
            val sentinel = byteArrayOf(37, 51, 83)
            val destination = seed("density-export", sentinel)
            val work = Work(ProDocument(), ProDocument()).apply {
                importUri = source
                destinationUri = destination
            }
            val named = "PSD mask density " + System.nanoTime().toString().takeLast(10)
            val sourceFolders = mutableSetOf<String>()
            val journal = PendingExportJournal(context.filesDir)
            var mounted = false
            var exportOwner: ProDocument? = null

            fun group(document: ProDocument, name: String) =
                requireNotNull(document.layerTree).roots.filterIsInstance<ProLayerNode.Group>().single { it.name == name }

            fun assertMask(document: ProDocument, name: String, left: Int, outside: Int, enabled: Boolean, samples: List<Int>) {
                val owner = group(document, name)
                val mask = requireNotNull(owner.mask)
                assertEquals(owner.id, mask.groupId)
                assertEquals(canvas, mask.artboard)
                assertEquals(128, mask.density)
                assertEquals(enabled, mask.enabled)
                assertFalse(mask.inverted)
                assertNull(mask.selection)
                val pixels = requireNotNull(mask.pixelBase)
                assertEquals(left to 16, pixels.left to pixels.top)
                assertEquals(ProPixelSize(16, 16), pixels.plane.size)
                assertEquals(outside, pixels.plane.outside)
                assertEquals(samples, pixels.plane.copySamples().map { it.toInt() and 255 })
            }

            fun assertPixels(document: ProDocument, uniformAlpha: Int) {
                val bitmap = ProRaster.renderOutput(context, document, canvas, preview = false)
                try {
                    assertEquals(Color.argb(uniformAlpha, 255, 0, 0), bitmap.getPixel(8, 16))
                    assertEquals(Color.RED, bitmap.getPixel(7, 16))
                    assertEquals(Color.argb(143, 0, 0, 255), bitmap.getPixel(40, 16))
                    assertEquals(Color.argb(239, 0, 0, 255), bitmap.getPixel(55, 16))
                    assertEquals(Color.argb(127, 0, 0, 255), bitmap.getPixel(39, 16))
                } finally {
                    bitmap.recycle()
                }
            }

            fun openUniformMask(document: ProDocument) {
                rule.openProTool("Layers")
                val id = group(document, uniformName).id
                rule.onNodeWithTag("pro-group-$id").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.openProTool("Mask")
            }

            fun toggleUniform(label: String, previous: ProDocument, next: ProDocument) {
                val undo = rule.runOnIdle { work.session.value.history.undo }
                touch(label, scroll = true)
                rule.waitUntil(18_000) {
                    val history = work.session.value.history
                    work.document.value == next && history.undo.dropLast(1) == undo &&
                        history.undo.lastOrNull()?.document == previous && history.redo.isEmpty()
                }
            }

            try {
                assertNull(journal.read(ExportWorkspace.PRO))
                mount(work)
                mounted = true
                option("Import PSD…")
                waitText("PSD import details")
                touch("Done")
                rule.waitUntil(18_000) { work.document.value.layers.size == 2 && work.document.value.layerTree != null }
                val imported = rule.runOnIdle { work.document.value }
                assertMask(imported, uniformName, 8, 255, false, uniformSamples)
                assertMask(imported, mixedName, 40, 0, true, mixedSamples)
                assertPixels(imported, uniformAlpha = 255)
                val children = imported.layers.map { layer ->
                    val uri = Uri.parse(layer.uri)
                    assertTrue(ProOraSourceStore.requireSource(context, uri))
                    sourceFolders += uri.pathSegments[1]
                    uri to bytes(uri)
                }

                val owner = group(imported, uniformName)
                val enabledMask = requireNotNull(owner.mask).copy(enabled = true)
                val enabledTree = requireNotNull(requireNotNull(imported.layerTree).groupMask(owner.id, enabledMask))
                val enabled = imported.copy(layerTree = enabledTree)
                openUniformMask(imported)
                toggleUniform("Enable group mask", imported, enabled)
                assertPixels(enabled, uniformAlpha = 159)
                toggleUniform("Disable group mask", enabled, imported)
                assertPixels(imported, uniformAlpha = 255)

                option("Save project")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef?.name == named }
                val saved = requireNotNull(ProStore.loadNamed(context, named))
                assertEquals(imported, saved.content.document)
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                touch(named, scroll = true)
                rule.waitUntil(18_000) {
                    work.document.value == imported && work.session.value.saveTarget.savedRef == saved.project
                }
                val reopened = rule.runOnIdle { work.document.value }
                assertMask(reopened, uniformName, 8, 255, false, uniformSamples)
                assertMask(reopened, mixedName, 40, 0, true, mixedSamples)
                assertPixels(reopened, uniformAlpha = 255)

                exportOwner = reopened
                option("Export PSD…")
                waitText("Export PSD")
                assertArrayEquals(sentinel, bytes(destination))
                touch("Choose destination…")
                waitText("PSD document exported.", substring = true)
                val exported = bytes(destination)
                assertDensityRecords(exported, uniformFlags = 18)
                assertEquals(Color.RED, AndroidProPsdGroupFixture.rawCompositePixel(exported, 8, 16))
                assertEquals(Color.argb(143, 112, 112, 255), AndroidProPsdGroupFixture.rawCompositePixel(exported, 40, 16))
                assertEquals(Color.argb(239, 16, 16, 255), AndroidProPsdGroupFixture.rawCompositePixel(exported, 55, 16))
                assertEquals(Color.argb(127, 128, 128, 255), AndroidProPsdGroupFixture.rawCompositePixel(exported, 39, 16))

                openUniformMask(reopened)
                toggleUniform("Enable group mask", reopened, enabled)
                assertPixels(enabled, uniformAlpha = 159)
                assertEquals(saved, ProStore.loadNamed(context, named))
                assertArrayEquals(original, bytes(source))
                assertArrayEquals(exported, bytes(destination))
                for ((uri, originalBytes) in children) assertArrayEquals(originalBytes, bytes(uri))
                assertNull(journal.read(ExportWorkspace.PRO))
            } finally {
                if (mounted) {
                    rule.runOnIdle { work.mounted.value = false }
                    rule.waitForIdle()
                }
                val outstanding = journal.read(ExportWorkspace.PRO)
                if (outstanding != null && exportOwner != null &&
                    PendingProExportRecipe.recoverProject(outstanding)?.document == exportOwner) {
                    journal.discard(outstanding)
                    ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
                }
                ProStore.delete(context, named)
                sourceFolders.forEach(::deleteOwnedSources)
            }
        }

    @Test
    fun mountedNonuniformPsdFolderMaskRetainsSamplesAndReexportsOwnedPaint() =
        withOwnedPsdDocuments("folder-pixel-mask-") { seed ->
            val canvas = ProPixelSize(64, 64)
            val levels = listOf(0, 64, 192, 255)
            val plane = List(40 * 40) { levels[(it % 40) / 10] }
            val mask = AndroidProPsdGroupFixture.FolderMask(12, 12, 52, 52, samples = plane)
            val original = AndroidProPsdGroupFixture.bytes(listOf(
                AndroidProPsdGroupFixture.Entry(21, "</Layer group>", 3),
                AndroidProPsdGroupFixture.Entry(12, "Red child", 0, color = Color.RED, width = 64, height = 64),
                AndroidProPsdGroupFixture.Entry(21, "Raster mask folder", 1, folderMask = mask)
            ), canvasWidth = canvas.width, canvasHeight = canvas.height)
            fun standardFolder(psd: ByteArray) = AndroidProPsdGroupFixture
                .rawLayerHeaders(psd, includeFolderSamples = true).single { it.sectionType == 1 }
            val sourceHeader = standardFolder(original)
            assertFalse(sourceHeader.hasNativeId)
            assertEquals(listOf(12, 12, 52, 52, 255, 0), sourceHeader.maskHeader)
            assertEquals(plane, sourceHeader.maskSamples)

            val source = seed("source.psd", original)
            val sentinel = byteArrayOf(43, 67, 89)
            val disabledOutput = seed("disabled", sentinel)
            val editedOutput = seed("edited", sentinel)
            val work = Work(ProDocument(), ProDocument()).apply { importUri = source }
            val named = "PSD raster group " + System.nanoTime().toString().takeLast(10)
            val journal = PendingExportJournal(context.filesDir)
            var mounted = false
            var exportOwner: ProDocument? = null
            var sourceFolder: String? = null
            fun group(document: ProDocument = work.document.value) =
                requireNotNull(document.layerTree).roots.single() as ProLayerNode.Group
            fun groupMask() = requireNotNull(group().mask)
            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performTouchInput { click(center) }
            fun dabMask(x: Int, y: Int) {
                rule.onNodeWithContentDescription("Pro editable composition", substring = false).assertIsDisplayed()
                    .performTouchInput {
                        val edge = minOf(width, height).toFloat()
                        click(center + Offset(((x + .5f) / 64 - .5f) * edge, ((y + .5f) / 64 - .5f) * edge))
                    }
            }
            fun pixels(owner: ProDocument, at27: Int, at37: Int, at17: Int) {
                val bitmap = ProRaster.renderOutput(context, owner, canvas, preview = false)
                try {
                    assertEquals(Color.RED, bitmap.getPixel(11, 31))
                    assertEquals(Color.RED, bitmap.getPixel(52, 31))
                    assertEquals(Color.RED, bitmap.getPixel(27, 52))
                    assertEquals(at17, Color.alpha(bitmap.getPixel(17, 31)))
                    assertEquals(at27, Color.alpha(bitmap.getPixel(27, 31)))
                    assertEquals(at37, Color.alpha(bitmap.getPixel(37, 31)))
                    assertEquals(Color.RED, bitmap.getPixel(47, 31))
                } finally {
                    bitmap.recycle()
                }
            }
            val keptMaskNote = "PSD keeps this group mask as a separate user mask."
            val bakedMaskNote = keptMaskNote + " Native paint, inversion and density settings are baked into its samples; " +
                "keep native work to retain those settings."
            fun reviewed(document: ProDocument, baked: Boolean) =
                ProPsdNativeBridge.prepareExport(context, document, "Group mask review").also { planned ->
                    val note = planned.review.single {
                        it.recordId == group(document).id && it.detail.startsWith(keptMaskNote)
                    }
                    assertEquals(if (baked) bakedMaskNote else keptMaskNote, note.detail)
                }
            fun reviewedFolder(document: ProDocument, baked: Boolean = true) = standardFolder(ByteArrayOutputStream().also {
                ProPsdCodec.write(reviewed(document, baked).document, it)
            }.toByteArray())
            fun export(destination: Uri, baked: Boolean = false): ByteArray {
                exportOwner = work.document.value
                rule.runOnIdle { work.destinationUri = destination }
                option("Export PSD…")
                waitText("Export PSD")
                rule.onNodeWithTag("pro-psd-review").assertExists()
                val row = group(work.document.value).name + " — " + if (baked) bakedMaskNote else keptMaskNote
                waitText(row)
                rule.onNodeWithText(row, substring = false).performScrollTo().assertIsDisplayed()
                if (!baked) rule.onNodeWithText("Native paint, inversion and density settings are baked", substring = true)
                    .assertDoesNotExist()
                assertArrayEquals(sentinel, bytes(destination))
                touch("Choose destination…")
                waitText("PSD document exported.", substring = true)
                assertNull(journal.read(ExportWorkspace.PRO))
                return bytes(destination)
            }

            try {
                assertNull(journal.read(ExportWorkspace.PRO))
                mount(work)
                mounted = true
                option("Import PSD…")
                waitText("PSD import details")
                touch("Done")
                rule.waitUntil(18_000) { work.document.value.layers.size == 1 && work.document.value.layerTree != null }
                val originalWork = rule.runOnIdle { work.document.value }
                val owner = group(originalWork)
                val native = groupMask()
                val base = requireNotNull(native.pixelBase)
                assertEquals(owner.id, native.groupId)
                assertEquals(canvas, native.artboard)
                assertEquals(12 to 12, base.left to base.top)
                assertEquals(255, base.plane.outside)
                assertEquals(plane, base.plane.copySamples().map { it.toInt() and 255 })
                assertNull(native.selection)
                assertTrue(native.enabled)
                assertFalse(native.inverted)
                assertEquals(255, native.density)
                val wire = ProStore.encode(originalWork)
                assertEquals(77, JSONObject(wire).getInt("version"))
                assertEquals(originalWork, ProStore.decode(wire))
                assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
                assertNull(ProStore.decode(JSONObject(wire).put("version", 76).toString()))
                val foreignOwner = JSONObject(wire)
                foreignOwner.getJSONArray("layerTree").getJSONObject(0).getJSONObject("mask")
                    .put("group", UUID.randomUUID().toString())
                assertNull(ProStore.decode(foreignOwner.toString()))
                val child = Uri.parse(originalWork.layers.single().uri)
                assertTrue(ProOraSourceStore.requireSource(context, child))
                sourceFolder = child.pathSegments[1]
                val childBytes = bytes(child)
                pixels(originalWork, at27 = 64, at37 = 192, at17 = 0)

                val reason = "This group mask affects pixels and cannot be kept in baseline OpenRaster."
                val oraRefusal = assertThrows(ProOraRejected::class.java) {
                    ProOraInterop.prepareExport(context, originalWork, "Active raster group")
                }
                assertEquals(owner.id, oraRefusal.recordId)
                assertEquals(reason, oraRefusal.message)
                option("Export OpenRaster…")
                waitText(reason)
                rule.onNodeWithText("Choose destination…", substring = false).assertDoesNotExist()
                rule.runOnIdle {
                    assertEquals(0, work.destinations)
                    assertEquals(originalWork, work.document.value)
                }
                assertNull(journal.read(ExportWorkspace.PRO))

                val variants = requireNotNull(originalWork.layerTree)
                for (inactive in listOf(native.copy(enabled = false), native.copy(density = 0))) {
                    val tree = requireNotNull(variants.groupMask(owner.id, inactive))
                    val accepted = ProOraInterop.prepareExport(context, originalWork.copy(layerTree = tree), "Inactive raster group")
                    assertTrue(accepted.notes.any {
                        it.recordId == owner.id && it.detail == "Inactive group mask remains in the native project."
                    })
                }
                val acceptedPsd = reviewed(originalWork, baked = false).document
                assertEquals(base.plane, (acceptedPsd.roots.single() as ProPsdFolder).userMask?.raster)

                val partialMask = requireNotNull(variants.groupMask(owner.id, native.copy(density = 128)))
                val partialDocument = originalWork.copy(layerTree = partialMask)
                val partial = ProRaster.renderOutput(context, partialDocument, canvas, preview = false)
                try {
                    assertEquals(listOf(127, 159, 223, 255), listOf(17, 27, 37, 47).map { x ->
                        Color.alpha(partial.getPixel(x, 31))
                    })
                } finally {
                    partial.recycle()
                }
                val partialFolder = reviewedFolder(partialDocument, baked = false)
                assertEquals(listOf(12, 12, 52, 52, 255, 16), partialFolder.maskHeader)
                assertEquals(listOf(1, 128), partialFolder.maskTailBytes)
                assertEquals(plane, partialFolder.maskSamples)
                val invertedMask = requireNotNull(variants.groupMask(owner.id, native.copy(inverted = true)))
                val invertedDocument = originalWork.copy(layerTree = invertedMask)
                val inverted = ProRaster.renderOutput(context, invertedDocument, canvas, preview = false)
                try {
                    assertEquals(listOf(0, 255, 191, 63, 0), listOf(11, 17, 27, 37, 47).map { x ->
                        Color.alpha(inverted.getPixel(x, 31))
                    })
                } finally {
                    inverted.recycle()
                }

                val invertedFolder = reviewedFolder(invertedDocument)
                assertEquals(listOf(0, 0, 64, 64, 255, 0), invertedFolder.maskHeader)
                val invertedSamples = requireNotNull(invertedFolder.maskSamples)
                assertEquals(listOf(0, 255, 191, 63, 0), listOf(11, 17, 27, 37, 47).map { x ->
                    invertedSamples[31 * 64 + x]
                })

                rule.openProTool("Layers")
                tag("pro-group-${owner.id}")
                rule.openProTool("Mask")
                touch("Disable group mask", scroll = true)
                rule.waitUntil(18_000) { !groupMask().enabled }
                pixels(work.document.value, at27 = 255, at37 = 255, at17 = 255)
                val disabledPsd = standardFolder(export(disabledOutput))
                assertEquals(listOf(12, 12, 52, 52, 255, 2), disabledPsd.maskHeader)
                assertEquals(plane, disabledPsd.maskSamples)
                rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.document.value == originalWork }

                rule.openProTool("Layers")
                tag("pro-group-${owner.id}")
                rule.openProTool("Mask")
                tag("pro-group-mask-paint")
                tag("pro-group-mask-paint-conceal")
                dabMask(37, 31)
                rule.waitUntil(18_000) { groupMask().coverage.strokes.singleOrNull()?.target == 0 }
                val concealed = rule.runOnIdle { work.document.value }
                pixels(concealed, at27 = 64, at37 = 0, at17 = 0)
                tag("pro-group-mask-paint-reveal")
                dabMask(27, 31)
                rule.waitUntil(18_000) { groupMask().coverage.strokes.map { it.target } == listOf(0, 255) }
                val edited = rule.runOnIdle { work.document.value }
                assertEquals(base, groupMask().pixelBase)
                assertEquals(owner.children, group(edited).children)
                assertEquals(originalWork.layers, edited.layers)
                pixels(edited, at27 = 255, at37 = 0, at17 = 0)
                tag("pro-group-mask-paint")
                rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.document.value == concealed }
                rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.document.value == edited }

                val large = ProPixelSize(1024, 1024)
                val largeTree = requireNotNull(requireNotNull(edited.layerTree).groupMask(owner.id,
                    requireNotNull(group(edited).mask).copy(artboard = large)))
                val overLimit = assertThrows(ProPsdRejected::class.java) {
                    ProPsdNativeBridge.prepareExport(context, edited.copy(canvasSize = large, layerTree = largeTree), "Large")
                }
                assertTrue(overLimit.message.orEmpty().contains("full artboard above the editable mask limit"))

                option("Save project")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef?.name == named }
                val saved = requireNotNull(ProStore.loadNamed(context, named))
                assertEquals(named, saved.project.name)
                assertEquals(edited, saved.content.document)
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                waitText(named)
                touch(named, scroll = true)
                rule.waitUntil(18_000) {
                    work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
                }
                pixels(work.document.value, at27 = 255, at37 = 0, at17 = 0)
                val exported = export(editedOutput, baked = true)
                val folder = standardFolder(exported)
                assertEquals(listOf(0, 0, 64, 64, 255, 0), folder.maskHeader)
                val samples = requireNotNull(folder.maskSamples)
                assertEquals(64 * 64, samples.size)
                assertEquals(listOf(255, 0, 255, 0, 255, 255), listOf(11, 17, 27, 37, 47, 52).map { x ->
                    samples[31 * 64 + x]
                })
                val decoded = ProPsdCodec.read(ByteArrayInputStream(exported))
                val decodedPlane = requireNotNull((decoded.roots.single() as ProPsdFolder).userMask?.raster)
                assertEquals(samples, decodedPlane.copySamples().map { it.toInt() and 255 })
                assertArrayEquals(original, bytes(source))
                assertArrayEquals(childBytes, bytes(child))
            } finally {
                if (mounted) {
                    rule.runOnIdle { work.mounted.value = false }
                    rule.waitForIdle()
                }
                val outstanding = journal.read(ExportWorkspace.PRO)
                if (outstanding != null && exportOwner != null &&
                    PendingProExportRecipe.recoverProject(outstanding)?.document == exportOwner) {
                    journal.discard(outstanding)
                    ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
                }
                ProStore.delete(context, named)
                sourceFolder?.let(::deleteOwnedSources)
            }
        }

    @Test
    fun mountedDisplayP3PsdRefusalKeepsDirtyNamedWork() =
        withOwnedPsdDocuments("display-p3-") { seed ->
            val profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
            val entries = listOf(
                AndroidProPsdGroupFixture.Entry(11, "Reference paint", 0, left = 2, color = Color.rgb(37, 109, 173)),
                AndroidProPsdGroupFixture.Entry(12, "Separate red", 0, left = 17, color = Color.argb(128, 255, 0, 0))
            )
            val psdBytes = AndroidProPsdGroupFixture.bytes(entries, resources = mapOf(ProPsdLimits.ICC_RESOURCE to profile))
            val psd = ProPsdCodec.read(ByteArrayInputStream(psdBytes))
            assertEquals(listOf(11, 12), psd.layers.map { it.id })
            assertArrayEquals(profile, psd.resources.single { it.id == ProPsdLimits.ICC_RESOURCE }.dataBytes())
            val source = seed("display-p3.psd", psdBytes)

            val bitmap = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
            val originalBytes = try {
                bitmap.eraseColor(Color.BLUE)
                ByteArrayOutputStream().apply {
                    assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, this))
                }.toByteArray()
            } finally {
                bitmap.recycle()
            }
            val original = seed("prior-photo.png", originalBytes)
            val shape = ProLayer("", name = "Prior shape", kind = ProLayerKind.SHAPE, layerId = lowerId,
                edits = EditDocument(creative = CreativeDocument(shapes = listOf(ShapeOverlay(filled = true)))))
            val photo = ProImageGeometry.recordImport(
                ProLayer(original.toString(), name = "Prior photo", layerId = upperId, scale = .375f),
                ProPixelSize(16, 16)
            )
            val clean = ProDocument(listOf(shape, photo), background = ProBackground.TRANSPARENT, canvasSize = size)
            val dirty = clean.copy(layers = listOf(shape, photo.copy(opacity = .75f)))
            val later = clean.copy(layers = listOf(shape, photo.copy(opacity = .5f)))
            val work = Work(dirty, clean)
            val name = "PSD prior " + System.nanoTime().toString().takeLast(10)
            var mounted = false
            try {
                assertTrue(ProStore.save(context, name, clean))
                val saved = requireNotNull(ProStore.loadNamed(context, name))
                assertEquals(clean, saved.content.document)
                val target = ProSaveTarget(workId = 7, name = name, savedRef = saved.project)
                val history = ProHistory(
                    undo = listOf(ProHistoryEntry(clean, resetDocument = clean, selectedLayer = 1, saveTarget = target)),
                    redo = listOf(ProHistoryEntry(later, resetDocument = clean, selectedLayer = 1, saveTarget = target))
                )
                work.session.value = work.session.value.copy(
                    selectedLayer = 1, history = history, saveTarget = target, nextWorkId = 8,
                    contentRevision = 4, sourceRevision = 2
                )
                work.importUri = source
                mount(work)
                mounted = true
                rule.waitUntil(18_000) {
                    val session = work.session.value
                    session.checkpointBinding?.matches(dirty, session) == true
                }
                val priorSession = rule.runOnIdle {
                    assertSame(dirty, work.document.value)
                    assertEquals(upperId, work.document.value.layers[work.session.value.selectedLayer].layerId)
                    assertEquals(history, work.session.value.history)
                    assertEquals(target, work.session.value.saveTarget)
                    work.session.value
                }

                option("Import PSD…")
                waitText("Unsaved Pro changes")
                assertEquals("The dirty-work prompt precedes the picker", 0, rule.runOnIdle { work.opens })
                touch("Discard")
                val refusal = "This PSD uses an embedded color profile outside the supported sRGB profiles. Current work kept."
                waitText(refusal)
                rule.onNodeWithText(refusal).assertIsDisplayed()
                rule.onNodeWithText("PSD import details").assertDoesNotExist()
                rule.onNodeWithText("Options").assertIsDisplayed().assertIsEnabled()
                rule.runOnIdle {
                    assertEquals("One standalone PSD picker opened", 1, work.opens)
                    assertEquals(0, work.destinations)
                    assertSame("The original dirty document instance must remain mounted", dirty, work.document.value)
                    assertEquals("The mounted Pro owner, history, selection and save target were kept",
                        priorSession, work.session.value)
                }
                assertEquals(saved, ProStore.loadNamed(context, name))
                assertArrayEquals(originalBytes, bytes(original))
                assertArrayEquals(psdBytes, bytes(source))
            } finally {
                if (mounted) {
                    rule.runOnIdle { work.mounted.value = false }
                    rule.waitForIdle()
                }
                ProStore.delete(context, name)
            }
        }

    @Test
    fun mountedRecognizedSrgbPsdKeepsEditableSamplesAndTagsTheNewPsd() =
        withOwnedPsdDocuments("profile-") { seed ->
            val reference = InstrumentationRegistry.getInstrumentation().context.assets
                .open("icc/sRGB2014.icc").use { it.readBytes() }
            assertEquals("384b832de3412066743b52a75ee906b6fb9fb8d9e09e936fc2c43223815c6e0a",
                NamedProjectIdentity.version(reference))
            val paint = Color.rgb(37, 109, 173)
            val upper = Color.argb(128, 255, 0, 0)
            val entries = listOf(
                AndroidProPsdGroupFixture.Entry(11, "Reference paint", 0, left = 2, color = paint),
                AndroidProPsdGroupFixture.Entry(12, "Separate red", 0, left = 17, color = upper)
            )
            val original = AndroidProPsdGroupFixture.bytes(entries, resources = mapOf(1039 to reference))
            val source = seed("reference.psd", original)
            val sentinel = byteArrayOf(19, 28, 37)
            val destination = seed("export", sentinel)
            fun refused(resources: Map<Int, ByteArray>, reason: String) {
                val raw = AndroidProPsdGroupFixture.bytes(entries, resources = resources)
                val parsed = ProPsdCodec.read(ByteArrayInputStream(raw))
                val rejected = assertThrows(ProPsdRejected::class.java) {
                    ProPsdNativeBridge.prepareImport(parsed, "Unsupported profile")
                }
                assertTrue(rejected.message.orEmpty(), reason in rejected.message.orEmpty())
            }
            refused(mapOf(1039 to reference.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }),
                "outside the supported sRGB profiles")
            refused(mapOf(1039 to PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)),
                "outside the supported sRGB profiles")
            refused(mapOf(1039 to reference, 1041 to byteArrayOf(1)), "incompatible untagged setting")

            val work = Work(ProDocument(), ProDocument())
            val journal = PendingExportJournal(context.filesDir)
            val named = "Profiled PSD " + System.nanoTime().toString().takeLast(10)
            val sourceFolders = mutableSetOf<String>()
            var imported: ProDocument? = null
            var mounted = false
            try {
                assertNull(journal.read(ExportWorkspace.PRO))
                work.importUri = source
                work.destinationUri = destination
                mount(work)
                mounted = true
                option("Import PSD…")
                waitText("PSD import details")
                waitText("The embedded sRGB profile is recognized.", substring = true)
                touch("Done")
                rule.waitUntil(18_000) { work.document.value.layers.size == 2 }
                val editable = rule.runOnIdle { work.document.value }.also { imported = it }
                assertEquals(listOf("Reference paint", "Separate red"), editable.layers.map { it.name })
                assertEquals(2, editable.layers.map { it.layerId }.toSet().size)
                val layerUris = editable.layers.map { Uri.parse(it.uri) }
                val adopted = layerUris.map { uri ->
                    assertTrue(ProOraSourceStore.requireSource(context, uri))
                    sourceFolders += uri.pathSegments[1]
                    bytes(uri)
                }
                val rendered = ProRaster.renderOutput(context, editable, size, preview = false)
                try {
                    assertEquals(paint, rendered.getPixel(5, 16))
                    assertEquals(upper, rendered.getPixel(27, 16))
                    assertEquals(Color.TRANSPARENT, rendered.getPixel(0, 0))
                } finally { rendered.recycle() }

                option("Save project")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
                rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef?.name == named }
                val saved = requireNotNull(ProStore.loadNamed(context, named))
                assertEquals(editable, saved.content.document)
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                touch(named, scroll = true)
                rule.waitUntil(18_000) {
                    work.document.value == editable && work.session.value.saveTarget.savedRef == saved.project
                }

                option("Export PSD…")
                waitText("Export PSD")
                assertArrayEquals(sentinel, bytes(destination))
                touch("Choose destination…")
                waitText("PSD document exported.", substring = true)
                val exported = ProPsdCodec.read(ByteArrayInputStream(bytes(destination)))
                val profile = exported.resources.single { it.id == 1039 }
                assertArrayEquals(PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB), profile.dataBytes())
                assertTrue(ProPsdNativeBridge.prepareImport(exported, "New tagged PSD").review.any {
                    "The embedded sRGB profile is recognized." in it.detail
                })
                assertEquals(editable.layers.map { it.layerId }, exported.layers.map { it.nativeId })
                assertEquals(listOf("Reference paint", "Separate red"), exported.layers.map { it.name })
                val exportedLower = exported.layers[0]
                val exportedUpper = exported.layers[1]
                assertEquals(paint, psdPixel(exportedLower.pixels, 5 - exportedLower.x, 16 - exportedLower.y))
                assertEquals(upper, psdPixel(exportedUpper.pixels, 27 - exportedUpper.x, 16 - exportedUpper.y))
                assertEquals(saved, ProStore.loadNamed(context, named))
                assertArrayEquals(original, bytes(source))
                layerUris.forEachIndexed { index, uri -> assertArrayEquals(adopted[index], bytes(uri)) }
                assertNull(journal.read(ExportWorkspace.PRO))
            } finally {
                if (mounted) {
                    rule.runOnIdle { work.mounted.value = false }
                    rule.waitForIdle()
                }
                val outstanding = journal.read(ExportWorkspace.PRO)
                if (outstanding != null && imported != null &&
                    PendingProExportRecipe.recoverProject(outstanding)?.document == imported) {
                    journal.discard(outstanding)
                    ProOraPreparedExport.decode(outstanding)?.stage?.let(ProOraExportTransfer(context)::discard)
                }
                ProStore.delete(context, named)
                sourceFolders.forEach(::deleteOwnedSources)
            }
        }

    private fun withOwnedPsdDocuments(prefix: String, test: ((String, ByteArray) -> Uri) -> Unit) {
        val app = context.applicationContext
        // Layered exports reserve .nativework for internal package custody.
        // Nested files under the HDR provider are ordinary resolver documents.
        val root = File(app.filesDir, "regular-hdr-v1")
        check(root.isDirectory || root.mkdirs())
        val folder = Files.createTempDirectory(root.toPath(), prefix).toFile()
        Closeable { check(folder.deleteRecursively()) { "Could not remove the owned PSD fixtures." } }.use {
            fun seed(name: String, encoded: ByteArray): Uri {
                val file = File(folder, name)
                check(file.createNewFile())
                val uri = FileProvider.getUriForFile(app, app.packageName + ".hdrmerge", file)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(encoded) }
                assertArrayEquals(encoded, bytes(uri))
                return uri
            }
            test(::seed)
        }
    }

    private fun clippedFolderEntries(
        clippedAlpha: Int = 255, clippedOpacity: Int = 255, baseAlpha: Int = 255
    ): List<AndroidProPsdGroupFixture.Entry> = listOf(
        AndroidProPsdGroupFixture.Entry(21, "</Layer group>", 3),
        AndroidProPsdGroupFixture.Entry(12, "Red base", 0, left = 6, color = Color.argb(baseAlpha, 255, 0, 0),
            blendClipsAsGroup = 1, transparentLeftColumns = 3),
        AndroidProPsdGroupFixture.Entry(13, "Blue clip", 0, left = 4,
            color = Color.argb(clippedAlpha, 0, 0, 255), opacity = clippedOpacity, clipping = 1, transparentLeftColumns = 1),
        AndroidProPsdGroupFixture.Entry(21, "Clipped folder", 1, opacity = 96)
    )

    private fun scalePsdByte(value: Int, opacity: Int): Int = (value * opacity + 127) / 255

    private fun assertPsdColor(expected: Int, actual: Int) {
        for (channel in listOf<(Int) -> Int>(Color::alpha, Color::red, Color::green, Color::blue)) {
            assertTrue("Expected PSD sample ${expected.toUInt().toString(16)}, got ${actual.toUInt().toString(16)}",
                kotlin.math.abs(channel(expected) - channel(actual)) <= 2)
        }
    }

    private fun psdPixel(pixels: ProPsdPixels, x: Int, y: Int): Int =
        IntArray(pixels.size.width).also { pixels.copyArgbRow(y, it) }[x]

    private fun mount(work: Work) {
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                ) {
                    val intent = contract.createIntent(context, input)
                    val chosen = when (contract) {
                        is ActivityResultContracts.OpenDocument -> {
                            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                            val types = requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
                            assertTrue("image/vnd.adobe.photoshop" in types)
                            assertFalse("image/openraster" in types)
                            work.opens++
                            work.importUri
                        }
                        is ActivityResultContracts.StartActivityForResult -> {
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                            assertEquals("image/vnd.adobe.photoshop", intent.type)
                            assertEquals("GZEditorPro_Pro.psd", intent.getStringExtra(Intent.EXTRA_TITLE))
                            work.destinations++
                            work.destinationUri
                        }
                        else -> error("Unexpected provider route: $contract")
                    }
                    if (chosen == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(chosen))
                }
            }
        }
        rule.setContent {
            if (work.mounted.value) key(work.generation.intValue) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(
                            document = work.document.value, onDocument = { work.document.value = it },
                            onBack = {}, onSwitch = {}, session = work.session.value,
                            onSession = { work.session.value = it }
                        )
                    }
                }
            }
        }
    }

    private val exclusionLower = Color.rgb(78, 105, 135)
    private val exclusionUpper = Color.rgb(188, 132, 60)
    // Independent per-channel Exclusion calculation: lower + upper − 2 × lower × upper / 255.
    private val exclusionOverlap = Color.rgb(151, 128, 131)

    private fun sourcePsd(exclusion: Boolean): ByteArray {
        val leafSize = ProPixelSize(16, 16)
        val bottom = if (exclusion) exclusionLower else Color.RED
        val top = if (exclusion) exclusionUpper else Color.BLUE
        val lower = ProPsdPixels.fromArgbRows(leafSize, false, {}) { _, row -> row.fill(bottom) }
        val upper = ProPsdPixels.fromArgbRows(leafSize, true, {}) { _, row -> row.fill(top) }
        val preview = ProPsdPixels.fromArgbRows(size, true, {}) { y, row ->
            for (x in row.indices) row[x] = when {
                exclusion && x in 8..15 && y in 8..15 -> exclusionOverlap
                x < 16 && y < 16 -> bottom
                exclusion && x in 8..23 && y in 8..23 -> top
                !exclusion && x >= 16 && y >= 16 -> 0x807f7fff.toInt()
                else -> 0x00ffffff
            }
        }
        val offset = if (exclusion) 8 else 16
        val document = ProPsdDocument(size, listOf(
            ProPsdLayer(151, "Lower", 0, 0, lower, nativeId = lowerId),
            ProPsdLayer(305, "Upper 🖌", offset, offset, upper, opacity = if (exclusion) 255 else 128,
                blend = if (exclusion) ProBlend.EXCLUSION else ProBlend.NORMAL,
                protection = if (exclusion) 0 else 7, nativeId = upperId)
        ), preview, selectedIds = listOf(305))
        return ByteArrayOutputStream().also { ProPsdCodec.write(document, it) }.toByteArray()
    }

    private fun assertPixels(document: ProDocument, exclusion: Boolean) {
        val bitmap = ProRaster.renderBoundSources(context, document, size.width, size.height, preview = false)
        try {
            assertEquals(if (exclusion) exclusionLower else Color.RED, bitmap.getPixel(4, 4))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(24, 4))
            if (exclusion) {
                assertPsdColor(exclusionOverlap, bitmap.getPixel(12, 12))
                assertEquals(exclusionUpper, bitmap.getPixel(20, 20))
            } else {
                val upper = bitmap.getPixel(24, 24)
                assertEquals(128, Color.alpha(upper))
                assertEquals(255, Color.blue(upper))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val item = rule.onNodeWithText(label)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String, substring: Boolean = false) {
        rule.waitUntil(18_000) { rule.onAllNodesWithText(value, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun download(owned: MutableList<Uri>, name: String, mime: String, data: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-psd-${System.nanoTime()}-$name")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun deleteOwnedSources(id: String) {
        check(UUID.fromString(id).toString() == id)
        val root = File(context.filesDir, "ora-sources-v1").canonicalFile
        val directory = File(root, id).canonicalFile
        check(directory.parentFile == root && directory.name == id)
        directory.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && file.name.endsWith(".png") &&
                NativeWorkFiles.validSha(file.name.removeSuffix(".png"))) file.delete()
        }
        directory.delete()
    }
}

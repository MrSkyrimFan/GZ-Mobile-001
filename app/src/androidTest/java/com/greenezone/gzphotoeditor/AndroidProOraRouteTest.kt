package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class AndroidProOraRouteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val size = ProPixelSize(32, 32)
    private val lowerId = "10000000-0000-4000-8000-000000000001"
    private val upperId = "10000000-0000-4000-8000-000000000002"

    private class Work(document: ProDocument, baseline: ProDocument) {
        val document = mutableStateOf(document)
        val session = mutableStateOf(ProWorkspaceSession(
            documentEstablished = document != ProDocument(), entryDocument = baseline,
            resetDocument = document.takeUnless { it == ProDocument() }
        ))
        val mounted = mutableStateOf(true)
        val route = mutableIntStateOf(0)
        var selectedImport: Uri? = null
        var selectedDestination: Uri? = null
        var onCreateDestination: (() -> Unit)? = null
        var publicationCount = 0
        var openCount = 0
        var createCount = 0
    }

    @Test
    fun realOpenRasterPickerPreservesDirtyWorkOnInvalidFileAndNamedReopenUsesPrivateLayerSources() {
        val phase = InstrumentationRegistry.getArguments().getString("oraProcessPhase")
        require(phase == null || phase == "seed" || phase == "reopen")
        if (phase == "reopen") {
            verifyFreshProcess()
            return
        }
        var preserveSeed = false
        val name = "OpenRaster " + System.nanoTime().toString().takeLast(10)
        val retainedName = "ORA retained " + name.substringAfter(' ')
        val original = ProDocument(listOf(shape(lowerId)), background = ProBackground.TRANSPARENT, canvasSize = size)
        val dirty = original.copy(layers = listOf(original.layers.single().copy(x = .625f)))
        val work = Work(dirty, original)
        val owned = mutableListOf<Uri>()
        val adoptedDirectories = mutableSetOf<String>()
        val journal = PendingExportJournal(context.filesDir)
        var ownsRetainedNamed = false
        var ownedExportId: String? = null
        try {
            val invalidSource = media(owned, "invalid.ora", byteArrayOf(1, 2, 3, 4))
            val controlledRed = if (phase == null) controlledLeaf(Color.RED) else null
            val input = externalArchive(controlledRed?.let { ProOraPngCodec.inspect(it, checkActive = {}) })
            val inputUri = media(owned, "input.ora", input)
            work.selectedImport = invalidSource
            mount(work)

            option("Import OpenRaster…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Current work kept.", substring = true)
            rule.runOnIdle {
                assertEquals(1, work.openCount)
                assertEquals(dirty, work.document.value)
                assertEquals(original, work.session.value.entryDocument)
                assertTrue(work.session.value.history.undo.isEmpty())
                work.selectedImport = inputUri
            }

            option("Import OpenRaster…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("OpenRaster opened as a new Pro document.")
            val imported = rule.runOnIdle {
                assertEquals(2, work.openCount)
                assertEquals(1, work.session.value.selectedLayer)
                assertEquals(original, work.session.value.history.undo.single().document)
                assertNull(work.session.value.saveTarget.savedRef)
                work.document.value
            }
            assertEquals(listOf(lowerId, upperId), imported.layers.map { it.layerId })
            assertEquals(listOf("Lower", "Upper"), imported.layers.map { it.name })
            assertEquals(listOf(.25f, .75f), imported.layers.map { it.x })
            val localSources = imported.layers.map { Uri.parse(it.uri) }
            localSources.forEach { uri ->
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedDirectories += uri.pathSegments[1]
            }
            assertEquals(1, adoptedDirectories.size)
            assertArrayEquals(input, read(inputUri))
            assertEquals(listOf(Color.RED, Color.BLUE, Color.TRANSPARENT), sampled(imported))

            option("Save project")
            rule.onNode(hasSetTextAction()).performTextReplacement(name)
            touch("Save")
            waitText("Editable Pro project saved", substring = true)
            val named = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(imported, named.content.document)
            if (phase == "seed") {
                val receipt = JSONObject().put("pid", android.os.Process.myPid())
                    .put("name", name).put("id", named.project.id).put("version", named.project.version)
                    .put("archive", inputUri.toString()).put("archiveSha", NativeWorkFiles.digest(input))
                    .put("sources", JSONArray(localSources.map { source ->
                        JSONObject().put("uri", source.toString()).put("sha", NativeWorkFiles.digest(read(source)))
                    }))
                val target = processReceipt()
                check(!target.exists())
                val stage = File.createTempFile("pro-ora-seed-", ".tmp", context.filesDir)
                try {
                    FileOutputStream(stage).use { out ->
                        out.write(receipt.toString().toByteArray(Charsets.UTF_8))
                        out.fd.sync()
                    }
                    Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    NativeWorkFiles.syncDirectory(context.filesDir)
                    preserveSeed = true
                } finally {
                    stage.delete()
                }
                return
            }
            val redBytes = requireNotNull(controlledRed)
            val greenBytes = controlledLeaf(Color.GREEN)
            assertEquals("Only the encoded identity and pixels change", redBytes.size, greenBytes.size)
            assertNotEquals(NativeWorkFiles.digest(redBytes), NativeWorkFiles.digest(greenBytes))
            assertPngPixel(redBytes, ProPixelSize(16, 16), Color.RED)
            assertPngPixel(greenBytes, ProPixelSize(16, 16), Color.GREEN)
            val layerSource = localSources.first()
            assertArrayEquals(redBytes, read(layerSource))
            val upperBytes = read(localSources.last())
            val vault = File(context.filesDir, "ora-sources-v1").canonicalFile
            val ownedDirectory = File(vault, adoptedDirectories.single()).canonicalFile
            check(ownedDirectory.parentFile == vault && ownedDirectory.name == adoptedDirectories.single())
            val managedLeaf = File(ownedDirectory, NativeWorkFiles.digest(redBytes) + ".png")
            check(layerSource.pathSegments == listOf("ora-sources", ownedDirectory.name, managedLeaf.name))
            check(ProOraSourceStore.requireSource(context, layerSource) && NativeWorkFiles.regular(managedLeaf))

            fun replaceManagedLeaf(bytes: ByteArray) {
                val stage = File.createTempFile("ora-fixture-", ".tmp", ownedDirectory)
                try {
                    FileOutputStream(stage).use { stream ->
                        stream.write(bytes)
                        stream.fd.sync()
                    }
                    Files.move(stage.toPath(), managedLeaf.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    assertArrayEquals("Read back through the exact managed URI", bytes, read(layerSource))
                } finally {
                    stage.delete()
                }
            }

            val retainedBytes = png(Color.YELLOW, size).copyBytes()
            val retainedUri = media(owned, "retained.png", retainedBytes, isPhoto = true)
            val retained = ProDocument(
                listOf(ProImageGeometry.recordImport(ProLayer(retainedUri.toString(), name = "Retained original",
                    layerId = "10000000-0000-4000-8000-000000000003"), size)),
                background = ProBackground.TRANSPARENT, canvasSize = size
            )
            assertTrue(ProStore.save(context, retainedName, retained))
            ownsRetainedNamed = true
            val retainedNamed = requireNotNull(ProStore.loadNamed(context, retainedName))
            val retainedTarget = ProSaveTarget(workId = 7, name = retainedName, savedRef = retainedNamed.project)
            val retainedDirty = retained.copy(layers = listOf(retained.layers.single().copy(opacity = .75f)))
            val later = retained.copy(layers = listOf(retained.layers.single().copy(opacity = .5f)))
            val retainedHistory = ProHistory(
                undo = listOf(ProHistoryEntry(retained, resetDocument = retained, selectedLayer = 0, saveTarget = retainedTarget)),
                redo = listOf(ProHistoryEntry(later, resetDocument = retained, selectedLayer = 0, saveTarget = retainedTarget))
            )
            val sentinel = byteArrayOf(5, 8, 13)
            val destination = media(owned, "recovered.ora", sentinel)
            assertNull(journal.read(ExportWorkspace.PRO))
            val (activeSession, activePublications) = rule.runOnIdle {
                work.selectedDestination = destination
                work.onCreateDestination = {
                    val request = requireNotNull(journal.read(ExportWorkspace.PRO))
                    assertEquals(ProOraPreparedExport.MIME, request.mime)
                    ownedExportId = request.id
                }
                work.session.value to work.publicationCount
            }
            assertEquals(named.project, activeSession.saveTarget.savedRef)

            val publicationCount = try {
                replaceManagedLeaf(greenBytes)
                option("Export OpenRaster…")
                val exportRefusal = "The original photo for Lower could not be verified."
                waitText(exportRefusal)
                rule.onNodeWithText(exportRefusal, substring = false).assertIsDisplayed()
                rule.onNode(hasText("Export OpenRaster", substring = false) and hasAnyAncestor(isDialog()))
                    .assertDoesNotExist()
                rule.onNode(hasText("Choose destination…", substring = false) and hasAnyAncestor(isDialog()))
                    .assertDoesNotExist()
                rule.runOnIdle {
                    assertEquals("A refused export launches no destination", 0, work.createCount)
                    assertEquals("A refused export publishes no working document", activePublications, work.publicationCount)
                    assertEquals(imported, work.document.value)
                    assertEquals(activeSession, work.session.value)
                }
                assertNull(ownedExportId)
                assertNull(journal.read(ExportWorkspace.PRO))
                assertArrayEquals(sentinel, read(destination))
                assertArrayEquals(greenBytes, read(layerSource))
                assertArrayEquals(upperBytes, read(localSources.last()))
                assertArrayEquals(input, read(inputUri))

                rule.runOnIdle {
                    work.document.value = retainedDirty
                    work.session.value = ProWorkspaceSession(documentEstablished = true, selectedLayer = 0,
                        history = retainedHistory, resetDocument = retained, entryDocument = retained,
                        saveTarget = retainedTarget, nextWorkId = 8, contentRevision = 4, sourceRevision = 2)
                    work.route.intValue++
                }
                waitText("Options")
                val (protected, beforeNamedOpen) = rule.runOnIdle { work.session.value to work.publicationCount }
                assertEquals(retainedHistory, protected.history)
                assertEquals(retainedTarget, protected.saveTarget)
                assertEquals(retainedDirty, rule.runOnIdle { work.document.value })

                option("Open project…")
                touch(name, scroll = true)
                waitText("Unsaved Pro changes")
                touch("Discard")
                val refusal = hasText("Current work kept.", substring = true) and hasAnyAncestor(isDialog())
                rule.waitUntil(18_000) {
                    rule.onAllNodes(refusal).fetchSemanticsNodes().size == 1
                }
                rule.onNode(refusal).assertIsDisplayed()
                rule.runOnIdle {
                    assertEquals("A refused named Open must not publish a document", beforeNamedOpen, work.publicationCount)
                    assertEquals("Changed bytes at the same URI must not become the current work", retainedDirty, work.document.value)
                    assertEquals("Owner, Reset, selection, revisions and both history sides stay intact", protected, work.session.value)
                    assertEquals(0, work.createCount)
                }
                assertEquals(retainedNamed, ProStore.loadNamed(context, retainedName))
                assertArrayEquals(retainedBytes, read(retainedUri))
                assertArrayEquals(greenBytes, read(layerSource))
                assertArrayEquals(upperBytes, read(localSources.last()))
                assertArrayEquals(input, read(inputUri))
                beforeNamedOpen
            } finally {
                replaceManagedLeaf(redBytes)
            }

            assertEquals(named, ProStore.loadNamed(context, name))
            touch(name, scroll = true)
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Pro project opened")
            val reopened = rule.runOnIdle {
                assertEquals("The restored source admits one named publication", publicationCount + 1, work.publicationCount)
                assertEquals(named.project, work.session.value.saveTarget.savedRef)
                work.document.value
            }
            assertEquals(imported, reopened)
            assertEquals(listOf(Color.RED, Color.BLUE, Color.TRANSPARENT), sampled(reopened))

            rule.selectProLayer("Lower")
            rule.openProTool("Blend")
            val beforeEdit = rule.runOnIdle { work.session.value }
            rule.onNodeWithTag("pro-layer-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { apply -> assertTrue(apply(.5f)) }
            val edited = reopened.copy(layers = listOf(reopened.layers.first().copy(opacity = .5f), reopened.layers.last()))
            rule.waitUntil(18_000) {
                work.document.value == edited && work.session.value.history.undo.size == beforeEdit.history.undo.size + 1
            }
            rule.runOnIdle {
                assertEquals(reopened, work.session.value.history.undo.last().document)
                assertTrue(work.session.value.history.redo.isEmpty())
                assertEquals(beforeEdit.contentRevision + 1, work.session.value.contentRevision)
                assertEquals(beforeEdit.sourceRevision, work.session.value.sourceRevision)
                assertEquals(named.project, work.session.value.saveTarget.savedRef)
            }

            assertNull(journal.read(ExportWorkspace.PRO))
            option("Export OpenRaster…")
            waitText("Export OpenRaster")
            assertArrayEquals(sentinel, read(destination))
            touch("Choose destination…")
            waitText("OpenRaster archive exported.", substring = true)
            rule.waitUntil(18_000) { journal.read(ExportWorkspace.PRO) == null }
            assertNotNull("The accepted destination came from the fixture-owned staged request", ownedExportId)
            val exported = ProOraArchive.read(ByteArrayInputStream(read(destination)))
            assertEquals(size, exported.size)
            val leaves = exported.roots.map { it as ProOraNode.Layer }
            assertEquals(listOf(lowerId, upperId), leaves.map { it.id })
            assertEquals(listOf(.5f, 1f), leaves.map { it.opacity })
            assertPngPixel(exported.images.getValue(leaves.first().source).copyBytes(),
                ProPixelSize(16, 16), Color.RED)
            assertPngPixel(exported.images.getValue(leaves.last().source).copyBytes(),
                ProPixelSize(16, 16), Color.BLUE)
            assertPngPixel(exported.merged.copyBytes(), size, Color.argb(128, 255, 0, 0), x = 4, y = 4)
            assertPngPixel(exported.merged.copyBytes(), size, Color.BLUE, x = 26, y = 26)
            assertPngPixel(exported.merged.copyBytes(), size, Color.TRANSPARENT, x = 26, y = 4)
            rule.runOnIdle {
                assertEquals(1, work.createCount)
                assertEquals(edited, work.document.value)
                assertEquals(named.project, work.session.value.saveTarget.savedRef)
            }
            assertEquals(named, ProStore.loadNamed(context, name))
            assertEquals(retainedNamed, ProStore.loadNamed(context, retainedName))
            assertArrayEquals(redBytes, read(layerSource))
            assertArrayEquals(upperBytes, read(localSources.last()))
            assertArrayEquals(retainedBytes, read(retainedUri))
            assertArrayEquals(input, read(inputUri))
        } finally {
            unmount(work)
            if (preserveSeed) {
                // Keep only the verified import archive for the external stopped-host phase.
                owned.firstOrNull()?.let { resolver.delete(it, null, null) }
            } else {
                ProStore.delete(context, name)
                if (ownsRetainedNamed) ProStore.delete(context, retainedName)
                journal.read(ExportWorkspace.PRO)?.takeIf { it.id == ownedExportId }?.let { pending ->
                    if (journal.discard(pending)) {
                        ProOraPreparedExport.decode(pending)?.stage?.let(ProOraExportTransfer(context)::discard)
                    }
                }
                adoptedDirectories.forEach(::deleteFixtureSources)
                owned.forEach { resolver.delete(it, null, null) }
            }
        }
    }

    private fun verifyFreshProcess() {
        val record = processReceipt()
        require(record.length() in 1..4096)
        val receipt = JSONObject(record.readText(Charsets.UTF_8))
        assertNotEquals(receipt.getInt("pid"), android.os.Process.myPid())
        val name = receipt.getString("name").also { require(it.matches(Regex("OpenRaster [0-9]{1,10}"))) }
        val archive = Uri.parse(receipt.getString("archive"))
        val rows = receipt.getJSONArray("sources")
        require(rows.length() == 2)
        val sources = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            Uri.parse(row.getString("uri")) to row.getString("sha")
        }
        val work = Work(ProDocument(), ProDocument())
        var ownsFixtures = false
        try {
            assertEquals(receipt.getString("archiveSha"), NativeWorkFiles.digest(read(archive)))
            sources.forEach { (uri, sha) ->
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                assertEquals(sha, NativeWorkFiles.digest(read(uri)))
            }
            val named = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(receipt.getString("id"), named.project.id)
            assertEquals(receipt.getString("version"), named.project.version)
            assertEquals(sources.map { it.first.toString() }, named.content.document.layers.map { it.uri })
            ownsFixtures = true
            mount(work)
            option("Open project…")
            touch(name, scroll = true)
            waitText("Pro project opened")
            val reopened = rule.runOnIdle { work.document.value }
            assertEquals(named.content.document, reopened)
            assertEquals(listOf(lowerId, upperId), reopened.layers.map { it.layerId })
            assertEquals(listOf(Color.RED, Color.BLUE, Color.TRANSPARENT), sampled(reopened))
        } finally {
            if (ownsFixtures) {
                unmount(work)
                ProStore.delete(context, name)
                sources.map { it.first.pathSegments[1] }.toSet().forEach(::deleteFixtureSources)
                resolver.delete(archive, null, null)
                record.delete()
            }
        }
    }

    private fun processReceipt() = File(context.filesDir, "pro-ora-process-fixture.json")

    private fun deleteFixtureSources(id: String) {
        require(UUID.fromString(id).toString() == id)
        val root = File(context.filesDir, "ora-sources-v1").canonicalFile
        val directory = File(root, id).canonicalFile
        check(directory.parentFile == root && directory.name == id)
        directory.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && file.name.endsWith(".png") &&
                NativeWorkFiles.validSha(file.name.removeSuffix(".png"))) file.delete()
        }
        directory.delete()
    }

    @Test
    fun realCreateDocumentRetriesTheSameArchiveAfterAnOriginalTargetIsRejected() {
        val owned = mutableListOf<Uri>()
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-ora-transfer-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val journal = PendingExportJournal(storage.filesDir)
        val transfer = ProOraExportTransfer(storage)
        var keptStage: ProOraExportStage? = null
        var mounted: Work? = null
        try {
            val originalSource = png(Color.RED, size).copyBytes()
            val source = media(owned, "source.png", originalSource, isPhoto = true)
            val target = media(owned, "target.ora", byteArrayOf(5, 8, 13))
            val photo = ProImageGeometry.recordImport(ProLayer(source.toString(), name = "Original", layerId = lowerId), size)
            val document = ProDocument(listOf(photo, shape(upperId)), background = ProBackground.TRANSPARENT, canvasSize = size)
            val work = Work(document, document)
            mounted = work
            work.selectedDestination = source
            assertNull(journal.read(ExportWorkspace.PRO))
            mount(work, storage)

            option("Export OpenRaster…")
            waitText("Export OpenRaster")
            waitText("geometry is represented as a separate raster layer", substring = true)
            touch("Choose destination…")
            waitText("Resume export")
            waitText("Export cannot overwrite an original image.", substring = true)
            val failed = requireNotNull(journal.read(ExportWorkspace.PRO))
            assertEquals(PendingExportPhase.RETRY, failed.phase)
            val pending = requireNotNull(ProOraPreparedExport.decode(failed))
            keptStage = pending.stage
            val staged = transfer.verify(pending.stage).readBytes()
            assertEquals(document, PendingProExportRecipe.recoverProject(failed)?.document)
            assertArrayEquals(originalSource, read(source))
            assertArrayEquals(byteArrayOf(5, 8, 13), read(target))

            rule.runOnIdle { work.selectedDestination = target }
            touch("Retry export")
            waitText("OpenRaster archive exported.", substring = true)
            assertNull(journal.read(ExportWorkspace.PRO))
            assertArrayEquals(staged, read(target))
            assertArrayEquals(originalSource, read(source))
            ZipInputStream(ByteArrayInputStream(read(target))).use { zip ->
                val mime = zip.nextEntry
                assertEquals("mimetype", mime.name)
                assertEquals("image/openraster", String(zip.readBytes(), Charsets.US_ASCII))
            }
            val archive = ProOraArchive.read(ByteArrayInputStream(read(target)))
            assertEquals(listOf(lowerId, upperId), archive.roots.map { it.id })
            assertEquals(size, archive.merged.size)
            assertEquals(2, rule.runOnIdle { work.createCount })
            assertEquals(document, rule.runOnIdle { work.document.value })
            assertTrue(runCatching { transfer.verify(pending.stage) }.isFailure)
        } finally {
            mounted?.let(::unmount)
            journal.read(ExportWorkspace.PRO)?.takeIf { it.mime == ProOraPreparedExport.MIME }?.let { pending ->
                ProOraPreparedExport.decode(pending)?.stage?.let(transfer::discard)
                journal.discard(pending)
            }
            keptStage?.let(transfer::discard)
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun mount(work: Work, environment: Context = context) {
        val owner = picker(work)
        rule.setContent {
            if (work.mounted.value) key(work.route.intValue) {
                CompositionLocalProvider(LocalContext provides environment, LocalActivityResultRegistryOwner provides owner) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(
                            document = work.document.value, onDocument = {
                                work.publicationCount++
                                work.document.value = it
                            },
                            onBack = {}, onSwitch = {}, session = work.session.value,
                            onSession = { work.session.value = it }
                        )
                    }
                }
            }
        }
    }

    private fun unmount(work: Work) {
        rule.runOnIdle { work.mounted.value = false }
        rule.waitForIdle()
    }

    private fun picker(work: Work): ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val intent = contract.createIntent(context, input)
                val result = when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                        assertTrue(requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)).contains("image/openraster"))
                        work.openCount++
                        work.selectedImport
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/openraster", intent.type)
                        assertEquals("GZEditorPro_Pro.ora", intent.getStringExtra(Intent.EXTRA_TITLE))
                        work.onCreateDestination?.invoke()
                        work.createCount++
                        work.selectedDestination
                    }
                    else -> error("Unexpected document route: $contract")
                }
                if (result == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(result))
            }
        }
    }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String, substring: Boolean = false) {
        rule.waitUntil(18_000) {
            rule.onAllNodesWithText(value, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun shape(id: String) = ProLayer("", name = "Figure", layerId = id, kind = ProLayerKind.SHAPE,
        edits = EditDocument(creative = CreativeDocument(shapes = listOf(
            ShapeOverlay(filled = true, color = Color.BLUE, width = .25f, height = .25f)
        ))))

    private fun externalArchive(lowerOverride: ProOraPng? = null): ByteArray {
        val half = ProPixelSize(16, 16)
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        val merged = try {
            val canvas = Canvas(bitmap)
            val brush = Paint()
            brush.color = Color.RED
            canvas.drawRect(0f, 0f, 16f, 16f, brush)
            brush.color = Color.BLUE
            canvas.drawRect(16f, 16f, 32f, 32f, brush)
            ProOraPngCodec.encode(bitmap) {}
        } finally { bitmap.recycle() }
        val source = ProOraPackage(
            "Reusable layers", size,
            listOf(ProOraNode.Layer(lowerId, "Lower", "data/lower.png"),
                ProOraNode.Layer(upperId, "Upper", "data/upper.png", x = 16, y = 16, selected = true)),
            linkedMapOf("data/lower.png" to (lowerOverride ?: png(Color.RED, half)),
                "data/upper.png" to png(Color.BLUE, half)),
            merged, merged
        )
        return ByteArrayOutputStream().also { ProOraArchive.write(source, it) }.toByteArray()
    }

    /** Equal-length, valid RGB PNGs with independently chosen samples and uncompressed IDAT. */
    private fun controlledLeaf(color: Int): ByteArray {
        val width = 16
        val height = 16
        val scanline = ByteArray(1 + width * 3)
        for (x in 0 until width) {
            scanline[1 + x * 3] = Color.red(color).toByte()
            scanline[2 + x * 3] = Color.green(color).toByte()
            scanline[3 + x * 3] = Color.blue(color).toByte()
        }
        val compressed = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.NO_COMPRESSION)
        try {
            DeflaterOutputStream(compressed, deflater).use { output ->
                repeat(height) { output.write(scanline) }
            }
        } finally { deflater.end() }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { stream ->
            fun chunk(type: String, payload: ByteArray) {
                val name = type.toByteArray(Charsets.US_ASCII)
                val crc = CRC32().apply { update(name); update(payload) }
                stream.writeInt(payload.size)
                stream.write(name)
                stream.write(payload)
                stream.writeInt(crc.value.toInt())
            }
            stream.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use {
                it.writeInt(width)
                it.writeInt(height)
                it.write(byteArrayOf(8, 2, 0, 0, 0))
            }
            chunk("IHDR", header.toByteArray())
            chunk("IDAT", compressed.toByteArray())
            chunk("IEND", byteArrayOf())
        }
        return bytes.toByteArray()
    }

    private fun assertPngPixel(bytes: ByteArray, expected: ProPixelSize, pixel: Int, x: Int = 4, y: Int = 4) {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(expected.width, bitmap.width)
            assertEquals(expected.height, bitmap.height)
            assertEquals("Decoded pixel ($x, $y)", pixel, bitmap.getPixel(x, y))
        } finally {
            bitmap.recycle()
        }
    }

    private fun png(color: Int, size: ProPixelSize): ProOraPng {
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            return ProOraPngCodec.encode(bitmap) {}
        } finally { bitmap.recycle() }
    }

    private fun sampled(document: ProDocument): List<Int> {
        val bitmap = ProRaster.renderBoundSources(context, document, size.width, size.height, preview = false)
        try {
            return listOf(bitmap.getPixel(4, 4), bitmap.getPixel(26, 26), bitmap.getPixel(26, 4))
        } finally { bitmap.recycle() }
    }

    private fun media(owned: MutableList<Uri>, name: String, bytes: ByteArray, isPhoto: Boolean = false): Uri {
        val collection = if (isPhoto) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-ora-${System.nanoTime()}-$name")
            put(MediaStore.MediaColumns.MIME_TYPE, if (isPhoto) "image/png" else "application/octet-stream")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun read(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
}

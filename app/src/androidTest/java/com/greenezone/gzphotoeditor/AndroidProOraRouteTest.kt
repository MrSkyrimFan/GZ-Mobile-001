package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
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
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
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
        val original = ProDocument(listOf(shape(lowerId)), background = ProBackground.TRANSPARENT, canvasSize = size)
        val dirty = original.copy(layers = listOf(original.layers.single().copy(x = .625f)))
        val work = Work(dirty, original)
        val owned = mutableListOf<Uri>()
        val adoptedDirectories = mutableSetOf<String>()
        try {
            val invalidSource = media(owned, "invalid.ora", byteArrayOf(1, 2, 3, 4))
            val input = externalArchive()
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
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.route.intValue++
            }
            option("Open project…")
            touch(name, scroll = true)
            waitText("Pro project opened")
            val reopened = rule.runOnIdle { work.document.value }
            assertEquals(imported, reopened)
            assertEquals(listOf(Color.RED, Color.BLUE, Color.TRANSPARENT), sampled(reopened))
            assertArrayEquals(input, read(inputUri))
        } finally {
            unmount(work)
            if (preserveSeed) {
                // Keep only the verified import archive for the external stopped-host phase.
                owned.firstOrNull()?.let { resolver.delete(it, null, null) }
            } else {
                ProStore.delete(context, name)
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
                            document = work.document.value, onDocument = { work.document.value = it },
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

    private fun externalArchive(): ByteArray {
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
            linkedMapOf("data/lower.png" to png(Color.RED, half), "data/upper.png" to png(Color.BLUE, half)),
            merged, merged
        )
        return ByteArrayOutputStream().also { ProOraArchive.write(source, it) }.toByteArray()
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

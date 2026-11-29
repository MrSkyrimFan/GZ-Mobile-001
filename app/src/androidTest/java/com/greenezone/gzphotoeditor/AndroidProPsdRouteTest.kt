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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import java.io.File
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
        var importUri: Uri? = null
        var destinationUri: Uri? = null
        var opens = 0
        var destinations = 0
    }

    @Test
    fun psdPickerKeepsDirtyWorkAndNamedLayersAndRetriesTheSameVerifiedProviderExport() {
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
            val source = sourcePsd()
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
            assertEquals(listOf(.25f, .75f), imported.layers.map { it.x })
            assertFalse(requireNotNull(imported.layerTree).canEdit(upperId))
            assertPixels(imported)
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
            assertEquals(7, exported.layers.last().protection)
            assertEquals(upperId, exported.layers.single { it.id in exported.selectedIds }.nativeId)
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
            if (work.mounted.value) {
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

    private fun sourcePsd(): ByteArray {
        val leafSize = ProPixelSize(16, 16)
        val red = ProPsdPixels.fromArgbRows(leafSize, false, {}) { _, row -> row.fill(Color.RED) }
        val blue = ProPsdPixels.fromArgbRows(leafSize, true, {}) { _, row -> row.fill(Color.BLUE) }
        val preview = ProPsdPixels.fromArgbRows(size, true, {}) { y, row ->
            for (x in row.indices) row[x] = when {
                x < 16 && y < 16 -> Color.RED
                x >= 16 && y >= 16 -> 0x807f7fff.toInt()
                else -> 0x00ffffff
            }
        }
        val document = ProPsdDocument(size, listOf(
            ProPsdLayer(151, "Lower", 0, 0, red, nativeId = lowerId),
            ProPsdLayer(305, "Upper 🖌", 16, 16, blue, opacity = 128, protection = 7, nativeId = upperId)
        ), preview, selectedIds = listOf(305))
        return ByteArrayOutputStream().also { ProPsdCodec.write(document, it) }.toByteArray()
    }

    private fun assertPixels(document: ProDocument) {
        val bitmap = ProRaster.renderBoundSources(context, document, size.width, size.height, preview = false)
        try {
            assertEquals(Color.RED, bitmap.getPixel(4, 4))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(24, 4))
            val upper = bitmap.getPixel(24, 24)
            assertEquals(128, Color.alpha(upper))
            assertEquals(255, Color.blue(upper))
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

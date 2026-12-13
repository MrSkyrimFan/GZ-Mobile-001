package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.BrushPoint
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHitMath
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ProImportedGeometryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = context.contentResolver
    @Volatile private lateinit var current: ProDocument
    @Volatile private lateinit var importSession: ProWorkspaceSession

    private fun createPhoto(width: Int, height: Int, color: Int, rotate: Boolean = false): Uri {
        val kind = if (rotate) "jpeg" else "png"
        val temporary = File.createTempFile("gz-pro-frame-", ".$kind", context.cacheDir)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            temporary.outputStream().use {
                val format = if (rotate) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
                assertTrue(bitmap.compress(format, 95, it))
            }
            if (rotate) {
                ExifInterface(temporary.path).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                    saveAttributes()
                }
            }
            val photo = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, temporary.name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/$kind")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
            try {
                requireNotNull(resolver.openOutputStream(photo, "wt")).use { output ->
                    temporary.inputStream().use { it.copyTo(output) }
                }
                resolver.update(photo, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null)
                return photo
            } catch (failed: Throwable) {
                resolver.delete(photo, null, null)
                throw failed
            }
        } finally {
            bitmap.recycle()
            temporary.delete()
        }
    }

    private fun picker(added: Uri, replaced: Uri): ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val uri = when (contract) {
                    is ActivityResultContracts.PickMultipleVisualMedia -> added
                    is ActivityResultContracts.PickVisualMedia -> replaced
                    else -> error("Unexpected photo picker: $contract")
                }
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }

    @Test fun partialImportAtElevenLayersReportsOneAcceptedPhoto() =
        verifyPartialPhotoImport(11, "Added 1 photo · skipped 2 photos (12 layers maximum).")

    @Test fun partialImportAtTenLayersReportsTwoAcceptedPhotos() =
        verifyPartialPhotoImport(10, "Added 2 photos · skipped 1 photo (12 layers maximum).")

    private fun verifyPartialPhotoImport(existingCount: Int, expectedNotice: String) {
        val ownedPhotos = mutableListOf<Uri>()
        var bodyFailure: Throwable? = null
        try {
            fun photo(width: Int, height: Int, color: Int) =
                createPhoto(width, height, color).also(ownedPhotos::add)
            val backing = photo(32, 32, Color.WHITE)
            val first = photo(160, 80, Color.RED)
            val second = photo(80, 160, Color.BLUE)
            val skipped = photo(48, 48, Color.GREEN)
            val chosen = listOf(first, second, skipped)
            val originalBytes = ownedPhotos.associateWith { uri ->
                requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            }
            val initial = ProDocument(List(existingCount) { index ->
                ProLayer(backing.toString(), name = "Existing " + (index + 1),
                    layerId = java.util.UUID.randomUUID().toString())
            })
            assertTrue("The retained legacy photo layers must be a valid import destination", ProMath.valid(initial))
            val startingSession = ProWorkspaceSession(entryDocument = initial, resetDocument = initial)
            current = initial
            importSession = startingSession
            var launches = 0
            val registry = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?
                    ) {
                        check(contract is ActivityResultContracts.PickMultipleVisualMedia)
                        launches++
                        val selected = android.content.ClipData.newRawUri("Selected photos", chosen.first()).apply {
                            chosen.drop(1).forEach { addItem(android.content.ClipData.Item(it)) }
                        }
                        dispatchResult(requestCode, Activity.RESULT_OK,
                            Intent().apply { clipData = selected; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) })
                    }
                }
            }
            rule.setContent {
                var document by remember { mutableStateOf(initial) }
                var session by remember { mutableStateOf(startingSession) }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                    MaterialTheme {
                        ProWorkspaceScreenContent(
                            document = document,
                            onDocument = { current = it; document = it },
                            onBack = {},
                            onSwitch = {},
                            session = session,
                            onSession = { session = it; importSession = it }
                        )
                    }
                }
            }
            rule.waitForIdle()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodes(hasText("+ Add layer", substring = false) and hasClickAction() and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodes(hasTestTag("workspace-tools") and isEnabled()).fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodesWithText("Opening images…", substring = false).fetchSemanticsNodes().isEmpty()
            }
            val before = rule.runOnIdle {
                assertEquals(initial, current)
                assertTrue(importSession.history.undo.isEmpty())
                assertTrue(importSession.history.redo.isEmpty())
                importSession
            }
            val addLayer = rule.onNodeWithText("+ Add layer", substring = false)
            if (!addLayer.isDisplayed()) addLayer.performScrollTo()
            addLayer.assertIsDisplayed().assertIsEnabled().performClick()
            rule.onNodeWithText("Add Photo", substring = false).assertIsDisplayed().assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                current.layers.size == ProMath.MAX_LAYERS &&
                    rule.onAllNodesWithText(expectedNotice, substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText(expectedNotice, substring = false).assertIsDisplayed()
            val imported = rule.runOnIdle {
                assertEquals(1, launches)
                assertEquals(before.ownerId, importSession.ownerId)
                assertEquals(before.saveTarget, importSession.saveTarget)
                assertEquals(1, importSession.history.undo.size)
                assertEquals(initial, importSession.history.undo.single().document)
                assertTrue(importSession.history.redo.isEmpty())
                assertEquals(ProMath.MAX_LAYERS - 1, importSession.selectedLayer)
                current
            }
            val accepted = imported.layers.drop(existingCount)
            assertEquals(ProMath.MAX_LAYERS - existingCount, accepted.size)
            assertEquals(initial.layers, imported.layers.take(existingCount))
            assertEquals(chosen.take(accepted.size).map(Uri::toString), accepted.map { it.uri })
            assertEquals(ProMath.MAX_LAYERS, imported.layers.map { requireNotNull(it.layerId) }.toSet().size)
            assertTrue(accepted.all { it.layerId !in initial.layers.map { layer -> layer.layerId } })
            assertTrue(accepted.all { it.sourcePlacement != null })
            assertEquals(2f, accepted.first().aspect, .0001f)
            if (accepted.size == 2) assertEquals(.5f, accepted[1].aspect, .0001f)

            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { current == initial && importSession.history.undo.isEmpty() }
            rule.runOnIdle {
                assertEquals(before.ownerId, importSession.ownerId)
                assertEquals(before.saveTarget, importSession.saveTarget)
                assertEquals(1, importSession.history.redo.size)
                assertEquals(initial.layers, current.layers)
            }
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsNotEnabled()
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { current == imported && importSession.history.undo.size == 1 }
            rule.runOnIdle {
                assertEquals(before.ownerId, importSession.ownerId)
                assertEquals(before.saveTarget, importSession.saveTarget)
                assertEquals(imported.layers.map { it.layerId }, current.layers.map { it.layerId })
                assertTrue(importSession.history.redo.isEmpty())
            }
            originalBytes.forEach { (uri, bytes) ->
                assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
        } catch (failure: Throwable) {
            bodyFailure = failure
            throw failure
        } finally {
            try {
                rule.runOnUiThread {
                    rule.activityRule.scenario.onActivity { activity ->
                        activity.setContentView(android.widget.FrameLayout(activity))
                    }
                }
                ownedPhotos.forEach { resolver.delete(it, null, null) }
            } catch (cleanupFailure: Throwable) {
                val primary = bodyFailure ?: throw cleanupFailure
                primary.addSuppressed(cleanupFailure)
            }
        }
    }

    @Test fun discardCannotReplaceADifferentEqualLegacyImage() {
        val source = createPhoto(64, 64, Color.GREEN)
        val replacement = createPhoto(64, 64, Color.BLUE)
        try {
            val image = ProLayer(source.toString(), name = "Repeated image")
            val clean = ProDocument(listOf(image))
            val initial = clean.copy(layers = listOf(image, image.copy()))
            current = initial
            val registry = picker(source, replacement)
            rule.setContent {
                var document by remember { mutableStateOf(initial) }
                var session by remember {
                    mutableStateOf(ProWorkspaceSession(
                        selectedLayer = 1, entryDocument = clean, resetDocument = clean
                    ))
                }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                    MaterialTheme {
                        ProWorkspaceScreenContent(
                            document = document,
                            onDocument = { current = it; document = it },
                            onBack = {},
                            onSwitch = {},
                            session = session,
                            onSession = { session = it }
                        )
                    }
                }
            }
            rule.onNodeWithText("Replace image").performScrollTo().performClick()
            rule.onNodeWithText("Unsaved Pro changes").assertIsDisplayed()
            rule.onNodeWithText("Discard").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("The selected layer changed. Current work is kept; choose the layer again.",
                    substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(initial, current)
        } finally {
            resolver.delete(source, null, null)
            resolver.delete(replacement, null, null)
        }
    }

    @Test fun directPanoramaAndExifRotatedReplacementShareRenderAndHitGeometry() {
        val backing = createPhoto(64, 64, Color.GREEN)
        val wide = createPhoto(4000, 100, Color.RED)
        val tall = createPhoto(4000, 100, Color.BLUE, rotate = true)
        val name = "Pro frame " + System.nanoTime().toString().takeLast(10)
        try {
            val initial = ProDocument(listOf(ProLayer(backing.toString(), name = "Green backdrop")))
            current = initial
            val registry = picker(wide, tall)
            rule.setContent {
                var document by remember { mutableStateOf(initial) }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                    MaterialTheme {
                        ProWorkspaceScreen(document, { current = it; document = it }, {}, {})
                    }
                }
            }
            rule.onNodeWithText("+ Add layer").performClick()
            rule.onNodeWithText("Add Photo", substring = false).performClick()
            rule.waitUntil(15_000) { current.layers.size == 2 }
            val imported = current
            assertEquals(40f, imported.layers.last().aspect, .0001f)
            assertNotNull(imported.layers.last().sourcePlacement)
            val selectedLayerId = requireNotNull(imported.layers.last().layerId)
            assertNull(imported.layers.first().layerId)
            assertEquals(1, ProHitMath.pick(imported, .5f, .5f, 400, 400))
            assertEquals(0, ProHitMath.pick(imported, .5f, .55f, 400, 400))
            val source = requireNotNull(ProMath.canvasToImageNormalized(imported.layers.last(), 400, 400,
                BrushPoint(.5f, .5075f)))
            assertEquals(.8f, source.y, .01f)
            val widePixels = ProRaster.render(resolver, imported, 400, 400, false)
            try {
                assertEquals(Color.RED, widePixels.getPixel(200, 200))
                assertEquals(Color.GREEN, widePixels.getPixel(200, 220))
            } finally { widePixels.recycle() }

            rule.onNodeWithText("Replace image").performScrollTo().performClick()
            rule.onNodeWithText("Unsaved Pro changes").assertIsDisplayed()
            rule.onNodeWithText("Discard").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("The selected layer changed. Current work is kept; choose the layer again.",
                    substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(imported, current)

            rule.onNodeWithText("Replace image").performScrollTo().performClick()
            rule.onNodeWithText("Unsaved Pro changes").assertIsDisplayed()
            rule.onNodeWithText("Save").performClick()
            rule.onNode(hasSetTextAction()).performTextInput(name)
            rule.onNodeWithText("Save").performClick()
            rule.waitUntil(15_000) { current.layers.last().uri == tall.toString() }
            assertEquals(imported, ProStore.load(context, name))
            val replaced = current
            assertEquals(selectedLayerId, replaced.layers.last().layerId)
            assertEquals(imported.layers.first(), replaced.layers.first())
            assertEquals(.025f, replaced.layers.last().aspect, .0001f)
            assertEquals(1, ProHitMath.pick(replaced, .5f, .5f, 400, 400))
            assertEquals(0, ProHitMath.pick(replaced, .55f, .5f, 400, 400))

            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Save project").performClick()
            rule.waitUntil(15_000) { ProStore.load(context, name) == replaced }
            rule.onAllNodesWithText("Save Pro project").assertCountEquals(0)
            val reopened = requireNotNull(ProStore.load(context, name))
            assertEquals(replaced, reopened)
            val tallPixels = ProRaster.render(resolver, reopened, 400, 400, false)
            try {
                assertTrue(Color.blue(tallPixels.getPixel(200, 200)) > 245)
                assertEquals(Color.GREEN, tallPixels.getPixel(220, 200))
            } finally { tallPixels.recycle() }
        } finally {
            ProStore.delete(context, name)
            for (uri in listOf(backing, wide, tall)) resolver.delete(uri, null, null)
        }
    }
}

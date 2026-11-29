package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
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
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProPaintedMaskGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Fixture(val context: Context, val source: Uri, output: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val additionalMedia = mutableListOf<Uri>()
        val chosenPhotos = mutableListOf<Uri>()
        var nextPhoto = source
        var nextOutput = output
    }

    @Test fun realContentAndMaskTapsAndDragExportAndUndoTheCorrectPixels() = withFixture { fixture ->
        val created = createMask(fixture)
        val baseline = rule.runOnIdle { fixture.document.value to fixture.session.value.history }
        tapTag("pro-mask-target-content")
        rule.onNodeWithTag("pro-mask-target-content").assertIsSelected()
        rule.onNodeWithTag("pro-mask-view-overlay").assertIsNotEnabled()
        dab(.5f, .5f)
        rule.onNodeWithTag("workspace-tools").assertDoesNotExist()
        dab(.5f, .5f)
        rule.onNodeWithTag("workspace-tools").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(baseline.first, fixture.document.value)
            assertEquals(baseline.second, fixture.session.value.history)
        }

        tapTag("pro-mask-target-mask")
        rule.onNodeWithTag("pro-mask-target-mask").assertIsSelected()
        setProgress("pro-mask-brush-radius", .075f)
        tapTag("pro-mask-adjust-softness")
        setProgress("pro-mask-brush-softness", .5f)
        dab(.5f, .5f)
        rule.onNodeWithTag("workspace-tools").assertIsDisplayed()
        rule.runOnIdle {
            val mask = mask(fixture)
            assertEquals(created.id, mask.id)
            assertEquals(1, mask.coverage.strokes.size)
            assertEquals(1, mask.coverage.strokes.single().points.size)
            assertEquals(.075f, mask.coverage.strokes.single().radius, .00001f)
            assertEquals(.5f, mask.coverage.strokes.single().hardness, .00001f)
            assertEquals(0, mask.coverage.strokes.single().target)
            assertEquals(baseline.second.undo.size + 1, fixture.session.value.history.undo.size)
        }

        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset(-.22f * edge, -.18f * edge),
                center + Offset(.22f * edge, -.18f * edge), durationMillis = 300)
        }
        val concealed = rule.runOnIdle {
            val mask = mask(fixture)
            assertEquals(2, mask.coverage.strokes.size)
            assertTrue(mask.coverage.strokes.last().points.size > 1)
            assertEquals(baseline.second.undo.size + 2, fixture.session.value.history.undo.size)
            mask
        }

        exportPng(fixture) { bitmap ->
            assertEquals(0, Color.alpha(bitmap.getPixel(32, 32)))
            assertEquals(0, Color.alpha(bitmap.getPixel(32, 20)))
            assertEquals(Color.BLUE, bitmap.getPixel(13, 47))
        }

        tapTag("pro-mask-brush-mode-reveal")
        dab(.5f, .5f)
        rule.runOnIdle {
            assertEquals(concealed.id, mask(fixture).id)
            assertEquals(255, mask(fixture).coverage.strokes.last().target)
            assertEquals(baseline.second.undo.size + 3, fixture.session.value.history.undo.size)
        }
        awaitCanvasSamples { center, outside -> isBlue(center) && isBlue(outside) }
        rule.onNodeWithContentDescription("Undo", substring = false).performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(concealed, mask(fixture))
            assertEquals(baseline.second.undo.size + 2, fixture.session.value.history.undo.size)
        }
        awaitCanvasSamples { center, outside -> isDark(center) && isBlue(outside) }
    }

    @Test fun maskInspectionPixelsAndPaintedIdentitySurviveActualNamedOpen() = withFixture { fixture ->
        val created = createMask(fixture)
        dab(.5f, .5f)
        tapTag("pro-mask-view-mask_only")
        rule.onNodeWithTag("pro-mask-view-mask_only").assertIsSelected()
        awaitCanvasSamples { center, outside ->
            Color.red(center) <= 3 && Color.green(center) <= 3 && Color.blue(center) <= 3 &&
                Color.red(outside) >= 252 && Color.green(outside) >= 252 && Color.blue(outside) >= 252
        }
        tapTag("pro-mask-view-overlay")
        rule.onNodeWithTag("pro-mask-view-overlay").assertIsSelected()
        awaitCanvasSamples { center, outside ->
            Color.red(center) > 100 && Color.green(center) < 95 && Color.blue(center) < 95 && isBlue(outside)
        }

        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput(fixture.name)
        tapText("Save")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
        val savedMask = requireNotNull(saved.content.document.layers.single().paintedMask)
        assertEquals(created.id, savedMask.id)
        assertEquals(1, savedMask.coverage.strokes.size)

        rule.runOnIdle {
            fixture.document.value = ProDocument()
            fixture.session.value = ProWorkspaceSession()
            fixture.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        waitText(fixture.name)
        tapText(fixture.name, scroll = true)
        rule.waitUntil(15_000) {
            fixture.document.value == saved.content.document && fixture.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
        rule.openProTool("Mask")
        rule.onNodeWithTag("pro-mask-target-content").assertIsSelected()
        tapTag("pro-mask-target-mask")
        tapTag("pro-mask-brush-mode-partial")
        tapTag("pro-mask-adjust-coverage")
        setProgress("pro-mask-brush-coverage", 96f)
        dab(.7f, .7f)
        rule.runOnIdle {
            val amended = mask(fixture)
            assertEquals(savedMask.id, amended.id)
            assertEquals(savedMask.coverage.strokes, amended.coverage.strokes.dropLast(1))
            assertEquals(96, amended.coverage.strokes.last().target)
        }
        assertEquals(saved, ProStore.loadNamed(fixture.context, fixture.name))

        exportPng(fixture) { bitmap ->
            assertEquals(0, Color.alpha(bitmap.getPixel(32, 32)))
            assertEquals(96f, Color.alpha(bitmap.getPixel(44, 44)).toFloat(), 1f)
            assertEquals(Color.BLUE, bitmap.getPixel(13, 47))
        }
    }

    @Test fun photoMaskBrushOpacityIsIndependentOfTargetAndSurvivesNamedOpen() =
        withFixture(sourceColor = { x -> when {
            x < 32 -> Color.BLUE
            x < 56 -> Color.argb(128, 0, 0, 255)
            else -> Color.TRANSPARENT
        } }) { fixture ->
            val baseline = createMask(fixture)
            setProgress("pro-mask-brush-radius", .075f)
            tapTag("pro-mask-adjust-softness")
            setProgress("pro-mask-brush-softness", 0f)
            tapTag("pro-mask-brush-mode-partial")
            tapTag("pro-mask-adjust-coverage")
            setProgress("pro-mask-brush-coverage", 80f)
            dab(.3125f, .4375f)
            dab(.6875f, .4375f)
            setProgress("pro-mask-brush-coverage", 128f)
            dab(.3125f, .75f)
            val before = rule.runOnIdle { fixture.document.value to fixture.session.value.history }
            tapTag("pro-mask-brush-mode-reveal")
            tapTag("pro-mask-adjust-opacity")
            setProgress("pro-mask-brush-opacity", 50f)
            rule.runOnIdle {
                assertEquals(before.first, fixture.document.value)
                assertEquals(before.second, fixture.session.value.history)
            }
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                swipe(center + Offset(-.1875f * edge, -.0625f * edge),
                    center + Offset(.4375f * edge, -.0625f * edge), durationMillis = 320)
            }
            val drawn = rule.runOnIdle {
                val mask = mask(fixture)
                assertEquals(baseline.id, mask.id)
                assertEquals(listOf(80, 80, 128, 255), mask.coverage.strokes.map { it.target })
                assertEquals(listOf(100, 100, 100, 50), mask.coverage.strokes.map { it.opacityPercent })
                assertTrue(mask.coverage.strokes.last().points.size > 2)
                assertEquals(before.second.undo.size + 1, fixture.session.value.history.undo.size)
                mask
            }
            dab(.3125f, .4375f)
            val twice = rule.runOnIdle {
                val mask = mask(fixture)
                assertEquals(drawn.coverage.strokes, mask.coverage.strokes.dropLast(1))
                assertEquals(50, mask.coverage.strokes.last().opacityPercent)
                assertEquals(before.second.undo.size + 2, fixture.session.value.history.undo.size)
                mask
            }
            rule.onNodeWithContentDescription("Undo", substring = false).performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(drawn, mask(fixture)) }
            rule.onNodeWithContentDescription("Redo", substring = false).performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(twice, mask(fixture)) }

            fun checkOutput(image: Bitmap, leftAlpha: Int) {
                assertEquals(leftAlpha, Color.alpha(image.getPixel(20, 28)))
                assertEquals(84, Color.alpha(image.getPixel(43, 28)))
                assertEquals(128, Color.alpha(image.getPixel(20, 48)))
                assertEquals(Color.BLUE, image.getPixel(20, 57))
                assertEquals(128, Color.alpha(image.getPixel(45, 57)))
                assertEquals(0, Color.alpha(image.getPixel(60, 28)))
            }

            exportPng(fixture) { checkOutput(it, 212) }
            option("Save project")
            val name = rule.onNode(hasSetTextAction())
            name.performTextReplacement(fixture.name)
            name.assertTextContains(fixture.name, substring = false)
            tapText("Save")
            rule.waitUntil(15_000) { fixture.session.value.saveTarget.savedRef?.name == fixture.name }
            val saved = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
            assertEquals(twice, saved.content.document.layers.single().paintedMask)
            rule.runOnIdle {
                fixture.document.value = ProDocument()
                fixture.session.value = ProWorkspaceSession()
                fixture.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            waitText(fixture.name)
            tapText(fixture.name, scroll = true)
            rule.waitUntil(15_000) {
                fixture.document.value == saved.content.document && fixture.session.value.saveTarget.savedRef == saved.project
            }
            waitForEditableCanvas()
            rule.openProTool("Mask")
            tapTag("pro-mask-target-mask")
            tapTag("pro-mask-adjust-opacity")
            setProgress("pro-mask-brush-opacity", 50f)
            dab(.3125f, .4375f)
            rule.runOnIdle {
                val continued = mask(fixture)
                assertEquals(twice.id, continued.id)
                assertEquals(twice.coverage.strokes, continued.coverage.strokes.dropLast(1))
                assertEquals(0, continued.coverage.strokes.last().target)
                assertEquals(50, continued.coverage.strokes.last().opacityPercent)
            }
            exportPng(fixture) { checkOutput(it, 106) }
            assertEquals(saved, ProStore.loadNamed(fixture.context, fixture.name))
        }

    @Test fun replacePaintedPhotoRejectsDifferentBytesAndRebindsAnExactCopy() = withFixture { fixture ->
        val originalBytes = bytes(fixture.source)
        val changed = media("gz-mask-painted-changed") { stream ->
            val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.GREEN)
                check(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
            } finally {
                image.recycle()
            }
        }.also { fixture.additionalMedia += it }
        val changedBytes = bytes(changed)
        assertFalse(originalBytes.contentEquals(changedBytes))
        val changedSize = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(changedBytes, 0, changedBytes.size, changedSize)
        assertEquals(64 to 64, changedSize.outWidth to changedSize.outHeight)
        val exactCopy = media("gz-mask-painted-identical") { it.write(originalBytes) }
            .also { fixture.additionalMedia += it }
        assertNotEquals(fixture.source, exactCopy)
        assertArrayEquals(originalBytes, bytes(exactCopy))
        val reboundOutput = media("gz-mask-painted-rebound-output") { it.write(byteArrayOf(53, 59, 61)) }
            .also { fixture.additionalMedia += it }

        val created = createMask(fixture)
        dab(.5f, .5f)
        option("Save project")
        rule.onNode(hasSetTextAction()).performTextInput(fixture.name)
        tapText("Save")
        waitText("Editable Pro project saved")
        val named = requireNotNull(ProStore.loadNamed(fixture.context, fixture.name))
        val (before, session) = rule.runOnIdle { fixture.document.value to fixture.session.value }
        val layer = before.layers.single()
        val placement = requireNotNull(layer.sourcePlacement)
        val painted = requireNotNull(layer.paintedMask)
        assertEquals(created.id, painted.id)
        assertEquals(1, painted.coverage.strokes.size)
        assertEquals(before, named.content.document)
        assertEquals(named.project, session.saveTarget.savedRef)

        var beforePixels = IntArray(0)
        exportPng(fixture) { bitmap ->
            assertEquals(0, Color.alpha(bitmap.getPixel(32, 32)))
            assertEquals(Color.BLUE, bitmap.getPixel(13, 47))
            beforePixels = bitmapPixels(bitmap)
        }
        rule.openProTool("Layers")
        rule.runOnIdle { fixture.nextPhoto = changed }
        tapText("Replace image", scroll = true)
        waitText("This mask belongs to the original photo. Add a new image layer for a different photo.")
        rule.runOnIdle {
            val after = fixture.session.value
            assertEquals(before, fixture.document.value)
            assertEquals(session.history, after.history)
            assertEquals(session.saveTarget, after.saveTarget)
            assertEquals(session.contentRevision, after.contentRevision)
            assertEquals(session.sourceRevision, after.sourceRevision)
            assertEquals(listOf(fixture.source, changed), fixture.chosenPhotos)
        }
        assertArrayEquals(originalBytes, bytes(fixture.source))

        rule.runOnIdle { fixture.nextPhoto = exactCopy }
        tapText("Replace image", scroll = true)
        waitText("Source replaced. Layer edits preserved.")
        rule.runOnIdle {
            val document = fixture.document.value
            val rebound = document.layers.single()
            val newPlacement = requireNotNull(rebound.sourcePlacement)
            assertNotEquals(placement.id, newPlacement.id)
            val expectedLayer = layer.copy(
                uri = exactCopy.toString(), sourcePlacement = placement.copy(id = newPlacement.id),
                paintedMask = painted.copy(placementId = newPlacement.id)
            )
            assertEquals(before.copy(layers = listOf(expectedLayer)), document)
            val updated = fixture.session.value
            assertEquals(session.saveTarget, updated.saveTarget)
            assertEquals(session.contentRevision + 1L, updated.contentRevision)
            assertEquals(session.sourceRevision + 1L, updated.sourceRevision)
            assertEquals(session.selectedLayer, updated.selectedLayer)
            assertEquals(session.resetDocument, updated.resetDocument)
            val prior = ProHistoryEntry(before, session.resetDocument, session.selectedLayer, session.saveTarget)
            assertEquals(session.history.undo + prior, updated.history.undo)
            assertTrue(updated.history.redo.isEmpty())
            assertEquals(listOf(fixture.source, changed, exactCopy), fixture.chosenPhotos)
            fixture.nextOutput = reboundOutput
        }
        assertEquals(named, ProStore.loadNamed(fixture.context, fixture.name))
        exportPng(fixture, choosePng = false) { bitmap ->
            assertArrayEquals("An exact source rebind must preserve every decoded PNG pixel", beforePixels, bitmapPixels(bitmap))
        }
        assertArrayEquals(originalBytes, bytes(fixture.source))
        assertArrayEquals(originalBytes, bytes(exactCopy))
        assertArrayEquals(changedBytes, bytes(changed))
    }

    private fun bitmapPixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun createMask(fixture: Fixture): ProPaintedMask {
        option("New Photo")
        rule.waitUntil(15_000) { fixture.document.value.layers.singleOrNull()?.uri == fixture.source.toString() }
        waitForEditableCanvas()
        rule.openProTool("Mask")
        tapTag("pro-mask-create")
        rule.waitUntil(15_000) { fixture.document.value.layers.single().paintedMask != null }
        rule.onNodeWithTag("pro-mask-target-mask").assertIsSelected()
        return rule.runOnIdle {
            val layer = fixture.document.value.layers.single()
            val mask = requireNotNull(layer.paintedMask)
            assertEquals(layer.layerId, mask.layerId)
            assertEquals(layer.nativePlacementId, mask.placementId)
            assertEquals(layer.sourceSize, mask.source.size)
            assertTrue(mask.coverage.strokes.isEmpty())
            mask
        }
    }

    private fun waitForEditableCanvas() {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun mask(fixture: Fixture): ProPaintedMask =
        requireNotNull(fixture.document.value.layers.single().paintedMask)

    private fun dab(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
        }
    }

    private fun awaitCanvasSamples(assertion: (center: Int, outside: Int) -> Boolean) {
        rule.waitUntil(15_000) {
            val image = canvas.captureToImage().asAndroidBitmap()
            try {
                val edge = minOf(image.width, image.height)
                val p = image.getPixel(image.width / 2, image.height / 2)
                val q = image.getPixel(image.width / 2 - edge / 4, image.height / 2 + edge / 4)
                assertion(p, q)
            } finally {
                image.recycle()
            }
        }
    }

    private fun isBlue(color: Int): Boolean =
        Color.blue(color) >= 230 && Color.red(color) <= 24 && Color.green(color) <= 24

    private fun isDark(color: Int): Boolean =
        Color.red(color) <= 40 && Color.green(color) <= 40 && Color.blue(color) <= 40

    private fun setProgress(tag: String, value: Float) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(value)) }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val target = rule.onNodeWithText(label, substring = false)
        if (scroll) target.performScrollTo()
        target.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tapTag(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun exportPng(fixture: Fixture, choosePng: Boolean = true, verify: (Bitmap) -> Unit) {
        val output = rule.runOnIdle { fixture.nextOutput }
        option("Export image…")
        if (choosePng) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        waitText("Exported 64 × 64.", substring = true)
        val bitmap = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(64, bitmap.width)
            assertEquals(64, bitmap.height)
            verify(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun withFixture(sourceColor: ((Int) -> Int)? = null, test: (Fixture) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-mask-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val source = media("gz-mask-painted-source") { output ->
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                if (sourceColor == null) bitmap.eraseColor(Color.BLUE)
                else bitmap.setPixels(IntArray(64 * 64) { index -> sourceColor(index % 64) }, 0, 64, 0, 0, 64, 64)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                bitmap.recycle()
            }
        }
        var output: Uri? = null
        var fixture: Fixture? = null
        try {
            val originalBytes = bytes(source)
            val destination = media("gz-mask-painted-output") { it.write(byteArrayOf(31, 47, 59, 71)) }
            output = destination
            val current = Fixture(context, source, destination, "Painted mask " + System.nanoTime().toString().takeLast(12))
            val picker = imageRoutes(current)
            fixture = current
            rule.setContent {
                if (current.mounted.value) key(current.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(
                                document = current.document.value, onDocument = { current.document.value = it },
                                onBack = {}, onSwitch = {},
                                session = current.session.value, onSession = { current.session.value = it }
                            )
                        }
                    }
                }
            }
            test(current)
            assertArrayEquals(originalBytes, bytes(source))
        } finally {
            fixture?.let { owned ->
                rule.runOnIdle { owned.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, owned.name)
                owned.additionalMedia.forEach { resolver.delete(it, null, null) }
            }
            output?.let { resolver.delete(it, null, null) }
            resolver.delete(source, null, null)
            folder.deleteRecursively()
        }
    }

    private fun media(title: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$title-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun imageRoutes(fixture: Fixture): ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val result = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        fixture.nextPhoto.also { fixture.chosenPhotos += it }
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        fixture.nextOutput
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(result))
            }
        }
    }
}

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProCompoundMaskAttachment
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProCompoundMaskGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var pickedPhotos = 0
        var outputPickers = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
        val mask get() = requireNotNull(layer.compoundMask)
    }

    @Test fun drawsSubtractsAppliesAndReopensLinkedMaskWithExactPixels() = withWork { work, owned ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val original = snapshot(work)
        assertEquals(0f, original.layer.rotationDegrees, 0f)
        assertEquals(.5f, original.layer.x, 0f)
        assertEquals(.5f, original.layer.y, 0f)
        assertEquals(1f, original.layer.scale, 0f)
        assertNull(original.layer.compoundMask)

        rule.openProTool("Select")
        tapText("Combine shapes", scroll = true)
        waitForEditableCanvas()
        drawRectangle(.2f, .2f, .8f, .8f)
        tapText("Subtract", scroll = true)
        waitForEditableCanvas()
        drawRectangle(.4f, .4f, .6f, .6f)
        val draft = snapshot(work)
        assertEquals(original.document, draft.document)
        assertEquals(original.session.history, draft.session.history)
        assertEquals(original.session.contentRevision, draft.session.contentRevision)
        tapText("Apply linked mask", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.compoundMask != null }
        val applied = snapshot(work)
        assertCheckpoint(original, applied)
        assertEquals(original.layer, applied.layer.copy(compoundMask = null))
        assertEquals(ProCompoundMaskAttachment.VERSION, applied.mask.attachment.version)
        assertEquals(original.layer.layerId, applied.mask.attachment.layerId)
        assertEquals(original.layer.nativePlacementId, applied.mask.attachment.placementId)
        assertEquals(original.layer.sourceSize, applied.mask.attachment.orientedSourceSize)
        assertEquals(listOf(ProSelectionCombine.REPLACE, ProSelectionCombine.SUBTRACT),
            applied.mask.selection.operations.map { it.mode })
        val outer = applied.mask.selection.operations[0].shape as ProSelectionShape.Rectangle
        val hole = applied.mask.selection.operations[1].shape as ProSelectionShape.Rectangle
        assertGestureBounds(outer, .2, .8)
        assertGestureBounds(hole, .4, .6)
        rule.openProTool("Mask")
        waitText("Linked selection mask")

        val output = exportPng(work, owned, chooseFormat = true)
        assertEquals(0, Color.alpha(output[6 * EDGE + 6]))
        assertEquals(Color.BLUE, output[18 * EDGE + 18])
        assertEquals(0, Color.alpha(output[32 * EDGE + 32]))
        assertEquals(Color.BLUE, output[43 * EDGE + 43])
        assertIndependentAlpha(output, outer, hole)

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(applied.document, saved.content.document)
        val nativeFile = requireNotNull(File(work.context.filesDir, "gz_pro_projects").listFiles())
            .single { it.isFile && it.extension == "gzpro" }
        val wire = JSONObject(nativeFile.readText(Charsets.UTF_8))
        assertEquals(11, wire.getInt("version"))
        assertEquals(2, wire.getJSONArray("layers").getJSONObject(0).getJSONObject("compoundMask")
            .getJSONArray("operations").length())

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
        val reopened = snapshot(work)
        assertEquals(applied.mask, reopened.mask)
        assertArrayEquals(output, exportPng(work, owned, chooseFormat = true))

        rule.openProTool("Transform")
        waitForEditableCanvas()
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center, center + Offset(.19f * edge, 0f), durationMillis = 350)
        }
        rule.waitUntil(15_000) {
            work.document.value.layers.singleOrNull()?.x?.let { it in 0.66f..0.72f } == true
        }
        val moved = snapshot(work)
        assertCheckpoint(reopened, moved)
        assertEquals(reopened.layer.copy(x = moved.layer.x), moved.layer)
        assertEquals(reopened.mask, moved.mask)
        val dx = (moved.layer.x * EDGE - EDGE / 2f).toDouble()
        val movedPng = exportPng(work, owned, chooseFormat = false)
        assertIndependentAlpha(movedPng, outer, hole, dx)
        assertFalse("Moving this layer must move decoded coverage", output.contentEquals(movedPng))

        rule.openProTool("Mask")
        waitText("Linked selection mask")
        tapText("Remove linked mask", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.single().compoundMask == null }
        val removed = snapshot(work)
        assertCheckpoint(moved, removed)
        assertEquals(moved.layer.copy(compoundMask = null), removed.layer)
        val uncovered = exportPng(work, owned, chooseFormat = false)
        val oldHole = ((hole.left + hole.right) / 2 * EDGE + dx).toInt()
        assertEquals(0, Color.alpha(movedPng[32 * EDGE + oldHole]))
        assertEquals(Color.BLUE, uncovered[32 * EDGE + oldHole])

        rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == moved.document }
        val restored = snapshot(work)
        assertEquals(moved.mask, restored.mask)
        assertEquals(moved.session.history.undo, restored.session.history.undo)
        assertEquals(listOf(removed.document), restored.session.history.redo.map { it.document })
        assertArrayEquals(movedPng, exportPng(work, owned, chooseFormat = false))

        assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(originalBytes, bytes(work.photo))
        rule.runOnIdle {
            assertEquals(1, work.pickedPhotos)
            assertEquals(5, work.outputPickers)
        }
    }

    @Test fun linkedSelectionOwnsSeparateBackdropThroughUndoAndNamedReopen() = withWork { work, owned ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val original = snapshot(work)

        rule.openProTool("Select")
        tapText("Combine shapes", scroll = true)
        waitForEditableCanvas()
        drawRectangle(.2f, .2f, .8f, .8f)
        tapText("Subtract", scroll = true)
        waitForEditableCanvas()
        drawRectangle(.4f, .4f, .6f, .6f)
        tapText("Apply linked mask", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.compoundMask != null }

        val cutout = snapshot(work)
        assertCheckpoint(original, cutout)
        assertEquals(original.layer, cutout.layer.copy(compoundMask = null))
        assertEquals(original.layer.layerId, cutout.mask.attachment.layerId)
        assertEquals(original.layer.nativePlacementId, cutout.mask.attachment.placementId)
        assertEquals(original.layer.sourceSize, cutout.mask.attachment.orientedSourceSize)
        assertNull(cutout.layer.paintedMask)
        assertEquals(listOf(ProSelectionCombine.REPLACE, ProSelectionCombine.SUBTRACT),
            cutout.mask.selection.operations.map { it.mode })
        val outer = cutout.mask.selection.operations[0].shape as ProSelectionShape.Rectangle
        val hole = cutout.mask.selection.operations[1].shape as ProSelectionShape.Rectangle
        assertGestureBounds(outer, .2, .8)
        assertGestureBounds(hole, .4, .6)
        val cutoutPixels = exportPng(work, owned, chooseFormat = true)
        assertIndependentAlpha(cutoutPixels, outer, hole)

        rule.openProTool("Subject")
        rule.onNodeWithTag("pro-subject-background-open").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.onNodeWithTag("pro-subject-background-cutout").assertDoesNotExist()
        rule.onNodeWithTag("pro-subject-background-solid").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.onNode(hasContentDescription("Red", substring = false) and
            hasAnyAncestor(hasTestTag("pro-subject-background-colors")))
            .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Background color set.")

        val backed = snapshot(work)
        assertEquals(2, backed.document.layers.size)
        val (backdrop, subject) = backed.document.layers
        assertEquals(cutout.layer, subject)
        assertEquals(cutout.mask, subject.compoundMask)
        assertEquals(cutout.document.background, backed.document.background)
        assertEquals(cutout.document.canvasSize, backed.document.canvasSize)
        assertEquals(ProLayerKind.SHAPE, backdrop.kind)
        assertEquals("Subject background", backdrop.name)
        assertTrue(backdrop.uri.isEmpty())
        assertNotEquals(subject.layerId, requireNotNull(backdrop.layerId))
        val red = 0xffff5555.toInt()
        assertEquals(red, backdrop.edits.creative.shapes.single().color)
        assertEquals(cutout.session.ownerId, backed.session.ownerId)
        assertEquals(cutout.session.saveTarget, backed.session.saveTarget)
        assertEquals(subject.layerId, backed.document.layers[backed.session.selectedLayer].layerId)
        assertEquals(cutout.session.contentRevision + 1L, backed.session.contentRevision)
        assertEquals(cutout.session.history.undo.size + 1, backed.session.history.undo.size)
        assertEquals(cutout.document, backed.session.history.undo.last().document)
        assertTrue(backed.session.history.redo.isEmpty())

        val backedPixels = exportPng(work, owned, chooseFormat = false)
        assertEquals(red, backedPixels[6 * EDGE + 6])
        assertEquals(Color.BLUE, backedPixels[18 * EDGE + 18])
        assertEquals(red, backedPixels[32 * EDGE + 32])
        for (index in backedPixels.indices) {
            assertEquals("Opaque backdrop at pixel $index", 255, Color.alpha(backedPixels[index]))
            when (Color.alpha(cutoutPixels[index])) {
                0 -> assertEquals("Backdrop at pixel $index", red, backedPixels[index])
                255 -> assertEquals("Original subject at pixel $index", Color.BLUE, backedPixels[index])
            }
        }

        rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == cutout.document }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == backed.document }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(backed.document, saved.content.document)

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
        assertArrayEquals(backedPixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(originalBytes, bytes(work.photo))
        rule.runOnIdle {
            assertEquals(1, work.pickedPhotos)
            assertEquals(3, work.outputPickers)
        }
    }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertTrue(after.session.history.redo.isEmpty())
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
    }

    private fun assertGestureBounds(rect: ProSelectionShape.Rectangle, start: Double, end: Double) {
        assertEquals(start, rect.left, .025)
        assertEquals(start, rect.top, .025)
        assertEquals(end, rect.right, .025)
        assertEquals(end, rect.bottom, .025)
    }

    private fun assertIndependentAlpha(
        pixels: IntArray, outer: ProSelectionShape.Rectangle, hole: ProSelectionShape.Rectangle, shiftX: Double = 0.0
    ) {
        fun inside(rect: ProSelectionShape.Rectangle, x: Double, y: Double): Boolean =
            x >= rect.left && x < rect.right && y >= rect.top && y < rect.bottom

        for (y in 0 until EDGE) for (x in 0 until EDGE) {
            var samples = 0
            for (dy in 0..7) for (dx in 0..7) {
                val u = (x + (2 * dx + 1) / 16.0 - shiftX) / EDGE
                val v = (y + (2 * dy + 1) / 16.0) / EDGE
                if (inside(outer, u, v) && !inside(hole, u, v)) samples++
            }
            assertEquals("Decoded coverage at ($x,$y), translation $shiftX",
                (samples * 255 + 32) / 64, Color.alpha(pixels[y * EDGE + x]))
        }
    }

    @Test fun nativeGrowRefinesTheActualLinkedMaskAndReopensExactPixels() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.size == 1 }
        waitForEditableCanvas()
        val original = snapshot(work)
        rule.openProTool("Select")
        tapText("Combine shapes", scroll = true)
        drawRectangle(.3125f, .3125f, .6875f, .6875f)

        fun action(tag: String) = rule.onNodeWithTag(tag).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        action("pro-selection-refinement-open")
        action("pro-selection-refinement-preview")
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag("pro-selection-refinement-apply") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        action("pro-selection-refinement-apply")
        assertEquals(original.document, snapshot(work).document)
        tapText("Apply linked mask", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.single().compoundMask?.selection?.refinement != null }
        val installed = snapshot(work)
        assertCheckpoint(original, installed)
        val recipe = installed.mask.selection
        val refinement = requireNotNull(recipe.refinement)
        assertEquals(EDGE, refinement.artboard.width)
        assertEquals(EDGE, refinement.artboard.height)
        assertEquals(4, refinement.radiusPx)
        assertEquals(com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionStep.GROW, refinement.step)
        val rectangle = recipe.operations.single().shape as ProSelectionShape.Rectangle
        val baseline = IntArray(EDGE * EDGE) { i ->
            val x = i % EDGE
            val y = i / EDGE
            var hits = 0
            for (row in 0..7) for (column in 0..7) {
                val u = (x + (2 * column + 1) / 16.0) / EDGE
                val v = (y + (2 * row + 1) / 16.0) / EDGE
                if (u >= rectangle.left && u < rectangle.right && v >= rectangle.top && v < rectangle.bottom) hits++
            }
            (hits * 255 + 32) / 64
        }
        val exported = exportPng(work, owned, chooseFormat = true)
        for (y in 0 until EDGE) for (x in 0 until EDGE) {
            var alpha = 0
            for (dy in -4..4) for (dx in -4..4) {
                if (dx * dx + dy * dy > 16 || x + dx !in 0 until EDGE || y + dy !in 0 until EDGE) continue
                alpha = maxOf(alpha, baseline[(y + dy) * EDGE + x + dx])
            }
            assertEquals("Native four-pixel disk at ($x,$y)", alpha, Color.alpha(exported[y * EDGE + x]))
        }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(installed.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(17, wire.getInt("version"))
        assertNull(ProStore.decode(wire.put("version", 11).toString()))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == saved.content.document }
        waitForEditableCanvas()
        assertArrayEquals(exported, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(source, bytes(work.photo))
    }

    private fun drawRectangle(x0: Float, y0: Float, x1: Float, y1: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((x0 - .5f) * edge, (y0 - .5f) * edge),
                center + Offset((x1 - .5f) * edge, (y1 - .5f) * edge), durationMillis = 350)
        }
    }

    private fun waitForEditableCanvas() = rule.waitUntil(15_000) {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray {
        val output = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
        rule.runOnIdle { work.output = output }
        option("Export image…")
        if (chooseFormat) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        rule.waitUntil(15_000) {
            val png = bytes(output)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        waitText("Exported 64 × 64.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-compound-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val photo = media("source") { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.BLUE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Compound mask " + System.nanoTime().toString().takeLast(10))
            val picker = picker(current)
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
            test(current, owned)
        } finally {
            fixture?.let { current ->
                rule.runOnIdle { current.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, current.name)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-compound-$role-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (problem: Throwable) {
            resolver.delete(uri, null, null)
            throw problem
        }
    }

    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun picker(work: Work): ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val uri = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        work.pickedPhotos++
                        work.photo
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        work.outputPickers++
                        requireNotNull(work.output)
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }

    private companion object {
        const val EDGE = 64
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

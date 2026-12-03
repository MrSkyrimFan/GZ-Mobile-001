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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProPixelSize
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

import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProCubicContour
import com.greenezone.gzphotoeditor.editor.ProCubicNode
import com.greenezone.gzphotoeditor.editor.ProCubicPath
import com.greenezone.gzphotoeditor.editor.ProGeometryPoint
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import com.greenezone.gzphotoeditor.editor.ProVectorStyle
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import java.util.UUID
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class AndroidProArrangementGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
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
    }

    @Test fun nonadjacentLayerOwnersAlignAndDistributeByTheirRenderedBoundsAndReopen() = withWork { work, owned ->
        val sourceBytes = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val left = rectangle("Left", .125f, .21875f, Color.RED).withNewLayerId()
        val untouched = rectangle("Unselected", .55f, .86f, Color.YELLOW)
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Skewed photo", x = .390625f, y = .40625f, scale = .25f)
                .withNewLayerId(), size
        ).copy(advancedPrecision = ProPrecisionTransform(scaleX = .5, scaleY = .5, skewX = .25))
        val base = ProLayer("", name = "Cubic", x = .8125f, y = .6875f, scale = .25f, kind = ProLayerKind.SHAPE)
            .withNewLayerId()
        val path = ProCubicPath(id(), requireNotNull(base.layerId), size, listOf(ProCubicContour(id(), true,
            listOf(ProGeometryPoint(0.0, 0.0), ProGeometryPoint(1.0, 0.0), ProGeometryPoint(1.0, 1.0),
                ProGeometryPoint(0.0, 1.0)).map { ProCubicNode(id(), it) })), ProVectorStyle(fillArgb = Color.BLUE))
        val initial = ProDocument(listOf(left, untouched, photo, base.copy(cubicPath = path)),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        assertTrue(ProStore.save(work.context, work.name, initial))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial }
        waitForEditableCanvas()
        val before = snapshot(work)
        val original = exportPng(work, owned, chooseFormat = true)
        val initialBoxes = boxes(original)
        assertTrue(initialBoxes[1].top - initialBoxes[0].top > 10)
        assertTrue(initialBoxes[2].top - initialBoxes[1].top > 10)

        rule.openProTool("Layers")
        tag("pro-group-select")
        tag("pro-layer-0")
        tag("pro-layer-3")
        tag("pro-layer-2")
        rule.onNodeWithTag("pro-group-create").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        tag("pro-arrange-selection")
        tag("pro-arrange-top")
        rule.waitUntil(15_000) { work.document.value.layers[3].y != initial.layers[3].y }
        val aligned = snapshot(work)
        assertCheckpoint(before, aligned)
        assertEquals(initial.layers[1], aligned.document.layers[1])
        assertNull(aligned.document.layerTree)
        assertEquals(initial.layers.map { it.layerId }, aligned.document.layers.map { it.layerId })
        assertEquals(path, aligned.document.layers.last().cubicPath)
        assertEquals(photo.advancedPrecision, aligned.document.layers[2].advancedPrecision)

        val alignedPixels = exportPng(work, owned, chooseFormat = false)
        val topBoxes = boxes(alignedPixels)
        assertTrue(topBoxes.maxOf { it.top } - topBoxes.minOf { it.top } <= 1)
        assertTrue(abs(topBoxes.first().top - initialBoxes.first().top) <= 1)
        assertEquals(initialBoxes.map { it.left }, topBoxes.map { it.left })
        assertEquals(bounds(original, Color.YELLOW), bounds(alignedPixels, Color.YELLOW))

        val initialFirstGap = topBoxes[1].left - topBoxes[0].right
        val initialSecondGap = topBoxes[2].left - topBoxes[1].right
        assertTrue("The fixture must require a genuine horizontal move", abs(initialFirstGap - initialSecondGap) > 2)
        tag("pro-arrange-horizontal_gaps")
        rule.waitUntil(15_000) { work.document.value.layers[2].x != aligned.document.layers[2].x }
        val distributed = snapshot(work)
        assertCheckpoint(aligned, distributed)
        assertEquals(aligned.document.layers.map { it.y }, distributed.document.layers.map { it.y })
        assertEquals(aligned.document.layers[0], distributed.document.layers[0])
        assertEquals(aligned.document.layers[1], distributed.document.layers[1])
        assertEquals(aligned.document.layers[3], distributed.document.layers[3])
        val finalPixels = exportPng(work, owned, chooseFormat = false)
        val finalBoxes = boxes(finalPixels)
        val firstGap = finalBoxes[1].left - finalBoxes[0].right
        val secondGap = finalBoxes[2].left - finalBoxes[1].right
        assertTrue(firstGap > 0)
        assertTrue(abs(firstGap - secondGap) <= 1)
        assertEquals(topBoxes.first(), finalBoxes.first())
        assertEquals(topBoxes.last(), finalBoxes.last())

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == aligned.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == distributed.document }
        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(distributed.document, saved.content.document)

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
        assertArrayEquals(finalPixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(sourceBytes, bytes(work.photo))
        assertNull(snapshot(work).document.layers[1].layerId)

        val groupId = id()
        val groupShape = initial.layers.last()
        val other = untouched.withNewLayerId()
        val fixedSelection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(.8125, 0.0, 1.0, 1.0))))
        val fixedMask = ProGroupMask(id(), groupId, size, selection = fixedSelection)
        val group = ProLayerNode.Group(groupId, "Fixed mask group",
            listOf(ProLayerNode.Layer(requireNotNull(groupShape.layerId))), opacity = .5f, mask = fixedMask)
        val masked = initial.copy(layers = listOf(left, other, photo, groupShape),
            layerTree = ProLayerTree(listOf(left, other, photo).map {
                ProLayerNode.Layer(requireNotNull(it.layerId))
            } + group))
        val maskedSourceName = "Fixed mask alignment"
        assertTrue(ProStore.save(work.context, maskedSourceName, masked))
        option("Open project…")
        tapText(maskedSourceName, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == masked && work.session.value.saveTarget.savedRef?.name == maskedSourceName
        }
        waitForEditableCanvas()
        val beforeMaskedAlign = snapshot(work)
        val maskedPixels = exportPng(work, owned, chooseFormat = false)
        val maskedBlue = bounds(maskedPixels, Color.BLUE)
        assertEquals(EDGE * 13 / 16, maskedBlue.left)
        assertTrue(maskedBlue.left > initialBoxes.last().left)
        rule.openProTool("Layers")
        tag("pro-group-select")
        tag("pro-layer-0")
        tag("pro-group-$groupId")
        tag("pro-arrange-selection")
        tag("pro-arrange-top")
        rule.waitUntil(15_000) { work.document.value.layers.last().y < groupShape.y }
        val maskedAligned = snapshot(work)
        assertCheckpoint(beforeMaskedAlign, maskedAligned)
        assertEquals(masked.layerTree, maskedAligned.document.layerTree)
        assertEquals(masked.layers.dropLast(1), maskedAligned.document.layers.dropLast(1))
        assertEquals(groupShape, maskedAligned.document.layers.last().copy(y = groupShape.y))
        val renderedMasked = exportPng(work, owned, chooseFormat = false)
        val renderedBlue = bounds(renderedMasked, Color.BLUE)
        val red = bounds(renderedMasked, Color.RED)
        assertTrue(abs(red.top - renderedBlue.top) <= 1)
        assertEquals(maskedBlue.left, renderedBlue.left)
        assertEquals(maskedBlue.right, renderedBlue.right)
        assertEquals(maskedBlue.bottom - maskedBlue.top, renderedBlue.bottom - renderedBlue.top)
        val centerX = (renderedBlue.left + renderedBlue.right) / 2
        val centerY = (renderedBlue.top + renderedBlue.bottom) / 2
        assertEquals(128, Color.alpha(renderedMasked[centerY * EDGE + centerX]))
        assertEquals(Color.TRANSPARENT, renderedMasked[centerY * EDGE + renderedBlue.left - 1])
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == masked }
        assertEquals(masked, ProStore.loadNamed(work.context, maskedSourceName)?.content?.document)
        assertArrayEquals(sourceBytes, bytes(work.photo))
    }

    private fun rectangle(name: String, x: Float, y: Float, color: Int) =
        ProLayer("", name = name, x = x, y = y, kind = ProLayerKind.SHAPE,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(width = .125f, height = .125f, color = color, filled = true)
            ))))

    private data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private fun boxes(pixels: IntArray): List<Box> = listOf(Color.RED, Color.GREEN, Color.BLUE).map { bounds(pixels, it) }

    private fun bounds(pixels: IntArray, color: Int): Box {
        val selected = pixels.indices.filter { Color.alpha(pixels[it]) > 0 &&
            (pixels[it] and 0xffffff) == (color and 0xffffff) }
        assertTrue(selected.isNotEmpty())
        return Box(selected.minOf { it % EDGE }, selected.minOf { it / EDGE },
            selected.maxOf { it % EDGE } + 1, selected.maxOf { it / EDGE } + 1)
    }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
    }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun id() = UUID.randomUUID().toString()

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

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
        waitText("Exported 128 × 128.", substring = true)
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
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-arrangement-gesture-").toFile()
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
                    bitmap.eraseColor(Color.GREEN)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Arrangement " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-arrangement-$role-${System.nanoTime()}.png")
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
        const val EDGE = 128
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

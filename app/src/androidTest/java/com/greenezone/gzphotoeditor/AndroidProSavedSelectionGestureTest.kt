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
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProSavedSelectionGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val output: Uri, val project: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var selectedPhotos = 0
        var destinations = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession)

    @Test fun physicalSelectionSurvivesNamedSaveAndRecallAppliesItsExactMaskPixels() = withWork { work ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForCanvas()
        val initial = snapshot(work)
        assertTrue(initial.document.savedSelections.channels.isEmpty())
        assertNull(initial.document.layers.single().compoundMask)

        rule.openProTool("Select")
        tap("Combine shapes", scroll = true)
        drawRectangle(.2f, .2f, .8f, .8f)
        tap("Subtract", scroll = true)
        drawRectangle(.4f, .4f, .6f, .6f)
        assertEquals(initial.document, snapshot(work).document)
        assertEquals(initial.session.history, snapshot(work).session.history)

        tap("Saved selections", scroll = true)
        tap("Save current selection", scroll = true)
        enterNameAndSave("Subject with opening")
        rule.waitUntil(15_000) {
            work.document.value.savedSelections.channels.singleOrNull()?.name == "Subject with opening"
        }
        val created = snapshot(work)
        assertCheckpoint(initial, created)
        assertEquals(initial.document.layers, created.document.layers)
        val channel = created.document.savedSelections.channels.single()
        assertEquals(channel.id, UUID.fromString(channel.id).toString())
        assertEquals(listOf(ProSelectionCombine.REPLACE, ProSelectionCombine.SUBTRACT),
            channel.selection.operations.map { it.mode })
        val outer = channel.selection.operations[0].shape as ProSelectionShape.Rectangle
        val hole = channel.selection.operations[1].shape as ProSelectionShape.Rectangle
        assertGestureBounds(outer, .2, .8)
        assertGestureBounds(hole, .4, .6)

        tapChannel("Subject with opening")
        tap("Rename selection", scroll = true)
        enterNameAndSave("Subject and cutout")
        rule.waitUntil(15_000) {
            work.document.value.savedSelections.channels.singleOrNull()?.name == "Subject and cutout"
        }
        val renamed = snapshot(work)
        assertCheckpoint(created, renamed)
        assertEquals(created.document.layers, renamed.document.layers)
        assertEquals(channel.copy(name = "Subject and cutout"), renamed.document.savedSelections.channels.single())

        option("Save project")
        enterNameAndSave(work.project)
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.project))
        assertEquals(renamed.document, saved.content.document)
        val file = requireNotNull(File(work.context.filesDir, "gz_pro_projects").listFiles())
            .single { it.isFile && it.extension == "gzpro" }
        val wire = JSONObject(file.readText(Charsets.UTF_8))
        assertEquals(12, wire.getInt("version"))
        assertFalse(wire.getJSONArray("layers").getJSONObject(0).has("compoundMask"))
        val channels = wire.getJSONObject("savedSelections")
        assertEquals(1, channels.getInt("version"))
        assertEquals(1, channels.getJSONArray("channels").length())
        val storedChannel = channels.getJSONArray("channels").getJSONObject(0)
        assertEquals(channel.id, storedChannel.getString("id"))
        assertEquals("Subject and cutout", storedChannel.getString("name"))
        assertEquals(2, storedChannel.getJSONArray("operations").length())

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tap(work.project, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForCanvas()
        val reopened = snapshot(work)
        assertEquals(renamed.document.savedSelections, reopened.document.savedSelections)

        rule.openProTool("Select")
        tap("Combine shapes", scroll = true)
        tap("Saved selections", scroll = true)
        tapChannel("Subject and cutout")
        tap("Recall", scroll = true)
        waitText("Apply linked mask")
        val recalled = snapshot(work)
        assertEquals(reopened.document, recalled.document)
        assertEquals(reopened.session.history, recalled.session.history)
        assertEquals(reopened.session.contentRevision, recalled.session.contentRevision)

        tap("Apply linked mask", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.compoundMask != null }
        val applied = snapshot(work)
        assertCheckpoint(reopened, applied)
        assertEquals(reopened.document.savedSelections, applied.document.savedSelections)
        val layer = applied.document.layers.single()
        val mask = requireNotNull(layer.compoundMask)
        assertEquals(reopened.document.layers.single(), layer.copy(compoundMask = null))
        assertEquals(channel.selection, mask.selection)
        assertEquals(layer.layerId, mask.attachment.layerId)
        assertEquals(layer.nativePlacementId, mask.attachment.placementId)
        assertEquals(work.photo.toString(), layer.uri)

        val pixels = exportPng(work)
        assertEquals(0, Color.alpha(pixels[6 * EDGE + 6]))
        assertEquals(Color.BLUE, pixels[18 * EDGE + 18])
        assertEquals(0, Color.alpha(pixels[32 * EDGE + 32]))
        assertEquals(Color.BLUE, pixels[43 * EDGE + 43])
        assertCoverage(pixels, outer, hole)
        assertEquals(saved, ProStore.loadNamed(work.context, work.project))
        assertArrayEquals(originalBytes, bytes(work.photo))
        rule.runOnIdle {
            assertEquals(1, work.selectedPhotos)
            assertEquals(1, work.destinations)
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

    private fun assertCoverage(pixels: IntArray, outer: ProSelectionShape.Rectangle, hole: ProSelectionShape.Rectangle) {
        fun contains(rect: ProSelectionShape.Rectangle, x: Double, y: Double): Boolean =
            x >= rect.left && x < rect.right && y >= rect.top && y < rect.bottom
        for (y in 0 until EDGE) for (x in 0 until EDGE) {
            var count = 0
            for (row in 0..7) for (column in 0..7) {
                val u = (x + (2 * column + 1) / 16.0) / EDGE
                val v = (y + (2 * row + 1) / 16.0) / EDGE
                if (contains(outer, u, v) && !contains(hole, u, v)) count++
            }
            assertEquals("Saved and recalled selection coverage at ($x,$y)",
                (count * 255 + 32) / 64, Color.alpha(pixels[y * EDGE + x]))
        }
    }

    private fun drawRectangle(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        waitForCanvas()
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX - .5f) * edge, (fromY - .5f) * edge),
                center + Offset((toX - .5f) * edge, (toY - .5f) * edge), durationMillis = 350)
        }
    }

    private fun waitForCanvas() = rule.waitUntil(15_000) {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun enterNameAndSave(name: String) {
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextClearance()
        field.performTextInput(name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tapChannel(name: String) {
        rule.onNode(hasText(name, substring = false) and hasClickAction()).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tap(label: String, scroll: Boolean = false) {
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
        tap("Options")
        tap(label, scroll = true)
    }

    private fun exportPng(work: Work): IntArray {
        option("Export image…")
        tap("JPEG · JPG  ▾")
        tap("PNG · Lossless")
        tap("Save PNG")
        rule.waitUntil(15_000) {
            val png = bytes(work.output)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        waitText("Exported 64 × 64.", substring = true)
        val image = requireNotNull(resolver.openInputStream(work.output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(test: (Work) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-saved-selection-").toFile()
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
            val output = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
            val current = Work(context, photo, output, "Saved selections " + System.nanoTime().toString().takeLast(10))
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
            test(current)
        } finally {
            fixture?.let { current ->
                rule.runOnIdle { current.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, current.project)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-pro-channel-$role-${System.nanoTime()}.png")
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
                        work.selectedPhotos++
                        work.photo
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        work.destinations++
                        work.output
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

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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProColorRangeOperation
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProColorRangeGestureTest {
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
        val mask get() = requireNotNull(layer.paintedMask)
        val range get() = requireNotNull(mask.colorRange)
    }

    @Test fun realColorRangeAddsSubtractsUpdatesThresholdAndReopensAsEditableMask() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val original = snapshot(work)
        assertEquals(Color.GREEN, canvasPixel(.75f, .25f))

        rule.openProTool("Select")
        tag("pro-color-range-open")
        waitText("Tap the photo to sample an area.")
        tolerance(0f)
        sample(.25f, .25f)
        waitText("1024 pixels selected · 1/8 samples")
        sample(.75f, .25f)
        waitText("3072 pixels selected · 2/8 samples")
        tapText("Subtract samples", scroll = true)
        sample(.75f, .75f)
        waitText("1024 pixels selected · 3/8 samples")
        val draft = snapshot(work)
        assertEquals(original.document, draft.document)
        assertEquals(original.session.history, draft.session.history)

        tapText("Result", scroll = true)
        rule.waitUntil(15_000) { canvasPixel(.25f, .25f) == Color.RED && canvasPixel(.75f, .25f) != Color.GREEN }
        tag("pro-color-range-apply")
        rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.colorRange != null }
        val applied = snapshot(work)
        assertEquals(original.layer.layerId, applied.mask.layerId)
        assertEquals(original.layer.nativePlacementId, applied.mask.placementId)
        assertEquals(ProPixelSize(EDGE, EDGE), applied.mask.source.size)
        val sha = MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) }
        assertEquals(sha, applied.mask.source.sha256)
        assertEquals(source.size.toLong(), applied.mask.source.bytes)
        assertEquals(0, applied.range.settings.tolerance)
        assertEquals(listOf(ProColorRangeOperation.ADD, ProColorRangeOperation.ADD, ProColorRangeOperation.SUBTRACT),
            applied.range.picks.map { it.operation })
        assertEquals(1024, applied.range.selectedPixels)
        assertEquals(original.session.history.undo.size + 1, applied.session.history.undo.size)
        assertEquals(original.document, applied.session.history.undo.last().document)
        assertEquals(original.session.contentRevision + 1L, applied.session.contentRevision)
        assertEquals(original.session.sourceRevision, applied.session.sourceRevision)

        val png = exportPng(work, owned, chooseFormat = true)
        for (row in 0 until EDGE) for (column in 0 until EDGE) {
            val expected = if (row < EDGE / 2 && column < EDGE / 2) Color.RED else 0
            assertEquals("PNG pixel ($column, $row)", expected, png[row * EDGE + column])
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == original.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == applied.document }
        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(applied.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(21, wire.getInt("version"))
        val invalid = JSONObject(wire.toString())
        invalid.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask")
            .getJSONObject("colorRange").getJSONArray("picks").getJSONArray(0).put(2, "SUBTRACT")
        assertNull(ProStore.decode(invalid.toString()))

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
        assertArrayEquals(png, exportPng(work, owned, chooseFormat = true))
        assertEquals(applied.mask.id, snapshot(work).mask.id)
        rule.openProTool("Select")
        tag("pro-color-range-open")
        waitText("1024 pixels selected · 3/8 samples")
        tolerance(100f)
        waitText("0 pixels selected · 3/8 samples")
        tag("pro-color-range-close")
        assertEquals(applied.document, snapshot(work).document)
        assertArrayEquals(source, bytes(work.photo))
        assertEquals(1, work.pickedPhotos)
        assertEquals(2, work.outputPickers)
    }

    private fun sample(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
        }
    }

    private fun tolerance(value: Float) {
        rule.onNodeWithTag("pro-color-range-tolerance").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        rule.waitForIdle()
    }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun canvasPixel(x: Float, y: Float): Int {
        val image = canvas.captureToImage()
        val edge = minOf(image.width, image.height).toFloat()
        val pixelX = (image.width / 2f + (x - .5f) * edge).toInt()
        val pixelY = (image.height / 2f + (y - .5f) * edge).toInt()
        return image.toPixelMap()[pixelX, pixelY].toArgb()
    }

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
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-color-range-gesture-").toFile()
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
                    val pixels = IntArray(EDGE * EDGE) { index ->
                        when {
                            index % EDGE >= EDGE / 2 -> Color.GREEN
                            index / EDGE < EDGE / 2 -> Color.RED
                            else -> Color.BLUE
                        }
                    }
                    bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Color range " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-color-range-$role-${System.nanoTime()}.png")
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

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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProCloneOperationKind
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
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

@RunWith(AndroidJUnit4::class)
class AndroidProContinuousCloneGestureTest {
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
        val record get() = requireNotNull(layer.authoredClone)
    }

    @Test fun realDonorDragCommitsOneCloneStrokeAndReopensExactPixels() = withWork { work, owned ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val original = snapshot(work)
        assertEquals(ProPixelSize(EDGE, EDGE), original.layer.sourceSize)
        assertEquals(TARGET, canvasPixel(.69f, .51f))
        rule.openProTool("Repair")
        rule.onNodeWithTag("pro-continuous-clone").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        pickDonor(.20f, .40f)

        // The provider can replace its bytes without changing the Uri or its dimensions.
        val alternate = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
        try {
            alternate.eraseColor(Color.GREEN)
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use {
                assertTrue(alternate.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            drawStroke(.58f, .40f, .76f, .55f)
            waitText("Could not read the original photo. This stroke was canceled.")
            assertEquals(original.document, snapshot(work).document)
            assertEquals(original.session.history, snapshot(work).session.history)
        } finally {
            alternate.recycle()
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(originalBytes) }
        }

        pickDonor(.20f, .40f)
        drawStroke(.58f, .40f, .76f, .55f)
        rule.waitUntil(15_000) { work.document.value.layers.single().authoredClone != null }
        waitText("1 clone stroke")
        val result = snapshot(work)
        val operation = result.record.recipe.operations.single()
        assertTrue(operation.stroke.destination.points.size > 2)
        assertEquals(.20f, operation.stroke.donor.x, .02f)
        assertEquals(.40f, operation.stroke.donor.y, .02f)
        assertEquals(result.layer.layerId, result.record.target.layerId)
        assertEquals(result.layer.nativePlacementId, result.record.target.placementId)
        assertEquals(original.layer.uri, result.layer.uri)
        assertTrue(result.layer.retouches.isEmpty())
        assertEquals(original.session.history.undo.size + 1, result.session.history.undo.size)
        assertEquals(original.document, result.session.history.undo.last().document)
        assertEquals(original.session.contentRevision + 1L, result.session.contentRevision)
        assertEquals(original.session.sourceRevision, result.session.sourceRevision)

        rule.waitUntil(15_000) { canvasPixel(.69f, .50f) == DONOR }
        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(DONOR, pixels[32 * EDGE + 44])
        assertEquals(TARGET, pixels[11 * EDGE + 55])
        for (row in 0 until EDGE) for (column in 0 until EDGE / 2) {
            assertEquals(DONOR, pixels[row * EDGE + column])
        }
        assertArrayEquals(originalBytes, bytes(work.photo))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == original.document && canvasPixel(.69f, .50f) == TARGET }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == result.document && canvasPixel(.69f, .50f) == DONOR }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(result.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(19, wire.getInt("version"))
        val malformed = JSONObject(wire.toString())
        val strokes = malformed.getJSONArray("layers").getJSONObject(0).getJSONObject("authoredClone")
            .getJSONArray("strokes")
        strokes.getJSONObject(0).put("sha256", "0".repeat(64))
        assertNull(ProStore.decode(malformed.toString()))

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
        assertEquals(operation.id, snapshot(work).record.recipe.operations.single().id)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(originalBytes, bytes(work.photo))
        assertEquals(1, work.pickedPhotos)
        assertEquals(2, work.outputPickers)
    }

    @Test fun seamlessBlendTransfersDonorDetailAndKeepsTheTargetBoundaryAfterNamedOpen() =
        withWork(sourcePixels = ::seamlessPixels) { work, owned ->
            val originalBytes = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val original = snapshot(work)
            rule.openProTool("Repair")
            rule.onNodeWithTag("pro-seamless-blend").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            val donorX = 16.5f / EDGE
            val targetX = 46.5f / EDGE
            val y = 32.5f / EDGE
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                click(center + Offset((donorX - .5f) * edge, (y - .5f) * edge))
            }
            waitText("Paint a small opaque area.", substring = true)
            drawStroke(targetX, y, 50.5f / EDGE, y)
            waitText("Seamless blend applied.")
            val result = snapshot(work)
            val operation = result.record.recipe.operations.single()
            assertEquals(ProCloneOperationKind.SEAMLESS_BLEND, operation.kind)
            assertEquals(ProMaskPoint(donorX, y), operation.stroke.donor)
            assertEquals(ProMaskPoint(targetX, y), operation.stroke.destination.points.first())
            assertEquals(original.layer.layerId, result.record.target.layerId)
            assertEquals(original.layer.nativePlacementId, result.record.target.placementId)
            assertEquals(original.layer.uri, result.layer.uri)
            assertEquals(original.session.history.undo.size + 1, result.session.history.undo.size)
            assertEquals(original.document, result.session.history.undo.last().document)
            assertEquals(original.session.sourceRevision, result.session.sourceRevision)
            assertEquals(original.session.contentRevision + 1L, result.session.contentRevision)

            val expected = seamlessPixels().apply { this[32 * EDGE + 46] = Color.rgb(230, 230, 230) }
            val png = exportPng(work, owned, chooseFormat = true)
            // Donor is 120 against 40. The fixed target edge is 150. The recovered target is 150+80.
            assertEquals(Color.rgb(230, 230, 230), png[32 * EDGE + 46])
            assertEquals(Color.rgb(150, 150, 150), png[32 * EDGE + 47])
            assertEquals(Color.rgb(120, 120, 120), png[32 * EDGE + 16])
            assertArrayEquals(expected, png)
            assertArrayEquals(originalBytes, bytes(work.photo))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == original.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == result.document }
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(result.document, saved.content.document)
            val encoded = ProStore.encode(saved.content.document)
            assertEquals(44, JSONObject(encoded).getInt("version"))
            assertEquals(encoded, ProStore.encode(requireNotNull(ProStore.decode(encoded))))
            assertNull(ProStore.decode(JSONObject(encoded).put("version", 43).toString()))
            assertNull(ProStore.decode(JSONObject(ProStore.encode(original.document)).put("version", 44).toString()))
            val malformed = JSONObject(encoded)
            val stroke = malformed.getJSONArray("layers").getJSONObject(0).getJSONObject("authoredClone")
                .getJSONArray("strokes").getJSONObject(0)
            val argb = java.util.Base64.getDecoder().decode(stroke.getString("argb"))
            argb[0] = 127
            stroke.put("argb", java.util.Base64.getEncoder().encodeToString(argb))
            stroke.put("sha256", java.security.MessageDigest.getInstance("SHA-256").digest(argb)
                .joinToString("") { "%02x".format(it.toInt() and 255) })
            assertNull(ProStore.decode(malformed.toString()))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == result.document && work.session.value.saveTarget.savedRef == saved.project
            }
            waitForEditableCanvas()
            assertEquals(operation, snapshot(work).record.recipe.operations.single())
            assertArrayEquals(expected, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(originalBytes, bytes(work.photo))
        }

    private fun seamlessPixels(): IntArray = IntArray(EDGE * EDGE) { i ->
        val x = i % EDGE
        val y = i / EDGE
        val gray = when {
            x == 16 && y == 32 -> 120
            x == 46 && y == 32 -> 70
            x < EDGE / 2 -> 40
            else -> 150
        }
        Color.rgb(gray, gray, gray)
    }

    private fun pickDonor(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
        }
        waitText("Drag on the photo to clone. Each stroke uses this donor.")
    }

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

    private fun drawStroke(x0: Float, y0: Float, x1: Float, y1: Float) {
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

    private fun withWork(sourcePixels: (() -> IntArray)? = null, test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-authored-clone-gesture-").toFile()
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
                    val pixels = sourcePixels?.invoke() ?: IntArray(EDGE * EDGE) { index ->
                        if (index % EDGE < EDGE / 2) DONOR else TARGET
                    }
                    bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Continuous clone " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-authored-clone-$role-${System.nanoTime()}.png")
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
        val DONOR = Color.RED
        val TARGET = Color.BLUE
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

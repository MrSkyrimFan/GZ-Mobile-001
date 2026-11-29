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

@RunWith(AndroidJUnit4::class)
class AndroidProSampledHealGestureTest {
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
        val record get() = requireNotNull(layer.authoredHeal)
    }

    @Test fun sampledHealTransfersTextureWithoutMovingTheDonorColorAndReopens() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val original = snapshot(work)
        assertEquals(ProPixelSize(EDGE, EDGE), original.layer.sourceSize)
        assertEquals(gray(TARGET), canvasPixel(.69f, .5f))

        rule.openProTool("Repair")
        rule.onNodeWithTag("pro-sampled-heal").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        waitText("Tap the original photo to set a texture donor.")
        canvas.performTouchInput {
            val span = minOf(width, height).toFloat()
            click(center + Offset(-.30f * span, 0f))
        }
        waitText("Drag on the photo to heal with this texture donor.")
        drawStroke(.59f, .50f, .80f, .50f)
        rule.waitUntil(15_000) { work.document.value.layers.single().authoredHeal != null }
        waitText("1 heal stroke")
        val healed = snapshot(work)
        val operation = healed.record.recipe.operations.single()
        assertNull(healed.layer.authoredClone)
        assertTrue(healed.layer.retouches.isEmpty())
        assertEquals(original.layer.layerId, healed.record.target.layerId)
        assertEquals(original.layer.nativePlacementId, healed.record.target.placementId)
        assertEquals(original.layer.uri, healed.layer.uri)
        assertTrue(operation.stroke.destination.points.size > 2)
        assertEquals(original.session.history.undo.size + 1, healed.session.history.undo.size)
        assertEquals(original.document, healed.session.history.undo.last().document)
        assertEquals(original.session.contentRevision + 1L, healed.session.contentRevision)
        assertEquals(original.session.sourceRevision, healed.session.sourceRevision)
        rule.waitUntil(15_000) {
            canvasPixel(.625f, .5f) != gray(TARGET) || canvasPixel(.68f, .5f) != gray(TARGET)
        }

        val pixels = exportPng(work, owned, chooseFormat = true)
        val detail = (40..48).map { Color.red(pixels[32 * EDGE + it]) }
        // The donor's original dark stripes are 72/112. The destination gains texture
        // around its own original 176, and no pixel is replaced with a donor stripe.
        assertTrue(detail.all { it in 150..202 })
        assertTrue(detail.max() - detail.min() >= 12)
        assertTrue(detail.average() in 166.0..186.0)
        assertEquals(gray(TARGET), pixels[8 * EDGE + 44])
        for (row in 0 until EDGE) for (column in 0 until EDGE / 2) {
            assertEquals(gray(donorStripe(column)), pixels[row * EDGE + column])
        }
        assertArrayEquals(source, bytes(work.photo))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == original.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == healed.document }
        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(healed.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(24, wire.getInt("version"))
        val healRecipe = wire.getJSONArray("layers").getJSONObject(0).getJSONObject("authoredHeal")
        assertEquals(operation.id, healRecipe.getJSONArray("strokes").getJSONObject(0).getString("id"))
        healRecipe.getJSONArray("strokes").getJSONObject(0).put("sha256", "0".repeat(64))
        assertNull(ProStore.decode(wire.toString()))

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
        assertEquals(operation.id, snapshot(work).record.recipe.operations.single().id)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(source, bytes(work.photo))
    }


    @Test fun matchedPatchRepairsASmallMarkWithoutChangingItsSourceOrSurroundings() {
        val markX = 43
        val markY = 32
        val clean = IntArray(EDGE * EDGE) { index ->
            val x = index % EDGE
            val y = index / EDGE
            gray(76 + ((x % 16) * 7 + y * 3) % 91)
        }
        val marked = clean.copyOf().apply { this[markY * EDGE + markX] = Color.MAGENTA }
        withWork(inputPixels = marked) { work, owned ->
            val originalBytes = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val original = snapshot(work)
            rule.openProTool("Repair")
            rule.onNodeWithTag("pro-matched-patch").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            waitText("Tap or paint a small object. Nearby texture fills the mark.")
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                click(center + Offset(((markX + .5f) / EDGE - .5f) * edge,
                    ((markY + .5f) / EDGE - .5f) * edge))
            }
            val notices = rule.onAllNodesWithText("No nearby patch fits", substring = true)
            rule.waitUntil(15_000) {
                work.document.value.layers.single().authoredClone != null ||
                    notices.fetchSemanticsNodes().isNotEmpty()
            }
            val applied = snapshot(work)
            val recipe = requireNotNull(applied.layer.authoredClone) { "No patch was committed for matching source texture" }
            val operation = recipe.recipe.operations.single()
            assertEquals(original.layer.layerId, recipe.target.layerId)
            assertEquals(original.layer.nativePlacementId, recipe.target.placementId)
            assertEquals(1, operation.stroke.destination.points.size)
            assertEquals(original.session.history.undo.size + 1, applied.session.history.undo.size)
            assertEquals(original.session.contentRevision + 1L, applied.session.contentRevision)
            assertEquals(original.session.sourceRevision, applied.session.sourceRevision)
            val repaired = exportPng(work, owned, chooseFormat = true)
            val markIndex = markY * EDGE + markX
            assertNotEquals(Color.MAGENTA, repaired[markIndex])
            assertTrue(kotlin.math.abs(Color.red(repaired[markIndex]) - Color.red(clean[markIndex])) <= 3)
            for (i in repaired.indices) {
                val x = i % EDGE
                val y = i / EDGE
                if (kotlin.math.abs(x - markX) > 4 || kotlin.math.abs(y - markY) > 4) {
                    assertEquals("Outside the patch at $x,$y", marked[i], repaired[i])
                }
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
            assertArrayEquals(repaired, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(originalBytes, bytes(work.photo))
        }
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

    private fun withWork(inputPixels: IntArray? = null, test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-sampled-heal-gesture-").toFile()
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
                    val pixels = inputPixels ?: IntArray(EDGE * EDGE) { index ->
                        val column = index % EDGE
                        gray(if (column < EDGE / 2) donorStripe(column) else TARGET)
                    }
                    bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Sampled heal " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-sampled-heal-$role-${System.nanoTime()}.png")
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
        const val TARGET = 176
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
        fun donorStripe(column: Int) = if ((column / 2) % 2 == 0) 72 else 112
        fun gray(level: Int) = Color.rgb(level, level, level)
    }
}

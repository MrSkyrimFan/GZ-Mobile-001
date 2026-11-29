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

import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AndroidProPaintedEffectMaskGestureTest {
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
        val effects get() = requireNotNull(layer.effectStack).effects
        val mask get() = requireNotNull(effects.single { it.kind == ProPixelEffect.THRESHOLD }.paintedMask)
    }

    @Test fun actualFilterMaskPaintsItsOwnEffectInputAndReopensWithLayerMaskAndOrder() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        rule.openProTool("Select")
        drawStroke(.08f, .08f, .92f, .92f)
        tapText("Apply layer mask", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.single().mask != null }

        rule.openProTool("Effects")
        tag("pro-ordered-effects-open")
        tag("pro-effects-add")
        tag("pro-effects-add-invert")
        tag("pro-effects-add")
        tag("pro-effects-add-threshold")
        rule.onNodeWithTag("pro-effects-amount").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.75f)) }
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()?.amount == .75f }
        val ordered = snapshot(work)
        assertEquals(listOf(ProPixelEffect.INVERT, ProPixelEffect.THRESHOLD), ordered.effects.map { it.kind })
        rule.waitUntil(15_000) { canvasPixel(.50f, .50f) == Color.BLACK }

        tag("pro-effect-mask-open")
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()?.paintedMask != null }
        val empty = snapshot(work)
        assertEquals(ordered.session.history.undo.size + 1, empty.session.history.undo.size)
        assertEquals(ordered.document, empty.session.history.undo.last().document)
        assertTrue(empty.mask.coverage.strokes.isEmpty())
        assertNull(empty.effects.first().paintedMask)

        val staleRemove = requireNotNull(rule.onNodeWithTag("pro-effect-mask-remove").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effect-mask-back")
        tag("pro-effect-instance-" + empty.effects.first().id)
        rule.runOnIdle {
            staleRemove()
            assertEquals(empty.document, work.document.value)
            assertEquals(empty.session.history, work.session.value.history)
        }
        tag("pro-effect-instance-" + empty.effects.last().id)
        tag("pro-effect-mask-open")
        drawStroke(.30f, .50f, .67f, .50f)
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()
            ?.paintedMask?.coverage?.strokes?.size == 1 }
        val concealed = snapshot(work)
        assertCheckpoint(empty, concealed)
        assertEquals(ordered.layer.mask, concealed.layer.mask)
        assertNull(concealed.layer.paintedMask)
        assertEquals(ordered.effects.first(), concealed.effects.first())
        assertEquals(empty.mask.id, concealed.mask.id)
        assertEquals(concealed.effects.last().id, concealed.mask.effectId)
        assertEquals(concealed.layer.layerId, concealed.mask.layerId)
        assertEquals(concealed.layer.nativePlacementId, concealed.mask.placementId)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) },
            concealed.mask.source.sha256)
        assertEquals(0, concealed.mask.coverage.strokes.single().target)
        assertTrue(concealed.mask.coverage.strokes.single().points.size > 2)

        // 128 becomes 127 in the preceding invert. Threshold would make it black at .75.
        rule.waitUntil(15_000) { canvasPixel(.50f, .50f) == PRE_THRESHOLD }
        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(PRE_THRESHOLD, pixels[32 * EDGE + 32])
        assertEquals(Color.BLACK, pixels[16 * EDGE + 46])
        assertEquals(0, Color.alpha(pixels[2 * EDGE + 2]))

        tapText("Reveal effect", scroll = true)
        tapCanvas(.50f, .50f)
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()
            ?.paintedMask?.coverage?.strokes?.size == 2 }
        val revealed = snapshot(work)
        assertCheckpoint(concealed, revealed)
        assertEquals(255, revealed.mask.coverage.strokes.last().target)
        rule.waitUntil(15_000) { canvasPixel(.50f, .50f) == Color.BLACK }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == concealed.document && canvasPixel(.50f, .50f) == PRE_THRESHOLD }

        rule.openProTool("Effects")
        tag("pro-ordered-effects-open")
        tag("pro-effect-instance-" + concealed.effects.last().id)
        tag("pro-effects-move-up")
        rule.waitUntil(15_000) {
            work.document.value.layers.single().effectStack?.effects?.firstOrNull()?.id == concealed.effects.last().id &&
                canvasPixel(.72f, .25f) == Color.WHITE
        }
        assertEquals(concealed.mask, snapshot(work).mask)
        assertEquals(concealed.layer.mask, snapshot(work).layer.mask)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == concealed.document && canvasPixel(.72f, .25f) == Color.BLACK }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(concealed.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(22, wire.getInt("version"))
        val invalid = JSONObject(wire.toString())
        invalid.getJSONArray("layers").getJSONObject(0).getJSONObject("effectStack").getJSONArray("instances")
            .getJSONObject(1).getJSONObject("filterMask").put("effect", concealed.effects.first().id)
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
        assertEquals(concealed.mask, snapshot(work).mask)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(source, bytes(work.photo))
        assertEquals(1, work.pickedPhotos)
        assertEquals(2, work.outputPickers)
    }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
    }

    private fun tapCanvas(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
        }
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

    private fun withWork(test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-painted-effect-mask-gesture-").toFile()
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
                    bitmap.eraseColor(Color.rgb(128, 128, 128))
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Effect mask " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-painted-effect-mask-$role-${System.nanoTime()}.png")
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
        val PRE_THRESHOLD = Color.rgb(127, 127, 127)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

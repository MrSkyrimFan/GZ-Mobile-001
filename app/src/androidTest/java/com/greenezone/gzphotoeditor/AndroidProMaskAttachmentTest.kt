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
import com.greenezone.gzphotoeditor.editor.*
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

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString

@RunWith(AndroidJUnit4::class)
class AndroidProMaskAttachmentTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var photoChoice: Uri = photo
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
    }

    @Test fun fixedMaskPaintAndRelinkFollowTheSelectedLayerThroughRealNamedOpen() = withWork { work, owned ->
        val source = bytes(work.photo)
        waitForEditableCanvas()
        val initial = snapshot(work)
        val initialMask = requireNotNull(initial.layer.paintedMask)
        val oldNative = ProStore.encode(initial.document)
        assertEquals(14, JSONObject(oldNative).getInt("version"))
        assertEquals(oldNative, ProStore.encode(requireNotNull(ProStore.decode(oldNative))))

        fun maskDeck() {
            rule.openProTool("Mask")
            tag("pro-mask-target-mask")
        }
        fun pose(): Float = work.document.value.layers.single().x
        fun heldMove(expectedX: Float) {
            rule.openProTool("Transform")
            val old = snapshot(work)
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                down(center)
                moveTo(center + Offset(edge / 8f, 0f))
            }
            assertEquals(old.document, snapshot(work).document)
            assertEquals(old.session.history, snapshot(work).session.history)
            canvas.performTouchInput { up() }
            rule.waitUntil(15_000) { kotlin.math.abs(pose() - expectedX) < .00002f }
            assertEquals(old.session.history.undo.size + 1, snapshot(work).session.history.undo.size)
        }
        maskDeck()
        waitText("Mask follows photo")
        tag("pro-mask-link-toggle")
        waitText("Mask fixed on canvas")
        val fixed = requireNotNull(snapshot(work).layer.paintedMask)
        assertEquals(initialMask, fixed.copy(attachment = null))
        assertEquals(ProMaskArtboardPose(.5f, .5f, 1f, 0f), fixed.attachment?.mask)
        assertEquals(initial.session.history.undo.size + 1, snapshot(work).session.history.undo.size)

        heldMove(.625f)
        val detached = snapshot(work)
        assertEquals(fixed, detached.layer.paintedMask)
        maskDeck()
        tag("pro-mask-view-mask_only")
        rule.waitUntil(15_000) { canvasPixel(.07f, .5f) == Color.WHITE && canvasPixel(.61f, .5f) == Color.BLACK }
        tag("pro-mask-view-overlay")
        rule.waitUntil(15_000) { Color.red(canvasPixel(.61f, .5f)) > 90 }
        tag("pro-mask-view-composite")
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset(-.18f * edge, 0f))
        }
        rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.coverage?.strokes?.size == 1 }
        val painted = snapshot(work)
        val paintedMask = requireNotNull(painted.layer.paintedMask)
        val point = paintedMask.coverage.strokes.single().points.single()
        assertEquals(.32f, point.x, .01f)
        assertEquals(.5f, point.y, .01f)
        assertEquals(fixed.attachment, paintedMask.attachment)
        assertEquals(fixed.id, paintedMask.id)
        val unlinkedPng = exportPng(work, owned, chooseFormat = true)
        assertEquals(0, unlinkedPng[32 * EDGE + 4]) // Outside moved content.
        assertEquals(Color.GREEN, unlinkedPng[32 * EDGE + 12])
        assertEquals(0, unlinkedPng[32 * EDGE + 20]) // New paint in the fixed mask frame.
        assertEquals(Color.GREEN, unlinkedPng[32 * EDGE + 29])
        assertEquals(0, unlinkedPng[32 * EDGE + 36]) // Inside moved content only.
        assertArrayEquals(source, bytes(work.photo))

        maskDeck()
        tag("pro-mask-link-toggle")
        waitText("Mask follows photo")
        val mountedLink = snapshot(work)
        val link = requireNotNull(mountedLink.layer.paintedMask?.attachment)
        assertEquals(.625f, requireNotNull(link.linkedPhoto).x, .00002f)
        assertEquals(paintedMask.copy(attachment = link), mountedLink.layer.paintedMask)
        assertArrayEquals(unlinkedPng, exportPng(work, owned, chooseFormat = false))
        heldMove(.75f)
        val moved = snapshot(work)
        assertEquals(link, moved.layer.paintedMask?.attachment)
        val linkedPng = exportPng(work, owned, chooseFormat = false)
        assertEquals(0, linkedPng[32 * EDGE + 12])
        assertEquals(0, linkedPng[32 * EDGE + 28]) // The same paint follows the new 8 px photo translation.
        assertEquals(Color.GREEN, linkedPng[32 * EDGE + 35])
        assertEquals(0, linkedPng[32 * EDGE + 44])

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == mountedLink.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == moved.document }
        option("Save project")
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextReplacement(work.name)
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(work.name)))
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(moved.document, saved.content.document)
        val native = ProStore.encode(moved.document)
        assertEquals(39, JSONObject(native).getInt("version"))
        assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
        fun reject(change: (JSONObject, JSONObject) -> Unit) {
            val root = JSONObject(native)
            val mask = root.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask")
            change(root, mask)
            assertNull(ProStore.decode(root.toString()))
        }
        reject { root, _ -> root.put("version", 38) }
        reject { _, mask -> mask.remove("attachment") }
        reject { _, mask -> mask.getJSONObject("attachment").put("version", 2) }
        reject { _, mask -> mask.getJSONObject("attachment").put("artboardAspectBits", 2f.toRawBits()) }
        reject { _, mask -> mask.put("placement", "different-placement") }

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
        assertArrayEquals(linkedPng, exportPng(work, owned, chooseFormat = true))
        val reopened = snapshot(work)
        val replacement = media("different-source") { stream ->
            val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            } finally { bitmap.recycle() }
        }.also(owned::add)
        rule.runOnIdle { work.photoChoice = replacement }
        rule.openProTool("Layers")
        tapText("Replace image", scroll = true)
        waitText("This mask belongs to the original photo. Add a new image layer for a different photo.")
        assertEquals(reopened.document, snapshot(work).document)
        assertEquals(reopened.session.history, snapshot(work).session.history)

        maskDeck()
        tag("pro-mask-reset-placement")
        rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.attachment == null }
        val reset = requireNotNull(snapshot(work).layer.paintedMask)
        assertEquals(paintedMask.copy(attachment = null), reset)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == reopened.document }
        assertArrayEquals(source, bytes(work.photo))
    }

    @Test fun fixedMaskPositionChangesOnlyItsCoveragePoseThroughRealNamedReopen() = withWork { work, owned ->
        val original = bytes(work.photo)
        waitForEditableCanvas()
        rule.openProTool("Mask")
        tag("pro-mask-target-mask")
        rule.onNodeWithTag("pro-mask-position-open").assertDoesNotExist()
        tag("pro-mask-link-toggle")
        waitText("Mask fixed on canvas")
        val fixed = snapshot(work)
        val mask = requireNotNull(fixed.layer.paintedMask)
        val attachment = requireNotNull(mask.attachment)

        tag("pro-mask-position-open")
        rule.onNodeWithTag("pro-mask-position-apply").assertIsNotEnabled()
        rule.onNodeWithTag("pro-mask-position-x").performTextReplacement("999")
        rule.onNodeWithTag("pro-mask-position-apply").assertIsNotEnabled()
        rule.onNodeWithTag("pro-mask-position-x").performTextReplacement("75")
        rule.onNodeWithTag("pro-mask-position-apply").assertIsEnabled()
        tapText("Cancel")
        assertEquals(fixed, snapshot(work))

        tag("pro-mask-position-open")
        rule.onNodeWithTag("pro-mask-position-x").performTextReplacement("75")
        rule.onNodeWithTag("pro-mask-position-apply").assertIsDisplayed().assertIsEnabled().performClick()
        val changed = mask.copy(attachment = attachment.copy(mask = attachment.mask.copy(x = .75f)))
        rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask == changed }
        val moved = snapshot(work)
        assertEquals(fixed.layer.copy(paintedMask = changed), moved.layer)
        assertEquals(fixed.session.history.undo.size + 1, moved.session.history.undo.size)

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == fixed.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == moved.document }
        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.TRANSPARENT, pixels[32 * EDGE + 4])
        assertEquals(Color.GREEN, pixels[32 * EDGE + 24])
        assertEquals(Color.GREEN, pixels[32 * EDGE + 40])
        assertEquals(Color.TRANSPARENT, pixels[32 * EDGE + 54])

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val stored = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(moved.document, stored.content.document)
        assertEquals(39, JSONObject(ProStore.encode(moved.document)).getInt("version"))

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == stored.content.document && work.session.value.saveTarget.savedRef == stored.project
        }
        waitForEditableCanvas()
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun nonSquareRelinkUsesOnePhysicalPoseAndKeepsEachMaskOutsideRule() {
        val artboard = ProPixelSize(96, 64)
        val size = ProPixelSize(48, 24)
        val source = ProMaskSourceRef("2".repeat(64), 677L, size)
        val original = document("content://fixture/attached-mask", source, artboard, scale = .6f)
        val layer = original.layers.single()
        val initial = requireNotNull(layer.paintedMask)
        val fixed = requireNotNull(initial.withPhotoLink(layer, artboard.aspect, false))
        val detachedLayer = layer.copy(x = .625f, paintedMask = fixed)
        val linked = requireNotNull(fixed.withPhotoLink(detachedLayer, artboard.aspect, true))
        assertEquals(fixed.attachment?.mask, linked.attachment?.resolve(detachedLayer))
        fun render(value: ProLayer): IntArray {
            val doc = original.copy(layers = listOf(value))
            val bitmap = ProRaster.renderWithLoader(doc, artboard.width, artboard.height, preview = false) { _, _, _ ->
                Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
            }
            return try {
                IntArray(artboard.pixelCount.toInt()).also { bitmap.getPixels(it, 0, artboard.width, 0, 0, artboard.width, artboard.height) }
            } finally { bitmap.recycle() }
        }
        val contentPoint = requireNotNull(ProRaster.maskPreviewProjection(detachedLayer, 96, 64).pointAt(48f, 32f))
        val paintPoint = requireNotNull(ProRaster.maskPreviewProjection(detachedLayer, 96, 64,
            usePhotoMaskPlacement = true).pointAt(48f, 32f))
        // Unrelated Subject/effect guide input repeats the content-centered source position.
        assertEquals(.5f - 12f / 57.6f, contentPoint.x, .00001f)
        assertEquals(.5f, paintPoint.x, .00001f)
        assertEquals(.5f, contentPoint.y, .00001f)
        assertEquals(.5f, paintPoint.y, .00001f)
        assertArrayEquals(render(detachedLayer), render(detachedLayer.copy(paintedMask = linked)))
        val turned = detachedLayer.copy(x = .6875f, scale = 1.2f, rotationDegrees = 90f, paintedMask = linked)
        val pose = requireNotNull(linked.attachment).resolve(turned)
        assertEquals(.6875f, pose.x, .000001f)
        assertEquals(.125f, pose.y, .000001f)
        assertEquals(1.2f, pose.scale, .000001f)
        assertEquals(90f, pose.rotationDegrees, .000001f)
        val moved = render(turned)
        assertEquals(Color.GREEN, moved[4 * artboard.width + 66])
        assertEquals(0, moved[14 * artboard.width + 66])
        val frozenAgain = requireNotNull(linked.withPhotoLink(turned, artboard.aspect, false))
        assertEquals(pose, frozenAgain.attachment?.mask)
        assertArrayEquals(moved, render(turned.copy(paintedMask = frozenAgain)))

        val stationed = ProPaintedMaskAttachment(artboard.aspect, ProMaskArtboardPose(.5f, .5f, .5f, 0f))
        val mark = ProMaskStroke(listOf(ProMaskPoint(.97f, .5f)), .3f, 0)
        val paintOnly = initial.copy(subject = null, coverage = ProMaskCoverage(listOf(mark)), attachment = stationed)
        val cutout = initial.copy(attachment = stationed)
        val imported = paintOnly.copy(coverage = ProMaskCoverage(),
            importedPixelMask = ProImportedPixelMask(size, 255, ByteArray(size.pixelCount.toInt())))
        for ((mask, outside) in listOf(paintOnly to Color.GREEN, cutout to 0, imported to Color.GREEN)) {
            val pixels = render(layer.copy(x = .75f, scale = .5f, paintedMask = mask))
            assertEquals(outside, pixels[32 * artboard.width + 74])
            assertEquals(0, pixels[32 * artboard.width + 69])
        }

        assertFalse(ProMath.valid(original.copy(layers = listOf(turned.copy(
            advancedPrecision = ProPrecisionTransform(scaleX = .8))))))
        assertFalse(ProMath.valid(original.copy(layers = listOf(turned),
            canvasSize = ProPixelSize(64, 64))))
        assertFalse(ProMath.valid(original.copy(layers = listOf(turned.copy(
            sourceSize = ProPixelSize(96, 48))))))
        assertTrue(ProMath.valid(original.copy(layers = listOf(turned.copy(
            paintedMask = linked.copy(attachment = null))))))
    }

    private fun document(uri: String, source: ProMaskSourceRef, canvas: ProPixelSize, scale: Float = 1f): ProDocument {
        val identity = UUID.randomUUID().toString()
        val placement = "mask-photo-placement"
        val basis = ProSubjectBasis(identity, placement, source)
        val guide = ProSubjectHint(UUID.randomUUID().toString(), ProSubjectHintKind.KEEP,
            listOf(ProMaskPoint(.2f, .5f)), .025f)
        val samples = ByteArray(source.size.pixelCount.toInt()) { index ->
            if (index % source.size.width < source.size.width / 2) -1 else 0
        }
        val subject = ProSubjectMatte(ProSubjectMask.restore(basis, source.size, samples),
            ProSubjectGuidance(basis, listOf(guide)))
        val mask = ProPaintedMask(UUID.randomUUID().toString(), identity, placement, source, subject = subject)
        val layer = ProLayer(uri, name = "Source photo", aspect = source.size.aspect, sourceSize = source.size,
            layerId = identity, scale = scale, sourcePlacement = ProSourcePlacement(placement, .5f, .5f, scale),
            paintedMask = mask)
        return ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = canvas)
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
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-mask-attachment-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val photo = media("source") { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
                try { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) }
                finally { bitmap.recycle() }
            }.also { owned += it }
            val current = Work(context, photo, "Mask placement " + System.nanoTime().toString().takeLast(10))
            val source = ProMaskSource.open(context, photo, EDGE, (EDGE * EDGE).toLong())
            source.bitmap.recycle()
            current.document.value = document(photo.toString(), source.source, ProPixelSize(EDGE, EDGE))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-mask-attachment-$role-${System.nanoTime()}.png")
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
                        work.photoChoice
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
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

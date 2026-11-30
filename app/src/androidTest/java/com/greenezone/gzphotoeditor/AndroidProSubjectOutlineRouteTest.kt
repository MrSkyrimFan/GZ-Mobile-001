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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AndroidProSubjectOutlineRouteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val size = ProPixelSize(64, 64)

    private class Work(initial: ProDocument) {
        val document = mutableStateOf(initial)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true, entryDocument = initial, resetDocument = initial))
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
    }

    @Test
    fun vectorNodesAndLinkedSubjectOutlineSurviveAtomicUndoAndNativeReopen() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-subject-outline-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        var uri: Uri? = null
        var mounted: Work? = null
        try {
            val photoUri = source().also { uri = it }
            val originalBytes = bytes(photoUri)
            val photo = ProImageGeometry.recordImport(ProLayer(photoUri.toString(), name = "Subject photo", layerId = id(1)),
                size, placementId = id(5))
            val knots = listOf(ProGeometryPoint(.15, .15), ProGeometryPoint(.85, .15),
                ProGeometryPoint(.85, .85), ProGeometryPoint(.15, .85)).mapIndexed { index, point ->
                ProCubicNode(id(11 + index), point)
            }
            val guide = ProCubicPath(id(3), id(2), size, listOf(ProCubicContour(id(4), true, knots)),
                ProVectorStyle(fillArgb = Color.BLUE))
            val guideLayer = ProLayer("", name = "Tracing guide", kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = guide)
            val initial = ProDocument(listOf(photo, guideLayer), background = ProBackground.TRANSPARENT, canvasSize = size)
            val work = Work(initial).also { mounted = it }
            mount(work, storage)

            rule.selectProLayer("Tracing guide")
            rule.openProTool("Shapes")
            tag("pro-cubic-edit-nodes")
            tag("pro-cubic-split-next")
            rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath?.contours?.single()?.nodes?.size == 5 }
            val split = rule.runOnIdle { requireNotNull(work.document.value.layers.last().cubicPath) }
            assertEquals(guide.id, split.id)
            assertEquals(knots.map { it.id }, split.contours.single().nodes.filter { it.id in knots.map { node -> node.id } }.map { it.id })
            assertEquals(ProGeometryPoint(.5, .15), split.contours.single().nodes[1].anchor)
            assertEquals(listOf(Color.GREEN, Color.BLUE), samples(storage, rule.runOnIdle { work.document.value }))

            tag("pro-cubic-remove-node")
            rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath == guide }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath == split }

            rule.selectProLayer("Subject photo")
            rule.openProTool("Subject")
            waitEnabled("pro-subject-outline-open")
            tag("pro-subject-outline-open")
            waitText("Trace subject with a path")
            tag("pro-subject-outline-guide-${id(2)}")
            waitEnabled("pro-subject-outline-apply")
            val before = rule.runOnIdle { work.document.value to work.session.value.history }
            touch("Cancel")
            assertEquals(before.first, rule.runOnIdle { work.document.value })
            assertEquals(before.second, rule.runOnIdle { work.session.value.history })

            tag("pro-subject-outline-open")
            tag("pro-subject-outline-guide-${id(2)}")
            waitEnabled("pro-subject-outline-apply")
            tag("pro-subject-outline-apply", scroll = false)
            waitText("Linked outline mask applied.")
            val committed = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(before.second.undo.size + 1, committed.second.undo.size)
            assertEquals(before.first, committed.second.undo.last().document)
            val subject = committed.first.layers.first()
            assertEquals(photo, subject.copy(compoundMask = null))
            assertEquals(id(1), subject.compoundMask?.attachment?.layerId)
            assertEquals(photo.nativePlacementId, subject.compoundMask?.attachment?.placementId)
            assertEquals(split, committed.first.layers.last().cubicPath)
            assertFalse(committed.first.layers.last().visible)
            assertEquals(listOf(Color.TRANSPARENT, Color.GREEN), samples(storage, committed.first))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == before.first }
            assertEquals(listOf(Color.GREEN, Color.BLUE), samples(storage, rule.runOnIdle { work.document.value }))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == committed.first }
            option("Save project")
            rule.onNode(hasSetTextAction()).performTextReplacement("Subject outline fixture")
            touch("Save")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, "Subject outline fixture"))
            assertEquals(committed.first, saved.content.document)

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            touch("Subject outline fixture", scroll = true)
            rule.waitUntil(15_000) { work.document.value == committed.first }
            assertEquals(listOf(Color.TRANSPARENT, Color.GREEN), samples(storage, rule.runOnIdle { work.document.value }))
            rule.openProTool("Subject")
            tag("pro-subject-outline-open")
            tag("pro-subject-outline-guide-${id(2)}")
            waitText("This outline is already applied.")
            rule.onNodeWithTag("pro-subject-outline-apply").assertIsNotEnabled()
            touch("Cancel")
            assertEquals(committed.first, rule.runOnIdle { work.document.value })
            assertArrayEquals(originalBytes, bytes(photoUri))
        } finally {
            mounted?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            uri?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun guidedCutoutRetainsAnUnmarkedTranslucentStrandAndHoleThroughNamedReopen() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-guided-strand-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var mounted: Work? = null
        try {
            val body = Color.rgb(224, 32, 64)
            val strand = Color.argb(128, 224, 32, 64)
            val backdrop = Color.GREEN
            val input = source { x, y ->
                when {
                    x in 20..24 && y in 24..28 -> Color.TRANSPARENT
                    x in 8..29 && y in 18..46 -> body
                    x in 30..45 && y == 32 -> strand
                    else -> backdrop
                }
            }.also(owned::add)
            val sentinel = byteArrayOf(31, 47, 59, 71)
            val output = media("guided-strand-out") { it.write(sentinel) }.also(owned::add)
            val original = bytes(input)
            val decodedSource = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
            try {
                assertEquals(128, Color.alpha(decodedSource.getPixel(42, 32)))
                assertEquals(backdrop, decodedSource.getPixel(42, 31))
                assertEquals(0, Color.alpha(decodedSource.getPixel(22, 26)))
                assertEquals(body, decodedSource.getPixel(16, 36))
            } finally { decodedSource.recycle() }
            val photo = ProImageGeometry.recordImport(
                ProLayer(input.toString(), name = "Strand photo", layerId = id(31)), size, placementId = id(32))
            val initial = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
            val work = Work(initial).also { mounted = it }
            mount(work, storage, destination(output))

            rule.openProTool("Subject")
            waitEnabled("pro-subject-keep")
            fun guide(from: Int, to: Int, row: Int) {
                rule.onNodeWithTag("pro-canvas").assertIsDisplayed().performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    fun position(x: Int) = center + Offset(
                        ((x + .5f) / size.width - .5f) * edge,
                        ((row + .5f) / size.height - .5f) * edge
                    )
                    swipe(position(from), position(to))
                }
            }
            guide(12, 22, 36)
            waitEnabled("pro-subject-undo-guide")
            tag("pro-subject-remove")
            guide(51, 59, 32)
            waitEnabled("pro-subject-run")
            tag("pro-subject-run")
            waitEnabled("pro-subject-apply")
            tag("pro-subject-before")
            rule.onNodeWithTag("pro-subject-before").assertIsSelected()
            tag("pro-subject-after")
            rule.onNodeWithTag("pro-subject-after").assertIsSelected()
            waitEnabled("pro-subject-apply")
            tag("pro-subject-apply")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().paintedMask?.subject != null &&
                    work.session.value.history.undo.lastOrNull()?.document == initial
            }
            val applied = rule.runOnIdle { work.document.value }
            val matte = requireNotNull(applied.layers.single().paintedMask?.subject)
            assertEquals(photo.layerId, matte.mask.basis.layerId)
            assertEquals(photo.nativePlacementId, matte.mask.basis.placementId)
            assertEquals(size, matte.mask.sampleSize)
            assertEquals(listOf(ProSubjectHintKind.KEEP, ProSubjectHintKind.REMOVE), matte.guidance.hints.map { it.kind })
            val (keep, remove) = matte.guidance.hints
            assertTrue(keep.radius < .05f && keep.points.all { it.x < .45f && it.y > .50f })
            assertTrue(remove.radius < .05f && remove.points.all { it.x > .75f })
            // The guide lies inside the body. The solver supplies the distant 1-pixel strand and the hole.
            assertEquals(255, matte.mask.coverageAt(42, 32))
            assertEquals(0, matte.mask.coverageAt(42, 31))
            assertEquals(0, matte.mask.coverageAt(22, 26))
            assertEquals(255, matte.mask.coverageAt(16, 36))
            assertEquals(original.size.toLong(), matte.mask.basis.source.bytes)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, matte.mask.basis.source.sha256)

            val name = "Guided translucent strand"
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == name }
            val saved = requireNotNull(ProStore.loadNamed(storage, name))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            touch(name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }

            option("Export image…")
            touch("JPEG · JPG  ▾")
            touch("PNG · Lossless")
            touch("Save PNG")
            rule.waitUntil(15_000) {
                val data = bytes(output)
                data.size > sentinel.size && data.takeLast(PNG_END.size) == PNG_END &&
                    PendingExportJournal(storage.filesDir).read(ExportWorkspace.PRO) == null
            }
            val export = bytes(output)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(export, 0, export.size))
            try {
                assertEquals(size.width, decoded.width)
                assertEquals(size.height, decoded.height)
                val strandPixel = decoded.getPixel(42, 32)
                assertEquals(128, Color.alpha(strandPixel))
                assertEquals(224.0, Color.red(strandPixel).toDouble(), 1.0)
                assertEquals(32.0, Color.green(strandPixel).toDouble(), 1.0)
                assertEquals(64.0, Color.blue(strandPixel).toDouble(), 1.0)
                assertEquals(0, Color.alpha(decoded.getPixel(42, 31)))
                assertEquals(0, Color.alpha(decoded.getPixel(22, 26)))
                assertEquals(body, decoded.getPixel(16, 36))
            } finally { decoded.recycle() }

            for ((background, expected) in listOf(
                ProBackground.BLACK to Color.rgb(112, 16, 32),
                ProBackground.WHITE to Color.rgb(239, 143, 159)
            )) {
                val rendered = ProRaster.renderBoundSources(storage, applied.copy(background = background),
                    size.width, size.height, preview = false)
                try {
                    val pixel = rendered.getPixel(42, 32)
                    assertEquals(255, Color.alpha(pixel))
                    assertEquals(Color.red(expected).toDouble(), Color.red(pixel).toDouble(), 1.0)
                    assertEquals(Color.green(expected).toDouble(), Color.green(pixel).toDouble(), 1.0)
                    assertEquals(Color.blue(expected).toDouble(), Color.blue(pixel).toDouble(), 1.0)
                    assertEquals(background.argb, rendered.getPixel(42, 31))
                    assertEquals(background.argb, rendered.getPixel(22, 26))
                } finally { rendered.recycle() }
            }
            assertArrayEquals(original, bytes(input))
        } finally {
            mounted?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun mount(work: Work, environment: Context, picker: ActivityResultRegistryOwner? = null) {
        val registryOwner = picker ?: rule.activity
        rule.setContent {
            if (work.mounted.value) key(work.generation.intValue) {
                CompositionLocalProvider(LocalContext provides environment,
                    LocalActivityResultRegistryOwner provides registryOwner) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(
                            document = work.document.value, onDocument = { work.document.value = it },
                            onBack = {}, onSwitch = {}, session = work.session.value,
                            onSession = { work.session.value = it }
                        )
                    }
                }
            }
        }
    }

    private fun source(pixel: ((Int, Int) -> Int)? = null): Uri = media("source") { stream ->
        val image = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            if (pixel == null) image.eraseColor(Color.GREEN)
            else {
                val colors = IntArray(size.width * size.height) { i -> pixel(i % size.width, i / size.width) }
                image.setPixels(colors, 0, size.width, 0, 0, size.width, size.height)
            }
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
        } finally { image.recycle() }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-outline-$role-${System.nanoTime()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun destination(uri: Uri) = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val request = input as Intent
                check(request.action == Intent.ACTION_CREATE_DOCUMENT && request.type == "image/png")
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun samples(env: Context, doc: ProDocument): List<Int> {
        val image = ProRaster.renderBoundSources(env, doc, size.width, size.height, preview = false)
        val png = try {
            ByteArrayOutputStream().also { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        return try { listOf(decoded.getPixel(4, 4), decoded.getPixel(32, 32)) } finally { decoded.recycle() }
    }

    private fun waitEnabled(value: String) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithTag(value).fetchSemanticsNodes().singleOrNull()?.let {
                !it.config.contains(SemanticsProperties.Disabled)
            } == true
        }
    }

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label).assertIsEnabled().performTouchInput { click(center) }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun tag(value: String, scroll: Boolean = true) {
        val item = rule.onNodeWithTag(value)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val item = rule.onNodeWithText(label)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String) =
        rule.waitUntil(15_000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }

    private fun id(n: Int) = "80000000-0000-4000-8000-" + n.toString().padStart(12, '0')

    private companion object {
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

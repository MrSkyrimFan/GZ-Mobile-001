package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.file.Files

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

    private fun mount(work: Work, environment: Context) {
        rule.setContent {
            if (work.mounted.value) key(work.generation.intValue) {
                CompositionLocalProvider(LocalContext provides environment) {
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

    private fun source(): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-outline-${System.nanoTime()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            val image = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.GREEN)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { image.recycle() }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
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
}

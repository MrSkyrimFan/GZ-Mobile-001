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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class AndroidProLiquifyShapeRouteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val size = ProPixelSize(96, 96)

    private class Work(initial: ProDocument) {
        val document = mutableStateOf(initial)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true, entryDocument = initial, resetDocument = initial))
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
    }

    @Test
    fun tapReshapeAndFreezeOverlayKeepTheSameSourceHistoryAndNativeOutput() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-liquify-modes-").toFile()
        val environment = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        var sourceUri: Uri? = null
        var live: Work? = null
        try {
            val uri = fixture().also { sourceUri = it }
            val originalBytes = read(uri)
            val photo = ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = "Reshape original", layerId = "92000000-0000-4000-8000-000000000001"),
                size, placementId = "92000000-0000-4000-8000-000000000002"
            )
            val initial = ProDocument(listOf(photo), canvasSize = size, background = ProBackground.TRANSPARENT)
            val original = pixels(environment, initial)
            val work = Work(initial).also { live = it }
            mount(work, environment)
            rule.openProTool("Subject")
            enterLiquify()
            tag("pro-liquify-mode-shrink")
            dab()
            waitModes(work, listOf(ProLiquifyMode.SHRINK))
            val shrink = rule.runOnIdle { work.document.value }
            assertTrue(Color.alpha(original[47 * 96 + 53]) > 100)
            assertEquals(Color.TRANSPARENT, pixels(environment, shrink)[47 * 96 + 53])
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial }

            enterLiquify()
            tag("pro-liquify-mode-freeze")
            val canvasBase = canvasCenter()
            dab()
            waitModes(work, listOf(ProLiquifyMode.FREEZE))
            val frozen = rule.runOnIdle { work.document.value to work.session.value.history }
            assertArrayEquals(original, pixels(environment, frozen.first))
            rule.waitUntil(15_000) { Color.blue(canvasCenter()) > Color.blue(canvasBase) + 60 }
            tag("pro-liquify-protection-overlay")
            rule.waitUntil(15_000) { canvasCenter() == canvasBase }
            tag("pro-liquify-protection-overlay")
            rule.waitUntil(15_000) { Color.blue(canvasCenter()) > Color.blue(canvasBase) + 60 }

            tag("pro-liquify-mode-expand")
            dab()
            waitText("This brush did not change Liquify here.")
            assertEquals(frozen, rule.runOnIdle { work.document.value to work.session.value.history })

            tag("pro-liquify-mode-thaw")
            dab()
            waitModes(work, listOf(ProLiquifyMode.FREEZE, ProLiquifyMode.THAW))
            val thawed = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(frozen.second.undo.size + 1, thawed.second.undo.size)
            assertArrayEquals(original, pixels(environment, thawed.first))
            rule.waitUntil(15_000) { canvasCenter() == canvasBase }

            tag("pro-liquify-mode-expand")
            dab()
            waitModes(work, listOf(ProLiquifyMode.FREEZE, ProLiquifyMode.THAW, ProLiquifyMode.EXPAND))
            val expanded = rule.runOnIdle { work.document.value to work.session.value.history }
            val rendered = pixels(environment, expanded.first)
            assertEquals(thawed.second.undo.size + 1, expanded.second.undo.size)
            assertEquals(thawed.first, expanded.second.undo.last().document)
            assertEquals(Color.TRANSPARENT, original[47 * 96 + 54])
            assertTrue(Color.alpha(rendered[47 * 96 + 54]) > 80)
            assertEquals(255, Color.red(rendered[47 * 96 + 54]))
            assertEquals(0, Color.green(rendered[47 * 96 + 54]))
            assertEquals(original[47 * 96 + 80], rendered[47 * 96 + 80])
            val record = requireNotNull(expanded.first.layers.single().liquify)
            assertEquals(photo.layerId, record.layerId)
            assertEquals(photo.nativePlacementId, record.placementId)
            assertEquals(NativeWorkFiles.digest(originalBytes), record.source.sha256)
            assertEquals(photo, expanded.first.layers.single().copy(liquify = null))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == thawed.first }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == expanded.first }
            option("Save project")
            rule.onNode(hasSetTextAction()).performTextReplacement("Liquify shape fixture")
            touch("Save")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(environment, "Liquify shape fixture"))
            assertEquals(27, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            assertEquals(expanded.first, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            touch("Liquify shape fixture", scroll = true)
            rule.waitUntil(15_000) { work.document.value == expanded.first }
            assertArrayEquals(rendered, pixels(environment, rule.runOnIdle { work.document.value }))
            assertArrayEquals(originalBytes, read(uri))
        } finally {
            live?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            sourceUri?.let { resolver.delete(it, null, null) }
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

    private fun fixture(): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-liquify-modes-${System.nanoTime()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            val original = IntArray(size.width * size.height) { liquifyModeSourcePixel(it % size.width, it / size.width) }
            val image = Bitmap.createBitmap(original, size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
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

    private fun pixels(env: Context, document: ProDocument): IntArray {
        val bitmap = ProRaster.renderBoundSources(env, document, size.width, size.height, preview = false)
        val png = try {
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        try {
            return IntArray(size.width * size.height).also { decoded.getPixels(it, 0, size.width, 0, 0, size.width, size.height) }
        } finally { decoded.recycle() }
    }

    private fun enterLiquify() {
        tag("pro-liquify-open")
        waitText("Liquify · Reshape original")
        rule.waitUntil(15_000) {
            rule.onAllNodesWithTag("pro-liquify-mode-push").fetchSemanticsNodes().singleOrNull()?.let {
                !it.config.contains(SemanticsProperties.Disabled)
            } == true
        }
    }

    private fun canvasCenter(): Int {
        val image = canvas.captureToImage()
        return image.toPixelMap()[image.width / 2, image.height / 2].toArgb()
    }

    private fun waitModes(work: Work, expected: List<ProLiquifyMode>) = rule.waitUntil(15_000) {
        work.document.value.layers.singleOrNull()?.liquify?.strokes?.map { it.mode } == expected
    }

    private fun read(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun dab() = canvas.performTouchInput { click(center) }

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label).assertIsEnabled().performTouchInput { click(center) }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun tag(value: String) {
        val item = rule.onNodeWithTag(value)
        item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val item = rule.onNodeWithText(label)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String) =
        rule.waitUntil(15_000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
}

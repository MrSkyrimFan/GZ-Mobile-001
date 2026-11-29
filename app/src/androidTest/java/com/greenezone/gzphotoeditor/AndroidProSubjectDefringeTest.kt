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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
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
class AndroidProSubjectDefringeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver
    private val size = ProPixelSize(64, 64)

    @Test
    fun ownedDefringePreviewsCancelsExportsAndSurvivesNamedReopen() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-defringe-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val name = "Defringe " + System.nanoTime().toString().takeLast(10)
        val owned = mutableListOf<Uri>()
        var hasContent = false
        try {
            val source = media("source") { out ->
                sourceBitmap().useBitmap { check(it.compress(Bitmap.CompressFormat.PNG, 100, out)) }
            }.also(owned::add)
            val output = media("out") { it.write(byteArrayOf(11, 23, 37, 59)) }.also(owned::add)
            val sourceBytes = bytes(source)
            val verified = ProMaskSource.open(context, source, size.edge, size.pixelCount)
            verified.bitmap.recycle()
            val initial = document(source.toString(), verified.source)
            val baseline = ProRaster.renderOutput(context, initial, size, preview = false).useBitmap { it.getPixel(31, 32) }
            assertEquals(128, Color.alpha(baseline))
            assertTrue(Color.red(baseline) >= 253 && Color.blue(baseline) >= 253)
            val live = mutableStateOf(initial)
            val session = mutableStateOf(ProWorkspaceSession())
            val picker = destination(output)
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            hasContent = true
            rule.openProTool("Subject")
            awaitEnabled("pro-subject-defringe-open")
            tapTag("pro-subject-defringe-open")
            awaitEnabled("pro-subject-defringe-apply")
            tapTag("pro-subject-defringe-before")
            rule.onNodeWithTag("pro-subject-defringe-before").assertIsSelected()
            rule.onNodeWithTag("pro-subject-defringe-apply").assertIsNotEnabled()
            tapTag("pro-subject-defringe-after")
            rule.onNodeWithTag("pro-subject-defringe-after").assertIsSelected()
            tapTag("pro-subject-defringe-cancel")
            rule.runOnIdle {
                assertEquals(initial, live.value)
                assertFalse(session.value.history.undo.isNotEmpty())
            }

            awaitEnabled("pro-subject-defringe-open")
            tapTag("pro-subject-defringe-open")
            awaitEnabled("pro-subject-defringe-apply")
            tapTag("pro-subject-defringe-apply")
            waitText("Subject edge cleaned.")
            val edited = rule.runOnIdle {
                assertTrue(session.value.history.undo.isNotEmpty())
                val result = live.value
                val previous = checkNotNull(initial.layers.single().paintedMask)
                val current = checkNotNull(result.layers.single().paintedMask)
                assertEquals(previous, current.copy(subject = current.subject?.copy(defringe = null)))
                assertEquals(ProSubjectDefringe(), current.subject?.defringe)
                result
            }

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 64 × 64.", substring = true)
            rule.waitUntil(15_000) {
                PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null
            }
            requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream)).useBitmap { png ->
                assertEquals(size.width, png.width)
                assertEquals(size.height, png.height)
                val fringe = png.getPixel(31, 32)
                assertEquals(Color.alpha(baseline), Color.alpha(fringe))
                assertTrue(Color.green(fringe) >= 251 && Color.red(fringe) <= 3 && Color.blue(fringe) <= 3)
                assertEquals(Color.GREEN, png.getPixel(29, 32))
                assertEquals(0, png.getPixel(40, 32))
            }

            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == initial }
            rule.runOnIdle { assertFalse(session.value.history.undo.isNotEmpty()) }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == edited }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(edited, saved.content.document)
            assertEquals(28, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(name, scroll = true)
            rule.waitUntil(15_000) { live.value == edited && session.value.saveTarget.savedRef == saved.project }
            assertArrayEquals(sourceBytes, bytes(source))
        } finally {
            if (hasContent) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, name)
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun strictNativeRecordAndPaintedCoverageLimitWhichPixelsCanDonateColor() {
        val initial = document("content://subject-defringe/fixture", ProMaskSourceRef("a".repeat(64), 419L, size))
        val layer = initial.layers.single()
        val painted = requireNotNull(layer.paintedMask)
        val subject = requireNotNull(painted.subject)
        val legacy = ProStore.encode(initial)
        val oldWire = JSONObject(legacy)
        assertEquals(14, oldWire.getInt("version"))
        assertEquals(1, record(oldWire).getInt("version"))
        assertEquals(legacy, ProStore.encode(requireNotNull(ProStore.decode(legacy))))

        val updated = subject.copy(defringe = ProSubjectDefringe(1, 100))
        val eligible = painted.copy(subject = updated)
        val edited = initial.copy(layers = listOf(layer.copy(paintedMask = eligible)))
        val wire = ProStore.encode(edited)
        assertEquals(28, JSONObject(wire).getInt("version"))
        assertEquals(edited, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertEquals(2, record(JSONObject(wire)).getInt("version"))
        fun reject(mutate: (JSONObject) -> Unit) {
            val invalid = JSONObject(wire)
            mutate(invalid)
            assertNull(ProStore.decode(invalid.toString()))
        }
        reject { it.put("version", 27) }
        reject { record(it).put("version", 1) }
        reject { record(it).getJSONObject("defringe").put("radiusPx", 1.5) }
        reject { record(it).getJSONObject("defringe").put("strength", 101) }
        reject { record(it).remove("defringe") }
        assertNull(ProStore.decode(oldWire.put("version", 28).toString()))

        sourceBitmap().useBitmap { source ->
            val cleaned = ProSubjectDefringeRaster.render(source, eligible, updated) {}
            assertNotSame(source, cleaned)
            cleaned.useBitmap { assertTrue(Color.green(it.getPixel(31, 32)) >= 253) }
            val concealDonor = ProMaskStroke(listOf(ProMaskPoint(30.5f / 64, 32.5f / 64)), .01f, 0)
            val corrected = eligible.copy(coverage = ProMaskCoverage(listOf(concealDonor)))
            val remaining = ProSubjectDefringeRaster.render(source, corrected, updated) {}
            assertNotSame(source, remaining)
            remaining.useBitmap {
                assertEquals(Color.MAGENTA, it.getPixel(31, 32))
                assertTrue(Color.green(it.getPixel(31, 34)) >= 253)
            }
            assertEquals(Color.MAGENTA, source.getPixel(31, 32))
        }
    }

    private fun document(uri: String, source: ProMaskSourceRef): ProDocument {
        val basis = ProSubjectBasis(id(1), "source-placement", source)
        val guide = ProSubjectHint(id(2), ProSubjectHintKind.KEEP, listOf(ProMaskPoint(.3f, .5f)), .02f)
        val samples = ByteArray(size.pixelCount.toInt()) { i ->
            when (i % size.width) {
                in 0..30 -> -1
                31 -> 128.toByte()
                else -> 0
            }
        }
        val matte = ProSubjectMatte(ProSubjectMask.restore(basis, size, samples),
            ProSubjectGuidance(basis, listOf(guide)))
        val mask = ProPaintedMask(id(3), basis.layerId, basis.placementId, source, subject = matte)
        val layer = ProLayer(uri, name = "Subject portrait", aspect = 1f, sourceSize = size, layerId = basis.layerId,
            sourcePlacement = ProSourcePlacement(basis.placementId, .5f, .5f, 1f), paintedMask = mask)
        return ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun sourceBitmap(): Bitmap =
        Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply {
            val pixels = IntArray(size.pixelCount.toInt()) { if (it % size.width <= 30) Color.GREEN else Color.MAGENTA }
            setPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
        }

    private inline fun <T> Bitmap.useBitmap(block: (Bitmap) -> T): T = try { block(this) } finally { recycle() }

    private fun id(value: Int): String = "91300000-0000-4000-8000-" + value.toString().padStart(12, '0')
    private fun record(root: JSONObject): JSONObject =
        root.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask").getJSONObject("subject")

    private fun awaitEnabled(tag: String) = rule.waitUntil(15_000) {
        rule.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapTag(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun waitText(text: String, substring: Boolean = false) = rule.waitUntil(15_000) {
        rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapText(text: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(text, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun option(text: String) {
        tapText("Options")
        tapText(text, scroll = true)
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-defringe-$role-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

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
}

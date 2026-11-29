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
import androidx.compose.ui.semantics.SemanticsActions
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
class AndroidProBackdropGradientTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val size = ProPixelSize(64, 64)
    private val resolver get() = rule.activity.contentResolver

    @Test
    fun subjectGradientUsesEditableStopsAndAngleThroughActualPngUndoAndNamedReopen() {
        val activity = rule.activity
        val root = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-backdrop-gradient-").toFile()
        val files = File(root, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = root
        }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val owned = mutableListOf<Uri>()
        val name = "Portrait gradient " + System.nanoTime().toString().takeLast(8)
        var composed = false
        try {
            val source = media("portrait") { out ->
                val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.MAGENTA)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally { bitmap.recycle() }
            }.also(owned::add)
            val output = media("output") { it.write(byteArrayOf(12, 34, 56, 78)) }.also(owned::add)
            val bytes = original(source)
            val checked = ProMaskSource.open(context, source, size.edge, size.pixelCount)
            checked.bitmap.recycle()
            val initial = subjectDocument(source.toString(), checked.source)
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
            composed = true
            openGradient()
            tapTag("pro-gradient-vertical")
            tapTag("pro-gradient-cancel")
            rule.runOnIdle {
                assertEquals(initial, live.value)
                assertTrue(session.value.history.undo.isEmpty())
            }

            tapTag("pro-subject-background-gradient")
            tapTag("pro-gradient-vertical")
            val newer = initial.copy(background = ProBackground.BLACK)
            rule.runOnIdle { live.value = newer }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithTag("pro-gradient-apply").fetchSemanticsNodes().isEmpty() &&
                    rule.onAllNodesWithTag("pro-subject-background-gradient").fetchSemanticsNodes().isNotEmpty()
            }
            rule.runOnIdle {
                assertEquals(newer, live.value)
                assertTrue(session.value.history.undo.isEmpty())
                live.value = initial
            }

            tapTag("pro-subject-background-gradient")
            waitText("Direction · 0°")
            tapTag("pro-gradient-vertical")
            chooseStopColor("Red")
            tapTag("pro-gradient-end")
            chooseStopColor("Blue")
            rule.onNodeWithTag("pro-gradient-opacity").performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
            tapTag("pro-gradient-apply")
            waitText("Background gradient set.")
            val authored = rule.runOnIdle {
                val document = live.value
                assertEquals(1, session.value.history.undo.size)
                assertEquals(initial.layers.single(), document.layers.last())
                assertEquals(ProBackdropGradient(0xffff5555.toInt(), 0x00368fff, 90),
                    document.layers.first().backdropGradient)
                document
            }

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 64 × 64.", substring = true)
            rule.waitUntil(15_000) { PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null }
            val decoded = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
            try { assertVerticalRedFade(decoded) }
            finally { decoded.recycle() }

            tapHistory("Undo")
            rule.waitUntil(15_000) { live.value == initial }
            rule.runOnIdle { assertTrue(session.value.history.undo.isEmpty()) }
            tapHistory("Redo")
            rule.waitUntil(15_000) { live.value == authored }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(authored, saved.content.document)
            val wire = JSONObject(ProStore.encode(saved.content.document))
            assertEquals(29, wire.getInt("version"))
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(name, scroll = true)
            rule.waitUntil(15_000) { live.value == authored && session.value.saveTarget.savedRef == saved.project }
            rule.openProTool("Layers")
            rule.selectProLayer("Portrait")
            openGradient()
            waitText("Direction · 90°")
            tapTag("pro-gradient-end")
            waitText("End opacity · 0%")
            val reopenedRaster = ProRaster.renderOutput(context, saved.content.document, size, preview = false)
            try { assertVerticalRedFade(reopenedRaster) }
            finally { reopenedRaster.recycle() }
            val historyBefore = rule.runOnIdle { session.value.history.undo.size }
            tapTag("pro-gradient-horizontal")
            tapTag("pro-gradient-apply")
            waitText("Background gradient set.")
            val revised = rule.runOnIdle {
                val result = live.value
                val updated = result.layers.first()
                val before = authored.layers.first()
                assertEquals(before.copy(backdropGradient = before.backdropGradient?.copy(angleDegrees = 0)), updated)
                assertEquals(authored.layers.last(), result.layers.last())
                assertEquals(historyBefore + 1, session.value.history.undo.size)
                result
            }
            val horizontal = ProRaster.renderOutput(context, revised, size, preview = false)
            try {
                val leftTop = horizontal.getPixel(2, 2)
                val leftBottom = horizontal.getPixel(2, 61)
                val right = horizontal.getPixel(61, 32)
                assertEquals(leftTop, leftBottom)
                assertTrue(Color.alpha(leftTop) in 242..248 && Color.red(leftTop) >= 251)
                assertTrue(Color.alpha(right) in 7..13)
                assertEquals(Color.MAGENTA, horizontal.getPixel(32, 32))
            } finally { horizontal.recycle() }
            assertArrayEquals(bytes, original(source))
        } finally {
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, name)
            owned.forEach { resolver.delete(it, null, null) }
            root.deleteRecursively()
        }
    }

    @Test
    fun nativeWireRejectsMissingOwnersFractionalAngleAndSilentDowngrade() {
        val before = subjectDocument("content://gradient/portrait", ProMaskSourceRef("a".repeat(64), 409L, size))
        val subject = requireNotNull(before.layers.single().layerId)
        val oldWire = ProStore.encode(before)
        assertEquals(14, JSONObject(oldWire).getInt("version"))
        assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
        val edited = requireNotNull(ProSubjectBackground.gradient(before, subject,
            ProBackdropGradient(0xff0c5c22.toInt(), 0x340fb1ff, 327)))
        val wire = ProStore.encode(edited)
        assertEquals(29, JSONObject(wire).getInt("version"))
        assertEquals(edited, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        fun backdrop(root: JSONObject): JSONObject =
            root.getJSONArray("layers").getJSONObject(0).getJSONObject("backdropGradient")
        fun reject(change: (JSONObject) -> Unit) {
            val invalid = JSONObject(wire)
            change(invalid)
            assertNull(ProStore.decode(invalid.toString()))
        }
        reject { backdrop(it).put("layer", subject) }
        reject { backdrop(it).put("angle", 327.5) }
        reject { backdrop(it).put("startArgb", 4294967295L) }
        reject { it.put("version", 28) }
        reject { it.getJSONArray("layers").getJSONObject(0).remove("backdropGradient") }
        val damagedBaseline = JSONObject(wire)
        backdrop(damagedBaseline).put("angle", 360)
        assertNull(ProStore.decodeProject(JSONObject(oldWire).put("resetDocument", damagedBaseline).toString()))
    }

    private fun assertVerticalRedFade(image: Bitmap) {
        assertEquals(64, image.width)
        assertEquals(64, image.height)
        val top = image.getPixel(3, 2)
        val middle = image.getPixel(3, 32)
        val bottom = image.getPixel(3, 61)
        assertTrue("top alpha " + Color.alpha(top), Color.alpha(top) in 242..248)
        assertTrue("middle alpha " + Color.alpha(middle), Color.alpha(middle) in 123..128)
        assertTrue("bottom alpha " + Color.alpha(bottom), Color.alpha(bottom) in 7..13)
        assertTrue("red fade leaked a transparent stop " + Integer.toHexString(middle),
            Color.red(middle) >= 251 && Color.green(middle) in 82..88 && Color.blue(middle) in 82..88)
        assertEquals(Color.MAGENTA, image.getPixel(32, 32))
    }

    private fun subjectDocument(uri: String, source: ProMaskSourceRef): ProDocument {
        val basis = ProSubjectBasis(id(1), "gradient-portrait", source)
        val guide = ProSubjectHint(id(2), ProSubjectHintKind.KEEP, listOf(ProMaskPoint(.5f, .5f)), .02f)
        val samples = ByteArray(size.pixelCount.toInt()) { if (it % size.width in 24..39) -1 else 0 }
        val matte = ProSubjectMatte(ProSubjectMask.restore(basis, size, samples), ProSubjectGuidance(basis, listOf(guide)))
        val mask = ProPaintedMask(id(3), basis.layerId, basis.placementId, source, subject = matte)
        val photo = ProLayer(uri, name = "Portrait", aspect = 1f, sourceSize = size, layerId = basis.layerId,
            sourcePlacement = ProSourcePlacement(basis.placementId, .5f, .5f, 1f), paintedMask = mask)
        return ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun id(position: Int): String = "8a290000-0000-4000-8000-" + position.toString().padStart(12, '0')

    private fun openGradient() {
        rule.openProTool("Subject")
        tapTag("pro-subject-background-open")
        tapTag("pro-subject-background-gradient")
    }

    private fun chooseStopColor(name: String) {
        tapTag("pro-gradient-color")
        rule.onNodeWithTag("pro-gradient-palette").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription(name, substring = false).performScrollTo().assertIsDisplayed()
            .performTouchInput { click(center) }
    }

    private fun tapTag(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun tapHistory(description: String) {
        rule.onNodeWithContentDescription(description, substring = false).assertIsEnabled()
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

    private fun media(kind: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-gradient-" + kind + "-" + System.nanoTime() + ".png")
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

    private fun original(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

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

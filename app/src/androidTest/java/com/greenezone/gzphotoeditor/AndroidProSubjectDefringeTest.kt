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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.app.ActivityOptionsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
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
            val projectName = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            projectName.performTextInput(name)
            val dialogView = (checkNotNull(projectName.fetchSemanticsNode().root) as ViewRootForTest).view
            val ime = WindowInsetsCompat.Type.ime()
            rule.runOnIdle {
                val window = generateSequence(dialogView.parent) { it.parent }
                    .filterIsInstance<DialogWindowProvider>().first().window
                WindowCompat.getInsetsController(window, dialogView).hide(ime)
            }
            rule.waitUntil(5_000) {
                rule.runOnUiThread { ViewCompat.getRootWindowInsets(dialogView)?.isVisible(ime) == false }
            }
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

    @Test
    fun sourceMaskStrokeInClippedGroupRefreshesDefringePixels() {
        val context = rule.activity
        val source = media("cache") { out ->
            sourceBitmap().useBitmap { check(it.compress(Bitmap.CompressFormat.PNG, 100, out)) }
        }
        try {
            val verified = ProMaskSource.open(context, source, size.edge, size.pixelCount)
            verified.bitmap.recycle()
            val initial = document(source.toString(), verified.source)
            val photo = initial.layers.single()
            val originalMask = requireNotNull(photo.paintedMask)
            val subject = requireNotNull(originalMask.subject).copy(defringe = ProSubjectDefringe(1, 100))
            val mask = originalMask.copy(subject = subject)
            val ownedPhoto = photo.copy(paintedMask = mask)
            val clipId = id(4)
            val clip = ProImageGeometry.recordImport(
                ProLayer(source.toString(), name = "Color clip", opacity = .25f, layerId = clipId), size
            )
            val group = ProLayerNode.Group(id(5), "Subject group",
                listOf(ProLayerNode.Layer(requireNotNull(ownedPhoto.layerId))))
            val scene = initial.copy(
                layers = listOf(ownedPhoto, clip),
                layerTree = ProLayerTree(listOf(group, ProLayerNode.Layer(clipId, clippingBase = group.id)))
            )
            fun draft(points: List<ProMaskPoint>): ProLayer {
                val stroke = ProMaskStroke(points, radius = .01f, target = 0)
                return ownedPhoto.copy(paintedMask = mask.copy(coverage = ProMaskCoverage(listOf(stroke))))
            }
            fun readPixels(bitmap: Bitmap): IntArray = bitmap.useBitmap { image ->
                IntArray(size.pixelCount.toInt()).also { image.getPixels(it, 0, size.width, 0, 0, size.width, size.height) }
            }

            val start = ProMaskPoint(30.5f / size.width, 16.5f / size.height)
            val donor = ProMaskPoint(30.5f / size.width, 32.5f / size.height)
            val lastDraft = draft(listOf(start, donor))
            val latestDraftPixels = ProRaster.MaskStrokePreview(context, scene, 0, size.width, size.height).use { renderer ->
                val firstEdge = renderer.render(draft(listOf(start)), inspection = null) {}.useBitmap {
                    it.getPixel(31, 32)
                }
                // The green donor is still present. The quarter-opacity magenta clip mixes on top.
                assertEquals(128, Color.alpha(firstEdge))
                assertEquals(64.0, Color.red(firstEdge).toDouble(), 2.0)
                assertEquals(191.0, Color.green(firstEdge).toDouble(), 2.0)
                assertEquals(64.0, Color.blue(firstEdge).toDouble(), 2.0)
                readPixels(renderer.render(lastDraft, inspection = null) {})
            }
            val committed = scene.copy(layers = listOf(lastDraft, clip))
            val previewPixels = readPixels(ProRaster.renderBoundSources(context, committed, size.width, size.height,
                preview = true))
            val finalPixels = readPixels(ProRaster.renderOutput(context, committed, size, preview = false))

            // The extended stroke removed the only donor in range without touching the edge pixel.
            assertEquals(Color.argb(128, 255, 0, 255), finalPixels[32 * size.width + 31])
            assertEquals(Color.TRANSPARENT, finalPixels[32 * size.width + 30])
            assertArrayEquals("Ordinary preview and final render", finalPixels, previewPixels)
            assertArrayEquals("Latest frame of the same mask gesture", finalPixels, latestDraftPixels)
        } finally {
            resolver.delete(source, null, null)
        }
    }

    @Test fun translucentDetailKeepsRawMatteAndReopensTheActualEditableAlpha() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-translucent-detail-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val name = "Translucent detail " + System.nanoTime().toString().takeLast(8)
        val owned = mutableListOf<Uri>()
        var hasContent = false
        try {
            val source = media("detail-source") { out ->
                detailBitmap().useBitmap { check(it.compress(Bitmap.CompressFormat.PNG, 100, out)) }
            }.also(owned::add)
            val output = media("detail-out") { it.write(byteArrayOf(11, 23, 37, 59)) }.also(owned::add)
            val sourceBytes = bytes(source)
            val verified = ProMaskSource.open(context, source, size.edge, size.pixelCount)
            verified.bitmap.recycle()
            val initial = detailDocument(source.toString(), verified.source)
            val oldMask = requireNotNull(initial.layers.single().paintedMask)
            val oldMatte = requireNotNull(oldMask.subject)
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
            fun setAmount(amount: Float) {
                rule.onNodeWithTag("pro-subject-opacity-amount").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(amount)) }
            }
            fun previewAlphaPixel(): Int {
                val image = rule.onNodeWithTag("pro-canvas").captureToImage()
                val edge = minOf(image.width, image.height)
                val x = (image.width / 2f + (32.5f / 64 - .5f) * edge).toInt()
                return image.toPixelMap()[x, image.height / 2].toArgb()
            }
            fun export(chooseFormat: Boolean): IntArray {
                requireNotNull(resolver.openOutputStream(output, "wt")).use { it.write(byteArrayOf(17, 29, 41)) }
                option("Export image…")
                if (chooseFormat) {
                    tapText("JPEG · JPG  ▾")
                    tapText("PNG · Lossless")
                }
                tapText("Save PNG")
                rule.waitUntil(15_000) {
                    val data = bytes(output)
                    data.size > 12 && data.takeLast(12) == listOf<Byte>(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126) &&
                        PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null
                }
                return requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream)).useBitmap {
                    assertEquals(size.width, it.width)
                    assertEquals(size.height, it.height)
                    IntArray(size.pixelCount.toInt()).also { pixels ->
                        it.getPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
                    }
                }
            }
            rule.openProTool("Subject")
            awaitEnabled("pro-subject-opacity-open")
            tapTag("pro-subject-opacity-open")
            val before = Color.red(previewAlphaPixel())
            setAmount(100f)
            awaitEnabled("pro-subject-opacity-apply")
            rule.waitUntil(15_000) { Color.red(previewAlphaPixel()) > before + 15 }
            assertEquals(initial, live.value)
            assertTrue(session.value.history.undo.isEmpty())
            tapTag("pro-subject-opacity-before")
            rule.onNodeWithTag("pro-subject-opacity-before").assertIsSelected()
            rule.onNodeWithTag("pro-subject-opacity-apply").assertIsNotEnabled()
            rule.waitUntil(15_000) { Color.red(previewAlphaPixel()) == before }
            tapTag("pro-subject-opacity-after")
            awaitEnabled("pro-subject-opacity-apply")
            tapTag("pro-subject-opacity-cancel")
            assertEquals(initial, live.value)
            assertTrue(session.value.history.undo.isEmpty())

            awaitEnabled("pro-subject-opacity-open")
            tapTag("pro-subject-opacity-open")
            setAmount(100f)
            awaitEnabled("pro-subject-opacity-apply")
            tapTag("pro-subject-opacity-apply")
            waitText("Translucent detail updated.")
            val edited = rule.runOnIdle {
                assertEquals(1, session.value.history.undo.size)
                assertEquals(initial, session.value.history.undo.single().document)
                val revised = requireNotNull(live.value.layers.single().paintedMask)
                assertEquals(oldMask.copy(subject = oldMatte.copy(opacity = ProSubjectOpacity(100))), revised)
                assertEquals(oldMask.id, revised.id)
                assertArrayEquals(oldMatte.mask.copySamples(), requireNotNull(revised.subject).mask.copySamples())
                live.value
            }
            val png = export(chooseFormat = true)
            fun alpha(data: IntArray, x: Int, y: Int) = Color.alpha(data[y * size.width + x])
            assertEquals(0, alpha(png, 16, 32)) // Hard hole.
            assertEquals(255, alpha(png, 24, 32)) // Solid body.
            assertEquals(239, alpha(png, 28, 32)) // Original 192 coverage, opaque photo.
            assertEquals(96, alpha(png, 32, 32)) // 128 photo alpha with the new 192 coverage.
            assertEquals(112, alpha(png, 35, 32))
            assertEquals(112, alpha(png, 40, 32)) // Separated thin strand.
            assertEquals(0, alpha(png, 40, 30))
            assertEquals(40, alpha(png, 31, 10)) // Existing local paint overrides the curve.
            assertArrayEquals(sourceBytes, bytes(source))

            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == initial }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == edited }
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == name }
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(edited, saved.content.document)
            val native = ProStore.encode(edited)
            assertEquals(37, JSONObject(native).getInt("version"))
            assertEquals(3, record(JSONObject(native)).getInt("version"))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            fun reject(mutate: (JSONObject, JSONObject) -> Unit) {
                val root = JSONObject(native)
                mutate(root, record(root))
                assertNull(ProStore.decode(root.toString()))
            }
            reject { root, _ -> root.put("version", 36) }
            reject { _, subject -> subject.put("version", 2) }
            reject { _, subject -> subject.put("opacityCurve", 0) }
            reject { _, subject -> subject.put("opacityCurve", -101) }
            reject { _, subject -> subject.put("opacityCurve", 50.1) }
            reject { _, subject -> subject.remove("opacityCurve") }
            reject { _, subject -> subject.put("placement", "other-source") }

            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(name, scroll = true)
            rule.waitUntil(15_000) { live.value == edited && session.value.saveTarget.savedRef == saved.project }
            assertArrayEquals(png, export(chooseFormat = true))
            rule.openProTool("Subject")
            awaitEnabled("pro-subject-opacity-open")
            tapTag("pro-subject-opacity-open")
            rule.onNodeWithText("Detail opacity · +100%", substring = false).performScrollTo().assertIsDisplayed()
            setAmount(-100f)
            awaitEnabled("pro-subject-opacity-apply")
            tapTag("pro-subject-opacity-apply")
            rule.waitUntil(15_000) { live.value.layers.single().paintedMask?.subject?.opacity?.amount == -100 }
            val suppressed = export(chooseFormat = false)
            assertEquals(32, alpha(suppressed, 32, 32))
            assertEquals(16, alpha(suppressed, 40, 32))
            assertEquals(40, alpha(suppressed, 31, 10))
            assertEquals(0, alpha(suppressed, 16, 32))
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

    @Test fun nativeMatteRefinementComposesWithOpacityAndPaintThenReopensEditable() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-matte-refine-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val name = "Refined matte " + System.nanoTime().toString().takeLast(8)
        val owned = mutableListOf<Uri>()
        var hasContent = false
        try {
            val source = media("refine-source") { out ->
                detailBitmap().useBitmap { check(it.compress(Bitmap.CompressFormat.PNG, 100, out)) }
            }.also(owned::add)
            val output = media("refine-out") { it.write(byteArrayOf(11, 23, 37, 59)) }.also(owned::add)
            val sourceBytes = bytes(source)
            val verified = ProMaskSource.open(context, source, size.edge, size.pixelCount)
            verified.bitmap.recycle()
            val starting = detailDocument(source.toString(), verified.source)
            val originalLayer = starting.layers.single()
            val originalMask = requireNotNull(originalLayer.paintedMask)
            val originalMatte = requireNotNull(originalMask.subject).copy(opacity = ProSubjectOpacity(100))
            val initialMask = originalMask.copy(subject = originalMatte)
            val initial = starting.copy(layers = listOf(originalLayer.copy(paintedMask = initialMask)))
            val priorWire = ProStore.encode(initial)
            assertEquals(37, JSONObject(priorWire).getInt("version"))
            assertEquals(priorWire, ProStore.encode(requireNotNull(ProStore.decode(priorWire))))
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

            fun currentMask() = requireNotNull(live.value.layers.single().paintedMask)
            fun currentRefinement() = currentMask().subject?.refinement
            fun reopenRefine() {
                rule.openProTool("Subject")
                awaitEnabled("pro-subject-matte-refine-open")
                tapTag("pro-subject-matte-refine-open")
            }
            fun export(chooseFormat: Boolean): IntArray {
                requireNotNull(resolver.openOutputStream(output, "wt")).use { it.write(byteArrayOf(17, 29, 41)) }
                option("Export image…")
                if (chooseFormat) {
                    tapText("JPEG · JPG  ▾")
                    tapText("PNG · Lossless")
                }
                tapText("Save PNG")
                rule.waitUntil(15_000) {
                    val data = bytes(output)
                    data.size > 12 && data.takeLast(12) == listOf<Byte>(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126) &&
                        PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null
                }
                return requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream)).useBitmap {
                    assertEquals(size.width, it.width)
                    assertEquals(size.height, it.height)
                    IntArray(size.pixelCount.toInt()).also { pixels ->
                        it.getPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
                    }
                }
            }
            fun samplePreview(): Int {
                val image = rule.onNodeWithTag("pro-canvas").captureToImage()
                val frameEdge = minOf(image.width, image.height)
                val x = (image.width / 2f + (37.5f / 64 - .5f) * frameEdge).toInt()
                return image.toPixelMap()[x, image.height / 2].toArgb()
            }
            fun chooseFeather() {
                tapTag("pro-subject-matte-refine-feather")
                awaitEnabled("pro-subject-matte-refine-apply")
            }

            reopenRefine()
            chooseFeather()
            tapTag("pro-subject-matte-refine-before")
            rule.onNodeWithTag("pro-subject-matte-refine-before").assertIsSelected()
            rule.onNodeWithTag("pro-subject-matte-refine-apply").assertIsNotEnabled()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithTag("pro-subject-matte-refine-rendering").fetchSemanticsNodes().isEmpty()
            }
            val before = Color.red(samplePreview())
            tapTag("pro-subject-matte-refine-after")
            awaitEnabled("pro-subject-matte-refine-apply")
            rule.waitUntil(15_000) { Color.red(samplePreview()) > before + 4 }
            tapTag("pro-subject-matte-refine-cancel")
            assertEquals(initial, live.value)
            assertTrue(session.value.history.undo.isEmpty())

            reopenRefine()
            tapTag("pro-subject-matte-refine-grow")
            fun setRadius(pixels: Float) {
                rule.onNodeWithTag("pro-subject-matte-refine-radius").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(pixels)) }
            }
            setRadius(2f)
            waitText("Radius · 2 source px")
            setRadius(1f)
            waitText("Radius · 1 source px")
            awaitEnabled("pro-subject-matte-refine-apply")
            chooseFeather()
            tapTag("pro-subject-matte-refine-apply")
            val feather = ProSubjectMatteRefinement(ProSubjectMatteOperation.FEATHER, 1)
            rule.waitUntil(15_000) { currentRefinement() == feather }
            val edited = rule.runOnIdle {
                assertEquals(1, session.value.history.undo.size)
                assertEquals(initial, session.value.history.undo.single().document)
                assertEquals(initialMask.copy(subject = originalMatte.copy(refinement = feather)), currentMask())
                live.value
            }
            val png = export(chooseFormat = true)
            fun alpha(data: IntArray, x: Int, y: Int) = Color.alpha(data[y * size.width + x])
            assertEquals(0, alpha(png, 16, 32)) // Hole wider than the source radius.
            assertEquals(255, alpha(png, 24, 32)) // Opaque core unaffected.
            assertEquals(246, alpha(png, 27, 32)) // (255 + 2*192 + 192)/4 rounds to 208; detail gives 246.
            assertEquals(88, alpha(png, 33, 32)) // Refined 112 gives 175, multiplied once by source alpha 128.
            assertEquals(31, alpha(png, 37, 32)) // Raw 0, radius-1 neighbor 64 gives 16, then opacity raises it to 31.
            assertEquals(40, alpha(png, 31, 10)) // Retained source-space paint applied after both operations.
            assertEquals(0, alpha(png, 55, 32))
            assertArrayEquals(sourceBytes, bytes(source))

            fun history(label: String) {
                rule.onNodeWithContentDescription(label, substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
            }
            history("Undo")
            rule.waitUntil(15_000) { live.value == initial }
            assertEquals(priorWire, ProStore.encode(live.value))
            history("Redo")
            rule.waitUntil(15_000) { live.value == edited }
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == name }
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(edited, saved.content.document)
            val native = ProStore.encode(edited)
            assertEquals(43, JSONObject(native).getInt("version"))
            assertEquals(4, record(JSONObject(native)).getInt("version"))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            fun reject(change: (JSONObject, JSONObject) -> Unit) {
                val root = JSONObject(native)
                change(root, record(root))
                assertNull(ProStore.decode(root.toString()))
            }
            reject { root, _ -> root.put("version", 42) }
            reject { _, matte -> matte.put("version", 3) }
            reject { _, matte -> matte.getJSONObject("matteRefinement").put("radiusPx", 0) }
            reject { _, matte -> matte.getJSONObject("matteRefinement").put("radiusPx", 8.5) }
            reject { _, matte -> matte.getJSONObject("matteRefinement").put("operation", "CONTOUR") }
            val missing = JSONObject(priorWire).put("version", 43)
            assertNull(ProStore.decode(missing.toString()))

            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(name, scroll = true)
            rule.waitUntil(15_000) { live.value == edited && session.value.saveTarget.savedRef == saved.project }
            assertArrayEquals(png, export(chooseFormat = true))
            reopenRefine()
            rule.onNodeWithTag("pro-subject-matte-refine-feather").assertIsSelected()
            tapTag("pro-subject-matte-refine-choke")
            awaitEnabled("pro-subject-matte-refine-apply")
            tapTag("pro-subject-matte-refine-apply")
            val choke = ProSubjectMatteRefinement(ProSubjectMatteOperation.CHOKE, 1)
            rule.waitUntil(15_000) { currentRefinement() == choke }
            val revised = export(chooseFormat = false)
            assertEquals(56, alpha(revised, 33, 32))
            assertEquals(0, alpha(revised, 37, 32))
            assertEquals(40, alpha(revised, 31, 10))
            reopenRefine()
            tapTag("pro-subject-matte-refine-clear")
            awaitEnabled("pro-subject-matte-refine-apply")
            tapTag("pro-subject-matte-refine-apply")
            rule.waitUntil(15_000) { live.value == initial }
            assertEquals(priorWire, ProStore.encode(live.value))
            assertEquals(edited, ProStore.loadNamed(context, name)?.content?.document)
            assertArrayEquals(sourceBytes, bytes(source))
        } finally {
            if (hasContent) rule.runOnIdle { mounted.value = false }
            if (hasContent) rule.waitForIdle()
            ProStore.delete(context, name)
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun selectiveMaskRemovalRestoresTheEarlierCorrectionAndRetainsTheRefinedNativeMatte() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-mask-correction-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val name = "Mask corrections " + System.nanoTime().toString().takeLast(8)
        val owned = mutableListOf<Uri>()
        var hasContent = false
        try {
            val source = media("correction-source") { out ->
                detailBitmap().useBitmap { check(it.compress(Bitmap.CompressFormat.PNG, 100, out)) }
            }.also(owned::add)
            val output = media("correction-out") { it.write(byteArrayOf(7, 19, 37, 51)) }.also(owned::add)
            val sourceBytes = bytes(source)
            val verified = ProMaskSource.open(context, source, size.edge, size.pixelCount)
            verified.bitmap.recycle()
            val seeded = detailDocument(source.toString(), verified.source)
            val seedLayer = seeded.layers.single()
            val seedMask = requireNotNull(seedLayer.paintedMask)
            val authored = requireNotNull(seedMask.subject).copy(defringe = null, opacity = ProSubjectOpacity(25),
                refinement = ProSubjectMatteRefinement(ProSubjectMatteOperation.FEATHER, 1))
            fun stroke(y: Float, target: Int) =
                ProMaskStroke(listOf(ProMaskPoint(31.5f / 64, y / 64)), .045f, target)
            val first = stroke(10.5f, 80)
            val middle = stroke(10.5f, 160)
            val duplicate = stroke(10.5f, 80)
            val neighbor = stroke(51.5f, 200)
            assertEquals(first, duplicate)
            assertNotSame(first, duplicate)
            val originalMask = seedMask.copy(subject = authored,
                coverage = ProMaskCoverage(listOf(first, middle, duplicate, neighbor)))
            assertNull(originalMask.removeCorrection(0, duplicate))
            val initial = seeded.copy(layers = listOf(seedLayer.copy(paintedMask = originalMask)))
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

            fun export(chooseFormat: Boolean): IntArray {
                requireNotNull(resolver.openOutputStream(output, "wt")).use { it.write(byteArrayOf(17, 29, 41)) }
                option("Export image…")
                if (chooseFormat) {
                    tapText("JPEG · JPG  ▾")
                    tapText("PNG · Lossless")
                }
                tapText("Save PNG")
                rule.waitUntil(15_000) {
                    val data = bytes(output)
                    data.size > 12 && data.takeLast(12) == listOf<Byte>(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126) &&
                        PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null
                }
                return requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream)).useBitmap {
                    assertEquals(64, it.width)
                    assertEquals(64, it.height)
                    IntArray(64 * 64).also { pixels -> it.getPixels(pixels, 0, 64, 0, 0, 64, 64) }
                }
            }
            fun previewPixel(): Int {
                val image = rule.onNodeWithTag("pro-canvas").captureToImage()
                val edge = minOf(image.width, image.height).toFloat()
                val x = (image.width / 2f + (31.5f / 64 - .5f) * edge).toInt()
                val y = (image.height / 2f + (10.5f / 64 - .5f) * edge).toInt()
                return image.toPixelMap()[x, y].toArgb()
            }
            fun openReview() {
                rule.openProTool("Mask")
                if (rule.onAllNodesWithTag("pro-mask-corrections-open").fetchSemanticsNodes().isEmpty()) {
                    tapTag("pro-mask-target-mask")
                }
                tapTag("pro-mask-corrections-open")
            }
            fun reviewLastOverlappingCorrection() {
                tapTag("pro-mask-correction-row-2")
                waitText("Previewing the remaining corrections.")
                awaitEnabled("pro-mask-correction-remove")
            }
            val before = export(chooseFormat = true)
            assertEquals(40, Color.alpha(before[10 * 64 + 31]))
            assertEquals(100, Color.alpha(before[51 * 64 + 31]))
            val originalSession = rule.runOnIdle { session.value }
            openReview()
            reviewLastOverlappingCorrection()
            val removalPreview = previewPixel()
            tapTag("pro-mask-correction-before")
            waitText("Showing the current mask.")
            rule.waitUntil(15_000) { previewPixel() != removalPreview }
            rule.onNodeWithTag("pro-mask-correction-remove").assertIsNotEnabled()
            val existingPreview = previewPixel()
            tapTag("pro-mask-correction-after")
            awaitEnabled("pro-mask-correction-remove")
            rule.waitUntil(15_000) { previewPixel() == removalPreview }
            assertNotEquals(existingPreview, removalPreview)
            tapTag("pro-mask-correction-cancel")
            rule.runOnIdle {
                assertEquals(initial, live.value)
                assertEquals(originalSession.history, session.value.history)
            }

            reviewLastOverlappingCorrection()
            tapTag("pro-mask-correction-remove")
            rule.waitUntil(15_000) { live.value.layers.single().paintedMask?.coverage?.strokes?.size == 3 }
            val edited = rule.runOnIdle {
                assertEquals(originalSession.history.undo.size + 1, session.value.history.undo.size)
                assertEquals(initial, session.value.history.undo.last().document)
                assertEquals(originalSession.contentRevision + 1L, session.value.contentRevision)
                assertEquals(originalSession.sourceRevision, session.value.sourceRevision)
                live.value
            }
            val pruned = requireNotNull(edited.layers.single().paintedMask)
            assertEquals(originalMask.copy(coverage = ProMaskCoverage(listOf(first, middle, neighbor))), pruned)
            assertSame(first, pruned.coverage.strokes.first())
            assertSame(middle, pruned.coverage.strokes[1])
            assertSame(neighbor, pruned.coverage.strokes.last())
            assertSame(authored, pruned.subject)
            assertEquals(initial.layers.single().copy(paintedMask = pruned), edited.layers.single())
            val after = export(chooseFormat = false)
            assertEquals(80, Color.alpha(after[10 * 64 + 31]))
            assertEquals(100, Color.alpha(after[51 * 64 + 31]))
            assertEquals(before[32 * 64 + 7], after[32 * 64 + 7])
            for (index in after.indices) {
                if (index % 64 !in 28..34 || index / 64 !in 7..13) {
                    assertEquals("outside correction at $index", before[index], after[index])
                }
            }
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == initial }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == edited }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == name }
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(edited, saved.content.document)
            assertEquals(43, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(name, scroll = true)
            rule.waitUntil(15_000) { live.value == edited && session.value.saveTarget.savedRef == saved.project }
            assertArrayEquals(after, export(chooseFormat = true))
            openReview()
            rule.onNodeWithTag("pro-mask-correction-row-2").assertExists()
            rule.onNodeWithTag("pro-mask-correction-row-3").assertDoesNotExist()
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

    @Test fun controlledEdgeAndStrandStayIsolatedOverLightDarkAndImageBackgrounds() {
        val subjectUri = "content://fixture/subject-opacity"
        val original = detailDocument(subjectUri, ProMaskSourceRef("b".repeat(64), 530L, size))
        val subject = original.layers.single()
        val mask = requireNotNull(subject.paintedMask)
        val matte = requireNotNull(mask.subject)
        val processed = subject.copy(paintedMask = mask.copy(subject = matte.copy(opacity = ProSubjectOpacity(100))))
        val backColor = Color.rgb(21, 148, 91)
        val back = ProImageGeometry.recordImport(
            ProLayer("content://fixture/detail-background", name = "Background photo").withNewLayerId(), size)
        val cases = listOf(
            Color.BLACK to original.copy(layers = listOf(processed), background = ProBackground.BLACK),
            Color.WHITE to original.copy(layers = listOf(processed), background = ProBackground.WHITE),
            backColor to original.copy(layers = listOf(back, processed))
        )
        for ((background, document) in cases) {
            var backgroundReads = 0
            ProRaster.renderWithLoader(document, size.width, size.height, preview = false) { layer, _, _ ->
                if (layer.uri == subjectUri) detailBitmap() else {
                    assertEquals(back.uri, layer.uri)
                    backgroundReads++
                    Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply { eraseColor(backColor) }
                }
            }.useBitmap { image ->
                assertEquals(background, image.getPixel(16, 32))
                assertEquals(background, image.getPixel(40, 30))
                assertEquals(255, Color.alpha(image.getPixel(40, 32)))
                val expected = (224 * 112 + Color.red(background) * 143 + 127) / 255
                assertEquals(expected.toDouble(), Color.red(image.getPixel(40, 32)).toDouble(), 1.0)
            }
            assertEquals(if (document.layers.size == 2) 1 else 0, backgroundReads)
        }
    }

    @Test
    fun extendedDefringeUsesFeatherOpacityAndManualCoverageAtTheBandSeam() {
        val native = ProPixelSize(1200, 300)
        val sourceRef = ProMaskSourceRef("c".repeat(64), 761L, native)
        val basis = ProSubjectBasis(id(21), "extended-defringe", sourceRef)
        val hint = ProSubjectHint(id(22), ProSubjectHintKind.KEEP, listOf(ProMaskPoint(.4f, .1f)), .03f)
        val raw = ByteArray(native.pixelCount.toInt()) { index ->
            when {
                index == 32 * native.width + 120 -> 128.toByte()
                index / native.width < 64 -> (-1).toByte()
                else -> 0
            }
        }
        val master = ProSubjectMask.restoreExtended(basis, native, raw)
        val subject = ProSubjectMatte(master, ProSubjectGuidance(basis, listOf(hint)),
            defringe = ProSubjectDefringe(2, 100), opacity = ProSubjectOpacity(100),
            refinement = ProSubjectMatteRefinement(ProSubjectMatteOperation.FEATHER, 1))
        val correction = ProMaskStroke(
            listOf(ProMaskPoint(900.5f / native.width, 64.5f / native.height)), .003f, 160)
        val painted = ProPaintedMask(id(23), basis.layerId, basis.placementId, sourceRef,
            coverage = ProMaskCoverage(listOf(correction)), subject = subject)
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/extended-defringe", name = "Extended subject", layerId = basis.layerId),
            native, placementId = basis.placementId
        ).copy(paintedMask = painted)
        val document = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = native)

        Bitmap.createBitmap(native.width, native.height, Bitmap.Config.ARGB_8888).useBitmap { source ->
            source.eraseColor(Color.MAGENTA)
            val green = IntArray(native.width) { Color.GREEN }
            for (row in 0 until 64) source.setPixels(green, 0, native.width, 0, row, native.width, 1)
            assertEquals(0, master.coverageAt(700, 64))
            assertEquals(Color.MAGENTA, source.getPixel(700, 64))

            // The target is row 64. Its nearest fully covered donor is row 62 in the prior band.
            // A radius-one tent admits 64 coverage, then opacity +100 raises it to 112.
            val cleaned = ProSubjectDefringeRaster.render(source, painted, subject) {}
            assertNotSame(source, cleaned)
            cleaned.useBitmap {
                assertEquals(Color.GREEN, it.getPixel(700, 64))
                assertEquals(Color.rgb(65, 190, 65), it.getPixel(900, 64))
                assertEquals(Color.GREEN, it.getPixel(700, 62))
                assertEquals(Color.MAGENTA, it.getPixel(700, 68))
            }

            // The manual 160 coverage overrides opacity and borrows 190/255 of the donor RGB.
            ProRaster.renderWithLoader(document, native.width, native.height, preview = false) { _, _, _ ->
                requireNotNull(source.copy(Bitmap.Config.ARGB_8888, false))
            }.useBitmap { output ->
                assertEquals(Color.argb(112, 0, 255, 0), output.getPixel(700, 64))
                val corrected = output.getPixel(900, 64)
                assertEquals(160, Color.alpha(corrected))
                assertEquals(65.0, Color.red(corrected).toDouble(), 1.0)
                assertEquals(190.0, Color.green(corrected).toDouble(), 1.0)
                assertEquals(65.0, Color.blue(corrected).toDouble(), 1.0)
                assertEquals(Color.GREEN, output.getPixel(700, 62))
                assertEquals(0, Color.alpha(output.getPixel(700, 68)))
            }
            assertEquals(Color.MAGENTA, source.getPixel(700, 64))
            assertEquals(Color.MAGENTA, source.getPixel(900, 64))
            assertEquals(Color.GREEN, source.getPixel(700, 62))
            assertArrayEquals(raw, master.copySamples())
        }
    }

    private fun detailDocument(uri: String, source: ProMaskSourceRef): ProDocument {
        val basis = ProSubjectBasis(id(4), "detail-placement", source)
        val guide = ProSubjectHint(id(5), ProSubjectHintKind.KEEP, listOf(ProMaskPoint(.3f, .5f)), .02f)
        val samples = ByteArray(size.pixelCount.toInt()) { i ->
            val x = i % size.width
            val y = i / size.width
            when {
                x in 14..18 && y in 28..36 -> 0
                x <= 26 -> 255
                x <= 29 -> 192
                x <= 33 -> 128
                x <= 36 || x in 39..41 && y == 32 -> 64
                else -> 0
            }.toByte()
        }
        val matte = ProSubjectMatte(ProSubjectMask.restore(basis, size, samples),
            ProSubjectGuidance(basis, listOf(guide)), ProSubjectDefringe(2, 80))
        val stroke = ProMaskStroke(listOf(ProMaskPoint(31.5f / 64, 10.5f / 64)), .013f, 80)
        val mask = ProPaintedMask(id(6), basis.layerId, basis.placementId, source,
            coverage = ProMaskCoverage(listOf(stroke)), subject = matte)
        val layer = ProLayer(uri, name = "Translucent portrait", aspect = 1f, sourceSize = size, layerId = basis.layerId,
            sourcePlacement = ProSourcePlacement(basis.placementId, .5f, .5f, 1f), paintedMask = mask)
        return ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun detailBitmap(): Bitmap =
        Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply {
            val pixels = IntArray(size.pixelCount.toInt()) {
                Color.argb(if (it % size.width in 30..33) 128 else 255, 224, 32, 64)
            }
            setPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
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

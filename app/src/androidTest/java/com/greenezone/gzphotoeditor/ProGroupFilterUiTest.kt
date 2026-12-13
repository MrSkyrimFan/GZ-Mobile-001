package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.EmbeddedProSources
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

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProGroupBevelLight
import com.greenezone.gzphotoeditor.editor.ProGroupShadow
import com.greenezone.gzphotoeditor.editor.ProGroupStrokeColor
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProActionCapture
import com.greenezone.gzphotoeditor.editor.ProActionStep
import com.greenezone.gzphotoeditor.editor.ProEffectActions
import com.greenezone.gzphotoeditor.editor.ProEffectBrightnessRange
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectRangeChannel
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPaintedEffectMask
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProSelection
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionKind
import com.greenezone.gzphotoeditor.editor.ProToolMath
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionTile
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ProGroupFilterUiTest {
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
        val group get() = document.layerTree?.roots?.filterIsInstance<ProLayerNode.Group>()?.single()
    }

    @Test fun selectedGroupMasksPaintIndependentlyAndReopenExactOutput() = withWork(
        projectName = "Group filter mask"
    ) { work, outputFolder ->
        val source = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val child = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Original")
            .withNewLayerId(), size)
        val siblingPhoto = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Other photo")
            .withNewLayerId(), size)
        val sibling = ProLayerNode.Group(UUID.randomUUID().toString(), "Unchanged sibling",
            listOf(ProLayerNode.Layer(requireNotNull(siblingPhoto.layerId))), visible = false)
        val groupId = UUID.randomUUID().toString()
        val compositionMask = ProGroupMask(UUID.randomUUID().toString(), groupId, size,
            ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, 0.0, .75, 1.0)))))
        val first = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val second = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(first, second))
        val group = ProLayerNode.Group(groupId, "Masked effects",
            listOf(ProLayerNode.Layer(requireNotNull(child.layerId))), mask = compositionMask, effectStack = stack)
        val baseline = ProDocument(listOf(siblingPhoto, child), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(sibling, group)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()
        rule.waitUntil(15_000) { canvasPixel(.5f, .5f) == BACKDROP }

        fun effects() = (work.document.value.layerTree?.node(groupId) as ProLayerNode.Group)
            .effectStack!!.effects
        fun mask(id: String) = effects().single { it.id == id }.groupMask
        fun coverageAt(effectId: String, x: Int, y: Int): Int {
            val values = ByteArray(1)
            requireNotNull(mask(effectId)!!.samplerFor(groupId, size))
                .fill(ProSelectionTile(1, 1, x, y), values)
            return values.single().toInt() and 255
        }
        fun assertUnchangedOwners(document: ProDocument) {
            val actual = document.layerTree!!.node(groupId) as ProLayerNode.Group
            val actualEffects = actual.effectStack!!.effects
            assertEquals(group.copy(effectStack = actual.effectStack), actual)
            assertEquals(group.opacity, actual.opacity, 0f)
            assertEquals(compositionMask, actual.mask)
            assertEquals(listOf(first.id, second.id), actualEffects.map { it.id })
            for ((original, current) in listOf(first, second).zip(actualEffects)) {
                assertEquals(original.copy(maskId = current.maskId, groupMask = current.groupMask), current)
                current.groupMask?.let {
                    assertEquals(groupId, it.groupId)
                    assertEquals(current.maskId, it.id)
                }
            }
            assertEquals(sibling, document.layerTree!!.node(sibling.id))
            assertEquals(baseline.layers, document.layers)
        }
        fun openEffects() {
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            waitText("Masked effects · Effects")
        }
        fun progress(id: String, value: Float) = rule.onNodeWithTag(id).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) {
                assertTrue(it(value))
            }
        fun hardBrush() {
            progress("pro-effect-mask-radius", .08f)
            progress("pro-effect-mask-softness", 0f)
        }
        fun stroke(x0: Float, y0: Float, x1: Float, y1: Float, cancel: Boolean = false) {
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                val a = center + Offset((x0 - .5f) * edge, (y0 - .5f) * edge)
                val b = center + Offset((x1 - .5f) * edge, (y1 - .5f) * edge)
                if (cancel) { down(a); moveTo(b, 350); this.cancel() }
                else swipe(a, b, durationMillis = 350)
            }
        }

        openEffects()
        tag("pro-effect-instance-" + second.id)
        tag("pro-group-effect-mask-open")
        waitForEditableCanvas()
        waitText("Effect coverage · Fixed to canvas")
        rule.waitUntil(15_000) { mask(second.id) != null }
        val beforeBrush = snapshot(work)
        hardBrush()
        progress("pro-effect-mask-opacity", 40f)
        tag("pro-mask-flow-continuous")
        val empty = snapshot(work)
        assertEquals(beforeBrush.document, empty.document)
        assertEquals(beforeBrush.session.history, empty.session.history)
        // One continuous gesture retraces the same center three times. Its opacity is
        // applied once: round(255 + (0 - 255) * .4) = 153, not repeated Flow deposits.
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            val a = center + Offset((.35f - .5f) * edge, 0f)
            val b = center + Offset((.60f - .5f) * edge, 0f)
            down(a)
            moveTo(b, 200)
            moveTo(a, 200)
            moveTo(b, 200)
            up()
        }
        val opacityPixel = Color.rgb(115, 115, 115)
        rule.waitUntil(15_000) { mask(second.id)?.coverage?.strokes?.size == 1 &&
            canvasPixel(.5f, .5f) == opacityPixel }
        val continuousPaint = snapshot(work)
        assertEquals(empty.session.history.undo.size + 1, continuousPaint.session.history.undo.size)
        assertEquals(empty.document, continuousPaint.session.history.undo.last().document)
        assertEquals(153, coverageAt(second.id, 32, 32))
        assertEquals(second.id, mask(second.id)!!.effectId)
        assertEquals(40, mask(second.id)!!.coverage.strokes.single().opacityPercent)
        assertNull(mask(second.id)!!.coverage.strokes.single().flowPercent)
        assertNull(mask(first.id))
        assertUnchangedOwners(continuousPaint.document)
        assertEquals(BACKDROP, canvasPixel(.125f, .5f))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == empty.document && canvasPixel(.5f, .5f) == BACKDROP }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == continuousPaint.document &&
            canvasPixel(.5f, .5f) == opacityPixel }

        // History closes the editor. Reopen it and explicitly restore the transient brush
        // parameters before testing Flow and Partial independently on untouched pixels.
        openEffects()
        tag("pro-effect-instance-" + second.id)
        tag("pro-group-effect-mask-open")
        waitForEditableCanvas()
        val beforeFlow = snapshot(work)
        hardBrush()
        progress("pro-effect-mask-opacity", 40f)
        tag("pro-mask-flow-build-up")
        progress("pro-mask-brush-flow", 25f)
        progress("pro-mask-brush-flow", 50f)
        rule.runOnIdle {
            assertEquals(beforeFlow.document, work.document.value)
            assertEquals(beforeFlow.session.history, work.session.value.history)
        }
        // A down/up click has one retained point and therefore one 50% Flow dab.
        // Opacity 40% limits that deposit to 20%: remaining mask coverage is 204.
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset(0f, (.2f - .5f) * edge))
        }
        val flowPixel = Color.rgb(89, 89, 89)
        rule.waitUntil(15_000) { mask(second.id)?.coverage?.strokes?.size == 2 &&
            canvasPixel(.5f, .2f) == flowPixel }
        val flowPaint = snapshot(work)
        assertEquals(beforeFlow.session.history.undo.size + 1, flowPaint.session.history.undo.size)
        assertEquals(beforeFlow.document, flowPaint.session.history.undo.last().document)
        assertEquals(1, mask(second.id)!!.coverage.strokes.last().points.size)
        assertEquals(204, coverageAt(second.id, 32, 12))
        assertEquals(153, coverageAt(second.id, 32, 32))
        assertEquals(opacityPixel, canvasPixel(.5f, .5f))

        tag("pro-mask-flow-continuous")
        tapText("Partial effect", scroll = true)
        progress("pro-effect-mask-coverage", 64f)
        rule.runOnIdle {
            assertEquals(flowPaint.document, work.document.value)
            assertEquals(flowPaint.session.history, work.session.value.history)
        }
        // Partial is the coverage target, independent of stroke opacity:
        // round(255 + (64 - 255) * .4) = 179.
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset(0f, (.8f - .5f) * edge))
        }
        val partialOpacityPixel = Color.rgb(102, 102, 102)
        rule.waitUntil(15_000) { mask(second.id)?.coverage?.strokes?.size == 3 &&
            canvasPixel(.5f, .8f) == partialOpacityPixel }
        val paintedSecond = snapshot(work)
        assertEquals(flowPaint.session.history.undo.size + 1, paintedSecond.session.history.undo.size)
        assertEquals(flowPaint.document, paintedSecond.session.history.undo.last().document)
        assertEquals(179, coverageAt(second.id, 32, 51))
        assertEquals(204, coverageAt(second.id, 32, 12))
        assertEquals(153, coverageAt(second.id, 32, 32))
        assertEquals(listOf(Triple(0, 40, null), Triple(0, 40, 50), Triple(64, 40, null)),
            mask(second.id)!!.coverage.strokes.map { Triple(it.target, it.opacityPercent, it.flowPercent) })
        assertEquals(second.id, mask(second.id)!!.effectId)
        assertUnchangedOwners(paintedSecond.document)

        // Hold callbacks from the second mask, switch owners, then refuse both stale edits.
        val staleOpacity = requireNotNull(rule.onNodeWithTag("pro-effect-mask-opacity").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
        val staleRemove = requireNotNull(rule.onNodeWithTag("pro-effect-mask-remove").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effect-mask-back")
        tag("pro-effect-instance-" + first.id)
        rule.runOnIdle {
            staleOpacity(90f)
            staleRemove()
            assertEquals(paintedSecond.document, work.document.value)
            assertEquals(paintedSecond.session.history, work.session.value.history)
        }
        tag("pro-group-effect-mask-open")
        waitForEditableCanvas()
        rule.waitUntil(15_000) { mask(first.id) != null }
        assertNotEquals(mask(first.id)!!.id, mask(second.id)!!.id)
        assertEquals(100f, rule.onNodeWithTag("pro-effect-mask-opacity").performScrollTo()
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        hardBrush()
        stroke(.18f, .30f, .18f, .70f)
        rule.waitUntil(15_000) { mask(first.id)?.coverage?.strokes?.size == 1 &&
            canvasPixel(.18f, .5f) == INVERTED }
        assertEquals(100, mask(first.id)!!.coverage.strokes.single().opacityPercent)
        tapText("Reveal effect", scroll = true)
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((.18f - .5f) * edge, 0f))
        }
        rule.waitUntil(15_000) { mask(first.id)?.coverage?.strokes?.size == 2 &&
            canvasPixel(.18f, .5f) == BACKDROP }
        tapText("Partial effect", scroll = true)
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((.18f - .5f) * edge, 0f))
        }
        rule.waitUntil(15_000) { mask(first.id)?.coverage?.strokes?.size == 3 &&
            kotlin.math.abs(Color.red(canvasPixel(.18f, .5f)) - 127) <= 1 }
        val completed = snapshot(work)
        assertUnchangedOwners(completed.document)
        assertEquals(paintedSecond.document.layerTree!!.node(sibling.id), completed.document.layerTree!!.node(sibling.id))
        assertEquals(compositionMask, (completed.document.layerTree!!.node(groupId) as ProLayerNode.Group).mask)
        assertEquals(baseline.layers, completed.document.layers)
        assertEquals(mask(second.id), (paintedSecond.document.layerTree!!.node(groupId) as ProLayerNode.Group)
            .effectStack!!.effects.single { it.id == second.id }.groupMask)

        stroke(.5f, .2f, .5f, .7f, cancel = true)
        rule.runOnIdle {
            assertEquals(completed.document, work.document.value)
            assertEquals(completed.session.history, work.session.value.history)
        }
        tag("pro-effect-mask-view-mask_only")
        rule.waitUntil(15_000) { kotlin.math.abs(Color.red(canvasPixel(.18f, .5f)) - 128) <= 1 }
        tag("pro-effect-mask-view-composite")
        rule.waitUntil(15_000) { canvasPixel(.5f, .5f) == opacityPixel }
        tag("pro-effect-mask-toggle")
        rule.waitUntil(15_000) { mask(first.id)?.enabled == false && canvasPixel(.18f, .5f) == BACKDROP }
        tag("pro-effect-mask-toggle")
        rule.waitUntil(15_000) { mask(first.id)?.enabled == true &&
            kotlin.math.abs(Color.red(canvasPixel(.18f, .5f)) - 127) <= 1 }

        val finalDocument = rule.runOnIdle { work.document.value }
        val pixels = exportPng(work, outputFolder, chooseFormat = true)
        assertEquals(opacityPixel, pixels[32 * EDGE + 32])
        assertEquals(flowPixel, pixels[12 * EDGE + 32])
        assertEquals(partialOpacityPixel, pixels[51 * EDGE + 32])
        assertEquals(BACKDROP, pixels[32 * EDGE + 44])
        assertEquals(Color.TRANSPARENT, pixels[32 * EDGE + 55])
        assertTrue(kotlin.math.abs(Color.red(pixels[32 * EDGE + 11]) - 127) <= 1)
        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(finalDocument, saved.content.document)
        assertEquals(141, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == saved.content.document &&
            work.session.value.saveTarget.savedRef == saved.project }
        waitForEditableCanvas()
        assertArrayEquals(pixels, exportPng(work, outputFolder, chooseFormat = true))
        assertArrayEquals(source, bytes(work.photo))
        assertEquals(0, work.pickedPhotos)
        assertEquals(2, work.outputPickers)
    }

    private fun tag(id: String) {
        val node = rule.onNodeWithTag(id)
        if (id.startsWith("pro-mask-flow-") || id.startsWith("pro-effect-instance-")) {
            // Bring the horizontal choice row into the vertical deck before scrolling within it.
            node.onParent().performScrollTo()
        }
        node.performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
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

    private fun exportPng(work: Work, outputFolder: File, chooseFormat: Boolean, edge: Int = EDGE): IntArray {
        val output = ownedPng(outputFolder, "output") { it.write(byteArrayOf(31, 47, 59, 71)) }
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
        waitText("Exported $edge × $edge.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(edge, image.width)
            assertEquals(edge, image.height)
            return IntArray(edge * edge).also { image.getPixels(it, 0, edge, 0, 0, edge, edge) }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(
        sourcePixel: (Int) -> Int = { BACKDROP }, projectName: String? = null, test: (Work, File) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pgf-").toFile()
        var outputFolder: File? = null
        var fixture: Work? = null
        var testFailure: Throwable? = null
        try {
            // These are ordinary picker fixtures. The Pro package root requires canonical original fingerprints.
            val fixtureRoot = File(activity.filesDir, "collage-package-sources-v1")
            check(fixtureRoot.isDirectory || fixtureRoot.mkdirs())
            val mediaFolder = Files.createTempDirectory(fixtureRoot.toPath(), "pgfm-").toFile()
            outputFolder = mediaFolder
            val files = File(folder, "files").apply { check(mkdir()) }
            val context = object : ContextWrapper(activity) {
                override fun getFilesDir() = files
                override fun getCacheDir() = folder
            }
            val photo = ownedPng(mediaFolder, "source") { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.setPixels(IntArray(EDGE * EDGE, sourcePixel), 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }
            check(EmbeddedProSources.proof(context, photo) == null) {
                "The fixture must enter Pro as an ordinary resolver source."
            }
            val current = Work(context, photo,
                projectName ?:  "Group filter " + System.nanoTime().toString().takeLast(10))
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
            test(current, mediaFolder)
        } catch (problem: Throwable) {
            testFailure = problem
            throw problem
        } finally {
            val cleanup = runCatching {
                try {
                    fixture?.let { current ->
                        rule.runOnIdle { current.mounted.value = false }
                        rule.waitForIdle()
                        ProStore.delete(current.context, current.name)
                    }
                } finally {
                    try {
                        check(folder.deleteRecursively())
                    } finally {
                        outputFolder?.let { check(it.deleteRecursively()) }
                    }
                }
            }.exceptionOrNull()
            if (cleanup != null) {
                val primary = testFailure
                if (primary == null) throw cleanup
                primary.addSuppressed(cleanup)
            }
        }
    }

    private fun ownedPng(folder: File, role: String, write: (OutputStream) -> Unit): Uri {
        val file = File.createTempFile(role.take(2) + "-", ".png", folder)
        file.outputStream().use(write)
        val activity = rule.activity
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
        val length = requireNotNull(resolver.openAssetFileDescriptor(uri, "r")).use { it.length }
        check(length == file.length() && length > 0L)
        return uri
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
        val BACKDROP = Color.rgb(64, 64, 64)
        val INVERTED = Color.rgb(191, 191, 191)
        val HALF = Color.rgb(128, 128, 128)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

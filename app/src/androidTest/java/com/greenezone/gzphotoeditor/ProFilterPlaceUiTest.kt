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
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ProFilterPlaceUiTest {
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

    @Test fun linkedEffectMaskMovesWithNestedGroupAndFixedOwnersStayIndependent() = withWork(
        projectName = "Placed effect mask"
    ) { work, outputFolder ->
        val originalBytes = bytes(work.photo)
        val size = ProPixelSize(WIDTH, HEIGHT)
        val photo = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Working photo")
            .withNewLayerId(), size)
        val sibling = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Protected photo")
            .withNewLayerId(), size)
        val groupId = UUID.randomUUID().toString()
        val parentId = UUID.randomUUID().toString()
        fun coverage(id: String, x: Float, y: Float) = ProGroupMask(id, groupId, size,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(x, y)), .05f, 0))))
        val firstMask = coverage(UUID.randomUUID().toString(), .375f, .5f)
        val secondMask = coverage(UUID.randomUUID().toString(), .7f, .6f)
        val first = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT,
            maskId = firstMask.id, groupMask = firstMask)
        val second = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT,
            maskId = secondMask.id, groupMask = secondMask)
        fun rectangle(owner: String, left: Double, top: Double, right: Double, bottom: Double) =
            ProGroupMask(UUID.randomUUID().toString(), owner, size,
                ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(left, top, right, bottom)))))
        val groupMask = rectangle(groupId, 16.0 / WIDTH, 0.0, 112.0 / WIDTH, 1.0)
        val parentMask = rectangle(parentId, 0.0, 8.0 / HEIGHT, 1.0, 88.0 / HEIGHT)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(first, second))
        val group = ProLayerNode.Group(groupId, "Placed effect Group",
            listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))), mask = groupMask, effectStack = stack)
        val hidden = ProLayerNode.Group(UUID.randomUUID().toString(), "Protected sibling",
            listOf(ProLayerNode.Layer(requireNotNull(sibling.layerId))), visible = false)
        val parent = ProLayerNode.Group(parentId, "Separate parent", listOf(hidden, group), mask = parentMask)
        val baseline = ProDocument(listOf(sibling, photo), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(parent)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()

        fun mask(effectId: String = first.id): ProGroupMask =
            requireNotNull((work.document.value.layerTree!!.node(groupId) as ProLayerNode.Group)
                .effectStack!!.effects.single { it.id == effectId }.groupMask)
        fun assertOtherOwners() {
            val document = work.document.value
            assertEquals(secondMask, mask(second.id))
            assertEquals(groupMask, (document.layerTree!!.node(groupId) as ProLayerNode.Group).mask)
            assertEquals(parentMask, (document.layerTree!!.node(parentId) as ProLayerNode.Group).mask)
            assertEquals(hidden, document.layerTree!!.node(hidden.id))
            assertEquals(sibling, document.layers.first())
            assertEquals(firstMask.id, mask().id)
        }
        fun openMask(effectId: String = first.id) {
            rule.openProTool("Layers")
            tag("pro-group-" + groupId)
            rule.openProTool("Effects")
            tag("pro-effect-instance-" + effectId)
            tag("pro-group-effect-mask-open")
            waitForEditableCanvas()
        }
        fun input(tag: String, value: String) {
            val field = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            field.performSemanticsAction(SemanticsActions.SetText) { set ->
                assertTrue(set(androidx.compose.ui.text.AnnotatedString(value)))
            }
            field.assert(hasText(value, substring = false))
        }
        fun apply(tag: String) {
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
        }
        fun groupTransform(x: String, scale: String = "100", angle: String = "0") {
            rule.openProTool("Layers")
            tag("pro-group-" + groupId)
            tag("pro-group-offset")
            input("pro-group-offset-x", x)
            input("pro-group-transform-scale", scale)
            input("pro-group-transform-angle", angle)
            apply("pro-group-offset-apply")
        }
        fun stroke(x: Float, y: Float, canceled: Boolean = false) {
            canvas.performTouchInput {
                val scale = minOf(width.toFloat() / WIDTH, height.toFloat() / HEIGHT)
                val at = center + Offset((x - .5f) * WIDTH * scale, (y - .5f) * HEIGHT * scale)
                if (canceled) { down(at); moveTo(at + Offset(4f, 2f), 200); cancel() } else click(at)
            }
        }
        fun hardBrush() {
            for ((tag, value) in listOf("pro-effect-mask-radius" to .05f, "pro-effect-mask-softness" to 0f)) {
                val slider = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                // SetProgress correctly returns false for an unchanged value. Exercise
                // a different setting first when the requested value is already selected.
                if (slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current == value) {
                    slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.15f)) }
                    assertEquals(.15f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, .0001f)
                }
                slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
                assertEquals(value, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, .0001f)
            }
        }
        fun verify(centers: List<Pair<Double, Double>>, radius: Double, chooseFormat: Boolean = false): IntArray {
            val pixels = exportPng(work, outputFolder, chooseFormat)
            assertKnownPixels(pixels, centers, radius)
            return pixels
        }

        val originalPixels = verify(listOf(48.0 to 48.0), 4.8, chooseFormat = true)
        openMask()
        val oldLink = requireNotNull(rule.onNodeWithTag("pro-effect-mask-link").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effect-mask-link")
        rule.waitUntil(15_000) { mask().placement.linked }
        waitText("Effect coverage · Linked to group")
        val linked = snapshot(work)
        // A still-mounted Compose semantics action dispatches the live toggle. Retire the
        // owning panel and select another effect before testing this captured stale action.
        tag("pro-effect-mask-back")
        rule.onNodeWithTag("pro-effect-mask-link").assertDoesNotExist()
        tag("pro-effect-instance-" + second.id)
        rule.runOnIdle {
            oldLink()
            assertEquals(linked.document, work.document.value)
            assertEquals(linked.session.history, work.session.value.history)
        }
        assertArrayEquals(originalPixels, verify(listOf(48.0 to 48.0), 4.8))
        openMask()
        tag("pro-effect-mask-position")
        input("pro-effect-mask-position-left", "8")
        tapText("Cancel")
        assertEquals(linked.document, work.document.value)
        assertEquals(linked.session.history, work.session.value.history)
        tag("pro-effect-mask-position")
        input("pro-effect-mask-position-left", "8")
        apply("pro-effect-mask-position-apply")
        rule.waitUntil(15_000) { mask().placement.x == 8.0 / WIDTH }
        assertEquals(firstMask.coverage, mask().coverage)
        assertEquals(137, JSONObject(ProStore.encode(work.document.value)).getInt("version"))
        verify(listOf(56.0 to 48.0), 4.8)
        assertOtherOwners()

        groupTransform("16")
        rule.waitUntil(15_000) { mask().placement.x == 24.0 / WIDTH }
        verify(listOf(72.0 to 48.0), 4.8)
        assertOtherOwners()
        groupTransform("0", "150", "90")
        rule.waitUntil(15_000) {
            mask().placement.scalePercent == 150 && mask().placement.rotationHundredths == 9_000
        }
        // The authored hole at(48,48), manually offset8 and moved16, is now at(64,60).
        verify(listOf(64.0 to 60.0), 7.2)
        assertOtherOwners()
        val transformed = snapshot(work)

        openMask()
        hardBrush()
        stroke(80f / WIDTH, 60f / HEIGHT)
        rule.waitUntil(15_000) { mask().coverage.strokes.size == 2 }
        val painted = snapshot(work)
        assertEquals(transformed.session.history.undo.size + 1, painted.session.history.undo.size)
        assertEquals(transformed.document, painted.session.history.undo.last().document)
        val authored = mask().coverage.strokes.last().points.single()
        assertEquals(.375f, authored.x, .005f)
        assertEquals(37.333333f / HEIGHT, authored.y, .005f)
        verify(listOf(64.0 to 60.0, 80.0 to 60.0), 7.2)
        openMask()
        hardBrush()
        stroke(64f / WIDTH, 72f / HEIGHT, canceled = true)
        rule.runOnIdle {
            assertEquals(painted.document, work.document.value)
            assertEquals(painted.session.history, work.session.value.history)
        }
        tag("pro-effect-mask-link")
        rule.waitUntil(15_000) { !mask().placement.linked }
        val fixedMask = mask()
        val fixed = snapshot(work)
        groupTransform("8")
        rule.waitUntil(15_000) { work.document.value != fixed.document }
        assertEquals(fixedMask, mask())
        assertOtherOwners()
        val finalPixels = verify(listOf(64.0 to 60.0, 80.0 to 60.0), 7.2)
        val finalDocument = work.document.value
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == fixed.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == finalDocument }

        // A delayed Apply from a dismissed position dialog cannot edit another selected effect.
        openMask()
        tag("pro-effect-mask-position")
        input("pro-effect-mask-position-left", "20")
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag("pro-effect-mask-position-apply") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        val staleApply = requireNotNull(rule.onNodeWithTag("pro-effect-mask-position-apply")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tapText("Cancel")
        tag("pro-effect-mask-back")
        tag("pro-effect-instance-" + second.id)
        rule.runOnIdle {
            staleApply()
            assertEquals(finalDocument, work.document.value)
        }
        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(finalDocument, saved.content.document)
        assertEquals(137, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == finalDocument &&
            work.session.value.saveTarget.savedRef == saved.project }
        waitForEditableCanvas()
        assertArrayEquals(finalPixels, exportPng(work, outputFolder, chooseFormat = true))
        assertOtherOwners()
        assertArrayEquals(originalBytes, bytes(work.photo))
    }

    private fun assertKnownPixels(pixels: IntArray, firstHoles: List<Pair<Double, Double>>, radius: Double) {
        var checked = 0
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val pixel = pixels[y * WIDTH + x]
            if (x !in 16 until 112 || y !in 8 until 88) {
                assertEquals("Independent composition coverage at $x,$y", Color.TRANSPARENT, pixel)
                continue
            }
            assertEquals("Opaque content inside both fixed masks", 255, Color.alpha(pixel))
            val firstDistance = firstHoles.minOf { (cx, cy) -> kotlin.math.hypot(x + .5 - cx, y + .5 - cy) }
            val secondDistance = kotlin.math.hypot(x + .5 - 89.6, y + .5 - 57.6)
            // Hard circular mask edges are rasterized. Check all independently known interiors,
            // leaving only the declared1.5px boundary band to the exact replay comparison.
            if (kotlin.math.abs(firstDistance - radius) < 1.5 ||
                kotlin.math.abs(secondDistance - 4.8) < 1.5) continue
            val firstConcealed = firstDistance < radius
            val secondConcealed = secondDistance < 4.8
            assertEquals("Independent effect contribution at $x,$y",
                if (firstConcealed != secondConcealed) INVERTED else BACKDROP, pixel)
            checked++
        }
        assertTrue("Independent oracle covers the constant interior", checked > 7_000)
    }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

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

    private fun exportPng(work: Work, outputFolder: File, chooseFormat: Boolean): IntArray {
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
        waitText("Exported $WIDTH × $HEIGHT.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(WIDTH, image.width)
            assertEquals(HEIGHT, image.height)
            return IntArray(WIDTH * HEIGHT).also { image.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT) }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(
        sourcePixel: (Int) -> Int = { BACKDROP }, projectName: String? = null, test: (Work, File) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pfp-").toFile()
        var outputFolder: File? = null
        var fixture: Work? = null
        var testFailure: Throwable? = null
        try {
            // These are ordinary picker fixtures. The Pro package root requires canonical original fingerprints.
            val fixtureRoot = File(activity.filesDir, "collage-package-sources-v1")
            check(fixtureRoot.isDirectory || fixtureRoot.mkdirs())
            val mediaFolder = Files.createTempDirectory(fixtureRoot.toPath(), "pfpm-").toFile()
            outputFolder = mediaFolder
            val files = File(folder, "files").apply { check(mkdir()) }
            val context = object : ContextWrapper(activity) {
                override fun getFilesDir() = files
                override fun getCacheDir() = folder
            }
            val photo = ownedPng(mediaFolder, "source") { out ->
                val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.setPixels(IntArray(WIDTH * HEIGHT, sourcePixel), 0, WIDTH, 0, 0, WIDTH, HEIGHT)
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
        const val WIDTH = 128
        const val HEIGHT = 96
        val BACKDROP = Color.rgb(64, 64, 64)
        val INVERTED = Color.rgb(191, 191, 191)
        val HALF = Color.rgb(128, 128, 128)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

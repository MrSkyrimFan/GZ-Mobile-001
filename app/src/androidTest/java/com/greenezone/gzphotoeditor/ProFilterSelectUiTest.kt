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

import com.greenezone.gzphotoeditor.editor.ProSavedSelections
import com.greenezone.gzphotoeditor.editor.ProSavedSelectionChannel
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionStep

@RunWith(AndroidJUnit4::class)
class ProFilterSelectUiTest {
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

    @Test fun savedSelectionRefinesAndPaintsOnlyTheChosenEffectThroughNamedOpen() = withWork(
        projectName = "Selected effect mask"
    ) { work, outputFolder ->
        val sourceBytes = bytes(work.photo)
        val size = ProPixelSize(WIDTH, HEIGHT)
        val photo = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Working photo")
            .withNewLayerId(), size)
        val groupId = UUID.randomUUID().toString()
        val firstMask = ProGroupMask(UUID.randomUUID().toString(), groupId, size,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .05f, 0))))
        val secondMask = ProGroupMask(UUID.randomUUID().toString(), groupId, size)
        val first = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT,
            maskId = firstMask.id, groupMask = firstMask)
        val second = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT,
            maskId = secondMask.id, groupMask = secondMask)
        fun rectangle(left: Double, top: Double, right: Double, bottom: Double) =
            ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(left, top, right, bottom))))
        val composition = ProGroupMask(UUID.randomUUID().toString(), groupId, size,
            rectangle(16.0 / WIDTH, 8.0 / HEIGHT, 112.0 / WIDTH, 88.0 / HEIGHT))
        val channel = ProSavedSelectionChannel(UUID.randomUUID().toString(), "Center rectangle",
            rectangle(.25, .25, .75, .75))
        val group = ProLayerNode.Group(groupId, "Filter selection",
            listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))), mask = composition,
            effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(first, second)))
        val baseline = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size,
            layerTree = ProLayerTree(listOf(group)), savedSelections = ProSavedSelections(listOf(channel)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()

        fun mask(effectId: String = first.id) = requireNotNull(
            (work.document.value.layerTree!!.node(groupId) as ProLayerNode.Group)
                .effectStack!!.effects.single { it.id == effectId }.groupMask)
        fun assertOwners() {
            assertEquals(composition, (work.document.value.layerTree!!.node(groupId) as ProLayerNode.Group).mask)
            assertEquals(secondMask, mask(second.id))
            assertEquals(baseline.savedSelections, work.document.value.savedSelections)
            assertEquals(photo, work.document.value.layers.single())
            assertEquals(firstMask.id, mask().id)
        }
        fun openMask() {
            rule.openProTool("Layers")
            tag("pro-group-" + groupId)
            rule.openProTool("Effects")
            tag("pro-effect-instance-" + first.id)
            tag("pro-group-effect-mask-open")
            waitForEditableCanvas()
        }
        fun input(id: String, value: String, scroll: Boolean = true) {
            val field = rule.onNodeWithTag(id)
            if (scroll) field.performScrollTo()
            field.assertIsDisplayed().assertIsEnabled()
            field.performSemanticsAction(SemanticsActions.SetText) { set ->
                assertTrue(set(androidx.compose.ui.text.AnnotatedString(value)))
            }
            field.assert(hasText(value, substring = false))
        }
        fun refinement(edit: String, radius: Int, cancel: Boolean = false) {
            tag("pro-effect-mask-" + edit)
            input("pro-effect-mask-" + edit + "-radius", radius.toString(), scroll = false)
            if (cancel) tapText("Cancel") else
                rule.onNodeWithTag("pro-effect-mask-" + edit + "-apply").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
        }
        fun verify(step: ProAuthoredSelectionStep?, radius: Int, offset: Int = 0,
            extraHole: Boolean = false, chooseFormat: Boolean = false): IntArray {
            val pixels = exportPng(work, outputFolder, chooseFormat)
            assertKnownPixels(pixels, step, radius, offset, extraHole)
            assertOwners()
            return pixels
        }

        openMask()
        tag("pro-effect-mask-channels")
        val channelTag = "pro-effect-mask-channel-" + channel.id
        val staleChannel = requireNotNull(rule.onNodeWithTag(channelTag).performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag(channelTag)
        rule.waitUntil(15_000) { mask().selection == channel.selection }
        assertEquals(firstMask.coverage, mask().coverage)
        assertEquals(138, JSONObject(ProStore.encode(work.document.value)).getInt("version"))
        val copied = snapshot(work)
        rule.runOnIdle {
            staleChannel()
            assertEquals(copied.document, work.document.value)
            assertEquals(copied.session.history, work.session.value.history)
        }
        val hardPixels = verify(null, 0, chooseFormat = true)
        openMask()
        refinement("feather", 4, cancel = true)
        assertEquals(copied.document, work.document.value)
        assertEquals(copied.session.history, work.session.value.history)
        refinement("feather", 4)
        rule.waitUntil(15_000) { mask().selection?.refinement?.radiusPx == 4 }
        val feathered = snapshot(work)
        assertEquals(copied.session.history.undo.size + 1, feathered.session.history.undo.size)
        val featheredPixels = verify(ProAuthoredSelectionStep.FEATHER, 4)
        assertFalse(hardPixels.contentEquals(featheredPixels))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == copied.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == feathered.document }

        openMask()
        refinement("feather", 0)
        rule.waitUntil(15_000) { mask().selection?.refinement == null }
        refinement("grow", 3)
        rule.waitUntil(15_000) { mask().selection?.refinement?.step == ProAuthoredSelectionStep.GROW }
        verify(ProAuthoredSelectionStep.GROW, 3)
        openMask()
        refinement("grow", 0)
        rule.waitUntil(15_000) { mask().selection?.refinement == null }
        refinement("shrink", 2)
        rule.waitUntil(15_000) { mask().selection?.refinement?.step == ProAuthoredSelectionStep.SHRINK }
        verify(ProAuthoredSelectionStep.SHRINK, 2)

        openMask()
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
        val beforePaint = snapshot(work)
        canvas.performTouchInput {
            val scale = minOf(width.toFloat() / WIDTH, height.toFloat() / HEIGHT)
            click(center + Offset(16f * scale, -12f * scale))
        }
        rule.waitUntil(15_000) { mask().coverage.strokes.size == 2 }
        // The document callback precedes the SideEffect that publishes retained history.
        // Await that exact checkpoint, not just the newly painted document.
        rule.waitUntil(15_000) {
            val retained = work.session.value.history
            retained.undo.size == beforePaint.session.history.undo.size + 1 &&
                retained.undo.lastOrNull()?.document == beforePaint.document &&
                retained.undo.dropLast(1) == beforePaint.session.history.undo &&
                retained.redo.isEmpty()
        }
        val afterPaint = snapshot(work)
        assertEquals(beforePaint.session.history.undo.size + 1, afterPaint.session.history.undo.size)
        assertEquals(beforePaint.document, afterPaint.session.history.undo.last().document)
        assertEquals(beforePaint.session.history.undo, afterPaint.session.history.undo.dropLast(1))
        assertTrue(afterPaint.session.history.redo.isEmpty())
        assertEquals(channel.selection.operations, mask().selection!!.operations)
        val painted = mask()
        tag("pro-effect-mask-clear-selection")
        rule.waitUntil(15_000) { mask().selection == null }
        assertEquals(painted.coverage, mask().coverage)
        assertEquals(painted.placement, mask().placement)
        assertEquals(136, JSONObject(ProStore.encode(work.document.value)).getInt("version"))
        history("Undo")
        rule.waitUntil(15_000) { mask() == painted }
        openMask()
        tag("pro-effect-mask-link")
        rule.waitUntil(15_000) { mask().placement.linked }
        tag("pro-effect-mask-position")
        input("pro-effect-mask-position-left", "8")
        rule.onNodeWithTag("pro-effect-mask-position-apply").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { mask().placement.x == 8.0 / WIDTH }
        val finalDocument = work.document.value
        val finalPixels = verify(ProAuthoredSelectionStep.SHRINK, 2, offset = 8, extraHole = true)

        // Captured actions lose authority after their dialog is canceled and another effect is selected.
        openMask()
        tag("pro-effect-mask-shrink")
        input("pro-effect-mask-shrink-radius", "3", scroll = false)
        val staleApply = requireNotNull(rule.onNodeWithTag("pro-effect-mask-shrink-apply")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tapText("Cancel")
        tag("pro-effect-mask-back")
        tag("pro-effect-instance-" + second.id)
        val finalHistory = work.session.value.history
        rule.runOnIdle {
            staleApply()
            assertEquals(finalDocument, work.document.value)
            assertEquals(finalHistory, work.session.value.history)
        }
        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(finalDocument, saved.content.document)
        assertEquals(138, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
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
        assertArrayEquals(finalPixels, verify(ProAuthoredSelectionStep.SHRINK, 2,
            offset = 8, extraHole = true, chooseFormat = true))
        assertArrayEquals(sourceBytes, bytes(work.photo))
    }

    private fun assertKnownPixels(
        pixels: IntArray, step: ProAuthoredSelectionStep?, radius: Int, offset: Int, extraHole: Boolean
    ) {
        fun base(x: Int, y: Int) = x in (32 + offset) until (96 + offset) && y in 24 until 72
        fun selected(x: Int, y: Int): Int {
            if (step == null) return if (base(x, y)) 255 else 0
            if (step == ProAuthoredSelectionStep.FEATHER) {
                var sum = 0
                for (dy in -radius..radius) for (dx in -radius..radius) {
                    if (base(x + dx, y + dy)) sum += 255 * (radius + 1 - kotlin.math.abs(dx)) *
                        (radius + 1 - kotlin.math.abs(dy))
                }
                val side = (radius + 1) * (radius + 1)
                return (sum + side * side / 2) / (side * side)
            }
            var found = step == ProAuthoredSelectionStep.SHRINK
            for (dy in -radius..radius) for (dx in -radius..radius) {
                if (dx * dx + dy * dy > radius * radius) continue
                val value = base(x + dx, y + dy)
                found = if (step == ProAuthoredSelectionStep.GROW) found || value else found && value
            }
            return if (found) 255 else 0
        }
        var checked = 0
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val pixel = pixels[y * WIDTH + x]
            if (x !in 16 until 112 || y !in 8 until 88) {
                assertEquals("Separate composition boundary $x,$y", Color.TRANSPARENT, pixel)
                continue
            }
            assertEquals(255, Color.alpha(pixel))
            val distances = mutableListOf(kotlin.math.hypot(x + .5 - (64 + offset), y + .5 - 48))
            if (extraHole) distances += kotlin.math.hypot(x + .5 - (80 + offset), y + .5 - 36)
            if (distances.any { kotlin.math.abs(it - 4.8) < 1.5 }) continue
            val coverage = if (distances.any { it < 4.8 }) 0 else selected(x, y)
            // First masked Invert interpolates 64->191; the independent second Invert reverses its result.
            val afterFirst = (64 * (255 - coverage) + 191 * coverage + 127) / 255
            val value = 255 - afterFirst
            assertEquals("Independent coverage/effect result $x,$y", Color.rgb(value, value, value), pixel)
            checked++
        }
        assertTrue("All stable interiors and every vector feather edge checked", checked > 7_000)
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
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pfs-").toFile()
        var outputFolder: File? = null
        var fixture: Work? = null
        var testFailure: Throwable? = null
        try {
            // These are ordinary picker fixtures. The Pro package root requires canonical original fingerprints.
            val fixtureRoot = File(activity.filesDir, "collage-package-sources-v1")
            check(fixtureRoot.isDirectory || fixtureRoot.mkdirs())
            val mediaFolder = Files.createTempDirectory(fixtureRoot.toPath(), "pfsm-").toFile()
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

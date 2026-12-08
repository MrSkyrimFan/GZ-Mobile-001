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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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

@RunWith(AndroidJUnit4::class)
class ProBevelMaskUiTest {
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

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession)

    @Test fun groupBevelMaskUsesSavedSelectionPaintAndNamedReopen() = withWork(
        projectName = "Bevel mask controls"
    ) { work, outputFolder ->
        val sourceBytes = bytes(work.photo)
        val size = ProPixelSize(WIDTH, HEIGHT)
        val photo = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Original photo")
            .withNewLayerId(), size)
        val groupId = UUID.randomUUID().toString()
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val bevel = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE,
            amount = 1f, groupInsetBevel = true)
        fun rectangle(left: Double, top: Double, right: Double, bottom: Double) =
            ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(left, top, right, bottom))))
        val composition = ProGroupMask(UUID.randomUUID().toString(), groupId, size,
            rectangle(0.0, 0.0, 1.0, .625))
        val channel = ProSavedSelectionChannel(UUID.randomUUID().toString(), "Left half",
            rectangle(0.0, 0.0, .5, 1.0))
        val group = ProLayerNode.Group(groupId, "Bevel mask",
            listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))), mask = composition,
            effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(invert, bevel)))
        val baseline = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size,
            layerTree = ProLayerTree(listOf(group)), savedSelections = ProSavedSelections(listOf(channel)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        waitForEditableCanvas()

        fun currentGroup() = work.document.value.layerTree!!.node(groupId) as ProLayerNode.Group
        fun mask() = requireNotNull(currentGroup().effectStack!!.effects.single { it.id == bevel.id }.groupMask)
        fun assertOwners(identity: String) {
            val current = currentGroup()
            assertEquals(group.id, current.id)
            assertEquals(group.children, current.children)
            assertEquals(composition, current.mask)
            assertEquals(listOf(invert.id, bevel.id), current.effectStack!!.effects.map { it.id })
            assertEquals(invert, current.effectStack!!.effects[0])
            assertEquals(photo, work.document.value.layers.single())
            assertEquals(baseline.savedSelections, work.document.value.savedSelections)
            assertEquals(identity, mask().id)
            assertEquals(groupId, mask().groupId)
            assertEquals(size, mask().artboard)
            assertEquals(identity, current.effectStack!!.effects[1].maskId)
            assertTrue(current.effectStack!!.effects[1].isSpatial)
        }
        fun openEffects() {
            rule.openProTool("Layers")
            tag("pro-group-" + groupId)
            rule.openProTool("Effects")
            tag("pro-effect-instance-" + bevel.id)
        }
        fun openMask() {
            openEffects()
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

        openEffects()
        rule.onNodeWithText("Add effect mask", substring = false).performScrollTo().assertIsDisplayed().assertIsEnabled()
        val beforeAdd = snapshot(work)
        tag("pro-group-effect-mask-open")
        rule.waitUntil(15_000) { currentGroup().effectStack!!.effects[1].groupMask != null }
        val added = checkpoint(work, beforeAdd)
        val identity = mask().id
        assertTrue(mask().coverage.strokes.isEmpty())
        assertNull(mask().selection)
        assertEquals(139, JSONObject(ProStore.encode(work.document.value)).getInt("version"))
        assertOwners(identity)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == beforeAdd.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == added.document }
        checkpoint(work, beforeAdd)

        openMask()
        val beforeSelection = snapshot(work)
        tag("pro-effect-mask-channels")
        tag("pro-effect-mask-channel-" + channel.id)
        rule.waitUntil(15_000) { mask().selection == channel.selection }
        checkpoint(work, beforeSelection)
        assertTrue(mask().coverage.strokes.isEmpty())
        val beforeGrow = snapshot(work)
        tag("pro-effect-mask-grow")
        // Refinement radius and fixed dialog footer are not inside a scroll container.
        input("pro-effect-mask-grow-radius", "2", scroll = false)
        rule.onNodeWithTag("pro-effect-mask-grow-apply").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { mask().selection?.refinement?.step == ProAuthoredSelectionStep.GROW &&
            mask().selection?.refinement?.radiusPx == 2 }
        checkpoint(work, beforeGrow)
        assertEquals(channel.selection.operations, mask().selection!!.operations)
        assertOwners(identity)

        tapText("Partial effect", scroll = true)
        progress("pro-effect-mask-coverage", 128f, 96f)
        progress("pro-effect-mask-radius", .05f, .15f)
        progress("pro-effect-mask-softness", 0f, .15f)
        for (label in listOf("Effect coverage · 50%", "Brush radius · 5%", "Softness · 0%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        val beforePaint = snapshot(work)
        canvas.performTouchInput {
            val scale = minOf(width.toFloat() / WIDTH, height.toFloat() / HEIGHT)
            click(center + Offset(-7.5f * scale, -15.5f * scale))
        }
        rule.waitUntil(15_000) { mask().coverage.strokes.size == 1 }
        val painted = checkpoint(work, beforePaint)
        val paintedMask = mask()
        assertEquals(128, paintedMask.coverage.strokes.single().target)
        assertEquals(.05f, paintedMask.coverage.strokes.single().radius, .0001f)
        assertEquals(1f, paintedMask.coverage.strokes.single().hardness, 0f)
        assertEquals(channel.selection.operations, paintedMask.selection!!.operations)
        assertOwners(identity)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == beforePaint.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == painted.document }
        checkpoint(work, beforePaint)
        val paintedPixels = exportPng(work, outputFolder, chooseFormat = true)
        assertKnownPixels(paintedPixels, offset = 0)

        openMask()
        val beforeLink = snapshot(work)
        tag("pro-effect-mask-link")
        rule.waitUntil(15_000) { mask().placement.linked }
        checkpoint(work, beforeLink)
        val beforePosition = snapshot(work)
        tag("pro-effect-mask-position")
        input("pro-effect-mask-position-left", "8")
        rule.onNodeWithTag("pro-effect-mask-position-apply").assertIsDisplayed().assertIsEnabled()
        rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        val cancelledPosition = snapshot(work)
        assertEquals(beforePosition.document, cancelledPosition.document)
        assertEquals(beforePosition.session.history, cancelledPosition.session.history)
        assertEquals(beforePosition.session.contentRevision, cancelledPosition.session.contentRevision)
        assertEquals(beforePosition.session.sourceRevision, cancelledPosition.session.sourceRevision)
        assertOwners(identity)
        tag("pro-effect-mask-position")
        input("pro-effect-mask-position-left", "4")
        rule.onNodeWithTag("pro-effect-mask-position-apply").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { mask().placement.x == 4.0 / WIDTH }
        val placed = checkpoint(work, beforePosition)
        assertEquals(paintedMask.coverage, mask().coverage)
        assertEquals(paintedMask.selection, mask().selection)
        assertOwners(identity)
        val finalPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertKnownPixels(finalPixels, offset = 4)
        assertFalse("Position changes the effect coverage without changing source pixels", paintedPixels.contentEquals(finalPixels))
        assertEquals(placed.document, work.document.value)

        // Retire the whole panel before replaying a callback; a retained live button is not stale.
        openMask()
        val retiredLink = requireNotNull(rule.onNodeWithTag("pro-effect-mask-link").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effect-mask-back")
        tag("pro-effect-instance-" + invert.id)
        val stable = snapshot(work)
        rule.runOnIdle {
            retiredLink()
            assertEquals(stable.document, work.document.value)
            assertEquals(stable.session.history, work.session.value.history)
        }
        tag("pro-effect-actions-open")
        waitText("No saved actions")
        rule.onNodeWithTag("pro-effect-action-save-open").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText("Bevel mask has a spatial or masked effect that cannot be replaced by a saved action.",
            substring = false).performScrollTo().assertIsDisplayed()
        tapText("Close")
        assertEquals(stable.document, work.document.value)
        assertEquals(stable.session.history, work.session.value.history)

        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(stable.document, saved.content.document)
        assertEquals(139, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == stable.document &&
            work.session.value.saveTarget.savedRef == saved.project }
        waitForEditableCanvas()
        assertOwners(identity)
        val reopenedPixels = exportPng(work, outputFolder, chooseFormat = true)
        assertKnownPixels(reopenedPixels, offset = 4)
        assertArrayEquals(finalPixels, reopenedPixels)
        assertArrayEquals(sourceBytes, bytes(work.photo))
        assertEquals(3, work.outputPickers)
    }

    private fun checkpoint(work: Work, before: Snapshot): Snapshot {
        // onDocument precedes the SideEffect that publishes the retained session history.
        rule.waitUntil(15_000) {
            val history = work.session.value.history
            history.undo.size == before.session.history.undo.size + 1 &&
                history.undo.lastOrNull()?.document == before.document &&
                history.undo.dropLast(1) == before.session.history.undo && history.redo.isEmpty()
        }
        val after = snapshot(work)
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertEquals(before.session.history.undo, after.session.history.undo.dropLast(1))
        assertTrue(after.session.history.redo.isEmpty())
        return after
    }

    private fun progress(id: String, value: Float, alternate: Float) {
        val slider = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
        if (slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current == value) {
            slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(alternate)) }
            assertEquals(alternate, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, .0001f)
        }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        assertEquals(value, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, .0001f)
    }

    private fun assertKnownPixels(pixels: IntArray, offset: Int) {
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val inside = x in 16 until 48 && y in 16 until 40
            assertEquals("Independent source and Group composition alpha at $x,$y",
                if (inside) 255 else 0, Color.alpha(pixels[y * WIDTH + x]))
            if (!inside) assertEquals("No bevel expansion at $x,$y", Color.TRANSPARENT, pixels[y * WIDTH + x])
        }
        fun gray(x: Int, y: Int, value: Int) =
            assertEquals("Independent bevel coverage at $x,$y", Color.rgb(value, value, value), pixels[y * WIDTH + x])
        // Incoming Invert gray189, full radius1 bevel gray212, partial128 coverage gives gray201.
        gray(16, 24, 212)
        gray(24 + offset, 16, 201)
        gray(33 + offset, 16, 212)
        gray(34 + offset, 16, 189)
        gray(47, 32, 189)
        gray(32, 32, 189)
        if (offset != 0) gray(24, 16, 212)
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
        sourcePixel: (Int) -> Int = { index ->
            if (index % WIDTH in 16 until 48 && index / WIDTH in 16 until 48) Color.rgb(66, 66, 66)
            else Color.TRANSPARENT
        }, projectName: String? = null, test: (Work, File) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pbm-").toFile()
        var outputFolder: File? = null
        var fixture: Work? = null
        var testFailure: Throwable? = null
        try {
            // These are ordinary picker fixtures. The Pro package root requires canonical original fingerprints.
            val fixtureRoot = File(activity.filesDir, "collage-package-sources-v1")
            check(fixtureRoot.isDirectory || fixtureRoot.mkdirs())
            val mediaFolder = Files.createTempDirectory(fixtureRoot.toPath(), "pbmm-").toFile()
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
                projectName ?:  "Bevel mask " + System.nanoTime().toString().takeLast(10))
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
        const val WIDTH = 64
        const val HEIGHT = 64
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

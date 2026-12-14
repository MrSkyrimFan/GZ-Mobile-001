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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProStyleMaskUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var outputPickers = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession)

    @Test fun groupStyleMasksKeepIndependentCoverageAndReopen() = withWork { work, outputFolder ->
        val sourceBytes = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Half-alpha original", layerId = id(1)),
            size, placementId = id(2))
        val groupId = id(3)
        val invert = ProEffectInstance(id(4), ProPixelEffect.INVERT)
        val shadow = ProEffectInstance(id(5), ProPixelEffect.NONE,
            amount = ProGroupShadow.amount(4), groupShadow = true,
            groupShadowColor = ProGroupStrokeColor.WHITE)
        val stroke = ProEffectInstance(id(6), ProPixelEffect.NONE,
            amount = ProGroupStroke.amount(2), groupOuterStroke = ProGroupStrokeColor.WHITE)
        fun rectangle(left: Double, top: Double, right: Double, bottom: Double) =
            ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(left, top, right, bottom))))
        val composition = ProGroupMask(id(7), groupId, size, rectangle(0.0, 0.0, 1.0, 50.0 / EDGE))
        val left = ProSavedSelectionChannel(id(8), "Shadow left", rectangle(0.0, 0.0, .5, 1.0))
        val right = ProSavedSelectionChannel(id(9), "Stroke right", rectangle(.5, 0.0, 1.0, 1.0))
        val group = ProLayerNode.Group(groupId, "Independent styles",
            listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))), mask = composition,
            effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId),
                listOf(invert, shadow, stroke)))
        val baseline = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size,
            layerTree = ProLayerTree(listOf(group)), savedSelections = ProSavedSelections(listOf(left, right)))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        openNamed(work, baseline)

        fun currentGroup() = work.document.value.layerTree!!.node(groupId) as ProLayerNode.Group
        fun effect(effectId: String) = currentGroup().effectStack!!.effects.single { it.id == effectId }
        fun mask(effectId: String) = requireNotNull(effect(effectId).groupMask)
        fun openEffect(effectId: String) {
            rule.openProTool("Layers")
            tag("pro-group-" + groupId)
            rule.openProTool("Effects")
            rule.onNodeWithTag("pro-effects-order").performScrollTo().assertIsDisplayed()
            tag("pro-effect-instance-" + effectId)
            rule.onNodeWithTag("pro-effect-instance-" + effectId).assertIsSelected()
        }
        fun openMask(effectId: String) {
            openEffect(effectId)
            tag("pro-group-effect-mask-open")
            await(work, "Selected style mask controls") {
                rule.onAllNodesWithTag("pro-effect-mask-panel").fetchSemanticsNodes().isNotEmpty()
            }
            waitForEditableCanvas(work)
        }
        val inputRange = ProEffectBrightnessRange(200, 255, channel = ProEffectRangeChannel.RED)
        for (effectId in listOf(shadow.id, stroke.id)) {
            openEffect(effectId)
            val beforeRange = snapshot(work)
            tag("pro-effects-brightness-open")
            tag("pro-effects-range-channel-red")
            rule.onNodeWithTag("pro-effects-range-channel-red").assertIsSelected()
            // The default maximum is191; raise it before entering a minimum of200.
            progress("pro-effects-brightness-max", 255f)
            progress("pro-effects-brightness-min", 200f)
            progress("pro-effects-brightness-softness", 0f)
            tag("pro-effects-brightness-apply")
            await(work, "Incoming red range on " + effectId) { effect(effectId).brightnessRange == inputRange }
            checkpoint(work, beforeRange)
        }

        openEffect(shadow.id)
        val beforeShadow = snapshot(work)
        tag("pro-group-effect-mask-open")
        await(work, "Create shadow's own mask") { effect(shadow.id).groupMask != null }
        checkpoint(work, beforeShadow)
        val shadowIdentity = mask(shadow.id).id
        assertFalse(mask(shadow.id).placement.linked)
        val beforeLeft = snapshot(work)
        tag("pro-effect-mask-channels")
        tag("pro-effect-mask-channel-" + left.id)
        await(work, "Apply independent left selection to shadow") { mask(shadow.id).selection == left.selection }
        checkpoint(work, beforeLeft)

        openEffect(stroke.id)
        val beforeStroke = snapshot(work)
        tag("pro-group-effect-mask-open")
        await(work, "Create stroke's different mask") { effect(stroke.id).groupMask != null }
        checkpoint(work, beforeStroke)
        val strokeIdentity = mask(stroke.id).id
        assertFalse(mask(stroke.id).placement.linked)
        val beforeRight = snapshot(work)
        tag("pro-effect-mask-channels")
        tag("pro-effect-mask-channel-" + right.id)
        await(work, "Apply independent right selection to stroke") { mask(stroke.id).selection == right.selection }
        checkpoint(work, beforeRight)

        fun assertOwners() {
            val current = currentGroup()
            val shadowMask = mask(shadow.id)
            val strokeMask = mask(stroke.id)
            assertEquals(group.id, current.id)
            assertEquals(group.children, current.children)
            assertEquals(composition, current.mask)
            assertEquals(photo, work.document.value.layers.single())
            assertEquals(baseline.savedSelections, work.document.value.savedSelections)
            assertEquals(listOf(invert.id, shadow.id, stroke.id), current.effectStack!!.effects.map { it.id })
            assertEquals(invert, effect(invert.id))
            assertEquals(shadow.copy(brightnessRange = inputRange, maskId = shadowIdentity, groupMask = shadowMask),
                effect(shadow.id))
            assertEquals(stroke.copy(brightnessRange = inputRange, maskId = strokeIdentity, groupMask = strokeMask),
                effect(stroke.id))
            assertEquals(3, setOf(composition.id, shadowMask.id, strokeMask.id).size)
            assertEquals(shadowIdentity, shadowMask.id)
            assertEquals(strokeIdentity, strokeMask.id)
            for (owned in listOf(shadowMask, strokeMask)) {
                assertEquals(groupId, owned.groupId)
                assertEquals(size, owned.artboard)
            }
            assertEquals(left.selection, shadowMask.selection)
            assertEquals(right.selection, strokeMask.selection)
            assertTrue(strokeMask.coverage.strokes.isEmpty())
        }
        assertOwners()

        openMask(shadow.id)
        tapText("Partial effect", scroll = true)
        rule.onNodeWithText("Partial effect", substring = false).assertIsSelected()
        progress("pro-effect-mask-coverage", 128f)
        progress("pro-effect-mask-radius", .05f)
        progress("pro-effect-mask-softness", 0f)
        val beforePaint = snapshot(work)
        canvas.assertIsDisplayed().performTouchInput {
            val scale = minOf(width.toFloat() / EDGE, height.toFloat() / EDGE)
            click(center + Offset(-7.5f * scale, -7.5f * scale))
        }
        await(work, "One partial shadow-mask dab at native24.5,24.5") {
            mask(shadow.id).coverage.strokes.size == 1
        }
        val painted = checkpoint(work, beforePaint)
        val paintedMask = mask(shadow.id)
        assertEquals(128, paintedMask.coverage.strokes.single().target)
        assertEquals(.05f, paintedMask.coverage.strokes.single().radius, .0001f)
        assertEquals(1f, paintedMask.coverage.strokes.single().hardness, 0f)
        assertOwners()
        undoRedo(work, beforePaint.document, painted.document)
        val paintedPixels = exportPng(work, outputFolder, chooseFormat = true)
        assertKnownPixels(paintedPixels, offset = 0)

        openMask(shadow.id)
        val beforeLink = snapshot(work)
        tag("pro-effect-mask-link")
        await(work, "Link only the selected shadow mask") { mask(shadow.id).placement.linked }
        checkpoint(work, beforeLink)
        assertFalse(mask(stroke.id).placement.linked)
        val beforePosition = snapshot(work)
        tag("pro-effect-mask-position")
        input("pro-effect-mask-position-left", "8")
        rule.onNodeWithTag("pro-effect-mask-position-apply").assertIsDisplayed().assertIsEnabled()
        rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        await(work, "Cancel mask position returns to selected editor") {
            rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(beforePosition, snapshot(work))
        assertOwners()

        tag("pro-effect-mask-position")
        input("pro-effect-mask-position-left", "4")
        // The dialog footer is outside its scrolling field column.
        rule.onNodeWithTag("pro-effect-mask-position-apply").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        await(work, "Move linked shadow coverage four native pixels") {
            mask(shadow.id).placement.x == 4.0 / EDGE
        }
        val placed = checkpoint(work, beforePosition)
        assertEquals(paintedMask.coverage, mask(shadow.id).coverage)
        assertOwners()
        undoRedo(work, beforePosition.document, placed.document)

        openMask(shadow.id)
        val retiredLink = requireNotNull(rule.onNodeWithTag("pro-effect-mask-link").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effect-mask-back")
        tag("pro-effect-instance-" + stroke.id)
        rule.onNodeWithTag("pro-effect-instance-" + stroke.id).assertIsSelected()
        tag("pro-group-effect-mask-open")
        waitText(work, "Effect mask · Outer stroke")
        val otherAttachment = snapshot(work)
        rule.runOnIdle { retiredLink() }
        assertEquals(otherAttachment, snapshot(work))
        assertTrue(mask(shadow.id).placement.linked)
        assertFalse(mask(stroke.id).placement.linked)
        assertOwners()

        // A fresh action on the selected attachment remains usable after the refusal.
        tag("pro-effect-mask-link")
        await(work, "Fresh Link affects only the selected stroke mask") { mask(stroke.id).placement.linked }
        checkpoint(work, otherAttachment)
        assertEquals(composition, currentGroup().mask)
        val placedGroup = placed.document.layerTree!!.node(groupId) as ProLayerNode.Group
        assertEquals(placedGroup.effectStack!!.effects.single { it.id == shadow.id }, effect(shadow.id))
        val beforeUnlink = snapshot(work)
        tag("pro-effect-mask-link")
        await(work, "Restore the stroke's fixed-canvas attachment") { !mask(stroke.id).placement.linked }
        checkpoint(work, beforeUnlink)
        assertOwners()
        val finalDocument = work.document.value
        val finalPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertKnownPixels(finalPixels, offset = 4)
        assertFalse(paintedPixels.contentEquals(finalPixels))
        assertEquals(baseline, ProStore.loadNamed(work.context, work.name)?.content?.document)
        assertArrayEquals(sourceBytes, bytes(work.photo))

        option("Save project")
        await(work, "Save exact named style-mask document") {
            val saved = ProStore.loadNamed(work.context, work.name)
            saved != null && saved.content.document == finalDocument && work.session.value.saveTarget.savedRef == saved.project
        }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        val savedOwner = work.session.value.ownerId
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText(work, "Open a photo or create a canvas from Options.")
        openNamed(work, finalDocument)
        assertNotEquals(savedOwner, work.session.value.ownerId)
        assertEquals(saved.project, work.session.value.saveTarget.savedRef)
        assertOwners()
        assertTrue(mask(shadow.id).placement.linked)
        assertEquals(4.0 / EDGE, mask(shadow.id).placement.x, 0.0)
        assertFalse(mask(stroke.id).placement.linked)
        openMask(shadow.id)
        rule.onNodeWithTag("pro-effect-mask-link").performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("Unlink effect mask", substring = false).assertIsDisplayed()
        val reopenedPixels = exportPng(work, outputFolder, chooseFormat = true)
        assertKnownPixels(reopenedPixels, offset = 4)
        assertArrayEquals(finalPixels, reopenedPixels)
        assertArrayEquals(sourceBytes, bytes(work.photo))
        assertEquals(3, work.outputPickers)
    }

    private fun checkpoint(work: Work, before: Snapshot): Snapshot {
        await(work, "One complete history checkpoint") {
            val history = work.session.value.history
            history.undo.size == before.session.history.undo.size + 1 &&
                history.undo.lastOrNull()?.document == before.document &&
                history.undo.dropLast(1) == before.session.history.undo && history.redo.isEmpty()
        }
        val after = snapshot(work)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
        assertEquals(before.session.ownerId, after.session.ownerId)
        assertEquals(before.session.saveTarget, after.session.saveTarget)
        return after
    }

    private fun undoRedo(work: Work, before: ProDocument, after: ProDocument) {
        history("Undo")
        await(work, "Undo restores exact prior document") { work.document.value == before }
        history("Redo")
        await(work, "Redo restores exact authored document") { work.document.value == after }
        await(work, "Redo history settles") { work.session.value.history.redo.isEmpty() }
    }

    private fun assertKnownPixels(pixels: IntArray, offset: Int) {
        fun pixel(x: Int, y: Int, alpha: Int, red: Int, green: Int, blue: Int) {
            val actual = pixels[y * EDGE + x]
            assertEquals("Alpha at $x,$y", alpha, Color.alpha(actual))
            // Straight RGB can round during Android's premultiply/unpremultiply conversion.
            assertEquals("Red at $x,$y", red.toDouble(), Color.red(actual).toDouble(), 2.0)
            assertEquals("Green at $x,$y", green.toDouble(), Color.green(actual).toDouble(), 2.0)
            assertEquals("Blue at $x,$y", blue.toDouble(), Color.blue(actual).toDouble(), 2.0)
        }
        // Original blue enters Invert as A128 and exits yellow. Red200..255 admits that
        // incoming yellow; testing the original red0 would wrongly suppress both styles.
        // A half mask adds32 behind A128, giving A160 and blue51. Full adds64: A192,blue85.
        pixel(24 + offset, 24, 160, 255, 255, 51)
        if (offset != 0) pixel(24, 24, 192, 255, 255, 85)
        pixel(40, 24, 192, 255, 255, 85)
        pixel(24, 49, 128, 255, 255, 255)
        pixel(49, 24, 128, 255, 255, 255)
        assertEquals("Independent Group composition mask clips completed style output",
            Color.TRANSPARENT, pixels[50 * EDGE + 24])
        assertEquals(Color.TRANSPARENT, pixels[4 * EDGE + 4])
    }

    private fun progress(id: String, value: Float) {
        val slider = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
        if (slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current != value) {
            slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }
        assertEquals(value,
            slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, .0001f)
    }

    private fun input(id: String, value: String) {
        val field = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
        field.performSemanticsAction(SemanticsActions.SetText) {
            assertTrue(it(androidx.compose.ui.text.AnnotatedString(value)))
        }
        field.assert(hasText(value, substring = false))
    }

    private fun openNamed(work: Work, expected: ProDocument) {
        option("Open project…")
        waitText(work, work.name)
        tapText(work.name, scroll = true)
        await(work, "Open named " + work.name) {
            work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
        }
        waitForEditableCanvas(work)
    }

    private fun await(work: Work, phase: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(15_000) { condition() }
        } catch (timeout: ComposeTimeoutException) {
            val effects = work.document.value.layerTree?.roots?.filterIsInstance<ProLayerNode.Group>()
                ?.flatMap { it.effectStack?.effects.orEmpty() }.orEmpty()
            timeout.addSuppressed(AssertionError(
                phase + ": layers=" + work.document.value.layers.size +
                    ", effects=" + effects.joinToString { it.id + ":" + it.groupMask?.placement } +
                    ", undo=" + work.session.value.history.undo.size +
                    ", saved=" + work.session.value.saveTarget.savedRef?.name))
            throw timeout
        }
    }

    private fun waitForEditableCanvas(work: Work) = await(work, "Editable composition ready") {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitText(work: Work, label: String, substring: Boolean = false) =
        await(work, "Visible text: " + label) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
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
        await(work, "Durable PNG and completed export journal") {
            val png = bytes(output)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        waitText(work, "Exported $EDGE × $EDGE.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        return try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally { image.recycle() }
    }

    private fun withWork(test: (Work, File) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "style-mask-").toFile()
        var outputFolder: File? = null
        var fixture: Work? = null
        var testFailure: Throwable? = null
        try {
            val fixtureRoot = File(activity.filesDir, "collage-package-sources-v1")
            check(fixtureRoot.isDirectory || fixtureRoot.mkdirs())
            val mediaFolder = Files.createTempDirectory(fixtureRoot.toPath(), "style-src-").toFile()
            outputFolder = mediaFolder
            val files = File(folder, "files").apply { check(mkdir()) }
            val context = object : ContextWrapper(activity) {
                override fun getFilesDir() = files
                override fun getCacheDir() = folder
            }
            val photo = ownedPng(mediaFolder, "source") { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = IntArray(EDGE * EDGE) {
                        if (it % EDGE in 16..47 && it / EDGE in 16..47) Color.argb(128, 0, 0, 255)
                        else Color.TRANSPARENT
                    }
                    bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally { bitmap.recycle() }
            }
            check(EmbeddedProSources.proof(context, photo) == null)
            val current = Work(context, photo, "Style mask controls")
            val picker = picker(current)
            fixture = current
            rule.setContent {
                if (current.mounted.value) key(current.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(
                                document = current.document.value, onDocument = { current.document.value = it },
                                onBack = {}, onSwitch = {},
                                session = current.session.value, onSession = { current.session.value = it })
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
                    try { check(folder.deleteRecursively()) }
                    finally { outputFolder?.let { check(it.deleteRecursively()) } }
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
                check(contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                work.outputPickers++
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(requireNotNull(work.output)))
            }
        }
    }

    private companion object {
        const val EDGE = 64
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
        fun id(index: Int) = "64ed0302-9a62-4726-b208-" + index.toString().padStart(12, '0')
    }
}

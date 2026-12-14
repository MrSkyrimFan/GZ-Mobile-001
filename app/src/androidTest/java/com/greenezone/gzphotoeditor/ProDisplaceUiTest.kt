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
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProDisplaceUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var outputPickers = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
        val effects get() = requireNotNull(layer.effectStack).effects
    }

    @Test fun incomingRangeAndCopiedMaskKeepDisplacementEditable() = withWork { work, outputFolder ->
        val original = bytes(work.photo)
        val size = ProPixelSize(EDGE, EDGE)
        val source = ProMaskSourceRef(
            MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) },
            original.size.toLong(), size)
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Displacement source", layerId = id(1)),
            size, placementId = id(2))
        val owner = requireNotNull(photo.effectOwner())
        val selection = ProColorRangeMask.build(size, sourcePixels(), ProColorRangeSettings(tolerance = 0),
            listOf(ProColorRangePick(11, 24, ProColorRangeOperation.ADD),
                ProColorRangePick(11, 48, ProColorRangeOperation.ADD))) {}
        assertEquals(24 * 48, selection.selectedPixels)
        val feather = ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)
        val photoMask = ProPaintedMask(id(3), id(1), id(2), source, enabled = false,
            colorRange = selection, colorRangeRefinement = feather)
        val conceal = ProMaskStroke(listOf(ProMaskPoint(26.5f / EDGE, 16.5f / EDGE)),
            .045f, 0, hardness = 1f)
        val mask = ProPaintedEffectMask(id(4), id(5), id(1), id(2), source,
            ProMaskCoverage(listOf(conceal)))
        val displacement = ProEffectInstance(id(5), ProPixelEffect.NONE, amount = 1f,
            maskId = mask.id, paintedMask = mask, displacement = ProDisplacement(id(2), source))
        val invert = ProEffectInstance(id(6), ProPixelEffect.INVERT)
        val baseline = ProDocument(listOf(photo.copy(paintedMask = photoMask,
            effectStack = ProEffectStack(owner, listOf(invert, displacement)))),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        assertTrue(ProStore.save(work.context, work.name, baseline))
        val originalNamed = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, originalNamed.project.name)
        val namedFile = File(work.context.filesDir, "gz_pro_projects").listFiles().orEmpty()
            .single { it.extension == "gzpro" }
        val originalNamedBytes = namedFile.readBytes()

        fun assertContents(state: Snapshot, effects: List<ProEffectInstance>) {
            val expectedLayer = baseline.layers.single().copy(effectStack = ProEffectStack(owner, effects))
            assertEquals(baseline.copy(layers = listOf(expectedLayer)), state.document)
            val actual = state.effects.single { it.id == displacement.id }
            assertEquals(source, actual.displacement?.source)
            assertEquals(photo.nativePlacementId, actual.displacement?.placementId)
            assertEquals(mask.coverage, actual.paintedMask?.coverage)
            assertEquals(photoMask, state.layer.paintedMask)
        }
        fun assertOriginalsKept() {
            assertArrayEquals(original, bytes(work.photo))
            assertEquals(originalNamed, ProStore.loadNamed(work.context, work.name))
            assertArrayEquals(originalNamedBytes, namedFile.readBytes())
        }
        fun openMask() {
            openEffects()
            select(displacement.id)
            tag("pro-effect-mask-open")
            waitText(work, "Effect mask · Displace horizontally")
        }

        openNamed(work, baseline)
        openMask()
        val copyTag = "pro-effect-mask-copy-refined-range"
        val retiredCopy = requireNotNull(rule.onNodeWithTag(copyTag).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effect-mask-back")
        select(invert.id)
        val otherSelected = snapshot(work)
        rule.runOnIdle { retiredCopy() }
        rule.waitForIdle()
        assertEquals(otherSelected, snapshot(work))
        assertOriginalsKept()

        select(displacement.id)
        tag("pro-effect-mask-open")
        waitText(work, "Effect mask · Displace horizontally")
        val beforeCopy = snapshot(work)
        tag(copyTag)
        val copiedMask = mask.copy(refinedRange = ProEffectMaskRange(selection, feather))
        val copiedEffect = displacement.copy(paintedMask = copiedMask)
        await(work, "Fresh copy after the selected-effect callback was retired") {
            work.document.value.layers.singleOrNull()?.effectStack?.effects?.lastOrNull()?.paintedMask == copiedMask
        }
        val copied = checkpoint(work, beforeCopy)
        assertContents(copied, listOf(invert, copiedEffect))
        waitText(work, "Base · Refined photo Color range")
        rule.onNodeWithTag(copyTag).assertDoesNotExist()
        rule.onNodeWithTag("pro-effect-mask-base-position-open").assertDoesNotExist()
        assertNull(copiedMask.refinedRange?.fixedAttachment)
        assertOriginalsKept()
        tag("pro-effect-mask-back")
        select(displacement.id)

        val beforeBrightness = snapshot(work)
        stageRange(ProEffectRangeChannel.BRIGHTNESS)
        tag("pro-effects-brightness-cancel")
        assertEquals(beforeBrightness, snapshot(work))
        assertOriginalsKept()
        stageRange(ProEffectRangeChannel.BRIGHTNESS)
        tag("pro-effects-brightness-apply")
        val brightnessRange = ProEffectBrightnessRange(160, 255)
        val brightEffect = copiedEffect.copy(brightnessRange = brightnessRange)
        await(work, "Brightness input range applied to the copied-mask displacement") {
            work.document.value.layers.singleOrNull()?.effectStack?.effects?.lastOrNull() == brightEffect
        }
        val brightness = checkpoint(work, beforeBrightness)
        assertContents(brightness, listOf(invert, brightEffect))
        val brightPixels = exportPng(work, outputFolder, chooseFormat = true)
        // Upper input after Invert is (191,127,63), brightness 136: the range refuses it.
        assertPixel(brightPixels, 26, 24, UPPER_INPUT)
        assertPixel(brightPixels, 31, 24, UPPER_INPUT)
        assertPixel(brightPixels, 26, 16, UPPER_INPUT)
        // Lower input is yellow, brightness 237. Feather191 mixes yellow toward cyan.
        assertPixel(brightPixels, 31, 48, Color.argb(128, 64, 255, 191), tolerance = 2)
        assertAlphaAndBounds(brightPixels)

        openEffects()
        select(displacement.id)
        val beforeRed = snapshot(work)
        stageRange(ProEffectRangeChannel.RED)
        tag("pro-effects-brightness-apply")
        val redRange = brightnessRange.copy(channel = ProEffectRangeChannel.RED)
        val redEffect = copiedEffect.copy(brightnessRange = redRange)
        await(work, "Red input range applied without replacing the displacement or its mask") {
            work.document.value.layers.singleOrNull()?.effectStack?.effects?.lastOrNull() == redEffect
        }
        val red = checkpoint(work, beforeRed)
        assertContents(red, listOf(invert, redEffect))
        val redPixels = exportPng(work, outputFolder, chooseFormat = false)
        // Original upper RGB has luminance119.0144: 16px displacement samples x+7.46757.
        // At x26 and x31 both taps are in the other strip, whose inverted RGB is (64,192,128).
        assertPixel(redPixels, 26, 24, UPPER_DONOR)
        assertPixel(redPixels, 31, 24, Color.rgb(96, 176, 112))
        assertPixel(redPixels, 26, 16, UPPER_INPUT)
        assertPixel(redPixels, 31, 48, Color.argb(128, 64, 255, 191), tolerance = 2)
        assertAlphaAndBounds(redPixels)

        openMask()
        val beforeGrow = snapshot(work)
        stageGrow(work)
        val retiredApply = requireNotNull(rule.onNodeWithTag("pro-color-range-refine-apply")
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-color-range-refine-cancel")
        assertEquals(beforeGrow, snapshot(work))
        assertOriginalsKept()
        stageGrow(work)
        val freshReview = snapshot(work)
        rule.runOnIdle { retiredApply() }
        rule.waitForIdle()
        assertEquals(freshReview, snapshot(work))
        rule.onNodeWithTag("pro-color-range-refine-apply").assertIsEnabled()
        waitText(work, "Radius · 2 original px")
        tag("pro-color-range-refine-apply")
        val grow = ProColorRangeRefinement(ProColorRangeRefinementOperation.GROW, 2)
        val grownMask = mask.copy(refinedRange = ProEffectMaskRange(selection, grow))
        val grownEffect = redEffect.copy(paintedMask = grownMask)
        await(work, "Fresh refinement Apply after Cancel and the retired review callback") {
            work.document.value.layers.singleOrNull()?.effectStack?.effects?.lastOrNull() == grownEffect
        }
        val grown = checkpoint(work, beforeGrow)
        assertContents(grown, listOf(invert, grownEffect))
        waitText(work, "Effect range refined.")
        tag("pro-effect-mask-back")
        val grownPixels = exportPng(work, outputFolder, chooseFormat = false)
        assertPixel(grownPixels, 26, 24, UPPER_DONOR)
        assertPixel(grownPixels, 31, 24, UPPER_DONOR)
        assertPixel(grownPixels, 26, 16, UPPER_INPUT)
        // Blue's original luminance gives +1.1552px. Both x32/x33 donors are opaque red.
        // Displacement samples their inverted cyan but retains the destination alpha128.
        assertPixel(grownPixels, 31, 48, Color.argb(128, 0, 255, 255), tolerance = 2)
        assertAlphaAndBounds(grownPixels)
        assertOriginalsKept()

        openEffects()
        select(displacement.id)
        val beforeMove = snapshot(work)
        tag("pro-effects-move-up")
        await(work, "Move the same ranged displacement before its Invert peer") {
            work.document.value.layers.singleOrNull()?.effectStack?.effects?.map { it.id } ==
                listOf(displacement.id, invert.id)
        }
        val reordered = checkpoint(work, beforeMove)
        assertContents(reordered, listOf(grownEffect, invert))
        history("Undo")
        await(work, "Undo restores both ordered instances and their unchanged settings") {
            work.document.value == beforeMove.document
        }
        history("Redo")
        await(work, "Redo restores the exact reordered document") {
            work.document.value == reordered.document
        }
        assertOriginalsKept()
        option("Save project")
        await(work, "The named project contains the exact reordered composition") {
            val saved = ProStore.loadNamed(work.context, work.name)
            saved != null && saved.content.document == reordered.document &&
                work.session.value.saveTarget.savedRef == saved.project
        }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        val savedBytes = namedFile.readBytes()
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText(work, "Open a photo or create a canvas from Options.")
        openNamed(work, reordered.document)
        val reopened = snapshot(work)
        assertNotEquals(reordered.session.ownerId, reopened.session.ownerId)
        assertEquals(saved.project, reopened.session.saveTarget.savedRef)
        assertContents(reopened, listOf(grownEffect, invert))
        openMask()
        waitText(work, "Base · Refined photo Color range")
        rule.onNodeWithTag("pro-effect-mask-base-position-open").assertDoesNotExist()
        val beforeInspect = snapshot(work)
        tag("pro-effect-mask-refine-range")
        waitText(work, "Refine effect range")
        waitText(work, "Radius · 2 original px")
        rule.onNodeWithTag("pro-color-range-refine-grow").assertIsSelected()
        rule.onNodeWithTag("pro-color-range-refine-clear").assertDoesNotExist()
        tag("pro-color-range-refine-cancel")
        assertEquals(beforeInspect, snapshot(work))
        tag("pro-effect-mask-back")
        rule.onNodeWithTag("pro-effects-brightness-open").performScrollTo().assertIsDisplayed()
            .assert(hasText("Red range · 160–255", substring = false))
        val reopenedPixels = exportPng(work, outputFolder, chooseFormat = true)
        // Before Invert the upper Red64 and lower Red0 are outside160..255.
        assertPixel(reopenedPixels, 26, 24, UPPER_INPUT)
        assertPixel(reopenedPixels, 31, 24, UPPER_INPUT)
        assertPixel(reopenedPixels, 26, 16, UPPER_INPUT)
        assertPixel(reopenedPixels, 31, 48, Color.argb(128, 255, 255, 0), tolerance = 2)
        assertAlphaAndBounds(reopenedPixels)
        assertEquals(4, work.outputPickers)
        assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(savedBytes, namedFile.readBytes())
        assertArrayEquals(original, bytes(work.photo))
    }

    private fun stageRange(channel: ProEffectRangeChannel) {
        tag("pro-effects-brightness-open")
        val channelTag = "pro-effects-range-channel-" + channel.name.lowercase()
        tag(channelTag)
        rule.onNodeWithTag(channelTag).assertIsSelected()
        // Raise the maximum first: the minimum control clamps below its current maximum.
        progress("pro-effects-brightness-max", 255f)
        progress("pro-effects-brightness-min", 160f)
        progress("pro-effects-brightness-softness", 0f)
    }

    private fun stageGrow(work: Work) {
        tag("pro-effect-mask-refine-range")
        waitText(work, "Refine effect range")
        rule.onNodeWithTag("pro-color-range-refine-clear").assertDoesNotExist()
        tag("pro-color-range-refine-grow")
        progress("pro-color-range-refine-radius", 2f)
        waitText(work, "Radius · 2 original px")
        await(work, "The changed refinement has its own rendered After frame") {
            rule.onAllNodes(hasTestTag("pro-color-range-refine-apply") and isEnabled())
                .fetchSemanticsNodes().size == 1
        }
    }

    private fun progress(tag: String, value: Float) {
        val slider = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
        if (slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current != value) {
            slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }
        assertEquals(value, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
    }

    private fun checkpoint(work: Work, before: Snapshot): Snapshot {
        val after = snapshot(work)
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
        assertEquals(before.session.ownerId, after.session.ownerId)
        assertEquals(before.session.saveTarget, after.session.saveTarget)
        return after
    }

    private fun assertPixel(pixels: IntArray, x: Int, y: Int, expected: Int, tolerance: Int = 0) {
        val actual = pixels[y * EDGE + x]
        val label = "Decoded PNG at (" + x + "," + y + ")"
        assertEquals(label + " alpha", Color.alpha(expected), Color.alpha(actual))
        for (shift in listOf(16, 8, 0)) {
            assertEquals(label + " channel " + shift, ((expected ushr shift) and 255).toFloat(),
                ((actual ushr shift) and 255).toFloat(), tolerance.toFloat())
        }
    }

    private fun assertAlphaAndBounds(pixels: IntArray) {
        val original = sourcePixels()
        assertEquals(original.size, pixels.size)
        for (index in original.indices) {
            assertEquals("Destination alpha at " + index, Color.alpha(original[index]), Color.alpha(pixels[index]))
        }
        assertEquals(Color.TRANSPARENT, pixels[4 * EDGE + 4])
    }

    private fun openNamed(work: Work, expected: ProDocument) {
        option("Open project…")
        waitText(work, work.name)
        tapText(work.name, scroll = true)
        await(work, "Open named project " + work.name) {
            work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
        }
        await(work, "Editable composition restored from the selected named record") {
            rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openEffects() {
        rule.openProTool("Effects")
        if (rule.onAllNodesWithTag("pro-ordered-effects-panel").fetchSemanticsNodes().isEmpty()) {
            tag("pro-ordered-effects-open")
        }
    }

    private fun select(effectId: String) {
        rule.onNodeWithTag("pro-effects-order").performScrollTo().assertIsDisplayed()
        tag("pro-effect-instance-" + effectId)
        rule.onNodeWithTag("pro-effect-instance-" + effectId).assertIsSelected()
    }

    private fun await(work: Work, phase: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(15_000) { condition() }
        } catch (timeout: ComposeTimeoutException) {
            val state = work.document.value
            val effects = state.layers.singleOrNull()?.effectStack?.effects.orEmpty()
            timeout.addSuppressed(AssertionError(
                phase + ": layers=" + state.layers.size + ", effects=" +
                    effects.joinToString { it.id + ":" + it.brightnessRange + ":" + it.paintedMask?.refinedRange?.refinement } +
                    ", undo=" + work.session.value.history.undo.size +
                    ", revision=" + work.session.value.contentRevision +
                    ", saved=" + work.session.value.saveTarget.savedRef?.name))
            throw timeout
        }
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
        await(work, "Durable PNG output and completed export journal") {
            val png = bytes(output)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        waitText(work, "Exported " + EDGE + " × " + EDGE + ".", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        return try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally { image.recycle() }
    }

    private fun withWork(test: (Work, File) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "disp-ui-").toFile()
        var outputFolder: File? = null
        var fixture: Work? = null
        var testFailure: Throwable? = null
        try {
            // Ordinary picker assets, not the canonical Pro embedded-original namespace.
            val fixtureRoot = File(activity.filesDir, "collage-package-sources-v1")
            check(fixtureRoot.isDirectory || fixtureRoot.mkdirs())
            val mediaFolder = Files.createTempDirectory(fixtureRoot.toPath(), "disp-media-").toFile()
            outputFolder = mediaFolder
            val files = File(folder, "files").apply { check(mkdir()) }
            val context = object : ContextWrapper(activity) {
                override fun getFilesDir() = files
                override fun getCacheDir() = folder
            }
            val photo = ownedPng(mediaFolder, "source") { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.setPixels(sourcePixels(), 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally { bitmap.recycle() }
            }
            check(EmbeddedProSources.proof(context, photo) == null)
            val current = Work(context, photo, "Displace UI " + System.nanoTime().toString().takeLast(10))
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
        val UPPER_INPUT = Color.rgb(191, 127, 63)
        val UPPER_DONOR = Color.rgb(64, 192, 128)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
        fun id(index: Int) = "862f6591-3148-4999-a02d-" + index.toString().padStart(12, '0')
        fun sourcePixels(): IntArray = IntArray(EDGE * EDGE) { index ->
            val x = index % EDGE
            val y = index / EDGE
            when {
                x !in 8..55 || y !in 8..55 -> Color.TRANSPARENT
                y < 40 && x < 32 -> Color.rgb(64, 128, 192)
                y < 40 -> Color.rgb(191, 63, 127)
                x < 32 -> Color.argb(128, 0, 0, 255)
                else -> Color.RED
            }
        }
    }
}

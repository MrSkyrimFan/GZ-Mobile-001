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
import androidx.compose.ui.semantics.SemanticsProperties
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
import java.security.MessageDigest
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProBevelRangeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
        val effects get() = requireNotNull(layer.effectStack).effects
    }

    @Test fun bevelRangeUsesIncomingRgbMaskAndKeepsPartialAlpha() {
        val size = ProPixelSize(EDGE, EDGE)
        val sourceRef = ProMaskSourceRef("a".repeat(64), 42L, size)
        val photo = ProImageGeometry.recordImport(
            ProLayer("content://fixture/bevel-range", layerId = id(1)), size, placementId = id(2))
        val mask = effectMask(sourceRef)
        val bevel = ProEffectInstance(id(5), ProPixelEffect.NONE, amount = 1f,
            maskId = mask.id, paintedMask = mask, insetBevel = ProInsetBevel(id(2), sourceRef),
            brightnessRange = ProEffectBrightnessRange(64, 127, channel = ProEffectRangeChannel.RED))
        val invert = ProEffectInstance(id(6), ProPixelEffect.INVERT)
        fun document(effects: List<ProEffectInstance>) = ProDocument(
            listOf(photo.copy(effectStack = ProEffectStack(requireNotNull(photo.effectOwner()), effects))),
            background = ProBackground.TRANSPARENT, canvasSize = size)
        val sourcePixels = IntArray(EDGE * EDGE) { index ->
            val x = index % EDGE
            val y = index / EDGE
            if (x !in 8..55) Color.TRANSPARENT
            else Color.argb(if (y in 40..47) 128 else 255, 96, 160, 224)
        }
        val image = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
        image.setPixels(sourcePixels, 0, EDGE, 0, 0, EDGE, EDGE)
        fun render(doc: ProDocument, preview: Boolean = false): IntArray {
            val result = ProRaster.renderWithLoader(doc, EDGE, EDGE, preview = preview) { _, _, _ ->
                requireNotNull(image.copy(Bitmap.Config.ARGB_8888, false))
            }
            return try {
                IntArray(EDGE * EDGE).also { result.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
            } finally { result.recycle() }
        }
        try {
            val plain = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
            val original = render(plain)
            val beforeInvert = document(listOf(bevel, invert))
            val ordered = render(beforeInvert)
            assertArrayEquals(ordered, render(beforeInvert, preview = true))
            assertEquals(Color.rgb(131, 78, 26), ordered[32 * EDGE + 11])
            assertEquals(Color.rgb(176, 123, 70), ordered[32 * EDGE + 52])
            assertEquals(INVERTED, ordered[18 * EDGE + 11])
            assertEquals(INVERTED, ordered[32 * EDGE + 32])
            assertEquals(Color.TRANSPARENT, ordered[32 * EDGE + 4])
            val reversed = render(document(listOf(invert, bevel)))
            assertEquals(INVERTED, reversed[32 * EDGE + 11])
            assertEquals(INVERTED, reversed[32 * EDGE + 52])
            // Red=96 is admitted. The same original has brightness=151 and must be refused.
            val brightness = bevel.copy(brightnessRange = ProEffectBrightnessRange(64, 127))
            val brightnessPixels = render(document(listOf(brightness, invert)))
            assertEquals(INVERTED, brightnessPixels[32 * EDGE + 11])
            assertEquals(INVERTED, brightnessPixels[32 * EDGE + 52])
            for (index in original.indices) {
                assertEquals(Color.alpha(original[index]), Color.alpha(ordered[index]))
                assertEquals(Color.alpha(original[index]), Color.alpha(reversed[index]))
            }
            // Derive the partial-alpha sample from the fixture's declared alpha, not a production
            // range or halo helper. Radius 5 has diagonal probes at 2, 3, 4 and 5 native pixels.
            val x = 11
            val y = 44
            var difference = 0
            for (distance in listOf(2, 3, 4, 5)) {
                difference += Color.alpha(sourcePixels[(y + distance) * EDGE + x + distance]) -
                    Color.alpha(sourcePixels[(y - distance) * EDGE + x - distance])
            }
            val gain = .35 * difference / 1020
            val native = original[y * EDGE + x]
            val actual = ordered[y * EDGE + x]
            assertEquals(128, Color.alpha(actual))
            for (shift in listOf(16, 8, 0)) {
                val input = native ushr shift and 255
                val extent = if (gain > 0) 255 - input else input
                val expected = 255 - (input + extent * gain).roundToInt()
                assertEquals("Partial-alpha channel $shift", expected.toDouble(),
                    (actual ushr shift and 255).toDouble(), 1.0)
            }
        } finally { image.recycle() }
    }

    @Test fun mountedBevelRangeCancelsRecoversReordersAndReopens() = withWork { work, owned ->
        val original = bytes(work.photo)
        val sourceRef = ProMaskSourceRef(
            MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) },
            original.size.toLong(), ProPixelSize(EDGE, EDGE))
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Range bevel source", layerId = id(1)),
            sourceRef.size, placementId = id(2))
        val mask = effectMask(sourceRef)
        val bevel = ProEffectInstance(id(5), ProPixelEffect.NONE, amount = 1f,
            maskId = mask.id, paintedMask = mask, insetBevel = ProInsetBevel(id(2), sourceRef))
        val invert = ProEffectInstance(id(6), ProPixelEffect.INVERT)
        val initialDocument = ProDocument(
            listOf(photo.copy(effectStack = ProEffectStack(requireNotNull(photo.effectOwner()), listOf(bevel, invert)))),
            background = ProBackground.TRANSPARENT, canvasSize = sourceRef.size)
        assertTrue(ProStore.save(work.context, work.name, initialDocument))
        openNamed(work, initialDocument)
        openEffects()
        select(bevel.id)
        val before = snapshot(work)

        stageRange(ProEffectRangeChannel.BRIGHTNESS)
        val retiredApply = requireNotNull(rule.onNodeWithTag("pro-effects-brightness-apply")
            .performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        select(invert.id)
        select(bevel.id)
        rule.runOnIdle { retiredApply() }
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)
        val afterRetiredApply = snapshot(work).session
        assertEquals(before.session.contentRevision, afterRetiredApply.contentRevision)
        assertEquals(before.session.sourceRevision, afterRetiredApply.sourceRevision)
        assertEquals(before.session.ownerId, afterRetiredApply.ownerId)
        assertEquals(before.session.saveTarget, afterRetiredApply.saveTarget)
        assertEquals(initialDocument, ProStore.loadNamed(work.context, work.name)?.content?.document)
        assertArrayEquals(original, bytes(work.photo))

        stageRange(ProEffectRangeChannel.BRIGHTNESS)
        tag("pro-effects-brightness-cancel")
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)
        val afterCancel = snapshot(work).session
        assertEquals(before.session.contentRevision, afterCancel.contentRevision)
        assertEquals(before.session.sourceRevision, afterCancel.sourceRevision)
        assertEquals(before.session.ownerId, afterCancel.ownerId)
        assertEquals(before.session.saveTarget, afterCancel.saveTarget)
        assertEquals(initialDocument, ProStore.loadNamed(work.context, work.name)?.content?.document)
        assertArrayEquals(original, bytes(work.photo))
        stageRange(ProEffectRangeChannel.BRIGHTNESS)
        tag("pro-effects-brightness-apply")
        val brightnessRange = ProEffectBrightnessRange(64, 127)
        await(work, "Fresh brightness Apply after retired Apply and Cancel") {
            work.document.value.layers.single().effectStack?.effects?.first()?.brightnessRange == brightnessRange
        }
        val brightness = snapshot(work)
        assertCheckpoint(before, brightness)
        assertEquals(listOf(bevel.copy(brightnessRange = brightnessRange), invert), brightness.effects)
        assertEquals(before.layer.copy(effectStack = brightness.layer.effectStack), brightness.layer)
        val brightnessPixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(INVERTED, brightnessPixels[32 * EDGE + 11])
        assertEquals(INVERTED, brightnessPixels[32 * EDGE + 52])

        openEffects()
        select(bevel.id)
        val beforeRed = snapshot(work)
        stageRange(ProEffectRangeChannel.RED)
        tag("pro-effects-brightness-apply")
        val redRange = brightnessRange.copy(channel = ProEffectRangeChannel.RED)
        await(work, "Red input range applied to the same bevel") {
            work.document.value.layers.single().effectStack?.effects?.first()?.brightnessRange == redRange
        }
        val red = snapshot(work)
        assertCheckpoint(beforeRed, red)
        assertEquals(listOf(bevel.copy(brightnessRange = redRange), invert), red.effects)
        assertEquals(mask, red.effects.first().paintedMask)
        assertEquals(before.layer.copy(effectStack = red.layer.effectStack), red.layer)
        val redPixels = exportPng(work, owned, chooseFormat = false)
        assertEquals(Color.rgb(131, 78, 26), redPixels[32 * EDGE + 11])
        assertEquals(Color.rgb(176, 123, 70), redPixels[32 * EDGE + 52])
        assertEquals(INVERTED, redPixels[18 * EDGE + 11])
        assertEquals(INVERTED, redPixels[32 * EDGE + 32])
        assertEquals(Color.TRANSPARENT, redPixels[32 * EDGE + 4])

        openEffects()
        select(bevel.id)
        val beforeMove = snapshot(work)
        tag("pro-effects-move-down")
        await(work, "Move the ranged bevel after Invert") {
            work.document.value.layers.single().effectStack?.effects?.last()?.id == bevel.id
        }
        val reordered = snapshot(work)
        assertCheckpoint(beforeMove, reordered)
        assertEquals(red.effects.reversed(), reordered.effects)
        val reorderedPixels = exportPng(work, owned, chooseFormat = false)
        assertEquals(INVERTED, reorderedPixels[32 * EDGE + 11])
        assertEquals(INVERTED, reorderedPixels[32 * EDGE + 52])
        assertEquals(INVERTED, reorderedPixels[18 * EDGE + 11])
        assertEquals(Color.TRANSPARENT, reorderedPixels[32 * EDGE + 4])
        history("Undo")
        await(work, "Undo restores ranged bevel before Invert") { work.document.value == red.document }
        history("Redo")
        await(work, "Redo restores the same reordered instances") { work.document.value == reordered.document }
        assertEquals(initialDocument, ProStore.loadNamed(work.context, work.name)?.content?.document)
        option("Save project")
        await(work, "Publish exact named ranged bevel") {
            val saved = ProStore.loadNamed(work.context, work.name)
            saved != null && saved.content.document == reordered.document &&
                work.session.value.saveTarget.savedRef == saved.project
        }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        openNamed(work, reordered.document)
        val reopened = snapshot(work)
        assertNotEquals(reordered.session.ownerId, reopened.session.ownerId)
        assertEquals(saved.project, reopened.session.saveTarget.savedRef)
        assertEquals(listOf(invert, bevel.copy(brightnessRange = redRange)), reopened.effects)
        assertEquals(mask, reopened.effects.last().paintedMask)
        assertEquals(sourceRef, reopened.effects.last().insetBevel?.source)
        assertArrayEquals(reorderedPixels, exportPng(work, owned, chooseFormat = true))

        openEffects()
        select(bevel.id)
        val beforeClear = snapshot(work)
        tag("pro-effects-brightness-open")
        tag("pro-effects-brightness-clear")
        await(work, "Clear the reopened bevel range") {
            work.document.value.layers.single().effectStack?.effects?.last()?.brightnessRange == null
        }
        val cleared = snapshot(work)
        assertCheckpoint(beforeClear, cleared)
        assertEquals(listOf(invert, bevel), cleared.effects)
        val clearedPixels = exportPng(work, owned, chooseFormat = false)
        assertEquals(Color.rgb(176, 123, 70), clearedPixels[32 * EDGE + 11])
        assertEquals(Color.rgb(131, 78, 26), clearedPixels[32 * EDGE + 52])
        assertEquals(INVERTED, clearedPixels[18 * EDGE + 11])
        assertEquals(Color.TRANSPARENT, clearedPixels[32 * EDGE + 4])
        assertEquals(reordered.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
        assertArrayEquals(original, bytes(work.photo))
    }

    private fun stageRange(channel: ProEffectRangeChannel) {
        tag("pro-effects-brightness-open")
        val channelTag = "pro-effects-range-channel-" + channel.name.lowercase()
        tag(channelTag)
        rule.onNodeWithTag(channelTag).assertIsSelected()
        for ((control, value) in listOf("min" to 64f, "max" to 127f, "softness" to 0f)) {
            val slider = rule.onNodeWithTag("pro-effects-brightness-$control").performScrollTo()
                .assertIsDisplayed().assertIsEnabled()
            if (slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current != value) {
                slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
            }
            assertEquals(value,
                slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        }
    }

    private fun openNamed(work: Work, expected: ProDocument) {
        option("Open project…")
        waitText(work.name)
        tapText(work.name, scroll = true)
        await(work, "Open named project " + work.name) {
            work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
        }
        rule.waitUntil(15_000) {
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
        tag("pro-effect-instance-$effectId")
        rule.onNodeWithTag("pro-effect-instance-$effectId").assertIsSelected()
    }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
    }

    private fun await(work: Work, phase: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(15_000) { condition() }
        } catch (timeout: ComposeTimeoutException) {
            val state = work.document.value
            val effects = state.layers.singleOrNull()?.effectStack?.effects.orEmpty()
            timeout.addSuppressed(AssertionError(
                "$phase: layers=${state.layers.size}, effects=" +
                    effects.joinToString { "${it.id}:${it.brightnessRange}" } +
                    ", undo=${work.session.value.history.undo.size}, saved=${work.session.value.saveTarget.savedRef?.name}"
            ))
            throw timeout
        }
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

    private fun waitText(label: String, substring: Boolean = false) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray {
        val output = media("out") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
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
        waitText("Exported 64 × 64.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        return try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally { image.recycle() }
    }

    private fun withWork(test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "bevel-range-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val photo = media("src") { stream ->
                val image = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = IntArray(EDGE * EDGE) { if (it % EDGE in 8..55) SOURCE else Color.TRANSPARENT }
                    image.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
                } finally { image.recycle() }
            }.also { owned += it }
            val current = Work(context, photo, "Bevel range " + System.nanoTime().toString().takeLast(10))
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
            test(current, owned)
        } finally {
            fixture?.let { current ->
                rule.runOnIdle { current.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, current.name)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-br-$role-" + System.nanoTime().toString().takeLast(10) + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (problem: Throwable) {
            resolver.delete(uri, null, null)
            throw problem
        }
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
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(requireNotNull(work.output)))
            }
        }
    }

    private companion object {
        const val EDGE = 64
        val SOURCE = Color.rgb(96, 160, 224)
        val INVERTED = Color.rgb(159, 95, 31)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
        fun id(index: Int) = "23fb05e1-a416-408d-a96a-" + index.toString().padStart(12, '0')
        fun effectMask(source: ProMaskSourceRef) = ProPaintedEffectMask(
            id(4), id(5), id(1), id(2), source,
            ProMaskCoverage(listOf(ProMaskStroke(
                listOf(ProMaskPoint(11.5f / EDGE, 18.5f / EDGE)), .045f, 0, hardness = 1f))))
    }
}

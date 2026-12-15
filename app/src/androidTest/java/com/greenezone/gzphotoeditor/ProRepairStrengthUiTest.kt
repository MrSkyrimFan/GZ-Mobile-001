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
import android.util.Log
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.isCheckpointReadyFor
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProRepairStrengthUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private var diagnosticWork: Work? = null
    private var lastCompletedPhase = "fixture setup"

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val originals = linkedMapOf<Uri, ByteArray>()
        var output: Uri? = null
        var outputPickers = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        fun checkedSession(): ProWorkspaceSession {
            assertTrue("The mounted session must own this exact revision", session.isCheckpointReadyFor(document))
            return session.copy(checkpointBinding = null)
        }
    }
    private data class Custody(
        val live: Snapshot, val named: NamedProject<ProStore.SavedProject>, val wire: ByteArray
    )

    @Test fun selectedHealStrengthKeepsFrozenPixelsThroughRefusalAndRecovery() = withWork(true) { work, owned, seeded ->
        openRepair("pro-sampled-heal")
        val before = custody(work)
        val record = requireNotNull(seeded.layers.single().authoredHeal)
        val first = record.recipe.operations.first()
        val frozen = record.recipe.operations.map { it.donor.copyPixels() }
        // The 5-column donor mean is 160. Heal transfers 200 - 160 onto target 80.
        assertGray(120, first.donor.pixel(8, 16))
        val beforePixels = exportPng(work, owned, chooseFormat = true)
        assertHealPixels(beforePixels, 120)
        assertOutside(beforePixels, healPixels(), listOf(32 to 16, 32 to 48))

        openReview("Sampled heal")
        chooseRepair(0)
        rule.onNodeWithContentDescription("Repair strength", substring = false).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("pro-fill-review-adjust-strength").assertDoesNotExist()
        rule.onNodeWithText("Remove fill", substring = false).assertDoesNotExist()
        setStrength(255)
        rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
        assertKept(work, before)
        setStrength(128)
        awaitReady("pro-fill-review-apply")
        comparePreview(work, before, before = 120, after = 100, y = 16)
        setStrength(255)
        rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
        assertKept(work, before)
        setStrength(128)
        awaitReady("pro-fill-review-apply")
        tag("pro-fill-review-cancel")
        assertKept(work, before)
        awaitPixel(32, 16, 120)

        chooseRepair(0)
        setStrength(128)
        awaitReady("pro-fill-review-apply")
        val retiredApply = requireNotNull(rule.onNodeWithTag("pro-fill-review-apply")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-fill-review-close")
        rule.openProTool("Layers")
        val retired = custody(work)
        assertEquals("LAYERS", retired.live.session.section.name)
        assertEquals(before.live.document, retired.live.document)
        assertEquals(before.live.session.history, retired.live.session.history)
        rule.runOnIdle { retiredApply() }
        rule.waitForIdle()
        assertKept(work, retired)
        assertFrozen(record, requireNotNull(snapshot(work).document.layers.single().authoredHeal), frozen)

        openRepair("pro-sampled-heal")
        val recoverable = custody(work)
        openReview("Sampled heal")
        chooseRepair(0)
        setStrength(128)
        awaitReady("pro-fill-review-apply")
        val originalBytes = requireNotNull(work.originals[work.photo])
        val changedBytes = originalBytes + byteArrayOf(7)
        try {
            write(work.photo, changedBytes)
            assertArrayEquals(changedBytes, bytes(work.photo))
            tag("pro-fill-review-apply")
            waitText("The original photo could not be verified. The repair was kept.")
            assertKept(work, recoverable)
            assertFrozen(record, requireNotNull(snapshot(work).document.layers.single().authoredHeal), frozen)
        } finally {
            write(work.photo, originalBytes)
        }
        assertOriginals(work)
        awaitReady("pro-fill-review-apply")
        tag("pro-fill-review-apply")
        waitText("Repair strength updated.")
        val recovered = awaitStrength(work, recoverable.live, healing = true, operation = 0, strength = 128)
        val updated = requireNotNull(recovered.document.layers.single().authoredHeal)
        assertStrengthOnly(record, updated, frozen, 0, 128)
        assertEquals(seeded.copy(layers = listOf(seeded.layers.single().copy(authoredHeal = updated))), recovered.document)
        assertNamedKept(work, recoverable)
        val afterPixels = exportPng(work, owned, chooseFormat = false)
        // Opaque coverage: round(80 + (120 - 80) * 128 / 255) = 100.
        assertHealPixels(afterPixels, 100)
        assertOnlySelectedChanged(beforePixels, afterPixels, 32, 16)
        undoRedo(work, recoverable.live, recovered, beforePixels, afterPixels, owned)
        saveNamed(work, recovered.document, seeded)
        coldOpen(work, recovered.document, seeded)
        assertStrengthOnly(record, requireNotNull(snapshot(work).document.layers.single().authoredHeal), frozen, 0, 128)
        assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = true))
        assertOriginals(work)
    }

    @Test fun cloneAndMatchPatchDecksEditSelectedFrozenDonorStrength() = withWork(false) { work, owned, seeded ->
        rule.openProTool("Layers")
        tag("pro-layer-0")
        rule.onNodeWithTag("pro-layer-0").assertIsSelected()
        openRepair("pro-continuous-clone")
        // The visible upper witness is gray 30, but both saved donor patches contain 200.
        // Changing the prospective brush scope must not recapture either committed patch.
        tag("pro-clone-sample-visible")
        rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
        val before = custody(work)
        val record = requireNotNull(seeded.layers.first().authoredClone)
        val frozen = record.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(ProCloneSampling.ORIGINAL, record.recipe.operations[0].sampling)
        assertNotNull(record.recipe.operations[0].stroke.alignedDestination)
        assertEquals(ProCloneSampling.CURRENT_AND_BELOW, record.recipe.operations[1].sampling)
        assertEquals(ProCloneOperationKind.HARMONIC_FILL, record.recipe.operations[2].kind)
        val beforePixels = exportPng(work, owned, chooseFormat = true)
        assertClonePixels(beforePixels, 200, 200)
        assertOutside(beforePixels, cloneComposite(), listOf(32 to 16, 32 to 48))

        openReview("Continuous clone")
        rule.onNodeWithTag("pro-fill-review-row-0").assertExists()
        rule.onNodeWithTag("pro-fill-review-row-1").assertExists()
        rule.onNodeWithTag("pro-fill-review-row-2").assertDoesNotExist()
        chooseRepair(0)
        setStrength(128)
        awaitReady("pro-fill-review-apply")
        comparePreview(work, before, before = 200, after = 140, y = 16)
        tag("pro-fill-review-apply")
        waitText("Repair strength updated.")
        val cloneEdited = awaitStrength(work, before.live, healing = false, operation = 0, strength = 128)
        val cloneRecord = requireNotNull(cloneEdited.document.layers.first().authoredClone)
        assertStrengthOnly(record, cloneRecord, frozen, 0, 128)
        assertEquals(seeded.copy(layers = listOf(seeded.layers.first().copy(authoredClone = cloneRecord),
            seeded.layers.last())), cloneEdited.document)
        assertNamedKept(work, before)
        val clonePixels = exportPng(work, owned, chooseFormat = false)
        assertClonePixels(clonePixels, 140, 200)
        assertOnlySelectedChanged(beforePixels, clonePixels, 32, 16)

        // MatchPatch and Clone share native DONOR records; there is no persisted Patch-origin flag.
        // This checks the actual MatchPatch deck, without inventing distinct record provenance.
        rule.openProTool("Layers")
        tag("pro-layer-0")
        openRepair("pro-matched-patch")
        val patchBefore = custody(work)
        openReview("Match patch")
        rule.onNodeWithTag("pro-fill-review-row-2").assertDoesNotExist()
        chooseRepair(1)
        rule.onNodeWithText("Repair 2", substring = false).assertExists()
        setStrength(64)
        awaitReady("pro-fill-review-apply")
        comparePreview(work, patchBefore, before = 200, after = 110, y = 48)
        tag("pro-fill-review-apply")
        waitText("Repair strength updated.")
        val patchEdited = awaitStrength(work, patchBefore.live, healing = false, operation = 1, strength = 64)
        val patchRecord = requireNotNull(patchEdited.document.layers.first().authoredClone)
        assertStrengthOnly(cloneRecord, patchRecord, frozen, 1, 64)
        assertEquals(cloneEdited.document.copy(layers = listOf(
            cloneEdited.document.layers.first().copy(authoredClone = patchRecord),
            cloneEdited.document.layers.last())), patchEdited.document)
        assertNamedKept(work, patchBefore)
        val afterPixels = exportPng(work, owned, chooseFormat = false)
        // Full coverage: round(80 + 120 * 128/255) = 140; round(80 + 120 * 64/255) = 110.
        assertClonePixels(afterPixels, 140, 110)
        assertOnlySelectedChanged(clonePixels, afterPixels, 32, 48)
        assertOutside(afterPixels, cloneComposite(), listOf(32 to 16, 32 to 48))
        undoRedo(work, patchBefore.live, patchEdited, clonePixels, afterPixels, owned)
        saveNamed(work, patchEdited.document, seeded)
        coldOpen(work, patchEdited.document, seeded)
        val reopened = requireNotNull(snapshot(work).document.layers.first().authoredClone)
        assertEquals(patchRecord, reopened)
        assertFrozen(patchRecord, reopened, frozen)
        assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = true))
        assertOriginals(work)
    }

    private fun healDocument(work: Work, pixels: IntArray): ProDocument {
        val targetPhoto = photo(work.photo, "Heal target", 1)
        val target = requireNotNull(ProAuthoredClone.basisFor(targetPhoto))
        val operations = listOf(16, 48).mapIndexed { index, y ->
            val stroke = ProCloneStroke(point(8, 16), destination(32, y))
            val donor = requireNotNull(ProSampledHealing.capture(target, 7L, stroke) { region, output ->
                read(pixels, region, output)
            })
            ProCloneOperation(id(10 + index), stroke, donor)
        }
        val record = ProAuthoredClone(requireNotNull(targetPhoto.originalIdentity), ProCloneRecipe(operations))
        return ProDocument(listOf(targetPhoto.copy(authoredHeal = record)), canvasSize = SIZE,
            background = ProBackground.TRANSPARENT)
    }

    private fun cloneDocument(work: Work, pixels: IntArray, owned: MutableList<Uri>): ProDocument {
        val targetPhoto = photo(work.photo, "Clone target", 1)
        val target = requireNotNull(ProAuthoredClone.basisFor(targetPhoto))
        val firstStroke = ProCloneStroke(point(8, 8), destination(32, 16),
            alignedDestination = point(32, 8))
        val secondStroke = ProCloneStroke(point(8, 16), destination(32, 48))
        fun donor(stroke: ProCloneStroke) = requireNotNull(ProCloneDonorPatch.capture(target, 7L, stroke) { region, output ->
            read(pixels, region, output)
        })
        val first = ProCloneOperation(id(20), firstStroke, donor(firstStroke))
        // Before any upper layer, Current and below on this opaque bottom photo is its original.
        val second = ProCloneOperation(id(21), secondStroke, donor(secondStroke),
            sampling = ProCloneSampling.CURRENT_AND_BELOW)
        val fillStroke = ProHarmonicFill.plan(target, destination(48, 32), 255)
        val fill = requireNotNull(ProHarmonicFill.capture(target, 7L, fillStroke, {}) { region, output ->
            read(pixels, region, output)
        })
        val fillOperation = ProCloneOperation(id(22), fillStroke, fill, ProCloneOperationKind.HARMONIC_FILL)
        assertGray(80, fill.pixel(48, 32))
        val record = ProAuthoredClone(requireNotNull(targetPhoto.originalIdentity),
            ProCloneRecipe(listOf(first, second, fillOperation)))
        val witnessUri = pngPhoto("witness", IntArray(EDGE * EDGE) { index ->
            if (index % EDGE < 16 && index / EDGE < 32) gray(30) else Color.TRANSPARENT
        }).also { owned += it; work.originals[it] = bytes(it) }
        val witness = photo(witnessUri, "Visible donor witness", 2)
        return ProDocument(listOf(targetPhoto.copy(authoredClone = record), witness),
            canvasSize = SIZE, background = ProBackground.TRANSPARENT)
    }

    private fun photo(uri: Uri, name: String, number: Int): ProLayer {
        val original = bytes(uri)
        val hash = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) }
        return ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, layerId = id(number)), SIZE)
            .copy(originalIdentity = ProMaskSourceRef(hash, original.size.toLong(), SIZE))
    }

    private fun read(pixels: IntArray, region: ProCloneRegion, output: IntArray) {
        for (row in 0 until region.height) {
            val start = (region.top + row) * EDGE + region.left
            pixels.copyInto(output, row * region.width, start, start + region.width)
        }
    }

    private fun assertStrengthOnly(
        before: ProAuthoredClone, after: ProAuthoredClone, frozen: List<IntArray>, selected: Int, strength: Int
    ) {
        val expected = before.recipe.operations.mapIndexed { index, operation ->
            if (index == selected) operation.copy(stroke = operation.stroke.copy(strength = strength)) else operation
        }
        assertEquals(before.copy(recipe = ProCloneRecipe(expected)), after)
        assertEquals(before.source, after.source)
        assertEquals(before.target, after.target)
        assertFrozen(before, after, frozen)
        before.recipe.operations.zip(after.recipe.operations).forEachIndexed { index, (old, new) ->
            assertEquals(old.id, new.id)
            assertEquals(old.kind, new.kind)
            assertEquals(old.sampling, new.sampling)
            assertEquals(old.stroke.donor, new.stroke.donor)
            assertEquals(old.stroke.destination, new.stroke.destination)
            assertEquals(old.stroke.alignedDestination, new.stroke.alignedDestination)
            assertEquals(old.donor.ref, new.donor.ref)
            if (index != selected) assertEquals(old, new)
        }
    }

    private fun assertFrozen(before: ProAuthoredClone, after: ProAuthoredClone, frozen: List<IntArray>) {
        assertEquals(before.source, after.source)
        assertEquals(before.target, after.target)
        assertEquals(before.recipe.operations.size, after.recipe.operations.size)
        after.recipe.operations.forEachIndexed { index, operation ->
            assertEquals(before.recipe.operations[index].donor.ref, operation.donor.ref)
            assertArrayEquals(frozen[index], operation.donor.copyPixels())
        }
    }

    private fun awaitStrength(
        work: Work, before: Snapshot, healing: Boolean, operation: Int, strength: Int
    ): Snapshot {
        waitFor("selected Strength committed: " + operation + " -> " + strength) {
            val layer = work.document.value.layers.firstOrNull()
            val record = if (healing) layer?.authoredHeal else layer?.authoredClone
            record?.recipe?.operations?.getOrNull(operation)?.stroke?.strength == strength &&
                work.session.value.history.undo.size == before.session.history.undo.size + 1 &&
                work.session.value.isCheckpointReadyFor(work.document.value)
        }
        return snapshot(work).also { after ->
            assertEquals(before.session.history.undo, after.session.history.undo.dropLast(1))
            assertEquals(before.document, after.session.history.undo.last().document)
            assertTrue(after.session.history.redo.isEmpty())
            // Each fixture entered Repair from the selected Layers leaf on this exact revision.
            val prior = before.checkedSession()
            val view = prior.viewport
            assertEquals("Retouch preserves only its last valid Layers view until Apply",
                NativeProViewContext(prior.saveTarget.workId, prior.contentRevision, prior.sourceRevision,
                    NativeProViewTarget.Leaf(requireNotNull(before.document.layers[prior.selectedLayer].layerId)),
                    NativeProContextTool.LAYERS,
                    NativeProContextViewport(view.zoom, view.x, view.y, ProCanvasSetup.from(before.document))),
                prior.settledContext)
            assertSame("The retained Layers view owns the pre-edit document", before.document,
                prior.settledContextDocument)
            val actual = after.checkedSession()
            assertEquals("RETOUCH", actual.section.name)
            assertNull("A Retouch edit retires the previous revision's view", actual.settledContext)
            assertTrue("A Retouch edit retires the previous view document", actual.settledContextDocument == null)
            assertEquals(prior.contentRevision + 1L, actual.contentRevision)
            assertEquals(prior.sourceRevision, actual.sourceRevision)
            assertEquals(prior.ownerId, actual.ownerId)
            assertEquals(prior.saveTarget, actual.saveTarget)
            val expected = prior.copy(history = actual.history, contentRevision = prior.contentRevision + 1L,
                settledContext = null, settledContextDocument = null)
            assertTrue("Unexpected session change after Apply, healing=$healing operation=$operation strength=$strength",
                expected == actual)
        }
    }

    private fun custody(work: Work) = Custody(snapshot(work),
        requireNotNull(ProStore.loadNamed(work.context, work.name)), namedFile(work).readBytes())

    private fun assertKept(work: Work, before: Custody) {
        assertEquals(before.live, snapshot(work))
        assertNamedKept(work, before)
    }

    private fun assertNamedKept(work: Work, before: Custody) {
        assertEquals(before.named, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(before.wire, namedFile(work).readBytes())
    }

    private fun namedFile(work: Work) = File(work.context.filesDir, "gz_pro_projects/" +
        Base64.getUrlEncoder().withoutPadding().encodeToString(work.name.toByteArray(Charsets.UTF_8)) + ".gzpro")

    private fun comparePreview(work: Work, custody: Custody, before: Int, after: Int, y: Int) {
        tag("pro-fill-review-before")
        rule.onNodeWithTag("pro-fill-review-before").assertIsSelected()
        awaitPixel(32, y, before)
        rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
        tag("pro-fill-review-after")
        rule.onNodeWithTag("pro-fill-review-after").assertIsSelected()
        awaitReady("pro-fill-review-apply")
        awaitPixel(32, y, after)
        assertKept(work, custody)
    }

    private fun openRepair(selector: String) {
        rule.openProTool("Repair")
        tag(selector)
    }

    private fun openReview(title: String) {
        tag("pro-repair-strength-open")
        waitText("Back to " + title)
    }

    private fun chooseRepair(index: Int) = tag("pro-fill-review-row-" + index)

    private fun setStrength(value: Int) {
        rule.onNodeWithContentDescription("Repair strength", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(value.toFloat()) }
        rule.waitForIdle()
    }

    private fun undoRedo(
        work: Work, before: Snapshot, after: Snapshot, beforePixels: IntArray,
        afterPixels: IntArray, owned: MutableList<Uri>
    ) {
        history("Undo")
        waitFor("Undo restored the previous document with its complete session") {
            work.document.value == before.document && work.session.value.isCheckpointReadyFor(work.document.value)
        }
        val undone = snapshot(work)
        assertEquals(before.session.history.undo, undone.session.history.undo)
        assertEquals(after.document, undone.session.history.redo.single().document)
        assertEquals(after.session.copy(checkpointBinding = null, history = undone.session.history,
            contentRevision = after.session.contentRevision + 1L), undone.checkedSession())
        assertArrayEquals(beforePixels, exportPng(work, owned, chooseFormat = false))
        history("Redo")
        waitFor("Redo restored the adjusted document with its complete session") {
            work.document.value == after.document && work.session.value.isCheckpointReadyFor(work.document.value)
        }
        val redone = snapshot(work)
        assertEquals(after.session.history, redone.session.history)
        assertEquals(after.session.copy(checkpointBinding = null, contentRevision = after.session.contentRevision + 2L), redone.checkedSession())
        assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = false))
    }

    private fun saveNamed(work: Work, expected: ProDocument, reset: ProDocument) {
        option("Save project")
        waitText("Editable Pro project saved")
        waitFor("named Save retained the adjusted document") {
            ProStore.loadNamed(work.context, work.name)?.content?.document == expected
        }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(expected, saved.content.document)
        assertEquals(reset, saved.content.resetDocument)
        assertEquals(saved.project, snapshot(work).session.saveTarget.savedRef)
        assertEquals(reset, snapshot(work).session.resetDocument)
    }

    private fun openNamed(work: Work, expected: ProDocument) {
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        assertEquals(expected, saved.content.document)
        option("Open project…")
        waitFor("named project row loaded: " + work.name) {
            rule.onAllNodesWithText(work.name, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        touch(work.name, scroll = true)
        waitFor("named Open adopted " + work.name) {
            work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
        }
        waitFor("editable canvas exposed") {
            rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun coldOpen(work: Work, expected: ProDocument, reset: ProDocument) {
        val oldOwner = snapshot(work).session.ownerId
        rule.runOnIdle { work.mounted.value = false }
        rule.waitForIdle()
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
            work.mounted.value = true
        }
        waitText("Open a photo or create a canvas from Options.")
        val owner = snapshot(work).session.ownerId
        assertNotEquals(oldOwner, owner)
        openNamed(work, expected)
        assertEquals(owner, snapshot(work).session.ownerId)
        assertEquals(reset, snapshot(work).session.resetDocument)
        assertEquals(reset, requireNotNull(ProStore.loadNamed(work.context, work.name)).content.resetDocument)
    }

    private fun assertHealPixels(pixels: IntArray, selected: Int) {
        assertGray(selected, at(pixels, 32, 16))
        assertGray(120, at(pixels, 32, 48))
        assertGray(200, at(pixels, 8, 16))
        assertGray(80, at(pixels, 48, 32))
    }

    private fun assertClonePixels(pixels: IntArray, first: Int, second: Int) {
        assertGray(first, at(pixels, 32, 16))
        assertGray(second, at(pixels, 32, 48))
        assertGray(30, at(pixels, 8, 16))
        assertGray(80, at(pixels, 48, 32))
        assertGray(80, at(pixels, 48, 48))
    }

    private fun assertOnlySelectedChanged(before: IntArray, after: IntArray, x: Int, y: Int) {
        assertTrue(before.indices.any { before[it] != after[it] })
        assertOutside(after, before, listOf(x to y))
    }

    private fun assertOutside(actual: IntArray, expected: IntArray, marks: List<Pair<Int, Int>>) {
        assertEquals(expected.size, actual.size)
        for (index in actual.indices) {
            val x = index % EDGE
            val y = index / EDGE
            // A radius of .05 * 64 = 3.2 cannot affect pixels beyond this conservative box.
            if (marks.none { (mx, my) -> x in (mx - 4)..(mx + 4) && y in (my - 4)..(my + 4) }) {
                assertEquals("Outside selected footprint at " + x + "," + y, expected[index], actual[index])
            }
        }
    }

    private fun assertGray(expected: Int, actual: Int) {
        assertEquals(255, Color.alpha(actual))
        for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
            assertEquals(expected.toDouble(), channel.toDouble(), 1.0)
        }
    }

    private fun awaitPixel(x: Int, y: Int, expected: Int) {
        var observed: Int? = null
        waitFor("native preview pixel " + x + "," + y + " equals " + expected,
            details = { "lastPixel=" + observed?.let { Integer.toHexString(it) } }) {
            val image = canvas.captureToImage()
            val edge = minOf(image.width, image.height).toFloat()
            val column = (image.width / 2f + ((x + .5f) / EDGE - .5f) * edge).toInt()
            val row = (image.height / 2f + ((y + .5f) / EDGE - .5f) * edge).toInt()
            val pixel = image.toPixelMap()[column, row].toArgb()
            observed = pixel
            Color.alpha(pixel) == 255 && listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
                .all { it in (expected - 1)..(expected + 1) }
        }
    }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

    private fun tag(value: String) = rule.onNodeWithTag(value).performScrollTo()
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

    private fun history(label: String) = rule.onNodeWithContentDescription(label, substring = false)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

    private fun touch(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun waitText(label: String, substring: Boolean = false) = waitFor("text present: " + label) {
        rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitReady(id: String) {
        waitFor("enabled control " + id) {
            rule.onAllNodesWithTag(id).fetchSemanticsNodes().any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
    }

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray {
        val output = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
        rule.runOnIdle { work.output = output }
        option("Export image…")
        if (chooseFormat) {
            touch("JPEG · JPG  ▾")
            touch("PNG · Lossless")
        }
        touch("Save PNG")
        var length = -1
        var journal = "not checked"
        waitFor("PNG ended and export journal cleared", details = { "outputBytes=$length; journal=$journal" }) {
            val png = bytes(output)
            length = png.size
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO).also {
                    journal = if (it == null) "clear" else "present"
                } == null
        }
        waitText("Exported 64 × 64.", substring = true)
        val bitmap = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, bitmap.width)
            assertEquals(EDGE, bitmap.height)
            return IntArray(EDGE * EDGE).also { bitmap.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally { bitmap.recycle() }
    }

    private fun waitFor(name: String, details: () -> String = { "" }, condition: () -> Boolean) {
        try {
            rule.waitUntil(15_000) { condition() }
            lastCompletedPhase = name
        } catch (problem: Throwable) {
            val state = runCatching {
                val work = diagnosticWork
                val session = work?.session?.value
                val layer = session?.selectedLayer?.let { work?.document?.value?.layers?.getOrNull(it) }
                "owner=" + session?.ownerId + "; work=" + session?.saveTarget?.workId +
                    "; selected=" + session?.selectedLayer + "; layer=" + layer?.layerId +
                    "; revision=" + session?.contentRevision + "; sourceRevision=" + session?.sourceRevision +
                    "; undo=" + session?.history?.undo?.size + "; redo=" + session?.history?.redo?.size +
                    "; heals=" + layer?.authoredHeal?.recipe?.operations?.map { it.id to it.stroke.strength } +
                    "; repairs=" + layer?.authoredClone?.recipe?.operations?.map { it.id to it.stroke.strength } +
                    "; outputPickers=" + work?.outputPickers + "; " + details()
            }.getOrElse { "diagnostic unavailable: " + it.javaClass.simpleName }
            val message = "Unmet: " + name + "; last completed: " + lastCompletedPhase + "; " + state
            runCatching { Log.e("ProRepairStrength", message) }
            problem.addSuppressed(AssertionError(message))
            throw problem
        }
    }

    private fun withWork(healing: Boolean, test: (Work, MutableList<Uri>, ProDocument) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-repair-strength-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val pixels = if (healing) healPixels() else clonePixels()
            val source = pngPhoto("source", pixels).also { owned += it }
            val work = Work(context, source, "Strength " + System.nanoTime().toString().takeLast(10))
            work.originals[source] = bytes(source)
            val seeded = if (healing) healDocument(work, pixels) else cloneDocument(work, pixels, owned)
            assertTrue(ProMath.valid(seeded))
            assertTrue(ProStore.save(context, work.name, seeded, seeded))
            val saved = requireNotNull(ProStore.loadNamed(context, work.name))
            assertEquals(seeded, saved.content.document)
            assertEquals(seeded, saved.content.resetDocument)
            fixture = work
            diagnosticWork = work
            lastCompletedPhase = "verified native fixture saved"
            val picker = picker(work)
            rule.setContent {
                if (work.mounted.value) key(work.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(
                                document = work.document.value, onDocument = { work.document.value = it },
                                onBack = {}, onSwitch = {},
                                session = work.session.value, onSession = { work.session.value = it }
                            )
                        }
                    }
                }
            }
            openNamed(work, seeded)
            assertEquals(seeded, snapshot(work).session.resetDocument)
            test(work, owned, seeded)
        } finally {
            fixture?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, work.name)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
            diagnosticWork = null
        }
    }

    private fun pngPhoto(role: String, pixels: IntArray): Uri = media(role) { out ->
        val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
        try {
            bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        } finally { bitmap.recycle() }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-repair-strength-$role-" + System.nanoTime() + ".png")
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
    private fun write(uri: Uri, data: ByteArray) =
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data) }
    private fun assertOriginals(work: Work) = work.originals.forEach { (uri, original) ->
        assertArrayEquals(original, bytes(uri))
    }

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
        val SIZE = ProPixelSize(EDGE, EDGE)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
        fun gray(value: Int) = Color.rgb(value, value, value)
        fun id(number: Int) = "96000000-0000-4000-8000-" + number.toString().padStart(12, '0')
        fun point(x: Int, y: Int) = ProMaskPoint((x + .5f) / EDGE, (y + .5f) / EDGE)
        fun destination(x: Int, y: Int) = ProMaskStroke(listOf(point(x, y)), .05f, 255)
        fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * EDGE + x]
        fun healPixels() = IntArray(EDGE * EDGE) { index ->
            val x = index % EDGE
            val y = index / EDGE
            gray(if (x < 16 && y < 32) { if (x in 7..9) 200 else 100 } else 80)
        }
        fun clonePixels() = IntArray(EDGE * EDGE) { index ->
            val x = index % EDGE
            val y = index / EDGE
            gray(when {
                x == 48 && y == 32 -> 0
                x < 16 && y < 32 -> 200
                else -> 80
            })
        }
        fun cloneComposite() = IntArray(EDGE * EDGE) { index ->
            gray(if (index % EDGE < 16 && index / EDGE < 32) 30 else 80)
        }
    }
}

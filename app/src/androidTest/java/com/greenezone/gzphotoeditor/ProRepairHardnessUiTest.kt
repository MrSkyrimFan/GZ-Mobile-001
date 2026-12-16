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
import com.greenezone.gzphotoeditor.ui.ProSection
import com.greenezone.gzphotoeditor.ui.ProViewport
import kotlin.math.roundToInt
import kotlin.math.sqrt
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
class ProRepairHardnessUiTest {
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
            assertTrue("The session must own this exact document and revision", session.isCheckpointReadyFor(document))
            return session.copy(checkpointBinding = null)
        }
    }
    private data class Custody(
        val live: Snapshot, val named: NamedProject<ProStore.SavedProject>, val wire: ByteArray
    )

    @Test fun selectedHealHardnessKeepsFrozenPixelsThroughRefusalAndRecovery() = withWork(true) { work, owned, seeded ->
        selectTarget(work)
        openRepair("pro-sampled-heal")
        val before = custody(work)
        assertRetainedLayerContext(before.live, 0)
        val record = requireNotNull(seeded.layers.single().authoredHeal)
        val frozen = record.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(173, record.recipe.operations.first().stroke.strength)
        // The 11-column donor mean is 100: four 240 + seven 20. Target 60 + 240 - 100 = 200.
        assertGrayExact(200, record.recipe.operations.first().donor.pixel(12, 16))
        val beforePixels = exportPng(work, owned, chooseFormat = true)
        assertArrayEquals(expectedPixels(healing = true, firstSoft = false, secondSoft = false), beforePixels)
        assertFalloff(beforePixels, 16, soft = false)

        openReview("Sampled heal")
        chooseRepair(0)
        assertSlider("Repair strength", 173f)
        rule.onNodeWithText("Remove fill", substring = false).assertDoesNotExist()
        adjustHardness()
        assertSlider("Repair hardness", 1f)
        setHardness(1f)
        rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
        assertKept(work, before)
        setHardness(0f)
        awaitReady("pro-fill-review-apply")
        comparePreview(work, before, before = 155, after = 108, y = 19)

        // Switching modes retires the exact staged Hardness callback and seeds saved Strength.
        val retiredHardnessApply = requireNotNull(rule.onNodeWithTag("pro-fill-review-apply")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-fill-review-adjust-strength")
        assertSlider("Repair strength", 173f)
        rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
        rule.runOnIdle { retiredHardnessApply() }
        rule.waitForIdle()
        assertKept(work, before)
        assertFrozen(record, requireNotNull(snapshot(work).document.layers.single().authoredHeal), frozen)
        adjustHardness()
        assertSlider("Repair hardness", 1f)
        rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
        setHardness(0f)
        awaitReady("pro-fill-review-apply")
        setHardness(1f)
        rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
        assertKept(work, before)
        setHardness(0f)
        awaitReady("pro-fill-review-apply")
        tag("pro-fill-review-cancel")
        assertKept(work, before)
        awaitPixel(40, 19, 155)

        chooseRepair(0)
        adjustHardness()
        setHardness(0f)
        awaitReady("pro-fill-review-apply")
        val retiredApply = requireNotNull(rule.onNodeWithTag("pro-fill-review-apply")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-fill-review-close")
        rule.openProTool("Layers")
        awaitLayerContext(work, 0)
        val retired = custody(work)
        assertEquals(before.live.copy(session = before.live.session.copy(section = ProSection.LAYERS)), retired.live)
        rule.runOnIdle { retiredApply() }
        rule.waitForIdle()
        assertKept(work, retired)
        assertFrozen(record, requireNotNull(snapshot(work).document.layers.single().authoredHeal), frozen)

        openRepair("pro-sampled-heal")
        val recoverable = custody(work)
        assertEquals(before.live, recoverable.live)
        openReview("Sampled heal")
        chooseRepair(0)
        adjustHardness()
        setHardness(0f)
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
        waitText("Repair hardness updated.")
        val recovered = awaitHardness(work, recoverable.live, healing = true, operation = 0, hardness = 0f)
        val updated = requireNotNull(recovered.document.layers.single().authoredHeal)
        assertHardnessOnly(record, updated, frozen, 0, 0f)
        assertNamedKept(work, recoverable)
        val afterPixels = exportPng(work, owned, chooseFormat = false)
        assertArrayEquals(expectedPixels(healing = true, firstSoft = true, secondSoft = false), afterPixels)
        assertFalloff(afterPixels, 16, soft = true)
        assertOnlySelectedChanged(beforePixels, afterPixels, 40, 16)
        undoRedo(work, recoverable.live, recovered, beforePixels, afterPixels, owned)
        saveNamed(work, recovered.document, seeded)
        coldOpen(work, recovered.document, seeded)
        assertHardnessOnly(record, requireNotNull(snapshot(work).document.layers.single().authoredHeal), frozen, 0, 0f)
        assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = true))
        assertOriginals(work)
    }

    @Test fun selectedHealRetainsCommittedHardnessThroughStrengthUndoAndNamedOpen() =
        withWork(true) { work, _, seeded ->
            selectTarget(work)
            openRepair("pro-sampled-heal")
            val before = custody(work)
            assertRetainedLayerContext(before.live, 0)
            val original = requireNotNull(seeded.layers.single().authoredHeal)
            val frozen = original.recipe.operations.map { it.donor.copyPixels() }
            val selected = original.recipe.operations.first()
            val following = original.recipe.operations.last()

            openReview("Sampled heal")
            chooseRepair(0)
            assertSlider("Repair strength", 173f)
            adjustHardness()
            assertSlider("Repair hardness", 1f)
            setHardness(0f)
            awaitReady("pro-fill-review-apply")
            tag("pro-fill-review-apply")
            waitText("Repair hardness updated.")
            val hardened = awaitHardness(work, before.live, healing = true, operation = 0, hardness = 0f)
            val hardenedRecord = requireNotNull(hardened.document.layers.single().authoredHeal)
            assertHardnessOnly(original, hardenedRecord, frozen, 0, 0f)

            awaitReady("pro-repair-strength-open")
            openReview("Sampled heal")
            chooseRepair(0)
            assertSlider("Repair strength", 173f)
            rule.onNodeWithContentDescription("Repair strength", substring = false)
                .performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(128f) }
            assertSlider("Repair strength", 128f)
            awaitReady("pro-fill-review-apply")
            tag("pro-fill-review-apply")
            waitText("Repair strength updated.")

            val hardOperation = hardenedRecord.recipe.operations.first()
            val expectedOperation = hardOperation.copy(stroke = hardOperation.stroke.copy(strength = 128))
            val expectedRecord = hardenedRecord.copy(recipe = ProCloneRecipe(listOf(expectedOperation, following)))
            val expected = hardened.document.copy(layers =
                listOf(hardened.document.layers.single().copy(authoredHeal = expectedRecord)))
            val combinedHistory = ProHistory(undo = hardened.session.history.undo + historyEntry(hardened))
            waitFor("combined Heal edit committed with its bound history") {
                work.document.value == expected && work.session.value.history == combinedHistory &&
                    work.session.value.isCheckpointReadyFor(work.document.value)
            }
            val combined = snapshot(work)
            val combinedRecord = requireNotNull(combined.document.layers.single().authoredHeal)
            assertEquals(selected.id, combinedRecord.recipe.operations.first().id)
            assertEquals(0f, combinedRecord.recipe.operations.first().stroke.destination.hardness, 0f)
            assertEquals(following, combinedRecord.recipe.operations.last())
            assertFrozen(original, combinedRecord, frozen)
            assertEquals(hardened.checkedSession().copy(history = combinedHistory,
                contentRevision = hardened.session.contentRevision + 1L,
                settledContext = null, settledContextDocument = null), combined.checkedSession())
            assertNamedKept(work, before)
            assertOriginals(work)

            val undoHistory = ProHistory(hardened.session.history.undo, listOf(historyEntry(combined)))
            history("Undo")
            waitFor("Undo restores committed Hardness with Strength 173") {
                work.document.value == hardened.document && work.session.value.history == undoHistory &&
                    work.session.value.isCheckpointReadyFor(work.document.value)
            }
            val undone = snapshot(work)
            assertEquals(hardened.checkedSession().copy(history = undoHistory,
                contentRevision = combined.session.contentRevision + 1L,
                settledContext = null, settledContextDocument = null), undone.checkedSession())
            assertNamedKept(work, before)
            history("Redo")
            waitFor("Redo restores both Heal edits before named Save") {
                work.document.value == expected && work.session.value.history == combinedHistory &&
                    work.session.value.isCheckpointReadyFor(work.document.value)
            }
            assertEquals(combined.checkedSession().copy(contentRevision = combined.session.contentRevision + 2L),
                snapshot(work).checkedSession())

            saveNamed(work, expected, seeded)
            coldOpen(work, expected, seeded)
            val reopened = requireNotNull(snapshot(work).document.layers.single().authoredHeal)
            assertEquals(expectedRecord, reopened)
            assertFrozen(original, reopened, frozen)
            assertOriginals(work)
        }

    @Test fun cloneAndMatchPatchDecksEditSelectedFrozenDonorHardness() = withWork(false) { work, owned, seeded ->
        selectTarget(work)
        openRepair("pro-continuous-clone")
        // The current Visible choice sees 30; the already frozen patches retain 200.
        tag("pro-clone-sample-visible")
        rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
        val before = custody(work)
        assertRetainedLayerContext(before.live, 0)
        val record = requireNotNull(seeded.layers.first().authoredClone)
        val frozen = record.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(ProCloneSampling.ORIGINAL, record.recipe.operations[0].sampling)
        assertNotNull(record.recipe.operations[0].stroke.alignedDestination)
        assertNotEquals(record.recipe.operations[0].stroke.destination.points.first(),
            record.recipe.operations[0].stroke.alignedDestination)
        assertEquals(ProCloneSampling.CURRENT_AND_BELOW, record.recipe.operations[1].sampling)
        assertEquals(ProCloneOperationKind.HARMONIC_FILL, record.recipe.operations[2].kind)
        val beforePixels = exportPng(work, owned, chooseFormat = true)
        assertArrayEquals(expectedPixels(healing = false, firstSoft = false, secondSoft = false), beforePixels)

        openReview("Continuous clone")
        rule.onNodeWithTag("pro-fill-review-row-0").assertExists()
        rule.onNodeWithTag("pro-fill-review-row-1").assertExists()
        rule.onNodeWithTag("pro-fill-review-row-2").assertDoesNotExist()
        chooseRepair(0)
        adjustHardness()
        setHardness(0f)
        awaitReady("pro-fill-review-apply")
        comparePreview(work, before, before = 155, after = 108, y = 19)
        tag("pro-fill-review-apply")
        waitText("Repair hardness updated.")
        val cloneEdited = awaitHardness(work, before.live, healing = false, operation = 0, hardness = 0f)
        val cloneRecord = requireNotNull(cloneEdited.document.layers.first().authoredClone)
        assertHardnessOnly(record, cloneRecord, frozen, 0, 0f)
        assertNamedKept(work, before)
        val clonePixels = exportPng(work, owned, chooseFormat = false)
        assertArrayEquals(expectedPixels(healing = false, firstSoft = true, secondSoft = false), clonePixels)
        assertFalloff(clonePixels, 16, soft = true)
        assertFalloff(clonePixels, 48, soft = false)
        assertOnlySelectedChanged(beforePixels, clonePixels, 40, 16)

        // Match Patch and Clone share native DONOR records; no Patch-origin flag is invented.
        selectTarget(work)
        openRepair("pro-matched-patch")
        val patchBefore = custody(work)
        assertRetainedLayerContext(patchBefore.live, 0)
        openReview("Match patch")
        rule.onNodeWithTag("pro-fill-review-row-2").assertDoesNotExist()
        chooseRepair(1)
        rule.onNodeWithText("Repair 2", substring = false).assertExists()
        assertSlider("Repair strength", 173f)
        adjustHardness()
        setHardness(0f)
        awaitReady("pro-fill-review-apply")
        comparePreview(work, patchBefore, before = 155, after = 108, y = 51)
        tag("pro-fill-review-apply")
        waitText("Repair hardness updated.")
        val patchEdited = awaitHardness(work, patchBefore.live, healing = false, operation = 1, hardness = 0f)
        val patchRecord = requireNotNull(patchEdited.document.layers.first().authoredClone)
        assertHardnessOnly(cloneRecord, patchRecord, frozen, 1, 0f)
        assertNamedKept(work, patchBefore)
        val afterPixels = exportPng(work, owned, chooseFormat = false)
        assertArrayEquals(expectedPixels(healing = false, firstSoft = true, secondSoft = true), afterPixels)
        assertFalloff(afterPixels, 16, soft = true)
        assertFalloff(afterPixels, 48, soft = true)
        assertOnlySelectedChanged(clonePixels, afterPixels, 40, 48)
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
            val stroke = ProCloneStroke(point(12, 16), destination(40, y), strength = 173)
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
        val firstStroke = ProCloneStroke(point(12, 8), destination(40, 16), strength = 173,
            alignedDestination = point(40, 8))
        val secondStroke = ProCloneStroke(point(12, 16), destination(40, 48), strength = 173)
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
        assertGrayExact(60, fill.pixel(48, 32))
        val record = ProAuthoredClone(requireNotNull(targetPhoto.originalIdentity),
            ProCloneRecipe(listOf(first, second, fillOperation)))
        val witnessUri = pngPhoto("witness", IntArray(EDGE * EDGE) { index ->
            if (index % EDGE < 24 && index / EDGE < 32) gray(30) else Color.TRANSPARENT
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

    private fun revisedOperation(operation: ProCloneOperation, hardness: Float): ProCloneOperation {
        val old = operation.stroke.destination
        val destination = ProMaskStroke(old.points, old.radius, old.target, hardness,
            old.opacityPercent, old.pressureSamples, old.flowPercent)
        return operation.copy(stroke = operation.stroke.copy(destination = destination))
    }

    private fun revisedRecord(before: ProAuthoredClone, selected: Int, hardness: Float) =
        before.copy(recipe = ProCloneRecipe(before.recipe.operations.mapIndexed { index, operation ->
            if (index == selected) revisedOperation(operation, hardness) else operation
        }))

    private fun assertHardnessOnly(
        before: ProAuthoredClone, after: ProAuthoredClone, frozen: List<IntArray>, selected: Int, hardness: Float
    ) {
        assertEquals(revisedRecord(before, selected, hardness), after)
        assertFrozen(before, after, frozen)
        before.recipe.operations.zip(after.recipe.operations).forEachIndexed { index, (old, new) ->
            assertEquals(old.id, new.id)
            assertEquals(old.kind, new.kind)
            assertEquals(old.sampling, new.sampling)
            assertEquals(old.stroke.donor, new.stroke.donor)
            assertEquals(old.stroke.strength, new.stroke.strength)
            assertEquals(old.stroke.alignedDestination, new.stroke.alignedDestination)
            assertEquals(old.stroke.offsetX, new.stroke.offsetX, 0.0)
            assertEquals(old.stroke.offsetY, new.stroke.offsetY, 0.0)
            assertEquals(old.donor.ref, new.donor.ref)
            assertEquals(old.stroke.destination.points, new.stroke.destination.points)
            assertEquals(old.stroke.destination.radius, new.stroke.destination.radius, 0f)
            assertEquals(old.stroke.destination.target, new.stroke.destination.target)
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

    private fun awaitHardness(
        work: Work, before: Snapshot, healing: Boolean, operation: Int, hardness: Float
    ): Snapshot {
        val layer = before.document.layers.first()
        val original = requireNotNull(if (healing) layer.authoredHeal else layer.authoredClone)
        val record = revisedRecord(original, operation, hardness)
        val expectedLayer = if (healing) layer.copy(authoredHeal = record) else layer.copy(authoredClone = record)
        val expectedDocument = before.document.copy(layers = listOf(expectedLayer) + before.document.layers.drop(1))
        val expectedEntry = historyEntry(before)
        val expectedHistory = ProHistory(undo = before.session.history.undo + expectedEntry)
        waitFor("selected Hardness committed: " + operation + " -> " + hardness) {
            work.document.value == expectedDocument && work.session.value.history.undo.size == expectedHistory.undo.size &&
                work.session.value.isCheckpointReadyFor(work.document.value)
        }
        return snapshot(work).also { after ->
            assertEquals(expectedDocument, after.document)
            assertEquals(expectedEntry, after.session.history.undo.last())
            assertEquals(expectedHistory, after.session.history)
            assertNull(after.session.settledContext)
            assertNull(after.session.settledContextDocument)
            assertEquals(before.checkedSession().copy(history = expectedHistory,
                contentRevision = before.session.contentRevision + 1L,
                settledContext = null, settledContextDocument = null), after.checkedSession())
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
        awaitPixel(40, y, before)
        rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
        tag("pro-fill-review-after")
        rule.onNodeWithTag("pro-fill-review-after").assertIsSelected()
        awaitReady("pro-fill-review-apply")
        awaitPixel(40, y, after)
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

    private fun adjustHardness() = tag("pro-fill-review-adjust-hardness")

    private fun assertSlider(label: String, expected: Float) {
        val node = rule.onNodeWithContentDescription(label, substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertEquals(expected, node.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
    }

    private fun setHardness(value: Float) {
        rule.onNodeWithContentDescription("Repair hardness", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        rule.waitForIdle()
    }

    private fun selectTarget(work: Work) {
        rule.openProTool("Layers")
        tag("pro-layer-0")
        rule.onNodeWithTag("pro-layer-0").assertIsSelected()
        awaitLayerContext(work, 0)
    }

    private fun expectedLayerContext(snapshot: Snapshot, index: Int) = NativeProViewContext(
        snapshot.session.saveTarget.workId, snapshot.session.contentRevision, snapshot.session.sourceRevision,
        NativeProViewTarget.Leaf(requireNotNull(snapshot.document.layers[index].layerId)),
        NativeProContextTool.LAYERS,
        NativeProContextViewport(1f, .5f, .5f, ProCanvasSetup.from(snapshot.document))
    )

    private fun assertRetainedLayerContext(snapshot: Snapshot, index: Int) {
        assertEquals(index, snapshot.session.selectedLayer)
        assertEquals(ProViewport(1f, .5f, .5f), snapshot.session.viewport)
        assertEquals(expectedLayerContext(snapshot, index), snapshot.session.settledContext)
        assertFalse(requireNotNull(snapshot.session.settledContext).selectionUnavailable)
        assertSame("The retained view owns the mounted document instance",
            snapshot.document, snapshot.session.settledContextDocument)
    }

    private fun awaitLayerContext(work: Work, index: Int) {
        val selected = snapshot(work)
        val expected = expectedLayerContext(selected, index)
        waitFor("selected Layers context settled for leaf " + index, details = {
            "expectedContext=" + expected + "; actualContext=" + work.session.value.settledContext +
                "; pairedDocument=" + (work.session.value.settledContextDocument === selected.document)
        }) {
            val current = work.session.value
            work.document.value === selected.document && current.section == ProSection.LAYERS &&
                current.selectedLayer == index && current.viewport == ProViewport(1f, .5f, .5f) &&
                current.settledContext == expected && current.settledContextDocument === selected.document &&
                current.isCheckpointReadyFor(selected.document)
        }
        assertRetainedLayerContext(snapshot(work), index)
    }

    private fun historyEntry(snapshot: Snapshot) = ProHistoryEntry(
        snapshot.document, snapshot.session.resetDocument, snapshot.session.selectedLayer, snapshot.session.saveTarget
    )

    private fun undoRedo(
        work: Work, before: Snapshot, after: Snapshot, beforePixels: IntArray,
        afterPixels: IntArray, owned: MutableList<Uri>
    ) {
        val expectedRedoEntry = historyEntry(after)
        val expectedUndoHistory = ProHistory(before.session.history.undo, listOf(expectedRedoEntry))
        history("Undo")
        waitFor("Undo restored the previous document with its bound session") {
            work.document.value == before.document && work.session.value.isCheckpointReadyFor(work.document.value)
        }
        val undone = snapshot(work)
        assertEquals(before.session.history.undo, undone.session.history.undo)
        assertEquals(expectedRedoEntry, undone.session.history.redo.single())
        assertEquals(expectedUndoHistory, undone.session.history)
        assertNull(undone.session.settledContext)
        assertNull(undone.session.settledContextDocument)
        assertEquals(before.checkedSession().copy(history = expectedUndoHistory,
            contentRevision = after.session.contentRevision + 1L,
            settledContext = null, settledContextDocument = null), undone.checkedSession())
        assertArrayEquals(beforePixels, exportPng(work, owned, chooseFormat = false))
        history("Redo")
        waitFor("Redo restored the revised document with its bound session") {
            work.document.value == after.document && work.session.value.isCheckpointReadyFor(work.document.value)
        }
        val redone = snapshot(work)
        val expectedRedoHistory = ProHistory(undo = before.session.history.undo + historyEntry(before))
        assertEquals(expectedRedoHistory, redone.session.history)
        assertEquals(after.session.history, redone.session.history)
        assertNull(redone.session.settledContext)
        assertNull(redone.session.settledContextDocument)
        assertEquals(after.checkedSession().copy(contentRevision = after.session.contentRevision + 2L), redone.checkedSession())
        assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = false))
    }

    private fun saveNamed(work: Work, expected: ProDocument, reset: ProDocument) {
        val before = snapshot(work)
        assertEquals(expected, before.document)
        assertEquals(reset, before.session.resetDocument)
        val previousSaved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        option("Save project")
        waitText("Editable Pro project saved")
        waitFor("named Save retained the adjusted document") {
            ProStore.loadNamed(work.context, work.name)?.content?.document == expected
        }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(previousSaved.project.id, saved.project.id)
        assertEquals(expected, saved.content.document)
        assertEquals(reset, saved.content.resetDocument)
        assertNull(saved.content.linkedWork)
        val expectedTarget = before.session.saveTarget.copy(name = saved.project.name, savedRef = saved.project)
        fun rebound(entry: ProHistoryEntry): ProHistoryEntry {
            assertTrue(entry.saveTarget.workId == 0L || entry.saveTarget.workId == expectedTarget.workId)
            return if (entry.saveTarget.workId == expectedTarget.workId) entry.copy(saveTarget = expectedTarget) else entry
        }
        val expectedHistory = ProHistory(before.session.history.undo.map(::rebound),
            before.session.history.redo.map(::rebound))
        val priorBaseline = requireNotNull(before.session.baselines[expectedTarget.workId])
        val expectedBaselines = before.session.baselines +
            (expectedTarget.workId to ProWorkBaseline(priorBaseline.entryDocument, expected))
        val expectedSession = before.session.copy(saveTarget = expectedTarget,
            history = expectedHistory, baselines = expectedBaselines,
            entryDocument = before.session.entryDocument ?: expected)
        waitFor("Save rebound the complete live history and baseline") {
            work.session.value == expectedSession
        }
        assertEquals(Snapshot(expected, expectedSession), snapshot(work))
        // Standalone named projects carry current/reset, not the NativeWork history manifest.
        assertArrayEquals(ProStore.encodeProject(expected, reset), namedFile(work).readBytes())
        assertOriginals(work)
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
        val named = requireNotNull(ProStore.loadNamed(work.context, work.name))
        val wire = namedFile(work).readBytes()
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
        val empty = snapshot(work)
        assertEquals(ProDocument(), empty.document)
        assertEquals(ProHistory(), empty.session.history)
        assertNull(empty.session.resetDocument)
        assertNotEquals(oldOwner, empty.session.ownerId)
        openNamed(work, expected)
        awaitLayerContext(work, 0)
        val reopened = snapshot(work)
        assertEquals(empty.session.ownerId, reopened.session.ownerId)
        assertEquals(expected, reopened.document)
        assertEquals(reset, reopened.session.resetDocument)
        // This is the standalone Open checkpoint, not a claim that saved Undo was restored.
        assertEquals(ProHistory(undo = listOf(historyEntry(empty))), reopened.session.history)
        assertEquals(named.project, reopened.session.saveTarget.savedRef)
        assertEquals(ProWorkBaseline(expected, expected),
            reopened.session.baselines[reopened.session.saveTarget.workId])
        assertEquals(named, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(wire, namedFile(work).readBytes())
        assertOriginals(work)
    }

    private fun assertFalloff(pixels: IntArray, y: Int, soft: Boolean) {
        assertGrayExact(155, at(pixels, 40, y))
        assertGrayExact(if (soft) 108 else 155, at(pixels, 40, y + 3))
        assertGrayExact(if (soft) 60 else 155, at(pixels, 40, y + 6))
        assertGrayExact(60, at(pixels, 40, y + 7))
    }

    private fun assertOnlySelectedChanged(before: IntArray, after: IntArray, x: Int, y: Int) {
        assertTrue(before.indices.any { before[it] != after[it] })
        for (index in after.indices) {
            val dx = index % EDGE - x
            val dy = index / EDGE - y
            if (dx * dx + dy * dy > 36) {
                assertEquals("Outside selected radius at " + index % EDGE + "," + index / EDGE,
                    before[index], after[index])
            }
        }
    }

    private fun assertGrayExact(expected: Int, actual: Int) = assertEquals(gray(expected), actual)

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
                    "; heals=" + layer?.authoredHeal?.recipe?.operations?.map { it.id to it.stroke.destination.hardness } +
                    "; repairs=" + layer?.authoredClone?.recipe?.operations?.map { it.id to it.stroke.destination.hardness } +
                    "; outputPickers=" + work?.outputPickers + "; " + details()
            }.getOrElse { "diagnostic unavailable: " + it.javaClass.simpleName }
            val message = "Unmet: " + name + "; last completed: " + lastCompletedPhase + "; " + state
            runCatching { Log.e("ProRepairHardness", message) }
            problem.addSuppressed(AssertionError(message))
            throw problem
        }
    }

    private fun withWork(healing: Boolean, test: (Work, MutableList<Uri>, ProDocument) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-repair-hardness-").toFile()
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
            val work = Work(context, source, "Hardness " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-repair-hardness-$role-" + System.nanoTime() + ".png")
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
        const val RADIUS = 6f / 64f
        val SIZE = ProPixelSize(EDGE, EDGE)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
        fun gray(value: Int) = Color.rgb(value, value, value)
        fun id(number: Int) = "98000000-0000-4000-8000-" + number.toString().padStart(12, '0')
        fun point(x: Int, y: Int) = ProMaskPoint((x + .5f) / EDGE, (y + .5f) / EDGE)
        fun destination(x: Int, y: Int) = ProMaskStroke(listOf(point(x, y)), RADIUS, 255)
        fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * EDGE + x]
        fun healPixels() = IntArray(EDGE * EDGE) { index ->
            val x = index % EDGE
            gray(if (x < 24) { if (x % 11 in 0..3) 240 else 20 } else 60)
        }
        fun clonePixels() = IntArray(EDGE * EDGE) { index ->
            val x = index % EDGE
            val y = index / EDGE
            gray(when {
                x == 48 && y == 32 -> 0
                x < 24 -> 200
                else -> 60
            })
        }

        // Independent native-grid oracle: no mask sampler, heal routine or renderer is called.
        // A six-pixel brush uses an 11-column Heal mean; every touched donor/target window
        // lies wholly inside its periodic donor or constant 60 target field.
        fun expectedPixels(healing: Boolean, firstSoft: Boolean, secondSoft: Boolean): IntArray =
            IntArray(EDGE * EDGE) { index ->
                val x = index % EDGE
                val y = index / EDGE
                var value = if (x < 24) {
                    if (healing) { if (x % 11 in 0..3) 240 else 20 }
                    else if (y < 32) 30 else 200
                } else 60 // The retained Fill restores its one zero pixel to 60.
                for ((cy, soft) in listOf(16 to firstSoft, 48 to secondSoft)) {
                    val dx = x - 40
                    val dy = y - cy
                    val distanceSquared = dx * dx + dy * dy
                    if (distanceSquared <= 36) {
                        val coverage = if (!soft) 255 else
                            ((6.0 - sqrt(distanceSquared.toDouble())) * 255 / 6.0).roundToInt()
                        val donor = if (!healing || (x - 28) % 11 in 0..3) 200 else 0
                        value = (60 + (donor - 60) * coverage * 173 / 65_025.0).roundToInt()
                    }
                }
                gray(value)
            }
    }

}

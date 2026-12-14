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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProAuthoredClone
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCloneOperation
import com.greenezone.gzphotoeditor.editor.ProCloneSampling
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProHealReviseTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver
    private var diagnosticWork: Work? = null
    private var lastCompletedPhase = "fixture setup"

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

    @Test fun revisesOriginalHealDonorAndReopens() = withWork(originalPixels()) { work, owned ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        waitFor("New Photo adopted") { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        assertEquals(ProPixelSize(EDGE, EDGE), snapshot(work).document.layers.single().sourceSize)
        openHeal()
        pickDonor(15.5f, 16.5f)
        drawNativeStroke(44.5f, 20.5f, 54.5f, 20.5f)
        waitText("1 heal stroke")
        drawNativeStroke(44.5f, 44.5f, 54.5f, 44.5f)
        waitText("2 heal strokes")
        saveNamed(work, snapshot(work).document)
        openHeal()
        val captured = snapshot(work)
        val original = heal(captured.document, 0)
        val (first, later) = original.recipe.operations
        assertNotEquals(first.id, later.id)
        assertEquals(ProCloneSampling.ORIGINAL, first.sampling)
        assertEquals(ProCloneSampling.ORIGINAL, later.sampling)
        assertNull(first.stroke.alignedDestination)
        assertTrue(first.stroke.destination.points.size > 2)
        // A five-column mean is 120: 176 + (160 - 120) = 216, not raw donor 160.
        assertGray(216, first.donor.pixel(15, 16))
        assertGray(216, later.donor.pixel(15, 16))
        val firstFrozen = first.donor.copyPixels()
        val laterFrozen = later.donor.copyPixels()
        val beforePixels = exportPng(work, owned, chooseFormat = true)
        assertGray(216, at(beforePixels, 44, 20))
        assertGray(216, at(beforePixels, 44, 44))
        assertGray(60, at(beforePixels, 15, 44))
        assertGray(TARGET, at(beforePixels, 44, 32))

        fun choose() {
            tag("pro-clone-resample-row-" + first.id)
            waitText("Sample from · Original photo")
            waitText("Tap a replacement donor on the original photo.")
            awaitPixel(44.5f, 20.5f, TARGET)
        }
        fun stage() {
            tapCanvas(15.5f, 44.5f)
            waitText("Previewing the revised heal.")
            awaitReady("pro-clone-resample-apply")
            // The opposite donor's mean is 100: 176 + (60 - 100) = 136, not raw 60.
            awaitPixel(44.5f, 20.5f, 136)
            awaitPixel(44.5f, 44.5f, 216)
            assertUnchanged(work, captured)
        }

        tag("pro-clone-resample-open")
        choose()
        stage()
        compareStaged(work, captured, 20.5f, before = 216, after = 136)
        val staleApply = requireNotNull(rule.onNodeWithTag("pro-clone-resample-apply")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-clone-resample-back")
        assertUnchanged(work, captured)
        rule.openProTool("Layers")
        val retiredTool = snapshot(work)
        assertEquals("LAYERS", retiredTool.session.section.name)
        assertEquals(captured.document, retiredTool.document)
        assertEquals(captured.session.history, retiredTool.session.history)
        rule.runOnIdle { staleApply() }
        rule.waitForIdle()
        assertUnchanged(work, retiredTool)
        assertArrayEquals(firstFrozen, heal(snapshot(work).document, 0).recipe.operations.first().donor.copyPixels())

        openHeal()
        tag("pro-clone-resample-open")
        choose()
        stage()
        try {
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use {
                it.write(originalBytes + byteArrayOf(7))
            }
            tag("pro-clone-resample-apply")
            waitText("Could not verify the original photo. The existing donor was kept.")
            assertUnchanged(work, captured)
            assertEquals(captured.document, requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document)
        } finally {
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(originalBytes) }
        }
        awaitReady("pro-clone-resample-apply")
        tag("pro-clone-resample-apply")
        waitText("Heal donor revised.")
        val revised = awaitRevision(work, captured, 0, first)
        val updated = heal(revised.document, 0)
        assertRevision(original, updated, first, later, laterFrozen,
            expectedRevision = captured.session.contentRevision, sameCoordinates = false)
        val replacement = updated.recipe.operations.first()
        assertEquals(first.stroke.donor.x, replacement.stroke.donor.x, .0001f)
        assertEquals(44.5f / EDGE, replacement.stroke.donor.y, .0001f)
        assertEquals(captured.document.layers.single().copy(authoredHeal = updated), revised.document.layers.single())
        assertGray(136, replacement.donor.pixel(15, 44))
        val afterPixels = exportPng(work, owned, chooseFormat = false)
        assertGray(136, at(afterPixels, 44, 20))
        assertGray(216, at(afterPixels, 44, 44))
        assertGray(60, at(afterPixels, 15, 44))
        assertOnlyFirstChanged(beforePixels, afterPixels, firstY = 20)
        undoRedo(work, captured, revised, beforePixels, afterPixels, owned)
        saveNamed(work, revised.document)
        coldOpen(work, revised.document)
        assertEquals(updated, heal(snapshot(work).document, 0))
        assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(originalBytes, bytes(work.photo))

        openHeal()
        tag("pro-clone-resample-open")
        tag("pro-clone-resample-row-" + first.id)
        waitText("Tap a replacement donor on the original photo.")
        val beforeNoOp = snapshot(work)
        tag("pro-heal-resample-refresh")
        waitText("The saved donor is unchanged. The existing heal was kept.")
        assertUnchanged(work, beforeNoOp)
        rule.onNodeWithTag("pro-clone-resample-apply").assertDoesNotExist()
        assertEquals(updated, heal(snapshot(work).document, 0))
        assertArrayEquals(originalBytes, bytes(work.photo))
    }

    @Test fun refreshesSampledHealDonorAndReopens() = withWork(IntArray(EDGE * EDGE) { index ->
        if (index / EDGE < EDGE / 2) Color.TRANSPARENT else gray(TARGET)
    }) { work, owned ->
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE, EDGE / 2)
        val donorUri = pngPhoto("donor", half.width, half.height, IntArray(half.width * half.height) {
            gray(if (it % EDGE in 14..16) 160 else 60)
        }).also { owned += it }
        val upperUri = pngPhoto("visible", half.width, half.height,
            IntArray(half.width * half.height) { gray(90) }).also { owned += it }
        val originals = listOf(work.photo, donorUri, upperUri).associateWith(::bytes)
        val donor = ProImageGeometry.recordImport(
            ProLayer(donorUri.toString(), name = "Texture donor", y = .25f).withNewLayerId(), half)
        val target = ProImageGeometry.recordImport(
            ProLayer(work.photo.toString(), name = "Heal target").withNewLayerId(), size)
        val upper = ProImageGeometry.recordImport(
            ProLayer(upperUri.toString(), name = "Visible witness", y = .25f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val groupId = UUID.randomUUID().toString()
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(invert))
        val group = ProLayerNode.Group(groupId, "Donor Group", listOf(node(donor)), effectStack = effectStack)
        fun tree(value: ProLayerNode.Group) = ProLayerTree(listOf(value, node(target), node(upper)))
        val baseline = ProDocument(listOf(donor, target, upper), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree(group))
        assertTrue(ProMath.valid(baseline))
        assertTrue(ProStore.save(work.context, work.name, baseline))
        openNamed(work, baseline)

        fun openTargetHeal(scope: ProCloneSampling) {
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.onNodeWithTag("pro-layer-1").assertIsSelected()
            openHeal()
            tag("pro-clone-sample-" + scope.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + scope.name.lowercase()).assertIsSelected()
        }
        openTargetHeal(ProCloneSampling.CURRENT_AND_BELOW)
        pickDonor(15.5f, 16.5f)
        drawNativeStroke(44.5f, 44.5f, 54.5f, 44.5f)
        waitText("1 heal stroke")
        drawNativeStroke(44.5f, 54.5f, 54.5f, 54.5f)
        waitText("2 heal strokes")
        val captured = snapshot(work)
        val original = heal(captured.document, 1)
        val (first, later) = original.recipe.operations
        assertNotEquals(first.id, later.id)
        assertEquals(ProCloneSampling.CURRENT_AND_BELOW, first.sampling)
        assertEquals(ProCloneSampling.CURRENT_AND_BELOW, later.sampling)
        assertGray(136, first.donor.pixel(15, 16))
        assertGray(136, later.donor.pixel(15, 16))
        val firstFrozen = first.donor.copyPixels()
        val laterFrozen = later.donor.copyPixels()
        val capturedPixels = exportPng(work, owned, chooseFormat = true)
        // Five-column means: 176 + (95 - 135) = 136. The upper Visible donor is flat 90.
        assertGray(136, at(capturedPixels, 44, 44))
        assertGray(136, at(capturedPixels, 44, 54))
        assertGray(90, at(capturedPixels, 15, 16))

        rule.openProTool("Layers")
        tag("pro-group-" + groupId)
        rule.openProTool("Effects")
        tag("pro-effect-instance-" + invert.id)
        tag("pro-group-effect-toggle")
        val disabled = group.copy(effectStack = ProEffectStack(effectStack.owner, listOf(invert.copy(enabled = false))))
        val changedDocument = captured.document.copy(layerTree = tree(disabled))
        waitFor("Group Invert disabled") { work.document.value == changedDocument }
        val changed = snapshot(work)
        assertEquals(captured.session.history.undo.size + 1, changed.session.history.undo.size)
        assertEquals(captured.document, changed.session.history.undo.last().document)
        assertEquals(original, heal(changed.document, 1))
        assertArrayEquals(firstFrozen, heal(changed.document, 1).recipe.operations.first().donor.copyPixels())
        assertEquals(listOf(donor, upper), listOf(changed.document.layers.first(), changed.document.layers.last()))
        // Upper root covers the edited donor in output; committed Heals remain frozen.
        assertArrayEquals(capturedPixels, exportPng(work, owned, chooseFormat = false))
        saveNamed(work, changed.document)
        coldOpen(work, changed.document)
        assertEquals(original, heal(snapshot(work).document, 1))
        assertArrayEquals(firstFrozen, heal(snapshot(work).document, 1).recipe.operations.first().donor.copyPixels())
        val beforePixels = exportPng(work, owned, chooseFormat = true)
        assertArrayEquals(capturedPixels, beforePixels)
        openTargetHeal(ProCloneSampling.VISIBLE)
        val before = snapshot(work)

        fun choose() {
            tag("pro-clone-resample-row-" + first.id)
            waitText("Sample from · Current and below")
            waitText("Tap a replacement donor in the sampled stack.")
            // The saved scope renders 160 here, not the upper Visible root's 90.
            awaitPixel(15.5f, 16.5f, 160)
        }
        fun refresh() {
            tag("pro-heal-resample-refresh")
            waitText("Previewing the revised heal.")
            awaitReady("pro-clone-resample-apply")
            // 176 + (160 - 120) = 216. Visible would yield 176; raw donor copying would yield 160.
            awaitPixel(44.5f, 44.5f, 216)
            awaitPixel(44.5f, 54.5f, 136)
            assertUnchanged(work, before)
        }

        tag("pro-clone-resample-open")
        choose()
        val beforeSamePosition = snapshot(work)
        assertUnchanged(work, before)
        tapCanvas(first.stroke.donor.x * EDGE, first.stroke.donor.y * EDGE)
        waitText("Use Refresh saved donor to sample this position again.")
        rule.onNodeWithTag("pro-clone-resample-apply").assertDoesNotExist()
        assertUnchanged(work, beforeSamePosition)
        // Only the explicit Refresh action may recapture the changed content at these coordinates.
        refresh()
        compareStaged(work, before, 44.5f, before = 136, after = 216)
        val staleApply = requireNotNull(rule.onNodeWithTag("pro-clone-resample-apply")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-clone-resample-back")
        assertUnchanged(work, before)
        rule.openProTool("Layers")
        tag("pro-layer-2")
        val otherOwner = snapshot(work)
        rule.runOnIdle { staleApply() }
        rule.waitForIdle()
        assertUnchanged(work, otherOwner)
        assertEquals(before.document, otherOwner.document)
        assertEquals(2, otherOwner.session.selectedLayer)

        openTargetHeal(ProCloneSampling.VISIBLE)
        tag("pro-clone-resample-open")
        choose()
        refresh()
        try {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use {
                it.write(originals.getValue(donorUri) + byteArrayOf(7))
            }
            tag("pro-clone-resample-apply")
            waitText("Could not verify the sampled photo stack. The existing donor was kept.")
            assertUnchanged(work, before)
            assertEquals(changed.document, requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document)
        } finally {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originals.getValue(donorUri)) }
        }
        awaitReady("pro-clone-resample-apply")
        tag("pro-clone-resample-apply")
        waitText("Heal donor revised.")
        val revised = awaitRevision(work, before, 1, first)
        val updated = heal(revised.document, 1)
        assertRevision(original, updated, first, later, laterFrozen,
            expectedRevision = before.session.contentRevision, sameCoordinates = true)
        assertEquals(before.document.copy(layers = listOf(donor, target.copy(authoredHeal = updated), upper)),
            revised.document)
        assertGray(216, updated.recipe.operations.first().donor.pixel(15, 16))
        val afterPixels = exportPng(work, owned, chooseFormat = false)
        assertGray(216, at(afterPixels, 44, 44))
        assertGray(136, at(afterPixels, 44, 54))
        assertGray(90, at(afterPixels, 15, 16))
        assertOnlyFirstChanged(beforePixels, afterPixels, firstY = 44)
        undoRedo(work, before, revised, beforePixels, afterPixels, owned)
        saveNamed(work, revised.document)
        coldOpen(work, revised.document)
        assertEquals(updated, heal(snapshot(work).document, 1))
        assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = true))
        originals.forEach { (uri, originalBytes) -> assertArrayEquals(originalBytes, bytes(uri)) }

        openTargetHeal(ProCloneSampling.VISIBLE)
        tag("pro-clone-resample-open")
        tag("pro-clone-resample-row-" + first.id)
        waitText("Sample from · Current and below")
        waitText("Tap a replacement donor in the sampled stack.")
        val beforeNoOp = snapshot(work)
        tag("pro-heal-resample-refresh")
        waitText("The saved donor is unchanged. The existing heal was kept.")
        assertUnchanged(work, beforeNoOp)
        rule.onNodeWithTag("pro-clone-resample-apply").assertDoesNotExist()
        assertEquals(updated, heal(snapshot(work).document, 1))
        originals.forEach { (uri, originalBytes) -> assertArrayEquals(originalBytes, bytes(uri)) }
    }

    private fun heal(document: ProDocument, index: Int) = requireNotNull(document.layers[index].authoredHeal)

    private fun assertRevision(
        original: ProAuthoredClone, updated: ProAuthoredClone, first: ProCloneOperation,
        later: ProCloneOperation, laterPixels: IntArray, expectedRevision: Long, sameCoordinates: Boolean
    ) {
        val revised = updated.recipe.operations.first()
        assertEquals(2, updated.recipe.operations.size)
        assertEquals(original.source, updated.source)
        assertEquals(original.target, updated.target)
        assertEquals(first.id, revised.id)
        assertEquals(first.kind, revised.kind)
        assertEquals(first.sampling, revised.sampling)
        assertEquals(first.stroke.destination, revised.stroke.destination)
        assertEquals(first.stroke.strength, revised.stroke.strength)
        assertEquals(first.stroke.alignedDestination, revised.stroke.alignedDestination)
        assertEquals(first.donor.ref.target, revised.donor.ref.target)
        if (sameCoordinates) assertEquals(first.stroke, revised.stroke)
        else assertNotEquals(first.stroke.donor, revised.stroke.donor)
        assertNotEquals(first.donor.ref.sha256, revised.donor.ref.sha256)
        // Revision counters belong to the mounted owner, not the previously saved session.
        assertEquals(expectedRevision, revised.donor.ref.contentRevision)
        assertEquals(later, updated.recipe.operations.last())
        assertArrayEquals(laterPixels, updated.recipe.operations.last().donor.copyPixels())
    }

    private fun awaitRevision(work: Work, before: Snapshot, index: Int, first: ProCloneOperation): Snapshot {
        waitFor("selected Heal " + first.id + " committed with one history entry") {
            val operation = work.document.value.layers[index].authoredHeal?.recipe?.operations?.firstOrNull()
            operation != null && operation.id == first.id && operation.donor.ref.sha256 != first.donor.ref.sha256 &&
                work.session.value.history.undo.size == before.session.history.undo.size + 1
        }
        return snapshot(work).also {
            assertEquals(before.session.history.undo, it.session.history.undo.dropLast(1))
            assertEquals(before.document, it.session.history.undo.last().document)
            assertTrue(it.session.history.redo.isEmpty())
            assertEquals(before.session.contentRevision + 1L, it.session.contentRevision)
            assertEquals(before.session.sourceRevision, it.session.sourceRevision)
            assertEquals(before.session.contentRevision, heal(it.document, index).recipe.operations.first().donor.ref.contentRevision)
        }
    }

    private fun assertUnchanged(work: Work, expected: Snapshot) {
        val actual = snapshot(work)
        assertEquals(expected.document, actual.document)
        assertEquals(expected.session, actual.session)
        assertEquals(expected.session.history, actual.session.history)
        assertEquals(expected.session.contentRevision, actual.session.contentRevision)
        assertEquals(expected.session.sourceRevision, actual.session.sourceRevision)
    }

    private fun compareStaged(work: Work, original: Snapshot, y: Float, before: Int, after: Int) {
        tag("pro-clone-resample-before")
        rule.onNodeWithTag("pro-clone-resample-before").assertIsSelected()
        waitText("Showing the existing repair.")
        awaitPixel(44.5f, y, before)
        rule.onNodeWithTag("pro-clone-resample-apply").assertIsNotEnabled()
        tag("pro-clone-resample-after")
        rule.onNodeWithTag("pro-clone-resample-after").assertIsSelected()
        waitText("Previewing the revised heal.")
        awaitReady("pro-clone-resample-apply")
        awaitPixel(44.5f, y, after)
        assertUnchanged(work, original)
    }

    private fun assertOnlyFirstChanged(before: IntArray, after: IntArray, firstY: Int) {
        assertTrue(before.indices.any { before[it] != after[it] })
        for (index in before.indices) {
            val x = index % EDGE
            val y = index / EDGE
            if (x !in 41..58 || y !in (firstY - 3)..(firstY + 4)) {
                assertEquals("Outside revised Heal at " + x + "," + y, before[index], after[index])
            }
        }
    }

    private fun undoRedo(
        work: Work, before: Snapshot, after: Snapshot, beforePixels: IntArray,
        afterPixels: IntArray, owned: MutableList<Uri>
    ) {
        history("Undo")
        waitFor("Undo restored the previous document") { work.document.value == before.document }
        assertEquals(before.session.history.undo, snapshot(work).session.history.undo)
        assertEquals(after.document, snapshot(work).session.history.redo.single().document)
        assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
        assertArrayEquals(beforePixels, exportPng(work, owned, chooseFormat = false))
        history("Redo")
        waitFor("Redo restored the revised document") { work.document.value == after.document }
        assertEquals(after.session.history, snapshot(work).session.history)
        assertEquals(after.session.sourceRevision, snapshot(work).session.sourceRevision)
        assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = false))
    }

    private fun saveNamed(work: Work, expected: ProDocument) {
        assertTrue(work.name.length <= 28)
        val needsName = snapshot(work).session.saveTarget.savedRef == null
        option("Save project")
        if (needsName) {
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        waitText("Editable Pro project saved")
        waitFor("named Save retained " + work.name) {
            ProStore.loadNamed(work.context, work.name)?.content?.document == expected
        }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        assertEquals(saved.project, snapshot(work).session.saveTarget.savedRef)
        val wire = ProStore.encode(saved.content.document)
        assertEquals(expected, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
    }

    private fun openNamed(work: Work, expected: ProDocument) {
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        assertEquals(expected, saved.content.document)
        option("Open project…")
        tapText(work.name, scroll = true)
        waitFor("named Open adopted " + work.name) {
            work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
    }

    private fun coldOpen(work: Work, expected: ProDocument) {
        val previousOwner = snapshot(work).session.ownerId
        rule.runOnIdle { work.mounted.value = false }
        rule.waitForIdle()
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
            work.mounted.value = true
        }
        waitText("Open a photo or create a canvas from Options.")
        val freshOwner = snapshot(work).session.ownerId
        assertNotEquals(previousOwner, freshOwner)
        openNamed(work, expected)
        assertEquals(freshOwner, snapshot(work).session.ownerId)
    }

    private fun openHeal() {
        rule.openProTool("Repair")
        tag("pro-sampled-heal")
    }

    private fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
        .performTouchInput { click(center) }

    private fun awaitReady(id: String) {
        waitFor("enabled control " + id) {
            rule.onAllNodesWithTag(id).fetchSemanticsNodes().any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
    }

    private fun tapCanvas(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x / EDGE - .5f) * edge, (y / EDGE - .5f) * edge))
        }
    }

    private fun pickDonor(x: Float, y: Float) {
        tapCanvas(x, y)
        waitText("Drag on the photo to heal with this texture donor.")
    }

    private fun drawNativeStroke(x0: Float, y0: Float, x1: Float, y1: Float) =
        drawStroke(x0 / EDGE, y0 / EDGE, x1 / EDGE, y1 / EDGE)

    private fun awaitPixel(x: Float, y: Float, expected: Int) {
        var observed: Int? = null
        waitFor("native pixel at " + x + "," + y + " equals gray " + expected,
            details = { "lastPixel=" + observed?.let { Integer.toHexString(it) } }) {
            val pixel = canvasPixel(x / EDGE, y / EDGE)
            observed = pixel
            Color.alpha(pixel) == 255 && listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
                .all { it in (expected - 1)..(expected + 1) }
        }
    }

    private fun assertGray(expected: Int, actual: Int) {
        assertEquals(255, Color.alpha(actual))
        for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
            assertEquals(expected.toDouble(), channel.toDouble(), 1.0)
        }
    }

    private fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * EDGE + x]

    private fun originalPixels() = IntArray(EDGE * EDGE) { index ->
        val x = index % EDGE
        val y = index / EDGE
        gray(when {
            x >= EDGE / 2 -> TARGET
            y < EDGE / 2 -> if (x in 14..16) 160 else 60
            else -> if (x in 14..16) 60 else 160
        })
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

    private fun drawStroke(x0: Float, y0: Float, x1: Float, y1: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((x0 - .5f) * edge, (y0 - .5f) * edge),
                center + Offset((x1 - .5f) * edge, (y1 - .5f) * edge), durationMillis = 350)
        }
    }

    private fun waitForEditableCanvas() = waitFor("editable canvas exposed") {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        waitFor("text present: " + label) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray {
        val output = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
        rule.runOnIdle { work.output = output }
        option("Export image…")
        if (chooseFormat) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        var observedBytes = -1
        var observedJournal = "not checked"
        waitFor("PNG ended and export journal cleared",
            details = { "outputBytes=" + observedBytes + "; journal=" + observedJournal }) {
            val png = bytes(output)
            observedBytes = png.size
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO).also {
                    observedJournal = if (it == null) "clear" else "present"
                } == null
        }
        waitText("Exported 64 × 64.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally {
            image.recycle()
        }
    }

    private fun waitFor(
        conditionName: String, details: () -> String = { "" }, condition: () -> Boolean
    ) {
        try {
            rule.waitUntil(15_000) { condition() }
            lastCompletedPhase = conditionName
        } catch (problem: Throwable) {
            // Keep the original failure and budget; diagnostics must not replace either.
            val detail = runCatching {
                val work = diagnosticWork
                val document = work?.document?.value
                val session = work?.session?.value
                val selected = session?.selectedLayer
                val layer = selected?.let { document?.layers?.getOrNull(it) }
                "owner=" + session?.ownerId + "; work=" + session?.saveTarget?.workId +
                    "; selected=" + selected + "; layer=" + layer?.layerId +
                    "; revision=" + session?.contentRevision + "; sourceRevision=" + session?.sourceRevision +
                    "; undo=" + session?.history?.undo?.size + "; redo=" + session?.history?.redo?.size +
                    "; healIds=" + layer?.authoredHeal?.recipe?.operations?.map { it.id } +
                    "; photoPickers=" + work?.pickedPhotos + "; outputPickers=" + work?.outputPickers +
                    "; " + details()
            }.getOrElse { "diagnostic unavailable: " + it.javaClass.simpleName }
            val message = "Unmet: " + conditionName + "; last completed: " + lastCompletedPhase + "; " + detail
            runCatching { Log.e("ProHealRevise", message) }
            problem.addSuppressed(AssertionError(message))
            throw problem
        }
    }

    private fun withWork(inputPixels: IntArray, test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-heal-revise-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val pixels = inputPixels
            val photo = pngPhoto("source", EDGE, EDGE, pixels).also { owned += it }
            val current = Work(context, photo, "Heal revise " + System.nanoTime().toString().takeLast(10))
            val picker = picker(current)
            fixture = current
            diagnosticWork = current
            lastCompletedPhase = "fixture setup"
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
            lastCompletedPhase = "fixture mounted"
            test(current, owned)
        } finally {
            fixture?.let { current ->
                rule.runOnIdle { current.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, current.name)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
            diagnosticWork = null
        }
    }

    private fun pngPhoto(role: String, width: Int, height: Int, pixels: IntArray): Uri = media(role) { out ->
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        } finally {
            bitmap.recycle()
        }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-heal-revise-$role-${System.nanoTime()}.png")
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
        const val TARGET = 176
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
        fun gray(level: Int) = Color.rgb(level, level, level)
    }
}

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
import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.NativeProContextTool
import com.greenezone.gzphotoeditor.editor.NativeProContextViewport
import com.greenezone.gzphotoeditor.editor.NativeProViewContext
import com.greenezone.gzphotoeditor.editor.NativeProViewTarget
import com.greenezone.gzphotoeditor.editor.ProCanvasSetup
import com.greenezone.gzphotoeditor.editor.ProHistory
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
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
import com.greenezone.gzphotoeditor.ui.ProSection
import com.greenezone.gzphotoeditor.ui.ProViewport
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.isCheckpointReadyFor
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProCloneRefreshUiTest {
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

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        fun checkedSession(): ProWorkspaceSession {
            assertTrue("The mounted session must own this exact revision", session.isCheckpointReadyFor(document))
            return session.copy(checkpointBinding = null)
        }
    }
    private data class Custody(
        val live: Snapshot, val named: NamedProject<ProStore.SavedProject>, val wire: ByteArray
    )

    @Test fun refreshesSavedCloneAfterDonorEditAndRecoversFromSourceRefusal() = withWork(IntArray(EDGE * EDGE) { index ->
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
            ProLayer(work.photo.toString(), name = "Clone target").withNewLayerId(), size)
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

        fun openTargetClone(scope: ProCloneSampling) {
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.onNodeWithTag("pro-layer-1").assertIsSelected()
            awaitLayerContext(work, 1)
            openClone()
            tag("pro-clone-sample-" + scope.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + scope.name.lowercase()).assertIsSelected()
        }
        openTargetClone(ProCloneSampling.CURRENT_AND_BELOW)
        pickDonor(15.5f, 16.5f)
        drawNativeStroke(44.5f, 44.5f, 54.5f, 44.5f)
        waitText("1 clone stroke")
        drawNativeStroke(44.5f, 54.5f, 54.5f, 54.5f)
        waitText("2 clone strokes")
        val captured = snapshot(work)
        val original = clones(captured.document, 1)
        val (first, later) = original.recipe.operations
        assertNotEquals(first.id, later.id)
        assertEquals(ProCloneSampling.CURRENT_AND_BELOW, first.sampling)
        assertEquals(ProCloneSampling.CURRENT_AND_BELOW, later.sampling)
        assertGray(95, first.donor.pixel(15, 16))
        assertGray(95, later.donor.pixel(15, 16))
        val firstFrozen = first.donor.copyPixels()
        val laterFrozen = later.donor.copyPixels()
        val capturedPixels = exportPng(work, owned, chooseFormat = true)
        assertPatch(first, inverted = true)
        assertPatch(later, inverted = true)
        saveNamed(work, captured.document)
        val savedBeforeEdit = custody(work)
        // Clone copies the saved inverted donor: 255 - 160 = 95; Visible would supply 90.
        assertGray(95, at(capturedPixels, 44, 44))
        assertGray(95, at(capturedPixels, 44, 54))
        assertGray(195, at(capturedPixels, 54, 44))
        assertGray(195, at(capturedPixels, 54, 54))
        assertGray(90, at(capturedPixels, 15, 16))

        rule.openProTool("Layers")
        tag("pro-group-" + groupId)
        rule.openProTool("Effects")
        tag("pro-effect-instance-" + invert.id)
        val beforeDonorEdit = snapshot(work)
        assertEquals(captured.document, beforeDonorEdit.document)
        tag("pro-group-effect-toggle")
        val disabled = group.copy(effectStack = ProEffectStack(effectStack.owner, listOf(invert.copy(enabled = false))))
        val changedDocument = captured.document.copy(layerTree = tree(disabled))
        waitFor("Group Invert disabled") { work.document.value == changedDocument }
        val changed = snapshot(work)
        assertEquals(captured.session.history.undo.size + 1, changed.session.history.undo.size)
        assertEquals(historyEntry(beforeDonorEdit), changed.session.history.undo.last())
        assertEquals(original, clones(changed.document, 1))
        assertArrayEquals(firstFrozen, clones(changed.document, 1).recipe.operations.first().donor.copyPixels())
        assertEquals(listOf(donor, upper), listOf(changed.document.layers.first(), changed.document.layers.last()))
        // Upper root covers the edited donor in output; committed Clone repairs remain frozen.
        assertArrayEquals(capturedPixels, exportPng(work, owned, chooseFormat = false))
        assertNamedKept(work, savedBeforeEdit)
        originals.forEach { (uri, originalBytes) -> assertArrayEquals(originalBytes, bytes(uri)) }
        saveNamed(work, changed.document)
        coldOpen(work, changed.document)
        assertEquals(original, clones(snapshot(work).document, 1))
        assertArrayEquals(firstFrozen, clones(snapshot(work).document, 1).recipe.operations.first().donor.copyPixels())
        val beforePixels = exportPng(work, owned, chooseFormat = true)
        assertArrayEquals(capturedPixels, beforePixels)
        openTargetClone(ProCloneSampling.VISIBLE)
        val custodyBefore = custody(work)
        val before = custodyBefore.live
        assertEquals(ProSection.RETOUCH, before.session.section)
        assertRetainedLayerContext(before, 1)

        fun choose() {
            tag("pro-clone-resample-row-" + first.id)
            waitText("Sample from · Current and below")
            waitText("Tap a replacement donor in the sampled stack.")
            // The saved scope renders 160 here, not the upper Visible root's 90.
            awaitPixel(15.5f, 16.5f, 160)
        }
        fun refresh() {
            tag("pro-clone-resample-refresh")
            waitText("Previewing the replacement donor.")
            awaitReady("pro-clone-resample-apply")
            // Refresh copies 160 from the saved Below scope; the upper Visible witness remains 90.
            awaitPixel(44.5f, 44.5f, 160)
            awaitPixel(44.5f, 54.5f, 95)
            assertKept(work, custodyBefore)
        }

        tag("pro-clone-resample-open")
        choose()
        // Only this explicit action recaptures the changed content at the saved mapping.
        refresh()
        compareStaged(work, before, 44.5f, before = 95, after = 160)
        val staleApply = requireNotNull(rule.onNodeWithTag("pro-clone-resample-apply")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-clone-resample-back")
        assertKept(work, custodyBefore)
        rule.openProTool("Layers")
        tag("pro-layer-2")
        val otherOwner = snapshot(work)
        rule.runOnIdle { staleApply() }
        rule.waitForIdle()
        assertUnchanged(work, otherOwner)
        assertNamedKept(work, custodyBefore)
        assertEquals(before.document, otherOwner.document)
        assertEquals(2, otherOwner.session.selectedLayer)

        openTargetClone(ProCloneSampling.VISIBLE)
        tag("pro-clone-resample-open")
        choose()
        refresh()
        try {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use {
                it.write(originals.getValue(donorUri) + byteArrayOf(7))
            }
            tag("pro-clone-resample-apply")
            waitText("Could not verify the sampled photo stack. The existing donor was kept.")
            assertKept(work, custodyBefore)
            assertEquals(changed.document, requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document)
        } finally {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originals.getValue(donorUri)) }
        }
        awaitReady("pro-clone-resample-apply")
        tag("pro-clone-resample-apply")
        waitText("Replacement donor applied.")
        val revised = awaitRevision(work, before, 1, first)
        val updated = clones(revised.document, 1)
        assertRevision(original, updated, first, later, laterFrozen,
            expectedRevision = before.session.contentRevision)
        assertEquals(before.document.copy(layers = listOf(donor, target.copy(authoredClone = updated), upper)),
            revised.document)
        assertGray(160, updated.recipe.operations.first().donor.pixel(15, 16))
        assertPatch(updated.recipe.operations.first(), inverted = false)
        assertPatch(updated.recipe.operations.last(), inverted = true)
        assertNamedKept(work, custodyBefore)
        val afterPixels = exportPng(work, owned, chooseFormat = false)
        assertGray(160, at(afterPixels, 44, 44))
        assertGray(95, at(afterPixels, 44, 54))
        assertGray(60, at(afterPixels, 54, 44))
        assertGray(195, at(afterPixels, 54, 54))
        assertGray(90, at(afterPixels, 15, 16))
        assertOnlyFirstChanged(beforePixels, afterPixels, first)
        undoRedo(work, before, revised, beforePixels, afterPixels, owned)
        saveNamed(work, revised.document)
        coldOpen(work, revised.document)
        assertEquals(updated, clones(snapshot(work).document, 1))
        assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = true))
        originals.forEach { (uri, originalBytes) -> assertArrayEquals(originalBytes, bytes(uri)) }

        openTargetClone(ProCloneSampling.VISIBLE)
        tag("pro-clone-resample-open")
        tag("pro-clone-resample-row-" + first.id)
        waitText("Sample from · Current and below")
        waitText("Tap a replacement donor in the sampled stack.")
        val beforeNoOp = custody(work)
        tag("pro-clone-resample-refresh")
        waitText("The saved donor is unchanged. The existing repair was kept.")
        assertKept(work, beforeNoOp)
        rule.onNodeWithTag("pro-clone-resample-apply").assertDoesNotExist()
        assertEquals(updated, clones(snapshot(work).document, 1))
        originals.forEach { (uri, originalBytes) -> assertArrayEquals(originalBytes, bytes(uri)) }
    }

    private fun custody(work: Work) = Custody(snapshot(work),
        requireNotNull(ProStore.loadNamed(work.context, work.name)), namedFile(work).readBytes())

    private fun assertKept(work: Work, expected: Custody) {
        assertEquals(expected.live, snapshot(work))
        assertNamedKept(work, expected)
    }

    private fun assertNamedKept(work: Work, expected: Custody) {
        assertEquals(expected.named, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(expected.wire, namedFile(work).readBytes())
    }

    private fun namedFile(work: Work) = File(work.context.filesDir, "gz_pro_projects/" +
        Base64.getUrlEncoder().withoutPadding().encodeToString(work.name.toByteArray(Charsets.UTF_8)) + ".gzpro")

    private fun clones(document: ProDocument, index: Int) = requireNotNull(document.layers[index].authoredClone)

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
                current.settledContext == expected && current.settledContextDocument === selected.document
        }
        assertRetainedLayerContext(snapshot(work), index)
    }

    private fun historyEntry(snapshot: Snapshot) = ProHistoryEntry(
        snapshot.document, snapshot.session.resetDocument, snapshot.session.selectedLayer, snapshot.session.saveTarget
    )

    private fun assertRevision(
        original: ProAuthoredClone, updated: ProAuthoredClone, first: ProCloneOperation,
        later: ProCloneOperation, laterPixels: IntArray, expectedRevision: Long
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
        assertEquals(first.stroke, revised.stroke)
        assertEquals(first.donor.ref.region, revised.donor.ref.region)
        assertNotEquals(first.donor.ref.sha256, revised.donor.ref.sha256)
        // Revision counters belong to the mounted owner, not the previously saved session.
        assertEquals(expectedRevision, revised.donor.ref.contentRevision)
        assertEquals(later, updated.recipe.operations.last())
        assertArrayEquals(laterPixels, updated.recipe.operations.last().donor.copyPixels())
    }

    private fun awaitRevision(work: Work, before: Snapshot, index: Int, first: ProCloneOperation): Snapshot {
        val expectedEntry = historyEntry(before)
        val expectedHistory = ProHistory(undo = before.session.history.undo + expectedEntry)
        waitFor("selected Clone " + first.id + " committed with one history entry") {
            val operation = work.document.value.layers[index].authoredClone?.recipe?.operations?.firstOrNull()
            operation != null && operation.id == first.id && operation.donor.ref.sha256 != first.donor.ref.sha256 &&
                work.session.value.history.undo.size == before.session.history.undo.size + 1 &&
                work.session.value.isCheckpointReadyFor(work.document.value)
        }
        return snapshot(work).also {
            assertEquals(before.session.history.undo, it.session.history.undo.dropLast(1))
            assertEquals(expectedEntry, it.session.history.undo.last())
            assertTrue(it.session.history.redo.isEmpty())
            assertEquals(expectedHistory, it.session.history)
            // RETOUCH cannot capture a settled view. The pre-edit Layers context is
            // invalid after this document revision, so its document pair must also clear.
            assertNull(it.session.settledContext)
            assertNull(it.session.settledContextDocument)
            assertEquals(before.session.copy(checkpointBinding = null, history = expectedHistory,
                contentRevision = before.session.contentRevision + 1L,
                settledContext = null, settledContextDocument = null), it.checkedSession())
            assertEquals(before.session.contentRevision, clones(it.document, index).recipe.operations.first().donor.ref.contentRevision)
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
        waitText("Previewing the replacement donor.")
        awaitReady("pro-clone-resample-apply")
        awaitPixel(44.5f, y, after)
        assertUnchanged(work, original)
    }

    private fun assertPatch(operation: ProCloneOperation, inverted: Boolean) {
        val region = operation.donor.ref.region
        assertTrue(region.top >= 0 && region.top + region.height <= EDGE / 2)
        val expected = IntArray(region.pixelCount) { index ->
            val raw = if (region.left + index % region.width in 14..16) 160 else 60
            gray(if (inverted) 255 - raw else raw)
        }
        assertArrayEquals(expected, operation.donor.copyPixels())
    }

    private fun assertOnlyFirstChanged(before: IntArray, after: IntArray, operation: ProCloneOperation) {
        assertTrue(before.indices.any { before[it] != after[it] })
        val points = operation.stroke.destination.points
        val radius = operation.stroke.destination.radius.toDouble() * EDGE
        for (index in before.indices) {
            val x = index % EDGE + .5
            val y = index / EDGE + .5
            fun distanceSquared(ax: Double, ay: Double, bx: Double, by: Double): Double {
                val dx = bx - ax
                val dy = by - ay
                val length = dx * dx + dy * dy
                val t = if (length == 0.0) 0.0 else
                    (((x - ax) * dx + (y - ay) * dy) / length).coerceIn(0.0, 1.0)
                val ex = x - (ax + t * dx)
                val ey = y - (ay + t * dy)
                return ex * ex + ey * ey
            }
            val outside = if (points.size == 1) {
                val point = points.single()
                distanceSquared(point.x.toDouble() * EDGE, point.y.toDouble() * EDGE,
                    point.x.toDouble() * EDGE, point.y.toDouble() * EDGE) > radius * radius
            } else points.zipWithNext().all { (a, b) ->
                distanceSquared(a.x.toDouble() * EDGE, a.y.toDouble() * EDGE,
                    b.x.toDouble() * EDGE, b.y.toDouble() * EDGE) > radius * radius
            }
            if (outside) assertEquals("Outside selected Clone support at " + (index % EDGE) + "," + (index / EDGE),
                before[index], after[index])
        }
    }

    private fun undoRedo(
        work: Work, before: Snapshot, after: Snapshot, beforePixels: IntArray,
        afterPixels: IntArray, owned: MutableList<Uri>
    ) {
        val expectedRedoEntry = historyEntry(after)
        val expectedUndoHistory = ProHistory(before.session.history.undo, listOf(expectedRedoEntry))
        history("Undo")
        waitFor("Undo restored the previous document with its complete session") {
            work.document.value == before.document && work.session.value.isCheckpointReadyFor(work.document.value)
        }
        val undone = snapshot(work)
        assertEquals(before.session.history.undo, undone.session.history.undo)
        assertEquals(expectedRedoEntry, undone.session.history.redo.single())
        assertEquals(expectedUndoHistory, undone.session.history)
        assertNull(undone.session.settledContext)
        assertNull(undone.session.settledContextDocument)
        assertEquals(before.session.copy(checkpointBinding = null, history = expectedUndoHistory,
            contentRevision = after.session.contentRevision + 1L,
            settledContext = null, settledContextDocument = null), undone.checkedSession())
        assertArrayEquals(beforePixels, exportPng(work, owned, chooseFormat = false))
        history("Redo")
        waitFor("Redo restored the revised document with its complete session") {
            work.document.value == after.document && work.session.value.isCheckpointReadyFor(work.document.value)
        }
        val redone = snapshot(work)
        val expectedRedoHistory = ProHistory(undo = before.session.history.undo + historyEntry(before))
        assertEquals(expectedRedoHistory, redone.session.history)
        assertEquals(after.session.history, redone.session.history)
        assertNull(redone.session.settledContext)
        assertNull(redone.session.settledContextDocument)
        assertEquals(after.session.copy(checkpointBinding = null, contentRevision = after.session.contentRevision + 2L), redone.checkedSession())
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
        assertEquals(snapshot(work).session.resetDocument, saved.content.resetDocument)
        val wire = ProStore.encode(saved.content.document)
        assertEquals(expected, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
    }

    private fun openNamed(work: Work, expected: ProDocument) {
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.name, saved.project.name)
        assertEquals(expected, saved.content.document)
        option("Open project…")
        waitFor("named project row loaded: " + work.name) {
            rule.onAllNodesWithText(work.name, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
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

    private fun openClone() {
        rule.openProTool("Repair")
        tag("pro-continuous-clone")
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
        waitText("Drag on the photo to clone. Each stroke uses this donor.")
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
                    "; cloneIds=" + layer?.authoredClone?.recipe?.operations?.map { it.id } +
                    "; photoPickers=" + work?.pickedPhotos + "; outputPickers=" + work?.outputPickers +
                    "; " + details()
            }.getOrElse { "diagnostic unavailable: " + it.javaClass.simpleName }
            val message = "Unmet: " + conditionName + "; last completed: " + lastCompletedPhase + "; " + detail
            runCatching { Log.e("ProCloneRefresh", message) }
            problem.addSuppressed(AssertionError(message))
            throw problem
        }
    }

    private fun withWork(inputPixels: IntArray, test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-clone-refresh-").toFile()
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
            val current = Work(context, photo, "Clone refresh " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-clone-refresh-$role-${System.nanoTime()}.png")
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

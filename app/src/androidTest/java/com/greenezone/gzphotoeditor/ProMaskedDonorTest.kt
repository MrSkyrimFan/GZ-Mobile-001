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
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProAuthoredClone
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCloneSampling
import com.greenezone.gzphotoeditor.editor.ProCloneStackSample
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProEffectBrightnessRange
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectRangeChannel
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProGroupStrokeColor
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProMaskedDonorTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photos: File, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var pngChosen = false
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession)

    @Test fun maskedGroupDonorIsFrozenUntilResampleAndReopens() = withWork { work ->
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE / 2, EDGE)
        val targetUri = photo(work, size) { Color.RED }
        val lowerUri = photo(work, half) { Color.CYAN }
        val upperUri = photo(work, half) { if (it < EDGE / 2) Color.BLUE else Color.TRANSPARENT }
        val originals = listOf(targetUri, lowerUri, upperUri).associateWith(::bytes)
        fun layer(uri: Uri, name: String, photoSize: ProPixelSize, x: Float) =
            ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x).withNewLayerId(), photoSize)
        val target = layer(targetUri, "Clone target", size, .5f)
        val lower = layer(lowerUri, "Lower donor", half, .25f)
        val upper = layer(upperUri, "Upper donor", half, .25f)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val groupId = UUID.randomUUID().toString()
        val mask = ProGroupMask(UUID.randomUUID().toString(), groupId, size,
            selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, 0.0, 1.0, .5)))))
        val group = ProLayerNode.Group(groupId, "Masked donor", listOf(node(lower), node(upper)),
            opacity = .4f, mask = mask)
        fun tree(current: ProLayerNode.Group) = ProLayerTree(listOf(node(target), current))
        val baseline = ProDocument(listOf(target, lower, upper), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = tree(group))
        assertTrue(ProMath.valid(baseline))

        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, ProCloneSampling.VISIBLE))
            .verify(work.context) {}
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }

        // Both repair kinds admit an independent donor mask, while target-ancestor masks stay refused.
        assertNotNull(ProCloneStackSample.prepare(baseline, target, ProCloneSampling.VISIBLE, healing = true))
        val inside = baseline.copy(layers = listOf(target),
            layerTree = ProLayerTree(listOf(group.copy(children = listOf(node(target))))))
        val effect = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId),
            listOf(ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)))
        val ancestorEffect = inside.copy(layerTree = ProLayerTree(listOf(
            group.copy(children = listOf(node(target)), mask = null, effectStack = effect))))
        val spatial = listOf(
            ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, groupInsetBevel = true),
            ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, amount = 0f, groupShadow = true),
            ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, amount = 0f,
                groupOuterStroke = ProGroupStrokeColor.BLACK))
        for (healing in listOf(false, true)) {
            assertNotNull(ProCloneStackSample.prepare(baseline.copy(layerTree = tree(group.copy(effectStack = effect))),
                target, ProCloneSampling.VISIBLE, healing))
            assertNull(ProCloneStackSample.prepare(inside, target, ProCloneSampling.VISIBLE, healing))
            assertNull(ProCloneStackSample.prepare(ancestorEffect, target, ProCloneSampling.VISIBLE, healing))
            for (unsupported in listOf(group.copy(compositing = ProGroupCompositing.PASS_THROUGH),
                    group.copy(children = listOf(node(lower), node(upper).copy(clippingBase = lower.layerId))))) {
                assertNull(ProCloneStackSample.prepare(baseline.copy(layerTree = tree(unsupported)),
                    target, ProCloneSampling.VISIBLE, healing))
            }
            for (instance in spatial) for (denied in listOf(instance, instance.copy(enabled = false),
                    instance.copy(strength = 0))) {
                val mixed = ProEffectStack(effect.owner, effect.effects + denied)
                assertNull(ProCloneStackSample.prepare(baseline.copy(layerTree = tree(group.copy(effectStack = mixed))),
                    target, ProCloneSampling.VISIBLE, healing))
            }
        }
        // Three individually legal 4096-point masks exceed the existing shared 8192-point cap.
        val dense = ProMaskCoverage(List(8) {
            ProMaskStroke(List(512) { ProMaskPoint(.25f, .25f) }, .05f, 255)
        })
        fun budgetDocument(count: Int): ProDocument {
            // A new layer also needs its own native placement identity.
            val donors = List(count) { layer(lowerUri, "Budget photo", half, .25f) }
            val groups = donors.map { donor ->
                val id = UUID.randomUUID().toString()
                ProLayerNode.Group(id, "Budget donor", listOf(node(donor)),
                    mask = ProGroupMask(UUID.randomUUID().toString(), id, size, coverage = dense))
            }
            return baseline.copy(layers = listOf(target) + donors,
                layerTree = ProLayerTree(listOf(node(target)) + groups))
        }
        val atLimit = budgetDocument(2)
        assertTrue(ProMath.valid(atLimit))
        val overLimit = budgetDocument(3)
        assertFalse(ProMath.valid(overLimit))
        for (healing in listOf(false, true)) {
            assertNotNull(ProCloneStackSample.prepare(atLimit, target, ProCloneSampling.VISIBLE, healing))
            assertNull(ProCloneStackSample.prepare(overLimit, target, ProCloneSampling.VISIBLE, healing))
        }

        // Composition and point-effect masks consume the same existing paint budget.
        fun mixedBudgetDocument(effectMasks: Int): ProDocument {
            val records = List(effectMasks) {
                val filterMask = ProGroupMask(UUID.randomUUID().toString(), groupId, size, coverage = dense)
                ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT,
                    maskId = filterMask.id, groupMask = filterMask)
            }
            val mixed = group.copy(mask = mask.copy(selection = null, coverage = dense),
                effectStack = ProEffectStack(effect.owner, records))
            return baseline.copy(layerTree = tree(mixed))
        }
        val mixedAtLimit = mixedBudgetDocument(1)
        val mixedOverLimit = mixedBudgetDocument(2)
        assertTrue(ProMath.valid(mixedAtLimit))
        assertFalse(ProMath.valid(mixedOverLimit))
        for (healing in listOf(false, true)) {
            assertNotNull(ProCloneStackSample.prepare(mixedAtLimit, target, ProCloneSampling.VISIBLE, healing))
            assertNull(ProCloneStackSample.prepare(mixedOverLimit, target, ProCloneSampling.VISIBLE, healing))
        }

        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        val initialPixels = exportPng(work)
        assertComposition(initialPixels, inverted = false, skipRepair = false)

        fun openTargetClone() {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-0")
            rule.openProTool("Repair")
            tag("pro-continuous-clone")
        }
        fun operation() = requireNotNull(work.document.value.layers.first().authoredClone).recipe.operations.single()
        fun assertOwned(document: ProDocument, expectedTree: ProLayerTree) {
            assertEquals(expectedTree, document.layerTree)
            assertEquals(baseline.layers.drop(1), document.layers.drop(1))
            assertEquals(target, document.layers.first().copy(authoredClone = null))
        }

        openTargetClone()
        tag("pro-clone-sample-visible")
        rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
        tag("pro-clone-donor-fixed")
        val before = snapshot(work)
        tapCanvas(16.5f, 16.5f)
        waitText("Drag on the photo to clone. Each stroke uses this donor.")
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((42.5f / EDGE - .5f) * edge, (20.5f / EDGE - .5f) * edge),
                center + Offset((52.5f / EDGE - .5f) * edge, (20.5f / EDGE - .5f) * edge), durationMillis = 350)
        }
        waitText("1 clone stroke")
        val captured = snapshot(work)
        val firstRepair = operation()
        assertEquals(ProCloneSampling.VISIBLE, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(ProAuthoredClone.basisFor(target), firstRepair.donor.ref.target)
        assertEquals(before.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(firstRepair.donor.copyPixels().all { isMix(it, green = 0) })
        assertOwned(captured.document, requireNotNull(baseline.layerTree))
        assertEquals(before.session.history.undo.size + 1, captured.session.history.undo.size)
        assertEquals(before.document, captured.session.history.undo.last().document)
        val capturedPixels = exportPng(work)
        assertComposition(capturedPixels, inverted = false, skipRepair = true)
        assertTrue(isMix(capturedPixels[20 * EDGE + 49], green = 0))
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { repairSupport(it % EDGE, it / EDGE) })
        saveNamed(work, captured.document)
        reopenSaved(work)
        assertEquals(firstRepair, operation())
        assertArrayEquals(capturedPixels, exportPng(work))

        // A real composition-mask edit changes the live donor, not the repair's stored pixels.
        waitForEditableCanvas()
        rule.openProTool("Layers")
        tag("pro-group-$groupId")
        rule.openProTool("Mask")
        val beforeMask = snapshot(work)
        tag("pro-group-mask-invert")
        val invertedTree = tree(group.copy(mask = mask.copy(inverted = true)))
        rule.waitUntil(15_000) { work.document.value.layerTree == invertedTree }
        val inverted = snapshot(work)
        assertEquals(beforeMask.document.copy(layerTree = invertedTree), inverted.document)
        assertEquals(beforeMask.session.history.undo.size + 1, inverted.session.history.undo.size)
        assertEquals(beforeMask.document, inverted.session.history.undo.last().document)
        assertEquals(firstRepair, operation())
        assertFalse(armed.ownsGraph(inverted.document, inverted.document.layers.first()))
        assertOwned(inverted.document, invertedTree)
        val invertedPixels = exportPng(work)
        assertComposition(invertedPixels, inverted = true, skipRepair = true)
        assertTrue(isMix(invertedPixels[20 * EDGE + 49], green = 0))
        for (y in 0 until EDGE) for (x in 34 until EDGE) {
            assertEquals("Mask edit changed the stored clone at $x,$y",
                capturedPixels[y * EDGE + x], invertedPixels[y * EDGE + x])
        }

        // Existing resample intentionally needs a different donor point. This point is now red.
        openTargetClone()
        val beforeResample = snapshot(work)
        tag("pro-clone-resample-open")
        tag("pro-clone-resample-row-${firstRepair.id}")
        waitText("Sample from · Visible")
        waitText("Tap a replacement donor in the sampled stack.")
        tapCanvas(18.5f, 16.5f)
        waitText("Previewing the replacement donor.")
        assertEquals(beforeResample.document, snapshot(work).document)
        assertEquals(beforeResample.session.history, snapshot(work).session.history)
        tag("pro-clone-resample-apply")
        waitText("Replacement donor applied.")
        val revised = snapshot(work)
        val revisedRepair = operation()
        assertEquals(firstRepair.id, revisedRepair.id)
        assertEquals(firstRepair.sampling, revisedRepair.sampling)
        assertEquals(firstRepair.stroke.destination, revisedRepair.stroke.destination)
        assertEquals(firstRepair.donor.ref.target, revisedRepair.donor.ref.target)
        assertEquals(beforeResample.session.contentRevision, revisedRepair.donor.ref.contentRevision)
        assertNotEquals(firstRepair.donor.ref.sha256, revisedRepair.donor.ref.sha256)
        assertTrue(revisedRepair.donor.copyPixels().all { it == Color.RED })
        assertOwned(revised.document, invertedTree)
        assertEquals(beforeResample.session.history.undo.size + 1, revised.session.history.undo.size)
        assertEquals(beforeResample.document, revised.session.history.undo.last().document)
        val revisedPixels = exportPng(work)
        assertComposition(revisedPixels, inverted = true, skipRepair = false)
        assertEquals(Color.RED, revisedPixels[20 * EDGE + 49])
        assertTrue(revisedPixels.indices.filter { revisedPixels[it] != invertedPixels[it] }
            .all { repairSupport(it % EDGE, it / EDGE) })

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == beforeResample.document }
        assertEquals(firstRepair, operation())
        assertArrayEquals(invertedPixels, exportPng(work))
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == revised.document }
        assertEquals(revisedRepair, operation())
        saveNamed(work, revised.document)
        reopenSaved(work)
        assertOwned(work.document.value, invertedTree)
        assertEquals(revisedRepair, operation())
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, expected) -> assertArrayEquals(expected, bytes(uri)) }
    }

    @Test fun pointGroupCloneFreezesMaskedRangeOrderUntilResampleAndReopens() = withWork { work ->
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE / 2, EDGE)
        val targetColor = Color.rgb(176, 176, 176)
        val targetUri = photo(work, size) { targetColor }
        val donorUri = photo(work, half) { row -> if (row < EDGE / 2) Color.rgb(128, 128, 128) else Color.WHITE }
        val originals = listOf(targetUri, donorUri).associateWith(::bytes)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Clone target").withNewLayerId(), size)
        val donor = ProImageGeometry.recordImport(
            ProLayer(donorUri.toString(), name = "Filtered donor", x = .25f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val groupId = UUID.randomUUID().toString()
        val effectMask = ProGroupMask(UUID.randomUUID().toString(), groupId, size,
            selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, 0.0, .25, 1.0)))))
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT,
            maskId = effectMask.id, groupMask = effectMask,
            brightnessRange = ProEffectBrightnessRange(0, 200, channel = ProEffectRangeChannel.RED))
        val threshold = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.THRESHOLD, amount = .65f)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(invert, threshold))
        val group = ProLayerNode.Group(groupId, "Point donor", listOf(node(donor)), effectStack = stack)
        fun tree(current: ProLayerNode.Group) = ProLayerTree(listOf(node(target), current))
        val baseline = ProDocument(listOf(target, donor), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = tree(group))
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, ProCloneSampling.VISIBLE))
            .verify(work.context) {}
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val payload = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(payload.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") {
                "%02x".format(it)
            }, identity.sha256)
        }

        fun record() = requireNotNull(work.document.value.layers.first().authoredClone)
        fun ownedDocument(document: ProDocument, expectedTree: ProLayerTree): Boolean =
            document.layers.size == 2 && document.layerTree == expectedTree &&
                document.layers.last() == donor && document.layers.first().copy(authoredClone = null) == target &&
                document.layers.first().authoredClone?.recipe?.operations?.size == 1
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            rule.waitUntil(15_000) {
                val retained = work.session.value
                owns(work.document.value) &&
                    retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision
            }
            return snapshot(work).also { after ->
                assertTrue(owns(after.document))
                assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
                assertEquals(before.document, after.session.history.undo.last().document)
                assertEquals(before.session.history.undo, after.session.history.undo.dropLast(1))
                assertTrue(after.session.history.redo.isEmpty())
                assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
                assertEquals(before.session.sourceRevision, after.session.sourceRevision)
            }
        }
        fun openClone() {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-0")
            rule.openProTool("Repair")
            tag("pro-continuous-clone")
        }
        fun inRepair(x: Int, y: Int) = x in 45..51 && y in 9..27
        fun assertField(pixels: IntArray, reversed: Boolean, skipRepair: Boolean) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                // Declare mask/source edge bands independently of the renderer.
                if (x in 14..17 || x in 30..33 || y in 30..33 || skipRepair && inRepair(x, y)) continue
                val expected = when {
                    x >= 34 -> targetColor
                    y > 33 -> Color.WHITE // Red 255 is excluded from the Invert range in either order.
                    reversed && x < 14 -> Color.WHITE
                    else -> Color.BLACK
                }
                assertEquals("Point stack at $x,$y reversed=$reversed", expected, pixels[y * EDGE + x])
            }
        }

        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, baseline))
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == baseline }
        val initialPixels = exportPng(work)
        // At cutoff round(.65 * 255) = 166, both 128 and inverted 127 become black.
        // White is excluded by the red range and remains white.
        assertField(initialPixels, reversed = false, skipRepair = false)
        openClone()
        tag("pro-clone-sample-visible")
        rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
        tag("pro-clone-donor-fixed")
        tapCanvas(8.5f, 16.5f)
        waitText("Drag on the photo to clone. Each stroke uses this donor.")
        val beforeFirst = snapshot(work)
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((48.5f / EDGE - .5f) * edge, (12.5f / EDGE - .5f) * edge),
                center + Offset((48.5f / EDGE - .5f) * edge, (23.5f / EDGE - .5f) * edge), durationMillis = 350)
        }
        waitText("1 clone stroke")
        val captured = awaitCommit(beforeFirst) { ownedDocument(it, tree(group)) }
        val firstRecord = record()
        val firstRepair = firstRecord.recipe.operations.single()
        val frozenPixels = firstRepair.donor.copyPixels()
        assertEquals(armed.targetSource, firstRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
        assertEquals(ProCloneSampling.VISIBLE, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(frozenPixels.all { it == Color.BLACK })
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers.first()))
        val capturedPixels = exportPng(work)
        assertField(capturedPixels, reversed = false, skipRepair = true)
        assertEquals(Color.BLACK, capturedPixels[18 * EDGE + 48])
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { inRepair(it % EDGE, it / EDGE) })
        saveNamed(work, captured.document)
        reopenSaved(work)
        assertEquals(firstRecord, record())
        assertArrayEquals(capturedPixels, exportPng(work))

        // Move the selected Invert below Threshold using the actual ordered-effects control.
        waitForEditableCanvas()
        rule.openProTool("Layers")
        tag("pro-group-$groupId")
        rule.openProTool("Effects")
        tag("pro-effect-instance-" + invert.id)
        val beforeOrder = snapshot(work)
        tag("pro-effects-move-down")
        val reversedStack = ProEffectStack(stack.owner, listOf(threshold, invert))
        val reversedTree = tree(group.copy(effectStack = reversedStack))
        val reordered = awaitCommit(beforeOrder) { it == beforeOrder.document.copy(layerTree = reversedTree) }
        assertFalse(armed.ownsGraph(reordered.document, reordered.document.layers.first()))
        assertEquals(firstRecord, record())
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
        val reorderedPixels = exportPng(work)
        // Threshold now supplies black to Invert's 0..200 range: only its own mask becomes white.
        assertField(reorderedPixels, reversed = true, skipRepair = true)
        assertEquals(Color.WHITE, reorderedPixels[16 * EDGE + 8])
        assertEquals(Color.BLACK, reorderedPixels[16 * EDGE + 24])
        assertEquals(Color.WHITE, reorderedPixels[48 * EDGE + 8])
        for (y in 0 until EDGE) for (x in 34 until EDGE) {
            assertEquals("Reorder changed frozen Clone at $x,$y", capturedPixels[y * EDGE + x], reorderedPixels[y * EDGE + x])
        }
        assertEquals(Color.BLACK, reorderedPixels[18 * EDGE + 48])

        openClone()
        val beforeResample = snapshot(work)
        tag("pro-clone-resample-open")
        tag("pro-clone-resample-row-" + firstRepair.id)
        waitText("Sample from · Visible")
        waitText("Tap a replacement donor in the sampled stack.")
        tapCanvas(10.5f, 16.5f)
        waitText("Previewing the replacement donor.")
        assertEquals(beforeResample.document, snapshot(work).document)
        assertEquals(beforeResample.session.history, snapshot(work).session.history)
        tag("pro-clone-resample-apply")
        waitText("Replacement donor applied.")
        val revised = awaitCommit(beforeResample) {
            ownedDocument(it, reversedTree) &&
                it.layers.first().authoredClone?.recipe?.operations?.single()?.id == firstRepair.id &&
                it.layers.first().authoredClone?.recipe?.operations?.single()?.donor?.ref?.sha256 != firstRepair.donor.ref.sha256
        }
        val revisedRecord = record()
        val revisedRepair = revisedRecord.recipe.operations.single()
        assertEquals(firstRecord.source, revisedRecord.source)
        assertEquals(firstRecord.target, revisedRecord.target)
        assertEquals(firstRepair.id, revisedRepair.id)
        assertEquals(firstRepair.sampling, revisedRepair.sampling)
        assertEquals(firstRepair.stroke.destination, revisedRepair.stroke.destination)
        assertEquals(firstRepair.donor.ref.target, revisedRepair.donor.ref.target)
        assertEquals(beforeResample.session.contentRevision, revisedRepair.donor.ref.contentRevision)
        assertNotEquals(firstRepair.donor.ref.sha256, revisedRepair.donor.ref.sha256)
        assertTrue(revisedRepair.donor.copyPixels().all { it == Color.WHITE })
        val revisedPixels = exportPng(work)
        assertField(revisedPixels, reversed = true, skipRepair = true)
        assertEquals(Color.WHITE, revisedPixels[18 * EDGE + 48])
        assertTrue(revisedPixels.indices.filter { revisedPixels[it] != reorderedPixels[it] }
            .all { inRepair(it % EDGE, it / EDGE) })

        history("Undo")
        rule.waitUntil(15_000) {
            work.document.value == beforeResample.document &&
                work.session.value.history.undo == beforeResample.session.history.undo &&
                work.session.value.history.redo.size == 1 &&
                work.session.value.history.redo.single().document == revised.document &&
                work.session.value.contentRevision == revised.session.contentRevision + 1L
        }
        assertEquals(firstRecord, record())
        assertEquals(beforeResample.session.sourceRevision, snapshot(work).session.sourceRevision)
        assertArrayEquals(reorderedPixels, exportPng(work))
        history("Redo")
        rule.waitUntil(15_000) {
            work.document.value == revised.document && work.session.value.history == revised.session.history &&
                work.session.value.contentRevision == revised.session.contentRevision + 2L
        }
        assertEquals(revisedRecord, record())
        assertEquals(revised.session.sourceRevision, snapshot(work).session.sourceRevision)
        assertArrayEquals(revisedPixels, exportPng(work))
        saveNamed(work, revised.document)
        reopenSaved(work)
        assertEquals(revised.document, snapshot(work).document)
        assertEquals(revisedRecord, record())
        assertEquals(reversedTree, work.document.value.layerTree)
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }

    // The opaque red target contributes .6; blue/cyan in the isolated Group contributes .4.
    // Mask/rectangle edges are excluded by a declared two-pixel band, not by the production sampler.
    private fun assertComposition(pixels: IntArray, inverted: Boolean, skipRepair: Boolean) {
        for (y in 0 until EDGE) for (x in 0 until EDGE) {
            if (x in 30..33 || y in 30..33 || (skipRepair && repairSupport(x, y))) continue
            val mixed = x < 30 && (if (inverted) y > 33 else y < 30)
            val actual = pixels[y * EDGE + x]
            assertTrue("Unexpected composition at $x,$y inverted=$inverted",
                if (mixed) isMix(actual, if (inverted) 102 else 0) else actual == Color.RED)
        }
    }

    private fun isMix(argb: Int, green: Int) = Color.alpha(argb) == 255 &&
        Color.red(argb) in 152..154 && Color.blue(argb) in 101..103 &&
        Color.green(argb) in (green - 1)..(green + 1)

    private fun repairSupport(x: Int, y: Int) = x in 39..58 && y in 17..23
    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }
    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
    private fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
        .performTouchInput { click(center) }
    private fun history(label: String) = rule.onNodeWithContentDescription(label, substring = false)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    private fun waitForEditableCanvas() = rule.waitUntil(15_000) {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }
    private fun tapCanvas(x: Float, y: Float) = canvas.performTouchInput {
        val edge = minOf(width, height).toFloat()
        click(center + Offset((x / EDGE - .5f) * edge, (y / EDGE - .5f) * edge))
    }
    private fun tapText(label: String, scroll: Boolean = false) {
        val item = rule.onNodeWithText(label, substring = false)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }
    private fun waitText(label: String) = rule.waitUntil(15_000) {
        rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
    }
    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun saveNamed(work: Work, expected: ProDocument) {
        option("Save project")
        waitText("Editable Pro project saved")
        rule.waitUntil(15_000) { ProStore.loadNamed(work.context, work.name)?.content?.document == expected }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(work.session.value.saveTarget.savedRef, saved.project)
        val wire = ProStore.encode(saved.content.document)
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
    }

    private fun reopenSaved(work: Work) {
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
            work.pngChosen = false
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
    }

    private fun exportPng(work: Work): IntArray {
        val output = newUri(work)
        requireNotNull(resolver.openOutputStream(output, "wt")).use { it.write(byteArrayOf(31, 47, 59, 71)) }
        rule.runOnIdle { work.output = output }
        option("Export image…")
        if (!work.pngChosen) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            work.pngChosen = true
        }
        tapText("Save PNG")
        rule.waitUntil(15_000) {
            val payload = bytes(output)
            payload.size > PNG_END.size && payload.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Exported 64 × 64.", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally { image.recycle() }
    }

    private fun newUri(work: Work): Uri {
        val file = File.createTempFile("md-", ".png", work.photos)
        assertTrue(file.name.length <= 28)
        return FileProvider.getUriForFile(rule.activity, rule.activity.packageName + ".nativework", file)
    }

    private fun photo(work: Work, size: ProPixelSize, row: (Int) -> Int): Uri {
        val uri = newUri(work)
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(size.width * size.height) { row(it / size.width) }
            bitmap.setPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        return uri
    }

    private fun withWork(test: (Work) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "md-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val root = File(activity.filesDir, "collage-package-sources-v1")
        check(root.isDirectory || root.mkdirs())
        val photos = Files.createTempDirectory(root.toPath(), "md-").toFile()
        val work = Work(context, photos, "Masked donor " + System.nanoTime().toString().takeLast(6))
        try {
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.StartActivityForResult)
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(requireNotNull(work.output)))
                    }
                }
            }
            rule.setContent {
                if (work.mounted.value) key(work.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(document = work.document.value, onDocument = { work.document.value = it },
                                onBack = {}, onSwitch = {}, session = work.session.value, onSession = { work.session.value = it })
                        }
                    }
                }
            }
            test(work)
        } finally {
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            ProStore.delete(context, work.name)
            check(photos.deleteRecursively())
            check(folder.deleteRecursively())
        }
    }

    private companion object {
        const val EDGE = 64
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

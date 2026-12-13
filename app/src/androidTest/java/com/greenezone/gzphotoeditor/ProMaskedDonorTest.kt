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
import com.greenezone.gzphotoeditor.editor.BrushPoint
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProAuthoredClone
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCloneOperation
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
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProSelection
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionKind
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.ProToolMath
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

        // Both repair kinds admit masks and point effects on eligible donor Groups and target ancestors.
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
            for (scope in listOf(ProCloneSampling.CURRENT_AND_BELOW, ProCloneSampling.VISIBLE)) {
                assertNotNull(ProCloneStackSample.prepare(inside, target, scope, healing))
                val effectDonor = requireNotNull(ProCloneStackSample.prepare(ancestorEffect, target, scope, healing))
                    .verify(work.context) {}
                assertTrue(effectDonor.ownsGraph(ancestorEffect, target))
                val plainAncestor = ancestorEffect.copy(layerTree = ProLayerTree(listOf(
                    group.copy(children = listOf(node(target)), mask = null))))
                assertFalse(effectDonor.ownsGraph(plainAncestor, target))
                assertEquals(effect, (effectDonor.document.layerTree?.node(groupId) as? ProLayerNode.Group)?.effectStack)
            }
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
                val spatialAncestor = ancestorEffect.copy(layerTree = ProLayerTree(listOf(
                    group.copy(children = listOf(node(target)), mask = null, effectStack = mixed))))
                for (scope in listOf(ProCloneSampling.CURRENT_AND_BELOW, ProCloneSampling.VISIBLE)) {
                    assertNull(ProCloneStackSample.prepare(spatialAncestor, target, scope, healing))
                }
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

    @Test fun targetMaskCloneBelow() =
        verifyTargetMask(healing = false, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun targetMaskCloneVisible() =
        verifyTargetMask(healing = false, sampling = ProCloneSampling.VISIBLE)

    @Test fun targetMaskHealBelow() =
        verifyTargetMask(healing = true, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun targetMaskHealVisible() =
        verifyTargetMask(healing = true, sampling = ProCloneSampling.VISIBLE)

    private fun verifyTargetMask(healing: Boolean, sampling: ProCloneSampling) = withWork { work ->
        fun gray(value: Int) = Color.rgb(value, value, value)
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE, EDGE / 2)
        val lowerUri = photo(work, size) { if (it in 15..17) gray(200) else gray(100) }
        val targetUri = photo(work, size) { if (it < 32) Color.TRANSPARENT else gray(80) }
        val upperUri = photo(work, half) { if (it in 15..17) gray(115) else gray(140) }
        val originals = listOf(lowerUri, targetUri, upperUri).associateWith(::bytes)
        val lower = ProImageGeometry.recordImport(
            ProLayer(lowerUri.toString(), name = "Lower texture").withNewLayerId(), size)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Masked target").withNewLayerId(), size)
        val upper = ProImageGeometry.recordImport(
            ProLayer(upperUri.toString(), name = "Upper texture", y = .25f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val groupId = UUID.randomUUID().toString()
        val mask = ProGroupMask(UUID.randomUUID().toString(), groupId, size,
            selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, 0.0, .5, 1.0)))))
        val group = ProLayerNode.Group(groupId, "Target Group",
            listOf(node(lower), node(target), node(upper)), opacity = .4f, mask = mask)
        fun tree(current: ProLayerNode.Group) = ProLayerTree(listOf(current))
        val baseline = ProDocument(listOf(lower, target, upper), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree(group))
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, sampling, healing))
            .verify(work.context) {}
        val participants = if (sampling == ProCloneSampling.CURRENT_AND_BELOW) listOf(lower, target)
            else listOf(lower, target, upper)
        assertEquals(participants.map { it.layerId }, armed.document.layers.map { it.layerId })
        assertEquals(tree(group.copy(children = participants.map(::node))), armed.document.layerTree)
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }

        fun record(document: ProDocument = work.document.value): ProAuthoredClone =
            requireNotNull(if (healing) document.layers[1].authoredHeal else document.layers[1].authoredClone)
        fun ownedDocument(document: ProDocument, expectedTree: ProLayerTree, count: Int): Boolean {
            if (document.layers.size != 3 || document.layerTree != expectedTree ||
                document.layers[0] != lower || document.layers[2] != upper) return false
            val current = document.layers[1]
            return current.copy(authoredClone = null, authoredHeal = null) == target &&
                (if (healing) current.authoredClone == null else current.authoredHeal == null) &&
                (if (healing) current.authoredHeal else current.authoredClone)?.recipe?.operations?.size == count
        }
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            fun committed(document: ProDocument, retained: ProWorkspaceSession): Boolean =
                owns(document) && retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            rule.waitUntil(15_000) { committed(work.document.value, work.session.value) }
            return snapshot(work).also {
                assertTrue("One owned repair or mask commit", committed(it.document, it.session))
                assertEquals(target.layerId, it.document.layers[1].layerId)
            }
        }

        fun selectTarget() {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.onNodeWithTag("pro-layer-1").assertIsSelected()
            rule.waitUntil(15_000) {
                work.session.value.selectedLayer == 1 && work.document.value.layers[1].layerId == target.layerId
            }
        }
        fun openRepair() {
            selectTarget()
            rule.openProTool("Repair")
            tag(if (healing) "pro-sampled-heal" else "pro-continuous-clone")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsEnabled()
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-" + sampling.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + sampling.name.lowercase()).assertIsSelected()
            if (!healing) tag("pro-clone-donor-fixed")
        }
        fun arm() {
            tapCanvas(8.5f, 16.5f)
            waitText(if (healing) "Drag on the photo to heal with this texture donor."
                else "Drag on the photo to clone. Each stroke uses this donor.")
        }
        fun stroke(fromX: Float, toX: Float, y: Float) = canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge),
                center + Offset((toX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge), durationMillis = 350)
        }
        fun assertGray(expected: Int, actual: Int, label: String = "Gray pixel") {
            assertEquals(label, 255, Color.alpha(actual))
            for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                assertEquals(label, expected.toDouble(), channel.toDouble(), 1.0)
            }
        }
        fun firstSupport(x: Int, y: Int) = x in 23..41 && y in 45..51
        fun assertField(pixels: IntArray, inverted: Boolean, skipRepair: Boolean) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val actual = pixels[y * EDGE + x]
                assertEquals("Opaque artboard at $x,$y", 255, Color.alpha(actual))
                // Fixed two-pixel edge bands and brush support are declared independently.
                if (x in 30..33 || y in 30..33 || skipRepair && firstSupport(x, y)) continue
                val exposed = if (inverted) x > 33 else x < 30
                val expected = when {
                    !exposed -> 255
                    y < 30 -> if (y in 15..17) 199 else 209
                    else -> 185
                }
                assertGray(expected, actual, "Target Group at $x,$y inverted=$inverted")
            }
        }

        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, baseline))
        reopenSaved(work)
        waitForEditableCanvas()
        val initialPixels = exportPng(work)
        assertField(initialPixels, inverted = false, skipRepair = false)
        openRepair()
        for (label in listOf("Brush radius · 4.0%", "Hardness · 100%", "Strength · 100%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        arm()
        val beforeFirst = snapshot(work)
        assertEquals(1, beforeFirst.session.selectedLayer)
        stroke(26.5f, 38.5f, 48.5f)
        waitText(if (healing) "1 heal stroke" else "1 clone stroke")
        val captured = awaitCommit(beforeFirst) { ownedDocument(it, tree(group), 1) }
        val firstRecord = record(captured.document)
        val firstRepair = firstRecord.recipe.operations.single()
        assertEquals(armed.targetSource, firstRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
        assertEquals(sampling, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(.04f, firstRepair.stroke.destination.radius, 0f)
        assertEquals(1f, firstRepair.stroke.destination.hardness, 0f)
        assertEquals(255, firstRepair.stroke.strength)
        assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers[1]))
        val firstRegion = firstRepair.donor.ref.region
        assertTrue(firstRegion.left + firstRegion.width <= 30)
        assertTrue(firstRegion.top + firstRegion.height < 32)
        val below = sampling == ProCloneSampling.CURRENT_AND_BELOW
        // Below: donor 233/193 has five-pixel means 217/209, so Heal captures 96/64.
        // Visible: donor 199/209 has means 203/205, so Heal captures 76/84.
        val donorCenter = if (healing) { if (below) 96 else 76 } else { if (below) 233 else 199 }
        val donorSide = if (healing) { if (below) 64 else 84 } else { if (below) 193 else 209 }
        val outputCenter = if (healing) { if (below) 191 else 183 } else { if (below) 246 else 233 }
        assertGray(donorCenter, firstRepair.donor.pixel(14, 16))
        assertGray(donorSide, firstRepair.donor.pixel(14, 14))
        val frozenPixels = firstRepair.donor.copyPixels()
        val capturedPixels = exportPng(work)
        assertField(capturedPixels, inverted = false, skipRepair = true)
        assertGray(outputCenter, capturedPixels[48 * EDGE + 28])
        assertEquals(Color.WHITE, capturedPixels[48 * EDGE + 36])
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { firstSupport(it % EDGE, it / EDGE) })

        // Invert the actual target-ancestor mask. Its old donor is now hidden, while the
        // right side of the existing repair becomes visible with the already captured pixels.
        rule.openProTool("Layers")
        tag("pro-group-" + groupId)
        rule.openProTool("Mask")
        val beforeMask = snapshot(work)
        tag("pro-group-mask-invert")
        val invertedTree = tree(group.copy(mask = mask.copy(inverted = true)))
        val inverted = awaitCommit(beforeMask) { it == beforeMask.document.copy(layerTree = invertedTree) }
        assertTrue(ownedDocument(inverted.document, invertedTree, 1))
        assertFalse(armed.ownsGraph(inverted.document, inverted.document.layers[1]))
        assertEquals(firstRecord, record(inverted.document))
        assertArrayEquals(frozenPixels, record(inverted.document).recipe.operations.single().donor.copyPixels())
        val invertedPixels = exportPng(work)
        assertField(invertedPixels, inverted = true, skipRepair = true)
        assertEquals(Color.WHITE, invertedPixels[16 * EDGE + 8])
        assertGray(199, invertedPixels[16 * EDGE + 40])
        assertEquals(Color.WHITE, invertedPixels[48 * EDGE + 28])
        assertGray(outputCenter, invertedPixels[48 * EDGE + 36])
        assertGray(185, invertedPixels[48 * EDGE + 48])

        openRepair()
        val beforeExplicit = snapshot(work)
        assertEquals(inverted.document, beforeExplicit.document)
        assertEquals(1, beforeExplicit.session.selectedLayer)
        val revised: Snapshot
        val revisedPixels: IntArray
        if (healing) {
            // The newly sampled white donor has zero texture residual. The disjoint
            // target neighborhood at y56 is opaque original gray 80, so the new patch is 80.
            arm()
            stroke(44.5f, 54.5f, 56.5f)
            waitText("2 heal strokes")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, invertedTree, 2) &&
                    it.layers[1].authoredHeal?.recipe?.operations?.firstOrNull() == firstRepair
            }
            val operations = record(revised.document).recipe.operations
            val secondRepair = operations.last()
            assertEquals(firstRepair, operations.first())
            assertArrayEquals(frozenPixels, operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(sampling, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeExplicit.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertTrue(secondRepair.donor.ref.region.left + secondRepair.donor.ref.region.width <= 30)
            assertTrue(secondRepair.donor.copyPixels().all { it == gray(80) })
            revisedPixels = exportPng(work)
            assertField(revisedPixels, inverted = true, skipRepair = true)
            assertGray(outputCenter, revisedPixels[48 * EDGE + 36])
            assertGray(185, revisedPixels[56 * EDGE + 48])
            assertArrayEquals(invertedPixels, revisedPixels)
        } else {
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-" + firstRepair.id)
            waitText("Sample from · " + if (below) "Current and below" else "Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            // A distinct point is required by resampling. Its entire replacement patch
            // remains left of x30, safely inside the newly hidden half of the Group.
            tapCanvas(10.5f, 16.5f)
            waitText("Previewing the replacement donor.")
            val preview = snapshot(work)
            assertEquals(beforeExplicit.document, preview.document)
            assertEquals(beforeExplicit.session.history, preview.session.history)
            assertEquals(beforeExplicit.session.contentRevision, preview.session.contentRevision)
            assertEquals(beforeExplicit.session.sourceRevision, preview.session.sourceRevision)
            assertEquals(beforeExplicit.session.selectedLayer, preview.session.selectedLayer)
            assertEquals(beforeExplicit.session.saveTarget, preview.session.saveTarget)
            assertArrayEquals(frozenPixels, record(preview.document).recipe.operations.single().donor.copyPixels())
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, invertedTree, 1) &&
                    it.layers[1].authoredClone?.recipe?.operations?.singleOrNull()?.id == firstRepair.id &&
                    it.layers[1].authoredClone?.recipe?.operations?.singleOrNull()?.donor?.ref?.sha256 != firstRepair.donor.ref.sha256
            }
            val replacement = record(revised.document).recipe.operations.single()
            assertEquals(firstRepair.id, replacement.id)
            assertEquals(firstRepair.sampling, replacement.sampling)
            assertEquals(firstRepair.stroke.destination, replacement.stroke.destination)
            assertEquals(firstRepair.donor.ref.target, replacement.donor.ref.target)
            assertEquals(beforeExplicit.session.contentRevision, replacement.donor.ref.contentRevision)
            assertNotEquals(firstRepair.donor.ref.sha256, replacement.donor.ref.sha256)
            assertTrue(replacement.donor.ref.region.left + replacement.donor.ref.region.width <= 30)
            assertTrue(replacement.donor.copyPixels().all { it == Color.WHITE })
            revisedPixels = exportPng(work)
            assertField(revisedPixels, inverted = true, skipRepair = true)
            assertEquals(Color.WHITE, revisedPixels[48 * EDGE + 36])
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != invertedPixels[it] }
                .all { firstSupport(it % EDGE, it / EDGE) })
        }

        val finalRecord = record(revised.document)
        val finalDonorPixels = finalRecord.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(firstRecord.source, finalRecord.source)
        assertEquals(firstRecord.target, finalRecord.target)
        assertEquals(1, revised.session.selectedLayer)
        assertEquals(beforeFirst.session.saveTarget, revised.session.saveTarget)
        assertArrayEquals(frozenPixels, firstRepair.donor.copyPixels())

        history("Undo")
        rule.waitUntil(15_000) {
            val retained = work.session.value
            work.document.value == beforeExplicit.document &&
                retained.history.undo == beforeExplicit.session.history.undo &&
                retained.history.redo.size == 1 && retained.history.redo.single().document == revised.document &&
                retained.contentRevision == revised.session.contentRevision + 1L &&
                retained.sourceRevision == beforeExplicit.session.sourceRevision &&
                retained.selectedLayer == beforeExplicit.session.selectedLayer &&
                retained.saveTarget == beforeExplicit.session.saveTarget
        }
        assertEquals(firstRecord, record())
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
        assertArrayEquals(invertedPixels, exportPng(work))
        history("Redo")
        rule.waitUntil(15_000) {
            val retained = work.session.value
            work.document.value == revised.document && retained.history == revised.session.history &&
                retained.contentRevision == revised.session.contentRevision + 2L &&
                retained.sourceRevision == revised.session.sourceRevision &&
                retained.selectedLayer == revised.session.selectedLayer &&
                retained.saveTarget == revised.session.saveTarget
        }
        assertEquals(finalRecord, record())
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record().recipe.operations[index].donor.copyPixels())
        }
        assertArrayEquals(revisedPixels, exportPng(work))

        saveNamed(work, revised.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectTarget()
        val reopened = snapshot(work)
        assertEquals(revised.document, reopened.document)
        assertTrue(ownedDocument(reopened.document, invertedTree, if (healing) 2 else 1))
        assertEquals(1, reopened.session.selectedLayer)
        assertEquals(target.layerId, reopened.document.layers[1].layerId)
        assertEquals(finalRecord, record(reopened.document))
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record(reopened.document).recipe.operations[index].donor.copyPixels())
        }
        if (healing) assertArrayEquals(frozenPixels, record(reopened.document).recipe.operations.first().donor.copyPixels())
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }

    @Test fun leafMaskCloneBelow() =
        verifyLeafMask(healing = false, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun leafMaskCloneVisible() =
        verifyLeafMask(healing = false, sampling = ProCloneSampling.VISIBLE)

    @Test fun leafMaskHealBelow() =
        verifyLeafMask(healing = true, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun leafMaskHealVisible() =
        verifyLeafMask(healing = true, sampling = ProCloneSampling.VISIBLE)

    private fun verifyLeafMask(healing: Boolean, sampling: ProCloneSampling) = withWork { work ->
        fun gray(value: Int) = Color.rgb(value, value, value)
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE, EDGE / 2)
        val lowerUri = photo(work, size) { if (it in 15..17) gray(50) else gray(200) }
        val donorUri = photo(work, half) { if (it in 15..17) gray(200) else gray(100) }
        val targetUri = photo(work, size) { if (it < 32) Color.TRANSPARENT else gray(80) }
        val upperUri = photo(work, half) { gray(140) }
        val originals = listOf(lowerUri, donorUri, targetUri, upperUri).associateWith(::bytes)
        val lower = ProImageGeometry.recordImport(
            ProLayer(lowerUri.toString(), name = "Lower fallback").withNewLayerId(), size)
        val plainDonor = ProImageGeometry.recordImport(
            ProLayer(donorUri.toString(), name = "Masked donor", y = .25f).withNewLayerId(), half)
        val geometry = ProSelection(ProSelectionKind.RECTANGLE,
            centerX = .25f, centerY = .25f, width = .5f, height = .5f)
        val mask = ProToolMath.applySelection(geometry, plainDonor, canvasAspect = 1f)
        val donor = plainDonor.copy(mask = mask)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Repair target").withNewLayerId(), size)
        val upper = ProImageGeometry.recordImport(
            ProLayer(upperUri.toString(), name = "Upper overlay", y = .25f, opacity = .4f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Donor Group",
            listOf(node(lower), node(donor), node(target), node(upper)))
        val tree = ProLayerTree(listOf(group))
        val baseline = ProDocument(listOf(lower, donor, target, upper), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree)
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, sampling, healing))
            .verify(work.context) {}
        val below = sampling == ProCloneSampling.CURRENT_AND_BELOW
        val participants = if (below) listOf(lower, donor, target) else baseline.layers
        assertEquals(participants.map { it.layerId }, armed.document.layers.map { it.layerId })
        assertEquals(ProLayerTree(listOf(group.copy(children = participants.map(::node)))), armed.document.layerTree)
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }

        // Metadata controls do not allocate large images; native Lasso Feather is admitted inside the Group.
        val hardShapes = listOf(geometry, geometry.copy(kind = ProSelectionKind.ELLIPSE),
            geometry.copy(kind = ProSelectionKind.LASSO, points = listOf(
                BrushPoint(0f, 0f), BrushPoint(.5f, 0f), BrushPoint(.5f, .5f), BrushPoint(0f, .5f))))
        for (shape in hardShapes) for (inverted in listOf(false, true)) {
            val current = plainDonor.copy(mask = ProToolMath.applySelection(
                shape.copy(inverted = inverted), plainDonor, canvasAspect = 1f))
            val document = baseline.copy(layers = listOf(lower, current, target, upper))
            assertTrue(ProMath.valid(document))
            assertNotNull(ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val feathered = donor.copy(mask = mask.copy(kind = ProSelectionKind.LASSO, feather = .01f,
            points = listOf(BrushPoint(0f, 0f), BrushPoint(.5f, 0f), BrushPoint(.5f, .5f), BrushPoint(0f, .5f))))
        val smallFeather = baseline.copy(layers = listOf(lower, feathered, target, upper))
        assertTrue(ProMath.valid(smallFeather))
        assertTrue(ProRaster.supportsGroupComposition(smallFeather, size))
        assertNotNull(ProCloneStackSample.prepare(smallFeather, target, sampling, healing))
        val maskedTarget = target.copy(mask = ProToolMath.applySelection(geometry, target, 1f))
        assertNull(ProCloneStackSample.prepare(
            baseline.copy(layers = listOf(lower, donor, maskedTarget, upper)), maskedTarget, sampling, healing))
        fun budgetDocument(depth: Int, feather: Float): ProDocument {
            val large = ProPixelSize(1700, 1700)
            val base = ProImageGeometry.recordImport(ProLayer(lowerUri.toString()).withNewLayerId(), large)
            val budgetDonor = base.copy(mask = ProToolMath.applySelection(
                geometry.copy(feather = feather), base, 1f))
            val budgetTarget = ProImageGeometry.recordImport(ProLayer(targetUri.toString()).withNewLayerId(), large)
            var roots: List<ProLayerNode> = listOf(node(budgetDonor), node(budgetTarget))
            repeat(depth) { roots = listOf(ProLayerNode.Group(UUID.randomUUID().toString(), "Budget Group", roots)) }
            return ProDocument(listOf(budgetDonor, budgetTarget), canvasSize = large, layerTree = ProLayerTree(roots))
        }
        val hardWithin = budgetDocument(depth = 2, feather = 0f)
        val hardOver = budgetDocument(depth = 3, feather = 0f)
        val featherOver = budgetDocument(depth = 1, feather = .01f)
        assertTrue(ProRaster.supportsGroupComposition(hardWithin, requireNotNull(hardWithin.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(hardWithin, hardWithin.layers.last(), sampling, healing))
        // 3 * 1700 * 1700 * 4 = 34,680,000 bytes exceeds the existing 32 MiB scratch limit.
        for (denied in listOf(hardOver, featherOver)) {
            assertFalse(ProRaster.supportsGroupComposition(denied, requireNotNull(denied.canvasSize)))
            assertNull(ProCloneStackSample.prepare(denied, denied.layers.last(), sampling, healing))
        }

        fun optionalRecord(document: ProDocument): ProAuthoredClone? =
            if (healing) document.layers[2].authoredHeal else document.layers[2].authoredClone
        fun record(document: ProDocument = work.document.value) = requireNotNull(optionalRecord(document))
        fun ownedDocument(document: ProDocument, expectedDonor: ProLayer, count: Int): Boolean {
            if (document.layers.size != 4 || document.layerTree != tree || document.layers[0] != lower ||
                document.layers[1] != expectedDonor || document.layers[3] != upper) return false
            val current = document.layers[2]
            return current.copy(authoredClone = null, authoredHeal = null) == target &&
                (if (healing) current.authoredClone == null else current.authoredHeal == null) &&
                optionalRecord(document)?.recipe?.operations?.size == count
        }
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            fun committed(document: ProDocument, retained: ProWorkspaceSession): Boolean =
                owns(document) && retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            rule.waitUntil(15_000) { committed(work.document.value, work.session.value) }
            return snapshot(work).also {
                assertTrue("One owned repair or mask commit", committed(it.document, it.session))
                assertEquals(target.layerId, it.document.layers[2].layerId)
            }
        }
        fun assertUnchanged(before: Snapshot) {
            val actual = snapshot(work)
            assertEquals(before.document, actual.document)
            assertEquals(before.session.history, actual.session.history)
            assertEquals(before.session.contentRevision, actual.session.contentRevision)
            assertEquals(before.session.sourceRevision, actual.session.sourceRevision)
            assertEquals(before.session.selectedLayer, actual.session.selectedLayer)
            assertEquals(before.session.saveTarget, actual.session.saveTarget)
        }
        fun selectLayer(index: Int) {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-$index")
            rule.onNodeWithTag("pro-layer-$index").assertIsSelected()
            rule.waitUntil(15_000) { work.session.value.selectedLayer == index }
        }
        fun openRepair() {
            selectLayer(2)
            rule.openProTool("Repair")
            tag(if (healing) "pro-sampled-heal" else "pro-continuous-clone")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsEnabled()
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-" + sampling.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + sampling.name.lowercase()).assertIsSelected()
            if (!healing) tag("pro-clone-donor-fixed")
        }
        fun arm(x: Float = 8.5f) {
            tapCanvas(x, 16.5f)
            waitText(if (healing) "Drag on the photo to heal with this texture donor."
                else "Drag on the photo to clone. Each stroke uses this donor.")
        }
        fun stroke(fromX: Float, toX: Float, y: Float) = canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge),
                center + Offset((toX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge), durationMillis = 350)
        }
        fun assertGray(expected: Int, actual: Int, label: String = "Gray pixel") {
            assertEquals(label, 255, Color.alpha(actual))
            for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                assertEquals(label, expected.toDouble(), channel.toDouble(), 1.0)
            }
        }
        fun firstSupport(x: Int, y: Int) = x in 23..41 && y in 45..51
        fun secondSupport(x: Int, y: Int) = x in 41..57 && y in 53..59
        fun assertField(pixels: IntArray, inverted: Boolean, first: Boolean, second: Boolean = false) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                assertEquals("Opaque artboard at $x,$y", 255, Color.alpha(pixels[y * EDGE + x]))
                // Independent two-pixel mask/image edge bands and fixed brush support.
                if (x in 30..33 || y in 30..33 || first && firstSupport(x, y) || second && secondSupport(x, y)) continue
                val donorShown = if (inverted) x > 33 else x < 30
                val expected = when {
                    y >= 34 -> 80
                    donorShown -> if (y in 15..17) 176 else 116
                    else -> if (y in 15..17) 86 else 176
                }
                assertGray(expected, pixels[y * EDGE + x], "Live mask at $x,$y inverted=$inverted")
            }
        }
        fun assertDonor(operation: ProCloneOperation, inverted: Boolean) {
            val region = operation.donor.ref.region
            assertTrue(region.left >= 2 && region.left + region.width < 30)
            assertTrue(region.top >= 2 && region.top + region.height < 30)
            val stripe = if (inverted) { if (below) 50 else 86 } else { if (below) 200 else 176 }
            val field = if (inverted) { if (below) 200 else 176 } else { if (below) 100 else 116 }
            // Original target80 plus the independently calculated five-row donor residual.
            val healedRows = if (inverted) {
                if (below) intArrayOf(80, 110, 140, 20, 20, 20, 140, 110, 80)
                else intArrayOf(80, 98, 116, 44, 44, 44, 116, 98, 80)
            } else {
                if (below) intArrayOf(80, 60, 40, 120, 120, 120, 40, 60, 80)
                else intArrayOf(80, 68, 56, 104, 104, 104, 56, 68, 80)
            }
            val pixels = operation.donor.copyPixels()
            assertEquals(region.width * region.height, pixels.size)
            for (row in 0 until region.height) for (column in 0 until region.width) {
                val y = region.top + row
                val expected = if (healing) healedRows.getOrNull(y - 12) ?: 80
                    else if (y in 15..17) stripe else field
                assertGray(expected, pixels[row * region.width + column], "Stored donor at $column,$y inverted=$inverted")
            }
        }
        fun assertSavedDonors(expected: ProDocument, actual: ProDocument) {
            val stored = optionalRecord(expected)
            assertEquals(stored, optionalRecord(actual))
            stored?.recipe?.operations?.forEachIndexed { index, operation ->
                assertArrayEquals(operation.donor.copyPixels(), record(actual).recipe.operations[index].donor.copyPixels())
            }
        }
        fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
            history("Undo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == before.document && retained.history.undo == before.session.history.undo &&
                    retained.history.redo.size == 1 && retained.history.redo.single().document == after.document &&
                    retained.contentRevision == after.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            }
            assertSavedDonors(before.document, work.document.value)
            assertArrayEquals(beforePixels, exportPng(work))
            history("Redo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == after.document && retained.history == after.session.history &&
                    retained.contentRevision == after.session.contentRevision + 2L &&
                    retained.sourceRevision == after.session.sourceRevision &&
                    retained.selectedLayer == after.session.selectedLayer &&
                    retained.saveTarget == after.session.saveTarget
            }
            assertSavedDonors(after.document, work.document.value)
            assertArrayEquals(afterPixels, exportPng(work))
        }

        // With no fallback or background, the masked-out right side has alpha0 Below and alpha102 Visible.
        val translucent = baseline.copy(background = ProBackground.TRANSPARENT,
            layers = listOf(lower.copy(visible = false), donor, target, upper))
        assertTrue(ProMath.valid(translucent))
        assertNotNull(ProCloneStackSample.prepare(translucent, target, sampling, healing))
        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, translucent))
        reopenSaved(work)
        openRepair()
        arm(x = 40.5f)
        val beforeOpaque = snapshot(work)
        stroke(26.5f, 38.5f, 48.5f)
        waitText("Choose a fully opaque donor area in the sampled stack.")
        assertUnchanged(beforeOpaque)

        assertTrue(ProStore.save(work.context, work.name, baseline))
        reopenSaved(work)
        waitForEditableCanvas()
        val initialPixels = exportPng(work)
        assertField(initialPixels, inverted = false, first = false)
        assertGray(176, initialPixels[16 * EDGE + 8], "Visible masked stripe")
        assertGray(86, initialPixels[16 * EDGE + 40], "Visible lower stripe")
        openRepair()
        for (label in listOf("Brush radius · 4.0%", "Hardness · 100%", "Strength · 100%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        arm()
        val beforeSource = snapshot(work)
        try {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use {
                it.write(originals.getValue(donorUri) + byteArrayOf(7))
            }
            stroke(26.5f, 38.5f, 48.5f)
            waitText("Could not verify the sampled photo stack. This stroke was canceled.")
            assertUnchanged(beforeSource)
        } finally {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originals.getValue(donorUri)) }
        }
        arm()
        val beforeFirst = snapshot(work)
        assertEquals(2, beforeFirst.session.selectedLayer)
        stroke(26.5f, 38.5f, 48.5f)
        waitText(if (healing) "1 heal stroke" else "1 clone stroke")
        val captured = awaitCommit(beforeFirst) { ownedDocument(it, donor, 1) }
        val firstRecord = record(captured.document)
        val firstRepair = firstRecord.recipe.operations.single()
        assertEquals(armed.targetSource, firstRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
        assertEquals(sampling, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(.04f, firstRepair.stroke.destination.radius, 0f)
        assertEquals(1f, firstRepair.stroke.destination.hardness, 0f)
        assertEquals(255, firstRepair.stroke.strength)
        assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers[2]))
        assertDonor(firstRepair, inverted = false)
        val frozenPixels = firstRepair.donor.copyPixels()
        val frozenCenter = if (healing) { if (below) 120 else 104 } else { if (below) 200 else 176 }
        val freshCenter = if (healing) { if (below) 20 else 44 } else { if (below) 50 else 86 }
        val capturedPixels = exportPng(work)
        assertField(capturedPixels, inverted = false, first = true)
        assertGray(frozenCenter, capturedPixels[48 * EDGE + 28], "Original repair")
        assertTrue(initialPixels.indices.any { initialPixels[it] != capturedPixels[it] })
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { firstSupport(it % EDGE, it / EDGE) })
        undoRedo(beforeFirst, captured, initialPixels, capturedPixels)

        selectLayer(1)
        rule.openProTool("Mask")
        val invertChip = rule.onNodeWithText("Invert mask", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        val beforeMask = snapshot(work)
        assertEquals(1, beforeMask.session.selectedLayer)
        invertChip.performTouchInput { click(center) }
        val invertedDonor = donor.copy(mask = mask.copy(inverted = true))
        val expectedMasked = beforeMask.document.copy(layers = listOf(
            lower, invertedDonor, beforeMask.document.layers[2], upper))
        val inverted = awaitCommit(beforeMask) { it == expectedMasked }
        invertChip.assertIsSelected().assertIsEnabled()
        assertTrue(ownedDocument(inverted.document, invertedDonor, 1))
        assertEquals(beforeMask.document.layerTree, inverted.document.layerTree)
        assertFalse("A leaf mask edit retires the armed graph without changing the tree",
            armed.ownsGraph(inverted.document, inverted.document.layers[2]))
        assertEquals(firstRecord, record(inverted.document))
        assertArrayEquals(frozenPixels, record(inverted.document).recipe.operations.single().donor.copyPixels())
        val invertedPixels = exportPng(work)
        assertField(invertedPixels, inverted = true, first = true)
        assertGray(86, invertedPixels[16 * EDGE + 8], "Inverted lower stripe")
        assertGray(176, invertedPixels[16 * EDGE + 40], "Inverted donor stripe")
        assertGray(frozenCenter, invertedPixels[48 * EDGE + 28], "Frozen repair after mask edit")
        assertTrue(capturedPixels.indices.any { capturedPixels[it] != invertedPixels[it] })
        for (index in capturedPixels.indices) {
            val x = index % EDGE
            val y = index / EDGE
            if (y >= 34 || firstSupport(x, y)) assertEquals("Frozen target at $x,$y",
                capturedPixels[index], invertedPixels[index])
        }
        undoRedo(beforeMask, inverted, capturedPixels, invertedPixels)
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
        assertFalse(armed.ownsGraph(work.document.value, work.document.value.layers[2]))

        // Reopen the original frozen repair before explicitly changing its donor or adding a heal.
        saveNamed(work, inverted.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val frozenReopened = snapshot(work)
        assertEquals(inverted.document, frozenReopened.document)
        assertTrue(ownedDocument(frozenReopened.document, invertedDonor, 1))
        assertEquals(firstRecord, record(frozenReopened.document))
        assertArrayEquals(frozenPixels, record(frozenReopened.document).recipe.operations.single().donor.copyPixels())
        assertArrayEquals(invertedPixels, exportPng(work))
        assertFalse(armed.ownsGraph(frozenReopened.document, frozenReopened.document.layers[2]))

        openRepair()
        val beforeExplicit = snapshot(work)
        assertEquals(inverted.document, beforeExplicit.document)
        assertEquals(2, beforeExplicit.session.selectedLayer)
        val revised: Snapshot
        val revisedPixels: IntArray
        if (healing) {
            arm()
            assertUnchanged(beforeExplicit)
            stroke(44.5f, 54.5f, 56.5f)
            waitText("2 heal strokes")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, invertedDonor, 2) &&
                    it.layers[2].authoredHeal?.recipe?.operations?.firstOrNull() == firstRepair
            }
            val operations = record(revised.document).recipe.operations
            val secondRepair = operations.last()
            assertEquals(firstRepair, operations.first())
            assertArrayEquals(frozenPixels, operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(sampling, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeExplicit.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertDonor(secondRepair, inverted = true)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, inverted = true, first = true, second = true)
            assertGray(frozenCenter, revisedPixels[48 * EDGE + 28], "Original heal remains frozen")
            assertGray(freshCenter, revisedPixels[56 * EDGE + 48], "Explicit new heal")
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != invertedPixels[it] }
                .all { secondSupport(it % EDGE, it / EDGE) })
        } else {
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-" + firstRepair.id)
            waitText("Sample from · " + if (below) "Current and below" else "Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            tapCanvas(10.5f, 16.5f)
            waitText("Previewing the replacement donor.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, invertedDonor, 1) &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.id == firstRepair.id &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.donor?.ref?.sha256 != firstRepair.donor.ref.sha256
            }
            val replacement = record(revised.document).recipe.operations.single()
            assertEquals(firstRepair.id, replacement.id)
            assertEquals(firstRepair.sampling, replacement.sampling)
            assertEquals(firstRepair.stroke.destination, replacement.stroke.destination)
            assertEquals(firstRepair.donor.ref.target, replacement.donor.ref.target)
            assertEquals(beforeExplicit.session.contentRevision, replacement.donor.ref.contentRevision)
            assertNotEquals(firstRepair.donor.ref.sha256, replacement.donor.ref.sha256)
            assertDonor(replacement, inverted = true)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, inverted = true, first = true)
            assertGray(freshCenter, revisedPixels[48 * EDGE + 28], "Explicit replacement clone")
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != invertedPixels[it] }
                .all { firstSupport(it % EDGE, it / EDGE) })
        }

        val finalRecord = record(revised.document)
        val finalDonorPixels = finalRecord.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(firstRecord.source, finalRecord.source)
        assertEquals(firstRecord.target, finalRecord.target)
        assertEquals(2, revised.session.selectedLayer)
        assertEquals(beforeExplicit.session.saveTarget, revised.session.saveTarget)
        assertArrayEquals(frozenPixels, firstRepair.donor.copyPixels())
        undoRedo(beforeExplicit, revised, invertedPixels, revisedPixels)
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record().recipe.operations[index].donor.copyPixels())
        }

        saveNamed(work, revised.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val reopened = snapshot(work)
        assertEquals(revised.document, reopened.document)
        assertTrue(ownedDocument(reopened.document, invertedDonor, if (healing) 2 else 1))
        assertEquals(2, reopened.session.selectedLayer)
        assertEquals(target.layerId, reopened.document.layers[2].layerId)
        assertEquals(donor.layerId, reopened.document.layers[1].layerId)
        assertEquals(invertedDonor.mask, reopened.document.layers[1].mask)
        assertEquals(finalRecord, record(reopened.document))
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record(reopened.document).recipe.operations[index].donor.copyPixels())
        }
        if (healing) assertArrayEquals(frozenPixels, record(reopened.document).recipe.operations.first().donor.copyPixels())
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }

    @Test fun featherCloneBelow() =
        verifyFeather(healing = false, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun featherCloneVisible() =
        verifyFeather(healing = false, sampling = ProCloneSampling.VISIBLE)

    @Test fun featherHealBelow() =
        verifyFeather(healing = true, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun featherHealVisible() =
        verifyFeather(healing = true, sampling = ProCloneSampling.VISIBLE)

    private fun verifyFeather(healing: Boolean, sampling: ProCloneSampling) = withWork { work ->
        fun gray(value: Int) = Color.rgb(value, value, value)
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE, EDGE / 2)
        val lowerUri = photo(work, size) { if (it in 15..17) gray(50) else gray(200) }
        val donorUri = photo(work, half) { if (it in 15..17) gray(200) else gray(100) }
        val targetUri = photo(work, size) { if (it < 32) Color.TRANSPARENT else gray(80) }
        val upperUri = photo(work, half) { gray(140) }
        val originals = listOf(lowerUri, donorUri, targetUri, upperUri).associateWith(::bytes)
        val lower = ProImageGeometry.recordImport(
            ProLayer(lowerUri.toString(), name = "Lower fallback").withNewLayerId(), size)
        val plainDonor = ProImageGeometry.recordImport(
            ProLayer(donorUri.toString(), name = "Masked donor", y = .25f).withNewLayerId(), half)
        val geometry = ProSelection(ProSelectionKind.RECTANGLE,
            centerX = .25f, centerY = .25f, width = .5f, height = .5f, feather = .05f)
        val mask = ProToolMath.applySelection(geometry, plainDonor, canvasAspect = 1f)
        val donor = plainDonor.copy(mask = mask)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Repair target").withNewLayerId(), size)
        val upper = ProImageGeometry.recordImport(
            ProLayer(upperUri.toString(), name = "Upper overlay", y = .25f, opacity = .4f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Donor Group",
            listOf(node(lower), node(donor), node(target), node(upper)))
        val tree = ProLayerTree(listOf(group))
        val baseline = ProDocument(listOf(lower, donor, target, upper), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree)
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, sampling, healing))
            .verify(work.context) {}
        val below = sampling == ProCloneSampling.CURRENT_AND_BELOW
        val participants = if (below) listOf(lower, donor, target) else baseline.layers
        assertEquals(participants.map { it.layerId }, armed.document.layers.map { it.layerId })
        assertEquals(ProLayerTree(listOf(group.copy(children = participants.map(::node)))), armed.document.layerTree)
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }

        // Native Rectangle and Ellipse Feather inside a Group are qualified in either inversion state.
        val unanchored = donor.copy(mask = mask.copy(anchor = null))
        for (accepted in listOf(donor, unanchored, donor.copy(mask = mask.copy(inverted = true)),
                donor.copy(mask = mask.copy(kind = ProSelectionKind.ELLIPSE)),
            donor.copy(mask = mask.copy(kind = ProSelectionKind.LASSO, points = listOf(
                BrushPoint(0f, 0f), BrushPoint(.5f, 0f), BrushPoint(.5f, .5f), BrushPoint(0f, .5f)))),
                donor.copy(mask = mask.copy(feather = .01f)), donor.copy(mask = mask.copy(feather = .2f)))) {
            val document = baseline.copy(layers = listOf(lower, accepted, target, upper))
            assertTrue(ProMath.valid(document))
            assertTrue(ProRaster.supportsGroupComposition(document, size))
            assertNotNull(ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val precision = ProPrecisionTransform(skewX = .125)
        val refused = listOf(
            donor.copy(rotationDegrees = 90f),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(rotation = 90f))),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(precision = precision))),
            donor.copy(advancedPrecision = precision))
        for ((index, denied) in refused.withIndex()) {
            val document = baseline.copy(layers = listOf(lower, denied, target, upper))
            assertTrue("Valid refusal control $index", ProMath.valid(document))
            assertNull("Unsupported Feather control $index",
                ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val rootDonor = baseline.copy(layerTree = ProLayerTree(listOf(node(lower), node(donor),
            group.copy(children = listOf(node(target), node(upper))))))
        assertTrue(ProMath.valid(rootDonor))
        assertTrue(ProRaster.supportsGroupComposition(rootDonor, size))
        assertNotNull(ProCloneStackSample.prepare(rootDonor, target, sampling, healing))
        val hardDonor = donor.copy(mask = mask.copy(feather = 0f))
        assertNotNull(ProCloneStackSample.prepare(rootDonor.copy(layers = listOf(
            lower, hardDonor, target, upper)), target, sampling, healing))
        val maskedTarget = target.copy(mask = ProToolMath.applySelection(geometry, target, 1f))
        assertNull(ProCloneStackSample.prepare(baseline.copy(layers = listOf(
            lower, donor, maskedTarget, upper)), maskedTarget, sampling, healing))

        // These are metadata-only documents: no 1024/1700 pixel sources are allocated or decoded.
        fun budgetDocument(edge: Int, feather: Float): ProDocument {
            val native = ProPixelSize(edge, edge)
            val base = ProImageGeometry.recordImport(ProLayer(lowerUri.toString()).withNewLayerId(), native)
            val budgetDonor = base.copy(mask = ProToolMath.applySelection(
                geometry.copy(feather = feather), base, 1f))
            val budgetTarget = ProImageGeometry.recordImport(ProLayer(targetUri.toString()).withNewLayerId(), native)
            val budgetGroup = ProLayerNode.Group(UUID.randomUUID().toString(), "Budget Group",
                listOf(node(budgetDonor), node(budgetTarget)))
            return ProDocument(listOf(budgetDonor, budgetTarget), canvasSize = native,
                layerTree = ProLayerTree(listOf(budgetGroup)))
        }
        val within = budgetDocument(1024, .05f)
        val over = budgetDocument(1700, .05f)
        val hardWithin = budgetDocument(1700, 0f)
        for (document in listOf(within, over, hardWithin)) assertTrue(ProMath.valid(document))
        // One full Group plus the two full Feather surfaces: 12,582,912 < 32 MiB < 34,680,000 bytes.
        assertTrue(ProRaster.supportsGroupComposition(within, requireNotNull(within.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(within, within.layers.last(), sampling, healing))
        assertFalse(ProRaster.supportsGroupComposition(over, requireNotNull(over.canvasSize)))
        assertNull(ProCloneStackSample.prepare(over, over.layers.last(), sampling, healing))
        assertTrue(ProRaster.supportsGroupComposition(hardWithin, requireNotNull(hardWithin.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(hardWithin, hardWithin.layers.last(), sampling, healing))

        // A normalized symmetric blur of the straight edge has complementary coverage. This is
        // an alpha/symmetry witness, not a rendered RGB golden or an assumed blur kernel.
        fun donorAlpha(layer: ProLayer): IntArray {
            val isolated = baseline.copy(layers = listOf(layer), background = ProBackground.TRANSPARENT,
                layerTree = ProLayerTree(listOf(group.copy(children = listOf(node(layer))))))
            val image = ProRaster.render(resolver, isolated, EDGE, EDGE, preview = false)
            try {
                return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
            } finally { image.recycle() }
        }
        val alphaWitness = donorAlpha(donor)
        assertArrayEquals("An absent anchor has the same unrotated native placement",
            alphaWitness, donorAlpha(unanchored))
        for (y in 14..18) for (x in 29..31) {
            val left = Color.alpha(alphaWitness[y * EDGE + x])
            val right = Color.alpha(alphaWitness[y * EDGE + 63 - x])
            assertEquals("Mirror coverage at $x,$y", 255.0, (left + right).toDouble(), 1.0)
            if (x == 31) {
                assertTrue("Both edge pixels have intermediate coverage", left in 1..254 && right in 1..254)
                assertTrue("Coverage falls across the authored edge", left > right)
            }
        }

        fun optionalRecord(document: ProDocument): ProAuthoredClone? =
            if (healing) document.layers[2].authoredHeal else document.layers[2].authoredClone
        fun record(document: ProDocument = work.document.value) = requireNotNull(optionalRecord(document))
        fun ownedDocument(document: ProDocument, expectedDonor: ProLayer, count: Int): Boolean {
            if (document.layers.size != 4 || document.layerTree != tree || document.layers[0] != lower ||
                document.layers[1] != expectedDonor || document.layers[3] != upper) return false
            val current = document.layers[2]
            return current.copy(authoredClone = null, authoredHeal = null) == target &&
                (if (healing) current.authoredClone == null else current.authoredHeal == null) &&
                optionalRecord(document)?.recipe?.operations?.size == count
        }
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            fun committed(document: ProDocument, retained: ProWorkspaceSession): Boolean =
                owns(document) && retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            rule.waitUntil(15_000) { committed(work.document.value, work.session.value) }
            return snapshot(work).also {
                assertTrue("One owned repair or mask commit", committed(it.document, it.session))
                assertEquals(target.layerId, it.document.layers[2].layerId)
            }
        }
        fun assertUnchanged(before: Snapshot) {
            val actual = snapshot(work)
            assertEquals(before.document, actual.document)
            assertEquals(before.session.history, actual.session.history)
            assertEquals(before.session.contentRevision, actual.session.contentRevision)
            assertEquals(before.session.sourceRevision, actual.session.sourceRevision)
            assertEquals(before.session.selectedLayer, actual.session.selectedLayer)
            assertEquals(before.session.saveTarget, actual.session.saveTarget)
        }
        fun selectLayer(index: Int) {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-$index")
            rule.onNodeWithTag("pro-layer-$index").assertIsSelected()
            rule.waitUntil(15_000) { work.session.value.selectedLayer == index }
        }
        fun openRepair() {
            selectLayer(2)
            rule.openProTool("Repair")
            tag(if (healing) "pro-sampled-heal" else "pro-continuous-clone")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsEnabled()
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-" + sampling.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + sampling.name.lowercase()).assertIsSelected()
            if (!healing) tag("pro-clone-donor-fixed")
        }
        fun arm(x: Float = 31.5f) {
            tapCanvas(x, 16.5f)
            waitText(if (healing) "Drag on the photo to heal with this texture donor."
                else "Drag on the photo to clone. Each stroke uses this donor.")
        }
        fun stroke(fromX: Float, toX: Float, y: Float) = canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge),
                center + Offset((toX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge), durationMillis = 350)
        }
        fun assertGray(expected: Int, actual: Int, label: String = "Gray pixel", tolerance: Double = 1.0) {
            assertEquals(label, 255, Color.alpha(actual))
            for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                assertEquals(label, expected.toDouble(), channel.toDouble(), tolerance)
            }
        }
        fun hardPair(sampledBelow: Boolean = below, healed: Boolean = healing): Pair<Int, Int> =
            if (healed) { if (sampledBelow) 140 to 0 else 116 to 32 }
            else { if (sampledBelow) 200 to 50 else 176 to 86 }
        fun assertSoftPair(left: Int, right: Int, label: String,
            sampledBelow: Boolean = below, healed: Boolean = healing) {
            val (high, low) = hardPair(sampledBelow, healed)
            for (pixel in listOf(left, right)) {
                assertEquals(label, 255, Color.alpha(pixel))
                assertEquals(label, Color.red(pixel), Color.green(pixel))
                assertEquals(label, Color.red(pixel), Color.blue(pixel))
                assertTrue("$label is strictly inside the hard endpoints", Color.red(pixel) in (low + 1) until high)
            }
            assertTrue("$label falls across the edge", Color.red(left) > Color.red(right))
            val sum = if (healed) { if (sampledBelow) 140 else 148 }
                else { if (sampledBelow) 250 else 262 }
            // Coverage pairs sum to 1 within one 8-bit alpha level. Mask/composite and optional
            // overlay rounding bound the Clone sum by 4. Subtracting a 5x5 mean doubles that
            // bounded pixel error; the final Heal rounding remains within 8, without a blur golden.
            assertEquals("$label independent pair sum", sum.toDouble(),
                (Color.red(left) + Color.red(right)).toDouble(), if (healed) 8.0 else 4.0)
        }
        fun firstSupport(x: Int, y: Int) = x in 23..41 && y in 45..51
        fun secondSupport(x: Int, y: Int) = x in 41..57 && y in 53..59
        fun assertField(pixels: IntArray, soft: Boolean, first: Boolean, second: Boolean = false) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val pixel = pixels[y * EDGE + x]
                assertEquals("Opaque fallback at $x,$y", 255, Color.alpha(pixel))
                if (y >= 34 && !(first && firstSupport(x, y)) && !(second && secondSupport(x, y))) {
                    assertEquals("Unrepaired target at $x,$y", gray(80), pixel)
                }
            }
            assertGray(176, pixels[16 * EDGE + 16], "Live donor stripe")
            assertGray(86, pixels[16 * EDGE + 48], "Live fallback stripe")
            assertGray(116, pixels[12 * EDGE + 16], "Live donor field")
            assertGray(176, pixels[12 * EDGE + 48], "Live fallback field")
            if (soft) assertSoftPair(pixels[16 * EDGE + 31], pixels[16 * EDGE + 32],
                "Live Feather edge", sampledBelow = false, healed = false)
            else {
                // A hard mask is binary, but this live field still includes the 8-bit Visible overlay.
                assertGray(176, pixels[16 * EDGE + 31], "Live hard edge left")
                assertGray(86, pixels[16 * EDGE + 32], "Live hard edge right")
            }
        }
        fun donorPixel(operation: ProCloneOperation, x: Int, y: Int): Int {
            val region = operation.donor.ref.region
            return operation.donor.copyPixels()[(y - region.top) * region.width + x - region.left]
        }
        fun assertDonor(operation: ProCloneOperation, soft: Boolean, donorRow: Int = 16) {
            val region = operation.donor.ref.region
            assertTrue(region.left >= 8 && region.left <= 29 && region.left + region.width in 35..56)
            assertTrue(region.top in 8..14 && region.top + region.height in 19..24)
            val pixels = operation.donor.copyPixels()
            assertEquals(region.width * region.height, pixels.size)
            for (pixel in pixels) {
                assertEquals(255, Color.alpha(pixel))
                assertEquals(Color.red(pixel), Color.green(pixel))
                assertEquals(Color.red(pixel), Color.blue(pixel))
            }
            if (soft) {
                assertSoftPair(donorPixel(operation, 31, donorRow), donorPixel(operation, 32, donorRow), "Stored soft donor")
            } else {
                val (left, right) = hardPair()
                // Keep the independent ideal colors: 8-bit SRC_OVER can quantize one level.
                // Heal subtracts a 5x5 mean, so its value and mean errors add to at most two.
                // Below has no translucent overlay and remains exact. Rounding/clamping cannot
                // enlarge these integral bounds; frozen arrays and reopen comparisons stay exact.
                val hardTolerance = if (below) 0.0 else if (healing) 2.0 else 1.0
                assertGray(left, donorPixel(operation, 31, donorRow), "Hard donor left", hardTolerance)
                assertGray(right, donorPixel(operation, 32, donorRow), "Hard donor right", hardTolerance)
                val stripeIn = if (below) 200 else 176
                val stripeOut = if (below) 50 else 86
                val fieldIn = if (below) 100 else 116
                val fieldOut = if (below) 200 else 176
                // Count independent hard-mask columns and stripe rows in the 5x5 neighborhood.
                // This checks every fresh hard donor pixel without reading the rendered stack.
                for (row in 0 until region.height) for (column in 0 until region.width) {
                    val x = region.left + column
                    val y = region.top + row
                    val value = if (y in 15..17) { if (x < 32) stripeIn else stripeOut }
                        else { if (x < 32) fieldIn else fieldOut }
                    val expected = if (!healing) value else {
                        val columns = (x - 2..x + 2).count { it < 32 }
                        val rows = (y - 2..y + 2).count { it in 15..17 }
                        val total = rows * (columns * stripeIn + (5 - columns) * stripeOut) +
                            (5 - rows) * (columns * fieldIn + (5 - columns) * fieldOut)
                        Math.round(80.0 + value - total / 25.0).toInt().coerceIn(0, 255)
                    }
                    assertGray(expected, pixels[row * region.width + column],
                        "Fresh hard donor at $x,$y", hardTolerance)
                }
            }
        }
        fun assertStrokeMap(operation: ProCloneOperation, x: Float, y: Float, donorY: Float = 16.5f) {
            val first = operation.stroke.destination.points.first()
            assertEquals(31.5f / EDGE, operation.stroke.donor.x, .00001f)
            assertEquals(donorY / EDGE, operation.stroke.donor.y, .00001f)
            assertEquals(x / EDGE, first.x, .00001f)
            assertEquals(y / EDGE, first.y, .00001f)
        }
        fun assertRepairPair(pixels: IntArray, operation: ProCloneOperation, x: Int, y: Int, donorRow: Int = 16) {
            // One global donor offset: destination26/27 (or44/45) maps to donor31/32, not
            // a donor reset per brush dab. The replacement moves only the donor row, explicitly.
            // Both witnesses are inside the full-hardness stroke.
            assertGray(Color.red(donorPixel(operation, 31, donorRow)), pixels[y * EDGE + x], "Repair pair left")
            assertGray(Color.red(donorPixel(operation, 32, donorRow)), pixels[y * EDGE + x + 1], "Repair pair right")
        }
        fun assertSavedDonors(expected: ProDocument, actual: ProDocument) {
            val stored = optionalRecord(expected)
            assertEquals(stored, optionalRecord(actual))
            stored?.recipe?.operations?.forEachIndexed { index, operation ->
                assertArrayEquals(operation.donor.copyPixels(), record(actual).recipe.operations[index].donor.copyPixels())
            }
        }
        fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
            history("Undo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == before.document && retained.history.undo == before.session.history.undo &&
                    retained.history.redo.size == 1 && retained.history.redo.single().document == after.document &&
                    retained.contentRevision == after.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            }
            assertSavedDonors(before.document, work.document.value)
            assertArrayEquals(beforePixels, exportPng(work))
            history("Redo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == after.document && retained.history == after.session.history &&
                    retained.contentRevision == after.session.contentRevision + 2L &&
                    retained.sourceRevision == after.session.sourceRevision &&
                    retained.selectedLayer == after.session.selectedLayer &&
                    retained.saveTarget == after.session.saveTarget
            }
            assertSavedDonors(after.document, work.document.value)
            assertArrayEquals(afterPixels, exportPng(work))
        }

        // A soft mask and translucent Visible overlay cannot make a donor opaque without fallback.
        val translucent = baseline.copy(background = ProBackground.TRANSPARENT,
            layers = listOf(lower.copy(visible = false), donor, target, upper))
        assertTrue(ProMath.valid(translucent))
        assertNotNull(ProCloneStackSample.prepare(translucent, target, sampling, healing))
        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, translucent))
        reopenSaved(work)
        openRepair()
        arm(x = 40.5f)
        val beforeOpaque = snapshot(work)
        stroke(26.5f, 38.5f, 48.5f)
        waitText("Choose a fully opaque donor area in the sampled stack.")
        assertUnchanged(beforeOpaque)

        assertTrue(ProStore.save(work.context, work.name, baseline))
        reopenSaved(work)
        waitForEditableCanvas()
        val initialPixels = exportPng(work)
        assertField(initialPixels, soft = true, first = false)
        openRepair()
        for (label in listOf("Brush radius · 4.0%", "Hardness · 100%", "Strength · 100%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        arm()
        val beforeSource = snapshot(work)
        try {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use {
                it.write(originals.getValue(donorUri) + byteArrayOf(7))
            }
            stroke(26.5f, 38.5f, 48.5f)
            waitText("Could not verify the sampled photo stack. This stroke was canceled.")
            assertUnchanged(beforeSource)
        } finally {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originals.getValue(donorUri)) }
        }
        arm()
        val beforeFirst = snapshot(work)
        assertEquals(2, beforeFirst.session.selectedLayer)
        stroke(26.5f, 38.5f, 48.5f)
        waitText(if (healing) "1 heal stroke" else "1 clone stroke")
        val captured = awaitCommit(beforeFirst) { ownedDocument(it, donor, 1) }
        val firstRecord = record(captured.document)
        val firstRepair = firstRecord.recipe.operations.single()
        assertEquals(armed.targetSource, firstRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
        assertEquals(sampling, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(.04f, firstRepair.stroke.destination.radius, 0f)
        assertEquals(1f, firstRepair.stroke.destination.hardness, 0f)
        assertEquals(255, firstRepair.stroke.strength)
        assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers[2]))
        assertStrokeMap(firstRepair, 26.5f, 48.5f)
        assertDonor(firstRepair, soft = true)
        val frozenPixels = firstRepair.donor.copyPixels()
        val capturedPixels = exportPng(work)
        assertField(capturedPixels, soft = true, first = true)
        assertRepairPair(capturedPixels, firstRepair, 26, 48)
        assertTrue(initialPixels.indices.any { initialPixels[it] != capturedPixels[it] })
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { firstSupport(it % EDGE, it / EDGE) })
        undoRedo(beforeFirst, captured, initialPixels, capturedPixels)

        selectLayer(1)
        rule.openProTool("Mask")
        val slider = rule.onNode(hasContentDescription("Adjust Feather") and
            SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertEquals(.05f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        val beforeFeather = snapshot(work)
        assertEquals(1, beforeFeather.session.selectedLayer)
        slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        val expectedHard = beforeFeather.document.copy(layers = listOf(
            lower, hardDonor, beforeFeather.document.layers[2], upper))
        val hardened = awaitCommit(beforeFeather) { it == expectedHard }
        assertEquals(0f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        assertTrue(ownedDocument(hardened.document, hardDonor, 1))
        assertEquals(beforeFeather.document.layerTree, hardened.document.layerTree)
        assertFalse("A Feather edit retires the armed graph without changing the tree",
            armed.ownsGraph(hardened.document, hardened.document.layers[2]))
        assertEquals(firstRecord, record(hardened.document))
        assertArrayEquals(frozenPixels, record(hardened.document).recipe.operations.single().donor.copyPixels())
        val hardPixels = exportPng(work)
        assertField(hardPixels, soft = false, first = true)
        assertRepairPair(hardPixels, firstRepair, 26, 48)
        assertTrue(capturedPixels.indices.any { capturedPixels[it] != hardPixels[it] })
        for (index in capturedPixels.indices) {
            val x = index % EDGE
            val y = index / EDGE
            if (y >= 34 || firstSupport(x, y)) assertEquals("Frozen target at $x,$y",
                capturedPixels[index], hardPixels[index])
        }
        undoRedo(beforeFeather, hardened, capturedPixels, hardPixels)
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
        assertFalse(armed.ownsGraph(work.document.value, work.document.value.layers[2]))

        // Named reopen must preserve the original soft repair before any explicit donor change.
        saveNamed(work, hardened.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val frozenReopened = snapshot(work)
        assertEquals(hardened.document, frozenReopened.document)
        assertTrue(ownedDocument(frozenReopened.document, hardDonor, 1))
        assertEquals(firstRecord, record(frozenReopened.document))
        assertArrayEquals(frozenPixels, record(frozenReopened.document).recipe.operations.single().donor.copyPixels())
        assertArrayEquals(hardPixels, exportPng(work))
        assertFalse(armed.ownsGraph(frozenReopened.document, frozenReopened.document.layers[2]))

        openRepair()
        val beforeExplicit = snapshot(work)
        assertEquals(hardened.document, beforeExplicit.document)
        assertEquals(2, beforeExplicit.session.selectedLayer)
        val revised: Snapshot
        val revisedPixels: IntArray
        if (healing) {
            arm()
            assertUnchanged(beforeExplicit)
            stroke(44.5f, 54.5f, 56.5f)
            waitText("2 heal strokes")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, hardDonor, 2) &&
                    it.layers[2].authoredHeal?.recipe?.operations?.firstOrNull() == firstRepair
            }
            val operations = record(revised.document).recipe.operations
            val secondRepair = operations.last()
            assertEquals(firstRepair, operations.first())
            assertArrayEquals(frozenPixels, operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(sampling, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeExplicit.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertStrokeMap(secondRepair, 44.5f, 56.5f)
            assertDonor(secondRepair, soft = false)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, soft = false, first = true, second = true)
            assertRepairPair(revisedPixels, firstRepair, 26, 48)
            assertRepairPair(revisedPixels, secondRepair, 44, 56)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != hardPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != hardPixels[it] }
                .all { secondSupport(it % EDGE, it / EDGE) })
        } else {
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-" + firstRepair.id)
            waitText("Sample from · " + if (below) "Current and below" else "Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            tapCanvas(31.5f, 16.5f)
            waitText("Choose a different donor with room for the whole repair.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            // Same-position replacement is deliberately refused. The adjacent row remains inside
            // the known stripe and crosses the same hard edge without changing the destination.
            tapCanvas(31.5f, 15.5f)
            waitText("Previewing the replacement donor.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, hardDonor, 1) &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.id == firstRepair.id &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.donor?.ref?.sha256 != firstRepair.donor.ref.sha256
            }
            val replacement = record(revised.document).recipe.operations.single()
            assertEquals(firstRepair.id, replacement.id)
            assertEquals(firstRepair.sampling, replacement.sampling)
            assertEquals(firstRepair.stroke.destination, replacement.stroke.destination)
            assertEquals(firstRepair.donor.ref.target, replacement.donor.ref.target)
            assertEquals(beforeExplicit.session.contentRevision, replacement.donor.ref.contentRevision)
            assertNotEquals(firstRepair.donor.ref.sha256, replacement.donor.ref.sha256)
            assertStrokeMap(replacement, 26.5f, 48.5f, donorY = 15.5f)
            assertDonor(replacement, soft = false, donorRow = 15)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, soft = false, first = true)
            assertRepairPair(revisedPixels, replacement, 26, 48, donorRow = 15)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != hardPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != hardPixels[it] }
                .all { firstSupport(it % EDGE, it / EDGE) })
        }

        val finalRecord = record(revised.document)
        val finalDonorPixels = finalRecord.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(firstRecord.source, finalRecord.source)
        assertEquals(firstRecord.target, finalRecord.target)
        assertEquals(2, revised.session.selectedLayer)
        assertEquals(beforeExplicit.session.saveTarget, revised.session.saveTarget)
        assertArrayEquals(frozenPixels, firstRepair.donor.copyPixels())
        undoRedo(beforeExplicit, revised, hardPixels, revisedPixels)
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record().recipe.operations[index].donor.copyPixels())
        }

        saveNamed(work, revised.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val reopened = snapshot(work)
        assertEquals(revised.document, reopened.document)
        assertTrue(ownedDocument(reopened.document, hardDonor, if (healing) 2 else 1))
        assertEquals(2, reopened.session.selectedLayer)
        assertEquals(target.layerId, reopened.document.layers[2].layerId)
        assertEquals(donor.layerId, reopened.document.layers[1].layerId)
        assertEquals(hardDonor.mask, reopened.document.layers[1].mask)
        assertEquals(finalRecord, record(reopened.document))
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record(reopened.document).recipe.operations[index].donor.copyPixels())
        }
        if (healing) assertArrayEquals(frozenPixels, record(reopened.document).recipe.operations.first().donor.copyPixels())
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }

    @Test fun invertedFeatherCloneBelow() =
        verifyInvertedFeather(healing = false, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun invertedFeatherCloneVisible() =
        verifyInvertedFeather(healing = false, sampling = ProCloneSampling.VISIBLE)

    @Test fun invertedFeatherHealBelow() =
        verifyInvertedFeather(healing = true, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun invertedFeatherHealVisible() =
        verifyInvertedFeather(healing = true, sampling = ProCloneSampling.VISIBLE)

    private fun verifyInvertedFeather(healing: Boolean, sampling: ProCloneSampling) = withWork { work ->
        fun gray(value: Int) = Color.rgb(value, value, value)
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE, EDGE / 2)
        val lowerUri = photo(work, size) { if (it in 15..17) gray(50) else gray(200) }
        val donorUri = photo(work, half) { if (it in 15..17) gray(200) else gray(100) }
        val targetUri = photo(work, size) { if (it < 32) Color.TRANSPARENT else gray(80) }
        val upperUri = photo(work, half) { gray(140) }
        val originals = listOf(lowerUri, donorUri, targetUri, upperUri).associateWith(::bytes)
        val lower = ProImageGeometry.recordImport(
            ProLayer(lowerUri.toString(), name = "Lower fallback").withNewLayerId(), size)
        val plainDonor = ProImageGeometry.recordImport(
            ProLayer(donorUri.toString(), name = "Masked donor", y = .25f).withNewLayerId(), half)
        val geometry = ProSelection(ProSelectionKind.RECTANGLE,
            centerX = .25f, centerY = .25f, width = .5f, height = .5f, feather = .05f, inverted = true)
        val mask = ProToolMath.applySelection(geometry, plainDonor, canvasAspect = 1f)
        val donor = plainDonor.copy(mask = mask)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Repair target").withNewLayerId(), size)
        val upper = ProImageGeometry.recordImport(
            ProLayer(upperUri.toString(), name = "Upper overlay", y = .25f, opacity = .4f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Donor Group",
            listOf(node(lower), node(donor), node(target), node(upper)))
        val tree = ProLayerTree(listOf(group))
        val baseline = ProDocument(listOf(lower, donor, target, upper), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree)
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, sampling, healing))
            .verify(work.context) {}
        val below = sampling == ProCloneSampling.CURRENT_AND_BELOW
        val participants = if (below) listOf(lower, donor, target) else baseline.layers
        assertEquals(participants.map { it.layerId }, armed.document.layers.map { it.layerId })
        assertEquals(ProLayerTree(listOf(group.copy(children = participants.map(::node)))), armed.document.layerTree)
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }

        // Both inversion states retain the same native Rectangle/Ellipse, Group and budget boundaries.
        val unanchored = donor.copy(mask = mask.copy(anchor = null))
        for (accepted in listOf(donor, unanchored, donor.copy(mask = mask.copy(inverted = false)),
                donor.copy(mask = mask.copy(kind = ProSelectionKind.ELLIPSE)),
            donor.copy(mask = mask.copy(kind = ProSelectionKind.LASSO, points = listOf(
                BrushPoint(0f, 0f), BrushPoint(.5f, 0f), BrushPoint(.5f, .5f), BrushPoint(0f, .5f)))),
                donor.copy(mask = mask.copy(feather = .01f)), donor.copy(mask = mask.copy(feather = .2f)))) {
            val document = baseline.copy(layers = listOf(lower, accepted, target, upper))
            assertTrue(ProMath.valid(document))
            assertTrue(ProRaster.supportsGroupComposition(document, size))
            assertNotNull(ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val precision = ProPrecisionTransform(skewX = .125)
        val refused = listOf(
            donor.copy(rotationDegrees = 90f),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(rotation = 90f))),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(precision = precision))),
            donor.copy(advancedPrecision = precision))
        for ((index, denied) in refused.withIndex()) {
            val document = baseline.copy(layers = listOf(lower, denied, target, upper))
            assertTrue("Valid refusal control $index", ProMath.valid(document))
            assertNull("Unsupported Feather control $index",
                ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val rootDonor = baseline.copy(layerTree = ProLayerTree(listOf(node(lower), node(donor),
            group.copy(children = listOf(node(target), node(upper))))))
        assertTrue(ProMath.valid(rootDonor))
        assertTrue(ProRaster.supportsGroupComposition(rootDonor, size))
        assertNotNull(ProCloneStackSample.prepare(rootDonor, target, sampling, healing))
        val hardDonor = donor.copy(mask = mask.copy(feather = 0f))
        val normalDonor = donor.copy(mask = mask.copy(inverted = false))
        assertNotNull(ProCloneStackSample.prepare(rootDonor.copy(layers = listOf(
            lower, hardDonor, target, upper)), target, sampling, healing))
        val maskedTarget = target.copy(mask = ProToolMath.applySelection(geometry, target, 1f))
        assertNull(ProCloneStackSample.prepare(baseline.copy(layers = listOf(
            lower, donor, maskedTarget, upper)), maskedTarget, sampling, healing))

        // These are metadata-only documents: no 1024/1700 pixel sources are allocated or decoded.
        fun budgetDocument(edge: Int, feather: Float): ProDocument {
            val native = ProPixelSize(edge, edge)
            val base = ProImageGeometry.recordImport(ProLayer(lowerUri.toString()).withNewLayerId(), native)
            val budgetDonor = base.copy(mask = ProToolMath.applySelection(
                geometry.copy(feather = feather), base, 1f))
            val budgetTarget = ProImageGeometry.recordImport(ProLayer(targetUri.toString()).withNewLayerId(), native)
            val budgetGroup = ProLayerNode.Group(UUID.randomUUID().toString(), "Budget Group",
                listOf(node(budgetDonor), node(budgetTarget)))
            return ProDocument(listOf(budgetDonor, budgetTarget), canvasSize = native,
                layerTree = ProLayerTree(listOf(budgetGroup)))
        }
        val within = budgetDocument(1024, .05f)
        val over = budgetDocument(1700, .05f)
        val hardWithin = budgetDocument(1700, 0f)
        for (document in listOf(within, over, hardWithin)) assertTrue(ProMath.valid(document))
        // One full Group plus the two full Feather surfaces: 12,582,912 < 32 MiB < 34,680,000 bytes.
        assertTrue(ProRaster.supportsGroupComposition(within, requireNotNull(within.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(within, within.layers.last(), sampling, healing))
        assertFalse(ProRaster.supportsGroupComposition(over, requireNotNull(over.canvasSize)))
        assertNull(ProCloneStackSample.prepare(over, over.layers.last(), sampling, healing))
        assertTrue(ProRaster.supportsGroupComposition(hardWithin, requireNotNull(hardWithin.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(hardWithin, hardWithin.layers.last(), sampling, healing))

        // A normalized symmetric blur of the straight edge has complementary coverage. This is
        // an alpha/symmetry witness, not a rendered RGB golden or an assumed blur kernel.
        fun donorAlpha(layer: ProLayer): IntArray {
            val isolated = baseline.copy(layers = listOf(layer), background = ProBackground.TRANSPARENT,
                layerTree = ProLayerTree(listOf(group.copy(children = listOf(node(layer))))))
            val image = ProRaster.render(resolver, isolated, EDGE, EDGE, preview = false)
            try {
                return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
            } finally { image.recycle() }
        }
        val alphaWitness = donorAlpha(donor)
        val normalAlphaWitness = donorAlpha(normalDonor)
        assertArrayEquals("An absent anchor has the same unrotated native placement",
            alphaWitness, donorAlpha(unanchored))
        for (y in 14..18) for (x in 29..31) {
            val left = Color.alpha(alphaWitness[y * EDGE + x])
            val right = Color.alpha(alphaWitness[y * EDGE + 63 - x])
            assertEquals("Mirror coverage at $x,$y", 255.0, (left + right).toDouble(), 1.0)
            if (x == 31) {
                assertTrue("Both edge pixels have intermediate coverage", left in 1..254 && right in 1..254)
                assertTrue("Inverted coverage rises across the authored edge", left < right)
            }
        }

        for (y in 14..18) for (x in 29..40) {
            assertEquals("Invert complements native coverage at $x,$y", 255.0,
                (Color.alpha(alphaWitness[y * EDGE + x]) +
                    Color.alpha(normalAlphaWitness[y * EDGE + x])).toDouble(), 1.0)
        }

        fun optionalRecord(document: ProDocument): ProAuthoredClone? =
            if (healing) document.layers[2].authoredHeal else document.layers[2].authoredClone
        fun record(document: ProDocument = work.document.value) = requireNotNull(optionalRecord(document))
        fun ownedDocument(document: ProDocument, expectedDonor: ProLayer, count: Int): Boolean {
            if (document.layers.size != 4 || document.layerTree != tree || document.layers[0] != lower ||
                document.layers[1] != expectedDonor || document.layers[3] != upper) return false
            val current = document.layers[2]
            return current.copy(authoredClone = null, authoredHeal = null) == target &&
                (if (healing) current.authoredClone == null else current.authoredHeal == null) &&
                optionalRecord(document)?.recipe?.operations?.size == count
        }
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            fun committed(document: ProDocument, retained: ProWorkspaceSession): Boolean =
                owns(document) && retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            rule.waitUntil(15_000) { committed(work.document.value, work.session.value) }
            return snapshot(work).also {
                assertTrue("One owned repair or mask commit", committed(it.document, it.session))
                assertEquals(target.layerId, it.document.layers[2].layerId)
            }
        }
        fun assertUnchanged(before: Snapshot) {
            val actual = snapshot(work)
            assertEquals(before.document, actual.document)
            assertEquals(before.session.history, actual.session.history)
            assertEquals(before.session.contentRevision, actual.session.contentRevision)
            assertEquals(before.session.sourceRevision, actual.session.sourceRevision)
            assertEquals(before.session.selectedLayer, actual.session.selectedLayer)
            assertEquals(before.session.saveTarget, actual.session.saveTarget)
        }
        fun selectLayer(index: Int) {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-$index")
            rule.onNodeWithTag("pro-layer-$index").assertIsSelected()
            rule.waitUntil(15_000) { work.session.value.selectedLayer == index }
        }
        fun openRepair() {
            selectLayer(2)
            rule.openProTool("Repair")
            tag(if (healing) "pro-sampled-heal" else "pro-continuous-clone")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsEnabled()
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-" + sampling.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + sampling.name.lowercase()).assertIsSelected()
            if (!healing) tag("pro-clone-donor-fixed")
        }
        fun arm(x: Float = 31.5f) {
            tapCanvas(x, 16.5f)
            waitText(if (healing) "Drag on the photo to heal with this texture donor."
                else "Drag on the photo to clone. Each stroke uses this donor.")
        }
        fun stroke(fromX: Float, toX: Float, y: Float) = canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge),
                center + Offset((toX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge), durationMillis = 350)
        }
        fun assertGray(expected: Int, actual: Int, label: String = "Gray pixel", tolerance: Double = 1.0) {
            assertEquals(label, 255, Color.alpha(actual))
            for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                assertEquals(label, expected.toDouble(), channel.toDouble(), tolerance)
            }
        }
        fun hardPair(sampledBelow: Boolean = below, healed: Boolean = healing): Pair<Int, Int> =
            if (healed) { if (sampledBelow) 140 to 0 else 116 to 32 }
            else { if (sampledBelow) 200 to 50 else 176 to 86 }
        fun assertSoftPair(left: Int, right: Int, label: String, inverted: Boolean,
            sampledBelow: Boolean = below, healed: Boolean = healing) {
            val (high, low) = hardPair(sampledBelow, healed)
            for (pixel in listOf(left, right)) {
                assertEquals(label, 255, Color.alpha(pixel))
                assertEquals(label, Color.red(pixel), Color.green(pixel))
                assertEquals(label, Color.red(pixel), Color.blue(pixel))
                assertTrue("$label is strictly inside the hard endpoints", Color.red(pixel) in (low + 1) until high)
            }
            if (inverted) assertTrue("$label rises across the inverted edge", Color.red(left) < Color.red(right))
            else assertTrue("$label falls across the normal edge", Color.red(left) > Color.red(right))
            val sum = if (healed) { if (sampledBelow) 140 else 148 }
                else { if (sampledBelow) 250 else 262 }
            // Coverage pairs sum to 1 within one 8-bit alpha level. Mask/composite and optional
            // overlay rounding bound the Clone sum by 4. Subtracting a 5x5 mean doubles that
            // bounded pixel error; the final Heal rounding remains within 8, without a blur golden.
            assertEquals("$label independent pair sum", sum.toDouble(),
                (Color.red(left) + Color.red(right)).toDouble(), if (healed) 8.0 else 4.0)
        }
        fun firstSupport(x: Int, y: Int) = x in 23..41 && y in 45..51
        fun secondSupport(x: Int, y: Int) = x in 41..57 && y in 53..59
        fun assertField(pixels: IntArray, inverted: Boolean, first: Boolean, second: Boolean = false) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val pixel = pixels[y * EDGE + x]
                assertEquals("Opaque fallback at $x,$y", 255, Color.alpha(pixel))
                if (y >= 34 && !(first && firstSupport(x, y)) && !(second && secondSupport(x, y))) {
                    assertEquals("Unrepaired target at $x,$y", gray(80), pixel)
                }
            }
            assertGray(if (inverted) 86 else 176, pixels[16 * EDGE + 16], "Live stripe left")
            assertGray(if (inverted) 176 else 86, pixels[16 * EDGE + 48], "Live stripe right")
            assertGray(if (inverted) 176 else 116, pixels[12 * EDGE + 16], "Live field left")
            assertGray(if (inverted) 116 else 176, pixels[12 * EDGE + 48], "Live field right")
            assertSoftPair(pixels[16 * EDGE + 31], pixels[16 * EDGE + 32],
                "Live Feather edge", inverted, sampledBelow = false, healed = false)
        }
        fun donorPixel(operation: ProCloneOperation, x: Int, y: Int): Int {
            val region = operation.donor.ref.region
            return operation.donor.copyPixels()[(y - region.top) * region.width + x - region.left]
        }
        fun expectedModePixel(alpha: IntArray, x: Int, y: Int, sampledBelow: Boolean): Int {
            fun stack(column: Int, row: Int): Double {
                val coverage = Color.alpha(alpha[row * EDGE + column]) / 255.0
                val texture = if (row in 15..17) 200.0 else 100.0
                val fallback = if (row in 15..17) 50.0 else 200.0
                val currentBelow = fallback + (texture - fallback) * coverage
                return if (sampledBelow) currentBelow else .6 * currentBelow + 56.0
            }
            val value = stack(x, y)
            val expected = if (!healing) value else {
                var total = 0.0
                for (row in y - 2..y + 2) for (column in x - 2..x + 2) total += stack(column, row)
                80.0 + value - total / 25.0
            }
            return Math.round(expected).toInt().coerceIn(0, 255)
        }
        fun assertDonor(operation: ProCloneOperation, inverted: Boolean, donorRow: Int = 16) {
            val region = operation.donor.ref.region
            assertTrue(region.left >= 8 && region.left <= 29 && region.left + region.width in 35..56)
            assertTrue(region.top in 8..14 && region.top + region.height in 19..24)
            assertTrue("Independent mode witness is retained", 38 in region.left until region.left + region.width)
            val pixels = operation.donor.copyPixels()
            assertEquals(region.width * region.height, pixels.size)
            for (pixel in pixels) {
                assertEquals(255, Color.alpha(pixel))
                assertEquals(Color.red(pixel), Color.green(pixel))
                assertEquals(Color.red(pixel), Color.blue(pixel))
            }
            assertSoftPair(donorPixel(operation, 31, donorRow), donorPixel(operation, 32, donorRow),
                "Stored soft donor", inverted)

            // Derive a separate mode witness from constrained donor-only alpha and known source
            // colors. No rendered stack RGB is an oracle. Native38 maps inside the stroke core.
            val alpha = if (inverted) alphaWitness else normalAlphaWitness
            val expectedBelow = expectedModePixel(alpha, 38, donorRow, sampledBelow = true)
            val expectedVisible = expectedModePixel(alpha, 38, donorRow, sampledBelow = false)
            // Fixed before runtime: at most one level each for mask premultiplication, opaque
            // fallback composition and translucent overlay. Heal's center and 5x5 mean errors
            // add; final rounding/clamping cannot enlarge these integral bounds.
            val tolerance = if (healing) 6 else 3
            assertTrue("Below and Visible predictions have disjoint intervals",
                kotlin.math.abs(expectedBelow - expectedVisible) > 2 * tolerance)
            assertGray(if (below) expectedBelow else expectedVisible, donorPixel(operation, 38, donorRow),
                "Independent sampled mode at 38,$donorRow", tolerance.toDouble())
        }
        fun assertStrokeMap(operation: ProCloneOperation, x: Float, y: Float, donorY: Float = 16.5f) {
            val first = operation.stroke.destination.points.first()
            assertEquals(31.5f / EDGE, operation.stroke.donor.x, .00001f)
            assertEquals(donorY / EDGE, operation.stroke.donor.y, .00001f)
            assertEquals(x / EDGE, first.x, .00001f)
            assertEquals(y / EDGE, first.y, .00001f)
        }
        fun assertRepairPair(pixels: IntArray, operation: ProCloneOperation, x: Int, y: Int, donorRow: Int = 16) {
            // One global donor offset: destination26/27 (or44/45) maps to donor31/32, not
            // a donor reset per brush dab. The replacement moves only the donor row, explicitly.
            // Both witnesses are inside the full-hardness stroke.
            assertGray(Color.red(donorPixel(operation, 31, donorRow)), pixels[y * EDGE + x], "Repair pair left")
            assertGray(Color.red(donorPixel(operation, 32, donorRow)), pixels[y * EDGE + x + 1], "Repair pair right")
            assertGray(Color.red(donorPixel(operation, 38, donorRow)), pixels[y * EDGE + x + 7],
                "Repair mode witness in the stroke core")
        }
        fun assertSavedDonors(expected: ProDocument, actual: ProDocument) {
            val stored = optionalRecord(expected)
            assertEquals(stored, optionalRecord(actual))
            stored?.recipe?.operations?.forEachIndexed { index, operation ->
                assertArrayEquals(operation.donor.copyPixels(), record(actual).recipe.operations[index].donor.copyPixels())
            }
        }
        fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
            history("Undo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == before.document && retained.history.undo == before.session.history.undo &&
                    retained.history.redo.size == 1 && retained.history.redo.single().document == after.document &&
                    retained.contentRevision == after.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            }
            assertSavedDonors(before.document, work.document.value)
            assertArrayEquals(beforePixels, exportPng(work))
            history("Redo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == after.document && retained.history == after.session.history &&
                    retained.contentRevision == after.session.contentRevision + 2L &&
                    retained.sourceRevision == after.session.sourceRevision &&
                    retained.selectedLayer == after.session.selectedLayer &&
                    retained.saveTarget == after.session.saveTarget
            }
            assertSavedDonors(after.document, work.document.value)
            assertArrayEquals(afterPixels, exportPng(work))
        }

        // A soft mask and translucent Visible overlay cannot make a donor opaque without fallback.
        val translucent = baseline.copy(background = ProBackground.TRANSPARENT,
            layers = listOf(lower.copy(visible = false), donor, target, upper))
        assertTrue(ProMath.valid(translucent))
        assertNotNull(ProCloneStackSample.prepare(translucent, target, sampling, healing))
        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, translucent))
        reopenSaved(work)
        openRepair()
        arm(x = 8.5f)
        val beforeOpaque = snapshot(work)
        stroke(26.5f, 38.5f, 48.5f)
        waitText("Choose a fully opaque donor area in the sampled stack.")
        assertUnchanged(beforeOpaque)

        assertTrue(ProStore.save(work.context, work.name, baseline))
        reopenSaved(work)
        waitForEditableCanvas()
        val initialPixels = exportPng(work)
        assertField(initialPixels, inverted = true, first = false)
        openRepair()
        for (label in listOf("Brush radius · 4.0%", "Hardness · 100%", "Strength · 100%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        arm()
        val beforeSource = snapshot(work)
        try {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use {
                it.write(originals.getValue(donorUri) + byteArrayOf(7))
            }
            stroke(26.5f, 38.5f, 48.5f)
            waitText("Could not verify the sampled photo stack. This stroke was canceled.")
            assertUnchanged(beforeSource)
        } finally {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originals.getValue(donorUri)) }
        }
        arm()
        val beforeFirst = snapshot(work)
        assertEquals(2, beforeFirst.session.selectedLayer)
        stroke(26.5f, 38.5f, 48.5f)
        waitText(if (healing) "1 heal stroke" else "1 clone stroke")
        val captured = awaitCommit(beforeFirst) { ownedDocument(it, donor, 1) }
        val firstRecord = record(captured.document)
        val firstRepair = firstRecord.recipe.operations.single()
        assertEquals(armed.targetSource, firstRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
        assertEquals(sampling, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(.04f, firstRepair.stroke.destination.radius, 0f)
        assertEquals(1f, firstRepair.stroke.destination.hardness, 0f)
        assertEquals(255, firstRepair.stroke.strength)
        assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers[2]))
        assertStrokeMap(firstRepair, 26.5f, 48.5f)
        assertDonor(firstRepair, inverted = true)
        val frozenPixels = firstRepair.donor.copyPixels()
        val capturedPixels = exportPng(work)
        assertField(capturedPixels, inverted = true, first = true)
        assertRepairPair(capturedPixels, firstRepair, 26, 48)
        assertTrue(initialPixels.indices.any { initialPixels[it] != capturedPixels[it] })
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { firstSupport(it % EDGE, it / EDGE) })
        undoRedo(beforeFirst, captured, initialPixels, capturedPixels)

        selectLayer(1)
        rule.openProTool("Mask")
        val slider = rule.onNode(hasContentDescription("Adjust Feather") and
            SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertEquals(.05f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        val invertChip = rule.onNodeWithText("Invert mask", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled().assertIsSelected()
        val beforeInvert = snapshot(work)
        assertEquals(1, beforeInvert.session.selectedLayer)
        invertChip.performTouchInput { click(center) }
        val expectedNormal = beforeInvert.document.copy(layers = listOf(
            lower, normalDonor, beforeInvert.document.layers[2], upper))
        val uninverted = awaitCommit(beforeInvert) { it == expectedNormal }
        // DockChip exposes Selected only while active; its idle state omits the key.
        invertChip.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected)).assertIsEnabled()
        assertEquals(.05f, slider.performScrollTo().assertIsDisplayed().fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        assertTrue(ownedDocument(uninverted.document, normalDonor, 1))
        assertEquals(beforeInvert.document.layerTree, uninverted.document.layerTree)
        assertFalse("An Invert edit retires the armed graph without changing the tree",
            armed.ownsGraph(uninverted.document, uninverted.document.layers[2]))
        assertEquals(firstRecord, record(uninverted.document))
        assertArrayEquals(frozenPixels, record(uninverted.document).recipe.operations.single().donor.copyPixels())
        val normalPixels = exportPng(work)
        assertField(normalPixels, inverted = false, first = true)
        assertRepairPair(normalPixels, firstRepair, 26, 48)
        assertTrue(capturedPixels.indices.any { capturedPixels[it] != normalPixels[it] })
        for (index in capturedPixels.indices) {
            val x = index % EDGE
            val y = index / EDGE
            if (y >= 34 || firstSupport(x, y)) assertEquals("Frozen target at $x,$y",
                capturedPixels[index], normalPixels[index])
        }
        undoRedo(beforeInvert, uninverted, capturedPixels, normalPixels)
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
        assertFalse(armed.ownsGraph(work.document.value, work.document.value.layers[2]))

        // Named reopen must preserve the original soft repair before any explicit donor change.
        saveNamed(work, uninverted.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val frozenReopened = snapshot(work)
        assertEquals(uninverted.document, frozenReopened.document)
        assertTrue(ownedDocument(frozenReopened.document, normalDonor, 1))
        assertEquals(firstRecord, record(frozenReopened.document))
        assertArrayEquals(frozenPixels, record(frozenReopened.document).recipe.operations.single().donor.copyPixels())
        assertArrayEquals(normalPixels, exportPng(work))
        assertFalse(armed.ownsGraph(frozenReopened.document, frozenReopened.document.layers[2]))

        openRepair()
        val beforeExplicit = snapshot(work)
        assertEquals(uninverted.document, beforeExplicit.document)
        assertEquals(2, beforeExplicit.session.selectedLayer)
        val revised: Snapshot
        val revisedPixels: IntArray
        if (healing) {
            arm()
            assertUnchanged(beforeExplicit)
            stroke(44.5f, 54.5f, 56.5f)
            waitText("2 heal strokes")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, normalDonor, 2) &&
                    it.layers[2].authoredHeal?.recipe?.operations?.firstOrNull() == firstRepair
            }
            val operations = record(revised.document).recipe.operations
            val secondRepair = operations.last()
            assertEquals(firstRepair, operations.first())
            assertArrayEquals(frozenPixels, operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(sampling, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeExplicit.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertStrokeMap(secondRepair, 44.5f, 56.5f)
            assertDonor(secondRepair, inverted = false)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, inverted = false, first = true, second = true)
            assertRepairPair(revisedPixels, firstRepair, 26, 48)
            assertRepairPair(revisedPixels, secondRepair, 44, 56)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != normalPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != normalPixels[it] }
                .all { secondSupport(it % EDGE, it / EDGE) })
        } else {
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-" + firstRepair.id)
            waitText("Sample from · " + if (below) "Current and below" else "Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            tapCanvas(31.5f, 16.5f)
            waitText("Choose a different donor with room for the whole repair.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            // Same-position replacement is deliberately refused. The adjacent row remains inside
            // the known stripe and crosses the same normal soft edge without changing the destination.
            tapCanvas(31.5f, 15.5f)
            waitText("Previewing the replacement donor.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, normalDonor, 1) &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.id == firstRepair.id &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.donor?.ref?.sha256 != firstRepair.donor.ref.sha256
            }
            val replacement = record(revised.document).recipe.operations.single()
            assertEquals(firstRepair.id, replacement.id)
            assertEquals(firstRepair.sampling, replacement.sampling)
            assertEquals(firstRepair.stroke.destination, replacement.stroke.destination)
            assertEquals(firstRepair.donor.ref.target, replacement.donor.ref.target)
            assertEquals(beforeExplicit.session.contentRevision, replacement.donor.ref.contentRevision)
            assertNotEquals(firstRepair.donor.ref.sha256, replacement.donor.ref.sha256)
            assertStrokeMap(replacement, 26.5f, 48.5f, donorY = 15.5f)
            assertDonor(replacement, inverted = false, donorRow = 15)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, inverted = false, first = true)
            assertRepairPair(revisedPixels, replacement, 26, 48, donorRow = 15)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != normalPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != normalPixels[it] }
                .all { firstSupport(it % EDGE, it / EDGE) })
        }

        val finalRecord = record(revised.document)
        val finalDonorPixels = finalRecord.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(firstRecord.source, finalRecord.source)
        assertEquals(firstRecord.target, finalRecord.target)
        assertEquals(2, revised.session.selectedLayer)
        assertEquals(beforeExplicit.session.saveTarget, revised.session.saveTarget)
        assertArrayEquals(frozenPixels, firstRepair.donor.copyPixels())
        undoRedo(beforeExplicit, revised, normalPixels, revisedPixels)
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record().recipe.operations[index].donor.copyPixels())
        }

        saveNamed(work, revised.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val reopened = snapshot(work)
        assertEquals(revised.document, reopened.document)
        assertTrue(ownedDocument(reopened.document, normalDonor, if (healing) 2 else 1))
        assertEquals(2, reopened.session.selectedLayer)
        assertEquals(target.layerId, reopened.document.layers[2].layerId)
        assertEquals(donor.layerId, reopened.document.layers[1].layerId)
        assertEquals(normalDonor.mask, reopened.document.layers[1].mask)
        assertEquals(finalRecord, record(reopened.document))
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record(reopened.document).recipe.operations[index].donor.copyPixels())
        }
        if (healing) assertArrayEquals(frozenPixels, record(reopened.document).recipe.operations.first().donor.copyPixels())
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }

    @Test fun ellipseFeatherCloneBelow() =
        verifyEllipseFeather(healing = false, sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun ellipseFeatherCloneVisible() =
        verifyEllipseFeather(healing = false, sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun ellipseFeatherHealBelow() =
        verifyEllipseFeather(healing = true, sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun ellipseFeatherHealVisible() =
        verifyEllipseFeather(healing = true, sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun invertedEllipseFeatherCloneBelow() =
        verifyEllipseFeather(healing = false, sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun invertedEllipseFeatherCloneVisible() =
        verifyEllipseFeather(healing = false, sampling = ProCloneSampling.VISIBLE, inverted = true)

    @Test fun invertedEllipseFeatherHealBelow() =
        verifyEllipseFeather(healing = true, sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun invertedEllipseFeatherHealVisible() =
        verifyEllipseFeather(healing = true, sampling = ProCloneSampling.VISIBLE, inverted = true)

    private fun verifyEllipseFeather(healing: Boolean, sampling: ProCloneSampling, inverted: Boolean) = withWork { work ->
        fun gray(value: Int) = Color.rgb(value, value, value)
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE, EDGE / 2)
        val lowerUri = photo(work, size) { if (it in 19..21) gray(50) else gray(200) }
        val donorUri = photo(work, half) { if (it in 19..21) gray(200) else gray(100) }
        val targetUri = photo(work, size) { if (it < 32) Color.TRANSPARENT else gray(80) }
        val upperUri = photo(work, half) { gray(140) }
        val originals = listOf(lowerUri, donorUri, targetUri, upperUri).associateWith(::bytes)
        val lower = ProImageGeometry.recordImport(
            ProLayer(lowerUri.toString(), name = "Lower fallback").withNewLayerId(), size)
        val plainDonor = ProImageGeometry.recordImport(
            ProLayer(donorUri.toString(), name = "Masked donor", y = .25f).withNewLayerId(), half)
        val geometry = ProSelection(ProSelectionKind.ELLIPSE,
            centerX = 32.5f / EDGE, centerY = 12.5f / EDGE, width = 50f / EDGE, height = 20f / EDGE,
            feather = 1f / EDGE, inverted = inverted)
        val mask = ProToolMath.applySelection(geometry, plainDonor, canvasAspect = 1f)
        val donor = plainDonor.copy(mask = mask)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Repair target").withNewLayerId(), size)
        val upper = ProImageGeometry.recordImport(
            ProLayer(upperUri.toString(), name = "Upper overlay", y = .25f, opacity = .4f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Donor Group",
            listOf(node(lower), node(donor), node(target), node(upper)))
        val tree = ProLayerTree(listOf(group))
        val baseline = ProDocument(listOf(lower, donor, target, upper), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree)
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, sampling, healing))
            .verify(work.context) {}
        val below = sampling == ProCloneSampling.CURRENT_AND_BELOW
        val participants = if (below) listOf(lower, donor, target) else baseline.layers
        assertEquals(participants.map { it.layerId }, armed.document.layers.map { it.layerId })
        assertEquals(ProLayerTree(listOf(group.copy(children = participants.map(::node)))), armed.document.layerTree)
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }

        // Both polarities keep the native Group, placement and capacity boundaries.
        val unanchored = donor.copy(mask = mask.copy(anchor = null))
        for (accepted in listOf(donor, unanchored, donor.copy(mask = mask.copy(inverted = !inverted)),
                donor.copy(mask = mask.copy(kind = ProSelectionKind.RECTANGLE)),
            donor.copy(mask = mask.copy(kind = ProSelectionKind.LASSO, points = listOf(
                BrushPoint(0f, 0f), BrushPoint(.5f, 0f), BrushPoint(.5f, .5f), BrushPoint(0f, .5f)))),
                donor.copy(mask = mask.copy(feather = .01f)), donor.copy(mask = mask.copy(feather = .2f)))) {
            val document = baseline.copy(layers = listOf(lower, accepted, target, upper))
            assertTrue(ProMath.valid(document))
            assertTrue(ProRaster.supportsGroupComposition(document, size))
            assertNotNull(ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val precision = ProPrecisionTransform(skewX = .125)
        val refused = listOf(
            donor.copy(rotationDegrees = 90f),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(rotation = 90f))),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(precision = precision))),
            donor.copy(advancedPrecision = precision))
        for ((index, denied) in refused.withIndex()) {
            val document = baseline.copy(layers = listOf(lower, denied, target, upper))
            assertTrue("Valid refusal control $index", ProMath.valid(document))
            assertNull("Unsupported Feather control $index",
                ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val rootDonor = baseline.copy(layerTree = ProLayerTree(listOf(node(lower), node(donor),
            group.copy(children = listOf(node(target), node(upper))))))
        assertTrue(ProMath.valid(rootDonor))
        assertTrue(ProRaster.supportsGroupComposition(rootDonor, size))
        assertNotNull(ProCloneStackSample.prepare(rootDonor, target, sampling, healing))
        val hardDonor = donor.copy(mask = mask.copy(feather = 0f))
        val changedDonor = donor.copy(mask = mask.copy(inverted = !inverted))
        assertNotNull(ProCloneStackSample.prepare(rootDonor.copy(layers = listOf(
            lower, hardDonor, target, upper)), target, sampling, healing))
        val maskedTarget = target.copy(mask = ProToolMath.applySelection(geometry, target, 1f))
        assertNull(ProCloneStackSample.prepare(baseline.copy(layers = listOf(
            lower, donor, maskedTarget, upper)), maskedTarget, sampling, healing))

        // These are metadata-only documents: no 1024/1700 pixel sources are allocated or decoded.
        fun budgetDocument(edge: Int, feather: Float): ProDocument {
            val native = ProPixelSize(edge, edge)
            val base = ProImageGeometry.recordImport(ProLayer(lowerUri.toString()).withNewLayerId(), native)
            val budgetDonor = base.copy(mask = ProToolMath.applySelection(
                geometry.copy(feather = feather), base, 1f))
            val budgetTarget = ProImageGeometry.recordImport(ProLayer(targetUri.toString()).withNewLayerId(), native)
            val budgetGroup = ProLayerNode.Group(UUID.randomUUID().toString(), "Budget Group",
                listOf(node(budgetDonor), node(budgetTarget)))
            return ProDocument(listOf(budgetDonor, budgetTarget), canvasSize = native,
                layerTree = ProLayerTree(listOf(budgetGroup)))
        }
        val within = budgetDocument(1024, 1f / EDGE)
        val over = budgetDocument(1700, 1f / EDGE)
        val hardWithin = budgetDocument(1700, 0f)
        for (document in listOf(within, over, hardWithin)) assertTrue(ProMath.valid(document))
        // One full Group plus the two full Feather surfaces: 12,582,912 < 32 MiB < 34,680,000 bytes.
        assertTrue(ProRaster.supportsGroupComposition(within, requireNotNull(within.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(within, within.layers.last(), sampling, healing))
        assertFalse(ProRaster.supportsGroupComposition(over, requireNotNull(over.canvasSize)))
        assertNull(ProCloneStackSample.prepare(over, over.layers.last(), sampling, healing))
        assertTrue(ProRaster.supportsGroupComposition(hardWithin, requireNotNull(hardWithin.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(hardWithin, hardWithin.layers.last(), sampling, healing))


        // Independent native-mask oracle: literal artboard bounds and platform Canvas only.
        // It does not call the production selection/path/transform/raster helpers. The finite
        // 64-pixel artboard is deliberate; no unbounded blur halo is assumed at its top.
        fun maskAlpha(ellipse: Boolean, soft: Boolean, inverse: Boolean): IntArray {
            val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
            try {
                val path = android.graphics.Path().apply {
                    val bounds = android.graphics.RectF(7.5f, 2.5f, 57.5f, 22.5f)
                    if (ellipse) addOval(bounds, android.graphics.Path.Direction.CW)
                    else addRect(bounds, android.graphics.Path.Direction.CW)
                }
                if (soft) {
                    bitmap.eraseColor(if (inverse) Color.WHITE else Color.TRANSPARENT)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        maskFilter = android.graphics.BlurMaskFilter(1f, android.graphics.BlurMaskFilter.Blur.NORMAL)
                        if (inverse) blendMode = android.graphics.BlendMode.DST_OUT
                    }
                    android.graphics.Canvas(bitmap).drawPath(path, paint)
                } else {
                    bitmap.eraseColor(Color.TRANSPARENT)
                    android.graphics.Canvas(bitmap).apply {
                        if (inverse) clipOutPath(path) else clipPath(path)
                        drawColor(Color.WHITE)
                    }
                }
                val pixels = IntArray(EDGE * EDGE)
                bitmap.getPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                return IntArray(pixels.size) { Color.alpha(pixels[it]) }
            } finally { bitmap.recycle() }
        }
        val normalMaskAlpha = maskAlpha(ellipse = true, soft = true, inverse = false)
        val inverseMaskAlpha = maskAlpha(ellipse = true, soft = true, inverse = true)
        val hardNormalAlpha = maskAlpha(ellipse = true, soft = false, inverse = false)
        val hardInverseAlpha = maskAlpha(ellipse = true, soft = false, inverse = true)
        val rectangleAlpha = maskAlpha(ellipse = false, soft = true, inverse = false)
        val rectangleInverseAlpha = maskAlpha(ellipse = false, soft = true, inverse = true)
        val hardRectangleAlpha = maskAlpha(ellipse = false, soft = false, inverse = false)
        fun ellipseQ(x: Double, y: Double): Double =
            (x - 32.5) * (x - 32.5) / 625.0 + (y - 12.5) * (y - 12.5) / 100.0
        assertEquals(.9469, ellipseQ(48.0, 20.0), .0000001)
        assertEquals(1.0589, ellipseQ(47.0, 21.0), .0000001)
        assertEquals(1.0, ellipseQ(47.5, 20.5), .0000001)
        assertEquals(1.4144, ellipseQ(54.5, 20.5), .0000001)
        val inside = 19 * EDGE + 47
        val outside = 21 * EDGE + 47
        val curve = 20 * EDGE + 47
        val offAxis = 20 * EDGE + 54
        assertEquals(255, hardNormalAlpha[inside])
        assertEquals(0, hardNormalAlpha[outside])
        assertEquals(0, hardInverseAlpha[inside])
        assertEquals(255, hardInverseAlpha[outside])
        assertEquals(0, hardNormalAlpha[offAxis])
        assertEquals(255, hardRectangleAlpha[offAxis])
        for (index in listOf(inside, curve, outside)) {
            assertTrue("Feather softens both sides of the curved edge", normalMaskAlpha[index] in 1..254)
            assertTrue("Inverted Feather also has partial coverage", inverseMaskAlpha[index] in 1..254)
        }
        assertTrue(normalMaskAlpha[inside] > normalMaskAlpha[outside])
        assertTrue(inverseMaskAlpha[inside] < inverseMaskAlpha[outside])
        assertTrue("Off-axis Ellipse coverage stays outside its curved edge", normalMaskAlpha[offAxis] < 128)
        assertTrue("The bounding rectangle is a different donor", normalMaskAlpha[offAxis] < rectangleAlpha[offAxis])
        for (index in normalMaskAlpha.indices) {
            assertEquals("Complementary native polarity", 255.0,
                (normalMaskAlpha[index] + inverseMaskAlpha[index]).toDouble(), 1.0)
        }
        fun donorAlpha(layer: ProLayer): IntArray {
            val isolated = baseline.copy(layers = listOf(layer), background = ProBackground.TRANSPARENT,
                layerTree = ProLayerTree(listOf(group.copy(children = listOf(node(layer))))))
            val image = ProRaster.render(resolver, isolated, EDGE, EDGE, preview = false)
            try {
                val pixels = IntArray(EDGE * EDGE)
                image.getPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                return IntArray(pixels.size) { Color.alpha(pixels[it]) }
            } finally { image.recycle() }
        }
        fun donorFootprint(alpha: IntArray) = IntArray(alpha.size) { if (it / EDGE < 32) alpha[it] else 0 }
        val initialMaskAlpha = if (inverted) inverseMaskAlpha else normalMaskAlpha
        val changedMaskAlpha = if (inverted) normalMaskAlpha else inverseMaskAlpha
        assertArrayEquals("Literal oval oracle, clipped to the actual 64 x 32 source",
            donorFootprint(initialMaskAlpha), donorAlpha(donor))
        assertArrayEquals("Opposite polarity keeps the same ellipse placement",
            donorFootprint(changedMaskAlpha), donorAlpha(changedDonor))
        assertArrayEquals("An absent anchor has the same unrotated native placement",
            donorFootprint(initialMaskAlpha), donorAlpha(unanchored))
        assertArrayEquals("Zero Feather obeys the independent hard ellipse",
            donorFootprint(if (inverted) hardInverseAlpha else hardNormalAlpha), donorAlpha(hardDonor))

        fun optionalRecord(document: ProDocument): ProAuthoredClone? =
            if (healing) document.layers[2].authoredHeal else document.layers[2].authoredClone
        fun record(document: ProDocument = work.document.value) = requireNotNull(optionalRecord(document))
        fun ownedDocument(document: ProDocument, expectedDonor: ProLayer, count: Int): Boolean {
            if (document.layers.size != 4 || document.layerTree != tree || document.layers[0] != lower ||
                document.layers[1] != expectedDonor || document.layers[3] != upper) return false
            val current = document.layers[2]
            return current.copy(authoredClone = null, authoredHeal = null) == target &&
                (if (healing) current.authoredClone == null else current.authoredHeal == null) &&
                optionalRecord(document)?.recipe?.operations?.size == count
        }
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            fun committed(document: ProDocument, retained: ProWorkspaceSession): Boolean =
                owns(document) && retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            rule.waitUntil(15_000) { committed(work.document.value, work.session.value) }
            return snapshot(work).also {
                assertTrue("One owned repair or mask commit", committed(it.document, it.session))
                assertEquals(target.layerId, it.document.layers[2].layerId)
            }
        }
        fun assertUnchanged(before: Snapshot) {
            val actual = snapshot(work)
            assertEquals(before.document, actual.document)
            assertEquals(before.session.history, actual.session.history)
            assertEquals(before.session.contentRevision, actual.session.contentRevision)
            assertEquals(before.session.sourceRevision, actual.session.sourceRevision)
            assertEquals(before.session.selectedLayer, actual.session.selectedLayer)
            assertEquals(before.session.saveTarget, actual.session.saveTarget)
        }
        fun selectLayer(index: Int) {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-$index")
            rule.onNodeWithTag("pro-layer-$index").assertIsSelected()
            rule.waitUntil(15_000) { work.session.value.selectedLayer == index }
        }
        fun openRepair() {
            selectLayer(2)
            rule.openProTool("Repair")
            tag(if (healing) "pro-sampled-heal" else "pro-continuous-clone")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsEnabled()
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-" + sampling.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + sampling.name.lowercase()).assertIsSelected()
            if (!healing) tag("pro-clone-donor-fixed")
        }
        fun arm() {
            tapCanvas(47.5f, 20.5f)
            waitText(if (healing) "Drag on the photo to heal with this texture donor."
                else "Drag on the photo to clone. Each stroke uses this donor.")
        }
        fun stroke(fromX: Float, toX: Float, y: Float) = canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge),
                center + Offset((toX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge), durationMillis = 350)
        }
        fun assertGray(expected: Int, actual: Int, label: String = "Gray pixel", tolerance: Double = 1.0) {
            assertEquals(label, 255, Color.alpha(actual))
            for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                assertEquals(label, expected.toDouble(), channel.toDouble(), tolerance)
            }
        }

        fun alphaFor(maskInverted: Boolean) = if (maskInverted) inverseMaskAlpha else normalMaskAlpha
        fun expectedModePixel(
            alpha: IntArray, x: Int, y: Int, sampledBelow: Boolean, healed: Boolean = healing
        ): Int {
            fun stack(column: Int, row: Int): Double {
                val coverage = alpha[row * EDGE + column] / 255.0
                val texture = if (row in 19..21) 200.0 else 100.0
                val fallback = if (row in 19..21) 50.0 else 200.0
                val currentBelow = fallback + (texture - fallback) * coverage
                return if (sampledBelow) currentBelow else .6 * currentBelow + 56.0
            }
            val value = stack(x, y)
            val expected = if (!healed) value else {
                var total = 0.0
                for (row in y - 2..y + 2) for (column in x - 2..x + 2) total += stack(column, row)
                80.0 + value - total / 25.0
            }
            return Math.round(expected).toInt().coerceIn(0, 255)
        }
        fun firstSupport(x: Int, y: Int) = x in 17..34 && y in 45..51
        fun secondSupport(x: Int, y: Int) = x in 37..54 && y in 53..59
        fun assertField(pixels: IntArray, maskInverted: Boolean, first: Boolean, second: Boolean = false) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val pixel = pixels[y * EDGE + x]
                assertEquals("Opaque fallback at $x,$y", 255, Color.alpha(pixel))
                if (y >= 34 && !(first && firstSupport(x, y)) && !(second && secondSupport(x, y))) {
                    assertEquals("Unrepaired target at $x,$y", gray(80), pixel)
                }
            }
            val alpha = alphaFor(maskInverted)
            for (y in 2..29) for (x in 2..61) {
                assertGray(expectedModePixel(alpha, x, y, sampledBelow = false, healed = false),
                    pixels[y * EDGE + x], "Live independent Ellipse field at $x,$y", 3.0)
            }
        }
        fun donorPixel(operation: ProCloneOperation, x: Int, y: Int): Int {
            val region = operation.donor.ref.region
            return operation.donor.copyPixels()[(y - region.top) * region.width + x - region.left]
        }
        fun assertDonor(operation: ProCloneOperation, maskInverted: Boolean, donorRow: Int = 20) {
            val region = operation.donor.ref.region
            assertEquals(43, region.left)
            assertEquals(donorRow - 4, region.top)
            assertEquals(9, region.height)
            assertTrue("The curved and independent mode witnesses remain in the captured footprint",
                region.left + region.width in 56..62)
            assertTrue("The complete 5 x 5 source neighborhood stays inside the 64 x 32 donor",
                region.left - 2 >= 0 && region.left + region.width + 2 <= EDGE &&
                    region.top - 2 >= 0 && region.top + region.height + 2 <= 32)
            val pixels = operation.donor.copyPixels()
            assertEquals(region.width * region.height, pixels.size)
            val alpha = alphaFor(maskInverted)
            // Fixed before runtime: at most one level each for mask premultiplication, opaque
            // fallback and translucent overlay. Heal adds the center and local-mean errors.
            // Final rounding/clamping cannot enlarge these integral bounds. Frozen arrays stay exact.
            val tolerance = if (healing) 6 else 3
            for (row in 0 until region.height) for (column in 0 until region.width) {
                val x = region.left + column
                val y = region.top + row
                val pixel = pixels[row * region.width + column]
                assertEquals(Color.red(pixel), Color.green(pixel))
                assertEquals(Color.red(pixel), Color.blue(pixel))
                assertGray(expectedModePixel(alpha, x, y, sampledBelow = below), pixel,
                    "Independent stored Ellipse donor at $x,$y", tolerance.toDouble())
            }
            val expectedBelow = expectedModePixel(alpha, 55, donorRow, sampledBelow = true)
            val expectedVisible = expectedModePixel(alpha, 55, donorRow, sampledBelow = false)
            assertTrue("Below and Visible predictions have disjoint intervals",
                kotlin.math.abs(expectedBelow - expectedVisible) > 2 * tolerance)
            assertGray(if (below) expectedBelow else expectedVisible, donorPixel(operation, 55, donorRow),
                "Independent sampled mode at 55,$donorRow", tolerance.toDouble())
            val expectedEllipse = expectedModePixel(alpha, 54, donorRow, sampledBelow = below)
            val rectangle = if (maskInverted) rectangleInverseAlpha else rectangleAlpha
            val expectedRectangle = expectedModePixel(rectangle, 54, donorRow, sampledBelow = below)
            assertTrue("An off-axis bounding-rectangle donor cannot satisfy the Ellipse prediction",
                kotlin.math.abs(expectedEllipse - expectedRectangle) > 2 * tolerance)
        }
        fun assertStrokeMap(operation: ProCloneOperation, x: Float, y: Float, donorY: Float = 20.5f) {
            val first = operation.stroke.destination.points.first()
            assertEquals(47.5f / EDGE, operation.stroke.donor.x, .00001f)
            assertEquals(donorY / EDGE, operation.stroke.donor.y, .00001f)
            assertEquals(x / EDGE, first.x, .00001f)
            assertEquals(y / EDGE, first.y, .00001f)
            assertEquals(.04f, operation.stroke.destination.radius, 0f)
            assertEquals(1f, operation.stroke.destination.hardness, 0f)
            assertEquals(255, operation.stroke.strength)
        }
        fun assertRepairWitnesses(
            pixels: IntArray, operation: ProCloneOperation, x: Int, y: Int, donorRow: Int = 20
        ) {
            // The stroke keeps one donor offset. The +/- one-row witnesses remain inside
            // full hardness, and the later same-column replacement changes only the source row.
            for ((sourceX, sourceY) in listOf(47 to donorRow - 1, 47 to donorRow,
                47 to donorRow + 1, 54 to donorRow, 55 to donorRow)) {
                val outputX = x + sourceX - 47
                val outputY = y + sourceY - donorRow
                assertGray(Color.red(donorPixel(operation, sourceX, sourceY)),
                    pixels[outputY * EDGE + outputX], "Decoded repair witness at $outputX,$outputY")
            }
        }
        fun assertSavedDonors(expected: ProDocument, actual: ProDocument) {
            val stored = optionalRecord(expected)
            assertEquals(stored, optionalRecord(actual))
            stored?.recipe?.operations?.forEachIndexed { index, operation ->
                assertArrayEquals(operation.donor.copyPixels(), record(actual).recipe.operations[index].donor.copyPixels())
            }
        }
        fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
            history("Undo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == before.document && retained.history.undo == before.session.history.undo &&
                    retained.history.redo.size == 1 && retained.history.redo.single().document == after.document &&
                    retained.contentRevision == after.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            }
            assertSavedDonors(before.document, work.document.value)
            assertArrayEquals(beforePixels, exportPng(work))
            history("Redo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == after.document && retained.history == after.session.history &&
                    retained.contentRevision == after.session.contentRevision + 2L &&
                    retained.sourceRevision == after.session.sourceRevision &&
                    retained.selectedLayer == after.session.selectedLayer &&
                    retained.saveTarget == after.session.saveTarget
            }
            assertSavedDonors(after.document, work.document.value)
            assertArrayEquals(afterPixels, exportPng(work))
        }

        // A soft mask and translucent Visible overlay cannot make a donor opaque without fallback.
        val translucent = baseline.copy(background = ProBackground.TRANSPARENT,
            layers = listOf(lower.copy(visible = false), donor, target, upper))
        assertTrue(ProMath.valid(translucent))
        assertNotNull(ProCloneStackSample.prepare(translucent, target, sampling, healing))
        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, translucent))
        reopenSaved(work)
        openRepair()
        arm()
        val beforeOpaque = snapshot(work)
        stroke(20.5f, 30.5f, 48.5f)
        waitText("Choose a fully opaque donor area in the sampled stack.")
        assertUnchanged(beforeOpaque)

        assertTrue(ProStore.save(work.context, work.name, baseline))
        reopenSaved(work)
        waitForEditableCanvas()
        val initialPixels = exportPng(work)
        assertField(initialPixels, maskInverted = inverted, first = false)
        openRepair()
        for (label in listOf("Brush radius · 4.0%", "Hardness · 100%", "Strength · 100%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        arm()
        val beforeSource = snapshot(work)
        try {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use {
                it.write(originals.getValue(donorUri) + byteArrayOf(7))
            }
            stroke(20.5f, 30.5f, 48.5f)
            waitText("Could not verify the sampled photo stack. This stroke was canceled.")
            assertUnchanged(beforeSource)
        } finally {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originals.getValue(donorUri)) }
        }
        arm()
        val beforeFirst = snapshot(work)
        assertEquals(2, beforeFirst.session.selectedLayer)
        stroke(20.5f, 30.5f, 48.5f)
        waitText(if (healing) "1 heal stroke" else "1 clone stroke")
        val captured = awaitCommit(beforeFirst) { ownedDocument(it, donor, 1) }
        val firstRecord = record(captured.document)
        val firstRepair = firstRecord.recipe.operations.single()
        assertEquals(armed.targetSource, firstRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
        assertEquals(sampling, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(.04f, firstRepair.stroke.destination.radius, 0f)
        assertEquals(1f, firstRepair.stroke.destination.hardness, 0f)
        assertEquals(255, firstRepair.stroke.strength)
        assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers[2]))
        assertStrokeMap(firstRepair, 20.5f, 48.5f)
        assertDonor(firstRepair, maskInverted = inverted)
        val frozenPixels = firstRepair.donor.copyPixels()
        val capturedPixels = exportPng(work)
        assertField(capturedPixels, maskInverted = inverted, first = true)
        assertRepairWitnesses(capturedPixels, firstRepair, 20, 48)
        assertTrue(initialPixels.indices.any { initialPixels[it] != capturedPixels[it] })
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { firstSupport(it % EDGE, it / EDGE) })
        undoRedo(beforeFirst, captured, initialPixels, capturedPixels)

        selectLayer(1)
        rule.openProTool("Mask")
        waitText("Layer mask · Ellipse")
        val slider = rule.onNode(hasContentDescription("Adjust Feather") and
            SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertEquals(1f / EDGE, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        val invertChip = rule.onNodeWithText("Invert mask", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        if (inverted) invertChip.assertIsSelected()
        else invertChip.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        val beforeInvert = snapshot(work)
        assertEquals(1, beforeInvert.session.selectedLayer)
        invertChip.performTouchInput { click(center) }
        val expectedChanged = beforeInvert.document.copy(layers = listOf(
            lower, changedDonor, beforeInvert.document.layers[2], upper))
        val maskChanged = awaitCommit(beforeInvert) { it == expectedChanged }
        // DockChip exposes Selected only while active; its idle state omits the key.
        if (!inverted) invertChip.assertIsSelected()
        else invertChip.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        invertChip.assertIsEnabled()
        assertEquals(1f / EDGE, slider.performScrollTo().assertIsDisplayed().fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        assertTrue(ownedDocument(maskChanged.document, changedDonor, 1))
        assertEquals(beforeInvert.document.layerTree, maskChanged.document.layerTree)
        assertFalse("An Invert edit retires the armed graph without changing the tree",
            armed.ownsGraph(maskChanged.document, maskChanged.document.layers[2]))
        assertEquals(firstRecord, record(maskChanged.document))
        assertArrayEquals(frozenPixels, record(maskChanged.document).recipe.operations.single().donor.copyPixels())
        val changedPixels = exportPng(work)
        assertField(changedPixels, maskInverted = !inverted, first = true)
        assertRepairWitnesses(changedPixels, firstRepair, 20, 48)
        assertTrue(capturedPixels.indices.any { capturedPixels[it] != changedPixels[it] })
        for (index in capturedPixels.indices) {
            val x = index % EDGE
            val y = index / EDGE
            if (y >= 34 || firstSupport(x, y)) assertEquals("Frozen target at $x,$y",
                capturedPixels[index], changedPixels[index])
        }
        undoRedo(beforeInvert, maskChanged, capturedPixels, changedPixels)
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
        assertFalse(armed.ownsGraph(work.document.value, work.document.value.layers[2]))

        // Named reopen must preserve the original soft repair before any explicit donor change.
        saveNamed(work, maskChanged.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val frozenReopened = snapshot(work)
        assertEquals(maskChanged.document, frozenReopened.document)
        assertTrue(ownedDocument(frozenReopened.document, changedDonor, 1))
        assertEquals(firstRecord, record(frozenReopened.document))
        assertArrayEquals(frozenPixels, record(frozenReopened.document).recipe.operations.single().donor.copyPixels())
        assertArrayEquals(changedPixels, exportPng(work))
        assertFalse(armed.ownsGraph(frozenReopened.document, frozenReopened.document.layers[2]))

        openRepair()
        val beforeExplicit = snapshot(work)
        assertEquals(maskChanged.document, beforeExplicit.document)
        assertEquals(2, beforeExplicit.session.selectedLayer)
        val revised: Snapshot
        val revisedPixels: IntArray
        if (healing) {
            arm()
            assertUnchanged(beforeExplicit)
            stroke(40.5f, 50.5f, 56.5f)
            waitText("2 heal strokes")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, changedDonor, 2) &&
                    it.layers[2].authoredHeal?.recipe?.operations?.firstOrNull() == firstRepair
            }
            val operations = record(revised.document).recipe.operations
            val secondRepair = operations.last()
            assertEquals(firstRepair, operations.first())
            assertArrayEquals(frozenPixels, operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(sampling, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeExplicit.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertStrokeMap(secondRepair, 40.5f, 56.5f)
            assertDonor(secondRepair, maskInverted = !inverted)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, maskInverted = !inverted, first = true, second = true)
            assertRepairWitnesses(revisedPixels, firstRepair, 20, 48)
            assertRepairWitnesses(revisedPixels, secondRepair, 40, 56)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != changedPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != changedPixels[it] }
                .all { secondSupport(it % EDGE, it / EDGE) })
        } else {
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-" + firstRepair.id)
            waitText("Sample from · " + if (below) "Current and below" else "Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            tapCanvas(47.5f, 20.5f)
            waitText("Choose a different donor with room for the whole repair.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            // Same-position replacement is deliberately refused. The adjacent row stays in the
            // authored stripe and samples the edited Ellipse without moving the destination.
            tapCanvas(47.5f, 21.5f)
            waitText("Previewing the replacement donor.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, changedDonor, 1) &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.id == firstRepair.id &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.donor?.ref?.sha256 != firstRepair.donor.ref.sha256
            }
            val replacement = record(revised.document).recipe.operations.single()
            assertEquals(firstRepair.id, replacement.id)
            assertEquals(firstRepair.sampling, replacement.sampling)
            assertEquals(firstRepair.stroke.destination, replacement.stroke.destination)
            assertEquals(firstRepair.donor.ref.target, replacement.donor.ref.target)
            assertEquals(beforeExplicit.session.contentRevision, replacement.donor.ref.contentRevision)
            assertNotEquals(firstRepair.donor.ref.sha256, replacement.donor.ref.sha256)
            assertStrokeMap(replacement, 20.5f, 48.5f, donorY = 21.5f)
            assertDonor(replacement, maskInverted = !inverted, donorRow = 21)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, maskInverted = !inverted, first = true)
            assertRepairWitnesses(revisedPixels, replacement, 20, 48, donorRow = 21)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != changedPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != changedPixels[it] }
                .all { firstSupport(it % EDGE, it / EDGE) })
        }

        val finalRecord = record(revised.document)
        val finalDonorPixels = finalRecord.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(firstRecord.source, finalRecord.source)
        assertEquals(firstRecord.target, finalRecord.target)
        assertEquals(2, revised.session.selectedLayer)
        assertEquals(beforeExplicit.session.saveTarget, revised.session.saveTarget)
        assertArrayEquals(frozenPixels, firstRepair.donor.copyPixels())
        undoRedo(beforeExplicit, revised, changedPixels, revisedPixels)
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record().recipe.operations[index].donor.copyPixels())
        }

        saveNamed(work, revised.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val reopened = snapshot(work)
        assertEquals(revised.document, reopened.document)
        assertTrue(ownedDocument(reopened.document, changedDonor, if (healing) 2 else 1))
        assertEquals(2, reopened.session.selectedLayer)
        assertEquals(target.layerId, reopened.document.layers[2].layerId)
        assertEquals(donor.layerId, reopened.document.layers[1].layerId)
        assertEquals(changedDonor.mask, reopened.document.layers[1].mask)
        assertEquals(finalRecord, record(reopened.document))
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record(reopened.document).recipe.operations[index].donor.copyPixels())
        }
        if (healing) assertArrayEquals(frozenPixels, record(reopened.document).recipe.operations.first().donor.copyPixels())
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }


    @Test fun lassoFeatherCloneBelow() =
        verifyLassoFeather(healing = false, sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun lassoFeatherCloneVisible() =
        verifyLassoFeather(healing = false, sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun lassoFeatherHealBelow() =
        verifyLassoFeather(healing = true, sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun lassoFeatherHealVisible() =
        verifyLassoFeather(healing = true, sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun invertedLassoFeatherCloneBelow() =
        verifyLassoFeather(healing = false, sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun invertedLassoFeatherCloneVisible() =
        verifyLassoFeather(healing = false, sampling = ProCloneSampling.VISIBLE, inverted = true)

    @Test fun invertedLassoFeatherHealBelow() =
        verifyLassoFeather(healing = true, sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun invertedLassoFeatherHealVisible() =
        verifyLassoFeather(healing = true, sampling = ProCloneSampling.VISIBLE, inverted = true)

    private fun verifyLassoFeather(healing: Boolean, sampling: ProCloneSampling, inverted: Boolean) = withWork { work ->
        fun gray(value: Int) = Color.rgb(value, value, value)
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE, EDGE / 2)
        val lowerUri = photo(work, size) { if (it in 19..21) gray(50) else gray(200) }
        val donorUri = photo(work, half) { if (it in 19..21) gray(200) else gray(100) }
        val targetUri = photo(work, size) { if (it < 32) Color.TRANSPARENT else gray(80) }
        val upperUri = photo(work, half) { gray(140) }
        val originals = listOf(lowerUri, donorUri, targetUri, upperUri).associateWith(::bytes)
        val lower = ProImageGeometry.recordImport(
            ProLayer(lowerUri.toString(), name = "Lower fallback").withNewLayerId(), size)
        val plainDonor = ProImageGeometry.recordImport(
            ProLayer(donorUri.toString(), name = "Masked donor", y = .25f).withNewLayerId(), half)
        val geometry = ProSelection(ProSelectionKind.LASSO,
            centerX = 33f / EDGE, centerY = 16.75f / EDGE, width = 49f / EDGE, height = 28.5f / EDGE,
            points = listOf(BrushPoint(8.5f / EDGE, 2.5f / EDGE), BrushPoint(57.5f / EDGE, 5.5f / EDGE),
                BrushPoint(40.5f / EDGE, 31f / EDGE), BrushPoint(12.5f / EDGE, 25.5f / EDGE)),
            feather = 1f / EDGE, inverted = inverted)
        val mask = ProToolMath.applySelection(geometry, plainDonor, canvasAspect = 1f)
        val donor = plainDonor.copy(mask = mask)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Repair target").withNewLayerId(), size)
        val upper = ProImageGeometry.recordImport(
            ProLayer(upperUri.toString(), name = "Upper overlay", y = .25f, opacity = .4f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Donor Group",
            listOf(node(lower), node(donor), node(target), node(upper)))
        val tree = ProLayerTree(listOf(group))
        val baseline = ProDocument(listOf(lower, donor, target, upper), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree)
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, sampling, healing))
            .verify(work.context) {}
        val below = sampling == ProCloneSampling.CURRENT_AND_BELOW
        val participants = if (below) listOf(lower, donor, target) else baseline.layers
        assertEquals(participants.map { it.layerId }, armed.document.layers.map { it.layerId })
        assertEquals(ProLayerTree(listOf(group.copy(children = participants.map(::node)))), armed.document.layerTree)
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }

        // Both polarities keep the native Group, placement and capacity boundaries.
        val unanchored = donor.copy(mask = mask.copy(anchor = null))
        for (accepted in listOf(donor, unanchored, donor.copy(mask = mask.copy(inverted = !inverted)),
                donor.copy(mask = mask.copy(kind = ProSelectionKind.RECTANGLE, points = emptyList())),
                donor.copy(mask = mask.copy(kind = ProSelectionKind.ELLIPSE, points = emptyList())),
                donor.copy(mask = mask.copy(feather = .01f)), donor.copy(mask = mask.copy(feather = .2f)))) {
            val document = baseline.copy(layers = listOf(lower, accepted, target, upper))
            assertTrue(ProMath.valid(document))
            assertTrue(ProRaster.supportsGroupComposition(document, size))
            assertNotNull(ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val precision = ProPrecisionTransform(skewX = .125)
        val refused = listOf(
            donor.copy(rotationDegrees = 90f),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(rotation = 90f))),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(precision = precision))),
            donor.copy(advancedPrecision = precision))
        for ((index, denied) in refused.withIndex()) {
            val document = baseline.copy(layers = listOf(lower, denied, target, upper))
            assertTrue("Valid refusal control $index", ProMath.valid(document))
            assertNull("Unsupported Feather control $index",
                ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val rootDonor = baseline.copy(layerTree = ProLayerTree(listOf(node(lower), node(donor),
            group.copy(children = listOf(node(target), node(upper))))))
        assertTrue(ProMath.valid(rootDonor))
        assertTrue(ProRaster.supportsGroupComposition(rootDonor, size))
        assertNotNull(ProCloneStackSample.prepare(rootDonor, target, sampling, healing))
        val hardDonor = donor.copy(mask = mask.copy(feather = 0f))
        val changedDonor = donor.copy(mask = mask.copy(inverted = !inverted))
        assertNotNull(ProCloneStackSample.prepare(rootDonor.copy(layers = listOf(
            lower, hardDonor, target, upper)), target, sampling, healing))
        val maskedTarget = target.copy(mask = ProToolMath.applySelection(geometry, target, 1f))
        assertNull(ProCloneStackSample.prepare(baseline.copy(layers = listOf(
            lower, donor, maskedTarget, upper)), maskedTarget, sampling, healing))

        // These are metadata-only documents: no 1024/1700 pixel sources are allocated or decoded.
        fun budgetDocument(edge: Int, feather: Float): ProDocument {
            val native = ProPixelSize(edge, edge)
            val base = ProImageGeometry.recordImport(ProLayer(lowerUri.toString()).withNewLayerId(), native)
            val budgetDonor = base.copy(mask = ProToolMath.applySelection(
                geometry.copy(feather = feather), base, 1f))
            val budgetTarget = ProImageGeometry.recordImport(ProLayer(targetUri.toString()).withNewLayerId(), native)
            val budgetGroup = ProLayerNode.Group(UUID.randomUUID().toString(), "Budget Group",
                listOf(node(budgetDonor), node(budgetTarget)))
            return ProDocument(listOf(budgetDonor, budgetTarget), canvasSize = native,
                layerTree = ProLayerTree(listOf(budgetGroup)))
        }
        val within = budgetDocument(1024, 1f / EDGE)
        val over = budgetDocument(1700, 1f / EDGE)
        val hardWithin = budgetDocument(1700, 0f)
        for (document in listOf(within, over, hardWithin)) assertTrue(ProMath.valid(document))
        // One full Group plus the two full Feather surfaces: 12,582,912 < 32 MiB < 34,680,000 bytes.
        assertTrue(ProRaster.supportsGroupComposition(within, requireNotNull(within.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(within, within.layers.last(), sampling, healing))
        assertFalse(ProRaster.supportsGroupComposition(over, requireNotNull(over.canvasSize)))
        assertNull(ProCloneStackSample.prepare(over, over.layers.last(), sampling, healing))
        assertTrue(ProRaster.supportsGroupComposition(hardWithin, requireNotNull(hardWithin.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(hardWithin, hardWithin.layers.last(), sampling, healing))


        // Independent native-mask oracle: literal artboard bounds and platform Canvas only.
        // It does not call the production selection/path/transform/raster helpers. The finite
        // 64-pixel artboard is deliberate; no unbounded blur halo is assumed at its top.
        fun maskAlpha(lasso: Boolean, soft: Boolean, inverse: Boolean): IntArray {
            val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
            try {
                val path = android.graphics.Path().apply {
                    if (lasso) {
                        moveTo(8.5f, 2.5f)
                        lineTo(57.5f, 5.5f)
                        lineTo(40.5f, 31f)
                        lineTo(12.5f, 25.5f)
                        close()
                    } else addRect(android.graphics.RectF(8.5f, 2.5f, 57.5f, 31f),
                        android.graphics.Path.Direction.CW)
                }
                if (soft) {
                    bitmap.eraseColor(if (inverse) Color.WHITE else Color.TRANSPARENT)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        maskFilter = android.graphics.BlurMaskFilter(1f, android.graphics.BlurMaskFilter.Blur.NORMAL)
                        if (inverse) blendMode = android.graphics.BlendMode.DST_OUT
                    }
                    android.graphics.Canvas(bitmap).drawPath(path, paint)
                } else {
                    bitmap.eraseColor(Color.TRANSPARENT)
                    android.graphics.Canvas(bitmap).apply {
                        if (inverse) clipOutPath(path) else clipPath(path)
                        drawColor(Color.WHITE)
                    }
                }
                val pixels = IntArray(EDGE * EDGE)
                bitmap.getPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                return IntArray(pixels.size) { Color.alpha(pixels[it]) }
            } finally { bitmap.recycle() }
        }
        val normalMaskAlpha = maskAlpha(lasso = true, soft = true, inverse = false)
        val inverseMaskAlpha = maskAlpha(lasso = true, soft = true, inverse = true)
        val hardNormalAlpha = maskAlpha(lasso = true, soft = false, inverse = false)
        val hardInverseAlpha = maskAlpha(lasso = true, soft = false, inverse = true)
        val rectangleAlpha = maskAlpha(lasso = false, soft = true, inverse = false)
        val rectangleInverseAlpha = maskAlpha(lasso = false, soft = true, inverse = true)
        val hardRectangleAlpha = maskAlpha(lasso = false, soft = false, inverse = false)
        // The asymmetric contour's right edge is 3x + 2y = 183.5. Whole cells at
        // rows 18/22 lie strictly on opposite sides; decoded rows 19/21 stay inside the brush.
        fun rightEdge(x: Double, y: Double) = 3.0 * x + 2.0 * y
        assertEquals(183.5, rightEdge(57.5, 5.5), 0.0)
        assertEquals(183.5, rightEdge(40.5, 31.0), 0.0)
        assertTrue(rightEdge(48.0, 19.0) < 183.5)
        assertTrue(rightEdge(47.0, 22.0) > 183.5)
        assertEquals(183.5, rightEdge(47.5, 20.5), 0.0)
        assertTrue(rightEdge(54.0, 20.0) > 183.5)
        val hardInside = 18 * EDGE + 47
        val hardOutside = 22 * EDGE + 47
        val inside = 19 * EDGE + 47
        val outside = 21 * EDGE + 47
        val curve = 20 * EDGE + 47
        val offAxis = 20 * EDGE + 54
        assertEquals(255, hardNormalAlpha[hardInside])
        assertEquals(0, hardNormalAlpha[hardOutside])
        assertEquals(0, hardInverseAlpha[hardInside])
        assertEquals(255, hardInverseAlpha[hardOutside])
        assertEquals(0, hardNormalAlpha[offAxis])
        assertEquals(255, hardRectangleAlpha[offAxis])
        for (index in listOf(inside, curve, outside)) {
            assertTrue("Feather softens both sides of the slanted edge", normalMaskAlpha[index] in 1..254)
            assertTrue("Inverted Feather also has partial coverage", inverseMaskAlpha[index] in 1..254)
        }
        assertTrue(normalMaskAlpha[inside] > normalMaskAlpha[outside])
        assertTrue(inverseMaskAlpha[inside] < inverseMaskAlpha[outside])
        assertTrue("Off-axis Lasso coverage stays outside its slanted edge", normalMaskAlpha[offAxis] < 128)
        assertTrue("The bounding rectangle is a different donor", normalMaskAlpha[offAxis] < rectangleAlpha[offAxis])
        for (index in normalMaskAlpha.indices) {
            assertEquals("Complementary native polarity", 255.0,
                (normalMaskAlpha[index] + inverseMaskAlpha[index]).toDouble(), 1.0)
        }
        fun donorAlpha(layer: ProLayer): IntArray {
            val isolated = baseline.copy(layers = listOf(layer), background = ProBackground.TRANSPARENT,
                layerTree = ProLayerTree(listOf(group.copy(children = listOf(node(layer))))))
            val image = ProRaster.render(resolver, isolated, EDGE, EDGE, preview = false)
            try {
                val pixels = IntArray(EDGE * EDGE)
                image.getPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                return IntArray(pixels.size) { Color.alpha(pixels[it]) }
            } finally { image.recycle() }
        }
        fun donorFootprint(alpha: IntArray) = IntArray(alpha.size) { if (it / EDGE < 32) alpha[it] else 0 }
        val initialMaskAlpha = if (inverted) inverseMaskAlpha else normalMaskAlpha
        val changedMaskAlpha = if (inverted) normalMaskAlpha else inverseMaskAlpha
        assertArrayEquals("Literal closed-path oracle, clipped to the actual 64 x 32 source",
            donorFootprint(initialMaskAlpha), donorAlpha(donor))
        assertArrayEquals("Opposite polarity keeps the same lasso placement",
            donorFootprint(changedMaskAlpha), donorAlpha(changedDonor))
        assertArrayEquals("An absent anchor has the same unrotated native placement",
            donorFootprint(initialMaskAlpha), donorAlpha(unanchored))
        assertArrayEquals("Zero Feather obeys the independent hard lasso",
            donorFootprint(if (inverted) hardInverseAlpha else hardNormalAlpha), donorAlpha(hardDonor))

        fun optionalRecord(document: ProDocument): ProAuthoredClone? =
            if (healing) document.layers[2].authoredHeal else document.layers[2].authoredClone
        fun record(document: ProDocument = work.document.value) = requireNotNull(optionalRecord(document))
        fun ownedDocument(document: ProDocument, expectedDonor: ProLayer, count: Int): Boolean {
            if (document.layers.size != 4 || document.layerTree != tree || document.layers[0] != lower ||
                document.layers[1] != expectedDonor || document.layers[3] != upper) return false
            val current = document.layers[2]
            return current.copy(authoredClone = null, authoredHeal = null) == target &&
                (if (healing) current.authoredClone == null else current.authoredHeal == null) &&
                optionalRecord(document)?.recipe?.operations?.size == count
        }
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            fun committed(document: ProDocument, retained: ProWorkspaceSession): Boolean =
                owns(document) && retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            rule.waitUntil(15_000) { committed(work.document.value, work.session.value) }
            return snapshot(work).also {
                assertTrue("One owned repair or mask commit", committed(it.document, it.session))
                assertEquals(target.layerId, it.document.layers[2].layerId)
            }
        }
        fun assertUnchanged(before: Snapshot) {
            val actual = snapshot(work)
            assertEquals(before.document, actual.document)
            assertEquals(before.session.history, actual.session.history)
            assertEquals(before.session.contentRevision, actual.session.contentRevision)
            assertEquals(before.session.sourceRevision, actual.session.sourceRevision)
            assertEquals(before.session.selectedLayer, actual.session.selectedLayer)
            assertEquals(before.session.saveTarget, actual.session.saveTarget)
        }
        fun selectLayer(index: Int) {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-$index")
            rule.onNodeWithTag("pro-layer-$index").assertIsSelected()
            rule.waitUntil(15_000) { work.session.value.selectedLayer == index }
        }
        fun openRepair() {
            selectLayer(2)
            rule.openProTool("Repair")
            tag(if (healing) "pro-sampled-heal" else "pro-continuous-clone")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsEnabled()
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-" + sampling.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + sampling.name.lowercase()).assertIsSelected()
            if (!healing) tag("pro-clone-donor-fixed")
        }
        fun arm() {
            tapCanvas(47.5f, 20.5f)
            waitText(if (healing) "Drag on the photo to heal with this texture donor."
                else "Drag on the photo to clone. Each stroke uses this donor.")
        }
        fun stroke(fromX: Float, toX: Float, y: Float) = canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge),
                center + Offset((toX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge), durationMillis = 350)
        }
        fun assertGray(expected: Int, actual: Int, label: String = "Gray pixel", tolerance: Double = 1.0) {
            assertEquals(label, 255, Color.alpha(actual))
            for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                assertEquals(label, expected.toDouble(), channel.toDouble(), tolerance)
            }
        }

        fun alphaFor(maskInverted: Boolean) = if (maskInverted) inverseMaskAlpha else normalMaskAlpha
        fun expectedModePixel(
            alpha: IntArray, x: Int, y: Int, sampledBelow: Boolean, healed: Boolean = healing
        ): Int {
            fun stack(column: Int, row: Int): Double {
                val coverage = alpha[row * EDGE + column] / 255.0
                val texture = if (row in 19..21) 200.0 else 100.0
                val fallback = if (row in 19..21) 50.0 else 200.0
                val currentBelow = fallback + (texture - fallback) * coverage
                return if (sampledBelow) currentBelow else .6 * currentBelow + 56.0
            }
            val value = stack(x, y)
            val expected = if (!healed) value else {
                var total = 0.0
                for (row in y - 2..y + 2) for (column in x - 2..x + 2) total += stack(column, row)
                80.0 + value - total / 25.0
            }
            return Math.round(expected).toInt().coerceIn(0, 255)
        }
        fun firstSupport(x: Int, y: Int) = x in 17..34 && y in 45..51
        fun secondSupport(x: Int, y: Int) = x in 37..54 && y in 53..59
        fun assertField(pixels: IntArray, maskInverted: Boolean, first: Boolean, second: Boolean = false) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val pixel = pixels[y * EDGE + x]
                assertEquals("Opaque fallback at $x,$y", 255, Color.alpha(pixel))
                if (y >= 34 && !(first && firstSupport(x, y)) && !(second && secondSupport(x, y))) {
                    assertEquals("Unrepaired target at $x,$y", gray(80), pixel)
                }
            }
            val alpha = alphaFor(maskInverted)
            for (y in 2..29) for (x in 2..61) {
                assertGray(expectedModePixel(alpha, x, y, sampledBelow = false, healed = false),
                    pixels[y * EDGE + x], "Live independent Lasso field at $x,$y", 3.0)
            }
        }
        fun donorPixel(operation: ProCloneOperation, x: Int, y: Int): Int {
            val region = operation.donor.ref.region
            return operation.donor.copyPixels()[(y - region.top) * region.width + x - region.left]
        }
        fun assertDonor(operation: ProCloneOperation, maskInverted: Boolean, donorRow: Int = 20) {
            val region = operation.donor.ref.region
            assertEquals(43, region.left)
            assertEquals(donorRow - 4, region.top)
            assertEquals(9, region.height)
            assertTrue("The edge and independent mode witnesses remain in the captured footprint",
                region.left + region.width in 56..62)
            assertTrue("The complete 5 x 5 source neighborhood stays inside the 64 x 32 donor",
                region.left - 2 >= 0 && region.left + region.width + 2 <= EDGE &&
                    region.top - 2 >= 0 && region.top + region.height + 2 <= 32)
            val pixels = operation.donor.copyPixels()
            assertEquals(region.width * region.height, pixels.size)
            val alpha = alphaFor(maskInverted)
            // Fixed before runtime: at most one level each for mask premultiplication, opaque
            // fallback and translucent overlay. Heal adds the center and local-mean errors.
            // Final rounding/clamping cannot enlarge these integral bounds. Frozen arrays stay exact.
            val tolerance = if (healing) 6 else 3
            for (row in 0 until region.height) for (column in 0 until region.width) {
                val x = region.left + column
                val y = region.top + row
                val pixel = pixels[row * region.width + column]
                assertEquals(Color.red(pixel), Color.green(pixel))
                assertEquals(Color.red(pixel), Color.blue(pixel))
                assertGray(expectedModePixel(alpha, x, y, sampledBelow = below), pixel,
                    "Independent stored Lasso donor at $x,$y", tolerance.toDouble())
            }
            val expectedBelow = expectedModePixel(alpha, 55, donorRow, sampledBelow = true)
            val expectedVisible = expectedModePixel(alpha, 55, donorRow, sampledBelow = false)
            assertTrue("Below and Visible predictions have disjoint intervals",
                kotlin.math.abs(expectedBelow - expectedVisible) > 2 * tolerance)
            assertGray(if (below) expectedBelow else expectedVisible, donorPixel(operation, 55, donorRow),
                "Independent sampled mode at 55,$donorRow", tolerance.toDouble())
            val expectedLasso = expectedModePixel(alpha, 54, donorRow, sampledBelow = below)
            val rectangle = if (maskInverted) rectangleInverseAlpha else rectangleAlpha
            val expectedRectangle = expectedModePixel(rectangle, 54, donorRow, sampledBelow = below)
            assertTrue("An off-axis bounding-rectangle donor cannot satisfy the Lasso prediction",
                kotlin.math.abs(expectedLasso - expectedRectangle) > 2 * tolerance)
        }
        fun assertStrokeMap(operation: ProCloneOperation, x: Float, y: Float, donorY: Float = 20.5f) {
            val first = operation.stroke.destination.points.first()
            assertEquals(47.5f / EDGE, operation.stroke.donor.x, .00001f)
            assertEquals(donorY / EDGE, operation.stroke.donor.y, .00001f)
            assertEquals(x / EDGE, first.x, .00001f)
            assertEquals(y / EDGE, first.y, .00001f)
            assertEquals(.04f, operation.stroke.destination.radius, 0f)
            assertEquals(1f, operation.stroke.destination.hardness, 0f)
            assertEquals(255, operation.stroke.strength)
        }
        fun assertRepairWitnesses(
            pixels: IntArray, operation: ProCloneOperation, x: Int, y: Int, donorRow: Int = 20
        ) {
            // The stroke keeps one donor offset. The +/- one-row witnesses remain inside
            // full hardness, and the later same-column replacement changes only the source row.
            for ((sourceX, sourceY) in listOf(47 to donorRow - 1, 47 to donorRow,
                47 to donorRow + 1, 54 to donorRow, 55 to donorRow)) {
                val outputX = x + sourceX - 47
                val outputY = y + sourceY - donorRow
                assertGray(Color.red(donorPixel(operation, sourceX, sourceY)),
                    pixels[outputY * EDGE + outputX], "Decoded repair witness at $outputX,$outputY")
            }
        }
        fun assertSavedDonors(expected: ProDocument, actual: ProDocument) {
            val stored = optionalRecord(expected)
            assertEquals(stored, optionalRecord(actual))
            stored?.recipe?.operations?.forEachIndexed { index, operation ->
                assertArrayEquals(operation.donor.copyPixels(), record(actual).recipe.operations[index].donor.copyPixels())
            }
        }
        fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
            history("Undo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == before.document && retained.history.undo == before.session.history.undo &&
                    retained.history.redo.size == 1 && retained.history.redo.single().document == after.document &&
                    retained.contentRevision == after.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            }
            assertSavedDonors(before.document, work.document.value)
            assertArrayEquals(beforePixels, exportPng(work))
            history("Redo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == after.document && retained.history == after.session.history &&
                    retained.contentRevision == after.session.contentRevision + 2L &&
                    retained.sourceRevision == after.session.sourceRevision &&
                    retained.selectedLayer == after.session.selectedLayer &&
                    retained.saveTarget == after.session.saveTarget
            }
            assertSavedDonors(after.document, work.document.value)
            assertArrayEquals(afterPixels, exportPng(work))
        }

        // A soft mask and translucent Visible overlay cannot make a donor opaque without fallback.
        val translucent = baseline.copy(background = ProBackground.TRANSPARENT,
            layers = listOf(lower.copy(visible = false), donor, target, upper))
        assertTrue(ProMath.valid(translucent))
        assertNotNull(ProCloneStackSample.prepare(translucent, target, sampling, healing))
        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, translucent))
        reopenSaved(work)
        openRepair()
        arm()
        val beforeOpaque = snapshot(work)
        stroke(20.5f, 30.5f, 48.5f)
        waitText("Choose a fully opaque donor area in the sampled stack.")
        assertUnchanged(beforeOpaque)

        assertTrue(ProStore.save(work.context, work.name, baseline))
        reopenSaved(work)
        waitForEditableCanvas()
        val initialPixels = exportPng(work)
        assertField(initialPixels, maskInverted = inverted, first = false)
        openRepair()
        for (label in listOf("Brush radius · 4.0%", "Hardness · 100%", "Strength · 100%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        arm()
        val beforeSource = snapshot(work)
        try {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use {
                it.write(originals.getValue(donorUri) + byteArrayOf(7))
            }
            stroke(20.5f, 30.5f, 48.5f)
            waitText("Could not verify the sampled photo stack. This stroke was canceled.")
            assertUnchanged(beforeSource)
        } finally {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originals.getValue(donorUri)) }
        }
        arm()
        val beforeFirst = snapshot(work)
        assertEquals(2, beforeFirst.session.selectedLayer)
        stroke(20.5f, 30.5f, 48.5f)
        waitText(if (healing) "1 heal stroke" else "1 clone stroke")
        val captured = awaitCommit(beforeFirst) { ownedDocument(it, donor, 1) }
        val firstRecord = record(captured.document)
        val firstRepair = firstRecord.recipe.operations.single()
        assertEquals(armed.targetSource, firstRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
        assertEquals(sampling, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(.04f, firstRepair.stroke.destination.radius, 0f)
        assertEquals(1f, firstRepair.stroke.destination.hardness, 0f)
        assertEquals(255, firstRepair.stroke.strength)
        assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers[2]))
        assertStrokeMap(firstRepair, 20.5f, 48.5f)
        assertDonor(firstRepair, maskInverted = inverted)
        val frozenPixels = firstRepair.donor.copyPixels()
        val capturedPixels = exportPng(work)
        assertField(capturedPixels, maskInverted = inverted, first = true)
        assertRepairWitnesses(capturedPixels, firstRepair, 20, 48)
        assertTrue(initialPixels.indices.any { initialPixels[it] != capturedPixels[it] })
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { firstSupport(it % EDGE, it / EDGE) })
        undoRedo(beforeFirst, captured, initialPixels, capturedPixels)

        selectLayer(1)
        rule.openProTool("Mask")
        waitText("Layer mask · Freehand")
        val slider = rule.onNode(hasContentDescription("Adjust Feather") and
            SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertEquals(1f / EDGE, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        val invertChip = rule.onNodeWithText("Invert mask", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        if (inverted) invertChip.assertIsSelected()
        else invertChip.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        val beforeInvert = snapshot(work)
        assertEquals(1, beforeInvert.session.selectedLayer)
        invertChip.performTouchInput { click(center) }
        val expectedChanged = beforeInvert.document.copy(layers = listOf(
            lower, changedDonor, beforeInvert.document.layers[2], upper))
        val maskChanged = awaitCommit(beforeInvert) { it == expectedChanged }
        // DockChip exposes Selected only while active; its idle state omits the key.
        if (!inverted) invertChip.assertIsSelected()
        else invertChip.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        invertChip.assertIsEnabled()
        assertEquals(1f / EDGE, slider.performScrollTo().assertIsDisplayed().fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        assertTrue(ownedDocument(maskChanged.document, changedDonor, 1))
        assertEquals(beforeInvert.document.layerTree, maskChanged.document.layerTree)
        assertFalse("An Invert edit retires the armed graph without changing the tree",
            armed.ownsGraph(maskChanged.document, maskChanged.document.layers[2]))
        assertEquals(firstRecord, record(maskChanged.document))
        assertArrayEquals(frozenPixels, record(maskChanged.document).recipe.operations.single().donor.copyPixels())
        val changedPixels = exportPng(work)
        assertField(changedPixels, maskInverted = !inverted, first = true)
        assertRepairWitnesses(changedPixels, firstRepair, 20, 48)
        assertTrue(capturedPixels.indices.any { capturedPixels[it] != changedPixels[it] })
        for (index in capturedPixels.indices) {
            val x = index % EDGE
            val y = index / EDGE
            if (y >= 34 || firstSupport(x, y)) assertEquals("Frozen target at $x,$y",
                capturedPixels[index], changedPixels[index])
        }
        undoRedo(beforeInvert, maskChanged, capturedPixels, changedPixels)
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
        assertFalse(armed.ownsGraph(work.document.value, work.document.value.layers[2]))

        // Named reopen must preserve the original soft repair before any explicit donor change.
        saveNamed(work, maskChanged.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val frozenReopened = snapshot(work)
        assertEquals(maskChanged.document, frozenReopened.document)
        assertTrue(ownedDocument(frozenReopened.document, changedDonor, 1))
        assertEquals(firstRecord, record(frozenReopened.document))
        assertArrayEquals(frozenPixels, record(frozenReopened.document).recipe.operations.single().donor.copyPixels())
        assertArrayEquals(changedPixels, exportPng(work))
        assertFalse(armed.ownsGraph(frozenReopened.document, frozenReopened.document.layers[2]))

        openRepair()
        val beforeExplicit = snapshot(work)
        assertEquals(maskChanged.document, beforeExplicit.document)
        assertEquals(2, beforeExplicit.session.selectedLayer)
        val revised: Snapshot
        val revisedPixels: IntArray
        if (healing) {
            arm()
            assertUnchanged(beforeExplicit)
            stroke(40.5f, 50.5f, 56.5f)
            waitText("2 heal strokes")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, changedDonor, 2) &&
                    it.layers[2].authoredHeal?.recipe?.operations?.firstOrNull() == firstRepair
            }
            val operations = record(revised.document).recipe.operations
            val secondRepair = operations.last()
            assertEquals(firstRepair, operations.first())
            assertArrayEquals(frozenPixels, operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(sampling, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeExplicit.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertStrokeMap(secondRepair, 40.5f, 56.5f)
            assertDonor(secondRepair, maskInverted = !inverted)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, maskInverted = !inverted, first = true, second = true)
            assertRepairWitnesses(revisedPixels, firstRepair, 20, 48)
            assertRepairWitnesses(revisedPixels, secondRepair, 40, 56)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != changedPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != changedPixels[it] }
                .all { secondSupport(it % EDGE, it / EDGE) })
        } else {
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-" + firstRepair.id)
            waitText("Sample from · " + if (below) "Current and below" else "Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            tapCanvas(47.5f, 20.5f)
            waitText("Choose a different donor with room for the whole repair.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            // Same-position replacement is deliberately refused. The adjacent row stays in the
            // authored stripe and samples the edited Lasso without moving the destination.
            tapCanvas(47.5f, 21.5f)
            waitText("Previewing the replacement donor.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, changedDonor, 1) &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.id == firstRepair.id &&
                    it.layers[2].authoredClone?.recipe?.operations?.singleOrNull()?.donor?.ref?.sha256 != firstRepair.donor.ref.sha256
            }
            val replacement = record(revised.document).recipe.operations.single()
            assertEquals(firstRepair.id, replacement.id)
            assertEquals(firstRepair.sampling, replacement.sampling)
            assertEquals(firstRepair.stroke.destination, replacement.stroke.destination)
            assertEquals(firstRepair.donor.ref.target, replacement.donor.ref.target)
            assertEquals(beforeExplicit.session.contentRevision, replacement.donor.ref.contentRevision)
            assertNotEquals(firstRepair.donor.ref.sha256, replacement.donor.ref.sha256)
            assertStrokeMap(replacement, 20.5f, 48.5f, donorY = 21.5f)
            assertDonor(replacement, maskInverted = !inverted, donorRow = 21)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, maskInverted = !inverted, first = true)
            assertRepairWitnesses(revisedPixels, replacement, 20, 48, donorRow = 21)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != changedPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != changedPixels[it] }
                .all { firstSupport(it % EDGE, it / EDGE) })
        }

        val finalRecord = record(revised.document)
        val finalDonorPixels = finalRecord.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(firstRecord.source, finalRecord.source)
        assertEquals(firstRecord.target, finalRecord.target)
        assertEquals(2, revised.session.selectedLayer)
        assertEquals(beforeExplicit.session.saveTarget, revised.session.saveTarget)
        assertArrayEquals(frozenPixels, firstRepair.donor.copyPixels())
        undoRedo(beforeExplicit, revised, changedPixels, revisedPixels)
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record().recipe.operations[index].donor.copyPixels())
        }

        saveNamed(work, revised.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(2)
        val reopened = snapshot(work)
        assertEquals(revised.document, reopened.document)
        assertTrue(ownedDocument(reopened.document, changedDonor, if (healing) 2 else 1))
        assertEquals(2, reopened.session.selectedLayer)
        assertEquals(target.layerId, reopened.document.layers[2].layerId)
        assertEquals(donor.layerId, reopened.document.layers[1].layerId)
        assertEquals(changedDonor.mask, reopened.document.layers[1].mask)
        assertEquals(finalRecord, record(reopened.document))
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record(reopened.document).recipe.operations[index].donor.copyPixels())
        }
        if (healing) assertArrayEquals(frozenPixels, record(reopened.document).recipe.operations.first().donor.copyPixels())
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }


    @Test fun rootRectangleCloneBelow() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = false,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun rootRectangleCloneVisible() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = false,
            sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun rootRectangleHealBelow() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = true,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun rootRectangleHealVisible() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = true,
            sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun rootInvertedRectangleCloneBelow() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = false,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun rootInvertedRectangleCloneVisible() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = false,
            sampling = ProCloneSampling.VISIBLE, inverted = true)

    @Test fun rootInvertedRectangleHealBelow() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = true,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun rootInvertedRectangleHealVisible() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = true,
            sampling = ProCloneSampling.VISIBLE, inverted = true)

    @Test fun rootEllipseCloneBelow() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = false,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun rootEllipseCloneVisible() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = false,
            sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun rootEllipseHealBelow() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = true,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun rootEllipseHealVisible() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = true,
            sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun rootInvertedEllipseCloneBelow() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = false,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun rootInvertedEllipseCloneVisible() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = false,
            sampling = ProCloneSampling.VISIBLE, inverted = true)

    @Test fun rootInvertedEllipseHealBelow() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = true,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun rootInvertedEllipseHealVisible() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = true,
            sampling = ProCloneSampling.VISIBLE, inverted = true)

    @Test fun rootLassoCloneBelow() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = false,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun rootLassoCloneVisible() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = false,
            sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun rootLassoHealBelow() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = true,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false)

    @Test fun rootLassoHealVisible() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = true,
            sampling = ProCloneSampling.VISIBLE, inverted = false)

    @Test fun rootInvertedLassoCloneBelow() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = false,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun rootInvertedLassoCloneVisible() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = false,
            sampling = ProCloneSampling.VISIBLE, inverted = true)

    @Test fun rootInvertedLassoHealBelow() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = true,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = true)

    @Test fun rootInvertedLassoHealVisible() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = true,
            sampling = ProCloneSampling.VISIBLE, inverted = true)

    @Test fun rootTargetCloneBelow() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = false,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false, repairAtRoot = true)

    @Test fun rootTargetCloneVisible() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = false,
            sampling = ProCloneSampling.VISIBLE, inverted = false, repairAtRoot = true)

    @Test fun rootTargetHealBelow() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = true,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false, repairAtRoot = true)

    @Test fun rootTargetHealVisible() =
        verifyRootFeather(kind = ProSelectionKind.RECTANGLE, healing = true,
            sampling = ProCloneSampling.VISIBLE, inverted = false, repairAtRoot = true)

    @Test fun rootTargetEllipseCloneBelow() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = false,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false, repairAtRoot = true)

    @Test fun rootTargetEllipseCloneVisible() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = false,
            sampling = ProCloneSampling.VISIBLE, inverted = false, repairAtRoot = true)

    @Test fun rootTargetEllipseHealBelow() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = true,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false, repairAtRoot = true)

    @Test fun rootTargetEllipseHealVisible() =
        verifyRootFeather(kind = ProSelectionKind.ELLIPSE, healing = true,
            sampling = ProCloneSampling.VISIBLE, inverted = false, repairAtRoot = true)

    @Test fun rootTargetLassoCloneBelow() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = false,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false, repairAtRoot = true)

    @Test fun rootTargetLassoCloneVisible() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = false,
            sampling = ProCloneSampling.VISIBLE, inverted = false, repairAtRoot = true)

    @Test fun rootTargetLassoHealBelow() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = true,
            sampling = ProCloneSampling.CURRENT_AND_BELOW, inverted = false, repairAtRoot = true)

    @Test fun rootTargetLassoHealVisible() =
        verifyRootFeather(kind = ProSelectionKind.LASSO, healing = true,
            sampling = ProCloneSampling.VISIBLE, inverted = false, repairAtRoot = true)

    private fun verifyRootFeather(
        kind: ProSelectionKind, healing: Boolean, sampling: ProCloneSampling, inverted: Boolean,
        repairAtRoot: Boolean = false
    ) = withWork { work ->
        fun gray(value: Int) = Color.rgb(value, value, value)
        val below = sampling == ProCloneSampling.CURRENT_AND_BELOW
        val donorAbove = !repairAtRoot && !below
        val donorIndex = if (donorAbove) 2 else 1
        val targetIndex = if (donorAbove) 1 else 2
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE, EDGE / 2)
        val lowerUri = photo(work, size) { if (it in 19..21) gray(50) else gray(200) }
        val donorUri = photo(work, half) { if (it in 19..21) gray(200) else gray(100) }
        val targetUri = photo(work, size) { if (it < 32) Color.TRANSPARENT else gray(80) }
        val upperUri = photo(work, half) { gray(140) }
        val originals = listOf(lowerUri, donorUri, targetUri, upperUri).associateWith(::bytes)
        val lower = ProImageGeometry.recordImport(
            ProLayer(lowerUri.toString(), name = "Lower fallback").withNewLayerId(), size)
        val plainDonor = ProImageGeometry.recordImport(
            ProLayer(donorUri.toString(), name = "Masked donor", y = .25f).withNewLayerId(), half)
        val geometry = when (kind) {
            ProSelectionKind.RECTANGLE -> ProSelection(kind,
                centerX = 28f / EDGE, centerY = 16.75f / EDGE, width = 39f / EDGE, height = 28.5f / EDGE)
            ProSelectionKind.ELLIPSE -> ProSelection(kind,
                centerX = 32.5f / EDGE, centerY = 12.5f / EDGE, width = 50f / EDGE, height = 20f / EDGE)
            ProSelectionKind.LASSO -> ProSelection(kind,
                centerX = 33f / EDGE, centerY = 16.75f / EDGE, width = 49f / EDGE, height = 28.5f / EDGE,
                points = listOf(BrushPoint(8.5f / EDGE, 2.5f / EDGE), BrushPoint(57.5f / EDGE, 5.5f / EDGE),
                    BrushPoint(40.5f / EDGE, 31f / EDGE), BrushPoint(12.5f / EDGE, 25.5f / EDGE)))
            else -> error("This root-donor fixture covers native Rectangle, Ellipse and Freehand.")
        }.copy(feather = 1f / EDGE, inverted = inverted)
        val mask = ProToolMath.applySelection(geometry, plainDonor, canvasAspect = 1f)
        val donor = plainDonor.copy(mask = mask)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Repair target").withNewLayerId(), size)
        val upper = ProImageGeometry.recordImport(
            ProLayer(upperUri.toString(), name = "Upper overlay", y = .25f, opacity = .4f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val group = ProLayerNode.Group(UUID.randomUUID().toString(),
            if (repairAtRoot) "Independent Group" else "Target Group",
            listOf(node(if (repairAtRoot) lower else target)))
        val tree = ProLayerTree(if (repairAtRoot) listOf(group, node(donor), node(target), node(upper))
            else if (donorAbove) listOf(node(lower), group, node(donor), node(upper))
            else listOf(node(lower), node(donor), group, node(upper)))
        val baseline = ProDocument(if (donorAbove) listOf(lower, target, donor, upper)
            else listOf(lower, donor, target, upper), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree)
        fun replacing(document: ProDocument, layer: ProLayer) =
            document.copy(layers = document.layers.map { if (it.layerId == layer.layerId) layer else it })
        fun expectedTree(mode: ProCloneSampling) = if (mode == ProCloneSampling.VISIBLE) tree
            else ProLayerTree(if (repairAtRoot) listOf(group, node(donor), node(target))
                else if (donorAbove) listOf(node(lower), group) else listOf(node(lower), node(donor), group))
        fun expectedParticipants(mode: ProCloneSampling) = if (mode == ProCloneSampling.VISIBLE) baseline.layers
            else if (donorAbove) listOf(lower, target) else listOf(lower, donor, target)
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, sampling, healing))
            .verify(work.context) {}
        val participants = expectedParticipants(sampling)
        assertEquals(participants.map { it.layerId }, armed.document.layers.map { it.layerId })
        assertEquals(expectedTree(sampling), armed.document.layerTree)
        assertTrue(armed.ownsGraph(baseline, target))
        if (repairAtRoot) {
            assertEquals(group, armed.document.layerTree!!.node(group.id))
            assertTrue(armed.document.layerTree!!.roots.any { it.id == donor.layerId })
            assertTrue(armed.document.layerTree!!.roots.any { it.id == target.layerId })
            val groupAboveTarget = baseline.copy(layerTree = ProLayerTree(
                listOf(node(lower), node(donor), node(target), group.copy(children = listOf(node(upper))))))
            assertTrue(ProMath.valid(groupAboveTarget))
            assertNull("Below still refuses when its prefix excludes the only Group",
                ProCloneStackSample.prepare(groupAboveTarget, target, ProCloneSampling.CURRENT_AND_BELOW, healing))
            assertNotNull("Visible retains the independent Group above the root target",
                ProCloneStackSample.prepare(groupAboveTarget, target, ProCloneSampling.VISIBLE, healing))
        }
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }

        // Both polarities and all three native shapes keep placement and capacity boundaries.
        val unanchored = donor.copy(mask = mask.copy(anchor = null))
        val acceptedDonors = listOf(donor, unanchored, donor.copy(mask = mask.copy(inverted = !inverted)),
            donor.copy(mask = mask.copy(kind = ProSelectionKind.RECTANGLE, points = emptyList())),
            donor.copy(mask = mask.copy(kind = ProSelectionKind.ELLIPSE, points = emptyList())),
            donor.copy(mask = mask.copy(feather = .01f)), donor.copy(mask = mask.copy(feather = .2f)))
        for (accepted in acceptedDonors) {
            val document = replacing(baseline, accepted)
            assertTrue(ProMath.valid(document))
            assertTrue(ProRaster.supportsGroupComposition(document, size))
            assertNotNull(ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        if (repairAtRoot) {
            val admittedRootShapes = listOf(
                geometry.copy(kind = ProSelectionKind.ELLIPSE, points = emptyList()),
                ProSelection(ProSelectionKind.LASSO, centerX = 33f / EDGE, centerY = 16.75f / EDGE,
                    width = 49f / EDGE, height = 28.5f / EDGE, feather = 1f / EDGE,
                    points = listOf(BrushPoint(8.5f / EDGE, 2.5f / EDGE), BrushPoint(57.5f / EDGE, 5.5f / EDGE),
                        BrushPoint(40.5f / EDGE, 31f / EDGE), BrushPoint(12.5f / EDGE, 25.5f / EDGE))))
            for (shape in admittedRootShapes) for (inverse in listOf(false, true)) {
                val admitted = plainDonor.copy(mask = ProToolMath.applySelection(
                    shape.copy(inverted = inverse), plainDonor, canvasAspect = 1f))
                val document = replacing(baseline, admitted)
                assertTrue(ProMath.valid(document))
                assertTrue(ProRaster.supportsGroupComposition(document, size))
                for (mode in listOf(ProCloneSampling.CURRENT_AND_BELOW, ProCloneSampling.VISIBLE)) {
                    assertNotNull("Native root-target Feather: ${shape.kind}, inverse=$inverse, $mode",
                        ProCloneStackSample.prepare(document, target, mode, healing))
                }
            }
        }
        val precision = ProPrecisionTransform(skewX = .125)
        val refused = listOf(
            donor.copy(rotationDegrees = 90f),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(rotation = 90f))),
            donor.copy(mask = mask.copy(anchor = requireNotNull(mask.anchor).copy(precision = precision))),
            donor.copy(advancedPrecision = precision))
        for ((index, denied) in refused.withIndex()) {
            val document = replacing(baseline, denied)
            assertTrue("Valid refusal control $index", ProMath.valid(document))
            assertNull("Unsupported Feather control $index",
                ProCloneStackSample.prepare(document, target, sampling, healing))
        }
        val hardDonor = donor.copy(mask = mask.copy(feather = 0f))
        val changedDonor = donor.copy(mask = mask.copy(inverted = !inverted))
        assertNotNull(ProCloneStackSample.prepare(replacing(baseline, hardDonor), target, sampling, healing))
        val maskedTarget = target.copy(mask = ProToolMath.applySelection(geometry, target, 1f))
        assertNull(ProCloneStackSample.prepare(replacing(baseline, maskedTarget), maskedTarget, sampling, healing))

        // This independent Group participates even in the root target's Current-and-below scope.
        // Each admitted native Feather shape uses the same root-donor/root-target graph.
        val rootTarget = baseline.copy(layers = listOf(lower, donor, upper, target),
            layerTree = ProLayerTree(listOf(node(lower), node(donor),
                group.copy(children = listOf(node(upper))), node(target))))
        assertTrue(ProMath.valid(rootTarget))
        assertTrue(ProRaster.supportsGroupComposition(rootTarget, size))
        for (mode in listOf(ProCloneSampling.CURRENT_AND_BELOW, ProCloneSampling.VISIBLE)) {
            assertNotNull("An independent Group permits the bounded native root pair",
                ProCloneStackSample.prepare(rootTarget, target, mode, healing))
        }
        val outer = ProLayerNode.Group(UUID.randomUUID().toString(), "Outer Group", listOf(group))
        val nested = baseline.copy(layerTree = ProLayerTree(tree.roots.map { if (it.id == group.id) outer else it }))
        assertTrue(ProMath.valid(nested))
        if (repairAtRoot) {
            assertNull(ProCloneStackSample.prepare(nested, target, sampling, healing))
        } else {
            assertNotNull(ProCloneStackSample.prepare(nested, target, sampling, healing))
        }
        val softUpper = upper.copy(mask = ProToolMath.applySelection(geometry, upper, 1f))
        for (deniedUpper in listOf(
            softUpper.copy(rotationDegrees = 90f),
            softUpper.copy(mask = requireNotNull(softUpper.mask).copy(
                anchor = requireNotNull(softUpper.mask?.anchor).copy(rotation = 90f))),
            softUpper.copy(mask = requireNotNull(softUpper.mask).copy(
                anchor = requireNotNull(softUpper.mask?.anchor).copy(precision = precision))),
            softUpper.copy(advancedPrecision = precision))) {
            val document = replacing(baseline, deniedUpper)
            assertTrue(ProMath.valid(document))
            assertNotNull("The upper root is excluded from Current and below",
                ProCloneStackSample.prepare(document, target, ProCloneSampling.CURRENT_AND_BELOW, healing))
            assertNull("Visible retains the upper root's rotation and precision refusals",
                ProCloneStackSample.prepare(document, target, ProCloneSampling.VISIBLE, healing))
        }

        // These are metadata-only documents: no 1024/1700 pixel sources are allocated or decoded.
        fun budgetDocument(edge: Int, feather: Float): ProDocument {
            val native = ProPixelSize(edge, edge)
            val base = ProImageGeometry.recordImport(ProLayer(lowerUri.toString()).withNewLayerId(), native)
            val budgetDonor = base.copy(mask = ProToolMath.applySelection(
                geometry.copy(feather = feather), base, 1f))
            val budgetTarget = ProImageGeometry.recordImport(ProLayer(targetUri.toString()).withNewLayerId(), native)
            val budgetGroup = ProLayerNode.Group(UUID.randomUUID().toString(), "Budget Group",
                listOf(node(budgetDonor), node(budgetTarget)))
            return ProDocument(listOf(budgetDonor, budgetTarget), canvasSize = native,
                layerTree = ProLayerTree(listOf(budgetGroup)))
        }
        val within = budgetDocument(1024, 1f / EDGE)
        val over = budgetDocument(1700, 1f / EDGE)
        val hardWithin = budgetDocument(1700, 0f)
        for (document in listOf(within, over, hardWithin)) assertTrue(ProMath.valid(document))
        // One full Group plus the two full Feather surfaces: 12,582,912 < 32 MiB < 34,680,000 bytes.
        assertTrue(ProRaster.supportsGroupComposition(within, requireNotNull(within.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(within, within.layers.last(), sampling, healing))
        assertFalse(ProRaster.supportsGroupComposition(over, requireNotNull(over.canvasSize)))
        assertNull(ProCloneStackSample.prepare(over, over.layers.last(), sampling, healing))
        assertTrue(ProRaster.supportsGroupComposition(hardWithin, requireNotNull(hardWithin.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(hardWithin, hardWithin.layers.last(), sampling, healing))


        // Root Feather uses two full ARGB surfaces sequentially with the Group. At the
        // existing three-million-pixel limit that is 24,000,000 bytes, below 32 MiB.
        // These metadata controls allocate no large bitmap or replacement original.
        fun rootBudget(participantCount: Int): ProDocument {
            val native = ProPixelSize(1500, 2000)
            val photos = List(participantCount) {
                ProImageGeometry.recordImport(ProLayer(lowerUri.toString()).withNewLayerId(), native)
            }
            val donorPosition = if (repairAtRoot) 1 else 0
            val originalDonor = photos[donorPosition]
            val masked = originalDonor.copy(mask = ProToolMath.applySelection(geometry, originalDonor, native.aspect))
            val layers = photos.mapIndexed { index, layer -> if (index == donorPosition) masked else layer }
            val targetGroup = ProLayerNode.Group(UUID.randomUUID().toString(), "Native target",
                listOf(node(if (repairAtRoot) layers.first() else layers.last())))
            return ProDocument(layers, canvasSize = native,
                layerTree = ProLayerTree(if (repairAtRoot) listOf(targetGroup) + layers.drop(1).map(::node)
                    else layers.dropLast(1).map(::node) + targetGroup))
        }
        val nativeLimit = rootBudget(4)
        val participantLimit = rootBudget(5)
        val canvasOver = nativeLimit.copy(canvasSize = ProPixelSize(1500, 2001))
        assertEquals(3_000_000L, requireNotNull(nativeLimit.canvasSize).pixelCount)
        assertEquals(12_000_000L, nativeLimit.layers.sumOf { requireNotNull(it.sourceSize).pixelCount })
        assertEquals(15_000_000L, participantLimit.layers.sumOf { requireNotNull(it.sourceSize).pixelCount })
        for (document in listOf(nativeLimit, participantLimit, canvasOver)) {
            assertTrue(ProMath.valid(document))
            assertNotNull(ProAuthoredClone.basisFor(document.layers.last()))
        }
        assertTrue(ProRaster.supportsGroupComposition(nativeLimit, requireNotNull(nativeLimit.canvasSize)))
        assertNotNull(ProCloneStackSample.prepare(nativeLimit, nativeLimit.layers.last(), sampling, healing))
        assertNull("The sum of participating originals remains bounded at twelve million pixels",
            ProCloneStackSample.prepare(participantLimit, participantLimit.layers.last(), sampling, healing))
        assertNull("The native sampled canvas remains bounded at three million pixels",
            ProCloneStackSample.prepare(canvasOver, canvasOver.layers.last(), sampling, healing))

        // Independent native-mask oracle: literal artboard bounds and platform Canvas only.
        // No production selection, path, transform or raster helper supplies these expected alphas.
        fun maskAlpha(soft: Boolean, inverse: Boolean, boundingBox: Boolean = false,
            projected: Boolean = true): IntArray {
            val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
            try {
                val path = android.graphics.Path().apply {
                    val bounds = when (kind) {
                        ProSelectionKind.RECTANGLE -> android.graphics.RectF(8.5f, 2.5f, 47.5f, 31f)
                        ProSelectionKind.ELLIPSE -> android.graphics.RectF(7.5f, 2.5f, 57.5f, 22.5f)
                        else -> android.graphics.RectF(8.5f, 2.5f, 57.5f, 31f)
                    }
                    if (boundingBox || kind == ProSelectionKind.RECTANGLE) {
                        addRect(bounds, android.graphics.Path.Direction.CW)
                    } else if (kind == ProSelectionKind.ELLIPSE) {
                        addOval(bounds, android.graphics.Path.Direction.CW)
                    } else {
                        moveTo(8.5f, 2.5f)
                        lineTo(57.5f, 5.5f)
                        lineTo(40.5f, 31f)
                        lineTo(12.5f, 25.5f)
                        close()
                    }
                }
                // API29 draws a bare addRect through an integer Region. The anchored route
                // uses the fractional Path, even for an identity transform. Keep both native
                // routes in this literal oracle without production geometry helpers.
                if (kind == ProSelectionKind.RECTANGLE && projected) {
                    path.transform(android.graphics.Matrix())
                }
                if (soft) {
                    bitmap.eraseColor(if (inverse) Color.WHITE else Color.TRANSPARENT)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        maskFilter = android.graphics.BlurMaskFilter(1f, android.graphics.BlurMaskFilter.Blur.NORMAL)
                        if (inverse) blendMode = android.graphics.BlendMode.DST_OUT
                    }
                    android.graphics.Canvas(bitmap).drawPath(path, paint)
                } else {
                    bitmap.eraseColor(Color.TRANSPARENT)
                    android.graphics.Canvas(bitmap).apply {
                        if (inverse) clipOutPath(path) else clipPath(path)
                        drawColor(Color.WHITE)
                    }
                }
                val pixels = IntArray(EDGE * EDGE)
                bitmap.getPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                return IntArray(pixels.size) { Color.alpha(pixels[it]) }
            } finally { bitmap.recycle() }
        }
        val normalMaskAlpha = maskAlpha(soft = true, inverse = false)
        val inverseMaskAlpha = maskAlpha(soft = true, inverse = true)
        val hardNormalAlpha = maskAlpha(soft = false, inverse = false)
        val hardInverseAlpha = maskAlpha(soft = false, inverse = true)
        val rectangleAlpha = maskAlpha(soft = true, inverse = false, boundingBox = true)
        val rectangleInverseAlpha = maskAlpha(soft = true, inverse = true, boundingBox = true)
        val hardRectangleAlpha = maskAlpha(soft = false, inverse = false, boundingBox = true)
        val edge = 20 * EDGE + 47
        val offAxis = 20 * EDGE + 54
        val farField = 20 * EDGE + 61
        val inside: Int
        val outside: Int
        val hardInside: Int
        val hardOutside: Int
        when (kind) {
            ProSelectionKind.RECTANGLE -> {
                // The right edge is x = 47.5; whole neighboring cells straddle it.
                inside = 20 * EDGE + 46
                outside = 20 * EDGE + 48
                hardInside = inside
                hardOutside = outside
            }
            ProSelectionKind.ELLIPSE -> {
                fun ellipseQ(x: Double, y: Double) =
                    (x - 32.5) * (x - 32.5) / 625.0 + (y - 12.5) * (y - 12.5) / 100.0
                assertEquals(.9469, ellipseQ(48.0, 20.0), .0000001)
                assertEquals(1.0589, ellipseQ(47.0, 21.0), .0000001)
                assertEquals(1.0, ellipseQ(47.5, 20.5), .0000001)
                assertEquals(1.4144, ellipseQ(54.5, 20.5), .0000001)
                inside = 19 * EDGE + 47
                outside = 21 * EDGE + 47
                hardInside = inside
                hardOutside = outside
            }
            else -> {
                // The asymmetric contour's right edge is 3x + 2y = 183.5.
                fun rightEdge(x: Double, y: Double) = 3.0 * x + 2.0 * y
                assertEquals(183.5, rightEdge(57.5, 5.5), 0.0)
                assertEquals(183.5, rightEdge(40.5, 31.0), 0.0)
                assertTrue(rightEdge(48.0, 19.0) < 183.5)
                assertTrue(rightEdge(47.0, 22.0) > 183.5)
                assertEquals(183.5, rightEdge(47.5, 20.5), 0.0)
                assertTrue(rightEdge(54.0, 20.0) > 183.5)
                inside = 19 * EDGE + 47
                outside = 21 * EDGE + 47
                hardInside = 18 * EDGE + 47
                hardOutside = 22 * EDGE + 47
            }
        }
        assertEquals(255, hardNormalAlpha[hardInside])
        assertEquals(0, hardNormalAlpha[hardOutside])
        assertEquals(0, hardInverseAlpha[hardInside])
        assertEquals(255, hardInverseAlpha[hardOutside])
        for (index in listOf(inside, edge, outside)) {
            assertTrue("Native Feather softens both sides of the edge", normalMaskAlpha[index] in 1..254)
            assertTrue("Inverted Feather has partial coverage", inverseMaskAlpha[index] in 1..254)
        }
        assertTrue(normalMaskAlpha[inside] > normalMaskAlpha[outside])
        assertTrue(inverseMaskAlpha[inside] < inverseMaskAlpha[outside])
        if (kind != ProSelectionKind.RECTANGLE) {
            assertEquals(0, hardNormalAlpha[offAxis])
            assertEquals(255, hardInverseAlpha[offAxis])
            assertEquals(255, hardRectangleAlpha[offAxis])
            assertTrue("The off-axis sample is outside the actual contour", normalMaskAlpha[offAxis] < 128)
            assertTrue("Its bounding rectangle is a different donor", normalMaskAlpha[offAxis] < rectangleAlpha[offAxis])
            assertTrue("The inverted contour differs from its bounding rectangle",
                inverseMaskAlpha[offAxis] > rectangleInverseAlpha[offAxis])
        }
        if (repairAtRoot) {
            assertEquals(0, normalMaskAlpha[farField])
            assertEquals(255, inverseMaskAlpha[farField])
        }
        for (index in normalMaskAlpha.indices) {
            assertEquals("Complementary native polarity", 255.0,
                (normalMaskAlpha[index] + inverseMaskAlpha[index]).toDouble(), 1.0)
        }
        fun donorAlpha(layer: ProLayer): IntArray {
            val isolated = baseline.copy(layers = listOf(layer), background = ProBackground.TRANSPARENT,
                layerTree = ProLayerTree(listOf(node(layer))))
            val image = ProRaster.render(resolver, isolated, EDGE, EDGE, preview = false)
            try {
                val pixels = IntArray(EDGE * EDGE)
                image.getPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                return IntArray(pixels.size) { Color.alpha(pixels[it]) }
            } finally { image.recycle() }
        }
        fun donorFootprint(alpha: IntArray) = IntArray(alpha.size) { if (it / EDGE < 32) alpha[it] else 0 }
        val initialMaskAlpha = if (inverted) inverseMaskAlpha else normalMaskAlpha
        val changedMaskAlpha = if (inverted) normalMaskAlpha else inverseMaskAlpha
        assertArrayEquals("Literal root-mask oracle, clipped to the actual 64 x 32 source",
            donorFootprint(initialMaskAlpha), donorAlpha(donor))
        assertArrayEquals("Opposite polarity keeps the same root placement",
            donorFootprint(changedMaskAlpha), donorAlpha(changedDonor))
        val unanchoredMaskAlpha = if (kind == ProSelectionKind.RECTANGLE)
            maskAlpha(soft = true, inverse = inverted, projected = false) else initialMaskAlpha
        assertArrayEquals("An absent anchor keeps the platform's unprojected mask route",
            donorFootprint(unanchoredMaskAlpha), donorAlpha(unanchored))
        assertArrayEquals("Zero Feather obeys the independent hard root mask",
            donorFootprint(if (inverted) hardInverseAlpha else hardNormalAlpha), donorAlpha(hardDonor))

        fun optionalRecord(document: ProDocument): ProAuthoredClone? =
            if (healing) document.layers[targetIndex].authoredHeal else document.layers[targetIndex].authoredClone
        fun record(document: ProDocument = work.document.value) = requireNotNull(optionalRecord(document))
        fun ownedDocument(document: ProDocument, expectedDonor: ProLayer, count: Int): Boolean {
            if (document.layers.size != 4 || document.layerTree != tree || document.layers[0] != lower ||
                document.layers[donorIndex] != expectedDonor || document.layers[3] != upper) return false
            val current = document.layers[targetIndex]
            return current.copy(authoredClone = null, authoredHeal = null) == target &&
                (if (healing) current.authoredClone == null else current.authoredHeal == null) &&
                optionalRecord(document)?.recipe?.operations?.size == count
        }
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            fun committed(document: ProDocument, retained: ProWorkspaceSession): Boolean =
                owns(document) && retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            rule.waitUntil(15_000) { committed(work.document.value, work.session.value) }
            return snapshot(work).also {
                assertTrue("One owned repair or mask commit", committed(it.document, it.session))
                assertEquals(target.layerId, it.document.layers[targetIndex].layerId)
            }
        }
        fun assertUnchanged(before: Snapshot) {
            val actual = snapshot(work)
            assertEquals(before.document, actual.document)
            assertEquals(before.session.history, actual.session.history)
            assertEquals(before.session.contentRevision, actual.session.contentRevision)
            assertEquals(before.session.sourceRevision, actual.session.sourceRevision)
            assertEquals(before.session.selectedLayer, actual.session.selectedLayer)
            assertEquals(before.session.saveTarget, actual.session.saveTarget)
        }
        fun selectLayer(index: Int) {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-$index")
            rule.onNodeWithTag("pro-layer-$index").assertIsSelected()
            rule.waitUntil(15_000) { work.session.value.selectedLayer == index }
        }
        fun openRepair() {
            selectLayer(targetIndex)
            rule.openProTool("Repair")
            tag(if (healing) "pro-sampled-heal" else "pro-continuous-clone")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsEnabled()
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-" + sampling.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + sampling.name.lowercase()).assertIsSelected()
            if (!healing) tag("pro-clone-donor-fixed")
        }
        fun arm() {
            tapCanvas(47.5f, 20.5f)
            waitText(if (healing) "Drag on the photo to heal with this texture donor."
                else "Drag on the photo to clone. Each stroke uses this donor.")
        }
        fun stroke(fromX: Float, toX: Float, y: Float) = canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge),
                center + Offset((toX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge), durationMillis = 350)
        }
        fun assertGray(expected: Int, actual: Int, label: String = "Gray pixel", tolerance: Double = 1.0) {
            assertEquals(label, 255, Color.alpha(actual))
            for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                assertEquals(label, expected.toDouble(), channel.toDouble(), tolerance)
            }
        }

        fun alphaFor(maskInverted: Boolean) = if (maskInverted) inverseMaskAlpha else normalMaskAlpha
        fun expectedModePixel(
            alpha: IntArray, x: Int, y: Int, sampledBelow: Boolean, healed: Boolean = healing
        ): Int {
            fun stack(column: Int, row: Int): Double {
                val coverage = alpha[row * EDGE + column] / 255.0
                val texture = if (row in 19..21) 200.0 else 100.0
                val fallback = if (row in 19..21) 50.0 else 200.0
                // Above-Group roots are outside Current and below, regardless of their masks.
                if (sampledBelow && donorAbove) return fallback
                val contribution = fallback + (texture - fallback) * coverage
                return if (sampledBelow) contribution else .6 * contribution + 56.0
            }
            val value = stack(x, y)
            val expected = if (!healed) value else {
                var total = 0.0
                for (row in y - 2..y + 2) for (column in x - 2..x + 2) total += stack(column, row)
                80.0 + value - total / 25.0
            }
            return Math.round(expected).toInt().coerceIn(0, 255)
        }
        // At (61,20), normal coverage leaves the independent Group's stripe50.
        // Inverted coverage supplies donor200. The Visible overlay contributes upper140 at 40%.
        fun expectedFarField(maskInverted: Boolean, sampledBelow: Boolean): Int =
            if (maskInverted) { if (sampledBelow) 200 else 176 }
            else { if (sampledBelow) 50 else 86 }

        // Inspect both scoped renders, not only prepare(): the upper masked root must disappear
        // from Current and below and remain in Visible with its independent native geometry.
        for (mode in listOf(ProCloneSampling.CURRENT_AND_BELOW, ProCloneSampling.VISIBLE)) {
            val verified = requireNotNull(ProCloneStackSample.prepare(baseline, target, mode, healing))
                .verify(work.context) {}
            assertEquals(expectedParticipants(mode).map { it.layerId }, verified.document.layers.map { it.layerId })
            assertEquals(expectedTree(mode), verified.document.layerTree)
            assertTrue(verified.ownsGraph(baseline, target))
            assertEquals("Only the excluded upper donor may change without retiring this scope",
                mode == ProCloneSampling.CURRENT_AND_BELOW && donorAbove,
                verified.ownsGraph(replacing(baseline, changedDonor), target))
            val rendered = verified.render(work.context) {}
            try {
                val pixels = IntArray(EDGE * EDGE)
                rendered.getPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                for (y in 2..29) for (x in 2..61) {
                    assertGray(expectedModePixel(initialMaskAlpha, x, y,
                        sampledBelow = mode == ProCloneSampling.CURRENT_AND_BELOW, healed = false),
                        pixels[y * EDGE + x], "Independent root scope $mode at $x,$y", 3.0)
                }
                if (repairAtRoot) {
                    assertGray(expectedFarField(inverted, mode == ProCloneSampling.CURRENT_AND_BELOW),
                        pixels[farField], "Literal Group contribution in native $mode", 3.0)
                }
            } finally { rendered.recycle() }
            if (repairAtRoot) {
                val changedDocument = replacing(baseline, changedDonor)
                val changedRender = requireNotNull(
                    ProCloneStackSample.prepare(changedDocument, target, mode, healing))
                    .verify(work.context) {}.render(work.context) {}
                try {
                    assertGray(expectedFarField(!inverted, mode == ProCloneSampling.CURRENT_AND_BELOW),
                        changedRender.getPixel(61, 20), "Opposite-polarity Group contribution in native $mode", 3.0)
                } finally { changedRender.recycle() }
            }
        }

        fun firstSupport(x: Int, y: Int) = x in 17..34 && y in 45..51
        fun secondSupport(x: Int, y: Int) = x in 37..54 && y in 53..59
        fun assertField(pixels: IntArray, maskInverted: Boolean, first: Boolean, second: Boolean = false) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                val pixel = pixels[y * EDGE + x]
                assertEquals("Opaque fallback at $x,$y", 255, Color.alpha(pixel))
                if (y >= 34 && !(first && firstSupport(x, y)) && !(second && secondSupport(x, y))) {
                    assertEquals("Unrepaired target at $x,$y", gray(80), pixel)
                }
            }
            val alpha = alphaFor(maskInverted)
            for (y in 2..29) for (x in 2..61) {
                assertGray(expectedModePixel(alpha, x, y, sampledBelow = false, healed = false),
                    pixels[y * EDGE + x], "Live independent root-mask field at $x,$y", 3.0)
            }
            if (repairAtRoot) {
                assertGray(expectedFarField(maskInverted, sampledBelow = false),
                    pixels[farField], "Literal Group contribution in decoded output", 3.0)
            }
        }
        fun donorPixel(operation: ProCloneOperation, x: Int, y: Int): Int {
            val region = operation.donor.ref.region
            return operation.donor.copyPixels()[(y - region.top) * region.width + x - region.left]
        }
        fun assertDonor(operation: ProCloneOperation, maskInverted: Boolean, donorRow: Int = 20) {
            val region = operation.donor.ref.region
            assertEquals(43, region.left)
            assertEquals(donorRow - 4, region.top)
            assertEquals(9, region.height)
            assertTrue("The edge and independent mode witnesses remain in the captured footprint",
                region.left + region.width in 56..62)
            assertTrue("The complete 5 x 5 source neighborhood stays inside the 64 x 32 donor",
                region.left - 2 >= 0 && region.left + region.width + 2 <= EDGE &&
                    region.top - 2 >= 0 && region.top + region.height + 2 <= 32)
            val pixels = operation.donor.copyPixels()
            assertEquals(region.width * region.height, pixels.size)
            val alpha = alphaFor(maskInverted)
            // Fixed before runtime: at most one level each for mask premultiplication, opaque
            // fallback and translucent overlay. Heal adds the center and local-mean errors.
            // Final rounding/clamping cannot enlarge these integral bounds. Frozen arrays stay exact.
            val tolerance = if (healing) 6 else 3
            for (row in 0 until region.height) for (column in 0 until region.width) {
                val x = region.left + column
                val y = region.top + row
                val pixel = pixels[row * region.width + column]
                assertEquals(Color.red(pixel), Color.green(pixel))
                assertEquals(Color.red(pixel), Color.blue(pixel))
                assertGray(expectedModePixel(alpha, x, y, sampledBelow = below), pixel,
                    "Independent stored root donor at $x,$y", tolerance.toDouble())
            }
            val expectedBelow = expectedModePixel(alpha, 55, donorRow, sampledBelow = true)
            val expectedVisible = expectedModePixel(alpha, 55, donorRow, sampledBelow = false)
            if (repairAtRoot && kind == ProSelectionKind.RECTANGLE) {
                // Outside the normal Rectangle, the independent Group contributes stripe50,
                // rather than background255. Visible adds upper140 at 40%: .6 * 50 + 56 = 86.
                // Heal preserves the stripe contrast around target80 using the independent 5x5 mean.
                val literals = if (maskInverted) {
                    if (healing) 120 to 104 else 200 to 176
                } else {
                    if (healing) 20 to 44 else 50 to 86
                }
                assertEquals("Independent Group and sampling literal, Below", literals.first, expectedBelow)
                assertEquals("Independent Group and sampling literal, Visible", literals.second, expectedVisible)
            }
            assertTrue("Below and Visible predictions have disjoint intervals",
                kotlin.math.abs(expectedBelow - expectedVisible) > 2 * tolerance)
            assertGray(if (below) expectedBelow else expectedVisible, donorPixel(operation, 55, donorRow),
                "Independent sampled mode at 55,$donorRow", tolerance.toDouble())
            if (kind != ProSelectionKind.RECTANGLE) {
                val expectedShape = expectedModePixel(alpha, 54, donorRow, sampledBelow = below)
                val rectangle = if (maskInverted) rectangleInverseAlpha else rectangleAlpha
                val expectedRectangle = expectedModePixel(rectangle, 54, donorRow, sampledBelow = below)
                assertTrue("An off-axis bounding rectangle cannot satisfy the root-contour prediction",
                    kotlin.math.abs(expectedShape - expectedRectangle) > 2 * tolerance)
            }
        }
        fun assertStrokeMap(operation: ProCloneOperation, x: Float, y: Float, donorY: Float = 20.5f) {
            val first = operation.stroke.destination.points.first()
            assertEquals(47.5f / EDGE, operation.stroke.donor.x, .00001f)
            assertEquals(donorY / EDGE, operation.stroke.donor.y, .00001f)
            assertEquals(x / EDGE, first.x, .00001f)
            assertEquals(y / EDGE, first.y, .00001f)
            assertEquals(.04f, operation.stroke.destination.radius, 0f)
            assertEquals(1f, operation.stroke.destination.hardness, 0f)
            assertEquals(255, operation.stroke.strength)
        }
        fun assertRepairWitnesses(
            pixels: IntArray, operation: ProCloneOperation, x: Int, y: Int, donorRow: Int = 20
        ) {
            // The stroke keeps one donor offset. The +/- one-row witnesses remain inside
            // full hardness, and the later same-column replacement changes only the source row.
            val witnesses = if (kind == ProSelectionKind.RECTANGLE) listOf(
                46 to donorRow, 47 to donorRow, 48 to donorRow, 54 to donorRow, 55 to donorRow)
                else listOf(47 to donorRow - 1, 47 to donorRow, 47 to donorRow + 1, 54 to donorRow, 55 to donorRow)
            for ((sourceX, sourceY) in witnesses) {
                val outputX = x + sourceX - 47
                val outputY = y + sourceY - donorRow
                assertGray(Color.red(donorPixel(operation, sourceX, sourceY)),
                    pixels[outputY * EDGE + outputX], "Decoded repair witness at $outputX,$outputY")
            }
        }
        fun assertSavedDonors(expected: ProDocument, actual: ProDocument) {
            val stored = optionalRecord(expected)
            assertEquals(stored, optionalRecord(actual))
            stored?.recipe?.operations?.forEachIndexed { index, operation ->
                assertArrayEquals(operation.donor.copyPixels(), record(actual).recipe.operations[index].donor.copyPixels())
            }
        }
        fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
            history("Undo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == before.document && retained.history.undo == before.session.history.undo &&
                    retained.history.redo.size == 1 && retained.history.redo.single().document == after.document &&
                    retained.contentRevision == after.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            }
            assertSavedDonors(before.document, work.document.value)
            assertArrayEquals(beforePixels, exportPng(work))
            history("Redo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == after.document && retained.history == after.session.history &&
                    retained.contentRevision == after.session.contentRevision + 2L &&
                    retained.sourceRevision == after.session.sourceRevision &&
                    retained.selectedLayer == after.session.selectedLayer &&
                    retained.saveTarget == after.session.saveTarget
            }
            assertSavedDonors(after.document, work.document.value)
            assertArrayEquals(afterPixels, exportPng(work))
        }

        // A soft mask and translucent Visible overlay cannot make a donor opaque without fallback.
        val translucentLower = if (repairAtRoot) lower.copy(opacity = 0.5f) else lower.copy(visible = false)
        val translucent = replacing(baseline, translucentLower).copy(background = ProBackground.TRANSPARENT)
        assertTrue(ProMath.valid(translucent))
        assertNotNull(ProCloneStackSample.prepare(translucent, target, sampling, healing))
        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, translucent))
        reopenSaved(work)
        openRepair()
        arm()
        val beforeOpaque = snapshot(work)
        stroke(20.5f, 30.5f, 48.5f)
        waitText("Choose a fully opaque donor area in the sampled stack.")
        assertUnchanged(beforeOpaque)

        assertTrue(ProStore.save(work.context, work.name, baseline))
        reopenSaved(work)
        waitForEditableCanvas()
        val initialPixels = exportPng(work)
        assertField(initialPixels, maskInverted = inverted, first = false)
        openRepair()
        for (label in listOf("Brush radius · 4.0%", "Hardness · 100%", "Strength · 100%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        arm()
        val beforeSource = snapshot(work)
        try {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use {
                it.write(originals.getValue(donorUri) + byteArrayOf(7))
            }
            stroke(20.5f, 30.5f, 48.5f)
            waitText("Could not verify the sampled photo stack. This stroke was canceled.")
            assertUnchanged(beforeSource)
        } finally {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originals.getValue(donorUri)) }
        }
        arm()
        val beforeFirst = snapshot(work)
        assertEquals(targetIndex, beforeFirst.session.selectedLayer)
        stroke(20.5f, 30.5f, 48.5f)
        waitText(if (healing) "1 heal stroke" else "1 clone stroke")
        val captured = awaitCommit(beforeFirst) { ownedDocument(it, donor, 1) }
        val firstRecord = record(captured.document)
        val firstRepair = firstRecord.recipe.operations.single()
        assertEquals(armed.targetSource, firstRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
        assertEquals(sampling, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(.04f, firstRepair.stroke.destination.radius, 0f)
        assertEquals(1f, firstRepair.stroke.destination.hardness, 0f)
        assertEquals(255, firstRepair.stroke.strength)
        assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers[targetIndex]))
        assertStrokeMap(firstRepair, 20.5f, 48.5f)
        assertDonor(firstRepair, maskInverted = inverted)
        val frozenPixels = firstRepair.donor.copyPixels()
        val capturedPixels = exportPng(work)
        assertField(capturedPixels, maskInverted = inverted, first = true)
        assertRepairWitnesses(capturedPixels, firstRepair, 20, 48)
        assertTrue(initialPixels.indices.any { initialPixels[it] != capturedPixels[it] })
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { firstSupport(it % EDGE, it / EDGE) })
        undoRedo(beforeFirst, captured, initialPixels, capturedPixels)

        selectLayer(donorIndex)
        rule.openProTool("Mask")
        waitText("Layer mask · " + kind.label)
        val slider = rule.onNode(hasContentDescription("Adjust Feather") and
            SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertEquals(1f / EDGE, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        val invertChip = rule.onNodeWithText("Invert mask", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        if (inverted) invertChip.assertIsSelected()
        else invertChip.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        val beforeInvert = snapshot(work)
        assertEquals(donorIndex, beforeInvert.session.selectedLayer)
        invertChip.performTouchInput { click(center) }
        val expectedChanged = replacing(beforeInvert.document, changedDonor)
        val maskChanged = awaitCommit(beforeInvert) { it == expectedChanged }
        // DockChip exposes Selected only while active; its idle state omits the key.
        if (!inverted) invertChip.assertIsSelected()
        else invertChip.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        invertChip.assertIsEnabled()
        assertEquals(1f / EDGE, slider.performScrollTo().assertIsDisplayed().fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        assertTrue(ownedDocument(maskChanged.document, changedDonor, 1))
        assertEquals(beforeInvert.document.layerTree, maskChanged.document.layerTree)
        assertFalse("An Invert edit retires the armed graph without changing the tree",
            armed.ownsGraph(maskChanged.document, maskChanged.document.layers[targetIndex]))
        assertEquals(firstRecord, record(maskChanged.document))
        assertArrayEquals(frozenPixels, record(maskChanged.document).recipe.operations.single().donor.copyPixels())
        val changedPixels = exportPng(work)
        assertField(changedPixels, maskInverted = !inverted, first = true)
        assertRepairWitnesses(changedPixels, firstRepair, 20, 48)
        assertTrue(capturedPixels.indices.any { capturedPixels[it] != changedPixels[it] })
        for (index in capturedPixels.indices) {
            val x = index % EDGE
            val y = index / EDGE
            if (y >= 34 || firstSupport(x, y)) assertEquals("Frozen target at $x,$y",
                capturedPixels[index], changedPixels[index])
        }
        undoRedo(beforeInvert, maskChanged, capturedPixels, changedPixels)
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
        assertFalse(armed.ownsGraph(work.document.value, work.document.value.layers[targetIndex]))

        // Named reopen must preserve the original soft repair before any explicit donor change.
        saveNamed(work, maskChanged.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(targetIndex)
        val frozenReopened = snapshot(work)
        assertEquals(maskChanged.document, frozenReopened.document)
        assertTrue(ownedDocument(frozenReopened.document, changedDonor, 1))
        assertEquals(firstRecord, record(frozenReopened.document))
        assertArrayEquals(frozenPixels, record(frozenReopened.document).recipe.operations.single().donor.copyPixels())
        assertArrayEquals(changedPixels, exportPng(work))
        assertFalse(armed.ownsGraph(frozenReopened.document, frozenReopened.document.layers[targetIndex]))

        openRepair()
        val beforeExplicit = snapshot(work)
        assertEquals(maskChanged.document, beforeExplicit.document)
        assertEquals(targetIndex, beforeExplicit.session.selectedLayer)
        val revised: Snapshot
        val revisedPixels: IntArray
        if (healing) {
            arm()
            assertUnchanged(beforeExplicit)
            stroke(40.5f, 50.5f, 56.5f)
            waitText("2 heal strokes")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, changedDonor, 2) &&
                    it.layers[targetIndex].authoredHeal?.recipe?.operations?.firstOrNull() == firstRepair
            }
            val operations = record(revised.document).recipe.operations
            val secondRepair = operations.last()
            assertEquals(firstRepair, operations.first())
            assertArrayEquals(frozenPixels, operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(sampling, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeExplicit.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertStrokeMap(secondRepair, 40.5f, 56.5f)
            assertDonor(secondRepair, maskInverted = !inverted)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, maskInverted = !inverted, first = true, second = true)
            assertRepairWitnesses(revisedPixels, firstRepair, 20, 48)
            assertRepairWitnesses(revisedPixels, secondRepair, 40, 56)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != changedPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != changedPixels[it] }
                .all { secondSupport(it % EDGE, it / EDGE) })
        } else {
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-" + firstRepair.id)
            waitText("Sample from · " + if (below) "Current and below" else "Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            tapCanvas(47.5f, 20.5f)
            waitText("Choose a different donor with room for the whole repair.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            // Same-position replacement is deliberately refused. The adjacent row stays in the
            // authored stripe and samples the edited root mask without moving the destination.
            tapCanvas(47.5f, 21.5f)
            waitText("Previewing the replacement donor.")
            assertUnchanged(beforeExplicit)
            assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, changedDonor, 1) &&
                    it.layers[targetIndex].authoredClone?.recipe?.operations?.singleOrNull()?.id == firstRepair.id &&
                    it.layers[targetIndex].authoredClone?.recipe?.operations?.singleOrNull()?.donor?.ref?.sha256 != firstRepair.donor.ref.sha256
            }
            val replacement = record(revised.document).recipe.operations.single()
            assertEquals(firstRepair.id, replacement.id)
            assertEquals(firstRepair.sampling, replacement.sampling)
            assertEquals(firstRepair.stroke.destination, replacement.stroke.destination)
            assertEquals(firstRepair.donor.ref.target, replacement.donor.ref.target)
            assertEquals(beforeExplicit.session.contentRevision, replacement.donor.ref.contentRevision)
            assertNotEquals(firstRepair.donor.ref.sha256, replacement.donor.ref.sha256)
            assertStrokeMap(replacement, 20.5f, 48.5f, donorY = 21.5f)
            assertDonor(replacement, maskInverted = !inverted, donorRow = 21)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, maskInverted = !inverted, first = true)
            assertRepairWitnesses(revisedPixels, replacement, 20, 48, donorRow = 21)
            assertTrue(revisedPixels.indices.any { revisedPixels[it] != changedPixels[it] })
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != changedPixels[it] }
                .all { firstSupport(it % EDGE, it / EDGE) })
        }

        val finalRecord = record(revised.document)
        val finalDonorPixels = finalRecord.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(firstRecord.source, finalRecord.source)
        assertEquals(firstRecord.target, finalRecord.target)
        assertEquals(targetIndex, revised.session.selectedLayer)
        assertEquals(beforeExplicit.session.saveTarget, revised.session.saveTarget)
        assertArrayEquals(frozenPixels, firstRepair.donor.copyPixels())
        undoRedo(beforeExplicit, revised, changedPixels, revisedPixels)
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record().recipe.operations[index].donor.copyPixels())
        }

        saveNamed(work, revised.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectLayer(targetIndex)
        val reopened = snapshot(work)
        assertEquals(revised.document, reopened.document)
        assertTrue(ownedDocument(reopened.document, changedDonor, if (healing) 2 else 1))
        assertEquals(targetIndex, reopened.session.selectedLayer)
        assertEquals(target.layerId, reopened.document.layers[targetIndex].layerId)
        assertEquals(donor.layerId, reopened.document.layers[donorIndex].layerId)
        assertEquals(changedDonor.mask, reopened.document.layers[donorIndex].mask)
        assertEquals(finalRecord, record(reopened.document))
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record(reopened.document).recipe.operations[index].donor.copyPixels())
        }
        if (healing) assertArrayEquals(frozenPixels, record(reopened.document).recipe.operations.first().donor.copyPixels())
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }


    @Test fun rotatedRootCloneVisible() = verifyRotatedRoot(healing = false)

    @Test fun rotatedRootHealVisible() = verifyRotatedRoot(healing = true)

    private fun verifyRotatedRoot(healing: Boolean) = withWork { work ->
        fun gray(value: Int) = Color.rgb(value, value, value)
        val size = ProPixelSize(EDGE, EDGE)
        val donorSize = ProPixelSize(32, 32)
        val targetUri = photo(work, size) { gray(80) }
        val donorUri = photo(work, donorSize) { if (it in 15..17) gray(200) else gray(100) }
        val originals = listOf(targetUri, donorUri).associateWith(::bytes)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Grouped repair target").withNewLayerId(), size)
        val donor = ProImageGeometry.recordImport(
            ProLayer(donorUri.toString(), name = "Rotated root donor", x = .25f, y = .25f,
                scale = .5f, rotationDegrees = 90f).withNewLayerId(), donorSize)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Repair Group", listOf(node(target)))
        val tree = ProLayerTree(listOf(group, node(donor)))
        val baseline = ProDocument(listOf(target, donor), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree)
        val sampling = ProCloneSampling.VISIBLE
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, sampling, healing))
            .verify(work.context) {}
        assertEquals(baseline.layers.map { it.layerId }, armed.document.layers.map { it.layerId })
        assertEquals(tree, armed.document.layerTree)
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }
        // The upper root is excluded from Below; it must not disable that otherwise valid scope.
        val below = requireNotNull(ProCloneStackSample.prepare(
            baseline, target, ProCloneSampling.CURRENT_AND_BELOW, healing)).verify(work.context) {}
        assertEquals(listOf(target.layerId), below.document.layers.map { it.layerId })
        assertEquals(ProLayerTree(listOf(group)), below.document.layerTree)
        assertTrue(below.ownsGraph(baseline, target))
        // Move the root below the target Group so it participates in both scopes.
        val rootBelow = baseline.copy(layers = listOf(donor, target),
            layerTree = ProLayerTree(listOf(node(donor), group)))
        assertTrue(ProMath.valid(rootBelow))
        assertNotNull(ProCloneStackSample.prepare(rootBelow, target, sampling, healing))
        assertNull(ProCloneStackSample.prepare(rootBelow, target, ProCloneSampling.CURRENT_AND_BELOW, healing))
        val rotatedTarget = target.copy(rotationDegrees = 90f)
        val targetRotation = baseline.copy(layers = listOf(rotatedTarget, donor))
        assertTrue(ProMath.valid(targetRotation))
        assertNull(ProCloneStackSample.prepare(targetRotation, rotatedTarget, sampling, healing))
        val fractional = baseline.copy(layers = listOf(target, donor.copy(x = .251f)))
        assertTrue(ProMath.valid(fractional))
        assertNull(ProCloneStackSample.prepare(fractional, target, sampling, healing))

        // Metadata-only admissions: no large bitmap is allocated by these budget controls.
        fun budgetPlan(count: Int, depth: Int): ProCloneStackSample? {
            val large = ProPixelSize(1700, 1700)
            val layers = List(count) { index ->
                ProImageGeometry.recordImport(ProLayer(targetUri.toString(),
                    rotationDegrees = if (index == 0) 0f else 90f).withNewLayerId(), large)
            }
            var ancestors: List<ProLayerNode> = listOf(node(layers.first()))
            repeat(depth) {
                ancestors = listOf(ProLayerNode.Group(UUID.randomUUID().toString(), "Budget Group", ancestors))
            }
            val document = ProDocument(layers, canvasSize = large,
                layerTree = ProLayerTree(ancestors + layers.drop(1).map(::node)))
            return ProCloneStackSample.prepare(document, layers.first(), sampling, healing)
        }
        assertNotNull(budgetPlan(4, 2)) // 11.56 MP participants; 23.12 MB Group scratch.
        assertNull(budgetPlan(5, 2)) // 14.45 MP exceeds the unchanged 12 MP participant limit.
        assertNull(budgetPlan(2, 3)) // 34.68 MB exceeds the unchanged 32 MiB Group scratch limit.

        fun record(document: ProDocument = work.document.value): ProAuthoredClone =
            requireNotNull(if (healing) document.layers[0].authoredHeal else document.layers[0].authoredClone)
        fun ownedRepair(document: ProDocument): Boolean {
            if (document.layers.size != 2 || document.layerTree != tree || document.layers[1] != donor) return false
            val current = document.layers[0]
            return current.copy(authoredClone = null, authoredHeal = null) == target &&
                (if (healing) current.authoredClone == null else current.authoredHeal == null) &&
                (if (healing) current.authoredHeal else current.authoredClone)?.recipe?.operations?.size == 1
        }
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            fun committed(document: ProDocument, retained: ProWorkspaceSession): Boolean =
                owns(document) && retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            rule.waitUntil(15_000) { committed(work.document.value, work.session.value) }
            return snapshot(work).also {
                assertTrue("One owned repair or rotation commit", committed(it.document, it.session))
                assertEquals(target.layerId, it.document.layers[0].layerId)
            }
        }
        fun selectLayer(index: Int) {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-$index")
            rule.onNodeWithTag("pro-layer-$index").assertIsSelected()
            rule.waitUntil(15_000) { work.session.value.selectedLayer == index }
        }
        fun arm() {
            tapCanvas(15.5f, 8.5f)
            waitText(if (healing) "Drag on the photo to heal with this texture donor."
                else "Drag on the photo to clone. Each stroke uses this donor.")
        }
        fun stroke() = canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((48.5f / EDGE - .5f) * edge, (36.5f / EDGE - .5f) * edge),
                center + Offset((48.5f / EDGE - .5f) * edge, (48.5f / EDGE - .5f) * edge),
                durationMillis = 350)
        }
        fun assertGray(expected: Int, actual: Int, label: String = "Gray pixel") {
            assertEquals(label, 255, Color.alpha(actual))
            for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                assertEquals(label, expected.toDouble(), channel.toDouble(), 1.0)
            }
        }
        fun support(x: Int, y: Int) = x in 45..51 && y in 33..51
        fun assertField(pixels: IntArray, rotated: Boolean, repaired: Boolean) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                assertEquals("Opaque artboard at $x,$y", 255, Color.alpha(pixels[y * EDGE + x]))
                // Native image-edge filtering is separate from the interior analytic witness.
                if (x in 30..33 && y < 34 || y in 30..33 && x < 34 || repaired && support(x, y)) continue
                val expected = if (x < 30 && y < 30) {
                    val stripe = if (rotated) x in 14..16 else y in 15..17
                    if (stripe) 200 else 100
                } else 80
                assertGray(expected, pixels[y * EDGE + x], "Root appearance at $x,$y rotated=$rotated")
            }
        }
        fun assertDonor(operation: ProCloneOperation) {
            val region = operation.donor.ref.region
            assertTrue(region.left >= 2 && region.left + region.width < 30)
            assertTrue(region.top >= 2 && region.top + region.height < 30)
            // Source rows15..17 rotate to artboard columns14..16. Heal uses target80 plus
            // the donor's five-column residual; these answers do not call the renderer.
            val healed = intArrayOf(80, 60, 40, 120, 120, 120, 40, 60, 80)
            val pixels = operation.donor.copyPixels()
            assertEquals(region.width * region.height, pixels.size)
            for (row in 0 until region.height) for (column in 0 until region.width) {
                val x = region.left + column
                val expected = if (healing) healed.getOrNull(x - 11) ?: 80
                    else if (x in 14..16) 200 else 100
                assertGray(expected, pixels[row * region.width + column], "Stored rotated donor at $x,$row")
            }
        }
        fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
            history("Undo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == before.document &&
                    retained.history.undo == before.session.history.undo &&
                    retained.history.redo.size == 1 && retained.history.redo.single().document == after.document &&
                    retained.contentRevision == after.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            }
            assertArrayEquals(beforePixels, exportPng(work))
            history("Redo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == after.document && retained.history == after.session.history &&
                    retained.contentRevision == after.session.contentRevision + 2L &&
                    retained.sourceRevision == after.session.sourceRevision &&
                    retained.selectedLayer == after.session.selectedLayer &&
                    retained.saveTarget == after.session.saveTarget
            }
            assertArrayEquals(afterPixels, exportPng(work))
        }

        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, baseline))
        reopenSaved(work)
        waitForEditableCanvas()
        val initialPixels = exportPng(work)
        assertField(initialPixels, rotated = true, repaired = false)
        // A wrong unrotated source gives100 and target-only sampling gives80, never200.
        assertGray(200, initialPixels[8 * EDGE + 15], "Rotated witness")
        assertGray(100, initialPixels[16 * EDGE + 8], "Complementary rotated witness")
        selectLayer(0)
        rule.openProTool("Repair")
        tag(if (healing) "pro-sampled-heal" else "pro-continuous-clone")
        rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsEnabled()
        rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
        tag("pro-clone-sample-visible")
        rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
        if (!healing) {
            tag("pro-clone-donor-fixed")
            rule.onNodeWithTag("pro-clone-donor-fixed").assertIsSelected()
        }
        for (label in listOf("Brush radius · 4.0%", "Hardness · 100%", "Strength · 100%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        arm()
        val beforeRefusal = snapshot(work)
        try {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use {
                it.write(originals.getValue(donorUri) + byteArrayOf(7))
            }
            stroke()
            waitText("Could not verify the sampled photo stack. This stroke was canceled.")
            val refused = snapshot(work)
            assertEquals(beforeRefusal.document, refused.document)
            assertEquals(beforeRefusal.session.history, refused.session.history)
            assertEquals(beforeRefusal.session.contentRevision, refused.session.contentRevision)
            assertEquals(beforeRefusal.session.sourceRevision, refused.session.sourceRevision)
            assertEquals(beforeRefusal.session.selectedLayer, refused.session.selectedLayer)
            assertEquals(beforeRefusal.session.saveTarget, refused.session.saveTarget)
        } finally {
            requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originals.getValue(donorUri)) }
        }
        arm()
        val beforeRepair = snapshot(work)
        assertEquals(0, beforeRepair.session.selectedLayer)
        stroke()
        waitText(if (healing) "1 heal stroke" else "1 clone stroke")
        val captured = awaitCommit(beforeRepair, ::ownedRepair)
        val frozenRecord = record(captured.document)
        val operation = frozenRecord.recipe.operations.single()
        assertEquals(armed.targetSource, frozenRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), frozenRecord.target)
        assertEquals(sampling, operation.sampling)
        assertNull(operation.stroke.alignedDestination)
        assertEquals(.04f, operation.stroke.destination.radius, 0f)
        assertEquals(1f, operation.stroke.destination.hardness, 0f)
        assertEquals(255, operation.stroke.strength)
        assertEquals(beforeRepair.session.contentRevision, operation.donor.ref.contentRevision)
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers[0]))
        assertDonor(operation)
        val frozenPixels = operation.donor.copyPixels()
        val repairedPixels = exportPng(work)
        assertField(repairedPixels, rotated = true, repaired = true)
        assertGray(if (healing) 120 else 200, repairedPixels[40 * EDGE + 48], "Repair center")
        assertTrue(initialPixels.indices.any { initialPixels[it] != repairedPixels[it] })
        assertTrue(initialPixels.indices.filter { initialPixels[it] != repairedPixels[it] }
            .all { support(it % EDGE, it / EDGE) })
        undoRedo(beforeRepair, captured, initialPixels, repairedPixels)

        selectLayer(1)
        rule.openProTool("Transform")
        tapText("Rotate", scroll = true)
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertEquals(90f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        val beforeRotation = snapshot(work)
        assertEquals(1, beforeRotation.session.selectedLayer)
        slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        val expected = beforeRotation.document.copy(layers = listOf(
            beforeRotation.document.layers[0], donor.copy(rotationDegrees = 0f)))
        val rotated = awaitCommit(beforeRotation) { it == expected }
        assertEquals(0f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        assertEquals(tree, rotated.document.layerTree)
        assertFalse("A donor placement edit retires the armed graph even with the same tree",
            armed.ownsGraph(rotated.document, rotated.document.layers[0]))
        assertEquals(frozenRecord, record(rotated.document))
        assertArrayEquals(frozenPixels, record(rotated.document).recipe.operations.single().donor.copyPixels())
        val changedPixels = exportPng(work)
        assertField(changedPixels, rotated = false, repaired = true)
        assertGray(100, changedPixels[8 * EDGE + 15], "Unrotated witness after real donor edit")
        assertGray(200, changedPixels[16 * EDGE + 8], "Complementary unrotated witness")
        assertGray(if (healing) 120 else 200, changedPixels[40 * EDGE + 48], "Frozen repair after donor edit")
        assertTrue(repairedPixels.indices.any { repairedPixels[it] != changedPixels[it] })
        for (index in repairedPixels.indices) {
            val x = index % EDGE
            val y = index / EDGE
            if (x >= 34 || y >= 34) assertEquals("Frozen pixels outside donor at $x,$y",
                repairedPixels[index], changedPixels[index])
            if (support(x, y)) assertEquals("Complete frozen repair at $x,$y", repairedPixels[index], changedPixels[index])
        }
        undoRedo(beforeRotation, rotated, repairedPixels, changedPixels)
        assertEquals(frozenRecord, record())
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())

        // Save while the old donor remains frozen after the real placement edit.
        saveNamed(work, expected)
        reopenSaved(work)
        waitForEditableCanvas()
        val reopened = snapshot(work)
        assertEquals(expected, reopened.document)
        assertEquals(0, reopened.session.selectedLayer)
        assertEquals(tree, reopened.document.layerTree)
        assertEquals(target.layerId, reopened.document.layers[0].layerId)
        assertEquals(frozenRecord, record(reopened.document))
        assertArrayEquals(frozenPixels, record(reopened.document).recipe.operations.single().donor.copyPixels())
        assertArrayEquals(changedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
    }

    @Test fun targetFxCloneBelow() =
        verifyTargetEffects(healing = false, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun targetFxCloneVisible() =
        verifyTargetEffects(healing = false, sampling = ProCloneSampling.VISIBLE)

    @Test fun targetFxHealBelow() =
        verifyTargetEffects(healing = true, sampling = ProCloneSampling.CURRENT_AND_BELOW)

    @Test fun targetFxHealVisible() =
        verifyTargetEffects(healing = true, sampling = ProCloneSampling.VISIBLE)

    private fun verifyTargetEffects(healing: Boolean, sampling: ProCloneSampling) = withWork { work ->
        fun gray(value: Int) = Color.rgb(value, value, value)
        val size = ProPixelSize(EDGE, EDGE)
        val half = ProPixelSize(EDGE, EDGE / 2)
        val lowerUri = photo(work, size) { if (it in 15..17) gray(200) else gray(100) }
        val targetUri = photo(work, size) { if (it < 32) Color.TRANSPARENT else gray(80) }
        val upperUri = photo(work, half) { if (it in 15..17) gray(115) else gray(140) }
        val originals = listOf(lowerUri, targetUri, upperUri).associateWith(::bytes)
        val lower = ProImageGeometry.recordImport(
            ProLayer(lowerUri.toString(), name = "Lower texture").withNewLayerId(), size)
        val target = ProImageGeometry.recordImport(
            ProLayer(targetUri.toString(), name = "Effect target").withNewLayerId(), size)
        val upper = ProImageGeometry.recordImport(
            ProLayer(upperUri.toString(), name = "Upper texture", y = .25f).withNewLayerId(), half)
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val groupId = UUID.randomUUID().toString()
        val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(invert))
        val group = ProLayerNode.Group(groupId, "Target effects",
            listOf(node(lower), node(target), node(upper)), opacity = .4f, effectStack = stack)
        fun tree(current: ProLayerNode.Group) = ProLayerTree(listOf(current))
        val baseline = ProDocument(listOf(lower, target, upper), background = ProBackground.WHITE,
            canvasSize = size, layerTree = tree(group))
        assertTrue(ProMath.valid(baseline))
        val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, sampling, healing))
            .verify(work.context) {}
        val below = sampling == ProCloneSampling.CURRENT_AND_BELOW
        val participants = if (below) listOf(lower, target) else listOf(lower, target, upper)
        assertEquals(participants.map { it.layerId }, armed.document.layers.map { it.layerId })
        assertEquals(tree(group.copy(children = participants.map(::node))), armed.document.layerTree)
        assertTrue(armed.ownsGraph(baseline, target))
        for (participant in armed.document.layers) {
            val original = originals.getValue(Uri.parse(participant.uri))
            val identity = requireNotNull(participant.originalIdentity)
            assertEquals(original.size.toLong(), identity.bytes)
            assertEquals(participant.sourceSize, identity.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, identity.sha256)
        }

        fun record(document: ProDocument = work.document.value): ProAuthoredClone =
            requireNotNull(if (healing) document.layers[1].authoredHeal else document.layers[1].authoredClone)
        fun ownedDocument(document: ProDocument, expectedTree: ProLayerTree, count: Int): Boolean {
            if (document.layers.size != 3 || document.layerTree != expectedTree ||
                document.layers[0] != lower || document.layers[2] != upper) return false
            val current = document.layers[1]
            return current.copy(authoredClone = null, authoredHeal = null) == target &&
                (if (healing) current.authoredClone == null else current.authoredHeal == null) &&
                (if (healing) current.authoredHeal else current.authoredClone)?.recipe?.operations?.size == count
        }
        fun awaitCommit(before: Snapshot, owns: (ProDocument) -> Boolean): Snapshot {
            fun committed(document: ProDocument, retained: ProWorkspaceSession): Boolean =
                owns(document) && retained.history.undo.size == before.session.history.undo.size + 1 &&
                    retained.history.undo.lastOrNull()?.document == before.document &&
                    retained.history.undo.dropLast(1) == before.session.history.undo &&
                    retained.history.redo.isEmpty() &&
                    retained.contentRevision == before.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            rule.waitUntil(15_000) { committed(work.document.value, work.session.value) }
            return snapshot(work).also {
                assertTrue("One owned repair or effect commit", committed(it.document, it.session))
                assertEquals(target.layerId, it.document.layers[1].layerId)
            }
        }
        fun selectTarget() {
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.onNodeWithTag("pro-layer-1").assertIsSelected()
            rule.waitUntil(15_000) {
                work.session.value.selectedLayer == 1 && work.document.value.layers[1].layerId == target.layerId
            }
        }
        fun openRepair() {
            selectTarget()
            rule.openProTool("Repair")
            tag(if (healing) "pro-sampled-heal" else "pro-continuous-clone")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsEnabled()
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-" + sampling.name.lowercase())
            rule.onNodeWithTag("pro-clone-sample-" + sampling.name.lowercase()).assertIsSelected()
            if (!healing) tag("pro-clone-donor-fixed")
        }
        fun arm() {
            tapCanvas(8.5f, 16.5f)
            waitText(if (healing) "Drag on the photo to heal with this texture donor."
                else "Drag on the photo to clone. Each stroke uses this donor.")
        }
        fun stroke(fromX: Float, toX: Float, y: Float) = canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((fromX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge),
                center + Offset((toX / EDGE - .5f) * edge, (y / EDGE - .5f) * edge), durationMillis = 350)
        }
        fun assertGray(expected: Int, actual: Int, label: String = "Gray pixel") {
            assertEquals(label, 255, Color.alpha(actual))
            for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                assertEquals(label, expected.toDouble(), channel.toDouble(), 1.0)
            }
        }
        fun firstSupport(x: Int, y: Int) = x in 23..41 && y in 45..51
        fun secondSupport(x: Int, y: Int) = x in 41..57 && y in 53..59
        fun assertField(pixels: IntArray, disabled: Boolean, first: Boolean, second: Boolean = false) {
            for (y in 0 until EDGE) for (x in 0 until EDGE) {
                assertEquals("Opaque artboard at $x,$y", 255, Color.alpha(pixels[y * EDGE + x]))
                if (y in 30..33 || first && firstSupport(x, y) || second && secondSupport(x, y)) continue
                // The complete document includes Upper in both sampling modes. Group alpha is 102/255.
                val expected = when {
                    y < 30 && y in 15..17 -> if (disabled) 199 else 209
                    y < 30 -> if (disabled) 209 else 199
                    else -> if (disabled) 185 else 223
                }
                assertGray(expected, pixels[y * EDGE + x], "Live Group at $x,$y disabled=$disabled")
            }
        }
        fun assertDonor(operation: ProCloneOperation, disabled: Boolean) {
            val region = operation.donor.ref.region
            // Keep the independent five-row Heal window clear of source and artboard boundaries.
            assertTrue(region.left >= 2 && region.left + region.width < 30)
            assertTrue(region.top >= 2 && region.top + region.height < 30)
            val stripe = if (disabled) { if (below) 233 else 199 } else { if (below) 175 else 209 }
            val field = if (disabled) { if (below) 193 else 209 } else { if (below) 215 else 199 }
            // Fixed analytic stripe answers: target tone 80 plus the donor's five-row residual.
            val healedRows = if (disabled) {
                if (below) intArrayOf(80, 72, 64, 96, 96, 96, 64, 72, 80)
                else intArrayOf(80, 82, 84, 76, 76, 76, 84, 82, 80)
            } else {
                if (below) intArrayOf(80, 88, 96, 64, 64, 64, 96, 88, 80)
                else intArrayOf(80, 78, 76, 84, 84, 84, 76, 78, 80)
            }
            val pixels = operation.donor.copyPixels()
            assertEquals(region.width * region.height, pixels.size)
            for (row in 0 until region.height) for (column in 0 until region.width) {
                val y = region.top + row
                val expected = if (healing) healedRows.getOrNull(y - 12) ?: 80
                    else if (y in 15..17) stripe else field
                assertGray(expected, pixels[row * region.width + column], "Stored donor at $column,$y disabled=$disabled")
            }
        }
        fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
            history("Undo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == before.document &&
                    retained.history.undo == before.session.history.undo &&
                    retained.history.redo.size == 1 && retained.history.redo.single().document == after.document &&
                    retained.contentRevision == after.session.contentRevision + 1L &&
                    retained.sourceRevision == before.session.sourceRevision &&
                    retained.selectedLayer == before.session.selectedLayer &&
                    retained.saveTarget == before.session.saveTarget
            }
            assertEquals(record(before.document), record())
            assertArrayEquals(beforePixels, exportPng(work))
            history("Redo")
            rule.waitUntil(15_000) {
                val retained = work.session.value
                work.document.value == after.document && retained.history == after.session.history &&
                    retained.contentRevision == after.session.contentRevision + 2L &&
                    retained.sourceRevision == after.session.sourceRevision &&
                    retained.selectedLayer == after.session.selectedLayer &&
                    retained.saveTarget == after.session.saveTarget
            }
            assertEquals(record(after.document), record())
            assertArrayEquals(afterPixels, exportPng(work))
        }

        assertTrue(work.name.length <= 28)
        assertTrue(ProStore.save(work.context, work.name, baseline))
        reopenSaved(work)
        waitForEditableCanvas()
        val initialPixels = exportPng(work)
        assertField(initialPixels, disabled = false, first = false)
        openRepair()
        for (label in listOf("Brush radius · 4.0%", "Hardness · 100%", "Strength · 100%")) {
            rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
        }
        arm()
        val beforeFirst = snapshot(work)
        assertEquals(1, beforeFirst.session.selectedLayer)
        stroke(26.5f, 38.5f, 48.5f)
        waitText(if (healing) "1 heal stroke" else "1 clone stroke")
        val captured = awaitCommit(beforeFirst) { ownedDocument(it, tree(group), 1) }
        val firstRecord = record(captured.document)
        val firstRepair = firstRecord.recipe.operations.single()
        assertEquals(armed.targetSource, firstRecord.source)
        assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
        assertEquals(sampling, firstRepair.sampling)
        assertNull(firstRepair.stroke.alignedDestination)
        assertEquals(.04f, firstRepair.stroke.destination.radius, 0f)
        assertEquals(1f, firstRepair.stroke.destination.hardness, 0f)
        assertEquals(255, firstRepair.stroke.strength)
        assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
        assertTrue(armed.ownsGraph(captured.document, captured.document.layers[1]))
        assertDonor(firstRepair, disabled = false)
        val frozenPixels = firstRepair.donor.copyPixels()
        val initialRepairCenter = if (healing) { if (below) 229 else 221 } else { if (below) 185 else 171 }
        val frozenRepairCenter = if (healing) { if (below) 179 else 187 } else { if (below) 223 else 237 }
        val freshRepairCenter = if (healing) { if (below) 191 else 183 } else { if (below) 246 else 233 }
        val capturedPixels = exportPng(work)
        assertField(capturedPixels, disabled = false, first = true)
        // The already-composed donor is stored in the child, then passes through live Invert again.
        assertGray(initialRepairCenter, capturedPixels[48 * EDGE + 28])
        assertTrue(initialPixels.indices.filter { initialPixels[it] != capturedPixels[it] }
            .all { firstSupport(it % EDGE, it / EDGE) })

        rule.openProTool("Layers")
        tag("pro-group-" + groupId)
        rule.openProTool("Effects")
        tag("pro-effect-instance-" + invert.id)
        val beforeEffect = snapshot(work)
        tag("pro-group-effect-toggle")
        val disabledStack = ProEffectStack(stack.owner, listOf(invert.copy(enabled = false)))
        val disabledTree = tree(group.copy(effectStack = disabledStack))
        val disabled = awaitCommit(beforeEffect) { it == beforeEffect.document.copy(layerTree = disabledTree) }
        assertTrue(ownedDocument(disabled.document, disabledTree, 1))
        assertFalse(armed.ownsGraph(disabled.document, disabled.document.layers[1]))
        assertEquals(firstRecord, record(disabled.document))
        assertArrayEquals(frozenPixels, record(disabled.document).recipe.operations.single().donor.copyPixels())
        val disabledPixels = exportPng(work)
        assertField(disabledPixels, disabled = true, first = true)
        // Live effect output changes without recapturing the saved donor.
        assertGray(frozenRepairCenter, disabledPixels[48 * EDGE + 28])
        assertGray(185, disabledPixels[56 * EDGE + 48])
        undoRedo(beforeEffect, disabled, capturedPixels, disabledPixels)
        assertArrayEquals(frozenPixels, record().recipe.operations.single().donor.copyPixels())
        assertFalse(armed.ownsGraph(work.document.value, work.document.value.layers[1]))

        openRepair()
        val beforeExplicit = snapshot(work)
        assertEquals(disabled.document, beforeExplicit.document)
        assertEquals(1, beforeExplicit.session.selectedLayer)
        val revised: Snapshot
        val revisedPixels: IntArray
        if (healing) {
            arm()
            stroke(44.5f, 54.5f, 56.5f)
            waitText("2 heal strokes")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, disabledTree, 2) &&
                    it.layers[1].authoredHeal?.recipe?.operations?.firstOrNull() == firstRepair
            }
            val operations = record(revised.document).recipe.operations
            val secondRepair = operations.last()
            assertEquals(firstRepair, operations.first())
            assertArrayEquals(frozenPixels, operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(sampling, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeExplicit.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertDonor(secondRepair, disabled = true)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, disabled = true, first = true, second = true)
            assertGray(frozenRepairCenter, revisedPixels[48 * EDGE + 28])
            assertGray(freshRepairCenter, revisedPixels[56 * EDGE + 48])
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != disabledPixels[it] }
                .all { secondSupport(it % EDGE, it / EDGE) })
        } else {
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-" + firstRepair.id)
            waitText("Sample from · " + if (below) "Current and below" else "Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            tapCanvas(10.5f, 16.5f)
            waitText("Previewing the replacement donor.")
            val preview = snapshot(work)
            assertEquals(beforeExplicit.document, preview.document)
            assertEquals(beforeExplicit.session.history, preview.session.history)
            assertEquals(beforeExplicit.session.contentRevision, preview.session.contentRevision)
            assertEquals(beforeExplicit.session.sourceRevision, preview.session.sourceRevision)
            assertEquals(beforeExplicit.session.selectedLayer, preview.session.selectedLayer)
            assertEquals(beforeExplicit.session.saveTarget, preview.session.saveTarget)
            assertArrayEquals(frozenPixels, record(preview.document).recipe.operations.single().donor.copyPixels())
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            revised = awaitCommit(beforeExplicit) {
                ownedDocument(it, disabledTree, 1) &&
                    it.layers[1].authoredClone?.recipe?.operations?.singleOrNull()?.id == firstRepair.id &&
                    it.layers[1].authoredClone?.recipe?.operations?.singleOrNull()?.donor?.ref?.sha256 != firstRepair.donor.ref.sha256
            }
            val replacement = record(revised.document).recipe.operations.single()
            assertEquals(firstRepair.id, replacement.id)
            assertEquals(firstRepair.sampling, replacement.sampling)
            assertEquals(firstRepair.stroke.destination, replacement.stroke.destination)
            assertEquals(firstRepair.donor.ref.target, replacement.donor.ref.target)
            assertEquals(beforeExplicit.session.contentRevision, replacement.donor.ref.contentRevision)
            assertNotEquals(firstRepair.donor.ref.sha256, replacement.donor.ref.sha256)
            assertDonor(replacement, disabled = true)
            revisedPixels = exportPng(work)
            assertField(revisedPixels, disabled = true, first = true)
            assertGray(freshRepairCenter, revisedPixels[48 * EDGE + 28])
            assertTrue(revisedPixels.indices.filter { revisedPixels[it] != disabledPixels[it] }
                .all { firstSupport(it % EDGE, it / EDGE) })
        }

        val finalRecord = record(revised.document)
        val finalDonorPixels = finalRecord.recipe.operations.map { it.donor.copyPixels() }
        assertEquals(firstRecord.source, finalRecord.source)
        assertEquals(firstRecord.target, finalRecord.target)
        assertEquals(1, revised.session.selectedLayer)
        assertEquals(beforeFirst.session.saveTarget, revised.session.saveTarget)
        assertArrayEquals(frozenPixels, firstRepair.donor.copyPixels())
        undoRedo(beforeExplicit, revised, disabledPixels, revisedPixels)
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record().recipe.operations[index].donor.copyPixels())
        }

        saveNamed(work, revised.document)
        reopenSaved(work)
        waitForEditableCanvas()
        selectTarget()
        val reopened = snapshot(work)
        assertEquals(revised.document, reopened.document)
        assertTrue(ownedDocument(reopened.document, disabledTree, if (healing) 2 else 1))
        assertEquals(1, reopened.session.selectedLayer)
        assertEquals(target.layerId, reopened.document.layers[1].layerId)
        assertEquals(finalRecord, record(reopened.document))
        finalDonorPixels.forEachIndexed { index, pixels ->
            assertArrayEquals(pixels, record(reopened.document).recipe.operations[index].donor.copyPixels())
        }
        if (healing) assertArrayEquals(frozenPixels, record(reopened.document).recipe.operations.first().donor.copyPixels())
        assertArrayEquals(revisedPixels, exportPng(work))
        originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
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
            rule.openProTool("Layers")
            tag("pro-layer-0")
            waitForEditableCanvas()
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

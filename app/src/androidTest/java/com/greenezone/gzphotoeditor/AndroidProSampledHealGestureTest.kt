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
import com.greenezone.gzphotoeditor.editor.ProCloneSampling
import com.greenezone.gzphotoeditor.editor.ProCloneStackSample
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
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
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProSampledHealGestureTest {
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

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
        val record get() = requireNotNull(layer.authoredHeal)
    }

    @Test fun sampledHealTransfersTextureWithoutMovingTheDonorColorAndReopens() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val original = snapshot(work)
        assertEquals(ProPixelSize(EDGE, EDGE), original.layer.sourceSize)
        assertEquals(gray(TARGET), canvasPixel(.69f, .5f))

        rule.openProTool("Repair")
        rule.onNodeWithTag("pro-sampled-heal").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        waitText("Tap the original photo to set a texture donor.")
        canvas.performTouchInput {
            val span = minOf(width, height).toFloat()
            click(center + Offset(-.30f * span, 0f))
        }
        waitText("Drag on the photo to heal with this texture donor.")
        drawStroke(.59f, .50f, .80f, .50f)
        rule.waitUntil(15_000) { work.document.value.layers.single().authoredHeal != null }
        waitText("1 heal stroke")
        val healed = snapshot(work)
        val operation = healed.record.recipe.operations.single()
        assertNull(healed.layer.authoredClone)
        assertTrue(healed.layer.retouches.isEmpty())
        assertEquals(original.layer.layerId, healed.record.target.layerId)
        assertEquals(original.layer.nativePlacementId, healed.record.target.placementId)
        assertEquals(original.layer.uri, healed.layer.uri)
        assertTrue(operation.stroke.destination.points.size > 2)
        assertEquals(original.session.history.undo.size + 1, healed.session.history.undo.size)
        assertEquals(original.document, healed.session.history.undo.last().document)
        assertEquals(original.session.contentRevision + 1L, healed.session.contentRevision)
        assertEquals(original.session.sourceRevision, healed.session.sourceRevision)
        rule.waitUntil(15_000) {
            canvasPixel(.625f, .5f) != gray(TARGET) || canvasPixel(.68f, .5f) != gray(TARGET)
        }

        val pixels = exportPng(work, owned, chooseFormat = true)
        val detail = (40..48).map { Color.red(pixels[32 * EDGE + it]) }
        // The donor's original dark stripes are 72/112. The destination gains texture
        // around its own original 176, and no pixel is replaced with a donor stripe.
        assertTrue(detail.all { it in 150..202 })
        assertTrue(detail.max() - detail.min() >= 12)
        assertTrue(detail.average() in 166.0..186.0)
        assertEquals(gray(TARGET), pixels[8 * EDGE + 44])
        for (row in 0 until EDGE) for (column in 0 until EDGE / 2) {
            assertEquals(gray(donorStripe(column)), pixels[row * EDGE + column])
        }
        assertArrayEquals(source, bytes(work.photo))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == original.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == healed.document }
        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(healed.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(24, wire.getInt("version"))
        val healRecipe = wire.getJSONArray("layers").getJSONObject(0).getJSONObject("authoredHeal")
        assertEquals(operation.id, healRecipe.getJSONArray("strokes").getJSONObject(0).getString("id"))
        healRecipe.getJSONArray("strokes").getJSONObject(0).put("sha256", "0".repeat(64))
        assertNull(ProStore.decode(wire.toString()))

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertEquals(operation.id, snapshot(work).record.recipe.operations.single().id)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(source, bytes(work.photo))
    }

    @Test fun sampledHealUsesARotatedIsolatedGroupDonorThroughNamedReopen() =
        withWork(inputPixels = IntArray(EDGE * EDGE) { gray(TARGET) }) { work, owned ->
            val donorSize = ProPixelSize(16, 32)
            val donorPixels = IntArray(donorSize.width * donorSize.height) { index ->
                gray(if (index / donorSize.width in 14..16) 160 else 60)
            }
            val donor = pngPhoto("rotated-donor", donorSize.width, donorSize.height, donorPixels).also { owned += it }
            val originals = listOf(work.photo, donor).associateWith(::bytes)
            val artboard = ProPixelSize(EDGE, EDGE)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Heal target").withNewLayerId(), artboard
            )
            val donorLayer = ProImageGeometry.recordImport(
                ProLayer(donor.toString(), name = "Rotated donor", x = .25f, scale = .5f,
                    rotationDegrees = 90f).withNewLayerId(), donorSize
            )
            val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Heal donor group",
                listOf(ProLayerNode.Layer(requireNotNull(donorLayer.layerId))), opacity = .5f)
            val baseline = ProDocument(listOf(target, donorLayer), background = ProBackground.TRANSPARENT,
                canvasSize = artboard, layerTree = ProLayerTree(listOf(
                    ProLayerNode.Layer(requireNotNull(target.layerId)), group)))

            fun openNamed(expected: ProDocument) {
                val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
                assertEquals(expected, saved.content.document)
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
                }
                waitForEditableCanvas()
            }

            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }

            fun assertGray(expected: Int, actual: Int) {
                assertEquals(255, Color.alpha(actual))
                for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                    assertEquals(expected.toDouble(), channel.toDouble(), 1.0)
                }
            }

            assertTrue(ProStore.save(work.context, work.name, baseline))
            openNamed(baseline)
            val beforePixels = exportPng(work, owned, chooseFormat = true)
            // The 90-degree turn puts source rows 14..16 in artboard columns 15..17.
            // At half group opacity, the 60/160 donor levels become 118/168 over the target's 176.
            assertGray(118, beforePixels[32 * EDGE + 14])
            assertGray(168, beforePixels[32 * EDGE + 16])
            assertGray(118, beforePixels[32 * EDGE + 18])
            assertEquals(gray(TARGET), beforePixels[22 * EDGE + 16])
            assertEquals(gray(TARGET), beforePixels[32 * EDGE + 48])

            rule.openProTool("Layers")
            tag("pro-layer-0")
            rule.openProTool("Repair")
            tag("pro-sampled-heal")
            tag("pro-clone-sample-visible")
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                click(center + Offset((16.5f / EDGE - .5f) * edge, (26.5f / EDGE - .5f) * edge))
            }
            waitText("Drag on the photo to heal with this texture donor.")
            val before = snapshot(work)
            drawStroke(48.5f / EDGE, 26.5f / EDGE, 48.5f / EDGE, 37.5f / EDGE)
            waitText("1 heal stroke")
            val after = snapshot(work)
            val repaired = after.document.layers.first()
            val record = requireNotNull(repaired.authoredHeal)
            val operation = record.recipe.operations.single()
            assertEquals(ProCloneSampling.VISIBLE, operation.sampling)
            assertEquals(ProAuthoredClone.basisFor(target), record.target)
            assertEquals(before.session.contentRevision, operation.donor.ref.contentRevision)
            assertEquals(baseline, after.document.copy(layers = listOf(repaired.copy(authoredHeal = null),
                after.document.layers.last())))
            assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
            assertEquals(baseline, after.session.history.undo.last().document)
            assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
            assertEquals(before.session.sourceRevision, after.session.sourceRevision)

            // The center's 5-pixel mean is 148, so Heal adds the residual 168 - 148 to 176.
            // At column 14 the mean is 138 and the residual is 118 - 138.
            assertGray(196, operation.donor.pixel(16, 32))
            assertGray(156, operation.donor.pixel(14, 32))
            val afterPixels = exportPng(work, owned, chooseFormat = false)
            assertGray(196, afterPixels[32 * EDGE + 48])
            for (index in afterPixels.indices) {
                val x = index % EDGE
                val y = index / EDGE
                if (x !in 45..51 || y !in 23..40) {
                    assertEquals("Outside the heal stroke at $x,$y", beforePixels[index], afterPixels[index])
                }
            }

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == baseline }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == after.document }
            option("Save project")
            waitText("Editable Pro project saved")
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            openNamed(after.document)
            assertEquals(record, snapshot(work).document.layers.first().authoredHeal)
            assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = true))
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        }

    @Test fun maskedGroupHealKeepsFrozenPixelsAfterMaskEditAndReopens() =
        withWork(inputPixels = IntArray(EDGE * EDGE) { gray(TARGET) }) { work, owned ->
            val donorSize = ProPixelSize(16, 32)
            val donorPixels = IntArray(donorSize.width * donorSize.height) { index ->
                gray(if (index / donorSize.width in 14..16) 160 else 60)
            }
            val donor = pngPhoto("masked-heal", donorSize.width, donorSize.height, donorPixels).also { owned += it }
            val originals = listOf(work.photo, donor).associateWith(::bytes)
            val size = ProPixelSize(EDGE, EDGE)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Heal target").withNewLayerId(), size)
            val donorLayer = ProImageGeometry.recordImport(
                ProLayer(donor.toString(), name = "Rotated donor", x = .25f, scale = .5f,
                    rotationDegrees = 90f).withNewLayerId(), donorSize)
            fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
            val groupId = UUID.randomUUID().toString()
            val mask = ProGroupMask(UUID.randomUUID().toString(), groupId, size,
                selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(0.0, 0.0, .5, 1.0)))))
            val group = ProLayerNode.Group(groupId, "Masked Heal donor", listOf(node(donorLayer)),
                opacity = .5f, mask = mask)
            fun tree(current: ProLayerNode.Group) = ProLayerTree(listOf(node(target), current))
            val baseline = ProDocument(listOf(target, donorLayer), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = tree(group))
            assertTrue(ProMath.valid(baseline))
            val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target,
                ProCloneSampling.VISIBLE, healing = true)).verify(work.context) {}
            assertTrue(armed.ownsGraph(baseline, target))

            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun assertGray(expected: Int, actual: Int) {
                assertEquals(255, Color.alpha(actual))
                for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                    assertEquals(expected.toDouble(), channel.toDouble(), 1.0)
                }
            }
            fun ownedDocument(document: ProDocument, expectedTree: ProLayerTree, count: Int): Boolean =
                document.layers.size == 2 && document.layerTree == expectedTree &&
                    document.layers.last() == donorLayer && document.layers.first().copy(authoredHeal = null) == target &&
                    document.layers.first().authoredHeal?.recipe?.operations?.size == count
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
            fun openNamed(expected: ProDocument) {
                val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
                assertEquals(expected, saved.content.document)
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
                }
                waitForEditableCanvas()
            }
            fun armHeal() {
                waitForEditableCanvas()
                rule.openProTool("Layers")
                tag("pro-layer-0")
                rule.openProTool("Repair")
                tag("pro-sampled-heal")
                tag("pro-clone-sample-visible")
                rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
                canvas.performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    click(center + Offset((16.5f / EDGE - .5f) * edge, (26.5f / EDGE - .5f) * edge))
                }
                waitText("Drag on the photo to heal with this texture donor.")
            }
            fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
                assertEquals(after.document, snapshot(work).document)
                assertEquals(after.session.history, snapshot(work).session.history)
                history("Undo")
                rule.waitUntil(15_000) {
                    work.document.value == before.document &&
                        work.session.value.history.undo == before.session.history.undo &&
                        work.session.value.history.redo.size == 1 &&
                        work.session.value.history.redo.single().document == after.document &&
                        work.session.value.contentRevision == after.session.contentRevision + 1L
                }
                assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
                assertArrayEquals(beforePixels, exportPng(work, owned, chooseFormat = false))
                history("Redo")
                rule.waitUntil(15_000) {
                    work.document.value == after.document &&
                        work.session.value.history == after.session.history &&
                        work.session.value.contentRevision == after.session.contentRevision + 2L
                }
                assertEquals(after.session.sourceRevision, snapshot(work).session.sourceRevision)
                assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = false))
            }

            assertTrue(work.name.length <= 28)
            assertTrue(ProStore.save(work.context, work.name, baseline))
            openNamed(baseline)
            val initialPixels = exportPng(work, owned, chooseFormat = true)
            // Rotation maps source rows 14..16 to columns 15..17. The mask exposes this donor;
            // half Group opacity gives 118/168 over the opaque target's 176.
            assertGray(118, initialPixels[32 * EDGE + 14])
            assertGray(168, initialPixels[32 * EDGE + 16])
            assertGray(118, initialPixels[32 * EDGE + 18])
            assertEquals(gray(TARGET), initialPixels[32 * EDGE + 48])
            assertEquals(gray(TARGET), initialPixels[14 * EDGE + 48])

            armHeal()
            val beforeFirst = snapshot(work)
            drawStroke(48.5f / EDGE, 26.5f / EDGE, 48.5f / EDGE, 37.5f / EDGE)
            waitText("1 heal stroke")
            val captured = awaitCommit(beforeFirst) { ownedDocument(it, tree(group), 1) }
            val firstRecord = requireNotNull(captured.document.layers.first().authoredHeal)
            val firstRepair = firstRecord.recipe.operations.single()
            assertEquals(armed.targetSource, firstRecord.source)
            assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
            assertEquals(ProCloneSampling.VISIBLE, firstRepair.sampling)
            assertNull(firstRepair.stroke.alignedDestination)
            assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
            assertTrue(armed.ownsGraph(captured.document, captured.document.layers.first()))
            // Independent five-pixel means: 176 + (168 - 148) = 196; 176 + (118 - 138) = 156.
            assertGray(196, firstRepair.donor.pixel(16, 32))
            assertGray(156, firstRepair.donor.pixel(14, 32))
            val frozenPixels = firstRepair.donor.copyPixels()
            val capturedPixels = exportPng(work, owned, chooseFormat = false)
            assertGray(196, capturedPixels[32 * EDGE + 48])
            for (index in capturedPixels.indices) {
                val x = index % EDGE
                val y = index / EDGE
                if (x !in 45..51 || y !in 23..40) {
                    assertEquals("Outside the first Heal at $x,$y", initialPixels[index], capturedPixels[index])
                }
            }
            undoRedo(beforeFirst, captured, initialPixels, capturedPixels)

            // This actual Group-mask edit hides the donor. Earlier Heal pixels are already frozen.
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Mask")
            val beforeMask = snapshot(work)
            tag("pro-group-mask-invert")
            val invertedTree = tree(group.copy(mask = mask.copy(inverted = true)))
            val inverted = awaitCommit(beforeMask) { it == beforeMask.document.copy(layerTree = invertedTree) }
            assertFalse(armed.ownsGraph(inverted.document, inverted.document.layers.first()))
            assertEquals(firstRecord, inverted.document.layers.first().authoredHeal)
            assertArrayEquals(frozenPixels,
                requireNotNull(inverted.document.layers.first().authoredHeal).recipe.operations.single().donor.copyPixels())
            val invertedPixels = exportPng(work, owned, chooseFormat = false)
            for (y in 0 until EDGE) {
                for (x in 0 until 30) assertEquals("Hidden donor at $x,$y", gray(TARGET), invertedPixels[y * EDGE + x])
                for (x in 34 until EDGE) {
                    assertEquals("Mask edit changed frozen Heal at $x,$y",
                        capturedPixels[y * EDGE + x], invertedPixels[y * EDGE + x])
                }
            }
            assertGray(196, invertedPixels[32 * EDGE + 48])

            // Re-arm from the changed graph. A disjoint second stroke now reads a flat 176 donor:
            // its zero texture residual must remain 176, instead of copying the first capture's 196.
            armHeal()
            val beforeSecond = snapshot(work)
            assertEquals(inverted.document, beforeSecond.document)
            drawStroke(48.5f / EDGE, 8.5f / EDGE, 48.5f / EDGE, 19.5f / EDGE)
            waitText("2 heal strokes")
            val recaptured = awaitCommit(beforeSecond) {
                ownedDocument(it, invertedTree, 2) &&
                    it.layers.first().authoredHeal?.recipe?.operations?.first() == firstRepair
            }
            val finalRecord = requireNotNull(recaptured.document.layers.first().authoredHeal)
            val secondRepair = finalRecord.recipe.operations.last()
            assertEquals(firstRecord.source, finalRecord.source)
            assertEquals(firstRecord.target, finalRecord.target)
            assertEquals(firstRepair, finalRecord.recipe.operations.first())
            assertArrayEquals(frozenPixels, finalRecord.recipe.operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(ProCloneSampling.VISIBLE, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeSecond.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertTrue(secondRepair.donor.copyPixels().all { it == gray(TARGET) })
            assertEquals(gray(TARGET), secondRepair.donor.pixel(16, 32))
            val finalPixels = exportPng(work, owned, chooseFormat = false)
            assertGray(196, finalPixels[32 * EDGE + 48])
            assertEquals(gray(TARGET), finalPixels[14 * EDGE + 48])
            assertArrayEquals(invertedPixels, finalPixels)
            undoRedo(beforeSecond, recaptured, invertedPixels, finalPixels)

            option("Save project")
            waitText("Editable Pro project saved")
            rule.waitUntil(15_000) { ProStore.loadNamed(work.context, work.name)?.content?.document == recaptured.document }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(snapshot(work).session.saveTarget.savedRef, saved.project)
            val wire = ProStore.encode(saved.content.document)
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            openNamed(recaptured.document)
            assertEquals(finalRecord, snapshot(work).document.layers.first().authoredHeal)
            assertEquals(invertedTree, snapshot(work).document.layerTree)
            assertArrayEquals(finalPixels, exportPng(work, owned, chooseFormat = true))
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        }

    @Test fun pointGroupHealKeepsFrozenPixelsAfterFilterChangeAndReopens() =
        withWork(inputPixels = IntArray(EDGE * EDGE) { gray(TARGET) }) { work, owned ->
            val donorSize = ProPixelSize(16, 32)
            val donorPixels = IntArray(donorSize.width * donorSize.height) { index ->
                gray(if (index / donorSize.width in 14..16) 160 else 60)
            }
            val donor = pngPhoto("point-heal", donorSize.width, donorSize.height, donorPixels).also { owned += it }
            val originals = listOf(work.photo, donor).associateWith(::bytes)
            val size = ProPixelSize(EDGE, EDGE)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Heal target").withNewLayerId(), size)
            val donorLayer = ProImageGeometry.recordImport(
                ProLayer(donor.toString(), name = "Rotated donor", x = .25f, scale = .5f,
                    rotationDegrees = 90f).withNewLayerId(), donorSize)
            fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
            val groupId = UUID.randomUUID().toString()
            val invert = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
            val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(invert))
            val group = ProLayerNode.Group(groupId, "Point Heal donor", listOf(node(donorLayer)),
                effectStack = stack)
            fun tree(current: ProLayerNode.Group) = ProLayerTree(listOf(node(target), current))
            val baseline = ProDocument(listOf(target, donorLayer), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = tree(group))
            assertTrue(ProMath.valid(baseline))
            val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target,
                ProCloneSampling.VISIBLE, healing = true)).verify(work.context) {}
            assertTrue(armed.ownsGraph(baseline, target))

            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun assertGray(expected: Int, actual: Int) {
                assertEquals(255, Color.alpha(actual))
                for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                    assertEquals(expected.toDouble(), channel.toDouble(), 1.0)
                }
            }
            fun ownedDocument(document: ProDocument, expectedTree: ProLayerTree, count: Int): Boolean =
                document.layers.size == 2 && document.layerTree == expectedTree &&
                    document.layers.last() == donorLayer && document.layers.first().copy(authoredHeal = null) == target &&
                    document.layers.first().authoredHeal?.recipe?.operations?.size == count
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
            fun openNamed(expected: ProDocument) {
                val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
                assertEquals(expected, saved.content.document)
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
                }
                waitForEditableCanvas()
            }
            fun armHeal() {
                rule.openProTool("Layers")
                tag("pro-layer-0")
                waitForEditableCanvas()
                rule.openProTool("Repair")
                tag("pro-sampled-heal")
                tag("pro-clone-sample-visible")
                rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
                canvas.performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    click(center + Offset((16.5f / EDGE - .5f) * edge, (26.5f / EDGE - .5f) * edge))
                }
                waitText("Drag on the photo to heal with this texture donor.")
            }
            fun undoRedo(before: Snapshot, after: Snapshot, beforePixels: IntArray, afterPixels: IntArray) {
                assertEquals(after.document, snapshot(work).document)
                assertEquals(after.session.history, snapshot(work).session.history)
                history("Undo")
                rule.waitUntil(15_000) {
                    work.document.value == before.document &&
                        work.session.value.history.undo == before.session.history.undo &&
                        work.session.value.history.redo.size == 1 &&
                        work.session.value.history.redo.single().document == after.document &&
                        work.session.value.contentRevision == after.session.contentRevision + 1L
                }
                assertEquals(before.session.sourceRevision, snapshot(work).session.sourceRevision)
                assertArrayEquals(beforePixels, exportPng(work, owned, chooseFormat = false))
                history("Redo")
                rule.waitUntil(15_000) {
                    work.document.value == after.document &&
                        work.session.value.history == after.session.history &&
                        work.session.value.contentRevision == after.session.contentRevision + 2L
                }
                assertEquals(after.session.sourceRevision, snapshot(work).session.sourceRevision)
                assertArrayEquals(afterPixels, exportPng(work, owned, chooseFormat = false))
            }

            assertTrue(work.name.length <= 28)
            assertTrue(ProStore.save(work.context, work.name, baseline))
            openNamed(baseline)
            val initialPixels = exportPng(work, owned, chooseFormat = true)
            // Rotation maps source rows 14..16 to columns 15..17. Point Invert changes
            // the donor's 60/160 levels to 195/95 before any frozen Heal capture.
            assertGray(195, initialPixels[32 * EDGE + 14])
            assertGray(95, initialPixels[32 * EDGE + 16])
            assertGray(195, initialPixels[32 * EDGE + 18])
            assertEquals(gray(TARGET), initialPixels[32 * EDGE + 48])
            assertEquals(gray(TARGET), initialPixels[14 * EDGE + 48])

            armHeal()
            val beforeFirst = snapshot(work)
            drawStroke(48.5f / EDGE, 26.5f / EDGE, 48.5f / EDGE, 37.5f / EDGE)
            waitText("1 heal stroke")
            val captured = awaitCommit(beforeFirst) { ownedDocument(it, tree(group), 1) }
            val firstRecord = requireNotNull(captured.document.layers.first().authoredHeal)
            val firstRepair = firstRecord.recipe.operations.single()
            assertEquals(armed.targetSource, firstRecord.source)
            assertEquals(ProAuthoredClone.basisFor(target), firstRecord.target)
            assertEquals(ProCloneSampling.VISIBLE, firstRepair.sampling)
            assertNull(firstRepair.stroke.alignedDestination)
            assertEquals(beforeFirst.session.contentRevision, firstRepair.donor.ref.contentRevision)
            assertTrue(armed.ownsGraph(captured.document, captured.document.layers.first()))
            // Independent five-pixel means: 176 + (95 - 135) = 136; 176 + (195 - 155) = 216.
            assertGray(136, firstRepair.donor.pixel(16, 32))
            assertGray(216, firstRepair.donor.pixel(14, 32))
            val frozenPixels = firstRepair.donor.copyPixels()
            val capturedPixels = exportPng(work, owned, chooseFormat = false)
            assertGray(136, capturedPixels[32 * EDGE + 48])
            for (index in capturedPixels.indices) {
                val x = index % EDGE
                val y = index / EDGE
                if (x !in 45..51 || y !in 23..40) {
                    assertEquals("Outside the first Heal at $x,$y", initialPixels[index], capturedPixels[index])
                }
            }
            undoRedo(beforeFirst, captured, initialPixels, capturedPixels)

            // Disable the actual selected Group effect. Earlier Heal pixels are already frozen.
            rule.openProTool("Layers")
            tag("pro-group-$groupId")
            rule.openProTool("Effects")
            tag("pro-effect-instance-" + invert.id)
            val beforeFilter = snapshot(work)
            tag("pro-group-effect-toggle")
            val disabledStack = ProEffectStack(stack.owner, listOf(invert.copy(enabled = false)))
            val disabledTree = tree(group.copy(effectStack = disabledStack))
            val disabled = awaitCommit(beforeFilter) { it == beforeFilter.document.copy(layerTree = disabledTree) }
            assertFalse(armed.ownsGraph(disabled.document, disabled.document.layers.first()))
            assertEquals(firstRecord, disabled.document.layers.first().authoredHeal)
            assertArrayEquals(frozenPixels,
                requireNotNull(disabled.document.layers.first().authoredHeal).recipe.operations.single().donor.copyPixels())
            val disabledPixels = exportPng(work, owned, chooseFormat = false)
            assertGray(60, disabledPixels[32 * EDGE + 14])
            assertGray(160, disabledPixels[32 * EDGE + 16])
            assertGray(60, disabledPixels[32 * EDGE + 18])
            for (y in 0 until EDGE) for (x in 34 until EDGE) {
                assertEquals("Filter edit changed frozen Heal at $x,$y",
                    capturedPixels[y * EDGE + x], disabledPixels[y * EDGE + x])
            }
            assertGray(136, disabledPixels[32 * EDGE + 48])

            // Re-arm from the changed graph. A disjoint capture reads the original 60/160 texture:
            // 176 + (160 - 120) = 216; the neighboring residual gives 176 + (60 - 100) = 136.
            armHeal()
            val beforeSecond = snapshot(work)
            assertEquals(disabled.document, beforeSecond.document)
            drawStroke(48.5f / EDGE, 8.5f / EDGE, 48.5f / EDGE, 19.5f / EDGE)
            waitText("2 heal strokes")
            val recaptured = awaitCommit(beforeSecond) {
                ownedDocument(it, disabledTree, 2) &&
                    it.layers.first().authoredHeal?.recipe?.operations?.first() == firstRepair
            }
            val finalRecord = requireNotNull(recaptured.document.layers.first().authoredHeal)
            val secondRepair = finalRecord.recipe.operations.last()
            assertEquals(firstRecord.source, finalRecord.source)
            assertEquals(firstRecord.target, finalRecord.target)
            assertEquals(firstRepair, finalRecord.recipe.operations.first())
            assertArrayEquals(frozenPixels, finalRecord.recipe.operations.first().donor.copyPixels())
            assertNotEquals(firstRepair.id, secondRepair.id)
            assertEquals(ProCloneSampling.VISIBLE, secondRepair.sampling)
            assertNull(secondRepair.stroke.alignedDestination)
            assertEquals(beforeSecond.session.contentRevision, secondRepair.donor.ref.contentRevision)
            assertEquals(firstRepair.donor.ref.target, secondRepair.donor.ref.target)
            assertNotEquals(firstRepair.donor.ref.sha256, secondRepair.donor.ref.sha256)
            assertGray(216, secondRepair.donor.pixel(16, 32))
            assertGray(136, secondRepair.donor.pixel(14, 32))
            val finalPixels = exportPng(work, owned, chooseFormat = false)
            assertGray(136, finalPixels[32 * EDGE + 48])
            assertGray(216, finalPixels[14 * EDGE + 48])
            for (index in finalPixels.indices) {
                val x = index % EDGE
                val y = index / EDGE
                if (x !in 45..51 || y !in 5..22) {
                    assertEquals("Outside the second Heal at $x,$y", disabledPixels[index], finalPixels[index])
                }
            }
            undoRedo(beforeSecond, recaptured, disabledPixels, finalPixels)

            option("Save project")
            waitText("Editable Pro project saved")
            rule.waitUntil(15_000) { ProStore.loadNamed(work.context, work.name)?.content?.document == recaptured.document }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(snapshot(work).session.saveTarget.savedRef, saved.project)
            val wire = ProStore.encode(saved.content.document)
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            openNamed(recaptured.document)
            assertEquals(finalRecord, snapshot(work).document.layers.first().authoredHeal)
            assertEquals(disabledTree, snapshot(work).document.layerTree)
            assertArrayEquals(finalPixels, exportPng(work, owned, chooseFormat = true))
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        }

    @Test fun matchedPatchRepairsASmallMarkWithoutChangingItsSourceOrSurroundings() {
        val markX = 43
        val markY = 32
        val clean = IntArray(EDGE * EDGE) { index ->
            val x = index % EDGE
            val y = index / EDGE
            gray(76 + ((x % 16) * 7 + y * 3) % 91)
        }
        val marked = clean.copyOf().apply { this[markY * EDGE + markX] = Color.MAGENTA }
        withWork(inputPixels = marked) { work, owned ->
            val originalBytes = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val original = snapshot(work)
            rule.openProTool("Repair")
            rule.onNodeWithTag("pro-matched-patch").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            waitText("Tap or paint a small object. Nearby texture fills the mark.")
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                click(center + Offset(((markX + .5f) / EDGE - .5f) * edge,
                    ((markY + .5f) / EDGE - .5f) * edge))
            }
            val notices = rule.onAllNodesWithText("No nearby patch fits", substring = true)
            rule.waitUntil(15_000) {
                work.document.value.layers.single().authoredClone != null ||
                    notices.fetchSemanticsNodes().isNotEmpty()
            }
            val applied = snapshot(work)
            val recipe = requireNotNull(applied.layer.authoredClone) { "No patch was committed for matching source texture" }
            val operation = recipe.recipe.operations.single()
            assertEquals(original.layer.layerId, recipe.target.layerId)
            assertEquals(original.layer.nativePlacementId, recipe.target.placementId)
            assertEquals(1, operation.stroke.destination.points.size)
            assertEquals(original.session.history.undo.size + 1, applied.session.history.undo.size)
            assertEquals(original.session.contentRevision + 1L, applied.session.contentRevision)
            assertEquals(original.session.sourceRevision, applied.session.sourceRevision)
            val repaired = exportPng(work, owned, chooseFormat = true)
            val markIndex = markY * EDGE + markX
            assertNotEquals(Color.MAGENTA, repaired[markIndex])
            assertTrue(kotlin.math.abs(Color.red(repaired[markIndex]) - Color.red(clean[markIndex])) <= 3)
            for (i in repaired.indices) {
                val x = i % EDGE
                val y = i / EDGE
                if (kotlin.math.abs(x - markX) > 4 || kotlin.math.abs(y - markY) > 4) {
                    assertEquals("Outside the patch at $x,$y", marked[i], repaired[i])
                }
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == original.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied.document }
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(applied.document, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
            }
            assertArrayEquals(repaired, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(originalBytes, bytes(work.photo))
        }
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

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray {
        val output = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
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

    private fun withWork(inputPixels: IntArray? = null, test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-sampled-heal-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val pixels = inputPixels ?: IntArray(EDGE * EDGE) { index ->
                val column = index % EDGE
                gray(if (column < EDGE / 2) donorStripe(column) else TARGET)
            }
            val photo = pngPhoto("source", EDGE, EDGE, pixels).also { owned += it }
            val current = Work(context, photo, "Sampled heal " + System.nanoTime().toString().takeLast(10))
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
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-sampled-heal-$role-${System.nanoTime()}.png")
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
        fun donorStripe(column: Int) = if ((column / 2) % 2 == 0) 72 else 112
        fun gray(level: Int) = Color.rgb(level, level, level)
    }
}

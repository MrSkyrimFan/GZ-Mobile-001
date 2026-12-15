package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Mounted Shape/Ink ordering through the same Regular and Collage routes as FrameRoute. */
@RunWith(AndroidJUnit4::class)
class RegularInkOrderUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun shapeAboveChosenInkKeepsEraseHistoryAndNamedPixels() {
        val sourceBytes = solidPng()
        val expectedOriginalProof = ProMaskSourceRef(
            sha256(sourceBytes), sourceBytes.size.toLong(), ProPixelSize(320, 240))
        val sentinel = byteArrayOf(7, 23, 67)
        val clean = fixtureDocument(inlineFrame = false)
        val clear = InkStroke(listOf(BrushPoint(.95f, .95f)), thickness = .03f, erase = true)
        val legacy = clean.copy(creative = clean.creative.copy(strokes = clean.creative.strokes + clear))
        val oldName = "Ink order old CLEAR"
        val savedName = "Ink order saved"
        RegularDngWorkspace(InstrumentationRegistry.getInstrumentation().targetContext).use { fixture ->
            val source = fixture.png("ink-order-source", sourceBytes)
            val oldOutput = fixture.png("ink-order-old", sentinel)
            val refusedOutput = fixture.png("ink-order-refused", sentinel)
            val orderedOutput = fixture.png("ink-order-ordered", sentinel)
            val reopenedOutput = fixture.png("ink-order-reopened", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, oldName, source, legacy))
            val oldNamed = requireNotNull(ProjectStore.loadNamed(fixture.storage, oldName))
            val oldWire = EditDocumentCodec.encode(oldNamed.content.document)
            lateinit var saved: NativeRegularState
            lateinit var erasedDocument: EditDocument

            fixture.withEditor(compose) { editor ->
                editor.openProject(oldName, restoredPhoto = true)
                val opened = editor.awaitRegular { it.uri == source && it.savedRef == oldNamed.project && it.document == legacy }
                selectTool("Shapes")
                val oldPixels = exportRegular(editor, fixture, oldOutput, sentinel)
                assertWitness(oldPixels, ordered = false)
                val beforeRefusal = selectedShape(editor, opened.ownerId, legacy)
                openShapeActions()
                val refused = compose.onNodeWithTag("regular-shape-action-above-ink")
                    .performScrollTo().assertIsDisplayed().assertIsNotEnabled()
                refused.performTouchInput { click(center) }
                compose.onNodeWithText("Place shape above stroke", substring = false).assertDoesNotExist()
                // Existing Change shape/Cancel retires the menu without a focus-sensitive Back.
                tag("regular-shape-action-change-kind", scroll = true)
                tag("regular-shape-kind-cancel")
                compose.waitForIdle()
                assertEquals("Legacy CLEAR activation leaves the complete settled state", beforeRefusal,
                    selectedShape(editor, opened.ownerId, legacy))
                val refusedPixels = exportRegular(editor, fixture, refusedOutput, sentinel)
                assertArrayEquals("Legacy CLEAR output remains unchanged", oldPixels.pixels, refusedPixels.pixels)
                assertArrayEquals(sourceBytes, fixture.read(source))

                // Usable recovery in the same work: remove the terminal old CLEAR through Draw.
                selectTool("Draw")
                val beforeRemoval = editor.awaitRegular { it.ownerId == opened.ownerId && it.viewport?.tool == "DRAW" }
                drawAction("Remove last stroke")
                val removed = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == clean }
                assertCommit(beforeRemoval, removed, clean)
                editor.undo()
                val undoRemoval = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == legacy }
                assertEquals(beforeRemoval.history.undo, undoRemoval.history.undo)
                assertEquals(listOf(clean), undoRemoval.history.redo)
                editor.redo()
                val redoRemoval = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == clean }
                assertEquals(removed.history, redoRemoval.history)

                selectTool("Shapes")
                val beforeOrder = selectedShape(editor, opened.ownerId, clean)
                openInkChooser()
                val retired = requireNotNull(compose.onNodeWithTag("regular-shape-above-ink-0")
                    .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                tag("regular-shape-above-ink-cancel")
                compose.waitForIdle()
                assertEquals("Cancel keeps every settled field", beforeOrder,
                    selectedShape(editor, opened.ownerId, clean))
                openInkChooser()
                val fresh = selectedShape(editor, opened.ownerId, clean)
                compose.runOnIdle { assertTrue(retired()) }
                compose.waitForIdle()
                assertEquals("A retired chooser cannot commit into a fresh chooser", fresh,
                    selectedShape(editor, opened.ownerId, clean))
                compose.onNodeWithTag("regular-shape-above-ink-0").assertIsEnabled()
                tag("regular-shape-above-ink-0")
                val ordered = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.creative.frameShapeOrder?.any { entry ->
                        entry.kind == FrameShapeKind.INK
                    } == true && it.viewport?.let { view ->
                        view.tool == "SHAPES" && view.selectedObjectIndex == 0
                    } == true
                }
                assertActivated(clean, ordered.document, inlineFrame = false)
                assertCommit(beforeOrder, ordered, ordered.document)
                assertEquals("SHAPES", ordered.viewport?.tool)
                assertEquals(0, ordered.viewport?.selectedObjectIndex)
                openInkChooser(placed = true)
                compose.onNodeWithTag("regular-shape-above-ink-0").assertIsSelected().assertIsNotEnabled()
                tag("regular-shape-above-ink-cancel")
                editor.undo()
                val undone = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == clean }
                assertEquals(beforeOrder.history.undo, undone.history.undo)
                assertEquals(listOf(ordered.document), undone.history.redo)
                editor.redo()
                val redone = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == ordered.document }
                assertEquals(ordered.history, redone.history)
                assertWitness(exportRegular(editor, fixture, orderedOutput, sentinel), ordered = true)

                selectTool("Draw")
                tap("Eraser")
                compose.onNodeWithContentDescription("Adjust Brush thickness", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.04f)) }
                val beforeErase = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == ordered.document && it.viewport?.tool == "DRAW"
                }
                eraseOnlyFirstStroke()
                val erased = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.creative.strokes.size == 3
                }
                assertSplit(ordered.document, erased.document)
                assertCommit(beforeErase, erased, erased.document)
                erasedDocument = erased.document
                editor.undo()
                val beforeAgain = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == ordered.document }
                assertEquals(beforeErase.history.undo, beforeAgain.history.undo)
                assertEquals(listOf(erasedDocument), beforeAgain.history.redo)
                editor.redo()
                val afterAgain = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == erasedDocument }
                assertEquals(erased.history, afterAgain.history)
                assertEquals(erasedDocument.creative.frameShapeOrder, afterAgain.document.creative.frameShapeOrder)

                saveRegularAs(editor, savedName)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, savedName))
                assertEquals(savedName, named.project.name)
                assertNull("This is an ordinary plain named record", named.content.linkedWork)
                assertEquals(source, named.content.image)
                assertEquals(erasedDocument, named.content.document)
                assertEquals(expectedOriginalProof, named.content.ordinaryOriginalProof)
                saved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == erasedDocument
                }
                assertEquals(afterAgain.history, saved.history)
                assertEquals(afterAgain.entry, saved.entry)
                assertEquals(afterAgain.reset, saved.reset)
                assertEquals(afterAgain.sourceId, saved.sourceId)
                assertEquals(afterAgain.sourceRevision, saved.sourceRevision)
                assertEquals(afterAgain.ordinaryOriginalProof, saved.ordinaryOriginalProof)
            }

            fixture.withEditor(compose) { editor ->
                val working = editor.awaitRegular { it.uri == source && it.savedRef == saved.savedRef }
                assertEquals(saved.document, working.document)
                assertEquals("Working recovery retains history", saved.history, working.history)
                editor.openProject(savedName, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != working.ownerId && it.uri == source && it.savedRef == saved.savedRef
                }
                assertEquals(erasedDocument, reopened.document)
                assertEquals("Explicit plain named Open has fresh history", EditHistory(), reopened.history)
                assertEquals(expectedOriginalProof, reopened.ordinaryOriginalProof)
                val pixels = exportRegular(editor, fixture, reopenedOutput, sentinel)
                assertWitness(pixels, ordered = true)
                assertEquals("Left fragment remains below Shape", Color.RED, pixels.at(120, 96))
                assertEquals("Fresh right fragment remains below Shape", Color.RED, pixels.at(200, 96))
                assertEquals("Fresh right fragment renders outside Shape", Color.BLUE, pixels.at(256, 96))
                assertEquals("The untouched green stroke keeps its slot", Color.GREEN, pixels.at(160, 144))
                assertEquals("The surviving outer blue fragment remains visible", Color.BLUE, pixels.at(64, 96))
            }
            assertEquals(oldNamed, ProjectStore.loadNamed(fixture.storage, oldName))
            assertEquals(oldWire, EditDocumentCodec.encode(requireNotNull(
                ProjectStore.loadNamed(fixture.storage, oldName)).content.document))
            assertArrayEquals(sourceBytes, fixture.read(source))
        }
    }

    @Test fun frameBehindChosenStrokeWithoutShapesKeepsEraseHistoryAndNamedPixels() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val sourceBytes = solidPng()
        val originalProof = ProMaskSourceRef(
            sha256(sourceBytes), sourceBytes.size.toLong(), ProPixelSize(320, 240))
        val drawing = fixtureDocument(inlineFrame = false)
        val legacy = drawing.copy(creative = drawing.creative.copy(shapes = emptyList()))
        val clear = InkStroke(listOf(BrushPoint(.95f, .95f)), thickness = .03f, erase = true)
        val withClear = legacy.copy(creative = legacy.creative.copy(strokes = legacy.creative.strokes + clear))
        val sentinel = byteArrayOf(7, 29, 61)
        val clearName = "Frame ink old CLEAR"
        val legacyName = "Frame ink baseline"
        val savedName = "Frame ink revision"
        val targetTag = "regular-frame-behind-ink-1"

        fun frameOrderChip(): SemanticsNodeInteraction {
            val controls = hasTestTag("regular-frame-controls")
            val target = hasTestTag("regular-frame-order") and hasAnyAncestor(controls)
            val row = compose.onNode(controls).assertIsDisplayed()
            row.performScrollToNode(target)
            return compose.onNode(target).assertIsDisplayed()
        }
        fun assertVisibleTouchSize(target: SemanticsNodeInteraction, row: SemanticsNodeInteraction? = null) {
            val node = target.assertIsDisplayed().fetchSemanticsNode()
            val visible = row?.let { node.boundsInRoot.intersect(it.fetchSemanticsNode().boundsInRoot) }
                ?: node.boundsInRoot
            val reachable = node.touchBoundsInRoot.intersect(visible)
            val minimum = (48f * instrumentation.targetContext.resources.displayMetrics.density).roundToInt()
            assertTrue("Frame order target is clipped: $reachable, minimum $minimum px",
                reachable.width >= minimum && reachable.height >= minimum && reachable.contains(visible.center))
        }
        fun openFrameOrder(): SemanticsNodeInteraction {
            val chip = frameOrderChip().assertIsEnabled()
            assertVisibleTouchSize(chip, compose.onNodeWithTag("regular-frame-controls"))
            chip.performTouchInput { click(center) }
            await("Frame menu shows the second stroke") {
                compose.onAllNodesWithTag(targetTag).fetchSemanticsNodes().size == 1
            }
            return compose.onNodeWithTag(targetTag).assertIsDisplayed()
                .assertTextContains("Behind stroke 2")
        }
        fun closeFrameOrder() {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("Back closes the Frame order menu") {
                compose.onAllNodesWithTag(targetTag).fetchSemanticsNodes().isEmpty()
            }
        }

        RegularDngWorkspace(instrumentation.targetContext).use { fixture ->
            val source = fixture.png("frame-ink-source", sourceBytes)
            val oldOutput = fixture.png("frame-ink-front", sentinel)
            val reopenedOutput = fixture.png("frame-ink-reopened", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, clearName, source, withClear))
            assertTrue(ProjectStore.save(fixture.storage, legacyName, source, legacy))
            val clearNamed = requireNotNull(ProjectStore.loadNamed(fixture.storage, clearName))
            val legacyNamed = requireNotNull(ProjectStore.loadNamed(fixture.storage, legacyName))
            val clearWire = EditDocumentCodec.encode(clearNamed.content.document)
            val legacyWire = EditDocumentCodec.encode(legacyNamed.content.document)
            lateinit var saved: NativeRegularState
            lateinit var erasedDocument: EditDocument

            fixture.withEditor(compose) { editor ->
                editor.openProject(clearName, restoredPhoto = true)
                val openedClear = editor.awaitRegular { it.savedRef == clearNamed.project && it.document == withClear }
                selectTool("Frames")
                val beforeRefusal = editor.awaitRegular {
                    it.ownerId == openedClear.ownerId && it.viewport?.tool == "FRAMES" && it.document == withClear
                }
                frameOrderChip().assertIsNotEnabled().performTouchInput { click(center) }
                compose.onNodeWithTag(targetTag).assertDoesNotExist()
                val refused = editor.awaitRegular { it.ownerId == beforeRefusal.ownerId }
                assertEquals(beforeRefusal, refused)
                assertEquals(clearWire, EditDocumentCodec.encode(refused.document))

                editor.openProject(legacyName, restoredPhoto = true)
                val opened = editor.awaitRegular {
                    it.uri == source && it.savedRef == legacyNamed.project && it.document == legacy
                }
                val defaultPixels = exportRegular(editor, fixture, oldOutput, sentinel)
                assertEquals("The front Frame covers the first stroke", Color.YELLOW, defaultPixels.at(36, 96))
                assertEquals("The front Frame covers the second stroke", Color.YELLOW, defaultPixels.at(36, 144))
                assertEquals(Color.BLUE, defaultPixels.at(64, 96))
                assertEquals(Color.GREEN, defaultPixels.at(64, 144))
                selectTool("Frames")
                val before = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.viewport?.tool == "FRAMES" && it.document == legacy
                }

                val pending = openFrameOrder().assertIsEnabled().assertIsNotSelected()
                assertVisibleTouchSize(pending)
                val retired = requireNotNull(pending.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                closeFrameOrder()
                val canceled = editor.awaitRegular { it.ownerId == before.ownerId }
                assertEquals(before, canceled)
                assertEquals(legacyWire, EditDocumentCodec.encode(canceled.document))

                val fresh = openFrameOrder().assertIsEnabled().assertIsNotSelected()
                compose.runOnIdle { retired() }
                compose.waitForIdle()
                fresh.assertIsDisplayed().assertIsEnabled()
                val afterRetired = editor.awaitRegular { it.ownerId == before.ownerId }
                assertEquals(before, afterRetired)
                assertEquals(legacyWire, EditDocumentCodec.encode(afterRetired.document))
                fresh.performTouchInput { click(center) }

                val placed = editor.awaitRegular {
                    it.ownerId == before.ownerId && it.document.creative.hasInkOrder &&
                        it.viewport?.tool == "FRAMES"
                }
                val creative = placed.document.creative
                val aId = requireNotNull(creative.strokes[0].id)
                val bId = requireNotNull(creative.strokes[1].id)
                val frameId = requireNotNull(creative.frame?.id)
                assertEquals(3, setOf(aId, bId, frameId).size)
                val inkA = FrameShapeLayer(FrameShapeKind.INK, aId)
                val inkB = FrameShapeLayer(FrameShapeKind.INK, bId)
                val frame = FrameShapeLayer(FrameShapeKind.FRAME, frameId)
                val expected = legacy.copy(creative = legacy.creative.copy(
                    frame = requireNotNull(legacy.creative.frame).copy(id = frameId),
                    strokes = listOf(legacy.creative.strokes[0].copy(id = aId),
                        legacy.creative.strokes[1].copy(id = bId)),
                    frameShapeOrder = listOf(inkA, frame, inkB)))
                assertCommit(before, placed, expected)

                val selected = openFrameOrder().assertIsSelected().assertIsNotEnabled()
                compose.onNodeWithTag("regular-frame-behind-ink-0")
                    .assertIsDisplayed().assertIsNotSelected().assertIsEnabled()
                compose.onNodeWithText("Bring frame to front", substring = false)
                    .assertIsDisplayed().assertIsNotSelected().assertIsEnabled()
                selected.performTouchInput { click(center) }
                compose.waitForIdle()
                if (selected.isDisplayed()) closeFrameOrder()
                assertEquals(placed, editor.awaitRegular { it.ownerId == placed.ownerId })

                editor.undo()
                val undone = editor.awaitRegular { it.ownerId == placed.ownerId && it.document == legacy }
                assertEquals(legacyWire, EditDocumentCodec.encode(undone.document))
                assertEquals(before.history.undo, undone.history.undo)
                assertEquals(listOf(expected), undone.history.redo)
                editor.redo()
                val redone = editor.awaitRegular { it.ownerId == placed.ownerId && it.document == expected }
                assertEquals(placed.history, redone.history)

                selectTool("Draw")
                tap("Eraser")
                compose.onNodeWithContentDescription("Adjust Brush thickness", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.04f)) }
                val beforeErase = editor.awaitRegular {
                    it.ownerId == placed.ownerId && it.document == expected &&
                        it.viewport?.let { view -> view.tool == "DRAW" && view.draw?.eraser == true } == true
                }
                eraseOnlyFirstStroke()
                val erased = editor.awaitRegular {
                    it.ownerId == placed.ownerId && it.document.creative.strokes.size == 3
                }
                val (left, right, untouched) = erased.document.creative.strokes
                val fragmentId = requireNotNull(right.id)
                val original = expected.creative.strokes.first()
                assertEquals(4, setOf(aId, fragmentId, frameId, bId).size)
                assertEquals(original.copy(points = left.points), left)
                assertEquals(original.copy(points = right.points, id = fragmentId), right)
                assertEquals(original.points.first(), left.points.first())
                assertEquals(original.points.last(), right.points.last())
                assertTrue(left.points.last().x > .3f && left.points.last().x < .5f)
                assertTrue(right.points.first().x > .5f && right.points.first().x < .7f)
                assertEquals(expected.creative.strokes[1], untouched)
                erasedDocument = expected.copy(creative = expected.creative.copy(
                    strokes = listOf(left, right, untouched),
                    frameShapeOrder = listOf(inkA, FrameShapeLayer(FrameShapeKind.INK, fragmentId), frame, inkB)))
                assertCommit(beforeErase, erased, erasedDocument)

                editor.undo()
                val joined = editor.awaitRegular { it.ownerId == placed.ownerId && it.document == expected }
                assertEquals(beforeErase.history.undo, joined.history.undo)
                assertEquals(listOf(erasedDocument), joined.history.redo)
                editor.redo()
                val splitAgain = editor.awaitRegular { it.ownerId == placed.ownerId && it.document == erasedDocument }
                assertEquals(erased.history, splitAgain.history)
                saveRegularAs(editor, savedName)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, savedName))
                assertEquals(savedName, named.project.name)
                assertNull(named.content.linkedWork)
                assertEquals(source, named.content.image)
                assertEquals(originalProof, named.content.ordinaryOriginalProof)
                assertEquals(erasedDocument, named.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == placed.ownerId && it.savedRef == named.project && it.clean == erasedDocument
                }
                assertEquals(splitAgain.history, saved.history)
            }

            fixture.withEditor(compose) { editor ->
                val working = editor.awaitRegular { it.uri == source && it.savedRef == saved.savedRef }
                assertEquals(erasedDocument, working.document)
                assertEquals(saved.history, working.history)
                editor.openProject(savedName, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != working.ownerId && it.uri == source && it.savedRef == saved.savedRef
                }
                assertEquals(erasedDocument, reopened.document)
                assertEquals(EditHistory(), reopened.history)
                assertEquals(originalProof, reopened.ordinaryOriginalProof)
                val pixels = exportRegular(editor, fixture, reopenedOutput, sentinel)
                assertEquals("The first stroke is still behind the Frame", Color.YELLOW, pixels.at(36, 96))
                assertEquals("The chosen stroke now covers the Frame", Color.GREEN, pixels.at(36, 144))
                assertEquals("Left fragment outside the Frame", Color.BLUE, pixels.at(64, 96))
                assertEquals("Right fragment outside the Frame", Color.BLUE, pixels.at(256, 96))
                assertEquals("The chosen stroke outside the Frame", Color.GREEN, pixels.at(64, 144))
                assertEquals("The blue center was erased", Color.WHITE, pixels.at(160, 96))
            }
            val oldClear = requireNotNull(ProjectStore.loadNamed(fixture.storage, clearName))
            val oldLegacy = requireNotNull(ProjectStore.loadNamed(fixture.storage, legacyName))
            assertEquals(clearNamed, oldClear)
            assertEquals(legacyNamed, oldLegacy)
            assertEquals(clearWire, EditDocumentCodec.encode(oldClear.content.document))
            assertEquals(legacyWire, EditDocumentCodec.encode(oldLegacy.content.document))
            assertArrayEquals(sourceBytes, fixture.read(source))
        }
    }

    @Test fun transformOfIdentifiedStrokeKeepsMixedOrderThroughShiftedCropAndNamedPng() {
        val sourceWidth = 320
        val sourceHeight = 160
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun sourceColor(x: Int, y: Int) = Color.rgb(24 + x / 2, 32 + y, (3 * x + 5 * y) and 255)
        val sourceBytes = ByteArrayOutputStream().also { output ->
            val bitmap = Bitmap.createBitmap(sourceWidth, sourceHeight, Bitmap.Config.ARGB_8888)
            try {
                val pixels = IntArray(sourceWidth * sourceHeight) { i -> sourceColor(i % sourceWidth, i / sourceWidth) }
                bitmap.setPixels(pixels, 0, sourceWidth, 0, 0, sourceWidth, sourceHeight)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                bitmap.recycle()
            }
        }.toByteArray()
        val originalProof = ProMaskSourceRef(sha256(sourceBytes), sourceBytes.size.toLong(),
            ProPixelSize(sourceWidth, sourceHeight))
        val frameId = UUID.fromString("00000000-0000-0000-0000-000000000121")
        val selectedId = UUID.fromString("00000000-0000-0000-0000-000000000122")
        val shapeId = UUID.fromString("00000000-0000-0000-0000-000000000123")
        val siblingId = UUID.fromString("00000000-0000-0000-0000-000000000124")
        val frame = RegularFrame(color = Color.YELLOW, inset = .09375f, width = .075f, cornerRadius = 0f, id = frameId)
        val selected = InkStroke(listOf(BrushPoint(.5625f, .5f), BrushPoint(.9375f, .5f)),
            color = Color.BLUE, thickness = .05f, id = selectedId)
        val sibling = InkStroke(listOf(BrushPoint(.5625f, .625f), BrushPoint(.9375f, .625f)),
            color = Color.GREEN, thickness = .05f, id = siblingId)
        val shape = ShapeOverlay(kind = ShapeKind.RECTANGLE, x = .75f, y = .35f, width = .175f, height = .125f,
            color = Color.RED, filled = true, id = shapeId)
        val order = listOf(FrameShapeLayer(FrameShapeKind.FRAME, frameId), FrameShapeLayer(FrameShapeKind.INK, selectedId),
            FrameShapeLayer(FrameShapeKind.SHAPE, shapeId), FrameShapeLayer(FrameShapeKind.INK, siblingId))
        val entry = EditDocument(creative = CreativeDocument(strokes = listOf(selected, sibling),
            shapes = listOf(shape), frame = frame, frameShapeOrder = order))
        // At 2:1, a quarter-turn moves the horizontal endpoints 3/8 of the source height from the pivot.
        val rotated = selected.copy(points = listOf(BrushPoint(.75f, .125f), BrushPoint(.75f, .875f)))
        val transformed = entry.copy(creative = entry.creative.copy(strokes = listOf(rotated, sibling)))
        val centered = transformed.copy(crop = CropRatio.SQUARE, cropFrame = CropFrame(.25f, 0f, .75f, 1f),
            cropFrameRatioLocked = true)
        val shifted = centered.copy(cropFrame = CropFrame(.5f, 0f, 1f, 1f))
        val oldName = "Mixed stroke crop base"
        val savedName = "Mixed stroke shifted"
        val sentinel = byteArrayOf(17, 91, 23)

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("mixed-stroke-source", sourceBytes)
            val destination = fixture.png("mixed-stroke-cropped", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, oldName, source, entry))
            val baseline = requireNotNull(ProjectStore.loadNamed(fixture.storage, oldName))
            assertEquals(entry, baseline.content.document)
            assertEquals(source, baseline.content.image)
            lateinit var saved: NativeRegularState

            fun checkpoint(editor: RegularDngEditor, phase: String, owner: String,
                expected: EditDocument, revision: Long, tool: String): NativeRegularState {
                var latest: NativeRegularState? = null
                try {
                    return editor.awaitRegular { state ->
                        latest = state
                        state.ownerId == owner && state.document == expected &&
                            state.contentRevision >= revision && state.viewport?.tool == tool
                    }
                } catch (failure: ComposeTimeoutException) {
                    val state = latest
                    failure.addSuppressed(AssertionError("$phase: revision=${state?.contentRevision}, " +
                        "tool=${state?.viewport?.tool}, points=${state?.document?.creative?.strokes?.firstOrNull()?.points}, " +
                        "crop=${state?.document?.cropFrame}"))
                    throw failure
                }
            }

            fun windowStatus(): String = compose.runOnIdle {
                val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .filterIsInstance<MainActivity>().singleOrNull()
                    ?: return@runOnIdle "no unique resumed editor"
                val view = activity.window.decorView
                val insets = androidx.core.view.ViewCompat.getRootWindowInsets(view)
                val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
                "ime=${insets?.isVisible(ime)}/${insets?.getInsets(ime)?.bottom}px " +
                    "window=${view.width}x${view.height} focus=${view.hasWindowFocus()}"
            }

            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openProject(oldName, scrollToCommand = true)
                val opened = editor.awaitRegular { it.uri == source && it.savedRef == baseline.project && it.document == entry }
                assertEquals(EditHistory(), opened.history)
                selectTool("Draw")
                drawAction("Transform stroke")
                val before = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == entry &&
                        it.viewport?.draw?.strokeMode == NativeRegularStrokeMode.TRANSFORM
                }
                assertEquals(opened.copy(viewport = before.viewport), before)

                val description = "Photo editing canvas. Tap to hide or show tools."
                val canvas = compose.onNodeWithContentDescription(description, substring = false)
                val tools = compose.onNodeWithTag("photo-tools", useUnmergedTree = true)
                canvas.assertIsDisplayed().assert(hasStateDescription("Editing controls shown"))
                    .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
                await("Chrome hidden before the precise stroke tap") {
                    compose.onAllNodes(hasContentDescription(description) and
                        hasStateDescription("Editing controls hidden")).fetchSemanticsNodes().size == 1 &&
                        compose.onAllNodesWithTag("photo-tools", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
                }
                canvas.performTouchInput {
                    val fit = min(width / sourceWidth.toFloat(), height / sourceHeight.toFloat())
                    click(center + Offset(sourceWidth * fit * .25f, 0f))
                }
                val rotation = hasTestTag("regular-ink-rotation") and hasAnyAncestor(isDialog())
                await("Selected stroke opens its actual Transform dialog") {
                    compose.onAllNodes(rotation).fetchSemanticsNodes().size == 1
                }
                compose.onNode(hasText("Transform stroke", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed()
                compose.onNode(rotation).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTextReplacement("90")
                val editingRotationWindow = windowStatus()
                assertEquals(before, editor.awaitRegular { it.ownerId == before.ownerId })
                dialogAction("Apply")
                val turned = checkpoint(editor, "Quarter-turn of the selected hand-placed stroke", before.ownerId,
                    transformed, before.contentRevision + 1L, "DRAW")
                assertCommit(before, turned, transformed)
                assertEquals(before.viewport, turned.viewport)
                compose.onNode(rotation).assertDoesNotExist()
                val afterApplyWindow = windowStatus()

                if (!tools.isDisplayed()) {
                    canvas.assert(hasStateDescription("Editing controls hidden"))
                        .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
                }
                await("Visible toolbar after stroke transform") { tools.isDisplayed() }
                history("Undo")
                val undone = checkpoint(editor, "Undo restores only the selected stroke pose", before.ownerId,
                    entry, turned.contentRevision + 1L, "DRAW")
                assertEquals(before.copy(contentRevision = turned.contentRevision + 1L,
                    history = EditHistory(redo = listOf(transformed))), undone)
                history("Redo")
                val redone = checkpoint(editor, "Redo restores the transformed stroke and stable IDs", before.ownerId,
                    transformed, undone.contentRevision + 1L, "DRAW")
                assertEquals(turned.copy(contentRevision = undone.contentRevision + 1L), redone)

                selectTool("Crop")
                val cropStart = checkpoint(editor, "The Crop tool owns the unchanged mixed order", before.ownerId,
                    transformed, redone.contentRevision, "CROP")
                assertEquals(redone.copy(viewport = cropStart.viewport), cropStart)
                val cropNodes = compose.onAllNodesWithTag("crop-frame", useUnmergedTree = true)
                val beforePresetCount = cropNodes.fetchSemanticsNodes().size
                val enteringCropWindow = windowStatus()
                tap("1:1")
                val preset = checkpoint(editor, "Centered square preset", before.ownerId, centered,
                    cropStart.contentRevision + 1L, "CROP")
                assertCommit(cropStart, preset, centered)
                compose.onNodeWithText("1:1", substring = false).assertIsDisplayed().assertIsSelected()
                val cropFrame = compose.onNodeWithTag("crop-frame")
                val previewErrors = compose.onAllNodesWithText("Preview error:", substring = true, useUnmergedTree = true)
                var firstPreviewError: String? = null
                try {
                    await("A visible movable Crop frame") {
                        if (cropFrame.isDisplayed()) {
                            true
                        } else {
                            if (firstPreviewError == null) {
                                val text = androidx.compose.ui.semantics.SemanticsProperties.Text
                                val config = previewErrors.fetchSemanticsNodes().firstOrNull()?.config
                                if (config != null && text in config) {
                                    firstPreviewError = config[text].joinToString(" ") { it.text }.take(160)
                                }
                            }
                            false
                        }
                    }
                } catch (failure: ComposeTimeoutException) {
                    fun geometry(nodes: List<androidx.compose.ui.semantics.SemanticsNode>): String {
                        val first = nodes.firstOrNull() ?: return "0"
                        return "${nodes.size} measured=${first.size} at ${first.positionInRoot} " +
                            "clipped=${first.boundsInRoot} touch=${first.touchBoundsInRoot}"
                    }
                    val snapshot = runCatching {
                        val overlay = geometry(cropNodes.fetchSemanticsNodes())
                        val image = geometry(compose.onAllNodesWithContentDescription(description,
                            substring = false, useUnmergedTree = true).fetchSemanticsNodes())
                        val processing = compose.onAllNodesWithText("Processing…", substring = false)
                            .fetchSemanticsNodes().size
                        "overlay before 1:1=$beforePresetCount after 1:1=$overlay; canvas=$image; " +
                            "processing=$processing; viewport=${preset.viewport}; current ${windowStatus()}"
                    }.getOrElse { "Crop diagnostics unavailable: ${it.message}" }
                    failure.addSuppressed(AssertionError("Rotation field $editingRotationWindow; " +
                        "Apply closed $afterApplyWindow; Crop entered $enteringCropWindow; " +
                        "$snapshot; preview error=${firstPreviewError ?: "none observed"}"))
                    throw failure
                }
                val overlay = cropFrame.assertIsDisplayed().fetchSemanticsNode()
                val reachable = overlay.boundsInRoot.intersect(overlay.touchBoundsInRoot)
                val inset = (16f * context.resources.displayMetrics.density).roundToInt()
                cropFrame.performTouchInput {
                    val fit = min((width - 2f * inset) / sourceWidth, (height - 2f * inset) / sourceHeight)
                    val dragEnd = center + Offset(sourceWidth * fit * .32f, 0f)
                    assertTrue("Both real Crop drag points must be visible in $reachable; fit=$fit",
                        fit > 0f && reachable.contains(overlay.positionInRoot + center) &&
                            reachable.contains(overlay.positionInRoot + dragEnd))
                    down(center)
                    try {
                        moveTo(dragEnd)
                    } finally { up() }
                }
                val moved = checkpoint(editor, "Rightmost off-center square after physical drag", before.ownerId,
                    shifted, preset.contentRevision + 1L, "CROP")
                assertCommit(preset, moved, shifted)
                assertEquals(transformed.creative, moved.document.creative)
                history("Undo")
                val recentered = checkpoint(editor, "One Undo removes the crop drag only", before.ownerId,
                    centered, moved.contentRevision + 1L, "CROP")
                assertEquals(preset.copy(contentRevision = moved.contentRevision + 1L,
                    history = preset.history.copy(redo = listOf(shifted))), recentered)
                history("Redo")
                val shiftedAgain = checkpoint(editor, "Redo restores the exact crop and mixed order", before.ownerId,
                    shifted, recentered.contentRevision + 1L, "CROP")
                assertEquals(moved.copy(contentRevision = recentered.contentRevision + 1L), shiftedAgain)

                saveRegularAs(editor, savedName)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, savedName))
                assertEquals(savedName, named.project.name)
                assertNull(named.content.linkedWork)
                assertEquals(shifted, named.content.document)
                assertEquals(source, named.content.image)
                assertEquals(originalProof, named.content.ordinaryOriginalProof)
                saved = editor.awaitRegular {
                    it.ownerId == before.ownerId && it.savedRef == named.project && it.clean == shifted
                }
                assertEquals(shiftedAgain.copy(savedRef = named.project, clean = shifted), saved)
            }, afterRecreate = { editor ->
                editor.awaitRecreatedPrecisionPhoto()
                val working = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                assertEquals(saved, working)
                editor.openProject(savedName, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != working.ownerId && it.uri == source && it.savedRef == saved.savedRef
                }
                assertEquals(shifted, reopened.document)
                assertEquals(shifted, reopened.entry)
                assertEquals(shifted, reopened.clean)
                assertEquals(EditHistory(), reopened.history)
                assertEquals(originalProof, reopened.ordinaryOriginalProof)
                editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                await("Cropped PNG delivered at 160 × 160", 45_000) {
                    compose.onAllNodesWithText("Saved 160 × 160 • Original unchanged", substring = false)
                        .fetchSemanticsNodes().isNotEmpty() && completePng(fixture.read(destination))
                }
                val pixels = readPng(fixture.read(destination), sourceHeight, sourceHeight)
                // The source starts at x=160; authored creative coordinates are relative to the cropped output.
                assertEquals("The background comes from the shifted source, not the centered crop",
                    sourceColor(172, 10), pixels.at(12, 10))
                assertNotEquals(sourceColor(92, 10), pixels.at(12, 10))
                assertEquals("The Frame is still rendered elsewhere in its original slot",
                    Color.YELLOW, pixels.at(65, 24))
                assertEquals("The rotated stroke crosses in front of the Frame", Color.BLUE, pixels.at(120, 24))
                assertEquals("The same stroke passes behind the Shape", Color.RED, pixels.at(120, 56))
                assertEquals("The untouched sibling remains above the selected stroke", Color.GREEN, pixels.at(120, 100))
                assertEquals("The rotated stroke reaches its new vertical position", Color.BLUE, pixels.at(120, 125))
                assertEquals("The selected stroke no longer occupies its old horizontal path",
                    sourceColor(261, 80), pixels.at(101, 80))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            })
            assertEquals(baseline, ProjectStore.loadNamed(fixture.storage, oldName))
            assertArrayEquals(sourceBytes, fixture.read(source))
        }
    }

    @Test fun selectedCollageInkOrderKeepsFitFillFrameSiblingAndNamedPixels() {
        val sourceBytes = solidPng(color = Color.BLACK)
        val sentinel = byteArrayOf(7, 23, 67)
        val legacy = fixtureDocument(inlineFrame = true)
        val oldName = "Tile ink order base"
        val savedName = "Tile ink order saved"
        RegularDngWorkspace(InstrumentationRegistry.getInstrumentation().targetContext).use { fixture ->
            val source = fixture.png("tile-ink-source", sourceBytes)
            val fitOutput = fixture.png("tile-ink-fit", sentinel)
            val fillOutput = fixture.png("tile-ink-fill", sentinel)
            val identity = ProMaskSourceRef(sha256(sourceBytes), sourceBytes.size.toLong(), ProPixelSize(320, 240))
            val sibling = CollagePhoto(source.toString(), legacy, sourceIdentity = identity)
            val selected = CollagePhoto(source.toString(), legacy, sourceIdentity = identity)
            assertNotEquals(sibling.id, selected.id)
            val baseline = CollageDocument(listOf(sibling, selected), CollageLayout(
                template = CollageTemplate.STACKED, aspect = CollageAspect.SQUARE,
                margin = 0f, gap = 0f, cornerRadius = 0f, border = .015f,
                cellMode = CollageCellMode.FIT, quality = CollageQuality.STANDARD))
            assertTrue(CollageStore.save(fixture.storage, oldName, baseline))
            val oldNamed = requireNotNull(CollageStore.loadNamed(fixture.storage, oldName))
            val oldWire = EditDocumentCodec.encode(legacy)
            lateinit var ordered: CollageDocument

            mountCollage(fixture) { observed ->
                openCollage(oldName)
                await("Collage baseline mounted") { observed.get() == baseline }
                editSecondTile()
                selectTool("Shapes")
                assertNull("Selecting a tool does not dirty the clean child",
                    CollageChildRecoveryStore.read(fixture.storage).draft)
                openInkChooser()
                val retired = requireNotNull(compose.onNodeWithTag("regular-shape-above-ink-0")
                    .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                tag("regular-shape-above-ink-cancel")
                compose.waitForIdle()
                assertNull(CollageChildRecoveryStore.read(fixture.storage).draft)
                assertEquals(baseline, observed.get())
                openInkChooser()
                compose.runOnIdle { assertTrue(retired()) }
                compose.waitForIdle()
                assertNull("Retired child chooser leaves the clean draft absent",
                    CollageChildRecoveryStore.read(fixture.storage).draft)
                assertEquals(baseline, observed.get())
                tag("regular-shape-above-ink-0")
                val changed = awaitTile(fixture, selected.id, "Selected tile identifies Shape and Ink") {
                    it.creative.frameShapeOrder?.any { entry -> entry.kind == FrameShapeKind.INK } == true
                }
                val expected = changed.child.edits
                assertActivated(legacy, expected, inlineFrame = true)
                assertTrue(expected.creative.frameIsInline)
                assertEquals(listOf(legacy), changed.child.history.undo)
                assertTrue(changed.child.history.redo.isEmpty())
                assertEquals(baseline, observed.get())
                history("Undo")
                val undone = awaitTile(fixture, selected.id, "Child Undo restores v27") { it == legacy }
                assertTrue(undone.child.history.undo.isEmpty())
                assertEquals(listOf(expected), undone.child.history.redo)
                history("Redo")
                val redone = awaitTile(fixture, selected.id, "Child Redo restores identical IDs") { it == expected }
                assertEquals(changed.child.history, redone.child.history)
                assertEquals(changed.anchor, redone.anchor)
                assertEquals(changed.child.editorOwner, redone.child.editorOwner)

                // F/A/S/B needs the generalized inline predicate. Exercise the actual opposite action.
                selectTool("Frames")
                val frameControls = compose.onNodeWithTag("regular-frame-controls")
                frameControls.performScrollToNode(hasTestTag("regular-frame-order"))
                tag("regular-frame-order")
                compose.onNodeWithText("Bring frame to front", substring = false)
                    .assertIsDisplayed().assertIsNotSelected().assertIsEnabled()
                    .performTouchInput { click(center) }
                val order = requireNotNull(expected.creative.frameShapeOrder)
                val frame = order.single { it.kind == FrameShapeKind.FRAME }
                val front = expected.copy(creative = expected.creative.copy(
                    frameShapeOrder = order.filterNot { it.kind == FrameShapeKind.FRAME } + frame))
                val brought = awaitTile(fixture, selected.id, "Frame goes to the terminal slot") { it == front }
                assertFalse(brought.child.edits.creative.frameIsInline)
                assertEquals(changed.child.history.undo + expected, brought.child.history.undo)
                history("Undo")
                val restored = awaitTile(fixture, selected.id, "Undo restores F/A/S/B") { it == expected }
                assertEquals(changed.child.history.undo, restored.child.history.undo)
                assertEquals(listOf(front), restored.child.history.redo)
                assertEquals(changed.anchor, restored.anchor)
                assertEquals(changed.child.editorOwner, restored.child.editorOwner)

                val done = hasText("Done", substring = false) and hasClickAction() and isEnabled() and
                    !hasAnyAncestor(isDialog())
                compose.onNode(done).assertIsDisplayed().performTouchInput { click(center) }
                ordered = baseline.copy(photos = listOf(sibling, selected.copy(edits = expected)))
                await("Done commits only the selected tile with one parent checkpoint") {
                    val root = CollageRootRecoveryStore.read(fixture.storage).draft
                    observed.get() == ordered && root != null && root.document == ordered &&
                        root.session.documentId == changed.anchor.parentId &&
                        root.session.history.undo == listOf(baseline) && root.session.history.redo.isEmpty()
                }
                assertNull(CollageChildRecoveryStore.read(fixture.storage).draft)
                assertEquals(sibling, observed.get().photos[0])
                history("Undo")
                await("Parent Undo restores both exact original tiles") { observed.get() == baseline }
                history("Redo")
                await("Parent Redo restores the same selected IDs") { observed.get() == ordered }
                chooseCommand("Save project as…")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().performTextReplacement(savedName)
                dialogAction("Save")
                await("Named Collage contains the exact selected order") {
                    CollageStore.loadNamed(fixture.storage, savedName)?.content == ordered
                }
                assertEquals(savedName, CollageStore.loadNamed(fixture.storage, savedName)?.project?.name)
            }
            val saved = requireNotNull(CollageStore.loadNamed(fixture.storage, savedName))
            mountCollage(fixture, fitOutput) { observed ->
                openCollage(savedName)
                await("Fresh named Fit Collage") { observed.get() == ordered }
                assertEquals(sibling, observed.get().photos[0])
                assertEquals(selected.id, observed.get().photos[1].id)
                exportCollage(fixture, fitOutput, sentinel, CollageCellMode.FIT)
            }
            mountCollage(fixture, fillOutput) { observed ->
                openCollage(savedName)
                await("Fresh named Fill Collage") { observed.get() == ordered }
                compose.onNodeWithTag("collage-sections").performScrollToNode(hasText("Style", substring = false))
                tap("Style")
                compose.onNodeWithText("Fit whole photos", substring = false).assertIsSelected()
                tap("Fill tiles")
                compose.onNodeWithText("Fill tiles", substring = false).assertIsSelected()
                await("Fill setting acknowledged without changing either recipe") {
                    observed.get() == ordered.copy(layout = ordered.layout.copy(cellMode = CollageCellMode.FILL))
                }
                exportCollage(fixture, fillOutput, sentinel, CollageCellMode.FILL)
            }
            assertEquals(saved, CollageStore.loadNamed(fixture.storage, savedName))
            assertEquals(oldNamed, CollageStore.loadNamed(fixture.storage, oldName))
            assertEquals(oldWire, EditDocumentCodec.encode(requireNotNull(
                CollageStore.loadNamed(fixture.storage, oldName)).content.photos[1].edits))
            assertArrayEquals(sourceBytes, fixture.read(source))
        }
    }

    private fun fixtureDocument(inlineFrame: Boolean): EditDocument {
        val shapeId = if (inlineFrame) UUID.fromString("00000000-0000-0000-0000-000000000101") else null
        val frameId = if (inlineFrame) UUID.fromString("00000000-0000-0000-0000-000000000102") else null
        val shape = ShapeOverlay(x = .5f, y = .5f, width = .4f, height = .5f,
            color = Color.RED, filled = true, id = shapeId)
        val a = InkStroke(listOf(BrushPoint(.1f, .4f), BrushPoint(.9f, .4f)),
            color = Color.BLUE, thickness = .08f)
        val b = InkStroke(listOf(BrushPoint(.1f, .6f), BrushPoint(.9f, .6f)),
            color = Color.GREEN, thickness = .08f)
        val frame = RegularFrame(color = Color.YELLOW, width = .16f, inset = .1f, id = frameId)
        val order = if (inlineFrame) listOf(
            FrameShapeLayer(FrameShapeKind.FRAME, requireNotNull(frameId)),
            FrameShapeLayer(FrameShapeKind.SHAPE, requireNotNull(shapeId))) else null
        return EditDocument(creative = CreativeDocument(strokes = listOf(a, b), shapes = listOf(shape),
            frame = frame, frameShapeOrder = order))
    }

    private fun assertActivated(before: EditDocument, after: EditDocument, inlineFrame: Boolean) {
        val creative = after.creative
        assertEquals(2, creative.strokes.size)
        assertEquals(1, creative.shapes.size)
        val a = requireNotNull(creative.strokes[0].id)
        val b = requireNotNull(creative.strokes[1].id)
        val shape = requireNotNull(creative.shapes.single().id)
        val frame = requireNotNull(creative.frame?.id)
        assertEquals(4, setOf(a, b, shape, frame).size)
        if (inlineFrame) {
            assertEquals(before.creative.shapes.single().id, shape)
            assertEquals(before.creative.frame?.id, frame)
        }
        val inkA = FrameShapeLayer(FrameShapeKind.INK, a)
        val inkB = FrameShapeLayer(FrameShapeKind.INK, b)
        val shapeEntry = FrameShapeLayer(FrameShapeKind.SHAPE, shape)
        val frameEntry = FrameShapeLayer(FrameShapeKind.FRAME, frame)
        val expected = before.copy(creative = before.creative.copy(
            strokes = listOf(before.creative.strokes[0].copy(id = a), before.creative.strokes[1].copy(id = b)),
            shapes = listOf(before.creative.shapes.single().copy(id = shape)),
            frame = requireNotNull(before.creative.frame).copy(id = frame),
            frameShapeOrder = if (inlineFrame) listOf(frameEntry, inkA, shapeEntry, inkB)
                else listOf(inkA, shapeEntry, inkB, frameEntry)))
        assertEquals("The entire document changes only identities and the chosen typed order", expected, after)
    }

    private fun assertSplit(before: EditDocument, after: EditDocument) {
        val original = before.creative.strokes[0]
        val untouched = before.creative.strokes[1]
        val strokes = after.creative.strokes
        assertEquals(3, strokes.size)
        val left = strokes[0]
        val right = strokes[1]
        assertEquals(original.id, left.id)
        assertNotNull(right.id)
        assertNotEquals(original.id, right.id)
        assertEquals(untouched, strokes[2])
        assertEquals(original.points.first(), left.points.first())
        assertEquals(original.points.last(), right.points.last())
        assertTrue(left.points.last().x < .5f)
        assertTrue(right.points.first().x > .5f)
        assertTrue(left.points.last().x > .3f && right.points.first().x < .7f)
        assertEquals(original.copy(points = left.points), left)
        assertEquals(original.copy(points = right.points, id = right.id), right)
        val shape = requireNotNull(before.creative.shapes.single().id)
        val frame = requireNotNull(before.creative.frame?.id)
        val ids = listOf(requireNotNull(left.id), requireNotNull(right.id), requireNotNull(untouched.id), shape, frame)
        assertEquals(ids.size, ids.toSet().size)
        val order = listOf(FrameShapeLayer(FrameShapeKind.INK, ids[0]),
            FrameShapeLayer(FrameShapeKind.INK, ids[1]), FrameShapeLayer(FrameShapeKind.SHAPE, shape),
            FrameShapeLayer(FrameShapeKind.INK, ids[2]), FrameShapeLayer(FrameShapeKind.FRAME, frame))
        assertEquals(before.copy(creative = before.creative.copy(strokes = strokes, frameShapeOrder = order)), after)
    }

    private fun assertCommit(before: NativeRegularState, after: NativeRegularState, document: EditDocument) {
        assertEquals(document, after.document)
        assertEquals(before.history.undo + before.document, after.history.undo)
        assertTrue(after.history.redo.isEmpty())
        assertEquals(before.contentRevision + 1L, after.contentRevision)
        assertEquals(before.ownerId, after.ownerId)
        assertEquals(before.sourceId, after.sourceId)
        assertEquals(before.sourceRevision, after.sourceRevision)
        assertEquals(before.uri, after.uri)
        assertEquals(before.ordinaryOriginalProof, after.ordinaryOriginalProof)
        assertEquals(before.precision, after.precision)
        assertEquals(before.precisionFormat, after.precisionFormat)
        assertEquals(before.entry, after.entry)
        assertEquals(before.clean, after.clean)
        assertEquals(before.reset, after.reset)
        assertEquals(before.savedRef, after.savedRef)
    }

    private fun selectedShape(editor: RegularDngEditor, owner: String, document: EditDocument) =
        editor.awaitRegular { it.ownerId == owner && it.document == document &&
            it.viewport?.let { view -> view.tool == "SHAPES" && view.selectedObjectIndex == 0 } == true }

    private fun selectTool(label: String) {
        val tools = compose.onAllNodesWithTag("photo-tools", useUnmergedTree = true)
        val processing = compose.onAllNodesWithText("Processing…", substring = false)
        await("Mounted toolbar ready for " + label) {
            tools.fetchSemanticsNodes().size == 1 && processing.fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("photo-tools", useUnmergedTree = true)
            .performScrollToNode(hasText(label, substring = false))
        tap(label)
    }

    private fun openShapeActions() = tag("regular-shape-actions")
    private fun openInkChooser(placed: Boolean = false) {
        openShapeActions()
        tag("regular-shape-action-above-ink", scroll = true)
        await("Stroke chooser mounted") {
            compose.onAllNodesWithText("Place shape above stroke", substring = false).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("regular-shape-above-ink-0").assertIsDisplayed()
            .assert(hasText(if (placed) "Stroke 1 ✓" else "Stroke 1", substring = false))
    }

    private fun drawAction(label: String) {
        val action = hasText(label, substring = false) and hasClickAction()
        compose.onNodeWithTag("regular-draw-actions").performScrollToNode(action)
        compose.onNode(action).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun eraseOnlyFirstStroke() {
        val canvasDescription = "Photo editing canvas. Tap to hide or show tools."
        val canvas = compose.onNodeWithContentDescription(canvasDescription)
        val tools = compose.onNodeWithTag("photo-tools", useUnmergedTree = true)
        canvas.assertIsDisplayed().assert(hasStateDescription("Editing controls shown"))
            .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        await("Hidden canvas and removed tools before Eraser") {
            compose.onAllNodes(hasContentDescription(canvasDescription) and
                hasStateDescription("Editing controls hidden")).fetchSemanticsNodes().size == 1 &&
                compose.onAllNodesWithTag("photo-tools", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        tools.assertDoesNotExist()
        val size = canvas.fetchSemanticsNode().size
        val scale = min(size.width / 320f, size.height / 240f)
        val w = 320f * scale
        val h = 240f * scale
        val left = (size.width - w) / 2f
        val top = (size.height - h) / 2f
        canvas.performTouchInput {
            down(Offset(left + w * .5f, top + h * .3f))
            try {
                for (i in 1..20) moveTo(Offset(left + w * .5f, top + h * (.3f + .2f * i / 20f)))
            } finally { up() }
        }
        compose.waitForIdle()
        if (!tools.isDisplayed()) {
            canvas.assert(hasStateDescription("Editing controls hidden"))
                .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        }
        await("Shown canvas and visible tools after Eraser") {
            compose.onAllNodes(hasContentDescription(canvasDescription) and
                hasStateDescription("Editing controls shown")).fetchSemanticsNodes().size == 1 &&
                tools.isDisplayed()
        }
        tools.assertIsDisplayed()
    }

    private fun saveRegularAs(editor: RegularDngEditor, name: String) {
        check(name.length <= 28)
        editor.openMountedPhotoOption("Save project as…")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().performTextReplacement(name)
        dialogAction("Save")
        await("Named Regular Save acknowledged") {
            compose.onAllNodesWithText("Project saved on your phone", substring = false).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private data class Pixels(val width: Int, val height: Int, val pixels: IntArray) {
        fun at(x: Int, y: Int): Int = pixels[y * width + x]
    }

    private fun readPng(bytes: ByteArray, width: Int, height: Int): Pixels {
        val options = BitmapFactory.Options()
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        try {
            assertEquals("image/png", options.outMimeType)
            assertEquals(width, bitmap.width)
            assertEquals(height, bitmap.height)
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            return Pixels(width, height, pixels)
        } finally { bitmap.recycle() }
    }

    private fun exportRegular(editor: RegularDngEditor, fixture: RegularDngWorkspace, output: Uri,
        sentinel: ByteArray): Pixels {
        editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
        await("Regular PNG completion at 320 × 240", 45_000) {
            compose.onAllNodesWithText("Saved 320 × 240 • Original unchanged", substring = false)
                .fetchSemanticsNodes().isNotEmpty() && completePng(fixture.read(output))
        }
        return readPng(fixture.read(output), 320, 240)
    }

    private fun assertWitness(image: Pixels, ordered: Boolean) {
        assertEquals(if (ordered) Color.RED else Color.BLUE, image.at(160, 96))
        assertEquals(Color.GREEN, image.at(160, 144))
        assertEquals(Color.BLUE, image.at(64, 96))
        assertEquals("The terminal front Frame stays above painted ink", Color.YELLOW, image.at(36, 96))
    }

    private fun awaitTile(fixture: RegularDngWorkspace, tileId: String, phase: String,
        matches: (EditDocument) -> Boolean): CollageChildRecoveryStore.Draft {
        var found: CollageChildRecoveryStore.Draft? = null
        try {
            await(phase) {
                val snapshot = CollageChildRecoveryStore.read(fixture.storage)
                found = snapshot.draft
                snapshot.version != null && found?.let {
                    it.anchor.tileId == tileId && matches(it.child.edits)
                } == true
            }
        } catch (failure: ComposeTimeoutException) {
            failure.addSuppressed(AssertionError("Tile " + tileId + ", observed=" + found?.anchor?.tileId +
                ", revision=" + found?.child?.revision + ", order=" + found?.child?.edits?.creative?.frameShapeOrder))
            throw failure
        }
        return requireNotNull(found)
    }

    private fun exportCollage(fixture: RegularDngWorkspace, output: Uri, sentinel: ByteArray, mode: CollageCellMode) {
        chooseCommand("Export image…")
        tap("JPEG · JPG  ▾")
        tap("PNG · Lossless")
        assertArrayEquals(sentinel, fixture.read(output))
        tap("Save PNG")
        await("Collage PNG completion", 45_000) {
            compose.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                completePng(fixture.read(output))
        }
        val png = readPng(fixture.read(output), 1600, 1600)
        // Two stacked 1600×800 cells. Fit: scale10/3, left800/3, top800.
        // Fill: scale5, left0, top600. The samples are far inside opaque geometry.
        val yA = if (mode == CollageCellMode.FIT) 1120 else 1080
        val yB = if (mode == CollageCellMode.FIT) 1280 else 1320
        val xOuter = if (mode == CollageCellMode.FIT) 480 else 320
        val xFrameOverlap = if (mode == CollageCellMode.FIT) 387 else 180
        assertEquals("Selected Shape above chosen A", Color.RED, png.at(800, yA))
        assertEquals("Selected B remains above Shape", Color.GREEN, png.at(800, yB))
        assertEquals("Selected A remains outside Shape", Color.BLUE, png.at(xOuter, yA))
        assertEquals("Frame before Ink must not fall back to the front", Color.BLUE, png.at(xFrameOverlap, yA))
        assertEquals("Sibling keeps its original Shape/A/B order", Color.BLUE, png.at(800, yA - 800))
        assertEquals(Color.GREEN, png.at(800, yB - 800))
        assertEquals(Color.BLUE, png.at(xOuter, yA - 800))
        assertEquals(Color.BLUE, png.at(xFrameOverlap, yA - 800))
        // White at alpha 128 over opaque black; probes are inside the 24 px border and beyond it.
        assertEquals("Sibling layout border", Color.rgb(128, 128, 128), png.at(800, 2))
        assertEquals("Selected layout border", Color.rgb(128, 128, 128), png.at(800, 802))
        assertEquals("Sibling interior excludes the layout border", Color.BLACK, png.at(800, 20))
        assertEquals("Selected interior excludes the layout border", Color.BLACK, png.at(800, 820))
    }

    private fun mountCollage(fixture: RegularDngWorkspace, destination: Uri? = null,
        test: (AtomicReference<CollageDocument>) -> Unit) {
        val initial = CollageDocument()
        val observed = AtomicReference(initial)
        val document = mutableStateOf(initial)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir() = fixture.storage.filesDir
                    override fun getCacheDir() = fixture.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                        fixture.storage.getSharedPreferences(name, Context.MODE_PRIVATE)
                }
                val registry: ActivityResultRegistryOwner = if (destination == null) activity else object : ActivityResultRegistryOwner {
                    override val activityResultRegistry = object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                            input: I, options: ActivityOptionsCompat?) {
                            check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                            assertEquals("image/png", input.type)
                            dispatchResult(code, Activity.RESULT_OK, Intent().setData(destination))
                        }
                    }
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides registry) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            CollageWorkspaceScreen(document.value, { document.value = it; observed.set(it) }, {})
                        }
                    }
                }
            }
            test(observed)
        }
    }

    private fun openCollage(name: String) {
        chooseCommand("Open project…")
        dialogAction(name)
        dialogAction("Open")
        await("Named Collage preview mounted") {
            compose.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun editSecondTile() {
        compose.onNodeWithTag("collage-sections").performScrollToNode(hasText("Photos", substring = false))
        tap("Photos")
        tap("Photo 2")
        compose.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Edit selected", substring = false))
        tap("Edit selected")
        await("Selected Collage child mounted") { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
    }

    private fun history(label: String) = compose.onNodeWithContentDescription(label, substring = false)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

    private fun tag(value: String, scroll: Boolean = false) {
        val node = compose.onNodeWithTag(value)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }
    private fun tap(value: String) = compose.onNodeWithText(value, substring = false)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    private fun chooseCommand(label: String) {
        tag("workspace-options")
        tap(label)
    }
    private fun dialogAction(label: String) {
        val selector = hasText(label, substring = false) and hasAnyAncestor(isDialog())
        await("Dialog action " + label) { compose.onAllNodes(selector).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(selector).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }
    private fun await(phase: String, timeout: Long = 15_000, condition: () -> Boolean) {
        try { compose.waitUntil(timeout) { condition() } }
        catch (failure: ComposeTimeoutException) {
            failure.addSuppressed(AssertionError("RegularInkOrderUiTest waiting for: " + phase))
            throw failure
        }
    }

    private fun solidPng(color: Int = Color.WHITE): ByteArray = ByteArrayOutputStream().also { output ->
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        } finally { bitmap.recycle() }
    }.toByteArray()

    private fun completePng(bytes: ByteArray): Boolean = bytes.size >= 32 &&
        bytes[bytes.size - 8] == 73.toByte() && bytes[bytes.size - 7] == 69.toByte() &&
        bytes[bytes.size - 6] == 78.toByte() && bytes[bytes.size - 5] == 68.toByte()

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
}

package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.PhotoProjectFiles
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.ShapeKind
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.TextBackdrop
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.EditTab
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCaptionOrderRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun captionOrderMovesOneOccurrenceWithOneUndoAndExactNamedOutput() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val sentinel = byteArrayOf(12, 74, 55, 29)
        val name = "Caption order fixture"
        val before = edit(listOf(red, red, blue))
        val front = edit(listOf(red, blue, red))
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("caption-order-original", original)
            val beforeOutput = fixture.png("caption-order-blue", sentinel)
            val frontOutput = fixture.png("caption-order-red", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, source, before))
            fixture.withEditor(compose) { editor ->
                editor.openProject(name)
                val captured = editor.awaitRegular { it.uri == source && it.document == before && it.savedRef != null }
                selectText()
                selectCaption("Text 1")
                openOrder()
                compose.onNodeWithTag("regular-caption-order-backward").assertIsDisplayed().assertIsNotEnabled()
                move("forward")
                selectSlotForAssertion("Text 2")
                assertEquals(captured, editor.awaitRegular { it.ownerId == captured.ownerId })
                openOrder()
                move("forward")
                val newFront = editor.awaitRegular { it.ownerId == captured.ownerId && it.document == front }
                assertEquals(captured.history.undo.size + 1, newFront.history.undo.size)
                assertEquals(captured.document, newFront.history.undo.last())
                selectSlotForAssertion("Text 3")
                openOrder()
                compose.onNodeWithTag("regular-caption-order-forward").assertIsDisplayed().assertIsNotEnabled()
                move("backward")
                val back = editor.awaitRegular { it.ownerId == captured.ownerId && it.document == before }
                assertEquals(newFront.history.undo.size + 1, back.history.undo.size)
                assertEquals(front, back.history.undo.last())
                editor.sendOrdinaryPng(beforeOutput) { assertArrayEquals(sentinel, fixture.read(beforeOutput)) }
                editor.waitText("Saved 96 × 72", substring = true)
                assertPixels(fixture.read(beforeOutput), Blue)
                editor.undo()
                editor.awaitRegular { it.ownerId == captured.ownerId && it.document == front }
                editor.redo()
                editor.awaitRegular { it.ownerId == captured.ownerId && it.document == before }
                editor.undo()
                editor.awaitRegular { it.ownerId == captured.ownerId && it.document == front }
                tap("Options")
                tap("Save project")
                editor.waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(front, named.content.document)
                editor.awaitRegular { it.ownerId == captured.ownerId && it.savedRef == named.project && it.clean == front }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.savedRef != null && it.uri == source && it.document == front }
                editor.openProject(name)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.uri == source &&
                    it.savedRef == cold.savedRef && it.document == front }
                editor.sendOrdinaryPng(frontOutput) { assertArrayEquals(sentinel, fixture.read(frontOutput)) }
                editor.waitText("Saved 96 × 72", substring = true)
                assertPixels(fixture.read(frontOutput), Red)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun directCaptionOrderMovesTheSelectedEqualOccurrenceAndKeepsNamedPixels() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val original = solidSource()
        val name = "Direct caption order"
        val sentinel = byteArrayOf(45, 22, 61)
        val markerA = red.copy(content = "A", x = .20f, y = .75f, width = .20f, height = .18f,
            backdrop = TextBackdrop(color = Color.GREEN, opacity = 1f))
        val markerB = red.copy(content = "B", x = .49f, y = .75f, width = .20f, height = .18f,
            backdrop = TextBackdrop(color = Color.MAGENTA, opacity = 1f))
        val before = edit(listOf(red, blue, red, markerA, markerB))
        val front = edit(listOf(red, blue, markerA, markerB, red))
        val back = edit(listOf(red, red, blue, markerA, markerB))

        RegularDngWorkspace(instrumentation.targetContext).use { fixture ->
            val source = fixture.png("caption-direct-order-original", original)
            val frontOutput = fixture.png("caption-direct-order-front", sentinel)
            val backOutput = fixture.png("caption-direct-order-back", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, source, before))

            fixture.withEditor(compose) { editor ->
                editor.openProject(name)
                val opened = editor.awaitRegular { it.uri == source && it.document == before && it.savedRef != null }
                fun awaitSlot(document: EditDocument, index: Int) = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == source && it.document == document &&
                        it.viewport?.tool == EditTab.TEXT.name && it.viewport?.selectedObjectIndex == index
                }
                selectText()
                selectCaption("Text 3")
                selectSlotForAssertion("Text 3")
                val selected = awaitSlot(before, 2)
                openOrder()
                val backAction = compose.onNodeWithTag("regular-caption-order-back").assertIsDisplayed().assertIsEnabled()
                val retiredBack = requireNotNull(backAction.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                fun awaitOrderClosed() = compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("regular-caption-order-back").fetchSemanticsNodes().isEmpty()
                }
                move("front")
                awaitOrderClosed()
                selectSlotForAssertion("Text 5")
                val atFront = awaitSlot(front, 4)
                assertEquals(selected.history.undo + before, atFront.history.undo)
                assertTrue(atFront.history.redo.isEmpty())

                openOrder()
                compose.onNodeWithTag("regular-caption-order-front").assertIsDisplayed().assertIsNotEnabled()
                compose.runOnIdle { retiredBack() }
                backAction.assertIsDisplayed().assertIsEnabled()
                assertEquals(atFront, awaitSlot(front, 4))
                move("back")
                selectSlotForAssertion("Text 1")
                val atBack = awaitSlot(back, 0)
                assertEquals(atFront.history.undo + front, atBack.history.undo)
                assertTrue(atBack.history.redo.isEmpty())

                openOrder()
                backAction.assertIsDisplayed().assertIsNotEnabled()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                awaitOrderClosed()
                editor.undo()
                val undone = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == front && it.history.redo == listOf(back)
                }
                assertEquals(atFront.history.undo, undone.history.undo)
                editor.sendOrdinaryPng(frontOutput) { assertArrayEquals(sentinel, fixture.read(frontOutput)) }
                editor.waitText("Saved 96 × 72", substring = true)
                assertPixels(fixture.read(frontOutput), Red)
                editor.redo()
                val redone = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == back && it.history == atBack.history
                }
                assertEquals(opened.savedRef, redone.savedRef)

                tap("Options")
                tap("Save project")
                editor.waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(back, saved.content.document)
                editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == saved.project && it.clean == back }
            }
            fixture.withEditor(compose) { editor ->
                val restored = editor.awaitRegular { it.savedRef != null && it.uri == source && it.document == back }
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.ownerId != restored.ownerId && it.uri == source &&
                    it.savedRef == restored.savedRef && it.document == back }
                compose.waitUntil(15_000) {
                    compose.onAllNodes(hasTestTag("workspace-options") and isEnabled()).fetchSemanticsNodes().size == 1
                }
                editor.sendOrdinaryPng(backOutput) { assertArrayEquals(sentinel, fixture.read(backOutput)) }
                editor.waitText("Saved 96 × 72", substring = true)
                assertPixels(fixture.read(backOutput), Blue)
                val active = editor.awaitRegular { it.ownerId == reopened.ownerId && it.savedRef == reopened.savedRef }
                assertEquals(back, active.document)
                assertEquals(reopened.history, active.history)
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun selectedCollageTileAppliesCaptionOrderWithoutChangingTheOtherTile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val name = "Collage caption ordering"
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("identical-collage-caption-sources", original)
            val hash = MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val identity = ProMaskSourceRef(hash, original.size.toLong(), ProPixelSize(96, 72))
            val sibling = CollagePhoto(uri.toString(), edit(listOf(blue)), sourceIdentity = identity)
            val selected = CollagePhoto(uri.toString(), edit(listOf(red, blue)), sourceIdentity = identity)
            val before = CollageDocument(listOf(sibling, selected))
            val after = before.copy(photos = listOf(sibling, selected.copy(edits = edit(listOf(blue, red)))))
            assertTrue(CollageStore.save(fixture.storage, name, before))
            mountCollage(fixture) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == before }
                editSecondTile()
                selectText()
                selectCaption("Text 1")
                fun holdCaptionAction(label: String): () -> Boolean {
                    compose.onNodeWithTag("regular-text-layers")
                        .performScrollToNode(hasText(label, substring = false))
                    lateinit var held: () -> Boolean
                    compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.OnClick) { held = it }
                    return held
                }
                val staleDelete = holdCaptionAction("Delete")
                val staleDuplicate = holdCaptionAction("Duplicate")
                openOrder()
                move("forward")
                selectSlotForAssertion("Text 2")
                compose.runOnIdle {
                    staleDelete()
                    staleDuplicate()
                }
                selectSlotForAssertion("Text 2")
                assertEquals(before, observed.get())
                tap("Done")
                compose.waitUntil(15_000) { observed.get() == after }
                assertEquals(sibling, observed.get().photos.first())
                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == before }
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == after }
                chooseCollageCommand("Save project")
                dialogAction("Save")
                compose.waitUntil(15_000) { CollageStore.loadNamed(fixture.storage, name)?.content == after }
            }
            mountCollage(fixture) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == after }
                assertEquals(sibling, observed.get().photos.first())
                assertEquals(identity, observed.get().photos[1].sourceIdentity)
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    @Test fun selectedCollageCaptionSizeKeepsItsOwnTileAndNamedParent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val baselineName = "Collage caption base"
        val editedName = "Collage caption size"
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("collage-caption-size", original)
            val hash = MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val identity = ProMaskSourceRef(hash, original.size.toLong(), ProPixelSize(96, 72))
            val sibling = CollagePhoto(uri.toString(), edit(listOf(red)), sourceIdentity = identity)
            val selected = CollagePhoto(uri.toString(), edit(listOf(red, blue)), sourceIdentity = identity)
            val before = CollageDocument(listOf(sibling, selected))
            val requested = .2f
            val updated = selected.copy(edits = edit(listOf(red, blue.copy(size = requested))))
            val after = before.copy(photos = listOf(sibling, updated))
            assertTrue(CollageStore.save(fixture.storage, baselineName, before))
            val savedBaseline = requireNotNull(CollageStore.loadNamed(fixture.storage, baselineName))

            mountCollage(fixture) { observed ->
                openCollage(baselineName)
                compose.waitUntil(15_000) { observed.get() == before }
                editSecondTile()
                selectText()
                selectCaption("Text 2")
                compose.onNodeWithTag("regular-text-controls")
                    .performScrollToNode(hasText("Size", substring = false))
                tap("Size")
                val size = compose.onNodeWithContentDescription("Adjust Size", substring = false)
                fun progress(): Float = size.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                val retired = requireNotNull(size.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
                assertEquals(blue.size, progress(), .0001f)
                size.performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(requested)) }
                assertEquals(requested, progress(), .0001f)
                compose.runOnIdle { retired(.08f) }
                assertEquals(requested, progress(), .0001f)
                selectSlotForAssertion("Text 2")
                assertEquals(before, observed.get())

                tap("Done")
                compose.waitUntil(15_000) { observed.get() == after }
                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performTouchInput { click(center) }
                compose.waitUntil(15_000) { observed.get() == before }
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performTouchInput { click(center) }
                compose.waitUntil(15_000) { observed.get() == after }
                chooseCollageCommand("Save project as…")
                val nameField = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                nameField.assertIsDisplayed().performTextReplacement(editedName)
                dialogAction("Save")
                compose.waitUntil(15_000) { CollageStore.loadNamed(fixture.storage, editedName)?.content == after }
                assertEquals(savedBaseline, CollageStore.loadNamed(fixture.storage, baselineName))
            }
            mountCollage(fixture) { observed ->
                openCollage(editedName)
                compose.waitUntil(15_000) { observed.get() == after }
                assertEquals(sibling, observed.get().photos[0])
                assertEquals(identity, observed.get().photos[1].sourceIdentity)
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    @Test fun retiredCaptionSizeCannotReplaceOrFinishTheNextCaptionsDrag() {
        val original = solidSource()
        val name = "Owned caption size"
        val sentinel = byteArrayOf(26, 84, 12)
        val first = red.copy(content = "H", x = .25f, y = .35f, width = .32f, height = .40f, size = .12f)
        val second = blue.copy(content = "H", x = .75f, y = .35f, width = .32f, height = .40f,
            paragraph = null)
        val before = edit(listOf(first, second))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("owned-caption-source", original)
            val output = fixture.png("owned-caption-export", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, source, before))
            lateinit var after: EditDocument
            fixture.withEditor(compose) { editor ->
                editor.openProject(name)
                val opened = editor.awaitRegular { it.uri == source && it.document == before && it.savedRef != null }
                selectText()
                selectCaption("Text 1")
                compose.onNodeWithTag("regular-text-controls")
                    .performScrollToNode(hasText("Size", substring = false))
                tap("Size")
                val size = compose.onNodeWithContentDescription("Adjust Size", substring = false)
                fun progress(): Float = size.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                val retired = requireNotNull(size.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)

                selectCaption("Text 2")
                selectSlotForAssertion("Text 2")
                val selected = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == before && it.viewport?.selectedObjectIndex == 1
                }
                compose.runOnIdle { retired(.024f) }
                assertEquals(second.size, progress(), .0001f)
                assertEquals(selected, editor.awaitRegular { it.ownerId == selected.ownerId })
                val retiringAfterRelease = requireNotNull(size.fetchSemanticsNode()
                    .config[SemanticsActions.SetProgress].action)

                var pointerHeld = false
                val held: Float
                try {
                    size.performTouchInput {
                        down(Offset(width * .34f, center.y))
                        pointerHeld = true
                        moveTo(Offset(width * .62f, center.y))
                    }
                    held = progress()
                    assertTrue("The fresh drag must change the mounted Size value.", held > .12f)
                    compose.runOnIdle { retired(.024f) }
                    assertEquals("A retired action must not replace the live draft.", held, progress(), .0001f)
                    assertEquals(selected, editor.awaitRegular { it.ownerId == selected.ownerId })

                    size.performTouchInput {
                        moveTo(Offset(width * .84f, center.y))
                        up()
                        pointerHeld = false
                    }
                } finally {
                    if (pointerHeld) compose.onRoot().performTouchInput { cancel() }
                }
                val finalSize = progress()
                assertTrue("A second move in the same drag must take effect.", finalSize > held + .015f)
                val dragged = before.copy(creative = before.creative.copy(
                    text = listOf(first, second.copy(size = finalSize))))
                val changed = editor.awaitRegular { it.ownerId == selected.ownerId && it.document == dragged }
                assertEquals(selected.history.undo + before, changed.history.undo)
                assertTrue(changed.history.redo.isEmpty())
                assertEquals(first, changed.document.creative.text[0])
                selectSlotForAssertion("Text 2")
                compose.runOnIdle { retiringAfterRelease(.04f) }
                assertEquals("The completed Size control must be retired on the same caption.", finalSize, progress(), .0001f)
                assertEquals(changed, editor.awaitRegular { it.ownerId == selected.ownerId })

                val freshSize = .228f
                assertTrue("Fresh Size action must request a different value.", freshSize > finalSize + .005f)
                size.assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(freshSize)) }
                after = before.copy(creative = before.creative.copy(
                    text = listOf(first, second.copy(size = freshSize))))
                val fresh = editor.awaitRegular { it.ownerId == selected.ownerId && it.document == after }
                assertEquals(changed.history.undo + dragged, fresh.history.undo)
                assertTrue(fresh.history.redo.isEmpty())

                editor.undo()
                editor.awaitRegular { it.ownerId == selected.ownerId && it.document == dragged }
                editor.undo()
                editor.awaitRegular { it.ownerId == selected.ownerId && it.document == before }
                editor.redo()
                editor.awaitRegular { it.ownerId == selected.ownerId && it.document == dragged }
                editor.redo()
                editor.awaitRegular { it.ownerId == selected.ownerId && it.document == after && it.history == fresh.history }

                try {
                    size.performTouchInput {
                        down(Offset(width * .32f, center.y))
                        pointerHeld = true
                        moveTo(Offset(width * .57f, center.y))
                    }
                    assertTrue("Size must have an active draft before Back.", progress() < freshSize - .03f)
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    assertEquals("Back must discard the held Size draft.", freshSize, progress(), .0001f)
                } finally {
                    if (pointerHeld) {
                        compose.onRoot().performTouchInput { cancel() }
                        pointerHeld = false
                    }
                }
                val beforeCanvasDrag = editor.awaitRegular {
                    it.ownerId == selected.ownerId && it.document == after && it.history == fresh.history
                }

                val controls = compose.onNodeWithTag("regular-text-controls")
                controls.performScrollToNode(hasText("Width", substring = false))
                val widthChip = compose.onNode(hasText("Width", substring = false) and
                    hasAnyAncestor(hasTestTag("regular-text-controls")))
                val canvas = compose.onNodeWithTag("editable-object").assertIsDisplayed()
                fun guideLeft(): Int {
                    val image = canvas.captureToImage().asAndroidBitmap()
                    val row = IntArray(image.width)
                    var left = image.width
                    for (y in 0 until image.height) {
                        image.getPixels(row, 0, row.size, 0, y, row.size, 1)
                        val pixel = row.indexOfFirst { color ->
                            Color.red(color) in 150..162 && Color.green(color) in 227..239 &&
                                Color.blue(color) in 197..209
                        }
                        if (pixel >= 0) left = minOf(left, pixel)
                    }
                    assertTrue("The mounted caption guide must be visible.", left < image.width)
                    return left
                }
                val initialGuide = guideLeft()
                var end = Offset.Zero
                try {
                    canvas.performTouchInput {
                        val photoWidth = minOf(width.toFloat(), height * (96f / 72f))
                        val photoHeight = photoWidth * (72f / 96f)
                        val start = Offset((width - photoWidth) / 2f + second.x * photoWidth,
                            (height - photoHeight) / 2f + second.y * photoHeight)
                        end = start - Offset(photoWidth * .16f, 0f)
                        down(start)
                        pointerHeld = true
                        moveTo(start - Offset(photoWidth * .08f, 0f))
                    }
                    assertTrue("The first live canvas move must shift the guide.", guideLeft() < initialGuide - 5)
                    // Activate the current property through accessibility without injecting a second canvas pointer.
                    widthChip.assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
                    compose.onNodeWithContentDescription("Adjust Width", substring = false)
                        .assertIsDisplayed().assertIsEnabled()
                    assertEquals(beforeCanvasDrag, editor.awaitRegular { it.ownerId == selected.ownerId })

                    canvas.performTouchInput {
                        moveTo(end)
                        up()
                        pointerHeld = false
                    }
                } finally {
                    if (pointerHeld) compose.onRoot().performTouchInput { cancel() }
                }
                val moved = editor.awaitRegular {
                    it.ownerId == selected.ownerId && it.document.creative.text[1].x < second.x - .12f
                }
                val movedX = moved.document.creative.text[1].x
                assertEquals(second.x - .16f, movedX, .005f)
                val expectedMoved = after.copy(creative = after.creative.copy(
                    text = listOf(first, after.creative.text[1].copy(x = movedX))))
                assertEquals(expectedMoved, moved.document)
                assertEquals(beforeCanvasDrag.history.undo + after, moved.history.undo)
                assertTrue(moved.history.redo.isEmpty())
                editor.undo()
                val restored = editor.awaitRegular { it.ownerId == selected.ownerId && it.document == after }
                assertEquals(beforeCanvasDrag.history.undo, restored.history.undo)
                assertEquals(listOf(moved.document), restored.history.redo)

                tap("Options")
                tap("Save project")
                editor.waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(after, saved.content.document)
                editor.awaitRegular { it.ownerId == selected.ownerId && it.savedRef == saved.project && it.clean == after }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.uri == source && it.document == after && it.savedRef != null }
                editor.openProject(name, restoredPhoto = true)
                editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == cold.savedRef && it.document == after }
                editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 96 × 72", substring = true)
            }
            val bytes = fixture.read(output)
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(96, bitmap.width)
                assertEquals(72, bitmap.height)
                assertEquals(Red, bitmap.getPixel(15, 24))
                assertEquals(Blue, bitmap.getPixel(61, 24))
                assertEquals(Yellow, bitmap.getPixel(88, 61))
                assertEquals(Base, bitmap.getPixel(46, 20))
                // Judge the glyph against its opaque backing. The small antialiased H need
                // not have any pixels whose white ink completely covers the backing.
                fun assertCaptionInk(
                    label: String,
                    centerX: Int,
                    backing: Int,
                    size: Float,
                    otherSize: Float,
                    contrastChannel: (Int) -> Int
                ) {
                    val floor = contrastChannel(backing)
                    val threshold = (255 - floor) / 8
                    fun ink(image: Bitmap, x: Int, y: Int): Int =
                        (contrastChannel(image.getPixel(x, y)) - floor - threshold).coerceAtLeast(0)

                    fun overlap(referenceSize: Float): Float {
                        val reference = Bitmap.createBitmap(96, 72, Bitmap.Config.ARGB_8888)
                        try {
                            reference.eraseColor(backing)
                            val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = Color.WHITE
                                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                                textAlign = Paint.Align.CENTER
                                textSize = referenceSize
                            }
                            val baseline = 25.2f - (brush.ascent() + brush.descent()) / 2f
                            Canvas(reference).drawText("H", centerX.toFloat(), baseline, brush)
                            var intersection = 0
                            var union = 0
                            // Stay inside the flat, opaque part of the real caption backing.
                            for (y in 14..36) {
                                for (x in (centerX - 12)..(centerX + 12)) {
                                    val expected = ink(reference, x, y)
                                    val actual = ink(bitmap, x, y)
                                    intersection += minOf(expected, actual)
                                    union += maxOf(expected, actual)
                                }
                            }
                            return intersection.toFloat() / union.coerceAtLeast(1)
                        } finally {
                            reference.recycle()
                        }
                    }

                    val expected = overlap(size)
                    val swapped = overlap(otherSize)
                    assertTrue("$label H at x=$centerX, size=$size: overlap=$expected, swapped=$swapped",
                        expected >= .72f && expected >= swapped + .20f)
                }

                val unchangedSize = .12f * 72f
                val enlargedSize = .228f * 72f
                assertCaptionInk("Unchanged", 24, Red, unchangedSize, enlargedSize) { Color.blue(it) }
                assertCaptionInk("Enlarged", 72, Blue, enlargedSize, unchangedSize) { Color.red(it) }
            } finally {
                bitmap.recycle()
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun preciseCaptionPlacementIsAtomicAndRendersOnTheNamedStandaloneOwner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val name = "Precise caption fixture"
        val sentinel = byteArrayOf(19, 33, 91)
        val nearby = blue.copy(x = .2f, y = .66f, width = .18f, height = .25f)
        val before = edit(listOf(placedCaption, nearby))
        val wanted = placedCaption.copy(x = .72f, y = .4f, width = .48f, height = .20f, rotation = 33f)
        val after = edit(listOf(wanted, nearby))
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("caption-placement-source", original)
            val output = fixture.png("caption-placement-export", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, source, before))
            fixture.withEditor(compose) { editor ->
                editor.openProject(name)
                val initial = editor.awaitRegular { it.uri == source && it.document == before && it.savedRef != null }
                selectText()
                selectCaption("Text 1")
                openPlacement()
                placement("apply").assertIsDisplayed().assertIsNotEnabled()
                setPlacement("x", "72")
                setPlacement("width", "6.99")
                placement("apply").assertIsDisplayed().assertIsNotEnabled()
                placement("cancel").assertIsDisplayed().performTouchInput { click(center) }
                placement("apply").assertDoesNotExist()
                assertEquals(initial, editor.awaitRegular { it.ownerId == initial.ownerId })

                openPlacement()
                setPlacement("x", "72")
                setPlacement("y", "40,0")
                setPlacement("width", "48")
                setPlacement("height", "20")
                setPlacement("rotation", "33")
                applyPlacement()
                val moved = editor.awaitRegular { it.ownerId == initial.ownerId && it.document == after }
                assertEquals(initial.history.undo + initial.document, moved.history.undo)
                assertEquals(nearby, moved.document.creative.text[1])
                selectSlotForAssertion("Text 1")
                editor.undo()
                editor.awaitRegular { it.ownerId == initial.ownerId && it.document == before }
                editor.redo()
                editor.awaitRegular { it.ownerId == initial.ownerId && it.document == after }

                tap("Options")
                tap("Save project")
                editor.waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                editor.awaitRegular { it.ownerId == initial.ownerId && it.savedRef == saved.project && it.clean == after }
                assertEquals(after, saved.content.document)
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.savedRef != null && it.uri == source && it.document == after }
                editor.openProject(name)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.uri == source &&
                    it.savedRef == cold.savedRef && it.document == after }
                editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 96 × 72", substring = true)
                assertPreciseCaptionPixels(fixture.read(output))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun namedNarrowCaptionKeepsWidthThroughPreciseAndWidthUndo() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val name = "Five percent caption"
        val narrow = placedCaption.copy(width = .05f)
        val peer = blue.copy(x = .20f, y = .66f, width = .18f, height = .25f)
        val before = edit(listOf(narrow, peer))
        val movedCaption = narrow.copy(x = .72f)
        val moved = edit(listOf(movedCaption, peer))
        val widened = edit(listOf(movedCaption.copy(width = .06f), peer))
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("narrow-caption-source", original)
            assertTrue(ProjectStore.save(fixture.storage, name, source, before))
            val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
            assertEquals(source, named.content.image)
            assertEquals(before, named.content.document)
            assertEquals(.05f, named.content.document.creative.text.first().width, 0f)
            val row = requireNotNull(PhotoProjectFiles.readIndex(fixture.storage)).single { it.project == named.project }
            val payload = PhotoProjectFiles.payloadFile(fixture.storage, requireNotNull(row.generation))
            val index = PhotoProjectFiles.indexFile(fixture.storage)
            val payloadBytes = payload.readBytes()
            val indexBytes = index.readBytes()

            fun assertNamedAndOriginalKept() {
                assertEquals(named, ProjectStore.loadNamed(fixture.storage, name))
                assertArrayEquals(payloadBytes, payload.readBytes())
                assertArrayEquals(indexBytes, index.readBytes())
                assertArrayEquals(original, fixture.read(source))
            }

            fixture.withEditor(compose) { editor ->
                editor.openProject(name)
                val opened = editor.awaitRegular {
                    it.uri == source && it.savedRef == named.project && it.document == before
                }
                selectText()
                selectCaption("Text 1")
                selectSlotForAssertion("Text 1")

                openPlacement()
                val preciseWidth = placement("width").performScrollTo().assertIsDisplayed().assertIsEnabled()
                assertEquals("5", preciseWidth.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                placement("apply").assertIsDisplayed().assertIsNotEnabled()
                setPlacement("x", "72")
                assertEquals("5", preciseWidth.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                applyPlacement()
                val afterPrecise = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == source && it.savedRef == named.project &&
                        it.document == moved
                }
                assertEquals(opened.history.undo + before, afterPrecise.history.undo)
                assertTrue(afterPrecise.history.redo.isEmpty())
                assertNamedAndOriginalKept()

                selectSlotForAssertion("Text 1")
                compose.onNodeWithTag("regular-text-controls").performScrollToNode(hasText("Width", substring = false))
                tap("Width")
                val width = compose.onNodeWithContentDescription("Adjust Width", substring = false)
                    .performScrollTo().assertIsDisplayed().assertIsEnabled()
                val summary = hasAnyAncestor(hasTestTag("regular-adjustment-summary"))
                compose.onNode(hasText("+0.05", substring = false) and summary).assertIsDisplayed()
                val progress = width.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
                assertEquals(.05f, progress.current, 0f)
                assertEquals(.05f, progress.range.start, 0f)
                val unchanged = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == source && it.savedRef == named.project
                }
                assertEquals(moved, unchanged.document)
                assertEquals(afterPrecise.history, unchanged.history)

                width.performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.06f)) }
                val afterWidth = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == source && it.savedRef == named.project &&
                        it.document == widened
                }
                assertEquals(afterPrecise.history.undo + moved, afterWidth.history.undo)
                assertTrue(afterWidth.history.redo.isEmpty())
                assertNamedAndOriginalKept()

                editor.undo()
                val undone = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == source && it.savedRef == named.project &&
                        it.document == moved
                }
                assertEquals(afterPrecise.history.undo, undone.history.undo)
                assertEquals(listOf(widened), undone.history.redo)
                assertNamedAndOriginalKept()
            }
        }
    }

    @Test fun precisePlacementOfASingleCaptionStaysOnTheSelectedCollageTile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val name = "Collage caption positions"
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("shared-caption-placement-source", original)
            val hash = MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val identity = ProMaskSourceRef(hash, original.size.toLong(), ProPixelSize(96, 72))
            val sibling = CollagePhoto(uri.toString(), edit(listOf(blue)), sourceIdentity = identity)
            val selected = CollagePhoto(uri.toString(), edit(listOf(placedCaption)), sourceIdentity = identity)
            val before = CollageDocument(listOf(sibling, selected))
            val changed = edit(listOf(placedCaption.copy(x = .68f, rotation = -60f)))
            val after = before.copy(photos = listOf(sibling, selected.copy(edits = changed)))
            assertTrue(CollageStore.save(fixture.storage, name, before))
            mountCollage(fixture) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == before }
                editSecondTile()
                selectText()
                openPlacement()
                setPlacement("x", "68")
                setPlacement("rotation", "-60")
                applyPlacement()
                assertEquals(before, observed.get())
                tap("Done")
                compose.waitUntil(15_000) { observed.get() == after }
                assertEquals(sibling, observed.get().photos[0])
                assertEquals(identity, observed.get().photos[1].sourceIdentity)
                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == before }
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == after }
                chooseCollageCommand("Save project")
                dialogAction("Save")
                compose.waitUntil(15_000) { CollageStore.loadNamed(fixture.storage, name)?.content == after }
            }
            mountCollage(fixture) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == after }
                assertEquals(sibling, observed.get().photos[0])
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    private fun openPlacement() {
        compose.onNodeWithTag("regular-text-layers").performScrollToKey("caption-placement")
        compose.onNodeWithTag("regular-caption-precise-placement").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        compose.onNodeWithText("Precise caption placement").assertIsDisplayed()
    }

    private fun placement(field: String) = compose.onNodeWithTag("regular-caption-placement-" + field)

    private fun setPlacement(field: String, value: String) {
        placement(field).performScrollTo().assertIsDisplayed().assertIsEnabled().performTextReplacement(value)
    }

    private fun applyPlacement() = placement("apply").assertIsDisplayed().assertIsEnabled()
        .performTouchInput { click(center) }

    private fun assertPreciseCaptionPixels(bytes: ByteArray) {
        val output = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(96, output.width)
            assertEquals(72, output.height)
            // Independent inverse geometry of the 46.08 × 14.4 backing at (69.12, 28.8),
            // clockwise 33°. The along-axis points are interior and well clear of glyphs.
            assertEquals(Red, output.getPixel(83, 39))
            assertEquals(Red, output.getPixel(54, 19))
            assertEquals(Base, output.getPixel(83, 19))
            assertEquals(Base, output.getPixel(54, 40))
            assertEquals(Base, output.getPixel(25, 17))
            assertEquals(Blue, output.getPixel(19, 41))
            assertEquals(Yellow, output.getPixel(88, 61))
            val whiteGlyph = (22..35).sumOf { y ->
                (62..76).count { x ->
                    val color = output.getPixel(x, y)
                    Color.red(color) > 230 && Color.green(color) > 230 && Color.blue(color) > 230
                }
            }
            assertTrue("The white glyph must be visible inside its moved backing.", whiteGlyph >= 8)
        } finally {
            output.recycle()
        }
    }

    private fun selectText() {
        compose.onNodeWithTag("photo-tools", useUnmergedTree = true).performScrollToNode(hasText("Text", substring = false))
        tap("Text")
    }

    private fun selectCaption(label: String) {
        compose.onNodeWithTag("regular-text-layers").performScrollToNode(hasText(label, substring = false))
        tap(label)
    }

    private fun selectSlotForAssertion(label: String) {
        compose.onNodeWithTag("regular-text-layers").performScrollToNode(hasText(label, substring = false))
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsSelected()
    }

    private fun openOrder() {
        compose.onNodeWithTag("regular-text-layers").performScrollToKey("caption-order")
        compose.onNodeWithTag("regular-caption-order").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun move(direction: String) {
        compose.onNodeWithTag("regular-caption-order-" + direction).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun tap(label: String) {
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun mountCollage(fixture: RegularDngWorkspace, test: (AtomicReference<CollageDocument>) -> Unit) {
        val initial = CollageDocument()
        val observed = AtomicReference(initial)
        val mounted = mutableStateOf(initial)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir() = fixture.storage.filesDir
                    override fun getCacheDir() = fixture.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int) =
                        fixture.storage.getSharedPreferences(name, Context.MODE_PRIVATE)
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides storage) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            CollageWorkspaceScreen(mounted.value, { mounted.value = it; observed.set(it) }, {})
                        }
                    }
                }
            }
            test(observed)
        }
    }

    private fun openCollage(name: String) {
        chooseCollageCommand("Open project…")
        dialogAction(name)
        dialogAction("Open")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun editSecondTile() {
        compose.onNodeWithTag("collage-sections").performScrollToNode(hasText("Photos", substring = false))
        tap("Photos")
        tap("Photo 2")
        compose.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Edit selected", substring = false))
        tap("Edit selected")
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun chooseCollageCommand(label: String) {
        compose.onNodeWithTag("workspace-options").performClick()
        tap(label)
    }

    private fun dialogAction(label: String) {
        val item = hasText(label, substring = false) and hasAnyAncestor(isDialog())
        compose.waitUntil(15_000) { compose.onAllNodes(item).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(item).assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun solidSource(): ByteArray = ByteArrayOutputStream().also { destination ->
        val bitmap = Bitmap.createBitmap(96, 72, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Base)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, destination))
        } finally {
            bitmap.recycle()
        }
    }.toByteArray()

    private fun assertPixels(bytes: ByteArray, overlap: Int) {
        val output = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(96, output.width)
            assertEquals(72, output.height)
            assertEquals(overlap, output.getPixel(48, 20))
            assertEquals(Red, output.getPixel(21, 20))
            assertEquals(Blue, output.getPixel(75, 20))
            assertEquals(Yellow, output.getPixel(88, 61))
            assertEquals(Base, output.getPixel(5, 5))
        } finally {
            output.recycle()
        }
    }

    private fun edit(captions: List<TextOverlay>) = EditDocument(creative = CreativeDocument(
        text = captions,
        shapes = listOf(ShapeOverlay(kind = ShapeKind.RECTANGLE, x = .92f, y = .85f,
            width = .12f, height = .12f, color = Yellow, filled = true))
    ))

    private companion object {
        val Base = Color.rgb(19, 31, 73)
        val Red = 0xFFFF4F5A.toInt()
        val Blue = 0xFF56A6FF.toInt()
        val Yellow = 0xFFFFCE52.toInt()
        val placedCaption = TextOverlay(content = "H", x = .33f, y = .28f, width = .50f, height = .28f,
            size = .16f, bold = true, backdrop = TextBackdrop(color = Red, opacity = 1f))
        val red = TextOverlay(content = "Rear", x = .43f, width = .52f, height = .62f,
            size = .09f, backdrop = TextBackdrop(color = Red, opacity = 1f))
        val blue = TextOverlay(content = "Front", x = .57f, width = .52f, height = .62f,
            size = .09f, paragraph = TextParagraph(), backdrop = TextBackdrop(color = Blue, opacity = 1f))
    }
}

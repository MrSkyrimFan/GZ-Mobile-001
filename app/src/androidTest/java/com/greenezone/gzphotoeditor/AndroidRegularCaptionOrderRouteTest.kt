package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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

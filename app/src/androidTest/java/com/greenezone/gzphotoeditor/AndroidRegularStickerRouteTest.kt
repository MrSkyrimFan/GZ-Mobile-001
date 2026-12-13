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
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageSourceSnapshots
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.RegularCustomStickerStore
import com.greenezone.gzphotoeditor.editor.RegularStickerLibrary
import com.greenezone.gzphotoeditor.editor.RegularStickerRef
import com.greenezone.gzphotoeditor.editor.RegularStickerUsage
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.zip.CRC32
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog

@RunWith(AndroidJUnit4::class)
class AndroidRegularStickerRouteTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun actualStickerLayersKeepStableIdentityThroughUndoNamedReopenAndPngExport() {
        Fixture(target).use { fixture ->
            val original = originalPng()
            val input = fixture.media("source", original)
            val sentinel = byteArrayOf(28, 95, 11, 6)
            val output = fixture.media("output", sentinel)
            val frontOutput = fixture.media("ordering-front", sentinel)
            val artwork = orderingStickerPng()
            val donor = fixture.media("ordering-sticker", artwork)
            val artworkSha = MessageDigest.getInstance("SHA-256").digest(artwork).joinToString("") {
                "%02x".format(it.toInt() and 255)
            }
            var committed: EditDocument? = null
            var oldOwner: String? = null
            val pickers = Pickers(input, donor)
            withActivity(fixture, pickers) {
                option("New Photo")
                val start = awaitRegular(fixture) { it.uri == input }
                oldOwner = start.ownerId
                selectStickers()
                add("avocado", "1f951")
                val single = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document.creative.stickers.size == 1 }
                val avocado = single.document.creative.stickers.single()
                assertEquals(RegularStickerRef("fluent-3d-v1", "1f951"), avocado.artwork)
                assertEquals(AVOCADO_SHA, avocado.artworkSha256)
                assertTrue(single.history.undo.single().creative.stickers.isEmpty())

                add("blueberries", "1fad0")
                val pair = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document.creative.stickers.size == 2 }
                val other = pair.document.creative.stickers.last()
                assertEquals(RegularStickerRef("fluent-3d-v1", "1fad0"), other.artwork)
                val layerActions = hasTestTag("regular-sticker-layer-actions")
                fun orderControl(index: Int, label: String): SemanticsNodeInteraction {
                    compose.onNode(layerActions).performScrollToIndex(index)
                    return compose.onNode(hasText(label, substring = false) and hasAnyAncestor(layerActions))
                }

                val moveLayerBack = orderControl(5, "Move sticker layer toward back")
                compose.onNode(hasText("Move sticker down", substring = false) and hasAnyAncestor(layerActions))
                    .assertDoesNotExist()
                moveLayerBack.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val backByOne = pair.document.copy(creative = pair.document.creative.copy(stickers = listOf(other, avocado)))
                val movedBack = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document == backByOne }
                assertEquals(pair.history.undo + pair.document, movedBack.history.undo)
                assertTrue(movedBack.history.redo.isEmpty())

                val moveLayerFront = orderControl(6, "Move sticker layer toward front")
                compose.onNode(hasText("Move sticker up", substring = false) and hasAnyAncestor(layerActions))
                    .assertDoesNotExist()
                moveLayerFront.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val movedFront = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document == pair.document }
                assertEquals(movedBack.history.undo + movedBack.document, movedFront.history.undo)
                assertTrue(movedFront.history.redo.isEmpty())
                pressHistory("Undo")
                val ordered = awaitRegular(fixture) {
                    it.ownerId == start.ownerId && it.document == backByOne && it.history.redo == listOf(movedFront.document)
                }
                assertEquals(movedBack.history.undo, ordered.history.undo)

                action(4, "Duplicate sticker")
                val duplicate = awaitRegular(fixture) { it.document.creative.stickers.size == 3 }
                val copied = duplicate.document.creative.stickers.last()
                assertNotEquals(other.id, copied.id)
                assertEquals(other.artwork, copied.artwork)
                assertEquals(other.artworkSha256, copied.artworkSha256)
                action(7, "Delete sticker")
                awaitRegular(fixture) { it.document == ordered.document }
                pressHistory("Undo")
                awaitRegular(fixture) { it.document == duplicate.document }
                pressHistory("Redo")
                val afterDelete = awaitRegular(fixture) { it.document == ordered.document }

                val layerList = compose.onNodeWithTag("regular-sticker-layers")
                layerList.performScrollToIndex(2)
                tap("Sticker 2")
                val staleMove = moveRightAction()
                val staleResize = stickerTransformAction("Make sticker larger")
                fun selectStickerAction(index: Int): () -> Boolean {
                    layerList.performScrollToIndex(index)
                    return requireNotNull(compose.onNode(hasText("Sticker $index", substring = false) and isEnabled())
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                }
                val selectOther = selectStickerAction(1)
                val selectAvocado = selectStickerAction(2)
                compose.runOnIdle {
                    assertTrue(selectOther())
                    assertTrue(selectAvocado())
                    assertFalse(staleMove())
                    assertFalse(staleResize())
                }
                val canvasActions = stickerCanvas().fetchSemanticsNode().config[SemanticsActions.CustomActions]
                assertTrue(canvasActions.any { it.label == "Move sticker up" })
                val moveDown = canvasActions.single { it.label == "Move sticker down" }
                compose.runOnIdle { assertTrue(moveDown.action()) }
                val downDocument = ordered.document.copy(creative = ordered.document.creative.copy(
                    stickers = listOf(other, avocado.copy(y = .55f))))
                val movedDown = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document == downDocument }
                assertEquals(afterDelete.history.undo + ordered.document, movedDown.history.undo)
                assertTrue(movedDown.history.redo.isEmpty())
                pressHistory("Undo")
                awaitRegular(fixture) {
                    it.ownerId == start.ownerId && it.document == ordered.document &&
                        it.history.undo == afterDelete.history.undo && it.history.redo == listOf(downDocument)
                }

                val freshMove = moveRightAction()
                compose.runOnIdle { assertTrue(freshMove()) }
                val moved = awaitRegular(fixture) {
                    it.document.creative.stickers.lastOrNull()?.x == .55f
                }
                assertEquals(avocado.copy(x = .55f), moved.document.creative.stickers.last())
                assertEquals(afterDelete.history.undo + ordered.document, moved.history.undo)
                pressHistory("Undo")
                awaitRegular(fixture) { it.document == ordered.document }

                action(2, "Flip horizontally")
                awaitRegular(fixture) { state ->
                    state.document.creative.stickers.lastOrNull()?.let { part ->
                        part.id == avocado.id && part.flipHorizontal
                    } == true
                }
                action(0, "Rotate")
                setProgress("Sticker rotation", 28f)
                val rotated = awaitRegular(fixture) { it.document.creative.stickers.lastOrNull()?.rotation == 28f }
                action(1, "Opacity")
                setProgress("Sticker opacity", .84f)
                val styled = awaitRegular(fixture) { it.document.creative.stickers.lastOrNull()?.opacity == .84f }
                assertEquals(rotated.document, styled.history.undo.last())

                layerList.performScrollToIndex(0)
                tap("+ Add sticker")
                tap("Import PNG or WebP…")
                val three = awaitRegular(fixture) { it.ownerId == start.ownerId &&
                    it.document.creative.stickers.size == 3 &&
                    it.document.creative.stickers.last().artworkSha256 == artworkSha }
                val marker = three.document.creative.stickers.last()
                val frontStack = styled.document.creative.stickers + marker
                val backStack = listOf(marker) + styled.document.creative.stickers
                assertEquals(frontStack, three.document.creative.stickers)

                fun retainSendBack(): () -> Boolean = requireNotNull(orderControl(8, "Send sticker to back")
                    .assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)

                fun assertOnlySelectedStickerChanged(step: String, stickerId: UUID) {
                    val expectedView = requireNotNull(three.viewport).copy(selectedStickerId = stickerId)
                    val acknowledged = awaitRegular(fixture) {
                        it.ownerId == start.ownerId && it.viewport?.selectedStickerId == stickerId
                    }
                    assertEquals("$step viewport", expectedView, acknowledged.viewport)
                    assertEquals("$step saved photo", three.copy(viewport = expectedView), acknowledged)
                }

                val selectMiddle = selectStickerAction(2)
                val staleSendBack = retainSendBack()
                compose.runOnIdle {
                    assertTrue(selectMiddle())
                    assertTrue(staleSendBack())
                }
                compose.onNode(hasText("Sticker 2", substring = false)).assertIsSelected()
                assertOnlySelectedStickerChanged("After selecting Sticker 2", avocado.id)

                layerList.performScrollToIndex(3)
                tap("Sticker 3")
                val dockActions = compose.onNodeWithTag("regular-sticker-layer-actions")
                val beforeCollapse = retainSendBack()
                compose.onNodeWithContentDescription("Collapse tools", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                dockActions.assertDoesNotExist()
                compose.onNodeWithContentDescription("Expand tools", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                dockActions.assertIsDisplayed()
                compose.runOnIdle { assertTrue(beforeCollapse()) }
                layerList.performScrollToIndex(3)
                compose.onNode(hasText("Sticker 3", substring = false)).assertIsSelected()
                assertOnlySelectedStickerChanged("After collapsing and expanding tools", marker.id)

                val beforeHide = retainSendBack()
                val photoCanvas = compose.onNodeWithContentDescription(
                    "Photo editing canvas. Tap to hide or show tools.", substring = false
                )
                photoCanvas.assertIsDisplayed().performClick()
                dockActions.assertDoesNotExist()
                photoCanvas.assertIsDisplayed().performClick()
                dockActions.assertIsDisplayed()
                compose.runOnIdle { assertTrue(beforeHide()) }
                layerList.performScrollToIndex(3)
                compose.onNode(hasText("Sticker 3", substring = false)).assertIsSelected()
                assertOnlySelectedStickerChanged("After hiding and showing the dock", marker.id)

                val sendBack = orderControl(8, "Send sticker to back")
                sendBack.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val back = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document.creative.stickers == backStack }
                assertEquals(three.history.undo + three.document, back.history.undo)
                layerList.performScrollToIndex(1)
                compose.onNode(hasText("Sticker 1", substring = false)).assertIsSelected()
                sendBack.assertIsNotEnabled()

                val bringFront = orderControl(9, "Bring sticker to front")
                bringFront.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val front = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document.creative.stickers == frontStack }
                assertEquals(back.history.undo + back.document, front.history.undo)
                layerList.performScrollToIndex(3)
                compose.onNode(hasText("Sticker 3", substring = false)).assertIsSelected()
                bringFront.assertIsNotEnabled()

                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                compose.waitUntil(15_000) { pickers.output != null }
                assertArrayEquals(sentinel, fixture.read(frontOutput))
                compose.runOnIdle { pickers.destination(frontOutput) }
                waitText("Saved 320 × 320", substring = true)
                val foreground = fixture.read(frontOutput)
                val marked = requireNotNull(BitmapFactory.decodeByteArray(foreground, 0, foreground.size))
                try {
                    assertEquals(320, marked.width)
                    assertEquals(320, marked.height)
                    assertEquals(Color.MAGENTA, marked.getPixel(144, 160))
                    assertEquals(Color.WHITE, marked.getPixel(160, 160))
                    assertEquals(Color.CYAN, marked.getPixel(176, 160))
                    assertEquals(BASE, marked.getPixel(35, 35))
                } finally { marked.recycle() }

                pressHistory("Undo")
                awaitRegular(fixture) { it.ownerId == start.ownerId && it.document == back.document }
                pressHistory("Redo")
                awaitRegular(fixture) { it.ownerId == start.ownerId && it.document == front.document }
                pressHistory("Undo")
                val final = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document == back.document }
                committed = final.document
                val moveBehindSave = moveRightAction()
                val bringBehindSave = requireNotNull(orderControl(9, "Bring sticker to front")
                    .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                option("Save project as…")
                waitText("Save editable project")
                compose.runOnIdle {
                    assertFalse(moveBehindSave())
                    assertTrue(bringBehindSave())
                }
                assertEquals(final.document, awaitRegular(fixture) { it.ownerId == start.ownerId }.document)
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(PROJECT)
                tap("Save")
                waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(final.document, saved.content.document)
                awaitRegular(fixture) { it.savedRef == saved.project && it.clean == final.document }
            }

            val coldPickers = Pickers(input)
            val expected = requireNotNull(committed)
            withActivity(fixture, coldPickers) {
                val cold = awaitRegular(fixture) { it.uri == input && it.savedRef != null && it.document == expected }
                assertEquals(oldOwner, cold.ownerId)
                option("Open project…")
                tap(PROJECT)
                tap("Open project")
                awaitRegular(fixture) { it.uri == input && it.ownerId != cold.ownerId && it.document == expected }
                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                compose.waitUntil(15_000) { coldPickers.output != null }
                assertArrayEquals(sentinel, fixture.read(output))
                compose.runOnIdle { coldPickers.destination(output) }
                waitText("Saved 320 × 320", substring = true)
                val pixels = fixture.read(output)
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(pixels, 0, pixels.size))
                try {
                    assertEquals(BASE, bitmap.getPixel(35, 35))
                    val center = bitmap.getPixel(160, 160)
                    assertNotEquals(Color.WHITE, center)
                    assertTrue(Color.red(center) > Color.blue(center))
                } finally { bitmap.recycle() }
            }
            assertArrayEquals(original, fixture.read(input))
            assertArrayEquals(artwork, fixture.read(donor))
        }
    }

    @Test fun stickerLimitExplainsWhyAddingIsDisabledUntilOneStickerIsDeleted() {
        Fixture(target).use { fixture ->
            val original = originalPng()
            val source = fixture.media("sticker-cap-source", original)
            val artwork = RegularStickerRef("fluent-3d-v1", "1f951")
            val layers = List(32) { index ->
                StickerOverlay(UUID(0L, index + 1L), artwork, AVOCADO_SHA,
                    x = .15f + .1f * (index % 8), y = .2f + .15f * (index / 8),
                    width = .09f, height = .09f)
            }
            val capped = EditDocument(creative = CreativeDocument(stickers = layers))
            val removed = layers[1]
            val remaining = capped.copy(creative = capped.creative.copy(stickers = layers.filterNot { it.id == removed.id }))
            val project = "Sticker capacity"
            assertTrue(ProjectStore.save(fixture.storage, project, source, capped))
            val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
            withActivity(fixture, Pickers(source)) {
                option("Open project…")
                tap(project)
                tap("Open project")
                val opened = awaitRegular(fixture) { it.uri == source && it.savedRef == named.project && it.document == capped }
                selectStickers()
                fun stickerControl(rowTag: String, label: String): SemanticsNodeInteraction {
                    val row = hasTestTag(rowTag)
                    val title = hasText(label, substring = false)
                    compose.onNode(row).performScrollToNode(title)
                    return compose.onNode(title and hasAnyAncestor(row)).assertIsDisplayed()
                }
                val objects = "regular-sticker-layers"
                val actions = "regular-sticker-layer-actions"
                val guidance = compose.onNodeWithText(
                    "Limit of 32 stickers reached. Delete one to add another.", substring = false
                )
                stickerControl(objects, "Sticker 2").assertIsEnabled().performTouchInput { click(center) }
                stickerControl(objects, "Sticker 2").assertIsSelected()
                val selected = awaitRegular(fixture) {
                    it.ownerId == opened.ownerId && it.document == capped && it.viewport?.selectedStickerId == removed.id
                }
                guidance.assertIsDisplayed()
                stickerControl(objects, "+ Add sticker").assertIsNotEnabled()
                stickerControl(actions, "Duplicate sticker").assertIsNotEnabled()
                stickerControl(actions, "Delete sticker").assertIsEnabled().performTouchInput { click(center) }

                val after = awaitRegular(fixture) {
                    it.ownerId == opened.ownerId && it.uri == source && it.savedRef == named.project && it.document == remaining
                }
                assertEquals(selected.history.undo + capped, after.history.undo)
                assertTrue(after.history.redo.isEmpty())
                assertEquals(capped, after.clean)
                guidance.assertDoesNotExist()
                stickerControl(objects, "+ Add sticker").assertIsEnabled()
                stickerControl(actions, "Duplicate sticker").assertIsEnabled()
                assertEquals(named, ProjectStore.loadNamed(fixture.storage, project))
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun selectedCollageChildAndProCompatibilityKeepTheSameExactStickerArtwork() {
        Fixture(target).use { fixture ->
            val original = originalPng()
            val input = fixture.media("shared-source", original)
            val tile = CollagePhoto(input.toString())
            val sibling = CollagePhoto(input.toString())
            val finished = AtomicReference<CollagePhoto?>()
            withActivity(fixture, Pickers(input), tile, { finished.set(it) }) {
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty() }
                selectStickers()
                add("avocado", "1f951")
                val chosen = compose.onNodeWithTag("regular-sticker-layers")
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Sticker 1").fetchSemanticsNodes().isNotEmpty() }
                chosen.performScrollToIndex(1)
                tap("Done")
                compose.waitUntil(15_000) { finished.get() != null }
            }
            val edited = requireNotNull(finished.get())
            assertEquals(tile.id, edited.id)
            assertEquals(tile.uri, edited.uri)
            assertEquals(AVOCADO_SHA, edited.edits.creative.stickers.single().artworkSha256)
            val document = CollageDocument(listOf(edited, sibling), CollageLayout(
                template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f, cornerRadius = 0f))
            assertTrue(CollageStore.save(fixture.storage, "Sticker tile fixture", document))
            val reopened = requireNotNull(CollageStore.loadNamed(fixture.storage, "Sticker tile fixture")).content
            assertEquals(document, reopened)
            assertTrue(reopened.photos[1].edits.creative.stickers.isEmpty())
            val collage = CollageSourceSnapshots(fixture.storage).use { snapshots ->
                runBlocking { snapshots.render(reopened, 640, 320, preview = false) {} }
            }
            try {
                assertEquals(BASE, collage.getPixel(480, 160))
                assertEquals(BASE, collage.getPixel(40, 40))
                assertTrue(Color.red(collage.getPixel(160, 160)) > Color.blue(collage.getPixel(160, 160)))
            } finally { collage.recycle() }

            val pro = ProDocument(layers = listOf(ProLayer(input.toString(), edits = edited.edits)),
                background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(320, 320))
            val linkedPixels = ProRaster.renderBoundSources(fixture.storage, pro, 320, 320, preview = false)
            try {
                val center = linkedPixels.getPixel(160, 160)
                assertTrue(Color.red(center) > Color.blue(center))
            } finally { linkedPixels.recycle() }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun customAlphaStickerAppliesOnlyToSelectedDuplicateTileAndExportsAfterNamedReopen() =
        verifyCustomStickerOnSelectedDuplicateTile()

    @Test fun customLosslessWebpAppliesOnlyToSelectedDuplicateTileAndExportsAfterNamedReopen() {
        // Fixed 32 × 24 VP8L image matching the PNG fixture’s transparent margin and half-alpha red center.
        val artwork = Base64.getDecoder().decode(
            "UklGRigAAABXRUJQVlA4TBsAAAAvH8AFEA8Q8x8DGAwxDaF/aa9JENH/CaDXWw4A"
        )
        assertEquals("WEBPVP8L", artwork.decodeToString(8, 16))
        verifyCustomStickerOnSelectedDuplicateTile(losslessWebp = artwork)
    }

    private fun verifyCustomStickerOnSelectedDuplicateTile(losslessWebp: ByteArray? = null) {
        Fixture(target).use { fixture ->
            val providerRoot = File(target.filesDir, "collage-package-sources-v1")
            check(providerRoot.mkdirs() || providerRoot.isDirectory)
            val providerFolder = Files.createTempDirectory(providerRoot.toPath(), "gz-collage-sticker-").toFile()
            fun ownedFile(name: String, bytes: ByteArray): Uri {
                val file = File(providerFolder, name).apply { writeBytes(bytes) }
                return FileProvider.getUriForFile(target, "${target.packageName}.nativework", file)
            }
            fun png(width: Int, height: Int, pixel: (Int, Int) -> Int): ByteArray {
                val colors = IntArray(width * height) { index -> pixel(index % width, index / width) }
                val bitmap = Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
                return try {
                    ByteArrayOutputStream().use { stream ->
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                        stream.toByteArray()
                    }
                } finally { bitmap.recycle() }
            }

            try {
                val strip = Color.rgb(18, 80, 200)
                val ink = Color.argb(128, 255, 0, 0)
                val originalBytes = png(64, 64) { _, y -> if (y >= 48) strip else Color.TRANSPARENT }
                val artwork = losslessWebp ?: png(32, 24) { x, y ->
                    if (x in 8..23 && y in 6..17) ink else Color.TRANSPARENT
                }
                val source = ownedFile("shared-source.png", originalBytes)
                val submittedArt = ownedFile(if (losslessWebp == null) "custom-art.png" else "custom-art.webp", artwork)
                if (losslessWebp != null) assertEquals("image/webp", target.contentResolver.getType(submittedArt))
                val marker = byteArrayOf(11, 29, 47)
                val destination = ownedFile("export.png", marker)
                assertEquals(3, setOf(source, submittedArt, destination).size)

                val sourceIdentity = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                    originalBytes.size.toLong(), ProPixelSize(64, 64))
                val digest = NamedProjectIdentity.version(artwork)
                val sticker = RegularStickerRef("custom-rgba-v1", digest)
                val original = CollageDocument(List(2) { CollagePhoto(source.toString(), sourceIdentity = sourceIdentity) },
                    CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                        cornerRadius = 0f, background = CollageBackground.TRANSPARENT, quality = CollageQuality.STANDARD))
                val shown = mutableStateOf(original)
                val startEmpty = mutableStateOf(false)
                val pickers = Pickers(source, submittedArt)
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        val storage = fixture.isolated(activity)
                        activity.setContent {
                            key(startEmpty.value) {
                                val entry = if (startEmpty.value) CollageDocument() else original
                                val document = remember { mutableStateOf(entry) }
                                val session = remember { mutableStateOf(CollageWorkspaceSession(entryDocument = entry)) }
                                CompositionLocalProvider(LocalContext provides storage,
                                    LocalActivityResultRegistryOwner provides pickers) {
                                    MaterialTheme(colorScheme = darkColorScheme()) {
                                        CollageWorkspaceScreenContent(document.value, {
                                            document.value = it
                                            shown.value = it
                                        }, {}, {}, session.value, { session.value = it })
                                    }
                                }
                            }
                        }
                    }

                    compose.onNodeWithTag("collage-sections").performScrollToNode(hasText("Photos", substring = false))
                    tap("Photos")
                    tap("Photo 2")
                    compose.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Edit selected"))
                    tap("Edit selected")
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                    }
                    selectStickers()
                    tap("+ Add sticker")
                    tap("Import PNG or WebP…")
                    waitText("Sticker 1")
                    if (losslessWebp == null) {
                        verifyStickerMoveActions()
                        verifyTileStickerDiscreteActions(fixture.storage, original.photos[1].id)
                    }
                    tap("Done")
                    compose.waitUntil(25_000) {
                        shown.value.photos.getOrNull(1)?.edits?.creative?.stickers?.singleOrNull()?.artwork == sticker
                    }
                    val finished = shown.value
                    assertEquals(original.photos[0], finished.photos[0])
                    val selected = finished.photos[1]
                    assertEquals(original.photos[1].copy(edits = selected.edits), selected)
                    val placed = selected.edits.creative.stickers.single()
                    assertEquals(digest, placed.artworkSha256)
                    assertEquals(if (losslessWebp == null) .55f else .5f, placed.x, 0f)
                    assertEquals(.5f, placed.y, 0f)
                    assertArrayEquals(artwork, fixture.read(submittedArt))

                    val replacement = byteArrayOf(3, 7, 12)
                    fixture.write(submittedArt, replacement)
                    assertArrayEquals(replacement, fixture.read(submittedArt))
                    assertArrayEquals(originalBytes, fixture.read(source))
                    val name = "Custom Collage sticker"
                    option("Save project as…")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
                    compose.waitUntil(25_000) { CollageStore.loadNamed(fixture.storage, name)?.content == finished }

                    compose.runOnIdle {
                        shown.value = CollageDocument()
                        startEmpty.value = true
                    }
                    option("Open project…")
                    tap(name)
                    compose.onNode(hasText("Open", substring = false) and hasAnyAncestor(isDialog())).performClick()
                    compose.waitUntil(25_000) { shown.value == finished }
                    val retained = RegularCustomStickerStore(fixture.storage).portable(digest) {}
                    assertArrayEquals(artwork, retained.source().use { it.readBytes() })

                    option("Export image…")
                    tap("JPEG · JPG  ▾")
                    tap("PNG · Lossless")
                    tap("Save PNG")
                    compose.waitUntil(15_000) { pickers.output != null }
                    assertArrayEquals(marker, fixture.read(destination))
                    compose.runOnIdle { pickers.destination(destination) }
                    compose.waitUntil(45_000) {
                        compose.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                            fixture.read(destination).size > marker.size
                    }
                    val data = fixture.read(destination)
                    assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), data.copyOf(8))
                    val output = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
                    try {
                        assertTrue(output.hasAlpha())
                        assertEquals(output.width, output.height)
                        val siblingX = output.width / 4
                        val selectedX = output.width * 3 / 4
                        val centerY = output.height / 2
                        val stripY = output.height * 7 / 8
                        assertEquals(Color.TRANSPARENT, output.getPixel(siblingX, centerY))
                        if (losslessWebp == null) {
                            // Fill scales this square source to the output width. Pixel 37 gains ink and pixel 29 clears.
                            val movedInkX = selectedX + (output.width * (37.5f - 32f) / 64f).roundToInt()
                            val clearedX = selectedX + (output.width * (29.5f - 32f) / 64f).roundToInt()
                            assertEquals(ink, output.getPixel(movedInkX, centerY))
                            assertEquals(Color.TRANSPARENT, output.getPixel(clearedX, centerY))
                        } else {
                            assertEquals(ink, output.getPixel(selectedX, centerY))
                        }
                        assertEquals(Color.TRANSPARENT, output.getPixel(selectedX, output.height / 4))
                        assertEquals(strip, output.getPixel(siblingX, stripY))
                        assertEquals(strip, output.getPixel(selectedX, stripY))
                    } finally { output.recycle() }
                    assertArrayEquals(originalBytes, fixture.read(source))
                    assertArrayEquals(replacement, fixture.read(submittedArt))
                }
            } finally {
                providerFolder.deleteRecursively()
            }
        }
    }

    @Test fun customPngFavoritesAndRetirementPreserveNamedAndWorkingExportWithoutTheProviderBytes() {
        Fixture(target).use { fixture ->
            val original = originalPng()
            val source = fixture.media("custom-photo", original)
            val artwork = transparentCustomPng()
            val substitute = byteArrayOf(4, 8, 15, 16, 23, 42)
            val imported = fixture.media("transparent-custom", artwork)
            val destination = fixture.media("custom-output", byteArrayOf(6, 19, 33))
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(artwork)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val ref = RegularStickerRef("custom-rgba-v1", digest)
            var expected: EditDocument? = null
            withActivity(fixture, Pickers(source, imported)) {
                option("New Photo")
                val start = awaitRegular(fixture) { it.uri == source }
                selectStickers()
                tap("+ Add sticker")
                tap("Import PNG or WebP…")
                val placed = awaitRegular(fixture) { it.ownerId == start.ownerId &&
                    it.document.creative.stickers.singleOrNull()?.artwork == ref }
                val layer = placed.document.creative.stickers.single()
                assertEquals(digest, layer.artworkSha256)
                assertEquals(2f, layer.width / layer.height, .0001f)
                assertArrayEquals(artwork, fixture.read(imported))

                tap("+ Add sticker")
                chooseCategory("Custom")
                val favorite = hasTestTag("regular-sticker-favorite-" + digest) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(favorite).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(favorite).performClick()
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithContentDescription("Remove favorite", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                chooseCategory("Favorites")
                assertChoice(digest)
                chooseCategory("Recent")
                assertChoice(digest)
                chooseCategory("Custom")
                tap("Retire")
                tap("Retire sticker")
                waitText("No stickers match this search.")
                tap("Close")
                // Same provider URI now supplies unrelated bytes. The captured artwork remains exact.
                fixture.write(imported, substitute)
                assertArrayEquals(substitute, fixture.read(imported))
                option("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(CUSTOM_PROJECT)
                tap("Save")
                waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, CUSTOM_PROJECT))
                assertEquals(CUSTOM_PROJECT, saved.project.name)
                assertEquals(placed.document, saved.content.document)
                awaitRegular(fixture) { it.clean == placed.document && it.savedRef == saved.project }
                expected = placed.document
            }

            val cold = Pickers(source, imported)
            val chosen = requireNotNull(expected)
            withActivity(fixture, cold) {
                val resumed = awaitRegular(fixture) { it.uri == source && it.savedRef != null && it.document == chosen }
                option("Open project…")
                tap(CUSTOM_PROJECT)
                tap("Open project")
                val opened = awaitRegular(fixture) { it.uri == source && it.ownerId != resumed.ownerId && it.document == chosen }
                selectStickers()
                tap("+ Add sticker")
                waitText("Retired")
                chooseCategory("Retired")
                waitText("Restore")
                compose.onNodeWithTag("regular-sticker-" + digest).assertIsDisplayed().assertIsNotEnabled()
                val customStore = RegularCustomStickerStore(fixture.storage)
                val restoreTag = "regular-sticker-restore-" + digest
                val restore = compose.onNodeWithTag(restoreTag)
                val staleRestore = requireNotNull(restore.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                val search = compose.onNodeWithTag("regular-sticker-query")
                search.performTextReplacement("no matching retired sticker")
                waitText("No retired stickers match this search.")
                assertTrue(compose.onAllNodesWithTag(restoreTag).fetchSemanticsNodes().isEmpty())
                search.performTextReplacement("")
                waitText("Restore")
                compose.runOnIdle { staleRestore() }
                restore.assertIsDisplayed().assertIsEnabled()
                assertEquals(listOf(ref), customStore.listing().retired.map { it.ref })
                restore.performTouchInput { click(center) }
                waitText("Sticker restored to Custom.")
                waitText("No retired stickers match this search.")
                chooseCategory("Custom")
                assertChoice(digest)
                chooseCategory("Favorites")
                assertChoice(digest)
                chooseCategory("Recent")
                assertChoice(digest)
                tap("Close")

                assertEquals(listOf(ref), customStore.list().map { it.ref })
                assertTrue(customStore.listing().retired.isEmpty())
                assertArrayEquals(artwork, customStore.portable(digest) {}.source().use { it.readBytes() })
                assertArrayEquals(substitute, fixture.read(imported))
                assertEquals(opened, awaitRegular(fixture) { it.ownerId == opened.ownerId })

                val libraryBeforeRepair = customStore.listing()
                val retainedFile = File(fixture.storage.filesDir, "regular-custom-stickers-v1/$digest.art")
                val damaged = artwork.copyOf()
                damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
                assertArrayEquals(artwork, retainedFile.readBytes())
                retainedFile.writeBytes(damaged)
                assertArrayEquals(damaged, retainedFile.readBytes())
                assertThrows(IOException::class.java) { customStore.portable(digest) {} }

                fixture.write(imported, artwork)
                tap("+ Add sticker")
                tap("Import PNG or WebP…")
                val repaired = awaitRegular(fixture) {
                    it.ownerId == opened.ownerId && it.document.creative.stickers.size == 2
                }
                val originalLayer = chosen.creative.stickers.single()
                val (existingLayer, addedLayer) = repaired.document.creative.stickers
                assertEquals(originalLayer, existingLayer)
                assertNotEquals(existingLayer.id, addedLayer.id)
                assertEquals(existingLayer, addedLayer.copy(id = existingLayer.id))
                assertEquals(opened.savedRef, repaired.savedRef)
                assertEquals(opened.history.undo + chosen, repaired.history.undo)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, CUSTOM_PROJECT))
                assertEquals(CUSTOM_PROJECT, saved.project.name)
                assertEquals(opened.savedRef, saved.project)
                assertEquals(chosen, saved.content.document)
                assertEquals(libraryBeforeRepair, customStore.listing())
                assertArrayEquals(artwork, retainedFile.readBytes())
                assertArrayEquals(artwork, customStore.portable(digest) {}.source().use { it.readBytes() })
                assertArrayEquals(artwork, fixture.read(imported))

                pressHistory("Undo")
                awaitRegular(fixture) { it.ownerId == opened.ownerId && it.document == chosen }
                fixture.write(imported, substitute)
                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                compose.waitUntil(15_000) { cold.output != null }
                assertArrayEquals(byteArrayOf(6, 19, 33), fixture.read(destination))
                compose.runOnIdle { cold.destination(destination) }
                waitText("Saved 320 × 320", substring = true)
                val data = fixture.read(destination)
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
                try {
                    assertEquals(BASE, bitmap.getPixel(35, 35))
                    val center = bitmap.getPixel(160, 160)
                    assertTrue(Color.red(center) > Color.blue(center) + 80)
                } finally { bitmap.recycle() }
                assertArrayEquals(substitute, fixture.read(imported))
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun unavailableCustomArtworkCanBeRepairedWithoutAnotherLayer() {
        Fixture(target).use { fixture ->
            val project = "Custom artwork repair"
            val receiverProject = "Sticker repair receiver"
            val photo = originalPng()
            val source = fixture.media("repair-photo", photo)
            val receiver = fixture.media("repair-receiver", photo)
            val baseArtwork = transparentCustomPng()
            val terminal = baseArtwork.size - 12
            assertArrayEquals("IEND".toByteArray(), baseArtwork.copyOfRange(terminal + 4, terminal + 8))
            // Change only valid PNG text so the mismatching choice has the same size and pixels.
            fun withNote(note: String): ByteArray {
                val type = "tEXt".toByteArray()
                val payload = "Comment\u0000$note".toByteArray()
                val crc = CRC32().apply { update(type); update(payload) }
                return ByteArrayOutputStream().also { bytes ->
                    DataOutputStream(bytes).use { out ->
                        out.write(baseArtwork, 0, terminal)
                        out.writeInt(payload.size)
                        out.write(type)
                        out.write(payload)
                        out.writeInt(crc.value.toInt())
                        out.write(baseArtwork, terminal, 12)
                    }
                }.toByteArray()
            }
            val artwork = withNote("first")
            val replacement = withNote("other")
            assertEquals(artwork.size, replacement.size)
            assertFalse(artwork.contentEquals(replacement))
            val imported = fixture.media("exact-repair-sticker", artwork)
            val different = fixture.media("different-repair-sticker", replacement)
            val destination = fixture.media("repaired-sticker-output", byteArrayOf(6, 19, 33))
            val digest = NamedProjectIdentity.version(artwork)
            val ref = RegularStickerRef(RegularCustomStickerStore.PACK_ID, digest)
            val custom = RegularCustomStickerStore(fixture.storage)
            val usage = RegularStickerUsage(fixture.storage)

            fun save(name: String) {
                option("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
                tap("Save")
                waitText("Project saved on your phone")
            }

            withActivity(fixture, Pickers(source, imported)) {
                option("New Photo")
                awaitRegular(fixture) { it.uri == source }
                selectStickers()
                tap("+ Add sticker")
                tap("Import PNG or WebP…")
                val owner = awaitRegular(fixture) { it.document.creative.stickers.singleOrNull()?.artwork == ref }
                save(project)
                awaitRegular(fixture) {
                    it.ownerId == owner.ownerId && it.savedRef?.name == project && it.clean == owner.document
                }
            }

            val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
            val layer = named.content.document.creative.stickers.single()
            val libraryBefore = custom.listing()
            val differentRecent = RegularStickerRef(RegularStickerLibrary.PACK_ID, "1f951")
            val usageBefore = usage.notePlacement(differentRecent)
            assertEquals(listOf(differentRecent, ref), usageBefore.recent)

            val artDirectory = File(fixture.storage.filesDir, "regular-custom-stickers-v1")
            val retained = File(artDirectory, digest + ".art")
            val foreign = File(artDirectory, NamedProjectIdentity.version(replacement) + ".art")
            val repairTag = "regular-sticker-repair-" + digest
            val pickers = Pickers(receiver, deferSticker = true)
            withActivity(fixture, pickers) {
                awaitRegular(fixture) { it.savedRef == named.project }
                option("New Photo")
                val receiving = awaitRegular(fixture) { it.uri == receiver }
                tap("Golden")
                val edited = awaitRegular(fixture) {
                    it.ownerId == receiving.ownerId && it.document != receiving.document
                }
                save(receiverProject)
                val savedReceiver = awaitRegular(fixture) {
                    it.ownerId == edited.ownerId && it.clean == edited.document && it.savedRef?.name == receiverProject
                }
                selectStickers()
                val prior = awaitRegular(fixture) {
                    it.ownerId == savedReceiver.ownerId && it.viewport?.tool == "STICKERS"
                }
                assertEquals(savedReceiver.copy(viewport = prior.viewport), prior)
                val priorRecord = requireNotNull(ProjectStore.loadNamed(fixture.storage, receiverProject))
                assertTrue(prior.history.undo.isNotEmpty())
                fun currentWork() = runBlocking {
                    val recovered = fixture.store.recover()
                    requireNotNull((recovered as? NativeWorkResult.Ok)?.value?.active?.ref)
                }
                val priorWork = currentWork()
                assertArrayEquals(artwork, retained.readBytes())
                assertTrue(retained.delete())
                assertThrows(IOException::class.java) { custom.portable(digest) {} }

                fun assertCustody() {
                    assertEquals(prior, awaitRegular(fixture) { it.ownerId == prior.ownerId })
                    assertEquals(priorWork, currentWork())
                    assertEquals(priorRecord, ProjectStore.loadNamed(fixture.storage, receiverProject))
                    assertEquals(named, ProjectStore.loadNamed(fixture.storage, project))
                    assertEquals(usageBefore, usage.load())
                    assertEquals(libraryBefore, custom.listing())
                    assertFalse(foreign.exists())
                }

                fun openRepairCard() {
                    tap("+ Add sticker")
                    chooseCategory("Custom")
                    val ready = hasTestTag(repairTag) and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().size == 1 }
                    compose.onNodeWithTag("regular-sticker-" + digest).assertIsDisplayed().assertIsNotEnabled()
                }

                fun beginRepair() {
                    val ready = hasTestTag(repairTag) and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().size == 1 }
                    compose.onNode(ready).assertIsDisplayed().performTouchInput { click(center) }
                    compose.waitUntil(15_000) { pickers.sticker != null }
                }

                openRepairCard()
                beginRepair()
                compose.runOnIdle { pickers.deliverSticker(null) }
                compose.onNodeWithTag(repairTag).assertIsEnabled()
                assertFalse(retained.exists())
                assertCustody()

                beginRepair()
                tap("Close")
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("regular-sticker-browser").fetchSemanticsNodes().isEmpty()
                }
                compose.runOnIdle { pickers.deliverSticker(imported) }
                assertFalse(retained.exists())
                assertCustody()

                openRepairCard()
                beginRepair()
                compose.runOnIdle { pickers.deliverSticker(different) }
                waitText("The selected file is not the exact original sticker.")
                assertFalse(retained.exists())
                assertCustody()

                beginRepair()
                compose.runOnIdle { pickers.deliverSticker(imported) }
                waitText("Custom sticker original repaired.")
                assertChoice(digest)
                compose.onNodeWithTag(repairTag).assertDoesNotExist()
                assertArrayEquals(artwork, retained.readBytes())
                assertCustody()

                tap("Close")
                option("Open project…")
                val savedRow = compose.onNodeWithText(project, substring = false)
                compose.waitUntil(15_000) { compose.onAllNodesWithText(project, substring = false).fetchSemanticsNodes().isNotEmpty() }
                savedRow.performScrollTo().assertIsDisplayed().performClick()
                tap("Open project")
                val reopened = awaitRegular(fixture) {
                    it.ownerId != prior.ownerId && it.savedRef == named.project && it.uri == source
                }
                assertEquals(named.content.document, reopened.document)
                assertEquals(layer, reopened.document.creative.stickers.single())

                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                compose.waitUntil(15_000) { pickers.output != null }
                compose.runOnIdle { pickers.destination(destination) }
                waitText("Saved 320 × 320", substring = true)
                val exported = fixture.read(destination)
                val image = requireNotNull(BitmapFactory.decodeByteArray(exported, 0, exported.size))
                try {
                    assertEquals(320, image.width)
                    assertEquals(320, image.height)
                    assertEquals(Color.RED, image.getPixel(160, 160))
                    assertEquals(BASE, image.getPixel(35, 35))
                } finally {
                    image.recycle()
                }
                assertEquals(named, ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(usageBefore, usage.load())
                assertArrayEquals(artwork, retained.readBytes())
                assertArrayEquals(artwork, fixture.read(imported))
                assertArrayEquals(replacement, fixture.read(different))
                assertArrayEquals(photo, fixture.read(source))
                assertArrayEquals(photo, fixture.read(receiver))
            }
        }
    }

    @Test fun exactCustomArtworkRepairInOneCollageChildKeepsItsExistingStickerUntilDone() {
        Fixture(target).use { fixture ->
            val providerRoot = File(target.filesDir, "collage-package-sources-v1")
            check(providerRoot.mkdirs() || providerRoot.isDirectory)
            val providerFolder = Files.createTempDirectory(providerRoot.toPath(), "gz-collage-repair-").toFile()
            try {
                fun ownedFile(name: String, bytes: ByteArray): Uri {
                    val file = File(providerFolder, name).apply { writeBytes(bytes) }
                    return FileProvider.getUriForFile(target, "${target.packageName}.nativework", file)
                }
                val original = originalPng()
                val artwork = transparentCustomPng()
                val outputMarker = byteArrayOf(29, 43, 71)
                val source = ownedFile("shared-photo.png", original)
                val submitted = ownedFile("exact-custom-art.png", artwork)
                val destination = ownedFile("repair-output.png", outputMarker)
                assertEquals(3, setOf(source, submitted, destination).size)
                val digest = NamedProjectIdentity.version(artwork)
                val ref = RegularStickerRef(RegularCustomStickerStore.PACK_ID, digest)
                val identity = ProMaskSourceRef(NamedProjectIdentity.version(original), original.size.toLong(),
                    ProPixelSize(320, 320))
                val parent = CollageDocument(List(2) { CollagePhoto(source.toString(), sourceIdentity = identity) },
                    CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                        cornerRadius = 0f, background = CollageBackground.TRANSPARENT, quality = CollageQuality.STANDARD))
                val sibling = parent.photos[0]
                val tile = parent.photos[1]
                assertNotEquals(sibling.id, tile.id)
                val parentName = "Collage before repair"
                val photoName = "Independent tile baseline"
                assertTrue(CollageStore.save(fixture.storage, parentName, parent))
                val namedParent = requireNotNull(CollageStore.loadNamed(fixture.storage, parentName))
                val shown = mutableStateOf(CollageDocument())
                val pickers = Pickers(source, deferSticker = true)
                val custom = RegularCustomStickerStore(fixture.storage)
                val usage = RegularStickerUsage(fixture.storage)

                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        val storage = fixture.isolated(activity)
                        activity.setContent {
                            val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                            CompositionLocalProvider(LocalContext provides storage,
                                LocalActivityResultRegistryOwner provides pickers) {
                                MaterialTheme(colorScheme = darkColorScheme()) {
                                    CollageWorkspaceScreenContent(shown.value, { shown.value = it }, {},
                                        {}, session.value, { session.value = it })
                                }
                            }
                        }
                    }

                    option("Open project…")
                    val savedRow = compose.onNodeWithText(parentName, substring = false)
                    waitText(parentName)
                    savedRow.performScrollTo().assertIsDisplayed().performClick()
                    compose.onNode(hasText("Open", substring = false) and hasAnyAncestor(isDialog())).performClick()
                    waitText("Saved collage opened")
                    compose.runOnIdle { assertEquals(parent, shown.value) }

                    val sections = hasTestTag("collage-sections")
                    val photos = hasText("Photos", substring = false)
                    compose.onNode(sections).performScrollToNode(photos)
                    compose.onNode(photos and hasAnyAncestor(sections)).assertIsDisplayed().assertIsEnabled().performClick()
                    tap("Photo 2")
                    compose.onNodeWithText("Photo 2", substring = false).assertIsSelected()
                    compose.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Edit selected"))
                    tap("Edit selected")
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
                    option("Save photo project")
                    waitText("Save photo project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(photoName)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
                    waitText("Project saved on your phone")
                    val namedPhoto = requireNotNull(ProjectStore.loadNamed(fixture.storage, photoName))
                    assertEquals(tile.edits, namedPhoto.content.document)
                    assertEquals(source, namedPhoto.content.image)

                    selectStickers()
                    tap("+ Add sticker")
                    tap("Import PNG or WebP…")
                    compose.waitUntil(15_000) { pickers.sticker != null }
                    compose.runOnIdle { pickers.deliverSticker(submitted) }
                    waitText("Sticker 1")
                    var acknowledged: CollageChildRecoveryStore.Snapshot? = null
                    compose.waitUntil(20_000) {
                        val current = CollageChildRecoveryStore.read(fixture.storage)
                        val draft = current.draft
                        val layer = draft?.child?.edits?.creative?.stickers?.singleOrNull()
                        if (draft != null && draft.anchor.tileId == tile.id && draft.child.saved == namedPhoto.project &&
                            layer != null && layer.artwork == ref && draft.child.creative.stickerId == layer.id &&
                            CollageRootRecoveryStore.read(fixture.storage).version == draft.anchor.parentVersion) {
                            acknowledged = current
                        }
                        acknowledged != null
                    }
                    val before = requireNotNull(acknowledged)
                    val draft = requireNotNull(before.draft)
                    val layer = draft.child.edits.creative.stickers.single()
                    val parentBefore = CollageRootRecoveryStore.read(fixture.storage)
                    val completedBefore = CollageTileRecoveryStore.read(fixture.storage)
                    assertEquals(parentBefore.draft, draft.parent)
                    assertEquals(parentBefore.version, draft.anchor.parentVersion)
                    assertEquals(parent, draft.parent.document)
                    assertEquals(namedPhoto.content.document, draft.child.clean)
                    assertEquals(listOf(tile.edits), draft.child.history.undo)
                    assertEquals(layer.id, draft.child.creative.stickerId)
                    val libraryBefore = custom.listing()
                    val usageBefore = usage.load()
                    val retained = File(fixture.storage.filesDir, "regular-custom-stickers-v1/$digest.art")
                    assertArrayEquals(artwork, retained.readBytes())
                    assertTrue(retained.delete())
                    assertThrows(IOException::class.java) { custom.portable(digest) {} }

                    tap("+ Add sticker")
                    chooseCategory("Custom")
                    val repairTag = "regular-sticker-repair-" + digest
                    val repair = hasTestTag(repairTag) and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(repair).fetchSemanticsNodes().size == 1 }
                    val thumbnail = compose.onNodeWithTag("regular-sticker-" + digest)
                    thumbnail.assertIsDisplayed().assertIsNotEnabled()
                    compose.onNode(repair and hasText("Repair original", substring = false))
                        .assertIsDisplayed().performTouchInput { click(center) }
                    compose.waitUntil(15_000) { pickers.sticker != null }
                    compose.runOnIdle { pickers.deliverSticker(submitted) }
                    waitText("Custom sticker original repaired.")
                    assertChoice(digest)
                    thumbnail.assertIsDisplayed().assertIsEnabled()
                    compose.onNodeWithTag(repairTag).assertDoesNotExist()
                    assertArrayEquals(artwork, retained.readBytes())
                    tap("Close")
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("regular-sticker-browser").fetchSemanticsNodes().isEmpty()
                    }
                    compose.onNodeWithText("Sticker 1", substring = false).assertIsDisplayed().assertIsSelected()
                    compose.onNodeWithText("Sticker 2", substring = false).assertDoesNotExist()
                    assertEquals(before, CollageChildRecoveryStore.read(fixture.storage))
                    assertEquals(parentBefore, CollageRootRecoveryStore.read(fixture.storage))
                    assertEquals(completedBefore, CollageTileRecoveryStore.read(fixture.storage))
                    assertEquals(namedParent, CollageStore.loadNamed(fixture.storage, parentName))
                    assertEquals(namedPhoto, ProjectStore.loadNamed(fixture.storage, photoName))
                    assertEquals(libraryBefore, custom.listing())
                    assertEquals(usageBefore, usage.load())
                    compose.runOnIdle { assertEquals(parent, shown.value) }

                    val applied = parent.copy(photos = listOf(sibling, tile.copy(edits = draft.child.edits)))
                    tap("Done")
                    compose.waitUntil(25_000) {
                        shown.value == applied && CollageChildRecoveryStore.read(fixture.storage).draft == null
                    }
                    assertEquals(layer, shown.value.photos[1].edits.creative.stickers.single())
                    assertEquals(sibling, shown.value.photos.first())
                    val completed = requireNotNull(CollageTileRecoveryStore.read(fixture.storage).draft)
                    assertEquals(applied, completed.document)
                    assertEquals(tile.id, completed.selectedTileId)
                    compose.waitUntil(20_000) { CollageRootRecoveryStore.read(fixture.storage).draft?.document == applied }
                    val appliedRoot = requireNotNull(CollageRootRecoveryStore.read(fixture.storage).draft)
                    assertEquals(draft.parent.session.history.undo + parent, appliedRoot.session.history.undo)
                    assertTrue(appliedRoot.session.history.redo.isEmpty())

                    option("Export image…")
                    tap("JPEG · JPG  ▾")
                    tap("PNG · Lossless")
                    tap("Save PNG")
                    compose.waitUntil(15_000) { pickers.output != null }
                    assertArrayEquals(outputMarker, fixture.read(destination))
                    compose.runOnIdle { pickers.destination(destination) }
                    compose.waitUntil(45_000) {
                        compose.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                            fixture.read(destination).size > outputMarker.size
                    }
                    val png = fixture.read(destination)
                    assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
                    val image = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
                    try {
                        assertEquals(CollageQuality.STANDARD.maxEdge, image.width)
                        assertEquals(image.width, image.height)
                        assertEquals(BASE, image.getPixel(image.width / 4, image.height / 2))
                        assertEquals(Color.RED, image.getPixel(image.width * 3 / 4, image.height / 2))
                        assertEquals(BASE, image.getPixel(image.width * 3 / 4, image.height / 4))
                    } finally { image.recycle() }
                    assertEquals(namedParent, CollageStore.loadNamed(fixture.storage, parentName))
                    assertEquals(namedPhoto, ProjectStore.loadNamed(fixture.storage, photoName))
                    assertArrayEquals(original, fixture.read(source))
                    assertArrayEquals(artwork, fixture.read(submitted))
                }
            } finally { providerFolder.deleteRecursively() }
        }
    }

    @Test fun actualStickerHandlesRotateAndResizeOneOwnerThroughExportAndNamedReopen() {
        Fixture(target).use { fixture ->
            val original = originalPng()
            val source = fixture.media("canvas-transform-photo", original)
            val artwork = transparentCustomPng()
            val imported = fixture.media("canvas-transform-sticker", artwork)
            val sentinel = byteArrayOf(22, 9, 7)
            val output = fixture.media("canvas-transform-export", sentinel)
            lateinit var unrotated: EditDocument
            lateinit var finished: EditDocument
            val project = "Sticker canvas transform"
            withActivity(fixture, Pickers(source, imported)) {
                option("New Photo")
                val start = awaitRegular(fixture) { it.uri == source }
                selectStickers()
                tap("+ Add sticker")
                tap("Import PNG or WebP…")
                val placed = awaitRegular(fixture) { it.ownerId == start.ownerId &&
                    it.document.creative.stickers.size == 1 }
                val layer = placed.document.creative.stickers.single()
                unrotated = placed.document
                awaitStickerPreview(rotated = false)
                val canvas = stickerCanvas()
                val (origin, handle) = rotationHandle(canvas, layer)
                canvas.performTouchInput { click(handle) }
                assertEquals(placed, awaitRegular(fixture) { it.ownerId == placed.ownerId })
                canvas.performTouchInput {
                    down(0, handle)
                    moveTo(0, origin + Offset((origin.y - handle.y) * .75f, -(origin.y - handle.y) * .66f))
                    down(1, origin + Offset(-30f, 0f))
                    up(1)
                    up(0)
                }
                awaitStickerPreview(rotated = false)
                assertEquals(placed, awaitRegular(fixture) { it.ownerId == placed.ownerId })

                rotateStickerQuarterTurn(layer)
                val rotated = awaitRegular(fixture) { it.ownerId == placed.ownerId &&
                    abs(it.document.creative.stickers.single().rotation - 90f) < .2f }
                val turned = rotated.document.creative.stickers.single()
                assertEquals(layer.copy(rotation = turned.rotation), turned)
                assertEquals(placed.history.undo + placed.document, rotated.history.undo)
                awaitStickerPreview(rotated = true)

                val frame = stickerCanvas().fetchSemanticsNode().size
                val side = minOf(frame.width, frame.height).toFloat()
                val corner = Offset(-turned.height * side / 2f, turned.width * side / 2f)
                val stickerCenter = Offset(frame.width / 2f, frame.height / 2f)
                stickerCanvas().performTouchInput {
                    down(stickerCenter + corner)
                    moveTo(stickerCenter + corner * 1.28f)
                    up()
                }
                val sized = awaitRegular(fixture) { it.ownerId == placed.ownerId &&
                    it.document.creative.stickers.single().width > layer.width * 1.2f }
                val enlarged = sized.document.creative.stickers.single()
                assertEquals(layer.width * 1.28f, enlarged.width, .008f)
                assertEquals(layer.height * 1.28f, enlarged.height, .004f)
                assertEquals(turned, enlarged.copy(width = turned.width, height = turned.height))
                assertEquals(rotated.history.undo + rotated.document, sized.history.undo)
                pressHistory("Undo")
                awaitRegular(fixture) { it.document == rotated.document }
                pressHistory("Redo")
                awaitRegular(fixture) { it.document == sized.document }

                val grow = stickerTransformAction("Make sticker larger")
                compose.runOnIdle {
                    assertTrue(grow())
                    assertFalse(grow())
                }
                val larger = awaitRegular(fixture) {
                    it.ownerId == placed.ownerId && it.document.creative.stickers.single().width > enlarged.width
                }
                val largerLayer = larger.document.creative.stickers.single()
                assertEquals(enlarged.width * 1.1f, largerLayer.width, .0001f)
                assertEquals(enlarged.height * 1.1f, largerLayer.height, .0001f)
                assertEquals(enlarged, largerLayer.copy(width = enlarged.width, height = enlarged.height))
                assertEquals(sized.history.undo + sized.document, larger.history.undo)
                val spokenSize = stickerCanvas().fetchSemanticsNode().config[SemanticsProperties.StateDescription]
                val expectedSize = String.format(Locale.getDefault(), "%.1f%% wide, %.1f%% high.",
                    largerLayer.width * 100, largerLayer.height * 100)
                assertTrue(spokenSize.endsWith(expectedSize))

                val shrink = stickerTransformAction("Make sticker smaller")
                compose.runOnIdle { assertTrue(shrink()) }
                val smaller = awaitRegular(fixture) {
                    it.ownerId == placed.ownerId && it.document.creative.stickers.single().width < largerLayer.width
                }
                val smallerLayer = smaller.document.creative.stickers.single()
                assertEquals(enlarged.width, smallerLayer.width, .0001f)
                assertEquals(enlarged.height, smallerLayer.height, .0001f)
                assertEquals(larger.history.undo + larger.document, smaller.history.undo)
                pressHistory("Undo")
                awaitRegular(fixture) { it.document == larger.document }
                pressHistory("Redo")
                awaitRegular(fixture) { it.document == smaller.document }
                pressHistory("Undo")
                awaitRegular(fixture) { it.document == larger.document }
                pressHistory("Undo")
                awaitRegular(fixture) { it.document == sized.document }
                finished = sized.document
                assertEquals(placed.document.copy(creative = sized.document.creative), sized.document)

                option("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(project)
                tap("Save")
                waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(finished, named.content.document)
                awaitRegular(fixture) { it.ownerId == placed.ownerId && it.savedRef == named.project }
            }

            val pickers = Pickers(source)
            withActivity(fixture, pickers) {
                val recovered = awaitRegular(fixture) { it.uri == source && it.document == finished && it.savedRef != null }
                option("Open project…")
                tap(project)
                tap("Open project")
                awaitRegular(fixture) { it.uri == source && it.document == finished && it.ownerId != recovered.ownerId }
                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                compose.waitUntil(15_000) { pickers.output != null }
                assertArrayEquals(sentinel, fixture.read(output))
                compose.runOnIdle { pickers.destination(output) }
                waitText("Saved 320 × 320", substring = true)
                val data = fixture.read(output)
                val pixels = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
                try {
                    assertEquals(320, pixels.width)
                    assertEquals(320, pixels.height)
                    assertTrue(isRedArtwork(pixels.getPixel(160, 187)))
                    assertEquals(BASE, pixels.getPixel(184, 160))
                    assertEquals(BASE, pixels.getPixel(48, 48))
                } finally { pixels.recycle() }
            }

            val tile = CollagePhoto(source.toString(), edits = unrotated)
            val sibling = CollagePhoto(source.toString())
            val applied = AtomicReference<CollagePhoto?>()
            withActivity(fixture, Pickers(source), tile, { applied.set(it) }) {
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty() }
                selectStickers()
                awaitStickerPreview(rotated = false)
                rotateStickerQuarterTurn(unrotated.creative.stickers.single())
                awaitStickerPreview(rotated = true)
                tap("Done")
                compose.waitUntil(15_000) { applied.get() != null }
            }
            val updated = requireNotNull(applied.get())
            val priorSticker = unrotated.creative.stickers.single()
            val newSticker = updated.edits.creative.stickers.single()
            assertEquals(tile.id, updated.id)
            assertEquals(tile.uri, updated.uri)
            assertEquals(priorSticker.copy(rotation = newSticker.rotation), newSticker)
            assertEquals(90f, newSticker.rotation, .2f)
            assertEquals(tile.edits.copy(creative = updated.edits.creative), updated.edits)
            val collage = CollageDocument(listOf(updated, sibling), CollageLayout(
                template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f, cornerRadius = 0f))
            assertTrue(CollageStore.save(fixture.storage, "Sticker gesture tile", collage))
            val reopened = requireNotNull(CollageStore.loadNamed(fixture.storage, "Sticker gesture tile")).content
            assertEquals(collage, reopened)
            assertEquals(sibling, reopened.photos[1])
            val parentPixels = CollageSourceSnapshots(fixture.storage).use { snapshots ->
                runBlocking { snapshots.render(reopened, 640, 320, preview = false) {} }
            }
            try {
                assertTrue(isRedArtwork(parentPixels.getPixel(160, 182)))
                assertEquals(BASE, parentPixels.getPixel(182, 160))
                assertEquals(BASE, parentPixels.getPixel(480, 182))
            } finally { parentPixels.recycle() }
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(artwork, fixture.read(imported))
        }
    }

    private fun moveRightAction(): () -> Boolean = stickerTransformAction("Move sticker right")

    private fun stickerTransformAction(label: String): () -> Boolean =
        stickerCanvas().fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }.action

    private fun verifyStickerMoveActions() {
        fun assertHorizontalPosition(percent: Int) {
            val semantics = stickerCanvas().fetchSemanticsNode().config
            assertEquals("$percent% from left, 50% from top",
                semantics[SemanticsProperties.StateDescription].substringBefore('.'))
        }

        assertHorizontalPosition(50)
        val actions = stickerCanvas().fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Move sticker left", "Move sticker right", "Move sticker up", "Move sticker down",
            "Make sticker smaller", "Make sticker larger"), actions.map { it.label })
        val moveRight = actions.single { it.label == "Move sticker right" }
        compose.runOnIdle {
            assertTrue(moveRight.action())
            assertFalse(moveRight.action())
        }
        assertHorizontalPosition(55)
        pressHistory("Undo")
        assertHorizontalPosition(50)
        pressHistory("Redo")
        assertHorizontalPosition(55)
    }

    private fun verifyTileStickerDiscreteActions(storage: Context, tileId: String) {
        fun awaitTile(test: (CollageChildRecoveryStore.Draft) -> Boolean): CollageChildRecoveryStore.Draft {
            var found: CollageChildRecoveryStore.Draft? = null
            compose.waitUntil(20_000) {
                found = CollageChildRecoveryStore.read(storage).draft?.takeIf { it.anchor.tileId == tileId && test(it) }
                found != null
            }
            return requireNotNull(found)
        }
        fun flip(): SemanticsNodeInteraction {
            val row = hasTestTag("regular-sticker-layer-actions")
            compose.onNode(row).performScrollToIndex(2)
            return compose.onNode(hasText("Flip horizontally", substring = false) and hasAnyAncestor(row))
                .assertIsDisplayed().assertIsEnabled()
        }
        fun retained(node: SemanticsNodeInteraction): () -> Boolean =
            requireNotNull(node.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)

        val baseline = awaitTile { it.child.edits.creative.stickers.singleOrNull()?.x == .55f }.child
        val first = baseline.edits.creative.stickers.single()
        setProgress("Sticker rotation", 30f)
        val rotated = first.copy(rotation = 30f)
        val firstEdited = awaitTile { it.child.edits.creative.stickers == listOf(rotated) }.child
        val retiredFlip = retained(flip())
        val retiredReset = retained(compose.onNodeWithText("Reset", substring = false))

        val layers = compose.onNodeWithTag("regular-sticker-layers")
        layers.performScrollToIndex(0)
        add("blueberries", "1fad0")
        val pair = awaitTile { it.child.edits.creative.stickers.size == 2 }
        val second = pair.child.edits.creative.stickers.last()
        assertNotEquals(first.id, second.id)
        assertEquals(listOf(rotated, second), pair.child.edits.creative.stickers)
        compose.onNodeWithContentDescription("Collapse tools", substring = false).assertIsEnabled()
            .performTouchInput { click(center) }
        compose.onNodeWithContentDescription("Expand tools", substring = false).assertIsEnabled()
            .performTouchInput { click(center) }
        layers.performScrollToIndex(2)
        tap("Sticker 2")
        compose.onNodeWithText("Sticker 2", substring = false).assertIsDisplayed().assertIsSelected()
        val before = awaitTile { it.child.creative.stickerId == second.id && it.child.edits == pair.child.edits }
        compose.runOnIdle {
            retiredFlip()
            retiredReset()
        }
        val unchanged = awaitTile { it.child.creative.stickerId == second.id && it.child.edits == before.child.edits }
        assertEquals(before.anchor, unchanged.anchor)
        assertEquals(before.child.editorOwner, unchanged.child.editorOwner)
        assertEquals(before.child.revision, unchanged.child.revision)
        assertEquals(before.child.history, unchanged.child.history)
        compose.onNodeWithText("Sticker 2", substring = false).assertIsSelected()

        flip().performTouchInput { click(center) }
        val changed = second.copy(flipHorizontal = !second.flipHorizontal)
        val fresh = awaitTile { it.child.edits.creative.stickers == listOf(rotated, changed) }.child
        assertEquals(before.child.editorOwner, fresh.editorOwner)
        assertEquals(second.id, fresh.creative.stickerId)
        assertEquals(before.child.revision + 1, fresh.revision)
        assertEquals(before.child.history.undo + before.child.edits, fresh.history.undo)
        assertTrue(fresh.history.redo.isEmpty())

        // Restore the qualified single-sticker artwork before the original Done and PNG assertions.
        for (checkpoint in listOf(before.child, firstEdited, baseline)) {
            pressHistory("Undo")
            val undone = awaitTile { it.child.edits == checkpoint.edits }.child
            assertEquals(checkpoint.editorOwner, undone.editorOwner)
            assertEquals(checkpoint.history.undo, undone.history.undo)
        }
    }

    private fun stickerCanvas(): SemanticsNodeInteraction {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("regular-sticker-transform").fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithTag("regular-sticker-transform").assertIsDisplayed()
    }

    private fun rotationHandle(node: SemanticsNodeInteraction, sticker: StickerOverlay): Pair<Offset, Offset> {
        val viewport = node.fetchSemanticsNode().size
        val side = minOf(viewport.width, viewport.height).toFloat()
        val center = Offset(viewport.width / 2f, viewport.height / 2f)
        val radius = 24f * target.resources.displayMetrics.density
        return center to (center - Offset(0f, sticker.height * side / 2f + radius * 1.5f))
    }

    private fun rotateStickerQuarterTurn(sticker: StickerOverlay) {
        val canvas = stickerCanvas()
        val (center, start) = rotationHandle(canvas, sticker)
        canvas.performTouchInput {
            down(start)
            moveTo(center + Offset(center.y - start.y, 0f))
            up()
        }
    }

    private fun awaitStickerPreview(rotated: Boolean) {
        val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
        var observed = "No preview frame sampled."
        try {
            compose.waitUntil(15_000) {
                val node = canvas.fetchSemanticsNode()
                val transform = compose.onAllNodesWithTag("regular-sticker-transform").fetchSemanticsNodes().singleOrNull()
                val dock = compose.onAllNodesWithTag("regular-sticker-layers").fetchSemanticsNodes().singleOrNull()
                val crop = node.boundsInRoot
                observed = "image=${node.size}@${node.positionInRoot}, clipped=$crop, " +
                    "transform=${transform?.boundsInRoot}, stickerDock=${dock?.boundsInRoot}"
                // The actual image and pointer plane must agree, with the highest
                // Sticker control below that exposed viewport.
                if (transform == null || dock == null || crop != transform.boundsInRoot ||
                    node.size != transform.size || node.positionInRoot != transform.positionInRoot ||
                    crop.bottom > dock.boundsInRoot.top) return@waitUntil false

                // PixelCopy captures the verified viewport. The fixture is square,
                // so ContentScale.Fit uses its shorter measured dimension.
                val preview = canvas.captureToImage()
                val pixels = preview.toPixelMap()
                val side = minOf(node.size.width, node.size.height).toFloat()
                val x = (node.positionInRoot.x + node.size.width * .5f).roundToInt() - crop.left.roundToInt()
                val y = (node.positionInRoot.y + node.size.height * .5f).roundToInt() - crop.top.roundToInt()
                val delta = (22f * side / 320f).roundToInt()
                val guideClearance = (10f * side / 320f).roundToInt().coerceAtLeast(1)
                val reach = (42f * side / 320f).roundToInt()
                observed += ", capture=${preview.width}x${preview.height}, fittedCenter=$x,$y, squareSide=$side"
                if (x - reach < 0 || y - reach < 0 ||
                    x + reach >= preview.width || y + reach >= preview.height) return@waitUntil false

                val redX = pixels[x + delta, y].toArgb()
                val redY = pixels[x, y + delta].toArgb()
                val centerPixel = pixels[x, y].toArgb()
                // The rotation stem lies on the center of the short axis.
                // Sample both sides off that axis, away from the guide and the resize corner.
                val outsideA = if (rotated) pixels[x + delta, y + guideClearance].toArgb()
                    else pixels[x + guideClearance, y + delta].toArgb()
                val outsideB = if (rotated) pixels[x - delta, y - guideClearance].toArgb()
                    else pixels[x - guideClearance, y - delta].toArgb()
                val background = pixels[x - reach, y - reach].toArgb()
                val stride = (side / 320f).roundToInt().coerceAtLeast(1)
                var left = Int.MAX_VALUE
                var top = Int.MAX_VALUE
                var right = -1
                var bottom = -1
                for (py in y - reach..y + reach step stride) for (px in x - reach..x + reach step stride) {
                    if (isRedArtwork(pixels[px, py].toArgb())) {
                        left = minOf(left, px)
                        top = minOf(top, py)
                        right = maxOf(right, px)
                        bottom = maxOf(bottom, py)
                    }
                }
                observed += ", center/axes=${centerPixel.toUInt().toString(16)}/" +
                    "${redX.toUInt().toString(16)}/${redY.toUInt().toString(16)}, " +
                    "outside=${outsideA.toUInt().toString(16)}/${outsideB.toUInt().toString(16)}, " +
                    "background=${background.toUInt().toString(16)}, redBounds=$left,$top—$right,$bottom"
                if (right < left || bottom < top) return@waitUntil false
                val inkWidth = (right - left + stride).toFloat()
                val inkHeight = (bottom - top + stride).toFloat()
                val major = if (rotated) inkHeight else inkWidth
                val minor = if (rotated) inkWidth else inkHeight
                isRedArtwork(centerPixel) && isRedArtwork(if (rotated) redY else redX) &&
                    isFixtureBackground(outsideA) && isFixtureBackground(outsideB) && isFixtureBackground(background) &&
                    major > minor * 1.6f &&
                    abs((left + right) * .5f - x) <= 4f * stride &&
                    abs((top + bottom) * .5f - y) <= 4f * stride
            }
        } catch (failure: ComposeTimeoutException) {
            throw AssertionError("Visible sticker preview did not match rotated=$rotated: $observed", failure)
        }
    }

    private fun isFixtureBackground(pixel: Int): Boolean =
        Color.alpha(pixel) == 255 && abs(Color.red(pixel) - Color.red(BASE)) <= 1 &&
            abs(Color.green(pixel) - Color.green(BASE)) <= 1 &&
            abs(Color.blue(pixel) - Color.blue(BASE)) <= 1

    private fun isRedArtwork(color: Int): Boolean = Color.red(color) > Color.blue(color) + 80

    private fun chooseCategory(label: String) {
        compose.onNodeWithTag("regular-sticker-categories").performScrollToNode(hasText(label))
        tap(label)
    }

    private fun assertChoice(digest: String) {
        val ready = hasTestTag("regular-sticker-" + digest) and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun withActivity(
        fixture: Fixture, pickers: Pickers, tile: CollagePhoto? = null,
        done: ((CollagePhoto) -> Unit)? = null, test: () -> Unit
    ) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent { workspace(fixture.isolated(activity), pickers, tile, done) }
            }
            test()
        }
    }

    @Composable
    private fun workspace(context: Context, pickers: Pickers, tile: CollagePhoto?, done: ((CollagePhoto) -> Unit)?) {
        CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides pickers) {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PhotoEditorScreen(initialCollagePhoto = tile, onDoneCollagePhoto = done, recoverStandaloneRegular = tile == null)
            }
        }
    }

    private fun add(query: String, id: String) {
        tap("+ Add sticker")
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("regular-sticker-query").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("regular-sticker-query").performTextInput(query)
        val ready = hasTestTag("regular-sticker-" + id) and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(ready).performClick()
    }

    private fun selectStickers() {
        compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Stickers"))
        tap("Stickers")
    }

    private fun action(index: Int, label: String) {
        compose.onNodeWithTag("regular-sticker-layer-actions").performScrollToIndex(index)
        tap(label)
    }

    private fun setProgress(label: String, value: Float) {
        compose.onNodeWithContentDescription("Adjust " + label, substring = false)
            .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(value)) }
    }

    private fun pressHistory(label: String) = compose.onNodeWithContentDescription(label).performClick()

    private fun option(label: String) {
        tap("Options")
        tap(label)
    }

    private fun tap(label: String) {
        val command = hasText(label) and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(command).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(command).performClick()
    }

    private fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitRegular(fixture: Fixture, predicate: (NativeRegularState) -> Boolean): NativeRegularState {
        var found: NativeRegularState? = null
        compose.waitUntil(15_000) {
            val regular = runBlocking {
                val catalog = (fixture.store.recover() as? NativeWorkResult.Ok)?.value
                val active = catalog?.active?.ref ?: return@runBlocking null
                (fixture.store.load(active) as? NativeWorkResult.Ok)?.value?.state?.regular
            }
            found = regular?.takeIf(predicate)
            found != null
        }
        return requireNotNull(found)
    }

    private class Fixture(private val base: Context) : Closeable {
        private val root = Files.createTempDirectory(base.cacheDir.toPath(), "regular-sticker-").toFile()
        private val files = File(root, "files").apply { check(mkdir()) }
        private val cache = File(root, "cache").apply { check(mkdir()) }
        private val prefs = mutableSetOf<String>()
        private val uris = mutableListOf<Uri>()
        private val resolver = base.contentResolver
        val storage = isolated(base)
        val store = NativeWorkStore(storage)

        fun isolated(context: Context) = object : ContextWrapper(context) {
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val isolatedName = root.name + "-" + name
                synchronized(prefs) { prefs += isolatedName }
                return super.getSharedPreferences(isolatedName, mode)
            }
        }

        fun media(role: String, bytes: ByteArray): Uri {
            val item = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-sticker-" + role + "-" + UUID.randomUUID() + ".png")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }))
            uris += item
            requireNotNull(resolver.openOutputStream(item, "wt")).use { it.write(bytes) }
            return item
        }

        fun write(uri: Uri, bytes: ByteArray) {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }

        fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        override fun close() {
            uris.forEach { resolver.delete(it, null, null) }
            synchronized(prefs) { prefs.forEach { base.deleteSharedPreferences(it) } }
            root.deleteRecursively()
        }
    }

    private class Pickers(
        private val source: Uri,
        private val custom: Uri? = null,
        private val deferSticker: Boolean = false
    ) : ActivityResultRegistryOwner {
        @Volatile var sticker: Int? = null
            private set
        @Volatile var output: Int? = null
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia ->
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(source))
                    is ActivityResultContracts.OpenDocument -> {
                        assertTrue((input as Array<*>).contentEquals(arrayOf("image/png", "image/webp")))
                        if (deferSticker) {
                            check(sticker == null)
                            sticker = requestCode
                        } else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(requireNotNull(custom)))
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/png", intent.type)
                        output = requestCode
                    }
                    else -> error("Unexpected picker: " + contract.javaClass.name)
                }
            }
        }

        fun deliverSticker(uri: Uri?) {
            val selected = requireNotNull(sticker)
            sticker = null
            activityResultRegistry.dispatchResult(selected, if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                uri?.let { Intent().setData(it) })
        }

        fun destination(uri: Uri) {
            val selected = requireNotNull(output)
            output = null
            activityResultRegistry.dispatchResult(selected, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private companion object {
        const val PROJECT = "Edited sticker fixture"
        const val CUSTOM_PROJECT = "Retained custom sticker"
        const val AVOCADO_SHA = "526f16895dee591111aa502e6a07e3a8cd6262b4189be7f670c82a76e702f4d2"
        val BASE = Color.rgb(28, 48, 170)

        fun orderingStickerPng(): ByteArray = ByteArrayOutputStream().also { bytes ->
            val pixels = IntArray(64 * 64) { at ->
                if (at / 64 in 20..43) {
                    when (at % 64) {
                        in 10..25 -> Color.MAGENTA
                        in 26..37 -> Color.WHITE
                        in 38..53 -> Color.CYAN
                        else -> Color.TRANSPARENT
                    }
                } else Color.TRANSPARENT
            }
            val bitmap = Bitmap.createBitmap(pixels, 64, 64, Bitmap.Config.ARGB_8888)
            try { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)) }
            finally { bitmap.recycle() }
        }.toByteArray()

        fun transparentCustomPng(): ByteArray = ByteArrayOutputStream().also { bytes ->
            val pixels = IntArray(64 * 32) { at ->
                if (at % 64 in 10..53 && at / 64 in 5..26) Color.RED else Color.TRANSPARENT
            }
            val bitmap = Bitmap.createBitmap(pixels, 64, 32, Bitmap.Config.ARGB_8888)
            try { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)) }
            finally { bitmap.recycle() }
        }.toByteArray()

        fun originalPng(): ByteArray = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(BASE)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally { bitmap.recycle() }
        }.toByteArray()
    }
}

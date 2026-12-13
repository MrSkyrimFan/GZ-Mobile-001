package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageRaster
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.ShapeKind
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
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
class AndroidRegularShapeActionsRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun duplicateAndOneStepOrderChangeTheActualExportAndSurviveNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val sentinel = byteArrayOf(53, 1, 62, 98)
        val projectName = "Shape ordering fixture"
        val red = ShapeOverlay(kind = ShapeKind.RECTANGLE, color = Red, filled = true)
        val blue = ShapeOverlay(kind = ShapeKind.ELLIPSE, color = Blue, filled = true)
        val clone = red.copy(x = .53125f, y = .53125f)
        val placed = listOf(red, blue)
        val duplicated = listOf(red, clone, blue)
        val redInFront = listOf(red, blue, clone)
        val ellipseInFront = listOf(red, blue, clone.copy(kind = ShapeKind.ELLIPSE))
        RegularDngWorkspace(context).use { workspace ->
            val source = workspace.png("shape-actions-original", original)
            val redOutput = workspace.png("shape-actions-front", sentinel)
            val blueOutput = workspace.png("shape-actions-back", sentinel)
            workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openOrdinary(source)
                val entry = editor.awaitRegular { it.uri == source }
                selectShapes()
                tap("+ Rectangle")
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document.creative.shapes.size == 1 }
                color("Red")
                fillShape()
                tap("+ Ellipse")
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document.creative.shapes.size == 2 }
                color("Blue")
                fillShape()
                val before = editor.awaitRegular { it.ownerId == entry.ownerId && it.document.creative.shapes == placed }
                selectShape("Rectangle 1")
                openShapeActions()
                compose.onNodeWithTag("regular-shape-action-backward").assertIsDisplayed().assertIsNotEnabled()
                shapeAction("duplicate")
                val copied = editor.awaitRegular { it.ownerId == entry.ownerId && it.document.creative.shapes == duplicated }
                assertEquals(before.history.undo.size + 1, copied.history.undo.size)
                assertEquals(before.document, copied.history.undo.last())
                assertEquals(before.document.copy(creative = before.document.creative.copy(shapes = duplicated)), copied.document)

                openShapeActions()
                shapeAction("forward")
                val front = editor.awaitRegular { it.ownerId == entry.ownerId && it.document.creative.shapes == redInFront }
                assertEquals(copied.history.undo.size + 1, front.history.undo.size)
                assertEquals(copied.document, front.history.undo.last())
                openShapeActions()
                compose.onNodeWithTag("regular-shape-action-forward").assertIsDisplayed().assertIsNotEnabled()
                shapeAction("backward")
                val back = editor.awaitRegular { it.ownerId == entry.ownerId && it.document.creative.shapes == duplicated }
                assertEquals(front.history.undo.size + 1, back.history.undo.size)
                assertEquals(front.document, back.history.undo.last())

                editor.sendOrdinaryPng(blueOutput) { assertArrayEquals(sentinel, workspace.read(blueOutput)) }
                editor.waitText("Saved 96 × 72", substring = true)
                assertPixels(workspace.read(blueOutput), center = Blue, cloneCorner = Red)
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == front.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == back.document }
                editor.undo()
                val beforeKind = editor.awaitRegular { it.ownerId == entry.ownerId && it.document == front.document }
                selectShape("Rectangle 3")
                openShapeActions()
                shapeAction("change-kind")
                compose.onNodeWithTag("regular-shape-kind-RECTANGLE").assertIsDisplayed().assertIsNotEnabled()
                compose.onNodeWithTag("regular-shape-kind-cancel").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.onNodeWithTag("regular-shape-kind-RECTANGLE").assertDoesNotExist()
                assertEquals(beforeKind, editor.awaitRegular { it.ownerId == entry.ownerId })

                openShapeActions()
                shapeAction("change-kind")
                compose.onNodeWithTag("regular-shape-kind-ELLIPSE").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                val converted = editor.awaitRegular {
                    it.ownerId == entry.ownerId && it.document.creative.shapes == ellipseInFront
                }
                assertEquals(beforeKind.document.copy(creative = beforeKind.document.creative.copy(shapes = ellipseInFront)),
                    converted.document)
                assertEquals(beforeKind.history.undo + beforeKind.document, converted.history.undo)
                assertEquals(source, converted.uri)
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == beforeKind.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == converted.document }

                editor.saveProject(projectName)
                val named = requireNotNull(ProjectStore.loadNamed(workspace.storage, projectName))
                assertEquals(projectName, named.project.name)
                assertEquals(converted.document, named.content.document)
                editor.awaitRegular { it.ownerId == entry.ownerId && it.savedRef == named.project &&
                    it.clean == converted.document }
            }, afterRecreate = { editor ->
                val cold = editor.awaitRegular { it.savedRef != null && it.document.creative.shapes == ellipseInFront }
                val saved = requireNotNull(cold.savedRef)
                assertEquals(projectName, saved.name)
                editor.openProject(saved.name)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved &&
                    it.document == cold.document && it.uri == source }
                assertEquals(ellipseInFront, reopened.document.creative.shapes)
                selectShapes()
                selectShape("Ellipse 3")
                openAndDismissFocusedShapeMenuWithBack {
                    compose.onNodeWithTag("regular-shape-action-forward").assertIsDisplayed().assertIsNotEnabled()
                    compose.onNodeWithTag("regular-shape-action-backward").assertIsDisplayed().assertIsEnabled()
                }
                editor.sendOrdinaryPng(redOutput) { assertArrayEquals(sentinel, workspace.read(redOutput)) }
                editor.waitText("Saved 96 × 72", substring = true)
                assertPixels(workspace.read(redOutput), center = Red, cloneCorner = Base)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            })
            assertArrayEquals(original, workspace.read(source))
        }
    }

    @Test fun sixtyFourShapesKeepBothLimitsAndEveryNamedPngSample() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val width = 640
        val height = 480
        val original = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Base)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally {
                bitmap.recycle()
            }
        }.toByteArray()

        fun column(index: Int) = 40 + 80 * (index % 8)
        fun row(index: Int) = 32 + 56 * (index / 8)
        fun color(index: Int) = Color.rgb(42 + 3 * index, 180 - 2 * index, 46 + 3 * index)
        val grid = List(62) { index ->
            ShapeOverlay(kind = ShapeKind.RECTANGLE, x = column(index) / width.toFloat(),
                y = row(index) / height.toFloat(), width = .025f, height = .028f,
                color = color(index), filled = true)
        }
        val marker = ShapeOverlay(kind = ShapeKind.RECTANGLE, x = .84375f, y = .9f,
            width = .025f, height = .028f, color = Color.rgb(244, 94, 28), filled = true)
        val before = EditDocument(creative = CreativeDocument(shapes = grid + marker))
        val copy = marker.copy(x = marker.x + .03125f, y = marker.y + .03125f)
        val expected = before.copy(creative = before.creative.copy(shapes = before.creative.shapes + copy))
        val name = "Sixty four shapes"
        val sentinel = byteArrayOf(27, 54, 19)

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("shape-capacity-source", original)
            val output = fixture.png("shape-capacity-export", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, name, source, before))
            fixture.withEditor(compose) { editor ->
                editor.openProject(name)
                val opened = editor.awaitRegular { it.uri == source && it.document == before && it.savedRef != null }
                selectShapes()
                val limitGuidance = compose.onNodeWithText(
                    "Limit of 64 shapes reached. Delete one to add another.", substring = false
                )
                limitGuidance.assertDoesNotExist()
                selectShape("Rectangle 63")
                compose.onNodeWithText("Rectangle 63", substring = false).assertIsSelected()
                val selected = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == before && it.viewport?.selectedObjectIndex == 62
                }
                compose.onNodeWithText("+ Rectangle", substring = false).assertIsDisplayed().assertIsEnabled()
                openShapeActions()
                shapeAction("duplicate")
                val capped = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == expected && it.viewport?.selectedObjectIndex == 63
                }
                assertEquals(64, capped.document.creative.shapes.size)
                assertEquals(selected.history.undo + before, capped.history.undo)
                assertTrue(capped.history.redo.isEmpty())
                compose.onNodeWithTag("regular-shape-layers")
                    .performScrollToNode(hasText("Rectangle 64", substring = false))
                compose.onNodeWithText("Rectangle 64", substring = false).assertIsSelected()
                compose.onNodeWithText("+ Rectangle", substring = false).assertIsDisplayed().assertIsNotEnabled()
                openAndDismissFocusedShapeMenuWithBack {
                    compose.onNodeWithTag("regular-shape-action-duplicate")
                        .assertIsDisplayed().assertIsNotEnabled()
                }
                val delete = hasText("Delete", substring = false)
                compose.onNodeWithTag("regular-shape-layers").performScrollToNode(delete)
                compose.onNode(delete and hasAnyAncestor(hasTestTag("regular-shape-layers")))
                    .assertIsDisplayed().assertIsEnabled()
                limitGuidance.assertIsDisplayed()
                assertEquals(capped, editor.awaitRegular { it.ownerId == opened.ownerId })

                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == before }
                limitGuidance.assertDoesNotExist()
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == expected &&
                    it.history == capped.history }
                limitGuidance.assertIsDisplayed()
                editor.openMountedPhotoOption("Save project")
                editor.waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(name, saved.project.name)
                assertEquals(expected, saved.content.document)
                editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == saved.project &&
                    it.document == expected && it.clean == expected }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.uri == source && it.document == expected && it.savedRef != null }
                editor.openProject(name, restoredPhoto = true)
                editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == cold.savedRef &&
                    it.uri == source && it.document == expected }
                editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 640 × 480", substring = true)
            }

            val bytes = fixture.read(output)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(width, decoded.width)
                assertEquals(height, decoded.height)
                repeat(62) { index ->
                    assertEquals("Shape ${index + 1}", color(index), decoded.getPixel(column(index), row(index)))
                }
                assertEquals(marker.color, decoded.getPixel(540, 432))
                assertEquals(marker.color, decoded.getPixel(560, 447))
                assertEquals(Base, decoded.getPixel(14, 14))
            } finally {
                decoded.recycle()
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun selectedCollageTileCommitsOnlyItsOrderedShapesAndColdReopensThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val name = "Ordered shapes in one tile fixture"
        val red = ShapeOverlay(kind = ShapeKind.RECTANGLE, color = Red, filled = true)
        val blue = ShapeOverlay(kind = ShapeKind.ELLIPSE, color = Blue, filled = true)
        val clone = red.copy(x = .53125f, y = .53125f)
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("duplicate-shape-tile-source", original)
            val hash = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it.toInt() and 255) }
            val source = ProMaskSourceRef(hash, original.size.toLong(), ProPixelSize(96, 72))
            val other = CollagePhoto(uri.toString(), EditDocument(creative = CreativeDocument(shapes = listOf(blue))),
                sourceIdentity = source)
            val shaped = CollagePhoto(uri.toString(), EditDocument(creative = CreativeDocument(shapes = listOf(red, blue))),
                sourceIdentity = source)
            val before = CollageDocument(listOf(other, shaped))
            val updated = shaped.copy(edits = shaped.edits.copy(
                creative = shaped.edits.creative.copy(shapes = listOf(red, blue, clone))))
            val after = before.copy(photos = listOf(other, updated))
            assertTrue(CollageStore.save(fixture.storage, name, before))
            mountCollage(fixture) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == before }
                editSecondTile()
                selectShapes()
                selectShape("Rectangle 1")
                openShapeActions()
                shapeAction("duplicate")
                openShapeActions()
                shapeAction("forward")
                assertEquals(before, observed.get())
                tap("Done")
                compose.waitUntil(15_000) { observed.get() == after }
                assertEquals(other, observed.get().photos.first())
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
                assertEquals(other, observed.get().photos.first())
                assertEquals(source, observed.get().photos[1].sourceIdentity)
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    @Test fun precisePlacementChangesOneSelectedShapeAndExportsTheRotatedPixelsAfterNamedOpen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val sentinel = byteArrayOf(73, 9, 41, 6)
        val projectName = "Precise shape fixture"
        val red = ShapeOverlay(kind = ShapeKind.RECTANGLE, color = Red, filled = true)
        val blue = ShapeOverlay(kind = ShapeKind.ELLIPSE, color = Blue, filled = true)
        val placed = red.copy(x = .72f, y = .375f, width = .5f, height = .35f, rotation = -33f)
        RegularDngWorkspace(context).use { workspace ->
            val source = workspace.png("precise-shape-source", original)
            val output = workspace.png("precise-shape-export", sentinel)
            workspace.withEditor(compose) { editor ->
                editor.openOrdinary(source)
                val opened = editor.awaitRegular { it.uri == source }
                selectShapes()
                tap("+ Rectangle")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document.creative.shapes.size == 1 }
                color("Red")
                fillShape()
                tap("+ Ellipse")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document.creative.shapes.size == 2 }
                color("Blue")
                fillShape()
                val initial = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.creative.shapes == listOf(red, blue)
                }
                selectShape("Rectangle 1")
                openPreciseShape()
                shapePlacementAction("apply").assertIsDisplayed().assertIsNotEnabled()
                setShapePlacement("x", "72")
                setShapePlacement("width", "101")
                shapePlacementAction("apply").assertIsDisplayed().assertIsNotEnabled()
                shapePlacementAction("cancel").assertIsDisplayed().performTouchInput { click(center) }
                shapePlacementAction("apply").assertDoesNotExist()
                assertEquals(initial, editor.awaitRegular { it.ownerId == opened.ownerId })

                openPreciseShape()
                setShapePlacement("x", "72")
                setShapePlacement("y", "37,5")
                setShapePlacement("width", "50")
                setShapePlacement("height", "35")
                setShapePlacement("rotation", "-33")
                applyShapePlacement()
                val moved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.creative.shapes == listOf(placed, blue)
                }
                assertEquals(initial.document.copy(creative = initial.document.creative.copy(shapes = listOf(placed, blue))),
                    moved.document)
                assertEquals(initial.history.undo + initial.document, moved.history.undo)
                assertEquals(initial.uri, moved.uri)
                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == initial.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == moved.document }
                editor.saveProject(projectName)
                val named = requireNotNull(ProjectStore.loadNamed(workspace.storage, projectName))
                assertEquals(moved.document, named.content.document)
                editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == moved.document }
            }
            workspace.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.savedRef?.name == projectName && it.document.creative.shapes == listOf(placed, blue) }
                editor.openProject(projectName)
                editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == cold.savedRef && it.document == cold.document }
                editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, workspace.read(output)) }
                editor.waitText("Saved 96 × 72", substring = true)
                val exported = workspace.read(output)
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(exported, 0, exported.size))
                try {
                    assertEquals(96, bitmap.width)
                    assertEquals(72, bitmap.height)
                    // In the author frame this pixel is 21.9 px across and -1.9 px down from center.
                    // It is beyond the previous half width and outside the unrotated height.
                    assertEquals(Red, bitmap.getPixel(86, 13))
                    // This pixel is 10.8 px down in that frame, beyond the previous half height.
                    assertEquals(Red, bitmap.getPixel(80, 32))
                    assertEquals(Base, bitmap.getPixel(82, 35))
                    assertEquals(Red, bitmap.getPixel(69, 27))
                    assertEquals(Blue, bitmap.getPixel(43, 36))
                    assertEquals(Base, bitmap.getPixel(5, 5))
                } finally { bitmap.recycle() }
            }
            assertArrayEquals(original, workspace.read(source))
        }
    }

    @Test fun mirrorPlacementReflectsTheSelectedArrowAndSurvivesNamedOpen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource(width = 384, height = 288)
        val sentinel = byteArrayOf(22, 15, 40)
        val project = "Mirrored arrow fixture"
        val arrow = ShapeOverlay(kind = ShapeKind.ARROW, x = .25f, y = .25f, rotation = 45f, color = Red)
        val mirror = arrow.copy(x = .75f, rotation = 135f)
        val verticalArrow = mirror.copy(y = .75f, rotation = -135f)
        val sibling = ShapeOverlay(kind = ShapeKind.ELLIPSE, color = Blue, filled = true)
        val triangle = sibling.copy(kind = ShapeKind.TRIANGLE, y = .375f)
        val verticalTriangle = triangle.copy(y = .625f, rotation = 180f)
        RegularDngWorkspace(target).use { fixture ->
            val source = fixture.png("shape-mirror-source", original)
            val originalPlacement = fixture.png("shape-mirror-before", sentinel)
            val finalPlacement = fixture.png("shape-mirror-after", sentinel)
            val verticalPlacement = fixture.png("shape-mirror-up-down", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openOrdinary(source, scrollToCommand = true)
                val opened = editor.awaitRegular { it.uri == source }
                selectShapes()
                tap("+ Rectangle")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document.creative.shapes.size == 1 }
                openShapeActions()
                shapeAction("change-kind")
                compose.onNodeWithTag("regular-shape-kind-ARROW").performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                color("Red")
                openPreciseShape()
                setShapePlacement("x", "25")
                setShapePlacement("y", "25")
                setShapePlacement("rotation", "45")
                applyShapePlacement()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document.creative.shapes == listOf(arrow) }

                tap("+ Ellipse")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document.creative.shapes.size == 2 }
                color("Blue")
                fillShape()
                val before = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.creative.shapes == listOf(arrow, sibling)
                }
                editor.sendOrdinaryPng(originalPlacement) {
                    assertArrayEquals(sentinel, fixture.read(originalPlacement))
                }
                editor.waitText("Saved 384 × 288", substring = true)
                assertMirroredArrow(fixture.read(originalPlacement), headX = 140, clearX = 243)

                val siblingChip = compose.onNodeWithText("Ellipse 2", substring = false)
                compose.onNodeWithTag("regular-shape-layers")
                    .performScrollToNode(hasText("Ellipse 2", substring = false))
                val selectSibling = requireNotNull(siblingChip.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                selectShape("Arrow 1")
                openShapeActions()
                val mirrorAction = compose.onNodeWithTag("regular-shape-action-mirror-placement")
                val staleAfterSelection = requireNotNull(mirrorAction.performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                compose.runOnIdle {
                    assertTrue(selectSibling())
                    assertTrue(staleAfterSelection())
                }
                siblingChip.assertIsDisplayed().assertIsSelected()
                assertEquals(before, editor.awaitRegular { it.ownerId == opened.ownerId })

                selectShape("Arrow 1")
                openShapeActions()
                val stale = requireNotNull(compose.onNodeWithTag("regular-shape-action-mirror-placement")
                    .performScrollTo().assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                shapeAction("mirror-placement")
                val mirrored = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.creative.shapes == listOf(mirror, sibling)
                }
                compose.runOnIdle { stale() }
                assertEquals(mirrored, editor.awaitRegular { it.ownerId == opened.ownerId })
                assertEquals(before.history.undo + before.document, mirrored.history.undo)
                assertEquals(source, mirrored.uri)
                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == before.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == mirrored.document }

                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(mirrored.document, named.content.document)
                editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == mirrored.document
                }
            }, afterRecreate = { editor ->
                val cold = editor.awaitRegular {
                    it.savedRef?.name == project && it.document.creative.shapes == listOf(mirror, sibling)
                }
                val saved = requireNotNull(cold.savedRef)
                editor.openProject(saved.name, restoredPhoto = true)
                val namedHorizontal = editor.awaitRegular {
                    it.ownerId != cold.ownerId && it.savedRef == saved && it.uri == source && it.document == cold.document
                }
                editor.sendOrdinaryPng(finalPlacement) {
                    assertArrayEquals(sentinel, fixture.read(finalPlacement))
                }
                editor.waitText("Saved 384 × 288", substring = true)
                assertMirroredArrow(fixture.read(finalPlacement), headX = 243, clearX = 140)

                selectShapes()
                selectShape("Arrow 1")
                mirrorUpDown()
                val arrowMoved = editor.awaitRegular {
                    it.ownerId == namedHorizontal.ownerId && it.uri == source &&
                        it.document.creative.shapes == listOf(verticalArrow, sibling)
                }
                assertEquals(namedHorizontal.history.undo + namedHorizontal.document, arrowMoved.history.undo)

                selectShape("Ellipse 2")
                openShapeActions()
                shapeAction("change-kind")
                compose.onNodeWithTag("regular-shape-kind-TRIANGLE").performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                openPreciseShape()
                setShapePlacement("y", "37.5")
                applyShapePlacement()
                val beforeUpDown = editor.awaitRegular {
                    it.ownerId == namedHorizontal.ownerId && it.document.creative.shapes == listOf(verticalArrow, triangle)
                }
                mirrorUpDown()
                val moved = editor.awaitRegular {
                    it.ownerId == namedHorizontal.ownerId && it.uri == source &&
                        it.document.creative.shapes == listOf(verticalArrow, verticalTriangle)
                }
                assertEquals(beforeUpDown.history.undo + beforeUpDown.document, moved.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == moved.ownerId && it.document == beforeUpDown.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == moved.ownerId && it.document == moved.document }

                editor.openMountedPhotoOption("Save project")
                editor.waitText("Project saved on your phone")
                val updated = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(moved.document, updated.content.document)
                editor.awaitRegular {
                    it.ownerId == moved.ownerId && it.savedRef == updated.project && it.clean == moved.document
                }
                editor.openProject(updated.project.name, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != moved.ownerId && it.uri == source && it.savedRef == updated.project &&
                        it.document == moved.document
                }
                editor.sendOrdinaryPng(verticalPlacement) {
                    assertEquals(reopened.ownerId, requireNotNull(journal.read(ExportWorkspace.PHOTO)).nativeOwnerId)
                    assertArrayEquals(sentinel, fixture.read(verticalPlacement))
                }
                compose.waitUntil(15_000) { journal.read(ExportWorkspace.PHOTO) == null }
                editor.waitText("Saved 384 × 288", substring = true)
                assertUpDownPixels(fixture.read(verticalPlacement))
            })
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun flipSelectedShapeInPlaceKeepsItsAnchorAndSurvivesNamedOpen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource(width = 384, height = 288)
        val sentinel = byteArrayOf(22, 15, 40)
        val name = "Shape flip in place"
        val arrow = ShapeOverlay(kind = ShapeKind.ARROW, x = .25f, y = .375f, width = .28f, height = .20f,
            rotation = 45f, color = Red)
        val flippedArrow = arrow.copy(rotation = 135f)
        val sibling = ShapeOverlay(kind = ShapeKind.ELLIPSE, color = Blue, filled = true)
        val flipTag = "regular-shape-action-flip-horizontal"

        fun hasShapeSelection(state: NativeRegularState, owner: String, index: Int): Boolean =
            state.ownerId == owner && state.viewport?.let {
                it.tool == "SHAPES" && it.selectedObjectIndex == index
            } == true

        fun assertExactState(step: String, expected: NativeRegularState, actual: NativeRegularState) {
            if (expected == actual) return
            val changed = mapOf(
                "owner" to (expected.ownerId != actual.ownerId),
                "original" to (expected.sourceId != actual.sourceId || expected.sourceRevision != actual.sourceRevision ||
                    expected.uri != actual.uri || expected.ordinaryOriginalProof != actual.ordinaryOriginalProof ||
                    expected.precision != actual.precision || expected.precisionFormat != actual.precisionFormat),
                "contentRevision" to (expected.contentRevision != actual.contentRevision),
                "document" to (expected.document != actual.document),
                "history" to (expected.history != actual.history),
                "entry/clean/reset" to (expected.entry != actual.entry || expected.clean != actual.clean ||
                    expected.reset != actual.reset),
                "savedRef" to (expected.savedRef != actual.savedRef),
                "viewport" to (expected.viewport != actual.viewport)
            ).filterValues { it }.keys
            throw AssertionError("$step changed ${changed.joinToString()}. " +
                "Revision ${expected.contentRevision} → ${actual.contentRevision}. " +
                "Viewport ${expected.viewport} → ${actual.viewport}.")
        }

        RegularDngWorkspace(target).use { fixture ->
            val source = fixture.png("shape-flip-source", original)
            val beforeOutput = fixture.png("shape-flip-before", sentinel)
            val afterOutput = fixture.png("shape-flip-after", sentinel)
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openOrdinary(source, scrollToCommand = true)
                val opened = editor.awaitRegular { it.uri == source }
                selectShapes()
                tap("+ Rectangle")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document.creative.shapes.size == 1 }
                openShapeActions()
                shapeAction("change-kind")
                compose.onNodeWithTag("regular-shape-kind-ARROW").performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                color("Red")
                openPreciseShape()
                setShapePlacement("x", "25")
                setShapePlacement("y", "37.5")
                setShapePlacement("width", "28")
                setShapePlacement("height", "20")
                setShapePlacement("rotation", "45")
                applyShapePlacement()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document.creative.shapes == listOf(arrow) }

                tap("+ Ellipse")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document.creative.shapes.size == 2 }
                color("Blue")
                fillShape()
                val before = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.creative.shapes == listOf(arrow, sibling)
                }
                editor.sendOrdinaryPng(beforeOutput) { assertArrayEquals(sentinel, fixture.read(beforeOutput)) }
                editor.waitText("Saved 384 × 288", substring = true)
                assertInPlaceArrowFlipPixels(fixture.read(beforeOutput), redX = 127, clearX = 64)

                val siblingChip = compose.onNodeWithText("Ellipse 2", substring = false)
                compose.onNodeWithTag("regular-shape-layers").performScrollToNode(hasText("Ellipse 2", substring = false))
                val selectSibling = requireNotNull(siblingChip.assertIsDisplayed().assertIsSelected().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                val ellipseBaseline = editor.awaitRegular { hasShapeSelection(it, opened.ownerId, 1) }
                assertExactState("Settled Ellipse", before.copy(viewport = ellipseBaseline.viewport), ellipseBaseline)

                selectShape("Arrow 1")
                val arrowSelected = editor.awaitRegular { hasShapeSelection(it, opened.ownerId, 0) }
                val arrowViewport = requireNotNull(ellipseBaseline.viewport).copy(selectedObjectIndex = 0)
                assertExactState("Settled Arrow", ellipseBaseline.copy(viewport = arrowViewport), arrowSelected)

                openShapeActions()
                val held = requireNotNull(compose.onNodeWithTag(flipTag).performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                compose.runOnIdle {
                    assertTrue(selectSibling())
                    assertTrue(held())
                }
                siblingChip.assertIsDisplayed().assertIsSelected()
                val afterHeld = editor.awaitRegular { hasShapeSelection(it, opened.ownerId, 1) }
                assertExactState("Held Arrow action after selecting Ellipse", ellipseBaseline, afterHeld)

                selectShape("Arrow 1")
                openShapeActions()
                compose.onNodeWithTag(flipTag).performScrollTo()
                shapeAction("flip-horizontal")
                val expected = before.document.copy(creative = before.document.creative.copy(
                    shapes = listOf(flippedArrow, sibling)
                ))
                val flipped = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == expected }
                assertEquals(before.history.undo + before.document, flipped.history.undo)
                assertTrue(flipped.history.redo.isEmpty())
                assertEquals(source, flipped.uri)
                editor.undo()
                val undone = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == before.document }
                assertEquals(before.history.undo, undone.history.undo)
                assertEquals(listOf(expected), undone.history.redo)
                editor.redo()
                val redone = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == expected }
                assertEquals(flipped.history, redone.history)

                editor.saveProject(name, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(expected, named.content.document)
                assertEquals(source, named.content.image)
                editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == expected }
            }, afterRecreate = { editor ->
                val cold = editor.awaitRegular {
                    it.savedRef?.name == name && it.document.creative.shapes == listOf(flippedArrow, sibling)
                }
                val saved = requireNotNull(cold.savedRef)
                editor.openProject(saved.name, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != cold.ownerId && it.savedRef == saved && it.uri == source && it.document == cold.document
                }
                assertEquals(listOf(flippedArrow, sibling), reopened.document.creative.shapes)
                editor.sendOrdinaryPng(afterOutput) { assertArrayEquals(sentinel, fixture.read(afterOutput)) }
                editor.waitText("Saved 384 × 288", substring = true)
                assertInPlaceArrowFlipPixels(fixture.read(afterOutput), redX = 64, clearX = 127)
            })
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun precisePlacementStaysWithTheSelectedCollageTileAcrossDoneAndNamedOpen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidSource()
        val name = "Tile shape placement"
        val shape = ShapeOverlay(kind = ShapeKind.RECTANGLE, color = Red, filled = true)
        val placed = shape.copy(x = .71f, rotation = -90f)
        val mirror = placed.copy(x = .29000002f, rotation = 90f)
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("tile-shape-placement-source", original)
            val hash = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it.toInt() and 255) }
            val source = ProMaskSourceRef(hash, original.size.toLong(), ProPixelSize(96, 72))
            val edits = EditDocument(creative = CreativeDocument(shapes = listOf(shape)))
            val first = CollagePhoto(uri.toString(), edits, sourceIdentity = source)
            val second = CollagePhoto(uri.toString(), edits, sourceIdentity = source)
            val before = CollageDocument(listOf(first, second), CollageLayout(
                template = CollageTemplate.SIDE_BY_SIDE, margin = 0f, gap = 0f, cornerRadius = 0f
            ))
            val changed = second.copy(edits = edits.copy(creative = edits.creative.copy(shapes = listOf(placed))))
            val after = before.copy(photos = listOf(first, changed))
            lateinit var mirrored: CollageDocument
            assertTrue(CollageStore.save(fixture.storage, name, before))
            mountCollage(fixture) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == before }
                editSecondTile()
                selectShapes()
                selectShape("Rectangle 1")
                openPreciseShape()
                setShapePlacement("x", "71")
                setShapePlacement("rotation", "-90")
                applyShapePlacement()
                dragQuarterTurnedShapeCorner(placed, canceled = true)
                assertEquals(before, observed.get())
                tap("Done")
                compose.waitUntil(15_000) { observed.get() == after }
                assertEquals(first, observed.get().photos.first())

                editSecondTile()
                selectShapes()
                selectShape("Rectangle 1")
                dragQuarterTurnedShapeCorner(placed, canceled = false)
                openShapeActions()
                compose.onNodeWithTag("regular-shape-action-mirror-placement").performScrollTo()
                shapeAction("mirror-placement")
                assertEquals(after, observed.get())
                tap("Done")
                compose.waitUntil(15_000) {
                    observed.get().photos[1].edits.creative.shapes.single().rotation == mirror.rotation
                }
                mirrored = observed.get()
                val resized = mirrored.photos[1].edits.creative.shapes.single()
                assertEquals(.54f, resized.width, .001f)
                assertEquals(.37f, resized.height, .001f)
                val transformed = mirror.copy(width = resized.width, height = resized.height)
                val updatedTile = changed.copy(edits = edits.copy(creative = edits.creative.copy(shapes = listOf(transformed))))
                assertEquals(before.copy(photos = listOf(first, updatedTile)), mirrored)

                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == after }
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == mirrored }
                chooseCollageCommand("Save project")
                dialogAction("Save")
                compose.waitUntil(15_000) { CollageStore.loadNamed(fixture.storage, name)?.content == mirrored }
            }
            mountCollage(fixture) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == mirrored }
                assertEquals(first, observed.get().photos.first())
                assertEquals(source, observed.get().photos[1].sourceIdentity)
                val sourceBytes = fixture.read(uri)
                assertArrayEquals(original, sourceBytes)
                assertQuarterTurnedTilePixels(observed.get(), sourceBytes)
            }
        }
    }

    private fun dragQuarterTurnedShapeCorner(shape: ShapeOverlay, canceled: Boolean) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("editable-object").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("editable-object").assertIsDisplayed().performTouchInput {
            val photoWidth = minOf(width.toFloat(), height * 96f / 72f)
            val photoHeight = photoWidth * 72f / 96f
            // At -90°, the lower-right local corner is above and right of the shape center.
            val start = center + Offset(
                (shape.x - .5f) * photoWidth + shape.height * photoHeight / 2f,
                (shape.y - .5f) * photoHeight - shape.width * photoWidth / 2f
            )
            down(start)
            moveTo(start + Offset(.06f * photoHeight, -.08f * photoWidth))
            if (canceled) cancel() else up()
        }
    }

    private fun assertQuarterTurnedTilePixels(collage: CollageDocument, source: ByteArray) {
        // The two 96 × 72 cells keep the original pixel scale and share the same source bytes.
        val rendered = CollageRaster.renderWithLoader(collage, 192, 72, preview = false) { _, _, _ ->
            requireNotNull(BitmapFactory.decodeByteArray(source, 0, source.size))
        }
        val encoded = try {
            ByteArrayOutputStream().use { bytes ->
                assertTrue(ImageExportWriter.write(rendered, ExportSettings(format = ImageExportFormat.PNG), bytes))
                bytes.toByteArray()
            }
        } finally {
            rendered.recycle()
        }
        val options = BitmapFactory.Options()
        val png = requireNotNull(BitmapFactory.decodeByteArray(encoded, 0, encoded.size, options))
        try {
            assertEquals("image/png", options.outMimeType)
            assertEquals(192, png.width)
            assertEquals(72, png.height)
            assertEquals(Red, png.getPixel(112, 36))
            assertEquals(Red, png.getPixel(124, 13))
            assertEquals(Base, png.getPixel(109, 36))
            assertEquals(Base, png.getPixel(124, 8))
            assertEquals(Base, png.getPixel(16, 36))
            assertEquals(Red, png.getPixel(48, 36))
        } finally {
            png.recycle()
        }
    }

    private fun mirrorUpDown() {
        openShapeActions()
        compose.onNodeWithTag("regular-shape-action-mirror-placement-vertical").performScrollTo()
        shapeAction("mirror-placement-vertical")
    }

    private fun openPreciseShape() {
        openShapeActions()
        shapeAction("precise")
        compose.onNodeWithText("Precise shape placement").assertIsDisplayed()
    }

    private fun shapePlacementAction(action: String) = compose.onNodeWithTag("regular-shape-placement-" + action)

    private fun setShapePlacement(field: String, value: String) {
        val input = shapePlacementAction(field).performScrollTo().assertIsDisplayed().assertIsEnabled()
        input.performTextReplacement(value)
        if (field == "rotation") input.performImeAction()
    }

    private fun applyShapePlacement() = shapePlacementAction("apply").assertIsDisplayed().assertIsEnabled()
        .performTouchInput { click(center) }

    private fun selectShapes() {
        // A durable source record can be observed before the editor installs and draws its toolbar.
        val tools = compose.onAllNodesWithTag("photo-tools", useUnmergedTree = true)
        val processing = compose.onAllNodes(hasText("Processing…", substring = false))
        val initiallyMounted = tools.fetchSemanticsNodes().size == 1
        compose.waitUntil(15_000) {
            tools.fetchSemanticsNodes().size == 1 && processing.fetchSemanticsNodes().isEmpty()
        }
        Log.i("GzShapeDockReadiness", "Shapes toolbar ready. Initially mounted=$initiallyMounted")
        compose.onNodeWithTag("photo-tools", useUnmergedTree = true)
            .performScrollToNode(hasText("Shapes", substring = false))
        tap("Shapes")
    }

    private fun color(label: String) {
        compose.onNodeWithTag("regular-shape-colors").performScrollToNode(hasText(label, substring = false))
        val selector = hasText(label, substring = false) and hasAnyAncestor(hasTestTag("regular-shape-colors"))
        compose.onNode(selector).assertIsDisplayed().performTouchInput { click(center) }
    }

    private fun selectShape(label: String) {
        compose.onNodeWithTag("regular-shape-layers").performScrollToNode(hasText(label, substring = false))
        tap(label)
    }

    private fun fillShape() {
        compose.onNodeWithTag("regular-shape-layers").performScrollToNode(hasText("Fill", substring = false))
        tap("Fill")
    }

    private fun openShapeActions() {
        compose.onNodeWithTag("regular-shape-actions").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun openAndDismissFocusedShapeMenuWithBack(assertMenu: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var editorDecor: View? = null
        var editorFocusedBeforeTap = false
        var popupId: Int? = null
        var lastWindows = ""
        try {
            // Keep the same total budget for dialog retirement and popup focus. The host can
            // accept the real Shape tap while Android is still restoring its keyboard focus.
            compose.waitUntil(timeoutMillis = 8_000) {
                val waitingForEditor = editorDecor == null
                val namedDialogRetired = !waitingForEditor || compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
                compose.runOnIdle {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<MainActivity>().singleOrNull()
                    val decor = activity?.window?.decorView
                    val windows = WindowInspector.getGlobalWindowViews()
                    lastWindows = "editor=${activity?.let { System.identityHashCode(it) }} " + windows.joinToString { view ->
                        "${view.javaClass.simpleName}:attached=${view.isAttachedToWindow},focused=${view.hasWindowFocus()}"
                    }
                    if (waitingForEditor) {
                        editorDecor = decor?.takeIf { namedDialogRetired && it.isAttachedToWindow }
                        editorFocusedBeforeTap = editorDecor?.hasWindowFocus() == true
                    } else if (decor === editorDecor && decor != null) {
                        popupId = windows.singleOrNull { view ->
                            // The subwindow's application token belongs to the exact reopened editor.
                            view.javaClass.name == "androidx.compose.ui.window.PopupLayout" &&
                                view.isAttachedToWindow && view.hasWindowFocus() &&
                                view.applicationWindowToken == decor.windowToken
                        }?.let { System.identityHashCode(it) }
                    }
                }
                if (waitingForEditor && editorDecor != null) {
                    val editorWindowId = System.identityHashCode(editorDecor)
                    Log.i("GzExactShapeBack", "Reopened editor window=$editorWindowId attached. Focus before Shape tap=$editorFocusedBeforeTap.")
                    openShapeActions()
                    Log.i("GzExactShapeBack", "Shape tap sent to editor window=$editorWindowId. Awaiting popup focus.")
                    assertMenu()
                }
                popupId != null
            }
        } catch (timeout: ComposeTimeoutException) {
            val phase = if (editorDecor == null) "reopened editor attachment and dialog retirement" else "Shape popup focus"
            val systemFocus = listOf("dumpsys -t 2 window displays", "dumpsys -t 2 input").joinToString(" | ") { command ->
                val matches = runCatching {
                    val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
                    ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { reader ->
                        reader.lineSequence().map { it.trim() }.filter { line ->
                            line.startsWith("mCurrentFocus") || line.startsWith("mFocusedApp") ||
                                line.contains("FocusedWindow") || line.contains("FocusedApplication") ||
                                (line.startsWith("displayId=") && line.contains("name="))
                        }.take(12).joinToString()
                    }
                }.getOrElse { it.javaClass.simpleName }
                "$command => $matches"
            }
            Log.e("GzExactShapeBack", "Timed out awaiting $phase. App roots: $lastWindows. System focus: $systemFocus")
            throw timeout
        }
        Log.i("GzExactShapeBack", "Focused Shape actions window=$popupId. Sending hardware Back.")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(timeoutMillis = 8_000) {
            compose.onAllNodesWithTag("regular-shape-action-backward").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("regular-shape-action-backward").assertDoesNotExist()
        Log.i("GzExactShapeBack", "Shape actions closed after hardware Back in window=$popupId.")
    }

    private fun shapeAction(tag: String) = compose.onNodeWithTag("regular-shape-action-" + tag)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

    private fun tap(label: String) = compose.onNodeWithText(label, substring = false)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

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
        val sections = hasTestTag("collage-sections")
        val photos = hasText("Photos", substring = false)
        compose.onNode(sections).performScrollToNode(photos)
        compose.onNode(photos and hasAnyAncestor(sections)).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

        val tile = compose.onNodeWithText("Photo 2", substring = false)
        tile.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        tile.assertIsSelected()

        val tileActions = hasTestTag("collage-tile-actions")
        val edit = hasText("Edit selected", substring = false)
        compose.onNode(tileActions).performScrollToNode(edit)
        compose.onNode(edit and hasAnyAncestor(tileActions)).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty() }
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

    private fun solidSource(width: Int = 96, height: Int = 72): ByteArray =
        ByteArrayOutputStream().also { destination ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Base)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, destination))
            } finally {
                bitmap.recycle()
            }
        }.toByteArray()

    private fun assertInPlaceArrowFlipPixels(bytes: ByteArray, redX: Int, clearX: Int) {
        val output = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(384, output.width)
            assertEquals(288, output.height)
            // The two centers are reflections about x=96. The red sample is 0.12 px
            // from the upper barb. The other is over 30 px from the reflected arrow.
            assertEquals(Red, output.getPixel(redX, 119))
            assertEquals(Base, output.getPixel(clearX, 119))
            val shaftX = if (redX > 96) 96 else 95
            assertEquals(Red, output.getPixel(shaftX, 108))
            assertEquals(Blue, output.getPixel(192, 144))
            assertEquals(Base, output.getPixel(5, 5))
        } finally {
            output.recycle()
        }
    }

    private fun assertMirroredArrow(bytes: ByteArray, headX: Int, clearX: Int) {
        val output = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(384, output.width)
            assertEquals(288, output.height)
            // The upper arrow arm passes within 0.31 px of this center and over 14 px away from the shaft.
            assertEquals(Red, output.getPixel(headX, 96))
            assertEquals(Base, output.getPixel(clearX, 96))
            assertEquals(Blue, output.getPixel(192, 144))
            assertEquals(Base, output.getPixel(5, 5))
        } finally {
            output.recycle()
        }
    }

    private fun assertUpDownPixels(bytes: ByteArray) {
        val output = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(384, output.width)
            assertEquals(288, output.height)
            assertEquals(Red, output.getPixel(243, 191)) // The prior arrowhead row reflected across the photo center.
            assertEquals(Base, output.getPixel(243, 96))
            assertEquals(Blue, output.getPixel(230, 157)) // Wide end of the reflected triangle, outside an upright one.
            assertEquals(Base, output.getPixel(230, 127))
            assertEquals(Base, output.getPixel(5, 5))
        } finally { output.recycle() }
    }

    private fun assertPixels(bytes: ByteArray, center: Int, cloneCorner: Int) {
        val output = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(96, output.width)
            assertEquals(72, output.height)
            assertEquals(center, output.getPixel(48, 36))
            // Inside the clone's rectangle and outside its ellipse and the two original shapes.
            assertEquals(cloneCorner, output.getPixel(67, 45))
            assertEquals(Base, output.getPixel(5, 5))
        } finally {
            output.recycle()
        }
    }

    private companion object {
        val Base = Color.rgb(19, 31, 73)
        val Red = 0xFFFF4F5A.toInt()
        val Blue = 0xFF56A6FF.toInt()
    }
}

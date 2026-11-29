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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import androidx.compose.ui.test.performScrollToNode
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
        RegularDngWorkspace(context).use { workspace ->
            val source = workspace.png("shape-actions-original", original)
            val redOutput = workspace.png("shape-actions-front", sentinel)
            val blueOutput = workspace.png("shape-actions-back", sentinel)
            workspace.withEditor(compose) { editor ->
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
                assertPixels(workspace.read(blueOutput), Blue)
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == front.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == back.document }
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == front.document }
                editor.saveProject(projectName)
                val named = requireNotNull(ProjectStore.loadNamed(workspace.storage, projectName))
                assertEquals(projectName, named.project.name)
                assertEquals(front.document, named.content.document)
                editor.awaitRegular { it.ownerId == entry.ownerId && it.savedRef == named.project &&
                    it.clean == front.document }
            }

            workspace.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.savedRef != null && it.document.creative.shapes == redInFront }
                editor.openProject(projectName)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == cold.savedRef &&
                    it.document == cold.document && it.uri == source }
                assertEquals(redInFront, reopened.document.creative.shapes)
                selectShapes()
                selectShape("Rectangle 3")
                openShapeActions()
                compose.onNodeWithTag("regular-shape-action-forward").assertIsDisplayed().assertIsNotEnabled()
                compose.onNodeWithTag("regular-shape-action-backward").assertIsDisplayed().assertIsEnabled()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.onNodeWithTag("regular-shape-action-backward").assertDoesNotExist()
                editor.sendOrdinaryPng(redOutput) { assertArrayEquals(sentinel, workspace.read(redOutput)) }
                editor.waitText("Saved 96 × 72", substring = true)
                assertPixels(workspace.read(redOutput), Red)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            assertArrayEquals(original, workspace.read(source))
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

    private fun selectShapes() {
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
        compose.onNodeWithTag("collage-sections").performScrollToNode(hasText("Photos", substring = false))
        tap("Photos")
        tap("Photo 2")
        compose.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Edit selected", substring = false))
        tap("Edit selected")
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

    private fun solidSource(): ByteArray = ByteArrayOutputStream().also { destination ->
        val bitmap = Bitmap.createBitmap(96, 72, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Base)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, destination))
        } finally {
            bitmap.recycle()
        }
    }.toByteArray()

    private fun assertPixels(bytes: ByteArray, center: Int) {
        val output = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(96, output.width)
            assertEquals(72, output.height)
            assertEquals(center, output.getPixel(48, 36))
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

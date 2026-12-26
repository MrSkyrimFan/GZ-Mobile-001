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
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLiquifyMode
import com.greenezone.gzphotoeditor.editor.ProLiquifyRaster
import com.greenezone.gzphotoeditor.editor.ProLiquifyRegion
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProCanvasFrame
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProLiquifyGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String, val ownedPngDir: File?) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var pickedPhotos = 0
        var outputPickers = 0
        var photoAreaTap: PhotoAreaTap? = null
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
        val record get() = requireNotNull(layer.liquify)
    }

    @Test fun actualPushMovesPhotoPixelsWithOneUndoAndReopensTheNativeWarp() = withWork { work, owned ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val before = snapshot(work)
        assertEquals(Color.BLUE, canvasPixel(.58f, .5f))

        rule.openProTool("Subject")
        tag("pro-liquify-open")
        waitText("Drag on the photo to push pixels. Each completed drag adds an Undo step.")
        drawStroke(.42f, .50f, .68f, .50f)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify != null }
        waitText("1 Liquify stroke")
        val edited = snapshot(work)
        val stroke = edited.record.strokes.single()
        assertTrue(stroke.points.size > 2)
        assertEquals(before.layer.layerId, edited.record.layerId)
        assertEquals(before.layer.nativePlacementId, edited.record.placementId)
        assertEquals(before.layer.sourceSize, edited.record.source.size)
        assertEquals(before.layer.copy(liquify = edited.record), edited.layer)
        assertEquals(before.session.history.undo.size + 1, edited.session.history.undo.size)
        assertEquals(before.document, edited.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, edited.session.contentRevision)
        assertEquals(before.session.sourceRevision, edited.session.sourceRevision)

        rule.waitUntil(15_000) { canvasPixel(.58f, .5f) == Color.RED }
        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.RED, pixels[32 * EDGE + 37])
        assertEquals(Color.BLUE, pixels[6 * EDGE + 37])
        assertEquals(Color.BLUE, pixels[32 * EDGE + 57])
        assertEquals(Color.RED, pixels[32 * EDGE + 4])
        assertArrayEquals(originalBytes, bytes(work.photo))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == before.document && canvasPixel(.58f, .5f) == Color.BLUE }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == edited.document && canvasPixel(.58f, .5f) == Color.RED }
        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(edited.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(25, wire.getInt("version"))
        val warp = wire.getJSONArray("layers").getJSONObject(0).getJSONObject("liquify")
        assertEquals(stroke.id, warp.getJSONArray("strokes").getJSONObject(0).getString("id"))
        warp.put("placement", "wrong-placement")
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
        assertEquals(stroke.id, snapshot(work).record.strokes.single().id)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        rule.openProTool("Subject")
        tag("pro-liquify-open")
        waitText("1 Liquify stroke")
        waitText("Drag on the photo to push pixels. Each completed drag adds an Undo step.")
        tag("pro-liquify-clear")
        rule.waitUntil(15_000) { work.document.value == before.document && canvasPixel(.58f, .5f) == Color.BLUE }
        assertArrayEquals(originalBytes, bytes(work.photo))
    }

    @Test fun actualPullMovesTheSameSourceInTheOppositeDirectionAndReopensExactly() = withWork { work, owned ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val before = snapshot(work)
        assertEquals(Color.RED, canvasPixel(.46f, .5f))
        assertEquals(Color.BLUE, canvasPixel(.58f, .5f))
        fun awaitOriginalBinding() {
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-liquify-mode-push") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
        }
        rule.openProTool("Subject")
        tag("pro-liquify-open")
        awaitOriginalBinding()
        drawStroke(.42f, .5f, .68f, .5f)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify != null }
        rule.waitUntil(15_000) { canvasPixel(.58f, .5f) == Color.RED }
        val pushed = snapshot(work)
        assertEquals(ProLiquifyMode.PUSH, pushed.record.strokes.single().mode)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == before.document && canvasPixel(.58f, .5f) == Color.BLUE }

        val restored = snapshot(work)
        tag("pro-liquify-open")
        awaitOriginalBinding()
        tag("pro-liquify-mode-pull")
        waitText("Drag to pull nearby pixels opposite your movement. Each completed stroke can be undone.")
        dab(.5f, .5f)
        canvas.performTouchInput {
            val span = minOf(width, height) * .12f
            down(0, center - Offset(span, 0f))
            updatePointerTo(0, center + Offset(span, 0f))
            move()
            down(1, center + Offset(0f, span))
            up(1)
            up(0)
        }
        assertEquals(restored.document, snapshot(work).document)
        assertEquals(restored.session.history, snapshot(work).session.history)

        drawStroke(.42f, .5f, .68f, .5f)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify?.strokes?.singleOrNull()?.mode == ProLiquifyMode.PULL }
        rule.waitUntil(15_000) { canvasPixel(.46f, .5f) == Color.BLUE }
        val pulled = snapshot(work)
        val originalPush = pushed.record.strokes.single()
        val stroke = pulled.record.strokes.single()
        assertEquals(originalPush.radius, stroke.radius)
        assertEquals(originalPush.strength, stroke.strength)
        assertEquals(originalPush.points.first().x, stroke.points.first().x, .02f)
        assertEquals(originalPush.points.last().x, stroke.points.last().x, .02f)
        assertEquals(before.layer.layerId, pulled.record.layerId)
        assertEquals(before.layer.nativePlacementId, pulled.record.placementId)
        val sha = MessageDigest.getInstance("SHA-256").digest(originalBytes).joinToString("") { "%02x".format(it) }
        assertEquals(sha, pulled.record.source.sha256)
        assertEquals(originalBytes.size.toLong(), pulled.record.source.bytes)
        assertEquals(restored.session.history.undo.size + 1, pulled.session.history.undo.size)
        assertEquals(restored.document, pulled.session.history.undo.last().document)
        assertEquals(restored.session.sourceRevision, pulled.session.sourceRevision)

        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.BLUE, pixels[32 * EDGE + 29])
        assertEquals(Color.RED, pixels[5 * EDGE + 29])
        assertEquals(Color.RED, pixels[32 * EDGE + 4])
        assertEquals(Color.BLUE, pixels[32 * EDGE + 57])
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == restored.document && canvasPixel(.46f, .5f) == Color.RED }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == pulled.document && canvasPixel(.46f, .5f) == Color.BLUE }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(pulled.document, saved.content.document)
        assertEquals(42, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == pulled.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertEquals(stroke, snapshot(work).record.strokes.single())
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(originalBytes, bytes(work.photo))
    }

    @Test fun removingOneNamedLiquifyStrokeKeepsIndependentPixelsAndSourceCustody() = withWork { work, owned ->
        fun openVerifiedLiquify() {
            rule.openProTool("Subject")
            tag("pro-liquify-open")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-liquify-mode-push") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
        }

        val original = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        openVerifiedLiquify()
        drawStroke(.42f, .24f, .68f, .24f)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify?.strokes?.size == 1 }
        tag("pro-liquify-mode-pull")
        drawStroke(.42f, .76f, .68f, .76f)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify?.strokes?.size == 2 }
        val authored = snapshot(work)
        val (top, bottom) = authored.record.strokes
        assertEquals(ProLiquifyMode.PUSH, top.mode)
        assertEquals(ProLiquifyMode.PULL, bottom.mode)
        val originalPng = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.RED, originalPng[15 * EDGE + 37])
        assertEquals(Color.BLUE, originalPng[49 * EDGE + 29])

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(authored.document, saved.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == authored.document && work.session.value.saveTarget.savedRef == saved.project
        }
        val reopened = snapshot(work)
        openVerifiedLiquify()
        tag("pro-liquify-edit-strokes")
        tag("pro-liquify-stroke-${top.id}")
        waitText("Remove stroke 1 · Push?")
        tag("pro-liquify-keep-stroke")
        assertEquals(reopened.document, snapshot(work).document)
        assertEquals(reopened.session.history, snapshot(work).session.history)
        tag("pro-liquify-stroke-${top.id}")

        try {
            val changedProvider = original.copyOf().also { it[it.lastIndex] = 0 }
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(changedProvider) }
            tag("pro-liquify-remove-stroke")
            waitText("Could not verify the original photo. The stroke was kept.")
            assertEquals(reopened.document, snapshot(work).document)
            assertEquals(reopened.session.history, snapshot(work).session.history)
            assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        } finally {
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(original) }
        }
        tag("pro-liquify-remove-stroke")
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify?.strokes == listOf(bottom) }
        val revised = snapshot(work)
        assertEquals(listOf(bottom), revised.record.strokes)
        assertEquals(reopened.record.source, revised.record.source)
        assertEquals(reopened.record.layerId, revised.record.layerId)
        assertEquals(reopened.record.placementId, revised.record.placementId)
        assertEquals(reopened.session.history.undo.size + 1, revised.session.history.undo.size)
        assertEquals(reopened.document, revised.session.history.undo.last().document)
        assertEquals(reopened.session.sourceRevision, revised.session.sourceRevision)
        assertEquals(saved, ProStore.loadNamed(work.context, work.name))

        val result = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.BLUE, result[15 * EDGE + 37])
        assertEquals(Color.BLUE, result[49 * EDGE + 29])
        for (y in 0 until EDGE / 2) for (x in 0 until EDGE) {
            assertEquals("Restored original top pixel ($x, $y)", if (x < EDGE / 2) Color.RED else Color.BLUE,
                result[y * EDGE + x])
        }
        assertArrayEquals(originalPng.copyOfRange(EDGE * EDGE / 2, EDGE * EDGE),
            result.copyOfRange(EDGE * EDGE / 2, EDGE * EDGE))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == reopened.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == revised.document }
        option("Save project")
        rule.waitUntil(15_000) { ProStore.loadNamed(work.context, work.name)?.content?.document == revised.document }
        assertEquals(listOf(bottom), ProStore.loadNamed(work.context, work.name)?.content?.document?.layers
            ?.single()?.liquify?.strokes)
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun earlierNamedPushStrengthCanChangeWithoutDisturbingTheLaterPull() = withWork { work, owned ->
        fun openVerifiedLiquify() {
            rule.openProTool("Subject")
            tag("pro-liquify-open")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-liquify-mode-push") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
        }

        fun awaitStrengthPreview() = rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag("pro-liquify-strength-apply") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }

        val original = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        openVerifiedLiquify()
        drawStroke(.42f, .24f, .68f, .24f)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify?.strokes?.size == 1 }
        tag("pro-liquify-mode-pull")
        drawStroke(.42f, .76f, .68f, .76f)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify?.strokes?.size == 2 }
        val full = snapshot(work)
        val (top, bottom) = full.record.strokes
        assertEquals(ProLiquifyMode.PUSH, top.mode)
        assertEquals(100, top.strength)
        assertEquals(ProLiquifyMode.PULL, bottom.mode)
        val fullPixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.RED, fullPixels[15 * EDGE + 37])
        assertEquals(Color.BLUE, fullPixels[49 * EDGE + 29])

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(full.document, saved.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == full.document && work.session.value.saveTarget.savedRef == saved.project
        }
        val reopened = snapshot(work)
        openVerifiedLiquify()
        tag("pro-liquify-edit-strokes")

        fun setEarlierStrength() {
            tag("pro-liquify-stroke-${top.id}")
            tag("pro-liquify-edit-strength")
            rule.onNodeWithTag("pro-liquify-stroke-strength").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(35f)) }
            awaitStrengthPreview()
        }

        setEarlierStrength()
        tag("pro-liquify-strength-before")
        rule.onNodeWithTag("pro-liquify-strength-before").assertIsSelected()
        rule.onNodeWithTag("pro-liquify-strength-apply").assertIsNotEnabled()
        tag("pro-liquify-strength-after")
        rule.onNodeWithTag("pro-liquify-strength-after").assertIsSelected()
        awaitStrengthPreview()
        assertEquals(reopened.document, snapshot(work).document)
        assertEquals(reopened.session.history, snapshot(work).session.history)
        tag("pro-liquify-strength-cancel")
        assertEquals(reopened.document, snapshot(work).document)
        assertEquals(reopened.session.history, snapshot(work).session.history)

        setEarlierStrength()
        try {
            val changed = original.copyOf().also { it[it.lastIndex] = 0 }
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(changed) }
            tag("pro-liquify-strength-apply")
            waitText("Could not verify the original photo. The strength is unchanged.")
            assertEquals(reopened.document, snapshot(work).document)
            assertEquals(reopened.session.history, snapshot(work).session.history)
            assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        } finally {
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(original) }
        }

        awaitStrengthPreview()
        tag("pro-liquify-strength-apply")
        rule.waitUntil(15_000) {
            work.document.value.layers.single().liquify?.strokes?.firstOrNull()?.strength == 35
        }
        val revised = snapshot(work)
        val revisedTop = revised.record.strokes.first()
        assertEquals(top.id, revisedTop.id)
        assertEquals(top.mode, revisedTop.mode)
        assertEquals(top.radius, revisedTop.radius)
        assertEquals(top.points, revisedTop.points)
        assertEquals(top.region, revisedTop.region)
        assertEquals(bottom, revised.record.strokes.last())
        assertEquals(reopened.record.source, revised.record.source)
        assertEquals(reopened.record.material, revised.record.material)
        assertEquals(reopened.layer.copy(liquify = revised.record), revised.layer)
        assertEquals(reopened.session.history.undo.size + 1, revised.session.history.undo.size)
        assertEquals(reopened.document, revised.session.history.undo.last().document)
        assertEquals(reopened.session.sourceRevision, revised.session.sourceRevision)

        val revisedPixels = exportPng(work, owned, chooseFormat = true)
        fun redBoundary(image: IntArray) = (0 until EDGE).last { x -> Color.red(image[15 * EDGE + x]) >= 128 }
        // The neutral boundary is x=31. The weakened Push still moves it right, but less than 100%.
        assertTrue(redBoundary(revisedPixels) in 32 until redBoundary(fullPixels))
        assertEquals(Color.BLUE, revisedPixels[15 * EDGE + 37])
        assertArrayEquals(fullPixels.copyOfRange(EDGE * EDGE / 2, EDGE * EDGE),
            revisedPixels.copyOfRange(EDGE * EDGE / 2, EDGE * EDGE))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == reopened.document }
        assertEquals(reopened.session.history.undo.size, snapshot(work).session.history.undo.size)
        assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        assertEquals(revised.document, ProStore.decode(ProStore.encode(revised.document)))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun realRetexturePreviewsCancelsAndReopensWithAnEditablePaintedArea() =
        withWork(sourcePixel = { TEXTURE_SOURCE }) { work, owned ->
            val original = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val before = snapshot(work)
            assertEquals(TEXTURE_SOURCE, canvasPixel(.5f, .5f))
            rule.openProTool("Subject")
            tag("pro-liquify-open")
            waitText("Drag on the photo to push pixels. Each completed drag adds an Undo step.")
            openRetexture()
            dab(.5f, .5f)
            waitText("Texture preview ready.")
            rule.waitUntil(15_000) { canvasPixel(.5f, .5f) != TEXTURE_SOURCE }
            assertEquals(before.document, snapshot(work).document)
            tag("pro-retexture-compare")
            waitText("Showing the layer before these texture edits.")
            rule.waitUntil(15_000) { canvasPixel(.5f, .5f) == TEXTURE_SOURCE }
            tag("pro-retexture-compare")
            waitText("Texture preview ready.")
            tag("pro-retexture-cancel")
            rule.waitUntil(15_000) { canvasPixel(.5f, .5f) == TEXTURE_SOURCE }
            assertEquals(before.document, snapshot(work).document)
            assertEquals(before.session.history, snapshot(work).session.history)

            openRetexture()
            drawStroke(.3f, .5f, .7f, .5f)
            waitText("Texture preview ready.")
            tag("pro-retexture-erase")
            dab(.52f, .5f)
            waitText("Texture preview ready.")
            tag("pro-retexture-apply")
            waitText("Texture applied.")
            val edited = snapshot(work)
            val material = requireNotNull(edited.record.material)
            assertEquals(listOf(255, 0), material.coverage.strokes.map { it.target })
            assertEquals(12, material.period)
            assertEquals(45, material.relief)
            assertTrue(edited.record.strokes.isEmpty())
            assertEquals(before.layer.layerId, edited.record.layerId)
            assertEquals(before.layer.nativePlacementId, edited.record.placementId)
            assertEquals(before.layer.copy(liquify = edited.record), edited.layer)
            assertEquals(before.session.history.undo.size + 1, edited.session.history.undo.size)
            assertEquals(before.document, edited.session.history.undo.last().document)
            assertEquals(before.session.sourceRevision, edited.session.sourceRevision)
            assertEquals(before.session.contentRevision + 1, edited.session.contentRevision)

            val after = exportPng(work, owned, chooseFormat = true)
            // At (19,32) the weave lift is .25 * (.35 * .45). The original gray 96 lifts by 6.
            assertEquals(Color.rgb(102, 102, 102), after[32 * EDGE + 19])
            assertEquals(TEXTURE_SOURCE, after[32 * EDGE + 33])
            assertEquals(TEXTURE_SOURCE, after[2 * EDGE + 19])
            assertTrue(after.all { Color.alpha(it) == 255 })
            assertArrayEquals(original, bytes(work.photo))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == before.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == edited.document }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(edited.document, saved.content.document)
            val wire = ProStore.encode(saved.content.document)
            assertEquals(34, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertNull(ProStore.decode(wire.replaceFirst("\"version\":34", "\"version\":33")))
            val disowned = JSONObject(wire)
            disowned.getJSONArray("layers").getJSONObject(0).getJSONObject("liquify").put("placement", "wrong")
            assertNull(ProStore.decode(disowned.toString()))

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
            assertArrayEquals(after, exportPng(work, owned, chooseFormat = true))
            rule.openProTool("Subject")
            tag("pro-liquify-open")
            openRetexture()
            tag("pro-retexture-clear")
            waitText("Texture preview ready.")
            rule.waitUntil(15_000) { canvasPixel(.305f, .5f) == TEXTURE_SOURCE }
            tag("pro-retexture-cancel")
            assertEquals(material, snapshot(work).record.material)
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun realRetextureFillsChosenAreaAndReopensAnEditableEraseMask() = withWork(
        sourcePixel = { if (it % EDGE < EDGE / 2) TEXTURE_SOURCE else Color.rgb(160, 160, 160) },
        useOwnedPngs = true
    ) { work, owned ->
        val original = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val before = snapshot(work)
        rule.openProTool("Subject")
        tag("pro-liquify-open")
        waitText("Drag on the photo to push pixels. Each completed drag adds an Undo step.")
        tag("pro-liquify-area-open")
        waitText("Tap the first corner on the photo.")
        dab(.25f, .25f)
        waitText("Tap the opposite corner on the photo.")
        dab(.75f, .75f)
        waitText("Liquify will reshape inside the outlined area.")
        openRetexture()
        val fillArea = rule.onNodeWithTag("pro-retexture-fill-area").performScrollTo().assertIsEnabled()
        val capturedFill = requireNotNull(fillArea.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        canvas.performTouchInput {
            down(center)
            moveBy(Offset(minOf(width, height) * .12f, 0f))
        }
        fillArea.assertIsNotEnabled()
        rule.runOnIdle { capturedFill() }
        canvas.performTouchInput { cancel() }
        rule.onNodeWithTag("pro-retexture-compare").assertIsNotEnabled()
        tag("pro-retexture-fill-area")
        rule.onNodeWithTag("pro-retexture-scale").performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(8f)) }
        rule.onNodeWithTag("pro-retexture-relief").performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(70f)) }
        waitText("Texture preview ready.")
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)
        tag("pro-retexture-apply")
        waitText("Texture applied.")

        val filled = snapshot(work)
        val material = requireNotNull(filled.record.material)
        assertEquals(ProLiquifyRegion(16, 16, 48, 48), material.baseRegion)
        assertEquals(8, material.period)
        assertEquals(70, material.relief)
        assertTrue(material.coverage.strokes.isEmpty())
        assertTrue(filled.record.strokes.isEmpty())
        assertEquals(before.layer.layerId, filled.record.layerId)
        assertEquals(before.layer.nativePlacementId, filled.record.placementId)
        assertEquals(before.session.sourceRevision, filled.session.sourceRevision)
        assertEquals(before.session.history.undo.size + 1, filled.session.history.undo.size)
        assertEquals(before.document, filled.session.history.undo.last().document)

        val filledWire = ProStore.encode(filled.document)
        assertEquals(filledWire, ProStore.encode(requireNotNull(ProStore.decode(filledWire))))
        val emptyRegionEnvelope = JSONObject(ProStore.encode(before.document)).put("version", 74)
        assertNull(ProStore.decode(emptyRegionEnvelope.toString()))
        val filledPixels = exportPng(work, owned, chooseFormat = true)
        fun pixel(png: IntArray, x: Int, y: Int) = png[y * EDGE + x]
        fun gray(value: Int) = Color.rgb(value, value, value)
        // At x=19 and x=35 the wave mixture is .375, the relief gain is .245,
        // and the source tones are independently 96 and 160. At x=16 the mixture is -.75.
        assertEquals(gray(111), pixel(filledPixels, 19, 32))
        assertEquals(gray(169), pixel(filledPixels, 35, 32))
        assertEquals(gray(78), pixel(filledPixels, 16, 32))
        assertEquals(gray(96), pixel(filledPixels, 15, 32))
        assertEquals(gray(160), pixel(filledPixels, 48, 32))
        assertEquals(gray(96), pixel(filledPixels, 19, 15))
        assertEquals(gray(96), pixel(filledPixels, 19, 48))
        assertTrue(filledPixels.all { Color.alpha(it) == 255 })

        // Export returns to the open Liquify panel.
        openRetexture()
        tag("pro-retexture-erase")
        dab(19.5f / EDGE, 32.5f / EDGE)
        waitText("Texture preview ready.")
        tag("pro-retexture-apply")
        waitText("Texture applied.")

        val erased = snapshot(work)
        assertEquals(material.baseRegion, erased.record.material?.baseRegion)
        assertEquals(listOf(0), erased.record.material?.coverage?.strokes?.map { it.target })
        assertEquals(filled.record.source, erased.record.source)
        assertEquals(filled.document, erased.session.history.undo.last().document)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == filled.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == erased.document }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(erased.document, saved.content.document)
        val wire = ProStore.encode(saved.content.document)
        assertEquals(74, JSONObject(wire).getInt("version"))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 73).toString()))
        val outOfBounds = JSONObject(wire)
        outOfBounds.getJSONArray("layers").getJSONObject(0).getJSONObject("liquify").getJSONObject("material")
            .getJSONArray("region").put(2, EDGE + 1)
        assertNull(ProStore.decode(outOfBounds.toString()))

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
        val reopened = exportPng(work, owned, chooseFormat = true)
        assertEquals(TEXTURE_SOURCE, pixel(reopened, 19, 32))
        assertEquals(gray(169), pixel(reopened, 35, 32))
        assertEquals(pixel(filledPixels, 15, 32), pixel(reopened, 15, 32))
        assertEquals(pixel(filledPixels, 48, 32), pixel(reopened, 48, 32))
        assertTrue(reopened.all { Color.alpha(it) == 255 })

        rule.openProTool("Subject")
        tag("pro-liquify-open")
        openRetexture()
        tag("pro-retexture-clear")
        waitText("Texture preview ready.")
        tag("pro-retexture-cancel")
        assertEquals(erased.document, snapshot(work).document)
        openRetexture()
        tag("pro-retexture-clear")
        waitText("Texture preview ready.")
        tag("pro-retexture-apply")
        waitText("Texture applied.")
        assertEquals(before.document, snapshot(work).document)
        assertEquals(JSONObject(ProStore.encode(before.document)).getInt("version"),
            JSONObject(ProStore.encode(snapshot(work).document)).getInt("version"))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == erased.document }
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun actualChosenLiquifyAreaKeepsEarlierAndOutsidePixelsAndSurvivesNamedOpen() = withWork(
        sourcePixel = ::foldedSubjectPixel
    ) { work, owned ->
        val original = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        rule.openProTool("Subject")
        tag("pro-liquify-open")
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag("pro-liquify-mode-push") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }

        drawStroke(.42f, .16f, .68f, .16f)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify?.strokes?.size == 1 }
        val earlier = snapshot(work)
        assertNull(earlier.record.strokes.single().region)
        rule.waitUntil(15_000) { canvasPixel(.58f, .16f) == Color.RED }
        val earlierPixels = exportPng(work, owned, chooseFormat = true)

        tag("pro-liquify-area-open")
        waitText("Tap the first corner on the photo.")
        dab(12f / EDGE, 19f / EDGE)
        waitText("Tap the opposite corner on the photo.")
        dab(12f / EDGE, 19f / EDGE)
        waitText("Choose an opposite corner farther from the first.")
        tag("pro-liquify-area-cancel")
        assertEquals(earlier.document, snapshot(work).document)
        assertEquals(earlier.session.history, snapshot(work).session.history)

        tag("pro-liquify-area-open")
        dab(12f / EDGE, 19f / EDGE)
        waitText("Tap the opposite corner on the photo.")
        dab(49f / EDGE, 46f / EDGE)
        waitText("Liquify will reshape inside the outlined area.")
        assertEquals(earlier.session.history, snapshot(work).session.history)

        // An intentionally misplaced drag cannot create a history step.
        drawStroke(.42f, .16f, .68f, .16f)
        waitText("Start the brush inside the outlined Liquify area.")
        assertEquals(earlier.document, snapshot(work).document)
        assertEquals(earlier.session.history, snapshot(work).session.history)

        tag("pro-liquify-mode-freeze")
        rule.onNodeWithTag("pro-liquify-radius").performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.045f)) }
        drawStroke(30.5f / EDGE, 25.5f / EDGE, 43.5f / EDGE, 25.5f / EDGE)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify?.strokes?.size == 2 }
        val protected = snapshot(work)
        val freeze = protected.record.strokes.last()
        assertEquals(ProLiquifyMode.FREEZE, freeze.mode)
        assertEquals(earlier.document, protected.session.history.undo.last().document)
        assertEquals(earlier.session.history.undo.size + 1, protected.session.history.undo.size)
        tag("pro-liquify-protection-overlay")
        tag("pro-liquify-mode-push")
        rule.onNodeWithTag("pro-liquify-radius").performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.14f)) }

        fun pinch(from: Float, to: Float, expectedZoom: Float) {
            canvas.performTouchInput {
                val span = minOf(width, height) * .13f
                down(0, center - Offset(from * span, 0f))
                down(1, center + Offset(from * span, 0f))
                updatePointerTo(0, center - Offset(to * span, 0f))
                updatePointerTo(1, center + Offset(to * span, 0f))
                move()
                up(0)
                up(1)
            }
            rule.waitUntil(15_000) {
                val zoom = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey].zoom
                kotlin.math.abs(zoom - expectedZoom) < .02f
            }
        }
        fun pushAtCurrentZoom(commit: Boolean) {
            val viewport = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
            canvas.performTouchInput {
                val frame = ProCanvasFrame(width.toFloat(), height.toFloat(), EDGE, EDGE, viewport)
                val start = frame.screen(.42f * EDGE, .50f * EDGE)
                val finish = frame.screen(.68f * EDGE, .50f * EDGE)
                if (commit) {
                    swipe(start, finish, durationMillis = 350)
                } else {
                    down(start)
                    moveTo(start + (finish - start) * .6f, delayMillis = 150L)
                    cancel()
                }
            }
        }
        pinch(1f, 2f, expectedZoom = 2f)
        pushAtCurrentZoom(commit = false)
        assertEquals(protected.document, snapshot(work).document)
        assertEquals(protected.session.history, snapshot(work).session.history)
        pushAtCurrentZoom(commit = true)
        rule.waitUntil(15_000) { work.document.value.layers.single().liquify?.strokes?.size == 3 }
        pinch(2f, 1f, expectedZoom = 1f)
        val edited = snapshot(work)
        val stroke = edited.record.strokes.last()
        val area = requireNotNull(stroke.region)
        assertEquals(12, area.left)
        assertEquals(19, area.top)
        assertEquals(49, area.right)
        assertEquals(46, area.bottom)
        assertEquals(earlier.record.strokes.single(), edited.record.strokes.first())
        assertEquals(earlier.record.source, edited.record.source)
        assertEquals(earlier.layer.layerId, edited.layer.layerId)
        assertEquals(earlier.layer.nativePlacementId, edited.layer.nativePlacementId)
        assertEquals(freeze, edited.record.strokes[1])
        assertEquals(protected.session.history.undo.size + 1, edited.session.history.undo.size)
        assertEquals(protected.document, edited.session.history.undo.last().document)
        assertEquals(protected.session.contentRevision + 1, edited.session.contentRevision)

        val pixels = exportPng(work, owned, chooseFormat = false)
        assertEquals(Color.BLUE, earlierPixels[32 * EDGE + 37])
        assertEquals(Color.RED, pixels[32 * EDGE + 37])
        assertEquals(Color.RED, earlierPixels[10 * EDGE + 37])
        val grid = (24..26).flatMap { y -> (32..41).map { x -> y * EDGE + x } }
        val protectedLine = 25 * EDGE + 34
        assertEquals(Color.rgb(240, 230, 45), earlierPixels[protectedLine])
        grid.forEach { index -> assertEquals("Frozen grid pixel $index", earlierPixels[index], pixels[index]) }

        val originalBitmap = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
        try {
            val withoutFreeze = requireNotNull(edited.record.withoutStroke(edited.record.strokes[1]))
            val movingGrid = ProLiquifyRaster.render(originalBitmap, withoutFreeze)
            try {
                assertTrue("The reference grid must cross the actual deformation", grid.any { index ->
                    movingGrid.getPixel(index % EDGE, index / EDGE) != earlierPixels[index]
                })
            } finally {
                movingGrid.recycle()
            }
        } finally {
            originalBitmap.recycle()
        }
        for (index in pixels.indices) {
            val x = index % EDGE
            val y = index / EDGE
            if (x !in 12 until 49 || y !in 19 until 46) {
                assertEquals("Pixel outside chosen area at ${x},${y}", earlierPixels[index], pixels[index])
            }
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == protected.document && canvasPixel(.58f, .5f) == Color.BLUE }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == earlier.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == protected.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == edited.document && canvasPixel(.58f, .5f) == Color.RED }
        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(edited.document, saved.content.document)
        assertEquals(50, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == edited.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertEquals(stroke.id, snapshot(work).record.strokes.last().id)
        assertEquals(area, snapshot(work).record.strokes.last().region)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))

        waitForEditableCanvas()
        rule.openProTool("Subject")
        tag("pro-liquify-open")
        tag("pro-liquify-area-open")
        waitText("Tap the first corner on the photo.")
        dab(12f / EDGE, 19f / EDGE)
        waitText("Tap the opposite corner on the photo.")
        dab(49f / EDGE, 46f / EDGE)
        waitText("Liquify will reshape inside the outlined area.")
        val beforeTexture = snapshot(work)
        fun stageFoldMaterial() {
            openRetexture()
            tag("pro-retexture-fill-area")
            rule.onNodeWithTag("pro-retexture-scale").performScrollTo().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(9f)) }
            rule.onNodeWithTag("pro-retexture-relief").performScrollTo().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(70f)) }
            waitText("Texture preview ready.")
        }
        stageFoldMaterial()
        tag("pro-retexture-cancel")
        assertEquals(beforeTexture.document, snapshot(work).document)
        assertEquals(beforeTexture.session.history, snapshot(work).session.history)
        stageFoldMaterial()
        assertEquals(beforeTexture.document, snapshot(work).document)
        tag("pro-retexture-apply")
        waitText("Texture applied.")
        val textured = snapshot(work)
        val material = requireNotNull(textured.record.material)
        assertEquals(area, material.baseRegion)
        assertEquals(9, material.period)
        assertEquals(70, material.relief)
        assertEquals(edited.record.strokes, textured.record.strokes)
        assertEquals(edited.record.source, textured.record.source)
        assertEquals(edited.layer.copy(liquify = textured.record), textured.layer)
        assertEquals(beforeTexture.session.history.undo.size + 1, textured.session.history.undo.size)
        assertEquals(beforeTexture.document, textured.session.history.undo.last().document)
        assertEquals(beforeTexture.session.sourceRevision, textured.session.sourceRevision)

        val folded = exportPng(work, owned, chooseFormat = false)
        val foldedSample = 32 * EDGE + 37
        // The two wave values are -1/3 and 5/9, weighted 1/4 and 3/4.
        // The resulting +.08166 lift applies to the warped red at this location.
        assertEquals(Color.BLUE, earlierPixels[foldedSample])
        assertEquals(Color.RED, pixels[foldedSample])
        assertEquals(Color.rgb(255, 21, 21), folded[foldedSample])
        assertEquals(Color.rgb(220, 211, 41), folded[protectedLine])
        // At x=22 the 9 px weave mixes the two native tones with .21778 and .16333 lifts.
        val ridge = 39 * EDGE + 22
        val valley = 43 * EDGE + 22
        assertEquals(Color.rgb(164, 156, 147), pixels[ridge])
        assertEquals(Color.rgb(87, 79, 70), pixels[valley])
        assertEquals(Color.rgb(184, 178, 171), folded[ridge])
        assertEquals(Color.rgb(114, 108, 100), folded[valley])
        for (index in folded.indices) {
            assertEquals(Color.alpha(pixels[index]), Color.alpha(folded[index]))
            val x = index % EDGE
            val y = index / EDGE
            if (x !in 12 until 49 || y !in 19 until 46) {
                assertEquals("Texture changed a pixel outside the chosen area at $x,$y", pixels[index], folded[index])
            }
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == beforeTexture.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == textured.document }

        val fixedWire = ProStore.encode(textured.document)
        assertEquals(74, JSONObject(fixedWire).getInt("version"))
        assertEquals(textured.document, ProStore.decode(fixedWire))
        // Undo and Redo close the Liquify deck.
        tag("pro-liquify-open")
        openRetexture()
        tag("pro-retexture-follow-liquify")
        waitText("Texture preview ready.")
        assertEquals(textured.document, snapshot(work).document)
        tag("pro-retexture-apply")
        waitText("Texture applied.")
        val followed = snapshot(work)
        assertEquals(material.copy(followsWarp = true), followed.record.material)
        assertEquals(textured.record.strokes, followed.record.strokes)
        assertEquals(textured.record.source, followed.record.source)
        assertEquals(textured.document, followed.session.history.undo.last().document)
        val following = exportPng(work, owned, chooseFormat = false)
        assertEquals(folded[protectedLine], following[protectedLine])
        assertTrue("The phase must move with the mesh across the displaced subject",
            (28 until 37).any { y -> (32 until 44).any { x ->
                val index = y * EDGE + x
                pixels[index] != earlierPixels[index] && following[index] != folded[index]
            } })
        for (index in following.indices) {
            assertEquals(Color.alpha(pixels[index]), Color.alpha(following[index]))
            val x = index % EDGE
            val y = index / EDGE
            if (x !in 12 until 49 || y !in 19 until 46) {
                assertEquals("Following texture changed a pixel outside the chosen area at $x,$y",
                    pixels[index], following[index])
            }
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == textured.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == followed.document }

        option("Save project")
        waitText("Editable Pro project saved")
        val foldedNative = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(followed.document, foldedNative.content.document)
        val warpedWire = ProStore.encode(foldedNative.content.document)
        assertEquals(131, JSONObject(warpedWire).getInt("version"))
        assertNull(ProStore.decode(JSONObject(warpedWire).put("version", 74).toString()))
        assertEquals(warpedWire, ProStore.encode(requireNotNull(ProStore.decode(warpedWire))))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == followed.document && work.session.value.saveTarget.savedRef == foldedNative.project
        }
        assertArrayEquals(following, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(original, bytes(work.photo))
    }

    @Test fun photographedShoulderReshapeAndFollowingFabricSurviveNamedOpen() {
        val original = InstrumentationRegistry.getInstrumentation().context.assets
            .open("p16/met-marie-spartali-271520.jpg").use { it.readBytes() }
        val size = ProPixelSize(436, 624)
        val sha = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(55_812, original.size)
        assertEquals("092936d2b6fae4e0d5b5639b95a6699364fd189c0cbda4e2213fef0a6d7ff878", sha)
        val reference = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
        val sourcePixels = try {
            assertEquals(size.width, reference.width)
            assertEquals(size.height, reference.height)
            IntArray(size.width * size.height).also {
                reference.getPixels(it, 0, size.width, 0, 0, size.width, size.height)
            }
        } finally {
            reference.recycle()
        }
        val warpArea = ProLiquifyRegion(262, 282, 395, 475)
        val fabricArea = ProLiquifyRegion(278, 386, 388, 474)
        fun sourceTouch(start: Offset, end: Offset? = null) {
            val viewport = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
            canvas.performTouchInput {
                val frame = ProCanvasFrame(width.toFloat(), height.toFloat(), size.width, size.height, viewport)
                val from = frame.screen(start.x, start.y)
                if (end == null) click(from)
                else swipe(from, frame.screen(end.x, end.y), durationMillis = 350)
            }
        }
        fun verifyStrokeEndpoints(points: List<ProMaskPoint>, start: Offset, end: Offset) {
            assertTrue("Expected a moving brush stroke; recorded point count=" + points.size, points.size >= 2)
            for ((actual, target) in listOf(points.first() to start, points.last() to end)) {
                assertEquals("Recorded source stroke x", target.x, actual.x * size.width, 1f)
                assertEquals("Recorded source stroke y", target.y, actual.y * size.height, 1f)
            }
        }
        fun chooseArea(work: Work, host: PhotoAreaHost, before: Snapshot, area: ProLiquifyRegion) {
            openPhotographicControl(work, host, before, PhotographControl.AREA, "Liquify area top=" + area.top)
            sourceTouch(Offset(area.left.toFloat(), area.top.toFloat()))
            waitPhotographText("Tap the opposite corner on the photo.")
            sourceTouch(Offset(area.right.toFloat(), area.bottom.toFloat()))
            waitPhotographText("Liquify will reshape inside the outlined area.")
        }
        fun progress(id: String, value: Float) {
            rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }

        withWork(sourceJpeg = original) { work, owned ->
            option("New Photo")
            awaitPhotograph("Mounted photograph source") {
                val document = snapshot(work).document
                val layer = document.layers.singleOrNull()
                when {
                    layer == null -> "Expected one editable photo layer; observed no unique layer"
                    layer.uri != work.photo.toString() -> "Expected exact original URI; observed a different URI"
                    layer.sourceSize != size -> "Expected original size " + size + "; observed " + layer.sourceSize
                    document.canvasSize != size -> "Expected full photographic canvas " + size + "; observed " + document.canvasSize
                    else -> null
                }
            }
            assertArrayEquals(original, bytes(work.photo))
            var root: ViewRootForTest? = null
            awaitPhotograph("Editable Pro canvas") {
                val matching = rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes()
                if (matching.size != 1) "Expected one editable canvas; observed " + matching.size
                else {
                    root = matching.single().root as? ViewRootForTest
                    if (root == null) "Editable canvas has no Android Compose root" else null
                }
            }
            val activity = rule.activity
            val (host, unedited) = rule.runOnUiThread {
                val decor = activity.window.decorView
                val session = work.session.value
                PhotoAreaHost(activity, decor, requireNotNull(decor.windowToken), requireNotNull(root),
                    work.generation.intValue, session.ownerId) to Snapshot(work.document.value, session)
            }
            rule.openProTool("Subject")
            tag("pro-liquify-open")
            chooseArea(work, host, unedited, warpArea)
            tag("pro-liquify-mode-freeze")
            progress("pro-liquify-radius", .045f)
            val freezeStart = Offset(342f, 325f)
            val freezeEnd = Offset(367f, 325f)
            sourceTouch(freezeStart, freezeEnd)
            awaitPhotographicStrokes(work, 1)
            val protected = snapshot(work)
            val freeze = protected.record.strokes.single()
            assertEquals(ProLiquifyMode.FREEZE, freeze.mode)
            assertEquals(.045f, freeze.radius, .001f)
            verifyStrokeEndpoints(freeze.points, freezeStart, freezeEnd)
            assertEquals(size, protected.record.source.size)
            assertEquals(original.size.toLong(), protected.record.source.bytes)
            assertEquals(sha, protected.record.source.sha256)

            tag("pro-liquify-mode-push")
            progress("pro-liquify-radius", .17f)
            val pushStart = Offset(329f, 373f)
            val pushEnd = Offset(370f, 373f)
            sourceTouch(pushStart, pushEnd)
            awaitPhotographicStrokes(work, 2)
            val warped = snapshot(work)
            val push = warped.record.strokes.last()
            assertEquals(freeze, warped.record.strokes.first())
            assertEquals(ProLiquifyMode.PUSH, push.mode)
            assertEquals(.17f, push.radius, .001f)
            assertEquals(100, push.strength)
            assertEquals(warpArea, push.region)
            verifyStrokeEndpoints(push.points, pushStart, pushEnd)
            assertEquals(protected.document, warped.session.history.undo.last().document)
            assertEquals(protected.session.history.undo.size + 1, warped.session.history.undo.size)

            chooseArea(work, host, warped, fabricArea)
            assertEquals(warped.document, snapshot(work).document)
            openPhotographicControl(work, host, warped, PhotographControl.RETEXTURE, "Photographic Retexture")
            tag("pro-retexture-fill-area")
            progress("pro-retexture-scale", 9f)
            progress("pro-retexture-relief", 70f)
            rule.onNodeWithTag("pro-retexture-follow-liquify").assertIsNotSelected()
            tag("pro-retexture-follow-liquify")
            rule.onNodeWithTag("pro-retexture-follow-liquify").assertIsSelected()
            waitPhotographText("Texture preview ready.")
            assertEquals(warped.document, snapshot(work).document)
            tag("pro-retexture-apply")
            awaitPhotograph("Editable source-following fabric") {
                val material = snapshot(work).document.layers.singleOrNull()?.liquify?.material
                when {
                    material == null -> "Expected an editable material record; observed none"
                    material.baseRegion != fabricArea ->
                        "Expected fabric area " + fabricArea + "; observed " + material.baseRegion
                    !material.followsWarp -> "Expected Follow Liquify enabled; observed fixed grid"
                    material.period != 9 -> "Expected 9 px fabric period; observed " + material.period
                    material.relief != 70 -> "Expected 70% relief; observed " + material.relief
                    else -> null
                }
            }
            val textured = snapshot(work)
            assertEquals(warped.record.strokes, textured.record.strokes)
            assertEquals(warped.record.source, textured.record.source)
            assertEquals(warped.document, textured.session.history.undo.last().document)
            assertEquals(warped.session.history.undo.size + 1, textured.session.history.undo.size)

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            awaitPhotograph("Named photograph saved") {
                val ref = snapshot(work).session.saveTarget.savedRef
                if (ref?.name == work.name) null else "Expected this named Save target; reference present=" + (ref != null)
            }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(textured.document, saved.content.document)
            val priorOwner = snapshot(work).session.ownerId
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitPhotographText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            awaitPhotograph("Fresh named photograph reopen") {
                val reopened = snapshot(work)
                when {
                    reopened.session.ownerId == priorOwner -> "Expected a fresh owner; observed the saved live owner"
                    reopened.session.saveTarget.savedRef != saved.project ->
                        "Expected the exact named version; observed reference present=" +
                            (reopened.session.saveTarget.savedRef != null)
                    reopened.document != saved.content.document -> "Expected the exact editable saved document"
                    else -> null
                }
            }
            assertEquals(textured.record, snapshot(work).record)
            val decoded = exportPng(work, owned, chooseFormat = true, size = size, requireOwnedRetirement = true)
            fun at(x: Int, y: Int) = y * size.width + x
            val shoulder = at(350, 360)
            val protectedLandmark = at(357, 326)
            val pleat = at(342, 400)
            val exterior = at(224, 404)
            assertPhotographRgb("Original shoulder", sourcePixels[shoulder], 170, 151, 118, 5)
            assertPhotographRgb("Reshaped shoulder", decoded[shoulder], 216, 197, 154, 12)
            assertPhotographRgb("Original Freeze landmark", sourcePixels[protectedLandmark], 201, 181, 144, 5)
            assertEquals("Freeze retains the original landmark", sourcePixels[protectedLandmark], decoded[protectedLandmark])
            assertPhotographRgb("Original pleat", sourcePixels[pleat], 135, 114, 93, 5)
            // Independent references for unchanged, warp-only and fixed-grid output all lie outside this band.
            assertPhotographRgb("Following pleat", decoded[pleat], 166, 148, 130, 12)
            assertEquals("Independent exterior sample", sourcePixels[exterior], decoded[exterior])
            for (index in decoded.indices) {
                val x = index % size.width
                val y = index / size.width
                if (x !in warpArea.left until warpArea.right || y !in warpArea.top until warpArea.bottom) {
                    if (sourcePixels[index] != decoded[index]) {
                        assertEquals("Original pixel outside the chosen rectangle at ($x,$y)", sourcePixels[index], decoded[index])
                    }
                }
            }
            rule.runOnIdle {
                assertEquals(1, work.pickedPhotos)
                assertEquals(1, work.outputPickers)
            }
            emitPhotographicVisual(sourcePixels, decoded, size)
            assertArrayEquals(original, bytes(work.photo))
        }
    }

    private class PhotoAreaMount(val generation: Int, val ownerId: String) {
        override fun toString() = "Photographic mount generation=" + generation
    }

    private val photoAreaMountKey = SemanticsPropertyKey<PhotoAreaMount>("P16PhotoAreaMount")

    private class PhotoAreaPlacement {
        var coordinates: LayoutCoordinates? = null
    }

    @Composable
    private fun PhotographMount(work: Work, content: @Composable () -> Unit) {
        val mount = PhotoAreaMount(work.generation.intValue, work.session.value.ownerId)
        val placement = remember { PhotoAreaPlacement() }
        Box(
            Modifier.fillMaxSize().semantics { this[photoAreaMountKey] = mount }
                .onGloballyPositioned { placement.coordinates = it }
                .pointerInput(work) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        // This guard is armed only for the one area tap in the exclusive fixture.
                        val tap = work.photoAreaTap ?: return@awaitEachGesture
                        val coordinates = placement.coordinates?.takeIf { it.isAttached }
                        if (!tap.accepts(coordinates?.localToRoot(down.position))) down.consume()
                    }
                },
            propagateMinConstraints = true
        ) { content() }
    }

    private class PhotoAreaTap(private val validateDown: (Offset?) -> Unit) {
        var observed = false
            private set
        var failure: Throwable? = null
            private set

        fun accepts(position: Offset?): Boolean {
            if (observed) {
                if (failure == null) failure = AssertionError("The guarded control received more than one DOWN")
                return false
            }
            observed = true
            return try {
                validateDown(position)
                true
            } catch (problem: Throwable) {
                failure = problem
                false
            }
        }
    }

    private data class PhotoAreaHost(
        val activity: ComponentActivity, val decor: View, val token: IBinder,
        val root: ViewRootForTest, val generation: Int, val ownerId: String
    )

    private data class PhotoAreaTarget(val panelId: Int, val buttonId: Int)
    private data class PhotoAreaRead(val target: PhotoAreaTarget? = null, val refusal: String? = null)
    private enum class PhotoAreaStage { LOCATE, READY, DOWN, FIRST_CORNER }
    private enum class PhotographControl(val tag: String) {
        AREA("pro-liquify-area-open"),
        RETEXTURE("pro-retexture-open")
    }

    private class PhotoAreaBudget(
        private val area: String, private val clock: () -> Long = SystemClock::elapsedRealtime
    ) {
        private val cutoff = clock() + 15_000L
        private var first: String? = null
        private var latest: String? = null
        private var sampled = false

        fun remaining(stage: String): Long = (cutoff - clock()).also {
            if (it <= 0L) throw failure(stage + " expired with remainingMs=" + it)
        }

        fun sample(stage: String, observe: () -> String?): Boolean {
            remaining("before " + stage)
            val refusal = observe()
            sampled = true
            if (refusal != null) {
                val detail = stage + ": " + refusal
                if (first == null) first = detail
                latest = detail
            }
            remaining("after " + stage)
            return refusal == null
        }

        fun failure(reason: String, cause: Throwable? = null): AssertionError {
            val absent = if (sampled) "none" else "no sample"
            return AssertionError(area + ": " + reason + ". First refusal=" + (first ?: absent) +
                ". Latest refusal=" + (latest ?: absent), cause)
        }
    }

    private fun SemanticsNode.isInside(parentNode: SemanticsNode): Boolean =
        generateSequence(parent) { it.parent }.any { it.id == parentNode.id }

    private fun photoAreaOwnerRefusal(work: Work, host: PhotoAreaHost, expected: Snapshot): String? {
        val generation = work.generation.intValue
        val session = work.session.value
        val view = host.root.view
        return when {
            !work.mounted.value -> "Photograph workspace mounted expected=true observed=false"
            generation != host.generation -> "Workspace generation expected=" + host.generation + " observed=" + generation
            session.ownerId != host.ownerId || session.ownerId != expected.session.ownerId ->
                "Live owner matches the mounted photograph expected=true observed=false"
            session.saveTarget != expected.session.saveTarget -> "The saved-work target changed"
            session.sourceRevision != expected.session.sourceRevision ->
                "Source revision expected=" + expected.session.sourceRevision + " observed=" + session.sourceRevision
            session.contentRevision != expected.session.contentRevision ->
                "Content revision expected=" + expected.session.contentRevision + " observed=" + session.contentRevision
            session.selectedLayer != expected.session.selectedLayer ->
                "Selected layer index expected=" + expected.session.selectedLayer + " observed=" + session.selectedLayer
            work.document.value !== expected.document -> "The live photograph document is no longer the captured document"
            host.activity.isFinishing || host.activity.isDestroyed || host.activity.window.decorView !== host.decor ->
                "The original test Activity and decor are no longer current"
            !view.isAttachedToWindow || view.rootView !== host.decor || view.windowToken !== host.token ->
                "The original Compose view is no longer attached to its captured window"
            !view.hasWindowFocus() -> "The captured Compose window focused expected=true observed=false"
            else -> null
        }
    }

    private fun samplePhotoArea(
        work: Work, host: PhotoAreaHost, expected: Snapshot, control: PhotographControl, stage: PhotoAreaStage,
        pinned: PhotoAreaTarget? = null, down: Offset? = null
    ): PhotoAreaRead {
        photoAreaOwnerRefusal(work, host, expected)?.let { return PhotoAreaRead(refusal = it) }
        val nodes = host.root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
        val panels = nodes.filter(hasTestTag("pro-liquify-panel")::matches)
        val panel = panels.singleOrNull()
            ?: return PhotoAreaRead(refusal = "Liquify panel expected=1 observed=" + panels.size)
        if (pinned != null && panel.id != pinned.panelId) {
            return PhotoAreaRead(refusal = "Liquify panel id expected=" + pinned.panelId + " observed=" + panel.id)
        }
        val mounts = generateSequence(panel.parent) { it.parent }.mapNotNull { ancestor ->
            if (photoAreaMountKey in ancestor.config) ancestor.config[photoAreaMountKey] else null
        }.toList()
        val mount = mounts.singleOrNull()
            ?: return PhotoAreaRead(refusal = "Photographic panel mount expected=1 observed=" + mounts.size)
        if (mount.generation != host.generation) {
            return PhotoAreaRead(refusal = "Panel generation expected=" + host.generation + " observed=" + mount.generation)
        }
        if (mount.ownerId != host.ownerId) {
            return PhotoAreaRead(refusal = "Panel owner matches the current photograph expected=true observed=false")
        }

        val buttons = nodes.filter(hasTestTag(control.tag)::matches)
        if (stage == PhotoAreaStage.FIRST_CORNER) {
            val first = hasText("Tap the first corner on the photo.", substring = false)
            val labels = nodes.filter { first.matches(it) && it.isInside(panel) }
            val label = labels.singleOrNull()
            val refusal = when {
                buttons.isNotEmpty() -> "Area action still present after DOWN expected=0 observed=" + buttons.size
                label == null -> "First-corner label in the current panel expected=1 observed=" + labels.size
                !label.layoutInfo.isPlaced || label.boundsInWindow.isEmpty -> "First-corner label is not displayed"
                else -> null
            }
            return PhotoAreaRead(refusal = refusal)
        }
        val button = buttons.singleOrNull()
            ?: return PhotoAreaRead(refusal = "Target action expected=1 observed=" + buttons.size)
        if (!button.isInside(panel)) return PhotoAreaRead(refusal = "Target action belongs to a different panel")
        if (pinned != null && button.id != pinned.buttonId) {
            return PhotoAreaRead(refusal = "Target action id expected=" + pinned.buttonId + " observed=" + button.id)
        }
        if (stage != PhotoAreaStage.LOCATE) {
            val bounds = button.boundsInWindow
            if (!button.layoutInfo.isPlaced || bounds.isEmpty) {
                return PhotoAreaRead(refusal = "Target action is not displayed, clipped width=" + bounds.width +
                    " height=" + bounds.height)
            }
            if (!isEnabled().matches(button)) return PhotoAreaRead(refusal = "Target action enabled expected=true observed=false")
            if (SemanticsActions.OnClick !in button.config || button.config[SemanticsActions.OnClick].action == null) {
                return PhotoAreaRead(refusal = "Target action click callback is missing")
            }
        }
        if (stage == PhotoAreaStage.DOWN && (down == null || !button.boundsInRoot.contains(down))) {
            return PhotoAreaRead(refusal = "Observed DOWN is outside the current action or its root placement is unavailable")
        }
        return PhotoAreaRead(target = PhotoAreaTarget(panel.id, button.id))
    }

    private fun waitPhotoArea(budget: PhotoAreaBudget, stage: String, observe: () -> String?) {
        try {
            rule.waitUntil(budget.remaining("start " + stage)) { budget.sample(stage, observe) }
        } catch (timeout: ComposeTimeoutException) {
            throw budget.failure(stage + " did not settle", timeout)
        }
    }

    private fun openPhotographicControl(
        work: Work, host: PhotoAreaHost, before: Snapshot, control: PhotographControl, stageName: String
    ) {
        val budget = PhotoAreaBudget(stageName)
        var identified: PhotoAreaTarget? = null
        waitPhotoArea(budget, "locate the owned control") {
            val read = rule.runOnUiThread { samplePhotoArea(work, host, before, control, PhotoAreaStage.LOCATE) }
            identified = read.target
            read.refusal
        }
        val target = requireNotNull(identified)
        val node = rule.onNode(SemanticsMatcher("exact owned Liquify control in the captured root") {
            it.id == target.buttonId && it.root === host.root && hasTestTag(control.tag).matches(it)
        }, useUnmergedTree = true)
        budget.remaining("before the original control reveal")
        try {
            node.performScrollTo()
        } catch (problem: AssertionError) {
            throw budget.failure("The captured control could not be revealed", problem)
        }
        waitPhotoArea(budget, "control readiness") {
            rule.runOnUiThread { samplePhotoArea(work, host, before, control, PhotoAreaStage.READY, target).refusal }
        }
        val tap = PhotoAreaTap { down ->
            if (!budget.sample("delivered control DOWN") {
                    samplePhotoArea(work, host, before, control, PhotoAreaStage.DOWN, target, down).refusal
                }) throw budget.failure("The owned control DOWN was refused")
        }
        var primary: Throwable? = null
        try {
            node.performTouchInput {
                rule.runOnUiThread {
                    if (!budget.sample("immediately before control input") {
                            samplePhotoArea(work, host, before, control, PhotoAreaStage.READY, target).refusal
                        }) throw budget.failure("The control changed before input")
                    check(work.photoAreaTap == null) { "A previous photograph tap is still armed" }
                    work.photoAreaTap = tap
                }
                click(center)
            }
            rule.runOnUiThread {
                tap.failure?.let { throw it }
                if (!tap.observed) throw budget.failure("No control DOWN reached the captured photograph")
                budget.remaining("after the control touch")
            }
        } catch (problem: Throwable) {
            primary = problem
            throw problem
        } finally {
            try {
                rule.runOnUiThread { if (work.photoAreaTap === tap) work.photoAreaTap = null }
            } catch (cleanup: Throwable) {
                val earlier = primary
                if (earlier == null) throw cleanup
                if (earlier !== cleanup) earlier.addSuppressed(cleanup)
            }
        }
        if (control == PhotographControl.AREA) {
            waitPhotoArea(budget, "acknowledge the first corner") {
                rule.runOnUiThread {
                    samplePhotoArea(work, host, before, control, PhotoAreaStage.FIRST_CORNER, target).refusal
                }
            }
        }
    }

    private fun emitPhotographicVisual(before: IntArray, after: IntArray, size: ProPixelSize) {
        val atlas = Bitmap.createBitmap(P16_VISUAL_WIDTH * 2, P16_VISUAL_HEIGHT, Bitmap.Config.ARGB_8888)
        val encoded = try {
            atlas.setHasAlpha(false)
            val start = P16_VISUAL_TOP * size.width + P16_VISUAL_LEFT
            atlas.setPixels(before, start, size.width, 0, 0, P16_VISUAL_WIDTH, P16_VISUAL_HEIGHT)
            atlas.setPixels(after, start, size.width, P16_VISUAL_WIDTH, 0, P16_VISUAL_WIDTH, P16_VISUAL_HEIGHT)
            ByteArrayOutputStream().use { output ->
                check(atlas.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    "Could not encode the approved photographic comparison"
                }
                output.toByteArray()
            }
        } finally {
            atlas.recycle()
        }
        photographicVisualMessages(encoded, UUID.randomUUID().toString()).forEach { Log.i(P16_VISUAL_TAG, it) }
    }

    private fun photographicVisualMessages(png: ByteArray, run: String): List<String> {
        check(png.size in 1..P16_VISUAL_MAX_BYTES) { "Photographic comparison exceeded its evidence limit" }
        val digest = MessageDigest.getInstance("SHA-256").digest(png)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val count = (png.size + P16_VISUAL_CHUNK_BYTES - 1) / P16_VISUAL_CHUNK_BYTES
        val identity = "v=1 case=met271520-follow-liquify run=" + run
        val roi = "$P16_VISUAL_LEFT,$P16_VISUAL_TOP,$P16_VISUAL_WIDTH,$P16_VISUAL_HEIGHT"
        val dimensions = (P16_VISUAL_WIDTH * 2).toString() + "x" + P16_VISUAL_HEIGHT
        return buildList {
            add("BEGIN $identity roi=$roi image=$dimensions bytes=${png.size} sha256=$digest chunks=$count")
            for (index in 0 until count) {
                val start = index * P16_VISUAL_CHUNK_BYTES
                val end = minOf(start + P16_VISUAL_CHUNK_BYTES, png.size)
                val encoded = Base64.getEncoder().encodeToString(png.copyOfRange(start, end))
                add("CHUNK $identity index=${index + 1}/$count data=$encoded")
            }
            add("END $identity sha256=$digest")
        }
    }

    private fun awaitPhotographicStrokes(work: Work, count: Int) = awaitPhotograph("Authored photo stroke") {
        val actual = snapshot(work).document.layers.singleOrNull()?.liquify?.strokes?.size ?: 0
        if (actual == count) null else "Expected " + count + " authored strokes; observed " + actual
    }

    private fun waitPhotographText(label: String) = awaitPhotograph(label) {
        val count = rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().size
        if (count == 1) null else "Expected one exact mounted label; observed " + count
    }

    private fun awaitPhotograph(stage: String, refusal: () -> String?) {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        var first: String? = null
        var latest: String? = null
        var sampled = false
        fun detail(now: Long): String {
            val missing = if (sampled) "none" else "no sample"
            return stage + " expected before elapsedRealtime=" + deadline + "; observed=" + now +
                "; first refusal=" + (first ?: missing) + "; latest refusal=" + (latest ?: missing)
        }
        try {
            rule.waitUntil(15_000L) {
                val before = SystemClock.elapsedRealtime()
                if (before >= deadline) throw AssertionError(detail(before) + "; deadline before sample")
                val sample = refusal()
                val after = SystemClock.elapsedRealtime()
                sampled = true
                if (sample != null) {
                    if (first == null) first = sample
                    latest = sample
                }
                if (after >= deadline) throw AssertionError(detail(after) + "; sample returned at or after cutoff")
                sample == null
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError(detail(SystemClock.elapsedRealtime()) + "; wait exhausted", timeout)
        }
    }

    private fun assertPhotographRgb(label: String, pixel: Int, red: Int, green: Int, blue: Int, tolerance: Int) {
        val actual = listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
        val expected = listOf(red, green, blue)
        assertTrue(label + " expected " + expected + " within " + tolerance + "; observed " + actual,
            photographRgbMatches(actual, expected, tolerance))
        assertEquals(label + " alpha", 255, Color.alpha(pixel))
    }

    private fun photographRgbMatches(actual: List<Int>, expected: List<Int>, tolerance: Int): Boolean =
        actual.zip(expected).all { (read, target) -> kotlin.math.abs(read - target) <= tolerance }

    private fun foldedSubjectPixel(index: Int): Int {
        val x = index % EDGE
        val y = index / EDGE
        if (x in 20..45 && y in 21..27) {
            if (x in 34..35) return Color.rgb(240, 230, 45)
            if (y == 25) return if (x % 4 < 2) Color.WHITE else Color.BLACK
        }
        if (x in 15..47 && y in 37..45) {
            val tone = when (y) {
                37 -> 104
                38 -> 126
                39 -> 156
                40 -> 180
                41 -> 137
                42 -> 101
                43 -> 79
                44 -> 94
                else -> 112
            }
            return Color.rgb(tone + 8, tone, tone - 9)
        }
        return if (x < EDGE / 2) Color.RED else Color.BLUE
    }

    private fun dab(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
        }
    }

    private fun openRetexture() {
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag("pro-retexture-open") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        tag("pro-retexture-open")
    }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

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

    private fun exportPng(
        work: Work, owned: MutableList<Uri>, chooseFormat: Boolean, size: ProPixelSize = ProPixelSize(EDGE, EDGE),
        requireOwnedRetirement: Boolean = false
    ): IntArray {
        val output = fixturePng(work.ownedPngDir, "output", owned) { it.write(byteArrayOf(31, 47, 59, 71)) }
        rule.runOnIdle { work.output = output }
        option("Export image…")
        if (chooseFormat) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        awaitPhotograph("Stock Pro PNG delivery") {
            val png = bytes(output)
            when {
                png.size <= PNG_END.size -> "Expected PNG body; observed " + png.size + " bytes"
                png.takeLast(PNG_END.size) != PNG_END -> "Expected PNG end chunk; observed incomplete file"
                requireOwnedRetirement -> photographicExportRefusal(work.context.filesDir.toPath())
                else -> {
                    val pending = PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO)
                    if (pending == null) null else "Expected retired export request; observed " + pending.phase
                }
            }
        }
        waitText("Exported " + size.width + " × " + size.height + ".", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(size.width, image.width)
            assertEquals(size.height, image.height)
            return IntArray(size.width * size.height).also {
                image.getPixels(it, 0, size.width, 0, 0, size.width, size.height)
            }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(
        sourcePixel: (Int) -> Int = { index -> if (index % EDGE < EDGE / 2) Color.RED else Color.BLUE },
        useOwnedPngs: Boolean = false,
        sourceJpeg: ByteArray? = null,
        test: (Work, MutableList<Uri>) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-liquify-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        var ownedPngDir: File? = null
        var failure: Throwable? = null
        try {
            if (useOwnedPngs) {
                val root = File(activity.filesDir, "collage-package-sources-v1")
                check(root.mkdirs() || root.isDirectory)
                ownedPngDir = Files.createTempDirectory(root.toPath(), "gz-liquify-area-").toFile()
            }
            val photo = if (sourceJpeg != null) {
                media("source", write = { it.write(sourceJpeg) }, extension = "jpg", mime = "image/jpeg")
                    .also { owned += it }
            } else fixturePng(ownedPngDir, "source", owned) { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = IntArray(EDGE * EDGE, sourcePixel)
                    bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }
            val current = Work(context, photo, "Liquify " + System.nanoTime().toString().takeLast(10), ownedPngDir)
            val picker = picker(current)
            fixture = current
            rule.setContent {
                if (current.mounted.value) key(current.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            val editor: @Composable () -> Unit = {
                                ProWorkspaceScreenContent(
                                    document = current.document.value, onDocument = { current.document.value = it },
                                    onBack = {}, onSwitch = {},
                                    session = current.session.value, onSession = { current.session.value = it }
                                )
                            }
                            if (sourceJpeg == null) editor() else PhotographMount(current, editor)
                        }
                    }
                }
            }
            test(current, owned)
        } catch (problem: Throwable) {
            failure = problem
            throw problem
        } finally {
            // The single photographic overlay runs in an exclusive disposable guest.
            // Its readers can retain the input after the surface detaches, so guest retirement owns these files.
            cleanupLiquifyFixture(failure, retainForGuestDisposal = sourceJpeg != null) {
                fixture?.let { current ->
                    rule.runOnIdle { current.mounted.value = false }
                    rule.waitForIdle()
                    ProStore.delete(context, current.name)
                }
                owned.forEach { resolver.delete(it, null, null) }
                ownedPngDir?.let { check(it.deleteRecursively()) }
                folder.deleteRecursively()
            }
        }
    }

    private fun photographicExportRefusal(files: Path): String? {
        // The isolated fixture has only this export. Include pending, backup and provisional files.
        val directory = files.resolve("pending-exports")
        return try {
            if (!Files.readAttributes(files, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isDirectory) {
                return "Expected the invocation file directory"
            }
            val journal = try {
                Files.readAttributes(directory, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return null
            }
            if (!journal.isDirectory) return "Expected an export journal directory"
            Files.newDirectoryStream(directory).use { entries ->
                if (entries.iterator().hasNext()) "Export journal directory still contains possible authoritative state" else null
            }
        } catch (failure: IOException) {
            "Could not verify export retirement (" + failure.javaClass.simpleName + ")"
        } catch (failure: DirectoryIteratorException) {
            "Could not enumerate export state (" + failure.javaClass.simpleName + ")"
        } catch (failure: SecurityException) {
            "Could not access export state (" + failure.javaClass.simpleName + ")"
        }
    }

    private fun cleanupLiquifyFixture(primary: Throwable?, retainForGuestDisposal: Boolean, cleanup: () -> Unit) {
        if (retainForGuestDisposal) return
        try {
            cleanup()
        } catch (failure: Throwable) {
            if (primary == null) throw failure
            if (failure !== primary) primary.addSuppressed(failure)
        }
    }

    private fun fixturePng(folder: File?, role: String, owned: MutableList<Uri>, write: (OutputStream) -> Unit): Uri {
        if (folder == null) return media(role, write).also { owned += it }
        val file = File.createTempFile("gz-liquify-$role-", ".png", folder)
        file.outputStream().use(write)
        val activity = rule.activity
        return FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
    }

    private fun media(
        role: String, write: (OutputStream) -> Unit, extension: String = "png", mime: String = "image/png"
    ): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-liquify-$role-${System.nanoTime()}.$extension")
            put(MediaStore.Images.Media.MIME_TYPE, mime)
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
        const val P16_VISUAL_TAG = "GzP16Visual"
        const val P16_VISUAL_LEFT = 312
        const val P16_VISUAL_TOP = 312
        const val P16_VISUAL_WIDTH = 72
        const val P16_VISUAL_HEIGHT = 104
        const val P16_VISUAL_MAX_BYTES = 65_536
        const val P16_VISUAL_CHUNK_BYTES = 768
        val TEXTURE_SOURCE = Color.rgb(96, 96, 96)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

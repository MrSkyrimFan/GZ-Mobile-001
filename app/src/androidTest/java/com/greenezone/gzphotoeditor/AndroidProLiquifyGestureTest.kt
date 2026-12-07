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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLiquifyMode
import com.greenezone.gzphotoeditor.editor.ProLiquifyRaster
import com.greenezone.gzphotoeditor.editor.ProLiquifyRegion
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProCanvasFrame
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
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

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray {
        val output = fixturePng(work.ownedPngDir, "output", owned) { it.write(byteArrayOf(31, 47, 59, 71)) }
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

    private fun withWork(
        sourcePixel: (Int) -> Int = { index -> if (index % EDGE < EDGE / 2) Color.RED else Color.BLUE },
        useOwnedPngs: Boolean = false,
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
        try {
            if (useOwnedPngs) {
                val root = File(activity.filesDir, "collage-package-sources-v1")
                check(root.mkdirs() || root.isDirectory)
                ownedPngDir = Files.createTempDirectory(root.toPath(), "gz-liquify-area-").toFile()
            }
            val photo = fixturePng(ownedPngDir, "source", owned) { out ->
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
            ownedPngDir?.let { check(it.deleteRecursively()) }
            folder.deleteRecursively()
        }
    }

    private fun fixturePng(folder: File?, role: String, owned: MutableList<Uri>, write: (OutputStream) -> Unit): Uri {
        if (folder == null) return media(role, write).also { owned += it }
        val file = File.createTempFile("gz-liquify-$role-", ".png", folder)
        file.outputStream().use(write)
        val activity = rule.activity
        return FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-liquify-$role-${System.nanoTime()}.png")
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
        val TEXTURE_SOURCE = Color.rgb(96, 96, 96)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

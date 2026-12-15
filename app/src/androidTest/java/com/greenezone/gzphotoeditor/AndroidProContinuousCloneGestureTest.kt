package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.provider.MediaStore
import android.util.Log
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
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProAuthoredClone
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCloneDonorPatch
import com.greenezone.gzphotoeditor.editor.ProCloneDonorResample
import com.greenezone.gzphotoeditor.editor.ProCloneOperation
import com.greenezone.gzphotoeditor.editor.ProCloneOperationKind
import com.greenezone.gzphotoeditor.editor.ProCloneRecipe
import com.greenezone.gzphotoeditor.editor.ProCloneRegion
import com.greenezone.gzphotoeditor.editor.ProCloneSampling
import com.greenezone.gzphotoeditor.editor.ProCloneStackSample
import com.greenezone.gzphotoeditor.editor.ProCloneStroke
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProLocalToneKind
import com.greenezone.gzphotoeditor.editor.ProLocalToneRecord
import com.greenezone.gzphotoeditor.editor.ProLocalToneStroke
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import com.greenezone.gzphotoeditor.ui.ProCanvasFrame
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProContinuousCloneGestureTest {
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
        val record get() = requireNotNull(layer.authoredClone)
    }

    @Test fun realDonorDragCommitsOneCloneStrokeAndReopensExactPixels() = withWork { work, owned ->
        val originalBytes = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        val original = snapshot(work)
        assertEquals(ProPixelSize(EDGE, EDGE), original.layer.sourceSize)
        assertEquals(TARGET, canvasPixel(.69f, .51f))
        rule.openProTool("Repair")
        rule.onNodeWithTag("pro-continuous-clone").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        pickDonor(.20f, .40f)

        // The provider can replace its bytes without changing the Uri or its dimensions.
        val alternate = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
        try {
            alternate.eraseColor(Color.GREEN)
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use {
                assertTrue(alternate.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            drawStroke(.58f, .40f, .76f, .55f)
            waitText("Could not read the original photo. This stroke was canceled.")
            assertEquals(original.document, snapshot(work).document)
            assertEquals(original.session.history, snapshot(work).session.history)
        } finally {
            alternate.recycle()
            requireNotNull(resolver.openOutputStream(work.photo, "wt")).use { it.write(originalBytes) }
        }

        pickDonor(.20f, .40f)
        drawStroke(.58f, .40f, .76f, .55f)
        rule.waitUntil(15_000) { work.document.value.layers.single().authoredClone != null }
        waitText("1 clone stroke")
        val result = snapshot(work)
        val operation = result.record.recipe.operations.single()
        assertTrue(operation.stroke.destination.points.size > 2)
        assertEquals(.20f, operation.stroke.donor.x, .02f)
        assertEquals(.40f, operation.stroke.donor.y, .02f)
        assertEquals(result.layer.layerId, result.record.target.layerId)
        assertEquals(result.layer.nativePlacementId, result.record.target.placementId)
        assertEquals(original.layer.uri, result.layer.uri)
        assertTrue(result.layer.retouches.isEmpty())
        assertEquals(original.session.history.undo.size + 1, result.session.history.undo.size)
        assertEquals(original.document, result.session.history.undo.last().document)
        assertEquals(original.session.contentRevision + 1L, result.session.contentRevision)
        assertEquals(original.session.sourceRevision, result.session.sourceRevision)

        rule.waitUntil(15_000) { canvasPixel(.69f, .50f) == DONOR }
        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(DONOR, pixels[32 * EDGE + 44])
        assertEquals(TARGET, pixels[11 * EDGE + 55])
        for (row in 0 until EDGE) for (column in 0 until EDGE / 2) {
            assertEquals(DONOR, pixels[row * EDGE + column])
        }
        assertArrayEquals(originalBytes, bytes(work.photo))

        history("Undo")
        rule.waitUntil(15_000) { work.document.value == original.document && canvasPixel(.69f, .50f) == TARGET }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == result.document && canvasPixel(.69f, .50f) == DONOR }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(result.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(19, wire.getInt("version"))
        val malformed = JSONObject(wire.toString())
        val strokes = malformed.getJSONArray("layers").getJSONObject(0).getJSONObject("authoredClone")
            .getJSONArray("strokes")
        strokes.getJSONObject(0).put("sha256", "0".repeat(64))
        assertNull(ProStore.decode(malformed.toString()))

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
        waitForEditableCanvas()
        assertEquals(operation.id, snapshot(work).record.recipe.operations.single().id)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(originalBytes, bytes(work.photo))
        assertEquals(1, work.pickedPhotos)
        assertEquals(2, work.outputPickers)
    }

    @Test fun seamlessBlendTransfersDonorDetailAndKeepsTheTargetBoundaryAfterNamedOpen() =
        withWork(sourcePixels = ::seamlessPixels) { work, owned ->
            val originalBytes = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val original = snapshot(work)
            rule.openProTool("Repair")
            rule.onNodeWithTag("pro-seamless-blend").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            val donorX = 16.5f / EDGE
            val targetX = 46.5f / EDGE
            val y = 32.5f / EDGE
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                click(center + Offset((donorX - .5f) * edge, (y - .5f) * edge))
            }
            waitText("Paint a small opaque area.", substring = true)
            drawStroke(targetX, y, 50.5f / EDGE, y)
            waitText("Seamless blend applied.")
            val result = snapshot(work)
            val operation = result.record.recipe.operations.single()
            assertEquals(ProCloneOperationKind.SEAMLESS_BLEND, operation.kind)
            assertEquals(ProMaskPoint(donorX, y), operation.stroke.donor)
            assertEquals(ProMaskPoint(targetX, y), operation.stroke.destination.points.first())
            assertEquals(original.layer.layerId, result.record.target.layerId)
            assertEquals(original.layer.nativePlacementId, result.record.target.placementId)
            assertEquals(original.layer.uri, result.layer.uri)
            assertEquals(original.session.history.undo.size + 1, result.session.history.undo.size)
            assertEquals(original.document, result.session.history.undo.last().document)
            assertEquals(original.session.sourceRevision, result.session.sourceRevision)
            assertEquals(original.session.contentRevision + 1L, result.session.contentRevision)

            val expected = seamlessPixels().apply { this[32 * EDGE + 46] = Color.rgb(230, 230, 230) }
            val png = exportPng(work, owned, chooseFormat = true)
            // Donor is 120 against 40. The fixed target edge is 150. The recovered target is 150+80.
            assertEquals(Color.rgb(230, 230, 230), png[32 * EDGE + 46])
            assertEquals(Color.rgb(150, 150, 150), png[32 * EDGE + 47])
            assertEquals(Color.rgb(120, 120, 120), png[32 * EDGE + 16])
            assertArrayEquals(expected, png)
            assertArrayEquals(originalBytes, bytes(work.photo))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == original.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == result.document }
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(result.document, saved.content.document)
            val encoded = ProStore.encode(saved.content.document)
            assertEquals(44, JSONObject(encoded).getInt("version"))
            assertEquals(encoded, ProStore.encode(requireNotNull(ProStore.decode(encoded))))
            assertNull(ProStore.decode(JSONObject(encoded).put("version", 43).toString()))
            assertNull(ProStore.decode(JSONObject(ProStore.encode(original.document)).put("version", 44).toString()))
            val malformed = JSONObject(encoded)
            val stroke = malformed.getJSONArray("layers").getJSONObject(0).getJSONObject("authoredClone")
                .getJSONArray("strokes").getJSONObject(0)
            val argb = java.util.Base64.getDecoder().decode(stroke.getString("argb"))
            argb[0] = 127
            stroke.put("argb", java.util.Base64.getEncoder().encodeToString(argb))
            stroke.put("sha256", java.security.MessageDigest.getInstance("SHA-256").digest(argb)
                .joinToString("") { "%02x".format(it.toInt() and 255) })
            assertNull(ProStore.decode(malformed.toString()))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == result.document && work.session.value.saveTarget.savedRef == saved.project
            }
            waitForEditableCanvas()
            assertEquals(operation, snapshot(work).record.recipe.operations.single())
            assertArrayEquals(expected, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(originalBytes, bytes(work.photo))
        }

    @Test fun actualDonorResamplingChangesOnlyTheChosenRepairAndSurvivesNamedOpen() =
        withWork(sourcePixels = ::alignedMarkerPixels) { work, owned ->
            val source = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            rule.openProTool("Repair")
            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun pick(x: Float, y: Float) {
                canvas.performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
                }
            }
            tag("pro-continuous-clone")
            pickDonor(.20f, .25f)
            drawStroke(.60f, .32f, .78f, .32f)
            rule.waitUntil(15_000) { work.document.value.layers.single().authoredClone?.recipe?.operations?.size == 1 }
            drawStroke(.60f, .67f, .78f, .67f)
            rule.waitUntil(15_000) { work.document.value.layers.single().authoredClone?.recipe?.operations?.size == 2 }
            val original = snapshot(work)
            val (first, second) = original.record.recipe.operations
            val documentPixels = original.record.donorPixels
            assertNull(ProCloneDonorResample.prepare(original.record, first.copy(),
                ProMaskPoint(.20f, .66f), documentPixels))
            assertNull(ProCloneDonorResample.prepare(original.record, first,
                ProMaskPoint(.01f, .66f), documentPixels))
            assertNull(ProCloneDonorResample.prepare(original.record, first, first.stroke.donor, documentPixels))
            val before = exportPng(work, owned, chooseFormat = true)
            assertEquals(Color.RED, before[20 * EDGE + 44])
            assertEquals(Color.RED, before[43 * EDGE + 44])
            assertEquals(Color.BLUE, before[42 * EDGE + 14])

            tag("pro-clone-resample-open")
            fun choose() {
                tag("pro-clone-resample-row-${first.id}")
                waitText("Tap a replacement donor on the original photo.")
                rule.waitUntil(15_000) { canvasPixel(.69f, .32f) == TARGET }
            }
            fun previewReplacement() {
                pick(.22f, .66f)
                waitText("Previewing the replacement donor.")
                rule.waitUntil(15_000) { canvasPixel(.69f, .32f) == Color.BLUE }
            }
            choose()
            pick(.01f, .66f)
            waitText("Choose a different donor with room for the whole repair.")
            assertEquals(original.document, snapshot(work).document)
            assertEquals(original.session.history, snapshot(work).session.history)
            previewReplacement()
            tag("pro-clone-resample-before")
            waitText("Showing the existing repair.")
            rule.waitUntil(15_000) { canvasPixel(.69f, .32f) == Color.RED }
            rule.onNodeWithTag("pro-clone-resample-apply").assertIsNotEnabled()
            tag("pro-clone-resample-after")
            waitText("Previewing the replacement donor.")
            rule.waitUntil(15_000) { canvasPixel(.69f, .32f) == Color.BLUE }
            tag("pro-clone-resample-back")
            assertEquals(original.document, snapshot(work).document)
            assertEquals(original.session.history, snapshot(work).session.history)

            choose()
            previewReplacement()
            tag("pro-clone-resample-apply")
            rule.waitUntil(15_000) { work.document.value != original.document }
            val committed = snapshot(work)
            val updated = committed.record.recipe.operations.first()
            assertEquals(first.id, updated.id)
            assertEquals(first.kind, updated.kind)
            assertEquals(first.stroke.destination, updated.stroke.destination)
            assertEquals(first.stroke.strength, updated.stroke.strength)
            assertEquals(first.stroke.alignedDestination, updated.stroke.alignedDestination)
            assertNotEquals(first.stroke.donor, updated.stroke.donor)
            assertNotEquals(first.donor.ref.sha256, updated.donor.ref.sha256)
            assertTrue(updated.donor.ref.contentRevision > first.donor.ref.contentRevision)
            assertSame(second, committed.record.recipe.operations.last())
            assertEquals(original.record.target, committed.record.target)
            assertEquals(original.record.source, committed.record.source)
            assertEquals(original.layer.copy(authoredClone = committed.record), committed.layer)
            assertEquals(original.session.history.undo.size + 1, committed.session.history.undo.size)
            assertEquals(original.document, committed.session.history.undo.last().document)
            assertEquals(original.session.sourceRevision, committed.session.sourceRevision)
            val png = exportPng(work, owned, chooseFormat = false)
            assertEquals(Color.BLUE, png[20 * EDGE + 44])
            assertEquals(Color.RED, png[43 * EDGE + 44])
            assertEquals(Color.BLUE, png[42 * EDGE + 14])
            val changed = png.indices.filter { png[it] != before[it] }
            assertTrue(changed.isNotEmpty())
            assertTrue(changed.all { it % EDGE in 35..53 && it / EDGE in 17..24 })

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == original.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == committed.document }
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(committed.document, saved.content.document)
            val native = ProStore.encode(saved.content.document)
            assertEquals(19, JSONObject(native).getInt("version"))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == committed.document && work.session.value.saveTarget.savedRef == saved.project
            }
            assertEquals(updated, snapshot(work).record.recipe.operations.first())
            assertArrayEquals(png, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(source, bytes(work.photo))
        }

    @Test fun realAlignedCloneKeepsTheFirstDonorOffsetWhileFixedRestartsIt() =
        withWork(sourcePixels = ::alignedMarkerPixels) { work, owned ->
            val original = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            val before = snapshot(work)
            rule.openProTool("Repair")
            rule.onNodeWithTag("pro-continuous-clone").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            pickDonor(.20f, .25f)
            fun donorMode(mode: String) {
                rule.onNodeWithTag("pro-clone-donor-$mode").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.onNodeWithTag("pro-clone-donor-$mode").assertIsSelected()
            }

            donorMode("aligned")
            waitText("Start a clone stroke to set the distance and direction from the donor.")
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                down(0, center + Offset(.18f * edge, -.15f * edge))
                updatePointerTo(0, center + Offset(.26f * edge, -.15f * edge))
                move()
                down(1, center + Offset(0f, .18f * edge))
                up(1)
                up(0)
            }
            assertEquals(before.document, snapshot(work).document)
            assertEquals(before.session.history, snapshot(work).session.history)
            waitText("Start a clone stroke to set the distance and direction from the donor.")

            drawStroke(.60f, .25f, .78f, .25f)
            rule.waitUntil(15_000) { work.document.value.layers.single().authoredClone?.recipe?.operations?.size == 1 }
            waitText("Drag to clone with the same distance and direction from the donor.")
            val first = snapshot(work)
            val firstStroke = first.record.recipe.operations.single().stroke
            assertEquals(firstStroke.destination.points.first(), firstStroke.alignedDestination)
            assertEquals(before.session.history.undo.size + 1, first.session.history.undo.size)

            drawStroke(.18f, .50f, .29f, .50f)
            waitText("The aligned donor would leave the original photo. Use a shorter stroke or choose a new donor.")
            assertEquals(first.document, snapshot(work).document)
            assertEquals(first.session.history, snapshot(work).session.history)
            drawStroke(.60f, .67f, .78f, .67f)
            rule.waitUntil(15_000) { work.document.value.layers.single().authoredClone?.recipe?.operations?.size == 2 }
            val second = snapshot(work)
            val secondStroke = second.record.recipe.operations.last().stroke
            assertEquals(firstStroke.alignedDestination, secondStroke.alignedDestination)
            assertEquals(firstStroke.donor, secondStroke.donor)
            assertEquals(firstStroke.offsetX, secondStroke.offsetX, 0.0)
            assertEquals(firstStroke.offsetY, secondStroke.offsetY, 0.0)
            assertEquals(first.session.history.undo.size + 1, second.session.history.undo.size)

            donorMode("fixed")
            waitText("Drag on the photo to clone. Each stroke uses this donor.")
            drawStroke(.60f, .84f, .78f, .84f)
            rule.waitUntil(15_000) { work.document.value.layers.single().authoredClone?.recipe?.operations?.size == 3 }
            val edited = snapshot(work)
            val operations = edited.record.recipe.operations
            assertEquals(second.record.recipe.operations, operations.take(2))
            assertNull(operations.last().stroke.alignedDestination)
            assertEquals(firstStroke.donor, operations.last().stroke.donor)
            assertEquals(edited.layer.layerId, edited.record.target.layerId)
            assertEquals(edited.layer.nativePlacementId, edited.record.target.placementId)
            assertEquals(before.session.sourceRevision, edited.session.sourceRevision)
            assertEquals(before.session.history.undo.size + 3, edited.session.history.undo.size)
            val pixels = exportPng(work, owned, chooseFormat = true)
            assertEquals(Color.RED, pixels[16 * EDGE + 44])
            assertEquals(Color.BLUE, pixels[43 * EDGE + 44])
            assertEquals(Color.RED, pixels[54 * EDGE + 44])
            assertEquals(TARGET, pixels[31 * EDGE + 44])
            assertEquals(Color.BLUE, pixels[43 * EDGE + 14])
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == second.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == edited.document }

            val selected = operations[1]
            val firstPoint = selected.stroke.destination.points.first()
            val previousDonor = ProMaskPoint(
                (firstPoint.x + selected.stroke.offsetX).toFloat(),
                (firstPoint.y + selected.stroke.offsetY).toFloat()
            )
            assertNull(ProCloneDonorResample.prepare(edited.record, selected, previousDonor, edited.record.donorPixels))
            assertNull(ProCloneDonorResample.prepare(edited.record, selected,
                ProMaskPoint(.01f, .25f), edited.record.donorPixels))
            fun reviewAction(id: String) = rule.onNodeWithTag(id).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            reviewAction("pro-continuous-clone")
            reviewAction("pro-clone-resample-open")
            rule.onNodeWithText("Repair 2 · aligned donor", substring = false).performScrollTo().assertIsDisplayed()
            reviewAction("pro-clone-resample-row-${selected.id}")
            waitText("Tap a replacement donor on the original photo.")
            rule.waitUntil(15_000) { canvasPixel(.69f, .67f) == TARGET }
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                click(center + Offset(-.30f * edge, -.25f * edge))
            }
            waitText("Previewing the replacement donor.")
            rule.waitUntil(15_000) { canvasPixel(.69f, .67f) == Color.RED }
            reviewAction("pro-clone-resample-apply")
            rule.waitUntil(15_000) { work.document.value != edited.document }
            val replaced = snapshot(work)
            val replacement = replaced.record.recipe.operations[1]
            assertEquals(selected.id, replacement.id)
            assertEquals(selected.sampling, replacement.sampling)
            assertEquals(selected.stroke.destination, replacement.stroke.destination)
            assertEquals(selected.stroke.strength, replacement.stroke.strength)
            assertEquals(firstPoint, replacement.stroke.alignedDestination)
            assertEquals(.20f, replacement.stroke.donor.x, .01f)
            assertEquals(.25f, replacement.stroke.donor.y, .01f)
            assertNotEquals(selected.donor.ref.sha256, replacement.donor.ref.sha256)
            assertTrue(replacement.donor.ref.contentRevision > selected.donor.ref.contentRevision)
            assertSame(operations[0], replaced.record.recipe.operations[0])
            assertSame(operations[2], replaced.record.recipe.operations[2])
            assertEquals(edited.session.history.undo.size + 1, replaced.session.history.undo.size)
            assertEquals(edited.document, replaced.session.history.undo.last().document)
            val replacedPixels = exportPng(work, owned, chooseFormat = false)
            assertEquals(Color.RED, replacedPixels[43 * EDGE + 44])
            val changed = replacedPixels.indices.filter { replacedPixels[it] != pixels[it] }
            assertTrue(changed.isNotEmpty())
            assertTrue(changed.all { it % EDGE in 35..53 && it / EDGE in 39..47 })
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == edited.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == replaced.document }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(replaced.document, saved.content.document)
            val native = ProStore.encode(saved.content.document)
            fun repair(root: JSONObject) = root.getJSONArray("layers").getJSONObject(0).getJSONObject("authoredClone")
            assertEquals(52, JSONObject(native).getInt("version"))
            assertEquals(2, repair(JSONObject(native)).getInt("version"))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            assertNull(ProStore.decode(JSONObject(native).put("version", 51).toString()))
            val oldNested = JSONObject(native)
            repair(oldNested).put("version", 1)
            assertNull(ProStore.decode(oldNested.toString()))
            val wrongKind = JSONObject(native)
            repair(wrongKind).getJSONArray("strokes").getJSONObject(0).put("kind", "HARMONIC_FILL")
            assertNull(ProStore.decode(wrongKind.toString()))
            val wrongTarget = JSONObject(native)
            val wrongAnchor = repair(wrongTarget).getJSONArray("strokes").getJSONObject(1)
                .getJSONArray("alignedDestination")
            wrongAnchor.put(0, 1f.toRawBits())
            assertNull(ProStore.decode(wrongTarget.toString()))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == replaced.document && work.session.value.saveTarget.savedRef == saved.project
            }
            assertEquals(replaced.record.recipe.operations, snapshot(work).record.recipe.operations)
            assertArrayEquals(replacedPixels, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun sampledStackHealAtTheThreeMegapixelCapPreservesNativeTextureAndSource() {
        val size = ProPixelSize(2_000, 1_500)
        assertEquals(ProAuthoredClone.MAX_SOURCE_PIXELS, size.pixelCount)
        fun gray(value: Int) = Color.rgb(value, value, value)
        fun writeColumns(output: OutputStream, base: Int, left: Float, right: Float, foreground: Int) {
            val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(base)
                Canvas(bitmap).drawRect(left, 0f, right, size.height.toFloat(), Paint().apply { color = foreground })
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                bitmap.recycle()
            }
        }
        fun observe(stage: String) {
            val vm = Runtime.getRuntime()
            val memory = rule.activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            Log.i("GzStackHealCapacity", "stage=$stage api=${Build.VERSION.SDK_INT} pixels=${size.pixelCount} " +
                "memoryClassMb=${memory.memoryClass} heapLimitBytes=${vm.maxMemory()} " +
                "heapUsedBytes=${vm.totalMemory() - vm.freeMemory()} " +
                "nativeAllocatedBytes=${Debug.getNativeHeapAllocatedSize()}")
        }
        lateinit var donor: Uri
        lateinit var baseline: ProDocument
        withWork(useOwnedPngs = true,
            writeSource = { writeColumns(it, Color.TRANSPARENT, 1_000f, 2_000f, gray(80)) },
            beforeMount = { work, owned ->
                donor = fixturePng(work.ownedPngDir, "3mp-heal-donor", owned) {
                    writeColumns(it, gray(100), 396f, 405f, gray(200))
                }
                fun layer(uri: Uri, name: String) = ProImageGeometry.recordImport(
                    ProLayer(uri.toString(), name = name).withNewLayerId(), size)
                baseline = ProDocument(listOf(layer(donor, "Texture"), layer(work.photo, "Heal target")),
                    background = ProBackground.TRANSPARENT, canvasSize = size)
                assertTrue(ProStore.save(work.context, work.name, baseline))
                observe("setup_recycled")
            }) { work, owned ->
            val originalTarget = bytes(work.photo)
            val originalDonor = bytes(donor)
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == baseline }
            waitForEditableCanvas()

            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.openProTool("Repair")
            tag("pro-sampled-heal")
            tag("pro-clone-sample-current_and_below")
            val donorViewport = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
            canvas.performTouchInput {
                val frame = ProCanvasFrame(width.toFloat(), height.toFloat(), size.width, size.height, donorViewport)
                click(frame.screen(400.5f, 600.5f))
            }
            waitText("Drag on the photo to heal with this texture donor.")
            val before = snapshot(work)
            val strokeViewport = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
            observe("before_stroke")
            canvas.performTouchInput {
                val frame = ProCanvasFrame(width.toFloat(), height.toFloat(), size.width, size.height, strokeViewport)
                swipe(frame.screen(1_500.5f, 600.5f), frame.screen(1_500.5f, 800.5f), durationMillis = 350)
            }
            rule.waitUntil(15_000) { work.document.value.layers[1].authoredHeal != null }
            observe("stroke_published")
            val after = snapshot(work)
            val target = after.document.layers[1]
            val heal = requireNotNull(target.authoredHeal)
            val operation = heal.recipe.operations.single()
            assertEquals(ProCloneSampling.CURRENT_AND_BELOW, operation.sampling)
            assertEquals(-1_100.0, operation.stroke.offsetX * size.width, .5)
            assertEquals(size, heal.source.size)
            assertEquals(originalTarget.size.toLong(), heal.source.bytes)
            val sha = MessageDigest.getInstance("SHA-256").digest(originalTarget)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(sha, heal.source.sha256)
            assertEquals(baseline.layers[0], after.document.layers[0])
            assertEquals(baseline.layers[1], target.copy(authoredHeal = null))
            assertEquals(target.layerId, heal.target.layerId)
            assertEquals(target.nativePlacementId, heal.target.placementId)
            assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
            assertEquals(before.document, after.session.history.undo.last().document)
            assertEquals(before.session.sourceRevision, after.session.sourceRevision)

            val output = exportPngDocument(work, owned, chooseFormat = true)
            waitText("Exported 2000 × 1500.", substring = true)
            val png = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
            try {
                assertEquals(size.width, png.width)
                assertEquals(size.height, png.height)
                // Nine bright columns and sixteen base columns in the 25-pixel kernel give 136.
                // Heal adds the donor residual to the target's own 80.
                assertEquals(gray(144), png.getPixel(1_500, 700))
                assertEquals(gray(44), png.getPixel(1_506, 700))
                assertEquals(gray(80), png.getPixel(1_650, 700))
                assertEquals(gray(200), png.getPixel(400, 700))
            } finally {
                png.recycle()
            }
            assertArrayEquals(originalTarget, bytes(work.photo))
            assertArrayEquals(originalDonor, bytes(donor))
        }
    }

    @Test fun sampledHealUsesStackTextureAndKeepsTheOriginalTargetToneAfterNamedReopen() =
        withWork(sourcePixels = { IntArray(EDGE * EDGE) {
            if (it % EDGE < 32) Color.TRANSPARENT else Color.rgb(80, 80, 80)
        } }, useOwnedPngs = true) { work, owned ->
            fun gray(value: Int) = Color.rgb(value, value, value)
            fun donorPhoto(role: String, base: Int, detail: Int, transparentRight: Boolean): Uri =
                fixturePng(work.ownedPngDir, role, owned) { output ->
                    val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                    try {
                        val pixels = IntArray(EDGE * EDGE) { index ->
                            when (index % EDGE) {
                                in 15..17 -> gray(detail)
                                46 -> gray(230)
                                in 32 until EDGE -> if (transparentRight) Color.TRANSPARENT else gray(230)
                                else -> gray(base)
                            }
                        }
                        bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    } finally { bitmap.recycle() }
                }
            val lower = donorPhoto("heal-below", 100, 200, transparentRight = false)
            val upper = donorPhoto("heal-visible", 140, 115, transparentRight = true)
            val originals = listOf(lower, work.photo, upper).associateWith(::bytes)
            val size = ProPixelSize(EDGE, EDGE)
            fun layer(uri: Uri, name: String) =
                ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name).withNewLayerId(), size)
            val target = layer(work.photo, "Heal target")
            val baseline = ProDocument(listOf(layer(lower, "Lower texture"), target, layer(upper, "Upper texture")),
                background = ProBackground.TRANSPARENT, canvasSize = size)
            assertTrue(ProStore.save(work.context, work.name, baseline))
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == baseline }
            waitForEditableCanvas()

            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun chooseDonor() {
                canvas.performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    click(center + Offset((16.5f / EDGE - .5f) * edge, 0f))
                }
                waitText("Drag on the photo to heal with this texture donor.")
            }
            fun heal(from: Float, to: Float) = drawStroke(48.5f / EDGE, from / EDGE, 48.5f / EDGE, to / EDGE)
            fun reopenNamed(expected: ProDocument) {
                val entry = requireNotNull(ProStore.loadNamed(work.context, work.name))
                assertEquals(expected, entry.content.document)
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == entry.project
                }
            }

            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.openProTool("Repair")
            tag("pro-sampled-heal")
            rule.onNodeWithTag("pro-clone-sample-original").performScrollTo().assertIsSelected()
            tag("pro-clone-sample-current_and_below")
            chooseDonor()
            val before = snapshot(work)
            heal(16.5f, 26.5f)
            waitText("1 heal stroke")
            waitText("Drag on the photo to heal with this texture donor.")
            val one = snapshot(work)
            assertEquals(before.session.history.undo.size + 1, one.session.history.undo.size)
            assertEquals(baseline, one.session.history.undo.last().document)

            tag("pro-clone-sample-visible")
            chooseDonor()
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                val x = (48.5f / EDGE - .5f) * edge
                down(center + Offset(x, (40.5f / EDGE - .5f) * edge))
                moveTo(center + Offset(x, (48.5f / EDGE - .5f) * edge))
                cancel()
            }
            assertEquals(one.document, snapshot(work).document)
            assertEquals(one.session.history, snapshot(work).session.history)
            try {
                requireNotNull(resolver.openOutputStream(upper, "wt")).use {
                    it.write(originals.getValue(upper) + byteArrayOf(7))
                }
                heal(40.5f, 50.5f)
                waitText("Could not verify the sampled photo stack. This stroke was canceled.")
                assertEquals(one.document, snapshot(work).document)
                assertEquals(one.session.history, snapshot(work).session.history)
            } finally {
                requireNotNull(resolver.openOutputStream(upper, "wt")).use { it.write(originals.getValue(upper)) }
            }

            chooseDonor()
            heal(40.5f, 50.5f)
            waitText("2 heal strokes")
            val edited = snapshot(work)
            val repairedTarget = edited.document.layers[1]
            val record = requireNotNull(repairedTarget.authoredHeal)
            assertEquals(listOf(ProCloneSampling.CURRENT_AND_BELOW, ProCloneSampling.VISIBLE),
                record.recipe.operations.map { it.sampling })
            assertEquals(target, repairedTarget.copy(authoredHeal = null))
            assertEquals(baseline.layers[0], edited.document.layers[0])
            assertEquals(baseline.layers[2], edited.document.layers[2])
            assertEquals(one.session.history.undo.size + 1, edited.session.history.undo.size)
            assertEquals(one.document, edited.session.history.undo.last().document)

            val png = exportPng(work, owned, chooseFormat = true)
            fun pixel(x: Int, y: Int) = png[y * EDGE + x]
            // At the donor center the 5px averages are 160 (lower) and 125 (upper).
            // Transfer 200 - 160 or 115 - 125 onto the original target's 80.
            // The upper stripe at x46 would raise the sampled-stack target mean to 110.
            assertEquals(gray(120), pixel(48, 21))
            assertEquals(gray(70), pixel(48, 45))
            assertEquals(gray(230), pixel(46, 45))
            assertEquals(gray(80), pixel(48, 32))
            assertEquals(gray(80), pixel(60, 21))
            assertEquals(gray(115), pixel(16, 21))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == one.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == edited.document }
            option("Save project")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(edited.document, saved.content.document)
            val wire = ProStore.encode(saved.content.document)
            assertEquals(78, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 77).toString()))
            assertNull(ProStore.decode(JSONObject(ProStore.encode(baseline)).put("version", 78).toString()))

            reopenNamed(saved.content.document)
            assertEquals(record, work.document.value.layers[1].authoredHeal)
            assertArrayEquals(png, exportPng(work, owned, chooseFormat = true))
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }

            fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
            val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Heal donor group",
                listOf(node(baseline.layers[0]), node(baseline.layers[2])), opacity = .4f)
            fun tree(donorGroup: ProLayerNode.Group) = ProLayerTree(listOf(node(target), donorGroup))
            val grouped = baseline.copy(layers = listOf(target, baseline.layers[0], baseline.layers[2]),
                background = ProBackground.WHITE, layerTree = tree(group))
            val passThrough = grouped.copy(layerTree = tree(group.copy(compositing = ProGroupCompositing.PASS_THROUGH)))
            assertNull(ProCloneStackSample.prepare(passThrough, target, ProCloneSampling.VISIBLE, healing = true))
            assertTrue(ProStore.save(work.context, work.name, grouped))
            reopenNamed(grouped)
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-0")
            rule.openProTool("Repair")
            tag("pro-sampled-heal")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsNotEnabled()
            tag("pro-clone-sample-visible")
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
            chooseDonor()
            val groupBefore = snapshot(work)
            heal(16.5f, 26.5f)
            waitText("1 heal stroke")
            val groupAfter = snapshot(work)
            val healedTarget = groupAfter.document.layers.first()
            val groupRecord = requireNotNull(healedTarget.authoredHeal)
            val groupStroke = groupRecord.recipe.operations.single()
            assertEquals(ProCloneSampling.VISIBLE, groupStroke.sampling)
            assertNull(groupStroke.stroke.alignedDestination)
            assertEquals(ProAuthoredClone.basisFor(target), groupStroke.donor.ref.target)
            assertEquals(groupBefore.session.contentRevision, groupStroke.donor.ref.contentRevision)
            assertEquals(grouped, groupAfter.document.copy(
                layers = listOf(healedTarget.copy(authoredHeal = null)) + groupAfter.document.layers.drop(1)))
            assertEquals(groupBefore.session.history.undo.size + 1, groupAfter.session.history.undo.size)
            assertEquals(grouped, groupAfter.session.history.undo.last().document)

            fun assertGray(expected: Int, actual: Int) {
                assertEquals(255, Color.alpha(actual))
                for (channel in listOf(Color.red(actual), Color.green(actual), Color.blue(actual))) {
                    assertEquals(expected.toDouble(), channel.toDouble(), 1.0)
                }
            }
            // Over white, the flattened .4 group gives 199 at x16 and 209 at its two outer neighbors.
            // Donor residual 199 - 203 goes onto original tone 80, then the group covers the result with .4 of 230.
            assertGray(76, groupStroke.donor.pixel(16, 32))
            val groupedPng = exportPng(work, owned, chooseFormat = true)
            assertGray(199, groupedPng[21 * EDGE + 16])
            assertGray(209, groupedPng[21 * EDGE + 18])
            assertGray(138, groupedPng[21 * EDGE + 48])
            assertGray(140, groupedPng[32 * EDGE + 48])
            assertGray(140, groupedPng[21 * EDGE + 60])

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == grouped }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == groupAfter.document }
            option("Save project")
            waitText("Editable Pro project saved")
            val groupedWire = ProStore.encode(groupAfter.document)
            assertEquals(78, JSONObject(groupedWire).getInt("version"))
            assertEquals(groupedWire, ProStore.encode(requireNotNull(ProStore.decode(groupedWire))))
            reopenNamed(groupAfter.document)
            assertEquals(groupRecord, work.document.value.layers.first().authoredHeal)
            assertArrayEquals(groupedPng, exportPng(work, owned, chooseFormat = true))

            val childGroup = group.copy(children = baseline.layers.map(::node))
            val childScoped = baseline.copy(
                background = ProBackground.WHITE, layerTree = ProLayerTree(listOf(childGroup))
            )
            assertTrue(ProStore.save(work.context, work.name, childScoped))
            reopenNamed(childScoped)
            val beforeChildPng = exportPng(work, owned, chooseFormat = true)
            assertGray(199, beforeChildPng[21 * EDGE + 16])
            assertGray(185, beforeChildPng[21 * EDGE + 48])

            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.onNodeWithTag("pro-layer-1").assertIsSelected()
            rule.openProTool("Repair")
            tag("pro-sampled-heal")
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-current_and_below")
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsSelected()
            chooseDonor()
            val childBefore = snapshot(work)
            heal(16.5f, 26.5f)
            waitText("1 heal stroke")
            val childAfter = snapshot(work)
            val childTarget = childAfter.document.layers[1]
            val childRecord = requireNotNull(childTarget.authoredHeal)
            val childStroke = childRecord.recipe.operations.single()
            assertEquals(ProCloneSampling.CURRENT_AND_BELOW, childStroke.sampling)
            assertEquals(ProAuthoredClone.basisFor(target), childStroke.donor.ref.target)
            assertEquals(childBefore.session.contentRevision, childStroke.donor.ref.contentRevision)
            assertEquals(childScoped, childAfter.document.copy(
                layers = listOf(childAfter.document.layers[0], childTarget.copy(authoredHeal = null),
                    childAfter.document.layers[2])
            ))
            assertEquals(childBefore.session.history.undo.size + 1, childAfter.session.history.undo.size)
            assertEquals(childScoped, childAfter.session.history.undo.last().document)

            // At .4 opacity over white, the lower stripe and neighbors become 233 and 193.
            // Their five-column mean is 217. Add the residual of 16 to the original target tone 80.
            assertEquals(gray(96), childStroke.donor.pixel(16, 32))
            val afterChildPng = exportPng(work, owned, chooseFormat = false)
            assertGray(191, afterChildPng[21 * EDGE + 48])
            assertEquals(beforeChildPng[21 * EDGE + 16], afterChildPng[21 * EDGE + 16])
            assertEquals(beforeChildPng[21 * EDGE + 46], afterChildPng[21 * EDGE + 46])
            assertTrue(beforeChildPng.indices.filter { beforeChildPng[it] != afterChildPng[it] }
                .all { it % EDGE in 45..51 && it / EDGE in 13..30 })

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == childScoped }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == childAfter.document }
            option("Save project")
            waitText("Editable Pro project saved")
            val childWire = ProStore.encode(childAfter.document)
            assertEquals(78, JSONObject(childWire).getInt("version"))
            assertEquals(childAfter.document, ProStore.decode(childWire))
            reopenNamed(childAfter.document)
            assertEquals(childRecord, work.document.value.layers[1].authoredHeal)
            assertArrayEquals(afterChildPng, exportPng(work, owned, chooseFormat = true))

            waitForEditableCanvas()
            rule.openProTool("Layers")
            tag("pro-layer-1")
            rule.openProTool("Repair")
            tag("pro-sampled-heal")
            tag("pro-clone-sample-visible")
            chooseDonor()
            val beforeVisible = snapshot(work)
            heal(38.5f, 49.5f)
            waitText("2 heal strokes")
            val visibleChild = snapshot(work)
            val visibleLayer = visibleChild.document.layers[1]
            val strokes = requireNotNull(visibleLayer.authoredHeal).recipe.operations
            assertEquals(childStroke, strokes.first())
            val visible = strokes.last()
            assertEquals(ProCloneSampling.VISIBLE, visible.sampling)
            assertEquals(beforeVisible.session.contentRevision, visible.donor.ref.contentRevision)
            assertEquals(ProAuthoredClone.basisFor(target), visible.donor.ref.target)
            assertGray(76, visible.donor.pixel(16, 32))
            assertEquals(childAfter.document, visibleChild.document.copy(layers =
                listOf(visibleChild.document.layers[0], childTarget, visibleChild.document.layers[2])))
            assertEquals(beforeVisible.session.history.undo.size + 1, visibleChild.session.history.undo.size)
            val finalPng = exportPng(work, owned, chooseFormat = false)
            assertGray(183, finalPng[44 * EDGE + 48])
            assertEquals(afterChildPng[21 * EDGE + 48], finalPng[21 * EDGE + 48])
            assertNotEquals(afterChildPng[44 * EDGE + 48], finalPng[44 * EDGE + 48])
            assertTrue(finalPng.indices.filter { finalPng[it] != afterChildPng[it] }
                .all { it % EDGE in 45..51 && it / EDGE in 35..53 })
            option("Save project")
            waitText("Editable Pro project saved")
            reopenNamed(visibleChild.document)
            assertArrayEquals(finalPng, exportPng(work, owned, chooseFormat = true))
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        }

    @Test fun cloneSamplesBelowAndVisibleStacksAndResamplesTheStoredScopeAfterNamedReopen() =
        verifyFlatCloneStack(lockDonor = false)

    @Test fun visibleCloneSamplesAnOrdinaryRotatedDonorInArtboardCoordinates() =
        verifyPlacedCloneDonor(projected = false)

    @Test fun visibleCloneSamplesAPerspectiveDonorInArtboardCoordinates() =
        verifyPlacedCloneDonor(projected = true)

    @Test fun cloneSamplesARotatedDonorInsideAnIsolatedGroup() =
        verifyPlacedCloneDonor(projected = false, groupedBelow = true)

    private fun verifyPlacedCloneDonor(projected: Boolean, groupedBelow: Boolean = false) =
        withWork(sourcePixels = { IntArray(EDGE * EDGE) { index ->
            if (groupedBelow && index % EDGE < EDGE / 2) Color.TRANSPARENT else Color.GREEN
        } }, useOwnedPngs = true) { work, owned ->
            val donorSize = ProPixelSize(if (projected) 32 else 16, 32)
            val donor = fixturePng(work.ownedPngDir, "placed-visible-donor", owned) { output ->
                val bitmap = Bitmap.createBitmap(donorSize.width, donorSize.height, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = IntArray(donorSize.width * donorSize.height) { index ->
                        if (index / donorSize.width < 16) Color.BLUE else Color.CYAN
                    }
                    bitmap.setPixels(pixels, 0, donorSize.width, 0, 0, donorSize.width, donorSize.height)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                } finally { bitmap.recycle() }
            }
            val originalBytes = bytes(work.photo)
            val donorBytes = bytes(donor)
            val artboard = ProPixelSize(EDGE, EDGE)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Native Clone target").withNewLayerId(), artboard
            )
            val donorLayer = ProImageGeometry.recordImport(
                ProLayer(donor.toString(), name = "Placed donor", x = .25f, scale = .5f,
                    rotationDegrees = if (projected) 0f else 90f).withNewLayerId(), donorSize
            ).copy(advancedPrecision = if (projected) ProPrecisionTransform(perspectiveY = .25) else null)
            val initial = if (groupedBelow) {
                val donorNode = ProLayerNode.Layer(requireNotNull(donorLayer.layerId))
                val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Rotated donor group", listOf(donorNode))
                val targetNode = ProLayerNode.Layer(requireNotNull(target.layerId))
                ProDocument(listOf(donorLayer, target), background = ProBackground.WHITE, canvasSize = artboard,
                    layerTree = ProLayerTree(listOf(group, targetNode)))
            } else ProDocument(listOf(target, donorLayer), background = ProBackground.TRANSPARENT, canvasSize = artboard)
            val targetIndex = if (groupedBelow) 1 else 0
            val donorIndex = 1 - targetIndex
            val sampling = if (groupedBelow) ProCloneSampling.CURRENT_AND_BELOW else ProCloneSampling.VISIBLE
            assertTrue(ProStore.save(work.context, work.name, initial))
            fun openNamed(expected: ProDocument) {
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) { work.document.value == expected }
                waitForEditableCanvas()
            }
            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun at(png: IntArray, x: Int, y: Int) = png[y * EDGE + x]
            openNamed(initial)
            val baseline = exportPng(work, owned, chooseFormat = true)
            val donorX = if (projected) 12 else 5
            val donorY = if (projected) 38 else 32
            assertEquals(Color.CYAN, at(baseline, donorX, donorY))
            if (groupedBelow) assertEquals(Color.BLUE, at(baseline, 27, donorY))
            val outsideDonor = if (groupedBelow) Color.WHITE else Color.GREEN
            assertEquals(outsideDonor, at(baseline, 5, if (projected) 12 else 20))
            assertEquals(Color.GREEN, at(baseline, 49, 32))

            rule.openProTool("Layers")
            tag("pro-layer-$targetIndex")
            rule.openProTool("Repair")
            tag("pro-continuous-clone")
            tag(if (groupedBelow) "pro-clone-sample-current_and_below" else "pro-clone-sample-visible")
            pickDonor((donorX + .5f) / EDGE, (donorY + .5f) / EDGE)
            val before = snapshot(work)
            try {
                requireNotNull(resolver.openOutputStream(donor, "wt")).use { it.write(donorBytes + byteArrayOf(7)) }
                drawStroke(43.5f / EDGE, 32.5f / EDGE, 52.5f / EDGE, 32.5f / EDGE)
                waitText("Could not verify the sampled photo stack. This stroke was canceled.")
                assertEquals(before.document, snapshot(work).document)
                assertEquals(before.session.history, snapshot(work).session.history)
            } finally {
                requireNotNull(resolver.openOutputStream(donor, "wt")).use { it.write(donorBytes) }
            }
            pickDonor((donorX + .5f) / EDGE, (donorY + .5f) / EDGE)
            drawStroke(43.5f / EDGE, 32.5f / EDGE, 52.5f / EDGE, 32.5f / EDGE)
            waitText("1 clone stroke")
            val authored = snapshot(work).document
            val stroke = requireNotNull(authored.layers[targetIndex].authoredClone).recipe.operations.single()
            assertEquals(sampling, stroke.sampling)
            if (groupedBelow) {
                assertEquals(ProAuthoredClone.basisFor(target), stroke.donor.ref.target)
                assertEquals(initial.layerTree, authored.layerTree)
            }
            val region = stroke.donor.ref.region
            val expectedDonor = IntArray(region.width * region.height) { index ->
                at(baseline, region.left + index % region.width, region.top + index / region.width)
            }
            assertTrue(expectedDonor.any { it == Color.CYAN })
            assertArrayEquals(expectedDonor, stroke.donor.copyPixels())
            assertEquals(donorLayer, authored.layers[donorIndex])
            val output = exportPng(work, owned, chooseFormat = false)
            assertEquals(Color.CYAN, at(output, 49, 32))
            assertEquals(Color.CYAN, at(output, donorX, donorY))
            assertEquals(Color.GREEN, at(output, 49, 24))

            option("Save project")
            waitText("Editable Pro project saved")
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(authored)
            assertArrayEquals(output, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(originalBytes, bytes(work.photo))
            assertArrayEquals(donorBytes, bytes(donor))
        }

    @Test fun nativeFlatStackLockKeepsBothCloneSamplingScopesThroughNamedReopen() =
        verifyFlatCloneStack(lockDonor = true)

    private fun verifyFlatCloneStack(lockDonor: Boolean) =
        withWork(sourcePixels = { IntArray(EDGE * EDGE) {
            if (it % EDGE < 32) Color.TRANSPARENT else Color.GREEN
        } }, useOwnedPngs = true) { work, owned ->
            fun pngSource(role: String, width: Int, pixel: (Int) -> Int): Uri =
                fixturePng(work.ownedPngDir, role, owned) { output ->
                    val bitmap = Bitmap.createBitmap(width, EDGE, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.setPixels(IntArray(width * EDGE) { pixel(it / width) }, 0, width, 0, 0, width, EDGE)
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    } finally { bitmap.recycle() }
                }
            val below = pngSource("below", EDGE) { when {
                it >= 56 -> Color.TRANSPARENT
                it < 32 -> Color.RED
                else -> Color.YELLOW
            } }
            val above = pngSource("above", 32) { when {
                it >= 56 -> Color.TRANSPARENT
                it < 32 -> Color.BLUE
                else -> Color.CYAN
            } }
            val originals = listOf(work.photo, below, above).associateWith(::bytes)
            val canvasSize = ProPixelSize(EDGE, EDGE)
            fun layer(uri: Uri, name: String, size: ProPixelSize, x: Float = .5f): ProLayer =
                ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x).withNewLayerId(), size)
            val target = layer(work.photo, "Clone target", canvasSize)
            val baseline = ProDocument(
                listOf(layer(below, "Lower donor", canvasSize), target,
                    layer(above, "Upper donor", ProPixelSize(32, EDGE), x = .25f)),
                background = ProBackground.TRANSPARENT, canvasSize = canvasSize
            )
            assertTrue(ProStore.save(work.context, work.name, baseline))
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == baseline }

            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun openTargetClone() {
                waitForEditableCanvas()
                rule.openProTool("Layers")
                tag("pro-layer-1")
                rule.openProTool("Repair")
                tag("pro-continuous-clone")
            }
            fun record() = requireNotNull(work.document.value.layers[1].authoredClone)
            fun tapDonor(x: Int, y: Int) {
                canvas.performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    click(center + Offset(((x + .5f) / EDGE - .5f) * edge, ((y + .5f) / EDGE - .5f) * edge))
                }
            }
            fun at(png: IntArray, x: Int, y: Int) = png[y * EDGE + x]
            val nativeTree = if (lockDonor) {
                val donorId = requireNotNull(baseline.layers[0].layerId)
                waitForEditableCanvas()
                rule.openProTool("Layers")
                tag("pro-layer-0")
                tag("pro-layer-lock")
                rule.waitUntil(15_000) { work.document.value.layerTree?.node(donorId)?.locked == true }
                requireNotNull(snapshot(work).document.layerTree).also { tree ->
                    assertEquals(baseline.layers.map { it.layerId }, tree.paintOrder)
                    assertEquals(baseline.layers, snapshot(work).document.layers)
                    assertFalse(tree.canEdit(donorId))
                    assertTrue(tree.canEdit(requireNotNull(target.layerId)))
                }
            } else null
            openTargetClone()
            rule.onNodeWithTag("pro-clone-sample-original").assertIsSelected()
            tag("pro-clone-sample-current_and_below")
            val beforeTransparent = snapshot(work)
            pickDonor(16.5f / EDGE, 60.5f / EDGE)
            drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
            waitText("Choose a fully opaque donor area in the sampled stack.")
            assertEquals(beforeTransparent.document, snapshot(work).document)
            assertEquals(beforeTransparent.session.history, snapshot(work).session.history)
            pickDonor(16.5f / EDGE, 16.5f / EDGE)
            drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
            waitText("1 clone stroke")

            tag("pro-clone-sample-visible")
            pickDonor(16.5f / EDGE, 16.5f / EDGE)
            val beforeDenied = snapshot(work)
            try {
                requireNotNull(resolver.openOutputStream(above, "wt")).use {
                    it.write(originals.getValue(above) + byteArrayOf(7))
                }
                drawStroke(42.5f / EDGE, 44.5f / EDGE, 52.5f / EDGE, 44.5f / EDGE)
                waitText("Could not verify the sampled photo stack. This stroke was canceled.")
                assertEquals(beforeDenied.document, snapshot(work).document)
                assertEquals(beforeDenied.session.history, snapshot(work).session.history)
            } finally {
                requireNotNull(resolver.openOutputStream(above, "wt")).use { it.write(originals.getValue(above)) }
            }
            pickDonor(16.5f / EDGE, 16.5f / EDGE)
            drawStroke(42.5f / EDGE, 44.5f / EDGE, 52.5f / EDGE, 44.5f / EDGE)
            waitText("2 clone strokes")
            val captured = snapshot(work)
            val (lowerRepair, visibleRepair) = record().recipe.operations
            assertEquals(listOf(ProCloneSampling.CURRENT_AND_BELOW, ProCloneSampling.VISIBLE),
                record().recipe.operations.map { it.sampling })
            assertTrue(lowerRepair.donor.copyPixels().all { it == Color.RED })
            assertTrue(visibleRepair.donor.copyPixels().all { it == Color.BLUE })
            assertEquals(listOf(baseline.layers[0], baseline.layers[2]),
                listOf(captured.document.layers[0], captured.document.layers[2]))
            assertEquals(target, captured.document.layers[1].copy(authoredClone = null))
            assertEquals(nativeTree, captured.document.layerTree)
            assertEquals(beforeDenied.session.history.undo.size + 1, captured.session.history.undo.size)
            val png = exportPng(work, owned, chooseFormat = true)
            assertEquals(Color.RED, at(png, 49, 20))
            assertEquals(Color.BLUE, at(png, 49, 44))
            assertEquals(Color.GREEN, at(png, 49, 32))
            assertEquals(Color.CYAN, at(png, 16, 44))

            option("Save project")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(captured.document, saved.content.document)
            val wire = ProStore.encode(saved.content.document)
            assertEquals(75, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 74).toString()))
            val foreign = JSONObject(wire)
            foreign.getJSONArray("layers").getJSONObject(1).getJSONObject("authoredClone")
                .getJSONArray("strokes").getJSONObject(0).put("sampling", "ORIGINAL")
            assertNull(ProStore.decode(foreign.toString()))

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
            if (lockDonor) {
                assertEquals(nativeTree, snapshot(work).document.layerTree)
                assertArrayEquals(png, exportPng(work, owned, chooseFormat = true))
                for ((uri, original) in originals) assertArrayEquals(original, bytes(uri))
                return@withWork
            }
            openTargetClone()
            val beforeResample = snapshot(work)
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-${lowerRepair.id}")
            waitText("Sample from · Current and below")
            waitText("Tap a replacement donor in the sampled stack.")
            rule.waitUntil(15_000) { canvasPixel(.25f, .7f) == Color.YELLOW }
            tapDonor(16, 44)
            waitText("Previewing the replacement donor.")
            assertEquals(beforeResample.document, snapshot(work).document)
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            val revised = snapshot(work)
            val (resampled, kept) = record().recipe.operations
            assertEquals(lowerRepair.id, resampled.id)
            assertEquals(ProCloneSampling.CURRENT_AND_BELOW, resampled.sampling)
            assertEquals(lowerRepair.stroke.destination, resampled.stroke.destination)
            assertTrue(resampled.donor.copyPixels().all { it == Color.YELLOW })
            assertEquals(visibleRepair, kept)
            assertEquals(beforeResample.session.history.undo.size + 1, revised.session.history.undo.size)
            assertEquals(captured.document, revised.session.history.undo.last().document)
            val changed = exportPng(work, owned, chooseFormat = true)
            assertEquals(Color.YELLOW, at(changed, 49, 20))
            assertEquals(Color.BLUE, at(changed, 49, 44))
            assertEquals(Color.GREEN, at(changed, 49, 32))
            assertTrue(png.indices.filter { png[it] != changed[it] }
                .all { it % EDGE in 39..58 && it / EDGE in 17..23 })
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == captured.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == revised.document }

            openTargetClone()
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-${visibleRepair.id}")
            waitText("Sample from · Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            rule.waitUntil(15_000) { canvasPixel(.25f, .7f) == Color.CYAN }
            tapDonor(16, 44)
            waitText("Previewing the replacement donor.")
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            val bothResampled = snapshot(work)
            assertEquals(revised.session.history.undo.size + 1, bothResampled.session.history.undo.size)
            assertEquals(resampled, record().recipe.operations.first())
            val resampledVisible = record().recipe.operations.last()
            assertEquals(visibleRepair.id, resampledVisible.id)
            assertEquals(ProCloneSampling.VISIBLE, resampledVisible.sampling)
            assertTrue(resampledVisible.donor.copyPixels().all { it == Color.CYAN })
            val result = exportPng(work, owned, chooseFormat = false)
            assertEquals(Color.YELLOW, at(result, 49, 20))
            assertEquals(Color.CYAN, at(result, 49, 44))
            assertEquals(Color.GREEN, at(result, 49, 32))

            val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Current and below group",
                baseline.layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }, opacity = .4f)
            val grouped = baseline.copy(background = ProBackground.WHITE, layerTree = ProLayerTree(listOf(group)))
            val groupPlan = requireNotNull(ProCloneStackSample.prepare(grouped, target, ProCloneSampling.CURRENT_AND_BELOW))
                .verify(work.context) {}
            assertEquals(grouped.layers.take(2).map { it.layerId }, groupPlan.document.layers.map { it.layerId })
            assertTrue(groupPlan.ownsGraph(grouped, target))
            assertFalse(groupPlan.ownsGraph(grouped.copy(
                layerTree = ProLayerTree(listOf(group.copy(opacity = .6f)))
            ), target))

            fun reopenGroupCapture(expected: ProDocument) {
                val savedGroup = requireNotNull(ProStore.loadNamed(work.context, work.name))
                assertEquals(expected, savedGroup.content.document)
                rule.runOnIdle {
                    work.document.value = ProDocument()
                    work.session.value = ProWorkspaceSession()
                    work.generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef == savedGroup.project
                }
            }

            assertTrue(ProStore.save(work.context, work.name, grouped))
            reopenGroupCapture(grouped)
            val groupedBefore = exportPng(work, owned, chooseFormat = true)
            // The upper sibling makes the tapped area blue over white in the full composition.
            assertTrue(groupColor(at(groupedBefore, 16, 16), 153, 153, 255))
            assertTrue(groupColor(at(groupedBefore, 49, 20), 153, 255, 153))
            openTargetClone()
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
            tag("pro-clone-sample-current_and_below")
            rule.onNodeWithTag("pro-clone-donor-aligned").assertIsEnabled()
            rule.onNodeWithTag("pro-clone-donor-fixed").assertIsSelected()
            pickDonor(16.5f / EDGE, 16.5f / EDGE)

            rule.openProTool("Layers")
            tag("pro-layer-2")
            rule.onNodeWithTag("pro-layer-2").assertIsSelected()
            tag("pro-layer-1")
            rule.onNodeWithTag("pro-layer-1").assertIsSelected()
            rule.openProTool("Repair")
            tag("pro-continuous-clone")
            tag("pro-clone-sample-current_and_below")
            val beforeStale = snapshot(work)
            drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
            waitText("Tap the original photo to set a donor first.")
            assertEquals(beforeStale.document, snapshot(work).document)
            assertEquals(beforeStale.session.history, snapshot(work).session.history)

            pickDonor(16.5f / EDGE, 16.5f / EDGE)
            drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
            waitText("1 clone stroke")
            val groupedCapture = snapshot(work)
            val groupOperation = record().recipe.operations.single()
            assertEquals(ProCloneSampling.CURRENT_AND_BELOW, groupOperation.sampling)
            assertEquals(ProAuthoredClone.basisFor(target), groupOperation.donor.ref.target)
            assertEquals(beforeStale.session.contentRevision, groupOperation.donor.ref.contentRevision)
            assertTrue(groupOperation.donor.copyPixels().all { groupColor(it, 255, 153, 153) })
            assertEquals(grouped, groupedCapture.document.copy(layers = listOf(
                groupedCapture.document.layers[0], groupedCapture.document.layers[1].copy(authoredClone = null),
                groupedCapture.document.layers[2]
            )))
            assertEquals(beforeStale.session.history.undo.size + 1, groupedCapture.session.history.undo.size)
            assertEquals(grouped, groupedCapture.session.history.undo.last().document)
            val groupedAfter = exportPng(work, owned, chooseFormat = false)
            // The red donor was captured through .4 group opacity and is drawn through it at the destination.
            assertTrue(groupColor(at(groupedAfter, 49, 20), 255, 214, 214))
            assertTrue(groupedAfter.indices.filter { groupedAfter[it] != groupedBefore[it] }
                .all { it % EDGE in 39..58 && it / EDGE in 17..23 })

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == grouped }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == groupedCapture.document }
            option("Save project")
            waitText("Editable Pro project saved")
            val groupWire = ProStore.encode(groupedCapture.document)
            assertEquals(75, JSONObject(groupWire).getInt("version"))
            assertEquals(groupedCapture.document, ProStore.decode(groupWire))
            reopenGroupCapture(groupedCapture.document)
            assertEquals(groupOperation, record().recipe.operations.single())
            assertArrayEquals(groupedAfter, exportPng(work, owned, chooseFormat = true))
            originals.forEach { (uri, content) -> assertArrayEquals(content, bytes(uri)) }
            verifyNestedCurrentAndBelow(work, owned, baseline, ::pngSource, ::reopenGroupCapture)
        }

    private fun groupColor(pixel: Int, red: Int, green: Int, blue: Int) =
        Color.alpha(pixel) == 255 && Color.red(pixel) in (red - 1)..(red + 1) &&
            Color.green(pixel) in (green - 1)..(green + 1) && Color.blue(pixel) in (blue - 1)..(blue + 1)

    private fun verifyNestedCurrentAndBelow(
        work: Work, owned: MutableList<Uri>, baseline: ProDocument,
        pngSource: (String, Int, (Int) -> Int) -> Uri, reopen: (ProDocument) -> Unit
    ) {
        val size = requireNotNull(baseline.canvasSize)
        val (innerLower, target, innerUpper) = baseline.layers
        fun photo(name: String, width: Int, rows: (Int) -> Int): ProLayer {
            val uri = pngSource(name, width, rows)
            val x = if (width == EDGE) .5f else .25f
            return ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x).withNewLayerId(),
                ProPixelSize(width, EDGE))
        }
        fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
        val rootLower = photo("Root lower", EDGE) { Color.YELLOW }
        val outerLower = photo("Outer lower", EDGE) { Color.BLUE }
        val outerUpper = photo("Outer upper", EDGE / 2) { if (it < 40) Color.MAGENTA else Color.TRANSPARENT }
        val rootUpper = photo("Root upper", EDGE / 2) { if (it < 24) Color.CYAN else Color.TRANSPARENT }
        val inner = ProLayerNode.Group(UUID.randomUUID().toString(), "Inner",
            listOf(node(innerLower), node(target), node(innerUpper)), opacity = .5f)
        val outer = ProLayerNode.Group(UUID.randomUUID().toString(), "Outer",
            listOf(node(outerLower), inner, node(outerUpper)), opacity = .5f)
        fun tree(owner: ProLayerNode.Group) = ProLayerTree(listOf(node(rootLower),
            outer.copy(children = listOf(node(outerLower), owner, node(outerUpper))), node(rootUpper)))
        val layers = listOf(rootLower, outerLower, innerLower, target, innerUpper, outerUpper, rootUpper)
        val nested = baseline.copy(layers = layers, layerTree = tree(inner))
        val originals = layers.map { Uri.parse(it.uri) }.associateWith(::bytes)
        val sampling = ProCloneSampling.CURRENT_AND_BELOW
        val donor = requireNotNull(ProCloneStackSample.prepare(nested, target, sampling)).verify(work.context) {}
        val innerPrefix = inner.copy(children = listOf(node(innerLower), node(target)))
        assertEquals(ProLayerTree(listOf(node(rootLower), outer.copy(children = listOf(node(outerLower), innerPrefix)))),
            donor.document.layerTree)
        assertEquals(layers.take(4).map { it.layerId }, donor.document.layers.map { it.layerId })
        for (layer in donor.document.layers) {
            val payload = originals.getValue(Uri.parse(layer.uri))
            val sha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
            assertEquals(ProMaskSourceRef(sha, payload.size.toLong(), requireNotNull(layer.sourceSize)), layer.originalIdentity)
        }
        val healDonor = requireNotNull(ProCloneStackSample.prepare(nested, target, sampling, healing = true))
            .verify(work.context) {}
        assertEquals(donor.document, healDonor.document)
        assertTrue(donor.ownsGraph(nested, target))
        assertFalse(donor.ownsGraph(nested.copy(layerTree = tree(inner.copy(opacity = .75f))), target))
        assertEquals(sampling, donor.sampling)
        val visibleDonor = requireNotNull(ProCloneStackSample.prepare(nested, target, ProCloneSampling.VISIBLE))
            .verify(work.context) {}
        assertEquals(nested.layerTree, visibleDonor.document.layerTree)
        assertEquals(layers.map { it.layerId }, visibleDonor.document.layers.map { it.layerId })
        assertTrue(visibleDonor.ownsGraph(nested, target))
        assertFalse(visibleDonor.ownsGraph(nested.copy(layerTree = tree(inner.copy(opacity = .75f))), target))
        // Target-ancestor composition masks are now sampled; the other nested graph guards remain.
        val masked = nested.copy(layerTree = tree(inner.copy(
            mask = ProGroupMask(UUID.randomUUID().toString(), inner.id, size))))
        for (scope in listOf(sampling, ProCloneSampling.VISIBLE)) for (healing in listOf(false, true)) {
            val maskedDonor = requireNotNull(ProCloneStackSample.prepare(masked, target, scope, healing))
                .verify(work.context) {}
            assertTrue(maskedDonor.ownsGraph(masked, target))
            assertFalse(maskedDonor.ownsGraph(nested, target))
            assertNotNull((maskedDonor.document.layerTree?.node(inner.id) as? ProLayerNode.Group)?.mask)
        }
        val effect = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, inner.id),
            listOf(ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT),
                ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.THRESHOLD, amount = .65f)))
        val outerEffect = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, outer.id),
            listOf(ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)))
        fun effectedTree(innerStack: ProEffectStack, outerStack: ProEffectStack) = ProLayerTree(listOf(
            node(rootLower), outer.copy(effectStack = outerStack, children = listOf(node(outerLower),
                inner.copy(effectStack = innerStack), node(outerUpper))), node(rootUpper)))
        val effected = nested.copy(layerTree = effectedTree(effect, outerEffect))
        for (scope in listOf(sampling, ProCloneSampling.VISIBLE)) for (healing in listOf(false, true)) {
            val effectDonor = requireNotNull(ProCloneStackSample.prepare(effected, target, scope, healing))
                .verify(work.context) {}
            assertTrue(effectDonor.ownsGraph(effected, target))
            assertFalse(effectDonor.ownsGraph(nested, target))
            assertEquals(effect, (effectDonor.document.layerTree?.node(inner.id) as? ProLayerNode.Group)?.effectStack)
            assertEquals(outerEffect, (effectDonor.document.layerTree?.node(outer.id) as? ProLayerNode.Group)?.effectStack)
            val reordered = ProEffectStack(effect.owner, effect.effects.reversed())
            assertFalse(effectDonor.ownsGraph(effected.copy(layerTree = effectedTree(reordered, outerEffect)), target))
            val spatial = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.NONE, groupInsetBevel = true)
            for (denied in listOf(spatial, spatial.copy(enabled = false), spatial.copy(strength = 0))) {
                val deniedOuter = ProEffectStack(outerEffect.owner, outerEffect.effects + denied)
                assertNull(ProCloneStackSample.prepare(effected.copy(layerTree = effectedTree(effect, deniedOuter)),
                    target, scope, healing))
            }
        }
        val lowerBranch = ProLayerNode.Group(UUID.randomUUID().toString(), "Other nested group", listOf(node(innerLower)))
        val clipped = node(target).copy(clippingBase = innerLower.layerId)
        for (unsupported in listOf(inner.copy(locked = true), inner.copy(visible = false), inner.copy(opacity = 0f),
                inner.copy(compositing = ProGroupCompositing.PASS_THROUGH),
                inner.copy(children = listOf(node(innerLower), clipped, node(innerUpper))),
                inner.copy(children = listOf(lowerBranch, node(target), node(innerUpper))))) {
            val unsupportedDocument = nested.copy(layerTree = tree(unsupported))
            assertNull(ProCloneStackSample.prepare(unsupportedDocument, target, sampling))
            assertNull(ProCloneStackSample.prepare(unsupportedDocument, target, ProCloneSampling.VISIBLE))
        }
        verifyNestedSamplingLimits(work.photo)

        assertTrue(ProStore.save(work.context, work.name, nested))
        reopen(nested)
        val previous = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.CYAN, previous[16 * EDGE + 16])
        assertTrue(groupColor(previous[28 * EDGE + 16], 255, 127, 128))
        assertTrue(groupColor(previous[44 * EDGE + 16], 127, 191, 128))
        assertTrue(groupColor(previous[20 * EDGE + 49], 127, 191, 64))
        waitForEditableCanvas()
        rule.selectProLayer(target.name)
        rule.openProTool("Repair")
        fun tag(value: String) = rule.onNodeWithTag(value).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        tag("pro-continuous-clone")
        rule.onNodeWithTag("pro-clone-sample-visible").assertIsEnabled()
        tag("pro-clone-sample-current_and_below")
        rule.onNodeWithTag("pro-clone-donor-aligned").assertIsEnabled()
        rule.onNodeWithTag("pro-clone-donor-fixed").assertIsSelected()
        pickDonor(16.5f / EDGE, 16.5f / EDGE)
        val before = snapshot(work)
        val lowerUri = Uri.parse(outerLower.uri)
        try {
            requireNotNull(resolver.openOutputStream(lowerUri, "wt")).use { it.write(originals.getValue(lowerUri) + byteArrayOf(7)) }
            drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
            waitText("Could not verify the sampled photo stack. This stroke was canceled.")
            assertEquals(before.document, snapshot(work).document)
            assertEquals(before.session.history, snapshot(work).session.history)
        } finally {
            requireNotNull(resolver.openOutputStream(lowerUri, "wt")).use { it.write(originals.getValue(lowerUri)) }
        }
        pickDonor(16.5f / EDGE, 16.5f / EDGE)
        drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
        waitText("1 clone stroke")
        val captured = snapshot(work)
        val editedTarget = captured.document.layers[3]
        val operation = requireNotNull(editedTarget.authoredClone).recipe.operations.single()
        assertEquals(sampling, operation.sampling)
        assertEquals(before.session.contentRevision, operation.donor.ref.contentRevision)
        assertEquals(ProAuthoredClone.basisFor(target), operation.donor.ref.target)
        // Red through the inner half-opacity group over blue, then through the outer group over yellow.
        assertTrue(operation.donor.copyPixels().all { groupColor(it, 191, 127, 64) })
        assertEquals(target, editedTarget.copy(authoredClone = null))
        assertEquals(nested.copy(layers = layers.toMutableList().also { it[3] = editedTarget }), captured.document)
        assertEquals(before.session.contentRevision + 1, captured.session.contentRevision)
        assertEquals(before.session.sourceRevision, captured.session.sourceRevision)
        assertEquals(before.session.saveTarget, captured.session.saveTarget)
        assertEquals(3, captured.session.selectedLayer)
        assertEquals(before.session.history.undo.size + 1, captured.session.history.undo.size)
        assertEquals(nested, captured.session.history.undo.last().document)
        val painted = exportPng(work, owned, chooseFormat = false)
        assertTrue(groupColor(painted[20 * EDGE + 49], 175, 159, 80))
        assertTrue(painted.indices.filter { painted[it] != previous[it] }.all { it % EDGE in 39..58 && it / EDGE in 17..23 })
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == nested }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == captured.document }
        option("Save project")
        waitText("Editable Pro project saved")
        val wire = ProStore.encode(captured.document)
        assertEquals(75, JSONObject(wire).getInt("version"))
        assertEquals(captured.document, ProStore.decode(wire))
        reopen(captured.document)
        assertArrayEquals(painted, exportPng(work, owned, chooseFormat = true))

        waitForEditableCanvas()
        rule.selectProLayer(target.name)
        rule.openProTool("Repair")
        tag("pro-continuous-clone")
        tag("pro-clone-sample-visible")
        pickDonor(16.5f / EDGE, 16.5f / EDGE)
        val beforeVisible = snapshot(work)
        drawStroke(42.5f / EDGE, 44.5f / EDGE, 52.5f / EDGE, 44.5f / EDGE)
        waitText("2 clone strokes")
        val capturedVisible = snapshot(work)
        val visibleTarget = capturedVisible.document.layers[3]
        val operations = requireNotNull(visibleTarget.authoredClone).recipe.operations
        assertEquals(operation, operations.first())
        val visible = operations.last()
        assertEquals(ProCloneSampling.VISIBLE, visible.sampling)
        assertEquals(beforeVisible.session.contentRevision, visible.donor.ref.contentRevision)
        assertEquals(ProAuthoredClone.basisFor(target), visible.donor.ref.target)
        assertTrue(visible.donor.copyPixels().all { it == Color.CYAN })
        assertEquals(captured.document, capturedVisible.document.copy(layers =
            capturedVisible.document.layers.toMutableList().also { it[3] = editedTarget }))
        assertEquals(beforeVisible.session.history.undo.size + 1, capturedVisible.session.history.undo.size)
        assertEquals(captured.document, capturedVisible.session.history.undo.last().document)
        val visiblePixels = exportPng(work, owned, chooseFormat = false)
        assertTrue(groupColor(visiblePixels[44 * EDGE + 49], 127, 191, 128))
        assertTrue(visiblePixels.indices.filter { visiblePixels[it] != painted[it] }
            .all { it % EDGE in 39..58 && it / EDGE in 41..47 })
        assertNotEquals(painted[44 * EDGE + 49], visiblePixels[44 * EDGE + 49])
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == captured.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == capturedVisible.document }
        option("Save project")
        waitText("Editable Pro project saved")
        reopen(capturedVisible.document)
        assertArrayEquals(visiblePixels, exportPng(work, owned, chooseFormat = true))
        originals.forEach { (uri, payload) -> assertArrayEquals(payload, bytes(uri)) }
    }

    private fun verifyNestedSamplingLimits(uri: Uri) {
        // Admission reads metadata. Two 1700px-square groups need 23.1 MB of scratch, three need 34.7 MB.
        val size = ProPixelSize(1700, 1700)
        fun plan(count: Int, depth: Int): ProCloneStackSample? {
            val layers = List(count) { ProImageGeometry.recordImport(ProLayer(uri.toString()).withNewLayerId(), size) }
            var nodes: List<ProLayerNode> = layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }
            repeat(depth) { nodes = listOf(ProLayerNode.Group(UUID.randomUUID().toString(), "Group", nodes)) }
            val document = ProDocument(layers, canvasSize = size, layerTree = ProLayerTree(nodes))
            return ProCloneStackSample.prepare(document, layers.last(), ProCloneSampling.CURRENT_AND_BELOW)
        }
        assertNotNull(plan(4, 2))
        assertNull(plan(5, 2)) // 14.45 million participant pixels exceeds the 12-million-pixel limit.
        assertNull(plan(1, 3)) // Exceeds the renderer's 32 MiB scratch limit with only one photo.
    }

    @Test fun rootPhotoClonesCurrentAndBelowFromAnIsolatedDonorGroup() =
        withWork(sourcePixels = { IntArray(EDGE * EDGE) { index ->
            if (index % EDGE < EDGE / 2) Color.TRANSPARENT else Color.GREEN
        } }, useOwnedPngs = true) { work, owned ->
            val size = ProPixelSize(EDGE, EDGE)
            val donorSize = ProPixelSize(EDGE / 2, EDGE)
            fun contributor(role: String, color: Int): ProLayer {
                val uri = fixturePng(work.ownedPngDir, role, owned) { out ->
                    val bitmap = Bitmap.createBitmap(donorSize.width, donorSize.height, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(color)
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                    } finally {
                        bitmap.recycle()
                    }
                }
                return ProImageGeometry.recordImport(
                    ProLayer(uri.toString(), name = role, x = .25f).withNewLayerId(), donorSize
                )
            }
            val member = contributor("Red donor group photo", Color.RED)
            val above = contributor("Blue upper photo", Color.BLUE)
            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Root Clone target").withNewLayerId(), size
            )
            fun node(layer: ProLayer) = ProLayerNode.Layer(requireNotNull(layer.layerId))
            val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Lower isolated donor",
                listOf(node(member)), opacity = .4f)
            val baseline = ProDocument(listOf(member, target, above), background = ProBackground.WHITE,
                canvasSize = size, layerTree = ProLayerTree(listOf(group, node(target), node(above))))
            val originals = baseline.layers.map { Uri.parse(it.uri) }.associateWith(::bytes)
            assertTrue(ProStore.save(work.context, work.name, baseline))

            fun openNamed(expected: ProDocument) {
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
                }
                waitForEditableCanvas()
            }
            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }

            openNamed(baseline)
            val originalPng = exportPng(work, owned, chooseFormat = true)
            assertEquals(Color.BLUE, originalPng[16 * EDGE + 16])
            assertEquals(Color.GREEN, originalPng[20 * EDGE + 49])
            rule.selectProLayer(target.name)
            rule.openProTool("Repair")
            tag("pro-continuous-clone")
            tag("pro-clone-sample-current_and_below")
            val before = snapshot(work)
            pickDonor(16.5f / EDGE, 16.5f / EDGE)
            val donorUri = Uri.parse(member.uri)
            val originalDonor = originals.getValue(donorUri)
            try {
                requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originalDonor + byteArrayOf(7)) }
                drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
                waitText("Could not verify the sampled photo stack. This stroke was canceled.")
                assertEquals(before.document, snapshot(work).document)
                assertEquals(before.session.history, snapshot(work).session.history)
            } finally {
                requireNotNull(resolver.openOutputStream(donorUri, "wt")).use { it.write(originalDonor) }
            }
            pickDonor(16.5f / EDGE, 16.5f / EDGE)
            drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
            waitText("1 clone stroke")
            val captured = snapshot(work)
            val changed = captured.document.layers[1]
            val operation = requireNotNull(changed.authoredClone).recipe.operations.single()
            assertEquals(ProCloneSampling.CURRENT_AND_BELOW, operation.sampling)
            assertEquals(ProAuthoredClone.basisFor(target), operation.donor.ref.target)
            assertEquals(before.session.contentRevision, operation.donor.ref.contentRevision)
            // The opaque red group contributes .4 over white. The upper blue photo is outside the donor scope.
            assertTrue(operation.donor.copyPixels().all { groupColor(it, 255, 153, 153) })
            assertEquals(baseline, captured.document.copy(layers = listOf(member, changed.copy(authoredClone = null), above)))
            assertEquals(before.session.history.undo.size + 1, captured.session.history.undo.size)
            assertEquals(baseline, captured.session.history.undo.last().document)
            val output = exportPng(work, owned, chooseFormat = false)
            assertTrue(groupColor(output[20 * EDGE + 49], 255, 153, 153))
            assertEquals(Color.BLUE, output[16 * EDGE + 16])
            assertTrue(output.indices.filter { output[it] != originalPng[it] }
                .all { it % EDGE in 39..58 && it / EDGE in 17..23 })
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == baseline }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == captured.document }

            option("Save project")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(captured.document, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(captured.document)
            assertArrayEquals(output, exportPng(work, owned, chooseFormat = true))
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        }

    @Test fun visibleIsolatedGroupSuppliesOwnedCloneDonorsThroughNamedReopenAndResampling() =
        withWork(sourcePixels = { IntArray(EDGE * EDGE) { Color.RED } }, useOwnedPngs = true) { work, owned ->
            val canvasSize = ProPixelSize(EDGE, EDGE)
            val memberSize = ProPixelSize(EDGE / 2, EDGE)
            fun photo(role: String, pixelAtRow: (Int) -> Int): Uri =
                fixturePng(work.ownedPngDir, role, owned) { output ->
                    val bitmap = Bitmap.createBitmap(memberSize.width, memberSize.height, Bitmap.Config.ARGB_8888)
                    try {
                        val pixels = IntArray(memberSize.width * memberSize.height) { pixelAtRow(it / memberSize.width) }
                        bitmap.setPixels(pixels, 0, memberSize.width, 0, 0, memberSize.width, memberSize.height)
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    } finally { bitmap.recycle() }
                }
            fun layer(uri: Uri, name: String, size: ProPixelSize, x: Float) =
                ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x).withNewLayerId(), size)
            val lowerUri = photo("group-lower") { Color.CYAN }
            val upperUri = photo("group-upper") { if (it < 32) Color.BLUE else Color.TRANSPARENT }
            val originals = listOf(work.photo, lowerUri, upperUri).associateWith(::bytes)
            val target = layer(work.photo, "Clone target", canvasSize, .5f)
            val lower = layer(lowerUri, "Lower group photo", memberSize, .25f)
            val upper = layer(upperUri, "Upper group photo", memberSize, .25f)
            val targetNode = ProLayerNode.Layer(requireNotNull(target.layerId))
            val group = ProLayerNode.Group(UUID.randomUUID().toString(), "Isolated donor group",
                listOf(ProLayerNode.Layer(requireNotNull(lower.layerId)), ProLayerNode.Layer(requireNotNull(upper.layerId))),
                opacity = .4f)
            fun tree(groupNode: ProLayerNode.Group) = ProLayerTree(listOf(targetNode, groupNode))
            val baseline = ProDocument(listOf(target, lower, upper), background = ProBackground.TRANSPARENT,
                canvasSize = canvasSize, layerTree = tree(group))

            val armed = requireNotNull(ProCloneStackSample.prepare(baseline, target, ProCloneSampling.VISIBLE))
                .verify(work.context) {}
            assertTrue(armed.ownsGraph(baseline, target))
            assertFalse(armed.ownsGraph(baseline.copy(layerTree = tree(group.copy(opacity = .6f))), target))
            assertNotNull(ProCloneStackSample.prepare(baseline, lower, ProCloneSampling.VISIBLE))
            val passThrough = baseline.copy(layerTree = tree(group.copy(compositing = ProGroupCompositing.PASS_THROUGH)))
            assertNull(ProCloneStackSample.prepare(passThrough, target, ProCloneSampling.VISIBLE))
            assertTrue(ProStore.save(work.context, work.name, baseline))
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == baseline }

            fun tag(id: String) = rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun openTargetClone() {
                waitForEditableCanvas()
                rule.openProTool("Layers")
                tag("pro-layer-0")
                rule.openProTool("Repair")
                tag("pro-continuous-clone")
            }
            fun operation() = requireNotNull(work.document.value.layers.first().authoredClone).recipe.operations.single()
            fun assertOwned(document: ProDocument) {
                assertEquals(baseline.layerTree, document.layerTree)
                assertEquals(baseline.layers.drop(1), document.layers.drop(1))
                assertEquals(target, document.layers.first().copy(authoredClone = null))
            }
            // An opaque red backdrop contributes .6 and the flattened group contributes .4.
            fun isGroupMix(argb: Int, green: Int): Boolean =
                Color.alpha(argb) == 255 && Color.red(argb) in 152..154 && Color.blue(argb) in 101..103 &&
                    Color.green(argb) in (green - 1)..(green + 1)
            fun reopenSaved() {
                val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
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
            }

            openTargetClone()
            rule.onNodeWithTag("pro-clone-sample-current_and_below").assertIsNotEnabled()
            tag("pro-clone-donor-aligned")
            rule.onNodeWithTag("pro-clone-donor-aligned").assertIsSelected()
            tag("pro-clone-sample-visible")
            rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
            rule.onNodeWithTag("pro-clone-donor-aligned").assertIsSelected().assertIsEnabled()
            tag("pro-clone-donor-fixed")
            val before = snapshot(work)
            pickDonor(16.5f / EDGE, 16.5f / EDGE)
            drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
            waitText("1 clone stroke")
            val captured = snapshot(work)
            val originalRepair = operation()
            assertEquals(ProCloneSampling.VISIBLE, originalRepair.sampling)
            assertNull(originalRepair.stroke.alignedDestination)
            assertEquals(requireNotNull(ProAuthoredClone.basisFor(target)), originalRepair.donor.ref.target)
            assertEquals(before.session.contentRevision, originalRepair.donor.ref.contentRevision)
            assertTrue(originalRepair.donor.copyPixels().all { isGroupMix(it, 0) })
            assertOwned(captured.document)
            assertEquals(before.session.history.undo.size + 1, captured.session.history.undo.size)
            assertEquals(before.document, captured.session.history.undo.last().document)

            val first = exportPng(work, owned, chooseFormat = true)
            assertTrue(isGroupMix(first[20 * EDGE + 49], 0))
            assertTrue(isGroupMix(first[16 * EDGE + 16], 0))
            assertTrue(isGroupMix(first[44 * EDGE + 16], 102))
            assertEquals(Color.RED, first[44 * EDGE + 49])

            option("Save project")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(captured.document, saved.content.document)
            val wire = ProStore.encode(saved.content.document)
            assertEquals(75, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))

            reopenSaved()
            openTargetClone()
            val beforeReview = snapshot(work)
            tag("pro-clone-resample-open")
            tag("pro-clone-resample-row-${originalRepair.id}")
            waitText("Sample from · Visible")
            waitText("Tap a replacement donor in the sampled stack.")
            rule.waitUntil(15_000) { isGroupMix(canvasPixel(16.5f / EDGE, 44.5f / EDGE), 102) }
            canvas.performTouchInput {
                val edge = minOf(width, height).toFloat()
                click(center + Offset((16.5f / EDGE - .5f) * edge, (44.5f / EDGE - .5f) * edge))
            }
            waitText("Previewing the replacement donor.")
            assertEquals(beforeReview.document, snapshot(work).document)

            // Losing even an underlying group photo after preview makes Apply leave the named repair intact.
            try {
                requireNotNull(resolver.openOutputStream(lowerUri, "wt")).use {
                    it.write(originals.getValue(lowerUri) + byteArrayOf(7))
                }
                tag("pro-clone-resample-apply")
                waitText("Could not verify the sampled photo stack. The existing donor was kept.")
                val refused = snapshot(work)
                assertEquals(beforeReview.document, refused.document)
                assertEquals(beforeReview.session.history, refused.session.history)
                assertEquals(beforeReview.session.contentRevision, refused.session.contentRevision)
                val untouched = requireNotNull(ProStore.loadNamed(work.context, work.name))
                assertEquals(saved.project, untouched.project)
                assertEquals(saved.content.document, untouched.content.document)
            } finally {
                requireNotNull(resolver.openOutputStream(lowerUri, "wt")).use { it.write(originals.getValue(lowerUri)) }
            }
            tag("pro-clone-resample-apply")
            waitText("Replacement donor applied.")
            val revised = snapshot(work)
            val revisedRepair = operation()
            assertEquals(originalRepair.id, revisedRepair.id)
            assertEquals(originalRepair.sampling, revisedRepair.sampling)
            assertEquals(originalRepair.stroke.destination, revisedRepair.stroke.destination)
            assertEquals(originalRepair.donor.ref.target, revisedRepair.donor.ref.target)
            assertEquals(beforeReview.session.contentRevision, revisedRepair.donor.ref.contentRevision)
            assertNotEquals(originalRepair.donor.ref.sha256, revisedRepair.donor.ref.sha256)
            assertTrue(revisedRepair.donor.copyPixels().all { isGroupMix(it, 102) })
            assertOwned(revised.document)
            assertEquals(beforeReview.session.history.undo.size + 1, revised.session.history.undo.size)
            assertEquals(beforeReview.document, revised.session.history.undo.last().document)

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == captured.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == revised.document }
            val after = exportPng(work, owned, chooseFormat = true)
            assertTrue(isGroupMix(after[20 * EDGE + 49], 102))
            assertTrue(first.indices.filter { first[it] != after[it] }
                .all { it % EDGE in 39..58 && it / EDGE in 17..23 })

            option("Save project")
            waitText("Editable Pro project saved")
            assertEquals(revised.document, requireNotNull(ProStore.loadNamed(work.context, work.name)).content.document)
            reopenSaved()
            assertOwned(work.document.value)
            assertEquals(revisedRepair, operation())
            assertArrayEquals(after, exportPng(work, owned, chooseFormat = true))

            openTargetClone()
            tag("pro-clone-sample-visible")
            tag("pro-clone-donor-aligned")
            pickDonor(16.5f / EDGE, 16.5f / EDGE, aligned = true)
            val beforeAligned = snapshot(work)
            drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
            waitText("2 clone strokes")
            val alignedFirst = snapshot(work)
            drawStroke(42.5f / EDGE, 48.5f / EDGE, 52.5f / EDGE, 48.5f / EDGE)
            waitText("3 clone strokes")
            val alignedBoth = snapshot(work)
            val capturedOps = requireNotNull(alignedBoth.document.layers.first().authoredClone).recipe.operations
            val firstAligned = capturedOps[1]
            val secondAligned = capturedOps[2]
            assertEquals(revisedRepair, capturedOps.first())
            assertEquals(firstAligned.stroke.destination.points.first(), firstAligned.stroke.alignedDestination)
            assertEquals(firstAligned.stroke.alignedDestination, secondAligned.stroke.alignedDestination)
            assertEquals(firstAligned.stroke.offsetX, secondAligned.stroke.offsetX, 0.0)
            assertEquals(firstAligned.stroke.offsetY, secondAligned.stroke.offsetY, 0.0)
            assertEquals(ProCloneSampling.VISIBLE, firstAligned.sampling)
            assertEquals(ProCloneSampling.VISIBLE, secondAligned.sampling)
            assertTrue(firstAligned.donor.copyPixels().all { isGroupMix(it, 0) })
            assertTrue(secondAligned.donor.copyPixels().all { isGroupMix(it, 102) })
            assertEquals(beforeAligned.session.history.undo.size + 2, alignedBoth.session.history.undo.size)
            assertOwned(alignedBoth.document)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == alignedFirst.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == alignedBoth.document }

            val alignedPixels = exportPng(work, owned, chooseFormat = false)
            assertTrue(isGroupMix(alignedPixels[20 * EDGE + 49], 0))
            assertTrue(isGroupMix(alignedPixels[48 * EDGE + 49], 102))
            assertEquals(Color.RED, alignedPixels[34 * EDGE + 48])
            option("Save project")
            waitText("Editable Pro project saved")
            val alignedSaved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(alignedBoth.document, alignedSaved.content.document)
            val alignedWire = ProStore.encode(alignedSaved.content.document)
            assertEquals(75, JSONObject(alignedWire).getInt("version"))
            assertEquals(alignedWire, ProStore.encode(requireNotNull(ProStore.decode(alignedWire))))
            reopenSaved()
            assertOwned(work.document.value)
            assertArrayEquals(alignedPixels, exportPng(work, owned, chooseFormat = true))
            originals.forEach { (uri, content) -> assertArrayEquals(content, bytes(uri)) }
        }

    @Test fun visibleFixedCloneSamplesOneClippedPhotoRunAndReopensExactRepair() =
        withWork(sourcePixels = { IntArray(EDGE * EDGE) { Color.RED } }, useOwnedPngs = true) { work, owned ->
            val size = ProPixelSize(EDGE, EDGE)
            val donorSize = ProPixelSize(EDGE / 2, EDGE)
            val alphaEdge = EDGE / 2

            fun donorPhoto(name: String, colorAtRow: (Int) -> Int): ProLayer {
                val uri = fixturePng(work.ownedPngDir, name, owned) { output ->
                    val bitmap = Bitmap.createBitmap(donorSize.width, donorSize.height, Bitmap.Config.ARGB_8888)
                    try {
                        val colors = IntArray(donorSize.width * donorSize.height) { colorAtRow(it / donorSize.width) }
                        bitmap.setPixels(colors, 0, donorSize.width, 0, 0, donorSize.width, donorSize.height)
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    } finally {
                        bitmap.recycle()
                    }
                }
                return ProImageGeometry.recordImport(
                    ProLayer(uri.toString(), name = name, x = .25f).withNewLayerId(), donorSize
                )
            }

            val target = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Root Repair Photo").withNewLayerId(), size
            )
            val lower = donorPhoto("Cyan Clip Base") { y -> if (y < alphaEdge) Color.CYAN else Color.TRANSPARENT }
            val upper = donorPhoto("Blue Upper Photo") { Color.BLUE }
            val targetId = requireNotNull(target.layerId)
            val lowerId = requireNotNull(lower.layerId)
            val upperId = requireNotNull(upper.layerId)
            val group = ProLayerNode.Group(
                UUID.randomUUID().toString(), "Isolated Donor",
                listOf(ProLayerNode.Layer(lowerId), ProLayerNode.Layer(upperId)),
                compositing = ProGroupCompositing.ISOLATED
            )
            val structure = ProLayerTree(listOf(ProLayerNode.Layer(targetId), group))
            val unclipped = ProDocument(
                listOf(target, lower, upper), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = structure
            )
            val clipped = unclipped.copy(layerTree = requireNotNull(structure.clipTo(upperId, lowerId)))
            val originals = unclipped.layers.map { Uri.parse(it.uri) }.associateWith(::bytes)
            assertTrue(ProStore.save(work.context, work.name, unclipped))
            val seedRef = requireNotNull(ProStore.loadNamed(work.context, work.name)).project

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

            fun reachableTag(id: String) = rule.onNodeWithTag(id).performScrollTo()
                .assertIsDisplayed().assertIsEnabled()

            fun tag(id: String) = reachableTag(id).performTouchInput { click(center) }

            fun assertOwned(document: ProDocument, expectedLower: ProLayer = lower) {
                assertEquals(listOf(targetId, lowerId, upperId), document.layers.map { it.layerId })
                assertEquals(listOf(expectedLower, upper), document.layers.drop(1))
                assertEquals(target, document.layers.first().copy(authoredClone = null))
                originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
            }

            fun assertEdit(before: Snapshot, after: Snapshot, selectedId: String, expectedLower: ProLayer = lower) {
                assertEquals(selectedId, after.document.layers[after.session.selectedLayer].layerId)
                assertEquals(before.session.ownerId, after.session.ownerId)
                assertEquals(before.session.saveTarget, after.session.saveTarget)
                assertEquals(before.session.sourceRevision, after.session.sourceRevision)
                assertEquals(before.session.contentRevision + 1, after.session.contentRevision)
                assertEquals(before.session.history.undo, after.session.history.undo.dropLast(1))
                assertEquals(before.document, after.session.history.undo.last().document)
                assertTrue(after.session.history.redo.isEmpty())
                assertOwned(after.document, expectedLower)
            }

            fun setClipping(label: String, expected: ProDocument): Snapshot {
                rule.openProTool("Layers")
                tag("pro-layer-2")
                rule.onNodeWithTag("pro-layer-2").assertIsSelected()
                val before = snapshot(work)
                val action = rule.onNode(hasTestTag("pro-layer-clip") and hasText(label, substring = false))
                action.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(15_000) { work.document.value == expected }
                val after = snapshot(work)
                assertEdit(before, after, upperId)
                return after
            }

            fun openTargetClone() {
                rule.openProTool("Layers")
                tag("pro-layer-0")
                rule.onNodeWithTag("pro-layer-0").assertIsSelected()
                rule.openProTool("Repair")
                tag("pro-continuous-clone")
            }

            fun setBaseVisible(visible: Boolean, expected: ProDocument): Snapshot {
                rule.openProTool("Layers")
                val before = snapshot(work)
                assertEquals(targetId, before.document.layers[before.session.selectedLayer].layerId)
                val label = if (visible) "Show ${lower.name}" else "Hide ${lower.name}"
                val action = rule.onNode(hasTestTag("pro-layer-visibility-1") and
                    hasContentDescription(label, substring = false))
                action.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.waitUntil(15_000) { work.document.value == expected }
                val after = snapshot(work)
                assertEdit(before, after, targetId, expectedLower = expected.layers[1])
                return after
            }

            fun compositeColor(x: Int, y: Int, clippedDonor: Boolean): Int =
                if (x < donorSize.width && (!clippedDonor || y < alphaEdge)) Color.BLUE else Color.RED

            fun capture(
                expected: ProDocument, clippedDonor: Boolean, chooseFormat: Boolean
            ): Triple<Snapshot, ProCloneOperation, IntArray> {
                openTargetClone()
                tag("pro-clone-sample-visible")
                rule.onNodeWithTag("pro-clone-sample-visible").assertIsSelected()
                tag("pro-clone-donor-fixed")
                rule.onNodeWithTag("pro-clone-donor-fixed").assertIsSelected()
                val before = snapshot(work)
                assertEquals(expected, before.document)
                pickDonor(16.5f / EDGE, 30.5f / EDGE)
                drawStroke(42.5f / EDGE, 20.5f / EDGE, 52.5f / EDGE, 20.5f / EDGE)
                waitText("1 clone stroke")
                val after = snapshot(work)
                assertEdit(before, after, targetId)
                assertEquals(expected.copy(layers = after.document.layers), after.document)
                val operation = requireNotNull(after.document.layers.first().authoredClone).recipe.operations.single()
                assertEquals(ProCloneOperationKind.DONOR, operation.kind)
                assertEquals(ProCloneSampling.VISIBLE, operation.sampling)
                assertNull(operation.stroke.alignedDestination)
                assertEquals(16.5f / EDGE, operation.stroke.donor.x, .02f)
                assertEquals(30.5f / EDGE, operation.stroke.donor.y, .02f)
                val firstDestination = operation.stroke.destination.points.first()
                assertEquals(42.5f / EDGE, firstDestination.x, .02f)
                assertEquals(20.5f / EDGE, firstDestination.y, .02f)
                assertEquals(ProAuthoredClone.basisFor(target), operation.donor.ref.target)
                assertEquals(before.session.contentRevision, operation.donor.ref.contentRevision)

                val png = exportPng(work, owned, chooseFormat = chooseFormat)
                val region = operation.donor.ref.region
                assertTrue(region.top < alphaEdge && region.top + region.height > alphaEdge)
                assertTrue(region.left >= 0 && region.left + region.width <= donorSize.width)
                val expectedDonor = IntArray(region.width * region.height) { index ->
                    compositeColor(region.left + index % region.width, region.top + index / region.width, clippedDonor)
                }
                assertTrue(expectedDonor.any { it == Color.BLUE })
                assertEquals(clippedDonor, expectedDonor.any { it == Color.RED })
                assertArrayEquals(expectedDonor, operation.donor.copyPixels())
                assertEquals(Color.BLUE, png[20 * EDGE + 49])
                png.forEachIndexed { index, pixel ->
                    val x = index % EDGE
                    val y = index / EDGE
                    if (x !in 39..58 || y !in 17..23) {
                        assertEquals("Outside repair support at ($x, $y)", compositeColor(x, y, clippedDonor), pixel)
                    }
                }
                return Triple(after, operation, png)
            }

            openNamed(unclipped)
            setClipping("Clip to layer below", clipped)
            setClipping("Release clipping", unclipped)
            val (control, _, _) = capture(unclipped, clippedDonor = false, chooseFormat = true)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == unclipped }
            assertEquals(control.document, snapshot(work).session.history.redo.last().document)
            assertOwned(snapshot(work).document)

            setClipping("Clip to layer below", clipped)
            openTargetClone()
            reachableTag("pro-clone-sample-visible")
            val hiddenDocument = clipped.copy(layers = listOf(target, lower.copy(visible = false), upper))
            val hidden = setBaseVisible(visible = false, expected = hiddenDocument)
            openTargetClone()
            reachableTag("pro-clone-donor-fixed")
                .assert(hasAnyAncestor(hasTestTag("pro-active-deck")))
                .assertTextEquals("Fixed donor")
            val refused = snapshot(work)
            assertEquals(hidden.document, refused.document)
            assertEquals(targetId, refused.document.layers[refused.session.selectedLayer].layerId)
            assertEquals(hidden.session.history, refused.session.history)
            rule.onAllNodes(hasTestTag("pro-clone-sample-visible") and isEnabled()).assertCountEquals(0)
            setBaseVisible(visible = true, expected = clipped)

            val (repaired, frozen, repairedPng) = capture(clipped, clippedDonor = true, chooseFormat = false)
            val released = setClipping("Release clipping", repaired.document.copy(layerTree = structure))
            assertEquals(frozen, requireNotNull(released.document.layers.first().authoredClone).recipe.operations.single())
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == repaired.document }
            val restored = snapshot(work)
            assertEquals(released.document, restored.session.history.redo.last().document)
            assertEquals(frozen, requireNotNull(restored.document.layers.first().authoredClone).recipe.operations.single())
            assertOwned(restored.document)
            rule.openProTool("Layers")
            tag("pro-layer-0")
            rule.onNodeWithTag("pro-layer-0").assertIsSelected()
            val readyToSave = snapshot(work)
            assertEquals(restored.document, readyToSave.document)
            assertEquals(restored.session.history, readyToSave.session.history)
            assertEquals(targetId, readyToSave.document.layers[readyToSave.session.selectedLayer].layerId)

            option("Save project")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(seedRef.id, saved.project.id)
            assertEquals(seedRef.name, saved.project.name)
            assertNotEquals(seedRef.version, saved.project.version)
            assertEquals(restored.document, saved.content.document)
            val priorOwner = snapshot(work).session.ownerId
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession(selectedLayer = 0)
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            openNamed(saved.content.document)
            rule.openProTool("Layers")
            rule.onNodeWithTag("pro-layer-0").assertIsSelected()
            val reopened = snapshot(work)
            assertNotEquals(priorOwner, reopened.session.ownerId)
            assertEquals(saved.project, reopened.session.saveTarget.savedRef)
            assertEquals(targetId, reopened.document.layers[reopened.session.selectedLayer].layerId)
            assertEquals(clipped.layerTree, reopened.document.layerTree)
            val replayed = requireNotNull(reopened.document.layers.first().authoredClone).recipe.operations.single()
            assertEquals(frozen, replayed)
            assertArrayEquals(frozen.donor.copyPixels(), replayed.donor.copyPixels())
            assertArrayEquals(repairedPng, exportPng(work, owned, chooseFormat = true))
            assertOwned(reopened.document)
        }

    @Test fun nonSquareAlignedNativeAnchorsReplayByExactSourceOffsetsAlongsideLegacyCloneAndBlur() {
        val size = ProPixelSize(91, 47)
        val source = ProMaskSourceRef("e".repeat(64), 501L, size)
        val layer = ProImageGeometry.recordImport(
            ProLayer("content://fixture/align-source").withNewLayerId(), size)
        val other = ProImageGeometry.recordImport(
            ProLayer("content://fixture/blur-source").withNewLayerId(), size)
        val target = requireNotNull(ProAuthoredClone.basisFor(layer))
        fun pixel(x: Int, y: Int) =
            if (x >= 40) TARGET else if (y < 20) Color.RED else Color.BLUE
        fun point(x: Int, y: Int) = ProMaskPoint((x + .5f) / size.width, (y + .5f) / size.height)
        val donor = point(18, 9)
        val originalAnchor = point(57, 9)
        fun captured(y: Int, anchor: ProMaskPoint?): ProCloneOperation {
            val cover = ProMaskStroke(listOf(point(57, y), point(70, y)), .04f, 255)
            val stroke = ProCloneStroke(donor, cover, alignedDestination = anchor)
            val patch = requireNotNull(ProCloneDonorPatch.capture(target, 8L, stroke) { region, pixels ->
                for (row in 0 until region.height) for (column in 0 until region.width) {
                    pixels[row * region.width + column] = pixel(region.left + column, region.top + row)
                }
            })
            return ProCloneOperation(UUID.randomUUID().toString(), stroke, patch)
        }
        val fixed = captured(40, null)
        val aligned = captured(32, originalAnchor)
        val first = captured(9, originalAnchor)
        val old = ProDocument(listOf(layer.copy(authoredClone = ProAuthoredClone(source, ProCloneRecipe(listOf(fixed))))),
            canvasSize = size)
        val blur = ProLocalToneStroke(UUID.randomUUID().toString(), ProLocalToneKind.BLUR, 60,
            ProMaskStroke(listOf(point(16, 16)), .03f, 255))
        val blurredLayer = other.copy(localTone = ProLocalToneRecord(requireNotNull(other.layerId),
            requireNotNull(other.nativePlacementId), source, listOf(blur)))
        val prior = old.copy(layers = old.layers + blurredLayer)
        val editedPhoto = layer.copy(authoredClone = ProAuthoredClone(source, ProCloneRecipe(listOf(first, aligned, fixed))))
        val edited = prior.copy(layers = listOf(editedPhoto, blurredLayer))
        for ((document, version) in listOf(old to 19, prior to 51, edited to 52)) {
            val bytes = ProStore.encode(document)
            assertEquals(version, JSONObject(bytes).getInt("version"))
            assertEquals(document, ProStore.decode(bytes))
            assertEquals(bytes, ProStore.encode(requireNotNull(ProStore.decode(bytes))))
        }
        val wire = ProStore.encode(edited)
        val reopened = requireNotNull(ProStore.decode(wire))
        val native = requireNotNull(reopened.layers.first().authoredClone)
        assertEquals(first.stroke.offsetX, aligned.stroke.offsetX, 0.0)
        assertEquals(first.stroke.offsetY, aligned.stroke.offsetY, 0.0)
        assertEquals(listOf(first, aligned, fixed), native.recipe.operations)
        val bitmap = IntArray(size.pixelCount.toInt()) { index -> pixel(index % size.width, index / size.width) }
        val output = IntArray(bitmap.size)
        requireNotNull(native.recipe.samplerFor(target, size))
            .fill(ProCloneRegion(0, 0, size.width, size.height), bitmap, output)
        fun at(x: Int, y: Int) = output[y * size.width + x]
        assertEquals(Color.RED, at(64, 9))
        assertEquals(Color.BLUE, at(64, 32))
        assertEquals(Color.RED, at(64, 40))
        assertEquals(TARGET, at(64, 25))
        assertEquals(Color.BLUE, at(22, 32))
        assertNull(ProStore.decode(JSONObject(ProStore.encode(prior)).put("version", 52).toString()))
        val movedToHeal = JSONObject(wire)
        val photo = movedToHeal.getJSONArray("layers").getJSONObject(0)
        photo.put("authoredHeal", photo.remove("authoredClone"))
        assertNull(ProStore.decode(movedToHeal.toString()))
    }

    private fun alignedMarkerPixels(): IntArray = IntArray(EDGE * EDGE) { index ->
        if (index % EDGE >= 28) TARGET else if (index / EDGE < 30) Color.RED else Color.BLUE
    }

    private fun seamlessPixels(): IntArray = IntArray(EDGE * EDGE) { i ->
        val x = i % EDGE
        val y = i / EDGE
        val gray = when {
            x == 16 && y == 32 -> 120
            x == 46 && y == 32 -> 70
            x < EDGE / 2 -> 40
            else -> 150
        }
        Color.rgb(gray, gray, gray)
    }

    private fun pickDonor(x: Float, y: Float, aligned: Boolean = false) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
        }
        waitText(if (aligned) "Start a clone stroke to set the distance and direction from the donor."
            else "Drag on the photo to clone. Each stroke uses this donor.")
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

    private fun exportPngDocument(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): Uri {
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
        return output
    }

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray {
        val output = exportPngDocument(work, owned, chooseFormat)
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
        sourcePixels: (() -> IntArray)? = null,
        useOwnedPngs: Boolean = false,
        writeSource: ((OutputStream) -> Unit)? = null,
        beforeMount: (Work, MutableList<Uri>) -> Unit = { _, _ -> },
        test: (Work, MutableList<Uri>) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-authored-clone-gesture-").toFile()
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
                check(root.isDirectory || root.mkdirs())
                ownedPngDir = Files.createTempDirectory(root.toPath(), "gz-stack-clone-").toFile()
            }
            val photo = fixturePng(ownedPngDir, "source", owned) { out ->
                if (writeSource != null) {
                    writeSource(out)
                    return@fixturePng
                }
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = sourcePixels?.invoke() ?: IntArray(EDGE * EDGE) { index ->
                        if (index % EDGE < EDGE / 2) DONOR else TARGET
                    }
                    bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }
            val current = Work(context, photo, "Continuous clone " + System.nanoTime().toString().takeLast(10), ownedPngDir)
            val picker = picker(current)
            fixture = current
            beforeMount(current, owned)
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
        val file = File.createTempFile("gz-stack-clone-$role-", ".png", folder)
        val activity = rule.activity
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
        requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
        return uri
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-authored-clone-$role-${System.nanoTime()}.png")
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
        val DONOR = Color.RED
        val TARGET = Color.BLUE
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}

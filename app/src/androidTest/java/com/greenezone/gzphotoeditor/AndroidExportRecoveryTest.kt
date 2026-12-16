package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.inspectExportDocument
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.ui.LocalRegularPngFirstWrite
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performTextInput
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageExportDestination
import com.greenezone.gzphotoeditor.editor.CollageExportStages
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidExportRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal get() = PendingExportJournal(context.filesDir)
    private val resolver get() = context.contentResolver

    private class DelayedPicker(
        private val source: Uri,
        pickingRequestCode: Int? = null
    ) : ActivityResultRegistryOwner {
        var exportRequestCode: Int? = pickingRequestCode
            private set
        var launches = 0
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia ->
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(source))
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT)
                        check(intent.type == "image/png")
                        exportRequestCode = requestCode
                        launches++
                    }
                    else -> error("Unexpected activity contract")
                }
            }
        }

        fun deliver(resultCode: Int, destination: Uri?) {
            activityResultRegistry.dispatchResult(requireNotNull(exportRequestCode), resultCode,
                destination?.let { Intent().setData(it) })
        }
    }

    @Composable
    private fun Workspace(registry: DelayedPicker) {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
            MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen() }
        }
    }

    @Test fun delayedDestinationWritesTheMirroredPhotoAfterActivityRecreationOnlyOnce() {
        val originalActivity = rule.activity
        val taskId = originalActivity.taskId
        val write = HeldRegularPngWrite()
        val owned = RegularBackFixture { registry ->
            CompositionLocalProvider(LocalRegularPngFirstWrite provides write::observe) { Workspace(registry) }
        }
        withDelayedExport(owned) { registry, source, destination, duplicateDestination ->
            val recreated = rule.activity
            assertNotSame(originalActivity, recreated)
            assertEquals(taskId, recreated.taskId)
            val original = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val canvasDescription = "Photo editing canvas. Tap to hide or show tools."
            val canvas = rule.onNodeWithContentDescription(canvasDescription, substring = false)
            val busy = "Exporting locally…"
            val backNotice = "Finish the export before leaving this photo."
            val success = "Saved 256 × 128 • Original unchanged"
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            rule.onNodeWithText(success, substring = false).assertDoesNotExist()

            try {
                rule.runOnIdle {
                    registry.deliver(Activity.RESULT_OK, destination)
                    registry.deliver(Activity.RESULT_OK, duplicateDestination)
                }
                val firstWrite = write.awaitFirst()
                assertTrue("The first observer event must be a positive provider write on IO",
                    firstWrite.bytes > 0 && !firstWrite.onMain)
                assertEquals(destination, firstWrite.destination)
                val copying = owned.assertCopying(firstWrite.record, source, destination)
                val deadline = SystemClock.elapsedRealtime() + 30_000L

                fun whileCopyIsHeld(label: String, condition: () -> Boolean) {
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    check(remaining > 0L) { "Timed out observing the held Regular copy: $label" }
                    owned.awaitMounted(label, remaining) {
                        assertTrue("The same provider writer must still be held", write.isHeld.get())
                        condition()
                    }
                }

                fun visibleCanvasState(state: String): Boolean =
                    rule.onAllNodesWithContentDescription(canvasDescription, substring = false)
                        .fetchSemanticsNodes().singleOrNull()
                        ?.config?.getOrNull(SemanticsProperties.StateDescription) == state

                whileCopyIsHeld("The recreated editing canvas is ready during the copy") {
                    rule.activity === recreated &&
                        rule.runOnUiThread { recreated.window.decorView.hasWindowFocus() } &&
                        rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                        rule.onAllNodesWithText(busy, substring = false).fetchSemanticsNodes().size == 1 &&
                        visibleCanvasState("Editing controls shown")
                }
                val windowToken = rule.runOnUiThread { requireNotNull(recreated.window.decorView.windowToken) }
                canvas.assertIsDisplayed().performTouchInput {
                    click(Offset(center.x * .46f, center.y * .60f))
                }
                whileCopyIsHeld("The actual tap hides Regular controls during the same provider copy") {
                    visibleCanvasState("Editing controls hidden") &&
                        rule.onAllNodesWithTag("workspace-options").fetchSemanticsNodes().isEmpty() &&
                        rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty()
                }
                rule.onNodeWithText(backNotice, substring = false).assertDoesNotExist()
                rule.onNodeWithText(success, substring = false).assertDoesNotExist()
                assertArrayEquals(copying, owned.assertCopying(firstWrite.record, source, destination))

                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                whileCopyIsHeld("Native Back reveals the exact wait explanation on the held copy") {
                    visibleCanvasState("Editing controls shown") &&
                        rule.onAllNodesWithText(backNotice, substring = false).fetchSemanticsNodes().size == 1 &&
                        rule.onAllNodesWithText(busy, substring = false).fetchSemanticsNodes().size == 1
                }
                rule.onNodeWithText(backNotice, substring = false).assertIsDisplayed()
                rule.onNodeWithTag("workspace-options").assertIsDisplayed()
                rule.onNodeWithText("Unsaved changes", substring = false).assertDoesNotExist()
                rule.onNodeWithText("Choose Options → New Photo to begin.", substring = false).assertDoesNotExist()
                canvas.assertIsDisplayed()
                assertEquals(taskId, rule.activity.taskId)
                assertTrue(rule.activity === recreated)
                assertEquals(windowToken, rule.runOnUiThread { recreated.window.decorView.windowToken })
                assertEquals(0, registry.launches)
                assertEquals(1, write.count.get())
                assertArrayEquals(copying, owned.assertCopying(firstWrite.record, source, destination))
                assertArrayEquals(original, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
                assertArrayEquals(SENTINEL, requireNotNull(resolver.openInputStream(duplicateDestination)).use {
                    it.readBytes()
                })
            } finally {
                write.release()
            }

            owned.awaitMounted("The held Regular copy completes on the recreated Activity") {
                rule.activity === recreated &&
                    rule.onAllNodesWithText(success, substring = false).fetchSemanticsNodes().size == 1 &&
                    rule.onAllNodesWithText(busy, substring = false).fetchSemanticsNodes().isEmpty()
            }
            assertEquals(1, write.count.get())
            assertEquals(0, registry.launches)
            assertArrayEquals(original, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
            val actual = resolver.openInputStream(destination)!!.use {
                requireNotNull(BitmapFactory.decodeStream(it))
            }
            try {
                assertEquals(256, actual.width)
                assertEquals(128, actual.height)
                assertEquals(Color.BLUE, actual.getPixel(30, 62))
                assertEquals(Color.RED, actual.getPixel(226, 62))
            } finally { actual.recycle() }
            assertArrayEquals(SENTINEL, resolver.openInputStream(duplicateDestination)!!.use { it.readBytes() })
            owned.assertJournalRetired()

            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.onNodeWithText("Unsaved changes").assertIsDisplayed()
            rule.onNodeWithText("Discard").performClick()
            rule.onNodeWithText("Choose Options → New Photo to begin.").assertIsDisplayed()
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Photo editing Pro").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Open a photo or create a canvas from Options.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.onNodeWithText("Choose Options → New Photo to begin.").assertIsDisplayed()
            rule.waitForIdle()
            rule.onNodeWithTag("photo-tools").assertDoesNotExist()
        }
    }

    @Test fun ordinaryPngAliasRefusalKeepsTheFrozenExportForRetry() {
        withDelayedExport { registry, source, destination, duplicateDestination ->
            fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

            val original = read(source)
            val alias = source.buildUpon().fragment("ordinary-png-export-alias").build()
            assertNotEquals(source, alias)
            val sourceFile = requireNotNull(inspectExportDocument(resolver, source).fileKey)
            assertEquals(sourceFile, inspectExportDocument(resolver, alias).fileKey)
            assertNotEquals(sourceFile, requireNotNull(inspectExportDocument(resolver, destination).fileKey))

            val picking = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            val recipe = requireNotNull(PhotoExportRequest.decode(picking))
            assertEquals(source, recipe.source)
            assertEquals(ImageExportFormat.PNG, recipe.settings.format)
            assertNull(recipe.precision)
            assertFalse(recipe.sharpenSdrPng)

            val insideDialog = hasAnyAncestor(isDialog())
            val refusal = "Export failed: Export destination cannot overwrite the original."
            val headerRefusal = hasText(refusal, substring = false) and !insideDialog
            val modalRefusal = hasText(refusal, substring = true) and insideDialog
            val modalRetry = hasText("Retry export", substring = false) and insideDialog
            rule.runOnIdle { registry.deliver(Activity.RESULT_OK, alias) }
            rule.waitUntil(15_000) {
                rule.onAllNodes(headerRefusal).fetchSemanticsNodes().isNotEmpty() ||
                    rule.onAllNodesWithText("Saved 256 × 128", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertArrayEquals(original, read(source))
            assertArrayEquals(SENTINEL, read(destination))
            assertArrayEquals(SENTINEL, read(duplicateDestination))
            val refused = picking.copy(phase = PendingExportPhase.RETRY, destination = alias.toString())
            assertEquals(refused, journal.read(ExportWorkspace.PHOTO))
            rule.onNode(headerRefusal).assertExists()
            rule.onNode(modalRefusal).assertIsDisplayed()
            rule.waitUntil(15_000) { rule.onAllNodes(headerRefusal).fetchSemanticsNodes().isEmpty() }
            rule.onNode(modalRefusal).assertIsDisplayed()
            assertEquals(refused, journal.read(ExportWorkspace.PHOTO))

            rule.onNode(modalRetry).performClick()
            rule.runOnIdle { assertEquals(1, registry.launches) }
            val retry = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            assertNotEquals(picking.id, retry.id)
            assertEquals(picking.copy(id = retry.id, nativeOwnerId = picking.nativeOwnerId ?: picking.id), retry)
            assertEquals(recipe, PhotoExportRequest.decode(retry))
            rule.onNode(modalRefusal).assertDoesNotExist()

            val missingDestination = hasText("The export destination or recipe could not be restored.",
                substring = true) and insideDialog
            rule.runOnIdle { registry.deliver(Activity.RESULT_OK, null) }
            rule.waitUntil(15_000) { rule.onAllNodes(missingDestination).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(missingDestination).assertIsDisplayed()
            rule.onNode(modalRefusal).assertDoesNotExist()
            assertEquals(retry.copy(phase = PendingExportPhase.RETRY), journal.read(ExportWorkspace.PHOTO))
            assertArrayEquals(original, read(source))
            assertArrayEquals(SENTINEL, read(destination))
            assertArrayEquals(SENTINEL, read(duplicateDestination))

            rule.onNode(modalRetry).performClick()
            rule.runOnIdle { assertEquals(2, registry.launches) }
            val fresh = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            assertNotEquals(retry.id, fresh.id)
            assertEquals(retry.copy(id = fresh.id), fresh)
            assertEquals(recipe, PhotoExportRequest.decode(fresh))
            rule.onNode(missingDestination).assertDoesNotExist()

            rule.runOnIdle { registry.deliver(Activity.RESULT_OK, destination) }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Saved 256 × 128", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            val edited = requireNotNull(resolver.openInputStream(destination)).use {
                requireNotNull(BitmapFactory.decodeStream(it))
            }
            try {
                assertEquals(256, edited.width)
                assertEquals(128, edited.height)
                assertEquals(Color.BLUE, edited.getPixel(30, 62))
                assertEquals(Color.RED, edited.getPixel(226, 62))
            } finally { edited.recycle() }
            assertArrayEquals(original, read(source))
            assertArrayEquals(SENTINEL, read(duplicateDestination))
            assertNull(journal.read(ExportWorkspace.PHOTO))
            rule.onNode(modalRefusal).assertDoesNotExist()
            rule.onNode(missingDestination).assertDoesNotExist()
        }
    }

    @Test fun canceledDestinationClearsTheRestoredRequestAndPreservesExistingBytes() {
        withDelayedExport { registry, _, destination, _ ->
            rule.runOnIdle { registry.deliver(Activity.RESULT_CANCELED, null) }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Export canceled").fetchSemanticsNodes().isNotEmpty()
            }
            assertArrayEquals(SENTINEL, resolver.openInputStream(destination)!!.use { it.readBytes() })
            assertNull(journal.read(ExportWorkspace.PHOTO))
        }
    }

    @Test fun delayedCollageDestinationRestoresBothTilesAndWritesPngOnceAfterRecreation() {
        journal.read(ExportWorkspace.COLLAGE)?.let { journal.discard(it) }
        val first = createMedia("recovery-collage-left.png")
        val second = createMedia("recovery-collage-right.png")
        val destination = createMedia("recovery-collage-export.png")
        val duplicate = createMedia("recovery-collage-unrelated.png")
        val id = System.nanoTime()
        val originalName = "Recovery source $id"
        val restoredName = "Recovery result $id"
        val saved = CollageDocument(
            photos = listOf(
                CollagePhoto(first.toString(), EditDocument(privacy = listOf(
                    PrivacyEdit(kind = PrivacyKind.BLACK_BAR, width = .5f, height = .5f)
                )), id = "recovery-left"),
                CollagePhoto(second.toString(), EditDocument(flipVertical = true), id = "recovery-right")
            ),
            layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, margin = 0f, gap = 0f,
                cornerRadius = 0f, border = 0f, quality = CollageQuality.STANDARD)
        )
        try {
            writeSource(first, Bitmap.createBitmap(IntArray(96 * 192) { Color.RED },
                96, 192, Bitmap.Config.ARGB_8888))
            writeSource(second, Bitmap.createBitmap(IntArray(96 * 192) { index ->
                if (index / 96 < 96) Color.BLUE else Color.GREEN
            }, 96, 192, Bitmap.Config.ARGB_8888))
            listOf(destination, duplicate).forEach { uri ->
                resolver.openOutputStream(uri)!!.use { it.write(SENTINEL) }
            }
            check(CollageStore.save(context, originalName, saved))

            val registry = DelayedPicker(first)
            rule.setContent { Workspace(registry) }
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Collage maker").performClick()
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Open project…").performClick()
            rule.waitUntil(15_000) { rule.onAllNodesWithText(originalName).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(originalName).performClick()
            rule.onNodeWithText("Open").performClick()
            waitForCollagePreview()
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Export image…").performClick()
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
            rule.onNodeWithText("Save PNG").performClick()
            rule.runOnIdle { assertEquals(1, registry.launches) }
            val pending = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
            assertEquals(PendingExportPhase.PICKING, pending.phase)
            val encoded = requireNotNull(PendingImageRecipe.decode(pending.recipe))
            assertEquals(saved, CollageStore.decode(encoded.payload))

            val restoredPicker = recreateWithPendingPicker(registry, first)
            assertEquals(pending.id, journal.read(ExportWorkspace.COLLAGE)?.id)
            waitForCollagePreview()
            rule.runOnIdle {
                restoredPicker.deliver(Activity.RESULT_OK, destination)
                restoredPicker.deliver(Activity.RESULT_OK, duplicate)
            }
            rule.waitUntil(30_000) {
                rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            val options = BitmapFactory.Options()
            val output = resolver.openInputStream(destination)!!.use {
                requireNotNull(BitmapFactory.decodeStream(it, null, options))
            }
            try {
                assertEquals("image/png", options.outMimeType)
                val side = output.width
                assertEquals(side, output.height)
                assertTrue("Expected export resolution above preview size", side in 961..1600)
                assertEquals(Color.BLACK, output.getPixel(side / 4, side / 2))
                assertEquals(Color.RED, output.getPixel(side / 4, side / 8))
                assertEquals(Color.GREEN, output.getPixel(3 * side / 4, side / 4))
                assertEquals(Color.BLUE, output.getPixel(3 * side / 4, 3 * side / 4))
            } finally { output.recycle() }
            assertArrayEquals(SENTINEL, resolver.openInputStream(duplicate)!!.use { it.readBytes() })
            assertNull(journal.read(ExportWorkspace.COLLAGE))

            // Save the restored editor itself. Export pixels alone only prove the journal recipe.
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Save project as…").performClick()
            rule.onNode(hasSetTextAction()).performTextInput(restoredName)
            rule.onNodeWithText("Save").performClick()
            rule.waitUntil(15_000) { CollageStore.load(context, restoredName) != null }
            assertEquals(saved, CollageStore.load(context, restoredName))
        } finally {
            journal.read(ExportWorkspace.COLLAGE)?.let { journal.discard(it) }
            CollageStore.delete(context, originalName)
            CollageStore.delete(context, restoredName)
            listOf(first, second, destination, duplicate).forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun retainedCollageStageRetriesWithEveryOriginalByteAfterProviderFailureAndRecreation() {
        val stages = CollageExportStages(context.filesDir, journal)
        journal.read(ExportWorkspace.COLLAGE)?.let { if (journal.discard(it)) stages.delete(it) }
        val suffix = System.nanoTime()
        val source = createMedia("recovery-stage-source-$suffix.png")
        val destination = createMedia("recovery-stage-target-$suffix.png")
        val name = "Retained collage $suffix"
        fun solid(color: Int) = Bitmap.createBitmap(IntArray(64 * 64) { color }, 64, 64, Bitmap.Config.ARGB_8888)
        fun read(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        try {
            writeSource(source, solid(Color.RED))
            val alias = source.buildUpon().appendQueryParameter("fixture-alias", "same-file").build()
            assertArrayEquals(read(source), read(alias))
            val protected = listOf(inspectExportDocument(resolver, source))
            val aliasTarget = CollageExportDestination(inspectExportDocument(resolver, alias), protected, emptyList())
            val distinctTarget = CollageExportDestination(inspectExportDocument(resolver, destination), protected, emptyList())
            assertEquals("Export destination cannot overwrite a source photo.", aliasTarget.initialRefusal())
            assertNull(distinctTarget.initialRefusal())
            resolver.openOutputStream(destination)!!.use { it.write(SENTINEL) }
            val saved = CollageDocument(
                photos = listOf(CollagePhoto(source.toString(), id = "retained-stage-tile")),
                layout = CollageLayout(margin = 0f, gap = 0f, cornerRadius = 0f, border = 0f,
                    quality = CollageQuality.STANDARD)
            )
            check(CollageStore.save(context, name, saved))
            val picker = DelayedPicker(source)
            rule.setContent { Workspace(picker) }
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Collage maker").performClick()
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Open project…").performClick()
            rule.waitUntil(15_000) { rule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(name).performClick()
            rule.onNodeWithText("Open").performClick()
            waitForCollagePreview()

            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Export image…").performClick()
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
            rule.onNodeWithText("Save PNG").performClick()
            rule.runOnIdle {
                assertEquals(1, picker.launches)
                picker.deliver(Activity.RESULT_OK, Uri.parse("content://gz.fixture.absent.documents/reject-write"))
            }
            rule.waitUntil(30_000) {
                journal.read(ExportWorkspace.COLLAGE)?.phase == PendingExportPhase.RETRY &&
                    rule.onAllNodesWithText("Resume export").fetchSemanticsNodes().isNotEmpty()
            }
            val failed = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
            assertTrue(failed.uncertainDestinations.isEmpty())
            val stage = requireNotNull(stages.read(failed) {})
            val expectedBytes = stage.file.readBytes()
            for (unconfirmed in listOf(null, expectedBytes.copyOf(expectedBytes.size - 1),
                expectedBytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() },
                expectedBytes + byteArrayOf(0))) {
                assertThrows(java.io.IOException::class.java) {
                    stages.verifyDestination(stage, { unconfirmed?.inputStream() }) {}
                }
                assertEquals(failed.id, journal.read(ExportWorkspace.COLLAGE)?.id)
                assertArrayEquals(expectedBytes, stage.file.readBytes())
            }
            stages.verifyDestination(stage, { expectedBytes.inputStream() }) {}
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(expectedBytes, 0, expectedBytes.size))
            try {
                assertEquals(stage.width to stage.height, bitmap.width to bitmap.height)
                assertEquals(Color.RED, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
            } finally {
                bitmap.recycle()
            }
            assertArrayEquals(SENTINEL, read(destination))
            val sourceBefore = read(source)
            writeSource(source, solid(Color.CYAN))
            val changed = read(source)
            assertTrue(!sourceBefore.contentEquals(changed))
            val replacement = BitmapFactory.decodeByteArray(changed, 0, changed.size)
            try {
                assertEquals(Color.CYAN, requireNotNull(replacement).getPixel(32, 32))
            } finally {
                replacement?.recycle()
            }

            val oldActivity = rule.activity
            val nextPicker = DelayedPicker(source)
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { activity ->
                assertNotSame(oldActivity, activity)
                activity.setContent { Workspace(nextPicker) }
            }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Resume export").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Retry export").performClick()
            rule.runOnIdle { assertEquals(1, nextPicker.launches) }
            val retry = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
            assertTrue(failed.id != retry.id)
            assertEquals(failed.stageKey, retry.stageId)
            assertEquals(failed.recipe, retry.recipe)
            assertArrayEquals(expectedBytes, requireNotNull(stages.read(retry) {}).file.readBytes())
            assertArrayEquals(SENTINEL, read(destination))
            rule.runOnIdle { nextPicker.deliver(Activity.RESULT_OK, destination) }
            rule.waitUntil(30_000) {
                rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertArrayEquals(expectedBytes, read(destination))
            assertArrayEquals(changed, read(source))
            assertEquals(saved, CollageStore.load(context, name))
            assertNull(journal.read(ExportWorkspace.COLLAGE))
            assertNull(stages.read(retry) {})
        } finally {
            journal.read(ExportWorkspace.COLLAGE)?.let { if (journal.discard(it)) stages.delete(it) }
            CollageStore.delete(context, name)
            listOf(source, destination).forEach { resolver.delete(it, null, null) }
        }
    }

    private fun waitForCollagePreview() {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun withDelayedExport(
        owned: RegularBackFixture? = null,
        test: (DelayedPicker, Uri, Uri, Uri) -> Unit
    ) {
        if (owned == null) journal.read(ExportWorkspace.PHOTO)?.let { journal.discard(it) }
        // These Regular PNG documents need stable resolver reads after Activity recreation.
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val directory = Files.createTempDirectory(providerRoot.toPath(), "gz-delayed-export-").toFile()
        fun document(name: String): Uri {
            val file = File(directory, name).apply { check(createNewFile()) }
            return FileProvider.getUriForFile(context, "${context.packageName}.hdrmerge", file)
        }
        var failure: Throwable? = null
        var completed = false
        try {
            owned?.prepare(directory)
            val source = document("recovery-source.png")
            fun readSource(): ByteArray = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val destination = document("recovery-export.png")
            val duplicate = document("recovery-unrelated.png")
            val original = Bitmap.createBitmap(IntArray(256 * 128) { index ->
                if (index % 256 < 128) Color.RED else Color.BLUE
            }, 256, 128, Bitmap.Config.ARGB_8888)
            writeSource(source, original, publishMedia = false)
            val originalBytes = readSource()
            listOf(destination, duplicate).forEach { uri ->
                resolver.openOutputStream(uri)!!.use { it.write(SENTINEL) }
            }
            val registry = DelayedPicker(source)
            if (owned == null) rule.setContent { Workspace(registry) }
            else {
                val activity = rule.activity
                rule.runOnUiThread { owned.mountOnMain(activity, registry) }
                owned.awaitFrame()
            }
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("New Photo").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("photo-tools").performScrollToNode(hasText("Crop"))
            rule.onNodeWithText("Crop").performClick()
            rule.onNodeWithTag("crop-transforms").performScrollToNode(hasText("Flip horizontal"))
            rule.onNodeWithText("Flip horizontal").performClick()
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Export image…").performClick()
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
            rule.onNodeWithText("Save PNG").performClick()
            rule.runOnIdle { assertEquals(1, registry.launches) }
            val pending = if (owned == null) requireNotNull(journal.read(ExportWorkspace.PHOTO)) else null
            if (pending != null) assertEquals(PendingExportPhase.PICKING, pending.phase)
            owned?.pinPickingRequest()
            assertArrayEquals(originalBytes, readSource())
            val restoredPicker = recreateWithPendingPicker(registry, source, owned)
            assertArrayEquals(originalBytes, readSource())
            if (pending != null) assertEquals(pending.id, journal.read(ExportWorkspace.PHOTO)?.id)
            owned?.assertPickingUnchanged()
            test(restoredPicker, source, destination, duplicate)
            assertArrayEquals(originalBytes, readSource())
            owned?.assertJournalRetired()
            completed = true
        } catch (problem: Throwable) {
            failure = problem
            throw problem
        } finally {
            if (owned == null) {
                journal.read(ExportWorkspace.PHOTO)?.let { journal.discard(it) }
                check(directory.deleteRecursively())
            } else {
                try {
                    owned.drain()
                    if (completed) check(directory.deleteRecursively())
                    else Log.w("GzRegularExportBack", "Retaining unsettled test custody at $directory")
                } catch (cleanup: Throwable) {
                    Log.w("GzRegularExportBack", "Fixture cleanup did not finish at $directory")
                    val first = failure
                    if (first == null) throw cleanup
                    if (first !== cleanup) first.addSuppressed(cleanup)
                }
            }
        }
    }

    private fun recreateWithPendingPicker(
        registry: DelayedPicker, source: Uri, owned: RegularBackFixture? = null
    ): DelayedPicker {
        val oldActivity = rule.activity
        val registryState = Bundle()
        val externalRequestCode = rule.runOnIdle {
            registry.activityResultRegistry.onSaveInstanceState(registryState)
            requireNotNull(registry.exportRequestCode)
        }
        owned?.drain()
        rule.activityRule.scenario.recreate()
        val restoredPicker = DelayedPicker(source, externalRequestCode)
        rule.activityRule.scenario.onActivity { activity ->
            assertNotSame(oldActivity, activity)
            restoredPicker.activityResultRegistry.onRestoreInstanceState(registryState)
            if (owned == null) activity.setContent { Workspace(restoredPicker) }
            else owned.mountOnMain(activity, restoredPicker)
        }
        if (owned == null) rule.waitForIdle() else owned.awaitFrame()
        rule.runOnIdle { assertEquals(0, restoredPicker.launches) }
        return restoredPicker
    }

    private class HeldRegularPngWrite {
        data class Observation(val record: PendingExport, val destination: Uri, val bytes: Int, val onMain: Boolean)

        val count = AtomicInteger()
        val isHeld = AtomicBoolean()
        private val first = AtomicReference<Observation?>()
        private val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)

        fun observe(record: PendingExport, destination: Uri, bytes: Int) {
            count.incrementAndGet()
            val observation = Observation(record, destination, bytes, Looper.myLooper() == Looper.getMainLooper())
            if (!first.compareAndSet(null, observation)) return
            if (observation.onMain) {
                entered.countDown()
                return
            }
            isHeld.set(true)
            try {
                entered.countDown()
                check(released.await(50, TimeUnit.SECONDS)) { "The test did not release the observed PNG write" }
            } finally {
                isHeld.set(false)
            }
        }

        fun awaitFirst(): Observation {
            assertTrue("The real provider never reported its first positive PNG write",
                entered.await(20, TimeUnit.SECONDS))
            return requireNotNull(first.get())
        }

        fun release() = released.countDown()
    }

    private inner class RegularBackFixture(
        private val content: @Composable (DelayedPicker) -> Unit
    ) {
        private lateinit var files: File
        private lateinit var cache: File
        private lateinit var picking: ByteArray
        private var owner: Job? = null
        private var view: ComposeView? = null
        private var recomposer: Recomposer? = null
        private var frame: CountDownLatch? = null
        private var ownedFrame: AtomicBoolean? = null

        fun prepare(directory: File) {
            files = File(directory, "test-files").apply { check(mkdir()) }
            cache = File(directory, "test-cache").apply { check(mkdir()) }
            assertJournalRetired()
        }

        fun mountOnMain(activity: ComponentActivity, picker: DelayedPicker) {
            check(Looper.myLooper() == Looper.getMainLooper() && owner == null)
            val job = Job()
            val ready = CountDownLatch(1)
            val attachedFrame = AtomicBoolean(false)
            owner = job
            frame = ready
            ownedFrame = attachedFrame
            val ownedView = ComposeView(activity)
            view = ownedView
            val ownedRecomposer = ownedView.createLifecycleAwareWindowRecomposer(
                coroutineContext = job, lifecycle = activity.lifecycle
            )
            recomposer = ownedRecomposer
            ownedView.setParentCompositionContext(ownedRecomposer)
            val storage = object : ContextWrapper(activity) {
                override fun getFilesDir(): File = files
                override fun getCacheDir(): File = cache
            }
            ownedView.setContent {
                LaunchedEffect(ownedView) {
                    val effect = currentCoroutineContext()[Job]
                    val ownsEffect = job.children.any { parent -> parent.children.any { it === effect } }
                    withFrameNanos {
                        attachedFrame.set(ownsEffect && ownedView.isAttachedToWindow &&
                            Looper.myLooper() == Looper.getMainLooper())
                        ready.countDown()
                    }
                }
                CompositionLocalProvider(LocalContext provides storage) { content(picker) }
            }
            activity.setContentView(ownedView)
        }

        fun awaitFrame() {
            check(Looper.myLooper() != Looper.getMainLooper())
            assertTrue("The private Regular mount must deliver a frame",
                requireNotNull(frame).await(15, TimeUnit.SECONDS))
            assertTrue("The frame must belong to the attached Regular composition on main",
                requireNotNull(ownedFrame).get())
        }

        fun awaitMounted(label: String, timeout: Long = 15_000L, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + timeout
            rule.waitUntil(label, timeout) {
                check(Looper.myLooper() != Looper.getMainLooper())
                rule.runOnUiThread {
                    check(requireNotNull(view).isAttachedToWindow)
                    Snapshot.sendApplyNotifications()
                }
                val remaining = deadline - SystemClock.elapsedRealtime()
                check(remaining > 0) { "The Regular mount did not settle: $label" }
                runBlocking { withTimeout(remaining) { requireNotNull(recomposer).awaitIdle() } }
                condition()
            }
        }

        fun drain() {
            val job = owner ?: return
            check(Looper.myLooper() != Looper.getMainLooper())
            rule.runOnUiThread {
                try {
                    view?.let { ownedView ->
                        (ownedView.parent as? ViewGroup)?.removeView(ownedView)
                        ownedView.disposeComposition()
                        check(!ownedView.isAttachedToWindow)
                    }
                } finally {
                    try { recomposer?.cancel() } finally { job.cancel() }
                }
            }
            runBlocking {
                withTimeout(15_000L) {
                    val ownedRecomposer = recomposer
                    if (ownedRecomposer != null) {
                        ownedRecomposer.currentState.first { it == Recomposer.State.ShutDown }
                    }
                    job.join()
                }
            }
            view = null
            recomposer = null
            owner = null
        }

        private fun journalFile() = File(files, "pending-exports/PHOTO.json")

        private fun assertNoJournalSidecars(file: File) {
            val transactions = listOf("", ".save-pending", ".save-previous")
            for (transaction in transactions) {
                for (suffix in listOf("", ".bak", ".new")) {
                    if (transaction.isEmpty() && suffix.isEmpty()) continue
                    val sidecar = File(file.path + transaction + suffix).toPath()
                    assertTrue("Unexpected Regular journal transaction path $sidecar",
                        Files.notExists(sidecar, LinkOption.NOFOLLOW_LINKS))
                }
            }
        }

        private fun rawJournal(): ByteArray {
            val file = journalFile()
            assertNoJournalSidecars(file)
            assertTrue(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            return file.readBytes().also { assertNoJournalSidecars(file) }
        }

        fun pinPickingRequest() {
            picking = rawJournal()
            val request = JSONObject(picking.toString(Charsets.UTF_8))
            assertEquals(ExportWorkspace.PHOTO.name, request.getString("workspace"))
            assertEquals(PendingExportPhase.PICKING.name, request.getString("phase"))
            assertEquals("image/png", request.getString("mime"))
            assertTrue(request.getString("id").isNotEmpty())
            assertTrue(request.getString("nativeOwnerId").isNotEmpty())
        }

        fun assertPickingUnchanged() {
            assertArrayEquals("Activity recreation must keep the exact pending export", picking, rawJournal())
        }


        fun assertCopying(record: PendingExport, source: Uri, destination: Uri): ByteArray {
            val initial = JSONObject(picking.toString(Charsets.UTF_8))
            assertEquals(initial.getString("id"), record.id)
            assertEquals(initial.getString("nativeOwnerId"), record.nativeOwnerId)
            assertEquals(initial.getString("recipe"), record.recipe)
            assertEquals(PendingExportPhase.PREPARING, record.phase)
            assertEquals(destination.toString(), record.destination)
            val recipe = requireNotNull(PhotoExportRequest.decode(record))
            assertEquals(source, recipe.source)
            assertEquals(ImageExportFormat.PNG, recipe.settings.format)
            assertTrue("The frozen request must still mirror the source", recipe.edits.mirrored)

            val currentBytes = rawJournal()
            val current = JSONObject(currentBytes.toString(Charsets.UTF_8))
            for (key in listOf("id", "nativeOwnerId", "recipe", "mime", "workspace", "filename")) {
                assertEquals("The COPYING request must retain $key", initial.get(key), current.get(key))
            }
            assertEquals(PendingExportPhase.COPYING.name, current.getString("phase"))
            assertEquals(destination.toString(), current.getString("destination"))
            return currentBytes
        }

        fun assertJournalRetired() {
            val file = journalFile()
            assertNoJournalSidecars(file)
            assertTrue("The Regular export journal must be clear after terminal success",
                Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
        }
    }

    private fun writeSource(uri: Uri, bitmap: Bitmap, publishMedia: Boolean = true) {
        try {
            resolver.openOutputStream(uri)!!.use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
        if (publishMedia) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        }
    }

    private fun createMedia(name: String): Uri = requireNotNull(
        resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        })
    )

    private companion object {
        val SENTINEL = byteArrayOf(12, 34, 56, 78)
    }
}

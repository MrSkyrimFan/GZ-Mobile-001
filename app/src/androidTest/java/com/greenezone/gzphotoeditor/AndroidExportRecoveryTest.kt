package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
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
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.inspectExportDocument
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.ui.LocalRegularEmptyProBackReadiness
import com.greenezone.gzphotoeditor.ui.LocalRegularPngFirstWrite
import com.greenezone.gzphotoeditor.ui.RegularEmptyProBackReady
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertSame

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
        private var armed = true

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                check(armed) { "The old export picker generation is detached" }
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

        fun disarm() { armed = false }

        fun deliver(resultCode: Int, destination: Uri?) {
            check(armed) { "The old export picker generation is detached" }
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
        val taskId = rule.activity.taskId
        val owned = OwnedDelayedExport()
        withDelayedExport(owned) { registry, source, destination, duplicateDestination ->
            val host = owned.current()
            assertSame(host.activity, rule.activity)
            assertEquals(taskId, host.activity.taskId)
            val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            val original = readExportBytes(source)
            val exportUntil = exportDeadline()
            host.await(exportUntil, "the recreated Regular photo is displayed") {
                ready && canvasState == "Editing controls shown"
            }
            rule.onNodeWithContentDescription(PHOTO_CANVAS).performTouchInput { click() }
            host.await(exportUntil, "the canvas tap hides editing controls before delivery") {
                ready && canvasState == "Editing controls hidden" && !hasDialog
            }
            val hold = host.armWrite(pending, destination, exportUntil)
            try {
                onExportMain(exportUntil) {
                    host.requireForeground()
                    registry.deliver(Activity.RESULT_OK, destination)
                    registry.deliver(Activity.RESULT_OK, duplicateDestination)
                }
                val firstWrite = hold.awaitWrite()
                check(firstWrite > 0) { "The provider did not return a positive write" }
                onExportMain(exportUntil) {
                    host.requireForeground()
                    check(hold.isHeld && host.readFrame().canvasState == "Editing controls hidden")
                }
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                host.await(exportUntil, "Back keeps the photo and displays the active export wait notice") {
                    hold.isHeld && ready && canvasState == "Editing controls shown" &&
                        hasText(EXPORT_WAIT) && EMPTY_REGULAR !in texts && !hasDialog
                }
                val writing = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(pending.id, writing.id)
                assertEquals(pending.nativeOwnerId ?: pending.id, writing.nativeOwnerId ?: writing.id)
                assertEquals(pending.recipe, writing.recipe)
                assertEquals(destination.toString(), writing.destination)
                assertArrayEquals(original, readExportBytes(source))
                assertArrayEquals(SENTINEL, readExportBytes(duplicateDestination))
            } finally {
                hold.release()
            }
            host.await(exportUntil, "the closed provider write is acknowledged exactly once") {
                ready && host.completed.get() == 1 && texts.any { it.startsWith("Saved 256 × 128") }
            }
            val actual = resolver.openInputStream(destination)!!.use {
                requireNotNull(BitmapFactory.decodeStream(it))
            }
            try {
                assertEquals(256, actual.width)
                assertEquals(128, actual.height)
                assertEquals(Color.BLUE, actual.getPixel(30, 62))
                assertEquals(Color.RED, actual.getPixel(226, 62))
            } finally { actual.recycle() }
            assertArrayEquals(SENTINEL, readExportBytes(duplicateDestination))
            assertArrayEquals(original, readExportBytes(source))
            assertNull(journal.read(ExportWorkspace.PHOTO))
            onExportMain(exportUntil) { assertEquals(0, registry.launches) }

            val departureUntil = exportDeadline()
            onExportMain(departureUntil) {
                host.requireForeground()
                host.activity.onBackPressedDispatcher.onBackPressed()
            }
            val insideDialog = hasAnyAncestor(isDialog())
            val unsaved = hasText("Unsaved changes", substring = false) and insideDialog
            rule.waitUntil(remainingExport(departureUntil)) {
                rule.onAllNodes(unsaved).fetchSemanticsNodes().size == 1 && rule.onNode(unsaved).isDisplayed()
            }
            rule.onNode(unsaved).assertIsDisplayed()
            rule.onNode(hasText("Discard", substring = false) and insideDialog).performClick()
            host.await(departureUntil, "the first empty Regular screen is displayed after Discard") {
                emptyRegular
            }
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Photo editing Pro").performClick()
            host.await(departureUntil, "empty Pro is displayed and its exact mounted owner can leave") {
                ready && hasText(EMPTY_PRO) && EMPTY_REGULAR !in texts && proReady && !hasDialog
            }
            host.awaitFrame(departureUntil)
            check(rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
            onExportMain(departureUntil) {
                host.requireForeground()
                val ready = host.currentReadyPro() ?: error("The mounted empty Pro owner changed before Back")
                val frame = host.readFrame()
                check(frame.hasText(EMPTY_PRO) && EMPTY_REGULAR !in frame.texts && !frame.hasDialog)
                check(ready.isCurrent())
                host.activity.onBackPressedDispatcher.onBackPressed()
            }
            host.await(departureUntil, "the same recreated host displays the second empty Regular screen") {
                emptyRegular && !proReady
            }
            host.awaitFrame(departureUntil)
            host.await(departureUntil, "the second empty Regular screen stays mounted without the photo or Pro") {
                emptyRegular && !proReady
            }
            check(rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
            assertSame(host.activity, rule.activity)
            assertNull(journal.read(ExportWorkspace.PHOTO))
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

    private fun readExportBytes(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun exportDeadline(): Long = SystemClock.elapsedRealtime() + EXPORT_WAIT_MS

    private fun remainingExport(until: Long): Long =
        (until - SystemClock.elapsedRealtime()).also { check(it > 0) { "S04 deadline elapsed" } }

    private fun <T> onExportMain(until: Long, action: () -> T): T {
        val task = FutureTask {
            remainingExport(until)
            action()
        }
        check(Handler(Looper.getMainLooper()).post(task))
        try {
            return task.get(remainingExport(until), TimeUnit.MILLISECONDS)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } catch (failure: Throwable) {
            task.cancel(false)
            throw failure
        }
    }

    private class HeldPngWrite(
        private val pending: PendingExport,
        private val destination: Uri,
        private val until: Long
    ) {
        private val entry = CountDownLatch(1)
        private val unblock = CountDownLatch(1)
        private val length = AtomicInteger()
        @Volatile private var returned = false

        val isHeld: Boolean
            get() = entry.count == 0L && unblock.count != 0L && !returned

        fun reached(record: PendingExport, output: Uri, bytes: Int) {
            try {
                check(Looper.myLooper() !== Looper.getMainLooper())
                check(record.id == pending.id && record.recipe == pending.recipe && output == destination &&
                    (record.nativeOwnerId ?: record.id) == (pending.nativeOwnerId ?: pending.id)) {
                    "The PNG writer did not acquire the exact pending owner and destination"
                }
                check(bytes > 0 && length.compareAndSet(0, bytes)) { "Unexpected PNG write observation" }
                entry.countDown()
                val remaining = until - SystemClock.elapsedRealtime()
                check(remaining > 0 && unblock.await(remaining, TimeUnit.MILLISECONDS)) {
                    "The held PNG writer was not released before the deadline"
                }
            } finally {
                returned = true
            }
        }

        fun awaitWrite(): Int {
            val remaining = until - SystemClock.elapsedRealtime()
            check(remaining > 0 && entry.await(remaining, TimeUnit.MILLISECONDS) && isHeld) {
                "The exact provider write did not reach its positive held boundary"
            }
            return length.get()
        }

        fun release() = unblock.countDown()
    }

    private data class DelayedExportFrame(
        val ready: Boolean = false,
        val texts: List<String> = emptyList(),
        val canvasState: String? = null,
        val canvasCount: Int = 0,
        val photoTools: Boolean = false,
        val hasDialog: Boolean = false,
        val enabledHistory: Boolean = false,
        val proReady: Boolean = false
    ) {
        fun hasText(text: String): Boolean = texts.count { it == text } == 1

        val emptyRegular: Boolean
            get() = ready && hasText(EMPTY_REGULAR) && EMPTY_PRO !in texts && canvasCount == 0 &&
                !photoTools && !hasDialog && !enabledHistory
    }

    private inner class OwnedDelayedExport {
        private var mounted: DelayedExportMount? = null

        fun install(activity: ComponentActivity, registry: DelayedPicker) {
            check(mounted == null)
            val next = DelayedExportMount(activity, registry)
            mounted = next
            next.install()
        }

        fun current(): DelayedExportMount = checkNotNull(mounted)

        fun drain() {
            val previous = mounted ?: return
            previous.drain()
            mounted = null
        }
    }

    private inner class DelayedExportMount(
        val activity: ComponentActivity,
        private val registry: DelayedPicker
    ) {
        private val lifetime = Job()
        private val write = AtomicReference<HeldPngWrite?>()
        val completed = AtomicInteger()
        private val proObservers = mutableMapOf<Any, RegularEmptyProBackReady>()
        private var view: ComposeView? = null
        private var recomposer: Recomposer? = null
        private var token: IBinder? = null
        private var composed = false
        private var drainAttempted = false

        fun install() {
            val until = exportDeadline()
            onExportMain(until) {
                val host = ComposeView(activity)
                view = host
                val owner = host.createLifecycleAwareWindowRecomposer(AndroidUiDispatcher.Main + lifetime, activity.lifecycle)
                recomposer = owner
                host.setParentCompositionContext(owner)
                activity.addContentView(host,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                check(host.isAttachedToWindow && host.findViewTreeLifecycleOwner() === activity)
                host.setContent {
                    CompositionLocalProvider(
                        LocalActivityResultRegistryOwner provides registry,
                        LocalRegularPngFirstWrite provides { request, destination, length ->
                            checkNotNull(write.get()) { "PNG delivery did not have a fixture-owned hold" }
                                .reached(request, destination, length)
                        },
                        LocalRegularEmptyProBackReadiness provides { mount, ready ->
                            if (ready == null) proObservers.remove(mount)
                            else {
                                check(ready.mountToken === mount)
                                proObservers[mount] = ready
                            }
                        }
                    ) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(onNativeExportStage = { stage ->
                                if (stage == "Completion acknowledged") completed.incrementAndGet()
                            })
                        }
                    }
                    SideEffect { composed = true }
                }
            }
            awaitFrame(until)
        }

        fun armWrite(pending: PendingExport, output: Uri, until: Long): HeldPngWrite =
            HeldPngWrite(pending, output, until).also { check(write.compareAndSet(null, it)) }

        private fun sameWindow(host: ComposeView, window: IBinder): Boolean =
            view === host && host.isAttachedToWindow && host.isShown && host.windowToken === window &&
                host.findViewTreeLifecycleOwner() === activity && host.width > 0 && host.height > 0

        fun requireForeground() {
            val host = checkNotNull(view)
            check(sameWindow(host, checkNotNull(token)) && host.hasWindowFocus() && composed) {
                "The recreated export host does not own the active window"
            }
        }

        fun awaitFrame(until: Long) {
            val committed = CountDownLatch(1)
            while (committed.count != 0L) {
                val registered = onExportMain(until) {
                    val host = checkNotNull(view)
                    val window = host.windowToken
                    if (!composed || window == null || !sameWindow(host, window) || !host.hasWindowFocus()) false
                    else {
                        check(host.isHardwareAccelerated && host.viewTreeObserver.isAlive)
                        host.viewTreeObserver.registerFrameCommitCallback {
                            Handler(Looper.getMainLooper()).post {
                                if (sameWindow(host, window) && composed) {
                                    token = window
                                    committed.countDown()
                                }
                            }
                        }
                        host.postInvalidateOnAnimation()
                        true
                    }
                }
                if (registered) {
                    check(committed.await(remainingExport(until), TimeUnit.MILLISECONDS)) {
                        "The owned export generation did not commit a frame"
                    }
                } else SystemClock.sleep(minOf(16L, remainingExport(until)))
            }
        }

        private fun semanticsRoot(): ViewRootForTest? {
            val host = view ?: return null
            val window = token ?: return null
            if (!composed || !sameWindow(host, window) || host.childCount != 1) return null
            val child = host.getChildAt(0)
            val root = child as? ViewRootForTest ?: return null
            return root.takeIf { it.view === child && child.isAttachedToWindow && child.windowToken === window }
        }

        fun currentReadyPro(): RegularEmptyProBackReady? {
            val root = semanticsRoot() ?: return null
            return proObservers.values.singleOrNull { it.host === root.view && it.isCurrent() }
        }

        fun readFrame(): DelayedExportFrame {
            val root = semanticsRoot() ?: return DelayedExportFrame()
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
                .filter { node ->
                    node.layoutInfo.isAttached && node.layoutInfo.isPlaced &&
                        node.boundsInWindow.width > 0f && node.boundsInWindow.height > 0f
                }
            val labels = hasContentDescription(PHOTO_CANVAS, substring = false)
            val canvases = nodes.filter { labels.matches(it) }
            val canvas = canvases.singleOrNull()
            val history = (hasContentDescription("Undo", substring = false) or
                hasContentDescription("Redo", substring = false)) and isEnabled()
            return DelayedExportFrame(
                ready = root.view.hasWindowFocus(),
                texts = nodes.flatMap {
                    if (SemanticsProperties.Text in it.config) it.config[SemanticsProperties.Text].map { part -> part.text }
                    else emptyList()
                },
                canvasState = canvas?.config?.let {
                    if (SemanticsProperties.StateDescription in it) it[SemanticsProperties.StateDescription] else null
                },
                canvasCount = canvases.size,
                photoTools = nodes.any { hasTestTag("photo-tools").matches(it) },
                hasDialog = nodes.any { isDialog().matches(it) },
                enabledHistory = nodes.any { history.matches(it) },
                proReady = currentReadyPro() != null
            )
        }

        fun await(until: Long, reason: String, condition: DelayedExportFrame.() -> Boolean) {
            var latest = DelayedExportFrame()
            try {
                while (true) {
                    latest = onExportMain(until) { readFrame() }
                    if (latest.condition()) return
                    SystemClock.sleep(minOf(16L, remainingExport(until)))
                }
            } catch (failure: Throwable) {
                failure.addSuppressed(AssertionError(reason + ", activity=" +
                    System.identityHashCode(activity) + ", frame=" + latest))
                throw failure
            }
        }

        fun drain() {
            check(!drainAttempted) { "The prior export lifetime drain was unconfirmed" }
            drainAttempted = true
            write.get()?.release()
            val until = exportDeadline()
            val owner = onExportMain(until) {
                var first: Throwable? = null
                fun close(action: () -> Unit) {
                    try {
                        action()
                    } catch (failure: Throwable) {
                        val primary = first
                        if (primary == null) first = failure
                        else if (failure !== primary) primary.addSuppressed(failure)
                    }
                }
                close { registry.disarm() }
                view?.let { host ->
                    close {
                        (host.parent as? ViewGroup)?.removeView(host)
                        check(!host.isAttachedToWindow)
                    }
                    close { host.disposeComposition() }
                }
                close { recomposer?.cancel() }
                close { lifetime.cancel() }
                first?.let { throw it }
                checkNotNull(recomposer)
            }
            runBlocking {
                withTimeout(remainingExport(until)) {
                    owner.currentState.first { it == Recomposer.State.ShutDown }
                    lifetime.join()
                }
            }
            check(write.get() == null || completed.get() == 1) {
                "The dispatched provider write has no acknowledged close; retaining its files"
            }
        }
    }

    private fun withDelayedExport(
        owned: OwnedDelayedExport? = null,
        test: (DelayedPicker, Uri, Uri, Uri) -> Unit
    ) {
        journal.read(ExportWorkspace.PHOTO)?.let { journal.discard(it) }
        // These Regular PNG documents need stable resolver reads after Activity recreation.
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val directory = Files.createTempDirectory(providerRoot.toPath(), "gz-delayed-export-").toFile()
        fun document(name: String): Uri {
            val file = File(directory, name).apply { check(createNewFile()) }
            return FileProvider.getUriForFile(context, "${context.packageName}.hdrmerge", file)
        }
        var primary: Throwable? = null
        var pendingId: String? = null
        try {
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
            else owned.install(rule.activity, registry)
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
            val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            assertEquals(PendingExportPhase.PICKING, pending.phase)

            assertArrayEquals(originalBytes, readSource())
            pendingId = pending.id
            val restoredPicker = recreateWithPendingPicker(registry, source, owned)
            assertArrayEquals(originalBytes, readSource())
            assertEquals(pending.id, journal.read(ExportWorkspace.PHOTO)?.id)
            test(restoredPicker, source, destination, duplicate)
            assertArrayEquals(originalBytes, readSource())
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            if (owned == null) {
                journal.read(ExportWorkspace.PHOTO)?.let { journal.discard(it) }
                check(directory.deleteRecursively())
            } else {
                try {
                    owned.drain()
                    journal.read(ExportWorkspace.PHOTO)?.let { pending ->
                        check(pending.id == pendingId && journal.discard(pending)) {
                            "The export journal no longer belongs to the drained fixture"
                        }
                    }
                    check(directory.deleteRecursively())
                } catch (cleanup: Throwable) {
                    val first = primary ?: throw cleanup
                    if (cleanup !== first) first.addSuppressed(cleanup)
                }
            }
        }
    }

    private fun recreateWithPendingPicker(
        registry: DelayedPicker,
        source: Uri,
        owned: OwnedDelayedExport? = null
    ): DelayedPicker {
        val oldActivity = rule.activity
        val registryState = Bundle()
        val snapshot = {
            registry.activityResultRegistry.onSaveInstanceState(registryState)
            requireNotNull(registry.exportRequestCode)
        }
        val externalRequestCode = if (owned == null) rule.runOnIdle(snapshot)
            else onExportMain(exportDeadline(), snapshot)
        owned?.drain()
        rule.activityRule.scenario.recreate()
        val restoredPicker = DelayedPicker(source, externalRequestCode)
        var recreated: ComponentActivity? = null
        rule.activityRule.scenario.onActivity { activity ->
            assertNotSame(oldActivity, activity)
            restoredPicker.activityResultRegistry.onRestoreInstanceState(registryState)
            if (owned == null) activity.setContent { Workspace(restoredPicker) }
            else recreated = activity
        }
        if (owned == null) {
            rule.waitForIdle()
            rule.runOnIdle { assertEquals(0, restoredPicker.launches) }
        } else {
            owned.install(checkNotNull(recreated), restoredPicker)
            onExportMain(exportDeadline()) { assertEquals(0, restoredPicker.launches) }
        }
        return restoredPicker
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
        const val EXPORT_WAIT_MS = 15_000L
        const val PHOTO_CANVAS = "Photo editing canvas. Tap to hide or show tools."
        const val EMPTY_REGULAR = "Choose Options → New Photo to begin."
        const val EMPTY_PRO = "Open a photo or create a canvas from Options."
        const val EXPORT_WAIT = "Finish the export before leaving this photo."
        val SENTINEL = byteArrayOf(12, 34, 56, 78)
    }
}

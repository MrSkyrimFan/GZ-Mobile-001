package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
import android.os.Process
import android.util.Log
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
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoSource
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.ui.PendingGifRecipe
import com.greenezone.gzphotoeditor.ui.GifPreviewPreparation
import com.greenezone.gzphotoeditor.ui.LocalGifPreviewPreparation
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@RunWith(AndroidJUnit4::class)
class AndroidGifExportRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal get() = PendingExportJournal(context.filesDir)
    private val resolver get() = context.contentResolver
    private val media = mutableListOf<Uri>()

    private class DelayedPicker(private val gif: Uri? = null) : ActivityResultRegistryOwner {
        val exportCodes = CopyOnWriteArrayList<Int>()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.OpenDocument ->
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(requireNotNull(gif)))
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                        exportCodes += requestCode
                    }
                    else -> error("Unexpected activity result contract: $contract")
                }
            }
        }

        fun deliver(code: Int, destination: Uri?) {
            activityResultRegistry.dispatchResult(code,
                if (destination == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                destination?.let { Intent().setData(it) })
        }
    }

    @Test fun videoGifRedeliveryRegeneratesTheEditedRecipeAfterStageReclamation() = isolated {
        val original = generatedGif()
        val destination = destination("gz-video-recovered.gif")
        val duplicate = destination("gz-video-duplicate.gif")
        val picker = DelayedPicker(original)
        rule.setContent { Workspace(picker) }
        openGifWorkspace()
        gifOption("Open GIF…")
        waitForText("Play")
        rule.onNodeWithText("Reverse").performClick()
        gifOption("Export GIF…")
        val pending = awaitPicker(picker)
        assertTrue(PendingGifRecipe.decode(pending.recipe)?.document?.video?.reverse == true)

        val stage = File(context.cacheDir, "gz-gif-export/${pending.id}.gif")
        assertTrue("Video must finish staging before the picker launches", stage.length() > 0)
        assertTrue(stage.delete())
        recreate(picker)
        assertEquals(pending.id, journal.read(ExportWorkspace.GIF)?.id)
        rule.runOnIdle {
            val code = picker.exportCodes.single()
            picker.deliver(code, destination)
            picker.deliver(code, duplicate)
        }
        waitForText("GIF saved")
        assertFrames(destination, Color.BLUE, Color.RED)
        assertArrayEquals(SENTINEL, bytes(duplicate))
        assertNull(journal.read(ExportWorkspace.GIF))
        assertFalse(stage.exists())

        gifOption("Export GIF…")
        val canceled = awaitPicker(picker, launches = 2)
        val canceledStage = File(context.cacheDir, "gz-gif-export/${canceled.id}.gif")
        assertTrue(canceledStage.length() > 0)
        rule.runOnIdle { picker.deliver(picker.exportCodes.last(), null) }
        waitForText("GIF export cancelled")
        assertNull(journal.read(ExportWorkspace.GIF))
        assertFalse(canceledStage.exists())
    }

    @Test fun legacyPhotoGifReturnsToTheRightRouteAndDropsCanceledRequest() = isolated {
        val project = "Recovery photos"
        val recipe = photoRecipe()
        assertTrue(GifStore.save(context, project, recipe))
        try {
            val untouched = destination("gz-photo-cancel.gif")
            val destination = destination("gz-photo-recovered.gif")
            val picker = DelayedPicker()
            rule.setContent { Workspace(picker) }
            openGifWorkspace()
            gifOption("Open project…")
            rule.onNodeWithText(project).performScrollTo().performClick()
            waitForText("Photos")
            gifOption("Export GIF…")
            val first = awaitPicker(picker)
            assertEquals(project, PendingGifRecipe.decode(first.recipe)?.savedName)
            assertEquals(recipe, PendingGifRecipe.decode(first.recipe)?.document)

            recreate(picker)
            waitForText("Photos")
            rule.runOnIdle { picker.deliver(picker.exportCodes.single(), null) }
            waitForText("GIF export cancelled")
            assertNull(journal.read(ExportWorkspace.GIF))
            assertArrayEquals(SENTINEL, bytes(untouched))

            gifOption("Export GIF…")
            val second = awaitPicker(picker, launches = 2)
            assertEquals(project, PendingGifRecipe.decode(second.recipe)?.savedName)
            recreate(picker, launches = 2)
            waitForText("Photos")
            rule.runOnIdle { picker.deliver(picker.exportCodes.last(), destination) }
            waitForText("GIF exported", substring = true)
            assertFrames(destination, Color.RED, Color.BLUE)
            assertNull(journal.read(ExportWorkspace.GIF))
        } finally {
            GifStore.deleteProject(context, project)
        }
    }

    @Test fun acknowledgedEncodedPreviewReopensBeforeChoosingADestination() {
        when (InstrumentationRegistry.getArguments().getString("gzGifStagePhase")) {
            "seed" -> seedGifStageForProcess()
            "reopen" -> reopenGifStageAfterProcess()
            "seed-unfinished" -> seedGifStageForProcess(unfinished = true)
            "reopen-unfinished" -> reopenGifStageAfterProcess(unfinished = true)
            null -> verifyEncodedPreviewActivityRecovery()
            else -> error("Unknown GIF stage process phase")
        }
    }

    private fun verifyEncodedPreviewActivityRecovery() = isolated {
        val project = "Encoded preview recovery"
        val recipe = photoRecipe()
        val originals = recipe.frames.map(Uri::parse)
        val originalBytes = originals.map(::bytes)
        assertTrue(GifStore.save(context, project, recipe))
        try {
            val named = requireNotNull(GifStore.loadNamed(context, project))
            val output = destination("gz-enc-preview.gif")
            val picker = DelayedPicker()
            rule.setContent { Workspace(picker) }
            openGifWorkspace()
            gifOption("Open project…")
            rule.onNodeWithText(project).performScrollTo().performClick()
            waitForText("Photos")
            rule.onNodeWithText("Output colors", substring = false).performScrollTo().performClick()
            rule.onNodeWithText("Preview encoded GIF", substring = false).performScrollTo().performClick()
            awaitEncodedPreview()

            val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertNotNull(pending.nativeOwnerId)
            assertEquals(named.project, PendingGifRecipe.decode(pending.recipe)?.savedProject)
            val stage = File(context.cacheDir, "gz-gif-export/${pending.stageKey}.gif")
            val encoded = stage.readBytes()
            assertTrue(encoded.isNotEmpty())
            assertArrayEquals(SENTINEL, bytes(output))

            recreate(picker, launches = 0)
            awaitEncodedPreview()
            assertEquals(pending, journal.read(ExportWorkspace.GIF))
            assertArrayEquals(encoded, stage.readBytes())
            assertArrayEquals(SENTINEL, bytes(output))
            assertTrue(picker.exportCodes.isEmpty())
            assertNull(journal.claim(pending, output))

            rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
            val saving = awaitPicker(picker)
            assertEquals(pending.id, saving.id)
            assertEquals(pending.stageKey, saving.stageKey)
            assertEquals(pending.nativeOwnerId, saving.nativeOwnerId)
            assertEquals(pending.restoreNativeDraft, saving.restoreNativeDraft)
            assertEquals(pending.recipe, saving.recipe)
            recreate(picker)
            rule.onNodeWithTag("staged-gif-encoded-preview").assertDoesNotExist()
            assertArrayEquals(SENTINEL, bytes(output))
            rule.runOnIdle { picker.deliver(picker.exportCodes.single(), output) }

            waitForText("GIF exported", substring = true)
            assertArrayEquals(encoded, bytes(output))
            assertFrames(output, Color.RED, Color.BLUE)
            assertEquals(named, GifStore.loadNamed(context, project))
            originals.forEachIndexed { index, uri -> assertArrayEquals(originalBytes[index], bytes(uri)) }
            assertNull(journal.read(ExportWorkspace.GIF))
            assertFalse(stage.exists())
        } finally {
            GifStore.deleteProject(context, project)
        }
    }

    private fun stageHash(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private fun seedGifStageForProcess(unfinished: Boolean = false) {
        val receipt = File(context.filesDir, "gif-stage-process.json")
        assertFalse(receipt.exists())
        assertNull(journal.read(ExportWorkspace.GIF))
        val name = "GIF stage " + UUID.randomUUID().toString().take(8)
        val original = photoRecipe()
        val recipe = if (unfinished) verifyPhotoRecipe(original) else original
        val originalHashes = recipe.frames.map { stageHash(bytes(Uri.parse(it))) }
        val output = destination("gz-cold-stage.gif")
        val picker = DelayedPicker()
        val held = CountDownLatch(1)
        val preparation = GifPreviewPreparation(object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                // The host stops this process while its acknowledged private work is still queued.
                held.countDown()
            }
        })
        var retained = false
        try {
            assertTrue(GifStore.save(context, name, recipe))
            val named = requireNotNull(GifStore.loadNamed(context, name))
            rule.setContent {
                if (unfinished) {
                    CompositionLocalProvider(LocalGifPreviewPreparation provides preparation) { Workspace(picker) }
                } else Workspace(picker)
            }
            openGifWorkspace()
            gifOption("Open project…")
            rule.onNodeWithText(name).performScrollTo().performClick()
            waitForText("Photos")
            rule.onNodeWithText("Output colors", substring = false).performScrollTo().performClick()
            rule.onNodeWithText("Preview encoded GIF", substring = false).performScrollTo().performClick()
            if (unfinished) {
                waitForText("Continue in background")
                assertTrue(held.await(5, TimeUnit.SECONDS))
                rule.onNodeWithText("Continue in background", substring = false).assertIsEnabled().performClick()
                rule.onNodeWithText("Photos", substring = false).assertDoesNotExist()
            } else awaitEncodedPreview()

            val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertTrue(pending.reviewGifBeforeSaving)
            assertNotNull(pending.nativeOwnerId)
            assertNull(pending.destination)
            assertEquals(named.project, PendingGifRecipe.decode(pending.recipe)?.savedProject)
            assertTrue(picker.exportCodes.isEmpty())
            assertArrayEquals(SENTINEL, bytes(output))
            val stage = File(context.cacheDir, "gz-gif-export/${pending.stageKey}.gif")
            if (unfinished) assertFalse(stage.exists())
            else assertTrue(stage.length() > 0L)
            assertEquals(originalHashes, recipe.frames.map { stageHash(bytes(Uri.parse(it))) })
            val saved = JSONObject()
                .put("pid", Process.myPid()).put("name", name).put("output", output.toString())
                .put("request", pending.id).put("stage", pending.stageKey).put("owner", pending.nativeOwnerId)
                .put("recipe", stageHash(pending.recipe.toByteArray(Charsets.UTF_8)))
                .put("sources", JSONArray(recipe.frames)).put("sourceHashes", JSONArray(originalHashes))
            if (!unfinished) saved.put("encoded", stageHash(stage.readBytes()))
            receipt.writeText(saved.toString(), Charsets.UTF_8)
            if (unfinished) {
                Log.i("GzGifStageProcess", "unfinished-seed pid=${Process.myPid()} request=${pending.id} stageAbsent=true")
                CountDownLatch(1).await(75, TimeUnit.SECONDS)
                fail("The host did not stop the live GIF process.")
            } else {
                retained = true
                Log.i("GzGifStageProcess", "seed pid=${Process.myPid()} sha=${saved.getString("encoded")} awaitingDestination=true")
            }
        } finally {
            if (!retained) {
                journal.read(ExportWorkspace.GIF)?.let { journal.discard(it) }
                GifStore.deleteProject(context, name)
                media.forEach { resolver.delete(it, null, null) }
                receipt.delete()
            }
        }
    }

    private fun reopenGifStageAfterProcess(unfinished: Boolean = false) {
        val receipt = File(context.filesDir, "gif-stage-process.json")
        val recorded = JSONObject(receipt.readText(Charsets.UTF_8))
        val pid = Process.myPid()
        val seedPid = recorded.getInt("pid")
        assertNotEquals(seedPid, pid)
        val name = recorded.getString("name")
        val output = Uri.parse(recorded.getString("output"))
        val sources = recorded.getJSONArray("sources")
        val sourceHashes = recorded.getJSONArray("sourceHashes")
        val id = recorded.getString("request")
        val picker = DelayedPicker()
        var restarted: ActivityScenario<MainActivity>? = null
        try {
            val named = requireNotNull(GifStore.loadNamed(context, name))
            val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(id, pending.id)
            assertEquals(recorded.getString("stage"), pending.stageKey)
            assertEquals(recorded.getString("owner"), pending.nativeOwnerId)
            assertEquals(recorded.getString("recipe"), stageHash(pending.recipe.toByteArray(Charsets.UTF_8)))
            assertTrue(pending.reviewGifBeforeSaving)
            assertNull(pending.destination)
            assertEquals(named.project, PendingGifRecipe.decode(pending.recipe)?.savedProject)
            val stage = File(context.cacheDir, "gz-gif-export/${pending.stageKey}.gif")
            if (unfinished) {
                assertFalse(stage.exists())
                assertArrayEquals(SENTINEL, bytes(output))
                restarted = ActivityScenario.launch(MainActivity::class.java)
                rule.waitUntil(25_000) { stage.isFile && stage.length() > 0L }
            }
            val encoded = stage.readBytes()
            val expectedSha = if (unfinished) stageHash(encoded) else recorded.getString("encoded")
            assertEquals(expectedSha, stageHash(encoded))

            val relaunched = restarted
            if (relaunched == null) {
                rule.setContent { Workspace(picker) }
            } else {
                // MainActivity owns the fresh process startup and the resumed preview.
                // Mount the destination picker fixture on it while it is still alive.
                relaunched.onActivity { activity -> activity.setContent { Workspace(picker) } }
                val preview = hasTestTag("staged-gif-encoded-preview")
                val chooser = hasContentDescription("Choose editing workspace")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(preview or chooser).fetchSemanticsNodes().isNotEmpty()
                }
                if (rule.onAllNodes(preview).fetchSemanticsNodes().isEmpty()) openGifWorkspace()
            }
            awaitEncodedPreview()
            assertEquals(pending, journal.read(ExportWorkspace.GIF))
            assertTrue(picker.exportCodes.isEmpty())
            assertNull(journal.claim(pending, output))
            assertArrayEquals(SENTINEL, bytes(output))

            rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
            val picking = awaitPicker(picker)
            assertEquals(id, picking.id)
            assertEquals(pending.stageKey, picking.stageKey)
            assertEquals(pending.recipe, picking.recipe)
            rule.runOnIdle { picker.deliver(picker.exportCodes.single(), output) }
            waitForText("GIF exported", substring = true)
            assertArrayEquals(encoded, bytes(output))
            assertFrames(output, Color.RED, Color.BLUE)
            assertEquals(named, GifStore.loadNamed(context, name))
            repeat(sources.length()) { index ->
                assertEquals(sourceHashes.getString(index), stageHash(bytes(Uri.parse(sources.getString(index)))))
            }
            assertNull(journal.read(ExportWorkspace.GIF))
            assertFalse(stage.exists())
            if (unfinished) {
                Log.i("GzGifStageProcess",
                    "unfinished-reopen seedPid=$seedPid pid=$pid request=$id sha=$expectedSha sameBytes=true originalSources=true")
            } else {
                Log.i("GzGifStageProcess", "reopen seedPid=$seedPid pid=$pid sha=$expectedSha sameBytes=true originalSources=true")
            }
        } finally {
            restarted?.close()
            journal.read(ExportWorkspace.GIF)?.takeIf { it.id == id }?.let { journal.discard(it) }
            GifStore.deleteProject(context, name)
            repeat(sources.length()) { resolver.delete(Uri.parse(sources.getString(it)), null, null) }
            resolver.delete(output, null, null)
            receipt.delete()
        }
    }

    @Test fun unfinishedVerifiedPreviewSurvivesLeavingAndSavesExactStage() =
        verifyPrivatePreviewDeparture(saveEdits = false)

    @Test fun unfinishedVerifiedPreviewCanSaveDirtyProjectBeforeLeaving() =
        verifyPrivatePreviewDeparture(saveEdits = true)

    private fun verifyPrivatePreviewDeparture(saveEdits: Boolean) = isolated {
        val project = "Private GIF preparation"
        val original = photoRecipe()
        val originals = original.frames.map(Uri::parse)
        val originalBytes = originals.map(::bytes)
        val recipe = verifyPhotoRecipe(original)
        val editedRecipe = recipe.copy(photoDirection = GifPhotoDirection.REVERSE)
        assertTrue(GifStore.save(context, project, recipe))

        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val runs = AtomicInteger()
        val preparation = GifPreviewPreparation(object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                Dispatchers.IO.dispatch(context, Runnable {
                    runs.incrementAndGet()
                    entered.countDown()
                    release.await(45, TimeUnit.SECONDS)
                    block.run()
                })
            }
        })
        try {
            val named = requireNotNull(GifStore.loadNamed(context, project))
            val output = destination("gz-enc-background.gif")
            val picker = DelayedPicker()
            rule.setContent {
                CompositionLocalProvider(LocalGifPreviewPreparation provides preparation) { Workspace(picker) }
            }
            openGifWorkspace()
            gifOption("Open project…")
            rule.onNodeWithText(project).performScrollTo().performClick()
            waitForText("Photos")
            assertEquals(recipe, named.content)
            rule.onNodeWithText("Timing", substring = false).performScrollTo().performClick()
            rule.onNodeWithText("Reverse", substring = false).performClick()
            rule.onNodeWithText("Output colors", substring = false).performScrollTo().performClick()
            rule.onNodeWithText("Preview encoded GIF", substring = false).performScrollTo().performClick()
            waitForText("Continue in background")
            assertTrue("Private encoding did not reach the held dispatcher", entered.await(5, TimeUnit.SECONDS))

            val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(PendingExportPhase.PICKING, pending.phase)
            assertTrue(pending.reviewGifBeforeSaving)
            assertNotNull(pending.nativeOwnerId)
            assertEquals(PendingGifRecipe(editedRecipe, project, named.project), PendingGifRecipe.decode(pending.recipe))
            val stage = File(context.cacheDir, "gz-gif-export/${pending.stageKey}.gif")
            assertFalse(stage.exists())
            assertNull(journal.claim(pending, output))

            fun leave() = rule.onNodeWithText("Continue in background", substring = false)
                .assertIsEnabled().performClick()
            fun decision(label: String) = rule.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))

            leave()
            decision("Save").assertIsEnabled()
            decision("Discard").assertIsEnabled()
            decision("Cancel").performClick()
            assertEquals(named, GifStore.loadNamed(context, project))
            assertEquals(pending, journal.read(ExportWorkspace.GIF))
            leave()
            decision(if (saveEdits) "Save" else "Discard").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Photos", substring = false).fetchSemanticsNodes().isEmpty()
            }
            rule.onNodeWithText("Continue in background", substring = false).assertDoesNotExist()
            val retainedProject = requireNotNull(GifStore.loadNamed(context, project))
            if (saveEdits) {
                assertEquals(editedRecipe, retainedProject.content)
                assertEquals(named.project.id, retainedProject.project.id)
                assertNotEquals(named.project.version, retainedProject.project.version)
            } else {
                assertEquals(named, retainedProject)
            }
            val retainedRequest = pending.copy(restoreNativeDraft = saveEdits)
            assertEquals(retainedRequest, journal.read(ExportWorkspace.GIF))
            assertTrue(picker.exportCodes.isEmpty())
            assertArrayEquals(SENTINEL, bytes(output))
            assertFalse(stage.exists())

            release.countDown()
            rule.waitUntil(25_000) { stage.isFile && stage.length() > 0L }
            val encoded = stage.readBytes()
            assertEquals(retainedRequest, journal.read(ExportWorkspace.GIF))
            assertEquals(1, runs.get())
            rule.onNodeWithTag("staged-gif-encoded-preview").assertDoesNotExist()
            assertTrue(picker.exportCodes.isEmpty())

            openGifWorkspace()
            awaitEncodedPreview()
            assertEquals(retainedRequest, journal.read(ExportWorkspace.GIF))
            assertArrayEquals(encoded, stage.readBytes())
            assertArrayEquals(SENTINEL, bytes(output))
            assertTrue(picker.exportCodes.isEmpty())
            rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
            val saving = awaitPicker(picker)
            assertEquals(retainedRequest.copy(reviewGifBeforeSaving = false), saving)
            assertArrayEquals(SENTINEL, bytes(output))
            rule.runOnIdle { picker.deliver(picker.exportCodes.single(), output) }

            waitForText("GIF exported", substring = true)
            assertArrayEquals(encoded, bytes(output))
            assertFrames(output, Color.BLUE, Color.RED)
            assertEquals(retainedProject, GifStore.loadNamed(context, project))
            originals.forEachIndexed { index, uri -> assertArrayEquals(originalBytes[index], bytes(uri)) }
            assertEquals(1, runs.get())
            assertNull(journal.read(ExportWorkspace.GIF))
            assertFalse(stage.exists())
        } finally {
            release.countDown()
            rule.waitUntil(25_000) { !rule.runOnIdle { preparation.isRunning(context.filesDir) } }
            GifStore.deleteProject(context, project)
        }
    }

    @Test fun ambiguousPreviousCopyCanRetryOnlyToANewlyChosenDestination() = isolated {
        val oldDestination = destination("gz-gif-previous-copy.gif")
        val newDestination = destination("gz-gif-new-destination.gif")
        val recipe = photoRecipe()
        val pending = journal.begin(ExportWorkspace.GIF, "image/gif", "retry.gif",
            PendingGifRecipe(recipe, null).encode())
        val claimed = requireNotNull(journal.claim(pending, oldDestination))
        journal.copying(claimed)

        val picker = DelayedPicker()
        rule.setContent { Workspace(picker) }
        waitForText("Resume export")
        rule.onNodeWithText("incomplete or already finished", substring = true).assertIsDisplayed()
        rule.onNode(hasText("Retry export uses the saved settings. To reduce the size, discard this request, choose a smaller canvas and start a new export.",
            substring = true) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        rule.onNodeWithText("Retry export").performClick()
        val replacement = awaitPicker(picker)
        assertNotEquals(pending.id, replacement.id)
        assertEquals(pending.recipe, replacement.recipe)
        assertEquals(recipe, PendingGifRecipe.decode(replacement.recipe)?.document)
        assertNull(replacement.destination)
        assertEquals(listOf(oldDestination.toString()), replacement.uncertainDestinations)
        val oldAlias = oldDestination.buildUpon().appendQueryParameter("retry-alias", "true").build()
        assertNotEquals(oldDestination, oldAlias)
        rule.runOnIdle { picker.deliver(picker.exportCodes.single(), oldAlias) }
        waitForText("earlier GIF export may be incomplete", substring = true)
        assertEquals(PendingExportPhase.RETRY, journal.read(ExportWorkspace.GIF)?.phase)
        assertArrayEquals(SENTINEL, bytes(oldDestination))

        val original = Uri.parse(recipe.frames.first())
        val originalBytes = bytes(original)
        val sourceAlias = original.buildUpon().appendQueryParameter("source-alias", "true").build()
        rule.onNodeWithText("Retry export").assertIsEnabled().performClick()
        rule.waitUntil(25_000) { picker.exportCodes.size == 2 }
        rule.runOnIdle { picker.deliver(picker.exportCodes.last(), sourceAlias) }
        waitForText("Choose a separate destination to keep the original. A new filename alone may not be enough.", substring = true)
        assertEquals(PendingExportPhase.RETRY, journal.read(ExportWorkspace.GIF)?.phase)
        assertArrayEquals(originalBytes, bytes(original))

        rule.onNodeWithText("Retry export").assertIsEnabled().performClick()
        rule.waitUntil(25_000) { picker.exportCodes.size == 3 }
        rule.runOnIdle { picker.deliver(picker.exportCodes.last(), newDestination) }
        waitForText("GIF exported", substring = true)
        assertFrames(newDestination, Color.RED, Color.BLUE)
        assertArrayEquals(SENTINEL, bytes(oldDestination))
        assertArrayEquals(originalBytes, bytes(original))
        assertNull(journal.read(ExportWorkspace.GIF))
    }

    @Test fun failedRetryPublicationKeepsCompletedStageAcrossRecreation() = isolated {
        val original = generatedGif()
        val oldDestination = destination("gz-rv5-uncertain-destination.gif")
        val newDestination = destination("gz-rv5-retried-destination.gif")
        val picker = DelayedPicker(original)
        rule.setContent { Workspace(picker) }
        openGifWorkspace()
        gifOption("Open GIF…")
        waitForText("Play")
        rule.onNodeWithText("Reverse").performClick()
        gifOption("Export GIF…")
        val pending = awaitPicker(picker)
        val stage = File(context.cacheDir, "gz-gif-export/${pending.id}.gif")
        val verifiedBytes = stage.readBytes()
        assertTrue(verifiedBytes.isNotEmpty())

        val claimed = requireNotNull(journal.claim(pending, oldDestination))
        journal.copying(claimed)
        val prior = requireNotNull(journal.read(ExportWorkspace.GIF))
        assertEquals(PendingExportPhase.COPYING, prior.phase)
        assertNull(prior.stageId)
        val journalFile = File(context.filesDir, "pending-exports/GIF.json")
        val priorJournal = journalFile.readBytes()
        val collision = File(journalFile.path + ".new")
        check(collision.mkdir())
        val occupant = File(collision, "held")
        try {
            occupant.writeText("Occupied publication path")
            recreate(picker)
            waitForText("Resume export")
            rule.onNodeWithText("Retry export").performClick()
            waitForText("GIF export could not start a retry.", substring = true)
            assertEquals(prior, journal.read(ExportWorkspace.GIF))
            assertArrayEquals(priorJournal, journalFile.readBytes())
            assertArrayEquals(verifiedBytes, stage.readBytes())
            assertArrayEquals(SENTINEL, bytes(oldDestination))
            rule.runOnIdle { assertEquals(1, picker.exportCodes.size) }

            recreate(picker)
            waitForText("Resume export")
            assertEquals(prior, journal.read(ExportWorkspace.GIF))
            assertArrayEquals(verifiedBytes, stage.readBytes())
        } finally {
            occupant.delete()
            collision.delete()
        }

        rule.onNodeWithText("Retry export").performClick()
        val retry = awaitPicker(picker, launches = 2)
        assertNotEquals(prior.id, retry.id)
        assertEquals(prior.id, retry.stageId)
        assertEquals(prior.recipe, retry.recipe)
        assertEquals(prior.nativeOwnerId ?: prior.id, retry.nativeOwnerId)
        assertEquals(prior.restoreNativeDraft, retry.restoreNativeDraft)
        assertNull(retry.destination)
        assertFalse(File(stage.parentFile, "${retry.id}.gif").exists())
        assertArrayEquals(verifiedBytes, stage.readBytes())
        recreate(picker, launches = 2)
        assertEquals(retry, journal.read(ExportWorkspace.GIF))
        assertArrayEquals(verifiedBytes, stage.readBytes())
        rule.runOnIdle { picker.deliver(picker.exportCodes.last(), newDestination) }
        waitForText("GIF saved")
        assertArrayEquals(verifiedBytes, bytes(newDestination))
        assertFrames(newDestination, Color.BLUE, Color.RED)
        assertArrayEquals(SENTINEL, bytes(oldDestination))
        assertNull(journal.read(ExportWorkspace.GIF))
        assertFalse(stage.exists())
    }

    @Composable
    private fun Workspace(picker: DelayedPicker) {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
            MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen() }
        }
    }

    private fun gifOption(label: String) {
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText(label).performClick()
    }

    private fun openGifWorkspace() {
        rule.onNodeWithContentDescription("Choose editing workspace").performClick()
        rule.onNodeWithText("GIF maker").performClick()
    }

    private fun recreate(picker: DelayedPicker, launches: Int = 1) {
        val original = rule.activity
        rule.activityRule.scenario.recreate()
        rule.activityRule.scenario.onActivity { recreated ->
            assertNotSame(original, recreated)
            recreated.setContent { Workspace(picker) }
        }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(launches, picker.exportCodes.size) }
    }

    private fun awaitEncodedPreview() {
        rule.waitUntil(25_000) {
            rule.onAllNodesWithTag("staged-gif-encoded-preview").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitPicker(picker: DelayedPicker, launches: Int = 1) =
        run {
            rule.waitUntil(25_000) { picker.exportCodes.size == launches }
            requireNotNull(journal.read(ExportWorkspace.GIF)).also {
                assertEquals(PendingExportPhase.PICKING, it.phase)
            }
        }

    private fun verifyPhotoRecipe(original: GifDocument): GifDocument {
        val track = GifPhotoTrack(original.frames.map { source ->
            GifPhotoFrame(UUID.randomUUID().toString(), source, original.delayMs,
                GifPhotoSource.verify(context, Uri.parse(source), expected = null, checkActive = {}))
        })
        return original.copy(photoTrack = track)
    }

    private fun photoRecipe(): GifDocument = GifDocument(
        frames = listOf(image("gz-recover-red.png", Color.RED), image("gz-recover-blue.png", Color.BLUE))
            .map { it.toString() },
        delayMs = 450,
        size = GifSize.SMALL,
        forever = false
    )

    private fun bitmap(color: Int): Bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        .apply { eraseColor(color) }

    private fun image(name: String, color: Int): Uri = publish(name, "image/png") { output ->
        val picture = bitmap(color)
        try { check(picture.compress(Bitmap.CompressFormat.PNG, 100, output)) }
        finally { picture.recycle() }
    }

    private fun generatedGif(): Uri = publish("gz-recovery-two-colors.gif", "image/gif") { output ->
        val doc = GifDocument(frames = listOf("content://test/red", "content://test/blue"),
            delayMs = 450, size = GifSize.SMALL, forever = false)
        GifEncoder.write(output, doc) { bitmap(if (it == 0) Color.RED else Color.BLUE) }
    }

    private fun destination(name: String): Uri = publish(name, "image/gif") { it.write(SENTINEL) }

    private fun publish(name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        media += uri
        requireNotNull(resolver.openOutputStream(uri)).use(write)
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun assertFrames(uri: Uri, first: Int, last: Int) {
        val encoded = bytes(uri)
        val animation = requireNotNull(Movie.decodeByteArray(encoded, 0, encoded.size))
        assertEquals(900, animation.duration())
        val frame = Bitmap.createBitmap(animation.width(), animation.height(), Bitmap.Config.ARGB_8888)
        try {
            animation.setTime(100)
            animation.draw(Canvas(frame), 0f, 0f)
            assertEquals(first, frame.getPixel(frame.width / 2, frame.height / 2))
            animation.setTime(600)
            animation.draw(Canvas(frame), 0f, 0f)
            assertEquals(last, frame.getPixel(frame.width / 2, frame.height / 2))
        } finally { frame.recycle() }
    }

    private fun waitForText(text: String, substring: Boolean = false) {
        rule.waitUntil(25_000) {
            rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun isolated(test: () -> Unit) {
        try {
            journal.read(ExportWorkspace.GIF)?.let { journal.discard(it) }
            test()
        } finally {
            journal.read(ExportWorkspace.GIF)?.let { journal.discard(it) }
            media.forEach { resolver.delete(it, null, null) }
        }
    }

    private companion object {
        val SENTINEL = byteArrayOf(14, 27, 39, 54)
    }
}

package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.BitSet
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Returning an exact original at its existing locator refreshes pixels without authoring an edit. */
@RunWith(AndroidJUnit4::class)
class GifPhotoRelinkTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver
    private val media = mutableListOf<Uri>()
    @Volatile private var current = GifDocument()
    @Volatile private var retained = GifWorkspaceSession()
    private var phase = "setup"

    @Test fun sameLocatorOriginalRestoresPreviewWithoutAnEdit() {
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "r-").toFile()
        val cache = File(folder, "cache").apply { check(mkdirs()) }
        val heldCache = File(folder, "held-photo-verification").apply { check(mkdir()) }
        val heldReader = AtomicReference<GifHeldPhotoSourceRead?>()
        val storage = object : ContextWrapper(rule.activity) {
            override fun getFilesDir(): File = folder
            override fun getCacheDir(): File = heldReader.get()?.cacheDirectory() ?: cache
            override fun getContentResolver(): ContentResolver =
                heldReader.get()?.scopedResolver() ?: super.getContentResolver()
            override fun getApplicationContext(): Context = this
        }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val picker = Picker()
        val journal = PendingExportJournal(folder)
        var bodyFailure: Throwable? = null
        var expectedDocument: GifDocument? = null
        var publications: GifRelinkPublications? = null
        var departureCalls = 0
        var canceledDrainStarted = false
        var canceledReaderDrained = false
        var journeyVerified = false
        fun drainCanceledReader(cutoff: Long = SystemClock.uptimeMillis() + HELD_GIF_READ_MS) {
            check(!canceledDrainStarted) { "Canceled PHOTO reader cleanup was already requested" }
            canceledDrainStarted = true
            requireNotNull(heldReader.get()).drain(cutoff)
            canceledReaderDrained = true
        }
        try {
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            val originals = colors.mapIndexed { index, color ->
                val payload = png(color)
                assertOriginalPixels(payload, color)
                publish("r$index.png", "image/png", payload) to payload
            }
            val red = originals[0].first
            val blue = originals[2].first
            val redBytes = originals[0].second
            val blueBytes = originals[2].second
            val canceledAlternate = publish("canceled-red-alias.png", "image/png", redBytes)
            check(originals.none { it.first == canceledAlternate }) { "The canceled locator must be new" }
            assertArrayEquals(redBytes, bytes(canceledAlternate))
            val sentinel = byteArrayOf(19, 39, 59, 79)
            val beforeOutput = publish("before.gif", "image/gif", sentinel)
            val afterOutput = publish("after.gif", "image/gif", sentinel)
            val holds = listOf(230, 470, 310)
            val frames = originals.mapIndexed { index, (uri, payload) ->
                GifPhotoFrame(UUID.randomUUID().toString(), uri.toString(), holds[index],
                    ProMaskSourceRef(digest(payload), payload.size.toLong(), ProPixelSize(32, 32)))
            }
            val initial = GifDocument(frames = frames.map { it.uri }, size = GifSize.SMALL,
                forever = false, repeatCount = 2, photoTrack = GifPhotoTrack(frames))
            val baseName = "Relink base"
            val workName = "Relink edited"
            assertTrue(GifStore.save(storage, baseName, initial))
            val base = requireNotNull(GifStore.loadNamed(storage, baseName))
            val baseBytes = projectBytes(storage, baseName)
            current = GifDocument()
            retained = GifWorkspaceSession()
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    var document by remember { mutableStateOf(GifDocument()) }
                    var session by remember { mutableStateOf(GifWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            GifMakerScreenContent(document, {
                                publications?.document(it)
                                document = it
                                current = it
                            }, { departureCalls++ }, {}, session, {
                                publications?.session(it)
                                session = it
                                retained = it
                            })
                        }
                    }
                }
            }

            phase = "open verified named timeline"
            openNamed(baseName, initial)
            action("Photos")
            awaitPreview(Color.RED)
            phase = "author the existing reorder"
            action("Later →")
            val edited = initial.withPhotoTrack(GifPhotoTrack(listOf(frames[1], frames[0], frames[2])))
            expectedDocument = edited
            await("the selected red frame moves to Photo 2") { current == edited }
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            awaitPreview(Color.RED)
            saveAs(storage, workName, edited)
            val working = requireNotNull(GifStore.loadNamed(storage, workName))
            val workingBytes = projectBytes(storage, workName)
            val unchangedSession = rule.runOnIdle { retained }
            assertTrue(unchangedSession.history.undo.isNotEmpty())
            assertEquals(initial, unchangedSession.history.undo.last().document)
            assertEquals(1, unchangedSession.photoIndex)
            assertEquals(working.project, unchangedSession.identity?.project)
            await("the edited timeline has a complete acknowledged recovery capture") {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == edited && it.session == unchangedSession
                } == true
            }

            phase = "export actual pre-loss baseline"
            val baseline = export(beforeOutput, sentinel, 1, picker, journal)
            assertAnimation(baseline)
            assertArrayEquals(sentinel, bytes(afterOutput))
            val beforeLoss = requireNotNull(GifRootRecoveryStore.read(storage).draft)
            assertEquals(edited, beforeLoss.capture.document)
            assertEquals(unchangedSession, beforeLoss.capture.session)

            fun assertFiles(expectedRed: ByteArray) {
                assertArrayEquals(expectedRed, bytes(red))
                originals.drop(1).forEach { (uri, payload) -> assertArrayEquals(payload, bytes(uri)) }
                assertEquals(base, GifStore.loadNamed(storage, baseName))
                assertEquals(working, GifStore.loadNamed(storage, workName))
                assertArrayEquals(baseBytes, projectBytes(storage, baseName))
                assertArrayEquals(workingBytes, projectBytes(storage, workName))
                assertArrayEquals(baseline, bytes(beforeOutput))
                assertArrayEquals(sentinel, bytes(afterOutput))
                assertNull(journal.read(ExportWorkspace.GIF))
                assertEquals(1, picker.exportCount)
            }
            fun assertLiveUnchanged() {
                rule.runOnIdle {
                    assertEquals(edited, current)
                    assertEquals(unchangedSession, retained)
                }
                rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            }

            phase = "observe changed selected source fail"
            overwrite(red, blueBytes)
            action("Photo 3")
            awaitPreview(Color.BLUE)
            action("Photo 2")
            await("the changed verified Photo 2 has no rendered preview") {
                rule.onAllNodesWithContentDescription("Animated GIF frame preview", substring = false)
                    .fetchSemanticsNodes().isEmpty()
            }
            actionReady("Relink original photo…")
            await("recovery retains the last successfully rendered Photo 3") {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == edited && it.revision == unchangedSession.contentRevision &&
                        it.session.photoIndex == 2 && it.session.photoChromeVisible
                } == true
            }
            val failed = GifRootRecoveryStore.read(storage)
            val failedCapture = requireNotNull(failed.draft).capture
            assertEquals(beforeLoss.capture,
                failedCapture.copy(session = failedCapture.session.copy(photoIndex = 1)))
            assertLiveUnchanged()
            assertFiles(blueBytes)

            phase = "cancel actual relink picker"
            action("Relink original photo…")
            await("first original picker launches") { picker.sourceCount == 1 }
            rule.runOnIdle { picker.deliverSource(null) }
            actionReady("Relink original photo…")
            assertEquals(1, picker.sourceDeliveries)
            assertLiveUnchanged()
            assertEquals(failed, GifRootRecoveryStore.read(storage))
            assertFiles(blueBytes)

            phase = "refuse different original bytes"
            action("Relink original photo…")
            await("second original picker launches") { picker.sourceCount == 2 }
            val refusal = "This file could not be verified as the original photo. No edits changed."
            val automaticClock = rule.mainClock.autoAdvance
            try {
                rule.mainClock.autoAdvance = false
                rule.runOnIdle { picker.deliverSource(blue) }
                await("wrong bytes produce the actual source-verification refusal") {
                    rule.mainClock.advanceTimeByFrame()
                    rule.onAllNodesWithText(refusal, substring = false).fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithText(refusal, substring = false).assertIsDisplayed()
            } finally {
                rule.mainClock.autoAdvance = automaticClock
            }
            actionReady("Relink original photo…")
            assertEquals(2, picker.sourceDeliveries)
            assertLiveUnchanged()
            assertEquals(failed, GifRootRecoveryStore.read(storage))
            rule.onNodeWithContentDescription("Animated GIF frame preview", substring = false).assertDoesNotExist()
            assertFiles(blueBytes)

            phase = "cancel a selected byte-identical alternate during its actual source read"
            action("Relink original photo…")
            await("third original picker launches") { picker.sourceCount == 3 }
            val delayed = GifHeldPhotoSourceRead(rule.activity, heldCache, canceledAlternate, redBytes)
            check(heldReader.compareAndSet(null, delayed))
            val heldClock = rule.mainClock.autoAdvance
            try {
                rule.mainClock.autoAdvance = false
                val host = rule.activity
                val selectedPhoto = hasText("Photo 2", substring = false)
                val root = requireNotNull(rule.onNode(selectedPhoto).fetchSemanticsNode().root as? ViewRootForTest)
                val (inputWindow, expectedGeneration) = rule.runOnUiThread {
                    val inputWindow = GifRelinkInputWindow(
                        host, host.window.decorView, root, requireNotNull(root.view.windowToken))
                    val refusal = inputWindow.windowRefusal(rule.activity)
                    check(refusal == null) { "Named PHOTO input before delivery: $refusal" }
                    inputWindow to generation.intValue
                }
                val cutoff = SystemClock.uptimeMillis() + HELD_GIF_READ_MS
                delayed.arm(cutoff)
                val delivered = rule.runOnIdle {
                    check(publications == null && departureCalls == 0)
                    publications = GifRelinkPublications()
                    picker.deliverSource(canceledAlternate)
                }
                val stage = delayed.awaitBlockedStage()
                val checking = hasText("Checking the selected replacement…", substring = false)
                val canceled = hasText("Photo check canceled.", substring = false)
                fun readFocusedPhotoNode(
                    label: String, matcher: SemanticsMatcher, blocked: Boolean, observe: (String) -> Unit = {}
                ): String? = rule.runOnUiThread {
                    remainingHeldGifRead(cutoff, label)
                    val refusal = inputWindow.refusal(rule.activity, selectedPhoto, matcher,
                        mounted.value && generation.intValue == expectedGeneration &&
                            current == edited && retained == unchangedSession && departureCalls == 0,
                        delivered.ordinal == 3 && delivered.uri == canceledAlternate &&
                            picker.completedSourceDelivery() === delivered && heldReader.get() === delayed,
                        if (blocked) delayed::assertBlocked else null)
                    val sampled = refusal ?: "admitted"
                    observe(sampled)
                    try {
                        remainingHeldGifRead(cutoff, label)
                    } catch (expired: IllegalStateException) {
                        expired.addSuppressed(AssertionError("$label sample=$sampled"))
                        throw expired
                    }
                    refusal
                }
                fun awaitFocusedPhotoNode(label: String, matcher: SemanticsMatcher, blocked: Boolean) {
                    var first: String? = null
                    var latest: String? = null
                    try {
                        await(label, remainingHeldGifRead(cutoff, label)) {
                            rule.mainClock.advanceTimeByFrame()
                            readFocusedPhotoNode(label, matcher, blocked) { observed ->
                                if (first == null) first = observed
                                latest = observed
                            } == null
                        }
                        remainingHeldGifRead(cutoff, label)
                    } catch (failure: Throwable) {
                        failure.addSuppressed(AssertionError(
                            "$label: first=${first ?: "no sample"}; latest=${latest ?: "no sample"}"))
                        throw failure
                    }
                }
                FileInputStream(stage).use { stageInput ->
                    awaitFocusedPhotoNode("focused PHOTO editor shows the actual verification", checking, blocked = true)
                    val backRefusal = readFocusedPhotoNode("native Back admission", checking, blocked = true)
                    check(backRefusal == null) { "Native Back refused: $backRefusal" }
                    val instrumentation = InstrumentationRegistry.getInstrumentation()
                    remainingHeldGifRead(cutoff, "native Back dispatch")
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    awaitFocusedPhotoNode("focused PHOTO editor shows the native cancellation", canceled, blocked = true)
                    rule.runOnIdle {
                        assertEquals("Native Back must not leave the named PHOTO workspace", 0, departureCalls)
                        requireNotNull(publications).assertUnchanged(unchangedSession)
                    }
                    val releaseRefusal = readFocusedPhotoNode("valid late byte release", canceled, blocked = true)
                    check(releaseRefusal == null) { "Late release refused: $releaseRefusal" }
                    delayed.releaseAndVerify(stage, stageInput)
                }
                drainCanceledReader(cutoff)
                delayed.assertRetired()
                awaitFocusedPhotoNode("same owner enables relink after the canceled reader retires",
                    hasText("Relink original photo…", substring = false) and hasClickAction() and isEnabled(), blocked = false)
            } finally {
                rule.mainClock.autoAdvance = heldClock
            }
            assertEquals(3, picker.sourceDeliveries)
            assertLiveUnchanged()
            rule.runOnIdle {
                assertEquals(0, departureCalls)
                requireNotNull(publications).assertUnchanged(unchangedSession)
            }
            assertEquals(failed, GifRootRecoveryStore.read(storage))
            rule.onNodeWithContentDescription("Animated GIF frame preview", substring = false).assertDoesNotExist()
            assertArrayEquals(redBytes, bytes(canceledAlternate))
            assertFiles(blueBytes)

            phase = "recover exact original at the unchanged locator"
            overwrite(red, redBytes)
            assertArrayEquals(redBytes, bytes(red))
            action("Relink original photo…")
            await("fourth original picker launches") { picker.sourceCount == 4 }
            rule.runOnIdle { picker.deliverSource(red) }
            // Do not select, edit or remount here: any of those would hide a missing retry.
            // The canvas tap below only hides chrome after the image already exists.
            awaitPreview(Color.RED)
            actionReady("Relink original photo…")
            assertEquals(4, picker.sourceDeliveries)
            assertLiveUnchanged()
            await("the restored selected frame is acknowledged without an edit") {
                GifRootRecoveryStore.read(storage).draft?.capture == beforeLoss.capture
            }
            val restored = requireNotNull(GifRootRecoveryStore.read(storage).draft)
            assertEquals(beforeLoss.sources, restored.sources)
            GifRootRecoveryStore.verify(storage, restored) {}
            delayed.assertRetired()
            rule.runOnIdle {
                assertEquals(0, departureCalls)
                requireNotNull(publications).assertUnchanged(unchangedSession)
                publications = null
            }
            assertArrayEquals(redBytes, bytes(canceledAlternate))
            assertFiles(redBytes)

            phase = "undo and redo only the authored reorder"
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            await("Undo restores the original photo order") { current == initial }
            awaitPreview(Color.RED)
            await("Undo advances exactly one authored revision") {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == initial && it.revision == unchangedSession.contentRevision + 1
                } == true
            }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            await("Redo restores the edited photo order") { current == edited }
            awaitPreview(Color.RED)
            await("Redo advances exactly one authored revision") {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == edited && it.revision == unchangedSession.contentRevision + 2
                } == true
            }
            assertFiles(redBytes)

            phase = "save and freshly reopen the restored named work"
            option("Save project")
            await("Save persists the completed Undo/Redo session") {
                retained.contentRevision == unchangedSession.contentRevision + 2 &&
                    GifStore.loadNamed(storage, workName)?.content == edited
            }
            actionReady("Photos")
            val saved = requireNotNull(GifStore.loadNamed(storage, workName))
            assertEquals(working, saved)
            assertArrayEquals(workingBytes, projectBytes(storage, workName))
            val priorOwner = requireNotNull(retained.identity).ownerId
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                current = GifDocument()
                retained = GifWorkspaceSession()
                generation.intValue++
                mounted.value = true
            }
            openNamed(workName, edited)
            await("fresh named open owns the exact restored recipe") {
                retained.identity?.project == saved.project && retained.identity?.ownerId != priorOwner
            }
            awaitPreview(Color.GREEN)
            phase = "export and independently inspect the restored sequence"
            val emitted = export(afterOutput, sentinel, 2, picker, journal)
            assertArrayEquals("Relink, history and fresh named open preserve every encoded byte", baseline, emitted)
            assertAnimation(emitted)
            rule.runOnIdle { assertEquals(edited, current) }
            assertEquals(base, GifStore.loadNamed(storage, baseName))
            assertEquals(saved, GifStore.loadNamed(storage, workName))
            assertArrayEquals(baseBytes, projectBytes(storage, baseName))
            assertArrayEquals(workingBytes, projectBytes(storage, workName))
            originals.forEach { (uri, payload) -> assertArrayEquals(payload, bytes(uri)) }
            assertArrayEquals(baseline, bytes(beforeOutput))
            assertEquals(4, picker.sourceCount)
            assertEquals(4, picker.sourceDeliveries)
            assertEquals(2, picker.exportCount)
            assertEquals(2, picker.exportDeliveries)
            assertArrayEquals(redBytes, bytes(canceledAlternate))
            journeyVerified = true
        } catch (failure: Throwable) {
            runCatching {
                "phase=$phase; currentMatches=" + (current == expectedDocument) +
                    "; owner=" + retained.identity?.ownerId + "; revision=" + retained.contentRevision +
                    "; photoIndex=" + retained.photoIndex + "; undo=" + retained.history.undo.size +
                    "; redo=" + retained.history.redo.size + "; sourcePickers=" + picker.sourceCount +
                    "; sourceResults=" + picker.sourceDeliveries + "; exportPickers=" + picker.exportCount +
                    "; journal=" + journal.read(ExportWorkspace.GIF)?.phase
            }.onSuccess { failure.addSuppressed(AssertionError(it)) }
                .onFailure { failure.addSuppressed(it) }
            bodyFailure = failure
            throw failure
        } finally {
            var cleanupFailure: Throwable? = null
            fun cleanup(action: () -> Unit) {
                try {
                    action()
                } catch (failure: Throwable) {
                    val first = bodyFailure ?: cleanupFailure
                    if (first == null) cleanupFailure = failure
                    else if (first !== failure) first.addSuppressed(failure)
                }
            }
            var detached = false
            cleanup {
                rule.runOnUiThread {
                    rule.activityRule.scenario.onActivity { activity ->
                        activity.setContentView(android.widget.FrameLayout(activity))
                    }
                }
                detached = true
            }
            if (heldReader.get() != null && !canceledDrainStarted) cleanup { drainCanceledReader() }
            // Any failed journey can leave an ordinary source reader alive even after the held URI drains.
            if (journeyVerified && canceledReaderDrained && detached) cleanup {
                media.forEach { resolver.delete(it, null, null) }
                check(folder.deleteRecursively())
            }
            cleanupFailure?.let { throw it }
        }
    }

    private fun await(description: String, timeout: Long = 20_000L, condition: () -> Boolean) =
        rule.waitUntil("$phase: $description", timeout, condition)

    private fun actionReady(label: String) {
        val action = hasText(label, substring = false) and hasClickAction() and isEnabled()
        await("enabled action '$label'") { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
    }

    private fun action(label: String) {
        actionReady(label)
        rule.onNode(hasText(label, substring = false) and hasClickAction() and isEnabled())
            .performScrollTo().performClick()
    }

    private fun option(label: String) {
        actionReady("Options")
        rule.onNode(hasText("Options", substring = false) and hasClickAction() and isEnabled()).performClick()
        action(label)
    }

    private fun openNamed(name: String, expected: GifDocument) {
        option("Open project…")
        action(name)
        await("named project '$name' opens its expected recipe") {
            current == expected && retained.identity?.project?.name == name
        }
        actionReady("Photos")
    }

    private fun saveAs(context: Context, name: String, expected: GifDocument) {
        option("Save project as…")
        rule.onNode(hasSetTextAction()).performTextReplacement(name)
        rule.onNodeWithText("Save", substring = false).assertIsEnabled().performClick()
        await("named copy '$name' saves its expected recipe and owner") {
            GifStore.loadNamed(context, name)?.content == expected &&
                retained.identity?.project?.name == name
        }
        actionReady("Photos")
    }

    private fun awaitPreview(color: Int) {
        val preview = rule.onNodeWithContentDescription("Animated GIF frame preview", substring = false)
        await("the actual selected-photo preview appears") {
            rule.onAllNodesWithContentDescription("Animated GIF frame preview", substring = false)
                .fetchSemanticsNodes().size == 1
        }
        fun tapCanvas() = preview.performTouchInput { click(Offset(width / 2f, height * .32f)) }
        tapCanvas()
        rule.onNodeWithTag("workspace-options").assertDoesNotExist()
        try {
            await("the unobscured preview center equals $color") {
                val picture = preview.captureToImage().asAndroidBitmap()
                try { picture.getPixel(picture.width / 2, picture.height / 2) == color }
                finally { picture.recycle() }
            }
        } finally {
            tapCanvas()
            rule.onNodeWithTag("workspace-options").assertIsDisplayed()
        }
    }

    private fun export(destination: Uri, sentinel: ByteArray, ordinal: Int,
        picker: Picker, journal: PendingExportJournal): ByteArray {
        option("Export GIF…")
        await("export picker $ordinal launches", 45_000L) { picker.exportCount == ordinal }
        assertArrayEquals(sentinel, bytes(destination))
        rule.runOnIdle { picker.deliverExport(destination) }
        await("export $ordinal publishes a GIF and clears its journal", 45_000L) {
            bytes(destination).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
        }
        return bytes(destination)
    }

    @Suppress("DEPRECATION")
    private fun assertAnimation(payload: ByteArray) {
        assertEquals(GifStructure(listOf(47, 23, 31), 2), readGif(payload))
        val movie = requireNotNull(Movie.decodeByteArray(payload, 0, payload.size))
        assertEquals(1_010, movie.duration())
        assertEquals(320, movie.width())
        assertEquals(320, movie.height())
        val decoded = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(decoded)
            val pixels = IntArray(320 * 320)
            for ((time, color) in listOf(235 to Color.GREEN, 585 to Color.RED, 855 to Color.BLUE)) {
                decoded.eraseColor(Color.TRANSPARENT)
                movie.setTime(time)
                movie.draw(canvas, 0f, 0f)
                decoded.getPixels(pixels, 0, 320, 0, 0, 320, 320)
                assertTrue("Decoded GIF frame at $time ms has the independently expected pixels",
                    pixels.all { it == color })
            }
        } finally { decoded.recycle() }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            java.io.ByteArrayOutputStream().also {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun assertOriginalPixels(payload: ByteArray, color: Int) {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(payload, 0, payload.size))
        try {
            assertEquals(32, bitmap.width)
            assertEquals(32, bitmap.height)
            val pixels = IntArray(32 * 32)
            bitmap.getPixels(pixels, 0, 32, 0, 0, 32, 32)
            assertTrue(pixels.all { it == color })
        } finally { bitmap.recycle() }
    }

    private fun digest(payload: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

    private fun projectBytes(context: Context, name: String): ByteArray =
        File(context.filesDir, "gz_gif_projects/" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8)) + ".gzgif").readBytes()

    private fun publish(label: String, mime: String, payload: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, UUID.randomUUID().toString().take(8) + "-" + label)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        media += uri
        overwrite(uri, payload)
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun overwrite(uri: Uri, payload: ByteArray) {
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(payload) }
    }

    private fun bytes(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private class Picker : ActivityResultRegistryOwner {
        data class SourceDelivery(val ordinal: Int, val uri: Uri?)

        private var sourceCode: Int? = null
        private var lastSourceDelivery: SourceDelivery? = null
        private var exportCode: Int? = null
        @Volatile var sourceCount = 0
            private set
        @Volatile var sourceDeliveries = 0
            private set
        @Volatile var exportCount = 0
            private set
        @Volatile var exportDeliveries = 0
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertArrayEquals(arrayOf("image/*"), input as Array<*>)
                        sourceCode = requestCode
                        sourceCount++
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                        exportCode = requestCode
                        exportCount++
                    }
                    else -> error("Unexpected picker contract")
                }
            }
        }
        fun deliverSource(uri: Uri?): SourceDelivery {
            val code = requireNotNull(sourceCode)
            sourceCode = null
            check(activityResultRegistry.dispatchResult(code,
                if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                uri?.let { Intent().setData(it) }))
            sourceDeliveries++
            return SourceDelivery(sourceCount, uri).also { lastSourceDelivery = it }
        }

        fun completedSourceDelivery(): SourceDelivery? = lastSourceDelivery?.takeIf {
            sourceCode == null && sourceCount == it.ordinal && sourceDeliveries == it.ordinal
        }

        fun deliverExport(uri: Uri) {
            val code = requireNotNull(exportCode)
            exportCode = null
            check(activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri)))
            exportDeliveries++
        }
    }

    private data class GifStructure(val delays: List<Int>, val repeats: Int?)

    private fun ByteArray.startsWithGif(): Boolean =
        size >= 13 && copyOfRange(0, 6).toString(Charsets.US_ASCII) == "GIF89a"

    /** Independent container check: parse the actual image controls and Netscape loop extension. */
    private fun readGif(bytes: ByteArray): GifStructure {
        assertTrue(bytes.startsWithGif())
        var offset = 13
        fun byte(): Int = bytes[offset++].toInt() and 255
        fun paletteSize(packed: Int): Int = if (packed and 0x80 == 0) 0 else 3 * (2 shl (packed and 7))
        fun skipBlocks() {
            while (true) {
                val count = byte()
                if (count == 0) return
                offset += count
            }
        }
        offset += paletteSize(bytes[10].toInt() and 255)
        var delay: Int? = null
        var repeats: Int? = null
        val delays = mutableListOf<Int>()
        while (true) when (byte()) {
            0x21 -> when (byte()) {
                0xF9 -> {
                    assertEquals(4, byte())
                    byte()
                    val low = byte()
                    delay = low or (byte() shl 8)
                    byte()
                    assertEquals(0, byte())
                }
                0xFF -> {
                    val length = byte()
                    val name = bytes.copyOfRange(offset, offset + length).toString(Charsets.US_ASCII)
                    offset += length
                    if (name == "NETSCAPE2.0") {
                        assertEquals(3, byte())
                        assertEquals(1, byte())
                        val low = byte()
                        repeats = low or (byte() shl 8)
                        assertEquals(0, byte())
                    } else skipBlocks()
                }
                else -> skipBlocks()
            }
            0x2C -> {
                offset += 8
                val localPalette = paletteSize(byte())
                offset += localPalette
                byte()
                skipBlocks()
                delays += requireNotNull(delay)
                delay = null
            }
            0x3B -> {
                assertEquals(bytes.size, offset)
                return GifStructure(delays, repeats)
            }
            else -> error("Unexpected GIF block")
        }
    }
}

private class GifRelinkInputWindow(
    private val activity: ComponentActivity,
    private val decor: View,
    private val root: ViewRootForTest,
    private val token: IBinder
) {
    fun windowRefusal(active: ComponentActivity): String? {
        val editor = root.view
        return when {
            active !== activity -> "Activity changed"
            activity.window.decorView !== decor -> "Activity decor changed"
            !decor.isAttachedToWindow -> "Activity decor detached"
            !editor.isAttachedToWindow -> "PHOTO root detached"
            editor.rootView !== decor -> "PHOTO root belongs to a different decor"
            decor.windowToken != token -> "Activity window token changed"
            editor.windowToken != token -> "PHOTO input window token changed"
            !decor.hasWindowFocus() -> "Activity decor lacks input focus"
            !editor.hasWindowFocus() -> "PHOTO root lacks input focus"
            else -> null
        }
    }

    // Called on Main. Inspect the live root directly without invoking a Compose test wait.
    fun refusal(
        active: ComponentActivity, selected: SemanticsMatcher, target: SemanticsMatcher,
        ownerMatches: Boolean, requestMatches: Boolean, assertHeldRead: (() -> Unit)?
    ): String? {
        windowRefusal(active)?.let { return it }
        if (!ownerMatches) return "Named PHOTO owner, generation or history changed"
        if (!requestMatches) return "Selected PHOTO locator delivery or reader no longer matches"
        val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
        val photo = nodes.filter(selected::matches)
        if (photo.size != 1) return "Current Photo 2 count expected=1 observed=${photo.size}"
        nodeRefusal(photo.single(), "Current Photo 2")?.let { return it }
        if (!isSelected().matches(photo.single())) return "Current Photo 2 is not selected"
        val matches = nodes.filter(target::matches)
        if (matches.size != 1) return "Current target count expected=1 observed=${matches.size}"
        nodeRefusal(matches.single(), "Current target")?.let { return it }
        assertHeldRead?.invoke()
        return null
    }

    private fun nodeRefusal(node: SemanticsNode, label: String): String? = when {
        node.root !== root -> "$label belongs to a different PHOTO root"
        !node.layoutInfo.isAttached -> "$label is detached"
        !node.layoutInfo.isPlaced -> "$label is not placed"
        node.boundsInWindow.isEmpty -> "$label has no visible bounds"
        else -> null
    }
}

private class GifRelinkPublications {
    private val documents = mutableListOf<GifDocument>()
    private val sessions = mutableListOf<GifWorkspaceSession>()

    fun document(value: GifDocument) { documents += value }

    fun session(value: GifWorkspaceSession) { sessions += value }

    fun assertUnchanged(expected: GifWorkspaceSession) {
        assertEquals("No document may publish during late refusal or exact-locator recovery", 0, documents.size)
        val changed = sessions.indexOfFirst { it != expected }
        assertEquals("First changed session publication index; observed total=${sessions.size}", -1, changed)
    }
}

private const val HELD_GIF_READ_MS = 15_000L

private fun remainingHeldGifRead(cutoff: Long, phase: String): Long =
    (cutoff - SystemClock.uptimeMillis()).also {
        check(it > 0) { "Held GIF verification deadline expired during $phase" }
    }

private class GifHeldPhotoSourceRead(
    context: Context,
    private val stageDir: File,
    private val selected: Uri,
    private val original: ByteArray
) {
    private val realResolver = context.contentResolver
    private val storage = requireNotNull(context.getSystemService(StorageManager::class.java))
    private val worker = HandlerThread("gif-photo-verification-read")
    private val state = Any()
    private val stagedLookup = ThreadLocal<Boolean>()
    private val descriptorDecided = CountDownLatch(1)
    private val descriptorIssued = AtomicBoolean(false)
    private val readStarted = CountDownLatch(1)
    private val allowRead = CountDownLatch(1)
    private val descriptorClosed = CountDownLatch(1)
    private val openCalls = AtomicInteger()
    private val readCalls = AtomicInteger()
    private val returnValidBytes = AtomicBoolean(false)
    private val returnedBytes = AtomicInteger()
    private val served = BitSet(original.size)
    private val closeCalls = AtomicInteger()
    private val workerFailure = AtomicReference<Throwable>()
    @Volatile private var armed = false
    @Volatile private var attemptCutoff: Long? = null
    private var pendingStages = 0
    private var selectedStageAdmitted = false
    private var descriptorRequested = false

    private val scoped = ContentResolver.wrap(object : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = realResolver.getType(uri)
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?
        ): Cursor? = realResolver.query(uri, projection, selection, selectionArgs, sortOrder)
        override fun insert(uri: Uri, values: ContentValues?): Uri? = realResolver.insert(uri, values)
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            realResolver.delete(uri, selection, selectionArgs)
        override fun update(
            uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?
        ): Int = realResolver.update(uri, values, selection, selectionArgs)

        override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor? {
            val captured = stagedLookup.get() == true
            stagedLookup.remove()
            val cutoff = synchronized(state) {
                if (captured) {
                    check(pendingStages > 0) { "A captured stage has no pending resolver ownership" }
                    pendingStages--
                }
                if (uri != selected || mode != "r" || signal != null) return@synchronized null
                if (captured) selectedStageAdmitted = true
                val calls = openCalls.incrementAndGet()
                if (!captured || !armed || calls != 1) {
                    val problem = IllegalStateException(
                        "Canceled URI opened outside its owned verification; captured=$captured armed=$armed calls=$calls")
                    workerFailure.compareAndSet(null, problem)
                    descriptorDecided.countDown()
                    throw problem
                }
                descriptorRequested = true
                checkNotNull(attemptCutoff)
            } ?: return realResolver.openAssetFileDescriptor(uri, mode, signal)
            val fd = try {
                remainingHeldGifRead(cutoff, "selected descriptor creation")
                storage.openProxyFileDescriptor(
                    ParcelFileDescriptor.MODE_READ_ONLY,
                    object : ProxyFileDescriptorCallback() {
                        override fun onGetSize() = original.size.toLong()

                        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                            try {
                                check(offset >= 0L) { "Negative held GIF verification offset $offset" }
                                check(size in 0..data.size) {
                                    "Held read requested=$size with capacity=${data.size}"
                                }
                                val remaining = remainingHeldGifRead(cutoff, "selected verification read entry")
                                if (size == 0 || offset >= original.size.toLong()) {
                                    check(readCalls.get() > 0 && returnValidBytes.get()) {
                                        "No payload read was admitted before the empty request"
                                    }
                                    return 0
                                }
                                if (readCalls.incrementAndGet() == 1) {
                                    check(offset == 0L) { "First held GIF verification offset expected=0 observed=$offset" }
                                    readStarted.countDown()
                                }
                                check(allowRead.await(remaining, TimeUnit.MILLISECONDS)) {
                                    "Selected descriptor was read but valid release did not arrive before cutoff"
                                }
                                check(returnValidBytes.get()) {
                                    "Cleanup released the reader before native Back was verified"
                                }
                                remainingHeldGifRead(cutoff, "release valid bytes to app reader")
                                val start = offset.toInt()
                                val end = start + minOf(size, original.size - start)
                                original.copyInto(data, startIndex = start, endIndex = end)
                                remainingHeldGifRead(cutoff, "return valid bytes to app reader")
                                served.set(start, end)
                                returnedBytes.set(served.cardinality())
                                return end - start
                            } catch (problem: Exception) {
                                workerFailure.compareAndSet(null, problem)
                                readStarted.countDown()
                                throw ErrnoException("read held GIF verification", OsConstants.EIO)
                            }
                        }

                        override fun onRelease() {
                            closeCalls.incrementAndGet()
                            if (readCalls.get() == 0) {
                                workerFailure.compareAndSet(null, IllegalStateException(
                                    "Selected descriptor closed before the app began verification read"))
                                readStarted.countDown()
                            }
                            descriptorClosed.countDown()
                        }
                    },
                    Handler(worker.looper)
                )
            } catch (problem: Exception) {
                workerFailure.compareAndSet(null, problem)
                descriptorDecided.countDown()
                descriptorClosed.countDown()
                throw problem
            }
            try {
                remainingHeldGifRead(cutoff, "issue selected descriptor to the app")
                val asset = AssetFileDescriptor(fd, 0, original.size.toLong())
                descriptorIssued.set(true)
                descriptorDecided.countDown()
                return asset
            } catch (problem: Exception) {
                workerFailure.compareAndSet(null, problem)
                try {
                    fd.close()
                } catch (closeFailure: Exception) {
                    problem.addSuppressed(closeFailure)
                } finally {
                    descriptorDecided.countDown()
                }
                throw problem
            }
        }
    })

    fun arm(cutoff: Long) {
        check(original.isNotEmpty()) { "Held GIF verification requires real original bytes" }
        remainingHeldGifRead(cutoff, "arm selected verification")
        worker.start()
        synchronized(state) {
            check(!armed && attemptCutoff == null)
            attemptCutoff = cutoff
            armed = true
        }
    }

    // ProMaskSource obtains cacheDir immediately before opening the same snapshot on this IO thread.
    fun cacheDirectory(): File? = synchronized(state) {
        if (attemptCutoff == null) return@synchronized null
        if (stagedLookup.get() == true) {
            val problem = IllegalStateException("A second stage cannot replace a pending resolver admission")
            workerFailure.compareAndSet(null, problem)
            throw problem
        }
        stagedLookup.set(armed)
        if (!armed) return@synchronized null
        pendingStages++
        stageDir
    }

    fun scopedResolver(): ContentResolver? = scoped.takeIf { stagedLookup.get() != null }

    fun awaitBlockedStage(): File {
        val cutoff = checkNotNull(attemptCutoff)
        await(descriptorDecided, cutoff, "selected app verification descriptor; none issued")
        check(descriptorIssued.get()) { "Selected app verification descriptor was never issued" }
        await(readStarted, cutoff, "actual app verification read from the issued descriptor")
        assertBlocked()
        val files = requireNotNull(stageDir.listFiles())
        check(files.size == 1) { "Expected one owned GIF verification stage, observed ${files.size}" }
        return files.single().also {
            check(it.isFile && it.name.startsWith("pro-mask-source-") && it.length() == 0L) {
                "Verification did not hold an empty app-owned source stage"
            }
        }
    }

    fun assertBlocked() {
        workerFailure.get()?.let { throw AssertionError("Held GIF verification I/O failed", it) }
        assertTrue("The selected stream consumed its captured staging admission", synchronized(state) { selectedStageAdmitted })
        assertTrue("The selected descriptor was actually issued", descriptorIssued.get())
        assertEquals("Exactly one selected verification descriptor opened", 1, openCalls.get())
        assertEquals("Exactly one selected verification read entered", 1, readCalls.get())
        assertEquals("Read must still be unreleased", 1L, allowRead.count)
        assertEquals("No selected bytes may arrive before native Back", 0, returnedBytes.get())
        assertEquals("Selected descriptor is still open", 0, closeCalls.get())
    }

    fun releaseAndVerify(stage: File, stageInput: FileInputStream) {
        val cutoff = checkNotNull(attemptCutoff)
        synchronized(state) {
            remainingHeldGifRead(cutoff, "release after native Back")
            check(armed) { "Held verification retired before valid release" }
            armed = false
            check(returnValidBytes.compareAndSet(false, true)) { "Held original was released twice" }
            allowRead.countDown()
        }
        await(descriptorClosed, cutoff, "verification descriptor close")
        while (stage.exists()) {
            remainingHeldGifRead(cutoff, "verification stage retirement")
            SystemClock.sleep(10L)
        }
        remainingHeldGifRead(cutoff, "verify retired stage")
        workerFailure.get()?.let { throw AssertionError("Held GIF verification I/O failed", it) }
        assertEquals("Exactly one selected verification descriptor", 1, openCalls.get())
        assertTrue("The released descriptor served at least one payload slice", readCalls.get() > 0)
        assertEquals("Selected provider served all original offsets", original.size, returnedBytes.get())
        assertEquals("Selected descriptor retired exactly once", 1, closeCalls.get())
        assertEquals("Retired GIF verification stage byte count", original.size.toLong(), stageInput.channel.size())
        val stagedBytes = ByteArray(original.size)
        val retiredInput = DataInputStream(stageInput)
        retiredInput.readFully(stagedBytes)
        assertEquals("Retired GIF verification stage has exactly the original length", -1, retiredInput.read())
        assertArrayEquals("The app actually received and staged the full original after native Back",
            original, stagedBytes)
        remainingHeldGifRead(cutoff, "finish verified staged byte proof")
    }

    fun assertRetired() {
        workerFailure.get()?.let { throw AssertionError("Canceled verification acquired a later effect", it) }
        assertEquals("Only the original canceled descriptor request may exist", 1, openCalls.get())
        assertEquals("The original canceled descriptor has retired", 1, closeCalls.get())
        assertFalse("Canceled verification reader stopped before the positive request", worker.isAlive)
    }

    fun drain(cutoff: Long = SystemClock.uptimeMillis() + HELD_GIF_READ_MS) {
        synchronized(state) {
            armed = false
            if (allowRead.count == 1L) {
                returnValidBytes.set(false)
                allowRead.countDown()
            }
        }
        while (synchronized(state) { pendingStages != 0 }) {
            remainingHeldGifRead(cutoff, "captured staging work before descriptor admission; retain inputs if outstanding")
            SystemClock.sleep(10L)
        }
        val awaitDescriptor = synchronized(state) {
            check(attemptCutoff == null || selectedStageAdmitted) {
                "Selected staging work never reached resolver admission; retain invocation inputs"
            }
            descriptorRequested
        }
        if (awaitDescriptor) {
            check(descriptorClosed.await(remainingHeldGifRead(cutoff, "cleanup descriptor close"),
                TimeUnit.MILLISECONDS)) { "Held GIF verification descriptor survived cleanup" }
        }
        while (requireNotNull(stageDir.listFiles()).isNotEmpty()) {
            remainingHeldGifRead(cutoff, "cleanup stage retirement")
            SystemClock.sleep(10L)
        }
        if (worker.isAlive) {
            worker.quitSafely()
            worker.join(remainingHeldGifRead(cutoff, "cleanup reader thread"))
            check(!worker.isAlive) { "Held GIF verification reader survived cleanup" }
        }
        remainingHeldGifRead(cutoff, "finish cleanup")
    }

    private fun await(latch: CountDownLatch, cutoff: Long, phase: String) {
        val arrived = latch.await(remainingHeldGifRead(cutoff, phase), TimeUnit.MILLISECONDS)
        workerFailure.get()?.let { throw AssertionError("Held GIF verification I/O failed during $phase", it) }
        check(arrived) { "Timed out waiting for $phase" }
        remainingHeldGifRead(cutoff, phase)
    }
}

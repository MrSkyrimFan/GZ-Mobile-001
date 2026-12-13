package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKey
import com.greenezone.gzphotoeditor.editor.GifCaptionAppearanceKeys
import com.greenezone.gzphotoeditor.editor.GifCaptionPlacement
import com.greenezone.gzphotoeditor.editor.GifCaptionTone
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import com.greenezone.gzphotoeditor.editor.GifTimedOverlayKind
import com.greenezone.gzphotoeditor.editor.GifUndoStack
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.GifDocumentIdentity
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifPhotoRelink
import com.greenezone.gzphotoeditor.ui.GifProjectSnapshot
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryController
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifTool
import com.greenezone.gzphotoeditor.ui.GifWorkspaceRoute
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifProjectRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val recovery = GifRootRecoveryStore

    @Test fun recoveryAdoptsTheNewCheckpointAfterItsSourceVerificationFinishes() {
        val activity = rule.activity
        val state = Files.createTempDirectory(activity.cacheDir.toPath(), "gz-gif-recovery-order-").toFile()
        val sourceRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(sourceRoot.mkdirs() || sourceRoot.isDirectory)
        val files = Files.createTempDirectory(sourceRoot.toPath(), "gz-gif-recovery-ordered-sources-").toFile()
        val originalBytes = png(Color.RED)
        val replacementBytes = png(Color.GREEN)
        val secondBytes = png(Color.BLUE)
        fun photo(name: String, bytes: ByteArray): GifPhotoFrame {
            val file = File(files, name).apply { writeBytes(bytes) }
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
            val source = ProMaskSourceRef(NamedProjectIdentity.version(bytes), bytes.size.toLong(), ProPixelSize(48, 48))
            return GifPhotoFrame(UUID.randomUUID().toString(), uri.toString(), 200, source)
        }
        val first = photo("original.png", originalBytes)
        val second = photo("second.png", secondBytes)
        val replacement = photo("replacement.png", replacementBytes)
        fun document(a: GifPhotoFrame) =
            GifDocument(frames = listOf(a.uri, second.uri), photoTrack = GifPhotoTrack(listOf(a, second)))

        val before = document(first)
        val after = document(replacement)
        val owner = GifDocumentIdentity(entryDocument = before)
        val session = GifWorkspaceSession(route = GifWorkspaceRoute.PHOTOS, identity = owner,
            identities = mapOf(owner.ownerId to owner))
        val previous = GifRootRecoveryStore.Capture(before, session, 0L)
        val next = GifRootRecoveryStore.Capture(after, session.copy(contentRevision = 1L), 1L)
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requested = AtomicBoolean(false)
        val adopted = AtomicReference<GifRootRecoveryStore.Snapshot?>(null)
        val hold = AtomicBoolean(false)
        val resolver = activity.contentResolver
        val gate = ContentResolver.wrap(object : FileProvider() {
            override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
                if (hold.get() && uri.toString() == replacement.uri && mode == "r") {
                    held.countDown()
                    check(release.await(60, TimeUnit.SECONDS)) { "The queued GIF checkpoint was not released." }
                }
                return resolver.openAssetFileDescriptor(uri, mode)
            }
        })
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = state
            override fun getContentResolver() = if (hold.get()) gate else resolver
        }
        val mounted = mutableStateOf(true)
        val request = mutableStateOf(false)
        var hasContent = false
        try {
            val empty = recovery.read(storage)
            val saved = recovery.publish(storage, empty, recovery.bind(storage, previous, null) {}) {}
            val controller = GifRootRecoveryController(storage)
            rule.setContent {
                if (mounted.value) {
                    LaunchedEffect(controller) { controller.run() }
                    if (request.value) LaunchedEffect(controller) {
                        requested.set(true)
                        controller.recover { verified ->
                            controller.attach(verified)
                            adopted.set(verified)
                        }
                    }
                }
            }
            hasContent = true
            rule.runOnIdle {
                hold.set(true)
                controller.offer(next)
            }
            rule.waitUntil("the checkpoint is verifying the replacement source", 15_000) { held.count == 0L }
            rule.runOnIdle { request.value = true }
            rule.waitUntil("recovery is requested while the checkpoint is held", 15_000) { requested.get() }
            assertNull(adopted.get())
            assertEquals(saved, recovery.read(storage))
            release.countDown()
            rule.waitUntil("the verified checkpoint is adopted", 15_000) { adopted.get() != null }
            val mountedRecovery = requireNotNull(adopted.get())
            assertEquals(next, mountedRecovery.draft?.capture)
            assertEquals(mountedRecovery, recovery.read(storage))
            for ((frame, bytes) in listOf(first to originalBytes, second to secondBytes, replacement to replacementBytes)) {
                assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(Uri.parse(frame.uri))).use { it.readBytes() })
            }
        } finally {
            release.countDown()
            if (hasContent) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            check(state.deleteRecursively())
            check(files.deleteRecursively())
        }
    }

    @Test fun failedPhotoCheckpointReviewsOlderCopyBeforeReplacingLiveWork() =
        verifyFailedCheckpointReview(video = false)

    @Test fun failedAnimatedCheckpointReviewsOlderCopyBeforeReplacingLiveWork() =
        verifyFailedCheckpointReview(video = true)

    private fun verifyFailedCheckpointReview(video: Boolean) {
        val activity = rule.activity
        val state = Files.createTempDirectory(activity.cacheDir.toPath(), "gif-older-review-").toFile()
        val sourceRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(sourceRoot.mkdirs() || sourceRoot.isDirectory)
        val media = Files.createTempDirectory(sourceRoot.toPath(), "gif-older-originals-").toFile()
        val resolver = activity.contentResolver
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val hold = AtomicBoolean(false)
        var historyUri: Uri? = null
        val originals = mutableListOf<Pair<File, ByteArray>>()
        fun source(name: String, bytes: ByteArray): Uri {
            val file = File(media, name).apply { writeBytes(bytes) }
            originals += file to bytes
            return FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
        }
        fun frame(name: String, color: Int): GifPhotoFrame {
            val bytes = png(color)
            return GifPhotoFrame(UUID.randomUUID().toString(), source(name, bytes).toString(), 250,
                ProMaskSourceRef(NamedProjectIdentity.version(bytes), bytes.size.toLong(), ProPixelSize(48, 48)))
        }
        fun animation(name: String, first: Int): GifDocument {
            val recipe = GifDocument(frames = listOf("content://fixture/first", "content://fixture/second"),
                delayMs = 250, size = GifSize.SMALL, forever = false)
            val bytes = ByteArrayOutputStream().also { output ->
                GifEncoder.write(output, recipe) { index ->
                    Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(if (index == 0) first else Color.BLUE)
                    }
                }
            }.toByteArray()
            val uri = source(name, bytes)
            val raw = VideoGifSource.document(activity, uri)
            return raw.copy(video = requireNotNull(raw.video).copy(
                fingerprint = GifVideoFingerprint(NamedProjectIdentity.version(bytes), bytes.size.toLong())))
        }
        val gate = ContentResolver.wrap(object : FileProvider() {
            override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
                if (hold.get() && uri == historyUri && mode == "r") {
                    held.countDown()
                    check(release.await(60, TimeUnit.SECONDS)) { "The checkpoint history original was not released." }
                }
                return resolver.openAssetFileDescriptor(uri, mode)
            }
        })
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = state
            override fun getContentResolver() = gate
        }
        val mounted = mutableStateOf(false)
        var hasContent = false
        try {
            val older: GifDocument
            val historical: GifDocument
            val route = if (video) GifWorkspaceRoute.VIDEO else GifWorkspaceRoute.PHOTOS
            if (video) {
                older = animation("active.gif", Color.RED)
                historical = animation("history.gif", Color.GREEN)
                historyUri = Uri.parse(requireNotNull(historical.video).uri)
            } else {
                val red = frame("active.png", Color.RED)
                val blue = frame("second.png", Color.BLUE)
                val green = frame("history.png", Color.GREEN)
                older = GifDocument(frames = listOf(red.uri, blue.uri),
                    photoTrack = GifPhotoTrack(listOf(red, blue)))
                historical = GifDocument(frames = listOf(green.uri, blue.uri),
                    photoTrack = GifPhotoTrack(listOf(green, blue)))
                historyUri = Uri.parse(green.uri)
            }
            val owner = GifDocumentIdentity(entryDocument = older)
            val previousSession = GifWorkspaceSession(route = route, identity = owner,
                identities = mapOf(owner.ownerId to owner))
            val capture = GifRootRecoveryStore.Capture(older, previousSession, 0L)
            val saved = recovery.publish(storage, recovery.read(storage),
                recovery.bind(storage, capture, null) {}) {}
            val checkpointFile = File(state, "gz_gif_last_root")
            val savedBytes = checkpointFile.readBytes()
            val collision = File(checkpointFile.path + ".new").apply { check(mkdir()) }
            File(collision, "occupied").writeText("Keep the prior valid checkpoint")
            val historicalOwner = GifDocumentIdentity(entryDocument = historical)
            val newer = if (video) older.copy(video = requireNotNull(older.video).copy(reverse = true))
                else older.copy(forever = false)
            val newerSession = previousSession.copy(contentRevision = 1L,
                identities = previousSession.identities + (historicalOwner.ownerId to historicalOwner),
                history = GifUndoStack(undo = listOf(
                    GifProjectSnapshot(historical, null, route, historicalOwner))))
            val work = mutableStateOf(newer)
            val session = mutableStateOf(newerSession)
            hold.set(true)
            mounted.value = true
            rule.setContent {
                if (mounted.value) {
                    CompositionLocalProvider(LocalContext provides storage) {
                        GifMakerScreenContent(work.value, { work.value = it }, {}, {},
                            session.value, { session.value = it })
                    }
                }
            }
            hasContent = true
            rule.waitUntil("the newer checkpoint verifies its retained history original", 24_000) { held.count == 0L }
            option("Recover GIF project…")
            waitText("Unsaved changes")
            rule.onNodeWithText("Save", substring = false).assertIsEnabled()
            rule.onNodeWithText("Cancel", substring = false).assertIsEnabled()
            rule.onNodeWithText("Discard", substring = false).assertIsEnabled().performClick()
            val settled = rule.runOnIdle { work.value to session.value }
            assertEquals(newer, settled.first)
            assertEquals(newerSession.history, settled.second.history)
            assertEquals(saved, recovery.read(storage))
            release.countDown()
            val raceRefusal = "The latest recovery save failed. An older copy may be available. Choose Recover GIF project again to review it. Your GIF is still open."
            waitText(raceRefusal)
            rule.runOnIdle { assertEquals(settled, work.value to session.value) }
            assertEquals(saved, recovery.read(storage))
            assertArrayEquals(savedBytes, checkpointFile.readBytes())
            assertTrue(collision.isDirectory)

            fun review() {
                option("Recover GIF project…")
                waitText("Recover an older copy?")
                rule.onNodeWithText("The latest recovery save failed. An older copy may be available. Recovering it will replace your current work.",
                    substring = false).assertIsDisplayed()
            }
            review()
            val retiredContinue = requireNotNull(rule.onNodeWithText("Continue", substring = false)
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            rule.onNodeWithText("Cancel", substring = false).performClick()
            rule.runOnIdle {
                assertEquals(settled, work.value to session.value)
                retiredContinue()
            }
            rule.onNodeWithText("Recover an older copy?", substring = false).assertDoesNotExist()
            rule.onNodeWithText("Unsaved changes", substring = false).assertDoesNotExist()
            rule.runOnIdle { assertEquals(settled, work.value to session.value) }
            assertEquals(saved, recovery.read(storage))

            review()
            rule.onNodeWithText("Continue", substring = false).performClick()
            waitText("Unsaved changes")
            rule.onNodeWithText("Save", substring = false).assertIsEnabled()
            rule.onNodeWithText("Discard", substring = false).assertIsEnabled()
            rule.onNodeWithText("Cancel", substring = false).performClick()
            rule.runOnIdle { assertEquals(settled, work.value to session.value) }

            review()
            rule.onNodeWithText("Continue", substring = false).performClick()
            waitText("Unsaved changes")
            rule.onNodeWithText("Discard", substring = false).performClick()
            rule.waitUntil("the explicitly reviewed older checkpoint replaces live work", 24_000) {
                work.value == older && session.value.identity == owner && session.value.history == previousSession.history
            }
            rule.runOnIdle {
                assertEquals(older, work.value)
                assertEquals(previousSession, session.value)
            }
            assertEquals(saved, recovery.read(storage))
            assertArrayEquals(savedBytes, checkpointFile.readBytes())
            originals.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
        } finally {
            release.countDown()
            if (hasContent) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            check(state.deleteRecursively())
            check(media.deleteRecursively())
        }
    }

    @Test fun editablePhotoSequenceResumesRealNamedTimelineWithoutRestoringChangedSource() {
        val activity = rule.activity
        val mode = InstrumentationRegistry.getArguments().getString("gzGifRootPhase", "full")
        require(mode in setOf("full", "seed", "resume"))
        val folder = if (mode == "full") Files.createTempDirectory(activity.cacheDir.toPath(), "gif-root-ui-").toFile()
        else File(activity.filesDir, "gif-root-process-proof").also {
            if (mode == "seed") check(it.mkdir()) else check(it.isDirectory)
        }
        val resolver = activity.contentResolver
        val heldPhoto = AtomicReference<Uri?>(null)
        val heldReadStarted = CountDownLatch(1)
        val releaseHeldRead = CountDownLatch(1)
        // Delay one open while still reading the original bytes from the real provider.
        val heldResolver by lazy {
            ContentResolver.wrap(object : FileProvider() {
                override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
                    if (mode == "r" && uri == heldPhoto.get()) {
                        heldReadStarted.countDown()
                        check(releaseHeldRead.await(120, TimeUnit.SECONDS)) { "The held GIF photo was not released." }
                    }
                    return resolver.openAssetFileDescriptor(uri, mode)
                }
            })
        }
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
            override fun getContentResolver() = if (heldPhoto.get() == null) resolver else heldResolver
        }
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val displayed = mutableStateOf(GifDocument())
        val displayedSession = mutableStateOf(GifWorkspaceSession())
        var recoveryPick: Uri? = null
        var recoveryPickCount = 0
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.OpenDocument)
                    val selected = checkNotNull(recoveryPick)
                    recoveryPickCount++
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(selected))
                }
            }
        }
        val marker = File(folder, "test-owner-pid")
        val checkpointFile = File(folder, "gz_gif_last_root")
        val inspectedTick = 17L
        val gold = 0xffffd36a.toInt()
        var ownedSources: File? = null
        val redPixels = png(Color.RED)
        val bluePixels = png(Color.BLUE)
        val preview = hasContentDescription("Animated GIF frame preview")
        fun tapExposedCanvas() {
            rule.onNode(preview).performTouchInput { click(Offset(width / 2f, height * .32f)) }
        }
        fun waitPreviewCenter(color: Int) {
            rule.waitUntil(24_000) { rule.onAllNodes(preview).fetchSemanticsNodes().isNotEmpty() }
            tapExposedCanvas()
            val options = rule.onNodeWithTag("workspace-options")
            options.assertDoesNotExist()
            try {
                rule.waitUntil(24_000) {
                    val bitmap = rule.onNode(preview).captureToImage().asAndroidBitmap()
                    try {
                        bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) == color
                    } finally {
                        bitmap.recycle()
                    }
                }
            } finally {
                tapExposedCanvas()
                options.assertIsDisplayed()
            }
        }
        fun sourceUri(name: String): Uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework",
            File(requireNotNull(ownedSources), name))
        fun provider(name: String, bytes: ByteArray, holdMs: Int): GifPhotoFrame {
            val uri = sourceUri(name)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            return GifPhotoFrame(UUID.randomUUID().toString(), uri.toString(), holdMs)
        }
        Closeable {
            try {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            } finally {
                if (mode != "seed" || !marker.isFile) {
                    try {
                        ownedSources?.let { check(it.deleteRecursively()) { "Could not remove the owned GIF originals." } }
                    } finally {
                        check(folder.deleteRecursively()) { "Could not remove the isolated GIF recovery fixture." }
                    }
                }
            }
        }.use {
            val sourceRoot = File(activity.filesDir, "collage-package-sources-v1")
            check(sourceRoot.mkdirs() || sourceRoot.isDirectory)
            val prefix = "gz-gif-root-"
            ownedSources = if (mode == "resume") {
                val name = marker.readLines()[2]
                check(name.startsWith(prefix) && name.all { it.isLetterOrDigit() || it == '-' })
                File(sourceRoot, name).also {
                    check(it.isDirectory && it.canonicalFile.parentFile == sourceRoot.canonicalFile)
                }
            } else {
                Files.createTempDirectory(sourceRoot.toPath(), prefix).toFile()
            }
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val work = remember { mutableStateOf(GifDocument()) }
                    val session = remember { mutableStateOf(GifWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        GifMakerScreenContent(work.value, {
                            work.value = it
                            displayed.value = it
                        }, {}, {}, session.value, {
                            session.value = it
                            displayedSession.value = it
                        })
                    }
                }
            }
            if (mode != "resume") {
                val track = GifPhotoTrack(listOf(
                    provider("red.png", redPixels, 270), provider("blue.png", bluePixels, 510)))
                val bar = GifTimedCaption(UUID.randomUUID().toString(), "", 0L, 51L,
                    GifCaptionPlacement.BOTTOM, GifCaptionAppearanceKeys(listOf(
                        GifCaptionAppearanceKey(inspectedTick, GifCaptionPlacement.CENTER, GifCaptionTone.GOLD))),
                    GifTimedOverlayKind.COLOR_BAR)
                val named = GifDocument(frames = track.frames.map { it.uri }, photoTrack = track,
                    timedCaptions = GifTimedCaptions(listOf(bar)))
                assertTrue(GifStore.save(storage, "Root sequence original", named))
                option("Open project…")
                waitText("Root sequence original")
                rule.onNodeWithText("Root sequence original").performClick()
                waitText("Photo 2")
                tapVisible("Verify all originals")
                waitText("Original photos verified")
                rule.runOnIdle {
                    val exact = requireNotNull(displayed.value.photoTrack).frames
                    assertEquals(listOf(redPixels, bluePixels).map(NamedProjectIdentity::version),
                        exact.map { it.sourceIdentity?.sha256 })
                    assertEquals(named.photoTrack?.frames?.map { it.id }, exact.map { it.id })
                }
                tapVisible("Remove photo")
                rule.waitUntil(20_000) { displayed.value.frames.size == 1 }
                tapVisible("Remove photo")
                rule.waitUntil(20_000) {
                    val current = recovery.read(storage).draft?.capture
                    current?.document?.photoTrack?.frames?.isEmpty() == true &&
                        current.session.history.undo.lastOrNull()?.document?.photoTrack?.frames?.size == 1
                }
                repeat(2) { rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick() }
                rule.waitUntil(28_000) {
                    val redo = recovery.read(storage).draft?.capture?.session?.history?.redo.orEmpty()
                    redo.size == 2 &&
                        redo.any { it.document.photoTrack?.frames?.singleOrNull()?.sourceIdentity != null } &&
                        redo.any { it.document.photoTrack?.frames?.isEmpty() == true }
                }
                tapVisible("Photo 2")
                tapVisible("Timing")
                tapVisible("Reverse")
                tapVisible("Ping-pong")
                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.waitUntil(30_000) {
                    recovery.read(storage).draft?.capture?.let {
                        it.document.photoDirection == GifPhotoDirection.REVERSE &&
                            it.session.history.redo.singleOrNull()?.document?.photoDirection == GifPhotoDirection.PING_PONG &&
                            it.session.photoTool == GifTool.TIMING && it.session.photoIndex == 1 &&
                            it.session.photoCaptionTick == null
                    } ?: false
                }
                val ordinaryView = JSONObject(checkpointFile.readText())
                assertEquals(1, ordinaryView.getInt("version"))
                assertFalse(ordinaryView.has("photoCaptionTick"))
                waitPreviewCenter(Color.BLUE)
                if (mode == "full") {
                    tapVisible("Photos")
                    rule.waitUntil(24_000) {
                        recovery.read(storage).draft?.capture?.session?.let {
                            it.photoTool == GifTool.FRAMES && it.photoIndex == 1 && it.photoChromeVisible
                        } ?: false
                    }
                    val heldEditRevision = requireNotNull(recovery.read(storage).draft).capture.revision + 1
                    heldPhoto.set(sourceUri("red.png"))
                    try {
                        tapVisible("Photo 1")
                        // Drive recomposition after the click while waiting for the provider on its IO thread.
                        rule.waitUntil("The next photo reaches the held provider", 15_000) {
                            heldReadStarted.count == 0L
                        }
                        tapVisible("Timing")
                        waitText("Photo 1 hold: 270 ms")
                        rule.onNodeWithText("Photo 1 hold: 270 ms").performScrollTo().assertIsDisplayed()
                        rule.waitUntil(24_000) {
                            recovery.read(storage).draft?.capture?.session?.photoTool == GifTool.TIMING
                        }
                        val beforeEdit = requireNotNull(recovery.read(storage).draft).capture
                        assertEquals(1, beforeEdit.session.photoIndex)
                        assertNull(beforeEdit.session.photoCaptionTick)
                        assertEquals(1, JSONObject(checkpointFile.readText()).getInt("version"))
                        waitPreviewCenter(Color.BLUE)

                        tapVisible("Ping-pong")
                        rule.waitUntil(24_000) {
                            val capture = recovery.read(storage).draft?.capture
                            capture != null && capture.revision == heldEditRevision &&
                                capture.document.photoDirection == GifPhotoDirection.PING_PONG
                        }
                        val heldEdit = requireNotNull(recovery.read(storage).draft).capture
                        assertEquals(beforeEdit.session.identity, heldEdit.session.identity)
                        assertEquals(beforeEdit.document.photoTrack, heldEdit.document.photoTrack)
                        assertEquals(beforeEdit.document, heldEdit.session.history.undo.last().document)
                        assertEquals(1, heldEdit.session.photoIndex)
                        assertNull(heldEdit.session.photoCaptionTick)
                        assertEquals(1, JSONObject(checkpointFile.readText()).getInt("version"))
                        waitPreviewCenter(Color.BLUE)
                    } finally {
                        heldPhoto.set(null)
                        releaseHeldRead.countDown()
                    }
                    waitPreviewCenter(Color.RED)
                    rule.waitUntil(24_000) {
                        recovery.read(storage).draft?.capture?.let {
                            it.revision == heldEditRevision && it.document.photoDirection == GifPhotoDirection.PING_PONG &&
                                it.session.photoIndex == 0
                        } ?: false
                    }
                    rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                    rule.waitUntil(24_000) {
                        recovery.read(storage).draft?.capture?.let {
                            it.document.photoDirection == GifPhotoDirection.REVERSE &&
                                it.session.history.redo.singleOrNull()?.document?.photoDirection == GifPhotoDirection.PING_PONG
                        } ?: false
                    }
                    tapVisible("Photos")
                    tapVisible("Photo 2")
                    waitPreviewCenter(Color.BLUE)
                    tapVisible("Timing")
                }
                tapVisible("Captions")
                rule.onNodeWithTag("gif-preview-appearance-key-0").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
                waitPreviewCenter(gold)
                tapVisible("Timing")
                rule.waitUntil(30_000) {
                    recovery.read(storage).draft?.capture?.let {
                        it.document.photoDirection == GifPhotoDirection.REVERSE &&
                            it.session.photoTool == GifTool.TIMING && it.session.photoIndex == 1 &&
                            it.session.photoChromeVisible && it.session.photoCaptionTick == inspectedTick &&
                            it.session.history.redo.singleOrNull()?.document?.photoDirection == GifPhotoDirection.PING_PONG
                    } ?: false
                }
                if (mode == "seed") {
                    val receipt = requireNotNull(recovery.read(storage).version)
                    marker.writeText(listOf(Process.myPid().toString(), receipt, requireNotNull(ownedSources).name).joinToString("\n"))
                    Log.i("GzGifRootProcess", "seed pid=" + Process.myPid() + " version=" + receipt)
                    return
                }
                rule.runOnIdle {
                    displayed.value = GifDocument()
                    displayedSession.value = GifWorkspaceSession()
                    epoch.intValue++
                }
            }
            val expected = recovery.read(storage)
            val capture = requireNotNull(expected.draft).capture
            val keyedView = JSONObject(checkpointFile.readText())
            assertEquals(5, keyedView.getInt("version"))
            assertEquals(inspectedTick, keyedView.getLong("photoCaptionTick"))
            assertEquals(inspectedTick, capture.session.photoCaptionTick)
            if (mode == "full") {
                val invalidFolder = File(folder, "invalid-caption-view").apply { check(mkdir()) }
                val invalid = object : ContextWrapper(activity) {
                    override fun getFilesDir() = invalidFolder
                }
                val invalidFile = File(invalidFolder, checkpointFile.name)
                fun rejectView(field: String, value: Any) {
                    invalidFile.writeText(JSONObject(keyedView.toString()).put(field, value).toString())
                    assertTrue("Recovery accepted $field=$value.", runCatching { recovery.read(invalid) }.isFailure)
                }
                rejectView("photoCaptionTick", inspectedTick + 1)
                rejectView("photoCaptionTick", 0)
                rejectView("photoCaptionTick", 78)
                rejectView("photoCaptionTick", inspectedTick.toString())
                rejectView("photo", 0)
            }
            val named = requireNotNull(GifStore.loadNamed(storage, "Root sequence original"))
            val red = Uri.parse(named.content.frames[0])
            val blue = Uri.parse(named.content.frames[1])
            assertEquals(sourceUri("red.png"), red)
            assertEquals(sourceUri("blue.png"), blue)
            if (mode == "resume") {
                val old = marker.readLines()
                assertNotEquals(old.first().toInt(), Process.myPid())
                assertEquals(old[1], expected.version)
                Log.i("GzGifRootProcess", "resume pid=" + Process.myPid() + " oldPid=" + old.first() +
                    " version=" + expected.version)
            }
            val saved = requireNotNull(capture.session.identity)
            assertEquals(named.project, saved.project)
            assertEquals(named.content, saved.entryDocument)
            assertEquals(named.content, saved.savedDocument)
            assertEquals(GifPhotoDirection.REVERSE, capture.document.photoDirection)
            assertEquals(listOf(270, 510), capture.document.photoTrack?.frames?.map { it.holdMs })
            assertEquals(named.content.photoTrack?.frames?.map { it.id }, capture.document.photoTrack?.frames?.map { it.id })

            requireNotNull(resolver.openOutputStream(red, "wt")).use { it.write(png(Color.GREEN)) }
            // Cold recovery requests the missing original; offer the changed bytes and prove rejection.
            rule.runOnIdle { recoveryPick = red }
            option("Recover GIF project…")
            waitText("Could not verify the original file. The recovery copy is unchanged.")
            rule.runOnIdle {
                assertEquals(1, recoveryPickCount)
                assertEquals(GifDocument(), displayed.value)
            }
            assertEquals(expected, recovery.read(storage))

            requireNotNull(resolver.openOutputStream(red, "wt")).use { it.write(redPixels) }
            option("Recover GIF project…")
            rule.waitUntil(28_000) { displayed.value == capture.document }
            rule.runOnIdle { assertEquals(capture.session, displayedSession.value) }
            waitText("Photo 2 hold: 510 ms")
            waitPreviewCenter(gold)
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(GifPhotoDirection.PING_PONG, displayed.value.photoDirection) }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(capture.document, displayed.value) }
            rule.waitUntil(24_000) {
                recovery.read(storage).draft?.capture?.let {
                    it.revision > capture.revision && it.session.photoCaptionTick == null
                } ?: false
            }
            waitPreviewCenter(Color.BLUE)
            rule.waitForIdle()
            assertThrows(IOException::class.java) { recovery.retire(storage, saved.ownerId, expected.version) }
            option("Delete")
            rule.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(24_000) { displayed.value == GifDocument() && recovery.read(storage).draft == null }
            assertEquals(named, GifStore.loadNamed(storage, "Root sequence original"))
            assertArrayEquals(redPixels, requireNotNull(resolver.openInputStream(red)).use { it.readBytes() })
            assertArrayEquals(bluePixels, requireNotNull(resolver.openInputStream(blue)).use { it.readBytes() })
        }
    }

    @Test fun coldUnsavedPhotoSequenceRelinksOnlyFramesUsingTheUnavailableOriginal() =
        verifyColdPhotoSequenceRelink(secondMissing = false)

    @Test fun coldGifWithTwoMissingOriginalsPublishesOnlyAfterBothExactReplacements() =
        verifyColdPhotoSequenceRelink(secondMissing = true)

    @Test fun coldGifRelinksAnOriginalUsedOnlyByUndo() =
        verifyColdPhotoSequenceRelink(secondMissing = false, historyOnly = true)

    @Test fun coldNamedGifDraftRelinksWithoutChangingItsNamedPhotoSequence() =
        verifyColdPhotoSequenceRelink(secondMissing = false, namedProject = true)

    @Test fun coldGifRecoversAnUnavailableNamedPhotoOriginalInAnotherUndoOwner() =
        verifyColdPhotoSequenceRelink(secondMissing = false, historyOnly = true, namedProject = true,
            independentHistoryOwner = true)

    private fun verifyColdPhotoSequenceRelink(
        secondMissing: Boolean, historyOnly: Boolean = false, namedProject: Boolean = false,
        independentHistoryOwner: Boolean = false
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "gif-cold-photo-sequence-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.isDirectory || providerRoot.mkdirs())
        val media = Files.createTempDirectory(providerRoot.toPath(), "gif-cold-photos-").toFile()
        val original = File(media, "original.png")
        val unrelated = File(media, "other-original.png")
        val replacement = File(media, "replacement.png")
        val changed = File(media, "changed.png")
        val secondOriginal = File(media, "second-original.png")
        val secondReplacement = File(media, "second-replacement.png")
        fun uri(file: File) = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
        val mounted = mutableStateOf(false)
        val generation = mutableIntStateOf(0)
        val displayed = mutableStateOf(GifDocument())
        val sessionView = mutableStateOf(GifWorkspaceSession())
        var picked: Uri? = null
        var answers = emptyList<Uri?>()
        var beforePick: (() -> Unit)? = null
        var launches = 0
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.OpenDocument)
                    assertArrayEquals(arrayOf("image/*"), input as Array<*>)
                    launches++
                    beforePick?.invoke()
                    val chosen = if (answers.isEmpty()) picked else answers.first().also { answers = answers.drop(1) }
                    if (chosen == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(chosen))
                }
            }
        }
        try {
            val red = png(Color.RED)
            val blue = png(Color.BLUE)
            val green = png(Color.GREEN)
            listOf(original, unrelated, replacement).forEach { it.writeBytes(red) }
            changed.writeBytes(blue)
            if (secondMissing) {
                secondOriginal.writeBytes(green)
                secondReplacement.writeBytes(green)
            }
            val source = ProMaskSourceRef(NamedProjectIdentity.version(red), red.size.toLong(), ProPixelSize(48, 48))
            val first = GifPhotoFrame(UUID.randomUUID().toString(), uri(original).toString(), 270, source)
            val independent = GifPhotoFrame(UUID.randomUUID().toString(), uri(unrelated).toString(), 510, source)
            val repeated = first.copy(id = UUID.randomUUID().toString(), holdMs = 180)
            val retimed = first.copy(holdMs = 320)
            val extra = if (secondMissing) listOf(GifPhotoFrame(UUID.randomUUID().toString(),
                uri(secondOriginal).toString(), 410, ProMaskSourceRef(
                    NamedProjectIdentity.version(green), green.size.toLong(), ProPixelSize(48, 48)))) else emptyList()
            fun document(frames: List<GifPhotoFrame>) =
                GifDocument(frames = frames.map { it.uri }, photoTrack = GifPhotoTrack(frames))
            val entry = document(listOf(first, independent, repeated) + extra)
            val remaining = independent.copy(id = UUID.randomUUID().toString(), holdMs = 180)
            val edited = if (historyOnly) document(listOf(independent, remaining))
                else document(listOf(independent, retimed, repeated) + extra)
            val named = if (namedProject) {
                val name = "Named photo recovery"
                assertTrue(GifStore.save(storage, name, entry))
                requireNotNull(GifStore.loadNamed(storage, name))
            } else null
            val name = named?.project?.name
            val historyIdentity = GifDocumentIdentity(
                entryDocument = if (historyOnly && !independentHistoryOwner) edited else entry,
                project = named?.project, savedDocument = named?.content)
            val identity = if (independentHistoryOwner) GifDocumentIdentity(entryDocument = edited) else historyIdentity
            val earlier = GifProjectSnapshot(entry, name, GifWorkspaceRoute.PHOTOS, historyIdentity, first.id)
            val state = GifWorkspaceSession(route = GifWorkspaceRoute.PHOTOS, identity = identity,
                savedName = identity.project?.name,
                identities = listOf(identity, historyIdentity).associateBy { it.ownerId },
                photoIndex = 1, photoTool = GifTool.TIMING,
                history = GifUndoStack(undo = listOf(earlier)), contentRevision = 1L)
            val frozen = recovery.bind(storage, GifRootRecoveryStore.Capture(edited, state, 1L), null) {}
            val before = recovery.publish(storage, recovery.read(storage), frozen) {}
            assertTrue(original.delete())
            if (secondMissing) assertTrue(secondOriginal.delete())
            beforePick = {
                assertEquals(before, recovery.read(storage))
                assertEquals(GifDocument(), displayed.value)
            }

            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    val work = remember { mutableStateOf(GifDocument()) }
                    val session = remember { mutableStateOf(GifWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides picker) {
                        GifMakerScreenContent(work.value, {
                            work.value = it
                            displayed.value = it
                        }, {}, {}, session.value, {
                            session.value = it
                            sessionView.value = it
                        })
                    }
                }
            }
            rule.runOnIdle { mounted.value = true }
            option("Recover GIF project…")
            waitText("Original selection canceled. You can recover this project again.")
            assertEquals(before, recovery.read(storage))
            rule.runOnIdle {
                assertEquals(GifDocument(), displayed.value)
                picked = uri(changed)
            }
            option("Recover GIF project…")
            waitText("Could not verify the original file. The recovery copy is unchanged.")
            assertEquals(before, recovery.read(storage))
            val newUri = uri(replacement)
            if (secondMissing) {
                rule.runOnIdle { answers = listOf(newUri, null) }
                option("Recover GIF project…")
                waitText("Original selection canceled. You can recover this project again.")
                assertEquals(before, recovery.read(storage))
                rule.runOnIdle { answers = listOf(newUri, uri(changed)) }
                option("Recover GIF project…")
                waitText("Could not verify the original file. The recovery copy is unchanged.")
                assertEquals(before, recovery.read(storage))
            }
            rule.runOnIdle {
                assertEquals(GifDocument(), displayed.value)
                if (secondMissing) answers = listOf(newUri, uri(secondReplacement)) else picked = newUri
            }
            option("Recover GIF project…")
            val extraRebound = extra.map { it.copy(uri = uri(secondReplacement).toString()) }
            val rebound = if (historyOnly) listOf(independent, remaining) else {
                listOf(independent, retimed.copy(uri = newUri.toString()), repeated.copy(uri = newUri.toString())) + extraRebound
            }
            val earlierRebound = listOf(first.copy(uri = newUri.toString()), independent,
                repeated.copy(uri = newUri.toString())) + extraRebound
            rule.waitUntil(24_000) { displayed.value.photoTrack?.frames == rebound }
            val receipt = requireNotNull(recovery.read(storage).draft)
            assertEquals(rebound, receipt.capture.document.photoTrack?.frames)
            if (named != null) {
                val retained = receipt.capture.session.identities.getValue(historyIdentity.ownerId)
                assertEquals(named.project, retained.project)
                assertEquals(entry, retained.entryDocument)
                assertEquals(entry, retained.savedDocument)
                assertEquals(setOf(first.id, repeated.id), retained.photoRelinks.keys)
                assertEquals(named, GifStore.loadNamed(storage, named.project.name))
                if (independentHistoryOwner) {
                    assertEquals(identity, receipt.capture.session.identity)
                    assertEquals(edited, receipt.capture.document)
                    val ownersByUri = receipt.sources.keys.groupBy({ it.uri }, { it.ownerId })
                    assertEquals(listOf(historyIdentity.ownerId), ownersByUri[newUri.toString()])
                    assertEquals(setOf(identity.ownerId, historyIdentity.ownerId), ownersByUri[independent.uri]?.toSet())
                }
            }
            if (historyOnly && !independentHistoryOwner) {
                assertEquals(edited, receipt.capture.document)
                assertEquals(edited, receipt.capture.session.identity?.entryDocument)
                assertEquals(setOf(first.id, repeated.id), receipt.capture.session.identity?.photoRelinks?.keys)
            }
            assertEquals(earlierRebound, receipt.capture.session.history.undo.single().document.photoTrack?.frames)
            assertEquals(setOf(independent.uri, newUri.toString()) + extraRebound.map { it.uri },
                receipt.sources.keys.map { it.uri }.toSet())
            assertEquals(1, receipt.capture.session.photoIndex)
            assertEquals(if (secondMissing) 3L else 2L, receipt.capture.revision)

            rule.runOnIdle {
                displayed.value = GifDocument()
                generation.intValue++
            }
            option("Recover GIF project…")
            rule.waitUntil(24_000) { displayed.value.photoTrack?.frames == rebound }
            rule.runOnIdle {
                assertEquals(if (secondMissing) 8 else 3, launches)
                assertEquals(1, sessionView.value.photoIndex)
            }
            fun assertCheckpointOwner(expected: GifDocumentIdentity, expectedFrames: List<GifPhotoFrame>, revision: Long) {
                rule.waitUntil(24_000) { recovery.read(storage).draft?.capture?.revision == revision }
                val persisted = requireNotNull(recovery.read(storage).draft).capture
                assertEquals(expectedFrames, persisted.document.photoTrack?.frames)
                assertEquals(expected.ownerId, persisted.session.identity?.ownerId)
                assertEquals(expected.project?.name, persisted.session.savedName)
            }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(earlierRebound, displayed.value.photoTrack?.frames) }
            if (independentHistoryOwner) assertCheckpointOwner(historyIdentity, earlierRebound, receipt.capture.revision + 1)
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(rebound, displayed.value.photoTrack?.frames) }
            if (independentHistoryOwner) assertCheckpointOwner(identity, rebound, receipt.capture.revision + 2)
            assertArrayEquals(red, replacement.readBytes())
            assertArrayEquals(red, unrelated.readBytes())
            assertArrayEquals(blue, changed.readBytes())
            if (secondMissing) assertArrayEquals(green, secondReplacement.readBytes())
            if (named != null) {
                assertEquals(identity.project?.name, sessionView.value.savedName)
                assertEquals(named, GifStore.loadNamed(storage, named.project.name))
                assertFalse(original.exists())
            }
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
            check(media.deleteRecursively())
        }
    }

    @Test fun relinkingOnePhotoRestoresTheOrderedSequenceWithoutRedirectingItsIdenticalSibling() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "gif-photo-relink-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val sourceRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(sourceRoot.mkdirs() || sourceRoot.isDirectory)
        val media = Files.createTempDirectory(sourceRoot.toPath(), "gif-photo-relink-sources-").toFile()
        val red = png(Color.RED)
        val old = File(media, "original.png")
        val sibling = File(media, "sibling.png")
        val replacement = File(media, "replacement.png")
        fun uri(file: File) = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
        val replacementUri = uri(replacement)
        var pickedUri = replacementUri
        var pickerLaunches = 0
        val mounted = mutableStateOf(false)
        val epoch = mutableIntStateOf(0)
        val displayed = mutableStateOf(GifDocument())
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.OpenDocument)
                    pickerLaunches++
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(pickedUri))
                }
            }
        }

        fun remount() = rule.runOnIdle {
            displayed.value = GifDocument()
            epoch.intValue++
        }

        Closeable {
            try {
                if (mounted.value) {
                    rule.runOnIdle { mounted.value = false }
                    rule.waitForIdle()
                }
            } finally {
                Closeable { check(folder.deleteRecursively()) }.use { check(media.deleteRecursively()) }
            }
        }.use {
            listOf(old, sibling, replacement).forEach { it.writeBytes(red) }
            val original = ProMaskSourceRef(NamedProjectIdentity.version(red), red.size.toLong(), ProPixelSize(48, 48))
            val first = GifPhotoFrame(UUID.randomUUID().toString(), uri(old).toString(), 270, original)
            val second = GifPhotoFrame(UUID.randomUUID().toString(), uri(sibling).toString(), 510, original)
            val track = GifPhotoTrack(listOf(first, second))
            verifyRetainedRelinksBeyondActiveFrameLimit(storage, first, replacementUri.toString())
            val name = "Two independent photos"
            assertTrue(GifStore.save(storage, name, GifDocument(frames = track.frames.map { it.uri }, photoTrack = track)))
            val named = requireNotNull(GifStore.loadNamed(storage, name))

            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val work = remember { mutableStateOf(GifDocument()) }
                    val session = remember { mutableStateOf(GifWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        GifMakerScreenContent(work.value, {
                            work.value = it
                            displayed.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            rule.runOnIdle { mounted.value = true }
            option("Open project…")
            waitText(name)
            tapVisible(name)
            waitText("Photo 2")
            tapVisible("Photo 1")
            tapVisible("Later →")
            rule.waitUntil(24_000) {
                recovery.read(storage).draft?.capture?.document?.photoTrack?.frames == listOf(second, first)
            }
            assertTrue(old.delete())
            tapVisible("Relink original photo…")
            waitText("Original photo relinked. Frame timing is kept.")
            val rebound = first.copy(uri = replacementUri.toString())
            rule.waitUntil(24_000) {
                recovery.read(storage).draft?.capture?.document?.photoTrack?.frames == listOf(second, rebound)
            }
            val snapshot = requireNotNull(recovery.read(storage).draft)
            assertEquals(setOf(rebound.uri, second.uri), snapshot.sources.keys.map { it.uri }.toSet())
            assertEquals(setOf(first.id), snapshot.capture.session.identity?.photoRelinks?.keys)
            assertEquals(listOf(second, first),
                snapshot.capture.session.history.undo.last().document.photoTrack?.frames)
            assertEquals(named, GifStore.loadNamed(storage, name))

            remount()
            option("Recover GIF project…")
            rule.waitUntil(24_000) { displayed.value.photoTrack?.frames == listOf(second, rebound) }
            tapVisible("Photo 2")
            rule.waitUntil(24_000) {
                rule.onAllNodesWithContentDescription("Animated GIF frame preview").fetchSemanticsNodes().isNotEmpty()
            }
            val preview = rule.onNodeWithContentDescription("Animated GIF frame preview").captureToImage().asAndroidBitmap()
            assertEquals(Color.RED, preview.getPixel(preview.width / 2, preview.height / 2))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(listOf(rebound, second), displayed.value.photoTrack?.frames) }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(listOf(second, rebound), displayed.value.photoTrack?.frames) }
            assertEquals(named, GifStore.loadNamed(storage, name))
            assertArrayEquals(red, replacement.readBytes())

            remount()
            val unchangedRecovery = recovery.read(storage)
            sibling.writeBytes(png(Color.BLUE))
            // Offer this changed sibling, never the distinct good replacement used by the earlier relink.
            rule.runOnIdle { pickedUri = uri(sibling) }
            option("Recover GIF project…")
            waitText("Could not verify the original file. The recovery copy is unchanged.")
            rule.runOnIdle {
                assertEquals(2, pickerLaunches)
                assertEquals(GifDocument(), displayed.value)
            }
            assertEquals(unchangedRecovery, recovery.read(storage))
            assertEquals(named, GifStore.loadNamed(storage, name))
        }
    }

    @Test fun partialLegacyPhotoHistoryCanBeReadWithoutAdmittingPartialNamedSaves() {
        val legacy = GifDocument(frames = listOf("content://gz.example/one"))
        val exactBytes = GifStore.encodeRecovery(legacy)
        assertEquals(legacy, GifStore.decodeRecovery(exactBytes))
        assertNull(GifStore.decode(exactBytes))
        assertThrows(IllegalArgumentException::class.java) { GifStore.encode(legacy) }
        val retained = GifPhotoTrack(listOf(GifPhotoFrame(UUID.randomUUID().toString(), legacy.frames.single(), 350,
            ProMaskSourceRef("c".repeat(64), 88, ProPixelSize(48, 48)))))
        val verified = legacy.copy(photoTrack = retained)
        val typedBytes = GifStore.encodeRecovery(verified)
        assertEquals(verified, GifStore.decodeRecovery(typedBytes))
        assertNull(verified.photoPlayback())
        assertNull(GifStore.decode(typedBytes))
        assertThrows(IllegalArgumentException::class.java) { GifStore.encode(verified) }
        val emptied = verified.withPhotoTrack(GifPhotoTrack(emptyList()))
        val typedEmptyBytes = GifStore.encodeRecovery(emptied)
        assertEquals(emptied, GifStore.decodeRecovery(typedEmptyBytes))
        assertNull(emptied.photoPlayback())
        assertNull(GifStore.decode(typedEmptyBytes))
        assertThrows(IllegalArgumentException::class.java) { GifStore.encode(emptied) }
    }

    private fun verifyRetainedRelinksBeyondActiveFrameLimit(
        storage: Context, original: GifPhotoFrame, replacement: String
    ) {
        val carrier = File(storage.filesDir, "retained-relinks").also { check(it.mkdir()) }
        val context = object : ContextWrapper(storage) { override fun getFilesDir() = carrier }
        val frames = List(21) { original.copy(id = UUID.randomUUID().toString()) }
        val source = requireNotNull(original.sourceIdentity)
        val aliases = frames.associate { it.id to GifPhotoRelink(replacement, source, setOf(original.uri)) }
        fun document(frames: List<GifPhotoFrame>) =
            GifDocument(frames = frames.map { it.uri }, photoTrack = GifPhotoTrack(frames))
        val entry = document(frames.take(20))
        val history = document(frames.drop(1))
        val owner = GifDocumentIdentity(entryDocument = entry, photoRelinks = aliases)
        val route = GifWorkspaceRoute.PHOTOS
        val head = owner.readable(entry)
        val session = GifWorkspaceSession(route = route, identity = owner, identities = mapOf(owner.ownerId to owner),
            history = GifUndoStack(undo = listOf(GifProjectSnapshot(history, null, route, owner))),
            contentRevision = 1L)
        val capture = GifRootRecoveryStore.Capture(head, session, 1L)
        val draft = recovery.bind(context, capture, null) {}
        assertEquals(1, draft.sources.size)
        recovery.publish(context, recovery.read(context), draft) {}
        val restored = requireNotNull(recovery.read(context).draft)
        assertEquals(21, restored.capture.session.identity?.photoRelinks?.size)
        assertEquals(capture, restored.capture)
        recovery.verify(context, restored) {}
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        tapVisible(label)
    }

    private fun tapVisible(label: String) {
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun waitText(label: String) = rule.waitUntil(24_000) {
        rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
}

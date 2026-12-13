package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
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
import com.greenezone.gzphotoeditor.editor.GifEncodingPalette
import com.greenezone.gzphotoeditor.editor.GifPaletteStyle
import com.greenezone.gzphotoeditor.editor.GifSourceMetadata
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import com.greenezone.gzphotoeditor.editor.GifTimedOverlayKind
import com.greenezone.gzphotoeditor.editor.GifVideoFrameHold
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.GifVideoClip
import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifDocumentIdentity
import com.greenezone.gzphotoeditor.editor.GifUndoStack
import com.greenezone.gzphotoeditor.ui.GifProjectSnapshot
import com.greenezone.gzphotoeditor.ui.GifVideoRelink
import com.greenezone.gzphotoeditor.ui.GifWorkspaceRoute
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import com.greenezone.gzphotoeditor.ui.LocalGifPausedFramePresentationGate
import com.greenezone.gzphotoeditor.ui.VideoGifTab
import com.greenezone.gzphotoeditor.ui.resetGifEdits
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifVideoProjectRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val recovery = GifRootRecoveryStore

    @Test fun coldAnimatedSourceRestoresActualPlayheadAndSeparateNamedHistory() {
        val activity = rule.activity
        val mode = InstrumentationRegistry.getArguments().getString("gzGifVideoRootPhase", "full")
        require(mode in setOf("full", "seed", "resume"))
        val folder = if (mode == "full") Files.createTempDirectory(activity.cacheDir.toPath(), "gif-video-root-").toFile()
        else File(activity.filesDir, "gif-video-root-process-proof").also {
            if (mode == "seed") check(it.mkdir()) else check(it.isDirectory)
        }
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
        }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val displayed = mutableStateOf(GifDocument())
        val sessionView = mutableStateOf(GifWorkspaceSession())
        val marker = File(folder, "test-owner-pid")
        val checkpointFile = File(folder, "gz_gif_last_root")
        val inspectedTick = 45L
        val holdNextOrdinaryFrame = AtomicBoolean(false)
        val ordinaryFrameDecoded = CompletableDeferred<Unit>()
        val releaseOrdinaryFrame = CompletableDeferred<Unit>()
        val beforePausedPresentation: suspend (Int) -> Unit = { frame ->
            if (frame == 2 && holdNextOrdinaryFrame.get()) {
                ordinaryFrameDecoded.complete(Unit)
                releaseOrdinaryFrame.await()
            }
        }
        var provider: Uri? = null

        fun waitGreenFrameWithBar(placement: GifCaptionPlacement, barColor: Int) {
            rule.waitUntil(24_000) {
                if (rule.onAllNodesWithContentDescription("GIF preview, frame 2").fetchSemanticsNodes().isEmpty()) {
                    return@waitUntil false
                }
                val bitmap = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
                try {
                    val x = bitmap.width / 2
                    val center = bitmap.height / 2
                    val barRows = if (placement == GifCaptionPlacement.TOP) 0 until center else center until bitmap.height
                    bitmap.getPixel(x, center) == Color.GREEN && barRows.any { bitmap.getPixel(x, it) == barColor }
                } finally {
                    bitmap.recycle()
                }
            }
        }
        try {
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val work = remember { mutableStateOf(GifDocument()) }
                    val session = remember { mutableStateOf(GifWorkspaceSession()) }
                    CompositionLocalProvider(
                        LocalContext provides storage,
                        LocalGifPausedFramePresentationGate provides beforePausedPresentation
                    ) {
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
            if (mode != "resume") {
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "gz-gif-clip-" + UUID.randomUUID() + ".gif")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    })).also { provider = it }
                val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
                val document = GifDocument(frames = colors.indices.map { "content://gz.example/frame/" + it },
                    delayMs = 350, forever = false)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                    GifEncoder.write(output, document) { frame ->
                        Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[frame]) }
                    }
                }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null))
                val raw = VideoGifSource.document(activity, uri)
                val source = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
                val digest = NamedProjectIdentity.version(source)
                val clip = requireNotNull(raw.video)
                val cue = GifTimedCaption(UUID.randomUUID().toString(), "", 35, 70, GifCaptionPlacement.BOTTOM,
                    GifCaptionAppearanceKeys(listOf(GifCaptionAppearanceKey(10, GifCaptionPlacement.TOP, GifCaptionTone.CYAN))),
                    GifTimedOverlayKind.COLOR_BAR)
                val initial = raw.copy(video = clip.copy(fingerprint = GifVideoFingerprint(digest, source.size.toLong())),
                    timedCaptions = GifTimedCaptions(listOf(cue), listOf(cue.id)))
                assertEquals(listOf(0L, 350L, 700L), initial.video?.sourceTimesMs)
                assertEquals(20, JSONObject(GifStore.encode(initial)).getInt("version"))
                assertTrue(GifStore.save(storage, "Root animated original", initial))
                val originalNamedVersion = requireNotNull(GifStore.loadNamed(storage, "Root animated original")).project.version

                option("Open project…")
                waitText("Root animated original")
                tap("Root animated original")
                waitText("Frame 1 of 3")
                rule.waitUntil(24_000) {
                    rule.onAllNodesWithContentDescription("GIF preview, frame 1").fetchSemanticsNodes().isNotEmpty()
                }
                tap("Reverse")
                tap("Reverse")
                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.onNodeWithContentDescription("Scrub GIF frames")
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                waitText("Frame 2 of 3")
                waitGreenFrameWithBar(GifCaptionPlacement.BOTTOM, Color.WHITE)
                rule.waitUntil(30_000) {
                    recovery.read(storage).draft?.capture?.let {
                        it.document.video?.reverse == true && it.session.videoPosition == 1 &&
                            it.session.videoSeek == 1 && it.session.videoCaptionTick == null &&
                            it.session.history.redo.singleOrNull()?.document?.video?.reverse == false
                    } ?: false
                }
                val ordinaryView = JSONObject(checkpointFile.readText())
                assertEquals(1, ordinaryView.getInt("version"))
                assertFalse(ordinaryView.has("videoCaptionTick"))

                tap("Caption")
                rule.onNodeWithTag("gif-preview-appearance-key-0").performScrollTo().assertIsEnabled().performClick()
                waitGreenFrameWithBar(GifCaptionPlacement.TOP, GifCaptionTone.CYAN.color)
                tap("Timeline")
                waitText("Frame 2 of 3")
                rule.waitUntil(30_000) {
                    recovery.read(storage).draft?.capture?.let {
                        it.document.video?.reverse == true && it.session.videoPosition == 1 &&
                            it.session.videoSeek == 1 && it.session.videoCaptionTick == inspectedTick &&
                            it.session.videoTab == VideoGifTab.TIMELINE &&
                            it.session.history.redo.singleOrNull()?.document?.video?.reverse == false
                    } ?: false
                }
                if (mode == "seed") {
                    val receipt = requireNotNull(recovery.read(storage).version)
                    marker.writeText(listOf(Process.myPid().toString(), receipt, digest, originalNamedVersion)
                        .joinToString("\n"))
                    Log.i("GzGifVideoRootProcess", "seed pid=" + Process.myPid() + " version=" + receipt)
                    return
                }
                rule.runOnIdle {
                    displayed.value = GifDocument()
                    sessionView.value = GifWorkspaceSession()
                    epoch.intValue++
                }
            }
            val snapshot = recovery.read(storage)
            val capture = requireNotNull(snapshot.draft).capture
            val keyedView = JSONObject(checkpointFile.readText())
            assertEquals(4, keyedView.getInt("version"))
            assertEquals(inspectedTick, keyedView.getLong("videoCaptionTick"))
            if (mode == "full") {
                val invalidFolder = File(folder, "invalid-caption-view").apply { check(mkdir()) }
                val invalid = object : ContextWrapper(activity) {
                    override fun getFilesDir() = invalidFolder
                }
                val invalidFile = File(invalidFolder, checkpointFile.name)
                invalidFile.writeText(JSONObject(keyedView.toString()).put("videoCaptionTick", inspectedTick + 1).toString())
                assertTrue("A tick between part boundaries cannot be recovered.",
                    runCatching { recovery.read(invalid) }.isFailure)
                invalidFile.writeText(JSONObject(keyedView.toString()).put("videoCaptionTick", 35).toString())
                assertTrue("The first part is represented by the ordinary seek position.",
                    runCatching { recovery.read(invalid) }.isFailure)
                invalidFile.writeText(JSONObject(keyedView.toString()).put("seek", 2).put("position", 2).toString())
                assertTrue("A keyed tick must belong to the saved frame occurrence.",
                    runCatching { recovery.read(invalid) }.isFailure)
            }
            val original = requireNotNull(GifStore.loadNamed(storage, "Root animated original"))
            assertEquals(20, JSONObject(GifStore.encode(original.content)).getInt("version"))
            val uri = Uri.parse(requireNotNull(original.content.video).uri).also { provider = it }
            val sourceBytes = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            if (mode == "resume") {
                val seed = marker.readLines()
                assertNotEquals(seed[0].toInt(), Process.myPid())
                assertEquals(seed[1], snapshot.version)
                assertEquals(seed[2], NamedProjectIdentity.version(sourceBytes))
                assertEquals(seed[3], original.project.version)
                Log.i("GzGifVideoRootProcess", "resume pid=" + Process.myPid() + " oldPid=" + seed[0] +
                    " version=" + snapshot.version)
            }
            assertEquals(original.project, capture.session.identity?.project)
            assertEquals(original.content, capture.session.identity?.entryDocument)
            assertEquals(original.content, capture.session.identity?.savedDocument)
            assertEquals(true, capture.document.video?.reverse)
            assertEquals(1, capture.session.videoPosition)
            assertEquals(1, capture.session.videoSeek)
            assertEquals(inspectedTick, capture.session.videoCaptionTick)
            option("Recover GIF project…")
            waitText("Frame 2 of 3")
            waitGreenFrameWithBar(GifCaptionPlacement.TOP, GifCaptionTone.CYAN.color)
            val play = hasText("Play", substring = false) and hasClickAction() and isEnabled()
            rule.onNode(play).assertIsEnabled()
            rule.runOnIdle {
                assertEquals(capture.document, displayed.value)
                assertEquals(capture.session, sessionView.value)
            }

            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(false, displayed.value.video?.reverse) }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(capture.document, displayed.value) }
            waitText("Frame 1 of 3")
            if (mode == "full") {
                tap("Caption")
                val keyAction = requireNotNull(rule.onNodeWithTag("gif-preview-appearance-key-0")
                    .performScrollTo().assertIsEnabled().fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action)
                val timeline = hasText("Timeline", substring = false) and hasClickAction()
                val leaveCaption = requireNotNull(rule.onNode(timeline).performScrollTo().assertIsEnabled()
                    .fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action)
                rule.runOnIdle {
                    leaveCaption()
                    keyAction()
                }
                waitText("Frame 1 of 3")

                tap("Caption")
                rule.runOnIdle { keyAction() }
                tap("Timeline")
                waitText("Frame 1 of 3")
            }
            rule.onNodeWithContentDescription("Scrub GIF frames")
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
            waitText("Frame 2 of 3")
            waitGreenFrameWithBar(GifCaptionPlacement.BOTTOM, Color.WHITE)
            rule.waitUntil(30_000) {
                recovery.read(storage).draft?.capture?.let {
                    it.revision > capture.revision && it.document == capture.document &&
                        it.session.videoSeek == 1 && it.session.videoPosition == 1 && it.session.videoCaptionTick == null
                } ?: false
            }

            if (mode == "full") {
                holdNextOrdinaryFrame.set(true)
                try {
                    rule.onNodeWithContentDescription("Scrub GIF frames")
                        .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(2f)) }
                    waitText("Frame 3 of 3")
                    rule.waitUntil(15_000) { ordinaryFrameDecoded.isCompleted }
                    rule.onNodeWithContentDescription("GIF preview, frame 2").assertExists()

                    tap("Output colors")
                    rule.waitUntil(30_000) {
                        recovery.read(storage).draft?.capture?.session?.videoTab == VideoGifTab.OUTPUT
                    }
                    val pending = requireNotNull(recovery.read(storage).draft).capture
                    assertEquals(capture.document, pending.document)
                    assertEquals(1, pending.session.videoSeek)
                    assertEquals(1, pending.session.videoPosition)
                    assertNull(pending.session.videoCaptionTick)
                } finally {
                    holdNextOrdinaryFrame.set(false)
                    releaseOrdinaryFrame.complete(Unit)
                }
                rule.waitUntil(24_000) {
                    rule.onAllNodesWithContentDescription("GIF preview, frame 3").fetchSemanticsNodes().isNotEmpty()
                }
                rule.waitUntil(30_000) {
                    recovery.read(storage).draft?.capture?.session?.videoPosition == 2
                }
                tap("Timeline")
                rule.onNodeWithContentDescription("Scrub GIF frames")
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                waitGreenFrameWithBar(GifCaptionPlacement.BOTTOM, Color.WHITE)
            }

            rule.onNode(play).performClick()
            waitText("Frame 3 of 3")
            rule.waitUntil(24_000) {
                rule.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodesWithContentDescription("GIF preview, frame 3").fetchSemanticsNodes().isNotEmpty()
            }
            tap("Caption")
            rule.onNodeWithTag("gif-add-timed-color-bar").performScrollTo().assertIsEnabled().performClick()
            val settledFrameStart = hasText("Use frame start", substring = false) and isEnabled()
            rule.waitUntil(15_000) { rule.onAllNodes(settledFrameStart).fetchSemanticsNodes().isNotEmpty() }
            tap("Cancel")
            tap("Output colors")
            rule.waitUntil(30_000) {
                recovery.read(storage).draft?.capture?.let {
                    it.document == capture.document && it.session.videoSeek == 2 &&
                        it.session.videoPosition == 2 && it.session.videoTab == VideoGifTab.OUTPUT &&
                        it.session.videoCaptionTick == null
                } ?: false
            }
            assertEquals(1, JSONObject(checkpointFile.readText()).getInt("version"))
            assertEquals(original, GifStore.loadNamed(storage, "Root animated original"))
            assertArrayEquals(sourceBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            if (mode != "seed" || !marker.isFile) {
                provider?.let { resolver.delete(it, null, null) }
                folder.deleteRecursively()
            }
        }
    }

    @Test fun coldUnsavedGifRelinksOnlyTheExactOriginalAndKeepsTheTimeline() = verifyColdAnimatedRelink()

    @Test fun coldNamedAnimatedGifRelinksWithoutChangingItsNamedBaseline() =
        verifyColdAnimatedRelink(namedProject = true)

    @Test fun multipleRetainedVideoRelinksPreserveEachOriginalAndReopen() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "gif-multi-relink-").toFile()
        Closeable { check(folder.deleteRecursively()) }.use {
            verifyMultipleRetainedVideoRelinks(object : ContextWrapper(activity) { override fun getFilesDir() = folder })
        }
    }

    private fun verifyMultipleRetainedVideoRelinks(storage: Context) {
        val prior = "content://gz.example/prior.gif"
        val retained = "content://gz.example/retained.gif"
        val missing = "content://gz.example/missing.gif"
        val independent = "content://gz.example/independent.gif"
        val replacement = "content://gz.example/replacement.gif"
        val fingerprint = GifVideoFingerprint("ab".repeat(32), 57L)
        fun document(uri: String) = GifDocument(video = GifVideoClip(uri = uri, durationMs = 1_000,
            sourceTimesMs = listOf(0, 500), isGif = true, fingerprint = fingerprint))

        val historyOwner = GifDocumentIdentity(entryDocument = document(prior),
            videoRelinks = listOf(GifVideoRelink(retained, fingerprint, true, setOf(prior))))
        val otherOwner = GifDocumentIdentity(entryDocument = document(independent))
        val source = GifRootRecoveryStore.SourceKey(historyOwner.ownerId, missing)
        val proof = GifRootRecoveryStore.Fingerprint(fingerprint.bytes, fingerprint.sha256)
        val previous = document(missing)
        val rawRetained = GifProjectSnapshot(document(retained), null, GifWorkspaceRoute.VIDEO, historyOwner)

        for (isActive in listOf(true, false)) {
            val active = if (isActive) historyOwner else otherOwner
            val current = if (isActive) previous else otherOwner.entryDocument
            val earlier = listOf(rawRetained) + if (isActive) emptyList() else listOf(
                GifProjectSnapshot(previous, null, GifWorkspaceRoute.VIDEO, historyOwner)
            )
            val owners = listOf(active, historyOwner).associateBy { it.ownerId }
            val session = GifWorkspaceSession(route = GifWorkspaceRoute.VIDEO, identity = active,
                identities = owners, history = GifUndoStack(undo = earlier), contentRevision = 1)
            val capture = GifRootRecoveryStore.Capture(current, session, 1)
            val sources = (setOf(source, GifRootRecoveryStore.SourceKey(historyOwner.ownerId, retained)) +
                if (isActive) emptySet() else setOf(GifRootRecoveryStore.SourceKey(otherOwner.ownerId, independent)))
                .associateWith { proof }
            val snapshot = recovery.publish(storage, recovery.read(storage),
                GifRootRecoveryStore.Draft(capture, sources)) {}
            assertEquals(snapshot, recovery.read(storage))
            val unavailable = GifRootRecoveryStore.SourceUnavailable(source, java.io.IOException("Unavailable"))
            val request = requireNotNull(recovery.missingOriginal(snapshot, unavailable))
            val error = assertThrows(IllegalStateException::class.java) {
                recovery.replaceMissingOriginal(snapshot, request, Uri.parse(prior))
            }
            assertTrue(error.message.orEmpty().contains("change another original"))
            assertEquals(document(retained), historyOwner.readable(historyOwner.entryDocument))
            assertEquals(snapshot, recovery.read(storage))

            val rebound = recovery.replaceMissingOriginal(snapshot, request, Uri.parse(replacement))
            val persisted = recovery.publish(storage, snapshot, rebound) {}
            assertEquals(persisted, recovery.read(storage))
            val restored = requireNotNull(recovery.read(storage).draft)
            val restoredOwner = restored.capture.session.identities.getValue(historyOwner.ownerId)
            assertEquals(setOf(retained, replacement), restoredOwner.videoRelinks.map { it.uri }.toSet())
            assertEquals(document(retained), restoredOwner.readable(historyOwner.entryDocument))
            assertEquals(document(replacement), restoredOwner.readable(previous))
            assertEquals(document(if (isActive) replacement else independent), restored.capture.document)
            assertEquals(sources - source + (GifRootRecoveryStore.SourceKey(historyOwner.ownerId, replacement) to proof),
                restored.sources)

            val oldAlternate = GifRootRecoveryStore.SourceKey(historyOwner.ownerId, retained)
            val unavailableAgain = GifRootRecoveryStore.SourceUnavailable(oldAlternate, java.io.IOException("Unavailable"))
            val secondRequest = requireNotNull(recovery.missingOriginal(persisted, unavailableAgain))
            val newAlternate = "content://gz.example/second-replacement.gif"
            val reboundAgain = recovery.replaceMissingOriginal(persisted, secondRequest, Uri.parse(newAlternate))
            val savedAgain = recovery.publish(storage, persisted, reboundAgain) {}
            val verifiedAgain = recovery.read(storage)
            assertEquals(savedAgain, verifiedAgain)
            val recoveredAgain = requireNotNull(verifiedAgain.draft)
            val ownerAgain = recoveredAgain.capture.session.identities.getValue(historyOwner.ownerId)
            assertEquals(document(newAlternate), ownerAgain.readable(historyOwner.entryDocument))
            assertEquals(document(newAlternate), ownerAgain.readable(document(retained)))
            assertEquals(document(replacement), ownerAgain.readable(previous))
            assertEquals(restored.capture.document, recoveredAgain.capture.document)
            assertEquals(restored.sources - oldAlternate +
                (GifRootRecoveryStore.SourceKey(historyOwner.ownerId, newAlternate) to proof), recoveredAgain.sources)
        }
    }

    @Test fun coldGifRestoresAnUnavailableNamedAnimatedOriginalInAnotherUndoOwner() =
        verifyColdAnimatedRelink(namedProject = true, independentHistoryOwner = true)

    private fun verifyColdAnimatedRelink(namedProject: Boolean = false, independentHistoryOwner: Boolean = false) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "gif-cold-unsaved-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val sourceRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(sourceRoot.isDirectory || sourceRoot.mkdirs())
        val files = Files.createTempDirectory(sourceRoot.toPath(), "gif-cold-unsaved-sources-").toFile()
        val original = File(files, "original.gif")
        val replacement = File(files, "replacement.gif")
        val changed = File(files, "changed.gif")
        val independent = File(files, "independent.gif")
        fun uri(file: File) = FileProvider.getUriForFile(activity, "${activity.packageName}.nativework", file)
        val mounted = mutableStateOf(false)
        val generation = mutableIntStateOf(0)
        val displayed = mutableStateOf(GifDocument())
        var picked: Uri? = null
        var pickerLaunches = 0
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.OpenDocument)
                    assertArrayEquals(arrayOf("image/gif"), input as Array<*>)
                    pickerLaunches++
                    val selected = picked
                    if (selected == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(selected))
                }
            }
        }
        try {
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            original.outputStream().use { output ->
                GifEncoder.write(output, GifDocument(
                    frames = colors.indices.map { "content://gz.example/cold/$it" }, delayMs = 350
                )) { index ->
                    Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
                }
            }
            val bytes = original.readBytes()
            replacement.writeBytes(bytes)
            changed.writeBytes(bytes.copyOf().also { it[it.lastIndex] = 0 })
            val raw = VideoGifSource.document(activity, uri(original))
            val initial = raw.copy(video = requireNotNull(raw.video).copy(
                fingerprint = GifVideoFingerprint(NamedProjectIdentity.version(bytes), bytes.size.toLong())))
            val named = if (namedProject) {
                val name = "Named animated recovery"
                assertTrue(GifStore.save(storage, name, initial))
                requireNotNull(GifStore.loadNamed(storage, name))
            } else null
            val namedSession = named?.let { stored ->
                val identity = GifDocumentIdentity(entryDocument = initial, project = stored.project,
                    savedDocument = stored.content)
                GifWorkspaceSession(route = GifWorkspaceRoute.VIDEO, identity = identity,
                    savedName = stored.project.name, identities = mapOf(identity.ownerId to identity))
            }
            val separateDocument = if (independentHistoryOwner) {
                independent.writeBytes(bytes)
                initial.copy(video = requireNotNull(initial.video).copy(uri = uri(independent).toString(), reverse = true))
            } else null
            if (separateDocument != null) {
                val historical = requireNotNull(namedSession?.identity)
                val owner = GifDocumentIdentity(entryDocument = separateDocument)
                val previous = GifProjectSnapshot(initial, historical.project?.name, GifWorkspaceRoute.VIDEO, historical)
                val session = GifWorkspaceSession(route = GifWorkspaceRoute.VIDEO, identity = owner, videoPosition = 1,
                    videoSeek = 1, identities = mapOf(owner.ownerId to owner, historical.ownerId to historical),
                    history = GifUndoStack(undo = listOf(previous)), contentRevision = 1)
                val capture = GifRootRecoveryStore.Capture(separateDocument, session, session.contentRevision)
                recovery.publish(storage, recovery.read(storage), recovery.bind(storage, capture, null) {}) {}
            }
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    val seedActive = generation.intValue == 0 && !independentHistoryOwner
                    val work = remember { mutableStateOf(if (seedActive) initial else GifDocument()) }
                    val session = remember {
                        mutableStateOf(if (seedActive) namedSession ?: GifWorkspaceSession() else GifWorkspaceSession())
                    }
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides picker) {
                        GifMakerScreenContent(work.value, {
                            work.value = it
                            displayed.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            rule.runOnIdle { mounted.value = true }
            if (separateDocument == null) {
                waitText("Frame 1 of 3")
                tap("Reverse")
                rule.onNodeWithContentDescription("Scrub GIF frames")
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                waitText("Frame 2 of 3")
                rule.waitUntil(30_000) {
                    recovery.read(storage).draft?.capture?.let {
                        it.document.video?.reverse == true && it.session.videoPosition == 1 &&
                            it.session.history.undo.singleOrNull()?.document == initial
                    } == true
                }
            }
            val before = recovery.read(storage)
            val oldCapture = requireNotNull(before.draft).capture
            assertEquals(named?.project.takeUnless { independentHistoryOwner }, oldCapture.session.identity?.project)

            fun remount() = rule.runOnIdle {
                displayed.value = GifDocument()
                generation.intValue++
            }
            remount()
            assertTrue(original.delete())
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
            val replacementUri = uri(replacement)
            rule.runOnIdle {
                assertEquals(GifDocument(), displayed.value)
                picked = replacementUri
            }
            option("Recover GIF project…")
            waitText("Frame 2 of 3")
            val rebound = recovery.read(storage)
            assertNotEquals(before.version, rebound.version)
            val checkpoint = requireNotNull(rebound.draft)
            assertEquals(oldCapture.revision + 1, checkpoint.capture.revision)
            val history = oldCapture.session.history
            val originalUndo = history.undo.single()
            val readableUndo = originalUndo.copy(document = originalUndo.document.copy(
                video = requireNotNull(originalUndo.document.video).copy(uri = replacementUri.toString())))
            assertEquals(history.copy(undo = listOf(readableUndo)), checkpoint.capture.session.history)
            val reboundActiveUri = if (independentHistoryOwner) uri(independent) else replacementUri
            val historicalOwner = requireNotNull(originalUndo.identity)
            val activeOwner = requireNotNull(oldCapture.session.identity)
            assertEquals(setOf(
                GifRootRecoveryStore.SourceKey(historicalOwner.ownerId, replacementUri.toString()),
                GifRootRecoveryStore.SourceKey(activeOwner.ownerId, reboundActiveUri.toString())
            ), checkpoint.sources.keys)
            if (separateDocument != null) {
                assertEquals(separateDocument, checkpoint.capture.document)
                assertEquals(activeOwner, checkpoint.capture.session.identity)
            }
            if (named != null) {
                val retained = checkpoint.capture.session.identities.getValue(requireNotNull(originalUndo.identity).ownerId)
                assertEquals(named.project, retained.project)
                assertEquals(initial, retained.entryDocument)
                assertEquals(initial, retained.savedDocument)
                assertEquals(setOf(uri(original).toString()), retained.videoRelinks.single().replaced)
                assertEquals(named, GifStore.loadNamed(storage, named.project.name))
            }

            remount()
            option("Recover GIF project…")
            waitText("Frame 2 of 3")
            rule.runOnIdle {
                assertEquals(3, pickerLaunches)
                assertEquals(true, displayed.value.video?.reverse)
                assertEquals(reboundActiveUri.toString(), displayed.value.video?.uri)
            }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle {
                assertEquals(false, displayed.value.video?.reverse)
                assertEquals(replacementUri.toString(), displayed.value.video?.uri)
            }
            if (separateDocument != null) {
                rule.waitUntil(24_000) {
                    recovery.read(storage).draft?.capture?.session?.identity?.ownerId == historicalOwner.ownerId
                }
                val restored = requireNotNull(recovery.read(storage).draft).capture
                assertEquals(named?.project?.name, restored.session.savedName)
                assertEquals(readableUndo.document, restored.document)
                val redo = restored.session.history.redo.single()
                assertEquals(activeOwner.ownerId, redo.identity?.ownerId)
                assertEquals(separateDocument, redo.document)
            }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle {
                assertEquals(true, displayed.value.video?.reverse)
                assertEquals(reboundActiveUri.toString(), displayed.value.video?.uri)
            }
            if (separateDocument != null) {
                rule.waitUntil(24_000) {
                    recovery.read(storage).draft?.capture?.session?.identity?.ownerId == activeOwner.ownerId
                }
                val restored = requireNotNull(recovery.read(storage).draft).capture
                assertNull(restored.session.savedName)
                assertEquals(separateDocument, restored.document)
                val undo = restored.session.history.undo.single()
                assertEquals(historicalOwner.ownerId, undo.identity?.ownerId)
                assertEquals(readableUndo.document, undo.document)
                assertArrayEquals(bytes, independent.readBytes())
            }
            assertArrayEquals(bytes, replacement.readBytes())
            assertArrayEquals(bytes.copyOf().also { it[it.lastIndex] = 0 }, changed.readBytes())
            if (named != null) {
                assertEquals(named, GifStore.loadNamed(storage, named.project.name))
                assertFalse(original.exists())
            }
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
            check(files.deleteRecursively())
        }
    }

    @Test fun verifiedRelinkRecoversTimelineFromARevokedLocatorAndKeepsNamedSource() {
        val activity = rule.activity
        val phase = InstrumentationRegistry.getArguments().getString("gzGifRelinkPhase", "full")
        require(phase in setOf("full", "seed", "resume"))
        val folder = if (phase == "full")
            Files.createTempDirectory(activity.cacheDir.toPath(), "gif-root-relink-").toFile()
        else File(activity.filesDir, "gif-relink-process-proof").also {
            if (phase == "seed") check(it.mkdir()) else check(it.isDirectory)
        }
        val marker = File(folder, "carry")
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val sourceRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(sourceRoot.isDirectory || sourceRoot.mkdirs())
        val media = if (phase == "full")
            Files.createTempDirectory(sourceRoot.toPath(), "gif-root-relink-sources-").toFile()
        else File(sourceRoot, "gif-relink-process-originals").also {
            if (phase == "seed") check(it.mkdir()) else check(it.isDirectory)
        }
        val original = File(media, "original.gif")
        val replacement = File(media, "replacement.gif")
        val secondReplacement = File(media, "replacement-again.gif")
        val finalReplacement = File(media, "replacement-final.gif")
        fun uri(file: File) = FileProvider.getUriForFile(activity, "${activity.packageName}.nativework", file)
        val originalUri = uri(original)
        val replacementUri = uri(replacement)
        val secondUri = uri(secondReplacement)
        val finalUri = uri(finalReplacement)
        var pickedUri = replacementUri
        val mounted = mutableStateOf(false)
        val epoch = mutableIntStateOf(0)
        val displayed = mutableStateOf(GifDocument())
        val name = "Remembered animation"
        var originalNamed: NamedProject<GifDocument>? = null
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.OpenDocument)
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
                if (phase != "seed" || !marker.isFile) {
                    Closeable { check(folder.deleteRecursively()) }.use {
                        check(media.deleteRecursively())
                    }
                }
            }
        }.use {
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
            if (phase != "resume") {
                original.outputStream().use { output ->
                    GifEncoder.write(output, GifDocument(
                        frames = colors.indices.map { "content://gz.example/relink/$it" }, delayMs = 350
                    )) { index ->
                        Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
                    }
                }
                val bytes = original.readBytes()
                replacement.writeBytes(bytes)
                secondReplacement.writeBytes(bytes)
                finalReplacement.writeBytes(bytes)
                val opened = VideoGifSource.document(activity, originalUri)
                val digest = GifVideoFingerprint(NamedProjectIdentity.version(bytes), bytes.size.toLong())
                val named = opened.copy(video = requireNotNull(opened.video).copy(fingerprint = digest))
                assertTrue(GifStore.save(storage, name, named))
                val stored = requireNotNull(GifStore.loadNamed(storage, name)).also { originalNamed = it }

                option("Open project…")
                waitText(name)
                tap(name)
                waitText("Frame 1 of 3")
                tap("Reverse")
                rule.waitUntil(30_000) { recovery.read(storage).draft?.capture?.document?.video?.reverse == true }

                assertTrue(original.delete())
                val beforeRelink = requireNotNull(recovery.read(storage).draft).capture
                option("Relink original media…")
                waitText("Original source relinked. Timing and edits are kept.")
                rule.waitUntil(24_000) { displayed.value.video?.uri == replacementUri.toString() }
                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.waitUntil(24_000) { displayed.value.video?.uri == originalUri.toString() }
                rule.runOnIdle { pickedUri = secondUri }
                option("Relink original media…")
                rule.waitUntil(24_000) { displayed.value.video?.uri == secondUri.toString() }
                assertTrue(secondReplacement.delete())
                rule.runOnIdle { pickedUri = finalUri }
                option("Relink original media…")
                val newUri = finalUri.toString()
                rule.waitUntil(24_000) { displayed.value.video?.uri == newUri }
                rule.onNodeWithContentDescription("Scrub GIF frames")
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                rule.waitUntil(30_000) {
                    recovery.read(storage).draft?.capture?.let {
                        it.document.video?.uri == newUri && it.session.videoPosition == 1
                    } == true
                }
                val rebound = requireNotNull(recovery.read(storage).draft)
                val recordedUndo = rebound.capture.session.history.undo
                assertEquals(beforeRelink.session.history.undo, recordedUndo.dropLast(2))
                assertEquals(beforeRelink.document, recordedUndo[recordedUndo.lastIndex - 1].document)
                assertEquals(secondUri.toString(), recordedUndo.last().document.video?.uri)
                assertEquals(stored.content, rebound.capture.session.identity?.savedDocument)
                assertEquals(stored, GifStore.loadNamed(storage, name))
                assertEquals(listOf(newUri), rebound.sources.keys.map { it.uri })
                assertEquals(setOf(originalUri.toString(), secondUri.toString()),
                    rebound.capture.session.identity?.videoRelinks?.single()?.replaced)

                if (phase == "seed") {
                    val version = requireNotNull(recovery.read(storage).version)
                    val receipt = listOf(Process.myPid().toString(), version, digest.sha256,
                        stored.project.id, stored.project.version)
                    marker.outputStream().use { file ->
                        file.write(receipt.joinToString("\n").toByteArray(Charsets.UTF_8))
                        file.fd.sync()
                    }
                    Log.i("GzGifRelinkProcess", "phase=seed pid=${Process.myPid()} version=$version sha=${digest.sha256}")
                    return
                }
                remount()
            }
            val newUri = finalUri.toString()
            val stored = requireNotNull(GifStore.loadNamed(storage, name))
            originalNamed?.let { assertEquals(it, stored) }
            val bytes = replacement.readBytes()
            val namedProof = requireNotNull(stored.content.video?.fingerprint)
            assertEquals(namedProof.sha256, NamedProjectIdentity.version(bytes))
            assertFalse(original.exists())
            assertFalse(secondReplacement.exists())
            assertArrayEquals(bytes, finalReplacement.readBytes())
            val seed = if (phase == "resume") {
                marker.readLines().also {
                    assertNotEquals(it[0].toInt(), Process.myPid())
                    assertEquals(it[1], recovery.read(storage).version)
                    assertEquals(it[2], namedProof.sha256)
                    assertEquals(it[3], stored.project.id)
                    assertEquals(it[4], stored.project.version)
                }
            } else null
            option("Recover GIF project…")
            waitText("Frame 2 of 3")
            rule.waitUntil(24_000) {
                rule.onAllNodesWithContentDescription("GIF preview, frame 2").fetchSemanticsNodes().isNotEmpty()
            }
            val preview = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
            assertEquals(Color.GREEN, preview.getPixel(preview.width / 2, preview.height / 2))

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle {
                assertEquals(false, displayed.value.video?.reverse)
                assertEquals(newUri, displayed.value.video?.uri)
            }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle {
                assertEquals(true, displayed.value.video?.reverse)
                assertEquals(newUri, displayed.value.video?.uri)
            }
            assertEquals(stored, GifStore.loadNamed(storage, name))
            assertArrayEquals(bytes, replacement.readBytes())
            assertArrayEquals(bytes, finalReplacement.readBytes())

            remount()
            val unchangedRecovery = recovery.read(storage)
            finalReplacement.writeBytes(bytes.copyOf().also { it[it.lastIndex] = 0 })
            // Cold recovery requests an original; explicitly offer the changed final locator.
            rule.runOnIdle { pickedUri = finalUri }
            option("Recover GIF project…")
            waitText("Could not verify the original file. The recovery copy is unchanged.")
            rule.runOnIdle { assertEquals(GifDocument(), displayed.value) }
            assertEquals(unchangedRecovery, recovery.read(storage))
            assertEquals(stored, GifStore.loadNamed(storage, name))
            if (seed != null) {
                Log.i("GzGifRelinkProcess", "phase=resume pid=${Process.myPid()} seedPid=${seed[0]} " +
                    "version=${seed[1]} sha=${namedProof.sha256} timelineUndoRedo=true changedReplacementRejected=true")
            }
        }
    }

    @Test fun heldAnimatedFrameSurvivesSplitReorderNamedReopenAndDecodedExport() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "gif-frame-hold-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val displayed = mutableStateOf(GifDocument())
        val sessionView = mutableStateOf(GifWorkspaceSession())
        var mediaFolder: File? = null
        var contentSet = false
        val holdNextPresentation = AtomicBoolean(false)
        val presentationWaiting = CompletableDeferred<Unit>()
        val releasePresentation = CompletableDeferred<Unit>()
        val gate: suspend (Int) -> Unit = { frame ->
            if (frame == 1 && holdNextPresentation.compareAndSet(true, false)) {
                presentationWaiting.complete(Unit)
                releasePresentation.await()
            }
        }
        fun gif(name: String, write: (java.io.OutputStream) -> Unit): Uri {
            val file = File(requireNotNull(mediaFolder), "$name.gif")
            file.outputStream().use(write)
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.nativework", file)
            val size = requireNotNull(resolver.openFileDescriptor(uri, "r")).use { it.statSize }
            check(size == file.length() && size > 0L)
            return uri
        }
        fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        fun open(name: String, frameCount: Int = 3) {
            option("Open project…")
            waitText(name)
            tap(name)
            waitText("Frame 1 of $frameCount")
        }
        fun scrub(index: Int, frameCount: Int = 3) {
            rule.onNodeWithContentDescription("Scrub GIF frames").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(index.toFloat())) }
            waitText("Frame ${index + 1} of $frameCount")
        }
        fun assertPreviewColor(color: Int) {
            val preview = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
            assertEquals(color, preview.getPixel(preview.width / 2, preview.height / 2))
        }
        fun verifiedPreviewColor(index: Int, color: Int) {
            rule.waitUntil(24_000) {
                rule.onAllNodesWithContentDescription("GIF preview, frame ${index + 1}").fetchSemanticsNodes().isNotEmpty()
            }
            assertPreviewColor(color)
        }
        fun waitHoldAction(label: String) = rule.waitUntil(24_000) {
            rule.onAllNodes(hasText(label, substring = false) and isEnabled()).fetchSemanticsNodes().size == 1
        }
        fun tapHoldAction(label: String) {
            waitHoldAction(label)
            rule.onNode(hasText(label, substring = false) and isEnabled()).performScrollTo()
                .assertIsDisplayed().performTouchInput { click() }
        }
        val sourceName = "Frame hold source"
        val otherName = "Different animation owner"
        val savedName = "Named frame holds"
        Closeable {
            Closeable {
                check(folder.deleteRecursively()) { "Could not remove the isolated GIF test state." }
            }.use {
                Closeable {
                    mediaFolder?.let { check(it.deleteRecursively()) { "Could not remove the owned GIF fixtures." } }
                }.use {
                    if (contentSet) {
                        releasePresentation.complete(Unit)
                        rule.runOnIdle { mounted.value = false }
                        rule.waitForIdle()
                    }
                }
            }
        }.use {
            val root = File(activity.filesDir, "collage-package-sources-v1")
            check(root.isDirectory || root.mkdirs())
            mediaFolder = Files.createTempDirectory(root.toPath(), "gif-frame-hold-fixtures-").toFile()
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            val input = gif("hold-source") { output ->
                GifEncoder.write(output, GifDocument(
                    frames = colors.indices.map { "content://gz.example/hold/$it" }, delayMs = 350
                )) { index ->
                    Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
                }
            }
            val originalBytes = bytes(input)
            val raw = VideoGifSource.document(activity, input)
            val clip = requireNotNull(raw.video)
            val source = raw.copy(video = clip.copy(fingerprint =
                GifVideoFingerprint(NamedProjectIdentity.version(originalBytes), originalBytes.size.toLong())))
            val other = source.copy(video = requireNotNull(source.video).copy(reverse = true))
            assertTrue(GifStore.save(storage, sourceName, source))
            assertTrue(GifStore.save(storage, otherName, other))
            val output = gif("hold-output") { it.write(byteArrayOf(17, 31, 47, 83)) }
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        require(contract is ActivityResultContracts.StartActivityForResult)
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/gif", intent.type)
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(output))
                    }
                }
            }
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val work = remember { mutableStateOf(GifDocument()) }
                    val session = remember { mutableStateOf(GifWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker,
                        LocalGifPausedFramePresentationGate provides gate) {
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

            contentSet = true

            open(sourceName)
            verifiedPreviewColor(0, Color.RED)
            val beforePresentation = rule.runOnIdle { sessionView.value }
            holdNextPresentation.set(true)
            scrub(1)
            rule.waitUntil(24_000) { presentationWaiting.isCompleted }
            rule.onNodeWithText("Hold frame +250 ms", substring = false).assertIsNotEnabled()
            rule.runOnIdle {
                val current = sessionView.value
                assertEquals(source, displayed.value)
                assertEquals(beforePresentation.contentRevision, current.contentRevision)
                assertEquals(beforePresentation.history, current.history)
            }
            releasePresentation.complete(Unit)
            verifiedPreviewColor(1, Color.GREEN)
            waitHoldAction("Hold frame +250 ms")
            val capturedClip = requireNotNull(displayed.value.video)
            assertNull(capturedClip.segments)
            assertEquals(350L, GifVideoMath.frameTimesMs(capturedClip)[1])
            lateinit var stale: () -> Boolean
            rule.onNodeWithText("Hold frame +250 ms").performSemanticsAction(SemanticsActions.OnClick) { stale = it }
            open(otherName)
            rule.waitUntil(24_000) { displayed.value == other }
            scrub(1)
            val otherClip = requireNotNull(displayed.value.video)
            assertNull(otherClip.segments)
            assertEquals(350L, GifVideoMath.frameTimesMs(otherClip)[1])
            waitHoldAction("Hold frame +250 ms")
            rule.runOnIdle { stale() }
            assertEquals(other, displayed.value)
            open(sourceName)
            scrub(1)
            tapHoldAction("Hold frame +250 ms")
            waitText("Clear frame hold")
            verifiedPreviewColor(1, Color.GREEN)
            val authored = displayed.value
            val authoredClip = requireNotNull(authored.video)
            assertNull(authoredClip.segments)
            assertEquals(listOf(GifVideoFrameHold(350, 25)), authoredClip.frameHolds?.items)
            val plainWire = GifStore.encode(authored)
            assertEquals(14, JSONObject(plainWire).getInt("version"))
            assertTrue(JSONObject(plainWire).getJSONObject("video").has("holds"))
            assertEquals(authored, GifStore.decode(plainWire))
            assertNull(GifStore.decode(JSONObject(plainWire).put("version", 13).toString()))
            val originalWire = GifStore.encode(source)
            assertEquals(11, JSONObject(originalWire).getInt("version"))
            val resetWire = GifStore.encode(requireNotNull(source.resetGifEdits()))
            assertEquals(resetWire, GifStore.encode(requireNotNull(authored.resetGifEdits())))

            fun awaitTrimCrossing(gesture: String) {
                try {
                    rule.waitUntil(24_000) {
                        displayed.value.video?.let { it.startMs == 0L && it.endMs < 350L && it.frameHolds == null } == true
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val observed = displayed.value.video
                    throw AssertionError(
                        "$gesture trim should pass the 350 ms hold. Observed start=${observed?.startMs}, " +
                            "end=${observed?.endMs}, holds=${observed?.frameHolds?.items}", timeout)
                }
            }
            val trim = rule.onNodeWithContentDescription("Trim start and end")
            trim.performScrollTo().assertIsDisplayed().performTouchInput {
                down(Offset(width * .96f, center.y))
                // RangeSlider captures the thumb on the slop-crossing move; later moves drag it.
                for (fraction in listOf(.84f, .70f, .56f, .42f, .28f, .14f)) {
                    moveTo(Offset(width * fraction, center.y), delayMillis = 75)
                }
            }
            awaitTrimCrossing("Held")
            rule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
            trim.performTouchInput { cancel() }
            assertEquals(authored, displayed.value)

            trim.performScrollTo().assertIsDisplayed().performTouchInput {
                swipe(Offset(width * .96f, center.y), Offset(width * .14f, center.y), 450)
            }
            awaitTrimCrossing("Released")
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(authored, displayed.value)
            scrub(1)
            tapHoldAction("Clear frame hold")
            assertEquals(source, displayed.value)
            assertEquals(originalWire, GifStore.encode(displayed.value))
            waitText("Frame 2 of 3")
            val retainedPlayhead = rule.onNodeWithContentDescription("Scrub GIF frames").fetchSemanticsNode()
            assertEquals(1f, retainedPlayhead.config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
            tapHoldAction("Hold frame +250 ms")
            assertEquals(authored, displayed.value)

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(source, displayed.value)
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            assertEquals(authored, displayed.value)
            fun verifySavedSequence(times: List<Long>, duration: Long, samples: List<Pair<Int, Int>>): ByteArray {
                val encoded = bytes(output)
                val decoded = GifSourceMetadata.read(encoded.inputStream(), output.toString())
                assertEquals(times, decoded.sourceTimesMs)
                assertEquals(duration, decoded.durationMs)
                assertEquals(clip.width to clip.height, decoded.width to decoded.height)
                val movie = requireNotNull(Movie.decodeStream(encoded.inputStream()))
                val pixels = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(pixels)
                    for ((time, color) in samples) {
                        pixels.eraseColor(Color.TRANSPARENT)
                        movie.setTime(time)
                        movie.draw(canvas, 0f, 0f)
                        assertEquals(color, pixels.getPixel(pixels.width / 2, pixels.height / 2))
                    }
                } finally { pixels.recycle() }
                return encoded
            }

            scrub(1)
            val duplicateFrame = hasText("Duplicate frame", substring = false) and isEnabled()
            rule.waitUntil(15_000) { rule.onAllNodes(duplicateFrame).fetchSemanticsNodes().size == 1 }
            rule.onNode(duplicateFrame).performScrollTo().performTouchInput { click(center) }
            waitText("Frame 3 of 4")
            verifiedPreviewColor(2, Color.GREEN)
            val duplicated = displayed.value
            val duplicatedClip = requireNotNull(duplicated.video)
            val duplicatedTrack = requireNotNull(duplicatedClip.segments)
            assertEquals(4, duplicatedTrack.items.size)
            val firstVisit = duplicatedTrack.items[1]
            val secondVisit = duplicatedTrack.items[2]
            assertNotEquals(firstVisit.id, secondVisit.id)
            assertEquals(firstVisit, secondVisit.copy(id = firstVisit.id))
            assertEquals(listOf(GifVideoFrameHold(350, 25)), firstVisit.frameHolds?.items)
            assertEquals(listOf(0L, 350L, 350L, 700L), GifVideoMath.frameTimesMs(duplicatedClip))
            assertEquals(listOf(350, 600, 600, 350), GifVideoMath.frameDelaysMs(duplicatedClip))
            assertEquals(authoredClip.uri, duplicatedClip.uri)
            assertEquals(authoredClip.fingerprint, duplicatedClip.fingerprint)
            val duplicatedName = "Duplicated held frame"
            assertTrue(GifStore.save(storage, duplicatedName, duplicated))
            assertEquals(duplicated, GifStore.loadNamed(storage, duplicatedName)?.content)
            option("Export GIF…")
            waitText("GIF saved")
            verifySavedSequence(listOf(0L, 350L, 950L, 1550L), 1900L,
                listOf(100 to Color.RED, 600 to Color.GREEN, 1200 to Color.GREEN, 1750 to Color.BLUE))
            val undo = hasContentDescription("Undo", substring = false) and isEnabled()
            rule.waitUntil(15_000) { rule.onAllNodes(undo).fetchSemanticsNodes().size == 1 }
            rule.onNode(undo).performClick()
            rule.waitUntil(15_000) { displayed.value == authored }

            scrub(1)
            tap("Split at playhead")
            val split = requireNotNull(displayed.value.video?.segments)
            assertNull(displayed.value.video?.frameHolds)
            assertEquals(2, split.items.map { it.id }.toSet().size)
            assertNull(split.items.first().frameHolds)
            assertEquals(listOf(GifVideoFrameHold(350, 25)), split.items.last().frameHolds?.items)

            tap("Earlier")
            waitText("Frame 1 of 3")
            verifiedPreviewColor(0, Color.GREEN)
            val edited = displayed.value
            val editedClip = requireNotNull(edited.video)
            assertEquals(listOf(split.items.last().id, split.items.first().id), editedClip.segments?.items?.map { it.id })
            assertEquals(listOf(350L, 700L, 0L), GifVideoMath.frameTimesMs(editedClip))
            assertEquals(listOf(600, 350, 350), GifVideoMath.frameDelaysMs(editedClip))

            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performClick()
            rule.waitUntil(24_000) { GifStore.loadNamed(storage, savedName)?.content == edited }
            val wire = GifStore.encode(edited)
            assertEquals(14, JSONObject(wire).getInt("version"))
            val mixed = JSONObject(wire)
            mixed.getJSONObject("video").put("holds", JSONObject(plainWire).getJSONObject("video").getJSONArray("holds"))
            assertNull(GifStore.decode(mixed.toString()))
            assertEquals(resetWire, GifStore.encode(requireNotNull(edited.resetGifEdits())))
            assertEquals(wire, GifStore.encode(requireNotNull(GifStore.decode(wire))))
            assertNull(GifStore.decode(JSONObject(wire).put("version", 13).toString()))
            val legacy = edited.copy(video = editedClip.copy(segments =
                requireNotNull(editedClip.segments).withFrameHold(split.items.last().id, 350, null)))
            val legacyWire = GifStore.encode(legacy)
            assertEquals(12, JSONObject(legacyWire).getInt("version"))
            assertEquals(legacyWire, GifStore.encode(requireNotNull(GifStore.decode(legacyWire))))
            assertNull(GifStore.decode(JSONObject(legacyWire).put("version", 14).toString()))

            rule.runOnIdle {
                displayed.value = GifDocument()
                epoch.intValue++
            }
            open(savedName)
            assertEquals(edited, displayed.value)
            waitText("Clear frame hold")
            verifiedPreviewColor(0, Color.GREEN)
            option("Export GIF…")
            waitText("GIF saved")
            val encoded = verifySavedSequence(listOf(0L, 600L, 950L), 1_300L,
                listOf(500 to Color.GREEN, 800 to Color.BLUE, 1200 to Color.RED))

            val segmentWithHold = requireNotNull(editedClip.segments).items.first()
            val redSegment = requireNotNull(editedClip.segments).items.last()
            tap("Duplicate segment")
            rule.waitUntil(15_000) { displayed.value.video?.segments?.items?.size == 3 }
            val repeated = displayed.value
            val repeatTrack = requireNotNull(repeated.video?.segments)
            val duplicate = repeatTrack.items[1]
            assertEquals(segmentWithHold, repeatTrack.items[0])
            assertNotEquals(segmentWithHold.id, duplicate.id)
            assertEquals(segmentWithHold, duplicate.copy(id = segmentWithHold.id))
            assertEquals(redSegment, repeatTrack.items.last())

            val trimStart = "Start segment here"
            val trimEnd = "End segment before here"
            fun readyTrim(label: String): SemanticsNodeInteraction {
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasText(label, substring = false) and isEnabled())
                        .fetchSemanticsNodes().size == 1
                }
                return rule.onNodeWithText(label, substring = false).performScrollTo().assertIsEnabled()
            }
            scrub(3, frameCount = 5)
            verifiedPreviewColor(3, Color.BLUE)
            val staleStart = requireNotNull(readyTrim(trimStart).fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action)
            val beforeTrim = rule.runOnIdle { sessionView.value }
            val owner = requireNotNull(beforeTrim.identity).ownerId
            fun tapOwnedTrim(label: String) {
                val chip = hasText(label, substring = false)
                val row = hasAnyDescendant(chip) and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
                // A chip's ScrollTo stops at the horizontal row. Move the row into the vertical dock first.
                rule.onNode(row).performScrollTo()
                val control = readyTrim(label).assertIsDisplayed()
                rule.onNodeWithContentDescription("GIF preview, frame 4", substring = false).assertIsDisplayed()
                assertPreviewColor(Color.BLUE)
                rule.runOnIdle {
                    assertEquals(owner, sessionView.value.identity?.ownerId)
                    assertEquals(repeated, displayed.value)
                    val selectedClip = requireNotNull(displayed.value.video)
                    assertEquals(input.toString(), selectedClip.uri)
                    assertEquals(requireNotNull(source.video).fingerprint, selectedClip.fingerprint)
                    assertEquals(duplicate.id, selectedClip.schedule.segments?.get(3))
                    assertEquals(700L, GifVideoMath.frameTimesMs(selectedClip)[3])
                }
                val node = control.fetchSemanticsNode()
                val bounds = node.boundsInRoot
                assertTrue("$label must be fully inside the visible dock: $bounds / ${node.size}",
                    bounds.width >= node.size.width - 1f && bounds.height >= node.size.height - 1f)
                control.performTouchInput { click(center) }
            }
            fun assertOldTrimIgnored() {
                rule.runOnIdle {
                    staleStart()
                    assertEquals(repeated, displayed.value)
                    assertEquals(owner, sessionView.value.identity?.ownerId)
                    assertEquals(beforeTrim.contentRevision, sessionView.value.contentRevision)
                    assertEquals(beforeTrim.history, sessionView.value.history)
                }
            }
            scrub(1, frameCount = 5)
            readyTrim(trimStart)
            assertOldTrimIgnored()

            scrub(3, frameCount = 5)
            readyTrim(trimStart)
            assertOldTrimIgnored()
            tapOwnedTrim(trimStart)
            rule.waitUntil(15_000) { displayed.value.video?.segments?.items?.get(1)?.startMs == 700L }
            val startTrimmed = displayed.value
            rule.runOnIdle {
                assertEquals(owner, sessionView.value.identity?.ownerId)
                assertEquals(beforeTrim.contentRevision + 1, sessionView.value.contentRevision)
                assertEquals(repeated, sessionView.value.history.undo.last().document)
            }
            val startClip = requireNotNull(startTrimmed.video)
            assertEquals(listOf(segmentWithHold, duplicate.copy(startMs = 700, frameHolds = null), redSegment),
                startClip.segments?.items)
            assertEquals(listOf(350L, 700L, 700L, 0L), GifVideoMath.frameTimesMs(startClip))
            assertEquals(listOf(600, 350, 350, 350), GifVideoMath.frameDelaysMs(startClip))
            waitText("Frame 3 of 4")
            verifiedPreviewColor(2, Color.BLUE)
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.waitUntil(15_000) { displayed.value == repeated }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.waitUntil(15_000) { displayed.value == startTrimmed }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.waitUntil(15_000) { displayed.value == repeated }

            scrub(3, frameCount = 5)
            tapOwnedTrim(trimEnd)
            rule.waitUntil(15_000) { displayed.value.video?.segments?.items?.get(1)?.endMs == 700L }
            val endTrimmed = displayed.value
            val endClip = requireNotNull(endTrimmed.video)
            assertEquals(listOf(segmentWithHold, duplicate.copy(endMs = 700), redSegment), endClip.segments?.items)
            assertEquals(listOf(350L, 700L, 350L, 0L), GifVideoMath.frameTimesMs(endClip))
            assertEquals(listOf(600, 350, 600, 350), GifVideoMath.frameDelaysMs(endClip))
            waitText("Frame 3 of 4")
            verifiedPreviewColor(2, Color.GREEN)
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.waitUntil(15_000) { displayed.value == repeated }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.waitUntil(15_000) { displayed.value == endTrimmed }

            val trimmedName = "Trimmed duplicate segment"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(trimmedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performClick()
            rule.waitUntil(15_000) { GifStore.loadNamed(storage, trimmedName)?.content == endTrimmed }
            val trimmedWire = GifStore.encode(endTrimmed)
            assertEquals(14, JSONObject(trimmedWire).getInt("version"))
            assertEquals(trimmedWire, GifStore.encode(requireNotNull(GifStore.decode(trimmedWire))))
            rule.runOnIdle {
                displayed.value = GifDocument()
                epoch.intValue++
            }
            open(trimmedName, frameCount = 4)
            assertEquals(endTrimmed, displayed.value)
            option("Export GIF…")
            waitText("GIF saved")
            val trimmedOutput = verifySavedSequence(listOf(0L, 600L, 950L, 1550L), 1_900L,
                listOf(500 to Color.GREEN, 800 to Color.BLUE, 1400 to Color.GREEN, 1800 to Color.RED))
            assertFalse(encoded.contentEquals(trimmedOutput))

            assertEquals(source, GifStore.loadNamed(storage, sourceName)?.content)
            assertEquals(edited, GifStore.loadNamed(storage, savedName)?.content)
            assertArrayEquals(originalBytes, bytes(input))
        }
    }

    @Test fun sharedStablePaletteStagesOneColorTableAndSurvivesNamedReopen() {
        val activity = rule.activity
        val root = File(activity.filesDir, "collage-package-sources-v1")
        check(root.isDirectory || root.mkdirs())
        val media = Files.createTempDirectory(root.toPath(), "gif-shared-color-").toFile()
        Closeable { check(media.deleteRecursively()) }.use {
            val workDirectory = Files.createTempDirectory(activity.cacheDir.toPath(), "gif-shared-project-").toFile()
            Closeable { check(workDirectory.deleteRecursively()) }.use {
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir() = workDirectory
                    override fun getCacheDir() = workDirectory
                }
                val resolver = activity.contentResolver
                fun create(name: String, bytes: ByteArray): Uri {
                    val file = File(media, name)
                    check(file.createNewFile())
                    val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    return uri
                }
                fun read(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
                // Hand-authored 8 × 4 GIF89a. Red and green occupy different positions,
                // opaque black uses its own index, and both frames restore the background.
                val original = Base64.decode(
                    "R0lGODlhCAAEAPEAAAAAAP8AAAD/AAAAACH/C05FVFNDQVBFMi4wAwECAAAh+QQJCwAAACwAAAAACAAEAAACGQRBEARBEARDEBxBEARDEARBEARBEARBEAUAIfkECRcAAAAsAAAAAAgABAAAAhkEQRAEQRAEQRAcQREEQRAEQREEQRAEQRAFADs=", Base64.DEFAULT)
                val input = create("original.gif", original)
                val sentinel = byteArrayOf(17, 31, 47, 83)
                val destinations = listOf(create("staged.gif", sentinel), create("reopened.gif", sentinel))
                val decodedSource = VideoGifSource.document(activity, input)
                val sourceClip = requireNotNull(decodedSource.video)
                val source = decodedSource.copy(video = sourceClip.copy(fingerprint =
                    GifVideoFingerprint(NamedProjectIdentity.version(original), original.size.toLong())))
                val sourceName = "Palette source"
                val savedName = "Shared color table"
                assertTrue(GifStore.save(storage, sourceName, source))

                val local = source.copy(encodingPalette = GifEncodingPalette(GifPaletteStyle.STABLE_RGB))
                val localWire = GifStore.encode(local)
                val localJson = JSONObject(localWire)
                assertEquals(11, localJson.getInt("version"))
                assertEquals(setOf("style", "orderedDither"), localJson.getJSONObject("encodingPalette").keys()
                    .asSequence().toSet())
                assertEquals(localWire, GifStore.encode(requireNotNull(GifStore.decode(localWire))))
                val localBytes = ByteArrayOutputStream().also { VideoGifSource.write(storage, local, it) }.toByteArray()
                verifyTinyColorTableGif(localBytes, shared = false)

                var deliveries = 0
                val picker = object : ActivityResultRegistryOwner {
                    override val activityResultRegistry = object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                            input: I, options: ActivityOptionsCompat?) {
                            require(contract is ActivityResultContracts.StartActivityForResult)
                            val intent = input as Intent
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                            assertEquals("image/gif", intent.type)
                            val destination = destinations[deliveries++]
                            assertArrayEquals(sentinel, read(destination))
                            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(destination))
                        }
                    }
                }
                val mounted = mutableStateOf(true)
                val epoch = mutableIntStateOf(0)
                val displayed = mutableStateOf(GifDocument())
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
                Closeable {
                    rule.runOnIdle { mounted.value = false }
                    rule.waitForIdle()
                }.use {
                    fun open(name: String, expected: GifDocument) {
                        option("Open project…")
                        waitText(name)
                        tap(name)
                        rule.waitUntil(24_000) { displayed.value == expected }
                    }
                    open(sourceName, source)
                    tap("Output colors")
                    tap("Stable colors")
                    rule.waitUntil(24_000) { displayed.value == local }
                    tap("Shared · 256 entries")
                    val shared = local.copy(encodingPalette = local.encodingPalette.copy(sharedTable = true))
                    rule.waitUntil(24_000) { displayed.value == shared }
                    rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                    rule.waitUntil(24_000) { displayed.value == local }
                    assertEquals(localWire, GifStore.encode(displayed.value))
                    rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
                    rule.waitUntil(24_000) { displayed.value == shared }

                    val wire = GifStore.encode(shared)
                    assertEquals(15, JSONObject(wire).getInt("version"))
                    assertEquals(shared, GifStore.decode(wire))
                    assertNull(GifStore.decode(JSONObject(wire).put("version", 11).toString()))
                    assertNull(GifStore.decode(JSONObject(wire).apply {
                        getJSONObject("encodingPalette").put("sharedTable", false)
                    }.toString()))
                    assertNull(GifStore.decode(JSONObject(localWire).put("version", 15).toString()))

                    tap("Preview encoded GIF")
                    rule.waitUntil(24_000) {
                        rule.onAllNodesWithTag("staged-gif-encoded-preview").fetchSemanticsNodes().isNotEmpty()
                    }
                    rule.onNodeWithTag("staged-gif-encoded-preview").assertIsDisplayed()
                    assertEquals(0, rule.runOnIdle { deliveries })
                    val stageDirectory = File(workDirectory, "gz-gif-export")
                    val staged = requireNotNull(stageDirectory.listFiles()?.singleOrNull { it.extension == "gif" })
                        .readBytes()
                    verifyTinyColorTableGif(staged, shared = true)
                    // Two 256-entry local tables become one, and the old 2-entry global table is gone.
                    assertEquals((2 * 256 - (256 - 2)) * 3, localBytes.size - staged.size)
                    tap("Save this GIF")
                    waitText("GIF saved")
                    assertEquals(1, rule.runOnIdle { deliveries })
                    assertArrayEquals(staged, read(destinations[0]))

                    option("Save project as…")
                    rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
                    rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsDisplayed().assertIsEnabled().performClick()
                    rule.waitUntil(24_000) { GifStore.loadNamed(storage, savedName)?.content == shared }
                    rule.runOnIdle {
                        displayed.value = GifDocument()
                        epoch.intValue++
                    }
                    open(savedName, shared)
                    option("Export GIF…")
                    waitText("GIF saved")
                    assertEquals(2, rule.runOnIdle { deliveries })
                    assertArrayEquals(staged, read(destinations[1]))
                    assertEquals(source, GifStore.loadNamed(storage, sourceName)?.content)
                    assertArrayEquals(original, read(input))
                }
            }
        }
    }

    private fun verifyTinyColorTableGif(bytes: ByteArray, shared: Boolean) {
        DataInputStream(bytes.inputStream()).use { input ->
            fun readByte(expected: Int) = assertEquals(expected, input.readUnsignedByte())
            fun readWord(expected: Int) {
                readByte(expected and 255)
                readByte(expected ushr 8)
            }
            fun readText(text: String) {
                val expected = text.toByteArray(Charsets.US_ASCII)
                val actual = ByteArray(expected.size)
                input.readFully(actual)
                assertArrayEquals(expected, actual)
            }
            fun readTable(entries: Int) {
                val colors = List(entries) {
                    Color.rgb(input.readUnsignedByte(), input.readUnsignedByte(), input.readUnsignedByte())
                }
                assertEquals(Color.BLACK, colors[0])
                if (entries == 256) {
                    assertEquals(Color.BLACK, colors[1])
                    assertEquals(Color.GREEN, colors[31])
                    assertEquals(Color.RED, colors[181])
                }
            }
            readText("GIF89a")
            readWord(8); readWord(4)
            readByte(if (shared) 0xf7 else 0xf0)
            readByte(0); readByte(0)
            readTable(if (shared) 256 else 2)
            readByte(0x21); readByte(0xff); readByte(11)
            readText("NETSCAPE2.0")
            readByte(3); readByte(1); readWord(2); readByte(0)
            for (delay in listOf(11, 23)) {
                readByte(0x21); readByte(0xf9); readByte(4); readByte(0x09)
                readWord(delay); readByte(0); readByte(0)
                readByte(0x2c); readWord(0); readWord(0)
                readWord(8); readWord(4); readByte(if (shared) 0 else 0x87)
                if (!shared) readTable(256)
                readByte(8)
                var size = input.readUnsignedByte()
                assertTrue(size > 0)
                while (size != 0) {
                    assertEquals(size, input.skipBytes(size))
                    size = input.readUnsignedByte()
                }
            }
            readByte(0x3b)
            assertEquals(-1, input.read())
        }

        val movie = requireNotNull(Movie.decodeStream(bytes.inputStream()))
        assertEquals(340, movie.duration())
        val frame = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(frame)
            for ((time, left, right) in listOf(Triple(40, Color.RED, Color.TRANSPARENT),
                    Triple(200, Color.TRANSPARENT, Color.GREEN))) {
                frame.eraseColor(Color.TRANSPARENT)
                movie.setTime(time)
                movie.draw(canvas, 0f, 0f)
                assertEquals(left, frame.getPixel(1, 1))
                assertEquals(right, frame.getPixel(6, 1))
                assertEquals(Color.BLACK, frame.getPixel(4, 1))
            }
        } finally {
            frame.recycle()
        }
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        tap(label)
    }

    private fun tap(label: String) {
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun waitText(label: String) = rule.waitUntil(24_000) {
        rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
}

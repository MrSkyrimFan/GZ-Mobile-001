package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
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
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifPreviewPreparation
import com.greenezone.gzphotoeditor.ui.LocalGifPreviewPreparation
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.io.DataInputStream
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.core.content.FileProvider
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.ui.PendingGifRecipe

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import android.view.KeyEvent
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.VideoGifTab

/** Ordinary cold mounts and an opt-in external stop of settled imported GIF work. */
@RunWith(AndroidJUnit4::class)
class GifPendingClipTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var state: File
    private lateinit var media: File
    private lateinit var storage: Context
    private lateinit var picker: Picker
    private val mounted = mutableStateOf(false)
    private val generation = mutableIntStateOf(0)
    @Volatile private var current = GifDocument()
    @Volatile private var retained = GifWorkspaceSession()
    private var phase = "setup"
    private val journal get() = PendingExportJournal(state)
    private val name = "Pending clip baseline"
    private val sentinel = byteArrayOf(17, 31, 47, 83)

    @Test fun pendingClipKeepsNewerNativeWorkAcrossColdMounts() {
        val arguments = InstrumentationRegistry.getArguments()
        val processPhase = when (val argument = arguments.getString(PHASE_ARGUMENT)) {
            null -> {
                check(!arguments.containsKey(PHASE_ARGUMENT)) { "The imported GIF phase requires a string argument" }
                null
            }
            "seed" -> ProcessPhase.SEED
            "reopen" -> ProcessPhase.REOPEN
            else -> error("Unknown imported GIF process phase: " + argument)
        }
        if (processPhase != null) check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val replay = if (processPhase == ProcessPhase.REOPEN) admitReopen() else null
        if (replay == null) {
            if (processPhase == ProcessPhase.SEED) for (receipt in phaseReceipts) requireNoReceipt(receipt)
            state = Files.createTempDirectory(target.cacheDir.toPath(), "g2c-").toFile()
            val sourceRoot = File(target.filesDir, "collage-package-sources-v1")
            check(sourceRoot.isDirectory || sourceRoot.mkdirs())
            media = Files.createTempDirectory(sourceRoot.toPath(), "g2c-").toFile()
        }
        val activity = rule.activity
        storage = object : ContextWrapper(activity) {
            override fun getFilesDir(): File = state
            override fun getCacheDir(): File = File(state, "cache")
            override fun getApplicationContext(): Context = target.applicationContext
        }
        if (replay == null) check(storage.cacheDir.mkdirs())
        else requireOwnedDirectory(state, "cache")
        picker = Picker()
        val phaseMount = processPhase?.let { PhaseMount() }
        var contentSet = false
        var failure: Throwable? = null
        var reopenProof: JSONObject? = null
        try {
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            val source = File(media, "source.gif")
            if (replay == null) {
                val holds = listOf(230, 470, 310)
                val frames = colors.indices.map { index ->
                    GifPhotoFrame(UUID.randomUUID().toString(), "content://gz.example/clip/" + index, holds[index])
                }
                source.outputStream().use { output ->
                    GifEncoder.write(output, GifDocument(frames = frames.map { it.uri }, size = GifSize.SMALL,
                        forever = false, repeatCount = 2, photoTrack = GifPhotoTrack(frames))) { index ->
                        Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[index]) }
                    }
                }
            }
            val original = source.readBytes()
            assertAnimation(original, colors, listOf(23, 47, 31))
            val created = if (replay == null) {
                val raw = VideoGifSource.document(storage, uri(source))
                val clip = requireNotNull(raw.video)
                assertTrue(clip.isGif)
                assertEquals(listOf(0L, 230L, 700L), clip.sourceTimesMs)
                raw.copy(size = GifSize.SMALL, forever = false, repeatCount = 2,
                    video = clip.copy(fingerprint = GifVideoFingerprint(
                        NamedProjectIdentity.version(original), original.size.toLong()))).also {
                    assertTrue(GifStore.save(storage, name, it))
                }
            } else null
            val named = requireNotNull(GifStore.loadNamed(storage, name))
            assertEquals(name, named.project.name)
            val initial = created ?: named.content.also { saved ->
                val clip = requireNotNull(saved.video)
                assertTrue(clip.isGif)
                assertEquals(uri(source).toString(), clip.uri)
                assertEquals(listOf(0L, 230L, 700L), clip.sourceTimesMs)
                assertEquals(GifVideoFingerprint(sha(original), original.size.toLong()), clip.fingerprint)
                assertEquals(GifSize.SMALL, saved.size)
                assertFalse(saved.forever)
                assertEquals(2, saved.repeatCount)
            }
            val namedBytes = projectBytes()
            val frozenOutput = File(media, "frozen.gif").apply { if (replay == null) writeBytes(sentinel) }
            val nativeOutput = File(media, "native.gif").apply { if (replay == null) writeBytes(sentinel) }
            fun custody() {
                assertArrayEquals(original, source.readBytes())
                assertEquals(named, GifStore.loadNamed(storage, name))
                assertArrayEquals(namedBytes, projectBytes())
            }
            val content: @Composable () -> Unit = {
                if (mounted.value) key(generation.intValue) {
                    val mountedGeneration = generation.intValue
                    var document by remember { mutableStateOf(GifDocument()) }
                    var session by remember { mutableStateOf(GifWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            GifMakerScreenContent(document, { document = it; current = it }, {}, {},
                                session, { session = it; retained = it })
                        }
                    }
                    if (phaseMount != null) SideEffect { phaseMount.observeFrame(mountedGeneration) }
                }
            }
            if (phaseMount == null) rule.setContent(content)
            else phaseMount.install(activity, content)
            contentSet = true

            val frozen = initial.copy(video = requireNotNull(initial.video).copy(reverse = true))
            val settled = if (replay != null) {
                phase = "reopen the admitted raw root and frozen export before mounting"
                val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
                val before = GifRootRecoveryStore.read(storage)
                val requestBytes = readAuthority(state, JOURNAL_PATH)
                val encoded = readAuthority(state, stagePath(pending.stageKey))
                assertAcknowledged(before, pending, named.project, initial, frozen, requestBytes, encoded)
                check(PendingGifRecipe.decode(pending.recipe)?.document == frozen)
                check(before.version == replay.record.getJSONObject("raw").getJSONObject("state").getString(ROOT_PATH))
                check(replay.record.getString("sourceUri") == uri(source).toString())
                check(replay.record.getJSONObject("active").toString() == activeReceipt(before).toString())
                check(replay.record.getJSONObject("named").toString() == namedReceipt(named.project).toString())
                check(replay.record.getJSONObject("frozen").toString() == frozenReceipt(pending).toString())
                verifyRawReceipt(replay.record)
                RetainedClip(before, pending, requestBytes, encoded)
            } else {
                mount(phaseMount != null)
                phase = "open named imported GIF and stage frozen export"
                option("Open project…", phaseMount)
                action(name)
                await("the exact named animation opens") {
                    current == initial && retained.identity?.project == named.project
                }
                preview(0, Color.RED)
                action("Reverse")
                await("the reversed recipe is current") { current == frozen }
                preview(0, Color.BLUE)
                action("Output colors")
                action("Preview encoded GIF")
                await("the actual encoded preview is staged", 45_000L) {
                    rule.onAllNodesWithTag("staged-gif-encoded-preview").fetchSemanticsNodes().size == 1
                }
                val prepared = requireNotNull(journal.read(ExportWorkspace.GIF))
                assertEquals(frozen, requireNotNull(PendingGifRecipe.decode(prepared.recipe)).document)
                val encoded = stage(prepared).readBytes()
                assertAnimation(encoded, listOf(Color.BLUE, Color.GREEN, Color.RED), listOf(31, 47, 23))
                rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
                await("the real destination chooser opens") { picker.count == 1 }
                rule.runOnIdle { picker.deliver(uri(source)) }
                await("source destination refusal retains the stage", 45_000L) {
                    journal.read(ExportWorkspace.GIF)?.phase == PendingExportPhase.RETRY &&
                        rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().size == 1
                }
                val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
                assertEquals(prepared.id, pending.id)
                assertEquals(prepared.recipe, pending.recipe)
                assertArrayEquals(encoded, stage(pending).readBytes())
                val requestBytes = File(state, "pending-exports/GIF.json").readBytes()
                dismissReview(phaseMount)
                custody()

                phase = "acknowledge newer native work with Undo and Redo"
                action("Timeline")
                action("Reverse")
                await("the newer native direction is current") { current == initial }
                action("Reverse")
                await("the temporary redo recipe is current") { current == frozen }
                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                await("Undo restores the newer native recipe") { current == initial }
                rule.onNodeWithContentDescription("Scrub GIF frames").performScrollTo()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                preview(1, Color.GREEN)
                action("Playback")
                val before = awaitRoot(initial, 1)
                assertAcknowledged(before, pending, named.project, initial, frozen, requestBytes, encoded)
                if (processPhase == ProcessPhase.SEED) {
                    phase = "park the live seed with both acknowledged authorities"
                    actionReady("Play")
                    check(pending.destination == uri(source).toString() && pending.uncertainDestinations.isEmpty())
                    check(phaseMain(SystemClock.elapsedRealtime() + MAIN_CALL_MS) {
                        !checkNotNull(phaseMount).preparation.isRunning(state)
                    })
                    parkSeed(seedReceipt(before, pending, named.project, original, namedBytes, requestBytes, encoded, uri(source)))
                }
                RetainedClip(before, pending, requestBytes, encoded)
            }
            val (before, pending, requestBytes, encoded) = settled
            val capture = requireNotNull(before.draft).capture

            phase = "cold mount restores newer full native capture"
            if (replay == null) unmount()
            mount(phaseMount != null)
            awaitRestored("the entire acknowledged native session is restored", capture, phaseMount)
            dismissReview(phaseMount)
            preview(1, Color.GREEN)
            if (replay != null) {
                actionReady("Play")
                assertNoDelivery()
            }
            assertEquals(before, GifRootRecoveryStore.read(storage))
            actionReady("Ping-pong")
            assertFalse(requireNotNull(current.video).pingPong)
            rule.onNode(hasText("Ping-pong", substring = false) and hasClickAction())
                .assertIsEnabled()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            phase = "edit the restored Playback control without reselection"
            action("Ping-pong")
            val edited = initial.copy(video = requireNotNull(initial.video).copy(pingPong = true))
            await("the fresh native edit is live") { current == edited }
            preview(0, Color.RED)
            val afterOne = awaitRoot(edited, 0)
            val one = requireNotNull(afterOne.draft).capture
            assertEquals(capture.revision + 1, one.revision)
            assertEquals(capture.session.identity, one.session.identity)
            assertEquals(capture.session.history.undo.size + 1, one.session.history.undo.size)
            assertEquals(initial, one.session.history.undo.last().document)
            assertTrue(one.session.history.redo.isEmpty())
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            await("the fresh edit is undoable") { current == initial }
            awaitRoot(initial, 0)
            if (replay != null) preview(0, Color.RED)
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            await("the fresh edit is redoable") { current == edited }
            preview(0, Color.RED)
            val finalRoot = awaitRoot(edited, 0)
            val finalCapture = requireNotNull(finalRoot.draft).capture
            assertEquals(one.session.history, finalCapture.session.history)
            assertEquals(one.session.identity, finalCapture.session.identity)
            assertArrayEquals(requestBytes, File(state, "pending-exports/GIF.json").readBytes())
            assertArrayEquals(encoded, stage(pending).readBytes())
            custody()

            phase = "second cold mount restores the post-edit native state"
            if (replay != null) assertNoDelivery()
            unmount()
            mount(phaseMount != null)
            awaitRestored("full post-edit native state is restored", finalCapture, phaseMount)
            dismissReview(phaseMount)
            preview(0, Color.RED)
            rule.onNode(hasText("Ping-pong", substring = false) and hasClickAction()).assertIsSelected()
            assertEquals(finalRoot, GifRootRecoveryStore.read(storage))

            phase = "deliver the older frozen GIF independently"
            if (replay != null) assertNoDelivery()
            option("Export GIF…")
            await("retained export review opens") {
                rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().size == 1
            }
            rule.onNodeWithText("Retry export", substring = false).assertIsEnabled().performClick()
            await("the retained request chooses a new destination", 45_000L) { picker.count == 1 }
            val retry = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertNotEquals(pending.id, retry.id)
            assertEquals(pending.stageKey, retry.stageKey)
            assertEquals(pending.recipe, retry.recipe)
            assertEquals(pending.nativeOwnerId, retry.nativeOwnerId)
            assertArrayEquals(encoded, stage(retry).readBytes())
            assertArrayEquals(sentinel, frozenOutput.readBytes())
            rule.runOnIdle { picker.deliver(uri(frozenOutput)) }
            await("the actual frozen output completes", 45_000L) {
                journal.read(ExportWorkspace.GIF) == null && !stage(pending).exists()
            }
            val deliveredFrozen = if (replay == null) frozenOutput.readBytes() else readAuthority(media, "frozen.gif")
            assertTrue(deliveredFrozen.startsWithGif())
            assertArrayEquals(encoded, deliveredFrozen)
            assertAnimation(deliveredFrozen, listOf(Color.BLUE, Color.GREEN, Color.RED), listOf(31, 47, 23))
            assertEquals(edited, current)
            assertEquals(finalRoot, GifRootRecoveryStore.read(storage))
            assertFalse(stage(pending).exists())

            phase = "deliver the distinct current native GIF"
            option("Export GIF…")
            await("the current recipe chooses a destination", 45_000L) { picker.count == 2 }
            val native = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(edited, requireNotNull(PendingGifRecipe.decode(native.recipe)).document)
            val nativeStage = stage(native).readBytes()
            assertArrayEquals(sentinel, nativeOutput.readBytes())
            rule.runOnIdle { picker.deliver(uri(nativeOutput)) }
            await("the actual current native output completes", 45_000L) {
                journal.read(ExportWorkspace.GIF) == null
            }
            val deliveredNative = if (replay == null) nativeOutput.readBytes() else readAuthority(media, "native.gif")
            assertTrue(deliveredNative.startsWithGif())
            assertArrayEquals(nativeStage, deliveredNative)
            assertAnimation(deliveredNative, listOf(Color.RED, Color.GREEN, Color.BLUE, Color.GREEN),
                listOf(23, 47, 31, 47))
            assertFalse(deliveredFrozen.contentEquals(deliveredNative))
            if (replay == null) assertArrayEquals(deliveredFrozen, frozenOutput.readBytes())
            assertEquals(edited, current)
            assertEquals(finalRoot, GifRootRecoveryStore.read(storage))
            custody()
            assertEquals(2, picker.count)
            assertEquals(2, picker.deliveries)
            if (replay != null) {
                reopenProof = JSONObject()
                    .put("protocolVersion", 1).put("seedSha256", sha(replay.bytes))
                    .put("seedPid", integer(replay.record, "seedPid")).put("pid", Process.myPid())
                    .put("uid", Process.myUid()).put("userSerial", userSerial())
                    .put("frozenSha256", sha(deliveredFrozen)).put("nativeSha256", sha(deliveredNative))
            }
        } catch (caught: Throwable) {
            failure = caught
            if (phaseMount == null) {
                caught.addSuppressed(AssertionError("phase=" + phase + " pid=" + Process.myPid() +
                    " owner=" + retained.identity?.ownerId + " revision=" + retained.contentRevision +
                    " root=" + runCatching { GifRootRecoveryStore.read(storage) }.getOrNull() +
                    " pending=" + runCatching { journal.read(ExportWorkspace.GIF) }.getOrNull() +
                    " pickers=" + picker.count + "/" + picker.deliveries +
                    " files=" + state.walkTopDown().filter { it.isFile }.map { it.relativeTo(state).path }.toList()))
            } else {
                caught.addSuppressed(AssertionError("processPhase=" + processPhase + " phase=" + phase +
                    " pid=" + Process.myPid() + " owner=" + retained.identity?.ownerId +
                    " revision=" + retained.contentRevision + " pickers=" + picker.count + "/" + picker.deliveries))
            }
            throw caught
        } finally {
            try {
                if (phaseMount == null) {
                    if (contentSet) unmount()
                    check(state.deleteRecursively())
                    check(media.deleteRecursively())
                } else {
                    phaseMount.drain()
                    // The coordinator can collect both owned directories after instrumentation exits.
                    if (failure == null && replay != null) {
                        val proof = checkNotNull(reopenProof)
                        check(proof.get("frozenSha256") == sha(readAuthority(media, "frozen.gif")))
                        check(proof.get("nativeSha256") == sha(readAuthority(media, "native.gif")))
                        val raw = replay.record.getJSONObject("raw")
                        check(raw.getJSONObject("media").get("source.gif") == sha(readAuthority(media, "source.gif")))
                        for (path in listOf(namedPath(), identityPath())) {
                            check(raw.getJSONObject("state").get(path) == sha(readAuthority(state, path)))
                        }
                        val journal = File(state, JOURNAL_PATH)
                        requireNoSidecars(journal)
                        check(Files.notExists(journal.toPath(), NOFOLLOW_LINKS))
                        requireNoReceipt(EXIT_RECEIPT)
                        publishReceipt(REOPEN_RECEIPT, proof)
                    }
                }
            } catch (cleanup: Throwable) {
                if (failure == null) throw cleanup
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
        }
    }

    private enum class ProcessPhase { SEED, REOPEN }

    private data class RetainedClip(
        val before: GifRootRecoveryStore.Snapshot,
        val pending: PendingExport,
        val journal: ByteArray,
        val stage: ByteArray,
    )

    private data class SeedAuthority(val record: JSONObject, val bytes: ByteArray)
    private data class RawCustody(val state: Map<String, String>, val media: Map<String, String>)

    private fun assertAcknowledged(
        before: GifRootRecoveryStore.Snapshot,
        pending: PendingExport,
        named: NamedProjectRef,
        initial: GifDocument,
        frozen: GifDocument,
        requestBytes: ByteArray,
        encoded: ByteArray,
    ) {
        val capture = requireNotNull(before.draft).capture
        assertTrue(capture.revision > 1)
        assertTrue(capture.session.history.undo.isNotEmpty())
        assertEquals(frozen, capture.session.history.redo.last().document)
        assertEquals(pending.nativeOwnerId, capture.session.identity?.ownerId)
        assertEquals(named, capture.session.identity?.project)
        assertEquals(initial, capture.session.identity?.savedDocument)
        assertArrayEquals(requestBytes, File(state, JOURNAL_PATH).readBytes())
        assertArrayEquals(encoded, stage(pending).readBytes())
    }

    private fun assertNoDelivery() {
        assertEquals(0, picker.count)
        assertEquals(0, picker.deliveries)
    }

    private fun userSerial(): Long {
        val users = checkNotNull(target.getSystemService(UserManager::class.java))
        return users.getSerialNumberForUser(Process.myUserHandle()).also { check(it >= 0) }
    }

    private fun activeReceipt(before: GifRootRecoveryStore.Snapshot): JSONObject {
        val capture = requireNotNull(before.draft).capture
        val session = capture.session
        return JSONObject().put("ownerId", checkNotNull(session.identity).ownerId)
            .put("revision", capture.revision).put("seek", session.videoSeek).put("position", session.videoPosition)
            .put("tab", session.videoTab.name).put("undoCount", session.history.undo.size)
            .put("redoCount", session.history.redo.size)
    }

    private fun namedReceipt(project: NamedProjectRef): JSONObject =
        JSONObject().put("id", project.id).put("name", project.name).put("version", project.version)

    private fun frozenReceipt(pending: PendingExport): JSONObject {
        check(pending.phase == PendingExportPhase.RETRY && pending.uncertainDestinations.isEmpty())
        return JSONObject().put("id", canonicalId(pending.id)).put("stageKey", canonicalId(pending.stageKey))
            .put("destination", checkNotNull(pending.destination))
    }

    private fun seedReceipt(
        before: GifRootRecoveryStore.Snapshot,
        pending: PendingExport,
        named: NamedProjectRef,
        original: ByteArray,
        namedBytes: ByteArray,
        requestBytes: ByteArray,
        encoded: ByteArray,
        source: Uri,
    ): JSONObject {
        check(Process.myUid() == target.applicationInfo.uid && Process.myPid() > 0)
        val raw = rawCustody(pending.stageKey)
        check(raw.state.getValue(ROOT_PATH) == before.version)
        check(raw.state.getValue(JOURNAL_PATH) == sha(requestBytes))
        check(raw.state.getValue(stagePath(pending.stageKey)) == sha(encoded))
        check(raw.state.getValue(namedPath()) == sha(namedBytes) && named.version == sha(namedBytes))
        check(raw.state.getValue(identityPath()) == sha(named.id.toByteArray(Charsets.UTF_8)))
        check(raw.media.getValue("source.gif") == sha(original))
        check(raw.media.getValue("frozen.gif") == sha(sentinel) && raw.media.getValue("native.gif") == sha(sentinel))
        check(raw == rawCustody(pending.stageKey)) { "The settled GIF phase custody changed during capture" }
        return JSONObject().put("protocolVersion", 1).put("seedPid", Process.myPid()).put("uid", Process.myUid())
            .put("userSerial", userSerial()).put("stateDir", ownedLeaf(state.name)).put("mediaDir", ownedLeaf(media.name))
            .put("sourceUri", source.toString()).put("active", activeReceipt(before))
            .put("named", namedReceipt(named)).put("frozen", frozenReceipt(pending))
            .put("raw", JSONObject().put("state", JSONObject(raw.state)).put("media", JSONObject(raw.media)))
    }

    private fun parkSeed(value: JSONObject): Nothing {
        requireNoReceipt(EXIT_RECEIPT)
        requireNoReceipt(REOPEN_RECEIPT)
        verifyRawReceipt(value)
        try {
            publishReceipt(SEED_RECEIPT, value)
            CountDownLatch(1).await(SEED_HOLD_SECONDS, TimeUnit.SECONDS)
            error("The live imported GIF seed was not force-stopped within its observation window")
        } catch (failure: Throwable) {
            try {
                publishReceipt(EXIT_RECEIPT, JSONObject().put("protocolVersion", 1).put("seedPid", Process.myPid())
                    .put("uid", Process.myUid()).put("reason", "seed-exited"))
            } catch (receiptFailure: Throwable) {
                if (receiptFailure !== failure) failure.addSuppressed(receiptFailure)
            }
            throw failure
        }
    }

    private fun admitReopen(): SeedAuthority {
        requireNoReceipt(EXIT_RECEIPT)
        requireNoReceipt(REOPEN_RECEIPT)
        val bytes = readAuthority(target.filesDir, SEED_RECEIPT, 32_768)
        val record = JSONObject(bytes.toString(Charsets.UTF_8))
        keys(record, "protocolVersion", "seedPid", "uid", "userSerial", "stateDir", "mediaDir",
            "sourceUri", "active", "named", "frozen", "raw")
        val seedPid = integer(record, "seedPid")
        check(integer(record, "protocolVersion") == 1L && seedPid in 1L..Int.MAX_VALUE.toLong())
        check(Process.myPid() > 0 && Process.myPid().toLong() != seedPid && Process.myUid() == target.applicationInfo.uid)
        check(integer(record, "uid") == Process.myUid().toLong() && integer(record, "userSerial") == userSerial())
        state = requireOwnedDirectory(target.cacheDir, ownedLeaf(record.getString("stateDir")))
        media = requireOwnedDirectory(requireOwnedDirectory(target.filesDir, MEDIA_PARENT), ownedLeaf(record.getString("mediaDir")))
        check(record.get("sourceUri") == uri(File(media, "source.gif")).toString())
        verifyRawReceipt(record)
        requireNoReceipt(EXIT_RECEIPT)
        return SeedAuthority(record, bytes)
    }

    private fun verifyRawReceipt(record: JSONObject) {
        val frozen = record.getJSONObject("frozen")
        keys(frozen, "id", "stageKey", "destination")
        canonicalId(frozen.getString("id"))
        val stageKey = canonicalId(frozen.getString("stageKey"))
        check(frozen.get("destination") == record.get("sourceUri"))
        val expected = record.getJSONObject("raw")
        keys(expected, "state", "media")
        val actual = rawCustody(stageKey)
        check(rawDigests(expected.getJSONObject("state")) == actual.state &&
            rawDigests(expected.getJSONObject("media")) == actual.media) { "Raw imported GIF phase custody differs" }
        val named = record.getJSONObject("named")
        keys(named, "id", "name", "version")
        val namedId = canonicalId(named.getString("id"))
        check(named.get("name") == name && named.get("version") == actual.state.getValue(namedPath()))
        check(actual.state.getValue(identityPath()) == sha(namedId.toByteArray(Charsets.UTF_8)))
        check(actual.media.getValue("frozen.gif") == sha(sentinel) && actual.media.getValue("native.gif") == sha(sentinel))
    }

    private fun rawCustody(stageKey: String): RawCustody {
        val stageFolder = requireOwnedDirectory(state, "cache/gz-gif-export")
        check(stageFolder.list()?.toSet() == setOf(stageKey + ".gif")) { "Unsettled imported GIF stage directory" }
        val resolution = File(state, "pending-exports/native-resolutions.json")
        requireNoSidecars(resolution)
        check(Files.notExists(resolution.toPath(), NOFOLLOW_LINKS)) { "Unexpected native export resolution" }
        val statePaths = listOf(ROOT_PATH, JOURNAL_PATH, namedPath(), identityPath(), stagePath(stageKey))
        val mediaPaths = listOf("source.gif", "frozen.gif", "native.gif")
        return RawCustody(statePaths.associateWith { sha(readAuthority(state, it)) },
            mediaPaths.associateWith { sha(readAuthority(media, it)) })
    }

    private fun readAuthority(root: File, relative: String, maximum: Int = 12_000_000): ByteArray {
        val base = root.canonicalFile
        val file = File(base, relative)
        check(file.canonicalFile == file && file.toPath().startsWith(base.toPath())) { "Unowned GIF phase file: " + relative }
        requireNoSidecars(file)
        val attributes = Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(attributes.isRegularFile && attributes.size() in 1L..maximum.toLong()) { "Invalid GIF phase file: " + relative }
        val bytes = ByteArray(attributes.size().toInt())
        DataInputStream(Files.newInputStream(file.toPath(), NOFOLLOW_LINKS)).use { input ->
            input.readFully(bytes)
            check(input.read() == -1) { "GIF phase file changed while reading: " + relative }
        }
        requireNoSidecars(file)
        return bytes
    }

    private fun requireNoSidecars(file: File) {
        val siblings = checkNotNull(file.parentFile?.list())
        check(siblings.none { it.startsWith(file.name + ".") || it.startsWith("." + file.name + ".") } &&
            !NamedProjectIdentity.hasPendingPublication(file)) { "Unsettled GIF phase file: " + file.name }
    }

    private fun requireOwnedDirectory(root: File, relative: String): File {
        val base = root.canonicalFile
        val dir = File(base, relative)
        check(dir.canonicalFile == dir && dir.toPath().startsWith(base.toPath()) &&
            Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) { "Unowned GIF phase directory: " + relative }
        return dir
    }

    private fun requireNoReceipt(leaf: String) {
        val file = File(target.filesDir, leaf)
        requireNoSidecars(file)
        check(Files.notExists(file.toPath(), NOFOLLOW_LINKS)) { "GIF phase receipt already exists: " + leaf }
    }

    private fun publishReceipt(leaf: String, value: JSONObject) {
        requireNoReceipt(leaf)
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size in 1..32_768)
        val part = File(target.filesDir, "." + leaf + ".part").toPath()
        FileChannel.open(part, CREATE_NEW, WRITE).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
        Files.move(part, File(target.filesDir, leaf).toPath(), ATOMIC_MOVE)
        check(readAuthority(target.filesDir, leaf, 32_768).contentEquals(bytes)) { "GIF phase receipt readback differs" }
    }

    private fun namedKey(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
    private fun namedPath(): String = "gz_gif_projects/" + namedKey() + ".gzgif"
    private fun identityPath(): String = "named-project-identities/gif/" + namedKey() + ".id"
    private fun stagePath(stageKey: String): String = "cache/gz-gif-export/" + canonicalId(stageKey) + ".gif"
    private fun sha(bytes: ByteArray): String = NamedProjectIdentity.version(bytes)

    private fun canonicalId(value: String): String = value.also { check(UUID.fromString(it).toString() == it) }

    private fun ownedLeaf(value: String): String =
        value.also { check(Regex("g2c-[A-Za-z0-9_-]{1,36}").matches(it)) { "Unexpected GIF phase directory name" } }

    private fun keys(value: JSONObject, vararg expected: String) {
        check(value.keys().asSequence().toSet() == expected.toSet()) { "Unexpected GIF phase receipt keys" }
    }

    private fun integer(value: JSONObject, key: String): Long = when (val raw = value.get(key)) {
        is Int -> raw.toLong()
        is Long -> raw
        else -> error("Invalid GIF phase integer: " + key)
    }

    private fun rawDigests(value: JSONObject): Map<String, String> = value.keys().asSequence().associateWith { key ->
        (value.get(key) as String).also { check(Regex("[0-9a-f]{64}").matches(it)) }
    }

    private fun remaining(until: Long): Long = (until - SystemClock.elapsedRealtime()).also {
        check(it > 0) { "The owned GIF phase Main/lifetime deadline elapsed" }
    }

    private fun <T> phaseMain(until: Long, block: () -> T): T {
        val task = FutureTask(Callable {
            remaining(until)
            block()
        })
        check(Handler(Looper.getMainLooper()).post(task))
        try {
            return task.get(remaining(until), TimeUnit.MILLISECONDS)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } catch (failure: Throwable) {
            task.cancel(false)
            throw failure
        }
    }

    private data class FocusedReview(val view: View, val token: IBinder)

    private inner class PhaseMount {
        val preparation = GifPreviewPreparation()
        private val lifetime = Job()
        private var view: ComposeView? = null
        private var recomposer: Recomposer? = null
        private var activity: ComponentActivity? = null
        private var installed = false
        private var requestedGeneration = 0
        private var drawnGeneration = 0
        private var drawnToken: IBinder? = null

        fun install(activity: ComponentActivity, content: @Composable () -> Unit) {
            phaseMain(SystemClock.elapsedRealtime() + MAIN_CALL_MS) {
                this.activity = activity
                val host = ComposeView(activity)
                view = host
                val owner = host.createLifecycleAwareWindowRecomposer(AndroidUiDispatcher.Main + lifetime, activity.lifecycle)
                recomposer = owner
                host.setParentCompositionContext(owner)
                activity.addContentView(host,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                check(host.isAttachedToWindow)
                host.setContent {
                    CompositionLocalProvider(LocalGifPreviewPreparation provides preparation) { content() }
                }
                installed = true
            }
        }

        fun observeFrame(mountedGeneration: Int) {
            check(Looper.myLooper() == Looper.getMainLooper())
            val host = checkNotNull(view)
            val token = host.windowToken ?: return
            if (mountedGeneration == requestedGeneration || !host.isAttachedToWindow) return
            val observer = host.viewTreeObserver
            if (!observer.isAlive) return
            check(host.isHardwareAccelerated) { "The private GIF host cannot report a committed frame" }
            requestedGeneration = mountedGeneration
            observer.registerFrameCommitCallback {
                Handler(Looper.getMainLooper()).post {
                    if (host === view && host.isAttachedToWindow && host.windowToken === token &&
                        mounted.value && generation.intValue == mountedGeneration) {
                        drawnGeneration = mountedGeneration
                        drawnToken = token
                    }
                }
            }
            host.postInvalidateOnAnimation()
        }

        fun frameReady(until: Long, needsFocus: Boolean): Boolean = phaseMain(until) {
            val host = view
            host != null && installed && mounted.value && drawnGeneration == generation.intValue &&
                drawnToken != null && host.windowToken === drawnToken && host.isAttachedToWindow && host.isShown &&
                host.width > 0 && host.height > 0 && host.findViewTreeLifecycleOwner() === activity &&
                (!needsFocus || host.hasWindowFocus())
        }

        fun focusedReview(resume: SemanticsNode, retry: SemanticsNode, until: Long): FocusedReview? = phaseMain(until) {
            val root = resume.root as? ViewRootForTest
            if (root == null || retry.root !== root) return@phaseMain null
            val dialog = isDialog()
            val resumeDialog = generateSequence(resume.parent) { it.parent }.firstOrNull { dialog.matches(it) }
            val retryDialog = generateSequence(retry.parent) { it.parent }.firstOrNull { dialog.matches(it) }
            val dialogView = root.view
            val token = dialogView.windowToken ?: return@phaseMain null
            if (resumeDialog != null && resumeDialog.id == retryDialog?.id && dialogView.isAttachedToWindow &&
                dialogView.isShown && dialogView.hasWindowFocus() && dialogView.findViewTreeLifecycleOwner() === activity) {
                FocusedReview(dialogView, token)
            } else null
        }

        fun reviewLeftWindow(review: FocusedReview, until: Long): Boolean = phaseMain(until) {
            !review.view.isAttachedToWindow || review.view.windowToken !== review.token
        }

        fun drain() {
            val until = SystemClock.elapsedRealtime() + DRAIN_MS
            val owner = phaseMain(until) {
                var first: Throwable? = null
                fun close(action: () -> Unit) {
                    try {
                        action()
                    } catch (failure: Throwable) {
                        val previous = first
                        if (previous == null) first = failure
                        else if (failure !== previous) previous.addSuppressed(failure)
                    }
                }
                close { picker.disarm() }
                val host = view
                if (host != null) {
                    close {
                        (host.parent as? ViewGroup)?.removeView(host)
                        check(!host.isAttachedToWindow)
                    }
                    close { host.disposeComposition() }
                }
                close { recomposer?.cancel() }
                close { lifetime.cancel() }
                first?.let { throw it }
                check(installed) { "The owned GIF mount was not confirmed" }
                checkNotNull(recomposer)
            }
            runBlocking {
                withTimeout(remaining(until)) {
                    owner.currentState.first { it == Recomposer.State.ShutDown }
                    lifetime.join()
                }
            }
            phaseMain(until) {
                check(!preparation.isRunning(state)) { "The fixture-owned GIF preparation was not drained" }
            }
        }
    }

    private companion object {
        const val PHASE_ARGUMENT = "gifPendingClipProcessPhase"
        const val SEED_RECEIPT = "gif-pending-clip-process-seed-v1.json"
        const val EXIT_RECEIPT = "gif-pending-clip-process-exit-v1.json"
        const val REOPEN_RECEIPT = "gif-pending-clip-process-reopen-v1.json"
        const val MEDIA_PARENT = "collage-package-sources-v1"
        const val ROOT_PATH = "gz_gif_last_root"
        const val JOURNAL_PATH = "pending-exports/GIF.json"
        const val MAIN_CALL_MS = 5_000L
        const val CONTROL_WAIT_MS = 20_000L
        const val RESTORE_WAIT_MS = 30_000L
        const val DRAIN_MS = 15_000L
        const val SEED_HOLD_SECONDS = 120L
        val phaseReceipts = listOf(SEED_RECEIPT, EXIT_RECEIPT, REOPEN_RECEIPT)
    }

    private fun mount(disarmPrevious: Boolean = false) {
        if (disarmPrevious) phaseMain(SystemClock.elapsedRealtime() + MAIN_CALL_MS) { picker.disarm() }
        picker = Picker()
        rule.runOnIdle {
            current = GifDocument()
            retained = GifWorkspaceSession()
            generation.intValue++
            mounted.value = true
        }
    }
    private fun unmount() {
        rule.runOnIdle { mounted.value = false }
        rule.waitForIdle()
    }
    private fun awaitRoot(document: GifDocument, frame: Int): GifRootRecoveryStore.Snapshot {
        await("the full native Playback view is durable", 30_000L) {
            GifRootRecoveryStore.read(storage).draft?.capture?.let {
                it.document == document && it.session.videoSeek == frame && it.session.videoPosition == frame &&
                    it.session.videoTab == VideoGifTab.PLAYBACK && it.session.videoChromeVisible &&
                    !it.session.videoCollapsed
            } == true
        }
        return GifRootRecoveryStore.read(storage)
    }
    private fun awaitRestored(description: String, capture: GifRootRecoveryStore.Capture, owner: PhaseMount?) {
        val until = SystemClock.elapsedRealtime() + RESTORE_WAIT_MS
        await(description, RESTORE_WAIT_MS) {
            current == capture.document && retained == capture.session &&
                (owner == null || owner.frameReady(until, needsFocus = false))
        }
    }

    private fun dismissReview(owner: PhaseMount?) {
        var focused: FocusedReview? = null
        if (owner == null) {
            await("the retained export review appears") {
                rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().size == 1
            }
        } else {
            val until = SystemClock.elapsedRealtime() + CONTROL_WAIT_MS
            val inDialog = hasAnyAncestor(isDialog())
            val resume = hasText("Resume export", substring = false) and inDialog
            val retry = hasText("Retry export", substring = false) and hasClickAction() and isEnabled() and inDialog
            await("the visible retained export review owns Back", CONTROL_WAIT_MS) {
                val title = rule.onAllNodes(resume).fetchSemanticsNodes().singleOrNull()
                val button = rule.onAllNodes(retry).fetchSemanticsNodes().singleOrNull()
                focused = if (title != null && button != null && rule.onNode(resume).isDisplayed() &&
                    rule.onNode(retry).isDisplayed()) owner.focusedReview(title, button, until) else null
                focused != null
            }
        }
        val review = if (owner == null) null else checkNotNull(focused)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        val until = SystemClock.elapsedRealtime() + CONTROL_WAIT_MS
        await("dialog Back dismisses the review", CONTROL_WAIT_MS) {
            rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().isEmpty() &&
                (review == null || checkNotNull(owner).reviewLeftWindow(review, until))
        }
        rule.onNodeWithText("Unsaved changes", substring = false).assertDoesNotExist()
    }
    private fun preview(index: Int, color: Int) {
        await("the actual frame preview is mounted", 24_000L) {
            rule.onAllNodesWithContentDescription("GIF preview, frame " + (index + 1), substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
        await("the actual preview center equals its expected source color", 24_000L) {
            val image = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
            try { image.getPixel(image.width / 2, image.height / 2) == color }
            finally { image.recycle() }
        }
    }
    private fun await(description: String, timeout: Long = 20_000L, condition: () -> Boolean) =
        rule.waitUntil(phase + ": " + description, timeout, condition)
    private fun actionReady(label: String) {
        val matcher = hasText(label, substring = false) and hasClickAction() and isEnabled()
        await("the unique enabled action '" + label + "' appears") {
            rule.onAllNodes(matcher).fetchSemanticsNodes().size == 1
        }
    }
    private fun action(label: String) {
        actionReady(label)
        val node = rule.onNode(hasText(label, substring = false) and hasClickAction() and isEnabled())
        if (label == "Reverse") node.performClick() else node.performScrollTo().performClick()
    }
    private fun option(label: String, initialOwner: PhaseMount? = null) {
        val options = hasText("Options", substring = false) and hasClickAction() and isEnabled()
        if (initialOwner == null) {
            actionReady("Options")
        } else {
            val until = SystemClock.elapsedRealtime() + CONTROL_WAIT_MS
            await("the current private GIF frame owns its visible Options action", CONTROL_WAIT_MS) {
                initialOwner.frameReady(until, needsFocus = true) &&
                    rule.onAllNodes(options).fetchSemanticsNodes().size == 1 && rule.onNode(options).isDisplayed()
            }
        }
        rule.onNode(options).performClick()
        action(label)
    }
    private fun uri(file: File): Uri =
        FileProvider.getUriForFile(target, target.packageName + ".nativework", file)
    private fun stage(pending: PendingExport) = File(storage.cacheDir, "gz-gif-export/" + pending.stageKey + ".gif")
    private fun projectBytes(): ByteArray = File(state, namedPath()).readBytes()

    private class Picker : ActivityResultRegistryOwner {
        private var code: Int? = null
        private var armed = true
        @Volatile var count = 0
            private set
        @Volatile var deliveries = 0
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                check(armed) { "The GIF phase picker is closed" }
                require(contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                assertEquals("image/gif", intent.type)
                code = requestCode
                count++
            }
        }
        fun disarm() {
            armed = false
            code = null
        }

        fun deliver(uri: Uri) {
            check(armed) { "The GIF phase picker is closed" }
            val request = requireNotNull(code)
            code = null
            check(activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri)))
            deliveries++
        }
    }

    @Suppress("DEPRECATION")
    private fun assertAnimation(payload: ByteArray, colors: List<Int>, delays: List<Int>) {
        assertEquals(GifStructure(delays, 2), readGif(payload))
        val movie = requireNotNull(Movie.decodeByteArray(payload, 0, payload.size))
        assertEquals(delays.sum() * 10, movie.duration())
        assertEquals(320, movie.width())
        assertEquals(320, movie.height())
        val decoded = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(decoded)
            val pixels = IntArray(320 * 320)
            var elapsed = 0
            colors.forEachIndexed { index, color ->
                val time = elapsed + delays[index] * 5
                decoded.eraseColor(Color.TRANSPARENT)
                movie.setTime(time)
                movie.draw(canvas, 0f, 0f)
                decoded.getPixels(pixels, 0, 320, 0, 0, 320, 320)
                assertTrue("Independent decoded pixels at $time ms", pixels.all { it == color })
                elapsed += delays[index] * 10
            }
        } finally { decoded.recycle() }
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

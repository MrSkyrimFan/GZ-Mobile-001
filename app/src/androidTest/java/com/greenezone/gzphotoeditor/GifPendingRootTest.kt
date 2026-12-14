package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
import android.provider.MediaStore
import android.view.KeyEvent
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
import com.greenezone.gzphotoeditor.ui.GifTool
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import androidx.core.content.FileProvider
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.ui.PendingGifRecipe
import org.json.JSONArray
import org.json.JSONObject

/** Frozen export custody and a newer native root survive two external process stops. */
@RunWith(AndroidJUnit4::class)
class GifPendingRootTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val state get() = File(target.filesDir, "gz2-pending-state")
    private val originals get() = File(target.filesDir, "collage-package-sources-v1/gz2-pending-originals")
    private val receipt get() = File(target.filesDir, "gz2-pending-phase.json")
    private val result get() = File(target.filesDir, "gz2-pending-result.json")
    private val rootFile get() = File(state, "gz_gif_last_root")
    private val requestFile get() = File(state, "pending-exports/GIF.json")
    private val metadata get() = File(state, "scenario.json")
    private lateinit var storage: Context
    private lateinit var picker: Picker
    private val mounted = mutableStateOf(false)
    private val generation = mutableIntStateOf(0)
    @Volatile private var current = GifDocument()
    @Volatile private var retained = GifWorkspaceSession()
    private var phase = "setup"
    private val journal get() = PendingExportJournal(state)
    private val sentinel = byteArrayOf(19, 39, 59, 79)
    private val name = "Pending baseline"

    @Test fun pendingExportRestoresNewerNativeWorkAcrossRestarts() {
        val mode = InstrumentationRegistry.getArguments().getString("gz2PendingPhase") ?: "ordinary"
        check(mode in setOf("seed", "edit", "resume", "ordinary"))
        storage = object : ContextWrapper(rule.activity) {
            override fun getFilesDir(): File = state
            override fun getCacheDir(): File = File(state, "cache")
            override fun getApplicationContext(): Context = this
        }
        picker = Picker()
        rule.setContent {
            if (mounted.value) key(generation.intValue) {
                var document by remember { mutableStateOf(GifDocument()) }
                var session by remember { mutableStateOf(GifWorkspaceSession()) }
                CompositionLocalProvider(LocalContext provides storage,
                    LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        GifMakerScreenContent(document, { document = it; current = it }, {}, {},
                            session, { session = it; retained = it })
                    }
                }
            }
        }
        var completed = false
        try {
            when (mode) {
                "seed" -> { seed(); holdForExternalStop() }
                "edit" -> { edit(external = true); holdForExternalStop() }
                "resume" -> {
                    val proof = resume(external = true)
                    unmount()
                    cleanup()
                    atomic(result, proof)
                    completed = true
                }
                else -> {
                    seed()
                    unmount()
                    edit(external = false)
                    unmount()
                    val proof = resume(external = false).put("ordinaryColdMounts", true)
                    unmount()
                    cleanup()
                    atomic(result, proof)
                    completed = true
                }
            }
        } catch (failure: Throwable) {
            failure.addSuppressed(AssertionError("phase=$phase mode=$mode pid=${Process.myPid()} " +
                "owner=${retained.identity?.ownerId} revision=${retained.contentRevision} " +
                "sourcePickers=${picker.sourceCount} exportPickers=${picker.exportCount}"))
            throw failure
        } finally {
            if (!completed) unmount()
        }
    }

    private fun seed() {
        phase = "seed isolated verified native work"
        assertFalse("A prior pending-root fixture is still present", state.exists())
        assertFalse("A prior fixture original folder is still present", originals.exists())
        check(state.mkdirs())
        check(File(state, "cache").mkdirs())
        check(originals.mkdirs())
        val payloads = listOf(Color.RED, Color.GREEN, Color.BLUE).map(::png)
        val files = listOf("red.png", "green.png", "blue.png").map { File(originals, it) }
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        files.forEachIndexed { index, file ->
            file.writeBytes(payloads[index])
            assertOriginalPixels(payloads[index], colors[index])
        }
        File(originals, "frozen.gif").writeBytes(sentinel)
        File(originals, "native.gif").writeBytes(sentinel)
        val frames = files.mapIndexed { index, file ->
            val payload = payloads[index]
            GifPhotoFrame(UUID.randomUUID().toString(), uri(file).toString(), listOf(230, 470, 310)[index],
                ProMaskSourceRef(digest(payload), payload.size.toLong(), ProPixelSize(32, 32)))
        }
        val initial = GifDocument(frames = frames.map { it.uri }, size = GifSize.SMALL,
            forever = false, repeatCount = 2, photoTrack = GifPhotoTrack(frames))
        assertTrue(GifStore.save(storage, name, initial))
        val named = requireNotNull(GifStore.loadNamed(storage, name))
        val meta = JSONObject().put("baseline", GifStore.encode(initial))
            .put("namedBytes", Base64.getEncoder().encodeToString(projectBytes()))
            .put("namedId", named.project.id).put("namedVersion", named.project.version)
            .put("sources", JSONArray().apply {
                files.forEachIndexed { index, file ->
                    put(JSONObject().put("file", file.name).put("uri", uri(file).toString())
                        .put("bytes", Base64.getEncoder().encodeToString(payloads[index]))
                        .put("sha", digest(payloads[index])))
                }
            })
        atomic(metadata, meta)
        mount()
        openNamed(name, initial)
        action("Photos")
        awaitPreview(Color.RED)
        action("Later →")
        val frozen = initial.withPhotoTrack(GifPhotoTrack(listOf(frames[1], frames[0], frames[2])))
        await("the first authored order is live") { current == frozen }
        awaitPreview(Color.RED)
        awaitRoot(frozen, 1)
        phase = "prepare real frozen encoded preview"
        action("Output colors")
        action("Preview encoded GIF")
        await("the actual encoded preview is staged", 45_000L) {
            rule.onAllNodesWithTag("staged-gif-encoded-preview").fetchSemanticsNodes().size == 1
        }
        val prepared = requireNotNull(journal.read(ExportWorkspace.GIF))
        assertTrue(prepared.reviewGifBeforeSaving)
        assertEquals(frozen, requireNotNull(PendingGifRecipe.decode(prepared.recipe)).document)
        val encoded = stage(prepared).readBytes()
        assertAnimation(encoded, listOf(Color.GREEN, Color.RED, Color.BLUE), listOf(47, 23, 31))
        assertEquals(0, picker.exportCount)
        rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
        await("the staged preview asks for a real destination") { picker.exportCount == 1 }
        rule.runOnIdle { picker.deliverExport(uri(files[0])) }
        await("the protected-original refusal retains the real stage", 45_000L) {
            journal.read(ExportWorkspace.GIF)?.phase == PendingExportPhase.RETRY &&
                rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
        assertEquals(prepared.id, pending.id)
        assertEquals(prepared.recipe, pending.recipe)
        assertEquals(uri(files[0]).toString(), pending.destination)
        assertFalse(pending.reviewGifBeforeSaving)
        assertArrayEquals(encoded, stage(pending).readBytes())
        assertSourcesAndNamed()
        dismissExportReview()
        phase = "author a newer native root without changing the export"
        action("Timing")
        action("Reverse")
        val newer = frozen.copy(photoDirection = GifPhotoDirection.REVERSE)
        await("the newer direction is live") { current == newer }
        action("Photos")
        awaitPreview(Color.RED)
        val snapshot = awaitRoot(newer, 1)
        val capture = requireNotNull(snapshot.draft).capture
        assertTrue(capture.revision >= 3L)
        assertEquals(frozen, capture.session.history.undo.last().document)
        assertTrue(capture.session.history.undo.size >= 3)
        assertEquals(named.project, capture.session.identity?.project)
        assertEquals(initial, capture.session.identity?.savedDocument)
        assertEquals(pending.nativeOwnerId, capture.session.identity?.ownerId)
        assertEquals(pending, journal.read(ExportWorkspace.GIF))
        assertArrayEquals(encoded, stage(pending).readBytes())
        meta.put("frozenRecipe", GifStore.encode(frozen)).put("newerRecipe", GifStore.encode(newer))
            .put("requestSha", digest(requestFile.readBytes())).put("stageSha", digest(encoded))
            .put("requestId", pending.id).put("stageKey", pending.stageKey)
        atomic(metadata, meta)
        assertSourcesAndNamed()
        atomic(receipt, readiness("seed_ready", pending).put("seedPid", Process.myPid()))
    }

    private fun edit(external: Boolean) {
        phase = "cold restore the newer complete native root"
        val seeded = JSONObject(receipt.readText())
        assertEquals("seed_ready", seeded.getString("phase"))
        if (external) assertNotEquals(seeded.getInt("pid"), Process.myPid())
        assertReceipt(seeded)
        val before = GifRootRecoveryStore.read(storage)
        val prior = requireNotNull(before.draft).capture
        val meta = JSONObject(metadata.readText())
        val newer = requireNotNull(GifStore.decode(meta.getString("newerRecipe")))
        val frozen = requireNotNull(GifStore.decode(meta.getString("frozenRecipe")))
        assertEquals(newer, prior.document)
        assertNotEquals(frozen, prior.document)
        mount()
        await("cold pending export restores the newer native document and full session", 30_000L) {
            current == prior.document && retained == prior.session
        }
        dismissExportReview()
        awaitPreview(Color.RED)
        await("the automatic restore leaves the acknowledged root exact") {
            GifRootRecoveryStore.read(storage) == before
        }
        assertFrozenCustody(seeded)
        phase = "unavailable source holds cold native restoration"
        unmount()
        val red = File(originals, "red.png")
        val originalRed = red.readBytes()
        assertTrue(red.delete())
        mount()
        await("cold verification shows the explicit recovery hold", 30_000L) {
            rule.onAllNodesWithText("GIF edits need recovery", substring = false).fetchSemanticsNodes().size == 1
        }
        rule.runOnIdle { assertEquals(GifDocument(), current) }
        assertEquals(before, GifRootRecoveryStore.read(storage))
        assertFrozenCustody(seeded, redUnavailable = true)
        rule.onNode(hasText("Continue", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsEnabled().performClick()
        dismissExportReview()
        rule.runOnIdle { assertEquals(GifDocument(), current) }
        option("Recover GIF project…")
        await("the missing-original picker opens for Cancel") { picker.sourceCount == 1 }
        deliverSource(null, "Original selection canceled. You can recover this project again.")
        rule.runOnIdle { assertEquals(GifDocument(), current) }
        assertEquals(before, GifRootRecoveryStore.read(storage))
        assertFrozenCustody(seeded, redUnavailable = true)
        option("Recover GIF project…")
        await("the missing-original picker opens for wrong bytes") { picker.sourceCount == 2 }
        deliverSource(uri(File(originals, "blue.png")), "Could not verify the original file. The recovery copy is unchanged.")
        rule.runOnIdle { assertEquals(GifDocument(), current) }
        assertEquals(before, GifRootRecoveryStore.read(storage))
        assertFrozenCustody(seeded, redUnavailable = true)
        red.writeBytes(originalRed)
        assertArrayEquals(originalRed, red.readBytes())
        option("Recover GIF project…")
        await("the restored exact original permits full native recovery", 30_000L) {
            current == prior.document && retained == prior.session
        }
        dismissExportReview()
        awaitPreview(Color.RED)
        assertEquals(2, picker.sourceCount)
        await("source recovery preserves the full root") { GifRootRecoveryStore.read(storage) == before }
        assertFrozenCustody(seeded)
        phase = "checkpoint the first real edit after cold restoration"
        action("Photos")
        rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
        action("← Earlier")
        val initial = requireNotNull(GifStore.decode(meta.getString("baseline")))
        val afterDocument = initial.copy(photoDirection = GifPhotoDirection.REVERSE)
        await("one actual move updates the current document") { current == afterDocument }
        awaitPreview(Color.RED)
        val after = awaitRoot(afterDocument, 0)
        val next = requireNotNull(after.draft).capture
        assertEquals(prior.revision + 1, next.revision)
        assertEquals(prior.session.identity, next.session.identity)
        assertEquals(prior.session.identities, next.session.identities)
        assertEquals(prior.session.history.undo, next.session.history.undo.dropLast(1))
        assertEquals(prior.document, next.session.history.undo.last().document)
        assertTrue(next.session.history.redo.isEmpty())
        assertEquals(0, next.session.photoIndex)
        assertEquals(before.draft?.sources, after.draft?.sources)
        assertFrozenCustody(seeded)
        val ready = readiness("edit_ready", requireNotNull(journal.read(ExportWorkspace.GIF)))
            .put("seedPid", seeded.getInt("seedPid"))
            .put("seedRootVersion", seeded.getString("rootVersion"))
            .put("seedRootRevision", prior.revision)
            .put("sourceGuardChecked", true).put("sourcePickerCount", picker.sourceCount)
        assertEquals(seeded.getString("requestSha"), ready.getString("requestSha"))
        assertEquals(seeded.getString("stageSha"), ready.getString("stageSha"))
        assertNotEquals(seeded.getString("rootVersion"), ready.getString("rootVersion"))
        atomic(receipt, ready)
    }

    private fun resume(external: Boolean): JSONObject {
        phase = "third mount restores the exact post-edit root"
        val edited = JSONObject(receipt.readText())
        assertEquals("edit_ready", edited.getString("phase"))
        if (external) {
            assertNotEquals(edited.getInt("seedPid"), Process.myPid())
            assertNotEquals(edited.getInt("pid"), Process.myPid())
        }
        assertReceipt(edited)
        val expected = GifRootRecoveryStore.read(storage)
        val capture = requireNotNull(expected.draft).capture
        val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
        val frozenBytes = stage(pending).readBytes()
        val recipe = pending.recipe
        mount()
        await("third process restores the post-edit document and full history", 30_000L) {
            current == capture.document && retained == capture.session
        }
        dismissExportReview()
        awaitPreview(Color.RED)
        await("the third cold restore preserves the exact root") { GifRootRecoveryStore.read(storage) == expected }
        assertFrozenCustody(edited)
        phase = "deliver the older frozen export independently"
        option("Export GIF…")
        await("retained export review opens") {
            rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().size == 1
        }
        rule.onNodeWithText("Retry export", substring = false).assertIsEnabled().performClick()
        await("the frozen export requests a fresh destination", 45_000L) { picker.exportCount == 1 }
        val retried = requireNotNull(journal.read(ExportWorkspace.GIF))
        assertNotEquals(pending.id, retried.id)
        assertEquals(pending.stageKey, retried.stageKey)
        assertEquals(recipe, retried.recipe)
        assertEquals(pending.nativeOwnerId, retried.nativeOwnerId)
        assertArrayEquals(frozenBytes, stage(retried).readBytes())
        val frozenOutput = File(originals, "frozen.gif")
        assertArrayEquals(sentinel, frozenOutput.readBytes())
        rule.runOnIdle { picker.deliverExport(uri(frozenOutput)) }
        await("the exact frozen GIF is committed", 45_000L) {
            journal.read(ExportWorkspace.GIF) == null && frozenOutput.readBytes().startsWithGif()
        }
        assertArrayEquals(frozenBytes, frozenOutput.readBytes())
        assertAnimation(frozenOutput.readBytes(), listOf(Color.GREEN, Color.RED, Color.BLUE), listOf(47, 23, 31))
        rule.runOnIdle { assertEquals(capture.document, current) }
        assertEquals(expected, GifRootRecoveryStore.read(storage))
        assertFalse(stage(pending).exists())
        phase = "export the distinct current native sequence"
        option("Export GIF…")
        await("the current native recipe requests its destination", 45_000L) { picker.exportCount == 2 }
        val nativeRequest = requireNotNull(journal.read(ExportWorkspace.GIF))
        assertEquals(capture.document, requireNotNull(PendingGifRecipe.decode(nativeRequest.recipe)).document)
        val nativeOutput = File(originals, "native.gif")
        assertArrayEquals(sentinel, nativeOutput.readBytes())
        rule.runOnIdle { picker.deliverExport(uri(nativeOutput)) }
        await("the current native sequence is committed", 45_000L) {
            journal.read(ExportWorkspace.GIF) == null && nativeOutput.readBytes().startsWithGif()
        }
        val nativeBytes = nativeOutput.readBytes()
        assertAnimation(nativeBytes, listOf(Color.BLUE, Color.GREEN, Color.RED), listOf(31, 47, 23))
        assertFalse(frozenBytes.contentEquals(nativeBytes))
        assertArrayEquals(frozenBytes, frozenOutput.readBytes())
        assertSourcesAndNamed()
        assertEquals(expected, GifRootRecoveryStore.read(storage))
        assertEquals(2, picker.exportCount)
        assertEquals(2, picker.exportDeliveries)
        return JSONObject().put("schema", 1).put("phase", "resumed")
            .put("seedPid", edited.getInt("seedPid")).put("editPid", edited.getInt("pid")).put("pid", Process.myPid())
            .put("recoveredRootVersion", expected.version).put("rootVersion", expected.version)
            .put("rootRevision", capture.revision).put("rootHistorySha", edited.getString("rootHistorySha"))
            .put("nativeOwnerId", capture.session.identity?.ownerId)
            .put("requestId", pending.id).put("requestSha", edited.getString("requestSha"))
            .put("stageKey", pending.stageKey).put("stageSha", digest(frozenBytes))
            .put("outputSha256", digest(frozenOutput.readBytes())).put("nativeOutputSha", digest(nativeBytes))
            .put("frozenRecipePreserved", true).put("sourceGuardChecked", edited.getBoolean("sourceGuardChecked"))
            .put("sourcesVerified", true).put("namedVerified", true).put("historyVerified", true)
            .put("pendingCleared", journal.read(ExportWorkspace.GIF) == null)
            .put("singleEditRevisionAdvanced", capture.revision == edited.getLong("seedRootRevision") + 1)
            .put("frozenOutputDecoded", true).put("nativeOutputDecoded", true)
    }

    private fun mount() {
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

    private fun cleanup() {
        check(state.deleteRecursively())
        check(originals.deleteRecursively())
        check(!receipt.exists() || receipt.delete())
    }

    private fun holdForExternalStop(): Nothing {
        val deadline = SystemClock.elapsedRealtime() + 120_000L
        while (SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100L)
        error("The external host did not stop the ready $phase process within 120 seconds.")
    }

    private fun dismissExportReview() {
        await("the retained export review is available") {
            rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().size == 1
        }
        // Send Back to the focused dialog window, not the underlying Activity dispatcher.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("the export review is dismissed without discarding it") {
            rule.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().isEmpty()
        }
        rule.onNodeWithText("Unsaved changes", substring = false).assertDoesNotExist()
    }

    private fun deliverSource(uri: Uri?, notice: String) {
        val automatic = rule.mainClock.autoAdvance
        try {
            rule.mainClock.autoAdvance = false
            rule.runOnIdle { picker.deliverSource(uri) }
            await("the actual source decision is visible") {
                rule.mainClock.advanceTimeByFrame()
                rule.onAllNodesWithText(notice, substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText(notice, substring = false).assertIsDisplayed()
        } finally { rule.mainClock.autoAdvance = automatic }
    }

    private fun awaitRoot(document: GifDocument, photoIndex: Int): GifRootRecoveryStore.Snapshot {
        await("the complete native root is durable", 30_000L) {
            GifRootRecoveryStore.read(storage).draft?.capture?.let {
                it.document == document && it.session.photoChromeVisible &&
                    it.session.photoTool == GifTool.FRAMES && it.session.photoIndex == photoIndex
            } == true
        }
        return GifRootRecoveryStore.read(storage)
    }

    private fun stage(request: PendingExport) = File(storage.cacheDir, "gz-gif-export/${request.stageKey}.gif")

    private fun readiness(value: String, pending: PendingExport): JSONObject {
        val snapshot = GifRootRecoveryStore.read(storage)
        val capture = requireNotNull(snapshot.draft).capture
        val root = JSONObject(rootFile.readText())
        val history = root.getJSONArray("undo").toString() + "\n" + root.getJSONArray("redo").toString()
        val document = root.getJSONArray("recipes").getString(root.getInt("active"))
        val staged = stage(pending).readBytes()
        return JSONObject().put("schema", 1).put("phase", value).put("pid", Process.myPid())
            .put("rootVersion", snapshot.version).put("rootRevision", capture.revision)
            .put("rootDocumentSha", digest(document.toByteArray(Charsets.UTF_8)))
            .put("rootHistorySha", digest(history.toByteArray(Charsets.UTF_8)))
            .put("nativeOwnerId", capture.session.identity?.ownerId)
            .put("requestId", pending.id).put("requestSha", digest(requestFile.readBytes()))
            .put("stageKey", pending.stageKey).put("stageSha", digest(staged)).put("stageBytes", staged.size)
            .put("rootRelPath", "files/gz2-pending-state/gz_gif_last_root")
            .put("requestRelPath", "files/gz2-pending-state/pending-exports/GIF.json")
            .put("stageRelPath", "files/gz2-pending-state/cache/gz-gif-export/${pending.stageKey}.gif")
    }

    private fun assertReceipt(expected: JSONObject) {
        val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
        val actual = readiness(expected.getString("phase"), pending)
        listOf("rootVersion", "rootRevision", "rootDocumentSha", "rootHistorySha", "nativeOwnerId",
            "requestId", "requestSha", "stageKey", "stageSha", "stageBytes",
            "rootRelPath", "requestRelPath", "stageRelPath").forEach { key ->
            assertEquals("Durable receipt field $key", expected.get(key).toString(), actual.get(key).toString())
        }
        assertFrozenCustody(expected)
    }

    private fun assertFrozenCustody(expected: JSONObject, redUnavailable: Boolean = false) {
        val pending = requireNotNull(journal.read(ExportWorkspace.GIF))
        assertEquals(expected.getString("requestId"), pending.id)
        assertEquals(expected.getString("stageKey"), pending.stageKey)
        assertEquals(expected.getString("requestSha"), digest(requestFile.readBytes()))
        assertEquals(expected.getString("stageSha"), digest(stage(pending).readBytes()))
        assertArrayEquals(sentinel, File(originals, "frozen.gif").readBytes())
        assertArrayEquals(sentinel, File(originals, "native.gif").readBytes())
        assertSourcesAndNamed(redUnavailable)
    }

    private fun assertSourcesAndNamed(redUnavailable: Boolean = false) {
        val meta = JSONObject(metadata.readText())
        val sources = meta.getJSONArray("sources")
        repeat(sources.length()) { index ->
            val item = sources.getJSONObject(index)
            val file = File(originals, item.getString("file"))
            if (redUnavailable && index == 0) assertFalse(file.exists())
            else {
                val expected = Base64.getDecoder().decode(item.getString("bytes"))
                assertArrayEquals(expected, file.readBytes())
                assertEquals(item.getString("sha"), digest(file.readBytes()))
            }
        }
        val saved = requireNotNull(GifStore.loadNamed(storage, name))
        assertEquals(requireNotNull(GifStore.decode(meta.getString("baseline"))), saved.content)
        assertEquals(meta.getString("namedId"), saved.project.id)
        assertEquals(meta.getString("namedVersion"), saved.project.version)
        assertArrayEquals(Base64.getDecoder().decode(meta.getString("namedBytes")), projectBytes())
    }

    private fun projectBytes(): ByteArray = File(state, "gz_gif_projects/" +
        Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8)) + ".gzgif").readBytes()

    private fun uri(file: File): Uri =
        FileProvider.getUriForFile(target, target.packageName + ".nativework", file)

    private fun atomic(file: File, value: JSONObject) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(value.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (failure: Throwable) {
            atomic.failWrite(output)
            throw failure
        }
    }

    private fun digest(payload: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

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


    private class Picker : ActivityResultRegistryOwner {
        private var sourceCode: Int? = null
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
        fun deliverSource(uri: Uri?) {
            val code = requireNotNull(sourceCode)
            sourceCode = null
            check(activityResultRegistry.dispatchResult(code,
                if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                uri?.let { Intent().setData(it) }))
            sourceDeliveries++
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

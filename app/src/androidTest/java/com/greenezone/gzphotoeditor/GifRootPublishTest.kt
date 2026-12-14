package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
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
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifRootPublishProbe
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifTool
import com.greenezone.gzphotoeditor.ui.GifWorkspaceRoute
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * External seed/resume proves a live native publication interruption.
 * The ordinary invocation instead proves controlled publication failure and mounted rollback recovery.
 */
@RunWith(AndroidJUnit4::class)
class GifRootPublishTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver
    @Volatile private var current = GifDocument()
    @Volatile private var retained = GifWorkspaceSession()
    private var phase = "setup"
    private var lastAction = "none"
    private var rootFile: File? = null
    private val publicationHeld = AtomicBoolean(false)

    @Test fun interruptedNativePublicationRecoversTheAcknowledgedTimeline() {
        val mode = InstrumentationRegistry.getArguments().getString("gz2RootPhase") ?: "ordinary"
        require(mode in setOf("ordinary", "seed", "resume"))
        val external = mode != "ordinary"
        val nonce = UUID.randomUUID().toString().take(8)
        val folder = if (external) File(target.filesDir, "gz2-root-state")
            else File(target.cacheDir, "gz2-root-" + nonce)
        val sourceParent = File(target.filesDir, "collage-package-sources-v1")
        check(sourceParent.mkdirs() || sourceParent.isDirectory)
        val sources = File(sourceParent, if (external) "gz2-root-src" else "gz2-src-" + nonce)
        val ready = File(if (external) target.filesDir else folder, "gz2-root-phase.json")
        val completed = File(if (external) target.filesDir else folder, "gz2-root-result.json")
        if (mode == "resume") {
            check(folder.isDirectory && sources.isDirectory && ready.isFile && !completed.exists())
        } else {
            check(!ready.exists() && !completed.exists())
            check(folder.mkdir())
            check(sources.mkdir())
        }
        val cache = File(folder, "cache").apply { check(mkdirs() || isDirectory) }
        val storage = object : ContextWrapper(rule.activity) {
            override fun getFilesDir(): File = folder
            override fun getCacheDir(): File = cache
        }
        val checkpoint = File(folder, "gz_gif_last_root")
        rootFile = checkpoint
        val previous = File(checkpoint.path + ".save-previous")
        val pending = File(checkpoint.path + ".save-pending")
        val namedName = "Root publish source"
        val namedFile = File(folder, "gz_gif_projects/" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(namedName.toByteArray(Charsets.UTF_8)) + ".gzgif")
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val picker = ExportPicker()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val probeFailure = AtomicReference<Throwable?>(null)
        val signaled = AtomicBoolean(false)
        var hasContent = false
        var destination: Uri? = null
        var bodyFailure: Throwable? = null
        var receipt: JSONObject? = null
        try {
            check(GifRootPublishProbe.onVerifiedCandidate == null)
            current = GifDocument()
            retained = GifWorkspaceSession()
            if (mode == "resume") {
                phase = "inspect interrupted native transaction"
                receipt = JSONObject(payload(ready).toString(Charsets.UTF_8))
                val prior = requireNotNull(receipt)
                assertEquals(1, prior.getInt("schema"))
                assertEquals("candidate-held", prior.getString("phase"))
                assertEquals("seed", prior.getString("mode"))
                assertNotEquals("Resume must use a different Android process",
                    prior.getInt("pid"), Process.myPid())
                assertEquals("gz2-root-state/gz_gif_last_root", prior.getString("root"))
                assertEquals(prior.getString("candidateVersion"), digest(payload(checkpoint)))
                assertEquals(prior.getString("oldVersion"), digest(payload(previous)))
                assertArrayEquals(decode(prior.getString("candidateRoot")), payload(checkpoint))
                assertArrayEquals(decode(prior.getString("oldRoot")), payload(previous))
                val marker = JSONObject(payload(pending).toString(Charsets.UTF_8))
                assertEquals(prior.getString("oldVersion"), marker.getString("previous"))
                assertEquals(prior.getString("candidateVersion"), marker.getString("next"))
            }

            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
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
            hasContent = true

            if (mode != "resume") {
                phase = "seed three verified originals and named baseline"
                val sourceRecords = JSONArray()
                val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
                val names = listOf("red.png", "green.png", "blue.png")
                val holds = listOf(270, 510, 390)
                val frames = names.mapIndexed { index, name ->
                    val bytes = png(colors[index])
                    val file = File(sources, name).apply { writeBytes(bytes) }
                    val uri = FileProvider.getUriForFile(target, target.packageName + ".nativework", file)
                    assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
                    sourceRecords.put(JSONObject().put("name", name).put("uri", uri.toString())
                        .put("sha256", digest(bytes)).put("bytes", bytes.size).put("payload", encode(bytes)))
                    GifPhotoFrame(UUID.randomUUID().toString(), uri.toString(), holds[index],
                        ProMaskSourceRef(digest(bytes), bytes.size.toLong(), ProPixelSize(32, 32)))
                }
                val initial = GifDocument(frames = frames.map { it.uri }, photoTrack = GifPhotoTrack(frames),
                    delayMs = 200, size = GifSize.SMALL, forever = false, repeatCount = 2)
                assertTrue(GifStore.save(storage, namedName, initial))
                val named = requireNotNull(GifStore.loadNamed(storage, namedName))
                assertEquals(namedName, named.project.name)
                assertEquals(initial, named.content)
                val namedBytes = payload(namedFile)
                openNamed(namedName, initial)
                tap("Photo 2")
                awaitPreview(Color.GREEN)
                tap("Timing")
                tap("Reverse")
                tap("Ping-pong")
                history("Undo")
                val baseline = initial.copy(photoDirection = GifPhotoDirection.REVERSE)
                await("acknowledged selected reverse timeline with Undo and Redo", 30_000) {
                    GifRootRecoveryStore.read(storage).draft?.capture?.let {
                        it.document == baseline &&
                            it.session.route == GifWorkspaceRoute.PHOTOS &&
                            it.session.photoTool == GifTool.TIMING && it.session.photoIndex == 1 &&
                            it.session.photoChromeVisible &&
                            it.session.identity?.project == named.project &&
                            it.session.history.undo.lastOrNull()?.document == initial &&
                            it.session.history.redo.singleOrNull()?.document ==
                                initial.copy(photoDirection = GifPhotoDirection.PING_PONG)
                    } ?: false
                }
                awaitPreview(Color.GREEN)
                await("exact durable baseline after preview and Timing settle", 24_000) {
                    val capture = GifRootRecoveryStore.read(storage).draft?.capture
                    capture?.document == baseline && capture.session.photoTool == GifTool.TIMING &&
                        capture.session.photoIndex == 1 && capture.session.photoChromeVisible &&
                        !pending.exists()
                }
                val old = GifRootRecoveryStore.read(storage)
                val oldCapture = requireNotNull(old.draft).capture
                val oldBytes = payload(checkpoint)
                val oldVersion = requireNotNull(old.version)
                assertEquals(oldVersion, digest(oldBytes))
                assertTrue(oldCapture.session.history.undo.isNotEmpty())
                assertTrue(oldCapture.session.history.redo.isNotEmpty())
                assertEquals(1, oldCapture.session.photoIndex)
                assertEquals(GifTool.TIMING, oldCapture.session.photoTool)
                assertEquals(baseline, current)
                val ownerId = requireNotNull(oldCapture.session.identity).ownerId
                val candidateDocument = baseline.copy(photoDirection = GifPhotoDirection.REVERSE_PING_PONG)
                val candidateRevision = oldCapture.revision + 1
                assertTrue((oldCapture.session.history.undo + oldCapture.session.history.redo)
                    .none { it.document == candidateDocument })
                assertEquals(0, picker.exportCount)
                assertNull(PendingExportJournal(folder).read(ExportWorkspace.GIF))

                GifRootPublishProbe.onVerifiedCandidate = probe@ { file ->
                    if (file.absoluteFile != checkpoint.absoluteFile) return@probe
                    val candidateBytes = payload(file)
                    val candidate = JSONObject(candidateBytes.toString(Charsets.UTF_8))
                    val active = candidate.getInt("active")
                    val doc = GifStore.decode(candidate.getJSONArray("recipes").getString(active))
                    if (candidate.getLong("revision") != candidateRevision || doc != candidateDocument)
                        return@probe
                    try {
                        check(candidate.getJSONArray("identity").getJSONObject(candidate.getInt("owner"))
                            .getString("id") == ownerId)
                        check(payload(previous).contentEquals(oldBytes)) { "The verified previous root changed." }
                        val candidateVersion = digest(candidateBytes)
                        check(candidateVersion != oldVersion)
                        val marker = JSONObject(payload(pending).toString(Charsets.UTF_8))
                        check(marker.getString("previous") == oldVersion)
                        check(marker.getString("next") == candidateVersion)
                        if (signaled.compareAndSet(false, true)) {
                            val record = JSONObject().put("schema", 1).put("phase", "candidate-held")
                                .put("mode", mode).put("pid", Process.myPid()).put("ownerId", ownerId)
                                .put("root", folder.name + "/gz_gif_last_root")
                                .put("oldVersion", oldVersion).put("candidateVersion", candidateVersion)
                                .put("oldRevision", oldCapture.revision).put("candidateRevision", candidateRevision)
                                .put("oldRoot", encode(oldBytes)).put("candidateRoot", encode(candidateBytes))
                                .put("namedName", namedName).put("namedBytes", encode(namedBytes))
                                .put("sources", sourceRecords)
                            // The shared publication monitor is held here. Only raw bounded files are read.
                            publicationHeld.set(mode == "seed")
                            writeReceipt(ready, record)
                            Log.i("GzRootPublish", "candidate-held pid=" + Process.myPid() +
                                " old=" + oldVersion + " candidate=" + candidateVersion)
                            entered.countDown()
                        }
                    } catch (failure: Throwable) {
                        probeFailure.compareAndSet(null, failure)
                        entered.countDown()
                        throw IOException("The native publication probe did not reach its required boundary.", failure)
                    }
                    if (mode == "seed") {
                        // This invocation cannot complete successfully. Only the external host may stop it.
                        release.await(120, TimeUnit.SECONDS)
                        publicationHeld.set(false)
                    }
                    throw IOException("Fixture stopped the verified native candidate before acknowledgement.")
                }
                tap("Reverse ping-pong")
                await("verified candidate reached the pre-commit probe", 30_000) { entered.count == 0L }
                probeFailure.get()?.let { throw AssertionError("Publication probe failed", it) }
                assertTrue(ready.isFile)
                receipt = JSONObject(payload(ready).toString(Charsets.UTF_8))
                assertEquals(candidateDocument, current)
                assertArrayEquals(namedBytes, payload(namedFile))
                assertSources(requireNotNull(receipt), sources)
                if (mode == "seed") {
                    phase = "live candidate awaiting external force-stop"
                    check(publicationHeld.get())
                    CountDownLatch(1).await(120, TimeUnit.SECONDS)
                    fail("The external host did not stop the live unpublished GIF process. " + diagnostics())
                }

                // Ordinary suites exercise the same pre-commit boundary through a real refused write.
                await("controlled failure restored previous bytes without acknowledging the candidate", 24_000) {
                    !pending.exists() && checkpoint.isFile && payload(checkpoint).contentEquals(oldBytes)
                }
                assertEquals(candidateDocument, current)
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
                GifRootPublishProbe.onVerifiedCandidate = null
                assertEquals(old, GifRootRecoveryStore.read(storage))
                rule.runOnIdle {
                    current = GifDocument()
                    retained = GifWorkspaceSession()
                    epoch.intValue++
                    mounted.value = true
                }
            }

            val recorded = requireNotNull(receipt)
            val expectedBytes = decode(recorded.getString("oldRoot"))
            val oracle = File(folder, "expected").apply { check(mkdir()) }
            val expected = try {
                File(oracle, "gz_gif_last_root").writeBytes(expectedBytes)
                val context = object : ContextWrapper(storage) { override fun getFilesDir(): File = oracle }
                GifRootRecoveryStore.read(context)
            } finally { check(oracle.deleteRecursively()) }
            assertEquals(recorded.getString("oldVersion"), expected.version)
            val capture = requireNotNull(expected.draft).capture
            val expectedOwner = requireNotNull(capture.session.identity)
            assertEquals(recorded.getString("ownerId"), expectedOwner.ownerId)
            assertEquals(recorded.getLong("oldRevision"), capture.revision)
            assertEquals(GifPhotoDirection.REVERSE, capture.document.photoDirection)
            assertEquals(listOf(270, 510, 390), requireNotNull(capture.document.photoTrack).frames.map { it.holdMs })
            assertEquals(1, capture.session.photoIndex)
            assertEquals(GifTool.TIMING, capture.session.photoTool)
            assertTrue(capture.session.history.undo.isNotEmpty())
            assertTrue(capture.session.history.redo.isNotEmpty())
            assertTrue((capture.session.history.undo + capture.session.history.redo).none {
                it.document.photoDirection == GifPhotoDirection.REVERSE_PING_PONG
            })
            assertArrayEquals(decode(recorded.getString("namedBytes")), payload(namedFile))
            val named = requireNotNull(GifStore.loadNamed(storage, namedName))
            assertEquals(namedName, named.project.name)
            assertEquals(expectedOwner.project, named.project)
            assertEquals(expectedOwner.savedDocument, named.content)
            assertSources(recorded, sources)

            option("Recover GIF project…")
            await("real recovery mounts the complete acknowledged owner and history", 30_000) {
                current == capture.document && retained == capture.session
            }
            awaitPreview(Color.GREEN)
            await("recovered root is exactly the prior acknowledged generation", 24_000) {
                GifRootRecoveryStore.read(storage) == expected
            }
            assertFalse(pending.exists())
            assertFalse(previous.exists())
            assertArrayEquals(expectedBytes, payload(checkpoint))
            val recoveredVersion = requireNotNull(GifRootRecoveryStore.read(storage).version)
            assertEquals(recorded.getString("oldVersion"), recoveredVersion)
            rule.runOnIdle {
                assertEquals(capture.document, current)
                assertEquals(capture.session, retained)
            }
            rule.onNodeWithText("Photo 2 hold: 510 ms", substring = false).performScrollTo().assertIsDisplayed()
            history("Redo")
            await("recovered Redo remains the acknowledged ping-pong edit", 24_000) {
                GifRootRecoveryStore.read(storage).draft?.capture?.document?.photoDirection == GifPhotoDirection.PING_PONG
            }
            history("Undo")
            await("recovered Undo restores the exact logical history", 24_000) {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == capture.document && it.session.history == capture.session.history &&
                        it.session.identity == expectedOwner && it.session.photoIndex == 1
                } ?: false
            }
            val beforeFresh = requireNotNull(GifRootRecoveryStore.read(storage).draft).capture
            tap("Repeat 2×…")
            lastAction = "enter four extra repeats"
            rule.onNode(hasSetTextAction()).performTextReplacement("4")
            tap("Apply repeats", scroll = false)
            val fresh = capture.document.copy(repeatCount = 4)
            await("fresh repeat edit has one durable history checkpoint", 24_000) {
                GifRootRecoveryStore.read(storage).draft?.capture?.let {
                    it.document == fresh && it.revision == beforeFresh.revision + 1 &&
                        it.session.history.undo.size == beforeFresh.session.history.undo.size + 1 &&
                        it.session.history.undo.last().document == beforeFresh.document &&
                        it.session.history.redo.isEmpty() && it.session.identity == expectedOwner
                } ?: false
            }
            history("Undo")
            await("fresh repeat edit can be undone after recovery", 24_000) {
                GifRootRecoveryStore.read(storage).draft?.capture?.document == capture.document
            }
            history("Redo")
            await("fresh repeat edit can be redone after recovery", 24_000) {
                GifRootRecoveryStore.read(storage).draft?.capture?.document == fresh
            }
            awaitPreview(Color.GREEN)
            val finalRoot = GifRootRecoveryStore.read(storage)
            val newRootVersion = requireNotNull(finalRoot.version)
            assertNotEquals(recorded.getString("oldVersion"), newRootVersion)
            assertNotEquals(recorded.getString("candidateVersion"), newRootVersion)
            assertEquals(fresh, finalRoot.draft?.capture?.document)
            assertEquals(expectedOwner, finalRoot.draft?.capture?.session?.identity)
            assertArrayEquals(decode(recorded.getString("namedBytes")), payload(namedFile))
            assertEquals(named, GifStore.loadNamed(storage, namedName))
            assertSources(recorded, sources)

            phase = "export the recovered reverse sequence"
            val sentinel = byteArrayOf(13, 33, 53, 73)
            destination = output(sentinel)
            val outputUri = requireNotNull(destination)
            option("Export GIF…")
            await("the real GIF destination picker launches once", 30_000) { picker.exportCount == 1 }
            assertArrayEquals(sentinel, bytes(outputUri))
            val journal = PendingExportJournal(folder)
            rule.runOnIdle { picker.deliver(outputUri) }
            await("actual GIF output is verified and its request retired", 45_000) {
                bytes(outputUri).startsWithGif() && journal.read(ExportWorkspace.GIF) == null
            }
            val encoded = bytes(outputUri)
            val structure = readGif(encoded)
            assertEquals(GifStructure(listOf(39, 51, 27), 4), structure)
            assertReverseAnimation(encoded)
            rule.runOnIdle {
                assertEquals(fresh, current)
                assertEquals(expectedOwner, retained.identity)
            }
            // Ordinary edit/history callbacks update the durable capture without republishing onSession.
            val afterExport = requireNotNull(GifRootRecoveryStore.read(storage).draft).capture
            assertEquals(fresh, afterExport.document)
            assertEquals(expectedOwner, afterExport.session.identity)
            assertEquals(finalRoot.draft?.capture?.session?.history, afterExport.session.history)
            assertEquals(named, GifStore.loadNamed(storage, namedName))
            assertArrayEquals(decode(recorded.getString("namedBytes")), payload(namedFile))
            assertSources(recorded, sources)
            assertNull(journal.read(ExportWorkspace.GIF))
            assertFalse(pending.exists())
            assertFalse(previous.exists())

            val result = JSONObject().put("schema", 1)
                .put("phase", if (mode == "resume") "resumed" else "ordinary-rollback")
                .put("seedPid", recorded.getInt("pid")).put("pid", Process.myPid())
                .put("oldVersion", recorded.getString("oldVersion"))
                .put("candidateVersion", recorded.getString("candidateVersion"))
                .put("recoveredVersion", recoveredVersion).put("newRootVersion", newRootVersion)
                .put("ownerId", expectedOwner.ownerId).put("outputSha256", digest(encoded))
                .put("outputBytes", encoded.size).put("delays", JSONArray(structure.delays))
                .put("repeats", structure.repeats).put("sourcesVerified", true)
                .put("namedVerified", true).put("historyVerified", true)
            writeReceipt(completed, result)
            Log.i("GzRootPublish", result.toString())
        } catch (failure: Throwable) {
            failure.addSuppressed(AssertionError(diagnostics()))
            bodyFailure = failure
            throw failure
        } finally {
            release.countDown()
            try {
                if (hasContent) {
                    rule.runOnIdle { mounted.value = false }
                    rule.waitForIdle()
                }
                GifRootPublishProbe.onVerifiedCandidate = null
                publicationHeld.set(false)
                destination?.let { resolver.delete(it, null, null) }
                if (mode != "seed" || !ready.isFile) {
                    check(sources.deleteRecursively())
                    check(folder.deleteRecursively())
                    if (external) {
                        ready.delete()
                        File(ready.path + ".new").delete()
                    }
                }
            } catch (cleanupFailure: Throwable) {
                val primary = bodyFailure ?: throw cleanupFailure
                primary.addSuppressed(cleanupFailure)
            } finally {
                GifRootPublishProbe.onVerifiedCandidate = null
            }
        }
    }

    private fun assertSources(receipt: JSONObject, folder: File) {
        val sources = receipt.getJSONArray("sources")
        assertEquals(3, sources.length())
        for (index in 0 until sources.length()) {
            val item = sources.getJSONObject(index)
            val name = item.getString("name")
            require(name in listOf("red.png", "green.png", "blue.png"))
            val expected = decode(item.getString("payload"))
            assertEquals(item.getInt("bytes"), expected.size)
            assertEquals(item.getString("sha256"), digest(expected))
            assertArrayEquals(name, expected, payload(File(folder, name)))
            assertArrayEquals(name, expected, bytes(Uri.parse(item.getString("uri"))))
        }
    }

    @Suppress("DEPRECATION")
    private fun assertReverseAnimation(bytes: ByteArray) {
        val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
        assertEquals(1_170, movie.duration())
        assertEquals(320, movie.width())
        assertEquals(320, movie.height())
        val bitmap = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            for ((time, color) in listOf(195 to Color.BLUE, 645 to Color.GREEN, 1_035 to Color.RED)) {
                bitmap.eraseColor(Color.TRANSPARENT)
                movie.setTime(time)
                movie.draw(canvas, 0f, 0f)
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                assertTrue("Every recovered source pixel at $time ms", pixels.all { it == color })
            }
        } finally { bitmap.recycle() }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun output(payload: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, UUID.randomUUID().toString().take(8) + "-root.gif")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/gif")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(payload) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun bytes(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun payload(file: File): ByteArray {
        check(file.isFile && file.length() in 1L..262_144L) { "Invalid fixture payload: " + file.name }
        return file.readBytes()
    }

    private fun digest(bytes: ByteArray): String = NamedProjectIdentity.version(bytes)
    private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    private fun decode(value: String): ByteArray = Base64.getDecoder().decode(value)

    private fun writeReceipt(file: File, value: JSONObject) {
        val temporary = File(file.path + ".new")
        FileOutputStream(temporary).use { stream ->
            stream.write(value.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        check(temporary.renameTo(file)) { "Could not publish fixture receipt " + file.name }
    }

    private fun await(label: String, timeout: Long = 24_000, condition: () -> Boolean) {
        phase = label
        try { rule.waitUntil(label, timeout) { condition() } }
        catch (failure: Throwable) {
            failure.addSuppressed(AssertionError(diagnostics()))
            throw failure
        }
    }

    private fun diagnostics(): String {
        val file = rootFile
        val raw = runCatching {
            file?.takeIf { it.isFile && it.length() in 1L..262_144L }?.readText()?.let(::JSONObject)
        }.getOrNull()
        val files = file?.parentFile?.listFiles()?.filter {
            it.name.startsWith("gz_gif_last_root")
        }?.map { it.name + ":" + it.length() }?.sorted().orEmpty()
        return "phase=" + phase + "; lastAction=" + lastAction + "; pid=" + Process.myPid() +
            "; owner=" + retained.identity?.ownerId + "; revision=" + retained.contentRevision +
            "; direction=" + current.photoDirection + "; repeats=" + current.repeatCount +
            "; selected=" + retained.photoIndex + "; tool=" + retained.photoTool +
            "; undo=" + retained.history.undo.size + "; redo=" + retained.history.redo.size +
            "; held=" + publicationHeld.get() + "; rawRevision=" + raw?.optLong("revision", -1) +
            "; nativeFiles=" + files
    }

    private fun tap(label: String, scroll: Boolean = true) {
        lastAction = "tap " + label
        val action = hasText(label, substring = false) and hasClickAction() and isEnabled()
        await("enabled control " + label, 15_000) { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
        val node = rule.onNode(action)
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    private fun option(label: String) {
        tap("Options", scroll = false)
        tap(label, scroll = false)
    }

    private fun history(label: String) {
        lastAction = "history " + label
        val action = hasContentDescription(label, substring = false) and hasClickAction() and isEnabled()
        await("enabled history " + label, 15_000) { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
        rule.onNode(action).performClick()
    }

    private fun openNamed(name: String, expected: GifDocument) {
        option("Open project…")
        tap(name)
        await("named project " + name, 20_000) {
            current == expected && retained.identity?.project?.name == name
        }
        await("the mounted Photos tool is ready", 15_000) {
            rule.onAllNodes(hasText("Photos", substring = false) and hasClickAction() and isEnabled())
                .fetchSemanticsNodes().size == 1
        }
    }

    private fun awaitPreview(color: Int) {
        val preview = rule.onNodeWithContentDescription("Animated GIF frame preview", substring = false)
        await("actual selected-photo preview", 24_000) {
            rule.onAllNodesWithContentDescription("Animated GIF frame preview", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
        fun tapCanvas() = preview.performTouchInput { click(Offset(width / 2f, height * .32f)) }
        tapCanvas()
        rule.onNodeWithTag("workspace-options").assertDoesNotExist()
        try {
            await("selected-photo preview has expected pixels", 24_000) {
                val bitmap = preview.captureToImage().asAndroidBitmap()
                try { bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) == color }
                finally { bitmap.recycle() }
            }
        } finally {
            tapCanvas()
            rule.onNodeWithTag("workspace-options").assertIsDisplayed()
        }
    }

    private class ExportPicker : ActivityResultRegistryOwner {
        @Volatile private var exportCode: Int? = null
        @Volatile var exportCount: Int = 0
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                exportCode = requestCode
                exportCount++
            }
        }
        fun deliver(uri: Uri) {
            check(activityResultRegistry.dispatchResult(requireNotNull(exportCode),
                Activity.RESULT_OK, Intent().setData(uri)))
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

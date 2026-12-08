package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageExportDestination
import com.greenezone.gzphotoeditor.editor.CollageExportStages
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.ExportDocumentIdentity
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.inspectExportDocument
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageExportStageProcessTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver
    private val journal get() = PendingExportJournal(target.filesDir)
    private val stages get() = CollageExportStages(target.filesDir, journal)
    private val marker get() = File(target.filesDir, "collage-export-process-receipt.json")

    @Test fun verifiesFrozenCollageExportAcrossProcessStop() {
        when (val phase = InstrumentationRegistry.getArguments().getString("processPhase")) {
            null -> verifyRetryKeepsTheFrozenRecipe()
            "seed" -> seed()
            "reopen" -> reopen()
            else -> error("Unknown Collage process phase: $phase")
        }
    }

    private fun verifyRetryKeepsTheFrozenRecipe() {
        val sourceRoot = File(target.filesDir, "collage-package-sources-v1")
        check(sourceRoot.isDirectory || sourceRoot.mkdirs())
        val folder = Files.createTempDirectory(sourceRoot.toPath(), "collage-export-journal-").toFile()
        try {
            val store = PendingExportJournal(folder)
            val originalBytes = png(Color.BLUE)
            val original = File(folder, "original.png").apply { writeBytes(originalBytes) }
            val source = FileProvider.getUriForFile(target, target.packageName + ".nativework", original)
            val frozen = PendingImageRecipe(ExportSettings(format = ImageExportFormat.PNG),
                CollageStore.encode(CollageDocument(listOf(CollagePhoto(source.toString()))))).encode()
            val initial = store.begin(ExportWorkspace.COLLAGE, "image/png", "Collage.png", frozen)
            val blockedStage = requireNotNull(store.claim(initial, FAILED_PROVIDER))
            val stageStore = CollageExportStages(folder, store)
            val expected = png(Color.RED)

            // Fail midway through encoding the private stage before any destination bytes can be exposed.
            val noSpace = assertThrows(IOException::class.java) {
                stageStore.write(blockedStage, 32, 32, {}) {
                    it.write(expected, 0, 12)
                    it.flush()
                    throw IOException("Private stage write failed.", ErrnoException("write", OsConstants.ENOSPC))
                }
            }
            assertEquals(OsConstants.ENOSPC, (noSpace.cause as ErrnoException).errno)
            assertNull(stageStore.read(blockedStage) {})
            assertTrue(File(folder, "pending-collage-stages").listFiles()?.isEmpty() == true)
            assertEquals(PendingExportPhase.PREPARING, store.read(ExportWorkspace.COLLAGE)?.phase)
            val noSpaceAttempt = requireNotNull(store.failed(blockedStage))
            assertEquals(PendingExportPhase.RETRY, noSpaceAttempt.phase)
            val afterStorage = store.retry(noSpaceAttempt)
            assertEquals(frozen, afterStorage.recipe)
            assertEquals(blockedStage.stageKey, afterStorage.stageKey)
            assertTrue(afterStorage.uncertainDestinations.isEmpty())

            val claimed = requireNotNull(store.claim(afterStorage, FAILED_PROVIDER))
            val stage = stageStore.write(claimed, 32, 32, {}) {
                it.write(expected)
                true
            }
            val unconfirmed = ByteArrayOutputStream()
            val failure = runCatching {
                stageStore.publishToDestination(claimed, stage, { unconfirmed }, { null }, {})
            }.exceptionOrNull()
            assertTrue(failure is IOException && failure.message?.contains("could not be reopened") == true)
            assertArrayEquals(expected, unconfirmed.toByteArray())
            val failed = requireNotNull(store.failed(claimed))
            assertEquals(PendingExportPhase.DESTINATION_UNCERTAIN, failed.phase)
            val retry = PendingExportJournal(folder).retry(failed)
            assertEquals(failed.stageKey, retry.stageId)
            assertEquals(frozen, retry.recipe)
            assertEquals(failed.nativeOwnerId ?: failed.id, retry.nativeOwnerId)
            assertNull(retry.destination)
            assertEquals(listOf(FAILED_PROVIDER.toString()), retry.uncertainDestinations)
            assertEquals(retry, PendingExportJournal(folder).read(ExportWorkspace.COLLAGE))
            assertNull(store.claim(failed, FAILED_PROVIDER))
            val retained = requireNotNull(stageStore.read(retry) {})
            assertEquals(stage.sha256, retained.sha256)
            assertArrayEquals(expected, retained.file.readBytes())

            val partialFile = File(folder, "partial.png")
            val partialUri = FileProvider.getUriForFile(target, target.packageName + ".nativework", partialFile)
            val partialAttempt = requireNotNull(store.claim(retry, partialUri))
            val prefixLength = expected.size / 2
            var triedReadback = false
            val interrupted = assertThrows(IOException::class.java) {
                stageStore.publishToDestination(partialAttempt, retained, openDestination = {
                    object : FilterOutputStream(partialFile.outputStream()) {
                        override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            out.write(bytes, offset, minOf(prefixLength, length))
                            throw IOException("Provider interrupted the write.")
                        }
                    }
                }, openReadback = {
                    triedReadback = true
                    partialFile.inputStream()
                }, checkActive = {})
            }
            assertEquals("Provider interrupted the write.", interrupted.message)
            assertFalse(triedReadback)
            assertArrayEquals(expected.copyOf(prefixLength), partialFile.readBytes())
            val partialFailure = requireNotNull(store.failed(partialAttempt))
            assertEquals(PendingExportPhase.DESTINATION_UNCERTAIN, partialFailure.phase)
            val afterPartial = store.retry(partialFailure)
            assertEquals(listOf(FAILED_PROVIDER.toString(), partialUri.toString()), afterPartial.uncertainDestinations)
            val partialIdentity = inspectExportDocument(resolver, partialUri)
            assertNotNull(partialIdentity.fileKey)
            assertEquals("Choose a different destination. The earlier collage export may be incomplete.",
                CollageExportDestination(partialIdentity, emptyList(), listOf(partialIdentity)).initialRefusal())
            assertEquals(retained.sha256, requireNotNull(stageStore.read(afterPartial) {}).sha256)

            // Exercise the actual writer check with no comparable read identity for the picked URI.
            val alias = source.buildUpon().appendQueryParameter("displayName", "Collage.png").build()
            assertNotEquals(source, alias)
            val sourceIdentity = inspectExportDocument(resolver, source)
            assertNotNull(sourceIdentity.fileKey)
            assertEquals(sourceIdentity.fileKey, inspectExportDocument(resolver, alias).fileKey)
            val guarded = CollageExportDestination(
                ExportDocumentIdentity(alias, alias, null), listOf(sourceIdentity), emptyList()
            )
            assertNull(guarded.initialRefusal())
            val protected = requireNotNull(store.claim(afterPartial, alias))
            val refused = runCatching { stageStore.publishToDestination(protected, retained, resolver, guarded, {}) }
                .exceptionOrNull()
            assertTrue(refused is IOException && refused.message == "Export destination cannot overwrite a source photo.")
            assertEquals(PendingExportPhase.PREPARING, store.read(ExportWorkspace.COLLAGE)?.phase)
            assertArrayEquals(originalBytes, original.readBytes())
            val refusedAttempt = requireNotNull(store.failed(protected))
            assertEquals(PendingExportPhase.RETRY, refusedAttempt.phase)
            val safeRetry = store.retry(refusedAttempt)
            assertEquals(afterPartial.uncertainDestinations, safeRetry.uncertainDestinations)
            val safeStage = requireNotNull(stageStore.read(safeRetry) {})
            assertEquals(retained.sha256, safeStage.sha256)
            assertArrayEquals(expected, safeStage.file.readBytes())

            val output = File(folder, "confirmed.png").apply { writeBytes(ByteArray(expected.size + 64)) }
            val outputUri = FileProvider.getUriForFile(target, target.packageName + ".nativework", output)
            val destination = CollageExportDestination(
                inspectExportDocument(resolver, outputUri), listOf(sourceIdentity), emptyList()
            )
            val confirmed = requireNotNull(store.claim(safeRetry, outputUri))
            stageStore.publishToDestination(confirmed, safeStage, resolver, destination, {})
            assertArrayEquals(expected, output.readBytes())
            assertArrayEquals(originalBytes, original.readBytes())
            assertNull(store.read(ExportWorkspace.COLLAGE))
            assertFalse(retained.file.exists())
            assertArrayEquals(expected.copyOf(prefixLength), partialFile.readBytes())
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun seed() {
        assertFalse(marker.exists())
        assertNull(journal.read(ExportWorkspace.COLLAGE))
        val left = publish("left", png(Color.RED))
        val right = publish("right", png(Color.GREEN))
        var retained = false
        var ownerId: String? = null
        try {
            val originals = listOf(bytes(left), bytes(right))
            assertTrue(CollageStore.save(target, PROJECT, CollageDocument(listOf(
                photo(left, originals[0]), photo(right, originals[1])
            ))))
            val picker = Picker()
            withHost(picker) {
                compose.onNodeWithContentDescription("Choose editing workspace", substring = false)
                    .performTouchInput { click(center) }
                tap("Collage maker")
                option("Open project…")
                tap(PROJECT, scroll = true)
                compose.onNode(hasText("Open", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                waitForPreview()
                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                val pending = awaitPicker(picker)
                assertEquals(PendingExportPhase.PICKING, pending.phase)
                ownerId = pending.nativeOwnerId ?: pending.id
                compose.runOnIdle { picker.deliver(FAILED_PROVIDER) }
                waitText("Retry export")
                val prior = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
                assertEquals(pending.id, prior.id)
                assertEquals(PendingExportPhase.DESTINATION_UNCERTAIN, prior.phase)
                assertEquals(FAILED_PROVIDER.toString(), prior.destination)
                val stage = requireNotNull(stages.read(prior) {})
                val frozen = stage.file.readBytes()
                assertEquals(frozen.size.toLong(), stage.bytes)
                assertEquals(sha(frozen), stage.sha256)
                assertPixels(frozen)
                assertArrayEquals(originals[0], bytes(left))
                assertArrayEquals(originals[1], bytes(right))
                val proof = JSONObject().put("pid", Process.myPid()).put("id", prior.id)
                    .put("owner", requireNotNull(ownerId))
                    .put("stage", prior.stageKey).put("bytes", frozen.size).put("sha", sha(frozen))
                    .put("recipeSha", sha(prior.recipe.toByteArray(Charsets.UTF_8)))
                    .put("left", left.toString()).put("right", right.toString())
                    .put("leftSha", sha(originals[0])).put("rightSha", sha(originals[1]))
                FileOutputStream(marker).use { out ->
                    out.write(proof.toString().toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                Log.i(TAG, "seed pid=${Process.myPid()} request=${prior.id} stageSha=${stage.sha256} bytes=${stage.bytes} destinationUncertain=true")
            }
            retained = true
        } finally {
            if (!retained) finishFixture(left, right, ownerId)
        }
    }

    private fun reopen() {
        val proof = JSONObject(marker.readText(Charsets.UTF_8))
        val pid = Process.myPid()
        val seedPid = proof.getInt("pid")
        val ownerId = proof.getString("owner")
        assertNotEquals(seedPid, pid)
        val left = Uri.parse(proof.getString("left"))
        val right = Uri.parse(proof.getString("right"))
        val destination = publish("destination", png(Color.MAGENTA))
        try {
            val prior = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
            assertEquals(proof.getString("id"), prior.id)
            assertEquals(ownerId, prior.nativeOwnerId ?: prior.id)
            assertEquals(proof.getString("stage"), prior.stageKey)
            assertEquals(PendingExportPhase.DESTINATION_UNCERTAIN, prior.phase)
            assertEquals(proof.getString("leftSha"), sha(bytes(left)))
            assertEquals(proof.getString("rightSha"), sha(bytes(right)))
            assertEquals(proof.getString("recipeSha"), sha(prior.recipe.toByteArray(Charsets.UTF_8)))
            val stage = requireNotNull(stages.read(prior) {})
            val frozen = stage.file.readBytes()
            assertEquals(proof.getInt("bytes"), frozen.size)
            assertEquals(proof.getString("sha"), sha(frozen))
            val named = requireNotNull(CollageStore.loadNamed(target, PROJECT))
            val sentinel = bytes(destination)
            val picker = Picker()
            withHost(picker) {
                waitText("Retry export")
                waitForPreview()
                assertTrue(picker.calls.isEmpty())
                assertEquals(prior, journal.read(ExportWorkspace.COLLAGE))
                assertArrayEquals(sentinel, bytes(destination))
                // Change one disposable provider item after the stage is verified.
                // A fresh render cannot supply this previously verified red tile.
                val changed = png(Color.BLUE)
                requireNotNull(resolver.openOutputStream(left, "wt")).use { it.write(changed) }
                tap("Retry export")
                val retry = awaitPicker(picker)
                assertNotEquals(prior.id, retry.id)
                assertEquals(prior.stageKey, retry.stageId)
                assertEquals(prior.recipe, retry.recipe)
                assertEquals(prior.nativeOwnerId ?: prior.id, retry.nativeOwnerId)
                assertNull(retry.destination)
                assertArrayEquals(frozen, requireNotNull(stages.read(retry) {}).file.readBytes())
                assertArrayEquals(sentinel, bytes(destination))
                try {
                    compose.runOnIdle {
                        assertTrue("The fresh picker result needs a mounted callback", picker.deliver(destination))
                    }
                    waitText("Collage saved", substring = true)
                } finally {
                    logRetryOutcome(destination, stage.file)
                }
                val exported = bytes(destination)
                assertArrayEquals(frozen, exported)
                assertPixels(exported)
                assertArrayEquals(changed, bytes(left))
                assertEquals(proof.getString("rightSha"), sha(bytes(right)))
                assertEquals(named, CollageStore.loadNamed(target, PROJECT))
                assertNull(journal.read(ExportWorkspace.COLLAGE))
                assertFalse(stage.file.parentFile!!.exists())
                Log.i(TAG, "reopen seedPid=$seedPid pid=$pid request=${retry.id} stageSha=${sha(exported)}" +
                    " sameStageBytes=true changedProviderKept=true freshPicker=true cleanup=true")
            }
        } finally {
            resolver.delete(destination, null, null)
            finishFixture(left, right, ownerId)
        }
    }

    private fun withHost(picker: Picker, scenario: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { host ->
                host.setContent {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(recoverStandaloneRegular = true)
                        }
                    }
                }
            }
            scenario()
        }
    }

    private fun finishFixture(left: Uri, right: Uri, ownerId: String?) {
        if (ownerId != null) {
            for (slot in CollageRootRecoveryStore.Slot.entries) {
                val snapshot = CollageRootRecoveryStore.read(target, slot)
                if (snapshot.draft?.session?.documentId == ownerId) {
                    checkNotNull(CollageRootRecoveryStore.discardOwned(target, ownerId, snapshot.version, slot))
                }
            }
            journal.read(ExportWorkspace.COLLAGE)
                ?.takeIf { (it.nativeOwnerId ?: it.id) == ownerId }
                ?.let { if (journal.discard(it)) stages.delete(it) }
        }
        CollageStore.delete(target, PROJECT)
        resolver.delete(left, null, null)
        resolver.delete(right, null, null)
        marker.delete()
    }

    private fun awaitPicker(picker: Picker): PendingExport {
        compose.waitUntil(25_000) { picker.calls.size == 1 }
        return requireNotNull(journal.read(ExportWorkspace.COLLAGE))
    }

    private fun option(label: String) {
        tap("Options")
        tap(label, scroll = true)
    }

    private fun tap(label: String, scroll: Boolean = false) {
        val node = compose.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForPreview() {
        compose.waitUntil(25_000) {
            compose.onAllNodesWithContentDescription("Photo collage preview", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun logRetryOutcome(destination: Uri, stagedFile: File) {
        runCatching {
            val pending = journal.read(ExportWorkspace.COLLAGE)
            val output = runCatching { bytes(destination) }.getOrNull()
            val messages = compose.onAllNodes(
                hasText("export", substring = true, ignoreCase = true) or
                    hasText("Collage ", substring = true) or hasText("inaccessible", substring = true)
            ).fetchSemanticsNodes().flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            }.distinct().joinToString(" | ").replace('\n', ' ').take(600)
            Log.i(TAG, "retry outcome phase=${pending?.phase} stageExists=${stagedFile.isFile}" +
                " destinationBytes=${output?.size} destinationSha=${output?.let(::sha)} messages=$messages")
        }.onFailure { error -> Log.w(TAG, "Retry outcome evidence unavailable", error) }
    }

    private fun assertPixels(png: ByteArray) {
        val image = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        try {
            assertEquals(Color.RED, image.getPixel(image.width / 4, image.height / 2))
            assertEquals(Color.GREEN, image.getPixel(image.width * 3 / 4, image.height / 2))
        } finally {
            image.recycle()
        }
    }

    private fun photo(uri: Uri, png: ByteArray) = CollagePhoto(
        uri.toString(), sourceIdentity = ProMaskSourceRef(sha(png), png.size.toLong(), ProPixelSize(32, 32))
    )

    private fun publish(name: String, png: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-collage-export-$name-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(png) }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun png(color: Int): ByteArray {
        val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        return try {
            image.eraseColor(color)
            ByteArrayOutputStream().use { stream ->
                check(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
                stream.toByteArray()
            }
        } finally {
            image.recycle()
        }
    }

    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private class Picker : ActivityResultRegistryOwner {
        val calls = CopyOnWriteArrayList<Int>()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                check(input.action == Intent.ACTION_CREATE_DOCUMENT && input.type == "image/png")
                calls += requestCode
            }
        }

        fun deliver(uri: Uri) = activityResultRegistry.dispatchResult(calls.single(), Activity.RESULT_OK, Intent().setData(uri))
    }

    private companion object {
        const val PROJECT = "Cold collage export fixture"
        const val TAG = "GzCollageExportProcess"
        val FAILED_PROVIDER: Uri = Uri.parse("content://com.greenezone.gztest.absentcollageprovider/output")
    }
}

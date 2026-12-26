package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.isCheckpointReadyFor
import com.greenezone.gzphotoeditor.ui.nativeOwnerKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32

@RunWith(AndroidJUnit4::class)
class AndroidProEmbeddedProjectTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val size = ProPixelSize(64, 64)
    private val lowerId = "10000000-0000-4000-8000-000000000011"
    private val upperId = "10000000-0000-4000-8000-000000000012"
    private val resetId = "10000000-0000-4000-8000-000000000013"
    private val groupId = "10000000-0000-4000-8000-000000000014"

    private class Work(current: ProDocument, reset: ProDocument) {
        val document = mutableStateOf(current)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true, entryDocument = current,
            resetDocument = reset, selectedLayer = 1))
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        var import: Uri? = null
        var destination: Uri? = null
        var opens = 0
        var packages = 0
    }

    @Test fun mountedPackageRetriesFreshDestinationAndReopensWithNoExternalOriginals() {
        val phase = InstrumentationRegistry.getArguments().getString("embeddedProProcessPhase")
        require(phase == null || phase == "seed" || phase == "reopen")
        if (phase == "reopen") {
            reopenInNewProcess()
            return
        }
        if (phase == "seed") {
            for (file in listOf(processReceipt(), processProof())) {
                assertNoPublication(file)
                check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            }
        }
        val journal = PendingExportJournal(context.filesDir)
        assertRawExportClear()
        assertNull(journal.read(ExportWorkspace.PRO))
        val transfer = ProOraExportTransfer(context)
        val name = "Portable Pro " + System.nanoTime().toString().takeLast(10).padStart(10, '0')
        val owned = mutableListOf<Uri>()
        var firstBatch: String? = null
        var finalBatch: String? = null
        var receiverRef: NamedProjectRef? = null
        var finalRef: NamedProjectRef? = null
        var finalCustody: JSONObject? = null
        var host: PackageMount? = null
        var failure: Throwable? = null
        try {
            val red = png { _, _ -> Color.RED }
            val blue = png { _, _ -> Color.BLUE }
            val source = media(owned, "original.png", "image/png", red)
            val retired = media(owned, "reset.png", "image/png", blue)
            val artColor = 0xff000000.toInt() or (UUID.randomUUID().hashCode() and 0x00ffffff)
            val artBytes = png { x, y -> if (x < 24 && y < 24) artColor else Color.TRANSPARENT }
            val artUri = media(owned, "sticker.png", "image/png", artBytes)
            val stickers = RegularCustomStickerStore(context)
            val choice = stickers.prepare(artUri) {}.use { prepared ->
                val original = File(context.filesDir, "regular-custom-stickers-v1/" + prepared.choice.sha256 + ".art")
                assertFalse(original.exists())
                stickers.retain(prepared) {}
                prepared.choice
            }
            val sticker = StickerOverlay(UUID.randomUUID(), choice.ref, choice.sha256, x = .125f, y = .125f,
                width = .18f, height = .18f)
            val fingerprint = ProMaskSourceRef(NativeWorkFiles.digest(red), red.size.toLong(), size)
            val lower = image(source, lowerId).copy(edits = EditDocument(
                creative = CreativeDocument(stickers = listOf(sticker))))
            val bound = image(source, upperId)
            val effect = ProEffectInstance("30000000-0000-4000-8000-000000000021", ProPixelEffect.INVERT,
                brightnessRange = ProEffectBrightnessRange(40, 100, 0))
            val upper = bound.copy(
                effectStack = ProEffectStack(requireNotNull(bound.effectOwner()), listOf(effect)),
                paintedMask = ProPaintedMask("30000000-0000-4000-8000-000000000031", upperId,
                    requireNotNull(bound.nativePlacementId), fingerprint, ProMaskCoverage(listOf(
                        ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .10f, 0),
                        ProMaskStroke(listOf(ProMaskPoint(.75f, .5f)), .10f, 0, opacityPercent = 50)
                    )))
            )
            val current = ProDocument(listOf(lower, upper), background = ProBackground.TRANSPARENT, canvasSize = size)
                .withLayerTree(ProLayerTree(listOf(ProLayerNode.Group(groupId, "Custodied layers",
                    listOf(ProLayerNode.Layer(lowerId), ProLayerNode.Layer(upperId))))))
            val reset = ProDocument(listOf(image(retired, resetId)), background = ProBackground.TRANSPARENT,
                canvasSize = size)
            val destination = media(owned, "work.gzpropack", "application/octet-stream", byteArrayOf())
            val occupied = media(owned, "occupied.gzpropack", "application/octet-stream", byteArrayOf(3, 4, 5))
            val output = media(owned, "final.png", "image/png", byteArrayOf(7, 8))
            val work = Work(current, reset)
            work.destination = source
            var active = PackageMount()
            host = active
            mount(work, active)
            active.awaitCheckpoint(work)

            active.option("Export Pro package…")
            active.waitText("Export Pro project package")
            rule.onNodeWithTag("pro-project-package-review").assertIsDisplayed()
            assertEquals(current, rule.runOnIdle { work.document.value })
            active.touch("Choose destination…")
            active.waitText("Resume export")
            active.waitText("Export cannot overwrite an original image.", substring = true)
            val originalRetry = requireNotNull(journal.read(ExportWorkspace.PRO))
            assertEquals(PendingExportPhase.RETRY, originalRetry.phase)
            val prepared = requireNotNull(ProOraPreparedExport.decode(originalRetry))
            assertEquals(EmbeddedProProjectFile.MIME, originalRetry.mime)
            val exactStage = transfer.verify(prepared.stage).readBytes()
            assertArrayEquals(red, read(source))
            assertArrayEquals(blue, read(retired))
            assertEquals(current, PendingProExportRecipe.recoverProject(originalRetry)?.document)

            rule.runOnIdle { work.destination = occupied }
            active.touch("Retry export")
            active.waitText("Choose a new, empty document", substring = true)
            assertArrayEquals(byteArrayOf(3, 4, 5), read(occupied))
            val stillPending = requireNotNull(journal.read(ExportWorkspace.PRO))
            val stillPrepared = requireNotNull(ProOraPreparedExport.decode(stillPending))
            assertEquals(prepared.stage, stillPrepared.stage)
            assertArrayEquals(exactStage, transfer.verify(stillPrepared.stage).readBytes())

            rule.runOnIdle { work.destination = destination }
            active.touch("Retry export")
            active.waitText("Pro project package exported.", substring = true)
            assertArrayEquals(exactStage, read(destination))
            assertNull(journal.read(ExportWorkspace.PRO))
            assertTrue(runCatching { transfer.verify(prepared.stage) }.isFailure)
            assertEquals(3, rule.runOnIdle { work.packages })
            assertEquals(current, rule.runOnIdle { work.document.value })

            val receiverArchiveBytes = ByteArrayOutputStream().also {
                EmbeddedProProjectFile.write(context, ProStore.SavedProject(current, reset), lowerId, it) {}
            }.toByteArray()
            assertFalse(exactStage.contentEquals(receiverArchiveBytes))
            val receiverArchive = media(owned, "receiver.gzpropack", "application/octet-stream", receiverArchiveBytes)
            val malformedBytes = exactStage.copyOf().apply {
                this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
            }
            val malformed = media(owned, "broken.gzpropack", "application/octet-stream", malformedBytes)
            rule.runOnUiThread { work.import = receiverArchive }
            active.option("Open Pro package…")
            active.waitText("Pro project package opened.")
            val (receiver, receiverSession) = active.awaitCheckpoint(work) { _, it ->
                it.selectedLayer == 0 && it.saveTarget.savedRef == null && work.opens == 1
            }
            val receiverReset = requireNotNull(receiverSession.resetDocument)
            assertEquals(current.copy(layers = current.layers.map {
                it.copy(uri = receiver.layers.first().uri)
            }), receiver)
            assertEquals(reset.copy(layers = reset.layers.map {
                it.copy(uri = receiverReset.layers.single().uri)
            }), receiverReset)
            val earlier = rawPackage(receiver, receiverReset, fingerprint.sha256,
                NativeWorkFiles.digest(blue), choice.sha256)
            firstBatch = earlier
            val receiverName = name.replace("Portable", "Receiver")
            active.option("Save project")
            val receiverField = rule.onNode(hasSetTextAction())
            active.await("receiver project name") { receiverField.isDisplayed() }
            receiverField.performTextReplacement(receiverName)
            receiverField.assertTextContains(receiverName, substring = false)
            active.touch("Save")
            val (savedReceiver, acknowledged) = active.awaitCheckpoint(work) { _, it ->
                it.saveTarget.savedRef?.name == receiverName
            }
            assertSame(receiver, savedReceiver)
            val receiverSaved = requireNotNull(acknowledged.saveTarget.savedRef)
            receiverRef = receiverSaved
            val receiverPayload = rawNamed(receiverSaved.name, receiverSaved.id, receiverSaved.version)
            assertArrayEquals(ProStore.encodeProject(receiver, receiverReset), receiverPayload)

            rule.onNodeWithTag("workspace-tools").assertIsEnabled().performTouchInput { click(center) }
            active.touch("Layers", scroll = true)
            val upperLayer = rule.onNodeWithTag("pro-layer-1")
            upperLayer.performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
            active.awaitCheckpoint(work) { _, it -> it.selectedLayer == 1 }
            val visibility = rule.onNodeWithTag("pro-layer-visibility-1")
            visibility.performScrollTo().assertIsEnabled().performTouchInput { click(center) }
            val (dirty, dirtySession) = active.awaitCheckpoint(work) { document, session ->
                !document.layers[1].visible && session.history.undo.size == acknowledged.history.undo.size + 1
            }
            assertEquals(receiver.copy(layers = listOf(receiver.layers[0], receiver.layers[1].copy(visible = false))), dirty)
            assertEquals(receiverSaved, dirtySession.saveTarget.savedRef)
            assertEquals(1, dirtySession.selectedLayer)
            assertEquals(receiver, dirtySession.history.undo.last().document)
            assertEquals(receiverReset, dirtySession.resetDocument)
            val currentLease = dirty.layers.first().uri
            val resetLease = receiverReset.layers.single().uri
            val localArtwork = File(context.filesDir, "regular-custom-stickers-v1/" + choice.sha256 + ".art")
            val existingBatches = packageBatches()
            val tryCount = rule.runOnUiThread { work.opens }
            fun assertReceiver() {
                val (mountedDocument, mountedSession) = active.awaitCheckpoint(work)
                assertSame(dirty, mountedDocument)
                assertEquals(dirtySession.selectedLayer, mountedSession.selectedLayer)
                assertEquals(dirtySession.ownerId, mountedSession.ownerId)
                assertEquals(dirtySession.contentRevision, mountedSession.contentRevision)
                assertEquals(dirtySession.sourceRevision, mountedSession.sourceRevision)
                assertEquals(dirtySession.checkpointBinding, mountedSession.checkpointBinding)
                assertEquals(dirtySession.history, mountedSession.history)
                assertEquals(dirtySession.saveTarget, mountedSession.saveTarget)
                assertEquals(dirtySession.entryDocument, mountedSession.entryDocument)
                assertEquals(dirtySession.baselines, mountedSession.baselines)
                assertEquals(dirtySession.resetDocument, mountedSession.resetDocument)
                assertArrayEquals(receiverPayload, rawNamed(receiverSaved.name, receiverSaved.id, receiverSaved.version))
                assertEquals(earlier, rawPackage(receiver, receiverReset, fingerprint.sha256,
                    NativeWorkFiles.digest(blue), choice.sha256))
                assertArrayEquals(red, read(Uri.parse(currentLease)))
                assertArrayEquals(blue, read(Uri.parse(resetLease)))
                assertEquals(existingBatches, packageBatches())
                assertArrayEquals(red, read(source))
                assertArrayEquals(blue, read(retired))
                assertArrayEquals(artBytes, read(artUri))
                assertArrayEquals(artBytes, localArtwork.readBytes())
                assertArrayEquals(receiverArchiveBytes, read(receiverArchive))
                assertArrayEquals(exactStage, read(destination))
                assertArrayEquals(malformedBytes, read(malformed))
            }
            rule.runOnUiThread { work.import = malformed }
            active.option("Open Pro package…")
            active.waitText("Unsaved Pro changes")
            active.touch("Cancel")
            active.await("Cancel retains the receiver") {
                rule.onAllNodesWithText("Unsaved Pro changes").fetchSemanticsNodes().isEmpty()
            }
            assertEquals(tryCount, rule.runOnUiThread { work.opens })
            assertReceiver()

            active.option("Open Pro package…")
            active.waitText("Unsaved Pro changes")
            active.touch("Discard")
            active.waitText("A Pro package asset failed its checksum. Current work kept.")
            assertEquals(tryCount + 1, rule.runOnUiThread { work.opens })
            assertReceiver()
            rule.runOnUiThread { work.import = destination }
            active.option("Open Pro package…")
            active.waitText("Unsaved Pro changes")
            active.touch("Discard")
            active.waitText("Pro project package opened.")
            val (installed, installedSession) = active.awaitCheckpoint(work) { _, it ->
                it.saveTarget.workId != dirtySession.saveTarget.workId && it.selectedLayer == 1
            }
            assertEquals(tryCount + 2, rule.runOnUiThread { work.opens })
            assertNull(installedSession.saveTarget.savedRef)
            val previous = installedSession.history.undo.single()
            assertEquals(receiver, previous.document)
            assertEquals(receiverReset, previous.resetDocument)
            assertEquals(receiverSaved, previous.saveTarget.savedRef)
            val opened = ProStore.SavedProject(installed, requireNotNull(installedSession.resetDocument))
            val copied = Uri.parse(opened.document.layers.first().uri)
            val copiedReset = Uri.parse(opened.resetDocument.layers.single().uri)
            val batch = rawPackage(opened.document, opened.resetDocument, fingerprint.sha256,
                NativeWorkFiles.digest(blue), choice.sha256)
            assertNotEquals(earlier, batch)
            finalBatch = batch
            assertEquals(1, opened.document.layers.map { it.uri }.distinct().size)
            assertNotEquals(copied, copiedReset)
            assertNull(NativeWorkFiles(context).derivativeSha(copied))
            assertEquals(fingerprint, EmbeddedProSources.proof(context, copied))
            assertArrayEquals(red, read(copied))
            assertArrayEquals(blue, read(copiedReset))
            assertArrayEquals(artBytes, File(batchFolder(batch), "${choice.sha256}.sticker").readBytes())
            assertEquals(current.copy(layers = current.layers.map { it.copy(uri = copied.toString()) }), opened.document)
            assertEquals(reset.copy(layers = reset.layers.map { it.copy(uri = copiedReset.toString()) }), opened.resetDocument)
            assertArrayEquals(receiverPayload, rawNamed(receiverSaved.name, receiverSaved.id, receiverSaved.version))
            assertEquals(earlier, rawPackage(receiver, receiverReset, fingerprint.sha256,
                NativeWorkFiles.digest(blue), choice.sha256))

            val sender = setOf(source.toString(), retired.toString())
            assertTrue(reachablePackageDocuments(installed, installedSession).none { project ->
                project.layers.any { it.uri in sender }
            })
            val firstActivity = rule.runOnUiThread { checkNotNull(active.attachedActivity) }
            active.drain()
            assertEquals(batch, rawPackage(opened.document, opened.resetDocument, fingerprint.sha256,
                NativeWorkFiles.digest(blue), choice.sha256))
            assertSame(installed, work.document.value)
            assertEquals(installedSession, work.session.value)
            for (uri in listOf(source, retired, artUri)) {
                assertEquals(1, resolver.delete(uri, null, null))
                owned.remove(uri)
            }
            assertTrue(localArtwork.delete())
            assertArrayEquals(artBytes, stickers.portable(choice.sha256) {}.source().use { it.readBytes() })
            assertFalse(stickers.list().any { it.sha256 == choice.sha256 })

            active = PackageMount(requiredActivity = firstActivity)
            host = active
            val callbacks = rule.runOnUiThread { active.sessionCallbacks }
            mount(work, active)
            val (remounted, remountedSession) = active.awaitCheckpoint(work) { doc, session ->
                active.sessionCallbacks > callbacks && doc === installed && session == installedSession
            }
            assertSame(installed, remounted)
            assertEquals(installedSession, remountedSession)
            assertKnownOutput(opened.document)

            active.option("Save project")
            val field = rule.onNode(hasSetTextAction())
            active.await("final project name") { field.isDisplayed() }
            field.performTextReplacement(name)
            field.assertTextContains(name, substring = false)
            active.touch("Save")
            val (_, namedSession) = active.awaitCheckpoint(work) { _, it -> it.saveTarget.savedRef?.name == name }
            val savedRef = requireNotNull(namedSession.saveTarget.savedRef)
            finalRef = savedRef
            val savedRaw = rawNamed(savedRef.name, savedRef.id, savedRef.version)
            assertArrayEquals(ProStore.encodeProject(opened.document, opened.resetDocument), savedRaw)
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(savedRef, saved.project)
            assertEquals(opened, saved.content)
            rule.runOnUiThread {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
                work.destination = output
            }
            active.waitText("Open a photo or create a canvas from Options.")
            active.option("Open project…")
            active.waitText(name)
            active.touch(name, scroll = true)
            val (reopened, reopenedSession) = active.awaitCheckpoint(work) { doc, it ->
                doc == opened.document && it.saveTarget.savedRef == savedRef
            }
            assertEquals(opened.resetDocument, reopenedSession.resetDocument)
            assertTrue((reopenedSession.history.undo + reopenedSession.history.redo).none {
                it.saveTarget.savedRef == receiverSaved
            })
            val earlierSources = setOf(currentLease, resetLease)
            assertTrue(reachablePackageDocuments(reopened, reopenedSession).none { project ->
                project.layers.any { it.uri in earlierSources }
            })
            active.option("Export image…")
            active.touch("JPEG · JPG  ▾")
            active.touch("PNG · Lossless")
            active.touch("Save PNG")
            active.waitText("Exported 64 × 64.", substring = true)
            val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
            try { assertPixels(image) } finally { image.recycle() }
            assertArrayEquals(exactStage, read(destination))
            assertEquals(batch, rawPackage(opened.document, opened.resetDocument, fingerprint.sha256,
                NativeWorkFiles.digest(blue), choice.sha256))
            assertArrayEquals(savedRaw, rawNamed(savedRef.name, savedRef.id, savedRef.version))
            assertArrayEquals(receiverPayload, rawNamed(receiverSaved.name, receiverSaved.id, receiverSaved.version))
            finalCustody = JSONObject().put("pid", Process.myPid()).put("name", name)
                .put("assets", batch).put("native", savedRef.version)
                .put("photo", copied.toString()).put("photoSha", NativeWorkFiles.digest(red))
                .put("resetPhoto", copiedReset.toString()).put("resetSha", NativeWorkFiles.digest(blue))
                .put("art", choice.sha256)
        } catch (problem: Throwable) {
            failure = problem
        } finally {
            try {
                host?.drain()
            } catch (drain: Throwable) {
                val primary = failure
                if (primary == null) failure = drain else primary.addSuppressed(drain)
            }
        }
        failure?.let { throw it }
        assertRawExportClear()
        val receiverSaved = requireNotNull(receiverRef)
        rawNamed(receiverSaved.name, receiverSaved.id, receiverSaved.version)
        val saved = requireNotNull(finalRef)
        val payload = rawNamed(saved.name, saved.id, saved.version)
        val row = requireNotNull(finalCustody)
        val finalProject = requireNotNull(ProStore.decodeProject(payload.toString(Charsets.UTF_8)))
        val later = verifyFinalPackage(row, finalProject)
        assertEquals(finalBatch, later)
        assertTrue(ProStore.deleteNamed(context, receiverSaved))
        val earlier = requireNotNull(firstBatch)
        deleteBatch(earlier)
        assertTrue(Files.notExists(batchFolder(earlier).toPath(), LinkOption.NOFOLLOW_LINKS))
        for (uri in owned) assertEquals(1, resolver.delete(uri, null, null))
        if (phase == "seed") {
            assertArrayEquals(payload, rawNamed(saved.name, saved.id, saved.version))
            assertEquals(later, verifyFinalPackage(row, finalProject))
            writeProcessReceipt(row, saved, payload)
        } else {
            assertTrue(ProStore.deleteNamed(context, saved))
            deleteBatch(later)
            assertTrue(Files.notExists(batchFolder(later).toPath(), LinkOption.NOFOLLOW_LINKS))
        }
    }

    @Test fun portableExportsRefuseChangedUnboundOraOriginalAndReopenRestoredPackage() {
        val target = context
        val journal = PendingExportJournal(target.filesDir)
        assertNull(journal.read(ExportWorkspace.PRO))
        val transfer = ProOraExportTransfer(target)
        val exportStages = File(target.filesDir, "ora-exports-v1")
        val packageSources = File(target.filesDir, "pro-package-sources-v1")
        val priorBatches = packageSources.list()?.toSet().orEmpty()
        val portableReview = hasTestTag("pro-project-package-review") or hasTestTag("pro-linked-project-review")
        val red = png { _, _ -> Color.RED }
        val blue = png { _, _ -> Color.BLUE }
        val longestPng = maxOf(red.size, blue.size)
        val original = padPngBeforeEnd(red, longestPng - red.size)
        val replacement = padPngBeforeEnd(blue, longestPng - blue.size)
        assertEquals(original.size, replacement.size)
        assertFalse(original.contentEquals(replacement))
        assertPortableSourcePixel(original, Color.RED)
        assertPortableSourcePixel(replacement, Color.BLUE)
        val hash = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val identity = ProMaskSourceRef(hash, original.size.toLong(), size)
        val assetPath = "data/layer.png"
        val png = ProOraPngCodec.inspect(original, {})
        assertEquals(size, ProOraPngCodec.inspect(replacement, {}).size)
        val staged = ProOraSourceStore(target).stage(listOf(ProOraImportAsset(assetPath, png, identity))) {}
        val ownedUris = mutableListOf<Uri>()
        var mounted: Work? = null
        var ownedJournalKey: String? = null
        var ownedPackageBatch: String? = null
        var failure: Throwable? = null
        try {
            val source = staged.uris.getValue(assetPath)
            assertTrue(ProOraSourceStore.requireSource(target, source))
            val sourceBatch = source.pathSegments[1]
            val filename = "$hash.png"
            assertEquals(
                "content://" + target.packageName + ".nativework/ora-sources/" + sourceBatch + "/" + filename,
                source.toString()
            )
            val sourceFile = File(File(target.filesDir, "ora-sources-v1/" + sourceBatch), filename)
            assertTrue(NativeWorkFiles.regular(sourceFile))
            assertArrayEquals(original, read(source))

            val layer = image(source, lowerId)
            assertNull(layer.originalIdentity)
            val reset = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
            val current = reset.copy(layers = listOf(layer.copy(x = .375f, opacity = .625f)))
            val later = current.copy(layers = listOf(current.layers.single().copy(opacity = .5f)))
            val work = Work(current, reset)
            work.session.value = work.session.value.copy(
                selectedLayer = 0,
                entryDocument = reset,
                history = ProHistory(
                    undo = listOf(ProHistoryEntry(reset, reset)),
                    redo = listOf(ProHistoryEntry(later, reset))
                )
            )
            val sentinel = byteArrayOf(5, 17, 23)
            val blockedDestination = media(ownedUris, "untouched.gzpropack", "application/octet-stream", sentinel)
            val destination = media(ownedUris, "restored.gzpropack", "application/octet-stream", byteArrayOf())
            work.destination = blockedDestination
            mount(work)
            mounted = work
            rule.waitUntil(20_000) {
                val session = work.session.value
                session.isCheckpointReadyFor(current) && session.settledContext != null &&
                    rule.onAllNodes(hasText("Options", substring = false) and isEnabled())
                        .fetchSemanticsNodes().size == 1
            }
            val before = rule.runOnIdle { work.session.value }
            ownedJournalKey = before.nativeOwnerKey()
            assertEquals(reset, before.resetDocument)
            assertEquals(1, before.history.undo.size)
            assertEquals(1, before.history.redo.size)
            val beforeStages = exportStages.list()?.toSet().orEmpty()

            FileOutputStream(sourceFile).use { output ->
                output.write(replacement)
                output.fd.sync()
            }
            assertArrayEquals(replacement, read(source))
            val refusal = "An imported layer no longer matches its original. Restore the original layer before exporting."
            for (action in listOf("Export linked Pro file…", "Export Pro package…")) {
                // Require a newly produced result even though both actions give the same notice.
                rule.waitUntil(20_000) {
                    rule.onAllNodesWithText(refusal, substring = false).fetchSemanticsNodes().isEmpty()
                }
                option(action)
                rule.waitUntil(20_000) {
                    rule.onAllNodes(portableReview or hasText(refusal, substring = false))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNode(portableReview).assertDoesNotExist()
                rule.onNodeWithText("Choose destination…", substring = false).assertDoesNotExist()
                rule.onNodeWithText(refusal, substring = false).assertIsDisplayed()
                rule.runOnIdle {
                    assertEquals(action, 0, work.packages)
                    assertEquals(action, 0, work.opens)
                    assertSame(action, current, work.document.value)
                    assertEquals(action, before, work.session.value)
                }
                assertNull(action, journal.read(ExportWorkspace.PRO))
                assertEquals(action, beforeStages, exportStages.list()?.toSet().orEmpty())
                assertArrayEquals(action, replacement, read(source))
                assertArrayEquals(action, sentinel, read(blockedDestination))
                assertArrayEquals(action, byteArrayOf(), read(destination))
            }

            FileOutputStream(sourceFile).use { output ->
                output.write(original)
                output.fd.sync()
            }
            assertArrayEquals(original, read(source))
            rule.runOnIdle { work.destination = destination }
            option("Export Pro package…")
            waitText("Export Pro project package")
            rule.onNodeWithTag("pro-project-package-review").assertIsDisplayed()
            touch("Choose destination…")
            waitText("Pro project package exported.", substring = true)
            val archive = read(destination)
            val signature = "GZPRO-EMBEDDED-1\n".toByteArray(Charsets.US_ASCII)
            assertTrue(archive.size > signature.size + original.size)
            assertArrayEquals(signature, archive.copyOf(signature.size))
            assertArrayEquals(original, archive.copyOfRange(archive.size - original.size, archive.size))
            assertNull(journal.read(ExportWorkspace.PRO))
            rule.runOnIdle {
                assertEquals(1, work.packages)
                assertSame(current, work.document.value)
                assertEquals(before, work.session.value)
                work.import = destination
            }

            option("Open Pro package…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Pro project package opened.")
            val (opened, session) = rule.runOnIdle {
                assertEquals(1, work.opens)
                work.document.value to work.session.value
            }
            val copied = Uri.parse(opened.layers.single().uri)
            val copiedSegments = copied.pathSegments
            assertEquals(3, copiedSegments.size)
            assertEquals("pro-package-sources", copiedSegments[0])
            assertEquals(target.packageName + ".nativework", copied.authority)
            val copiedBatch = copiedSegments[1]
            assertEquals(copiedBatch, UUID.fromString(copiedBatch).toString())
            assertFalse(copiedBatch in priorBatches)
            ownedPackageBatch = copiedBatch
            assertNotEquals(source, copied)
            assertEquals(identity, EmbeddedProSources.proof(target, copied))
            assertTrue(NativeWorkFiles.regular(File(packageSources, copiedBatch + "/accepted-v1")))
            assertArrayEquals(original, read(copied))
            assertPortableSourcePixel(read(copied), Color.RED)
            assertEquals(current.copy(layers = listOf(current.layers.single().copy(uri = copied.toString()))), opened)
            assertEquals(reset.copy(layers = listOf(layer.copy(uri = copied.toString()))), session.resetDocument)
            assertNull(opened.layers.single().originalIdentity)
            assertEquals(0, session.selectedLayer)
            assertNull(session.saveTarget.savedRef)
            assertEquals(listOf(ProHistoryEntry(reset, reset, 0, before.saveTarget)), session.history.undo)
            assertTrue(session.history.redo.isEmpty())
            assertArrayEquals(original, read(source))
            assertArrayEquals(sentinel, read(blockedDestination))
            assertArrayEquals(archive, read(destination))
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            val failedBeforeCleanup = failure != null
            fun cleanup(action: () -> Unit) {
                try { action() } catch (error: Throwable) {
                    val first = failure
                    if (first == null) failure = error else if (error !== first) first.addSuppressed(error)
                }
            }
            cleanup {
                if (mounted != null && rule.onAllNodes(portableReview).fetchSemanticsNodes().size == 1) {
                    rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(portableReview))
                        .assertIsEnabled().performTouchInput { click(center) }
                }
            }
            cleanup {
                mounted?.let { work ->
                    rule.runOnIdle { work.mounted.value = false }
                    rule.waitForIdle()
                }
            }
            cleanup {
                journal.read(ExportWorkspace.PRO)?.takeIf {
                    ownedJournalKey != null && it.nativeOwnerId == ownedJournalKey
                }?.let { pending ->
                    val stage = ProOraPreparedExport.decode(pending)?.stage
                    if (journal.discard(pending)) stage?.let(transfer::discard)
                }
            }
            cleanup { ownedPackageBatch?.let(::deleteBatch) }
            cleanup { staged.discardUnadopted() }
            ownedUris.forEach { uri -> cleanup { resolver.delete(uri, null, null) } }
            if (!failedBeforeCleanup) failure?.let { throw it }
        }
    }

    @Test fun mountedLinkedExportKeepsLegacyManagedOraRecipeAndHistory() {
        val target = context
        val journal = PendingExportJournal(target.filesDir)
        val journalFile = File(target.filesDir, "pending-exports/PRO.json")
        val transfer = ProOraExportTransfer(target)
        assertRawExportClear()
        assertNull(journal.read(ExportWorkspace.PRO))

        val red = png { _, _ -> Color.RED }
        val blue = png { _, _ -> Color.BLUE }
        val longest = maxOf(red.size, blue.size)
        val original = padPngBeforeEnd(red, longest - red.size)
        val redoOriginal = padPngBeforeEnd(blue, longest - blue.size)
        assertPortableSourcePixel(original, Color.RED)
        assertPortableSourcePixel(redoOriginal, Color.BLUE)
        fun identity(bytes: ByteArray) = ProMaskSourceRef(
            linkedDigest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) },
            bytes.size.toLong(), size
        )
        val originalIdentity = identity(original)
        val redoIdentity = identity(redoOriginal)
        assertEquals(originalIdentity.bytes, redoIdentity.bytes)
        assertNotEquals(originalIdentity.sha256, redoIdentity.sha256)
        val assets = ProOraSourceStore(target).stage(listOf(
            ProOraImportAsset("data/current.png", ProOraPngCodec.inspect(original, {}), originalIdentity),
            ProOraImportAsset("data/redo.png", ProOraPngCodec.inspect(redoOriginal, {}), redoIdentity)
        )) {}
        val owned = mutableListOf<Uri>()
        val host = PackageMount(observeWaits = true)
        var custody: LinkedExportCustody? = null
        var failure: Throwable? = null
        try {
            val source = assets.uris.getValue("data/current.png")
            val redoSource = assets.uris.getValue("data/redo.png")
            assertTrue(ProOraSourceStore.requireSource(target, source))
            assertEquals(target.packageName + ".nativework", source.authority)
            assertEquals("ora-sources", source.pathSegments.first())
            assertTrue(ProOraSourceStore.requireSource(target, redoSource))
            assertEquals(originalIdentity.sha256 + ".png", source.lastPathSegment)
            assertEquals(redoIdentity.sha256 + ".png", redoSource.lastPathSegment)
            assertNotEquals(source, redoSource)
            fun assertOriginals() {
                assertArrayEquals("Current and Reset original", original, read(source))
                assertArrayEquals("Redo-only original", redoOriginal, read(redoSource))
            }
            assertOriginals()

            val layer = image(source, lowerId)
            assertNull(layer.originalIdentity)
            val reset = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
            val edited = layer.copy(x = .375f, opacity = .625f)
            val current = reset.copy(layers = listOf(edited))
            val later = current.copy(layers = listOf(edited.copy(uri = redoSource.toString(), opacity = .5f)))
            val history = ProHistory(
                undo = listOf(ProHistoryEntry(reset, reset)),
                redo = listOf(ProHistoryEntry(later, reset))
            )
            val work = Work(current, reset)
            work.session.value = work.session.value.copy(selectedLayer = 0, entryDocument = reset, history = history)
            val destination = media(owned, "managed-recipe.gzprolink", "application/octet-stream", byteArrayOf())
            val review = hasTestTag("pro-linked-project-review")
            val linked = LinkedExportCustody(File(target.filesDir, "ora-exports-v1"), current, reset,
                setOf(source.toString(), redoSource.toString()), originalIdentity)
            custody = linked
            var mountedBeforeExport: ProWorkspaceSession? = null
            var stagedBytes: ByteArray? = null
            val picker = LinkedExportPicker(destination) {
                val pending = requireNotNull(journal.read(ExportWorkspace.PRO)) { "Missing linked PICKING journal" }
                val stage = linked.acknowledgeRequest(pending)
                val before = requireNotNull(mountedBeforeExport)
                assertEquals(PendingExportPhase.PICKING, pending.phase)
                assertNull(pending.destination)
                assertSame(current, work.document.value)
                assertEquals(before, work.session.value)
                assertOriginals()
                assertArrayEquals("Destination was empty at delivery", byteArrayOf(), read(destination))

                val raw = JSONObject(rawBytes(journalFile, 65_536).toString(Charsets.UTF_8))
                assertEquals("PRO", raw.getString("workspace"))
                assertEquals("PICKING", raw.getString("phase"))
                assertEquals(pending.id, raw.getString("id"))
                assertEquals(before.nativeOwnerKey(), raw.getString("nativeOwnerId"))
                assertEquals(pending.recipe, raw.getString("recipe"))
                assertFalse(raw.has("destination"))

                stagedBytes = rawBytes(transfer.verify(stage), 65_536)
            }
            mount(work, host, linkedPicker = picker)
            val (mountedDocument, before) = host.awaitCheckpoint(work) { _, session -> session.settledContext != null }
            assertSame(current, mountedDocument)
            assertEquals(reset, before.resetDocument)
            assertEquals(reset, before.entryDocument)
            assertEquals(history, before.history)
            assertEquals(0, before.selectedLayer)
            mountedBeforeExport = before

            val exportLabel = "Export linked Pro file…"
            val command = hasText(exportLabel, substring = false)
            host.touch("Options")
            host.awaitExactEnabled("enabled linked export in the mounted Options menu", command)
            linked.arm(before.nativeOwnerKey())
            touch(exportLabel, scroll = true)
            host.waitText("Export linked Pro project")
            rule.onNode(review).assertIsDisplayed()
            assertRawExportClear()
            val reviewStage = linked.acknowledgeReview()
            val choose = hasText("Choose destination…", substring = false) and hasAnyAncestor(review)
            rule.onNode(choose).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            host.waitText("Linked Pro project file exported. Original media unchanged.")
            rule.onNode(review).assertDoesNotExist()
            val (remainingDocument, after) = host.awaitCheckpoint(work)
            assertSame(current, remainingDocument)
            assertEquals(before, after)
            rule.runOnUiThread {
                assertEquals("Linked Create Document launches", 1, picker.launches)
                assertEquals("Linked Create Document deliveries", 1, picker.deliveries)
                assertEquals(0, work.packages)
                assertEquals(0, work.opens)
            }
            assertRawExportClear()
            assertNull(journal.read(ExportWorkspace.PRO))
            assertTrue("Linked stage retired before fixture cleanup",
                Files.notExists(linked.file(reviewStage).toPath(), LinkOption.NOFOLLOW_LINKS))
            assertOriginals()

            val archive = read(destination)
            assertArrayEquals("Provider content matches the checked stage", requireNotNull(stagedBytes), archive)
            assertManagedLinkRecipe(archive, current, reset, originalIdentity)

            val plan = archive.inputStream().use { LinkedProProjectFile.read(target, it) {} }
            val slot = plan.slots.single()
            assertEquals(originalIdentity, slot.source)
            val mismatched = runCatching {
                plan.resolve(target, mapOf(slot.key to redoSource)) {}.use { }
            }.exceptionOrNull()
            assertTrue("The resolver rejected the same-length blue original as changed",
                mismatched is ProMaskSource.Changed)
            plan.resolve(target, mapOf(slot.key to source)) {}.use { verified ->
                assertEquals(lowerId, verified.selectedLayerId)
                assertEquals(current.copy(layers = listOf(edited.copy(originalIdentity = originalIdentity))),
                    verified.project.document)
                assertEquals(reset.copy(layers = listOf(layer.copy(originalIdentity = originalIdentity))),
                    verified.project.resetDocument)
            }
            assertOriginals()
            fun refuses(label: String, invalid: ByteArray) {
                val rejection = runCatching {
                    assertManagedLinkRecipe(invalid, current, reset, originalIdentity)
                }.exceptionOrNull()
                assertTrue("Expected refusal at " + label + ", got " + rejection,
                    rejection is AssertionError && rejection.message.orEmpty().startsWith(label))
            }
            refuses("Linked signature", "GZPRO-EMBEDDED-1\n".toByteArray(Charsets.US_ASCII) +
                archive.copyOfRange("GZPRO-LINKED-1\n".length, archive.size) + original)
            refuses("Recipe-only frame", archive + original)
            refuses("Original digest", linkedControlArchive(current, reset, redoIdentity))
            refuses("Reset recipe", linkedControlArchive(current, reset.copy(layers = listOf(
                layer.copy(opacity = .875f)
            )), originalIdentity))
        } catch (problem: Throwable) {
            failure = problem
        } finally {
            fun cleanup(action: () -> Unit) {
                try { action() } catch (problem: Throwable) {
                    val first = failure
                    if (first == null) failure = problem else if (problem !== first) first.addSuppressed(problem)
                }
            }
            cleanup {
                host.drain()
                val linked = custody
                if (linked == null) assertRawExportClear() else linked.retire(journal, transfer)
                cleanup { assets.discardUnadopted() }
                owned.forEach { uri -> cleanup { assertEquals(1, resolver.delete(uri, null, null)) } }
            }
        }
        failure?.let { throw it }
    }

    private inner class LinkedExportCustody(
        private val directory: File,
        private val current: ProDocument,
        private val reset: ProDocument,
        private val sources: Set<String>,
        private val original: ProMaskSourceRef
    ) {
        private val format = ProLayeredFormat.LINKED_PRO
        private var owner: String? = null
        private var beforeNames: Set<String>? = null
        private var stage: ProOraExportStage? = null
        private var requestId: String? = null

        private fun files(): List<File> {
            if (Files.notExists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
            check(Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS))
            return requireNotNull(directory.listFiles()).toList()
        }

        fun arm(nativeOwner: String) {
            check(owner == null)
            beforeNames = files().mapTo(mutableSetOf()) { it.name }
            owner = nativeOwner
        }

        private fun findStage(): ProOraExportStage? {
            val baseline = beforeNames ?: return null
            val suffix = "." + format.extension
            val matches = files().mapNotNull { candidate ->
                if (candidate.name in baseline || !candidate.name.endsWith(suffix)) return@mapNotNull null
                val id = candidate.name.removeSuffix(suffix)
                if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return@mapNotNull null
                if (!NativeWorkFiles.regular(candidate) || candidate.length() !in 1L..65_536L) return@mapNotNull null
                val archive = rawBytes(candidate, 65_536)
                // The full recipe includes the fresh native placement UUID generated by image().
                if (runCatching { assertManagedLinkRecipe(archive, current, reset, original) }.isFailure) {
                    return@mapNotNull null
                }
                val sha = linkedDigest(archive).joinToString("") { "%02x".format(it.toInt() and 255) }
                ProOraExportStage(id, archive.size.toLong(), sha, format)
            }
            check(matches.size <= 1) { "Ambiguous invocation-owned linked export stages" }
            return matches.singleOrNull()
        }

        fun file(stage: ProOraExportStage) = File(directory, stage.id + "." + stage.format.extension)

        fun acknowledgeReview(): ProOraExportStage =
            requireNotNull(findStage()) { "The mounted linked review has no exact invocation-owned stage" }
                .also { stage = it }

        private fun matchesRequest(pending: PendingExport, expected: ProOraExportStage, knownId: String?): Boolean {
            if (owner == null || pending.nativeOwnerId != owner) return false
            if (knownId != null && pending.id != knownId) return false
            if (pending.mime != format.mime || pending.filename != format.filename) return false
            val recipe = ProOraPreparedExport.decode(pending) ?: return false
            return recipe.stage == expected && recipe.primary == current && recipe.reset == reset &&
                recipe.protectedSourceUris == sources
        }

        fun acknowledgeRequest(pending: PendingExport): ProOraExportStage {
            val expected = requireNotNull(stage)
            check(matchesRequest(pending, expected, requestId)) { "Linked request does not own this reviewed stage" }
            requestId = pending.id
            // The exact record is recoverable even if the callback fails before storing its ID.
            assertTrue(matchesRequest(pending, expected, null))
            assertFalse(matchesRequest(pending.copy(nativeOwnerId = null), expected, null))
            assertFalse(matchesRequest(pending.copy(id = UUID.randomUUID().toString()), expected, requestId))
            return expected
        }

        fun retire(journal: PendingExportJournal, transfer: ProOraExportTransfer) {
            val expected = stage ?: findStage()
            val verified = expected?.takeUnless { Files.notExists(file(it).toPath(), LinkOption.NOFOLLOW_LINKS) }
                ?.also { transfer.verify(it) }
            val pending = journal.read(ExportWorkspace.PRO)
            if (pending != null) {
                check(verified != null && matchesRequest(pending, verified, requestId)) {
                    "Retained the unverified pending linked export and its files"
                }
                assertTrue(journal.discard(pending))
            }
            assertRawExportClear()
            if (verified != null) {
                transfer.discard(verified)
                assertTrue("Owned linked stage retirement after drain",
                    Files.notExists(file(verified).toPath(), LinkOption.NOFOLLOW_LINKS))
            }
        }
    }

    private fun assertManagedLinkRecipe(
        archive: ByteArray, current: ProDocument, reset: ProDocument, expected: ProMaskSourceRef
    ) {
        val magic = "GZPRO-LINKED-1\n".toByteArray(Charsets.US_ASCII)
        DataInputStream(ByteArrayInputStream(archive)).use { input ->
            assertArrayEquals("Linked signature", magic, ByteArray(magic.size).also { input.readFully(it) })
            val count = input.readInt()
            assertEquals("Recipe-only frame", archive.size - magic.size - 4 - 32, count)
            assertTrue("Nonempty metadata", count > 0)
            val digest = ByteArray(32).also { input.readFully(it) }
            val metadata = ByteArray(count).also { input.readFully(it) }
            assertArrayEquals("Manifest SHA-256", digest, linkedDigest(metadata))
            assertEquals("No appended original media", -1, input.read())

            DataInputStream(ByteArrayInputStream(metadata)).use { body ->
                val projectBytes = body.readInt()
                assertTrue("Native recipe length", projectBytes in 1 until count)
                val native = ByteArray(projectBytes).also { body.readFully(it) }
                assertEquals("Selected layer", lowerId, body.readUTF())
                assertEquals("Exactly one exported original", 1, body.readInt())
                val sha = ByteArray(32).also { body.readFully(it) }
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                assertEquals("Original digest", expected.sha256, sha)
                assertEquals("Original byte count", expected.bytes, body.readLong())
                assertEquals("Original width", size.width, body.readInt())
                assertEquals("Original height", size.height, body.readInt())
                assertEquals("No artwork payload", 0, body.readInt())
                assertEquals("Manifest ends at the recipe", -1, body.read())

                val decoded = requireNotNull(ProStore.decodeProject(native.toString(Charsets.UTF_8)))
                assertNull(decoded.linkedWork)
                val expectedCurrent = linkedSlot(current, expected)
                val expectedReset = linkedSlot(reset, expected)
                assertEquals("Current recipe", expectedCurrent, decoded.document)
                assertEquals("Reset recipe", expectedReset, decoded.resetDocument)
                assertArrayEquals("No unrecognized native fields",
                    ProStore.encodeProject(expectedCurrent, expectedReset), native)
            }
        }
    }

    // Reframe a plausible wrong recipe, keeping its manifest length and digest valid.
    private fun linkedControlArchive(current: ProDocument, reset: ProDocument, source: ProMaskSourceRef): ByteArray {
        val native = ProStore.encodeProject(linkedSlot(current, source), linkedSlot(reset, source))
        val metadata = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeInt(native.size)
                output.write(native)
                output.writeUTF(lowerId)
                output.writeInt(1)
                output.write(source.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
                output.writeLong(source.bytes)
                output.writeInt(size.width)
                output.writeInt(size.height)
                output.writeInt(0)
            }
        }.toByteArray()
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { output ->
                output.write("GZPRO-LINKED-1\n".toByteArray(Charsets.US_ASCII))
                output.writeInt(metadata.size)
                output.write(linkedDigest(metadata))
                output.write(metadata)
            }
        }.toByteArray()
    }

    private fun linkedSlot(document: ProDocument, source: ProMaskSourceRef) =
        document.copy(layers = listOf(document.layers.single().copy(
            uri = "content://pro-embedded-source.invalid/original/" + source.sha256
        )))

    private fun linkedDigest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun padPngBeforeEnd(bytes: ByteArray, paddingBytes: Int): ByteArray {
        val headerSize = 12
        val iendOffset = bytes.size - headerSize
        assertArrayEquals("IEND".toByteArray(Charsets.US_ASCII),
            bytes.copyOfRange(iendOffset + 4, iendOffset + 8))
        val kind = "tEXt".toByteArray(Charsets.US_ASCII)
        val comment = "Note\u0000".toByteArray(Charsets.US_ASCII) + ByteArray(paddingBytes) { ' '.code.toByte() }
        val crc = CRC32().apply {
            update(kind, 0, kind.size)
            update(comment, 0, comment.size)
        }
        val result = ByteArrayOutputStream(bytes.size + headerSize + comment.size)
        DataOutputStream(result).use { output ->
            output.write(bytes, 0, iendOffset)
            output.writeInt(comment.size)
            output.write(kind)
            output.write(comment)
            output.writeInt(crc.value.toInt())
            output.write(bytes, iendOffset, headerSize)
        }
        return result.toByteArray()
    }

    private fun assertPortableSourcePixel(bytes: ByteArray, color: Int) {
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(size.width, image.width)
            assertEquals(size.height, image.height)
            assertEquals(color, image.getPixel(32, 32))
        } finally { image.recycle() }
    }

    private fun reopenInNewProcess() {
        val receipt = processReceipt()
        val proof = processProof()
        assertNoPublication(receipt)
        assertNoPublication(proof)
        val receiptBytes = rawBytes(receipt, 4096)
        val proofBytes = rawBytes(proof, 4096)
        val record = JSONObject(receiptBytes.toString(Charsets.UTF_8))
        val custody = JSONObject(proofBytes.toString(Charsets.UTF_8))
        val name = record.getString("name")
        check(name.matches(Regex("Portable Pro [0-9]{10}")))
        check(record.keys().asSequence().toSet() ==
            setOf("pid", "name", "assets", "native", "photo", "photoSha", "resetPhoto", "resetSha", "art"))
        check(custody.keys().asSequence().toSet() == setOf("receiptSha", "id", "version", "payloadSha"))
        val seedPid = record.get("pid") as? Int ?: error("Invalid package seed PID")
        check(seedPid > 0 && seedPid != Process.myPid())
        check(custody.getString("receiptSha") == NativeWorkFiles.digest(receiptBytes))
        val version = record.getString("native")
        check(custody.getString("version") == version && custody.getString("payloadSha") == version)
        val expected = NamedProjectRef(ProjectKind.PRO, custody.getString("id"), name, version)
        val namedBytes = rawNamed(name, expected.id, version)
        val project = requireNotNull(ProStore.decodeProject(namedBytes.toString(Charsets.UTF_8)))
        assertRawExportClear()
        val batch = verifyFinalPackage(record, project)
        val work = Work(ProDocument(), ProDocument())
        work.session.value = ProWorkspaceSession()
        val host = PackageMount()
        var failure: Throwable? = null
        try {
            mount(work, host)
            host.waitText("Open a photo or create a canvas from Options.")
            host.option("Open project…")
            host.waitText(name)
            host.touch(name, scroll = true)
            val (opened, session) = host.awaitCheckpoint(work) { _, it -> it.saveTarget.savedRef == expected }
            assertEquals(project.document, opened)
            assertEquals(project.resetDocument, session.resetDocument)
            assertArrayEquals(namedBytes, rawNamed(name, expected.id, version))
            assertEquals(batch, verifyFinalPackage(record, project))
            assertKnownOutput(opened)
        } catch (problem: Throwable) {
            failure = problem
        } finally {
            try {
                host.drain()
            } catch (drain: Throwable) {
                val primary = failure
                if (primary == null) failure = drain else primary.addSuppressed(drain)
            }
        }
        failure?.let { throw it }
        assertNoPublication(receipt)
        assertNoPublication(proof)
        assertArrayEquals(receiptBytes, rawBytes(receipt, 4096))
        assertArrayEquals(proofBytes, rawBytes(proof, 4096))
        assertRawExportClear()
        assertArrayEquals(namedBytes, rawNamed(name, expected.id, version))
        assertEquals(batch, verifyFinalPackage(record, project))
        assertTrue(ProStore.deleteNamed(context, expected))
        deleteBatch(batch)
        assertTrue(Files.notExists(batchFolder(batch).toPath(), LinkOption.NOFOLLOW_LINKS))
        Files.delete(receipt.toPath())
        Files.delete(proof.toPath())
    }

    private fun processReceipt(): File = File(context.filesDir, "pro-embedded-process-fixture.json")

    private fun processProof(): File = File(context.filesDir, "pro-embedded-process-custody.json")

    private fun rawBytes(file: File, max: Long): ByteArray {
        check(NativeWorkFiles.regular(file) && file.length() in 1..max)
        return file.readBytes()
    }

    private fun assertNoPublication(base: File) {
        val transaction = listOf("", ".save-pending", ".save-previous").flatMap { phase ->
            listOf("", ".bak", ".new").map { phase + it }
        }
        for (suffix in transaction.drop(1)) {
            check(Files.notExists(File(base.path + suffix).toPath(), LinkOption.NOFOLLOW_LINKS))
        }
    }

    private fun assertRawExportClear() {
        val journal = File(context.filesDir, "pending-exports/PRO.json")
        assertNoPublication(journal)
        check(Files.notExists(journal.toPath(), LinkOption.NOFOLLOW_LINKS))
    }

    private fun reachablePackageDocuments(
        document: ProDocument, session: ProWorkspaceSession
    ): List<ProDocument> {
        val checkpoints = session.history.undo + session.history.redo
        val liveWork = checkpoints.map { it.saveTarget.workId }.toSet() + session.saveTarget.workId
        val baselines = session.baselines.filterKeys { it in liveWork }.values
        return listOfNotNull(document, session.entryDocument, session.resetDocument) +
            checkpoints.flatMap { listOfNotNull(it.document, it.resetDocument) } +
            baselines.flatMap { listOf(it.entryDocument, it.cleanDocument) }
    }

    private fun rawNamed(name: String, id: String, version: String): ByteArray = synchronized(ProStore) {
        check(UUID.fromString(id).toString() == id)
        val stem = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        val path = File(context.filesDir, "gz_pro_projects/$stem.gzpro")
        check(Files.isDirectory(path.parentFile!!.toPath(), LinkOption.NOFOLLOW_LINKS))
        check(Files.isDirectory(File(context.filesDir, "named-project-identities/pro").toPath(),
            LinkOption.NOFOLLOW_LINKS))
        assertNoPublication(path)
        val bytes = rawBytes(path, 6_000_512)
        assertEquals(version, NativeWorkFiles.digest(bytes))
        assertEquals(NamedProjectRef(ProjectKind.PRO, id, name, version),
            NamedProjectIdentity.existingReference(context, ProjectKind.PRO, name, version))
        bytes
    }

    private fun batchFolder(batch: String): File {
        check(UUID.fromString(batch).toString() == batch)
        return File(context.filesDir, "pro-package-sources-v1/$batch")
    }

    private fun packageBatches(): Set<String> {
        val root = File(context.filesDir, "pro-package-sources-v1")
        if (Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptySet()
        check(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS))
        return checkNotNull(root.list()).toSet()
    }

    private fun rawPackage(
        current: ProDocument, reset: ProDocument, photoSha: String, resetSha: String, artSha: String
    ): String {
        check(listOf(photoSha, resetSha, artSha).all(NativeWorkFiles::validSha))
        check(current.layers.size == 2 && reset.layers.size == 1)
        check((current.layers + reset.layers).all { it.kind == ProLayerKind.IMAGE })
        val photo = Uri.parse(current.layers.map { it.uri }.distinct().single())
        val originalReset = Uri.parse(reset.layers.single().uri)
        assertNotEquals(photo, originalReset)
        val photoProof = requireNotNull(EmbeddedProSources.proof(context, photo))
        val resetProof = requireNotNull(EmbeddedProSources.proof(context, originalReset))
        val batch = photo.pathSegments[1]
        assertEquals(batch, originalReset.pathSegments[1])
        assertEquals(photoSha, photoProof.sha256)
        assertEquals(resetSha, resetProof.sha256)
        assertEquals(size, photoProof.size)
        assertEquals(size, resetProof.size)
        for (uri in listOf(photo, originalReset)) assertTrue(EmbeddedProSources.isAcceptedSource(context, uri))
        val folder = batchFolder(batch)
        val marker = File(folder, "accepted-v1")
        check(NativeWorkFiles.regular(marker) && marker.length() == 0L)
        val artwork = (current.layers + reset.layers).flatMap { it.edits.creative.stickers }.single()
        assertEquals(artSha, artwork.artworkSha256)
        assertEquals(RegularCustomStickerStore.PACK_ID, artwork.artwork.pack)
        assertEquals(artSha, artwork.artwork.artwork)
        assertEquals(setOf(photo.lastPathSegment, originalReset.lastPathSegment, "accepted-v1", "$artSha.sticker"),
            checkNotNull(folder.list()).toSet())
        val photoBytes = rawBytes(File(folder, requireNotNull(photo.lastPathSegment)), photoProof.bytes)
        val resetBytes = rawBytes(File(folder, requireNotNull(originalReset.lastPathSegment)), resetProof.bytes)
        assertEquals(photoSha, NativeWorkFiles.digest(photoBytes))
        assertEquals(resetSha, NativeWorkFiles.digest(resetBytes))
        assertArrayEquals(photoBytes, read(photo))
        assertArrayEquals(resetBytes, read(originalReset))
        assertEquals(artSha, NativeWorkFiles.digest(rawBytes(File(folder, "$artSha.sticker"),
            RegularCustomStickerStore.MAX_ENCODED)))
        return batch
    }

    private fun verifyFinalPackage(record: JSONObject, project: ProStore.SavedProject): String {
        val batch = rawPackage(project.document, project.resetDocument, record.getString("photoSha"),
            record.getString("resetSha"), record.getString("art"))
        assertEquals(batch, record.getString("assets"))
        assertEquals(setOf(record.getString("photo")), project.document.layers.map { it.uri }.toSet())
        assertEquals(setOf(record.getString("resetPhoto")), project.resetDocument.layers.map { it.uri }.toSet())
        return batch
    }

    private fun writeProcessReceipt(row: JSONObject, ref: NamedProjectRef, payload: ByteArray) {
        val receipt = processReceipt()
        val proof = processProof()
        val receiptBytes = row.toString().toByteArray(Charsets.UTF_8)
        for (file in listOf(receipt, proof)) {
            assertNoPublication(file)
            check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
        }
        val version = NativeWorkFiles.digest(payload)
        check(row.getString("native") == version && ref.version == version && row.getString("name") == ref.name)
        val sibling = JSONObject().put("receiptSha", NativeWorkFiles.digest(receiptBytes))
            .put("id", ref.id).put("version", ref.version).put("payloadSha", version)
            .toString().toByteArray(Charsets.UTF_8)
        fun publish(file: File, bytes: ByteArray) {
            val pending = File(file.path + ".new")
            check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS) && pending.createNewFile())
            FileOutputStream(pending).use {
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            NativeWorkFiles.syncDirectory(context.filesDir)
        }
        publish(proof, sibling)
        try {
            publish(receipt, receiptBytes)
        } catch (failure: Throwable) {
            try {
                if (NativeWorkFiles.regular(receipt) && receipt.readBytes().contentEquals(receiptBytes)) {
                    Files.delete(receipt.toPath())
                    NativeWorkFiles.syncDirectory(context.filesDir)
                }
            } catch (cleanup: Throwable) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    @Test fun nativeArchiveRejectsHeaderBodyAndTailCorruptionAndAcceptsImageFreeCanvas() {
        val document = ProDocument(background = ProBackground.TRANSPARENT, canvasSize = size)
        val project = ProStore.SavedProject(document, document)
        val raw = ByteArrayOutputStream().also { EmbeddedProProjectFile.write(context, project, null, it) {} }
            .toByteArray()
        val header = "GZPRO-EMBEDDED-1\n".toByteArray(Charsets.US_ASCII)
        assertArrayEquals(header, raw.copyOf(header.size))
        ByteArrayInputStream(raw).use { input ->
            EmbeddedProProjectFile.open(context, input) {}.use { assertNotNull(it) }
        }
        val badManifest = raw.copyOf().apply {
            this[header.size + 4] = (this[header.size + 4].toInt() xor 1).toByte()
        }
        val badLength = raw.copyOf().apply { (0..3).forEach { this[header.size + it] = -1 } }
        for (invalid in listOf(badManifest, badLength, raw.copyOf(raw.size - 1), raw + byteArrayOf(1))) {
            assertThrows(java.io.IOException::class.java) {
                ByteArrayInputStream(invalid).use { EmbeddedProProjectFile.open(context, it) {}.close() }
            }
        }
    }

    @Test fun unpublishedCohortOnDiskDoesNotBecomeAmbientArtwork() {
        val root = File(context.filesDir, "pro-package-sources-v1")
        NativeWorkFiles.mkdir(root)
        val id = UUID.randomUUID().toString()
        val folder = File(root, id)
        assertTrue(folder.mkdir())
        try {
            val pixels = png { x, y -> if (x < 20 && y < 20) Color.GREEN else Color.TRANSPARENT }
            val digest = NativeWorkFiles.digest(pixels)
            val unadopted = File(folder, "$digest.sticker")
            unadopted.writeBytes(pixels)
            // Simulates a previous process leaving the durable batch after rename and before acceptance.
            assertFalse(EmbeddedProSources.packagedArtworkCandidates(context, digest).contains(unadopted))
            assertArrayEquals(pixels, unadopted.readBytes())
        } finally {
            deleteBatch(id)
        }
    }

    private fun image(uri: Uri, id: String) = ProImageGeometry.recordImport(ProLayer(uri.toString(),
        name = "Original " + id.takeLast(2), layerId = id), size)

    private fun assertKnownOutput(document: ProDocument) {
        val image = ProRaster.renderBoundSources(context, document, size.width, size.height, preview = false)
        try { assertPixels(image) } finally { image.recycle() }
    }

    private fun assertPixels(image: Bitmap) {
        assertEquals(size.width, image.width)
        assertEquals(size.height, image.height)
        assertEquals(Color.CYAN, image.getPixel(16, 32))
        assertEquals(Color.RED, image.getPixel(32, 32))
        val blended = image.getPixel(48, 32)
        assertEquals(255, Color.alpha(blended))
        assertEquals(127f, Color.red(blended).toFloat(), 1f)
        assertEquals(128f, Color.green(blended).toFloat(), 1f)
        assertEquals(128f, Color.blue(blended).toFloat(), 1f)
    }

    private class LinkedExportPicker(val destination: Uri, val beforeDelivery: () -> Unit) {
        var launches = 0
        var deliveries = 0
    }

    private fun mount(work: Work, owned: PackageMount? = null, linkedPicker: LinkedExportPicker? = null) {
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                ) {
                    if (owned != null) check(owned.acceptsDelivery) { "The package mount has retired." }
                    val intent = contract.createIntent(context, input)
                    if (linkedPicker != null) {
                        check(contract is ActivityResultContracts.StartActivityForResult) {
                            "The linked export fixture accepts only its own Create Document contract."
                        }
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                        assertEquals("application/vnd.greenezone.pro+gzprolink", intent.type)
                        assertEquals("GZEditorPro_Pro.gzprolink", intent.getStringExtra(Intent.EXTRA_TITLE))
                        assertEquals("First linked Create Document launch", 0, linkedPicker.launches)
                        linkedPicker.launches++
                        linkedPicker.beforeDelivery()
                        assertTrue("Registry accepted the linked Create Document result",
                            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(linkedPicker.destination)))
                        linkedPicker.deliveries++
                        return
                    }
                    val result = when (contract) {
                        is ActivityResultContracts.OpenDocument -> {
                            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                            assertTrue(requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
                                .contains(EmbeddedProProjectFile.MIME))
                            work.opens++
                            work.import
                        }
                        is ActivityResultContracts.StartActivityForResult -> {
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                            if (intent.type == EmbeddedProProjectFile.MIME) {
                                assertEquals("GZEditorPro_Pro.gzpropack", intent.getStringExtra(Intent.EXTRA_TITLE))
                                work.packages++
                            } else assertEquals("image/png", intent.type)
                            work.destination
                        }
                        else -> error("Unexpected package picker contract")
                    }
                    if (result == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(result))
                }
            }
        }
        val content: @Composable () -> Unit = {
            if (work.mounted.value) key(work.generation.intValue) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(work.document.value, { work.document.value = it }, {}, {},
                            work.session.value, {
                                work.session.value = it
                                if (owned != null) owned.sessionCallbacks++
                            })
                    }
                }
            }
        }
        if (owned == null) rule.setContent(content) else owned.setContent(content)
    }

    private inner class PackageMount(
        private val requiredActivity: ComponentActivity? = null,
        private val observeWaits: Boolean = false
    ) {
        private var unmetWait = "No condition sample was observed."

        private fun expectWait(condition: String, expected: Any, observed: Any) {
            if (observeWaits) unmetWait = "$condition expected=$expected observed=$observed"
        }
        private val ownerJob = Job()
        private val allowContent = mutableStateOf(true)
        private var view: ComposeView? = null
        private var recomposer: Recomposer? = null
        private var token: android.os.IBinder? = null
        var attachedActivity: ComponentActivity? = null
            private set
        var sessionCallbacks = 0
        private var drained = false
        val acceptsDelivery get() = allowContent.value && view?.isAttachedToWindow == true

        fun setContent(content: @Composable () -> Unit) {
            val ready = CountDownLatch(1)
            val attachedFrame = AtomicBoolean(false)
            val frameRefusal = java.util.concurrent.atomic.AtomicReference<String?>()
            rule.activityRule.scenario.onActivity { activity ->
                check(requiredActivity == null || activity === requiredActivity) {
                    "The package remount requires the original Activity instance."
                }
                check(view == null && allowContent.value)
                val composeView = ComposeView(activity)
                view = composeView
                val owned = composeView.createLifecycleAwareWindowRecomposer(
                    coroutineContext = ownerJob, lifecycle = activity.lifecycle
                )
                recomposer = owned
                composeView.setParentCompositionContext(owned)
                composeView.setContent {
                    if (allowContent.value) {
                        LaunchedEffect(composeView) {
                            val effectJob = currentCoroutineContext()[Job]
                            val ownedEffect = ownerJob.children.any { parent ->
                                parent.children.any { it === effectJob }
                            }
                            withFrameNanos {
                                val refusal = when {
                                    !ownedEffect -> "Owned frame effect expected=true observed=false"
                                    !composeView.isAttachedToWindow -> "Frame view attached expected=true observed=false"
                                    Looper.myLooper() != Looper.getMainLooper() -> "Frame on main thread expected=true observed=false"
                                    else -> null
                                }
                                frameRefusal.set(refusal)
                                attachedFrame.set(refusal == null)
                                ready.countDown()
                            }
                        }
                        content()
                    }
                }
                activity.addContentView(
                    composeView,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                token = composeView.windowToken
                attachedActivity = activity
                checkAttached()
            }
            val sampled = ready.await(15, TimeUnit.SECONDS)
            check(sampled && attachedFrame.get()) {
                if (!observeWaits) "The package mount did not render an attached frame on its owned recomposer."
                else if (!sampled) "Owned linked export frame sampled expected=true observed=false"
                else requireNotNull(frameRefusal.get())
            }
            rule.runOnUiThread { checkAttached() }
        }

        private fun checkAttached() {
            val composeView = checkNotNull(view)
            val activity = checkNotNull(attachedActivity)
            check(acceptsDelivery && token != null && composeView.windowToken == token &&
                activity.window.decorView.windowToken == token)
            check(composeView.findViewTreeLifecycleOwner() === activity &&
                composeView.findViewTreeViewModelStoreOwner() === activity &&
                composeView.findViewTreeSavedStateRegistryOwner() === activity) {
                "The private package view must resolve the attached Activity's ViewTree owners."
            }
        }

        fun await(label: String, condition: () -> Boolean) {
            check(Looper.myLooper() != Looper.getMainLooper())
            val deadline = SystemClock.elapsedRealtime() + 20_000L
            expectWait("Condition sampled", true, false)
            try {
                rule.waitUntil(label, 20_000) {
                    rule.runOnUiThread {
                        checkAttached()
                        Snapshot.sendApplyNotifications()
                    }
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    check(remaining > 0) {
                        if (observeWaits) "$label: $unmetWait" else "Timed out waiting for $label."
                    }
                    val owned = checkNotNull(recomposer)
                    expectWait("Owned recomposer idle", true, false)
                    runBlocking { withTimeout(remaining) { owned.awaitIdle() } }
                    condition()
                }
            } catch (error: Throwable) {
                if (observeWaits && (error is ComposeTimeoutException || error is TimeoutCancellationException)) {
                    throw AssertionError("$label: $unmetWait", error)
                }
                throw error
            }
            rule.runOnUiThread { checkAttached() }
        }

        fun awaitExactEnabled(label: String, command: SemanticsMatcher) {
            await(label) {
                val matches = rule.onAllNodes(command).fetchSemanticsNodes()
                if (matches.size != 1) {
                    expectWait("Exact command count", 1, matches.size)
                    false
                } else {
                    val enabled = isEnabled().matches(matches.single())
                    expectWait("Exact command enabled", true, enabled)
                    enabled
                }
            }
        }

        fun awaitCheckpoint(
            work: Work,
            condition: (ProDocument, ProWorkspaceSession) -> Boolean = { _, _ -> true }
        ): Pair<ProDocument, ProWorkspaceSession> {
            var checkpoint: Pair<ProDocument, ProWorkspaceSession>? = null
            await("the applied Pro checkpoint") {
                rule.runOnUiThread {
                    val document = work.document.value
                    val session = work.session.value
                    if (!session.isCheckpointReadyFor(document)) {
                        if (session.checkpointBinding == null) expectWait("Checkpoint binding present", true, false)
                        else expectWait("Checkpoint binding matches current document and session", true, false)
                        false
                    } else if (!condition(document, session)) {
                        expectWait("Settled context present", true, session.settledContext != null)
                        false
                    } else {
                        checkpoint = document to session
                        true
                    }
                }
            }
            return checkNotNull(checkpoint)
        }

        fun option(label: String) {
            touch("Options")
            touch(label, scroll = true)
        }

        fun waitText(value: String, substring: Boolean = false) {
            await(value) {
                val matches = rule.onAllNodesWithText(value, substring = substring).fetchSemanticsNodes().size
                expectWait("Text match count", "at least 1", matches)
                matches > 0
            }
        }

        fun touch(label: String, scroll: Boolean = false) {
            await("enabled $label") {
                val text = hasText(label, substring = false)
                if (!observeWaits) rule.onAllNodes(text and isEnabled()).fetchSemanticsNodes().size == 1
                else {
                    val matches = rule.onAllNodes(text).fetchSemanticsNodes()
                    val enabled = matches.count { isEnabled().matches(it) }
                    expectWait("Enabled exact command count", 1, "$enabled (exact labels=${matches.size})")
                    enabled == 1
                }
            }
            this@AndroidProEmbeddedProjectTest.touch(label, scroll)
        }

        fun drain() {
            if (drained) return
            check(Looper.myLooper() != Looper.getMainLooper())
            rule.runOnUiThread {
                allowContent.value = false
                try {
                    view?.let { composeView ->
                        (composeView.parent as? ViewGroup)?.removeView(composeView)
                        composeView.disposeComposition()
                        check(!composeView.isAttachedToWindow)
                    }
                } finally {
                    try { recomposer?.cancel() } finally { ownerJob.cancel() }
                }
            }
            try {
                runBlocking {
                    withTimeout(15_000L) {
                        val owned = recomposer
                        expectWait("Recomposer shutdown sampled", true, false)
                        if (owned != null) owned.currentState.first {
                            expectWait("Recomposer state", Recomposer.State.ShutDown, it)
                            it == Recomposer.State.ShutDown
                        }
                        expectWait("Owner job joined", true, false)
                        ownerJob.join()
                    }
                }
            } catch (error: TimeoutCancellationException) {
                if (observeWaits) throw AssertionError("Drain the owned linked export host: $unmetWait", error)
                throw error
            }
            drained = true
        }
    }

    private fun media(owned: MutableList<Uri>, name: String, mime: String, bytes: ByteArray): Uri {
        val collection = if (mime.startsWith("image/")) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-pro-pack-" + System.nanoTime() + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
        return uri
    }

    private fun png(pixel: (Int, Int) -> Int): ByteArray {
        val image = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            image.setPixels(IntArray(size.width * size.height) { pixel(it % size.width, it / size.width) },
                0, size.width, 0, 0, size.width, size.height)
            return ByteArrayOutputStream().also { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
    }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String, substring: Boolean = false) {
        rule.waitUntil(20_000) {
            rule.onAllNodesWithText(value, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun deleteBatch(id: String) {
        require(UUID.fromString(id).toString() == id)
        val root = File(context.filesDir, "pro-package-sources-v1").canonicalFile
        val folder = File(root, id).canonicalFile
        check(folder.parentFile == root)
        folder.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && (file.extension in setOf("img", "sticker") ||
                    file.name == "accepted-v1")) file.delete()
        }
        folder.delete()
    }

    private fun read(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
}

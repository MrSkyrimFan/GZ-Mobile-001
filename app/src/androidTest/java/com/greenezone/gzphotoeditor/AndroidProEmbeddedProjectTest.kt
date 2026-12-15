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
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.isCheckpointReadyFor
import com.greenezone.gzphotoeditor.ui.nativeOwnerKey
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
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
        var keepForReopen = false
        val journal = PendingExportJournal(context.filesDir)
        assertNull(journal.read(ExportWorkspace.PRO))
        val transfer = ProOraExportTransfer(context)
        val name = "Portable Pro " + System.nanoTime().toString().takeLast(10).padStart(10, '0')
        val owned = mutableListOf<Uri>()
        var managedBatch: String? = null
        var localArtwork: File? = null
        var mounted: Work? = null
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
                localArtwork = original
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
            mounted = work
            work.destination = source
            mount(work)

            option("Export Pro package…")
            waitText("Export Pro project package")
            rule.onNodeWithTag("pro-project-package-review").assertIsDisplayed()
            assertEquals(current, rule.runOnIdle { work.document.value })
            touch("Choose destination…")
            waitText("Resume export")
            waitText("Export cannot overwrite an original image.", substring = true)
            val originalRetry = requireNotNull(journal.read(ExportWorkspace.PRO))
            assertEquals(PendingExportPhase.RETRY, originalRetry.phase)
            val prepared = requireNotNull(ProOraPreparedExport.decode(originalRetry))
            assertEquals(EmbeddedProProjectFile.MIME, originalRetry.mime)
            val exactStage = transfer.verify(prepared.stage).readBytes()
            assertArrayEquals(red, read(source))
            assertArrayEquals(blue, read(retired))
            assertEquals(current, PendingProExportRecipe.recoverProject(originalRetry)?.document)

            rule.runOnIdle { work.destination = occupied }
            touch("Retry export")
            waitText("Choose a new, empty document", substring = true)
            assertArrayEquals(byteArrayOf(3, 4, 5), read(occupied))
            val stillPending = requireNotNull(journal.read(ExportWorkspace.PRO))
            val stillPrepared = requireNotNull(ProOraPreparedExport.decode(stillPending))
            assertEquals(prepared.stage, stillPrepared.stage)
            assertArrayEquals(exactStage, transfer.verify(stillPrepared.stage).readBytes())

            rule.runOnIdle { work.destination = destination }
            touch("Retry export")
            waitText("Pro project package exported.", substring = true)
            assertArrayEquals(exactStage, read(destination))
            assertNull(journal.read(ExportWorkspace.PRO))
            assertTrue(runCatching { transfer.verify(prepared.stage) }.isFailure)
            assertEquals(3, rule.runOnIdle { work.packages })
            assertEquals(current, rule.runOnIdle { work.document.value })

            val malformed = media(owned, "broken.gzpropack", "application/octet-stream", exactStage.copyOf().apply {
                this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
            })
            val dirty = current.copy(layers = listOf(lower.copy(x = .3f), upper))
            rule.runOnIdle {
                work.document.value = dirty
                work.session.value = ProWorkspaceSession(documentEstablished = true, entryDocument = current,
                    resetDocument = reset, selectedLayer = 1)
                work.generation.intValue++
                work.import = malformed
            }
            option("Open Pro package…")
            waitText("Unsaved Pro changes")
            touch("Cancel")
            rule.runOnIdle {
                assertEquals(0, work.opens)
                assertEquals(dirty, work.document.value)
                assertTrue(work.session.value.history.undo.isEmpty())
            }
            option("Open Pro package…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Current work kept.", substring = true)
            rule.runOnIdle {
                assertEquals(1, work.opens)
                assertEquals(dirty, work.document.value)
                assertEquals(reset, work.session.value.resetDocument)
                assertTrue(work.session.value.history.undo.isEmpty())
                work.import = destination
            }
            option("Open Pro package…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Pro project package opened.")
            val opened = rule.runOnIdle {
                assertEquals(2, work.opens)
                assertEquals(1, work.session.value.selectedLayer)
                assertNull(work.session.value.saveTarget.savedRef)
                assertEquals(current, work.session.value.history.undo.single().document)
                ProStore.SavedProject(work.document.value, requireNotNull(work.session.value.resetDocument))
            }
            val copied = Uri.parse(opened.document.layers.first().uri)
            val copiedReset = Uri.parse(opened.resetDocument.layers.single().uri)
            managedBatch = copied.pathSegments[1]
            assertEquals(managedBatch, copiedReset.pathSegments[1])
            assertEquals(1, opened.document.layers.map { it.uri }.distinct().size)
            assertNotEquals(copied, copiedReset)
            assertNull(NativeWorkFiles(context).derivativeSha(copied))
            assertEquals(fingerprint, EmbeddedProSources.proof(context, copied))
            assertArrayEquals(red, read(copied))
            assertArrayEquals(blue, read(copiedReset))
            val approved = File(context.filesDir, "pro-package-sources-v1/" + managedBatch + "/accepted-v1")
            assertTrue(NativeWorkFiles.regular(approved))
            assertEquals(current.copy(layers = current.layers.map { it.copy(uri = copied.toString()) }), opened.document)
            assertEquals(reset.copy(layers = reset.layers.map { it.copy(uri = copiedReset.toString()) }), opened.resetDocument)

            for (uri in listOf(source, retired, artUri)) {
                assertEquals(1, resolver.delete(uri, null, null))
                owned.remove(uri)
            }
            assertTrue(requireNotNull(localArtwork).delete())
            localArtwork = null
            assertArrayEquals(artBytes, stickers.portable(choice.sha256) {}.source().use { it.readBytes() })
            assertFalse(stickers.list().any { it.sha256 == choice.sha256 })
            assertKnownOutput(opened.document)

            option("Save project")
            val field = rule.onNode(hasSetTextAction())
            field.performTextReplacement(name)
            field.assertTextContains(name, substring = false)
            touch("Save")
            rule.waitUntil(20_000) { work.session.value.saveTarget.savedRef?.name == name }
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(opened, saved.content)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
                work.destination = output
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            waitText(name)
            touch(name, scroll = true)
            rule.waitUntil(20_000) {
                work.document.value == opened.document && work.session.value.saveTarget.savedRef == saved.project
            }
            option("Export image…")
            touch("JPEG · JPG  ▾")
            touch("PNG · Lossless")
            touch("Save PNG")
            waitText("Exported 64 × 64.", substring = true)
            val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
            try { assertPixels(image) } finally { image.recycle() }
            assertArrayEquals(exactStage, read(destination))
            if (phase == "seed") {
                val row = JSONObject().put("pid", Process.myPid()).put("name", name)
                    .put("assets", requireNotNull(managedBatch))
                    .put("native", NativeWorkFiles.digest(
                        ProStore.encodeProject(opened.document, opened.resetDocument)))
                    .put("photo", copied.toString()).put("photoSha", NativeWorkFiles.digest(red))
                    .put("resetPhoto", copiedReset.toString()).put("resetSha", NativeWorkFiles.digest(blue))
                    .put("art", choice.sha256)
                val file = processReceipt()
                check(!file.exists())
                FileOutputStream(file).use { output ->
                    output.write(row.toString().toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                NativeWorkFiles.syncDirectory(context.filesDir)
                keepForReopen = true
            }
        } finally {
            mounted?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            journal.read(ExportWorkspace.PRO)?.takeIf { it.mime == EmbeddedProProjectFile.MIME }?.let {
                ProOraPreparedExport.decode(it)?.stage?.let(transfer::discard)
                journal.discard(it)
            }
            if (!keepForReopen) {
                ProStore.delete(context, name)
                managedBatch?.let(::deleteBatch)
            }
            localArtwork?.delete()
            owned.forEach { resolver.delete(it, null, null) }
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
        check(NativeWorkFiles.regular(receipt) && receipt.length() in 1..4096L)
        val record = JSONObject(receipt.readText())
        val name = record.getString("name")
        check(name.matches(Regex("Portable Pro [0-9]{10}")))
        val group = record.getString("assets")
        check(UUID.fromString(group).toString() == group)
        val work = Work(ProDocument(), ProDocument())
        work.session.value = ProWorkspaceSession()
        var attached = false
        try {
            assertNotEquals(record.getInt("pid"), Process.myPid())
            mount(work)
            attached = true
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            waitText(name)
            touch(name, scroll = true)
            rule.waitUntil(20_000) { work.session.value.saveTarget.savedRef?.name == name }
            val project = rule.runOnIdle {
                ProStore.SavedProject(work.document.value, requireNotNull(work.session.value.resetDocument))
            }
            assertEquals(record.getString("native"),
                NativeWorkFiles.digest(ProStore.encodeProject(project.document, project.resetDocument)))
            val source = Uri.parse(record.getString("photo"))
            val reset = Uri.parse(record.getString("resetPhoto"))
            assertTrue(project.document.layers.all { Uri.parse(it.uri) == source })
            assertEquals(reset, Uri.parse(project.resetDocument.layers.single().uri))
            assertEquals(record.getString("photoSha"), NativeWorkFiles.digest(read(source)))
            assertEquals(record.getString("resetSha"), NativeWorkFiles.digest(read(reset)))
            val art = record.getString("art")
            val original = RegularCustomStickerStore(context).portable(art) {}
            assertEquals(art, original.source().use { NativeWorkFiles.digest(it.readBytes()) })
            assertKnownOutput(project.document)
        } finally {
            if (attached) {
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, name)
            deleteBatch(group)
            receipt.delete()
        }
    }

    private fun processReceipt(): File = File(context.filesDir, "pro-embedded-process-fixture.json")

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

    private fun mount(work: Work) {
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                ) {
                    val intent = contract.createIntent(context, input)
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
        rule.setContent {
            if (work.mounted.value) key(work.generation.intValue) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(work.document.value, { work.document.value = it }, {}, {},
                            work.session.value, { work.session.value = it })
                    }
                }
            }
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

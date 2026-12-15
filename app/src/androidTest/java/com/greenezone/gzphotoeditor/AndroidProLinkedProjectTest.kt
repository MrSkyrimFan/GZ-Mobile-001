package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.ProViewport
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProLinkedProjectTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver
    private val size = ProPixelSize(64, 64)

    private class Work(
        val context: Context, val name: String, current: ProDocument, reset: ProDocument
    ) {
        val document = mutableStateOf(current)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true, entryDocument = current,
            resetDocument = reset, selectedLayer = 1))
        val generation = mutableIntStateOf(0)
        val mounted = mutableStateOf(true)
        var archive: Uri? = null
        var photo: Uri? = null
        var target: Uri? = null
        var archivePicks = 0
        var sourcePicks = 0
    }

    @Test fun actualLinkedFileReportsUnresolvedSourcesAndNamedRelinkPreservesOwnedNativeEdits() {
        val app = rule.activity
        val folder = Files.createTempDirectory(app.cacheDir.toPath(), "pro-linked-project-route").toFile()
        val environment = object : ContextWrapper(app) {
            override fun getFilesDir() = File(folder, "files").apply { mkdirs() }
            override fun getCacheDir() = File(folder, "cache").apply { mkdirs() }
        }
        val nativeName = "Link test " + System.nanoTime().toString().takeLast(10)
        val owned = mutableListOf<Uri>()
        var active: Work? = null
        val permissionsBefore = storedReadPermissions()
        try {
            val red = png(Color.RED)
            val blue = png(Color.BLUE)
            val wrong = png(Color.GREEN)
            val first = media(owned, "first.png", "image/png", red)
            val reserve = media(owned, "reserve.png", "image/png", blue)
            val moved = media(owned, "moved.png", "image/png", red)
            val again = media(owned, "again.png", "image/png", red)
            val retainedBlue = media(owned, "reset-copy.png", "image/png", blue)
            val incorrect = media(owned, "different.png", "image/png", wrong)
            val linkedFile = media(owned, "portable.gzprolink", "application/octet-stream", byteArrayOf())
            val decodedPng = media(owned, "actual.png", "image/png", byteArrayOf(11, 13))
            val proof = source(red)
            val lower = image(first, id(1), "Bottom original")
            val upperSource = image(first, id(2), "Masked original")
            val upper = upperSource.copy(
                paintedMask = ProPaintedMask(id(10), id(2), requireNotNull(upperSource.nativePlacementId), proof,
                    ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .14f, 0)))),
                effectStack = ProEffectStack(requireNotNull(upperSource.effectOwner()),
                    listOf(ProEffectInstance(id(11), ProPixelEffect.INVERT)))
            )
            val group = ProLayerNode.Group(id(9), "Editable links",
                listOf(ProLayerNode.Layer(id(1)), ProLayerNode.Layer(id(2))))
            val current = ProDocument(listOf(lower, upper), background = ProBackground.TRANSPARENT, canvasSize = size,
                layerTree = ProLayerTree(listOf(group)))
            val sourceReset = image(reserve, id(3), "Reset blue")
            val reset = ProDocument(listOf(image(first, id(4), "Reset red"), sourceReset),
                background = ProBackground.TRANSPARENT, canvasSize = size)
            val work = Work(environment, nativeName, current, reset)
            active = work
            work.target = linkedFile
            mount(work)

            option("Export linked Pro file…")
            waitText("Export linked Pro project")
            touch("Choose destination…")
            waitText("Linked Pro project file exported.", substring = true)
            assertEquals(current, rule.runOnIdle { work.document.value })
            val archive = bytes(linkedFile)
            verifyRecipeOnly(archive)
            val decodedPlan = LinkedProProjectFile.read(environment, archive.inputStream()) {}
            assertEquals(2, decodedPlan.slots.size)
            val redIndex = decodedPlan.slots.indexOfFirst { it.source == proof } + 1
            val blueIndex = decodedPlan.slots.indexOfFirst { it.source == source(blue) } + 1
            assertTrue(redIndex in 1..2 && blueIndex in 1..2 && redIndex != blueIndex)
            assertEquals(listOf("Bottom original", "Masked original"),
                decodedPlan.slots[redIndex - 1].currentNames)
            assertEquals(listOf("Reset red"), decodedPlan.slots[redIndex - 1].resetNames)
            assertArrayEquals(red, bytes(first))
            assertArrayEquals(blue, bytes(reserve))
            val corrupted = media(owned, "corrupt.gzprolink", "application/octet-stream", archive + byteArrayOf(33))
            val dirty = current.copy(layers = current.layers.mapIndexed { i, layer ->
                if (i == 0) layer.copy(x = .375f) else layer
            })
            rule.runOnIdle {
                work.document.value = dirty
                work.session.value = ProWorkspaceSession(documentEstablished = true, entryDocument = current,
                    selectedLayer = 1, resetDocument = reset)
                work.generation.intValue++
                work.archive = corrupted
            }

            option("Open linked Pro file…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Current work kept.", substring = true)
            rule.runOnIdle {
                assertEquals(dirty, work.document.value)
                assertEquals(reset, work.session.value.resetDocument)
                assertTrue(work.session.value.history.undo.isEmpty())
                work.archive = linkedFile
            }
            option("Open linked Pro file…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Relink original photos")
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            choose(work, redIndex, null)
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            choose(work, redIndex, incorrect)
            waitText("This file differs from the recorded original.", substring = true)
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            touch("Cancel")
            waitText("Linked originals canceled.", substring = true)
            assertEquals(dirty, rule.runOnIdle { work.document.value })
            assertEquals(permissionsBefore, storedReadPermissions())

            option("Open linked Pro file…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Relink original photos")
            choose(work, redIndex, moved)
            waitText("Change original $redIndex…")
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            choose(work, blueIndex, retainedBlue)
            waitText("Change original $blueIndex…")
            press("pro-link-confirm", scroll = false)
            waitText("Linked Pro project opened.")
            val expected = current.copy(layers = current.layers.map {
                it.copy(uri = moved.toString(), originalIdentity = proof)
            })
            val expectedReset = reset.copy(layers = listOf(
                reset.layers.first().copy(uri = moved.toString(), originalIdentity = proof),
                sourceReset.copy(uri = retainedBlue.toString(), originalIdentity = source(blue))
            ))
            rule.runOnIdle {
                assertEquals(expected, work.document.value)
                assertEquals(expectedReset, work.session.value.resetDocument)
                assertEquals(1, work.session.value.selectedLayer)
                assertEquals(current, work.session.value.history.undo.single().document)
            }
            verifyNativeWire(current, expected, expectedReset)
            for (uri in listOf(first, reserve)) {
                assertEquals(1, resolver.delete(uri, null, null))
                owned.remove(uri)
            }
            saveName(work, nativeName)
            val saved = requireNotNull(ProStore.loadNamed(environment, nativeName))
            val beforePixels = export(work, decodedPng)
            assertKnown(beforePixels)

            requireNotNull(resolver.openOutputStream(moved, "wt")).use { it.write(wrong) }
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(nativeName, scroll = true)
            rule.waitUntil(20_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
            }
            waitText("This linked original changed. Relink the matching photo in Layers.")
            rule.openProTool("Layers")
            touch("Relink original…", scroll = true)
            waitText("Relink original photo")
            choose(work, 1, moved)
            waitText("This file differs from the recorded original.", substring = true)
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            choose(work, 1, again)
            waitText("Change original 1…")
            press("pro-link-confirm", scroll = false)
            waitText("Original relinked. Layer edits preserved.")
            val after = expected.copy(layers = expected.layers.map { it.copy(uri = again.toString()) })
            val afterReset = expectedReset.copy(layers = listOf(
                expectedReset.layers.first().copy(uri = again.toString()), expectedReset.layers.last()
            ))
            rule.runOnIdle {
                assertEquals(after, work.document.value)
                assertEquals(afterReset, work.session.value.resetDocument)
                assertEquals(saved.project, work.session.value.saveTarget.savedRef)
                assertEquals(expected, work.session.value.history.undo.last().document)
            }
            assertArrayEquals(beforePixels, export(work, decodedPng))
            option("Save project")
            waitText("Editable Pro project saved")
            val continued = requireNotNull(ProStore.loadNamed(environment, nativeName))
            assertEquals(after, continued.content.document)
            assertEquals(afterReset, continued.content.resetDocument)
            rule.runOnIdle {
                assertEquals(3, work.archivePicks)
                assertEquals(6, work.sourcePicks)
            }
            assertEquals(permissionsBefore, storedReadPermissions())
            assertArrayEquals(red, bytes(again))
            assertArrayEquals(wrong, bytes(moved))
            assertArrayEquals(blue, bytes(retainedBlue))
            assertArrayEquals(archive, bytes(linkedFile))
        } finally {
            active?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(environment, nativeName)
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun linkRecipeRejectsMalformedDataWithoutPublishingPartialBindings() {
        val document = ProDocument(background = ProBackground.TRANSPARENT, canvasSize = size)
        val raw = ByteArrayOutputStream().also {
            LinkedProProjectFile.write(rule.activity, ProStore.SavedProject(document, document), null, it) {}
        }.toByteArray()
        verifyRecipeOnly(raw)
        val opened = LinkedProProjectFile.read(rule.activity, raw.inputStream()) {}
        assertTrue(opened.slots.isEmpty())
        opened.resolve(rule.activity, emptyMap()) {}.use { linked ->
            assertEquals(document, linked.project.document)
        }
        val changed = raw.copyOf().apply {
            this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
        }
        for (invalid in listOf(raw.copyOf(raw.size - 2), changed, raw + byteArrayOf(1))) {
            assertThrows(java.io.IOException::class.java) {
                LinkedProProjectFile.read(rule.activity, invalid.inputStream()) {}
            }
        }
    }

    @Test fun linkedContinuationKeepsExactSourceAndExposureRecordsWithoutSenderState() {
        val canvas = ProPixelSize(16, 12)
        fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        fun sha(bytes: ByteArray) = hash(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        fun reference(mode: NativeWorkMode, bytes: ByteArray) = NativeRevisionRef(mode, sha(bytes), bytes.size.toLong())
        fun proBytes(document: ProDocument) = ProStore.encode(document).toByteArray(Charsets.UTF_8)
        fun recipeBytes(recipe: EditDocument) = EditDocumentCodec.encodeBounded(recipe).toByteArray(Charsets.UTF_8)
        fun png16(alpha: Float) = ByteArrayOutputStream().also { output ->
            PrecisionPng16.writeLinearSrgb(canvas.width, canvas.height, output, hasAlpha = true) { _, row ->
                for (x in 0 until canvas.width) {
                    row[x * 4] = .125f
                    row[x * 4 + 1] = .25f
                    row[x * 4 + 2] = .375f
                    row[x * 4 + 3] = alpha
                }
            }
        }.toByteArray()
        fun precision(bytes: ByteArray) = ProPrecisionPngRef(
            ProMaskSourceRef(sha(bytes), bytes.size.toLong(), canvas), RegularWorkingProfile.SRGB
        )
        val original = precision(png16(1f))
        val expectedDerivative = precision(png16(.5f))
        assertNotEquals(original.source.sha256, expectedDerivative.source.sha256)

        val originalUri = Uri.parse("content://sender.invalid/owner-original")
        val derivativeUri = Uri.parse("content://sender.invalid/owner-render")
        val selectedId = id(41)
        val placementId = id(42)
        val layer = ProImageGeometry.recordImport(
            ProLayer(originalUri.toString(), name = "Original photo", layerId = selectedId, precisionPng16 = original),
            canvas, placementId = placementId
        )
        val base = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT,
            canvasSize = canvas, sourceAspectRatio = canvas.aspect)
        val neutral = base.copy(sourceCanvasSetup = ProCanvasSetup.from(base))
        val parent = neutral.copy(layers = listOf(layer.copy(opacity = .5f)))
        val parentRef = reference(NativeWorkMode.PRO, proBytes(parent))
        val originProRef = reference(NativeWorkMode.PRO, proBytes(neutral))
        val neutralRecipe = EditDocument()
        val exposure = EditDocument(grade = Grade(exposure = -1f))
        val originRegularRef = reference(NativeWorkMode.REGULAR, recipeBytes(neutralRecipe))
        val exposureRef = reference(NativeWorkMode.REGULAR, recipeBytes(exposure))
        val finish = ProLinkedFinishRef(exposureRef.sha, canvas, canvas, parentRef.sha, expectedDerivative.source.sha256)
        val current = parent.copy(linkedFinishes = listOf(finish))
        val derivative = NativeDerivativeRef(
            derivativeUri, canvas, expectedDerivative.source.sha256, parentRef, expectedDerivative.source.bytes,
            hasAlpha = true, precisionPng16 = expectedDerivative
        )
        val proOwner = id(85)
        val named = NamedProjectRef(ProjectKind.PRO, id(86), "Sender-only save", "a".repeat(64))
        val target = ProSaveTarget(name = named.name, savedRef = named, nativeOwnerId = proOwner)
        val pro = NativeProState(
            ownerId = proOwner, document = current, documentEstablished = true, contentRevision = 2,
            sourceRevision = 0, selectedLayer = 0, saveTarget = target, nextWorkId = 1,
            entry = neutral, reset = neutral, baselines = mapOf(0L to ProWorkBaseline(neutral, current)),
            history = ProHistory(undo = listOf(ProHistoryEntry(parent, neutral, 0, target)))
        )
        val regular = NativeRegularState(
            ownerId = id(87), sourceId = derivative.sha, sourceRevision = 0, contentRevision = 1,
            uri = derivativeUri, document = exposure, entry = neutralRecipe, clean = neutralRecipe, reset = neutralRecipe,
            history = EditHistory(undo = listOf(neutralRecipe)), savedRef = null,
            precision = ProPrecisionBridge.typedIdentity(expectedDerivative)
        )
        val link = NativeWorkLink(ownedPlacementId = placementId, regularOrigin = originRegularRef,
            proOrigin = originProRef, derivative = derivative, regularInput = canvas, precisionProfile = RegularWorkingProfile.SRGB)
        val state = NativeWorkState(id(88), NativeWorkMode.PRO, regular, pro, link)

        val raw = ByteArrayOutputStream().also {
            LinkedProProjectFile.writeContinuation(state, parent, neutral, selectedId, it) {}
        }.toByteArray()
        val magic = "GZPRO-LINKED-2\n".toByteArray(Charsets.US_ASCII)
        val archive = DataInputStream(raw.inputStream())
        assertArrayEquals(magic, ByteArray(magic.size).also { archive.readFully(it) })
        val length = archive.readInt()
        val digest = ByteArray(32).also { archive.readFully(it) }
        val body = ByteArray(length).also { archive.readFully(it) }
        assertEquals(-1, archive.read())
        assertArrayEquals(hash(body), digest)
        val data = DataInputStream(body.inputStream())
        assertEquals(selectedId, data.readUTF())
        for (ref in listOf(parentRef, originProRef, originRegularRef)) {
            assertEquals(ref.sha, data.readUTF())
            assertEquals(ref.bytes, data.readLong())
        }
        assertEquals(expectedDerivative.source.sha256, data.readUTF())
        assertEquals(expectedDerivative.source.bytes, data.readLong())
        assertEquals(canvas.width, data.readInt())
        assertEquals(canvas.height, data.readInt())
        assertEquals(1, data.readUnsignedByte())
        assertEquals("SRGB", data.readUTF())
        val slot = "content://pro-embedded-source.invalid/original/" + original.source.sha256
        fun redacted(document: ProDocument) = document.copy(layers = listOf(document.layers.single().copy(uri = slot)))
        fun record(): ByteArray = ByteArray(data.readInt()).also { data.readFully(it) }
        for (document in listOf(current, neutral, parent, neutral)) {
            assertArrayEquals(proBytes(redacted(document)), record())
        }
        assertArrayEquals(recipeBytes(exposure), record())
        assertEquals(-1, data.read())
        val readable = body.toString(Charsets.UTF_8)
        for (senderOnly in listOf("sender.invalid", proOwner, regular.ownerId, state.id, named.id, named.name, named.version)) {
            assertFalse("Sender-local state leaked: $senderOnly", readable.contains(senderOnly))
        }

        val parsed = LinkedProProjectFile.readArchive(
            rule.activity, raw.inputStream(), checkActive = {}
        ) as LinkedProProjectFile.Continuation
        assertEquals(selectedId, parsed.selectedLayerId)
        assertEquals(original, parsed.original)
        assertEquals(expectedDerivative, parsed.expectedDerivative)
        assertTrue(parsed.expectedDerivativeHasAlpha)
        assertEquals(redacted(current), parsed.current)
        assertEquals(redacted(parent), parsed.opacityParent)
        assertEquals(redacted(neutral), parsed.reset)
        assertEquals(redacted(neutral), parsed.originPro)
        assertEquals(parentRef, parsed.parentRef)
        assertEquals(originProRef, parsed.originProRef)
        assertEquals(originRegularRef, parsed.originRegularRef)
        assertEquals(exposure, parsed.exposure)
        val withoutSelection = ByteArrayOutputStream().also {
            LinkedProProjectFile.writeContinuation(state, parent, neutral, null, it) {}
        }.toByteArray()
        val unselected = LinkedProProjectFile.readArchive(
            rule.activity, withoutSelection.inputStream(), checkActive = {}
        ) as LinkedProProjectFile.Continuation
        assertNull(unselected.selectedLayerId)
        assertEquals(parsed.current, unselected.current)

        val missingSelection = body.copyOf().apply { this[1 + selectedId.length] = '9'.code.toByte() }
        val wrongSelection = ByteArrayOutputStream().also { output ->
            DataOutputStream(output).apply {
                write(magic)
                writeInt(missingSelection.size)
                write(hash(missingSelection))
                write(missingSelection)
            }
        }.toByteArray()
        val damaged = raw.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        for (invalid in listOf(raw.copyOf(raw.size - 1), raw + byteArrayOf(0), damaged, wrongSelection)) {
            assertThrows(IOException::class.java) {
                LinkedProProjectFile.readArchive(rule.activity, invalid.inputStream()) {}
            }
        }
        val rejected = ByteArrayOutputStream()
        assertThrows(IOException::class.java) {
            LinkedProProjectFile.writeContinuation(state, neutral, neutral, selectedId, rejected) {}
        }
        assertEquals(0, rejected.size())

        val legacy = ProDocument(background = ProBackground.TRANSPARENT, canvasSize = size)
        val legacyArchive = ByteArrayOutputStream().also {
            LinkedProProjectFile.write(rule.activity, ProStore.SavedProject(legacy, legacy), null, it) {}
        }.toByteArray()
        verifyRecipeOnly(legacyArchive)
        val standalone = LinkedProProjectFile.readArchive(
            rule.activity, legacyArchive.inputStream(), checkActive = {}
        ) as LinkedProProjectFile.Archive.Standalone
        assertTrue(standalone.plan.slots.isEmpty())
    }

    @Test fun mountedLinkedContinuationRefusesStaleReceiverAndReopensExactExposure() {
        val workspace = RegularDngWorkspace.providerBacked(rule.activity)
        try {
            MountedLinkedContinuation(workspace).verify()
        } finally {
            workspace.close()
        }
    }

    private data class ContinuationMedia(
        val senderSource: Uri,
        val receiverSource: Uri,
        val wrongSource: Uri,
        val previousSource: Uri,
        val competingSource: Uri,
        val archiveUri: Uri,
        val mismatchedUri: Uri,
        val output: Uri
    )

    private data class ExportedContinuation(val bytes: ByteArray, val plan: LinkedProProjectFile.Continuation)

    private data class ContinuationReceiverSeeds(
        val previous: NativeWorkState,
        val competing: NativeWorkState,
        val savedPrevious: NamedProject<ProStore.SavedProject>
    )

    private data class RetainedContinuationReceiver(val catalog: NativeWorkCatalog, val work: NativeWorkLoaded)

    private inner class MountedLinkedContinuation(workspace: RegularDngWorkspace) {
        private val context = workspace.storage
        private val store = workspace.store
        private val files = NativeWorkFiles(context)
        private val owned = mutableListOf<Uri>()
        private val stamp = System.nanoTime()
        private val nameSuffix = stamp.toString().takeLast(6)
        private val senderName = "Link sender $nameSuffix"
        private val previousName = "Link previous $nameSuffix"
        private val competingName = "Link competing $nameSuffix"
        private val receivedName = "Link received $nameSuffix"
        private val frame = ProPixelSize(16, 12)
        private val competingViewport = ProViewport(1f, .5f, .5f)
        private val sentinel = byteArrayOf(11, 13)
        private val raw = continuationPng(frame, stamp)
        private val wrongRaw = continuationPng(frame, stamp xor 8192)
        private val originalIdentity = ProPrecisionPngRef(
            ProMaskSourceRef(NativeWorkFiles.digest(raw), raw.size.toLong(), frame), RegularWorkingProfile.SRGB
        )
        private val permissions = storedReadPermissions()
        private val picker = ContinuationPicker()
        private val mounted = mutableStateOf(false)
        private val restorePhase = AtomicReference<String?>()
        private var phase = "sender setup"
        private var mountedOnce = false
        private var originalCatalog: NativeWorkCatalog? = null

        fun verify() {
            var primaryFailure: AssertionError? = null
            try {
                exercise()
            } catch (failure: Throwable) {
                val annotated = AssertionError("S07 Phase $phase: ${failure.message}", failure)
                primaryFailure = annotated
                throw annotated
            } finally {
                try {
                    tearDown()
                } catch (failure: Throwable) {
                    val primary = primaryFailure ?: throw failure
                    primary.addSuppressed(failure)
                }
            }
        }

        private fun exercise() {
            assertFalse(raw.contentEquals(wrongRaw))
            val prior = runBlocking { requiredContinuation(store.recover(), "original catalog") }
            originalCatalog = prior
            val existingDerivatives = File(files.root, "derivatives").list().orEmpty().toSet()
            val existingRecords = File(files.root, "records").list().orEmpty().toSet()
            val media = createMedia()
            val sender = seedSender(media, prior)
            registerContent()
            val archive = exportSender(media, sender)
            val receivers = retireSenderAndSeedReceiver(media, sender, archive.plan, existingDerivatives, existingRecords)
            val competing = rejectStaleReceiver(media, receivers)
            rejectWrongOriginal(media, competing)
            rejectDifferentDerivative(media, competing, sender)
            val received = openContinuation(media, receivers, sender, archive.plan)
            val saved = saveReceivedProject()
            val reopened = reopenReceivedProject(receivers, sender.derivative.sha, received, saved)
            exportFinishedPng(media, reopened)
            verifyCustody(media, sender, archive, receivers, saved)
        }

        private fun createMedia(): ContinuationMedia = ContinuationMedia(
            senderSource = media(owned, "sender.png", "image/png", raw),
            receiverSource = media(owned, "recipient.png", "image/png", raw),
            wrongSource = media(owned, "wrong-source.png", "image/png", wrongRaw),
            previousSource = media(owned, "previous.png", "image/png", png(Color.BLUE)),
            competingSource = media(owned, "competing.png", "image/png", png(Color.GREEN)),
            archiveUri = media(owned, "continuation.gzprolink", LinkedProProjectFile.MIME, byteArrayOf()),
            mismatchedUri = media(owned, "mismatched.gzprolink", LinkedProProjectFile.MIME, byteArrayOf()),
            output = media(owned, "received.png", "image/png", sentinel)
        )

        private fun seedSender(media: ContinuationMedia, priorCatalog: NativeWorkCatalog): ContinuationSender {
            val sender = runBlocking {
                val prepared = prepareContinuationSender(context, store, media.senderSource, originalIdentity, senderName)
                val prior = priorCatalog.active?.let {
                    requiredContinuation(store.prepare(requiredContinuation(store.load(it.ref), "park prior").state),
                        "prepare prior root")
                }
                try {
                    publishContinuationRoot(store, priorCatalog, prepared.state, displaced = prior)
                } finally {
                    prior?.let { store.release(it) }
                }
                prepared
            }
            requireNotNull(resolver.openOutputStream(media.mismatchedUri, "wt")).use { it.write(sender.mismatched) }
            return sender
        }

        private fun registerContent() {
            rule.setContent {
                if (mounted.value) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(
                                recoverStandaloneRegular = true,
                                onNativeRestoreStage = { restorePhase.set(it) }
                            )
                        }
                    }
                }
            }
            mountedOnce = true
        }

        private fun phase(next: String) {
            phase = next
            Log.i("GzLinkedContinuation", "Phase $next")
        }

        private fun mount() {
            rule.runOnIdle {
                restorePhase.set(null)
                mounted.value = true
            }
            try {
                rule.waitUntil("Waiting for native editor at $phase", 20_000) {
                    restorePhase.get() == "Editor marked ready"
                }
            } catch (failure: Exception) {
                throw AssertionError("Native editor at $phase last reached ${restorePhase.get()}", failure)
            }
        }

        private fun unmount() {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
        }

        private fun exportSender(media: ContinuationMedia, sender: ContinuationSender): ExportedContinuation {
            phase("export actual sender archive")
            mount()
            option("Export linked Pro file…")
            waitText("Export linked Pro project")
            touch("Choose destination…")
            deliverContinuation(picker, ContinuationPick.ARCHIVE_DESTINATION, media.archiveUri) {
                assertArrayEquals(byteArrayOf(), bytes(media.archiveUri))
            }
            waitText("Linked Pro project file exported.", substring = true)
            val archive = bytes(media.archiveUri)
            val plan = LinkedProProjectFile.readArchive(context, archive.inputStream()) {}
                as LinkedProProjectFile.Continuation
            assertEquals(originalIdentity, plan.original)
            assertEquals(sender.derivative.precisionPng16, plan.expectedDerivative)
            assertEquals(sender.derivative.parent, plan.parentRef)
            assertEquals(sender.state.link?.proOrigin, plan.originProRef)
            assertFalse(archive.toString(Charsets.UTF_8).contains(media.senderSource.toString()))
            assertFalse(archive.toString(Charsets.UTF_8).contains(senderName))
            assertArrayEquals(raw, bytes(media.senderSource))
            return ExportedContinuation(archive, plan)
        }

        private fun retireSenderAndSeedReceiver(
            media: ContinuationMedia, sender: ContinuationSender, plan: LinkedProProjectFile.Continuation,
            existingDerivatives: Set<String>, existingRecords: Set<String>
        ): ContinuationReceiverSeeds {
            phase("retire sender and set previous receiver")
            unmount()
            val retiredSender = runBlocking {
                val active = requiredContinuation(store.recover(), "retire sender")
                val root = requireNotNull(active.active).ref
                assertEquals(sender.state.id, root.id)
                requiredContinuation(store.delete(active.revision, root), "retire sender root")
            }
            assertTrue(ProStore.delete(context, senderName))
            val senderFile = files.derivative(sender.derivative.sha)
            assertFalse("Sender derivative was present before this fixture", senderFile.name in existingDerivatives)
            assertTrue("Sender derivative was not removable after retiring its roots", senderFile.delete())
            assertFalse(senderFile.exists())
            for (senderRef in listOf(plan.parentRef, plan.originProRef)) {
                val record = files.record(senderRef.sha)
                assertFalse("Sender preimage was present before this fixture", record.name in existingRecords)
                assertTrue("Sender-specific record was not removable: ${senderRef.sha}", record.delete())
            }
            val previous = continuationReceiver(context, media.previousSource, size, previousName, 51)
            val competing = continuationReceiver(
                context, media.competingSource, size, competingName, 61, viewport = competingViewport
            )
            val savedPrevious = requireNotNull(ProStore.loadNamed(context, previousName))
            runBlocking { publishContinuationRoot(store, retiredSender, previous) }
            return ContinuationReceiverSeeds(previous, competing, savedPrevious)
        }

        private fun rejectStaleReceiver(
            media: ContinuationMedia, receivers: ContinuationReceiverSeeds
        ): RetainedContinuationReceiver {
            phase("reject late original after the receiver owner changes")
            mount()
            openContinuationArchive(picker, media.archiveUri)
            press("pro-link-choose-1", scroll = true)
            awaitContinuationPicker(picker, ContinuationPick.ORIGINAL)
            val competing = runBlocking {
                val prior = requiredContinuation(store.recover(), "receiver at held original picker")
                val previousRef = requireNotNull(prior.active).ref
                assertEquals("held picker owner", receivers.previous.id, previousRef.id)
                val activeWork = requiredContinuation(store.load(previousRef), "mounted previous receiver")
                assertEquals(receivers.previous.pro?.ownerId, activeWork.state.pro?.ownerId)
                val revision = prior.revision + 1
                val ref = NativeWorkRef(receivers.competing.id, revision)
                val expectedCatalog = prior.copy(
                    revision = revision,
                    active = NativeWorkSummary(ref, NativeWorkMode.PRO, setOf(NativeWorkMode.PRO)),
                    route = NativeWorkMode.PRO
                )
                assertEquals("controlled competing receiver publication", expectedCatalog,
                    publishContinuationRoot(store, prior, receivers.competing))
                RetainedContinuationReceiver(expectedCatalog, NativeWorkLoaded(ref, receivers.competing))
            }
            deliverContinuation(picker, ContinuationPick.ORIGINAL, media.receiverSource)
            // The dialog may detect the lost owner on selection or when Confirm attempts publication.
            val stale = "The current work changed. Cancel and open the linked project again."
            val confirm = rule.onNodeWithTag("pro-link-confirm")
            rule.waitUntil("Phase $phase: correct original neither confirmed nor refused", 20_000) {
                rule.onAllNodesWithText(stale).fetchSemanticsNodes().isNotEmpty() ||
                    rule.onAllNodes(hasTestTag("pro-link-confirm") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            if (rule.onAllNodesWithText(stale).fetchSemanticsNodes().isEmpty()) {
                confirm.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }
            waitText(stale)
            touch("Cancel")
            rule.openProTool("Layers")
            waitText("Layer 51")
            rule.onNodeWithText("Layer 51", substring = false).assertIsDisplayed()
            assertContinuationRetained(store, competing, permissions, "after the late matching result")
            assertEquals(receivers.savedPrevious, ProStore.loadNamed(context, previousName))
            return competing
        }

        private fun rejectWrongOriginal(media: ContinuationMedia, competing: RetainedContinuationReceiver) {
            phase("verify mounted competing receiver before the wrong-original picker")
            unmount()
            mount()
            waitText("Layer 61")
            rule.onNodeWithTag("pro-layer-0").assertIsDisplayed().assertIsSelected()
                .assertTextContains("Layer 61", substring = false)
            rule.onNodeWithTag("pro-canvas").assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(ProViewportSemanticsKey, competingViewport))
            rule.waitForIdle()
            assertContinuationRetained(store, competing, permissions, "after mounting the competing receiver")

            phase("reject wrong original and preserve competing receiver")
            openContinuationArchive(picker, media.archiveUri)
            assertContinuationRetained(store, competing, permissions, "before choosing the wrong original")
            chooseContinuationOriginal(picker, media.wrongSource)
            waitText("This file differs from the recorded original. Choose a matching copy.")
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            assertContinuationRetained(store, competing, permissions, "after the wrong original was refused")
            touch("Cancel")
            assertContinuationRetained(store, competing, permissions, "after canceling the wrong-original dialog")
        }

        private fun rejectDifferentDerivative(
            media: ContinuationMedia, competing: RetainedContinuationReceiver, sender: ContinuationSender
        ) {
            phase("reject a matched original when reconstruction differs")
            openContinuationArchive(picker, media.mismatchedUri)
            chooseContinuationOriginal(picker, media.receiverSource)
            waitText("Change original 1…")
            press("pro-link-confirm", scroll = false)
            waitText("The original matches, but the linked image could not be rebuilt. Choose a different linked project.")
            touch("Cancel")
            assertContinuationRetained(store, competing, permissions, "after the reconstruction refusal")
            // A failed comparison may leave an unreferenced content-addressed cache entry.
            // This exact newly created test asset must not be able to satisfy the fresh case.
            val senderFile = files.derivative(sender.derivative.sha)
            if (senderFile.exists()) assertTrue(senderFile.delete())
            assertFalse(senderFile.exists())
        }

        private fun openContinuation(
            media: ContinuationMedia, receivers: ContinuationReceiverSeeds,
            sender: ContinuationSender, plan: LinkedProProjectFile.Continuation
        ): NativeWorkLoaded {
            phase("open the correct original and verify one local continuation")
            openContinuationArchive(picker, media.archiveUri)
            chooseContinuationOriginal(picker, media.receiverSource)
            waitText("Change original 1…")
            press("pro-link-confirm", scroll = false)
            waitText("Linked Pro project opened.")
            val received = awaitContinuationRoot(store, "fresh received owner") {
                it.id != sender.state.id && it.id != receivers.previous.id && it.id != receivers.competing.id &&
                    it.link?.derivative?.sha == sender.derivative.sha
            }
            assertReceivedContinuation(context, received.state, sender, plan, media.receiverSource)
            assertEquals(permissions, storedReadPermissions())
            assertEquals(0, runBlocking { store.outstandingStageLeasesForTest() })
            return received
        }

        private fun saveReceivedProject(): NamedProject<ProStore.SavedProject> {
            phase("save and reopen the recipient's named project")
            option("Save project")
            val name = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            name.performTextReplacement(receivedName)
            name.assertTextContains(receivedName, substring = false)
            touch("Save")
            waitText("Editable Pro project saved", substring = true)
            val saved = requireNotNull(ProStore.loadNamed(context, receivedName))
            assertEquals(receivedName, saved.project.name)
            assertNotNull("Receiver named project must retain its linked native work", saved.content.linkedWork)
            return saved
        }

        private fun reopenReceivedProject(
            receivers: ContinuationReceiverSeeds, derivativeSha: String, received: NativeWorkLoaded,
            saved: NamedProject<ProStore.SavedProject>
        ): NativeWorkLoaded {
            option("Open project…")
            waitText(competingName)
            touch(competingName, scroll = true)
            val away = awaitContinuationRoot(store, "mounted competing named project") {
                it.pro?.saveTarget?.savedRef?.name == competingName && it.pro?.document == receivers.competing.pro?.document
            }
            assertNotEquals(received.state.id, away.state.id)
            option("Open project…")
            waitText(receivedName)
            touch(receivedName, scroll = true)
            val reopened = awaitContinuationRoot(store, "reopened recipient's exact saved ref") {
                it.pro?.saveTarget?.savedRef == saved.project && it.link?.derivative?.sha == derivativeSha
            }
            assertNotEquals(received.state.pro?.ownerId, reopened.state.pro?.ownerId)
            assertNotEquals(received.state.regular?.ownerId, reopened.state.regular?.ownerId)
            assertEquals(received.state.pro?.document, reopened.state.pro?.document)
            assertEquals(received.state.pro?.reset, reopened.state.pro?.reset)
            assertEquals(received.state.link, reopened.state.link)
            assertEquals(saved, ProStore.loadNamed(context, receivedName))
            return reopened
        }

        private fun exportFinishedPng(media: ContinuationMedia, reopened: NativeWorkLoaded) {
            phase("render named continuation through actual Bring and native PNG")
            rule.openProTool("Layers")
            waitText("Preview finished output")
            touch("Preview finished output")
            waitText("Edit native layers")
            rule.onNodeWithContentDescription("Choose editing workspace").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            touch("Photo editing")
            waitText("Switch to Photo editing?")
            touch("Bring current work")
            val rendered = awaitContinuationRoot(store, "finished input on Regular") {
                it.mode == NativeWorkMode.REGULAR && it.regular?.precision != null
            }
            assertEquals(EditDocument(), rendered.state.regular?.document)
            assertEquals(reopened.state.pro?.document, rendered.state.pro?.document)
            option("Export image…")
            deliverContinuation(picker, ContinuationPick.PNG_DESTINATION, media.output) {
                assertArrayEquals(sentinel, bytes(media.output))
            }
            waitText("Saved 16 × 12 · 16-bit PNG", substring = true)
            assertContinuationPng(bytes(media.output), frame, intArrayOf(18173, 25465, 30816, 32768))
        }

        private fun verifyCustody(
            media: ContinuationMedia, sender: ContinuationSender, archive: ExportedContinuation,
            receivers: ContinuationReceiverSeeds, saved: NamedProject<ProStore.SavedProject>
        ) {
            assertEquals(saved, ProStore.loadNamed(context, receivedName))
            assertEquals(receivers.savedPrevious, ProStore.loadNamed(context, previousName))
            assertArrayEquals(raw, bytes(media.senderSource))
            assertArrayEquals(raw, bytes(media.receiverSource))
            assertArrayEquals(wrongRaw, bytes(media.wrongSource))
            assertArrayEquals(archive.bytes, bytes(media.archiveUri))
            assertArrayEquals(sender.mismatched, bytes(media.mismatchedUri))
            assertEquals(permissions, storedReadPermissions())
            assertEquals(
                mapOf(ContinuationPick.ARCHIVE_DESTINATION to 1, ContinuationPick.ARCHIVE to 4,
                    ContinuationPick.ORIGINAL to 4, ContinuationPick.PNG_DESTINATION to 1),
                rule.runOnIdle { picker.launches.groupingBy { it }.eachCount() }
            )
        }

        private fun tearDown() {
            try {
                if (mountedOnce) unmount()
                originalCatalog?.let { previous ->
                    runBlocking { restoreContinuationCatalog(store, previous, owned.toSet()) }
                }
                for (name in listOf(senderName, previousName, competingName, receivedName)) {
                    if (ProStore.loadNamed(context, name) != null) ProStore.delete(context, name)
                }
            } finally {
                owned.forEach { resolver.delete(it, null, null) }
            }
        }
    }

    private enum class ContinuationPick { ARCHIVE, ORIGINAL, ARCHIVE_DESTINATION, PNG_DESTINATION }

    private class ContinuationPicker : ActivityResultRegistryOwner {
        @Volatile var pending: Pair<ContinuationPick, Int>? = null
            private set
        val launches = mutableListOf<ContinuationPick>()

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val intent = contract.createIntent(context, input)
                val kind = when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                        val types = requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
                        if (types.contains(LinkedProProjectFile.MIME)) ContinuationPick.ARCHIVE else {
                            assertTrue("Unexpected original filter ${types.toList()}",
                                types.toList() in listOf(listOf("image/*"), listOf("image/png")))
                            ContinuationPick.ORIGINAL
                        }
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        if (intent.type == LinkedProProjectFile.MIME) {
                            assertEquals("GZEditorPro_Pro.gzprolink", intent.getStringExtra(Intent.EXTRA_TITLE))
                            ContinuationPick.ARCHIVE_DESTINATION
                        } else {
                            assertEquals("image/png", intent.type)
                            assertEquals("GZEditorPro_16bit.png", intent.getStringExtra(Intent.EXTRA_TITLE))
                            ContinuationPick.PNG_DESTINATION
                        }
                    }
                    else -> error("Unexpected S07 activity result contract ${contract.javaClass.name}")
                }
                check(pending == null) { "Previous picker still pending: $pending" }
                launches += kind
                pending = kind to requestCode
            }
        }

        fun deliver(expected: ContinuationPick, uri: Uri) {
            val (kind, code) = requireNotNull(pending)
            assertEquals(expected, kind)
            pending = null
            activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private fun awaitContinuationPicker(picker: ContinuationPicker, kind: ContinuationPick) {
        rule.waitUntil("Waiting for S07 picker $kind", 20_000) { picker.pending?.first == kind }
    }

    private fun deliverContinuation(
        picker: ContinuationPicker, kind: ContinuationPick, uri: Uri, beforeDelivery: () -> Unit = {}
    ) {
        awaitContinuationPicker(picker, kind)
        beforeDelivery()
        rule.runOnIdle { picker.deliver(kind, uri) }
    }

    private fun openContinuationArchive(picker: ContinuationPicker, uri: Uri) {
        option("Open linked Pro file…")
        deliverContinuation(picker, ContinuationPick.ARCHIVE, uri)
        waitText("Relink original photos")
        rule.onNodeWithTag("pro-link-slot-1").assertIsDisplayed()
        rule.onNodeWithTag("pro-link-slot-2").assertDoesNotExist()
        rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
    }

    private fun chooseContinuationOriginal(picker: ContinuationPicker, uri: Uri) {
        press("pro-link-choose-1", scroll = true)
        deliverContinuation(picker, ContinuationPick.ORIGINAL, uri)
    }

    private data class ContinuationSender(
        val state: NativeWorkState, val derivative: NativeDerivativeRef,
        val preExposure: ByteArray, val mismatched: ByteArray
    )

    private suspend fun prepareContinuationSender(
        context: Context, store: NativeWorkStore, originalUri: Uri, original: ProPrecisionPngRef, name: String
    ): ContinuationSender {
        val draft = ContinuationSenderDraft(context, store, originalUri, original, name)
        val derivative = requiredContinuation(
            store.stageDerivative(draft.parent, RegularWorkingProfile.SRGB), "sender derivative"
        )
        try {
            return draft.prepareWithFinish(derivative)
        } finally {
            store.release(derivative)
        }
    }

    private inner class ContinuationSenderDraft(
        private val context: Context,
        private val store: NativeWorkStore,
        originalUri: Uri,
        original: ProPrecisionPngRef,
        private val name: String
    ) {
        private val frame = original.source.size
        private val layer = ProImageGeometry.recordImport(
            ProLayer(originalUri.toString(), name = "Continuation original", layerId = id(41), precisionPng16 = original),
            frame, placementId = id(42)
        )
        private val reset = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT,
            canvasSize = frame, sourceAspectRatio = frame.aspect).let { canvas ->
            canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
        }
        val parent = reset.copy(layers = listOf(layer.copy(opacity = .5f)))

        suspend fun prepareWithFinish(derivative: NativeDerivativeRef): ContinuationSender {
            val preExposure = bytes(derivative.uri)
            assertContinuationPng(preExposure, frame, intArrayOf(25465, 35199, 42341, 32768))
            val exposure = EditDocument(grade = Grade(exposure = -1f))
            val finish = requiredContinuation(store.stageFinish(parent, derivative, exposure), "sender Exposure finish")
            try {
                return assembleSender(derivative, finish, exposure, preExposure)
            } finally {
                store.release(finish)
            }
        }

        private suspend fun assembleSender(
            derivative: NativeDerivativeRef, finish: ProLinkedFinishRef, exposure: EditDocument, preExposure: ByteArray
        ): ContinuationSender {
            val sender = senderState(derivative, finish, exposure)
            val ref = saveSenderBaseline(sender)
            val senderPro = requireNotNull(sender.pro)
            val target = senderPro.saveTarget.copy(name = ref.name, savedRef = ref)
            val bound = sender.copy(pro = senderPro.copy(
                saveTarget = target,
                history = senderPro.history.bindSavedProject(target)
            ))
            val mismatched = stageMismatchedArchive(bound, derivative, finish)
            return ContinuationSender(bound, derivative, preExposure, mismatched)
        }

        private fun senderState(
            derivative: NativeDerivativeRef, finish: ProLinkedFinishRef, exposure: EditDocument
        ): NativeWorkState {
            val codec = NativeWorkCodec(NativeWorkFiles(context))
            val current = parent.copy(linkedFinishes = listOf(finish))
            val owner = UUID.randomUUID().toString()
            val saveTarget = ProSaveTarget().withNativeOwner(owner)
            val precision = requireNotNull(derivative.precisionPng16)
            return NativeWorkState(
                id = UUID.randomUUID().toString(),
                mode = NativeWorkMode.PRO,
                regular = NativeRegularState(UUID.randomUUID().toString(), derivative.sha, 0, 1, derivative.uri,
                    exposure, EditDocument(), exposure, EditDocument(),
                    EditHistory(undo = listOf(EditDocument())), null, ProPrecisionBridge.typedIdentity(precision)),
                pro = NativeProState(owner, current, true, 2, 0, 0, saveTarget, 1, reset, reset,
                    mapOf(0L to ProWorkBaseline(reset, current)),
                    ProHistory(undo = listOf(ProHistoryEntry(parent, reset, 0, saveTarget))),
                    NativeProViewContext(0, 2, 0, NativeProViewTarget.Leaf(id(41)), NativeProContextTool.LAYERS)),
                link = NativeWorkLink(
                    ownedPlacementId = layer.nativePlacementId, regularOrigin = codec.regular(EditDocument()),
                    proOrigin = codec.pro(reset), derivative = derivative, regularInput = frame,
                    precisionProfile = RegularWorkingProfile.SRGB
                )
            )
        }

        private suspend fun saveSenderBaseline(sender: NativeWorkState): NamedProjectRef {
            val prepared = requiredContinuation(store.prepare(sender), "sender manifest")
            try {
                val saved = store.saveNamed(ProjectSaveIntent.Create(name), prepared)
                assertTrue("Could not save sender baseline: $saved", saved is ProjectSaveResult.Saved)
                return (saved as ProjectSaveResult.Saved).project
            } finally {
                store.release(prepared)
            }
        }

        private suspend fun stageMismatchedArchive(
            bound: NativeWorkState, derivative: NativeDerivativeRef, finish: ProLinkedFinishRef
        ): ByteArray {
            val alternateParent = parent.copy(layers = listOf(layer.copy(opacity = .75f)))
            val alternate = requiredContinuation(
                store.stageDerivative(alternateParent, RegularWorkingProfile.SRGB), "alternate renderer fixture")
            try {
                return encodeMismatchedArchive(bound, derivative, finish, alternate)
            } finally {
                store.release(alternate)
            }
        }

        private fun encodeMismatchedArchive(
            bound: NativeWorkState, derivative: NativeDerivativeRef, finish: ProLinkedFinishRef,
            alternate: NativeDerivativeRef
        ): ByteArray {
            assertNotEquals(derivative.sha, alternate.sha)
            val alternateIdentity = requireNotNull(alternate.precisionPng16)
            val wrongFinish = finish.copy(derivativeSha = alternate.sha)
            val wrongState = bound.copy(
                regular = requireNotNull(bound.regular).copy(uri = alternate.uri, sourceId = alternate.sha,
                    precision = ProPrecisionBridge.typedIdentity(alternateIdentity)),
                pro = requireNotNull(bound.pro).copy(document = parent.copy(linkedFinishes = listOf(wrongFinish))),
                link = requireNotNull(bound.link).copy(derivative = alternate.copy(parent = derivative.parent))
            )
            val mismatched = ByteArrayOutputStream().also {
                LinkedProProjectFile.writeContinuation(wrongState, parent, reset, id(41), it) {}
            }.toByteArray()
            val parsed = LinkedProProjectFile.readArchive(context, mismatched.inputStream()) {}
                as LinkedProProjectFile.Continuation
            assertEquals(alternateIdentity, parsed.expectedDerivative)
            assertEquals(derivative.parent, parsed.parentRef)
            return mismatched
        }
    }

    private fun continuationReceiver(
        context: Context, uri: Uri, frame: ProPixelSize, name: String, seed: Int,
        viewport: ProViewport? = null
    ): NativeWorkState {
        val layer = ProImageGeometry.recordImport(ProLayer(uri.toString(), name = "Layer $seed", layerId = id(seed)),
            frame, placementId = id(seed + 1))
        val reset = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = frame,
            sourceAspectRatio = frame.aspect)
        val current = reset.copy(layers = listOf(layer.copy(opacity = .875f)))
        val redo = current.copy(layers = listOf(layer.copy(opacity = .75f)))
        val saved = ProStore.saveNamed(context, ProjectSaveIntent.Create(name), current, reset)
        assertTrue("Could not seed $name: $saved", saved is ProjectSaveResult.Saved)
        val ref = (saved as ProjectSaveResult.Saved).project
        val owner = UUID.randomUUID().toString()
        val target = ProSaveTarget(name = ref.name, savedRef = ref).withNativeOwner(owner)
        val settledViewport = viewport?.let { NativeProContextViewport(it.zoom, it.x, it.y, ProCanvasSetup.from(current)) }
        val pro = NativeProState(owner, current, true, 2, 0, 0, target, 1, reset, reset,
            mapOf(0L to ProWorkBaseline(reset, current)),
            ProHistory(listOf(ProHistoryEntry(reset, reset, 0, target)),
                listOf(ProHistoryEntry(redo, reset, 0, target))),
            NativeProViewContext(0, 2, 0, NativeProViewTarget.Leaf(id(seed)), NativeProContextTool.LAYERS,
                viewport = settledViewport))
        return NativeWorkState(UUID.randomUUID().toString(), NativeWorkMode.PRO, null, pro, null)
    }

    private suspend fun publishContinuationRoot(
        store: NativeWorkStore, base: NativeWorkCatalog, state: NativeWorkState,
        displaced: NativeWorkPrepared? = null
    ): NativeWorkCatalog {
        val work = requiredContinuation(store.prepare(state), "prepare ${state.id}")
        try {
            return requiredContinuation(store.acknowledge(base.revision, work, displaced), "publish ${state.id}")
        } finally {
            store.release(work)
        }
    }

    private fun assertContinuationRetained(
        store: NativeWorkStore, expected: RetainedContinuationReceiver, permissions: Set<Uri>, step: String
    ) {
        runBlocking {
            val current = requiredContinuation(store.recover(), "$step receiver catalog")
            val active = requireNotNull(current.active) { "$step has no active receiver" }
            val actual = requiredContinuation(store.load(active.ref), "$step receiver work")
            assertEquals("$step receiver context at ${actual.ref}",
                expected.work.state.pro?.settledContext, actual.state.pro?.settledContext)
            assertEquals("$step complete receiver work at catalog revision ${current.revision}",
                expected.work.state, actual.state)
            assertEquals("$step catalog and active ref", expected.catalog, current)
            assertEquals("$step loaded receiver ref", expected.work.ref, actual.ref)
            assertEquals("$step staging leases", 0, store.outstandingStageLeasesForTest())
        }
        assertEquals("$step stored read permissions", permissions, storedReadPermissions())
    }

    private fun assertReceivedContinuation(
        context: Context, state: NativeWorkState, sender: ContinuationSender,
        plan: LinkedProProjectFile.Continuation, originalUri: Uri
    ) {
        assertEquals(NativeWorkMode.PRO, state.mode)
        val regular = requireNotNull(state.regular)
        val pro = requireNotNull(state.pro)
        val link = requireNotNull(state.link)
        val derivative = requireNotNull(link.derivative)
        val codec = NativeWorkCodec(NativeWorkFiles(context))
        val archiveLayer = plan.opacityParent.layers.single()
        val parent = ProPrecisionBridge.rebindTypedPhoto(plan.opacityParent, archiveLayer, originalUri)
        val reset = ProPrecisionBridge.rebindTypedPhoto(plan.reset, archiveLayer, originalUri)
        val localOrigin = ProPrecisionBridge.rebindTypedPhoto(plan.originPro, archiveLayer, originalUri)
        val finish = pro.document.linkedFinishes.single()
        assertEquals(parent.copy(linkedFinishes = listOf(finish)), pro.document)
        assertEquals(pro.document, pro.entry)
        assertEquals(reset, pro.reset)
        assertEquals(mapOf(0L to ProWorkBaseline(pro.document)), pro.baselines)
        assertEquals(0L, pro.contentRevision)
        assertEquals(0L, pro.sourceRevision)
        assertEquals(0L, pro.saveTarget.workId)
        assertNull(pro.saveTarget.name)
        assertNull(pro.saveTarget.savedRef)
        assertEquals(1L, pro.nextWorkId)
        assertEquals(ProHistory(), pro.history)
        assertEquals(NativeProViewContext(0, 0, 0, NativeProViewTarget.Leaf(id(41)), NativeProContextTool.LAYERS),
            pro.settledContext)
        assertNotEquals(sender.state.pro?.ownerId, pro.ownerId)
        assertNotEquals(sender.state.pro?.saveTarget?.nativeOwnerId, pro.saveTarget.nativeOwnerId)
        assertNotEquals(sender.state.regular?.ownerId, regular.ownerId)
        assertEquals(0L, regular.contentRevision)
        assertEquals(0L, regular.sourceRevision)
        assertEquals(EditHistory(), regular.history)
        assertNull(regular.savedRef)
        assertEquals(plan.exposure, regular.document)
        assertEquals(plan.exposure, regular.entry)
        assertEquals(plan.exposure, regular.clean)
        assertEquals(EditDocument(), regular.reset)
        assertEquals(codec.regular(EditDocument()), link.regularOrigin)
        assertEquals(localOrigin, codec.pro(requireNotNull(link.proOrigin)))
        assertNotEquals(plan.originProRef, link.proOrigin)
        assertEquals(parent, codec.pro(derivative.parent))
        assertNotEquals(plan.parentRef, derivative.parent)
        assertEquals(archiveLayer.nativePlacementId, link.ownedPlacementId)
        assertEquals(RegularWorkingProfile.SRGB, link.precisionProfile)
        assertEquals(plan.expectedDerivative, derivative.precisionPng16)
        assertTrue(derivative.hasAlpha)
        assertEquals(plan.expectedDerivative.source.size, derivative.size)
        assertEquals(plan.expectedDerivative.source.bytes, derivative.bytes)
        assertEquals(plan.expectedDerivative.source.sha256, derivative.sha)
        assertEquals(derivative.uri, regular.uri)
        assertEquals(derivative.sha, regular.sourceId)
        assertEquals(ProPrecisionBridge.typedIdentity(plan.expectedDerivative), regular.precision)
        assertEquals(RegularPrecisionFormat.PNG16, regular.precisionFormat)
        val preExposure = bytes(derivative.uri)
        assertArrayEquals(sender.preExposure, preExposure)
        assertEquals(plan.expectedDerivative.source.sha256, NativeWorkFiles.digest(preExposure))
        assertContinuationPng(preExposure, derivative.size, intArrayOf(25465, 35199, 42341, 32768))
        assertEquals(derivative.size, link.regularInput)
        assertEquals(derivative.parent.sha, finish.proParentSha)
        assertEquals(derivative.sha, finish.derivativeSha)
        assertEquals(derivative.size, finish.input)
        assertEquals(derivative.size, finish.output)
        assertEquals(plan.exposure, codec.finishRecipe(finish))
        assertEquals(setOf(originalUri.toString()),
            listOf(pro.document, reset, parent, localOrigin).flatMap { it.layers }.map { it.uri }.toSet())
    }

    private fun continuationPng(frame: ProPixelSize, stamp: Long): ByteArray = ByteArrayOutputStream().also {
        PrecisionPng16.writeLinearSrgb(frame.width, frame.height, it, hasAlpha = true) { y, row ->
            for (x in 0 until frame.width) {
                val index = x * 4
                row[index] = if (x == 0 && y == 0) (stamp and 0xffff).toFloat() / 65535f else .125f
                row[index + 1] = .25f
                row[index + 2] = .375f
                row[index + 3] = 1f
            }
        }
    }.toByteArray()

    private fun assertContinuationPng(png: ByteArray, frame: ProPixelSize, expected: IntArray) {
        val input = DataInputStream(png.inputStream())
        assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10),
            ByteArray(8).also { input.readFully(it) })
        val idat = ByteArrayOutputStream()
        var srgb = false
        while (true) {
            val length = input.readInt()
            assertTrue(length >= 0 && length <= input.available() - 8)
            val kind = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
            val data = ByteArray(length).also { input.readFully(it) }
            input.readInt()
            when (kind) {
                "IHDR" -> DataInputStream(data.inputStream()).use {
                    assertEquals(frame.width, it.readInt())
                    assertEquals(frame.height, it.readInt())
                    assertEquals(listOf(16, 6, 0, 0, 0), List(5) { _ -> it.readUnsignedByte() })
                }
                "sRGB" -> srgb = true
                "IDAT" -> idat.write(data)
                "IEND" -> break
            }
        }
        assertTrue("Native output has no sRGB tag", srgb)
        assertEquals(-1, input.read())
        DataInputStream(InflaterInputStream(idat.toByteArray().inputStream())).use { rows ->
            repeat(frame.height) { y ->
                assertEquals("Unexpected native PNG row filter", 0, rows.readUnsignedByte())
                repeat(frame.width) { x ->
                    val actual = IntArray(4) { rows.readUnsignedShort() }
                    if (x != 0 || y != 0) {
                        for (channel in 0..2) {
                            assertTrue("RGBA16 ($x,$y) channel $channel, expected ${expected[channel]}, got ${actual[channel]}",
                                kotlin.math.abs(expected[channel] - actual[channel]) <= 1)
                        }
                        assertEquals("straight alpha at ($x,$y)", expected[3], actual[3])
                    }
                }
            }
            assertEquals(-1, rows.read())
        }
    }

    private fun awaitContinuationRoot(
        store: NativeWorkStore, step: String, accepts: (NativeWorkState) -> Boolean
    ): NativeWorkLoaded {
        var matched: NativeWorkLoaded? = null
        var last = "no active work"
        try {
            rule.waitUntil("Waiting for $step", 20_000) {
                val work = runBlocking {
                    val catalog = requiredContinuation(store.recover(), step)
                    catalog.active?.let { summary ->
                        when (val result = store.load(summary.ref)) {
                            is NativeWorkResult.Ok -> result.value
                            is NativeWorkResult.Failed -> {
                                last = "${summary.ref}: ${result.reason}"
                                null
                            }
                        }
                    }
                }
                if (work != null) {
                    last = "${work.ref} mode=${work.state.mode} pro=${work.state.pro?.ownerId} " +
                        "named=${work.state.pro?.saveTarget?.savedRef?.name} derivative=${work.state.link?.derivative?.sha}"
                    if (accepts(work.state)) matched = work
                }
                matched != null
            }
        } catch (failure: Exception) {
            throw AssertionError("$step, last receiver state $last", failure)
        }
        return requireNotNull(matched)
    }

    private suspend fun restoreContinuationCatalog(
        store: NativeWorkStore, previous: NativeWorkCatalog, owned: Set<Uri>
    ) {
        val keep = (listOfNotNull(previous.active) + previous.drafts).mapTo(mutableSetOf()) { it.ref.id }
        val ownedUris = owned.mapTo(mutableSetOf(), Uri::toString)
        var catalog = requiredContinuation(store.recover(), "restore prior catalog")
        if (catalog == previous) return
        val testRoots = (listOfNotNull(catalog.active) + catalog.drafts).filter { it.ref.id !in keep }
        for (root in testRoots) {
            val state = requiredContinuation(store.load(root.ref), "load owned root").state
            check(state.regular?.uri?.toString() in ownedUris ||
                state.pro?.document?.layers?.any { it.uri in ownedUris } == true) {
                "S07 fixture cannot retire unrelated work ${root.ref}"
            }
            if (catalog.active?.ref != root.ref) {
                val work = requiredContinuation(store.prepare(state), "restore owned draft for retirement")
                try {
                    catalog = requiredContinuation(store.acknowledge(catalog.revision, work, resume = root.ref),
                        "select owned draft for retirement")
                } finally {
                    store.release(work)
                }
            }
            catalog = requiredContinuation(store.delete(catalog.revision, requireNotNull(catalog.active).ref),
                "retire owned root")
        }
        val parked = previous.active?.let { old ->
            catalog.drafts.singleOrNull { it.ref.id == old.ref.id }
                ?: checkNotNull(catalog.active?.takeIf { it.ref.id == old.ref.id })
        }
        if (catalog.active?.ref == parked?.ref && catalog.route == previous.route) return
        val restored = parked?.let { root ->
            requiredContinuation(store.prepare(requiredContinuation(store.load(root.ref), "read parked root").state),
                "restore parked root")
        }
        try {
            requiredContinuation(store.acknowledge(catalog.revision, restored,
                resume = parked?.ref?.takeIf { it != catalog.active?.ref }, route = previous.route), "restore prior route")
        } finally {
            restored?.let { store.release(it) }
        }
    }

    private fun <T> requiredContinuation(result: NativeWorkResult<T>, step: String): T = when (result) {
        is NativeWorkResult.Ok -> result.value
        is NativeWorkResult.Failed -> error("$step failed: ${result.reason}")
    }

    private fun verifyNativeWire(old: ProDocument, current: ProDocument, reset: ProDocument) {
        val oldWire = ProStore.encode(old)
        assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
        assertEquals(15, JSONObject(oldWire).getInt("version"))
        val newWire = ProStore.encode(current)
        val json = JSONObject(newWire)
        assertEquals(49, json.getInt("version"))
        val reopened = requireNotNull(ProStore.decode(newWire))
        assertEquals(current, reopened)
        assertEquals(newWire, ProStore.encode(reopened))
        val retired = requireNotNull(ProStore.decodeProject(
            ProStore.encodeProject(old, reset).toString(Charsets.UTF_8)
        ))
        assertEquals(reset, retired.resetDocument)
        assertNull(ProStore.decode(JSONObject(newWire).put("version", 48).toString()))
        assertNull(ProStore.decode(JSONObject(oldWire).put("version", 49).toString()))
        val malformed = JSONObject(newWire)
        malformed.getJSONArray("layers").getJSONObject(0).getJSONObject("originalIdentity").put("width", 64.3)
        assertNull(ProStore.decode(malformed.toString()))
        val mismatch = JSONObject(newWire)
        mismatch.getJSONArray("layers").getJSONObject(1).getJSONObject("originalIdentity").put("sha256", "7".repeat(64))
        assertNull(ProStore.decode(mismatch.toString()))
    }

    private fun verifyRecipeOnly(raw: ByteArray) {
        val magic = "GZPRO-LINKED-1\n".toByteArray(Charsets.US_ASCII)
        val input = DataInputStream(ByteArrayInputStream(raw))
        val header = ByteArray(magic.size).also { input.readFully(it) }
        assertArrayEquals(magic, header)
        val metadata = input.readInt()
        assertTrue(metadata > 0)
        assertEquals(magic.size + 4 + 32 + metadata, raw.size)
        // There are no environment-local MediaStore or content-provider routes in the body.
        assertFalse(raw.toString(Charsets.UTF_8).contains("content://media/"))
    }

    private fun mount(work: Work) {
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                ) {
                    val intent = contract.createIntent(rule.activity, input)
                    val result = when (contract) {
                        is ActivityResultContracts.OpenDocument -> {
                            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                            val types = requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
                            if (types.contains(LinkedProProjectFile.MIME)) {
                                work.archivePicks++
                                work.archive
                            } else {
                                assertArrayEquals(arrayOf("image/*"), types)
                                work.sourcePicks++
                                work.photo
                            }
                        }
                        is ActivityResultContracts.StartActivityForResult -> {
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                            if (intent.type == LinkedProProjectFile.MIME) {
                                assertEquals("GZEditorPro_Pro.gzprolink", intent.getStringExtra(Intent.EXTRA_TITLE))
                            } else assertEquals("image/png", intent.type)
                            work.target
                        }
                        else -> error("Unexpected Pro link fixture picker")
                    }
                    if (result == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(result))
                }
            }
        }
        rule.setContent {
            if (work.mounted.value) key(work.generation.intValue) {
                CompositionLocalProvider(LocalContext provides work.context, LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(work.document.value, { work.document.value = it }, {}, {},
                            work.session.value, { work.session.value = it })
                    }
                }
            }
        }
    }

    private fun choose(work: Work, number: Int, uri: Uri?) {
        rule.runOnIdle { work.photo = uri }
        press("pro-link-choose-$number", scroll = true)
    }

    private fun saveName(work: Work, name: String) {
        option("Save project")
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextReplacement(name)
        field.assertTextContains(name, substring = false)
        touch("Save")
        rule.waitUntil(20_000) { work.session.value.saveTarget.savedRef?.name == name }
    }

    private fun export(work: Work, uri: Uri): IntArray {
        rule.runOnIdle { work.target = uri }
        option("Export image…")
        if (rule.onAllNodesWithText("JPEG · JPG  ▾", substring = false).fetchSemanticsNodes().isNotEmpty()) {
            touch("JPEG · JPG  ▾")
            touch("PNG · Lossless")
        }
        touch("Save PNG")
        waitText("Exported 64 × 64.", substring = true)
        rule.waitUntil(20_000) { PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null }
        val decoded = requireNotNull(resolver.openInputStream(uri)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(64, decoded.width)
            assertEquals(64, decoded.height)
            return IntArray(64 * 64).also { decoded.getPixels(it, 0, 64, 0, 0, 64, 64) }
        } finally { decoded.recycle() }
    }

    private fun assertKnown(pixels: IntArray) {
        assertEquals(Color.RED, pixels[32 * 64 + 32])
        assertEquals(Color.CYAN, pixels[32 * 64 + 16])
    }

    private fun storedReadPermissions() = resolver.persistedUriPermissions.filter { it.isReadPermission }
        .map { it.uri }.toSet()

    private fun id(index: Int) = "10000000-0000-4000-8000-" + index.toString().padStart(12, '0')

    private fun image(uri: Uri, id: String, name: String) =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, layerId = id), size)

    private fun source(bytes: ByteArray) = ProMaskSourceRef(NativeWorkFiles.digest(bytes), bytes.size.toLong(), size)

    private fun png(color: Int): ByteArray {
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(color)
            return ByteArrayOutputStream().also { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
        } finally { image.recycle() }
    }

    private fun media(owned: MutableList<Uri>, name: String, mime: String, bytes: ByteArray): Uri {
        val collection = if (mime.startsWith("image/")) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-linked-pro-" + System.nanoTime() + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
        return uri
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

    private fun press(tag: String, scroll: Boolean) {
        val node = rule.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String, substring: Boolean = false) {
        rule.waitUntil(20_000) {
            rule.onAllNodesWithText(value, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
}

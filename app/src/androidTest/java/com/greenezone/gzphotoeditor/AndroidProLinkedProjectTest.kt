package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.nativeOwnerKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt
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

    @Test fun standaloneP3Png16LinkedFileRelinksAndReopensTypedCurrentAndReset() {
        val activity = rule.activity
        val root = Files.createTempDirectory(activity.cacheDir.toPath(), "typed-p3-pro-link-").toFile()
        val inputs = mutableListOf<Uri>()
        val mounts = mutableListOf<TypedLinkMount>()
        val permissionsBefore = storedReadPermissions()
        var primaryFailure: Throwable? = null
        try {
            // Synthetic S06 taggedP3Png16BringsEditableOpacityAndExposureAcrossBothWorkspaces donor.
            val original = typedP3Original()
            assertTypedP3Sample(original)
            val originalUri = media(inputs, "typed-p3-original.png", "image/png", original)
            val alternate = media(inputs, "typed-p3-alternate.png", "image/png", original)
            val archive = media(inputs, "typed-p3.gzprolink", LinkedProProjectFile.MIME, byteArrayOf())
            assertEquals(3, setOf(originalUri, alternate, archive).size)
            assertArrayEquals(original, bytes(originalUri))
            assertArrayEquals(original, bytes(alternate))
            val source = original.inputStream().use {
                val opened = RegularPrecisionSource.openForPicker(it) {}
                requireNotNull((opened as? RegularPrecisionSource.OpenResult.Opened)?.source) {
                    "The verified synthetic PNG16 was not admitted"
                }
            }
            assertEquals(RegularPrecisionFormat.PNG16, source.format)
            assertEquals(RegularWorkingProfile.DISPLAY_P3, source.inputWorkingProfile())
            val geometry = ProPixelSize(256, 35)
            val proof = ProMaskSourceRef(NativeWorkFiles.digest(original), original.size.toLong(), geometry)
            val typed = ProPrecisionBridge.photoRef(source.identity, RegularWorkingProfile.DISPLAY_P3,
                sourceFormat = RegularPrecisionFormat.PNG16)
            assertEquals(proof, typed.source)
            val base = ProImageGeometry.recordImport(
                ProLayer(originalUri.toString(), name = "Typed P3 original", layerId = id(21),
                    originalIdentity = proof, precisionPng16 = typed), geometry
            )
            val canvas = ProDocument(listOf(base), background = ProBackground.TRANSPARENT,
                sourceAspectRatio = geometry.aspect, canvasSize = geometry)
            val reset = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            val current = reset.copy(layers = listOf(base.copy(opacity = .5f)))
            val sender = TypedLinkMount(activity, File(root, "sender")).also(mounts::add)
            val seeded = ProStore.saveNamed(sender.storage, ProjectSaveIntent.Create("Typed P3 sender"), current, reset)
            check(seeded is ProjectSaveResult.Saved) { "Production writer rejected the standalone typed P3 seed" }
            val seedWire = typedNamedWire(sender.storage, seeded.project, current, reset)
            assertTypedP3Wire(JSONObject(seedWire), originalUri.toString(), current, reset)
            sender.mount()
            enterTypedPro()
            val seedOwner = openTypedNamed(sender, seeded.project, current, reset).nativeOwnerKey()

            val exportCutoff = TypedLinkCutoff()
            var deliveredStage: ProOraExportStage? = null
            sender.arm(TypedLinkPick.DESTINATION, archive, exportCutoff) {
                check(bytes(archive).isEmpty()) { "The owned linked destination was not blank" }
                val pending = requireNotNull(PendingExportJournal(sender.storage.filesDir).read(ExportWorkspace.PRO)) {
                    "Linked PICKING record absent"
                }
                check(pending.workspace == ExportWorkspace.PRO && pending.phase == PendingExportPhase.PICKING &&
                    pending.nativeOwnerId == seedOwner && pending.mime == LinkedProProjectFile.MIME &&
                    pending.filename == "GZEditorPro_Pro.gzprolink" &&
                    pending.destination == null && pending.uncertainDestinations.isEmpty()) {
                    "Linked PICKING owner, format or destination changed"
                }
                val prepared = requireNotNull(ProOraPreparedExport.decode(pending)) {
                    "The owned portable stage could not be decoded"
                }
                check(prepared.format == ProLayeredFormat.LINKED_PRO && prepared.encode() == pending.recipe) {
                    "The staged request is not the exact linked recipe"
                }
                assertEquals(current, prepared.primary)
                assertEquals(reset, prepared.reset)
                assertEquals(setOf(originalUri.toString()), prepared.protectedSourceUris)
                ProOraExportTransfer(sender.storage).verify(prepared.stage)
                deliveredStage = prepared.stage
            }
            option("Export linked Pro file…")
            val exportReview = typedDialog("Export linked Pro project")
            awaitTypedLink(exportCutoff, "owned linked review") {
                sender.failure.get()?.let { throw it }
                typedTargetRefusal(exportReview,
                    hasText("Choose destination…", substring = false) and hasClickAction())
            }
            tapTypedAction(exportReview, hasText("Choose destination…", substring = false), exportCutoff)
            awaitTypedLink(exportCutoff, "linked delivery and request retirement") {
                sender.failure.get()?.let { throw it }
                val stage = deliveredStage ?: return@awaitTypedLink "owned PICKING stage was not captured"
                typedJournalRefusal(sender.storage) ?: when {
                    !Files.notExists(File(sender.storage.filesDir,
                        "ora-exports-v1/" + stage.id + "." + stage.format.extension).toPath(),
                        LinkOption.NOFOLLOW_LINKS) -> "the exact delivered stage has not retired"
                    typedProNodeCount(hasText("Options", substring = false) and isEnabled()) != 1 ->
                        "owned Pro editor is not idle"
                    else -> null
                }
            }
            assertEquals(listOf(TypedLinkPick.DESTINATION), sender.completed)
            val portable = bytes(archive)
            val frozen = requireNotNull(deliveredStage)
            assertEquals(frozen.bytes, portable.size.toLong())
            assertEquals(frozen.sha256, NativeWorkFiles.digest(portable))
            assertTypedP3Archive(portable, current, reset, proof)
            assertEquals(seedWire, typedNamedWire(sender.storage, seeded.project, current, reset))
            sender.retire()

            val receiverRoot = File(root, "receiver")
            val receiver = TypedLinkMount(activity, receiverRoot).also(mounts::add)
            receiver.mount()
            enterTypedPro()
            val linkCutoff = TypedLinkCutoff()
            receiver.arm(TypedLinkPick.ARCHIVE, archive, linkCutoff)
            option("Open linked Pro file…")
            val relink = typedDialog("Relink original photos")
            awaitTypedLink(linkCutoff, "fresh linked receiver requests the recorded original") {
                receiver.failure.get()?.let { throw it }
                typedTargetRefusal(relink, hasTestTag("pro-link-choose-1") and hasClickAction())
            }
            rule.onNode(hasTestTag("pro-link-confirm") and hasAnyAncestor(relink)).assertIsNotEnabled()
            receiver.arm(TypedLinkPick.ORIGINAL, alternate, linkCutoff)
            tapTypedAction(relink, hasTestTag("pro-link-choose-1"), linkCutoff, scroll = true)
            awaitTypedLink(linkCutoff, "matching alternate is admitted") {
                receiver.failure.get()?.let { throw it }
                typedTargetRefusal(relink, hasTestTag("pro-link-confirm") and hasClickAction())
            }
            tapTypedAction(relink, hasTestTag("pro-link-confirm"), linkCutoff)
            awaitTypedLink(linkCutoff, "linked recipe appears in the receiving Pro editor") {
                receiver.failure.get()?.let { throw it }
                typedLayerRefusal()
            }
            assertEquals(listOf(TypedLinkPick.ARCHIVE, TypedLinkPick.ORIGINAL), receiver.completed)
            val linkedCurrent = current.copy(layers = listOf(base.copy(uri = alternate.toString(), opacity = .5f)))
            val linkedReset = reset.copy(layers = listOf(base.copy(uri = alternate.toString())))
            val named = "Typed P3 receiver"
            val saveCutoff = TypedLinkCutoff()
            option("Save project")
            val nameDialog = typedDialog("Save Pro project")
            awaitTypedLink(saveCutoff, "ordinary named Save form") {
                typedTargetRefusal(nameDialog, hasSetTextAction())
            }
            saveCutoff.check("fill the exact named Save form")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(nameDialog))
                .assertIsDisplayed().assertIsEnabled().performTextReplacement(named)
            tapTypedAction(nameDialog, hasText("Save", substring = false), saveCutoff)
            var saved: NamedProject<ProStore.SavedProject>? = null
            awaitTypedLink(saveCutoff, "ordinary named Save publishes the linked recipes") {
                when {
                    typedProNodeCount(hasText("Save Pro project", substring = false)) != 0 ->
                        "the named Save dialog is still present"
                    typedProNodeCount(hasText("Options", substring = false) and isEnabled()) != 1 ->
                        "owned Pro editing has not resumed"
                    else -> {
                        saved = ProStore.loadNamed(receiver.storage, named)
                        if (saved == null) "the exact named record has not been published" else null
                    }
                }
            }
            val receiverRef = requireNotNull(saved).project
            val savedWire = typedNamedWire(receiver.storage, receiverRef, linkedCurrent, linkedReset)
            assertTypedP3Wire(JSONObject(savedWire), alternate.toString(), linkedCurrent, linkedReset)
            receiver.retire()

            val reopened = TypedLinkMount(activity, receiverRoot).also(mounts::add)
            reopened.mount()
            enterTypedPro()
            assertEquals(receiverRef, openTypedNamed(reopened, receiverRef, linkedCurrent, linkedReset).saveTarget.savedRef)
            assertTrue(reopened.completed.isEmpty())
            assertEquals(savedWire, typedNamedWire(reopened.storage, receiverRef, linkedCurrent, linkedReset))
            assertArrayEquals(original, bytes(originalUri))
            assertArrayEquals(original, bytes(alternate))
            assertTypedP3Sample(bytes(alternate))
            assertArrayEquals(portable, bytes(archive))
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            val cleanup = mounts.asReversed().mapNotNull { host ->
                runCatching { host.retire() }.exceptionOrNull()
            }.toMutableList()
            if (cleanup.isEmpty()) {
                runCatching {
                    mounts.forEach { host ->
                        val journal = typedJournalRefusal(host.storage)
                        check(journal == null) { "$journal; retain owned inputs" }
                        listOf("Typed P3 sender", "Typed P3 receiver").forEach { name ->
                            check(!NamedProjectIdentity.hasPendingPublication(typedNamedBase(host.storage, name))) {
                                "Unresolved private named publication; retain owned inputs"
                            }
                        }
                        check(runBlocking { NativeWorkStore(host.storage).outstandingStageLeasesForTest() } == 0) {
                            "Unretired private native stage; retain owned inputs"
                        }
                    }
                    for (uri in (storedReadPermissions() - permissionsBefore).intersect(inputs.toSet())) {
                        resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    for (uri in inputs) assertEquals(1, resolver.delete(uri, null, null))
                    mounts.forEach(TypedLinkMount::removePreferences)
                    check(root.deleteRecursively()) { "Could not remove the retired private link fixture root" }
                }.exceptionOrNull()?.let(cleanup::add)
            }
            if (cleanup.isNotEmpty()) {
                val first = primaryFailure ?: cleanup.first()
                cleanup.filter { it !== first }.forEach(first::addSuppressed)
                if (primaryFailure == null) throw first
            }
        }
    }

    private fun typedProNodeCount(matcher: SemanticsMatcher): Int =
        rule.onAllNodes(matcher).fetchSemanticsNodes().size

    private fun typedDialog(title: String): SemanticsMatcher =
        isDialog() and hasAnyDescendant(hasText(title, substring = false))

    private fun typedTargetRefusal(dialog: SemanticsMatcher, target: SemanticsMatcher): String? {
        val dialogs = typedProNodeCount(dialog)
        if (dialogs != 1) return "owned dialog expected=1 actual=$dialogs"
        val nodes = rule.onAllNodes(target and hasAnyAncestor(dialog)).fetchSemanticsNodes()
        if (nodes.size != 1) return "owned target expected=1 actual=" + nodes.size
        val node = nodes.single()
        return when {
            !isEnabled().matches(node) -> "the owned target is disabled"
            node.boundsInRoot.isEmpty -> "the owned target has no placed bounds"
            else -> null
        }
    }

    private fun tapTypedAction(
        dialog: SemanticsMatcher, target: SemanticsMatcher, cutoff: TypedLinkCutoff, scroll: Boolean = false,
        beforeDown: () -> Unit = {}
    ) {
        val action = target and hasClickAction() and hasAnyAncestor(dialog)
        val node = rule.onNode(action)
        if (scroll) node.performScrollTo()
        val prior = node.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
        val root = prior.root as? ViewRootForTest ?: error("Owned dialog Compose root is absent")
        val activity = rule.activity
        rule.runOnUiThread {
            val view = root.view
            val window = (view.parent as? DialogWindowProvider)?.window ?: error("Owned dialog Window is absent")
            val decor = window.decorView
            val token = view.windowToken
            val observer = view.viewTreeObserver
            check(token != null && observer.isAlive) { "Owned dialog input stream cannot be observed" }
            var detached = false
            var lostFocus = false
            val attached = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) { detached = true }
            }
            val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) lostFocus = true }

            fun ownsAttachment() = !detached && root.view === view && view.isAttachedToWindow &&
                view.windowToken === token && decor.windowToken === token && view.rootView === decor &&
                view.findViewTreeLifecycleOwner() === activity && (view.parent as? DialogWindowProvider)?.window === window

            fun requireFocused(step: String) {
                cutoff.check("before dialog $step")
                check(ownsAttachment()) { "The admitted dialog attachment changed before $step" }
                val focused = typedFocusedWindows()
                val refusal = typedDialogFocusRefusal(lostFocus, focused.size, focused.singleOrNull() === decor,
                    view.hasWindowFocus(), decor.windowId?.isFocused == true)
                check(refusal == null) { "Dialog $step: $refusal" }
            }

            fun admit(step: String): TypedDialogHit {
                requireFocused(step)
                check(view.matrix.isIdentity) { "Owned dialog transform changed before $step" }
                val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
                val owners = nodes.filter(dialog::matches)
                check(owners.size == 1 && typedPlaced(owners.single(), root)) {
                    "Owned dialog expected=1 before $step; candidates=" + owners.size
                }
                val actions = nodes.filter(action::matches)
                check(actions.size == 1) { "Owned dialog action expected=1 before $step; actual=" + actions.size }
                val current = actions.single()
                check(current.id == prior.id) { "Owned dialog action was replaced before $step" }
                check(typedPlaced(current, root)) { "Owned dialog action is unplaced before $step" }
                check(isEnabled().matches(current)) { "Owned dialog action is disabled before $step" }
                val bounds = current.boundsInRoot
                val origin = IntArray(2).also(view::getLocationOnScreen)
                val hit = TypedDialogHit(bounds, origin[0], origin[1])
                check(bounds.contains(hit.point) &&
                    Rect(0f, 0f, view.width.toFloat(), view.height.toFloat()).contains(hit.point)) {
                    "Owned dialog action center is clipped before $step"
                }
                cutoff.check("after dialog $step sample")
                return hit
            }

            val downTime = rule.mainClock.currentTime
            var began = false
            var initial: TypedDialogHit? = null
            var primary: Throwable? = null
            fun send(hit: TypedDialogHit, code: Int, step: String, whenMs: Long): Boolean =
                sendTypedTouch(view, hit, code, downTime, whenMs, onUp = { began = false }) {
                    if (code != MotionEvent.ACTION_CANCEL) requireFocused("$step dispatch")
                    if (code == MotionEvent.ACTION_DOWN) {
                        beforeDown()
                        cutoff.check("after request admission before dialog DOWN dispatch")
                        began = true
                    }
                }
            try {
                view.addOnAttachStateChangeListener(attached)
                observer.addOnWindowFocusChangeListener(focus)
                val hit = admit("DOWN")
                initial = hit
                check(send(hit, MotionEvent.ACTION_DOWN, "DOWN", downTime)) { "Owned dialog declined DOWN" }
                rule.mainClock.advanceTimeBy(16L, ignoreFrameDuration = true)
                val upTime = downTime + 16L
                check(admit("MOVE") == hit) { "Owned dialog action moved before MOVE" }
                send(hit, MotionEvent.ACTION_MOVE, "MOVE", upTime)
                check(admit("UP") == hit) { "Owned dialog action moved before UP" }
                check(send(hit, MotionEvent.ACTION_UP, "UP", upTime)) { "Owned dialog declined UP" }
                rule.mainClock.scheduler.runCurrent()
            } catch (problem: Throwable) {
                primary = problem
                if (began && ownsAttachment()) preserveTypedFailure(problem) {
                    val origin = IntArray(2).also(view::getLocationOnScreen)
                    val cancel = requireNotNull(initial).copy(x = origin[0], y = origin[1])
                    send(cancel, MotionEvent.ACTION_CANCEL, "CANCEL", rule.mainClock.currentTime)
                }
                throw problem
            } finally {
                preserveTypedFailure(primary) {
                    try {
                        if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focus)
                    } finally {
                        view.removeOnAttachStateChangeListener(attached)
                    }
                }
            }
        }
    }

    private data class TypedDialogHit(val bounds: Rect, val x: Int, val y: Int) {
        val point get() = androidx.compose.ui.geometry.Offset(
            bounds.left + bounds.width.roundToInt() / 2f, bounds.top + bounds.height.roundToInt() / 2f
        )
    }

    private fun typedDialogFocusRefusal(
        lostFocus: Boolean, focusedCount: Int, ownedDecor: Boolean, clientFocus: Boolean, serverFocus: Boolean
    ): String? = when {
        lostFocus -> "the admitted dialog lost focus during this touch"
        focusedCount != 1 -> "focused window expected=1 actual=$focusedCount"
        !ownedDecor -> "a different window owns focus"
        !clientFocus -> "the dialog view lacks client focus"
        !serverFocus -> "the dialog WindowId lacks server focus"
        else -> null
    }

    private fun sendTypedTouch(
        view: View, hit: TypedDialogHit, code: Int, down: Long, time: Long, onUp: () -> Unit, before: () -> Unit
    ): Boolean {
        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val position = MotionEvent.PointerCoords().apply { x = hit.x + hit.point.x; y = hit.y + hit.point.y }
        val event = MotionEvent.obtain(down, time, code, 1, arrayOf(pointer), arrayOf(position),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        var primary: Throwable? = null
        try {
            event.offsetLocation(-hit.x.toFloat(), -hit.y.toFloat())
            before()
            val handled = view.dispatchTouchEvent(event)
            if (handled && code == MotionEvent.ACTION_UP) onUp()
            return handled
        } catch (problem: Throwable) {
            primary = problem
            throw problem
        } finally {
            preserveTypedFailure(primary) { event.recycle() }
        }
    }

    private fun preserveTypedFailure(original: Throwable?, cleanup: () -> Unit) {
        try {
            cleanup()
        } catch (problem: Throwable) {
            if (original == null) throw problem
            if (problem !== original) original.addSuppressed(problem)
        }
    }

    private fun typedLayerRefusal(): String? {
        val rows = rule.onAllNodes(hasTestTag("pro-layer-0") and
            hasText("Typed P3 original", substring = false)).fetchSemanticsNodes()
        return when {
            rows.size != 1 -> "typed layer expected=1 actual=" + rows.size
            !isSelected().matches(rows.single()) -> "the mounted typed layer is not selected"
            rows.single().boundsInRoot.isEmpty -> "the selected typed layer has no visible bounds"
            typedProNodeCount(hasText("Options", substring = false) and isEnabled()) != 1 ->
                "one enabled Pro Options control is required"
            else -> null
        }
    }

    private fun enterTypedPro() {
        val cutoff = TypedLinkCutoff()
        awaitTypedLink(cutoff, "workspace selector") {
            val selectors = typedProNodeCount(hasContentDescription("Choose editing workspace"))
            if (selectors == 1) null else "workspace selector expected=1 actual=$selectors"
        }
        if (typedProNodeCount(hasText("Photo Pro ▾", substring = false)) == 0) {
            cutoff.check("open the workspace chooser")
            rule.onNodeWithContentDescription("Choose editing workspace")
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            cutoff.check("choose Photo editing Pro")
            touch("Photo editing Pro")
        }
        awaitTypedLink(cutoff, "ordinary standalone Pro editor") {
            when {
                typedProNodeCount(hasText("Photo Pro ▾", substring = false)) != 1 ->
                    "the standalone Pro workspace has not mounted"
                typedProNodeCount(hasText("Options", substring = false) and isEnabled()) != 1 ->
                    "one enabled Pro Options control is required"
                else -> null
            }
        }
    }

    private fun openTypedNamed(
        host: TypedLinkMount, named: NamedProjectRef, current: ProDocument, reset: ProDocument
    ): NativeProState {
        val cutoff = TypedLinkCutoff()
        val original = host.openMount(requireTypedLayer = false)
        check(original.refusal == null) { "Before named Open: " + original.refusal }
        val store = NativeWorkStore(host.storage)
        val previous = readTypedOpen(store, cutoff)
        check(previous.refusal == null) { "Before named Open: " + previous.refusal }
        val publication = original.publications + 1
        cutoff.check("open named projects")
        option("Open project…")
        val shelf = typedDialog("Saved Pro projects")
        val namedRow = hasText(named.name, substring = false)
        awaitTypedLink(cutoff, "exact named standalone row in the Pro shelf") {
            typedTargetRefusal(shelf, namedRow and hasClickAction())
        }
        tapTypedAction(shelf, namedRow, cutoff, beforeDown = { host.verifyOpenBaseline(original) })
        var opened: NativeProState? = null
        awaitTypedLink(cutoff, "the requested named standalone Pro owner is mounted") {
            val first = host.openMount(requireTypedLayer = true)
            namedOpenMountRefusal(original, first, publication)?.let { return@awaitTypedLink it }
            // The publication callback precedes the catalog write. Only a new focused owner
            // mount can authorize reading that commit; the old selected row cannot.
            val durable = readTypedOpen(store, cutoff)
            typedOpenDurableRefusal(previous, durable, named, current, reset)?.let { return@awaitTypedLink it }
            val last = host.openMount(requireTypedLayer = true)
            namedOpenMountRefusal(original, last, publication)?.let { return@awaitTypedLink it }
            if (first.root !== last.root || first.optionsId != last.optionsId || first.canvasId != last.canvasId) {
                return@awaitTypedLink "the focused Pro mount changed across the durable Open read"
            }
            cutoff.check("confirm the exact catalog root after the mounted Open read")
            when (val confirmed = runBlocking { store.recover() }) {
                is NativeWorkResult.Failed -> "Open catalog confirmation failed: " + confirmed.reason
                is NativeWorkResult.Ok -> {
                    cutoff.check("finish the exact catalog and mounted owner confirmation")
                    if (confirmed.value.route != NativeWorkMode.PRO || confirmed.value.active?.ref != durable.ref) {
                        "the acknowledged Pro catalog root changed during the mounted sample"
                    } else {
                        opened = requireNotNull(durable.state?.pro)
                        null
                    }
                }
            }
        }
        return requireNotNull(opened)
    }

    private data class TypedOpenFrame(
        val root: ViewRootForTest?, val optionsId: Int?, val canvasId: Int?, val publications: Int,
        val restoreEpoch: Int, val refusal: String?
    )

    private fun namedOpenMountRefusal(before: TypedOpenFrame, current: TypedOpenFrame, publication: Int): String? =
        when {
            current.restoreEpoch != before.restoreEpoch -> "a different startup restore entered after named Open was armed"
            current.publications != publication ->
                "Open publication expected=$publication actual=" + current.publications
            current.refusal != null -> current.refusal
            current.root !== before.root -> "the private Pro Compose root was replaced"
            current.optionsId == before.optionsId -> "the same owner-keyed Pro header is still mounted"
            current.canvasId == null || current.canvasId == before.canvasId ->
                "a fresh editable Pro canvas has not mounted"
            else -> null
        }

    private data class TypedOpenDurable(
        val route: NativeWorkMode?, val ref: NativeWorkRef?, val state: NativeWorkState?, val refusal: String?
    )

    private fun readTypedOpen(store: NativeWorkStore, cutoff: TypedLinkCutoff): TypedOpenDurable = runBlocking {
        cutoff.check("read the current private catalog for named Open")
        val catalog = when (val recovered = store.recover()) {
            is NativeWorkResult.Ok -> recovered.value
            is NativeWorkResult.Failed -> return@runBlocking TypedOpenDurable(
                null, null, null, "Pro native catalog read failed: " + recovered.reason
            )
        }
        cutoff.check("read the exact active record for named Open")
        val ref = catalog.active?.ref ?: return@runBlocking TypedOpenDurable(catalog.route, null, null, null)
        when (val work = store.load(ref)) {
            is NativeWorkResult.Ok -> TypedOpenDurable(catalog.route, ref, work.value.state, null)
            is NativeWorkResult.Failed -> TypedOpenDurable(
                catalog.route, ref, null, "active Pro record read failed: " + work.reason
            )
        }
    }

    private fun typedOpenDurableRefusal(
        previous: TypedOpenDurable, observed: TypedOpenDurable, named: NamedProjectRef,
        current: ProDocument, reset: ProDocument
    ): String? {
        observed.refusal?.let { return it }
        val ref = observed.ref ?: return "no acknowledged native root for named Open"
        if (observed.route != NativeWorkMode.PRO) return "native route expected=PRO actual=" + observed.route
        if (ref.id == previous.ref?.id) return "the previous native root remains active"
        val work = observed.state ?: return "the acknowledged native state is absent"
        if (work.id != ref.id) return "loaded native work ID is not the acknowledged root"
        if (work.mode != NativeWorkMode.PRO) return "native mode expected=PRO actual=" + work.mode
        if (work.regular != null || work.link != null) return "the native work is not standalone Pro"
        val pro = work.pro ?: return "the native Pro owner is absent"
        return when {
            pro.ownerId == previous.state?.pro?.ownerId -> "the previous Pro owner still owns the new record"
            pro.ownerId != ref.id -> "the Pro owner does not match the freshly allocated named Open root"
            pro.saveTarget.savedRef != named -> "the acknowledged named ref or version differs"
            !pro.documentEstablished -> "the native Pro canvas is not established"
            pro.document != current -> "acknowledged Current differs"
            pro.reset != reset -> "acknowledged Reset differs"
            pro.selectedLayer != 0 -> "selected layer expected=0 actual=" + pro.selectedLayer
            else -> null
        }
    }

    private fun typedJournalRefusal(context: Context): String? {
        val base = File(context.filesDir, "pending-exports/PRO.json")
        val directory = requireNotNull(base.parentFile).toPath()
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return null
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return "PRO journal directory cannot be verified"
        }
        return when {
            !Files.notExists(base.toPath(), LinkOption.NOFOLLOW_LINKS) -> "PRO journal base is present or unreadable"
            !Files.notExists(File(base.path + ".bak").toPath(), LinkOption.NOFOLLOW_LINKS) ->
                "PRO journal backup is present or unreadable"
            !Files.notExists(File(base.path + ".new").toPath(), LinkOption.NOFOLLOW_LINKS) ->
                "PRO journal temporary record is present or unreadable"
            NamedProjectIdentity.hasPendingPublication(base) -> "PRO journal publication marker remains"
            else -> null
        }
    }

    private class TypedLinkCutoff {
        private val end = SystemClock.uptimeMillis() + 15_000

        fun remaining(): Long = end - SystemClock.uptimeMillis()

        fun check(step: String) {
            if (remaining() <= 0) throw TypedLinkExpired(step)
        }
    }

    private class TypedLinkExpired(step: String) : IllegalStateException("$step: original 15s cutoff expired")

    private fun awaitTypedLink(cutoff: TypedLinkCutoff, step: String, observe: () -> String?) {
        var sampled = false
        var first: String? = null
        var latest: String? = null
        try {
            rule.waitUntil(cutoff.remaining().coerceAtLeast(1)) {
                cutoff.check("before sample")
                val refusal = observe()
                sampled = true
                if (refusal != null) {
                    if (first == null) first = refusal
                    latest = refusal
                }
                cutoff.check("after sample")
                refusal == null
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError(typedWaitFailure(step, sampled, first, latest, cutoff), timeout)
        } catch (expired: TypedLinkExpired) {
            throw AssertionError(typedWaitFailure(step, sampled, first, latest, cutoff), expired)
        }
    }

    private fun typedWaitFailure(
        step: String, sampled: Boolean, first: String?, latest: String?, cutoff: TypedLinkCutoff
    ): String = "$step: sampled=$sampled, first=" + (first ?: "none") + ", latest=" +
        (latest ?: "none") + ", cutoff=" + (cutoff.remaining() <= 0)

    private enum class TypedLinkPick { DESTINATION, ARCHIVE, ORIGINAL }

    private class TypedLinkDelivery(
        val kind: TypedLinkPick, val uri: Uri, val cutoff: TypedLinkCutoff, val verify: () -> Unit
    )

    private inner class TypedLinkMount(private val activity: ComponentActivity, private val root: File) :
        ActivityResultRegistryOwner {
        private val ownerJob = Job()
        private val rendered = AtomicBoolean(false)
        private val preferences = mutableSetOf<String>()
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val label = root.parentFile!!.name + "-" + root.name + "-" + name
                synchronized(preferences) { preferences.add(label) }
                return super.getSharedPreferences(label, mode)
            }
        }
        val openPublications = AtomicInteger()
        val failure = AtomicReference<Throwable?>()
        private val supplied = mutableListOf<TypedLinkPick>()
        val completed: List<TypedLinkPick> get() = rule.runOnIdle { supplied.toList() }
        private var expected: TypedLinkDelivery? = null
        private var view: ComposeView? = null
        private var recomposer: Recomposer? = null
        private var token: android.os.IBinder? = null
        private var retired = false
        private var restoreEpoch = 0
        private var restoring = false

        fun mount() {
            rule.activityRule.scenario.onActivity { attached ->
                check(attached === activity && view == null && !retired)
                val composeView = ComposeView(attached)
                view = composeView
                val owned = composeView.createLifecycleAwareWindowRecomposer(
                    coroutineContext = ownerJob, lifecycle = attached.lifecycle
                )
                recomposer = owned
                composeView.setParentCompositionContext(owned)
                composeView.setContent {
                    LaunchedEffect(composeView) {
                        val currentJob = currentCoroutineContext()[Job]
                        val ownedEffect = ownerJob.children.any { parent ->
                            parent.children.any { it === currentJob }
                        }
                        withFrameNanos {
                            rendered.set(ownedEffect && composeView.isAttachedToWindow &&
                                Looper.myLooper() === Looper.getMainLooper())
                        }
                    }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides this@TypedLinkMount) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(
                                beforeNativeOpenPublication = { openPublications.incrementAndGet() },
                                onNativeRestoreStage = { stage ->
                                    when (stage) {
                                        "Store recovery started" -> {
                                            restoreEpoch++
                                            restoring = true
                                        }
                                        "Editor marked ready" -> restoring = false
                                        else -> Unit
                                    }
                                }
                            )
                        }
                    }
                }
                attached.addContentView(composeView, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
                token = composeView.windowToken
                requireAttached()
            }
        }

        private fun requireAttached() {
            val current = checkNotNull(view)
            check(Looper.myLooper() === Looper.getMainLooper() && !retired &&
                current.isAttachedToWindow && token != null && current.windowToken == token &&
                activity.window.decorView.windowToken == token &&
                current.findViewTreeLifecycleOwner() === activity) { "Private linked host replaced or detached" }
        }

        fun verifyOpenBaseline(original: TypedOpenFrame) {
            requireAttached()
            check(!restoring && restoreEpoch == original.restoreEpoch) {
                "A different startup restore began before the requested named touch"
            }
            val actual = openPublications.get()
            check(actual == original.publications) {
                "Pre-input Open publications expected=" + original.publications + " actual=$actual"
            }
        }

        fun openMount(requireTypedLayer: Boolean): TypedOpenFrame = rule.runOnUiThread {
            val publications = openPublications.get()
            fun refused(reason: String) = TypedOpenFrame(null, null, null, publications, restoreEpoch, reason)
            val mount = view ?: return@runOnUiThread refused("private Pro host is absent")
            if (retired) return@runOnUiThread refused("private Pro host is retired")
            if (!mount.isAttachedToWindow) return@runOnUiThread refused("private Pro host is detached")
            if (!mount.isShown) return@runOnUiThread refused("private Pro host is hidden")
            if (restoring) return@runOnUiThread refused("private Pro startup restore is still in progress")
            if (mount.childCount != 1) {
                return@runOnUiThread refused("private Compose owner expected=1 actual=" + mount.childCount)
            }
            val root = mount.getChildAt(0) as? ViewRootForTest
                ?: return@runOnUiThread refused("private Compose test root is absent")
            val decor = activity.window.decorView
            val child = root.view
            if (token == null) return@runOnUiThread refused("private mount window token is absent")
            if (child.parent !== mount) return@runOnUiThread refused("private Compose child has a different parent")
            if (child.rootView !== decor) return@runOnUiThread refused("private Compose child has a different decor")
            if (child.windowToken != token) return@runOnUiThread refused("private Compose child window changed")
            if (decor.windowToken != token) return@runOnUiThread refused("private Activity window changed")
            if (child.findViewTreeLifecycleOwner() !== activity) return@runOnUiThread refused("private Activity owner changed")
            if (!child.isAttachedToWindow) return@runOnUiThread refused("private Compose child is detached")
            if (!child.isShown) return@runOnUiThread refused("private Compose child is hidden")
            val focused = typedFocusedWindows()
            typedDialogFocusRefusal(false, focused.size, focused.singleOrNull() === decor,
                child.hasWindowFocus(), decor.windowId?.isFocused == true)?.let { return@runOnUiThread refused(it) }
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
            val title = nodes.filter(hasText("Photo Pro ▾", substring = false)::matches)
            if (title.size != 1) return@runOnUiThread refused("Photo Pro title expected=1; candidates=" + title.size)
            if (!typedPlaced(title.single(), root)) return@runOnUiThread refused("Photo Pro title is unplaced")
            val options = nodes.filter(hasTestTag("workspace-options")::matches)
            if (options.size != 1) {
                return@runOnUiThread refused("owned Pro Options expected=1 actual=" + options.size)
            }
            val header = options.single()
            if (!typedPlaced(header, root)) return@runOnUiThread refused("owned Pro Options is unplaced")
            if (!isEnabled().matches(header)) return@runOnUiThread refused("owned Pro Options is disabled")
            val canvases = nodes.filter(hasTestTag("pro-canvas")::matches)
            if (canvases.size > 1) return@runOnUiThread refused("owned Pro canvases actual=" + canvases.size)
            val canvas = canvases.singleOrNull()
            if (requireTypedLayer) {
                if (canvas == null) return@runOnUiThread refused("editable canvas is absent")
                if (!typedPlaced(canvas, root)) return@runOnUiThread refused("editable canvas is unplaced")
                if (!hasContentDescription("Pro editable composition", substring = false).matches(canvas)) {
                    return@runOnUiThread refused("the Pro canvas is still a preview")
                }
                val layers = nodes.filter(hasTestTag("pro-layer-0")::matches)
                if (layers.size != 1) return@runOnUiThread refused("typed layer expected=1 actual=" + layers.size)
                val layer = layers.single()
                if (!typedPlaced(layer, root)) return@runOnUiThread refused("typed layer is unplaced")
                if (!isSelected().matches(layer)) return@runOnUiThread refused("typed layer is not selected")
                if (!hasText("Typed P3 original", substring = false).matches(layer)) {
                    return@runOnUiThread refused("selected layer label differs from the typed original")
                }
            }
            TypedOpenFrame(root, header.id, canvas?.id, publications, restoreEpoch, null)
        }

        fun arm(kind: TypedLinkPick, uri: Uri, cutoff: TypedLinkCutoff, verify: () -> Unit = {}) {
            rule.runOnIdle {
                cutoff.check("arm one $kind result")
                requireAttached()
                check(rendered.get()) { "The private linked producer frame is unverified" }
                check(expected == null && kind !in supplied) { "Duplicate or unconsumed destination request" }
                expected = TypedLinkDelivery(kind, uri, cutoff, verify)
            }
        }

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                try {
                    requireAttached()
                    val result = checkNotNull(expected) { "Unexpected linked picker launch" }
                    expected = null
                    result.cutoff.check("verify the " + result.kind + " request")
                    val intent = contract.createIntent(activity, input)
                    when (result.kind) {
                        TypedLinkPick.DESTINATION -> check(contract is ActivityResultContracts.StartActivityForResult &&
                            intent.action == Intent.ACTION_CREATE_DOCUMENT &&
                            intent.hasCategory(Intent.CATEGORY_OPENABLE) && intent.type == LinkedProProjectFile.MIME &&
                            intent.getStringExtra(Intent.EXTRA_TITLE) == "GZEditorPro_Pro.gzprolink") {
                            "Different action, MIME or title for linked Create Document"
                        }
                        TypedLinkPick.ARCHIVE, TypedLinkPick.ORIGINAL -> {
                            val requiredTypes = if (result.kind == TypedLinkPick.ARCHIVE)
                                ProLayeredFormat.LINKED_PRO.pickerTypes else arrayOf("image/*")
                            check(contract is ActivityResultContracts.OpenDocument &&
                                intent.action == Intent.ACTION_OPEN_DOCUMENT &&
                                intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.contentEquals(requiredTypes) == true) {
                                "Different action or type for linked Open Document role=" + result.kind
                            }
                        }
                    }
                    result.verify()
                    requireAttached()
                    result.cutoff.check("deliver the " + result.kind + " result")
                    check(dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(result.uri))) {
                        "The exact linked picker result was not dispatched"
                    }
                    supplied += result.kind
                } catch (problem: Throwable) {
                    failure.compareAndSet(null, problem)
                    throw problem
                }
            }
        }

        fun retire() {
            if (retired) return
            val cutoff = TypedLinkCutoff()
            rule.runOnUiThread {
                expected = null
                try {
                    view?.let { current ->
                        (current.parent as? ViewGroup)?.removeView(current)
                        current.disposeComposition()
                        check(!current.isAttachedToWindow) { "The private linked host remained attached" }
                    }
                } finally {
                    try { recomposer?.cancel() } finally { ownerJob.cancel() }
                }
            }
            cutoff.check("owned producer retirement")
            var phase = "view detached and cancellation requested"
            val joined = runBlocking {
                withTimeoutOrNull(cutoff.remaining().coerceAtLeast(1)) {
                    recomposer?.currentState?.first { it == Recomposer.State.ShutDown }
                    phase = "recomposer shut down"
                    ownerJob.join()
                    true
                }
            }
            check(joined == true) { "Private linked host retirement expired after $phase" }
            cutoff.check("joined private linked host")
            retired = true
        }

        fun removePreferences() {
            check(retired) { "Retain preferences until private host retirement" }
            synchronized(preferences) { preferences.forEach(activity::deleteSharedPreferences) }
        }
    }

    private fun typedFocusedWindows(): List<View> = WindowInspector.getGlobalWindowViews().filter {
        it.isAttachedToWindow && it.isShown && (it.hasWindowFocus() || it.windowId?.isFocused == true)
    }

    private fun typedPlaced(node: SemanticsNode, root: ViewRootForTest): Boolean =
        node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced &&
            !node.boundsInWindow.isEmpty

    private fun typedP3Original(): ByteArray {
        val png = ByteArrayOutputStream()
        val output = DataOutputStream(png)
        output.writeLong(0x89504e470d0a1a0aUL.toLong())
        fun chunk(type: String, data: ByteArray) {
            val name = type.toByteArray(Charsets.US_ASCII)
            output.writeInt(data.size)
            output.write(name)
            output.write(data)
            val crc = CRC32()
            crc.update(name)
            crc.update(data)
            output.writeInt(crc.value.toInt())
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply {
            writeInt(256)
            writeInt(35)
            write(byteArrayOf(16, 6, 0, 0, 0))
        }
        chunk("IHDR", header.toByteArray())
        val profile = ByteArrayOutputStream()
        profile.write("Display P3".toByteArray(Charsets.US_ASCII))
        profile.write(0)
        profile.write(0)
        DeflaterOutputStream(profile).use { it.write(PrecisionWorkingProfiles.bytes(RegularWorkingProfile.DISPLAY_P3.space)) }
        chunk("iCCP", profile.toByteArray())
        val compressed = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.NO_COMPRESSION)
        try {
            DataOutputStream(DeflaterOutputStream(compressed, deflater)).use { scanlines ->
                repeat(35) { y ->
                    scanlines.writeByte(0)
                    repeat(256) { x ->
                        if (y == 32 && x == 128) {
                            scanlines.writeShort(41_000)
                            scanlines.writeShort(37_000)
                            scanlines.writeShort(30_000)
                            scanlines.writeShort(32_768)
                        } else {
                            val hidden = y == 32 && x == 129
                            val grey = when {
                                hidden -> 65_000
                                y == 0 && x in 10..12 -> 30_000 + x - 10
                                else -> 23_000
                            }
                            repeat(3) { scanlines.writeShort(grey) }
                            scanlines.writeShort(if (hidden) 0 else 65_535)
                        }
                    }
                }
            }
        } finally {
            deflater.end()
        }
        chunk("IDAT", compressed.toByteArray())
        chunk("IEND", byteArrayOf())
        return png.toByteArray()
    }

    private fun assertTypedP3Sample(original: ByteArray) {
        val input = DataInputStream(original.inputStream())
        assertEquals(0x89504e470d0a1a0aUL.toLong(), input.readLong())
        fun readChunk(type: String): ByteArray {
            val length = input.readInt()
            check(length in 0..(input.available() - 8)) { "Invalid synthetic $type chunk framing" }
            val kind = ByteArray(4).also(input::readFully)
            assertEquals(type, kind.toString(Charsets.US_ASCII))
            val bytes = ByteArray(length).also(input::readFully)
            val crc = CRC32()
            crc.update(kind)
            crc.update(bytes)
            assertEquals(crc.value.toInt(), input.readInt())
            return bytes
        }
        val header = DataInputStream(readChunk("IHDR").inputStream())
        assertEquals(256, header.readInt())
        assertEquals(35, header.readInt())
        assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), header.readBytes())
        val profile = readChunk("iCCP")
        assertArrayEquals("Display P3\u0000\u0000".toByteArray(Charsets.US_ASCII), profile.copyOfRange(0, 12))
        val decodedProfile = InflaterInputStream(ByteArrayInputStream(profile, 12, profile.size - 12)).use { it.readBytes() }
        assertArrayEquals(PrecisionWorkingProfiles.bytes(RegularWorkingProfile.DISPLAY_P3.space), decodedProfile)
        val scanlines = InflaterInputStream(readChunk("IDAT").inputStream()).use { it.readBytes() }
        assertEquals(35 * (1 + 256 * 8), scanlines.size)
        val offset = 32 * (1 + 256 * 8) + 1 + 128 * 8
        val sample = DataInputStream(ByteArrayInputStream(scanlines, offset, scanlines.size - offset))
        assertArrayEquals(intArrayOf(41_000, 37_000, 30_000, 32_768),
            IntArray(4) { sample.readUnsignedShort() })
        assertEquals(0, readChunk("IEND").size)
        assertEquals(-1, input.read())
    }

    private fun typedNamedWire(
        context: Context, expected: NamedProjectRef, current: ProDocument, reset: ProDocument
    ): String {
        val base = typedNamedBase(context, expected.name)
        check(!NamedProjectIdentity.hasPendingPublication(base)) { "The exact named publication is still outstanding" }
        val loaded = requireNotNull(ProStore.loadNamed(context, expected.name)) { "Named typed record is missing" }
        assertEquals(expected, loaded.project)
        assertEquals(current, loaded.content.document)
        assertEquals(reset, loaded.content.resetDocument)
        assertNull(loaded.content.linkedWork)
        return base.readText(Charsets.UTF_8)
    }

    private fun typedNamedBase(context: Context, name: String): File {
        val stem = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        return File(context.filesDir, "gz_pro_projects/$stem.gzpro")
    }

    private fun assertTypedP3Wire(
        wire: JSONObject, uri: String, current: ProDocument, reset: ProDocument
    ) {
        fun requireSide(label: String, content: JSONObject, expected: ProDocument) {
            val rows = content.getJSONArray("layers")
            check(rows.length() == 1) { "$label has an unexpected layer count" }
            val row = rows.getJSONObject(0)
            val layer = expected.layers.single()
            check(row.getString("uri") == uri && row.getDouble("opacity") == layer.opacity.toDouble()) {
                "$label original slot or opacity changed"
            }
            val identity = row.optJSONObject("verifiedDisplayP3Png16")
            checkNotNull(identity) { "$label lacks its typed Display P3 profile" }
            val source = requireNotNull(layer.precisionPng16).source
            check(identity.getString("sha256") == source.sha256 && identity.getLong("bytes") == source.bytes &&
                identity.getInt("width") == source.size.width && identity.getInt("height") == source.size.height) {
                "$label typed identity or size changed"
            }
        }
        requireSide("Current", wire, current)
        requireSide("Reset", wire.getJSONObject("resetDocument"), reset)
    }

    private fun assertTypedP3Archive(
        raw: ByteArray, current: ProDocument, reset: ProDocument, original: ProMaskSourceRef
    ) {
        verifyRecipeOnly(raw)
        val input = DataInputStream(raw.inputStream())
        val magic = "GZPRO-LINKED-1\n".toByteArray(Charsets.US_ASCII)
        assertArrayEquals(magic, ByteArray(magic.size).also(input::readFully))
        val length = input.readInt()
        check(length in 1..(128 * 1024)) { "Linked metadata length is outside the one-layer fixture envelope" }
        val digest = ByteArray(32).also(input::readFully)
        val metadata = ByteArray(length).also(input::readFully)
        assertArrayEquals(digest, MessageDigest.getInstance("SHA-256").digest(metadata))
        assertEquals(-1, input.read())
        val fields = DataInputStream(metadata.inputStream())
        val recipeLength = fields.readInt()
        check(recipeLength in 1..fields.available()) { "The linked native recipe has invalid framing" }
        val recipe = ByteArray(recipeLength).also(fields::readFully).toString(Charsets.UTF_8)
        assertEquals(current.layers.single().layerId, fields.readUTF())
        assertEquals(1, fields.readInt())
        assertEquals(original.sha256, ByteArray(32).also(fields::readFully).joinToString("") { "%02x".format(it) })
        assertEquals(original.bytes, fields.readLong())
        assertEquals(original.size.width, fields.readInt())
        assertEquals(original.size.height, fields.readInt())
        assertEquals(0, fields.readInt())
        assertEquals(-1, fields.read())
        val slot = "content://pro-embedded-source.invalid/original/" + original.sha256
        assertTypedP3Wire(JSONObject(recipe), slot, current, reset)
        val parsed = requireNotNull(ProStore.decodeProject(recipe)) { "Production reader rejected the native recipe" }
        assertEquals(current.copy(layers = current.layers.map { it.copy(uri = slot) }), parsed.document)
        assertEquals(reset.copy(layers = reset.layers.map { it.copy(uri = slot) }), parsed.resetDocument)
        val resetLoss = JSONObject(recipe)
        resetLoss.getJSONObject("resetDocument").getJSONArray("layers").getJSONObject(0)
            .remove("verifiedDisplayP3Png16")
        assertEquals("Reset lacks its typed Display P3 profile",
            runCatching { assertTypedP3Wire(resetLoss, slot, current, reset) }.exceptionOrNull()?.message)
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

package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.nativeOwnerKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProPsdCopyrightUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val canvas = ProPixelSize(32, 32)
    private val planeSize = ProPixelSize(16, 16)
    private var lastAction = "fixture setup"
    private var stateDescription: () -> String = { "no mounted work" }

    @Test
    fun populatedCopyrightImportKeepsNativeCustodyWithoutArchiveAndClearsWithLastLayer() {
        val suffix = System.nanoTime().toString().takeLast(8)
        val priorName = "Copyright prior " + suffix
        val invocation = UUID.randomUUID()
        val nameBytes = ByteBuffer.allocate(16).putLong(invocation.mostSignificantBits)
            .putLong(invocation.leastSignificantBits).array()
        val savedName = "ORA " + Base64.getUrlEncoder().withoutPadding().encodeToString(nameBytes)
        assertTrue(priorName.length <= 28 && savedName.length <= 28)
        val owned = mutableListOf<Uri>()
        val adoptedFolders = mutableSetOf<String>()
        val ownedExports = mutableSetOf<String>()
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val live = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val journal = PendingExportJournal(context.filesDir)
        val host = CopyrightComposeHost(context)
        val firstFailure = AtomicReference<Throwable?>(null)
        var oraCustody: OraExportCustody? = null
        var sourceUnavailable = false
        fun recordFailure(problem: Throwable) {
            if (!firstFailure.compareAndSet(null, problem)) {
                val first = requireNotNull(firstFailure.get())
                if (problem !== first && problem.cause !== first) first.addSuppressed(problem)
            }
        }
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val red = media(owned, "prior-red.png", "image/png", solidPng(Color.RED))
            val blue = media(owned, "prior-blue.png", "image/png", solidPng(Color.BLUE))
            val originals = listOf(red, blue).associateWith(::read)
            val priorResourceName = byteArrayOf(0, -128, -1, 17)
            val base = ProDocument(listOf(
                priorPhoto(1, "Prior red", red, .25f), priorPhoto(2, "Prior blue", blue, .75f)
            ), background = ProBackground.TRANSPARENT, canvasSize = canvas,
                psdCopyright = ProPsdCopyright.fromBytes(priorResourceName, false))
            assertCopyright(base, priorResourceName, false)
            assertTrue(ProStore.save(context, priorName, base))
            val prior = requireNotNull(ProStore.loadNamed(context, priorName))
            assertEquals(priorName, prior.project.name)
            assertEquals(base, prior.content.document)
            val target = ProSaveTarget(workId = 7, name = priorName, savedRef = prior.project)
            val dirty = base.copy(layers = listOf(base.layers[0].copy(opacity = .75f), base.layers[1]))
            val later = base.copy(layers = listOf(base.layers[0].copy(opacity = .5f), base.layers[1]))
            val seededHistory = ProHistory(
                undo = listOf(ProHistoryEntry(base, resetDocument = base, selectedLayer = 1, saveTarget = target)),
                redo = listOf(ProHistoryEntry(later, resetDocument = base, selectedLayer = 1, saveTarget = target))
            )
            live.value = dirty
            session.value = ProWorkspaceSession(documentEstablished = true, selectedLayer = 1,
                history = seededHistory, resetDocument = base, entryDocument = base, saveTarget = target,
                nextWorkId = 8, contentRevision = 4, sourceRevision = 2)
            val resourceName = ByteArray(255) { it.toByte() }.apply { this[lastIndex] = -1 }
            val entry = RawResource(1034, resourceName, byteArrayOf(1))
            val goodBytes = external(listOf(entry))
            val badBytes = external(listOf(entry, entry))
            val absentBytes = external(emptyList())
            assertResources(listOf(entry, selection(97)), inspect(goodBytes).resources)
            assertRaster(inspect(goodBytes), 255, matte = false)
            val source = media(owned, "copyright.psd", ProPsdCodec.MIME, goodBytes)
            val invalid = media(owned, "duplicate.psd", ProPsdCodec.MIME, badBytes)
            val absentSource = media(owned, "absent.psd", ProPsdCodec.MIME, absentBytes)
            val initialOutput = byteArrayOf(23, 29, 31)
            val output = media(owned, "copyright-out.psd", ProPsdCodec.MIME, initialOutput)
            val absentOutput = media(owned, "absent-out.psd", ProPsdCodec.MIME, initialOutput)
            val picker = FixturePicker(null, output) {
                journal.read(ExportWorkspace.PRO)?.id?.let(ownedExports::add)
            }
            stateDescription = {
                "layers=" + live.value.layers.map { it.name } +
                    ", copyright=" + live.value.psdCopyright?.copyrighted +
                    ", selected=" + session.value.selectedLayer +
                    ", undo=" + session.value.history.undo.size +
                    ", redo=" + session.value.history.redo.size +
                    ", target=" + session.value.saveTarget.name +
                    ", imports=" + picker.imports + ", destinations=" + picker.destinations +
                    ", sourceUnavailable=" + sourceUnavailable
            }
            host.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(
                                document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {},
                                session = session.value, onSession = { session.value = it }
                            )
                        }
                    }
                }
            }
            awaitWorkspace { host.rendered.get() }
            val protected = rule.runOnIdle { session.value }
            assertEquals(seededHistory, protected.history)
            assertEquals(1, protected.selectedLayer)
            fun assertOriginals() {
                assertEquals(prior, ProStore.loadNamed(context, priorName))
                originals.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
                if (sourceUnavailable) assertUnavailable(source) else assertArrayEquals(goodBytes, read(source))
                assertArrayEquals(badBytes, read(invalid))
                assertArrayEquals(absentBytes, read(absentSource))
            }
            // Import details follows adoption. Exercise cancellation at the actual picker.
            for ((index, input) in listOf<Uri?>(null, invalid).withIndex()) {
                rule.runOnIdle { picker.input = input }
                option("Import PSD…")
                waitText("Unsaved Pro changes")
                tapText("Discard")
                waitText(if (index == 0) "PSD import canceled. Current work kept."
                    else "The PSD contains duplicate or excessive document resources. Current work kept.")
                awaitWorkspace()
                rule.runOnIdle {
                    assertEquals(dirty, live.value)
                    assertEquals(protected, session.value)
                    assertEquals(index + 1, picker.imports)
                    assertEquals(0, picker.destinations)
                }
                assertNull(journal.read(ExportWorkspace.PRO))
                assertArrayEquals(initialOutput, read(output))
                assertArrayEquals(initialOutput, read(absentOutput))
                assertOriginals()
            }

            rule.runOnIdle { picker.input = source }
            option("Import PSD…")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            waitText("PSD import details")
            val imported = rule.runOnIdle { live.value }
            assertEquals(listOf(RED_ID, BLUE_ID), imported.layers.map { it.layerId })
            assertEquals(listOf(RED, BLUE), imported.layers.map { it.name })
            assertEquals(canvas, imported.canvasSize)
            assertNull(imported.layerTree)
            assertTrue(imported.layers.all { it.paintedMask == null })
            assertCopyright(imported, resourceName, true)
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            assertEquals(3, picker.imports)
            val sources = imported.layers.map { Uri.parse(it.uri) }
            for (uri in sources) {
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedFolders += uri.pathSegments[1]
            }
            assertEquals(1, adoptedFolders.size)
            rule.onNodeWithText(COPYRIGHT_RECORD + " — " + IMPORT_RETAIN, substring = false)
                .performScrollTo().assertIsDisplayed()
            rule.onNodeWithText(COPYRIGHT_RECORD + " — " + SOURCE_ONLY, substring = false).assertDoesNotExist()
            tapText("Done")
            awaitWorkspace()
            val frozen = sources.associateWith(::read)
            for ((index, uri) in sources.withIndex()) {
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(frozen.getValue(uri), 0, frozen.getValue(uri).size))
                try {
                    assertEquals(16, bitmap.width)
                    assertEquals(16, bitmap.height)
                    for (y in 0 until 16) for (x in 0 until 16) {
                        assertEquals(if (index == 0) Color.RED else Color.BLUE, bitmap.getPixel(x, y))
                    }
                } finally { bitmap.recycle() }
            }
            assertOriginals()
            rule.selectProLayer(RED)
            rule.openProTool("Blend")
            val beforeEdit = rule.runOnIdle { session.value }
            lastAction = "edit imported red layer opacity to 50 percent"
            rule.onNodeWithTag("pro-layer-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(.5f)) }
            val edited = imported.copy(layers = listOf(imported.layers[0].copy(opacity = .5f), imported.layers[1]))
            await("opacity edit commits once") {
                live.value == edited && session.value.history.undo.size == beforeEdit.history.undo.size + 1
            }
            rule.runOnIdle {
                assertEquals(imported, session.value.history.undo.last().document)
                assertTrue(session.value.history.redo.isEmpty())
                assertEquals(beforeEdit.contentRevision + 1, session.value.contentRevision)
                assertEquals(beforeEdit.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeEdit.saveTarget, session.value.saveTarget)
                assertEquals(0, session.value.selectedLayer)
            }
            history("Undo")
            await("Undo restores imported layer opacity and copyright") {
                live.value == imported && session.value.history.redo.isNotEmpty()
            }
            history("Redo")
            await("Redo restores edited layer opacity and copyright") {
                live.value == edited && session.value.history.redo.isEmpty()
            }
            assertEquals(imported.layers[1], rule.runOnIdle { live.value.layers[1] })
            assertCopyright(rule.runOnIdle { live.value }, resourceName, true)

            option("Save project as…")
            val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            field.assertIsDisplayed().assertIsEnabled().performTextReplacement(savedName)
            field.assertTextContains(savedName, substring = false)
            lastAction = "save named copyright project " + savedName
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            await("saved target acknowledges exact entered name") { session.value.saveTarget.savedRef?.name == savedName }
            val saved = requireNotNull(ProStore.loadNamed(context, savedName))
            assertEquals(savedName, saved.project.name)
            assertEquals(saved.project, rule.runOnIdle { session.value.saveTarget.savedRef })
            assertEquals(edited, saved.content.document)
            assertCopyright(saved.content.document, resourceName, true)
            assertOriginals()

            // The subsequent named reopen/export cannot recover the record from the source PSD.
            lastAction = "remove the original PSD after native save"
            assertEquals(1, resolver.delete(source, null, null))
            owned.remove(source)
            sourceUnavailable = true
            assertUnavailable(source)
            val previousOwner = rule.runOnIdle { session.value.ownerId }
            lastAction = "retire live import state and create fresh keyed composition"
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            awaitWorkspace()
            option("Open project…")
            waitText(savedName)
            tapText(savedName, scroll = true)
            await("named Open restores edited document and exact target without source PSD") {
                live.value == edited && session.value.saveTarget.savedRef == saved.project
            }
            awaitWorkspace()
            assertNotEquals(previousOwner, rule.runOnIdle { session.value.ownerId })
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            assertCopyright(rule.runOnIdle { live.value }, resourceName, true)
            assertUnavailable(source)
            val beforeOutput = rule.runOnIdle { session.value }

            option("Export PSD…")
            waitText("Export PSD")
            rule.onNodeWithText(COPYRIGHT_RECORD + " — " + EXPORT_RETAIN, substring = false)
                .performScrollTo().assertIsDisplayed()
            tapText("Cancel")
            awaitWorkspace()
            rule.runOnIdle {
                assertEquals(edited, live.value)
                assertEquals(beforeOutput, session.value)
                assertEquals(0, picker.destinations)
            }
            assertNull(journal.read(ExportWorkspace.PRO))
            assertArrayEquals(initialOutput, read(output))
            assertArrayEquals(initialOutput, read(absentOutput))
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()

            option("Export PSD…")
            waitText("Export PSD")
            rule.onNodeWithText(COPYRIGHT_RECORD + " — " + EXPORT_RETAIN, substring = false)
                .performScrollTo().assertIsDisplayed()
            tapText("Choose destination…")
            waitText("PSD document exported.", substring = true)
            await("PSD publication is complete") { journal.read(ExportWorkspace.PRO) == null }
            val exportedBytes = read(output)
            val raw = inspect(exportedBytes)
            val selected = raw.layers.single { it.nativeId == RED_ID }.id
            assertResources(listOf(entry,
                RawResource(1039, byteArrayOf(), PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)),
                selection(selected)
            ), raw.resources.sortedBy { it.id })
            assertRaster(raw, 128, matte = true)
            assertEquals(1, picker.destinations)
            rule.runOnIdle {
                assertEquals(edited, live.value)
                assertEquals(beforeOutput.history, session.value.history)
                assertEquals(beforeOutput.selectedLayer, session.value.selectedLayer)
                assertEquals(beforeOutput.contentRevision, session.value.contentRevision)
                assertEquals(beforeOutput.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeOutput.saveTarget, session.value.saveTarget)
            }
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()

            // The archive-independent named owner discloses its native-only record before editable ORA delivery.
            assertEquals(imported, saved.content.resetDocument)
            val rawNamed = namedCopyrightFiles(saved.project) + namedCopyrightFiles(prior.project)
            val oraGeneration = rule.runOnIdle { generation.intValue }
            val ora = media(owned, "copyright-out.ora", ProOraPreparedExport.MIME, initialOutput)
            assertArrayEquals(initialOutput, read(ora))
            val nativeOwner = beforeOutput.nativeOwnerKey()

            fun custodyRefusal(): String? {
                if (!host.acceptsDelivery) return "private Pro host detached"
                val observed = session.value
                return when {
                    !mounted.value || generation.intValue != oraGeneration -> "named Pro mount changed"
                    observed.ownerId != beforeOutput.ownerId || observed.nativeOwnerKey() != nativeOwner ->
                        "named Pro owner changed"
                    observed.saveTarget != beforeOutput.saveTarget -> "named target changed"
                    live.value != edited -> "live Current changed"
                    observed.resetDocument != imported -> "live Reset changed"
                    observed.history != beforeOutput.history -> "ordered history changed"
                    observed.contentRevision != beforeOutput.contentRevision -> "content revision changed"
                    observed.sourceRevision != beforeOutput.sourceRevision -> "source revision changed"
                    observed.selectedLayer != beforeOutput.selectedLayer -> "selected layer changed"
                    else -> null
                }
            }

            fun assertOraCustody() {
                val refusal = custodyRefusal()
                check(refusal == null) { "Copyright OpenRaster custody: $refusal" }
                assertCopyright(live.value, resourceName, true)
                assertCopyright(requireNotNull(session.value.resetDocument), resourceName, true)
            }

            rule.runOnIdle { assertOraCustody() }
            assertCopyright(saved.content.resetDocument, resourceName, true)
            check(oraJournalAbsent()) { "The Pro export journal is occupied before OpenRaster" }
            val cutoff = OraCopyrightCutoff()
            val custody = OraExportCustody(savedName, nativeOwner, edited, imported,
                frozen.keys.map { it.toString() }.toSet(), resourceName)
            oraCustody = custody
            cutoff.requireTime("arm OpenRaster stage ownership")
            rule.runOnIdle {
                picker.openRasterDestination = { intent, deliver ->
                    // Capture the first expiry before even attempting to identify the persisted request.
                    val expired = cutoff.expiry("OpenRaster destination callback")
                    if (expired != null) recordFailure(expired)
                    try {
                        host.requireAttached()
                        assertOraCustody()
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT) { "OpenRaster picker action differs" }
                        check(intent.type == ProOraPreparedExport.MIME) { "OpenRaster picker MIME differs" }
                        check(intent.hasCategory(Intent.CATEGORY_OPENABLE)) { "OpenRaster picker is not openable" }
                        check(intent.getStringExtra(Intent.EXTRA_TITLE) == ORA_FILENAME) { "OpenRaster picker title differs" }
                        check(picker.openRasterDestinations == 0) { "OpenRaster picker already attempted delivery" }
                        val pending = requireNotNull(journal.read(ExportWorkspace.PRO)) { "OpenRaster PICKING record absent" }
                        custody.acknowledgeRequest(pending, cutoff, expired != null)
                        firstFailure.get()?.let { throw it }
                        deliver(ora) { cutoff.requireTime("dispatch exact OpenRaster destination") }
                    } catch (problem: Throwable) {
                        recordFailure(problem)
                        val first = requireNotNull(firstFailure.get())
                        if (first is Exception) throw first
                        throw IllegalStateException("The owned OpenRaster destination was refused", first)
                    }
                }
            }

            val options = hasText("Options", substring = false)
            val exportOra = hasText("Export OpenRaster…", substring = false)
            val dialog = hasTestTag("pro-openraster-review") and hasAnyAncestor(isDialog())
            val insideReview = hasAnyAncestor(dialog)
            val title = hasText("Export OpenRaster", substring = false) and insideReview
            val possibleLoss = hasText(COPYRIGHT_RECORD, substring = true) and insideReview
            val exactLoss = hasText("$COPYRIGHT_RECORD — $ORA_OMIT", substring = false) and insideReview
            val choose = hasText("Choose destination…", substring = false) and insideReview

            lastAction = "open Options for OpenRaster"
            rule.onNode(options).assertIsDisplayed().assertIsEnabled().performTouchInput {
                cutoff.requireTime(lastAction)
                click(center)
            }
            awaitOraCopyright(cutoff, "OpenRaster option") {
                rule.runOnIdle(::custodyRefusal) ?: when (val count = rule.onAllNodes(exportOra).fetchSemanticsNodes().size) {
                    0 -> "OpenRaster option absent"
                    1 -> if (rule.onAllNodes(exportOra and isEnabled()).fetchSemanticsNodes().size == 1) null
                        else "OpenRaster option disabled"
                    else -> "OpenRaster option count=$count"
                }
            }
            lastAction = "touch Export OpenRaster"
            rule.onNode(exportOra).performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput {
                cutoff.requireTime(lastAction)
                click(center)
            }
            fun reviewRefusal(): String? {
                rule.runOnIdle(::custodyRefusal)?.let { return it }
                val reviews = rule.onAllNodes(dialog, useUnmergedTree = true).fetchSemanticsNodes().size
                if (reviews != 1) return "attached tagged review count=$reviews"
                val titles = rule.onAllNodes(title, useUnmergedTree = true).fetchSemanticsNodes().size
                if (titles != 1) return "exact OpenRaster review title count=$titles"
                val rows = rule.onAllNodes(possibleLoss, useUnmergedTree = true).fetchSemanticsNodes()
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text }.filter { COPYRIGHT_RECORD in it }
                oraLossRefusal(rows)?.let { return it }
                val actions = rule.onAllNodes(choose, useUnmergedTree = true).fetchSemanticsNodes().size
                if (actions != 1) return "OpenRaster destination action count=$actions"
                return if (rule.onAllNodes(choose and isEnabled(), useUnmergedTree = true)
                    .fetchSemanticsNodes().size == 1) null else "OpenRaster destination action disabled"
            }
            awaitOraCopyright(cutoff, "OpenRaster copyright review", ::reviewRefusal)
            rule.onNode(exactLoss, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            assertArrayEquals(initialOutput, read(ora))
            check(oraJournalAbsent()) { "The Pro export journal appeared before choosing OpenRaster" }
            assertEquals(0, rule.runOnIdle { picker.openRasterDestinations })
            custody.acknowledgeReview(cutoff)
            val finalReviewRefusal = reviewRefusal()
            check(finalReviewRefusal == null) { "OpenRaster review changed before choosing: $finalReviewRefusal" }
            rule.onNode(exactLoss, useUnmergedTree = true).assertIsDisplayed()
            lastAction = "touch OpenRaster Choose destination"
            rule.onNode(choose, useUnmergedTree = true).assertIsDisplayed().assertIsEnabled().performTouchInput {
                cutoff.requireTime(lastAction)
                click(center)
            }
            awaitOraCopyright(cutoff, "OpenRaster publication") {
                firstFailure.get()?.let { throw it }
                val readerRefusal = rule.runOnIdle {
                    custodyRefusal() ?: when {
                        picker.openRasterDestinations != 1 -> "exact OpenRaster destination callback absent or repeated"
                        custody.requestStage == null -> "exact OpenRaster stage not captured"
                        else -> null
                    }
                }
                readerRefusal ?: when {
                    !oraJournalAbsent() -> "OpenRaster journal bytes still present"
                    rule.onAllNodes(dialog, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() ->
                        "OpenRaster review still attached"
                    rule.onAllNodes(options and isEnabled()).fetchSemanticsNodes().size != 1 ->
                        "named Pro editor Options not restored"
                    else -> null
                }
            }
            val oraStage = requireNotNull(rule.runOnIdle {
                assertOraCustody()
                picker.openRasterDestination = null
                assertEquals(1, picker.destinations)
                custody.requestStage
            })
            val deliveredStage = File(context.filesDir, "ora-exports-v1/" + oraStage.id + ".ora")
            assertTrue("The delivered OpenRaster stage was not retired",
                Files.notExists(deliveredStage.toPath(), LinkOption.NOFOLLOW_LINKS))
            val oraBytes = read(ora)
            assertEquals(oraStage.bytes, oraBytes.size.toLong())
            assertEquals(oraStage.sha256, NativeWorkFiles.digest(oraBytes))
            assertCopyrightOraArchive(oraBytes, savedName) { cutoff.requireTime("read editable OpenRaster output") }
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            assertEquals(prior, ProStore.loadNamed(context, priorName))
            rawNamed.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
            assertArrayEquals(exportedBytes, read(output))
            assertArrayEquals(initialOutput, read(absentOutput))
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()
            rule.runOnIdle { assertOraCustody() }
            cutoff.requireTime("OpenRaster output and unchanged native custody")

            // Actual layer actions retain the document carrier until its last owning leaf is gone.
            rule.selectProLayer(BLUE)
            val beforeFirstRemoval = rule.runOnIdle { session.value }
            tapText("Remove layer", scroll = true)
            val oneLayer = edited.copy(layers = listOf(edited.layers[0]))
            await("removing one leaf keeps the copyright and records one edit") {
                live.value == oneLayer &&
                    session.value.history.undo.size == beforeFirstRemoval.history.undo.size + 1
            }
            assertCopyright(rule.runOnIdle { live.value }, resourceName, true)
            rule.selectProLayer(RED)
            val beforeLastRemoval = rule.runOnIdle { session.value }
            tapText("Remove layer", scroll = true)
            val empty = oneLayer.copy(layers = emptyList(), psdCopyright = null)
            await("removing the final leaf clears document copyright in one edit") {
                live.value == empty &&
                    session.value.history.undo.size == beforeLastRemoval.history.undo.size + 1
            }
            assertTrue(ProMath.valid(rule.runOnIdle { live.value }))
            rule.runOnIdle {
                assertNull(live.value.psdCopyright)
                assertEquals(oneLayer, session.value.history.undo.last().document)
                assertTrue(session.value.history.redo.isEmpty())
                assertEquals(beforeLastRemoval.contentRevision + 1, session.value.contentRevision)
                assertEquals(beforeLastRemoval.saveTarget, session.value.saveTarget)
                assertEquals(beforeLastRemoval.resetDocument, session.value.resetDocument)
            }
            history("Undo")
            await("Undo restores the last leaf and its copyright") {
                live.value == oneLayer && session.value.history.redo.isNotEmpty()
            }
            assertCopyright(rule.runOnIdle { live.value }, resourceName, true)
            history("Redo")
            await("Redo clears the last leaf and copyright again") {
                live.value == empty && session.value.history.redo.isEmpty()
            }
            history("Undo")
            await("Undo leaves populated editable work ready for a later import") {
                live.value == oneLayer && session.value.history.redo.isNotEmpty()
            }

            // A later document with no resource must not inherit the retired document's carrier.
            rule.runOnIdle { picker.input = absentSource; picker.output = absentOutput }
            option("Import PSD…")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            waitText("PSD import details")
            val absent = rule.runOnIdle { live.value }
            assertEquals(listOf(RED_ID, BLUE_ID), absent.layers.map { it.layerId })
            assertEquals(listOf(RED, BLUE), absent.layers.map { it.name })
            assertTrue(absent.layers.all { it.opacity == 1f })
            assertNull(absent.psdCopyright)
            assertEquals(4, picker.imports)
            rule.onNodeWithText(COPYRIGHT_RECORD, substring = true).assertDoesNotExist()
            val absentSources = absent.layers.map { Uri.parse(it.uri) }
            for (uri in absentSources) {
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedFolders += uri.pathSegments[1]
            }
            tapText("Done")
            awaitWorkspace()
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            val absentFrozen = absentSources.associateWith(::read)
            val beforeAbsentOutput = rule.runOnIdle { session.value }
            option("Export PSD…")
            waitText("Export PSD")
            rule.onNodeWithText(COPYRIGHT_RECORD, substring = true).assertDoesNotExist()
            tapText("Choose destination…")
            waitText("PSD document exported.", substring = true)
            await("absent-resource PSD publication is complete") { journal.read(ExportWorkspace.PRO) == null }
            val absentRaw = inspect(read(absentOutput))
            val absentSelected = absentRaw.layers.single { it.nativeId == RED_ID }.id
            assertResources(listOf(
                RawResource(1039, byteArrayOf(), PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)),
                selection(absentSelected)
            ), absentRaw.resources)
            assertRaster(absentRaw, 255, matte = true)
            assertEquals(2, picker.destinations)
            rule.runOnIdle {
                assertEquals(absent, live.value)
                assertEquals(beforeAbsentOutput.history, session.value.history)
                assertEquals(beforeAbsentOutput.selectedLayer, session.value.selectedLayer)
                assertEquals(beforeAbsentOutput.contentRevision, session.value.contentRevision)
                assertEquals(beforeAbsentOutput.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeAbsentOutput.saveTarget, session.value.saveTarget)
            }
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            assertArrayEquals(exportedBytes, read(output))
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            absentFrozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()
        } catch (problem: Throwable) {
            recordFailure(problem)
        } finally {
            fun cleanup(action: () -> Unit) {
                try {
                    action()
                } catch (problem: Throwable) {
                    recordFailure(problem)
                }
            }
            cleanup {
                val retirement = OraCopyrightCutoff()
                host.drain(retirement)
                val current = journal.read(ExportWorkspace.PRO)
                if (current != null && current.id in ownedExports && current.mime == ProPsdCodec.MIME) {
                    val transfer = ProOraExportTransfer(context)
                    val request = requireNotNull(ProOraPreparedExport.decode(current)) { "Retained unreadable PSD cleanup recipe" }
                    check(request.format == ProLayeredFormat.PSD) { "Retained a different PSD cleanup format" }
                    transfer.verify(request.stage)
                    check(journal.read(ExportWorkspace.PRO) == current) { "Retained changed PSD cleanup request" }
                    retirement.requireTime("retire the previously owned PSD request")
                    check(journal.discard(current)) { "The previously owned PSD request was no longer current" }
                    check(oraJournalAbsent()) { "Retained unresolved PSD export journal bytes" }
                    transfer.discard(request.stage)
                }
                oraCustody?.retire(journal, host, retirement)
                check(oraJournalAbsent()) { "Retained unresolved Pro export custody" }
                live.value.layers.filter { it.layerId in setOf(RED_ID, BLUE_ID) }.forEach { layer ->
                    val uri = Uri.parse(layer.uri)
                    if (runCatching { ProOraSourceStore.requireSource(context, uri) }.getOrDefault(false)) {
                        adoptedFolders += uri.pathSegments[1]
                    }
                }
                cleanup { ProStore.delete(context, savedName) }
                cleanup { ProStore.delete(context, priorName) }
                adoptedFolders.forEach { folder -> cleanup { removeOwnedFolder(folder) } }
                owned.forEach { uri -> cleanup { resolver.delete(uri, null, null) } }
                stateDescription = { "fixture retired" }
            }
        }
        firstFailure.get()?.let { throw it }
    }

    private fun assertCopyright(document: ProDocument, name: ByteArray, copyrighted: Boolean) {
        val carrier = requireNotNull(document.psdCopyright)
        assertEquals(name.size, carrier.nameByteCount)
        assertEquals(copyrighted, carrier.copyrighted)
        assertArrayEquals(name, carrier.copyNameBytes())
    }

    private fun oraJournalAbsent(): Boolean = listOf("", ".bak", ".new").all { suffix ->
        Files.notExists(File(context.filesDir, "pending-exports/PRO.json$suffix").toPath(),
            LinkOption.NOFOLLOW_LINKS)
    }

    private inner class CopyrightComposeHost(private val activity: ComponentActivity) {
        private val ownerJob = Job()
        private val allowContent = mutableStateOf(true)
        private var view: ComposeView? = null
        private var recomposer: Recomposer? = null
        private var token: android.os.IBinder? = null
        val rendered = AtomicBoolean(false)
        var drained = false
            private set
        val acceptsDelivery get() = allowContent.value && view?.isAttachedToWindow == true

        fun setContent(content: @Composable () -> Unit) {
            rule.activityRule.scenario.onActivity { attached ->
                check(attached === activity) { "Copyright mount Activity changed" }
                check(view == null) { "Copyright host was already mounted" }
                check(allowContent.value) { "Copyright host was already retired" }
                val composeView = ComposeView(attached)
                view = composeView
                val owned = composeView.createLifecycleAwareWindowRecomposer(
                    coroutineContext = ownerJob, lifecycle = attached.lifecycle
                )
                recomposer = owned
                composeView.setParentCompositionContext(owned)
                composeView.setContent {
                    if (allowContent.value) {
                        LaunchedEffect(composeView) {
                            val effect = currentCoroutineContext()[Job]
                            val ownedEffect = ownerJob.children.any { parent ->
                                parent.children.any { it === effect }
                            }
                            withFrameNanos {
                                rendered.set(ownedEffect && composeView.isAttachedToWindow &&
                                    Looper.myLooper() == Looper.getMainLooper())
                            }
                        }
                        content()
                    }
                }
                attached.addContentView(composeView, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
                token = composeView.windowToken
                requireAttached()
            }
        }

        fun requireAttached() {
            check(Looper.myLooper() === Looper.getMainLooper())
            val composeView = checkNotNull(view)
            check(acceptsDelivery && token != null && composeView.windowToken == token &&
                activity.window.decorView.windowToken == token) { "Copyright host window or mount changed" }
            check(composeView.findViewTreeLifecycleOwner() === activity &&
                composeView.findViewTreeViewModelStoreOwner() === activity &&
                composeView.findViewTreeSavedStateRegistryOwner() === activity) {
                "Copyright host Activity ViewTree owners changed"
            }
        }

        fun drain(cutoff: OraCopyrightCutoff) {
            if (drained) return
            check(Looper.myLooper() != Looper.getMainLooper())
            rule.runOnUiThread {
                allowContent.value = false
                try {
                    view?.let { composeView ->
                        (composeView.parent as? ViewGroup)?.removeView(composeView)
                        composeView.disposeComposition()
                        check(!composeView.isAttachedToWindow) { "Copyright host remained attached" }
                    }
                } finally {
                    try { recomposer?.cancel() } finally { ownerJob.cancel() }
                }
            }
            val remaining = cutoff.remainingNanos() / 1_000_000L
            check(remaining > 0) { "No time remains to verify copyright host retirement" }
            var lastSafe = "owned view detached and cancellation requested"
            val finished = runBlocking {
                withTimeoutOrNull(remaining) {
                    recomposer?.currentState?.first { it == Recomposer.State.ShutDown }
                    lastSafe = "owned recomposer shut down"
                    ownerJob.join()
                    true
                }
            }
            check(finished == true) { "Copyright producer drain expired after $lastSafe" }
            cutoff.requireTime("copyright host retirement")
            drained = true
        }
    }

    private inner class OraExportCustody(
        private val archiveName: String, private val owner: String, private val current: ProDocument,
        private val reset: ProDocument, private val sources: Set<String>, private val resourceName: ByteArray
    ) {
        private val directory = File(context.filesDir, "ora-exports-v1")
        private val transfer = ProOraExportTransfer(context)
        private val baseline = stageFiles().map { it.name }.toSet()
        private var reviewedStage: ProOraExportStage? = null
        private var pickedRequest: PendingExport? = null
        val requestStage get() = reviewedStage.takeIf { pickedRequest != null }

        private fun stageFiles(): List<File> {
            if (Files.notExists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
            check(Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                "Cannot verify the OpenRaster stage directory"
            }
            return requireNotNull(directory.listFiles()) { "Cannot enumerate the OpenRaster stage directory" }.toList()
        }

        private fun stageFile(stage: ProOraExportStage) = File(directory, stage.id + ".ora")

        private fun findStage(cutoff: OraCopyrightCutoff): ProOraExportStage? {
            var result: ProOraExportStage? = null
            for (file in stageFiles()) {
                cutoff.requireTime("identify the invocation-owned OpenRaster stage")
                if (file.name in baseline || file.extension != "ora") continue
                val id = file.nameWithoutExtension
                if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) continue
                check(NativeWorkFiles.regular(file) && file.length() in 1L..65_536L) {
                    "Retained an unreadable or oversized new OpenRaster stage"
                }
                val bytes = file.inputStream().use { stream ->
                    val selected = ByteArray(65_537)
                    var offset = 0
                    while (offset < selected.size) {
                        cutoff.requireTime("read the staged OpenRaster")
                        val count = stream.read(selected, offset, selected.size - offset)
                        if (count < 0) break
                        check(count > 0) { "Retained a stalled staged OpenRaster read" }
                        offset += count
                    }
                    check(offset in 1..65_536) { "Retained an empty or oversized staged OpenRaster" }
                    selected.copyOf(offset)
                }
                val archive = ProOraArchive.read(ByteArrayInputStream(bytes)) {
                    cutoff.requireTime("identify a staged OpenRaster archive")
                }
                if (archive.name != archiveName) continue
                assertCopyrightOraArchive(archive, archiveName) {
                    cutoff.requireTime("verify the staged OpenRaster pixels")
                }
                check(result == null) { "Retained ambiguous invocation-named OpenRaster stages" }
                result = ProOraExportStage(id, bytes.size.toLong(), NativeWorkFiles.digest(bytes),
                    ProLayeredFormat.OPEN_RASTER)
            }
            return result
        }

        fun acknowledgeReview(cutoff: OraCopyrightCutoff) {
            check(reviewedStage == null)
            val stage = requireNotNull(findStage(cutoff)) { "No uniquely owned OpenRaster review stage" }
            reviewedStage = stage
            transfer.verify(stage)
            cutoff.requireTime("bind the exact OpenRaster review stage")
        }

        private fun verifyRequest(pending: PendingExport, stage: ProOraExportStage, chooseCallback: Boolean) {
            check(pending.workspace == ExportWorkspace.PRO && pending.nativeOwnerId == owner) {
                "Retained an OpenRaster request with a different owner"
            }
            check(pending.phase == PendingExportPhase.PICKING ||
                (!chooseCallback && pending.phase == PendingExportPhase.RETRY)) {
                "Retained a Pro export request outside PICKING or RETRY"
            }
            check(pending.destination == null && pending.uncertainDestinations.isEmpty()) {
                "Retained a Pro export request with destination custody"
            }
            check(pending.mime == ProOraPreparedExport.MIME && pending.filename == ORA_FILENAME) {
                "Retained a Pro export request with different format or filename"
            }
            val picked = pickedRequest
            check(picked == null || picked.copy(phase = pending.phase) == pending) {
                "Retained a changed OpenRaster request"
            }
            val request = requireNotNull(ProOraPreparedExport.decode(pending)) { "Retained an unreadable OpenRaster recipe" }
            check(request.encode() == pending.recipe) { "Retained a differently encoded OpenRaster recipe" }
            check(request.stage == stage && request.format == ProLayeredFormat.OPEN_RASTER) {
                "Retained an OpenRaster request with a different stage identity"
            }
            assertOraNativeSides(request.primary, request.reset, current, reset, resourceName)
            assertEquals(sources, request.protectedSourceUris)
        }

        fun acknowledgeRequest(pending: PendingExport, cutoff: OraCopyrightCutoff, alreadyExpired: Boolean) {
            check(pickedRequest == null) { "OpenRaster destination callback repeated" }
            val stage = requireNotNull(reviewedStage) { "OpenRaster callback has no verified review stage" }
            verifyRequest(pending, stage, chooseCallback = true)
            transfer.verify(stage)
            pickedRequest = pending
            if (!alreadyExpired) cutoff.requireTime("bind the exact OpenRaster PICKING record")
        }

        fun retire(journal: PendingExportJournal, host: CopyrightComposeHost, cutoff: OraCopyrightCutoff) {
            check(host.drained) { "Retained OpenRaster custody because the producer did not drain" }
            val expected = reviewedStage ?: findStage(cutoff)
            val verified = expected?.takeUnless { Files.notExists(stageFile(it).toPath(), LinkOption.NOFOLLOW_LINKS) }
                ?.also { transfer.verify(it) }
            val pending = journal.read(ExportWorkspace.PRO)
            if (pending != null) {
                val stage = requireNotNull(verified) { "Retained Pro export state without a verified owned stage" }
                verifyRequest(pending, stage, chooseCallback = false)
                check(journal.read(ExportWorkspace.PRO) == pending) { "Retained a changed OpenRaster request" }
                cutoff.requireTime("retire the exact OpenRaster journal")
                check(journal.discard(pending)) { "The owned OpenRaster request was no longer current" }
            }
            check(oraJournalAbsent()) { "Retained unresolved Pro export journal bytes" }
            if (verified != null) {
                cutoff.requireTime("retire the exact drained OpenRaster stage")
                transfer.verify(verified)
                check(oraJournalAbsent()) { "Retained OpenRaster stage with a new journal owner" }
                cutoff.requireTime("delete only the exact drained OpenRaster stage")
                transfer.discard(verified)
                check(Files.notExists(stageFile(verified).toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    "The exact owned OpenRaster stage was not retired"
                }
            }
        }
    }

    private fun assertOraNativeSides(
        current: ProDocument, reset: ProDocument, expectedCurrent: ProDocument, expectedReset: ProDocument,
        resourceName: ByteArray
    ) {
        assertEquals("PICKING Current", expectedCurrent, current)
        assertEquals("PICKING Reset", expectedReset, reset)
        assertNotEquals(current, reset)
        assertCopyright(current, resourceName, true)
        assertCopyright(reset, resourceName, true)
    }

    private fun namedCopyrightFiles(project: NamedProjectRef): Map<File, ByteArray> {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(project.name.toByteArray(Charsets.UTF_8))
        val record = File(context.filesDir, "gz_pro_projects/$key.gzpro")
        val identity = File(context.filesDir, "named-project-identities/pro/$key.id")
        check(NativeWorkFiles.regular(record) && NativeWorkFiles.regular(identity)) {
            "The named copyright record or identity is missing"
        }
        val bytes = record.readBytes()
        val identityBytes = identity.readBytes()
        assertEquals(project.version, NativeWorkFiles.digest(bytes))
        assertEquals(project.id, identityBytes.toString(Charsets.UTF_8))
        return mapOf(record to bytes, identity to identityBytes)
    }

    private fun oraLossRefusal(rows: List<String>): String? = when {
        rows.isEmpty() -> "PSD 0x040A loss row absent"
        rows.size != 1 -> "PSD 0x040A loss row count=" + rows.size
        rows.single() != "$COPYRIGHT_RECORD — $ORA_OMIT" -> "PSD 0x040A loss row has wrong detail"
        else -> null
    }

    private class OraCopyrightCutoff {
        private val end = System.nanoTime() + 15_000_000_000L
        fun remainingNanos(): Long = end - System.nanoTime()
        fun expiry(phase: String): IllegalStateException? =
            if (remainingNanos() <= 0) IllegalStateException("$phase exceeded the 15 s allowance") else null
        fun requireTime(phase: String) {
            expiry(phase)?.let { throw it }
        }
    }

    private fun awaitOraCopyright(cutoff: OraCopyrightCutoff, phase: String, sample: () -> String?) {
        var firstRefusal: String? = null
        var latestSample: String? = null
        fun diagnostic() = "$phase: first refusal=" + (firstRefusal ?: "none") +
            "; latest=" + (latestSample ?: "no sample")
        val remainingMillis = cutoff.remainingNanos() / 1_000_000L
        check(remainingMillis > 0) { diagnostic() }
        try {
            rule.waitUntil(remainingMillis) {
                check(cutoff.remainingNanos() > 0) { diagnostic() }
                val refusal = sample()
                if (firstRefusal == null && refusal != null) firstRefusal = refusal
                latestSample = refusal ?: "all terms valid"
                check(cutoff.remainingNanos() > 0) { "Expired observation: " + diagnostic() }
                refusal == null
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError(diagnostic(), timeout)
        }
    }

    private fun assertCopyrightOraArchive(bytes: ByteArray, name: String, checkActive: () -> Unit) {
        val archive = ProOraArchive.read(ByteArrayInputStream(bytes), checkActive)
        assertCopyrightOraArchive(archive, name, checkActive)
    }

    private fun assertCopyrightOraArchive(archive: ProOraPackage, name: String, checkActive: () -> Unit) {
        assertEquals(name, archive.name)
        assertEquals(canvas, archive.size)
        val leaves = archive.roots.map { it as? ProOraNode.Layer ?: error("OpenRaster root is not a separate raster") }
        assertEquals(listOf(RED_ID, BLUE_ID), leaves.map { it.id })
        assertEquals(listOf(RED, BLUE), leaves.map { it.name })
        assertEquals(listOf(0 to 8, 16 to 8), leaves.map { it.x to it.y })
        assertEquals(listOf(.5f, 1f), leaves.map { it.opacity })
        assertEquals(listOf(true, true), leaves.map { it.visible })
        assertEquals("OpenRaster authored blend", listOf(ProBlend.NORMAL, ProBlend.NORMAL), leaves.map { it.blend })
        assertEquals("OpenRaster authored lock", listOf(false, false), leaves.map { it.locked })
        assertEquals(listOf(true, false), leaves.map { it.selected })
        assertEquals(2, leaves.map { it.source }.toSet().size)
        assertEquals(leaves.map { it.source }.toSet(), archive.images.keys)
        fun verifyPixels(png: ProOraPng, size: ProPixelSize, expected: (Int, Int) -> Int) {
            val data = png.copyBytes()
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
            try {
                assertEquals(size.width, bitmap.width)
                assertEquals(size.height, bitmap.height)
                for (y in 0 until size.height) {
                    checkActive()
                    for (x in 0 until size.width) {
                        assertEquals("OpenRaster pixel ($x,$y)", expected(x, y), bitmap.getPixel(x, y))
                    }
                }
            } finally { bitmap.recycle() }
        }
        verifyPixels(archive.images.getValue(leaves[0].source), planeSize) { _, _ -> Color.RED }
        verifyPixels(archive.images.getValue(leaves[1].source), planeSize) { _, _ -> Color.BLUE }
        verifyPixels(archive.merged, canvas) { x, y ->
            when {
                y !in 8 until 24 -> Color.TRANSPARENT
                x < 16 -> Color.argb(128, 255, 0, 0)
                else -> Color.BLUE
            }
        }
        assertTrue(archive.metadata.isEmpty())
        assertTrue(leaves.all { it.metadata.isEmpty() })
        assertEquals(setOf(ORA_LOSS_REPORT), archive.opaqueFiles.keys)
        val rasterized = "Rendered artboard pixels replace the original source and editable layer pose in OpenRaster."
        val expectedReport = listOf("$COPYRIGHT_RECORD\t$ORA_OMIT", "$RED_ID\t$RED\t$rasterized",
            "$BLUE_ID\t$BLUE\t$rasterized").joinToString("\n", postfix = "\n")
        assertArrayEquals(expectedReport.toByteArray(Charsets.UTF_8),
            archive.opaqueFiles.getValue(ORA_LOSS_REPORT).copyBytes())
    }

    private fun assertUnavailable(uri: Uri) {
        try {
            resolver.openInputStream(uri)?.use { fail("The removed source PSD is still readable.") }
        } catch (_: FileNotFoundException) {
            // The real provider confirms the original archive is no longer available.
        }
    }

    private data class RawResource(val id: Int, val name: ByteArray, val payload: ByteArray)
    private data class RawLayer(
        val id: Int, val nativeId: String?, val name: String, val bounds: List<Int>, val opacity: Int,
        val lengths: Map<Int, Int>, val planes: Map<Int, ByteArray>
    )
    private data class RawPsd(
        val resources: List<RawResource>, val layers: List<RawLayer>, val composite: Map<Int, ByteArray>
    )

    private fun selection(id: Int) = RawResource(1069, byteArrayOf(), data { writeShort(1); writeInt(id) })

    private fun assertResources(expected: List<RawResource>, actual: List<RawResource>) {
        assertEquals(expected.map { it.id }, actual.map { it.id })
        for ((left, right) in expected.zip(actual)) {
            assertArrayEquals("Resource name " + left.id, left.name, right.name)
            assertArrayEquals("Resource payload " + left.id, left.payload, right.payload)
        }
    }

    /** Independently encode literal PSD sections, including odd/even Pascal names and payload padding. */
    private fun external(entries: List<RawResource>): ByteArray {
        val records = data {
            writeShort(-2)
            for (index in 0..1) {
                writeInt(8); writeInt(index * 16); writeInt(24); writeInt(index * 16 + 16)
                writeShort(4)
                for (id in listOf(0, 1, 2, -1)) { writeShort(id); writeInt(258) }
                writeBytes("8BIMnorm")
                writeByte(255); writeByte(0); writeByte(8); writeByte(0)
                val extra = data {
                    writeInt(0); writeInt(0)
                    val name = (if (index == 0) RED else BLUE).toByteArray(Charsets.US_ASCII)
                    writeByte(name.size); write(name)
                    repeat((4 - (name.size + 1) % 4) % 4) { writeByte(0) }
                    tag("lyid", data { writeInt(97 + index) })
                    tag("GZid", (if (index == 0) RED_ID else BLUE_ID).toByteArray(Charsets.US_ASCII))
                }
                writeInt(extra.size); write(extra)
            }
            for (index in 0..1) for (channel in listOf(0, 1, 2, -1)) {
                writeShort(0)
                write(ByteArray(256) { (if (channel == -1 || channel == (if (index == 0) 0 else 2)) 255 else 0).toByte() })
            }
        }.let { if (it.size % 2 == 0) it else it + byteArrayOf(0) }
        val resourceBytes = data {
            for (resource in entries + selection(97)) {
                writeBytes("8BIM"); writeShort(resource.id)
                writeByte(resource.name.size); write(resource.name)
                if ((resource.name.size + 1) % 2 != 0) writeByte(0)
                writeInt(resource.payload.size); write(resource.payload)
                if (resource.payload.size % 2 != 0) writeByte(0)
            }
        }
        return data {
            writeBytes("8BPS"); writeShort(1); write(ByteArray(6)); writeShort(4)
            writeInt(32); writeInt(32); writeShort(8); writeShort(3)
            writeInt(0); writeInt(resourceBytes.size); write(resourceBytes)
            writeInt(records.size + 8); writeInt(records.size); write(records); writeInt(0)
            writeShort(0)
            for (channel in listOf(0, 1, 2, -1)) repeat(1024) { index ->
                val x = index % 32
                val y = index / 32
                val inside = y in 8..23
                val value = when {
                    !inside -> 0
                    channel == -1 -> 255
                    channel == 0 && x < 16 -> 255
                    channel == 2 && x >= 16 -> 255
                    else -> 0
                }
                writeByte(value)
            }
        }
    }

    private fun DataOutputStream.tag(name: String, payload: ByteArray) {
        writeBytes("8BIM"); writeBytes(name); writeInt(payload.size); write(payload)
        if (payload.size % 2 != 0) writeByte(0)
    }

    private fun data(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use(write) }.toByteArray()

    /** Read resource framing and actual writer channels without the product's PSD reader. */
    private fun inspect(bytes: ByteArray): RawPsd {
        val input = ByteBuffer.wrap(bytes)
        fun take(count: Int): ByteArray {
            check(count in 0..input.remaining())
            return ByteArray(count).also { input.get(it) }
        }
        fun skip(count: Int) { take(count) }
        fun code(): String = take(4).toString(Charsets.US_ASCII)
        fun u8(): Int = input.get().toInt() and 255
        check(code() == "8BPS" && input.short.toInt() == 1)
        check(take(6).all { it == 0.toByte() })
        val compositeChannels = input.short.toInt()
        check(compositeChannels in 3..4)
        check(input.int == 32 && input.int == 32)
        check(input.short.toInt() == 8 && input.short.toInt() == 3)
        skip(input.int)
        val resourceEnd = input.int.let { input.position() + it }
        val resources = mutableListOf<RawResource>()
        while (input.position() < resourceEnd) {
            check(code() == "8BIM")
            val id = input.short.toInt() and 65535
            val nameSize = u8()
            val name = take(nameSize)
            if ((nameSize + 1) % 2 != 0) check(u8() == 0)
            val payload = take(input.int)
            if (payload.size % 2 != 0) check(u8() == 0)
            resources += RawResource(id, name, payload)
        }
        check(input.position() == resourceEnd)
        val outerEnd = input.int.let { input.position() + it }
        val infoEnd = input.int.let { input.position() + it }
        check(kotlin.math.abs(input.short.toInt()) == 2)
        val headers = List(2) {
            val bounds = List(4) { input.int }
            check(input.short.toInt() == 4)
            val lengths = linkedMapOf<Int, Int>()
            repeat(4) { check(lengths.put(input.short.toInt(), input.int) == null) }
            check(code() == "8BIM" && code() == "norm")
            val opacity = u8()
            check(u8() == 0 && u8() == 8 && u8() == 0)
            val extraEnd = input.int.let { input.position() + it }
            check(input.int == 0)
            skip(input.int)
            val nameSize = u8()
            val name = take(nameSize).toString(Charsets.US_ASCII)
            skip((4 - (nameSize + 1) % 4) % 4)
            var id = 0
            var nativeId: String? = null
            while (input.position() < extraEnd) {
                check(code() == "8BIM")
                val key = code()
                val payload = take(input.int)
                when (key) {
                    "lyid" -> { check(payload.size == 4); id = ByteBuffer.wrap(payload).int }
                    "GZid" -> nativeId = payload.toString(Charsets.US_ASCII)
                }
                if (payload.size % 2 != 0) skip(1)
            }
            check(input.position() == extraEnd && id > 0)
            RawLayer(id, nativeId, name, bounds, opacity, lengths, emptyMap())
        }
        val layers = headers.map { header ->
            val planes = linkedMapOf<Int, ByteArray>()
            for ((channel, length) in header.lengths) {
                check(length == 258 && input.short.toInt() == 0)
                planes[channel] = take(256)
            }
            header.copy(planes = planes)
        }
        check(input.position() <= infoEnd)
        check(take(infoEnd - input.position()).all { it == 0.toByte() })
        check(input.int == 0)
        check(input.position() == outerEnd && input.short.toInt() == 0)
        val composite = (if (compositeChannels == 4) listOf(0, 1, 2, -1) else listOf(0, 1, 2))
            .associateWith { take(1024) }
        check(!input.hasRemaining())
        return RawPsd(resources, layers, composite)
    }

    private fun assertRaster(raw: RawPsd, redOpacity: Int, matte: Boolean) {
        assertEquals(listOf(RED, BLUE), raw.layers.map { it.name })
        for ((index, layer) in raw.layers.withIndex()) {
            assertEquals(listOf(8, index * 16, 24, index * 16 + 16), layer.bounds)
            assertEquals(if (index == 0) RED_ID else BLUE_ID, layer.nativeId)
            assertEquals(if (index == 0) redOpacity else 255, layer.opacity)
            assertEquals(setOf(0, 1, 2, -1), layer.planes.keys)
            for (channel in listOf(0, 1, 2, -1)) {
                val expected = if (channel == -1 || channel == (if (index == 0) 0 else 2)) 255 else 0
                assertTrue("Independent layer channel " + channel,
                    layer.planes.getValue(channel).all { (it.toInt() and 255) == expected })
            }
        }
        assertEquals(setOf(0, 1, 2, -1), raw.composite.keys)
        for ((channel, plane) in raw.composite) for (index in 0 until 1024) {
            val x = index % 32
            val y = index / 32
            val expected = when {
                channel == -1 -> if (y !in 8..23) 0 else if (x < 16) redOpacity else 255
                y !in 8..23 -> if (matte) 255 else 0
                x >= 16 -> if (channel == 2) 255 else 0
                channel == 0 -> 255
                matte -> 255 - redOpacity
                else -> 0
            }
            assertEquals("Merged channel " + channel + " pixel " + index, expected, plane[index].toInt() and 255)
        }
    }

    private fun solidPng(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun priorPhoto(number: Int, name: String, uri: Uri, x: Float): ProLayer =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x, scale = .375f,
            layerId = "7b000000-0000-4000-8000-" + number.toString().padStart(12, '0')),
            planeSize, placementId = "7b000000-0000-4000-8001-" + number.toString().padStart(12, '0'))

    private fun await(label: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(15_000) { condition() }
        } catch (failure: Throwable) {
            throw AssertionError(label + "; last action=" + lastAction + "; " + stateDescription(), failure)
        }
    }

    private fun awaitWorkspace(rendered: () -> Boolean = { true }) {
        await("mounted Pro editor and enabled Options") {
            if (!rendered()) return@await false
            val canvasReady = rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
            val emptyReady = rule.onAllNodesWithText("Open a photo or create a canvas from Options.", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
            (canvasReady || emptyReady) &&
                rule.onAllNodes(hasText("Options", substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Options", substring = false).assertIsDisplayed().assertIsEnabled()
    }

    private fun waitText(label: String, substring: Boolean = false) =
        await("visible text: " + label) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }

    private fun option(label: String) {
        awaitWorkspace()
        tapText("Options")
        await("enabled option: " + label) {
            rule.onAllNodes(hasText(label, substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        tapText(label, scroll = true)
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        lastAction = "tap " + label
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }


    private fun history(label: String) {
        lastAction = label
        rule.onNodeWithContentDescription(label, substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun media(owned: MutableList<Uri>, name: String, mime: String, bytes: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "pd" + System.nanoTime().toString().takeLast(8) + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun removeOwnedFolder(id: String) {
        check(UUID.fromString(id).toString() == id)
        val vault = File(context.filesDir, "ora-sources-v1").canonicalFile
        val folder = File(vault, id).canonicalFile
        check(folder.parentFile == vault && folder.name == id)
        folder.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && file.name.endsWith(".png") &&
                NativeWorkFiles.validSha(file.name.removeSuffix(".png"))) check(file.delete())
        }
        check(!folder.exists() || folder.delete())
    }

    private inner class FixturePicker(
        var input: Uri?, var output: Uri, private val onCreate: () -> Unit
    ) : ActivityResultRegistryOwner {
        var imports = 0
        var destinations = 0
        var openRasterDestinations = 0
        var openRasterDestination: ((Intent, (Uri, () -> Unit) -> Unit) -> Unit)? = null
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val intent = contract.createIntent(context, input)
                val chosen = when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                        assertTrue(ProPsdCodec.MIME in requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)))
                        imports++
                        this@FixturePicker.input
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val openRaster = openRasterDestination
                        if (openRaster != null) {
                            openRaster(intent) { destination, admit ->
                                val result = Intent().setData(destination)
                                admit()
                                dispatchResult(requestCode, Activity.RESULT_OK, result)
                                openRasterDestinations++
                            }
                            return
                        } else {
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                            assertEquals(ProPsdCodec.MIME, intent.type)
                            onCreate()
                            destinations++
                            output
                        }
                    }
                    else -> error("Unexpected provider route " + contract)
                }
                dispatchResult(requestCode, if (chosen == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                    chosen?.let { Intent().setData(it) })
            }
        }
    }

    companion object {
        private const val RED = "Red copyright tile"
        private const val BLUE = "Blue copyright tile"
        private const val RED_ID = "7a000000-0000-4000-8000-000000000001"
        private const val BLUE_ID = "7a000000-0000-4000-8000-000000000002"
        private const val COPYRIGHT_RECORD = "PSD resource 0x040A"
        private const val ORA_FILENAME = "GZEditorPro_Pro.ora"
        private const val ORA_LOSS_REPORT = "metadata/gz-loss-report.txt"
        private const val ORA_OMIT = "The PSD copyright flag and its resource name remain in the native project and are not included in OpenRaster."
        private const val IMPORT_RETAIN = "The copyright flag and its original resource name are retained with the native project and included in new PSD exports."
        private const val EXPORT_RETAIN = "PSD includes the retained copyright flag and its original resource name."
        private const val SOURCE_ONLY = "The original bytes remain only in the source PSD. Saving this project or exporting a new PSD does not include this resource."
    }
}

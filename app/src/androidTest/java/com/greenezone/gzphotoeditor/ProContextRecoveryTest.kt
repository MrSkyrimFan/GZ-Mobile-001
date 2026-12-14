package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.ProSection
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.ProViewport
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ProContextRecoveryTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val target: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val receipt get() = File(target.filesDir, "pro-context-receipt.json")
    private val result get() = File(target.filesDir, "pro-context-result.json")
    private val proofRoot get() = File(target.filesDir, "pro-context-proof")
    private var lastPhase = "fixture setup"

    @Test
    fun verifyProContext() {
        when (val phase = InstrumentationRegistry.getArguments().getString("proContextPhase")) {
            null, "ordinary" -> verifyOrdinaryContext()
            "seed" -> seed()
            "reopen" -> reopen()
            else -> error("Unknown proContextPhase: " + phase)
        }
    }

    @Test
    fun invalidTargetsFallBackWithoutChangingNamedWork() {
        val owned = mutableListOf<Uri>()
        var named: NamedProjectRef? = null
        try {
            val document = fixture(owned)
            assertTrue(ProStore.save(target, FALLBACK_NAME, document))
            val saved = requireNotNull(ProStore.loadNamed(target, FALLBACK_NAME))
            named = saved.project
            assertEquals(FALLBACK_NAME, saved.project.name)
            val originalNamed = namedBytes(target, FALLBACK_NAME)
            val originals = owned.associateWith(::bytes)
            val state = initial(document, saved.project)
            val base = requireNotNull(state.pro)
            val reset = requireNotNull(base.reset)
            val seededHistory = ProHistory(
                undo = listOf(ProHistoryEntry(withMask(document, false), reset, 0, base.saveTarget)),
                redo = listOf(ProHistoryEntry(withMask(document, true, enabled = false), reset, 2, base.saveTarget)))
            val pro = base.copy(history = seededHistory)
            val view = NativeProContextViewport(2f, .4f, .6f, ProCanvasSetup.from(document))
            val leaf = NativeProViewContext(pro.saveTarget.workId, pro.contentRevision, pro.sourceRevision,
                NativeProViewTarget.Leaf(id(2)), NativeProContextTool.MASK, view)
            assertEquals("A real stable leaf retains its own context", leaf,
                leaf.normalizedFor(document, pro.saveTarget.workId, pro.contentRevision, pro.sourceRevision))
            val neutral = NativeProViewContext.neutral(pro.saveTarget.workId, pro.contentRevision, pro.sourceRevision)
            assertFalse(leaf.selectionUnavailable)
            assertFalse(neutral.selectionUnavailable)
            assertEquals(neutral, neutral.normalizedFor(document, pro.saveTarget.workId,
                pro.contentRevision, pro.sourceRevision))
            val unavailable = neutral.copy(selectionUnavailable = true)
            val missingLeaf = leaf.copy(target = NativeProViewTarget.Leaf(id(99)))
            val missingGroup = leaf.copy(target = NativeProViewTarget.Group(id(99)))
            val explicitNone = leaf.copy(target = NativeProViewTarget.None, tool = NativeProContextTool.LAYERS)
            for (invalid in listOf(missingLeaf, missingGroup, explicitNone)) {
                val normalized = invalid.normalizedFor(document, pro.saveTarget.workId,
                    pro.contentRevision, pro.sourceRevision)
                assertEquals(unavailable, normalized)
                assertTrue(normalized.selectionUnavailable)
                assertEquals(normalized, normalized.normalizedFor(document, pro.saveTarget.workId,
                    pro.contentRevision, pro.sourceRevision))
            }
            assertNull("Absent legacy context remains distinguishable", pro.settledContext)
            val initialSession = ProWorkspaceSession(
                documentEstablished = true, selectedLayer = 1, section = ProSection.MASK,
                viewport = ProViewport(2f, .4f, .6f), viewportAspect = document.canvasAspectRatio,
                history = seededHistory, resetDocument = pro.reset, entryDocument = pro.entry,
                saveTarget = pro.saveTarget, nextWorkId = pro.nextWorkId, baselines = pro.baselines,
                ownerId = pro.ownerId, contentRevision = pro.contentRevision, sourceRevision = pro.sourceRevision,
                settledContext = missingGroup, settledContextDocument = document)
            val cases = listOf(
                "missing Group" to initialSession,
                "valid None" to initialSession.copy(settledContext = neutral),
                "legacy absent" to initialSession.copy(settledContext = null, settledContextDocument = null))
            for ((kind, input) in cases) {
                val legacy = input.settledContext == null
                val unavailableCase = kind == "missing Group"
                val expectedSelection = if (legacy) 1 else 0
                val expectedTool = if (legacy) ProSection.MASK else ProSection.LAYERS
                val expectedViewport = if (legacy) ProViewport(2f, .4f, .6f) else ProViewport()
                val liveDocument = mutableStateOf(document)
                val session = mutableStateOf(input)
                var documentCalls = 0
                // Each ordinary typed-session case is freshly mounted, separate from the process phases.
                ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
                    activity.onActivity { host ->
                        host.setContent {
                            CompositionLocalProvider(LocalActivityResultRegistryOwner provides host,
                                LocalContext provides target) {
                                MaterialTheme(colorScheme = darkColorScheme()) {
                                    ProWorkspaceScreenContent(
                                        document = liveDocument.value,
                                        onDocument = { liveDocument.value = it; documentCalls++ },
                                        onBack = {}, onSwitch = {},
                                        session = session.value, onSession = { session.value = it })
                                }
                            }
                        }
                    }
                    waitCanvas()
                    await(kind + ": settled target, tool, viewport and paired document") {
                        val current = session.value
                        val context = current.settledContext
                        current.selectedLayer == expectedSelection && current.section == expectedTool &&
                            current.viewport == expectedViewport && current.settledContextDocument === document &&
                            context != null &&
                            context.tool == (if (legacy) NativeProContextTool.MASK else NativeProContextTool.LAYERS)
                    }
                    val current = compose.runOnIdle { session.value }
                    val currentContext = requireNotNull(current.settledContext)
                    assertEquals(kind + ": stable target preserves the None/legacy distinction",
                        if (legacy) NativeProViewTarget.Leaf(requireNotNull(document.layers[1].layerId))
                        else NativeProViewTarget.None, currentContext.target)
                    assertFalse(kind + ": settled live state excludes the first-install cue",
                        currentContext.selectionUnavailable)
                    if (!legacy) assertNoTarget(document)
                    assertSame(kind + ": context snapshot owns the actual mounted document",
                        document, current.settledContextDocument)
                    assertEquals(currentContext, currentContext.normalizedFor(document, pro.saveTarget.workId,
                        pro.contentRevision, pro.sourceRevision))
                    assertEquals(input.copy(selectedLayer = expectedSelection, section = expectedTool,
                        viewport = expectedViewport, settledContext = currentContext, settledContextDocument = document), current)
                    assertEquals(document, compose.runOnIdle { liveDocument.value })
                    assertEquals(0, compose.runOnIdle { documentCalls })
                    assertEquals(expectedViewport, viewport())
                    if (unavailableCase) {
                        waitText(UNAVAILABLE_NOTICE)
                        compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertIsDisplayed()
                    } else {
                        assertFalse(kind + ": no unavailable-selection flag", currentContext.selectionUnavailable)
                        compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertDoesNotExist()
                    }
                    compose.onNodeWithTag("pro-group-mask-panel").assertDoesNotExist()
                    compose.onNodeWithTag("pro-group-mask-invert").assertDoesNotExist()
                    assertEquals(saved, ProStore.loadNamed(target, FALLBACK_NAME))
                    assertArrayEquals(originalNamed, namedBytes(target, FALLBACK_NAME))
                    originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
                    if (!legacy) {
                        val noneSession = input.copy(selectedLayer = 0, section = ProSection.LAYERS,
                            viewport = ProViewport(), settledContext = neutral, settledContextDocument = document)
                        assertEquals(kind + ": complete neutral state before navigation", noneSession, current)
                        for ((tool, section) in listOf("Mask" to ProSection.MASK,
                            "Effects" to ProSection.PIXEL, "Layers" to ProSection.LAYERS)) {
                            compose.openProTool(tool)
                            val expected = noneSession.copy(section = section)
                            await(kind + ": " + tool + " keeps None, complete history and document clocks") {
                                session.value == expected && liveDocument.value == document &&
                                    session.value.settledContextDocument === document && documentCalls == 0
                            }
                            assertEquals(expected, compose.runOnIdle { session.value })
                            assertEquals(document, compose.runOnIdle { liveDocument.value })
                            assertEquals(0, compose.runOnIdle { documentCalls })
                            assertEquals(ProViewport(), viewport())
                            if (section == ProSection.LAYERS) {
                                assertNoTarget(document)
                            } else {
                                compose.onNodeWithText("Choose or add a layer in Layers.", substring = false)
                                    .assertIsDisplayed()
                                compose.onNodeWithTag("pro-group-mask-panel").assertDoesNotExist()
                                compose.onNodeWithTag("pro-group-mask-invert").assertDoesNotExist()
                                compose.onNodeWithTag("pro-ordered-effects-open").assertDoesNotExist()
                                compose.onNodeWithTag("pro-effect-actions-open").assertDoesNotExist()
                            }
                            if (!unavailableCase) {
                                compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertDoesNotExist()
                            }
                            assertEquals(saved, ProStore.loadNamed(target, FALLBACK_NAME))
                            assertArrayEquals(originalNamed, namedBytes(target, FALLBACK_NAME))
                            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
                        }
                        val earlier = seededHistory.undo.single()
                        val currentEntry = ProHistoryEntry(document, reset, 0, base.saveTarget)
                        val undoSession = noneSession.copy(
                            history = ProHistory(undo = emptyList(), redo = seededHistory.redo + currentEntry),
                            resetDocument = earlier.resetDocument, saveTarget = earlier.saveTarget,
                            contentRevision = pro.contentRevision + 1,
                            settledContext = neutral.copy(contentRevision = pro.contentRevision + 1),
                            settledContextDocument = earlier.document)
                        val redoSession = noneSession.copy(contentRevision = pro.contentRevision + 2,
                            settledContext = neutral.copy(contentRevision = pro.contentRevision + 2))
                        val transitions = listOf(Triple("Undo", earlier.document, undoSession),
                            Triple("Redo", document, redoSession))
                        for ((index, transition) in transitions.withIndex()) {
                            val (command, expectedDocument, expectedSession) = transition
                            history(command)
                            await(kind + ": " + command + " retains None and exact history with current clocks") {
                                liveDocument.value == expectedDocument && session.value == expectedSession &&
                                    session.value.settledContextDocument === expectedDocument &&
                                    documentCalls == index + 1
                            }
                            assertEquals(expectedDocument, compose.runOnIdle { liveDocument.value })
                            assertEquals(expectedSession, compose.runOnIdle { session.value })
                            assertEquals(index + 1, compose.runOnIdle { documentCalls })
                            assertNoTarget(expectedDocument)
                            assertEquals(ProViewport(), viewport())
                            if (!unavailableCase) {
                                compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertDoesNotExist()
                            }
                            assertEquals(saved, ProStore.loadNamed(target, FALLBACK_NAME))
                            assertArrayEquals(originalNamed, namedBytes(target, FALLBACK_NAME))
                            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
                        }
                    }
                }
            }
        } finally {
            named?.let { ProStore.deleteNamed(target, it) }
            owned.forEach { target.contentResolver.delete(it, null, null) }
        }
    }

    private fun verifyOrdinaryContext() {
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "pc-").toFile()
        val storage = storage(folder)
        val owned = mutableListOf<Uri>()
        try {
            val document = fixture(owned)
            val originals = owned.associateWith(::bytes)
            assertTrue(ProStore.save(storage, PROJECT_NAME, document))
            val named = requireNotNull(ProStore.loadNamed(storage, PROJECT_NAME))
            val originalNamed = namedBytes(storage, PROJECT_NAME)
            val state = initial(document, named.project)
            val pro = requireNotNull(state.pro)
            val reset = requireNotNull(pro.reset)
            val earlier = withMask(document, false)
            val later = document.copy(layerTree = requireNotNull(document.layerTree).groupOpacity(id(5), .5f))
            val history = ProHistory(
                undo = listOf(ProHistoryEntry(earlier, reset, 0, pro.saveTarget)),
                redo = listOf(ProHistoryEntry(later, earlier, 2, pro.saveTarget)))
            val context = NativeProViewContext(pro.saveTarget.workId, pro.contentRevision, pro.sourceRevision,
                NativeProViewTarget.Group(id(5)), NativeProContextTool.MASK,
                NativeProContextViewport(2f, .4f, .6f, ProCanvasSetup.from(document)))
            val expected = state.copy(pro = pro.copy(history = history, settledContext = context))
            val codec = NativeWorkCodec(NativeWorkFiles(storage))
            val prepared = codec.encode(expected)
            assertEquals("The canonical native codec retains the complete context and history",
                expected, prepared.state)
            assertEquals(prepared.state, NativeWorkCodec(NativeWorkFiles(storage)).decode(prepared.manifest))
            assertFalse(prepared.proSelectionUnavailable)
            assertSame(prepared.state, prepared.stateForInstall())
            val legacy = expected.copy(pro = requireNotNull(expected.pro).copy(settledContext = null))
            val legacyWire = NativeWorkCodec(NativeWorkFiles(storage)).encode(legacy)
            val legacyRead = NativeWorkCodec(NativeWorkFiles(storage)).decode(legacyWire.manifest)
            assertEquals(legacy, legacyWire.state)
            assertEquals(legacyWire.state, legacyRead)
            assertFalse(legacyWire.proSelectionUnavailable)
            assertSame(legacyWire.state, legacyWire.stateForInstall())
            assertNull(legacyRead.pro?.settledContext)
            assertEquals(context, context.normalizedFor(document, pro.saveTarget.workId,
                pro.contentRevision, pro.sourceRevision))
            verifyParentContextInstall(storage, expected)
            assertEquals(named, ProStore.loadNamed(storage, PROJECT_NAME))
            assertArrayEquals(originalNamed, namedBytes(storage, PROJECT_NAME))
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            owned.forEach { target.contentResolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    private fun verifyParentContextInstall(storage: Context, authored: NativeWorkState) {
        val store = NativeWorkStore(storage)
        assertEmptyLane(store)
        val pro = requireNotNull(authored.pro).copy(selectedLayer = 0)
        val desiredContext = requireNotNull(pro.settledContext)
        assertEquals(NativeProViewTarget.Group(id(5)), desiredContext.target)
        assertEquals(NativeProContextTool.MASK, desiredContext.tool)
        val desiredViewport = requireNotNull(desiredContext.viewport)
        assertTrue(desiredViewport.zoom > 1f)
        val neutral = NativeProViewContext.neutral(
            pro.saveTarget.workId, pro.contentRevision, pro.sourceRevision)
        val active = authored.copy(pro = pro.copy(settledContext = neutral))
        val parked = authored.copy(id = "pc-draft-" + UUID.randomUUID(), pro = pro)
        assertNotEquals(active.id, parked.id)
        assertEquals(active.pro, requireNotNull(parked.pro).copy(settledContext = neutral))
        val catalog = runBlocking {
            val before = ok(store.recover())
            val first = ok(store.prepare(active))
            try {
                val second = ok(store.prepare(parked))
                try {
                    ok(store.acknowledge(before.revision, first, displaced = second,
                        route = NativeWorkMode.PRO))
                } finally { store.release(second) }
            } finally { store.release(first) }
        }
        val activeRef = requireNotNull(catalog.active).ref
        val parkedRef = catalog.drafts.single().ref
        assertEquals(active.id, activeRef.id)
        assertEquals(parked.id, parkedRef.id)
        val decodedActive = runBlocking { ok(store.load(activeRef)) }
        val decodedParked = runBlocking { ok(store.load(parkedRef)) }
        assertEquals(active, decodedActive.state)
        assertEquals(parked, decodedParked.state)
        val currentDocument = requireNotNull(decodedActive.state.pro).document
        val incomingDocument = requireNotNull(decodedParked.state.pro).document
        assertEquals("The two durable roots carry the same editable recipe", currentDocument, incomingDocument)
        assertNotSame("Each store load decodes a separate document instance", currentDocument, incomingDocument)

        withParent(storage) {
            val beforeOpen = awaitWork(store, "parent restored an explicit unselected neutral context",
                expected = active) { it.state == active }
            assertEquals(active.id, beforeOpen.ref.id)
            assertEquals(ProViewport(), viewport())
            assertNoTarget(currentDocument)
            compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertDoesNotExist()

            // The real shelf callback loads the other root, then reaches PhotoEditorScreen's
            // installer. Its structural state retains the equal current document reference.
            option("Open project…")
            waitText("Saved Pro projects")
            textButton("Pro working draft", scroll = true)
            val restored = awaitWork(store, "parent installed the equal decoded draft with its Group Mask view",
                expected = parked) { it.state == parked }
            waitCanvas()
            waitText(GROUP_NAME + " · Group mask")
            maskControl("Inverted").assertIsEnabled()
            assertViewport(desiredViewport, viewport())
            compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertDoesNotExist()
            assertEquals(parked.id, restored.ref.id)
            assertTrue("Opening the draft acknowledges a new native generation",
                restored.ref.revision > parkedRef.revision)
            val after = runBlocking { ok(store.recover()) }
            assertEquals(restored.ref, requireNotNull(after.active).ref)
            assertEquals(NativeWorkMode.PRO, after.route)
            assertTrue(after.retiredOwnerIds.isEmpty())
            val outgoing = after.drafts.single().ref
            assertEquals(active.id, outgoing.id)
            assertTrue(outgoing.revision > beforeOpen.ref.revision)
            assertEquals("Opening another view preserves the outgoing complete native work",
                active, runBlocking { ok(store.load(outgoing)) }.state)
            assertEquals("The incoming complete document, history, owner and clocks remain exact",
                parked, runBlocking { ok(store.load(requireNotNull(after.active).ref)) }.state)
        }

        // Author one historical optional-view failure while preserving the codec's valid root,
        // document/history records, owner clocks and source references. No catalog is hand-edited.
        val files = NativeWorkFiles(storage)
        val codec = NativeWorkCodec(files)
        val source = codec.encode(active.copy(pro = pro))
        val body = codec.open(source.manifest)
        body.getJSONObject("pro").getJSONObject("settledContext")
            .getJSONObject("target").put("id", id(99))
        val malformedBytes = body.toString().toByteArray(Charsets.UTF_8)
        val malformedRef = NativeManifestRef(NativeWorkFiles.digest(malformedBytes))
        files.put(files.manifest(malformedRef.sha), malformedBytes, NativeWorkFiles.MAX_INDEX_BYTES)
        val rejected = NativeWorkCodec(files).decode(malformedRef)
        val firstInstall = active.copy(pro = requireNotNull(active.pro).copy(
            settledContext = neutral.copy(selectionUnavailable = true)))
        assertEquals("Only the unavailable optional view is normalized", firstInstall, rejected)
        val canonical = codec.encode(rejected)
        assertTrue(canonical.proSelectionUnavailable)
        assertEquals(active, canonical.state)
        assertEquals(canonical.state, NativeWorkCodec(files).decode(canonical.manifest))
        assertEquals(firstInstall, canonical.stateForInstall())
        assertFalse(requireNotNull(canonical.state.pro?.settledContext).selectionUnavailable)
        assertTrue(requireNotNull(canonical.stateForInstall().pro?.settledContext).selectionUnavailable)

        // This fixture wrapper publishes the historical source as decoded, through normal
        // owner/reachability verification. The actual shelf must load and prepare it again.
        val historical = NativeWorkPrepared(malformedRef, rejected)
        val staleCatalog = runBlocking {
            val before = ok(store.recover())
            val mounted = ok(store.prepare(parked))
            try {
                ok(store.acknowledge(before.revision, mounted, displaced = historical,
                    route = NativeWorkMode.PRO))
            } finally { store.release(mounted) }
        }
        assertEquals(parked.id, requireNotNull(staleCatalog.active).ref.id)
        assertEquals(active.id, staleCatalog.drafts.single().ref.id)
        assertEquals(firstInstall, runBlocking { ok(store.load(staleCatalog.drafts.single().ref)) }.state)

        withParent(storage) {
            awaitWork(store, "valid Group root mounted before the stale draft", expected = parked) {
                it.state == parked
            }
            waitText(GROUP_NAME + " · Group mask")
            maskControl("Inverted").assertIsEnabled()
            assertViewport(desiredViewport, viewport())
            compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertDoesNotExist()
            option("Open project…")
            waitText("Saved Pro projects")
            textButton("Pro working draft", scroll = true)
            waitText(UNAVAILABLE_NOTICE)
            compose.onAllNodesWithText(UNAVAILABLE_NOTICE, substring = false).assertCountEquals(1)
            compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertIsDisplayed()
            val installed = awaitWork(store, "stale view installed once and acknowledged canonically",
                expected = active) { it.state == active }
            assertEquals(active.id, installed.ref.id)
            assertEquals(ProViewport(), viewport())
            assertNoTarget(currentDocument)
            val after = runBlocking { ok(store.recover()) }
            assertEquals(installed.ref, requireNotNull(after.active).ref)
            assertTrue(after.retiredOwnerIds.isEmpty())
            val outgoing = after.drafts.single().ref
            assertEquals(parked.id, outgoing.id)
            assertEquals(parked, runBlocking { ok(store.load(outgoing)) }.state)
        }

        // A new parent composition recovers the canonical checkpoint; no second warning is due.
        withParent(storage) {
            awaitWork(store, "canonical unselected context reopened quietly", expected = active) {
                it.state == active
            }
            assertEquals(ProViewport(), viewport())
            assertNoTarget(currentDocument)
            compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertDoesNotExist()
            val after = runBlocking { ok(store.recover()) }
            assertEquals(parked.id, after.drafts.single().ref.id)
            assertEquals(parked, runBlocking { ok(store.load(after.drafts.single().ref)) }.state)
        }
        // The caller owns this isolated files directory; every parent closes before its cleanup.
    }

    private fun withParent(storage: Context, verify: () -> Unit) {
        val restoreStage = AtomicReference("not mounted")
        ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
            activity.onActivity { host ->
                host.setContent {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides host,
                        LocalContext provides storage) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(recoverStandaloneRegular = true,
                                onNativeRestoreStage = { restoreStage.set(it) })
                        }
                    }
                }
            }
            await("actual parent reports Editor marked ready") {
                val stage = restoreStage.get()
                if (stage != "not mounted") lastPhase = "parent restoration: " + stage
                stage == "Editor marked ready"
            }
            waitText("Photo Pro ▾")
            waitCanvas()
            verify()
        }
    }

    private fun assertNoTarget(document: ProDocument) {
        compose.onNodeWithTag("pro-layer-list").assertExists()
        document.layers.indices.forEach { index ->
            compose.onNodeWithTag("pro-layer-" + index).assertIsNotSelected()
        }
        compose.onNodeWithTag("pro-group-" + id(5)).assertIsNotSelected()
        compose.onNodeWithTag("pro-group-mask-panel").assertDoesNotExist()
        compose.onNodeWithTag("pro-group-mask-invert").assertDoesNotExist()
    }

    private fun seed() {
        val store = NativeWorkStore(target)
        val owned = mutableListOf<Uri>()
        var root: NativeWorkState? = null
        var retained = false
        try {
            assertEmptyLane(store)
            assertFalse("A previous context receipt must be resolved first", receipt.exists())
            assertFalse("A previous context snapshot must be resolved first", proofRoot.exists())
            check(!result.exists() || result.delete())
            val document = fixture(owned)
            val state = initial(document)
            root = state
            publish(store, state)
            val seedPid = Process.myPid()
            ActivityScenario.launch(MainActivity::class.java).use {
                waitText("Photo Pro ▾")
                waitCanvas()
                awaitWork(store, "seed document mounted") { it.state.id == state.id && it.state.pro?.document == document }
                selectGroupMask()
                invert("Inverted")
                val normal = withMask(document, false)
                val first = awaitWork(store, "first physical Invert acknowledged") {
                    it.state.pro?.document == normal && it.state.pro?.history?.undo?.size == 1
                }
                compose.onNodeWithTag("pro-group-mask-enabled").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val disabled = withMask(normal, false, enabled = false)
                awaitWork(store, "physical Disable supplies a distinct old Redo branch") {
                    it.state.pro?.document == disabled && it.state.pro?.history?.undo?.size == 2
                }
                history("Undo")
                val undone = awaitWork(store, "seed Undo retains both history branches") {
                    val pro = it.state.pro
                    pro?.document == normal && pro.history.undo.size == 1 && pro.history.redo.size == 1
                }
                assertEquals(first.state.pro?.history?.undo, undone.state.pro?.history?.undo)
                assertEquals(disabled, requireNotNull(undone.state.pro).history.redo.single().document)
                selectGroupMask()
                val selected = awaitWork(store, "settled Group Mask context before named Save") {
                    val pro = it.state.pro
                    val context = pro?.settledContext
                    pro != null && context != null && context.target == NativeProViewTarget.Group(id(5)) &&
                        context.tool == NativeProContextTool.MASK && context.workId == pro.saveTarget.workId &&
                        context.contentRevision == pro.contentRevision && context.sourceRevision == pro.sourceRevision
                }
                val beforeSaveContext = requireNotNull(selected.state.pro?.settledContext)
                val beforeSaveViewport = viewport()
                option("Save project")
                waitText("Save Pro project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(PROJECT_NAME)
                textButton("Save")
                val saved = awaitWork(store, "named Save acknowledged before context-only changes") {
                    it.state.pro?.document == normal && it.state.pro?.saveTarget?.savedRef?.name == PROJECT_NAME &&
                        it.state.pro?.settledContext == beforeSaveContext
                }
                val before = requireNotNull(saved.state.pro)
                val beforeSave = requireNotNull(selected.state.pro)
                assertEquals(selected.ref.id, saved.ref.id)
                assertEquals(beforeSave.ownerId, before.ownerId)
                assertEquals(beforeSave.contentRevision, before.contentRevision)
                assertEquals(beforeSave.sourceRevision, before.sourceRevision)
                assertEquals(beforeSave.saveTarget.workId, before.saveTarget.workId)
                assertEquals(1, before.history.undo.size)
                assertEquals(1, before.history.redo.size)
                val named = requireNotNull(ProStore.loadNamed(target, PROJECT_NAME))
                assertEquals(PROJECT_NAME, named.project.name)
                assertEquals(before.saveTarget.savedRef, named.project)
                val expectedSavedTarget = beforeSave.saveTarget.copy(name = named.project.name, savedRef = named.project)
                assertEquals(expectedSavedTarget, before.saveTarget)
                assertTrue("Seed history belongs to this same work and native owner",
                    (beforeSave.history.undo + beforeSave.history.redo).all {
                        it.saveTarget.workId == beforeSave.saveTarget.workId &&
                            it.saveTarget.nativeOwnerId == beforeSave.saveTarget.nativeOwnerId
                    })
                val expectedSavedHistory = ProHistory(
                    undo = beforeSave.history.undo.map { it.copy(saveTarget = expectedSavedTarget) },
                    redo = beforeSave.history.redo.map { it.copy(saveTarget = expectedSavedTarget) })
                assertEquals("Named Save only rebinds the exact history entries to its saved target",
                    expectedSavedHistory, before.history)
                assertEquals("The seeded Group retains its backing leaf before Save", 1, beforeSave.selectedLayer)
                assertEquals(document, beforeSave.entry)
                val expectedSavedPro = beforeSave.copy(saveTarget = expectedSavedTarget,
                    history = expectedSavedHistory,
                    baselines = mapOf(beforeSave.saveTarget.workId to ProWorkBaseline(document, normal)))
                assertEquals("Named Save preserves every other native document, context and history field",
                    expectedSavedPro, before)
                assertEquals(normal, named.content.document)
                val originalNamed = namedBytes(target, PROJECT_NAME)
                waitText(GROUP_NAME + " · Group mask")
                maskControl("Normal").assertIsEnabled()
                assertEquals(beforeSaveViewport, viewport())
                // Save acknowledgement must preserve the Group target; no reselection masks a loss here.
                val canvas = compose.onNodeWithTag("pro-canvas")
                canvas.performTouchInput {
                    val r = minOf(width, height) * .13f
                    val shift = Offset(minOf(width, height) * .08f, minOf(width, height) * .06f)
                    down(0, center - Offset(r, 0f))
                    down(1, center + Offset(r, 0f))
                    updatePointerTo(0, center - Offset(2f * r, 0f))
                    updatePointerTo(1, center + Offset(2f * r, 0f))
                    move()
                    updatePointerTo(0, center - Offset(2f * r, 0f) + shift)
                    updatePointerTo(1, center + Offset(2f * r, 0f) + shift)
                    move()
                    up(0)
                    up(1)
                }
                await("physical nondefault zoom and pan") {
                    val view = viewport()
                    view.zoom > 1.1f && abs(view.x - .5f) > .005f && abs(view.y - .5f) > .005f
                }
                val view = viewport()
                val expectedContext = NativeProViewContext(before.saveTarget.workId,
                    before.contentRevision, before.sourceRevision, NativeProViewTarget.Group(id(5)),
                    NativeProContextTool.MASK,
                    NativeProContextViewport(view.zoom, view.x, view.y, ProCanvasSetup.from(normal)))
                val final = awaitWork(store, "final settled Group Mask view acknowledged") {
                    it.state.id == saved.state.id && it.ref.revision > saved.ref.revision &&
                        it.state.pro?.settledContext == expectedContext
                }
                assertEquals("Context changes do not edit native content, ownership, clocks or full history",
                    saved.state.copy(pro = before.copy(settledContext = expectedContext)), final.state)
                assertEquals(saved.ref.id, final.ref.id)
                assertEquals(named, ProStore.loadNamed(target, PROJECT_NAME))
                assertArrayEquals(originalNamed, namedBytes(target, PROJECT_NAME))
                assertOriginals(normal, owned)
                maskControl("Normal").assertIsEnabled()
                val proofStorage = storage(proofRoot)
                val snapshot = NativeWorkCodec(NativeWorkFiles(proofStorage)).encode(final.state)
                assertEquals(final.state, NativeWorkCodec(NativeWorkFiles(proofStorage)).decode(snapshot.manifest))
                val record = JSONObject().put("seedPid", seedPid)
                    .put("rootId", final.ref.id).put("rootRevision", final.ref.revision)
                    .put("manifestSha", snapshot.manifest.sha)
                    .put("namedName", PROJECT_NAME).put("namedId", named.project.id)
                    .put("namedVersion", named.project.version)
                    .put("namedBytes", Base64.getEncoder().encodeToString(originalNamed))
                    .put("sources", JSONArray(owned.map { uri ->
                        val bytes = bytes(uri)
                        JSONObject().put("uri", uri.toString()).put("sha", digest(bytes)).put("bytes", bytes.size)
                    }))
                writeJson(receipt, record)
                Log.i(TAG, "seed proof=" + JSONObject().put("seedPid", seedPid)
                    .put("rootId", final.ref.id).put("rootRevision", final.ref.revision).toString())
            }
            retained = true
        } finally {
            if (!retained) {
                root?.let { retire(store, it) }
                ProStore.loadNamed(target, PROJECT_NAME)?.project?.let { ProStore.deleteNamed(target, it) }
                owned.forEach { target.contentResolver.delete(it, null, null) }
                receipt.delete()
                proofRoot.deleteRecursively()
            }
        }
    }

    private fun reopen() {
        assertTrue("The external driver must run seed before reopen", receipt.isFile)
        val record = JSONObject(receipt.readText(Charsets.UTF_8))
        val seedPid = record.getInt("seedPid")
        val reopenPid = Process.myPid()
        assertNotEquals("A fresh instrumentation process is required", seedPid, reopenPid)
        val expected = NativeWorkCodec(NativeWorkFiles(storage(proofRoot)))
            .decode(NativeManifestRef(record.getString("manifestSha")))
        val before = requireNotNull(expected.pro)
        val context = requireNotNull(before.settledContext)
        assertEquals(NativeProViewTarget.Group(id(5)), context.target)
        assertEquals(NativeProContextTool.MASK, context.tool)
        assertNotNull(context.viewport)
        assertEquals(1, before.history.undo.size)
        assertEquals(1, before.history.redo.size)
        val seedRedoGroup = before.history.redo.single().document.layerTree?.node(id(5)) as ProLayerNode.Group
        assertFalse(requireNotNull(seedRedoGroup.mask).enabled)
        assertFalse(requireNotNull(seedRedoGroup.mask).inverted)
        val store = NativeWorkStore(target)
        val rows = record.getJSONArray("sources")
        val originals = List(rows.length()) { Uri.parse(rows.getJSONObject(it).getString("uri")) }
        var named: NamedProjectRef? = null
        try {
            val recovered = requireNotNull(read(store))
            assertEquals(record.getString("rootId"), recovered.ref.id)
            assertTrue("Recovery cannot precede the acknowledged generation",
                recovered.ref.revision >= record.getLong("rootRevision"))
            assertEquals("The full acknowledged native state survives the process boundary", expected, recovered.state)
            val saved = requireNotNull(ProStore.loadNamed(target, record.getString("namedName")))
            named = saved.project
            assertEquals(record.getString("namedId"), saved.project.id)
            assertEquals(record.getString("namedVersion"), saved.project.version)
            assertEquals(before.document, saved.content.document)
            assertCustody(record, before.document)

            ActivityScenario.launch(MainActivity::class.java).use {
                waitText("Photo Pro ▾")
                waitCanvas()
                val restored = awaitWork(store, "exact native context mounted in the fresh process") {
                    it.state == expected
                }
                // Deliberately no Layers, Group selection, tool switch, Fit or named Open here.
                waitText(GROUP_NAME + " · Group mask")
                maskControl("Normal").assertIsDisplayed().assertIsEnabled()
                assertViewport(requireNotNull(context.viewport), viewport())
                val changed = withMask(before.document, true)
                val expectedHistory = ProHistory(
                    before.history.undo + ProHistoryEntry(before.document, before.reset,
                        before.selectedLayer, before.saveTarget), emptyList())
                val expectedAfter = before.copy(document = changed, contentRevision = before.contentRevision + 1,
                    history = expectedHistory, settledContext = context.copy(contentRevision = before.contentRevision + 1))
                val expectedEdited = expected.copy(pro = expectedAfter)
                invert("Normal")
                val edited = awaitWork(store, "first unreselected Invert and its settled context acknowledge once",
                    expectedEdited) { it.state == expectedEdited }
                val after = requireNotNull(edited.state.pro)
                val editedGroup = changed.layerTree?.node(id(5)) as ProLayerNode.Group
                assertTrue(requireNotNull(editedGroup.mask).enabled)
                assertTrue(requireNotNull(editedGroup.mask).inverted)
                assertEquals(expectedHistory, after.history)
                assertEquals(expectedAfter, after)
                assertEquals(expected.copy(pro = after), edited.state)
                assertEquals(before.document.layers, after.document.layers)
                assertEquals("Unrelated root sibling is unchanged",
                    before.document.layerTree?.roots?.last(), after.document.layerTree?.roots?.last())
                maskControl("Inverted").assertIsEnabled()
                assertViewport(requireNotNull(context.viewport), viewport())
                assertCustody(record, before.document)

                history("Undo")
                val undone = awaitWork(store, "one Undo restores the complete prior document and history") {
                    val pro = it.state.pro
                    val settled = pro?.settledContext
                    pro?.document == before.document && pro.contentRevision == after.contentRevision + 1 &&
                        settled != null && settled.workId == pro.saveTarget.workId &&
                        settled.contentRevision == pro.contentRevision && settled.sourceRevision == pro.sourceRevision &&
                        settled == settled.normalizedFor(pro.document, pro.saveTarget.workId,
                            pro.contentRevision, pro.sourceRevision)
                }
                val previous = requireNotNull(undone.state.pro)
                val undoHistory = ProHistory(before.history.undo, listOf(
                    ProHistoryEntry(after.document, after.reset, after.selectedLayer, after.saveTarget)))
                assertEquals(undoHistory, previous.history)
                assertEquals("Undo restores the prior native content; its current context is captured separately",
                    before.copy(contentRevision = after.contentRevision + 1, history = undoHistory, settledContext = null),
                    previous.copy(settledContext = null))
                assertNotEquals("Undo must not resurrect the seed's discarded Redo branch",
                    before.history.redo, previous.history.redo)
                val undoContext = requireNotNull(previous.settledContext)
                when (val selected = undoContext.target) {
                    is NativeProViewTarget.Leaf -> assertEquals(
                        before.document.layers[previous.selectedLayer].layerId, selected.id)
                    is NativeProViewTarget.Group -> assertTrue(before.document.layerTree?.node(selected.id) is ProLayerNode.Group)
                    NativeProViewTarget.None -> assertEquals(NativeProContextTool.LAYERS, undoContext.tool)
                }
                undoContext.viewport?.let { assertViewport(it, viewport()) }
                    ?: assertEquals(ProViewport(), viewport())
                assertCustody(record, before.document)
                exportAndCheck()
                assertCustody(record, before.document)
                val proof = JSONObject().put("seedPid", seedPid).put("reopenPid", reopenPid)
                    .put("rootId", expected.id).put("restoredRevision", restored.ref.revision)
                    .put("finalRevision", undone.ref.revision).put("targetId", id(5))
                    .put("firstEditWithoutReselection", true).put("undoRestored", true)
                    .put("pngVerified", true).put("originalsVerified", true)
                writeJson(result, proof)
                Log.i(TAG, "reopen proof=" + proof.toString())
            }
        } finally {
            retire(store, expected)
            named?.let { ProStore.deleteNamed(target, it) }
            originals.forEach { target.contentResolver.delete(it, null, null) }
            receipt.delete()
            proofRoot.deleteRecursively()
        }
    }

    private fun initial(document: ProDocument, named: NamedProjectRef? = null): NativeWorkState {
        val owner = "pc-owner-" + UUID.randomUUID()
        val reset = requireNotNull(ProImageGeometry.reset(document))
        val target = ProSaveTarget(workId = 7, name = named?.name, savedRef = named, nativeOwnerId = owner + "/7")
        return NativeWorkState("pc-root-" + UUID.randomUUID(), NativeWorkMode.PRO, null,
            NativeProState(owner, document, true, 8L, 2L, 1, target, 8L, document, reset,
                mapOf(7L to ProWorkBaseline(document, document.takeIf { named != null })), ProHistory()), null)
    }

    private fun fixture(owned: MutableList<Uri>): ProDocument {
        val size = ProPixelSize(64, 64)
        fun photo(number: Int, name: String, left: Int, top: Int, right: Int, bottom: Int, color: Int): ProLayer {
            val uri = media { stream ->
                val pixels = IntArray(64 * 64) { index ->
                    if (index % 64 in left until right && index / 64 in top until bottom) color else Color.TRANSPARENT
                }
                val bitmap = Bitmap.createBitmap(pixels, 64, 64, Bitmap.Config.ARGB_8888)
                try { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) }
                finally { bitmap.recycle() }
            }.also { owned += it }
            val bytes = bytes(uri)
            return ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = name, layerId = id(number),
                    originalIdentity = ProMaskSourceRef(digest(bytes), bytes.size.toLong(), size)), size,
                placementId = id(number + 10))
        }
        val layers = listOf(
            photo(1, "Context red", 8, 8, 40, 56, Color.RED),
            photo(2, "Context green", 12, 40, 24, 52, Color.GREEN),
            photo(3, "Context clip", 24, 8, 56, 56, Color.BLUE),
            photo(4, "Context peer", 50, 46, 60, 60, Color.MAGENTA))
        val mask = ProGroupMask(id(6), id(5), size, inverted = true,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(
                listOf(ProMaskPoint(32.5f / 64f, 32.5f / 64f)), .075f, 0))))
        val group = ProLayerNode.Group(id(5), GROUP_NAME,
            listOf(ProLayerNode.Layer(id(1)), ProLayerNode.Layer(id(2))),
            opacity = .75f, mask = mask, compositing = ProGroupCompositing.ISOLATED)
        val tree = ProLayerTree(listOf(group, ProLayerNode.Layer(id(3), clippingBase = group.id),
            ProLayerNode.Layer(id(4))))
        val document = ProDocument(layers, background = ProBackground.TRANSPARENT, canvasSize = size, layerTree = tree)
        return document.copy(sourceCanvasSetup = ProCanvasSetup.from(document)).also { assertTrue(ProMath.valid(it)) }
    }

    private fun withMask(document: ProDocument, inverted: Boolean, enabled: Boolean? = null): ProDocument {
        val tree = requireNotNull(document.layerTree)
        val group = tree.node(id(5)) as ProLayerNode.Group
        val mask = requireNotNull(group.mask)
        return document.copy(layerTree = ProLayerTree(tree.roots.map {
            if (it.id == group.id) group.copy(mask = mask.copy(inverted = inverted, enabled = enabled ?: mask.enabled)) else it
        }))
    }

    private fun selectGroupMask() {
        compose.openProTool("Layers")
        compose.onNodeWithTag("pro-group-" + id(5)).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        compose.onNodeWithTag("pro-group-" + id(5)).assertIsSelected()
        compose.openProTool("Mask")
        waitText(GROUP_NAME + " · Group mask")
    }

    private fun maskControl(state: String): SemanticsNodeInteraction {
        val ready = hasTestTag("pro-group-mask-invert") and isEnabled() and
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)
        await("enabled Group mask Invert in state " + state) {
            compose.onAllNodes(ready).fetchSemanticsNodes().size == 1
        }
        return compose.onNodeWithTag("pro-group-mask-invert").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state))
    }

    private fun invert(state: String) {
        maskControl(state).performTouchInput { click(center) }
        lastPhase = "physical Invert from " + state
    }

    private fun viewport(): ProViewport =
        compose.onNodeWithTag("pro-canvas").fetchSemanticsNode().config[ProViewportSemanticsKey]

    private fun assertViewport(expected: NativeProContextViewport, actual: ProViewport) {
        assertEquals(expected.zoom, actual.zoom, .0001f)
        assertEquals(expected.x, actual.x, .0001f)
        assertEquals(expected.y, actual.y, .0001f)
    }

    private fun exportAndCheck() {
        val destination = media { it.write(byteArrayOf(31, 47, 59, 71)) }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                    intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(destination))
                } else null
        }
        instrumentation.addMonitor(monitor)
        try {
            option("Export image…")
            textButton("JPEG · JPG  ▾")
            textButton("PNG · Lossless")
            textButton("Save PNG")
            waitText("Exported 64 × 64. Original media unchanged.")
            assertEquals(1, monitor.hits)
            assertNull(PendingExportJournal(target.filesDir).read(ExportWorkspace.PRO))
            val png = bytes(destination)
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                assertEquals(0xbfff0000.toInt(), decoded.getPixel(16, 24))
                assertEquals(0xbf00ff00.toInt(), decoded.getPixel(16, 46))
                assertEquals(0xbf0000ff.toInt(), decoded.getPixel(29, 24))
                assertEquals(Color.TRANSPARENT, decoded.getPixel(32, 32))
                assertEquals(Color.TRANSPARENT, decoded.getPixel(48, 24))
                assertEquals(Color.MAGENTA, decoded.getPixel(54, 52))
            } finally { decoded.recycle() }
        } finally {
            instrumentation.removeMonitor(monitor)
            target.contentResolver.delete(destination, null, null)
        }
    }

    private fun assertCustody(record: JSONObject, document: ProDocument) {
        val name = record.getString("namedName")
        val named = requireNotNull(ProStore.loadNamed(target, name))
        assertEquals(name, named.project.name)
        assertEquals(record.getString("namedId"), named.project.id)
        assertEquals(record.getString("namedVersion"), named.project.version)
        assertEquals(document, named.content.document)
        assertArrayEquals(Base64.getDecoder().decode(record.getString("namedBytes")), namedBytes(target, name))
        val rows = record.getJSONArray("sources")
        val originals = List(rows.length()) { Uri.parse(rows.getJSONObject(it).getString("uri")) }
        assertOriginals(document, originals)
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val bytes = bytes(Uri.parse(row.getString("uri")))
            assertEquals(row.getLong("bytes"), bytes.size.toLong())
            assertEquals(row.getString("sha"), digest(bytes))
        }
    }

    private fun assertOriginals(document: ProDocument, originals: List<Uri>) {
        assertEquals(4, originals.distinct().size)
        assertEquals(originals.map(Uri::toString), document.layers.map { it.uri })
        document.layers.zip(originals).forEach { (layer, uri) ->
            val expected = requireNotNull(layer.originalIdentity)
            val bytes = bytes(uri)
            assertEquals(expected.bytes, bytes.size.toLong())
            assertEquals(expected.sha256, digest(bytes))
        }
    }

    private fun namedBytes(context: Context, name: String): ByteArray {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        return File(File(context.filesDir, "gz_pro_projects"), key + ".gzpro").readBytes()
    }

    private fun storage(folder: File): Context = object : ContextWrapper(target) {
        override fun getFilesDir() = folder
    }

    private fun media(write: (java.io.OutputStream) -> Unit): Uri {
        val resolver = target.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "pc-" + System.nanoTime() + ".png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun bytes(uri: Uri) = requireNotNull(target.contentResolver.openInputStream(uri)).use { it.readBytes() }
    private fun digest(bytes: ByteArray) = NamedProjectIdentity.version(bytes)

    private fun writeJson(file: File, value: JSONObject) {
        FileOutputStream(file).use { stream ->
            stream.write(value.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
    }

    private fun assertEmptyLane(store: NativeWorkStore) = runBlocking {
        val catalog = ok(store.recover())
        assertNull("A separate recovery lane is required", catalog.active)
        assertTrue("Other drafts cannot be displaced by this fixture", catalog.drafts.isEmpty())
        assertNull(catalog.route)
    }

    private fun publish(store: NativeWorkStore, state: NativeWorkState) = runBlocking {
        val catalog = ok(store.recover())
        val prepared = ok(store.prepare(state))
        try { ok(store.acknowledge(catalog.revision, prepared)) }
        finally { store.release(prepared) }
    }

    private fun read(store: NativeWorkStore): NativeWorkLoaded? = runBlocking {
        val catalog = ok(store.recover())
        val ref = catalog.active?.ref ?: return@runBlocking null
        when (val loaded = store.load(ref)) {
            is NativeWorkResult.Ok -> loaded.value
            is NativeWorkResult.Failed -> {
                check(loaded.reason == NativeWorkFailure.STALE) { "Native context read failed: " + loaded.reason }
                null
            }
        }
    }

    private fun awaitWork(
        store: NativeWorkStore, unmet: String, expected: NativeWorkState? = null,
        condition: (NativeWorkLoaded) -> Boolean
    ): NativeWorkLoaded {
        var observed: NativeWorkLoaded? = null
        try {
            await(unmet + "; exact native owner/context/history") {
                observed = read(store)
                observed?.let(condition) == true
            }
        } catch (failure: AssertionError) {
            throw AssertionError("Last reached: " + lastPhase + "; unmet: " + unmet +
                "; expected=" + expected?.let(::describe) +
                "; lastRef=" + observed?.ref + "; lastNative=" + observed?.state?.let(::describe), failure)
        }
        return requireNotNull(observed)
    }

    private fun describe(state: NativeWorkState): String {
        val pro = state.pro
        fun history(entries: List<ProHistoryEntry>) = entries.takeLast(2).map {
            "selected=" + it.selectedLayer + ",target=" + it.saveTarget +
                ",document=" + digest(ProStore.encode(it.document).toByteArray(Charsets.UTF_8)) +
                ",reset=" + it.resetDocument?.let { reset ->
                    digest(ProStore.encode(reset).toByteArray(Charsets.UTF_8))
                }
        }
        return "root=" + state.id + ",mode=" + state.mode + ",owner=" + pro?.ownerId +
            ",work=" + pro?.saveTarget?.workId + ",content=" + pro?.contentRevision +
            ",source=" + pro?.sourceRevision + ",selected=" + pro?.selectedLayer +
            ",context=" + pro?.settledContext + ",target=" + pro?.saveTarget +
            ",undo=" + pro?.history?.undo?.size + pro?.history?.undo?.let(::history) +
            ",redo=" + pro?.history?.redo?.size + pro?.history?.redo?.let(::history)
    }

    private fun retire(store: NativeWorkStore, expected: NativeWorkState) = runBlocking {
        repeat(3) {
            val catalog = ok(store.recover())
            val ref = catalog.active?.ref ?: return@runBlocking
            val loaded = when (val read = store.load(ref)) {
                is NativeWorkResult.Ok -> read.value
                is NativeWorkResult.Failed -> {
                    check(read.reason == NativeWorkFailure.STALE)
                    return@repeat
                }
            }
            if (loaded.state.id != expected.id || loaded.state.pro?.ownerId != expected.pro?.ownerId) return@runBlocking
            when (val deleted = store.delete(catalog.revision, ref, clearRoute = true)) {
                is NativeWorkResult.Ok -> return@runBlocking
                is NativeWorkResult.Failed -> check(deleted.reason == NativeWorkFailure.STALE)
            }
        }
        error("The fixture owner did not settle for cleanup")
    }

    private fun await(unmet: String, condition: () -> Boolean) {
        try {
            compose.waitUntil(15_000, condition)
            lastPhase = unmet
        } catch (failure: Exception) {
            throw AssertionError("Last reached: " + lastPhase + "; unmet: " + unmet, failure)
        }
    }

    private fun waitText(value: String) = await("visible text: " + value) {
        compose.onAllNodesWithText(value, substring = false).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitCanvas() = await("mounted enabled Pro canvas") {
        compose.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun textButton(value: String, scroll: Boolean = false) {
        await("enabled control: " + value) {
            compose.onAllNodes(hasText(value, substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        val control = compose.onNodeWithText(value, substring = false)
        if (scroll) control.performScrollTo()
        control.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        lastPhase = "clicked " + value
    }

    private fun option(value: String) {
        textButton("Options")
        textButton(value, scroll = true)
    }

    private fun history(value: String) {
        compose.onNodeWithContentDescription(value, substring = false).assertIsEnabled()
            .performTouchInput { click(center) }
        lastPhase = "clicked history " + value
    }

    private fun <T> ok(value: NativeWorkResult<T>): T = when (value) {
        is NativeWorkResult.Ok -> value.value
        is NativeWorkResult.Failed -> error("Native context custody failed: " + value.reason)
    }

    private fun id(number: Int) = "68000000-0000-4000-8000-" + number.toString().padStart(12, '0')

    private companion object {
        const val TAG = "GzProContext"
        const val UNAVAILABLE_NOTICE = "Saved selection is unavailable. Showing Layers."
        const val PROJECT_NAME = "Context group"
        const val FALLBACK_NAME = "Context fallback"
        const val GROUP_NAME = "Context owned group"
    }
}

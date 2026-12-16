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
import com.greenezone.gzphotoeditor.ui.isCheckpointReadyFor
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
            "publish-seed" -> publishSeed()
            "publish-reopen" -> publishReopen()
            "move-x-seed" -> moveXSeed()
            "move-x-reopen" -> moveXReopen()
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
                        current.isCheckpointReadyFor(document) &&
                            current.selectedLayer == expectedSelection && current.section == expectedTool &&
                            current.viewport == expectedViewport && current.settledContextDocument === document &&
                            context != null &&
                            context.tool == (if (legacy) NativeProContextTool.MASK else NativeProContextTool.LAYERS)
                    }
                    val current = compose.runOnIdle { session.value }
                    assertTrue(current.isCheckpointReadyFor(document))
                    assertFalse("Equal recipes cannot authorize a different instance",
                        current.isCheckpointReadyFor(document.copy()))
                    assertFalse(current.copy(ownerId = "changed").isCheckpointReadyFor(document))
                    assertFalse(current.copy(saveTarget = current.saveTarget.copy(
                        nativeOwnerId = "other-native-owner")).isCheckpointReadyFor(document))
                    assertFalse(current.copy(saveTarget = current.saveTarget.copy(
                        workId = current.saveTarget.workId + 1)).isCheckpointReadyFor(document))
                    assertFalse(current.copy(contentRevision = current.contentRevision + 1).isCheckpointReadyFor(document))
                    assertFalse(current.copy(sourceRevision = current.sourceRevision + 1).isCheckpointReadyFor(document))
                    assertTrue(current.copy(settledContext = null, settledContextDocument = null)
                        .isCheckpointReadyFor(document))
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
                        viewport = expectedViewport, settledContext = currentContext, settledContextDocument = document),
                        current.copy(checkpointBinding = null))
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
                        assertEquals(kind + ": complete neutral state before navigation", noneSession,
                            current.copy(checkpointBinding = null))
                        for ((tool, section) in listOf("Mask" to ProSection.MASK,
                            "Effects" to ProSection.PIXEL, "Layers" to ProSection.LAYERS)) {
                            compose.openProTool(tool)
                            val expected = noneSession.copy(section = section)
                            await(kind + ": " + tool + " keeps None, complete history and document clocks") {
                                session.value.isCheckpointReadyFor(document) &&
                                    session.value.copy(checkpointBinding = null) == expected && liveDocument.value === document &&
                                    session.value.settledContextDocument === document && documentCalls == 0
                            }
                            assertEquals(expected, compose.runOnIdle { session.value.copy(checkpointBinding = null) })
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
                                liveDocument.value === expectedDocument && session.value.isCheckpointReadyFor(expectedDocument) &&
                                    session.value.copy(checkpointBinding = null) == expectedSession &&
                                    session.value.settledContextDocument === expectedDocument &&
                                    documentCalls == index + 1
                            }
                            assertEquals(expectedDocument, compose.runOnIdle { liveDocument.value })
                            assertEquals(expectedSession, compose.runOnIdle { session.value.copy(checkpointBinding = null) })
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

        verifyReturningView(storage, parked)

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

    /** Hold the verified Layers write while the actual host returns to Mask with unchanged edit clocks. */
    private fun verifyReturningView(storage: Context, a: NativeWorkState) {
        val store = NativeWorkStore(storage)
        val files = NativeWorkFiles(storage)
        val pro = requireNotNull(a.pro)
        val view = requireNotNull(pro.settledContext)
        val expectedViewport = requireNotNull(view.viewport)
        val b = a.copy(pro = pro.copy(settledContext = view.copy(tool = NativeProContextTool.LAYERS)))
        val armed = AtomicBoolean(false)
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val observed = AtomicReference<NativeWorkState?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val observer: (File) -> Unit = { path ->
            if (armed.compareAndSet(true, false)) {
                try {
                    val row = JSONObject(String(path.readBytes(), Charsets.UTF_8)).getJSONObject("active")
                    observed.set(NativeWorkCodec(files).decode(NativeManifestRef(row.getString("manifest"))))
                    held.countDown()
                    check(release.await(15, TimeUnit.SECONDS)) { "Mask was not restored while Layers was held" }
                } catch (error: Throwable) {
                    failure.set(error)
                    held.countDown()
                }
            }
        }
        withPublicationParent(storage, observer) {
            waitText(GROUP_NAME + " · Group mask")
            maskControl("Inverted").assertIsEnabled()
            assertViewport(expectedViewport, viewport())
            val before = awaitWork(store, "returning-view Mask A acknowledged", a) { it.state == a }
            settlePublicationA(files, a)
            try {
                armed.set(true)
                compose.openProTool("Layers")
                compose.onNodeWithTag("pro-group-" + id(5)).assertIsSelected()
                await("first verified view-only Layers B held") { held.count == 0L }
                failure.get()?.let { throw AssertionError("Could not hold Layers B", it) }
                assertEquals("Only the settled tool may change", b, observed.get())
                // No Store read while its publication mutex is held.
                compose.openProTool("Mask")
                waitText(GROUP_NAME + " · Group mask")
                maskControl("Inverted").assertIsEnabled()
                assertViewport(expectedViewport, viewport())
                compose.waitForIdle()
                assertNull("Release must follow the live return to Mask A", failure.get())
            } finally {
                armed.set(false)
                release.countDown()
            }
            val after = awaitWork(store, "returned Mask A acknowledged after held Layers B", a) {
                it.ref.revision >= before.ref.revision + 2 && it.state == a
            }
            failure.get()?.let { throw AssertionError("Held view publication failed", it) }
            assertEquals(before.ref.revision + 2, after.ref.revision)
            assertEquals(before.ref.id, after.ref.id)
            assertNoPublicationMetadata(files.catalog)
            maskControl("Inverted").assertIsEnabled()
            assertViewport(expectedViewport, viewport())
        }
        withParent(storage) {
            waitText(GROUP_NAME + " · Group mask")
            maskControl("Inverted").assertIsEnabled()
            assertViewport(expectedViewport, viewport())
            assertEquals("Reopening keeps the exact returned Mask A", a, requireNotNull(read(store)).state)
        }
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


    private val moveXReceipt get() = File(target.filesDir, "pro-context-move-x-receipt.json")
    private val moveXResult get() = File(target.filesDir, "pro-context-move-x-result.json")
    private val moveXProof get() = File(target.filesDir, "pro-context-move-x-proof")

    private fun moveXSeed() {
        val store = NativeWorkStore(target)
        assertEmptyLane(store)
        assertFalse("A previous Transform X receipt must be resolved first", moveXReceipt.exists())
        assertFalse("A previous Transform X snapshot must be resolved first", moveXProof.exists())
        assertFalse("A previous Transform X result must be resolved first", moveXResult.exists())
        val projectName = "Context move X"
        assertNull(ProStore.loadNamed(target, projectName))
        val originals = mutableListOf<Uri>()
        var named: NamedProjectRef? = null
        var root: NativeWorkState? = null
        var retained = false
        try {
            val document = moveXDocument(originals)
            assertTrue(ProStore.save(target, projectName, document))
            val saved = requireNotNull(ProStore.loadNamed(target, projectName))
            named = saved.project
            assertEquals(document, saved.content.document)
            val originalNamed = namedBytes(target, projectName)
            val originalSources = JSONArray(originals.map { uri ->
                JSONObject().put("uri", uri.toString())
                    .put("bytes", Base64.getEncoder().encodeToString(bytes(uri)))
            })
            val seeded = initial(document, saved.project)
            val entry = requireNotNull(seeded.pro).copy(selectedLayer = 0)
            val state = seeded.copy(pro = entry)
            root = state
            publish(store, state)

            ActivityScenario.launch(MainActivity::class.java).use {
                waitText("Photo Pro ▾")
                waitCanvas()
                val mounted = awaitWork(store, "both named-baseline images mounted before selecting Transform") {
                    val pro = it.state.pro
                    it.state.id == state.id && pro?.selectedLayer == 0 && pro.document == document &&
                        pro.saveTarget == entry.saveTarget && pro.history == entry.history
                }
                compose.onNodeWithTag("pro-layer-0").performScrollTo().assertIsDisplayed().assertIsSelected()
                compose.onNodeWithTag("pro-layer-1").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .assertIsNotSelected().performTouchInput { click(center) }
                compose.onNodeWithTag("pro-layer-1").assertIsSelected()
                compose.onNodeWithTag("pro-tool-strip").performScrollToKey(ProSection.MOVE.name)
                compose.onNodeWithTag("pro-tool-move").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.onNodeWithTag("pro-tool-move").assertIsSelected()
                textButton("X", scroll = true)
                val selected = awaitWork(store, "settled Transform X belongs to the selected second image") {
                    val pro = it.state.pro
                    it.state.id == state.id && pro != null && hasMoveXContext(pro) &&
                        pro.document == document && pro.contentRevision == entry.contentRevision &&
                        pro.sourceRevision == entry.sourceRevision && pro.ownerId == entry.ownerId &&
                        pro.saveTarget == entry.saveTarget && pro.history == entry.history
                }
                assertTrue(selected.ref.revision > mounted.ref.revision)
                val acknowledged = moveXGesture(store, selected, .49f)
                val accepted = requireNotNull(acknowledged.state.pro)
                assertEquals(1, accepted.history.undo.size)
                assertTrue(accepted.history.redo.isEmpty())

                val proofStorage = storage(moveXProof)
                val codec = NativeWorkCodec(NativeWorkFiles(proofStorage))
                val snapshot = codec.encode(acknowledged.state)
                assertEquals(acknowledged.state, codec.decode(snapshot.manifest))
                val seedProof = moveXIdentity(acknowledged).put("seedPid", Process.myPid())
                    .put("rootRevision", acknowledged.ref.revision)
                val record = JSONObject(seedProof.toString()).put("manifestSha", snapshot.manifest.sha)
                    .put("namedBytes", Base64.getEncoder().encodeToString(originalNamed))
                    .put("sources", originalSources)
                assertMoveXCustody(record, accepted)
                writeJson(moveXReceipt, record)
                Log.i("GzProMoveX", "move-x-seed proof=" + seedProof.toString())
            }
            retained = true
        } finally {
            if (!retained) {
                root?.let { retire(store, it) }
                named?.let { ProStore.deleteNamed(target, it) }
                originals.forEach { target.contentResolver.delete(it, null, null) }
                moveXReceipt.delete()
                moveXProof.deleteRecursively()
            }
        }
    }

    private fun moveXReopen() {
        assertTrue("The external driver must run the Transform X seed first", moveXReceipt.isFile)
        assertFalse("A previous Transform X result must be resolved first", moveXResult.exists())
        val record = JSONObject(moveXReceipt.readText(Charsets.UTF_8))
        val seedPid = record.getInt("seedPid")
        val reopenPid = Process.myPid()
        assertNotEquals("A fresh instrumentation process is required", seedPid, reopenPid)
        val expected = NativeWorkCodec(NativeWorkFiles(storage(moveXProof)))
            .decode(NativeManifestRef(record.getString("manifestSha")))
        val before = requireNotNull(expected.pro)
        val named = requireNotNull(before.saveTarget.savedRef)
        val originals = before.document.layers.map { Uri.parse(it.uri) }
        val store = NativeWorkStore(target)
        try {
            assertTrue(hasMoveXContext(before))
            assertEquals(1, before.history.undo.size)
            assertTrue(before.history.redo.isEmpty())
            val recovered = requireNotNull(read(store))
            assertEquals(record.getString("rootId"), recovered.ref.id)
            assertTrue(recovered.ref.revision >= record.getLong("rootRevision"))
            assertEquals("The acknowledged native state survives the process boundary", expected, recovered.state)
            assertMoveXCustody(record, before)

            ActivityScenario.launch(MainActivity::class.java).use {
                waitText("Photo Pro ▾")
                waitCanvas()
                val restored = awaitWork(store, "exact acknowledged Transform X state in the fresh process", expected) {
                    it.ref.id == record.getString("rootId") &&
                        it.ref.revision >= recovered.ref.revision && it.state == expected
                }
                // The first input on the fresh host acts on the already selected X slider.
                val edited = moveXGesture(store, restored, .28f)
                val after = requireNotNull(edited.state.pro)
                assertEquals(before.document.layers.first(), after.document.layers.first())
                assertMoveXCustody(record, after)

                val undoHistory = ProHistory(before.history.undo, listOf(moveXHistoryEntry(after)))
                val undoRevision = after.contentRevision + 1
                val undoContext = requireNotNull(before.settledContext).copy(contentRevision = undoRevision)
                val expectedUndo = expected.copy(pro = before.copy(contentRevision = undoRevision,
                    history = undoHistory, settledContext = undoContext))
                history("Undo")
                val undone = awaitWork(store, "one real Undo restores the acknowledged X and exact history", expectedUndo) {
                    it.ref.id == restored.ref.id && it.ref.revision > edited.ref.revision && it.state == expectedUndo
                }
                val prior = requireNotNull(undone.state.pro)
                moveXSlider(before.document.layers[1].x)
                assertMoveXCustody(record, prior)

                val proof = moveXIdentity(restored).put("seedPid", seedPid).put("reopenPid", reopenPid)
                    .put("restoredRevision", restored.ref.revision).put("finalRevision", undone.ref.revision)
                    .put("finalContentRevision", prior.contentRevision)
                    .put("restoredMoveX", true).put("firstUnreselectedX", true).put("undo", true)
                    .put("originalCustody", true).put("namedCustody", true).put("peerCustody", true)
                writeJson(moveXResult, proof)
                Log.i("GzProMoveX", "move-x-reopen proof=" + proof.toString())
            }
        } finally {
            retire(store, expected)
            ProStore.deleteNamed(target, named)
            originals.forEach { target.contentResolver.delete(it, null, null) }
            moveXReceipt.delete()
            moveXProof.deleteRecursively()
        }
    }

    private fun moveXDocument(originals: MutableList<Uri>): ProDocument {
        val size = ProPixelSize(64, 64)
        fun image(number: Int, name: String, x: Float, color: Int): ProLayer {
            val uri = media { stream ->
                val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(color)
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                } finally {
                    bitmap.recycle()
                }
            }.also { originals += it }
            val original = bytes(uri)
            return ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = name, x = x, scale = .25f, layerId = id(number),
                    originalIdentity = ProMaskSourceRef(digest(original), original.size.toLong(), size)),
                size, placementId = id(number + 10))
        }
        val layers = listOf(image(1, "Move X peer", .16f, Color.RED), image(2, "Move X target", .76f, Color.GREEN))
        val tree = ProLayerTree(layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) })
        val document = ProDocument(layers, background = ProBackground.TRANSPARENT, canvasSize = size, layerTree = tree)
        return document.copy(sourceCanvasSetup = ProCanvasSetup.from(document)).also { assertTrue(ProMath.valid(it)) }
    }

    private fun hasMoveXContext(pro: NativeProState): Boolean {
        val context = pro.settledContext ?: return false
        return pro.selectedLayer == 1 && pro.document.layers.getOrNull(1)?.layerId == id(2) &&
            context.target == NativeProViewTarget.Leaf(id(2)) && context.tool.name == "MOVE_X" &&
            !context.selectionUnavailable && context.normalizedFor(pro.document, pro.saveTarget.workId,
                pro.contentRevision, pro.sourceRevision) == context
    }

    private fun moveXSlider(expectedX: Float): SemanticsNodeInteraction {
        compose.onNode(hasText("X", substring = false) and isSelected())
            .assertIsDisplayed().assertIsEnabled()
        val slider = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assertIsDisplayed().assertIsEnabled()
        val progress = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f..1f, progress.range)
        assertEquals(expectedX, progress.current, 0f)
        return slider
    }

    private fun moveXGesture(store: NativeWorkStore, before: NativeWorkLoaded, fraction: Float): NativeWorkLoaded {
        val previous = requireNotNull(before.state.pro)
        val context = requireNotNull(previous.settledContext)
        assertTrue(hasMoveXContext(previous))
        val selected = previous.document.layers[1]
        moveXSlider(selected.x).performTouchInput {
            swipe(Offset(width * selected.x, center.y), Offset(width * fraction, center.y))
        }
        val nextHistory = ProHistory(previous.history.undo + moveXHistoryEntry(previous), emptyList())
        val nextRevision = previous.contentRevision + 1
        val committed = awaitWork(store, "one Transform X gesture acknowledged on the same second image") {
            val x = it.state.pro?.document?.layers?.getOrNull(1)?.x ?: return@awaitWork false
            if (x == selected.x || abs(x - fraction) > .05f) return@awaitWork false
            val changed = previous.document.copy(layers = listOf(previous.document.layers[0], selected.copy(x = x)))
            val expected = before.state.copy(pro = previous.copy(document = changed, contentRevision = nextRevision,
                history = nextHistory, settledContext = context.copy(contentRevision = nextRevision)))
            it.ref.id == before.ref.id && it.ref.revision > before.ref.revision && it.state == expected
        }
        moveXSlider(requireNotNull(committed.state.pro).document.layers[1].x)
        return committed
    }

    private fun moveXHistoryEntry(pro: NativeProState) =
        ProHistoryEntry(pro.document, pro.reset, pro.selectedLayer, pro.saveTarget)

    private fun moveXIdentity(work: NativeWorkLoaded): JSONObject {
        val pro = requireNotNull(work.state.pro)
        val target = requireNotNull(pro.settledContext).target as NativeProViewTarget.Leaf
        return JSONObject().put("rootId", work.ref.id).put("ownerId", pro.ownerId)
            .put("targetId", target.id).put("workId", pro.saveTarget.workId)
            .put("contentRevision", pro.contentRevision).put("sourceRevision", pro.sourceRevision)
    }

    private fun assertMoveXCustody(record: JSONObject, pro: NativeProState) {
        val named = requireNotNull(pro.saveTarget.savedRef)
        val saved = requireNotNull(ProStore.loadNamed(target, named.name))
        val baseline = pro.baselines.getValue(pro.saveTarget.workId)
        assertEquals(named, saved.project)
        assertEquals(baseline.entryDocument, saved.content.document)
        assertEquals(baseline.cleanDocument, saved.content.document)
        assertArrayEquals(Base64.getDecoder().decode(record.getString("namedBytes")), namedBytes(target, named.name))
        val sources = record.getJSONArray("sources")
        assertEquals(2, sources.length())
        assertEquals(2, pro.document.layers.map { it.uri }.distinct().size)
        pro.document.layers.forEachIndexed { index, layer ->
            val source = sources.getJSONObject(index)
            assertEquals(source.getString("uri"), layer.uri)
            val original = bytes(Uri.parse(layer.uri))
            assertArrayEquals(Base64.getDecoder().decode(source.getString("bytes")), original)
            val identity = requireNotNull(layer.originalIdentity)
            assertEquals(identity.sha256, digest(original))
            assertEquals(identity.bytes, original.size.toLong())
        }
    }

    // A separate process pair witnesses the first unacknowledged publication. These
    // files are isolated from the qualified ordinary and completed-process paths.
    private val publicationHome get() = File(target.filesDir, "pro-publish-host")
    private val publicationProof get() = File(target.filesDir, "pro-publish-proof")
    private val publicationReceipt get() = File(publicationProof, "held.json")
    private val publicationResult get() = File(target.filesDir, "pro-publish-result.json")

    private data class PublicationArm(
        val a: NativeWorkState, val b: NativeWorkState, val catalogA: ByteArray,
        val record: String
    )

    private fun publishSeed() {
        assertFalse("Resolve the preceding publication fixture before starting another", publicationHome.exists())
        assertFalse("The held-publication proof must be fresh", publicationProof.exists())
        check(!publicationResult.exists() || publicationResult.delete())
        NativeWorkFiles.mkdir(publicationHome)
        NativeWorkFiles.mkdir(publicationProof)
        val isolated = storage(publicationHome)
        val store = NativeWorkStore(isolated)
        assertEmptyLane(store)
        val started = android.os.SystemClock.elapsedRealtime()
        val owned = mutableListOf<Uri>()
        val original = fixture(owned)
        val normal = withMask(original, false)
        assertTrue(ProStore.save(isolated, PROJECT_NAME, normal))
        val named = requireNotNull(ProStore.loadNamed(isolated, PROJECT_NAME))
        assertEquals(PROJECT_NAME, named.project.name)
        val initial = initial(original, named.project)
        val first = requireNotNull(initial.pro)
        val reset = requireNotNull(first.reset)
        val context = NativeProViewContext(first.saveTarget.workId, 11L, first.sourceRevision,
            NativeProViewTarget.Group(id(5)), NativeProContextTool.MASK,
            NativeProContextViewport(2f, .4f, .6f, ProCanvasSetup.from(normal)))
        val a = initial.copy(pro = first.copy(document = normal, contentRevision = 11L,
            baselines = mapOf(first.saveTarget.workId to ProWorkBaseline(original, normal)),
            history = ProHistory(
                undo = listOf(ProHistoryEntry(original, reset, 1, first.saveTarget)),
                redo = listOf(ProHistoryEntry(withMask(normal, false, enabled = false),
                    reset, 1, first.saveTarget))), settledContext = context))
        val before = requireNotNull(a.pro)
        val b = publicationEdit(a)
        assertEquals(1, before.history.undo.size)
        assertEquals(1, before.history.redo.size)
        assertEquals(original, before.entry)
        assertEquals(reset, before.reset)
        assertEquals(normal, named.content.document)
        publish(store, a)
        val files = NativeWorkFiles(isolated)
        val arm = AtomicReference<PublicationArm?>(null)
        val claimed = java.util.concurrent.atomic.AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val held = java.util.concurrent.atomic.AtomicBoolean(false)
        val observer: (File) -> Unit = { candidate ->
            val expected = arm.get()
            if (expected != null) {
                try {
                    assertEquals(files.catalog.canonicalFile, candidate.canonicalFile)
                    val raw = candidate.readBytes()
                    val row = JSONObject(String(raw, Charsets.UTF_8)).getJSONObject("active")
                    // An unrelated root is never evidence for this publication.
                    if (row.getString("id") == expected.a.id) {
                        val actual = NativeWorkCodec(files).decode(NativeManifestRef(row.getString("manifest")))
                        assertEquals("The first same-root publication retains the native owner",
                            expected.a.pro?.ownerId, actual.pro?.ownerId)
                        assertEquals("The first same-root publication retains its work owner",
                            expected.a.pro?.saveTarget?.nativeOwnerId, actual.pro?.saveTarget?.nativeOwnerId)
                        assertTrue("Exactly the first subsequent same-root publication is inspected",
                            claimed.compareAndSet(false, true))
                        assertEquals("FIRST publication must already be complete B, including Group/Mask context; " +
                            "no intermediate candidate may commit. Actual: " + describe(actual), expected.b, actual)
                        val proof = JSONObject(expected.record)
                        val rawPrevious = File(candidate.path + ".save-previous").readBytes()
                        val rawPending = File(candidate.path + ".save-pending").readBytes()
                        assertArrayEquals("The previous catalog is the exact settled A", expected.catalogA, rawPrevious)
                        assertRawPublication(isolated, expected.a, expected.b, expected.catalogA,
                            raw, rawPrevious, rawPending, proof)
                        assertPublicationCustody(isolated, proof, before.document, rawOnly = true)
                        val now = android.os.SystemClock.elapsedRealtime()
                        proof.put("heldElapsedMs", now).put("holdDeadlineElapsedMs", now + 180_000L)
                            .put("rawCandidate", encode64(raw)).put("rawPrevious", encode64(rawPrevious))
                            .put("rawPending", encode64(rawPending))
                            .put("candidateSha", digest(raw)).put("previousSha", digest(rawPrevious))
                            .put("pendingSha", digest(rawPending))
                            .put("heldPublicationVerified", true).put("firstSameRootPublication", true)
                            .put("namedVerified", true).put("originalsVerified", true)
                        writePublicationBytes(File(publicationProof, "catalog-a.json"), expected.catalogA)
                        writePublicationBytes(File(publicationProof, "candidate.json"), raw)
                        writePublicationBytes(File(publicationProof, "previous.json"), rawPrevious)
                        writePublicationBytes(File(publicationProof, "pending.json"), rawPending)
                        val proofBytes = proof.toString().toByteArray(Charsets.UTF_8)
                        assertTrue("The exact fsynced proof stays within the bounded log envelope",
                            proofBytes.size in 1..256 * 1024)
                        writePublicationBytes(publicationReceipt, proofBytes)
                        NativeWorkFiles.syncDirectory(publicationProof)
                        val chunks = encode64(proofBytes).chunked(1600)
                        chunks.forEachIndexed { index, chunk ->
                            Log.i(TAG, "publish-held-chunk=" + index + "/" + chunks.size + ":" + chunk)
                        }
                        // This is the one success-of-observation marker, never a test-pass marker.
                        Log.i(TAG, "publish-held proof=" + JSONObject()
                            .put("schema", 1).put("seedPid", Process.myPid()).put("rootId", expected.a.id)
                            .put("hostComponent", proof.getString("hostComponent"))
                            .put("proofSha", digest(proofBytes)).put("chunks", chunks.size)
                            .put("heldElapsedMs", now).put("holdDeadlineElapsedMs", now + 180_000L))
                        held.set(true)
                        // The Store mutex and pending marker remain held. No Store operation,
                        // Compose wait, named recovery helper or normal return is allowed here.
                        while (android.os.SystemClock.elapsedRealtime() < now + 180_000L) {
                            Thread.sleep(200)
                        }
                        throw AssertionError("The external driver did not stop the live held publication within 180 seconds")
                    }
                } catch (problem: Throwable) {
                    failure.set(problem)
                    Log.e(TAG, "publish-observer-failed: " + problem.message)
                    throw problem
                }
            }
        }
        // Retain the isolated files and media on an aborted/failed seed for diagnosis.
        // Only the successful fresh-process phase owns their eventual cleanup.
        withPublicationParent(isolated, observer) { host ->
            awaitWork(store, "publication A installed exactly in the actual parent", a) { it.state == a }
            waitText(GROUP_NAME + " · Group mask")
            maskControl("Normal").assertIsDisplayed().assertIsEnabled()
            assertViewport(requireNotNull(context.viewport), viewport())
            compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertDoesNotExist()
            val snapshotFiles = NativeWorkFiles(storage(File(publicationProof, "state")))
            val preparedA = NativeWorkCodec(snapshotFiles).encode(a)
            val preparedB = NativeWorkCodec(snapshotFiles).encode(b)
            assertEquals(a, NativeWorkCodec(snapshotFiles).decode(preparedA.manifest))
            assertEquals(b, NativeWorkCodec(snapshotFiles).decode(preparedB.manifest))
            val namedRaw = namedBytes(isolated, PROJECT_NAME)
            val proof = JSONObject().put("schema", 1).put("seedPid", Process.myPid())
                .put("hostComponent", host.componentName.flattenToString())
                .put("seedStartedElapsedMs", started).put("rootId", a.id)
                .put("ownerId", before.ownerId).put("nativeOwnerId", before.saveTarget.nativeOwnerId)
                .put("workId", before.saveTarget.workId).put("sourceRevision", before.sourceRevision)
                .put("contentRevisionA", before.contentRevision).put("contentRevisionB", before.contentRevision + 1)
                .put("targetId", id(5)).put("namedName", PROJECT_NAME)
                .put("namedId", named.project.id).put("namedVersion", named.project.version)
                .put("namedBytes", encode64(namedRaw)).put("namedSha", digest(namedRaw))
                .put("manifestA", preparedA.manifest.sha).put("manifestB", preparedB.manifest.sha)
                .put("manifestBytesA", encode64(snapshotFiles.manifest(preparedA.manifest.sha).readBytes()))
                .put("manifestBytesB", encode64(snapshotFiles.manifest(preparedB.manifest.sha).readBytes()))
                .put("sources", JSONArray(owned.map { uri ->
                    val raw = bytes(uri)
                    JSONObject().put("uri", uri.toString()).put("sha", digest(raw))
                        .put("bytes", raw.size).put("originalBytes", encode64(raw))
                }))
            val codec = NativeWorkCodec(snapshotFiles)
            val recordShas = listOf(preparedA.manifest, preparedB.manifest).flatMap { manifest ->
                val rows = codec.open(manifest).getJSONArray("records")
                List(rows.length()) { rows.getString(it) }
            }.distinct().sorted()
            proof.put("records", JSONArray(recordShas.map { sha ->
                JSONObject().put("sha", sha).put("raw", encode64(snapshotFiles.record(sha).readBytes()))
            }))
            assertPublicationCustody(isolated, proof, before.document)
            compose.waitForIdle()
            val frozen = settlePublicationA(files, a)
            val catalog = JSONObject(String(frozen, Charsets.UTF_8))
            proof.put("catalogRevisionA", catalog.getLong("revision"))
                .put("catalogRevisionB", catalog.getLong("revision") + 1)
                .put("rawCatalogA", encode64(frozen)).put("catalogASha", digest(frozen))
                .put("armElapsedMs", android.os.SystemClock.elapsedRealtime())
            assertTrue("The mounted host is the real ComponentActivity",
                host.javaClass == ComponentActivity::class.java)
            assertEquals(target.packageName + "/androidx.activity.ComponentActivity",
                host.componentName.flattenToString())
            arm.set(PublicationArm(a, b, frozen, proof.toString()))
            invert("Normal")
            // Avoid all Store and UI idling calls after arming. The driver owns termination.
            val deadline = android.os.SystemClock.elapsedRealtime() + 210_000L
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                failure.get()?.let { throw AssertionError("Held-publication observer failed", it) }
                // Wall-clock sleep does not drive recomposition. Tick only until the first
                // publication is claimed; this performs no global idle wait or Store read.
                if (!claimed.get()) compose.mainClock.advanceTimeByFrame()
                Thread.sleep(200)
            }
            throw AssertionError("Seed cannot pass normally; held=" + held.get() +
                ", firstPublicationClaimed=" + claimed.get() + ", last=" + lastPhase)
        }
        throw AssertionError("Held-publication seed returned without external process termination")
    }

    private fun publishReopen() {
        assertTrue("A durable held-publication receipt is required", publicationReceipt.isFile)
        val proof = JSONObject(publicationReceipt.readText(Charsets.UTF_8))
        val seedPid = proof.getInt("seedPid")
        val reopenPid = Process.myPid()
        assertNotEquals("The stopped held process cannot also perform recovery", seedPid, reopenPid)
        val isolated = storage(publicationHome)
        val files = NativeWorkFiles(isolated)
        val snapshot = NativeWorkCodec(NativeWorkFiles(storage(File(publicationProof, "state"))))
        val a = snapshot.decode(NativeManifestRef(proof.getString("manifestA")))
        val b = snapshot.decode(NativeManifestRef(proof.getString("manifestB")))
        assertEquals("B is independently the single expected Invert of A", publicationEdit(a), b)
        val before = requireNotNull(a.pro)
        val context = requireNotNull(before.settledContext)
        assertEquals(NativeProViewTarget.Group(id(5)), context.target)
        assertEquals(NativeProContextTool.MASK, context.tool)
        assertTrue(requireNotNull(context.viewport).zoom > 1f)
        assertEquals(1, before.history.undo.size)
        assertEquals(1, before.history.redo.size)

        // This entire raw check precedes constructing or calling any Store recovery API,
        // any named-project read, or mounting the real parent.
        val rawA = decode64(proof.getString("rawCatalogA"))
        val candidate = files.catalog.readBytes()
        val previous = File(files.catalog.path + ".save-previous").readBytes()
        val pending = File(files.catalog.path + ".save-pending").readBytes()
        assertArrayEquals(decode64(proof.getString("rawCandidate")), candidate)
        assertArrayEquals(decode64(proof.getString("rawPrevious")), previous)
        assertArrayEquals(decode64(proof.getString("rawPending")), pending)
        assertRawPublication(isolated, a, b, rawA, candidate, previous, pending, proof)
        assertPublicationCustody(isolated, proof, before.document, rawOnly = true)
        val rawCheckedAt = android.os.SystemClock.elapsedRealtime()
        val store = NativeWorkStore(isolated)
        val catalog = runBlocking { ok(store.recover()) }
        assertEquals(proof.getLong("catalogRevisionA"), catalog.revision)
        assertEquals(NativeWorkRef(a.id, proof.getLong("catalogRevisionA")),
            requireNotNull(catalog.active).ref)
        assertEquals(NativeWorkMode.PRO, catalog.route)
        assertTrue(catalog.drafts.isEmpty())
        assertTrue(catalog.retiredOwnerIds.isEmpty())
        assertArrayEquals("Ordinary recovery restores byte-identical A", rawA, files.catalog.readBytes())
        assertNoPublicationMetadata(files.catalog)
        val recovered = runBlocking { ok(store.load(requireNotNull(catalog.active).ref)) }
        assertEquals("Recovery retains A's old Redo, complete baselines and exact Group/Mask context", a, recovered.state)
        assertPublicationCustody(isolated, proof, before.document)
        var completed = false
        try {
            withPublicationParent(isolated) { host ->
                val restored = awaitWork(store, "fresh actual parent installs exact rolled-back A", a) { it.state == a }
                waitText(GROUP_NAME + " · Group mask")
                maskControl("Normal").assertIsDisplayed().assertIsEnabled()
                assertViewport(requireNotNull(context.viewport), viewport())
                compose.onNodeWithText(UNAVAILABLE_NOTICE, substring = false).assertDoesNotExist()
                // No Layers, Group, tool, named Open or viewport reselection occurs here.
                invert("Normal")
                val edited = awaitWork(store, "fresh first unreselected Invert publishes exact B", b) { it.state == b }
                val after = requireNotNull(edited.state.pro)
                assertEquals(before.history.undo + ProHistoryEntry(before.document, before.reset,
                    before.selectedLayer, before.saveTarget), after.history.undo)
                assertTrue(after.history.redo.isEmpty())
                assertEquals(before.document.layers, after.document.layers)
                assertEquals(before.document.layerTree?.roots?.last(), after.document.layerTree?.roots?.last())
                maskControl("Inverted").assertIsEnabled()
                assertViewport(requireNotNull(context.viewport), viewport())
                assertPublicationCustody(isolated, proof, before.document)
                history("Undo")
                val undone = awaitWork(store, "one Undo restores A content and the exact replacement Redo") {
                    val current = it.state.pro
                    val view = current?.settledContext
                    current?.document == before.document && current.contentRevision == after.contentRevision + 1 &&
                        view != null && view == view.normalizedFor(current.document, current.saveTarget.workId,
                            current.contentRevision, current.sourceRevision)
                }
                val undo = requireNotNull(undone.state.pro)
                val expectedHistory = ProHistory(before.history.undo, listOf(
                    ProHistoryEntry(after.document, after.reset, after.selectedLayer, after.saveTarget)))
                assertEquals(expectedHistory, undo.history)
                assertEquals(a.copy(pro = before.copy(contentRevision = after.contentRevision + 1,
                    history = expectedHistory, settledContext = null)),
                    undone.state.copy(pro = undo.copy(settledContext = null)))
                assertNotEquals(before.history.redo, undo.history.redo)
                val undoContext = requireNotNull(undo.settledContext)
                when (val selected = undoContext.target) {
                    is NativeProViewTarget.Leaf -> assertEquals(
                        before.document.layers[undo.selectedLayer].layerId, selected.id)
                    is NativeProViewTarget.Group ->
                        assertTrue(before.document.layerTree?.node(selected.id) is ProLayerNode.Group)
                    NativeProViewTarget.None -> assertEquals(NativeProContextTool.LAYERS, undoContext.tool)
                }
                undoContext.viewport?.let { assertViewport(it, viewport()) }
                    ?: assertEquals(ProViewport(), viewport())
                assertPublicationCustody(isolated, proof, before.document)
                exportPublicationAndCheck(isolated)
                assertPublicationCustody(isolated, proof, before.document)
                val result = JSONObject().put("schema", 1).put("mode", "publication")
                    .put("seedPid", seedPid).put("reopenPid", reopenPid).put("rootId", a.id)
                    .put("ownerId", before.ownerId).put("nativeOwnerId", before.saveTarget.nativeOwnerId)
                    .put("workId", before.saveTarget.workId).put("sourceRevision", before.sourceRevision)
                    .put("catalogRevisionA", proof.getLong("catalogRevisionA"))
                    .put("catalogRevisionB", proof.getLong("catalogRevisionB"))
                    .put("restoredRevision", restored.ref.revision).put("finalRevision", undone.ref.revision)
                    .put("targetId", id(5)).put("hostComponent", host.componentName.flattenToString())
                    .put("heldProofSha", digest(publicationReceipt.readBytes()))
                    .put("rawCheckedElapsedMs", rawCheckedAt)
                    .put("heldPublicationVerified", true).put("rawBeforeRecoveryVerified", true)
                    .put("rollbackExactA", true).put("firstEditWithoutReselection", true)
                    .put("undoRestored", true).put("pngVerified", true)
                    .put("namedVerified", true).put("originalsVerified", true)
                writeJson(publicationResult, result)
                NativeWorkFiles.syncDirectory(target.filesDir)
                Log.i(TAG, "publish-reopen proof=" + result)
            }
            completed = true
        } finally {
            if (completed) {
                // Both parent compositions are gone; successful fresh recovery owns cleanup.
                val rows = proof.getJSONArray("sources")
                for (index in 0 until rows.length()) {
                    target.contentResolver.delete(Uri.parse(rows.getJSONObject(index).getString("uri")), null, null)
                }
                publicationHome.deleteRecursively()
                publicationProof.deleteRecursively()
            }
        }
    }

    private fun publicationEdit(a: NativeWorkState): NativeWorkState {
        val pro = requireNotNull(a.pro)
        val view = requireNotNull(pro.settledContext)
        return a.copy(pro = pro.copy(document = withMask(pro.document, true),
            contentRevision = pro.contentRevision + 1,
            history = ProHistory(pro.history.undo + ProHistoryEntry(pro.document, pro.reset,
                pro.selectedLayer, pro.saveTarget), emptyList()),
            settledContext = view.copy(contentRevision = pro.contentRevision + 1)))
    }

    private fun withPublicationParent(
        isolated: Context, observer: ((File) -> Unit)? = null, verify: (ComponentActivity) -> Unit
    ) {
        val stage = AtomicReference("not mounted")
        val mounted = AtomicReference<ComponentActivity?>(null)
        ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
            activity.onActivity { host ->
                mounted.set(host)
                host.setContent {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides host,
                        LocalContext provides isolated) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(recoverStandaloneRegular = true,
                                onNativeRestoreStage = { stage.set(it) },
                                onVerifiedProCheckpoint = observer)
                        }
                    }
                }
            }
            await("publication actual parent reports Editor marked ready") {
                lastPhase = "publication parent restoration: " + stage.get()
                stage.get() == "Editor marked ready"
            }
            waitText("Photo Pro ▾")
            waitCanvas()
            assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, activity.state)
            verify(requireNotNull(mounted.get()))
        }
    }

    private fun settlePublicationA(files: NativeWorkFiles, a: NativeWorkState): ByteArray {
        var stable = ByteArray(0)
        var since = android.os.SystemClock.elapsedRealtime()
        await("exact acknowledged A catalog remains stable for one second before arming") {
            val raw = files.catalog.readBytes()
            val active = JSONObject(String(raw, Charsets.UTF_8)).getJSONObject("active")
            val state = NativeWorkCodec(files).decode(NativeManifestRef(active.getString("manifest")))
            if (!raw.contentEquals(stable) || state != a ||
                File(files.catalog.path + ".save-pending").exists() ||
                File(files.catalog.path + ".save-previous").exists()) {
                stable = raw
                since = android.os.SystemClock.elapsedRealtime()
                false
            } else android.os.SystemClock.elapsedRealtime() - since >= 1_000L
        }
        assertNoPublicationMetadata(files.catalog)
        return stable
    }

    private fun assertRawPublication(
        isolated: Context, a: NativeWorkState, b: NativeWorkState, rawA: ByteArray,
        candidate: ByteArray, previous: ByteArray, pending: ByteArray, proof: JSONObject
    ) {
        val files = NativeWorkFiles(isolated)
        assertArrayEquals(rawA, previous)
        assertFalse(rawA.contentEquals(candidate))
        val old = JSONObject(String(rawA, Charsets.UTF_8))
        val next = JSONObject(String(candidate, Charsets.UTF_8))
        val marker = JSONObject(String(pending, Charsets.UTF_8))
        assertEquals(setOf("version", "previous", "next"), marker.keys().asSequence().toSet())
        assertEquals(1, marker.getInt("version"))
        assertEquals(digest(previous), marker.getString("previous"))
        assertEquals(digest(candidate), marker.getString("next"))
        assertEquals(proof.getLong("catalogRevisionA"), old.getLong("revision"))
        assertEquals(old.getLong("revision") + 1, next.getLong("revision"))
        assertEquals(proof.getLong("catalogRevisionB"), next.getLong("revision"))
        for ((body, expected, manifestKey) in listOf(Triple(old, a, "manifestA"), Triple(next, b, "manifestB"))) {
            assertEquals(setOf("version", "revision", "drafts", "retired", "active", "route"),
                body.keys().asSequence().toSet())
            assertEquals(1, body.getInt("version"))
            assertEquals("PRO", body.getString("route"))
            assertEquals(0, body.getJSONArray("drafts").length())
            assertEquals(0, body.getJSONArray("retired").length())
            val row = body.getJSONObject("active")
            assertEquals(setOf("id", "revision", "mode", "manifest", "owners", "modes"),
                row.keys().asSequence().toSet())
            assertEquals(expected.id, row.getString("id"))
            assertEquals(body.getLong("revision"), row.getLong("revision"))
            assertEquals("PRO", row.getString("mode"))
            assertEquals(listOf("PRO"), jsonStrings(row.getJSONArray("modes")))
            assertEquals(setOf(requireNotNull(expected.pro).ownerId,
                requireNotNull(expected.pro?.saveTarget?.nativeOwnerId)),
                jsonStrings(row.getJSONArray("owners")).toSet())
            assertEquals(proof.getString(manifestKey), row.getString("manifest"))
            val manifest = NativeManifestRef(row.getString("manifest"))
            assertEquals(expected, NativeWorkCodec(files).decode(manifest))
            val expectedBytes = decode64(proof.getString(if (manifestKey == "manifestA")
                "manifestBytesA" else "manifestBytesB"))
            assertEquals(manifest.sha, digest(expectedBytes))
            assertArrayEquals(expectedBytes, files.manifest(manifest.sha).readBytes())
        }
        // No pending/previous auxiliary AtomicFile state may change which bytes are authoritative.
        for (suffix in listOf(".bak", ".new", ".save-pending.bak", ".save-pending.new",
            ".save-previous.bak", ".save-previous.new")) {
            assertFalse("Ambiguous raw publication path: " + suffix, File(files.catalog.path + suffix).exists())
        }
    }

    private fun assertNoPublicationMetadata(catalog: File) {
        for (suffix in listOf(".bak", ".new", ".save-pending", ".save-pending.bak",
            ".save-pending.new", ".save-previous", ".save-previous.bak", ".save-previous.new")) {
            assertFalse("Settled catalog retains transaction metadata: " + suffix, File(catalog.path + suffix).exists())
        }
    }

    private fun assertPublicationCustody(
        isolated: Context, proof: JSONObject, document: ProDocument, rawOnly: Boolean = false
    ) {
        val name = proof.getString("namedName")
        val expectedNamed = decode64(proof.getString("namedBytes"))
        assertEquals(proof.getString("namedSha"), digest(expectedNamed))
        assertArrayEquals(expectedNamed, namedBytes(isolated, name))
        if (!rawOnly) {
            val named = requireNotNull(ProStore.loadNamed(isolated, name))
            assertEquals(name, named.project.name)
            assertEquals(proof.getString("namedId"), named.project.id)
            assertEquals(proof.getString("namedVersion"), named.project.version)
            assertEquals(document, named.content.document)
        }
        val rows = proof.getJSONArray("sources")
        assertEquals(4, rows.length())
        val originals = List(rows.length()) { Uri.parse(rows.getJSONObject(it).getString("uri")) }
        assertOriginals(document, originals)
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val actual = bytes(Uri.parse(row.getString("uri")))
            assertEquals(row.getLong("bytes"), actual.size.toLong())
            assertEquals(row.getString("sha"), digest(actual))
            assertArrayEquals(decode64(row.getString("originalBytes")), actual)
        }
    }

    private fun jsonStrings(array: JSONArray) = List(array.length()) { array.getString(it) }
    private fun encode64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    private fun decode64(text: String): ByteArray = Base64.getDecoder().decode(text)
    private fun writePublicationBytes(file: File, bytes: ByteArray) {
        NativeWorkFiles.mkdir(requireNotNull(file.parentFile))
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
    }

    private fun exportPublicationAndCheck(isolated: Context) {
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
            assertNull(PendingExportJournal(isolated.filesDir).read(ExportWorkspace.PRO))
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

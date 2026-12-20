package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CropAdjustment
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
import com.greenezone.gzphotoeditor.ui.StandaloneRegularCheckpointProbe
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The external runner inserts a force-stop between seed and reopen. */
@RunWith(AndroidJUnit4::class)
class AndroidU1ProcessRecoveryTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val target: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val receipt: File get() = File(target.filesDir, "u1-process-test-receipt.json")

    @Test fun verifyNativeRecovery() {
        when (val phase = InstrumentationRegistry.getArguments().getString("u1ProcessPhase")) {
            null, "ordinary" -> runBlocking { verifyIsolatedStore() }
            "seed" -> runBlocking { seedForProcessLoss() }
            "reopen" -> reopenInSeparateProcess()
            "standalone-seed" -> {
                seedStandaloneRegular()
                runBlocking { AndroidRegularBatchPairProcessRecovery(target).seed() }
            }
            "standalone-reopen" -> {
                reopenStandaloneRegular()
                runBlocking { AndroidRegularBatchPairProcessRecovery(target).reopen() }
            }
            "r12-after-close-seed" -> runBlocking { AndroidRegularBatchAfterCloseProcessRecovery(target).seed() }
            "r12-after-close-reopen" -> runBlocking { AndroidRegularBatchAfterCloseProcessRecovery(target).reopen() }
            "standalone-sticker-seed" -> seedStandaloneSticker()
            "standalone-sticker-reopen" -> reopenStandaloneSticker()
            "standalone-shape-seed" -> seedStandaloneOrdinal(StandaloneOrdinal.SHAPE)
            "standalone-shape-reopen" -> reopenStandaloneOrdinal(StandaloneOrdinal.SHAPE)
            "standalone-text-seed" -> seedStandaloneOrdinal(StandaloneOrdinal.TEXT)
            "standalone-text-reopen" -> reopenStandaloneOrdinal(StandaloneOrdinal.TEXT)
            "standalone-privacy-seed" -> seedStandaloneOrdinal(StandaloneOrdinal.PRIVACY)
            "standalone-privacy-reopen" -> reopenStandaloneOrdinal(StandaloneOrdinal.PRIVACY)
            "standalone-draw-seed" -> seedStandaloneDraw()
            "standalone-draw-reopen" -> reopenStandaloneDraw()
            "standalone-move-seed" -> seedStandaloneStrokeMode(NativeRegularStrokeMode.MOVE)
            "standalone-move-reopen" -> reopenStandaloneStrokeMode(NativeRegularStrokeMode.MOVE)
            "standalone-transform-seed" -> seedStandaloneStrokeMode(NativeRegularStrokeMode.TRANSFORM)
            "standalone-transform-reopen" -> reopenStandaloneStrokeMode(NativeRegularStrokeMode.TRANSFORM)
            "develop-seed" -> seedStandaloneDevelop()
            "develop-reopen-light" -> reopenStandaloneDevelop(StandaloneDevelop.LIGHT, StandaloneDevelop.MIX)
            "develop-reopen-mix" -> reopenStandaloneDevelop(StandaloneDevelop.MIX, StandaloneDevelop.CURVES)
            "develop-reopen-curves" -> reopenStandaloneDevelop(StandaloneDevelop.CURVES, null)
            "regular-held-gesture-seed" -> seedStandaloneHeldGesture()
            "regular-held-gesture-reopen" -> reopenStandaloneHeldGesture()
            "regular-released-contrast-seed" -> seedStandaloneReleasedContrast()
            "regular-released-contrast-reopen" -> reopenStandaloneReleasedContrast()
            "crop-seed" -> seedStandaloneDevelop(StandaloneDevelop.CROP)
            "crop-reopen" -> reopenStandaloneDevelop(StandaloneDevelop.CROP, null)
            "precision-crop-seed" -> seedStandaloneDevelop(StandaloneDevelop.PRECISION_CROP)
            "precision-crop-reopen" -> reopenStandaloneDevelop(StandaloneDevelop.PRECISION_CROP, null)
            "frame-seed" -> seedStandaloneDevelop(StandaloneDevelop.FRAME)
            "frame-reopen" -> reopenStandaloneDevelop(StandaloneDevelop.FRAME, null)
            "pro01-seed" -> seedProComposition()
            "pro01-reopen" -> reopenProComposition()
            "p02-grouped-seed" -> seedGroupedProComposition()
            "p02-grouped-reopen" -> reopenGroupedProComposition()
            "p04-canvas-seed" -> seedCanvasOnly()
            "p04-canvas-reopen" -> reopenCanvasOnly()
            else -> error("Unknown u1ProcessPhase: $phase")
        }
    }


    private val proCompositionReceipt: File get() = File(target.filesDir, "pro01-native-test-receipt.json")

    private fun seedProComposition() {
        val store = NativeWorkStore(target)
        assertFalse(store.hasRecoveryRecord())
        assertFalse(proCompositionReceipt.exists())
        val original = createStandaloneSource()
        val sourceSha = bytesAt(original)
        val name = "Linked Pro composition"
        var keepSource = false
        try {
            val seedPid = Process.myPid()
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(seedPid, Process.myPid()) }
                waitText("Photo ▾")
                importStandalonePhoto(original)
                chooseWorkspace("Photo editing Pro")
                tapText("Bring current work")
                waitText("Photo Pro ▾")
                val initial = awaitActiveWork(store, "Pro Bring must acknowledge the initial photo layer") {
                    it.mode == NativeWorkMode.PRO && it.link != null && it.pro?.document?.layers?.size == 1
                }
                val first = requireNotNull(initial.pro).document.layers.single()

                proTool("Layers")
                compose.onNodeWithText("+ Add layer", substring = false)
                    .performScrollTo().performTouchInput { click() }
                tapText("Shape layer")
                waitText("Shapes · Shape layer 2 · Shape")
                val inserted = awaitActiveWork(store, "The original imported layer and the new shape must be retained") {
                    it.id == initial.id && it.pro?.document?.layers?.lastOrNull()?.kind == ProLayerKind.SHAPE
                }
                val shape = requireNotNull(inserted.pro).document.layers.last()
                compose.onNodeWithTag("pro-canvas").performTouchInput {
                    val distance = minOf(width, height) * .24f
                    swipe(center, center + androidx.compose.ui.geometry.Offset(distance, 0f),
                        durationMillis = 240)
                }
                val moved = awaitActiveWork(store, "The real shape drag must reach the native Pro root") {
                    it.id == initial.id && (it.pro?.document?.layers?.lastOrNull()?.x ?: 0f) > shape.x + .10f
                }
                assertEquals(first, requireNotNull(moved.pro).document.layers.first())
                proTool("Blend")
                compose.onNodeWithText("Blend mode: Normal", substring = false)
                    .performScrollTo().performTouchInput { click() }
                compose.onNodeWithText("Hard light", substring = false)
                    .performScrollTo().performTouchInput { click() }
                compose.onNodeWithTag("pro-layer-opacity").performScrollTo()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.40f)) }
                val edited = awaitActiveWork(store, "The shape layer must retain the actual blend and opacity edits") {
                    val last = it.pro?.document?.layers?.lastOrNull()
                    it.id == initial.id && last?.let { layer -> layer.blend == ProBlend.HARD_LIGHT && layer.opacity == .40f } == true
                }
                val transformed = requireNotNull(edited.pro).document.layers.last()

                chooseWorkspace("Photo editing")
                tapText("Bring current work")
                waitText("Photo ▾")
                val regular = awaitActiveWork(store, "Bring to Regular must retain the editable shape") {
                    it.id == initial.id && it.mode == NativeWorkMode.REGULAR &&
                        it.pro?.document?.layers?.lastOrNull() == transformed && it.link?.derivative != null
                }
                assertEquals(sourceSha, bytesAt(original))
                chooseWorkspace("Photo editing Pro")
                tapText("Bring current work")
                waitText("Photo Pro ▾")
                val work = awaitActiveWork(store, "Return to Pro must retain the exact editable shape") {
                    it.id == regular.id && it.mode == NativeWorkMode.PRO &&
                        it.pro?.document?.layers?.lastOrNull() == transformed
                }
                assertEquals(first, requireNotNull(work.pro).document.layers.first())

                tapText("Options")
                tapText("Save project")
                waitText("Save Pro project")
                compose.onNode(hasSetTextAction()).performTextReplacement(name)
                tapText("Save")
                val active = awaitActiveWork(store, "Named Pro Save must retain the exact linked working root") {
                    it.id == work.id && it.pro?.saveTarget?.savedRef?.name == name
                }
                val saved = requireNotNull(ProStore.loadNamed(target, name))
                assertEquals(active.pro?.saveTarget?.savedRef, saved.project)
                assertEquals(active.pro?.document, saved.content.document)
                assertNotNull(saved.content.linkedWork)
                assertEquals(transformed, saved.content.document.layers.last())
                assertEquals(sourceSha, bytesAt(original))
                FileOutputStream(proCompositionReceipt).use { file ->
                    val expected = JSONObject().put("pid", seedPid).put("uri", original.toString())
                        .put("sha", sourceSha).put("name", name).put("root", fingerprint(active))
                    file.write(expected.toString().toByteArray(Charsets.UTF_8))
                    file.fd.sync()
                }
                Log.i("GzPro01Process", "seed pid=" + seedPid +
                    " actualShape=true actualBlend=true roundTrip=true namedSave=true")
            }
            keepSource = true
        } finally {
            if (!keepSource) target.contentResolver.delete(original, null, null)
        }
    }

    private fun reopenProComposition() {
        val expected = JSONObject(proCompositionReceipt.readText(Charsets.UTF_8))
        val seedPid = expected.getInt("pid")
        val pid = Process.myPid()
        assertNotEquals(seedPid, pid)
        val source = Uri.parse(expected.getString("uri"))
        val name = expected.getString("name")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                waitText("Photo Pro ▾")
                waitContent("Pro editable composition")
                val store = NativeWorkStore(target)
                val restored = awaitActiveWork(store, "Cold Pro must restore the acknowledged native composition") {
                    it.mode == NativeWorkMode.PRO && fingerprint(it) == expected.getString("root")
                }
                val saved = requireNotNull(ProStore.loadNamed(target, name))
                assertEquals(saved.content.document, restored.pro?.document)
                val shape = saved.content.document.layers.last()
                assertEquals(ProLayerKind.SHAPE, shape.kind)
                assertEquals(ProBlend.HARD_LIGHT, shape.blend)
                assertEquals(.40f, shape.opacity, .001f)
                assertEquals(expected.getString("sha"), bytesAt(source))
                tapText("Options")
                tapText("Open project…")
                waitText("Saved Pro projects")
                tapText(name)
                val reopened = awaitActiveWork(store, "The actual named Open must retain geometry and layer properties") {
                    it.id != restored.id && it.mode == NativeWorkMode.PRO &&
                        it.pro?.document == saved.content.document && it.pro?.saveTarget?.savedRef == saved.project
                }
                proTool("Layers")
                compose.selectProLayer(shape.name)
                proTool("Blend")
                waitText("Layer opacity · 40%")
                assertEquals(reopened.pro?.document?.layers?.last(), shape)
                compose.onNodeWithTag("pro-layer-opacity").performScrollTo()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.52f)) }
                val edited = awaitActiveWork(store, "A recovered Pro shape must accept another actual edit") {
                    it.id == reopened.id && it.pro?.document?.layers?.lastOrNull() == shape.copy(opacity = .52f)
                }
                assertEquals(reopened.pro?.document?.layers?.dropLast(1), edited.pro?.document?.layers?.dropLast(1))
                assertEquals(saved, ProStore.loadNamed(target, name))
                assertEquals(expected.getString("sha"), bytesAt(source))
                Log.i("GzPro01Process", "reopen seedPid=" + seedPid + " pid=" + pid +
                    " nativeShape=true actualNamedOpen=true durableReopenEdit=true opacity=52" +
                    " blend=HARD_LIGHT originalSource=true")
            }
        } finally {
            target.contentResolver.delete(source, null, null)
        }
    }

    private val groupedProReceipt: File get() = File(target.filesDir, "p02-grouped-process-receipt.json")

    private fun seedGroupedProComposition() {
        val store = NativeWorkStore(target)
        assertFalse("The grouped seed needs an isolated recovery lane", store.hasRecoveryRecord())
        assertFalse(groupedProReceipt.exists())
        val originals = mutableListOf<Uri>()
        var retained = false
        val seedPid = Process.myPid()
        try {
            val document = groupedProFixture(originals)
            val group = requireNotNull(document.layerTree?.node(groupedId(5))) as ProLayerNode.Group
            val mask = requireNotNull(group.mask)
            val editedTree = requireNotNull(document.layerTree?.groupMask(group.id, mask.copy(inverted = false)))
            val edited = document.copy(layerTree = editedTree)
            val reset = requireNotNull(ProImageGeometry.reset(document))
            val root = NativeWorkState("p02-grouped-root", NativeWorkMode.PRO, null,
                pro("p02-grouped-owner", document, reset), null)
            runBlocking {
                val catalog = ok(store.recover())
                val staged = ok(store.prepare(root))
                try { ok(store.acknowledge(catalog.revision, staged)) }
                finally { store.release(staged) }
            }

            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(seedPid, Process.myPid()) }
                waitText("Photo Pro ▾")
                waitContent("Pro editable composition")
                val before = requireNotNull(awaitActiveWork(store, "The fixture must open in the real Pro editor") {
                    it.id == root.id && it.mode == NativeWorkMode.PRO && it.pro?.document == document
                }.pro)

                groupedMaskControl("Inverted").performTouchInput { click(center) }
                val after = requireNotNull(awaitActiveWork(store, "The group mask edit must reach native recovery") {
                    it.id == root.id && it.mode == NativeWorkMode.PRO && it.pro?.document == edited
                }.pro)
                assertEquals(before.ownerId, after.ownerId)
                assertEquals(before.saveTarget.workId, after.saveTarget.workId)
                assertEquals(before.contentRevision + 1, after.contentRevision)
                assertEquals(before.sourceRevision, after.sourceRevision)
                assertEquals(before.history.undo.size + 1, after.history.undo.size)
                assertEquals(document, after.history.undo.last().document)
                assertTrue(after.history.redo.isEmpty())

                tapText("Options")
                tapText("Save project")
                waitText("Save Pro project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(P02_PROJECT)
                tapText("Save")
                val active = awaitActiveWork(store, "The real Pro Save must acknowledge the masked, clipped group") {
                    it.id == root.id && it.pro?.document == edited && it.pro?.saveTarget?.savedRef?.name == P02_PROJECT
                }
                val named = requireNotNull(ProStore.loadNamed(target, P02_PROJECT))
                assertEquals(active.pro?.saveTarget?.savedRef, named.project)
                assertEquals(edited, named.content.document)
                assertGroupedOriginals(edited, originals)
                val expected = JSONObject().put("pid", seedPid).put("root", fingerprint(active))
                    .put("namedId", named.project.id).put("version", named.project.version)
                    .put("originals", JSONArray(originals.map(Uri::toString)))
                FileOutputStream(groupedProReceipt).use { file ->
                    file.write(expected.toString().toByteArray(Charsets.UTF_8))
                    file.fd.sync()
                }
            }
            retained = true
            Log.i(P02_TAG, "seed pid=$seedPid isolated=true clipBase=true groupMask=true namedSave=true originals=4")
        } finally {
            if (!retained) {
                originals.forEach { target.contentResolver.delete(it, null, null) }
                groupedProReceipt.delete()
            }
        }
    }

    private fun reopenGroupedProComposition() {
        assertTrue("Run u1ProcessPhase=p02-grouped-seed before the external force-stop", groupedProReceipt.isFile)
        val expected = JSONObject(groupedProReceipt.readText(Charsets.UTF_8))
        val seedPid = expected.getInt("pid")
        val pid = Process.myPid()
        assertNotEquals("The grouped reopen must run in a fresh process", seedPid, pid)
        val encoded = expected.getJSONArray("originals")
        val originals = List(encoded.length()) { Uri.parse(encoded.getString(it)) }
        assertEquals(4, originals.distinct().size)
        try {
            val named = requireNotNull(ProStore.loadNamed(target, P02_PROJECT))
            assertEquals(expected.getString("namedId"), named.project.id)
            assertEquals(expected.getString("version"), named.project.version)
            val saved = named.content.document
            assertGroupedOriginals(saved, originals)

            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                waitText("Photo Pro ▾")
                waitContent("Pro editable composition")
                val store = NativeWorkStore(target)
                val restored = awaitActiveWork(store, "The cold Pro root must restore the edited group") {
                    it.mode == NativeWorkMode.PRO && fingerprint(it) == expected.getString("root")
                }
                assertEquals(saved, restored.pro?.document)
                assertEquals(named.project, restored.pro?.saveTarget?.savedRef)

                // Make the named Open observable even when cold working recovery already showed the same art.
                tapText("Options")
                tapText("New Canvas")
                waitText("Blank canvas ready.")
                compose.onAllNodesWithTag("pro-group-${groupedId(5)}").assertCountEquals(0)
                val backing = runBlocking {
                    val ref = requireNotNull(ok(store.recover()).active).ref
                    ok(store.load(ref))
                }
                assertEquals(restored.id, backing.ref.id)
                assertEquals(saved, backing.state.pro?.document)
                tapText("Options")
                tapText("Open project…")
                waitText("Saved Pro projects")
                tapText(P02_PROJECT)
                waitText("Pro project opened")
                waitContent("Pro editable composition")
                val previous = requireNotNull(backing.state.pro)
                val reopened = awaitActiveWork(store, "Opening the named group must acknowledge its new Pro owner") {
                    it.id != backing.ref.id && it.mode == NativeWorkMode.PRO && it.regular == null && it.link == null &&
                        it.pro?.ownerId != previous.ownerId &&
                        it.pro?.document == saved && it.pro?.saveTarget?.savedRef == named.project
                }
                val reopenedPro = requireNotNull(reopened.pro)
                assertNotEquals(previous.saveTarget.nativeOwnerId, reopenedPro.saveTarget.nativeOwnerId)
                assertTrue("Undo must retain the preceding blank canvas",
                    reopenedPro.history.undo.last().document.layers.isEmpty())
                runBlocking {
                    val parked = ok(store.recover()).drafts.single { it.ref.id == backing.ref.id }.ref
                    assertTrue(parked.revision > backing.ref.revision)
                    assertEquals("Named Open must park the distinct backing Pro root intact",
                        backing.state, ok(store.load(parked)).state)
                }
                groupedMaskControl("Normal").assertIsEnabled()
                assertGroupedExport()
                assertEquals(named, ProStore.loadNamed(target, P02_PROJECT))
                assertGroupedOriginals(saved, originals)
            }
            Log.i(P02_TAG, "reopen seedPid=$seedPid pid=$pid coldRoot=true namedOpen=true independentPng=true originals=4")
        } finally {
            originals.forEach { target.contentResolver.delete(it, null, null) }
            groupedProReceipt.delete()
        }
    }

    private val canvasRecoveryReceipt: File get() = File(target.filesDir, "p04-canvas-process-receipt.json")
    private val recoveryCanvasSize = ProPixelSize(80, 40)

    private fun seedCanvasOnly() {
        val store = NativeWorkStore(target)
        assertFalse(store.hasRecoveryRecord())
        assertFalse(canvasRecoveryReceipt.exists())
        val pid = Process.myPid()
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { assertEquals(pid, Process.myPid()) }
            waitText("Photo ▾")
            val workspacePicker = hasContentDescription("Choose editing workspace", substring = false) and isEnabled()
            compose.waitUntil(10_000) { compose.onAllNodes(workspacePicker).fetchSemanticsNodes().size == 1 }
            chooseWorkspace("Photo editing Pro")
            waitText("Photo Pro ▾")
            tapText("Options")
            tapText("New Canvas")
            waitText("Blank canvas ready.")
            waitContent("Pro editable composition")
            proTool("Canvas")
            compose.onNodeWithTag("pro-blank-canvas-size").performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            compose.onNodeWithTag("pro-canvas-width").performTextReplacement("80")
            compose.onNodeWithTag("pro-canvas-height").performTextReplacement("40")
            tapText("Apply canvas size")
            awaitActiveWork(store, "The mounted canvas dimensions must reach native recovery",
                timeoutDetails = ::canvasResizeDetails) {
                it.pro?.document?.let { document ->
                    document.canvasSize == recoveryCanvasSize && ProMath.sizedBlankCanvas(document)
                } == true
            }

            compose.onNodeWithText("Canvas size · 80 × 40", substring = false)
                .performScrollTo().assertIsDisplayed()
            editCanvasBackground(ProBackground.BLACK)
            val black = awaitActiveWork(store, "The mounted black canvas must reach native recovery") {
                it.pro?.document?.background == ProBackground.BLACK
            }
            val blackDocument = assertCanvasOnly(black, ProBackground.BLACK).document

            tapText("Options")
            tapText("Save project")
            waitText("Save Pro project")
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(P04_PROJECT)
            compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val named = requireNotNull(ProStore.loadNamed(target, P04_PROJECT))
            assertEquals(blackDocument, named.content.document)
            val saved = awaitActiveWork(store, "The named canvas Save must acknowledge the current root") {
                it.id == black.id && it.pro?.saveTarget?.savedRef == named.project
            }
            val clean = assertCanvasOnly(saved, ProBackground.BLACK)

            proTool("Canvas")
            editCanvasBackground(ProBackground.TRANSPARENT)
            val dirty = awaitActiveWork(store, "The unsaved transparent revision must reach native recovery") {
                it.id == saved.id && it.pro?.document?.background == ProBackground.TRANSPARENT &&
                    it.pro?.saveTarget?.savedRef == named.project
            }
            val working = assertCanvasOnly(dirty, ProBackground.TRANSPARENT)
            assertEquals(clean.ownerId, working.ownerId)
            assertEquals(clean.saveTarget, working.saveTarget)
            assertEquals(clean.contentRevision + 1, working.contentRevision)
            assertEquals(clean.sourceRevision, working.sourceRevision)
            assertEquals(blackDocument, working.history.undo.last().document)
            assertTrue(working.history.redo.isEmpty())
            assertEquals(named, ProStore.loadNamed(target, P04_PROJECT))
            val expected = JSONObject().put("pid", pid).put("root", fingerprint(dirty))
                .put("workingSha", sha(ProStore.encode(working.document)))
                .put("namedId", named.project.id).put("namedVersion", named.project.version)
            FileOutputStream(canvasRecoveryReceipt).use { file ->
                file.write(expected.toString().toByteArray(Charsets.UTF_8))
                file.fd.sync()
            }
        }
        Log.i(P04_TAG, "seed pid=$pid canvasOnly=true width=80 height=40 namedSave=true dirtyCanvas=true")
    }

    private fun reopenCanvasOnly() {
        assertTrue("Seed the mounted zero-layer canvas before the external force-stop", canvasRecoveryReceipt.isFile)
        val expected = JSONObject(canvasRecoveryReceipt.readText(Charsets.UTF_8))
        val seedPid = expected.getInt("pid")
        val pid = Process.myPid()
        assertNotEquals("Canvas recovery must start in a fresh process", seedPid, pid)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                waitText("Photo Pro ▾")
                waitContent("Pro editable composition")
                val store = NativeWorkStore(target)
                val cold = awaitActiveWork(store, "The launch must restore working Pro without a named Open") {
                    it.mode == NativeWorkMode.PRO && fingerprint(it) == expected.getString("root")
                }
                val restored = assertCanvasOnly(cold, ProBackground.TRANSPARENT)
                assertEquals(expected.getString("workingSha"), sha(ProStore.encode(restored.document)))
                val named = requireNotNull(ProStore.loadNamed(target, P04_PROJECT))
                assertEquals(expected.getString("namedId"), named.project.id)
                assertEquals(expected.getString("namedVersion"), named.project.version)
                assertEquals(named.project, restored.saveTarget.savedRef)
                assertEquals(recoveryCanvasSize, named.content.document.canvasSize)
                assertEquals(ProBackground.BLACK, named.content.document.background)
                assertTrue(ProMath.sizedBlankCanvas(named.content.document))
                assertEquals(named.content.document, restored.history.undo.last().document)
                assertTrue(restored.history.redo.isEmpty())

                assertRecoveredCanvasPng()
                val undo = hasContentDescription("Undo", substring = false) and isEnabled()
                compose.waitUntil(10_000) {
                    compose.onAllNodes(undo).fetchSemanticsNodes().size == 1
                }
                compose.onNode(undo).assertIsDisplayed().performTouchInput { click(center) }
                val undone = awaitActiveWork(store, "Cold Undo must restore the saved black canvas") {
                    it.id == cold.id && it.pro?.document == named.content.document
                }
                val previous = assertCanvasOnly(undone, ProBackground.BLACK)
                assertEquals(restored.saveTarget, previous.saveTarget)
                assertEquals(restored.document, previous.history.redo.last().document)
                compose.onNodeWithContentDescription("Redo", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val redone = awaitActiveWork(store, "Cold Redo must restore the exact unsaved transparent canvas") {
                    it.id == cold.id && it.pro?.document == restored.document
                }
                val latest = assertCanvasOnly(redone, ProBackground.TRANSPARENT)
                assertEquals(restored.ownerId, latest.ownerId)
                assertEquals(restored.saveTarget, latest.saveTarget)
                assertEquals(restored.history, latest.history)
                assertEquals(named, ProStore.loadNamed(target, P04_PROJECT))
            }
            Log.i(P04_TAG, "reopen seedPid=$seedPid pid=$pid coldRoot=true independentPng=true editableHistory=true")
        } finally {
            canvasRecoveryReceipt.delete()
        }
    }

    private fun assertRecoveredCanvasPng() {
        // The existing private FileProvider destination avoids public MediaStore ownership
        // and gives this phase direct custody of a uniquely named result and its cleanup.
        val root = File(target.filesDir, "collage-package-sources-v1")
        check(root.isDirectory || root.mkdirs())
        val folder = Files.createTempDirectory(root.toPath(), "p04-canvas-export-").toFile()
        Closeable { check(folder.deleteRecursively()) { "Could not remove the P04 export fixture" } }.use {
            val output = File(folder, "canvas.png").apply { writeBytes(PNG_EXPORT_MARKER) }
            val destination = FileProvider.getUriForFile(target, target.packageName + ".nativework", output)
            assertProPngExport(destination, recoveryCanvasSize) { bitmap ->
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                assertArrayEquals("The recovered zero-layer canvas must export its complete transparent plane",
                    IntArray(pixels.size), pixels)
            }
        }
    }

    private fun canvasResizeDetails(root: NativeWorkState?): String {
        val pro = root?.pro
        val canvasText = hasAnyAncestor(isDialog()) or hasTestTag("pro-blank-canvas-size") or
            hasText("Canvas size", substring = true) or hasText("Blank canvas", substring = true)
        val mounted = runCatching {
            compose.onAllNodes(canvasText, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                    listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            }.distinct().take(20)
        }.fold({ it.joinToString() }, { "<unavailable: ${it.javaClass.simpleName}>" })
        return "nativeRoot=${root?.id}, mode=${root?.mode}, revision=${pro?.contentRevision}, " +
            "size=${pro?.document?.canvasSize}, background=${pro?.document?.background}, " +
            "layers=${pro?.document?.layers?.size}; mounted=[$mounted]"
    }

    private fun editCanvasBackground(background: ProBackground) {
        compose.onNode(hasText(background.label, substring = false) and
            hasAnyAncestor(hasTestTag("pro-canvas-backgrounds"))).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun assertCanvasOnly(root: NativeWorkState, background: ProBackground): NativeProState {
        assertEquals(NativeWorkMode.PRO, root.mode)
        assertNull(root.regular)
        assertNull(root.link)
        val pro = requireNotNull(root.pro)
        assertTrue(pro.documentEstablished)
        assertTrue(ProMath.sizedBlankCanvas(pro.document))
        assertEquals(recoveryCanvasSize, pro.document.canvasSize)
        assertEquals(background, pro.document.background)
        assertEquals(ProCanvasSetup.from(pro.document), pro.document.sourceCanvasSetup)
        return pro
    }

    private fun groupedMaskControl(state: String): SemanticsNodeInteraction {
        proTool("Layers")
        compose.selectProLayer(P02_CLIP)
        compose.onNodeWithText("Release clipping", substring = false).performScrollTo().assertIsDisplayed().assertIsEnabled()
        val group = compose.onNodeWithTag("pro-group-${groupedId(5)}").performScrollTo()
        group.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        group.assertIsSelected()
        proTool("Mask")
        waitText("$P02_GROUP · Group mask")
        return compose.onNodeWithTag("pro-group-mask-invert").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state))
    }

    private fun groupedProFixture(originals: MutableList<Uri>): ProDocument {
        val size = ProPixelSize(64, 64)
        fun photo(index: Int, name: String, left: Int, top: Int, right: Int, bottom: Int, color: Int): ProLayer {
            val uri = groupedMedia("input-$index") { out ->
                val pixels = IntArray(size.width * size.height) { offset ->
                    if (offset % size.width in left until right && offset / size.width in top until bottom) color
                    else Color.TRANSPARENT
                }
                val bitmap = Bitmap.createBitmap(pixels, size.width, size.height, Bitmap.Config.ARGB_8888)
                try { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) }
                finally { bitmap.recycle() }
            }.also { originals += it }
            val bytes = requireNotNull(target.contentResolver.openInputStream(uri)).use { it.readBytes() }
            return ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, layerId = groupedId(index),
                originalIdentity = ProMaskSourceRef(sha(bytes), bytes.size.toLong(), size)), size,
                placementId = groupedId(index + 10))
        }

        val layers = listOf(
            photo(1, "P02 red base", 8, 8, 40, 56, Color.RED),
            photo(2, "P02 green child", 12, 40, 24, 52, Color.GREEN),
            photo(3, P02_CLIP, 24, 8, 56, 56, Color.BLUE),
            photo(4, "P02 unrelated original", 50, 46, 60, 60, Color.MAGENTA)
        )
        val mask = ProGroupMask(groupedId(6), groupedId(5), size, inverted = true,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(
                listOf(ProMaskPoint(32.5f / 64f, 32.5f / 64f)), .075f, 0))))
        val group = ProLayerNode.Group(groupedId(5), P02_GROUP,
            listOf(ProLayerNode.Layer(groupedId(1)), ProLayerNode.Layer(groupedId(2))),
            opacity = .75f, mask = mask, compositing = ProGroupCompositing.ISOLATED)
        val tree = ProLayerTree(listOf(group, ProLayerNode.Layer(groupedId(3), clippingBase = group.id),
            ProLayerNode.Layer(groupedId(4))))
        val document = ProDocument(layers, background = ProBackground.TRANSPARENT, canvasSize = size, layerTree = tree)
        return document.copy(sourceCanvasSetup = ProCanvasSetup.from(document))
    }

    private fun assertGroupedOriginals(document: ProDocument, originals: List<Uri>) {
        assertEquals(originals.map(Uri::toString), document.layers.map { it.uri })
        for ((uri, layer) in originals.zip(document.layers)) {
            val original = requireNotNull(layer.originalIdentity)
            val bytes = requireNotNull(target.contentResolver.openInputStream(uri)).use { it.readBytes() }
            assertEquals(original.bytes, bytes.size.toLong())
            assertEquals("Original bytes for ${layer.name}", original.sha256, sha(bytes))
        }
    }

    private fun assertGroupedExport() {
        val destination = groupedMedia("export") { it.write(PNG_EXPORT_MARKER) }
        Closeable { target.contentResolver.delete(destination, null, null) }.use {
            assertProPngExport(destination, ProPixelSize(64, 64)) { decoded ->
                // The group's .75 opacity is applied once to its red, green and clipped-blue output.
                assertEquals("Unclipped group base", 0xbfff0000.toInt(), decoded.getPixel(16, 24))
                assertEquals("Other owned group child", 0xbf00ff00.toInt(), decoded.getPixel(16, 46))
                assertEquals("Blue inside the real clipping base", 0xbf0000ff.toInt(), decoded.getPixel(29, 24))
                assertEquals("Clip cannot fill the edited group mask hole", Color.TRANSPARENT, decoded.getPixel(32, 32))
                assertEquals("Clip cannot color transparent base outside the group", Color.TRANSPARENT, decoded.getPixel(48, 24))
                assertEquals("Independent sibling retains opacity and color", Color.MAGENTA, decoded.getPixel(54, 52))
            }
        }
    }

    private fun assertProPngExport(destination: Uri, size: ProPixelSize, verifyPixels: (Bitmap) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                    intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(destination))
                } else null
        }
        instrumentation.addMonitor(monitor)
        Closeable { instrumentation.removeMonitor(monitor) }.use {
            assertEquals(sha(PNG_EXPORT_MARKER), bytesAt(destination))
            tapText("Options")
            tapText("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported ${size.width} × ${size.height}. Original media unchanged.")
            assertEquals("The real PNG export must request one destination", 1, monitor.hits)
            assertNull(PendingExportJournal(target.filesDir).read(ExportWorkspace.PRO))
            val png = requireNotNull(target.contentResolver.openInputStream(destination)).use { it.readBytes() }
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(size.width, decoded.width)
                assertEquals(size.height, decoded.height)
                verifyPixels(decoded)
            } finally {
                decoded.recycle()
            }
        }
    }

    private fun groupedMedia(role: String, write: (OutputStream) -> Unit): Uri {
        val resolver = target.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-p02-grouped-$role-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun groupedId(index: Int): String =
        "d9c06669-a862-40dd-8256-" + index.toString().padStart(12, '0')

    private fun proTool(label: String) = compose.openProTool(label)

    private fun assertVisibleProLayer(name: String) {
        compose.onNode(hasText(name, substring = false) and hasAnyAncestor(hasTestTag("pro-layer-list")))
            .performScrollTo().assertIsDisplayed()
    }

    private data class RegularCheckpoint(val catalog: NativeWorkCatalog, val loaded: NativeWorkLoaded)

    private val standaloneReceipt: File get() = File(target.filesDir, "r12-standalone-process-receipt.json")
    private val standaloneOriginal: File
        get() = File(target.filesDir, "regular-hdr-v1/r12-standalone-original/source.png")
    private val originalRegular = EditDocument()
    private val horizontalRegular = originalRegular.copy(mirrored = true)
    private val bothFlipsRegular = horizontalRegular.copy(flipVertical = true)

    private fun seedStandaloneRegular() {
        val store = NativeWorkStore(target)
        assertFalse("Standalone seed needs a fresh disposable app install", store.hasRecoveryRecord())
        assertFalse(standaloneReceipt.exists())
        val seedPid = Process.myPid()
        val uri = createRegularProcessSource()
        var keepSource = false
        try {
            val sourceSha = bytesAt(uri)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(seedPid, Process.myPid()) }
                waitText("Photo ▾")
                waitText("Choose Options → New Photo to begin.")
                importStandalonePhoto(uri)
                assertStandaloneSource(uri, sourceSha)
                waitStandalonePixels(horizontal = false, vertical = false)

                val imported = readRegularCheckpoint(store)
                if (imported != null) {
                    assertRegularCheckpoint(imported, uri, originalRegular, emptyList(), emptyList())
                }
                val tools = compose.onNodeWithTag("photo-tools")
                tools.performScrollToNode(hasText("Crop", substring = false))
                tapText("Crop")
                tapStandaloneTransform("Flip horizontal")
                val horizontal = awaitRegularCheckpoint(store, uri, horizontalRegular,
                    undo = listOf(originalRegular), redo = emptyList(), previous = imported)
                Log.i(STANDALONE_TAG, "first-ack pid=$seedPid" +
                    " generation=" + horizontal.loaded.ref.revision + " undo=1 redo=0")

                tapStandaloneTransform("Flip vertical")
                val both = awaitRegularCheckpoint(store, uri, bothFlipsRegular,
                    undo = listOf(originalRegular, horizontalRegular), redo = emptyList(), previous = horizontal)
                tools.performScrollToNode(hasText("Looks", substring = false))
                tapText("Looks")
                waitStandalonePixels(horizontal = true, vertical = true)
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                val checkpoint = awaitRegularCheckpoint(store, uri, horizontalRegular,
                    undo = listOf(originalRegular), redo = listOf(bothFlipsRegular), previous = both)
                waitStandalonePixels(horizontal = true, vertical = false)
                assertStandaloneSource(uri, sourceSha)

                val viewport = setStandaloneLightViewport()
                val viewed = awaitStandaloneViewportCheckpoint(store, checkpoint, viewport)
                val expected = JSONObject()
                    .put("seedPid", seedPid)
                    .put("catalogRevision", viewed.catalog.revision)
                    .put("firstAcknowledged", refJson(horizontal.loaded.ref))
                    .put("active", refJson(viewed.loaded.ref))
                    .put("fingerprint", fingerprint(viewed.loaded.state))
                    .put("viewport", JSONObject().put("tool", viewport.tool).put("zoom", viewport.zoom.toDouble())
                        .put("panX", viewport.panX.toDouble()).put("panY", viewport.panY.toDouble()))
                    .put("sourceUri", uri.toString())
                    .put("sourceSha", sourceSha)
                FileOutputStream(standaloneReceipt).use { output ->
                    output.write(expected.toString().toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Log.i(STANDALONE_TAG, "seed pid=$seedPid" +
                    " generation=" + viewed.loaded.ref.revision + " route=REGULAR undo=1 redo=1 viewport=$viewport")
            }
            keepSource = true
        } finally {
            if (!keepSource) {
                standaloneReceipt.delete()
                standaloneOriginal.delete()
            }
        }
    }

    private fun reopenStandaloneRegular() {
        assertTrue("Run standalone-seed before the external force-stop", standaloneReceipt.isFile)
        val expected = JSONObject(standaloneReceipt.readText(Charsets.UTF_8))
        val seedPid = expected.getInt("seedPid")
        val pid = Process.myPid()
        assertNotEquals("Standalone Regular recovery must use a new process", seedPid, pid)
        val uri = Uri.parse(expected.getString("sourceUri"))
        val sourceSha = expected.getString("sourceSha")
        val before = managedHeap()
        val sampling = AtomicBoolean(true)
        var peak = before
        val sampler = thread(name = "r12-standalone-heap") {
            while (sampling.get()) {
                peak = maxOf(peak, managedHeap())
                SystemClock.sleep(12)
            }
        }
        val start = SystemClock.elapsedRealtime()
        var coldHostMs = 0L
        var reopenFailure: Throwable? = null
        try {
            Log.i(STANDALONE_TAG, "reopen-start seedPid=$seedPid pid=$pid")
            val scenario = try {
                ActivityScenario.launch(MainActivity::class.java).also { opened ->
                    try {
                        waitContent(REGULAR_CANVAS)
                        coldHostMs = SystemClock.elapsedRealtime() - start
                    } catch (failure: Throwable) {
                        Log.e(STANDALONE_TAG, "reopen did not mount the Regular canvas", failure)
                        runCatching { opened.close() }.exceptionOrNull()?.let(failure::addSuppressed)
                        throw failure
                    }
                }
            } finally {
                sampling.set(false)
                sampler.join()
            }
            scenario.use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                val managedIncrease = maxOf(peak, managedHeap()) - before
                Log.i(STANDALONE_TAG, "reopen seedPid=$seedPid pid=$pid route=REGULAR " +
                    "coldHostMs=$coldHostMs managedIncrease=$managedIncrease")
                assertTrue("Standalone cold host recovery exceeded 10 seconds: $coldHostMs", coldHostMs <= 10_000)
                assertTrue("Standalone cold host recovery exceeded 128 MiB: $managedIncrease",
                    managedIncrease <= 128L * 1024L * 1024L)
                compose.onNodeWithText("Photo ▾", substring = false).assertIsDisplayed()
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
                assertStandaloneSource(uri, sourceSha)

                val store = NativeWorkStore(target)
                val restored = requireNotNull(readRegularCheckpoint(store))
                assertEquals(expected.getLong("catalogRevision"), restored.catalog.revision)
                assertEquals(refFrom(expected.getJSONObject("active")), restored.loaded.ref)
                val first = refFrom(expected.getJSONObject("firstAcknowledged"))
                assertEquals(first.id, restored.loaded.ref.id)
                assertTrue(restored.loaded.ref.revision > first.revision)
                assertEquals(expected.getString("fingerprint"), fingerprint(restored.loaded.state))
                assertRegularCheckpoint(restored, uri, horizontalRegular,
                    undo = listOf(originalRegular), redo = listOf(bothFlipsRegular))
                val expectedViewport = expected.getJSONObject("viewport").let {
                    NativeRegularViewport(it.getString("tool"), it.getDouble("zoom").toFloat(),
                        it.getDouble("panX").toFloat(), it.getDouble("panY").toFloat())
                }
                assertTrue(matchesStandaloneViewport(expectedViewport, restored.loaded.state.regular?.viewport))
                compose.waitUntil(10_000) {
                    matchesStandaloneViewport(expectedViewport, mountedStandaloneViewport())
                }
                standaloneExposure().assertIsDisplayed()
                Log.i(STANDALONE_TAG, "restored viewport=$expectedViewport generation=" + restored.loaded.ref.revision)

                // The existing quadrant samples use the centered fit geometry.
                compose.onNodeWithText("Fit canvas", substring = false).assertIsDisplayed().performClick()
                val fitViewport = NativeRegularViewport(expectedViewport.tool, 1f, 0f, 0f)
                val fitted = awaitStandaloneViewportCheckpoint(store, restored, fitViewport)
                waitStandalonePixels(horizontal = true, vertical = false)

                compose.onNodeWithContentDescription("Redo", substring = false).performClick()
                val redone = awaitRegularCheckpoint(store, uri, bothFlipsRegular,
                    undo = listOf(originalRegular, horizontalRegular), redo = emptyList(), previous = fitted)
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()
                waitStandalonePixels(horizontal = true, vertical = true)

                compose.onNodeWithContentDescription("Undo", substring = false).performClick()
                val undone = awaitRegularCheckpoint(store, uri, horizontalRegular,
                    undo = listOf(originalRegular), redo = listOf(bothFlipsRegular), previous = redone)
                waitStandalonePixels(horizontal = true, vertical = false)
                assertStandaloneSource(uri, sourceSha)
                Log.i(STANDALONE_TAG, "proof pid=$pid sourceHashRetained=true pixelsRetained=true " +
                    "baselinesRetained=true undo=1 redo=1 postReopenEdits=2 generation=" + undone.loaded.ref.revision)
                verifyUnavailableReplacementAndClose(activity, store, undone, uri, sourceSha)
            }
        } catch (failure: Throwable) {
            reopenFailure = failure
            Log.e(STANDALONE_TAG, "reopen failed seedPid=$seedPid pid=$pid", failure)
            try {
                Log.i(STANDALONE_TAG, "reopen-failure originalHashMatches=" + (sha(bytesAt(uri)) == sourceSha))
            } catch (probeFailure: Exception) {
                Log.w(STANDALONE_TAG, "reopen-failure original read denied or unavailable", probeFailure)
            }
            throw failure
        } finally {
            try {
                check(standaloneOriginal.delete()) { "Could not remove the owned Regular fixture PNG." }
            } catch (cleanupFailure: Exception) {
                val failure = reopenFailure ?: throw cleanupFailure
                failure.addSuppressed(cleanupFailure)
            } finally {
                standaloneReceipt.delete()
            }
        }
    }

    private val standaloneStickerReceipt: File
        get() = File(target.filesDir, "r12-standalone-sticker-receipt.json")

    private fun awaitMountedRegularCheckpoint(
        store: NativeWorkStore, ready: (RegularCheckpoint) -> Boolean
    ): RegularCheckpoint {
        var acknowledged: RegularCheckpoint? = null
        compose.waitUntil(10_000) {
            acknowledged = readRegularCheckpoint(store)?.takeIf(ready)
            acknowledged != null
        }
        return requireNotNull(acknowledged)
    }

    private fun seedStandaloneSticker() {
        val store = NativeWorkStore(target)
        assertFalse("Sticker seed needs a fresh disposable app install", store.hasRecoveryRecord())
        assertFalse(standaloneStickerReceipt.exists())
        val seedPid = Process.myPid()
        val uri = createRegularProcessSource()
        var keepSource = false
        try {
            val sourceSha = bytesAt(uri)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(seedPid, Process.myPid()) }
                waitText("Choose Options → New Photo to begin.")
                importStandalonePhoto(uri)
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Stickers", substring = false))
                tapText("Stickers")

                fun addSticker(query: String, artworkId: String, count: Int): RegularCheckpoint {
                    tapText("+ Add sticker")
                    val search = "regular-sticker-query"
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag(search).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag(search).performTextInput(query)
                    val ready = hasTestTag("regular-sticker-" + artworkId) and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(ready).performClick()
                    return awaitMountedRegularCheckpoint(store) { current ->
                        val regular = current.loaded.state.regular ?: return@awaitMountedRegularCheckpoint false
                        val stickers = regular.document.creative.stickers
                        stickers.size == count && regular.viewport?.selectedStickerId == stickers.last().id
                    }.also { acknowledged ->
                        val sticker = requireNotNull(acknowledged.loaded.state.regular).document.creative.stickers.last()
                        assertEquals(RegularStickerRef("fluent-3d-v1", artworkId), sticker.artwork)
                    }
                }

                val single = addSticker("avocado", "1f951", 1)
                val singleDocument = requireNotNull(single.loaded.state.regular).document
                val pair = addSticker("blueberries", "1fad0", 2)
                val edited = requireNotNull(pair.loaded.state.regular)
                val (first, second) = edited.document.creative.stickers
                assertEquals(single.loaded.ref.id, pair.loaded.ref.id)
                assertEquals(singleDocument.creative.stickers.single(), first)
                assertNotEquals(first.id, second.id)
                assertRegularCheckpoint(pair, uri, edited.document, listOf(originalRegular, singleDocument), emptyList())
                assertEquals(second.id, edited.viewport?.selectedStickerId)

                compose.onNodeWithTag("regular-sticker-layers").performScrollToIndex(1)
                tapText("Sticker 1")
                compose.onNodeWithText("Sticker 1", substring = false).assertIsSelected()
                val view = NativeRegularViewport("STICKERS", 1f, 0f, 0f, selectedStickerId = first.id)
                val selected = awaitMountedRegularCheckpoint(store) {
                    it.loaded.ref.revision > pair.loaded.ref.revision && it.loaded.state.regular?.viewport == view
                }
                assertEquals(pair.loaded.ref.id, selected.loaded.ref.id)
                assertEquals(edited.copy(viewport = view), selected.loaded.state.regular)
                assertEquals(view, mountedStandaloneViewport())
                assertStandaloneSource(uri, sourceSha)
                val expected = JSONObject().put("seedPid", seedPid).put("active", refJson(selected.loaded.ref))
                    .put("fingerprint", fingerprint(selected.loaded.state)).put("sourceUri", uri.toString())
                    .put("sourceSha", sourceSha).put("firstId", first.id.toString()).put("secondId", second.id.toString())
                FileOutputStream(standaloneStickerReceipt).use { output ->
                    output.write(expected.toString().toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Log.i(STANDALONE_TAG, "sticker-seed pid=$seedPid generation=" + selected.loaded.ref.revision +
                    " selected=${first.id} other=${second.id} contentRevision=${edited.contentRevision}")
            }
            keepSource = true
        } finally {
            if (!keepSource) {
                standaloneStickerReceipt.delete()
                standaloneOriginal.delete()
            }
        }
    }

    private fun reopenStandaloneSticker() {
        assertTrue("Run standalone-sticker-seed before the external force-stop", standaloneStickerReceipt.isFile)
        try {
            val expected = JSONObject(standaloneStickerReceipt.readText(Charsets.UTF_8))
            val seedPid = expected.getInt("seedPid")
            val pid = Process.myPid()
            assertNotEquals("Standalone sticker recovery must use a new process", seedPid, pid)
            val uri = Uri.parse(expected.getString("sourceUri"))
            val sourceSha = expected.getString("sourceSha")
            val firstId = UUID.fromString(expected.getString("firstId"))
            val secondId = UUID.fromString(expected.getString("secondId"))
            val expectedView = NativeRegularViewport("STICKERS", 1f, 0f, 0f, selectedStickerId = firstId)
            val start = SystemClock.elapsedRealtime()
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                waitContent(REGULAR_CANVAS)
                val coldHostMs = SystemClock.elapsedRealtime() - start
                assertTrue("Standalone sticker recovery exceeded 10 seconds: $coldHostMs", coldHostMs <= 10_000)
                val store = NativeWorkStore(target)
                val restored = requireNotNull(readRegularCheckpoint(store))
                assertEquals(refFrom(expected.getJSONObject("active")), restored.loaded.ref)
                assertEquals(expected.getString("fingerprint"), fingerprint(restored.loaded.state))
                val before = requireNotNull(restored.loaded.state.regular)
                assertEquals(expectedView, before.viewport)
                assertEquals(listOf(firstId, secondId), before.document.creative.stickers.map { it.id })
                assertStandaloneSource(uri, sourceSha)
                compose.onNodeWithTag("regular-sticker-layers").performScrollToIndex(1)
                compose.onNodeWithText("Sticker 1", substring = false).assertIsDisplayed().assertIsSelected()
                assertEquals(expectedView, mountedStandaloneViewport())
                Log.i(STANDALONE_TAG, "sticker-reopen seedPid=$seedPid pid=$pid coldHostMs=$coldHostMs" +
                    " selected=$firstId other=$secondId generation=" + restored.loaded.ref.revision)
                val (first, second) = before.document.creative.stickers
                val changed = first.copy(flipHorizontal = !first.flipHorizontal)
                val edited = before.document.copy(creative = before.document.creative.copy(stickers = listOf(changed, second)))
                val actions = hasTestTag("regular-sticker-layer-actions")
                compose.onNode(actions).performScrollToIndex(2)
                compose.onNode(hasText("Flip horizontally", substring = false) and hasAnyAncestor(actions))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val flipped = awaitRegularCheckpoint(store, uri, edited, before.history.undo + before.document,
                    emptyList(), restored)
                val after = requireNotNull(flipped.loaded.state.regular)
                assertEquals(before.contentRevision + 1, after.contentRevision)
                assertEquals(expectedView, after.viewport)
                assertEquals(changed, after.document.creative.stickers.single { it.id == firstId })
                assertEquals(second, after.document.creative.stickers.single { it.id == secondId })
                assertStandaloneSource(uri, sourceSha)
                Log.i(STANDALONE_TAG, "sticker-proof pid=$pid flipped=$firstId unchanged=$secondId originalRetained=true")
            }
        } finally {
            standaloneStickerReceipt.delete()
            standaloneOriginal.delete()
        }
    }

    private enum class StandaloneOrdinal(
        val phase: String, val tab: String, val tool: String, val layers: String, val middle: String
    ) {
        SHAPE("shape", "Shapes", "SHAPES", "regular-shape-layers", "Ellipse 2"),
        TEXT("text", "Text", "TEXT", "regular-text-layers", "Text 2"),
        PRIVACY("privacy", "Blur & cover", "PRIVACY", "privacy-edits", "Blur 2")
    }

    private fun ordinalReceipt(kind: StandaloneOrdinal): File =
        File(target.filesDir, "r12-standalone-${kind.phase}-receipt.json")

    private fun tapOrdinalAction(kind: StandaloneOrdinal, label: String) {
        val row = hasTestTag(kind.layers)
        val action = hasText(label, substring = false) and hasClickAction()
        compose.onNode(row).performScrollToNode(action)
        compose.onNode(action and hasAnyAncestor(row))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun writeStandaloneCaption(words: String, expectedCurrent: String? = null) {
        val dialog = hasAnyAncestor(isDialog())
        val input = compose.onNode(hasSetTextAction() and dialog).assertIsDisplayed().assertIsEnabled()
        if (expectedCurrent != null) input.assertTextContains(expectedCurrent)
        input.performTextReplacement(words)
        compose.onNode(hasText("Apply", substring = false) and dialog)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun seedOrdinalObjects(kind: StandaloneOrdinal, store: NativeWorkStore, uri: Uri): RegularCheckpoint =
        when (kind) {
            StandaloneOrdinal.SHAPE -> {
                val first = ShapeOverlay(kind = ShapeKind.RECTANGLE)
                val wider = first.copy(width = .56f)
                fun recipe(vararg layers: ShapeOverlay) =
                    originalRegular.copy(creative = CreativeDocument(shapes = layers.toList()))
                val one = recipe(first)
                val wide = recipe(wider)
                val pair = recipe(wider, ShapeOverlay(kind = ShapeKind.ELLIPSE))
                val three = recipe(wider, ShapeOverlay(kind = ShapeKind.ELLIPSE), ShapeOverlay(kind = ShapeKind.LINE))

                tapText("+ Rectangle")
                val rectangle = awaitRegularCheckpoint(store, uri, one, listOf(originalRegular), emptyList(), null)
                tapText("Width")
                compose.onNodeWithContentDescription("Adjust Width", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(wider.width)) }
                val sized = awaitRegularCheckpoint(store, uri, wide, listOf(originalRegular, one),
                    emptyList(), rectangle)
                tapText("+ Ellipse")
                val two = awaitRegularCheckpoint(store, uri, pair, listOf(originalRegular, one, wide),
                    emptyList(), sized)
                tapText("+ Line")
                awaitRegularCheckpoint(store, uri, three, listOf(originalRegular, one, wide, pair), emptyList(), two)
            }
            StandaloneOrdinal.TEXT -> {
                val words = listOf("First caption", "Middle caption", "Last caption")
                lateinit var current: RegularCheckpoint
                for (index in words.indices) {
                    tapOrdinalAction(kind, "+ Add text")
                    writeStandaloneCaption(words[index])
                    current = awaitMountedRegularCheckpoint(store) {
                        it.loaded.state.regular?.document?.creative?.text?.map { layer -> layer.content } ==
                            words.take(index + 1)
                    }
                }
                current
            }
            StandaloneOrdinal.PRIVACY -> {
                val kinds = listOf(PrivacyKind.COLOR_COVER, PrivacyKind.BLUR, PrivacyKind.PIXELATE)
                val additions = listOf("+ Cover", "+ Blur", "+ Pixelate")
                lateinit var current: RegularCheckpoint
                for (index in additions.indices) {
                    tapOrdinalAction(kind, additions[index])
                    current = awaitMountedRegularCheckpoint(store) {
                        it.loaded.state.regular?.document?.privacy?.map { mark -> mark.kind } ==
                            kinds.take(index + 1)
                    }
                }
                current
            }
        }

    private fun seedStandaloneOrdinal(kind: StandaloneOrdinal) {
        val store = NativeWorkStore(target)
        val phaseReceipt = ordinalReceipt(kind)
        assertFalse("Ordinal seed needs a fresh disposable app install", store.hasRecoveryRecord())
        assertFalse(phaseReceipt.exists())
        val seedPid = Process.myPid()
        val uri = createRegularProcessSource()
        var keepSource = false
        try {
            val sourceSha = bytesAt(uri)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(seedPid, Process.myPid()) }
                waitText("Choose Options → New Photo to begin.")
                importStandalonePhoto(uri)
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText(kind.tab, substring = false))
                tapText(kind.tab)
                val top = seedOrdinalObjects(kind, store, uri)
                val topRegular = requireNotNull(top.loaded.state.regular)
                val before = awaitMountedRegularCheckpoint(store) {
                    it.loaded.ref.id == top.loaded.ref.id && it.loaded.state.regular?.document == topRegular.document &&
                        it.loaded.state.regular?.viewport?.selectedObjectIndex == 2
                }
                val state = requireNotNull(before.loaded.state.regular)
                assertEquals(topRegular.copy(viewport = state.viewport), state)
                assertRegularCheckpoint(before, uri, state.document, state.history.undo, emptyList())

                tapOrdinalAction(kind, kind.middle)
                compose.onNodeWithText(kind.middle, substring = false).assertIsDisplayed().assertIsSelected()
                val view = NativeRegularViewport(kind.tool, 1f, 0f, 0f, selectedObjectIndex = 1)
                assertEquals("Mounted ${kind.phase} view after selecting the middle object", view, mountedStandaloneViewport())
                var observed: RegularCheckpoint? = null
                val selected = try {
                    awaitMountedRegularCheckpoint(store) {
                        observed = it
                        it.loaded.ref.revision > before.loaded.ref.revision && it.loaded.state.regular?.viewport == view
                    }
                } catch (failure: ComposeTimeoutException) {
                    val last = observed?.loaded
                    val lastRegular = last?.state?.regular
                    Log.w(STANDALONE_TAG, "${kind.phase}-checkpoint-timeout expected=$view" +
                        " beforeRef=${before.loaded.ref} beforeContentRevision=${state.contentRevision}" +
                        " beforeViewport=${state.viewport} lastRef=${last?.ref}" +
                        " lastContentRevision=${lastRegular?.contentRevision} lastViewport=${lastRegular?.viewport}")
                    throw failure
                }
                assertEquals(before.loaded.ref.id, selected.loaded.ref.id)
                assertEquals(state.copy(viewport = view), selected.loaded.state.regular)
                assertStandaloneSource(uri, sourceSha)
                val expected = JSONObject().put("seedPid", seedPid).put("active", refJson(selected.loaded.ref))
                    .put("fingerprint", fingerprint(selected.loaded.state)).put("sourceUri", uri.toString())
                    .put("sourceSha", sourceSha)
                FileOutputStream(phaseReceipt).use { output ->
                    output.write(expected.toString().toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Log.i(STANDALONE_TAG, "${kind.phase}-seed pid=$seedPid generation=" + selected.loaded.ref.revision +
                    " selectedIndex=1 objects=3 contentRevision=${state.contentRevision}")
            }
            keepSource = true
        } finally {
            if (!keepSource) {
                phaseReceipt.delete()
                standaloneOriginal.delete()
            }
        }
    }

    private fun editRestoredOrdinal(kind: StandaloneOrdinal, document: EditDocument): EditDocument =
        when (kind) {
            StandaloneOrdinal.SHAPE -> {
                val (first, second, third) = document.creative.shapes
                assertEquals(listOf(ShapeKind.RECTANGLE, ShapeKind.ELLIPSE, ShapeKind.LINE),
                    document.creative.shapes.map { it.kind })
                assertNotEquals(first.width, second.width)
                tapOrdinalAction(kind, "Fill")
                document.copy(creative = document.creative.copy(shapes = listOf(first, second.copy(filled = true), third)))
            }
            StandaloneOrdinal.TEXT -> {
                val (first, second, third) = document.creative.text
                assertEquals("Middle caption", second.content)
                tapOrdinalAction(kind, "Edit words")
                val edited = "Recovered middle"
                writeStandaloneCaption(edited, expectedCurrent = second.content)
                document.copy(creative = document.creative.copy(text = listOf(first, second.copy(content = edited), third)))
            }
            StandaloneOrdinal.PRIVACY -> {
                val (first, second, third) = document.privacy
                assertEquals(PrivacyKind.BLUR, second.kind)
                tapOrdinalAction(kind, "Remove")
                // Remove retains the remaining marks in their original order.
                document.copy(privacy = listOf(first, third))
            }
        }

    private fun reopenStandaloneOrdinal(kind: StandaloneOrdinal) {
        val phaseReceipt = ordinalReceipt(kind)
        assertTrue("Run standalone-${kind.phase}-seed before the external force-stop", phaseReceipt.isFile)
        try {
            val expected = JSONObject(phaseReceipt.readText(Charsets.UTF_8))
            val seedPid = expected.getInt("seedPid")
            val pid = Process.myPid()
            assertNotEquals("Standalone ordinal recovery must use a new process", seedPid, pid)
            val uri = Uri.parse(expected.getString("sourceUri"))
            val sourceSha = expected.getString("sourceSha")
            val view = NativeRegularViewport(kind.tool, 1f, 0f, 0f, selectedObjectIndex = 1)
            val start = SystemClock.elapsedRealtime()
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                waitContent(REGULAR_CANVAS)
                val coldHostMs = SystemClock.elapsedRealtime() - start
                assertTrue("Standalone ${kind.phase} recovery exceeded 10 seconds: $coldHostMs", coldHostMs <= 10_000)
                val store = NativeWorkStore(target)
                val restored = requireNotNull(readRegularCheckpoint(store))
                assertEquals(refFrom(expected.getJSONObject("active")), restored.loaded.ref)
                assertEquals(expected.getString("fingerprint"), fingerprint(restored.loaded.state))
                val before = requireNotNull(restored.loaded.state.regular)
                assertEquals(view, before.viewport)
                compose.onNodeWithTag(kind.layers).performScrollToNode(hasText(kind.middle, substring = false))
                compose.onNodeWithText(kind.middle, substring = false).assertIsDisplayed().assertIsSelected()
                assertEquals(view, mountedStandaloneViewport())
                Log.i(STANDALONE_TAG, "${kind.phase}-reopen seedPid=$seedPid pid=$pid coldHostMs=$coldHostMs" +
                    " selectedIndex=1 generation=" + restored.loaded.ref.revision)

                val edit = editRestoredOrdinal(kind, before.document)
                val updated = awaitRegularCheckpoint(store, uri, edit, before.history.undo + before.document,
                    emptyList(), restored)
                assertEquals(before.contentRevision + 1, requireNotNull(updated.loaded.state.regular).contentRevision)
                assertStandaloneSource(uri, sourceSha)
                val proof = if (kind == StandaloneOrdinal.SHAPE) "filledIndex=1 unchangedIndices=0,2"
                    else if (kind == StandaloneOrdinal.TEXT) "editedIndex=1 unchangedIndices=0,2"
                    else "removedIndex=1 survivingOriginalIndices=0,2"
                Log.i(STANDALONE_TAG, "${kind.phase}-proof pid=$pid $proof originalRetained=true")
            }
        } finally {
            phaseReceipt.delete()
            standaloneOriginal.delete()
        }
    }

    private val standaloneDrawReceipt: File
        get() = File(target.filesDir, "r12-standalone-draw-receipt.json")

    private fun standaloneDrawView(eraser: Boolean) = NativeRegularViewport(
        "DRAW", 1f, 0f, 0f,
        draw = NativeRegularDrawState(color = 0xFFFF4F5A.toInt(), thickness = .075f, opacity = .65f, eraser = eraser)
    )

    private fun standaloneDrawPoint(width: Int, height: Int, x: Float, y: Float): Offset {
        val scale = minOf(width / STANDALONE_WIDTH.toFloat(), height / STANDALONE_HEIGHT.toFloat())
        val fittedWidth = STANDALONE_WIDTH * scale
        val fittedHeight = STANDALONE_HEIGHT * scale
        return Offset((width - fittedWidth) / 2f + fittedWidth * x, (height - fittedHeight) / 2f + fittedHeight * y)
    }

    private fun sampleStandaloneDraw(
        canvas: SemanticsNodeInteraction, matches: (List<Int>) -> Boolean
    ): List<Int> {
        var observed = emptyList<Int>()
        compose.waitUntil(15_000) {
            val image = canvas.captureToImage().asAndroidBitmap()
            try {
                observed = listOf(.25f, .65f, .80f).map { x ->
                    val point = standaloneDrawPoint(image.width, image.height, x, .35f)
                    image.getPixel(point.x.toInt(), point.y.toInt())
                }
                matches(observed)
            } finally {
                image.recycle()
            }
        }
        return observed
    }

    private fun seedStandaloneDraw() {
        val store = NativeWorkStore(target)
        assertFalse("Draw seed needs a fresh disposable app install", store.hasRecoveryRecord())
        assertFalse(standaloneDrawReceipt.exists())
        val seedPid = Process.myPid()
        val uri = createRegularProcessSource()
        var keepSource = false
        try {
            val sourceSha = bytesAt(uri)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(seedPid, Process.myPid()) }
                waitText("Choose Options → New Photo to begin.")
                importStandalonePhoto(uri)
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Draw", substring = false))
                tapText("Draw")
                val penView = standaloneDrawView(eraser = false)
                val pen = requireNotNull(penView.draw)
                tapText("Red")
                compose.onNodeWithContentDescription("Adjust Brush thickness", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(pen.thickness)) }
                val actions = compose.onNodeWithTag("regular-draw-actions")
                actions.performScrollToNode(hasText("Opacity", substring = false))
                tapText("Opacity")
                compose.onNodeWithContentDescription("Adjust Brush opacity", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(pen.opacity)) }
                assertEquals(penView, mountedStandaloneViewport())

                val canvas = compose.onNodeWithContentDescription(REGULAR_CANVAS, substring = false)
                canvas.performSemanticsAction(SemanticsActions.OnClick)
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                canvas.performTouchInput {
                    down(standaloneDrawPoint(width, height, .15f, .35f))
                    for (step in 1..24) {
                        moveTo(standaloneDrawPoint(width, height, .15f + .71f * step / 24f, .35f))
                    }
                    up()
                }
                val drawn = awaitMountedRegularCheckpoint(store) {
                    val regular = it.loaded.state.regular
                    regular != null && regular.document.creative.strokes.size == 1 && regular.viewport == penView
                }
                val before = requireNotNull(drawn.loaded.state.regular)
                val stroke = before.document.creative.strokes.single()
                assertFalse(stroke.erase)
                assertEquals(pen.color, stroke.color)
                assertEquals(pen.thickness, stroke.thickness, 0f)
                assertEquals(pen.opacity, stroke.opacity, 0f)
                assertRegularCheckpoint(drawn, uri, before.document, listOf(originalRegular), emptyList())

                canvas.performSemanticsAction(SemanticsActions.OnClick)
                actions.performScrollToNode(hasText("Eraser", substring = false))
                tapText("Eraser")
                compose.onNodeWithText("Eraser", substring = false).assertIsDisplayed().assertIsSelected()
                val eraserView = standaloneDrawView(eraser = true)
                assertEquals(eraserView, mountedStandaloneViewport())
                val selected = awaitMountedRegularCheckpoint(store) {
                    it.loaded.ref.revision > drawn.loaded.ref.revision && it.loaded.state.regular?.viewport == eraserView
                }
                assertEquals(drawn.loaded.ref.id, selected.loaded.ref.id)
                assertEquals(before.copy(viewport = eraserView), selected.loaded.state.regular)
                assertStandaloneSource(uri, sourceSha)
                val expected = JSONObject().put("seedPid", seedPid).put("active", refJson(selected.loaded.ref))
                    .put("fingerprint", fingerprint(selected.loaded.state)).put("sourceUri", uri.toString())
                    .put("sourceSha", sourceSha)
                FileOutputStream(standaloneDrawReceipt).use { output ->
                    output.write(expected.toString().toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Log.i(STANDALONE_TAG, "draw-seed pid=$seedPid generation=" + selected.loaded.ref.revision +
                    " contentRevision=${before.contentRevision} draw=${eraserView.draw}")
            }
            keepSource = true
        } finally {
            if (!keepSource) {
                standaloneDrawReceipt.delete()
                standaloneOriginal.delete()
            }
        }
    }

    private fun reopenStandaloneDraw() {
        assertTrue("Run standalone-draw-seed before the external force-stop", standaloneDrawReceipt.isFile)
        try {
            val expected = JSONObject(standaloneDrawReceipt.readText(Charsets.UTF_8))
            val seedPid = expected.getInt("seedPid")
            val pid = Process.myPid()
            assertNotEquals("Standalone Draw recovery must use a new process", seedPid, pid)
            val uri = Uri.parse(expected.getString("sourceUri"))
            val sourceSha = expected.getString("sourceSha")
            val view = standaloneDrawView(eraser = true)
            val start = SystemClock.elapsedRealtime()
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                waitContent(REGULAR_CANVAS)
                val coldHostMs = SystemClock.elapsedRealtime() - start
                assertTrue("Standalone Draw recovery exceeded 10 seconds: $coldHostMs", coldHostMs <= 10_000)
                val store = NativeWorkStore(target)
                val restored = requireNotNull(readRegularCheckpoint(store))
                assertEquals(refFrom(expected.getJSONObject("active")), restored.loaded.ref)
                assertEquals(expected.getString("fingerprint"), fingerprint(restored.loaded.state))
                val before = requireNotNull(restored.loaded.state.regular)
                assertEquals(view, before.viewport)
                val eraser = requireNotNull(view.draw)
                val actions = compose.onNodeWithTag("regular-draw-actions")
                actions.performScrollToNode(hasText("Eraser", substring = false))
                compose.onNodeWithText("Eraser", substring = false).assertIsDisplayed().assertIsSelected()
                assertEquals(view, mountedStandaloneViewport())
                assertStandaloneSource(uri, sourceSha)
                Log.i(STANDALONE_TAG, "draw-reopen seedPid=$seedPid pid=$pid coldHostMs=$coldHostMs" +
                    " generation=${restored.loaded.ref.revision} draw=$eraser")

                val canvas = compose.onNodeWithContentDescription(REGULAR_CANVAS, substring = false)
                canvas.performSemanticsAction(SemanticsActions.OnClick)
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                fun distance(first: Int, second: Int) = abs(Color.red(first) - Color.red(second)) +
                    abs(Color.green(first) - Color.green(second)) + abs(Color.blue(first) - Color.blue(second))
                val sourcePixels = listOf(standaloneColors[0], standaloneColors[1], standaloneColors[1])
                val ink = sampleStandaloneDraw(canvas) { pixels ->
                    pixels.indices.all { distance(pixels[it], sourcePixels[it]) > 25 }
                }
                canvas.performTouchInput {
                    down(standaloneDrawPoint(width, height, .65f, .22f))
                    for (step in 1..16) {
                        moveTo(standaloneDrawPoint(width, height, .65f, .22f + .27f * step / 16f))
                    }
                    up()
                }
                val erased = awaitMountedRegularCheckpoint(store) {
                    val current = it.loaded.state.regular
                    current != null && it.loaded.ref.revision > restored.loaded.ref.revision &&
                        current.document != before.document &&
                        current.history.undo == before.history.undo + before.document && current.history.redo.isEmpty()
                }
                val after = requireNotNull(erased.loaded.state.regular)
                assertEquals(restored.loaded.ref.id, erased.loaded.ref.id)
                assertEquals(before.ownerId, after.ownerId)
                assertEquals(before.sourceId, after.sourceId)
                assertEquals(before.sourceRevision, after.sourceRevision)
                assertEquals(before.contentRevision + 1, after.contentRevision)
                assertRegularCheckpoint(erased, uri, after.document, before.history.undo + before.document, emptyList())
                val strokes = after.document.creative.strokes
                assertTrue(strokes.isNotEmpty())
                assertTrue(strokes.all {
                    !it.erase && it.color == eraser.color && it.thickness == eraser.thickness && it.opacity == eraser.opacity
                })
                val lineY = before.document.creative.strokes.single().points.first().y
                assertTrue("Erasing must not leave any new vertical paint",
                    strokes.all { stroke -> stroke.points.all { abs(it.y - lineY) <= .002f } })
                assertEquals(before.document.copy(creative = before.document.creative.copy(strokes = strokes)),
                    after.document)
                sampleStandaloneDraw(canvas) { pixels ->
                    distance(pixels[1], sourcePixels[1]) <= 16 &&
                        distance(pixels[0], ink[0]) <= 16 && distance(pixels[2], ink[2]) <= 16
                }
                assertStandaloneSource(uri, sourceSha)
                Log.i(STANDALONE_TAG, "draw-proof pid=$pid erasedCenter=true lateralInkRetained=true" +
                    " historyAdvancedOnce=true originalRetained=true")
            }
        } finally {
            standaloneDrawReceipt.delete()
            standaloneOriginal.delete()
        }
    }

    private fun standaloneStrokeModeView(mode: NativeRegularStrokeMode): NativeRegularViewport {
        val penView = standaloneDrawView(eraser = false)
        return penView.copy(draw = requireNotNull(penView.draw).copy(strokeMode = mode))
    }

    private fun standaloneStrokeModeReceipt(phase: String) = File(target.filesDir, "r12-$phase-receipt.json")

    private fun standaloneStrokeModeControl(mode: NativeRegularStrokeMode): SemanticsNodeInteraction {
        val label = when (mode) {
            NativeRegularStrokeMode.MOVE -> "Move stroke"
            NativeRegularStrokeMode.TRANSFORM -> "Transform stroke"
        }
        val action = hasText(label, substring = false) and hasClickAction()
        compose.onNodeWithTag("regular-draw-actions").performScrollToNode(action)
        return compose.onNode(action).assertIsDisplayed().assertIsEnabled()
    }

    private fun seedStandaloneStrokeMode(mode: NativeRegularStrokeMode) {
        val phase = mode.name.lowercase()
        val phaseReceipt = standaloneStrokeModeReceipt(phase)
        val store = NativeWorkStore(target)
        assertFalse("$phase seed needs a fresh disposable app install", store.hasRecoveryRecord())
        assertFalse(phaseReceipt.exists())
        val seedPid = Process.myPid()
        val uri = createRegularProcessSource()
        var keepSource = false
        try {
            val sourceSha = bytesAt(uri)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(seedPid, Process.myPid()) }
                waitText("Choose Options → New Photo to begin.")
                importStandalonePhoto(uri)
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Draw", substring = false))
                tapText("Draw")
                val penView = standaloneDrawView(eraser = false)
                val pen = requireNotNull(penView.draw)
                tapText("Red")
                compose.onNodeWithContentDescription("Adjust Brush thickness", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(pen.thickness)) }
                compose.onNodeWithTag("regular-draw-actions").performScrollToNode(hasText("Opacity", substring = false))
                tapText("Opacity")
                compose.onNodeWithContentDescription("Adjust Brush opacity", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(pen.opacity)) }
                assertEquals(penView, mountedStandaloneViewport())

                val canvas = compose.onNodeWithContentDescription(REGULAR_CANVAS, substring = false)
                canvas.performSemanticsAction(SemanticsActions.OnClick)
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                fun paintLine(y: Float, count: Int): RegularCheckpoint {
                    canvas.performTouchInput {
                        down(standaloneDrawPoint(width, height, .18f, y))
                        for (step in 1..24) moveTo(standaloneDrawPoint(width, height, .18f + .64f * step / 24f, y))
                        up()
                    }
                    return awaitMountedRegularCheckpoint(store) {
                        val current = it.loaded.state.regular
                        current != null && current.viewport == penView && current.document.creative.strokes.size == count
                    }
                }
                val first = requireNotNull(paintLine(.35f, 1).loaded.state.regular)
                val drawn = paintLine(.78f, 2)
                val before = requireNotNull(drawn.loaded.state.regular)
                assertEquals(first.document.creative.strokes.single(), before.document.creative.strokes.first())
                assertTrue(before.document.creative.strokes.all { stroke ->
                    !stroke.erase && stroke.color == pen.color && stroke.thickness == pen.thickness && stroke.opacity == pen.opacity
                })
                assertRegularCheckpoint(drawn, uri, before.document, listOf(originalRegular, first.document), emptyList())

                canvas.performSemanticsAction(SemanticsActions.OnClick)
                standaloneStrokeModeControl(mode).performTouchInput { click() }
                val view = standaloneStrokeModeView(mode)
                assertEquals(view, mountedStandaloneViewport())
                val selected = awaitMountedRegularCheckpoint(store) {
                    it.loaded.ref.revision > drawn.loaded.ref.revision && it.loaded.state.regular?.viewport == view
                }
                assertEquals(drawn.loaded.ref.id, selected.loaded.ref.id)
                assertEquals(before.copy(viewport = view), selected.loaded.state.regular)
                assertStandaloneSource(uri, sourceSha)
                val expected = JSONObject().put("seedPid", seedPid).put("active", refJson(selected.loaded.ref))
                    .put("fingerprint", fingerprint(selected.loaded.state)).put("sourceUri", uri.toString())
                    .put("sourceSha", sourceSha)
                FileOutputStream(phaseReceipt).use { output ->
                    output.write(expected.toString().toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Log.i(STANDALONE_TAG, "$phase-seed pid=$seedPid generation=" + selected.loaded.ref.revision +
                    " contentRevision=" + before.contentRevision + " draw=" + view.draw)
            }
            keepSource = true
        } finally {
            if (!keepSource) {
                phaseReceipt.delete()
                standaloneOriginal.delete()
            }
        }
    }

    private fun reopenStandaloneStrokeMode(mode: NativeRegularStrokeMode) {
        val phase = mode.name.lowercase()
        val phaseReceipt = standaloneStrokeModeReceipt(phase)
        assertTrue("Run standalone-$phase-seed before the external force-stop", phaseReceipt.isFile)
        try {
            val expected = JSONObject(phaseReceipt.readText(Charsets.UTF_8))
            val seedPid = expected.getInt("seedPid")
            val pid = Process.myPid()
            assertNotEquals("Standalone $phase recovery must use a new process", seedPid, pid)
            val uri = Uri.parse(expected.getString("sourceUri"))
            val sourceSha = expected.getString("sourceSha")
            val view = standaloneStrokeModeView(mode)
            val start = SystemClock.elapsedRealtime()
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                waitContent(REGULAR_CANVAS)
                val coldHostMs = SystemClock.elapsedRealtime() - start
                assertTrue("Standalone $phase recovery exceeded 10 seconds: $coldHostMs", coldHostMs <= 10_000)
                val store = NativeWorkStore(target)
                val restored = requireNotNull(readRegularCheckpoint(store))
                assertEquals(refFrom(expected.getJSONObject("active")), restored.loaded.ref)
                assertEquals(expected.getString("fingerprint"), fingerprint(restored.loaded.state))
                val before = requireNotNull(restored.loaded.state.regular)
                assertEquals(view, before.viewport)
                standaloneStrokeModeControl(mode)
                assertEquals(view, mountedStandaloneViewport())
                assertStandaloneSource(uri, sourceSha)
                Log.i(STANDALONE_TAG, "$phase-reopen seedPid=$seedPid pid=$pid coldHostMs=$coldHostMs" +
                    " generation=" + restored.loaded.ref.revision + " draw=" + view.draw)

                val canvas = compose.onNodeWithContentDescription(REGULAR_CANVAS, substring = false)
                canvas.performSemanticsAction(SemanticsActions.OnClick)
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                val (original, untouched) = before.document.creative.strokes
                val centerX = (original.points.minOf { it.x } + original.points.maxOf { it.x }) / 2f
                val centerY = original.points.first().y
                when (mode) {
                    NativeRegularStrokeMode.MOVE -> canvas.performTouchInput {
                        down(standaloneDrawPoint(width, height, centerX, centerY))
                        moveTo(standaloneDrawPoint(width, height, centerX, centerY + .25f))
                        up()
                    }
                    NativeRegularStrokeMode.TRANSFORM -> {
                        canvas.performTouchInput { click(standaloneDrawPoint(width, height, centerX, centerY)) }
                        compose.onNodeWithTag("regular-ink-size").assertIsDisplayed().assertIsEnabled()
                            .performTextReplacement("50")
                        compose.onNode(hasText("Apply", substring = false) and hasAnyAncestor(isDialog()))
                            .assertIsDisplayed().assertIsEnabled().performClick()
                    }
                }
                val changed = awaitMountedRegularCheckpoint(store) {
                    val current = it.loaded.state.regular
                    current != null && it.loaded.ref.revision > restored.loaded.ref.revision &&
                        current.document != before.document &&
                        current.history.undo == before.history.undo + before.document && current.history.redo.isEmpty()
                }
                val after = requireNotNull(changed.loaded.state.regular)
                assertEquals(restored.loaded.ref.id, changed.loaded.ref.id)
                assertEquals(before.ownerId, after.ownerId)
                assertEquals(before.sourceId, after.sourceId)
                assertEquals(before.sourceRevision, after.sourceRevision)
                assertEquals(before.contentRevision + 1, after.contentRevision)
                assertEquals(view, after.viewport)
                assertRegularCheckpoint(changed, uri, after.document, before.history.undo + before.document, emptyList())
                val strokes = after.document.creative.strokes
                assertEquals(2, strokes.size)
                val edited = strokes.first()
                assertEquals(untouched, strokes.last())
                assertEquals(original, edited.copy(points = original.points, thickness = original.thickness))
                assertEquals(original.points.size, edited.points.size)
                val moved = mode == NativeRegularStrokeMode.MOVE
                assertEquals(original.thickness * (if (moved) 1f else .5f), edited.thickness, .0001f)
                for ((from, to) in original.points.zip(edited.points)) {
                    assertEquals(if (moved) from.x else (from.x + centerX) * .5f, to.x, .002f)
                    assertEquals(if (moved) from.y + .25f else from.y, to.y, .012f)
                }
                assertEquals(before.document.copy(creative = before.document.creative.copy(strokes = strokes)),
                    after.document)
                assertStandaloneSource(uri, sourceSha)
                Log.i(STANDALONE_TAG, "$phase-proof pid=$pid editedFirst=true secondUntouched=true" +
                    " historyAdvancedOnce=true originalRetained=true")
            }
        } finally {
            phaseReceipt.delete()
            standaloneOriginal.delete()
        }
    }

    private enum class StandaloneDevelop(
        val tab: String,
        val view: NativeRegularViewport,
        val chips: List<String>,
        val slider: String,
        val amount: Float
    ) {
        LIGHT("Light", NativeRegularViewport("LIGHT", 1f, 0f, 0f,
            developTarget = NativeRegularDevelopTarget.Slider("Contrast")),
            listOf("Contrast"), "Adjust Contrast", .5f),
        MIX("Mix", NativeRegularViewport("MIXER", 1f, 0f, 0f,
            developTarget = NativeRegularDevelopTarget.Mixer(ColorBand.ORANGE, 1)),
            listOf("Orange", "Saturation"), "Adjust Orange saturation", -1f),
        CURVES("Curves", NativeRegularViewport("CURVES", 1f, 0f, 0f,
            developTarget = NativeRegularDevelopTarget.Curve(CurveChannel.GREEN, 3)),
            listOf("Green", "Highlights"), "Adjust Green • Highlights", .875f),
        CROP("Crop", NativeRegularViewport("CROP", 1f, 0f, 0f,
            cropAdjustment = CropAdjustment.HORIZONTAL_UPRIGHT),
            listOf("Horizontal Upright"), "Adjust Horizontal Upright", -50f),
        PRECISION_CROP("Looks", NativeRegularViewport("LOOKS", 1f, 0f, 0f,
            precisionControl = DevelopControl.HORIZONTAL_UPRIGHT),
            listOf("Horizontal Upright"), "Adjust Horizontal perspective", -.5f),
        FRAME("Frames", NativeRegularViewport("FRAMES", 1f, 0f, 0f,
            frameControl = RegularFrameControl.INSET),
            listOf("Inset"), "Adjust Frame inset", 3f)
    }

    private val standaloneDevelopReceipt: File
        get() = File(target.filesDir, "regular-develop-receipt.json")

    private fun standaloneCropChip(label: String): SemanticsNodeInteraction {
        val row = hasTestTag("crop-transforms")
        val chip = hasText(label, substring = false) and hasClickAction()
        compose.onNode(row).performScrollToNode(chip)
        return compose.onNode(chip and hasAnyAncestor(row)).assertIsDisplayed().assertIsEnabled()
    }

    private fun standaloneFrameChip(label: String): SemanticsNodeInteraction {
        val row = hasTestTag("regular-frame-controls")
        val chip = hasText(label, substring = false) and hasClickAction()
        compose.onNode(row).performScrollToNode(chip)
        return compose.onNode(chip and hasAnyAncestor(row)).assertIsDisplayed().assertIsEnabled()
    }

    private fun precisionCropChip(label: String) = compose.onNode(
        hasText(label, substring = false) and hasClickAction() and
            hasAnyAncestor(hasTestTag("regular-develop-tools"))
    ).performScrollTo().assertIsDisplayed().assertIsEnabled()

    private fun selectStandaloneDevelop(mode: StandaloneDevelop) {
        if (mode == StandaloneDevelop.PRECISION_CROP) {
            precisionCropChip(mode.chips.single()).performClick().assertIsSelected()
            return
        }
        if (mode == StandaloneDevelop.FRAME) {
            standaloneFrameChip(mode.chips.single()).performClick().assertIsSelected()
            return
        }
        compose.onNodeWithTag("photo-tools").performScrollToNode(hasText(mode.tab, substring = false))
        tapText(mode.tab)
        if (mode == StandaloneDevelop.CROP) standaloneCropChip(mode.chips.single()).performClick()
        else mode.chips.forEach(::tapText)
    }

    private fun assertStandaloneDevelopSource(mode: StandaloneDevelop, uri: Uri, expectedSha: String) {
        if (mode != StandaloneDevelop.PRECISION_CROP) {
            assertStandaloneSource(uri, expectedSha)
            return
        }
        val bytes = requireNotNull(target.contentResolver.openInputStream(uri)).use { it.readBytes() }
        assertEquals("Imported precision source bytes must remain unchanged", expectedSha, sha(bytes))
        val png = PrecisionPng16.read(bytes.inputStream())
        assertEquals(5, png.info.width)
        assertEquals(5, png.info.height)
        assertFalse(png.info.hasAlpha)
        assertEquals(PrecisionTiff16.ColorSpace.SRGB, png.info.colorSpace)
        val row = FloatArray(15)
        for (y in 0 until 5) {
            png.writeLinearSrgbRow(y, row)
            for (x in 0 until 5) {
                val offset = x * 3
                assertEquals(.2f + x * .1f, row[offset], .00008f)
                assertEquals(.3f + y * .1f, row[offset + 1], .00008f)
                assertEquals(.45f, row[offset + 2], .00008f)
            }
        }
    }

    private fun acknowledgeStandaloneDevelop(
        store: NativeWorkStore,
        prior: RegularCheckpoint,
        mode: StandaloneDevelop,
        uri: Uri,
        sourceSha: String
    ) {
        selectStandaloneDevelop(mode)
        assertEquals(mode.view, mountedStandaloneViewport())
        val before = requireNotNull(prior.loaded.state.regular)
        val selected = awaitMountedRegularCheckpoint(store) {
            it.loaded.ref.revision > prior.loaded.ref.revision && it.loaded.state.regular?.viewport == mode.view
        }
        assertEquals(prior.loaded.ref.id, selected.loaded.ref.id)
        assertEquals(before.copy(viewport = mode.view), selected.loaded.state.regular)
        assertStandaloneDevelopSource(mode, uri, sourceSha)

        val pid = Process.myPid()
        val expected = JSONObject().put("pid", pid).put("mode", mode.name)
            .put("active", refJson(selected.loaded.ref)).put("fingerprint", fingerprint(selected.loaded.state))
            .put("sourceUri", uri.toString()).put("sourceSha", sourceSha)
        FileOutputStream(standaloneDevelopReceipt).use { output ->
            output.write(expected.toString().toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        Log.i(STANDALONE_TAG, "develop-selected mode=${mode.name} pid=$pid generation=${selected.loaded.ref.revision}")
    }

    private fun seedStandaloneDevelop(mode: StandaloneDevelop = StandaloneDevelop.LIGHT) {
        val store = NativeWorkStore(target)
        assertFalse(standaloneDevelopReceipt.exists())
        val precisionPng = mode == StandaloneDevelop.PRECISION_CROP
        val uri = createRegularProcessSource(precisionPng)
        var keepSource = false
        try {
            val sourceSha = bytesAt(uri)
            ActivityScenario.launch(MainActivity::class.java).use {
                waitText("Choose Options → New Photo to begin.")
                importStandalonePhoto(uri, precisionPng)
                val changed = if (precisionPng) {
                    val exposure = hasContentDescription("Adjust Exposure", substring = false) and isEnabled()
                    compose.waitUntil(10_000) { compose.onAllNodes(exposure).fetchSemanticsNodes().size == 1 }
                    precisionCropChip("Upright").performClick().assertIsSelected()
                    compose.onNodeWithContentDescription("Adjust Vertical perspective", substring = false)
                        .assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.25f)) }
                    val document = originalRegular.copy(precisionPerspective = RegularPerspectiveEdits(vertical = .25f))
                    val vertical = awaitMountedRegularCheckpoint(store) { checkpoint ->
                        val state = checkpoint.loaded.state.regular
                        state != null && state.document == document &&
                            state.viewport?.precisionControl == DevelopControl.UPRIGHT
                    }
                    assertRegularCheckpoint(vertical, uri, document, listOf(originalRegular), emptyList())
                    val regular = requireNotNull(vertical.loaded.state.regular)
                    assertEquals(RegularPrecisionFormat.PNG16, regular.precisionFormat)
                    assertEquals(RegularPrecisionSource.Identity(sourceSha, standaloneOriginal.length(), 5, 5),
                        regular.precision)
                    vertical
                } else if (mode == StandaloneDevelop.CROP) {
                    compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Crop", substring = false))
                    tapText("Crop")
                    standaloneCropChip("Vertical Upright").performClick()
                    compose.onNodeWithContentDescription("Adjust Vertical Upright", substring = false)
                        .assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(25f)) }
                    awaitMountedRegularCheckpoint(store) { checkpoint ->
                        checkpoint.loaded.state.regular?.document?.verticalUpright == .25f
                    }
                } else if (mode == StandaloneDevelop.FRAME) {
                    compose.onNodeWithTag("photo-tools").performScrollToNode(hasText(mode.tab, substring = false))
                    tapText(mode.tab)
                    standaloneFrameChip("+ Add frame").performClick()
                    standaloneFrameChip("Width").assertIsSelected()
                    compose.onNodeWithContentDescription("Adjust Frame width", substring = false)
                        .assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(8f)) }
                    val added = originalRegular.copy(creative = originalRegular.creative.copy(frame = RegularFrame()))
                    val wider = added.copy(creative = added.creative.copy(frame = RegularFrame(width = .08f)))
                    val width = awaitMountedRegularCheckpoint(store) { checkpoint ->
                        val state = checkpoint.loaded.state.regular
                        state != null && state.document == wider && state.viewport == mode.view.copy(frameControl = null)
                    }
                    assertRegularCheckpoint(width, uri, wider, listOf(originalRegular, added), emptyList())
                    width
                } else {
                    compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Light", substring = false))
                    tapText("Light")
                    standaloneExposure().assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.25f)) }
                    awaitMountedRegularCheckpoint(store) { checkpoint ->
                        checkpoint.loaded.state.regular?.document?.grade?.exposure == .25f
                    }
                }
                acknowledgeStandaloneDevelop(store, changed, mode, uri, sourceSha)
            }
            keepSource = true
        } finally {
            if (!keepSource) {
                standaloneDevelopReceipt.delete()
                standaloneOriginal.delete()
            }
        }
    }

    private fun reopenStandaloneDevelop(mode: StandaloneDevelop, next: StandaloneDevelop?) {
        assertTrue(standaloneDevelopReceipt.isFile)
        var keepSource = false
        try {
            val expected = JSONObject(standaloneDevelopReceipt.readText(Charsets.UTF_8))
            val previousPid = expected.getInt("pid")
            val pid = Process.myPid()
            assertNotEquals("Develop ${mode.name} requires a new process", previousPid, pid)
            assertEquals(mode.name, expected.getString("mode"))
            val uri = Uri.parse(expected.getString("sourceUri"))
            val sourceSha = expected.getString("sourceSha")
            val start = SystemClock.elapsedRealtime()
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                waitContent(REGULAR_CANVAS)
                val coldHostMs = SystemClock.elapsedRealtime() - start
                assertTrue("Develop ${mode.name} exceeded 10 seconds: $coldHostMs", coldHostMs <= 10_000)
                val store = NativeWorkStore(target)
                val restored = requireNotNull(readRegularCheckpoint(store))
                assertEquals(refFrom(expected.getJSONObject("active")), restored.loaded.ref)
                assertEquals(expected.getString("fingerprint"), fingerprint(restored.loaded.state))
                val before = requireNotNull(restored.loaded.state.regular)
                assertEquals(mode.view, before.viewport)
                assertEquals(mode.view, mountedStandaloneViewport())
                if (mode == StandaloneDevelop.CROP) {
                    standaloneCropChip(mode.chips.single()).assertIsSelected()
                } else if (mode == StandaloneDevelop.FRAME) {
                    standaloneFrameChip(mode.chips.single()).assertIsSelected()
                } else if (mode != StandaloneDevelop.PRECISION_CROP) {
                    mode.chips.forEach { chip ->
                        compose.onNode(hasText(chip, substring = false) and isSelected())
                            .assertIsDisplayed().assertIsSelected()
                    }
                }
                val slider = compose.onNodeWithContentDescription(mode.slider, substring = false)
                    .assertIsDisplayed().assertIsEnabled()

                val grade = before.document.grade
                val document = when (mode) {
                    StandaloneDevelop.LIGHT -> before.document.copy(grade = grade.copy(contrast = mode.amount))
                    StandaloneDevelop.MIX -> before.document.copy(grade = grade.copy(
                        colorMix = grade.colorMix.mapIndexed { index, mix ->
                            if (index == ColorBand.ORANGE.ordinal) mix.copy(saturation = mode.amount) else mix
                        }
                    ))
                    StandaloneDevelop.CURVES -> before.document.copy(
                        grade = grade.copy(greenCurve = grade.greenCurve.change(3, mode.amount))
                    )
                    StandaloneDevelop.CROP -> before.document.copy(horizontalUpright = mode.amount / 100f)
                    StandaloneDevelop.PRECISION_CROP -> {
                        assertEquals(RegularPerspectiveEdits(vertical = .25f), before.document.precisionPerspective)
                        before.document.copy(precisionPerspective =
                            before.document.precisionPerspective.copy(horizontal = mode.amount))
                    }
                    StandaloneDevelop.FRAME -> {
                        val creative = before.document.creative
                        val frame = requireNotNull(creative.frame)
                        assertEquals(RegularFrame(width = .08f), frame)
                        before.document.copy(creative = creative.copy(frame = frame.copy(inset = mode.amount / 100f)))
                    }
                }
                assertNotEquals(before.document, document)
                slider.performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(mode.amount)) }
                val changed = awaitMountedRegularCheckpoint(store) {
                    val state = it.loaded.state.regular
                    state != null && state.document == document && state.contentRevision > before.contentRevision
                }
                assertEquals(restored.loaded.ref.id, changed.loaded.ref.id)
                val undo = before.history.undo + before.document
                assertEquals(before.copy(contentRevision = before.contentRevision + 1, document = document,
                    history = EditHistory(undo, emptyList())), changed.loaded.state.regular)
                assertRegularCheckpoint(changed, uri, document, undo, emptyList())
                assertStandaloneDevelopSource(mode, uri, sourceSha)
                Log.i(STANDALONE_TAG, "develop-reopen mode=${mode.name} seedPid=$previousPid pid=$pid" +
                    " coldHostMs=$coldHostMs generation=${changed.loaded.ref.revision} historyAdvancedOnce=true")
                if (next != null) acknowledgeStandaloneDevelop(store, changed, next, uri, sourceSha)
            }
            keepSource = next != null
        } finally {
            if (!keepSource) {
                standaloneDevelopReceipt.delete()
                standaloneOriginal.delete()
            }
        }
    }

    private val heldGestureReceipt: File
        get() = File(target.filesDir, "regular-held-gesture-receipt.json")

    private fun seedStandaloneHeldGesture() {
        val store = NativeWorkStore(target)
        assertFalse("Held gesture seed needs a fresh disposable app install", store.hasRecoveryRecord())
        assertFalse(heldGestureReceipt.exists())
        val seedPid = Process.myPid()
        val uri = createRegularProcessSource()
        try {
            val sourceSha = bytesAt(uri)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(seedPid, Process.myPid()) }
                waitText("Choose Options → New Photo to begin.")
                importStandalonePhoto(uri)
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Crop", substring = false))
                tapText("Crop")
                tapStandaloneTransform("Flip horizontal")
                val flipped = awaitRegularCheckpoint(store, uri, horizontalRegular,
                    undo = listOf(originalRegular), redo = emptyList(), previous = null)
                waitStandalonePixels(horizontal = true, vertical = false)
                assertStandaloneSource(uri, sourceSha)

                val mode = StandaloneDevelop.LIGHT
                selectStandaloneDevelop(mode)
                val before = awaitMountedRegularCheckpoint(store) {
                    it.loaded.ref.revision > flipped.loaded.ref.revision && it.loaded.state.regular?.viewport == mode.view
                }
                assertEquals(flipped.loaded.ref.id, before.loaded.ref.id)
                assertEquals(requireNotNull(flipped.loaded.state.regular).copy(viewport = mode.view),
                    before.loaded.state.regular)
                assertEquals(mode.view, mountedStandaloneViewport())
                assertRegularCheckpoint(before, uri, horizontalRegular, listOf(originalRegular), emptyList())
                val slider = compose.onNodeWithContentDescription(mode.slider, substring = false)
                assertEquals(0f, mountedContrast(slider), 0f)

                // Leave the touch down on purpose. ActivityScenario stays mounted until the external stop.
                slider.performTouchInput {
                    down(center)
                    moveTo(Offset(width * .86f, center.y))
                }
                compose.waitUntil(10_000) { mountedContrast(slider) >= .35f }
                val held = mountedContrast(slider)
                assertContrastReadout(held)

                val during = requireNotNull(readRegularCheckpoint(store))
                assertEquals("A held Contrast drag must leave the acknowledged catalog alone", before.catalog, during.catalog)
                assertEquals(before.loaded.ref, during.loaded.ref)
                assertEquals("The live Contrast value must not replace committed work", before.loaded.state, during.loaded.state)
                assertEquals(mode.view, mountedStandaloneViewport())
                assertStandaloneSource(uri, sourceSha)
                assertEquals(held, mountedContrast(slider), 0f)

                val receipt = JSONObject().put("phase", "contrast-held").put("seedPid", seedPid)
                    .put("catalogRevision", during.catalog.revision).put("active", refJson(during.loaded.ref))
                    .put("fingerprint", fingerprint(during.loaded.state)).put("sourceUri", uri.toString())
                    .put("sourceSha", sourceSha).put("heldContrast", held.toDouble())
                FileOutputStream(heldGestureReceipt).use {
                    it.write(receipt.toString().toByteArray(Charsets.UTF_8))
                    it.fd.sync()
                }
                Log.i(STANDALONE_TAG, "regular-gesture-held pid=$seedPid generation=${during.loaded.ref.revision}" +
                    " contrast=$held committedContrast=0.0 pointerUp=false")
                CountDownLatch(1).await(120, TimeUnit.SECONDS)
                throw AssertionError("The external controller did not stop the live held-gesture seed.")
            }
        } finally {
            heldGestureReceipt.delete()
            standaloneOriginal.delete()
        }
    }

    private fun reopenStandaloneHeldGesture() {
        assertTrue("Run regular-held-gesture-seed and stop its live PID first", heldGestureReceipt.isFile)
        try {
            val receipt = JSONObject(heldGestureReceipt.readText(Charsets.UTF_8))
            assertEquals("contrast-held", receipt.getString("phase"))
            val seedPid = receipt.getInt("seedPid")
            val pid = Process.myPid()
            assertNotEquals("Held gesture recovery requires a new PID", seedPid, pid)
            val held = receipt.getDouble("heldContrast").toFloat()
            assertTrue(held >= .35f)
            val uri = Uri.parse(receipt.getString("sourceUri"))
            val sourceSha = receipt.getString("sourceSha")
            val mode = StandaloneDevelop.LIGHT
            val store = NativeWorkStore(target)

            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { assertEquals(pid, Process.myPid()) }
                waitContent(REGULAR_CANVAS)
                compose.waitUntil(10_000) { mountedStandaloneViewport() == mode.view }
                compose.onNodeWithText("Photo ▾", substring = false).assertIsDisplayed()
                val restored = requireNotNull(readRegularCheckpoint(store))
                assertEquals(receipt.getLong("catalogRevision"), restored.catalog.revision)
                assertEquals(refFrom(receipt.getJSONObject("active")), restored.loaded.ref)
                assertEquals(receipt.getString("fingerprint"), fingerprint(restored.loaded.state))
                val before = requireNotNull(restored.loaded.state.regular)
                assertEquals(mode.view, before.viewport)
                assertRegularCheckpoint(restored, uri, horizontalRegular, listOf(originalRegular), emptyList())
                assertStandaloneSource(uri, sourceSha)
                waitStandalonePixels(horizontal = true, vertical = false)

                // No tool or control is selected after restart. The visible slider must be the restored Contrast target.
                compose.onNode(hasText("Contrast", substring = false) and isSelected()).assertIsDisplayed()
                val slider = compose.onNodeWithContentDescription(mode.slider, substring = false)
                assertEquals(0f, mountedContrast(slider), 0f)
                assertContrastReadout(0f)
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()

                slider.performTouchInput {
                    down(center)
                    moveTo(Offset(width * .18f, center.y))
                    up()
                }
                compose.waitUntil(10_000) { mountedContrast(slider) <= -.35f }
                val fresh = mountedContrast(slider)
                assertContrastReadout(fresh)
                val edited = horizontalRegular.copy(grade = horizontalRegular.grade.copy(contrast = fresh))
                val changed = awaitRegularCheckpoint(store, uri, edited,
                    undo = listOf(originalRegular, horizontalRegular), redo = emptyList(), previous = restored)
                val changedState = requireNotNull(changed.loaded.state.regular)
                assertEquals(before.copy(document = edited, contentRevision = before.contentRevision + 1,
                    history = EditHistory(listOf(originalRegular, horizontalRegular), emptyList())), changedState)

                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                    .performTouchInput { click(center) }
                val undone = awaitRegularCheckpoint(store, uri, horizontalRegular,
                    undo = listOf(originalRegular), redo = listOf(edited), previous = changed)
                assertEquals(changedState.copy(document = horizontalRegular,
                    contentRevision = changedState.contentRevision + 1,
                    history = EditHistory(listOf(originalRegular), listOf(edited))), undone.loaded.state.regular)
                assertEquals(0f, mountedContrast(slider), 0f)
                assertStandaloneSource(uri, sourceSha)
                Log.i(STANDALONE_TAG, "regular-gesture-reopen seedPid=$seedPid pid=$pid heldContrast=$held" +
                    " committedContrastRestored=true pixelsRetained=true freshContrast=$fresh oneUndo=true")
            }
        } finally {
            heldGestureReceipt.delete()
            standaloneOriginal.delete()
        }
    }

    private val releasedContrastReceipt: File
        get() = File(target.filesDir, "regular-released-contrast-receipt.json")
    private val releasedContrastReopenProof: File
        get() = File(target.filesDir, "regular-released-contrast-reopen-proof.json")
    private val releasedContrastCallbackExit: File
        get() = File(target.filesDir, "regular-released-contrast-callback-exit.json")

    private fun seedStandaloneReleasedContrast() {
        val store = NativeWorkStore(target)
        check(!store.hasRecoveryRecord()) { "Released Contrast needs a fresh standalone owner" }
        check(!releasedContrastReceipt.exists() && !releasedContrastReopenProof.exists())
        assertNoReleasedContrastCallbackExit()
        check(StandaloneRegularCheckpointProbe.beforePublish == null)
        val seedPid = Process.myPid()
        val uid = Process.myUid()
        assertTrue(seedPid > 0 && uid > 0)
        assertEquals(target.applicationInfo.uid, uid)
        val uri = createRegularProcessSource()
        val sourceSha = bytesAt(uri)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { assertEquals(seedPid, Process.myPid()) }
            waitText("Choose Options → New Photo to begin.")
            importStandalonePhoto(uri)
            compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Crop", substring = false))
            tapText("Crop")
            tapStandaloneTransform("Flip horizontal")
            val flipped = awaitRegularCheckpoint(store, uri, horizontalRegular,
                undo = listOf(originalRegular), redo = emptyList(), previous = null)
            waitStandalonePixels(horizontal = true, vertical = false)
            assertStandaloneSource(uri, sourceSha)
            val named = saved(ProjectStore.saveNamed(target, ProjectSaveIntent.Create("S03 Contrast prior"),
                uri, horizontalRegular))

            val mode = StandaloneDevelop.LIGHT
            selectStandaloneDevelop(mode)
            val selected = awaitMountedRegularCheckpoint(store) {
                it.loaded.ref.revision > flipped.loaded.ref.revision && it.loaded.state.regular?.viewport == mode.view
            }
            assertEquals(flipped.loaded.ref.id, selected.loaded.ref.id)
            assertEquals(requireNotNull(flipped.loaded.state.regular).copy(viewport = mode.view),
                selected.loaded.state.regular)
            val slider = compose.onNodeWithContentDescription(mode.slider, substring = false)
            assertEquals(0f, mountedContrast(slider), 0f)
            slider.performTouchInput {
                down(center)
                moveTo(Offset(width * .68f, center.y))
                up()
            }
            compose.waitUntil(10_000) { mountedContrast(slider) > .15f }
            val committedContrast = mountedContrast(slider)
            assertTrue(committedContrast in .15f..0.60f)
            assertContrastReadout(committedContrast)
            val committedDocument = horizontalRegular.copy(grade = horizontalRegular.grade.copy(contrast = committedContrast))
            val committedUndo = listOf(originalRegular, horizontalRegular)
            val before = awaitRegularCheckpoint(store, uri, committedDocument, committedUndo, emptyList(), selected)
            val prior = requireNotNull(before.loaded.state.regular)
            assertEquals(mode.view, prior.viewport)
            assertEquals(mode.view, mountedStandaloneViewport())
            val raw = releasedContrastRaw(before.loaded.ref, named, sourceSha)

            val pending = AtomicReference<Pair<NativeWorkRef, NativeWorkState>?>()
            val callbackExiting = AtomicBoolean(false)
            val callbackExited = CountDownLatch(1)
            val exitReceiptFailure = AtomicReference<Throwable?>()
            fun prematureExit(): AssertionError {
                val failure = AssertionError("The released-Contrast callback exited before external stop of PID " + seedPid)
                exitReceiptFailure.get()?.let(failure::addSuppressed)
                return failure
            }
            fun assertOutstandingCallback() {
                if (callbackExiting.get() || callbackExited.count == 0L) throw prematureExit()
                assertNoReleasedContrastCallbackExit()
            }
            val ownerHook: suspend (NativeWorkRef, NativeWorkState) -> Unit = { expected, prepared ->
                val contrast = prepared.regular?.document?.grade?.contrast
                if (expected == before.loaded.ref && contrast != null && contrast >= committedContrast + .20f) {
                    val exactDocument = committedDocument.copy(grade = committedDocument.grade.copy(contrast = contrast))
                    val exactCandidate = before.loaded.state.copy(regular = prior.copy(
                        document = exactDocument, contentRevision = prior.contentRevision + 1,
                        history = EditHistory(committedUndo + committedDocument, emptyList())))
                    if (prepared == exactCandidate && pending.compareAndSet(null, expected to prepared)) {
                        try {
                            awaitCancellation()
                        } finally {
                            callbackExiting.set(true)
                            try {
                                // Keep the callback in its exit path until the host can observe a part or settled witness.
                                val exit = JSONObject().put("protocolVersion", 1).put("seedPid", seedPid)
                                    .put("uid", uid).put("active", refJson(expected)).put("reason", "callback-exited")
                                publishReleasedContrastReceipt(releasedContrastCallbackExit, exit)
                            } catch (failure: Throwable) {
                                exitReceiptFailure.set(failure)
                            } finally {
                                callbackExited.countDown()
                            }
                        }
                    }
                }
            }
            StandaloneRegularCheckpointProbe.beforePublish = ownerHook
            try {
                // The full physical gesture returns before the prepublication marker is written.
                slider.performTouchInput {
                    down(center)
                    moveTo(Offset(width * .88f, center.y))
                    up()
                }
                compose.waitUntil("released Contrast reached the prepared checkpoint", 10_000) {
                    pending.get() != null || callbackExited.count == 0L
                }
                assertOutstandingCallback()
                val releasedContrast = mountedContrast(slider)
                assertTrue(releasedContrast >= committedContrast + .20f)
                assertContrastReadout(releasedContrast)
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()
                assertEquals(mode.view, mountedStandaloneViewport())
                val (expectedActive, prepared) = requireNotNull(pending.get())
                assertEquals(before.loaded.ref, expectedActive)
                val released = requireNotNull(prepared.regular)
                val releasedDocument = committedDocument.copy(
                    grade = committedDocument.grade.copy(contrast = releasedContrast))
                assertEquals(before.loaded.state.copy(regular = prior.copy(
                    document = releasedDocument, contentRevision = prior.contentRevision + 1,
                    history = EditHistory(committedUndo + committedDocument, emptyList()))), prepared)
                assertRawReleasedContrast(raw, releasedContrastRaw(before.loaded.ref, named, sourceSha))
                assertStandaloneSource(uri, sourceSha)

                val marker = JSONObject().put("protocolVersion", 1).put("seedPid", seedPid).put("uid", uid)
                    .put("callbackInFlight", true).put("sourceUri", uri.toString()).put("sourceSha", sourceSha)
                    .put("catalogRevision", before.catalog.revision).put("active", refJson(before.loaded.ref))
                    .put("named", JSONObject().put("id", named.id).put("name", named.name).put("version", named.version))
                    .put("fingerprint", fingerprint(before.loaded.state))
                    .put("committedContrast", committedContrast.toDouble())
                    .put("releasedContrast", releasedContrast.toDouble())
                    .put("committedContentRevision", prior.contentRevision)
                    .put("releasedContentRevision", released.contentRevision)
                    .put("raw", JSONObject(raw))
                assertOutstandingCallback()
                publishReleasedContrastReceipt(releasedContrastReceipt, marker)
                assertOutstandingCallback()
                Log.i(STANDALONE_TAG, "regular-contrast-released pid=" + seedPid +
                    " uid=" + uid + " pointerUp=true prepared=true callbackInFlight=true catalogUnchanged=true")
                if (callbackExited.await(120, TimeUnit.SECONDS)) throw prematureExit()
                assertOutstandingCallback()
                throw AssertionError("The external controller did not stop the outstanding released-Contrast seed.")
            } finally {
                if (StandaloneRegularCheckpointProbe.beforePublish === ownerHook) {
                    StandaloneRegularCheckpointProbe.beforePublish = null
                }
            }
        }
    }

    private fun reopenStandaloneReleasedContrast() {
        check(StandaloneRegularCheckpointProbe.beforePublish == null)
        check(!releasedContrastReopenProof.exists())
        assertNoReleasedContrastCallbackExit()
        val seedPart = File(target.filesDir, "." + releasedContrastReceipt.name + ".part")
        assertTrue(Files.notExists(seedPart.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        val marker = readReleasedContrastRaw(releasedContrastReceipt, 32_768)
        val seed = JSONObject(marker.toString(Charsets.UTF_8))
        assertEquals(1, seed.getInt("protocolVersion"))
        assertEquals(true, seed.get("callbackInFlight"))
        val seedPid = seed.getInt("seedPid")
        val pid = Process.myPid()
        val uid = Process.myUid()
        assertTrue(seedPid > 0 && pid > 0)
        assertNotEquals("Released Contrast recovery requires a fresh PID", seedPid, pid)
        assertEquals(target.applicationInfo.uid, uid)
        assertEquals(seed.getInt("uid"), uid)
        val active = refFrom(seed.getJSONObject("active"))
        val named = namedFrom(seed.getJSONObject("named"), ProjectKind.PHOTO)
        assertEquals("S03 Contrast prior", named.name)
        val uri = Uri.parse(seed.getString("sourceUri"))
        assertEquals(FileProvider.getUriForFile(target, target.packageName + ".hdrmerge", standaloneOriginal), uri)
        val sourceSha = seed.getString("sourceSha")
        val committedContrast = seed.getDouble("committedContrast").toFloat()
        val released = seed.getDouble("releasedContrast").toFloat()
        assertTrue(committedContrast in .15f..0.60f && released >= committedContrast + .20f && released <= 1f)
        val revision = seed.getLong("committedContentRevision")
        assertEquals(revision + 1, seed.getLong("releasedContentRevision"))
        val recorded = seed.getJSONObject("raw")
        val raw = recorded.keys().asSequence().associateWith(recorded::getString)
        assertRawReleasedContrast(raw, releasedContrastRaw(active, named, sourceSha))
        assertStandaloneSource(uri, sourceSha)

        val mode = StandaloneDevelop.LIGHT
        val committed = horizontalRegular.copy(grade = horizontalRegular.grade.copy(contrast = committedContrast))
        val priorUndo = listOf(originalRegular, horizontalRegular)
        val store = NativeWorkStore(target)
        val proof = ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { assertEquals(pid, Process.myPid()) }
            waitContent(REGULAR_CANVAS)
            compose.waitUntil(10_000) { mountedStandaloneViewport() == mode.view }
            compose.onNode(hasText("Contrast", substring = false) and isSelected()).assertIsDisplayed()
            val slider = compose.onNodeWithContentDescription(mode.slider, substring = false)
            assertEquals(committedContrast, mountedContrast(slider), 0f)
            assertContrastReadout(committedContrast)
            assertRawReleasedContrast(raw, releasedContrastRaw(active, named, sourceSha))
            val restored = requireNotNull(readRegularCheckpoint(store))
            val prior = requireNotNull(restored.loaded.state.regular)
            assertEquals(seed.getLong("catalogRevision"), restored.catalog.revision)
            assertEquals(active, restored.loaded.ref)
            assertEquals(seed.getString("fingerprint"), fingerprint(restored.loaded.state))
            assertEquals(revision, prior.contentRevision)
            assertEquals(mode.view, prior.viewport)
            assertRegularCheckpoint(restored, uri, committed, priorUndo, emptyList())
            val undo = compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
            compose.onNodeWithContentDescription("Redo", substring = false).assertIsNotEnabled()

            // Continue directly on the restored control, then Undo the one newly acknowledged edit.
            slider.performTouchInput {
                down(center)
                moveTo(Offset(width * .18f, center.y))
                up()
            }
            compose.waitUntil(10_000) { mountedContrast(slider) <= -.35f }
            val freshContrast = mountedContrast(slider)
            assertContrastReadout(freshContrast)
            val editedDocument = committed.copy(grade = committed.grade.copy(contrast = freshContrast))
            val edited = awaitRegularCheckpoint(store, uri, editedDocument, priorUndo + committed, emptyList(), restored)
            val changed = requireNotNull(edited.loaded.state.regular)
            assertEquals(prior.copy(document = editedDocument, contentRevision = revision + 1,
                history = EditHistory(priorUndo + committed, emptyList())), changed)

            undo.assertIsEnabled().performTouchInput { click(center) }
            val undone = awaitRegularCheckpoint(store, uri, committed, priorUndo, listOf(editedDocument), edited)
            val returned = requireNotNull(undone.loaded.state.regular)
            assertEquals(prior.copy(contentRevision = revision + 2, history = EditHistory(priorUndo, listOf(editedDocument))),
                returned)
            compose.onNode(hasText("Contrast", substring = false) and isSelected()).assertIsDisplayed()
            assertEquals(committedContrast, mountedContrast(slider), 0f)
            assertContrastReadout(committedContrast)
            assertStandaloneSource(uri, sourceSha)
            JSONObject().put("protocolVersion", 1).put("seedSha256", sha(marker))
                .put("seedPid", seedPid).put("pid", pid).put("uid", uid)
                .put("restoredContrast", committedContrast.toDouble()).put("freshContrast", freshContrast.toDouble())
                .put("restored", refJson(restored.loaded.ref)).put("edited", refJson(edited.loaded.ref))
                .put("undone", refJson(undone.loaded.ref)).put("restoredContentRevision", prior.contentRevision)
                .put("editedContentRevision", changed.contentRevision).put("undoneContentRevision", returned.contentRevision)
        }
        assertArrayEquals(marker, readReleasedContrastRaw(releasedContrastReceipt, 32_768))
        assertNoReleasedContrastCallbackExit()
        val namedAndSource = raw.filterKeys { !it.startsWith("native-work-v1/") }
        val afterNamedAndSource = linkedMapOf<String, String>()
        captureReleasedContrastNamed(named, afterNamedAndSource)
        val source = readReleasedContrastRaw(standaloneOriginal, 256 * 1024L)
        assertEquals(sourceSha, sha(source))
        afterNamedAndSource[standaloneOriginal.relativeTo(target.filesDir).invariantSeparatorsPath] = sha(source)
        assertRawReleasedContrast(namedAndSource, afterNamedAndSource)
        assertStandaloneSource(uri, sourceSha)
        publishReleasedContrastReceipt(releasedContrastReopenProof, proof)
    }

    private fun releasedContrastRaw(
        ref: NativeWorkRef, named: NamedProjectRef, sourceSha: String
    ): Map<String, String> {
        val captured = linkedMapOf<String, String>()
        val files = NativeWorkFiles(target)
        val catalog = captureReleasedContrastFile(files.catalog, NativeWorkFiles.MAX_INDEX_BYTES, captured)
        val row = JSONObject(catalog.toString(Charsets.UTF_8)).getJSONObject("active")
        assertEquals(ref, refFrom(row))
        assertEquals(NativeWorkMode.REGULAR.name, row.getString("mode"))
        val manifestSha = row.getString("manifest")
        assertTrue(Regex("[0-9a-f]{64}").matches(manifestSha))
        val body = captureReleasedContrastFile(files.manifest(manifestSha), NativeWorkFiles.MAX_INDEX_BYTES, captured)
        assertEquals(manifestSha, sha(body))
        val manifest = JSONObject(body.toString(Charsets.UTF_8))
        assertEquals(0, manifest.getJSONArray("derivatives").length())
        val records = manifest.getJSONArray("records")
        assertTrue(records.length() > 0)
        for (index in 0 until records.length()) {
            val digest = records.getString(index)
            assertTrue(Regex("[0-9a-f]{64}").matches(digest))
            val record = captureReleasedContrastFile(files.record(digest), NativeWorkFiles.MAX_PRO_BYTES, captured)
            assertEquals(digest, sha(record))
        }
        captureReleasedContrastNamed(named, captured)
        val source = captureReleasedContrastFile(standaloneOriginal, 256 * 1024L, captured)
        assertEquals(sourceSha, sha(source))
        return captured
    }

    private fun captureReleasedContrastNamed(named: NamedProjectRef, captured: MutableMap<String, String>) =
        synchronized(ProjectStore) {
            val index = PhotoProjectFiles.indexFile(target)
            val indexBytes = captureReleasedContrastFile(index, 64_000L, captured)
            val entries = JSONObject(indexBytes.toString(Charsets.UTF_8)).getJSONArray("rows")
            val row = (0 until entries.length()).map(entries::getJSONObject)
                .single { it.getString("name") == named.name }
            assertEquals(named.id, row.getString("id"))
            assertEquals(named.version, row.getString("version"))
            assertTrue(row.getBoolean("readable"))
            val record = PhotoProjectFiles.payloadFile(target, row.getString("generation"))
            val namedBytes = captureReleasedContrastFile(record, PhotoProjectFiles.MAX_RECORD_BYTES, captured)
            assertEquals(row.getLong("byteCount"), namedBytes.size.toLong())
            assertEquals(named.version, sha(namedBytes))
            val key = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(named.name.toByteArray(Charsets.UTF_8))
            val identity = File(target.filesDir, "named-project-identities/photo/" + key + ".id")
            assertEquals(named.id, captureReleasedContrastFile(identity, 64, captured).toString(Charsets.UTF_8))
            captureReleasedContrastFile(File(index.parentFile, "cutover"), 64, captured)
            Unit
        }

    private fun captureReleasedContrastFile(
        file: File, maxBytes: Long, captured: MutableMap<String, String>
    ): ByteArray {
        val bytes = readReleasedContrastRaw(file, maxBytes)
        val relative = file.relativeTo(target.filesDir).invariantSeparatorsPath
        check(captured.put(relative, sha(bytes)) == null) { "Repeated raw custody file: " + relative }
        return bytes
    }

    private fun assertRawReleasedContrast(expected: Map<String, String>, actual: Map<String, String>) {
        assertEquals("Exact settled raw working, named and source files", expected.keys, actual.keys)
        for ((path, digest) in expected) assertEquals(path, digest, actual[path])
    }

    private fun readReleasedContrastRaw(file: File, maxBytes: Long): ByteArray {
        val noFollow = java.nio.file.LinkOption.NOFOLLOW_LINKS
        fun noAtomicSidecars() {
            for (phase in listOf("", ".save-pending", ".save-previous")) {
                for (suffix in listOf("", ".bak", ".new")) if ((phase + suffix).isNotEmpty()) {
                    val sidecar = File(file.path + phase + suffix)
                    assertTrue(sidecar.path, Files.notExists(sidecar.toPath(), noFollow))
                }
            }
        }
        noAtomicSidecars()
        val path = file.toPath()
        assertTrue(file.path, Files.isRegularFile(path, noFollow))
        val length = Files.size(path)
        assertTrue(file.path, length in 1..maxBytes)
        val bytes = file.readBytes()
        assertEquals(file.path, length, bytes.size.toLong())
        noAtomicSidecars()
        return bytes
    }

    private fun assertNoReleasedContrastCallbackExit() {
        val file = releasedContrastCallbackExit
        val part = File(file.parentFile, "." + file.name + ".part")
        for (path in listOf(file, part)) {
            assertTrue("Released-Contrast callback exit evidence: " + path.name,
                Files.notExists(path.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        }
    }

    private fun publishReleasedContrastReceipt(file: File, json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        val part = File(file.parentFile, "." + file.name + ".part")
        val noFollow = java.nio.file.LinkOption.NOFOLLOW_LINKS
        check(Files.notExists(file.toPath(), noFollow))
        Files.createFile(part.toPath())
        FileOutputStream(part).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        assertArrayEquals(bytes, readReleasedContrastRaw(part, bytes.size.toLong()))
        check(Files.notExists(file.toPath(), noFollow))
        Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    private fun mountedContrast(slider: SemanticsNodeInteraction): Float =
        slider.assertIsDisplayed().assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun assertContrastReadout(value: Float) {
        val label = String.format(Locale.US, "%+.2f", value)
        compose.onNode(hasText(label, substring = false) and
            hasAnyAncestor(hasTestTag("regular-adjustment-summary"))).assertIsDisplayed()
    }

    private fun setStandaloneLightViewport(): NativeRegularViewport {
        val startingTool = requireNotNull(mountedStandaloneViewport()).tool
        val tools = compose.onNodeWithTag("photo-tools")
        tools.performScrollToNode(hasText("Light", substring = false))
        tapText("Light")
        standaloneExposure().assertIsDisplayed()
        val light = requireNotNull(mountedStandaloneViewport())
        assertNotEquals(startingTool, light.tool)
        assertEquals(1f, light.zoom, 0f)

        val canvas = compose.onNodeWithContentDescription(REGULAR_CANVAS, substring = false)
        canvas.performTouchInput {
            val span = minOf(width, height).toFloat()
            val initial = Offset(span * .11f, 0f)
            val spread = Offset(span * .18f, 0f)
            val translation = Offset(span * .05f, span * .035f)
            down(0, center - initial)
            down(1, center + initial)
            updatePointerTo(0, center + translation - spread)
            updatePointerTo(1, center + translation + spread)
            move()
            up(0)
            up(1)
        }
        compose.onNodeWithText("Fit canvas", substring = false).assertIsDisplayed()
        val viewport = requireNotNull(mountedStandaloneViewport())
        assertEquals(light.tool, viewport.tool)
        assertTrue("Pinch must produce a non-default zoom: $viewport", viewport.zoom > 1.05f)
        assertTrue("Pinch must pan on both axes: $viewport", abs(viewport.panX) > .005f && abs(viewport.panY) > .005f)
        return viewport
    }

    private fun standaloneExposure() = compose.onNodeWithContentDescription(
        "Adjust Exposure", substring = false, useUnmergedTree = true)

    private fun mountedStandaloneViewport(): NativeRegularViewport? =
        compose.onAllNodesWithContentDescription(REGULAR_CANVAS, substring = false)
            .fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(RegularCanvasViewportKey)

    private fun matchesStandaloneViewport(expected: NativeRegularViewport, actual: NativeRegularViewport?): Boolean =
        actual != null && actual.tool == expected.tool && abs(actual.zoom - expected.zoom) <= .0001f &&
            abs(actual.panX - expected.panX) <= .0001f && abs(actual.panY - expected.panY) <= .0001f

    private fun awaitStandaloneViewportCheckpoint(
        store: NativeWorkStore, previous: RegularCheckpoint, expected: NativeRegularViewport
    ): RegularCheckpoint {
        var acknowledged: RegularCheckpoint? = null
        compose.waitUntil(10_000) {
            val current = readRegularCheckpoint(store)
            if (current != null && current.loaded.ref.revision > previous.loaded.ref.revision &&
                matchesStandaloneViewport(expected, current.loaded.state.regular?.viewport)) {
                acknowledged = current
            }
            acknowledged != null
        }
        val current = requireNotNull(acknowledged)
        assertEquals(previous.loaded.ref.id, current.loaded.ref.id)
        assertEquals(previous.loaded.state.regular?.contentRevision, current.loaded.state.regular?.contentRevision)
        assertEquals(fingerprint(previous.loaded.state), fingerprint(current.loaded.state))
        assertRegularCheckpoint(current, requireNotNull(previous.loaded.state.regular).uri, horizontalRegular,
            undo = listOf(originalRegular), redo = listOf(bothFlipsRegular))
        return current
    }

    private fun verifyUnavailableReplacementAndClose(
        activity: ActivityScenario<MainActivity>, store: NativeWorkStore, checkpoint: RegularCheckpoint,
        sourceUri: Uri, sourceSha: String
    ) {
        val unavailable = createStandaloneSource()
        assertEquals(1, target.contentResolver.delete(unavailable, null, null))
        withStandalonePickerResult(unavailable) {
            tapText("Options")
            tapText("New Photo")
            waitText("Unsaved changes")
            tapText("Discard")
            compose.waitUntil(10_000) {
                compose.onNodeWithText("Could not open photo:", substring = true).isDisplayed()
            }
        }
        val afterFailure = requireNotNull(readRegularCheckpoint(store))
        assertEquals(checkpoint, afterFailure)
        waitStandalonePixels(horizontal = true, vertical = false)
        assertStandaloneSource(sourceUri, sourceSha)
        Log.i(STANDALONE_TAG, "unavailable-replacement notice=true rootRetained=true pixelsRetained=true generation=" +
            afterFailure.loaded.ref.revision)

        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitText("Unsaved changes")
        tapText("Discard")
        waitText("Choose Options → New Photo to begin.")
        compose.onAllNodesWithContentDescription(REGULAR_CANVAS, substring = false).assertCountEquals(0)

        val closed = runBlocking { ok(store.recover()) }
        assertNull(closed.active)
        assertNull(closed.route)
        assertTrue(closed.revision > afterFailure.catalog.revision)
        assertEquals(afterFailure.catalog.drafts, closed.drafts)
        assertEquals(afterFailure.catalog.retiredOwnerIds, closed.retiredOwnerIds)
        val owner = requireNotNull(afterFailure.loaded.state.regular).ownerId
        assertFalse("Ordinary Close must not retire the owner", owner in closed.retiredOwnerIds)
        assertEquals(NativeWorkResult.Failed(NativeWorkFailure.STALE),
            runBlocking { store.load(afterFailure.loaded.ref) })
        assertStandaloneSource(sourceUri, sourceSha)
        Log.i(STANDALONE_TAG, "close rootCleared=true routeCleared=true ownerRetired=false sourceHashRetained=true " +
            "generation=" + closed.revision)
    }

    private fun importStandalonePhoto(uri: Uri, precisionPng: Boolean = false) = withStandalonePickerResult(uri) {
        tapText("Options")
        tapText(if (precisionPng) "Open 16-bit PNG…" else "New Photo")
        waitContent(REGULAR_CANVAS)
    }

    private fun withStandalonePickerResult(uri: Uri, launch: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val expected = ActivityResultContracts.PickVisualMedia().createIntent(
            target, PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (expected.filterEquals(intent))
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                else null
        }
        instrumentation.addMonitor(monitor)
        try {
            launch()
            assertEquals("Only the actual image picker intent may be intercepted", 1, monitor.hits)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun tapStandaloneTransform(label: String) {
        compose.onNodeWithTag("crop-transforms").performScrollToNode(hasText(label, substring = false))
        tapText(label)
    }

    private fun readRegularCheckpoint(store: NativeWorkStore): RegularCheckpoint? = runBlocking {
        val catalog = ok(store.recover())
        val selected = catalog.active ?: return@runBlocking null
        when (val loaded = store.load(selected.ref)) {
            is NativeWorkResult.Ok -> RegularCheckpoint(catalog, loaded.value)
            is NativeWorkResult.Failed -> {
                if (loaded.reason != NativeWorkFailure.STALE) error("Native custody failed: " + loaded.reason)
                null
            }
        }
    }

    private fun awaitRegularCheckpoint(
        store: NativeWorkStore, uri: Uri, document: EditDocument, undo: List<EditDocument>,
        redo: List<EditDocument>, previous: RegularCheckpoint?
    ): RegularCheckpoint {
        var observed: RegularCheckpoint? = null
        var acknowledged: RegularCheckpoint? = null
        try {
            compose.waitUntil(10_000) {
                val current = readRegularCheckpoint(store)
                observed = current
                val regular = current?.loaded?.state?.regular
                if (current == null || regular == null || regular.uri != uri || regular.document != document ||
                    regular.history.undo != undo || regular.history.redo != redo ||
                    current.loaded.ref.revision <= (previous?.loaded?.ref?.revision ?: 0L)) {
                    false
                } else {
                    acknowledged = current
                    true
                }
            }
        } finally {
            if (acknowledged == null) {
                val last = observed?.loaded?.state?.regular
                Log.i(STANDALONE_TAG, "ack pending generation=" + observed?.loaded?.ref?.revision +
                    " documentMatches=" + (last?.document == document) + " undo=" + last?.history?.undo?.size +
                    " redo=" + last?.history?.redo?.size + " expectedUndo=" + undo.size + " expectedRedo=" + redo.size)
            }
        }
        val current = requireNotNull(acknowledged)
        assertRegularCheckpoint(current, uri, document, undo, redo)
        if (previous != null) {
            assertEquals(previous.loaded.ref.id, current.loaded.ref.id)
            val oldSource = requireNotNull(previous.loaded.state.regular)
            val newSource = requireNotNull(current.loaded.state.regular)
            assertEquals(oldSource.ownerId, newSource.ownerId)
            assertEquals(oldSource.sourceId, newSource.sourceId)
            assertEquals(oldSource.sourceRevision, newSource.sourceRevision)
            assertTrue(newSource.contentRevision > oldSource.contentRevision)
        }
        return current
    }

    private fun assertRegularCheckpoint(
        checkpoint: RegularCheckpoint, uri: Uri, document: EditDocument,
        undo: List<EditDocument>, redo: List<EditDocument>
    ) {
        val state = checkpoint.loaded.state
        val regular = requireNotNull(state.regular)
        assertEquals(NativeWorkMode.REGULAR, checkpoint.catalog.route)
        assertEquals(NativeWorkMode.REGULAR, state.mode)
        assertEquals(checkpoint.loaded.ref, checkpoint.catalog.active?.ref)
        assertEquals(checkpoint.catalog.revision, checkpoint.loaded.ref.revision)
        assertTrue(checkpoint.catalog.drafts.isEmpty())
        assertNull(state.pro)
        assertNull(state.link)
        assertTrue(regular.sourceId.isNotBlank())
        assertEquals(uri, regular.uri)
        assertEquals(document, regular.document)
        assertEquals(originalRegular, regular.entry)
        assertEquals(originalRegular, regular.clean)
        assertEquals(originalRegular, regular.reset)
        assertEquals(undo, regular.history.undo)
        assertEquals(redo, regular.history.redo)
        assertNull(regular.savedRef)
    }

    private fun createRegularProcessSource(precisionPng: Boolean = false): Uri {
        val source = standaloneOriginal
        val directory = requireNotNull(source.parentFile)
        check(directory.isDirectory || directory.mkdirs())
        check(!source.exists())
        try {
            FileOutputStream(source).use { output ->
                if (precisionPng) {
                    PrecisionPng16.writeLinearSrgb(5, 5, output) { y, row ->
                        for (x in 0 until 5) {
                            val offset = x * 3
                            row[offset] = .2f + x * .1f
                            row[offset + 1] = .3f + y * .1f
                            row[offset + 2] = .45f
                        }
                    }
                } else {
                    writeStandalonePixels(output)
                }
                output.fd.sync()
            }
            return FileProvider.getUriForFile(target, target.packageName + ".hdrmerge", source)
        } catch (failure: Throwable) {
            source.delete()
            throw failure
        }
    }

    private fun createStandaloneSource(): Uri {
        val resolver = target.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-r12-standalone-" + System.nanoTime() + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/GzR12Process")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(::writeStandalonePixels)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun writeStandalonePixels(output: OutputStream) {
        val width = STANDALONE_WIDTH
        val height = STANDALONE_HEIGHT
        val pixels = IntArray(width * height) { index ->
            standaloneColors[(index / width / (height / 2)) * 2 + (index % width / (width / 2))]
        }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        } finally {
            bitmap.recycle()
        }
    }

    private fun assertStandaloneSource(uri: Uri, expectedSha: String) {
        val bytes = requireNotNull(target.contentResolver.openInputStream(uri)).use { it.readBytes() }
        assertEquals("Imported media bytes must remain unchanged", expectedSha, sha(bytes))
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(STANDALONE_WIDTH, bitmap.width)
            assertEquals(STANDALONE_HEIGHT, bitmap.height)
            for (row in 0..1) for (column in 0..1) {
                assertEquals(standaloneColors[row * 2 + column],
                    bitmap.getPixel((2 * column + 1) * bitmap.width / 4, (2 * row + 1) * bitmap.height / 4))
            }
        } finally { bitmap.recycle() }
    }

    private fun waitStandalonePixels(horizontal: Boolean, vertical: Boolean) {
        val canvas = compose.onNodeWithContentDescription(REGULAR_CANVAS, substring = false)
        val options = compose.onAllNodesWithText("Options", substring = false)
        val chromeWasVisible = options.fetchSemanticsNodes().isNotEmpty()
        if (chromeWasVisible) canvas.performSemanticsAction(SemanticsActions.OnClick)
        var samples = "no unoccluded capture"
        var verificationFailure: Throwable? = null
        try {
            compose.waitUntil(15_000) {
                if (options.fetchSemanticsNodes().isNotEmpty()) return@waitUntil false
                val capture = canvas.captureToImage().asAndroidBitmap()
                try {
                    val fittedWidth = minOf(capture.width, capture.height * STANDALONE_WIDTH / STANDALONE_HEIGHT)
                    val fittedHeight = minOf(capture.height, capture.width * STANDALONE_HEIGHT / STANDALONE_WIDTH)
                    val left = (capture.width - fittedWidth) / 2
                    val top = (capture.height - fittedHeight) / 2
                    val pixels = List(4) { index ->
                        val row = index / 2
                        val column = index % 2
                        capture.getPixel(left + (2 * column + 1) * fittedWidth / 4,
                            top + (2 * row + 1) * fittedHeight / 4)
                    }
                    samples = "capture=" + capture.width + "x" + capture.height +
                        " fitted=" + fittedWidth + "x" + fittedHeight +
                        " pixels=" + pixels.joinToString(",") { Integer.toHexString(it) }
                    pixels.indices.all { index ->
                        val row = index / 2
                        val column = index % 2
                        val sourceRow = if (vertical) 1 - row else row
                        val sourceColumn = if (horizontal) 1 - column else column
                        val expected = standaloneColors[sourceRow * 2 + sourceColumn]
                        val pixel = pixels[index]
                        val distance = kotlin.math.abs(Color.red(expected) - Color.red(pixel)) +
                            kotlin.math.abs(Color.green(expected) - Color.green(pixel)) +
                            kotlin.math.abs(Color.blue(expected) - Color.blue(pixel))
                        distance <= 16
                    }
                } finally { capture.recycle() }
            }
        } catch (failure: Throwable) {
            verificationFailure = failure
            Log.i(STANDALONE_TAG, "pixel timeout horizontal=$horizontal vertical=$vertical $samples")
            throw failure
        } finally {
            if (chromeWasVisible) {
                try {
                    canvas.performSemanticsAction(SemanticsActions.OnClick)
                } catch (restoreFailure: Throwable) {
                    val prior = verificationFailure
                    if (prior == null) throw restoreFailure
                    prior.addSuppressed(restoreFailure)
                }
            }
        }
    }

    private suspend fun verifyIsolatedStore() {
        val root = Files.createTempDirectory(target.cacheDir.toPath(), "u1-process-ordinary-").toFile()
        val context = object : ContextWrapper(target) {
            override fun getFilesDir() = root
            override fun getDataDir() = root
        }
        try {
            val store = NativeWorkStore(context)
            val draft = NativeWorkState("standalone-regular", NativeWorkMode.REGULAR,
                regular("standalone-owner", Uri.parse("content://gz-u1-process/local"), 3L,
                    EditDocument(grade = Grade(exposure = .34f))), null, null)
            val initial = ok(store.recover())
            val prepared = ok(store.prepare(draft))
            val committed = ok(store.acknowledge(initial.revision, prepared))
            val ref = requireNotNull(committed.active).ref
            assertEquals(draft, ok(NativeWorkStore(context).load(ref)).state)
            val deleted = ok(store.delete(committed.revision, ref))
            assertNull(deleted.active)
            assertEquals(NativeWorkMode.REGULAR, deleted.route)
            assertTrue("standalone-owner" in deleted.retiredOwnerIds)
            assertEquals(NativeWorkResult.Failed(NativeWorkFailure.STALE),
                store.acknowledge(deleted.revision, prepared))
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun seedForProcessLoss() {
        val store = NativeWorkStore(target)
        assertFalse("The explicit seed phase needs a fresh disposable app install", store.hasRecoveryRecord())
        assertFalse(receipt.exists())
        val first = createOriginal("base", 320, 240, Color.rgb(196, 51, 44))
        val second = createOriginal("overlay", 180, 120, Color.rgb(36, 151, 105))
        val original = makePro(first, second)
        val reset = requireNotNull(ProImageGeometry.reset(original))
        val retiredDoc = original.copy(layers = listOf(original.layers.first().copy(name = RETIRED_LAYER)))
        val retired = NativeWorkState(RETIRED_ROOT, NativeWorkMode.PRO, null,
            pro(RETIRED_OWNER, retiredDoc, requireNotNull(ProImageGeometry.reset(retiredDoc))), null)
        val initial = ok(store.recover())
        val retiredPrepared = ok(store.prepare(retired))
        val retiredCatalog = ok(store.acknowledge(initial.revision, retiredPrepared))
        val retiredRef = requireNotNull(retiredCatalog.active).ref

        // The old Pro export deliberately keeps a valid retry recipe. Its native recovery
        // owner is retired, so it cannot drive the editing route or load this layer.
        val journal = PendingExportJournal(target.filesDir)
        val settings = ExportSettings()
        val pending = journal.begin(ExportWorkspace.PRO, settings.format.mime, "u1-old-retry",
            PendingProExportRecipe(retiredDoc, requireNotNull(retired.pro?.reset),
                settings, ProPixelSize(320, 240)).encode(), "$RETIRED_OWNER/7")
        val retryable = requireNotNull(journal.failed(pending))
        val afterDelete = ok(store.delete(retiredCatalog.revision, retiredRef))
        assertTrue("$RETIRED_OWNER/7" in afterDelete.retiredOwnerIds)
        assertEquals(NativeWorkResult.Failed(NativeWorkFailure.STALE),
            store.acknowledge(afterDelete.revision, retiredPrepared))

        val firstBridge = ok(store.stageDerivative(original))
        val firstFinish = ok(store.stageFinish(original, firstBridge,
            EditDocument(quarterTurns = 1, crop = CropRatio.PORTRAIT, cropCenterX = .21f,
                grade = Grade(temperature = .15f))))
        val linkedPro = original.copy(linkedFinishes = listOf(firstFinish))
        val derivative = ok(store.stageDerivative(linkedPro))
        assertEquals(firstFinish.output, derivative.size)
        assertTrue("The first finish must alter the composition geometry", derivative.size != firstBridge.size)
        assertEquals(derivative.sha, bytesAt(derivative.uri))

        val undo = (1..35).map { index -> EditDocument(grade = Grade(exposure = index / 100f)) }
        val activeRecipe = EditDocument(crop = CropRatio.SQUARE, cropCenterY = .74f,
            grade = Grade(exposure = .44f, saturation = .19f))
        val clean = undo[9]
        val capturedRegular = regular(ACTIVE_REGULAR_OWNER, derivative.uri, 36L, activeRecipe).copy(
            sourceId = derivative.sha, sourceRevision = 4L, clean = clean, history = EditHistory(undo))
        val activePro = pro(ACTIVE_PRO_OWNER, linkedPro, reset).let { state ->
            val previous = state.saveTarget
            state.copy(history = ProHistory(undo = listOf(
                ProHistoryEntry(reset, reset, 0, previous),
                ProHistoryEntry(original, reset, 1, previous)
            )))
        }
        val base = NativeWorkState(ACTIVE_ROOT, NativeWorkMode.REGULAR, capturedRegular, activePro,
            NativeWorkLink(derivative = derivative, regularInput = derivative.size))
        val photoSave = ok(store.prepare(base.copy(regular = capturedRegular.copy(document = clean))))
        val photoRef = saved(store.saveNamed(ProjectSaveIntent.Create(PHOTO_SAVE), photoSave))
        val proSave = ok(store.prepare(base.copy(mode = NativeWorkMode.PRO)))
        val proRef = saved(store.saveNamed(ProjectSaveIntent.Create(PRO_SAVE), proSave))
        val active = ok(store.prepare(base.copy(
            regular = capturedRegular.copy(savedRef = photoRef),
            pro = activePro.copy(saveTarget = activePro.saveTarget.copy(name = proRef.name, savedRef = proRef),
                baselines = mapOf(7L to ProWorkBaseline(reset, linkedPro)))
        )))
        val parkedDoc = original.copy(layers = listOf(original.layers.last().copy(name = PARKED_LAYER)))
        val parked = ok(store.prepare(NativeWorkState(PARKED_ROOT, NativeWorkMode.PRO, null,
            pro(PARKED_OWNER, parkedDoc, requireNotNull(ProImageGeometry.reset(parkedDoc))), null)))
        val stored = ok(store.acknowledge(afterDelete.revision, active, displaced = parked))
        val activeRef = requireNotNull(stored.active).ref
        val draftRef = stored.drafts.single().ref
        assertEquals(active.state, ok(store.load(activeRef)).state)
        val output = JSONObject().put("seedPid", Process.myPid()).put("catalog", stored.revision)
            .put("active", refJson(activeRef)).put("draft", refJson(draftRef)).put("retired", refJson(retiredRef))
            .put("state", fingerprint(active.state)).put("draftState", fingerprint(parked.state))
            .put("photoNamed", namedJson(photoRef, photoSave.manifest))
            .put("proNamed", namedJson(proRef, proSave.manifest))
            .put("firstUri", first.toString()).put("firstSha", bytesAt(first))
            .put("secondUri", second.toString()).put("secondSha", bytesAt(second))
            .put("retry", retryable.id)
        FileOutputStream(receipt).use { file ->
            file.write(output.toString().toByteArray(Charsets.UTF_8))
            file.fd.sync()
        }
        Log.i(TAG, "seed pid=${Process.myPid()} rootRevision=${activeRef.revision} " +
            "draftRevision=${draftRef.revision} undo=${undo.size} retainedProLayers=${linkedPro.layers.size}")
    }

    private fun reopenInSeparateProcess() {
        assertTrue("Run u1ProcessPhase=seed before the external force-stop", receipt.isFile)
        val expected = JSONObject(receipt.readText(Charsets.UTF_8))
        val seedPid = expected.getInt("seedPid")
        val pid = Process.myPid()
        assertNotEquals("Process recovery requires a different PID", seedPid, pid)

        val before = managedHeap()
        val sampling = AtomicBoolean(true)
        var peak = before
        val sampler = thread(name = "u1-process-heap") {
            while (sampling.get()) {
                peak = maxOf(peak, managedHeap())
                SystemClock.sleep(12)
            }
        }
        val start = SystemClock.elapsedRealtime()
        var elapsed = 0L
        val scenario = try {
            ActivityScenario.launch(MainActivity::class.java).also { opened ->
                try {
                    waitContent("Photo editing canvas. Tap to hide or show tools.")
                    elapsed = SystemClock.elapsedRealtime() - start
                } catch (failure: Throwable) {
                    opened.close()
                    throw failure
                }
            }
        } finally {
            sampling.set(false)
            sampler.join()
        }
        scenario.use { activity ->
            activity.onActivity { assertEquals(pid, Process.myPid()) }
            val peakIncrease = maxOf(peak, managedHeap()) - before
            Log.i(TAG, "reopen seedPid=$seedPid pid=$pid route=REGULAR coldHostMs=$elapsed " +
                "managedIncrease=$peakIncrease")
            assertTrue("Actual selected host recovery exceeded ten seconds: $elapsed ms", elapsed <= 10_000)
            assertTrue("Actual selected host recovery exceeded 128 MiB: $peakIncrease bytes",
                peakIncrease <= 128L * 1024L * 1024L)
            compose.onNodeWithText("Photo ▾", substring = false).assertIsDisplayed()
            compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
            compose.onAllNodesWithText("Bring current work", substring = false).assertCountEquals(0)
            compose.onAllNodesWithText(RETIRED_LAYER, substring = false).assertCountEquals(0)

            val store = NativeWorkStore(target)
            val restored = runBlocking { verifyExactRecovery(store, expected) }

            // One completed native edit is driven from the recovered UI. The two retained
            // source layers and their visibility controls must be individually available.
            compose.onNodeWithContentDescription("Choose editing workspace", substring = false)
                .performTouchInput { click() }
            tapText("Photo editing Pro")
            tapText("Bring current work")
            waitText("Photo Pro ▾")
            dismissRetainedExportDialog(activity)
            proTool("Layers")
            assertVisibleProLayer(BASE_LAYER)
            assertVisibleProLayer(OVERLAY_LAYER)
            assertVisibleProLayer(PAINT_LAYER)
            val hide = "Hide $OVERLAY_LAYER"
            waitContent(hide)
            compose.onNodeWithContentDescription(hide, substring = false).performScrollTo().performTouchInput { click() }
            waitContent("Show $OVERLAY_LAYER")

            val updated = awaitHiddenOverlay(store)
            assertEquals(restored.id, updated.id)
            val originalPro = requireNotNull(restored.pro)
            val changedPro = requireNotNull(updated.pro)
            assertEquals(originalPro.document.layers.map { it.nativePlacementId },
                changedPro.document.layers.map { it.nativePlacementId })
            assertTrue(changedPro.document.layers.first { it.name == BASE_LAYER }.visible)
            assertFalse(changedPro.document.layers.first { it.name == OVERLAY_LAYER }.visible)
            assertEquals(2, changedPro.document.linkedFinishes.size)
            assertEquals(35, requireNotNull(updated.regular).history.undo.size)
            assertEquals(refFrom(expected.getJSONObject("draft")),
                runBlocking { ok(store.recover()).drafts.single().ref })
            assertEquals(expected.getString("firstSha"), bytesAt(Uri.parse(expected.getString("firstUri"))))
            assertEquals(expected.getString("secondSha"), bytesAt(Uri.parse(expected.getString("secondUri"))))
            assertEquals(expected.getString("retry"),
                PendingExportJournal(target.filesDir).read(ExportWorkspace.PRO)?.id)
            Log.i(TAG, "proof pid=$pid nativeLayerEdit=true linkedFinishes=2 undo=35 parked=1 named=2 retired=true")

            compose.onAllNodes(isDialog()).assertCountEquals(0)
            verifyNamedUiOpens(store, expected, restored, pid, activity)
        }
    }

    private fun verifyNamedUiOpens(
        store: NativeWorkStore, expected: JSONObject, original: NativeWorkState, pid: Int,
        activity: ActivityScenario<MainActivity>
    ) {
        val photoRef = namedFrom(expected.getJSONObject("photoNamed"), ProjectKind.PHOTO)
        val proRef = namedFrom(expected.getJSONObject("proNamed"), ProjectKind.PRO)
        val savedPhoto = requireNotNull(original.regular)
        val savedPro = requireNotNull(original.pro).document

        // Open the actual Regular named row from a blank workspace in the new process.
        chooseWorkspace("Photo editing")
        tapText("Discard")
        waitText("Photo ▾")
        waitText("Choose Options → New Photo to begin.")
        tapText("Options")
        tapText("Open project…")
        tapText(PHOTO_SAVE)
        tapText("Open project")
        waitContent("Photo editing canvas. Tap to hide or show tools.")
        compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
        val openedPhoto = awaitActiveWork(store, "The Regular named Open did not publish its linked root") {
            it.mode == NativeWorkMode.REGULAR && it.regular?.savedRef == photoRef && it.id != original.id
        }
        assertEquals(savedPhoto.clean, openedPhoto.regular?.document)
        assertEquals(savedPhoto.clean, openedPhoto.regular?.clean)
        assertEquals(35, openedPhoto.regular?.history?.undo?.size)
        assertEquals(savedPro, openedPhoto.pro?.document)

        chooseWorkspace("Photo editing Pro")
        tapText("Bring current work")
        waitText("Photo Pro ▾")
        dismissRetainedExportDialog(activity)
        val photoPro = awaitActiveWork(store, "The Regular named Open did not return to editable Pro layers") {
            it.mode == NativeWorkMode.PRO && it.id == openedPhoto.id
        }
        assertEquals(savedPro.layers, photoPro.pro?.document?.layers)
        assertEquals(2, photoPro.pro?.document?.linkedFinishes?.size)
        hideNamedNativeOverlay(store, photoPro)

        // The Pro chooser opens the independently saved version, with the hidden layer visible again.
        tapText("Options")
        tapText("Open project…")
        waitText("Saved Pro projects")
        tapText(PRO_SAVE)
        tapText("Discard")
        val openedPro = awaitActiveWork(store, "The Pro named Open did not publish its linked root") {
            it.mode == NativeWorkMode.PRO && it.pro?.saveTarget?.savedRef == proRef &&
                it.id != original.id && it.id != openedPhoto.id
        }
        assertEquals(savedPro, openedPro.pro?.document)
        assertEquals(savedPhoto.document, openedPro.regular?.document)
        assertEquals(savedPhoto.document, openedPro.regular?.clean)
        hideNamedNativeOverlay(store, openedPro)

        assertEquals(photoRef, ProjectStore.loadNamed(target, photoRef)?.project)
        assertEquals(proRef, ProStore.loadNamed(target, PRO_SAVE)?.project)
        val parked = refFrom(expected.getJSONObject("draft"))
        assertTrue(runBlocking { ok(store.recover()).drafts.any { it.ref == parked } })
        assertEquals(expected.getString("retry"),
            PendingExportJournal(target.filesDir).read(ExportWorkspace.PRO)?.id)
        assertEquals(pid, Process.myPid())
        Log.i(TAG, "named-ui pid=$pid regularOpen=true proOpen=true nativeEdits=2 namedVersionsRetained=true")
    }

    private fun hideNamedNativeOverlay(store: NativeWorkStore, opened: NativeWorkState) {
        proTool("Layers")
        assertVisibleProLayer(BASE_LAYER)
        assertVisibleProLayer(OVERLAY_LAYER)
        assertVisibleProLayer(PAINT_LAYER)
        val hide = "Hide $OVERLAY_LAYER"
        waitContent(hide)
        compose.onNodeWithContentDescription(hide, substring = false).performScrollTo().performTouchInput { click() }
        waitContent("Show $OVERLAY_LAYER")
        compose.selectProLayer(BASE_LAYER)
        waitText("Layers · $BASE_LAYER · Image")
        val before = requireNotNull(opened.pro).document
        val selected = before.layers.indexOfFirst { it.name == BASE_LAYER }
        val changed = awaitActiveWork(store, "The layer edit after named Open was not acknowledged for ${opened.id}") {
            it.mode == NativeWorkMode.PRO && it.id == opened.id && it.pro?.selectedLayer == selected &&
                it.pro?.document?.layers?.any { layer -> layer.name == OVERLAY_LAYER && !layer.visible } == true
        }
        val after = requireNotNull(changed.pro).document
        val expected = before.layers.map { layer ->
            if (layer.name == OVERLAY_LAYER) layer.copy(visible = false) else layer
        }
        assertEquals(expected, after.layers)
        assertEquals(before.linkedFinishes, after.linkedFinishes)
    }

    private fun chooseWorkspace(label: String) {
        compose.onNodeWithContentDescription("Choose editing workspace", substring = false)
            .performTouchInput { click() }
        tapText(label)
    }

    private fun dismissRetainedExportDialog(activity: ActivityScenario<MainActivity>) {
        waitText("Resume export")
        val journal = PendingExportJournal(target.filesDir)
        val retained = requireNotNull(journal.read(ExportWorkspace.PRO))
        // Use the recovered host's Back handler while keeping the retry record intact.
        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Resume export", substring = false).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(retained, journal.read(ExportWorkspace.PRO))
    }

    private suspend fun verifyExactRecovery(store: NativeWorkStore, expected: JSONObject): NativeWorkState {
        val catalog = ok(store.recover())
        val selected = requireNotNull(catalog.active)
        val draft = catalog.drafts.single()
        assertEquals(expected.getLong("catalog"), catalog.revision)
        assertEquals(NativeWorkMode.REGULAR, catalog.route)
        assertEquals(refFrom(expected.getJSONObject("active")), selected.ref)
        assertEquals(refFrom(expected.getJSONObject("draft")), draft.ref)
        assertEquals(setOf(NativeWorkMode.REGULAR, NativeWorkMode.PRO), selected.recoverableModes)
        assertTrue(RETIRED_ROOT in catalog.retiredOwnerIds && "$RETIRED_OWNER/7" in catalog.retiredOwnerIds)
        assertEquals(NativeWorkResult.Failed(NativeWorkFailure.STALE),
            store.load(refFrom(expected.getJSONObject("retired"))))
        val current = ok(store.load(selected.ref)).state
        assertEquals(expected.getString("state"), fingerprint(current))
        assertEquals(expected.getString("draftState"), fingerprint(ok(store.load(draft.ref)).state))
        val derivative = requireNotNull(current.link?.derivative)
        assertEquals(derivative.sha, bytesAt(derivative.uri))
        assertEquals(35, requireNotNull(current.regular).history.undo.size)
        assertNotEquals(current.regular?.clean, current.regular?.document)

        val photo = expected.getJSONObject("photoNamed")
        val photoRef = namedFrom(photo, ProjectKind.PHOTO)
        val photoRecord = requireNotNull(ProjectStore.loadNamed(target, photoRef))
        val photoManifest = requireNotNull(photoRecord.content.linkedWork)
        assertEquals(photo.getString("manifest"), photoManifest.sha)
        val photoState = ok(store.loadNamed(photoManifest, photoRef))
        assertNotEquals(current.id, photoState.id)
        assertEquals(photoRef, photoState.regular?.savedRef)
        assertEquals(current.regular?.clean, photoState.regular?.document)
        val photoCompanion = requireNotNull(photoState.pro)
        assertEquals(current.pro?.document, photoCompanion.document)
        assertEquals(photoCompanion.document, photoCompanion.baselines[photoCompanion.saveTarget.workId]?.cleanDocument)
        assertNull(photoCompanion.saveTarget.savedRef)

        val pro = expected.getJSONObject("proNamed")
        val proRef = namedFrom(pro, ProjectKind.PRO)
        val proRecord = requireNotNull(ProStore.loadNamed(target, PRO_SAVE))
        assertEquals(proRef, proRecord.project)
        val proManifest = requireNotNull(proRecord.content.linkedWork)
        assertEquals(pro.getString("manifest"), proManifest.sha)
        val proState = ok(store.loadNamed(proManifest, proRef))
        assertNotEquals(current.id, proState.id)
        assertEquals(proRef, proState.pro?.saveTarget?.savedRef)
        assertEquals(current.pro?.document, proState.pro?.document)
        val proCompanion = requireNotNull(proState.regular)
        assertEquals(current.regular?.document, proCompanion.document)
        assertEquals(proCompanion.document, proCompanion.clean)
        assertNull(proCompanion.savedRef)
        val retry = requireNotNull(PendingExportJournal(target.filesDir).read(ExportWorkspace.PRO))
        assertEquals(expected.getString("retry"), retry.id)
        assertEquals(PendingExportPhase.RETRY, retry.phase)
        return current
    }

    private fun awaitHiddenOverlay(store: NativeWorkStore): NativeWorkState =
        awaitActiveWork(store, "The recovered Pro layer edit did not reach the acknowledged native root") {
            it.mode == NativeWorkMode.PRO &&
                it.pro?.document?.layers?.any { layer -> layer.name == OVERLAY_LAYER && !layer.visible } == true
        }

    private fun awaitActiveWork(
        store: NativeWorkStore,
        missing: String,
        timeoutDetails: ((NativeWorkState?) -> String)? = null,
        matches: (NativeWorkState) -> Boolean
    ): NativeWorkState {
        var matched: NativeWorkState? = null
        var observed: NativeWorkState? = null
        try {
            // Discard only readies a Compose effect. Keep its clock moving while
            // waiting for the exact durable root from the action.
            compose.waitUntil(12_000L) {
                val current = runBlocking {
                    val catalog = ok(store.recover())
                    catalog.active?.let { selected ->
                        when (val loaded = store.load(selected.ref)) {
                            is NativeWorkResult.Ok -> loaded.value.state
                            is NativeWorkResult.Failed -> {
                                // The host may acknowledge the layer edit after this poll read the catalog.
                                // Retry that exact revision race using the next authoritative catalog.
                                if (loaded.reason != NativeWorkFailure.STALE) error("Native custody failed: ${loaded.reason}")
                                null
                            }
                        }
                    }
                }
                observed = current
                if (current != null && matches(current)) matched = current
                matched != null
            }
        } catch (timeout: ComposeTimeoutException) {
            if (timeoutDetails == null) throw timeout
            throw AssertionError("$missing. ${timeoutDetails(observed)}", timeout)
        } finally {
            if (matched == null) {
                val last = observed
                val pro = last?.pro
                val layer = pro?.document?.layers?.firstOrNull { it.name == OVERLAY_LAYER }
                Log.i(TAG, "pending: $missing, mode=${last?.mode}, root=${last?.id}, " +
                    "named=${pro?.saveTarget?.savedRef?.name}, revision=${pro?.contentRevision}, " +
                    "overlayVisible=${layer?.visible}")
            }
        }
        return requireNotNull(matched)
    }

    private fun waitText(label: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitContent(label: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(label, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tapText(label: String) {
        waitText(label)
        compose.onNodeWithText(label, substring = false).performTouchInput { click() }
    }

    private fun regular(owner: String, uri: Uri, revision: Long, document: EditDocument) = NativeRegularState(
        owner, owner, 0, revision, uri, document, EditDocument(), EditDocument(), EditDocument(),
        EditHistory(), null
    )

    private fun pro(owner: String, document: ProDocument, reset: ProDocument) = NativeProState(
        owner, document, true, 8L, 2L, document.layers.lastIndex.coerceAtMost(1),
        ProSaveTarget(7L, nativeOwnerId = "$owner/7"), 8L, reset, reset,
        mapOf(7L to ProWorkBaseline(reset)), ProHistory()
    )

    private fun makePro(first: Uri, second: Uri): ProDocument {
        val firstSize = ProPixelSize(320, 240)
        val base = ProImageGeometry.recordImport(ProLayer(first.toString(), name = BASE_LAYER, scale = .9f),
            firstSize, placementId = "process-base-placement")
        val overlay = ProImageGeometry.recordImport(ProLayer(second.toString(), name = OVERLAY_LAYER,
            scale = .61f, x = .61f, y = .54f, opacity = .8f),
            ProPixelSize(180, 120), placementId = "process-overlay-placement")
        val paint = ProLayer("", name = PAINT_LAYER, kind = ProLayerKind.DRAWING,
            edits = EditDocument(creative = CreativeDocument(strokes = listOf(
                InkStroke(listOf(BrushPoint(.22f, .35f), BrushPoint(.69f, .62f)), color = Color.YELLOW)
            ))))
        val document = ProDocument(listOf(base, overlay, paint), background = ProBackground.TRANSPARENT,
            canvasSize = firstSize)
        return document.copy(sourceCanvasSetup = ProCanvasSetup.from(document))
    }

    private fun createOriginal(name: String, width: Int, height: Int, argb: Int): Uri {
        val resolver = target.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-u1-$name.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/GzU1Process")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint().apply { color = argb }
            canvas.drawRect(9f, 7f, width - 12f, height - 10f, paint)
            paint.color = Color.argb(132, 81, 96, 206)
            canvas.drawRect(0f, height / 3f, width / 3f, height - 1f, paint)
            requireNotNull(resolver.openOutputStream(uri, "w")).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        } finally {
            bitmap.recycle()
        }
    }

    private fun bytesAt(uri: Uri) =
        requireNotNull(target.contentResolver.openInputStream(uri)).use { sha(it.readBytes()) }

    private fun fingerprint(state: NativeWorkState): String {
        fun edit(doc: EditDocument) = sha(EditDocumentCodec.encodeBounded(doc))
        fun pro(doc: ProDocument) =
            if (doc.layers.isEmpty()) "empty:${doc.canvasAspectRatio}" else sha(ProStore.encode(doc))
        val root = JSONObject().put("id", state.id).put("mode", state.mode.name)
        state.regular?.let {
            root.put("regular", JSONObject().put("owner", it.ownerId).put("source", it.sourceId)
                .put("sourceRevision", it.sourceRevision).put("contentRevision", it.contentRevision)
                .put("uri", it.uri.toString()).put("document", edit(it.document)).put("entry", edit(it.entry))
                .put("clean", edit(it.clean)).put("reset", edit(it.reset))
                .put("undo", JSONArray(it.history.undo.map(::edit))).put("redo", JSONArray(it.history.redo.map(::edit)))
                .put("saved", it.savedRef?.version.orEmpty()))
        }
        state.pro?.let {
            root.put("pro", JSONObject().put("owner", it.ownerId).put("contentRevision", it.contentRevision)
                .put("sourceRevision", it.sourceRevision).put("document", pro(it.document))
                .put("reset", it.reset?.let(::pro).orEmpty()).put("entry", it.entry?.let(::pro).orEmpty())
                .put("selected", it.selectedLayer).put("target", it.saveTarget.savedRef?.version.orEmpty())
                .put("undo", JSONArray(it.history.undo.map { entry -> pro(entry.document) }))
                .put("redo", JSONArray(it.history.redo.map { entry -> pro(entry.document) })))
        }
        state.link?.let {
            root.put("link", JSONObject().put("regularParent", it.regularOrigin?.sha.orEmpty())
                .put("proParent", it.proOrigin?.sha.orEmpty()).put("derivative", it.derivative?.sha.orEmpty())
                .put("width", it.derivative?.size?.width ?: 0).put("height", it.derivative?.size?.height ?: 0))
        }
        return sha(root.toString())
    }

    private fun refJson(ref: NativeWorkRef) = JSONObject().put("id", ref.id).put("revision", ref.revision)
    private fun refFrom(json: JSONObject) = NativeWorkRef(json.getString("id"), json.getLong("revision"))
    private fun namedJson(ref: NamedProjectRef, manifest: NativeManifestRef) = JSONObject()
        .put("id", ref.id).put("name", ref.name).put("version", ref.version).put("manifest", manifest.sha)
    private fun namedFrom(json: JSONObject, kind: ProjectKind) =
        NamedProjectRef(kind, json.getString("id"), json.getString("name"), json.getString("version"))

    private fun sha(bytes: ByteArray) = NamedProjectIdentity.version(bytes)
    private fun sha(text: String) = sha(text.toByteArray(Charsets.UTF_8))
    private fun managedHeap() = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    private fun <T> ok(result: NativeWorkResult<T>): T = when (result) {
        is NativeWorkResult.Ok -> result.value
        is NativeWorkResult.Failed -> error("Native custody failed: ${result.reason}")
    }

    private fun saved(result: ProjectSaveResult): NamedProjectRef = when (result) {
        is ProjectSaveResult.Saved -> result.project
        else -> error("Named custody failed: $result")
    }

    private companion object {
        const val TAG = "GzU1Process"
        const val STANDALONE_TAG = "GzR12Process"
        val PNG_EXPORT_MARKER = byteArrayOf(31, 47, 59, 71)
        const val P04_TAG = "GzP04CanvasProcess"
        const val P04_PROJECT = "P04 cold zero-layer canvas"
        const val P02_TAG = "GzP02GroupProcess"
        const val P02_PROJECT = "P02 cold grouped mask"
        const val P02_GROUP = "P02 isolated group"
        const val P02_CLIP = "P02 blue clip"
        const val REGULAR_CANVAS = "Photo editing canvas. Tap to hide or show tools."
        const val STANDALONE_WIDTH = 320
        const val STANDALONE_HEIGHT = 240
        val standaloneColors = listOf(
            Color.rgb(183, 43, 51), Color.rgb(41, 158, 81),
            Color.rgb(55, 84, 193), Color.rgb(219, 166, 53)
        )
        const val PHOTO_SAVE = "U1 Process Regular"
        const val PRO_SAVE = "U1 Process Pro"
        const val ACTIVE_ROOT = "process-linked-active"
        const val ACTIVE_REGULAR_OWNER = "process-regular-owner"
        const val ACTIVE_PRO_OWNER = "process-pro-owner"
        const val PARKED_ROOT = "process-parked"
        const val PARKED_OWNER = "process-parked-owner"
        const val RETIRED_ROOT = "process-retired"
        const val RETIRED_OWNER = "process-retired-owner"
        const val BASE_LAYER = "Source red"
        const val OVERLAY_LAYER = "Source green"
        const val PAINT_LAYER = "Native brush"
        const val PARKED_LAYER = "Parked paint"
        const val RETIRED_LAYER = "Must never restore"
    }
}

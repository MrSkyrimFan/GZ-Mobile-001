package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ContentValues
import android.content.Context
import android.app.Activity
import android.content.Intent
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect as WindowRect
import android.net.Uri
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.CurveChannel
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.Looks
import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.PhotoProjectFiles
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageChildPhotoState
import com.greenezone.gzphotoeditor.editor.CropAdjustment
import com.greenezone.gzphotoeditor.ui.CreativeToolState
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageSection
import com.greenezone.gzphotoeditor.ui.DevelopDockTarget
import com.greenezone.gzphotoeditor.ui.EditTab
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import com.greenezone.gzphotoeditor.ui.MixerTarget
import com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Base64
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageChildCheckpointTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun unfinishedTileRestoresItsOwnEditHistoryBeforeAnyParentApply() {
        val activity = rule.activity
        val phase = InstrumentationRegistry.getArguments().getString("gzCollageChildPhase", "full")
        if (phase == "viewport-seed" || phase == "viewport-resume") {
            recoverAcknowledgedChildViewport(resume = phase == "viewport-resume")
            return
        }
        val heldSeed = phase == "held-done-seed"
        val heldResume = phase == "held-done-resume"
        val heldDone = heldSeed || heldResume
        val resume = phase == "resume" || heldResume
        require(heldDone || phase in setOf("full", "seed", "resume"))
        val folder = if (phase == "full") {
            Files.createTempDirectory(activity.cacheDir.toPath(), "collage-child-ui-").toFile()
        } else {
            val name = if (heldDone) "collage-child-held-done-proof" else "collage-child-process-proof"
            File(activity.filesDir, name).also {
                if (resume) check(it.isDirectory) else check(it.mkdir())
            }
        }
        val marker = File(folder, "seed-pid")
        val heldReceipt = File(folder, "held-done")
        val writeAttempts = AtomicInteger()
        val heldBeforeWrite = CompletableDeferred<Unit>()
        val holdPublication = CompletableDeferred<Unit>()
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
        }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val work = mutableStateOf(CollageDocument())
        val safeColor = Color.rgb(39, 84, 133)
        val originalPixels = pixels(safeColor)
        val golden = Looks.all.single { it.name == "Golden" }.grade
        var source: Uri? = null

        fun awaitChild(predicate: (CollageChildRecoveryStore.Draft) -> Boolean) {
            rule.waitUntil(30_000) {
                CollageChildRecoveryStore.read(storage).draft?.let(predicate) == true
            }
        }

        fun heldCollageChip(tag: String, label: String): SemanticsNodeInteraction {
            val strip = hasTestTag(tag)
            val action = hasText(label, substring = false) and hasClickAction()
            rule.onNode(strip).performScrollTo().performScrollToNode(action)
            return rule.onNode(action and hasAnyAncestor(strip)).assertIsDisplayed().assertIsEnabled()
        }

        fun editTileToGolden(label: String) {
            if (heldSeed) {
                heldCollageChip("collage-sections", "Photos").performClick().assertIsSelected()
                heldCollageChip("collage-photos", label).performClick().assertIsSelected()
                heldCollageChip("collage-tile-actions", "Edit selected").performClick()

                val looks = hasTestTag("regular-look-tiles")
                val goldenPreset = hasContentDescription("Preset look Golden", substring = false) and hasClickAction()
                rule.waitUntil(24_000) { rule.onAllNodes(looks).fetchSemanticsNodes().size == 1 }
                val lookStrip = rule.onNode(looks)
                if (!lookStrip.isDisplayed()) lookStrip.performScrollTo()
                lookStrip.performScrollToNode(goldenPreset)
                rule.onNode(goldenPreset and hasAnyAncestor(looks))
                    .assertIsDisplayed().assertIsEnabled().performClick().assertIsSelected()
                return
            }
            choose("collage-sections", "Photos")
            tap(label)
            choose("collage-tile-actions", "Edit selected")
            waitText("Golden")
            tap("Golden")
        }

        try {
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val document = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(document.value, {
                            document.value = it
                            work.value = it
                        }, {}, {}, session.value, { session.value = it }, beforeCompletedTileWrite = {
                            if (heldDone) {
                                val attempt = writeAttempts.incrementAndGet()
                                if (heldSeed && attempt == 2) {
                                    heldBeforeWrite.complete(Unit)
                                    holdPublication.await()
                                }
                            }
                        })
                    }
                }
            }

            if (!resume) {
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "gz-child-resume-" + UUID.randomUUID() + ".png")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    })).also { source = it }
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalPixels) }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null))
                val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalPixels),
                    originalPixels.size.toLong(), ProPixelSize(48, 48))
                val named = CollageDocument(List(2) { CollagePhoto(uri.toString(), sourceIdentity = identity) })
                assertTrue(CollageStore.save(storage, "Child draft original", named))
                option("Open project…")
                waitText("Child draft original")
                tap("Child draft original")
                dialog("Open")
                waitText("Saved collage opened")
                if (heldSeed) {
                    val first = named.photos.first()
                    editTileToGolden("Photo 1")
                    awaitChild {
                        it.anchor.tileId == first.id && it.child.edits == first.edits.copy(grade = golden) &&
                            it.child.history.undo == listOf(first.edits)
                    }
                    tap("Done")
                    val firstApplied = collageWithGoldenTile(named, 0, golden)
                    rule.waitUntil(30_000) {
                        work.value == firstApplied &&
                            CollageRootRecoveryStore.read(storage).draft?.document == firstApplied
                    }
                    assertEquals(1, writeAttempts.get())
                    assertNull(CollageChildRecoveryStore.read(storage).draft)
                    assertEquals(first.id, CollageTileRecoveryStore.read(storage).draft?.selectedTileId)
                }
                editTileToGolden("Photo 2")
                awaitChild {
                    it.anchor.tileId == named.photos[1].id && it.child.edits.grade == golden &&
                        it.child.history.undo.singleOrNull() == named.photos[1].edits
                }
                if (heldSeed) {
                    val baseline = requireNotNull(CollageStore.loadNamed(storage, "Child draft original"))
                    assertEquals(named, baseline.content)
                    val before = heldDoneCheckpoint(storage)
                    val prior = assertHeldDoneBaseline(before, baseline, golden)
                    rule.runOnIdle { assertEquals(prior, work.value) }
                    tap("Done")
                    rule.waitUntil(30_000) { heldBeforeWrite.isCompleted }
                    waitText("Applying tile edit…")
                    rule.onNodeWithText("Applying tile edit…").assertIsDisplayed()
                    assertEquals("Done reached the existing pre-write hook for the second tile", 2, writeAttempts.get())
                    rule.runOnIdle { assertEquals(prior, work.value) }
                    assertEquals(before, heldDoneCheckpoint(storage))
                    assertEquals(baseline, CollageStore.loadNamed(storage, baseline.project.name))
                    assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
                    val pid = Process.myPid()
                    val receipt = before.identity(baseline.project.version, originalPixels)
                    FileOutputStream(heldReceipt).use {
                        it.write("$pid $receipt\n".toByteArray(Charsets.UTF_8))
                        it.fd.sync()
                    }
                    Log.i("GzCollageChildProcess", "held-done-at-write pid=$pid $receipt")
                    CountDownLatch(1).await(120, TimeUnit.SECONDS)
                    error("The runner did not stop the live Collage Done at its pre-write hook.")
                }
                val receipt = CollageChildRecoveryStore.read(storage)
                val parent = CollageRootRecoveryStore.read(storage)
                assertNotNull(receipt.version)
                assertEquals(receipt.draft?.anchor?.parentVersion, parent.version)
                assertEquals(named, parent.draft?.document)
                rule.runOnIdle { assertEquals(named, work.value) }
                assertNull(CollageTileRecoveryStore.read(storage).draft)
                if (phase == "seed") {
                    marker.writeText(Process.myPid().toString() + "\n" + receipt.version)
                    Log.i("GzCollageChildProcess", "seed pid=" + Process.myPid() + " version=" + receipt.version)
                    return
                }
                rule.runOnIdle { work.value = CollageDocument(); epoch.intValue++ }
            }

            val received = CollageChildRecoveryStore.read(storage)
            val draft = requireNotNull(received.draft)
            val named = requireNotNull(CollageStore.loadNamed(storage, "Child draft original"))
            val uri = Uri.parse(named.content.photos.first().uri).also { source = it }
            if (heldResume) {
                val before = heldDoneCheckpoint(storage)
                val prior = assertHeldDoneBaseline(before, named, golden)
                assertEquals(received, before.child)
                val receipt = before.identity(named.project.version, originalPixels)
                val seed = heldReceipt.readLines().single()
                val seedPid = seed.substringBefore(' ').toInt()
                assertTrue("The seed had a real app PID", seedPid > 0)
                assertNotEquals(seedPid, Process.myPid())
                assertEquals("The exact seed documents and original survived the stop", "$seedPid $receipt", seed)
                assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })

                option("Resume tile editing…")
                waitText("Tile draft resumed")
                rule.runOnIdle { assertEquals(prior, work.value) }
                rule.onNodeWithContentDescription("Undo").assertIsEnabled()
                assertEquals(before.root, CollageRootRecoveryStore.read(storage))
                assertEquals(before.completed, CollageTileRecoveryStore.read(storage))
                tap("Done")

                val applied = collageWithGoldenTile(prior, 1, golden)
                rule.waitUntil(30_000) {
                    work.value == applied && CollageRootRecoveryStore.read(storage).draft?.document == applied
                }
                assertEquals("Fresh Done entered the real pre-write hook once", 1, writeAttempts.get())
                val after = heldDoneCheckpoint(storage)
                val root = requireNotNull(after.root.draft)
                val done = requireNotNull(after.completed.draft)
                val priorRoot = requireNotNull(before.root.draft)
                assertEquals(priorRoot.session.documentId, root.session.documentId)
                assertEquals(priorRoot.session.savedProject, root.session.savedProject)
                assertEquals(priorRoot.session.savedDocument, root.session.savedDocument)
                assertEquals(priorRoot.session.contentRevision + 1, root.session.contentRevision)
                assertEquals(listOf(named.content, prior), root.session.history.undo)
                assertTrue(root.session.history.redo.isEmpty())
                assertEquals(draft.anchor.parentId, done.ownerId)
                assertEquals(draft.anchor.tileId, done.selectedTileId)
                assertEquals(applied, done.document)
                assertNotEquals(before.completed.version, after.completed.version)
                assertEquals(before.resumed, after.resumed)
                assertNull("The applied child's raw pending record is retired", after.child.draft)
                assertEquals(named, CollageStore.loadNamed(storage, named.project.name))

                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.runOnIdle { assertEquals(prior, work.value) }
                rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                rule.waitUntil(30_000) {
                    work.value == applied && CollageRootRecoveryStore.read(storage).draft?.let {
                        it.document == applied && it.session.contentRevision == root.session.contentRevision + 2 &&
                            it.session.history.undo == listOf(named.content, prior) && it.session.history.redo.isEmpty()
                    } == true
                }
                assertEquals(named, CollageStore.loadNamed(storage, named.project.name))
                assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
                Log.i("GzCollageChildProcess",
                    "held-done-reopened seedPid=$seedPid pid=${Process.myPid()} $receipt freshApply=true oneUndo=true")
                return
            }
            if (phase == "resume") {
                val seed = marker.readLines()
                assertNotEquals(seed[0].toInt(), Process.myPid())
                assertEquals(seed[1], received.version)
                Log.i("GzCollageChildProcess", "resume pid=" + Process.myPid() + " oldPid=" + seed[0] +
                    " version=" + received.version)
            }
            assertEquals(named.content.photos[1].id, draft.anchor.tileId)
            val embedded = CollageRootRecoveryStore.read(storage)
            assertEquals(draft.anchor.parentVersion, embedded.version)
            assertEquals(named.content, draft.parent.document)
            assertNull(CollageTileRecoveryStore.read(storage).draft)

            val otherCollage = named.content.copy(photos = named.content.photos.map {
                it.copy(id = UUID.randomUUID().toString())
            })
            val other = CollageRootRecoveryStore.publish(storage, embedded,
                CollageRootRecoveryStore.Draft(otherCollage,
                    CollageWorkspaceSession(entryDocument = otherCollage, contentRevision = 1))) {}
            assertNotEquals(draft.anchor.parentVersion, other.version)
            val resumedSlot = CollageRootRecoveryStore.Slot.RESUMED_TILE
            val third = CollageRootRecoveryStore.publish(storage, CollageRootRecoveryStore.read(storage, resumedSlot),
                CollageRootRecoveryStore.Draft(otherCollage,
                    CollageWorkspaceSession(entryDocument = otherCollage, contentRevision = 1)), resumedSlot) {}
            assertNotEquals(other.draft?.session?.documentId, third.draft?.session?.documentId)
            option("Resume tile editing…")
            waitText("Both collage recovery copies are occupied.", substring = true)
            dialog("Keep editing")
            assertEquals(received, CollageChildRecoveryStore.read(storage))
            assertEquals(other, CollageRootRecoveryStore.read(storage))
            assertEquals(third, CollageRootRecoveryStore.read(storage, resumedSlot))
            assertNotNull(CollageRootRecoveryStore.discardOwned(storage,
                checkNotNull(third.draft).session.documentId, third.version, resumedSlot))

            assertThrows(IllegalStateException::class.java) {
                CollageChildRecoveryStore.publish(storage, received.version,
                    draft.copy(child = draft.child.copy(editorOwner = UUID.randomUUID().toString()))) {}
            }
            assertEquals(received, CollageChildRecoveryStore.read(storage))

            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(pixels(Color.RED)) }
            option("Resume tile editing…")
            waitText("Work preserved")
            dialog("Keep editing")
            rule.runOnIdle { assertEquals(CollageDocument(), work.value) }
            assertEquals(received, CollageChildRecoveryStore.read(storage))

            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalPixels) }
            option("Resume tile editing…")
            waitText("Tile draft resumed")
            rule.runOnIdle { assertEquals(named.content, work.value) }
            assertEquals(other, CollageRootRecoveryStore.read(storage))
            assertNull(CollageTileRecoveryStore.read(storage).draft)
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            awaitChild {
                it.child.editorOwner == draft.child.editorOwner &&
                    it.child.edits == named.content.photos[1].edits &&
                    it.child.history.redo.singleOrNull() == draft.child.edits
            }
            assertEquals(other, CollageRootRecoveryStore.read(storage))
            assertEquals(draft.anchor.completedTileVersion,
                CollageChildRecoveryStore.read(storage).draft?.anchor?.completedTileVersion)
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            awaitChild { it.child.editorOwner == draft.child.editorOwner && it.child.edits == draft.child.edits }
            rule.waitForIdle()
            val lastDraft = CollageChildRecoveryStore.read(storage)
            val blockedPublication = File(folder, "gz_collage_last_tile.new")
            assertTrue(blockedPublication.mkdir())
            try {
                tap("Done")
                waitText("Work preserved")
                dialog("Keep editing")
                assertEquals(lastDraft, CollageChildRecoveryStore.read(storage))
                assertEquals(other, CollageRootRecoveryStore.read(storage))
                assertNull(CollageTileRecoveryStore.read(storage).draft)
                assertEquals(named.content, work.value)
            } finally { assertTrue(blockedPublication.delete()) }
            tap("Done")
            rule.waitUntil(30_000) { work.value.photos.getOrNull(1)?.edits == draft.child.edits }
            val applied = work.value
            assertEquals(named.content.photos[0], applied.photos[0])
            assertEquals(named.content.photos[1].copy(edits = draft.child.edits), applied.photos[1])
            assertEquals(applied, CollageTileRecoveryStore.read(storage).draft?.document)
            rule.waitUntil(30_000) {
                CollageRootRecoveryStore.read(storage, resumedSlot).draft?.document == applied
            }
            assertEquals(other, CollageRootRecoveryStore.read(storage))
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            assertEquals(named, CollageStore.loadNamed(storage, named.project.name))
            assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(named.content, work.value) }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.waitUntil(30_000) {
                val resumed = CollageRootRecoveryStore.read(storage, resumedSlot).draft
                resumed != null && resumed.document == applied &&
                    resumed.session.contentRevision > draft.parent.session.contentRevision + 1
            }
            val kept = CollageRootRecoveryStore.read(storage, resumedSlot)
            rule.runOnIdle { work.value = CollageDocument(); epoch.intValue++ }
            option("Recover collage…")
            waitText("Recover a collage")
            dialog("Recent collage")
            waitText("Collage recovered")
            rule.waitUntil(30_000) { work.value == otherCollage }
            rule.runOnIdle { assertEquals(otherCollage, work.value) }
            assertEquals(kept, CollageRootRecoveryStore.read(storage, resumedSlot))
            option("Recover collage…")
            waitText("Recover a collage")
            dialog("Collage from resumed tile · Child draft original")
            waitText("Collage recovered")
            rule.waitUntil(30_000) { work.value == applied }
            rule.runOnIdle { assertEquals(applied, work.value) }
            assertEquals(other, CollageRootRecoveryStore.read(storage))

            rule.runOnIdle { work.value = CollageDocument(); epoch.intValue++ }
            option("Recover last tile edit…")
            waitText("Last tile edit recovered")
            rule.waitUntil(30_000) { work.value == applied }
            rule.runOnIdle { assertEquals(applied, work.value) }
            assertEquals(kept, CollageRootRecoveryStore.read(storage, resumedSlot))
            assertEquals(other, CollageRootRecoveryStore.read(storage))

            rule.runOnIdle { work.value = CollageDocument(); mounted.value = false }
            rule.waitForIdle()
            assertNotNull(CollageRootRecoveryStore.discardOwned(storage,
                checkNotNull(kept.draft).session.documentId, kept.version, resumedSlot))
            rule.runOnIdle { epoch.intValue++; mounted.value = true }
            option("Recover last tile edit…")
            waitText("Last tile edit recovered")
            rule.waitUntil(30_000) { work.value == applied }
            rule.runOnIdle { assertEquals(applied, work.value) }
            rule.waitUntil(30_000) {
                val restored = CollageRootRecoveryStore.read(storage, resumedSlot).draft
                restored != null && restored.document == applied &&
                    restored.session.recoveredTileVersion == CollageTileRecoveryStore.read(storage).version
            }
            assertEquals(other, CollageRootRecoveryStore.read(storage))
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            if (phase != "seed" || !marker.isFile) {
                source?.let { resolver.delete(it, null, null) }
                folder.deleteRecursively()
            }
        }
    }

    private fun recoverAcknowledgedChildViewport(resume: Boolean) {
        val activity = rule.activity
        val folder = File(activity.filesDir, "collage-child-viewport-proof")
        if (resume) check(folder.isDirectory) else check(folder.mkdir())
        val receipt = File(folder, "viewport")
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
        }
        val resolver = activity.contentResolver
        val originalPixels = pixels(Color.rgb(39, 84, 133))
        val originalSha = NamedProjectIdentity.version(originalPixels)
        val originalIdentity = ProMaskSourceRef(originalSha, originalPixels.size.toLong(), ProPixelSize(48, 48))
        val name = "Child viewport original"
        val golden = Looks.all.single { it.name == "Golden" }.grade
        val mounted = mutableStateOf(true)
        val work = mutableStateOf(CollageDocument())
        val applyAttempts = AtomicInteger()
        val canvasDescription = "Photo editing canvas. Tap to hide or show tools."
        var source: Uri? = null

        fun mountedView(): NativeRegularViewport? =
            rule.onAllNodesWithContentDescription(canvasDescription, substring = false)
                .fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(RegularCanvasViewportKey)

        fun photoChip(tag: String, label: String): SemanticsNodeInteraction {
            val strip = hasTestTag(tag)
            val action = hasText(label, substring = false) and hasClickAction()
            rule.onNode(strip).performScrollTo().performScrollToNode(action)
            return rule.onNode(action and hasAnyAncestor(strip)).assertIsDisplayed().assertIsEnabled()
        }

        fun readyChild(
            named: NamedProject<CollageDocument>, accepts: (CollageChildRecoveryStore.Snapshot) -> Boolean
        ): HeldDoneCheckpoint {
            var last: HeldDoneCheckpoint? = null
            try {
                rule.waitUntil(30_000) {
                    val current = heldDoneCheckpoint(storage)
                    last = current
                    val root = current.root.draft
                    val child = current.child.draft
                    root != null && root.document == named.content &&
                        root.session.savedProject == named.project && root.session.savedDocument == named.content &&
                        current.resumed.draft == null && current.resumed.version == null &&
                        current.completed.draft == null && current.completed.version == null &&
                        current.child.version != null && child != null && child.parent == root &&
                        child.anchor.parentVersion == current.root.version &&
                        child.anchor.completedTileVersion == null && child.anchor.parentId == root.session.documentId &&
                        child.anchor.tileId == named.content.photos[1].id &&
                        child.anchor.tileRevision == (root.session.tileRevisions[child.anchor.tileId] ?: 0L) &&
                        child.child.editorOwner.isNotBlank() && child.child.uri == named.content.photos[1].uri &&
                        child.child.source == originalIdentity && child.child.tool == EditTab.LOOKS.name &&
                        child.child.clean == named.content.photos[1].edits && child.child.saved == null &&
                        child.child.edits == named.content.photos[1].edits.copy(grade = golden) &&
                        child.child.history == EditHistory(undo = listOf(named.content.photos[1].edits)) &&
                        accepts(current.child)
                }
            } catch (error: ComposeTimeoutException) {
                val state = last?.child?.draft?.child
                throw AssertionError("Pending viewport checkpoint did not settle: root=${last?.root?.version} " +
                    "child=${last?.child?.version} tile=${last?.child?.draft?.anchor?.tileId} " +
                    "tool=${state?.tool} rawView=${state?.zoom}/${state?.panX}/${state?.panY}", error)
            }
            return checkNotNull(last)
        }

        try {
            rule.setContent {
                if (mounted.value) {
                    val document = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(document.value, {
                            document.value = it
                            work.value = it
                        }, {}, {}, session.value, { session.value = it }, beforeCompletedTileWrite = {
                            applyAttempts.incrementAndGet()
                        })
                    }
                }
            }

            if (!resume) {
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "gz-child-viewport-" + UUID.randomUUID() + ".png")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    })).also { source = it }
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalPixels) }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null))
                val document = CollageDocument(List(2) {
                    CollagePhoto(uri.toString(), sourceIdentity = originalIdentity)
                })
                assertTrue(CollageStore.save(storage, name, document))
                val named = requireNotNull(CollageStore.loadNamed(storage, name))
                option("Open project…")
                waitText(name)
                tap(name)
                dialog("Open")
                waitText("Saved collage opened")
                photoChip("collage-sections", "Photos").performClick().assertIsSelected()
                photoChip("collage-photos", "Photo 2").performClick().assertIsSelected()
                photoChip("collage-tile-actions", "Edit selected").performClick()
                val looks = hasTestTag("regular-look-tiles")
                val goldenPreset = hasContentDescription("Preset look Golden", substring = false) and hasClickAction()
                rule.waitUntil(24_000) { rule.onAllNodes(looks).fetchSemanticsNodes().size == 1 }
                val strip = rule.onNode(looks)
                if (!strip.isDisplayed()) strip.performScrollTo()
                strip.performScrollToNode(goldenPreset)
                rule.onNode(goldenPreset and hasAnyAncestor(looks))
                    .assertIsDisplayed().assertIsEnabled().performClick().assertIsSelected()

                val fit = readyChild(named) { snapshot ->
                    val child = requireNotNull(snapshot.draft).child
                    child.zoom == 1f && child.panX == 0f && child.panY == 0f
                }
                assertEquals(NativeRegularViewport(EditTab.LOOKS.name, 1f, 0f, 0f), mountedView())
                var intended: IntendedChildViewport? = null
                rule.onNodeWithContentDescription(canvasDescription, substring = false)
                    .assertIsDisplayed().performTouchInput {
                        val span = minOf(width, height).toFloat()
                        check(span > 0f)
                        val initial = Offset(span * .11f, 0f)
                        val spread = Offset(span * .18f, 0f)
                        val translation = Offset(span * .05f, span * .035f)
                        intended = IntendedChildViewport(width, height, spread.x / initial.x,
                            translation.x, translation.y)
                        down(0, center - initial)
                        down(1, center + initial)
                        updatePointerTo(0, center + translation - spread)
                        updatePointerTo(1, center + translation + spread)
                        move()
                        up(0)
                        up(1)
                    }
                val expected = requireNotNull(intended)
                rule.onNodeWithText("Fit canvas", substring = false).assertIsDisplayed()
                val before = readyChild(named) { snapshot ->
                    snapshot.version != fit.child.version &&
                        expected.matchesRaw(requireNotNull(snapshot.draft).child)
                }
                val settled = requireNotNull(before.child.draft).child
                val originalDraft = requireNotNull(fit.child.draft)
                assertEquals(originalDraft.copy(child = originalDraft.child.copy(
                    zoom = settled.zoom, panX = settled.panX, panY = settled.panY)), before.child.draft)
                assertEquals(fit.root, before.root)
                assertEquals(fit.completed, before.completed)
                assertEquals(fit.resumed, before.resumed)
                val view = mountedView()
                assertTrue("Gesture did not produce the requested child viewport: expected=$expected actual=$view",
                    expected.matchesMounted(view))
                rule.runOnIdle { assertEquals(named.content, work.value) }
                assertEquals(0, applyAttempts.get())
                assertEquals(named, CollageStore.loadNamed(storage, name))
                assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })

                val payload = expected.encode().toByteArray(Charsets.UTF_8)
                val identity = pendingViewportIdentity(before, named, originalSha, payload)
                val pid = Process.myPid()
                FileOutputStream(receipt).use {
                    it.write("$pid $identity\n".toByteArray(Charsets.UTF_8))
                    it.write(payload)
                    it.fd.sync()
                }
                Log.i("GzCollageChildProcess", "viewport-seed-ready pid=$pid $identity")
                CountDownLatch(1).await(120, TimeUnit.SECONDS)
                error("The runner did not stop the live acknowledged Collage viewport seed.")
            }

            val named = requireNotNull(CollageStore.loadNamed(storage, name))
            val uri = Uri.parse(named.content.photos[1].uri).also { source = it }
            val lines = receipt.readLines()
            assertEquals(2, lines.size)
            val payload = lines[1].toByteArray(Charsets.UTF_8)
            val expected = IntendedChildViewport.decode(lines[1])
            val seedPid = lines[0].substringBefore(' ').toInt()
            assertTrue(seedPid > 0)
            assertNotEquals(seedPid, Process.myPid())
            val before = readyChild(named) { expected.matchesRaw(requireNotNull(it.draft).child) }
            val identity = pendingViewportIdentity(before, named, originalSha, payload)
            assertEquals("$seedPid $identity", lines[0])
            assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            rule.runOnIdle { assertEquals(CollageDocument(), work.value) }

            option("Resume tile editing…")
            waitText("Tile draft resumed")
            var settled: NativeRegularViewport? = null
            try {
                rule.waitUntil(30_000) {
                    settled = mountedView()
                    expected.matchesMounted(settled)
                }
            } catch (error: ComposeTimeoutException) {
                throw AssertionError("The resumed mounted child viewport did not settle: " +
                    "expected=$expected actual=$settled", error)
            }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            rule.runOnIdle { assertEquals(named.content, work.value) }
            assertEquals(before, heldDoneCheckpoint(storage))
            assertEquals(0, applyAttempts.get())
            assertEquals(named, CollageStore.loadNamed(storage, name))
            assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            Log.i("GzCollageChildProcess",
                "viewport-reopened seedPid=$seedPid pid=${Process.myPid()} $identity noApply=true")
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            source?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun pendingViewportIdentity(
        snapshot: HeldDoneCheckpoint, named: NamedProject<CollageDocument>, originalSha: String, viewport: ByteArray
    ): String =
        "root=${requireNotNull(snapshot.root.version)} resumed=absent completed=absent " +
            "child=${requireNotNull(snapshot.child.version)} named=${named.project.version} original=$originalSha " +
            "viewport=${NamedProjectIdentity.version(viewport)}"

    private data class IntendedChildViewport(
        val width: Int, val height: Int, val zoom: Float, val panX: Float, val panY: Float
    ) {
        init {
            require(width > 0 && height > 0 && zoom in 1.4f..1.8f && panX > 0 && panY > 0)
        }

        fun matchesRaw(state: CollageChildPhotoState): Boolean =
            state.zoom > 1.05f && state.panX > 0 && state.panY > 0 &&
                abs(state.zoom - zoom) <= .01f && abs(state.panX - panX) <= 1f && abs(state.panY - panY) <= 1f

        fun matchesMounted(view: NativeRegularViewport?): Boolean =
            view != null && view.zoom > 1.05f && view.panX > 0 && view.panY > 0 &&
                abs(view.zoom - zoom) <= .01f &&
                abs(view.panX - panX / width) <= 1f / width && abs(view.panY - panY / height) <= 1f / height &&
                view.copy(zoom = 1f, panX = 0f, panY = 0f) == NativeRegularViewport(EditTab.LOOKS.name, 1f, 0f, 0f)

        fun encode(): String = JSONObject().put("width", width).put("height", height)
            .put("zoom", zoom.toDouble()).put("panX", panX.toDouble()).put("panY", panY.toDouble()).toString()

        companion object {
            fun decode(value: String): IntendedChildViewport = JSONObject(value).let {
                IntendedChildViewport(it.getInt("width"), it.getInt("height"), it.getDouble("zoom").toFloat(),
                    it.getDouble("panX").toFloat(), it.getDouble("panY").toFloat())
            }
        }
    }

    private data class HeldDoneCheckpoint(
        val root: CollageRootRecoveryStore.Snapshot,
        val resumed: CollageRootRecoveryStore.Snapshot,
        val completed: CollageTileRecoveryStore.Snapshot,
        val child: CollageChildRecoveryStore.Snapshot
    ) {
        fun identity(namedVersion: String, original: ByteArray) =
            "root=${requireNotNull(root.version)} resumed=${resumed.version ?: "absent"} " +
                "completed=${requireNotNull(completed.version)} child=${requireNotNull(child.version)} " +
                "named=$namedVersion original=${NamedProjectIdentity.version(original)}"
    }

    private fun heldDoneCheckpoint(storage: Context) = HeldDoneCheckpoint(
        CollageRootRecoveryStore.read(storage),
        CollageRootRecoveryStore.read(storage, CollageRootRecoveryStore.Slot.RESUMED_TILE),
        CollageTileRecoveryStore.read(storage),
        CollageChildRecoveryStore.read(storage)
    )

    private fun collageWithGoldenTile(document: CollageDocument, index: Int, grade: Grade): CollageDocument =
        document.copy(photos = document.photos.mapIndexed { photoIndex, photo ->
            if (photoIndex == index) photo.copy(edits = photo.edits.copy(grade = grade)) else photo
        })

    private fun assertHeldDoneBaseline(
        checkpoint: HeldDoneCheckpoint,
        named: NamedProject<CollageDocument>,
        golden: Grade
    ): CollageDocument {
        val original = named.content
        val prior = collageWithGoldenTile(original, 0, golden)
        val root = requireNotNull(checkpoint.root.draft)
        val completed = requireNotNull(checkpoint.completed.draft)
        val pending = requireNotNull(checkpoint.child.draft)
        val tile = original.photos[1]
        assertEquals(prior, root.document)
        assertEquals(named.project, root.session.savedProject)
        assertEquals(original, root.session.savedDocument)
        assertEquals(listOf(original), root.session.history.undo)
        assertTrue(root.session.history.redo.isEmpty())
        assertNull(checkpoint.resumed.draft)
        assertNull(checkpoint.resumed.version)
        assertEquals(root.session.documentId, completed.ownerId)
        assertEquals(original.photos.first().id, completed.selectedTileId)
        assertEquals(prior, completed.document)
        assertEquals(checkpoint.root.version, pending.anchor.parentVersion)
        assertEquals(checkpoint.completed.version, pending.anchor.completedTileVersion)
        assertEquals(root.session.documentId, pending.anchor.parentId)
        assertEquals(tile.id, pending.anchor.tileId)
        assertEquals(root.session.tileRevisions[tile.id] ?: 0L, pending.anchor.tileRevision)
        assertTrue(pending.child.editorOwner.isNotBlank())
        assertEquals(root, pending.parent)
        assertEquals(tile.uri, pending.child.uri)
        assertEquals(tile.sourceIdentity, pending.child.source)
        assertEquals(tile.edits.copy(grade = golden), pending.child.edits)
        assertEquals(listOf(tile.edits), pending.child.history.undo)
        assertTrue(pending.child.history.redo.isEmpty())
        return prior
    }

    @Test fun unfinishedTileResumesItsOrangeSaturationControlBeforeApplyingOnlyThatTile() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-child-mix-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val work = mutableStateOf(CollageDocument())
        val originalPixels = pixels(Color.rgb(110, 82, 45))
        val golden = Looks.all.single { it.name == "Golden" }.grade
        val target = MixerTarget(ColorBand.ORANGE, 1)
        val name = "Pending tile Mix base"
        var source: Uri? = null

        fun awaitChild(predicate: (CollageChildRecoveryStore.Draft) -> Boolean): CollageChildRecoveryStore.Snapshot {
            var found: CollageChildRecoveryStore.Snapshot? = null
            rule.waitUntil(30_000) {
                val checkpoint = CollageChildRecoveryStore.read(storage)
                if (checkpoint.draft?.let(predicate) == true) found = checkpoint
                found != null
            }
            return requireNotNull(found)
        }

        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-mix-" + UUID.randomUUID() + ".png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                })).also { source = it }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalPixels) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalPixels),
                originalPixels.size.toLong(), ProPixelSize(48, 48))
            val parent = CollageDocument(List(2) { CollagePhoto(uri.toString(), sourceIdentity = identity) })
            assertTrue(CollageStore.save(storage, name, parent))
            val named = requireNotNull(CollageStore.loadNamed(storage, name))

            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val document = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(document.value, {
                            document.value = it
                            work.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            option("Open project…")
            waitText(name)
            tap(name)
            dialog("Open")
            waitText("Saved collage opened")
            choose("collage-sections", "Photos")
            tap("Photo 2")
            choose("collage-tile-actions", "Edit selected")
            waitText("Golden")
            tap("Golden")
            awaitChild { it.anchor.tileId == parent.photos[1].id && it.child.edits.grade == golden }
            choose("photo-tools", "Mix")
            val before = awaitChild { it.child.tool == "MIXER" && it.child.edits.grade == golden }
            val beforeDraft = requireNotNull(before.draft)
            assertEquals(listOf(parent.photos[1].edits), beforeDraft.child.history.undo)
            assertTrue(beforeDraft.child.history.redo.isEmpty())

            tap("Orange")
            tap("Saturation")
            val selected = awaitChild { it.child.mixerTarget == target }
            val pending = requireNotNull(selected.draft)
            assertNotEquals(before.version, selected.version)
            assertEquals(beforeDraft.copy(child = beforeDraft.child.copy(mixerTarget = target)), pending)
            assertEquals(parent, pending.parent.document)
            assertNull(CollageTileRecoveryStore.read(storage).draft)
            rule.runOnIdle { assertEquals(parent, work.value) }

            rule.runOnIdle { work.value = CollageDocument(); epoch.intValue++ }
            option("Resume tile editing…")
            waitText("Tile draft resumed")
            rule.onNodeWithText("Orange", substring = false).assertIsDisplayed().assertIsSelected()
            rule.onNodeWithText("Saturation", substring = false).assertIsDisplayed().assertIsSelected()
            val orange = rule.onNodeWithContentDescription("Adjust Orange saturation", substring = false)
                .assertIsDisplayed().assertIsEnabled()
            rule.onNodeWithContentDescription("Adjust Red hue", substring = false).assertDoesNotExist()
            rule.runOnIdle { assertEquals(parent, work.value) }
            assertEquals(pending, CollageChildRecoveryStore.read(storage).draft)
            assertNull(CollageTileRecoveryStore.read(storage).draft)

            val prior = pending.child.edits
            val adjusted = prior.copy(grade = prior.grade.copy(colorMix = prior.grade.colorMix.mapIndexed { index, mix ->
                if (index == ColorBand.ORANGE.ordinal) mix.copy(saturation = -1f) else mix
            }))
            assertNotEquals(prior, adjusted)
            orange.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(-1f)) }
            val advanced = requireNotNull(awaitChild { it.child.edits == adjusted }.draft)
            assertEquals(pending.anchor, advanced.anchor)
            assertEquals(pending.child.copy(revision = pending.child.revision + 1, edits = adjusted,
                activeLook = "custom", history = EditHistory(pending.child.history.undo + prior, emptyList())), advanced.child)
            rule.runOnIdle { assertEquals(parent, work.value) }
            assertNull(CollageTileRecoveryStore.read(storage).draft)

            tap("Done")
            val applied = parent.copy(photos = listOf(parent.photos[0], parent.photos[1].copy(edits = adjusted)))
            rule.waitUntil(30_000) { work.value == applied }
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(parent.photos[1].id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            assertEquals(named, CollageStore.loadNamed(storage, name))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(parent, work.value) }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(applied, work.value) }
            assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            source?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun editSelectedNamesBothTilesAndResumesOnlyTheSavedDraft() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-child-choice-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val work = mutableStateOf(CollageDocument())
        val originalPixels = pixels(Color.rgb(39, 84, 133))
        val golden = Looks.all.single { it.name == "Golden" }.grade
        val name = "Tile draft chooser base"
        var source: Uri? = null

        fun openPhotosSection() {
            val sections = hasTestTag("collage-sections")
            val photos = hasText("Photos", substring = false)
            rule.onNode(sections).performScrollToNode(photos)
            val chip = rule.onNode(photos and hasAnyAncestor(sections))
            if (!chip.isDisplayed()) chip.performScrollTo()
            chip.assertIsDisplayed().assertIsEnabled().performClick()
        }

        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-tile-choice-" + UUID.randomUUID() + ".png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                })).also { source = it }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalPixels) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalPixels),
                originalPixels.size.toLong(), ProPixelSize(48, 48))
            val savedTile = CollagePhoto(uri.toString(), sourceIdentity = identity)
            val selectedTile = CollagePhoto(uri.toString(), sourceIdentity = identity)
            assertNotEquals(savedTile.id, selectedTile.id)
            val parent = CollageDocument(listOf(savedTile, selectedTile))
            assertTrue(CollageStore.save(storage, name, parent))
            val named = requireNotNull(CollageStore.loadNamed(storage, name))

            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val document = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(document.value, {
                            document.value = it
                            work.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            option("Open project…")
            waitText(name)
            tap(name)
            dialog("Open")
            waitText("Saved collage opened")
            openPhotosSection()
            choose("collage-photos", "Photo 1")
            choose("collage-tile-actions", "Edit selected")
            waitText("Golden")
            tap("Golden")
            val savedEdits = savedTile.edits.copy(grade = golden)
            rule.waitUntil(30_000) {
                CollageChildRecoveryStore.read(storage).draft?.let {
                    it.anchor.tileId == savedTile.id && it.child.edits == savedEdits &&
                        it.child.history.undo.singleOrNull() == savedTile.edits
                } == true
            }
            val pending = CollageChildRecoveryStore.read(storage)
            val draft = requireNotNull(pending.draft)
            assertNotNull(pending.version)
            assertEquals(parent, draft.parent.document)
            val parentBefore = CollageRootRecoveryStore.read(storage)
            assertEquals(draft.anchor.parentVersion, parentBefore.version)
            assertEquals(draft.parent, parentBefore.draft)
            val completedBefore = CollageTileRecoveryStore.read(storage)
            assertNull(completedBefore.draft)
            rule.runOnIdle { assertEquals(parent, work.value) }

            rule.runOnIdle { work.value = CollageDocument(); epoch.intValue++ }
            option("Recover collage…")
            waitText("Collage recovered")
            openPhotosSection()
            choose("collage-photos", "Photo 2")
            rule.onNodeWithText("Photo 2", substring = false).assertIsDisplayed().assertIsSelected()

            fun showChoice() {
                choose("collage-tile-actions", "Edit selected")
                waitText("An unfinished tile is saved")
                rule.onNode(hasText("Selected for editing: Photo 2", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed()
                rule.onNode(hasText("Saved draft: Photo 1", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed()
            }
            showChoice()
            dialog("Cancel")
            rule.onNodeWithText("An unfinished tile is saved", substring = false).assertDoesNotExist()
            rule.onNodeWithText("Photo 2", substring = false).assertIsDisplayed().assertIsSelected()
            assertEquals(pending, CollageChildRecoveryStore.read(storage))
            assertEquals(parentBefore, CollageRootRecoveryStore.read(storage))
            assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
            assertEquals(named, CollageStore.loadNamed(storage, name))
            rule.runOnIdle { assertEquals(parent, work.value) }

            showChoice()
            dialog("Resume saved draft")
            waitText("Tile draft resumed")
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            rule.runOnIdle { assertEquals(parent, work.value) }
            assertEquals(draft.anchor, CollageChildRecoveryStore.read(storage).draft?.anchor)
            tap("Done")
            val applied = parent.copy(photos = listOf(savedTile.copy(edits = savedEdits), selectedTile))
            rule.waitUntil(30_000) { work.value == applied }
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(draft.anchor.parentId, completed.ownerId)
            assertEquals(savedTile.id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            assertEquals(named, CollageStore.loadNamed(storage, name))
            assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            source?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun discardingATileDraftKeepsNamedProjectsAndOpensTheSelectedTile() {
        val activity = rule.activity
        val original = pixels(Color.rgb(39, 84, 133))
        val collageName = "Collage with two tiles"
        val photoName = "Separately saved photo"

        RegularDngWorkspace(activity).use { fixture ->
            val storage = fixture.storage
            val uri = fixture.png("collage-draft-discard", original)
            assertEquals(1, activity.contentResolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(original),
                original.size.toLong(), ProPixelSize(48, 48))
            val draftTile = CollagePhoto(uri.toString(), sourceIdentity = identity)
            val selectedTile = CollagePhoto(uri.toString(), edits = EditDocument(grade = Grade(exposure = .25f)),
                sourceIdentity = identity)
            assertNotEquals(draftTile.id, selectedTile.id)
            val parent = CollageDocument(listOf(draftTile, selectedTile))
            assertTrue(CollageStore.save(storage, collageName, parent))
            val namedParent = requireNotNull(CollageStore.loadNamed(storage, collageName))
            assertEquals(parent, namedParent.content)
            val cleanPhoto = EditDocument(grade = Grade(exposure = -.25f))
            assertTrue(ProjectStore.save(storage, photoName, uri, cleanPhoto))
            val namedPhoto = requireNotNull(ProjectStore.loadNamed(storage, photoName))
            assertEquals(uri, namedPhoto.content.image)
            assertEquals(cleanPhoto, namedPhoto.content.document)

            val session = CollageWorkspaceSession(section = CollageSection.TILES, entryDocument = parent,
                savedProject = namedParent.project, savedDocument = parent, contentRevision = 1L)
            val root = CollageRootRecoveryStore.Draft(parent, session)
            val parentSeed = CollageRootRecoveryStore.publish(storage, CollageRootRecoveryStore.read(storage), root) {}
            val child = CollageChildPhotoState(
                editorOwner = UUID.randomUUID().toString(), revision = 3L, uri = uri.toString(), source = identity,
                edits = cleanPhoto.copy(grade = Grade(exposure = -.5f)), clean = cleanPhoto,
                history = EditHistory(undo = listOf(cleanPhoto)), saved = namedPhoto.project,
                tool = EditTab.LOOKS.name, activeLook = "custom", selectedPrivacy = 0,
                creative = CreativeToolState(), chromeVisible = true, zoom = 1f, panX = 0f, panY = 0f
            )
            val completedBefore = CollageTileRecoveryStore.read(storage)
            val anchor = CollageChildRecoveryStore.Anchor(requireNotNull(parentSeed.version), completedBefore.version,
                session.documentId, draftTile.id, 0L)
            val savedDraft = CollageChildRecoveryStore.publish(storage, null,
                CollageChildRecoveryStore.Draft(anchor, root, child)) {}
            val work = mutableStateOf(CollageDocument())
            val displayedSession = mutableStateOf(CollageWorkspaceSession())
            val mounted = mutableStateOf(true)

            try {
                rule.setContent {
                    if (mounted.value) {
                        CompositionLocalProvider(LocalContext provides storage) {
                            CollageWorkspaceScreenContent(work.value, { work.value = it }, {}, {},
                                displayedSession.value, { displayedSession.value = it })
                        }
                    }
                }
                option("Recover collage…")
                waitText("Collage recovered")
                choose("collage-photos", "Photo 2")
                rule.onNodeWithText("Photo 2", substring = false).assertIsDisplayed().assertIsSelected()
                val selectedRoot = root.copy(session = session.copy(selectedPhoto = 1))
                rule.waitUntil(24_000) { CollageRootRecoveryStore.read(storage).draft == selectedRoot }
                val rootBeforeDiscard = CollageRootRecoveryStore.read(storage)

                choose("collage-tile-actions", "Edit selected")
                waitText("An unfinished tile is saved")
                val inChooser = hasAnyAncestor(isDialog())
                rule.onNode(hasText("Selected for editing: Photo 2", substring = false) and inChooser)
                    .assertIsDisplayed()
                rule.onNode(hasText("Saved draft: Photo 1", substring = false) and inChooser)
                    .assertIsDisplayed()
                rule.onNode(hasText("Discard draft removes only the unapplied draft for Photo 1 " +
                    "and opens the selected tile. Separately saved photo projects stay intact.",
                    substring = false) and inChooser).performScrollTo().assertIsDisplayed()
                assertEquals(savedDraft, CollageChildRecoveryStore.read(storage))
                rule.onNode(hasText("Discard draft", substring = false) and inChooser)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

                val done = rule.onNode(hasText("Done", substring = false) and isEnabled())
                rule.waitUntil(24_000) { done.isDisplayed() }
                rule.onNodeWithText("An unfinished tile is saved", substring = false).assertDoesNotExist()
                rule.onNodeWithContentDescription("Undo").assertIsDisplayed().assertIsNotEnabled()
                val retired = CollageChildRecoveryStore.read(storage)
                assertNull(retired.draft)
                assertNotNull(retired.version)
                assertNotEquals(savedDraft.version, retired.version)

                // A fresh edit records the actual target even though both tiles use the same original.
                val selectedEdits = selectedTile.edits.copy(grade = Looks.all.single { it.name == "Golden" }.grade)
                tap("Golden")
                rule.waitUntil(30_000) { CollageChildRecoveryStore.read(storage).draft?.child?.edits == selectedEdits }
                val fresh = requireNotNull(CollageChildRecoveryStore.read(storage).draft)
                assertEquals(rootBeforeDiscard.version, fresh.anchor.parentVersion)
                assertEquals(session.documentId, fresh.anchor.parentId)
                assertEquals(selectedTile.id, fresh.anchor.tileId)
                assertNotEquals(child.editorOwner, fresh.child.editorOwner)
                assertEquals(uri.toString(), fresh.child.uri)
                assertEquals(identity, fresh.child.source)
                assertEquals(selectedEdits, fresh.child.edits)
                assertEquals(selectedTile.edits, fresh.child.clean)
                assertEquals(EditHistory(undo = listOf(selectedTile.edits)), fresh.child.history)
                assertNull(fresh.child.saved)

                rule.runOnIdle { assertEquals(parent, work.value) }
                assertEquals(rootBeforeDiscard, CollageRootRecoveryStore.read(storage))
                assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
                assertEquals(namedParent, CollageStore.loadNamed(storage, collageName))
                assertEquals(namedPhoto, ProjectStore.loadNamed(storage, photoName))
                assertArrayEquals(original, fixture.read(uri))
            } finally {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
        }
    }

    @Test fun compactSecondTileBackUnwindsOptionsKeyboardAndNamingBeforeTileDecision() {
        val activity = rule.activity
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = checkNotNull(instrumentation.uiAutomation)
        val serviceInfo = checkNotNull(automation.serviceInfo)
        val originalFlags = serviceInfo.flags
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "compact-tile-back-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val work = mutableStateOf(CollageDocument())
        val parentSession = mutableStateOf(CollageWorkspaceSession())
        val bytes = pixels(Color.rgb(39, 84, 133))
        val parentName = "Compact tile collage"
        val namedPhoto = "Independent saved photo"
        val uncommittedName = "Uncommitted tile name"
        val saveLabel = "Save photo project"
        val decisionTitle = "Apply tile changes?"
        val compactTag = "compact-collage-child-host"
        val density = activity.resources.displayMetrics.density
        val fontScale = 2f
        val minTouch = 48f * density
        var source: Uri? = null
        var mountedFontScale = 0f

        fun compactViewport(step: String): Rect {
            val bounds = rule.onNodeWithTag(compactTag).fetchSemanticsNode().boundsInRoot
            assertEquals("$step width in pixels", 320f * density, bounds.width, 1f)
            assertEquals("$step height in pixels", 360f * density, bounds.height, 1f)
            val actualFontScale = rule.runOnIdle { mountedFontScale }
            assertEquals("$step font scale", fontScale, actualFontScale, 0f)
            Log.i("GzCompactTileBack",
                "$step content ${bounds.width / density}×${bounds.height / density}dp, fontScale=$actualFontScale")
            return bounds
        }

        fun assertReachableTouch(label: String, node: SemanticsNode, viewport: Rect) {
            val position = node.positionInRoot
            val layout = Rect(position.x, position.y, position.x + node.size.width, position.y + node.size.height)
            val clipped = node.boundsInRoot
            val touch = node.touchBoundsInRoot
            val scrollParents = generateSequence(node.parent) { it.parent }.filter {
                SemanticsProperties.HorizontalScrollAxisRange in it.config ||
                    SemanticsProperties.VerticalScrollAxisRange in it.config
            }.toList()
            // Scrollable containers clip on their scroll axis. The compact host or platform window clips both axes.
            val reachable = scrollParents.fold(touch.intersect(viewport)) { area, parent ->
                val clip = parent.boundsInRoot
                val horizontal = SemanticsProperties.HorizontalScrollAxisRange in parent.config
                val vertical = SemanticsProperties.VerticalScrollAxisRange in parent.config
                area.intersect(Rect(
                    if (horizontal) clip.left else area.left, if (vertical) clip.top else area.top,
                    if (horizontal) clip.right else area.right, if (vertical) clip.bottom else area.bottom
                ))
            }
            Log.i("GzCompactTileBack", "$label layout=$layout clipped=$clipped touch=$touch " +
                "reachable=$reachable viewport=$viewport scroll=${scrollParents.map { it.boundsInRoot }}")
            assertTrue("$label needs 48dp of accessible touch area, found $reachable",
                reachable.width + 1f >= minTouch && reachable.height + 1f >= minTouch)
            assertTrue("$label center must be reachable: visual=$clipped touch=$reachable",
                reachable.contains(clipped.center))
        }

        fun compactTarget(label: String, node: SemanticsNodeInteraction, viewport: Rect): SemanticsNodeInteraction {
            val semantics = node.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            val bounds = semantics.boundsInRoot
            assertReachableTouch(label, semantics, viewport)
            assertTrue("$label visible bounds $bounds fall outside $viewport",
                bounds.left >= viewport.left - 1f && bounds.right <= viewport.right + 1f &&
                    bounds.top >= viewport.top - 1f && bounds.bottom <= viewport.bottom + 1f)
            return node
        }

        fun revealCollageChip(
            rowTag: String, label: String, index: Int, viewport: Rect
        ): SemanticsNodeInteraction {
            val dockMatcher = hasTestTag("collage-controls-dock")
            val rowMatcher = hasTestTag(rowTag) and hasAnyAncestor(dockMatcher)
            val actionMatcher = hasText(label, substring = false) and hasClickAction() and hasAnyAncestor(rowMatcher)
            val row = rule.onNode(rowMatcher)
            val action = rule.onNode(actionMatcher)
            try {
                val dock = rule.onNode(dockMatcher).fetchSemanticsNode()
                val reachableDock = dock.boundsInRoot.intersect(viewport)
                assertTrue("$label needs a vertical controls viewport with at least 48dp, found $reachableDock",
                    SemanticsProperties.VerticalScrollAxisRange in dock.config && reachableDock.height + 1f >= minTouch)
                row.performScrollTo()
                row.performScrollToIndex(index)
                action.performScrollTo()
                return compactTarget(label, action, viewport)
            } catch (failure: Throwable) {
                runCatching {
                    val docks = rule.onAllNodes(dockMatcher).fetchSemanticsNodes()
                    val rows = rule.onAllNodes(rowMatcher).fetchSemanticsNodes()
                    val actions = rule.onAllNodes(actionMatcher).fetchSemanticsNodes()
                    val actionBounds = actions.map {
                        "origin=${it.positionInRoot} size=${it.size} clipped=${it.boundsInRoot} touch=${it.touchBoundsInRoot}"
                    }
                    Log.i("GzCompactTileBack", "$label viewport=$viewport " +
                        "dockMatches=${docks.size} dockBounds=${docks.map { it.boundsInRoot }} " +
                        "rowMatches=${rows.size} rowBounds=${rows.map { it.boundsInRoot }} " +
                        "actionMatches=${actions.size} actionBounds=$actionBounds")
                }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
        }

        fun nodeView(node: SemanticsNodeInteraction): View =
            (checkNotNull(node.fetchSemanticsNode().root) as ViewRootForTest).view

        fun awaitWindowFocus(label: String, view: View) {
            rule.waitUntil(label, 15_000) {
                rule.runOnUiThread { view.isAttachedToWindow && view.hasWindowFocus() && view.isLaidOut }
            }
        }

        fun windowTarget(label: String, node: SemanticsNodeInteraction, keyboard: WindowRect? = null) {
            val semantics = node.assertIsDisplayed().fetchSemanticsNode()
            val view = (checkNotNull(semantics.root) as ViewRootForTest).view
            val (root, visible) = rule.runOnUiThread {
                val origin = IntArray(2).also(view::getLocationOnScreen)
                WindowRect(origin[0], origin[1], origin[0] + view.width, origin[1] + view.height) to
                    WindowRect().also(view::getWindowVisibleDisplayFrame)
            }
            fun WindowRect.toComposeRect() = Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
            val bounds = semantics.boundsInRoot.translate(root.left.toFloat(), root.top.toFloat())
            val center = bounds.center
            val screenTouch = semantics.touchBoundsInRoot.translate(root.left.toFloat(), root.top.toFloat())
            val frame = root.toComposeRect().intersect(visible.toComposeRect())
            val reachableFrame = if (keyboard != null && center.y < keyboard.top &&
                screenTouch.left < keyboard.right && screenTouch.right > keyboard.left) {
                Rect(frame.left, frame.top, frame.right, minOf(frame.bottom, keyboard.top.toFloat()))
            } else frame
            assertReachableTouch(label, semantics, reachableFrame.translate(-root.left.toFloat(), -root.top.toFloat()))
            assertTrue("$label target $bounds falls outside its window $root",
                bounds.left >= root.left - 1f && bounds.right <= root.right + 1f &&
                    bounds.top >= root.top - 1f && bounds.bottom <= root.bottom + 1f)
            assertTrue("$label target center is covered: target=$bounds frame=$visible keyboard=$keyboard",
                visible.contains(center.x.toInt(), center.y.toInt()) &&
                    keyboard?.contains(center.x.toInt(), center.y.toInt()) != true)
            Log.i("GzCompactTileBack",
                "$label platform window ${root.width() / density}×${root.height() / density}dp, target=$bounds, keyboard=$keyboard")
        }

        fun dialogText(label: String) = hasText(label, substring = false) and hasAnyAncestor(isDialog())
        fun dialogAction(label: String) = rule.onNode(dialogText(label)).assertIsDisplayed().assertIsEnabled()
        fun systemBack() = instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        fun imeBounds(): WindowRect? = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { WindowRect().also(it::getBoundsInScreen) }?.takeUnless { it.isEmpty }

        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-compact-tile-" + UUID.randomUUID() + ".png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                })).also { source = it }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(bytes), bytes.size.toLong(), ProPixelSize(48, 48))
            val sibling = CollagePhoto(uri.toString(), edits = EditDocument(grade = Grade(exposure = .25f)),
                sourceIdentity = identity)
            val tile = CollagePhoto(uri.toString(), sourceIdentity = identity)
            assertNotEquals(sibling.id, tile.id)
            val parent = CollageDocument(listOf(sibling, tile))
            assertTrue(CollageStore.save(storage, parentName, parent))
            val savedParent = requireNotNull(CollageStore.loadNamed(storage, parentName))
            assertTrue(ProjectStore.save(storage, namedPhoto, uri, sibling.edits))
            val savedPhoto = requireNotNull(ProjectStore.loadNamed(storage, namedPhoto))

            rule.setContent {
                if (mounted.value) {
                    val platformDensity = LocalDensity.current
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalDensity provides Density(platformDensity.density, fontScale)) {
                        val fontScaleInHost = LocalDensity.current.fontScale
                        SideEffect { mountedFontScale = fontScaleInHost }
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            Box(Modifier.requiredSize(320.dp, 360.dp).testTag(compactTag)) {
                                CollageWorkspaceScreenContent(work.value, { work.value = it }, {}, {},
                                    parentSession.value, { parentSession.value = it })
                            }
                        }
                    }
                }
            }
            option("Open project…")
            waitText(parentName)
            tap(parentName)
            dialog("Open")
            waitText("Saved collage opened")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
            }

            val parentViewport = compactViewport("Parent")
            revealCollageChip("collage-sections", "Photos", CollageSection.TILES.ordinal, parentViewport)
                .performTouchInput { click(center) }.assertIsSelected()
            revealCollageChip("collage-photos", "Photo 2", 1, parentViewport)
                .performTouchInput { click(center) }.assertIsSelected()
            revealCollageChip("collage-tile-actions", "Edit selected", 0, parentViewport)
                .performTouchInput { click(center) }

            val controlsMatcher = hasTestTag("regular-compact-controls")
            val lookStrip = hasTestTag("regular-look-tiles") and hasAnyAncestor(controlsMatcher)
            val goldenIndex = Looks.all.indexOfFirst { it.name == "Golden" }
            check(goldenIndex >= 0)
            val goldenText = hasText("Golden", substring = false) and hasAnyAncestor(lookStrip)
            val goldenAction = goldenText and hasClickAction()
            rule.waitUntil("selected tile Looks dock", 15_000) {
                rule.onAllNodes(lookStrip).fetchSemanticsNodes().size == 1
            }
            val childViewport = compactViewport("Selected tile")
            val controls = rule.onNode(controlsMatcher).fetchSemanticsNode()
            val reachableControls = controls.boundsInRoot.intersect(childViewport)
            assertTrue("The selected tile needs a vertical controls viewport with at least 48dp, found $reachableControls",
                SemanticsProperties.VerticalScrollAxisRange in controls.config &&
                    reachableControls.height + 1f >= minTouch)
            val options = rule.onNodeWithTag("workspace-options").assertIsDisplayed().fetchSemanticsNode()
            assertFalse("Options overlaps the selected tile controls", options.boundsInRoot.overlaps(reachableControls))

            val lookFiles = rule.onNode(hasTestTag("regular-look-files") and hasAnyAncestor(controlsMatcher))
                .assert(hasText("Look files…", substring = false)).performScrollTo()
            compactTarget("Look files", lookFiles, childViewport)
            val saveLook = rule.onNode(hasText("Save my look", substring = false) and hasClickAction() and
                hasAnyAncestor(controlsMatcher)).performScrollTo()
            compactTarget("Save my look", saveLook, childViewport)

            val row = rule.onNode(lookStrip)
            val golden = rule.onNode(goldenAction)
            try {
                row.performScrollTo()
                row.performScrollToKey("preset-$goldenIndex")
                rule.waitUntil("one enabled Golden action after preset-key scroll", 15_000) {
                    rule.onAllNodes(goldenAction).fetchSemanticsNodes().singleOrNull()?.let {
                        SemanticsProperties.Disabled !in it.config
                    } == true
                }
                golden.performScrollTo()
                compactTarget("Golden", golden, childViewport).performTouchInput { click(center) }
            } catch (failure: Throwable) {
                runCatching {
                    val strip = row.fetchSemanticsNode()
                    val textMatches = rule.onAllNodes(goldenText).fetchSemanticsNodes().size
                    val unmergedTextMatches = rule.onAllNodes(goldenText, useUnmergedTree = true)
                        .fetchSemanticsNodes().size
                    val actions = rule.onAllNodes(goldenAction).fetchSemanticsNodes()
                    val enabledActions = actions.count { SemanticsProperties.Disabled !in it.config }
                    val actionBounds = actions.map {
                        "origin=${it.positionInRoot} size=${it.size} clipped=${it.boundsInRoot} touch=${it.touchBoundsInRoot}"
                    }
                    Log.i("GzCompactTileBack", "Golden preset-$goldenIndex viewport=$childViewport " +
                        "controls=$reachableControls stripOrigin=${strip.positionInRoot} " +
                        "stripSize=${strip.size} stripClipped=${strip.boundsInRoot} " +
                        "text=$textMatches unmergedText=$unmergedTextMatches actions=${actions.size} " +
                        "enabled=$enabledActions bounds=$actionBounds")
                }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
            val edited = tile.edits.copy(grade = Looks.all[goldenIndex].grade)
            rule.waitUntil("dirty Photo 2 checkpoint", 30_000) {
                CollageChildRecoveryStore.read(storage).draft?.let {
                    it.anchor.tileId == tile.id && it.child.edits == edited &&
                        it.child.clean == tile.edits && it.child.saved == null &&
                        it.child.history.undo.singleOrNull() == tile.edits && it.child.history.redo.isEmpty()
                } == true
            }
            val pending = CollageChildRecoveryStore.read(storage)
            val child = requireNotNull(pending.draft)
            val parentSlot = rule.runOnIdle { parentSession.value.recoverySlot }
            val parentBefore = CollageRootRecoveryStore.read(storage, parentSlot)
            val completedBefore = CollageTileRecoveryStore.read(storage)
            assertNotNull(pending.version)
            assertEquals(uri.toString(), child.child.uri)
            assertEquals(identity, child.child.source)
            assertEquals(parent, child.parent.document)
            assertEquals(child.anchor.parentVersion, parentBefore.version)
            assertEquals(child.parent, parentBefore.draft)
            assertNull(completedBefore.draft)

            fun assertCustody() {
                assertEquals(pending, CollageChildRecoveryStore.read(storage))
                assertEquals(parentBefore, CollageRootRecoveryStore.read(storage, parentSlot))
                assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
                rule.runOnIdle { assertEquals(parent, work.value) }
                assertEquals(savedParent, CollageStore.loadNamed(storage, parentName))
                assertEquals(savedPhoto, ProjectStore.loadNamed(storage, namedPhoto))
                assertNull(ProjectStore.loadNamed(storage, uncommittedName))
                assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }

            val save = rule.onNodeWithTag("workspace-command-save")
            val saveAs = rule.onNodeWithTag("workspace-command-save_as")
            val export = rule.onNodeWithTag("workspace-command-export")
            fun openChildOptions() {
                compactTarget("Child Options", rule.onNodeWithTag("workspace-options"), childViewport)
                    .performTouchInput { click(center) }
                rule.waitUntil("selected tile Options", 15_000) {
                    rule.onAllNodesWithTag("workspace-command-save").fetchSemanticsNodes().size == 1
                }
                awaitWindowFocus("the Options popup", nodeView(save))
            }

            openChildOptions()
            save.performScrollTo().assert(hasText(saveLabel, substring = false)).assertIsEnabled()
            windowTarget("Options Save", save)
            saveAs.performScrollTo().assert(hasText("Save photo project as…", substring = false)).assertIsEnabled()
            windowTarget("Options Save as", saveAs)
            export.performScrollTo().assert(hasText("Export image…", substring = false)).assertIsNotEnabled()
            rule.onNodeWithText("Choose Done and export from the collage.", substring = false, useUnmergedTree = true)
                .assertIsDisplayed()
            windowTarget("Options disabled Export", export)
            export.performTouchInput { click(center) }
            export.assertIsDisplayed().assertIsNotEnabled()

            systemBack()
            rule.waitUntil("Options dismissed and editor focus restored", 15_000) {
                rule.onAllNodesWithTag("workspace-command-save").fetchSemanticsNodes().isEmpty() &&
                    rule.runOnUiThread { activity.window.decorView.hasWindowFocus() }
            }
            rule.onNode(dialogText(decisionTitle)).assertDoesNotExist()
            rule.onNodeWithText("Done", substring = false).assertIsDisplayed().assertIsEnabled()
            assertCustody()

            openChildOptions()
            save.performScrollTo().assertIsEnabled()
            windowTarget("Reopened Options Save", save)
            save.performTouchInput { click(center) }
            val namingTitle = rule.onNode(dialogText(saveLabel))
            val nameField = hasSetTextAction() and hasAnyAncestor(isDialog())
            rule.waitUntil("the tile naming field", 15_000) {
                namingTitle.isDisplayed() && rule.onAllNodes(nameField).fetchSemanticsNodes().size == 1
            }
            val field = rule.onNode(nameField).assertIsDisplayed()
            val nameView = nodeView(field)
            awaitWindowFocus("the tile naming dialog", nameView)
            serviceInfo.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = serviceInfo
            field.performTouchInput { click(center) }
            field.assertIsFocused().performTextReplacement(uncommittedName)
            field.assert(hasText(uncommittedName, substring = false))
            var settledKeyboard: WindowRect? = null
            var settledSince = 0L
            rule.waitUntil("the visible Android keyboard", 15_000) {
                val keyboard = imeBounds()
                val now = SystemClock.uptimeMillis()
                if (keyboard != settledKeyboard) {
                    settledKeyboard = keyboard
                    settledSince = now
                }
                keyboard != null && now - settledSince >= 300L
            }
            val keyboard = checkNotNull(settledKeyboard)
            windowTarget("Naming field with IME", field, keyboard)
            windowTarget("Naming Save with IME", dialogAction("Save"), keyboard)
            windowTarget("Naming Cancel with IME", dialogAction("Cancel"), keyboard)

            systemBack()
            rule.waitUntil("keyboard dismissed alone", 15_000) {
                imeBounds() == null && namingTitle.isDisplayed()
            }
            namingTitle.assertIsDisplayed()
            field.assert(hasText(uncommittedName, substring = false))
            windowTarget("Naming Save after IME Back", dialogAction("Save"))
            rule.onNode(dialogText(decisionTitle)).assertDoesNotExist()

            systemBack()
            rule.waitUntil("naming dismissed and editor focus restored", 15_000) {
                rule.onAllNodes(dialogText(saveLabel)).fetchSemanticsNodes().isEmpty() &&
                    rule.runOnUiThread { activity.window.decorView.hasWindowFocus() }
            }
            rule.onNode(dialogText(decisionTitle)).assertDoesNotExist()
            rule.onNodeWithText("Done", substring = false).assertIsDisplayed().assertIsEnabled()

            systemBack()
            val keep = dialogText("Keep tile draft")
            rule.waitUntil("one tile decision with acknowledged checkpoint", 24_000) {
                rule.onAllNodes(dialogText(decisionTitle)).fetchSemanticsNodes().size == 1 &&
                    rule.onAllNodes(keep and isEnabled()).fetchSemanticsNodes().size == 1
            }
            assertEquals(1, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
            val cancel = dialogAction("Cancel")
            awaitWindowFocus("the tile decision dialog", nodeView(cancel))
            windowTarget("Tile decision Apply", dialogAction("Apply to tile"))
            windowTarget("Tile decision Discard", dialogAction("Discard tile changes"))
            windowTarget("Tile decision Keep", dialogAction("Keep tile draft"))
            windowTarget("Tile decision Cancel", cancel)
            assertCustody()
            cancel.performTouchInput { click(center) }
            rule.waitUntil("tile decision canceled", 15_000) {
                rule.onAllNodes(dialogText(decisionTitle)).fetchSemanticsNodes().isEmpty()
            }
            rule.onNodeWithText("Done", substring = false).assertIsDisplayed().assertIsEnabled()
            val undo = rule.onNodeWithContentDescription("Undo")
            if (!undo.isDisplayed()) undo.performScrollTo()
            undo.assertIsDisplayed().assertIsEnabled()
            rule.onNodeWithContentDescription("Redo").assertIsDisplayed().assertIsNotEnabled()
            assertCustody()
        } finally {
            serviceInfo.flags = originalFlags
            automation.serviceInfo = serviceInfo
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            source?.let { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test fun backKeepsTheExactNamedTileDraftUntilResumeAndExplicitDone() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-keep-tile-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val cache = File(folder, "cache").apply { check(mkdir()) }
        val data = File(folder, "data").apply { check(mkdir()) }
        val preferenceNames = Collections.synchronizedSet(mutableSetOf<String>())
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = cache
            override fun getDataDir() = data
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val scopedName = folder.name + "-" + name
                preferenceNames += scopedName
                return super.getSharedPreferences(scopedName, mode)
            }
        }
        val resolver = activity.contentResolver
        val work = mutableStateOf(CollageDocument())
        val parentSession = mutableStateOf(CollageWorkspaceSession())
        val bytes = pixels(Color.rgb(39, 84, 133))
        val parentName = "Collage before Keep"
        val copyName = "Collage copy B"
        val finalCopyName = "Final collage copy"
        val photoName = "Separate saved tile photo"
        var source: Uri? = null
        var view: ComposeView? = null
        var recomposer: Recomposer? = null
        var lifetime: Job? = null
        var firstFailure: Throwable? = null
        var settled = false

        val sidecars = listOf(".bak", ".new", ".save-pending", ".save-previous",
            ".save-pending.bak", ".save-pending.new", ".save-previous.bak", ".save-previous.new")
        fun requireAbsent(file: File) {
            assertTrue("Expected absence of " + file.path, Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
        }

        fun raw(file: File): ByteArray? {
            sidecars.forEach { requireAbsent(File(file.path + it)) }
            if (Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
            assertTrue("Expected an ordinary settled file at " + file.path,
                Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            check(file.length() in 1L..20_000_012L)
            return file.readBytes()
        }

        fun assertNoExports() {
            for (workspace in listOf("PHOTO", "COLLAGE")) {
                assertNull(raw(File(files, "pending-exports/$workspace.json")))
            }
        }

        data class RawNamed(val ref: NamedProjectRef, val payload: ByteArray, val identity: ByteArray)

        fun namedBytes(kind: ProjectKind, name: String, payload: ByteArray): RawNamed {
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            val identity = requireNotNull(raw(File(files,
                "named-project-identities/" + kind.name.lowercase(Locale.ROOT) + "/$key.id")))
            val id = identity.toString(Charsets.UTF_8)
            assertEquals(id, UUID.fromString(id).toString())
            val version = NamedProjectIdentity.version(payload)
            val reference = NamedProjectRef(kind, id, name, version)
            assertEquals(reference, NamedProjectIdentity.existingReference(storage, kind, name, version))
            return RawNamed(reference, payload, identity)
        }

        fun rawCollage(name: String): RawNamed = synchronized(CollageStore) {
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            namedBytes(ProjectKind.COLLAGE, name, requireNotNull(raw(File(files, "gz_collages/$key.gzc"))))
        }

        data class RawPhoto(val project: RawNamed, val index: ByteArray, val cutover: ByteArray)

        fun rawPhoto(): RawPhoto = synchronized(ProjectStore) {
            val indexFile = PhotoProjectFiles.indexFile(storage)
            val index = requireNotNull(raw(indexFile))
            val cutover = requireNotNull(raw(File(indexFile.parentFile, "cutover")))
            assertArrayEquals("gzphotoeditor.projects.v2\n".toByteArray(Charsets.UTF_8), cutover)
            val json = JSONObject(index.toString(Charsets.UTF_8))
            assertEquals(1, json.getInt("version"))
            val rows = json.getJSONArray("rows")
            assertEquals(1, rows.length())
            val row = rows.getJSONObject(0)
            assertEquals(photoName, row.getString("name"))
            assertTrue(row.getBoolean("readable"))
            val payload = requireNotNull(raw(PhotoProjectFiles.payloadFile(storage, row.getString("generation"))))
            assertEquals(row.getLong("byteCount"), payload.size.toLong())
            val project = namedBytes(ProjectKind.PHOTO, photoName, payload)
            assertEquals(row.getString("id"), project.ref.id)
            assertEquals(row.getString("version"), project.ref.version)
            RawPhoto(project, index, cutover)
        }

        fun assertNamed(expected: RawNamed, actual: RawNamed) {
            assertEquals(expected.ref, actual.ref)
            assertArrayEquals(expected.payload, actual.payload)
            assertArrayEquals(expected.identity, actual.identity)
        }

        data class RecoveryBytes(val root: ByteArray?, val other: ByteArray?, val child: ByteArray?, val tile: ByteArray?)

        fun <T> withRawRecovery(slot: CollageRootRecoveryStore.Slot, use: (RecoveryBytes) -> T): T =
            synchronized(CollageChildRecoveryStore) {
                synchronized(CollageRootRecoveryStore) {
                    synchronized(CollageTileRecoveryStore) {
                        val other = CollageRootRecoveryStore.Slot.entries.single { it != slot }
                        val current = RecoveryBytes(raw(File(files, slot.fileName)), raw(File(files, other.fileName)),
                            raw(File(files, "gz_collage_editing_tile")), raw(File(files, "gz_collage_last_tile")))
                        use(current)
                    }
                }
            }

        fun recoveryBytes(slot: CollageRootRecoveryStore.Slot): RecoveryBytes = withRawRecovery(slot) { it }

        fun <T> readAfterRawRecovery(slot: CollageRootRecoveryStore.Slot, expected: RecoveryBytes, read: () -> T): T =
            withRawRecovery(slot) { actual ->
                assertArrayEquals(expected.root, actual.root)
                assertArrayEquals(expected.other, actual.other)
                assertArrayEquals(expected.child, actual.child)
                assertArrayEquals(expected.tile, actual.tile)
                read()
            }

        fun readChildAfterRaw(slot: CollageRootRecoveryStore.Slot, expected: RecoveryBytes): CollageChildRecoveryStore.Draft =
            readAfterRawRecovery(slot, expected) {
                val child = CollageChildRecoveryStore.read(storage)
                assertEquals(NamedProjectIdentity.version(requireNotNull(expected.child)), child.version)
                requireNotNull(child.draft)
            }

        fun awaitParent(
            slot: CollageRootRecoveryStore.Slot, expected: CollageRootRecoveryStore.Draft,
            timeoutMillis: Long = 30_000L, viewportReady: () -> Boolean = { true }
        ): RecoveryBytes {
            var matched: RecoveryBytes? = null
            rule.waitUntil(timeoutMillis) {
                if (!viewportReady()) return@waitUntil false
                val current = recoveryBytes(slot)
                val draft = current.root?.let(CollageRootRecoveryStore::decodeNestedParent)
                if (draft == expected) matched = current
                matched != null
            }
            return requireNotNull(matched)
        }

        data class ChildEnvelope(val parent: ByteArray, val metadata: JSONObject)

        fun decodeEnvelope(payload: ByteArray): ChildEnvelope =
            DataInputStream(ByteArrayInputStream(payload)).use { input ->
                assertEquals(0x475a4331, input.readInt())
                val parentSize = input.readInt()
                val childSize = input.readInt()
                check(parentSize in 1..12_000_000 && childSize in 1..8_000_000 &&
                    parentSize.toLong() + childSize + 12 == payload.size.toLong())
                val parent = ByteArray(parentSize).also(input::readFully)
                val child = ByteArray(childSize).also(input::readFully)
                assertEquals(-1, input.read())
                val metadata = JSONObject(child.toString(Charsets.UTF_8))
                assertEquals(NamedProjectIdentity.version(parent), metadata.getString("parent"))
                ChildEnvelope(parent, metadata)
            }

        fun childSemantics(envelope: ChildEnvelope): String =
            JSONObject(envelope.metadata.toString()).apply { remove("parent") }.toString()

        fun awaitRawChildCheckpoint(
            slot: CollageRootRecoveryStore.Slot, label: String, historyAction: String,
            accepts: (ChildEnvelope) -> Boolean
        ): RecoveryBytes {
            val done = rule.onNode(hasText("Done", substring = false) and isEnabled())
            val history = rule.onNode(hasContentDescription(historyAction, substring = false) and isEnabled())
            var matched: RecoveryBytes? = null
            rule.waitUntil(label, 30_000) {
                if (!done.isDisplayed() || !history.isDisplayed()) return@waitUntil false
                val current = recoveryBytes(slot)
                val payload = current.child ?: return@waitUntil false
                if (!accepts(decodeEnvelope(payload))) return@waitUntil false
                matched = current
                true
            }
            return requireNotNull(matched)
        }

        fun rootSession(session: CollageWorkspaceSession): CollageWorkspaceSession =
            session.copy(recoverySlot = CollageRootRecoveryStore.Slot.PRIMARY, preserveOtherRoot = false)

        fun visiblySelected(node: SemanticsNodeInteraction): Boolean =
            node.isDisplayed() && node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true

        fun openPhotosSection() {
            val sections = hasTestTag("collage-sections")
            val photos = hasText("Photos", substring = false)
            rule.onNode(sections).performScrollToNode(photos)
            val chip = rule.onNode(photos and hasAnyAncestor(sections))
            if (!chip.isDisplayed()) chip.performScrollTo()
            chip.assertIsDisplayed().assertIsEnabled().performClick()
        }

        try {
            assertNoExports()
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-keep-tile-" + UUID.randomUUID() + ".png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                })).also { source = it }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(bytes), bytes.size.toLong(), ProPixelSize(48, 48))
            val tile = CollagePhoto(uri.toString(), sourceIdentity = identity)
            val sibling = CollagePhoto(uri.toString(), sourceIdentity = identity)
            assertNotEquals(tile.id, sibling.id)
            val parent = CollageDocument(listOf(tile, sibling))
            assertTrue(CollageStore.save(storage, parentName, parent))
            val namedA = rawCollage(parentName)
            assertEquals(parent, CollageStore.decode(namedA.payload.toString(Charsets.UTF_8)))
            val parentNamed = requireNotNull(CollageStore.loadNamed(storage, parentName))
            assertEquals(parentName, parentNamed.project.name)
            assertEquals(namedA.ref, parentNamed.project)

            val frameReady = CountDownLatch(1)
            val ownedFrame = AtomicBoolean(false)
            rule.activityRule.scenario.onActivity { host ->
                assertSame(activity, host)
                val composedView = ComposeView(host)
                view = composedView
                val effectJob = Job().also { lifetime = it }
                val ownedRecomposer = composedView.createLifecycleAwareWindowRecomposer(
                    coroutineContext = effectJob, lifecycle = host.lifecycle
                ).also { recomposer = it }
                composedView.setParentCompositionContext(ownedRecomposer)
                composedView.setContent {
                    LaunchedEffect(composedView) {
                        val running = currentCoroutineContext()[Job]
                        val underLifetime = effectJob.children.any { parentJob ->
                            parentJob.children.any { it === running }
                        }
                        withFrameNanos {
                            ownedFrame.set(underLifetime && composedView.isAttachedToWindow &&
                                Looper.myLooper() == Looper.getMainLooper())
                            frameReady.countDown()
                        }
                    }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(work.value, { work.value = it }, {}, {},
                            parentSession.value, { parentSession.value = it })
                    }
                }
                host.setContentView(composedView)
            }
            assertTrue("The private Collage mount did not produce an owned Android frame",
                frameReady.await(15, TimeUnit.SECONDS) && ownedFrame.get())
            option("Open project…")
            waitText(parentName)
            tap(parentName)
            dialog("Open")
            waitText("Saved collage opened")
            openPhotosSection()
            choose("collage-photos", "Photo 1")
            choose("collage-tile-actions", "Edit selected")
            waitText("Golden")
            val slot = rule.runOnIdle { parentSession.value.recoverySlot }
            assertEquals(CollageRootRecoveryStore.Slot.PRIMARY, slot)
            val beforeGolden = recoveryBytes(slot)
            val initialRevision = beforeGolden.child?.let { decodeEnvelope(it).metadata.getLong("revision") } ?: 0L
            tap("Golden")
            val edited = tile.edits.copy(grade = Looks.all.single { it.name == "Golden" }.grade)
            val goldenBytes = awaitRawChildCheckpoint(slot, "The mounted Golden edit has a fresh raw checkpoint", "Undo") {
                it.metadata.getLong("revision") > initialRevision
            }
            val golden = readChildAfterRaw(slot, goldenBytes)
            assertEquals(tile.id, golden.anchor.tileId)
            assertEquals(edited, golden.child.edits)
            assertEquals(tile.edits, golden.child.history.undo.singleOrNull())
            val goldenSemantics = childSemantics(decodeEnvelope(requireNotNull(goldenBytes.child)))
            option("Save photo project")
            waitText("Save photo project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(photoName)
            dialog("Save")
            waitText("Project saved on your phone")
            val namedPhoto = rawPhoto()
            val decodedPhoto = requireNotNull(ProjectStore.decodeRecord(
                photoName, namedPhoto.project.payload.toString(Charsets.UTF_8), null
            ))
            assertEquals(uri, decodedPhoto.image)
            assertEquals(edited, decodedPhoto.document)
            val childNamed = requireNotNull(ProjectStore.loadNamed(storage, photoName))
            assertEquals(namedPhoto.project.ref, childNamed.project)
            assertEquals(photoName, childNamed.project.name)
            assertEquals(edited, childNamed.content.document)
            assertEquals(uri, childNamed.content.image)
            awaitRawChildCheckpoint(slot, "The mounted saved photo has a changed raw child checkpoint", "Undo") {
                childSemantics(it) != goldenSemantics
            }
            rule.onNodeWithText("Done", substring = false).assertIsDisplayed().assertIsEnabled()
            rule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
            waitText("Apply tile changes?")
            val keep = hasText("Keep tile draft", substring = false) and hasAnyAncestor(isDialog())
            rule.waitUntil(24_000) { rule.onAllNodes(keep and isEnabled()).fetchSemanticsNodes().size == 1 }

            val beforeKeep = recoveryBytes(slot)
            val keptSource = requireNotNull(beforeKeep.child)
            val oldEnvelope = decodeEnvelope(keptSource)
            assertArrayEquals(beforeKeep.root, oldEnvelope.parent)
            assertNull(beforeKeep.other)
            assertNull(beforeKeep.tile)
            val (pending, parentBefore, completedBefore) = readAfterRawRecovery(slot, beforeKeep) {
                Triple(CollageChildRecoveryStore.read(storage), CollageRootRecoveryStore.read(storage, slot),
                    CollageTileRecoveryStore.read(storage))
            }
            val child = requireNotNull(pending.draft)
            assertEquals(childNamed.project, child.child.saved)
            assertEquals(edited, child.child.edits)
            assertEquals(childNamed.content.document, child.child.clean)
            assertEquals(tile.edits, child.child.history.undo.singleOrNull())
            assertEquals(parent, child.parent.document)
            assertEquals(tile.id, child.anchor.tileId)
            assertEquals(child.anchor.parentVersion, parentBefore.version)
            assertEquals(child.parent, parentBefore.draft)
            assertNull(completedBefore.draft)
            rule.runOnIdle {
                assertEquals(parent, work.value)
                assertEquals(slot, parentSession.value.recoverySlot)
            }
            assertEquals(0L, child.parent.session.contentRevision)
            assertEquals(namedA.ref, child.parent.session.savedProject)
            assertEquals(pending.version, NamedProjectIdentity.version(keptSource))
            assertEquals(parentBefore.version, NamedProjectIdentity.version(requireNotNull(beforeKeep.root)))
            assertEquals(child.parent, CollageRootRecoveryStore.decodeNestedParent(oldEnvelope.parent))

            rule.onNode(keep).assertIsDisplayed().assertIsEnabled().performClick()
            waitText("Tile draft kept. Choose Resume tile editing to continue.")
            rule.onNodeWithText("Done", substring = false).assertDoesNotExist()
            val kept = recoveryBytes(slot)
            assertArrayEquals(beforeKeep.root, kept.root)
            assertArrayEquals(beforeKeep.other, kept.other)
            assertArrayEquals(beforeKeep.tile, kept.tile)
            assertArrayEquals(keptSource, kept.child)
            assertNamed(namedA, rawCollage(parentName))
            assertEquals(pending, CollageChildRecoveryStore.read(storage))
            assertEquals(parentBefore, CollageRootRecoveryStore.read(storage))
            assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
            assertEquals(parentNamed, CollageStore.loadNamed(storage, parentName))
            assertEquals(childNamed, ProjectStore.loadNamed(storage, photoName))
            val beforeSaveB = rule.runOnIdle {
                assertEquals(parent, work.value)
                parentSession.value
            }
            assertEquals(namedA.ref, beforeSaveB.savedProject)

            val saveBDeadline = SystemClock.elapsedRealtime() + 24_000L
            fun remainingSaveB(stage: String): Long {
                val remaining = saveBDeadline - SystemClock.elapsedRealtime()
                assertTrue("Collage B Save As reached its deadline before $stage", remaining > 0L)
                return remaining
            }

            option("Save project as…")
            val bDialog = isDialog() and hasAnyDescendant(hasText("Save collage as", substring = false))
            val bName = rule.onNode(hasSetTextAction() and hasAnyAncestor(bDialog))
            rule.waitUntil("Collage B name field is displayed", remainingSaveB("the name field appeared")) {
                bName.isDisplayed()
            }
            bName.performTextReplacement(copyName)
            val bSave = hasText("Save", substring = false) and hasClickAction() and hasAnyAncestor(bDialog)
            rule.waitUntil("Collage B exact name and enabled Save", remainingSaveB("Save became enabled")) {
                bName.isDisplayed() &&
                    bName.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text == copyName &&
                    rule.onAllNodes(bSave).fetchSemanticsNodes().size == 1 &&
                    rule.onNode(bSave and isEnabled()).isDisplayed()
            }
            remainingSaveB("the Save click")
            rule.onNode(bSave).assertIsDisplayed().assertIsEnabled().performClick()

            var acknowledgedB: NamedProjectRef? = null
            rule.waitUntil("Collage B is acknowledged with the naming dialog closed", remainingSaveB("acknowledgement")) {
                acknowledgedB = rule.runOnIdle {
                    val live = parentSession.value
                    live.savedProject?.takeIf { saved ->
                        view?.isAttachedToWindow == true && work.value == parent &&
                            live.documentId == beforeSaveB.documentId && live.recoverySlot == beforeSaveB.recoverySlot &&
                            live.contentRevision == beforeSaveB.contentRevision && live.history == beforeSaveB.history &&
                            live.savedDocument == parent && saved.kind == ProjectKind.COLLAGE &&
                            saved.name == copyName && saved.id != namedA.ref.id && saved.version == namedA.ref.version
                    }
                }?.takeIf { rule.onAllNodes(bDialog).fetchSemanticsNodes().isEmpty() }
                acknowledgedB != null
            }
            assertTrue("Collage B was acknowledged within its existing 24-second deadline",
                SystemClock.elapsedRealtime() <= saveBDeadline)

            val namedB = rawCollage(copyName)
            assertEquals(namedB.ref, acknowledgedB)
            assertNamed(namedA, rawCollage(parentName))
            assertNotEquals(namedA.ref.id, namedB.ref.id)
            assertArrayEquals(namedA.payload, namedB.payload)
            assertEquals(parent, CollageStore.decode(namedB.payload.toString(Charsets.UTF_8)))
            val liveB = rule.runOnIdle {
                assertEquals(parent, work.value)
                parentSession.value
            }
            assertEquals(slot, liveB.recoverySlot)
            assertEquals(namedB.ref, liveB.savedProject)
            assertEquals(parent, liveB.savedDocument)
            assertEquals(0L, liveB.contentRevision)
            assertEquals(child.anchor.parentId, liveB.documentId)
            assertEquals(child.parent.session.history, liveB.history)

            val bDeadline = SystemClock.elapsedRealtime() + 30_000L
            fun remainingBWait(stage: String): Long {
                val remaining = bDeadline - SystemClock.elapsedRealtime()
                assertTrue("Collage B reached its deadline before $stage", remaining > 0L)
                return remaining
            }

            openPhotosSection()
            val photosTag = hasTestTag("collage-photos")
            val photosNode = rule.onNode(photosTag)
            rule.waitUntil("Collage B Photos section is displayed", remainingBWait("the Photos section displayed")) {
                photosNode.isDisplayed()
            }
            choose("collage-photos", "Photo 2")
            val photoTwoInPhotos = rule.onNode(hasText("Photo 2", substring = false) and hasAnyAncestor(photosTag))
            rule.waitUntil("Collage B Photo 2 is visibly selected", remainingBWait("Photo 2 was visibly selected")) {
                photosNode.isDisplayed() && visiblySelected(photoTwoInPhotos)
            }
            photoTwoInPhotos.assertIsDisplayed().assertIsSelected()
            val liveSelection = rule.runOnIdle {
                assertEquals(parent, work.value)
                parentSession.value
            }
            assertEquals(liveB, liveSelection.copy(selectedPhoto = liveB.selectedPhoto, section = liveB.section))
            val parentB = CollageRootRecoveryStore.Draft(parent, rootSession(
                liveSelection.copy(selectedPhoto = 1, section = CollageSection.TILES)
            ))
            val settledB = awaitParent(slot, parentB, timeoutMillis = remainingBWait("the raw checkpoint settled")) {
                photosNode.isDisplayed() && visiblySelected(photoTwoInPhotos)
            }
            assertTrue("Collage B settled within its existing 30-second deadline",
                SystemClock.elapsedRealtime() <= bDeadline)
            val versionB = NamedProjectIdentity.version(requireNotNull(settledB.root))
            assertNotEquals(child.anchor.parentVersion, versionB)
            assertArrayEquals(beforeKeep.other, settledB.other)
            assertArrayEquals(beforeKeep.tile, settledB.tile)
            assertArrayEquals(keptSource, settledB.child)
            assertNamed(namedA, rawCollage(parentName))
            assertNamed(namedB, rawCollage(copyName))
            assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })

            fun remainingBefore(deadline: Long, stage: String): Long {
                val remaining = deadline - SystemClock.elapsedRealtime()
                assertTrue("Collage reached its deadline before $stage", remaining > 0L)
                return remaining
            }

            fun clickOptionsCommand(tag: String, deadline: Long) {
                rule.onNodeWithTag("workspace-options").performClick()
                val command = rule.onNode(hasTestTag(tag) and isEnabled())
                rule.waitUntil("Options command $tag is displayed and enabled",
                    remainingBefore(deadline, "the $tag command was ready")) {
                    command.isDisplayed()
                }
                remainingBefore(deadline, "the $tag click")
                command.assertIsDisplayed().assertIsEnabled().performClick()
            }

            val cNamingDeadline = SystemClock.elapsedRealtime() + 24_000L
            clickOptionsCommand("workspace-command-save_as", cNamingDeadline)
            val cDialog = isDialog() and hasAnyDescendant(hasText("Save collage as", substring = false))
            val cName = rule.onNode(hasSetTextAction() and hasAnyAncestor(cDialog))
            rule.waitUntil("Collage C name field is displayed", remainingBefore(cNamingDeadline, "the C name field appeared")) {
                cName.isDisplayed()
            }
            assertTrue("Collage C naming opened within its existing 24-second deadline",
                SystemClock.elapsedRealtime() <= cNamingDeadline)

            val cSaveDeadline = SystemClock.elapsedRealtime() + 30_000L
            cName.performTextReplacement(finalCopyName)
            val cSave = hasText("Save", substring = false) and hasClickAction() and hasAnyAncestor(cDialog)
            rule.waitUntil("Collage C exact name and enabled Save", remainingBefore(cSaveDeadline, "C Save became enabled")) {
                cName.isDisplayed() &&
                    cName.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text == finalCopyName &&
                    rule.onAllNodes(cSave).fetchSemanticsNodes().size == 1 &&
                    rule.onNode(cSave and isEnabled()).isDisplayed()
            }
            remainingBefore(cSaveDeadline, "the C Save click")
            rule.onNode(cSave).assertIsDisplayed().assertIsEnabled().performClick()
            class PollSample(names: List<String>) {
                private val fields = names.associateWithTo(linkedMapOf<String, String>()) { "unevaluated" }

                fun flag(name: String, value: Boolean): Boolean {
                    fields[name] = value.toString()
                    return value
                }

                fun note(name: String, value: String) {
                    fields[name] = value
                }

                fun describe(): String = fields.entries.joinToString { (name, value) -> "$name=$value" }
            }

            fun waitWithLastPoll(
                label: String, timeoutMillis: Long, fields: List<String>,
                ready: (PollSample) -> Boolean
            ) {
                var last: PollSample? = null
                try {
                    rule.waitUntil(label, timeoutMillis) {
                        val poll = PollSample(fields)
                        last = poll
                        ready(poll)
                    }
                } catch (failure: Throwable) {
                    runCatching {
                        val state = last?.describe() ?: "no poll ran"
                        failure.addSuppressed(AssertionError("$label. Last poll: $state"))
                    }
                    throw failure
                }
            }

            fun expectedLiveCopyC(saved: NamedProjectRef) = liveSelection.copy(
                selectedPhoto = parentB.session.selectedPhoto,
                section = parentB.session.section,
                savedProject = saved,
                savedDocument = parent,
                savedHistory = liveSelection.history,
                savedOriginalDocument = null
            )

            var acknowledgedC: NamedProjectRef? = null
            waitWithLastPoll(
                "The second Save As returned to the selected Photo 2 with the named C copy",
                remainingBefore(cSaveDeadline, "C was acknowledged"),
                listOf("savedRefPresent", "mounted", "work", "kind", "name", "distinctFromA", "distinctFromB",
                    "version", "owner", "revision", "workingHistory", "slot", "liveViewport", "expectedViewport",
                    "savedDocument", "savedHistory", "savedOriginal", "exactLiveSession", "dialogClosed", "photoTwo")
            ) { poll ->
                acknowledgedC = rule.runOnIdle {
                    val live = parentSession.value
                    val saved = live.savedProject
                    poll.flag("savedRefPresent", saved != null)
                    if (saved == null ||
                        !poll.flag("mounted", view?.isAttachedToWindow == true) ||
                        !poll.flag("work", work.value == parent) ||
                        !poll.flag("kind", saved.kind == ProjectKind.COLLAGE) ||
                        !poll.flag("name", saved.name == finalCopyName) ||
                        !poll.flag("distinctFromA", saved.id != namedA.ref.id) ||
                        !poll.flag("distinctFromB", saved.id != namedB.ref.id) ||
                        !poll.flag("version", saved.version == namedB.ref.version)
                    ) return@runOnIdle null

                    val expected = expectedLiveCopyC(saved)
                    poll.flag("owner", live.documentId == expected.documentId)
                    poll.flag("revision", live.contentRevision == expected.contentRevision)
                    poll.flag("workingHistory", live.history == expected.history)
                    poll.flag("slot", live.recoverySlot == expected.recoverySlot)
                    poll.note("liveViewport", live.selectedPhoto.toString() + "/" + live.section.name)
                    poll.note("expectedViewport", expected.selectedPhoto.toString() + "/" + expected.section.name)
                    poll.flag("savedDocument", live.savedDocument == expected.savedDocument)
                    poll.flag("savedHistory", live.savedHistory == expected.savedHistory)
                    poll.flag("savedOriginal", live.savedOriginalDocument == expected.savedOriginalDocument)
                    saved.takeIf { poll.flag("exactLiveSession", live == expected) }
                }?.takeIf {
                    poll.flag("dialogClosed", rule.onAllNodes(cDialog).fetchSemanticsNodes().isEmpty()) &&
                        poll.flag("photoTwo", visiblySelected(photoTwoInPhotos))
                }
                acknowledgedC != null
            }
            assertTrue("Collage C was acknowledged within its existing 30-second deadline",
                SystemClock.elapsedRealtime() <= cSaveDeadline)
            val namedC = rawCollage(finalCopyName)
            assertEquals(namedC.ref, acknowledgedC)
            assertNotEquals(namedA.ref.id, namedC.ref.id)
            assertNotEquals(namedB.ref.id, namedC.ref.id)
            assertArrayEquals(namedB.payload, namedC.payload)
            assertEquals(parent, CollageStore.decode(namedC.payload.toString(Charsets.UTF_8)))

            fun assertNamedCopies() {
                assertNamed(namedA, rawCollage(parentName))
                assertNamed(namedB, rawCollage(copyName))
                assertNamed(namedC, rawCollage(finalCopyName))
            }

            fun assertOriginal() {
                assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }

            assertNamedCopies()
            val liveCopyC = rule.runOnIdle {
                assertEquals(parent, work.value)
                parentSession.value
            }
            assertEquals(expectedLiveCopyC(namedC.ref), liveCopyC)
            photoTwoInPhotos.assertIsDisplayed().assertIsSelected()
            val style = hasText("Style", substring = false)
            val sections = hasTestTag("collage-sections")
            rule.onNode(sections).performScrollToNode(style)
            val styleChip = rule.onNode(style and hasAnyAncestor(sections))
            if (!styleChip.isDisplayed()) styleChip.performScrollTo()
            styleChip.assertIsDisplayed().assertIsEnabled().performClick()
            fun liveCCustody(session: CollageWorkspaceSession): CollageWorkspaceSession = session.copy(
                selectedPhoto = liveCopyC.selectedPhoto,
                section = liveCopyC.section,
                control = liveCopyC.control,
                toolsVisible = liveCopyC.toolsVisible,
                toolsExpanded = liveCopyC.toolsExpanded
            )

            fun assertLiveC() {
                rule.runOnIdle {
                    assertEquals(parent, work.value)
                    assertEquals(liveCopyC, liveCCustody(parentSession.value))
                }
            }

            fun awaitObservedParent(
                label: String, expected: CollageRootRecoveryStore.Draft,
                viewportChecks: List<String> = emptyList(), viewportReady: (PollSample) -> Boolean = { true }
            ): RecoveryBytes {
                var matched: RecoveryBytes? = null
                waitWithLastPoll(label, 30_000L,
                    viewportChecks + listOf("rawRootPresent", "rawViewport", "exactRawParent")) { poll ->
                    if (!viewportReady(poll)) return@waitWithLastPoll false
                    val current = recoveryBytes(slot)
                    poll.flag("rawRootPresent", current.root != null)
                    val draft = current.root?.let(CollageRootRecoveryStore::decodeNestedParent)
                    draft?.session?.let { poll.note("rawViewport", it.selectedPhoto.toString() + "/" + it.section.name) }
                    if (poll.flag("exactRawParent", draft == expected)) matched = current
                    matched != null
                }
                return requireNotNull(matched)
            }

            val parentC = CollageRootRecoveryStore.Draft(parent, rootSession(liveCopyC.copy(
                selectedPhoto = parentB.session.selectedPhoto, section = CollageSection.BACKGROUND
            )))
            val beforeResume = awaitObservedParent("The Style viewport and raw C parent are settled", parentC,
                listOf("sameEmittedCCustody", "styleSelected")) { poll ->
                poll.flag("sameEmittedCCustody", liveCCustody(parentSession.value) == liveCopyC) &&
                    poll.flag("styleSelected", visiblySelected(styleChip))
            }
            styleChip.assertIsDisplayed().assertIsSelected()
            assertLiveC()
            val parentPayload = requireNotNull(beforeResume.root)
            val versionC = NamedProjectIdentity.version(parentPayload)
            assertNotEquals(versionB, versionC)
            assertNotEquals(child.anchor.parentVersion, versionC)
            assertArrayEquals(settledB.other, beforeResume.other)
            assertArrayEquals(settledB.tile, beforeResume.tile)
            assertArrayEquals(keptSource, beforeResume.child)
            assertNamedCopies()
            assertOriginal()

            val resumeDeadline = SystemClock.elapsedRealtime() + 24_000L
            clickOptionsCommand("workspace-command-resume_collage_child", resumeDeadline)
            fun awaitResumeConfirmation(label: String) {
                val confirmation = hasText(label, substring = false)
                val childDone = hasText("Done", substring = false)
                val enabledChildDone = childDone and isEnabled()
                val possibleNotice = listOf("wait", "conflict", "changed", "could not", "unavailable", "try again")
                    .map { hasText(it, substring = true, ignoreCase = true) }
                    .reduce { first, second -> first or second }
                waitWithLastPoll("Collage Resume confirmation", remainingBefore(resumeDeadline, "the Resume confirmation"),
                    listOf("confirmation", "childDonePresent", "childDoneEnabled", "possibleWaitOrConflictNotice")) { poll ->
                    val nodes = rule.onAllNodes(confirmation or childDone or possibleNotice).fetchSemanticsNodes()
                    val confirmed = poll.flag("confirmation", nodes.any(confirmation::matches))
                    if (poll.flag("childDonePresent", nodes.any(childDone::matches))) {
                        poll.flag("childDoneEnabled", nodes.any(enabledChildDone::matches))
                    }
                    val notices = nodes.filter(possibleNotice::matches)
                        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                        .map { it.text }.distinct().take(3)
                    poll.note("possibleWaitOrConflictNotice", notices.joinToString { it.take(160) }.ifEmpty { "absent" })
                    confirmed
                }
            }
            awaitResumeConfirmation("Tile draft resumed")
            assertTrue("Collage Resume was confirmed within its existing 24-second deadline",
                SystemClock.elapsedRealtime() <= resumeDeadline)
            rule.onNodeWithText("Done", substring = false).assertIsDisplayed().assertIsEnabled()
            val afterResume = recoveryBytes(slot)
            assertArrayEquals(parentPayload, afterResume.root)
            assertArrayEquals(beforeResume.other, afterResume.other)
            assertArrayEquals(beforeResume.tile, afterResume.tile)
            val rebasedPayload = requireNotNull(afterResume.child)
            val rebased = decodeEnvelope(rebasedPayload)
            assertArrayEquals(parentPayload, rebased.parent)
            assertEquals(parentC, CollageRootRecoveryStore.decodeNestedParent(rebased.parent))
            assertEquals(versionC, rebased.metadata.getString("parent"))
            assertEquals(childSemantics(oldEnvelope), childSemantics(rebased))
            assertNamedCopies()
            val rawPhotoAfterResume = rawPhoto()
            assertNamed(namedPhoto.project, rawPhotoAfterResume.project)
            assertArrayEquals(namedPhoto.index, rawPhotoAfterResume.index)
            assertArrayEquals(namedPhoto.cutover, rawPhotoAfterResume.cutover)
            val resumedRead = CollageChildRecoveryStore.read(storage)
            assertEquals(NamedProjectIdentity.version(rebasedPayload), resumedRead.version)
            val resumed = requireNotNull(resumedRead.draft)
            assertEquals(child.anchor.copy(parentVersion = versionC), resumed.anchor)
            assertEquals(parentC, resumed.parent)
            assertEquals(child.anchor.tileId, resumed.anchor.tileId)
            assertEquals(child.anchor.parentId, resumed.anchor.parentId)
            assertEquals(child.child, resumed.child)
            assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
            assertLiveC()

            fun awaitChildRevision(label: String, historyAction: String, expectedRevision: Long): RecoveryBytes {
                val done = rule.onNode(hasText("Done", substring = false) and isEnabled())
                val history = rule.onNode(hasContentDescription(historyAction, substring = false) and isEnabled())
                var matched: RecoveryBytes? = null
                waitWithLastPoll(label, 30_000L,
                    listOf("done", "historyAction", "rawChildPresent", "rawChildRevision", "exactRevision")) { poll ->
                    if (!poll.flag("done", done.isDisplayed()) || !poll.flag("historyAction", history.isDisplayed())) {
                        return@waitWithLastPoll false
                    }
                    val current = recoveryBytes(slot)
                    val payload = current.child
                    poll.flag("rawChildPresent", payload != null)
                    if (payload == null) return@waitWithLastPoll false
                    val revision = decodeEnvelope(payload).metadata.getLong("revision")
                    poll.note("rawChildRevision", revision.toString())
                    if (poll.flag("exactRevision", revision == expectedRevision)) matched = current
                    matched != null
                }
                return requireNotNull(matched)
            }

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            val undoBytes = awaitChildRevision("The mounted child Undo has a fresh raw checkpoint", "Redo",
                child.child.revision + 1)
            assertArrayEquals("Child Undo changed the C root", beforeResume.root, undoBytes.root)
            assertArrayEquals("Child Undo changed the other recovery copy", beforeResume.other, undoBytes.other)
            assertArrayEquals("Child Undo changed the completed-tile receipt", beforeResume.tile, undoBytes.tile)
            assertArrayEquals("Child Undo embedded a different parent",
                parentPayload, decodeEnvelope(requireNotNull(undoBytes.child)).parent)
            assertNamedCopies()
            assertOriginal()
            assertLiveC()
            val undoneDraft = readChildAfterRaw(slot, undoBytes)
            assertEquals("Child Undo changed the resumed anchor", resumed.anchor, undoneDraft.anchor)
            val undone = undoneDraft.child
            assertEquals(child.child.editorOwner, undone.editorOwner)
            assertEquals(child.child.revision + 1, undone.revision)
            assertEquals(tile.edits, undone.edits)
            assertTrue(undone.history.undo.isEmpty())
            assertEquals(edited, undone.history.redo.singleOrNull())
            assertEquals(childNamed.project, undone.saved)

            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            val redoBytes = awaitChildRevision("The mounted child Redo has a fresh raw checkpoint", "Undo",
                child.child.revision + 2)
            assertArrayEquals("Child Redo changed the C root", beforeResume.root, redoBytes.root)
            assertArrayEquals("Child Redo changed the other recovery copy", beforeResume.other, redoBytes.other)
            assertArrayEquals("Child Redo changed the completed-tile receipt", beforeResume.tile, redoBytes.tile)
            assertArrayEquals("Child Redo embedded a different parent",
                parentPayload, decodeEnvelope(requireNotNull(redoBytes.child)).parent)
            assertNamedCopies()
            assertOriginal()
            assertLiveC()
            val redoneDraft = readChildAfterRaw(slot, redoBytes)
            assertEquals("Child Redo changed the resumed anchor", resumed.anchor, redoneDraft.anchor)
            val redone = redoneDraft.child
            assertEquals(child.child.editorOwner, redone.editorOwner)
            assertEquals(child.child.revision + 2, redone.revision)
            assertEquals(edited, redone.edits)
            assertEquals(child.child.history, redone.history)
            assertEquals(childNamed.project, redone.saved)

            val beforeDone = recoveryBytes(slot)
            assertArrayEquals(parentPayload, beforeDone.root)
            assertArrayEquals(beforeResume.other, beforeDone.other)
            assertArrayEquals(beforeResume.tile, beforeDone.tile)
            val pendingAfterRedo = decodeEnvelope(requireNotNull(beforeDone.child))
            assertArrayEquals(parentPayload, pendingAfterRedo.parent)
            val expectedAfterRedo = rebased.copy(metadata = JSONObject(rebased.metadata.toString())
                .put("revision", child.child.revision + 2).put("look", "custom"))
            assertEquals(childSemantics(expectedAfterRedo), childSemantics(pendingAfterRedo))
            assertNamedCopies()
            assertOriginal()
            assertLiveC()
            val parentSlot = rule.runOnIdle { parentSession.value.recoverySlot }
            assertEquals(slot, parentSlot)
            tap("Done")
            val applied = parent.copy(photos = listOf(tile.copy(edits = edited), sibling))
            rule.waitUntil(30_000) { work.value == applied }
            val selectedRevision = parentC.session.tileRevisions[tile.id] ?: 0L
            val appliedSession = parentC.session.copy(
                selectedPhoto = 0,
                contentRevision = parentC.session.contentRevision + 1,
                history = parentC.session.history.checkpoint(parent, applied),
                tileRevisions = parentC.session.tileRevisions + (tile.id to selectedRevision + 1)
            )
            val afterDone = awaitObservedParent("The Done receipt has its exact raw parent",
                CollageRootRecoveryStore.Draft(applied, appliedSession))
            assertArrayEquals(beforeResume.other, afterDone.other)
            assertNotNull(afterDone.tile)
            assertNamedCopies()
            val completedRead = CollageTileRecoveryStore.read(storage)
            assertEquals(NamedProjectIdentity.version(requireNotNull(afterDone.tile)), completedRead.version)
            val completed = requireNotNull(completedRead.draft)
            assertEquals(child.anchor.parentId, completed.ownerId)
            assertEquals(tile.id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            assertNull(CollageChildRecoveryStore.read(storage).draft)

            rule.waitUntil(30_000) {
                CollageRootRecoveryStore.read(storage, parentSlot).draft?.let {
                    it.document == applied && it.session.documentId == child.anchor.parentId
                } == true
            }
            val appliedRoot = requireNotNull(CollageRootRecoveryStore.read(storage, parentSlot).draft)
            assertEquals(applied, appliedRoot.document)
            assertEquals(child.anchor.parentId, appliedRoot.session.documentId)
            assertEquals(child.parent.session.history.undo + parent, appliedRoot.session.history.undo)
            assertTrue(appliedRoot.session.history.redo.isEmpty())
            assertEquals(namedC.ref, appliedRoot.session.savedProject)
            assertEquals(parent, appliedRoot.session.savedDocument)
            assertEquals(parentC.session.savedHistory, appliedRoot.session.savedHistory)

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.waitUntil(30_000) { work.value == parent }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.waitUntil(30_000) { work.value == applied }
            val redoneSession = appliedSession.copy(contentRevision = appliedSession.contentRevision + 2,
                tileRevisions = appliedSession.tileRevisions + (tile.id to selectedRevision + 3))
            val finalRoot = awaitObservedParent("Parent Redo has its exact raw parent",
                CollageRootRecoveryStore.Draft(applied, redoneSession))
            assertArrayEquals(afterDone.tile, finalRoot.tile)
            assertArrayEquals(afterDone.other, finalRoot.other)
            assertNamedCopies()
            val finalPhoto = rawPhoto()
            assertNamed(namedPhoto.project, finalPhoto.project)
            assertArrayEquals(namedPhoto.index, finalPhoto.index)
            assertArrayEquals(namedPhoto.cutover, finalPhoto.cutover)
            assertEquals(parentNamed, CollageStore.loadNamed(storage, parentName))
            assertEquals(NamedProject(namedB.ref, parent), CollageStore.loadNamed(storage, copyName))
            assertEquals(NamedProject(namedC.ref, parent), CollageStore.loadNamed(storage, finalCopyName))
            assertEquals(childNamed, ProjectStore.loadNamed(storage, photoName))
            assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            assertNoExports()
            settled = true
        } catch (failure: Throwable) {
            firstFailure = failure
            throw failure
        } finally {
            try {
                val ownedRecomposer = recomposer
                val mountedLifetime = lifetime
                try {
                    rule.activityRule.scenario.onActivity { host ->
                        assertSame(activity, host)
                        try {
                            view?.let { mountedView ->
                                (mountedView.parent as? ViewGroup)?.removeView(mountedView)
                                mountedView.disposeComposition()
                            }
                        } finally {
                            ownedRecomposer?.cancel()
                            mountedLifetime?.cancel()
                        }
                    }
                } finally {
                    ownedRecomposer?.cancel()
                    mountedLifetime?.cancel()
                }
                if (ownedRecomposer != null && mountedLifetime != null) {
                    check(Looper.myLooper() != Looper.getMainLooper())
                    runBlocking {
                        withTimeout(15_000L) {
                            ownedRecomposer.currentState.first { it == Recomposer.State.ShutDown }
                            mountedLifetime.join()
                        }
                    }
                    if (settled) {
                        assertEquals(1, resolver.delete(requireNotNull(source), null, null))
                        synchronized(preferenceNames) {
                            preferenceNames.forEach { activity.deleteSharedPreferences(it) }
                        }
                        check(folder.deleteRecursively())
                    }
                } else {
                    check(!settled) { "Collage completed without a recorded mount lifetime" }
                }
            } catch (drainFailure: Throwable) {
                val primary = firstFailure
                if (primary == null) throw drainFailure
                if (primary !== drainFailure) primary.addSuppressed(drainFailure)
            } finally {
                if (!settled || folder.exists()) {
                    Log.w("GzCollageKeep", "Unresolved Collage fixture data at $folder with original $source")
                }
            }
        }
    }

    @Test fun unfinishedTileResumesBothDevelopTargetsBeforeApplyingOnlyThatTile() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-child-dev-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val work = mutableStateOf(CollageDocument())
        val originalPixels = pixels(Color.rgb(110, 82, 45))
        val golden = Looks.all.single { it.name == "Golden" }.grade
        val name = "Pending tile Develop base"
        var source: Uri? = null

        fun awaitChild(predicate: (CollageChildRecoveryStore.Draft) -> Boolean): CollageChildRecoveryStore.Snapshot {
            var found: CollageChildRecoveryStore.Snapshot? = null
            rule.waitUntil(30_000) {
                val checkpoint = CollageChildRecoveryStore.read(storage)
                if (checkpoint.draft?.let(predicate) == true) found = checkpoint
                found != null
            }
            return requireNotNull(found)
        }

        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-develop-" + UUID.randomUUID() + ".png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                })).also { source = it }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalPixels) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalPixels),
                originalPixels.size.toLong(), ProPixelSize(48, 48))
            val parent = CollageDocument(List(2) { CollagePhoto(uri.toString(), sourceIdentity = identity) })
            assertTrue(CollageStore.save(storage, name, parent))
            val named = requireNotNull(CollageStore.loadNamed(storage, name))

            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val document = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(document.value, {
                            document.value = it
                            work.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            option("Open project…")
            waitText(name)
            tap(name)
            dialog("Open")
            waitText("Saved collage opened")
            choose("collage-sections", "Photos")
            tap("Photo 2")
            choose("collage-tile-actions", "Edit selected")
            waitText("Golden")
            tap("Golden")
            awaitChild { it.anchor.tileId == parent.photos[1].id && it.child.edits.grade == golden }
            fun resumeTile() {
                rule.runOnIdle { work.value = CollageDocument(); epoch.intValue++ }
                option("Resume tile editing…")
                waitText("Tile draft resumed")
            }

            fun assertPending(draft: CollageChildRecoveryStore.Draft) {
                rule.runOnIdle { assertEquals(parent, work.value) }
                assertEquals(parent, draft.parent.document)
                assertEquals(draft, CollageChildRecoveryStore.read(storage).draft)
                assertNull(CollageTileRecoveryStore.read(storage).draft)
            }

            choose("photo-tools", "Light")
            val light = awaitChild { it.child.tool == EditTab.LIGHT.name }
            val lightDraft = requireNotNull(light.draft)
            val contrastTarget = DevelopDockTarget.Slider(EditTab.LIGHT, "Contrast")
            tap("Contrast")
            val contrastSelection = awaitChild { it.child.developTarget == contrastTarget }
            val contrastDraft = requireNotNull(contrastSelection.draft)
            assertNotEquals(light.version, contrastSelection.version)
            assertEquals(lightDraft.copy(child = lightDraft.child.copy(developTarget = contrastTarget)), contrastDraft)

            resumeTile()
            rule.onNode(hasText("Contrast", substring = false) and isSelected())
                .assertIsDisplayed().assertIsSelected()
            rule.onNodeWithContentDescription("Adjust Exposure", substring = false).assertDoesNotExist()
            val contrast = rule.onNodeWithContentDescription("Adjust Contrast", substring = false)
                .assertIsDisplayed().assertIsEnabled()
            assertPending(contrastDraft)

            val first = contrastDraft.child.edits
            val contrasted = first.copy(grade = first.grade.copy(contrast = .5f))
            assertNotEquals(first, contrasted)
            contrast.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.5f)) }
            val contrastEdit = requireNotNull(awaitChild { it.child.edits == contrasted }.draft)
            assertEquals(contrastDraft.copy(child = contrastDraft.child.copy(
                revision = contrastDraft.child.revision + 1, edits = contrasted, activeLook = "custom",
                history = EditHistory(contrastDraft.child.history.undo + first, emptyList())
            )), contrastEdit)
            assertPending(contrastEdit)

            choose("photo-tools", "Curves")
            val curves = awaitChild { it.child.tool == EditTab.CURVES.name }
            val curvesDraft = requireNotNull(curves.draft)
            val curveTarget = DevelopDockTarget.Curve(CurveChannel.GREEN, 3)
            tap("Green")
            tap("Highlights")
            val curveSelection = awaitChild { it.child.developTarget == curveTarget }
            val curveDraft = requireNotNull(curveSelection.draft)
            assertNotEquals(curves.version, curveSelection.version)
            assertEquals(curvesDraft.copy(child = curvesDraft.child.copy(developTarget = curveTarget)), curveDraft)

            resumeTile()
            rule.onNode(hasText("Green", substring = false) and isSelected())
                .assertIsDisplayed().assertIsSelected()
            rule.onNode(hasText("Highlights", substring = false) and isSelected())
                .assertIsDisplayed().assertIsSelected()
            rule.onNodeWithContentDescription("Adjust RGB • Mid", substring = false).assertDoesNotExist()
            val green = rule.onNodeWithContentDescription("Adjust Green • Highlights", substring = false)
                .assertIsDisplayed().assertIsEnabled()
            assertPending(curveDraft)

            val beforeCurve = curveDraft.child.edits
            val adjusted = beforeCurve.copy(grade = beforeCurve.grade.copy(
                greenCurve = beforeCurve.grade.greenCurve.change(3, .875f)
            ))
            assertNotEquals(beforeCurve, adjusted)
            green.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.875f)) }
            val curveEdit = requireNotNull(awaitChild { it.child.edits == adjusted }.draft)
            assertEquals(curveDraft.copy(child = curveDraft.child.copy(
                revision = curveDraft.child.revision + 1, edits = adjusted, activeLook = "custom",
                history = EditHistory(curveDraft.child.history.undo + beforeCurve, emptyList())
            )), curveEdit)
            assertPending(curveEdit)

            tap("Done")
            val applied = parent.copy(photos = listOf(parent.photos[0], parent.photos[1].copy(edits = adjusted)))
            rule.waitUntil(30_000) { work.value == applied }
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(parent.photos[1].id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            assertEquals(named, CollageStore.loadNamed(storage, name))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(parent, work.value) }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(applied, work.value) }
            assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            source?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun unfinishedTileResumesFrameInsetBeforeApplyingOnlyThatTile() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-child-frame-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val work = mutableStateOf(CollageDocument())
        val originalPixels = pixels(Color.rgb(110, 82, 45))
        val name = "Pending tile Frame base"
        var source: Uri? = null

        fun awaitChild(
            ready: (CollageChildRecoveryStore.Snapshot, CollageChildRecoveryStore.Draft) -> Boolean
        ): CollageChildRecoveryStore.Snapshot {
            var found: CollageChildRecoveryStore.Snapshot? = null
            rule.waitUntil(30_000) {
                val checkpoint = CollageChildRecoveryStore.read(storage)
                val draft = checkpoint.draft
                if (draft != null && ready(checkpoint, draft)) found = checkpoint
                found != null
            }
            return requireNotNull(found)
        }

        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-frame-" + UUID.randomUUID() + ".png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                })).also { source = it }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalPixels) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalPixels),
                originalPixels.size.toLong(), ProPixelSize(48, 48))
            val parent = CollageDocument(List(2) { CollagePhoto(uri.toString(), sourceIdentity = identity) })
            assertTrue(CollageStore.save(storage, name, parent))
            val named = requireNotNull(CollageStore.loadNamed(storage, name))

            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val document = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(document.value, {
                            document.value = it
                            work.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            option("Open project…")
            waitText(name)
            tap(name)
            dialog("Open")
            waitText("Saved collage opened")
            choose("collage-sections", "Photos")
            tap("Photo 2")
            choose("collage-tile-actions", "Edit selected")
            waitText("Golden")
            choose("photo-tools", "Frames")
            tap("+ Add frame")
            val added = requireNotNull(awaitChild { _, draft ->
                draft.anchor.tileId == parent.photos[1].id && draft.child.edits.creative.frame != null
            }.draft)
            rule.onNodeWithContentDescription("Adjust Frame width", substring = false)
                .assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(9f)) }
            val before = awaitChild { _, draft -> draft.child.edits.creative.frame?.width == .09f }
            val wide = requireNotNull(before.draft)
            assertEquals(added.child.history.undo + added.child.edits, wide.child.history.undo)
            assertTrue(wide.child.history.redo.isEmpty())
            val priorEdits = wide.child.edits
            val frame = requireNotNull(priorEdits.creative.frame)
            assertEquals(0f, frame.inset, 0f)

            choose("regular-frame-controls", "Inset")
            rule.onNodeWithText("Inset", substring = false).assertIsDisplayed().assertIsSelected()
            val selected = awaitChild { snapshot, draft ->
                snapshot.version != before.version && draft.anchor == wide.anchor &&
                    draft.child.editorOwner == wide.child.editorOwner && draft.child.revision == wide.child.revision &&
                    draft.child.edits == priorEdits && draft.child.history == wide.child.history
            }
            val pending = requireNotNull(selected.draft)
            assertEquals(wide.child.uri, pending.child.uri)
            assertEquals(wide.child.source, pending.child.source)
            assertEquals(parent, pending.parent.document)
            assertNull(CollageTileRecoveryStore.read(storage).draft)
            rule.runOnIdle { assertEquals(parent, work.value) }

            rule.runOnIdle { work.value = CollageDocument(); epoch.intValue++ }
            option("Resume tile editing…")
            waitText("Tile draft resumed")
            rule.onNodeWithText("Inset", substring = false).assertIsDisplayed().assertIsSelected()
            rule.onNodeWithContentDescription("Adjust Frame width", substring = false).assertDoesNotExist()
            val inset = rule.onNodeWithContentDescription("Adjust Frame inset", substring = false)
                .assertIsDisplayed().assertIsEnabled()
            assertEquals(pending, CollageChildRecoveryStore.read(storage).draft)
            rule.runOnIdle { assertEquals(parent, work.value) }
            assertNull(CollageTileRecoveryStore.read(storage).draft)

            val adjustedFrame = frame.copy(inset = .04f)
            val adjusted = priorEdits.copy(creative = priorEdits.creative.copy(frame = adjustedFrame))
            inset.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(4f)) }
            val advanced = requireNotNull(awaitChild { _, draft -> draft.child.edits == adjusted }.draft)
            assertEquals(pending.copy(child = pending.child.copy(
                revision = pending.child.revision + 1, edits = adjusted, activeLook = "custom",
                history = EditHistory(pending.child.history.undo + priorEdits, emptyList())
            )), advanced)
            rule.runOnIdle { assertEquals(parent, work.value) }
            assertNull(CollageTileRecoveryStore.read(storage).draft)

            tap("Done")
            val applied = parent.copy(photos = listOf(parent.photos[0], parent.photos[1].copy(edits = adjusted)))
            rule.waitUntil(30_000) { work.value == applied }
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(parent.photos[1].id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            assertEquals(named, CollageStore.loadNamed(storage, name))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(parent, work.value) }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(applied, work.value) }
            assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            source?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun unfinishedTileResumesHorizontalUprightBeforeApplyingOnlyThatTile() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-child-upright-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir() = folder }
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val work = mutableStateOf(CollageDocument())
        val originalPixels = pixels(Color.rgb(110, 82, 45))
        val name = "Pending tile Crop base"
        var source: Uri? = null

        fun awaitChild(
            ready: (CollageChildRecoveryStore.Snapshot, CollageChildRecoveryStore.Draft) -> Boolean
        ): CollageChildRecoveryStore.Snapshot {
            var found: CollageChildRecoveryStore.Snapshot? = null
            rule.waitUntil(30_000) {
                val checkpoint = CollageChildRecoveryStore.read(storage)
                val draft = checkpoint.draft
                if (draft != null && ready(checkpoint, draft)) found = checkpoint
                found != null
            }
            return requireNotNull(found)
        }

        fun cropChip(label: String): SemanticsNodeInteraction {
            val transforms = hasTestTag("crop-transforms")
            val chip = hasText(label, substring = false) and hasClickAction()
            rule.onNode(transforms).performScrollToNode(chip)
            return rule.onNode(chip and hasAnyAncestor(transforms)).assertIsDisplayed().assertIsEnabled()
        }

        fun cropSlider(label: String): SemanticsNodeInteraction = rule.onNode(
            hasContentDescription("Adjust $label", substring = false) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        ).assertIsDisplayed().assertIsEnabled()

        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-upright-" + UUID.randomUUID() + ".png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                })).also { source = it }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalPixels) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalPixels),
                originalPixels.size.toLong(), ProPixelSize(48, 48))
            val parent = CollageDocument(List(2) { CollagePhoto(uri.toString(), sourceIdentity = identity) })
            assertTrue(CollageStore.save(storage, name, parent))
            val named = requireNotNull(CollageStore.loadNamed(storage, name))

            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val document = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(document.value, {
                            document.value = it
                            work.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            option("Open project…")
            waitText(name)
            tap(name)
            dialog("Open")
            waitText("Saved collage opened")
            choose("collage-sections", "Photos")
            tap("Photo 2")
            choose("collage-tile-actions", "Edit selected")
            waitText("Golden")
            choose("photo-tools", "Crop")
            cropChip("Vertical Upright").performClick()
            cropSlider("Vertical Upright").performSemanticsAction(SemanticsActions.SetProgress) {
                assertTrue(it(25f))
            }
            val tile = parent.photos[1]
            val vertical = tile.edits.copy(verticalUpright = .25f)
            val before = awaitChild { _, draft -> draft.anchor.tileId == tile.id && draft.child.edits == vertical }
            val beforeDraft = requireNotNull(before.draft)
            assertEquals(EditHistory(listOf(tile.edits), emptyList()), beforeDraft.child.history)

            cropChip("Horizontal Upright").performClick()
            cropChip("Horizontal Upright").assertIsSelected()
            val pending = requireNotNull(awaitChild { snapshot, draft ->
                snapshot.version != before.version &&
                    draft.child.cropAdjustment == CropAdjustment.HORIZONTAL_UPRIGHT
            }.draft)
            assertEquals(beforeDraft.copy(child = beforeDraft.child.copy(
                cropAdjustment = CropAdjustment.HORIZONTAL_UPRIGHT
            )), pending)
            assertEquals(parent, pending.parent.document)
            assertNull(CollageTileRecoveryStore.read(storage).draft)
            rule.runOnIdle { assertEquals(parent, work.value) }

            rule.runOnIdle { work.value = CollageDocument(); epoch.intValue++ }
            option("Resume tile editing…")
            waitText("Tile draft resumed")
            cropChip("Horizontal Upright").assertIsSelected()
            val horizontalSlider = cropSlider("Horizontal Upright")
            assertEquals(pending, CollageChildRecoveryStore.read(storage).draft)
            rule.runOnIdle { assertEquals(parent, work.value) }
            assertNull(CollageTileRecoveryStore.read(storage).draft)

            val adjusted = vertical.copy(horizontalUpright = -.5f)
            horizontalSlider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(-50f)) }
            val advanced = requireNotNull(awaitChild { _, draft -> draft.child.edits == adjusted }.draft)
            assertEquals(pending.copy(child = pending.child.copy(
                revision = pending.child.revision + 1, edits = adjusted, activeLook = "custom",
                history = EditHistory(pending.child.history.undo + vertical, emptyList())
            )), advanced)
            rule.runOnIdle { assertEquals(parent, work.value) }
            assertNull(CollageTileRecoveryStore.read(storage).draft)

            tap("Done")
            val applied = parent.copy(photos = listOf(parent.photos[0], parent.photos[1].copy(edits = adjusted)))
            rule.waitUntil(30_000) { work.value == applied }
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(parent.photos[1].id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            assertEquals(named, CollageStore.loadNamed(storage, name))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(parent, work.value) }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(applied, work.value) }
            assertArrayEquals(originalPixels, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            source?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun coldTileDraftRelinksItsSeparateOriginalWithoutApplyingParentEdits() =
        verifySeparateOriginalRelink(namedChild = false)

    @Test fun coldNamedTileDraftRelinksWithoutChangingItsSavedPhoto() =
        verifySeparateOriginalRelink(namedChild = true)

    private fun verifySeparateOriginalRelink(namedChild: Boolean) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-child-relink-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir(): File = folder }
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.isDirectory || providerRoot.mkdirs())
        val files = Files.createTempDirectory(providerRoot.toPath(), "collage-child-relink-").toFile()
        val parentBytes = pixels(Color.BLUE)
        val childBytes = pixels(Color.GREEN)
        val parentFile = File(files, "parent.png").apply { writeBytes(parentBytes) }
        val missingFile = File(files, "tile-original.png").apply { writeBytes(childBytes) }
        val replacementFile = File(files, "tile-replacement.png").apply { writeBytes(childBytes) }
        val changedFile = File(files, "tile-changed.png").apply { writeBytes(pixels(Color.RED)) }
        fun uri(file: File) = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
        fun identity(bytes: ByteArray) = ProMaskSourceRef(
            NamedProjectIdentity.version(bytes), bytes.size.toLong(), ProPixelSize(48, 48))
        val mounted = mutableStateOf(true)
        val displayed = mutableStateOf(CollageDocument())
        var selection: Uri? = null
        var launches = 0
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.OpenDocument)
                    assertArrayEquals(arrayOf("image/*"), input as Array<*>)
                    launches++
                    val uri = selection
                    if (uri == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
                }
            }
        }

        try {
            val initial = CollageDocument(List(2) {
                CollagePhoto(uri(parentFile).toString(), sourceIdentity = identity(parentBytes))
            })
            val session = CollageWorkspaceSession(entryDocument = initial, selectedPhoto = 1, contentRevision = 1)
            val root = CollageRootRecoveryStore.Draft(initial, session)
            val parent = CollageRootRecoveryStore.publish(storage, CollageRootRecoveryStore.read(storage), root) {}
            val childSave = if (namedChild) {
                val name = "Tile saved before relink"
                assertTrue(ProjectStore.save(storage, name, uri(missingFile), EditDocument()))
                requireNotNull(ProjectStore.loadNamed(storage, name))
            } else null
            val child = CollageChildPhotoState(
                editorOwner = UUID.randomUUID().toString(), revision = 3L,
                uri = uri(missingFile).toString(), source = identity(childBytes),
                edits = EditDocument(grade = Looks.all.single { it.name == "Golden" }.grade),
                clean = EditDocument(), history = EditHistory(undo = listOf(EditDocument())),
                saved = childSave?.project, tool = "LOOKS", activeLook = "Golden", selectedPrivacy = 0,
                creative = CreativeToolState(), chromeVisible = true, zoom = 1f, panX = 0f, panY = 0f
            )
            val anchor = CollageChildRecoveryStore.Anchor(requireNotNull(parent.version), null,
                session.documentId, initial.photos[1].id, 0)
            val draft = CollageChildRecoveryStore.Draft(anchor, root, child)
            val before = CollageChildRecoveryStore.publish(storage, null, draft) {}
            assertTrue(missingFile.delete())
            rule.setContent {
                if (mounted.value) {
                    val current = remember { mutableStateOf(CollageDocument()) }
                    val currentSession = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides picker) {
                        CollageWorkspaceScreenContent(current.value, {
                            current.value = it
                            displayed.value = it
                        }, {}, {}, currentSession.value, { currentSession.value = it })
                    }
                }
            }

            fun chooseSeparateOriginal(expectedLaunches: Int) {
                option("Resume tile editing…")
                waitText("Locate an original to resume tile editing")
                rule.onNodeWithText("The saved tile edit for Photo 2 needs its original. " +
                    "The collage’s originals were already checked.").assertIsDisplayed()
                rule.runOnIdle {
                    assertEquals(expectedLaunches, launches)
                    assertEquals(CollageDocument(), displayed.value)
                }
                assertEquals(before, CollageChildRecoveryStore.read(storage))
                assertEquals(parent, CollageRootRecoveryStore.read(storage))
                dialog("Choose original")
            }
            chooseSeparateOriginal(0)
            waitText("Original selection canceled. Your tile editing draft is unchanged.")
            assertEquals(before, CollageChildRecoveryStore.read(storage))
            assertEquals(parent, CollageRootRecoveryStore.read(storage))
            rule.runOnIdle { selection = uri(changedFile) }
            chooseSeparateOriginal(1)
            waitText("Could not verify the original photo. Your tile editing draft is unchanged.")
            assertEquals(before, CollageChildRecoveryStore.read(storage))
            assertEquals(parent, CollageRootRecoveryStore.read(storage))

            val replacement = uri(replacementFile).toString()
            rule.runOnIdle {
                assertEquals(CollageDocument(), displayed.value)
                selection = uri(replacementFile)
            }
            chooseSeparateOriginal(2)
            waitText("Tile draft resumed")
            rule.runOnIdle { assertEquals(initial, displayed.value) }
            val recovered = requireNotNull(CollageChildRecoveryStore.read(storage).draft)
            assertEquals(draft.anchor, recovered.anchor)
            assertEquals(draft.parent, recovered.parent)
            val keptNamedUri = childSave?.content?.image?.toString()
            assertEquals(child.copy(revision = 4L, uri = replacement, savedOriginalUri = keptNamedUri), recovered.child)
            assertEquals(parent, CollageRootRecoveryStore.read(storage))
            assertNull(CollageTileRecoveryStore.read(storage).draft)
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()

            if (childSave != null) {
                assertEquals(childSave, ProjectStore.loadNamed(storage, childSave.project.name))
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
                rule.runOnIdle { mounted.value = true }
                option("Resume tile editing…")
                waitText("Tile draft resumed")
                rule.runOnIdle { assertEquals(initial, displayed.value) }
                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.waitUntil(15_000) {
                    val afterUndo = CollageChildRecoveryStore.read(storage).draft?.child
                    afterUndo != null && afterUndo.revision > 4L && afterUndo.edits == child.clean &&
                        afterUndo.savedOriginalUri == keptNamedUri && afterUndo.saved == childSave.project
                }
                assertEquals(childSave, ProjectStore.loadNamed(storage, childSave.project.name))
                rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                rule.waitUntil(15_000) {
                    val afterRedo = CollageChildRecoveryStore.read(storage).draft?.child
                    afterRedo != null && afterRedo.revision > 5L && afterRedo.edits == child.edits &&
                        afterRedo.savedOriginalUri == keptNamedUri && afterRedo.saved == childSave.project
                }
            }

            tap("Done")
            val expected = initial.copy(photos = listOf(initial.photos.first(), initial.photos[1].copy(
                uri = replacement, sourceIdentity = child.source, edits = child.edits
            )))
            rule.waitUntil(30_000) { displayed.value == expected }
            assertEquals(expected, CollageTileRecoveryStore.read(storage).draft?.document)
            childSave?.let { assertEquals(it, ProjectStore.loadNamed(storage, it.project.name)) }
            assertArrayEquals(parentBytes, parentFile.readBytes())
            assertArrayEquals(childBytes, replacementFile.readBytes())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
            check(files.deleteRecursively())
        }
    }

    @Test fun coldTileDraftRelinksItsSharedParentOriginalAndKeepsAnotherRecoverySlot() =
        verifySharedOriginalRelink(false)

    @Test fun coldTileDraftCompletesAnInterruptedSharedParentRelink() =
        verifySharedOriginalRelink(true)

    @Test fun coldNamedTileDraftCompletesAnInterruptedSharedParentRelink() =
        verifySharedOriginalRelink(interrupted = true, namedChild = true)

    @Test fun coldTileDraftRelinksASharedOriginalAcrossBothNamedBaselines() =
        verifySharedOriginalRelink(interrupted = true, namedChild = true, namedParent = true)

    private fun verifySharedOriginalRelink(
        interrupted: Boolean, namedChild: Boolean = false, namedParent: Boolean = false
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-shared-child-").toFile()
        val storage = object : ContextWrapper(activity) { override fun getFilesDir(): File = folder }
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.isDirectory || providerRoot.mkdirs())
        val files = Files.createTempDirectory(providerRoot.toPath(), "collage-shared-child-").toFile()
        val sharedBytes = pixels(Color.GREEN)
        val neighborBytes = pixels(Color.BLUE)
        val missing = File(files, "shared.png").apply { writeBytes(sharedBytes) }
        val replacement = File(files, "alternate.png").apply { writeBytes(sharedBytes) }
        val neighbor = File(files, "sibling.png").apply { writeBytes(neighborBytes) }
        fun uri(file: File) = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
        fun identity(bytes: ByteArray) = ProMaskSourceRef(
            NamedProjectIdentity.version(bytes), bytes.size.toLong(), ProPixelSize(48, 48))
        val mounted = mutableStateOf(true)
        val displayed = mutableStateOf(CollageDocument())
        var selection: Uri? = null
        var launches = 0
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.OpenDocument)
                    assertArrayEquals(arrayOf("image/*"), input as Array<*>)
                    launches++
                    val picked = selection
                    if (picked == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(picked))
                }
            }
        }
        try {
            val selected = CollagePhoto(uri(missing).toString(), sourceIdentity = identity(sharedBytes))
            val sibling = CollagePhoto(uri(neighbor).toString(), sourceIdentity = identity(neighborBytes))
            val initial = CollageDocument(listOf(sibling, selected))
            val parentSave = if (namedParent) {
                val name = "Named shared collage source"
                assertTrue(CollageStore.save(storage, name, initial))
                requireNotNull(CollageStore.loadNamed(storage, name))
            } else null
            val rootSession = CollageWorkspaceSession(entryDocument = initial, selectedPhoto = 1, contentRevision = 1,
                savedProject = parentSave?.project, savedDocument = parentSave?.content ?: CollageDocument())
            val root = CollageRootRecoveryStore.Draft(initial, rootSession)
            val parent = CollageRootRecoveryStore.publish(storage, CollageRootRecoveryStore.read(storage), root) {}
            val independent = CollageDocument(listOf(sibling.copy(id = UUID.randomUUID().toString())))
            val otherSlot = CollageRootRecoveryStore.Slot.RESUMED_TILE
            val other = CollageRootRecoveryStore.publish(storage, CollageRootRecoveryStore.read(storage, otherSlot),
                CollageRootRecoveryStore.Draft(independent, CollageWorkspaceSession(entryDocument = independent,
                    contentRevision = 1)), otherSlot) {}
            val childSave = if (namedChild) {
                val name = "Named shared tile source"
                assertTrue(ProjectStore.save(storage, name, uri(missing), EditDocument()))
                requireNotNull(ProjectStore.loadNamed(storage, name))
            } else null
            val child = CollageChildPhotoState(
                editorOwner = UUID.randomUUID().toString(), revision = 3L,
                uri = selected.uri, source = requireNotNull(selected.sourceIdentity),
                edits = EditDocument(grade = Looks.all.single { it.name == "Golden" }.grade),
                clean = EditDocument(), history = EditHistory(undo = listOf(EditDocument())),
                saved = childSave?.project, tool = "LOOKS", activeLook = "Golden", selectedPrivacy = 0,
                creative = CreativeToolState(), chromeVisible = true, zoom = 1f, panX = 0f, panY = 0f
            )
            val anchor = CollageChildRecoveryStore.Anchor(requireNotNull(parent.version), null,
                rootSession.documentId, selected.id, 0)
            val before = CollageChildRecoveryStore.publish(storage, null,
                CollageChildRecoveryStore.Draft(anchor, root, child)) {}
            assertTrue(missing.delete())
            val newUri = uri(replacement)
            if (interrupted) {
                val missingOriginal = try {
                    root.verify(storage) {}
                    error("The retained original should be unavailable.")
                } catch (failure: CollageRootRecoveryStore.UnavailableOriginal) { failure }
                val draft = CollageChildRecoveryStore.relinkingSharedOriginal(storage, before, missingOriginal, newUri) {}
                CollageChildRecoveryStore.verify(storage, draft) {}
                val pending = CollageChildRecoveryStore.publish(storage, before.version, draft) {}
                assertEquals(pending, CollageChildRecoveryStore.read(storage))
                assertEquals(parent.version, pending.draft?.parentRelink?.previousVersion)
                assertEquals(parent, CollageRootRecoveryStore.read(storage))
            }

            rule.setContent {
                if (mounted.value) {
                    val current = remember { mutableStateOf(CollageDocument()) }
                    val currentSession = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides picker) {
                        CollageWorkspaceScreenContent(current.value, {
                            current.value = it
                            displayed.value = it
                        }, {}, {}, currentSession.value, { currentSession.value = it })
                    }
                }
            }

            fun chooseSharedOriginal(expectedLaunches: Int) {
                option("Resume tile editing…")
                waitText("Locate an original to resume tile editing")
                rule.onNodeWithText("The requested original is used by Photo 2 in the saved collage " +
                    "and by the saved tile edit.").assertIsDisplayed()
                rule.runOnIdle {
                    assertEquals(expectedLaunches, launches)
                    assertEquals(CollageDocument(), displayed.value)
                }
                assertEquals(before, CollageChildRecoveryStore.read(storage))
                assertEquals(parent, CollageRootRecoveryStore.read(storage))
                assertEquals(other, CollageRootRecoveryStore.read(storage, otherSlot))
                dialog("Choose original")
            }
            if (!interrupted) {
                chooseSharedOriginal(0)
                waitText("Original selection canceled. Your tile editing draft is unchanged.")
                assertEquals(before, CollageChildRecoveryStore.read(storage))
                assertEquals(parent, CollageRootRecoveryStore.read(storage))
                rule.runOnIdle { selection = uri(neighbor) }
                chooseSharedOriginal(1)
                waitText("Could not verify the original photo. Your tile editing draft is unchanged.")
                assertEquals(before, CollageChildRecoveryStore.read(storage))
                assertEquals(parent, CollageRootRecoveryStore.read(storage))
                rule.runOnIdle { selection = newUri }
                chooseSharedOriginal(2)
            } else {
                option("Resume tile editing…")
            }
            waitText("Tile draft resumed")
            val adopted = initial.copy(photos = listOf(sibling, selected.copy(uri = newUri.toString())))
            rule.runOnIdle { assertEquals(adopted, displayed.value) }
            val recovered = requireNotNull(CollageChildRecoveryStore.read(storage).draft)
            assertEquals(child.copy(uri = newUri.toString(), revision = 4L,
                savedOriginalUri = childSave?.content?.image?.toString()), recovered.child)
            val recoveredRoot = CollageRootRecoveryStore.read(storage)
            assertEquals(adopted, recoveredRoot.draft?.document)
            assertEquals(adopted, recoveredRoot.draft?.session?.entryDocument)
            parentSave?.let {
                assertEquals(it.project, recoveredRoot.draft?.session?.savedProject)
                assertEquals(it.content, recoveredRoot.draft?.session?.savedOriginalDocument)
                assertEquals(adopted, recoveredRoot.draft?.session?.savedDocument)
                assertEquals(it, CollageStore.loadNamed(storage, it.project.name))
            }
            assertEquals(recovered.anchor.parentVersion, recoveredRoot.version)
            assertEquals(2L, recovered.anchor.tileRevision)
            assertEquals(other, CollageRootRecoveryStore.read(storage, otherSlot))
            assertNull(CollageTileRecoveryStore.read(storage).draft)
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()

            tap("Done")
            val expected = adopted.copy(photos = listOf(sibling, adopted.photos[1].copy(edits = child.edits)))
            rule.waitUntil(30_000) { displayed.value == expected }
            assertEquals(expected, CollageTileRecoveryStore.read(storage).draft?.document)
            childSave?.let { assertEquals(it, ProjectStore.loadNamed(storage, it.project.name)) }
            parentSave?.let { assertEquals(it, CollageStore.loadNamed(storage, it.project.name)) }
            assertEquals(other, CollageRootRecoveryStore.read(storage, otherSlot))
            assertArrayEquals(sharedBytes, replacement.readBytes())
            assertArrayEquals(neighborBytes, neighbor.readBytes())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
            check(files.deleteRecursively())
        }
    }

    private fun pixels(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        tap(label)
    }

    private fun tap(label: String) {
        val node = rule.onNodeWithText(label, substring = false)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun choose(tag: String, label: String) {
        rule.onNodeWithTag(tag).performScrollToNode(hasText(label, substring = false))
        tap(label)
    }

    private fun dialog(label: String) =
        rule.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog())).performClick()

    private fun waitText(label: String, substring: Boolean = false) = rule.waitUntil(24_000) {
        rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }
}

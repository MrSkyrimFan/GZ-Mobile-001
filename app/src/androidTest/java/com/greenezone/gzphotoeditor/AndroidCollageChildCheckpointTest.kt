package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.Looks
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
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
        require(phase in setOf("full", "seed", "resume"))
        val folder = if (phase == "full") {
            Files.createTempDirectory(activity.cacheDir.toPath(), "collage-child-ui-").toFile()
        } else File(activity.filesDir, "collage-child-process-proof").also {
            if (phase == "seed") check(it.mkdir()) else check(it.isDirectory)
        }
        val marker = File(folder, "seed-pid")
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

        try {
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

            if (phase != "resume") {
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
                choose("collage-sections", "Photos")
                tap("Photo 2")
                choose("collage-tile-actions", "Edit selected")
                waitText("Golden")
                tap("Golden")
                awaitChild {
                    it.anchor.tileId == named.photos[1].id && it.child.edits.grade == golden &&
                        it.child.history.undo.singleOrNull() == named.photos[1].edits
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

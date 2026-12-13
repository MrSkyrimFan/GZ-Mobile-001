package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageAspect
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageHistory
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageSection
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageRootRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val recovery = CollageRootRecoveryStore

    @Test fun coldUnsavedCollageRelinksDuplicateTilesAndKeepsTheirEditsAndHistory() =
        verifyColdUnsavedCollageRelink(secondMissing = false)

    @Test fun coldCollageRelinksTwoOriginalsWithoutChangingTheOtherRecoverySlot() =
        verifyColdUnsavedCollageRelink(secondMissing = true)

    @Test fun coldNamedCollageRelinksTheWorkingOriginalBeforeExplicitSave() =
        verifyColdUnsavedCollageRelink(secondMissing = false, namedRoot = true)

    private fun verifyColdUnsavedCollageRelink(secondMissing: Boolean, namedRoot: Boolean = false) {
        val activity = rule.activity
        val storageRoot = Files.createTempDirectory(activity.cacheDir.toPath(), "gz-cold-collage-").toFile()
        val storage = isolated(activity, storageRoot)
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.isDirectory || providerRoot.mkdirs())
        val sources = Files.createTempDirectory(providerRoot.toPath(), "gz-cold-collage-sources-").toFile()
        val original = File(sources, "original.png")
        val replacement = File(sources, "replacement.png")
        val changed = File(sources, "changed.png")
        val other = File(sources, "unrelated.png")
        val secondOriginal = File(sources, "second-original.png")
        val secondReplacement = File(sources, "second-replacement.png")
        fun uri(file: File) = FileProvider.getUriForFile(activity, "${activity.packageName}.nativework", file)
        fun identity(bytes: ByteArray) = ProMaskSourceRef(NamedProjectIdentity.version(bytes),
            bytes.size.toLong(), ProPixelSize(48, 48))
        val mounted = mutableStateOf(false)
        val generation = mutableIntStateOf(0)
        val displayed = mutableStateOf(CollageDocument())
        val sessionView = mutableStateOf(CollageWorkspaceSession())
        var picked: Uri? = null
        var answers = emptyList<Uri?>()
        var beforePick: (() -> Unit)? = null
        var launches = 0
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.OpenDocument)
                    assertArrayEquals(arrayOf("image/*"), input as Array<*>)
                    launches++
                    beforePick?.invoke()
                    val selected = if (answers.isEmpty()) picked else answers.first().also { answers = answers.drop(1) }
                    if (selected == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(selected))
                }
            }
        }
        try {
            val bytes = raster(Color.rgb(42, 130, 195))
            val unrelated = raster(Color.rgb(80, 175, 64))
            val extraBytes = raster(Color.rgb(164, 60, 118))
            original.writeBytes(bytes)
            replacement.writeBytes(bytes)
            changed.writeBytes(unrelated)
            other.writeBytes(unrelated)
            val first = CollagePhoto(uri(original).toString(), sourceIdentity = identity(bytes))
            val second = CollagePhoto(first.uri, sourceIdentity = first.sourceIdentity,
                edits = EditDocument(grade = Grade(exposure = -.5f)))
            val independent = CollagePhoto(uri(other).toString(), sourceIdentity = identity(unrelated))
            val extra = if (secondMissing) {
                secondOriginal.writeBytes(extraBytes)
                secondReplacement.writeBytes(extraBytes)
                listOf(CollagePhoto(uri(secondOriginal).toString(), sourceIdentity = identity(extraBytes)))
            } else emptyList()
            val entry = CollageDocument(listOf(first, second, independent) + extra)
            val current = entry.copy(layout = entry.layout.copy(
                template = CollageTemplate.STACKED, aspect = CollageAspect.PORTRAIT))
            val history = CollageHistory(undo = listOf(entry))
            val named = if (namedRoot) {
                val name = "Collage before source recovery"
                assertTrue(CollageStore.save(storage, name, entry))
                requireNotNull(CollageStore.loadNamed(storage, name))
            } else null
            val seeded = CollageWorkspaceSession(entryDocument = entry, history = history,
                selectedPhoto = 1, section = CollageSection.TILES, contentRevision = 1L,
                savedProject = named?.project, savedDocument = named?.content ?: CollageDocument())
            val primary = CollageRootRecoveryStore.Slot.PRIMARY
            val slot = if (secondMissing) CollageRootRecoveryStore.Slot.RESUMED_TILE else primary
            val before = recovery.publish(storage, recovery.read(storage, slot),
                CollageRootRecoveryStore.Draft(current, seeded), slot) {}
            val otherCopy = if (secondMissing) {
                val untouched = CollageDocument(listOf(independent))
                recovery.publish(storage, recovery.read(storage, primary), CollageRootRecoveryStore.Draft(
                    untouched, CollageWorkspaceSession(entryDocument = untouched)), primary) {}
            } else null
            assertTrue(original.delete())
            if (secondMissing) assertTrue(secondOriginal.delete())
            fun assertUnchanged() {
                assertEquals(before, recovery.read(storage, slot))
                named?.let { assertEquals(it, CollageStore.loadNamed(storage, it.project.name)) }
                if (otherCopy != null) assertEquals(otherCopy, recovery.read(storage, primary))
            }
            beforePick = {
                assertUnchanged()
                assertEquals(CollageDocument(), displayed.value)
            }

            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    val work = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides picker) {
                        CollageWorkspaceScreenContent(work.value, {
                            work.value = it
                            displayed.value = it
                        }, {}, {}, session.value, {
                            session.value = it
                            sessionView.value = it
                        })
                    }
                }
            }
            fun openRecovery() {
                command("Recover collage…")
                if (secondMissing) {
                    waitText("Collage from resumed tile")
                    rule.onNodeWithText("Collage from resumed tile").assertIsDisplayed().performClick()
                }
            }
            fun chooseOriginal(positions: String, expectedLaunches: Int, next: Boolean = false) {
                waitText(if (next) "Locate the next original" else "Locate an original to recover the collage")
                rule.onNodeWithText("The requested original is used by $positions in the saved collage.").assertIsDisplayed()
                rule.runOnIdle { assertEquals(expectedLaunches, launches) }
                assertUnchanged()
                dialogAction("Choose original")
            }
            fun startOriginalRecovery(expectedLaunches: Int) {
                openRecovery()
                chooseOriginal("Photos 1 and 2", expectedLaunches)
            }
            rule.runOnIdle { mounted.value = true }
            openRecovery()
            waitText("Locate an original to recover the collage")
            rule.onNodeWithText("The requested original is used by Photos 1 and 2 in the saved collage.").assertIsDisplayed()
            dialogAction("Cancel")
            waitText("Original selection canceled. You can recover this collage again.")
            rule.runOnIdle { assertEquals(0, launches) }
            assertUnchanged()
            startOriginalRecovery(0)
            waitText("Original selection canceled. You can recover this collage again.")
            assertUnchanged()
            rule.runOnIdle {
                assertEquals(CollageDocument(), displayed.value)
                picked = uri(changed)
            }
            startOriginalRecovery(1)
            waitText("Could not verify the original photo. The collage recovery copy is unchanged.")
            assertUnchanged()
            val replacementUri = uri(replacement).toString()
            if (secondMissing) {
                rule.runOnIdle { answers = listOf(uri(replacement), null) }
                startOriginalRecovery(2)
                chooseOriginal("Photo 4", 3, next = true)
                waitText("Original selection canceled. You can recover this collage again.")
                assertUnchanged()
                rule.runOnIdle { answers = listOf(uri(replacement), uri(changed)) }
                startOriginalRecovery(4)
                chooseOriginal("Photo 4", 5, next = true)
                waitText("Could not verify the original photo. The collage recovery copy is unchanged.")
                assertUnchanged()
            }
            rule.runOnIdle {
                assertEquals(CollageDocument(), displayed.value)
                if (secondMissing) answers = listOf(uri(replacement), uri(secondReplacement))
                else picked = uri(replacement)
            }
            startOriginalRecovery(if (secondMissing) 6 else 2)
            if (secondMissing) chooseOriginal("Photo 4", 7, next = true)
            waitText("Collage recovered")
            val photos = listOf(first.copy(uri = replacementUri), second.copy(uri = replacementUri), independent) +
                extra.map { it.copy(uri = uri(secondReplacement).toString()) }
            val rebound = current.copy(photos = photos)
            val earlier = entry.copy(photos = photos)
            val receipt = requireNotNull(recovery.read(storage, slot).draft)
            if (otherCopy != null) assertEquals(otherCopy, recovery.read(storage, primary))
            assertEquals(rebound, receipt.document)
            assertEquals(listOf(earlier), receipt.session.history.undo)
            assertEquals(if (secondMissing) 3L else 2L, receipt.session.contentRevision)
            assertEquals(1, receipt.session.selectedPhoto)
            assertEquals(seeded.documentId, receipt.session.documentId)
            named?.let {
                assertEquals(it.project, receipt.session.savedProject)
                assertEquals(it.content, receipt.session.savedOriginalDocument)
                assertEquals(earlier, receipt.session.savedDocument)
                assertEquals(it, CollageStore.loadNamed(storage, it.project.name))
            }

            rule.runOnIdle {
                displayed.value = CollageDocument()
                generation.intValue++
            }
            openRecovery()
            waitText("Collage recovered")
            rule.runOnIdle {
                assertEquals(if (secondMissing) 8 else 3, launches)
                assertEquals(rebound, displayed.value)
                assertEquals(1, sessionView.value.selectedPhoto)
            }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(earlier, displayed.value) }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(rebound, displayed.value) }
            if (named != null) {
                assertEquals(named, CollageStore.loadNamed(storage, named.project.name))
                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.runOnIdle { assertEquals(earlier, displayed.value) }
                command("Save project")
                waitText("Save collage changes?")
                dialogAction("Save")
                waitText("Collage project saved")
                val updated = requireNotNull(CollageStore.loadNamed(storage, named.project.name))
                assertEquals(named.project.id, updated.project.id)
                assertNotEquals(named.project.version, updated.project.version)
                assertEquals(earlier, updated.content)
                rule.waitUntil(20_000) {
                    recovery.read(storage, slot).draft?.session?.let {
                        it.savedProject == updated.project && it.savedOriginalDocument == null
                    } == true
                }
            }
            assertArrayEquals(bytes, replacement.readBytes())
            assertArrayEquals(unrelated, other.readBytes())
            if (secondMissing) {
                assertArrayEquals(extraBytes, secondReplacement.readBytes())
                assertEquals(otherCopy, recovery.read(storage, primary))

                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
                val checkpoint = recovery.read(storage, slot)
                val session = requireNotNull(checkpoint.draft).session
                val layoutWithoutLastPhoto = rebound.copy(photos = photos.dropLast(1))
                val historyOnly = recovery.publish(storage, checkpoint, CollageRootRecoveryStore.Draft(
                    layoutWithoutLastPhoto, session.copy(entryDocument = layoutWithoutLastPhoto,
                        entryHistory = CollageHistory(), history = CollageHistory(undo = listOf(rebound)),
                        contentRevision = session.contentRevision + 1)
                ), slot) {}
                assertTrue(secondReplacement.delete())
                rule.runOnIdle {
                    displayed.value = CollageDocument()
                    mounted.value = true
                }
                openRecovery()
                waitText("Work preserved")
                rule.onNodeWithText("The original is used in an earlier saved state or edit history and has no " +
                    "photo position in the saved layout. Your current collage is unchanged.").assertIsDisplayed()
                rule.onNodeWithText("Choose original").assertDoesNotExist()
                rule.runOnIdle {
                    assertEquals(8, launches)
                    assertEquals(CollageDocument(), displayed.value)
                }
                assertEquals(historyOnly, recovery.read(storage, slot))
                assertEquals(otherCopy, recovery.read(storage, primary))
                dialogAction("Keep editing")
            }
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(storageRoot.deleteRecursively())
            check(sources.deleteRecursively())
        }
    }

    @Test fun resumesNamedLayoutHistoryAfterFreshMountAndRejectsAChangedOriginal() {
        val activity = rule.activity
        val phase = InstrumentationRegistry.getArguments().getString("gzCollageRootPhase", "full")
        require(phase in setOf("full", "seed", "resume"))
        val folder = if (phase == "full") {
            Files.createTempDirectory(activity.cacheDir.toPath(), "collage-root-ui-").toFile()
        } else File(activity.filesDir, "collage-root-process-proof").also {
            if (phase == "seed") check(it.mkdir()) else check(it.isDirectory)
        }
        val heldPublish = if (phase == "full") HeldRootPublish() else null
        val storage = isolated(activity, folder, heldPublish)
        val marker = File(folder, "test-seed-pid")
        val resolver = activity.contentResolver
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val displayed = mutableStateOf(CollageDocument())
        val sessionView = mutableStateOf(CollageWorkspaceSession())
        var source: Uri? = null
        var ownedSourceFile: File? = null
        var failure: Throwable? = null
        try {
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val content = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(content.value, {
                            content.value = it
                            displayed.value = it
                        }, {}, {}, session.value, {
                            session.value = it
                            sessionView.value = it
                        })
                    }
                }
            }

            val originalBytes = raster(Color.rgb(42, 130, 195))
            if (phase != "resume") {
                val uri = if (phase == "full") {
                    val root = File(activity.filesDir, "collage-package-sources-v1")
                    check(root.mkdirs() || root.isDirectory)
                    val file = File.createTempFile("gz-collage-root-", ".png", root).also { ownedSourceFile = it }
                    FileProvider.getUriForFile(activity, "${activity.packageName}.nativework", file).also { source = it }
                } else {
                    requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-collage-root-" + UUID.randomUUID() + ".png")
                            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        })).also { source = it }
                }
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalBytes) }
                if (phase == "full") {
                    assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
                } else {
                    assertEquals(1, resolver.update(uri, ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }, null, null))
                }
                val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                    originalBytes.size.toLong(), ProPixelSize(48, 48))
                val original = CollageDocument(List(2) { CollagePhoto(uri.toString(), sourceIdentity = identity) })
                assertTrue(CollageStore.save(storage, "Root proof original", original))

                command("Open project…")
                waitText("Root proof original")
                rule.onNodeWithText("Root proof original").performClick()
                dialogAction("Open")
                waitText("Saved collage opened")
                choose("collage-layouts", CollageTemplate.STACKED.label)
                choose("collage-sections", CollageSection.ASPECT.label)
                choose("collage-aspects", CollageAspect.PORTRAIT.label)
                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                choose("collage-sections", CollageSection.TILES.label)
                rule.onNodeWithText("Photo 2").performClick()
                rule.waitUntil(20_000) {
                    recovery.read(storage).draft?.let {
                        it.session.history.undo.size == 1 && it.session.history.redo.size == 1 &&
                            it.session.selectedPhoto == 1 && it.session.section == CollageSection.TILES
                    } ?: false
                }
                if (phase == "seed") {
                    val written = requireNotNull(recovery.read(storage).version)
                    marker.writeText(Process.myPid().toString() + "\n" + written)
                    Log.i("GzCollageRootProcess", "seed pid=" + Process.myPid() + " version=" + written)
                    return
                }
                rule.runOnIdle {
                    displayed.value = CollageDocument()
                    sessionView.value = CollageWorkspaceSession()
                    epoch.intValue++
                }
            }
            val checkpoint = recovery.read(storage)
            val expected = requireNotNull(checkpoint.draft)
            val uri = Uri.parse(expected.document.photos.first().uri).also {
                if (phase == "full") assertEquals(requireNotNull(source), it)
                source = it
            }
            if (phase == "resume") {
                val seed = marker.readLines()
                assertNotEquals(seed.first().toInt(), Process.myPid())
                assertEquals(seed[1], checkpoint.version)
                Log.i("GzCollageRootProcess", "resume pid=" + Process.myPid() + " oldPid=" + seed.first() +
                    " version=" + checkpoint.version)
            }
            val named = requireNotNull(CollageStore.loadNamed(storage, "Root proof original"))
            assertEquals(named.project, expected.session.savedProject)
            assertEquals(named.content, expected.session.entryDocument)
            assertEquals(named.content, expected.session.savedDocument)
            assertEquals(named.content, expected.session.history.undo.single())
            assertEquals(CollageTemplate.STACKED, expected.document.layout.template)
            assertEquals(CollageAspect.SQUARE, expected.document.layout.aspect)
            assertEquals(CollageAspect.PORTRAIT, expected.session.history.redo.single().layout.aspect)
            rule.onNodeWithText("Use Options to add photos or open a saved project.").assertIsDisplayed()

            val changedBytes = raster(Color.RED)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(changedBytes) }
            if (phase == "full") {
                val changed = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
                assertArrayEquals(changedBytes, changed)
                assertNotEquals(NamedProjectIdentity.version(originalBytes), NamedProjectIdentity.version(changed))
            }
            command("Recover collage…")
            waitText("Work preserved")
            dialogAction("Keep editing")
            rule.runOnIdle { assertTrue(displayed.value.photos.isEmpty()) }
            assertEquals(checkpoint, recovery.read(storage))

            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalBytes) }
            if (phase == "full") {
                assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
            command("Recover collage…")
            waitText("Collage recovered")
            rule.runOnIdle {
                assertEquals(expected.document, displayed.value)
                assertEquals(expected.session.copy(preserveOtherRoot = true), sessionView.value)
            }
            rule.onNodeWithText("Photo 2").assertIsSelected()
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(CollageAspect.PORTRAIT, displayed.value.layout.aspect) }
            val redoRevision = expected.session.contentRevision + 1L
            rule.waitUntil(20_000) { recovery.read(storage).draft?.session?.contentRevision == redoRevision }
            rule.runOnIdle { heldPublish?.arm() }

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(expected.document, displayed.value) }
            if (heldPublish == null) {
                rule.waitUntil(20_000) { recovery.read(storage).draft?.session?.contentRevision == redoRevision + 1L }
            } else {
                assertTrue("Undo did not begin publishing its Collage checkpoint", heldPublish.awaitEntered())
            }

            try {
                command("Delete")
                dialogAction("Delete")
            } finally {
                heldPublish?.release()
            }
            waitText("Collage deleted.")
            assertNull(recovery.read(storage).draft)
            assertEquals(named, CollageStore.loadNamed(storage, "Root proof original"))
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            heldPublish?.release()
            val bodyFailed = failure != null
            fun cleanup(step: () -> Unit) {
                try {
                    step()
                } catch (error: Throwable) {
                    val original = failure
                    if (original == null) failure = error
                    else if (original !== error) original.addSuppressed(error)
                }
            }
            cleanup { rule.runOnIdle { mounted.value = false } }
            cleanup { rule.waitForIdle() }
            if (phase != "seed" || !marker.isFile) {
                if (phase == "full") {
                    cleanup {
                        ownedSourceFile?.let {
                            check(!it.exists() || it.delete()) { "Could not remove the owned Collage source fixture." }
                        }
                    }
                } else {
                    cleanup { source?.let { resolver.delete(it, null, null) } }
                }
                cleanup {
                    check(!folder.exists() || folder.deleteRecursively()) { "Could not remove the Collage test storage." }
                }
            }
            if (!bodyFailed) failure?.let { throw it }
        }
    }

    @Test fun failedPublicationKeepsVerifiedRootAndRejectsStaleReplacement() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-root-cas-").toFile()
        try {
            val context = isolated(activity, folder)
            val empty = CollageDocument()
            val document = CollageDocument(listOf(CollagePhoto("content://gz.example/root",
                sourceIdentity = ProMaskSourceRef("a".repeat(64), 50, ProPixelSize(48, 48)))))
            val history = CollageHistory(undo = listOf(empty))
            val draft = CollageRootRecoveryStore.Draft(document, CollageWorkspaceSession(
                entryDocument = empty, history = history, contentRevision = 1))
            val before = recovery.read(context)
            val receipt = recovery.publish(context, before, draft) {}
            val file = requireNotNull(folder.listFiles()).single()
            val exact = file.readBytes()
            assertEquals(receipt, recovery.read(isolated(activity, folder)))
            assertThrows(IllegalArgumentException::class.java) { CollageStore.encode(empty) }

            val next = draft.copy(document = document.copy(layout = document.layout.copy(aspect = CollageAspect.PORTRAIT)),
                session = draft.session.copy(contentRevision = 2, history = CollageHistory(undo = listOf(empty, document))))
            assertThrows(IllegalStateException::class.java) { recovery.publish(context, before, next) {} }
            assertThrows(IOException::class.java) {
                recovery.publish(context, receipt, next) {
                    if (File(file.path + ".save-pending").isFile) throw IOException("Lost before acknowledgement")
                }
            }
            assertArrayEquals(exact, file.readBytes())
            assertEquals(receipt, recovery.read(context))
            val newer = recovery.publish(context, receipt, next) {}
            assertThrows(IllegalStateException::class.java) { recovery.publish(context, newer, draft) {} }
            recovery.discardOwned(context, UUID.randomUUID().toString(), receipt.version)
            assertThrows(IOException::class.java) {
                recovery.discardOwned(context, draft.session.documentId, receipt.version)
            }
            assertEquals(newer, recovery.read(context))
            val retirement = requireNotNull(recovery.discardOwned(context, draft.session.documentId, newer.version))
            assertNull(recovery.read(context).draft)
            recovery.undoRetirement(context, retirement)
            assertEquals(newer, recovery.read(context))
            val distinct = requireNotNull(recovery.discardOwned(context, draft.session.documentId, newer.version))
            assertNotEquals(retirement.version, distinct.version)
            recovery.undoRetirement(context, retirement)
            assertEquals(distinct.version, recovery.read(context).version)
            assertNull(recovery.read(context).draft)
            recovery.undoRetirement(context, distinct)
            assertEquals(newer, recovery.read(context))
        } finally {
            folder.deleteRecursively()
        }
    }

    internal class HeldRootPublish {
        private val armed = AtomicBoolean()
        private val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)

        fun arm() { armed.set(true) }

        fun hasEntered(): Boolean = entered.count == 0L

        fun awaitEntered(): Boolean = entered.await(20, TimeUnit.SECONDS)

        fun release() { released.countDown() }

        fun beforeFilesDir() {
            if (!armed.get() || !Thread.currentThread().stackTrace.any {
                    it.className == CollageRootRecoveryStore::class.java.name && it.methodName == "publish"
                } || !armed.compareAndSet(true, false)) return
            // Block after publish holds the store monitor and before it writes the new revision.
            entered.countDown()
            check(released.await(30, TimeUnit.SECONDS)) { "Timed out holding the Collage checkpoint publisher" }
        }
    }

    private fun isolated(host: Context, folder: File, heldPublish: HeldRootPublish? = null): Context =
        object : ContextWrapper(host) {
            override fun getFilesDir(): File {
                heldPublish?.beforeFilesDir()
                return folder
            }
        }

    private fun raster(color: Int): ByteArray {
        val image = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        return try {
            image.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
    }

    private fun choose(tag: String, label: String) {
        rule.onNodeWithTag(tag).performScrollToNode(hasText(label))
        rule.onNodeWithText(label).performClick()
    }

    private fun command(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        rule.onNodeWithText(label).performClick()
    }

    private fun dialogAction(label: String) {
        rule.onNode(hasText(label) and hasAnyAncestor(isDialog())).performClick()
    }

    private fun waitText(label: String) = rule.waitUntil(20_000) {
        rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
}

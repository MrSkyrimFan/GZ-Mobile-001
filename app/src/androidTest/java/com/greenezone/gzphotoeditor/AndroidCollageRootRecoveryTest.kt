package com.greenezone.gzphotoeditor

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Process
import android.provider.BaseColumns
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
import androidx.compose.ui.geometry.Offset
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
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageSection
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import com.greenezone.gzphotoeditor.ui.FrameControl
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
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
        val arguments = InstrumentationRegistry.getArguments()
        val phase = arguments.getString("gzCollageRootPhase", "full")
        if (phase == "parent-held-seed" || phase == "parent-held-resume") {
            val attempt = requireNotNull(arguments.getString("gzCollageRootAttempt")) { "Collage parent attempt is required" }
            verifyParentRootPublicationInterruption(activity, seed = phase == "parent-held-seed", attempt = attempt)
            return
        }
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

                seedNamedRootWithBothHistoryBranches()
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

    private fun verifyParentRootPublicationInterruption(activity: Activity, seed: Boolean, attempt: String) {
        require(Regex("[A-Za-z0-9_-]{1,64}").matches(attempt)) { "Invalid Collage parent attempt" }
        val folder = File(activity.filesDir, "collage-parent-" + attempt)
        if (seed) check(folder.mkdir()) { "Collage parent attempt already exists: " + attempt }
        else check(folder.isDirectory) { "Collage parent attempt is missing: " + attempt }
        val live = File(folder, "live")
        val prior = File(folder, "prior")
        val storage = ParentRootStorage(activity, live)
        val slot = CollageRootRecoveryStore.Slot.PRIMARY
        val root = File(live, slot.fileName)
        val priorRoot = File(prior, slot.fileName)
        val priorNamed = File(prior, "named.gzc")
        val ready = File(folder, "root-held.ready")
        val mediaReceipt = File(folder, "seed-media.json")
        val hold = HeldParentRootPublish(root, priorRoot, ready, attempt)
        val resolver = activity.contentResolver
        val originalBytes = raster(Color.rgb(42, 130, 195))
        val namedLabel = "Root proof original"
        val mounted = mutableStateOf(false)
        val displayed = mutableStateOf(CollageDocument())
        val sessionView = mutableStateOf(CollageWorkspaceSession())
        var cleanupMedia: ParentSeedMedia? = null
        var mountRequested = false
        var failure: Throwable? = null

        try {
            if (seed) check(live.mkdir() && prior.mkdir())
            else check(live.isDirectory && prior.isDirectory)
            rule.setContent {
                if (mounted.value) {
                    val content = remember { mutableStateOf(CollageDocument()) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession()) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(content.value, {
                            content.value = it
                            displayed.value = it
                        }, {}, {}, session.value, {
                            session.value = it
                            sessionView.value = it
                        }, onParentRootVerified = if (seed) hold::observe else null)
                    }
                }
            }

            if (seed) {
                val displayName = "gz-parent-" + UUID.randomUUID().toString().replace("-", "").take(14) + ".png"
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }))
                val media = ParentSeedMedia(uri, displayName, Process.myPid()).also { cleanupMedia = it }
                media.checkProvider(activity, allowPending = true)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalBytes) }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null))
                media.checkProvider(activity, allowPending = false)
                media.save(mediaReceipt, attempt, activity.packageName)
                val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                    originalBytes.size.toLong(), ProPixelSize(48, 48))
                val namedDocument = CollageDocument(List(2) {
                    CollagePhoto(uri.toString(), sourceIdentity = identity)
                })
                assertTrue(CollageStore.save(storage, namedLabel, namedDocument))
                mountRequested = true
                rule.runOnIdle { mounted.value = true }
                seedNamedRootWithBothHistoryBranches()
                rule.onNodeWithText("Photo 2").assertIsSelected()
                rule.waitUntil(20_000) {
                    recovery.read(storage, slot).draft?.session?.let {
                        it.contentRevision == 3L && it.section == CollageSection.TILES &&
                            it.selectedPhoto == 1 && it.history.undo.size == 1 && it.history.redo.size == 1
                    } == true
                }
                val tilesCheckpoint = recovery.read(storage, slot)
                val tiles = requireNotNull(tilesCheckpoint.draft)
                val named = requireNotNull(CollageStore.loadNamed(storage, namedLabel))
                assertEquals(namedDocument, named.content)
                assertParentPredecessor(tiles, named.content, CollageSection.TILES)
                assertEquals(named.project, tiles.session.savedProject)

                choose("collage-sections", CollageSection.FRAME.label)
                val adjustment = rule.onNodeWithContentDescription("Adjust Spacing")
                adjustment.performScrollTo().assertIsDisplayed().assertIsEnabled()
                // The deck selection publishes a new version at the same revision. Pin the exact changed field.
                val expected = tiles.copy(session = tiles.session.copy(section = CollageSection.FRAME))
                rule.waitUntil(20_000) {
                    val checkpoint = recovery.read(storage, slot)
                    checkpoint.version != null && checkpoint.version != tilesCheckpoint.version &&
                        checkpoint.draft == expected
                }
                val predecessor = recovery.read(storage, slot)
                assertEquals(expected, predecessor.draft)
                assertParentPredecessor(expected, named.content)
                assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
                val rawNamed = namedParentFile(live).readBytes()
                assertEquals(named.project.version, NamedProjectIdentity.version(rawNamed))
                priorNamed.writeBytes(rawNamed)
                val rawPredecessor = root.readBytes()
                assertEquals(predecessor.version, NamedProjectIdentity.version(rawPredecessor))
                priorRoot.writeBytes(rawPredecessor)
                assertEquals(predecessor, recovery.read(isolated(activity, prior), slot))
                hold.arm(predecessor)
                adjustment.performTouchInput {
                    // The leftmost pixel is inside the control and beyond the slider's half-thumb inset.
                    swipe(start = center, end = Offset(1f, centerY), durationMillis = 400)
                }
                rule.waitUntil(20_000) { hold.verificationFinished() }
                val preReadyDeadline = hold.authorizeAfterGesture()
                val readyAt = hold.awaitReady(preReadyDeadline)
                hold.awaitSeedCompletion(readyAt)
                throw AssertionError("The held Collage parent seed completed without a process stop", hold.failure.get())
            }

            val savedSeedMarker = ready.readText()
            val seedPid = requireNotNull(Regex(" pid=([0-9]+) ").find(savedSeedMarker)).groupValues[1].toInt()
            assertTrue(seedPid > 0)
            assertNotEquals(seedPid, Process.myPid())
            // Read only the independent copy until the live transaction's raw identities have been checked.
            val predecessor = recovery.read(isolated(activity, prior), slot)
            val expected = requireNotNull(predecessor.draft)
            val candidateBytes = rawHeldParentCandidate(root, priorRoot, requireNotNull(predecessor.version))
            val candidateVersion = NamedProjectIdentity.version(candidateBytes)
            assertEquals(parentRootHeldMarker(attempt, seedPid, predecessor, candidateVersion) + "\n", savedSeedMarker)
            val media = ParentSeedMedia.load(mediaReceipt, attempt, seedPid, activity.packageName)
            media.checkProvider(activity, allowPending = false)
            cleanupMedia = media

            val uri = media.uri
            val sourceIdentity = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                originalBytes.size.toLong(), ProPixelSize(48, 48))
            assertEquals(2, expected.document.photos.size)
            expected.document.photos.forEach {
                assertEquals(uri.toString(), it.uri)
                assertEquals(sourceIdentity, it.sourceIdentity)
            }
            val candidateCopy = File(folder, "candidate")
            check(candidateCopy.mkdir()) { "Collage parent attempt already resumed: " + attempt }
            File(candidateCopy, slot.fileName).writeBytes(candidateBytes)
            assertEquals(CollageRootRecoveryStore.Snapshot(expectedHeldParentCandidate(expected), candidateVersion),
                recovery.read(isolated(activity, candidateCopy), slot))

            val expectedNamed = requireNotNull(expected.session.savedProject)
            assertEquals(namedLabel, expectedNamed.name)
            assertRawNamedParent(live, priorNamed, expectedNamed)
            val named = requireNotNull(CollageStore.loadNamed(storage, namedLabel))
            assertEquals(expectedNamed, named.project)
            assertParentPredecessor(expected, named.content)
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })

            mountRequested = true
            rule.runOnIdle { mounted.value = true }
            rule.onNodeWithText("Use Options to add photos or open a saved project.").assertIsDisplayed()
            command("Recover collage…")
            waitText("Collage recovered")
            rule.runOnIdle {
                assertEquals(expected.document, displayed.value)
                assertEquals(expected.session.copy(preserveOtherRoot = true), sessionView.value)
            }
            assertArrayEquals(priorRoot.readBytes(), root.readBytes())
            for (suffix in listOf(".save-pending", ".save-previous")) {
                for (staging in listOf("", ".bak", ".new")) {
                    assertFalse(File(root.path + suffix + staging).exists())
                }
            }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            rule.onNodeWithContentDescription("Redo").assertIsEnabled()
            choose("collage-sections", CollageSection.TILES.label)
            rule.onNodeWithText("Photo 2").assertIsSelected()
            choose("collage-sections", CollageSection.ASPECT.label)
            choose("collage-aspects", CollageAspect.LANDSCAPE.label)
            val fresh = expected.document.copy(layout = expected.document.layout.copy(aspect = CollageAspect.LANDSCAPE))
            val freshSession = expected.session.copy(contentRevision = 4L, section = CollageSection.ASPECT,
                history = CollageHistory(undo = expected.session.history.undo + expected.document))
            rule.runOnIdle { assertEquals(fresh, displayed.value) }
            rule.waitUntil(20_000) {
                recovery.read(storage, slot).draft == CollageRootRecoveryStore.Draft(fresh, freshSession)
            }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            val undoSession = freshSession.copy(contentRevision = 5L,
                history = CollageHistory(undo = expected.session.history.undo, redo = listOf(fresh)))
            rule.runOnIdle { assertEquals(expected.document, displayed.value) }
            rule.waitUntil(20_000) {
                recovery.read(storage, slot).draft == CollageRootRecoveryStore.Draft(expected.document, undoSession)
            }
            choose("collage-sections", CollageSection.TILES.label)
            rule.onNodeWithText("Photo 2").assertIsSelected()
            assertRawNamedParent(live, priorNamed, expectedNamed)
            assertEquals(named, CollageStore.loadNamed(storage, namedLabel))
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            val bodyFailed = failure != null
            fun cleanup(step: () -> Unit): Boolean {
                return try {
                    step()
                    true
                } catch (error: Throwable) {
                    val original = failure
                    if (original == null) failure = error
                    else if (original !== error) original.addSuppressed(error)
                    false
                }
            }
            val disarmed = !seed || cleanup { hold.abort() }
            val unmounted = !mountRequested || cleanup {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            val drained = unmounted && (!mountRequested || cleanup { storage.drainAndClose(slot) })
            if (disarmed && drained) {
                val media = cleanupMedia
                val sourceClean = if (media == null) seed else cleanup {
                    media.checkProvider(activity, allowPending = seed)
                    assertEquals("Delete the verified seed-owned MediaStore row", 1,
                        resolver.delete(media.uri, null, null))
                }
                if (sourceClean) cleanup {
                    check(folder.deleteRecursively()) { "Could not remove Collage parent attempt storage" }
                }
            }
            if (!bodyFailed) failure?.let { throw it }
        }
    }

    private fun assertParentPredecessor(draft: CollageRootRecoveryStore.Draft, baseline: CollageDocument,
        section: CollageSection = CollageSection.FRAME) {
        val stacked = baseline.copy(layout = baseline.layout.copy(template = CollageTemplate.STACKED))
        val portrait = stacked.copy(layout = stacked.layout.copy(aspect = CollageAspect.PORTRAIT))
        val session = draft.session
        assertEquals(CollageTemplate.GRID, baseline.layout.template)
        assertEquals(CollageAspect.SQUARE, baseline.layout.aspect)
        assertEquals(.012f, baseline.layout.gap, 0f)
        assertEquals(2, baseline.photos.size)
        assertNotEquals(baseline.photos[0].id, baseline.photos[1].id)
        assertEquals(baseline.photos[0].uri, baseline.photos[1].uri)
        assertEquals(baseline.photos[0].sourceIdentity, baseline.photos[1].sourceIdentity)
        assertEquals(stacked, draft.document)
        assertEquals(3L, session.contentRevision)
        assertEquals(1, session.selectedPhoto)
        assertEquals(section, session.section)
        assertEquals(FrameControl.GAP, session.control)
        assertEquals(baseline, session.entryDocument)
        assertEquals(baseline, session.savedDocument)
        assertNull(session.savedOriginalDocument)
        assertEquals(CollageHistory(), session.entryHistory)
        assertEquals(CollageHistory(), session.savedHistory)
        assertEquals(CollageHistory(undo = listOf(baseline), redo = listOf(portrait)), session.history)
        assertTrue(session.tileRevisions.isEmpty())
        assertNull(session.recoveredTileVersion)
    }

    private fun assertRawNamedParent(live: File, priorNamed: File, expected: NamedProjectRef) {
        val priorBytes = priorNamed.readBytes()
        assertEquals("Independent named payload version", expected.version, NamedProjectIdentity.version(priorBytes))
        val encodedName = Base64.getUrlEncoder().withoutPadding().encodeToString(expected.name.toByteArray(Charsets.UTF_8))
        val file = namedParentFile(live)
        assertEquals(encodedName + ".gzc", file.name)
        val entries = requireNotNull(file.parentFile?.list()).toSet()
        // Inspect raw directory entries before loadNamed can recover a pending named publication.
        for (transaction in listOf("", ".save-pending", ".save-previous")) {
            for (atomic in listOf("", ".bak", ".new")) {
                val suffix = transaction + atomic
                if (suffix.isNotEmpty()) {
                    assertFalse("Unexpected named transaction sidecar: " + suffix, file.name + suffix in entries)
                }
            }
        }
        assertArrayEquals("Live named payload", priorBytes, file.readBytes())
    }

    private fun namedParentFile(live: File): File =
        requireNotNull(File(live, "gz_collages").listFiles { file -> file.isFile && file.extension == "gzc" }).single()

    private fun seedNamedRootWithBothHistoryBranches() {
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

    private data class ParentSeedMedia(val uri: Uri, val displayName: String, val seedPid: Int) {
        fun checkProvider(activity: Activity, allowPending: Boolean) {
            val path = uri.pathSegments
            check(uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY && path.size == 4 &&
                path[0] in setOf(MediaStore.VOLUME_EXTERNAL, MediaStore.VOLUME_EXTERNAL_PRIMARY))
            val rowId = ContentUris.parseId(uri)
            check(rowId > 0 && uri == ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(path[0]), rowId))
            check(Regex("gz-parent-[0-9a-f]{14}\\.png").matches(displayName))
            val columns = arrayOf(BaseColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.IS_PENDING)
            val row = requireNotNull(activity.contentResolver.query(uri, columns, null, null, null)) {
                "Could not verify Collage parent source row"
            }
            row.use {
                check(it.moveToFirst() && it.getLong(0) == rowId && it.getString(1) == displayName &&
                    it.getString(2) == activity.packageName && it.getString(3) == "image/png" &&
                    (it.getInt(4) == 0 || allowPending && it.getInt(4) == 1) && !it.moveToNext()) {
                    "The Collage parent source is not the seed-owned MediaStore row"
                }
            }
        }

        fun save(receipt: File, attempt: String, owner: String) {
            val record = JSONObject().put("attempt", attempt).put("seedPid", seedPid).put("owner", owner)
                .put("uri", uri.toString()).put("rowId", ContentUris.parseId(uri)).put("displayName", displayName)
            check(receipt.createNewFile()) { "Collage parent source receipt already exists" }
            FileOutputStream(receipt).use { output ->
                output.write(record.toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
        }

        companion object {
            fun load(receipt: File, attempt: String, seedPid: Int, owner: String): ParentSeedMedia {
                val record = JSONObject(receipt.readText())
                check(record.getString("attempt") == attempt && record.getInt("seedPid") == seedPid &&
                    record.getString("owner") == owner)
                val uri = Uri.parse(record.getString("uri"))
                check(ContentUris.parseId(uri) == record.getLong("rowId"))
                return ParentSeedMedia(uri, record.getString("displayName"), seedPid)
            }
        }
    }

    private class ParentRootStorage(host: Context, private val folder: File) : ContextWrapper(host) {
        private val closed = AtomicBoolean()

        override fun getFilesDir(): File {
            check(!closed.get()) { "The Collage parent attempt storage has been closed" }
            return folder
        }

        fun drainAndClose(slot: CollageRootRecoveryStore.Slot) {
            val drain = FutureTask<Unit> {
                synchronized(CollageRootRecoveryStore) {
                    // Join the current writer and rollback under the store's monitor, then fence later access.
                    CollageRootRecoveryStore.read(this, slot)
                    closed.set(true)
                }
            }
            Thread(drain, "gz-collage-parent-drain").also { it.isDaemon = true }.start()
            drain.get(20, TimeUnit.SECONDS)
        }
    }

    private class HeldParentRootPublish(
        private val root: File, private val priorRoot: File, private val ready: File, private val attempt: String
    ) {
        private enum class ReadyAuthority { WAITING_FOR_GESTURE, AUTHORIZED, ADMITTED, ABORTED }

        private val decision = Any()
        private val authority = AtomicReference(ReadyAuthority.WAITING_FOR_GESTURE)
        private val stagedReady = File(ready.path + ".new")
        private var armed: CollageRootRecoveryStore.Snapshot? = null
        private var preReadyDeadline: Long? = null
        private var readyAtNanos: Long? = null
        private var readyMayExist = false
        private val verified = CountDownLatch(1)
        private val gestureDecision = CountDownLatch(1)
        private val readyDecision = CountDownLatch(1)
        private val release = CountDownLatch(1)
        private val finished = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()

        fun arm(predecessor: CollageRootRecoveryStore.Snapshot) = synchronized(decision) {
            check(authority.get() == ReadyAuthority.WAITING_FOR_GESTURE && armed == null && verified.count == 1L)
            armed = predecessor
        }

        fun verificationFinished(): Boolean = verified.count == 0L

        fun authorizeAfterGesture(): Long = synchronized(decision) {
            failure.get()?.let { throw AssertionError("Collage parent verification failed", it) }
            check(verified.count == 0L &&
                authority.compareAndSet(ReadyAuthority.WAITING_FOR_GESTURE, ReadyAuthority.AUTHORIZED))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            preReadyDeadline = deadline
            gestureDecision.countDown()
            deadline
        }

        fun awaitReady(deadline: Long): Long {
            val signalled = try {
                readyDecision.await((deadline - System.nanoTime()).coerceAtLeast(0L), TimeUnit.NANOSECONDS)
            } catch (interrupted: InterruptedException) {
                revokeBeforeAdmission()
                // The seed's teardown serializes an abort if the observer already admitted readiness.
                throw interrupted
            }
            if (!signalled && revokeBeforeAdmission()) {
                error("The Collage parent observer missed the readiness deadline")
            }
            // If admission won the race, the observer publishes its decision while holding this monitor.
            return synchronized(decision) {
                failure.get()?.let { throw AssertionError("Collage parent verification failed", it) }
                check(authority.get() == ReadyAuthority.ADMITTED) { "The Collage parent observer did not publish readiness" }
                requireNotNull(readyAtNanos)
            }
        }

        fun awaitSeedCompletion(readyAt: Long) {
            val deadline = readyAt + TimeUnit.SECONDS.toNanos(135)
            check(finished.await((deadline - System.nanoTime()).coerceAtLeast(0L), TimeUnit.NANOSECONDS)) {
                "The held Collage parent callback did not finish"
            }
        }

        private fun revokeBeforeAdmission(): Boolean =
            authority.compareAndSet(ReadyAuthority.WAITING_FOR_GESTURE, ReadyAuthority.ABORTED) ||
                authority.compareAndSet(ReadyAuthority.AUTHORIZED, ReadyAuthority.ABORTED)

        private fun requireReadyAuthorization(deadline: Long) {
            check(deadline - System.nanoTime() > 0L && !Thread.currentThread().isInterrupted &&
                authority.get() == ReadyAuthority.AUTHORIZED) { "Collage parent readiness expired, aborted or interrupted" }
        }

        private fun publishVerifiedReady(marker: String, deadline: Long): Long {
            requireReadyAuthorization(deadline)
            check(stagedReady.createNewFile()) { "A staged Collage parent ready proof already exists" }
            FileOutputStream(stagedReady).use { output ->
                output.write((marker + "\n").toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            return synchronized(decision) {
                requireReadyAuthorization(deadline)
                check(!ready.exists()) { "A Collage parent ready proof already exists" }
                readyMayExist = true
                Files.move(stagedReady.toPath(), ready.toPath(), StandardCopyOption.ATOMIC_MOVE)
                requireReadyAuthorization(deadline)
                // Admission wins against pre-ready revocation. Any later abort uses this same monitor.
                check(authority.compareAndSet(ReadyAuthority.AUTHORIZED, ReadyAuthority.ADMITTED)) {
                    "The Collage parent seed revoked readiness before admission"
                }
                Log.i("GZCollageParentRoot", marker)
                val readyAt = System.nanoTime()
                readyAtNanos = readyAt
                readyDecision.countDown()
                readyAt
            }
        }

        fun abort() {
            revokeBeforeAdmission()
            synchronized(decision) {
                authority.set(ReadyAuthority.ABORTED)
                armed = null
                try {
                    if (readyMayExist) {
                        Log.i("GZCollageParentRoot", "PARENT_ROOT_ABORT attempt=" + attempt + " pid=" + Process.myPid())
                        readyMayExist = false
                    }
                    check(!ready.exists() || ready.delete()) { "Could not invalidate Collage parent readiness" }
                    check(!stagedReady.exists() || stagedReady.delete()) { "Could not remove staged Collage parent readiness" }
                } finally {
                    release.countDown()
                    gestureDecision.countDown()
                    readyDecision.countDown()
                    verified.countDown()
                }
            }
        }

        fun observe(slot: CollageRootRecoveryStore.Slot, previous: String?, candidate: CollageRootRecoveryStore.Draft) {
            val predecessor = synchronized(decision) {
                val snapshot = armed ?: return
                val expected = requireNotNull(snapshot.draft)
                if (slot != CollageRootRecoveryStore.Slot.PRIMARY ||
                    candidate.session.documentId != expected.session.documentId ||
                    candidate.session.contentRevision != expected.session.contentRevision + 1L) return
                armed = null
                snapshot
            }
            try {
                check(previous == predecessor.version) { "Unexpected Collage parent predecessor version" }
                val expected = requireNotNull(predecessor.draft)
                check(candidate == expectedHeldParentCandidate(expected)) { "Unexpected Collage parent layout or history" }
                // Read raw files only. A recovery read at this point would roll back the observed transaction.
                val bytes = rawHeldParentCandidate(root, priorRoot, requireNotNull(previous))
                val marker = parentRootHeldMarker(attempt, Process.myPid(), predecessor, NamedProjectIdentity.version(bytes))
                synchronized(decision) {
                    check(authority.get() == ReadyAuthority.WAITING_FOR_GESTURE) {
                        "The Collage parent seed aborted before verification"
                    }
                    verified.countDown()
                }
                check(gestureDecision.await(30, TimeUnit.SECONDS)) { "The Collage parent gesture did not authorize readiness" }
                val deadline = synchronized(decision) { requireNotNull(preReadyDeadline) }
                // Only this live observer can publish ready and proceed directly into the bounded hold.
                val readyAt = publishVerifiedReady(marker, deadline)
                val holdUntil = readyAt + TimeUnit.SECONDS.toNanos(120)
                check(release.await((holdUntil - System.nanoTime()).coerceAtLeast(0L), TimeUnit.NANOSECONDS)) {
                    "Timed out holding the verified Collage parent"
                }
                error("Verified Collage parent was released without a process stop")
            } catch (error: Throwable) {
                failure.compareAndSet(null, error)
                try {
                    abort()
                } catch (abortError: Throwable) {
                    if (abortError !== error) error.addSuppressed(abortError)
                }
                throw IllegalStateException("Collage parent verification stopped the publication", error)
            } finally {
                finished.countDown()
            }
        }
    }

    private companion object {
        fun expectedHeldParentCandidate(predecessor: CollageRootRecoveryStore.Draft): CollageRootRecoveryStore.Draft {
            val changed = predecessor.document.copy(layout = predecessor.document.layout.copy(gap = 0f))
            return CollageRootRecoveryStore.Draft(changed, predecessor.session.copy(
                contentRevision = predecessor.session.contentRevision + 1L,
                history = CollageHistory(undo = predecessor.session.history.undo + predecessor.document)))
        }

        fun rawHeldParentCandidate(root: File, priorRoot: File, predecessorVersion: String): ByteArray {
            val pending = JSONObject(File(root.path + ".save-pending").readText())
            val candidate = root.readBytes()
            val previous = File(root.path + ".save-previous").readBytes()
            check(pending.getInt("version") == 1)
            check(pending.getString("previous") == predecessorVersion)
            check(previous.contentEquals(priorRoot.readBytes()))
            check(NamedProjectIdentity.version(previous) == predecessorVersion)
            val candidateVersion = NamedProjectIdentity.version(candidate)
            check(candidateVersion != predecessorVersion && pending.getString("next") == candidateVersion)
            return candidate
        }

        fun parentRootHeldMarker(attempt: String, pid: Int, predecessor: CollageRootRecoveryStore.Snapshot,
            candidateVersion: String): String {
            val draft = requireNotNull(predecessor.draft)
            val version = requireNotNull(predecessor.version)
            val hash = Regex("[0-9a-f]{64}")
            check(hash.matches(version) && hash.matches(candidateVersion))
            return "PARENT_ROOT_HELD attempt=" + attempt + " pid=" + pid + " owner=" + draft.session.documentId +
                " predecessorRevision=" + draft.session.contentRevision +
                " candidateRevision=" + (draft.session.contentRevision + 1L) +
                " predecessorVersion=" + version + " candidateVersion=" + candidateVersion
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

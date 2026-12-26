package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.content.ContentValues
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.provider.MediaStore
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.BitSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CollageReopenUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun duplicateUriSelectionSurvivesMovementAndUndo() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = target.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-tile-selection.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        val source = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        try {
            source.eraseColor(Color.RED)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            val first = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.2f)))
            val second = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = .2f)))
            var observed = CollageDocument(listOf(first, second))
            rule.setContent {
                var current by remember { mutableStateOf(observed) }
                CollageWorkspaceScreen(current, { current = it; observed = it }, {})
            }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Photos", substring = false).performClick()
            val actions = rule.onNodeWithTag("collage-tile-actions")
            actions.performScrollToNode(hasText("Move right"))
            rule.onNodeWithText("Move right").performClick()
            rule.runOnIdle { assertEquals(listOf(second, first), observed.photos) }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(listOf(first, second), observed.photos) }

            actions.performScrollToNode(hasText("Remove photo"))
            rule.onNodeWithText("Remove photo").performClick()
            rule.runOnIdle { assertEquals(listOf(second), observed.photos) }
        } finally {
            source.recycle()
            resolver.delete(uri, null, null)
        }
    }

    @Test fun missingSavedTileClearsPreviousPreviewAndRelinksWithItsEdits() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-relink-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val resolver = target.contentResolver
        val owned = mutableListOf<Uri>()
        val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        var heldRead: HeldCollageConfirmationRead? = null
        var primaryFailure: Throwable? = null
        var canceledDrainStarted = false
        var canceledReaderDrained = false
        var journeyVerified = false
        fun drainCanceledReader(cutoff: Long = SystemClock.uptimeMillis() + HELD_COLLAGE_READ_MS) {
            check(!canceledDrainStarted) { "Canceled confirmation drain was already attempted" }
            canceledDrainStarted = true
            requireNotNull(heldRead).drain(cutoff)
            canceledReaderDrained = true
        }
        try {
            fun png(color: Int): ByteArray {
                bitmap.eraseColor(color)
                return ByteArrayOutputStream().also {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }.toByteArray()
            }
            fun publish(bytes: ByteArray): Uri {
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-collage-relink-${System.nanoTime()}.png")
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    })).also { owned += it }
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                assertEquals(1, resolver.update(uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
                return uri
            }
            fun read(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            fun overwrite(uri: Uri, bytes: ByteArray) =
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            val selectedBytes = png(Color.RED)
            val siblingBytes = png(Color.GREEN)
            val wrongBytes = png(Color.BLUE)
            val changedDuringConfirmation = publish(selectedBytes)
            val adopted = publish(selectedBytes)
            val exactCopy = publish(selectedBytes)
            val canceledCopy = publish(selectedBytes)
            assertNotEquals("Canceled and successful choices must have distinct source URIs", exactCopy, canceledCopy)
            val different = publish(wrongBytes)
            val sibling = publish(siblingBytes)
            val hash = MessageDigest.getInstance("SHA-256").digest(selectedBytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val identity = ProMaskSourceRef(hash, selectedBytes.size.toLong(), ProPixelSize(24, 24))
            val keptEdits = EditDocument(grade = Grade(exposure = -.3f))
            val registeredSiblingBytes = read(sibling)
            assertArrayEquals("Registered sibling preserves its original PNG bytes", siblingBytes, registeredSiblingBytes)
            val siblingBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(registeredSiblingBytes, 0, registeredSiblingBytes.size, siblingBounds)
            assertEquals("Registered sibling width", 24, siblingBounds.outWidth)
            assertEquals("Registered sibling height", 24, siblingBounds.outHeight)
            val siblingIdentity = ProMaskSourceRef(NamedProjectIdentity.version(registeredSiblingBytes),
                registeredSiblingBytes.size.toLong(), ProPixelSize(siblingBounds.outWidth, siblingBounds.outHeight))
            val valid = CollagePhoto(sibling.toString(), EditDocument(mirrored = true),
                sourceIdentity = siblingIdentity)
            val missing = CollagePhoto("content://gz.test.unavailable/missing", keptEdits)
            val original = CollageDocument(listOf(missing, valid))
            assertTrue(CollageStore.save(storage, "Intact A", CollageDocument(listOf(valid, valid.copy(id = "second-A")))))
            assertTrue(CollageStore.save(storage, "Missing B", original))
            val originalRecord = requireNotNull(CollageStore.loadNamed(storage, "Missing B"))
            val originalFiles = File(folder, "gz_collages").listFiles()!!.filter { it.extension == "gzc" }
                .associateWith { it.readBytes() }
            assertEquals(2, originalFiles.size)

            val registeredCopy = read(canceledCopy)
            assertArrayEquals(selectedBytes, registeredCopy)
            val delayed = HeldCollageConfirmationRead(
                target, requireNotNull(File(folder, "held-confirmation").takeIf { it.mkdir() }),
                canceledCopy, registeredCopy
            )
            heldRead = delayed
            var picked = changedDuringConfirmation
            val pickerLaunches = mutableListOf<Uri>()
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                        options: ActivityOptionsCompat?
                    ) {
                        val delivered = picked
                        pickerLaunches += delivered
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(delivered))
                    }
                }
            }
            val epoch = mutableIntStateOf(0)
            var observed = CollageDocument()
            var observedSession: CollageWorkspaceSession? = null
            var recordingRelink = false
            val relinkPublications = mutableListOf<CollageDocument>()
            rule.setContent {
                val host = LocalContext.current
                val context = remember(host) {
                    object : ContextWrapper(host) {
                        override fun getFilesDir(): File = folder
                        override fun getCacheDir(): File = delayed.cacheDirectory() ?: super.getCacheDir()
                        override fun getContentResolver(): ContentResolver =
                            delayed.scopedResolver() ?: super.getContentResolver()
                    }
                }
                CompositionLocalProvider(
                    LocalContext provides context, LocalActivityResultRegistryOwner provides picker
                ) {
                    key(epoch.intValue) {
                        var current by remember { mutableStateOf(CollageDocument()) }
                        var workspaceSession by remember { mutableStateOf(CollageWorkspaceSession()) }
                        CollageWorkspaceScreenContent(
                            current, { next ->
                                current = next
                                observed = next
                                if (recordingRelink) relinkPublications += next
                            }, {}, {}, workspaceSession,
                            { workspaceSession = it; observedSession = it }
                        )
                    }
                }
            }
            fun waitText(message: String) {
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithText(message, substring = true).fetchSemanticsNodes().isNotEmpty()
                }
            }
            fun tap(label: String) {
                val node = rule.onNodeWithText(label, substring = false)
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performClick()
            }
            fun openNamed(name: String) {
                tap("Options")
                tap("Open project…")
                waitText(name)
                tap(name)
                tap("Open")
            }
            fun visiblePreview() {
                rule.waitUntil(15_000) {
                    rule.onNodeWithContentDescription("Photo collage preview").isDisplayed()
                }
            }
            fun relink() {
                rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Relink source"))
                rule.onNodeWithText("Relink source", substring = false).assertIsEnabled().performClick()
            }
            fun confirmSource() {
                rule.onNode(hasText("Use this source", substring = false) and hasAnyAncestor(isDialog())).performClick()
            }

            openNamed("Intact A")
            visiblePreview()
            rule.onNodeWithText("Photos", substring = false).performClick()
            openNamed("Missing B")
            waitText("Photo 1 is inaccessible.")
            rule.onNodeWithContentDescription("Photo collage preview").assertDoesNotExist()
            relink()
            waitText("We could not compare the previous source bytes.")
            rule.onNodeWithText("Confirm tile source", substring = false).assertIsDisplayed()
            rule.runOnIdle {
                assertEquals("Relink must remain provisional until confirmation", original, observed)
            }
            overwrite(changedDuringConfirmation, wrongBytes)
            assertArrayEquals(wrongBytes, read(changedDuringConfirmation))
            confirmSource()
            waitText("The file changed while confirming.")
            rule.onNodeWithText("Confirm tile source", substring = false).assertDoesNotExist()
            rule.onNodeWithContentDescription("Photo collage preview").assertDoesNotExist()
            rule.runOnIdle {
                assertEquals(original, observed)
                picked = adopted
            }
            relink()
            waitText("We could not compare the previous source bytes.")
            rule.runOnIdle { assertEquals(original, observed) }
            confirmSource()
            val working = original.copy(photos = listOf(missing.copy(uri = adopted.toString(), sourceIdentity = identity), valid))
            rule.waitUntil(15_000) { observed == working }
            visiblePreview()
            assertArrayEquals(selectedBytes, read(adopted))

            tap("Options")
            tap("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Working relink")
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).assertIsEnabled().performClick()
            waitText("Collage project saved")
            assertEquals(working, CollageStore.loadNamed(storage, "Working relink")?.content)
            assertEquals(1, resolver.delete(adopted, null, null))
            owned.remove(adopted)
            rule.runOnIdle {
                observed = CollageDocument()
                observedSession = null
                epoch.intValue++
            }
            openNamed("Working relink")
            waitText("Photo 1 is inaccessible.")
            rule.onNodeWithContentDescription("Photo collage preview").assertDoesNotExist()
            rule.runOnIdle {
                assertEquals(working, observed)
                picked = different
            }
            relink()
            waitText("This file differs from the tile's source.")
            rule.onNodeWithText("Confirm tile source", substring = false).assertDoesNotExist()
            rule.runOnIdle {
                assertEquals(working, observed)
                picked = canceledCopy
            }
            val named = requireNotNull(CollageStore.loadNamed(storage, "Working relink"))
            assertEquals(working, named.content)
            fun namedFiles(): Map<File, ByteArray> =
                requireNotNull(File(folder, "gz_collages").listFiles())
                    .filter { it.isFile && it.extension in setOf("gzc", "id") }
                    .associateWith(File::readBytes)
            val savedBytes = namedFiles()
            assertEquals(3, savedBytes.keys.count { it.extension == "gzc" })
            val activity = rule.activity
            val appRoot = requireNotNull(rule.onNodeWithTag("collage-tile-actions").fetchSemanticsNode().root as? ViewRootForTest)
            val (app, beforePicker, requestSession) = rule.runOnIdle {
                recordingRelink = true
                Triple(CollageRelinkApp(activity, activity.window.decorView, appRoot,
                    requireNotNull(appRoot.view.windowToken), epoch.intValue),
                    pickerLaunches.toList(), requireNotNull(observedSession))
            }
            val canceledPick = beforePicker + canceledCopy
            val readyText = "The file matches the tile's source bytes exactly. The selected tile keeps its edits."
            val checkingText = "Checking the selected source…"
            val title = hasText("Confirm tile source", substring = false)

            fun requestRefusal(expected: List<Uri>): String? {
                val session = observedSession
                return when {
                    epoch.intValue != app.generation ->
                        "Collage generation expected=" + app.generation + " observed=" + epoch.intValue
                    pickerLaunches.size != expected.size ->
                        "Picker launch count expected=" + expected.size + " observed=" + pickerLaunches.size
                    pickerLaunches != expected || picked != expected.last() -> "Selected picker request differs"
                    observed != working -> "Collage document differs before confirmation"
                    relinkPublications.isNotEmpty() ->
                        "Publication count before confirmation expected=0 observed=" + relinkPublications.size
                    session == null -> "The selected Collage session is missing"
                    session.documentId != requestSession.documentId -> "Selected Collage owner differs"
                    session.selectedPhoto != requestSession.selectedPhoto ->
                        "Selected tile index expected=" + requestSession.selectedPhoto + " observed=" + session.selectedPhoto
                    session.contentRevision != requestSession.contentRevision ->
                        "Collage revision expected=" + requestSession.contentRevision + " observed=" + session.contentRevision
                    session.tileRevisions != requestSession.tileRevisions -> "Selected tile revisions differ"
                    session.history != requestSession.history -> "Collage history differs before confirmation"
                    session.savedProject != named.project || session.savedDocument != working ->
                        "Collage named baseline differs before confirmation"
                    else -> null
                }
            }
            fun inspect(
                expected: List<Uri>, state: String, action: String,
                pinned: CollageRelinkDialog? = null, retired: CollageRelinkDialog? = null,
                onRequestRefusal: (String) -> Unit = {}, heldReadRefusal: (() -> String?)? = null
            ): CollageRelinkRead {
                val dialogs = rule.onAllNodes(isDialog()).fetchSemanticsNodes(atLeastOneRootRequired = false)
                return rule.runOnUiThread {
                    requestRefusal(expected)?.let {
                        onRequestRefusal(it)
                        return@runOnUiThread CollageRelinkRead(refusal = it)
                    }
                    val read = inspectCollageRelinkDialog(app, dialogs, state, action, readyText, checkingText, pinned, retired)
                    if (read.refusal != null || heldReadRefusal == null) read else read.copy(refusal = heldReadRefusal())
                }
            }
            fun awaitReady(
                budget: CollageRelinkObservation, expected: List<Uri>, retired: CollageRelinkDialog? = null
            ): CollageRelinkDialog {
                var identified: CollageRelinkDialog? = null
                awaitRelinkObservation(budget) {
                    val read = inspect(expected, readyText, "Use this source", retired = retired)
                    identified = read.touch?.dialog
                    read.refusal
                }
                return requireNotNull(identified)
            }
            fun clickObserved(
                budget: CollageRelinkObservation, expected: List<Uri>, state: String,
                action: String, pinned: CollageRelinkDialog, heldStage: CollageStageCustody? = null
            ) {
                budget.remaining("before collecting confirmation dialog roots")
                rule.onNode(isDialog()).tryPerformAccessibilityChecks()
                val dialogs = rule.onAllNodes(isDialog()).fetchSemanticsNodes(atLeastOneRootRequired = false)
                rule.runOnUiThread {
                    fun admit(step: String, first: CollageRelinkTouch? = null): CollageRelinkTouch {
                        var admitted: CollageRelinkTouch? = null
                        val accepted = budget.sample {
                            val read = requestRefusal(expected)?.let { CollageRelinkRead(refusal = it) }
                                ?: inspectCollageRelinkDialog(app, dialogs, state, action, readyText, checkingText,
                                    first?.dialog ?: pinned, null)
                            val touch = read.touch
                            admitted = touch
                            read.refusal ?: when {
                                touch == null -> "The live $action touch target is missing"
                                first != null && first != touch ->
                                    "$action touch geometry changed: expected bounds=${first.bounds}" +
                                        " origin=(${first.screenX}, ${first.screenY}) observed bounds=${touch.bounds}" +
                                        " origin=(${touch.screenX}, ${touch.screenY})"
                                else -> null
                            }
                        }
                        if (!accepted) throw budget.failure("$action touch refused before $step")
                        return requireNotNull(admitted)
                    }

                    // Compose 1.11 sends a touch directly to the dialog's ViewRootForTest view.
                    // Keep its one center DOWN, stationary MOVE and UP on that view.
                    val initial = admit("DOWN")
                    val view = initial.view
                    val downTime = rule.mainClock.currentTime
                    var detached = false
                    val attachment = object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(view: View) = Unit
                        override fun onViewDetachedFromWindow(view: View) {
                            if (view === initial.view) detached = true
                        }
                    }
                    var downMayHaveReached = false
                    var primary: Throwable? = null
                    fun send(touch: CollageRelinkTouch, type: Int, step: String, eventTime: Long): Boolean =
                        dispatchCollageRelinkTouch(touch, type, downTime, eventTime,
                            onCompletedUp = { downMayHaveReached = false },
                            delivery = { dispatch ->
                                if (heldStage == null) {
                                    dispatch()
                                } else {
                                    delayed.deliverWhileBlocked(heldStage, { reason, cause ->
                                        budget.reject("Held $action refused before $step delivery", reason, cause)
                                    }, dispatch)
                                }
                            }) {
                            budget.remaining("Before $step delivery")
                            if (detached) throw budget.failure("The owned $action dialog root detached before $step")
                            if (type == MotionEvent.ACTION_DOWN) downMayHaveReached = true
                        }

                    try {
                        view.addOnAttachStateChangeListener(attachment)
                        if (!send(initial, MotionEvent.ACTION_DOWN, "DOWN", downTime)) {
                            throw budget.failure("The live $action dialog root did not handle DOWN")
                        }
                        val moveDelayMs = 16L
                        rule.mainClock.advanceTimeBy(moveDelayMs, ignoreFrameDuration = true)
                        val endTime = downTime + moveDelayMs
                        // The Compose view can discard a stationary MOVE without handling it.
                        send(admit("MOVE", initial), MotionEvent.ACTION_MOVE, "MOVE", endTime)
                        if (!send(admit("UP", initial), MotionEvent.ACTION_UP, "UP", endTime)) {
                            throw budget.failure("The live $action dialog root did not handle UP")
                        }
                        rule.mainClock.scheduler.runCurrent()
                    } catch (problem: Throwable) {
                        primary = problem
                        if (downMayHaveReached && !detached && view.isAttachedToWindow) {
                            finishCollageRelinkTouch(problem) {
                                // A failed live admission can leave the old window attached.
                                // Cancel only that stream, even when the window has lost focus.
                                check(initial.ownsAttachedRoot()) {
                                    "The original attached Collage touch root changed before cancellation"
                                }
                                dispatchCollageRelinkTouch(initial, MotionEvent.ACTION_CANCEL, downTime,
                                    rule.mainClock.currentTime)
                            }
                        }
                        throw problem
                    } finally {
                        finishCollageRelinkTouch(primary) { view.removeOnAttachStateChangeListener(attachment) }
                    }
                }
            }

            relink()
            val canceledReady = awaitReady(CollageRelinkObservation("Canceled relink ready"), canceledPick)
            val sameDialog = isDialog() and SemanticsMatcher("original Confirm tile source dialog") {
                it.id == canceledReady.dialogId && it.root === canceledReady.root
            }
            val beforeCancel = rule.runOnIdle {
                assertEquals(working, observed)
                assertEquals(canceledPick, pickerLaunches)
                assertTrue("No Collage publication before held confirmation", relinkPublications.isEmpty())
                requireNotNull(observedSession).also { session ->
                    assertEquals(named.project, session.savedProject)
                    assertEquals(working, session.savedDocument)
                    assertEquals(0, session.selectedPhoto)
                }
            }
            val cancelCutoff = SystemClock.uptimeMillis() + HELD_COLLAGE_READ_MS
            delayed.arm(cancelCutoff)
            clickObserved(CollageRelinkObservation("Held relink Confirm", cancelCutoff),
                canceledPick, readyText, "Use this source", canceledReady)
            val checkingBudget = CollageRelinkObservation("Focused Checking dialog and selected blocked read after Confirm", cancelCutoff)
            var admittedChecking: Pair<CollageRelinkDialog, CollageStageCustody>? = null
            // The Compose wait advances the same mounted editor after the real Confirm touch.
            awaitRelinkObservation(checkingBudget) {
                var blockedStage: CollageStageCustody? = null
                val read = inspect(canceledPick, checkingText, "Cancel", pinned = canceledReady,
                    onRequestRefusal = { checkingBudget.reject("Held confirmation request refused", it) },
                    heldReadRefusal = {
                        val snapshot = delayed.observeBlockedStage(cancelCutoff)
                        blockedStage = snapshot.custody
                        val refusal = snapshot.refusal
                        if (snapshot.cause != null) {
                            checkingBudget.reject("Held confirmation reader failed", requireNotNull(refusal), snapshot.cause)
                        }
                        refusal?.let { "Checking is visible; $it" }
                    })
                if (read.refusal == null) {
                    admittedChecking = requireNotNull(read.touch).dialog to requireNotNull(blockedStage)
                }
                read.refusal
            }
            val (checkingDialog, staged) = requireNotNull(admittedChecking)
            FileInputStream(staged.file).use { stageInput ->
                clickObserved(CollageRelinkObservation("Held relink checking dialog Cancel", cancelCutoff),
                    canceledPick, checkingText, "Cancel", checkingDialog,
                    heldStage = staged)
                rule.onNode(sameDialog).assertDoesNotExist()
                rule.onNode(title).assertDoesNotExist()
                rule.onNodeWithText(checkingText, substring = false).assertDoesNotExist()
                rule.runOnIdle {
                    assertEquals(working, observed)
                    assertEquals(beforeCancel, observedSession)
                    assertEquals(canceledPick, pickerLaunches)
                    assertTrue("Cancel cannot publish a Collage document", relinkPublications.isEmpty())
                    requestRefusal(canceledPick)?.let { error("Held confirmation cannot release: $it") }
                    delayed.releaseAfterCancel(cancelCutoff, staged, stageInput)
                }
                delayed.verifyRetirement(cancelCutoff, staged.file, stageInput)
            }
            drainCanceledReader(cancelCutoff)
            delayed.assertRetired()
            rule.runOnIdle {
                assertEquals("Canceled confirmation kept the selected tile and sibling", working, observed)
                assertEquals("Canceled confirmation kept owner, revisions and exact history", beforeCancel, observedSession)
                assertEquals(canceledPick, pickerLaunches)
                assertTrue("Canceled delivery cannot publish even transiently", relinkPublications.isEmpty())
                picked = exactCopy
            }
            val afterCancel = namedFiles()
            assertEquals(savedBytes.keys, afterCancel.keys)
            savedBytes.forEach { (file, bytes) -> assertArrayEquals(bytes, afterCancel.getValue(file)) }
            assertEquals(named, CollageStore.loadNamed(storage, "Working relink"))
            assertArrayEquals(selectedBytes, read(canceledCopy))
            assertArrayEquals(selectedBytes, read(exactCopy))
            assertArrayEquals(siblingBytes, read(sibling))

            val positivePick = canceledPick + exactCopy
            relink()
            val positiveReadyBudget = CollageRelinkObservation("Fresh positive relink ready")
            val positiveReady = awaitReady(positiveReadyBudget, positivePick, retired = canceledReady)
            clickObserved(positiveReadyBudget, positivePick, readyText, "Use this source", positiveReady)
            val restored = working.copy(photos = listOf(working.photos.first().copy(uri = exactCopy.toString()), valid))
            val expectedHistory = beforeCancel.history.checkpoint(working, restored)
            val selectedId = working.photos.first().id
            val revision = beforeCancel.contentRevision + 1L
            val expectedTileRevisions = beforeCancel.tileRevisions +
                (selectedId to ((beforeCancel.tileRevisions[selectedId] ?: 0L) + 1L))
            val successCutoff = SystemClock.uptimeMillis() + 15_000L
            awaitRelinkObservation(CollageRelinkObservation("Fresh positive publication and checkpoint", successCutoff)) {
                val live = rule.runOnIdle {
                    assertTrue("Canceled URI must never appear in a published Collage document",
                        relinkPublications.none { update -> update.photos.any { it.uri == canceledCopy.toString() } })
                    relinkPublications.toList()
                }
                val received = CollageRootRecoveryStore.read(storage, beforeCancel.recoverySlot)
                val draft = received.draft
                val session = draft?.session
                when {
                    live.isEmpty() -> "positive document publication count expected=1 observed=0"
                    live != listOf(restored) -> "positive document publication differs; count=${live.size}"
                    draft == null || received.version == null -> "durable positive checkpoint missing"
                    session == null || session.documentId != beforeCancel.documentId -> "durable Collage owner differs"
                    session.contentRevision != revision ->
                        "durable positive revision expected=$revision observed=${session.contentRevision}"
                    draft.document != restored -> "durable tile URI, edits, identity or sibling differs"
                    session.selectedPhoto != beforeCancel.selectedPhoto -> "durable selected photo differs"
                    session.history != expectedHistory -> "durable Undo/Redo history differs"
                    session.entryDocument != working -> "durable entry recipe differs"
                    session.entryHistory != beforeCancel.entryHistory -> "durable entry Undo/Redo history differs"
                    session.tileRevisions != expectedTileRevisions -> "durable tile revisions differ"
                    session.savedProject != named.project || session.savedDocument != working ->
                        "durable checkpoint changed the named baseline"
                    session.savedHistory != beforeCancel.savedHistory -> "durable saved Undo/Redo history differs"
                    session.savedOriginalDocument != beforeCancel.savedOriginalDocument ->
                        "durable original named baseline differs"
                    else -> null
                }
            }
            visiblePreview()
            rule.runOnIdle {
                assertEquals(restored, observed)
                assertEquals(listOf(restored), relinkPublications)
                assertEquals(canceledPick + exactCopy, pickerLaunches)
            }
            delayed.assertRetired()
            val afterSuccess = namedFiles()
            assertEquals(savedBytes.keys, afterSuccess.keys)
            savedBytes.forEach { (file, bytes) -> assertArrayEquals(bytes, afterSuccess.getValue(file)) }
            assertArrayEquals(selectedBytes, read(canceledCopy))

            assertEquals(originalRecord, CollageStore.loadNamed(storage, "Missing B"))
            assertEquals(working, CollageStore.loadNamed(storage, "Working relink")?.content)
            originalFiles.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
            assertArrayEquals(wrongBytes, read(changedDuringConfirmation))
            assertArrayEquals(wrongBytes, read(different))
            assertArrayEquals(selectedBytes, read(exactCopy))
            assertArrayEquals(siblingBytes, read(sibling))
            journeyVerified = true
        } catch (problem: Throwable) {
            primaryFailure = problem
            throw problem
        } finally {
            var cleanupFailure: Throwable? = null
            fun cleanup(action: () -> Unit) {
                try {
                    action()
                } catch (problem: Throwable) {
                    val earlier = primaryFailure ?: cleanupFailure
                    if (earlier == null) cleanupFailure = problem else if (earlier !== problem) {
                        earlier.addSuppressed(problem)
                    }
                }
            }
            if (!canceledDrainStarted && heldRead != null) cleanup { drainCanceledReader() }
            cleanup { bitmap.recycle() }
            // The successful exactCopy request uses the ordinary resolver. A failed test alone
            // does not show that its reader, or an earlier pending preparation, has finished.
            if (journeyVerified && canceledReaderDrained) {
                owned.forEach { uri -> cleanup { resolver.delete(uri, null, null) } }
                cleanup { check(folder.deleteRecursively()) { "Could not retire C04 fixture files" } }
            }
            cleanupFailure?.let { throw it }
        }
    }

    private data class CollageRelinkApp(
        val activity: ComponentActivity, val decor: View, val root: ViewRootForTest,
        val token: IBinder, val generation: Int
    )

    private data class CollageRelinkDialog(
        val root: ViewRootForTest, val token: IBinder, val dialogId: Int, val action: String, val actionId: Int
    )

    private data class CollageRelinkTouch(
        val dialog: CollageRelinkDialog, val view: View, val window: Window, val decor: View,
        val bounds: Rect, val center: Offset, val screenX: Int, val screenY: Int
    ) {
        fun ownsAttachedRoot(): Boolean =
            dialog.root.view === view && view.isAttachedToWindow && view.windowToken === dialog.token &&
                view.rootView === decor && window.decorView === decor &&
                (view.parent as? DialogWindowProvider)?.window === window
    }

    private data class CollageRelinkRead(val touch: CollageRelinkTouch? = null, val refusal: String? = null)

    private fun dispatchCollageRelinkTouch(
        touch: CollageRelinkTouch, action: Int, downTime: Long, eventTime: Long,
        onCompletedUp: () -> Unit = {}, delivery: (() -> Boolean) -> Boolean = { it() },
        beforeDispatch: () -> Unit = {}
    ): Boolean {
        val pointer = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = touch.screenX + touch.center.x
            y = touch.screenY + touch.center.y
        }
        val event = MotionEvent.obtain(downTime, eventTime, action, 1,
            arrayOf(pointer), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        var primary: Throwable? = null
        try {
            event.offsetLocation(-touch.screenX.toFloat(), -touch.screenY.toFloat())
            val handled = delivery {
                beforeDispatch()
                touch.view.dispatchTouchEvent(event)
            }
            if (handled && action == MotionEvent.ACTION_UP) onCompletedUp()
            return handled
        } catch (problem: Throwable) {
            primary = problem
            throw problem
        } finally {
            finishCollageRelinkTouch(primary) { event.recycle() }
        }
    }

    private fun finishCollageRelinkTouch(primary: Throwable?, finish: () -> Unit) {
        try {
            finish()
        } catch (problem: Throwable) {
            if (primary == null) throw problem
            if (primary !== problem) primary.addSuppressed(problem)
        }
    }

    private class CollageRelinkObservationFailure(message: String, cause: Throwable?) : AssertionError(message, cause)

    private class CollageRelinkObservation(
        val phase: String, private val cutoff: Long = SystemClock.uptimeMillis() + 15_000L,
        private val clock: () -> Long = SystemClock::uptimeMillis
    ) {
        private var first: String? = null
        private var latest: String? = null
        private var sampled = false

        fun remaining(stage: String): Long = (cutoff - clock()).also { remaining ->
            if (remaining <= 0L) throw failure("$stage expired with remainingMs=$remaining")
        }

        fun sample(observe: () -> String?): Boolean {
            remaining("Before observation")
            val refusal = observe()
            record(refusal)
            remaining("After observation")
            return refusal == null
        }

        fun reject(reason: String, refusal: String, cause: Throwable? = null): Nothing {
            record(refusal)
            throw failure(reason, cause)
        }

        private fun record(refusal: String?) {
            sampled = true
            if (refusal != null) {
                if (first == null) first = refusal
                latest = refusal
            }
        }

        fun failure(reason: String, cause: Throwable? = null): CollageRelinkObservationFailure {
            val absent = if (sampled) "none" else "no sample"
            return CollageRelinkObservationFailure(
                "$phase: $reason. First refusal=" + (first ?: absent) +
                    ". Latest refusal=" + (latest ?: absent), cause
            )
        }
    }

    private fun awaitRelinkObservation(budget: CollageRelinkObservation, observe: () -> String?) {
        try {
            rule.waitUntil(budget.phase, budget.remaining("Before wait")) { budget.sample(observe) }
        } catch (timeout: ComposeTimeoutException) {
            throw budget.failure("The observation did not settle", timeout)
        }
    }

    private fun inspectCollageRelinkDialog(
        app: CollageRelinkApp, registered: List<SemanticsNode>, state: String, action: String,
        readyText: String, checkingText: String, pinned: CollageRelinkDialog?, retired: CollageRelinkDialog?
    ): CollageRelinkRead {
        val appView = app.root.view
        if (app.activity.isFinishing || app.activity.isDestroyed || app.activity.window.decorView !== app.decor) {
            return CollageRelinkRead(refusal = "The captured Collage Activity or decor is no longer current")
        }
        if (!appView.isAttachedToWindow || appView.rootView !== app.decor || appView.windowToken !== app.token ||
            appView.findViewTreeLifecycleOwner() !== app.activity) {
            return CollageRelinkRead(refusal = "The Collage app root is detached or belongs to a different Activity window")
        }
        val registeredDialog = registered.singleOrNull()
            ?: return CollageRelinkRead(refusal = "Mounted dialog count expected=1 observed=" + registered.size)
        val root = registeredDialog.root as? ViewRootForTest
            ?: return CollageRelinkRead(refusal = "The registered dialog has no Android Compose root")
        val view = root.view
        val provider = view.parent as? DialogWindowProvider
            ?: return CollageRelinkRead(refusal = "The registered dialog has no attached dialog window provider")
        val window = provider.window
        val decor = window.decorView
        val token = view.windowToken ?: return CollageRelinkRead(refusal = "The dialog has no window token")
        if (!view.isAttachedToWindow || !view.isShown || view.rootView !== decor || decor === app.decor ||
            view.findViewTreeLifecycleOwner() !== app.activity) {
            return CollageRelinkRead(refusal = "The dialog is detached or outside the captured Collage Activity")
        }
        if (!view.hasWindowFocus()) {
            return CollageRelinkRead(refusal = "The Collage dialog focused expected=true observed=false")
        }
        if (window.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0) {
            return CollageRelinkRead(refusal = "The focused Collage dialog touchable expected=true observed=false")
        }
        if (retired != null && (root === retired.root || token === retired.token)) {
            return CollageRelinkRead(refusal = "Fresh request still points to the canceled dialog window")
        }
        if (pinned != null && (root !== pinned.root || token !== pinned.token)) {
            return CollageRelinkRead(refusal = "The captured confirmation dialog window changed")
        }
        val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
        val dialogs = nodes.filter(isDialog()::matches)
        val dialog = dialogs.singleOrNull()
            ?: return CollageRelinkRead(refusal = "Live dialog count expected=1 observed=" + dialogs.size)
        if (dialog.id != registeredDialog.id || pinned?.let { it.dialogId != dialog.id } == true) {
            return CollageRelinkRead(refusal = "The live dialog node differs from the captured confirmation")
        }
        val owned = nodes.filter { node -> generateSequence(node.parent) { it.parent }.any { it.id == dialog.id } }
        val title = owned.filter(hasText("Confirm tile source", substring = false)::matches)
        if (title.size != 1) return CollageRelinkRead(refusal = "Confirm tile source title count expected=1 observed=" + title.size)
        if (!title.single().isPlacedAndVisible()) return CollageRelinkRead(refusal = "The confirmation title is not displayed")

        val ready = owned.filter(hasText(readyText, substring = false)::matches)
        val checking = owned.filter(hasText(checkingText, substring = false)::matches)
        val awaitingReady = state == readyText
        val expectedState = if (awaitingReady) ready else checking
        val alternateState = if (awaitingReady) checking else ready
        if (expectedState.size != 1 || alternateState.isNotEmpty()) {
            val phase = if (awaitingReady) "ready" else "checking"
            return CollageRelinkRead(refusal = "Dialog state expected=$phase observedReady=" + ready.size +
                " observedChecking=" + checking.size)
        }
        if (!expectedState.single().isPlacedAndVisible()) {
            return CollageRelinkRead(refusal = "The expected confirmation state is not displayed")
        }

        val actions = owned.filter(hasText(action, substring = false)::matches)
        val target = actions.singleOrNull()
            ?: return CollageRelinkRead(refusal = "$action target count expected=1 observed=" + actions.size)
        if (pinned?.action == action && pinned.actionId != target.id) {
            return CollageRelinkRead(refusal = "The captured $action target changed")
        }
        val config = target.config
        if (SemanticsActions.OnClick !in config || config[SemanticsActions.OnClick].action == null) {
            return CollageRelinkRead(refusal = "$action click action is absent")
        }
        if (!isEnabled().matches(target)) {
            return CollageRelinkRead(refusal = "$action enabled expected=true observed=false")
        }
        if (!target.isPlacedAndVisible()) return CollageRelinkRead(refusal = "$action target is not displayed")
        val bounds = target.boundsInRoot
        if (bounds.isEmpty || !bounds.width.isFinite() || !bounds.height.isFinite()) {
            return CollageRelinkRead(refusal = "$action touch bounds expected=finite nonempty observed=$bounds")
        }
        // InjectionScope.center uses the rounded size of the clipped bounds.
        val center = Offset(bounds.left + bounds.width.roundToInt() / 2f, bounds.top + bounds.height.roundToInt() / 2f)
        if (!bounds.contains(center)) {
            return CollageRelinkRead(refusal = "$action touch center expected=inside $bounds observed=$center")
        }
        val origin = IntArray(2)
        view.getLocationOnScreen(origin)
        val liveDialog = CollageRelinkDialog(root, token, dialog.id, action, target.id)
        return CollageRelinkRead(touch = CollageRelinkTouch(
            liveDialog, view, window, decor, bounds, center, origin[0], origin[1]))
    }

    private fun SemanticsNode.isPlacedAndVisible(): Boolean =
        layoutInfo.isAttached && layoutInfo.isPlaced && !boundsInWindow.isEmpty

    @Test fun staleCollageSaveAndReplaceKeepWorkingEditsForNewName() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-stale-save-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val resolver = target.contentResolver
        val mounted = mutableStateOf(true)
        var hasContent = false
        var ownedSource: Uri? = null
        val updateName = "Update conflict"
        val replaceName = "Replace conflict"
        val newName = "Independent collage"
        try {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-collage-stale-${System.nanoTime()}.png")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                })).also { ownedSource = it }
            val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
            val originalBytes = try {
                bitmap.eraseColor(Color.RED)
                ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    .toByteArray()
            } finally {
                bitmap.recycle()
            }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(originalBytes) }
            assertEquals(1, resolver.update(uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))

            fun save(intent: ProjectSaveIntent, content: CollageDocument): NamedProjectRef {
                val result = CollageStore.saveNamed(storage, intent, content)
                assertTrue("Fixture save: $result", result is ProjectSaveResult.Saved)
                return (result as ProjectSaveResult.Saved).project
            }
            fun assertOriginalBytes() {
                requireNotNull(resolver.openInputStream(uri)).use { assertArrayEquals(originalBytes, it.readBytes()) }
            }

            val first = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.2f)))
            val second = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = .2f)))
            val published = CollageDocument(listOf(first, second), CollageLayout(template = CollageTemplate.STACKED))
            val working = published.copy(photos = listOf(second, first))
            val updateTarget = save(ProjectSaveIntent.Create(updateName), published)
            val replaceTarget = save(ProjectSaveIntent.Create(replaceName), published)

            var observed = CollageDocument()
            rule.setContent {
                if (mounted.value) {
                    val host = LocalContext.current
                    val hostStorage = remember(host) {
                        object : ContextWrapper(host) { override fun getFilesDir(): File = folder }
                    }
                    var current by remember { mutableStateOf(CollageDocument()) }
                    CompositionLocalProvider(LocalContext provides hostStorage) {
                        CollageWorkspaceScreen(current, { current = it; observed = it }, {})
                    }
                }
            }
            hasContent = true

            val inDialog = hasAnyAncestor(isDialog())
            fun dialogText(label: String) = hasText(label, substring = false) and inDialog
            fun waitDialog(label: String) {
                rule.waitUntil(15_000) { rule.onAllNodes(dialogText(label)).fetchSemanticsNodes().isNotEmpty() }
            }
            fun action(label: String) {
                val node = rule.onNodeWithText(label, substring = false)
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performClick()
            }
            fun option(label: String) {
                rule.onNodeWithTag("workspace-options").assertIsEnabled().performClick()
                action(label)
            }
            fun dialogAction(label: String) {
                rule.onNode(dialogText(label) and hasClickAction()).assertIsDisplayed().assertIsEnabled().performClick()
            }
            fun assertStaleSave() {
                waitDialog("Collage not saved")
                rule.onNode(dialogText("Retry")).assertDoesNotExist()
                rule.onNode(dialogText("Save as") and hasClickAction()).assertIsEnabled()
                rule.runOnIdle { assertEquals(working, observed) }
                assertOriginalBytes()
            }

            option("Open project…")
            waitDialog(updateName)
            dialogAction(updateName)
            dialogAction("Open")
            rule.waitUntil(15_000) { rule.onNodeWithContentDescription("Photo collage preview").isDisplayed() }
            rule.runOnIdle { assertEquals(published, observed) }
            action("Photos")
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Move right"))
            action("Move right")
            rule.runOnIdle { assertEquals(working, observed) }

            option("Save project")
            waitDialog("Save collage changes?")
            val updated = published.copy(layout = published.layout.copy(gap = .03f))
            val newerUpdate = save(ProjectSaveIntent.Update(updateTarget), updated)
            assertEquals(updateTarget.id, newerUpdate.id)
            assertNotEquals(updateTarget.version, newerUpdate.version)
            dialogAction("Save")
            assertStaleSave()
            dialogAction("Cancel")
            rule.onNode(dialogText("Collage not saved")).assertDoesNotExist()
            rule.runOnIdle { assertEquals(working, observed) }
            assertEquals(NamedProject(newerUpdate, updated), CollageStore.loadNamed(storage, updateName))

            option("Save project as…")
            waitDialog("Save collage as")
            val name = rule.onNode(hasSetTextAction() and inDialog)
            name.performTextReplacement(replaceName)
            dialogAction("Save")
            waitDialog("Replace saved collage?")
            assertTrue(CollageStore.deleteNamed(storage, replaceTarget))
            val replacement = published.copy(layout = published.layout.copy(gap = .05f))
            val newerReplace = save(ProjectSaveIntent.Create(replaceName), replacement)
            assertNotEquals(replaceTarget.id, newerReplace.id)
            val priorPayloads = requireNotNull(File(folder, "gz_collages").listFiles())
                .filter { it.extension == "gzc" }.associateWith { it.readBytes() }
            assertEquals(2, priorPayloads.size)
            dialogAction("Replace")
            assertStaleSave()
            assertEquals(NamedProject(newerReplace, replacement), CollageStore.loadNamed(storage, replaceName))

            dialogAction("Save as")
            waitDialog("Save collage as")
            rule.onNode(dialogText("Save")).assertIsNotEnabled()
            name.performTextReplacement(replaceName)
            dialogAction("Save")
            rule.onNode(dialogText("Enter a new name for this collage.")).assertIsDisplayed()
            rule.onNode(dialogText("Replace saved collage?")).assertDoesNotExist()
            name.performTextReplacement(updateName)
            dialogAction("Save")
            waitDialog("That name is already in use. Choose a new name.")
            rule.onNode(dialogText("Replace saved collage?")).assertDoesNotExist()
            name.performTextReplacement(newName)
            dialogAction("Save")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Collage project saved", substring = false).fetchSemanticsNodes().isNotEmpty()
            }

            val copied = requireNotNull(CollageStore.loadNamed(storage, newName))
            assertEquals(newName, copied.project.name)
            assertNotEquals(newerUpdate.id, copied.project.id)
            assertNotEquals(newerReplace.id, copied.project.id)
            assertEquals(working, copied.content)
            assertEquals(NamedProject(newerUpdate, updated), CollageStore.loadNamed(storage, updateName))
            assertEquals(NamedProject(newerReplace, replacement), CollageStore.loadNamed(storage, replaceName))
            priorPayloads.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
            rule.runOnIdle { assertEquals(working, observed) }
            assertOriginalBytes()
        } finally {
            if (hasContent) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ownedSource?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun fullCollageLibraryReturnsToTheCurrentEditsWithoutRetry() {
        val activity = rule.activity
        val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        val originalBytes = try {
            bitmap.eraseColor(Color.RED)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
        } finally {
            bitmap.recycle()
        }
        RegularDngWorkspace(activity).use { fixture ->
            val storage = fixture.storage
            val uri = fixture.png("collage-save-full", originalBytes)
            assertEquals(1, activity.contentResolver.update(uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes), originalBytes.size.toLong(),
                ProPixelSize(12, 12))
            val first = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.25f)),
                sourceIdentity = identity)
            val second = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = .25f)),
                sourceIdentity = identity)
            val original = CollageDocument(listOf(first, second), CollageLayout(template = CollageTemplate.STACKED))
            val working = original.copy(photos = listOf(second, first))
            val savedNames = (1..12).map { "Saved collage $it" }
            val savedBefore = savedNames.associateWith { name ->
                val result = CollageStore.saveNamed(storage, ProjectSaveIntent.Create(name), original)
                assertTrue("Fixture save: $result", result is ProjectSaveResult.Saved)
                requireNotNull(CollageStore.loadNamed(storage, name))
            }

            val mounted = mutableStateOf(true)
            var observed = original
            val inDialog = hasAnyAncestor(isDialog())
            fun dialogText(label: String) = hasText(label, substring = false) and inDialog
            fun action(label: String) {
                val node = rule.onNode(hasText(label, substring = false) and hasClickAction())
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }
            fun assertProtected() {
                rule.runOnIdle { assertEquals(working, observed) }
                assertEquals(savedNames.toSet(), CollageStore.names(storage).toSet())
                savedBefore.forEach { (name, saved) -> assertEquals(saved, CollageStore.loadNamed(storage, name)) }
                assertArrayEquals(originalBytes, fixture.read(uri))
            }

            try {
                rule.setContent {
                    if (mounted.value) {
                        val host = LocalContext.current
                        val hostStorage = remember(host) {
                            object : ContextWrapper(host) { override fun getFilesDir(): File = storage.filesDir }
                        }
                        var current by remember { mutableStateOf(original) }
                        CompositionLocalProvider(LocalContext provides hostStorage) {
                            CollageWorkspaceScreen(current, { current = it; observed = it }, {})
                        }
                    }
                }
                val preview = rule.onNodeWithContentDescription("Photo collage preview")
                rule.waitUntil(15_000) { preview.isDisplayed() }
                action("Photos")
                rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Move right"))
                action("Move right")
                rule.runOnIdle { assertEquals(working, observed) }

                val options = rule.onNodeWithTag("workspace-options")
                options.assertIsEnabled().performTouchInput { click(center) }
                action("Save project")
                rule.waitUntil(15_000) { rule.onNode(dialogText("Save editable collage")).isDisplayed() }
                val newName = "Collage over the limit"
                rule.onNode(hasSetTextAction() and inDialog).assertIsDisplayed().performTextReplacement(newName)
                rule.onNode(dialogText("Save") and hasClickAction()).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.waitUntil(15_000) { rule.onNode(dialogText("Collage not saved")).isDisplayed() }
                rule.onNode(dialogText("All 12 saved collage slots are full. Free a slot in Saved collages " +
                    "before saving a new project. Your current edits are still open.")).assertIsDisplayed()
                rule.onNode(dialogText("Retry")).assertDoesNotExist()
                assertNull(CollageStore.loadNamed(storage, newName))

                rule.onNode(dialogText("Back to collage") and hasClickAction()).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                rule.onNode(dialogText("Collage not saved")).assertDoesNotExist()
                preview.assertIsDisplayed()
                rule.onNodeWithContentDescription("Undo").assertIsDisplayed().assertIsEnabled()
                assertProtected()
            } finally {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
        }
    }

    @Test fun failedAtomicCollageWritePreservesPublishedProject() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-atomic-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val previous = CollageDocument(listOf(CollagePhoto("content://gz.test/first"),
            CollagePhoto("content://gz.test/second")))
        try {
            assertTrue(CollageStore.save(storage, "Retain previous", previous))
            val published = File(folder, "gz_collages").listFiles()!!.single { it.extension == "gzc" }
            val before = published.readBytes()
            val previousIdentity = requireNotNull(CollageStore.loadNamed(storage, "Retain previous")).project
            val obstacle = File(published.path + ".new")
            assertTrue(obstacle.mkdir())
            File(obstacle, "blocker").writeText("test")
            val replacement = previous.copy(layout = previous.layout.copy(gap = .05f))
            assertFalse(CollageStore.save(storage, "Retain previous", replacement))
            assertArrayEquals(before, published.readBytes())
            assertEquals(previous, CollageStore.load(storage, "Retain previous"))
            val reopened = requireNotNull(CollageStore.loadNamed(storage, "Retain previous"))
            assertEquals(previousIdentity, reopened.project)
            assertEquals(previous, reopened.content)
            assertFalse("An unchanged healthy payload must not remain hidden behind a failed transaction",
                NamedProjectIdentity.hasPendingPublication(published))
            assertTrue("A failed save must not delete an unrelated staging obstacle", obstacle.isDirectory)
            assertEquals("test", File(obstacle, "blocker").readText())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun emptyStagingDirectoryRejectsSaveWithoutHidingOrMutatingHealthyProject() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-empty-staging-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val previous = CollageDocument(listOf(
            CollagePhoto("content://gz.test/empty-stage-first"),
            CollagePhoto("content://gz.test/empty-stage-second")
        ))
        try {
            assertTrue(CollageStore.save(storage, "Empty staging", previous))
            val published = File(folder, "gz_collages").listFiles()!!.single { it.extension == "gzc" }
            val before = published.readBytes()
            val original = requireNotNull(CollageStore.loadNamed(storage, "Empty staging"))
            val obstacle = File(published.path + ".new")
            assertTrue(obstacle.mkdir())
            assertTrue(requireNotNull(obstacle.listFiles()).isEmpty())
            val replacement = previous.copy(layout = previous.layout.copy(gap = .05f))

            // Both save APIs must refuse an empty non-file staging occupant.
            assertFalse(CollageStore.save(storage, "Empty staging", replacement))
            assertEquals(ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE),
                CollageStore.saveNamed(storage, ProjectSaveIntent.Update(original.project), replacement))
            assertArrayEquals(before, published.readBytes())
            assertTrue("Save deleted the empty staging directory", obstacle.isDirectory)
            assertFalse(NamedProjectIdentity.hasPendingPublication(published))

            // Legacy and identity-aware reads must still expose the healthy
            // project without treating the directory as disposable AtomicFile debris.
            assertEquals(previous, CollageStore.load(storage, "Empty staging"))
            assertTrue("Legacy read deleted the staging directory", obstacle.isDirectory)
            assertEquals(original, CollageStore.loadNamed(storage, "Empty staging"))
            assertTrue("Named read deleted the staging directory", obstacle.isDirectory)
            assertTrue(requireNotNull(obstacle.listFiles()).isEmpty())
            assertArrayEquals(before, published.readBytes())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun emptyWorkspaceReopensSavedTilesInTheExistingExportSlot() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "collage-reopen-").toFile()
        val storage = object : ContextWrapper(target) { override fun getFilesDir(): File = folder }
        val resolver = target.contentResolver
        val sources = mutableListOf<Uri>()
        val mounted = mutableStateOf(true)
        var hasContent = false
        fun photo(index: Int, color: Int): CollagePhoto {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-reopen-$index.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            sources.add(uri)
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
            return CollagePhoto(uri.toString())
        }
        try {
            val first = photo(1, Color.RED).copy(edits = EditDocument(grade = Grade(exposure = -.3f)))
            val saved = CollageDocument(listOf(first, photo(2, Color.BLUE)),
                CollageLayout(template = CollageTemplate.STACKED))
            assertTrue(CollageStore.save(storage, "Two tile portrait", saved))
            var restored: CollageDocument? = null
            rule.setContent {
                if (mounted.value) {
                    val host = LocalContext.current
                    val context = remember(host) {
                        object : ContextWrapper(host) { override fun getFilesDir(): File = folder }
                    }
                    var current by remember { mutableStateOf(CollageDocument()) }
                    CompositionLocalProvider(LocalContext provides context) {
                        CollageWorkspaceScreen(current, { current = it; restored = it }, {})
                    }
                }
            }
            hasContent = true
            val options = rule.onNodeWithTag("workspace-options")
            options.assertIsDisplayed()
            val originalSlot = options.fetchSemanticsNode().boundsInRoot
            options.performClick()
            rule.onNodeWithText("Add photos…").assertIsDisplayed()
            rule.onNodeWithText("Open project…").performClick()
            rule.waitUntil(10_000) { rule.onAllNodesWithText("Two tile portrait").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Two tile portrait").performClick()
            rule.onNodeWithText("Open").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
            }
            rule.runOnIdle { assertEquals(saved, restored) }
            assertEquals(originalSlot, options.fetchSemanticsNode().boundsInRoot)
            options.performClick()
            val export = rule.onNode(hasText("Export image…") and hasClickAction())
            export.assertIsDisplayed()
            export.performClick()
            rule.onNodeWithText("Export image").assertIsDisplayed()
        } finally {
            if (hasContent) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            sources.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }
}

private const val HELD_COLLAGE_READ_MS = 15_000L

private fun remainingHeldCollageRead(cutoff: Long, phase: String): Long =
    (cutoff - SystemClock.uptimeMillis()).also {
        check(it > 0) { "Held collage confirmation deadline expired during $phase" }
    }

private data class CollageStageCustody(val file: File, val device: Long, val inode: Long)

private data class CollageBlockedStage(
    val custody: CollageStageCustody? = null, val refusal: String? = null, val cause: Throwable? = null
)

private class HeldCollageConfirmationRead(
    context: Context,
    private val stageDir: File,
    private val selected: Uri,
    private val original: ByteArray
) {
    private val realResolver = context.contentResolver
    private val storage = requireNotNull(context.getSystemService(StorageManager::class.java))
    private val worker = HandlerThread("collage-confirmation-read")
    private val state = Any()
    private val stagedLookup = ThreadLocal<Boolean>()
    private val descriptorDecided = CountDownLatch(1)
    private val readStarted = CountDownLatch(1)
    private val allowRead = CountDownLatch(1)
    private val descriptorClosed = CountDownLatch(1)
    private val served = BitSet(original.size)
    // The same monitor governs resolver admission, proxy callbacks, native touch and release.
    private var descriptorIssued = false
    private var openCalls = 0
    private var readCalls = 0
    private var returnValidBytes = false
    private var returnedBytes = 0
    private var closeCalls = 0
    private var workerFailure: Throwable? = null
    private var armed = false
    private var attemptCutoff: Long? = null
    private var pendingStages = 0
    private var selectedStageAdmitted = false
    private var otherCapturedOpen: String? = null
    private var descriptorRequested = false

    private val scoped = ContentResolver.wrap(object : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = realResolver.getType(uri)
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?
        ): Cursor? = realResolver.query(uri, projection, selection, selectionArgs, sortOrder)
        override fun insert(uri: Uri, values: ContentValues?): Uri? = realResolver.insert(uri, values)
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            realResolver.delete(uri, selection, selectionArgs)
        override fun update(
            uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?
        ): Int = realResolver.update(uri, values, selection, selectionArgs)

        override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor? {
            val captured = stagedLookup.get() == true
            stagedLookup.remove()
            val cutoff = synchronized(state) {
                if (captured) {
                    check(pendingStages > 0) { "A captured stage has no pending resolver ownership" }
                    pendingStages--
                }
                if (uri != selected || mode != "r" || signal != null) {
                    if (captured && otherCapturedOpen == null) {
                        otherCapturedOpen = when {
                            uri != selected -> "a captured resolver open used a different source"
                            mode != "r" -> "a captured resolver open did not use read-only mode"
                            else -> "a captured resolver open supplied a cancellation signal"
                        }
                    }
                    return@synchronized null
                }
                openCalls++
                if (!captured || !armed || openCalls != 1) {
                    val problem = IllegalStateException(
                        "Canceled URI opened outside its owned verification; captured=$captured armed=$armed calls=$openCalls")
                    rememberFailure(problem)
                    descriptorDecided.countDown()
                    throw problem
                }
                selectedStageAdmitted = true
                descriptorRequested = true
                checkNotNull(attemptCutoff)
            } ?: return realResolver.openAssetFileDescriptor(uri, mode, signal)
            val fd = try {
                remainingHeldCollageRead(cutoff, "selected descriptor creation")
                storage.openProxyFileDescriptor(
                    ParcelFileDescriptor.MODE_READ_ONLY,
                    object : ProxyFileDescriptorCallback() {
                        override fun onGetSize() = original.size.toLong()

                        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                            try {
                                check(offset >= 0L) { "Negative held confirmation offset $offset" }
                                check(size in 0..data.size) {
                                    "Held read requested=$size with capacity=${data.size}"
                                }
                                val remaining = synchronized(state) {
                                    remainingHeldCollageRead(cutoff, "selected verification read entry")
                                    if (size == 0 || offset >= original.size.toLong()) {
                                        check(readCalls > 0) { "No payload read was admitted before the empty request" }
                                        requireValidReleaseLocked(cutoff)
                                        return 0
                                    }
                                    readCalls++
                                    if (readCalls == 1) {
                                        check(offset == 0L) { "First held confirmation offset expected=0 observed=$offset" }
                                        readStarted.countDown()
                                    }
                                    remainingHeldCollageRead(cutoff, "wait for release of the selected verification read")
                                }
                                check(allowRead.await(remaining, TimeUnit.MILLISECONDS)) {
                                    "Selected descriptor was read but valid release did not arrive before cutoff"
                                }
                                return synchronized(state) {
                                    requireValidReleaseLocked(cutoff)
                                    val start = offset.toInt()
                                    val end = start + minOf(size, original.size - start)
                                    original.copyInto(data, startIndex = start, endIndex = end)
                                    remainingHeldCollageRead(cutoff, "return valid bytes to app reader")
                                    served.set(start, end)
                                    returnedBytes = served.cardinality()
                                    end - start
                                }
                            } catch (problem: Exception) {
                                synchronized(state) {
                                    rememberFailure(problem)
                                    readStarted.countDown()
                                }
                                throw ErrnoException("read held collage confirmation", OsConstants.EIO)
                            }
                        }

                        override fun onRelease() {
                            synchronized(state) {
                                closeCalls++
                                if (readCalls == 0) {
                                    rememberFailure(IllegalStateException(
                                        "Selected descriptor closed before the app began verification read"))
                                    readStarted.countDown()
                                }
                                descriptorClosed.countDown()
                            }
                        }
                    },
                    Handler(worker.looper)
                )
            } catch (problem: Exception) {
                synchronized(state) {
                    rememberFailure(problem)
                    descriptorDecided.countDown()
                    descriptorClosed.countDown()
                }
                throw problem
            }
            try {
                remainingHeldCollageRead(cutoff, "issue selected descriptor to the app")
                val asset = AssetFileDescriptor(fd, 0, original.size.toLong())
                synchronized(state) {
                    descriptorIssued = true
                    descriptorDecided.countDown()
                }
                return asset
            } catch (problem: Exception) {
                synchronized(state) { rememberFailure(problem) }
                try {
                    fd.close()
                } catch (closeFailure: Exception) {
                    problem.addSuppressed(closeFailure)
                } finally {
                    synchronized(state) { descriptorDecided.countDown() }
                }
                throw problem
            }
        }
    })

    fun arm(cutoff: Long) {
        check(original.isNotEmpty()) { "Held confirmation requires real original bytes" }
        remainingHeldCollageRead(cutoff, "arm selected verification")
        worker.start()
        synchronized(state) {
            check(!armed && attemptCutoff == null)
            attemptCutoff = cutoff
            armed = true
        }
    }

    // ProMaskSource obtains cacheDir immediately before opening the same snapshot on this IO thread.
    fun cacheDirectory(): File? = synchronized(state) {
        if (attemptCutoff == null) return@synchronized null
        if (stagedLookup.get() == true) {
            val problem = IllegalStateException("A second stage cannot replace a pending resolver admission")
            rememberFailure(problem)
            throw problem
        }
        stagedLookup.set(armed)
        if (!armed) return@synchronized null
        pendingStages++
        stageDir
    }

    fun scopedResolver(): ContentResolver? = scoped.takeIf { stagedLookup.get() != null }

    private fun rememberFailure(problem: Throwable) {
        if (workerFailure == null) workerFailure = problem
    }

    private fun resolverRefusalLocked(): String? = when {
        otherCapturedOpen != null -> "Unexpected captured resolver admission: $otherCapturedOpen"
        !selectedStageAdmitted -> "No exact selected resolver admission; pending stages=$pendingStages"
        pendingStages != 0 -> "Additional captured resolver admissions pending expected=0 observed=$pendingStages"
        openCalls != 1 -> "Selected confirmation descriptors expected=1 observed=$openCalls"
        else -> null
    }

    private fun requireValidReleaseLocked(cutoff: Long) {
        remainingHeldCollageRead(cutoff, "release valid bytes to app reader")
        check(returnValidBytes) { "Cleanup released the reader before Cancel was verified" }
        workerFailure?.let { throw IllegalStateException("Held confirmation reader was invalidated", it) }
        resolverRefusalLocked()?.let { error(it) }
        check(closeCalls == 0) { "Selected descriptor closes before byte delivery expected=0 observed=$closeCalls" }
    }

    fun observeBlockedStage(cutoff: Long): CollageBlockedStage = synchronized(state) {
        observeBlockedStageLocked(cutoff)
    }

    private fun observeBlockedStageLocked(
        cutoff: Long, expected: CollageStageCustody? = null
    ): CollageBlockedStage {
        workerFailure?.let { return CollageBlockedStage(refusal = "Held confirmation I/O failed", cause = it) }
        val refusal = when {
            attemptCutoff != cutoff -> "The selected Collage reader has a different cutoff"
            !armed -> "The selected Collage reader is retired"
            else -> resolverRefusalLocked()
        }
        if (refusal != null) return CollageBlockedStage(refusal = refusal)
        val readRefusal = when {
            descriptorDecided.count != 0L -> "The selected resolver admitted the source but has not decided its descriptor"
            !descriptorIssued -> "The selected resolver did not issue its verification descriptor"
            readStarted.count != 0L -> "The selected descriptor was issued but its verification read has not entered"
            readCalls != 1 -> "Selected confirmation reads expected=1 observed=$readCalls"
            allowRead.count != 1L -> "Selected read release latch expected=1 observed=" + allowRead.count
            returnedBytes != 0 -> "Selected bytes before Cancel expected=0 observed=$returnedBytes"
            closeCalls != 0 -> "Selected descriptor closes expected=0 observed=$closeCalls"
            else -> null
        }
        if (readRefusal != null) return CollageBlockedStage(refusal = readRefusal)
        val files = stageDir.listFiles()
            ?: return CollageBlockedStage(refusal = "The blocked read has no accessible stage directory")
        val stage = files.singleOrNull()
            ?: return CollageBlockedStage(refusal = "Owned confirmation stage count expected=1 observed=" + files.size)
        if (!stage.name.startsWith("pro-mask-source-")) {
            return CollageBlockedStage(refusal = "The blocked stage lacks the app source prefix")
        }
        val stat = try {
            Os.lstat(stage.path)
        } catch (problem: ErrnoException) {
            return CollageBlockedStage(refusal = "Cannot stat the blocked stage; errno=" + problem.errno)
        }
        if (!OsConstants.S_ISREG(stat.st_mode)) {
            return CollageBlockedStage(refusal = "The blocked stage is not a regular file")
        }
        if (stat.st_size != 0L) {
            return CollageBlockedStage(refusal = "Blocked confirmation stage bytes expected=0 observed=" + stat.st_size)
        }
        val custody = CollageStageCustody(stage, stat.st_dev, stat.st_ino)
        if (expected != null && custody != expected) {
            return CollageBlockedStage(refusal = "The exact blocked confirmation stage changed")
        }
        return CollageBlockedStage(custody = custody)
    }

    fun deliverWhileBlocked(
        expected: CollageStageCustody, reject: (String, Throwable?) -> Nothing, dispatch: () -> Boolean
    ): Boolean = synchronized(state) {
        val observed = observeBlockedStageLocked(checkNotNull(attemptCutoff), expected)
        observed.refusal?.let { reject(it, observed.cause) }
        // One synchronous event only. Do not wait for Compose or proxy I/O under this monitor.
        dispatch()
    }

    fun releaseAfterCancel(cutoff: Long, expected: CollageStageCustody, stageInput: FileInputStream) {
        synchronized(state) {
            remainingHeldCollageRead(cutoff, "release after Cancel")
            val observed = observeBlockedStageLocked(cutoff, expected)
            observed.refusal?.let { throw AssertionError("Held confirmation cannot release: $it", observed.cause) }
            val opened = Os.fstat(stageInput.getFD())
            check(opened.st_dev == expected.device && opened.st_ino == expected.inode && opened.st_size == 0L) {
                "The open stage descriptor no longer identifies the empty held stage"
            }
            remainingHeldCollageRead(cutoff, "commit the selected read release")
            armed = false
            returnValidBytes = true
            allowRead.countDown()
        }
    }

    fun verifyRetirement(cutoff: Long, stage: File, stageInput: FileInputStream) {
        await(descriptorClosed, cutoff, "verification descriptor close")
        while (stage.exists()) {
            remainingHeldCollageRead(cutoff, "verification stage retirement")
            SystemClock.sleep(10L)
        }
        remainingHeldCollageRead(cutoff, "verify retired stage")
        synchronized(state) {
            workerFailure?.let { throw AssertionError("Held confirmation I/O failed", it) }
            assertEquals("Exactly one selected verification descriptor", 1, openCalls)
            assertTrue("The released descriptor served at least one payload slice", readCalls > 0)
            assertEquals("Selected provider served all original offsets", original.size, returnedBytes)
            assertEquals("Selected descriptor retired exactly once", 1, closeCalls)
        }
        assertEquals("Retired confirmation stage byte count", original.size.toLong(), stageInput.channel.size())
        val stagedBytes = ByteArray(original.size)
        val retiredInput = DataInputStream(stageInput)
        retiredInput.readFully(stagedBytes)
        assertEquals("Retired confirmation stage has exactly the original length", -1, retiredInput.read())
        assertArrayEquals("The app actually received and staged the full original after Cancel",
            original, stagedBytes)
        remainingHeldCollageRead(cutoff, "finish verified staged byte proof")
    }

    fun assertRetired() {
        synchronized(state) {
            workerFailure?.let { throw AssertionError("Canceled verification acquired a later effect", it) }
            assertEquals("Only the original canceled descriptor request may exist", 1, openCalls)
            assertEquals("The original canceled descriptor has retired", 1, closeCalls)
            assertFalse("Canceled verification reader stopped before the positive request", worker.isAlive)
        }
    }

    fun drain(cutoff: Long = SystemClock.uptimeMillis() + HELD_COLLAGE_READ_MS) {
        synchronized(state) {
            armed = false
            if (allowRead.count == 1L) {
                returnValidBytes = false
                allowRead.countDown()
            }
        }
        while (synchronized(state) { pendingStages != 0 }) {
            remainingHeldCollageRead(cutoff, "captured staging work before descriptor admission; retain inputs if outstanding")
            SystemClock.sleep(10L)
        }
        val awaitDescriptor = synchronized(state) {
            check(attemptCutoff == null || selectedStageAdmitted) {
                "Selected staging work never reached resolver admission; retain invocation inputs"
            }
            descriptorRequested
        }
        if (awaitDescriptor) {
            check(descriptorClosed.await(remainingHeldCollageRead(cutoff, "cleanup descriptor close"),
                TimeUnit.MILLISECONDS)) { "Held confirmation descriptor survived cleanup" }
        }
        while (requireNotNull(stageDir.listFiles()).isNotEmpty()) {
            remainingHeldCollageRead(cutoff, "cleanup stage retirement")
            SystemClock.sleep(10L)
        }
        if (worker.isAlive) {
            worker.quitSafely()
            worker.join(remainingHeldCollageRead(cutoff, "cleanup reader thread"))
            check(!worker.isAlive) { "Held confirmation reader survived cleanup" }
        }
        remainingHeldCollageRead(cutoff, "finish cleanup")
    }

    private fun await(latch: CountDownLatch, cutoff: Long, phase: String) {
        val arrived = latch.await(remainingHeldCollageRead(cutoff, phase), TimeUnit.MILLISECONDS)
        synchronized(state) {
            workerFailure?.let { throw AssertionError("Held confirmation I/O failed during $phase", it) }
        }
        check(arrived) { "Timed out waiting for $phase" }
        remainingHeldCollageRead(cutoff, phase)
    }
}

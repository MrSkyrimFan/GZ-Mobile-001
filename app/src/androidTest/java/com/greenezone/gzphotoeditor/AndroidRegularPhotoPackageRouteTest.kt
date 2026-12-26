package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.RegularBundledTypeface
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoRecipe
import com.greenezone.gzphotoeditor.editor.RegularStickerLibrary
import com.greenezone.gzphotoeditor.editor.RegularCustomStickerStore
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkLoaded
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPhotoPackageRouteTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun packageRetainsExactDngAndHistoryOnAnIndependentWorkspace() {
        val original = RegularDngTestBytes.supported()
        val retained = arrayListOf<Uri>()
        val workspaces = arrayListOf<RegularDngWorkspace>()
        val openEntered = kotlinx.coroutines.CompletableDeferred<kotlinx.coroutines.Job>()
        val releaseOpen = kotlinx.coroutines.CompletableDeferred<Unit>()
        val openJob = AtomicReference<kotlinx.coroutines.Job?>()
        val armed = java.util.concurrent.atomic.AtomicBoolean(false)
        val holdAcceptedPackage: suspend () -> Unit = {
            if (armed.compareAndSet(true, false)) {
                val job = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job])
                openJob.set(job)
                openEntered.complete(job)
                kotlinx.coroutines.withTimeout(20_000L) { releaseOpen.await() }
            }
        }
        var drainedMounts = 0
        var retire = false
        val catalogSidecars = listOf(".bak", ".new", ".save-pending", ".save-pending.bak",
            ".save-pending.new", ".save-previous", ".save-previous.bak", ".save-previous.new")

        fun rawCatalog(storage: Context): ByteArray {
            val catalog = NativeWorkFiles(storage).catalog
            val noFollow = java.nio.file.LinkOption.NOFOLLOW_LINKS
            assertTrue("Missing raw receiver catalog", java.nio.file.Files.isRegularFile(catalog.toPath(), noFollow))
            catalogSidecars.forEach { suffix ->
                assertFalse("Receiver catalog transaction remains: $suffix",
                    java.nio.file.Files.exists(File(catalog.path + suffix).toPath(), noFollow))
            }
            return catalog.readBytes()
        }

        fun withRetainedWorkspace(test: (RegularDngWorkspace) -> Unit) {
            val workspace = RegularDngWorkspace(context)
            workspaces += workspace
            test(workspace)
        }

        val main = android.os.Handler(android.os.Looper.getMainLooper())

        fun mark(role: String, step: String) {
            android.util.Log.i("GzS07Fixture", "$role $step")
        }

        fun deadline(millis: Long): Long = android.os.SystemClock.elapsedRealtime() + millis

        fun remaining(until: Long, step: String): Long {
            val millis = until - android.os.SystemClock.elapsedRealtime()
            if (millis <= 0) throw AssertionError("$step exceeded its deadline")
            return millis
        }

        fun <T> await(future: java.util.concurrent.Future<T>, until: Long, step: String): T = try {
            future.get(remaining(until, step), java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (failure: java.util.concurrent.ExecutionException) {
            throw failure.cause ?: failure
        } catch (failure: java.util.concurrent.TimeoutException) {
            throw AssertionError("$step exceeded its deadline", failure)
        }

        fun <T> onMain(until: Long, step: String, action: () -> T): T {
            check(android.os.Looper.myLooper() != main.looper)
            remaining(until, step)
            val task = java.util.concurrent.FutureTask(java.util.concurrent.Callable {
                remaining(until, step)
                action()
            })
            check(main.post(task)) { "$step could not post to Main" }
            try {
                return await(task, until, step)
            } catch (failure: Throwable) {
                task.cancel(false)
                main.removeCallbacks(task)
                if (failure is InterruptedException) Thread.currentThread().interrupt()
                throw failure
            }
        }

        data class OwnedMount(
            val activity: androidx.activity.ComponentActivity,
            val view: androidx.compose.ui.platform.ComposeView,
            val recomposer: androidx.compose.runtime.Recomposer,
            val lifetime: kotlinx.coroutines.Job
        )

        data class CaptureRegion(val source: android.graphics.Rect, val fit: android.graphics.RectF)

        class MountedEditor(
            val role: String,
            val owned: OwnedMount,
            val token: android.os.IBinder,
            val pickers: RegularDngPickers,
            workspace: RegularDngWorkspace
        ) {
            val editor = RegularDngEditor(compose, pickers, workspace.store)
            val canvas = compose.onNode(hasContentDescription(
                "Photo editing canvas. Tap to hide or show tools.", substring = false
            ), useUnmergedTree = true)

            private fun assertAttached() {
                check(owned.view.isAttachedToWindow && owned.view.windowToken === token &&
                    owned.activity.window.peekDecorView()?.windowToken === token)
            }

            fun settle(step: String, until: Long = deadline(15_000L)) {
                mark(role, "$step settle begin")
                onMain(until, "$role $step apply") {
                    assertAttached()
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                }
                runBlocking {
                    kotlinx.coroutines.withTimeout(remaining(until, "$role $step idle")) {
                        owned.recomposer.awaitIdle()
                    }
                }
                mark(role, "$step settled")
            }

            private fun tap(label: String) {
                editor.waitText(label)
                compose.onNodeWithText(label, substring = false)
                    .assertIsDisplayed().assertIsEnabled().performClick()
            }

            private fun deliver(step: String, millis: Long, ready: () -> Boolean, result: () -> Unit) {
                val until = deadline(millis)
                mark(role, "$step picker wait")
                compose.waitUntil("$role $step picker", remaining(until, "$role $step picker"), ready)
                mark(role, "$step picker dispatch begin")
                onMain(until, "$role $step picker dispatch") {
                    assertAttached()
                    check(ready()) { "$role $step picker readiness changed" }
                    result()
                }
                mark(role, "$step picker dispatched")
            }

            fun openImage(label: String, uri: Uri, kind: RegularFixtureInput) {
                mark(role, "$label Options begin")
                tap("Options")
                settle("$label Options")
                tap(label)
                deliver(label, 15_000L, { pickers.inputReady }) { pickers.deliverInput(uri, kind) }
            }

            private fun packageChoices(step: String) {
                mark(role, "$step Options begin")
                compose.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                settle("$step Options")
                editor.waitText("Photo packages…")
                val command = compose.onNodeWithText("Photo packages…", substring = false)
                command.performScrollTo()
                settle("$step package command")
                command.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                settle("$step package choices")
            }

            fun sendPackage(step: String, uri: Uri, retry: Boolean = false) {
                if (retry) {
                    mark(role, "$step Retry begin")
                    tap("Choose another destination")
                } else {
                    packageChoices(step)
                    tap("Save photo package with original…")
                }
                deliver(step, 25_000L, { pickers.packageDestinationReady }) {
                    pickers.deliverPackageDestination(uri)
                }
            }

            fun openPackage(step: String, uri: Uri) {
                packageChoices(step)
                tap("Open photo package…")
                deliver(step, 15_000L, { pickers.inputReady }) {
                    pickers.deliverInput(uri, RegularFixtureInput.PHOTO_PACKAGE)
                }
            }

            fun deliverPng(step: String, uri: Uri, beforeDelivery: () -> Unit) {
                val until = deadline(15_000L)
                mark(role, "$step picker wait")
                compose.waitUntil("$role $step picker", remaining(until, "$role $step picker")) {
                    pickers.destinationReady
                }
                beforeDelivery()
                mark(role, "$step picker dispatch begin")
                onMain(until, "$role $step picker dispatch") {
                    assertAttached()
                    check(pickers.destinationReady)
                    pickers.deliverDestination(uri)
                }
                mark(role, "$step picker dispatched")
            }

            fun fittedRegion(until: Long): CaptureRegion {
                remaining(until, "$role fitted bounds")
                val bounds = canvas.fetchSemanticsNode().boundsInWindow
                val source = android.graphics.Rect(
                    kotlin.math.floor(bounds.left).toInt(), kotlin.math.floor(bounds.top).toInt(),
                    kotlin.math.ceil(bounds.right).toInt(), kotlin.math.ceil(bounds.bottom).toInt()
                )
                onMain(until, "$role fit in Window") {
                    assertAttached()
                    val decor = checkNotNull(owned.activity.window.peekDecorView())
                    val origin = IntArray(2)
                    decor.getLocationInWindow(origin)
                    check(!source.isEmpty && source.left >= origin[0] && source.top >= origin[1] &&
                        source.right <= origin[0] + decor.width && source.bottom <= origin[1] + decor.height) {
                        "The fitted source must be inside the same Window"
                    }
                }
                val scale = minOf(bounds.width / 3f, bounds.height / 4f)
                assertTrue("The fitted image has no usable interior", scale >= 12f)
                val x = bounds.left - source.left + (bounds.width - 3f * scale) / 2f
                val y = bounds.top - source.top + (bounds.height - 4f * scale) / 2f
                return CaptureRegion(source, android.graphics.RectF(x, y, x + 3f * scale, y + 4f * scale))
            }

            fun capture(region: CaptureRegion, until: Long): Bitmap {
                val captureDeadline = minOf(until, deadline(5_000L))
                val committed = java.util.concurrent.CompletableFuture<Unit>()
                onMain(captureDeadline, "$role frame request") {
                    assertAttached()
                    check(owned.view.hasWindowFocus() && owned.view.isHardwareAccelerated)
                    owned.view.viewTreeObserver.registerFrameCommitCallback { committed.complete(Unit) }
                    owned.view.invalidate()
                }
                await(committed, captureDeadline, "$role Window frame commit")

                val unsubmitted = Any()
                val admitting = Any()
                val callCommitted = Any()
                val submitted = Any()
                val abandoned = Any()
                val transferred = Any()
                // A Bitmap in this state is a completed copy that the test thread has yet to claim.
                val ownership = AtomicReference<Any>(unsubmitted)
                val settled = java.util.concurrent.CompletableFuture<Unit>()

                fun abandon() {
                    while (true) {
                        val current = ownership.get()
                        if (current === abandoned || current === transferred) return
                        if (ownership.compareAndSet(current, abandoned)) {
                            (current as? Bitmap)?.recycle()
                            return
                        }
                    }
                }

                try {
                    onMain(captureDeadline, "$role Window PixelCopy request") {
                        assertAttached()
                        check(owned.view.hasWindowFocus())
                        val regionInWindow = android.graphics.Rect(region.source)
                        val bitmap = Bitmap.createBitmap(regionInWindow.width(), regionInWindow.height(),
                            Bitmap.Config.ARGB_8888)
                        var requestAccepted = false
                        var requestFailure: Throwable? = null
                        try {
                            val listener = android.view.PixelCopy.OnPixelCopyFinishedListener { status ->
                                val failure = runCatching {
                                    assertAttached()
                                    check(owned.view.hasWindowFocus())
                                    check(status == android.view.PixelCopy.SUCCESS) { "Window PixelCopy status $status" }
                                    remaining(captureDeadline, "$role Window PixelCopy callback")
                                }.exceptionOrNull()
                                if (failure != null) {
                                    ownership.compareAndSet(submitted, abandoned)
                                    bitmap.recycle()
                                    settled.completeExceptionally(failure)
                                } else if (ownership.compareAndSet(submitted, bitmap)) {
                                    try {
                                        remaining(captureDeadline, "$role Window PixelCopy handoff")
                                        settled.complete(Unit)
                                    } catch (late: Throwable) {
                                        abandon()
                                        settled.completeExceptionally(late)
                                    }
                                } else {
                                    bitmap.recycle()
                                }
                            }
                            remaining(captureDeadline, "$role Window PixelCopy submission")
                            if (!ownership.compareAndSet(unsubmitted, admitting)) return@onMain
                            remaining(captureDeadline, "$role Window PixelCopy commitment")
                            if (!ownership.compareAndSet(admitting, callCommitted)) return@onMain
                            android.view.PixelCopy.request(owned.activity.window, regionInWindow, bitmap, listener, main)
                            requestAccepted = true
                            // Main cannot run the posted listener until this request block returns.
                            ownership.compareAndSet(callCommitted, submitted)
                        } catch (failure: Throwable) {
                            requestFailure = failure
                            throw failure
                        } finally {
                            if (!requestAccepted) {
                                ownership.compareAndSet(unsubmitted, abandoned)
                                ownership.compareAndSet(admitting, abandoned)
                                ownership.compareAndSet(callCommitted, abandoned)
                                try {
                                    bitmap.recycle()
                                } catch (cleanup: Throwable) {
                                    val primary = requestFailure
                                    if (primary == null) throw cleanup
                                    if (primary !== cleanup) primary.addSuppressed(cleanup)
                                }
                            }
                        }
                    }
                    await(settled, captureDeadline, "$role Window PixelCopy result")
                    remaining(captureDeadline, "$role Window PixelCopy acceptance")
                    val bitmap = checkNotNull(ownership.get() as? Bitmap) { "Window PixelCopy result has no owner" }
                    check(ownership.compareAndSet(bitmap, transferred)) { "Window PixelCopy result was abandoned" }
                    try {
                        remaining(captureDeadline, "$role Window PixelCopy transfer")
                        return bitmap
                    } catch (late: Throwable) {
                        bitmap.recycle()
                        throw late
                    }
                } catch (failure: Throwable) {
                    abandon()
                    throw failure
                }
            }
        }

        fun withOwnedEditor(
            role: String,
            workspace: RegularDngWorkspace,
            holdPackageOpen: Boolean = false,
            test: (MountedEditor) -> Unit
        ) {
            val pickers = RegularDngPickers()
            val attachedFrame = java.util.concurrent.CountDownLatch(1)
            val ownedFrame = java.util.concurrent.atomic.AtomicBoolean(false)
            val privateData = File(requireNotNull(workspace.storage.filesDir.parentFile), "data")
            val mount = AtomicReference<OwnedMount?>()
            val mountedToken = AtomicReference<android.os.IBinder?>()
            val allocatedLifetime = AtomicReference<kotlinx.coroutines.Job?>()
            var firstFailure: Throwable? = null

            fun preserveFailure(failure: Throwable) {
                val primary = firstFailure
                if (primary == null) firstFailure = failure
                else if (primary !== failure) primary.addSuppressed(failure)
            }

            mark(role, "ActivityScenario launch begin")
            val scenario = androidx.test.core.app.ActivityScenario.launch(androidx.activity.ComponentActivity::class.java)
            mark(role, "ActivityScenario launch returned")
            try {
                lateinit var activity: androidx.activity.ComponentActivity
                mark(role, "ActivityScenario Activity acquisition begin")
                scenario.onActivity { activity = it }
                mark(role, "ActivityScenario Activity acquired")

                val initial = deadline(15_000L)
                mark(role, "owned host attach begin")
                onMain(initial, "$role owned host attach") {
                    val storage = object : android.content.ContextWrapper(activity) {
                        override fun getDataDir() = privateData
                        override fun getFilesDir() = workspace.storage.filesDir
                        override fun getCacheDir() = workspace.storage.cacheDir
                        override fun getSharedPreferences(name: String, mode: Int) =
                            workspace.storage.getSharedPreferences(name, mode)
                    }
                    val view = androidx.compose.ui.platform.ComposeView(activity)
                    val lifetime = kotlinx.coroutines.Job().also { allocatedLifetime.set(it) }
                    val recomposer = view.createLifecycleAwareWindowRecomposer(
                        coroutineContext = lifetime, lifecycle = activity.lifecycle
                    )
                    val owned = OwnedMount(activity, view, recomposer, lifetime)
                    mount.set(owned)
                    view.setParentCompositionContext(recomposer)
                    view.setContent {
                        androidx.compose.runtime.LaunchedEffect(owned) {
                            val effect = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                            val attachedToLifetime = lifetime.children.any { parent ->
                                parent.children.any { it === effect }
                            }
                            androidx.compose.runtime.withFrameNanos {
                                ownedFrame.set(attachedToLifetime && view.isAttachedToWindow &&
                                    android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                                attachedFrame.countDown()
                            }
                        }
                        androidx.compose.runtime.CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalContext provides storage,
                            androidx.activity.compose.LocalActivityResultRegistryOwner provides pickers
                        ) {
                            androidx.compose.material3.MaterialTheme(
                                colorScheme = androidx.compose.material3.darkColorScheme()
                            ) {
                                com.greenezone.gzphotoeditor.ui.PhotoEditorScreen(
                                    recoverStandaloneRegular = true,
                                    beforeNativeOpenPublication = if (holdPackageOpen) holdAcceptedPackage else ({})
                                )
                            }
                        }
                    }
                    activity.setContentView(view)
                }
                mark(role, "owned frame wait")
                assertTrue("Editor did not draw an owned Android frame",
                    attachedFrame.await(remaining(initial, "$role owned frame"),
                        java.util.concurrent.TimeUnit.MILLISECONDS) && ownedFrame.get())
                val owned = checkNotNull(mount.get())
                val token = onMain(initial, "$role Window identity") {
                    check(owned.view.isAttachedToWindow)
                    val current = checkNotNull(owned.view.windowToken)
                    check(current === owned.activity.window.peekDecorView()?.windowToken)
                    mountedToken.set(current)
                    current
                }
                mark(role, "owned frame ready")
                test(MountedEditor(role, owned, token, pickers, workspace))
            } catch (failure: Throwable) {
                preserveFailure(failure)
            } finally {
                mark(role, "teardown begin")
                if (holdPackageOpen) {
                    armed.set(false)
                    releaseOpen.complete(Unit)
                }
                val cleanup = deadline(15_000L)
                try {
                    onMain(cleanup, "$role dispose owned Window") {
                        mount.get()?.let { owned ->
                            if (owned.view.isAttachedToWindow) {
                                val token = checkNotNull(owned.view.windowToken)
                                val expected = mountedToken.get()
                                check(token === owned.activity.window.peekDecorView()?.windowToken &&
                                    (expected == null || token === expected)) { "The owned Window changed before detach" }
                            }
                            try {
                                (owned.view.parent as? android.view.ViewGroup)?.removeView(owned.view)
                            } finally {
                                owned.view.disposeComposition()
                            }
                        }
                    }
                } catch (failure: Throwable) {
                    preserveFailure(failure)
                } finally {
                    mount.get()?.recomposer?.cancel()
                    allocatedLifetime.get()?.cancel()
                }
                try {
                    val owned = mount.get()
                    runBlocking {
                        kotlinx.coroutines.withTimeout(remaining(cleanup, "$role owned drain")) {
                            if (holdPackageOpen) openJob.get()?.let { it.join() }
                            if (owned != null) {
                                owned.recomposer.currentState.first {
                                    it == androidx.compose.runtime.Recomposer.State.ShutDown
                                }
                            }
                            allocatedLifetime.get()?.let { it.join() }
                        }
                    }
                    if (owned != null && ownedFrame.get() && mountedToken.get() != null) {
                        drainedMounts++
                        mark(role, "owned drain complete")
                    } else {
                        mark(role, "owned mount unconfirmed")
                    }
                } catch (failure: Throwable) {
                    preserveFailure(failure)
                }
                mark(role, "ActivityScenario close begin")
                try {
                    scenario.close()
                    mark(role, "ActivityScenario close returned")
                } catch (failure: Throwable) {
                    preserveFailure(failure)
                }
            }
            firstFailure?.let { throw it }
        }

        fun assertMagenta(pixel: Int) {
            assertTrue("Expected opaque magenta in the old fitted preview: " + Integer.toHexString(pixel),
                Color.alpha(pixel) == 255 && Color.red(pixel) >= 243 &&
                    Color.green(pixel) in 0..12 && Color.blue(pixel) >= 243)
        }

        fun assertUnobscuredMagenta(
            before: Bitmap, held: Bitmap, region: CaptureRegion,
            processingInWindow: androidx.compose.ui.geometry.Rect, density: Float
        ) {
            assertEquals(before.width, held.width)
            assertEquals(before.height, held.height)
            assertEquals(region.source.width(), held.width)
            assertEquals(region.source.height(), held.height)
            assertTrue("Processing density is invalid: $density", density.isFinite() && density > 0f)

            val fit = region.fit
            val label = android.graphics.RectF(
                processingInWindow.left - region.source.left, processingInWindow.top - region.source.top,
                processingInWindow.right - region.source.left, processingInWindow.bottom - region.source.top
            )
            // The card covers the label, 20 dp horizontal padding, and a 24 dp indicator
            // spaced by 10 dp. Reserve the indicator and spacing on both sides for RTL.
            val horizontalInset = (20f + 10f + 24f) * density + 2f
            val verticalInset = (14f + 24f) * density + 2f
            val card = android.graphics.RectF(label.left - horizontalInset, label.top - verticalInset,
                label.right + horizontalInset, label.bottom + verticalInset)
            val crop = android.graphics.RectF(0f, 0f, held.width.toFloat(), held.height.toFloat())
            // Sample both sides of the fitted middle row, clear of changing header chrome.
            val left = (fit.left + fit.width() / 8f).toInt()
            val right = (fit.right - fit.width() / 8f).toInt()
            val middle = fit.centerY().toInt()
            val cardX = label.centerX().toInt()
            val cardY = label.centerY().toInt()
            val margin = (fit.height() / 50f).toInt()
            val geometry = "crop=${region.source}, fit=$fit, label=$label, card=$card, " +
                "density=$density, left=$left, right=$right, middle=$middle, margin=$margin"

            fun containsPatch(bounds: android.graphics.RectF, x: Int, y: Int): Boolean =
                x - 1 >= bounds.left && x + 2 <= bounds.right &&
                    y - 1 >= bounds.top && y + 2 <= bounds.bottom

            assertTrue("Processing sample is outside the label or fitted photo: $geometry",
                containsPatch(label, cardX, cardY) && containsPatch(fit, cardX, cardY) &&
                    containsPatch(crop, cardX, cardY))
            assertTrue("Side patches do not fit outside the padded Processing card: $geometry",
                containsPatch(fit, left, middle) && containsPatch(crop, left, middle) &&
                    containsPatch(fit, right, middle) && containsPatch(crop, right, middle) &&
                    middle - 1 >= card.top && middle + 2 <= card.bottom &&
                    left + 2 + margin <= card.left && right - 1 - margin >= card.right)

            var cardChanged = false
            for (row in cardY - 1..cardY + 1) {
                for (column in cardX - 1..cardX + 1) {
                    val pixel = before.getPixel(column, row)
                    assertMagenta(pixel)
                    if (pixel != held.getPixel(column, row)) cardChanged = true
                }
            }
            assertTrue("Held Processing did not change its measured card sample: $geometry", cardChanged)

            for (center in listOf(left, right)) {
                for (row in middle - 1..middle + 1) {
                    for (column in center - 1..center + 1) {
                        val pixel = before.getPixel(column, row)
                        assertMagenta(pixel)
                        val heldPixel = held.getPixel(column, row)
                        assertEquals("Held magenta differs at ($column,$row), prior ARGB=" +
                            Integer.toHexString(pixel) + ", held ARGB=" + Integer.toHexString(heldPixel),
                            pixel, heldPixel)
                    }
                }
            }
        }

        try {
            mark("sender", "fixture entry")
            withRetainedWorkspace { sending ->
                val negative = sending.sensor("pack-dng", original)
                val packageUri = sending.photoPackage("with-original")
                lateinit var captured: NativeRegularState
                withOwnedEditor("sender", sending) { preview ->
                    val editor = preview.editor
                    preview.openImage("Open DNG…", negative, RegularFixtureInput.DNG)
                    val opened = editor.awaitRegular { it.uri == negative }
                    assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                    preview.settle("DNG owner")
                    mark("sender", "Exposure control begin")
                    editor.setExposure(-1f, "-1.00")
                    captured = editor.awaitRegular { it.document.grade.exposure == -1f }
                    assertEquals(listOf(opened.document), captured.history.undo)
                    preview.settle("Exposure draft")
                    preview.sendPackage("alias export", negative)
                    editor.waitText("Photo package could not be saved")
                    mark("sender", "alias export refused")
                    assertArrayEquals(original, sending.read(negative))
                    preview.settle("alias refusal")
                    preview.sendPackage("fresh destination", packageUri, retry = true)
                    editor.waitText("Photo package saved")
                    mark("sender", "package export settled")
                    assertArrayEquals(original, sending.read(negative))
                    assertEquals(captured, editor.awaitRegular { it.ownerId == captured.ownerId })
                }
                val bytes = sending.read(packageUri)
                assertTrue(bytes.size > original.size)
                assertArrayEquals("GZREGULAR-PHOTO-1\n".toByteArray(Charsets.US_ASCII),
                    bytes.copyOfRange(0, "GZREGULAR-PHOTO-1\n".length))
                assertFalse(bytes.toString(Charsets.UTF_8).contains(negative.toString()))
                val damaged = sending.photoPackage("damaged", bytes.copyOf().also {
                    it[it.lastIndex] = (it.last().toInt() xor 0x80).toByte()
                })
                // The v1 archive stores a big-endian recipe length, a 64-byte ASCII digest,
                // the recipe, then the big-endian original length. Only that last field changes.
                val recipeLengthAt = "GZREGULAR-PHOTO-1\n".length
                val recipeSize = ByteBuffer.wrap(bytes).getInt(recipeLengthAt)
                assertTrue(recipeSize in 1..RegularPortablePhotoRecipe.MAX_BYTES)
                val originalLengthAt = recipeLengthAt + Int.SIZE_BYTES + 64 + recipeSize
                assertEquals(original.size.toLong(), ByteBuffer.wrap(bytes).getLong(originalLengthAt))
                val oversizedBytes = bytes.copyOf().apply {
                    ByteBuffer.wrap(this).putLong(originalLengthAt, 56L * 1_024 * 1_024 + 1L)
                }
                val oversized = sending.photoPackage("over-budget-original", oversizedBytes)
                val originalAt = originalLengthAt + Long.SIZE_BYTES + 64
                assertEquals("The completed v1 delivery must contain the entire original", originalAt + original.size, bytes.size)
                assertArrayEquals(original, bytes.copyOfRange(originalAt, bytes.size))
                assertEquals("The sender must drain before its original can be retired", 1, drainedMounts)
                mark("sender", "original retirement begin")
                sending.removeOwned(negative)
                mark("sender", "original retired")
                mark("receiver", "fixture entry")
                withRetainedWorkspace { receiving ->
                    val priorBytes = RegularDngTestBytes.regularPng()
                    val prior = receiving.png("prior", priorBytes)
                    val destination = receiving.png("developed", byteArrayOf(12, 25, 36, 49))
                    val name = "Portable DNG"
                    lateinit var mounted: NativeRegularState
                    lateinit var saved: NativeRegularState
                    val priorName = "Protected receiver"
                    val priorNamedEdit = EditDocument(mirrored = true)
                    assertTrue(ProjectStore.save(receiving.storage, priorName, prior, priorNamedEdit))
                    val priorNamed = requireNotNull(ProjectStore.loadNamed(receiving.storage, priorName))
                    assertEquals(prior, priorNamed.content.image)
                    assertEquals(priorNamedEdit, priorNamed.content.document)
                    val namedShelf = requireNotNull(ProjectStore.listMetadata(receiving.storage))
                    assertTrue(namedShelf.any { it.project == priorNamed.project && it.readable })
                    val vault = File(receiving.storage.applicationContext.filesDir, "regular-package-sources-v1")
                    fun retainedOriginals() = vault.list()?.toSet().orEmpty()
                    val vaultBefore = retainedOriginals()
                    assertArrayEquals(oversizedBytes, sending.read(oversized))
                    val overBudget = assertThrows(IOException::class.java) {
                        RegularPortablePhotoFile.open(receiving.storage, oversized) {}.close()
                    }
                    assertEquals("Reject the declared length before trying to read original bytes",
                        "The original exceeds the photo package byte budget.", overBudget.message)
                    assertEquals("Parser refusal leaves the private package vault intact", vaultBefore, retainedOriginals())

                    RegularPortablePhotoFile.open(receiving.storage, packageUri) {}.use { verified ->
                        assertArrayEquals(original, receiving.read(verified.uri))
                        assertEquals(captured.precision, verified.precision)
                    }
                    withOwnedEditor("receiver", receiving, holdPackageOpen = true) { preview ->
                        val editor = preview.editor
                        preview.openImage("New Photo", prior, RegularFixtureInput.ORDINARY)
                        val previous = editor.awaitRegular { it.uri == prior }
                        val catalog = runBlocking { receiving.store.recover() }
                        assertTrue("The receiving editor must have an acknowledged catalog", catalog is NativeWorkResult.Ok)
                        val leases = runBlocking { receiving.store.outstandingStageLeasesForTest() }
                        val rejected = "This photo package could not be opened. Your current edits are unchanged."
                        val unexpected = listOf("Original photo needed", "Original photos needed", "Photo package opened")
                        preview.settle("ordinary owner")
                        preview.openPackage("oversized package", oversized)
                        compose.waitUntil("Oversized original is refused from the actual package picker", 15_000) {
                            val wrongPath = unexpected.firstOrNull { label ->
                                compose.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
                            }
                            if (wrongPath != null) fail("Oversized photo package took an unexpected path: $wrongPath")
                            compose.onAllNodesWithText(rejected, substring = false).fetchSemanticsNodes().isNotEmpty()
                        }
                        compose.onNodeWithText(rejected, substring = false).assertIsDisplayed()
                        assertEquals("Budget refusal preserves the entire receiving editor",
                            previous, editor.awaitRegular { it.ownerId == previous.ownerId })
                        assertEquals("No replacement or draft is published",
                            catalog, runBlocking { receiving.store.recover() })
                        assertEquals("Budget refusal retains no native stage",
                            leases, runBlocking { receiving.store.outstandingStageLeasesForTest() })
                        assertEquals("Budget refusal retains no package originals or extraction folder",
                            vaultBefore, retainedOriginals())
                        assertEquals("The exact existing receiver project is preserved",
                            priorNamed, ProjectStore.loadNamed(receiving.storage, priorNamed.project))
                        assertEquals("The named-project browser membership and versions are unchanged",
                            namedShelf, ProjectStore.listMetadata(receiving.storage))
                        editor.assertLaunchCounts(dng = 0, ordinary = 1, destination = 0)
                        assertArrayEquals(priorBytes, receiving.read(prior))
                        assertArrayEquals(oversizedBytes, sending.read(oversized))
                        assertArrayEquals(bytes, sending.read(packageUri))

                        mark("receiver", "oversized package refused with custody")
                        preview.settle("oversized refusal")
                        preview.openPackage("damaged package", damaged)
                        editor.waitText("This photo package could not be opened", substring = true)
                        mark("receiver", "damaged package refused")
                        assertEquals(previous, editor.awaitRegular { it.ownerId == previous.ownerId })
                        val oldCatalog = rawCatalog(receiving.storage)
                        preview.settle("prior frame")
                        val baselineDeadline = deadline(5_000L)
                        val oldRegion = preview.fittedRegion(baselineDeadline)
                        mark("receiver", "prior Window capture begin")
                        val beforeOpen = preview.capture(oldRegion, baselineDeadline)
                        mark("receiver", "prior Window captured")
                        try {
                            check(armed.compareAndSet(false, true))
                            preview.openPackage("healthy package", packageUri)
                            mark("receiver", "prepublication hold wait")
                            val heldJob = runBlocking {
                                kotlinx.coroutines.withTimeout(15_000L) { openEntered.await() }
                            }
                            mark("receiver", "prepublication hold entered")
                            assertFalse("The real Open must be suspended for the receiver observation", heldJob.isCompleted)
                            assertArrayEquals("The held Open leaves the exact receiving owner published",
                                oldCatalog, rawCatalog(receiving.storage))
                            mark("receiver", "held Window capture begin")
                            val heldDeadline = deadline(5_000L)
                            var processing: Pair<androidx.compose.ui.geometry.Rect, Float>? = null
                            while (processing == null) {
                                processing = onMain(heldDeadline, "receiver Processing layout") {
                                    val view = preview.owned.view
                                    val decor = checkNotNull(preview.owned.activity.window.peekDecorView())
                                    check(view.isAttachedToWindow && view.windowToken === preview.token &&
                                        decor.windowToken === preview.token) { "The held editor Window changed" }
                                    if (!view.isShown || !view.hasWindowFocus()) return@onMain null
                                    check(view.childCount == 1) { "Expected one owned Compose layout root" }
                                    val child = view.getChildAt(0)
                                    val root = child as? androidx.compose.ui.platform.ViewRootForTest
                                        ?: error("The owned Compose child has no semantics root")
                                    check(root.view === child && child.isAttachedToWindow &&
                                        child.windowToken === preview.token) { "The owned semantics root changed" }
                                    val text = androidx.compose.ui.semantics.SemanticsProperties.Text
                                    val labels = root.semanticsOwner.getAllSemanticsNodes(
                                        mergingEnabled = false, skipDeactivatedNodes = true
                                    ).mapNotNull { node ->
                                        val layout = node.layoutInfo
                                        if (!layout.isAttached || !layout.isPlaced || text !in node.config ||
                                            node.config[text].singleOrNull()?.text != "Processing…") return@mapNotNull null
                                        val bounds = node.boundsInWindow
                                        if (bounds.width > 0f && bounds.height > 0f) bounds to layout.density.density
                                        else null
                                    }
                                    check(labels.size <= 1) { "Multiple visible Processing labels in the held editor" }
                                    labels.singleOrNull()
                                }
                                if (processing == null) {
                                    val nextFrame = java.util.concurrent.CompletableFuture<Unit>()
                                    onMain(heldDeadline, "receiver Processing frame request") {
                                        preview.owned.view.postOnAnimation { nextFrame.complete(Unit) }
                                    }
                                    await(nextFrame, heldDeadline, "receiver Processing label")
                                }
                            }
                            val (processingBounds, density) = checkNotNull(processing)
                            val held = preview.capture(oldRegion, heldDeadline)
                            try {
                                assertUnobscuredMagenta(beforeOpen, held, oldRegion, processingBounds, density)
                                assertFalse("The real Open completed during the held capture", heldJob.isCompleted)
                                mark("receiver", "held magenta Window verified")
                            } finally {
                                held.recycle()
                            }
                        } finally {
                            armed.set(false)
                            releaseOpen.complete(Unit)
                            mark("receiver", "prepublication hold released")
                            beforeOpen.recycle()
                        }
                        awaitPackageOpened()
                        val exactOpen = requireNotNull(openJob.get())
                        runBlocking { kotlinx.coroutines.withTimeout(15_000L) { exactOpen.join() } }
                        mark("receiver", "healthy Open settled")
                        mounted = editor.awaitRegular {
                            it.precisionFormat == RegularPrecisionFormat.DNG && it.document == captured.document
                        }
                        retained += mounted.uri
                        assertNotEquals(captured.ownerId, mounted.ownerId)
                        assertNull(mounted.savedRef)
                        assertEquals(captured.precision, mounted.precision)
                        assertEquals(captured.history, mounted.history)
                        assertEquals(captured.reset, mounted.reset)
                        assertArrayEquals(original, receiving.read(mounted.uri))
                        assertNotEquals(previous.ownerId, mounted.ownerId)
                        val developed = deadline(15_000L)
                        preview.settle("developed frame", developed)
                        compose.waitUntil("Settled developed preview controls", remaining(developed, "developed controls")) {
                            compose.onAllNodesWithText("Processing…", substring = false, useUnmergedTree = true)
                                .fetchSemanticsNodes().isEmpty() &&
                                compose.onAllNodes(androidx.compose.ui.test.isDialog(), useUnmergedTree = true)
                                    .fetchSemanticsNodes().isEmpty() && preview.canvas.isDisplayed()
                        }
                        val developedRegion = preview.fittedRegion(developed)
                        val x = developedRegion.fit.centerX().toInt()
                        val y = (developedRegion.fit.top + developedRegion.fit.height() * 3f / 8f).toInt()
                        mark("receiver", "developed Window capture begin")
                        while (true) {
                            val screen = preview.capture(developedRegion, developed)
                            val matches = try {
                                assertTrue(x in 0 until screen.width && y in 0 until screen.height)
                                val pixel = screen.getPixel(x, y)
                                // ActiveArea (1,1) demosaics to camera 256/512/768 at white 1024.
                                // Calibrated sRGB is 101/139/194 at −1 EV and 139/191/255 at 0 EV.
                                Color.alpha(pixel) == 255 && Color.red(pixel) in 89..113 &&
                                    Color.green(pixel) in 127..151 && Color.blue(pixel) in 182..206
                            } finally {
                                screen.recycle()
                            }
                            if (matches) break
                            remaining(developed, "developed sRGB texel")
                        }
                        mark("receiver", "developed Window verified")
                        editor.undo()
                        editor.exposureValue("+0.00")
                        editor.redo()
                        editor.exposureValue("-1.00")
                        preview.settle("edited history")
                        mark("receiver", "named Save begin")
                        editor.saveProject(name)
                        saved = editor.awaitRegular {
                            it.ownerId == mounted.ownerId && it.savedRef?.name == name &&
                                it.document == captured.document
                        }
                        mark("receiver", "named Save settled")
                    }
                    mark("reopened receiver", "fixture entry")
                    withOwnedEditor("reopened receiver", receiving) { preview ->
                        val editor = preview.editor
                        mark("reopened receiver", "named Open begin")
                        editor.openProject(name)
                        val reopened = editor.awaitRegular {
                            it.ownerId != saved.ownerId && it.savedRef == saved.savedRef
                        }
                        assertEquals(mounted.uri, reopened.uri)
                        assertEquals(captured.document, reopened.document)
                        assertEquals(captured.precision, reopened.precision)
                        // The native owner can be published before the editor releases the named Open lease.
                        val readyHeader = hasContentDescription("Choose editing workspace", substring = false) and isEnabled()
                        compose.waitUntil(15_000) {
                            compose.onAllNodesWithText("Open project", substring = false).fetchSemanticsNodes().isEmpty() &&
                                compose.onAllNodes(readyHeader).fetchSemanticsNodes().isNotEmpty()
                        }
                        val alias = mounted.uri.buildUpon().appendQueryParameter("fixture", "same-private-original").build()
                        assertNotEquals(mounted.uri, alias)
                        assertArrayEquals(original, receiving.read(alias))
                        val journal = PendingExportJournal(receiving.storage.filesDir)
                        preview.settle("named Open")
                        mark("reopened receiver", "named Open settled")
                        editor.openMountedPhotoOption("Export image…")
                        preview.deliverPng("alias PNG", alias) {}
                        editor.waitText("Export destination cannot overwrite the original.", substring = true)
                        mark("reopened receiver", "alias PNG refused")
                        val retainedAttempt = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        assertEquals(PendingExportPhase.RETRY, retainedAttempt.phase)
                        assertArrayEquals(original, receiving.read(mounted.uri))
                        compose.onNodeWithText("Retry export").assertIsDisplayed().assertIsEnabled().performClick()
                        preview.deliverPng("fresh PNG", destination) {
                            assertNotEquals(retainedAttempt.id, requireNotNull(journal.read(ExportWorkspace.PHOTO)).id)
                            assertArrayEquals(byteArrayOf(12, 25, 36, 49), receiving.read(destination))
                        }
                        editor.waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                        RegularDngTestBytes.assertNativePngAtMinusOneEv(receiving.read(destination))
                        mark("reopened receiver", "PNG16 settled")
                        assertArrayEquals(original, receiving.read(mounted.uri))
                        assertArrayEquals(bytes, sending.read(packageUri))
                    }
                    val exportJournal = File(receiving.storage.filesDir, "pending-exports/PHOTO.json")
                    (listOf("") + catalogSidecars).forEach { suffix ->
                        assertFalse("The finished receiver export still has a journal: $suffix",
                            java.nio.file.Files.exists(File(exportJournal.path + suffix).toPath(),
                                java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    }
                }
            }
            assertEquals("The sender and both receiver hosts must drain before fixture retirement", 3, drainedMounts)
            assertTrue("The accepted Open must finish before fixture retirement", openJob.get()?.isCompleted == true)
            retire = true
        } finally {
            if (retire) {
                mark("fixture", "settled workspace retirement begin")
                workspaces.asReversed().forEach { it.close() }
                retained.forEach(::removeFixtureSource)
                mark("fixture", "settled workspace retirement complete")
            } else {
                mark("fixture", "retirement held")
            }
        }
    }

    @Test fun ordinaryPackageRejectsChangedOriginalAndReopensVerifiedRasterBytes() {
        val red = raster(Color.RED)
        val blue = raster(Color.BLUE)
        val retained = arrayListOf<Uri>()
        try {
            RegularDngWorkspace(context).use { sending ->
                val photo = sending.png("ordinary-original", red)
                val packageUri = sending.photoPackage("ordinary-package")
                lateinit var sourceState: NativeRegularState
                sending.withEditor(compose) { editor ->
                    editor.openOrdinary(photo)
                    sourceState = editor.awaitRegular { it.uri == photo }
                    replace(photo, blue)
                    editor.requestPhotoPackage()
                    editor.waitText("The original changed after opening", substring = true)
                    assertEquals(sourceState, editor.awaitRegular { it.uri == photo })
                    assertArrayEquals(blue, sending.read(photo))
                    replace(photo, red)
                    editor.sendPhotoPackage(packageUri)
                    editor.waitText("Photo package saved")
                }
                sending.removeOwned(photo)
                RegularDngWorkspace(context).use { receiving ->
                    receiving.withEditor(compose) { editor ->
                        editor.openPhotoPackage(packageUri)
                        awaitPackageOpened()
                        val restored = editor.awaitRegular { it.uri.authority == context.packageName + ".nativework" }
                        retained += restored.uri
                        assertNotEquals(sourceState.ownerId, restored.ownerId)
                        assertNull(restored.precision)
                        assertEquals(EditDocument(), restored.document)
                        assertArrayEquals(red, receiving.read(restored.uri))
                        val witness = requireNotNull(RegularPortablePhotoFile.retainedRasterProof(context, restored.uri))
                        assertEquals(7, witness.size.width)
                        assertEquals(5, witness.size.height)
                        assertEquals(NativeWorkFiles.digest(red), witness.sha256)
                    }
                }
            }
        } finally {
            retained.forEach(::removeFixtureSource)
        }
    }

    @Test fun ordinaryNamedProjectRefusesChangedOriginalAndReopensExactAlias() {
        val name = "Verified named photo"
        val needsOriginal = "Saved project needs its original photo"
        val originalBytes = raster(Color.RED)
        val changedBytes = raster(Color.GREEN)
        val currentBytes = raster(Color.BLUE)

        val activeHold = AtomicReference<OrdinaryAliasPublicationHold?>()
        val watchFresh = java.util.concurrent.atomic.AtomicBoolean(false)
        val freshJob = AtomicReference<Job?>()
        val fixture = RegularDngWorkspace(context, beforeNativeOpenPublication = {
            val held = activeHold.get()
            if (held != null) held.pause()
            else if (watchFresh.get()) {
                val job = checkNotNull(currentCoroutineContext()[Job])
                check(freshJob.compareAndSet(null, job)) { "More than one fresh alias Open reached publication" }
            }
        })
        var safeToRetire = true
        var primaryFailure: Throwable? = null
        try {
            val original = fixture.png("named-original", originalBytes)
            val alias = fixture.png("named-original-alias", originalBytes)
            val currentUri = fixture.png("named-current-photo", currentBytes)
            assertNotEquals(original, alias)

            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(original)
                val opened = awaitAliasRegular(editor, "initial ordinary original") {
                    if (it.uri == original) null else "original URI differs"
                }
                assertNull(opened.precision)
                val tools = compose.onNodeWithTag("photo-tools")
                compose.waitUntil(15_000) { tools.isDisplayed() }
                tools.performScrollToNode(hasText("Light", substring = false))
                compose.onNodeWithText("Light", substring = false).assertIsDisplayed().assertIsEnabled().performClick()
                editor.setExposure(-1f, "-1.00")
                val edited = awaitAliasRegular(editor, "original edit checkpoint") {
                    when {
                        it.ownerId != opened.ownerId -> "original edit owner differs"
                        it.document.grade.exposure != -1f -> "expected exposure=-1 observed=${it.document.grade.exposure}"
                        else -> null
                    }
                }
                editor.saveProject(name, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                val proof = ProMaskSourceRef(NativeWorkFiles.digest(originalBytes), originalBytes.size.toLong(),
                    ProPixelSize(7, 5))
                assertEquals(proof, named.content.ordinaryOriginalProof)
                assertEquals(original, named.content.image)
                assertEquals(edited.document, named.content.document)
                val generation = requireNotNull(regularProjectPayloadFile(fixture.storage, name))
                val record = generation.readBytes()
                assertEquals(NativeWorkFiles.digest(record), named.project.version)
                assertNotEquals(proof.sha256, named.project.version)
                awaitAliasRegular(editor, "initial named Save checkpoint") {
                    when {
                        it.ownerId != opened.ownerId -> "named Save owner differs"
                        it.savedRef != named.project -> "named Save reference differs"
                        it.clean != edited.document -> "named Save clean recipe differs"
                        else -> null
                    }
                }

                fun assertNamedUnchanged() {
                    assertEquals(named, ProjectStore.loadNamed(fixture.storage, name))
                    assertEquals(generation, regularProjectPayloadFile(fixture.storage, name))
                    assertArrayEquals(record, generation.readBytes())
                }

                editor.openProject(name, restoredPhoto = true)
                editor.waitText("Project restored")
                val normallyReopened = awaitAliasRegular(editor, "initial direct named reopen") {
                    when {
                        it.ownerId == opened.ownerId -> "direct reopen owner is unchanged"
                        it.uri != original -> "direct reopen original URI differs"
                        it.savedRef != named.project -> "direct reopen named reference differs"
                        it.document != edited.document -> "direct reopen Current differs"
                        it.clean != edited.document -> "direct reopen clean recipe differs"
                        else -> null
                    }
                }

                editor.openOrdinary(currentUri, scrollToCommand = true)
                val current = awaitAliasRegular(editor, "independent receiving photo") {
                    when {
                        it.ownerId == normallyReopened.ownerId -> "prior original owner still active"
                        it.uri != currentUri -> "receiving photo URI differs"
                        else -> null
                    }
                }
                assertArrayEquals(originalBytes, fixture.read(original))
                replace(original, changedBytes)
                assertArrayEquals(changedBytes, fixture.read(original))

                fun assertCurrentPreserved() {
                    assertEquals(current, awaitAliasRegular(editor, "preserved receiving photo") {
                        if (it.uri == currentUri) null else "receiving URI changed after the refusal"
                    })
                    assertArrayEquals(currentBytes, fixture.read(currentUri))
                    assertArrayEquals(changedBytes, fixture.read(original))
                    assertArrayEquals(originalBytes, fixture.read(alias))
                    assertNamedUnchanged()
                }

                editor.openProject(name, restoredPhoto = true)
                editor.waitText(needsOriginal)
                compose.onNodeWithText("Cancel", substring = false).assertIsDisplayed().assertIsEnabled().performClick()
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText(needsOriginal, substring = false).fetchSemanticsNodes().isEmpty()
                }
                assertCurrentPreserved()

                editor.openProject(name, restoredPhoto = true)
                editor.waitText(needsOriginal)
                editor.chooseNamedProjectOriginal(original)
                editor.waitText("The file could not be verified as the exact original.", substring = true)
                assertCurrentPreserved()

                editor.chooseNamedProjectOriginal(alias)
                editor.waitText("Original relinked. Saved project opened.")
                val reopened = awaitAliasRegular(editor, "original successful alias without a version change") {
                    when {
                        it.ownerId == current.ownerId -> "successful alias did not replace the receiver owner"
                        it.uri != alias -> "successful alias URI differs"
                        it.savedRef != named.project -> "successful alias changed the saved reference"
                        else -> null
                    }
                }
                assertNull(reopened.precision)
                assertEquals(edited.document, reopened.document)
                assertEquals(edited.document, reopened.clean)
                assertNamedUnchanged()
                assertArrayEquals(originalBytes, fixture.read(reopened.uri))
                assertArrayEquals(changedBytes, fixture.read(original))
                assertArrayEquals(currentBytes, fixture.read(currentUri))

                // The earlier successful alias never rewrites the named locator. Undo one receiver edit
                // to keep a clean document with real Redo history before attempting the same named Open.
                tools.performScrollToNode(hasText("Light", substring = false))
                compose.onNodeWithText("Light", substring = false).assertIsDisplayed().assertIsEnabled().performClick()
                editor.setExposure(.5f, "+0.50")
                val moved = awaitAliasRegular(editor, "receiver edit before the held alias") {
                    when {
                        it.ownerId != reopened.ownerId -> "receiver edit owner differs"
                        it.uri != alias -> "receiver edit source URI differs"
                        it.document.grade.exposure != .5f -> "expected exposure=.5 observed=${it.document.grade.exposure}"
                        else -> null
                    }
                }
                editor.undo()
                val receiverCutoff = aliasCutoff()
                val hostRoot = tools.assertIsDisplayed().fetchSemanticsNode().root as ViewRootForTest
                val host = hostRoot.view
                val activity = requireNotNull(aliasActivity(host.context))
                val window = activity.window
                val receiverToken = compose.runOnIdle {
                    assertTrue("Receiver Compose view has its actual Activity Window", host.rootView === window.decorView)
                    assertTrue("Receiver window is focused", host.hasWindowFocus())
                    requireNotNull(host.windowToken)
                }
                fun receiverWindowFailure(requireFocus: Boolean): String? = compose.runOnIdle {
                    when {
                        activity.isDestroyed || activity.window !== window -> "receiver Activity Window changed"
                        !host.isAttachedToWindow || host.rootView !== window.decorView -> "receiver root detached or replaced"
                        host.windowToken !== receiverToken -> "receiver window token changed"
                        requireFocus && !host.hasWindowFocus() -> "receiver host is not window-focused"
                        else -> null
                    }
                }
                fun mountedAliasDialog(cutoff: Long, phase: String, selector: SemanticsMatcher,
                    expectedId: Int? = null): Int {
                    var matchedId: Int? = null
                    awaitAliasCondition(cutoff, phase) {
                        activeHold.get()?.throwReleaseExpiry()
                        val matches = compose.onAllNodes(selector).fetchSemanticsNodes()
                        if (matches.size != 1) {
                            "matching dialog count expected=1 observed=${matches.size}"
                        } else {
                            val node = matches.single()
                            val view = (node.root as? ViewRootForTest)?.view
                            val windowFailure = receiverWindowFailure(requireFocus = false)
                            if (windowFailure != null) windowFailure else compose.runOnIdle {
                                when {
                                    expectedId != null && node.id != expectedId -> "named original dialog was replaced"
                                    view == null -> "dialog has no Android Compose root"
                                    aliasActivity(view.context) !== activity -> "dialog belongs to another Activity"
                                    !view.isAttachedToWindow || view.windowToken == null -> "dialog window is detached"
                                    view.windowToken === receiverToken -> "dialog has no separate attached window"
                                    !view.hasWindowFocus() -> "dialog window is not focused"
                                    !node.layoutInfo.isAttached || !node.layoutInfo.isPlaced ||
                                        node.boundsInWindow.isEmpty -> "dialog has no attached visible bounds"
                                    else -> {
                                        matchedId = node.id
                                        null
                                    }
                                }
                            }
                        }
                    }
                    return requireNotNull(matchedId)
                }
                val expectedLight = NativeRegularViewport("LIGHT", 1f, 0f, 0f)
                fun mountedViewportRefusal(expected: NativeRegularViewport,
                    observedCanvas: (Int) -> String? = { null }): String? {
                    val canvas = compose.onAllNodesWithContentDescription(
                        "Photo editing canvas. Tap to hide or show tools.", substring = false
                    ).fetchSemanticsNodes()
                    if (canvas.size != 1) return "receiver canvas count expected=1 observed=${canvas.size}"
                    val node = canvas.single()
                    return compose.runOnIdle {
                        val viewport = node.config.getOrNull(RegularCanvasViewportKey)
                        when {
                            activity.isDestroyed || activity.window !== window || host.windowToken !== receiverToken ->
                                "receiver Activity Window changed"
                            node.root !== hostRoot || !host.isAttachedToWindow || host.rootView !== window.decorView ->
                                "receiver canvas belongs to a different root"
                            !host.hasWindowFocus() -> "receiver canvas window is not focused"
                            !node.layoutInfo.isAttached || !node.layoutInfo.isPlaced || node.boundsInWindow.isEmpty ->
                                "receiver canvas is detached, unplaced or empty"
                            viewport == null -> "mounted receiver viewport absent"
                            viewport != expected -> "mounted viewport expected=$expected observed=$viewport"
                            else -> observedCanvas(node.id)
                        }
                    }
                }

                val catalogFile = NativeWorkFiles(fixture.storage).catalog
                val transactionSuffixes = listOf(".bak", ".new", ".save-pending", ".save-pending.bak",
                    ".save-pending.new", ".save-previous", ".save-previous.bak", ".save-previous.new")
                fun rawCatalog(): ByteArray? {
                    if (!Files.isRegularFile(catalogFile.toPath(), NOFOLLOW_LINKS)) return null
                    if (transactionSuffixes.any { Files.exists(File(catalogFile.path + it).toPath(), NOFOLLOW_LINKS) })
                        return null
                    return try {
                        catalogFile.readBytes().takeIf { it.isNotEmpty() }
                    } catch (_: FileNotFoundException) {
                        null
                    }
                }
                fun observeReceiver(mounted: (() -> String?)? = null,
                    refused: (String) -> Unit): AliasReceiverReceipt? {
                    fun miss(reason: String): AliasReceiverReceipt? {
                        refused(reason)
                        return null
                    }
                    val first = rawCatalog() ?: return miss("no first settled raw catalog")
                    mounted?.invoke()?.let { return miss("leading mounted sample: $it") }
                    val catalog = when (val recovered = runBlocking { fixture.store.recover() }) {
                        is NativeWorkResult.Ok -> recovered.value
                        is NativeWorkResult.Failed -> return miss("receiver catalog recovery: ${recovered.reason}")
                    }
                    val ref = catalog.active?.ref ?: return miss("receiver catalog has no active root")
                    val loaded = when (val active = runBlocking { fixture.store.load(ref) }) {
                        is NativeWorkResult.Ok -> active.value
                        is NativeWorkResult.Failed -> return miss("receiver root at revision ${ref.revision}: ${active.reason}")
                    }
                    mounted?.invoke()?.let { return miss("closing mounted sample: $it") }
                    val last = rawCatalog() ?: return miss("no final settled raw catalog")
                    if (!first.contentEquals(last)) return miss("native catalog changed during the root sample")
                    val raw = try {
                        JSONObject(first.toString(Charsets.UTF_8))
                    } catch (_: JSONException) {
                        return miss("stable raw native catalog is not a JSON object")
                    }
                    val active = raw.optJSONObject("active") ?: return miss("raw native catalog has no active row")
                    if (raw.optLong("revision", -1L) != catalog.revision)
                        return miss("raw and recovered catalog revisions differ")
                    if (active.optString("id") != ref.id || active.optLong("revision", -1L) != ref.revision ||
                        loaded.ref != ref) return miss("raw, recovered and loaded root references differ")
                    if (loaded.state.regular == null) return miss("the coherent native root has no Regular state")
                    return AliasReceiverReceipt(catalog, first, loaded)
                }

                var baseline: AliasReceiverReceipt? = null
                awaitAliasCondition(receiverCutoff, "coherent Light receiver Undo and Redo checkpoint") {
                    mountedViewportRefusal(expectedLight)?.let { return@awaitAliasCondition it }
                    var refusal = "no coherent receiver root"
                    val sample = observeReceiver { refusal = it } ?: return@awaitAliasCondition refusal
                    val receiver = requireNotNull(sample.root.state.regular)
                    val difference = when {
                        receiver.ownerId != reopened.ownerId -> "receiver owner differs"
                        receiver.uri != alias -> "receiver original URI differs"
                        receiver.savedRef != named.project -> "receiver named reference differs"
                        receiver.document != edited.document -> "receiver Current after Undo differs"
                        receiver.clean != edited.document -> "receiver clean recipe differs"
                        receiver.history != EditHistory(redo = listOf(moved.document)) -> "receiver Undo/Redo records differ"
                        receiver.viewport == null -> "durable receiver viewport is not settled"
                        receiver.viewport != expectedLight ->
                            "durable viewport expected=$expectedLight observed=${receiver.viewport}"
                        else -> mountedViewportRefusal(expectedLight)
                    }
                    if (difference == null) baseline = sample
                    difference
                }
                val before = requireNotNull(baseline)
                val receiver = requireNotNull(before.root.state.regular)
                fun assertHeldReceiver(cutoff: Long) {
                    awaitAliasCondition(cutoff, "the original coherent receiver and raw catalog remain intact") {
                        activeHold.get()?.throwReleaseExpiry()
                        var refusal = "no coherent held receiver root"
                        val sample = observeReceiver { refusal = it } ?: return@awaitAliasCondition refusal
                        check(sample.catalog == before.catalog) {
                            "Receiver catalog changed; expected revision=${before.catalog.revision} " +
                                "observed=${sample.catalog.revision}"
                        }
                        check(sample.rawCatalog.contentEquals(before.rawCatalog)) { "Receiver raw catalog bytes changed" }
                        check(sample.root == before.root) {
                            val current = requireNotNull(sample.root.state.regular)
                            "Receiver state changed; revision expected=${receiver.contentRevision} " +
                                "observed=${current.contentRevision}; viewport expected=${receiver.viewport} " +
                                "observed=${current.viewport}; history match=${receiver.history == current.history}"
                        }
                        null
                    }
                }

                editor.openProject(name, restoredPhoto = true)
                editor.waitText(needsOriginal)
                assertNamedUnchanged()
                assertArrayEquals(originalBytes, fixture.read(alias))
                val hold = OrdinaryAliasPublicationHold(aliasCutoff())
                val originalDialog = isDialog() and hasAnyDescendant(hasText(needsOriginal, substring = false))
                val originalDialogId = mountedAliasDialog(hold.cutoff, "the named original chooser before alias delivery",
                    originalDialog)
                check(activeHold.compareAndSet(null, hold))
                safeToRetire = false
                var attemptFailure: Throwable? = null
                try {
                    editor.chooseNamedProjectOriginal(alias)
                    val heldJob = hold.awaitEntry()
                    assertFalse("The verified alias must remain held before publication", heldJob.isCompleted)
                    mountedAliasDialog(hold.cutoff, "the same named original chooser during held verification",
                        originalDialog, expectedId = originalDialogId)
                    assertHeldReceiver(hold.cutoff)
                    val newEdit = edited.document.copy(grade = edited.document.grade.copy(exposure = 1f))
                    check(heldJob.isActive) {
                        "The held alias Open is inactive after the final receiver read"
                    }
                    aliasRemaining(hold.cutoff, "start same-ID named Save after the final receiver read")
                    val saved = ProjectStore.saveNamed(
                        fixture.storage, ProjectSaveIntent.Update(named.project), alias, newEdit,
                        ordinaryOriginalProof = proof
                    )
                    check(saved is ProjectSaveResult.Saved) { "The real same-ID named save failed: $saved" }
                    val latest = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                    assertEquals(saved.project, latest.project)
                    assertEquals(named.project.id, latest.project.id)
                    assertEquals(named.project.name, latest.project.name)
                    assertNotEquals(named.project.version, latest.project.version)
                    assertNull(ProjectStore.loadNamed(fixture.storage, named.project))
                    assertNull(latest.content.linkedWork)
                    assertEquals(alias, latest.content.image)
                    assertEquals(newEdit, latest.content.document)
                    assertEquals(proof, latest.content.ordinaryOriginalProof)
                    val newGeneration = requireNotNull(regularProjectPayloadFile(fixture.storage, name))
                    val newBytes = newGeneration.readBytes()
                    assertEquals(latest.project.version, NativeWorkFiles.digest(newBytes))
                    assertFalse("The successful save must publish a different named payload", record.contentEquals(newBytes))
                    assertHeldReceiver(hold.cutoff)
                    assertArrayEquals(originalBytes, fixture.read(alias))
                    assertArrayEquals(changedBytes, fixture.read(original))
                    assertArrayEquals(currentBytes, fixture.read(currentUri))
                    assertFalse("The original alias must be live until the verified cutover", heldJob.isCompleted)
                    hold.allowVerifiedRelease()

                    val refusalCutoff = aliasCutoff()
                    val title = hasText("Could not open the work", substring = false)
                    val stale = hasText("This saved project changed. Open it again. Your photo is unchanged.",
                        substring = false)
                    val dialog = isDialog() and hasAnyDescendant(title) and hasAnyDescendant(stale)
                    val refusalId = mountedAliasDialog(refusalCutoff,
                        "the stale named alias refusal in the receiving Activity", dialog)
                    hold.join(heldJob, refusalCutoff, "held stale alias Open retirement")
                    hold.throwReleaseExpiry()
                    assertHeldReceiver(refusalCutoff)
                    assertEquals(latest, ProjectStore.loadNamed(fixture.storage, name))
                    assertEquals(newGeneration, regularProjectPayloadFile(fixture.storage, name))
                    assertArrayEquals(newBytes, newGeneration.readBytes())
                    assertArrayEquals(originalBytes, fixture.read(alias))
                    assertArrayEquals(changedBytes, fixture.read(original))
                    assertArrayEquals(currentBytes, fixture.read(currentUri))
                    val matchedDialog = dialog and SemanticsMatcher("same focused stale named Open dialog") {
                        it.id == refusalId
                    }
                    compose.onNode(hasText("OK", substring = false) and isEnabled() and hasAnyAncestor(matchedDialog))
                        .assertIsDisplayed().performClick()
                    compose.onNode(matchedDialog).assertDoesNotExist()
                    awaitAliasCondition(refusalCutoff, "receiver focus after dismissing stale named Open") {
                        receiverWindowFailure(requireFocus = true)
                    }
                    assertHeldReceiver(refusalCutoff)
                    check(activeHold.compareAndSet(hold, null)) { "Unexpected alias hook owner before fresh Open" }
                    // The newer ordinary payload saved the already verified alias as its locator.
                    check(watchFresh.compareAndSet(false, true))
                    editor.openProject(name, restoredPhoto = true)
                    editor.waitText("Project restored")
                    val freshCutoff = aliasCutoff()
                    val freshDefault = NativeRegularViewport("LOOKS", 1f, 0f, 0f)
                    var firstFresh: AliasFreshReceipt? = null
                    awaitAliasCondition(freshCutoff, "fresh coherent Open of the newer ordinary named generation") {
                        val selectedJob = freshJob.get() ?: return@awaitAliasCondition "fresh publication job not captured"
                        var canvasId: Int? = null
                        var refusal = "fresh Open has no coherent Regular root"
                        val sample = observeReceiver(mounted = {
                            mountedViewportRefusal(freshDefault) { id ->
                                val leading = canvasId
                                if (leading != null && leading != id) "fresh mounted canvas changed during the catalog read"
                                else {
                                    canvasId = id
                                    null
                                }
                            }
                        }) { refusal = it } ?: return@awaitAliasCondition refusal
                        val fresh = requireNotNull(sample.root.state.regular)
                        val difference = when {
                            fresh.ownerId == receiver.ownerId -> "fresh Open has not mounted a new owner"
                            fresh.uri != alias -> "fresh Open did not use the saved verified alias"
                            fresh.savedRef != latest.project -> "fresh Open named version differs"
                            fresh.document != newEdit -> "fresh Open Current differs"
                            fresh.clean != newEdit -> "fresh Open clean recipe differs"
                            fresh.precision != null -> "fresh ordinary photo acquired a precision identity"
                            fresh.ordinaryOriginalProof != proof -> "fresh ordinary source proof differs"
                            fresh.history != EditHistory() -> "fresh named history is not empty"
                            fresh.viewport != null && fresh.viewport != freshDefault ->
                                "fresh durable viewport is not the default Looks view"
                            freshJob.get() !== selectedJob -> "fresh publication job changed during observation"
                            else -> null
                        }
                        if (difference != null) return@awaitAliasCondition difference
                        val current = AliasFreshReceipt(sample, requireNotNull(canvasId), selectedJob)
                        val first = firstFresh
                        if (first == null) {
                            firstFresh = current
                            return@awaitAliasCondition "one matching fresh Looks generation; awaiting confirmation"
                        }
                        check(sameFreshAliasReceipt(first, current)) {
                            "Fresh mounted canvas, publication job or coherent catalog/root generation changed"
                        }
                        null
                    }
                    val completedFresh = requireNotNull(firstFresh).job
                    check(freshJob.get() === completedFresh) { "Fresh Open publication job changed before retirement" }
                    hold.join(completedFresh, aliasCutoff(), "fresh named Open retirement")
                    safeToRetire = true
                    assertNull(receiverWindowFailure(requireFocus = true))
                    compose.onNodeWithText(needsOriginal, substring = false).assertDoesNotExist()
                    assertEquals(latest, ProjectStore.loadNamed(fixture.storage, name))
                    assertEquals(newGeneration, regularProjectPayloadFile(fixture.storage, name))
                    assertArrayEquals(newBytes, newGeneration.readBytes())
                    assertArrayEquals(originalBytes, fixture.read(alias))
                    assertArrayEquals(changedBytes, fixture.read(original))
                    assertArrayEquals(currentBytes, fixture.read(currentUri))
                } catch (problem: Throwable) {
                    attemptFailure = problem
                    throw problem
                } finally {
                    if (!safeToRetire) {
                        // A late hook must still see rejection. Keep the invocation's sources if its job is unknown.
                        hold.abort()
                        val observedJob = if (watchFresh.get()) freshJob.get() else hold.enteredJob.get()
                        val releaseFailure = hold.recordedReleaseExpiry()
                        val firstFailure = attemptFailure
                        if (releaseFailure != null && firstFailure != null && firstFailure !== releaseFailure &&
                            firstFailure.cause !== releaseFailure) firstFailure.addSuppressed(releaseFailure)
                        if (observedJob == null) firstFailure?.addSuppressed(IllegalStateException(
                            "failure cleanup has no captured selected Open job; inputs retained"))
                        observedJob?.let { job ->
                            try {
                                hold.join(job, aliasCutoff(), "failure cleanup selected Open retirement")
                                safeToRetire = true
                            } catch (cleanup: Throwable) {
                                val originalFailure = attemptFailure
                                if (originalFailure == null) throw cleanup
                                if (originalFailure !== cleanup) originalFailure.addSuppressed(cleanup)
                            }
                        }
                    }
                }
            }
        } catch (problem: Throwable) {
            primaryFailure = problem
            throw problem
        } finally {
            if (safeToRetire) {
                try {
                    fixture.close()
                } catch (cleanup: Throwable) {
                    val originalFailure = primaryFailure
                    if (originalFailure == null) throw cleanup
                    if (originalFailure !== cleanup) originalFailure.addSuppressed(cleanup)
                }
            }
        }
    }

    private data class AliasReceiverReceipt(
        val catalog: NativeWorkCatalog,
        val rawCatalog: ByteArray,
        val root: NativeWorkLoaded
    )

    private data class AliasFreshReceipt(val durable: AliasReceiverReceipt, val canvasId: Int, val job: Job)

    private fun sameFreshAliasReceipt(first: AliasFreshReceipt, latest: AliasFreshReceipt): Boolean =
        first.canvasId == latest.canvasId && first.job === latest.job &&
            first.durable.catalog == latest.durable.catalog &&
            first.durable.rawCatalog.contentEquals(latest.durable.rawCatalog) &&
            first.durable.root == latest.durable.root

    private fun aliasActivity(context: Context): MainActivity? =
        generateSequence(context) { current ->
            (current as? ContextWrapper)?.baseContext?.takeUnless { it === current }
        }.filterIsInstance<MainActivity>().firstOrNull()

    private fun aliasCutoff(): Long = SystemClock.elapsedRealtime() + 15_000L

    private fun aliasRemaining(cutoff: Long, phase: String): Long =
        (cutoff - SystemClock.elapsedRealtime()).also {
            check(it > 0L) { "Timed out during $phase" }
        }

    private fun awaitAliasRegular(editor: RegularDngEditor, phase: String,
        observe: (NativeRegularState) -> String?): NativeRegularState {
        val cutoff = aliasCutoff()
        var first = "no active Regular sample"
        var last = first
        try {
            val result = editor.awaitRegular { state ->
                val refusal = observe(state)
                if (refusal != null) {
                    if (first == "no active Regular sample") first = refusal
                    last = refusal
                }
                check(SystemClock.elapsedRealtime() < cutoff) { "$phase expired; first=$first; last=$last" }
                refusal == null
            }
            aliasRemaining(cutoff, phase)
            return result
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("$phase did not settle; first=$first; last=$last", timeout)
        }
    }

    private fun awaitAliasCondition(cutoff: Long, phase: String, observe: () -> String?) {
        var first = "no observation"
        var last = "no observation"
        try {
            compose.waitUntil(phase, aliasRemaining(cutoff, phase)) {
                val refusal = observe()
                if (refusal != null) {
                    if (first == "no observation") first = refusal
                    last = refusal
                }
                check(SystemClock.elapsedRealtime() < cutoff) { "$phase expired; first=$first; last=$last" }
                refusal == null
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("$phase did not settle; first=$first; last=$last", timeout)
        }
    }

    private class AliasWaitExpiry(message: String) : AssertionError(message)

    private suspend fun <T : Any> awaitAliasSuspension(
        cutoff: Long, phase: String, observe: () -> String, wait: suspend () -> T
    ): T {
        currentCoroutineContext().ensureActive()
        val first = observe()
        val remaining = cutoff - SystemClock.elapsedRealtime()
        // Only this wait's own timeout becomes null. Outer cancellation must still propagate.
        val result = if (remaining > 0L) withTimeoutOrNull(remaining) { wait() } else null
        currentCoroutineContext().ensureActive()
        val latest = observe()
        currentCoroutineContext().ensureActive()
        if (result == null || SystemClock.elapsedRealtime() >= cutoff) {
            currentCoroutineContext().ensureActive()
            throw AliasWaitExpiry("$phase expired; remaining at entry=${remaining}ms; first=$first latest=$latest")
        }
        return result
    }

    private enum class AliasRelease { VERIFIED, DECLINED }

    private inner class OrdinaryAliasPublicationHold(val cutoff: Long) {
        val enteredJob = AtomicReference<Job?>()
        private val entered = CompletableDeferred<Job>()
        private val release = CompletableDeferred<AliasRelease>()
        private val decision = AtomicReference<AliasRelease?>()
        private val releaseExpiry = AtomicReference<AliasWaitExpiry?>()

        private fun jobState(job: Job?): String = if (job == null) "no captured job"
            else "active=${job.isActive} cancelled=${job.isCancelled} completed=${job.isCompleted}"

        suspend fun pause() {
            val job = checkNotNull(currentCoroutineContext()[Job])
            check(enteredJob.compareAndSet(null, job)) { "More than one ordinary Open reached the alias hold" }
            check(entered.complete(job))
            val answer = try {
                awaitAliasSuspension(cutoff, "held ordinary alias release", {
                    "decision=${decision.get() ?: "none"} delivered=${release.isCompleted} ${jobState(job)}"
                }) { release.await() }
            } catch (expiry: AliasWaitExpiry) {
                currentCoroutineContext().ensureActive()
                releaseExpiry.compareAndSet(null, expiry)
                throw CancellationException("Held ordinary alias release expired before publication").apply {
                    initCause(expiry)
                }
            }
            if (answer == AliasRelease.DECLINED)
                throw CancellationException("Ordinary alias proof explicitly declined publication")
        }

        fun awaitEntry(): Job = runBlocking {
            val job = awaitAliasSuspension(cutoff, "verified alias prepublication entry", {
                "entry signaled=${entered.isCompleted} ${jobState(enteredJob.get())}"
            }) { entered.await() }
            throwReleaseExpiry()
            check(job === enteredJob.get() && job.isActive) {
                "Prepublication entry did not return the exact active job; ${jobState(job)}"
            }
            job
        }

        fun allowVerifiedRelease() {
            throwReleaseExpiry()
            aliasRemaining(cutoff, "allow the exact held alias to reach publication")
            check(decision.compareAndSet(null, AliasRelease.VERIFIED)) { "Ordinary alias release was already decided" }
            check(release.complete(AliasRelease.VERIFIED))
        }

        fun abort() {
            if (decision.compareAndSet(null, AliasRelease.DECLINED)) release.complete(AliasRelease.DECLINED)
        }

        fun recordedReleaseExpiry(): AliasWaitExpiry? = releaseExpiry.get()

        fun throwReleaseExpiry() {
            recordedReleaseExpiry()?.let { throw it }
        }

        fun join(job: Job, cutoff: Long, phase: String) = runBlocking {
            awaitAliasSuspension(cutoff, phase, { jobState(job) }) { job.join() }
            check(job.isCompleted) { "$phase did not complete the chosen job" }
        }
    }

    @Test fun savingVerifiedOrdinaryAliasPublishesTheLocatorForColdNamedReopen() {
        val name = "Saved original alias"
        val originalBytes = imageBytes(7, 5) { bitmap ->
            for (y in 0 until bitmap.height) {
                for (x in 0 until bitmap.width) {
                    bitmap.setPixel(x, y, if (x < 3) Color.RED else Color.GREEN)
                }
            }
        }
        val changedBytes = raster(Color.WHITE)
        val receivingBytes = raster(Color.BLUE)
        val expectedEdit = EditDocument(mirrored = true)
        val proof = ProMaskSourceRef(
            NativeWorkFiles.digest(originalBytes), originalBytes.size.toLong(), ProPixelSize(7, 5)
        )
        val sentinel = byteArrayOf(13, 27, 45)

        RegularDngWorkspace(context).use { fixture ->
            val original = fixture.png("resave-alias-old-source", originalBytes)
            val alias = fixture.png("resave-alias-verified-source", originalBytes)
            val receiving = fixture.png("resave-alias-receiving", receivingBytes)
            val output = fixture.png("resave-alias-out", sentinel)
            assertNotEquals(original, alias)
            assertTrue(ProjectStore.saveNamed(
                fixture.storage, ProjectSaveIntent.Create(name), original, expectedEdit,
                ordinaryOriginalProof = proof
            ) is ProjectSaveResult.Saved)
            val before = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
            assertEquals(name, before.project.name)
            assertEquals(original, before.content.image)
            assertEquals(proof, before.content.ordinaryOriginalProof)
            assertEquals(expectedEdit, before.content.document)

            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(receiving)
                val previous = editor.awaitRegular { it.uri == receiving }
                replace(original, changedBytes)
                assertArrayEquals(changedBytes, fixture.read(original))
                editor.openProject(name, restoredPhoto = true)
                editor.waitText("Saved project needs its original photo")
                assertEquals(previous, editor.awaitRegular { it.ownerId == previous.ownerId })
                editor.chooseNamedProjectOriginal(alias)
                editor.waitText("Original relinked. Saved project opened.")

                val verified = editor.awaitRegular {
                    it.ownerId != previous.ownerId && it.uri == alias &&
                        it.savedRef == before.project && it.document == expectedEdit
                }
                assertEquals(expectedEdit, verified.clean)
                assertEquals(before, ProjectStore.loadNamed(fixture.storage, name))

                editor.openMountedPhotoOption("Save project")
                editor.waitText("Project saved on your phone")
                val updated = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(before.project.id, updated.project.id)
                assertEquals(name, updated.project.name)
                assertNotEquals(before.project.version, updated.project.version)
                assertEquals(alias, updated.content.image)
                assertEquals(proof, updated.content.ordinaryOriginalProof)
                assertEquals(expectedEdit, updated.content.document)
                val record = requireNotNull(regularProjectPayloadFile(fixture.storage, name))
                assertEquals(NativeWorkFiles.digest(record.readBytes()), updated.project.version)
                saved = editor.awaitRegular {
                    it.ownerId == verified.ownerId && it.uri == alias &&
                        it.savedRef == updated.project && it.clean == expectedEdit
                }
                assertEquals(expectedEdit, saved.document)
                assertEquals(verified.history, saved.history)
            }

            fixture.withEditor(compose) { editor ->
                editor.openProject(name, restoredPhoto = true)
                editor.waitText("Project restored")
                val reopened = editor.awaitRegular {
                    it.ownerId != saved.ownerId && it.uri == alias &&
                        it.savedRef == saved.savedRef && it.document == expectedEdit
                }
                compose.onNodeWithText("Saved project needs its original photo", substring = false)
                    .assertDoesNotExist()
                assertNull(reopened.precision)
                assertEquals(expectedEdit, reopened.clean)
                editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 7 × 5", substring = true)
                val png = fixture.read(output)
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
                try {
                    assertEquals(7 to 5, bitmap.width to bitmap.height)
                    assertEquals(Color.GREEN, bitmap.getPixel(1, 2))
                    assertEquals(Color.RED, bitmap.getPixel(5, 2))
                } finally {
                    bitmap.recycle()
                }
                assertArrayEquals(originalBytes, fixture.read(alias))
                assertArrayEquals(changedBytes, fixture.read(original))
                assertArrayEquals(receivingBytes, fixture.read(receiving))
            }
        }
    }

    @Test fun assignedPngPackagesKeepExactSourceAndProfileAcrossBothTransferModes() {
        // Independently encoded one-pixel RGBA16 sample. Remove only its complete sRGB chunk.
        val tagged = ("89504e470d0a1a0a0000000d49484452000000010000000110060000004f8518ca" +
            "000000017352474200aece1ce900000014494441547801010900f6ff0080000001ffff80010c080301" +
            "0571631c0000000049454e44ae426082").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val original = tagged.copyOfRange(0, 33) + tagged.copyOfRange(46, tagged.size)
        val inspected = RegularPrecisionSource.openForPicker(original.inputStream())
            as RegularPrecisionSource.OpenResult.AssignmentRequired
        val fingerprint = RegularPortablePhotoFile.Fingerprint(inspected.identity.sha256, inspected.identity.byteLength)
        val neutral = EditDocument()
        val edited = neutral.copy(grade = neutral.grade.copy(exposure = .5f))
        val legacy = RegularPortablePhotoRecipe(edited, neutral, EditHistory(undo = listOf(neutral)),
            RegularPrecisionFormat.PNG16, 1, 1)
        val legacyBytes = legacy.encode {}
        DataInputStream(legacyBytes.inputStream()).use {
            assertEquals("PNG16", it.readUTF())
            assertEquals(1, it.readInt())
            assertEquals(1, it.readInt())
        }
        assertEquals(legacy, RegularPortablePhotoRecipe.decode(legacyBytes) {})

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("assigned-png-original", original)
            val changedData = ("00000014494441547801010900f6ff0080010001ffff80010c0f030258b9fbe3" +
                "0000000049454e44ae426082").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val replacement = original.copyOfRange(0, 33) + changedData
            assertEquals(original.size, replacement.size)
            val wrong = fixture.png("assigned-png-different", replacement)
            val taggedSource = fixture.png("assigned-png-tagged", tagged)
            val taggedFingerprint = RegularPortablePhotoFile.Fingerprint(NativeWorkFiles.digest(tagged), tagged.size.toLong())

            for ((withOriginal, choice) in listOf(true to RegularWorkingProfile.SRGB, false to RegularWorkingProfile.DISPLAY_P3)) {
                val recipe = legacy.copy(assignedSourceProfile = choice)
                val assigned = inspected.assign(choice)
                val encoded = recipe.encode {}
                DataInputStream(encoded.inputStream()).use {
                    assertEquals("PNG16_ASSIGNED_V1", it.readUTF())
                    assertEquals(choice.token, it.readUTF())
                }
                assertEquals(recipe, RegularPortablePhotoRecipe.decode(encoded) {})
                val unsupported = encoded.copyOf()
                unsupported[4 + "PNG16_ASSIGNED_V1".length] = 'X'.code.toByte()
                assertThrows(IOException::class.java) { RegularPortablePhotoRecipe.decode(unsupported) {} }
                assertThrows(IllegalArgumentException::class.java) {
                    recipe.copy(precisionFormat = RegularPrecisionFormat.DNG)
                }
                val mislabeled = recipe.copy(precisionFormat = RegularPrecisionFormat.TIFF16)
                assertThrows(IOException::class.java) {
                    RegularPortablePhotoFile.create(
                        fixture.storage, source, mislabeled, fingerprint, withOriginal
                    ) {}.close()
                }
                assertThrows(IOException::class.java) {
                    RegularPortablePhotoFile.create(
                        fixture.storage, taggedSource, recipe, taggedFingerprint, withOriginal
                    ) {}.close()
                }
                assertThrows(IOException::class.java) {
                    RegularPortablePhotoFile.create(
                        fixture.storage, wrong, recipe, fingerprint, withOriginal
                    ) {}.close()
                }

                val archive = fixture.photoPackage(if (withOriginal) "assigned-embedded" else "assigned-linked")
                RegularPortablePhotoFile.create(fixture.storage, source, recipe, fingerprint, withOriginal) {}.use {
                    it.write(fixture.storage, archive) {}
                }
                val restored = if (withOriginal) {
                    RegularPortablePhotoFile.open(fixture.storage, archive) {}
                } else {
                    val needsOriginal = assertThrows(RegularPortablePhotoFile.LinkedOriginalRequired::class.java) {
                        RegularPortablePhotoFile.open(fixture.storage, archive) {}
                    }
                    assertEquals(fingerprint, needsOriginal.link.original)
                    assertEquals(NativeWorkFiles.digest(encoded), needsOriginal.link.recipeSha)
                    assertThrows(RegularPortablePhotoFile.LinkedOriginalMismatch::class.java) {
                        RegularPortablePhotoFile.openLinked(fixture.storage, archive, wrong, needsOriginal.link) {}.close()
                    }
                    RegularPortablePhotoFile.openLinked(fixture.storage, archive, source, needsOriginal.link) {}
                }
                restored.use {
                    assertEquals(recipe, it.recipe)
                    assertEquals(assigned, it.precision)
                    assertNotEquals(source, it.uri)
                    assertArrayEquals(original, fixture.read(it.uri))
                    assertEquals(assigned, it.recipe.nativeState("receiver", it.uri, 1, it.precision).precision)
                }
            }
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(tagged, fixture.read(taggedSource))
        }

        val forged = ByteArrayOutputStream().also { bytes ->
            val recipe = legacy.copy(assignedSourceProfile = RegularWorkingProfile.SRGB).encode {}
            DataOutputStream(bytes).use { packageBytes ->
                packageBytes.write("GZREGULAR-PHOTO-1\n".toByteArray(Charsets.US_ASCII))
                packageBytes.writeInt(recipe.size)
                packageBytes.write(NativeWorkFiles.digest(recipe).toByteArray(Charsets.US_ASCII))
                packageBytes.write(recipe)
                packageBytes.writeLong(tagged.size.toLong())
                packageBytes.write(NativeWorkFiles.digest(tagged).toByteArray(Charsets.US_ASCII))
                packageBytes.write(tagged)
            }
        }.toByteArray()
        assertThrows(IOException::class.java) {
            RegularPortablePhotoFile.open(context, forged.inputStream()) {}.close()
        }
    }

    @Test fun missingPortableHistoryFontKeepsCurrentWorkUntilTheExactFontIsVerified() {
        val original = imageBytes(64, 64) { it.eraseColor(Color.WHITE) }
        val priorBytes = raster(Color.BLUE)
        val retained = arrayListOf<Uri>()
        val text = TextOverlay(content = "سلام", font = TextFont.SERIF)
        val document = EditDocument().let { it.copy(creative = it.creative.copy(text = listOf(text))) }
        val arabic = TextFont.NOTO_NASKH_ARABIC_2_021
        val devanagari = TextFont.NOTO_SANS_DEVANAGARI_2_007
        fun bundledDocument(font: TextFont, bold: Boolean, italic: Boolean): EditDocument = document.copy(
            creative = document.creative.copy(text = listOf(
                text.copy(content = if (font == devanagari) "ईँ क्षि" else text.content,
                    font = font, bold = bold, italic = italic)
            ))
        )
        val reset = bundledDocument(arabic, bold = false, italic = true)
        val history = EditHistory(
            undo = listOf(bundledDocument(arabic, bold = true, italic = false),
                bundledDocument(devanagari, bold = true, italic = false)),
            redo = listOf(bundledDocument(arabic, bold = true, italic = true))
        )
        val expectedStyles = listOf(
            Triple(arabic, false, true), Triple(arabic, true, false),
            Triple(devanagari, true, false), Triple(arabic, true, true)
        )
        val recipe = RegularPortablePhotoRecipe(document, reset, history, null, 64, 64)
        try {
            RegularDngWorkspace(context).use { sending ->
                val source = sending.png("font-original", original)
                val archive = sending.photoPackage("font-history")
                val exact = RegularPortablePhotoFile.Fingerprint(NativeWorkFiles.digest(original), original.size.toLong())
                RegularPortablePhotoFile.create(sending.storage, source, recipe, exact) {}.use {
                    it.write(sending.storage, archive) {}
                }
                val archiveBytes = sending.read(archive)
                RegularDngWorkspace(context).use { receiving ->
                    val prior = receiving.png("protected-photo", priorBytes)
                    val priorEdit = EditDocument(grade = Grade(exposure = .35f))
                    val project = "Protected photo"
                    assertTrue(ProjectStore.save(receiving.storage, project, prior, priorEdit))
                    val unavailable = AtomicReference<TextFont?>(arabic)
                    val checkedStyles = CopyOnWriteArrayList<Triple<TextFont, Boolean, Boolean>>()
                    receiving.withEditor(compose, verifyPhotoPackageFont = { font, bold, italic ->
                        checkedStyles += Triple(font, bold, italic)
                        if (unavailable.get() == font) throw IOException("The fixture's bundled font is unavailable.")
                        RegularBundledTypeface.verify(font, bold, italic)
                    }) { editor ->
                        editor.openProject(project)
                        val current = editor.awaitRegular { it.uri == prior && it.document == priorEdit }
                        editor.openPhotoPackage(archive)
                        editor.waitText("Noto Naskh Arabic 2.021 could not be verified", substring = true)
                        editor.waitText("Your current edits are unchanged.", substring = true)
                        assertEquals(expectedStyles.take(1), checkedStyles.toList())
                        assertEquals(current, editor.awaitRegular { it.uri == prior })
                        assertArrayEquals(priorBytes, receiving.read(prior))

                        checkedStyles.clear()
                        unavailable.set(devanagari)
                        editor.openPhotoPackage(archive)
                        editor.waitText("Noto Sans Devanagari 2.007 could not be verified", substring = true)
                        assertEquals(expectedStyles.take(3), checkedStyles.toList())
                        assertEquals(current, editor.awaitRegular { it.uri == prior })
                        assertArrayEquals(priorBytes, receiving.read(prior))

                        checkedStyles.clear()
                        unavailable.set(null)
                        editor.openPhotoPackage(archive)
                        awaitPackageOpened()
                        val imported = editor.awaitRegular {
                            it.uri.authority == context.packageName + ".nativework" && it.document == document
                        }
                        retained += imported.uri
                        assertNotEquals(current.ownerId, imported.ownerId)
                        assertEquals(TextFont.SERIF, imported.document.creative.text.single().font)
                        assertEquals(reset, imported.reset)
                        assertEquals(history, imported.history)
                        assertEquals(expectedStyles, checkedStyles.toList())
                        assertArrayEquals(original, receiving.read(imported.uri))
                        assertArrayEquals(priorBytes, receiving.read(prior))
                        assertArrayEquals(archiveBytes, sending.read(archive))
                        assertEquals(priorEdit, ProjectStore.loadNamed(receiving.storage, project)?.content?.document)
                    }
                }
            }
        } finally {
            retained.forEach(::removeFixtureSource)
        }
    }

    @Test fun unavailableArtworkInInactiveHistoryCannotBeWrittenAsPortableWork() {
        val installed = RegularStickerLibrary.load(context).entries.first()
        val broken = StickerOverlay(UUID.randomUUID(), installed.ref, "0".repeat(64))
        val photo = EditDocument()
        val damagedHistory = photo.copy(creative = photo.creative.copy(stickers = listOf(broken)))
        val invalid = RegularPortablePhotoRecipe(photo, photo, EditHistory(undo = listOf(damagedHistory)), null, 7, 5)
        assertThrows(IOException::class.java) { invalid.validateBundledArtwork(context) {} }
        val healthy = damagedHistory.copy(creative = damagedHistory.creative.copy(
            stickers = listOf(broken.copy(artworkSha256 = installed.sha256))))
        RegularPortablePhotoRecipe(photo, photo, EditHistory(undo = listOf(healthy)), null, 7, 5)
            .validateBundledArtwork(context) {}
        val unknown = Uri.parse("content://" + context.packageName + ".nativework/unknown/original.photo")
        assertThrows(IllegalArgumentException::class.java) { NativeWorkFiles(context).derivativeSha(unknown) }
    }

    @Test fun packagedCustomArtworkStaysPrivateUntilOpenAndExportsExactPixelsAfterTheOriginalIsRemoved() {
        val retained = arrayListOf<Uri>()
        val original = imageBytes(64, 64) { it.eraseColor(Color.WHITE) }
        val sticker = imageBytes(24, 24) { image ->
            Canvas(image).drawRect(2f, 2f, 11f, 11f, Paint().apply { color = Color.RED })
        }
        try {
            RegularDngWorkspace(context).use { source ->
                val photo = source.png("exact-artwork-photo", original)
                val stickerUri = source.png("exact-artwork-sticker", sticker)
                val archive = source.photoPackage("with-artwork")
                val custom = RegularCustomStickerStore(source.storage)
                val choice = custom.prepare(stickerUri) {}.use { prepared ->
                    custom.retain(prepared) {}
                    custom.show(prepared)
                }
                val layer = StickerOverlay(UUID.randomUUID(), choice.ref, choice.sha256, width = .5f, height = .5f)
                val baseline = EditDocument()
                val document = baseline.copy(creative = baseline.creative.copy(stickers = listOf(layer)))
                assertTrue(ProjectStore.save(source.storage, "Artwork original", photo, document))
                source.withEditor(compose) { editor ->
                    editor.openProject("Artwork original")
                    val owner = editor.awaitRegular { it.document == document && it.uri == photo }
                    editor.sendPhotoPackage(archive)
                    editor.waitText("Photo package saved")
                    assertEquals(owner, editor.awaitRegular { it.ownerId == owner.ownerId })
                }
                val archiveBytes = source.read(archive)
                assertArrayEquals("GZREGULAR-PHOTO-2\n".toByteArray(Charsets.US_ASCII),
                    archiveBytes.copyOfRange(0, "GZREGULAR-PHOTO-2\n".length))
                val invalidArt = source.photoPackage("damaged-artwork", archiveBytes.copyOf().also {
                    it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
                })
                source.removeOwned(photo)
                source.removeOwned(stickerUri)
                RegularDngWorkspace(context).use { receiver ->
                    val store = RegularCustomStickerStore(receiver.storage)
                    assertThrows(IOException::class.java) { store.bitmap(choice.ref, choice.sha256, false) {} }
                    RegularPortablePhotoFile.open(receiver.storage, archive) {}.use { staged ->
                        assertArrayEquals(original, receiver.read(staged.uri))
                        val peek = requireNotNull(staged.previewStickers(receiver.storage))
                            .verifyAndRead(layer) {}
                        assertEquals(Color.RED, peek.getPixel(4, 4))
                        assertEquals(Color.TRANSPARENT, peek.getPixel(20, 20))
                        staged.prepareAdoption()
                        val folder = File(receiver.storage.applicationContext.filesDir,
                            "regular-package-sources-v1/${staged.uri.pathSegments[1]}")
                        assertTrue(File(folder, "artwork.ready").isFile)
                        assertFalse(File(folder, "artwork.accepted").exists())
                        assertThrows(IOException::class.java) { store.bitmap(choice.ref, choice.sha256, false) {} }
                    }
                    val png = receiver.png("artwork-output", byteArrayOf(11, 29, 45))
                    receiver.withEditor(compose) { editor ->
                        editor.openPhotoPackage(invalidArt)
                        editor.waitText("This photo package could not be opened", substring = true)
                        assertThrows(IOException::class.java) { store.bitmap(choice.ref, choice.sha256, false) {} }
                        editor.openPhotoPackage(archive)
                        awaitPackageOpened()
                        val imported = editor.awaitRegular { it.document == document }
                        retained += imported.uri
                        assertArrayEquals(original, receiver.read(imported.uri))
                        assertTrue(store.list().isEmpty())
                        assertEquals(Color.RED, store.bitmap(choice.ref, choice.sha256, false) {}.getPixel(4, 4))
                        val folder = File(receiver.storage.applicationContext.filesDir,
                            "regular-package-sources-v1/${imported.uri.pathSegments[1]}")
                        val marker = File(folder, "artwork.accepted")
                        assertTrue(marker.isFile)
                        val storage = receiver.storage.applicationContext
                        val alias = FileProvider.getUriForFile(storage, storage.packageName + ".nativework", marker)
                            .buildUpon().appendQueryParameter("fixture", "unrelated-private-marker").build()
                        assertArrayEquals(byteArrayOf(), receiver.read(alias))
                        editor.sendPhotoPackage(alias)
                        editor.waitText("Photo package could not be saved")
                        assertArrayEquals(byteArrayOf(), receiver.read(alias))
                        val repackaged = receiver.photoPackage("repackaged-artwork")
                        editor.sendPhotoPackage(repackaged, retry = true)
                        editor.waitText("Photo package saved")
                        assertArrayEquals(archiveBytes, receiver.read(repackaged))
                        editor.saveProject("Retained artwork")
                    }
                    val folder = File(receiver.storage.applicationContext.filesDir,
                        "regular-package-sources-v1/${retained.single().pathSegments[1]}")
                    val accepted = File(folder, "artwork.accepted")
                    val ready = File(folder, "artwork.ready")
                    // Simulate an interruption after the durable owner CAS and before promotion.
                    assertTrue(accepted.renameTo(ready))
                    assertThrows(IOException::class.java) { store.bitmap(choice.ref, choice.sha256, false) {} }
                    receiver.withEditor(compose) { editor ->
                        editor.openProject("Retained artwork")
                        val named = editor.awaitRegular { it.savedRef?.name == "Retained artwork" }
                        assertEquals(document, named.document)
                        assertTrue(accepted.isFile)
                        assertFalse(ready.exists())
                        editor.sendOrdinaryPng(png) {}
                        editor.waitText("Saved 64 × 64", substring = true)
                        val pixels = receiver.read(png)
                        val image = requireNotNull(BitmapFactory.decodeByteArray(pixels, 0, pixels.size))
                        try {
                            assertEquals(64 to 64, image.width to image.height)
                            assertEquals(Color.RED, image.getPixel(25, 25))
                            assertEquals(Color.WHITE, image.getPixel(42, 42))
                        } finally { image.recycle() }
                        assertArrayEquals(archiveBytes, source.read(archive))
                    }
                }
            }
        } finally {
            retained.forEach(::removeFixtureSource)
        }
    }

    @Test fun linkedDngPackageRequiresTheExactOriginalAndKeepsTheReceivingPhotoUntilVerification() {
        val sensor = RegularDngTestBytes.supported()
        val retained = arrayListOf<Uri>()
        try {
            RegularDngWorkspace(context).use { sending ->
                val original = sending.sensor("linked-dng", sensor)
                val archive = sending.photoPackage("without-original")
                val later = sending.photoPackage("later-recipe")
                lateinit var captured: NativeRegularState
                sending.withEditor(compose) { editor ->
                    editor.openDng(original)
                    editor.awaitRegular { it.uri == original }
                    editor.setExposure(-1f, "-1.00")
                    captured = editor.awaitRegular { it.document.grade.exposure == -1f }
                    editor.sendPhotoPackage(archive, withOriginal = false)
                    editor.waitText("Photo package saved")
                    editor.setExposure(-2f, "-2.00")
                    editor.awaitRegular { it.document.grade.exposure == -2f }
                    editor.sendPhotoPackage(later, withOriginal = false)
                    editor.waitText("Photo package saved")
                    assertArrayEquals(sensor, sending.read(original))
                }
                val archiveBytes = sending.read(archive)
                val laterBytes = sending.read(later)
                val header = "GZREGULAR-PHOTO-3\n".toByteArray(Charsets.US_ASCII)
                assertArrayEquals(header, archiveBytes.copyOfRange(0, header.size))
                assertFalse(archiveBytes.toString(Charsets.ISO_8859_1).contains(sensor.toString(Charsets.ISO_8859_1)))
                assertFalse(archiveBytes.toString(Charsets.UTF_8).contains(original.toString()))
                assertFalse(archiveBytes.contentEquals(laterBytes))
                sending.removeOwned(original)

                RegularDngWorkspace(context).use { receiving ->
                    val prior = receiving.png("linked-prior", raster(Color.BLUE))
                    val wrong = receiving.sensor("wrong-sensor", sensor.copyOf().also {
                        it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
                    })
                    val recovered = receiving.sensor("copied-exact-sensor", sensor)
                    val destination = receiving.png("linked-native-output", byteArrayOf(7, 16, 31))
                    lateinit var mounted: NativeRegularState
                    receiving.withEditor(compose) { editor ->
                        editor.openOrdinary(prior)
                        val previous = editor.awaitRegular { it.uri == prior }
                        editor.openPhotoPackage(archive)
                        editor.waitText("Original photo needed")
                        editor.choosePackageOriginal(null)
                        editor.waitText("Original photo needed")
                        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
                        assertEquals(previous, editor.awaitRegular { it.uri == prior })

                        editor.openPhotoPackage(archive)
                        editor.waitText("Original photo needed")
                        replace(archive, laterBytes)
                        editor.choosePackageOriginal(recovered)
                        editor.waitText("The photo package changed. Open it again.", substring = true)
                        assertEquals(previous, editor.awaitRegular { it.uri == prior })
                        replace(archive, archiveBytes)

                        editor.openPhotoPackage(archive)
                        editor.waitText("Original photo needed")
                        editor.choosePackageOriginal(wrong)
                        editor.waitText("That file does not match this photo package's original.")
                        assertEquals(previous, editor.awaitRegular { it.uri == prior })
                        editor.choosePackageOriginal(recovered)
                        awaitPackageOpened()
                        mounted = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.DNG &&
                            it.document == captured.document }
                        retained += mounted.uri
                        assertNotEquals(recovered, mounted.uri)
                        assertNotEquals(captured.ownerId, mounted.ownerId)
                        assertEquals(captured.precision, mounted.precision)
                        assertEquals(captured.history, mounted.history)
                        assertEquals(captured.reset, mounted.reset)
                        assertArrayEquals(sensor, receiving.read(mounted.uri))
                        receiving.removeOwned(recovered)
                        editor.saveProject("Linked camera original")
                    }
                    receiving.withEditor(compose) { editor ->
                        editor.awaitRecreatedPrecisionPhoto()
                        editor.openProject("Linked camera original", restoredPhoto = true)
                        val reopened = editor.awaitRegular { it.savedRef?.name == "Linked camera original" }
                        assertEquals(mounted.uri, reopened.uri)
                        assertEquals(captured.document, reopened.document)
                        assertArrayEquals(sensor, receiving.read(reopened.uri))
                        // The named publication is durable before the editor releases its open lease.
                        val readyHeader = hasContentDescription("Choose editing workspace", substring = false) and isEnabled()
                        compose.waitUntil(15_000) {
                            compose.onAllNodesWithText("Open project", substring = false).fetchSemanticsNodes().isEmpty() &&
                                compose.onAllNodes(readyHeader).fetchSemanticsNodes().isNotEmpty()
                        }
                        editor.openMountedPhotoOption("Export image…")
                        editor.deliverPngExport(destination) {}
                        editor.waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                        RegularDngTestBytes.assertNativePngAtMinusOneEv(receiving.read(destination))
                        assertArrayEquals(archiveBytes, sending.read(archive))
                        assertArrayEquals(laterBytes, sending.read(later))
                    }
                }
            }
        } finally {
            retained.forEach(::removeFixtureSource)
        }
    }

    @Test fun linkedDngPackageCanBeReopenedAfterItsArchiveDisappearsDuringRelink() {
        val sensor = RegularDngTestBytes.supported()
        val name = "Recovered linked DNG"
        val priorBytes = raster(Color.BLUE)
        var ownedSource: Uri? = null
        try {
            RegularDngWorkspace(context).use { sending ->
                val original = sending.sensor("relink-sender-dng", sensor)
                val missingArchive = sending.photoPackage("relink-first-archive")
                lateinit var exported: NativeRegularState
                sending.withEditor(compose) { editor ->
                    editor.openDng(original)
                    editor.awaitRegular { it.uri == original && it.precisionFormat == RegularPrecisionFormat.DNG }
                    editor.setExposure(-1f, "-1.00")
                    exported = editor.awaitRegular { it.uri == original && it.document.grade.exposure == -1f }
                    editor.sendPhotoPackage(missingArchive, withOriginal = false)
                    editor.waitText("Photo package saved")
                    assertArrayEquals(sensor, sending.read(original))
                }
                val archiveBytes = sending.read(missingArchive)
                val intactArchive = sending.photoPackage("relink-intact-archive", archiveBytes)

                RegularDngWorkspace(context).use { receiving ->
                    val prior = receiving.png("relink-current-photo", priorBytes)
                    val exactOriginal = receiving.sensor("relink-receiver-dng", sensor)
                    assertNotEquals(original, exactOriginal)
                    assertNotEquals(missingArchive, intactArchive)
                    sending.removeOwned(original)
                    lateinit var named: NativeRegularState

                    receiving.withEditor(compose) { editor ->
                        editor.openOrdinary(prior)
                        editor.awaitRegular { it.uri == prior }
                        val readyHeader = hasContentDescription("Choose editing workspace", substring = false) and isEnabled()
                        compose.waitUntil(15_000) { compose.onAllNodes(readyHeader).fetchSemanticsNodes().isNotEmpty() }
                        val priorName = "Current relink project"
                        editor.saveProject(priorName)
                        val previous = editor.awaitRegular { it.uri == prior && it.savedRef?.name == priorName }
                        editor.openPhotoPackage(missingArchive)
                        editor.waitText("Original photo needed")
                        sending.removeOwned(missingArchive)
                        editor.choosePackageOriginal(exactOriginal)
                        editor.waitText("The linked photo package is unavailable. Open the package again from Photo packages.",
                            substring = true)
                        assertEquals(previous, editor.awaitRegular { it.uri == prior })
                        assertArrayEquals(priorBytes, receiving.read(prior))
                        assertArrayEquals(sensor, receiving.read(exactOriginal))

                        editor.openPhotoPackage(intactArchive)
                        editor.waitText("Original photo needed")
                        editor.choosePackageOriginal(exactOriginal)
                        awaitPackageOpened()
                        val accepted = editor.awaitRegular {
                            it.precisionFormat == RegularPrecisionFormat.DNG && it.document == exported.document
                        }
                        ownedSource = accepted.uri
                        assertNotEquals(previous.ownerId, accepted.ownerId)
                        assertNotEquals(exported.ownerId, accepted.ownerId)
                        assertNotEquals(exactOriginal, accepted.uri)
                        assertEquals(exported.precision, accepted.precision)
                        assertEquals(exported.history, accepted.history)
                        assertArrayEquals(sensor, receiving.read(accepted.uri))
                        receiving.removeOwned(exactOriginal)
                        editor.saveProject(name)
                        named = editor.awaitRegular { it.ownerId == accepted.ownerId && it.savedRef?.name == name }
                    }
                    receiving.withEditor(compose) { editor ->
                        editor.awaitRecreatedPrecisionPhoto()
                        editor.openProject(name, restoredPhoto = true)
                        val reopened = editor.awaitRegular {
                            it.ownerId != named.ownerId && it.savedRef == named.savedRef
                        }
                        assertEquals(named.uri, reopened.uri)
                        assertEquals(named.precision, reopened.precision)
                        assertEquals(exported.document, reopened.document)
                        assertArrayEquals(sensor, receiving.read(reopened.uri))
                        assertArrayEquals(priorBytes, receiving.read(prior))
                        assertArrayEquals(archiveBytes, sending.read(intactArchive))
                    }
                }
            }
        } finally {
            ownedSource?.let(::removeFixtureSource)
        }
    }

    private fun imageBytes(width: Int, height: Int, paint: (Bitmap) -> Unit): ByteArray {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            paint(image)
            ByteArrayOutputStream().also { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
    }

    private fun awaitPackageOpened() {
        compose.waitUntil(20_000L) {
            for (reason in listOf("This photo package could not be opened", "Could not open photo",
                "Current work was kept", "Could not open the work")) {
                if (compose.onAllNodesWithText(reason, substring = true, useUnmergedTree = true)
                        .fetchSemanticsNodes().isNotEmpty()) {
                    fail("The actual photo package UI reported: " + reason)
                }
            }
            compose.onAllNodesWithText("Photo package opened", substring = false).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun raster(color: Int): ByteArray {
        val image = Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888)
        return try {
            image.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
    }

    private fun replace(uri: Uri, bytes: ByteArray) {
        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }

    private fun removeFixtureSource(uri: Uri) {
        val segments = uri.pathSegments
        check(uri.authority == context.packageName + ".nativework" && segments.size == 3 &&
            segments.first() == "regular-package-sources" && segments.last() == "original.photo")
        val id = UUID.fromString(segments[1]).toString()
        val folder = File(context.filesDir, "regular-package-sources-v1/$id")
        val files = requireNotNull(folder.listFiles())
        val names = files.map(File::getName).toSet()
        check(setOf("original.photo", "original.sha256").all { it in names })
        files.forEach { file ->
            check(file.name in setOf("original.photo", "original.sha256", "artwork.ready", "artwork.accepted") ||
                file.name.matches(Regex("[0-9a-f]{64}\\.sticker")))
            assertTrue(file.delete())
        }
        assertTrue(folder.delete())
    }
}

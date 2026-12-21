package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.inspectExportDocument
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performTextInput
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageExportDestination
import com.greenezone.gzphotoeditor.editor.CollageExportStages
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import java.io.DataInputStream
import java.io.File
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowId
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.ui.LocalRegularEmptyProBackReadiness
import com.greenezone.gzphotoeditor.ui.LocalRegularPngFirstWrite
import com.greenezone.gzphotoeditor.ui.RegularEmptyProBackReady
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertSame

@RunWith(AndroidJUnit4::class)
class AndroidExportRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal get() = PendingExportJournal(context.filesDir)
    private val resolver get() = context.contentResolver

    private class DelayedPicker(
        private val source: Uri,
        pickingRequestCode: Int? = null,
        private val trackDeliveries: Boolean = false
    ) : ActivityResultRegistryOwner {
        var exportRequestCode: Int? = pickingRequestCode
            private set
        var launches = 0
            private set
        var deliveries = 0
            private set
        private var armed = true

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                check(armed) { "The old export picker generation is detached" }
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia ->
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(source))
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT)
                        check(intent.type == "image/png")
                        exportRequestCode = requestCode
                        launches++
                    }
                    else -> error("Unexpected activity contract")
                }
            }
        }

        fun disarm() { armed = false }

        fun deliver(resultCode: Int, destination: Uri?) {
            check(armed) { "The old export picker generation is detached" }
            if (trackDeliveries) deliveries++
            activityResultRegistry.dispatchResult(requireNotNull(exportRequestCode), resultCode,
                destination?.let { Intent().setData(it) })
        }
    }

    @Composable
    private fun Workspace(registry: DelayedPicker) {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
            MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen() }
        }
    }

    @Test fun delayedDestinationWritesTheMirroredPhotoAfterActivityRecreationOnlyOnce() {
        data class Landscape(val width: Int, val height: Int, val density: Int, val fontScale: Float)
        fun landscape(activity: ComponentActivity): Landscape {
            val defaultDisplay = activity.windowManager.defaultDisplay
            val decor = activity.window.decorView
            val size = android.graphics.Point()
            defaultDisplay.getRealSize(size)
            val configuration = activity.resources.configuration
            check(defaultDisplay.displayId == Display.DEFAULT_DISPLAY &&
                defaultDisplay.rotation == android.view.Surface.ROTATION_90 &&
                configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
                size.x > size.y && size.y > 0 && decor.isAttachedToWindow && decor.windowToken != null &&
                decor.display?.displayId == Display.DEFAULT_DISPLAY && decor.width > decor.height && decor.height > 0)
            return Landscape(size.x, size.y, configuration.densityDpi, configuration.fontScale)
        }

        val firstActivity = rule.activity
        val stockLandscape = onExportMain(exportDeadline()) { landscape(firstActivity) }
        val taskId = rule.activity.taskId

        data class DeckFrame(
            val view: View, val token: IBinder, val focus: WindowId, val deck: Int, val tool: String,
            val marker: Int, val text: String, val markerBounds: android.graphics.Rect,
            val viewport: android.graphics.Rect, val screenX: Int, val screenY: Int,
            val offset: Float, val maximum: Float
        ) {
            fun sameDeck(other: DeckFrame) = view === other.view && token === other.token &&
                focus == other.focus && deck == other.deck && tool == other.tool &&
                marker == other.marker && text == other.text && viewport == other.viewport &&
                screenX == other.screenX && screenY == other.screenY && maximum == other.maximum
        }

        fun verifyHeldLandscapeDrag(host: DelayedExportMount, hold: HeldPngWrite, until: Long) {
            val activity = host.activity
            val window = activity.window
            val decor = window.decorView
            val density = decor.resources.displayMetrics.density
            check(density.isFinite() && density > 0f)
            val slop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
            val travel = slop * 3
            check(slop > 0)
            val main = Handler(Looper.getMainLooper())
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation

            fun measured(markerId: Int? = null): DeckFrame {
                remainingExport(until)
                check(hold.isHeld && host.completed.get() == 0 && landscape(activity) == stockLandscape)
                host.requireForeground()
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                val mount = (0 until content.childCount).map(content::getChildAt)
                    .filterIsInstance<ComposeView>().single { it.isAttachedToWindow && it.isShown }
                check(mount.childCount == 1)
                val view = mount.getChildAt(0)
                val root = view as ViewRootForTest
                val token = checkNotNull(decor.windowToken)
                val focus = checkNotNull(decor.windowId)
                check(root.view === view && view.rootView === decor && view.windowToken === token &&
                    view.windowId == focus && focus.isFocused && !root.hasPendingMeasureOrLayout)
                val insets = checkNotNull(androidx.core.view.ViewCompat.getRootWindowInsets(decor))
                val safe = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout())
                check(!insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()))
                val decorInWindow = IntArray(2).also(decor::getLocationInWindow)
                val decorOnScreen = IntArray(2).also(decor::getLocationOnScreen)
                val screenX = decorOnScreen[0] - decorInWindow[0]
                val screenY = decorOnScreen[1] - decorInWindow[1]
                val windowSafe = android.graphics.Rect(
                    decorInWindow[0] + safe.left, decorInWindow[1] + safe.top,
                    decorInWindow[0] + decor.width - safe.right, decorInWindow[1] + decor.height - safe.bottom
                )
                val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
                    .filter { it.layoutInfo.isAttached && it.layoutInfo.isPlaced }
                val canvas = nodes.single { hasContentDescription(PHOTO_CANVAS, substring = false).matches(it) }
                val tool = canvas.config[com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey].tool
                check(canvas.config[SemanticsProperties.StateDescription] == "Editing controls shown")
                check(nodes.none { isDialog().matches(it) } && nodes.any { hasText(EXPORT_WAIT).matches(it) })
                val deck = nodes.single { hasTestTag("regular-compact-controls").matches(it) }
                val axis = deck.config[SemanticsProperties.VerticalScrollAxisRange]
                val offset = axis.value()
                val maximum = axis.maxValue()
                check(!axis.reverseScrolling && offset.isFinite() && maximum.isFinite() &&
                    maximum < Int.MAX_VALUE.toFloat() && offset in 0f..maximum)

                fun inward(bounds: androidx.compose.ui.geometry.Rect): android.graphics.Rect {
                    check(bounds.left.isFinite() && bounds.top.isFinite() &&
                        bounds.right.isFinite() && bounds.bottom.isFinite())
                    return android.graphics.Rect(
                        kotlin.math.ceil(bounds.left).toInt(), kotlin.math.ceil(bounds.top).toInt(),
                        kotlin.math.floor(bounds.right).toInt(), kotlin.math.floor(bounds.bottom).toInt()
                    )
                }
                val viewport = inward(deck.boundsInWindow)
                check(viewport.intersect(windowSafe) && viewport.height() / density <= 400f)
                fun verifyTranslation(node: androidx.compose.ui.semantics.SemanticsNode) {
                    val coordinates = node.layoutInfo.coordinates
                    check(coordinates.isAttached)
                    val width = coordinates.size.width.toFloat()
                    val height = coordinates.size.height.toFloat()
                    val origin = coordinates.localToWindow(androidx.compose.ui.geometry.Offset.Zero)
                    val screen = androidx.compose.ui.geometry.Offset(screenX.toFloat(), screenY.toFloat())
                    check(width > 0f && height > 0f && origin.x.isFinite() && origin.y.isFinite())
                    for (point in listOf(
                        androidx.compose.ui.geometry.Offset.Zero, androidx.compose.ui.geometry.Offset(width, 0f),
                        androidx.compose.ui.geometry.Offset(0f, height), androidx.compose.ui.geometry.Offset(width, height)
                    )) {
                        check(coordinates.localToWindow(point) == origin + point &&
                            coordinates.localToScreen(point) == origin + point + screen)
                    }
                }
                verifyTranslation(deck)

                val exporting = nodes.single { hasText("Exporting locally…", substring = false).matches(it) }
                val overlay = inward(exporting.boundsInWindow).apply {
                    inset(-kotlin.math.ceil(54 * density).toInt(), -kotlin.math.ceil(38 * density).toInt())
                }
                val pointerX = viewport.left + viewport.width() / 8
                val pointerBottom = viewport.bottom - slop - 1
                val pointerTop = pointerBottom - travel
                check(viewport.contains(pointerX, pointerTop) && viewport.contains(pointerX, pointerBottom) &&
                    !android.graphics.Rect.intersects(
                        overlay, android.graphics.Rect(pointerX, pointerTop, pointerX + 1, pointerBottom + 1)
                    )) { "No unobscured vertical pointer path in the compact Controls deck" }
                val marker = nodes.asSequence().filter { node ->
                    (markerId == null || node.id == markerId) && SemanticsProperties.Text in node.config &&
                        generateSequence(node.parent) { it.parent }.any { it.id == deck.id }
                }.mapNotNull { node ->
                    val label = node.config[SemanticsProperties.Text].singleOrNull()?.text
                        ?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    val currentBounds = node.boundsInWindow
                    if (currentBounds.width != node.size.width.toFloat() ||
                        currentBounds.height != node.size.height.toFloat()) return@mapNotNull null
                    val bounds = inward(currentBounds)
                    val swept = android.graphics.Rect(bounds).apply {
                        if (markerId == null) top -= travel
                    }
                    if (bounds.width() < 8 || bounds.height() < 8 || !viewport.contains(swept) ||
                        android.graphics.Rect.intersects(overlay, swept)) return@mapNotNull null
                    Triple(node, label, bounds)
                }.maxByOrNull { it.third.bottom } ?: error("No stable rendered text marker in the compact Controls deck")
                verifyTranslation(marker.first)
                remainingExport(until)
                check(hold.isHeld && host.completed.get() == 0)
                return DeckFrame(view, token, focus, deck.id, tool, marker.first.id, marker.second, marker.third,
                    viewport, screenX, screenY, offset, maximum)
            }

            fun capture(frame: DeckFrame): Bitmap {
                val crop = android.graphics.Rect(frame.viewport)
                val bitmap = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
                val completion = java.util.concurrent.CompletableFuture<Int>()
                // null means Main has not claimed the request. True means a callback may arrive.
                val submission = AtomicReference<Boolean?>()
                try {
                    onExportMain(until) {
                        check(measured(frame.marker) == frame)
                        check(submission.compareAndSet(null, true)) { "The PixelCopy request was already abandoned" }
                        try {
                            android.view.PixelCopy.request(window, crop, bitmap, { status ->
                                completion.complete(status)
                                Unit
                            }, main)
                        } catch (failure: IllegalArgumentException) {
                            val origin = failure.stackTrace.firstOrNull()
                            val validation = origin != null && origin.className == android.view.PixelCopy::class.java.name &&
                                when (origin.methodName) {
                                    "validateBitmapDest" -> failure.message in setOf(
                                        "Bitmap cannot be null", "Bitmap is recycled", "Bitmap is immutable"
                                    )
                                    "request", "sourceForWindow" -> failure.message in setOf(
                                        "source is null", "Only able to copy windows with decor views",
                                        "Window doesn't have a backing surface!", "Surface isn't valid, source.isValid() == false",
                                        "sourceRect is empty"
                                    )
                                    else -> false
                                }
                            if (validation) {
                                // These platform validation throws precede renderer submission on both guest APIs.
                                submission.set(false)
                                completion.completeExceptionally(failure)
                            }
                            throw failure
                        }
                    }
                    check(completion.get(remainingExport(until), TimeUnit.MILLISECONDS) == android.view.PixelCopy.SUCCESS)
                    onExportMain(until) { check(measured(frame.marker) == frame) }
                    remainingExport(until)
                    return bitmap
                } catch (failure: Throwable) {
                    fun retireBitmap() {
                        try {
                            bitmap.recycle()
                        } catch (cleanup: Throwable) {
                            if (cleanup !== failure) failure.addSuppressed(cleanup)
                        }
                    }
                    if (submission.compareAndSet(null, false) || submission.get() == false) {
                        retireBitmap()
                    } else {
                        // A possibly submitted request owns the destination until its callback retires it.
                        completion.whenComplete { _, _ -> retireBitmap() }
                    }
                    throw failure
                }
            }

            host.awaitFrame(until)
            val before = onExportMain(until) { measured() }
            check(before.maximum - before.offset >= travel && before.viewport.height() > travel + 2 * slop)
            val x = before.viewport.left + before.viewport.width() / 8
            val downY = before.viewport.bottom - slop - 1
            val upY = downY - travel
            check(before.viewport.contains(x, downY) && before.viewport.contains(x, upY))
            val beforeImage = capture(before)
            try {
                data class Pointer(
                    val index: Int, val action: Int, val down: Long, val time: Long,
                    val device: Int, val source: Int, val id: Int, val rawX: Float, val rawY: Float
                ) {
                    fun sameStream(event: android.view.MotionEvent) =
                        event.downTime == down && event.deviceId == device && event.source == source

                    fun matches(event: android.view.MotionEvent) =
                        sameStream(event) && event.eventTime == time && event.actionMasked == action &&
                            event.rawX == rawX && event.rawY == rawY
                }
                val active = AtomicBoolean(true)
                val expected = AtomicReference<Pointer?>()
                val issued = AtomicReference<List<Pointer>>(emptyList())
                // null is unclaimed, true is potentially submitted, false is closed before submission.
                val injection = AtomicReference<Boolean?>()
                val seen = AtomicInteger()
                val observationError = AtomicReference<Throwable?>()
                val retired = AtomicBoolean()
                fun recordFirst(failure: Throwable): Throwable {
                    if (observationError.compareAndSet(null, failure)) return failure
                    val first = requireNotNull(observationError.get())
                    if (failure !== first) first.addSuppressed(failure)
                    return first
                }
                val lifecycle = activity.lifecycle
                fun sameOwnerGeneration(): Boolean =
                    host.activity === activity && activity.lifecycle === lifecycle && activity.taskId == taskId &&
                        activity.window === window && window.peekDecorView() === decor &&
                        decor.findViewTreeLifecycleOwner() === activity

                fun sameAttachedGeneration(): Boolean =
                    sameOwnerGeneration() && lifecycle.currentState == Lifecycle.State.RESUMED &&
                        !activity.isDestroyed && !activity.isFinishing && decor.isAttachedToWindow &&
                        decor.windowToken === before.token && decor.windowId == before.focus &&
                        before.view.isAttachedToWindow && before.view.rootView === decor &&
                        before.view.windowToken === before.token && before.view.windowId == before.focus &&
                        before.view.findViewTreeLifecycleOwner() === activity

                val delegate = onExportMain(until) {
                    check(sameAttachedGeneration())
                    checkNotNull(window.callback)
                }
                class OwnedDragObserver : android.view.Window.Callback by delegate, View.OnAttachStateChangeListener {
                    private var installed = false

                    fun install() {
                        check(sameAttachedGeneration() && window.callback === delegate)
                        decor.addOnAttachStateChangeListener(this)
                        try {
                            window.callback = this
                            installed = true
                        } catch (failure: Throwable) {
                            try {
                                decor.removeOnAttachStateChangeListener(this)
                            } catch (cleanup: Throwable) {
                                if (cleanup !== failure) failure.addSuppressed(cleanup)
                            }
                            throw failure
                        }
                    }

                    fun retire(detached: Boolean = false) {
                        if (retired.get()) return
                        if (!installed) {
                            retired.set(true)
                            return
                        }
                        try {
                            check(if (detached) sameOwnerGeneration() else sameAttachedGeneration()) {
                                "The original landscape Activity, task or Window generation changed before retirement"
                            }
                            check(window.callback === this) { "The original landscape callback is no longer owned" }
                            window.callback = delegate
                            retired.set(true)
                        } catch (failure: Throwable) {
                            throw recordFirst(failure)
                        } finally {
                            try {
                                decor.removeOnAttachStateChangeListener(this)
                            } catch (cleanup: Throwable) {
                                throw recordFirst(cleanup)
                            }
                        }
                    }

                    override fun onViewAttachedToWindow(view: View) = Unit

                    override fun onViewDetachedFromWindow(view: View) {
                        if (view !== decor) return
                        active.set(false)
                        recordFirst(IllegalStateException("The owned landscape window detached during the drag"))
                        try {
                            retire(detached = true)
                        } catch (failure: Throwable) {
                            recordFirst(failure)
                        }
                    }

                    private fun attestMove(
                        event: android.view.MotionEvent, next: Pointer, moves: List<Pointer>, frame: DeckFrame
                    ) {
                        check(event.pointerCount == 1 && event.getPointerId(0) == next.id) {
                            "The owned MOVE did not retain its one issued pointer"
                        }
                        val local = IntArray(2).also(decor::getLocationInWindow)
                        val screen = IntArray(2).also(decor::getLocationOnScreen)
                        val matrix = android.graphics.Matrix().also(decor::transformMatrixToGlobal)
                        val coefficients = FloatArray(9).also(matrix::getValues)
                        // The installed Decor is the top-level Window input space in this stock fixture.
                        check(local.all { it == 0 } && screen[0] == frame.screenX && screen[1] == frame.screenY &&
                            coefficients.contentEquals(floatArrayOf(
                                1f, 0f, frame.screenX.toFloat(),
                                0f, 1f, frame.screenY.toFloat(),
                                0f, 0f, 1f
                            )) && event.x.toDouble() + frame.screenX == event.rawX.toDouble() &&
                            event.y.toDouble() + frame.screenY == event.rawY.toDouble()) {
                            "The owned MOVE has no verified Window-to-display translation"
                        }

                        val observedAt = SystemClock.uptimeMillis()
                        var previousTime = event.downTime
                        var previousY = downY.toFloat()
                        var match: Pointer? = null
                        fun checkPoint(time: Long, localX: Float, localY: Float) {
                            check(time >= previousTime && time <= observedAt && localX.isFinite() && localY.isFinite() &&
                                localX == x.toFloat() && localY <= previousY &&
                                localY in upY.toFloat()..downY.toFloat() &&
                                localX >= frame.viewport.left && localX < frame.viewport.right &&
                                localY >= frame.viewport.top && localY < frame.viewport.bottom) {
                                "An owned MOVE point is out of order or outside the preverified unobscured Controls lane"
                            }
                            val rawX = localX.toDouble() + frame.screenX
                            val rawY = localY.toDouble() + frame.screenY
                            for (issuedMove in moves) {
                                if (issuedMove.time == time && issuedMove.rawX.toDouble() == rawX &&
                                    issuedMove.rawY.toDouble() == rawY && issuedMove.id == next.id) {
                                    check(match == null) { "The owned MOVE contains more than one issued sample" }
                                    match = issuedMove
                                }
                            }
                            previousTime = time
                            previousY = localY
                        }
                        for (index in 0 until event.historySize) {
                            checkPoint(event.getHistoricalEventTime(index), event.getHistoricalX(0, index),
                                event.getHistoricalY(0, index))
                        }
                        checkPoint(event.eventTime, event.x, event.y)
                        check(match == next) { "The owned MOVE has no unique current issued sample" }
                    }

                    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                        if (!sameAttachedGeneration() || window.callback !== this) {
                            recordFirst(IllegalStateException("The original landscape Window generation changed during input"))
                            return false
                        }
                        val snapshot = issued.get()
                        val action = event.actionMasked
                        // A continuation of the issued DOWN remains owned even before the next edge is issued.
                        // A separate DOWN still needs its exact structural match to be ours.
                        val ownedContinuation = action != android.view.MotionEvent.ACTION_DOWN &&
                            snapshot.any { it.action == android.view.MotionEvent.ACTION_DOWN && it.sameStream(event) }
                        val ownedMove = ownedContinuation && action == android.view.MotionEvent.ACTION_MOVE
                        val direct = if (ownedMove) null else snapshot.singleOrNull { it.matches(event) }
                        if (!ownedContinuation && direct == null) return delegate.dispatchTouchEvent(event)
                        if (!active.get() || observationError.get() != null) return false
                        return try {
                            check(!ownedContinuation || action != android.view.MotionEvent.ACTION_CANCEL) {
                                "The owned Regular drag was canceled by the native input stream"
                            }
                            val next = checkNotNull(expected.get())
                            val current = measured(before.marker)
                            check(current.sameDeck(before))
                            if (next.index <= 1) check(current == before) {
                                "Compact Controls moved before the drag's first MOVE"
                            }
                            if (ownedMove) {
                                check(next.action == android.view.MotionEvent.ACTION_MOVE) {
                                    "The owned MOVE arrived before its fixture edge was issued"
                                }
                                val moves = snapshot.filter {
                                    it.action == android.view.MotionEvent.ACTION_MOVE && it.sameStream(event)
                                }
                                attestMove(event, next, moves, current)
                            } else {
                                check(direct == next && event.pointerCount == 1 && event.getPointerId(0) == next.id)
                            }
                            remainingExport(until)
                            check(hold.isHeld && host.completed.get() == 0 && sameAttachedGeneration() && window.callback === this)
                            check(seen.compareAndSet(next.index, next.index + 1))
                            delegate.dispatchTouchEvent(event)
                        } catch (failure: Throwable) {
                            recordFirst(failure)
                            false
                        }
                    }
                }
                val observer = OwnedDragObserver()
                val motion = android.view.MotionEvent.ACTION_MOVE
                val points = listOf(
                    android.view.MotionEvent.ACTION_DOWN to downY, motion to (downY - travel / 2),
                    motion to upY, android.view.MotionEvent.ACTION_UP to upY
                )
                val task = FutureTask<Unit> {
                    try {
                        val down = SystemClock.uptimeMillis()
                        points.forEachIndexed { index, (action, y) ->
                            observationError.get()?.let { throw it }
                            check(active.get())
                            onExportMain(until) {
                                check(window.callback === observer && sameAttachedGeneration() &&
                                    measured(before.marker).sameDeck(before))
                            }
                            val time = SystemClock.uptimeMillis()
                            val event = android.view.MotionEvent.obtain(
                                down, time, action, (x + before.screenX).toFloat(), (y + before.screenY).toFloat(), 0
                            ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                            try {
                                remainingExport(until)
                                check(injection.compareAndSet(null, true) || injection.get() == true)
                                check(active.get())
                                // Android 10 preserves injected motion's device ID. Android 15 maps
                                // this unfiltered UiAutomation route to the platform virtual device.
                                val device = when (Build.VERSION.SDK_INT) {
                                    29 -> event.deviceId
                                    35 -> android.view.KeyCharacterMap.VIRTUAL_KEYBOARD
                                    else -> error("Unsupported stock gesture attribution API")
                                }
                                val pointer = Pointer(
                                    index, action, down, time, device, event.source, event.getPointerId(0), event.rawX, event.rawY
                                )
                                issued.set(issued.get() + pointer)
                                expected.set(pointer)
                                if (!automation.injectInputEvent(event, true)) {
                                    throw recordFirst(IllegalStateException("The owned drag edge was not synchronously accepted"))
                                }
                                observationError.get()?.let { throw it }
                                remainingExport(until)
                            } catch (failure: Throwable) {
                                throw recordFirst(failure)
                            } finally {
                                try {
                                    event.recycle()
                                } catch (cleanup: Throwable) {
                                    throw recordFirst(cleanup)
                                }
                            }
                            observationError.get()?.let { throw it }
                            check(seen.get() == index + 1) { "The owned window did not receive the exact drag edge" }
                            if (action == motion) host.awaitFrame(until)
                        }
                    } catch (failure: Throwable) {
                        throw recordFirst(failure)
                    }
                    Unit
                }
                try {
                    onExportMain(until) {
                        check(active.get() && window.callback === delegate && measured(before.marker) == before)
                        observer.install()
                    }
                    Thread(task, "GzHeldLandscapeDeckDrag").apply { isDaemon = true; start() }
                    try {
                        task.get(remainingExport(until), TimeUnit.MILLISECONDS)
                    } catch (failure: ExecutionException) {
                        throw failure.cause ?: failure
                    }
                    var previous: DeckFrame? = null
                    var after: DeckFrame
                    do {
                        host.awaitFrame(until)
                        after = onExportMain(until) {
                            check(window.callback === observer && seen.get() == points.size)
                            observationError.get()?.let { throw it }
                            measured(before.marker).also { check(it.sameDeck(before) && it.offset >= before.offset) }
                        }
                        val settled = previous == after && after.offset > before.offset
                        previous = after
                        if (settled) break
                    } while (remainingExport(until) > 0L)
                    val displacement = before.markerBounds.top - after.markerBounds.top
                    check(displacement > 0 && after.offset - before.offset == displacement.toFloat() &&
                        before.markerBounds.left == after.markerBounds.left &&
                        before.markerBounds.width() == after.markerBounds.width() &&
                        before.markerBounds.height() == after.markerBounds.height())
                    val afterImage = capture(after)
                    try {
                        fun difference(a: Int, b: Int) = maxOf(
                            kotlin.math.abs(Color.red(a) - Color.red(b)),
                            kotlin.math.abs(Color.green(a) - Color.green(b)),
                            kotlin.math.abs(Color.blue(a) - Color.blue(b))
                        )
                        var displacedPixels = 0
                        for (winY in before.markerBounds.top until before.markerBounds.bottom) {
                            for (winX in before.markerBounds.left until before.markerBounds.right) {
                                val pixelX = winX - before.viewport.left
                                val oldY = winY - before.viewport.top
                                val newY = oldY - displacement
                                val originalPixel = beforeImage.getPixel(pixelX, oldY)
                                if (difference(originalPixel, beforeImage.getPixel(pixelX, newY)) >= 40 &&
                                    difference(originalPixel, afterImage.getPixel(pixelX, newY)) <= 8 &&
                                    difference(originalPixel, afterImage.getPixel(pixelX, oldY)) >= 24) displacedPixels++
                            }
                        }
                        check(displacedPixels >= 12) { "The captured window did not render the measured deck movement" }
                    } finally {
                        afterImage.recycle()
                    }
                    onExportMain(until) {
                        observationError.get()?.let { throw it }
                        check(window.callback === observer && measured(before.marker) == after)
                        observer.retire()
                    }
                } catch (failure: Throwable) {
                    throw recordFirst(failure)
                } finally {
                    active.set(false)
                    val definitelyUnsubmitted = injection.compareAndSet(null, false)
                    task.cancel(false)
                    if (!retired.get() && definitelyUnsubmitted) {
                        if (!main.post {
                                try {
                                    observer.retire()
                                } catch (failure: Throwable) {
                                    recordFirst(failure)
                                }
                            }) {
                            recordFirst(IllegalStateException("Could not retire the unsubmitted drag observer on Main"))
                        }
                    }
                    // After a possible submission, only the proven success path or owned Window detachment retires it.
                }
            } finally {
                beforeImage.recycle()
            }
        }
        val owned = OwnedDelayedExport()
        withDelayedExport(owned) { registry, source, destination, duplicateDestination ->
            val host = owned.current()
            assertSame(host.activity, rule.activity)
            assertEquals(taskId, host.activity.taskId)
            val expected = checkNotNull(owned.picking)
            val requestCode = checkNotNull(owned.recreatedRequestCode)
            val original = readExportBytes(source)
            val exportUntil = exportDeadline()
            onExportMain(exportUntil) {
                check(host.activity !== firstActivity && landscape(host.activity) == stockLandscape)
            }
            val recovery = host.awaitRecoveryDialog(exportUntil)
            val beforeDismiss = owned.photoJournal.picking(requestCode)
            beforeDismiss.requirePicking(expected)
            assertArrayEquals(SENTINEL, readExportBytes(destination))
            assertArrayEquals(SENTINEL, readExportBytes(duplicateDestination))
            onExportMain(exportUntil) { host.requireUndelivered(requestCode) }

            host.dismissRecoveryWithNativeBack(exportUntil, recovery)
            host.await(exportUntil, "Resume export detached and the same Regular photo regained its window") {
                ready && !recovery.decor.isAttachedToWindow && !recovery.root.isAttachedToWindow &&
                    photo == recovery.photo && !hasDialog
            }
            val afterDismiss = owned.photoJournal.picking(requestCode)
            beforeDismiss.requireSame(afterDismiss)
            onExportMain(exportUntil) { host.requireUndelivered(requestCode) }
            assertArrayEquals(original, readExportBytes(source))
            assertArrayEquals(SENTINEL, readExportBytes(destination))
            assertArrayEquals(SENTINEL, readExportBytes(duplicateDestination))
            val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            afterDismiss.requirePicking(pending)
            afterDismiss.requireSame(owned.photoJournal.picking(requestCode))

            host.await(exportUntil, "the recreated Regular photo is displayed") {
                ready && canvasState == "Editing controls shown"
            }
            rule.onNodeWithContentDescription(PHOTO_CANVAS).performTouchInput {
                if (Looper.myLooper() === Looper.getMainLooper()) host.requireForeground()
                else onExportMain(exportUntil) { host.requireForeground() }
                click()
            }
            host.await(exportUntil, "the canvas tap hides editing controls before delivery") {
                ready && canvasState == "Editing controls hidden" && !hasDialog
            }
            val hold = host.armWrite(pending, destination, exportUntil)
            try {
                onExportMain(exportUntil) {
                    host.requireForeground()
                    registry.deliver(Activity.RESULT_OK, destination)
                    registry.deliver(Activity.RESULT_OK, duplicateDestination)
                }
                val firstWrite = hold.awaitWrite()
                check(firstWrite > 0) { "The provider did not return a positive write" }
                onExportMain(exportUntil) {
                    host.requireForeground()
                    check(hold.isHeld && host.readFrame().canvasState == "Editing controls hidden")
                }
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                host.await(exportUntil, "Back keeps the photo and displays the active export wait notice") {
                    hold.isHeld && ready && canvasState == "Editing controls shown" &&
                        hasText(EXPORT_WAIT) && EMPTY_REGULAR !in texts && !hasDialog
                }
                verifyHeldLandscapeDrag(host, hold, exportUntil)
                val writing = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(pending.id, writing.id)
                assertEquals(pending.nativeOwnerId ?: pending.id, writing.nativeOwnerId ?: writing.id)
                assertEquals(pending.recipe, writing.recipe)
                assertEquals(destination.toString(), writing.destination)
                assertArrayEquals(original, readExportBytes(source))
                assertArrayEquals(SENTINEL, readExportBytes(duplicateDestination))
            } finally {
                hold.release()
            }
            host.await(exportUntil, "the closed provider write is acknowledged exactly once") {
                ready && host.completed.get() == 1 && texts.any { it.startsWith("Saved 256 × 128") }
            }
            val outputBytes = readExportBytes(destination)
            val actual = requireNotNull(BitmapFactory.decodeByteArray(outputBytes, 0, outputBytes.size))
            try {
                assertEquals(256, actual.width)
                assertEquals(128, actual.height)
                assertEquals(Color.BLUE, actual.getPixel(30, 62))
                assertEquals(Color.RED, actual.getPixel(226, 62))
            } finally { actual.recycle() }
            assertArrayEquals(SENTINEL, readExportBytes(duplicateDestination))
            assertArrayEquals(original, readExportBytes(source))
            owned.photoJournal.requireCompleted()
            owned.completedPng = outputBytes
            onExportMain(exportUntil) { assertEquals(0, registry.launches) }

            val departureUntil = exportDeadline()
            onExportMain(departureUntil) {
                host.requireForeground()
                host.activity.onBackPressedDispatcher.onBackPressed()
            }
            val insideDialog = hasAnyAncestor(isDialog())
            val unsaved = hasText("Unsaved changes", substring = false) and insideDialog
            rule.waitUntil(remainingExport(departureUntil)) {
                rule.onAllNodes(unsaved).fetchSemanticsNodes().size == 1 && rule.onNode(unsaved).isDisplayed()
            }
            rule.onNode(unsaved).assertIsDisplayed()
            rule.onNode(hasText("Discard", substring = false) and insideDialog).performClick()
            host.await(departureUntil, "the first empty Regular screen is displayed after Discard") {
                emptyRegular
            }
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Photo editing Pro").performClick()
            host.await(departureUntil, "empty Pro is displayed and its exact mounted owner can leave") {
                ready && hasText(EMPTY_PRO) && EMPTY_REGULAR !in texts && proReady && !hasDialog
            }
            host.awaitFrame(departureUntil)
            check(rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
            onExportMain(departureUntil) {
                host.requireForeground()
                val ready = host.currentReadyPro() ?: error("The mounted empty Pro owner changed before Back")
                val frame = host.readFrame()
                check(frame.hasText(EMPTY_PRO) && EMPTY_REGULAR !in frame.texts && !frame.hasDialog)
                check(ready.isCurrent())
                host.activity.onBackPressedDispatcher.onBackPressed()
            }
            host.await(departureUntil, "the same recreated host displays the second empty Regular screen") {
                emptyRegular && !proReady
            }
            host.awaitFrame(departureUntil)
            host.await(departureUntil, "the second empty Regular screen stays mounted without the photo or Pro") {
                emptyRegular && !proReady
            }
            check(rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
            assertSame(host.activity, rule.activity)
            owned.photoJournal.requireCompleted()
        }
    }

    @Test fun ordinaryPngAliasRefusalKeepsTheFrozenExportForRetry() {
        withDelayedExport { registry, source, destination, duplicateDestination ->
            fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

            val original = read(source)
            val alias = source.buildUpon().fragment("ordinary-png-export-alias").build()
            assertNotEquals(source, alias)
            val sourceFile = requireNotNull(inspectExportDocument(resolver, source).fileKey)
            assertEquals(sourceFile, inspectExportDocument(resolver, alias).fileKey)
            assertNotEquals(sourceFile, requireNotNull(inspectExportDocument(resolver, destination).fileKey))

            val picking = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            val recipe = requireNotNull(PhotoExportRequest.decode(picking))
            assertEquals(source, recipe.source)
            assertEquals(ImageExportFormat.PNG, recipe.settings.format)
            assertNull(recipe.precision)
            assertFalse(recipe.sharpenSdrPng)

            val insideDialog = hasAnyAncestor(isDialog())
            val refusal = "Export failed: Export destination cannot overwrite the original."
            val headerRefusal = hasText(refusal, substring = false) and !insideDialog
            val modalRefusal = hasText(refusal, substring = true) and insideDialog
            val modalRetry = hasText("Retry export", substring = false) and insideDialog
            rule.runOnIdle { registry.deliver(Activity.RESULT_OK, alias) }
            rule.waitUntil(15_000) {
                rule.onAllNodes(headerRefusal).fetchSemanticsNodes().isNotEmpty() ||
                    rule.onAllNodesWithText("Saved 256 × 128", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertArrayEquals(original, read(source))
            assertArrayEquals(SENTINEL, read(destination))
            assertArrayEquals(SENTINEL, read(duplicateDestination))
            val refused = picking.copy(phase = PendingExportPhase.RETRY, destination = alias.toString())
            assertEquals(refused, journal.read(ExportWorkspace.PHOTO))
            rule.onNode(headerRefusal).assertExists()
            rule.onNode(modalRefusal).assertIsDisplayed()
            rule.waitUntil(15_000) { rule.onAllNodes(headerRefusal).fetchSemanticsNodes().isEmpty() }
            rule.onNode(modalRefusal).assertIsDisplayed()
            assertEquals(refused, journal.read(ExportWorkspace.PHOTO))

            rule.onNode(modalRetry).performClick()
            rule.runOnIdle { assertEquals(1, registry.launches) }
            val retry = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            assertNotEquals(picking.id, retry.id)
            assertEquals(picking.copy(id = retry.id, nativeOwnerId = picking.nativeOwnerId ?: picking.id), retry)
            assertEquals(recipe, PhotoExportRequest.decode(retry))
            rule.onNode(modalRefusal).assertDoesNotExist()

            val missingDestination = hasText("The export destination or recipe could not be restored.",
                substring = true) and insideDialog
            rule.runOnIdle { registry.deliver(Activity.RESULT_OK, null) }
            rule.waitUntil(15_000) { rule.onAllNodes(missingDestination).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(missingDestination).assertIsDisplayed()
            rule.onNode(modalRefusal).assertDoesNotExist()
            assertEquals(retry.copy(phase = PendingExportPhase.RETRY), journal.read(ExportWorkspace.PHOTO))
            assertArrayEquals(original, read(source))
            assertArrayEquals(SENTINEL, read(destination))
            assertArrayEquals(SENTINEL, read(duplicateDestination))

            rule.onNode(modalRetry).performClick()
            rule.runOnIdle { assertEquals(2, registry.launches) }
            val fresh = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            assertNotEquals(retry.id, fresh.id)
            assertEquals(retry.copy(id = fresh.id), fresh)
            assertEquals(recipe, PhotoExportRequest.decode(fresh))
            rule.onNode(missingDestination).assertDoesNotExist()

            rule.runOnIdle { registry.deliver(Activity.RESULT_OK, destination) }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Saved 256 × 128", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            val edited = requireNotNull(resolver.openInputStream(destination)).use {
                requireNotNull(BitmapFactory.decodeStream(it))
            }
            try {
                assertEquals(256, edited.width)
                assertEquals(128, edited.height)
                assertEquals(Color.BLUE, edited.getPixel(30, 62))
                assertEquals(Color.RED, edited.getPixel(226, 62))
            } finally { edited.recycle() }
            assertArrayEquals(original, read(source))
            assertArrayEquals(SENTINEL, read(duplicateDestination))
            assertNull(journal.read(ExportWorkspace.PHOTO))
            rule.onNode(modalRefusal).assertDoesNotExist()
            rule.onNode(missingDestination).assertDoesNotExist()
        }
    }

    @Test fun canceledDestinationClearsTheRestoredRequestAndPreservesExistingBytes() {
        withDelayedExport { registry, _, destination, _ ->
            rule.runOnIdle { registry.deliver(Activity.RESULT_CANCELED, null) }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Export canceled").fetchSemanticsNodes().isNotEmpty()
            }
            assertArrayEquals(SENTINEL, resolver.openInputStream(destination)!!.use { it.readBytes() })
            assertNull(journal.read(ExportWorkspace.PHOTO))
        }
    }

    @Test fun delayedCollageDestinationRestoresBothTilesAndWritesPngOnceAfterRecreation() {
        journal.read(ExportWorkspace.COLLAGE)?.let { journal.discard(it) }
        val first = createMedia("recovery-collage-left.png")
        val second = createMedia("recovery-collage-right.png")
        val destination = createMedia("recovery-collage-export.png")
        val duplicate = createMedia("recovery-collage-unrelated.png")
        val id = System.nanoTime()
        val originalName = "Recovery source $id"
        val restoredName = "Recovery result $id"
        val saved = CollageDocument(
            photos = listOf(
                CollagePhoto(first.toString(), EditDocument(privacy = listOf(
                    PrivacyEdit(kind = PrivacyKind.BLACK_BAR, width = .5f, height = .5f)
                )), id = "recovery-left"),
                CollagePhoto(second.toString(), EditDocument(flipVertical = true), id = "recovery-right")
            ),
            layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, margin = 0f, gap = 0f,
                cornerRadius = 0f, border = 0f, quality = CollageQuality.STANDARD)
        )
        try {
            writeSource(first, Bitmap.createBitmap(IntArray(96 * 192) { Color.RED },
                96, 192, Bitmap.Config.ARGB_8888))
            writeSource(second, Bitmap.createBitmap(IntArray(96 * 192) { index ->
                if (index / 96 < 96) Color.BLUE else Color.GREEN
            }, 96, 192, Bitmap.Config.ARGB_8888))
            listOf(destination, duplicate).forEach { uri ->
                resolver.openOutputStream(uri)!!.use { it.write(SENTINEL) }
            }
            check(CollageStore.save(context, originalName, saved))

            val registry = DelayedPicker(first)
            rule.setContent { Workspace(registry) }
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Collage maker").performClick()
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Open project…").performClick()
            rule.waitUntil(15_000) { rule.onAllNodesWithText(originalName).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(originalName).performClick()
            rule.onNodeWithText("Open").performClick()
            waitForCollagePreview()
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Export image…").performClick()
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
            rule.onNodeWithText("Save PNG").performClick()
            rule.runOnIdle { assertEquals(1, registry.launches) }
            val pending = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
            assertEquals(PendingExportPhase.PICKING, pending.phase)
            val encoded = requireNotNull(PendingImageRecipe.decode(pending.recipe))
            assertEquals(saved, CollageStore.decode(encoded.payload))

            val restoredPicker = recreateWithPendingPicker(registry, first)
            assertEquals(pending.id, journal.read(ExportWorkspace.COLLAGE)?.id)
            waitForCollagePreview()
            rule.runOnIdle {
                restoredPicker.deliver(Activity.RESULT_OK, destination)
                restoredPicker.deliver(Activity.RESULT_OK, duplicate)
            }
            rule.waitUntil(30_000) {
                rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            val options = BitmapFactory.Options()
            val output = resolver.openInputStream(destination)!!.use {
                requireNotNull(BitmapFactory.decodeStream(it, null, options))
            }
            try {
                assertEquals("image/png", options.outMimeType)
                val side = output.width
                assertEquals(side, output.height)
                assertTrue("Expected export resolution above preview size", side in 961..1600)
                assertEquals(Color.BLACK, output.getPixel(side / 4, side / 2))
                assertEquals(Color.RED, output.getPixel(side / 4, side / 8))
                assertEquals(Color.GREEN, output.getPixel(3 * side / 4, side / 4))
                assertEquals(Color.BLUE, output.getPixel(3 * side / 4, 3 * side / 4))
            } finally { output.recycle() }
            assertArrayEquals(SENTINEL, resolver.openInputStream(duplicate)!!.use { it.readBytes() })
            assertNull(journal.read(ExportWorkspace.COLLAGE))

            // Save the restored editor itself. Export pixels alone only prove the journal recipe.
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Save project as…").performClick()
            rule.onNode(hasSetTextAction()).performTextInput(restoredName)
            rule.onNodeWithText("Save").performClick()
            rule.waitUntil(15_000) { CollageStore.load(context, restoredName) != null }
            assertEquals(saved, CollageStore.load(context, restoredName))
        } finally {
            journal.read(ExportWorkspace.COLLAGE)?.let { journal.discard(it) }
            CollageStore.delete(context, originalName)
            CollageStore.delete(context, restoredName)
            listOf(first, second, destination, duplicate).forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun retainedCollageStageRetriesWithEveryOriginalByteAfterProviderFailureAndRecreation() {
        val stages = CollageExportStages(context.filesDir, journal)
        journal.read(ExportWorkspace.COLLAGE)?.let { if (journal.discard(it)) stages.delete(it) }
        val suffix = System.nanoTime()
        val source = createMedia("recovery-stage-source-$suffix.png")
        val destination = createMedia("recovery-stage-target-$suffix.png")
        val name = "Retained collage $suffix"
        fun solid(color: Int) = Bitmap.createBitmap(IntArray(64 * 64) { color }, 64, 64, Bitmap.Config.ARGB_8888)
        fun read(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        try {
            writeSource(source, solid(Color.RED))
            val alias = source.buildUpon().appendQueryParameter("fixture-alias", "same-file").build()
            assertArrayEquals(read(source), read(alias))
            val protected = listOf(inspectExportDocument(resolver, source))
            val aliasTarget = CollageExportDestination(inspectExportDocument(resolver, alias), protected, emptyList())
            val distinctTarget = CollageExportDestination(inspectExportDocument(resolver, destination), protected, emptyList())
            assertEquals("Export destination cannot overwrite a source photo.", aliasTarget.initialRefusal())
            assertNull(distinctTarget.initialRefusal())
            resolver.openOutputStream(destination)!!.use { it.write(SENTINEL) }
            val saved = CollageDocument(
                photos = listOf(CollagePhoto(source.toString(), id = "retained-stage-tile")),
                layout = CollageLayout(margin = 0f, gap = 0f, cornerRadius = 0f, border = 0f,
                    quality = CollageQuality.STANDARD)
            )
            check(CollageStore.save(context, name, saved))
            val picker = DelayedPicker(source)
            rule.setContent { Workspace(picker) }
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Collage maker").performClick()
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Open project…").performClick()
            rule.waitUntil(15_000) { rule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(name).performClick()
            rule.onNodeWithText("Open").performClick()
            waitForCollagePreview()

            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Export image…").performClick()
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
            rule.onNodeWithText("Save PNG").performClick()
            rule.runOnIdle {
                assertEquals(1, picker.launches)
                picker.deliver(Activity.RESULT_OK, Uri.parse("content://gz.fixture.absent.documents/reject-write"))
            }
            rule.waitUntil(30_000) {
                journal.read(ExportWorkspace.COLLAGE)?.phase == PendingExportPhase.RETRY &&
                    rule.onAllNodesWithText("Resume export").fetchSemanticsNodes().isNotEmpty()
            }
            val failed = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
            assertTrue(failed.uncertainDestinations.isEmpty())
            val stage = requireNotNull(stages.read(failed) {})
            val expectedBytes = stage.file.readBytes()
            for (unconfirmed in listOf(null, expectedBytes.copyOf(expectedBytes.size - 1),
                expectedBytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() },
                expectedBytes + byteArrayOf(0))) {
                assertThrows(java.io.IOException::class.java) {
                    stages.verifyDestination(stage, { unconfirmed?.inputStream() }) {}
                }
                assertEquals(failed.id, journal.read(ExportWorkspace.COLLAGE)?.id)
                assertArrayEquals(expectedBytes, stage.file.readBytes())
            }
            stages.verifyDestination(stage, { expectedBytes.inputStream() }) {}
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(expectedBytes, 0, expectedBytes.size))
            try {
                assertEquals(stage.width to stage.height, bitmap.width to bitmap.height)
                assertEquals(Color.RED, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
            } finally {
                bitmap.recycle()
            }
            assertArrayEquals(SENTINEL, read(destination))
            val sourceBefore = read(source)
            writeSource(source, solid(Color.CYAN))
            val changed = read(source)
            assertTrue(!sourceBefore.contentEquals(changed))
            val replacement = BitmapFactory.decodeByteArray(changed, 0, changed.size)
            try {
                assertEquals(Color.CYAN, requireNotNull(replacement).getPixel(32, 32))
            } finally {
                replacement?.recycle()
            }

            val oldActivity = rule.activity
            val nextPicker = DelayedPicker(source)
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { activity ->
                assertNotSame(oldActivity, activity)
                activity.setContent { Workspace(nextPicker) }
            }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Resume export").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Retry export").performClick()
            rule.runOnIdle { assertEquals(1, nextPicker.launches) }
            val retry = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
            assertTrue(failed.id != retry.id)
            assertEquals(failed.stageKey, retry.stageId)
            assertEquals(failed.recipe, retry.recipe)
            assertArrayEquals(expectedBytes, requireNotNull(stages.read(retry) {}).file.readBytes())
            assertArrayEquals(SENTINEL, read(destination))
            rule.runOnIdle { nextPicker.deliver(Activity.RESULT_OK, destination) }
            rule.waitUntil(30_000) {
                rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertArrayEquals(expectedBytes, read(destination))
            assertArrayEquals(changed, read(source))
            assertEquals(saved, CollageStore.load(context, name))
            assertNull(journal.read(ExportWorkspace.COLLAGE))
            assertNull(stages.read(retry) {})
        } finally {
            journal.read(ExportWorkspace.COLLAGE)?.let { if (journal.discard(it)) stages.delete(it) }
            CollageStore.delete(context, name)
            listOf(source, destination).forEach { resolver.delete(it, null, null) }
        }
    }

    private fun waitForCollagePreview() {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun readExportBytes(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun exportDeadline(): Long = SystemClock.elapsedRealtime() + EXPORT_WAIT_MS

    private fun remainingExport(until: Long): Long =
        (until - SystemClock.elapsedRealtime()).also { check(it > 0) { "S04 deadline elapsed" } }

    private fun <T> onExportMain(until: Long, action: () -> T): T {
        val task = FutureTask {
            remainingExport(until)
            action()
        }
        check(Handler(Looper.getMainLooper()).post(task))
        try {
            return task.get(remainingExport(until), TimeUnit.MILLISECONDS)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } catch (failure: Throwable) {
            task.cancel(false)
            throw failure
        }
    }

    private class HeldPngWrite(
        private val pending: PendingExport,
        private val destination: Uri,
        private val until: Long
    ) {
        private val entry = CountDownLatch(1)
        private val unblock = CountDownLatch(1)
        private val length = AtomicInteger()
        @Volatile private var returned = false

        val isHeld: Boolean
            get() = entry.count == 0L && unblock.count != 0L && !returned

        fun reached(record: PendingExport, output: Uri, bytes: Int) {
            try {
                check(Looper.myLooper() !== Looper.getMainLooper())
                check(record.id == pending.id && record.recipe == pending.recipe && output == destination &&
                    (record.nativeOwnerId ?: record.id) == (pending.nativeOwnerId ?: pending.id)) {
                    "The PNG writer did not acquire the exact pending owner and destination"
                }
                check(bytes > 0 && length.compareAndSet(0, bytes)) { "Unexpected PNG write observation" }
                entry.countDown()
                val remaining = until - SystemClock.elapsedRealtime()
                check(remaining > 0 && unblock.await(remaining, TimeUnit.MILLISECONDS)) {
                    "The held PNG writer was not released before the deadline"
                }
            } finally {
                returned = true
            }
        }

        fun awaitWrite(): Int {
            val remaining = until - SystemClock.elapsedRealtime()
            check(remaining > 0 && entry.await(remaining, TimeUnit.MILLISECONDS) && isHeld) {
                "The exact provider write did not reach its positive held boundary"
            }
            return length.get()
        }

        fun release() = unblock.countDown()
    }

    private data class RawPhotoExport(val request: ByteArray, val resolutions: ByteArray?) {
        fun requirePicking(expected: PendingExport) {
            val raw = JSONObject(String(request, Charsets.UTF_8))
            assertEquals(1, raw.getInt("version"))
            assertEquals(ExportWorkspace.PHOTO.name, raw.getString("workspace"))
            assertEquals(PendingExportPhase.PICKING, expected.phase)
            assertEquals(PendingExportPhase.PICKING.name, raw.getString("phase"))
            assertNull(expected.destination)
            assertFalse(raw.has("destination"))
            assertEquals(expected.id, raw.getString("id"))
            assertEquals(expected.recipe, raw.getString("recipe"))
            assertEquals(expected.nativeOwnerId ?: expected.id,
                raw.optString("nativeOwnerId").ifEmpty { raw.getString("id") })
        }

        fun requireSame(after: RawPhotoExport) {
            assertArrayEquals("Exact pending PHOTO record", request, after.request)
            if (resolutions == null) assertNull("No new native-resolution record", after.resolutions)
            else assertArrayEquals("Exact native-resolution record", resolutions, checkNotNull(after.resolutions))
        }
    }

    private fun readPlainFile(path: Path, maxBytes: Long): ByteArray {
        check(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unknown file type at " + path.fileName }
        return Files.newByteChannel(path, READ, NOFOLLOW_LINKS).use { channel ->
            val size = channel.size()
            check(size in 1L..maxBytes)
            val content = ByteArray(size.toInt())
            val input = DataInputStream(Channels.newInputStream(channel))
            input.readFully(content)
            check(input.read() == -1 && channel.size() == size)
            content
        }
    }

    private class OwnedPhotoJournal(private val files: Path) {
        private data class DirectoryKey(val native: OwnedFileKey, val opened: Any)

        private data class Snapshot(val directory: DirectoryKey?, val photo: ByteArray?, val resolutions: ByteArray?) {
            fun picking(): RawPhotoExport =
                RawPhotoExport(checkNotNull(photo) { "Missing raw PHOTO request" }, resolutions)
        }

        private data class Published(
            val directory: DirectoryKey, val requestCode: Int, val id: String, val seed: RawPhotoExport
        )

        private val directory = files.resolve("pending-exports")
        private val filesKey = checkNotNull(nativeDirectoryKey(files))
        private val initialDirectory = snapshot().let {
            check(it.photo == null && it.resolutions == null) { "Unknown prior PHOTO or native-resolution record" }
            it.directory
        }
        private var published: Published? = null

        fun bindPublishedPicking(requestCode: Int): RawPhotoExport {
            check(published == null)
            val current = snapshot(initialDirectory, requireOnlyPhotoEntries = initialDirectory == null)
            val key = checkNotNull(current.directory) { "The chooser has no published journal directory" }
            val record = current.picking()
            check(record.resolutions == null) { "An unexpected native reservation already exists at PNG chooser publication" }
            val seed = RawPhotoExport(record.request.copyOf(), null)
            published = Published(key, requestCode, pickingId(seed), seed)
            return record
        }

        fun picking(requestCode: Int): RawPhotoExport {
            val authority = checkNotNull(published)
            check(authority.requestCode == requestCode) { "Different external PNG request code" }
            val record = boundSnapshot(authority).picking()
            check(pickingId(record) == authority.id) { "Different pending PHOTO request" }
            authority.seed.requireSame(record)
            return record
        }

        fun requireCompleted() {
            val current = boundSnapshot(checkNotNull(published))
            check(current.photo == null) { "A PHOTO request still has custody" }
            val reservations = current.resolutions
            check(reservations == null || reservations.contentEquals("{}".toByteArray(Charsets.UTF_8))) {
                "The native export reservation has no cleanup authority"
            }
        }

        private fun boundSnapshot(authority: Published): Snapshot = snapshot(authority.directory)

        private fun pickingId(record: RawPhotoExport): String {
            val raw = JSONObject(String(record.request, Charsets.UTF_8))
            check(raw.getInt("version") == 1 && raw.getString("workspace") == ExportWorkspace.PHOTO.name)
            check(raw.getString("phase") == PendingExportPhase.PICKING.name && !raw.has("destination"))
            check(raw.getString("mime") == "image/png" && raw.getString("recipe").isNotEmpty())
            val id = raw.getString("id")
            check(UUID.fromString(id).toString() == id)
            return id
        }

        private fun nativeDirectoryKey(path: Path): OwnedFileKey? {
            val stat = try {
                Os.lstat(path.toString())
            } catch (failure: ErrnoException) {
                if (failure.errno == OsConstants.ENOENT) return null
                throw failure
            }
            check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid()) {
                "Unknown native journal directory at " + path.fileName
            }
            return OwnedFileKey(stat.st_dev, stat.st_ino)
        }

        private fun attributes(parent: SecureDirectoryStream<Path>, name: Path): BasicFileAttributes? = try {
            checkNotNull(parent.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS))
                .readAttributes()
        } catch (_: NoSuchFileException) {
            null
        }

        private fun openDirectoryKey(parent: SecureDirectoryStream<Path>): Any {
            val actual = checkNotNull(parent.getFileAttributeView(BasicFileAttributeView::class.java)).readAttributes()
            check(actual.isDirectory)
            return checkNotNull(actual.fileKey())
        }

        private fun snapshot(
            expectedDirectory: DirectoryKey? = null,
            requireOnlyPhotoEntries: Boolean = false
        ): Snapshot =
            Files.newDirectoryStream(files).use { entries ->
                val root = entries as? SecureDirectoryStream<Path> ?: error("No secure native filesDir stream")
                val rootKey = openDirectoryKey(root)
                fun verifyRoot() {
                    val current = Files.readAttributes(files, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    check(current.isDirectory && current.fileKey() == rootKey && nativeDirectoryKey(files) == filesKey) {
                        "The native filesDir changed"
                    }
                }
                verifyRoot()
                val relative = directory.fileName
                val entry = attributes(root, relative)
                val nativeKey = nativeDirectoryKey(directory)
                if (entry == null) {
                    check(expectedDirectory == null) { "The published journal directory disappeared" }
                    check(nativeKey == null && attributes(root, relative) == null && nativeDirectoryKey(directory) == null) {
                        "Journal directory changed during the absence check"
                    }
                    verifyRoot()
                    return@use Snapshot(null, null, null)
                }
                check(entry.isDirectory && nativeKey != null) { "The native journal parent is unproven" }
                val key = DirectoryKey(nativeKey, checkNotNull(entry.fileKey()))
                check(expectedDirectory == null || key == expectedDirectory) { "The journal directory was replaced" }
                fun verifyDirectory() {
                    val current = attributes(root, relative)
                    check(current?.isDirectory == true && current.fileKey() == key.opened &&
                        nativeDirectoryKey(directory) == key.native) { "The native journal directory changed" }
                    verifyRoot()
                }
                root.newDirectoryStream(relative, NOFOLLOW_LINKS).use { journal ->
                    check(openDirectoryKey(journal) == key.opened) { "The journal directory changed during open" }
                    verifyDirectory()
                    val photoPath = files.fileSystem.getPath("PHOTO.json")
                    val resolutionPath = files.fileSystem.getPath("native-resolutions.json")
                    fun requireNoSidecars() {
                        for (name in listOf(photoPath, resolutionPath)) {
                            for (family in listOf("", ".save-pending", ".save-previous")) {
                                for (suffix in listOf("", ".bak", ".new")) {
                                    if (family.isEmpty() && suffix.isEmpty()) continue
                                    val sibling = files.fileSystem.getPath(name.toString() + family + suffix)
                                    check(attributes(journal, sibling) == null) { "Unsettled export record at " + sibling }
                                }
                            }
                        }
                    }
                    requireNoSidecars()
                    val photoEntry = attributes(journal, photoPath)
                    val resolutionEntry = attributes(journal, resolutionPath)
                    val photo = readRecord(journal, photoPath, photoEntry, 12_000_000L)
                    val resolutions = readRecord(journal, resolutionPath, resolutionEntry, 2048L)
                    requireNoSidecars()
                    verifyRecord(journal, photoPath, photoEntry)
                    verifyRecord(journal, resolutionPath, resolutionEntry)
                    if (requireOnlyPhotoEntries) {
                        val expected = setOfNotNull(photoPath.takeIf { photo != null },
                            resolutionPath.takeIf { resolutions != null })
                        check(journal.map { it.fileName }.toSet() == expected) {
                            "A newly published journal directory has an unexplained entry"
                        }
                    }
                    verifyDirectory()
                    Snapshot(key, photo, resolutions)
                }
            }

        private fun readRecord(
            journal: SecureDirectoryStream<Path>,
            name: Path,
            entry: BasicFileAttributes?,
            maxBytes: Long
        ): ByteArray? {
            if (entry == null) return null
            check(entry.isRegularFile && entry.fileKey() != null && entry.size() in 1L..maxBytes) {
                "Unowned raw export record at " + name
            }
            return journal.newByteChannel(name, setOf<OpenOption>(READ, NOFOLLOW_LINKS)).use { channel ->
                check(channel.size() == entry.size()) { "Raw export extent changed at " + name }
                val content = ByteArray(entry.size().toInt())
                val input = DataInputStream(Channels.newInputStream(channel))
                input.readFully(content)
                check(input.read() == -1 && channel.size() == entry.size()) { "Raw export extent changed at " + name }
                content
            }
        }

        private fun verifyRecord(journal: SecureDirectoryStream<Path>, name: Path, before: BasicFileAttributes?) {
            val after = attributes(journal, name)
            val unchanged = if (before == null) after == null
            else after?.isRegularFile == true && after.fileKey() == before.fileKey() &&
                after.size() == before.size() && after.lastModifiedTime() == before.lastModifiedTime()
            check(unchanged) { "Raw export authority changed at " + name }
        }
    }

    private data class OwnedFileKey(val device: Long, val inode: Long)

    private inner class OwnedExportDirectory(val directory: File) {
        private val parent = checkNotNull(directory.parentFile)
        private val parentKey = identity(parent, directory = true)
        private val key = identity(directory, directory = true)
        private val files = linkedMapOf<File, OwnedFileKey>()

        fun record(file: File) {
            check(file.parentFile == directory)
            check(files.put(file, identity(file, directory = false)) == null)
        }

        private fun verifyEntries(expected: Set<String>) {
            check(identity(parent, directory = true) == parentKey)
            check(identity(directory, directory = true) == key)
            check(files.keys.map { it.name }.toSet() == expected)
            check(directory.list()?.toSet() == expected) { "The invocation directory has an unexplained entry" }
            for ((file, capturedKey) in files) {
                check(identity(file, directory = false) == capturedKey)
            }
        }

        fun clean(expected: Map<String, ByteArray>) {
            verifyEntries(expected.keys)
            for (file in files.keys) {
                val bytes = expected.getValue(file.name)
                assertArrayEquals("Owned invocation file " + file.name, bytes,
                    readPlainFile(file.toPath(), bytes.size.toLong()))
            }
            verifyEntries(expected.keys)
            for (file in files.keys) Files.delete(file.toPath())
            Files.delete(directory.toPath())
        }

        private fun identity(file: File, directory: Boolean): OwnedFileKey {
            val stat = Os.lstat(file.path)
            val exactType = if (directory) OsConstants.S_ISDIR(stat.st_mode)
                else OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L
            check(exactType && stat.st_uid == Process.myUid()) { "Unowned fixture entry at " + file.name }
            return OwnedFileKey(stat.st_dev, stat.st_ino)
        }
    }

    private data class HistoryControls(val visible: Int, val enabled: Int)

    private data class PhotoSurface(
        val canvasState: String?, val canvasCount: Int, val canvasBounds: androidx.compose.ui.geometry.Rect?,
        val photoTools: Boolean, val undo: HistoryControls, val redo: HistoryControls
    )

    private data class RecoveryDialog(
        val decor: View, val root: View, val windowId: WindowId, val token: IBinder, val photo: PhotoSurface
    )

    private data class DelayedExportFrame(
        val ready: Boolean = false,
        val texts: List<String> = emptyList(),
        val canvasState: String? = null,
        val canvasCount: Int = 0,
        val photoTools: Boolean = false,
        val hasDialog: Boolean = false,
        val enabledHistory: Boolean = false,
        val proReady: Boolean = false,
        val canvasBounds: androidx.compose.ui.geometry.Rect? = null,
        val undo: HistoryControls = HistoryControls(0, 0),
        val redo: HistoryControls = HistoryControls(0, 0),
        val focus: String = ""
    ) {
        val photo get() = PhotoSurface(canvasState, canvasCount, canvasBounds, photoTools, undo, redo)

        fun hasText(text: String): Boolean = texts.count { it == text } == 1

        val emptyRegular: Boolean
            get() = ready && hasText(EMPTY_REGULAR) && EMPTY_PRO !in texts && canvasCount == 0 &&
                !photoTools && !hasDialog && !enabledHistory
    }

    private inner class OwnedDelayedExport {
        val photoJournal = OwnedPhotoJournal(context.filesDir.toPath())
        private var mounted: DelayedExportMount? = null
        var picking: PendingExport? = null
        var recreatedRequestCode: Int? = null
        var completedPng: ByteArray? = null

        fun install(activity: ComponentActivity, registry: DelayedPicker) {
            check(mounted == null)
            val next = DelayedExportMount(activity, registry)
            mounted = next
            next.install()
        }

        fun current(): DelayedExportMount = checkNotNull(mounted)

        fun drain() {
            val previous = mounted ?: return
            previous.drain()
            mounted = null
        }
    }

    private inner class DelayedExportMount(
        val activity: ComponentActivity,
        private val registry: DelayedPicker
    ) {
        private val lifetime = Job()
        private val write = AtomicReference<HeldPngWrite?>()
        val completed = AtomicInteger()
        private val proObservers = mutableMapOf<Any, RegularEmptyProBackReady>()
        private var view: ComposeView? = null
        private var recomposer: Recomposer? = null
        private var token: IBinder? = null
        private var composed = false
        private var drainAttempted = false
        private val recoveryBackRunning = AtomicBoolean(false)

        fun install() {
            val until = exportDeadline()
            onExportMain(until) {
                val host = ComposeView(activity)
                view = host
                val owner = host.createLifecycleAwareWindowRecomposer(AndroidUiDispatcher.Main + lifetime, activity.lifecycle)
                recomposer = owner
                host.setParentCompositionContext(owner)
                activity.addContentView(host,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                check(host.isAttachedToWindow && host.findViewTreeLifecycleOwner() === activity)
                host.setContent {
                    CompositionLocalProvider(
                        LocalActivityResultRegistryOwner provides registry,
                        LocalRegularPngFirstWrite provides { request, destination, length ->
                            checkNotNull(write.get()) { "PNG delivery did not have a fixture-owned hold" }
                                .reached(request, destination, length)
                        },
                        LocalRegularEmptyProBackReadiness provides { mount, ready ->
                            if (ready == null) proObservers.remove(mount)
                            else {
                                check(ready.mountToken === mount)
                                proObservers[mount] = ready
                            }
                        }
                    ) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(onNativeExportStage = { stage ->
                                if (stage == "Completion acknowledged") completed.incrementAndGet()
                            })
                        }
                    }
                    SideEffect { composed = true }
                }
            }
            awaitFrame(until)
        }

        fun armWrite(pending: PendingExport, output: Uri, until: Long): HeldPngWrite =
            HeldPngWrite(pending, output, until).also { check(write.compareAndSet(null, it)) }

        private fun sameWindow(host: ComposeView, window: IBinder): Boolean =
            view === host && host.isAttachedToWindow && host.isShown && host.windowToken === window &&
                host.findViewTreeLifecycleOwner() === activity && host.width > 0 && host.height > 0

        private fun activityHasInput(child: View): Boolean {
            val host = view ?: return false
            val window = token ?: return false
            val decor = activity.window.decorView
            val id = decor.windowId ?: return false
            return composed && sameWindow(host, window) && child.isAttachedToWindow &&
                child.isShown && child.windowToken === window && child.rootView === decor &&
                host.rootView === decor && decor.windowToken === window &&
                host.windowId == id && child.windowId == id &&
                decor.display?.displayId == Display.DEFAULT_DISPLAY &&
                activity.lifecycle.currentState == Lifecycle.State.RESUMED && activity.hasWindowFocus() &&
                decor.hasWindowFocus() && host.hasWindowFocus() && child.hasWindowFocus() && id.isFocused
        }

        fun requireForeground() {
            val child = semanticsRoot()?.view
            check(child != null && activityHasInput(child)) {
                "The recreated export host does not own the active window. " + focusSample(child)
            }
        }

        fun requireUndelivered(requestCode: Int) {
            assertEquals(requestCode, registry.exportRequestCode)
            assertEquals("Restored registry launch count", 0, registry.launches)
            assertEquals("Restored registry delivery count", 0, registry.deliveries)
            assertEquals("Export completion count", 0, completed.get())
        }

        fun awaitFrame(until: Long) {
            val committed = CountDownLatch(1)
            while (committed.count != 0L) {
                val registered = onExportMain(until) {
                    val host = checkNotNull(view)
                    val window = host.windowToken
                    if (!composed || window == null || !sameWindow(host, window)) false
                    else {
                        check(host.isHardwareAccelerated && host.viewTreeObserver.isAlive)
                        host.viewTreeObserver.registerFrameCommitCallback {
                            Handler(Looper.getMainLooper()).post {
                                if (sameWindow(host, window) && composed) {
                                    token = window
                                    committed.countDown()
                                }
                            }
                        }
                        host.postInvalidateOnAnimation()
                        true
                    }
                }
                if (registered) {
                    check(committed.await(remainingExport(until), TimeUnit.MILLISECONDS)) {
                        "The owned export generation did not commit a frame"
                    }
                } else SystemClock.sleep(minOf(16L, remainingExport(until)))
            }
        }

        private fun semanticsRoot(): ViewRootForTest? {
            val host = view ?: return null
            val window = token ?: return null
            if (!composed || !sameWindow(host, window) || host.childCount != 1) return null
            val child = host.getChildAt(0)
            val root = child as? ViewRootForTest ?: return null
            return root.takeIf { it.view === child && child.isAttachedToWindow && child.windowToken === window }
        }

        private fun focusSample(child: View?): String {
            val host = view
            val decor = activity.window.decorView
            val focused = WindowInspector.getGlobalWindowViews().filter {
                it.isAttachedToWindow && (it.hasWindowFocus() || it.windowId?.isFocused == true)
            }.map {
                it.javaClass.simpleName + "@" + System.identityHashCode(it) + "/display=" + it.display?.displayId +
                    "/window=" + it.windowId + "/client=" + it.hasWindowFocus() + "/server=" + it.windowId?.isFocused
            }
            return "lifecycle=" + activity.lifecycle.currentState + ", activity=" + activity.hasWindowFocus() +
                ", decor=" + decor.hasWindowFocus() + ", host=" + host?.hasWindowFocus() +
                ", child=" + child?.hasWindowFocus() + ", windowId=" + decor.windowId +
                ", server=" + decor.windowId?.isFocused + ", focusedRoots=" + focused
        }

        private fun dialogContentIn(view: View): List<View> {
            if (view is ViewRootForTest) return if (view.view === view) listOf(view) else emptyList()
            if (view !is ViewGroup) return emptyList()
            return (0 until view.childCount).flatMap { dialogContentIn(view.getChildAt(it)) }
        }

        private fun recoveryDialog(frame: DelayedExportFrame): RecoveryDialog? {
            val host = view ?: return null
            val activityDecor = activity.window.decorView
            val hostToken = token ?: return null
            if (!sameWindow(host, hostToken) || host.rootView !== activityDecor ||
                host.display?.displayId != Display.DEFAULT_DISPLAY || activity.lifecycle.currentState != Lifecycle.State.RESUMED ||
                Process.myUserHandle() != UserHandle.getUserHandleForUid(0) ||
                frame.canvasCount != 1 || frame.canvasState != "Editing controls shown" ||
                !frame.photoTools || frame.hasDialog) return null

            val decor = WindowInspector.getGlobalWindowViews().singleOrNull {
                it !== activityDecor && it.isAttachedToWindow && it.isShown && it.hasWindowFocus() &&
                    it.windowId?.isFocused == true && it.display?.displayId == Display.DEFAULT_DISPLAY
            } ?: return null
            val root = dialogContentIn(decor).singleOrNull {
                it.isAttachedToWindow && it.isShown && it.hasWindowFocus() && it.rootView === decor &&
                    it.windowToken != null && it.windowToken === decor.windowToken && it.windowToken !== hostToken &&
                    it.windowId == decor.windowId && it.findViewTreeLifecycleOwner() === activity
            } ?: return null
            val provider = root.parent as? DialogWindowProvider ?: return null
            val layout = provider as? View ?: return null
            val window = provider.window
            if (window.decorView !== decor || !layout.isShown || layout.rootView !== decor) return null
            if (window.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0) return null

            val dialog = root as ViewRootForTest
            val nodes = visibleNodes(dialog)
            val title = hasText("Resume export", substring = false)
            val retry = hasText("Retry export", substring = false) and isEnabled()
            val discard = hasText("Discard request", substring = false) and isEnabled()
            if (nodes.count { title.matches(it) } != 1 || nodes.count { retry.matches(it) } != 1 ||
                nodes.count { discard.matches(it) } != 1 || nodes.none { isDialog().matches(it) }) return null

            return RecoveryDialog(decor, root, checkNotNull(decor.windowId), checkNotNull(decor.windowToken), frame.photo)
        }

        fun awaitRecoveryDialog(until: Long): RecoveryDialog {
            var latest = DelayedExportFrame()
            try {
                while (true) {
                    val dialog = onExportMain(until) {
                        latest = readFrame()
                        recoveryDialog(latest)
                    }
                    if (dialog != null) return dialog
                    SystemClock.sleep(minOf(16L, remainingExport(until)))
                }
            } catch (failure: Throwable) {
                failure.addSuppressed(AssertionError("No exact focused Resume export dialog; frame=" + latest))
                throw failure
            }
        }

        fun dismissRecoveryWithNativeBack(until: Long, expected: RecoveryDialog) {
            val nextAction = AtomicInteger(KeyEvent.ACTION_DOWN)
            val workerFailure = AtomicReference<Throwable?>()
            check(recoveryBackRunning.compareAndSet(false, true))
            val task = FutureTask<Unit> {
                try {
                    remainingExport(until)
                    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                    val downTime = SystemClock.uptimeMillis()
                    fun inject(action: Int, next: Int) {
                        onExportMain(until) {
                            val frame = readFrame()
                            check(recoveryDialog(frame) == expected) {
                                "Resume export lost its focused window before native Back action " + action +
                                    "; frame=" + frame
                            }
                        }
                        val key = KeyEvent(downTime, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK,
                            0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM,
                            InputDevice.SOURCE_KEYBOARD)
                        remainingExport(until)
                        check(nextAction.compareAndSet(action, next)) { "Recovery Back admission closed" }
                        remainingExport(until)
                        check(automation.injectInputEvent(key, true)) {
                            "Android declined native recovery Back action " + action
                        }
                    }
                    inject(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)
                    inject(KeyEvent.ACTION_UP, -1)
                } catch (failure: Throwable) {
                    workerFailure.set(failure)
                    throw failure
                } finally {
                    recoveryBackRunning.set(false)
                }
            }
            try {
                Thread(task, "GzResumeExportNativeBack").apply {
                    isDaemon = true
                    start()
                }
            } catch (failure: Throwable) {
                nextAction.set(-1)
                recoveryBackRunning.set(false)
                throw failure
            }
            try {
                task.get(remainingExport(until), TimeUnit.MILLISECONDS)
                remainingExport(until)
            } catch (failure: ExecutionException) {
                throw failure.cause ?: failure
            } catch (failure: Throwable) {
                val first = workerFailure.get() ?: throw failure
                if (failure !== first) first.addSuppressed(failure)
                throw first
            } finally {
                nextAction.set(-1)
            }
        }

        fun currentReadyPro(): RegularEmptyProBackReady? {
            val root = semanticsRoot() ?: return null
            return proObservers.values.singleOrNull { it.host === root.view && it.isCurrent() }
        }

        private fun visibleNodes(root: ViewRootForTest) =
            root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
                .filter { node ->
                    node.layoutInfo.isAttached && node.layoutInfo.isPlaced &&
                        node.boundsInWindow.width > 0f && node.boundsInWindow.height > 0f
                }

        fun readFrame(): DelayedExportFrame {
            val root = semanticsRoot() ?: return DelayedExportFrame(focus = focusSample(null))
            val nodes = visibleNodes(root)
            val labels = hasContentDescription(PHOTO_CANVAS, substring = false)
            val canvases = nodes.filter { labels.matches(it) }
            val canvas = canvases.singleOrNull()
            fun history(name: String): HistoryControls {
                val label = hasContentDescription(name, substring = false)
                val controls = nodes.filter { label.matches(it) }
                return HistoryControls(controls.size, controls.count { isEnabled().matches(it) })
            }
            val undo = history("Undo")
            val redo = history("Redo")
            return DelayedExportFrame(
                ready = activityHasInput(root.view),
                texts = nodes.flatMap {
                    if (SemanticsProperties.Text in it.config) it.config[SemanticsProperties.Text].map { part -> part.text }
                    else emptyList()
                },
                canvasState = canvas?.config?.let {
                    if (SemanticsProperties.StateDescription in it) it[SemanticsProperties.StateDescription] else null
                },
                canvasCount = canvases.size,
                photoTools = nodes.any { hasTestTag("photo-tools").matches(it) },
                hasDialog = nodes.any { isDialog().matches(it) },
                enabledHistory = undo.enabled != 0 || redo.enabled != 0,
                proReady = currentReadyPro() != null,
                canvasBounds = canvas?.boundsInWindow,
                undo = undo,
                redo = redo,
                focus = focusSample(root.view)
            )
        }

        fun await(until: Long, reason: String, condition: DelayedExportFrame.() -> Boolean) {
            var latest = DelayedExportFrame()
            try {
                while (true) {
                    if (onExportMain(until) {
                            latest = readFrame()
                            latest.condition()
                        }) return
                    SystemClock.sleep(minOf(16L, remainingExport(until)))
                }
            } catch (failure: Throwable) {
                failure.addSuppressed(AssertionError(reason + ", activity=" +
                    System.identityHashCode(activity) + ", frame=" + latest))
                throw failure
            }
        }

        fun drain() {
            check(!drainAttempted) { "The prior export lifetime drain was unconfirmed" }
            drainAttempted = true
            write.get()?.release()
            val until = exportDeadline()
            val owner = onExportMain(until) {
                var first: Throwable? = null
                fun close(action: () -> Unit) {
                    try {
                        action()
                    } catch (failure: Throwable) {
                        val primary = first
                        if (primary == null) first = failure
                        else if (failure !== primary) primary.addSuppressed(failure)
                    }
                }
                close { registry.disarm() }
                view?.let { host ->
                    close {
                        (host.parent as? ViewGroup)?.removeView(host)
                        check(!host.isAttachedToWindow)
                    }
                    close { host.disposeComposition() }
                }
                close { recomposer?.cancel() }
                close { lifetime.cancel() }
                first?.let { throw it }
                checkNotNull(recomposer)
            }
            runBlocking {
                withTimeout(remainingExport(until)) {
                    owner.currentState.first { it == Recomposer.State.ShutDown }
                    lifetime.join()
                }
            }
            check(!recoveryBackRunning.get()) { "The recovery Back input call has not drained" }
            check(write.get() == null || completed.get() == 1) {
                "The dispatched provider write has no acknowledged close; retaining its files"
            }
        }
    }

    private fun withDelayedExport(
        owned: OwnedDelayedExport? = null,
        test: (DelayedPicker, Uri, Uri, Uri) -> Unit
    ) {
        if (owned == null) journal.read(ExportWorkspace.PHOTO)?.let { journal.discard(it) }
        // These Regular PNG documents need stable resolver reads after Activity recreation.
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        if (owned != null) check(Files.isDirectory(providerRoot.toPath(), NOFOLLOW_LINKS))
        val directory = Files.createTempDirectory(providerRoot.toPath(), "gz-delayed-export-").toFile()
        val ownedDirectory = owned?.let { OwnedExportDirectory(directory) }
        fun document(name: String): Uri {
            val file = File(directory, name).apply { check(createNewFile()) }
            ownedDirectory?.record(file)
            return FileProvider.getUriForFile(context, "${context.packageName}.hdrmerge", file)
        }
        var primary: Throwable? = null
        var cleanupBytes: Map<String, ByteArray>? = null
        try {
            val source = document("recovery-source.png")
            fun readSource(): ByteArray = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val destination = document("recovery-export.png")
            val duplicate = document("recovery-unrelated.png")
            val original = Bitmap.createBitmap(IntArray(256 * 128) { index ->
                if (index % 256 < 128) Color.RED else Color.BLUE
            }, 256, 128, Bitmap.Config.ARGB_8888)
            writeSource(source, original, publishMedia = false)
            val originalBytes = readSource()
            listOf(destination, duplicate).forEach { uri ->
                resolver.openOutputStream(uri)!!.use { it.write(SENTINEL) }
            }
            val registry = DelayedPicker(source)
            if (owned == null) rule.setContent { Workspace(registry) }
            else owned.install(rule.activity, registry)
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("New Photo").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("photo-tools").performScrollToNode(hasText("Crop"))
            rule.onNodeWithText("Crop").performClick()
            rule.onNodeWithTag("crop-transforms").performScrollToNode(hasText("Flip horizontal"))
            rule.onNodeWithText("Flip horizontal").performClick()
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Export image…").performClick()
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
            rule.onNodeWithText("Save PNG").performClick()
            val requestCode = rule.runOnIdle {
                assertEquals(1, registry.launches)
                registry.exportRequestCode
            }
            val seedRaw = owned?.photoJournal?.bindPublishedPicking(checkNotNull(requestCode))
            val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            assertEquals(PendingExportPhase.PICKING, pending.phase)
            if (seedRaw != null) {
                seedRaw.requirePicking(pending)
                seedRaw.requireSame(checkNotNull(owned).photoJournal.picking(checkNotNull(requestCode)))
            }

            assertArrayEquals(originalBytes, readSource())
            owned?.picking = pending
            val restoredPicker = recreateWithPendingPicker(registry, source, owned)
            assertArrayEquals(originalBytes, readSource())
            if (owned == null) assertEquals(pending.id, journal.read(ExportWorkspace.PHOTO)?.id)
            test(restoredPicker, source, destination, duplicate)
            assertArrayEquals(originalBytes, readSource())
            if (owned != null) cleanupBytes = mapOf(
                "recovery-source.png" to originalBytes,
                "recovery-export.png" to checkNotNull(owned.completedPng),
                "recovery-unrelated.png" to SENTINEL
            )
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            if (owned == null) {
                journal.read(ExportWorkspace.PHOTO)?.let { journal.discard(it) }
                check(directory.deleteRecursively())
            } else {
                try {
                    owned.drain()
                    if (primary == null) {
                        val bytes = checkNotNull(cleanupBytes)
                        val custody = checkNotNull(ownedDirectory)
                        owned.photoJournal.requireCompleted()
                        custody.clean(bytes)
                    }
                } catch (cleanup: Throwable) {
                    val first = primary ?: throw cleanup
                    if (cleanup !== first) first.addSuppressed(cleanup)
                }
            }
        }
    }

    private fun recreateWithPendingPicker(
        registry: DelayedPicker,
        source: Uri,
        owned: OwnedDelayedExport? = null
    ): DelayedPicker {
        val oldActivity = rule.activity
        val registryState = Bundle()
        val snapshot = {
            registry.activityResultRegistry.onSaveInstanceState(registryState)
            requireNotNull(registry.exportRequestCode)
        }
        val externalRequestCode = if (owned == null) rule.runOnIdle(snapshot)
            else onExportMain(exportDeadline(), snapshot)
        owned?.drain()
        rule.activityRule.scenario.recreate()
        owned?.recreatedRequestCode = externalRequestCode
        val restoredPicker = DelayedPicker(source, externalRequestCode, trackDeliveries = owned != null)
        var recreated: ComponentActivity? = null
        rule.activityRule.scenario.onActivity { activity ->
            assertNotSame(oldActivity, activity)
            restoredPicker.activityResultRegistry.onRestoreInstanceState(registryState)
            if (owned == null) activity.setContent { Workspace(restoredPicker) }
            else recreated = activity
        }
        if (owned == null) {
            rule.waitForIdle()
            rule.runOnIdle { assertEquals(0, restoredPicker.launches) }
        } else {
            owned.install(checkNotNull(recreated), restoredPicker)
            onExportMain(exportDeadline()) { assertEquals(0, restoredPicker.launches) }
        }
        return restoredPicker
    }

    private fun writeSource(uri: Uri, bitmap: Bitmap, publishMedia: Boolean = true) {
        try {
            resolver.openOutputStream(uri)!!.use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
        if (publishMedia) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        }
    }

    private fun createMedia(name: String): Uri = requireNotNull(
        resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        })
    )

    private companion object {
        const val EXPORT_WAIT_MS = 15_000L
        const val PHOTO_CANVAS = "Photo editing canvas. Tap to hide or show tools."
        const val EMPTY_REGULAR = "Choose Options → New Photo to begin."
        const val EMPTY_PRO = "Open a photo or create a canvas from Options."
        const val EXPORT_WAIT = "Finish the export before leaving this photo."
        val SENTINEL = byteArrayOf(12, 34, 56, 78)
    }
}

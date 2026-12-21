package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Display
import android.view.View
import android.view.Window
import android.view.WindowId
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoSource
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifPhotoCaptionAccessibilityTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val resolver get() = context.contentResolver
    private val rootFile get() = File(context.filesDir, "gz_gif_last_root")
    private val exportJournal get() = File(context.filesDir, "pending-exports/GIF.json")

    private data class NamedBytes(val payload: ByteArray, val identity: ByteArray)
    private data class History(val owner: String, val name: String, val route: String,
                               val selected: String, val recipe: String)
    private data class Original(val bytes: Long, val sha256: String)
    private data class Root(val bytes: ByteArray, val revision: Long, val tool: String,
                            val current: History, val saved: NamedProjectRef, val sources: Map<String, Original>,
                            val savedRecipe: String, val undo: List<History>, val redo: List<History>)

    private enum class Surface { ACTIVITY, POPUP, DIALOG }
    private enum class GifEntry { EMPTY_VIDEO, NAMED_PHOTO }

    private data class Host(
        val activity: MainActivity, val window: Window, val decor: View, val token: IBinder,
        val focus: WindowId, val frame: Rect, val densityDpi: Int
    )

    private data class NativeWindow(
        val view: View, val decor: View, val token: IBinder, val focus: WindowId, val id: Int
    )

    private data class GifEditor(
        val window: NativeWindow, val layout: LayoutInfo, val optionsId: Int, val bodyId: Int,
        val frame: Rect, val contentFrame: Rect
    )

    private data class Target(
        val window: NativeWindow, val actionId: Int, val bounds: Rect, val labelBounds: Rect,
        val visibleFrame: Rect
    )

    @Test
    fun compactNamedPhotoCaptionCancelPreservesOwner() {
        assertTrue("This check requires an exclusive fresh API 29 or 35 emulator",
            (Build.VERSION.SDK_INT == 29 || Build.VERSION.SDK_INT == 35) &&
                (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"))
        val automation = instrumentation.uiAutomation
        assertEquals("0", ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand("am get-current-user")).bufferedReader().use { it.readText().trim() })
        assertAbsentFamily(rootFile)
        assertAbsentFamily(exportJournal)

        val name = "Caption cancel " + UUID.randomUUID().toString().take(12)
        val colors = listOf(Color.RED, Color.BLUE)
        val uris = listOf(publishPhoto("gz-recover-red.png", colors[0]), publishPhoto("gz-recover-blue.png", colors[1]))
        assertEquals("Two distinct returned original URIs", 2, uris.toSet().size)
        val originals = uris.associateWith(::readOriginal)
        val frames = uris.mapIndexed { index, uri ->
            val raw = originals.getValue(uri)
            assertDecodedPhoto(raw, colors[index])
            val source = GifPhotoSource.verify(context, uri, expected = null, checkActive = {})
            assertEquals("Exact original bytes at the verified URI", Original(raw.size.toLong(), sha(raw)),
                Original(source.bytes, source.sha256))
            assertEquals(32, source.size.width)
            assertEquals(32, source.size.height)
            GifPhotoFrame(UUID.randomUUID().toString(), uri.toString(), 450, source)
        }
        val sourceProof = originals.map { (uri, raw) -> uri.toString() to Original(raw.size.toLong(), sha(raw)) }.toMap()
        assertEquals("Distinct original PNG hashes", 2, sourceProof.values.map { it.sha256 }.toSet().size)
        val forward = GifDocument(frames = uris.map(Uri::toString), delayMs = 450,
            size = GifSize.SMALL, forever = false, photoTrack = GifPhotoTrack(frames))
        val forwardRecipe = GifStore.encodeRecovery(forward)
        val saved = synchronized(GifStore) {
            val (payload, identity) = namedPaths(name)
            assertAbsentFamily(payload)
            assertAbsentFamily(identity)
            (GifStore.saveNamed(context, ProjectSaveIntent.Create(name), forward) as ProjectSaveResult.Saved).project
        }
        assertEquals(name, saved.name)
        val originalNamed = namedBytes(saved)
        assertArrayEquals(GifStore.encode(forward).toByteArray(Charsets.UTF_8), originalNamed.payload)

        val service = requireNotNull(automation.serviceInfo)
        service.flags = service.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = service

        // The check-only, disposable guest retains the raw project and both originals through
        // Activity destruction and VM retirement, including on an incomplete action.
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val (startHost, chooserButton) = setupClick(automation, activity,
                ActionScope(Surface.ACTIVITY, hasContentDescription("Choose editing workspace", substring = false)),
                "workspace chooser")
            setupClick(automation, activity,
                ActionScope(Surface.POPUP, exactText("GIF maker"),
                    listOf(exactText("Photo editing"), exactText("Collage maker"))),
                "GIF workspace", startHost, after = chooserButton)
            val (host, preOpen) = await("placed compact empty GIF editor before the named Open", 20_000) { cutoff ->
                val sameActivity = onMain(cutoff) { measureHost(activity) } ?: return@await null
                val editor = measureGifEditor(automation, sameActivity, GifEntry.EMPTY_VIDEO, cutoff) ?: return@await null
                sameActivity to editor
            }
            val (_, optionsButton) = setupClick(automation, activity,
                ActionScope(Surface.ACTIVITY, hasTestTag("workspace-options")), "GIF Options before Open", host) { cutoff ->
                check(measureGifEditor(automation, host, GifEntry.EMPTY_VIDEO, cutoff) == preOpen) {
                    "The measured empty GIF editor changed before Options"
                }
            }
            val (_, openPopup) = setupClick(automation, activity,
                ActionScope(Surface.POPUP, exactText("Open project…"),
                    listOf(hasTestTag("workspace-command-open_secondary_media")),
                    row = hasTestTag("workspace-command-open_project")),
                "named Open", host, after = optionsButton) { cutoff ->
                check(attachedEditor(host, preOpen, cutoff)) { "The mounted empty GIF editor changed behind Options" }
            }
            setupClick(automation, activity,
                ActionScope(Surface.DIALOG, exactText(name), listOf(exactText("Saved GIF projects"))),
                "exact named GIF", host, after = openPopup, priorMustClose = true) { cutoff ->
                check(attachedEditor(host, preOpen, cutoff)) { "The mounted empty GIF editor changed behind the named shelf" }
                assertCustody(saved, originalNamed, originals)
            }

            val (initial, photoEditor) = await("placed compact editor and acknowledged named PHOTO owner", 25_000) { cutoff ->
                val editor = measureGifEditor(automation, host, GifEntry.NAMED_PHOTO, cutoff) ?: return@await null
                val authority = readRoot()?.takeIf {
                    it.current.recipe == forwardRecipe && it.saved == saved &&
                        it.current.route == "PHOTOS" && it.current.selected == frames.first().id
                } ?: return@await null
                authority to editor
            }
            assertEquals("PHOTOS", initial.current.route)
            assertEquals(name, initial.current.name)
            assertEquals(frames.first().id, initial.current.selected)
            assertEquals(forwardRecipe, initial.savedRecipe)
            assertEquals(sourceProof, initial.sources)
            assertTrue(initial.redo.isEmpty())
            assertCustody(saved, originalNamed, originals)
            assertAbsentFamily(exportJournal)

            val main = clickNative(automation, host, Surface.ACTIVITY, "Tools", expectedEditor = photoEditor,
                atAction = {
                    assertAbsentFamily(exportJournal)
                    assertCustody(saved, originalNamed, originals)
                    assertExactPhotoRoot(initial, "before Tools")
                })
            val popup = clickNative(automation, host, Surface.POPUP, "Captions", after = main,
                revealScope = ActionScope(Surface.POPUP, exactText("Captions"),
                    listOf(exactText("Photos"), exactText("Output colors"))),
                underlyingEditor = photoEditor,
                atAction = {
                    assertAbsentFamily(exportJournal)
                    assertCustody(saved, originalNamed, originals)
                    assertExactPhotoRoot(initial, "before Captions")
                })
            val captions = await("popup closed and the same owner acknowledged Captions", 25_000) { cutoff ->
                if (!closed(automation, popup, cutoff) || !hostReady(automation, host, cutoff)) return@await null
                readRoot()?.takeIf { it.tool == "CAPTIONS" }
            }
            assertEquals("Only the deck may change", initial.copy(bytes = captions.bytes, tool = "CAPTIONS"), captions)
            assertCustody(saved, originalNamed, originals)

            val add = clickNative(automation, host, Surface.ACTIVITY, "Add timed caption", after = popup,
                atAction = { assertCaptionCustody(captions, saved, originalNamed, originals) })
            val dialog = clickNative(automation, host, Surface.DIALOG, "Cancel", after = add,
                atAction = { assertCaptionCustody(captions, saved, originalNamed, originals) })

            val restoredCaptionAction = ActionScope(Surface.ACTIVITY, exactText("Add timed caption"))
            val cancelAdmission = ActionAdmission("caption editor detached and same mounted PHOTO preview regained focus")
            await(cancelAdmission.status(), 25_000, cancelAdmission::status) { cutoff ->
                cancelAdmission.stage = "waiting for the exact caption dialog and window to detach"
                if (!closed(automation, dialog, cutoff)) return@await null
                cancelAdmission.stage = "waiting for the same focused named PHOTO editor"
                val restoredEditor = measureGifEditor(automation, host, GifEntry.NAMED_PHOTO, cutoff) ?: return@await null
                check(restoredEditor == photoEditor) { "Cancel did not return to the original mounted PHOTO editor" }
                val ready = readScopedAction(automation, host, restoredCaptionAction, cutoff, cancelAdmission)
                    ?.visibleTarget ?: return@await null
                if (ready.window != restoredEditor.window ||
                    systemFocus(automation, ready.window)?.contains(ready.bounds) != true) return@await null
                assertCaptionCustody(captions, saved, originalNamed, originals)
                Unit
            }
        }
    }

    private fun assertCaptionCustody(
        expected: Root, named: NamedProjectRef, namedBytes: NamedBytes, originals: Map<Uri, ByteArray>
    ) {
        assertAbsentFamily(exportJournal)
        assertExactPhotoRoot(expected, "across editor open and Cancel")
        assertCustody(named, namedBytes, originals)
    }

    private fun assertExactPhotoRoot(expected: Root, checkpoint: String) {
        val observed = requireNotNull(readRoot()) { "The mounted PHOTO recovery authority disappeared $checkpoint" }
        assertArrayEquals("Exact acknowledged PHOTO root $checkpoint", expected.bytes, observed.bytes)
        assertEquals(expected.copy(bytes = observed.bytes), observed)
    }

    private fun exactText(label: String) = hasText(label, substring = false)

    private data class ActionScope(
        val surface: Surface,
        val label: SemanticsMatcher,
        val anchors: List<SemanticsMatcher> = emptyList(),
        val row: SemanticsMatcher? = null
    )

    private data class ActionSlot(
        val window: NativeWindow, val roleId: Int?, val labelId: Int, val actionId: Int, val scrollId: Int?
    )

    private data class MeasuredAction(
        val slot: ActionSlot, val row: Rect, val viewport: Rect, val scroll: Float?, val maxScroll: Float?,
        val visibleTarget: Target?
    ) {
        fun sameRevealSlot(other: MeasuredAction): Boolean =
            slot == other.slot && viewport == other.viewport && maxScroll == other.maxScroll &&
                row.left == other.row.left && row.right == other.row.right && row.height() == other.row.height()

        fun gap(direction: Float): Int =
            (if (direction > 0f) row.bottom - viewport.bottom else viewport.top - row.top).coerceAtLeast(0)

        fun revealDistance(): Float? {
            val position = scroll ?: return null
            val maximum = maxScroll ?: return null
            if (visibleTarget != null || !position.isFinite() || !maximum.isFinite() || position !in 0f..maximum ||
                row.height() > viewport.height() || row.left < viewport.left || row.right > viewport.right) return null
            return when {
                gap(-1f) > 0 && position > 0f -> -minOf(gap(-1f).toFloat(), position)
                gap(1f) > 0 && position < maximum -> minOf(gap(1f).toFloat(), maximum - position)
                else -> null
            }
        }
    }

    private data class Reveal(val before: MeasuredAction, val distance: Float, var progress: MeasuredAction? = null) {
        val direction = if (distance > 0f) 1f else -1f
    }

    private class ActionAdmission(private val description: String) {
        var stage = "no focused default-display app surface"
        var reveal: Reveal? = null
        fun status() = "$description ($stage)"
    }

    private fun readScopedAction(
        automation: UiAutomation, host: Host, scope: ActionScope, cutoff: Long, admission: ActionAdmission,
        after: NativeWindow? = null, dispatch: ((MeasuredAction, SemanticsNode, SemanticsNode?) -> Unit)? = null
    ): MeasuredAction? {
        admission.stage = "no unique focused default-display app window"
        val activeId = withWindows(automation) { windows ->
            val focused = windows.singleOrNull { it.isFocused } ?: return@withWindows null
            focused.id.takeIf { it >= 0 && focused.isActive && focused.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        } ?: return null
        val roots = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes(false)
            .mapNotNull { it.root as? ViewRootForTest }.distinct()
        return onMain(cutoff) {
            admission.stage = "wrong Activity, viewport or active surface"
            if (measureHost(host.activity) != host) return@onMain null
            val (root, window) = roots.mapNotNull { candidate ->
                val native = focusedWindow(candidate.view) ?: return@mapNotNull null
                if (native.id == activeId && native.view.findViewTreeLifecycleOwner() === host.activity &&
                    configMatches(native.view, host)) candidate to native else null
            }.singleOrNull() ?: return@onMain null
            val activitySurface = window.decor === host.decor && window.token === host.token && window.focus == host.focus
            if (activitySurface != (scope.surface == Surface.ACTIVITY) ||
                after != null && (window.id == after.id || window.decor === after.decor || window.token === after.token) ||
                root.hasPendingMeasureOrLayout) return@onMain null
            if (scope.surface == Surface.DIALOG) {
                val dialog = generateSequence(window.view) { it.parent as? View }
                    .filterIsInstance<DialogWindowProvider>().singleOrNull()
                if (dialog?.window?.decorView !== window.decor) return@onMain null
            }
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
            val role = when (scope.surface) {
                Surface.ACTIVITY -> null
                Surface.POPUP -> nodes.singleOrNull { isPopup().matches(it) } ?: return@onMain null
                Surface.DIALOG -> nodes.singleOrNull { isDialog().matches(it) } ?: return@onMain null
            }
            val scoped = nodes.filter { node ->
                if (role != null) generateSequence(node) { it.parent }.any { it.id == role.id }
                else !(hasAnyAncestor(isPopup()) or hasAnyAncestor(isDialog())).matches(node)
            }
            if (scope.anchors.any { anchor -> scoped.count { anchor.matches(it) } != 1 }) return@onMain null
            val matches = scoped.filter { scope.label.matches(it) }
            admission.stage = when (matches.size) {
                0 -> "exact row is missing on the current surface"
                1 -> "exact row lacks the current action matcher"
                else -> "duplicate exact rows on the current surface"
            }
            val label = matches.singleOrNull() ?: return@onMain null
            val identities = scoped.mapTo(mutableSetOf()) { it.id }
            val ancestry = generateSequence(label) { it.parent }.takeWhile { it.id in identities }.toList()
            val action = ancestry.firstOrNull { it.config.contains(SemanticsActions.OnClick) } ?: return@onMain null
            if (scope.row != null && !scope.row.matches(action)) return@onMain null
            admission.stage = "exact current row is disabled"
            if (!isEnabled().matches(action)) return@onMain null
            val scroll = ancestry.dropWhile { it.id != action.id }.drop(1).firstOrNull {
                it.config.contains(SemanticsActions.ScrollBy) &&
                    it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }
            val range = scroll?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            if (range?.reverseScrolling == true) return@onMain null
            val offset = range?.value?.invoke()
            val maximum = range?.maxValue?.invoke()

            admission.stage = "exact action or label is not laid out in its current viewport"
            fun placed(node: SemanticsNode): Boolean =
                node.layoutInfo.isAttached && node.layoutInfo.isPlaced && !node.layoutInfo.isDeactivated &&
                    node.layoutInfo.coordinates.isAttached
            if (!placed(action) || !placed(label) || (scroll != null && !placed(scroll))) return@onMain null
            val origin = IntArray(2).also(window.view::getLocationOnScreen)
            fun fromRoot(bounds: androidx.compose.ui.geometry.Rect) = Rect(
                origin[0] + bounds.left.roundToInt(), origin[1] + bounds.top.roundToInt(),
                origin[0] + bounds.right.roundToInt(), origin[1] + bounds.bottom.roundToInt()
            )
            val coordinates = action.layoutInfo.coordinates
            val position = coordinates.localToRoot(Offset.Zero)
            if (!position.x.isFinite() || !position.y.isFinite()) return@onMain null
            val left = origin[0] + position.x.roundToInt()
            val top = origin[1] + position.y.roundToInt()
            val rowBounds = Rect(left, top, left + coordinates.size.width, top + coordinates.size.height)
            val viewport = Rect().also(window.decor::getWindowVisibleDisplayFrame)
            if (!viewport.intersect(host.frame) || (scroll != null && !viewport.intersect(fromRoot(scroll.boundsInRoot))) ||
                rowBounds.isEmpty) return@onMain null
            val hit = fromRoot(action.touchBoundsInRoot)
            val labelBounds = fromRoot(label.boundsInRoot)
            val slot = ActionSlot(window, role?.id, label.id, action.id, scroll?.id)
            val visible = viewport.contains(rowBounds) && !hit.isEmpty && viewport.contains(hit) &&
                !labelBounds.isEmpty && hit.contains(labelBounds) &&
                action.boundsInRoot.width + 1f >= action.size.width && action.boundsInRoot.height + 1f >= action.size.height &&
                label.boundsInRoot.width + 1f >= label.size.width && label.boundsInRoot.height + 1f >= label.size.height
            val target = if (visible) Target(window, action.id, hit, labelBounds, viewport) else null
            val measured = MeasuredAction(slot, rowBounds, viewport, offset, maximum, target)
            admission.stage = if (visible) "live exact row is fully visible" else "live exact row is clipped in its measured viewport"
            checkTime(cutoff, admission.status())
            dispatch?.invoke(measured, action, scroll)
            measured
        }
    }

    private fun admitScopedAction(
        automation: UiAutomation, host: Host, scope: ActionScope, cutoff: Long, admission: ActionAdmission,
        after: NativeWindow? = null
    ): MeasuredAction? {
        val measured = readScopedAction(automation, host, scope, cutoff, admission, after) ?: return null
        val previous = admission.reveal
        if (previous != null) {
            val before = previous.before
            val direction = previous.direction
            check(measured.sameRevealSlot(before)) { "The focused surface, exact row or viewport changed during reveal" }
            val scroll = requireNotNull(measured.scroll)
            val baseline = requireNotNull(before.scroll)
            val axisAdvance = (scroll - baseline) * direction
            val rowAdvance = (before.row.top - measured.row.top) * direction
            val currentGap = measured.gap(direction)
            val priorProgress = previous.progress
            check(axisAdvance >= 0f && rowAdvance >= 0f && axisAdvance <= kotlin.math.abs(previous.distance) &&
                measured.gap(-direction) == 0) { "The exact reveal reversed direction or overshot the viewport" }
            if (priorProgress != null) {
                check((scroll - requireNotNull(priorProgress.scroll)) * direction >= 0f &&
                    (priorProgress.row.top - measured.row.top) * direction >= 0f) {
                    "The exact reveal regressed after measured progress"
                }
            }
            if (axisAdvance == 0f || rowAdvance == 0f || currentGap >= before.gap(direction)) {
                admission.stage = "reveal has no measured progress toward full visibility"
                return null
            }
            if (measured.visibleTarget != null) return measured
            val remaining = measured.revealDistance()
            check(remaining != null && remaining * direction > 0f) {
                "The exact row remains clipped with no scroll left toward it"
            }
            // A still-moving reveal gets the next existing sample. Only settled partial progress permits another request.
            previous.progress = measured
            if (measured != priorProgress) {
                admission.stage = "reveal made partial progress toward the same row"
                return null
            }
        } else if (measured.visibleTarget != null) {
            return measured
        }

        if (measured.revealDistance() == null) {
            admission.stage = "exact row is clipped with no eligible scroll in the required direction"
            return null
        }
        readScopedAction(automation, host, scope, cutoff, admission, after) { fresh, _, scroll ->
            check(fresh.sameRevealSlot(measured)) { "The exact row or scroll container changed before reveal" }
            if (previous != null && fresh != measured) return@readScopedAction
            val amount = fresh.revealDistance() ?: return@readScopedAction
            check(previous == null || amount * previous.direction > 0f) { "Another reveal would reverse direction" }
            val perform = requireNotNull(scroll?.config?.getOrNull(SemanticsActions.ScrollBy)?.action)
            admission.reveal = Reveal(fresh, amount)
            check(perform(0f, amount)) { "The exact scroll container refused row reveal" }
            checkTime(cutoff, admission.status())
        }
        return null
    }

    private fun setupClick(
        automation: UiAutomation, activity: MainActivity, scope: ActionScope, description: String,
        boundHost: Host? = null, after: NativeWindow? = null, priorMustClose: Boolean = false,
        beforeClick: (Long) -> Unit = {}
    ): Pair<Host, NativeWindow> {
        val admission = ActionAdmission(description)
        return await(description, 20_000, admission::status) { cutoff ->
            if (priorMustClose && !closed(automation, requireNotNull(after), cutoff)) return@await null
            val host = boundHost ?: onMain(cutoff) { measureHost(activity) } ?: return@await null
            val accepted = admitScopedAction(automation, host, scope, cutoff, admission, after) ?: return@await null
            beforeClick(cutoff)
            val clicked = readScopedAction(automation, host, scope, cutoff, admission, after) { fresh, action, _ ->
                check(fresh == accepted && fresh.visibleTarget != null) { "The exact setup row moved before its action" }
                val perform = requireNotNull(action.config.getOrNull(SemanticsActions.OnClick)?.action)
                check(perform()) { "The exact setup row refused its only activation" }
                checkTime(cutoff, admission.status())
            }
            checkNotNull(clicked) { "The accepted setup window or exact row disappeared before its action" }
            host to clicked.slot.window
        }
    }

    private fun attachedEditor(host: Host, editor: GifEditor, cutoff: Long): Boolean = onMain(cutoff) {
        val view = editor.window.view
        measureHost(host.activity) == host && view.isAttachedToWindow && view.rootView === host.decor &&
            view.windowToken === host.token && view.findViewTreeLifecycleOwner() === host.activity &&
            editor.layout.isAttached && editor.layout.isPlaced && editor.layout.coordinates.isAttached
    }

    private fun <T : Any> await(
        stage: String, milliseconds: Long, status: () -> String = { stage }, read: (Long) -> T?
    ): T {
        val cutoff = SystemClock.elapsedRealtime() + milliseconds
        while (true) {
            checkTime(cutoff, status())
            val value = read(cutoff)
            checkTime(cutoff, status())
            if (value != null) return value
            SystemClock.sleep(minOf(40L, cutoff - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
        }
    }

    private fun checkTime(cutoff: Long, stage: String) {
        check(SystemClock.elapsedRealtime() < cutoff) { "Deadline expired during $stage" }
    }

    private fun <T> onMain(cutoff: Long, read: () -> T): T {
        checkTime(cutoff, "mounted window observation")
        val task = FutureTask {
            checkTime(cutoff, "main-thread window observation")
            read()
        }
        check(Handler(Looper.getMainLooper()).post(task))
        try {
            val value = task.get((cutoff - SystemClock.elapsedRealtime()).coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            checkTime(cutoff, "completed window observation")
            return value
        } catch (failure: ExecutionException) {
            throw (failure.cause ?: failure)
        } finally {
            if (!task.isDone) task.cancel(false)
        }
    }

    @Suppress("DEPRECATION")
    private fun measureHost(activity: MainActivity): Host? {
        if (activity.isDestroyed || activity.isFinishing || activity.lifecycle.currentState != Lifecycle.State.RESUMED) return null
        val window = activity.window
        val decor = window.decorView
        val token = decor.windowToken ?: return null
        val focus = decor.windowId ?: return null
        if (!decor.isAttachedToWindow || !decor.isShown || decor.width <= 0 || decor.height <= 0) return null
        check(decor.display?.displayId == Display.DEFAULT_DISPLAY) { "MainActivity moved from the default display" }
        val size = Point()
        activity.windowManager.defaultDisplay.getRealSize(size)
        val origin = IntArray(2).also(decor::getLocationOnScreen)
        val frame = Rect(origin[0], origin[1], origin[0] + decor.width, origin[1] + decor.height)
        val configuration = activity.resources.configuration
        val densityDpi = configuration.densityDpi
        check(densityDpi == 320 && configuration.fontScale == 2f && configuration.screenWidthDp == 320 &&
            configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
            size.x == 640 && size.y == 720 && frame == Rect(0, 0, size.x, size.y)) {
            "Expected actual full native 320x360dp / 200% frame; decor=$frame display=$size " +
                "widthDp=${configuration.screenWidthDp} densityDpi=$densityDpi fontScale=${configuration.fontScale}"
        }
        return Host(activity, window, decor, token, focus, frame, densityDpi)
    }

    private fun configMatches(view: View, host: Host): Boolean {
        val config = view.resources.configuration
        return config.screenWidthDp == 320 && config.densityDpi == host.densityDpi && config.fontScale == 2f &&
            config.orientation == Configuration.ORIENTATION_PORTRAIT
    }

    private fun focusedWindow(view: View): NativeWindow? {
        val decor = view.rootView
        val token = view.windowToken ?: return null
        val focus = decor.windowId ?: return null
        if (!view.isAttachedToWindow || !view.isShown || !view.hasWindowFocus() || !view.matrix.isIdentity ||
            !decor.isAttachedToWindow || !decor.isShown || !decor.hasWindowFocus() || !focus.isFocused ||
            decor.windowToken !== token || view.windowId != focus || decor.display?.displayId != Display.DEFAULT_DISPLAY) return null
        val info = decor.createAccessibilityNodeInfo() ?: return null
        val id = try { info.windowId } finally { info.recycle() }
        return if (id >= 0) NativeWindow(view, decor, token, focus, id) else null
    }

    private fun <T> withWindows(
        automation: UiAutomation, read: (List<AccessibilityWindowInfo>) -> T
    ): T {
        val windows = if (Build.VERSION.SDK_INT >= 30) {
            automation.windowsOnAllDisplays[Display.DEFAULT_DISPLAY].orEmpty()
        } else {
            // API 29's public list describes the default display.
            automation.windows.orEmpty()
        }
        return try { read(windows) } finally { windows.forEach(AccessibilityWindowInfo::recycle) }
    }

    private fun systemFocus(automation: UiAutomation, expected: NativeWindow): Rect? = withWindows(automation) { windows ->
        val active = windows.singleOrNull { it.isFocused } ?: return@withWindows null
        if (!active.isActive || active.type != AccessibilityWindowInfo.TYPE_APPLICATION || active.id != expected.id) {
            return@withWindows null
        }
        Rect().also(active::getBoundsInScreen).takeUnless { it.isEmpty }
    }

    private fun hostReady(automation: UiAutomation, host: Host, cutoff: Long): Boolean {
        val native = onMain(cutoff) {
            if (measureHost(host.activity) != host) null else focusedWindow(host.decor)
        } ?: return false
        return systemFocus(automation, native) != null
    }

    private fun measureGifEditor(
        automation: UiAutomation, host: Host, entry: GifEntry, cutoff: Long
    ): GifEditor? {
        val optionsMatcher = hasTestTag("workspace-options")
        val bodyMatcher = when (entry) {
            GifEntry.EMPTY_VIDEO -> hasText("Select one video to turn into a GIF", substring = false)
            GifEntry.NAMED_PHOTO -> hasContentDescription("Animated GIF frame preview", substring = false)
        }
        val roots = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes(false)
            .mapNotNull { it.root as? ViewRootForTest }.distinct()
        val sampled = onMain(cutoff) {
            if (measureHost(host.activity) != host) return@onMain null
            val (root, native) = roots.mapNotNull { candidate ->
                val window = focusedWindow(candidate.view) ?: return@mapNotNull null
                if (window.decor === host.decor && window.token === host.token && window.focus == host.focus &&
                    window.view.findViewTreeLifecycleOwner() === host.activity && configMatches(window.view, host)) {
                    candidate to window
                } else null
            }.singleOrNull() ?: return@onMain null
            if (root.hasPendingMeasureOrLayout) return@onMain null

            val inModal = hasAnyAncestor(isPopup()) or hasAnyAncestor(isDialog())
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
                .filterNot(inModal::matches)
            val anchor = nodes.singleOrNull { optionsMatcher.matches(it) } ?: return@onMain null
            if (!isEnabled().matches(anchor)) return@onMain null
            val content = nodes.singleOrNull { bodyMatcher.matches(it) } ?: return@onMain null
            val screenOrigin = IntArray(2).also(native.view::getLocationOnScreen)
            val visible = Rect().also(native.decor::getWindowVisibleDisplayFrame)
            if (!visible.intersect(host.frame)) return@onMain null
            fun shown(node: SemanticsNode): Boolean {
                val bounds = node.boundsInRoot
                if (bounds.isEmpty || listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).any { !it.isFinite() }) {
                    return false
                }
                val screen = Rect(
                    screenOrigin[0] + bounds.left.roundToInt(), screenOrigin[1] + bounds.top.roundToInt(),
                    screenOrigin[0] + bounds.right.roundToInt(), screenOrigin[1] + bounds.bottom.roundToInt()
                )
                return !screen.isEmpty && Rect.intersects(visible, screen)
            }
            if (!shown(anchor) || !shown(content)) return@onMain null
            val contentChain = generateSequence(content.layoutInfo) { it.parentInfo }.toList()
            val common = generateSequence(anchor.layoutInfo) { it.parentInfo }
                .firstOrNull { candidate -> contentChain.any { it === candidate } } ?: return@onMain null

            // In VIDEO the workspace Column wraps the shared header/body Column and its footer.
            // Its parent is the editor BoxWithConstraints, whose content applies safe drawing insets.
            // In PHOTO the header and the full preview share the editor BoxWithConstraints directly.
            val workspace = if (entry == GifEntry.EMPTY_VIDEO) common.parentInfo ?: return@onMain null else common
            val editor = if (entry == GifEntry.EMPTY_VIDEO) workspace.parentInfo ?: return@onMain null else workspace
            if (listOf(anchor.layoutInfo, content.layoutInfo, common, workspace, editor).any {
                    !it.isAttached || !it.isPlaced || it.isDeactivated
                }) return@onMain null
            val outline = editor.getModifierInfo().firstOrNull()?.coordinates ?: return@onMain null
            if (!outline.isAttached || !editor.coordinates.isAttached || !workspace.coordinates.isAttached) return@onMain null
            val frame = inWindow(outline)
            val inner = inWindow(editor.coordinates)
            val laidOutWorkspace = inWindow(workspace.coordinates)
            val expected = Rect(0, 0, 640, 720)
            val expectedInner = if (entry == GifEntry.EMPTY_VIDEO) {
                safeDrawingInWindow(native.decor) ?: return@onMain null
            } else expected
            check(editor.width == 640 && editor.height == 720 && outline.size.width == 640 && outline.size.height == 720 &&
                frame == expected && frame.contains(inner) && !inner.isEmpty &&
                laidOutWorkspace == inner && inner == expectedInner &&
                editor.density.density == 2f && editor.density.fontScale == 2f) {
                "Wrong placed GIF editor for $entry: editor=${editor.width}x${editor.height} frame=$frame " +
                    "content=$inner workspace=$laidOutWorkspace expectedContent=$expectedInner density=${editor.density.density} fontScale=${editor.density.fontScale}"
            }
            GifEditor(native, editor, anchor.id, content.id, frame, inner)
        } ?: return null
        return sampled.takeIf { systemFocus(automation, it.window) != null }
    }

    private fun safeDrawingInWindow(decor: View): Rect? {
        val rootInsets = ViewCompat.getRootWindowInsets(decor) ?: return null
        val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or
            WindowInsetsCompat.Type.displayCutout()
        val insets = rootInsets.getInsets(types)
        val origin = IntArray(2).also(decor::getLocationInWindow)
        return Rect(
            origin[0] + insets.left, origin[1] + insets.top,
            origin[0] + decor.width - insets.right, origin[1] + decor.height - insets.bottom
        ).takeUnless { it.isEmpty }
    }

    private fun inWindow(coordinates: LayoutCoordinates): Rect = coordinates.boundsInWindow().let { bounds ->
        Rect(bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt())
    }

    private fun closed(automation: UiAutomation, window: NativeWindow, cutoff: Long): Boolean {
        return onMain(cutoff) { !window.decor.isAttachedToWindow && !window.view.isAttachedToWindow } &&
            withWindows(automation) { windows -> windows.none { it.id == window.id } }
    }

    private fun labelMatcher(label: String, surface: Surface): SemanticsMatcher {
        val labelNode = hasText(label, substring = false) or hasContentDescription(label, substring = false)
        return when (surface) {
            Surface.ACTIVITY -> labelNode and !(hasAnyAncestor(isPopup()) or hasAnyAncestor(isDialog()))
            Surface.POPUP -> labelNode and hasAnyAncestor(isPopup())
            Surface.DIALOG -> labelNode and hasAnyAncestor(isDialog())
        }
    }

    private fun localTarget(host: Host, surface: Surface, label: String, cutoff: Long): Target? {
        val matcher = labelMatcher(label, surface)
        val initial = rule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes(false).singleOrNull()
            ?: return null
        return onMain(cutoff) {
            if (measureHost(host.activity) != host) return@onMain null
            val root = initial.root as? ViewRootForTest ?: return@onMain null
            val view = root.view
            val native = focusedWindow(view) ?: return@onMain null
            if (view.findViewTreeLifecycleOwner() !== host.activity || !configMatches(view, host)) return@onMain null
            if (surface == Surface.ACTIVITY) {
                if (native.decor !== host.decor || native.token !== host.token || native.focus != host.focus) return@onMain null
            } else {
                if (native.decor === host.decor || native.token === host.token) return@onMain null
            }
            if (surface == Surface.DIALOG) {
                val provider = generateSequence(view) { it.parent as? View }.filterIsInstance<DialogWindowProvider>().singleOrNull()
                if (provider?.window?.decorView !== native.decor) return@onMain null
            }
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
            val text = nodes.singleOrNull { it.id == initial.id && matcher.matches(it) } ?: return@onMain null
            val action = generateSequence(text) { it.parent }
                .firstOrNull { it.config.contains(SemanticsActions.OnClick) } ?: return@onMain null
            if (!isEnabled().matches(action)) return@onMain null
            val point = IntArray(2).also(view::getLocationOnScreen)
            val actionLayout = action.boundsInRoot
            val textLayout = text.boundsInRoot
            if (actionLayout.width + 1f < action.size.width || actionLayout.height + 1f < action.size.height ||
                textLayout.width + 1f < text.size.width || textLayout.height + 1f < text.size.height) return@onMain null
            val touch = action.touchBoundsInRoot
            val bounds = Rect(point[0] + touch.left.roundToInt(), point[1] + touch.top.roundToInt(),
                point[0] + touch.right.roundToInt(), point[1] + touch.bottom.roundToInt())
            val textBounds = Rect(point[0] + textLayout.left.roundToInt(), point[1] + textLayout.top.roundToInt(),
                point[0] + textLayout.right.roundToInt(), point[1] + textLayout.bottom.roundToInt())
            val visible = Rect().also(native.decor::getWindowVisibleDisplayFrame)
            if (!visible.intersect(host.frame) || bounds.isEmpty || textBounds.isEmpty ||
                !visible.contains(bounds) || !bounds.contains(textBounds)) return@onMain null
            Target(native, action.id, bounds, textBounds, visible)
        }
    }

    private fun AccessibilityNodeInfo.inWindow(host: Host, window: NativeWindow): Boolean =
        windowId == window.id && packageName?.toString() == host.activity.packageName

    private fun AccessibilityNodeInfo.hasExactLabel(label: String): Boolean =
        text?.toString() == label || contentDescription?.toString() == label

    private fun AccessibilityNodeInfo.canClick(): Boolean =
        isVisibleToUser && isEnabled && isClickable && actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

    private fun providerMatches(target: Target, androidNode: AccessibilityNodeInfo, cutoff: Long): Boolean = onMain(cutoff) {
        if (focusedWindow(target.window.view) != target.window) return@onMain false
        val node = target.window.view.accessibilityNodeProvider?.createAccessibilityNodeInfo(target.actionId)
            ?: return@onMain false
        try {
            androidNode == node && node.canClick() && Rect().also(node::getBoundsInScreen) == target.bounds
        } finally {
            node.recycle()
        }
    }

    private fun clickNative(
        automation: UiAutomation, host: Host, surface: Surface, label: String,
        after: NativeWindow? = null, expectedEditor: GifEditor? = null, revealScope: ActionScope? = null,
        underlyingEditor: GifEditor? = null, admission: ActionAdmission = ActionAdmission("one native $surface ACTION_CLICK on $label"),
        atAction: () -> Unit = {}
    ): NativeWindow = await("one native $surface ACTION_CLICK on $label", 20_000, admission::status) { cutoff ->
        if (underlyingEditor != null) {
            check(attachedEditor(host, underlyingEditor, cutoff)) { "The mounted PHOTO editor changed behind Tools" }
        }
        val scoped = revealScope?.let { admitScopedAction(automation, host, it, cutoff, admission, after) }
        val target = (if (revealScope == null) localTarget(host, surface, label, cutoff) else scoped?.visibleTarget)
            ?: return@await null
        admission.stage = "live Compose row found; checking the Android window and native action"
        if (after != null && (target.window.id == after.id || target.window.decor === after.decor)) return@await null
        val focus = systemFocus(automation, target.window) ?: return@await null
        if (!focus.contains(target.bounds)) return@await null
        val root = automation.rootInActiveWindow ?: return@await null
        val nodes = mutableListOf(root)
        val parents = mutableListOf(-1)
        try {
            if (!root.refresh() || !root.inWindow(host, target.window)) return@await null
            var index = 0
            while (index < nodes.size) {
                val parent = nodes[index]
                repeat(parent.childCount) { childIndex ->
                    val child = parent.getChild(childIndex) ?: return@await null
                    if (nodes.size >= 512 || child in nodes || !child.inWindow(host, target.window)) {
                        child.recycle()
                        return@await null
                    }
                    nodes.add(child)
                    parents.add(index)
                }
                index++
            }
            val labelIndex = nodes.indices.singleOrNull { i ->
                val node = nodes[i]
                node.hasExactLabel(label) && node.isVisibleToUser
            } ?: return@await null
            val nativeLabelBounds = Rect().also(nodes[labelIndex]::getBoundsInScreen)
            if (nativeLabelBounds.isEmpty || !target.bounds.contains(nativeLabelBounds)) return@await null
            val ancestry = generateSequence(labelIndex) { parents[it].takeIf { parent -> parent >= 0 } }
            val clickIndex = ancestry.firstOrNull { nodes[it].canClick() } ?: return@await null
            val click = nodes[clickIndex]
            if (Rect().also(click::getBoundsInScreen) != target.bounds || !providerMatches(target, click, cutoff)) return@await null
            if (surface == Surface.DIALOG && nodes.none { node ->
                    node.isVisibleToUser && node.isEditable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
                }) return@await null

            if (expectedEditor != null) {
                val currentEditor = measureGifEditor(automation, host, GifEntry.NAMED_PHOTO, cutoff)
                check(currentEditor == expectedEditor && target.window == expectedEditor.window) {
                    "The measured named PHOTO editor changed before $label"
                }
            }
            atAction()
            val currentTarget = if (revealScope == null) {
                localTarget(host, surface, label, cutoff)
            } else {
                val fresh = readScopedAction(automation, host, revealScope, cutoff, admission, after)
                check(fresh == scoped && underlyingEditor != null && attachedEditor(host, underlyingEditor, cutoff)) {
                    "The PHOTO Tools popup or measured Captions row changed before activation"
                }
                fresh?.visibleTarget
            }
            check(currentTarget == target) { "$label moved or lost its mounted window" }
            val currentLabel = nodes[labelIndex]
            check(currentLabel.refresh() && currentLabel.inWindow(host, target.window) &&
                currentLabel.hasExactLabel(label) && currentLabel.isVisibleToUser &&
                Rect().also(currentLabel::getBoundsInScreen).let { !it.isEmpty && target.bounds.contains(it) }) {
                "$label lost its Android label before ACTION_CLICK"
            }
            var descendant = labelIndex
            while (descendant != clickIndex) {
                val expectedParent = parents[descendant]
                check(expectedParent >= 0)
                val actualParent = requireNotNull(nodes[descendant].parent)
                try {
                    check(actualParent == nodes[expectedParent] && actualParent.inWindow(host, target.window))
                } finally {
                    actualParent.recycle()
                }
                descendant = expectedParent
            }
            check(click.refresh() && click.inWindow(host, target.window) && click.canClick() &&
                Rect().also(click::getBoundsInScreen) == target.bounds && providerMatches(target, click, cutoff) &&
                systemFocus(automation, target.window) == focus) { "$label lost its native target or focus before ACTION_CLICK" }
            val active = requireNotNull(automation.rootInActiveWindow)
            try {
                check(active.refresh() && active.inWindow(host, target.window) && active == root)
            } finally {
                active.recycle()
            }
            checkTime(cutoff, "$label dispatch")
            check(click.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Android rejected the single $label ACTION_CLICK" }
            checkTime(cutoff, "$label ACTION_CLICK result")
            target.window
        } finally {
            nodes.forEach(AccessibilityNodeInfo::recycle)
        }
    }

    /** Only the exact bytes already committed to the base are parsed. No recovering reader is used. */
    private fun readRoot(): Root? = synchronized(GifRootRecoveryStore) {
        if (Files.notExists(rootFile.toPath(), NOFOLLOW_LINKS)) return@synchronized null
        val bytes = settledBytes(rootFile, 12_000_000L)
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        val identities = json.getJSONArray("identity")
        val recipes = json.getJSONArray("recipes")
        val owner = identities.getJSONObject(json.getInt("owner"))
        val ownerId = owner.getString("id")
        val active = recipes.getString(json.getInt("active"))
        val activeFrames = JSONObject(active).getJSONObject("photoTrack").getJSONArray("frames")
        val current = History(ownerId, owner.getString("name"), json.getString("route"),
            activeFrames.getJSONObject(json.getInt("photo")).getString("id"), active)
        fun history(rows: JSONArray): List<History> = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            History(identities.getJSONObject(row.getInt("owner")).getString("id"),
                row.getString("name"), row.getString("route"), row.getString("selected"), recipes.getString(row.getInt("doc")))
        }
        val sourceRows = json.getJSONArray("sources")
        val sources = buildMap {
            repeat(sourceRows.length()) { index ->
                val row = sourceRows.getJSONObject(index)
                if (row.getString("owner") == ownerId) {
                    val previous = put(row.getString("uri"), Original(row.getLong("bytes"), row.getString("sha256")))
                    assertNull("Duplicate current-owner source in raw recovery", previous)
                }
            }
        }
        Root(bytes, json.getLong("revision"), json.getString("tool"), current,
            NamedProjectRef(ProjectKind.GIF, owner.getString("project"), owner.getString("name"), owner.getString("version")),
            sources, recipes.getString(owner.getInt("saved")), history(json.getJSONArray("undo")), history(json.getJSONArray("redo")))
    }

    private fun namedPaths(name: String): Pair<File, File> {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        return File(context.filesDir, "gz_gif_projects/" + key + ".gzgif") to
            File(context.filesDir, "named-project-identities/gif/" + key + ".id")
    }

    private fun namedBytes(saved: NamedProjectRef): NamedBytes = synchronized(GifStore) {
        val (payloadPath, identityPath) = namedPaths(saved.name)
        val payload = settledBytes(payloadPath, 12_000_000L)
        val identity = settledBytes(identityPath, 64L)
        assertEquals(saved.id, identity.toString(Charsets.UTF_8))
        assertEquals(saved.version, sha(payload))
        NamedBytes(payload, identity)
    }

    private fun assertCustody(saved: NamedProjectRef, before: NamedBytes, originals: Map<Uri, ByteArray>) {
        val named = namedBytes(saved)
        assertArrayEquals("Named GIF payload", before.payload, named.payload)
        assertArrayEquals("Named GIF identity", before.identity, named.identity)
        for ((uri, bytes) in originals) assertArrayEquals("GIF original bytes", bytes, readOriginal(uri))
    }

    private fun settledBytes(file: File, limit: Long): ByteArray {
        assertClean(file)
        assertTrue("Unexpected raw file " + file.name,
            Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() in 1L..limit)
        return file.readBytes().also { assertClean(file) }
    }

    private fun assertAbsentFamily(file: File) {
        assertTrue("Fresh guest already has " + file.name, Files.notExists(file.toPath(), NOFOLLOW_LINKS))
        assertClean(file)
    }

    private fun assertClean(file: File) {
        val families = listOf("", ".save-pending", ".save-previous")
        for (family in families) {
            for (suffix in listOf("", ".new", ".bak")) {
                if (family.isEmpty() && suffix.isEmpty()) continue
                val path = File(file.path + family + suffix).toPath()
                assertTrue("Unsettled raw authority " + path.fileName, Files.notExists(path, NOFOLLOW_LINKS))
            }
        }
    }

    private fun publishPhoto(name: String, color: Int): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri)).use { output ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally {
            bitmap.recycle()
        }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun assertDecodedPhoto(raw: ByteArray, color: Int) {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(raw, 0, raw.size))
        try {
            assertEquals(32, bitmap.width)
            assertEquals(32, bitmap.height)
            val pixels = IntArray(32 * 32)
            bitmap.getPixels(pixels, 0, 32, 0, 0, 32, 32)
            val actual = ByteBuffer.allocate(pixels.size * Int.SIZE_BYTES)
            actual.asIntBuffer().put(pixels)
            val expected = ByteBuffer.allocate(actual.capacity())
            repeat(pixels.size) { expected.putInt(color) }
            assertEquals("Independent decoded original ARGB SHA-256", sha(expected.array()), sha(actual.array()))
        } finally {
            bitmap.recycle()
        }
    }

    private fun readOriginal(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

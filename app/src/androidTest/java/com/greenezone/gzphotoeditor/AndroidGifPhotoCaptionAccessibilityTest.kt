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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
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
            setupClick(hasContentDescription("Choose editing workspace"), "workspace chooser")
            setupClick(hasText("GIF maker"), "GIF workspace")
            val (host, preOpen) = await("placed compact empty GIF editor before the named Open", 20_000) { cutoff ->
                val sameActivity = onMain(cutoff) { measureHost(activity) } ?: return@await null
                val editor = measureGifEditor(automation, sameActivity, GifEntry.EMPTY_VIDEO, cutoff) ?: return@await null
                sameActivity to editor
            }
            setupClick(hasTestTag("workspace-options"), "GIF Options before Open") { cutoff ->
                check(measureGifEditor(automation, host, GifEntry.EMPTY_VIDEO, cutoff) == preOpen) {
                    "The measured empty GIF editor changed before Options"
                }
            }
            setupClick(hasText("Open project…"), "named Open")
            setupClick(hasText(name), "exact named GIF")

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
            val popup = clickNative(automation, host, Surface.POPUP, "Captions", after = main)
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

            await("caption editor detached and same mounted PHOTO preview regained focus", 25_000) { cutoff ->
                if (closed(automation, dialog, cutoff) && hostReady(automation, host, cutoff) &&
                    photoPreviewDisplayed() && rule.onAllNodes(
                        hasText("Add timed caption") and isEnabled()).fetchSemanticsNodes(false).size == 1 &&
                    rule.onNode(hasText("Add timed caption") and isEnabled()).isDisplayed()) {
                    assertCaptionCustody(captions, saved, originalNamed, originals)
                    Unit
                } else null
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

    private fun photoPreviewDisplayed(): Boolean {
        val preview = hasContentDescription("Animated GIF frame preview")
        return rule.onAllNodes(preview).fetchSemanticsNodes(false).size == 1 && rule.onNode(preview).isDisplayed()
    }

    private fun setupClick(label: SemanticsMatcher, name: String, beforeClick: (Long) -> Unit = {}) {
        val enabled = label and isEnabled()
        val deadline = await("one displayed setup action $name", 20_000) { cutoff ->
            if (rule.onAllNodes(enabled).fetchSemanticsNodes(false).size == 1 &&
                rule.onNode(enabled).isDisplayed()) cutoff else null
        }
        beforeClick(deadline)
        checkTime(deadline, name)
        rule.onNode(enabled).performClick()
        checkTime(deadline, name)
    }

    private fun <T : Any> await(stage: String, milliseconds: Long, read: (Long) -> T?): T {
        val cutoff = SystemClock.elapsedRealtime() + milliseconds
        while (true) {
            checkTime(cutoff, stage)
            val value = read(cutoff)
            checkTime(cutoff, stage)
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
        val optionsMatcher = hasTestTag("workspace-options") and isEnabled()
        val bodyMatcher = when (entry) {
            GifEntry.EMPTY_VIDEO -> hasText("Select one video to turn into a GIF", substring = false)
            GifEntry.NAMED_PHOTO -> hasContentDescription("Animated GIF frame preview", substring = false)
        }
        val options = rule.onAllNodes(optionsMatcher, useUnmergedTree = true).fetchSemanticsNodes(false).singleOrNull()
            ?: return null
        val body = rule.onAllNodes(bodyMatcher, useUnmergedTree = true).fetchSemanticsNodes(false).singleOrNull()
            ?: return null
        val root = options.root as? ViewRootForTest ?: return null
        if (body.root !== root ||
            !rule.onNode(optionsMatcher, useUnmergedTree = true).isDisplayed() ||
            !rule.onNode(bodyMatcher, useUnmergedTree = true).isDisplayed()) return null

        val sampled = onMain(cutoff) {
            if (measureHost(host.activity) != host || root.hasPendingMeasureOrLayout) return@onMain null
            val native = focusedWindow(root.view) ?: return@onMain null
            if (native.decor !== host.decor || native.token !== host.token || native.focus != host.focus ||
                native.view.findViewTreeLifecycleOwner() !== host.activity || !configMatches(native.view, host)) return@onMain null

            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
            val anchor = nodes.singleOrNull { optionsMatcher.matches(it) && it.id == options.id } ?: return@onMain null
            val content = nodes.singleOrNull { bodyMatcher.matches(it) && it.id == body.id } ?: return@onMain null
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
        after: NativeWindow? = null, expectedEditor: GifEditor? = null, atAction: () -> Unit = {}
    ): NativeWindow = await("one native $surface ACTION_CLICK on $label", 20_000) { cutoff ->
        val target = localTarget(host, surface, label, cutoff) ?: return@await null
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
            check(localTarget(host, surface, label, cutoff) == target) { "$label moved or lost its mounted window" }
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

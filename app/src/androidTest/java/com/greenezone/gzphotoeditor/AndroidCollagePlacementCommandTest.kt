package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageSection
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.DataInputStream
import java.io.File
import java.io.FileDescriptor
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollagePlacementCommandTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private companion object {
        const val RIGHT = "Move right"
        const val ACTIONS = "collage-tile-actions"
        const val PHOTOS = "collage-photos"
        const val SECTIONS = "collage-sections"
        const val PREVIEW = "Photo collage preview"
        const val LOG = "GzCollageRight"
    }

    private val automation by lazy { requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation) }
    private var reached = "setup"
    private var observed = "no observation"

    private var workEnd = 0L
    private lateinit var caller: Thread
    private val failure = AtomicReference<Throwable?>()

    private fun note(t: Throwable): Throwable {
        if (t is InterruptedException) Thread.currentThread().interrupt()
        if (failure.compareAndSet(null, t)) return t
        val prior = requireNotNull(failure.get())
        if (prior !== t && t.cause !== prior && prior.suppressed.none { it === t }) prior.addSuppressed(t)
        return prior
    }

    private fun remaining(end: Long): Long {
        check(!caller.isInterrupted && !Thread.currentThread().isInterrupted) { "interrupted after $reached" }
        val left = end - SystemClock.elapsedRealtime()
        check(left > 0L) { "expired after $reached" }
        return left
    }

    private fun active(end: Long = workEnd) {
        failure.get()?.let { throw it }
        remaining(end)
    }

    // The screen and the picker can catch a callback exception. Latch it before control
    // returns to either of them. The immediate caller still gets the original throwable.
    private inline fun <T> guard(action: () -> T): T {
        return try { action() } catch (t: Throwable) {
            note(t)
            throw t
        }
    }

    private inline fun callback(life: Lifetime, action: () -> Unit): Unit = guard {
        active()
        check(Looper.myLooper() === Looper.getMainLooper())
        check(mounted.value === life && life.host.mounts == 1 && life.host.disposals == 0 &&
            life.host.view != null) { "Callback outside the mounted collage owner" }
        action()
        active()
    }

    private fun await(label: String, limit: Long = 20_000, predicate: () -> Boolean) {
        active()
        val start = SystemClock.elapsedRealtime()
        val end = min(workEnd, start + limit)
        var samples = 0
        var matched = false
        observed = "no observation"
        try {
            rule.waitUntil(remaining(end)) {
                active(end)
                samples++
                matched = predicate()
                active(end)
                matched
            }
            active(end)
        } catch (cause: Throwable) {
            if (cause is InterruptedException || cause is CancellationException || failure.get() != null) {
                throw note(cause)
            }
            throw AssertionError("After $reached, expected $label, samples=$samples matched=$matched " +
                "elapsed=${SystemClock.elapsedRealtime() - start}ms, last=$observed", cause)
        }
        reached = label
    }

    private class Host(initial: CollageDocument, seed: CollageWorkspaceSession) {
        var document by mutableStateOf(initial)
        var session by mutableStateOf(seed)
        val publications = mutableListOf<CollageDocument>()
        val acknowledgments = mutableListOf<CollageWorkspaceSession>()
        var view: View? = null
        var mounts = 0
        var disposals = 0
        var backs = 0
    }

    // Capture the platform launch, inspect the still-pending recipe, then return one private URI.
    private inner class Destination(private val life: Lifetime) : ActivityResultRegistryOwner {
        var launches = 0
        var code: Int? = null
        var delivered = false
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ): Unit = callback(life) {
                launches++
                check(launches == 1 && contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                assertEquals("image/png", intent.type)
                assertEquals("GZEditorPro_Collage.png", intent.getStringExtra(Intent.EXTRA_TITLE))
                code = requestCode
            }
        }

        fun deliver(uri: Uri): Unit = callback(life) {
            check(!delivered && launches == 1)
            delivered = true
            check(activityResultRegistry.dispatchResult(requireNotNull(code), Activity.RESULT_OK, Intent().setData(uri)))
        }
    }

    private fun directory(file: File): File {
        active()
        check(file.mkdir())
        pin(file, directory = true)
        return file
    }

    private inner class PrivateStorage(base: Context, root: File) : ContextWrapper(base) {
        private val work = directory(File(root, "work"))
        private val cache = directory(File(root, "cache"))
        init {
            directory(File(work, "gz_collages"))
            directory(File(directory(File(work, "named-project-identities")), "collage"))
            directory(File(work, "pending-exports"))
            directory(File(work, "pending-collage-stages"))
        }
        override fun getFilesDir() = work
        override fun getCacheDir() = cache
    }

    private data class Original(val file: File, val uri: Uri, val raw: ByteArray, val identity: ProMaskSourceRef)

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private data class Pin(val directory: Boolean, val id: Pair<Long, Long>, val fd: FileDescriptor)
    private val pins = linkedMapOf<File, Pin>()
    private val descriptors = mutableListOf<FileDescriptor>()

    private fun stamp(file: File): Pair<Long, Long> = Os.lstat(file.path).let { it.st_dev to it.st_ino }

    private fun verify(file: File): Pin {
        val saved = pins.getValue(file)
        check(file.canonicalFile == file)
        for (s in listOf(Os.lstat(file.path), Os.fstat(saved.fd))) {
            check(saved.id == (s.st_dev to s.st_ino))
            if (saved.directory) check(OsConstants.S_ISDIR(s.st_mode))
            else check(OsConstants.S_ISREG(s.st_mode) && s.st_nlink == 1L)
        }
        return saved
    }

    // Retain the descriptor, including across unlink, so inode reuse cannot mimic ownership.
    private fun pin(file: File, directory: Boolean = false) {
        check(file !in pins && file.canonicalFile == file)
        val id = stamp(file)
        check(id.second > 0 && pins.values.none { it.id == id })
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        descriptors.add(fd)
        pins[file] = Pin(directory, id, fd)
        verify(file)
    }

    private fun bytes(file: File, limit: Long = 12_000_000L): ByteArray {
        val p = verify(file)
        check(!p.directory)
        val size = Os.fstat(p.fd).st_size
        check(size in 1L..limit)
        val buffer = ByteArray(size.toInt())
        var n = 0
        while (n < buffer.size) {
            val count = Os.pread(p.fd, buffer, n, buffer.size - n, n.toLong())
            check(count > 0)
            n += count
        }
        check(Os.pread(p.fd, ByteArray(1), 0, 1, size) == 0)
        check(Os.fstat(verify(file).fd).st_size == size)
        return buffer
    }

    private fun exactDirectory(dir: File, children: Set<File>) {
        check(verify(dir).directory)
        Files.newDirectoryStream(dir.toPath()).use { stream ->
            val seen = stream.iterator().asSequence().take(children.size + 1).map { it.toFile() }.toList()
            check(seen.size == children.size && seen.toSet() == children) { "unrecognized inventory" }
        }
        verify(dir)
    }

    private fun noSiblings(file: File) {
        for (prefix in listOf("", ".save-previous", ".save-pending")) {
            for (suffix in listOf("", ".new", ".bak")) {
                if (prefix.isNotEmpty() || suffix.isNotEmpty())
                    check(Files.notExists(File(file.path + prefix + suffix).toPath(), NOFOLLOW_LINKS))
            }
        }
    }

    private fun rootFile(context: Context) = File(context.filesDir, CollageRootRecoveryStore.Slot.PRIMARY.fileName)
    private var rootVersion: String? = null

    private fun readRoot(context: Context) = synchronized(CollageRootRecoveryStore) {
        val file = rootFile(context)
        verify(context.filesDir)
        noSiblings(file)
        active()
        CollageRootRecoveryStore.read(context)
    }

    private fun pinRoot(context: Context, version: String) {
        val file = rootFile(context)
        verify(context.filesDir)
        noSiblings(file)
        if (version != rootVersion) {
            // Only advance on a new, asserted complete checkpoint or the owned retirement.
            if (rootVersion != null) check(Os.fstat(requireNotNull(pins.remove(file)).fd).st_nlink == 0L)
            pin(file)
            rootVersion = version
        }
        check(sha(bytes(file)) == version)
        noSiblings(file)
        active()
    }

    private fun uri(file: File): Uri {
        val activity = rule.activity
        return FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
    }

    private fun original(folder: File, name: String, colors: List<Int>): Original {
        val file = File(folder, name)
        active()
        check(file.createNewFile())
        pin(file)
        val bmp = Bitmap.createBitmap(128, 216, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 216) for (x in 0 until 128) bmp.setPixel(x, y, colors[2 * (y / 108) + x / 64])
            verify(file)
            active()
            file.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bmp.recycle()
        }
        val raw = bytes(file)
        return Original(file, uri(file), raw, ProMaskSourceRef(sha(raw), raw.size.toLong(), ProPixelSize(128, 216)))
    }

    private fun preserved(vararg originals: Original) {
        for (item in originals) {
            assertArrayEquals(item.raw, bytes(item.file))
            val provider = requireNotNull(rule.activity.contentResolver.openInputStream(item.uri))
            provider.use {
                val copy = ByteArray(item.raw.size)
                DataInputStream(it).readFully(copy)
                check(it.read() == -1)
                assertArrayEquals(item.raw, copy)
            }
            verify(item.file)
            active()
        }
    }

    // Top left, top right, bottom left, bottom right. Expectations do not use the editor renderer.
    private val independent = listOf(Color.CYAN, Color.MAGENTA, Color.WHITE, Color.DKGRAY)
    private val shared = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
    private val horizontal = listOf(Color.GREEN, Color.RED, Color.YELLOW, Color.BLUE)
    private val vertical = listOf(Color.BLUE, Color.YELLOW, Color.RED, Color.GREEN)
    private val beforePixels = listOf(vertical, horizontal, independent)
    private val afterPixels = listOf(vertical, independent, horizontal)

    private fun checkRegions(
        expected: List<List<Int>>, w: Int, h: Int, preview: Boolean, read: (Int, Int) -> Int
    ) {
        // Standard landscape, no margin, frame or gutter, three equal 16:27 tiles.
        val scale = min(w / 16f, h / 9f)
        val left = (w - 16f * scale) / 2f
        val top = (h - 9f * scale) / 2f
        val tolerance = if (preview) 4 else 0
        for (i in 0..2) for (q in 0..3) {
            val x = (left + (i + if (q % 2 == 0) .25f else .75f) * 16f * scale / 3f).roundToInt()
            val y = (top + (if (q < 2) .37f else .63f) * 9f * scale).roundToInt()
            val want = expected[i][q]
            for (dy in -2..2) for (dx in -2..2) {
                val got = read(x + dx, y + dy)
                for (shift in listOf(0, 8, 16, 24)) {
                    val delta = abs(((want ushr shift) and 255) - ((got ushr shift) and 255))
                    assertTrue("preview=$preview tile=$i quadrant=$q at ${x + dx},${y + dy} " +
                        "expected=${want.toUInt().toString(16)} actual=${got.toUInt().toString(16)}", delta <= tolerance)
                }
            }
        }
    }

    private fun preview(expected: List<List<Int>>) {
        await("settled ordinary preview") {
            rule.onAllNodesWithContentDescription(PREVIEW).fetchSemanticsNodes().size == 1 &&
                rule.onAllNodesWithText(" Updating…").fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodes(hasTestTag("workspace-options") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        val image = rule.onNodeWithContentDescription(PREVIEW).assertIsDisplayed().captureToImage()
        val map = image.toPixelMap()
        checkRegions(expected, image.width, image.height, true) { x, y -> map[x, y].toArgb() }
    }

    private fun tap(node: SemanticsNodeInteraction) {
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { active(); click(center) }
        active()
    }

    private fun chip(row: String, label: String): SemanticsNodeInteraction {
        val text = hasText(label, substring = false)
        active()
        rule.onNodeWithTag(row).performScrollToNode(text)
        active()
        return rule.onNode(text and hasAnyAncestor(hasTestTag(row))).performScrollTo().assertIsDisplayed()
    }

    private fun selection(index: Int) {
        val photo = "Photo ${index + 1}"
        chip(PHOTOS, photo).assertIsSelected().assertIsEnabled()
        rule.onAllNodes(isSelected() and hasAnyAncestor(hasTestTag(PHOTOS))).assertCountEquals(1)
        rule.onAllNodes(isSelected() and hasAnyAncestor(hasTestTag(SECTIONS))).assertCountEquals(1)
        rule.onNode(hasText("Photos") and isSelected() and hasAnyAncestor(hasTestTag(SECTIONS))).assertIsDisplayed()
        rule.onAllNodesWithTag("collage-controls-dock").assertCountEquals(1)
        rule.onAllNodesWithTag(ACTIONS).assertCountEquals(1)
    }

    private fun chooseSecond() {
        tap(chip(SECTIONS, "Photos"))
        tap(chip(PHOTOS, "Photo 2"))
        selection(1)
    }

    private fun option(label: String) {
        tap(rule.onNodeWithTag("workspace-options"))
        val item = hasText(label) and hasClickAction()
        await("enabled Options item $label") {
            rule.onAllNodes(item and isEnabled()).fetchSemanticsNodes().size == 1
        }
        tap(rule.onNode(item).performScrollTo())
    }

    private fun dialogButton(label: String) = rule.onNode(
        hasText(label, substring = false) and hasClickAction() and hasAnyAncestor(isDialog())
    )

    private fun dialog(title: String) {
        val match = hasText(title) and hasAnyAncestor(isDialog())
        await(title) { rule.onAllNodes(match).fetchSemanticsNodes().size == 1 }
        rule.onNode(match).assertIsDisplayed()
    }

    private data class Frame(
        val window: Int, val pkg: String, val bounds: Rect, val minimum: Int,
        val view: View, val root: View, val token: android.os.IBinder
    ) {
        override fun toString() = "window=$window pkg=$pkg bounds=$bounds min=$minimum"
    }

    // A node is owned from a successful acquisition to exactly one release attempt.
    // API 29 pools it. API 33+ keeps recycle() as a no-op. Never retry a failed release.
    @Suppress("DEPRECATION")
    private fun releaseNode(node: AccessibilityNodeInfo) {
        try { node.recycle() } catch (t: Throwable) { note(t) }
    }

    private fun frame(host: Host, enabled: Boolean): Frame {
        val chip = rule.onNode(hasText(RIGHT) and hasAnyAncestor(hasTestTag(ACTIONS))).assertIsDisplayed()
        if (enabled) chip.assertIsEnabled() else chip.assertIsNotEnabled()
        rule.onAllNodesWithText(RIGHT, substring = false).assertCountEquals(1)
        val label = rule.onNodeWithText(RIGHT, substring = false, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { query -> assertTrue(query(layouts)) }
        val layout = layouts.single()
        val width = layout.size.width
        val height = layout.size.height
        val horizontal = layout.didOverflowWidth
        val vertical = layout.didOverflowHeight
        val visual = layout.hasVisualOverflow
        val state = "$RIGHT width=$width height=$height " +
            "actual didOverflowWidth=$horizontal didOverflowHeight=$vertical hasVisualOverflow=$visual " +
            "expected didOverflowWidth=false didOverflowHeight=false hasVisualOverflow=false"
        assertEquals(RIGHT, layout.layoutInput.text.text)
        assertEquals(1, layout.lineCount)
        assertFalse("Width. $state", horizontal)
        assertFalse("Height. $state", vertical)
        assertFalse("Visual. $state", visual)
        assertFalse(layout.isLineEllipsized(0))
        assertEquals(0, layout.getLineStart(0))
        assertEquals(RIGHT.length, layout.getLineEnd(0, visibleEnd = true))

        val target = chip.fetchSemanticsNode()
        val glyphs = label.fetchSemanticsNode()
        val box = target.boundsInRoot
        val ink = glyphs.boundsInRoot
        assertTrue(ink.left >= box.left - 1 && ink.right <= box.right + 1 &&
            ink.top >= box.top - 1 && ink.bottom <= box.bottom + 1)
        assertTrue(ink.width + 1 >= layout.size.width && ink.height + 1 >= layout.size.height)
        assertTrue(box.width + 1 >= target.size.width && box.height + 1 >= target.size.height)
        val row = rule.onNodeWithTag(ACTIONS).fetchSemanticsNode().boundsInRoot
        assertTrue(box.left >= row.left - 1 && box.right <= row.right + 1 &&
            box.top >= row.top - 1 && box.bottom <= row.bottom + 1)
        val actions = rule.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(ACTIONS))).fetchSemanticsNodes()
        actions.filter { it.id != target.id && !it.boundsInRoot.isEmpty }.forEach {
            assertFalse("overlapping tile action", box.overlaps(it.boundsInRoot))
        }
        val activity = rule.activity
        return rule.runOnIdle {
            val view = checkNotNull(host.view) { "Missing mounted $RIGHT view" }
            val root = activity.window.decorView.rootView
            val token = checkNotNull(view.windowToken) { "Unattached $RIGHT view" }
            fun live(edge: String) {
                active()
                check(mounted.value?.host === host && host.view === view) { "$edge owner changed" }
                check(host.mounts == 1 && host.disposals == 0) { "$edge ended owner" }
                val attached = view.isAttachedToWindow
                val shown = view.isShown
                val focused = view.hasWindowFocus()
                check(attached && shown && focused) {
                    "$edge attached=$attached shown=$shown focused=$focused expected all true"
                }
                check(view.rootView === root && root === activity.window.decorView.rootView) { "$edge root changed" }
                check(view.windowToken === token && root.windowToken === token) { "$edge token changed" }
            }
            live("before bounds")
            val xy = IntArray(2).also { view.getLocationOnScreen(it) }
            val minimum = (48f * view.resources.displayMetrics.density).roundToInt()
            val screen = Rect(box.left.roundToInt(), box.top.roundToInt(),
                box.right.roundToInt(), box.bottom.roundToInt()).apply { offset(xy[0], xy[1]) }
            check(screen.width() >= minimum && screen.height() >= minimum)
            live("before window lookup")
            val info: AccessibilityNodeInfo? = guard { view.createAccessibilityNodeInfo() }
            val node = checkNotNull(info) { "Missing $RIGHT view node" }
            val id = try {
                guard {
                    val value = node.windowId
                    check(value >= 0) { "$RIGHT window=$value expected nonnegative" }
                    value
                }
            } finally {
                releaseNode(node)
            }
            live("after window lookup")
            Frame(id, view.context.packageName, screen, minimum, view, root, token)
        }
    }

    private fun aligned(a: Rect, b: Rect) = abs(a.left - b.left) <= 1 && abs(a.right - b.right) <= 1 &&
        abs(a.top - b.top) <= 1 && abs(a.bottom - b.bottom) <= 1

    // Search the actual Android window. Compose can expose the label on a child of the action.
    @Suppress("DEPRECATION")
    private fun nativeRight(host: Host, enabled: Boolean): Boolean {
        owners.single { it.host === host }.live(rendered = true)
        val service = automation
        chip(ACTIONS, RIGHT)
        val expected = frame(host, enabled)
        var acquired: AccessibilityNodeInfo? = null
        val result = try {
            await("one native $RIGHT, enabled=$enabled") {
                // Two objects may describe one logical node. Release every distinct object.
                val seen = java.util.Collections.newSetFromMap(
                    java.util.IdentityHashMap<AccessibilityNodeInfo, Boolean>(384))
                val hits = mutableSetOf<AccessibilityNodeInfo>()
                var labels = 0
                var complete = true
                val root = service.rootInActiveWindow ?: return@await false
                seen.add(root)
                try {
                    fun walk(node: AccessibilityNodeInfo, parent: AccessibilityNodeInfo?, depth: Int) {
                        check(depth <= 48 && seen.size <= 384)
                        val rect = Rect().also { node.getBoundsInScreen(it) }
                        val sameWindow = node.windowId == expected.window && node.packageName?.toString() == expected.pkg
                        val target = if (sameWindow && node.isVisibleToUser &&
                            aligned(rect, expected.bounds) && node.isEnabled == enabled &&
                            (node.isClickable || !enabled)) node else if (sameWindow) parent else null
                        if (node.isVisibleToUser && (node.text?.toString() == RIGHT ||
                                node.contentDescription?.toString() == RIGHT)) {
                            labels++
                            if (target == null) complete = false else hits += target
                        }
                        check(node.childCount in 0..384)
                        for (i in 0 until node.childCount) {
                            val child = node.getChild(i)
                            if (child == null) complete = false else {
                                check(seen.add(child)) { "Repeated native node instance" }
                                walk(child, target, depth + 1)
                            }
                        }
                    }
                    if (root.windowId != expected.window || root.packageName?.toString() != expected.pkg)
                        return@await false
                    walk(root, null, 0)
                    observed = "complete=$complete labels=$labels hits=${hits.size} nodes=${seen.size} $expected"
                    if (!complete || hits.size != 1 || labels == 0) return@await false
                    val hit = hits.single()
                    if (!hit.refresh() || hit.windowId != expected.window ||
                        hit.packageName?.toString() != expected.pkg ||
                        hit.isEnabled != enabled || !hit.isVisibleToUser) return@await false
                    if (enabled && hit.actionList.none { it.id == AccessibilityNodeInfo.ACTION_CLICK })
                        return@await false
                    acquired = hit
                    true
                } catch (t: Throwable) {
                    throw note(t)
                } finally {
                    seen.forEach { if (it !== acquired) releaseNode(it) }
                }
            }
            val node = requireNotNull(acquired)
            val current = frame(host, enabled)
            check(expected.view === current.view) { "$RIGHT view replaced" }
            check(expected.root === current.root) { "$RIGHT decor root replaced" }
            check(expected.token === current.token) { "$RIGHT window token replaced" }
            assertEquals(expected, current)
            check(node.refresh() && node.windowId == expected.window && node.isVisibleToUser)
            assertEquals(expected.pkg, node.packageName.toString())
            assertEquals(enabled, node.isEnabled)
            val actual = Rect().also { node.getBoundsInScreen(it) }
            assertTrue(aligned(actual, expected.bounds))
            assertTrue(actual.width() >= expected.minimum && actual.height() >= expected.minimum)
            val advertised = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            if (enabled) assertTrue(node.isClickable && advertised)
            // Exactly one dispatch outside the polling predicate. No retry and no Compose click fallback.
            active()
            val accepted = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            active()
            Log.i(LOG, "Android $RIGHT window=${expected.window} bounds=$actual min=${expected.minimum} " +
                "enabled=$enabled advertised=$advertised accepted=$accepted")
            accepted
        } catch (t: Throwable) {
            throw note(t)
        } finally {
            acquired?.let { releaseNode(it) }
        }
        active()
        return result
    }

    private fun checkpoint(
        storage: Context, producer: Host, expected: CollageWorkspaceSession,
        current: CollageDocument, events: List<CollageDocument>, phase: String
    ): CollageRootRecoveryStore.Snapshot {
        val want = CollageRootRecoveryStore.Draft(current, expected)
        // The screen does not call onSession for every command. Observe its own durable checkpoint.
        await("$phase root rev=${expected.contentRevision} tile=${expected.selectedPhoto}") {
            val root = readRoot(storage)
            val s = root.draft?.session
            observed = "owner=${s?.documentId} rev=${s?.contentRevision} selected=${s?.selectedPhoto} " +
                "undo=${s?.history?.undo?.size} redo=${s?.history?.redo?.size} " +
                "order=${root.draft?.document?.photos?.map { it.id }} version=${root.version}"
            root.draft == want && root.version != null
        }
        rule.runOnIdle {
            assertEquals(current, producer.document)
            assertEquals(events, producer.publications)
            assertEquals(1, producer.mounts)
            assertEquals(0, producer.disposals)
        }
        val snapshot = readRoot(storage)
        assertEquals(want, snapshot.draft)
        pinRoot(storage, requireNotNull(snapshot.version))
        if (expected.section == CollageSection.TILES) selection(expected.selectedPhoto)
        val undo = rule.onNodeWithContentDescription("Undo").assertIsDisplayed()
        val redo = rule.onNodeWithContentDescription("Redo").assertIsDisplayed()
        if (expected.history.undo.isEmpty()) undo.assertIsNotEnabled() else undo.assertIsEnabled()
        if (expected.history.redo.isEmpty()) redo.assertIsNotEnabled() else redo.assertIsEnabled()
        return snapshot
    }

    private fun namedBytes(storage: Context, ref: NamedProjectRef, expected: CollageDocument): ByteArray {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ref.name.toByteArray(Charsets.UTF_8))
        val file = File(storage.filesDir, "gz_collages/$key.gzc")
        val sidecar = File(storage.filesDir, "named-project-identities/collage/$key.id")
        fun raw(): ByteArray {
            verify(storage.filesDir)
            verify(requireNotNull(sidecar.parentFile?.parentFile))
            for (path in listOf(file, sidecar)) {
                exactDirectory(requireNotNull(path.parentFile), setOf(path))
                noSiblings(path)
                if (path !in pins) pin(path)
            }
            assertEquals(ref.id, bytes(sidecar, 64).toString(Charsets.UTF_8))
            return bytes(file).also { assertEquals(ref.version, sha(it)) }
        }
        // Inspect the actual generation and ID before any load that can perform recovery.
        val saved = raw()
        val json = JSONObject(saved.toString(Charsets.UTF_8))
        assertEquals(2, json.getInt("version"))
        assertEquals("SIDE_BY_SIDE", json.getString("template"))
        assertEquals("LANDSCAPE", json.getString("aspect"))
        val rows = json.getJSONArray("photos")
        assertEquals(3, rows.length())
        for (i in 0..2) {
            val row = rows.getJSONObject(i)
            val item = expected.photos[i]
            assertEquals(item.id, row.getString("id"))
            assertEquals(item.uri, row.getString("uri"))
            val source = row.getJSONObject("sourceIdentity")
            val identity = requireNotNull(item.sourceIdentity)
            assertEquals(identity.sha256, source.getString("sha256"))
            assertEquals(identity.bytes, source.getLong("bytes"))
            assertEquals(128, source.getInt("width"))
            assertEquals(216, source.getInt("height"))
            val edits = row.getString("edits").lines()
            assertEquals("horizontalFlip=${i == 2}", edits.single { it.startsWith("horizontalFlip=") })
            assertEquals("verticalFlip=${i == 0}", edits.single { it.startsWith("verticalFlip=") })
        }
        assertArrayEquals(saved, raw())
        active()
        assertEquals(NamedProject(ref, expected), CollageStore.loadNamed(storage, ref.name))
        assertArrayEquals(saved, raw())
        return saved
    }

    private fun save(name: String, producer: Host): NamedProjectRef {
        option("Save project")
        dialog("Save editable collage")
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.assertIsDisplayed().assertIsEnabled()
        active()
        field.performTextReplacement(name)
        field.assertTextContains(name, substring = false)
        tap(dialogButton("Save"))
        await("producer Save acknowledgment") {
            val s = producer.session
            observed = "owner=${s.documentId} ref=${s.savedProject} rev=${s.contentRevision}"
            s.savedProject?.name == name &&
                rule.onAllNodesWithText("Collage project saved").fetchSemanticsNodes().size == 1 &&
                rule.onAllNodes(hasTestTag("workspace-options") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        return rule.runOnIdle {
            requireNotNull(producer.session.savedProject).also {
                assertEquals(ProjectKind.COLLAGE, it.kind)
                assertEquals(it.id, UUID.fromString(it.id).toString())
            }
        }
    }

    private fun finishHost(host: Host, publications: List<CollageDocument>, expectedSession: CollageWorkspaceSession) {
        tap(rule.onNodeWithContentDescription("Back"))
        await("Back acknowledged and previous composition disposed") {
            rule.runOnIdle { host.backs == 1 && host.disposals == 1 && host.view == null }
        }
        rule.onNodeWithContentDescription(PREVIEW).assertDoesNotExist()
        rule.onNodeWithTag("workspace-options").assertDoesNotExist()
        rule.runOnIdle {
            // Clean Back echoes the resolved work once before notifying the parent.
            assertEquals(publications + host.document, host.publications)
            assertEquals(expectedSession, host.session)
            assertEquals(expectedSession, host.acknowledgments.last())
            assertEquals(1, host.mounts)
        }
    }

    private fun export(
        storage: Context, picker: Destination, owner: String, output: File,
        sentinel: ByteArray, expected: CollageDocument, saved: ByteArray
    ): String {
        val journal = PendingExportJournal(storage.filesDir)
        assertNull(journal.read(ExportWorkspace.COLLAGE))
        assertArrayEquals(sentinel, bytes(output))
        option("Export image…")
        dialog("Export image")
        tap(rule.onNodeWithText("JPEG · JPG  ▾").performScrollTo())
        tap(rule.onNodeWithText("PNG · Lossless"))
        tap(dialogButton("Save PNG"))
        await("one held PNG create-document launch") { rule.runOnIdle { picker.code != null } }
        val picking = requireNotNull(journal.read(ExportWorkspace.COLLAGE))
        assertEquals(PendingExportPhase.PICKING, picking.phase)
        assertEquals(ExportWorkspace.COLLAGE, picking.workspace)
        assertEquals(owner, picking.nativeOwnerId)
        assertEquals("image/png", picking.mime)
        assertEquals("GZEditorPro_Collage.png", picking.filename)
        val recipe = requireNotNull(PendingImageRecipe.decode(picking.recipe))
        assertEquals(ImageExportFormat.PNG, recipe.settings.format)
        assertEquals(SocialPreset.ORIGINAL, recipe.settings.preset)
        assertNull(recipe.settings.customSize)
        assertArrayEquals(saved, recipe.payload.toByteArray(Charsets.UTF_8))
        assertEquals(expected, CollageStore.decode(recipe.payload))
        assertArrayEquals(sentinel, bytes(output))
        val dest = uri(output)
        assertFalse(expected.photos.any { it.uri == dest.toString() })
        rule.runOnIdle {
            verify(output)
            active()
            picker.deliver(dest)
        }
        await("verified destination and retired request", 45_000) {
            val pending = journal.read(ExportWorkspace.COLLAGE)
            observed = "phase=${pending?.phase} id=${pending?.id} bytes=${output.length()}"
            pending == null && output.length() > sentinel.size &&
                rule.onAllNodesWithText("Collage saved • 1600 × 900 • No watermark").fetchSemanticsNodes().size == 1 &&
                rule.onAllNodes(hasTestTag("workspace-options") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        assertEquals(1, picker.launches)
        assertTrue(picker.delivered)
        val stages = File(storage.filesDir, "pending-collage-stages")
        assertTrue(requireNotNull(stages.list()).isEmpty())
        assertNull(journal.read(ExportWorkspace.COLLAGE))
        val png = bytes(output)
        val provider = requireNotNull(storage.contentResolver.openInputStream(dest))
        provider.use {
            val copy = ByteArray(png.size)
            DataInputStream(it).readFully(copy)
            check(it.read() == -1)
            assertArrayEquals(png, copy)
        }
        verify(output)
        active()
        val info = BitmapFactory.Options()
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size, info))
        try {
            assertEquals("image/png", info.outMimeType)
            assertEquals(1600, decoded.width)
            assertEquals(900, decoded.height)
            checkRegions(afterPixels, decoded.width, decoded.height, false, decoded::getPixel)
        } finally {
            decoded.recycle()
        }
        val digest = sha(png)
        Log.i(LOG, "PNG owner=$owner request=${picking.id} bytes=${png.size} sha256=$digest")
        return digest
    }

    // The rule owns only the outer AndroidView. Its ambient jobs never stand in for the
    // editor. Each editor has a dedicated effect tree and an independent frame driver.
    private inner class Lifetime(val host: Host) : IdlingResource {
        // A delayed registry callback from the producer must never be attributed to the adopter.
        val picker: Destination = Destination(this)
        private val parent = Job()
        private val context = AndroidUiDispatcher.Main + parent + CoroutineExceptionHandler { _, t -> note(t) }
        private val composer = Recomposer(context)
        private val runner = CoroutineScope(context).launch { composer.runRecomposeAndApplyChanges() }
        private var childView: ComposeView? = null
        private var effects: Job? = null
        private val previews = mutableSetOf<Job>()
        private var joined = false
        private var registered = false
        private var attempted = false
        override val isIdleNow: Boolean get() = guard { !composer.hasPendingWork }

        init {
            parent.invokeOnCompletion { if (it != null && it !is CancellationException) note(it) }
        }

        fun register() = guard {
            rule.registerIdlingResource(this)
            registered = true
        }

        fun attach(view: ComposeView) {
            check(childView == null)
            childView = view
            view.setParentCompositionContext(composer)
        }

        private fun contains(root: Job, job: Job, depth: Int = 0): Boolean =
            root === job || (depth < 12 && root.children.any { contains(it, job, depth + 1) })

        fun bind(scope: Job) = guard {
            active()
            check(effects == null && scope.isActive && scope !== parent && scope !== runner)
            // Identify this scope's own effect ancestor while it is live. Never
            // infer membership from a job count or from the surrounding rule.
            effects = parent.children.single { it !== runner && contains(it, scope) }
        }

        fun rendering(job: Job): Unit = guard {
            active()
            check(job.isActive && job !== effects && contains(requireNotNull(effects), job))
            previews.add(job)
            Unit
        }

        fun live(rendered: Boolean) {
            active()
            rule.runOnIdle {
                val view = requireNotNull(host.view)
                check(!joined && parent.isActive && runner.isActive && requireNotNull(effects).isActive)
                check(host.mounts == 1 && host.disposals == 0 && view.isAttachedToWindow)
                check(view.parent === childView && view.windowToken === childView?.windowToken)
                if (rendered) check(previews.isNotEmpty())
            }
            active()
        }

        fun drain(end: Long) {
            if (attempted) return
            attempted = true
            val done = CountDownLatch(1)
            try {
                check(Handler(Looper.getMainLooper()).post {
                    try {
                        if (mounted.value === this) mounted.value = null
                        childView?.disposeComposition()
                    } catch (t: Throwable) { note(t) }
                    finally { done.countDown() }
                })
                check(done.await(remaining(end), TimeUnit.MILLISECONDS)) { "disposal timeout" }
                remaining(end)
            } catch (t: Throwable) { note(t) }
            finally {
                try { composer.cancel() } catch (t: Throwable) { note(t) }
                try { parent.cancel() } catch (t: Throwable) { note(t) }
            }
            try {
                runBlocking {
                    check(withTimeoutOrNull(remaining(end)) {
                        composer.join()
                        runner.join()
                        parent.join()
                        true
                    } == true) { "editor drain timed out" }
                }
                remaining(end)
                check(done.count == 0L)
                joined = true
                completed()
            } catch (t: Throwable) { note(t) }
            finally {
                if (registered) {
                    registered = false
                    try { rule.unregisterIdlingResource(this) } catch (t: Throwable) { note(t) }
                }
            }
        }

        fun completed() {
            check(joined && parent.isCompleted && runner.isCompleted && requireNotNull(effects).isCompleted)
            check(parent.children.none() && previews.isNotEmpty() && previews.all { it.isCompleted })
            check(childView?.hasComposition == false && host.disposals == 1 && host.mounts == 1 && host.view == null)
        }
    }

    private val mounted = mutableStateOf<Lifetime?>(null)
    private val owners = mutableListOf<Lifetime>()

    private fun mount(host: Host): Lifetime {
        active()
        owners.forEach { it.completed() }
        val next = Lifetime(host)
        owners.add(next)
        next.register()
        rule.runOnIdle {
            active()
            check(mounted.value == null)
            mounted.value = next
        }
        return next
    }

    private fun joined(lifetime: Lifetime, storage: Context) {
        lifetime.drain(workEnd)
        active()
        exactDirectory(storage.cacheDir, emptySet())
        active()
    }

    private fun cleanup(base: File, root: File, expected: Map<File, String>, end: Long) {
        val files = expected.toMutableMap()
        val dirs = pins.filterValues { it.directory }.keys.filter { it != base }.toMutableSet()
        check(pins.keys == files.keys + dirs + base)
        check(root.parentFile == base && root.name.startsWith("placement-") && root in dirs)
        check((files.keys + dirs).all { it.toPath().startsWith(root.toPath()) })
        fun ready() {
            check(owners.size == 2 && mounted.value == null)
            owners.forEach { it.completed() }
            verify(base)
            active(end)
        }
        fun inventory() {
            ready()
            val entries = files.keys + dirs
            for (dir in dirs) exactDirectory(dir, entries.filter { it.parentFile == dir }.toSet())
            for ((file, hash) in files) check(sha(bytes(file)) == hash)
            ready()
        }
        // Tombstone, named recipe and identity precede output and both original dependencies.
        for (file in files.keys.toList() + dirs.sortedByDescending { it.path.length }) {
            inventory()
            if (file in files) check(sha(bytes(file)) == files.getValue(file))
            else exactDirectory(file, emptySet())
            ready()
            val pin = verify(file)
            active(end)
            Files.delete(file.toPath())
            check(Files.notExists(file.toPath(), NOFOLLOW_LINKS) && Os.fstat(pin.fd).st_nlink == 0L)
            files.remove(file)
            dirs.remove(file)
            active(end)
        }
        check(files.isEmpty() && dirs.isEmpty() && Files.notExists(root.toPath(), NOFOLLOW_LINKS))
        ready()
    }

    @Test(timeout = 220_000L)
    fun nativeRightMovesOnlyTheSelectedPlacementThroughHistoryNamedReopenAndPng() {
        caller = Thread.currentThread()
        workEnd = SystemClock.elapsedRealtime() + 180_000L
        var primary: Throwable? = null
        var retirement: (() -> Unit)? = null
        var drainEnd = workEnd
        try {
            active()
            val activity = rule.activity
            val base = File(activity.filesDir.canonicalFile, "collage-package-sources-v1")
            check(base.mkdir() || Files.isDirectory(base.toPath(), NOFOLLOW_LINKS))
            pin(base, directory = true)
            active()
            val folder = Files.createTempDirectory(base.toPath(), "placement-").toFile()
            pin(folder, directory = true)
            val work = PrivateStorage(activity, folder)
            val anchor = original(folder, "anchor.png", independent)
            val repeat = original(folder, "shared.png", shared)
            val out = File(folder, "result.png")
            val sentinel = byteArrayOf(19, 47, 81, 103)
            active()
            check(out.createNewFile())
            pin(out)
            verify(out)
            active()
            out.writeBytes(sentinel)
            assertEquals(3, setOf(stamp(anchor.file), stamp(repeat.file), stamp(out)).size)
            assertNotEquals(anchor.uri, repeat.uri)
            assertNotEquals(anchor.identity, repeat.identity)
            val fileIds = listOf(anchor.file, repeat.file, out).associateWith(::stamp)
            val c = CollagePhoto(anchor.uri.toString(), id = UUID.randomUUID().toString(),
                sourceIdentity = anchor.identity)
            val a = CollagePhoto(repeat.uri.toString(), EditDocument(mirrored = true),
                UUID.randomUUID().toString(), repeat.identity)
            val b = CollagePhoto(repeat.uri.toString(), EditDocument(flipVertical = true),
                UUID.randomUUID().toString(), repeat.identity)
            assertEquals(3, setOf(c.id, a.id, b.id).size)
            assertEquals(a.uri, b.uri)
            assertEquals(a.sourceIdentity, b.sourceIdentity)
            assertNotEquals(a.edits, b.edits)
            val layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, aspect = CollageAspect.LANDSCAPE,
                gap = 0f, margin = 0f, cornerRadius = 0f, border = 0f, quality = CollageQuality.STANDARD)
            // A is the second occurrence. Looking up the first matching URI would incorrectly move B.
            val original = CollageDocument(listOf(b, a, c), layout)
            val moved = CollageDocument(listOf(b, c, a), layout)
            val seed = CollageWorkspaceSession(entryDocument = original, contentRevision = 7L,
                tileRevisions = mapOf(c.id to 1L, a.id to 2L, b.id to 3L))
            val producer = Host(original, seed)
            val name = "Right " + UUID.randomUUID().toString().take(8)
            assertTrue(CollageStore.names(work).isEmpty())
            assertNull(PendingExportJournal(work.filesDir).read(ExportWorkspace.COLLAGE))
            assertNull(readRoot(work).version)
            preserved(anchor, repeat)

            rule.setContent {
                mounted.value?.let { life ->
                    key(life) {
                        AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                            guard {
                                ComposeView(context).apply {
                                    life.attach(this)
                                    setContent {
                                        val host = life.host
                                        val view = LocalView.current
                                        val composition = rememberCoroutineScope()
                                        DisposableEffect(host) {
                                            guard {
                                                check(mounted.value === life)
                                                life.bind(requireNotNull(composition.coroutineContext[Job]))
                                                host.view = view
                                                host.mounts++
                                            }
                                            onDispose {
                                                guard {
                                                    check(host.mounts == 1 && host.disposals == 0 && host.view === view)
                                                    host.disposals++
                                                    host.view = null
                                                }
                                            }
                                        }
                                        CompositionLocalProvider(LocalContext provides work,
                                            LocalActivityResultRegistryOwner provides life.picker) {
                                            MaterialTheme {
                                                CollageWorkspaceScreenContent(
                                                    document = host.document, onDocument = {
                                                        callback(life) {
                                                            check(mounted.value === life)
                                                            host.publications.add(it)
                                                            host.document = it
                                                        }
                                                    },
                                                    session = host.session, onSession = {
                                                        callback(life) {
                                                            check(mounted.value === life)
                                                            host.acknowledgments.add(it)
                                                            host.session = it
                                                        }
                                                    },
                                                    onBack = {
                                                        callback(life) {
                                                            check(mounted.value === life)
                                                            host.backs++
                                                            mounted.value = null
                                                        }
                                                    },
                                                    onSwitch = { callback(life) { error("unexpected workspace switch") } },
                                                    beforePreviewRender = {
                                                        callback(life) {
                                                            life.rendering(requireNotNull(currentCoroutineContext()[Job]))
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        })
                    }
                }
            }
            val jobs = mount(producer)
            checkpoint(work, producer, seed, original, emptyList(), "populated")
            preview(beforePixels)
            jobs.live(rendered = true)
            chooseSecond()
            val selected = seed.copy(section = CollageSection.TILES, selectedPhoto = 1)
            checkpoint(work, producer, selected, original, emptyList(), "Photo 2 selected")
            preserved(anchor, repeat)

            // One enabled native action. Neither the expected order nor the stacks call production move/history.
            assertTrue("native right activation refused", nativeRight(producer, enabled = true))
            val right = selected.copy(selectedPhoto = 2, contentRevision = 8L,
                history = CollageHistory(undo = listOf(original)))
            val edge = checkpoint(work, producer, right, moved, listOf(moved), "right")
            preview(afterPixels)
            preserved(anchor, repeat)

            // A new Android node at the last slot. A handled return alone says nothing about mutation.
            val disabledResult = nativeRight(producer, enabled = false)
            assertEquals(edge, checkpoint(work, producer, right, moved, listOf(moved), "disabled attempt"))
            preview(afterPixels)
            preserved(anchor, repeat)
            tap(rule.onNodeWithContentDescription("Undo"))
            val undo = selected.copy(contentRevision = 9L, history = CollageHistory(redo = listOf(moved)))
            checkpoint(work, producer, undo, original, listOf(moved, original), "Undo")
            preview(beforePixels)
            preserved(anchor, repeat)
            tap(rule.onNodeWithContentDescription("Redo"))
            val redo = right.copy(contentRevision = 10L)
            val events = listOf(moved, original, moved)
            val redone = checkpoint(work, producer, redo, moved, events, "Redo")
            preview(afterPixels)
            preserved(anchor, repeat)
            assertTrue(producer.acknowledgments.isEmpty())
            Log.i(LOG, "COMMAND owner=${seed.documentId} selected=${a.id} sibling=${b.id} anchor=${c.id} " +
                "revision=7,8,8,9,10 disabledResult=$disabledResult root=${redone.version}")

            exactDirectory(File(work.filesDir, "gz_collages"), emptySet())
            exactDirectory(File(work.filesDir, "named-project-identities/collage"), emptySet())
            val ref = save(name, producer)
            val frozen = namedBytes(work, ref, moved)
            val saved = redo.copy(savedProject = ref, savedDocument = moved, savedHistory = redo.history)
            val finalRoot = checkpoint(work, producer, saved, moved, events, "Save")
            assertEquals(listOf(saved), producer.acknowledgments)
            preserved(anchor, repeat)
            assertEquals(0, jobs.picker.launches)
            finishHost(producer, events, saved)
            joined(jobs, work)
            assertEquals(0, jobs.picker.launches)
            assertEquals(listOf(saved, saved), producer.acknowledgments)
            pinRoot(work, requireNotNull(finalRoot.version))
            assertEquals(finalRoot, readRoot(work))
            assertArrayEquals(frozen, namedBytes(work, ref, moved))
            // Retire only this isolated recovery generation. Named reopen must stand on its own.
            jobs.completed()
            for ((dir, entry) in pins) {
                if (entry.directory && dir != base) {
                    exactDirectory(dir, pins.keys.filter { it.parentFile == dir }.toSet())
                }
            }
            preserved(anchor, repeat)
            assertArrayEquals(sentinel, bytes(out))
            pinRoot(work, requireNotNull(finalRoot.version))
            active()
            val retired = requireNotNull(CollageRootRecoveryStore.discardOwned(work, seed.documentId,
                requireNotNull(finalRoot.version)))
            assertEquals(finalRoot, retired.previous)
            pinRoot(work, retired.version)
            val emptyRoot = readRoot(work)
            assertNull(emptyRoot.draft)
            assertEquals(retired.version, emptyRoot.version)
            assertArrayEquals(frozen, namedBytes(work, ref, moved))

            val blank = CollageWorkspaceSession()
            val receiver = Host(CollageDocument(), blank)
            assertNotEquals(seed.documentId, blank.documentId)
            val fresh = mount(receiver)
            assertNotSame(jobs.picker, fresh.picker)
            val emptyText = "Use Options to add photos or open a saved project."
            await("independent blank receiver") {
                rule.onAllNodesWithText(emptyText).fetchSemanticsNodes().size == 1
            }
            rule.onNodeWithText(emptyText).assertIsDisplayed()
            rule.onNodeWithContentDescription(PREVIEW).assertDoesNotExist()
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            rule.onNodeWithContentDescription("Redo").assertIsNotEnabled()
            rule.runOnIdle {
                assertEquals(blank, receiver.session)
                assertEquals(CollageDocument(), receiver.document)
                assertTrue(receiver.publications.isEmpty() && receiver.acknowledgments.isEmpty())
                assertEquals(1, receiver.mounts)
            }
            fresh.live(rendered = false)
            assertArrayEquals(frozen, namedBytes(work, ref, moved))
            option("Open project…")
            dialog("Saved collages")
            dialogButton("Open").assertIsNotEnabled()
            tap(dialogButton(name).performScrollTo())
            dialogButton(name).assertIsSelected()
            assertTrue(receiver.publications.isEmpty())
            assertArrayEquals(frozen, namedBytes(work, ref, moved))
            tap(dialogButton("Open"))
            await("fresh named adoption") {
                val current = receiver.session
                observed = "owner=${current.documentId} saved=${current.savedProject} rev=${current.contentRevision}"
                current.savedProject == ref && receiver.document == moved
            }
            val newOwner = rule.runOnIdle { receiver.session.documentId }
            assertEquals(3, setOf(seed.documentId, blank.documentId, newOwner).size)
            val reopened = CollageWorkspaceSession(documentId = newOwner, entryDocument = moved,
                savedDocument = moved, savedProject = ref)
            rule.runOnIdle {
                assertEquals(listOf(moved), receiver.publications)
                assertEquals(listOf(reopened), receiver.acknowledgments)
                assertEquals(reopened, receiver.session)
                assertEquals(listOf(b, c, a), receiver.document.photos)
            }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            rule.onNodeWithContentDescription("Redo").assertIsNotEnabled()
            preview(afterPixels)
            fresh.live(rendered = true)
            assertArrayEquals(frozen, namedBytes(work, ref, moved))
            preserved(anchor, repeat)
            tap(chip(SECTIONS, "Photos"))
            selection(0)
            tap(chip(PHOTOS, "Photo 3"))
            selection(2)
            chip(ACTIONS, RIGHT).assertIsNotEnabled()
            assertEquals(a, receiver.document.photos[2])
            val outputDigest = export(work, fresh.picker, newOwner, out, sentinel, moved, frozen)
            assertEquals(moved, receiver.document)
            selection(2)
            finishHost(receiver, listOf(moved), reopened.copy(section = CollageSection.TILES, selectedPhoto = 2))
            joined(fresh, work)
            assertEquals(0, jobs.picker.launches)
            assertEquals(1, fresh.picker.launches)
            assertTrue(fresh.picker.delivered)
            assertEquals(events + moved, producer.publications)
            assertEquals(moved, producer.document)
            assertEquals(saved, producer.session)
            assertEquals(listOf(saved, saved), producer.acknowledgments)
            assertEquals(2, receiver.acknowledgments.size)
            pinRoot(work, retired.version)
            assertEquals(emptyRoot, readRoot(work))
            assertArrayEquals(frozen, namedBytes(work, ref, moved))
            preserved(anchor, repeat)
            assertNull(PendingExportJournal(work.filesDir).read(ExportWorkspace.COLLAGE))
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
            fileIds.forEach { (file, id) -> assertEquals(id, stamp(file)) }
            val owned = linkedMapOf(
                rootFile(work) to retired.version,
                File(work.filesDir, "gz_collages/$key.gzc") to ref.version,
                File(work.filesDir, "named-project-identities/collage/$key.id") to sha(ref.id.toByteArray()),
                out to outputDigest, anchor.file to anchor.identity.sha256, repeat.file to repeat.identity.sha256
            )
            Log.i(LOG, "ROUND_TRIP producer=${seed.documentId} blank=${blank.documentId} " +
                "opened=$newOwner id=${ref.id} version=${ref.version} output=${owned[out]}")
            retirement = { cleanup(base, folder, owned, drainEnd) }
            active()
        } catch (problem: Throwable) {
            primary = note(problem)
            throw requireNotNull(primary)
        } finally {
            drainEnd = min(workEnd, SystemClock.elapsedRealtime()) + 30_000L
            try {
                for (owner in owners) {
                    try { owner.drain(drainEnd) } catch (problem: Throwable) { note(problem) }
                }
                active(workEnd)
                active(drainEnd)
                requireNotNull(retirement).invoke()
            } catch (problem: Throwable) { note(problem) }
            finally {
                for (fd in descriptors.asReversed()) {
                    try { Os.close(fd) } catch (problem: Throwable) { note(problem) }
                }
            }
            if (primary == null) active(drainEnd)
        }
    }
}

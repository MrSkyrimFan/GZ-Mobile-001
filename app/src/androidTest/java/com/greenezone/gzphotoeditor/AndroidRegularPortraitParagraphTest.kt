package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import com.greenezone.gzphotoeditor.editor.TextVerticalAlignment
import com.greenezone.gzphotoeditor.ui.EditTab
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith


@RunWith(AndroidJUnit4::class)
class AndroidRegularPortraitParagraphTest {
    @get:Rule val compose = createEmptyComposeRule()

    private class Budget(private val label: String, private val limitNs: Long) {
        private val start = System.nanoTime()
        private var first: String? = null
        private var latest: String? = null
        private var last = "no sample"
        private var count = 0
        private fun elapsed() = System.nanoTime() - start
        fun checkTime(stage: String) {
            if (elapsed() >= limitNs) throw AssertionError("Late $label at $stage")
        }
        fun sample(ok: Boolean, terms: String): Boolean {
            last = "match=$ok $terms"
            count++
            if (!ok) {
                if (first == null) first = last
                latest = last
            }
            checkTime("sample $count")
            return ok
        }
        fun finish() {
            checkTime("return")
            check(count > 0) { "$label returned without a sample" }
        }
        fun details() = "$label samples=$count first refusal=$first latest refusal=$latest " +
            "last=$last elapsedNs=${elapsed()} limitNs=$limitNs"
    }

    private fun <T> bounded(label: String, limitNs: Long = 15_000_000_000L, action: (Budget) -> T): T {
        val budget = Budget(label, limitNs)
        try {
            val result = action(budget)
            budget.finish()
            return result
        } catch (failure: Throwable) {
            failure.addSuppressed(AssertionError(budget.details()))
            throw failure
        }
    }

    private class Cleanup(private val primary: Throwable?) {
        private var first = primary
        fun attempt(action: () -> Unit) {
            try {
                action()
            } catch (failure: Throwable) {
                val earlier = first
                if (earlier == null) first = failure else if (earlier !== failure) earlier.addSuppressed(failure)
            }
        }
        fun finish() {
            if (primary == null) first?.let { throw it }
        }
    }

    private fun available(node: SemanticsNode) = SemanticsProperties.Disabled !in node.config &&
        SemanticsActions.OnClick in node.config && node.config[SemanticsActions.OnClick].action != null

    private fun selected(node: SemanticsNode) =
        SemanticsProperties.Selected in node.config && node.config[SemanticsProperties.Selected]

    private class Contact(val node: SemanticsNode, val parent: SemanticsNode, val hit: Rect) {
        val id = node.id
        val layout = node.layoutInfo
        val parentId = parent.id
        val parentLayout = parent.layoutInfo
        val bounds = node.boundsInRoot
        val clip = parent.boundsInRoot
        fun placed() = layout.coordinates.isAttached && layout.isPlaced &&
            parentLayout.coordinates.isAttached && parentLayout.isPlaced
        fun unchanged(next: Contact): Boolean =
            next.id == id && next.layout === layout &&
                next.parentId == parentId && next.parentLayout === parentLayout &&
                next.bounds == bounds && next.clip == clip && next.hit == hit
    }

    private fun reachable(hit: Rect, density: Float) =
        hit.width + 1f >= 48f * density && hit.height + 1f >= 48f * density

    private fun measuredRow(measured: Int, visible: Float, density: Float) =
        measured + 1f >= 48f * density && visible + 1f >= 48f * density

    @Test fun portraitParagraphKeepsToolsAndViewportAcrossResizeAndUndo() {
        val bytes = ByteArrayOutputStream().also { output ->
            val image = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.DKGRAY)
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                image.recycle()
            }
        }.toByteArray()
        val paragraph = TextParagraph()
        val caption = TextOverlay(content = "First line\nSecond line", paragraph = paragraph)
        val original = EditDocument(creative = CreativeDocument(text = listOf(caption)))
        val moved = original.copy(creative = original.creative.copy(text = listOf(
            caption.copy(paragraph = paragraph.copy(verticalAlignment = TextVerticalAlignment.BOTTOM))
        )))
        val name = "Portrait paragraph"
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = target.contentResolver
        val root = Files.createTempDirectory(target.cacheDir.toPath(), "r05-dng-route-")
        var rootIdentity: android.system.StructStat? = null
        val prefs = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        var opening: MainActivity? = null
        val mounted = AtomicBoolean()
        var workspace: RegularDngWorkspace? = null
        var owned: Uri? = null
        var verifyNamed: (() -> Unit)? = null
        var first: Throwable? = null
        var retirement: Cleanup? = null
        val scoped = object : ContextWrapper(target) {
            override fun getSharedPreferences(key: String, mode: Int): android.content.SharedPreferences {
                check(key.startsWith(root.fileName.toString() + "-") && File(key).name == key)
                prefs += key
                return super.getSharedPreferences(key, mode)
            }
            override fun deleteSharedPreferences(key: String): Boolean {
                var removed = false
                requireNotNull(retirement).attempt {
                    check(key in prefs && File(key).name == key)
                    removed = target.deleteSharedPreferences(key)
                    // Opening preferences read-only may never create an XML file.
                    val file = File(File(target.applicationInfo.dataDir, "shared_prefs"), "$key.xml")
                    check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                        Files.notExists(File(file.path + ".bak").toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        "Isolated preferences remain after deletion (reported=$removed)"
                    }
                    prefs.remove(key)
                }
                return removed
            }
        }
        try {
            check(root.parent == target.cacheDir.toPath() && Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            rootIdentity = android.system.Os.lstat(root.toString())
            val fixture = RegularDngWorkspace(scoped, root.toFile())
            workspace = fixture
            // Retain the exact URI even if the first write or stream close fails.
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-r05-portrait-paragraph-${UUID.randomUUID()}.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val source = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            owned = source
            requireNotNull(resolver.openOutputStream(source, "wt")).use { it.write(bytes) }
            assertTrue(ProjectStore.save(fixture.storage, name, source, original))
            val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
            check(named.content.image == source && named.content.document == original && named.content.linkedWork == null)
            verifyNamed = { assertTrue("Named project changed", named == ProjectStore.loadNamed(fixture.storage, name)) }
            val pickers = RegularDngPickers()
            val roomy = mutableStateOf(false)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                var density = 0f
                scenario.onActivity { host ->
                    activity = host
                    opening = host
                    val isolated = object : ContextWrapper(host) {
                        override fun getFilesDir() = fixture.storage.filesDir
                        override fun getCacheDir() = fixture.storage.cacheDir
                        override fun getSharedPreferences(key: String, mode: Int) =
                            fixture.storage.getSharedPreferences(key, mode)
                    }
                    host.setContent {
                        DisposableEffect(host) {
                            mounted.set(true)
                            onDispose { mounted.set(false) }
                        }
                        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                            BoxWithConstraints(Modifier.fillMaxSize().testTag("paragraph-safe"),
                                contentAlignment = Alignment.Center) {
                                val height = if (roomy.value) 760.dp else 478.dp
                                val scale = if (roomy.value) minOf(1f, (maxHeight - 2.dp) / height) else 1f
                                val measured = LocalDensity.current.density * scale
                                SideEffect { density = measured }
                                CompositionLocalProvider(
                                    LocalContext provides isolated,
                                    LocalActivityResultRegistryOwner provides pickers,
                                    LocalDensity provides Density(measured, fontScale = 1f)
                                ) {
                                    MaterialTheme(colorScheme = darkColorScheme()) {
                                        Box(Modifier.requiredSize(320.dp, height).testTag("paragraph-host")) {
                                            PhotoEditorScreen(recoverStandaloneRegular = true)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val host = compose.onNodeWithTag("paragraph-host")
                val safe = compose.onNodeWithTag("paragraph-safe")
                fun bounds(node: SemanticsNodeInteraction) = node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                var mountedHost: SemanticsNode? = null
                fun current(): SemanticsNode {
                    val outer = host.assertIsDisplayed().fetchSemanticsNode()
                    val previous = mountedHost
                    check(mounted.get() && activity === opening && !activity.isFinishing && !activity.isDestroyed &&
                        activity.window.decorView.isAttachedToWindow && outer.layoutInfo.isAttached)
                    check(previous == null || (previous.id == outer.id && previous.layoutInfo === outer.layoutInfo))
                    mountedHost = outer
                    val visible = outer.boundsInRoot
                    val usable = bounds(safe)
                    check(visible.intersect(usable) == visible) { "Host $visible outside safe area $usable" }
                    assertEquals(320f * density, visible.width, 1f)
                    assertEquals((if (roomy.value) 760f else 478f) * density, visible.height, 1f)
                    return outer
                }
                fun ancestor(node: SemanticsNode, parent: SemanticsNode) =
                    generateSequence(node.parent) { it.parent }.any {
                        it.id == parent.id && it.layoutInfo === parent.layoutInfo
                    }
                fun checkPeers(control: SemanticsNode, peers: List<SemanticsNode>, hit: Rect, clip: Rect) {
                    check(peers.count { it.id == control.id } == 1)
                    for (other in peers) {
                        if (other.id == control.id || !other.layoutInfo.isAttached) continue
                        val adjacent = other.touchBoundsInRoot.intersect(clip)
                        check(adjacent.isEmpty || !adjacent.overlaps(hit)) {
                            "Overlapping controls ${control.id} $hit and ${other.id} $adjacent"
                        }
                    }
                }
                fun openingAction(
                    phase: String, matcher: SemanticsMatcher, owner: SemanticsMatcher,
                    reveal: Boolean, touch: Boolean
                ) = bounded(phase) { budget ->
                    val targetNode = compose.onNode(matcher)
                    var scrolled = !reveal
                    fun measure(): Contact? {
                        val outer = current()
                        val matches = compose.onAllNodes(matcher).fetchSemanticsNodes()
                        val node = matches.singleOrNull()
                        val parent = node?.let { generateSequence(it.parent) { p -> p.parent }
                            .firstOrNull { p -> owner.matches(p) } }
                        val attached = node?.layoutInfo?.isAttached == true
                        val enabled = node != null && available(node)
                        val ready = node != null && attached && parent != null && parent.layoutInfo.isAttached &&
                            enabled && scrolled && targetNode.isDisplayed()
                        val terms = "matches=${matches.size}/1 id=${node?.id} owner=${parent?.id} " +
                            "host=${outer.id} attached=$attached enabled=$enabled revealed=$scrolled"
                        if (!budget.sample(ready, terms)) {
                            check(matches.size <= 1) { "Ambiguous $phase" }
                            if (node != null && parent != null && attached && !scrolled) {
                                budget.checkTime("before reveal")
                                targetNode.performScrollTo()
                                scrolled = true
                            }
                            return null
                        }
                        val receiver = requireNotNull(node)
                        val boundary = requireNotNull(parent)
                        val clip = boundary.boundsInRoot
                        val hit = receiver.touchBoundsInRoot.intersect(clip)
                        check(hit.contains(receiver.boundsInRoot.center) && !receiver.boundsInRoot.isEmpty)
                        val peers = compose.onAllNodes(hasClickAction() and hasAnyAncestor(owner)).fetchSemanticsNodes()
                        checkPeers(receiver, peers, hit, clip)
                        return Contact(receiver, boundary, hit)
                    }
                    var ready: Contact? = null
                    compose.waitUntil(15_000) {
                        ready = measure()
                        ready != null
                    }
                    compose.waitForIdle()
                    check(requireNotNull(ready).unchanged(requireNotNull(measure()))) { "$phase changed before contact" }
                    budget.checkTime("before contact")
                    if (touch) targetNode.performTouchInput { click(center) } else targetNode.performClick()
                }
                openingAction("Options", hasTestTag("workspace-options") and hasText("Options"),
                    hasTestTag("paragraph-host"), reveal = false, touch = true)
                openingAction("Open command", hasTestTag("workspace-command-open_project") and hasText("Open project…"),
                    isPopup(), reveal = true, touch = true)
                openingAction("Named row", hasText(name, substring = false),
                    isDialog(), reveal = true, touch = false)
                openingAction("Open confirmation", hasText("Open project", substring = false),
                    isDialog(), reveal = false, touch = false)
                fun owner(phase: String, expected: NativeRegularState? = null) = bounded(phase) { budget ->
                    var accepted: NativeRegularState? = null
                    compose.waitUntil(15_000) {
                        val outer = current()
                        val strips = compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes()
                        val strip = strips.singleOrNull()
                        val attached = strip != null && strip.layoutInfo.isAttached && ancestor(strip, outer)
                        val loaded = runBlocking {
                            suspend fun active() = when (val catalog = fixture.store.recover()) {
                                is NativeWorkResult.Ok -> catalog.value.active?.ref
                                is NativeWorkResult.Failed -> error("Catalog failed: ${catalog.reason}")
                            }
                            val ref = active()
                            if (ref == null) {
                                budget.sample(false, "no active ref host=${outer.id} strips=${strips.size}/1")
                                return@runBlocking null
                            }
                            budget.checkTime("before load")
                            when (val result = fixture.store.load(ref)) {
                                is NativeWorkResult.Ok -> {
                                    // A previous active ref can now be a perfectly readable draft.
                                    val loaded = result.value
                                    if (loaded.ref == ref && active() == ref) loaded else {
                                        budget.sample(false, "active ref changed during load")
                                        null
                                    }
                                }
                                is NativeWorkResult.Failed -> {
                                    budget.sample(false, "load failed=${result.reason}")
                                    check(result.reason == NativeWorkFailure.STALE)
                                    null
                                }
                            }
                        } ?: return@waitUntil false
                        val state = loaded.state
                        val actual = state.regular
                        val route = state.mode == NativeWorkMode.REGULAR && state.pro == null && state.link == null
                        val summary = "mode=${state.mode}/REGULAR pro=${state.pro != null} linked=${state.link != null} " +
                            "strips=${strips.size}/1 attached=$attached"
                        if (actual == null) return@waitUntil budget.sample(false, "$summary missing regular state")
                        val wanted = expected ?: NativeRegularState(
                            ownerId = actual.ownerId, sourceId = actual.ownerId, sourceRevision = 0L,
                            contentRevision = 1L, uri = source, document = original, entry = original, clean = original,
                            reset = EditDocument(), history = EditHistory(), savedRef = named.project, precision = null,
                            precisionFormat = RegularPrecisionFormat.PNG16, ordinaryOriginalProof = actual.ordinaryOriginalProof
                        )
                        val sameOwner = state.id == loaded.ref.id && state.id == actual.ownerId &&
                            actual.ownerId.isNotBlank() && actual.ownerId == wanted.ownerId
                        val sameSource = actual.uri == source && actual.savedRef == named.project &&
                            actual.sourceId == wanted.sourceId && actual.sourceRevision == wanted.sourceRevision
                        val revision = actual.contentRevision == wanted.contentRevision
                        val document = actual.document == wanted.document
                        val matches = actual == wanted
                        val terms = "$summary owner=$sameOwner source=$sameSource " +
                            "revision=${actual.contentRevision}/${wanted.contentRevision} document=$document " +
                            "alignment=${actual.document.creative.text.singleOrNull()?.paragraph?.verticalAlignment}/" +
                            "${wanted.document.creative.text.single().paragraph?.verticalAlignment} " +
                            "viewport=${actual.viewport}/${wanted.viewport} history=${actual.history == wanted.history} " +
                            "undo=${actual.history.undo.size}/${wanted.history.undo.size} " +
                            "redo=${actual.history.redo.size}/${wanted.history.redo.size} " +
                            "entry=${actual.entry == wanted.entry} clean=${actual.clean == wanted.clean} " +
                            "reset=${actual.reset == wanted.reset} precision=${actual.precision == wanted.precision} " +
                            "format=${actual.precisionFormat}/${wanted.precisionFormat} " +
                            "proof=${actual.ordinaryOriginalProof == wanted.ordinaryOriginalProof} exact=$matches"
                        val ok = budget.sample(route && attached && sameOwner && sameSource && matches, terms)
                        check(route && sameOwner && sameSource) { "Unexpected active work in $phase" }
                        check(!revision || document) { "Wrong document at matching revision in $phase" }
                        if (ok) accepted = actual
                        ok
                    }
                    current()
                    requireNotNull(accepted)
                }
                val before = owner("Named open")
                assertEquals(original, before.clean)
                assertTrue(before.history.undo.isEmpty() && before.history.redo.isEmpty())
                val controls = compose.onNodeWithTag("regular-portrait-controls")
                val header = compose.onNodeWithTag("regular-portrait-header")
                val footer = compose.onNodeWithTag("regular-portrait-footer")
                val tools = compose.onNodeWithTag("workspace-tools")
                val compare = compose.onNodeWithText("Before", substring = false)
                val collapse = compose.onNodeWithContentDescription("Collapse tools")
                val undo = compose.onNodeWithContentDescription("Undo")
                val alignment = "regular-text-paragraph-vertical-alignment"
                val paragraphRow = "regular-text-controls"
                val bar = compose.onNodeWithTag("workspace-tools-bar")
                val expand = compose.onNodeWithContentDescription("Expand tools")
                val edited = compose.onNodeWithText("Edited", substring = false)
                fun contact(
                    control: SemanticsNodeInteraction, parent: SemanticsNode, clip: Rect,
                    peers: List<SemanticsNode>, expected: Boolean? = null
                ): Contact {
                    val targetNode = control.assertIsDisplayed().fetchSemanticsNode()
                    check(available(targetNode) && targetNode.layoutInfo.isAttached && parent.layoutInfo.isAttached &&
                        ancestor(targetNode, parent))
                    if (expected != null) {
                        check(selected(targetNode) == expected) { "Selected=${selected(targetNode)}/$expected" }
                        if (expected) check(peers.none { it.id != targetNode.id && selected(it) })
                    }
                    val hit = targetNode.touchBoundsInRoot.intersect(clip)
                    val visible = targetNode.boundsInRoot
                    check(reachable(hit, density) && !visible.isEmpty && hit.contains(visible.center) &&
                        visible.intersect(clip) == visible) {
                        "48dp target ${targetNode.id} measured=${targetNode.size} hit=$hit visible=$visible owner=$clip"
                    }
                    checkPeers(targetNode, peers, hit, clip)
                    return Contact(targetNode, parent, hit)
                }
                fun footerContact(
                    control: SemanticsNodeInteraction, collapsed: Boolean = false,
                    comparing: Boolean = false, originalFrame: Boolean = false
                ): Contact {
                    val outer = current()
                    val bottom = if (originalFrame) outer else footer.assertIsDisplayed().fetchSemanticsNode()
                    val row = bar.assertIsDisplayed().fetchSemanticsNode()
                    val clip = bottom.boundsInRoot.intersect(outer.boundsInRoot)
                    val measured = row.boundsInRoot.intersect(clip)
                    check(ancestor(row, bottom) && measuredRow(row.size.height, measured.height, density)) {
                        "Tools row measured=${row.size} visible=$measured owner=$clip density=$density"
                    }
                    val toggle = if (collapsed) expand else collapse
                    val comparison = if (comparing) edited else compare
                    val peers = listOf(comparison, tools, toggle).map { it.assertIsDisplayed().fetchSemanticsNode() }
                    check(peers.map { it.id }.distinct().size == 3 && peers.all { ancestor(it, bottom) })
                    val upper = contact(comparison, bottom, clip, peers)
                    val lower = contact(tools, row, measured, peers)
                    val switch = contact(toggle, row, measured, peers)
                    check(!upper.hit.overlaps(lower.hit) && !upper.hit.overlaps(switch.hit))
                    return when (control) {
                        comparison -> upper
                        tools -> lower
                        toggle -> switch
                        else -> error("Unexpected footer control")
                    }
                }
                fun headerContact(control: SemanticsNodeInteraction): Contact {
                    val outer = current()
                    val parent = header.assertIsDisplayed().fetchSemanticsNode()
                    check(ancestor(parent, outer))
                    val peers = compose.onAllNodes(hasClickAction() and
                        hasAnyAncestor(hasTestTag("regular-portrait-header"))).fetchSemanticsNodes()
                    return contact(control, parent, parent.boundsInRoot.intersect(outer.boundsInRoot), peers)
                }
                fun stable(
                    label: String, budget: Budget, forNative: Boolean = false, measure: () -> Contact
                ): NativeWorkspaceControlAnchor? {
                    val firstContact = measure()
                    budget.sample(true, "revealed id=${firstContact.id} hit=${firstContact.hit}")
                    val anchor = if (forNative) {
                        check(firstContact.placed()) { "Unplaced $label before native contact" }
                        val windowBounds = firstContact.node.boundsInWindow
                        budget.checkTime("before native contact capture")
                        requireNotNull(NativeWorkspaceControlAnchor.capture(
                            activity, firstContact.id, firstContact.layout, windowBounds
                        )) { "Missing focused contact window for $label" }
                    } else null
                    compose.waitForIdle()
                    val lastContact = measure()
                    check(budget.sample(firstContact.unchanged(lastContact) && (!forNative || lastContact.placed()),
                        "id=${lastContact.id} hit=${lastContact.hit} owner=${lastContact.parentId}")) {
                        "Changed $label receiver before contact"
                    }
                    anchor?.checkReceiver(lastContact.id, lastContact.layout, lastContact.node.boundsInWindow)
                    return anchor
                }
                fun touch(label: String, control: SemanticsNodeInteraction, measure: () -> Contact) =
                    bounded(label) { budget ->
                        stable(label, budget, measure = measure)
                        budget.checkTime("before contact")
                        control.performTouchInput { click(center) }
                    }
                fun native(
                    label: String, control: SemanticsNodeInteraction, selection: Boolean?,
                    outer: Budget, anchor: NativeWorkspaceControlAnchor
                ) = bounded("Native $label", 5_000_000_000L) { budget ->
                    budget.sample(true, "enabled=true selection=$selection click=true")
                    nativeWorkspaceControlWithContact(activity, control, label, enabled = true, anchor = anchor,
                        beforeClick = {
                            outer.checkTime("native click")
                            budget.checkTime("native click")
                        }, click = true, selected = selection)
                    outer.checkTime("native return")
                }

                var footerChecked = false
                fun rail(tag: String, index: Int, label: String, tap: Boolean = false, activate: Boolean = false) =
                    bounded("Rail $label") { budget ->
                        val row = compose.onNodeWithTag(tag)
                        fun verticalOwner() = generateSequence(row.fetchSemanticsNode().parent) { it.parent }
                            .firstOrNull { SemanticsProperties.VerticalScrollAxisRange in it.config }
                        val owner = verticalOwner()
                        if (owner == null) {
                            // Reach the old clipped Tools row before relying on the new scroll owner.
                            check(!footerChecked && (tag == "photo-tools" || tag == paragraphRow))
                            row.performScrollToIndex(index)
                        } else {
                            row.performScrollTo().performScrollToIndex(index)
                        }
                        val within = hasAnyAncestor(hasTestTag(tag))
                        val control = compose.onNode(within and hasText(label, substring = false))
                        control.performScrollTo()
                        fun measured(wantSelected: Boolean): Contact {
                            val outer = current()
                            val parent = row.assertIsDisplayed().fetchSemanticsNode()
                            check(ancestor(parent, outer))
                            val peers = compose.onAllNodes(within and hasClickAction()).fetchSemanticsNodes()
                            var clip = parent.boundsInRoot.intersect(outer.boundsInRoot)
                            if (owner != null) {
                                val now = requireNotNull(verticalOwner())
                                check(owner.id == now.id && owner.layoutInfo === now.layoutInfo)
                                if (footerChecked) check(controls.fetchSemanticsNode().id == now.id)
                                clip = clip.intersect(now.boundsInRoot)
                                if (activate) check(now.config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f) {
                                    "Alignment must require vertical travel"
                                }
                            }
                            return contact(control, parent, clip, peers, wantSelected)
                        }
                        val anchor = stable(label, budget, forNative = activate) { measured(!tap && !activate) }
                        budget.checkTime("before contact")
                        if (activate) native(label, control, false, budget, requireNotNull(anchor))
                        if (tap) {
                            control.performTouchInput { click(center) }
                            compose.waitForIdle()
                            if (tag != "photo-tools") {
                                // Paragraph changes a setting in the current, still visible rail.
                                val after = measured(true)
                                budget.sample(true, "selected id=${after.node.id} hit=${after.hit}")
                            } else {
                                // The new deck resets vertical scroll. Its live tab may now be below the clip.
                                val tab = EditTab.entries[index]
                                val cropRow = "crop-transforms"
                                val deckTag = when (tab) {
                                    EditTab.TEXT -> paragraphRow
                                    EditTab.CROP -> cropRow
                                    else -> error("Unexpected portrait tab")
                                }
                                val outer = current()
                                val rail = row.fetchSemanticsNode()
                                val active = verticalOwner()
                                val boundary = active ?: outer
                                val sameOwner = if (owner == null) active == null && !footerChecked else
                                    active != null && active.id == owner.id && active.layoutInfo === owner.layoutInfo &&
                                        ancestor(active, outer)
                                fun live(node: SemanticsNode) = node.layoutInfo.isAttached && node.layoutInfo.isPlaced
                                val matches = compose.onAllNodes(within and hasText(label, substring = false))
                                    .fetchSemanticsNodes()
                                val chosen = matches.singleOrNull()
                                val selections = compose.onAllNodes(within).fetchSemanticsNodes().filter { selected(it) }
                                val decks = compose.onAllNodes(hasTestTag(paragraphRow) or hasTestTag(cropRow))
                                    .fetchSemanticsNodes()
                                val deck = decks.singleOrNull()
                                val liveRail = live(boundary) && live(rail) && ancestor(rail, boundary)
                                val liveTab = chosen != null && live(chosen) && ancestor(chosen, rail)
                                val enabled = chosen != null && available(chosen)
                                val exclusive = chosen != null && selected(chosen) && selections.singleOrNull()?.id == chosen.id
                                val liveDeck = deck != null && live(deck) && ancestor(deck, boundary) &&
                                    hasTestTag(deckTag).matches(deck) && compose.onAllNodes(
                                        hasAnyAncestor(hasTestTag(deckTag)) and hasClickAction()
                                    ).fetchSemanticsNodes().any { live(it) && available(it) && ancestor(it, deck) }
                                val correct = tab.title == label && sameOwner && liveRail && liveTab && enabled &&
                                    exclusive && liveDeck
                                check(budget.sample(correct, "tab=$label matches=${matches.size}/1 selected=${selections.size}/1 " +
                                    "owner=$sameOwner rail=$liveRail live=$liveTab enabled=$enabled exclusive=$exclusive " +
                                    "expectedDeck=$deckTag decks=${decks.size}/1 liveDeck=$liveDeck"))
                            }
                        }
                    }
                fun chrome(tall: Boolean, resize: Boolean = false) = bounded("Chrome tall=$tall") { budget ->
                    if (resize) compose.runOnIdle { roomy.value = tall }
                    compose.waitForIdle()
                    val outer = current().boundsInRoot
                    assertEquals(320f * density, outer.width, 1f)
                    assertEquals((if (tall) 760f else 478f) * density, outer.height, 1f)
                    val top = bounds(header)
                    val bottom = bounds(footer)
                    val middle = bounds(controls)
                    val range = controls.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                    assertEquals(outer.top, top.top, 1f)
                    assertEquals(outer.bottom, bottom.bottom, 1f)
                    assertEquals(bottom.top, middle.bottom, 1f)
                    assertTrue("Canvas needs a free tap area", middle.top - top.bottom + 1f >= 48f * density)
                    assertEquals("Only the short portrait should overflow", !tall, range.maxValue() > 0f)
                    if (tall) assertEquals(0f, range.value(), 0f)
                    footerContact(tools)
                    headerContact(compose.onNodeWithTag("workspace-options"))
                    budget.sample(true, "host=$outer top=$top controls=$middle footer=$bottom")
                }

                rail("photo-tools", EditTab.TEXT.ordinal, "Text", tap = true)
                rail(paragraphRow, 13, "Paragraph", tap = true)
                // A 43dp row can expose an expanded hit rectangle above the physical row.
                footerContact(tools, originalFrame = true)
                footerChecked = true
                val textState = owner("Text", before.copy(
                    viewport = NativeRegularViewport("TEXT", 1f, 0f, 0f, selectedObjectIndex = 0)
                ))
                chrome(tall = false)
                rail(alignment, 2, "Center")
                rail(alignment, 3, "Bottom", activate = true)
                rail(alignment, 3, "Bottom")
                val changed = owner("Bottom", textState.copy(
                    document = moved, contentRevision = textState.contentRevision + 1,
                    history = textState.history.checkpoint(original, moved)
                ))
                assertEquals(listOf(original), changed.history.undo)
                assertTrue(changed.history.redo.isEmpty())
                chrome(tall = false)
                touch("Before", compare) { footerContact(compare) }
                touch("Edited", edited) { footerContact(edited, comparing = true) }
                compare.assertIsDisplayed()
                chrome(tall = true, resize = true)
                rail(alignment, 3, "Bottom")
                owner("Roomy", changed)
                chrome(tall = false, resize = true)
                rail(alignment, 3, "Bottom")
                assertTrue("Alignment must scroll back into view after the roomy resize",
                    controls.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
                touch("Undo", undo) { headerContact(undo) }
                val restored = owner("Undo", textState.copy(
                    contentRevision = changed.contentRevision + 1,
                    history = requireNotNull(changed.history.undo(moved)).second
                ))
                assertTrue(restored.history.undo.isEmpty())
                assertEquals(listOf(moved), restored.history.redo)
                rail(alignment, 2, "Center")
                touch("Collapse text", collapse) { footerContact(collapse) }
                bounded("Collapsed text") { budget ->
                    compose.onNodeWithTag(paragraphRow).assertDoesNotExist()
                    expand.assertIsDisplayed()
                    val anchor = stable("Tools", budget, forNative = true) { footerContact(tools, collapsed = true) }
                    budget.checkTime("before Tools")
                    native("Tools", tools, null, budget, requireNotNull(anchor))
                }
                rail("photo-tools", EditTab.TEXT.ordinal, "Text")
                rail("photo-tools", EditTab.CROP.ordinal, "Crop", tap = true)
                val cropped = owner("Crop", restored.copy(viewport = NativeRegularViewport("CROP", 1f, 0f, 0f)))
                val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
                fun insetCanvas(expanded: Boolean) = bounded("Canvas expanded=$expanded") { budget ->
                    compose.waitForIdle()
                    current()
                    val exposed = bounds(canvas)
                    val upper = bounds(header).bottom
                    val lower = if (expanded) bounds(controls).top else bounds(footer).top
                    assertTrue("Crop needs two 16dp margins and a 48dp tap", lower - upper + 1f >= 80f * density)
                    assertTrue(exposed.height + 1f >= 48f * density)
                    assertTrue(exposed.top >= upper - 1f && exposed.bottom <= lower + 1f)
                    budget.sample(true, "canvas=$exposed limits=$upper..$lower")
                    exposed
                }
                val expanded = insetCanvas(expanded = true)
                touch("Collapse crop", collapse) { footerContact(collapse) }
                assertTrue("Collapsed dock must release the canvas", insetCanvas(expanded = false).height > expanded.height)
                touch("Tools", tools) { footerContact(tools, collapsed = true) }
                val recovered = insetCanvas(expanded = true)
                assertEquals(expanded.top, recovered.top, 1f)
                assertEquals(expanded.bottom, recovered.bottom, 1f)
                owner("Recovered", cropped)
                RegularDngEditor(compose, pickers, fixture.store)
                    .assertLaunchCounts(dng = 0, ordinary = 0, destination = 0)
            }
        } catch (failure: Throwable) {
            first = failure
            throw failure
        } finally {
            val cleanup = Cleanup(first)
            retirement = cleanup
            val current = workspace
            var retired = false
            cleanup.attempt {
                check(opening?.isDestroyed != false && !mounted.get()) { "Portrait owner has not closed" }
                if (current != null) bounded("Portrait native work retirement") { budget ->
                    runBlocking {
                        withTimeout(15_000L) {
                            while (true) {
                                val leases = current.store.outstandingStageLeasesForTest()
                                if (budget.sample(leases == 0, "outstanding stages=$leases/0")) break
                                kotlinx.coroutines.delay(10L)
                            }
                        }
                    }
                }
                retired = true
            }
            if (retired) {
                cleanup.attempt { verifyNamed?.invoke() }
                owned?.let { source ->
                    cleanup.attempt { assertArrayEquals(bytes, requireNotNull(current).read(source)) }
                    cleanup.attempt { assertEquals("Delete the owned PNG exactly once", 1, resolver.delete(source, null, null)) }
                }
                cleanup.attempt {
                    check(root.parent == target.cacheDir.toPath() && Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
                    val created = requireNotNull(rootIdentity)
                    val closing = android.system.Os.lstat(root.toString())
                    check(created.st_dev == closing.st_dev && created.st_ino == closing.st_ino) { "Fixture root replaced" }
                    Files.walk(root).use { paths -> check(paths.noneMatch { Files.isSymbolicLink(it) }) }
                    if (current != null) {
                        current.close()
                    } else {
                        // Only the two empty directories created by a failed constructor can be ours.
                        Files.deleteIfExists(root.resolve("files"))
                        Files.deleteIfExists(root.resolve("cache"))
                        Files.delete(root)
                    }
                }
                cleanup.attempt { check(prefs.isEmpty()) { "Scoped preferences left: ${prefs.size}" } }
                cleanup.attempt { check(Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) { "Fixture root remains" } }
            }
            cleanup.finish()
        }
    }
}


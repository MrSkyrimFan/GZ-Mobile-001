package com.greenezone.gzphotoeditor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments.Scope
import com.greenezone.gzphotoeditor.editor.RegularDetailEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularWhiteBalanceEdits
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import com.greenezone.gzphotoeditor.ui.RegularDevelopLookTags
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularWhiteBalanceRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun exactRelativeWhiteBalanceSurvivesNativeUndoNamedReopenAndRgba16Export() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val name = "Native white balance"
        val sentinel = byteArrayOf(17, 71, 35, 62)
        val warm = RegularWhiteBalanceEdits(warmth = 1f)
        val edited = RegularWhiteBalanceEdits(warmth = 1f, tint = 1f)
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("wb-rgba16-original", original)
            val neutralOutput = fixture.png("wb-neutral", sentinel)
            val editedOutput = fixture.png("wb-edited", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val before = editor.awaitRegular { it.uri == uri && it.precision == identity }
                editor.exposureValue("+0.00")
                editor.sendExport(neutralOutput) { assertArrayEquals(sentinel, fixture.read(neutralOutput)) }
                editor.waitText("Saved 4 × 3 · 16-bit PNG", substring = true)
                assertRows(fixture.read(neutralOutput), STOCK_ROW)

                setControlToMaximum("Warmth")
                val first = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionWhiteBalance == warm }
                assertEquals(before.history.undo + before.document, first.history.undo)
                setControlToMaximum("Tint")
                val both = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionWhiteBalance == edited }
                assertEquals(first.document.copy(precisionWhiteBalance = edited), both.document)
                assertEquals(first.history.undo + first.document, both.history.undo)
                assertEquals(identity, both.precision)
                assertThrows(IllegalArgumentException::class.java) { both.copy(precision = null) }
                editor.undo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == first.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == both.document }
                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(both.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == before.ownerId && it.savedRef == named.project &&
                    it.document == both.document && it.clean == both.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                editor.openProject(name)
                val opened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.sendExport(editedOutput) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(opened.document, request.edits)
                    assertEquals(identity, request.precision)
                    assertThrows(IllegalArgumentException::class.java) { request.copy(precision = null) }
                    val encoded = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                    val invalid = JSONObject(encoded.payload).put("whiteBalance", "0,0")
                    assertNull(PhotoExportRequest.decode(pending.copy(
                        recipe = encoded.copy(payload = invalid.toString()).encode()
                    )))
                    assertArrayEquals(sentinel, fixture.read(editedOutput))
                }
                editor.waitText("Saved 4 × 3 · 16-bit PNG", substring = true)
                // Independent D65 sRGB XYZ, ICC Annex E and sRGB transfer evaluation.
                // RGB is altered before transfer, with a true over-range red clipped only on export.
                assertRows(fixture.read(editedOutput), intArrayOf(
                    38259, 31042, 31363, 32768, 65535, 30299, 5839, 65535,
                    447, 40010, 59003, 0, 11051, 8891, 11427, 12345
                ))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertArrayEquals(original, fixture.read(uri))
            }
        }
    }

    @Test fun savedNeutralDevelopLookResetsOnlyChosenWhiteBalanceAndDetail() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val ime = requireNotNull(android.content.ComponentName.unflattenFromString(
            requireNotNull(InstrumentationRegistry.getArguments().getString("developLooksStockIme"))
        )) { "Expected the admitted user-0 stock IME component" }
        assertEquals(android.os.UserHandle.getUserHandleForUid(0), android.os.Process.myUserHandle())
        fun requireStockIme() {
            val selected = android.provider.Settings.Secure.getString(context.contentResolver,
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
            check(selected != null && android.content.ComponentName.unflattenFromString(selected) == ime) {
                "The admitted stock IME is no longer selected"
            }
            val manager = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            val stockManager = requireNotNull(manager)
            val service = stockManager.inputMethodList.singleOrNull { it.packageName == ime.packageName }
            check(service != null && android.content.ComponentName.unflattenFromString(service.id) == ime &&
                stockManager.enabledInputMethodList.any { it.id == service.id } &&
                service.serviceInfo.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) {
                "The selected package must expose only the admitted system IME, and it must be enabled"
            }
        }
        requireStockIme()
        val original = photoRgba16()
        val name = "Neutral detail and WB"
        val extraScopes = listOf(Scope.DETAIL, Scope.WHITE_BALANCE)
        fun tap(label: String) {
            val action = compose.onNodeWithText(label, substring = false)
            if (label == "Looks") action.performScrollTo()
            action.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun scrollTo(tag: String) {
            compose.onNodeWithTag(RegularDevelopLookTags.LIST).performScrollToNode(hasTestTag(tag))
        }
        RegularDngWorkspace(context).use { fixture ->
            val donorUri = fixture.png("neutral-look-source", original)
            val targetUri = fixture.png("neutral-look-target", original)
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(donorUri)
                val donor = editor.awaitRegular { it.uri == donorUri && it.precision != null }
                editor.exposureValue("+0.00")
                tap("Looks")
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText("Save my look", substring = false)
                        .fetchSemanticsNodes().any { SemanticsProperties.Disabled !in it.config }
                }
                tap("Save my look")
                for (scope in extraScopes) {
                    val tag = RegularDevelopLookTags.include(scope)
                    scrollTo(tag)
                    compose.onNodeWithTag(tag).assertIsNotSelected()
                        .assertIsEnabled().performTouchInput { click(center) }
                    compose.onNodeWithTag(tag).assertIsSelected()
                }
                scrollTo(RegularDevelopLookTags.NAME)
                val listTag = RegularDevelopLookTags.LIST
                val nameTag = RegularDevelopLookTags.NAME
                val saveTag = RegularDevelopLookTags.SAVE
                val scopeTags = extraScopes.map(RegularDevelopLookTags::include)
                val root = compose.onNodeWithTag(listTag).assertIsDisplayed().fetchSemanticsNode()
                    .root as androidx.compose.ui.platform.ViewRootForTest
                val view = root.view
                val (activity, window) = compose.runOnUiThread {
                    val resumed = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                        .filterIsInstance<MainActivity>().single()
                    val provider = generateSequence(view as android.view.View?) { it.parent as? android.view.View }
                        .filterIsInstance<androidx.compose.ui.window.DialogWindowProvider>().single()
                    var owner = view.context
                    while (owner !== resumed && owner is android.content.ContextWrapper) owner = owner.baseContext
                    check(owner === resumed && provider.window !== resumed.window)
                    resumed to provider.window
                }
                val decor = window.decorView
                val (token, serverFocus) = compose.runOnUiThread {
                    requireNotNull(decor.windowToken) to requireNotNull(decor.windowId)
                }
                val api = android.os.Build.VERSION.SDK_INT
                check(api == 29 || api == 35)
                if (api == 29) {
                    val displays = requireNotNull(context.getSystemService(android.hardware.display.DisplayManager::class.java))
                    check(displays.displays.map { it.displayId } == listOf(android.view.Display.DEFAULT_DISPLAY))
                }
                val automation = requireNotNull(instrumentation.uiAutomation)
                data class Keyboard(val id: Int, val bounds: android.graphics.Rect)
                data class StockWindows(val dialogId: Int, val keyboard: Keyboard?)
                @Suppress("DEPRECATION")
                fun stockWindows(): StockWindows? {
                    val windows = if (api >= 30) {
                        automation.windowsOnAllDisplays[android.view.Display.DEFAULT_DISPLAY].orEmpty()
                    } else automation.windows
                    try {
                        val active = windows.singleOrNull { it.isFocused && it.isActive } ?: return null
                        if (active.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION ||
                            (api >= 33 && active.displayId != android.view.Display.DEFAULT_DISPLAY)) return null
                        val appRoot = active.root ?: return null
                        try {
                            if (!appRoot.refresh() || appRoot.windowId != active.id ||
                                appRoot.packageName?.toString() != activity.packageName) return null
                        } finally {
                            appRoot.recycle()
                        }
                        val keyboards = windows.filter {
                            it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                        }
                        if (keyboards.isEmpty()) return StockWindows(active.id, null)
                        val keyboard = keyboards.singleOrNull() ?: return null
                        if (api >= 33 && keyboard.displayId != android.view.Display.DEFAULT_DISPLAY) return null
                        val keyboardRoot = keyboard.root ?: return null
                        try {
                            if (!keyboardRoot.refresh() || keyboardRoot.windowId != keyboard.id ||
                                !keyboardRoot.isVisibleToUser ||
                                keyboardRoot.packageName?.toString() != ime.packageName) return null
                        } finally {
                            keyboardRoot.recycle()
                        }
                        val bounds = android.graphics.Rect().also(keyboard::getBoundsInScreen)
                        return if (bounds.isEmpty) null else StockWindows(active.id, Keyboard(keyboard.id, bounds))
                    } finally {
                        windows.forEach(android.view.accessibility.AccessibilityWindowInfo::recycle)
                    }
                }

                data class NameEvidence(
                    val count: Int, val id: Int?, val placed: Boolean, val textKey: Boolean, val hasText: Boolean,
                    val matches: Boolean, val focusKey: Boolean, val focused: Boolean
                ) {
                    val uniquePlaced: Boolean get() = count == 1 && id != null && placed
                    val exactFocused: Boolean
                        get() = count == 1 && textKey && hasText && matches && focusKey && focused
                }
                data class ScopeEvidence(val count: Int, val selectedKey: Boolean, val selected: Boolean) {
                    val included: Boolean get() = count == 1 && selectedKey && selected
                }
                data class Anchor(val id: Int, val top: Float, val clip: androidx.compose.ui.geometry.Rect)
                data class AnchorSample(val count: Int, val placed: Anchor?)
                data class Movement(
                    val tag: String, val id: Int, val topBefore: Float, val topAfter: Float,
                    val scrollBefore: Float, val scrollAfter: Float
                )
                data class Layout(
                    val windowId: Int, val frame: android.graphics.Rect, val imeBottom: Int, val imeVisible: Boolean,
                    val listId: Int, val listClip: androidx.compose.ui.geometry.Rect, val scroll: Float,
                    val name: NameEvidence, val detail: ScopeEvidence, val whiteBalance: ScopeEvidence,
                    val anchors: Map<String, AnchorSample>, val saveCount: Int, val saveId: Int?,
                    val saveBox: androidx.compose.ui.geometry.Rect?, val saveClip: androidx.compose.ui.geometry.Rect?,
                    val saveEnabled: Boolean
                ) {
                    val scopesIncluded: Boolean get() = detail.included && whiteBalance.included
                }
                @Suppress("DEPRECATION")
                fun layout(): Layout? = compose.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed ||
                        activity.lifecycle.currentState != androidx.lifecycle.Lifecycle.State.RESUMED ||
                        window.decorView !== decor || view.rootView !== decor ||
                        !view.isAttachedToWindow || !view.isShown || !view.matrix.isIdentity ||
                        decor.windowToken !== token || view.windowToken !== token ||
                        !decor.hasWindowFocus() || decor.windowId != serverFocus || !serverFocus.isFocused ||
                        decor.display?.displayId != android.view.Display.DEFAULT_DISPLAY) return@runOnUiThread null
                    val config = view.resources.configuration
                    val activityConfig = activity.resources.configuration
                    check(listOf(config, activityConfig).all {
                        it.screenWidthDp == 320 && it.densityDpi == 320 && it.fontScale == 2f &&
                            it.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
                    }) { "Expected actual 320dp width, 320dpi and 200% font scale in both Activity and dialog" }
                    val id = decor.createAccessibilityNodeInfo()?.let { info ->
                        try { info.windowId } finally { info.recycle() }
                    }?.takeIf { it >= 0 } ?: return@runOnUiThread null
                    val localIme = if (api >= 30) {
                        val insets = decor.rootWindowInsets ?: return@runOnUiThread null
                        val type = android.view.WindowInsets.Type.ime()
                        insets.isVisible(type) to insets.getInsets(type).bottom
                    } else {
                        val insets = androidx.core.view.ViewCompat.getRootWindowInsets(decor)
                            ?: return@runOnUiThread null
                        val type = androidx.core.view.WindowInsetsCompat.Type.ime()
                        insets.isVisible(type) to insets.getInsets(type).bottom
                    }
                    val frame = android.graphics.Rect().also(decor::getWindowVisibleDisplayFrame)
                    if (frame.isEmpty) return@runOnUiThread null
                    val screen = IntArray(2).also(view::getLocationOnScreen)
                    val offset = Offset(screen[0].toFloat(), screen[1].toFloat())
                    val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                    fun tagged(tag: String) = nodes.filter {
                        SemanticsProperties.TestTag in it.config && it.config[SemanticsProperties.TestTag] == tag
                    }
                    val list = tagged(listTag).singleOrNull() ?: return@runOnUiThread null
                    if (SemanticsProperties.VerticalScrollAxisRange !in list.config) return@runOnUiThread null
                    val axis = list.config[SemanticsProperties.VerticalScrollAxisRange]
                    val listClip = list.boundsInRoot.translate(offset)
                    if (listClip.isEmpty) return@runOnUiThread null
                    fun inList(tag: String) = tagged(tag).filter { node ->
                        generateSequence(node.parent) { it.parent }.any { it.id == list.id }
                    }
                    val fields = inList(nameTag)
                    val field = fields.singleOrNull()
                    val semantics = field?.config
                    val textKey = semantics != null && SemanticsProperties.EditableText in semantics
                    val editable = if (semantics != null && textKey) semantics[SemanticsProperties.EditableText].text else null
                    val focusKey = semantics != null && SemanticsProperties.Focused in semantics
                    val fieldPlaced = field?.layoutInfo?.let { it.isAttached && it.isPlaced } == true
                    val nameEvidence = NameEvidence(fields.size, field?.id, fieldPlaced, textKey, !editable.isNullOrEmpty(),
                        editable == name, focusKey, semantics != null && focusKey && semantics[SemanticsProperties.Focused])
                    fun scopeEvidence(tag: String): ScopeEvidence {
                        val candidates = inList(tag)
                        val scope = candidates.singleOrNull()?.config
                        val selectedKey = scope != null && SemanticsProperties.Selected in scope
                        return ScopeEvidence(candidates.size, selectedKey,
                            scope != null && selectedKey && scope[SemanticsProperties.Selected])
                    }
                    val detailEvidence = scopeEvidence(RegularDevelopLookTags.include(Scope.DETAIL))
                    val whiteBalanceEvidence = scopeEvidence(RegularDevelopLookTags.include(Scope.WHITE_BALANCE))
                    val anchors = (listOf(nameTag, saveTag) + scopeTags).associateWith { tag ->
                        val count = tagged(tag).size
                        val node = inList(tag).singleOrNull()?.takeIf {
                            count == 1 && it.layoutInfo.isAttached && it.layoutInfo.isPlaced
                        }
                        AnchorSample(count, node?.let {
                            Anchor(it.id, it.positionInRoot.y + offset.y - listClip.top, it.boundsInRoot.translate(offset))
                        })
                    }
                    val saves = inList(saveTag)
                    val save = saves.singleOrNull()
                    val savePosition = save?.positionInRoot?.plus(offset)
                    val box = if (save != null && savePosition != null) {
                        androidx.compose.ui.geometry.Rect(savePosition, androidx.compose.ui.geometry.Size(
                            save.size.width.toFloat(), save.size.height.toFloat()))
                    } else null
                    Layout(id, frame, localIme.second, localIme.first, list.id, listClip, axis.value(), nameEvidence,
                        detailEvidence, whiteBalanceEvidence, anchors, saves.size, save?.id, box,
                        save?.boundsInRoot?.translate(offset), save?.config?.let {
                            SemanticsProperties.Disabled !in it && androidx.compose.ui.semantics.SemanticsActions.OnClick in it
                        } == true)
                }

                data class Observation(val area: Layout, val stock: StockWindows, val usable: androidx.compose.ui.geometry.Rect)
                var lastProbe = "before the first window observation"
                fun observe(): Observation? {
                    lastProbe = "no attributed active dialog or stock-IME window before layout"
                    val before = stockWindows() ?: return null
                    lastProbe = "no placed list in the original focused dialog"
                    val area = layout() ?: return null
                    lastProbe = "no attributed active dialog or stock-IME window after layout"
                    val after = stockWindows() ?: return null
                    lastProbe = "system or Compose window identity changed around layout"
                    if (before != after || area.windowId != before.dialogId) return null
                    lastProbe = "native IME visibility or bottom inset disagrees with the stock IME window"
                    if (area.imeVisible != (before.keyboard != null) ||
                        (if (area.imeVisible) area.imeBottom <= 0 else area.imeBottom != 0)) return null
                    lastProbe = "the list has no unobscured viewport"
                    val bottom = minOf(area.frame.bottom, before.keyboard?.bounds?.top ?: area.frame.bottom)
                    if (bottom <= area.frame.top) return null
                    val usable = area.listClip.intersect(androidx.compose.ui.geometry.Rect(area.frame.left.toFloat(),
                        area.frame.top.toFloat(), area.frame.right.toFloat(), bottom.toFloat()))
                    if (usable.isEmpty) return null
                    lastProbe = "coherent"
                    return Observation(area, before, usable)
                }
                fun awaitObservation(
                    message: String,
                    deadline: Long = android.os.SystemClock.uptimeMillis() + 5_000,
                    accepts: (Observation) -> Boolean
                ): Observation {
                    val remaining = deadline - android.os.SystemClock.uptimeMillis()
                    check(remaining > 0) { "$message: observation deadline expired" }
                    var accepted: Observation? = null
                    var last: Observation? = null
                    try {
                        compose.waitUntil(message, remaining) {
                            if (android.os.SystemClock.uptimeMillis() >= deadline) return@waitUntil false
                            val sample = observe() ?: return@waitUntil false
                            last = sample
                            accepted = sample.takeIf { accepts(it) && android.os.SystemClock.uptimeMillis() < deadline }
                            accepted != null
                        }
                    } catch (failure: Throwable) {
                        failure.addSuppressed(IllegalStateException("$message. Last probe: $lastProbe. Last coherent dialog observation: $last"))
                        throw failure
                    }
                    return requireNotNull(accepted)
                }
                fun sameReducedViewport(sample: Observation, expected: Observation): Boolean =
                    sample.stock == expected.stock && sample.area.frame == expected.area.frame &&
                        sample.area.imeBottom == expected.area.imeBottom && sample.area.listId == expected.area.listId &&
                        sample.usable == expected.usable

                fun requireSameReducedViewport(sample: Observation, expected: Observation, stage: String) {
                    check(sameReducedViewport(sample, expected)) {
                        "$stage: keyboard, focused dialog or reduced list viewport changed. Current=$sample"
                    }
                }

                fun witnessedMovement(preMove: Observation, current: Observation): Movement? {
                    if (!sameReducedViewport(current, preMove) || !(current.area.scroll > preMove.area.scroll)) return null
                    for ((tag, initial) in preMove.area.anchors) {
                        val from = initial.placed ?: continue
                        val to = current.area.anchors[tag]?.placed ?: continue
                        if (to.id == from.id && from.top - to.top > 1f &&
                            from.clip.overlaps(preMove.usable) && to.clip.overlaps(current.usable)) {
                            return Movement(tag, from.id, from.top, to.top, preMove.area.scroll, current.area.scroll)
                        }
                    }
                    return null
                }

                fun forwardPosition(before: Observation, moved: Movement, current: Observation): Boolean {
                    if (!sameReducedViewport(current, before) ||
                        !(current.area.scroll > moved.scrollBefore && current.area.scroll >= moved.scrollAfter)) return false
                    val sample = current.area.anchors[moved.tag] ?: return false
                    // A globally absent tag may have virtualized. A present unplaced, duplicate or replaced tag cannot carry.
                    if (sample.count == 0) return true
                    val anchor = sample.placed ?: return false
                    return sample.count == 1 && anchor.id == moved.id && moved.topBefore - anchor.top > 1f &&
                        anchor.top <= moved.topAfter
                }

                fun canSave(sample: Observation, before: Observation, moved: Movement): Boolean {
                    val save = sample.area.saveBox ?: return false
                    val visibleSave = sample.area.saveCount == 1 && sample.area.saveEnabled && !save.isEmpty &&
                        sample.area.saveClip == save && save.intersect(sample.usable) == save
                    // The same non-RAW form has one static lazy item for both chips, just before Save.
                    // With Save visible after forward motion, only complete virtualization of that item
                    // can use the prior positive scope witness. A partial, false or duplicate row refuses.
                    val scopesProved = before.area.scopesIncluded && (sample.area.scopesIncluded ||
                        (sample.area.detail.count == 0 && sample.area.whiteBalance.count == 0))
                    return visibleSave && sample.area.name.exactFocused && sample.area.name.id == before.area.name.id && scopesProved &&
                        sameReducedViewport(sample, before) && forwardPosition(before, moved, sample)
                }
                fun sendTouch(action: Int, point: Offset, start: Long, deadline: Long = Long.MAX_VALUE): Boolean {
                    val pointer = android.view.MotionEvent.PointerProperties().apply {
                        id = 0
                        toolType = android.view.MotionEvent.TOOL_TYPE_FINGER
                    }
                    val coord = android.view.MotionEvent.PointerCoords().apply {
                        x = point.x
                        y = point.y
                        pressure = 1f
                        size = 1f
                    }
                    val event = android.view.MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(),
                        action, 1, arrayOf(pointer), arrayOf(coord), 0, 0, 1f, 1f, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                    return try {
                        check(android.os.SystemClock.uptimeMillis() < deadline) { "Dialog touch deadline expired" }
                        automation.injectInputEvent(event, true)
                    } finally {
                        event.recycle()
                    }
                }
                fun touch(
                    start: Offset, end: Offset, deadline: Long, stage: String,
                    beforeDown: () -> Unit = {}, during: (Long) -> Unit
                ) {
                    beforeDown()
                    val whenDown = android.os.SystemClock.uptimeMillis()
                    check(sendTouch(android.view.MotionEvent.ACTION_DOWN, start, whenDown, deadline)) { "Dialog DOWN rejected" }
                    try {
                        during(whenDown)
                        check(sendTouch(android.view.MotionEvent.ACTION_UP, end, whenDown, deadline)) { "Dialog UP rejected" }
                    } catch (failure: Throwable) {
                        try {
                            check(sendTouch(android.view.MotionEvent.ACTION_CANCEL, end, whenDown)) {
                                "Dialog CANCEL rejected"
                            }
                        } catch (cleanup: Throwable) {
                            if (cleanup !== failure) failure.addSuppressed(cleanup)
                        }
                        throw failure
                    }
                    check(android.os.SystemClock.uptimeMillis() < deadline) {
                        if (stage == "Save") "Accepted Save UP returned at or after the tap deadline. Save may have been delivered."
                        else "Accepted swipe UP returned at or after the movement deadline."
                    }
                }

                val service = requireNotNull(automation.serviceInfo)
                val originalFlags = service.flags
                var failure: Throwable? = null
                try {
                    service.flags = originalFlags or
                        android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    automation.serviceInfo = service
                    val hidden = awaitObservation("same focused Develop looks dialog and placed name with keyboard hidden") {
                        it.stock.keyboard == null && it.area.scopesIncluded && it.area.name.uniquePlaced
                    }
                    val field = compose.onNodeWithTag(nameTag).assertIsDisplayed().assertIsEnabled()
                    field.performTouchInput { click(center) }
                    val inputDeadline = android.os.SystemClock.uptimeMillis() + 5_000
                    val shown = awaitObservation("same dialog with a stock keyboard and reduced list viewport", inputDeadline) {
                        it.stock.keyboard != null && it.area.name.count == 1 && it.area.name.focusKey && it.area.name.focused &&
                            it.usable.height < hidden.usable.height && it.stock.dialogId == hidden.stock.dialogId &&
                            it.area.listId == hidden.area.listId && it.area.name.id == hidden.area.name.id
                    }
                    check(android.os.SystemClock.uptimeMillis() < inputDeadline) { "Name entry deadline expired" }
                    field.performTextInput(name)
                    requireStockIme()
                    val before = awaitObservation("entered name, focus and both selected scopes on the reduced viewport", inputDeadline) {
                        requireSameReducedViewport(it, shown, "post-input")
                        it.area.name.id == shown.area.name.id && it.area.name.exactFocused && it.area.scopesIncluded
                    }
                    val inset = android.view.ViewConfiguration.get(view.context).scaledTouchSlop.toFloat() + 2f
                    check(before.usable.height > 3f * inset && before.usable.width > 2f * inset) {
                        "The real IME-reduced list has no safe physical swipe span: $before"
                    }
                    val start = Offset(before.usable.center.x, before.usable.bottom - inset)
                    val end = Offset(start.x, before.usable.top + inset)
                    val movementDeadline = android.os.SystemClock.uptimeMillis() + 5_000
                    fun swipeEdge(edge: String, beforeMove: Boolean): Observation {
                        check(android.os.SystemClock.uptimeMillis() < movementDeadline) { "$edge deadline expired" }
                        requireStockIme()
                        val current = requireNotNull(observe()) { "$edge: no coherent dialog, keyboard and list" }
                        requireSameReducedViewport(current, before, edge)
                        check(current.area.name.id == before.area.name.id && current.area.name.exactFocused &&
                            (!beforeMove || current.area.scopesIncluded)) {
                            "$edge: name focus or admitted scopes changed. Current=$current"
                        }
                        check(android.os.SystemClock.uptimeMillis() < movementDeadline) { "$edge proof expired" }
                        return current
                    }

                    lateinit var movement: Movement
                    touch(start, end, deadline = movementDeadline, stage = "Swipe",
                        beforeDown = { swipeEdge("swipe DOWN", beforeMove = true) }) { down ->
                        val preMove = swipeEdge("swipe MOVE", beforeMove = true)
                        check(sendTouch(android.view.MotionEvent.ACTION_MOVE, end, down, movementDeadline)) {
                            "Dialog MOVE rejected"
                        }
                        val displaced = awaitObservation("real visible list-item displacement from pre-MOVE before swipe UP", movementDeadline) {
                            requireSameReducedViewport(it, preMove, "after swipe MOVE")
                            it.area.name.id == before.area.name.id && it.area.name.exactFocused &&
                                witnessedMovement(preMove, it) != null
                        }
                        movement = requireNotNull(witnessedMovement(preMove, displaced))
                        val atUp = swipeEdge("swipe UP", beforeMove = false)
                        check(forwardPosition(before, movement, atUp)) {
                            "Witnessed swipe progress changed before UP. Witness=$movement current=$atUp"
                        }
                    }

                    requireStockIme()
                    val saveDeadline = android.os.SystemClock.uptimeMillis() + 5_000
                    val ready = awaitObservation("enabled unobscured Save with exact name, scope and keyboard", saveDeadline) { sample ->
                        requireSameReducedViewport(sample, before, "ready Save")
                        canSave(sample, before, movement)
                    }
                    val save = requireNotNull(ready.area.saveBox)
                    val saveId = requireNotNull(ready.area.saveId)
                    val point = save.center
                    fun requireReadySave() {
                        check(android.os.SystemClock.uptimeMillis() < saveDeadline) { "Save tap deadline expired" }
                        requireStockIme()
                        val current = requireNotNull(observe()) { "The focused Save dialog or stock keyboard changed" }
                        requireSameReducedViewport(current, ready, "Save edge")
                        check(current.stock.keyboard != null && canSave(current, before, movement) &&
                            current.area.saveId == saveId && current.area.saveBox == save &&
                            save.contains(point) && current.usable.contains(point)) {
                            "The exact enabled and unobscured Save target changed. Current=$current"
                        }
                        check(android.os.SystemClock.uptimeMillis() < saveDeadline) { "Save proof expired before dispatch" }
                    }
                    touch(point, point, deadline = saveDeadline, stage = "Save", beforeDown = ::requireReadySave) {
                        requireReadySave()
                    }
                } catch (t: Throwable) {
                    failure = t
                    throw t
                } finally {
                    try {
                        service.flags = originalFlags
                        automation.serviceInfo = service
                    } catch (cleanup: Throwable) {
                        val primary = failure
                        if (primary == null) throw cleanup
                        if (cleanup !== primary) primary.addSuppressed(cleanup)
                    }
                }
                editor.waitText("Develop look saved.")
                DataInputStream(File(fixture.storage.filesDir, "regular-develop-looks.v1").inputStream()).use { input ->
                    assertEquals(0x475a444c, input.readInt())
                    assertEquals(4, input.readUnsignedShort())
                    assertEquals(1, input.readUnsignedShort())
                    assertEquals(name, input.readUTF())
                    repeat(3) { input.readUnsignedByte() }
                    assertEquals(3, input.readUnsignedByte())
                }
                tap("Close")
                assertEquals(donor.document, editor.awaitRegular { it.ownerId == donor.ownerId }.document)
            }
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(targetUri)
                val target = editor.awaitRegular { it.uri == targetUri && it.precision != null }
                assertEquals(RegularWhiteBalanceEdits(), target.document.precisionWhiteBalance)
                assertEquals(RegularDetailEdits(), target.document.precisionDetail)
                editor.setExposure(-1f, "-1.00")
                setControlToMaximum("Warmth")
                setControlToMaximum("Sharpen")
                val edited = editor.awaitRegular { it.ownerId == target.ownerId &&
                    it.document.precisionWhiteBalance == RegularWhiteBalanceEdits(warmth = 1f) &&
                    it.document.precisionDetail == RegularDetailEdits(sharpen = 1f) }
                tap("Looks")
                val lookTag = RegularDevelopLookTags.look(name)
                compose.waitUntil(15_000) {
                    compose.onNodeWithTag(lookTag).isDisplayed()
                }
                compose.onNodeWithTag(lookTag).assertIsEnabled().performTouchInput { click(center) }
                for (scope in listOf(Scope.LIGHT, Scope.COLOR, Scope.CURVES)) {
                    val tag = RegularDevelopLookTags.scope(scope)
                    scrollTo(tag)
                    compose.onNodeWithTag(tag).assertIsSelected()
                        .assertIsEnabled().performTouchInput { click(center) }
                    compose.onNodeWithTag(tag).assertIsNotSelected()
                }
                for (scope in extraScopes) {
                    val tag = RegularDevelopLookTags.scope(scope)
                    scrollTo(tag)
                    compose.onNodeWithTag(tag).assertIsSelected()
                }
                compose.onNodeWithTag(RegularDevelopLookTags.APPLY)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val expected = edited.document.copy(precisionWhiteBalance = target.document.precisionWhiteBalance,
                    precisionDetail = target.document.precisionDetail)
                val applied = editor.awaitRegular { it.ownerId == target.ownerId && it.document == expected }
                assertEquals(edited.history.undo + edited.document, applied.history.undo)
                assertEquals(target.precision, applied.precision)
                assertEquals(-1f, applied.document.grade.exposure, 0f)
                editor.undo()
                editor.awaitRegular { it.ownerId == target.ownerId && it.document == edited.document }
                assertArrayEquals(original, fixture.read(donorUri))
                assertArrayEquals(original, fixture.read(targetUri))
            }
        }
    }

    @Test fun manualRawWhiteBalanceResetsEachAxisAndKeepsCapturedCalibration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = RegularDngTestBytes.individualCalibration()
        val identity = RegularDngTestBytes.individualCalibrationIdentity
        val neutral = RegularWhiteBalanceEdits()
        val warmthOnly = RegularWhiteBalanceEdits(warmth = 1f)
        val bothAxes = warmthOnly.copy(tint = 1f)
        val name = "Reset calibrated WB"
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.sensor("wb-reset-calibrated", original)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.png("wb-reset-output", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openDng(source)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular {
                    it.uri == source && it.precision == identity && it.document.precisionWhiteBalance == neutral
                }
                editor.setExposure(-1f, "-1.00")
                val exposed = editor.awaitRegular {
                    it.ownerId == opened.ownerId &&
                        it.document == opened.document.copy(grade = opened.document.grade.copy(exposure = -1f))
                }

                fun awaitWhiteBalanceEdit(
                    prior: NativeRegularState, expected: RegularWhiteBalanceEdits
                ): NativeRegularState {
                    val next = editor.awaitRegular {
                        it.ownerId == prior.ownerId &&
                            it.document == prior.document.copy(precisionWhiteBalance = expected) &&
                            it.history.undo == prior.history.undo + prior.document
                    }
                    assertEquals(source, next.uri)
                    assertEquals(identity, next.precision)
                    assertEquals(opened.sourceId, next.sourceId)
                    assertEquals(opened.sourceRevision, next.sourceRevision)
                    assertEquals(opened.precisionFormat, next.precisionFormat)
                    assertEquals(prior.contentRevision + 1, next.contentRevision)
                    assertEquals(0, next.history.redo.size)
                    return next
                }

                fun resetSelectedAxis(label: String) {
                    val slider = compose.onNodeWithContentDescription("Adjust $label", substring = false)
                    slider.assertIsDisplayed().assertIsEnabled()
                    compose.onNodeWithText("Reset", substring = false).assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click(center) }
                    assertEquals(0f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                }

                setControlToMaximum("Warmth")
                val warm = awaitWhiteBalanceEdit(exposed, warmthOnly)
                setControlToMaximum("Tint")
                val edited = awaitWhiteBalanceEdit(warm, bothAxes)
                resetSelectedAxis("Tint")
                val tintReset = awaitWhiteBalanceEdit(edited, warmthOnly)

                compose.onNodeWithText("Warmth", substring = false).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                resetSelectedAxis("Warmth")
                val neutralAgain = awaitWhiteBalanceEdit(tintReset, neutral)
                assertEquals(exposed.document, neutralAgain.document)

                editor.undo()
                editor.awaitRegular { it.ownerId == neutralAgain.ownerId && it.document == tintReset.document &&
                    it.history.redo == listOf(neutralAgain.document) }
                editor.redo()
                editor.awaitRegular { it.ownerId == neutralAgain.ownerId && it.document == exposed.document &&
                    it.history == neutralAgain.history }

                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(name, named.project.name)
                assertEquals(source, named.content.image)
                assertEquals(exposed.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project &&
                    it.document == exposed.document && it.clean == exposed.document }
            }

            fixture.withEditor(compose) { editor ->
                fun assertMountedExposure() {
                    editor.awaitRecreatedPrecisionPhoto()
                    val exposure = hasText("Exposure", substring = false) and hasClickAction() and isEnabled() and
                        hasAnyAncestor(hasTestTag("regular-develop-tools"))
                    compose.waitUntil(15_000) { compose.onAllNodes(exposure).fetchSemanticsNodes().size == 1 }
                    val chip = compose.onNode(exposure)
                    chip.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    chip.assertIsSelected()
                    editor.exposureValue("-1.00")
                }

                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == source && it.precision == identity && it.document == saved.document }
                assertMountedExposure()
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == source && it.precision == identity && it.document == saved.document }
                assertEquals(saved.precisionFormat, reopened.precisionFormat)
                assertMountedExposure()
                editor.sendExport(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved ${identity.width} × ${identity.height} · 16-bit PNG", substring = true)
                // Independent AB × CC × CM, Bradford adaptation and sRGB at the retained -1 EV.
                RegularDngTestBytes.assertNativePngAtMinusOneEv(fixture.read(output), intArrayOf(20_486, 30_328, 45_707),
                    0, null, identity.width, identity.height)
                assertNull(PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO))
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    private fun setControlToMaximum(label: String) {
        compose.onNodeWithText(label, substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        val slider = compose.onNodeWithContentDescription("Adjust " + label, substring = false)
            .assertIsDisplayed().assertIsEnabled()
        slider.performTouchInput { swipe(center, Offset(width - 1f, center.y), durationMillis = 360) }
        assertEquals("Physical " + label + " drag", 1f,
            slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
    }

    private fun photoRgba16(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        output.writeLong(PNG_MAGIC)
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply {
            writeInt(WIDTH)
            writeInt(HEIGHT)
            write(byteArrayOf(16, 6, 0, 0, 0))
        }
        chunk(output, "IHDR", header.toByteArray())
        chunk(output, "sRGB", byteArrayOf(0))
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use { data ->
            repeat(HEIGHT) {
                data.writeByte(0)
                STOCK_ROW.forEach(data::writeShort)
            }
        }
        chunk(output, "IDAT", compressed.toByteArray())
        chunk(output, "IEND", byteArrayOf())
        return bytes.toByteArray()
    }

    private fun chunk(output: DataOutputStream, kind: String, data: ByteArray) {
        val tag = kind.toByteArray(Charsets.US_ASCII)
        output.writeInt(data.size)
        output.write(tag)
        output.write(data)
        output.writeInt(CRC32().apply { update(tag); update(data) }.value.toInt())
    }

    private fun assertRows(bytes: ByteArray, expected: IntArray) {
        val imageData = ByteArrayOutputStream()
        var srgb = false
        var imageHeader = false
        DataInputStream(bytes.inputStream()).use { input ->
            assertEquals(PNG_MAGIC, input.readLong())
            while (true) {
                val count = input.readInt()
                check(count in 0..bytes.size)
                val tag = ByteArray(4).also { input.readFully(it) }
                val body = ByteArray(count).also { input.readFully(it) }
                assertEquals(CRC32().apply { update(tag); update(body) }.value.toInt(), input.readInt())
                when (tag.toString(Charsets.US_ASCII)) {
                    "IHDR" -> {
                        imageHeader = true
                        DataInputStream(body.inputStream()).use { header ->
                            assertEquals(WIDTH, header.readInt())
                            assertEquals(HEIGHT, header.readInt())
                            assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), header.readBytes())
                        }
                    }
                    "sRGB" -> {
                        srgb = true
                        assertArrayEquals(byteArrayOf(0), body)
                    }
                    "IDAT" -> imageData.write(body)
                    "IEND" -> {
                        assertEquals(0, count)
                        break
                    }
                }
            }
            assertEquals(-1, input.read())
        }
        assertEquals(true, imageHeader)
        assertEquals(true, srgb)
        DataInputStream(InflaterInputStream(imageData.toByteArray().inputStream())).use { samples ->
            repeat(HEIGHT) {
                assertEquals(0, samples.readUnsignedByte())
                assertArrayEquals(expected, IntArray(WIDTH * 4) { samples.readUnsignedShort() })
            }
            assertEquals(-1, samples.read())
        }
    }

    private companion object {
        const val WIDTH = 4
        const val HEIGHT = 3
        val PNG_MAGIC = 0x89504E470D0A1A0AuL.toLong()
        val STOCK_ROW = intArrayOf(
            32769, 32769, 32769, 32768, 65535, 32769, 8102, 65535,
            447, 40010, 59003, 0, 9000, 9510, 12011, 12345
        )
    }
}

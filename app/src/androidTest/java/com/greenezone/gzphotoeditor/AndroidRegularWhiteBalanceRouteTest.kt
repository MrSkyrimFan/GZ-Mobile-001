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
                    val listId: Int, val listBox: androidx.compose.ui.geometry.Rect,
                    val listClip: androidx.compose.ui.geometry.Rect, val scroll: Float, val scrollMax: Float,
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
                    if (!list.layoutInfo.isAttached || !list.layoutInfo.isPlaced ||
                        SemanticsProperties.VerticalScrollAxisRange !in list.config) return@runOnUiThread null
                    val axis = list.config[SemanticsProperties.VerticalScrollAxisRange]
                    val scroll = axis.value()
                    val scrollMax = axis.maxValue()
                    if (axis.reverseScrolling || !scroll.isFinite() || !scrollMax.isFinite() ||
                        scroll < 0f || scroll > scrollMax) return@runOnUiThread null
                    val listBox = androidx.compose.ui.geometry.Rect(
                        list.positionInRoot + offset,
                        androidx.compose.ui.geometry.Size(list.size.width.toFloat(), list.size.height.toFloat())
                    )
                    val listClip = list.boundsInRoot.translate(offset)
                    if (listBox.isEmpty || listClip.isEmpty) return@runOnUiThread null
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
                        val count = tagged(tag).size
                        val scope = inList(tag).singleOrNull()?.takeIf { count == 1 }?.config
                        val selectedKey = scope != null && SemanticsProperties.Selected in scope
                        return ScopeEvidence(count, selectedKey,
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
                    val saveCount = tagged(saveTag).size
                    val save = inList(saveTag).singleOrNull()?.takeIf {
                        saveCount == 1 && it.layoutInfo.isAttached && it.layoutInfo.isPlaced
                    }
                    val savePosition = save?.positionInRoot?.plus(offset)
                    val box = if (save != null && savePosition != null) {
                        androidx.compose.ui.geometry.Rect(savePosition, androidx.compose.ui.geometry.Size(
                            save.size.width.toFloat(), save.size.height.toFloat()))
                    } else null
                    Layout(id, frame, localIme.second, localIme.first, list.id, listBox, listClip, scroll, scrollMax,
                        nameEvidence, detailEvidence, whiteBalanceEvidence, anchors, saveCount, save?.id, box,
                        save?.boundsInRoot?.translate(offset), save?.config?.let {
                            SemanticsProperties.Disabled !in it && androidx.compose.ui.semantics.SemanticsActions.OnClick in it
                        } == true)
                }

                data class Observation(
                    val area: Layout, val stock: StockWindows, val nativeUsable: androidx.compose.ui.geometry.Rect,
                    val usable: androidx.compose.ui.geometry.Rect
                )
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
                    val nativeUsable = androidx.compose.ui.geometry.Rect(area.frame.left.toFloat(),
                        area.frame.top.toFloat(), area.frame.right.toFloat(), bottom.toFloat())
                    val usable = area.listClip.intersect(nativeUsable)
                    if (usable.isEmpty) return null
                    lastProbe = "coherent"
                    return Observation(area, before, nativeUsable, usable)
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
                        sample.area.listBox == expected.area.listBox && sample.area.listClip == expected.area.listClip &&
                        sample.nativeUsable == expected.nativeUsable && sample.usable == expected.usable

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

                fun geometry(sample: Observation): String =
                    "native=${sample.nativeUsable}, list=${sample.area.listBox}, clippedList=${sample.area.listClip}, " +
                        "usable=${sample.usable}, scroll=${sample.area.scroll}/${sample.area.scrollMax}, " +
                        "saveCount=${sample.area.saveCount}, save=${sample.area.saveBox}, clippedSave=${sample.area.saveClip}"

                fun listAboveKeyboard(sample: Observation): Boolean =
                    sample.stock.keyboard != null && sample.area.listBox.bottom <= sample.nativeUsable.bottom &&
                        sample.area.listClip.bottom <= sample.nativeUsable.bottom

                fun saveFits(sample: Observation): Boolean {
                    val save = sample.area.saveBox ?: return false
                    return sample.area.saveCount == 1 && !save.isEmpty &&
                        sample.area.saveClip == save && save.intersect(sample.usable) == save
                }

                fun requireForwardRoom(sample: Observation, stage: String) {
                    check(sample.area.scroll < sample.area.scrollMax) {
                        val reason = if (saveFits(sample)) "no forward scroll remains for the physical swipe"
                            else "scroll exhausted with Save clipped or unplaced"
                        "$stage: $reason. ${geometry(sample)}"
                    }
                    val save = sample.area.saveBox
                    if (save != null) {
                        check(save.top >= sample.usable.top && save.left >= sample.usable.left &&
                            save.right <= sample.usable.right && save.height <= sample.usable.height) {
                            "$stage: further forward scroll cannot fit the Save rectangle. ${geometry(sample)}"
                        }
                    }
                }

                fun scopesRemain(before: Observation, sample: Observation): Boolean {
                    // Both chips share one static lazy item in the same non-RAW form. Only complete
                    // virtualization can carry the positive witness, never partial or false selection.
                    return before.area.scopesIncluded && (sample.area.scopesIncluded ||
                        (sample.area.detail.count == 0 && sample.area.whiteBalance.count == 0))
                }

                fun exactNameOnViewport(sample: Observation, before: Observation): Boolean =
                    listAboveKeyboard(sample) && sameReducedViewport(sample, before) &&
                        sample.area.name.uniquePlaced && sample.area.name.exactFocused &&
                        sample.area.name.id == before.area.name.id

                fun canSave(sample: Observation, before: Observation, moved: Movement?): Boolean =
                    exactNameOnViewport(sample, before) && saveFits(sample) && sample.area.saveEnabled &&
                        (if (moved == null) sample.area.scopesIncluded
                        else scopesRemain(before, sample) && forwardPosition(before, moved, sample))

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
                data class PressedTouch(
                    val start: Offset, val end: Offset, val whenDown: Long, val deadline: Long, val save: Observation?
                )

                fun finishTouch(pressed: PressedTouch, beforeUp: () -> Unit) {
                    try {
                        beforeUp()
                        check(sendTouch(android.view.MotionEvent.ACTION_UP, pressed.end, pressed.whenDown, pressed.deadline)) {
                            "Dialog UP rejected"
                        }
                    } catch (failure: Throwable) {
                        try {
                            check(sendTouch(android.view.MotionEvent.ACTION_CANCEL, pressed.end, pressed.whenDown)) {
                                "Dialog CANCEL rejected"
                            }
                        } catch (cleanup: Throwable) {
                            if (cleanup !== failure) failure.addSuppressed(cleanup)
                        }
                        throw failure
                    }
                    check(android.os.SystemClock.uptimeMillis() < pressed.deadline) {
                        if (pressed.save != null) "Accepted Save UP returned at or after the tap deadline. Save may have been delivered."
                        else "Accepted swipe UP returned at or after the movement deadline."
                    }
                }

                val service = requireNotNull(automation.serviceInfo)
                val originalFlags = service.flags
                var failure: Throwable? = null
                var gesturePhase: String? = null
                var swipeCount = 0
                var lastProofElapsedMs: Long? = null
                var lastProofSaveFit: Boolean? = null
                val acceptedSwipeCount = try {
                    service.flags = originalFlags or
                        android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    automation.serviceInfo = service
                    val hidden = awaitObservation("same focused Develop looks dialog and placed name with keyboard hidden") {
                        it.stock.keyboard == null && it.area.scopesIncluded && it.area.name.uniquePlaced
                    }
                    val field = compose.onNodeWithTag(nameTag).assertIsDisplayed().assertIsEnabled()
                    field.performTouchInput { click(center) }
                    val inputDeadline = android.os.SystemClock.uptimeMillis() + 5_000
                    var firstOccludedViewport: String? = null
                    val shown = try {
                        awaitObservation("same dialog with a stock keyboard and reduced list viewport", inputDeadline) {
                            val focused = it.stock.keyboard != null && it.area.name.uniquePlaced &&
                                it.area.name.focusKey && it.area.name.focused &&
                                it.usable.height < hidden.usable.height && it.stock.dialogId == hidden.stock.dialogId &&
                                it.area.listId == hidden.area.listId && it.area.name.id == hidden.area.name.id
                            if (focused && !listAboveKeyboard(it)) {
                                lastProbe = "measured Compose list extends behind the stock keyboard"
                                if (firstOccludedViewport == null) firstOccludedViewport = geometry(it)
                            }
                            focused && listAboveKeyboard(it)
                        }
                    } catch (failure: Throwable) {
                        firstOccludedViewport?.let {
                            failure.addSuppressed(IllegalStateException("First IME-occluded Compose list: $it"))
                        }
                        throw failure
                    }
                    check(android.os.SystemClock.uptimeMillis() < inputDeadline) { "Name entry deadline expired" }
                    field.performTextInput(name)
                    requireStockIme()
                    val before = awaitObservation("entered name, focus and both selected scopes on the reduced viewport", inputDeadline) {
                        requireSameReducedViewport(it, shown, "post-input")
                        listAboveKeyboard(it) && it.area.name.id == shown.area.name.id &&
                            it.area.name.uniquePlaced && it.area.name.exactFocused && it.area.scopesIncluded
                    }
                    val routeStarted = android.os.SystemClock.uptimeMillis()
                    val routeDeadline = routeStarted + 5_000
                    var afterSwipeSaveDeadline: Long? = null
                    var movement: Movement? = null
                    val inset = android.view.ViewConfiguration.get(view.context).scaledTouchSlop.toFloat() + 2f

                    fun recordProof(sample: Observation): Boolean {
                        val fits = saveFits(sample)
                        lastProofElapsedMs = android.os.SystemClock.uptimeMillis() - routeStarted
                        lastProofSaveFit = fits
                        return fits
                    }

                    fun requireRoute(sample: Observation, stage: String, retained: Movement?) {
                        requireSameReducedViewport(sample, before, stage)
                        check(exactNameOnViewport(sample, before) &&
                            (if (retained == null) sample.area.scopesIncluded else scopesRemain(before, sample))) {
                            "$stage: name focus, admitted scopes or measured viewport changed. Current=$sample"
                        }
                        check(retained == null || forwardPosition(before, retained, sample)) {
                            "$stage: witnessed swipe progress changed. Witness=$retained current=$sample"
                        }
                    }

                    fun awaitLatestDown(observationDeadline: Long): PressedTouch? {
                        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                            "Native DOWN must be polled and dispatched on the instrumentation thread"
                        }
                        val enteringSettlement = afterSwipeSaveDeadline == null
                        val remaining = observationDeadline - android.os.SystemClock.uptimeMillis()
                        check(remaining > 0) { "Pre-DOWN observation deadline expired" }
                        var pressed: PressedTouch? = null
                        compose.waitUntil("coherent Save or swipe DOWN", remaining) {
                            if (pressed != null) return@waitUntil true
                            check(android.os.SystemClock.uptimeMillis() < observationDeadline) {
                                "Pre-DOWN observation deadline expired"
                            }
                            requireStockIme()
                            check(android.os.SystemClock.uptimeMillis() < observationDeadline) {
                                "Pre-DOWN stock IME proof expired"
                            }
                            val current = observe() ?: return@waitUntil false
                            val fits = recordProof(current)
                            check(android.os.SystemClock.uptimeMillis() < observationDeadline) { "Pre-DOWN proof expired" }
                            requireRoute(current, "before DOWN", movement)
                            val from: Offset
                            val to: Offset
                            val deadline: Long
                            val save: Observation?
                            // Select and dispatch from this same observation, without another wait or UI read.
                            if (fits) {
                                gesturePhase = "Save DOWN"
                                if (movement != null && afterSwipeSaveDeadline == null) {
                                    afterSwipeSaveDeadline = android.os.SystemClock.uptimeMillis() + 5_000
                                }
                                if (!canSave(current, before, movement)) {
                                    // Move a disabled post-swipe Save onto the existing settlement cutoff.
                                    // There is no touch to finish until a later observation enables Save.
                                    return@waitUntil enteringSettlement && afterSwipeSaveDeadline != null
                                }
                                from = requireNotNull(current.area.saveBox).center
                                to = from
                                deadline = afterSwipeSaveDeadline ?: routeDeadline
                                save = current
                            } else {
                                gesturePhase = "swipe DOWN"
                                requireForwardRoom(current, "before swipe DOWN")
                                check(current.usable.height > 3f * inset && current.usable.width > 2f * inset) {
                                    "The real IME-reduced list has no safe physical swipe span: $current"
                                }
                                from = Offset(current.usable.center.x, current.usable.bottom - inset)
                                to = Offset(from.x, current.usable.top + inset)
                                deadline = routeDeadline
                                save = null
                            }
                            val whenDown = android.os.SystemClock.uptimeMillis()
                            check(sendTouch(android.view.MotionEvent.ACTION_DOWN, from, whenDown, minOf(deadline, observationDeadline))) {
                                "Dialog DOWN rejected"
                            }
                            pressed = PressedTouch(from, to, whenDown, deadline, save)
                            true
                        }
                        return pressed
                    }

                    fun swipeEdge(edge: String, pending: Movement? = null): Observation {
                        gesturePhase = edge
                        check(android.os.SystemClock.uptimeMillis() < routeDeadline) { "$edge deadline expired" }
                        requireStockIme()
                        val current = requireNotNull(observe()) { "$edge: no coherent dialog, keyboard and list" }
                        recordProof(current)
                        requireRoute(current, edge, pending ?: movement)
                        check(android.os.SystemClock.uptimeMillis() < routeDeadline) { "$edge proof expired" }
                        return current
                    }

                    while (true) {
                        gesturePhase = if (afterSwipeSaveDeadline == null) "pre-DOWN route" else "pre-DOWN settlement"
                        val pressed = awaitLatestDown(afterSwipeSaveDeadline ?: routeDeadline) ?: continue
                        val save = pressed.save
                        if (save != null) {
                            finishTouch(pressed) {
                                gesturePhase = "Save UP"
                                check(android.os.SystemClock.uptimeMillis() < pressed.deadline) { "Save tap deadline expired" }
                                requireStockIme()
                                val current = requireNotNull(observe()) { "The focused Save dialog or stock keyboard changed" }
                                recordProof(current)
                                requireSameReducedViewport(current, save, "Save UP")
                                check(current.stock.keyboard != null && canSave(current, before, movement) &&
                                    current.area.saveId == save.area.saveId && current.area.saveBox == save.area.saveBox &&
                                    current.usable.contains(pressed.start)) {
                                    "The exact enabled and unobscured Save target changed before UP. Current=$current"
                                }
                            }
                            break
                        }

                        lateinit var moved: Movement
                        finishTouch(pressed) {
                            val preMove = swipeEdge("swipe MOVE")
                            check(!saveFits(preMove)) { "Save became fully exposed before swipe MOVE. ${geometry(preMove)}" }
                            requireForwardRoom(preMove, "swipe MOVE")
                            check(preMove.usable.contains(pressed.start) && preMove.usable.contains(pressed.end)) {
                                "The fresh swipe viewport cannot contain the dispatched touch endpoints. ${geometry(preMove)}"
                            }
                            check(sendTouch(android.view.MotionEvent.ACTION_MOVE, pressed.end, pressed.whenDown, routeDeadline)) {
                                "Dialog MOVE rejected"
                            }
                            gesturePhase = "swipe progress"
                            val displaced = awaitObservation("real visible list-item displacement from pre-MOVE before swipe UP", routeDeadline) {
                                val fits = recordProof(it)
                                requireSameReducedViewport(it, preMove, "after swipe MOVE")
                                check(exactNameOnViewport(it, before) && scopesRemain(before, it)) {
                                    "After swipe MOVE: list, name focus or admitted scopes changed. Current=$it"
                                }
                                val progressed = witnessedMovement(preMove, it) != null
                                if (!progressed && !fits) requireForwardRoom(it, "after swipe MOVE")
                                progressed
                            }
                            moved = requireNotNull(witnessedMovement(preMove, displaced))
                            swipeEdge("swipe UP", pending = moved)
                        }
                        movement = moved
                        swipeCount++
                    }
                    swipeCount
                } catch (t: Throwable) {
                    failure = t
                    gesturePhase?.let { phase ->
                        t.addSuppressed(IllegalStateException("IME gesture phase=$phase acceptedSwipes=$swipeCount " +
                            "lastProofElapsedMs=${lastProofElapsedMs ?: "unknown"} lastProofSaveFit=${lastProofSaveFit ?: "unknown"}"))
                    }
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
                val saveRoute = if (acceptedSwipeCount == 0) "direct" else "swipe"
                android.util.Log.i("GzS08DevelopLooks", "stock-ime-save-acknowledged route=$saveRoute swipes=$acceptedSwipeCount")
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

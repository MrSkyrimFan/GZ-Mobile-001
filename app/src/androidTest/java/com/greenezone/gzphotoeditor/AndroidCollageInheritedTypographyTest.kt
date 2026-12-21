package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.TextAlignment
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageInheritedTypographyTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun selectedDuplicateSourceTileKeepsEditableParagraphAndSiblingPixels() =
        verifyChildParagraph(mixedScript = false)

    @Test fun mixedDirectionCombiningTextStaysEditableAndRendersInTheSelectedNamedTile() =
        verifyChildParagraph(mixedScript = true)

    @Test fun textCornerResizeToFivePercentAppliesOnlyTheVerifiedSelectedTile() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-text-corner-").toFile()
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
        }
        val resolver = activity.contentResolver
        val originalBytes = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(31, 58, 99))
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
        val source = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "gz-collage-text-corner-" + UUID.randomUUID() + ".png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        val mounted = mutableStateOf(true)
        var nativeEditAttempted = false
        var routeVerified = false
        var routeFailure: Throwable? = null
        try {
            requireNotNull(resolver.openOutputStream(source, "wt")).use { it.write(originalBytes) }
            assertEquals(1, resolver.update(source, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))

            val proof = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                originalBytes.size.toLong(), ProPixelSize(320, 320))
            val original = CollageDocument(List(2) { CollagePhoto(source.toString(), sourceIdentity = proof) },
                CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, quality = CollageQuality.STANDARD))
            val baselineName = "Collage typography base"
            assertTrue(CollageStore.save(storage, baselineName, original))
            val baseline = requireNotNull(CollageStore.loadNamed(storage, baselineName))
            val key = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(baselineName.toByteArray(Charsets.UTF_8))
            val namedFile = File(folder, "gz_collages/$key.gzc")
            val baselineBytes = namedFile.readBytes()
            val shown = mutableStateOf(original)
            rule.setContent {
                if (mounted.value) {
                    val session = remember { mutableStateOf(CollageWorkspaceSession(entryDocument = original)) }
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(shown.value, { shown.value = it }, {}, {},
                            session.value, { session.value = it })
                    }
                }
            }

            val photos = hasAnyAncestor(hasTestTag("collage-photos"))
            val secondPhoto = rule.onNode(hasText("Photo 2", substring = false) and hasClickAction() and photos)
            choose("collage-sections", "Photos")
            secondPhoto.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            secondPhoto.assertIsSelected()
            val editText = hasText("Edit selected", substring = false)
            val editScope = hasAnyAncestor(hasTestTag("collage-tile-actions"))
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(editText)
            val editLabel = rule.onNode(editText and editScope, useUnmergedTree = true).assertIsDisplayed()
                .fetchSemanticsNode()
            val selectedPhoto = secondPhoto.fetchSemanticsNode()
            val root = requireNotNull(editLabel.root as? ViewRootForTest) { "Edit selected has no mounted Android root" }
            check(selectedPhoto.root === root && original.photos[0].id != original.photos[1].id &&
                original.photos[0].uri == original.photos[1].uri)

            // Share the original child-open allowance between native admission and child settlement.
            val deadline = SystemClock.elapsedRealtime() + 24_000L
            val (decor, token, focus) = rule.runOnUiThread {
                val view = activity.window.decorView
                Triple(view, requireNotNull(view.windowToken), requireNotNull(view.windowId))
            }
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            val focusedWindow = "focused default-display application window"
            val selectedOwner = "exact resumed Activity and selected Photo 2"
            val composeGeometry = "fully placed Compose Edit selected target"
            val localProvider = "measured Compose provider node"
            val nativeIdentity = "same Android source node and owned Edit selected label"
            val refreshedAction = "refreshed Android bounds and ACTION_CLICK"
            val finalFocus = "final default-display focus recheck"
            val finalProviderRemeasure = "final Compose provider remeasure"
            val acceptedDispatch = "one accepted Android ACTION_CLICK"
            val openedChild = "one photo-tools child in the original root"
            val actionSemantics = "Edit selected semantics identity"
            val clickPlacement = "click target placement, 48dp size, and origin"
            val layoutClip = "Compose layout clipping"
            val touchClip = "Compose touch clipping"
            val deckClip = "tile actions viewport clipping"
            val finalProviderJoin = "final Compose provider identity and bounds"
            val milestones = listOf(focusedWindow, selectedOwner, composeGeometry, localProvider,
                nativeIdentity, refreshedAction, acceptedDispatch, openedChild)
            val gates = listOf(focusedWindow, selectedOwner, actionSemantics, clickPlacement, layoutClip, touchClip,
                deckClip, composeGeometry, localProvider, nativeIdentity, refreshedAction, finalFocus,
                finalProviderRemeasure, finalProviderJoin, acceptedDispatch, openedChild)
            val attempts = mutableMapOf<String, String>()
            val proven = mutableSetOf<String>()
            var currentGate = focusedWindow
            var lastRefusal = "no observation refused"
            fun beginAttempt(gate: String) {
                currentGate = gate
                attempts.getOrPut(gate) { "started, result unobserved" }
            }
            fun completeAttempt(milestone: String? = null) {
                attempts[currentGate] = "passed"
                if (milestone != null) proven += milestone
            }
            fun <T> refuse(reason: String, result: T): T {
                lastRefusal = reason
                attempts[currentGate] = reason
                return result
            }
            fun admissionState(): String {
                val deepest = gates.lastOrNull { it in attempts }
                val deepestResult = deepest?.let { "$it (${attempts.getValue(it)})" } ?: "none"
                return "Last refusal: $lastRefusal. Highest attempted: $deepestResult. Furthest proven: " +
                    (milestones.lastOrNull { it in proven } ?: "none")
            }
            fun requireTime() {
                check(SystemClock.elapsedRealtime() < deadline) {
                    "Edit selected child-open allowance expired. " + admissionState()
                }
            }
            fun focusedAppWindow(gate: String = focusedWindow): Int? {
                beginAttempt(gate)
                val windows = if (Build.VERSION.SDK_INT >= 30) {
                    automation.windowsOnAllDisplays[Display.DEFAULT_DISPLAY].orEmpty()
                } else {
                    automation.windows.orEmpty()
                }
                try {
                    val focused = windows.filter { it.isFocused }
                    val window = focused.singleOrNull()
                        ?: return refuse("expected one focused default-display window, found " + focused.size, null)
                    if (window.id < 0 || !window.isActive || window.type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                        return refuse("focused window is not an active application window with a valid ID", null)
                    }
                    completeAttempt(focusedWindow)
                    return window.id
                } finally {
                    windows.forEach(AccessibilityWindowInfo::recycle)
                }
            }
            fun AccessibilityNodeInfo.inWindow(id: Int) =
                windowId == id && packageName?.toString() == activity.packageName

            fun AccessibilityNodeInfo.canActivate() =
                isVisibleToUser && isEnabled && isClickable &&
                    actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

            fun screenBounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

            fun measuredProviderNode(id: Int, finalRemeasure: Boolean = false): AccessibilityNodeInfo? = rule.runOnUiThread {
                fun beginMeasurement(gate: String) {
                    if (!finalRemeasure) beginAttempt(gate)
                }
                fun completeMeasurementStep(milestone: String? = null) {
                    // The final remeasure passes only after its provider node passes all checks.
                    if (!finalRemeasure) completeAttempt(milestone)
                    else if (milestone != null) proven += milestone
                }

                beginMeasurement(selectedOwner)
                val view = root.view
                if (activity.lifecycle.currentState != Lifecycle.State.RESUMED || !mounted.value) {
                    return@runOnUiThread refuse("original Collage Activity is no longer mounted and resumed", null)
                }
                if (!activity.hasWindowFocus() || !focus.isFocused) {
                    return@runOnUiThread refuse("original Collage Activity lost client or server focus", null)
                }
                if (!decor.isAttachedToWindow || !decor.isShown || decor.windowToken !== token ||
                    decor.windowId != focus || decor.display?.displayId != Display.DEFAULT_DISPLAY) {
                    return@runOnUiThread refuse("original Collage decor, token, or display changed", null)
                }
                if (view.rootView !== decor || !view.isAttachedToWindow || !view.isShown ||
                    view.windowToken !== token || view.findViewTreeLifecycleOwner() !== activity ||
                    !view.matrix.isIdentity) {
                    return@runOnUiThread refuse("original Compose view, lifecycle owner, or transform changed", null)
                }
                val decorInfo = decor.createAccessibilityNodeInfo()
                    ?: return@runOnUiThread refuse("original Collage decor has no Android node", null)
                val decorId = try { decorInfo.windowId } finally { decorInfo.recycle() }
                if (decorId != id) {
                    return@runOnUiThread refuse("focused Android window $id disagrees with Collage decor $decorId", null)
                }

                val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
                val photo = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
                    .singleOrNull { it.id == selectedPhoto.id && hasText("Photo 2", substring = false).matches(it) }
                if (shown.value != original || photo == null || !isSelected().matches(photo)) {
                    refuse("original owner or exact duplicate-source Photo 2 selection changed", Unit)
                    error("The exact duplicate-source Photo 2 must remain selected before Edit selected. " + admissionState())
                }
                completeMeasurementStep(selectedOwner)
                beginMeasurement(actionSemantics)
                val label = nodes.singleOrNull { editText.matches(it) && editScope.matches(it) }
                    ?: return@runOnUiThread refuse("no unique Edit selected label in the original Compose deck", null)
                if (label.id != editLabel.id) {
                    return@runOnUiThread refuse("original Edit selected label ID changed", null)
                }
                val deck = nodes.singleOrNull { hasTestTag("collage-tile-actions").matches(it) }
                    ?: return@runOnUiThread refuse("no unique Collage tile actions viewport", null)
                val action = generateSequence(label) { it.parent }
                    .takeWhile { it.id != deck.id }
                    .firstOrNull { hasClickAction().matches(it) }
                    ?: return@runOnUiThread refuse("Edit selected label has no click semantics in its deck", null)
                if (!isEnabled().matches(action)) {
                    return@runOnUiThread refuse("the exact Compose Edit selected action is disabled", null)
                }
                completeMeasurementStep()
                beginMeasurement(clickPlacement)
                val placed = action.layoutInfo.coordinates
                if (!action.layoutInfo.isPlaced || !placed.isAttached) {
                    return@runOnUiThread refuse("Edit selected action layout is unplaced or detached", null)
                }
                val size = action.size
                val minimum = (48f * view.resources.displayMetrics.density).roundToInt()
                if (size.width < minimum || size.height < minimum) {
                    return@runOnUiThread refuse("clickable Edit selected size $size is below 48dp ($minimum px)", null)
                }
                val origin = action.positionInRoot
                if (origin == Offset.Unspecified || !origin.x.isFinite() || !origin.y.isFinite()) {
                    return@runOnUiThread refuse("Edit selected click origin is unavailable", null)
                }
                // The padded click coordinator owns these values. The inner coordinates only locate the root.
                val uncut = ComposeRect(origin.x, origin.y, origin.x + size.width, origin.y + size.height)
                completeMeasurementStep()
                beginMeasurement(layoutClip)
                val layoutBounds = action.boundsInRoot
                if (layoutBounds != uncut) {
                    return@runOnUiThread refuse("Compose layout clipped Edit selected: $layoutBounds vs $uncut", null)
                }
                completeMeasurementStep()
                beginMeasurement(touchClip)
                val touchBounds = action.touchBoundsInRoot
                if (touchBounds != uncut) {
                    return@runOnUiThread refuse("Compose touch bounds differ from full Edit selected: $touchBounds vs $uncut", null)
                }
                completeMeasurementStep()
                beginMeasurement(deckClip)
                val viewport = deck.boundsInRoot
                if (uncut.intersect(viewport) != uncut) {
                    return@runOnUiThread refuse("the Collage tile actions viewport $viewport clips $uncut", null)
                }
                completeMeasurementStep()
                beginMeasurement(composeGeometry)

                val coordinates = placed.findRootCoordinates()
                if (!coordinates.isAttached) {
                    return@runOnUiThread refuse("shared Compose root coordinates are detached", null)
                }
                // The provider rounds the semantics region before mapping two opposite corners.
                val rounded = uncut.roundToIntRect()
                val first = coordinates.localToScreen(Offset(rounded.left.toFloat(), rounded.top.toFloat()))
                val last = coordinates.localToScreen(Offset(rounded.right.toFloat(), rounded.bottom.toFloat()))
                if (first == Offset.Unspecified || last == Offset.Unspecified ||
                    !first.x.isFinite() || !first.y.isFinite() || !last.x.isFinite() || !last.y.isFinite()) {
                    return@runOnUiThread refuse("Compose root-to-screen positions are unavailable", null)
                }
                val bounds = Rect(
                    floor(minOf(first.x, last.x)).toInt(), floor(minOf(first.y, last.y)).toInt(),
                    ceil(maxOf(first.x, last.x)).toInt(), ceil(maxOf(first.y, last.y)).toInt()
                )
                val visible = Rect().also(decor::getWindowVisibleDisplayFrame)
                if (bounds.width() < minimum || bounds.height() < minimum) {
                    return@runOnUiThread refuse("projected Edit selected bounds $bounds are below 48dp ($minimum px)", null)
                }
                if (!visible.contains(bounds)) {
                    return@runOnUiThread refuse("Collage window frame $visible clips projected bounds $bounds", null)
                }
                completeMeasurementStep(composeGeometry)
                beginMeasurement(localProvider)
                val node = view.accessibilityNodeProvider?.createAccessibilityNodeInfo(action.id)
                    ?: return@runOnUiThread refuse("the Compose provider does not expose the Edit selected ID", null)
                val nodeBounds = screenBounds(node)
                val failure = when {
                    !node.inWindow(id) -> "Compose provider node is outside the focused Collage window"
                    !node.canActivate() -> "Compose provider node is hidden, disabled, or lacks an actionable click"
                    nodeBounds != bounds -> "Compose provider bounds $nodeBounds differ from projected bounds $bounds"
                    else -> null
                }
                if (failure != null) {
                    node.recycle()
                    return@runOnUiThread refuse(failure, null)
                }
                completeAttempt(localProvider)
                node
            }

            val service = requireNotNull(automation.serviceInfo)
            val originalFlags = service.flags
            var primary: Throwable? = null
            try {
                service.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                automation.serviceInfo = service
                var dispatched = false
                rule.waitUntil("one native Edit selected activation and one photo-tools child", 24_000) {
                    requireTime()
                    if (dispatched) {
                        beginAttempt(openedChild)
                        val children = rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes()
                        val child = children.singleOrNull()
                        if (child == null) {
                            refuse("expected one opened photo-tools node, found " + children.size, Unit)
                        } else if (child.root !== root) {
                            refuse("the photo-tools child belongs to another Compose root", Unit)
                        }
                        requireTime()
                        if (child?.root !== root) return@waitUntil false
                        completeAttempt(openedChild)
                        return@waitUntil true
                    }
                    val id = focusedAppWindow() ?: return@waitUntil false
                    val expected = measuredProviderNode(id) ?: return@waitUntil false
                    try {
                        beginAttempt(nativeIdentity)
                        val active = automation.rootInActiveWindow
                            ?: return@waitUntil refuse("focused Collage Activity has no active Android root", false)
                        try {
                            if (!active.refresh()) return@waitUntil refuse("active Android root went stale", false)
                            if (!active.inWindow(id)) {
                                return@waitUntil refuse("active Android root is in another window or package", false)
                            }
                            val entries = mutableListOf(active to -1)
                            try {
                                var index = 0
                                while (index < entries.size) {
                                    val node = entries[index].first
                                    for (childIndex in 0 until node.childCount) {
                                        requireTime()
                                        val child = node.getChild(childIndex)
                                            ?: return@waitUntil refuse("Android tree changed during Edit selected traversal", false)
                                        entries += child to index
                                    }
                                    index++
                                }
                                val measured = screenBounds(expected)
                                fun AccessibilityNodeInfo.ownsVisibleEditLabel() =
                                    inWindow(id) && isVisibleToUser &&
                                        (text?.toString() == "Edit selected" || contentDescription?.toString() == "Edit selected")
                                val labelIndex = entries.indices.singleOrNull { entries[it].first.ownsVisibleEditLabel() }
                                    ?: return@waitUntil refuse("no unique visible Android Edit selected label", false)
                                val targetIndex = entries.indices.singleOrNull { candidate ->
                                    val node = entries[candidate].first
                                    node.inWindow(id) && node.canActivate() && screenBounds(node) == measured
                                } ?: return@waitUntil refuse("no unique actionable Android row at measured bounds $measured", false)
                                val target = entries[targetIndex].first
                                if (target != expected) {
                                    return@waitUntil refuse("same-bounds Android row is not the exact provider source node", false)
                                }
                                val label = entries[labelIndex].first
                                if (!label.refresh()) return@waitUntil refuse("Android Edit selected label went stale", false)
                                if (!label.ownsVisibleEditLabel() ||
                                    screenBounds(label).let { it.isEmpty || !measured.contains(it) }) {
                                    return@waitUntil refuse("refreshed Android label left the Edit selected row", false)
                                }
                                var memberIndex = labelIndex
                                while (memberIndex != targetIndex) {
                                    requireTime()
                                    val parentIndex = entries[memberIndex].second
                                    if (parentIndex < 0) {
                                        return@waitUntil refuse("Android Edit selected label is outside the provider action", false)
                                    }
                                    val parent = entries[memberIndex].first.parent
                                        ?: return@waitUntil refuse("Android label lost its provider ancestry", false)
                                    try {
                                        if (!parent.inWindow(id) || parent != entries[parentIndex].first) {
                                            return@waitUntil refuse("Android label provider ancestry changed", false)
                                        }
                                    } finally {
                                        parent.recycle()
                                    }
                                    memberIndex = parentIndex
                                }
                                completeAttempt(nativeIdentity)
                                beginAttempt(refreshedAction)
                                if (!target.refresh()) return@waitUntil refuse("Android Edit selected action went stale", false)
                                if (!target.inWindow(id)) {
                                    return@waitUntil refuse("refreshed Android action left the focused Collage window", false)
                                }
                                if (!target.canActivate()) {
                                    return@waitUntil refuse("refreshed Android action is hidden, disabled, or lacks ACTION_CLICK", false)
                                }
                                val refreshedBounds = screenBounds(target)
                                if (refreshedBounds != measured) {
                                    return@waitUntil refuse("refreshed Android action bounds $refreshedBounds differ from $measured", false)
                                }
                                completeAttempt(refreshedAction)
                                val currentFocus = focusedAppWindow(finalFocus) ?: return@waitUntil false
                                if (currentFocus != id) {
                                    return@waitUntil refuse("focused Android window changed before Edit selected dispatch", false)
                                }
                                beginAttempt(finalProviderRemeasure)
                                val fresh = measuredProviderNode(id, finalRemeasure = true) ?: return@waitUntil false
                                try {
                                    beginAttempt(finalProviderJoin)
                                    if (fresh != target) {
                                        return@waitUntil refuse("final Compose provider identity changed before dispatch", false)
                                    }
                                    if (screenBounds(fresh) != measured) {
                                        return@waitUntil refuse("final Compose provider bounds changed before dispatch", false)
                                    }
                                    completeAttempt()
                                } finally {
                                    fresh.recycle()
                                }
                                requireTime()
                                dispatched = true
                                nativeEditAttempted = true
                                beginAttempt(acceptedDispatch)
                                val accepted = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                                if (!accepted) refuse("Android rejected the only Edit selected ACTION_CLICK", Unit)
                                assertTrue("The exact Android Edit selected node must accept ACTION_CLICK. " + admissionState(),
                                    accepted)
                                completeAttempt(acceptedDispatch)
                                requireTime()
                                false
                            } finally {
                                entries.drop(1).forEach { it.first.recycle() }
                            }
                        } finally {
                            active.recycle()
                        }
                    } finally {
                        expected.recycle()
                    }
                }
            } catch (error: Throwable) {
                primary = error
                error.addSuppressed(AssertionError("Edit selected observations. " + admissionState()))
                throw error
            } finally {
                try {
                    service.flags = originalFlags
                    automation.serviceInfo = service
                } catch (restore: Throwable) {
                    val failure = primary
                    if (failure == null) throw restore
                    if (failure !== restore) failure.addSuppressed(restore)
                }
            }
            choose("photo-tools", "Text")
            tap("+ Add text")
            val caption = "Narrow text"
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(caption)
            dialogAction("Apply")
            rule.waitUntil(24_000) { rule.onAllNodesWithTag("editable-object").fetchSemanticsNodes().size == 1 }
            val overlay = rule.onNodeWithTag("editable-object").assertIsDisplayed()
            val canvas = overlay.fetchSemanticsNode().size
            val edge = minOf(canvas.width, canvas.height).toFloat()
            assertTrue(edge > 0f)
            val left = (canvas.width - edge) / 2f
            val top = (canvas.height - edge) / 2f
            // The default caption is centered at (.50, .50), with width .70 and height .24.
            val y = top + .62f * edge
            overlay.performTouchInput {
                swipe(Offset(left + .85f * edge, y), Offset(left + .50f * edge, y), durationMillis = 350)
            }

            assertEquals(original, rule.runOnIdle { shown.value })

            val tile = original.photos[1]
            val text = TextOverlay(content = caption, width = .05f)
            val completed = original.copy(photos = listOf(original.photos[0],
                tile.copy(edits = tile.edits.copy(creative = tile.edits.creative.copy(text = listOf(text))))))
            rule.onNode(hasText("Done", substring = false) and hasClickAction())
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil("Done installs the exact narrow caption on Photo 2", 30_000) {
                shown.value == completed && rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty()
            }
            secondPhoto.assertIsDisplayed().assertIsSelected()
            val installedText = rule.runOnIdle { shown.value.photos[1].edits.creative.text.single() }
            assertEquals(.05f, installedText.width, 0f)
            assertEquals(.24f, installedText.height, 0f)
            val applied = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(tile.id, applied.selectedTileId)
            assertEquals(completed, applied.document)

            val undo = rule.onNodeWithContentDescription("Undo", substring = false)
            val redo = rule.onNodeWithContentDescription("Redo", substring = false)
            undo.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(original, shown.value) }
            undo.assertIsNotEnabled()
            redo.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.runOnIdle { assertEquals(completed, shown.value) }
            redo.assertIsNotEnabled()

            assertEquals(baseline, CollageStore.loadNamed(storage, baselineName))
            assertArrayEquals(baselineBytes, namedFile.readBytes())
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
            routeVerified = true
        } catch (error: Throwable) {
            routeFailure = error
            throw error
        } finally {
            try {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
                // A failed route after native dispatch leaves its inputs to disposable guest retirement.
                if (!nativeEditAttempted || routeVerified) {
                    resolver.delete(source, null, null)
                    folder.deleteRecursively()
                }
            } catch (cleanup: Throwable) {
                val failure = routeFailure
                if (failure == null) throw cleanup
                if (failure !== cleanup) failure.addSuppressed(cleanup)
            }
        }
    }

    private fun verifyChildParagraph(mixedScript: Boolean) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-typography-").toFile()
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
        }
        val resolver = activity.contentResolver
        val media = mutableListOf<Uri>()
        var privateDocuments: File? = null
        fun provider(name: String, bytes: ByteArray): Uri {
            if (mixedScript) {
                val directory = privateDocuments ?: run {
                    val providerRoot = File(activity.filesDir, "regular-hdr-v1")
                    check(providerRoot.mkdirs() || providerRoot.isDirectory)
                    Files.createTempDirectory(providerRoot.toPath(), "gz-collage-mixed-text-").toFile()
                        .also { privateDocuments = it }
                }
                return FileProvider.getUriForFile(activity, "${activity.packageName}.hdrmerge",
                    File(directory, name).apply { writeBytes(bytes) })
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-collage-child-" + UUID.randomUUID() + "-" + name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        }
        fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        val solid = Color.rgb(31, 58, 99)
        val originalBytes = ByteArrayOutputStream().use { out ->
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(solid)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            } finally { bitmap.recycle() }
        }
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val shown = mutableStateOf(CollageDocument())
        var launches = 0
        var destination: Uri? = null
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                    assertEquals("image/png", input.type)
                    launches++
                    dispatchResult(code, Activity.RESULT_OK, Intent().setData(requireNotNull(destination)))
                }
            }
        }
        try {
            val source = provider("original.png", originalBytes)
            val proof = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                originalBytes.size.toLong(), ProPixelSize(320, 320))
            val original = CollageDocument(List(2) { CollagePhoto(source.toString(), sourceIdentity = proof) },
                CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, quality = CollageQuality.STANDARD))
            assertTrue(CollageStore.save(storage, "Collage typography base", original))
            val baseline = requireNotNull(CollageStore.loadNamed(storage, "Collage typography base"))
            val initial = mutableStateOf(original)
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val work = remember { mutableStateOf(initial.value) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession(entryDocument = initial.value)) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        CollageWorkspaceScreenContent(work.value, {
                            work.value = it
                            shown.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            fun export(name: String, expectedLaunch: Int): Bitmap {
                val marker = byteArrayOf(9, 4, 3, 6)
                val target = provider(name, marker)
                destination = target
                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                rule.waitUntil(45_000) {
                    launches == expectedLaunch && rule.onAllNodesWithText("Collage saved", substring = true)
                        .fetchSemanticsNodes().isNotEmpty() && bytes(target).size > marker.size
                }
                val data = bytes(target)
                return requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
            }
            val noText = export("before.png", 1)
            try {
                choose("collage-sections", "Photos")
                tap("Photo 2")
                choose("collage-tile-actions", "Edit selected")
                rule.waitUntil(24_000) {
                    rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1
                }
                choose("photo-tools", "Text")
                tap("+ Add text")
                val caption = if (mixedScript) "سَلَام ABC ٤٢\ne\u0301" else "Café BOX BOX WIDE\nTYPE A C"
                val paragraph = if (mixedScript) TextParagraph(TextDirection.RTL, 1.75f)
                    else TextParagraph(TextDirection.LTR, justified = true)
                val font = if (mixedScript) TextFont.NOTO_NASKH_ARABIC_2_021 else TextFont.MONO
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(caption)
                dialogAction("Apply")
                if (mixedScript) {
                    tap("Font")
                    rule.onNodeWithTag("regular-text-fonts").performScrollToIndex(TextFont.entries.lastIndex)
                }
                tap(font.label)
                if (mixedScript) {
                    choose("regular-text-controls", "Height")
                    setTextAdjustment("Height", .48f)
                }
                rule.onNodeWithTag("regular-text-controls").performScrollToIndex(13)
                tap("Paragraph")
                choose("regular-text-paragraph-directions", paragraph.direction.label)
                if (mixedScript) {
                    setTextAdjustment("Line spacing", paragraph.lineSpacing)
                    rule.onNodeWithTag("regular-text-controls").performScrollToIndex(2)
                    tap("Style")
                    tap("Start")
                    // FILL keeps only the center half of the square source across this tall tile.
                    rule.onNodeWithTag("regular-text-layers").performScrollToKey("caption-placement")
                    rule.onNodeWithTag("regular-caption-precise-placement")
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    rule.onNodeWithTag("regular-caption-placement-x").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTextReplacement("40")
                    rule.onNodeWithTag("regular-caption-placement-apply").assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click(center) }
                } else choose("regular-text-paragraph-directions", "Justify")
                tap("Done")
                rule.waitUntil(30_000) {
                    shown.value.photos.getOrNull(1)?.edits?.creative?.text?.singleOrNull()?.paragraph == paragraph
                }
                val completed = shown.value
                assertEquals(original.photos.first(), completed.photos.first())
                val text = completed.photos[1].edits.creative.text.single()
                assertEquals(caption, text.content)
                assertEquals(font, text.font)
                assertEquals(paragraph, text.paragraph)
                if (mixedScript) {
                    assertEquals(CollageCellMode.FILL, completed.layout.cellMode)
                    assertEquals(.40f, text.x, 0f)
                    assertEquals(TextAlignment.LEFT, text.align)
                    assertEquals(.48f, text.height, 0f)
                }
                assertEquals(original.photos.map { it.id }, completed.photos.map { it.id })
                assertEquals(original.photos.map { it.uri }, completed.photos.map { it.uri })
                val childReceipt = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
                assertEquals(original.photos[1].id, childReceipt.selectedTileId)
                assertEquals(completed, childReceipt.document)

                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.runOnIdle { assertEquals(original, shown.value) }
                rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                rule.runOnIdle { assertEquals(completed, shown.value) }
                option("Save project as…")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                    .performTextReplacement("Collage typography copy")
                dialogAction("Save")
                rule.waitUntil(25_000) {
                    CollageStore.loadNamed(storage, "Collage typography copy")?.content == completed
                }

                rule.runOnIdle {
                    initial.value = CollageDocument()
                    shown.value = CollageDocument()
                    epoch.intValue++
                }
                option("Open project…")
                waitText("Collage typography copy")
                tap("Collage typography copy")
                dialogAction("Open")
                rule.waitUntil(24_000) { shown.value == completed }
                val withText = export("after.png", 2)
                try {
                    assertEquals(noText.width, withText.width)
                    assertEquals(noText.height, withText.height)
                    assertTrue(withText.width >= 961)
                    val left = IntArray(withText.width)
                    val right = IntArray(withText.width)
                    var ink = 0
                    val inkRows = mutableListOf<Pair<Int, IntRange>>()
                    for (y in 0 until withText.height) {
                        noText.getPixels(left, 0, left.size, 0, y, left.size, 1)
                        withText.getPixels(right, 0, right.size, 0, y, right.size, 1)
                        for (x in 0 until withText.width / 2) assertEquals(left[x], right[x])
                        var first = withText.width
                        var last = -1
                        for (x in withText.width / 2 until withText.width) {
                            if (Color.red(left[x]) < 90 && Color.red(right[x]) > 185 &&
                                Color.green(right[x]) > 185 && Color.blue(right[x]) > 185) {
                                ink++
                                first = minOf(first, x)
                                last = maxOf(last, x)
                            }
                        }
                        if (mixedScript && first <= last) inkRows += y to (first..last)
                    }
                    assertTrue("The exported right tile must show the authored paragraph", ink > 200)
                    if (mixedScript) {
                        assertEquals(withText.width, withText.height)
                        assertMixedTextLines(inkRows, withText.width)
                    }
                } finally { withText.recycle() }
                assertEquals(baseline, CollageStore.loadNamed(storage, "Collage typography base"))
                assertArrayEquals(originalBytes, bytes(source))
            } finally { noText.recycle() }
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            media.forEach { resolver.delete(it, null, null) }
            privateDocuments?.let { check(it.deleteRecursively()) }
            folder.deleteRecursively()
        }
    }

    private fun setTextAdjustment(label: String, value: Float) {
        val slider = rule.onNodeWithContentDescription("Adjust $label", substring = false, useUnmergedTree = true)
        slider.assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(value)) }
    }

    private fun assertMixedTextLines(rows: List<Pair<Int, IntRange>>, width: Int) {
        // Separate true lines from small gaps within glyphs, including Arabic marks and the acute.
        val gap = (width / 80).coerceAtLeast(6)
        val gaps = (1 until rows.size).associateWith { rows[it].first - rows[it - 1].first }
        val breaks = gaps.keys.filter { gaps.getValue(it) > gap }
        assertEquals("Two regions of ink for the two saved lines; widest gap ${gaps.values.maxOrNull()} px", 1, breaks.size)
        val first = rows.subList(0, breaks.single()).map { it.second }
        val second = rows.subList(breaks.single(), rows.size).map { it.second }
        fun span(line: List<IntRange>): Int = line.maxOf { it.last } - line.minOf { it.first } + 1
        assertTrue(first.size >= 4 && second.size >= 4)
        assertTrue("Arabic, Latin, and digits occupy a wider line than the accented letter",
            span(first) > span(second) + width / 45)
        val firstRight = first.maxOf { it.last }
        val secondRight = second.maxOf { it.last }
        assertTrue("RTL Start keeps both lines near the same right margin",
            kotlin.math.abs(firstRight - secondRight) < width / 24)

        // The .506–.975 cell displays a .95-wide square, with the 210px line box at 40% of the 320px photo.
        val expectedRight = width * ((.506f + .975f) / 2f + (.40f + 105f / 320f - .5f) * .95f)
        val glyphBearingAllowance = width / 64f
        assertEquals("First line reaches the new visible RTL anchor", expectedRight, firstRight.toFloat(), glyphBearingAllowance)
        assertEquals("Accented line reaches the new visible RTL anchor", expectedRight, secondRight.toFloat(), glyphBearingAllowance)
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        tap(label)
    }

    private fun tap(label: String) {
        val node = rule.onNodeWithText(label, substring = false)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun choose(tag: String, label: String) {
        rule.onNodeWithTag(tag).performScrollToNode(hasText(label, substring = false))
        rule.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun dialogAction(label: String) =
        rule.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog())).performClick()

    private fun waitText(label: String) = rule.waitUntil(24_000) {
        rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
    }
}

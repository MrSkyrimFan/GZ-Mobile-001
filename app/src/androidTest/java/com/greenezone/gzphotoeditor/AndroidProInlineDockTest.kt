package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ContentValues
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CurveChannel
import com.greenezone.gzphotoeditor.editor.CurveMath
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHistory
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.ProSection
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProInlineDockTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun fixture(): ProDocument =
        ProDocument(layers = listOf(
            ProLayer("", name = "Lower adjustment", kind = ProLayerKind.ADJUSTMENT),
            ProLayer("", name = "Upper adjustment", kind = ProLayerKind.ADJUSTMENT)
        ), canvasSize = ProPixelSize(64, 64), background = ProBackground.WHITE)

    private fun mount(
        initial: ProDocument,
        narrow: Boolean,
        startingSession: ProWorkspaceSession = ProWorkspaceSession(panelExpanded = false)
    ): Pair<androidx.compose.runtime.MutableState<ProDocument>,
        androidx.compose.runtime.MutableState<ProWorkspaceSession>> {
        val document = mutableStateOf(initial)
        val session = mutableStateOf(startingSession)
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (narrow) 2f else density.fontScale)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(if (narrow) Modifier.requiredWidth(320.dp).fillMaxHeight() else Modifier.fillMaxHeight()) {
                        ProWorkspaceScreenContent(
                            document = document.value, onDocument = { document.value = it },
                            onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it }
                        )
                    }
                }
            }
        }
        return document to session
    }

    private fun screenshot(name: String) {
        val folder = File(rule.activity.filesDir, "pre-video-a-ui").apply { check(isDirectory || mkdirs()) }
        val image = rule.onRoot().captureToImage().asAndroidBitmap()
        File(folder, name).outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun toolsExpandsInlineAndPeerAndLayerTapsDoNotEditContent() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        val tools = rule.onNodeWithTag("workspace-tools")
        val before = tools.fetchSemanticsNode().boundsInWindow
        rule.onNodeWithTag("pro-tool-strip").assertDoesNotExist()
        tools.performTouchInput { click(center) }
        tools.performTouchInput { click(center) }
        val strip = rule.onNodeWithTag("pro-tool-strip")
        strip.assertIsDisplayed()
        assertEquals(before, tools.fetchSemanticsNode().boundsInWindow)
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        rule.onAllNodesWithTag("pro-active-deck").assertCountEquals(1)
        rule.onNodeWithTag("pro-layer-1").performScrollTo().assertIsNotSelected()
            .performTouchInput { click(center) }
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        assertEquals(1, rule.runOnIdle { session.value.selectedLayer })
        screenshot("pro-inline-layers.png")
        rule.openProTool("Blend")
        rule.onAllNodesWithTag("pro-layer-opacity").assertCountEquals(1)
        rule.onNodeWithTag("pro-layer-properties-target")
            .assertTextEquals("Upper adjustment")
        screenshot("pro-layer-properties.png")
        rule.openProTool("Canvas")
        rule.onNodeWithTag("pro-tool-canvas").assertIsSelected()
        rule.onNodeWithTag("pro-layer-opacity").assertDoesNotExist()
        rule.onAllNodesWithTag("pro-active-deck").assertCountEquals(1)
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals(initial, rule.runOnIdle { document.value })
        assertTrue(rule.runOnIdle { session.value.history.undo.isEmpty() })
        rule.onNodeWithContentDescription("Collapse tools").performTouchInput { click(center) }
        strip.assertDoesNotExist()
        assertEquals(before, tools.fetchSemanticsNode().boundsInWindow)
    }

    @Test fun changingAdjustmentControlInvalidatesThePreviousSliderCallback() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Adjustments")
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo()
        val previous = requireNotNull(slider.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
        rule.onNodeWithText("Contrast", substring = false).performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            previous(0.55f)
            assertEquals(initial, document.value)
            assertTrue(session.value.history.undo.isEmpty())
        }
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(0.55f) }
        rule.runOnIdle {
            assertEquals(0f, document.value.layers.first().edits.grade.exposure, 0f)
            assertEquals(0.55f, document.value.layers.first().edits.grade.contrast, .001f)
            assertEquals(initial.layers.last(), document.value.layers.last())
            assertEquals(1, session.value.history.undo.size)
        }
    }

    @Test fun changingInlineLayerInvalidatesThePreviousLayerAction() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Layers")
        val duplicate = rule.onNodeWithText("Duplicate", substring = false).performScrollTo()
        val previous = requireNotNull(duplicate.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.onNodeWithTag("pro-layer-1").performScrollTo().performTouchInput { click(center) }
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        rule.runOnIdle {
            previous()
            assertEquals(initial, document.value)
            assertTrue(session.value.history.undo.isEmpty())
        }
        duplicate.performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(
                initial.layers.map { it.name } + "Upper adjustment copy",
                document.value.layers.map { it.name }
            )
            assertEquals(initial.layers, document.value.layers.take(2))
            assertEquals(1, session.value.history.undo.size)
        }
    }

    @Test fun changingCurveChannelAndKnotInvalidatesThePreviousSlider() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Adjustments")
        rule.onNodeWithText("Curves", substring = false).performScrollTo().performTouchInput { click(center) }
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo()
        val previous = requireNotNull(slider.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
        rule.onNodeWithText("Red", substring = false).performScrollTo().performTouchInput { click(center) }
        rule.onNodeWithText("Shadows", substring = false).performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            previous(0.36f)
            assertEquals(initial, document.value)
            assertTrue(session.value.history.undo.isEmpty())
        }
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(0.36f) }
        rule.runOnIdle {
            val untouched = initial.layers.first().edits.grade
            val changed = document.value.layers.first().edits.grade
            assertEquals(
                CurveMath.get(untouched, CurveChannel.MASTER),
                CurveMath.get(changed, CurveChannel.MASTER)
            )
            assertEquals(0.36f, CurveMath.get(changed, CurveChannel.RED).values[1], .001f)
            assertEquals(initial.layers.last(), document.value.layers.last())
            assertEquals(1, session.value.history.undo.size)
        }
    }

    @Test fun staleCanvasActionCannotRestoreOlderLayerState() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Canvas")
        val black = rule.onNodeWithText("Black", substring = false).performScrollTo()
        val previous = requireNotNull(black.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.openProTool("Layers")
        rule.onNodeWithTag("pro-layer-visibility-1").performScrollTo()
            .performTouchInput { click(center) }
        val newer = rule.runOnIdle {
            assertFalse(document.value.layers.last().visible)
            assertEquals(1, session.value.history.undo.size)
            document.value
        }
        rule.runOnIdle {
            previous()
            assertEquals(newer, document.value)
            assertEquals(1, session.value.history.undo.size)
        }
        rule.openProTool("Canvas")
        black.performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(newer.copy(background = ProBackground.BLACK), document.value)
            assertEquals(2, session.value.history.undo.size)
        }
    }

    @Test fun leavingInlineAddRevokesThePreviousCreationAction() {
        val initial = fixture()
        val (document, session) = mount(initial, narrow = false)
        rule.openProTool("Layers")
        val add = rule.onNodeWithText("+ Add layer", substring = false).performScrollTo()
        add.performTouchInput { click(center) }
        val adjustment = rule.onNodeWithText("Adjustment layer", substring = false).performScrollTo()
        val previous = requireNotNull(adjustment.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.openProTool("Canvas")
        rule.runOnIdle {
            previous()
            assertEquals(initial, document.value)
            assertTrue(session.value.history.undo.isEmpty())
        }
        rule.openProTool("Layers")
        add.performScrollTo().performTouchInput { click(center) }
        adjustment.performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(initial.layers, document.value.layers.take(2))
            assertEquals(ProLayerKind.ADJUSTMENT, document.value.layers.last().kind)
            assertEquals(3, document.value.layers.size)
            assertEquals(1, session.value.history.undo.size)
        }
    }

    @Test fun changingTransformAxisRevokesThePreviousSlider() {
        val (document, session) = mount(fixture(), narrow = false)
        rule.openProTool("Layers")
        rule.onNodeWithText("+ Add layer", substring = false).performScrollTo()
            .performTouchInput { click(center) }
        rule.onNodeWithText("Shape layer", substring = false).performScrollTo()
            .performTouchInput { click(center) }
        rule.openProTool("Transform")
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and
            hasAnyAncestor(hasTestTag("pro-active-deck"))).performScrollTo()
        val previous = requireNotNull(slider.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
        val initial = rule.runOnIdle { document.value }
        rule.onNodeWithText("X", substring = false).performScrollTo().performTouchInput { click(center) }
        rule.runOnIdle {
            previous(.7f)
            assertEquals(initial, document.value)
            assertEquals(1, session.value.history.undo.size)
        }
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(.7f) }
        rule.runOnIdle {
            assertEquals(initial.layers.last().scale, document.value.layers.last().scale, 0f)
            assertEquals(.7f, document.value.layers.last().x, .001f)
            assertEquals(initial.layers.dropLast(1), document.value.layers.dropLast(1))
            assertEquals(2, session.value.history.undo.size)
        }
    }

    @Suppress("DEPRECATION")
    @Test fun compactPopulatedStripReachesSubjectBetweenEffectsAndCanvas() {
        rule.runOnIdle { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil(5_000) {
            rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        val resolver = rule.activity.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-pro-nav-${System.nanoTime()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.GREEN)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            val original = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val size = ProPixelSize(64, 64)
            val photo = ProImageGeometry.recordImport(ProLayer(uri.toString(), name = "Source photo",
                layerId = UUID.randomUUID().toString()), size, placementId = UUID.randomUUID().toString())
            val adjustment = ProLayer("", name = "Upper adjustment", kind = ProLayerKind.ADJUSTMENT,
                layerId = UUID.randomUUID().toString())
            val initial = ProDocument(layers = listOf(photo, adjustment), canvasSize = size,
                background = ProBackground.WHITE)
            val initialHistory = ProHistory(
                undo = listOf(ProHistoryEntry(initial.copy(background = ProBackground.BLACK), selectedLayer = 1)),
                redo = listOf(ProHistoryEntry(initial.copy(background = ProBackground.TRANSPARENT), selectedLayer = 1))
            )
            val (document, session) = mount(initial, narrow = true,
                startingSession = ProWorkspaceSession(documentEstablished = true, entryDocument = initial,
                    resetDocument = initial, history = initialHistory, panelExpanded = false))
            rule.onNodeWithTag("workspace-tools").assertIsEnabled().performTouchInput { click(center) }
            val layer = rule.onNodeWithTag("pro-layer-1").performScrollTo()
            layer.assertIsNotSelected().performTouchInput { click(center) }
            layer.assertIsSelected()
            val (beforeDocument, beforeSession) = rule.runOnIdle { document.value to session.value }
            assertEquals(1, beforeSession.selectedLayer)
            assertEquals(initialHistory, beforeSession.history)

            val stripTag = "pro-tool-strip"
            val strip = rule.onNodeWithTag(stripTag).assertIsDisplayed()
            val tabs = hasAnyAncestor(hasTestTag(stripTag)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            val minimum = 48 * rule.activity.resources.displayMetrics.density

            fun visibleLabels(): List<String> {
                val viewport = strip.fetchSemanticsNode().boundsInRoot
                return rule.onAllNodes(tabs).fetchSemanticsNodes()
                    .mapNotNull { node ->
                        val label = node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
                        val visible = node.boundsInRoot.intersect(viewport)
                        if (label != null && visible.width > 0f && visible.height > 0f) visible.left to label else null
                    }.sortedBy { it.first }.map { it.second }
            }

            fun neighbors(first: String, second: String): Boolean {
                val labels = visibleLabels()
                val index = labels.indexOf(first)
                return index >= 0 && labels.getOrNull(index + 1) == second
            }

            fun reachable(label: String): Boolean {
                val node = rule.onAllNodes(tabs and hasText(label, substring = false))
                    .fetchSemanticsNodes().singleOrNull() ?: return false
                val visible = node.boundsInRoot.intersect(strip.fetchSemanticsNode().boundsInRoot)
                return visible.width + 1 >= maxOf(minimum, node.size.width.toFloat()) &&
                    visible.height + 1 >= maxOf(minimum, node.size.height.toFloat())
            }

            fun scrollUntil(description: String, toEnd: Boolean, reached: () -> Boolean) {
                repeat(14) {
                    if (reached()) return
                    strip.performTouchInput {
                        if (toEnd) swipeLeft(startX = width * .72f, endX = width * .44f, durationMillis = 550)
                        else swipeRight(startX = width * .28f, endX = width * .56f, durationMillis = 550)
                    }
                }
                assertTrue("Expected $description. Visible peers: ${visibleLabels()}", reached())
            }

            fun checkSelection(label: String) {
                rule.onNode(tabs and hasText(label, substring = false)).assertIsSelected()
                rule.onAllNodes(tabs and isSelected()).assertCountEquals(1)
                rule.onAllNodesWithTag("pro-active-deck").assertCountEquals(1)
                rule.onAllNodes(isDialog()).assertCountEquals(0)
                rule.runOnIdle {
                    assertEquals(beforeDocument, document.value)
                    assertEquals(beforeSession.selectedLayer, session.value.selectedLayer)
                    assertEquals(beforeSession.ownerId, session.value.ownerId)
                    assertEquals(beforeSession.saveTarget, session.value.saveTarget)
                    assertEquals(beforeSession.history, session.value.history)
                    assertEquals(beforeSession.contentRevision, session.value.contentRevision)
                    assertEquals(beforeSession.sourceRevision, session.value.sourceRevision)
                }
            }

            assertFalse("Subject should initially require horizontal scrolling", visibleLabels().contains("Subject"))
            scrollUntil("a reachable Effects tab", toEnd = true) { reachable("Effects") }
            rule.onNode(tabs and hasText("Effects", substring = false))
                .assertIsEnabled().performTouchInput { click(center) }
            checkSelection("Effects")
            scrollUntil("Effects immediately before Subject", toEnd = true) { neighbors("Effects", "Subject") }
            scrollUntil("a reachable Subject immediately before Canvas", toEnd = true) {
                neighbors("Subject", "Canvas") && reachable("Subject")
            }
            rule.onNode(tabs and hasText("Subject", substring = false))
                .assertIsNotSelected().assertIsEnabled().performTouchInput { click(center) }
            checkSelection("Subject")
            rule.onNodeWithTag("pro-subject-panel").assertExists()
            rule.onNodeWithTag("pro-subject-status").performScrollTo().assertIsDisplayed()
                .assertTextEquals("Select an image layer to cut out its subject.")

            scrollUntil("a reachable Effects tab to return", toEnd = false) { reachable("Effects") }
            rule.onNode(tabs and hasText("Effects", substring = false))
                .assertIsEnabled().performTouchInput { click(center) }
            checkSelection("Effects")
            rule.onNodeWithTag("pro-subject-status").assertDoesNotExist()
            rule.onNodeWithTag("pro-ordered-effects-open").performScrollTo().assertIsDisplayed().assertIsEnabled()
            rule.onNodeWithTag("pro-canvas").assertIsDisplayed()
            assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })

            val activity = rule.activity
            val window = rule.runOnUiThread { activity.window }
            val decor = rule.runOnUiThread { window.decorView }
            val (windowToken, focusId) = rule.runOnUiThread {
                requireNotNull(decor.windowToken) to requireNotNull(decor.windowId)
            }
            fun hasAttachedFocus(): Boolean =
                activity.window === window && window.decorView === decor && !activity.isDestroyed &&
                    activity.lifecycle.currentState == Lifecycle.State.RESUMED && activity.hasWindowFocus() &&
                    decor.isAttachedToWindow && decor.isShown && decor.windowToken === windowToken &&
                    decor.windowId == focusId && focusId.isFocused && decor.display?.displayId == Display.DEFAULT_DISPLAY

            fun requireSameFocusedWindow() {
                assertTrue("The original Pro Activity must still own the fixture", rule.activity === activity)
                rule.runOnUiThread {
                    check(hasAttachedFocus()) {
                            "The original Pro Activity must have its focused window on the default display"
                        }
                    assertEquals(beforeSession.ownerId, session.value.ownerId)
                    assertEquals(beforeSession.selectedLayer, session.value.selectedLayer)
                    assertEquals(beforeDocument, document.value)
                    assertEquals(beforeSession.contentRevision, session.value.contentRevision)
                    assertEquals(beforeSession.sourceRevision, session.value.sourceRevision)
                    assertEquals(beforeSession.saveTarget, session.value.saveTarget)
                    assertEquals(beforeSession.history, session.value.history)
                }
            }
            requireSameFocusedWindow()
            scrollUntil("a fully reachable Subject for Android accessibility", toEnd = true) {
                reachable("Subject")
            }
            val subject = rule.onNode(tabs and hasTestTag("pro-tool-subject") and
                hasText("Subject", substring = false)).assertIsDisplayed().assertIsEnabled().assertIsNotSelected()
            val subjectNode = subject.fetchSemanticsNode()
            val viewport = strip.fetchSemanticsNode().boundsInRoot
            val subjectTarget = subjectNode.touchBoundsInRoot.intersect(viewport)
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            requireSameFocusedWindow()

            fun composeHosts(view: View): List<View> = when {
                view is ViewRootForTest && view.view === view -> listOf(view)
                view is ViewGroup -> (0 until view.childCount).flatMap { composeHosts(view.getChildAt(it)) }
                else -> emptyList()
            }
            fun focusedDecorAccessibilityId(): Int? = rule.runOnUiThread {
                if (!hasAttachedFocus()) return@runOnUiThread null
                val info = decor.createAccessibilityNodeInfo()
                try {
                    info.windowId.takeIf { it >= 0 }
                } finally {
                    info.recycle()
                }
            }

            fun focusedAppWindowId(): Int? {
                val windows = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    automation.windowsOnAllDisplays[Display.DEFAULT_DISPLAY].orEmpty()
                } else {
                    // On Android 10 this is the public window list for the default display.
                    automation.windows
                }
                try {
                    val focused = windows.filter { it.isFocused }.singleOrNull() ?: return null
                    return focused.id.takeIf {
                        focused.isActive && focused.type == AccessibilityWindowInfo.TYPE_APPLICATION && it >= 0
                    }
                } finally {
                    windows.forEach(AccessibilityWindowInfo::recycle)
                }
            }

            fun AccessibilityNodeInfo.sameAppWindow(id: Int): Boolean =
                windowId == id && packageName?.toString() == activity.packageName

            fun AccessibilityNodeInfo.isSubjectLabel(): Boolean =
                text?.toString() == "Subject" || contentDescription?.toString() == "Subject"

            fun AccessibilityNodeInfo.clickReady(): Boolean =
                isVisibleToUser && isEnabled && !isSelected &&
                    actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

            fun AccessibilityNodeInfo.fitsLabel(id: Int, bounds: Rect): Boolean {
                val labelBounds = Rect().also(this::getBoundsInScreen)
                return sameAppWindow(id) && isVisibleToUser && isSubjectLabel() &&
                    !labelBounds.isEmpty && bounds.contains(labelBounds)
            }

            data class NativeEntry(val node: AccessibilityNodeInfo, val parent: Int)
            data class SubjectTarget(
                val providerNode: AccessibilityNodeInfo,
                val bounds: Rect,
                val entries: List<NativeEntry>,
                val target: Int,
                val label: Int
            ) {
                fun recycle() {
                    entries.forEach { it.node.recycle() }
                    providerNode.recycle()
                }
            }

            var setupStage = "not yet observing the accessibility service"
            fun requireJoinTime(deadline: Long) {
                if (SystemClock.elapsedRealtime() >= deadline) {
                    throw AssertionError("Subject accessibility deadline expired before ACTION_CLICK at: $setupStage")
                }
            }

            fun findSubjectTarget(deadline: Long): SubjectTarget? {
                requireJoinTime(deadline)
                setupStage = "no unique active focused app window on the default display"
                val id = focusedAppWindowId() ?: return null
                requireJoinTime(deadline)
                setupStage = "attached focused decor has no matching accessibility window ID"
                val decorId = focusedDecorAccessibilityId()
                requireJoinTime(deadline)
                if (decorId != id) return null
                setupStage = "service root does not resolve to the focused app window"
                val root = automation.rootInActiveWindow ?: return null
                val entries = mutableListOf(NativeEntry(root, parent = -1))
                var providerNode: AccessibilityNodeInfo? = null
                var accepted = false
                try {
                    requireJoinTime(deadline)
                    val freshRoot = root.refresh()
                    requireJoinTime(deadline)
                    if (!freshRoot || !root.sameAppWindow(id)) return null
                    setupStage = "local Subject provider is unresolved or has a different window ID"
                    val local = rule.runOnUiThread {
                        if (!hasAttachedFocus()) return@runOnUiThread null
                        val host = composeHosts(decor).singleOrNull() ?: return@runOnUiThread null
                        if (!host.isAttachedToWindow || host.rootView !== decor || host.windowToken !== windowToken ||
                            !host.matrix.isIdentity) return@runOnUiThread null
                        val screen = IntArray(2).also(host::getLocationOnScreen)
                        val bounds = Rect(subjectTarget.left.roundToInt() + screen[0],
                            subjectTarget.top.roundToInt() + screen[1], subjectTarget.right.roundToInt() + screen[0],
                            subjectTarget.bottom.roundToInt() + screen[1])
                        host.accessibilityNodeProvider?.createAccessibilityNodeInfo(subjectNode.id)?.let { it to bounds }
                    } ?: return null
                    val (expected, bounds) = local
                    providerNode = expected
                    requireJoinTime(deadline)
                    if (!expected.sameAppWindow(id)) return null
                    setupStage = "local Subject bounds do not match the fully reachable measured target"
                    if (bounds.isEmpty || bounds.width() + 1 < minimum || bounds.height() + 1 < minimum ||
                        Rect().also(expected::getBoundsInScreen) != bounds) return null

                    setupStage = "active app accessibility tree is incomplete or contains duplicate identities"
                    var index = 0
                    while (index < entries.size) {
                        requireJoinTime(deadline)
                        val parent = entries[index].node
                        for (childIndex in 0 until parent.childCount) {
                            requireJoinTime(deadline)
                            val child = parent.getChild(childIndex) ?: return null
                            if (entries.any { it.node == child }) {
                                child.recycle()
                                return null
                            }
                            entries += NativeEntry(child, parent = index)
                            requireJoinTime(deadline)
                        }
                        index++
                    }
                    setupStage = "no unique measured actionable native node matching the local Subject identity"
                    val candidate = entries.indices.filter { i ->
                        val node = entries[i].node
                        node.sameAppWindow(id) && node.clickReady() && Rect().also(node::getBoundsInScreen) == bounds
                    }.singleOrNull() ?: return null
                    if (entries[candidate].node != expected) return null

                    setupStage = "no unique visible Subject label owned by the measured native action"
                    val label = entries.indices.filter {
                        entries[it].node.isVisibleToUser && entries[it].node.isSubjectLabel()
                    }.singleOrNull() ?: return null
                    if (!entries[label].node.fitsLabel(id, bounds)) return null
                    var ancestor = label
                    while (ancestor >= 0 && ancestor != candidate) ancestor = entries[ancestor].parent
                    if (ancestor != candidate) return null
                    requireJoinTime(deadline)
                    val found = SubjectTarget(expected, bounds, entries, candidate, label)
                    accepted = true
                    return found
                } finally {
                    if (!accepted) {
                        entries.forEach { it.node.recycle() }
                        providerNode?.recycle()
                    }
                }
            }

            val joinMillis = 5_000L
            val joinDeadline = SystemClock.elapsedRealtime() + joinMillis
            val serviceInfo = automation.serviceInfo
            requireJoinTime(joinDeadline)
            val service = requireNotNull(serviceInfo) { "Android accessibility service is unavailable" }
            val originalFlags = service.flags
            val interactiveFlags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            var found: SubjectTarget? = null
            var primary: Throwable? = null
            try {
                service.flags = interactiveFlags
                automation.serviceInfo = service
                requireJoinTime(joinDeadline)
                rule.waitUntil("joined default-display Pro window and measured Android Subject target", joinMillis) {
                    found = findSubjectTarget(joinDeadline)
                    requireJoinTime(joinDeadline)
                    found != null
                }
                requireJoinTime(joinDeadline)
                val joined = requireNotNull(found)
                val expected = joined.providerNode
                val id = expected.windowId
                val target = joined.entries[joined.target].node
                val label = joined.entries[joined.label].node
                setupStage = "mounted Subject measurement or Effects custody changed before refresh"
                val currentSubject = subject.fetchSemanticsNode()
                requireJoinTime(joinDeadline)
                val currentViewport = strip.fetchSemanticsNode().boundsInRoot
                requireJoinTime(joinDeadline)
                check(currentSubject.id == subjectNode.id &&
                    currentSubject.touchBoundsInRoot.intersect(currentViewport) == subjectTarget) {
                        "The mounted Subject target moved before Android activation"
                    }
                checkSelection("Effects")
                requireJoinTime(joinDeadline)
                requireSameFocusedWindow()
                requireJoinTime(joinDeadline)
                setupStage = "fresh Android Subject action node or measured bounds changed"
                val freshTarget = target.refresh()
                requireJoinTime(joinDeadline)
                check(freshTarget && target == expected && target.sameAppWindow(id) && target.clickReady() &&
                    Rect().also(target::getBoundsInScreen) == joined.bounds)
                setupStage = "fresh Subject label is unresolved or no longer owned by the action node"
                if (label != target) {
                    val freshLabel = label.refresh()
                    requireJoinTime(joinDeadline)
                    check(freshLabel)
                }
                check(label.fitsLabel(id, joined.bounds))
                var member = joined.label
                while (member != joined.target) {
                    requireJoinTime(joinDeadline)
                    val parentIndex = joined.entries[member].parent
                    check(parentIndex >= 0)
                    val actualParent = joined.entries[member].node.parent
                    try {
                        requireJoinTime(joinDeadline)
                        check(actualParent != null && actualParent == joined.entries[parentIndex].node &&
                            actualParent.sameAppWindow(id))
                    } finally {
                        actualParent?.recycle()
                    }
                    member = parentIndex
                }

                setupStage = "joined Pro window or owner changed before native dispatch"
                val focusedId = focusedAppWindowId()
                requireJoinTime(joinDeadline)
                val currentDecorId = focusedDecorAccessibilityId()
                requireJoinTime(joinDeadline)
                check(focusedId == id && currentDecorId == id)
                val activeRoot = automation.rootInActiveWindow
                try {
                    requireJoinTime(joinDeadline)
                    check(activeRoot != null && activeRoot.sameAppWindow(id))
                } finally {
                    activeRoot?.recycle()
                }
                requireSameFocusedWindow()
                setupStage = "Android rejected the one Subject ACTION_CLICK"
                requireJoinTime(joinDeadline)
                assertTrue("One Android ACTION_CLICK activated Subject",
                    target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            } catch (failure: Throwable) {
                primary = failure
                failure.addSuppressed(AssertionError("Subject accessibility stage: $setupStage"))
                throw failure
            } finally {
                found?.recycle()
                if (interactiveFlags != originalFlags) {
                    try {
                        service.flags = originalFlags
                        automation.serviceInfo = service
                    } catch (cleanup: Throwable) {
                        val first = primary ?: throw cleanup
                        if (cleanup !== first) first.addSuppressed(cleanup)
                    }
                }
            }

            checkSelection("Subject")
            requireSameFocusedWindow()
            rule.onNodeWithTag("pro-subject-panel").assertExists()
            rule.onNodeWithTag("pro-subject-status").performScrollTo().assertIsDisplayed()
                .assertTextEquals("Select an image layer to cut out its subject.")
            assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun defaultPopulatedStripEntersLayersWithTabThenActivatesSelect() {
        rule.runOnIdle { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil("current Pro activity reached landscape", 5_000) {
            rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        val initial = fixture()
        val history = ProHistory(
            undo = listOf(ProHistoryEntry(initial.copy(background = ProBackground.BLACK), selectedLayer = 1)),
            redo = listOf(ProHistoryEntry(initial.copy(background = ProBackground.TRANSPARENT), selectedLayer = 1))
        )
        val (document, session) = mount(initial, narrow = true, startingSession = ProWorkspaceSession(
            documentEstablished = true, selectedLayer = 1, entryDocument = initial, resetDocument = initial,
            history = history
        ))
        val activity = rule.activity
        val decor = rule.runOnUiThread { activity.window.decorView }
        fun currentWindowFocused(): Boolean = rule.runOnUiThread {
            !activity.isDestroyed && decor.isAttachedToWindow && decor.hasWindowFocus()
        }
        rule.waitUntil("current Pro activity window is attached and focused", 5_000) {
            currentWindowFocused()
        }

        val stripTag = "pro-tool-strip"
        val layersTag = "pro-tool-layers"
        val selectTag = "pro-tool-select"
        val strip = rule.onNodeWithTag(stripTag)
        val layers = rule.onNodeWithTag(layersTag)
        val select = rule.onNodeWithTag(selectTag)
        val tabs = hasAnyAncestor(hasTestTag(stripTag)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val focusedTabs = tabs and isFocused()
        val savedSelections = rule.onNode(
            hasTestTag("pro-saved-selections") and hasAnyAncestor(hasTestTag("pro-active-deck"))
        )
        val minimum = 48 * activity.resources.displayMetrics.density

        fun fullyReachable(tag: String): Boolean {
            val viewport = rule.onAllNodesWithTag(stripTag).fetchSemanticsNodes().singleOrNull() ?: return false
            val tab = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull() ?: return false
            val bounds = tab.boundsInRoot.intersect(tab.touchBoundsInRoot).intersect(viewport.boundsInRoot)
            return bounds.width + 1 >= maxOf(minimum, tab.size.width.toFloat()) &&
                bounds.height + 1 >= maxOf(minimum, tab.size.height.toFloat())
        }
        rule.waitUntil("fully reachable default Layers in the mounted Pro strip", 5_000) {
            fullyReachable(layersTag)
        }
        strip.assertIsDisplayed()
        assertEquals(LayoutDirection.Ltr, strip.fetchSemanticsNode().layoutInfo.layoutDirection)
        layers.assertIsSelected().assertIsEnabled()
        savedSelections.assertDoesNotExist()

        val (baselineDocument, baseline) = rule.runOnIdle { document.value to session.value }
        assertEquals(initial, baselineDocument)
        assertEquals(1, baseline.selectedLayer)
        assertEquals(history, baseline.history)
        fun assertCustody() = rule.runOnIdle {
            assertEquals(baselineDocument, document.value)
            assertEquals(baseline.selectedLayer, session.value.selectedLayer)
            assertEquals(baseline.ownerId, session.value.ownerId)
            assertEquals(baseline.saveTarget, session.value.saveTarget)
            assertEquals(baseline.contentRevision, session.value.contentRevision)
            assertEquals(baseline.sourceRevision, session.value.sourceRevision)
            assertEquals(baseline.history, session.value.history)
        }
        fun assertOneSelectionAndDeck() {
            rule.onAllNodes(tabs and isSelected()).assertCountEquals(1)
            rule.onAllNodesWithTag("pro-active-deck").assertCountEquals(1)
            rule.onAllNodes(isDialog()).assertCountEquals(0)
            assertCustody()
        }
        fun inTouchMode(): Boolean = rule.runOnUiThread { decor.isInTouchMode }
        fun observeFocus(): String {
            val focus = rule.onAllNodes(isFocused()).fetchSemanticsNodes().joinToString { node ->
                val label = node.config.getOrNull(SemanticsProperties.TestTag)
                    ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                    ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                    ?: "unlabeled"
                "${node.id} $label"
            }
            return "touchMode=${inTouchMode()}, focus=[$focus]"
        }

        assertOneSelectionAndDeck()
        val initialFocus = observeFocus()
        assertTrue(
            "The guest focused a strip tab on mount before any Tab input. $initialFocus",
            rule.onAllNodes(focusedTabs).fetchSemanticsNodes().isEmpty()
        )
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val trace = ArrayDeque<String>()
        val deadline = SystemClock.uptimeMillis() + 8_000
        var presses = 0
        while (rule.onAllNodes(focusedTabs).fetchSemanticsNodes().isEmpty() &&
            SystemClock.uptimeMillis() < deadline
        ) {
            assertTrue("Pro lost window focus during Tab traversal. Started $initialFocus, recent $trace",
                currentWindowFocused())
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
            rule.waitForIdle()
            presses++
            if (trace.size == 16) trace.removeFirst()
            trace.addLast("$presses ${observeFocus()}")
            layers.assertIsSelected()
            assertOneSelectionAndDeck()
        }
        assertEquals(
            "Native Tab never entered exactly one strip tab. Started $initialFocus, recent $trace",
            1, rule.onAllNodes(focusedTabs).fetchSemanticsNodes().size
        )
        assertFalse("The strip still reports touch mode after native Tab. Recent $trace", inTouchMode())
        assertTrue(currentWindowFocused())
        assertTrue("The first strip focus must land on the fully reachable Layers tab", fullyReachable(layersTag))
        assertTrue(
            "Expected first native strip entry on Layers. Started $initialFocus, recent $trace",
            rule.onAllNodes(focusedTabs and hasTestTag(layersTag)).fetchSemanticsNodes().size == 1
        )
        layers.assertIsFocused().assertIsSelected()
        assertOneSelectionAndDeck()
        Log.i("GzProTabEntry", "Entered Layers after $presses native Tab presses. Started $initialFocus, recent $trace")

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        rule.waitUntil("next native Tab focuses fully reachable Select", 5_000) {
            fullyReachable(selectTag) &&
                rule.onAllNodes(focusedTabs and hasTestTag(selectTag)).fetchSemanticsNodes().size == 1
        }
        rule.onAllNodes(focusedTabs).assertCountEquals(1)
        select.assertIsFocused().assertIsNotSelected()
        layers.assertIsSelected()
        savedSelections.assertDoesNotExist()
        assertOneSelectionAndDeck()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        select.assertIsFocused().assertIsSelected()
        layers.assertIsNotSelected()
        savedSelections.assertIsDisplayed().assertIsEnabled().assertTextEquals("Saved selections")
        assertOneSelectionAndDeck()
    }

    @Test fun compactPopulatedStripReachesAndReturnsFromSubjectWithKeyboard() {
        rule.runOnIdle { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil(5_000) {
            rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        val initial = fixture()
        val history = ProHistory(
            undo = listOf(ProHistoryEntry(initial.copy(background = ProBackground.BLACK), selectedLayer = 1)),
            redo = listOf(ProHistoryEntry(initial.copy(background = ProBackground.TRANSPARENT), selectedLayer = 1))
        )
        val (document, session) = mount(initial, narrow = true, startingSession = ProWorkspaceSession(
            documentEstablished = true, selectedLayer = 1, section = ProSection.PIXEL,
            entryDocument = initial, resetDocument = initial, history = history, panelExpanded = true
        ))
        val stripTag = "pro-tool-strip"
        val effectsTag = "pro-tool-pixel"
        val subjectTag = "pro-tool-subject"
        val strip = rule.onNodeWithTag(stripTag).assertIsDisplayed()
        val effects = rule.onNodeWithTag(effectsTag)
        val subject = rule.onNodeWithTag(subjectTag)
        val tabs = hasAnyAncestor(hasTestTag(stripTag)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val activity = rule.activity
        val density = activity.resources.displayMetrics.density
        val minimum = 48 * density

        fun visibleBounds(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()
            ?.let { node ->
                node.boundsInRoot.intersect(node.touchBoundsInRoot).intersect(strip.fetchSemanticsNode().boundsInRoot)
            }

        fun fullyReachable(tag: String): Boolean {
            val node = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull() ?: return false
            val bounds = visibleBounds(tag) ?: return false
            return bounds.width + 1 >= maxOf(minimum, node.size.width.toFloat()) &&
                bounds.height + 1 >= maxOf(minimum, node.size.height.toFloat())
        }

        fun isClippedSubject(width: Float, height: Float): Boolean =
            width > 0f && width < minimum && height > 0f

        fun assertClippedSubject(phase: String) {
            val bounds = visibleBounds(subjectTag)
            assertTrue("Expected one positively visible, clipped Subject $phase, bounds=$bounds",
                bounds != null && isClippedSubject(bounds.width, bounds.height))
            assertTrue("Effects must be fully reachable $phase", fullyReachable(effectsTag))
        }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        rule.waitUntil(5_000) {
            rule.runOnUiThread { activity.hasWindowFocus() } && fullyReachable(effectsTag)
        }
        effects.assertIsSelected()
        assertEquals("This directional-key fixture requires a left-to-right strip",
            LayoutDirection.Ltr, strip.fetchSemanticsNode().layoutInfo.layoutDirection)
        val (baselineDocument, baseline) = rule.runOnIdle { document.value to session.value }
        assertEquals(initial, baselineDocument)
        assertEquals(1, baseline.selectedLayer)
        assertEquals(history, baseline.history)

        fun assertCustody() = rule.runOnIdle {
            assertEquals(baselineDocument, document.value)
            assertEquals(baseline.selectedLayer, session.value.selectedLayer)
            assertEquals(baseline.ownerId, session.value.ownerId)
            assertEquals(baseline.saveTarget, session.value.saveTarget)
            assertEquals(baseline.contentRevision, session.value.contentRevision)
            assertEquals(baseline.sourceRevision, session.value.sourceRevision)
            assertEquals(baseline.history, session.value.history)
        }

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        // Put the currently selected tab near the trailing edge using the real LazyRow scroll action.
        // The 24 dp inset leaves less than a full Subject target beyond Effects.
        val effectsNode = effects.fetchSemanticsNode()
        val stripBounds = strip.fetchSemanticsNode().boundsInRoot
        val effectsRight = effectsNode.positionInRoot.x + effectsNode.size.width
        val desiredRight = stripBounds.right - 24 * density
        strip.performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
            assertTrue(scroll(effectsRight - desiredRight, 0f))
        }
        rule.waitUntil("reachable Effects and one positively visible, clipped Subject", 5_000) {
            fullyReachable(effectsTag) &&
                visibleBounds(subjectTag)?.let { isClippedSubject(it.width, it.height) } == true
        }
        assertClippedSubject("before Effects receives focus")
        effects.requestFocus().assertIsFocused().assertIsSelected()
        assertClippedSubject("after Effects receives focus")
        assertCustody()

        fun assertSelection() {
            rule.onAllNodes(tabs and isFocused()).assertCountEquals(1)
            rule.onAllNodes(tabs and isSelected()).assertCountEquals(1)
            rule.onAllNodesWithTag("pro-active-deck").assertCountEquals(1)
            rule.onAllNodes(isDialog()).assertCountEquals(0)
            assertCustody()
        }

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.waitUntil(5_000) { fullyReachable(subjectTag) }
        subject.assertIsFocused().assertIsNotSelected()
        effects.assertIsSelected()
        rule.onNodeWithTag("pro-subject-panel").assertDoesNotExist()
        assertSelection()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        subject.assertIsFocused().assertIsSelected()
        assertSelection()
        rule.onNodeWithTag("pro-subject-status").performScrollTo().assertIsDisplayed()
            .assertTextEquals("Select an image layer to cut out its subject.")
        assertSelection()
        subject.assertIsFocused().assertIsSelected()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        effects.assertIsFocused().assertIsNotSelected()
        assertTrue("Returning focus must keep Effects reachable", fullyReachable(effectsTag))
        subject.assertIsSelected()
        assertSelection()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        effects.assertIsFocused().assertIsSelected()
        rule.onNodeWithTag("pro-subject-panel").assertDoesNotExist()
        rule.onNodeWithTag("pro-ordered-effects-open").performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertSelection()
    }

    @Test fun activeProDeckAndInlineRowsRemainReachableInNarrowLargeTextLandscape() {
        rule.runOnIdle { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil(5_000) {
            rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        val initial = fixture()
        val (document, session) = mount(initial, narrow = true)
        val density = rule.activity.resources.displayMetrics.density
        val tools = rule.onNodeWithTag("workspace-tools")
        val start = tools.fetchSemanticsNode().boundsInWindow
        tools.performTouchInput { click(center) }
        val row = rule.onNodeWithTag("pro-layer-1").performScrollTo()
        screenshot("pro-inline-landscape-layers.png")
        val rowBounds = row.fetchSemanticsNode().boundsInWindow
        val visibility = rule.onNodeWithTag("pro-layer-visibility-1").performScrollTo()
        val visibilityBounds = visibility.fetchSemanticsNode().boundsInWindow
        val minimum = 48 * density
        val deckBounds = rule.onNodeWithTag("pro-active-deck").fetchSemanticsNode().boundsInWindow
        assertTrue("Layer row $rowBounds in deck $deckBounds: minimum $minimum px",
            rowBounds.width + 1 >= minimum && rowBounds.height + 1 >= minimum)
        assertTrue("Visibility $visibilityBounds in deck $deckBounds: minimum $minimum px",
            visibilityBounds.width + 1 >= minimum && visibilityBounds.height + 1 >= minimum)
        assertFalse(rowBounds.overlaps(visibilityBounds))
        row.performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
        row.assertIsSelected()
        rule.openProTool("Canvas")
        val canvasTool = rule.onNodeWithTag("pro-tool-canvas")
        canvasTool.assertIsSelected().assertIsDisplayed()
        assertTrue(canvasTool.fetchSemanticsNode().boundsInWindow.height + 1 >= 48 * density)
        rule.onNodeWithTag("pro-active-deck").performTouchInput { swipeUp() }
        rule.onNodeWithTag("pro-canvas-backgrounds").performScrollTo()
        rule.onNodeWithText("Black", substring = false).assertIsDisplayed().performTouchInput { click(center) }
        assertEquals(ProBackground.BLACK, rule.runOnIdle { document.value.background })
        assertEquals(1, rule.runOnIdle { session.value.history.undo.size })
        rule.onNodeWithTag("pro-canvas").assertIsDisplayed()
        val toggle = rule.onNodeWithContentDescription("Collapse tools")
        toggle.assertIsDisplayed()
        assertTrue(toggle.fetchSemanticsNode().boundsInWindow.height + 1 >= 48 * density)
        screenshot("pro-inline-landscape-large-text.png")
        assertTrue(start.height + 1 >= 48 * density)
        assertEquals(start, tools.fetchSemanticsNode().boundsInWindow)
    }
}

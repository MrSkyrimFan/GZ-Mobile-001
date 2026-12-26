package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect as ScreenRect
import android.os.IBinder
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.*
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.ParagraphIntrinsics
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageHistory
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageSection
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import com.greenezone.gzphotoeditor.ui.FrameControl
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageHeaderInsetsTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun emptyAndPopulatedCollageKeepOptionsOutsideSystemBars() =
        withCollageTestImage(rule.activity) { source ->
            val activity = rule.activity
            val originalRequest = activity.requestedOrientation
            val originalOrientation = activity.resources.configuration.orientation
            val name = "insets-" + System.nanoTime()
            val fixture = CollageDocument(listOf(CollagePhoto(source.toString())))
            assertTrue("Could not seed the named Collage fixture", CollageStore.save(activity, name, fixture))
            try {
                rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
                rule.onNodeWithContentDescription("Choose editing workspace").performClick()
                rule.onNodeWithText("Collage maker", substring = false).performClick()
                rule.onNodeWithText("Combine 1–20 photos and edit each one.").assertIsDisplayed()
                assertHeaderInsideInsets(requireTopInset = true)
                rule.onNodeWithTag("workspace-options").performTouchInput { click() }
                rule.onNodeWithText("Open project…").performClick()
                waitForSavedCollages(name)
                rule.onNodeWithText(name, substring = false).performScrollTo().performClick()
                rule.onNodeWithText("Open", substring = false).performClick()
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithContentDescription("Photo collage preview")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                assertHeaderInsideInsets(requireTopInset = true)

                rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
                rule.onNodeWithContentDescription("Photo collage preview").assertExists()
                assertHeaderInsideInsets(requireTopInset = false)
                rule.onNodeWithTag("workspace-options").performTouchInput { click() }
                rule.onNodeWithText("Open project…").assertIsDisplayed()
                rule.onNodeWithText("Open project…").performClick()
                waitForSavedCollages()
                rule.onNodeWithText("Cancel", substring = false).performClick()
            } finally {
                CollageStore.delete(activity, name)
                val restore = if (originalOrientation == Configuration.ORIENTATION_LANDSCAPE)
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                rotate(restore, originalOrientation)
                rule.runOnIdle { activity.requestedOrientation = originalRequest }
            }
        }

    @Test fun populatedCollageKeepsEditableControlsReachableWithLargeText() =
        withCollageTestImage(rule.activity) { source ->
            val activity = rule.activity
            val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-compact-").toFile()
            val mounted = mutableStateOf(true)
            Closeable {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
                check(folder.deleteRecursively())
            }.use {
                val storage = object : ContextWrapper(activity) { override fun getFilesDir(): File = folder }
                val original = requireNotNull(activity.contentResolver.openInputStream(source)).use { it.readBytes() }
                val identity = ProMaskSourceRef(
                    NamedProjectIdentity.version(original), original.size.toLong(), ProPixelSize(32, 32))
                val initial = CollageDocument(List(2) {
                    CollagePhoto(source.toString(), sourceIdentity = identity)
                })
                val selectedTileId = initial.photos[1].id
                assertTrue("The duplicate original must retain two tile owners", initial.photos[0].id != selectedTileId)
                val initialSession = CollageWorkspaceSession(entryDocument = initial)
                val document = mutableStateOf(initial)
                val session = mutableStateOf(initialSession)
                var mountedFontScale = 0f
                rule.runOnIdle {
                    activity.setContent {
                        if (mounted.value) {
                            val density = LocalDensity.current
                            CompositionLocalProvider(LocalContext provides storage,
                                LocalDensity provides Density(density.density, fontScale = 2f)) {
                                val currentFontScale = LocalDensity.current.fontScale
                                SideEffect { mountedFontScale = currentFontScale }
                                MaterialTheme(colorScheme = darkColorScheme()) {
                                    Box(Modifier.requiredSize(320.dp, 360.dp).testTag("compact-collage")) {
                                        CollageWorkspaceScreenContent(document.value, { document.value = it }, {}, {},
                                            session.value, { session.value = it })
                                    }
                                }
                            }
                        }
                    }
                }
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
                }
                val density = activity.resources.displayMetrics.density
                val viewport = rule.onNodeWithTag("compact-collage").fetchSemanticsNode().boundsInRoot
                assertEquals(320f * density, viewport.width, 1f)
                assertEquals(360f * density, viewport.height, 1f)
                assertEquals("Mounted font scale", 2f, rule.runOnIdle { mountedFontScale }, 0f)
                val minTarget = 48f * density
                fun target(node: SemanticsNodeInteraction) = node.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().boundsInRoot.also { bounds ->
                        assertTrue("Expected a 48dp target within the viewport, found $bounds",
                            bounds.width + 1f >= minTarget && bounds.height + 1f >= minTarget &&
                                bounds.left >= viewport.left - 1f && bounds.right <= viewport.right + 1f &&
                                bounds.top >= viewport.top - 1f && bounds.bottom <= viewport.bottom + 1f)
                    }

                val options = rule.onNodeWithTag("workspace-options")
                val tools = rule.onNodeWithTag("workspace-tools")
                assertFalse(target(options).overlaps(target(tools)))
                val sections = rule.onNodeWithTag("collage-sections").performScrollTo()
                // Scroll the dock vertically and the section strip horizontally before touching Photos.
                sections.performScrollToIndex(CollageSection.TILES.ordinal)
                val photos = rule.onNode(hasText("Photos", substring = false) and
                    hasAnyAncestor(hasTestTag("collage-sections")))
                target(photos)
                photos.performTouchInput { click(center) }.assertIsSelected()
                val photoList = rule.onNodeWithTag("collage-photos").performScrollTo()
                val second = rule.onNodeWithText("Photo 2", substring = false)
                target(second)
                second.performTouchInput { click(center) }.assertIsSelected()
                rule.onNodeWithTag("collage-tile-actions").performScrollTo()
                val edit = target(rule.onNodeWithText("Edit selected", substring = false))
                val header = rule.onNodeWithTag("workspace-header").fetchSemanticsNode().boundsInRoot
                val dock = rule.onNodeWithTag("collage-controls-dock").fetchSemanticsNode().boundsInRoot
                assertFalse("The Photos dock must clear the header: $dock and $header", dock.overlaps(header))
                assertFalse(target(options).overlaps(edit))
                assertFalse(target(options).overlaps(dock))
                target(tools)
                options.performTouchInput { click(center) }
                val openProject = "workspace-command-open_project"
                rule.waitUntil(5_000) {
                    rule.onAllNodesWithTag(openProject).fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithTag(openProject).performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                waitForSavedCollages()
                rule.onNodeWithText("Cancel", substring = false).assertIsDisplayed().performTouchInput { click(center) }
                photoList.performScrollTo()
                target(second)
                second.assertIsSelected()
                assertEquals(initial, rule.runOnIdle { document.value })
                assertTrue(original.contentEquals(requireNotNull(activity.contentResolver.openInputStream(source)).use {
                    it.readBytes()
                }))

                val actions = rule.onNodeWithTag("collage-tile-actions")
                val removeLabel = hasText("Remove photo", substring = false)
                val removeMatcher = removeLabel and hasClickAction() and hasAnyAncestor(hasTestTag("collage-tile-actions"))
                fun revealRemovePhoto(): SemanticsNodeInteraction {
                    actions.performScrollTo().performScrollToNode(removeLabel)
                    val remove = rule.onNode(removeMatcher).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    rule.onAllNodes(removeMatcher).assertCountEquals(1)
                    val node = remove.fetchSemanticsNode()
                    val row = actions.fetchSemanticsNode()
                    val scrollDock = rule.onNodeWithTag("collage-controls-dock").fetchSemanticsNode()
                    assertTrue(SemanticsProperties.HorizontalScrollAxisRange in row.config)
                    assertTrue(SemanticsProperties.VerticalScrollAxisRange in scrollDock.config)
                    val position = node.positionInRoot
                    val measured = Rect(position.x, position.y,
                        position.x + node.size.width, position.y + node.size.height)
                    val clipped = node.boundsInRoot
                    val touch = node.touchBoundsInRoot
                    val reachable = measured.intersect(clipped).intersect(touch)
                        .intersect(row.boundsInRoot).intersect(scrollDock.boundsInRoot).intersect(viewport)
                    assertTrue("Remove photo needs 48dp inside both scrolling ancestors. " +
                        "measured=$measured clipped=$clipped touch=$touch reachable=$reachable " +
                        "row=${row.boundsInRoot} dock=${scrollDock.boundsInRoot}",
                        reachable.width + 1f >= minTarget && reachable.height + 1f >= minTarget &&
                            reachable.contains(clipped.center))
                    Log.i("GzCompactCollageRemove", "Remove photo effective touch bounds=$reachable at density=$density")
                    return remove
                }

                fun awaitParent(label: String, expectedDocument: CollageDocument, expectedSession: CollageWorkspaceSession) {
                    val expected = CollageRootRecoveryStore.Draft(expectedDocument, expectedSession)
                    rule.waitUntil(label, 30_000) { CollageRootRecoveryStore.read(storage).draft == expected }
                    val acknowledged = CollageRootRecoveryStore.read(storage)
                    assertNotNull("$label version", acknowledged.version)
                    assertEquals(label, expected, acknowledged.draft)
                    assertEquals(label, expectedDocument, rule.runOnIdle { document.value })
                }

                val remaining = initial.copy(photos = listOf(initial.photos[0]))
                fun verifyRemovalAndUndo(phase: String, revision: Long): CollageWorkspaceSession {
                    val removed = initialSession.copy(section = CollageSection.TILES, contentRevision = revision,
                        history = CollageHistory(undo = listOf(initial)), tileRevisions = mapOf(selectedTileId to revision))
                    awaitParent("$phase removes only Photo 2", remaining, removed)
                    rule.onNodeWithContentDescription("Undo", substring = false).performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    val undone = removed.copy(contentRevision = revision + 1,
                        history = CollageHistory(redo = listOf(remaining)),
                        tileRevisions = mapOf(selectedTileId to revision + 1))
                    awaitParent("$phase one Undo restores both photos", initial, undone)
                    rule.onNodeWithContentDescription("Undo", substring = false).assertIsNotEnabled()
                    return undone
                }

                revealRemovePhoto().performTouchInput { click(center) }
                val afterTouchUndo = verifyRemovalAndUndo("Physical Remove photo", 1L)
                photoList.performScrollTo()
                target(second)
                second.performTouchInput { click(center) }.assertIsSelected()

                val collapse = rule.onNodeWithContentDescription("Collapse tools", substring = false)
                target(collapse)
                collapse.performTouchInput { click(center) }
                actions.assertDoesNotExist()
                rule.onAllNodes(removeMatcher).assertCountEquals(0)
                val selected = afterTouchUndo.copy(selectedPhoto = 1)
                awaitParent("Collapsed tools keep selected Photo 2 and its history",
                    initial, selected.copy(toolsExpanded = false))

                target(tools)
                tools.performTouchInput { click(center) }
                rule.onNode(hasText("Photos", substring = false) and hasClickAction()).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                photoList.performScrollTo()
                target(second)
                second.assertIsSelected()
                awaitParent("Tools Photos reopens the same selected photo", initial, selected)
                revealRemovePhoto().performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
                val afterComposeUndo = verifyRemovalAndUndo("Accessible Remove photo", 3L)

                photoList.performScrollTo()
                target(second)
                second.performTouchInput { click(center) }.assertIsSelected()
                awaitParent("Photo 2 is selected before Android Remove photo", initial,
                    afterComposeUndo.copy(selectedPhoto = 1))
                revealRemovePhoto()

                val instrumentation = InstrumentationRegistry.getInstrumentation()
                val automation = instrumentation.uiAutomation
                val appPackage = instrumentation.targetContext.packageName
                val actionClick = android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
                val exactRemoveLabel = "Remove photo"
                rule.waitUntil("Android exposes the enabled Remove photo action for Photo 2", 5_000) {
                    val root = automation.rootInActiveWindow ?: return@waitUntil false
                    val nodes = mutableListOf(root to (null as android.view.accessibility.AccessibilityNodeInfo?))
                    try {
                        val activeWindowId = root.windowId
                        val bounds = android.graphics.Rect()
                        fun isInActiveAppWindow(node: android.view.accessibility.AccessibilityNodeInfo) =
                            node.windowId == activeWindowId && node.packageName?.toString() == appPackage

                        if (!isInActiveAppWindow(root)) return@waitUntil false

                        fun isVisibleAndEnabled(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
                            node.getBoundsInScreen(bounds)
                            return isInActiveAppWindow(node) && node.isVisibleToUser &&
                                node.isEnabled && !bounds.isEmpty
                        }

                        fun hasRemoveLabel(node: android.view.accessibility.AccessibilityNodeInfo) =
                            node.text?.toString() == exactRemoveLabel ||
                                node.contentDescription?.toString() == exactRemoveLabel

                        fun supportsClick(node: android.view.accessibility.AccessibilityNodeInfo) =
                            isVisibleAndEnabled(node) && node.actionList.any { it.id == actionClick }

                        val targets = linkedMapOf<android.view.accessibility.AccessibilityNodeInfo,
                            android.view.accessibility.AccessibilityNodeInfo>()
                        var index = 0
                        while (index < nodes.size) {
                            val (node, clickableParent) = nodes[index++]
                            if (!isInActiveAppWindow(node)) continue
                            // Android may expose the label on a child and the click on its row.
                            val action = if (node != root && supportsClick(node)) node else clickableParent
                            if (action != null && isVisibleAndEnabled(node) && hasRemoveLabel(node)) {
                                targets.getOrPut(action) { node }
                            }
                            for (childIndex in 0 until node.childCount) {
                                node.getChild(childIndex)?.let { nodes.add(it to action) }
                            }
                        }

                        assertTrue("Multiple Android Remove photo action targets: ${targets.size}", targets.size <= 1)
                        val (action, label) = targets.entries.singleOrNull() ?: return@waitUntil false
                        assertTrue("Android Remove photo label became stale",
                            label.refresh() && isVisibleAndEnabled(label) && hasRemoveLabel(label))
                        assertTrue("Android Remove photo action target became stale or disabled",
                            (action === label || action.refresh()) && supportsClick(action))
                        assertTrue("Android rejected ACTION_CLICK on Remove photo", action.performAction(actionClick))
                        true
                    } finally {
                        @Suppress("DEPRECATION")
                        nodes.forEach { (node, _) -> node.recycle() }
                    }
                }

                verifyRemovalAndUndo("Android ACTION_CLICK Remove photo", 5L)
                assertArrayEquals(original, requireNotNull(activity.contentResolver.openInputStream(source)).use { it.readBytes() })
            }
        }

    @Test fun compactParentOutsideMarginBackCancelsHeldDragWithoutAnotherEdit() =
        withCollageTestImage(rule.activity) { source ->
            val activity = rule.activity
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val resolver = activity.contentResolver
            val original = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val sourceIdentity = ProMaskSourceRef(
                NamedProjectIdentity.version(original), original.size.toLong(), ProPixelSize(32, 32))
            val initial = CollageDocument(List(2) {
                CollagePhoto(source.toString(), sourceIdentity = sourceIdentity)
            })
            val selectedTile = initial.photos[1]
            check(initial.photos[0].id != selectedTile.id)
            val initialSession = CollageWorkspaceSession(entryDocument = initial)
            val document = mutableStateOf(initial)
            val session = mutableStateOf(initialSession)
            val mounted = mutableStateOf(true)
            var fontScale = 0f
            var departures = 0
            var pointerDown = false
            val hostTag = "compact-collage-margin"
            val density = activity.resources.displayMetrics.density
            val minimumTouch = 48f * density
            val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-margin-back-").toFile()
            Closeable { check(folder.deleteRecursively()) }.use {
                val storage = object : ContextWrapper(activity) { override fun getFilesDir(): File = folder }
                val host = rule.onNodeWithTag(hostTag)
                val dock = rule.onNodeWithTag("collage-controls-dock")
                val margin = rule.onNode(hasContentDescription("Adjust Outside margin", substring = false) and
                    hasAnyAncestor(hasTestTag("collage-controls-dock")))

                fun chooseChip(rowTag: String, index: Int, label: String): SemanticsNodeInteraction {
                    rule.onNodeWithTag(rowTag).performScrollTo().performScrollToIndex(index)
                    return rule.onNode(hasText(label, substring = false) and hasClickAction() and
                        hasAnyAncestor(hasTestTag(rowTag))).performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                }

                fun appliedMargin(): Float = margin.fetchSemanticsNode()
                    .config[SemanticsProperties.ProgressBarRangeInfo].current

                fun awaitCheckpoint(
                    label: String,
                    expected: CollageRootRecoveryStore.Draft
                ): CollageRootRecoveryStore.Snapshot {
                    rule.waitUntil(label, 30_000) {
                        val revision = CollageRootRecoveryStore.read(storage).draft?.session?.contentRevision
                        revision != null && revision >= expected.session.contentRevision
                    }
                    val acknowledged = CollageRootRecoveryStore.read(storage)
                    assertNotNull("$label version", acknowledged.version)
                    assertEquals(label, expected, acknowledged.draft)
                    return acknowledged
                }

                Closeable {
                    try {
                        if (pointerDown) host.performTouchInput { cancel() }
                    } finally {
                        rule.runOnIdle { mounted.value = false }
                        rule.waitForIdle()
                    }
                }.use {
                    rule.runOnIdle {
                        activity.setContent {
                            if (mounted.value) {
                                val platformDensity = LocalDensity.current
                                CompositionLocalProvider(LocalContext provides storage,
                                    LocalDensity provides Density(platformDensity.density, fontScale = 2f)) {
                                    val currentFontScale = LocalDensity.current.fontScale
                                    SideEffect { fontScale = currentFontScale }
                                    MaterialTheme(colorScheme = darkColorScheme()) {
                                        Box(Modifier.requiredSize(320.dp, 360.dp).testTag(hostTag)) {
                                            CollageWorkspaceScreenContent(
                                                document.value, { document.value = it }, { departures++ },
                                                {}, session.value, { session.value = it })
                                        }
                                    }
                                }
                            }
                        }
                    }
                    rule.waitUntil("Populated compact Collage preview", 15_000) {
                        rule.onAllNodesWithContentDescription("Photo collage preview")
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    val hostNode = host.fetchSemanticsNode()
                    val viewport = hostNode.boundsInRoot
                    assertEquals("Compact width", 320f * density, viewport.width, 1f)
                    assertEquals("Compact height", 360f * density, viewport.height, 1f)
                    assertEquals("Mounted font scale", 2f, rule.runOnIdle { fontScale }, 0f)

                    chooseChip("collage-sections", CollageSection.TILES.ordinal, "Photos").assertIsSelected()
                    chooseChip("collage-photos", 1, "Photo 2").assertIsSelected()
                    chooseChip("collage-sections", CollageSection.FRAME.ordinal, "Spacing").assertIsSelected()
                    chooseChip("collage-frame-controls", FrameControl.MARGIN.ordinal, "Outside margin")
                        .assertIsSelected()
                    val slider = margin.performScrollTo().assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
                    assertTrue("Outside margin must expose an accessible progress action",
                        SemanticsActions.SetProgress in slider.config)
                    val range = slider.config[SemanticsProperties.ProgressBarRangeInfo]
                    assertEquals(0f..0.10f, range.range)
                    assertEquals(initial.layout.margin, range.current, 0f)

                    val position = slider.positionInRoot
                    val measured = Rect(position.x, position.y,
                        position.x + slider.size.width, position.y + slider.size.height)
                    val dockNode = dock.fetchSemanticsNode()
                    assertTrue(SemanticsProperties.VerticalScrollAxisRange in dockNode.config)
                    val reachable = measured.intersect(slider.boundsInRoot).intersect(slider.touchBoundsInRoot)
                        .intersect(dockNode.boundsInRoot).intersect(viewport)
                    assertTrue("Outside margin needs 48dp of visible touch area. measured=$measured " +
                        "clipped=${slider.boundsInRoot} touch=${slider.touchBoundsInRoot} reachable=$reachable",
                        reachable.width + 1f >= minimumTouch && reachable.height + 1f >= minimumTouch)

                    fun point(xFraction: Float, yFraction: Float): Offset {
                        val inRoot = Offset(measured.left + measured.width * xFraction,
                            measured.top + measured.height * yFraction)
                        assertTrue("Outside margin gesture point $inRoot must be reachable in $reachable",
                            reachable.contains(inRoot))
                        return inRoot - hostNode.positionInRoot
                    }

                    val releaseStart = point(.28f, .25f)
                    val releaseEnd = point(.68f, .25f)
                    host.performTouchInput { swipe(releaseStart, releaseEnd) }
                    val releasedMargin = appliedMargin()
                    assertTrue("Released touch must move Outside margin into the expected part of its range: $releasedMargin",
                        releasedMargin in .055f..0.080f)
                    val edited = initial.copy(layout = initial.layout.copy(margin = releasedMargin))
                    val editedSession = initialSession.copy(selectedPhoto = 1, section = CollageSection.FRAME,
                        control = FrameControl.MARGIN, contentRevision = 1L,
                        history = CollageHistory(undo = listOf(initial)))
                    val applied = awaitCheckpoint("Released touch produces one acknowledged edit",
                        CollageRootRecoveryStore.Draft(edited, editedSession))
                    assertEquals(edited, rule.runOnIdle { document.value })
                    assertEquals(selectedTile.id, applied.draft?.document?.photos?.get(1)?.id)
                    Log.i("GzCompactCollageMargin", "released=$releasedMargin viewport=$viewport reachable=$reachable " +
                        "owner=${editedSession.documentId} selected=${selectedTile.id} checkpoint=${applied.version}")

                    val holdStart = point(.68f, .5f)
                    val holdEnd = point(.92f, .5f)
                    val retiredEnd = point(.38f, .5f)
                    pointerDown = true
                    host.performTouchInput {
                        down(holdStart)
                        moveTo(holdEnd)
                    }
                    rule.waitUntil("Held drag changes the mounted margin", 15_000) {
                        appliedMargin() > releasedMargin + .01f
                    }
                    val heldMargin = appliedMargin()
                    assertEquals(edited.copy(layout = edited.layout.copy(margin = heldMargin)),
                        rule.runOnIdle { document.value })
                    assertEquals("Held touch must leave the acknowledged edit intact", applied,
                        CollageRootRecoveryStore.read(storage))
                    Log.i("GzCompactCollageMargin", "held=$heldMargin committed=$releasedMargin " +
                        "checkpoint=${applied.version}")
                    rule.waitUntil("Collage window has focus for Android Back", 15_000) {
                        rule.runOnIdle { activity.window.decorView.hasWindowFocus() }
                    }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    rule.waitUntil("Android Back cancels just the held adjustment", 15_000) {
                        rule.onAllNodesWithText("Unfinished adjustment canceled.", substring = false)
                            .fetchSemanticsNodes().size == 1
                    }
                    rule.onAllNodes(isDialog()).assertCountEquals(0)
                    assertEquals(0, rule.runOnIdle { departures })
                    assertEquals(edited, rule.runOnIdle { document.value })
                    assertEquals(releasedMargin, appliedMargin(), 0f)
                    assertEquals(applied, CollageRootRecoveryStore.read(storage))

                    // Continue the original pointer stream from the same compact root after Back.
                    host.performTouchInput {
                        moveTo(retiredEnd)
                        up()
                    }
                    pointerDown = false
                    assertEquals("The retired pointer must not change the visible margin",
                        releasedMargin, appliedMargin(), 0f)
                    assertEquals(edited, rule.runOnIdle { document.value })
                    assertEquals("Continuing and releasing the retired pointer must leave one exact edit", applied,
                        CollageRootRecoveryStore.read(storage))

                    rule.onNodeWithContentDescription("Undo", substring = false).performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    val undoneSession = editedSession.copy(contentRevision = 2L,
                        history = CollageHistory(redo = listOf(edited)))
                    val undone = awaitCheckpoint("One Undo restores the original layout and retains Photo 2",
                        CollageRootRecoveryStore.Draft(initial, undoneSession))
                    assertEquals(initial, rule.runOnIdle { document.value })
                    assertArrayEquals(original, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
                    Log.i("GzCompactCollageMargin", "backRestored=$releasedMargin oldPointerReleased=$releasedMargin " +
                        "undoRestored=${initial.layout.margin} checkpoint=${undone.version}")
                }
            }
        }

    @Test fun compactNativeMoveLeftAndTouchUndoKeepTheSelectedDuplicateSourceTile() =
        withCollageTestImage(rule.activity) { source ->
            val activity = rule.activity
            val resolver = activity.contentResolver
            fun sourceBytes() = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val original = sourceBytes()
            val fingerprint = ProMaskSourceRef(
                NamedProjectIdentity.version(original), original.size.toLong(), ProPixelSize(32, 32))
            val a = CollagePhoto(source.toString(), sourceIdentity = fingerprint)
            val b = CollagePhoto(source.toString(), EditDocument(grade = Grade(exposure = .50f)),
                sourceIdentity = fingerprint)
            assertTrue("Two distinct tile IDs", UUID.fromString(a.id) != UUID.fromString(b.id))
            assertEquals(a.uri, b.uri)
            assertEquals(a.sourceIdentity, b.sourceIdentity)
            val initial = CollageDocument(listOf(a, b))
            val moved = initial.copy(photos = listOf(b, a))
            val initialSession = CollageWorkspaceSession(entryDocument = initial)
            val document = mutableStateOf(initial)
            val session = mutableStateOf(initialSession)
            val mounted = mutableStateOf(true)
            val updates = mutableListOf<CollageDocument>()
            var mountedFontScale = 0f
            var mountedView: View? = null
            val hostTag = "compact-collage-native-reorder"
            val decor = activity.window.decorView
            val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-native-move-").toFile()
            val storage = object : ContextWrapper(activity) { override fun getFilesDir(): File = folder }

            Closeable {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
                check(folder.deleteRecursively())
            }.use {
                rule.runOnIdle {
                    activity.setContent {
                        if (mounted.value) {
                            val density = LocalDensity.current
                            CompositionLocalProvider(LocalContext provides storage,
                                LocalDensity provides Density(density.density, fontScale = 2f)) {
                                val scale = LocalDensity.current.fontScale
                                val view = LocalView.current
                                SideEffect {
                                    mountedFontScale = scale
                                    mountedView = view
                                }
                                MaterialTheme(colorScheme = darkColorScheme()) {
                                    Box(Modifier.requiredSize(320.dp, 360.dp).testTag(hostTag)
                                        .semantics { testTagsAsResourceId = true }) {
                                        CollageWorkspaceScreenContent(document.value, { next ->
                                            updates += next
                                            document.value = next
                                        }, {}, {}, session.value, { session.value = it })
                                    }
                                }
                            }
                        }
                    }
                }
                awaitCompactMove("Populated compact Collage preview", 15_000) {
                    val count = rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().size
                    if (count == 1) null else "Mounted preview count expected=1 observed=" + count
                }
                val view = requireNotNull(rule.runOnIdle { mountedView })
                val windowToken = requireNotNull(rule.runOnIdle { view.windowToken })
                assertEquals("Mounted font scale", 2f, rule.runOnIdle { mountedFontScale }, 0f)

                fun photo(label: String) = rule.onNode(hasText(label, substring = false) and
                    hasAnyAncestor(hasTestTag("collage-photos")))
                fun showSelection(label: String) {
                    rule.onNodeWithTag("collage-photos").performScrollTo()
                    photo(label).assertIsDisplayed().assertIsSelected()
                    rule.onAllNodes(isSelected() and hasAnyAncestor(hasTestTag("collage-photos"))).assertCountEquals(1)
                }
                fun tileLabel(id: String) = when (id) {
                    a.id -> "A"
                    b.id -> "B"
                    else -> "foreign"
                }
                fun awaitParent(
                    label: String, expected: CollageRootRecoveryStore.Draft
                ): CollageRootRecoveryStore.Snapshot {
                    var acknowledged: CollageRootRecoveryStore.Snapshot? = null
                    awaitCompactMove(label, 30_000) {
                        val observed = CollageRootRecoveryStore.read(storage)
                        val difference = compactMoveDraftRefusal(expected, observed.draft, ::tileLabel)
                            ?: if (observed.version == null) "Durable version expected present, observed absent" else null
                        if (difference == null) acknowledged = observed
                        difference
                    }
                    assertEquals(label + " mounted document", expected.document, rule.runOnIdle { document.value })
                    return checkNotNull(acknowledged)
                }
                fun currentOwner(geometry: CompactMoveGeometry): CollageMoveOwner = rule.runOnIdle {
                    // Section and selection are internal state. Their controls do not emit onSession or edit the seed.
                    val mountedEntry = session.value
                    assertEquals("Original mounted session still owns the untouched entry", initialSession, mountedEntry)
                    assertEquals("Pre-edit mounted document", initial, document.value)
                    assertEquals("Document updates before native Move left", 0, updates.size)
                    val selected = document.value.photos[geometry.selectedPhoto]
                    CollageMoveOwner(mountedEntry.documentId, selected.id, mountedEntry.contentRevision,
                        mountedEntry.tileRevisions[selected.id] ?: 0L, selected.uri, checkNotNull(selected.sourceIdentity))
                }

                rule.onNodeWithTag("collage-sections").performScrollTo().performScrollToIndex(CollageSection.TILES.ordinal)
                rule.onNode(hasText("Photos", substring = false) and hasAnyAncestor(hasTestTag("collage-sections")))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.onNodeWithTag("collage-photos").performScrollTo()
                photo("Photo 2").performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                showSelection("Photo 2")
                val selectedSession = initialSession.copy(section = CollageSection.TILES, selectedPhoto = 1)
                val before = CollageRootRecoveryStore.read(storage)
                assertEquals("Recovery draft present after selection alone", false, before.draft != null)
                assertEquals("Recovery version present after selection alone", false, before.version != null)
                val expectedOwner = CollageMoveOwner(initialSession.documentId, b.id, 0L, 0L, source.toString(), fingerprint)
                assertArrayEquals(original, sourceBytes())

                val moveLeft = hasText("Move left", substring = false)
                rule.onNodeWithTag("collage-tile-actions").performScrollTo().performScrollToNode(moveLeft)
                rule.onNode(moveLeft and hasAnyAncestor(hasTestTag("collage-tile-actions"))).performScrollTo()
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                val originalServiceFlags = automation.serviceInfo.flags
                val required = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                Closeable {
                    automation.serviceInfo = automation.serviceInfo.apply { this.flags = originalServiceFlags }
                }.use {
                    automation.serviceInfo = automation.serviceInfo.apply { this.flags = originalServiceFlags or required }
                    val geometry = compactMoveGeometry(activity, decor, view, windowToken, hostTag)
                    assertEquals("The selected tile in the live mounted Photos row", 1, geometry.selectedPhoto)
                    assertEquals("Untouched mounted owner before native readiness", expectedOwner, currentOwner(geometry))
                    awaitCompactMove("Native Move left node in the mounted Photos action row", 5_000) {
                        var refusal: String? = null
                        val found = withNativeCollageMove(automation, activity.packageName, hostTag, geometry,
                            onRefusal = { refusal = it }) { _, actions ->
                            val offered = AccessibilityNodeInfo.ACTION_CLICK in actions
                            if (!offered) refusal = "Native Move left offers ACTION_CLICK expected=true observed=false"
                            offered
                        }
                        if (found) null else checkNotNull(refusal)
                    }
                    val fresh = compactMoveGeometry(activity, decor, view, windowToken, hostTag)
                    assertEquals("The same fully visible Move left before dispatch", geometry, fresh)
                    val buttonInRow = moveLeft and hasAnyAncestor(hasTestTag("collage-tile-actions"))
                    val pixels = rule.onNode(buttonInRow).captureToImage().toPixelMap()
                    val captured = compactMoveGeometry(activity, decor, view, windowToken, hostTag)
                    assertEquals("The exact Move left row and label own the mounted capture", fresh, captured)
                    assertCompactMoveLabelInk(captured.labelLayout, pixels)
                    var refreshedOwner: CollageMoveOwner? = null
                    var finalRefusal: String? = null
                    val dispatched = withNativeCollageMove(automation, activity.packageName, hostTag, fresh,
                        onRefusal = { finalRefusal = it }, beforeRefresh = {
                            val dispatchGeometry = compactMoveGeometry(activity, decor, view, windowToken, hostTag)
                            assertEquals(fresh, dispatchGeometry)
                            assertEquals("The selected Photos position just before native input", 1, dispatchGeometry.selectedPhoto)
                            val observed = CollageRootRecoveryStore.read(storage)
                            assertEquals("Recovery draft present before native input", false, observed.draft != null)
                            assertEquals("Recovery version present before native input", false, observed.version != null)
                            refreshedOwner = currentOwner(dispatchGeometry)
                        }) { action, offered ->
                            val live = requireNotNull(refreshedOwner)
                            var rejectedCalls = 0
                            val rejectDelegate = { rejectedCalls++; true }
                            assertFalse("Same URI and fingerprint cannot authorize the other tile",
                                dispatchCollageMove(expectedOwner, live.copy(tileId = a.id), offered, rejectDelegate))
                            assertFalse("Same tile and URI cannot authorize a stale revision",
                                dispatchCollageMove(expectedOwner, live.copy(contentRevision = live.contentRevision + 1L),
                                    offered, rejectDelegate))
                            assertFalse("Visible Compose action without native ACTION_CLICK",
                                dispatchCollageMove(expectedOwner, live, offered - AccessibilityNodeInfo.ACTION_CLICK,
                                    rejectDelegate))
                            assertEquals("Refusals dispatch no native input", 0, rejectedCalls)
                            assertTrue("The selected tile and revision still own Move left", live == expectedOwner)
                            assertTrue("The refreshed native Move left offers ACTION_CLICK",
                                AccessibilityNodeInfo.ACTION_CLICK in offered)
                            assertTrue("Android rejected the single native Move left input",
                                dispatchCollageMove(expectedOwner, live, offered) {
                                    action.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                                })
                            true
                        }
                    assertTrue("One native Move left reached Android. Refusal=" + finalRefusal, dispatched)
                }

                val movedSession = selectedSession.copy(selectedPhoto = 0, contentRevision = 1L,
                    history = CollageHistory(undo = listOf(initial)))
                val movedReceipt = awaitParent("First durable Move left checkpoint places selected B at Photo 1",
                    CollageRootRecoveryStore.Draft(moved, movedSession))
                assertFalse("Move publishes the first exact parent version", before.version == movedReceipt.version)
                assertEquals(listOf(moved), rule.runOnIdle { updates.toList() })
                showSelection("Photo 1")
                assertArrayEquals(original, sourceBytes())

                rule.onNodeWithContentDescription("Undo", substring = false).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val undoneSession = selectedSession.copy(contentRevision = 2L, history = CollageHistory(redo = listOf(moved)))
                // Undo restores clean content but increments the ordinary recovery revision and retains Redo.
                val undone = awaitParent("Touch Undo restores A then B and keeps B selected as Photo 2",
                    CollageRootRecoveryStore.Draft(initial, undoneSession))
                assertFalse("Undo publishes its own exact version", movedReceipt.version == undone.version)
                assertEquals(listOf(moved, initial), rule.runOnIdle { updates.toList() })
                showSelection("Photo 2")
                rule.onNodeWithContentDescription("Undo", substring = false).performScrollTo().assertIsNotEnabled()
                assertArrayEquals(original, sourceBytes())
            }
        }

    private fun awaitCompactMove(label: String, timeout: Long, sampleRefusal: () -> String?) {
        var first: String? = null
        var latest: String? = null
        try {
            rule.waitUntil(label, timeout) {
                val refusal = sampleRefusal()
                if (refusal != null) {
                    if (first == null) first = refusal
                    latest = refusal
                }
                refusal == null
            }
        } catch (timeoutError: ComposeTimeoutException) {
            val firstReceipt = first ?: "Samples expected at least one, observed zero"
            throw AssertionError(label + ". First refusal=" + firstReceipt + ". Latest refusal=" + latest, timeoutError)
        } catch (sampleError: AssertionError) {
            val latestRefusal = sampleError.message ?: "The current sample failed an assertion"
            throw AssertionError(label + ". First refusal=" + (first ?: latestRefusal) +
                ". Latest refusal=" + latestRefusal, sampleError)
        }
    }

    private fun compactMoveDraftRefusal(
        expected: CollageRootRecoveryStore.Draft, observed: CollageRootRecoveryStore.Draft?, label: (String) -> String
    ): String? {
        if (observed == null) return "Durable parent expected present, observed absent"
        val want = expected.session
        val actual = observed.session
        if (actual.documentId != want.documentId) return "Current Collage owner expected match=true observed=false"
        if (actual.contentRevision != want.contentRevision) {
            return "Content revision expected=" + want.contentRevision + " observed=" + actual.contentRevision
        }
        val wantedOrder = expected.document.photos.map { label(it.id) }
        val actualOrder = observed.document.photos.map { label(it.id) }
        if (actualOrder != wantedOrder) return "Tile order expected=" + wantedOrder + " observed=" + actualOrder
        if (actual.selectedPhoto != want.selectedPhoto) {
            return "Selected tile index expected=" + want.selectedPhoto + " observed=" + actual.selectedPhoto
        }
        val wantedTile = expected.document.photos.getOrNull(want.selectedPhoto)
        val actualTile = observed.document.photos.getOrNull(actual.selectedPhoto)
        if (actualTile?.id != wantedTile?.id) {
            return "Selected tile expected=" + wantedTile?.id?.let(label) + " observed=" + actualTile?.id?.let(label)
        }
        if (actualTile?.edits?.grade?.exposure != wantedTile?.edits?.grade?.exposure) {
            return "Selected exposure expected=" + wantedTile?.edits?.grade?.exposure +
                " observed=" + actualTile?.edits?.grade?.exposure
        }
        if (observed.document != expected.document) return "Full tile records expected match=true observed=false"
        if (actual.history.undo.size != want.history.undo.size || actual.history.redo.size != want.history.redo.size) {
            return "Undo/Redo counts expected=" + want.history.undo.size + "/" + want.history.redo.size +
                " observed=" + actual.history.undo.size + "/" + actual.history.redo.size
        }
        if (actual.history != want.history) return "Complete Undo/Redo records expected match=true observed=false"
        if (actual.tileRevisions != want.tileRevisions) return "Per-tile revisions expected match=true observed=false"
        if (actual.section != want.section) return "Section expected=" + want.section + " observed=" + actual.section
        if (actual != want) return "Remaining parent session expected match=true observed=false"
        return null
    }

    private data class CollageMoveOwner(
        val documentId: String, val tileId: String, val contentRevision: Long, val tileRevision: Long,
        val uri: String, val source: ProMaskSourceRef
    )

    private fun dispatchCollageMove(
        expected: CollageMoveOwner, observed: CollageMoveOwner, nativeActions: Set<Int>, delegate: () -> Boolean
    ): Boolean {
        if (observed != expected) return false
        if (AccessibilityNodeInfo.ACTION_CLICK !in nativeActions) return false
        return delegate()
    }

    private data class CompactMoveGeometry(
        val buttonId: Int, val labelId: Int, val selectedPhoto: Int, val selectionId: Int,
        val host: ScreenRect, val dock: ScreenRect, val row: ScreenRect,
        val action: ScreenRect, val label: ScreenRect, val minimumPx: Float,
        val labelLayout: CompactMoveLabelLayout
    )

    private data class CompactMoveLabelLayout(
        val input: TextLayoutInput,
        val layoutSize: IntSize,
        val placedSize: IntSize,
        val origin: Offset,
        val clip: Rect,
        val captureBounds: Rect,
        val overflowWidth: Boolean,
        val overflowHeight: Boolean
    )

    private fun compactMoveGeometry(
        activity: MainActivity, decor: View, view: View, windowToken: IBinder, hostTag: String
    ): CompactMoveGeometry {
        val rowTag = hasTestTag("collage-tile-actions")
        val move = hasText("Move left", substring = false) and hasAnyAncestor(rowTag)
        val root = rule.onNodeWithTag(hostTag).fetchSemanticsNode()
        val dock = rule.onNodeWithTag("collage-controls-dock").fetchSemanticsNode()
        val row = rule.onNode(rowTag).fetchSemanticsNode()
        val button = rule.onNode(move).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
        val label = rule.onNode(move, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        return rule.runOnIdle {
            assertEquals("Original Activity decor identity", true, activity.window.decorView === decor)
            assertEquals("Original Activity decor attached", true, decor.isAttachedToWindow)
            assertEquals("Mounted Compose view attached", true, view.isAttachedToWindow)
            assertEquals("Mounted Compose root view identity", true, view.rootView === decor)
            assertEquals("Activity decor has window focus", true, decor.hasWindowFocus())
            assertEquals("Mounted Compose view has window focus", true, view.hasWindowFocus())
            assertEquals("Activity decor is untransformed", true, decor.matrix.isIdentity)
            assertEquals("Mounted Compose view is untransformed", true, view.matrix.isIdentity)
            assertEquals("Mounted Compose display", Display.DEFAULT_DISPLAY, view.display?.displayId)
            assertEquals("Activity window token matches", true, decor.windowToken == windowToken)
            assertEquals("Compose window token matches", true, view.windowToken == windowToken)
            val screenLocation = IntArray(2).also { view.getLocationOnScreen(it) }
            val windowLocation = IntArray(2).also { view.getLocationInWindow(it) }
            val origin = Offset(screenLocation[0].toFloat(), screenLocation[1].toFloat())
            val windowOrigin = Offset(windowLocation[0].toFloat(), windowLocation[1].toFloat())
            val density = view.resources.displayMetrics.density
            val viewport = root.boundsInRoot
            assertEquals("320dp compact viewport width", (320f * density).roundToInt().toFloat(), viewport.width, 0f)
            assertEquals("360dp compact viewport height", (360f * density).roundToInt().toFloat(), viewport.height, 0f)
            assertTrue(SemanticsProperties.HorizontalScrollAxisRange in row.config)
            assertTrue(SemanticsProperties.VerticalScrollAxisRange in dock.config)
            assertTrue("Move left exposes a Compose click", SemanticsActions.OnClick in button.config)
            val rowViewport = viewport.intersect(dock.boundsInRoot).intersect(row.boundsInRoot)
            val buttonBounds = wholeMoveBounds(button, windowOrigin, "Move left button")
            val labelBounds = wholeMoveBounds(label, windowOrigin, "Move left label")
            val labelAncestors = generateSequence(label.parent) { it.parent }.map { it.id }.toList()
            val labelRefusal = compactMoveLabelScopeRefusal(
                root.root === dock.root && root.root === row.root && root.root === button.root && root.root === label.root,
                listOf(root, dock, row, button, label).all { it.layoutInfo.isAttached && it.layoutInfo.isPlaced },
                labelAncestors, button.id, row.id
            )
            check(labelRefusal == null) { labelRefusal ?: "Move left label scope changed" }
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue("Move left exposes its actual label layout",
                label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
            val textLayout = layouts.single()
            val input = textLayout.layoutInput
            val text = input.text.text
            assertEquals("Move left", text)
            val placement = CompactMoveLabelLayout(
                input, textLayout.size, label.size, labelBounds.topLeft,
                label.boundsInRoot.intersect(buttonBounds).intersect(rowViewport), button.boundsInRoot,
                textLayout.didOverflowWidth, textLayout.didOverflowHeight
            )
            val dimensions = compactMoveTextDimensions(placement)
            assertEquals("Move left line count. $dimensions", 1, textLayout.lineCount)
            assertEquals("Move left logical line end. $dimensions", text.length, textLayout.getLineEnd(0))
            assertEquals("Move left visible line end. $dimensions", text.length, textLayout.getLineEnd(0, visibleEnd = true))
            assertFalse("Move left line must not be ellipsized. $dimensions", textLayout.isLineEllipsized(0))
            checkMoveContains("Whole Move left button in compact scrolling row", rowViewport, buttonBounds)
            checkMoveContains("Whole Move left label in its own button", buttonBounds, labelBounds)
            checkMoveContains("Whole Move left button in effective touch bounds", button.touchBoundsInRoot, buttonBounds)
            val minimum = 48f * density
            assertTrue("Move left button needs 48dp on both axes. bounds=" + buttonBounds + " minimumPx=" + minimum,
                buttonBounds.width >= minimum && buttonBounds.height >= minimum)
            val (selectedPhoto, selectionId) = compactMoveSelection(root)
            CompactMoveGeometry(button.id, label.id, selectedPhoto, selectionId, screenMoveBounds(viewport, origin),
                screenMoveBounds(dock.boundsInRoot, origin), screenMoveBounds(row.boundsInRoot, origin),
                screenMoveBounds(buttonBounds, origin), screenMoveBounds(labelBounds, origin), minimum, placement)
        }
    }

    private fun compactMoveLabelScopeRefusal(
        sameRoot: Boolean, attachedAndPlaced: Boolean, ancestors: List<Int>, button: Int, row: Int
    ): String? {
        val buttonIndex = ancestors.indexOf(button)
        val rowIndex = ancestors.indexOf(row)
        return when {
            !sameRoot -> "Move left label and action do not share the attached Collage root"
            !attachedAndPlaced -> "Move left label or owning surface detached or is unplaced"
            buttonIndex < 0 -> "Move left label does not descend from its action"
            rowIndex <= buttonIndex -> "Move left action does not belong to the current Collage action row"
            else -> null
        }
    }

    private fun compactMoveTextDimensions(layout: CompactMoveLabelLayout): String {
        val bounds = layout.input.constraints
        return "layout=${layout.layoutSize} placed=${layout.placedSize} " +
            "constraintWidth=${bounds.minWidth}..${bounds.maxWidth} " +
            "constraintHeight=${bounds.minHeight}..${bounds.maxHeight} " +
            "overflowWidth=${layout.overflowWidth} overflowHeight=${layout.overflowHeight} clip=${layout.clip}"
    }

    private fun assertCompactMoveLabelInk(layout: CompactMoveLabelLayout, captured: PixelMap) {
        val text = layout.input.text.text
        val dimensions = compactMoveTextDimensions(layout)
        val style = resolveDefaults(layout.input.style, layout.input.layoutDirection)
        val foreground = style.color
        assertTrue("Move left needs an opaque mounted text color. $dimensions",
            foreground != Color.Unspecified && foreground.alpha == 1f)
        val intrinsics = ParagraphIntrinsics(text, style, density = layout.input.density,
            fontFamilyResolver = layout.input.fontFamilyResolver)
        // Keep the natural paragraph wide enough for every glyph. The mounted clip is measured separately.
        val width = maxOf(layout.placedSize.width, ceil(intrinsics.maxIntrinsicWidth).toInt())
        val reference = Paragraph(intrinsics, Constraints(maxWidth = width), maxLines = 1, overflow = TextOverflow.Clip)
        assertEquals("Move left reference needs one line. $dimensions", 1, reference.lineCount)
        assertEquals("Move left reference needs the complete label. $dimensions",
            text.length, reference.getLineEnd(0, visibleEnd = true))
        assertFalse("Move left reference must not be ellipsized. $dimensions", reference.isLineEllipsized(0))

        val padding = 4
        val anchor = IntOffset(floor(layout.origin.x).toInt(), floor(layout.origin.y).toInt())
        val rasterOrigin = Offset(padding + layout.origin.x - anchor.x, padding + layout.origin.y - anchor.y)
        val referenceImage = ImageBitmap(ceil(reference.width).toInt() + 2 * padding + 1,
            ceil(reference.height).toInt() + 2 * padding + 1)
        val canvas = Canvas(referenceImage)
        canvas.translate(rasterOrigin.x, rasterOrigin.y)
        reference.paint(canvas, color = Color.White, shadow = null, textDecoration = null, drawStyle = null)
        val ink = referenceImage.toPixelMap()

        val captureOrigin = IntOffset(layout.captureBounds.left.roundToInt(), layout.captureBounds.top.roundToInt())
        assertEquals("Move left capture width follows the same measured button",
            layout.captureBounds.right.roundToInt() - captureOrigin.x, captured.width)
        assertEquals("Move left capture height follows the same measured button",
            layout.captureBounds.bottom.roundToInt() - captureOrigin.y, captured.height)
        fun foregroundMatches(color: Color): Boolean =
            abs(color.red - foreground.red) <= .20f && abs(color.green - foreground.green) <= .20f &&
                abs(color.blue - foreground.blue) <= .20f

        val paddingPixel = IntOffset(
            ((layout.captureBounds.left + layout.origin.x) / 2f).toInt() - captureOrigin.x,
            captured.height / 2
        )
        check(paddingPixel.x in 0 until captured.width) { "Move left has no owned chip background sample. $dimensions" }
        assertFalse("Move left chip background must be distinguishable from text ink. $dimensions",
            foregroundMatches(captured[paddingPixel.x, paddingPixel.y]))
        // PixelCopy crops at the rounded button edges. The reference uses the measured
        // label origin's fractional phase, so every reference pixel maps to one captured pixel.
        fun seesRegisteredInk(rootPixel: IntOffset): Boolean {
            val captureX = rootPixel.x - captureOrigin.x
            val captureY = rootPixel.y - captureOrigin.y
            return captureX in 0 until captured.width && captureY in 0 until captured.height &&
                foregroundMatches(captured[captureX, captureY])
        }

        for (index in text.indices.filterNot { text[it].isWhitespace() }) {
            val glyph = reference.getBoundingBox(index)
            val samples = buildList {
                for (x in 0 until ink.width) {
                    val center = x + .5f - rasterOrigin.x
                    if ((index > 0 && center < glyph.left) ||
                        (index < text.lastIndex && center >= glyph.right)) continue
                    for (y in 0 until ink.height) {
                        if (ink[x, y].alpha >= .80f) add(IntOffset(anchor.x + x - padding, anchor.y + y - padding))
                    }
                }
            }
            val refusal = compactMoveGlyphRefusal(samples, layout.clip, ::seesRegisteredInk)
            check(refusal == null) {
                "Move left character index=$index: $refusal. " +
                    "$dimensions reference=${reference.width}x${reference.height} " +
                    "labelOrigin=${layout.origin} captureOrigin=$captureOrigin"
            }
        }
    }

    private fun compactMoveGlyphRefusal(
        samples: List<IntOffset>, clip: Rect, seesInk: (IntOffset) -> Boolean
    ): String? {
        if (samples.isEmpty()) return "no opaque reference ink"
        for (point in samples) {
            if (!clip.contains(Offset(point.x + .5f, point.y + .5f))) {
                return "reference ink is outside the measured label clip at $point"
            }
            if (!seesInk(point)) return "mounted capture is missing reference ink at $point"
        }
        return null
    }

    private fun compactMoveSelection(host: SemanticsNode): Pair<Int, Int> {
        fun descendants(node: SemanticsNode): Sequence<SemanticsNode> =
            sequenceOf(node) + node.children.asSequence().flatMap(::descendants)
        val rows = descendants(host).filter {
            SemanticsProperties.TestTag in it.config && it.config[SemanticsProperties.TestTag] == "collage-photos"
        }.toList()
        assertEquals("Mounted Photos row count for Move left", 1, rows.size)
        val selection = descendants(rows.single()).filter {
            SemanticsProperties.Selected in it.config && it.config[SemanticsProperties.Selected]
        }.toList()
        assertEquals("Mounted selected Photos chip count for Move left", 1, selection.size)
        val selected = selection.single()
        val slot = when (selected.config[SemanticsProperties.Text].single().text) {
            "Photo 1" -> 0
            "Photo 2" -> 1
            else -> throw AssertionError("Mounted selected Photo chip is outside the two expected positions")
        }
        return slot to selected.id
    }

    private fun wholeMoveBounds(node: SemanticsNode, origin: Offset, label: String): Rect {
        val position = node.positionInRoot
        assertEquals(label + " Activity-window origin", origin + position, node.positionInWindow)
        val measured = Rect(position.x, position.y, position.x + node.size.width, position.y + node.size.height)
        checkMoveContains(label + " uncut by Compose", node.boundsInRoot, measured)
        return measured
    }

    private fun checkMoveContains(label: String, outer: Rect, inner: Rect) {
        assertTrue(label + " outer=" + outer + " target=" + inner,
            inner.width > 0f && inner.height > 0f && outer.left <= inner.left && outer.top <= inner.top &&
                outer.right >= inner.right && outer.bottom >= inner.bottom)
    }

    private fun screenMoveBounds(bounds: Rect, origin: Offset) = ScreenRect(
        floor(bounds.left + origin.x).toInt(), floor(bounds.top + origin.y).toInt(),
        ceil(bounds.right + origin.x).toInt(), ceil(bounds.bottom + origin.y).toInt())

    @Suppress("DEPRECATION")
    private fun withNativeCollageMove(
        automation: UiAutomation, appPackage: String, hostTag: String, measured: CompactMoveGeometry,
        onRefusal: (String) -> Unit = {}, beforeRefresh: () -> Unit = {},
        observe: (AccessibilityNodeInfo, Set<Int>) -> Boolean
    ): Boolean {
        fun refuse(reason: String): Boolean {
            onRefusal(reason)
            return false
        }
        val root = automation.rootInActiveWindow ?: return refuse("Native active root expected present, observed absent")
        val tree = mutableListOf(root to -1)
        try {
            val windowId = root.windowId
            fun inWindow(node: AccessibilityNodeInfo) =
                node.windowId == windowId && node.packageName?.toString() == appPackage

            fun windowRefusal(): String? {
                val window = root.window ?: return "Native application window expected present, observed absent"
                return try {
                    if (window.id != windowId) return "Native window identity expected match=true observed=false"
                    val type = window.type
                    if (type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                        return "Native window expected application, observed type=" + type
                    }
                    if (!window.isActive) return "Native window active expected=true observed=false"
                    if (!window.isFocused) return "Native window focused expected=true observed=false"
                    null
                } finally { window.recycle() }
            }
            if (root.packageName?.toString() != appPackage) {
                return refuse("Native active root package expected app match=true observed=false")
            }
            windowRefusal()?.let { return refuse(it) }
            var index = 0
            while (index < tree.size) {
                check(tree.size <= 1024) { "Unexpectedly large dedicated Collage accessibility tree" }
                val (node, _) = tree[index]
                if (inWindow(node)) {
                    for (child in 0 until node.childCount) node.getChild(child)?.let { tree.add(it to index) }
                }
                index++
            }
            fun below(child: Int, ancestor: Int): Boolean {
                var parent = tree[child].second
                while (parent >= 0) {
                    if (parent == ancestor) return true
                    parent = tree[parent].second
                }
                return false
            }
            fun findTag(tag: String, ancestor: Int?): Int? {
                val matches = tree.indices.filter {
                    inWindow(tree[it].first) && tree[it].first.viewIdResourceName == tag &&
                        (ancestor == null || below(it, ancestor))
                }.distinctBy { tree[it].first }
                assertTrue("Duplicate native tag " + tag + " count=" + matches.size, matches.size <= 1)
                return matches.singleOrNull()
            }
            val host = findTag(hostTag, null) ?: return refuse("Mounted native host count expected=1 observed=0")
            val dock = findTag("collage-controls-dock", host) ?: return refuse("Owned native dock count expected=1 observed=0")
            val row = findTag("collage-tile-actions", dock) ?: return refuse("Owned native action row count expected=1 observed=0")
            fun moveLabel(node: AccessibilityNodeInfo) =
                node.text?.toString() == "Move left" || node.contentDescription?.toString() == "Move left"
            fun bounds(node: AccessibilityNodeInfo) = ScreenRect().also { node.getBoundsInScreen(it) }
            val labels = tree.indices.filter { below(it, row) && inWindow(tree[it].first) && moveLabel(tree[it].first) }
                .distinctBy { tree[it].first }
            assertTrue("Duplicate native Move left labels in the Photos action row. count=" + labels.size, labels.size <= 1)
            val labelIndex = labels.singleOrNull() ?: return refuse("Scoped native Move left label count expected=1 observed=0")
            val actionPath = generateSequence(labelIndex) { tree[it].second.takeIf { parent -> parent >= 0 } }
                .takeWhile { it != row }.map { tree[it].first }
            // Count candidates on the label's actual path before checking enabled or available ACTION_CLICK.
            val actions = actionPath.filter { node ->
                node.isClickable || bounds(node) == measured.action ||
                    node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            }.distinct().toList()
            assertTrue("Ambiguous native Move left action owners. count=" + actions.size, actions.size <= 1)
            val action = actions.singleOrNull() ?: return refuse("Owned native Move left target count expected=1 observed=0")
            val label = tree[labelIndex].first
            beforeRefresh()
            val containers = listOf(
                Triple(tree[host].first, hostTag, measured.host),
                Triple(tree[dock].first, "collage-controls-dock", measured.dock),
                Triple(tree[row].first, "collage-tile-actions", measured.row)
            )
            for ((container, tag, expected) in containers) {
                if (!container.refresh()) return refuse("Native ancestor " + tag + " refresh expected=true observed=false")
                assertTrue("Native scrolling ancestor remains in the mounted app", inWindow(container))
                assertEquals("Refreshed native ancestor keeps its own identity", tag, container.viewIdResourceName)
                val actual = bounds(container)
                assertTrue("Native scrolling ancestor contains Move left. frame=" + actual +
                    " target=" + measured.action, actual.contains(measured.action))
                assertTrue("Measured scrolling ancestor contains Move left. frame=" + expected +
                    " target=" + measured.action, expected.contains(measured.action))
            }
            if (!action.refresh()) return refuse("Native Move left action refresh expected=true observed=false")
            if (label !== action && !label.refresh()) return refuse("Native Move left label refresh expected=true observed=false")
            windowRefusal()?.let { return refuse(it) }
            assertTrue("The refreshed native action stays in its exact app window", inWindow(action))
            assertTrue("The refreshed native label stays in its exact app window", inWindow(label))
            val expectedPath = listOf(action, tree[row].first, tree[dock].first, tree[host].first)
            assertTrue("Refreshed label remains under its action, row, dock and mounted host",
                matchesNativeMovePath(label, expectedPath, windowId))
            assertTrue("The refreshed native label still says Move left", moveLabel(label))
            assertTrue("The refreshed native Move left button is visible", action.isVisibleToUser)
            assertTrue("The refreshed native Move left label is visible", label.isVisibleToUser)
            assertTrue("The refreshed native Move left button is enabled", action.isEnabled)
            val actionBounds = bounds(action)
            assertEquals("Native Move left matches the independently measured full button", measured.action, actionBounds)
            assertTrue("Native Move left retains 48dp. actual=" + actionBounds + " minimumPx=" + measured.minimumPx,
                actionBounds.width() >= measured.minimumPx && actionBounds.height() >= measured.minimumPx)
            val labelBounds = bounds(label)
            assertEquals("Native Move left matches the full label in its own button",
                if (label == action) measured.action else measured.label, labelBounds)
            assertTrue("The native button contains its own label", actionBounds.contains(labelBounds))
            return observe(action, action.actionList.mapTo(mutableSetOf()) { it.id })
        } finally {
            tree.forEach { (node, _) -> node.recycle() }
        }
    }

    @Suppress("DEPRECATION")
    private fun matchesNativeMovePath(
        label: AccessibilityNodeInfo, expected: List<AccessibilityNodeInfo>, windowId: Int
    ): Boolean {
        val acquired = mutableListOf<AccessibilityNodeInfo>()
        try {
            var node = label
            var expectedIndex = 0
            repeat(32) {
                if (node.windowId != windowId) return false
                if (node == expected[expectedIndex]) {
                    expectedIndex++
                    if (expectedIndex == expected.size) return true
                }
                node = node.parent ?: return false
                acquired += node
            }
            return false
        } finally {
            acquired.forEach(AccessibilityNodeInfo::recycle)
        }
    }

    private fun rotate(request: Int, expected: Int) {
        rule.runOnIdle { rule.activity.requestedOrientation = request }
        rule.waitUntil(15_000) {
            rule.runOnIdle {
                val activity = rule.activity
                val decor = activity.window.decorView
                val layoutMatches = if (expected == Configuration.ORIENTATION_LANDSCAPE) {
                    decor.width > decor.height
                } else {
                    decor.height >= decor.width
                }
                activity.resources.configuration.orientation == expected &&
                    decor.isLaidOut && !decor.isLayoutRequested && layoutMatches &&
                    ViewCompat.getRootWindowInsets(decor) != null
            }
        }
        rule.runOnIdle {
            val window = rule.activity.window
            WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun waitForSavedCollages(name: String? = null) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Saved collages", substring = false).fetchSemanticsNodes().isNotEmpty() &&
                (name == null || rule.onAllNodesWithText(name, substring = false)
                    .fetchSemanticsNodes().isNotEmpty())
        }
    }

    private fun assertHeaderInsideInsets(requireTopInset: Boolean) {
        val window = rule.activity.window.decorView
        val insetTypes = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        fun windowInsets(): Insets? = rule.runOnIdle {
            ViewCompat.getRootWindowInsets(window)?.getInsets(insetTypes)
        }
        rule.waitUntil(5_000) { windowInsets()?.let { !requireTopInset || it.top > 0 } == true }
        val unsafe = requireNotNull(windowInsets())
        val windowWidth = rule.runOnIdle { window.width }
        val header = rule.onNodeWithTag("workspace-header").assertIsDisplayed()
            .fetchSemanticsNode().boundsInWindow
        assertTrue("Header overlaps the top system inset: " + header + " vs " + unsafe, header.top + 1f >= unsafe.top)
        assertTrue("Header begins in the left system inset: " + header + " vs " + unsafe, header.left + 1f >= unsafe.left)
        assertTrue("Header ends in the right system inset: " + header + " vs " + unsafe,
            header.right - 1f <= windowWidth - unsafe.right)
    }
}

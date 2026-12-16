package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.util.Log
import android.view.KeyEvent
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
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

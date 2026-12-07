package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.ui.CollageSection
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            Closeable { check(folder.deleteRecursively()) }.use {
                val storage = object : ContextWrapper(activity) { override fun getFilesDir(): File = folder }
                val initial = CollageDocument(listOf(CollagePhoto(source.toString()), CollagePhoto(source.toString())))
                val document = mutableStateOf(initial)
                val session = mutableStateOf(CollageWorkspaceSession())
                val original = requireNotNull(activity.contentResolver.openInputStream(source)).use { it.readBytes() }
                rule.runOnIdle {
                    activity.setContent {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalContext provides storage,
                            LocalDensity provides Density(density.density, fontScale = 2f)) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                Box(Modifier.requiredSize(320.dp, 360.dp).testTag("compact-collage")) {
                                    CollageWorkspaceScreenContent(document.value, { document.value = it }, {}, {},
                                        session.value, { session.value = it })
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
                val sections = rule.onNodeWithTag("collage-sections")
                // Move the last part of the section list into view before touching Photos.
                sections.performScrollToIndex(CollageSection.TILES.ordinal)
                val photos = rule.onNode(hasText("Photos", substring = false) and
                    hasAnyAncestor(hasTestTag("collage-sections")))
                target(photos)
                photos.performTouchInput { click(center) }.assertIsSelected()
                val second = rule.onNodeWithText("Photo 2", substring = false)
                target(second)
                second.performTouchInput { click(center) }.assertIsSelected()
                val edit = target(rule.onNodeWithText("Edit selected", substring = false))
                val button = target(options)
                val dock = rule.onNodeWithTag("collage-control-dock").fetchSemanticsNode().boundsInRoot
                val header = rule.onNodeWithTag("workspace-header").fetchSemanticsNode().boundsInRoot
                println("GZ_COLLAGE_OPTIONS beforeTap: button=$button, header=$header, dock=$dock, " +
                    "viewport=$viewport, center=${button.center}, dockContainsTap=${dock.contains(button.center)}")
                assertFalse(button.overlaps(edit))
                options.performTouchInput { click(center) }
                val openProject = "workspace-command-open_project"
                try {
                    rule.waitUntil(5_000) {
                        rule.onAllNodesWithTag(openProject).fetchSemanticsNodes().isNotEmpty()
                    }
                } catch (failure: ComposeTimeoutException) {
                    val currentOptions = rule.onAllNodesWithTag("workspace-options").fetchSemanticsNodes().singleOrNull()
                    val state = currentOptions?.config?.getOrNull(SemanticsProperties.StateDescription)
                    val popupCount = rule.onAllNodes(isPopup(), useUnmergedTree = true).fetchSemanticsNodes().size
                    val safe = ViewCompat.getRootWindowInsets(activity.window.decorView)
                        ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    throw AssertionError(
                        "Options popup not reachable after touch. button=$button, header=$header, dock=$dock, viewport=$viewport, " +
                            "center=${button.center}, dockContainsTap=${dock.contains(button.center)}, " +
                            "menuState=$state, popups=$popupCount, systemInsets=$safe", failure
                    )
                }
                assertFalse("Options $button overlaps the Collage control dock $dock", button.overlaps(dock))
                rule.onNodeWithTag(openProject).performScrollTo().assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                waitForSavedCollages()
                rule.onNodeWithText("Cancel", substring = false).assertIsDisplayed().performTouchInput { click(center) }
                second.assertIsSelected()
                assertEquals(initial, rule.runOnIdle { document.value })
                assertTrue(original.contentEquals(requireNotNull(activity.contentResolver.openInputStream(source)).use {
                    it.readBytes()
                }))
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

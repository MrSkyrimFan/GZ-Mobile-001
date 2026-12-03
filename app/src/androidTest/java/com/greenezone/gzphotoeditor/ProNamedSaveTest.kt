package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.NativeWorkLoaded
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProNamedSaveTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val recovery = ProFixtureNativeRecovery(context)

    private fun switchTo(mode: String) {
        rule.awaitFixtureWorkspaceChooser().performTouchInput { click(center) }
        rule.onNodeWithText(mode, substring = false).assertIsEnabled().performTouchInput { click(center) }
    }

    private fun shape(name: String, color: Int, x: Float = .5f) = ProLayer(
        uri = "", name = name, kind = ProLayerKind.SHAPE, x = x,
        edits = EditDocument(creative = CreativeDocument(shapes = listOf(
            ShapeOverlay(width = .2f, height = .2f, color = color, filled = true)
        )))
    )

    private fun click(text: String) {
        rule.onNodeWithText(text).performClick()
    }

    private fun waitForDialogToClose(title: String) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun openProject(name: String): NativeWorkLoaded {
        val saved = requireNotNull(ProStore.loadNamed(context, name))
        val firstLayer = saved.content.document.layers.first().name + " ·"
        rule.onNodeWithText("Options").performClick()
        click("Open project…")
        rule.waitUntil(15_000) { rule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(name).performScrollTo().performClick()
        var active: NativeWorkLoaded? = null
        var listClosed = false
        var layerVisible = false
        var chooserReady = false
        try {
            rule.waitUntil("the exact named Pro project $name", 15_000) {
                active = recovery.observe(saved.project)?.takeIf { it.state.pro?.document == saved.content.document }
                listClosed = rule.onAllNodesWithText("Saved Pro projects").fetchSemanticsNodes().isEmpty()
                layerVisible = rule.onAllNodesWithText(firstLayer, substring = true).fetchSemanticsNodes().isNotEmpty()
                chooserReady = rule.onAllNodes(fixtureWorkspaceChooser).fetchSemanticsNodes().isNotEmpty()
                active != null && listClosed && layerVisible && chooserReady
            }
        } catch (timeout: ComposeTimeoutException) {
            Log.i("GzNamedPro", "Open $name: listClosed=$listClosed, layerVisible=$layerVisible, " +
                "chooserReady=$chooserReady, exactNative=${active?.ref}, ${recovery.describeActive()}, " +
                "dialogs=${rule.fixtureDialogText()}")
            throw timeout
        }
        return requireNotNull(active)
    }

    private fun awaitRestoredSave(name: String, expected: ProDocument, prior: NativeWorkLoaded) {
        val named = requireNotNull(ProStore.loadNamed(context, name))
        assertEquals(expected, named.content.document)
        try {
            rule.waitUntil("the acknowledged $name after Activity recreation", 15_000) {
                val restored = recovery.observe(named.project)
                val pro = restored?.state?.pro
                restored?.ref?.id == prior.ref.id && pro != null && pro.ownerId == prior.state.pro?.ownerId &&
                    pro.document == expected && pro.baselines[pro.saveTarget.workId]?.savedDocument == expected &&
                    rule.onAllNodesWithText("Photo Pro ▾", substring = false).fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodes(fixtureWorkspaceChooser).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            Log.i("GzNamedPro", "Recreate $name: expectedSaved=${named.project}, prior=${prior.ref}, " +
                "${recovery.describeActive()}, dialogs=${rule.fixtureDialogText()}")
            throw timeout
        }
    }

    private fun openSave() {
        rule.onNodeWithText("Options").performClick()
        click("Save project")
    }

    private fun openSaveAs() {
        rule.onNodeWithText("Options").performClick()
        click("Save project as…")
    }

    private fun saveAs(name: String) {
        rule.onNode(hasSetTextAction()).performTextReplacement(name)
        click("Save")
    }

    private data class SavePlacement(
        val button: ComposeRect,
        val keyboard: Rect,
        val visibleFrame: Rect
    )

    private fun tapSaveWithVisibleKeyboard(name: String) {
        val dialog = hasAnyAncestor(isDialog())
        val field = rule.onNode(hasSetTextAction() and dialog)
        val fieldNode = field.assertIsDisplayed().fetchSemanticsNode()
        val view = (checkNotNull(fieldNode.root) as ViewRootForTest).view
        rule.waitUntil("the focused Save dialog window", 5_000) {
            rule.runOnUiThread { view.isAttachedToWindow && view.hasWindowFocus() }
        }
        field.performTouchInput { click(center) }
        field.assertIsFocused().performTextReplacement(name)
        field.assert(hasText(name, substring = false))
        val button = rule.onNode(hasText("Save", substring = false) and dialog)
            .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()

        // The platform reports the keyboard window even when a floating dialog
        // has already moved clear of the keyboard and no IME inset overlaps it.
        val automation = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation)
        val serviceInfo = checkNotNull(automation.serviceInfo)
        val originalFlags = serviceInfo.flags
        serviceInfo.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = serviceInfo
        try {
            var settled: SavePlacement? = null
            var settledSince = 0L
            rule.waitUntil("a settled visible keyboard and tappable Save", 5_000) {
                val keyboard = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                    ?.let { Rect().also(it::getBoundsInScreen) }
                val placement = rule.runOnUiThread {
                    if (keyboard == null || keyboard.isEmpty || !view.isAttachedToWindow ||
                        !view.hasWindowFocus() || !view.isLaidOut || view.isLayoutRequested
                    ) return@runOnUiThread null

                    val origin = IntArray(2).also(view::getLocationOnScreen)
                    val bounds = button.boundsInRoot.translate(origin[0].toFloat(), origin[1].toFloat())
                    val frame = Rect().also(view::getWindowVisibleDisplayFrame)
                    val x = bounds.center.x.toInt()
                    val y = bounds.center.y.toInt()
                    if (bounds.isEmpty || !frame.contains(x, y) || keyboard.contains(x, y)) {
                        return@runOnUiThread null
                    }
                    SavePlacement(bounds, keyboard, frame)
                }
                val now = SystemClock.uptimeMillis()
                if (placement != settled) {
                    settled = placement
                    settledSince = now
                }
                placement != null && now - settledSince >= 300L
            }

            // Tap in display coordinates through Android's window input routing.
            val placement = checkNotNull(settled)
            val center = placement.button.center
            Log.i("GzSaveKeyboard", "Settled keyboard=${placement.keyboard}, target=$center, frame=${placement.visibleFrame}")
            val downTime = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, center.x, center.y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try {
                    assertTrue("Android rejected the Save pointer event", automation.injectInputEvent(event, true))
                } finally {
                    event.recycle()
                }
            }
        } finally {
            serviceInfo.flags = originalFlags
            automation.serviceInfo = serviceInfo
        }
    }

    private fun assertSaveTarget(name: String) {
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Save project").assertIsNotEnabled()
        click("Save project as…")
        rule.onNode(hasSetTextAction()).assert(hasText("$name copy"))
        click("Cancel")
    }

    private fun assertProject(name: String, expected: ProDocument, centerColor: Int) {
        val reopened = requireNotNull(ProStore.load(context, name))
        assertEquals(expected.layers.map { it.name }, reopened.layers.map { it.name })
        assertEquals(expected, reopened)
        val pixels = ProRaster.render(context.contentResolver, reopened, 96, 96, false)
        try {
            assertEquals(centerColor, pixels.getPixel(pixels.width / 2, pixels.height / 2))
        } finally {
            pixels.recycle()
        }
    }

    @Test fun openingAnotherProjectBindsDefaultSaveAndBothProjectsSurviveActivityRestart() {
        val suffix = System.nanoTime().toString().takeLast(8)
        val nameA = "Red $suffix"
        val nameB = "Blue $suffix"
        val a = ProDocument(listOf(shape("A red layer", Color.RED)))
        val b = ProDocument(listOf(shape("B blue layer", Color.BLUE), shape("B yellow layer", Color.YELLOW, .15f)))
        val editedB = b.copy(layers = listOf(b.layers.first().copy(visible = false), b.layers.last()))
        try {
            assertTrue(ProStore.save(context, nameA, a))
            assertTrue(ProStore.save(context, nameB, b))
            switchTo("Photo editing Pro")
            openProject(nameA)
            assertSaveTarget(nameA)

            val openedB = openProject(nameB)
            rule.openProTool("Layers")
            rule.onNodeWithContentDescription("Hide B blue layer", substring = false)
                .performScrollTo().performClick()
            openSave()
            rule.waitUntil("the visible Save acknowledgement and exact edited B", 15_000) {
                ProStore.load(context, nameB) == editedB &&
                    rule.onNodeWithText("Editable Pro project saved", substring = false).isDisplayed() &&
                    rule.onAllNodesWithText("Save Pro project").fetchSemanticsNodes().isEmpty()
            }

            rule.activityRule.scenario.recreate()
            awaitRestoredSave(nameB, editedB, openedB)
            assertProject(nameA, a, Color.RED)
            assertProject(nameB, editedB, Color.WHITE)
            openProject(nameA)
            rule.onNodeWithText("Layers · A red layer · Shape", substring = false).assertExists()
            assertProject(nameA, a, Color.RED)
            openProject(nameB)
            rule.onNodeWithText("Layers · B blue layer · Shape", substring = false).assertExists()
            rule.selectProLayer("B yellow layer")
            rule.onNodeWithText("Layers · B yellow layer · Shape", substring = false).assertExists()
            assertProject(nameB, editedB, Color.WHITE)
        } finally {
            recovery.retireActive()
            ProStore.delete(context, nameA)
            ProStore.delete(context, nameB)
        }
    }

    @Test fun undoOpenCanonicalCollisionAndNamedDeletionKeepTheSaveTargetExplicit() {
        val suffix = System.nanoTime().toString().takeLast(8)
        val nameA = "Red $suffix"
        val nameB = "Blue $suffix"
        val nameC = "Copy $suffix"
        val a = ProDocument(listOf(shape("A red layer", Color.RED)))
        val b = ProDocument(listOf(shape("B blue layer", Color.BLUE)))
        try {
            assertTrue(ProStore.save(context, nameA, a))
            assertTrue(ProStore.save(context, nameB, b))
            switchTo("Photo editing Pro")
            openProject(nameA)
            openProject(nameB)
            rule.onNodeWithContentDescription("Undo").performClick()
            assertSaveTarget(nameA)
            rule.onNodeWithContentDescription("Redo").performClick()
            assertSaveTarget(nameB)

            openSaveAs()
            saveAs("  Red   $suffix  ")
            val collision = "Replace saved Pro project?"
            rule.waitUntil(10_000) { rule.onAllNodesWithText(collision).fetchSemanticsNodes().isNotEmpty() }
            assertProject(nameA, a, Color.RED)
            val originalTarget = requireNotNull(ProStore.loadNamed(context, nameA)).project
            val confirm = rule.onNodeWithText("Replace project").assertIsDisplayed().assertIsEnabled()
            val cancel = rule.onNodeWithText("Cancel").assertIsDisplayed().assertIsEnabled()
            val oldConfirm = requireNotNull(confirm.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val oldCancel = requireNotNull(cancel.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            cancel.performTouchInput { click(center) }
            waitForDialogToClose(collision)
            openSaveAs()
            saveAs("  Red   $suffix  ")
            rule.waitUntil(10_000) { rule.onAllNodesWithText(collision).fetchSemanticsNodes().isNotEmpty() }
            rule.runOnIdle {
                oldConfirm()
                oldCancel()
            }
            confirm.assertIsDisplayed().assertIsEnabled()
            assertEquals(originalTarget, ProStore.loadNamed(context, nameA)?.project)
            assertProject(nameA, a, Color.RED)
            cancel.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitForDialogToClose(collision)
            waitForDialogToClose("Save Pro project")
            assertSaveTarget(nameB)

            openSaveAs()
            assertNull(ProStore.loadNamed(context, nameC))
            tapSaveWithVisibleKeyboard(nameC)
            val savedNotice = rule.onNodeWithText("Editable Pro project saved", substring = false)
            rule.waitUntil("Save acknowledgement and the exact saved Pro copy", 15_000) {
                savedNotice.isDisplayed() &&
                    rule.onAllNodesWithText("Save Pro project", substring = false).fetchSemanticsNodes().isEmpty() &&
                    ProStore.loadNamed(context, nameC)?.content?.document == b
            }
            assertProject(nameC, b, Color.BLUE)

            val savedCopy = requireNotNull(ProStore.loadNamed(context, nameC)).project
            assertEquals(nameC, savedCopy.name)
            switchTo("Photo editing")
            click("Discard")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Photo ▾", substring = false).fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodes(hasContentDescription("Choose editing workspace") and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
            }
            switchTo("Photo editing Pro")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Photo Pro ▾", substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            val openedCopy = openProject(nameC)
            assertSaveTarget(nameC)
            assertEquals(savedCopy, ProStore.loadNamed(context, nameC)?.project)

            val originalA = requireNotNull(ProStore.loadNamed(context, nameA)).project
            val replacementTitle = "Replace saved Pro project?"
            openSaveAs()
            saveAs("Red $suffix")
            rule.waitUntil(10_000) { rule.onAllNodesWithText(replacementTitle).fetchSemanticsNodes().isNotEmpty() }
            click("Replace project")
            val saveErrors = listOf(
                "Choose a valid project name.",
                "Add a supported layer before saving.",
                "The saved project limit is reached.",
                "This project exceeds the saved edit limit.",
                "The saved project changed.",
                "Could not save.",
                "The work changed. Choose Save again",
                "Working recovery could not be updated."
            )
            try {
                rule.waitUntil("the confirmed replacement of $nameA by the exact blue document", 15_000) {
                    val error = saveErrors.firstOrNull {
                        rule.onAllNodesWithText(it, substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    assertNull("Confirming replacement of $nameA showed: $error", error)
                    val named = ProStore.loadNamed(context, nameA)
                    named != null && named.project.id == originalA.id && named.content.document == b &&
                        savedNotice.isDisplayed() &&
                        rule.onAllNodesWithText(replacementTitle).fetchSemanticsNodes().isEmpty() &&
                        rule.onAllNodesWithText("Save Pro project").fetchSemanticsNodes().isEmpty()
                }
            } catch (timeout: ComposeTimeoutException) {
                Log.i("GzNamedPro", "Replace $nameA: original=$originalA, " +
                    "current=${ProStore.loadNamed(context, nameA)?.project}, dialogs=${rule.fixtureDialogText()}")
                throw timeout
            }
            assertProject(nameA, b, Color.BLUE)
            val replacement = requireNotNull(ProStore.loadNamed(context, nameA)).project
            rule.waitUntil("the acknowledged replacement target $nameA", 15_000) {
                val active = recovery.observe(replacement)
                val pro = active?.state?.pro
                active?.ref?.id == openedCopy.ref.id && pro != null &&
                    pro.ownerId == openedCopy.state.pro?.ownerId && pro.document == b &&
                    pro.baselines[pro.saveTarget.workId]?.savedDocument == b
            }

            rule.onNodeWithText("Options").performClick()
            click("Open project…")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Delete saved project $nameA").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("Delete saved project $nameA").performScrollTo().performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Delete saved Pro project?").fetchSemanticsNodes().isNotEmpty()
            }
            click("Delete saved project")
            rule.waitUntil(15_000) {
                ProStore.load(context, nameA) == null &&
                    rule.onAllNodesWithText("Delete saved Pro project?").fetchSemanticsNodes().isEmpty()
            }
            click("Close")
            assertNull(ProStore.load(context, nameA))
            rule.waitUntil("the same working target unbound by deleting $nameA", 15_000) {
                recovery.observeUnboundAfterDelete(replacement, b) != null
            }
            openSave()
            rule.onNodeWithText("Save").assertIsNotEnabled()
        } finally {
            recovery.retireActive()
            ProStore.delete(context, nameA)
            ProStore.delete(context, nameB)
            ProStore.delete(context, nameC)
        }
    }
}


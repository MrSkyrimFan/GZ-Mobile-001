package com.greenezone.gzphotoeditor

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.Look
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.ui.EditTab
import com.greenezone.gzphotoeditor.ui.EditorDock
import com.greenezone.gzphotoeditor.ui.ExportDialog
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoFirstUiTest {
    @After fun removeWorkingSessionFixture() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.filesDir, "native-work-v1").deleteRecursively()
    }
    @get:Rule val rule = createComposeRule()

    @Test fun workspaceMenuSeparatesModesAndKeepsVideoDisabled() {
        rule.setContent { MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen() } }
        rule.onNodeWithContentDescription("Choose editing workspace").performClick()
        rule.onNodeWithText("Photo editing Pro").assertExists()
        rule.onNodeWithText("Collage maker").assertExists()
        rule.onNodeWithText("GIF maker").assertExists()
        rule.onNodeWithText("Video editing · Coming soon").assertExists()
        rule.onNodeWithText("Photo editing Pro").performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Open a photo or create a canvas from Options.").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("New Photo", substring = false).assertExists()
        rule.onNodeWithText("New Canvas", substring = false).assertExists()
        rule.onNodeWithText("New / Open media…").assertDoesNotExist()
        rule.onNodeWithText("Back to Options").assertDoesNotExist()
    }

    @Test fun proCreatesShapesWithoutOfferingTextFromCleanCanvas() {
        var lastDocument = com.greenezone.gzphotoeditor.editor.ProDocument()
        rule.setContent {
            var editable by remember {
                mutableStateOf(com.greenezone.gzphotoeditor.editor.ProDocument())
            }
            lastDocument = editable
            MaterialTheme(colorScheme = darkColorScheme()) {
                com.greenezone.gzphotoeditor.ui.ProWorkspaceScreen(
                    document = editable,
                    onDocument = { editable = it },
                    onBack = {},
                    onSwitch = {}
                )
            }
        }
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("New Canvas", substring = false).performClick()
        rule.openProTool("Layers")
        rule.onNodeWithText("+ Add layer", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Paint layer", substring = false).performScrollTo().performClick()
        rule.openProTool("Layers")
        rule.onNodeWithText("+ Add layer", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Words / Text").assertDoesNotExist()
        rule.onNodeWithText("Shape layer", substring = false).performScrollTo().performClick()
        rule.onNodeWithText("Shapes · Shape layer 2 · Shape", substring = false).assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(2, lastDocument.layers.size)
            assertEquals(com.greenezone.gzphotoeditor.editor.ProLayerKind.DRAWING,
                lastDocument.layers[0].kind)
            assertEquals(com.greenezone.gzphotoeditor.editor.ProLayerKind.SHAPE,
                lastDocument.layers[1].kind)
        }
    }

    @Test fun proUsesItsOwnPhotoshopToolStripAndCenterActuallyMovesALayer() {
        var last = com.greenezone.gzphotoeditor.editor.ProDocument()
        rule.setContent {
            var doc by remember {
                mutableStateOf(com.greenezone.gzphotoeditor.editor.ProDocument(
                    listOf(com.greenezone.gzphotoeditor.editor.ProLayer(
                        uri = "", name = "Shape",
                        kind = com.greenezone.gzphotoeditor.editor.ProLayerKind.SHAPE,
                        x = .2f, y = .8f,
                        edits = com.greenezone.gzphotoeditor.editor.EditDocument(
                            creative = com.greenezone.gzphotoeditor.editor.CreativeDocument(
                                shapes = listOf(
                                    com.greenezone.gzphotoeditor.editor.ShapeOverlay()
                                )
                            )
                        )
                    ))
                ))
            }
            last = doc
            MaterialTheme(colorScheme = darkColorScheme()) {
                com.greenezone.gzphotoeditor.ui.ProWorkspaceScreen(
                    document = doc,
                    onDocument = { doc = it },
                    onBack = {},
                    onSwitch = {}
                )
            }
        }
        rule.openProTool("Select & mask")
        rule.onNodeWithTag("pro-tool-strip").assertIsDisplayed()
        rule.onNodeWithText("Select", substring = false).assertIsDisplayed()
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        rule.openProTool("Clone & repair")
        rule.onNodeWithText("Repair", substring = false).assertIsDisplayed()
        rule.openProTool("Transform")
        rule.onNodeWithText("Center on canvas", substring = false).performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(.5f, last.layers[0].x, .001f)
            assertEquals(.5f, last.layers[0].y, .001f)
        }
        rule.onNodeWithText("Looks").assertDoesNotExist()
        rule.onNodeWithText("Exposure").assertDoesNotExist()
        rule.onNodeWithText("Edit photo").assertDoesNotExist()
    }

    @Test fun videoGifLandingAsksOnlyForOneVideo() {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                com.greenezone.gzphotoeditor.ui.VideoGifScreen(
                    document = com.greenezone.gzphotoeditor.editor.GifDocument(),
                    onDocument = {},
                    onBack = {},
                    onSwitch = {},
                    onOpenLegacyPhotoProject = {}
                )
            }
        }
        rule.onNodeWithText("Select one video to turn into a GIF").assertIsDisplayed()
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText("Open project…").assertExists()
        rule.onNodeWithText("Open video…").assertIsDisplayed()
        rule.onNodeWithText("Open GIF…").assertExists()
        rule.onNodeWithText("Add photos…").assertDoesNotExist()
        rule.onNodeWithText("Back to Options").assertDoesNotExist()
        rule.onNodeWithText("Instead: animate multiple photos").assertDoesNotExist()
    }

    @Test fun firstOpenExplainsHowToStartWithoutTinyPreview() {
        rule.setContent { MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen() } }
        rule.onNodeWithText("Choose Options → New Photo to begin.").assertIsDisplayed()
        rule.onNodeWithText("© 2026 Greenezone Software LLC").assertExists()
    }

    @Test fun swipableLooksStartAtNoneAndSelectingGoldenChangesGrade() {
        var selected = ""
        var result = Grade()
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                EditorDock(
                    tab = EditTab.LOOKS,
                    onTab = {},
                    document = EditDocument(),
                    original = null,
                    thumbnails = emptyList(),
                    savedLooks = emptyList(),
                    activeLook = "none",
                    busy = false,
                    selectedPrivacyIndex = 0,
                    onSelectPrivacy = {},
                    onAddPrivacy = {},
                    onDeletePrivacy = {},
                    onUndoPrivacyStroke = {},
                    onClearPrivacy = {},
                    onCommit = {},
                    onSlide = {},
                    onSlideFinished = {},
                    onSelectLook = { key, grade -> selected = key; result = grade },
                    onAutoTone = {},
                    onAutoWB = {},
                    onSaveLook = {},
                    onSaveProject = {},
                    onProjects = {},
                    onOpen = {}
                )
            }
        }
        rule.onNodeWithText("None").assertIsDisplayed()
        rule.onNodeWithText("Golden").performClick()
        rule.runOnIdle {
            assertEquals("preset-1", selected)
            assertNotEquals(Grade(), result)
        }
    }

    @Test fun privacyPanelShowsBlurToolWithoutOpeningLongSliderList() {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                EditorDock(
                    tab = EditTab.PRIVACY,
                    onTab = {},
                    document = EditDocument(),
                    original = null,
                    thumbnails = emptyList(),
                    savedLooks = emptyList(),
                    activeLook = "none",
                    busy = false,
                    selectedPrivacyIndex = 0,
                    onSelectPrivacy = {},
                    onAddPrivacy = {},
                    onDeletePrivacy = {},
                    onUndoPrivacyStroke = {},
                    onClearPrivacy = {},
                    onCommit = {},
                    onSlide = {},
                    onSlideFinished = {},
                    onSelectLook = { _, _ -> },
                    onAutoTone = {},
                    onAutoWB = {},
                    onSaveLook = {},
                    onSaveProject = {},
                    onProjects = {},
                    onOpen = {}
                )
            }
        }
        rule.onNodeWithText("+ Blur").assertIsDisplayed()
    }

    @Test fun privacyLimitExplainsWhyAddToolsReturnOnlyAfterRemovingALayer() {
        val layers = List(12) { index ->
            PrivacyEdit(kind = PrivacyKind.BLACK_BAR, centerX = (index + 1) / 14f)
        }
        var document by mutableStateOf(EditDocument(privacy = layers))
        var selected by mutableStateOf(0)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Fixture(EditTab.PRIVACY, document,
                    selectedPrivacy = selected,
                    onSelectPrivacy = { selected = it },
                    onRemovePrivacy = {
                        val remaining = document.privacy.filterIndexed { index, _ -> index != selected }
                        document = document.copy(privacy = remaining)
                        selected = selected.coerceIn(0, remaining.lastIndex.coerceAtLeast(0))
                    })
            }
        }
        val edits = hasTestTag("privacy-edits")
        val row = rule.onNode(edits)
        fun privacyControl(label: String): SemanticsNodeInteraction {
            val title = hasText(label, substring = false)
            row.performScrollToNode(title)
            return rule.onNode(title and hasAnyAncestor(edits)).assertIsDisplayed()
        }
        val guidance = rule.onNodeWithText(
            "Limit of 12 privacy layers reached. Remove one to add another.", substring = false
        )
        guidance.assertIsDisplayed()
        val addLabels = listOf("+ Blur", "+ Blur brush", "+ Pixelate", "+ Black bar", "+ Black brush", "+ Cover")
        val anyAdd = addLabels.map { hasText(it, substring = false) }.reduce { alternatives, choice ->
            alternatives or choice
        }
        val missingAdd = assertThrows(AssertionError::class.java) { row.performScrollToNode(anyAdd) }
        assertTrue(missingAdd.message.orEmpty().contains("No node found that matches"))
        privacyControl("Black bar 2").assertIsEnabled().performTouchInput { click(center) }
        privacyControl("Black bar 2").assertIsSelected()
        privacyControl("Remove").assertIsEnabled().performTouchInput { click(center) }

        rule.runOnIdle { assertEquals(layers.filterIndexed { index, _ -> index != 1 }, document.privacy) }
        guidance.assertDoesNotExist()
        addLabels.forEach { privacyControl(it).assertIsEnabled() }
    }

    @Composable
    private fun Fixture(
        tab: EditTab,
        document: EditDocument = EditDocument(),
        onCommit: (EditDocument) -> Unit = {},
        selectedPrivacy: Int = 0,
        onSelectPrivacy: (Int) -> Unit = {},
        onRemovePrivacy: () -> Unit = {},
        onAddWords: () -> Unit = {}
    ) {
        EditorDock(
            tab = tab,
            onTab = {},
            document = document,
            original = null,
            thumbnails = emptyList(),
            savedLooks = emptyList(),
            activeLook = "none",
            busy = false,
            selectedPrivacyIndex = selectedPrivacy,
            onSelectPrivacy = onSelectPrivacy,
            onAddPrivacy = {},
            onDeletePrivacy = onRemovePrivacy,
            onUndoPrivacyStroke = {},
            onClearPrivacy = {},
            onCommit = onCommit,
            onSlide = {},
            onSlideFinished = {},
            onSelectLook = { _, _ -> },
            onAutoTone = {},
            onAutoWB = {},
            onSaveLook = {},
            onSaveProject = {},
            onProjects = {},
            onOpen = {},
            onNewText = onAddWords,
            cropImageWidth = 1200,
            cropImageHeight = 900
        )
    }

    @Test fun textToolsExposeEditableFontsAndAddText() {
        var created = false
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Fixture(
                    EditTab.TEXT,
                    EditDocument(creative = CreativeDocument(
                        text = listOf(TextOverlay(content = "Test caption"))
                    )),
                    onAddWords = { created = true }
                )
            }
        }
        rule.onNodeWithText("+ Add text").performClick()
        rule.onNodeWithText("Modern").assertIsDisplayed()
        rule.runOnIdle { assertEquals(true, created) }
    }

    @Test fun drawingShowsBrushEraserAndShapeSelection() {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Fixture(EditTab.DRAW)
            }
        }
        rule.onNodeWithText("Brush").assertIsDisplayed()
        rule.onNodeWithText("Eraser").performClick()
        rule.onNodeWithText("Brush thickness").assertExists()
    }

    @Test fun manualCropPresetCreatesEditableAspectFrame() {
        var value: EditDocument? = null
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Fixture(EditTab.CROP, onCommit = { value = it })
            }
        }
        rule.onNodeWithText("1:1").performClick()
        rule.runOnIdle {
            val changed = value
            assertEquals(CropRatio.SQUARE, changed?.crop)
            assertEquals(true, changed?.cropFrame != null)
        }
    }

    @Test fun exportHasSeparateFormatAndPlatformDropdowns() {
        rule.setContent {
            var settings by remember { mutableStateOf(ExportSettings()) }
            MaterialTheme(colorScheme = darkColorScheme()) {
                ExportDialog(settings,
                    onSettings = { settings = it },
                    onSave = {},
                    onDismiss = {})
            }
        }
        rule.onNodeWithText("FILE FORMAT").assertIsDisplayed()
        rule.onNodeWithText("SOCIAL PLATFORM / DIMENSIONS").assertIsDisplayed()
        rule.onNodeWithText("JPEG · JPG  ▾").performClick()
        rule.onNodeWithText("PNG · Lossless").performClick()
        rule.onNodeWithText("Save PNG").assertExists()
    }

    @Test fun homeScreenOpensAndClosesCollageWithoutChangingPhotoEditor() {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PhotoEditorScreen()
            }
        }
        rule.onNodeWithText("Choose Options → New Photo to begin.").assertIsDisplayed()
        rule.onNodeWithText("Create collage").assertDoesNotExist()
        rule.onNodeWithContentDescription("Choose editing workspace").performClick()
        rule.onNodeWithText("Collage maker").performClick()
        rule.onNodeWithText("Collage").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Choose Options → New Photo to begin.").assertIsDisplayed()
    }

    @Test fun selectingLightToolShowsOneSliderAtATime() {
        rule.setContent {
            var tab by remember { mutableStateOf(EditTab.LOOKS) }
            var edits by remember { mutableStateOf(EditDocument()) }
            MaterialTheme(colorScheme = darkColorScheme()) {
                EditorDock(
                    tab = tab,
                    onTab = { tab = it },
                    document = edits,
                    original = null,
                    thumbnails = emptyList(),
                    savedLooks = emptyList(),
                    activeLook = "none",
                    busy = false,
                    selectedPrivacyIndex = 0,
                    onSelectPrivacy = {},
                    onAddPrivacy = {},
                    onDeletePrivacy = {},
                    onUndoPrivacyStroke = {},
                    onClearPrivacy = {},
                    onCommit = { edits = it },
                    onSlide = { edits = it },
                    onSlideFinished = {},
                    onSelectLook = { _, grade -> edits = edits.copy(grade = grade) },
                    onAutoTone = {},
                    onAutoWB = {},
                    onSaveLook = {},
                    onSaveProject = {},
                    onProjects = {},
                    onOpen = {}
                )
            }
        }
        rule.onNodeWithText("Light").performClick()
        rule.onNodeWithContentDescription("Adjust Exposure").assertExists()
        rule.onNodeWithText("Reset").assertIsDisplayed()
        rule.onNodeWithContentDescription("Adjust Contrast").assertDoesNotExist()
        rule.onAllNodesWithText("Contrast")[0].performClick()
        rule.onNodeWithContentDescription("Adjust Contrast").assertExists()
        rule.onNodeWithContentDescription("Adjust Exposure").assertDoesNotExist()
    }
}

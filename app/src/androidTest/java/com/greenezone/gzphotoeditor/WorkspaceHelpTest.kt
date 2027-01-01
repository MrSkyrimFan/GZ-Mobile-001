package com.greenezone.gzphotoeditor

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.greenezone.gzphotoeditor.ui.EditorWorkspaceHeader
import com.greenezone.gzphotoeditor.ui.GifHelpDialog
import com.greenezone.gzphotoeditor.ui.PhotoHelpDialog
import com.greenezone.gzphotoeditor.ui.ProHelpDialog
import com.greenezone.gzphotoeditor.ui.WorkspaceCommand
import com.greenezone.gzphotoeditor.ui.WorkspaceCommandId
import com.greenezone.gzphotoeditor.ui.WorkspaceMode
import org.junit.Rule
import org.junit.Test

class WorkspaceHelpTest {
    @get:Rule val rule = createComposeRule()

    @Test fun aUserCanFindFeatherInstructionsAndReturnToFilteredTopics() {
        rule.setContent { MaterialTheme { ProHelpDialog {} } }
        rule.onNode(hasSetTextAction()).performTextInput("feather")
        rule.onNodeWithText("Cut out part of a photo").performClick()
        rule.onNodeWithText("Increase Feather", substring = true).assertExists()
        rule.onNodeWithText("All topics").performClick()
        rule.onNodeWithText("Cut out part of a photo").assertExists()
        rule.onNodeWithText("Build and arrange a layer stack").assertDoesNotExist()
    }

    @Test fun proAndGifHelpShowTheSupportedCommandsAndSources() {
        rule.setContent {
            MaterialTheme {
                var workspace by remember { mutableStateOf(WorkspaceMode.PRO) }
                var options by remember { mutableStateOf(false) }
                var help by remember { mutableStateOf(false) }
                EditorWorkspaceHeader(
                    workspace = workspace,
                    commands = listOf(WorkspaceCommand(WorkspaceCommandId.HELP, "Help") { help = true }),
                    canUndo = false,
                    canRedo = false,
                    onUndo = {},
                    onRedo = {},
                    onChooseWorkspace = { workspace = it },
                    menuExpanded = options,
                    onMenuExpandedChange = { options = it }
                )
                if (help) {
                    if (workspace == WorkspaceMode.GIF) GifHelpDialog { help = false }
                    else ProHelpDialog { help = false }
                }
            }
        }

        fun openHelp() {
            rule.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled().performClick()
            rule.onNodeWithTag("workspace-command-help").assertIsDisplayed().assertIsEnabled().performClick()
        }

        fun openTopic(title: String) {
            rule.onNodeWithText(title, substring = false).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performClick()
        }

        fun visibleHelp(text: String) {
            rule.onNodeWithText(text, substring = true).performScrollTo().assertIsDisplayed()
        }

        openHelp()
        rule.onNodeWithText("Photo Pro help", substring = false).assertIsDisplayed()
        openTopic("Leave Pro or delete current work")
        visibleHelp("Options → Reset all edits restores image layers to their original placement")
        visibleHelp("Undo restores the previous composition.")
        visibleHelp("Options → Delete clears the current composition and its working history.")
        visibleHelp("Confirm to return to an empty workspace. Your original photos and named projects stay on your phone.")
        rule.onNodeWithText("All topics", substring = false).performClick()

        openTopic("Save a project and export a copy")
        visibleHelp("Options → Save project to keep layers, masks and adjustments editable.")
        visibleHelp("Options → Export image… writes a flattened copy.")
        visibleHelp("Export OpenRaster… and Export PSD… keep separate raster layers.")
        visibleHelp("Export Pro package… includes the editable project and originals.")
        visibleHelp("Export linked Pro file… needs matching originals to reopen.")
        visibleHelp("choose Relink original… and select the matching original to keep the layer edits.")
        visibleHelp("Use Replace image when available to choose a replacement photo.")
        rule.onNodeWithText("Close", substring = false).performClick()

        rule.onNodeWithContentDescription("Choose editing workspace").assertIsDisplayed()
            .assertIsEnabled().performClick()
        rule.onNodeWithText("Make GIFs from a video, an animated GIF or a photo sequence", substring = false)
            .performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("GIF maker", substring = false).assertIsDisplayed().assertIsEnabled().performClick()
        rule.onNodeWithText("GIF ▾", substring = false).assertIsDisplayed()

        openHelp()
        rule.onNodeWithText("GIF maker help", substring = false).assertIsDisplayed()
        openTopic("Convert a video as it was shot")
        visibleHelp("Options → Open video…")
        rule.onNodeWithText("All topics", substring = false).performClick()
        openTopic("Edit a GIF you already have")
        visibleHelp("Options → Open GIF…")
        rule.onNodeWithText("All topics", substring = false).performClick()
        openTopic("Reopen a photo sequence")
        visibleHelp("Options → New photo sequence")
        visibleHelp("Options → Add photos…")
        visibleHelp("Options → Open project… to reopen a saved photo sequence.")
    }

    @Test fun photoHelpExplainsExportRoutesAndReturnsToFilteredTopics() {
        var dismissed = false
        rule.setContent { MaterialTheme { PhotoHelpDialog { dismissed = true } } }
        rule.onNodeWithText("Photo editing help", substring = false).assertIsDisplayed()
        rule.onNodeWithText("Work on the photo at full size", substring = false).performClick()
        rule.onNodeWithText("If no photo is open, choose Options → New Photo", substring = true)
            .assertExists()
        rule.onNodeWithText("If Help is disabled, wait for the current operation or finish the gesture", substring = true)
            .assertExists()
        rule.onNodeWithText("When Fit canvas is shown, use it to return to the whole photo", substring = true)
            .assertExists()
        rule.onNodeWithText("All topics", substring = false).performClick()

        rule.onNode(hasSetTextAction()).performTextInput("tone-mapped SDR")
        val saveTopic = "Save a look, project or finished image"
        rule.onNodeWithText(saveTopic, substring = false).performScrollTo().performClick()
        listOf(
            "Use Options → Export image… for an ordinary standalone copy",
            "Fit preserves the whole photo and Fill can crop the edges",
            "In a collage photo, Options → Save photo project keeps the photo editable",
            "Save project as… creates a separate named project when you use an unused name",
            "Save photo project as… creates a separate named photo project when you use an unused name",
            "If the name already exists, choose Replace to replace the saved project or Cancel to keep it",
            "After Done returns you to the collage, choose Options → Export image… in the collage",
            "For HDR, choose Export HDR PQ PNG… for HDR or Export tone-mapped SDR… for SDR",
            "For other precision photos, Export image… writes a 16-bit PNG",
            "Choose Export 16-bit TIFF… for TIFF"
        ).forEach { text -> rule.onNodeWithText(text, substring = true).assertExists() }

        rule.onNodeWithText("All topics", substring = false).performClick()
        rule.onNodeWithText(saveTopic, substring = false).assertExists()
        rule.onNodeWithText("Work on the photo at full size", substring = false).assertDoesNotExist()
        rule.onNodeWithText("Close", substring = false).performClick()
        rule.runOnIdle { check(dismissed) }
    }
}

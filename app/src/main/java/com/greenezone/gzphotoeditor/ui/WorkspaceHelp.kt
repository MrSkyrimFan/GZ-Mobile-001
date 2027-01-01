package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private class HelpTopic(val title: String, vararg val steps: String)

private val proTopics = listOf(
    HelpTopic("Edit with the canvas clear",
        "Choose your tool and its settings. Tap the canvas once to hide the panels. Your active tool stays ready.",
        "Drag with one finger to paint, move an object or draw a selection. Pinch with two fingers to zoom and pan around details.",
        "Tap the canvas again to restore the panels. Choose Fit canvas to return to the whole composition."),
    HelpTopic("Build and arrange a layer stack",
        "Choose Options → New Photo to start with a photo or New Canvas to start blank. Choose Add layer → Add Photo to insert another photo into the current composition.",
        "Select the layer you want to work on. If objects overlap, select the one you need in the stack.",
        "Move a layer above another to cover it, or behind to reveal the upper layer. Use Hide and Show to compare. Duplicate an image or shape layer before trying a different treatment."),
    HelpTopic("Position and align an object",
        "A new shape is selected and ready to move. Drag its body, use a corner handle to resize it uniformly, or use the rotation handle.",
        "Open Transform for precise position, scale and angle. Center on canvas returns the object to the middle. Pinching changes your view of the canvas."),
    HelpTopic("Cut out part of a photo",
        "Select the image layer, then choose Select. Drag from one corner to the opposite corner for a rectangle or ellipse. For Freehand, trace the area with one continuous drag.",
        "Choose Apply layer mask. To make a window through the layer, choose Invert mask. The layer below shows through the hidden area. Increase Feather to soften the edge. A new image mask follows the photo when you move, rotate or scale it.",
        "Remove mask brings the whole layer back. To try another outline, draw it and apply it to replace the current mask."),
    HelpTopic("Correct color in one area",
        "Open Adjustments. To grade one photo, select its image layer. To grade a composite, add an adjustment layer above the elements you want to affect.",
        "Start with Light for exposure, highlights and shadows. Use Color mixer to target a single hue family. In Curves, choose RGB or a color channel, select a tonal point and move its slider.",
        "To limit the grade to a face or sky, select the adjustment layer, draw a selection in Select, and apply it. In Mask, Invert mask swaps which area receives the grade."),
    HelpTopic("Clone a detail or soften a blemish",
        "Select the image that contains the detail and open Repair. Pinch to zoom in. Set a radius slightly wider than the spot.",
        "In Clone stamp, hold on clean texture to sample it, then hold on the area you want to replace. Choose nearby texture with similar light and grain.",
        "Use Soft repair and a lower strength for a gentler result. Undo last repair removes the most recent mark. Reset source lets you pick a different sample."),
    HelpTopic("Paint, erase and add lettering",
        "Add a brush layer. Choose size, opacity and color. Hold on the canvas to sample a color, or enter a hex color. Drag to paint. Eraser removes strokes from that drawing layer. The photo underneath stays intact.",
        "Add a shape layer to make an arrow, outline or filled shape. Use Regular Photo to author text. Text layers in older Pro projects remain visible when you reopen or export those projects."),
    HelpTopic("Blend a texture or apply an effect",
        "Place a texture photo above your image and open Layers → Layer properties. The panel names the layer or canvas below. Modes affect the pixels where the layers overlap. Screen and Overlay can turn a layer white over an opaque white canvas.",
        "Choose Normal in the Blend mode selector to return to the selected layer's regular colors. Layer opacity controls how much of that layer shows. Each layer retains its own mode and opacity."),
    HelpTopic("Save a project and export a copy",
        "Use Options → Save project to keep layers, masks and adjustments editable. Save project as… creates a separate named project. Keep the original photos accessible. Use Options → Open project… to resume.",
        "Options → Export image… writes a flattened copy. Choose PNG to keep transparency. For a specific output size, choose its preset. Fit keeps the whole composition and Fill crops its edges.",
        "Export OpenRaster… and Export PSD… keep separate raster layers. Export Pro package… includes the editable project and originals. Export linked Pro file… needs matching originals to reopen.",
        "For an eligible linked image layer, choose Relink original… and select the matching original to keep the layer edits. Use Replace image when available to choose a replacement photo."),
    HelpTopic("Leave Pro or delete current work",
        "Use Back to return to the previous workspace. Unsaved work offers Save, Discard or Cancel. Discard restores the last saved project or this document’s entry state. Back first restores hidden controls or clears an unapplied selection or clone source.",
        "Options → Reset all edits restores image layers to their original placement and removes non-photo layers. Undo restores the previous composition.",
        "Options → Delete clears the current composition and its working history. Confirm to return to an empty workspace. Your original photos and named projects stay on your phone.")
)

private val gifTopics = listOf(
    HelpTopic("Convert a video as it was shot",
        "Choose Options → Open video… and select a video. To keep its framing and timing, leave the adjustments at their defaults. Press Play to review it, then choose Options → Export GIF… and pick a destination.",
        "GIF holds up to 256 colors per frame, stores delays in hundredths of a second, and has no audio. A smooth sky or subtle skin tones can look different from the source video."),
    HelpTopic("Trim, reverse and preview",
        "Use the trim controls to choose the part you want. Scrub through the result to check the first and last visible frames.",
        "Turn on Reverse to start at the end of the selected clip and work backward. Press Play to check the motion. Turn Reverse off to restore forward playback.",
        "For a shorter or slower action, change the trim or speed. Frame rate controls how often a new picture is sampled. At a lower frame rate, quick movements become less smooth."),
    HelpTopic("Repeat or play once",
        "Choose the repeat setting in Playback. Play once is useful when the final frame should hold. Use looping for motion you want to repeat.",
        "For a smoother loop, scrub the start and end until the subject has a similar position at both ends. Preview a complete cycle before saving."),
    HelpTopic("Touch up an entire clip",
        "Open Adjust and choose Light to recover shadows or pull down bright highlights. Use Color for white balance and saturation. The edit applies across the clip.",
        "For a selective color change, open Mix, pick the color and adjust Hue, Saturation or Luminance. Use Curves for more control over shadows, midtones or highlights.",
        "Play through both bright and dark frames to check the result. Use the control’s Reset to return it to neutral."),
    HelpTopic("Add a look or a caption",
        "Choose a Look to apply a preset to the clip, then inspect several frames. Use Undo to take back a change.",
        "Open Caption, enter your words, and adjust placement and size. Scrub the clip to check that the caption stays readable over changing backgrounds."),
    HelpTopic("Resize, rotate or crop the frame",
        "Keep the original aspect and size to preserve the source framing. To make a square or portrait GIF, choose that aspect in Canvas.",
        "Fit keeps the whole image inside the frame. Fill crops the edges to cover it. Check faces and captions near the borders. Use rotation or mirroring only when you want to change orientation."),
    HelpTopic("Edit a GIF you already have",
        "Choose Options → Open GIF… and select the animated file. Preview its frames, then change timing, direction, color or caption as needed.",
        "Options → Export GIF… writes an animated copy. Save a project as well if you want to revisit your adjustments later. Keep the source file available."),
    HelpTopic("Reopen a photo sequence",
        "Choose Options → New photo sequence and pick your photos. Use Options → Add photos… to add to the open sequence.",
        "Use Options → Open project… to reopen a saved photo sequence. In Photos, select a frame and use Earlier or Later to change its place.",
        "Timing sets the duration of each photo. Use Play to check the order, then save the project to keep it editable or export an animated GIF."),
    HelpTopic("Reduce file size or finish a large export",
        "Duration, frame rate and dimensions drive GIF file size. Trim unused footage first. For a smaller file, choose a smaller output size or lower frame rate and check the preview.",
        "If export asks for a smaller job, keep your project and choose which setting to reduce. Save to a writable destination with room for the finished animation.")
)

private val photoTopics = listOf(
    HelpTopic("Work on the photo at full size",
        "If no photo is open, choose Options → New Photo. With a photo open, use Tools to choose editing controls. Tap the image to hide or restore the controls.",
        "Pinch to inspect detail. When Fit canvas is shown, use it to return to the whole photo. Use Before to compare, then Edited to return. If Help is disabled, wait for the current operation or finish the gesture. Finish or dismiss any open picker or prompt first."),
    HelpTopic("Balance light and color",
        "For a standard photo, use Light to adjust Exposure for the whole photo, Highlights for bright regions, and Shadows for dark regions.",
        "In standard Color, use Temperature and Tint to correct a cast. Mix changes one color family and Curves adjusts tones in RGB or one channel. In Develop, use Color mixer, Master curve or RGB curves."),
    HelpTopic("Blur or cover a private detail",
        "In the standard photo tools, open Blur & cover to obscure a face or detail. Position a region or paint with a brush. Inspect the entire area before exporting."),
    HelpTopic("Save a look, project or finished image",
        "For a standard photo, Looks → Save my look stores the grade. In standalone Photo, Options → Save project keeps the photo editable. " +
            "Save project as… creates a separate named project when you use an unused name. In a collage photo, Options → Save photo project keeps the photo editable. " +
            "Save photo project as… creates a separate named photo project when you use an unused name. If the name already exists, choose Replace to replace the saved project or Cancel to keep it. Keep the original photo on your device.",
        "Use Options → Export image… for an ordinary standalone copy. For fixed dimensions, choose a preset or custom size. Fit preserves the whole photo and Fill can crop the edges.\n" +
            "After Done returns you to the collage, choose Options → Export image… in the collage.\n" +
            "For HDR, choose Export HDR PQ PNG… for HDR or Export tone-mapped SDR… for SDR. For other precision photos, Export image… writes a 16-bit PNG. Choose Export 16-bit TIFF… for TIFF.")
)

@Composable
internal fun ProHelpDialog(onDismiss: () -> Unit) = HelpDialog("Photo Pro help", proTopics, onDismiss)

@Composable
internal fun GifHelpDialog(onDismiss: () -> Unit) = HelpDialog("GIF maker help", gifTopics, onDismiss)

@Composable
internal fun PhotoHelpDialog(onDismiss: () -> Unit) = HelpDialog("Photo editing help", photoTopics, onDismiss)

@Composable
private fun HelpDialog(title: String, topics: List<HelpTopic>, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selection by rememberSaveable { mutableStateOf<String?>(null) }
    val current = topics.find { it.title == selection }
    val back = { if (current == null) onDismiss() else selection = null }
    AlertDialog(
        onDismissRequest = back,
        title = { Text(current?.title ?: title, color = EditorWhite) },
        text = {
            key(selection) {
                Column(Modifier.heightIn(max = 410.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (current == null) {
                        OutlinedTextField(value = query, onValueChange = { query = it },
                            singleLine = true, label = { Text("Search help") },
                            modifier = Modifier.fillMaxWidth())
                        val matches = topics.filter { topic ->
                            topic.title.contains(query.trim(), true) ||
                                topic.steps.any { it.contains(query.trim(), true) }
                        }
                        matches.forEach { topic ->
                            TextButton(onClick = { selection = topic.title }) {
                                Text(topic.title, color = EditorMint, modifier = Modifier.fillMaxWidth())
                            }
                        }
                        if (matches.isEmpty()) Text("No matching topics. Try a tool name.",
                            color = EditorMuted)
                    } else {
                        current.steps.forEachIndexed { i, step ->
                            Text("Step ${i + 1}", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = EditorMint)
                            Text(step, color = EditorWhite, fontSize = 15.sp, lineHeight = 21.sp)
                        }
                    }
                }
            }
        },
        dismissButton = if (current == null) null else ({ TextButton(onClick = { selection = null }) {
            Text("All topics", color = EditorWhite)
        } }),
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = EditorMint) } }
    )
}

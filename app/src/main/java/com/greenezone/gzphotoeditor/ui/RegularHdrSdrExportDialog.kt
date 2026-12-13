package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularHdrLinearSource
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularHdrWhitePoint
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.editor.RegularProofWarningRange
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.hdrSdrJpegSettings
import com.greenezone.gzphotoeditor.editor.toneMappedSdrJpegProxy
import com.greenezone.gzphotoeditor.editor.toneMappedSdrProxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private class HdrSdrFormat(val value: ImageExportFormat)

private class HdrSdrSelection(
    val whitePoint: RegularHdrWhitePoint,
    val profile: RegularWorkingProfile,
    val markOutsideSrgb: Boolean = false,
    val warningRange: RegularProofWarningRange = RegularProofWarningRange.BOTH
)

private class HdrSdrResize(val selection: HdrSdrSelection, val format: HdrSdrFormat)

private fun RegularProofWarningRange.srgbProjectionLabel(): String = when (this) {
    RegularProofWarningRange.BOTH -> label
    RegularProofWarningRange.ABOVE_WHITE -> "Above sRGB white"
    RegularProofWarningRange.BELOW_BLACK -> "Below sRGB black"
}

@Composable
internal fun RegularHdrSdrExportDialog(
    source: RegularHdrLinearSource, document: EditDocument, customPixelLimit: Long, onDismiss: () -> Unit,
    onExport: (RegularHdrWhitePoint, PrecisionTiff16.ColorSpace, ImageExportFormat, ExportSettings?, RegularJpegRights?) -> Unit
) {
    val context = LocalContext.current
    var choice by remember(source.identity, document) {
        mutableStateOf(HdrSdrSelection(RegularHdrWhitePoint.FOUR, RegularWorkingProfile.SRGB))
    }
    var format by remember(source.identity, document) { mutableStateOf(HdrSdrFormat(ImageExportFormat.PNG)) }
    val selectedFormat = format
    val selected = choice
    val jpegSettings = if (selectedFormat.value == ImageExportFormat.JPEG) {
        hdrSdrJpegSettings(source.identity.width, source.identity.height)
    } else null
    val outputSpace = if (jpegSettings == null) selected.profile.space else PrecisionTiff16.ColorSpace.SRGB
    var resize by remember(source.identity, document) { mutableStateOf<HdrSdrResize?>(null) }
    var proof by remember(source.identity, document, selected, jpegSettings) { mutableStateOf<ImageBitmap?>(null) }
    var problem by remember(source.identity, document, selected, jpegSettings) { mutableStateOf<String?>(null) }

    LaunchedEffect(source.identity, document, selected, jpegSettings) {
        var unclaimed: Bitmap? = null
        try {
            val rendered = withContext(Dispatchers.Default) {
                val task = currentCoroutineContext()
                val raster = if (jpegSettings == null) {
                    source.toneMappedSdrProxy(
                        512, document, selected.whitePoint, context.cacheDir, selected.profile.space,
                        markOutsideSrgb = selected.markOutsideSrgb, warningRange = selected.warningRange
                    ) { task.ensureActive() }
                } else {
                    source.toneMappedSdrJpegProxy(512, document, selected.whitePoint, context.cacheDir, jpegSettings) {
                        task.ensureActive()
                    }
                }
                task.ensureActive()
                Bitmap.createBitmap(raster.straightArgb, raster.width, raster.height, Bitmap.Config.ARGB_8888)
                    .also { unclaimed = it }
            }
            currentCoroutineContext().ensureActive()
            proof = rendered.asImageBitmap()
            unclaimed = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            currentCoroutineContext().ensureActive()
            problem = "There is not enough memory for the SDR proof."
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            problem = "Could not render the SDR proof."
        } finally {
            unclaimed?.recycle()
        }
    }

    val resizeRequest = resize
    if (resizeRequest != null) {
        key(resizeRequest) {
            val requested = resizeRequest.selection
            RegularSizedNativeExportDialog(
                initialColorSpace = requested.profile.space,
                customPixelLimit = customPixelLimit,
                onClose = { if (resize === resizeRequest) resize = null },
                fixedFormat = resizeRequest.format.value,
                allowProfileChoice = false
            ) { settings, colorSpace, rights, _ ->
                if (resize === resizeRequest && requested === choice && resizeRequest.format === format) {
                    resize = null
                    onExport(requested.whitePoint, colorSpace, resizeRequest.format.value, settings, rights)
                }
            }
        }
        return
    }

    AlertDialog(
        onDismissRequest = { if (resize == null) onDismiss() },
        title = { Text("Export tone-mapped SDR") },
        text = {
            Column(Modifier.heightIn(max = 390.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val sourceDescription = if (source is RegularHdrSource) "scene-linear HDR project" else "HDR PQ project"
                Text("Your $sourceDescription stays editable.")
                Text("File format")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((target, label) in listOf(
                        ImageExportFormat.PNG to "PNG", ImageExportFormat.TIFF to "TIFF", ImageExportFormat.JPEG to "JPEG"
                    )) {
                        FilterChip(selected = selectedFormat.value == target,
                            onClick = {
                                if (format === selectedFormat && selectedFormat.value != target) {
                                    format = HdrSdrFormat(target)
                                }
                            },
                            label = { Text(label) },
                            modifier = Modifier.testTag("regular-hdr-sdr-format-${target.extension}"))
                    }
                }
                if (jpegSettings != null) {
                    val size = requireNotNull(jpegSettings.customSize)
                    Text("sRGB JPEG · White background · ${size.width} × ${size.height} pixels")
                    Text("Fits the photo within 2,048 pixels on the long edge and 2 megapixels without enlarging it.")
                } else {
                    Text("Output profile")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RegularWorkingProfile.entries.forEach { profile ->
                            FilterChip(
                                selected = selected.profile == profile,
                                onClick = {
                                    if (choice === selected && selected.profile != profile) {
                                        choice = HdrSdrSelection(selected.whitePoint, profile)
                                    }
                                },
                                label = { Text(profile.label) },
                                modifier = Modifier.testTag("regular-hdr-sdr-profile-${profile.token}")
                            )
                        }
                    }
                }
                Text("Highlight white point")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RegularHdrWhitePoint.entries.forEach { value ->
                        FilterChip(
                            selected = selected.whitePoint == value,
                            onClick = {
                                if (choice === selected && selected.whitePoint != value) {
                                    choice = HdrSdrSelection(value, selected.profile, selected.markOutsideSrgb,
                                        selected.warningRange)
                                }
                            },
                            label = { Text(value.multiplier.toString() + "×") },
                            modifier = Modifier.testTag("regular-hdr-sdr-white-" + value.multiplier)
                        )
                    }
                }
                Text("A higher white point rolls more highlight detail into the SDR range. The proof includes your current exposure.")
                if (jpegSettings == null && selected.profile == RegularWorkingProfile.DISPLAY_P3) {
                    key(selected) {
                        FilterChip(
                            selected = selected.markOutsideSrgb,
                            onClick = {
                                if (choice === selected) {
                                    choice = HdrSdrSelection(selected.whitePoint, selected.profile,
                                        !selected.markOutsideSrgb, selected.warningRange)
                                }
                            },
                            label = { Text("Mark colors outside sRGB") },
                            modifier = Modifier.testTag("regular-hdr-sdr-gamut-warning")
                        )
                        if (selected.markOutsideSrgb) {
                            RegularProofWarningMenu(selected.warningRange, enabled = true,
                                label = { it.srgbProjectionLabel() }) { range ->
                                if (choice === selected && range != selected.warningRange) {
                                    choice = HdrSdrSelection(selected.whitePoint, selected.profile,
                                        markOutsideSrgb = true, warningRange = range)
                                }
                            }
                        }
                    }
                }
                val ready = proof
                if (jpegSettings == null) {
                    TextButton(enabled = ready != null, onClick = {
                        if (resize == null && choice === selected && format === selectedFormat &&
                            ready != null && proof === ready) {
                            resize = HdrSdrResize(selected, selectedFormat)
                        }
                    }, modifier = Modifier.testTag("regular-hdr-sdr-resize")) { Text("Resize output…") }
                }
                if (ready != null) {
                    val projection = if (outputSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3) " · sRGB projection of Display P3"
                        else ""
                    val warning = when {
                        jpegSettings != null || !selected.markOutsideSrgb -> ""
                        selected.warningRange == RegularProofWarningRange.BOTH -> " · gamut warning on"
                        else -> " · ${selected.warningRange.srgbProjectionLabel()}"
                    }
                    val title = if (jpegSettings == null) "SDR proof" else "JPEG proof"
                    Text("$title · ${selected.whitePoint.multiplier}× white$projection$warning")
                    Image(ready, "Tone-mapped SDR proof", Modifier.fillMaxWidth()
                        .heightIn(max = 250.dp).testTag("regular-hdr-sdr-proof"))
                } else Text(problem ?: "Rendering SDR proof…")
            }
        },
        confirmButton = {
            key(selected, selectedFormat) {
                val rendered = proof
                TextButton(enabled = rendered != null, onClick = {
                    if (resize == null && choice === selected && format === selectedFormat &&
                        rendered != null && proof === rendered) {
                        onExport(selected.whitePoint, outputSpace, selectedFormat.value, jpegSettings, null)
                    }
                }, modifier = Modifier.testTag("regular-hdr-sdr-export")) {
                    Text(when (selectedFormat.value) {
                        ImageExportFormat.JPEG -> "Export SDR JPEG"
                        ImageExportFormat.TIFF -> "Export 16-bit TIFF"
                        else -> "Export 16-bit PNG"
                    })
                }
            }
        },
        dismissButton = { TextButton(onClick = { if (resize == null) onDismiss() }) { Text("Cancel") } }
    )
}

package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.OpenCvLensProfile
import com.greenezone.gzphotoeditor.editor.RegularLensProfile
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class RegularLensProfileTarget(
    val ownerId: String,
    val revision: Long,
    val gestureEpoch: Long,
    val source: RegularPrecisionSource.Identity,
    val document: EditDocument
)

internal enum class RegularCalibratedLensOption { VIGNETTE, FRINGE, DISTORTION }

internal class RegularLensProfileAccess(
    val target: () -> RegularLensProfileTarget?,
    val apply: (RegularLensProfileTarget, RegularLensProfile?) -> Boolean,
    val setOption: (RegularLensProfileTarget, RegularCalibratedLensOption, Boolean) -> Boolean
)

private class VerifiedCalibration(val target: RegularLensProfileTarget, val profile: RegularLensProfile)

// Keep provider reads serial even if a provider ignores interruption when
// the panel is left. A new mounted panel must wait for the old stream to close.
private val calibrationReads = Mutex()

private fun RegularPrecisionSource.Identity.calibrationGrid() = "developed $width × $height pixel grid"

@Composable
internal fun RegularLensProfilePanel(
    access: RegularLensProfileAccess, enabled: Boolean, isVisible: () -> Boolean
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val liveAccess by rememberUpdatedState(access)
    val liveIsVisible by rememberUpdatedState(isVisible)
    val liveEnabled by rememberUpdatedState(enabled)
    var requested by remember { mutableStateOf<RegularLensProfileTarget?>(null) }
    var verified by remember { mutableStateOf<VerifiedCalibration?>(null) }
    var loading by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val target = access.target()
    val profile = target?.document?.precisionLens?.calibrationProfile
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val original = requested
        requested = null
        if (uri != null && original != null && liveAccess.target() == original) {
            if (uri.scheme != "content" || uri.authority.isNullOrEmpty()) {
                notice = "Choose a calibration file from the Android file picker."
                return@rememberLauncherForActivityResult
            }
            loading = true
            scope.launch {
                try {
                    val profile = calibrationReads.withLock {
                        runInterruptible(Dispatchers.IO) {
                            requireNotNull(resolver.openInputStream(uri)).use { input ->
                                OpenCvLensProfile.read(input, original.source.width, original.source.height) {
                                    if (Thread.currentThread().isInterrupted) {
                                        throw CancellationException("Calibration read was interrupted.")
                                    }
                                }
                            }
                        }
                    }
                    ensureActive()
                    if (liveAccess.target() == original) verified = VerifiedCalibration(original, profile)
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: Exception) {
                    ensureActive()
                    if (liveAccess.target() == original) {
                        notice = "Could not open calibration. Use a supported pinhole OpenCV JSON calibration " +
                            "for the ${original.source.calibrationGrid()}."
                    }
                } finally {
                    loading = false
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val grid = target?.source
        Text(if (grid == null) "Pinhole OpenCV JSON"
            else "Pinhole OpenCV JSON must match the ${grid.calibrationGrid()}.",
            style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            DockChip("Open calibration…", false, enabled && target != null && !loading && requested == null) {
                val current = liveAccess.target() ?: return@DockChip
                if (loading || requested != null) return@DockChip
                notice = null
                verified = null
                requested = current
                try {
                    choose.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                } catch (_: IllegalStateException) {
                    requested = null
                    notice = "The calibration picker is unavailable."
                } catch (_: android.content.ActivityNotFoundException) {
                    requested = null
                    notice = "The calibration picker is unavailable."
                }
            }
            if (profile != null && target != null) {
                DockChip("Remove calibration", false, enabled && !loading && requested == null) {
                    if (liveAccess.apply(target, null)) notice = null
                }
            }
        }
        if (loading) Text("Reading calibration…", style = MaterialTheme.typography.bodySmall)
        if (profile != null && target != null) {
            Text("Calibration active · ${profile.width} × ${profile.height}",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("regular-lens-calibration-active"))
            val lens = target.document.precisionLens
            val fringeAvailable = lens.calibratedFringeAvailable
            val distortionAvailable = lens.calibratedDistortionAvailable
            val optionsEnabled = enabled && !loading && requested == null && verified == null
            key(target) {
                fun setOption(option: RegularCalibratedLensOption, value: Boolean) {
                    if (scope.isActive && liveIsVisible() && !loading && requested == null && verified == null &&
                        liveAccess.target() == target) {
                        liveAccess.setOption(target, option, value)
                    }
                }
                DockChip("Use Vignette with calibration", lens.useVignetteWithCalibration, optionsEnabled) {
                    setOption(RegularCalibratedLensOption.VIGNETTE, !lens.useVignetteWithCalibration)
                }
                DockChip("Use Red/Blue fringe with calibration", lens.useFringeWithCalibration,
                    optionsEnabled && (fringeAvailable || lens.useFringeWithCalibration)) {
                    setOption(RegularCalibratedLensOption.FRINGE, !lens.useFringeWithCalibration)
                }
                DockChip("Use Distortion with calibration", lens.useDistortionWithCalibration,
                    optionsEnabled && (distortionAvailable || lens.useDistortionWithCalibration)) {
                    setOption(RegularCalibratedLensOption.DISTORTION, !lens.useDistortionWithCalibration)
                }
            }
            if (!fringeAvailable) Text("This profile has no remaining safe fringe adjustment.",
                style = MaterialTheme.typography.bodySmall)
            if (!distortionAvailable) Text("This profile has no remaining safe distortion adjustment.",
                style = MaterialTheme.typography.bodySmall)
        }
        notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    verified?.takeIf { it.target == target }?.let { captured ->
        // Reopening the same verified profile does not authorize the preceding dialog's actions.
        key(captured) {
            fun dismiss() {
                if (verified === captured) verified = null
            }

            AlertDialog(
                onDismissRequest = ::dismiss,
                title = { Text("Apply lens calibration?") },
                text = {
                    Text("Use this ${captured.profile.width} × ${captured.profile.height} profile if it belongs to the camera and lens used for this photo. Manual lens settings stay saved while the calibration is active.")
                },
                confirmButton = {
                    TextButton(enabled = enabled, onClick = {
                        if (verified !== captured || !scope.isActive || !liveIsVisible() || !liveEnabled ||
                            liveAccess.target() != captured.target) return@TextButton
                        dismiss()
                        liveAccess.apply(captured.target, captured.profile)
                    }) { Text("Apply calibration") }
                },
                dismissButton = { TextButton(onClick = ::dismiss) { Text("Cancel") } }
            )
        }
    }
}

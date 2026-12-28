package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.DevelopControl
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.MAX_STRAIGHTEN_DEGREES
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSaturationEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.editor.RegularOutputProof
import com.greenezone.gzphotoeditor.editor.RegularProofWarningRange
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile

@Composable
internal fun RegularDevelopDock(
    document: EditDocument,
    enabled: Boolean,
    proof: RegularOutputProof?,
    proofReady: Boolean,
    onProofChange: (RegularOutputProof?) -> Unit,
    onCancel: () -> Unit,
    onCommit: (EditDocument) -> Unit,
    onSlide: (EditDocument) -> Unit,
    onFinish: () -> Unit,
    inputProfile: RegularWorkingProfile? = null,
    widePreviewRequested: Boolean = false,
    widePreviewActive: Boolean = false,
    widePreviewReady: Boolean = false,
    comparing: Boolean = false,
    onWidePreviewChange: ((Boolean) -> Unit)? = null,
    lensCalibrationAccess: RegularLensProfileAccess? = null,
    onAutoWhiteBalance: (() -> Unit)? = null,
    onAutoTone: (() -> Unit)? = null,
    onHdrMotion: (() -> Unit)? = null,
    lookAccess: RegularDevelopLookAccess? = null,
    assignedSourceProfile: RegularWorkingProfile? = null,
    onWorkingProfileCommit: (EditDocument) -> Unit = onCommit,
    readSelectedControl: (() -> DevelopControl)? = null,
    onSelectControl: ((DevelopControl) -> Boolean)? = null
) {
    var localControl by remember { mutableStateOf(DevelopControl.EXPOSURE) }
    fun selectedControl(): DevelopControl = readSelectedControl?.invoke() ?: localControl
    val control = selectedControl()
    var proofOpen by remember { mutableStateOf(false) }
    var proofChoices by remember { mutableStateOf(Any()) }
    var profileOpen by remember(inputProfile) { mutableStateOf(false) }
    var lensCalibrationOpen by remember(lensCalibrationAccess != null) { mutableStateOf(false) }
    var curveOpen by remember { mutableStateOf(false) }
    var componentCurvesOpen by remember { mutableStateOf(false) }
    var mixerOpen by remember { mutableStateOf(false) }
    var lookSession by remember { mutableStateOf<RegularDevelopLookAccess?>(null) }
    lookSession?.let { session ->
        if (session.isCurrent()) {
            RegularDevelopLooksDialog(session) { lookSession = null }
        } else {
            LaunchedEffect(session) { lookSession = null }
        }
    }
    val lens = document.precisionLens
    val detail = document.precisionDetail
    val perspective = document.precisionPerspective
    val whiteBalance = document.precisionWhiteBalance
    val tone = document.precisionTone
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 9.dp)
            .testTag("regular-develop-tools"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (onHdrMotion != null) {
            TextButton(
                onClick = onHdrMotion, enabled = enabled,
                modifier = Modifier.testTag("regular-hdr-motion-open")
            ) { Text("Motion protection") }
        }
        if (lookAccess != null) {
            DockChip("Looks", lookSession != null, enabled = enabled) {
                if (lookAccess.isCurrent()) lookSession = lookAccess
            }
        }
        DevelopControl.entries.forEach { item ->
            DockChip(item.label,
                item == control && !proofOpen && !profileOpen && !lensCalibrationOpen && !curveOpen && !componentCurvesOpen && !mixerOpen,
                enabled = enabled) {
                if (item != selectedControl() || proofOpen || profileOpen || lensCalibrationOpen || curveOpen || componentCurvesOpen || mixerOpen) {
                    if (onSelectControl == null) {
                        onCancel()
                        localControl = item
                    } else if (!onSelectControl(item)) return@DockChip
                    proofOpen = false
                    profileOpen = false
                    lensCalibrationOpen = false
                    curveOpen = false
                    componentCurvesOpen = false
                    mixerOpen = false
                }
            }
        }
        DockChip("Master curve", curveOpen, enabled = enabled) {
            onCancel()
            curveOpen = !curveOpen
            mixerOpen = false
            componentCurvesOpen = false
            proofOpen = false
            profileOpen = false
            lensCalibrationOpen = false
        }
        DockChip("RGB curves", componentCurvesOpen, enabled = enabled) {
            onCancel()
            componentCurvesOpen = !componentCurvesOpen
            mixerOpen = false
            curveOpen = false
            proofOpen = false
            profileOpen = false
            lensCalibrationOpen = false
        }
        DockChip("Color mixer", mixerOpen, enabled = enabled) {
            onCancel()
            mixerOpen = !mixerOpen
            curveOpen = false
            componentCurvesOpen = false
            proofOpen = false
            profileOpen = false
            lensCalibrationOpen = false
        }
        DockChip("Proof", proofOpen, enabled = enabled) {
            onCancel()
            proofChoices = Any()
            proofOpen = !proofOpen
            mixerOpen = false
            curveOpen = false
            componentCurvesOpen = false
            profileOpen = false
            lensCalibrationOpen = false
        }
        if (inputProfile != null) {
            DockChip("Color profile", profileOpen, enabled = enabled) {
                onCancel()
                profileOpen = !profileOpen
                mixerOpen = false
                curveOpen = false
                componentCurvesOpen = false
                proofOpen = false
                lensCalibrationOpen = false
            }
        }
        if (lensCalibrationAccess != null) {
            DockChip("Lens calibration", lensCalibrationOpen, enabled = enabled) {
                onCancel()
                lensCalibrationOpen = !lensCalibrationOpen
                mixerOpen = false
                curveOpen = false
                componentCurvesOpen = false
                profileOpen = false
                proofOpen = false
            }
        }
    }
    if (curveOpen) {
        RegularMasterCurveControls(
            curve = document.precisionCurve,
            enabled = enabled,
            isActive = { curveOpen },
            onCancel = onCancel,
            onCommit = { onCommit(document.copy(precisionCurve = it)) },
            onSlide = { onSlide(document.copy(precisionCurve = it)) },
            onFinish = onFinish
        )
        return
    }
    if (componentCurvesOpen) {
        RegularComponentCurveControls(
            curves = document.precisionComponentCurves,
            enabled = enabled,
            isActive = { componentCurvesOpen },
            onCancel = onCancel,
            onCommit = { onCommit(document.copy(precisionComponentCurves = it)) },
            onSlide = { onSlide(document.copy(precisionComponentCurves = it)) },
            onFinish = onFinish
        )
        return
    }
    if (mixerOpen) {
        RegularPrecisionColorMixerControls(
            mixer = document.precisionColorMixer,
            enabled = enabled,
            isActive = { mixerOpen },
            onCancel = onCancel,
            onCommit = { onCommit(document.copy(precisionColorMixer = it)) },
            onSlide = { onSlide(document.copy(precisionColorMixer = it)) },
            onFinish = onFinish
        )
        return
    }
    if (lensCalibrationOpen && lensCalibrationAccess != null) {
        RegularLensProfilePanel(lensCalibrationAccess, enabled) { lensCalibrationOpen && lookSession == null }
        return
    }
    if (profileOpen && inputProfile != null) {
        RegularWorkingProfileControls(inputProfile, document.precisionProfile, enabled, assignedSourceProfile) { edits ->
            if (profileOpen) onWorkingProfileCommit(document.copy(precisionProfile = edits))
        }
        return
    }
    if (proofOpen) {
        val srgb = PrecisionTiff16.ColorSpace.SRGB
        val p3 = PrecisionTiff16.ColorSpace.DISPLAY_P3
        val workingRange = proof?.workingRange == true
        val currentChoices = proofChoices
        // A retained action can outlive the proof body that supplied it.
        var proofBodyMounted by remember { mutableStateOf(false) }
        DisposableEffect(Unit) {
            proofBodyMounted = true
            onDispose { proofBodyMounted = false }
        }
        fun ownsProofBody() = proofBodyMounted && proofOpen && proofChoices === currentChoices
        fun changeProof(next: RegularOutputProof?) {
            if (!ownsProofBody() || next == proof) return
            proofChoices = Any()
            onProofChange(next)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DockChip("Off", proof == null, enabled = enabled) { changeProof(null) }
            DockChip("sRGB", !workingRange && proof?.target == srgb, enabled = enabled) {
                changeProof(proof?.copy(target = srgb, workingRange = false) ?: RegularOutputProof(srgb))
            }
            DockChip("Display P3", !workingRange && proof?.target == p3, enabled = enabled) {
                changeProof(proof?.copy(target = p3, workingRange = false) ?: RegularOutputProof(p3))
            }
            if (proof != null) {
                if (!workingRange) {
                    DockChip("Mark clipping", proof.markClipped, enabled = enabled) {
                        changeProof(proof.copy(markClipped = !proof.markClipped))
                    }
                }
                if (proof.showsWarnings) {
                    androidx.compose.runtime.key(currentChoices) {
                        RegularProofWarningMenu(proof.warningRange, enabled, label = {
                            if (workingRange) it.workingLabel else it.label
                        }) { range -> changeProof(proof.copy(warningRange = range)) }
                    }
                }
            }
        }
        if (proof != null && !comparing) {
            val sampled = proof.sampleSpace(document.precisionProfile, inputProfile, if (widePreviewActive) p3 else srgb)
            val profile = if (sampled == srgb) "sRGB" else "Display P3"
            val state = when {
                proofReady && workingRange -> "Working range · $profile"
                proofReady -> "Output proof · $profile"
                workingRange -> "Preparing working range…"
                else -> "Preparing output proof…"
            }
            Text(state, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 14.dp, bottom = 5.dp).testTag("regular-output-proof-state"))
        }
        if (onWidePreviewChange != null || inputProfile != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onWidePreviewChange != null) {
                    DockChip("Display P3 preview", widePreviewRequested, enabled = enabled) {
                        if (ownsProofBody()) {
                            proofChoices = Any()
                            onWidePreviewChange(!widePreviewRequested)
                        }
                    }
                }
                if (inputProfile != null) {
                    DockChip("Working range", workingRange, enabled = enabled) {
                        changeProof((proof ?: RegularOutputProof(srgb)).copy(workingRange = true))
                    }
                }
            }
        }
        if (onWidePreviewChange != null && widePreviewRequested) {
            val state = when {
                !widePreviewActive -> "sRGB preview · Display P3 unavailable"
                widePreviewReady -> "Display P3 SDR preview"
                else -> "Preparing Display P3 preview…"
            }
            Text(state, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 14.dp, bottom = 5.dp).testTag("regular-display-preview-state"))
        }
        return
    }
    if (control == DevelopControl.COLOR_GRADE) {
        RegularPrecisionColorGradeControls(
            grade = tone.colorGrade, enabled = enabled,
            isActive = { selectedControl() == DevelopControl.COLOR_GRADE && !mixerOpen && !curveOpen &&
                !componentCurvesOpen && !profileOpen && !proofOpen && !lensCalibrationOpen },
            onCancel = onCancel,
            onCommit = { onCommit(document.copy(precisionTone = tone.copy(colorGrade = it))) },
            onSlide = { onSlide(document.copy(precisionTone = tone.copy(colorGrade = it))) },
            onFinish = onFinish
        )
        return
    }
    val value = when (control) {
        DevelopControl.COLOR_GRADE -> error("Color grade has its own controls.")
        DevelopControl.EXPOSURE -> document.grade.exposure
        DevelopControl.DISTORTION -> lens.distortion
        DevelopControl.RED -> lens.redShift
        DevelopControl.BLUE -> lens.blueShift
        DevelopControl.LIGHT -> lens.edgeLight
        DevelopControl.LUMINANCE_NOISE -> detail.luminanceNoise
        DevelopControl.COLOR_NOISE -> detail.colorNoise
        DevelopControl.SHARPEN -> detail.sharpen
        DevelopControl.TEXTURE -> detail.texture
        DevelopControl.UPRIGHT -> perspective.vertical
        DevelopControl.HORIZONTAL_UPRIGHT -> perspective.horizontal
        DevelopControl.STRAIGHTEN -> perspective.straighten
        DevelopControl.WARMTH -> whiteBalance.warmth
        DevelopControl.TINT -> whiteBalance.tint
        DevelopControl.CONTRAST -> tone.contrast
        DevelopControl.HIGHLIGHTS -> tone.highlightsEv
        DevelopControl.SHADOWS -> tone.shadowsEv
        DevelopControl.WHITES -> tone.whitesEv
        DevelopControl.BLACKS -> tone.blacksEv
        DevelopControl.GAMMA -> tone.gamma
        DevelopControl.SATURATION -> document.precisionSaturation.amount
    }
    fun recipe(value: Float): EditDocument {
        val amount = if (value == 0f) 0f else value
        return when (control) {
            DevelopControl.COLOR_GRADE -> error("Color grade has its own controls.")
            DevelopControl.EXPOSURE -> document.copy(grade = Grade(exposure = amount))
            DevelopControl.DISTORTION -> document.copy(precisionLens = lens.copy(distortion = amount))
            DevelopControl.RED -> document.copy(precisionLens = lens.copy(redShift = amount))
            DevelopControl.BLUE -> document.copy(precisionLens = lens.copy(blueShift = amount))
            DevelopControl.LIGHT -> document.copy(precisionLens = lens.copy(edgeLight = amount))
            DevelopControl.LUMINANCE_NOISE -> document.copy(precisionDetail = detail.copy(luminanceNoise = amount))
            DevelopControl.COLOR_NOISE -> document.copy(precisionDetail = detail.copy(colorNoise = amount))
            DevelopControl.SHARPEN -> document.copy(precisionDetail = detail.copy(sharpen = amount))
            DevelopControl.TEXTURE -> document.copy(precisionDetail = detail.copy(texture = amount))
            DevelopControl.UPRIGHT -> document.copy(precisionPerspective = perspective.copy(vertical = amount))
            DevelopControl.HORIZONTAL_UPRIGHT -> document.copy(precisionPerspective = perspective.copy(horizontal = amount))
            DevelopControl.STRAIGHTEN -> document.copy(precisionPerspective = perspective.copy(straighten = amount))
            DevelopControl.WARMTH -> document.copy(precisionWhiteBalance = whiteBalance.copy(warmth = amount))
            DevelopControl.TINT -> document.copy(precisionWhiteBalance = whiteBalance.copy(tint = amount))
            DevelopControl.CONTRAST -> document.copy(precisionTone = tone.copy(contrast = amount))
            DevelopControl.HIGHLIGHTS -> document.copy(precisionTone = tone.copy(highlightsEv = amount))
            DevelopControl.SHADOWS -> document.copy(precisionTone = tone.copy(shadowsEv = amount))
            DevelopControl.WHITES -> document.copy(precisionTone = tone.copy(whitesEv = amount))
            DevelopControl.BLACKS -> document.copy(precisionTone = tone.copy(blacksEv = amount))
            DevelopControl.GAMMA -> document.copy(precisionTone = tone.copy(gamma = amount))
            DevelopControl.SATURATION -> document.copy(
                precisionSaturation = RegularPrecisionSaturationEdits(if (amount == 0f) 0f else amount)
            )
        }
    }
    val adjustsToneBand = when (control) {
        DevelopControl.HIGHLIGHTS, DevelopControl.SHADOWS, DevelopControl.WHITES, DevelopControl.BLACKS -> true
        else -> false
    }
    val min = when (control) {
        DevelopControl.EXPOSURE -> -2f
        DevelopControl.STRAIGHTEN -> -MAX_STRAIGHTEN_DEGREES
        DevelopControl.HIGHLIGHTS, DevelopControl.SHADOWS, DevelopControl.WHITES, DevelopControl.BLACKS -> -RegularPrecisionToneEdits.MAX_EV
        DevelopControl.LUMINANCE_NOISE, DevelopControl.COLOR_NOISE, DevelopControl.SHARPEN -> 0f
        else -> -1f
    }
    val max = when (control) {
        DevelopControl.EXPOSURE -> 2f
        DevelopControl.STRAIGHTEN -> MAX_STRAIGHTEN_DEGREES
        DevelopControl.HIGHLIGHTS, DevelopControl.SHADOWS, DevelopControl.WHITES, DevelopControl.BLACKS -> RegularPrecisionToneEdits.MAX_EV
        else -> 1f
    }
    androidx.compose.runtime.key(control) {
        val label = when (control) {
            DevelopControl.UPRIGHT -> "Vertical perspective"
            DevelopControl.HORIZONTAL_UPRIGHT -> "Horizontal perspective"
            else -> control.label
        }
        if (control == DevelopControl.UPRIGHT || control == DevelopControl.HORIZONTAL_UPRIGHT ||
            control == DevelopControl.STRAIGHTEN) {
            Text("Uncovered edges stay transparent.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 14.dp))
        }
        if (control == DevelopControl.WARMTH || control == DevelopControl.TINT) {
            Text("Relative to this photo’s existing white balance.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 14.dp))
        }
        if (control == DevelopControl.WARMTH && onAutoWhiteBalance != null) {
            TextButton(
                onClick = onAutoWhiteBalance, enabled = enabled,
                modifier = Modifier.padding(horizontal = 8.dp).testTag("regular-develop-auto-white-balance")
            ) { Text("Auto white balance") }
        }
        val calibratedAvailability = if (lens.calibrationProfile == null) null else when (control) {
            DevelopControl.LIGHT -> "Enable Vignette in Lens calibration.".takeUnless { lens.useVignetteWithCalibration }
            DevelopControl.RED, DevelopControl.BLUE -> when {
                !lens.calibratedFringeAvailable -> "This profile has no remaining safe fringe adjustment."
                !lens.useFringeWithCalibration -> "Enable Red/Blue fringe in Lens calibration."
                else -> null
            }
            DevelopControl.DISTORTION -> when {
                !lens.calibratedDistortionAvailable -> "This profile has no remaining safe distortion adjustment."
                !lens.useDistortionWithCalibration -> "Enable Distortion in Lens calibration."
                else -> null
            }
            else -> null
        }
        calibratedAvailability?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 14.dp))
        }
        val autoTone: (@Composable () -> Unit)? = if (control == DevelopControl.EXPOSURE && onAutoTone != null) {
            {
                TextButton(
                    onClick = onAutoTone, enabled = enabled,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("regular-develop-auto-tone"),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) { Text("Auto tone") }
            }
        } else null
        SingleAdjustment(label, value, min, max, enabled && calibratedAvailability == null,
            onReset = { if (selectedControl() == control) onCommit(recipe(0f)) },
            onChange = { if (selectedControl() == control) onSlide(recipe(it)) },
            onFinished = { if (selectedControl() == control) onFinish() },
            inlineAction = autoTone,
            valueSuffix = when {
                control == DevelopControl.STRAIGHTEN -> "°"
                adjustsToneBand -> " EV"
                else -> ""
            })
    }
}

@Composable
internal fun RegularProofWarningMenu(
    current: RegularProofWarningRange,
    enabled: Boolean,
    label: (RegularProofWarningRange) -> String,
    onSelect: (RegularProofWarningRange) -> Unit
) {
    var open by remember { mutableStateOf<Any?>(null) }
    val menu = open
    Box {
        DockChip("Warnings · ${label(current)}", false, enabled) { open = Any() }
        DropdownMenu(expanded = menu != null, onDismissRequest = { if (open === menu) open = null }) {
            for (range in RegularProofWarningRange.entries) {
                DropdownMenuItem(
                    text = { Text(label(range)) },
                    enabled = enabled,
                    modifier = Modifier.semantics { selected = range == current },
                    onClick = {
                        if (menu != null && open === menu) {
                            open = null
                            onSelect(range)
                        }
                    }
                )
            }
        }
    }
}

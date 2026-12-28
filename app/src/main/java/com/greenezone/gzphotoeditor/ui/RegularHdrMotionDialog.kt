package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick as onAccessibilityClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.MotionProtection
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.MotionRegion
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class HdrBracketOffsetText(val x: String, val y: String) {
    fun offset(): RegularHdrAlignment.Offset? {
        val dx = parseHdrOffset(x) ?: return null
        val dy = parseHdrOffset(y) ?: return null
        return RegularHdrAlignment.Offset(dx, dy)
    }
}

internal fun parseHdrOffset(text: String): Int? = text.toIntOrNull()?.takeIf {
    it in -RegularHdrAlignment.MAX_SHIFT..RegularHdrAlignment.MAX_SHIFT
}

@Composable
internal fun RegularHdrMotionDialog(
    source: RegularHdrSource,
    document: EditDocument,
    ownsRevision: () -> Boolean,
    onCancel: () -> Unit,
    onAdopt: (PreparedHdrMerge) -> Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recipe = source.recipe
    val currentPolicy = recipe.motionProtection
    val currentStops = remember(source.identity) { recipe.inputs.map { it.stops } }
    val currentOffsets = remember(source.identity) { recipe.inputs.map { it.offset } }
    var policy by remember(source.identity) { mutableStateOf(currentPolicy) }
    var motionReference by remember(source.identity) { mutableStateOf(recipe.motionReferenceSha256) }
    val savedRegion = recipe.motionRegion
    var hasLocalArea by remember(source.identity) { mutableStateOf(savedRegion != null) }
    var localPolicy by remember(source.identity) {
        mutableStateOf(savedRegion?.policy ?: if (currentPolicy == MotionProtection.STRONG) {
            MotionProtection.OFF
        } else MotionProtection.STRONG)
    }
    var areaText by remember(source.identity) {
        val edges = if (savedRegion != null) {
            listOf(savedRegion.left, savedRegion.top, savedRegion.right, savedRegion.bottom)
        } else listOf(0, 0, maxOf(1, recipe.crop.width / 2), maxOf(1, recipe.crop.height / 2))
        mutableStateOf(edges.map(Int::toString))
    }
    val savedSecondary = recipe.secondaryMotionRegion
    var hasSecondaryArea by remember(source.identity) { mutableStateOf(savedSecondary != null) }
    var secondaryPolicy by remember(source.identity) {
        mutableStateOf(savedSecondary?.policy ?: MotionProtection.OFF)
    }
    var secondaryEdges by remember(source.identity) {
        val edges = if (savedSecondary != null) {
            listOf(savedSecondary.left, savedSecondary.top, savedSecondary.right, savedSecondary.bottom)
        } else listOf(recipe.crop.width / 2, recipe.crop.height / 2, recipe.crop.width, recipe.crop.height)
        mutableStateOf(edges.map(Int::toString))
    }
    var exposureText by remember(source.identity) { mutableStateOf(currentStops.map { it.toString() }) }
    var offsetText by remember(source.identity) {
        mutableStateOf(currentOffsets.map { HdrBracketOffsetText(it.dx.toString(), it.dy.toString()) })
    }
    var bracketPanel by remember(source.identity) { mutableStateOf<Any?>(null) }
    val visibleBracketPanel = bracketPanel
    var bracketNames by remember(source.identity) { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(source.identity, visibleBracketPanel != null) {
        if (visibleBracketPanel != null && bracketNames == null) {
            bracketNames = withContext(Dispatchers.IO) {
                recipe.inputs.mapIndexed { index, input -> hdrBracketName(context, Uri.parse(input.uri), index) }
            }
        }
    }
    var preview by remember(source.identity) { mutableStateOf<HdrMotionPreview?>(null) }
    var working by remember(source.identity) { mutableStateOf(false) }
    var status by remember(source.identity) { mutableStateOf<String?>(null) }

    fun discardPreview() {
        preview?.stage?.discard()
        preview = null
    }

    DisposableEffect(source.identity) {
        onDispose {
            bracketPanel = null
            discardPreview()
        }
    }

    fun approvedStops(): List<Double>? {
        val stops = exposureText.mapNotNull(::parseBracketStops)
        return stops.takeIf { it.size == currentStops.size && RegularHdrDevelop.hasExposureSpan(it) }
    }

    fun approvedOffsets(): List<RegularHdrAlignment.Offset>? {
        return offsetText.map { it.offset() ?: return null }
    }

    fun hasExposureEdits(stops: List<Double>) = stops.indices.any { stops[it] != currentStops[it] }

    fun approvedRegion(second: Boolean = false): MotionRegion? {
        val enabled = if (second) hasSecondaryArea else hasLocalArea
        if (!enabled) return null
        val edges = if (second) secondaryEdges else areaText
        val (left, top, right, bottom) = edges.map { it.toIntOrNull() ?: return null }
        if (left !in 0 until right || top !in 0 until bottom ||
            right > recipe.crop.width || bottom > recipe.crop.height) return null
        return MotionRegion(left, top, right, bottom, if (second) secondaryPolicy else localPolicy)
    }

    fun areasFit(primary: MotionRegion?, second: MotionRegion?): Boolean =
        (!hasLocalArea || primary != null) && (!hasSecondaryArea || second != null) &&
            RegularHdrMerge.motionRegionsFit(primary, second, recipe.crop.width, recipe.crop.height)

    fun hasRevision(
        stops: List<Double>, offsets: List<RegularHdrAlignment.Offset>, region: MotionRegion?, second: MotionRegion?
    ) = policy != currentPolicy || hasExposureEdits(stops) || offsets != currentOffsets ||
        region != savedRegion || second != savedSecondary || motionReference != recipe.motionReferenceSha256

    fun updateOffset(index: Int, value: HdrBracketOffsetText) {
        if (working || bracketPanel !== visibleBracketPanel || value.x.length > 3 || value.y.length > 3 ||
            value == offsetText[index]) return
        discardPreview()
        status = null
        offsetText = offsetText.toMutableList().also { it[index] = value }
    }

    fun render() {
        if (working || preview != null || !scope.isActive || !ownsRevision()) return
        val stops = approvedStops() ?: return
        val offsets = approvedOffsets() ?: return
        val region = approvedRegion()
        val second = approvedRegion(second = true)
        if (!areasFit(region, second) || !hasRevision(stops, offsets, region, second) ||
            !RegularHdrDevelop.coversRetainedCrop(recipe, offsets)) return
        val requested = policy
        val requestedMotionReference = motionReference
        val approvedExposureText = exposureText
        val approvedOffsetText = offsetText
        discardPreview()
        status = null
        working = true
        scope.launch {
            var unsubmitted: HdrMotionPreview? = null
            try {
                val revised = prepareHdrMotionRevision(context, source, requested, stops, offsets, document,
                    region, second, motionReferenceSha256 = requestedMotionReference)
                unsubmitted = revised
                currentCoroutineContext().ensureActive()
                if (ownsRevision() && policy == requested && motionReference == requestedMotionReference &&
                    approvedRegion() == region && approvedRegion(second = true) == second &&
                    exposureText === approvedExposureText && offsetText === approvedOffsetText) {
                    preview = revised
                    bracketPanel = null
                    unsubmitted = null
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                status = "Could not verify the original HDR brackets or prepare a copy. Your HDR merge is unchanged."
            } catch (_: OutOfMemoryError) {
                status = "There is not enough memory to prepare this HDR copy."
            } finally {
                unsubmitted?.stage?.discard()
                working = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("HDR motion protection") },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Adjust retained brackets within the saved crop. Opening a revised copy keeps the current merge in working drafts.")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (option in listOf(MotionProtection.OFF, MotionProtection.BALANCED, MotionProtection.STRONG)) {
                        DockChip(option.label, policy == option, enabled = !working) {
                            if (!working && policy != option) {
                                discardPreview()
                                status = null
                                policy = option
                            }
                        }
                    }
                }
                Text("Off blends usable exposures. Strong favors the reference sooner where exposures disagree.",
                    style = MaterialTheme.typography.bodySmall)
                val shownFirst = hasLocalArea
                val shownSecond = hasSecondaryArea
                if (!shownFirst || !shownSecond) {
                    Text("Adding a motion area again restores its last bounds and policy.", style = MaterialTheme.typography.bodySmall)
                }
                key(shownFirst, shownSecond) {
                    val actionScope = rememberCoroutineScope()

                    fun changeFirstArea(): Boolean {
                        if (!actionScope.isActive || working || hasLocalArea != shownFirst ||
                            hasSecondaryArea != shownSecond) return false
                        discardPreview()
                        status = null
                        if (shownSecond) {
                            val removedEdges = areaText
                            val removedPolicy = localPolicy
                            areaText = secondaryEdges
                            localPolicy = secondaryPolicy
                            secondaryEdges = removedEdges
                            secondaryPolicy = removedPolicy
                            hasSecondaryArea = false
                        } else {
                            hasLocalArea = !shownFirst
                        }
                        return true
                    }

                    TextButton(
                        enabled = !working,
                        modifier = Modifier.testTag("regular-hdr-motion-area")
                            .semantics { if (!working) onAccessibilityClick { changeFirstArea() } },
                        onClick = { changeFirstArea() }
                    ) {
                        Text(when {
                            shownSecond -> "Remove first motion area"
                            shownFirst -> "Remove local motion area"
                            else -> "Add local motion area"
                        })
                    }
                }
                if (hasLocalArea) {
                    HdrMotionAreaControls(
                        policy = localPolicy, edges = areaText, enabled = !working,
                        title = "Motion policy inside the area", tagPrefix = "regular-hdr",
                        onPolicy = { option ->
                            if (!working && option != localPolicy) {
                                discardPreview()
                                status = null
                                localPolicy = option
                            }
                        },
                        onEdge = { index, value ->
                            if (!working && value != areaText[index]) {
                                discardPreview()
                                status = null
                                areaText = areaText.toMutableList().also { it[index] = value }
                            }
                        }
                    )
                    TextButton(enabled = !working, onClick = {
                        if (!working) {
                            discardPreview()
                            status = null
                            hasSecondaryArea = !hasSecondaryArea
                        }
                    }, modifier = Modifier.testTag("regular-hdr-add-second-motion-area")) {
                        Text(if (hasSecondaryArea) "Remove second motion area" else "Add second motion area")
                    }
                    if (hasSecondaryArea) {
                        HdrMotionAreaControls(
                            policy = secondaryPolicy, edges = secondaryEdges, enabled = !working,
                            title = "Motion policy inside the second area", tagPrefix = "regular-hdr-second",
                            onPolicy = { option ->
                                if (!working && option != secondaryPolicy) {
                                    discardPreview()
                                    status = null
                                    secondaryPolicy = option
                                }
                            },
                            onEdge = { index, value ->
                                if (!working && value != secondaryEdges[index]) {
                                    discardPreview()
                                    status = null
                                    secondaryEdges = secondaryEdges.toMutableList().also { it[index] = value }
                                }
                            }
                        )
                    }
                    if (!areasFit(approvedRegion(), approvedRegion(second = true))) Text(
                        if (hasSecondaryArea) "Use separate areas within the ${recipe.crop.width} × ${recipe.crop.height} output."
                        else "Use an area within the ${recipe.crop.width} × ${recipe.crop.height} output.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TextButton(onClick = {
                    if (!working) bracketPanel = if (bracketPanel == null) Any() else null
                }, enabled = !working, modifier = Modifier.testTag("regular-hdr-bracket-exposures")) {
                    Text(if (visibleBracketPanel != null) "Hide bracket adjustments" else "Adjust exposures and alignment")
                }
                if (visibleBracketPanel != null) {
                    key(visibleBracketPanel) {
                        Text("Motion fallback", style = MaterialTheme.typography.titleSmall)
                        recipe.inputs.forEachIndexed { index, input ->
                            val hash = input.identity.sha256
                            FilterChip(
                                selected = motionReference == hash,
                                onClick = {
                                    if (!working && bracketPanel === visibleBracketPanel && motionReference != hash) {
                                        discardPreview()
                                        status = null
                                        motionReference = hash
                                    }
                                },
                                enabled = !working,
                                label = {
                                    Text(bracketNames?.get(index) ?: "Photo ${index + 1}",
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("regular-hdr-motion-reference-$index")
                            )
                        }
                        val limit = RegularHdrAlignment.MAX_SHIFT
                        Text("Offsets are whole pixels from −$limit to +$limit. Positive X samples right and positive Y samples down.",
                            style = MaterialTheme.typography.bodySmall)
                        recipe.inputs.forEachIndexed { index, input ->
                            val name = bracketNames?.get(index) ?: "Photo ${index + 1}"
                            if (input.identity.sha256 == recipe.referenceSha256) {
                                Text("$name · Reference · ${input.stops} EV · X 0, Y 0",
                                    style = MaterialTheme.typography.bodyMedium)
                            } else {
                                OutlinedTextField(
                                    value = exposureText[index],
                                    onValueChange = { value ->
                                        if (!working && bracketPanel === visibleBracketPanel &&
                                            value.length <= 16 && value != exposureText[index]) {
                                            discardPreview()
                                            status = null
                                            exposureText = exposureText.toMutableList().also { it[index] = value }
                                        }
                                    },
                                    enabled = !working,
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    isError = parseBracketStops(exposureText[index]) == null,
                                    label = { Text("Exposure stops for $name", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.fillMaxWidth().testTag("regular-hdr-bracket-exposure-$index")
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = offsetText[index].x,
                                        onValueChange = { updateOffset(index, offsetText[index].copy(x = it)) },
                                        enabled = !working,
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        isError = parseHdrOffset(offsetText[index].x) == null,
                                        label = { Text("X offset (px)") },
                                        modifier = Modifier.weight(1f).testTag("regular-hdr-bracket-offset-x-$index")
                                    )
                                    OutlinedTextField(
                                        value = offsetText[index].y,
                                        onValueChange = { updateOffset(index, offsetText[index].copy(y = it)) },
                                        enabled = !working,
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        isError = parseHdrOffset(offsetText[index].y) == null,
                                        label = { Text("Y offset (px)") },
                                        modifier = Modifier.weight(1f).testTag("regular-hdr-bracket-offset-y-$index")
                                    )
                                }
                            }
                        }
                        if (approvedStops() == null) {
                            Text("Enter exposures from −12 to +12 EV with at least two distinct stops no more than 12 apart.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                val offsets = approvedOffsets()
                if (offsets != null && !RegularHdrDevelop.coversRetainedCrop(recipe, offsets)) {
                    Text("These offsets do not cover the saved crop.",
                        modifier = Modifier.testTag("regular-hdr-bracket-crop-uncovered"),
                        style = MaterialTheme.typography.bodySmall)
                }
                if (working) Text("Verifying and merging retained brackets…")
                status?.let { Text(it, modifier = Modifier.testTag("regular-hdr-motion-status")) }
                preview?.let { revised ->
                    Image(revised.image, contentDescription = "Revised HDR merge SDR preview",
                        modifier = Modifier.fillMaxWidth().heightIn(max = 190.dp).testTag("regular-hdr-motion-preview"))
                }
            }
        },
        confirmButton = {
            val rendered = preview
            if (rendered == null) {
                val stops = approvedStops()
                val offsets = approvedOffsets()
                val region = approvedRegion()
                val second = approvedRegion(second = true)
                TextButton(onClick = ::render,
                    enabled = !working && stops != null && offsets != null && areasFit(region, second) &&
                        hasRevision(stops, offsets, region, second) &&
                        RegularHdrDevelop.coversRetainedCrop(recipe, offsets),
                    modifier = Modifier.testTag("regular-hdr-motion-preview-action")) {
                    val changedBrackets = stops?.let(::hasExposureEdits) == true ||
                        (offsets != null && offsets != currentOffsets)
                    Text(if (changedBrackets) "Preview HDR revision" else "Preview motion protection")
                }
            } else {
                TextButton(onClick = {
                    if (!working && preview === rendered) {
                        preview = null
                        if (!onAdopt(rendered.stage)) {
                            rendered.stage.discard()
                            status = "This HDR merge changed. Open Motion protection again."
                        }
                    }
                }, enabled = !working,
                    modifier = Modifier.testTag("regular-hdr-motion-adopt")) { Text("Open revised copy") }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.testTag("regular-hdr-motion-cancel")) { Text("Cancel") }
        }
    )
}

@Composable
private fun HdrMotionAreaControls(
    policy: MotionProtection, edges: List<String>, enabled: Boolean, title: String, tagPrefix: String,
    onPolicy: (MotionProtection) -> Unit, onEdge: (Int, String) -> Unit
) {
    Text(title, style = MaterialTheme.typography.bodyMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in MotionProtection.entries) {
            FilterChip(selected = policy == option, onClick = { onPolicy(option) },
                label = { Text(option.label) }, enabled = enabled,
                modifier = Modifier.testTag("$tagPrefix-local-policy-${option.name}"))
        }
    }
    Text("Set edges in output pixels from the top-left corner.", style = MaterialTheme.typography.bodySmall)
    val labels = listOf("Left", "Top", "Right", "Bottom")
    for (row in labels.indices.chunked(2)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (index in row) {
                OutlinedTextField(value = edges[index], onValueChange = { value ->
                    if (value.length <= 5 && value.all { it in '0'..'9' }) onEdge(index, value)
                }, singleLine = true, enabled = enabled,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text("${labels[index]} (px)") },
                    modifier = Modifier.weight(1f).testTag("$tagPrefix-motion-edge-$index"))
            }
        }
    }
}

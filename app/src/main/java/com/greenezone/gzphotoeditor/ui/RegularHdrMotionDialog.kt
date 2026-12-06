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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.MotionProtection
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.MotionRegion
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class HdrBracketOffsetText(val x: String, val y: String) {
    fun offset(): RegularHdrAlignment.Offset? {
        val dx = parseHdrOffset(x) ?: return null
        val dy = parseHdrOffset(y) ?: return null
        return RegularHdrAlignment.Offset(dx, dy)
    }
}

private fun parseHdrOffset(text: String): Int? = text.toIntOrNull()?.takeIf {
    it in -RegularHdrAlignment.MAX_SHIFT..RegularHdrAlignment.MAX_SHIFT
}

@Composable
internal fun RegularHdrMotionDialog(
    source: RegularHdrSource,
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

    fun approvedRegion(): MotionRegion? {
        if (!hasLocalArea) return null
        val (left, top, right, bottom) = areaText.map { it.toIntOrNull() ?: return null }
        if (left !in 0 until right || top !in 0 until bottom ||
            right > recipe.crop.width || bottom > recipe.crop.height) return null
        return MotionRegion(left, top, right, bottom, localPolicy)
    }

    fun hasRevision(stops: List<Double>, offsets: List<RegularHdrAlignment.Offset>, region: MotionRegion?) =
        policy != currentPolicy || hasExposureEdits(stops) || offsets != currentOffsets || region != savedRegion

    fun updateOffset(index: Int, value: HdrBracketOffsetText) {
        if (working || bracketPanel !== visibleBracketPanel || value.x.length > 3 || value.y.length > 3 ||
            value == offsetText[index]) return
        discardPreview()
        status = null
        offsetText = offsetText.toMutableList().also { it[index] = value }
    }

    fun render() {
        if (working) return
        val stops = approvedStops() ?: return
        val offsets = approvedOffsets() ?: return
        val region = approvedRegion()
        if ((hasLocalArea && region == null) || !hasRevision(stops, offsets, region) ||
            !RegularHdrDevelop.coversRetainedCrop(recipe, offsets)) return
        val requested = policy
        val approvedExposureText = exposureText
        val approvedOffsetText = offsetText
        discardPreview()
        status = null
        working = true
        scope.launch {
            var unsubmitted: HdrMotionPreview? = null
            try {
                val revised = prepareHdrMotionRevision(context, source, requested, stops, offsets, region)
                unsubmitted = revised
                currentCoroutineContext().ensureActive()
                if (policy == requested && approvedRegion() == region && exposureText === approvedExposureText &&
                    offsetText === approvedOffsetText) {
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
                TextButton(
                    enabled = !working, modifier = Modifier.testTag("regular-hdr-motion-area"),
                    onClick = {
                        if (!working) {
                            discardPreview()
                            status = null
                            hasLocalArea = !hasLocalArea
                        }
                    }
                ) { Text(if (hasLocalArea) "Remove local motion area" else "Add local motion area") }
                if (hasLocalArea) {
                    Text("Motion policy inside the area", style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (option in MotionProtection.entries) {
                            FilterChip(selected = localPolicy == option, onClick = {
                                if (!working && hasLocalArea && localPolicy != option) {
                                    discardPreview()
                                    status = null
                                    localPolicy = option
                                }
                            }, label = { Text(option.label) }, enabled = !working,
                                modifier = Modifier.testTag("regular-hdr-local-policy-${option.name}"))
                        }
                    }
                    Text("Set edges in output pixels from the top-left corner.",
                        style = MaterialTheme.typography.bodySmall)
                    val edges = listOf("Left", "Top", "Right", "Bottom")
                    for (row in edges.indices.chunked(2)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (index in row) {
                                OutlinedTextField(
                                    value = areaText[index],
                                    onValueChange = { value ->
                                        if (!working && hasLocalArea && value.length <= 5 &&
                                            value.all { it in '0'..'9' } && value != areaText[index]) {
                                            discardPreview()
                                            status = null
                                            areaText = areaText.toMutableList().also { it[index] = value }
                                        }
                                    },
                                    singleLine = true, enabled = !working,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    label = { Text("${edges[index]} (px)") },
                                    modifier = Modifier.weight(1f).testTag("regular-hdr-motion-edge-$index")
                                )
                            }
                        }
                    }
                    if (approvedRegion() == null) Text(
                        "Use an area within the ${recipe.crop.width} × ${recipe.crop.height} output.",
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
                TextButton(onClick = ::render,
                    enabled = !working && stops != null && offsets != null && (!hasLocalArea || region != null) &&
                        hasRevision(stops, offsets, region) &&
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

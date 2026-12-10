package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularPanoramaDevelop
import com.greenezone.gzphotoeditor.editor.RegularPanoramaDevelop.ExcludedEndpoint
import com.greenezone.gzphotoeditor.editor.RegularPanoramaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private data class PanoramaReblendRequest(
    val feather: Int, val placements: List<RegularPanoramaDevelop.Placement>, val seams: Map<Int, Int>,
    val excluded: ExcludedEndpoint?
)

@Composable
internal fun RegularPanoramaReblendDialog(
    source: RegularPanoramaSource,
    onCancel: () -> Unit,
    onAdopt: (PreparedPanorama) -> Boolean
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val previous = source.recipe
    var text by remember(source.identity) { mutableStateOf(previous.feather.toString()) }
    val originalSeams = remember(source.identity) { previous.seamPositions() }
    var seams by remember(source.identity) { mutableStateOf(originalSeams) }
    var selectedSeamPair by remember(source.identity) { mutableIntStateOf(originalSeams.keys.firstOrNull() ?: 0) }
    var selectedShot by remember(source.identity) { mutableStateOf<Int?>(null) }
    var excluded by remember(source.identity) { mutableStateOf<ExcludedEndpoint?>(null) }
    val retained = RegularPanoramaDevelop.retainedShotIndices(previous.inputs.size, excluded)
    var placements by remember(source.identity) { mutableStateOf<Map<Int, RegularPanoramaSource.Position>>(emptyMap()) }
    var preview by remember(source.identity) { mutableStateOf<PanoramaPreparation?>(null) }
    var working by remember(source.identity) { mutableStateOf(false) }
    var status by remember(source.identity) { mutableStateOf<String?>(null) }

    fun changesIn(positions: Map<Int, RegularPanoramaSource.Position>) =
        positions.toSortedMap().map { (index, position) -> RegularPanoramaDevelop.Placement(index, position) }

    fun request(): PanoramaReblendRequest? {
        val feather = text.toIntOrNull()?.takeIf { it in 0..RegularPanoramaDevelop.MAX_FEATHER_PIXELS }
            ?: return null
        return PanoramaReblendRequest(feather, changesIn(placements), seams, excluded)
            .takeIf { feather != previous.feather || it.placements.isNotEmpty() || seams != originalSeams || excluded != null }
    }

    fun updatePosition(index: Int, position: RegularPanoramaSource.Position): Map<Int, RegularPanoramaSource.Position>? {
        val next = if (position == previous.inputs[index].position) placements - index
            else placements + (index to position)
        return try {
            RegularPanoramaDevelop.revisedRecipe(previous, previous.feather, changesIn(next),
                excluded = excluded)
            next
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun shiftedPlacements(dx: Int, dy: Int): Map<Int, RegularPanoramaSource.Position>? {
        val index = selectedShot ?: return null
        val position = placements[index] ?: previous.inputs[index].position
        return updatePosition(index, RegularPanoramaSource.Position(position.x + dx, position.y + dy))
    }

    fun clearPreview() {
        preview?.stage?.discard()
        preview = null
    }

    fun toggleExclusion(endpoint: ExcludedEndpoint, displayed: ExcludedEndpoint?) {
        if (working || excluded != displayed) return
        val next = endpoint.takeUnless { it == displayed }
        val remaining = RegularPanoramaDevelop.retainedShotIndices(previous.inputs.size, next)
        focus.clearFocus()
        clearPreview()
        status = null
        selectedShot = selectedShot?.coerceIn(remaining.first + 1, remaining.last)
        selectedSeamPair = selectedSeamPair.coerceIn(remaining.first, remaining.last - 1)
        excluded = next
    }

    fun setPlacements(next: Map<Int, RegularPanoramaSource.Position>?) {
        if (working || next == null || next == placements) return
        clearPreview()
        status = null
        placements = next
    }

    fun moveShot(dx: Int, dy: Int) = setPlacements(shiftedPlacements(dx, dy))

    DisposableEffect(source.identity) { onDispose { clearPreview() } }

    fun prepare(reblend: PanoramaReblendRequest) {
        if (working) return
        focus.clearFocus()
        clearPreview()
        working = true
        status = null
        scope.launch {
            var staged: PanoramaPreparation? = null
            try {
                staged = preparePanoramaReblend(
                    context, source, reblend.feather, reblend.placements, reblend.seams, reblend.excluded
                )
                currentCoroutineContext().ensureActive()
                if (request() == reblend) {
                    preview = staged
                    staged = null
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (problem: Exception) {
                status = problem.message ?: "Could not verify the retained panorama shots."
            } catch (_: OutOfMemoryError) {
                status = "There is not enough memory to reblend this panorama."
            } finally {
                staged?.stage?.discard()
                working = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Reblend panorama seam") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Adjust the seam feather or move shots. Opening the revised copy keeps the current panorama in working drafts.")
                if (previous.inputs.size > 2) {
                    val displayed = excluded
                    for (endpoint in listOf(ExcludedEndpoint.LAST, ExcludedEndpoint.FIRST)) {
                        val first = endpoint == ExcludedEndpoint.FIRST
                        FilterChip(
                            selected = displayed == endpoint, enabled = !working,
                            onClick = { toggleExclusion(endpoint, displayed) },
                            label = { Text(if (first) "Exclude first shot" else "Exclude last shot") },
                            modifier = Modifier.heightIn(min = 48.dp)
                                .testTag(if (first) "regular-panorama-exclude-first" else "regular-panorama-exclude-last")
                        )
                    }
                }
                if (retained.last - retained.first > 1) {
                    for (index in retained.first until retained.last) {
                        FilterChip(selected = selectedSeamPair == index, enabled = !working, onClick = {
                            if (!working && selectedSeamPair != index) {
                                selectedSeamPair = index
                            }
                        }, label = { Text("Shots " + (index + 1) + " and " + (index + 2)) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-seam-pair-$index"))
                    }
                }
                val displayedPair = selectedSeamPair
                val position = seams[displayedPair]
                FilterChip(selected = position != null, enabled = !working, onClick = {
                    if (!working && selectedSeamPair == displayedPair && seams[displayedPair] == position) {
                        focus.clearFocus()
                        clearPreview()
                        status = null
                        seams = if (position == null) seams + (displayedPair to 50) else seams - displayedPair
                        val currentFeather = text.toIntOrNull()
                        if (currentFeather == null || currentFeather !in 0..RegularPanoramaDevelop.MAX_FEATHER_PIXELS) {
                            text = previous.feather.toString()
                        }
                    }
                }, label = { Text("Set seam position") },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-manual-seam"))
                if (position != null) {
                    Text("Position in overlap · $position%")
                    Slider(value = position.toFloat(), onValueChange = {
                        val next = it.roundToInt()
                        if (!working && selectedSeamPair == displayedPair && displayedPair in seams &&
                            seams[displayedPair] != next) {
                            clearPreview()
                            status = null
                            seams = seams + (displayedPair to next)
                        }
                    }, enabled = !working, valueRange = 0f..100f, steps = 99,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag("regular-panorama-seam-position")
                            .semantics { contentDescription = "Position in overlap" })
                    val feather = text.toIntOrNull()?.takeIf { it in 0..RegularPanoramaDevelop.MAX_FEATHER_PIXELS }
                        ?: previous.feather
                    Text(if (feather == 0) "Hard seam" else "Seam feather · $feather px")
                    Slider(value = feather.toFloat(), onValueChange = {
                        val updated = it.roundToInt().toString()
                        if (!working && text != updated) {
                            clearPreview()
                            status = null
                            text = updated
                        }
                    }, enabled = !working, valueRange = 0f..RegularPanoramaDevelop.MAX_FEATHER_PIXELS.toFloat(),
                        steps = RegularPanoramaDevelop.MAX_FEATHER_PIXELS - 1,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag("regular-panorama-manual-feather")
                            .semantics { contentDescription = "Seam feather in pixels" })
                } else {
                    OutlinedTextField(
                        value = text,
                        onValueChange = {
                            if (!working && it != text && it.length <= 2 && it.all { c -> c in '0'..'9' }) {
                                clearPreview()
                                status = null
                                text = it
                            }
                        },
                        enabled = !working, singleLine = true, label = { Text("Seam feather (pixels)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                        supportingText = { Text("0–48 image pixels. 0 blends overlap with equal weights.") },
                        modifier = Modifier.fillMaxWidth().testTag("regular-panorama-reblend-feather")
                    )
                }
                val selected = selectedShot
                if (selected == null) {
                    TextButton(enabled = !working, onClick = { if (!working) selectedShot = retained.first + 1 },
                        modifier = Modifier.testTag("regular-panorama-adjust-shot")) { Text("Adjust shot position") }
                } else {
                    val position = placements[selected] ?: previous.inputs[selected].position
                    val reference = placements[retained.first] ?: previous.inputs[retained.first].position
                    Text("Shot ${retained.first + 1} stays fixed. Other shots must keep their neighboring overlaps.")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (index in (retained.first + 1)..retained.last) {
                            FilterChip(selected = selected == index, enabled = !working,
                                onClick = { if (!working) selectedShot = index },
                                label = { Text(if (index in placements) "Shot ${index + 1} · adjusted" else "Shot ${index + 1}") },
                                modifier = Modifier.testTag("regular-panorama-adjust-select-${index + 1}"))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = !working && shiftedPlacements(-1, 0) != null, onClick = { moveShot(-1, 0) },
                            modifier = Modifier.testTag("regular-panorama-adjust-left")) { Text("Left") }
                        Text("X ${position.x - reference.x} px", modifier = Modifier.align(Alignment.CenterVertically))
                        TextButton(enabled = !working && shiftedPlacements(1, 0) != null, onClick = { moveShot(1, 0) },
                            modifier = Modifier.testTag("regular-panorama-adjust-right")) { Text("Right") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = !working && shiftedPlacements(0, -1) != null, onClick = { moveShot(0, -1) },
                            modifier = Modifier.testTag("regular-panorama-adjust-up")) { Text("Up") }
                        Text("Y ${position.y - reference.y} px", modifier = Modifier.align(Alignment.CenterVertically))
                        TextButton(enabled = !working && shiftedPlacements(0, 1) != null, onClick = { moveShot(0, 1) },
                            modifier = Modifier.testTag("regular-panorama-adjust-down")) { Text("Down") }
                    }
                    val recorded = previous.inputs[selected].position
                    TextButton(enabled = !working && selected in placements && updatePosition(selected, recorded) != null,
                        onClick = { setPlacements(updatePosition(selected, recorded)) }) { Text("Use recorded position") }
                    if (retained.first in placements || placements.keys.count { it in retained } > 1) {
                        TextButton(enabled = !working,
                            onClick = { setPlacements(placements.filterKeys { it !in retained }) }
                        ) { Text("Reset all positions") }
                    }
                }
                if (working) Text("Verifying and reblending retained shots…")
                status?.let { Text(it, modifier = Modifier.testTag("regular-panorama-reblend-status")) }
                preview?.preview?.let { image ->
                    Image(image, contentDescription = "Reblended panorama seam preview",
                        modifier = Modifier.fillMaxWidth().heightIn(max = 190.dp).testTag("regular-panorama-reblend-preview"))
                }
            }
        },
        confirmButton = {
            val existing = preview
            if (existing == null) {
                TextButton(enabled = !working && request() != null,
                    onClick = { request()?.let(::prepare) },
                    modifier = Modifier.testTag("regular-panorama-reblend-render")) { Text("Preview reblend") }
            } else {
                TextButton(enabled = !working, onClick = {
                    if (working || preview !== existing) return@TextButton
                    preview = null
                    if (!onAdopt(existing.stage)) {
                        existing.stage.discard()
                        status = "This panorama changed. Reopen placement before reblending."
                    }
                }, modifier = Modifier.testTag("regular-panorama-reblend-adopt")) { Text("Open revised copy") }
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}

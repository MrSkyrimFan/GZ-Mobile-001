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
import com.greenezone.gzphotoeditor.editor.RegularPanoramaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private data class PanoramaReblendRequest(
    val feather: Int, val placements: List<RegularPanoramaDevelop.Placement>, val seams: Map<Int, Int>,
    val excluded: Int?, val turnDegrees: Int?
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
    val recordedTurn = previous.turnDegrees
    var turning by remember(source.identity) { mutableStateOf(false) }
    var turn by remember(source.identity) { mutableIntStateOf(recordedTurn) }
    var seams by remember(source.identity) { mutableStateOf(originalSeams) }
    var selectedSeamPair by remember(source.identity) { mutableIntStateOf(originalSeams.keys.firstOrNull() ?: 0) }
    var selectedShot by remember(source.identity) { mutableStateOf<Int?>(null) }
    var excluded by remember(source.identity) { mutableStateOf<Int?>(null) }
    val retained = RegularPanoramaDevelop.retainedShotIndices(previous.inputs.size, excluded)
    val retainedSeams = RegularPanoramaDevelop.retainedSeamPairs(retained).keys
    var placements by remember(source.identity) { mutableStateOf<Map<Int, RegularPanoramaSource.Position>>(emptyMap()) }
    var placementsBeforeRepair by remember(source.identity) {
        mutableStateOf<Map<Int, RegularPanoramaSource.Position>?>(null)
    }
    var preview by remember(source.identity) { mutableStateOf<PanoramaPreparation?>(null) }
    var working by remember(source.identity) { mutableStateOf(false) }
    var status by remember(source.identity) { mutableStateOf<String?>(null) }

    fun changesIn(positions: Map<Int, RegularPanoramaSource.Position>) =
        positions.toSortedMap().map { (index, position) -> RegularPanoramaDevelop.Placement(index, position) }

    fun placementFits(positions: Map<Int, RegularPanoramaSource.Position>, exclusion: Int?): Boolean =
        try {
            RegularPanoramaDevelop.revisedRecipe(previous, previous.feather, changesIn(positions), seams, exclusion)
            true
        } catch (_: IllegalArgumentException) {
            false
        }

    fun needsPlacementRepair(): Boolean = excluded?.let {
        it in 1 until previous.inputs.lastIndex && !placementFits(placements, it)
    } == true

    fun request(): PanoramaReblendRequest? {
        if (needsPlacementRepair()) return null
        val feather = text.toIntOrNull()?.takeIf { it in 0..RegularPanoramaDevelop.MAX_FEATHER_PIXELS }
            ?: return null
        val changedTurn = turn.takeIf { turning && it != recordedTurn }
        return PanoramaReblendRequest(feather, changesIn(placements), seams, excluded, changedTurn).takeIf {
            feather != previous.feather || it.placements.isNotEmpty() || seams != originalSeams ||
                excluded != null || changedTurn != null
        }
    }

    fun updatePosition(index: Int, position: RegularPanoramaSource.Position): Map<Int, RegularPanoramaSource.Position>? {
        if (index !in RegularPanoramaDevelop.retainedShotIndices(previous.inputs.size, excluded).drop(1)) return null
        val edge = RegularPanoramaSource.MAX_EDGE
        if (position.x !in -edge..edge || position.y !in -edge..edge) return null
        val next = if (position == previous.inputs[index].position) placements - index
            else placements + (index to position)
        // An invalid gap can take multiple one-pixel moves to close. Only the preview needs a valid recipe.
        return next.takeIf { needsPlacementRepair() || placementFits(it, excluded) }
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

    fun toggleExclusion(shot: Int, displayed: Int?) {
        if (working || excluded != displayed) return
        val next = shot.takeUnless { it == displayed }
        val startingPlacements = placementsBeforeRepair ?: placements
        val needsRepair = next != null && next in 1 until previous.inputs.lastIndex &&
            !placementFits(startingPlacements, next)
        val remaining = RegularPanoramaDevelop.retainedShotIndices(previous.inputs.size, next)
        val seamPairs = RegularPanoramaDevelop.retainedSeamPairs(remaining).keys
        focus.clearFocus()
        clearPreview()
        status = null
        placements = startingPlacements
        placementsBeforeRepair = startingPlacements.takeIf { needsRepair }
        selectedShot = if (needsRepair) remaining.firstOrNull { it > requireNotNull(next) }
            else selectedShot?.let { selected -> remaining.drop(1).minByOrNull { abs(it - selected) } }
        selectedSeamPair = selectedSeamPair.takeIf { it in seamPairs } ?: seamPairs.firstOrNull() ?: -1
        excluded = next
    }

    fun setPlacements(next: Map<Int, RegularPanoramaSource.Position>?) {
        if (working || next == null || next == placements) return
        clearPreview()
        status = null
        placements = next
    }

    fun moveShot(dx: Int, dy: Int) = setPlacements(shiftedPlacements(dx, dy))

    fun beginTurn() {
        if (working || turning || !previous.canTurnShot() || request() != null ||
            text.toIntOrNull() != previous.feather) return
        focus.clearFocus()
        status = null
        turning = true
    }

    fun turnShot(change: Int) {
        if (working || !turning) return
        val next = turn + change
        if (next !in -RegularPanoramaSource.MAX_TURN_DEGREES..RegularPanoramaSource.MAX_TURN_DEGREES) return
        try {
            RegularPanoramaDevelop.revisedRecipe(previous, previous.feather, emptyList(), turnDegrees = next)
        } catch (problem: IllegalArgumentException) {
            status = problem.message
            return
        }
        clearPreview()
        status = null
        turn = next
    }

    fun leaveTurn() {
        if (working || !turning) return
        clearPreview()
        status = null
        turn = recordedTurn
        turning = false
    }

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
                    context, source, reblend.feather, reblend.placements, reblend.seams, reblend.excluded,
                    reblend.turnDegrees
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
        title = { Text(if (turning) "Turn panorama shot" else "Reblend panorama seam") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Opening the revised copy keeps the current panorama in working drafts.")
                if (turning) {
                    val label = if (turn > 0) "+$turn" else turn.toString()
                    Text("Shot 2 turns around its center. Shot 1 stays fixed. Blending stays automatic.")
                    Text("Shot 2 turn · ${label}°")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = !working && turn > -RegularPanoramaSource.MAX_TURN_DEGREES,
                            onClick = { turnShot(-1) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-turn-left")) {
                            Text("Turn left")
                        }
                        TextButton(enabled = !working && turn < RegularPanoramaSource.MAX_TURN_DEGREES,
                            onClick = { turnShot(1) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-turn-right")) {
                            Text("Turn right")
                        }
                    }
                    TextButton(enabled = !working, onClick = ::leaveTurn) { Text("Keep recorded turn") }
                } else if (previous.canTurnShot()) {
                    TextButton(enabled = !working && request() == null && text.toIntOrNull() == previous.feather,
                        onClick = ::beginTurn,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-turn-open")) {
                        Text("Turn shot")
                    }
                }
                if (previous.inputs.size > 2) {
                    val displayed = excluded
                    val last = previous.inputs.lastIndex
                    for (shot in listOf(last, 0) + (1 until last)) {
                        val (label, tag) = when (shot) {
                            0 -> "Exclude first shot" to "regular-panorama-exclude-first"
                            last -> "Exclude last shot" to "regular-panorama-exclude-last"
                            else -> "Exclude shot ${shot + 1}" to "regular-panorama-exclude-shot-${shot + 1}"
                        }
                        FilterChip(
                            selected = displayed == shot, enabled = !working,
                            onClick = { toggleExclusion(shot, displayed) },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag(tag)
                        )
                    }
                    if (displayed != null && displayed in 1 until last) {
                        Text("The new overlap uses an automatic seam.")
                    }
                }
                if (retainedSeams.size > 1) {
                    for (index in retainedSeams) {
                        FilterChip(selected = selectedSeamPair == index, enabled = !working, onClick = {
                            if (!working && selectedSeamPair != index) {
                                selectedSeamPair = index
                            }
                        }, label = { Text("Shots " + (index + 1) + " and " + (index + 2)) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-seam-pair-$index"))
                    }
                }
                val displayedPair = selectedSeamPair.takeIf { !turning && it in retainedSeams }
                val position = displayedPair?.let(seams::get)
                if (!turning && recordedTurn != 0) Text("Manual seam positioning requires two unturned shots.")
                if (displayedPair != null) FilterChip(selected = position != null, enabled = !working && recordedTurn == 0, onClick = {
                    if (!working && !turning && recordedTurn == 0 &&
                        selectedSeamPair == displayedPair && seams[displayedPair] == position) {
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
                if (displayedPair != null && position != null) {
                    if (retained.size > 2) {
                        Text("Where another shot covers this overlap, blending stays automatic.")
                    }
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
                } else if (!turning) {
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
                if (!turning && selected == null) {
                    TextButton(enabled = !working, onClick = { if (!working && !turning) selectedShot = retained[1] },
                        modifier = Modifier.testTag("regular-panorama-adjust-shot")) { Text("Adjust shot position") }
                } else if (!turning && selected != null) {
                    val position = placements[selected] ?: previous.inputs[selected].position
                    val referenceIndex = retained.first()
                    val reference = placements[referenceIndex] ?: previous.inputs[referenceIndex].position
                    Text("Shot ${referenceIndex + 1} stays fixed. Other shots must keep their neighboring overlaps.")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (index in retained.drop(1)) {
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
                    if (referenceIndex in placements || placements.keys.count { it in retained } > 1) {
                        TextButton(enabled = !working,
                            onClick = { setPlacements(placements.filterKeys { it !in retained }) }
                        ) { Text("Reset all positions") }
                    }
                }
                if (working) Text("Verifying and reblending retained shots…")
                val visibleStatus = if (needsPlacementRepair()) "Keep enough overlap between neighboring panorama shots."
                    else status
                visibleStatus?.let { Text(it, modifier = Modifier.testTag("regular-panorama-reblend-status")) }
                preview?.preview?.let { image ->
                    val description = if (turning) "Turned panorama preview" else "Reblended panorama seam preview"
                    Image(image, contentDescription = description,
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

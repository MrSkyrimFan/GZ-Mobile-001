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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularPanoramaDevelop
import com.greenezone.gzphotoeditor.editor.RegularPanoramaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private data class PanoramaReblendRequest(val feather: Int, val placement: RegularPanoramaDevelop.Placement?)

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
    var placement by remember(source.identity) { mutableStateOf<RegularPanoramaDevelop.Placement?>(null) }
    var preview by remember(source.identity) { mutableStateOf<PanoramaPreparation?>(null) }
    var working by remember(source.identity) { mutableStateOf(false) }
    var status by remember(source.identity) { mutableStateOf<String?>(null) }

    fun request(): PanoramaReblendRequest? {
        val feather = text.toIntOrNull()?.takeIf { it in 0..RegularPanoramaDevelop.MAX_FEATHER_PIXELS }
            ?: return null
        val moved = placement?.takeIf { it.position != previous.inputs[it.shotIndex].position }
        return PanoramaReblendRequest(feather, moved).takeIf { feather != previous.feather || moved != null }
    }

    fun shiftedPlacement(dx: Int, dy: Int): RegularPanoramaDevelop.Placement? {
        val current = placement ?: return null
        val next = current.copy(position = RegularPanoramaSource.Position(current.position.x + dx, current.position.y + dy))
        return try {
            RegularPanoramaDevelop.revisedRecipe(previous, previous.feather, next)
            next
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun clearPreview() {
        preview?.stage?.discard()
        preview = null
    }

    fun selectShot(index: Int?) {
        if (working || placement?.shotIndex == index) return
        clearPreview()
        status = null
        placement = index?.let { RegularPanoramaDevelop.Placement(it, previous.inputs[it].position) }
    }

    fun moveShot(dx: Int, dy: Int) {
        if (working) return
        val next = shiftedPlacement(dx, dy) ?: return
        clearPreview()
        status = null
        placement = next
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
                staged = preparePanoramaReblend(context, source, reblend.feather, reblend.placement)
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
                Text("Adjust the seam feather or move one shot. Opening the revised copy keeps the current panorama in working drafts.")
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
                val selected = placement
                if (selected == null) {
                    TextButton(enabled = !working, onClick = { selectShot(1) },
                        modifier = Modifier.testTag("regular-panorama-adjust-shot")) { Text("Adjust shot position") }
                } else {
                    Text("Shot 1 stays fixed. Move one other shot within the available overlap.")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (index in 1 until previous.inputs.size) {
                            FilterChip(selected = selected.shotIndex == index, enabled = !working,
                                onClick = { selectShot(index) }, label = { Text("Shot ${index + 1}") },
                                modifier = Modifier.testTag("regular-panorama-adjust-select-${index + 1}"))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = !working && shiftedPlacement(-1, 0) != null, onClick = { moveShot(-1, 0) },
                            modifier = Modifier.testTag("regular-panorama-adjust-left")) { Text("Left") }
                        Text("X ${selected.position.x} px", modifier = Modifier.align(Alignment.CenterVertically))
                        TextButton(enabled = !working && shiftedPlacement(1, 0) != null, onClick = { moveShot(1, 0) },
                            modifier = Modifier.testTag("regular-panorama-adjust-right")) { Text("Right") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = !working && shiftedPlacement(0, -1) != null, onClick = { moveShot(0, -1) },
                            modifier = Modifier.testTag("regular-panorama-adjust-up")) { Text("Up") }
                        Text("Y ${selected.position.y} px", modifier = Modifier.align(Alignment.CenterVertically))
                        TextButton(enabled = !working && shiftedPlacement(0, 1) != null, onClick = { moveShot(0, 1) },
                            modifier = Modifier.testTag("regular-panorama-adjust-down")) { Text("Down") }
                    }
                    TextButton(enabled = !working, onClick = { selectShot(null) }) { Text("Use recorded position") }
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

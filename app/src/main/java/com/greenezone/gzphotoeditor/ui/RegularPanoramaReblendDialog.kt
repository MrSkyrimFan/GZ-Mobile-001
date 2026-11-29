package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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

@Composable
internal fun RegularPanoramaReblendDialog(
    source: RegularPanoramaSource,
    onCancel: () -> Unit,
    onAdopt: (PreparedPanorama) -> Boolean
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var text by remember(source.identity) { mutableStateOf(source.recipe.feather.toString()) }
    var preview by remember(source.identity) { mutableStateOf<PanoramaPreparation?>(null) }
    var working by remember(source.identity) { mutableStateOf(false) }
    var status by remember(source.identity) { mutableStateOf<String?>(null) }
    val changed = text.toIntOrNull()?.takeIf {
        it != source.recipe.feather && it in 0..RegularPanoramaDevelop.MAX_FEATHER_PIXELS
    }

    fun clearPreview() {
        preview?.stage?.discard()
        preview = null
    }

    DisposableEffect(source.identity) { onDispose { clearPreview() } }

    fun prepare(feather: Int) {
        if (working) return
        focus.clearFocus()
        clearPreview()
        working = true
        status = null
        scope.launch {
            var staged: PanoramaPreparation? = null
            try {
                staged = preparePanoramaReblend(context, source, feather)
                currentCoroutineContext().ensureActive()
                if (text.toIntOrNull() == feather) {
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
                Text("Reblend the original shots at their recorded positions. The current panorama will stay in working drafts when you open the revised copy.")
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
                TextButton(enabled = !working && changed != null,
                    onClick = { changed?.let(::prepare) },
                    modifier = Modifier.testTag("regular-panorama-reblend-render")) { Text("Preview reblend") }
            } else {
                TextButton(enabled = !working, onClick = {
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

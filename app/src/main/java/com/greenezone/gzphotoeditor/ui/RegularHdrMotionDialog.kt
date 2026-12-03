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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.MotionProtection
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    var policy by remember(source.identity) { mutableStateOf(currentPolicy) }
    var exposureText by remember(source.identity) { mutableStateOf(currentStops.map { it.toString() }) }
    var exposurePanel by remember(source.identity) { mutableStateOf<Any?>(null) }
    val visibleExposurePanel = exposurePanel
    var bracketNames by remember(source.identity) { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(source.identity, visibleExposurePanel != null) {
        if (visibleExposurePanel != null && bracketNames == null) {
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
            exposurePanel = null
            discardPreview()
        }
    }

    fun approvedStops(): List<Double>? {
        val stops = exposureText.mapNotNull(::parseBracketStops)
        return stops.takeIf { it.size == currentStops.size && RegularHdrDevelop.hasExposureSpan(it) }
    }

    fun hasExposureEdits(stops: List<Double>) = stops.indices.any { stops[it] != currentStops[it] }

    fun hasRevision(stops: List<Double>) = policy != currentPolicy || hasExposureEdits(stops)

    fun render() {
        if (working) return
        val stops = approvedStops() ?: return
        if (!hasRevision(stops)) return
        val requested = policy
        val approvedText = exposureText
        discardPreview()
        status = null
        working = true
        scope.launch {
            var unsubmitted: HdrMotionPreview? = null
            try {
                val revised = prepareHdrMotionRevision(context, source, requested, stops)
                unsubmitted = revised
                currentCoroutineContext().ensureActive()
                if (policy == requested && exposureText === approvedText) {
                    preview = revised
                    exposurePanel = null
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
                Text("Use the original brackets at their recorded positions. Opening a revised copy keeps the current merge in working drafts.")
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
                TextButton(onClick = { exposurePanel = if (exposurePanel == null) Any() else null },
                    enabled = !working, modifier = Modifier.testTag("regular-hdr-bracket-exposures")) {
                    Text(if (visibleExposurePanel != null) "Hide bracket exposures" else "Adjust bracket exposures")
                }
                if (visibleExposurePanel != null) {
                    recipe.inputs.forEachIndexed { index, input ->
                        val name = bracketNames?.get(index) ?: "Photo ${index + 1}"
                        if (input.identity.sha256 == recipe.referenceSha256) {
                            Text("$name · Reference · ${input.stops} EV", style = MaterialTheme.typography.bodyMedium)
                        } else {
                            OutlinedTextField(
                                value = exposureText[index],
                                onValueChange = { value ->
                                    if (!working && exposurePanel === visibleExposurePanel &&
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
                        }
                    }
                    if (approvedStops() == null) {
                        Text("Enter exposures from −12 to +12 EV with at least two distinct stops no more than 12 apart.",
                            style = MaterialTheme.typography.bodySmall)
                    }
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
                TextButton(onClick = ::render, enabled = !working && stops?.let(::hasRevision) == true,
                    modifier = Modifier.testTag("regular-hdr-motion-preview-action")) {
                    Text(if (stops?.let(::hasExposureEdits) == true) "Preview HDR revision" else "Preview motion protection")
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

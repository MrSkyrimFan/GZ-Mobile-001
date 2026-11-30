package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.MotionProtection
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun RegularHdrMotionDialog(
    source: RegularHdrSource,
    onCancel: () -> Unit,
    onAdopt: (PreparedHdrMerge) -> Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentPolicy = source.recipe.motionProtection
    var policy by remember(source.identity) { mutableStateOf(currentPolicy) }
    var preview by remember(source.identity) { mutableStateOf<HdrMotionPreview?>(null) }
    var working by remember(source.identity) { mutableStateOf(false) }
    var status by remember(source.identity) { mutableStateOf<String?>(null) }

    fun discardPreview() {
        preview?.stage?.discard()
        preview = null
    }

    DisposableEffect(source.identity) { onDispose { discardPreview() } }

    fun render() {
        if (working || policy == currentPolicy) return
        val requested = policy
        discardPreview()
        status = null
        working = true
        scope.launch {
            var unsubmitted: HdrMotionPreview? = null
            try {
                val revised = prepareHdrMotionRevision(context, source, requested)
                unsubmitted = revised
                currentCoroutineContext().ensureActive()
                if (policy == requested) {
                    preview = revised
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
                TextButton(onClick = ::render, enabled = !working && policy != currentPolicy,
                    modifier = Modifier.testTag("regular-hdr-motion-preview-action")) { Text("Preview motion protection") }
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

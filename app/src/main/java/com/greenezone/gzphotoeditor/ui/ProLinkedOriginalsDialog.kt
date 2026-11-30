package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.LinkedProProjectFile
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The controller holds URI choices until the exact pending Pro departure accepts the whole project. */
@Composable
internal fun ProLinkedOriginalsDialog(
    plan: LinkedProProjectFile.Plan,
    context: Context,
    isRelink: Boolean,
    ownsRequest: () -> Boolean,
    onOpened: suspend (LinkedProProjectFile.Verified) -> Boolean,
    onCancel: () -> Unit
) {
    val owns by rememberUpdatedState(ownsRequest)
    val open by rememberUpdatedState(onOpened)
    val scope = rememberCoroutineScope()
    var choices by remember(plan) { mutableStateOf<Map<String, Uri>>(emptyMap()) }
    var pending by remember(plan) { mutableStateOf<LinkedProProjectFile.Slot?>(null) }
    var working by remember(plan) { mutableStateOf<String?>(null) }
    var error by remember(plan) { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val slot = pending
        pending = null
        if (slot == null || uri == null || !owns() || working != null) return@rememberLauncherForActivityResult
        working = "Checking the original photo…"
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    LinkedProProjectFile.verify(context, slot, uri) { job.ensureActive() }
                }
                if (owns()) choices = choices + (slot.key to uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: ProMaskSource.Changed) {
                if (owns()) error = "This file differs from the recorded original. Choose a matching copy."
            } catch (_: OutOfMemoryError) {
                if (owns()) error = "There is not enough memory to check this original."
            } catch (_: Exception) {
                if (owns()) error = "The original could not be read. Choose another matching copy."
            } finally {
                working = null
            }
        }
    }
    val canChoose = pending == null && working == null
    AlertDialog(
        modifier = Modifier.testTag("pro-linked-originals"),
        onDismissRequest = { if (canChoose && owns()) onCancel() },
        title = { Text(if (isRelink) "Relink original photo" else "Relink original photos") },
        text = {
            Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (plan.slots.isEmpty()) Text("This project contains no external photos.")
                for ((index, slot) in plan.slots.withIndex()) {
                    val number = index + 1
                    val size = slot.source.size
                    Column(Modifier.testTag("pro-link-slot-$number")) {
                        Text("Original $number · ${size.width} × ${size.height}")
                        if (slot.currentNames.isNotEmpty()) Text("Layers · " + slot.currentNames.joinToString())
                        if (slot.resetNames.isNotEmpty()) Text("Reset layers · " + slot.resetNames.joinToString())
                        TextButton(enabled = canChoose, onClick = {
                            if (owns() && pending == null && working == null) {
                                error = null
                                pending = slot
                                try { pick.launch(arrayOf("image/*")) }
                                catch (_: Exception) {
                                    pending = null
                                    error = "The photo picker could not be opened."
                                }
                            }
                        }, modifier = Modifier.heightIn(min = 48.dp).testTag("pro-link-choose-$number")) {
                            Text(if (slot.key in choices) "Change original $number…" else "Choose original $number…")
                        }
                    }
                }
                working?.let { Text(it) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = canChoose && choices.size == plan.slots.size, onClick = {
                if (!owns() || pending != null || working != null || choices.size != plan.slots.size) return@TextButton
                val selected = choices
                working = "Verifying the linked originals…"
                error = null
                scope.launch {
                    var verified: LinkedProProjectFile.Verified? = null
                    try {
                        withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            verified = plan.resolve(context, selected) { job.ensureActive() }
                        }
                        val ready = requireNotNull(verified)
                        if (owns() && open(ready)) ready.adopted()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: ProMaskSource.Changed) {
                        if (owns()) error = "An original changed. Choose the matching original again."
                    } catch (_: OutOfMemoryError) {
                        if (owns()) error = "There is not enough memory to check these originals."
                    } catch (failure: Exception) {
                        if (owns()) error = failure.message ?: "The linked originals could not be opened."
                    } finally {
                        withContext(NonCancellable + Dispatchers.IO) { verified?.close() }
                        working = null
                    }
                }
            }, modifier = Modifier.testTag("pro-link-confirm")) {
                Text(if (isRelink) "Relink original" else "Open linked project")
            }
        },
        dismissButton = {
            TextButton(enabled = canChoose, onClick = { if (owns()) onCancel() }) { Text("Cancel") }
        }
    )
}

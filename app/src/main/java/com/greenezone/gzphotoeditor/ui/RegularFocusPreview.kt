package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.RegularCatalogSourceBytes
import com.greenezone.gzphotoeditor.editor.RegularFocusSource
import com.greenezone.gzphotoeditor.editor.RegularFocusStack
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

internal class RegularFocusPreview private constructor(
    val composite: PrecisionPng16.DisplayProxy,
    val map: PrecisionPng16.DisplayProxy,
    val width: Int,
    val height: Int,
    val inputs: List<RegularFocusSource.Input>,
    val palette: List<Int>,
    val referenceSha256: String,
    val manualRegions: List<RegularFocusStack.ManualRegion>
) {
    companion object {
        fun from(source: RegularFocusSource, checkActive: () -> Unit): RegularFocusPreview = RegularFocusPreview(
            source.displayProxy(400, 0f, checkActive), source.focusMap(400, checkActive),
            source.identity.width, source.identity.height, source.recipe.inputs,
            source.recipe.inputs.indices.map(source::focusColor),
            source.recipe.referenceSha256, source.recipe.manualRegions
        )
    }
}

internal fun holdFocusReadGrant(context: Context, uri: Uri) {
    try {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (_: SecurityException) {
        // A confirmed focus stack has original bytes verified even with a session-only grant.
    }
}

internal suspend fun verifyFocusPreviewInputs(context: Context, preview: RegularFocusPreview) =
    verifyRetainedFocusInputs(context, preview.inputs)

internal suspend fun verifyFocusRegionRevision(context: Context, stage: PreparedFocusStack) =
    verifyRetainedFocusInputs(context, requireNotNull(stage.revisedRecipe).inputs)

private suspend fun verifyRetainedFocusInputs(context: Context, inputs: List<RegularFocusSource.Input>) {
    val job = currentCoroutineContext()
    runInterruptible(Dispatchers.IO) {
        val buffer = ByteArray(32 * 1024)
        for (input in inputs) {
            job.ensureActive()
            val exact = try {
                context.contentResolver.openInputStream(Uri.parse(input.uri))?.use { bytes ->
                    RegularCatalogSourceBytes.matches(bytes, input.identity.sha256, input.identity.byteLength, buffer) {
                        job.ensureActive()
                    }
                } == true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (!exact) throw IOException("A focus photo changed or is unavailable. Preview the stack again.")
        }
        job.ensureActive()
    }
}

@Composable
internal fun RegularFocusPreviewDisplay(
    preview: RegularFocusPreview,
    photos: List<ChosenFocusPhoto>,
    canDiscard: Boolean,
    discardLabel: String,
    onDiscard: () -> Unit
) {
    var showMap by remember(preview) { mutableStateOf(false) }
    val proxy = if (showMap) preview.map else preview.composite
    val bitmap = remember(proxy) {
        Bitmap.createBitmap(proxy.straightArgb, proxy.width, proxy.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Text("Aligned focus preview · ${preview.width} × ${preview.height}",
        modifier = Modifier.testTag("regular-focus-preview-ready"), style = MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DockChip("Composite", !showMap, true) { showMap = false }
        DockChip("Source map", showMap, true) { showMap = true }
    }
    Image(bitmap, if (showMap) "Preview source-selection map" else "Preview of the aligned focus composite",
        Modifier.fillMaxWidth().heightIn(max = 215.dp)
            .testTag(if (showMap) "regular-focus-preview-map" else "regular-focus-preview-composite"))
    if (proxy.width != preview.width || proxy.height != preview.height) {
        Text("Reduced preview · Opens at full size", style = MaterialTheme.typography.bodySmall)
    }
    preview.manualRegions.forEach { selection ->
        val rect = selection.region
        val single = preview.manualRegions.size == 1
        val label = if (single) "Manual region" else "Manual region ${selection.id}"
        val tag = if (single) "regular-focus-preview-manual" else "regular-focus-preview-manual-${selection.id}"
        Text("$label · ${rect.left}, ${rect.top} to ${rect.right}, ${rect.bottom} px",
            modifier = Modifier.testTag(tag))
    }
    if (showMap) {
        Text("Dim areas use the reference. Lightened areas use a manual donor.")
        preview.inputs.forEachIndexed { index, input ->
            val name = photos.firstOrNull { it.uri.toString() == input.uri }?.name ?: "Focus photo ${index + 1}"
            val reference = if (input.identity.sha256 == preview.referenceSha256) " · Reference" else ""
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(12.dp).background(Color(preview.palette[index])))
                Text(name + reference, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    TextButton(onClick = onDiscard, enabled = canDiscard,
        modifier = Modifier.heightIn(min = 48.dp).testTag("regular-focus-preview-discard")) {
        Text(discardLabel)
    }
}

package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.RegularHdrLinearSource
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularHdrWhitePoint
import com.greenezone.gzphotoeditor.editor.toneMappedSdrProxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class HdrSdrProof(val whitePoint: RegularHdrWhitePoint, val image: ImageBitmap)

@Composable
internal fun RegularHdrSdrExportDialog(
    source: RegularHdrLinearSource, document: EditDocument, onDismiss: () -> Unit, onExport: (RegularHdrWhitePoint) -> Unit
) {
    val context = LocalContext.current
    var whitePoint by remember(source.identity, document) { mutableStateOf(RegularHdrWhitePoint.FOUR) }
    var proof by remember(source.identity, document, whitePoint) { mutableStateOf<HdrSdrProof?>(null) }
    var problem by remember(source.identity, document, whitePoint) { mutableStateOf<String?>(null) }

    LaunchedEffect(source.identity, document, whitePoint) {
        val selected = whitePoint
        var unclaimed: Bitmap? = null
        try {
            val rendered = withContext(Dispatchers.Default) {
                val task = currentCoroutineContext()
                val raster = source.toneMappedSdrProxy(512, document, selected, context.cacheDir) { task.ensureActive() }
                task.ensureActive()
                Bitmap.createBitmap(raster.straightArgb, raster.width, raster.height, Bitmap.Config.ARGB_8888)
                    .also { unclaimed = it }
            }
            currentCoroutineContext().ensureActive()
            proof = HdrSdrProof(selected, rendered.asImageBitmap())
            unclaimed = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            currentCoroutineContext().ensureActive()
            problem = "There is not enough memory for the SDR proof."
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            problem = "Could not render the SDR proof."
        } finally {
            unclaimed?.recycle()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export tone-mapped SDR") },
        text = {
            Column(Modifier.heightIn(max = 390.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val sourceDescription = if (source is RegularHdrSource) "scene-linear HDR project" else "HDR PQ project"
                Text("16-bit sRGB PNG. Your $sourceDescription stays editable.")
                Text("Highlight white point")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RegularHdrWhitePoint.entries.forEach { value ->
                        FilterChip(selected = whitePoint == value, onClick = { whitePoint = value },
                            label = { Text(value.multiplier.toString() + "×") },
                            modifier = Modifier.testTag("regular-hdr-sdr-white-" + value.multiplier))
                    }
                }
                Text("A higher white point rolls more highlight detail into the SDR range. The proof includes your current exposure.")
                val ready = proof?.takeIf { it.whitePoint == whitePoint }
                if (ready != null) {
                    Text("SDR proof · " + whitePoint.multiplier + "× white")
                    Image(ready.image, "Tone-mapped SDR proof", Modifier.fillMaxWidth()
                        .heightIn(max = 250.dp).testTag("regular-hdr-sdr-proof"))
                } else Text(problem ?: "Rendering SDR proof…")
            }
        },
        confirmButton = {
            TextButton(enabled = proof?.whitePoint == whitePoint, onClick = {
                val ready = proof?.takeIf { it.whitePoint == whitePoint }
                if (ready != null) onExport(ready.whitePoint)
            }, modifier = Modifier.testTag("regular-hdr-sdr-export")) { Text("Export 16-bit PNG") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

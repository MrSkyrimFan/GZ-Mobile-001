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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifFramingImages
import com.greenezone.gzphotoeditor.editor.GifMath

internal data class GifFramingOffer(
    val token: WorkspaceOperationToken,
    val original: GifDocument,
    val corrected: GifDocument,
    val images: GifFramingImages
)

@Composable
internal fun GifFramingDialog(offer: GifFramingOffer, onAdopt: () -> Unit, onDismiss: () -> Unit) {
    DisposableEffect(offer) {
        onDispose { offer.images.close() }
    }
    val before = remember(offer) { offer.images.before.asImageBitmap() }
    val after = remember(offer) { offer.images.after.asImageBitmap() }
    val originalDimensions = GifMath.dimensions(offer.original)
    val correctedDimensions = GifMath.dimensions(offer.corrected)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Compare GIF framing") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Display correction uses the source’s pixel aspect. Your crop, canvas and timing settings carry over.")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Current")
                        Text("${originalDimensions.first} × ${originalDimensions.second}")
                        Image(before, "Current GIF framing", Modifier.fillMaxWidth().heightIn(max = 170.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Corrected")
                        Text("${correctedDimensions.first} × ${correctedDimensions.second}")
                        Image(after, "Corrected GIF framing", Modifier.fillMaxWidth().heightIn(max = 170.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onAdopt) { Text("Save corrected copy") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep current") } }
    )
}

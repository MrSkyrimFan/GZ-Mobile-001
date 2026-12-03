package com.greenezone.gzphotoeditor.ui

import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.ImageView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Plays the encoded file at its own frame timings without replacing the edit session. */
@Composable
internal fun SavedGifPreviewDialog(uri: Uri, onClose: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    EncodedGifPreviewDialog(uri, source = { ImageDecoder.createSource(resolver, uri) },
        title = "Saved GIF preview", tag = "saved-gif-encoded-preview", onClose = onClose)
}

@Composable
internal fun StagedGifPreviewDialog(stage: StagedGifPreview, onSave: () -> Unit, onClose: () -> Unit) {
    EncodedGifPreviewDialog(stage, source = { ImageDecoder.createSource(stage.file) },
        title = "Encoded GIF preview", tag = "staged-gif-encoded-preview", onClose = onClose, onSave = onSave)
}

@Composable
private fun EncodedGifPreviewDialog(
    key: Any, source: () -> ImageDecoder.Source, title: String, tag: String, onClose: () -> Unit,
    onSave: (() -> Unit)? = null
) {
    val viewport = LocalConfiguration.current.screenHeightDp
    var image by remember(key) { mutableStateOf<Drawable?>(null) }
    var failure by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) {
        try {
            image = withContext(Dispatchers.IO) {
                ImageDecoder.decodeDrawable(source()) { decoder, header, _ ->
                    require(header.mimeType == "image/gif")
                    val (width, height) = header.size.let { it.width to it.height }
                    val longest = maxOf(width, height)
                    if (longest > MAX_PREVIEW_EDGE) {
                        decoder.setTargetSize(
                            (width.toLong() * MAX_PREVIEW_EDGE / longest).toInt().coerceAtLeast(1),
                            (height.toLong() * MAX_PREVIEW_EDGE / longest).toInt().coerceAtLeast(1)
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = true
        } catch (_: OutOfMemoryError) {
            failure = true
        }
    }
    val encoded = image
    val animation = encoded as? AnimatedImageDrawable
    val fileRepeats = remember(animation) { animation?.repeatCount }
    var previewRepeats by remember(animation) { mutableStateOf(fileRepeats) }
    val repeatLabel = when (fileRepeats) {
        null -> null
        AnimatedImageDrawable.REPEAT_INFINITE -> "File loops forever"
        0 -> "File plays once"
        1 -> "File repeats once"
        else -> "File repeats $fileRepeats times"
    }

    fun replay(repeats: Int?) {
        val drawable = encoded as? Animatable ?: return
        drawable.stop()
        if (animation != null && repeats != null) {
            animation.repeatCount = repeats
            previewRepeats = animation.repeatCount
        }
        drawable.start()
    }

    DisposableEffect(encoded) {
        onDispose { (encoded as? Animatable)?.stop() }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            when {
                failure -> Text("The GIF could not be opened for preview.")
                encoded != null -> Column {
                    repeatLabel?.let { label ->
                        Text(if (fileRepeats != 0 && previewRepeats == 0) "Preview plays once · $label" else label)
                    }
                    AndroidView(
                        factory = { context -> ImageView(context).apply {
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            contentDescription = "Encoded GIF animation"
                        } },
                        modifier = Modifier.fillMaxWidth().height((viewport * .48f).coerceIn(120f, 360f).dp)
                            .testTag(tag),
                        update = { view ->
                            if (view.drawable !== encoded) {
                                view.setImageDrawable(encoded)
                                (encoded as? Animatable)?.start()
                            }
                        }
                    )
                }
                else -> CircularProgressIndicator()
            }
        },
        confirmButton = {
            if (onSave == null) TextButton(onClick = onClose) { Text("Close preview") }
            else TextButton(enabled = encoded != null, onClick = onSave) { Text("Save this GIF") }
        },
        dismissButton = {
            Column {
                if (encoded is Animatable) Row {
                    TextButton(onClick = { replay(fileRepeats) }) { Text("Replay") }
                    if (fileRepeats != null && fileRepeats != 0) {
                        TextButton(onClick = { replay(0) }) { Text("Play once") }
                    }
                }
                if (onSave != null) TextButton(onClick = onClose) { Text("Close preview") }
            }
        }
    )
}

private const val MAX_PREVIEW_EDGE = 720

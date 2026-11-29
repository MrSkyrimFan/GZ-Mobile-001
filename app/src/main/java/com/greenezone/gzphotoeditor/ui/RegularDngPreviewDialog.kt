package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularDngPreview
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val dngPreviewReader = Mutex()
private const val MaxPreviewDisplayEdge = 1200
private const val MinimumCacheReserve = 16L * 1024 * 1024

internal data class DngEmbeddedPreview(
    val bitmap: Bitmap,
    val sourceSha256: String,
    val sourceBytes: Long,
    val width: Int,
    val height: Int
)

internal suspend fun readDngEmbeddedPreview(context: Context, uri: Uri): DngEmbeddedPreview {
    require(uri.scheme == "content" && !uri.authority.isNullOrEmpty())
    val coroutine = currentCoroutineContext()
    // Limit overlapping provider reads even if a canceled provider fails to close immediately.
    return dngPreviewReader.withLock {
        var unclaimed: Bitmap? = null
        try {
            val preview = runInterruptible(Dispatchers.IO) {
                val limit = minOf(RegularDngPreview.MAX_CONTAINER_BYTES, context.cacheDir.usableSpace - MinimumCacheReserve)
                if (limit < 8) throw IOException("There is not enough temporary storage to read the DNG preview.")
                val staged = File.createTempFile("dng-embedded-preview-", ".tmp", context.cacheDir)
                try {
                    val hash = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    val buffer = ByteArray(32 * 1024)
                    val original = context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open the DNG.")
                    original.use { input ->
                        staged.outputStream().buffered().use { output ->
                            while (true) {
                                coroutine.ensureActive()
                                val read = input.read(buffer, 0, minOf(limit - size + 1L, buffer.size.toLong()).toInt())
                                if (read < 0) break
                                if (read == 0) throw IOException("Could not read the DNG.")
                                size += read
                                if (size > limit) throw IOException("The DNG preview source exceeds available size or storage.")
                                hash.update(buffer, 0, read)
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                    check(staged.length() == size)
                    val jpeg = RegularDngPreview.extract(staged, coroutine::ensureActive)
                    val fingerprint = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                    coroutine.ensureActive()
                    val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpeg.encoded))) { decoder, info, _ ->
                        require(info.mimeType == "image/jpeg" && info.size.width == jpeg.width && info.size.height == jpeg.height)
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                        decoder.setOnPartialImageListener { false }
                        val edge = maxOf(jpeg.width, jpeg.height)
                        if (edge > MaxPreviewDisplayEdge) {
                            decoder.setTargetSize(
                                (jpeg.width * MaxPreviewDisplayEdge / edge).coerceAtLeast(1),
                                (jpeg.height * MaxPreviewDisplayEdge / edge).coerceAtLeast(1)
                            )
                        }
                    }
                    try {
                        coroutine.ensureActive()
                        val matrix = Matrix()
                        when (jpeg.orientation) {
                            2 -> matrix.setScale(-1f, 1f)
                            3 -> matrix.setRotate(180f)
                            4 -> matrix.setScale(1f, -1f)
                            5 -> {
                                matrix.setRotate(90f)
                                matrix.postScale(-1f, 1f)
                            }
                            6 -> matrix.setRotate(90f)
                            7 -> {
                                matrix.setRotate(-90f)
                                matrix.postScale(-1f, 1f)
                            }
                            8 -> matrix.setRotate(-90f)
                        }
                        val displayed = if (jpeg.orientation == 1) decoded
                            else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, false)
                        if (displayed !== decoded) decoded.recycle()
                        unclaimed = displayed
                        val rotated = jpeg.orientation >= 5
                        DngEmbeddedPreview(displayed, fingerprint, size,
                            if (rotated) jpeg.height else jpeg.width, if (rotated) jpeg.width else jpeg.height)
                    } catch (failure: Throwable) {
                        decoded.recycle()
                        throw failure
                    }
                } finally {
                    staged.delete()
                }
            }
            unclaimed = null
            preview
        } finally {
            unclaimed?.recycle()
        }
    }
}

@Composable
internal fun RegularDngPreviewDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<DngEmbeddedPreview?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        choosing = false
        if (uri != null && !loading) {
            result = null
            status = null
            loading = true
            scope.launch {
                var unmounted: DngEmbeddedPreview? = null
                try {
                    val preview = readDngEmbeddedPreview(context, uri)
                    unmounted = preview
                    currentCoroutineContext().ensureActive()
                    result = preview
                    unmounted = null
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: OutOfMemoryError) {
                    currentCoroutineContext().ensureActive()
                    status = "There is not enough memory to show this DNG preview."
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    status = "No supported embedded JPEG preview could be opened."
                } finally {
                    unmounted?.bitmap?.recycle()
                    loading = false
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("DNG embedded preview") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("View the JPEG saved inside a DNG. This preview does not develop or open the RAW photo for editing.")
                if (loading) Text("Reading embedded preview…")
                status?.let { Text(it, modifier = Modifier.testTag("regular-dng-preview-status")) }
                result?.let { preview ->
                    Text("Embedded JPEG · ${preview.width} × ${preview.height} px")
                    Image(preview.bitmap.asImageBitmap(), contentDescription = "Embedded JPEG pixels",
                        modifier = Modifier.fillMaxWidth().heightIn(max = 275.dp).testTag("regular-dng-preview-result"))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !choosing && !loading, onClick = {
                choosing = true
                try {
                    choose.launch(arrayOf("image/x-adobe-dng", "image/dng", "image/tiff", "application/octet-stream"))
                } catch (_: Exception) {
                    choosing = false
                    status = "Could not open the DNG picker."
                }
            }, modifier = Modifier.testTag("regular-dng-preview-choose")) { Text("Choose DNG…") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } }
    )
}

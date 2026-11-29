package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.greenezone.gzphotoeditor.editor.ProCompoundMaskRaster
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class GroupMaskInspectionFrame(
    val mask: ProGroupMask,
    val view: ProEditableMaskView,
    val size: Pair<Int, Int>,
    val bitmap: Bitmap
)

/** This plane lives on the view's canvas only. An inspector never changes the rendered work. */
@Composable
internal fun rememberProGroupMaskInspection(
    mask: ProGroupMask?, view: ProEditableMaskView, size: Pair<Int, Int>, onUnavailable: () -> Unit
): Bitmap? {
    var frame by remember { mutableStateOf<GroupMaskInspectionFrame?>(null) }
    LaunchedEffect(mask, view, size) {
        if (mask == null || view == ProEditableMaskView.COMPOSITE) {
            frame = null
            return@LaunchedEffect
        }
        var unowned: Bitmap? = null
        try {
            val rendered = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                ProCompoundMaskRaster.groupMaskPreview(mask, size.first, size.second,
                    overlay = view == ProEditableMaskView.OVERLAY) { job.ensureActive() }.also { unowned = it }
            }
            currentCoroutineContext().ensureActive()
            frame = GroupMaskInspectionFrame(mask, view, size, rendered)
            unowned = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            currentCoroutineContext().ensureActive()
            frame = null
            onUnavailable()
        } finally {
            unowned?.recycle()
        }
    }
    return frame?.takeIf { it.mask == mask && it.view == view && it.size == size }?.bitmap
}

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

private class ProCoverageInspectionFrame(val owner: Any, val bitmap: Bitmap)

/** This plane lives on the view's canvas only. An inspector never changes the rendered work. */
@Composable
internal fun rememberProGroupMaskInspection(
    mask: ProGroupMask?, view: ProEditableMaskView, size: Pair<Int, Int>, onUnavailable: () -> Unit
): Bitmap? = rememberProCoverageInspection(
    mask, view, size, ProCompoundMaskRaster::groupMaskPreview, onUnavailable
)

@Composable
internal fun <T : Any> rememberProCoverageInspection(
    target: T?, view: ProEditableMaskView, size: Pair<Int, Int>,
    render: (T, Int, Int, Boolean, () -> Unit) -> Bitmap, onUnavailable: () -> Unit
): Bitmap? {
    val owner = remember(target, view, size) { Any() }
    var frame by remember { mutableStateOf<ProCoverageInspectionFrame?>(null) }
    LaunchedEffect(owner) {
        frame = null
        if (target == null || view == ProEditableMaskView.COMPOSITE) return@LaunchedEffect
        var unowned: Bitmap? = null
        try {
            val rendered = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                render(target, size.first, size.second, view == ProEditableMaskView.OVERLAY) {
                    job.ensureActive()
                }.also { unowned = it }
            }
            currentCoroutineContext().ensureActive()
            frame = ProCoverageInspectionFrame(owner, rendered)
            unowned = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            currentCoroutineContext().ensureActive()
            frame = null
            onUnavailable()
        } catch (_: IllegalArgumentException) {
            currentCoroutineContext().ensureActive()
            onUnavailable()
        } finally {
            unowned?.recycle()
        }
    }
    return frame?.takeIf { it.owner === owner }?.bitmap
}

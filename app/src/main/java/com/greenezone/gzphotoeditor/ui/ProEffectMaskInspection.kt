package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProPaintedMaskRaster
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The stamp identifies the ordinary composited pixels beneath an effect-mask overlay. */
internal data class ProEffectMaskCompositeStamp(
    val workId: Long, val revision: Long, val sourceRevision: Long, val size: Pair<Int, Int>
)

private class ProEffectMaskInspectionFrame(val key: Any, val bitmap: Bitmap)

@Composable
internal fun rememberProEffectMaskInspection(
    owner: Any?, layer: ProLayer?, effect: ProEffectInstance?, view: ProEditableMaskView,
    stamp: ProEffectMaskCompositeStamp?, onUnavailable: (Any, ProEffectInstance) -> Unit
): Bitmap? {
    val key = remember(owner, layer, effect, view, stamp) { Any() }
    var frame by remember { mutableStateOf<ProEffectMaskInspectionFrame?>(null) }
    LaunchedEffect(key) {
        frame = null
        if (owner == null || layer == null || effect?.paintedMask == null || stamp == null ||
            view == ProEditableMaskView.COMPOSITE) return@LaunchedEffect
        var unowned: Bitmap? = null
        try {
            val rendered = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                ProPaintedMaskRaster.effectInspection(layer, effect, stamp.size.first, stamp.size.second,
                    overlay = view == ProEditableMaskView.OVERLAY) { job.ensureActive() }.also { unowned = it }
            }
            currentCoroutineContext().ensureActive()
            frame = ProEffectMaskInspectionFrame(key, rendered)
            unowned = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            currentCoroutineContext().ensureActive()
            onUnavailable(owner, effect)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            onUnavailable(owner, effect)
        } finally {
            unowned?.recycle()
        }
    }
    return frame?.takeIf { it.key === key }?.bitmap
}

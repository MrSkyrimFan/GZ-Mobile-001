package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.greenezone.gzphotoeditor.editor.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ProLocalToneBrush(
    val kind: ProLocalToneKind = ProLocalToneKind.DODGE,
    val radius: Float = .07f,
    val strength: Int = 50
)

internal class ProLocalToneWorkflow {
    class Binding(
        val layerId: String, val placementId: String, val workId: Long, val sourceRevision: Long,
        val source: ProMaskSourceRef
    ) {
        fun matches(layer: ProLayer?, workId: Long, sourceRevision: Long): Boolean =
            layer != null && layer.layerId == layerId && layer.nativePlacementId == placementId && layer.sourceSize == source.size &&
                this.workId == workId && this.sourceRevision == sourceRevision && ProLocalToneRecord.supports(layer) &&
                layer.boundPhotoSource()?.let { it == source } != false
    }

    class Draft(val owner: ProLayerEditOwner, val layer: ProLayer, val selectedId: String?)
    private data class Stroke(
        val owner: ProLayerEditOwner, val binding: Binding, val brush: ProLocalToneBrush,
        val width: Int, val height: Int, val points: List<ProMaskPoint>
    )

    var opening by mutableStateOf<ProLayerEditOwner?>(null)
        private set
    var binding by mutableStateOf<Binding?>(null)
        private set
    var draft by mutableStateOf<Draft?>(null)
        private set
    private var stroke by mutableStateOf<Stroke?>(null)
    private var applying by mutableStateOf<Draft?>(null)
    private var job: Job? = null

    var brush by mutableStateOf(ProLocalToneBrush())
        private set
    var selectedId by mutableStateOf<String?>(null)
        private set
    var after by mutableStateOf(true)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    val isOpen get() = opening != null || binding != null
    val drawing get() = stroke != null
    val working get() = applying != null

    fun close() {
        job?.cancel()
        job = null
        opening = null
        binding = null
        drawingOff()
        draft = null
        applying = null
        selectedId = null
        after = true
        message = null
    }

    fun open(
        context: Context, scope: CoroutineScope, owner: ProLayerEditOwner, sourceRevision: Long,
        owns: (ProLayerEditOwner) -> Boolean
    ) {
        if (isOpen || !ProLocalToneRecord.supports(owner.layer)) return
        opening = owner
        if (!owns(owner)) {
            opening = null
            return
        }
        job = scope.launch {
            try {
                val checked = verify(context, owner.layer, owner.layer.boundPhotoSource())
                if (opening === owner && owns(owner)) {
                    binding = Binding(requireNotNull(owner.layer.layerId), requireNotNull(owner.layer.nativePlacementId),
                        owner.workId, sourceRevision, checked)
                    if (brush.kind.usesNativeGrid && !ProLocalToneRecord.supportsNativeGrid(checked.size)) {
                        brush = brush.copy(kind = ProLocalToneKind.DODGE)
                    }
                    opening = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (opening === owner) message = "Could not verify the original photo."
            }
        }
    }

    fun expire(layer: ProLayer?, workId: Long, sourceRevision: Long, owns: (ProLayerEditOwner) -> Boolean) {
        if (opening?.let { !owns(it) } == true || binding?.matches(layer, workId, sourceRevision) == false) close()
        else if (draft?.let { !owns(it.owner) } == true) draft?.let(::cancelDraft)
    }

    fun begin(
        owner: ProLayerEditOwner, point: BrushPoint, width: Int, height: Int, sourceRevision: Long,
        owns: (ProLayerEditOwner) -> Boolean
    ): Boolean {
        val frame = binding?.takeIf { it.matches(owner.layer, owner.workId, sourceRevision) } ?: return false
        if (draft != null || stroke != null || working || !owns(owner) ||
            brush.kind.usesNativeGrid && !ProLocalToneRecord.supportsNativeGrid(frame.source.size)) return false
        if (owner.layer.localTone?.strokes.orEmpty().size == ProLocalToneRecord.MAX_STROKES) {
            message = "This photo has reached its stroke limit. Remove a stroke to add another."
            return false
        }
        val hit = ProMath.canvasToImageNormalized(owner.layer, width, height, point) ?: return false
        message = null
        stroke = Stroke(owner, frame, brush, width, height, listOf(ProMaskPoint(hit.x, hit.y)))
        return true
    }

    fun extend(point: BrushPoint, owns: (ProLayerEditOwner) -> Boolean) {
        val current = stroke ?: return
        if (!owns(current.owner) || current.binding !== binding) {
            drawingOff()
            return
        }
        val hit = ProMath.canvasToImageNormalized(current.owner.layer, current.width, current.height, point)
        if (hit == null) {
            drawingOff()
            message = "Keep the stroke inside the photo."
            return
        }
        val sample = ProMaskPoint(hit.x, hit.y)
        if (sample == current.points.last()) return
        if (current.points.size == ProLocalToneRecord.MAX_STROKE_POINTS) {
            drawingOff()
            message = "Use a shorter stroke."
            return
        }
        stroke = current.copy(points = current.points + sample)
    }

    fun drawingOff() {
        stroke = null
    }

    fun finish(cancel: Boolean, owns: (ProLayerEditOwner) -> Boolean) {
        val current = stroke ?: return
        drawingOff()
        if (cancel || !owns(current.owner) || binding !== current.binding) return
        val settings = current.brush
        val painted = ProLocalToneStroke(UUID.randomUUID().toString(), settings.kind, settings.strength,
            ProMaskStroke(current.points, settings.radius, 255, hardness = .75f))
        stage(current.owner, current.binding, current.owner.layer.localTone?.strokes.orEmpty() + painted, painted.id)
    }

    fun configure(frame: Binding?, value: ProLocalToneBrush) {
        if (frame != null && frame === binding && draft == null && !drawing && !working &&
            (!value.kind.usesNativeGrid || ProLocalToneRecord.supportsNativeGrid(frame.source.size))) brush = value
    }

    fun select(owner: ProLayerEditOwner, id: String, sourceRevision: Long, owns: (ProLayerEditOwner) -> Boolean) {
        if (draft != null || working || drawing || !owns(owner) ||
            binding?.matches(owner.layer, owner.workId, sourceRevision) != true) return
        if (owner.layer.localTone?.strokes?.any { it.id == id } == true) selectedId = id
    }

    fun revise(
        owner: ProLayerEditOwner, id: String, strength: Int?, sourceRevision: Long,
        owns: (ProLayerEditOwner) -> Boolean
    ) {
        val frame = binding?.takeIf { it.matches(owner.layer, owner.workId, sourceRevision) } ?: return
        if (selectedId != id || draft != null && draft?.selectedId != id || working || drawing || !owns(owner) ||
            strength != null && strength !in 1..100) return
        val strokes = draft?.layer?.localTone?.strokes ?: owner.layer.localTone?.strokes.orEmpty()
        if (strokes.none { it.id == id }) return
        val next = strokes.mapNotNull { stroke ->
            if (stroke.id != id) stroke else strength?.let { stroke.copy(strength = it) }
        }
        stage(owner, frame, next, id.takeIf { strength != null })
    }

    private fun stage(
        owner: ProLayerEditOwner, frame: Binding, recipe: List<ProLocalToneStroke>, selected: String?
    ) {
        val localPoints = recipe.sumOf { it.cover.points.size }
        val otherPoints = ProLocalToneRecord.pointCount(owner.document) - (owner.layer.localTone?.pointCount ?: 0)
        if (localPoints > ProLocalToneRecord.MAX_POINTS) {
            message = "This photo has reached its Dodge & burn point limit (${ProLocalToneRecord.MAX_POINTS}). " +
                "Remove a stroke from this photo to add another."
            return
        }
        if (otherPoints + localPoints > ProLocalToneRecord.MAX_DOCUMENT_POINTS) {
            message = "This project has reached its Dodge & burn point limit (${ProLocalToneRecord.MAX_DOCUMENT_POINTS}). " +
                "Remove a stroke from a photo in this project to add another."
            return
        }
        val next = recipe.takeIf { it.isNotEmpty() }?.let {
            ProLocalToneRecord(frame.layerId, frame.placementId, frame.source, it)
        }
        draft = if (next == owner.layer.localTone) null else Draft(owner, owner.layer.copy(localTone = next), selected)
        after = true
        message = null
    }

    fun compare(presented: Draft, after: Boolean) {
        if (draft === presented && !working) this.after = after
    }

    fun cancelDraft(presented: Draft) {
        if (draft !== presented) return
        if (working) {
            job?.cancel()
            applying = null
        }
        draft = null
        after = true
        message = null
    }

    fun apply(
        context: Context, scope: CoroutineScope, presented: Draft, owns: (ProLayerEditOwner) -> Boolean,
        commit: (Draft) -> Boolean, accepted: () -> Unit
    ) {
        val frame = binding ?: return
        if (draft !== presented || !after || !owns(presented.owner) || working) return
        applying = presented
        job = scope.launch {
            try {
                verify(context, presented.owner.layer, frame.source)
                if (binding === frame && applying === presented && draft === presented && owns(presented.owner)) {
                    if (commit(presented)) {
                        selectedId = presented.selectedId
                        draft = null
                        after = true
                        message = null
                        accepted()
                    } else message = "Review the updated tonal preview before applying."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (applying === presented && owns(presented.owner)) {
                    message = "Could not verify the original photo. The tonal draft is still open."
                }
            } finally {
                if (applying === presented) applying = null
            }
        }
    }

    private suspend fun verify(context: Context, layer: ProLayer, expected: ProMaskSourceRef?) =
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            val opened = ProMaskSource.open(context, Uri.parse(layer.uri), 1, 1, expected) { job.ensureActive() }
            try {
                require(opened.source.size == layer.sourceSize)
                opened.source
            } finally {
                opened.bitmap.recycle()
            }
        }
}

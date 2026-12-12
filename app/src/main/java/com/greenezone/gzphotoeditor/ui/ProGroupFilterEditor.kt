package com.greenezone.gzphotoeditor.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.greenezone.gzphotoeditor.editor.*

/** One selected Group effect; the composition mask is never read as an editing target. */
internal class ProGroupFilterEditor(
    val groupId: String, val effectId: String, val maskId: String,
    val workId: Long, val sourceRevision: Long
) {
    var brush by mutableStateOf(ProEditableMaskBrush())
    var view by mutableStateOf(ProEditableMaskView.COMPOSITE)
    private var stroke by mutableStateOf<GroupFilterStroke?>(null)
    val drawing: Boolean get() = stroke != null

    fun mask(document: ProDocument): ProGroupMask? {
        val tree = document.layerTree ?: return null
        val group = tree.node(groupId) as? ProLayerNode.Group ?: return null
        if (!tree.canEdit(groupId) || group.compositing != ProGroupCompositing.ISOLATED) return null
        val effect = group.effectStack?.effects?.singleOrNull { it.id == effectId } ?: return null
        return effect.groupMask?.takeIf {
            it.id == maskId && effect.maskId == it.id && it.groupId == groupId &&
                (it.effectId == null || it.effectId == effectId) && it.isEditableEffectMask()
        }
    }

    fun begin(document: ProDocument, point: BrushPoint, input: ProBrushInput): Boolean {
        if (stroke != null) return false
        val mask = mask(document)?.takeIf { it.enabled && it.density > 0 } ?: return false
        val group = document.layerTree?.node(groupId) as? ProLayerNode.Group ?: return false
        if (!group.visible || group.opacity <= 0f ||
            mask.coverage.strokes.size >= ProMaskCoverage.MAX_STROKES) return false
        val sample = mask.pointAt(point.x.toDouble(), point.y.toDouble()) ?: return false
        val pressure = input.maskPenPressure?.takeIf { brush.penPressure }?.let(::listOf)
        return publish(GroupFilterStroke(document, mask, brush,
            listOf(sample), pressure))
    }

    fun extend(document: ProDocument, point: BrushPoint, input: ProBrushInput): Boolean {
        val before = stroke ?: return true
        if (before.original !== document || mask(document) !== before.mask) {
            cancelStroke()
            return false
        }
        val sample = before.mask.pointAt(point.x.toDouble(), point.y.toDouble()) ?: return true
        val pressure = before.pressures?.let { input.maskPenPressure ?: it.last() }
        if (sample == before.points.last() && pressure == before.pressures?.last()) return true
        return publish(before.copy(points = before.points + sample,
            pressures = before.pressures?.let { it + requireNotNull(pressure) }, preview = null))
    }

    private fun publish(next: GroupFilterStroke): Boolean {
        val points = next.points
        if (points.size > ProMaskCoverage.MAX_POINTS_PER_STROKE ||
            next.mask.coverage.strokes.sumOf { it.points.size } + points.size > ProMaskCoverage.MAX_POINTS ||
            ProMath.paintedPointCount(next.original) + points.size > ProMath.MAX_PAINTED_POINTS) {
            cancelStroke()
            return false
        }
        val pressure = next.pressures?.takeUnless { it.all { value -> value == 255 } }
        if (pressure?.all { it == 0 } == true) {
            stroke = next
            return true
        }
        val brush = next.brush
        if (pressure != null || brush.flowPercent != null) {
            val reserve = ProMaskPressureReplay.reserve(points, brush.radius, next.mask.artboard)
            if (reserve > ProMaskPressureReplay.MAX_DABS ||
                ProMath.maskDabCount(next.original) + reserve > ProMaskPressureReplay.MAX_DOCUMENT_DABS) {
                cancelStroke()
                return false
            }
        }
        val authored = if (brush.opacityPercent < 100) next.mask.copy(effectId = effectId) else next.mask
        val mask = authored.append(ProMaskStroke(points, brush.radius, brush.coverage, brush.hardness,
            opacityPercent = brush.opacityPercent, pressureSamples = pressure, flowPercent = brush.flowPercent)) ?: run {
            cancelStroke()
            return false
        }
        val preview = next.original.withGroupEffectMask(groupId, effectId, next.mask, mask) ?: run {
            cancelStroke()
            return false
        }
        stroke = next.copy(preview = preview)
        return true
    }

    fun preview(document: ProDocument): ProDocument? =
        stroke?.takeIf { it.original === document && mask(document) === it.mask }?.preview

    fun finish(document: ProDocument, cancel: Boolean): ProDocument? {
        val before = stroke
        stroke = null
        return before?.takeIf { !cancel && it.original === document && mask(document) === it.mask }?.preview
    }

    fun cancelStroke() { stroke = null }
}

private data class GroupFilterStroke(
    val original: ProDocument,
    val mask: ProGroupMask,
    val brush: ProEditableMaskBrush,
    val points: List<ProMaskPoint>,
    val pressures: List<Int>?,
    val preview: ProDocument? = null
)

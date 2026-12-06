package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class ProArrangementAction(val label: String, val horizontal: Boolean, val distributes: Boolean = false) {
    LEFT("Align left", true),
    HORIZONTAL_CENTER("Align horizontal center", true),
    RIGHT("Align right", true),
    TOP("Align top", false),
    VERTICAL_CENTER("Align vertical center", false),
    BOTTOM("Align bottom", false),
    HORIZONTAL_GAPS("Distribute horizontal gaps", true, true),
    VERTICAL_GAPS("Distribute vertical gaps", false, true)
}

internal sealed interface ProArrangementResult {
    data class Applied(val document: ProDocument) : ProArrangementResult
    data class Declined(val message: String) : ProArrangementResult
    data object Unchanged : ProArrangementResult
}

/** Arranges authored positions using the same isolated alpha silhouettes as the product compositor. */
internal object ProLayerArrangement {
    const val MAX_ARTBOARD_PIXELS = 2_500_000L
    private const val ROW_BUFFER_PIXELS = 16_384
    private const val PIXEL_TOLERANCE = 1.0

    private data class Target(val node: ProLayerNode, val indices: List<Int>)
    private data class Offset(val target: Target, val x: Double, val y: Double)

    private fun groupTarget(document: ProDocument, id: String): Target? {
        val group = document.layerTree?.roots?.firstOrNull { it.id == id } as? ProLayerNode.Group ?: return null
        if (!group.visible) return null
        return targets(document, setOf(id))?.singleOrNull()
    }

    fun canOffsetGroup(document: ProDocument, id: String): Boolean = groupTarget(document, id) != null

    fun offsetGroup(document: ProDocument, id: String, x: Int, y: Int): ProArrangementResult {
        val target = groupTarget(document, id)
            ?: return ProArrangementResult.Declined("Choose a visible unlocked isolated group with movable layers.")
        if (x == 0 && y == 0) return ProArrangementResult.Unchanged
        val size = ProMath.intendedCanvasSize(document)
        val moved = translate(document, listOf(Offset(target, x.toDouble() / size.width, y.toDouble() / size.height)))
        if (moved is ProArrangementResult.Applied && !ProMath.valid(moved.document)) return cannotPlace()
        return moved
    }
    private data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun first(action: ProArrangementAction): Int = if (action.horizontal) left else top
        fun last(action: ProArrangementAction): Int = if (action.horizontal) right else bottom
        fun length(action: ProArrangementAction): Int = last(action) - first(action)
        fun anchor(action: ProArrangementAction): Double = when (action) {
            ProArrangementAction.LEFT, ProArrangementAction.TOP -> first(action).toDouble()
            ProArrangementAction.RIGHT, ProArrangementAction.BOTTOM -> last(action).toDouble()
            else -> (first(action) + last(action)) / 2.0
        }

        fun moved(action: ProArrangementAction, delta: Int): Bounds =
            if (action.horizontal) copy(left = left + delta, right = right + delta)
            else copy(top = top + delta, bottom = bottom + delta)

        fun matches(expected: Bounds): Boolean = abs(left - expected.left) <= PIXEL_TOLERANCE &&
            abs(top - expected.top) <= PIXEL_TOLERANCE && abs(right - expected.right) <= PIXEL_TOLERANCE &&
            abs(bottom - expected.bottom) <= PIXEL_TOLERANCE
    }

    fun unavailable(document: ProDocument, selected: Set<String>): String? {
        if (selected.size < 2) return "Select at least two items on the same level."
        val size = ProMath.intendedCanvasSize(document)
        if (size.pixelCount > MAX_ARTBOARD_PIXELS || size.edge > ProMath.MAX_EXPORT_EDGE) {
            return "Align and distribute currently support artboards up to 2.5 megapixels."
        }
        val tree = document.layerTree
        val siblings = tree?.owningSiblings(selected)
        if (siblings != null && siblings !== tree?.roots &&
            siblings.any { it.id in selected && groupMasks(it).isNotEmpty() }) {
            return "Arrange masked groups at the top level. Select their children to move them independently."
        }
        if (targets(document, selected) == null) {
            return "Choose visible, unlocked photos, shapes, text or isolated groups that can move together. Release outside clipping first."
        }
        return null
    }

    private fun targets(document: ProDocument, selected: Set<String>): List<Target>? {
        val tree = document.layerTree ?: return null
        val siblings = tree.owningSiblings(selected) ?: return null
        val topLevel = siblings === tree.roots
        val result = mutableListOf<Target>()

        fun getLeaves(node: ProLayerNode, leaves: MutableList<Int>): Boolean {
            if (!tree.canEdit(node.id)) return false
            return when (node) {
                is ProLayerNode.Layer -> {
                    val index = document.indexOfLayerId(node.id)
                    val layer = document.layers.getOrNull(index) ?: return false
                    if (layer.kind == ProLayerKind.DRAWING || layer.kind == ProLayerKind.ADJUSTMENT ||
                        (layer.mask != null && layer.mask.anchor == null)) return false
                    leaves += index
                    true
                }
                is ProLayerNode.Group -> {
                    node.compositing == ProGroupCompositing.ISOLATED && (node.mask == null || topLevel) &&
                        node.opacity > 0f && node.children.isNotEmpty() && node.children.all { getLeaves(it, leaves) }
                }
            }
        }

        for ((index, node) in siblings.withIndex()) {
            if (node.id !in selected) continue
            val clip = siblings.getOrNull(index + 1) as? ProLayerNode.Layer
            if ((node as? ProLayerNode.Layer)?.clippingBase != null || clip?.clippingBase == node.id) return null
            val leaves = mutableListOf<Int>()
            if (!getLeaves(node, leaves)) return null
            if (leaves.none { i -> document.layers[i].let { it.visible && it.opacity > 0f } }) return null
            result += Target(node, leaves)
        }
        return result
    }

    fun arrange(
        document: ProDocument, selected: Set<String>, action: ProArrangementAction, checkActive: () -> Unit,
        render: (ProDocument, ProPixelSize, () -> Unit) -> Bitmap
    ): ProArrangementResult {
        unavailable(document, selected)?.let { return ProArrangementResult.Declined(it) }
        if (action.distributes && selected.size < 3) {
            return ProArrangementResult.Declined("Select at least three items to distribute gaps.")
        }
        val size = ProMath.intendedCanvasSize(document)
        val targets = requireNotNull(targets(document, selected))
        val measured = targets.map { target ->
            visibleBounds(document, target, size, checkActive, render)
                ?: return ProArrangementResult.Declined("Every selected item must have visible pixels on the artboard.")
        }
        val shifts = shifts(measured, action)
            ?: return ProArrangementResult.Declined("There is not enough room between the end items to distribute equal gaps.")
        if (shifts.all { it == 0 }) return ProArrangementResult.Unchanged

        val offsets = targets.mapIndexedNotNull { position, target ->
            val delta = shifts[position]
            if (delta == 0) return@mapIndexedNotNull null
            val expected = measured[position].moved(action, delta)
            if (expected.left < 0 || expected.top < 0 || expected.right > size.width || expected.bottom > size.height) {
                return cannotPlace()
            }
            val distance = delta.toDouble() / if (action.horizontal) size.width else size.height
            if (action.horizontal) Offset(target, distance, 0.0) else Offset(target, 0.0, distance)
        }
        val translated = translate(document, offsets)
        if (translated !is ProArrangementResult.Applied) return translated
        val moved = translated.document
        val confirmed = targets.mapIndexed { position, target ->
            if (shifts[position] == 0) measured[position]
            else {
                val expected = measured[position].moved(action, shifts[position])
                // Check the actual moved contribution, including linked and fixed group masks.
                val found = visibleBounds(moved, target, size, checkActive, render)
                if (found == null || !found.matches(expected)) return cannotPlace()
                found
            }
        }
        if (!matchesAction(confirmed, action)) return cannotPlace()
        checkActive()
        return ProArrangementResult.Applied(moved)
    }

    private fun translate(document: ProDocument, offsets: List<Offset>): ProArrangementResult {
        val nextLayers = document.layers.toMutableList()
        var nextTree = requireNotNull(document.layerTree)
        for ((target, dx, dy) in offsets) {
            for (index in target.indices) {
                val layer = document.layers[index]
                val x = layer.x + dx
                val y = layer.y + dy
                if (x !in 0.0..1.0 || y !in 0.0..1.0) return cannotPlace()
                nextLayers[index] = layer.copy(x = x.toFloat(), y = y.toFloat())
            }
            for (mask in groupMasks(target.node)) {
                if (!mask.placement.linked) continue
                val placement = mask.placement.translated(dx, dy)
                    ?: return ProArrangementResult.Declined("A linked group mask would exceed its position limits.")
                nextTree = nextTree.groupMask(mask.groupId, mask.copy(placement = placement))
                    ?: return ProArrangementResult.Declined("Unlock the linked group mask before moving this group.")
            }
        }
        return ProArrangementResult.Applied(document.copy(layers = nextLayers, layerTree = nextTree))
    }

    private fun groupMasks(node: ProLayerNode): List<ProGroupMask> = when (node) {
        is ProLayerNode.Layer -> emptyList()
        is ProLayerNode.Group -> listOfNotNull(node.mask) + node.children.flatMap(::groupMasks)
    }

    private fun cannotPlace() =
        ProArrangementResult.Declined("The selected items cannot reach that arrangement inside the artboard.")

    private fun shifts(boxes: List<Bounds>, action: ProArrangementAction): List<Int>? {
        if (!action.distributes) {
            val anchors = boxes.map { it.anchor(action) }
            val target = when (action) {
                ProArrangementAction.LEFT, ProArrangementAction.TOP -> anchors.min()
                ProArrangementAction.RIGHT, ProArrangementAction.BOTTOM -> anchors.max()
                else -> (boxes.minOf { it.first(action) } + boxes.maxOf { it.last(action) }) / 2.0
            }
            return anchors.map { (target - it).roundToInt() }
        }
        val ordered = ordered(boxes, action)
        val start = boxes[ordered.first()].first(action)
        val end = boxes[ordered.last()].last(action)
        val available = end - start - boxes.sumOf { it.length(action) }
        if (available < 0) return null
        val spacing = available.toDouble() / (boxes.size - 1)
        val delta = IntArray(boxes.size)
        var cursor = start.toDouble()
        for (position in ordered) {
            delta[position] = (cursor - boxes[position].first(action)).roundToInt()
            cursor += boxes[position].length(action) + spacing
        }
        delta[ordered.first()] = 0
        delta[ordered.last()] = 0
        return delta.toList()
    }

    private fun matchesAction(boxes: List<Bounds>, action: ProArrangementAction): Boolean {
        val values = if (!action.distributes) boxes.map { it.anchor(action) }
        else ordered(boxes, action).zipWithNext().map { (lower, upper) ->
            (boxes[upper].first(action) - boxes[lower].last(action)).toDouble()
        }
        return values.max() - values.min() <= PIXEL_TOLERANCE
    }

    private fun ordered(boxes: List<Bounds>, action: ProArrangementAction): List<Int> =
        boxes.indices.sortedWith(compareBy<Int> { boxes[it].first(action) }.thenBy { boxes[it].last(action) }.thenBy { it })

    private fun visibleBounds(
        document: ProDocument, target: Target, size: ProPixelSize, checkActive: () -> Unit,
        render: (ProDocument, ProPixelSize, () -> Unit) -> Bitmap
    ): Bounds? {
        checkActive()
        val subtree = (document.layerTree?.node(target.node.id) as? ProLayerNode.Group)?.let {
            ProLayerTree(listOf(it))
        }
        val probe = ProDocument(target.indices.map(document.layers::get), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = subtree)
        val bitmap = render(probe, size, checkActive)
        try {
            require(bitmap.width == size.width && bitmap.height == size.height)
            val rows = minOf(size.height, maxOf(1, ROW_BUFFER_PIXELS / size.width))
            val pixels = IntArray(rows * size.width)
            var left = size.width
            var top = size.height
            var right = 0
            var bottom = 0
            for (row in 0 until size.height step rows) {
                checkActive()
                val count = minOf(rows, size.height - row)
                bitmap.getPixels(pixels, 0, size.width, 0, row, size.width, count)
                for (i in 0 until count) for (column in 0 until size.width) {
                    if (pixels[i * size.width + column] ushr 24 != 0) {
                        left = minOf(left, column)
                        top = minOf(top, row + i)
                        right = maxOf(right, column + 1)
                        bottom = maxOf(bottom, row + i + 1)
                    }
                }
            }
            return if (right > left && bottom > top) Bounds(left, top, right, bottom) else null
        } finally { bitmap.recycle() }
    }
}

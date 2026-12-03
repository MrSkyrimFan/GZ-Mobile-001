package com.greenezone.gzphotoeditor.editor

import kotlin.math.roundToInt

/** Downsample the whole editable photo composition on its existing normalized poses. */
internal object ProImageSize {
    fun canDownsample(document: ProDocument, exportPixelBudget: Long): Boolean {
        val size = document.canvasSize ?: return false
        var divisor = size.width
        var remainder = size.height
        while (remainder != 0) {
            val nextRemainder = divisor % remainder
            divisor = remainder
            remainder = nextRemainder
        }

        // The reduced ratio gives the smallest exact pixel dimensions.
        val minimum = ProPixelSize(size.width / divisor, size.height / divisor)
        return downsample(document, minimum, exportPixelBudget) is ProCanvasExtentChange.Changed
    }

    private fun supportsNativePhotos(document: ProDocument): Boolean {
        val neutral = EditDocument()
        return ProCanvasExtent.supportsPhotos(document) &&
            document.layerTree?.roots?.let(::supportsSamplingGroups) != false &&
            document.savedColorRanges.ranges.isEmpty() &&
            document.layers.all { layer ->
                layer.sourceSize?.aspect == layer.aspect && layer.edits == neutral &&
                    layer.paintedMask == null && layer.effectStack == null && layer.retouches.isEmpty() &&
                    layer.authoredClone == null && layer.authoredHeal == null &&
                    layer.liquify == null && layer.localTone == null
            }
    }

    private fun supportsSamplingGroups(nodes: List<ProLayerNode>): Boolean = nodes.all { node ->
        when (node) {
            is ProLayerNode.Layer -> node.clippingBase == null
            is ProLayerNode.Group -> node.visible &&
                (node.opacity == 1f ||
                    node.compositing == ProGroupCompositing.ISOLATED && opacityByte(node.opacity) > 0) &&
                supportsSamplingGroups(node.children)
        }
    }

    fun downsample(
        document: ProDocument, next: ProPixelSize, exportPixelBudget: Long
    ): ProCanvasExtentChange {
        val before = document.canvasSize
        if (before == null || !supportsNativePhotos(document) || !ProMath.valid(document)) {
            return ProCanvasExtentChange.Declined(
                "Image size needs unmasked native photos and visible groups with nonzero opacity and no clipping. " +
                    "Pass-through groups need full opacity."
            )
        }
        if (before == next) return ProCanvasExtentChange.Unchanged
        if (next.width.toLong() * before.height != before.width.toLong() * next.height) {
            return ProCanvasExtentChange.Declined("Keep the current width-to-height ratio.")
        }
        val maxEdge = ProMath.MAX_EXPORT_EDGE
        if (exportPixelBudget <= 0 || next.within(maxEdge, exportPixelBudget) != next) {
            return ProCanvasExtentChange.Declined("These dimensions exceed the full-size export limit on this device.")
        }
        val previousOutput = before.within(maxEdge, exportPixelBudget)
        if (next.width >= previousOutput.width || next.height >= previousOutput.height) {
            return ProCanvasExtentChange.Declined("Enter dimensions smaller than the current full-image export.")
        }
        if (!reducesVisiblePhoto(document, next, previousOutput)) {
            return ProCanvasExtentChange.Declined("Choose a size that reduces sampling of at least one visible photo.")
        }
        val resized = document.copy(canvasSize = next)
        if (!ProRaster.supportsGroupComposition(resized, next)) {
            return ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget.")
        }
        return ProCanvasExtentChange.Changed(resized)
    }

    private fun opacityByte(opacity: Float): Int = (opacity * 255).roundToInt()

    private fun reducesVisiblePhoto(document: ProDocument, next: ProPixelSize, previous: ProPixelSize): Boolean {
        fun reducedAlpha(layer: ProLayer): Int {
            val alpha = opacityByte(layer.opacity)
            if (!layer.visible || alpha == 0) return 0
            return if (exportSamplePixels(layer, next) < exportSamplePixels(layer, previous)) alpha else 0
        }
        val tree = document.layerTree ?: return document.layers.any { reducedAlpha(it) > 0 }
        val layers = document.layers.associateBy { it.layerId }
        // A reducing photo must retain at least one alpha level through each isolated ancestor.
        fun contribution(node: ProLayerNode): Int = when (node) {
            is ProLayerNode.Layer -> reducedAlpha(layers.getValue(node.id))
            is ProLayerNode.Group -> {
                val child = node.children.maxOfOrNull { contribution(it) } ?: 0
                (child * opacityByte(node.opacity) + 127) / 255
            }
        }
        return tree.roots.any { contribution(it) > 0 }
    }

    private fun exportSamplePixels(layer: ProLayer, canvas: ProPixelSize): Long {
        val source = requireNotNull(layer.sourceSize)
        val (edge, pixels) = ProRaster.imageDecodeBudget(layer, canvas.width, canvas.height, preview = false)
        val (width, height) = ImagePipeline.decodeSize(source.width, source.height, edge, pixels)
        return width.toLong() * height
    }
}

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

    private fun supportsComposition(document: ProDocument): Boolean {
        val neutral = EditDocument()
        return ProCanvasExtent.supportsLayers(document) && document.layers.any { it.kind == ProLayerKind.IMAGE } &&
            document.layerTree?.groupMasks.isNullOrEmpty() &&
            document.layerTree?.roots?.let(::supportsSamplingGroups) != false &&
            document.savedColorRanges.ranges.isEmpty() &&
            document.layers.all { layer ->
                layer.cubicPath != null || (
                    layer.sourceSize?.aspect == layer.aspect && layer.edits == neutral &&
                    layer.mask == null && layer.compoundMask == null &&
                    (layer.paintedMask == null || ProLayerPrecision.supportsPerspectivePaintedMask(document, layer)) &&
                    layer.effectStack == null && layer.retouches.isEmpty() &&
                    layer.authoredClone == null && layer.authoredHeal == null &&
                    layer.liquify == null && layer.localTone == null
                )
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
        if (before == null || !supportsComposition(document) || !ProMath.valid(document)) {
            return ProCanvasExtentChange.Declined(
                "Image size needs an eligible native photo composition. Source-following paint and editable vectors " +
                    "can stay editable. Pass-through groups need full opacity."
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
            if (layer.kind != ProLayerKind.IMAGE || !layer.visible || alpha == 0) return 0
            val previousSample = exportSampleSize(layer, previous)
            if (exportSampleSize(layer, next).pixelCount >= previousSample.pixelCount) return 0
            val mask = layer.paintedMask ?: return alpha
            return if (hasVisiblePaintedSample(layer, mask, alpha, previous, previousSample)) alpha else 0
        }
        val tree = document.layerTree ?: return document.layers.any { reducedAlpha(it) > 0 }
        val layerIndex = tree.paintOrder.withIndex().associate { (index, id) -> id to index }
        val alphas = document.layers.map(::reducedAlpha)
        fun individual(node: ProLayerNode): Int = when (node) {
            is ProLayerNode.Layer -> alphas[layerIndex.getValue(node.id)]
            is ProLayerNode.Group -> {
                val child = node.children.maxOfOrNull { individual(it) } ?: 0
                scaleAlpha(child, opacityByte(node.opacity))
            }
        }
        if (tree.roots.any { individual(it) > 0 }) return true

        val reducing = alphas.indices.filter { alphas[it] > 0 }
        if (reducing.size < 2) return false
        fun composite(nodes: List<ProLayerNode>, covered: Int, backdrop: Int = 0): Int {
            var alpha = backdrop
            for (node in nodes) {
                when (node) {
                    is ProLayerNode.Layer -> {
                        val index = layerIndex.getValue(node.id)
                        if ((covered and (1 shl index)) != 0) alpha = over(alphas[index], alpha)
                    }
                    is ProLayerNode.Group -> {
                        alpha = if (node.compositing == ProGroupCompositing.PASS_THROUGH) {
                            composite(node.children, covered, alpha)
                        } else {
                            val output = scaleAlpha(composite(node.children, covered), opacityByte(node.opacity))
                            over(output, alpha)
                        }
                    }
                }
            }
            return alpha
        }
        val all = reducing.fold(0) { bits, index -> bits or (1 shl index) }
        if (composite(tree.roots, all) == 0) return false
        val checked = mutableSetOf<Int>()
        return ProImageSizeOverlap.anyRegion(document, reducing) { covered ->
            Integer.bitCount(covered) > 1 && checked.add(covered) && composite(tree.roots, covered) > 0
        }
    }

    private fun scaleAlpha(alpha: Int, opacity: Int): Int = (alpha * opacity + 127) / 255

    private fun over(source: Int, backdrop: Int): Int = source + scaleAlpha(backdrop, 255 - source)

    private fun hasVisiblePaintedSample(
        layer: ProLayer, mask: ProPaintedMask, opacity: Int, output: ProPixelSize, decoded: ProPixelSize
    ): Boolean {
        val content = ProPaintedMaskProjection(layer, output.width, output.height, decoded)
        val bounds = content.canvasBounds()
        if (bounds.isEmpty) return false
        val maskProjection = mask.attachment?.resolve(layer)?.let { pose ->
            ProPaintedMaskProjection(layer, output.width, output.height, decoded, pose)
        } ?: content
        val write = if (mask.enabled && mask.density > 0) {
            ProPaintedMaskRaster.coverageWriter(maskProjection, mask, 1, {}, null)
        } else null
        val coverage = IntArray(1)
        // Test actual pixel centers in the current output's aperture. Keep deck eligibility
        // bounded even for a large artboard or a fully concealed layer.
        val fractions = listOf(.5, .25, .75, .0625, .9375)
        val columns = fractions.map { bounds.left + (bounds.width() * it).toInt() }.distinct()
        val rows = fractions.map { bounds.top + (bounds.height() * it).toInt() }.distinct()
        for (y in rows) for (x in columns) {
            val point = content.pointAt(x + .5f, y + .5f) ?: continue
            if (point.x >= 1f || point.y >= 1f) continue
            if (write == null) return true
            write(maskProjection.region(x, y, 1, 1), coverage)
            if (scaleAlpha(coverage[0], opacity) > 0) return true
        }
        return false
    }

    private fun exportSampleSize(layer: ProLayer, canvas: ProPixelSize): ProPixelSize {
        val source = requireNotNull(layer.sourceSize)
        val (edge, pixels) = ProRaster.imageDecodeBudget(layer, canvas.width, canvas.height, preview = false)
        val (width, height) = ImagePipeline.decodeSize(source.width, source.height, edge, pixels)
        return ProPixelSize(width, height)
    }
}

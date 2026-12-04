package com.greenezone.gzphotoeditor.editor

internal sealed interface ProCanvasExtentChange {
    data object Unchanged : ProCanvasExtentChange
    data class Changed(val document: ProDocument) : ProCanvasExtentChange
    data class Declined(val reason: String) : ProCanvasExtentChange
}

/** Grow or trim the document at its right and bottom edges without moving the photo pixels. */
internal object ProCanvasExtent {
    fun supportsPhotos(document: ProDocument, allowPhotoPerspective: Boolean = false): Boolean =
        document.canvasSize != null && document.sourceCanvasSetup != null && document.layers.isNotEmpty() &&
            document.layerTree?.groupMasks.isNullOrEmpty() && document.layerTree?.groupEffectStacks.isNullOrEmpty() &&
            document.linkedFinishes.isEmpty() && document.savedSelections.channels.isEmpty() &&
            document.layers.all { layer ->
                layer.kind == ProLayerKind.IMAGE && layer.sourceSize != null && layer.sourcePlacement != null &&
                    layer.layerId != null &&
                    layer.mask?.let { it.anchor != null && it.kind != ProSelectionKind.ELLIPSE } != false &&
                    supportsPrecision(layer, allowPhotoPerspective) && layer.paintedMask?.attachment == null && !layer.hasFixedEffectMaskBase
            }

    private fun supportsPrecision(layer: ProLayer, allowPhotoPerspective: Boolean): Boolean {
        val pose = layer.advancedPrecision ?: return true
        return (allowPhotoPerspective || !pose.hasPerspective) && layer.mask == null &&
            layer.compoundMask == null && layer.paintedMask == null
    }

    fun resizePhotos(
        document: ProDocument, next: ProPixelSize, exportPixelBudget: Long
    ): ProCanvasExtentChange {
        val before = document.canvasSize
        if (before == next) return ProCanvasExtentChange.Unchanged
        if (before == null || !supportsPhotos(document) || !ProMath.valid(document)) {
            return ProCanvasExtentChange.Declined("This canvas size control needs native photo layers without canvas-bound masks or group effects.")
        }
        val maxEdge = ProMath.MAX_EXPORT_EDGE
        if (!ProMath.validSourceAspect(next.aspect)) {
            return ProCanvasExtentChange.Declined("Choose dimensions within Pro’s supported canvas proportions.")
        }
        if (exportPixelBudget <= 0 || before.within(maxEdge, exportPixelBudget) != before ||
            next.within(maxEdge, exportPixelBudget) != next) {
            return ProCanvasExtentChange.Declined("These dimensions would change the full-size export on this device.")
        }

        val layers = document.layers.map { layer ->
            val beforeFit = minOf(before.width.toFloat(), before.height * layer.aspect)
            val nextFit = minOf(next.width.toFloat(), next.height * layer.aspect)
            val x = layer.x * before.width / next.width
            val y = layer.y * before.height / next.height
            val scale = layer.scale * beforeFit / nextFit
            if (x !in 0f..1f || y !in 0f..1f || scale !in .1f..2f) {
                return ProCanvasExtentChange.Declined("${layer.name} would exceed the supported photo placement range.")
            }
            val placed = layer.copy(x = x, y = y, scale = scale)
            if (layer.advancedPrecision != null && !keepsPreciseProjection(layer, placed, before, next)) {
                return ProCanvasExtentChange.Declined("${layer.name}'s precise placement would change at these dimensions.")
            }
            if (!keepsMaskProjection(layer, placed, before, next)) {
                return ProCanvasExtentChange.Declined("${layer.name}'s mask would move at these dimensions.")
            }
            if (exportSample(layer, before) != exportSample(placed, next)) {
                return ProCanvasExtentChange.Declined("${layer.name} would be sampled at a different size for export.")
            }
            placed
        }
        val resized = document.copy(layers = layers, canvasSize = next)
        if (!ProMath.valid(resized)) {
            return ProCanvasExtentChange.Declined("This size does not fit the current Pro project.")
        }
        if (!ProRaster.supportsGroupComposition(resized, next)) {
            return ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget.")
        }
        return ProCanvasExtentChange.Changed(resized)
    }

    private fun keepsPreciseProjection(
        layer: ProLayer, placed: ProLayer, before: ProPixelSize, next: ProPixelSize
    ): Boolean {
        val original = ProLayerPrecision.projection(layer, before.width, before.height) ?: return false
        val resized = ProLayerPrecision.projection(placed, next.width, next.height) ?: return false
        return original.localToArtboard.matrixValues().contentEquals(resized.localToArtboard.matrixValues())
    }

    private fun keepsMaskProjection(
        layer: ProLayer, placed: ProLayer, before: ProPixelSize, next: ProPixelSize
    ): Boolean {
        val compound = layer.compoundMask
        if (compound != null) {
            // A subpixel change can change one of the renderer's fixed coverage samples.
            val original = compound.projectionFor(layer, before.width, before.height) ?: return false
            return original == compound.projectionFor(placed, next.width, next.height)
        }
        val mask = layer.mask ?: return true
        // The admitted legacy shapes are straight-sided. Path.approximate retains their vertices.
        val beforePath = ProToolMath.projectedPath(mask, layer, before.width, before.height)
        val nextPath = ProToolMath.projectedPath(mask, placed, next.width, next.height)
        return beforePath.approximate(.01f).contentEquals(nextPath.approximate(.01f)) &&
            ProToolMath.featherRadius(mask, layer, before.width, before.height) ==
            ProToolMath.featherRadius(mask, placed, next.width, next.height)
    }

    private fun exportSample(layer: ProLayer, canvas: ProPixelSize): Pair<Int, Int> {
        val source = requireNotNull(layer.sourceSize)
        val fixed = layer.paintedMask?.takeIf { it.enabled }?.subject
            ?.takeIf { it.defringe != null }?.mask?.sampleSize
        val (edge, pixels) = fixed?.let { it.edge to it.pixelCount }
            ?: ProRaster.imageDecodeBudget(layer, canvas.width, canvas.height, preview = false)
        return ImagePipeline.decodeSize(source.width, source.height, edge, pixels)
    }
}

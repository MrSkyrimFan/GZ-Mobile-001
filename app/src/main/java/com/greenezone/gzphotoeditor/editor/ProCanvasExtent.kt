package com.greenezone.gzphotoeditor.editor

internal sealed interface ProCanvasExtentChange {
    data object Unchanged : ProCanvasExtentChange
    data class Changed(val document: ProDocument) : ProCanvasExtentChange
    data class Declined(val reason: String) : ProCanvasExtentChange
}

/** Grow or trim the document at its right and bottom edges without moving the photo pixels. */
internal object ProCanvasExtent {
    fun supportsPhotos(document: ProDocument): Boolean =
        document.canvasSize != null && document.sourceCanvasSetup != null && document.layers.isNotEmpty() &&
            document.layerTree?.groupMasks.isNullOrEmpty() && document.layerTree?.groupEffectStacks.isNullOrEmpty() &&
            document.linkedFinishes.isEmpty() && document.savedSelections.channels.isEmpty() &&
            document.layers.all { layer ->
                layer.kind == ProLayerKind.IMAGE && layer.sourceSize != null && layer.sourcePlacement != null &&
                    layer.layerId != null && (layer.mask == null || layer.mask.anchor != null) &&
                    layer.advancedPrecision == null && layer.paintedMask?.attachment == null && !layer.hasFixedEffectMaskBase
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
            val mask = placed.compoundMask
            if (mask != null && mask.projectionFor(placed, next.width, next.height) == null) {
                return ProCanvasExtentChange.Declined("${layer.name}'s mask would exceed the supported placement range.")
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

    private fun exportSample(layer: ProLayer, canvas: ProPixelSize): Pair<Int, Int> {
        val source = requireNotNull(layer.sourceSize)
        val fixed = layer.paintedMask?.takeIf { it.enabled }?.subject
            ?.takeIf { it.defringe != null }?.mask?.sampleSize
        val (edge, pixels) = fixed?.let { it.edge to it.pixelCount }
            ?: ProRaster.imageDecodeBudget(layer, canvas.width, canvas.height, preview = false)
        return ImagePipeline.decodeSize(source.width, source.height, edge, pixels)
    }
}

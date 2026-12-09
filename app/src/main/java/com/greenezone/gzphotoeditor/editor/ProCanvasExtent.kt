package com.greenezone.gzphotoeditor.editor

internal sealed interface ProCanvasExtentChange {
    data object Unchanged : ProCanvasExtentChange
    data class Changed(val document: ProDocument) : ProCanvasExtentChange
    data class Declined(val reason: String) : ProCanvasExtentChange
}

/** Grow or trim the document at its right and bottom edges while preserving placed layers. */
internal object ProCanvasExtent {
    fun supportsPhotos(document: ProDocument): Boolean =
        supportsLayers(document) && document.layers.all { it.kind == ProLayerKind.IMAGE }

    fun supportsLayers(
        document: ProDocument, allowProjectedFeatherEnlargement: Boolean = false
    ): Boolean =
        document.canvasSize != null && document.sourceCanvasSetup != null && document.layers.isNotEmpty() &&
            document.layerTree?.groupEffectStacks.isNullOrEmpty() &&
            document.linkedFinishes.isEmpty() && document.savedSelections.channels.isEmpty() &&
            document.layers.all { supportsLayer(document, it, allowProjectedFeatherEnlargement) }

    private fun supportsLayer(
        document: ProDocument, layer: ProLayer, allowProjectedFeatherEnlargement: Boolean
    ): Boolean = layer.layerId != null && when (layer.kind) {
        ProLayerKind.IMAGE -> layer.sourceSize != null && layer.sourcePlacement != null &&
            layer.mask?.let { it.anchor != null } != false &&
            (layer.advancedPrecision == null || (layer.compoundMask == null &&
                (layer.paintedMask == null ||
                    (layer.hasPhotoPerspective && ProLayerPrecision.supportsPerspectivePaintedMask(document, layer))) &&
                ((layer.mask?.feather ?: 0f) == 0f || allowProjectedFeatherEnlargement &&
                    supportsProjectedFeatherEnlargement(document, layer)))) &&
            (layer.paintedMask?.attachment == null ||
                ProLayerPrecision.supportsPerspectivePaintedMask(document, layer)) && !layer.hasFixedEffectMaskBase
        ProLayerKind.SHAPE -> layer.cubicPath != null && layer.mask == null && layer.compoundMask == null &&
            layer.paintedMask == null && layer.effectStack == null
        else -> false
    }

    // Image Size can resample these existing projections; Canvas extent keeps its default guard.
    private fun supportsProjectedFeatherEnlargement(document: ProDocument, layer: ProLayer): Boolean {
        val mask = layer.mask ?: return false
        if (!layer.hasPhotoPerspective || !(mask.feather > 0f) || layer.paintedMask != null ||
            layer.compoundMask != null || !ProLayerPrecision.supportsPerspective(document, layer)) return false
        val rootOnly = when (mask.kind) {
            ProSelectionKind.RECTANGLE, ProSelectionKind.ELLIPSE -> false
            ProSelectionKind.LASSO -> true
        }
        val roots = document.layerTree?.roots ?: return true
        return roots.any { node ->
            when (node) {
                is ProLayerNode.Layer -> node.id == layer.layerId
                is ProLayerNode.Group -> !rootOnly && node.compositing == ProGroupCompositing.ISOLATED &&
                    node.mask == null && node.children.any { child ->
                        child is ProLayerNode.Layer && child.id == layer.layerId
                    }
            }
        }
    }

    fun resize(
        document: ProDocument, next: ProPixelSize, exportPixelBudget: Long
    ): ProCanvasExtentChange {
        val before = document.canvasSize
        if (before == next) return ProCanvasExtentChange.Unchanged
        if (before == null || !supportsLayers(document) || !ProMath.valid(document)) {
            return ProCanvasExtentChange.Declined("Canvas extent needs eligible native photos or editable vector paths.")
        }
        val maxEdge = ProMath.MAX_EXPORT_EDGE
        if (!ProMath.validSourceAspect(next.aspect)) {
            return ProCanvasExtentChange.Declined("Choose dimensions within Pro’s supported canvas proportions.")
        }
        if (exportPixelBudget <= 0 || before.within(maxEdge, exportPixelBudget) != before ||
            next.within(maxEdge, exportPixelBudget) != next) {
            return ProCanvasExtentChange.Declined("These dimensions would change the full-size export on this device.")
        }

        val tree = document.layerTree
        val layers = document.layers.map { layer ->
            val path = layer.cubicPath
            val scale = if (path != null) {
                val reference = path.referenceSize
                val beforeFit = minOf(before.width.toDouble() / reference.width, before.height.toDouble() / reference.height)
                val nextFit = minOf(next.width.toDouble() / reference.width, next.height.toDouble() / reference.height)
                (layer.scale * beforeFit / nextFit).toFloat()
            } else {
                val beforeFit = minOf(before.width.toFloat(), before.height * layer.aspect)
                val nextFit = minOf(next.width.toFloat(), next.height * layer.aspect)
                layer.scale * beforeFit / nextFit
            }
            val x = layer.x * before.width / next.width
            val y = layer.y * before.height / next.height
            if (x !in 0f..1f || y !in 0f..1f || scale !in .1f..2f) {
                val kind = if (path != null) "vector" else "photo"
                return ProCanvasExtentChange.Declined("${layer.name} would exceed the supported $kind placement range.")
            }
            val paint = layer.paintedMask
            val attachment = paint?.attachment
            val moved = layer.copy(x = x, y = y, scale = scale)
            val placed = if (paint != null && attachment != null) {
                val fixed = keepFixedPaint(attachment, layer.aspect, before, next)
                    ?: return ProCanvasExtentChange.Declined("${layer.name}'s fixed mask would move at these dimensions.")
                moved.copy(paintedMask = paint.copy(attachment = fixed))
            } else moved
            if (path != null) {
                val previous = layer.cubicProjection(before.width, before.height)
                val proposed = placed.cubicProjection(next.width, next.height)
                if (!sameProjection(previous, proposed)) {
                    return ProCanvasExtentChange.Declined("${layer.name}'s vector outline would move at these dimensions.")
                }
                return@map placed
            }
            if (layer.advancedPrecision != null && !sameProjection(
                    ProLayerPrecision.projection(layer, before.width, before.height),
                    ProLayerPrecision.projection(placed, next.width, next.height))) {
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
        val resizedTree = if (tree == null || tree.groupMasks.isEmpty()) tree else {
            val roots = resizeGroupMasks(tree.roots, before, next)
                ?: return ProCanvasExtentChange.Declined("These dimensions would move or resample a Group mask.")
            ProLayerTree(roots)
        }
        val resized = document.copy(layers = layers, layerTree = resizedTree, canvasSize = next)
        if (!ProMath.valid(resized)) {
            return ProCanvasExtentChange.Declined("This size does not fit the current Pro project.")
        }
        if (!ProRaster.supportsGroupComposition(resized, next)) {
            return ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget.")
        }
        return ProCanvasExtentChange.Changed(resized)
    }

    private fun keepFixedPaint(
        attachment: ProPaintedMaskAttachment, aspect: Float, before: ProPixelSize, next: ProPixelSize
    ): ProPaintedMaskAttachment? {
        if (attachment.linked) return null
        val original = attachment.mask
        val beforeFit = minOf(before.width.toFloat(), before.height * aspect)
        val nextFit = minOf(next.width.toFloat(), next.height * aspect)
        val moved = original.copy(
            x = original.x * before.width / next.width,
            y = original.y * before.height / next.height,
            scale = original.scale * beforeFit / nextFit
        )
        if (!moved.isSerializable() ||
            original.bounds(aspect, before.width, before.height) != moved.bounds(aspect, next.width, next.height)) return null
        val precision = attachment.fixedPerspective
        if (precision != null) {
            if (!moved.isPhotoPose() || !ProPaintedMaskAttachment.supportsArtboardAspect(next.aspect)) return null
            if (!sameProjection(
                    original.projection(aspect, before.width, before.height, precision),
                    moved.projection(aspect, next.width, next.height, precision)
                )) return null
        }
        return attachment.copy(artboardAspect = next.aspect, mask = moved)
    }

    private fun resizeGroupMasks(
        nodes: List<ProLayerNode>, before: ProPixelSize, next: ProPixelSize
    ): List<ProLayerNode>? = nodes.map { node ->
        when (node) {
            is ProLayerNode.Layer -> node
            is ProLayerNode.Group -> {
                val mask = node.mask?.let { resizeGroupMask(it, before, next) ?: return null }
                val children = resizeGroupMasks(node.children, before, next) ?: return null
                node.copy(children = children, mask = mask)
            }
        }
    }

    private fun resizeGroupMask(mask: ProGroupMask, before: ProPixelSize, next: ProPixelSize): ProGroupMask? {
        val original = mask.placement
        if (original.canvasExtent != null ||
            before.width.toLong() * next.height != next.width.toLong() * before.height) {
            val reference = original.canvasExtent?.reference ?: before
            val extent = if (reference == next) null else ProGroupMaskCanvasExtent(reference, next)
            return mask.copy(placement = original.copy(canvasExtent = extent))
        }

        val scaled = original.scalePercent * before.width
        if (scaled % next.width != 0) return null
        val scale = scaled / next.width
        if (scale !in ProGroupMaskPlacement.MIN_SCALE_PERCENT..ProGroupMaskPlacement.MAX_SCALE_PERCENT) return null
        val x = (.5 + original.x) * before.width / next.width - .5
        val y = (.5 + original.y) * before.height / next.height - .5
        if (x !in -1.0..1.0 || y !in -1.0..1.0) return null
        val placed = original.copy(x = x, y = y, scalePercent = scale)
        val projection = original.projection(mask.artboard, before.width.toDouble(), before.height.toDouble())
            ?: return null
        if (projection != placed.projection(mask.artboard, next.width.toDouble(), next.height.toDouble())) return null
        if (!original.isRotated && (mask.pixelBase != null || mask.coverage.strokes.isNotEmpty()) &&
            (!keepsAxisSamples(original.originX, original.scale, before.width, placed.originX, placed.scale, next.width) ||
                !keepsAxisSamples(original.originY, original.scale, before.height, placed.originY, placed.scale, next.height))) {
            return null
        }
        return mask.copy(placement = placed)
    }

    private fun keepsAxisSamples(
        oldOrigin: Double, oldScale: Double, oldExtent: Int, newOrigin: Double, newScale: Double, newExtent: Int
    ): Boolean = (.5 / oldExtent - oldOrigin) / oldScale == (.5 / newExtent - newOrigin) / newScale &&
        (1.0 / oldExtent) / oldScale == (1.0 / newExtent) / newScale

    private fun sameProjection(before: ProPrecisionProjection?, after: ProPrecisionProjection?): Boolean =
        before != null && after != null &&
            before.localToArtboard.matrixValues().contentEquals(after.localToArtboard.matrixValues())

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
        if (ProToolMath.featherRadius(mask, layer, before.width, before.height) !=
            ProToolMath.featherRadius(mask, placed, next.width, next.height)) return false
        if (mask.kind == ProSelectionKind.ELLIPSE) {
            return ovalControls(mask, layer, before).contentEquals(ovalControls(mask, placed, next))
        }
        // Path.approximate retains the vertices of the straight-sided masks.
        val beforePath = ProToolMath.projectedPath(mask, layer, before.width, before.height)
        val nextPath = ProToolMath.projectedPath(mask, placed, next.width, next.height)
        return beforePath.approximate(.01f).contentEquals(nextPath.approximate(.01f))
    }

    private fun ovalControls(mask: ProSelection, layer: ProLayer, size: ProPixelSize): FloatArray {
        val box = ProToolMath.analyticBounds(mask, size.width, size.height)
        val cx = box.centerX()
        val cy = box.centerY()
        // Each quadrant is a rational conic with a fixed weight and these shared controls.
        return floatArrayOf(
            cx, box.top, box.right, box.top, box.right, cy, box.right, box.bottom,
            cx, box.bottom, box.left, box.bottom, box.left, cy, box.left, box.top
        ).also { ProToolMath.maskTransform(requireNotNull(mask.anchor), layer, size.width, size.height).mapPoints(it) }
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

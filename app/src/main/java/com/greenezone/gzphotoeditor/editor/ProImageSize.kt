package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Resample the whole editable photo composition on its existing normalized poses. */
internal object ProImageSize {
    fun canResize(document: ProDocument, exportPixelBudget: Long): Boolean {
        val size = document.canvasSize ?: return false
        val step = ratioStep(size)
        val larger = ProPixelSize(size.width + step.width, size.height + step.height)
        return downsample(document, step, exportPixelBudget) is ProCanvasExtentChange.Changed ||
            resize(document, larger, exportPixelBudget) is ProCanvasExtentChange.Changed ||
            canReduceInvertedAnalytic(document, step, exportPixelBudget)
    }

    fun canDownsample(document: ProDocument, exportPixelBudget: Long): Boolean {
        val size = document.canvasSize ?: return false
        return downsample(document, ratioStep(size), exportPixelBudget) is ProCanvasExtentChange.Changed
    }

    private fun canReduceInvertedAnalytic(
        document: ProDocument, step: ProPixelSize, exportPixelBudget: Long
    ): Boolean {
        if (exportPixelBudget <= 0 || !ProMath.valid(document)) return false
        val layer = document.layers.singleOrNull() ?: return false
        val mask = layer.mask ?: return false
        if (layer.kind != ProLayerKind.IMAGE || !mask.inverted ||
            (mask.kind != ProSelectionKind.RECTANGLE && mask.kind != ProSelectionKind.ELLIPSE) ||
            !layer.visible || opacityByte(layer.opacity) == 0 ||
            !supportsRootAnalyticReduction(document, layer) ||
            !supportsComposition(document, enlarge = false)) return false
        val previous = document.canvasSize?.within(ProMath.MAX_EXPORT_EDGE, exportPixelBudget) ?: return false
        if (!hasFullPhotoPixel(layer, previous)) return false
        val previousSample = exportSampleSize(layer, previous)
        var multiple = minOf(previous.width / step.width, previous.height / step.height)
        // The effective edge is at most 4096: ceiling-halving reaches one in at most
        // 12 steps. Search only metadata; the smallest ratio was already refused.
        repeat(13) {
            if (multiple <= 1) return false
            multiple = (multiple + 1) / 2
            if (multiple == 1) return false
            val candidate = ProPixelSize(step.width * multiple, step.height * multiple)
            if (!hasFullPhotoPixel(layer, candidate)) return@repeat
            if (exportSampleSize(layer, candidate).pixelCount >= previousSample.pixelCount) return@repeat
            // One extra admission checks native coverage on both grids. A refusal
            // ends this conservative search; do not probe another native raster.
            return downsample(document, candidate, exportPixelBudget) is ProCanvasExtentChange.Changed
        }
        return false
    }

    private fun hasFullPhotoPixel(layer: ProLayer, output: ProPixelSize): Boolean {
        val frame = ProMath.bounds(layer, output.width, output.height)
        val left = maxOf(0, ceil(frame.left).toInt())
        val top = maxOf(0, ceil(frame.top).toInt())
        val right = minOf(output.width, floor(frame.right).toInt())
        val bottom = minOf(output.height, floor(frame.bottom).toInt())
        return left < right && top < bottom
    }

    private fun ratioStep(size: ProPixelSize): ProPixelSize {
        var divisor = size.width
        var remainder = size.height
        while (remainder != 0) {
            val nextRemainder = divisor % remainder
            divisor = remainder
            remainder = nextRemainder
        }

        return ProPixelSize(size.width / divisor, size.height / divisor)
    }

    private fun supportsComposition(document: ProDocument, enlarge: Boolean): Boolean {
        val neutral = EditDocument()
        return ProCanvasExtent.supportsLayers(document, allowProjectedFeatherEnlargement = enlarge) &&
            document.layers.any { it.kind == ProLayerKind.IMAGE } &&
            document.layerTree?.roots?.let(::supportsSamplingGroups) != false &&
            document.savedColorRanges.ranges.isEmpty() &&
            document.layers.all { layer ->
                layer.cubicPath != null || (
                    layer.sourceSize?.aspect == layer.aspect && layer.edits == neutral &&
                    (enlarge || supportsAnalyticReduction(document, layer)) && layer.compoundMask == null &&
                    (layer.paintedMask == null || ProLayerPrecision.supportsPerspectivePaintedMask(document, layer)) &&
                    layer.effectStack == null && layer.retouches.isEmpty() &&
                    layer.authoredClone == null && layer.authoredHeal == null &&
                    layer.liquify == null && layer.localTone == null
                )
            }
    }

    private fun supportsAnalyticReduction(document: ProDocument, layer: ProLayer): Boolean {
        val mask = layer.mask ?: return true
        val anchor = mask.anchor ?: return false
        val aligned = mask.kind != ProSelectionKind.LASSO &&
            layer.rotationDegrees == 0f && layer.advancedPrecision == null &&
            anchor.rotation == 0f && anchor.precision == null &&
            document.layerTree?.groupMasks?.isNotEmpty() != true
        return aligned && (mask.feather == 0f && !mask.inverted ||
            (mask.feather > 0f || mask.feather == 0f && mask.inverted) &&
                supportsRootAnalyticReduction(document, layer))
    }

    private fun supportsRootAnalyticReduction(document: ProDocument, layer: ProLayer): Boolean {
        if (document.layers.size != 1 || layer.kind != ProLayerKind.IMAGE ||
            layer.blend != ProBlend.NORMAL || layer.effect != ProPixelEffect.NONE ||
            layer.precisionPng16 != null || layer.paintedMask != null || layer.compoundMask != null) return false
        val roots = document.layerTree?.roots ?: return true
        val root = roots.singleOrNull() as? ProLayerNode.Layer ?: return false
        return root.id == layer.layerId && root.clippingBase == null
    }

    private fun supportsSamplingGroups(nodes: List<ProLayerNode>): Boolean = nodes.all { node ->
        when (node) {
            is ProLayerNode.Layer -> node.clippingBase == null
            is ProLayerNode.Group -> node.visible &&
                (node.mask?.let {
                    node.compositing == ProGroupCompositing.ISOLATED && it.placement.canvasExtent == null
                } != false) &&
                (node.opacity == 1f ||
                    node.compositing == ProGroupCompositing.ISOLATED && opacityByte(node.opacity) > 0) &&
                supportsSamplingGroups(node.children)
        }
    }

    fun resize(document: ProDocument, next: ProPixelSize, exportPixelBudget: Long): ProCanvasExtentChange {
        val before = document.canvasSize
        val enlarge = before != null && next.width > before.width && next.height > before.height
        return resample(document, next, exportPixelBudget, enlarge)
    }

    fun downsample(document: ProDocument, next: ProPixelSize, exportPixelBudget: Long): ProCanvasExtentChange =
        resample(document, next, exportPixelBudget, enlarge = false)

    private fun resample(
        document: ProDocument, next: ProPixelSize, exportPixelBudget: Long, enlarge: Boolean
    ): ProCanvasExtentChange {
        val before = document.canvasSize
        if (before == null || !supportsComposition(document, enlarge) || !ProMath.valid(document)) {
            return ProCanvasExtentChange.Declined(
                "Image size needs an eligible native photo composition. Group masks need an isolated group " +
                    "with no separate canvas extent. Pass-through groups need full opacity."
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
        if (enlarge) {
            if (!supportsEnlargement(document)) {
                return ProCanvasExtentChange.Declined("Enlarging needs a visible native photo layer and supported Normal photo rendering.")
            }
        } else {
            val previousOutput = before.within(maxEdge, exportPixelBudget)
            if (next.width >= previousOutput.width || next.height >= previousOutput.height) {
                return ProCanvasExtentChange.Declined("Enter dimensions smaller than the current full-image export.")
            }
            if (!reducesVisiblePhoto(document, next, previousOutput)) {
                return ProCanvasExtentChange.Declined("Choose a size that reduces sampling of at least one visible photo.")
            }
        }
        val resized = document.copy(canvasSize = next)
        if (!ProMath.valid(resized)) {
            return ProCanvasExtentChange.Declined("This size does not fit the current Pro project.")
        }
        if (!ProRaster.supportsGroupComposition(resized, next)) {
            return ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget.")
        }
        return ProCanvasExtentChange.Changed(resized)
    }

    private fun supportsEnlargement(document: ProDocument): Boolean {
        val canvas = document.canvasSize ?: return false
        val photos = document.layers.filter { it.kind == ProLayerKind.IMAGE }
        return photos.any { layer ->
            layer.visible && opacityByte(layer.opacity) > 0 &&
                (!layer.hasPhotoPerspective || layer.paintedMask == null ||
                    hasVisibleSample(layer, canvas, exportSampleSize(layer, canvas)) { _, _, alpha ->
                        scaleAlpha(alpha, opacityByte(layer.opacity)) > 0
                    })
        } && photos.none { layer ->
            (layer.advancedPrecision != null && if (layer.hasPhotoPerspective) {
                (layer.mask?.kind == ProSelectionKind.LASSO &&
                    !supportsFreehandEnlargementOwner(document, layer)) ||
                    !ProLayerPrecision.supportsPerspective(document, layer)
            } else !supportsAffineEnlargement(layer)) || layer.precisionPng16 != null ||
                layer.effect != ProPixelEffect.NONE || layer.blend != ProBlend.NORMAL
        }
    }

    private fun supportsAffineEnlargement(layer: ProLayer): Boolean =
        layer.kind == ProLayerKind.IMAGE && !layer.hasPhotoPerspective && ProLayerPrecision.supports(layer) &&
            layer.paintedMask == null && layer.compoundMask == null

    private fun supportsFreehandEnlargementOwner(document: ProDocument, layer: ProLayer): Boolean {
        val roots = document.layerTree?.roots ?: return true
        fun contains(nodes: List<ProLayerNode>, depth: Int): Boolean = nodes.withIndex().any { (index, node) ->
            when (node) {
                is ProLayerNode.Layer -> node.id == layer.layerId
                is ProLayerNode.Group -> depth < 2 && node.compositing == ProGroupCompositing.ISOLATED &&
                    (nodes.getOrNull(index + 1) as? ProLayerNode.Layer)?.clippingBase != node.id &&
                    contains(node.children, depth + 1)
            }
        }
        return contains(roots, 0)
    }

    private fun opacityByte(opacity: Float): Int = (opacity * 255).roundToInt()

    private fun reducesVisiblePhoto(document: ProDocument, next: ProPixelSize, previous: ProPixelSize): Boolean {
        val tree = document.layerTree
        if (tree != null && tree.groupMasks.isNotEmpty()) {
            return hasMaskedGroupContributor(document, tree.roots, next, previous)
        }
        fun reducedAlpha(layer: ProLayer): Int {
            val previousSample = sampleBeforeReduction(layer, next, previous) ?: return 0
            val alpha = opacityByte(layer.opacity)
            val analytic = layer.mask
            if (analytic != null) {
                if (analytic.feather > 0f) {
                    val contribution = featheredAnalyticAlpha(layer, analytic, previous, previousSample, alpha)
                    if (contribution == 0) return 0
                    val nextSample = exportSampleSize(layer, next)
                    return if (featheredAnalyticAlpha(layer, analytic, next, nextSample, alpha) > 0) contribution else 0
                }
                if (analytic.inverted) {
                    val contribution = hardInvertedAnalyticAlpha(layer, analytic, previous, previousSample, alpha)
                    if (contribution == 0) return 0
                    val nextSample = exportSampleSize(layer, next)
                    return if (hardInvertedAnalyticAlpha(layer, analytic, next, nextSample, alpha) > 0) contribution else 0
                }
                return if (hasAnalyticSample(layer, analytic, previous, previousSample)) alpha else 0
            }
            if (layer.paintedMask == null) return alpha
            val visible = hasVisibleSample(layer, previous, previousSample) { _, _, coverage ->
                scaleAlpha(coverage, alpha) > 0
            }
            return if (visible) alpha else 0
        }
        if (tree == null) return document.layers.any { reducedAlpha(it) > 0 }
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

    private fun sampleBeforeReduction(
        layer: ProLayer, next: ProPixelSize, previous: ProPixelSize
    ): ProPixelSize? {
        if (layer.kind != ProLayerKind.IMAGE || !layer.visible || opacityByte(layer.opacity) == 0) return null
        val sample = exportSampleSize(layer, previous)
        return sample.takeIf { exportSampleSize(layer, next).pixelCount < it.pixelCount }
    }

    private fun hasMaskedGroupContributor(
        document: ProDocument, roots: List<ProLayerNode>, next: ProPixelSize, previous: ProPixelSize
    ): Boolean {
        val coverage = ByteArray(1)
        // A single reducing photo must survive its own mask and every enclosing group at
        // the same output pixel. Overlap alone cannot prove coverage through these masks.
        fun visit(nodes: List<ProLayerNode>, contributes: (Int, Int, Int) -> Boolean): Boolean = nodes.any { node ->
            when (node) {
                is ProLayerNode.Layer -> {
                    val layer = document.layers[document.indexOfLayerId(node.id)]
                    val sample = sampleBeforeReduction(layer, next, previous) ?: return@any false
                    val opacity = opacityByte(layer.opacity)
                    hasVisibleSample(layer, previous, sample) { x, y, alpha ->
                        contributes(x, y, scaleAlpha(alpha, opacity))
                    }
                }
                is ProLayerNode.Group -> {
                    val sampler = node.mask?.samplerFor(node.id, previous)
                    if (node.mask != null && sampler == null) return@any false
                    val opacity = opacityByte(node.opacity)
                    visit(node.children) groupSample@{ x, y, alpha ->
                        if (alpha == 0) return@groupSample false
                        val masked = if (sampler == null) alpha else {
                            sampler.fill(ProSelectionTile(1, 1, x, y), coverage)
                            scaleAlpha(alpha, coverage[0].toInt() and 255)
                        }
                        contributes(x, y, scaleAlpha(masked, opacity))
                    }
                }
            }
        }
        return visit(roots) { _, _, alpha -> alpha > 0 }
    }

    private fun hasAnalyticSample(
        layer: ProLayer, mask: ProSelection, output: ProPixelSize, decoded: ProPixelSize
    ): Boolean {
        val photo = ProPaintedMaskProjection(layer, output.width, output.height, decoded)
        val canvas = photo.canvasBounds()
        val aperture = RectF()
        ProToolMath.projectedPath(mask, layer, output.width, output.height).computeBounds(aperture, true)
        fun firstCenter(edge: Float): Int = ceil(edge - .5f).toInt()
        val ellipse = mask.kind == ProSelectionKind.ELLIPSE
        val frame = if (ellipse) ProMath.bounds(layer, output.width, output.height) else null
        val left = maxOf(canvas.left, firstCenter(maxOf(aperture.left, frame?.left ?: aperture.left)))
        val top = maxOf(canvas.top, firstCenter(maxOf(aperture.top, frame?.top ?: aperture.top)))
        val right = minOf(canvas.right, firstCenter(minOf(aperture.right, frame?.right ?: aperture.right)))
        val bottom = minOf(canvas.bottom, firstCenter(minOf(aperture.bottom, frame?.bottom ?: aperture.bottom)))
        if (left >= right || top >= bottom) return false
        // On an axis-aligned ellipse, the closest admitted pixel center also
        // minimizes the normalized squared distance to the center of the mask.
        val x = if (ellipse) (aperture.centerX() - .5f).roundToInt().coerceIn(left, right - 1) + .5f
            else (left + right - 1) / 2 + .5f
        val y = if (ellipse) (aperture.centerY() - .5f).roundToInt().coerceIn(top, bottom - 1) + .5f
            else (top + bottom - 1) / 2 + .5f
        if (ellipse) {
            val dx = 2.0 * (x - aperture.centerX()) / aperture.width()
            val dy = 2.0 * (y - aperture.centerY()) / aperture.height()
            if (dx * dx + dy * dy >= 1.0) return false
        }
        val sample = photo.pointAt(x, y) ?: return false
        return sample.x < 1f && sample.y < 1f
    }

    private fun hardInvertedAnalyticAlpha(
        layer: ProLayer, mask: ProSelection, output: ProPixelSize, decoded: ProPixelSize, opacity: Int
    ): Int {
        val photo = ProPaintedMaskProjection(layer, output.width, output.height, decoded)
        val canvas = photo.canvasBounds()
        val frame = ProMath.bounds(layer, output.width, output.height)
        // A whole photo cell avoids admitting fractional photo-edge coverage.
        val left = maxOf(canvas.left, ceil(frame.left).toInt())
        val top = maxOf(canvas.top, ceil(frame.top).toInt())
        val right = minOf(canvas.right, floor(frame.right).toInt())
        val bottom = minOf(canvas.bottom, floor(frame.bottom).toInt())
        if (left >= right || top >= bottom) return 0
        val columns = listOf(left, right - 1).distinct()
        val rows = listOf(top, bottom - 1).distinct()
        val path = ProToolMath.projectedPath(mask, layer, output.width, output.height)
        val destination = RectF(frame.left, frame.top, frame.right, frame.bottom)
        // Match the ordinary hard-mask bitmap draw, including native opacity rounding.
        // Two reusable pixels avoid source decoding and a full-size output raster.
        val sourcePixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            sourcePixel.eraseColor(Color.WHITE)
            val nativePixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                val nativeCanvas = Canvas(nativePixel)
                val nativePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    alpha = opacity.coerceIn(0, 255)
                    blendMode = BlendMode.SRC_OVER
                }
                for (y in rows) for (x in columns) {
                    val point = photo.pointAt(x + .5f, y + .5f) ?: continue
                    if (point.x >= 1f || point.y >= 1f) continue
                    nativePixel.eraseColor(Color.TRANSPARENT)
                    val saved = nativeCanvas.save()
                    try {
                        nativeCanvas.translate(-x.toFloat(), -y.toFloat())
                        nativeCanvas.clipOutPath(path)
                        nativeCanvas.drawBitmap(sourcePixel, null, destination, nativePaint)
                    } finally { nativeCanvas.restoreToCount(saved) }
                    val alpha = nativePixel.getPixel(0, 0) ushr 24
                    if (alpha > 0) return alpha
                }
            } finally { nativePixel.recycle() }
        } finally { sourcePixel.recycle() }
        // Four finite witnesses can conservatively refuse a visible fringe.
        return 0
    }

    private fun featheredAnalyticAlpha(
        layer: ProLayer, mask: ProSelection, output: ProPixelSize, decoded: ProPixelSize, opacity: Int
    ): Int {
        val photo = ProPaintedMaskProjection(layer, output.width, output.height, decoded)
        val canvas = photo.canvasBounds()
        val frame = ProMath.bounds(layer, output.width, output.height)
        fun firstCenter(edge: Float): Int = ceil(edge - .5f).toInt()
        // Inverted witnesses need whole pixel footprints inside the photo, avoiding
        // fractional photo-edge coverage. Positive masks keep their half-open centers.
        // Feather can contribute beyond the selection's hard outline.
        val left = maxOf(canvas.left, if (mask.inverted) ceil(frame.left).toInt() else firstCenter(frame.left))
        val top = maxOf(canvas.top, if (mask.inverted) ceil(frame.top).toInt() else firstCenter(frame.top))
        val right = minOf(canvas.right, if (mask.inverted) floor(frame.right).toInt() else firstCenter(frame.right))
        val bottom = minOf(canvas.bottom, if (mask.inverted) floor(frame.bottom).toInt() else firstCenter(frame.bottom))
        if (left >= right || top >= bottom) return 0
        val columns: List<Int>
        val rows: List<Int>
        if (mask.inverted) {
            columns = listOf(left, right - 1).distinct()
            rows = listOf(top, bottom - 1).distinct()
        } else {
            val aperture = RectF()
            ProToolMath.projectedPath(mask, layer, output.width, output.height).computeBounds(aperture, true)
            val centerX = (aperture.centerX() - .5f).roundToInt().coerceIn(left, right - 1)
            val centerY = (aperture.centerY() - .5f).roundToInt().coerceIn(top, bottom - 1)
            columns = (centerX - 1..centerX + 1).filter { it in left until right }
            rows = (centerY - 1..centerY + 1).filter { it in top until bottom }
        }
        val coverage = IntArray(output.width)
        // A finite positive witness reads at most three rows from the renderer's
        // bounded alpha band without decoding the source. No witness means conservative
        // refusal, not an exhaustive search over every native raster sample.
        val nativePixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            val nativeCanvas = Canvas(nativePixel)
            val nativePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = opacity.coerceIn(0, 255)
                blendMode = BlendMode.SRC_OVER
            }
            ProRaster.FeatherCoverage(layer, output.width, output.height).use { feather ->
                for (y in rows) {
                    feather.readRow(y, coverage)
                    for (x in columns) {
                        val point = photo.pointAt(x + .5f, y + .5f) ?: continue
                        if (point.x >= 1f || point.y >= 1f) continue
                        if (scaleAlpha(coverage[x], opacity) == 0) continue
                        // An opaque photo masked by this coverage reaches the Normal
                        // opacity save-layer with this alpha. Confirm native rounding
                        // with one reusable pixel before calling it a visible witness.
                        nativePixel.eraseColor(Color.TRANSPARENT)
                        val saved = nativeCanvas.saveLayer(0f, 0f, 1f, 1f, nativePaint)
                        try {
                            nativeCanvas.drawColor(Color.argb(coverage[x], 255, 255, 255))
                        } finally { nativeCanvas.restoreToCount(saved) }
                        val alpha = nativePixel.getPixel(0, 0) ushr 24
                        if (alpha > 0) return alpha
                    }
                }
            }
        } finally { nativePixel.recycle() }
        return 0
    }

    private fun hasVisibleSample(
        layer: ProLayer, output: ProPixelSize, decoded: ProPixelSize,
        contributes: (Int, Int, Int) -> Boolean
    ): Boolean {
        val content = ProPaintedMaskProjection(layer, output.width, output.height, decoded)
        val bounds = content.canvasBounds()
        if (bounds.isEmpty) return false
        val mask = layer.paintedMask?.takeIf { it.enabled && it.density > 0 }
        val maskProjection = mask?.attachment?.let { attachment ->
            ProPaintedMaskProjection(layer, output.width, output.height, decoded,
                attachment.resolve(layer), attachment.fixedPerspective)
        } ?: content
        val write = mask?.let { ProPaintedMaskRaster.coverageWriter(maskProjection, it, 1, {}, null) }
        val coverage = intArrayOf(255)
        // Test actual pixel centers in the current output's aperture. Keep deck eligibility
        // bounded even for a large artboard or a fully concealed layer.
        val fractions = listOf(.5, .25, .75, .0625, .9375)
        val columns = fractions.map { bounds.left + (bounds.width() * it).toInt() }.distinct()
        val rows = fractions.map { bounds.top + (bounds.height() * it).toInt() }.distinct()
        for (y in rows) for (x in columns) {
            val point = content.pointAt(x + .5f, y + .5f) ?: continue
            if (point.x >= 1f || point.y >= 1f) continue
            write?.invoke(maskProjection.region(x, y, 1, 1), coverage)
            if (contributes(x, y, coverage[0])) return true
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

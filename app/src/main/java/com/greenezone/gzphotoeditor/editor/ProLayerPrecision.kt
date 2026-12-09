package com.greenezone.gzphotoeditor.editor

import android.graphics.Matrix
import kotlin.math.min

internal val ProPrecisionTransform.hasPerspective: Boolean
    get() = perspectiveX != 0.0 || perspectiveY != 0.0

internal val ProLayer.hasPhotoPerspective: Boolean
    get() = kind == ProLayerKind.IMAGE && advancedPrecision?.hasPerspective == true

internal val ProVectorStroke.projectionPaddingPx: Double
    get() = widthPx * if (join == ProVectorJoin.MITER) miterLimit else 1.0

/** Shared precision pose for the rendered layer, its editable guides and its local masks. */
internal object ProLayerPrecision {
    val neutral = ProPrecisionTransform()
    const val MAX_SKEW = .75
    const val MAX_PERSPECTIVE = .25
    private const val MIN_DIVISOR = .25

    fun valid(pose: ProPrecisionTransform, allowPerspective: Boolean = false): Boolean =
        pose.scaleX in ProPrecisionProjection.MIN_AXIS_FACTOR..ProPrecisionProjection.MAX_AXIS_FACTOR &&
            pose.scaleY in ProPrecisionProjection.MIN_AXIS_FACTOR..ProPrecisionProjection.MAX_AXIS_FACTOR &&
            pose.skewX in -MAX_SKEW..MAX_SKEW && pose.skewY in -MAX_SKEW..MAX_SKEW &&
            pose.pivotX in 0.0..1.0 && pose.pivotY in 0.0..1.0 &&
            if (allowPerspective) pose.perspectiveX in -MAX_PERSPECTIVE..MAX_PERSPECTIVE &&
                pose.perspectiveY in -MAX_PERSPECTIVE..MAX_PERSPECTIVE
            else !pose.hasPerspective

    fun supports(layer: ProLayer): Boolean =
        layer.layerId?.let(ProMath::validId) == true && when (layer.kind) {
            ProLayerKind.IMAGE -> layer.sourceSize != null && layer.sourcePlacement?.valid() == true
            ProLayerKind.SHAPE -> layer.cubicPath != null
            else -> false
        }

    fun supportsVectorPerspective(layer: ProLayer): Boolean =
        layer.kind == ProLayerKind.SHAPE && layer.cubicPath != null && layer.mask == null &&
            layer.compoundMask == null && layer.paintedMask == null && supports(layer)

    private fun supportsPhotoPerspective(layer: ProLayer): Boolean =
        layer.kind == ProLayerKind.IMAGE && supports(layer) &&
            layer.mask?.let(::maskFitsPhoto) != false &&
            layer.compoundMask == null &&
            layer.paintedMask?.let { mask ->
                mask.attachment?.linked != true && mask.linkedSelection == null && mask.importedPixelMask == null &&
                    mask.subject == null && mask.colorRange == null
            } != false &&
            layer.effectStack?.effects?.none { it.paintedMask != null } != false

    private fun maskFitsPhoto(mask: ProSelection): Boolean {
        val anchor = mask.anchor ?: return false
        if (!ProToolMath.valid(mask)) return false
        val canvasAspect = anchor.canvasAspect.toDouble()
        val imageAspect = anchor.imageAspect.toDouble()
        val width = min(canvasAspect, imageAspect) * anchor.scale.toDouble()
        val height = width / imageAspect
        // Use coordinates relative to the authored pivot. One unit on the short axis
        // keeps even thin native photos in the projection's supported extent.
        val units = 1.0 / min(width, height)
        val frame = ProPrecisionFrame(ProGeometryPoint(0.0, 0.0), width * units, height * units,
            anchor.rotation.toDouble())
        val authored = ProPrecisionProjection.create(frame, anchor.precision ?: neutral) ?: return false
        fun inside(x: Double, y: Double) = authored.hit(ProGeometryPoint(x, y)) != null
        fun localX(x: Float) = (x.toDouble() - anchor.x) * canvasAspect * units
        fun localY(y: Float) = (y.toDouble() - anchor.y) * units
        if (mask.kind == ProSelectionKind.LASSO) {
            // The whole outline stays in the convex aperture if every vertex does.
            return mask.points.all { inside(localX(it.x), localY(it.y)) }
        }
        val centerX = localX(mask.centerX)
        val centerY = localY(mask.centerY)
        val halfWidth = mask.width.toDouble() * canvasAspect * units / 2.0
        val halfHeight = mask.height.toDouble() * units / 2.0
        val left = centerX - halfWidth
        val right = centerX + halfWidth
        val top = centerY - halfHeight
        val bottom = centerY + halfHeight
        // The four corners enclose the contour in its affine authoring frame.
        // Keep that enclosure inside the local aperture with a bounded projective divisor.
        return inside(left, top) && inside(right, top) && inside(right, bottom) && inside(left, bottom)
    }

    fun supportsPerspective(document: ProDocument, layer: ProLayer): Boolean =
        supportsVectorPerspective(layer) ||
            supportsPhotoPerspective(layer) && photoPerspectiveFitsHierarchy(document.layerTree, layer)

    fun supportsPerspectivePaintedMask(
        document: ProDocument, layer: ProLayer, includeIsolatedGroup: Boolean = false
    ): Boolean {
        if (!supportsPhotoPerspective(layer)) return false
        val tree = document.layerTree ?: return true
        if (includeIsolatedGroup) return photoPerspectiveFitsHierarchy(tree, layer, withPhotoPaint = true)
        val roots = tree.roots
        val index = roots.indexOfFirst { it.id == layer.layerId }
        val node = roots.getOrNull(index) as? ProLayerNode.Layer
            ?: return fitsDirectFrozenMaskGroup(tree, layer.layerId)
        return node.clippingBase == null &&
            (roots.getOrNull(index + 1) as? ProLayerNode.Layer)?.clippingBase != node.id
    }

    private fun fitsDirectFrozenMaskGroup(tree: ProLayerTree, layerId: String?): Boolean =
        tree.roots.withIndex().any { (index, node) ->
            val group = node as? ProLayerNode.Group ?: return@any false
            if (!independentIsolatedGroup(tree.roots, index, group) || group.effectStack != null) {
                return@any false
            }
            val at = group.children.indexOfFirst { it.id == layerId }
            val child = group.children.getOrNull(at) as? ProLayerNode.Layer ?: return@any false
            child.clippingBase == null &&
                (group.children.getOrNull(at + 1) as? ProLayerNode.Layer)?.clippingBase != child.id
        }

    fun validPhotoPerspectiveHierarchy(document: ProDocument): Boolean =
        document.layers.all { layer ->
            if (layer.hasFrozenPaintedPerspective) supportsPerspectivePaintedMask(document, layer)
            else !layer.hasPhotoPerspective || photoPerspectiveFitsHierarchy(document.layerTree, layer)
        }

    fun supportsFixedPaintPerspective(pose: ProPrecisionTransform): Boolean =
        pose.hasPerspective && pose.copy(perspectiveX = 0.0, perspectiveY = 0.0) == neutral &&
            valid(pose, allowPerspective = true) && canonical(pose, allowPerspective = true) == pose

    fun groupContainsPhotoPerspective(document: ProDocument, group: ProLayerNode.Group): Boolean =
        group.children.any { child ->
            when (child) {
                is ProLayerNode.Layer -> document.layers.getOrNull(document.indexOfLayerId(child.id))
                    ?.hasPhotoPerspective == true
                is ProLayerNode.Group -> groupContainsPhotoPerspective(document, child)
            }
        }

    fun canEditGroupMask(document: ProDocument, group: ProLayerNode.Group): Boolean {
        if (!groupContainsPhotoPerspective(document, group)) return true
        val tree = document.layerTree ?: return false
        if (tree.node(group.id) !is ProLayerNode.Group) return false
        return document.layers.all {
            !it.hasPhotoPerspective || photoPerspectiveFitsHierarchy(tree, it, withGroupMask = group.id)
        }
    }

    fun hasNestedMaskedOrFeatheredPhotoPerspective(document: ProDocument): Boolean {
        val roots = document.layerTree?.roots ?: return false
        fun contains(nodes: List<ProLayerNode>, depth: Int, masked: Boolean): Boolean = nodes.any { node ->
            when (node) {
                is ProLayerNode.Group -> contains(node.children, depth + 1, masked || node.mask != null)
                is ProLayerNode.Layer -> depth >= 2 && document.layers.getOrNull(document.indexOfLayerId(node.id))
                    ?.let { it.hasPhotoPerspective && (masked || (it.mask?.feather ?: 0f) > 0f) } == true
            }
        }
        return contains(roots, 0, false)
    }

    fun hasPhotoPerspectiveUnderGroupMask(document: ProDocument, requirePhotoMask: Boolean = false): Boolean =
        hasDirectProjectedGroupPhoto(document) { group, layer ->
            group.mask != null && (!requirePhotoMask || layer.mask != null)
        }

    fun hasPaintedPhotoPerspectiveInGroup(document: ProDocument): Boolean =
        hasDirectProjectedGroupPhoto(document) { _, layer -> layer.paintedMask != null }

    fun hasFrozenPaintedPerspectiveInGroup(document: ProDocument): Boolean =
        hasDirectProjectedGroupPhoto(document) { _, layer -> layer.hasFrozenPaintedPerspective }

    fun hasFrozenPaintedPerspectiveUnderGroupMask(document: ProDocument): Boolean =
        hasDirectGroupPhoto(document) { group, layer -> group.mask != null && layer.hasFrozenPaintedPerspective }

    fun hasExtendedGroupPaintedPhotoPerspective(document: ProDocument): Boolean {
        val roots = document.layerTree?.roots ?: return false
        fun contains(nodes: List<ProLayerNode>, depth: Int, masked: Boolean): Boolean = nodes.any { node ->
            when (node) {
                is ProLayerNode.Group -> contains(node.children, depth + 1, masked || node.mask != null)
                is ProLayerNode.Layer -> depth > 0 && (depth > 1 || masked) &&
                    document.layers.getOrNull(document.indexOfLayerId(node.id))
                        ?.let { it.hasPhotoPerspective && it.paintedMask != null } == true
            }
        }
        return contains(roots, 0, false)
    }

    fun hasFeatheredPhotoPerspectiveInGroup(document: ProDocument): Boolean =
        hasDirectProjectedGroupPhoto(document) { _, layer -> (layer.mask?.feather ?: 0f) > 0f }

    // Root and unmasked hard Group forms retain their existing wire versions.
    // Only newly valid owned/ancestor coverage needs the grouped Freehand fence.
    fun hasGroupedFreehandPhotoPerspective(document: ProDocument): Boolean {
        val roots = document.layerTree?.roots ?: return false
        fun contains(nodes: List<ProLayerNode>, depth: Int, masked: Boolean): Boolean = nodes.any { node ->
            when (node) {
                is ProLayerNode.Group -> contains(node.children, depth + 1, masked || node.mask != null)
                is ProLayerNode.Layer -> depth > 0 &&
                    document.layers.getOrNull(document.indexOfLayerId(node.id))?.let { layer ->
                        layer.hasPhotoPerspective && layer.mask?.let { mask ->
                            mask.kind == ProSelectionKind.LASSO && (masked || mask.feather > 0f)
                        } == true
                    } == true
            }
        }
        return contains(roots, 0, false)
    }

    fun hasGroupedEllipsePhotoPerspective(document: ProDocument): Boolean =
        hasDirectProjectedGroupPhoto(document) { group, layer ->
            layer.mask?.let { it.kind == ProSelectionKind.ELLIPSE && (group.mask != null || it.feather > 0f) } == true
        }

    private fun hasDirectProjectedGroupPhoto(
        document: ProDocument, matches: (ProLayerNode.Group, ProLayer) -> Boolean
    ): Boolean = hasDirectGroupPhoto(document) { group, layer ->
        layer.hasPhotoPerspective && matches(group, layer)
    }

    private fun hasDirectGroupPhoto(
        document: ProDocument, matches: (ProLayerNode.Group, ProLayer) -> Boolean
    ): Boolean = document.layerTree?.roots?.any { group ->
        group is ProLayerNode.Group && group.children.any { child ->
            child is ProLayerNode.Layer && document.layers.getOrNull(document.indexOfLayerId(child.id))
                ?.let { matches(group, it) } == true
        }
    } == true

    private fun independentIsolatedGroup(
        nodes: List<ProLayerNode>, index: Int, group: ProLayerNode.Group
    ): Boolean = group.compositing == ProGroupCompositing.ISOLATED &&
        (nodes.getOrNull(index + 1) as? ProLayerNode.Layer)?.clippingBase != group.id

    private fun supportsOwnedMaskUnderGroup(layer: ProLayer): Boolean =
        layer.mask?.let {
            it.anchor != null && (it.kind == ProSelectionKind.RECTANGLE ||
                it.kind == ProSelectionKind.ELLIPSE || it.kind == ProSelectionKind.LASSO)
        } != false

    fun canFeatherMask(document: ProDocument, layer: ProLayer): Boolean =
        layer.mask != null && (!layer.hasPhotoPerspective ||
            photoPerspectiveFitsHierarchy(document.layerTree, layer, feathered = true))

    private fun photoPerspectiveFitsHierarchy(
        tree: ProLayerTree?, layer: ProLayer, feathered: Boolean = (layer.mask?.feather ?: 0f) > 0f,
        withGroupMask: String? = null, withPhotoPaint: Boolean = layer.paintedMask != null
    ): Boolean {
        if (tree == null) return true
        val id = layer.layerId ?: return false
        fun find(
            nodes: List<ProLayerNode>, ancestorMasked: Boolean, depth: Int, isolatedChain: Boolean
        ): Boolean? {
            val topLevel = depth == 0
            for ((index, node) in nodes.withIndex()) {
                when (node) {
                    is ProLayerNode.Group -> {
                        val compatibleGroup = isolatedChain && independentIsolatedGroup(nodes, index, node)
                        val masked = ancestorMasked || node.mask != null || node.id == withGroupMask
                        find(node.children, masked, depth + 1, compatibleGroup)?.let { return it }
                    }
                    is ProLayerNode.Layer -> if (node.id == id) {
                        val next = nodes.getOrNull(index + 1) as? ProLayerNode.Layer
                        val clippingBase = node.clippingBase
                        val providesClip = next?.clippingBase == id
                        val groupedAttachmentSupported = layer.paintedMask?.attachment == null ||
                            layer.hasFrozenPaintedPerspective && fitsDirectFrozenMaskGroup(tree, id)
                        if (withPhotoPaint && (clippingBase != null || providesClip ||
                                (!topLevel && (depth > 2 || !isolatedChain || !groupedAttachmentSupported)))) return false
                        val supportedClip = if (clippingBase != null) {
                            topLevel && nodes.any { it is ProLayerNode.Layer && it.id == clippingBase }
                        } else {
                            !providesClip || topLevel
                        }
                        val supportsGroupedMask = depth in 1..2 && isolatedChain && supportsOwnedMaskUnderGroup(layer)
                        val supportedParentMask = !ancestorMasked || supportsGroupedMask
                        return supportedParentMask && supportedClip && (topLevel || !feathered || supportsGroupedMask)
                    }
                }
            }
            return null
        }
        return find(tree.roots, ancestorMasked = false, depth = 0, isolatedChain = true) == true
    }

    internal fun minimumPhotoDivisor(pose: ProPrecisionTransform): Double = minimumDivisor(pose, unitBounds)

    private val unitBounds = ProGeometryBounds(0.0, 0.0, 1.0, 1.0)

    fun accepts(layer: ProLayer, pose: ProPrecisionTransform): Boolean {
        if (!valid(pose, allowPerspective = supportsVectorPerspective(layer) || supportsPhotoPerspective(layer))) return false
        if (layer.paintedMask?.attachment?.linked == false &&
            pose.copy(perspectiveX = 0.0, perspectiveY = 0.0) != neutral) return false
        if (!pose.hasPerspective) return true
        if (layer.kind == ProLayerKind.IMAGE) return minimumPhotoDivisor(pose) >= MIN_DIVISOR
        val path = layer.cubicPath ?: return false
        val bounds = path.controlBounds
        val padding = path.style.stroke?.projectionPaddingPx ?: 0.0
        val dx = padding / path.referenceSize.width
        val dy = padding / path.referenceSize.height
        return minimumDivisor(pose, ProGeometryBounds(bounds.left - dx, bounds.top - dy,
            bounds.right + dx, bounds.bottom + dy)) >= MIN_DIVISOR
    }

    private fun minimumDivisor(pose: ProPrecisionTransform, bounds: ProGeometryBounds): Double {
        // The denominator is affine in local coordinates, so its minimum is at this envelope corner.
        val x = if (pose.perspectiveX >= 0.0) bounds.left else bounds.right
        val y = if (pose.perspectiveY >= 0.0) bounds.top else bounds.bottom
        return 1.0 + pose.perspectiveX * (x - pose.pivotX) + pose.perspectiveY * (y - pose.pivotY)
    }

    fun canonical(pose: ProPrecisionTransform, allowPerspective: Boolean = false): ProPrecisionTransform? {
        require(valid(pose, allowPerspective))
        val normalized = pose.copy(skewX = pose.skewX + 0.0, skewY = pose.skewY + 0.0,
            pivotX = pose.pivotX + 0.0, pivotY = pose.pivotY + 0.0,
            perspectiveX = pose.perspectiveX + 0.0, perspectiveY = pose.perspectiveY + 0.0)
        return normalized.takeIf { it != neutral }
    }

    fun validLayer(layer: ProLayer): Boolean =
        layer.advancedPrecision?.let { supports(layer) && accepts(layer, it) && canonical(it, it.hasPerspective) == it } != false

    fun projection(layer: ProLayer, width: Int, height: Int): ProPrecisionProjection? {
        val pose = layer.advancedPrecision ?: return null
        val frame = when (layer.kind) {
            ProLayerKind.IMAGE -> imageFrame(layer, width, height)
            ProLayerKind.SHAPE -> layer.cubicFrame(width, height)
            else -> null
        } ?: return null
        return ProPrecisionProjection.create(frame, pose)
    }

    fun imageFrame(layer: ProLayer, width: Int, height: Int): ProPrecisionFrame? {
        if (layer.kind != ProLayerKind.IMAGE || width <= 0 || height <= 0) return null
        val bounds = ProMath.bounds(layer, width, height)
        return ProPrecisionFrame(ProGeometryPoint((layer.x * width).toDouble(), (layer.y * height).toDouble()),
            (bounds.right - bounds.left).toDouble(), (bounds.bottom - bounds.top).toDouble(),
            layer.rotationDegrees.toDouble())
    }

    /** Points in the input bitmap are normalized before applying the common layer projection. */
    fun androidMatrix(map: ProProjectiveMap, inputWidth: Double = 1.0, inputHeight: Double = 1.0): Matrix {
        val values = map.matrixValues()
        return Matrix().apply {
            setValues(floatArrayOf(
                (values[0] / inputWidth).toFloat(), (values[1] / inputHeight).toFloat(), values[2].toFloat(),
                (values[3] / inputWidth).toFloat(), (values[4] / inputHeight).toFloat(), values[5].toFloat(),
                (values[6] / inputWidth).toFloat(), (values[7] / inputHeight).toFloat(), values[8].toFloat()
            ))
        }
    }

    /** The mask was authored in its original artboard frame. Move through source-local coordinates. */
    fun analyticMaskMatrix(anchor: ProMaskAnchor, layer: ProLayer, width: Int, height: Int): Matrix {
        val refWidth = height * anchor.canvasAspect
        val imageWidth = min(refWidth, height * anchor.imageAspect) * anchor.scale
        val reference = ProPrecisionFrame(
            ProGeometryPoint((anchor.x * refWidth).toDouble(), (anchor.y * height).toDouble()),
            imageWidth.toDouble(), (imageWidth / anchor.imageAspect).toDouble(), anchor.rotation.toDouble()
        )
        val authored = requireNotNull(ProPrecisionProjection.create(reference, anchor.precision ?: neutral))
        val current = requireNotNull(ProPrecisionProjection.create(
            requireNotNull(imageFrame(layer, width, height)), layer.advancedPrecision ?: neutral
        ))
        val input = requireNotNull(ProProjectiveMap.affine(refWidth.toDouble() / width, 0.0, 0.0, 0.0, 1.0, 0.0))
        val chain = requireNotNull(current.localToArtboard.after(authored.artboardToLocal))
        return androidMatrix(requireNotNull(chain.after(input)))
    }
}

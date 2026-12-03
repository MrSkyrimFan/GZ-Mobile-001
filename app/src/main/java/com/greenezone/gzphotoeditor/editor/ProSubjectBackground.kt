package com.greenezone.gzphotoeditor.editor

import java.util.UUID

/** Adds an ordinary editable bottom layer for a particular subject. */
internal object ProSubjectBackground {
    data class Target(
        val id: String,
        val existing: ProLayer?,
        val canSet: Boolean,
        val canRemove: Boolean,
        val unavailable: String?
    )

    data class CutoutState(val layerId: String, val matteEnabled: Boolean?)

    private fun paintedCutout(layer: ProLayer): ProPaintedMask? = layer.paintedMask?.takeIf { mask ->
        layer.kind == ProLayerKind.IMAGE && mask.layerId == layer.layerId &&
            mask.placementId == layer.nativePlacementId && mask.source.size == layer.sourceSize &&
            (mask.subject?.atNativeResolution == true || mask.linkedSelection != null)
    }

    fun cutoutState(layer: ProLayer): CutoutState? {
        val id = layer.layerId?.takeIf { layer.kind == ProLayerKind.IMAGE } ?: return null
        paintedCutout(layer)?.let { return CutoutState(id, it.enabled) }
        val attachment = layer.compoundMask?.attachment ?: return null
        return CutoutState(id, matteEnabled = null).takeIf {
            attachment.layerId == id && attachment.layerKind == layer.kind &&
                attachment.placementId == layer.nativePlacementId && attachment.orientedSourceSize == layer.sourceSize
        }
    }

    fun target(document: ProDocument, subjectId: String): Target? {
        val subject = document.layers.getOrNull(document.indexOfLayerId(subjectId)) ?: return null
        if (cutoutState(subject) == null || document.layerTree?.canEdit(subjectId) == false) return null
        val id = UUID.nameUUIDFromBytes(("GZ Editor Pro subject background:" + subjectId).toByteArray(Charsets.UTF_8))
            .toString()
        val tree = document.layerTree
        val position = document.indexOfLayerId(id)
        val existing = document.layers.getOrNull(position)
        val first = tree?.roots?.firstOrNull() as? ProLayerNode.Layer
        val unavailable = when {
            existing == null && tree?.node(id) != null -> "This project already uses the background layer identity."
            existing == null && document.layers.size >= ProMath.MAX_LAYERS -> "Remove a layer to add a background."
            existing != null && (position != 0 || tree != null && first?.id != id) ->
                "Move this background layer to the bottom of the layer stack to edit it here."
            existing != null && tree?.canEdit(id) == false -> "Unlock the background layer to edit it."
            existing != null && existing.kind !in setOf(ProLayerKind.IMAGE, ProLayerKind.SHAPE) ->
                "This background layer has a different type."
            else -> null
        }
        val hasClippedDependents = tree?.roots?.any { (it as? ProLayerNode.Layer)?.clippingBase == id } == true
        return Target(id, existing, unavailable == null, unavailable == null && existing != null && !hasClippedDependents,
            unavailable ?: if (hasClippedDependents) "Release the layers clipped to this background before removing it." else null)
    }

    fun solid(document: ProDocument, subjectId: String, color: Int): ProDocument? {
        require(color ushr 24 == 255)
        val target = target(document, subjectId)?.takeIf { it.canSet } ?: return null
        val fill = ShapeOverlay(width = 1f, height = 1f, color = color, filled = true)
        val layer = ProLayer("", name = target.existing?.name ?: "Subject background", kind = ProLayerKind.SHAPE,
            aspect = document.canvasAspectRatio, layerId = target.id,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(fill))))
        return set(document, target, layer)
    }

    fun gradient(document: ProDocument, subjectId: String, gradient: ProBackdropGradient): ProDocument? {
        val target = target(document, subjectId)?.takeIf { it.canSet } ?: return null
        val existing = target.existing
        if (existing?.backdropGradient != null) return set(document, target, existing.copy(backdropGradient = gradient))
        val fill = ShapeOverlay(width = 1f, height = 1f, color = 0, filled = true)
        val layer = ProLayer("", name = existing?.name ?: "Subject background", kind = ProLayerKind.SHAPE,
            aspect = document.canvasAspectRatio, layerId = target.id, backdropGradient = gradient,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(fill))))
        return set(document, target, layer)
    }

    fun photo(document: ProDocument, subjectId: String, uri: String, size: ProPixelSize): ProDocument? {
        val target = target(document, subjectId)?.takeIf { it.canSet } ?: return null
        require(uri.startsWith("content://"))
        val wanted = document.canvasAspectRatio
        val actual = size.aspect
        val cropWidth = minOf(1f, wanted / actual)
        val cropHeight = minOf(1f, actual / wanted)
        val crop = if (cropWidth == 1f && cropHeight == 1f) null
            else CropFrame((1f - cropWidth) / 2, (1f - cropHeight) / 2, (1f + cropWidth) / 2, (1f + cropHeight) / 2)
        val recipe = EditDocument(cropFrame = crop, cropFrameRatioLocked = false)
        val edited = ProImageGeometry.editedSize(size, recipe)
        val scale = maxOf(wanted / edited.aspect, edited.aspect / wanted)
        if (!ProMath.validSourceAspect(edited.aspect) || scale > 2f) return null
        val oldPlacement = target.existing?.takeIf {
            it.kind == ProLayerKind.IMAGE && it.uri == uri && it.sourceSize == size
        }?.nativePlacementId
        val image = ProImageGeometry.recordImport(ProLayer(uri, edits = recipe,
            name = target.existing?.name ?: "Subject background", layerId = target.id), size,
            placementId = oldPlacement ?: UUID.randomUUID().toString())
        return set(document, target, image.copy(scale = scale))
    }

    fun remove(document: ProDocument, subjectId: String): ProDocument? {
        val target = target(document, subjectId)?.takeIf { it.canRemove } ?: return null
        val remaining = document.copy(layers = document.layers.drop(1))
        val tree = document.layerTree ?: return remaining
        return tree.removeLayer(target.id)?.let(remaining::withLayerTree)
    }

    fun cutout(document: ProDocument, subjectId: String, enabled: Boolean): ProDocument? {
        if (document.layerTree?.canEdit(subjectId) == false) return null
        val index = document.indexOfLayerId(subjectId)
        val layer = document.layers.getOrNull(index) ?: return null
        val painted = paintedCutout(layer) ?: return null
        if (painted.enabled == enabled) return document
        return document.copy(layers = document.layers.toMutableList().also {
            it[index] = layer.copy(paintedMask = painted.copy(enabled = enabled))
        })
    }

    private fun set(document: ProDocument, target: Target, replacement: ProLayer): ProDocument? {
        if (target.existing == replacement) return document
        val layers = listOf(replacement) + if (target.existing == null) document.layers else document.layers.drop(1)
        val next = document.copy(layers = layers)
        val tree = document.layerTree
        if (tree == null || target.existing != null) return next.takeIf(ProMath::valid)
        val roots = listOf(ProLayerNode.Layer(target.id)) + tree.roots
        return next.withLayerTree(ProLayerTree(roots)).takeIf(ProMath::valid)
    }
}

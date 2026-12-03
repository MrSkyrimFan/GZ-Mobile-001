package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.CancellationException

/** Copies an authenticated photo range into the owning group's editable artboard mask. */
internal object ProGroupMaskPhotoRange {
    private const val TILE_EDGE = 128

    class Declined(message: String) : IllegalArgumentException(message)

    fun sources(document: ProDocument, groupId: String): List<ProLayer> {
        val tree = document.layerTree ?: return emptyList()
        val group = tree.node(groupId) as? ProLayerNode.Group ?: return emptyList()
        if (!tree.canEdit(groupId) || group.compositing != ProGroupCompositing.ISOLATED ||
            group.mask?.selection != null || group.mask?.pixelBase != null) return emptyList()

        val photos = mutableListOf<ProLayer>()
        fun visit(nodes: List<ProLayerNode>, inGroup: Boolean) {
            var visibleClipBase: String? = null
            for (node in nodes) {
                when (node) {
                    is ProLayerNode.Group -> {
                        val visible = node.visible && node.opacity > 0f
                        visibleClipBase = node.id.takeIf { visible && node.compositing == ProGroupCompositing.ISOLATED }
                        if (visible) visit(node.children, inGroup || node.id == groupId)
                    }
                    is ProLayerNode.Layer -> {
                        val layer = document.layers.getOrNull(document.indexOfLayerId(node.id))
                        if (node.clippingBase == null) {
                            visibleClipBase = node.id.takeIf { layer != null && layer.visible && layer.opacity > 0f }
                        } else if (node.clippingBase != visibleClipBase) {
                            continue
                        }
                        if (inGroup && layer != null && refinedMask(layer) != null) photos += layer
                    }
                }
            }
        }
        visit(tree.roots, false)
        return photos
    }

    private fun refinedMask(layer: ProLayer): ProPaintedMask? = layer.paintedMask?.takeIf {
        layer.kind == ProLayerKind.IMAGE && layer.visible && layer.opacity > 0f &&
            it.layerId == layer.layerId && it.placementId == layer.nativePlacementId &&
            it.source.size == layer.sourceSize && it.colorRangeRefinement != null && it.isLinkedToPhoto
    }

    fun prepare(
        context: Context, document: ProDocument, groupId: String, photoId: String,
        checkActive: () -> Unit
    ): ProGroupMask {
        checkActive()
        val photo = sources(document, groupId).singleOrNull { it.layerId == photoId }
            ?: throw Declined("Choose a visible photo in this group with a linked refined Color range.")
        val source = requireNotNull(refinedMask(photo))
        val tree = requireNotNull(document.layerTree)
        val entry = tree.node(groupId) as ProLayerNode.Group
        val canvas = ProMath.intendedCanvasSize(document)
        val mask = entry.mask ?: ProGroupMask(UUID.randomUUID().toString(), groupId, canvas)
        val photoProjection = ProPaintedMaskProjection(photo, canvas.width, canvas.height, source.source.size)
        val projection = source.attachment?.resolve(photo)?.let { pose ->
            ProPaintedMaskProjection(photo, canvas.width, canvas.height, source.source.size, pose)
        } ?: photoProjection
        val bounds = projection.canvasBounds()
        if (!bounds.intersect(photoProjection.canvasBounds())) {
            throw Declined("The linked range does not overlap the photo on the canvas.")
        }

        val scaleX = mask.artboard.width.toDouble() / canvas.width
        val scaleY = mask.artboard.height.toDouble() / canvas.height
        val left = floor(bounds.left * scaleX).toInt()
        val top = floor(bounds.top * scaleY).toInt()
        val right = ceil(bounds.right * scaleX).toInt().coerceAtMost(mask.artboard.width)
        val bottom = ceil(bounds.bottom * scaleY).toInt().coerceAtMost(mask.artboard.height)
        val size = ProPixelSize(right - left, bottom - top)
        val usedSamples = document.layers.sumOf { it.paintedMask?.importedPixelMask?.size?.pixelCount ?: 0L } +
            tree.groupMasks.sumOf { it.pixelBase?.plane?.size?.pixelCount ?: 0L }
        if (!ProImportedPixelMask.supports(size) ||
            usedSamples + size.pixelCount > ProImportedPixelMask.MAX_DOCUMENT_SAMPLES) {
            throw Declined("The projected range exceeds this project's group mask pixel limits.")
        }

        val verified = try {
            ProMaskSource.open(context, Uri.parse(photo.uri), 1, 1, source.source, checkActive)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw Declined("The original photo could not be verified. The group mask was kept.")
        }
        verified.bitmap.recycle()
        checkActive()
        // Sample the refined base at the destination mask's own pixel centers.
        val refined = requireNotNull(ProPaintedMaskRaster.resolveColorRange(source, checkActive))
        val coverage = ByteArray(size.pixelCount.toInt())
        val samples = IntArray(minOf(size.width, TILE_EDGE) * minOf(size.height, TILE_EDGE))
        for (y in 0 until size.height step TILE_EDGE) {
            val height = minOf(TILE_EDGE, size.height - y)
            for (x in 0 until size.width step TILE_EDGE) {
                val width = minOf(TILE_EDGE, size.width - x)
                val region = projection.regionOnGrid(left + x, top + y, width, height, mask.artboard)
                refined.write(region, samples, checkActive)
                projection.clipCoverageToImage(region, mask.artboard, samples, checkActive)
                if (projection !== photoProjection) {
                    photoProjection.clipCoverageToImage(region, mask.artboard, samples, checkActive)
                }
                for (row in 0 until height) {
                    val start = (y + row) * size.width + x
                    for (column in 0 until width) coverage[start + column] = samples[row * width + column].toByte()
                }
            }
        }
        val next = mask.copy(pixelBase = ProGroupMaskPixelBase(left, top, ProImportedPixelMask(size, 0, coverage)))
        val updated = tree.groupMask(groupId, next)
            ?: throw Declined("This group cannot accept another mask edit.")
        ProStore.encode(document.withLayerTree(updated), checkActive)
        return next
    }
}

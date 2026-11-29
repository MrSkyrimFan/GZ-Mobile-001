package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import kotlin.math.roundToInt

/** Applies group opacity and mask to the change made by children on the live backdrop. */
internal object ProPassThroughGroupRaster {
    private const val TILE_WIDTH = 512
    private const val TILE_HEIGHT = 32

    private fun effectiveMask(group: ProLayerNode.Group): ProGroupMask? = group.mask?.takeIf {
        it.enabled && it.density != 0 && (it.inverted || it.selection != null || it.coverage.strokes.isNotEmpty())
    }

    fun needsBackdropCopy(group: ProLayerNode.Group): Boolean =
        group.opacity != 1f || effectiveMask(group) != null

    fun composite(
        destination: Bitmap, after: Bitmap, group: ProLayerNode.Group, checkActive: () -> Unit
    ) {
        val opacity = (group.opacity * 255).roundToInt()
        if (opacity == 0) return
        val width = destination.width
        val height = destination.height
        require(after.width == width && after.height == height && after !== destination)
        val sampler = effectiveMask(group)?.let {
            requireNotNull(it.samplerFor(group.id, ProPixelSize(width, height), checkActive))
        }
        val tileWidth = minOf(TILE_WIDTH, width)
        val tileHeight = minOf(TILE_HEIGHT, height)
        val beforePixels = IntArray(tileWidth * tileHeight)
        val afterPixels = IntArray(beforePixels.size)
        val coverage = sampler?.let { ByteArray(beforePixels.size) }
        for (top in 0 until height step tileHeight) {
            val rows = minOf(height - top, tileHeight)
            for (left in 0 until width step tileWidth) {
                checkActive()
                val columns = minOf(width - left, tileWidth)
                val tile = ProSelectionTile(columns, rows, left, top)
                if (sampler != null && coverage != null) sampler.fill(tile, coverage, checkActive)
                destination.getPixels(beforePixels, 0, columns, left, top, columns, rows)
                after.getPixels(afterPixels, 0, columns, left, top, columns, rows)
                var changed = false
                for (i in 0 until tile.size) {
                    if ((i and 1023) == 0) checkActive()
                    val weight = if (coverage == null) opacity else (opacity * (coverage[i].toInt() and 255) + 127) / 255
                    val mixed = mix(beforePixels[i], afterPixels[i], weight)
                    if (mixed != beforePixels[i]) changed = true
                    beforePixels[i] = mixed
                }
                if (changed) destination.setPixels(beforePixels, 0, columns, left, top, columns, rows)
            }
        }
        checkActive()
    }

    /** Linear interpolation of the premultiplied endpoints, emitted as straight packed ARGB. */
    private fun mix(before: Int, after: Int, weight: Int): Int {
        if (weight == 0 || before == after) return before
        if (weight == 255) return after
        val originalAlphaWeight = (before ushr 24) * (255 - weight)
        val newAlphaWeight = (after ushr 24) * weight
        val sum = originalAlphaWeight + newAlphaWeight
        val alpha = (sum + 127) / 255
        if (alpha == 0) return 0
        fun channel(shift: Int): Int {
            val original = (before ushr shift) and 255
            val changed = (after ushr shift) and 255
            return (original * originalAlphaWeight + changed * newAlphaWeight + sum / 2) / sum
        }
        return (alpha shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}

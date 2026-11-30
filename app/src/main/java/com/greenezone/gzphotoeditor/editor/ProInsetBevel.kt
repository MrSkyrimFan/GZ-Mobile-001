package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import kotlin.math.roundToInt

enum class ProGroupBevelLight(val label: String, internal val x: Int, internal val y: Int) {
    UPPER_LEFT("Upper left", 1, 1),
    UPPER_RIGHT("Upper right", -1, 1),
    LOWER_LEFT("Lower left", 1, -1),
    LOWER_RIGHT("Lower right", -1, -1)
}

/** The verified Photo source and placement that own an ordered inset bevel. */
data class ProInsetBevel(val placementId: String, val source: ProMaskSourceRef) {
    init { require(placementId.isNotBlank() && placementId.length <= 80 && supportsSize(source.size)) }

    internal fun belongsTo(layer: ProLayer): Boolean =
        supports(layer) && layer.nativePlacementId == placementId && layer.sourceSize == source.size

    internal companion object {
        private const val MAX_SOURCE_PIXELS = 3_000_000L
        private const val MAX_SOURCE_EDGE = 8_192

        fun supportsSize(size: ProPixelSize): Boolean =
            size.pixelCount <= MAX_SOURCE_PIXELS && size.edge <= MAX_SOURCE_EDGE

        fun supports(layer: ProLayer): Boolean =
            layer.kind == ProLayerKind.IMAGE && layer.sourcePlacement?.valid() == true &&
                layer.sourceSize?.let(::supportsSize) == true

        fun widthFraction(amount: Float): Float = .015f + .065f * amount

        fun groupWidthFraction(amount: Float): Float = .0025f + .0100f * amount

        fun radius(width: Int, height: Int, amount: Float): Int =
            (minOf(width, height) * widthFraction(amount)).roundToInt().coerceAtLeast(1)
    }
}

/** Bounded alpha halo from cooked content before ordered effects and final owner masking. */
internal class ProInsetBevelHalo(private val groupOutput: Boolean = false) {
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var haloLeft = 0
    private var haloTop = 0
    private var haloWidth = 0
    private var haloHeight = 0
    private var argb = IntArray(0)

    fun prepare(source: Bitmap, tile: ProEffectTile, widestAmount: Float, checkActive: () -> Unit) {
        checkActive()
        sourceWidth = source.width
        sourceHeight = source.height
        val radius = radius(widestAmount)
        haloLeft = (tile.left - radius).coerceAtLeast(0)
        haloTop = (tile.top - radius).coerceAtLeast(0)
        haloWidth = minOf(sourceWidth, tile.left + tile.width + radius) - haloLeft
        haloHeight = minOf(sourceHeight, tile.top + tile.height + radius) - haloTop
        val count = haloWidth.toLong() * haloHeight
        require(count in 1L..MAX_HALO_PIXELS)
        if (argb.size < count) argb = IntArray(count.toInt())
        source.getPixels(argb, 0, haloWidth, haloLeft, haloTop, haloWidth, haloHeight)
        checkActive()
    }

    fun radius(amount: Float): Int = if (groupOutput) {
        (minOf(sourceWidth, sourceHeight) * ProInsetBevel.groupWidthFraction(amount)).roundToInt().coerceAtLeast(1)
    } else ProInsetBevel.radius(sourceWidth, sourceHeight, amount)

    fun shade(pixel: Int, x: Int, y: Int, radius: Int, light: ProGroupBevelLight): Int {
        if (pixel ushr 24 == 0) return pixel
        var difference = 0
        for (step in 1..4) {
            val offset = (radius * step + 3) / 4
            val dx = offset * light.x
            val dy = offset * light.y
            difference += alpha(x + dx, y + dy) - alpha(x - dx, y - dy)
        }
        if (difference == 0) return pixel
        val gain = .35 * difference / (4 * 255)
        fun channel(shift: Int): Int {
            val value = (pixel ushr shift) and 255
            val extent = if (gain > 0.0) 255 - value else value
            return (value + extent * gain).roundToInt() shl shift
        }
        return (pixel and -0x1000000) or channel(16) or channel(8) or channel(0)
    }

    private fun alpha(x: Int, y: Int): Int {
        if (x !in 0 until sourceWidth || y !in 0 until sourceHeight) return 0
        val col = x - haloLeft
        val row = y - haloTop
        check(col in 0 until haloWidth && row in 0 until haloHeight)
        return argb[row * haloWidth + col] ushr 24
    }

    companion object {
        // Photo: 3 MP and up to 8%. Group: at most 1.25% under the 24 MP output ceiling.
        private const val MAX_HALO_PIXELS = 400_000L
    }
}


internal fun readSpatialEffectSource(
    context: Context, layer: ProLayer, expected: ProMaskSourceRef?, checkActive: () -> Unit
): ProMaskSourceRef {
    val opened = ProMaskSource.open(context, Uri.parse(layer.uri), 1, 1, expected, checkActive)
    try {
        require(opened.source.size == layer.sourceSize)
        return opened.source
    } finally {
        opened.bitmap.recycle()
    }
}

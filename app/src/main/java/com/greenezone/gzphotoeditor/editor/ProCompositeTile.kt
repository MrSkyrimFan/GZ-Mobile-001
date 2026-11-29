package com.greenezone.gzphotoeditor.editor

/** A bounded tile of premultiplied linear RGB, with straight coverage in alpha. */
internal class ProCompositeTile(val width: Int, val height: Int) {
    init { require(width in 1..MAX_EDGE && height in 1..MAX_EDGE) }
    val size = width * height
    private val samples = FloatArray(size * 4)

    fun set(index: Int, red: Float, green: Float, blue: Float, alpha: Float) {
        require(index in 0 until size && alpha in 0f..1f)
        require(red.isFinite() && green.isFinite() && blue.isFinite())
        val offset = index * 4
        samples[offset] = red * alpha
        samples[offset + 1] = green * alpha
        samples[offset + 2] = blue * alpha
        samples[offset + 3] = alpha
    }

    internal fun copy(): ProCompositeTile =
        ProCompositeTile(width, height).also { samples.copyInto(it.samples) }

    fun premultiplied(index: Int): FloatArray {
        require(index in 0 until size)
        return samples.copyOfRange(index * 4, index * 4 + 4)
    }

    internal fun composite(
        source: ProCompositeTile, opacity: Float, coverage: FloatArray?,
        blend: ProTileBlend, checkActive: () -> Unit, preserveCoverage: Boolean = false
    ) {
        require(source.width == width && source.height == height)
        require(opacity in 0f..1f && (coverage == null || coverage.size == size))
        for (index in 0 until size) {
            if (index % width == 0) checkActive()
            val offset = index * 4
            val mask = coverage?.get(index) ?: 1f
            require(mask in 0f..1f)
            val amount = opacity * mask
            val sourceAlpha = source.samples[offset + 3] * amount
            val destinationAlpha = samples[offset + 3]
            val remaining = 1f - sourceAlpha
            for (channel in 0..2) {
                val top = source.samples[offset + channel] * amount
                val bottom = samples[offset + channel]
                val overlap = when (blend) {
                    ProTileBlend.NORMAL -> top * destinationAlpha
                    ProTileBlend.MULTIPLY -> top * bottom
                }
                samples[offset + channel] = bottom * remaining + overlap +
                    if (preserveCoverage) 0f else top * (1f - destinationAlpha)
            }
            if (!preserveCoverage) samples[offset + 3] = sourceAlpha + destinationAlpha * remaining
        }
    }

    companion object { const val MAX_EDGE = 128 }
}

internal enum class ProTileBlend { NORMAL, MULTIPLY }

internal data class ProTileStyle(
    val opacity: Float = 1f,
    val coverage: FloatArray? = null,
    val blend: ProTileBlend = ProTileBlend.NORMAL
)

/** Reference renderer for isolated groups and clipping runs that preserve base coverage. */
internal object ProGroupTileCompositor {
    fun composite(
        tree: ProLayerTree,
        backdrop: ProCompositeTile,
        style: (String) -> ProTileStyle,
        checkActive: () -> Unit = {},
        paint: (String, ProCompositeTile) -> Unit
    ): ProCompositeTile {
        val result = backdrop.copy()
        fun render(nodes: List<ProLayerNode>, destination: ProCompositeTile) {
            var position = 0
            while (position < nodes.size) {
                checkActive()
                val node = nodes[position++]
                val contribution = ProCompositeTile(result.width, result.height)
                val groupOpacity = when (node) {
                    is ProLayerNode.Layer -> {
                        paint(node.id, contribution)
                        1f
                    }
                    is ProLayerNode.Group -> {
                        render(node.children, contribution)
                        node.opacity
                    }
                }
                while (true) {
                    val clipped = nodes.getOrNull(position) as? ProLayerNode.Layer ?: break
                    if (clipped.clippingBase != node.id) break
                    position++
                    checkActive()
                    val overlay = ProCompositeTile(result.width, result.height)
                    paint(clipped.id, overlay)
                    val settings = style(clipped.id)
                    contribution.composite(overlay, settings.opacity, settings.coverage, settings.blend,
                        checkActive, preserveCoverage = true)
                }
                val settings = style(node.id)
                destination.composite(contribution, settings.opacity * groupOpacity, settings.coverage,
                    settings.blend, checkActive)
            }
        }
        render(tree.roots, result)
        return result
    }
}

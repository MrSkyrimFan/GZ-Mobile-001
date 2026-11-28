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

    internal fun sourceOver(
        source: ProCompositeTile, opacity: Float, coverage: FloatArray?, clip: FloatArray?,
        blend: ProTileBlend, checkActive: () -> Unit
    ) {
        require(source.width == width && source.height == height)
        require(opacity in 0f..1f && (coverage == null || coverage.size == size))
        for (index in 0 until size) {
            if (index % width == 0) checkActive()
            val offset = index * 4
            val mask = coverage?.get(index) ?: 1f
            require(mask in 0f..1f)
            val amount = opacity * mask * (clip?.get(index) ?: 1f)
            val sourceAlpha = source.samples[offset + 3] * amount
            val destinationAlpha = samples[offset + 3]
            val remaining = 1f - sourceAlpha
            for (channel in 0..2) {
                val top = source.samples[offset + channel] * amount
                val bottom = samples[offset + channel]
                samples[offset + channel] = when (blend) {
                    ProTileBlend.NORMAL -> top + bottom * remaining
                    ProTileBlend.MULTIPLY -> top * (1f - destinationAlpha) + bottom * remaining + top * bottom
                }
            }
            samples[offset + 3] = sourceAlpha + destinationAlpha * remaining
        }
    }

    internal fun alpha(opacity: Float, coverage: FloatArray?): FloatArray =
        FloatArray(size) { index -> samples[index * 4 + 3] * opacity * (coverage?.get(index) ?: 1f) }

    companion object { const val MAX_EDGE = 128 }
}

internal enum class ProTileBlend { NORMAL, MULTIPLY }

internal data class ProTileStyle(
    val opacity: Float = 1f,
    val coverage: FloatArray? = null,
    val blend: ProTileBlend = ProTileBlend.NORMAL
)

/** Reference renderer for isolated groups. Each level retains only one clipping-base alpha tile. */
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
            var clippingBase: FloatArray? = null
            nodes.forEach { node ->
                checkActive()
                val contribution = ProCompositeTile(result.width, result.height)
                when (node) {
                    is ProLayerNode.Layer -> paint(node.id, contribution)
                    is ProLayerNode.Group -> render(node.children, contribution)
                }
                val settings = style(node.id)
                val isClipped = node is ProLayerNode.Layer && node.clippingBase != null
                val clip = if (isClipped) requireNotNull(clippingBase) else null
                destination.sourceOver(contribution, settings.opacity, settings.coverage, clip, settings.blend, checkActive)
                if (!isClipped) clippingBase = contribution.alpha(settings.opacity, settings.coverage)
            }
        }
        render(tree.roots, result)
        return result
    }
}

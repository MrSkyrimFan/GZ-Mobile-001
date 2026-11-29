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

    /** Keeps the original backdrop where coverage is zero and otherwise mixes its premultiplied change. */
    internal fun mixBackdropChange(
        after: ProCompositeTile, opacity: Float, coverage: FloatArray?, checkActive: () -> Unit
    ) {
        require(after !== this && after.width == width && after.height == height)
        require(opacity in 0f..1f && (coverage == null || coverage.size == size))
        for (index in 0 until size) {
            if (index % width == 0) checkActive()
            val mask = coverage?.get(index) ?: 1f
            require(mask in 0f..1f)
            val weight = opacity * mask
            if (weight == 0f) continue
            val start = index * 4
            for (component in start until start + 4) {
                val before = samples[component]
                samples[component] = if (weight == 1f) after.samples[component]
                    else before * (1f - weight) + after.samples[component] * weight
            }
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

/** Linear reference for isolated groups, pass-through groups and alpha-preserving clipping. */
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
                if (node is ProLayerNode.Group && !node.visible) {
                    while ((nodes.getOrNull(position) as? ProLayerNode.Layer)?.clippingBase == node.id) position++
                    continue
                }
                if (node is ProLayerNode.Group && node.compositing == ProGroupCompositing.PASS_THROUGH) {
                    val settings = style(node.id)
                    require(settings.blend == ProTileBlend.NORMAL && settings.opacity in 0f..1f)
                    val opacity = settings.opacity * node.opacity
                    if (opacity == 1f && settings.coverage == null) {
                        render(node.children, destination)
                    } else if (opacity != 0f) {
                        val after = destination.copy()
                        render(node.children, after)
                        destination.mixBackdropChange(after, opacity, settings.coverage, checkActive)
                    }
                    continue
                }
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

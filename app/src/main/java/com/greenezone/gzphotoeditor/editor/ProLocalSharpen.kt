package com.greenezone.gzphotoeditor.editor

/** A native source shared by both sides of one owned spatial local adjustment comparison. */
internal data class ProLocalSharpenComparison private constructor(
    val layerId: String, val placementId: String, val uri: String, val source: ProMaskSourceRef
) {
    fun sourceFor(layer: ProLayer): ProMaskSourceRef? {
        if (layer.kind != ProLayerKind.IMAGE || layer.layerId != layerId ||
            layer.nativePlacementId != placementId || layer.uri != uri || layer.sourceSize != source.size) return null
        val bound = layer.boundPhotoSource()
        return source.takeIf { bound == null || bound == it }
    }

    companion object {
        fun capture(before: ProLayer, after: ProLayer): ProLocalSharpenComparison? {
            val record = before.localTone?.takeIf { it.hasSpatialStroke }
                ?: after.localTone?.takeIf { it.hasSpatialStroke } ?: return null
            return ProLocalSharpenComparison(record.layerId, record.placementId, before.uri, record.source)
                .takeIf { it.sourceFor(before) != null && it.sourceFor(after) != null }
        }
    }
}

/**
 * Local blur or detail from the immutable basis after repair and before the ordered tone strokes.
 * The caller supplies one real native halo row on either side of the output tile where it exists.
 */
internal fun localSpatialTonePixel(
    current: Int, source: IntArray, width: Int, haloRows: Int, x: Int, y: Int,
    strength: Int, coverage: Int, blur: Boolean = false
): Int {
    if (coverage == 0 || current ushr 24 == 0) return current
    val center = source[y * width + x]
    var weightSum = 0
    var red = 0
    var green = 0
    var blue = 0
    for (dy in -1..1) {
        val row = (y + dy).coerceIn(0, haloRows - 1) * width
        val wy = if (dy == 0) 2 else 1
        for (dx in -1..1) {
            val sample = source[row + (x + dx).coerceIn(0, width - 1)]
            val weight = wy * (if (dx == 0) 2 else 1) * (sample ushr 24)
            weightSum += weight
            red += weight * ((sample ushr 16) and 255)
            green += weight * ((sample ushr 8) and 255)
            blue += weight * (sample and 255)
        }
    }
    if (weightSum == 0) return current
    val denominator = weightSum * 100L * 255
    val amount = strength * coverage.toLong()
    fun channel(shift: Int, weightedSum: Int): Int {
        val value = (current ushr shift) and 255
        val targetDelta = if (blur) weightedSum - value * weightSum
            else ((center ushr shift) and 255) * weightSum - weightedSum
        val numerator = targetDelta * amount
        val signedRound = if (numerator < 0) (numerator - denominator / 2) / denominator
            else (numerator + denominator / 2) / denominator
        return (value + signedRound.toInt()).coerceIn(0, 255) shl shift
    }
    return (current and -0x1000000) or channel(16, red) or channel(8, green) or channel(0, blue)
}

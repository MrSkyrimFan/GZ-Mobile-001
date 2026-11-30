package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/** A dab center uses the same source-short-edge units as the photo mask coverage sampler. */
internal data class ProMaskPressureDab(val x: Double, val y: Double, val pressure: Double)

/** Optional pressure affects one gesture's maximum strength, independently of pointer packet density. */
internal class ProMaskPressureReplay private constructor(
    dabs: List<ProMaskPressureDab>,
    val radius: Double,
    hardness: Double,
    private val dabStrength: Double
) {
    val dabs: List<ProMaskPressureDab> = Collections.unmodifiableList(dabs)
    private val inner = radius * hardness
    private val innerSquared = inner * inner
    private val radiusSquared = radius * radius

    fun influence(dab: ProMaskPressureDab, distanceSquared: Double): Double = when {
        distanceSquared <= innerSquared -> dabStrength * dab.pressure
        distanceSquared >= radiusSquared -> 0.0
        else -> dabStrength * dab.pressure * (radius - sqrt(distanceSquared)) / (radius - inner)
    }

    companion object {
        const val MAX_DABS = 8_192
        const val MAX_DOCUMENT_DABS = 32_768

        /** Reserve the regular lattice and at most one retained peak per interior source sample. */
        fun reserve(points: List<ProMaskPoint>, radius: Float, source: ProPixelSize): Int {
            val shortEdge = minOf(source.width, source.height).toDouble()
            val scaleX = source.width / shortEdge
            val scaleY = source.height / shortEdge
            var length = 0.0
            for (index in 1 until points.size) {
                val a = points[index - 1]
                val b = points[index]
                length += hypot((b.x.toDouble() - a.x) * scaleX, (b.y.toDouble() - a.y) * scaleY)
            }
            val reserved = ceil(length / (radius.toDouble() / 2.0)) + maxOf(2, points.size)
            return reserved.toInt().coerceAtMost(MAX_DABS + 1)
        }

        /**
         * Continuous strokes without reduced pressure keep their existing geometry.
         * Flow and pressure use the same temporary, source-space dab lattice.
         */
        fun prepare(
            stroke: ProMaskStroke,
            pressure: IntArray?,
            source: ProPixelSize,
            checkActive: () -> Unit = {}
        ): ProMaskPressureReplay? {
            if (stroke.flowPercent == null && pressure == null) return null
            checkActive()
            require(pressure == null || (pressure.size == stroke.points.size && pressure.all { it in 0..255 }))
            if (stroke.flowPercent == null && pressure?.all { it == 255 } == true) return null
            val shortEdge = minOf(source.width, source.height)
            val scaleX = source.width.toDouble() / shortEdge
            val scaleY = source.height.toDouble() / shortEdge
            val radius = stroke.radius.toDouble()
            val path = ArrayList<ProMaskPressureDab>(stroke.points.size)
            val stationaryPeaks = mutableSetOf<Int>()
            for ((index, point) in stroke.points.withIndex()) {
                checkActive()
                val next = ProMaskPressureDab(point.x * scaleX, point.y * scaleY, (pressure?.get(index) ?: 255) / 255.0)
                val last = path.lastOrNull()
                if (last != null && last.x == next.x && last.y == next.y) {
                    if (next.pressure != last.pressure) stationaryPeaks += path.lastIndex
                    if (next.pressure > last.pressure) path[path.lastIndex] = next
                } else path += next
            }
            val dabs = ArrayList<ProMaskPressureDab>()
            fun append(dab: ProMaskPressureDab) {
                require(dabs.size < MAX_DABS) { "The pressured mask stroke exceeds the source-space dab limit." }
                dabs += dab
            }
            val pitch = radius / 2.0
            append(path.first())
            var traveled = 0.0
            var nextIndex = 1
            for (index in 1 until path.size) {
                checkActive()
                val first = path[index - 1]
                val last = path[index]
                val length = hypot(last.x - first.x, last.y - first.y)
                val end = traveled + length
                require(end / pitch <= MAX_DABS.toDouble()) {
                    "The pressured mask stroke exceeds the source-space dab limit."
                }
                while (nextIndex * pitch <= end) {
                    checkActive()
                    val fraction = ((nextIndex * pitch - traveled) / length).coerceIn(0.0, 1.0)
                    val dab = if (fraction == 1.0) last else ProMaskPressureDab(
                        first.x + (last.x - first.x) * fraction,
                        first.y + (last.y - first.y) * fraction,
                        first.pressure + (last.pressure - first.pressure) * fraction
                    )
                    append(dab)
                    nextIndex++
                }
                if (index < path.lastIndex && dabs.last() != last) {
                    val localPeak = first.pressure < last.pressure && path[index + 1].pressure <= last.pressure
                    if (index in stationaryPeaks || localPeak) append(last)
                }
                traveled = end
            }
            if (dabs.last() != path.last()) append(path.last())
            checkActive()
            val dabStrength = (stroke.flowPercent ?: stroke.opacityPercent) / 100.0
            return ProMaskPressureReplay(dabs, radius, stroke.hardness.toDouble(), dabStrength)
        }
    }
}

package com.greenezone.gzphotoeditor.editor

import kotlin.math.hypot
import kotlin.math.roundToInt

data class ProBrushSettings(
    val flow: Float = .65f,
    val hardness: Float = .75f,
    val spacing: Float = .22f,
    val stabilization: Float = 0f,
    val pressure: Boolean = false,
    val tip: ProBrushTip = ProBrushTip.SMOOTH
) {
    init {
        require(flow in .05f..1f && hardness in 0f..1f &&
            spacing in .08f..1f && stabilization in 0f..0.85f)
    }
}

data class ProBrushDynamics(
    val settings: ProBrushSettings,
    val pressures: List<Int>,
    val tilts: List<Int> = emptyList()
) {
    val hasStylusTilt get() = tilts.isNotEmpty()
    init {
        require(pressures.size in 1..ProStrokeSampling.MAX_POINTS && pressures.all { it in 0..255 })
        require(settings.pressure || pressures.all { it == 255 })
        require(tilts.isEmpty() || tilts.size == pressures.size &&
            tilts.any { it != ProStylusTilt.NEUTRAL } && tilts.all(ProStylusTilt::isValid))
    }

    companion object {
        internal const val MAX_DOCUMENT_SAMPLES = 20_000
        internal fun pressureByte(settings: ProBrushSettings, pressure: Float): Int =
            if (settings.pressure && pressure.isFinite()) (pressure.coerceIn(0f, 1f) * 255f).roundToInt() else 255
    }
}

data class ProBrushStrokeDynamics(val index: Int, val dynamics: ProBrushDynamics) {
    init { require(index in 0 until CreativeRaster.MAX_INK) }
}

internal object ProBrushStampPlan {
    const val MAX_STAMPS = 4096

    fun fullPressureDiameter(thickness: Float, width: Int, height: Int): Double =
        thickness.coerceIn(.0015f, .16f) * minOf(width, height).toDouble()

    private data class Sample(val x: Double, val y: Double, val pressure: Double, val tilt: Int)

    /** Distances are in canvas pixels and scale with the artboard's short edge. */
    fun visit(
        stroke: InkStroke, record: ProBrushDynamics, width: Int, height: Int,
        checkActive: () -> Unit, stamp: (x: Float, y: Float, radius: Float, flow: Float) -> Unit
    ) {
        visitOriented(stroke, record, width, height, checkActive) { x, y, radius, flow, _, _ ->
            stamp(x, y, radius, flow)
        }
    }

    fun visitOriented(
        stroke: InkStroke, record: ProBrushDynamics, width: Int, height: Int,
        checkActive: () -> Unit,
        stamp: (x: Float, y: Float, radius: Float, flow: Float, angle: Float, minorScale: Float) -> Unit
    ) {
        val (settings, pressure, tilts) = record
        require(stroke.points.size == pressure.size)
        val radius = .5 * fullPressureDiameter(stroke.thickness, width, height)
        val points = ArrayList<Sample>(stroke.points.size)
        for ((index, raw) in stroke.points.withIndex()) {
            val x = raw.x.toDouble() * width
            val y = raw.y.toDouble() * height
            val previous = points.lastOrNull()
            val strength = if (previous == null || index == stroke.points.lastIndex) 0.0
                else settings.stabilization.toDouble()
            points += Sample(
                x + ((previous?.x ?: x) - x) * strength,
                y + ((previous?.y ?: y) - y) * strength,
                pressure[index] / 255.0,
                tilts.getOrElse(index) { ProStylusTilt.NEUTRAL }
            )
        }
        val distances = DoubleArray((points.size - 1).coerceAtLeast(0)) { index ->
            val first = points[index]
            val second = points[index + 1]
            hypot(second.x - first.x, second.y - first.y)
        }
        val total = distances.sum()
        // Increase spacing uniformly for exceptional long paths, keeping all bends and the endpoint.
        val interval = maxOf(radius * 2.0 * settings.spacing, total / (MAX_STAMPS - 2), .0001)
        fun emit(x: Double, y: Double, pressure: Double, leftTilt: Int, rightTilt: Int, fraction: Double) {
            val scale = .20 + .80 * pressure
            stamp(x.toFloat(), y.toFloat(), (radius * scale).toFloat(),
                (settings.flow * (.34 + .66 * pressure)).toFloat(),
                ProStylusTilt.angleDegrees(leftTilt, rightTilt, fraction),
                ProStylusTilt.minorScale(leftTilt, rightTilt, fraction))
        }
        checkActive()
        val first = points.first()
        emit(first.x, first.y, first.pressure, first.tilt, first.tilt, 0.0)
        if (total == 0.0) return
        var walked = 0.0
        var next = interval
        var emitted = 1
        for (index in distances.indices) {
            val step = distances[index]
            val left = points[index]
            val right = points[index + 1]
            val end = walked + step
            while (step > 0.0 && next <= end && next < total - 1e-6 && emitted < MAX_STAMPS - 1) {
                if (emitted % 32 == 0) checkActive()
                val fraction = ((next - walked) / step).coerceIn(0.0, 1.0)
                emit(left.x + (right.x - left.x) * fraction, left.y + (right.y - left.y) * fraction,
                    left.pressure + (right.pressure - left.pressure) * fraction, left.tilt, right.tilt, fraction)
                next += interval
                emitted++
            }
            walked = end
        }
        val tail = points.last()
        emit(tail.x, tail.y, tail.pressure, tail.tilt, tail.tilt, 0.0)
    }
}

package com.greenezone.gzphotoeditor.editor

import java.math.BigDecimal

internal enum class ProAdvancedTransformValue(
    val label: String, val tag: String, private val range: ClosedFloatingPointRange<Double>
) {
    SCALE_X("Scale X", "scale-x", ProPrecisionProjection.MIN_AXIS_FACTOR..ProPrecisionProjection.MAX_AXIS_FACTOR),
    SCALE_Y("Scale Y", "scale-y", ProPrecisionProjection.MIN_AXIS_FACTOR..ProPrecisionProjection.MAX_AXIS_FACTOR),
    SKEW_X("Skew X", "skew-x", -ProLayerPrecision.MAX_SKEW..ProLayerPrecision.MAX_SKEW),
    SKEW_Y("Skew Y", "skew-y", -ProLayerPrecision.MAX_SKEW..ProLayerPrecision.MAX_SKEW),
    PIVOT_X("Pivot X", "pivot-x", 0.0..1.0),
    PIVOT_Y("Pivot Y", "pivot-y", 0.0..1.0),
    PERSPECTIVE_X("Perspective X", "perspective-x",
        -ProLayerPrecision.MAX_VECTOR_PERSPECTIVE..ProLayerPrecision.MAX_VECTOR_PERSPECTIVE),
    PERSPECTIVE_Y("Perspective Y", "perspective-y",
        -ProLayerPrecision.MAX_VECTOR_PERSPECTIVE..ProLayerPrecision.MAX_VECTOR_PERSPECTIVE);

    val allowsNegative: Boolean get() = range.start < 0.0
    val isPerspective: Boolean get() = this == PERSPECTIVE_X || this == PERSPECTIVE_Y
    private val exactMin = BigDecimal.valueOf(range.start)
    private val exactMax = BigDecimal.valueOf(range.endInclusive)
    val rangeLabel: String get() = "${percent(range.start)}% to ${percent(range.endInclusive)}%"

    fun parsePercent(raw: String): Double? {
        val trimmed = raw.trim()
        if (!decimal.matches(trimmed)) return null
        val coefficient = trimmed.replace(',', '.').toBigDecimalOrNull()?.movePointLeft(2) ?: return null
        // Check the author's decimal before narrowing to a representable Double.
        if (coefficient < exactMin || coefficient > exactMax) return null
        return coefficient.toDouble()
    }

    fun currentPercent(pose: ProPrecisionTransform): String = percent(when (this) {
        SCALE_X -> pose.scaleX
        SCALE_Y -> pose.scaleY
        SKEW_X -> pose.skewX
        SKEW_Y -> pose.skewY
        PIVOT_X -> pose.pivotX
        PIVOT_Y -> pose.pivotY
        PERSPECTIVE_X -> pose.perspectiveX
        PERSPECTIVE_Y -> pose.perspectiveY
    })

    fun update(pose: ProPrecisionTransform, coefficient: Double): ProPrecisionTransform {
        require(coefficient in range)
        return when (this) {
            SCALE_X -> pose.copy(scaleX = coefficient)
            SCALE_Y -> pose.copy(scaleY = coefficient)
            SKEW_X -> pose.copy(skewX = coefficient)
            SKEW_Y -> pose.copy(skewY = coefficient)
            PIVOT_X -> pose.copy(pivotX = coefficient)
            PIVOT_Y -> pose.copy(pivotY = coefficient)
            PERSPECTIVE_X -> pose.copy(perspectiveX = coefficient)
            PERSPECTIVE_Y -> pose.copy(perspectiveY = coefficient)
        }
    }

    companion object {
        private val decimal = Regex("[+-]?(?:[0-9]{1,4}(?:[.,][0-9]{1,18})?|[.,][0-9]{1,18})")

        private fun percent(value: Double): String =
            BigDecimal.valueOf(value).movePointRight(2).stripTrailingZeros().toPlainString()
    }
}

package com.greenezone.gzphotoeditor.ui

import android.view.MotionEvent
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import com.greenezone.gzphotoeditor.editor.ProStylusTilt
import kotlin.math.roundToInt

internal data class ProBrushInput(
    val pressure: Float, val tilt: Int = ProStylusTilt.NEUTRAL, val maskPenPressure: Int? = null
)

internal fun proMaskPenPressure(pressure: Float, pen: Boolean): Int? =
    if (pen && pressure.isFinite() && pressure >= 0f) (pressure.coerceAtMost(1f) * 255f).roundToInt() else null

internal fun PointerInputChange.proBrushInput(event: PointerEvent, captureTilt: Boolean): ProBrushInput {
    val pen = type == PointerType.Stylus || type == PointerType.Eraser
    val normalized = if (pen && pressure.isFinite() && pressure > 0f) pressure.coerceIn(0f, 1f) else 1f
    val maskPressure = proMaskPenPressure(pressure, pen)
    if (!pen || !captureTilt || event.changes.size != 1) return ProBrushInput(normalized, maskPenPressure = maskPressure)
    val motion = event.motionEvent ?: return ProBrushInput(normalized, maskPenPressure = maskPressure)
    // The composed pointer ID is not the Android pointer ID. Match only the sole native pointer.
    val tool = if (type == PointerType.Eraser) MotionEvent.TOOL_TYPE_ERASER else MotionEvent.TOOL_TYPE_STYLUS
    val device = motion.device ?: return ProBrushInput(normalized, maskPenPressure = maskPressure)
    val tilt = proPenTilt(motion, tool) { axis ->
        val range = device.getMotionRange(axis, motion.source)
        range != null && range.min.isFinite() && range.max.isFinite() && range.max > range.min
    }
    return ProBrushInput(normalized, tilt, maskPressure)
}

/** Samples transient Android metadata within the existing Compose gesture. */
internal fun proPenTilt(event: MotionEvent, expectedTool: Int, supports: (Int) -> Boolean): Int {
    if (expectedTool != MotionEvent.TOOL_TYPE_STYLUS && expectedTool != MotionEvent.TOOL_TYPE_ERASER ||
        event.pointerCount != 1 || event.getToolType(0) != expectedTool ||
        event.actionMasked != MotionEvent.ACTION_DOWN && event.actionMasked != MotionEvent.ACTION_MOVE ||
        !supports(MotionEvent.AXIS_TILT) || !supports(MotionEvent.AXIS_ORIENTATION)
    ) return ProStylusTilt.NEUTRAL
    return ProStylusTilt.fromAndroid(event.getAxisValue(MotionEvent.AXIS_TILT, 0), event.getOrientation(0))
}

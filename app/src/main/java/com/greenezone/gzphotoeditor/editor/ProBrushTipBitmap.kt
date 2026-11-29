package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap

internal object ProBrushTipBitmap {
    fun create(
        tip: ProBrushTip,
        hardness: Float,
        color: Int,
        flowByte: Int = 255,
        opacityByte: Int = 255,
        checkActive: () -> Unit = {}
    ): Bitmap {
        require(flowByte in 0..255 && opacityByte in 0..255)
        val side = ProBrushTipCoverage.SIDE
        val rgb = color and 0x00ffffff
        val pixels = IntArray(side * side)
        for (y in 0 until side) {
            checkActive()
            for (x in 0 until side) {
                val mask = ProBrushTipCoverage.alpha(tip, x, y, hardness)
                val stamp = (mask * flowByte + 127) / 255
                val alpha = (stamp * opacityByte + 127) / 255
                pixels[y * side + x] = (alpha shl 24) or rgb
            }
        }
        return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    }
}

package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class GifFixedColorsTest {
    @Test fun orderedStableColorsUseTheSameSixLevelsAcrossARealPattern() {
        val options = GifEncodingPalette(GifPaletteStyle.STABLE_RGB, orderedDither = true)
        val colors = IntArray(256)
        GifFixedColors.populate(options.style, colors)
        val pattern = (0 until 16).map { colors[GifFixedColors.index(0xff808080.toInt(), it, 4, options)] }
        assertEquals(0x999999, pattern[0])
        assertEquals(0x666666, pattern[1])
        assertEquals(8, pattern.count { it == 0x999999 })
        assertEquals(8, pattern.count { it == 0x666666 })
        assertEquals(pattern[0], colors[GifFixedColors.index(0xff808080.toInt(), 16, 4, options)])
    }

    @Test fun fixedPalettesReserveTransparencyAndProtectBlackAndWhite() {
        for (style in listOf(GifPaletteStyle.STABLE_RGB, GifPaletteStyle.GRAYSCALE)) {
            val options = GifEncodingPalette(style)
            val colors = IntArray(256)
            GifFixedColors.populate(style, colors)
            val black = GifFixedColors.index(0xff000000.toInt(), 0, 1, options)
            val white = GifFixedColors.index(0xffffffff.toInt(), 0, 1, options)
            assertEquals(1, black)
            assertEquals(0x000000, colors[black])
            assertEquals(0xffffff, colors[white])
        }
    }
}

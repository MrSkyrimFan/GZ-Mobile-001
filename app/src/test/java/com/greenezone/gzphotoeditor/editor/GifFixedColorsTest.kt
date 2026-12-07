package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun denseAdaptiveSharedColorsKeepOneTableAndReserveTransparency() {
        val width = 20
        val pixels = IntArray(width * width) { index ->
            val red = (index % width) * 12 + 3
            val green = (index / width) * 12 + 5
            0xff000064.toInt() or (red shl 16) or (green shl 8)
        }
        val palette = GifPalette(width, cancel = null, reserveTransparency = false,
            options = GifEncodingPalette(sharedTable = true))
        val frame = GifFramePixels.BorrowedArgb(width, width, pixels)
        palette.sample(frame)
        palette.finishShared()
        val table = palette.colors.copyOf()
        val indices = ByteArray(pixels.size)
        palette.index(frame, indices)
        assertEquals(0, table[0])
        for ((index, indexByte) in indices.withIndex()) {
            val colorIndex = indexByte.toInt() and 255
            assertTrue(colorIndex in 1..255)
            val source = pixels[index]
            val color = table[colorIndex]
            for (shift in listOf(0, 8, 16)) {
                val error = ((color ushr shift) and 255) - ((source ushr shift) and 255)
                assertTrue(kotlin.math.abs(error) <= 18)
            }
        }
        palette.index(GifFramePixels.BorrowedArgb(width, width, pixels.reversedArray()), indices)
        assertArrayEquals(table, palette.colors)
    }

    @Test fun unsampledOpaqueRedStaysRedWhenSamplesContainNoOpaquePixels() {
        val palette = GifPalette(1, cancel = null, reserveTransparency = false,
            options = GifEncodingPalette(sharedTable = true))
        palette.finishShared()
        val sample = GifFramePixels.BorrowedArgb(1, 1, intArrayOf(0xffff0000.toInt()))
        val indices = ByteArray(1)
        palette.index(sample, indices)
        assertEquals(0, palette.colors[0])
        assertEquals(0xff0000, palette.colors[indices[0].toInt() and 255])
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

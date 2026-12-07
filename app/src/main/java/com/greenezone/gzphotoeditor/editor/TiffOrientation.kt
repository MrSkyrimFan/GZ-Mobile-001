package com.greenezone.gzphotoeditor.editor

/** TIFF tag 274 maps each displayed row to a line in the stored raster. */
internal class TiffOrientation(val storedWidth: Int, private val storedHeight: Int, private val value: Int) {
    init {
        require(value in 1..8)
    }

    private val transposed = value in 5..8
    val width = if (transposed) storedHeight else storedWidth
    val height = if (transposed) storedWidth else storedHeight
    val stepX = if (transposed) 0 else if (value in 2..3) -1 else 1
    val stepY = if (!transposed) 0 else if (value in 6..7) -1 else 1

    fun firstX(row: Int): Int = when (value) {
        2, 3 -> storedWidth - 1
        5, 6 -> row
        7, 8 -> storedWidth - 1 - row
        else -> 0
    }

    fun firstY(row: Int): Int = when (value) {
        3, 4 -> storedHeight - 1 - row
        5, 8 -> 0
        6, 7 -> storedHeight - 1
        else -> row
    }
}

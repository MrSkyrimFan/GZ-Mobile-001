package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProLiquifyRaster
import com.greenezone.gzphotoeditor.editor.ProLiquifyRecord
import com.greenezone.gzphotoeditor.editor.ProLiquifyStroke
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProLiquifyAlphaTest {
    @Test fun pushRepositionsTranslucentRedWithoutIntroducingDarkFringes() {
        val edge = 64
        val size = ProPixelSize(edge, edge)
        val record = ProLiquifyRecord("64000000-0000-4000-8000-000000000001", "source-position",
            ProMaskSourceRef("2".repeat(64), 512L, size), listOf(ProLiquifyStroke(
                "64000000-0000-4000-8000-000000000002", .14f, 100,
                listOf(ProMaskPoint(.42f, .50f), ProMaskPoint(.68f, .50f))
            )))
        val red = Color.argb(128, 255, 0, 0)
        val pixels = IntArray(edge * edge) { index -> if (index % edge < edge / 2) red else Color.TRANSPARENT }
        val source = Bitmap.createBitmap(pixels, edge, edge, Bitmap.Config.ARGB_8888)
        try {
            val warped = ProLiquifyRaster.render(source, record)
            try {
                assertEquals(red, warped.getPixel(37, 32))
                assertEquals(Color.TRANSPARENT, warped.getPixel(37, 6))
                assertEquals(red, warped.getPixel(4, 32))
                var partial = 0
                for (row in 0 until edge) for (column in 0 until edge) {
                    val pixel = warped.getPixel(column, row)
                    val alpha = Color.alpha(pixel)
                    assertTrue(alpha in 0..128)
                    if (alpha in 1..127) partial++
                    if (alpha > 0) {
                        assertEquals("red at ($column, $row)", 255, Color.red(pixel))
                        assertEquals(0, Color.green(pixel))
                        assertEquals(0, Color.blue(pixel))
                    }
                }
                assertTrue(partial > 0)
                val original = IntArray(pixels.size)
                source.getPixels(original, 0, edge, 0, 0, edge, edge)
                assertArrayEquals(pixels, original)
            } finally { warped.recycle() }
        } finally { source.recycle() }
    }
}

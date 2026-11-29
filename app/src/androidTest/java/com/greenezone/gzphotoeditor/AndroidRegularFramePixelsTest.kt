package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageRaster
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.RegularFrame
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularFramePixelsTest {
    @Test fun equalPixelWidthRoundCornersAndAlphaSurviveActualPng() {
        val frame = RegularFrame(0x80E53935.toInt(), opacity = .5f, width = .10f, inset = .05f, cornerRadius = .2f)
        for (scale in listOf(1, 2)) {
            val output = Bitmap.createBitmap(120 * scale, 80 * scale, Bitmap.Config.ARGB_8888)
            try {
                CreativeRaster.drawInto(output, CreativeDocument(frame = frame))
                val png = exportedPng(output)
                try {
                    val centerX = 60 * scale
                    val centerY = 40 * scale
                    assertEquals(0, Color.alpha(png.getPixel(4 * scale - 1, centerY)))
                    assertEquals(0, Color.alpha(png.getPixel(centerX, 4 * scale - 1)))
                    for (edge in 4 * scale until 12 * scale) {
                        assertEquals("horizontal inset and width", 64, Color.alpha(png.getPixel(edge, centerY)))
                        assertEquals("vertical inset and width", 64, Color.alpha(png.getPixel(centerX, edge)))
                    }
                    assertEquals(0, Color.alpha(png.getPixel(12 * scale, centerY)))
                    assertEquals(0, Color.alpha(png.getPixel(centerX, 12 * scale)))
                    assertEquals(0, Color.alpha(png.getPixel(4 * scale, 4 * scale)))
                    assertEquals(0, png.getPixel(centerX, centerY))
                } finally { png.recycle() }
            } finally { output.recycle() }
        }
    }

    @Test fun collageFitAndFillFrameTheActualSelectedPhotoBoundsOnly() {
        val frame = RegularFrame(Color.RED, width = .1f)
        val first = CollagePhoto("content://test/wide",
            EditDocument(creative = CreativeDocument(frame = frame)))
        val second = CollagePhoto(first.uri)
        val base = CollageDocument(listOf(first, second), CollageLayout(
            template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
            cornerRadius = 0f, background = CollageBackground.TRANSPARENT
        ))
        for (mode in listOf(CollageCellMode.FILL, CollageCellMode.FIT)) {
            val collage = base.copy(layout = base.layout.copy(cellMode = mode))
            val reopened = requireNotNull(CollageStore.decode(CollageStore.encode(collage)))
            assertEquals(collage, reopened)
            val rendered = CollageRaster.renderWithLoader(reopened, 400, 200, preview = false) { _, _, _ ->
                Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
            }
            try {
                val png = exportedPng(rendered)
                try {
                    assertEquals(Color.RED, png.getPixel(5, 100))
                    assertEquals(Color.RED, png.getPixel(194, 100))
                    assertEquals(Color.BLUE, png.getPixel(100, 100))
                    assertEquals(Color.BLUE, png.getPixel(206, 100))
                    assertEquals(Color.BLUE, png.getPixel(394, 100))
                    if (mode == CollageCellMode.FILL) {
                        assertEquals(Color.RED, png.getPixel(100, 5))
                        assertEquals(Color.BLUE, png.getPixel(306, 5))
                    } else {
                        assertEquals(Color.TRANSPARENT, png.getPixel(100, 45))
                        assertEquals(Color.RED, png.getPixel(100, 55))
                        assertEquals(Color.BLUE, png.getPixel(100, 62))
                        assertEquals(Color.BLUE, png.getPixel(306, 55))
                    }
                } finally { png.recycle() }
            } finally { rendered.recycle() }
        }
    }

    private fun exportedPng(output: Bitmap): Bitmap {
        val encoded = ByteArrayOutputStream()
        assertTrue(ImageExportWriter.write(output, ExportSettings(
            format = ImageExportFormat.PNG,
            background = ExportBackground.TRANSPARENT
        ), encoded))
        val bytes = encoded.toByteArray()
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }
}

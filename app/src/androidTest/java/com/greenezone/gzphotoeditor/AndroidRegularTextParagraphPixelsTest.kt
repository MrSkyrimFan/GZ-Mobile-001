package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageRaster
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.TextAlignment
import com.greenezone.gzphotoeditor.editor.TextArc
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularTextParagraphPixelsTest {
    @Test fun mixedScriptPixelsFollowParagraphDirectionAndMeasuredLeading() {
        val paint = Paint().apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
        listOf("é", "م", "日", "語").forEach { assertTrue("Missing platform glyph $it", paint.hasGlyph(it)) }

        val ltr = draw(layer(TextDirection.LTR, 1.35f))
        val rtl = draw(layer(TextDirection.RTL, 1.35f))
        val auto = draw(layer(TextDirection.AUTO, 1.35f))
        val loose = draw(layer(TextDirection.LTR, 1.95f))
        try {
            val west = bands(ltr)
            val east = bands(rtl)
            val inferred = bands(auto)
            val spaced = bands(loose)
            for (sentence in 0..2) {
                assertTrue(east[sentence].left - west[sentence].left > 260)
                assertTrue(spaced[sentence].right - spaced[sentence].left > 45)
            }
            assertEquals(west.first().left, inferred.first().left)
            assertEquals(east[1].right, inferred[1].right)
            assertEquals(west.last().left, inferred.last().left)
            assertTrue(spaced.last().top - spaced.first().top > west.last().top - west.first().top + 20)
        } finally {
            listOf(ltr, rtl, auto, loose).forEach(Bitmap::recycle)
        }
    }

    @Test fun paragraphShapesArabicJoinersAndDormantParagraphLeavesArcPixelsExact() {
        val connected = layer(TextDirection.RTL, 1.4f).copy(content = "لا لا")
        val separated = connected.copy(content = "ل\u200Cا ل\u200Cا")
        val arc = connected.copy(content = "Existing arc", arc = TextArc(75f))
        val frames = listOf(draw(connected), draw(separated), draw(arc), draw(arc.copy(paragraph = null)))
        try {
            val connectedInk = pixels(frames[0])
            val separatedInk = pixels(frames[1])
            assertTrue(connectedInk.count { Color.alpha(it) > 160 } > 30)
            assertTrue(separatedInk.count { Color.alpha(it) > 160 } > 30)
            assertFalse(connectedInk.contentEquals(separatedInk))
            assertArrayEquals(pixels(frames[2]), pixels(frames[3]))
        } finally {
            frames.forEach(Bitmap::recycle)
        }
    }

    @Test fun collagePersistsParagraphAndExportsItsPixelsOnOnlyTheEditedTile() {
        val text = layer(TextDirection.RTL, 1.65f)
        val edited = CollagePhoto("content://test/paragraph",
            EditDocument(creative = CreativeDocument(text = listOf(text))))
        val other = CollagePhoto("content://test/retained")
        val collage = CollageDocument(listOf(edited, other), CollageLayout(
            template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
            cornerRadius = 0f, background = CollageBackground.BLACK
        ))
        val reopened = requireNotNull(CollageStore.decode(CollageStore.encode(collage)))
        assertEquals(collage, reopened)
        val output = CollageRaster.renderWithLoader(reopened, 640, 320, preview = false) { _, _, _ ->
            Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        }
        try {
            val encoded = ByteArrayOutputStream()
            assertTrue(ImageExportWriter.write(output, ExportSettings(format = ImageExportFormat.PNG), encoded))
            val bytes = encoded.toByteArray()
            val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                val raster = pixels(png)
                val ink = raster.indices.filter { Color.red(raster[it]) > 160 }
                assertTrue(ink.size > 200)
                assertTrue(ink.all { it % png.width < png.width / 2 })
                assertTrue(ink.map { it % png.width }.average() > 170)
            } finally { png.recycle() }
        } finally { output.recycle() }
    }

    private data class Band(val top: Int, val left: Int, val right: Int)

    private fun bands(bitmap: Bitmap): List<Band> {
        val raster = pixels(bitmap)
        val rowInk = ArrayList<Band>()
        for (y in 0 until bitmap.height) {
            var left = bitmap.width
            var right = -1
            for (x in 0 until bitmap.width) {
                if (Color.alpha(raster[y * bitmap.width + x]) > 160) {
                    left = minOf(left, x)
                    right = x
                }
            }
            if (right >= left) rowInk += Band(y, left, right)
        }
        val bands = ArrayList<Band>()
        var lastY = -100
        for (row in rowInk) {
            if (row.top - lastY > 7) bands += row else {
                val last = bands.last()
                bands[bands.lastIndex] = last.copy(left = minOf(last.left, row.left), right = maxOf(last.right, row.right))
            }
            lastY = row.top
        }
        assertEquals("Expected three visibly separate shaped lines", 3, bands.size)
        return bands
    }

    private fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun draw(layer: TextOverlay): Bitmap =
        Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888).apply {
            CreativeRaster.drawInto(this, CreativeDocument(text = listOf(layer)))
        }

    private fun layer(direction: TextDirection, spacing: Float) = TextOverlay(
        content = "Café 42 مرحبا\nالعربية café 42\n日本語 con acento",
        width = .84f, height = .82f, size = .0675f,
        align = TextAlignment.LEFT, paragraph = TextParagraph(direction, spacing)
    )
}

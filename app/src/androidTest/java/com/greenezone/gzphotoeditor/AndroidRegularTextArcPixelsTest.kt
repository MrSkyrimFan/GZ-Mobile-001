package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageRaster
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.RegularArcTextRaster
import com.greenezone.gzphotoeditor.editor.TextArc
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularTextArcPixelsTest {
    @Test fun curvedGlyphsHaveOppositeTangentTiltsAndBaselineShiftMovesTheirPixels() {
        val clockwise = draw(TextArc(100f))
        val counter = draw(TextArc(-100f))
        val moved = draw(TextArc(100f, .5f))
        try {
            val leftClockwise = moments(clockwise, 0, 160)
            val rightClockwise = moments(clockwise, 160, 320)
            val leftCounter = moments(counter, 0, 160)
            val rightCounter = moments(counter, 160, 320)
            assertTrue(leftClockwise.xyOverYy > .12)
            assertTrue(rightClockwise.xyOverYy < -.12)
            assertTrue(leftCounter.xyOverYy < -.12)
            assertTrue(rightCounter.xyOverYy > .12)
            assertEquals(.5 * .9 * 320 * .22, moments(moved, 0, 160).y - leftClockwise.y, 1.6)
            assertEquals(.5 * .9 * 320 * .22, moments(moved, 160, 320).y - rightClockwise.y, 1.6)
        } finally {
            listOf(clockwise, counter, moved).forEach(Bitmap::recycle)
        }
    }

    @Test fun clusterPlacementKeepsCombiningAndJoinedCharactersAndUsesVisualRightToLeftOrder() {
        val text = "A\u0301 👩‍🚀 שלום"
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 40f }
        val clusters = RegularArcTextRaster.clusters(text, paint)
        assertTrue(clusters.any { text.substring(it.start, it.end) == "A\u0301" })
        assertTrue(clusters.any { text.substring(it.start, it.end) == "👩‍🚀" })
        val hebrew = clusters.filter { it.rtl }.map { text.substring(it.start, it.end) }
        assertEquals(listOf("ם", "ו", "ל", "ש"), hebrew)
        assertTrue(clusters.all { it.advance > 0f && it.contextStart <= it.start && it.end <= it.contextEnd })
    }

    @Test fun collageNativeTileRoundTripRendersTheArcIntoActualPng() {
        val arc = layer(TextArc(-100f, .2f))
        val edits = EditDocument(creative = CreativeDocument(text = listOf(arc)))
        val first = CollagePhoto("content://test/arc", edits)
        val plain = CollagePhoto("content://test/plain")
        val native = CollageDocument(listOf(first, plain), CollageLayout(
            template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
            cornerRadius = 0f, background = CollageBackground.BLACK
        ))
        val resumed = requireNotNull(CollageStore.decode(CollageStore.encode(native)))
        assertEquals(native, resumed)
        assertEquals(arc, resumed.photos.first().edits.creative.text.single())
        val output = CollageRaster.renderWithLoader(resumed, 640, 320, preview = false) { _, _, _ ->
            Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        }
        try {
            val bytes = ByteArrayOutputStream().also {
                assertTrue(ImageExportWriter.write(output, ExportSettings(format = ImageExportFormat.PNG), it))
            }.toByteArray()
            val exported = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(640, exported.width)
                assertEquals(320, exported.height)
                assertTrue(moments(exported, 0, 160, opaqueBackground = true).xyOverYy < -.12)
                assertTrue(moments(exported, 160, 320, opaqueBackground = true).xyOverYy > .12)
                for (x in 340..620 step 13) {
                    for (y in 20..300 step 13) assertEquals(Color.BLACK, exported.getPixel(x, y))
                }
            } finally { exported.recycle() }
        } finally { output.recycle() }
    }

    private data class Moments(val y: Double, val xyOverYy: Double)

    private fun moments(bitmap: Bitmap, from: Int, endExclusive: Int, opaqueBackground: Boolean = false): Moments {
        val points = ArrayList<Pair<Int, Int>>()
        for (y in 0 until bitmap.height) {
            for (x in from until endExclusive) {
                val pixel = bitmap.getPixel(x, y)
                val ink = if (opaqueBackground) Color.red(pixel) > 180 else Color.alpha(pixel) > 180
                if (ink) points += x to y
            }
        }
        assertTrue("Expected a separately rasterized glyph", points.size > 40)
        val cx = points.map { it.first }.average()
        val cy = points.map { it.second }.average()
        val xy = points.sumOf { (it.first - cx) * (it.second - cy) }
        val yy = points.sumOf { (it.second - cy) * (it.second - cy) }
        return Moments(cy, xy / yy)
    }

    private fun draw(arc: TextArc): Bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888).apply {
        CreativeRaster.drawInto(this, CreativeDocument(text = listOf(layer(arc))))
    }

    private fun layer(arc: TextArc) = TextOverlay(
        content = "I       I", width = .9f, height = .9f, size = .115f,
        font = TextFont.MONO, bold = true, arc = arc
    )
}

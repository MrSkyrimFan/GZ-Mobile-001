package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.icu.util.ULocale
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.util.Log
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
import com.greenezone.gzphotoeditor.editor.RegularBundledTypeface
import com.greenezone.gzphotoeditor.editor.TextAlignment
import com.greenezone.gzphotoeditor.editor.TextArc
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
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

    @Test fun justifiedWrappedLtrAndRtlReachBothMarginsWhileExplicitLinesKeepTabsAndAlignment() {
        val sources = listOf(
            Triple(TextDirection.LTR, "BOX  BOX BOX HEAVIER HEAVIER ALIGNED BOX", "BOX\tA  B\nA\tC"),
            Triple(TextDirection.RTL, "نور  نور قلم الكلمات الجميلة منطقة دفتر", "نور\tقلم  نور\nكتاب\tدار")
        )
        val size = 34f
        for ((direction, soft, forced) in sources) {
            val directionHeuristic = if (direction == TextDirection.LTR)
                TextDirectionHeuristics.LTR else TextDirectionHeuristics.RTL
            fun nativeLayout(text: String, width: Int, justify: Boolean): StaticLayout {
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.create("monospace", Typeface.NORMAL)
                    textSize = size
                }
                return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setTextDirection(directionHeuristic)
                    .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                    .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                    .setUseLineSpacingFromFallbacks(true)
                    .setIncludePad(true)
                    .setLineSpacing(0f, 1.3f)
                    .apply { if (justify) setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD) }
                    .build()
            }

            // Find a photo-relative box with real slack after a wrapped first line.
            // Use the device font's measured native run widths rather than assumed glyph sizes.
            val fixture = (30..78 step 2).firstNotNullOfOrNull { percent ->
                val width = percent / 100f
                val lineWidth = (.94f * width * 640).toInt()
                val natural = nativeLayout(soft, lineWidth, false)
                val justified = nativeLayout(soft, lineWidth, true)
                val first = soft.substring(0, justified.getLineEnd(0)).trimEnd()
                if (natural.lineCount >= 2 && justified.lineCount >= 2 &&
                    natural.getLineEnd(0) == justified.getLineEnd(0) &&
                    first.count { it == ' ' } >= 3 && "  " in first &&
                    lineWidth - natural.getLineMax(0) >= 23f &&
                    nativeLayout(forced, lineWidth, false).lineCount == 2 &&
                    maxOf(natural.height, justified.height) < 360) Triple(width, natural, justified) else null
            } ?: error("Could not find a wrapped gap fixture for $direction")
            val (width, naturalLayout, justifiedLayout) = fixture
            val base = TextOverlay(content = soft, width = width, height = .94f, size = size / 400,
                font = TextFont.MONO, align = TextAlignment.CENTER, paragraph = TextParagraph(direction, 1.3f))
            val preferred = requireNotNull(base.paragraph).copy(justified = true)
            val natural = draw(base)
            val justified = draw(base.copy(paragraph = preferred))
            val forcedNatural = draw(base.copy(content = forced))
            val forcedJustified = draw(base.copy(content = forced, paragraph = preferred))
            try {
                val plainBounds = firstLineInk(natural, naturalLayout)
                val fullBounds = firstLineInk(justified, justifiedLayout)
                val leftMargin = (640 - justifiedLayout.width) / 2f
                val rightMargin = leftMargin + justifiedLayout.width
                assertTrue("$direction: $plainBounds versus $fullBounds", fullBounds.first < plainBounds.first - 4)
                assertTrue("$direction: $plainBounds versus $fullBounds", fullBounds.last > plainBounds.last + 4)
                assertEquals(leftMargin, fullBounds.first.toFloat(), 15f)
                assertEquals(rightMargin, fullBounds.last.toFloat(), 15f)
                assertArrayEquals("Explicit line endings and tab layout must retain centered ink in $direction",
                    pixels(forcedNatural), pixels(forcedJustified))
            } finally {
                listOf(natural, justified, forcedNatural, forcedJustified).forEach(Bitmap::recycle)
            }
        }
    }

    private fun firstLineInk(bitmap: Bitmap, layout: StaticLayout): IntRange {
        val offset = (bitmap.height - layout.height) / 2
        val data = pixels(bitmap)
        var left = bitmap.width
        var right = -1
        var ink = 0
        for (y in offset + layout.getLineTop(0) until offset + layout.getLineBottom(0)) {
            for (x in 0 until bitmap.width) {
                if (Color.alpha(data[y * bitmap.width + x]) > 160) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                    ink++
                }
            }
        }
        assertTrue(ink > 30)
        return left..right
    }

    @Test fun spacedBasicCaptionKeepsBidirectionalShapingAndPhysicalAlignment() {
        val bitmapWidth = 1024
        val bitmapHeight = 400
        val glyphSize = 27f
        val tracking = .1f
        val alignmentStep = 96
        val content = "مرحبا بالعالم   WIDE42"
        val nativePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            textSize = glyphSize
            letterSpacing = tracking
        }
        val nativeWidth = ceil(Layout.getDesiredWidth(content, nativePaint)).toInt() + 32
        val nativeLine = StaticLayout.Builder.obtain(content, 0, content.length, nativePaint, nativeWidth)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setIncludePad(false)
            .build()
        assertEquals(1, nativeLine.lineCount)
        val lineWidth = nativeLine.getLineRight(0) - nativeLine.getLineLeft(0)
        // Keep the three physical alignments at the same fractional pixel origin.
        val boxWidth = (lineWidth + 2 * alignmentStep) / bitmapWidth
        val caption = TextOverlay(
            content = content,
            x = .5f,
            width = boxWidth,
            height = .82f,
            font = TextFont.SANS,
            size = glyphSize / bitmapHeight,
            align = TextAlignment.CENTER,
            letterSpacing = tracking
        )
        val reference = draw(caption.copy(paragraph = TextParagraph(TextDirection.RTL, 1f)), bitmapWidth, bitmapHeight)
        val center = draw(caption, bitmapWidth, bitmapHeight)
        val left = draw(caption.copy(align = TextAlignment.LEFT), bitmapWidth, bitmapHeight)
        val right = draw(caption.copy(align = TextAlignment.RIGHT), bitmapWidth, bitmapHeight)
        try {
            val expected = ink(reference)
            val centered = ink(center)
            val leftInk = ink(left)
            val rightInk = ink(right)
            assertTrue("Expected a readable mixed-script line", expected.size > 300)
            val shapedOverlap = maskOverlap(expected, centered)
            assertTrue("Basic spacing must keep the joined, bidirectional line: $shapedOverlap", shapedOverlap > .8)
            val leftStep = centered.minOf { it.first } - leftInk.minOf { it.first }
            val rightStep = rightInk.minOf { it.first } - centered.minOf { it.first }
            assertEquals("Physical left alignment", alignmentStep.toFloat(), leftStep.toFloat(), 1f)
            assertEquals("Physical right alignment", alignmentStep.toFloat(), rightStep.toFloat(), 1f)
            val leftOverlap = maskOverlap(centered, leftInk)
            val rightOverlap = maskOverlap(centered, rightInk)
            assertTrue("Left alignment must preserve the shaped ink: $leftOverlap", leftOverlap > .8)
            assertTrue("Right alignment must preserve the shaped ink: $rightOverlap", rightOverlap > .8)
        } finally {
            listOf(reference, center, left, right).forEach(Bitmap::recycle)
        }
    }

    @Test fun spacedBasicDevanagariCaptionKeepsConjunctsInDecodedPng() {
        assertLegacyLatinTracking()
        val width = 1024
        val height = 400
        val glyphSize = 36f
        val tracking = .22f
        val content = "क्षि त्र ज्ञ श्र प्रज्ञा AV क्षि"
        val font = TextFont.NOTO_SANS_DEVANAGARI_2_007
        val face = RegularBundledTypeface.get(font, isBold = false, isItalic = false)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face
            textSize = glyphSize
            color = Color.WHITE
            letterSpacing = tracking
            isDither = true
        }
        val referenceWidth = ceil(Layout.getDesiredWidth(content, paint)).toInt() + 16
        val reference = StaticLayout.Builder.obtain(content, 0, content.length, paint, referenceWidth)
            .setTextDirection(TextDirectionHeuristics.LTR)
            .setIncludePad(false)
            .build()
        assertEquals(1, reference.lineCount)
        assertTrue(referenceWidth < .94f * .85f * width)
        val left = reference.getLineLeft(0)
        val lineWidth = reference.getLineRight(0) - left
        val baseline = -(paint.ascent() + paint.descent()) / 2f
        val expected = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val actual = draw(TextOverlay(content = content, font = font, width = .85f,
            height = .82f, size = glyphSize / height, letterSpacing = tracking), width, height)
        try {
            val canvas = Canvas(expected)
            canvas.translate(width / 2f, height / 2f)
            canvas.translate(-lineWidth / 2f - left, baseline - reference.getLineBaseline(0))
            reference.draw(canvas)
            assertTrue("The shaped reference must contain visible glyphs.", ink(expected).size > 250)
            val authoredPixels = pixels(expected)
            val legacy = legacyTrackedCaption(content, face, width, height, glyphSize, tracking)
            try {
                val legacyPixels = pixels(legacy)
                val changed = authoredPixels.indices.count { authoredPixels[it] != legacyPixels[it] }
                Log.i("RegularTypography", "Devanagari legacy tracking difference: API ${Build.VERSION.SDK_INT}, $changed pixels")
            } finally {
                legacy.recycle()
            }
            val output = ByteArrayOutputStream()
            assertTrue(ImageExportWriter.write(actual, ExportSettings(format = ImageExportFormat.PNG), output))
            val bytes = output.toByteArray()
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(width, decoded.width)
                assertEquals(height, decoded.height)
                assertArrayEquals(authoredPixels, pixels(decoded))
            } finally {
                decoded.recycle()
            }
        } finally {
            actual.recycle()
            expected.recycle()
        }
    }

    private fun assertLegacyLatinTracking() {
        val content = "AV WIDE"
        val glyphSize = 36f
        val tracking = .22f
        val width = 640
        val height = 400
        val expected = legacyTrackedCaption(content, Typeface.create("sans-serif", Typeface.NORMAL),
            width, height, glyphSize, tracking)
        val actual = draw(TextOverlay(content = content, size = glyphSize / height,
            letterSpacing = tracking), width, height)
        try {
            assertTrue(ink(expected).size > 200)
            assertArrayEquals(pixels(expected), pixels(actual))
        } finally {
            actual.recycle()
            expected.recycle()
        }
    }

    private fun legacyTrackedCaption(
        content: String, face: Typeface, width: Int, height: Int, size: Float, tracking: Float
    ): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face
            color = Color.WHITE
            textSize = size
            isDither = true
        }
        val boundaries = BreakIterator.getCharacterInstance(ULocale.ROOT).apply { setText(content) }
        val glyphs = buildList {
            var start = boundaries.first()
            var end = boundaries.next()
            while (end != BreakIterator.DONE) {
                add(content.substring(start, end))
                start = end
                end = boundaries.next()
            }
        }
        val gap = tracking * size
        val advance = glyphs.sumOf { paint.measureText(it).toDouble() }.toFloat() + (glyphs.size - 1) * gap
        val baseline = -(paint.ascent() + paint.descent()) / 2f
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = Canvas(bitmap)
            canvas.translate(width / 2f, height / 2f)
            var x = -advance / 2f
            for (glyph in glyphs) {
                canvas.drawText(glyph, x, baseline, paint)
                x += paint.measureText(glyph) + gap
            }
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

    private fun ink(bitmap: Bitmap): Set<Pair<Int, Int>> = buildSet {
        pixels(bitmap).forEachIndexed { index, color ->
            if (Color.alpha(color) > 128) add(index % bitmap.width to index / bitmap.width)
        }
    }

    private fun maskOverlap(first: Set<Pair<Int, Int>>, second: Set<Pair<Int, Int>>): Double {
        fun originOf(points: Set<Pair<Int, Int>>) =
            points.minOf { it.first } to points.minOf { it.second }
        val (firstX, firstY) = originOf(first)
        val (secondX, secondY) = originOf(second)
        val centered = second.mapTo(HashSet()) { (x, y) -> x - secondX to y - secondY }
        val overlapping = (-1..1).maxOf { dx ->
            (-1..1).maxOf { dy ->
                first.count { (x, y) -> (x - firstX + dx to y - firstY + dy) in centered }
            }
        }
        return overlapping.toDouble() / (first.size + second.size - overlapping)
    }

    private fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun draw(layer: TextOverlay, width: Int = 640, height: Int = 400): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            CreativeRaster.drawInto(this, CreativeDocument(text = listOf(layer)))
        }

    private fun layer(direction: TextDirection, spacing: Float) = TextOverlay(
        content = "Café 42 مرحبا\nالعربية café 42\n日本語 con acento",
        width = .84f, height = .82f, size = .0675f,
        align = TextAlignment.LEFT, paragraph = TextParagraph(direction, spacing)
    )
}

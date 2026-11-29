package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SelectedRecipeRangesTest {
    @Test fun selectedOffsetPreservesMixedNewlinesLastInkRecordAndExactNumericFallbacks() {
        val recipe = "version=1\r\n" +
            "creative.ink.count=2\r" +
            "creative.ink.0.points=0.25,0.25\n" +
            "creative.ink.1.points=0.125,0.875\r\n" +
            "creative.ink.0.points=;1.2345678e-4,0.0034567893;0.2,0.3,0.4;-0,0x1.0p-1;1,0.25\r"
        val prefix = "version=2\rnot part of the recipe\n"
        val decoded = requireNotNull(EditDocumentCodec.decodeSelectedRecipe(prefix + recipe, prefix.length))
        assertEquals(EditDocumentCodec.decode(recipe), decoded)
        val strokes = decoded.creative.strokes
        assertEquals(2, strokes.size)
        assertEquals(
            listOf(
                "1.2345678e-4".toFloat().toRawBits() to "0.0034567893".toFloat().toRawBits(),
                Int.MIN_VALUE to .5f.toRawBits(),
                1f.toRawBits() to .25f.toRawBits()
            ),
            strokes[0].points.map { it.x.toRawBits() to it.y.toRawBits() }
        )
        assertEquals(listOf(BrushPoint(.125f, .875f)), strokes[1].points)
    }

    @Test fun physicalLineBoundaryAndExtendedDuplicateChecksAreUnchanged() {
        val prefix = "selected-record\n"
        val inkRecipe = buildString {
            append("version=1\r\n")
            append("creative.ink.count=1\r")
            append("creative.ink.0.points=0.25,0.5\r\n")
            repeat(5997) { append('\n') }
            append("creative.ink.0.points=0.75,0.75")
        }
        val ink = requireNotNull(EditDocumentCodec.decodeSelectedRecipe(prefix + inkRecipe, prefix.length))
        assertEquals(listOf(BrushPoint(.25f, .5f)), ink.creative.strokes.single().points)

        val text = TextOverlay(content = "A justified paragraph", paragraph = TextParagraph(justified = true))
        val extended = EditDocumentCodec.encode(EditDocument(creative = CreativeDocument(text = listOf(text))))
        assertNotNull(EditDocumentCodec.decodeSelectedRecipe(prefix + extended, prefix.length))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(prefix + extended + "\r\n".repeat(6001) + "version\r", prefix.length))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(prefix, prefix.length + 1))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(prefix + " ".repeat(EditDocumentCodec.MAX_ENCODED_CHARS + 1), prefix.length))
    }
}

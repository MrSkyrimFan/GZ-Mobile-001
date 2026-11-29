package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularTextBackdropTest {
    @Test fun onlyRealBackdropSelectsNewWireAndEveryExistingStyleSurvives() {
        val caption = TextOverlay(
            content = "Agua مرحبا",
            font = TextFont.NOTO_NASKH_ARABIC_2_021,
            rotation = 32f,
            opacity = .31f,
            paragraph = TextParagraph(TextDirection.RTL, 1.3f, justified = true)
        )
        val old = document(caption)
        val oldWire = EditDocumentCodec.encode(old)
        assertTrue("version=14" in oldWire.lineSequence())
        assertFalse(oldWire.contains(".backdrop="))
        val next = document(caption.copy(backdrop = TextBackdrop(RED, .5f)))
        val wire = EditDocumentCodec.encode(next)
        assertTrue("version=15" in wire.lineSequence())
        assertTrue("creative.text.0.backdrop=-65536,1056964608" in wire.lineSequence())
        assertEquals(next, EditDocumentCodec.decode(wire))
        assertEquals(wire, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(wire))))
        assertEquals(old, EditDocumentCodec.decode(oldWire))
        assertEquals(oldWire, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(oldWire))))
    }

    @Test fun rejectsMissingInvalidDuplicateAndWrongOwnerBackdropEntries() {
        val old = document(TextOverlay("Card"))
        val wire = EditDocumentCodec.encode(document(TextOverlay("Card", backdrop = TextBackdrop(RED, .5f))))
        val style = "creative.text.0.backdrop=-65536,1056964608"
        for (invalid in listOf(
            wire.replace("version=15", "version=9"),
            wire.replace(style + "\n", ""),
            wire.replace("creative.text.0.backdrop=", "creative.text.9.backdrop="),
            wire.replace("=-65536,1056964608", "=16711680,1056964608"),
            wire.replace("=-65536,1056964608", "=-65536,2143289344"),
            wire.replace("=-65536,1056964608", "=-65536,-2147483648"),
            wire + "\n" + style,
            wire + "\nversion=15"
        )) assertNull(EditDocumentCodec.decode(invalid))
        assertEquals(old, EditDocumentCodec.decode(EditDocumentCodec.encode(old)))
    }

    @Test fun persistsIndependentVisibleAndZeroCoverageButRejectsOutOfRangeAlpha() {
        val zero = TextBackdrop(RED, 0f)
        assertEquals(zero, TextBackdrop.read(zero.wire()))
        assertThrows(IllegalArgumentException::class.java) { TextBackdrop(RED, 1.1f) }
        assertThrows(IllegalArgumentException::class.java) { TextBackdrop(0x00FF0000, 1f) }
        val plain = TextOverlay("Card", arc = TextArc(85f, -.12f))
        assertEquals(document(plain.copy(backdrop = zero)),
            EditDocumentCodec.decode(EditDocumentCodec.encode(document(plain.copy(backdrop = zero)))))
    }

    private fun document(text: TextOverlay) =
        EditDocument(creative = CreativeDocument(text = listOf(text), frame = RegularFrame()))

    private companion object {
        const val RED = -0x10000
    }
}

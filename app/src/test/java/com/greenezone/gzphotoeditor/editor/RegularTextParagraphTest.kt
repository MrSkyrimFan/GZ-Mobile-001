package com.greenezone.gzphotoeditor.editor

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RegularTextParagraphTest {
    @Test fun paragraphAndPriorCreativeRecordsRoundTripWithoutChangingPriorRecipeBytes() {
        val ordinary = TextOverlay(content = "Café\nالعربية 42\n日本語", align = TextAlignment.LEFT,
            letterSpacing = .12f)
        val withArc = TextOverlay(content = "Existing arc", arc = TextArc(-70f, .22f))
        val sticker = StickerOverlay(
            UUID.fromString("00000000-0000-4000-8000-000000000118"),
            RegularStickerRef("fluent-3d-v1", "1f951"), "a".repeat(64)
        )
        val original = EditDocument(
            privacy = listOf(PrivacyEdit(kind = PrivacyKind.BLACK_BAR,
                authoringGeometry = PhotoGeometry.from(EditDocument(quarterTurns = 1)))),
            creative = CreativeDocument(text = listOf(ordinary, withArc), stickers = listOf(sticker))
        )
        val prior = EditDocumentCodec.encode(original)
        assertTrue(prior.lineSequence().contains("version=7"))
        assertFalse(prior.contains(".paragraph="))
        val styled = ordinary.copy(paragraph = TextParagraph(TextDirection.RTL, 1.65f))
        val current = original.copy(creative = original.creative.copy(text = listOf(styled, withArc)))
        val encoded = EditDocumentCodec.encode(current)
        assertEquals(prior,
            encoded.replace("creative.text.0.paragraph=RTL,1.65\n", "").replace("version=8", "version=7"))
        assertEquals(current, EditDocumentCodec.decode(encoded))
        assertEquals(encoded, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(encoded))))
        val simple = EditDocument(creative = CreativeDocument(text = listOf(ordinary)))
        val plain = EditDocumentCodec.encode(simple)
        assertTrue(plain.lineSequence().contains("version=1"))
        assertEquals(plain, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(plain))))
        val alongsideArc = current.copy(creative = current.creative.copy(
            text = listOf(styled.copy(arc = TextArc(85f)), withArc)
        ))
        assertEquals(alongsideArc, EditDocumentCodec.decode(EditDocumentCodec.encode(alongsideArc)))
    }

    @Test fun paragraphVersionRejectsInvalidDuplicateOrMisplacedStyle() {
        val plain = TextOverlay(content = "Café", paragraph = TextParagraph())
        val styled = EditDocument(creative = CreativeDocument(text = listOf(plain)))
        val encoded = EditDocumentCodec.encode(styled)
        val key = "creative.text.0.paragraph"
        assertTrue(encoded.lineSequence().contains("version=8"))
        for (wire in listOf("AUTO,NaN", "AUTO,0.0", "RTL,2.1", "AUTO,1", "BAD,1.0,1.0", "LTR,+1.0")) {
            assertNull(wire, EditDocumentCodec.decode(encoded.replace("AUTO,1.0", wire)))
        }
        assertNull(EditDocumentCodec.decode(encoded.replace(key, "creative.text.1.paragraph")))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=8", "version=1")))
        assertNull(EditDocumentCodec.decode(encoded.replace("$key=AUTO,1.0\n", "")))
        assertNull(EditDocumentCodec.decode(encoded + "\n$key=AUTO,1.0"))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(styled.copy(creative = CreativeDocument(
                text = List(CreativeRaster.MAX_TEXT) { plain.copy(paragraph = null) } + plain
            )))
        }
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(styled.copy(precisionProfile = RegularProfileEdits(RegularWorkingProfile.DISPLAY_P3)))
        }
    }
}

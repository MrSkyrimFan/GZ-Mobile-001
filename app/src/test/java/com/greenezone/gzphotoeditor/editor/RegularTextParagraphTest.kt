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

    @Test fun justificationVersionPreservesExactNaturalBytesAndEveryCreativePeer() {
        val plain = TextOverlay(content = "Two  spaces\tplus\nA new paragraph",
            paragraph = TextParagraph(TextDirection.RTL, 1.75f))
        val additional = TextOverlay(content = "Other application text",
            paragraph = TextParagraph(TextDirection.LTR, 1.35f), arc = TextArc(-75f))
        val sticker = StickerOverlay(
            UUID.fromString("00000000-0000-4000-8000-000000000119"),
            RegularStickerRef("fluent-3d-v1", "1f951"), "f".repeat(64)
        )
        val base = EditDocument(
            privacy = listOf(PrivacyEdit(kind = PrivacyKind.BLACK_BAR,
                authoringGeometry = PhotoGeometry.from(EditDocument(quarterTurns = 1)))),
            creative = CreativeDocument(
                text = listOf(plain, additional), stickers = listOf(sticker), frame = RegularFrame(width = .045f)
            )
        )
        val withJustification = plain.copy(paragraph = plain.paragraph?.copy(justified = true))
        val current = base.copy(creative = base.creative.copy(text = listOf(withJustification, additional)))
        val natural = EditDocumentCodec.encode(base)
        val styled = EditDocumentCodec.encode(current)
        assertTrue(natural.lineSequence().contains("version=9"))
        assertTrue(styled.lineSequence().contains("version=12"))
        assertEquals(natural, styled.replace(",INTER_WORD", "").replace("version=12", "version=9"))
        assertEquals(current, EditDocumentCodec.decode(styled))
        assertEquals(styled, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(styled))))
        assertEquals(base, EditDocumentCodec.decode(natural))
        val withoutFrame = current.copy(creative = current.creative.copy(frame = null))
        assertEquals(withoutFrame, EditDocumentCodec.decode(EditDocumentCodec.encode(withoutFrame)))
    }

    @Test fun justificationWireRejectsMismatchedVersionsAndMalformedMarkup() {
        val paragraph = TextParagraph(TextDirection.LTR, 1.3f, justified = true)
        val document = EditDocument(creative = CreativeDocument(text = listOf(
            TextOverlay(content = "Confirmed paragraph", paragraph = paragraph))))
        val encoded = EditDocumentCodec.encode(document)
        val key = "creative.text.0.paragraph"
        for (wire in listOf("LTR,INTER_WORD", "LTR,1.3", "LTR,1.30,INTER_WORD", "LTR,1.3,unknown",
            "LTR,1.3,INTER_WORD,INTER_WORD", "LTR,NaN,INTER_WORD", ",INTER_WORD")) {
            assertNull(wire, EditDocumentCodec.decode(encoded.replace("LTR,1.3,INTER_WORD", wire)))
        }
        for (version in listOf(1, 8, 9, 11)) {
            assertNull(EditDocumentCodec.decode(encoded.replace("version=12", "version=" + version)))
        }
        assertNull(EditDocumentCodec.decode(encoded + "\nversion=12"))
        assertNull(EditDocumentCodec.decode(encoded + "\n$key=LTR,1.3,INTER_WORD"))
        assertNull(EditDocumentCodec.decode(encoded.replace(key, "creative.text.1.paragraph")))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(document.copy(precisionProfile = RegularProfileEdits(RegularWorkingProfile.DISPLAY_P3)))
        }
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

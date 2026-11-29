package com.greenezone.gzphotoeditor.editor

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RegularFrameCodecTest {
    @Test fun frameIsAnOptionalNativeRecordAlongsideExistingEdits() {
        val sticker = StickerOverlay(
            UUID.fromString("00000000-0000-4000-8000-000000000118"),
            RegularStickerRef("fluent-3d-v1", "1f951"), "a".repeat(64)
        )
        val prior = EditDocument(
            privacy = listOf(PrivacyEdit(kind = PrivacyKind.BLACK_BAR,
                authoringGeometry = PhotoGeometry.from(EditDocument(quarterTurns = 1)))),
            creative = CreativeDocument(
                text = listOf(
                    TextOverlay(content = "Café\n日本語", paragraph = TextParagraph(TextDirection.LTR, 1.5f)),
                    TextOverlay(content = "Previous path", arc = TextArc(-80f, .2f))
                ),
                stickers = listOf(sticker)
            )
        )
        val oldBytes = EditDocumentCodec.encode(prior)
        assertTrue(oldBytes.lineSequence().contains("version=8"))
        val frame = RegularFrame(
            color = 0x804122A3.toInt(), opacity = .75f, width = .045f, inset = .11f, cornerRadius = .19f
        )
        val edited = prior.copy(creative = prior.creative.copy(frame = frame))
        val newBytes = EditDocumentCodec.encode(edited)
        assertTrue(newBytes.lineSequence().contains("version=9"))
        assertEquals(oldBytes, newBytes.replace("creative.frame=${frame.wire()}\n", "")
            .replace("version=9", "version=8"))
        assertEquals(edited, EditDocumentCodec.decode(newBytes))
        assertEquals(newBytes, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(newBytes))))
        assertTrue(EditDocumentCodec.encode(EditDocument()).lineSequence().contains("version=1"))
    }

    @Test fun frameVersionRejectsMalformedNoncanonicalAndForeignFields() {
        val frame = RegularFrame()
        val edited = EditDocument(creative = CreativeDocument(frame = frame))
        val bytes = EditDocumentCodec.encode(edited)
        val field = "creative.frame=${frame.wire()}"
        for (wire in listOf("-1,NaN,0.03,0.0,0.0", "-1,1.0,0.001,0.0,0.0",
            "-1,1.0,0.03,0.23,0.0", "-1,1.0,0.03,0.0,0.28", "-1,1,0.03,0.0,0.0",
            "-1,1.0,0.03,0.0,0.0,0")) {
            assertNull(wire, EditDocumentCodec.decode(bytes.replace(frame.wire(), wire)))
        }
        assertNull(EditDocumentCodec.decode(bytes.replace("$field\n", "")))
        assertNull(EditDocumentCodec.decode(bytes + "\n$field"))
        assertNull(EditDocumentCodec.decode(bytes + "\ncreative.frame.unknown=1"))
        assertNull(EditDocumentCodec.decode(bytes.replace("version=9", "version=1")))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(edited.copy(precisionProfile = RegularProfileEdits(RegularWorkingProfile.DISPLAY_P3)))
        }
    }
}

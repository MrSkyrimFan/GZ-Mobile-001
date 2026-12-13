package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularBundledFontCodecTest {
    @Test fun oldSystemFontsKeepTheirLegacyRecipeAndUnknownFontFallback() {
        val old = EditDocument(creative = CreativeDocument(text = listOf(TextOverlay("Classic", font = TextFont.SERIF))))
        val wire = EditDocumentCodec.encode(old)
        assertTrue("version=1" in wire.lineSequence())
        assertTrue("creative.text.0.font=SERIF" in wire.lineSequence())
        assertEquals(old, EditDocumentCodec.decode(wire))
        assertEquals(wire, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(wire))))
        assertEquals(TextFont.SANS,
            EditDocumentCodec.decode(wire.replace("font=SERIF", "font=UNKNOWN"))?.creative?.text?.single()?.font)
    }

    @Test fun onlyBundledFontRecipesUseTheNewVersionAndRetainCreativePeers() {
        val text = listOf(
            TextOverlay("سلام", font = bundled, bold = true, italic = true),
            TextOverlay("Café", arc = TextArc(-70f, .25f)),
            TextOverlay("日本語", paragraph = TextParagraph(TextDirection.RTL, 1.25f, justified = true))
        )
        val previous = EditDocument(creative = CreativeDocument(text = text.drop(1), frame = RegularFrame()))
        assertTrue("version=12" in EditDocumentCodec.encode(previous).lineSequence())
        val document = previous.copy(creative = previous.creative.copy(text = text))
        val wire = EditDocumentCodec.encode(document)
        assertTrue("version=14" in wire.lineSequence())
        assertTrue("creative.text.0.font=NOTO_NASKH_ARABIC_2_021" in wire.lineSequence())
        assertEquals(document, EditDocumentCodec.decode(wire))
        assertEquals(wire, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(wire))))
    }

    @Test fun bundledFontCannotDowngradeOrLoseItsKnownExactOwner() {
        val document = EditDocument(creative = CreativeDocument(text = listOf(
            TextOverlay("سلام", font = bundled), TextOverlay("Café", font = TextFont.SERIF)
        )))
        val wire = EditDocumentCodec.encode(document)
        for (changed in listOf(
            wire.replace("version=14", "version=1"),
            wire.replace("font=NOTO_NASKH_ARABIC_2_021", "font=SANS"),
            wire.replace("font=SERIF", "font=UNKNOWN"),
            wire.replace("creative.text.0.font=", "creative.text.2.font="),
            wire + "\ncreative.text.0.font=NOTO_NASKH_ARABIC_2_021",
            wire + "\nversion=14"
        )) assertNull(EditDocumentCodec.decode(changed))
    }

    @Test fun bothBundledFamiliesKeepTheirExactWireAndRejectUnknownBlankOwners() {
        val devanagari = TextFont.NOTO_SANS_DEVANAGARI_2_007
        val document = EditDocument(creative = CreativeDocument(text = listOf(
            TextOverlay("سلام", font = bundled, bold = true),
            TextOverlay("ईँ क्षि", font = devanagari, bold = true),
            TextOverlay("Classic", font = TextFont.SERIF)
        )))
        val wire = EditDocumentCodec.encode(document)
        assertTrue("version=14" in wire.lineSequence())
        assertTrue("creative.text.1.font=NOTO_SANS_DEVANAGARI_2_007" in wire.lineSequence())
        assertEquals(document, EditDocumentCodec.decode(wire))
        assertEquals(wire, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(wire))))

        val legacy = EditDocumentCodec.encode(EditDocument(creative = CreativeDocument(text = listOf(
            TextOverlay("Classic", font = TextFont.SERIF)
        ))))
        assertNull(EditDocumentCodec.decode(legacy.replace("font=SERIF", "font=NOTO_SANS_DEVANAGARI_2_007")))
        val invalidOwner = wire.lineSequence().joinToString("\n") {
            when {
                it.startsWith("creative.text.2.content=") -> "creative.text.2.content="
                it == "creative.text.2.font=SERIF" -> "creative.text.2.font=UNKNOWN"
                else -> it
            }
        }
        assertNull(EditDocumentCodec.decode(invalidOwner))
    }

    @Test fun thaiKeepsBothExactWeightsAndCannotEnterALegacyOrUnownedRecipe() {
        val thai = TextFont.NOTO_SANS_THAI_2_002
        val normal = TextOverlay("กิ๊บ กุ้ง น้ำ", font = thai)
        val bold = normal.copy(bold = true)
        val old = EditDocument(creative = CreativeDocument(text = listOf(
            TextOverlay("Classic", font = TextFont.SERIF),
            TextOverlay("سلام", font = bundled),
            TextOverlay("ईँ क्षि", font = TextFont.NOTO_SANS_DEVANAGARI_2_007)
        )))
        val previous = EditDocumentCodec.encode(old)
        assertEquals(old, EditDocumentCodec.decode(previous))
        assertEquals(previous, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(previous))))
        val document = old.copy(creative = old.creative.copy(text = old.creative.text + listOf(normal, bold)))
        val wire = EditDocumentCodec.encode(document)
        val thaiWire = "NOTO_SANS_THAI_2_002"
        assertTrue("version=14" in wire.lineSequence())
        assertTrue("creative.text.3.font=$thaiWire" in wire.lineSequence())
        assertTrue("creative.text.4.font=$thaiWire" in wire.lineSequence())
        assertEquals(document, EditDocumentCodec.decode(wire))
        assertEquals(wire, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(wire))))
        assertNull(EditDocumentCodec.decode(wire.replace("version=14", "version=1")))
        assertNull(EditDocumentCodec.decode(wire.replace("creative.text.4.font=$thaiWire", "creative.text.4.font=UNKNOWN")))
        val unowned = wire.lineSequence().joinToString("\n") { line ->
            if (line.startsWith("creative.text.3.content=")) "creative.text.3.content=" else line
        }
        assertNull(EditDocumentCodec.decode(unowned))
    }

    private val bundled = TextFont.NOTO_NASKH_ARABIC_2_021
}

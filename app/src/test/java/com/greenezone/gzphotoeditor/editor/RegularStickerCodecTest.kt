package com.greenezone.gzphotoeditor.editor

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RegularStickerCodecTest {
    @Test fun stickerRecordsKeepArtworkIdentityStackAndArcInNamedRecipe() {
        val first = layer("00000000-0000-4000-8000-000000000118", "1f951", 'a')
        val second = layer("00000000-0000-4000-8000-000000000119", "1fad0", 'f')
            .copy(x = .3f, y = .87f, width = .15f, height = .29f, opacity = .62f, rotation = -95f,
                flipHorizontal = true, flipVertical = true)
        val original = EditDocument(creative = CreativeDocument(
            text = listOf(TextOverlay(content = "Existing arc", arc = TextArc(-70f, .22f)))
        ))
        val previous = EditDocumentCodec.encode(original)
        assertTrue(previous.lineSequence().contains("version=6"))
        assertEquals(previous, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(previous))))
        val revised = original.copy(creative = original.creative.copy(stickers = listOf(second, first)))
        val saved = EditDocumentCodec.encode(revised)
        assertTrue(saved.lineSequence().contains("version=7"))
        assertEquals(revised, EditDocumentCodec.decode(saved))
        val duplicate = first.copy(id = UUID.fromString("00000000-0000-4000-8000-000000000120"))
        val afterDuplicate = revised.copy(creative = revised.creative.copy(stickers = listOf(second, first, duplicate)))
        val roundtrip = requireNotNull(EditDocumentCodec.decode(EditDocumentCodec.encode(afterDuplicate)))
        assertEquals(afterDuplicate, roundtrip)
        assertEquals(first.artwork, roundtrip.creative.stickers.last().artwork)
        assertEquals(first.artworkSha256, roundtrip.creative.stickers.last().artworkSha256)
        assertNotEquals(first.id, roundtrip.creative.stickers.last().id)
    }

    @Test fun stickerRecordsRejectDuplicateIdsTruncationAndSmuggledLegacyFields() {
        val item = layer("00000000-0000-4000-8000-000000000118", "1f951", 'a')
        val other = layer("00000000-0000-4000-8000-000000000119", "1fad0", 'f')
        val source = EditDocument(creative = CreativeDocument(stickers = listOf(item, other)))
        val saved = EditDocumentCodec.encode(source)
        assertNull(EditDocumentCodec.decode(saved.replace(other.id.toString(), item.id.toString())))
        assertNull(EditDocumentCodec.decode(saved.replace("creative.sticker.count=2", "creative.sticker.count=33")))
        assertNull(EditDocumentCodec.decode(saved.replace("creative.sticker.1=", "creative.sticker.9=")))
        assertNull(EditDocumentCodec.decode(saved.replace(item.artworkSha256, "broken")))
        assertNull(EditDocumentCodec.decode(saved + "\ncreative.sticker.0=" + item.wire()))
        assertNull(EditDocumentCodec.decode(saved.replace("version=7", "version=6")))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(source.copy(creative = source.creative.copy(stickers = listOf(item, item))))
        }
        assertThrows(IllegalArgumentException::class.java) { item.copy(width = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { item.copy(rotation = 181f) }
        val default = EditDocumentCodec.encode(EditDocument())
        assertTrue(default.lineSequence().contains("version=1"))
        assertFalse(default.contains("creative.sticker"))
        assertEquals(default, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(default))))
    }

    @Test fun customArtworkKeyAndDigestAreOnePersistentIdentity() {
        val sha = "a7".repeat(32)
        val sticker = StickerOverlay(UUID.fromString("00000000-0000-4000-8000-000000000121"),
            RegularStickerRef("custom-rgba-v1", sha), sha, width = .32f, height = .16f)
        val document = EditDocument(creative = CreativeDocument(stickers = listOf(sticker)))
        assertEquals(document, EditDocumentCodec.decode(EditDocumentCodec.encode(document)))
        assertThrows(IllegalArgumentException::class.java) { sticker.copy(artworkSha256 = "5".repeat(64)) }
        assertThrows(IllegalArgumentException::class.java) { RegularStickerRef("custom-rgba-v1", "1f951") }
    }

    private fun layer(id: String, asset: String, digest: Char) =
        StickerOverlay(UUID.fromString(id), RegularStickerRef("fluent-3d-v1", asset), digest.toString().repeat(64))
}

package com.greenezone.gzphotoeditor.editor

import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RegularFrameCodecTest {
    @Test fun frameAndShapeOrderKeepsLegacyBytesAndRejectsInvalidReferences() {
        val shape = ShapeOverlay(x = .15f, width = .28f, height = .5f, color = 0xff00ff00.toInt(), filled = true)
        val frame = RegularFrame(color = 0xffff0000.toInt(), width = .1f, inset = .05f)
        val legacy = EditDocument(crop = CropRatio.FREE, cropFrame = CropFrame(.1f, .25f, .6f, .75f),
            creative = CreativeDocument(shapes = listOf(shape), frame = frame))
        val legacyBytes = EditDocumentCodec.encode(legacy)
        val legacySha = MessageDigest.getInstance("SHA-256").digest(legacyBytes.toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        // Canonical #428 Frame v9 bytes computed from the pinned field layout and fixture values.
        assertEquals("408cfae4cd1f469b39f9f40c8195a8aab0ef6b87a420cfbc6bb98cbc6ad32e80", legacySha)
        val reopened = requireNotNull(EditDocumentCodec.decode(legacyBytes))
        assertEquals(legacy, reopened)
        assertEquals(legacyBytes, EditDocumentCodec.encode(reopened))

        val before = legacy.creative.placeFrameBehind(0)
        val frameId = requireNotNull(before.frame?.id)
        val shapeId = requireNotNull(before.shapes.single().id)
        assertNotEquals(frameId, shapeId)
        assertEquals(shapeId, before.shapeInFrontOfFrame)
        val ordered = legacy.copy(creative = before, horizontalUpright = .2f, edgeLightening = .3f)
        val bytes = EditDocumentCodec.encode(ordered)
        assertTrue(bytes.lines().contains("version=27"))
        assertTrue(bytes.lines().contains("creative.frameShapeOrder.layout=26"))
        assertEquals(ordered, EditDocumentCodec.decode(bytes))
        val order = "creative.frameShapeOrder=F:$frameId,S:$shapeId"
        assertTrue(bytes.lines().contains(order))
        assertNull(EditDocumentCodec.decode(bytes.replace(order, "creative.frameShapeOrder=F:$frameId,S:$frameId")))
        assertNull(EditDocumentCodec.decode(bytes.replace(order, "creative.frameShapeOrder=F:$frameId")))
        assertNull(EditDocumentCodec.decode(bytes + "\n" + order))

        val front = before.bringFrameToFront()
        assertNull(front.shapeInFrontOfFrame)
        assertEquals(frameId, front.frame?.id)
        assertEquals(shapeId, front.shapes.single().id)
        val frontRecipe = ordered.copy(creative = front)
        assertEquals(frontRecipe, EditDocumentCodec.decode(EditDocumentCodec.encode(frontRecipe)))

        val duplicate = before.withShapes(before.shapes + before.shapes.single().copy(id = null))
        val other = duplicate.shapes.last()
        assertNotNull(other.id)
        assertNotEquals(shapeId, other.id)
        val reordered = duplicate.withShapes(duplicate.shapes.reversed())
        assertEquals(other.id, reordered.shapeInFrontOfFrame)
        val removed = reordered.withShapes(listOf(reordered.shapes.last()))
        assertEquals(shapeId, removed.shapeInFrontOfFrame)
        val noFrame = removed.withFrame(null)
        assertNull(noFrame.shapeInFrontOfFrame)
        assertEquals(shapeId, noFrame.shapes.single().id)
        assertNotEquals(frameId, noFrame.withFrame(frame).frame?.id)

        val legacyClear = legacy.creative.copy(strokes = listOf(InkStroke(listOf(BrushPoint(.3f, .4f)), erase = true)))
        assertSame(legacyClear, legacyClear.placeFrameBehind(0))
    }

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

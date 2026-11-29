package com.greenezone.gzphotoeditor.editor

import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class RegularTextArcTest {
    @Test fun signedCircularBaselineHasRealChordArcLengthAndOppositeTangents() {
        val radius = 60f * sqrt(2f)
        val offset = (radius - 60f) / 2f
        val positive = RegularTextArcLayout(120f, 90f)
        val negative = RegularTextArcLayout(120f, -90f)
        assertEquals(radius * (Math.PI / 2.0).toFloat(), positive.length, .0001f)
        assertEquals(-offset, positive.pose(0f).y, .0001f)
        assertEquals(offset, negative.pose(0f).y, .0001f)
        val left = positive.pose(-positive.length / 2f)
        val right = positive.pose(positive.length / 2f)
        val negativeRight = negative.pose(negative.length / 2f)
        assertEquals(-60f, left.x, .0001f)
        assertEquals(60f, right.x, .0001f)
        assertEquals(offset, left.y, .0001f)
        assertEquals(-45f, left.degrees, .0001f)
        assertEquals(45f, right.degrees, .0001f)
        assertEquals(-offset, negativeRight.y, .0001f)
        assertEquals(-45f, negativeRight.degrees, .0001f)
        assertEquals(RegularTextArcLayout.Pose(44f, 0f, 0f), RegularTextArcLayout(120f, 0f).pose(44f))
    }

    @Test fun optionalArcCodecKeepsLegacyTextAndAnchoredPrivacyExactAndRejectsInvalidArcs() {
        val layer = TextOverlay(content = "Café\nPath", font = TextFont.SERIF, italic = true,
            color = 0xffab2211.toInt(), width = .62f, letterSpacing = .12f)
        val legacy = EditDocument(creative = CreativeDocument(text = listOf(layer)))
        val old = EditDocumentCodec.encode(legacy)
        assertTrue(old.lineSequence().contains("version=1"))
        assertFalse(old.lineSequence().any { it.startsWith("creative.text.0.arc") })
        assertEquals(old, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(old))))

        val anchored = legacy.copy(privacy = listOf(
            PrivacyEdit(kind = PrivacyKind.BLACK_BAR, authoringGeometry = PhotoGeometry.from(EditDocument(quarterTurns = 1)))
        ))
        val anchorBytes = EditDocumentCodec.encode(anchored)
        assertTrue(anchorBytes.lineSequence().contains("version=2"))
        val curved = layer.copy(arc = TextArc(-105f, .27f))
        val edited = anchored.copy(creative = CreativeDocument(text = listOf(curved, layer.copy(content = "Straight"))))
        val encoded = EditDocumentCodec.encode(edited)
        assertTrue(encoded.lineSequence().contains("version=6"))
        assertEquals(edited, EditDocumentCodec.decode(encoded))
        val arc = "creative.text.0.arc=" + requireNotNull(curved.arc).wire()
        assertNull(EditDocumentCodec.decode(encoded.replace(arc, "creative.text.0.arc=2143289344,0")))
        assertNull(EditDocumentCodec.decode(encoded.replace("creative.text.0.arc", "creative.text.5.arc")))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=6", "version=2")))
        assertNull(EditDocumentCodec.decode(encoded + "\n" + arc))
        assertNull(EditDocumentCodec.decode(encoded.replace(arc + "\n", "")))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(edited.copy(precisionProfile = RegularProfileEdits(RegularWorkingProfile.DISPLAY_P3)))
        }
    }
}

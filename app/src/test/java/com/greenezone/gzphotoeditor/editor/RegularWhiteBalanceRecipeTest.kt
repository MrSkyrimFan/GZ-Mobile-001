package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularWhiteBalanceRecipeTest {
    @Test fun optionalWhiteBalancePreservesPreviousTypedWiresAndCanCombineWithStraighten() {
        val prior = EditDocument(
            grade = Grade(exposure = .2f),
            precisionPerspective = RegularPerspectiveEdits(vertical = -.1f, horizontal = .2f, straighten = -13.5f),
            precisionLens = RegularLensEdits(edgeLight = -.2f),
            precisionDetail = RegularDetailEdits(colorNoise = .3f),
            precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3)
        )
        val changed = prior.copy(precisionWhiteBalance = RegularWhiteBalanceEdits(.75f, -.4f))
        val before = EditDocumentCodec.encode(prior)
        val encoded = EditDocumentCodec.encode(changed)
        val wb = "precision.whiteBalance=" + changed.precisionWhiteBalance.wire()
        assertTrue(before.lineSequence().contains("version=16"))
        assertTrue(encoded.lineSequence().contains("version=17"))
        assertEquals(before, encoded.replace("\n" + wb, "").replace("version=17", "version=16"))
        assertEquals(prior, EditDocumentCodec.decode(before))
        assertEquals(changed, EditDocumentCodec.decode(encoded))
        val prefix = "Y29udGVudDovL2ZpeHR1cmUvaGlnaC1iaXQ\n"
        assertEquals(changed, EditDocumentCodec.decodeSelectedRecipe(prefix + encoded, prefix.length))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(prefix + encoded + "\nunknown=trailer", prefix.length))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=17", "version=16")))
        assertNull(EditDocumentCodec.decode(before.replace("version=16", "version=17")))
    }

    @Test fun standaloneWhiteBalanceRejectsDuplicateOrNeutralWireAndLeavesLegacyGradeAvailable() {
        val edit = EditDocument(precisionWhiteBalance = RegularWhiteBalanceEdits(1f, -.5f))
        val encoded = EditDocumentCodec.encode(edit)
        val field = "precision.whiteBalance=1065353216,-1090519040"
        assertTrue(encoded.lineSequence().contains(field))
        assertEquals(edit, EditDocumentCodec.decode(encoded))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, field + "\n" + field)))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.whiteBalance=0,0")))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.whiteBalance=2143289344,0")))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=17", "version=1")))

        val legacy = EditDocument(grade = Grade(temperature = .3f, tint = -.25f))
        val old = EditDocumentCodec.encode(legacy)
        assertTrue(old.lineSequence().contains("version=1"))
        assertEquals(legacy, EditDocumentCodec.decode(old))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(edit.copy(grade = legacy.grade))
        }
    }
}

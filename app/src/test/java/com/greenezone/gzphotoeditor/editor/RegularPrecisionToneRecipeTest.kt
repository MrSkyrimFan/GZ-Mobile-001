package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionToneRecipeTest {
    @Test fun version18CoexistsWithEarlierPrecisionEditsAndRetainsTheExactOldNeutralEncoding() {
        val previous = EditDocument(
            grade = Grade(exposure = -.25f),
            precisionLens = RegularLensEdits(redShift = .15f),
            precisionDetail = RegularDetailEdits(sharpen = .3f),
            precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3),
            precisionPerspective = RegularPerspectiveEdits(vertical = .25f, horizontal = -.5f, straighten = 12f),
            precisionWhiteBalance = RegularWhiteBalanceEdits(.2f, -.4f)
        )
        val changed = previous.copy(precisionTone = RegularPrecisionToneEdits(-.75f, .75f))
        val old = EditDocumentCodec.encode(previous)
        val encoded = EditDocumentCodec.encode(changed)
        val field = "precision.tone=" + changed.precisionTone.wire()
        assertTrue(old.lineSequence().contains("version=17"))
        assertTrue(encoded.lineSequence().contains("version=18"))
        assertEquals(old, encoded.replace("\n" + field, "").replace("version=18", "version=17"))
        assertEquals(previous, EditDocumentCodec.decode(old))
        assertEquals(changed, EditDocumentCodec.decode(encoded))

        val prefix = "Y29udGVudDovL2ZpeHR1cmUvcmF3LnBuZw\n"
        assertEquals(changed, EditDocumentCodec.decodeSelectedRecipe(prefix + encoded, prefix.length))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(prefix + encoded + "\nunknown=trailing", prefix.length))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=18", "version=17")))
        assertNull(EditDocumentCodec.decode(old.replace("version=17", "version=18")))
    }

    @Test fun standaloneToneRejectsDuplicateNeutralOrOutOfRangeFieldsAndRetainsOrdinaryGrade() {
        val edited = EditDocument(precisionTone = RegularPrecisionToneEdits(highlightsEv = -.75f))
        val encoded = EditDocumentCodec.encode(edited)
        val field = "precision.tone=-1086324736,0"
        assertTrue(encoded.lineSequence().contains(field))
        assertEquals(edited, EditDocumentCodec.decode(encoded))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, field + "\n" + field)))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.tone=0,0")))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.tone=1065353216,0")))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=18", "version=1")))

        val ordinary = EditDocument(grade = Grade(highlights = .3f, shadows = -.4f))
        val legacy = EditDocumentCodec.encode(ordinary)
        assertTrue(legacy.lineSequence().contains("version=1"))
        assertEquals(ordinary, EditDocumentCodec.decode(legacy))
        assertThrows(IllegalArgumentException::class.java) { EditDocumentCodec.encode(edited.copy(grade = ordinary.grade)) }
    }
}

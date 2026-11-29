package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionCurveRecipeTest {
    @Test fun version19RetainsAllEarlierFieldsAndAcceptsOnlyTheCanonicalSelectedSuffix() {
        val previous = EditDocument(
            grade = Grade(exposure = -.25f),
            precisionLens = RegularLensEdits(redShift = .15f),
            precisionDetail = RegularDetailEdits(sharpen = .3f),
            precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3),
            precisionPerspective = RegularPerspectiveEdits(vertical = .25f, horizontal = -.5f, straighten = 12f),
            precisionWhiteBalance = RegularWhiteBalanceEdits(.2f, -.4f),
            precisionTone = RegularPrecisionToneEdits(-.75f, .75f)
        )
        val changed = previous.copy(precisionCurve = RegularPrecisionCurveEdits(.5f, .5f, .75f))
        val old = EditDocumentCodec.encode(previous)
        val encoded = EditDocumentCodec.encode(changed)
        val field = "precision.masterCurve=1056964608,1056964608,1061158912"
        assertTrue(old.lineSequence().contains("version=18"))
        assertTrue(encoded.lineSequence().contains(field))
        assertTrue(encoded.lineSequence().contains("version=19"))
        assertEquals(old, encoded.replace("\n$field", "").replace("version=19", "version=18"))
        assertEquals(previous, EditDocumentCodec.decode(old))
        assertEquals(changed, EditDocumentCodec.decode(encoded))

        val prefix = "Y29udGVudDovL2ZpeHR1cmUvcmF3LnBuZw\n"
        assertEquals(changed, EditDocumentCodec.decodeSelectedRecipe(prefix + encoded, prefix.length))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(prefix + encoded + "\nunknown=trailing", prefix.length))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(prefix + encoded + "\n", prefix.length))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=19", "version=18")))
        assertNull(EditDocumentCodec.decode(old.replace("version=18", "version=19")))
    }

    @Test fun standaloneMasterCurveRejectsDuplicateNeutralOrUnorderedKnotsAndRetainsLegacyCurves() {
        val edited = EditDocument(precisionCurve = RegularPrecisionCurveEdits(.5f, .5f, .75f))
        val encoded = EditDocumentCodec.encode(edited)
        val field = "precision.masterCurve=1056964608,1056964608,1061158912"
        assertTrue(encoded.lineSequence().contains(field))
        assertEquals(edited, EditDocumentCodec.decode(encoded))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "$field\n$field")))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.masterCurve=1048576000,1056964608,1061158912")))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.masterCurve=1061158912,1056964608,1061158912")))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=19", "version=1")))

        val ordinary = EditDocument(grade = Grade(masterCurve = CurvePoints(listOf(0f, .3f, .6f, .7f, 1f))))
        val legacy = EditDocumentCodec.encode(ordinary)
        assertTrue(legacy.lineSequence().contains("version=1"))
        assertEquals(ordinary, EditDocumentCodec.decode(legacy))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(edited.copy(grade = ordinary.grade))
        }
    }
}

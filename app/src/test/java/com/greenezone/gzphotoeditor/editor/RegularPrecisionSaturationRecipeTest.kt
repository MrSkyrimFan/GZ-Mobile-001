package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionSaturationRecipeTest {
    @Test fun v20ExtendsCanonicalV16ThroughV19WithoutChangingAnyEarlierWireBytes() {
        val straighten = EditDocument(
            grade = Grade(exposure = -.25f),
            precisionLens = RegularLensEdits(redShift = .15f),
            precisionDetail = RegularDetailEdits(sharpen = .3f),
            precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3),
            precisionPerspective = RegularPerspectiveEdits(vertical = .25f, horizontal = -.5f, straighten = 12f)
        )
        val whiteBalance = straighten.copy(precisionWhiteBalance = RegularWhiteBalanceEdits(.2f, -.4f))
        val tone = whiteBalance.copy(precisionTone = RegularPrecisionToneEdits(-.75f, .75f))
        val curve = tone.copy(precisionCurve = RegularPrecisionCurveEdits(.5f, .5f, .75f))
        val prefix = "Y29udGVudDovL2ZpeHR1cmUvcmF3LnBuZw\n"
        for ((index, previous) in listOf(straighten, whiteBalance, tone, curve).withIndex()) {
            val version = 16 + index
            val exactOld = EditDocumentCodec.encode(previous)
            assertTrue(exactOld.lineSequence().contains("version=$version"))
            val changed = previous.copy(precisionSaturation = RegularPrecisionSaturationEdits(1f))
            val encoded = EditDocumentCodec.encode(changed)
            val field = "precision.saturation=1065353216"
            assertTrue(encoded.lineSequence().contains(field))
            assertTrue(encoded.lineSequence().contains("version=20"))
            assertEquals(exactOld, encoded.replace("\n$field", "").replace("version=20", "version=$version"))
            assertEquals(exactOld, EditDocumentCodec.encode(EditDocumentCodec.decode(exactOld)!!))
            assertEquals(changed, EditDocumentCodec.decode(encoded))
            assertEquals(changed, EditDocumentCodec.decodeSelectedRecipe(prefix + encoded, prefix.length))
            assertNull(EditDocumentCodec.decodeSelectedRecipe(prefix + encoded + "\n", prefix.length))
            assertNull(EditDocumentCodec.decode(encoded.replace("version=20", "version=$version")))
            assertNull(EditDocumentCodec.decode(exactOld.replace("version=$version", "version=20")))
        }
    }

    @Test fun v20RejectsDuplicateWrongSignOrNoncanonicalWireAndKeepsOrdinaryGradeSaturation() {
        val edit = EditDocument(precisionSaturation = RegularPrecisionSaturationEdits(-1f))
        val encoded = EditDocumentCodec.encode(edit)
        val field = "precision.saturation=-1082130432"
        assertTrue(encoded.lineSequence().contains(field))
        assertEquals(edit, EditDocumentCodec.decode(encoded))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "$field\n$field")))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.saturation=0")))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.saturation=-2147483648")))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.saturation=1065353217")))
        assertNull(EditDocumentCodec.decode(encoded.replace(field, "precision.saturation=-01082130432")))
        assertNull(EditDocumentCodec.decode(encoded.replace("version=20", "version=1")))
        assertTrue(encoded.lineSequence().contains("control.Contrast=0.0"))
        val unrelated = encoded.replace("control.Contrast=0.0", "control.Contrast=0.4")
        val prefix = "Y29udGVudDovL2ZpeHR1cmUvcmF3LnBuZw\n"
        assertNull(EditDocumentCodec.decode(unrelated))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(prefix + unrelated, prefix.length))

        val ordinary = EditDocument(grade = Grade(saturation = .4f))
        val legacy = EditDocumentCodec.encode(ordinary)
        assertTrue(legacy.lineSequence().contains("version=1"))
        assertEquals(ordinary, EditDocumentCodec.decode(legacy))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(edit.copy(grade = ordinary.grade))
        }
    }
}

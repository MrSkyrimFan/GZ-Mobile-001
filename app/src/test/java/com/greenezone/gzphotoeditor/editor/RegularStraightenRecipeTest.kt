package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularStraightenRecipeTest {
    @Test fun newWireCarriesExistingCalibrationProfileDetailAndBothUprightValues() {
        val calibration = RegularLensProfile("1a".repeat(32), 5, 5, 6.0, 5.0, 2.0, 1.5,
            -.12, .015, .008, -.004, -.001)
        val old = EditDocument(
            grade = Grade(exposure = .25f),
            precisionLens = RegularLensEdits(edgeLight = .1f, calibrationProfile = calibration),
            precisionDetail = RegularDetailEdits(luminanceNoise = .25f, sharpen = .4f),
            precisionProfile = RegularProfileEdits(assignedSource = RegularWorkingProfile.DISPLAY_P3),
            precisionPerspective = RegularPerspectiveEdits(vertical = -.2f, horizontal = .25f)
        )
        val revised = old.copy(precisionPerspective = old.precisionPerspective.copy(straighten = -13.5f))
        val earlier = EditDocumentCodec.encode(old)
        val current = EditDocumentCodec.encode(revised)
        val key = "precision.perspective="
        val oldPerspective = key + old.precisionPerspective.wire()
        val newPerspective = key + revised.precisionPerspective.wire()
        assertTrue(earlier.lineSequence().contains("version=13"))
        assertTrue(current.lineSequence().contains("version=16"))
        assertEquals(earlier, current.replace("version=16", "version=13").replace(newPerspective, oldPerspective))
        assertEquals(old, EditDocumentCodec.decode(earlier))
        assertEquals(revised, EditDocumentCodec.decode(current))
        assertNull(EditDocumentCodec.decode(current.replace("version=16", "version=13")))
        assertNull(EditDocumentCodec.decode(earlier.replace("version=13", "version=16")))
        val recordPrefix = "Y29udGVudDovL2ZpeHR1cmUvcmF3\n"
        assertEquals(revised, EditDocumentCodec.decodeSelectedRecipe(recordPrefix + current, recordPrefix.length))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(recordPrefix + current + "\nunknown=1", recordPrefix.length))
    }

    @Test fun olderPerspectiveFormsRemainCanonicalAndTheNewAngleIsRequiredOnlyInVersion16() {
        val old = EditDocument(precisionPerspective = RegularPerspectiveEdits(vertical = .25f))
        val horizontal = old.copy(precisionPerspective = old.precisionPerspective.copy(horizontal = -.5f))
        val rotated = EditDocument(precisionPerspective = RegularPerspectiveEdits(straighten = 15f))
        for ((recipe, version) in listOf(old to 10, horizontal to 11, rotated to 16)) {
            val text = EditDocumentCodec.encode(recipe)
            assertTrue(text.lineSequence().contains("version=$version"))
            assertEquals(recipe, EditDocumentCodec.decode(text))
            assertEquals(recipe.precisionPerspective, RegularPerspectiveEdits.read(recipe.precisionPerspective.wire()))
        }
        val text = EditDocumentCodec.encode(rotated)
        val field = "precision.perspective=0,0,1097859072"
        assertTrue(text.lineSequence().contains(field))
        assertNull(EditDocumentCodec.decode(text.replace(field, "precision.perspective=0,0,0")))
        assertNull(EditDocumentCodec.decode(text.replace(field, "precision.perspective=0,0,1098907648"))) // 16°
        assertNull(EditDocumentCodec.decode(text.replace(field, "precision.perspective=0,0,2143289344")))
        assertNull(EditDocumentCodec.decode(text.replace(field, field + "\n" + field)))
        assertNull(EditDocumentCodec.decode(text.replace("version=16", "version=10")))
        assertNull(EditDocumentCodec.decode(text.replace("version=16", "version=11")))
        assertNull(RegularPerspectiveEdits.read("0,0,-2147483648"))
        assertThrows(IllegalArgumentException::class.java) { RegularPerspectiveEdits(straighten = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { RegularPerspectiveEdits(straighten = -15.01f) }
    }
}

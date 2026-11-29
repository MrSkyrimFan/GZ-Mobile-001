package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularLensProfileTest {
    private val profile = RegularLensProfile("1a".repeat(32), 5, 5, 6.0, 5.0, 2.0, 1.5,
        -.12, .015, .008, -.004, -.001)

    @Test fun exactPixelCenterModelPullsTheExpectedOriginalLattice() {
        val calibration = profile.calibration(5, 5)
        assertEquals(.5, calibration.centerX, 0.0)
        assertEquals(.4, calibration.centerY, 0.0)
        assertThrows(IllegalArgumentException::class.java) { profile.calibration(5, 6) }
        val optics = RegularOptics(5, 5, hasAlpha = false, calibration = calibration) { y, row ->
            for (x in 0..4) {
                row[x * 3] = x / 8f + y / 16f
                row[x * 3 + 1] = y / 8f
                row[x * 3 + 2] = .25f
            }
        }
        val row = FloatArray(15)
        optics.writeRow(0, row)
        // Independent pinhole map: destination (1,0) draws original (1.014567, .030801).
        // Linear bilinear interpolation of these planar inputs equals evaluating at that point.
        assertEquals(1.014567f / 8 + .030801f / 16, row[3], 0.000001f)
        assertEquals(.030801f / 8, row[4], 0.000001f)
        assertEquals(.25f, row[5], 0f)
    }

    @Test fun nativeCalibrationCoexistsWithPriorPrecisionFamiliesAndKeepsOldWire() {
        val manual = RegularLensEdits(distortion = -.25f, edgeLight = .5f)
        val previous = EditDocument(
            grade = Grade(exposure = .5f), precisionLens = manual,
            precisionDetail = RegularDetailEdits(colorNoise = .4f),
            precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3),
            precisionPerspective = RegularPerspectiveEdits(vertical = .15f, horizontal = -.2f)
        )
        val old = EditDocumentCodec.encode(previous)
        assertTrue("version=11" in old.lineSequence())
        val current = previous.copy(precisionLens = manual.copy(calibrationProfile = profile))
        val native = EditDocumentCodec.encode(current)
        assertTrue("version=13" in native.lineSequence())
        assertEquals(current, EditDocumentCodec.decode(native))
        assertEquals(native, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(native))))
        assertEquals(old, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(old))))
        val withoutCalibration = current.copy(precisionLens = current.precisionLens.copy(calibrationProfile = null))
        assertEquals(previous, withoutCalibration)
        assertEquals(old, EditDocumentCodec.encode(withoutCalibration))

        val justifiedText = EditDocument(creative = CreativeDocument(text = listOf(
            TextOverlay(content = "Real paragraph", paragraph = TextParagraph(justified = true))
        )))
        val creative = EditDocumentCodec.encode(justifiedText)
        assertTrue("version=12" in creative.lineSequence())
        assertEquals(creative, EditDocumentCodec.encode(requireNotNull(EditDocumentCodec.decode(creative))))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(justifiedText.copy(precisionLens = current.precisionLens))
        }
    }

    @Test fun invalidOrAmbiguousNativeRecordsAreRejected() {
        val model = EditDocument(precisionLens = RegularLensEdits(calibrationProfile = profile))
        val wire = EditDocumentCodec.encode(model)
        val line = wire.lineSequence().single { it.startsWith("precision.lensCalibration=") }
        assertNull(EditDocumentCodec.decode(wire.replace("version=13", "version=3")))
        assertNull(EditDocumentCodec.decode(wire.replace("version=13", "version=12")))
        assertNull(EditDocumentCodec.decode(wire.replace("$line\n", "")))
        assertNull(EditDocumentCodec.decode("$wire\n$line"))
        assertNull(EditDocumentCodec.decode(wire.replace(profile.sha256, "g" + profile.sha256.drop(1))))
        assertNull(RegularLensProfile.read(profile.wire().replace(",5,5,", ",05,5,")))
        assertThrows(IllegalArgumentException::class.java) { profile.copy(focalX = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(tangent1 = .8) }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(radial1 = Double.NaN) }
    }
}

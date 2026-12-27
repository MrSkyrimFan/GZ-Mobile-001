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

    @Test fun syntheticPinholeRowsMatchIndependentLinearRgbCrops() {
        val fx = 4800.0
        val fy = 900.0
        val cx = 950.0
        val cy = 1850.0
        val tolerance = 1e-6

        fun verify(
            width: Int, height: Int, mx: Int, my: Int,
            k1: Double, k2: Double, p1: Double, p2: Double
        ) {
            // Synthetic identity only. The source is an affine RGB field on integer pixel centers.
            val lens = RegularLensProfile("ab".repeat(32), width, height, fx, fy, cx, cy,
                k1, k2, p1, p2, 0.0)
            val optics = RegularOptics(width, height, false, lens.calibration(width, height)) { y, row ->
                for (x in 0 until width) {
                    row[3 * x] = x / 8192f
                    row[3 * x + 1] = y / 8192f
                    row[3 * x + 2] = (x + 2 * y) / 16384f
                }
            }
            val output = FloatArray(width * 3)
            val centers = listOf(
                Triple("M", mx, my),
                Triple("C", cx.toInt(), cy.toInt()),
                Triple("D", width * 60 / 100, height * 33 / 100)
            )
            var sites = 0
            for ((label, centerX, centerY) in centers) {
                for (y in centerY - 1..centerY + 1) {
                    output.fill(Float.NaN)
                    optics.writeRow(y, output)
                    for (x in centerX - 1..centerX + 1) {
                        val site = "grid=${width}x$height M=($mx,$my) $label ($x,$y)"
                        assertTrue(site, x in 0 until width && y in 0 until height)
                        // Direct pixel-space displacement, independent of normalized sampler coordinates.
                        val a = (x - cx) / fx
                        val b = (y - cy) / fy
                        val r2 = a * a + b * b
                        val radial = r2 * (k1 + k2 * r2)
                        val sx = x + fx * (a * radial + 2 * p1 * a * b + p2 * (r2 + 2 * a * a))
                        val sy = y + fy * (b * radial + p1 * (r2 + 2 * b * b) + 2 * p2 * a * b)
                        assertTrue(site, sx.isFinite() && sy.isFinite() &&
                            sx >= 0.0 && sx < width - 1 && sy >= 0.0 && sy < height - 1)
                        // Bilinear interpolation preserves each plane inside the original grid.
                        val expected = doubleArrayOf(sx / 8192.0, sy / 8192.0, (sx + 2 * sy) / 16384.0)
                        for (channel in 0..2) {
                            val actual = output[3 * x + channel].toDouble()
                            assertTrue("$site channel=$channel", actual.isFinite() && expected[channel].isFinite())
                            assertEquals("$site channel=$channel", expected[channel], actual, tolerance)
                        }
                        if (x == centerX && y == centerY) {
                            when (label) {
                                "M" -> {
                                    assertEquals(site, x + 1.0, sx, 1e-9)
                                    assertEquals(site, y.toDouble(), sy, 1e-9)
                                }
                                "C" -> {
                                    assertEquals(site, x.toDouble(), sx, 1e-9)
                                    assertEquals(site, y.toDouble(), sy, 1e-9)
                                }
                                "D" -> {
                                    // Both identity and a uniform (+1, 0) shift leave green at y/8192.
                                    val green = output[3 * x + 1].toDouble()
                                    assertTrue(site, kotlin.math.abs(green - y / 8192.0) > tolerance)
                                }
                            }
                        }
                        sites++
                    }
                }
            }
            assertEquals(27, sites)
        }

        verify(3888, 2592, 1921, 204, 0.0014402182003656742, -0.0002247107764434459,
            0.000418666241904183, 0.000015224008856753374)
        verify(3504, 2336, 1713, 1181, 0.0049320865306631155, -0.0007586674433459487,
            0.001162598006555639, 0.0001119393350906612)
        verify(3888, 2592, 1911, 977, 0.002735121252540944, -0.000403154371573713,
            0.0007845098895652993, 0.00005044881952682708)
        verify(3504, 2336, 1713, 1150, 0.004502464081777592, -0.0006795113293902619,
            0.0010995179317805426, 0.0001058657468099509)
    }

    @Test fun syntheticPinholeRowsResolveHalfPixelOriginErrorsAtM() {
        fun verify(
            width: Int, height: Int, mx: Int, my: Int,
            k1: Double, k2: Double, p1: Double, p2: Double
        ) {
            val lens = RegularLensProfile("ab".repeat(32), width, height,
                4800.0, 900.0, 950.0, 1850.0, k1, k2, p1, p2, 0.0)
            val optics = RegularOptics(width, height, false, lens.calibration(width, height)) { y, row ->
                // Keep the full bilinear neighborhood of (mx + 1, my) on exact binary ramps.
                val green = .5f + (y - my).coerceIn(-64, 64) / 256f
                for (x in 0 until width) {
                    row[3 * x] = .5f + (x - mx).coerceIn(-64, 64) / 256f
                    row[3 * x + 1] = green
                    row[3 * x + 2] = .25f
                }
            }
            val output = FloatArray(3 * width) { Float.NaN }
            optics.writeRow(my, output)
            // All four independent maps at M have displacement (+1, 0) in source pixels.
            val site = "grid=${width}x$height M=($mx,$my)"
            val red = output[3 * mx].toDouble()
            val green = output[3 * mx + 1].toDouble()
            val blue = output[3 * mx + 2].toDouble()
            assertTrue(site, red.isFinite() && green.isFinite() && blue.isFinite())
            assertEquals("$site red", .50390625, red, 1e-6)
            assertEquals("$site green", .5, green, 1e-6)
            assertEquals("$site blue", .25, blue, 1e-6)
        }

        verify(3888, 2592, 1921, 204, 0.0014402182003656742, -0.0002247107764434459,
            0.000418666241904183, 0.000015224008856753374)
        verify(3504, 2336, 1713, 1181, 0.0049320865306631155, -0.0007586674433459487,
            0.001162598006555639, 0.0001119393350906612)
        verify(3888, 2592, 1911, 977, 0.002735121252540944, -0.000403154371573713,
            0.0007845098895652993, 0.00005044881952682708)
        verify(3504, 2336, 1713, 1150, 0.004502464081777592, -0.0006795113293902619,
            0.0010995179317805426, 0.0001058657468099509)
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

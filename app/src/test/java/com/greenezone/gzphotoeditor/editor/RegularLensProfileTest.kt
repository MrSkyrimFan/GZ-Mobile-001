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

    // The second pinhole vector above, on the full developed lattice. Only
    // the observations use a 640 x 480 window with origin (1760, 512).
    private val edgeProfile = RegularLensProfile(
        "c8540c4ac4c304a6cbb8dc3d9a637fef90100c25274ec9de792c21fae1fdf148",
        3504, 2336, 4800.0, 900.0, 950.0, 1850.0,
        0.0049320865306631155, -0.0007586674433459487, 0.001162598006555639, 0.0001119393350906612, 0.0
    )

    private fun edgeSampler(signal: (Int, Int, Int) -> Float): RegularOptics {
        val width = edgeProfile.width
        val height = edgeProfile.height
        return RegularOptics(width, height, false, edgeProfile.calibration(width, height)) { y, row ->
            for (x in 0 until width) for (c in 0..2) row[3 * x + c] = signal(x - 1760, y - 512, c)
        }
    }

    // Independent pixel-space pinhole map and four-corner interpolation,
    // frozen before sampling. Each row lists five edges in increasing x.
    // Per edge: RGB crossings, then each channel at its own nearest integer x.
    private val edgeReferences = listOf(
        48 to arrayOf(
            doubleArrayOf(13.789921, 15.035521, 15.782412, 0.574218475, 0.492281591, 0.589644419),
            doubleArrayOf(117.387634, 118.588183, 119.379636, 0.633553168, 0.405116190, 0.652515297),
            doubleArrayOf(220.957414, 222.203456, 222.949500, 0.514829960, 0.449153403, 0.520665226),
            doubleArrayOf(324.552989, 325.759118, 326.544930, 0.344168090, 0.446086306, 0.315033695),
            doubleArrayOf(428.115714, 429.335286, 430.106899, 0.461082591, 0.418509890, 0.458087190)
        ),
        129 to arrayOf(
            doubleArrayOf(39.463678, 40.712126, 41.457548, 0.332967295, 0.567221366, 0.307160198),
            doubleArrayOf(143.122506, 144.387335, 145.114151, 0.538296095, 0.587093061, 0.541396630),
            doubleArrayOf(246.667344, 247.942406, 248.659691, 0.609414452, 0.511399417, 0.630998092),
            doubleArrayOf(350.318871, 351.565727, 352.312435, 0.616312654, 0.393248206, 0.632280775),
            doubleArrayOf(453.876280, 455.177585, 455.866895, 0.537609971, 0.463570800, 0.547369868)
        ),
        223 to arrayOf(
            doubleArrayOf(69.406648, 70.605672, 71.399923, 0.360202804, 0.591908652, 0.339723486),
            doubleArrayOf(173.037313, 174.268188, 175.029775, 0.512279057, 0.565927300, 0.511420913),
            doubleArrayOf(276.691553, 277.914405, 278.684982, 0.610060960, 0.519237336, 0.631031052),
            doubleArrayOf(380.329709, 381.529150, 382.322301, 0.612189686, 0.388176403, 0.627818170),
            doubleArrayOf(483.922584, 485.169505, 485.915307, 0.526911870, 0.457760310, 0.534572378)
        ),
        312 to arrayOf(
            doubleArrayOf(97.756603, 98.994210, 99.751263, 0.590117400, 0.501274447, 0.607343812),
            doubleArrayOf(201.461452, 202.662560, 203.455388, 0.662128373, 0.423140612, 0.686459830),
            doubleArrayOf(305.122139, 306.341656, 307.115075, 0.459678825, 0.419858780, 0.455737146),
            doubleArrayOf(408.779621, 410.023132, 410.773905, 0.417837418, 0.505257195, 0.401770302),
            doubleArrayOf(512.459539, 513.661517, 514.452868, 0.339540590, 0.577395710, 0.315770327)
        ),
        408 to arrayOf(
            doubleArrayOf(128.356677, 129.562498, 130.351550, 0.372185640, 0.600289449, 0.353037081),
            doubleArrayOf(232.082441, 233.311894, 234.076998, 0.529374448, 0.576356888, 0.532002759),
            doubleArrayOf(335.801930, 337.051785, 337.796503, 0.572295333, 0.488791907, 0.586647881),
            doubleArrayOf(439.511868, 440.717307, 441.506114, 0.323033008, 0.437139519, 0.291142371),
            doubleArrayOf(543.201737, 544.412500, 545.195531, 0.427750317, 0.401560777, 0.418326065)
        )
    )

    private fun checkLevel(x: Int, y: Int, c: Int, expected: Double, actual: Double) {
        check(actual.isFinite() && kotlin.math.abs(expected - actual) <= .00035) {
            "Local ($x,$y) channel=$c expected=$expected actual=$actual"
        }
    }

    @Test fun calibratedSlantedEdgesResolveAllFiveCrossingsAndLocalColor() {
        val offsets = doubleArrayOf(-1.25, 0.0, .75)
        val amplitudes = doubleArrayOf(.75, .5, .875)
        val optics = edgeSampler { x, y, c ->
            var level = 0.0
            for (k in 0..4) {
                val center = 80 + 104 * k + 5.0 * (y - 240) / 16 + offsets[c]
                val step = (.5 + (x - center) / 2).coerceIn(0.0, 1.0)
                level += if (k % 2 == 0) step else -step
            }
            (.5 + amplitudes[c] * (level - .5)).toFloat()
        }
        val row = FloatArray(edgeProfile.width * 3)
        fun sample(x: Int, c: Int) = row[(x + 1760) * 3 + c].toDouble()
        var checked = 0
        for ((y, references) in edgeReferences) {
            row.fill(Float.NaN)
            optics.writeRow(y + 512, row)
            for (c in 0..2) {
                var edge = 0
                var left = sample(0, c)
                check(left.isFinite() && left < .5) { "Left edge y=$y channel=$c actual=$left" }
                for (x in 1 until 640) {
                    val right = sample(x, c)
                    // No reference endpoint is closer than .00127 to threshold.
                    check(right.isFinite() && right != .5) { "Ambiguous ($x,$y) channel=$c actual=$right" }
                    if ((left < .5) != (right < .5)) {
                        check(edge < 5 && (right > left) == (edge % 2 == 0)) {
                            "Unexpected crossing ($x,$y) channel=$c edge=$edge left=$left right=$right"
                        }
                        val expected = references[edge][c]
                        val actual = x - 1 + (.5 - left) / (right - left)
                        // Minimum reference step > .1979. A .00035 sample error
                        // contributes less than .002 pixels at that slope.
                        check(kotlin.math.abs(actual - expected) <= .002) {
                            "Crossing y=$y channel=$c edge=$edge expected=$expected actual=$actual"
                        }
                        val nearest = (expected + .5).toInt()
                        checkLevel(nearest, y, c, references[edge][3 + c], sample(nearest, c))
                        checked++
                        edge++
                    }
                    left = right
                }
                check(edge == 5) { "Crossings y=$y channel=$c expected=5 actual=$edge" }
            }
            if (y == 223) {
                val rgb = doubleArrayOf(.610060960, .294487677, .075598687)
                for (c in 0..2) checkLevel(277, y, c, rgb[c], sample(277, c))
            }
        }
        check(checked == 75) { "Expected 75 channel crossings, checked $checked" }
    }

    @Test fun calibratedMixedCornerRequiresBilinearWeightsOnBothAxes() {
        val optics = edgeSampler { x, y, c ->
            // Four integer quadrants. Both axes change within the footprint
            // of local (71,87), whose source is (75.2038440914,84.5873451037).
            val a = if (x >= 76) 1 else 0
            val b = if (y >= 85) 1 else 0
            when (c) {
                0 -> .125f + .75f * a * b
                1 -> .125f + .75f * (1 - a) * b
                else -> .875f - .75f * a * b
            }
        }
        val row = FloatArray(edgeProfile.width * 3) { Float.NaN }
        optics.writeRow(87 + 512, row)
        val rgb = arrayOf(
            doubleArrayOf(.125, .565632404, .875),
            doubleArrayOf(.214795122, .475713706, .785204878),
            doubleArrayOf(.565385169, .125, .434614831)
        )
        for (x in 70..72) for (c in 0..2) {
            checkLevel(x, 87, c, rgb[x - 70][c], row[(x + 1760) * 3 + c].toDouble())
        }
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

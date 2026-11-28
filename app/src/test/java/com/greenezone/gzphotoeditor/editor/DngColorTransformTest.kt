package com.greenezone.gzphotoeditor.editor

import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DngColorTransformTest {
    @Test fun exactD65CalibrationUndoesFrameBalanceOnceAndConvertsToP3() {
        // Independently solve sRGB's xy primary columns at D65 and apply
        // camera sensitivities .5, 1, .75 to those XYZ-to-camera rows.
        val matrix = listOf(
            1.6204849709522615, -.768691588785047, -.24930538014650178,
            -.9692436362808794, 1.87596750150772, .04155505740717562,
            .041722559772745235, -.1529827191667324, .792728635682159
        )
        val neutral = listOf(.5, 1.0, .75)
        val camera = floatArrayOf(-.25f, .5f, 1.25f, .375f, .375f, .375f)
        val srgb = DngColorTransform.fromSingleCalibration(matrix, neutral, DngColorTransform.Space.LINEAR_SRGB)
        val p3 = DngColorTransform.fromSingleCalibration(matrix, neutral, DngColorTransform.Space.LINEAR_DISPLAY_P3)
        assertEquals(.3127, srgb.sourceWhite.x, 1e-12)
        assertEquals(.3290, srgb.sourceWhite.y, 1e-12)
        assertArrayEquals(camera, convert(srgb, camera), 2e-7f)
        assertArrayEquals(floatArrayOf(
            -.116846477f, .475104351f, 1.170077973f,
            .375f, .375f, .375f
        ), convert(p3, camera), 2e-7f)
    }

    @Test fun adaptsAnIndependentNonD65WhiteWithoutClippingSceneRange() {
        val srgb = equalEnergy(DngColorTransform.Space.LINEAR_SRGB)
        val p3 = equalEnergy(DngColorTransform.Space.LINEAR_DISPLAY_P3)
        assertEquals(1.0 / 3, srgb.sourceWhite.x, 1e-12)
        assertEquals(1.0 / 3, srgb.sourceWhite.y, 1e-12)
        assertEquals(DngColorTransform.Space.LINEAR_DISPLAY_P3, p3.space)
        val camera = floatArrayOf(-.2f, .45f, 1.6f, .37f, .37f, .37f)

        // Pinned independent solve using ICC cone responses and W3C xy primary data.
        val rgb = convert(srgb, camera)
        assertArrayEquals(floatArrayOf(-2.147550460f, 1.142818647f, 1.732277060f, .37f, .37f, .37f),
            rgb, 3e-7f)
        assertArrayEquals(floatArrayOf(-1.563384806f, 1.033597480f, 1.623324119f, .37f, .37f, .37f),
            convert(p3, camera), 3e-7f)
        assertTrue(rgb[0] < 0f && rgb[1] > 1f && rgb[2] > 1f)
    }

    @Test fun calibratesTheActualDecodedDngSensorRowsWithIndependentKnownAnswers() {
        val bytes = Base64.getDecoder().decode(
            "SUkqAAgAAAAUAP4ABAABAAAAAAAAAAABBAABAAAABAAAAAEBBAABAAAABAAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAAAAYB" +
                "AwABAAAAI4AAABEBBAABAAAAbAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABAAAABcBBAABAAAAIAAAAI2C" +
                "AwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAOAAAA/gAAAB3GBAABAAAAAAQAACHG" +
                "CgAJAAAADAEAACjGBQADAAAAVAEAAFrGAwABAAAAFQAAAAAAAABFIFhZWiBmaXh0dXJlAAEAAAACAAAAAAAAAAEAAAAAAAAA" +
                "AQAAAAAAAAABAAAAAQAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAADAAAABAAAAAEAAAACAAAAAQAAAAEAAAADAAAA" +
                "BAAAAAABAAIAAQACAAIAAwACAAMAAQACAAEAAgACAAMAAgAD"
        )
        assertEquals("ec7cddee78bbb41c140b82fc885ec92ec21d7ced9eb37af6a688b1d2ede8ee96",
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) })
        val source = DngSensor.decode(bytes)
        assertEquals("E XYZ fixture", source.metadata.uniqueCameraModel)
        assertEquals(4, source.width)
        assertEquals(4, source.height)
        assertEquals(256, source.rawSample(0, 0))
        assertEquals(512, source.rawSample(1, 0))
        assertEquals(768, source.rawSample(1, 1))
        val expectedSrgb = floatArrayOf(.259903050f, .519882436f, 1.075484210f)
        val expectedP3 = floatArrayOf(.306059279f, .511252629f, 1.021327791f)
        val srgb = DngColorTransform.fromSingleCalibration(source.metadata.colorMatrix1, source.metadata.asShotNeutral,
            DngColorTransform.Space.LINEAR_SRGB)
        val p3 = DngColorTransform.fromSingleCalibration(source.metadata.colorMatrix1, source.metadata.asShotNeutral,
            DngColorTransform.Space.LINEAR_DISPLAY_P3)

        val boundSrgb = DngColorTransform.fromVerifiedFrame(source, DngColorTransform.Space.LINEAR_SRGB)
        val boundP3 = DngColorTransform.fromVerifiedFrame(source, DngColorTransform.Space.LINEAR_DISPLAY_P3)
        assertEquals(4, boundSrgb.width)
        assertEquals(4, boundSrgb.height)
        assertEquals(DngColorTransform.Space.LINEAR_DISPLAY_P3, boundP3.space)
        assertEquals(srgb.sourceWhite, boundSrgb.sourceWhite)
        for (y in 0 until source.height) {
            val camera = FloatArray(source.width * 3)
            source.writeCameraRgbRow(y, camera)
            assertArrayEquals(fourPixels(floatArrayOf(.5f, .5f, 1f)), camera, 1e-7f)
            assertArrayEquals(fourPixels(expectedSrgb), convert(srgb, camera), 2e-7f)
            assertArrayEquals(fourPixels(expectedP3), convert(p3, camera), 2e-7f)
            val s = FloatArray(boundSrgb.width * 3)
            val p = FloatArray(boundP3.width * 3)
            boundSrgb.writeLinearRgbRow(y, s)
            boundP3.writeLinearRgbRow(y, p)
            assertArrayEquals(fourPixels(expectedSrgb), s, 2e-7f)
            assertArrayEquals(fourPixels(expectedP3), p, 2e-7f)
        }
    }

    @Test fun rejectsSingularIllegitimateAndNonfiniteCalibration() {
        val output = DngColorTransform.Space.LINEAR_SRGB
        fun reject(matrix: List<Double>, neutral: List<Double> = listOf(.5, 1.0, .75)) {
            assertThrows(IllegalArgumentException::class.java) {
                DngColorTransform.fromSingleCalibration(matrix, neutral, output)
            }
        }
        reject(listOf(1.0))
        reject(diagonal(1.0, 1.0, 0.0))
        reject(diagonal(1.0, 1.0, 1e-10))
        reject(diagonal(Double.NaN, 1.0, 1.0))
        reject(diagonal(1.0, Double.POSITIVE_INFINITY, 1.0))
        reject(diagonal(-1.0, 1.0, 1.0)) // Invertible, with a physically invalid inferred white.
        reject(diagonal(1.0, 1.0, 1.0), listOf(.01, .01, 50.0)) // Negative Bradford cone response.
        reject(diagonal(1.0, 1.0, 1.0), listOf(1.0, 1.0))
        reject(diagonal(1.0, 1.0, 1.0), listOf(1.0, 0.0, 1.0))
        reject(diagonal(1.0, 1.0, 1.0), listOf(1.0, 1.0, Double.NaN))
    }

    @Test fun rowValidationAndCancellationLeaveTheDestinationUnchanged() {
        val transform = equalEnergy(DngColorTransform.Space.LINEAR_SRGB)
        val camera = floatArrayOf(.5f, .5f, 1f, .37f, .37f, .37f)
        val destination = FloatArray(8) { -91f }
        val sentinel = destination.copyOf()
        val cancel = CancellationException("Superseded DNG row")
        var checks = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            transform.writeLinearRgbRow(camera, destination) { if (++checks == 3) throw cancel }
        })
        for (invalid in listOf(
            camera.copyOf().apply { this[5] = Float.NaN },
            floatArrayOf(Float.MAX_VALUE, 0f, 0f),
            FloatArray(4), FloatArray(3 * (DngSensor.MAX_EDGE + 1))
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                transform.writeLinearRgbRow(invalid, destination)
            }
        }
        assertArrayEquals(sentinel, destination, 0f)

        transform.writeLinearRgbRow(camera, destination)
        assertArrayEquals(floatArrayOf(.259903050f, .519882436f, 1.075484210f, .37f, .37f, .37f, -91f, -91f),
            destination, 2e-7f)
        transform.writeLinearRgbRow(camera, camera)
        assertArrayEquals(destination.copyOf(camera.size), camera, 0f)
    }

    private fun equalEnergy(space: DngColorTransform.Space): DngColorTransform =
        DngColorTransform.fromSingleCalibration(diagonal(.5, 1.0, .75), listOf(.5, 1.0, .75), space)

    private fun diagonal(r: Double, g: Double, b: Double): List<Double> =
        listOf(r, 0.0, 0.0, 0.0, g, 0.0, 0.0, 0.0, b)

    private fun convert(transform: DngColorTransform, source: FloatArray): FloatArray =
        FloatArray(source.size).also { transform.writeLinearRgbRow(source, it) }

    private fun fourPixels(rgb: FloatArray): FloatArray = FloatArray(12) { rgb[it % 3] }
}

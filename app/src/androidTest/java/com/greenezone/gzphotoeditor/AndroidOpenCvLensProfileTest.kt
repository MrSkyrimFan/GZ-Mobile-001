package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.OpenCvLensProfile
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidOpenCvLensProfileTest {
    private val pinhole = """
        {
            "image_width": 5,
            "image_height": 5,
            "fisheye_model": false,
            "camera_matrix": {"rows": 3, "cols": 3, "dt": "d",
                "data": [6, 0, 2, 0, 5, 1.5, 0, 0, 1]},
            "distortion_coefficients": {"type_id": "opencv-matrix", "rows": 4, "cols": 1, "dt": "f",
                "data": [-0.12, 0.015, 0.008, -0.004]},
            "per_view_reprojection_errors": {"rows": 2, "cols": 1, "data": [0.12, 0.08]}
        }
    """.trimIndent()

    @Test fun exactFileStorageJsonReadDoesNotCloseTheBorrowedSource() {
        val source = (pinhole + "\n").toByteArray(Charsets.UTF_8)
        var closed = false
        val borrowed = object : ByteArrayInputStream(source) {
            override fun close() { closed = true }
        }
        val result = OpenCvLensProfile.read(borrowed, 5, 5)
        assertFalse(closed)
        assertEquals(-1, borrowed.read())
        assertEquals(MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it.toInt() and 255) }, result.sha256)
        assertEquals(6.0, result.focalX, 0.0)
        assertEquals(1.5, result.centerY, 0.0)
        assertEquals(-.12f.toDouble(), result.radial1, 0.0)
        assertEquals(-.004f.toDouble(), result.tangent2, 0.0)
        assertEquals(0.0, result.radial3, 0.0)
    }

    @Test fun syntheticLensCalibrationRequiresBothOriginalGridDimensions() {
        val active = syntheticOpenCvGrid(3504, 2336)
        val raw = syntheticOpenCvGrid(3596, 2360)
        val widthOnly = syntheticOpenCvGrid(3596, 2336)
        val heightOnly = syntheticOpenCvGrid(3504, 2360)
        val grids = listOf(
            Triple(3504, 2336, active),
            Triple(3596, 2360, raw),
            Triple(3596, 2336, widthOnly),
            Triple(3504, 2360, heightOnly)
        )
        val identities = grids.map { (width, height, source) ->
            val result = OpenCvLensProfile.read(source.inputStream(), width, height)
            val sha256 = MessageDigest.getInstance("SHA-256").digest(source)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(sha256, result.sha256)
            assertEquals(width, result.width)
            assertEquals(height, result.height)
            assertEquals(1752.0, result.focalX, 0.0)
            assertEquals(1168.0, result.focalY, 0.0)
            assertEquals(1751.5, result.centerX, 0.0)
            assertEquals(1167.5, result.centerY, 0.0)
            assertEquals(0.05, result.radial1, 0.0)
            assertEquals(0.0, result.radial2, 0.0)
            assertEquals(0.0, result.tangent1, 0.0)
            assertEquals(0.0, result.tangent2, 0.0)
            assertEquals(0.0, result.radial3, 0.0)
            result.sha256
        }
        assertEquals(4, identities.toSet().size)

        val diagnostic = "The calibration dimensions must match the original photo."
        val rawMismatch = assertThrows(IllegalArgumentException::class.java) {
            OpenCvLensProfile.read(raw.inputStream(), 3504, 2336)
        }
        assertEquals(diagnostic, rawMismatch.message)
        val widthMismatch = assertThrows(IllegalArgumentException::class.java) {
            OpenCvLensProfile.read(widthOnly.inputStream(), 3504, 2336)
        }
        assertEquals(diagnostic, widthMismatch.message)
        val heightMismatch = assertThrows(IllegalArgumentException::class.java) {
            OpenCvLensProfile.read(heightOnly.inputStream(), 3504, 2336)
        }
        assertEquals(diagnostic, heightMismatch.message)
    }

    private fun syntheticOpenCvGrid(width: Int, height: Int): ByteArray = """
        {
          "image_width": $width,
          "image_height": $height,
          "fisheye_model": false,
          "camera_matrix": {
            "type_id": "opencv-matrix",
            "rows": 3,
            "cols": 3,
            "dt": "d",
            "data": [1752.0, 0.0, 1751.5, 0.0, 1168.0, 1167.5, 0.0, 0.0, 1.0]
          },
          "distortion_coefficients": {
            "type_id": "opencv-matrix",
            "rows": 5,
            "cols": 1,
            "dt": "d",
            "data": [0.05, 0.0, 0.0, 0.0, 0.0]
          }
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    @Test fun asymmetricPinholeRowVectorReachesCalibratedRgbSamples() {
        val width = 3504
        val height = 2336
        val bytes = """{"image_width":3504,"image_height":2336,"camera_model":"pinhole","camera_matrix":{"type_id":"opencv-matrix","rows":3,"cols":3,"dt":"d","data":[4800,0,950,0,900,1850,0,0,1]},"distortion_coefficients":{"type_id":"opencv-matrix","rows":1,"cols":5,"dt":"d","data":[0.0049320865306631155,-0.0007586674433459487,0.001162598006555639,0.0001119393350906612,0]}}""".toByteArray(Charsets.UTF_8)
        val sha256 = "c8540c4ac4c304a6cbb8dc3d9a637fef90100c25274ec9de792c21fae1fdf148"
        assertEquals(353, bytes.size)
        assertEquals(sha256, MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })

        val profile = OpenCvLensProfile.read(bytes.inputStream(), width, height)
        assertEquals(sha256, profile.sha256)
        assertEquals(width, profile.width)
        assertEquals(height, profile.height)
        assertEquals(4800.0, profile.focalX, 0.0)
        assertEquals(900.0, profile.focalY, 0.0)
        assertEquals(950.0, profile.centerX, 0.0)
        assertEquals(1850.0, profile.centerY, 0.0)
        assertEquals(0.0049320865306631155, profile.radial1, 0.0)
        assertEquals(-0.0007586674433459487, profile.radial2, 0.0)
        assertEquals(0.001162598006555639, profile.tangent1, 0.0)
        assertEquals(0.0001119393350906612, profile.tangent2, 0.0)
        assertEquals(0.0, profile.radial3, 0.0)

        val calibration = profile.calibration(width, height)
        assertEquals(4800.0 / width, calibration.focalX, 0.0)
        assertEquals(900.0 / height, calibration.focalY, 0.0)
        assertEquals(950.5 / width, calibration.centerX, 0.0)
        assertEquals(1850.5 / height, calibration.centerY, 0.0)
        assertEquals(0.0049320865306631155, calibration.radial1, 0.0)
        assertEquals(-0.0007586674433459487, calibration.radial2, 0.0)
        assertEquals(0.001162598006555639, calibration.tangent1, 0.0)
        assertEquals(0.0001119393350906612, calibration.tangent2, 0.0)
        assertEquals(0.0, calibration.radial3, 0.0)

        // At M the calibrated source is one pixel to the right on the same row.
        val mx = 1713
        val my = 1181
        val optics = com.greenezone.gzphotoeditor.editor.RegularOptics(width, height, false, calibration) { y, row ->
            for (x in 0 until width) {
                row[3 * x] = 0.5f + (x - mx).coerceIn(-64, 64) / 256f
                row[3 * x + 1] = 0.5f + (y - my).coerceIn(-64, 64) / 256f
                row[3 * x + 2] = 0.25f
            }
        }
        val destination = FloatArray(width * 3) { Float.NaN }
        optics.writeRow(my, destination)
        val expected = floatArrayOf(0.50390625f, 0.5f, 0.25f)
        for (channel in expected.indices) {
            val actual = destination[mx * 3 + channel]
            org.junit.Assert.assertTrue("Nonfinite M channel $channel", actual.isFinite())
            assertEquals("M channel $channel", expected[channel], actual, 1e-6f)
        }
    }

    @Test fun rejectsModelAmbiguityAndIncompleteUnsafeCalibrationInput() {
        val unsupported = listOf(
            pinhole.replace("    \"fisheye_model\": false,\n", ""),
            pinhole.replace("false", "true"),
            pinhole.replace("\"fisheye_model\": false,", "\"distortion_model\": \"equidistant\","),
            pinhole.replace("\"image_width\": 5,", "\"image_width\": 5, \"image_width\": 5,"),
            pinhole.replace("[6, 0, 2", "[6, 1, 2"),
            pinhole.replace("\"cols\": 1, \"dt\": \"f\"", "\"cols\": 1, \"dt\": \"2f\""),
            pinhole.replace("\"rows\": 4", "\"rows\": 8")
                .replace("-0.004]", "-0.004, 0, 0, 0, 0]"),
            pinhole + "{}",
            pinhole.dropLast(1),
            pinhole + " ".repeat(OpenCvLensProfile.MAX_BYTES)
        )
        unsupported.forEach { value ->
            assertThrows(Exception::class.java) { OpenCvLensProfile.read(value.byteInputStream(), 5, 5) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenCvLensProfile.read(pinhole.byteInputStream(), 6, 5)
        }
        assertThrows(CancellationException::class.java) {
            OpenCvLensProfile.read(pinhole.byteInputStream(), 5, 5) { throw CancellationException() }
        }
    }
}

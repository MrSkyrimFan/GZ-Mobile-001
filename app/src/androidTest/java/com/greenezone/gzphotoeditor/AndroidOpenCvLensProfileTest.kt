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

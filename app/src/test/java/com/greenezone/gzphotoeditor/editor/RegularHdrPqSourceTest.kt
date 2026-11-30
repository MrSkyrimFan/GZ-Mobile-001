package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularHdrPqSourceTest {
    @Test fun fullRangePqDecodesAbsoluteLightAndSignedD65WorkingRgbFromExactBytes() {
        val bytes = fixture(PQ)
        val format = RegularPrecisionFormat.REC2020_PQ_PNG16
        val source = RegularDevelopSource.open(bytes.inputStream(), format, null) {}
        assertEquals(format, source.format)
        assertEquals(4, source.identity.width)
        assertEquals(2, source.identity.height)
        assertEquals(bytes.size.toLong(), source.identity.byteLength)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(digest, source.identity.sha256)
        val rows = source.linearRows(PrecisionTiff16.ColorSpace.SRGB) {}
        val rgb = FloatArray(12)
        rows.read(1, rgb)

        // Independently calculated BT.2100 luminances at 0/32768/38055/49271:
        // 0, 92.25276, 202.98679 and 1000.00157 nits. The Rec.2020 red column
        // uses independent D65 XYZ primaries matrices and retains negative working channels.
        assertArrayEquals(floatArrayOf(
            0f, 0f, 0f,
            .45444710f, .45444710f, .45444710f,
            1.66038293f, -.12454238f, -.01814958f,
            4.92611613f, 4.92611613f, 4.92611613f
        ), rgb, .00002f)
        val display = source.displayProxy(4, 0f)
        assertEquals(0xffb4b4b4.toInt(), display.straightArgb[1])
        assertEquals(0xffffffff.toInt(), display.straightArgb[3])
        val reopened = RegularDevelopSource.open(bytes.inputStream(), format, source.identity) {}
        assertEquals(source.identity, reopened.identity)
        val otherIdentity = source.identity.copy(sha256 = "0".repeat(64))
        assertThrows(RegularPrecisionSource.SourceChanged::class.java) {
            RegularDevelopSource.open(bytes.inputStream(), format, otherIdentity) {}
        }
    }

    @Test fun onlyExplicitRgb16PqRouteAcceptsTheSupportedColorEncoding() {
        val bytes = fixture(PQ)
        assertThrows(PrecisionPng16.UnsupportedOpenColorSignal::class.java) {
            PrecisionPng16.requireOrdinarySdrColor(bytes.inputStream()) {}
        }
        assertThrows(PrecisionPng16.UnsupportedOpenColorSignal::class.java) {
            RegularDevelopSource.open(bytes.inputStream(), RegularPrecisionFormat.PNG16, null) {}
        }
        for (unsupported in listOf(HLG, NARROW_RANGE)) {
            val error = assertThrows(IOException::class.java) {
                RegularDevelopSource.open(
                    fixture(unsupported).inputStream(), RegularPrecisionFormat.REC2020_PQ_PNG16, null
                ) {}
            }
            assertTrue(error.message.orEmpty().contains("full-range Rec.2020 PQ"))
        }
    }

    private fun fixture(base64: String): ByteArray = Base64.getDecoder().decode(base64)

    private companion object {
        const val PQ =
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACEAIAAACgWjZ3AAAABGNJQ1AJEAABTSMj/gAAABhJREFUeJxjYACDBjCcshzEPlAOggy4JAAGOQzBkxUioAAAAABJRU5ErkJggg=="
        const val HLG =
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACEAIAAACgWjZ3AAAABGNJQ1AJEgABTqf3kAAAABhJREFUeJxjYACDBjCcshzEPlAOggy4JAAGOQzBkxUioAAAAABJRU5ErkJggg=="
        const val NARROW_RANGE =
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACEAIAAACgWjZ3AAAABGNJQ1AJEAAAOiQTaAAAABhJREFUeJxjYACDBjCcshzEPlAOggy4JAAGOQzBkxUioAAAAABJRU5ErkJggg=="
    }
}

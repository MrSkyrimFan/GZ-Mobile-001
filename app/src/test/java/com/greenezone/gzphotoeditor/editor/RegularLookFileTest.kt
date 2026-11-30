package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class RegularLookFileTest {
    @Test fun sourceFreeLookUsesNamedV1WithAnExactPortableGradeAndCurves() {
        val reducedRed = CurvePoints(listOf(.02f, .2f, .4f, .6f, .8f))
        val grade = Grade(exposure = .75f, grain = .17f, green = -.2f, redCurve = reducedRed,
            colorMix = List(8) { if (it == 4) ColorMix(hue = .33f, luminance = -.4f) else ColorMix() })
        val file = RegularLookFile.encode(Look(" Cafe\u0301   contrast ", grade))
        val reader = ByteBuffer.wrap(file)
        assertEquals(0x475a4c4b, reader.int)
        assertEquals(1, reader.short.toInt())
        val label = ByteArray(reader.short.toInt()).also { reader.get(it) }
        assertEquals("Café contrast", label.decodeToString())
        assertEquals(.75f.toRawBits(), reader.int)
        reader.position(8 + label.size + 4 * (56 + 5))
        assertEquals(.02f.toRawBits(), reader.int)
        val body = file.copyOf(file.size - 32)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(body), file.takeLast(32).toByteArray())
        assertFalse(file.decodeToString().contains("content://"))
        val restored = RegularLookFile.decode(file.inputStream())
        assertEquals(Look("Café contrast", grade), restored)
        assertArrayEquals(file, RegularLookFile.encode(restored))
        assertEquals(RegularLookFile.nameKey("Café contrast"), RegularLookFile.nameKey("CAFE\u0301 CONTRAST"))
    }

    @Test fun structurallyInvalidAndResealedUnsafeScalarOrCurveValuesAreRejected() {
        val file = RegularLookFile.encode(Look("Rig", Grade()))
        for (invalid in listOf(file.copyOf(file.size - 1), file + 0.toByte(), ByteArray(513))) {
            assertThrows(IOException::class.java) { RegularLookFile.decode(invalid.inputStream()) }
        }
        val body = file.copyOf(file.size - 32)
        assertEquals(3, ByteBuffer.wrap(body).getShort(6).toInt())
        for ((offset, value) in listOf(
            (8 + 3) to Float.NaN.toRawBits(),
            (8 + 3 + 4) to 2f.toRawBits(),
            (8 + 3 + 56 * 4) to (-.1f).toRawBits()
        )) {
            val tampered = body.copyOf().also { ByteBuffer.wrap(it).putInt(offset, value) }
            val resealed = tampered + MessageDigest.getInstance("SHA-256").digest(tampered)
            assertThrows(IOException::class.java) { RegularLookFile.decode(resealed.inputStream()) }
        }
        assertThrows(IllegalArgumentException::class.java) { RegularLookFile.encode(Look("Looks\uDB40\uDC01", Grade())) }
    }

    @Test fun readingIsCancellableAndDoesNotOwnTheSuppliedStream() {
        val file = RegularLookFile.encode(Look("Portable", Grade()))
        val input = object : ByteArrayInputStream(file) {
            var closed = false
            override fun close() { closed = true }
        }
        assertThrows(CancellationException::class.java) {
            RegularLookFile.decode(input) { throw CancellationException("Cancelled") }
        }
        assertFalse(input.closed)
        assertEquals(Look("Portable", Grade()), RegularLookFile.decode(input))
        assertFalse(input.closed)
    }
}

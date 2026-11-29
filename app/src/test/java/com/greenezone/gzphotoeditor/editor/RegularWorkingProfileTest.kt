package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class RegularWorkingProfileTest {
    @Test fun assignKeepsEncodedChannelsWhileConvertPreservesColorimetry() {
        val bytes = sRgbFixture()
        val initial = PrecisionTiff16Reader.read(bytes.inputStream())
        val source = RegularTiffSource.open(bytes.inputStream(), initial.identity)
        val p3 = RegularWorkingProfile.DISPLAY_P3
        val assigned = EditDocument(precisionProfile = RegularProfileEdits(assignedSource = p3))
        val converted = EditDocument(precisionProfile = RegularProfileEdits(convertedTo = p3))

        val assignedTiff = export(source, assigned)
        val assignedFrame = PrecisionTiff16Reader.read(assignedTiff.inputStream())
        assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, assignedFrame.info.colorSpace)
        for (x in 0..1) for (channel in 0..3) {
            assertEquals(initial.sample(x, 0, channel), assignedFrame.sample(x, 0, channel))
        }
        val convertedTiff = export(source, converted)
        val convertedFrame = PrecisionTiff16Reader.read(convertedTiff.inputStream())
        val original = FloatArray(8)
        initial.writeLinearRgbRow(0, original)
        val r = original[0].toDouble()
        val g = original[1].toDouble()
        val b = original[2].toDouble()
        // CSS Color 4 D65 matrices, independently reduced to sRGB -> Display P3.
        val p3Linear = doubleArrayOf(.8224619687 * r + .1775380313 * g,
            .0331941989 * r + .9668058011 * g, .0170826307 * r + .0723974407 * g + .9105199286 * b)
        for (channel in p3Linear.indices) {
            assertEquals(to16(p3Linear[channel].toFloat().toDouble()), convertedFrame.sample(0, 0, channel))
        }
        assertNotEquals(initial.sample(0, 0, 0), convertedFrame.sample(0, 0, 0))
        assertEquals(initial.sample(0, 0, 3), convertedFrame.sample(0, 0, 3))
        assertEquals(P3_SHA, iccSha(convertedTiff))

        val neutralProxy = source.developedProxy(20, EditDocument(), {})
        val assignedProxy = source.developedProxy(20, assigned, {})
        val convertedProxy = source.developedProxy(20, converted, {})
        assertFalse(neutralProxy.straightArgb.contentEquals(assignedProxy.straightArgb))
        assertArrayEquals(neutralProxy.straightArgb, convertedProxy.straightArgb)
        val proof = source.developedProxy(20, assigned, {},
            RegularOutputProof(PrecisionTiff16.ColorSpace.SRGB, markClipped = true))
        assertEquals(RegularProofRow.WARNING_RGB, proof.straightArgb[1] and 0x00ffffff)
        assertEquals(assignedProxy.straightArgb[1] ushr 24, proof.straightArgb[1] ushr 24)
    }

    @Test fun pngAssignmentReadsNativeSlotsAndProfilePayloadHasCanonicalIndependentFields() {
        val bytes = ByteArrayOutputStream().also { output ->
            PrecisionPng16.writeLinearSrgb(2, 1, output) { _, row ->
                floatArrayOf(.4f, .15f, .07f, .99f, .02f, 0f).copyInto(row)
            }
        }.toByteArray()
        val source = RegularPrecisionSource.open(bytes.inputStream())
        assertEquals(RegularWorkingProfile.SRGB, source.inputWorkingProfile())
        val raw = FloatArray(6)
        source.frame.writeLinearSrgbRow(0, raw)
        val profile = RegularProfileEdits(RegularWorkingProfile.DISPLAY_P3, RegularWorkingProfile.SRGB)
        val row = FloatArray(6)
        source.profiledRows(profile, {}).read(0, row)
        assertEquals(1.2249401763 * raw[0] - .2249401763 * raw[1], row[0].toDouble(), .000001)
        assertTrue(row[3] > 1f)
        assertTrue(row[5] < 0f)

        val doc = EditDocument(grade = Grade(exposure = .25f), precisionLens = RegularLensEdits(distortion = .1f),
            precisionDetail = RegularDetailEdits(sharpen = .05f), precisionProfile = profile)
        val v5 = EditDocumentCodec.encode(doc)
        assertTrue(v5.lineSequence().contains("version=5"))
        assertTrue(v5.lineSequence().contains("precision.profile=displayP3,sRGB"))
        assertEquals(doc, EditDocumentCodec.decode(v5))
        assertNull(EditDocumentCodec.decode(v5.replace("displayP3,sRGB", "-,-")))
        assertNull(EditDocumentCodec.decode(v5.replace("displayP3,sRGB", "displayP3,unknown")))
        assertNull(EditDocumentCodec.decode(v5 + "\nprecision.profile=displayP3,sRGB"))
        assertNull(EditDocumentCodec.decode(v5.replace("version=5", "version=4")))
        val v4 = EditDocumentCodec.encode(doc.copy(precisionProfile = RegularProfileEdits()))
        assertTrue(v4.lineSequence().contains("version=4"))
        assertFalse(v4.contains("precision.profile"))
    }

    private fun export(source: RegularTiffSource, document: EditDocument): ByteArray =
        ByteArrayOutputStream().also {
            source.writeDevelopedTiff(it, PrecisionTiff16.ColorSpace.DISPLAY_P3, document) {}
        }.toByteArray()

    private fun sRgbFixture(): ByteArray = ByteArrayOutputStream().also { output ->
        val profile = PrecisionTiff16.ColorSpace.SRGB
        PrecisionTiff16.writeLinearRgb(2, 1, output, profile, PrecisionWorkingProfiles.bytes(profile),
            hasAlpha = true) { _, row ->
            floatArrayOf(.40f, .15f, .07f, .367f, .99f, .02f, 0f, .81f).copyInto(row)
        }
    }.toByteArray()

    private fun to16(linear: Double): Int =
        ((if (linear <= .0031308) 12.92 * linear else 1.055 * linear.pow(1.0 / 2.4) - .055) * 65_535).roundToInt()

    private fun iccSha(bytes: ByteArray): String {
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val ifd = input.getInt(4)
        val count = input.getShort(ifd).toInt() and 65_535
        val entry = (0 until count).map { ifd + 2 + it * 12 }
            .single { input.getShort(it).toInt() and 65_535 == 34_675 }
        val start = input.getInt(entry + 8)
        val length = input.getInt(entry + 4)
        return MessageDigest.getInstance("SHA-256").digest(bytes.copyOfRange(start, start + length))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private companion object {
        const val P3_SHA = "f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436"
    }
}

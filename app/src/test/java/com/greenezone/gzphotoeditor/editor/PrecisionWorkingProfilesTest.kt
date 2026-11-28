package com.greenezone.gzphotoeditor.editor

import java.awt.color.ICC_ColorSpace
import java.awt.color.ICC_Profile
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.imageio.ImageIO
import javax.imageio.plugins.tiff.TIFFDirectory
import javax.imageio.stream.MemoryCacheImageInputStream
import org.junit.Assert.*
import org.junit.Test

class PrecisionWorkingProfilesTest {
    @Test fun generatedProfilesHaveStableIdsPublisherAndIndependentCallerCopies() {
        val srgb = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)
        val p3 = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
        assertEquals(576, srgb.size)
        assertEquals(588, p3.size)
        assertEquals("eb6cc98bea01536a45646fc1fbe57f0de8ae79440734fea099a9fe5672e2e262", digest(srgb, "SHA-256").hex())
        assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", digest(p3, "SHA-256").hex())
        assertEquals("a3cddf857af35d55c0b0efbf2afb1606", srgb.copyOfRange(84, 100).hex())
        assertEquals("190bccd4726cfa41732b7264572be1bc", p3.copyOfRange(84, 100).hex())

        assertEquals("GZ Editor Pro sRGB", textTag(srgb, "desc"))
        assertEquals("GZ Editor Pro Display P3", textTag(p3, "desc"))
        for (profile in listOf(srgb, p3)) {
            assertEquals("Copyright 2026 Greenezone Software LLC", textTag(profile, "cprt"))
            val identity = profile.copyOfRange(84, 100)
            val copy = profile.copyOf().apply {
                fill(0, 44, 48)
                fill(0, 64, 68)
                fill(0, 84, 100)
            }
            assertArrayEquals(identity, digest(copy, "MD5"))
        }
        val secondSrgb = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)
        val secondP3 = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
        assertNotSame(srgb, secondSrgb)
        assertNotSame(p3, secondP3)
        srgb.fill(0)
        p3.fill(0)
        assertArrayEquals(secondSrgb, PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB))
        assertArrayEquals(secondP3, PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3))
    }

    @Test fun desktopColorManagerDistinguishesTheGamutsAndAppliesTheirSharedTransfer() {
        for ((space, red) in listOf(
            PrecisionTiff16.ColorSpace.SRGB to floatArrayOf(.43605f, .22248f, .01392f),
            PrecisionTiff16.ColorSpace.DISPLAY_P3 to floatArrayOf(.51512f, .24120f, 0f)
        )) {
            val profile = ICC_Profile.getInstance(PrecisionWorkingProfiles.bytes(space))
            assertEquals(ICC_Profile.CLASS_DISPLAY, profile.profileClass)
            assertEquals(4, profile.majorVersion.toInt())
            assertEquals(3, profile.numComponents)
            val cmm = ICC_ColorSpace(profile)
            assertArrayEquals(red, cmm.toCIEXYZ(floatArrayOf(1f, 0f, 0f)), .002f)
            assertArrayEquals(floatArrayOf(.20638f, .21404f, .17656f),
                cmm.toCIEXYZ(floatArrayOf(.5f, .5f, .5f)), .001f)
        }
    }

    @Test fun desktopTiffReaderUsesTheEmbeddedProfileWithoutConvertingNativeSamplesOrAlpha() {
        for (space in PrecisionTiff16.ColorSpace.entries) {
            val profile = PrecisionWorkingProfiles.bytes(space)
            val output = ByteArrayOutputStream()
            PrecisionTiff16.writeLinearRgb(1, 1, output, space, profile, hasAlpha = true) { _, row ->
                floatArrayOf(.2140482068f, .2140623331f, .2140764445f, 32_769f / 65_535f).copyInto(row)
            }
            val tiff = ImageIO.getImageReadersByFormatName("TIFF").next()
            try {
                MemoryCacheImageInputStream(output.toByteArray().inputStream()).use { input ->
                    tiff.setInput(input)
                    val image = tiff.read(0)
                    assertArrayEquals(intArrayOf(16, 16, 16, 16), image.sampleModel.sampleSize)
                    assertArrayEquals(intArrayOf(32_768, 32_769, 32_770, 32_769), image.raster.getPixel(0, 0, IntArray(4)))
                    assertTrue(image.colorModel.hasAlpha())
                    assertFalse(image.colorModel.isAlphaPremultiplied)
                    val directory = TIFFDirectory.createFromMetadata(tiff.getImageMetadata(0))
                    assertArrayEquals(profile, directory.getTIFFField(34_675).asBytes)
                    assertEquals(2, directory.getTIFFField(338).getAsInt(0))
                    val embedded = image.colorModel.colorSpace as ICC_ColorSpace
                    val red = embedded.toCIEXYZ(floatArrayOf(1f, 0f, 0f))[0]
                    assertEquals(if (space == PrecisionTiff16.ColorSpace.SRGB) .43605f else .51512f, red, .002f)
                }
            } finally {
                tiff.dispose()
            }
        }
    }

    private fun textTag(profile: ByteArray, signature: String): String {
        val input = ByteBuffer.wrap(profile)
        val tableSize = input.getInt(128)
        val entry = (0 until tableSize).map { 132 + it * 12 }
            .first { String(profile, it, 4, Charsets.US_ASCII) == signature }
        val data = input.getInt(entry + 4)
        assertEquals("mluc", String(profile, data, 4, Charsets.US_ASCII))
        assertEquals("enUS", String(profile, data + 16, 4, Charsets.US_ASCII))
        return String(profile, data + input.getInt(data + 24), input.getInt(data + 20), Charsets.UTF_16BE)
    }

    private fun digest(data: ByteArray, algorithm: String): ByteArray =
        MessageDigest.getInstance(algorithm).digest(data)

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
}

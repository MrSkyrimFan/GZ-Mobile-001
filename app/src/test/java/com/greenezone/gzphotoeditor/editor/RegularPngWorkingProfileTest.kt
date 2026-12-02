package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RegularPngWorkingProfileTest {
    @Test fun bindsP3ToExactBytesAndKeepsTheOtherPngReadersOnExplicitSrgb() {
        val original = previewPng(listOf(p3(), "gAMA" to intBytes(45_455), "cHRM" to p3Hints()))
        val source = native(original)
        assertEquals(RegularWorkingProfile.DISPLAY_P3, source.inputWorkingProfile())
        assertEquals(original.size.toLong(), source.identity.byteLength)
        val same = native(original, source.identity)
        assertEquals(source.identity, same.identity)
        val amended = previewPng(listOf(p3(), "gAMA" to intBytes(45_454), "cHRM" to p3Hints()))
        assertEquals(original.size, amended.size)
        assertEquals(RegularWorkingProfile.DISPLAY_P3, native(amended).inputWorkingProfile())
        assertThrows(RegularPrecisionSource.SourceChanged::class.java) { native(amended, source.identity) }
        assertThrows(IOException::class.java) { PrecisionPng16.read(original.inputStream()) }
        assertThrows(IOException::class.java) { RegularPrecisionSource.open(original.inputStream()) }
    }

    @Test fun producesSignedLinearRgbWithoutCompandingStraightAlpha() {
        val source = native(previewPng(listOf(p3())))
        val p3Row = FloatArray(8).also { source.linearRows(PrecisionTiff16.ColorSpace.DISPLAY_P3) {}.read(0, it) }
        val srgb = FloatArray(8).also { source.linearRows(PrecisionTiff16.ColorSpace.SRGB) {}.read(0, it) }
        // W3C Display P3 to D65 XYZ and D65 XYZ to sRGB evaluated independently at these samples.
        assertEquals(0.881652997f, p3Row[4], .000002f)
        assertEquals(-0.026643920f, srgb[5], .000002f)
        assertEquals(54_001f / 65_535f, p3Row[7], 0f)
        assertEquals(p3Row[7], srgb[7], 0f)
        val proxy = source.displayProxy(2, -1f)
        assertEquals(2, proxy.width)
        assertEquals(1, proxy.height)
        assertArrayEquals(intArrayOf(0x308D3B14, 0xD2C20040.toInt()), proxy.straightArgb)
        val copy = ByteArrayOutputStream()
        val exported = source.writePng(copy, -1f)
        assertEquals(PrecisionTiff16.ColorSpace.SRGB, exported.colorSpace)
        assertEquals(RegularWorkingProfile.SRGB, native(copy.toByteArray()).inputWorkingProfile())
    }

    @Test fun rejectsConflictsLateProfileUnsupportedIccAndMalformedCompression() {
        val profile = p3()
        val srgb = "sRGB" to byteArrayOf(0)
        assertRejects(previewPng(listOf(srgb, profile)))
        assertRejects(previewPng(listOf(profile, srgb)))
        assertRejects(previewPng(listOf(profile, profile)))
        assertRejects(previewPng(listOf(profile), afterData = listOf(profile)))
        assertRejects(previewPng(listOf(profile, "cICP" to byteArrayOf(1, 13, 0, 1))))
        assertRejects(previewPng(listOf(profile, "gAMA" to intBytes(100_000))))
        assertRejects(previewPng(listOf(profile, "cHRM" to ByteArray(32))))
        assertRejects(previewPng(listOf("iCCP" to (profile.second + byteArrayOf(0)))))
        assertRejects(previewPng(listOf("iCCP" to profile.second.copyOf(profile.second.size - 1))))
        assertRejects(previewPng(listOf("iCCP" to iccPayload(ByteArray(65_537)))))
        assertRejects(previewPng(listOf("iCCP" to iccPayload(ByteArray(132)))))
        assertRejects(previewPng(listOf("iCCP" to profile.second.copyOf().also { it[0] = 31 })))
    }

    @Test fun displayP3PngDeliveryConvertsSrgbColorAndKeepsStraightAlpha() {
        val original = previewPng(listOf("sRGB" to byteArrayOf(0)))
        val source = native(original)
        val output = ByteArrayOutputStream()
        val info = source.writeDevelopedDisplayP3Png(output, EditDocument(), null) {}
        assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, info.colorSpace)

        val reopened = native(output.toByteArray())
        assertEquals(RegularWorkingProfile.DISPLAY_P3, reopened.inputWorkingProfile())
        val row = FloatArray(8)
        reopened.linearRows(PrecisionTiff16.ColorSpace.DISPLAY_P3) {}.read(0, row)
        // W3C D65 matrices and the sRGB transfer yield the encoded P3 triples
        // (43030, 24233, 14588) and (56931, 14278, 24606) from the source.
        assertArrayEquals(floatArrayOf(.38864588f, .11265952f, .04058781f), row.copyOfRange(0, 3), .000025f)
        assertArrayEquals(floatArrayOf(.72691093f, .03894768f, .11631649f), row.copyOfRange(4, 7), .000025f)
        assertEquals(12_345f / 65_535f, row[3], 0f)
        assertEquals(54_001f / 65_535f, row[7], 0f)
    }

    @Test fun existingExplicitSrgbOutputKeepsItsBytesAndProfile() {
        val bytes = previewPng(listOf("sRGB" to byteArrayOf(0), "gAMA" to intBytes(45_455)))
        val legacy = RegularPrecisionSource.open(bytes.inputStream())
        val managed = native(bytes)
        assertEquals(RegularWorkingProfile.SRGB, managed.inputWorkingProfile())
        assertEquals(managed.identity, legacy.identity)

        val icc = "iCCP" to iccPayload(PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB))
        val embedded = previewPng(listOf(icc))
        val catalog = RegularPrecisionSource.openCatalog(embedded.inputStream())
        assertEquals(RegularWorkingProfile.SRGB, catalog.inputWorkingProfile())
        assertEquals(native(embedded).identity, catalog.identity)
        assertThrows(IOException::class.java) { RegularPrecisionSource.open(embedded.inputStream()) }
        val conflict = previewPng(listOf(icc, "sRGB" to byteArrayOf(0)))
        assertThrows(IOException::class.java) { RegularPrecisionSource.openCatalog(conflict.inputStream()) }

        for (ev in listOf(0f, -1f, 1f)) {
            val old = ByteArrayOutputStream().also { legacy.writePng(it, ev) }.toByteArray()
            val current = ByteArrayOutputStream().also { managed.writePng(it, ev) }.toByteArray()
            assertArrayEquals(old, current)
        }
    }

    private fun assertRejects(bytes: ByteArray) {
        assertThrows(IOException::class.java) { native(bytes) }
    }

    private fun native(bytes: ByteArray, identity: RegularPrecisionSource.Identity? = null) =
        RegularDevelopSource.open(bytes.inputStream(), RegularPrecisionFormat.PNG16, identity) {}

    private fun p3() = "iCCP" to iccPayload(PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3))

    private fun iccPayload(bytes: ByteArray) =
        "P3 fixture".encodeToByteArray() + byteArrayOf(0, 0) + compress(bytes)

    private fun intBytes(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()

    private fun p3Hints(): ByteArray = ByteBuffer.allocate(32).apply {
        for (value in listOf(31_270, 32_900, 68_000, 32_000, 26_500, 69_000, 15_000, 6_000)) putInt(value)
    }.array()

    private fun previewPng(
        colors: List<Pair<String, ByteArray>>, afterData: List<Pair<String, ByteArray>> = emptyList()
    ): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { png ->
            png.writeLong(0x89504E470D0A1A0AUL.toLong())
            fun chunk(type: String, payload: ByteArray) {
                val tag = type.encodeToByteArray()
                png.writeInt(payload.size)
                png.write(tag)
                png.write(payload)
                val crc = CRC32().apply { update(tag)
                    update(payload) }
                png.writeInt(crc.value.toInt())
            }
            val header = ByteBuffer.allocate(13).putInt(2).putInt(1)
                .put(16).put(6).put(0).put(0).put(0).array()
            chunk("IHDR", header)
            colors.forEach { (type, payload) -> chunk(type, payload) }
            val row = ByteBuffer.allocate(17).put(0)
            for (sample in intArrayOf(46_000, 23_000, 12_000, 12_345, 62_000, 6_550, 24_000, 54_001))
                row.putShort(sample.toShort())
            chunk("IDAT", compress(row.array()))
            afterData.forEach { (type, payload) -> chunk(type, payload) }
            chunk("IEND", ByteArray(0))
        }
    }.toByteArray()

    private fun compress(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { target ->
        DeflaterOutputStream(target).use { it.write(bytes) }
    }.toByteArray()
}

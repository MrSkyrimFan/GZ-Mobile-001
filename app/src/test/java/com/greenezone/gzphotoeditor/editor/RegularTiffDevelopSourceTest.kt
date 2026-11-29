package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.*
import org.junit.Test

class RegularTiffDevelopSourceTest {
    @Test fun png16WritesNativeSrgbAndTransformsLinearSamplesToP3WithExactStraightAlpha() {
        val source = RegularDevelopSource.open(sourcePng().inputStream(), RegularPrecisionFormat.PNG16, null) {}
        val png = ByteArrayOutputStream().also { source.writePng(it, 1f) }.toByteArray()
        val srgb = export(source, PrecisionTiff16.ColorSpace.SRGB, 0f)
        val p3 = export(source, PrecisionTiff16.ColorSpace.DISPLAY_P3, 0f)
        val brightened = export(source, PrecisionTiff16.ColorSpace.DISPLAY_P3, 1f)

        // Independently generated W3C D65 matrix/transfer results, including the low segment.
        assertArrayEquals(PNG_RGBA, srgb)
        assertArrayEquals(
            intArrayOf(
                60_128, 13_126, 9_081, 0, 30_041, 64_569, 19_549, 32_769, 0, 0, 62_887, 1,
                32_768, 32_769, 32_770, 65_535, 758, 3_338, 257, 31_792, 2_183, 2_981, 1_078, 177
            ), p3
        )
        assertArrayEquals(
            intArrayOf(
                65_535, 18_728, 13_328, 0, 41_307, 65_535, 27_301, 32_769, 0, 0, 65_535, 1,
                44_947, 44_948, 44_949, 65_535, 1_517, 5_663, 515, 31_792, 4_097, 5_186, 2_156, 177
            ), brightened
        )
        assertArrayEquals(png, ByteArrayOutputStream().also { source.writePng(it, 1f) }.toByteArray())
    }

    @Test fun dngRetargetsTheVerifiedSensorToBothWorkingGamutsWithItsOriginalNativeDimensions() {
        val bytes = Base64.getDecoder().decode(DNG)
        val identity = RegularPrecisionSource.Identity(
            "9a99a34bbe477222463334344e368e561328a2014c082a0980e54606d99565f0", 498L, 3, 4
        )
        val source = RegularDevelopSource.open(bytes.inputStream(), RegularPrecisionFormat.DNG, identity) {}
        val png = ByteArrayOutputStream().also { source.writePng(it, -1f) }.toByteArray()
        bytes.fill(0)
        val srgb = export(source, PrecisionTiff16.ColorSpace.SRGB, -1f)
        val p3 = export(source, PrecisionTiff16.ColorSpace.DISPLAY_P3, -1f)
        val expectedSrgb = intArrayOf(25_939, 35_834, 49_786)
        val expectedP3 = intArrayOf(28022, 35560, 48649)
        assertArrayEquals(IntArray(36) { expectedSrgb[it % 3] }, srgb)
        assertArrayEquals(IntArray(36) { expectedP3[it % 3] }, p3)
        assertEquals(identity, source.identity)
        assertArrayEquals(png, ByteArrayOutputStream().also { source.writePng(it, -1f) }.toByteArray())
    }

    @Test fun cancelledPngLinearRowDoesNotPublishPartialSamples() {
        val frame = RegularPrecisionSource.open(sourcePng().inputStream()).frame
        val row = FloatArray(14) { -4f }
        val cancel = CancellationException("Superseded precision row")
        var checks = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            frame.writeLinearSrgbRow(0, row) { if (++checks == 3) throw cancel }
        })
        assertArrayEquals(FloatArray(14) { -4f }, row, 0f)
        frame.writeLinearSrgbRow(0, row)
        assertEquals(1f, row[0], 0f)
        assertEquals(0f, row[3], 0f)
        assertEquals(32_769f / 65_535f, row[7], 0f)
        assertEquals(1f / 65_535f, row[11], 0f)
        assertEquals(-4f, row[12], 0f)
    }

    private fun export(source: RegularDevelopSource, space: PrecisionTiff16.ColorSpace, exposure: Float): IntArray {
        val destination = ByteArrayOutputStream()
        val info = source.writeTiff(destination, space, exposure)
        assertEquals(space, info.colorSpace)
        assertEquals(source.identity.width, info.width)
        assertEquals(source.identity.height, info.height)
        assertEquals(source.format == RegularPrecisionFormat.PNG16, info.hasAlpha)
        val bytes = destination.toByteArray()
        assertEquals(bytes.size.toLong(), info.byteCount)
        val tiff = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x4949, tiff.short.toInt())
        assertEquals(42, tiff.short.toInt())
        val directory = tiff.int
        val count = tiff.getShort(directory).toInt()
        fun entry(tag: Int): Int = (0 until count).map { directory + 2 + it * 12 }
            .first { (tiff.getShort(it).toInt() and 65_535) == tag }
        fun int(tag: Int): Int = tiff.getInt(entry(tag) + 8)
        assertEquals(info.width, int(256))
        assertEquals(info.height, int(257))
        val channels = int(277)
        assertEquals(if (info.hasAlpha) 4 else 3, channels)
        assertEquals(16, tiff.getShort(int(258)).toInt())
        if (info.hasAlpha) assertEquals(2, int(338))

        val profile = entry(34_675)
        assertEquals(7, tiff.getShort(profile + 2).toInt())
        val profileOffset = tiff.getInt(profile + 8)
        val profileSize = tiff.getInt(profile + 4)
        val profileSha = MessageDigest.getInstance("SHA-256")
            .digest(bytes.copyOfRange(profileOffset, profileOffset + profileSize))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(if (space == PrecisionTiff16.ColorSpace.SRGB) SRGB_PROFILE else P3_PROFILE, profileSha)

        val offset = int(273)
        val imageBytes = int(279)
        assertEquals(info.width * info.height * channels * 2, imageBytes)
        assertEquals(bytes.size, offset + imageBytes)
        return IntArray(imageBytes / 2) { tiff.getShort(offset + 2 * it).toInt() and 65_535 }
    }

    private fun sourcePng(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        output.writeLong(0x89504e470d0a1a0auL.toLong())
        chunk(output, "IHDR", ByteBuffer.allocate(13).putInt(3).putInt(2).put(16).put(6).put(0).put(0).put(0).array())
        chunk(output, "sRGB", byteArrayOf(0))
        val data = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(data)).use { zlib ->
            for (y in 0..1) {
                zlib.writeByte(0)
                repeat(12) { zlib.writeShort(PNG_RGBA[y * 12 + it]) }
            }
        }
        chunk(output, "IDAT", data.toByteArray())
        chunk(output, "IEND", byteArrayOf())
        return bytes.toByteArray()
    }

    private fun chunk(output: DataOutputStream, type: String, data: ByteArray) {
        val name = type.toByteArray(Charsets.US_ASCII)
        output.writeInt(data.size)
        output.write(name)
        output.write(data)
        val crc = CRC32().apply {
            update(name)
            update(data)
        }
        output.writeInt(crc.value.toInt())
    }

    private companion object {
        val PNG_RGBA = intArrayOf(
            65_535, 0, 0, 0, 0, 65_535, 0, 32_769, 0, 0, 65_535, 1,
            32_768, 32_769, 32_770, 65_535, 163, 3_432, 0, 31_792, 2_000, 3_012, 905, 177
        )
        const val SRGB_PROFILE = "eb6cc98bea01536a45646fc1fbe57f0de8ae79440734fea099a9fe5672e2e262"
        const val P3_PROFILE = "f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436"
        const val DNG =
            "SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAAAAYB" +
            "AwABAAAAI4AAABEBBAABAAAAwAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAAMgAAAI2C" +
            "AwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAOAAAAIgEAAB3GBAABAAAAAAQAACDG" +
            "BAACAAAAMAEAACHGCgAJAAAAOAEAACfGBQADAAAAgAEAACjGBQADAAAAmAEAAFrGAwABAAAAFQAAAI3GBAAEAAAAsAEAAAAA" +
            "AABBZGFwdGVyIEJheWVyAAMAAAAEAAAAAQAAAAIAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAA" +
            "AAAAAAEAAAAAAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIAAAABAAAAAQAAAAMAAAAEAAAA" +
            "AQAAAAEAAAAFAAAABAAAAP///////////////wABAAIAAf////8AAgADAAL/////AAEAAgAB/////wACAAMAAv//"
    }
}

package com.greenezone.gzphotoeditor

import android.content.ContentResolver
import android.content.res.AssetManager
import android.net.Uri
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal data class CanonCr2Rgb16Point(val x: Int, val y: Int, val srgb: IntArray, val p3: IntArray)

internal fun readCanonCr2Anchors(assets: AssetManager, path: String): List<CanonCr2Rgb16Point> =
    assets.open(path).use {
        val data = JSONObject(it.bufferedReader().readText())
        data.keys().asSequence().map { key ->
            val (x, y) = key.split(',').map(String::toInt)
            val samples = data.getJSONArray(key)
            CanonCr2Rgb16Point(x, y, IntArray(3) { samples.getJSONArray(0).getInt(it) },
                IntArray(3) { samples.getJSONArray(1).getInt(it) })
        }.toList()
    }

/** Independently reads encoded PNG rows and TIFF strips for the tested crop. */
internal class CanonCr2Rgb16Witness(private val width: Int, private val height: Int) {
    fun assertPng(resolver: ContentResolver, uri: Uri, cache: File, points: List<CanonCr2Rgb16Point>) {
        val compressed = File.createTempFile("cr2-color", ".idat", cache)
        try {
            compressed.outputStream().use { output ->
                DataInputStream(requireNotNull(resolver.openInputStream(uri)).buffered()).use { input ->
                    assertEquals(0x89504e470d0a1a0aUL.toLong(), input.readLong())
                    var srgb = false
                    var header = false
                    while (true) {
                        val length = input.readInt()
                        assertTrue(length in 0..131_072)
                        val name = ByteArray(4).also(input::readFully)
                        val bytes = ByteArray(length).also(input::readFully)
                        assertEquals(CRC32().apply { update(name); update(bytes) }.value.toInt(), input.readInt())
                        when (name.toString(Charsets.US_ASCII)) {
                            "IHDR" -> {
                                val shape = ByteBuffer.wrap(bytes)
                                assertEquals(width, shape.int)
                                assertEquals(height, shape.int)
                                assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), ByteArray(5).also { shape.get(it) })
                                header = true
                            }
                            "sRGB" -> srgb = true
                            "IDAT" -> output.write(bytes)
                            "IEND" -> {
                                assertEquals(-1, input.read())
                                break
                            }
                        }
                    }
                    assertTrue(header && srgb)
                }
            }
            val rows = points.groupBy(CanonCr2Rgb16Point::y)
            DataInputStream(InflaterInputStream(compressed.inputStream().buffered())).use { input ->
                val bytes = ByteArray(width * 6)
                val samples = ByteBuffer.wrap(bytes)
                for (y in 0 until height) {
                    assertEquals(0, input.readUnsignedByte())
                    input.readFully(bytes)
                    for (point in rows[y].orEmpty()) compare(point, point.srgb, samples, point.x * 6)
                }
                assertEquals(-1, input.read())
            }
        } finally {
            check(compressed.delete())
        }
    }

    fun assertTiff(resolver: ContentResolver, uri: Uri, points: List<CanonCr2Rgb16Point>) {
        requireNotNull(resolver.openFileDescriptor(uri, "r")).use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { file ->
                val channel = file.channel
                fun readAt(offset: Long, count: Int): ByteBuffer {
                    val data = ByteBuffer.allocate(count).order(ByteOrder.LITTLE_ENDIAN)
                    while (data.hasRemaining()) check(channel.read(data, offset + data.position()) > 0)
                    data.flip()
                    return data
                }
                val header = readAt(0, 10)
                assertEquals(0x4949, header.short.toInt())
                assertEquals(42, header.short.toInt())
                assertEquals(8, header.int)
                val entryCount = header.short.toInt()
                assertEquals(16, entryCount)
                val ifd = readAt(10, entryCount * 12 + 4)
                val fields = buildMap {
                    repeat(entryCount) {
                        val tag = ifd.short.toInt() and 0xffff
                        ifd.short
                        val size = ifd.int
                        put(tag, size to ifd.int)
                    }
                }
                assertEquals(0, ifd.int)
                assertEquals(width, fields.getValue(256).second)
                assertEquals(height, fields.getValue(257).second)
                assertEquals(1, fields.getValue(259).second)
                assertEquals(3, fields.getValue(277).second)
                val bits = readAt(fields.getValue(258).second.toLong(), 6)
                repeat(3) { assertEquals(16, bits.short.toInt()) }
                val (profileLength, profileOffset) = fields.getValue(34_675)
                assertTrue(profileLength in 132..65_536)
                val profile = readAt(profileOffset.toLong(), profileLength).array()
                assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, PrecisionTiff16.workingProfileColorSpace(profile))
                val rows = fields.getValue(278).second
                val strips = fields.getValue(273).second
                for (point in points) {
                    val start = readAt(strips + (point.y / rows) * 4L, 4).int.toLong()
                    val at = start + ((point.y % rows) * width + point.x) * 6L
                    compare(point, point.p3, readAt(at, 6), 0)
                }
            }
        }
    }

    private fun compare(point: CanonCr2Rgb16Point, expected: IntArray, data: ByteBuffer, at: Int) {
        for (channel in 0..2) {
            val actual = data.getShort(at + channel * 2).toInt() and 0xffff
            assertTrue("Sample ${point.x},${point.y} channel $channel expected ${expected[channel]}, got $actual",
                abs(expected[channel] - actual) <= 1)
        }
    }
}

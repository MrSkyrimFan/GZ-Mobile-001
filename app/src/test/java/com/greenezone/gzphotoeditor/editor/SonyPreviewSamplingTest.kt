package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SonyPreviewSamplingTest {
    @Test fun selectedNativeSitesRetainCfaBlackLevelsCropEdgesAndExactFullRowBits() {
        val sensor = SonyTaggedArwSensor.open(original.inputStream(), camera, null) {}
        val columns = intArrayOf(WIDTH - 1, 0, 1, WIDTH - 2, 1024, 1025, 51, 53, 0)
        val full = FloatArray(WIDTH * 3)
        val selected = FloatArray(columns.size * 3)
        assertArrayEquals(doubleArrayOf(GREEN_GAIN / GAINS[0], 1.0, GREEN_GAIN / GAINS[3]),
            sensor.asShotNeutral.toDoubleArray(), 0.000000000000001)
        for (y in intArrayOf(0, 1, 2, 57, 58, HEIGHT - 2, HEIGHT - 1)) {
            sensor.writeCameraRow(y, 0, WIDTH, full) {}
            sensor.writePreviewCameraRow(y, columns, selected) {}
            assertArrayEquals("Exact contiguous-row bits at $y",
                IntArray(selected.size) { full[columns[it / 3] * 3 + it % 3].toRawBits() },
                IntArray(selected.size) { selected[it].toRawBits() })
            for ((index, x) in columns.withIndex()) {
                assertArrayEquals("Independent native-neighbor RGB at $x/$y", expectedCamera(x, y),
                    selected.copyOfRange(index * 3, index * 3 + 3), 0.000001f)
            }
        }

        // Independently calculated native camera anchors include all four CFA phases and an unclipped edge.
        val anchors = listOf(
            Triple(0, 0, floatArrayOf(.085340254f, .076606326f, .077058777f)),
            Triple(1, 0, floatArrayOf(.089601353f, .067247339f, .079869725f)),
            Triple(0, 1, floatArrayOf(.091731898f, .090021543f, .078900434f)),
            Triple(1, 1, floatArrayOf(.095164448f, .081575617f, .082389891f)),
            Triple(4239, 2831, floatArrayOf(1.313600779f, .758710980f, 1.084250927f))
        )
        for ((x, y, expected) in anchors) {
            val actual = FloatArray(3)
            sensor.writePreviewCameraRow(y, intArrayOf(x), actual) {}
            assertArrayEquals("Independent literal anchor at $x/$y", expected, actual, .000001f)
        }

        // This fixture distinguishes site normalization from subtracting one floor after interpolation.
        val wrongGreen = ((code(11, 8) + code(13, 8) + code(12, 7) + code(12, 9)) / 4.0 - BLACK[0]) /
            (WHITE - BLACK[0])
        assertTrue(abs(expectedCamera(0, 0)[1] - wrongGreen) > .01)
    }

    @Test fun completeNeutralAndEditedPreviewMatchesTheContiguousNativeReference() {
        val source = RegularRawCameraSource.open(original.inputStream(), camera, null) {}
        val digest = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT), source.identity)
        assertEquals(RegularPrecisionFormat.SONY_A7S_III_ARW, source.format)

        val (neutral, edited) = source.neutralAndEditedProxies(1400, .5f) {}
        assertEquals(1400, neutral.width)
        assertEquals(935, neutral.height)
        assertEquals(1400, edited.width)
        assertEquals(935, edited.height)

        // Reconstruct the pre-adapter display: full native linear rows, then center-site sampling.
        // The native writer and color transform remain the reference; transfer is evaluated here.
        val fullRows = source.linearRows(PrecisionTiff16.ColorSpace.SRGB) {}
        val row = FloatArray(WIDTH * 3)
        val expectedNeutral = IntArray(1400 * 935)
        val expectedEdited = IntArray(expectedNeutral.size)
        val editedGain = 2.0.pow(.5)
        for (y in 0 until 935) {
            fullRows.read((2 * y + 1) * HEIGHT / (2 * 935), row)
            for (x in 0 until 1400) {
                val index = (2 * x + 1) * WIDTH / (2 * 1400) * 3
                val at = y * 1400 + x
                expectedNeutral[at] = argb(row, index, 1.0)
                expectedEdited[at] = argb(row, index, editedGain)
            }
        }
        assertArrayEquals("Every neutral preview pixel", expectedNeutral, neutral.straightArgb)
        assertArrayEquals("Every +0.50 EV preview pixel", expectedEdited, edited.straightArgb)
        assertTrue(neutral.straightArgb.indices.any { neutral.straightArgb[it] != edited.straightArgb[it] })
    }

    @Test fun malformedWordBetweenSelectedNeighborhoodsStillRefusesOpen() {
        val columns = IntArray(1400) { (2 * it + 1) * WIDTH / (2 * 1400) }
        // Centers 49 and 53 leave visible column 51 outside both one-pixel neighborhoods.
        assertEquals(49, columns[16])
        assertEquals(53, columns[17])
        assertTrue(columns.none { abs(it - 51) <= 1 })
        assertEquals(1, HEIGHT / (2 * 935))
        val damaged = original.copyOf()
        ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(STRIP + ((1 + CROP_TOP) * SENSOR_WIDTH + 51 + CROP_LEFT) * 2, 0x4000.toShort())
        val failure = assertThrows(IOException::class.java) {
            SonyTaggedArwSensor.open(damaged.inputStream(), camera, null) {}
        }
        assertEquals("A Sony RAW sample exceeds the registered 14-bit range.", failure.message)
    }

    @Test fun fullStripValidationAndSelectedRowsRemainCancelableWithCheckedColumns() {
        var eof = false
        val input = object : ByteArrayInputStream(original) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(target, offset, length)
                if (count < 0) eof = true
                return count
            }
        }
        var afterEof = 0
        val stopValidation = CancellationException("Stop during immutable sensor validation")
        val failure = assertThrows(CancellationException::class.java) {
            SonyTaggedArwSensor.open(input, camera, null) {
                if (eof && ++afterEof == 4) throw stopValidation
            }
        }
        assertSame(stopValidation, failure)
        assertEquals(4, afterEof)

        val sensor = SonyTaggedArwSensor.open(original.inputStream(), camera, null) {}
        val target = FloatArray(65 * 3) { Float.NaN }
        var checks = 0
        val stopRow = CancellationException("Stop after the first 64 selected sites")
        assertSame(stopRow, assertThrows(CancellationException::class.java) {
            sensor.writePreviewCameraRow(58, IntArray(65) { it * 2 }, target) {
                if (++checks == 3) throw stopRow
            }
        })
        assertTrue((0 until 64 * 3).all { target[it].isFinite() })
        assertTrue((64 * 3 until target.size).all { target[it].isNaN() })

        for (invalid in listOf(intArrayOf(-1, 0), intArrayOf(0, WIDTH))) {
            val untouched = FloatArray(invalid.size * 3) { Float.NaN }
            assertThrows(IllegalArgumentException::class.java) {
                sensor.writePreviewCameraRow(0, invalid, untouched) {}
            }
            assertTrue(untouched.all { it.isNaN() })
        }
        assertThrows(IllegalArgumentException::class.java) {
            sensor.writePreviewCameraRow(HEIGHT, intArrayOf(0), FloatArray(3)) {}
        }
        assertThrows(IllegalArgumentException::class.java) {
            sensor.writePreviewCameraRow(0, intArrayOf(0), FloatArray(6)) {}
        }
    }

    private fun argb(row: FloatArray, index: Int, gain: Double): Int {
        fun channel(value: Float): Int {
            val linear = (value * gain).coerceIn(0.0, 1.0)
            val encoded = if (linear <= .0031308) linear * 12.92
                else 1.055 * linear.pow(1.0 / 2.4) - .055
            return (encoded * 255).roundToInt()
        }
        return (255 shl 24) or (channel(row[index]) shl 16) or
            (channel(row[index + 1]) shl 8) or channel(row[index + 2])
    }

    private fun expectedCamera(visibleX: Int, visibleY: Int): FloatArray {
        val x = visibleX + CROP_LEFT
        val y = visibleY + CROP_TOP
        // Independently choose nearest same-color sites on the native RGGB lattice.
        // Normalize every contributing code with its own site's black floor before averaging.
        return FloatArray(3) { channel ->
            var nearest = Int.MAX_VALUE
            val sites = mutableListOf<Pair<Int, Int>>()
            for (dy in -1..1) for (dx in -1..1) {
                val sx = x + dx
                val sy = y + dy
                if (color(sx, sy) == channel) {
                    val distance = abs(dx) + abs(dy)
                    if (distance < nearest) {
                        nearest = distance
                        sites.clear()
                    }
                    if (distance == nearest) sites += sx to sy
                }
            }
            val average = sites.sumOf { (sx, sy) ->
                val floor = BLACK[(sy and 1) * 2 + (sx and 1)]
                (code(sx, sy) - floor).toDouble() / (WHITE - floor)
            } / sites.size
            val gain = when (channel) {
                0 -> GAINS[0] / GREEN_GAIN
                2 -> GAINS[3] / GREEN_GAIN
                else -> 1.0
            }
            (average * gain).toFloat()
        }
    }

    companion object {
        private const val SENSOR_WIDTH = 4288
        private const val SENSOR_HEIGHT = 2848
        private const val WIDTH = 4240
        private const val HEIGHT = 2832
        private const val CROP_LEFT = 12
        private const val CROP_TOP = 8
        private const val WHITE = 16383
        private const val STRIP = 1024
        private val BLACK = intArrayOf(31, 769, 1531, 3071)
        private val GAINS = intArrayOf(7680, 4096, 3840, 5120)
        private const val GREEN_GAIN = 3968.0
        private val camera = RegularRawCameraCapability.SONY_A7S_III_UNCOMPRESSED_14
        private val original: ByteArray by lazy { syntheticOriginal() }

        private fun color(x: Int, y: Int): Int =
            if ((y and 1) == 0) { if ((x and 1) == 0) 0 else 1 }
            else { if ((x and 1) == 0) 1 else 2 }

        private fun code(x: Int, y: Int): Int {
            val phase = (y and 1) * 2 + (x and 1)
            return (x * 29 + y * 47 + (x xor y) * 7 + phase * 1031) and 0x3fff
        }

        /** Complete registered-format TIFF wrapper; synthetic sensor data has no external asset dependency. */
        private fun syntheticOriginal(): ByteArray {
            val sensorBytes = SENSOR_WIDTH * SENSOR_HEIGHT * 2
            val data = ByteBuffer.allocate(STRIP + sensorBytes).order(ByteOrder.LITTLE_ENDIAN)
            data.putShort(0, 0x4949.toShort())
            data.putShort(2, 42.toShort())
            data.putInt(4, 8)
            fun entry(ifd: Int, index: Int, tag: Int, type: Int, count: Int, value: Int) {
                val at = ifd + 2 + index * 12
                data.putShort(at, tag.toShort())
                data.putShort(at + 2, type.toShort())
                data.putInt(at + 4, count)
                data.putInt(at + 8, value)
            }

            data.putShort(8, 4.toShort())
            val make = "SONY\u0000".toByteArray(Charsets.US_ASCII)
            val model = "ILCE-7SM3\u0000".toByteArray(Charsets.US_ASCII)
            make.copyInto(data.array(), 64)
            model.copyInto(data.array(), 80)
            entry(8, 0, 271, 2, make.size, 64)
            entry(8, 1, 272, 2, model.size, 80)
            entry(8, 2, 274, 3, 1, 1)
            entry(8, 3, 330, 4, 1, 128)

            val fields = arrayOf(
                intArrayOf(256, 4, 1, SENSOR_WIDTH),
                intArrayOf(257, 4, 1, SENSOR_HEIGHT),
                intArrayOf(258, 3, 1, 14),
                intArrayOf(259, 3, 1, 1),
                intArrayOf(262, 3, 1, 32803),
                intArrayOf(273, 4, 1, STRIP),
                intArrayOf(277, 3, 1, 1),
                intArrayOf(278, 4, 1, SENSOR_HEIGHT),
                intArrayOf(279, 4, 1, sensorBytes),
                intArrayOf(284, 3, 1, 1),
                intArrayOf(33421, 3, 2, 0x00020002),
                intArrayOf(33422, 1, 4, 0x02010100),
                intArrayOf(50719, 4, 2, 384),
                intArrayOf(50720, 4, 2, 392),
                intArrayOf(50717, 4, 1, WHITE),
                intArrayOf(0x7310, 3, 4, 400),
                intArrayOf(0x7313, 3, 4, 408)
            )
            data.putShort(128, fields.size.toShort())
            for ((index, field) in fields.withIndex()) {
                entry(128, index, field[0], field[1], field[2], field[3])
            }
            data.putInt(384, CROP_LEFT)
            data.putInt(388, CROP_TOP)
            data.putInt(392, WIDTH)
            data.putInt(396, HEIGHT)
            for (index in 0..3) {
                data.putShort(400 + index * 2, BLACK[index].toShort())
                data.putShort(408 + index * 2, GAINS[index].toShort())
            }
            for (y in 0 until SENSOR_HEIGHT) for (x in 0 until SENSOR_WIDTH) {
                data.putShort(STRIP + (y * SENSOR_WIDTH + x) * 2, code(x, y).toShort())
            }
            return data.array()
        }
    }
}

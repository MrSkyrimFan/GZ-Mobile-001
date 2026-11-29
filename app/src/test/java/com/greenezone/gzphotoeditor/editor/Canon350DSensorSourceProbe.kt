package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class Canon350DSensorSourceProbe {
    @Test fun existingLosslessDecoderMatchesIndependentFullSensorMosaic() {
        val source = File(requireNotNull(System.getenv("GZ_CANON_REFERENCE"))).readBytes()
        assertEquals("8cbb84e04d93b005fe082da9c954122a612b5281af00aa088d767850f343fd38",
            MessageDigest.getInstance("SHA-256").digest(source).toHexString())
        val half = 1758
        val height = 2328
        val width = half * 2
        val sensor = Canon350DCr2Sensor.open(source.inputStream())
        assertEquals(source.size.toLong(), sensor.byteLength)
        assertEquals(1018.0 / 2170.0, sensor.asShotNeutral[0], 0.0)
        assertEquals(1.0, sensor.asShotNeutral[1], 0.0)
        assertEquals(1018.0 / 1755.0, sensor.asShotNeutral[2], 0.0)
        val anchors = arrayOf(
            intArrayOf(0, 0, 137), intArrayOf(51, 18, 345), intArrayOf(52, 19, 344),
            intArrayOf(100, 100, 293), intArrayOf(1000, 500, 337), intArrayOf(1757, 1, 146),
            intArrayOf(1758, 1, 139), intArrayOf(1757, 1000, 492), intArrayOf(1758, 1000, 339),
            intArrayOf(3507, 2322, 296), intArrayOf(3515, 2327, 285)
        )
        fun at(x: Int, y: Int): Int = sensor.rawSample(x, y)
        for ((x, y, sample) in anchors) assertEquals("Sensor sample ($x, $y)", sample, at(x, y))
        val digest = MessageDigest.getInstance("SHA-256")
        val row = ByteArray(width * 2)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val value = at(x, y)
                row[x * 2] = (value ushr 8).toByte()
                row[x * 2 + 1] = value.toByte()
            }
            digest.update(row)
        }
        val sha = digest.digest().toHexString()
        File(requireNotNull(System.getenv("GZ_CANON_RECEIPT")), "app-decoded-bayer.txt").writeText(sha + "\n")
        assertEquals("78a48b8796257c32e92d5c8b6c79036f5cda65d232f5a6258eb3bbefe4dca9c5", sha)
    }
    @Test fun canonShapeCannotEnterTheOrdinaryDngDecoderAndMalformedSourcesFailClosed() {
        val source = File(requireNotNull(System.getenv("GZ_CANON_REFERENCE"))).readBytes()
        assertThrows(DngSensor.Unsupported::class.java) {
            DngLosslessJpeg.decodeStrip(source, 3656146, 6930321, 3516, 2328, 12)
        }
        val otherModel = source.copyOf()
        otherModel[202] = 'X'.code.toByte()
        assertThrows(CanonCr2Unsupported::class.java) { Canon350DCr2Sensor.open(otherModel.inputStream()) }
        val wrongSlices = source.copyOf()
        wrongSlices[3655712] = 2
        assertThrows(CanonCr2Unsupported::class.java) { Canon350DCr2Sensor.open(wrongSlices.inputStream()) }
        assertThrows(CanonCr2Malformed::class.java) {
            Canon350DCr2Sensor.open(source.copyOf(source.size - 1).inputStream())
        }
        val canceled = IllegalStateException("Canceled exact source read")
        val error = assertThrows(IllegalStateException::class.java) {
            Canon350DCr2Sensor.open(source.inputStream()) { throw canceled }
        }
        assertEquals(canceled, error)
        assertFalse(source.contentEquals(otherModel))
    }
}

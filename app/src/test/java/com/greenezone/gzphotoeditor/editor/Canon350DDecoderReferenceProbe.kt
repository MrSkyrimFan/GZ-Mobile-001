package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

class Canon350DDecoderReferenceProbe {
    @Test fun existingLosslessDecoderMatchesIndependentFullSensorMosaic() {
        val source = File(requireNotNull(System.getenv("GZ_CANON_REFERENCE"))).readBytes()
        assertEquals("8cbb84e04d93b005fe082da9c954122a612b5281af00aa088d767850f343fd38",
            MessageDigest.getInstance("SHA-256").digest(source).toHexString())
        val half = 1758
        val height = 2328
        val width = half * 2
        val flat = DngLosslessJpeg.decodeStrip(source, 3656146, 6930321, width, height, 12)
        val anchors = arrayOf(
            intArrayOf(0, 0, 137), intArrayOf(51, 18, 345), intArrayOf(52, 19, 344),
            intArrayOf(100, 100, 293), intArrayOf(1000, 500, 337), intArrayOf(1757, 1, 146),
            intArrayOf(1758, 1, 139), intArrayOf(1757, 1000, 492), intArrayOf(1758, 1000, 339),
            intArrayOf(3507, 2322, 296), intArrayOf(3515, 2327, 285)
        )
        fun at(x: Int, y: Int): Int = flat[x / half * half * height + y * half + x % half].toInt()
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
}
